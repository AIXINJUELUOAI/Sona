@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package app.sona.music

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
@Composable
internal fun LyricRulesScreen(model: MusicViewModel) {
    val controller = model.getApplication<MusicApplication>().floatingLyrics
    val rules = controller.filterRules
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<LyricFilterRules?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val encoded = controller.filterRules.encode()
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "文件打开失败" }
                            .bufferedWriter(Charsets.UTF_8).use { it.write(encoded) }
                    }
                    Toast.makeText(context, "规则已导出", Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "导出失败，请重新选择保存位置" }
            }
        }
    }
    val importRules = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                replacement = withContext(Dispatchers.IO) {
                    val raw = requireNotNull(context.contentResolver.openInputStream(uri)) { "文件打开失败" }.use { input ->
                        val bytes = ByteArray(LyricFilterRules.MaxFileBytes + 1)
                        var size = 0
                        while (size < bytes.size) {
                            val count = input.read(bytes, size, bytes.size - size)
                            if (count < 0) break
                            size += count
                        }
                        require(size <= LyricFilterRules.MaxFileBytes) { "规则文件应小于 128 KB" }
                        bytes.decodeToString(0, size).removePrefix("\uFEFF")
                    }
                    LyricFilterRules.decode(raw)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { error = e.message ?: "规则格式有误" }
            catch (_: Exception) { error = "读取失败，请选择导出的 JSON 规则文件" }
        }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("歌词过滤", model::back, actions = {
            FilledTonalIconButton(onClick = { editor = "" }, modifier = Modifier.size(48.dp),
                enabled = rules.roles.size < LyricFilterRules.MaxRoles) { Icon(Icons.Rounded.Add, "添加规则") }
            FilledTonalIconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreVert, "管理规则")
            }
        })
        LazyColumn(Modifier.weight(1f).scrollViewport(16.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = contentBottomPadding(model.current != null)),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            item {
                Text("过滤悬浮歌词中的署名，如“吉他手：姓名”。修改立即生效，应用内歌词保持完整。",
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (rules.roles.isEmpty()) item {
                Text("暂无角色规则", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(rules.roles, key = { _, role -> role }) { index, role ->
                SegmentedListItem(onClick = { editor = role }, modifier = Modifier.heightIn(min = 64.dp),
                    shapes = ListItemDefaults.segmentedShapes(index, rules.roles.size)
                        .copy(shape = segmentedOuterShape(index, rules.roles.size)),
                    trailingContent = { Icon(Icons.Rounded.Edit, "编辑规则", Modifier.size(20.dp)) }) {
                    Text(role, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
    editor?.let { original ->
        key(original) {
            var name by rememberSaveable { mutableStateOf(original) }
            var validation by remember { mutableStateOf<String?>(null) }
            SettingsSheet(if (original.isEmpty()) "添加规则" else "编辑规则", { editor = null }) { close ->
                OutlinedTextField(name, { name = it; validation = null }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("角色名称") }, placeholder = { Text("例如：吉他手、调教、贝斯担当") },
                    isError = validation != null, supportingText = { validation?.let { Text(it) } })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (original.isNotEmpty()) OutlinedButton(onClick = {
                        controller.updateFilterRules(LyricFilterRules.create(controller.filterRules.roles - original)); close()
                    }) { Text("删除") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = close) { Text("取消") }
                    Button(onClick = {
                        val current = controller.filterRules.roles
                        val trimmed = name.trim()
                        if (current.any { it != original && it.equals(trimmed, ignoreCase = true) }) {
                            validation = "这条规则已存在"
                        } else try {
                            val updated = if (original.isEmpty()) current + trimmed else current.map { if (it == original) trimmed else it }
                            controller.updateFilterRules(LyricFilterRules.create(updated)); close()
                        } catch (e: IllegalArgumentException) { validation = e.message }
                    }) { Text("保存") }
                }
            }
        }
    }
    if (menu) SettingsSheet("管理规则", { menu = false }) { close ->
        SettingsRow(Icons.Rounded.FileOpen, "导入 JSON") { close(); importRules.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        SettingsRow(Icons.Rounded.SaveAlt, "导出 JSON") { close(); export.launch("sona-lyric-rules.json") }
        SettingsRow(Icons.Rounded.RestartAlt, "恢复默认") { close(); restoring = true }
    }
    if (restoring || replacement != null) AlertDialog(onDismissRequest = { restoring = false; replacement = null },
        title = { Text(if (restoring) "恢复默认规则？" else "导入规则？") },
        text = { Text(if (restoring) "将用内置规则替换当前角色列表。" else "将用文件中的 ${replacement?.roles?.size} 条规则替换当前列表。") },
        confirmButton = { TextButton(onClick = {
            controller.updateFilterRules(if (restoring) LyricFilterRules.Default else replacement ?: return@TextButton)
            restoring = false; replacement = null
        }) { Text("替换") } },
        dismissButton = { TextButton(onClick = { restoring = false; replacement = null }) { Text("取消") } })
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text("规则文件") }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("知道了") } })
    }
}
