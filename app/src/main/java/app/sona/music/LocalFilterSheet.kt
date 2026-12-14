@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package app.sona.music

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun LocalFilterSheet(initial: LocalFilter, folders: Map<String, Int>, dismiss: () -> Unit, apply: (LocalFilter) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(initial.encode()) }
    val filter = remember(draft) { LocalFilter.decode(draft) }
    var panel by rememberSaveable { mutableIntStateOf(0) }
    val scheme = MaterialTheme.colorScheme
    fun update(value: LocalFilter) { draft = value.encode() }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = scheme.surfaceContainerLow) {
        SheetSystemBars(scheme.surfaceContainerLow)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (panel != 0) IconButton(onClick = { panel = 0 }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
            Text(when (panel) { 1 -> "扫描文件夹"; 2 -> "排除文件夹"; else -> "本地音乐筛选" },
                modifier = Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold)
            TextButton(onClick = { if (panel == 0) update(LocalFilter())
                else if (panel == 1) update(filter.copy(include = emptySet()))
                else update(filter.copy(exclude = emptySet())) }) {
                Text(if (panel == 0) "重置" else if (panel == 1) "全部" else "清空")
            }
        }
        key(panel) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                if (panel == 0) {
                    item { SettingsToggle(Icons.Rounded.MicOff, "排除录音文件", filter.recordings) { update(filter.copy(recordings = it)) } }
                    item { SettingsToggle(Icons.Rounded.NotificationsOff, "排除铃声、闹钟和通知音", filter.tones) { update(filter.copy(tones = it)) } }
                    item { FilterChoices("最短时长", listOf(0, 30, 60, 90), filter.seconds, { "$it 秒" }) {
                        update(filter.copy(seconds = it))
                    } }
                    item { FilterChoices("最小文件大小", listOf(0, 500, 1024, 2048), filter.kib,
                        { if (it < 1024) "$it KB" else "${it / 1024} MB" }) { update(filter.copy(kib = it)) } }
                    item { SettingsRow(Icons.Rounded.Folder, "扫描文件夹",
                        if (filter.include.isEmpty()) "全部" else "已选 ${filter.include.size} 个") { panel = 1 } }
                    item { SettingsRow(Icons.Rounded.FolderOff, "排除文件夹",
                        if (filter.exclude.isEmpty()) "无" else "已排除 ${filter.exclude.size} 个") { panel = 2 } }
                } else {
                    val selected = if (panel == 1) filter.include else filter.exclude
                    val paths = (folders.keys + filter.include + filter.exclude).sorted()
                    if (paths.isEmpty()) item { Text("暂无音乐文件夹", Modifier.padding(16.dp)) }
                    items(paths, key = { it }) { path ->
                        val checked = path in selected
                        Surface(onClick = {
                            val changed = if (checked) selected - path else selected + path
                            update(if (panel == 1) filter.copy(include = changed, exclude = filter.exclude - path)
                                else filter.copy(exclude = changed, include = filter.include - path))
                        }, color = scheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(checked, onCheckedChange = null)
                                Text(path, Modifier.weight(1f))
                                Text("${folders[path] ?: 0} 首", color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        Button(onClick = { if (panel != 0) panel = 0 else apply(filter) }, shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(52.dp)) { Text("完成") }
    }
}

@Composable
private fun FilterChoices(title: String, values: List<Int>, current: Int, label: (Int) -> String, onPick: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            values.forEach { value ->
                FilterChip(selected = current == value, onClick = { onPick(value) },
                    label = { Text(if (value == 0) "不限" else label(value)) })
            }
        }
    }
}
