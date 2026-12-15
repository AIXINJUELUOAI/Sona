@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.sona.music

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Subject
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import kotlin.math.roundToInt

@UnstableApi
@Composable
private fun rememberOverlayPermission(controller: FloatingLyricsController): (() -> Unit) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val action = pending; pending = null
        controller.refreshPermission()
        if (Settings.canDrawOverlays(context)) action?.invoke()
    }
    return { action ->
        if (Settings.canDrawOverlays(context)) action()
        else {
            pending = action
            try { launcher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
            catch (_: ActivityNotFoundException) { launcher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        }
    }
}

@UnstableApi
@Composable
internal fun FloatingLyricsEntry(model: MusicViewModel, open: () -> Unit) {
    val controller = model.getApplication<MusicApplication>().floatingLyrics
    val permission = rememberOverlayPermission(controller)
    val options = controller.options
    Surface(shape = outerCornerShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().heightIn(min = 84.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(onClick = open).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Rounded.Subtitles, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text("悬浮歌词", style = MaterialTheme.typography.titleMedium)
                    Text(if (options.enabled) "${options.style.label} · 已开启" else "在其他应用上方显示",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Rounded.ChevronRight, "打开悬浮歌词设置", Modifier.size(20.dp))
            }
            VerticalDivider(Modifier.height(32.dp))
            Box(Modifier.padding(horizontal = 12.dp)) {
                SettingsSwitch(options.enabled) { enabled ->
                    if (enabled) permission { controller.update(controller.options.copy(enabled = true)) }
                    else controller.update(controller.options.copy(enabled = false))
                }
            }
        }
    }
}

@UnstableApi
@Composable
internal fun FloatingLyricsSettingsScreen(model: MusicViewModel, scroll: ScrollState, navigationPreview: Boolean = false) {
    val controller = model.getApplication<MusicApplication>().floatingLyrics
    val options = controller.options
    var selector by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(options.enabled) { if (!options.enabled) selector = null }
    if (!navigationPreview) DisposableEffect(controller) { onDispose { controller.stopPreview() } }
    Column(Modifier.fillMaxSize()) {
        PageHeader("悬浮歌词", model::back, actions = {
            FilledTonalButton(enabled = options.enabled, shape = androidx.compose.foundation.shape.CircleShape,
                modifier = Modifier.height(48.dp),
                onClick = { controller.update(FloatingLyricsConfig(enabled = options.enabled, appColors = options.appColors)) },
                contentPadding = PaddingValues(horizontal = 16.dp)) {
                Icon(Icons.Rounded.RestartAlt, "恢复默认设置", Modifier.size(24.dp))
                Spacer(Modifier.width(6.dp))
                Text("默认")
            }
        })
        Column(Modifier.weight(1f).scrollViewport(16.dp).verticalScroll(scroll)
            .padding(horizontal = 16.dp).padding(bottom = contentBottomPadding(model.current != null)),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            SettingsGroup("歌词内容") {
                SettingsRow(Icons.Rounded.FilterAlt, "歌词过滤规则", "${controller.filterRules.roles.size} 条角色规则") {
                    model.page = Page.LyricRules
                }
            }
            Column(Modifier.graphicsLayer { alpha = if (options.enabled) 1f else .38f },
                verticalArrangement = Arrangement.spacedBy(24.dp)) {
            controller.message?.let { message ->
                Surface(shape = outerCornerShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(enabled = options.enabled, onClick = controller::retry) { Text("重试") }
                    }
                }
            }
            SettingsGroup("显示方式") {
                SettingsRow(Icons.Rounded.ViewCarousel, "歌词样式", if (options.style == FloatingLyricsStyle.Default)
                    "默认歌词 · 在固定位置显示" else "弹幕歌词 · 在屏幕上半区滚动播放", enabled = options.enabled) { selector = "style" }
                if (options.style == FloatingLyricsStyle.Default) {
                    SettingsRow(Icons.AutoMirrored.Rounded.Subject, "显示行数", if (options.fixedLines == 1) "一条" else "两条", enabled = options.enabled) { selector = "lines" }
                } else {
                    SettingsToggle(Icons.Rounded.Translate, "显示译文", options.showTranslation, enabled = options.enabled) {
                        controller.update(controller.options.copy(showTranslation = it))
                    }
                    LyricsSlider("移动速率", "${"%.1f".format(options.rate)} 倍", options.rate, .5f..2f, enabled = options.enabled) {
                        controller.update(controller.options.copy(rate = it))
                    }
                }
            }
            SettingsGroup("文字与颜色") {
                LyricsSlider("字体大小", "${options.fontSize.roundToInt()} sp", options.fontSize, 12f..32f, steps = 19, enabled = options.enabled) {
                    controller.update(controller.options.copy(fontSize = it.roundToInt().toFloat()))
                }
                LyricsSlider("不透明度", "${(options.opacity * 100).roundToInt()}%", options.opacity, .25f..1f, enabled = options.enabled) {
                    controller.update(controller.options.copy(opacity = it))
                }
                SettingsRow(Icons.Rounded.Palette, "歌词颜色",
                    enabled = options.enabled, trailing = { LyricColorSwatch(options.defaultTextColor(isSystemInDarkTheme())) }) { model.page = Page.LyricColors }
            }

            }
        }
    }
    if (selector != null && options.enabled) {
        val style = selector == "style"
        SettingsChoiceSheet(if (style) "歌词样式" else "显示行数", if (style) listOf("默认 · 固定显示", "弹幕") else listOf("一条", "两条"),
            if (style) options.style.ordinal else options.fixedLines - 1, { selector = null }) { index ->
            controller.update(if (style) controller.options.copy(style = FloatingLyricsStyle.entries[index])
                else controller.options.copy(fixedLines = index + 1))
        }
    }
}

@Composable
private fun LyricsSlider(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>,
    steps: Int = 0, enabled: Boolean = true, change: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value, enabled = enabled, onValueChange = change, valueRange = range, steps = steps)
    }
}
