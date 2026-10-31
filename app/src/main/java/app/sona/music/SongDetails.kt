@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package app.sona.music

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalSongDetails = staticCompositionLocalOf<(Song) -> Unit> { {} }

@Composable
internal fun SongInfoButton(song: Song) {
    val open = LocalSongDetails.current
    FilledTonalIconButton(onClick = { open(song) }, modifier = Modifier.size(48.dp).padding(6.dp),
        shapes = IconButtonDefaults.shapes(),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
        Icon(Icons.Rounded.MoreVert, "歌曲详情", Modifier.size(24.dp))
    }

}

@Composable
internal fun QualityPreferences(settings: MusicSettings) {
    val app = LocalContext.current.applicationContext as MusicApplication
    var default by remember { mutableStateOf(settings.defaultQuality) }
    var mobile by remember { mutableStateOf(settings.mobileQuality) }
    var editing by remember { mutableIntStateOf(0) }
    SettingsRow(Icons.Rounded.GraphicEq, "默认播放音质", qualityOptions[default] ?: "标准") { editing = 1 }
    SettingsRow(Icons.Rounded.SignalCellularAlt, "移动网络音质",
        if (mobile == "default") "跟随默认" else qualityOptions[mobile] ?: "标准") { editing = 2 }
    if (editing != 0) {
        val options = if (editing == 2) linkedMapOf("default" to "跟随默认") + qualityOptions else qualityOptions
        val keys = options.keys.toList()
        SettingsChoiceSheet(if (editing == 1) "默认播放音质" else "移动网络音质", options.values.toList(),
            keys.indexOf(if (editing == 1) default else mobile), { editing = 0 }) { index ->
            val key = keys[index]
            if (editing == 1) { default = key; settings.defaultQuality = key }
            else { mobile = key; settings.mobileQuality = key }
            app.quality.policyChanged?.invoke()
        }
    }
}

@UnstableApi
@Composable
internal fun SongDetailsSheet(model: MusicViewModel, song: Song) {
    val context = LocalContext.current
    val app = context.applicationContext as MusicApplication
    var qualityTab by androidx.compose.runtime.saveable.rememberSaveable(song.key) { mutableStateOf(false) }
    var stream by remember(song.key) { mutableStateOf(app.quality.actual[song.id]) }
    var preference by remember(song.key) { mutableStateOf(app.quality.preferred(song.id)) }
    var metadata by remember(song) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var failure by remember(song) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var leftApp by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var navigating by remember { mutableStateOf(false) }
    fun openArtist() {
        if (navigating) return
        navigating = true
        scope.launch {
            try {
                sheetState.hide()
                // Let the completed dismissal read before starting page navigation.
                delay(60)
                if (model.detailSong?.key == song.key) model.showArtist(song)
            } finally {
                navigating = false
            }
        }
    }
    val contentMotion = MaterialTheme.motionScheme
    val sheetMotion = remember(contentMotion) {
        object : MotionScheme by contentMotion {
            override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = tween(420, easing = FastOutSlowInEasing)
            override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = tween(420, easing = FastOutSlowInEasing)
        }
    }
    DisposableEffect(lifecycle, song) {
        val observer = LifecycleEventObserver { _, event ->
            if (editing && event == Lifecycle.Event.ON_PAUSE) leftApp = true
            if (editing && leftApp && event == Lifecycle.Event.ON_RESUME) {
                editing = false; leftApp = false; model.refreshEditedSong(song)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(song) {
        if (song.isLocal) try { metadata = withContext(Dispatchers.IO) { localSongInfo(context, song) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { failure = "文件信息暂不可读取" }
    }
    LaunchedEffect(song.key) {
        while (true) { stream = app.quality.actual[song.id]; preference = app.quality.preferred(song.id); delay(500) }
    }
    MaterialTheme(motionScheme = sheetMotion) {
    ModalBottomSheet(onDismissRequest = { model.detailSong = null }, sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = MaterialTheme.colorScheme.surface.luminance() > .5f,
            isAppearanceLightNavigationBars = MaterialTheme.colorScheme.surfaceContainerLow.luminance() > .5f)) {
        MaterialTheme(motionScheme = contentMotion) {
        SheetSystemBars(MaterialTheme.colorScheme.surfaceContainerLow)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Artwork(song.cover, Modifier.size(64.dp).clip(outerCornerShape))
                Text(song.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (song.isLocal) FilledTonalIconButton(modifier = Modifier.size(48.dp),
                    shapes = IconButtonDefaults.shapes(), onClick = {
                    try {
                        val uri = Uri.parse(song.localUri)
                        val type = context.contentResolver.getType(uri) ?: "audio/mpeg"
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (type == "audio/wav") "audio/x-wav" else type)
                            .setPackage("com.xjcheng.musictageditor").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        editing = true
                    } catch (e: Exception) { failure = "请安装音乐标签，或检查该文件是否仍可访问" }
                }) { Icon(Icons.Rounded.Edit, "编辑音乐标签") }
            }
            Column(Modifier.weight(1f, fill = false).scrollViewport().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                if (qualityTab && !song.isLocal) {
                    stream?.let {
                        InfoRow(if (model.current?.key == song.key) "当前音源" else "最近获取音源", streamLabel(it), Icons.Rounded.GraphicEq, 0, 1)
                        Spacer(Modifier.height(12.dp))
                    }
                    qualityOptions.entries.forEachIndexed { index, (key, label) ->
                        val selected = preference == key
                        SegmentedListItem(onClick = { if (!model.qualityChanging) model.changeQuality(song, key) },
                            shapes = ListItemDefaults.segmentedShapes(index, qualityOptions.size).copy(shape = segmentedOuterShape(index, qualityOptions.size)),
                            colors = ListItemDefaults.segmentedColors(
                                containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface),
                            leadingContent = { Icon(if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.GraphicEq, null, Modifier.size(26.dp)) },
                            trailingContent = { if (selected) Text("首选", style = MaterialTheme.typography.labelLarge) },
                            modifier = Modifier.heightIn(min = 64.dp)) {
                            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (model.qualityChanging) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                } else {
                    val rows = buildList {
                        add(Triple("时长", formatTime(song.duration), Icons.Rounded.Schedule))
                        if (song.album.isNotBlank()) add(Triple("专辑", song.album, Icons.Rounded.Album))
                        add(Triple("音乐人", song.artist, Icons.Rounded.Person))
                        if (song.isLocal) {
                            val fields = metadata.toMap()
                            val audio = listOfNotNull(fields["音频信息"], fields["大小"]).joinToString(" · ")
                            if (audio.isNotBlank()) add(Triple("音频信息", audio, Icons.Rounded.Info))
                            (fields["位置"] ?: fields["文件名"])?.let { add(Triple("文件位置", it, Icons.Rounded.Folder)) }
                        } else {
                            stream?.let { add(Triple("音频信息", streamLabel(it), Icons.Rounded.Info)) }
                            add(Triple("来源", "网易云 · ${song.id}", Icons.Rounded.Cloud))
                        }
                    }
                    rows.forEachIndexed { index, (label, value, icon) ->
                        InfoRow(label, value, icon, index, rows.size,
                            if (label == "音乐人") ({ openArtist() }) else null)
                    }
                }
                (failure ?: model.error)?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) }
            }
            if (!song.isLocal) Surface(shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("音质" to Icons.Rounded.GraphicEq, "信息" to Icons.Rounded.Info).forEachIndexed { index, (label, icon) ->
                        ToggleButton(checked = qualityTab == (index == 0), onCheckedChange = { qualityTab = index == 0 },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shapes = if (index == 0) ButtonGroupDefaults.connectedLeadingButtonShapes() else ButtonGroupDefaults.connectedTrailingButtonShapes()) {
                            Icon(icon, null, Modifier.size(22.dp)); Spacer(Modifier.width(8.dp))
                            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else Spacer(Modifier.height(16.dp))
        }
    }
    }
    }
}

@Composable
private fun InfoRow(label: String, value: String, icon: ImageVector, index: Int, count: Int, onClick: (() -> Unit)? = null) {
    val container = MaterialTheme.colorScheme.surfaceContainer
    Surface(shape = segmentedOuterShape(index, count), color = container) {
        ListItem(modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
            headlineContent = { Text(label, fontWeight = FontWeight.Medium) },
            supportingContent = { Text(value) },
            leadingContent = { Icon(icon, null, Modifier.size(24.dp)) },
            trailingContent = if (onClick != null) ({ Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp)) }) else null,
            colors = ListItemDefaults.colors(containerColor = container))
    }
}

private fun streamLabel(info: StreamInfo): String = listOfNotNull(qualityOptions[info.level] ?: info.level.takeIf { it.isNotBlank() },
    info.format.takeIf { it.isNotBlank() }?.uppercase(), info.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" }).joinToString(" · ").ifBlank { "未读取到音频参数" }

internal fun localSongInfo(context: Context, song: Song): List<Pair<String, String>> = buildList {
    val uri = Uri.parse(song.localUri)
    context.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.RELATIVE_PATH), null, null, null)?.use {
        if (it.moveToFirst()) {
            add("文件名" to it.getString(0)); add("大小" to android.text.format.Formatter.formatFileSize(context, it.getLong(1)))
            add("位置" to ((it.getString(2) ?: "") + it.getString(0)))
        }
    }
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val bits = mutableListOf<String>()
        (context.contentResolver.getType(uri) ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))?.let { bits += it.substringAfter('/').uppercase() }
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it > 0 }?.let { bits += "${it / 1000} kbps" }
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                if (format.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
                if (format.containsKey("sample-rate")) bits += "${format.getInteger("sample-rate") / 1000.0} kHz"
                if (format.containsKey("channel-count")) bits += "${format.getInteger("channel-count")} 声道"
                if (format.containsKey("bits-per-sample")) bits += "${format.getInteger("bits-per-sample")} bit"
                break
            }
        } finally { extractor.release() }
        if (bits.isNotEmpty()) add(0, "音频信息" to bits.joinToString(" · "))
    } finally { retriever.release() }
}

@UnstableApi
internal fun refreshLocalSong(context: Context, song: Song): Song {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, Uri.parse(song.localUri))
        fun read(key: Int, fallback: String) = retriever.extractMetadata(key)?.takeIf { it.isNotBlank() } ?: fallback
        val embedded = retriever.embeddedPicture
        val cover = embedded?.let { bytes ->
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            java.io.File(context.cacheDir, "edited-artwork").apply { mkdirs() }.let { directory ->
                java.io.File(directory, "$hash.art").apply { if (!isFile) writeBytes(bytes) }.toURI().toString()
            }
        }.orEmpty()
        var updated = song.copy(title = read(MediaMetadataRetriever.METADATA_KEY_TITLE, song.title),
            artist = read(MediaMetadataRetriever.METADATA_KEY_ARTIST, song.artist),
            album = read(MediaMetadataRetriever.METADATA_KEY_ALBUM, song.album),
            cover = cover, artists = emptyList(),
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: song.duration)
        context.contentResolver.query(Uri.parse(song.localUri), arrayOf(MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) updated = enrichWavSong(context, updated, it.getString(0), it.getLong(1), it.getLong(2), force = true)
        }
        return updated
    } finally { retriever.release() }
}
