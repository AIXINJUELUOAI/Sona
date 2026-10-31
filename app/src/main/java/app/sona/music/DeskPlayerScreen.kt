@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package app.sona.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi

/** Default desk mode keeps the artwork, information viewport and controls in separate panes. */
@UnstableApi
@Composable
internal fun DeskPlayerScreen(model: MusicViewModel) {
    val song = model.current ?: return
    val scheme = MaterialTheme.colorScheme
    BackHandler(enabled = model.detailSong == null && !model.queueVisible && !model.outputVisible) { model.playerExpanded = false }
    val bold = model.boldPlayer
    val onSwitchStyle: (() -> Unit)? = if (model.playerStyleMode == PlayerStyleMode.TapToSwitch)
        ({ model.togglePlayerStyle(bold) }) else null
    if (!bold) {
        DefaultDeskPlayer(model, song, onSwitchStyle)
        return
    }
    // Keep the existing bold composition while the default mode is revised.
    Box(Modifier.fillMaxSize().background(scheme.primaryContainer)
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(horizontal = 20.dp, vertical = 12.dp)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth > maxHeight) {
                val columnWidth = (maxWidth - 32.dp) / 2
                Row(Modifier.fillMaxSize()) {
                    BoldArtwork(model, song, Modifier.width(columnWidth).fillMaxHeight(), onSwitchStyle)
                    Spacer(Modifier.width(32.dp))
                    Box(Modifier.width(columnWidth).fillMaxHeight()) { BoldInfoColumn(model) }
                }
            } else {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    BoldArtwork(model, song, Modifier.weight(1f).fillMaxWidth(), onSwitchStyle)
                    Box(Modifier.weight(1f).fillMaxWidth()) { BoldInfoColumn(model) }
                }
            }
        }
    }
}

@UnstableApi
@Composable
private fun DefaultDeskPlayer(model: MusicViewModel, song: Song, switchStyle: (() -> Unit)?) {
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer)
        .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp, vertical = 12.dp)) {
        if (maxWidth > maxHeight) {
            val coverSize = minOf(maxHeight, (maxWidth - 32.dp) / 2)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically) {
                DeskCover(song, model.buffering, Modifier.size(coverSize), switchStyle)
                DefaultDeskContent(model, song, Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            // Constrained windows retain usable controls instead of forcing two narrow columns.
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    DeskCover(song, model.buffering, Modifier.size(minOf(maxWidth, maxHeight)), switchStyle)
                }
                DefaultDeskContent(model, song, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun DeskCover(song: Song, buffering: Boolean, modifier: Modifier, switchStyle: (() -> Unit)?) {
    val shape = RoundedCornerShape(28.dp)
    Box(modifier.testTag("desk-cover").clip(shape)
        .then(if (switchStyle != null) Modifier.clickable(onClickLabel = "切换播放页样式", onClick = switchStyle) else Modifier)) {
        BufferingArtwork(song, buffering, shape, Modifier.fillMaxSize())
    }
}

@UnstableApi
@Composable
private fun DefaultDeskContent(model: MusicViewModel, song: Song, modifier: Modifier) {
    val pager = rememberPagerState(initialPage = if (model.deskLyricsOpen) 1 else 0) { 2 }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { model.deskLyricsOpen = it == 1 }
    }
    Column(modifier) {
        HorizontalPager(state = pager, beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds().testTag("desk-info-lyrics")) { page ->
            if (page == 0) DeskSongInfo(model, song) else LyricsContent(model, compact = true)
        }
        // The seek slider is outside the pager, so scrubbing never changes the lyrics page.
        Column(Modifier.fillMaxWidth().testTag("desk-transport")) {
            SeekControl(model, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(model.position), style = MaterialTheme.typography.labelSmall)
                Text(formatTime(model.duration), style = MaterialTheme.typography.labelSmall)
            }
            Spacer(Modifier.height(8.dp))
            DeskControls(model, Modifier.fillMaxWidth().height(48.dp))
        }
    }
}

@UnstableApi
@Composable
private fun DeskSongInfo(model: MusicViewModel, song: Song) {
    val scheme = MaterialTheme.colorScheme
    val artistHeight = with(LocalDensity.current) { MaterialTheme.typography.titleMedium.lineHeight.toDp() }
    val albumHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
    Column(Modifier.fillMaxSize().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomStart) {
            BasicText(song.title, Modifier.fillMaxWidth().clickable { model.showDetails(song) },
                style = MaterialTheme.typography.headlineMedium.copy(color = scheme.primary,
                    fontWeight = FontWeight.Bold, lineBreak = LineBreak.Heading),
                maxLines = 3, overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = 32.sp, stepSize = 1.sp))
        }
        Box(Modifier.fillMaxWidth().height(artistHeight), contentAlignment = Alignment.CenterStart) {
            Text(song.artist, Modifier.clickable { model.showArtist(song) }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, color = scheme.primary.copy(alpha = .78f))
        }
        Box(Modifier.fillMaxWidth().height(albumHeight), contentAlignment = Alignment.CenterStart) {
            Text(song.album, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = scheme.primary.copy(alpha = .55f))
        }
    }
}

@Composable
private fun BoldInfoColumn(model: MusicViewModel) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) { LyricsContent(model, compact = true) }
        Spacer(Modifier.height(8.dp))
        DeskControls(model, Modifier.fillMaxWidth().height(48.dp))
    }
}

/** Fixed pane-wide anchors: title above, metadata and artwork below. */
@Composable
private fun BoldArtwork(model: MusicViewModel, song: Song, modifier: Modifier, onTap: (() -> Unit)?) {
    val title = remember(song.title) { playerTitle(song.title) }
    val scheme = MaterialTheme.colorScheme
    val shape = MorphShape(coverPolygons[model.coverShapeIndex.coerceIn(0, coverPolygons.size - 1)])
    val artistHeight = with(LocalDensity.current) { MaterialTheme.typography.titleMedium.lineHeight.toDp() * 2 }
    BoxWithConstraints(modifier) {
        // Geometry depends only on the pane, never the title or metadata length.
        val coverSize = minOf(maxWidth * .56f, maxHeight * .54f)
        val titleFont = (maxWidth.value * .28f).coerceIn(24f, 110f).sp
        Column(Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds(), contentAlignment = Alignment.TopStart) {
                // Native balanced wrapping handles CJK and mixed-language titles with one rule.
                BasicText(title.main, Modifier.fillMaxWidth().clickable { model.showDetails(song) },
                    style = MaterialTheme.typography.displayLarge.copy(color = scheme.primary,
                        fontWeight = FontWeight.Black, lineHeight = TextUnit.Unspecified,
                        lineBreak = LineBreak.Heading),
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = titleFont, stepSize = 2.sp))
            }
            Row(Modifier.fillMaxWidth().height(coverSize), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
                    // Empty rows stay above the artist, keeping the artist/album gap compact.
                    Text(title.version, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
                    Box(Modifier.fillMaxWidth().height(artistHeight), contentAlignment = Alignment.BottomStart) {
                        Text(song.artist, modifier = Modifier.clickable { if (model.boldPlayer) model.showDetails(song) else model.showArtist(song) }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(song.album, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
                Box(Modifier.size(coverSize).clip(shape)
                    .then(if (onTap != null) Modifier.clickable(onClickLabel = "切换播放页样式", onClick = onTap) else Modifier)) {
                    BufferingArtwork(song, model.buffering, shape, Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun DeskControls(model: MusicViewModel, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = model::previous, shape = CircleShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = scheme.primary, contentColor = scheme.onPrimary),
            modifier = Modifier.weight(1f).fillMaxHeight()) {
            Icon(Icons.Rounded.SkipPrevious, "上一首", Modifier.size(24.dp))
        }
        FilledIconButton(onClick = model::togglePlay, shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = scheme.tertiaryFixedDim, contentColor = scheme.onTertiaryFixed),
            modifier = Modifier.weight(1f).fillMaxHeight()) {
            Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if (model.playing) "暂停" else "播放", Modifier.size(28.dp))
        }
        FilledTonalIconButton(onClick = model::next, shape = CircleShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = scheme.primary, contentColor = scheme.onPrimary),
            modifier = Modifier.weight(1f).fillMaxHeight()) {
            Icon(Icons.Rounded.SkipNext, "下一首", Modifier.size(24.dp))
        }
    }
}
