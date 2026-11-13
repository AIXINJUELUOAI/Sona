@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package app.sona.music

import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@UnstableApi
@Composable
fun PlayerScreen(model: MusicViewModel, shared: SharedTransitionScope, visibility: AnimatedVisibilityScope,
    coverShape: Shape, styleSwitchEnabled: Boolean) {
    val motion = MaterialTheme.motionScheme
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val safePadding = WindowInsets.safeDrawing.asPaddingValues()
    val availableHeight = maxHeight - safePadding.calculateTopPadding() - safePadding.calculateBottomPadding()
    // Keep the full-height player on its established anchors. Grouped content is only for
    // constrained windows; it must not reposition metadata on the normal full-screen page.
    val compactWindow = availableHeight < 664.dp || availableHeight < maxWidth * 1.8f
    val headerButtonSize = 48.dp
    val headerContentHeight = maxOf(headerButtonSize, with(LocalDensity.current) {
        MaterialTheme.typography.titleLarge.lineHeight.toDp() + MaterialTheme.typography.bodySmall.lineHeight.toDp()
    } + 2.dp)
    val headerHeight = if (compactWindow) maxOf(56.dp, headerContentHeight) else 64.dp
    val headerBottomInset = ((headerHeight - headerContentHeight) / 2).coerceAtLeast(0.dp)
    // Style changes need their own clock: the seekable expansion transition is idle
    // after opening and cannot drive child animations when only boldPlayer changes.
    val classicTitleState = remember {
        MutableTransitionState(visibility.transition.currentState == EnterExitState.Visible && !model.boldPlayer)
    }
    val boldTitleState = remember {
        MutableTransitionState(visibility.transition.currentState == EnterExitState.Visible && model.boldPlayer)
    }
    classicTitleState.targetState = visibility.transition.targetState == EnterExitState.Visible && !model.boldPlayer
    boldTitleState.targetState = visibility.transition.targetState == EnterExitState.Visible && model.boldPlayer
    val classicTitle = rememberTransition(classicTitleState, label = "classic-player-title")
    val boldTitle = rememberTransition(boldTitleState, label = "bold-player-title")
    val backPreview = rememberBackPreview(
        enabled = model.playerExpanded && model.lyricsVisible && !model.queueVisible && !model.outputVisible && model.detailSong == null,
        onBack = { model.lyricsVisible = false })
    val lyricsTransition = androidx.compose.animation.core.updateTransition(model.lyricsVisible, label = "player-lyrics")
    val lyricsOnScreen = lyricsTransition.currentState || lyricsTransition.targetState
    val dim by lyricsTransition.animateFloat({ androidx.compose.animation.core.tween(PageMotionDuration,
        easing = androidx.compose.animation.core.FastOutSlowInEasing) }, label = "lyrics-backdrop-dim") { if (it) 1f else 0f }
    @Composable fun Header(showLyrics: Boolean) {
        Row(Modifier.fillMaxWidth().height(headerHeight), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(modifier = Modifier.size(headerButtonSize),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = scheme.onPrimary.copy(alpha = .7f), contentColor = scheme.primary),
                onClick = { if (showLyrics) model.lyricsVisible = false else model.playerExpanded = false }) {
                Icon(Icons.Rounded.KeyboardArrowDown, if (showLyrics) "返回播放页" else "收起播放器")
            }
            if (!showLyrics) {
                Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                with(shared) {
                    classicTitle.AnimatedVisibility({ it }, enter = EnterTransition.None, exit = ExitTransition.None) {
                    MarqueeTitle(model.current?.title.orEmpty(),
                        Modifier.fillMaxWidth()
                            .sharedBounds(rememberSharedContentState("title:${model.current?.id}"), this,
                                enter = fadeIn(tween(300)), exit = fadeOut(tween(300)),
                                boundsTransform = { _, _ -> tween(300) },
                                resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Fit, Alignment.TopStart))
                            .testTag("player-title").clickable { model.current?.let(model::showDetails) })
                    }
                }
                AnimatedVisibility(!model.boldPlayer, enter = fadeIn(tween(300)), exit = fadeOut(tween(300))) {
                Text(model.current?.artist.orEmpty(), modifier = Modifier.clickable { model.current?.let { model.showArtist(it) } }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = scheme.primary.copy(alpha = .8f))
                }
                }
            } else Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(model.current?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = scheme.primary)
                Text(model.current?.artist.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = scheme.primary.copy(alpha = .8f))
            }
            PlayerTopActions(onOutput = { model.queueVisible = false; model.outputVisible = true },
                onQueue = { model.outputVisible = false; model.queueVisible = true })
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().background(scheme.primaryContainer)) {
        // Retain the real player beneath lyrics; do not rebuild it or expose its controls mid-gesture.
        Column(Modifier.fillMaxSize().background(scheme.primaryContainer)
            .then(if (lyricsOnScreen) Modifier.backPreviewBackdrop("lyrics-backdrop-player") { dim }
                else Modifier.testTag("now-playing-page"))
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp)) {
            Header(false)
            Box(Modifier.weight(1f)) {
                NowPlaying(model, shared, visibility, coverShape, boldTitle, headerBottomInset, compactWindow,
                    // The seekable/shared animation clocks are not interaction state.
                    // Gate on the actual page and overlays so a finished-looking player stays tappable.
                    canSwitchStyle = styleSwitchEnabled && !lyricsOnScreen && !model.queueVisible && !model.outputVisible)
            }
        }
        lyricsTransition.AnimatedVisibility({ it }, modifier = Modifier.fillMaxSize(),
            enter = EnterTransition.None, exit = ExitTransition.None) {
            val phase = pageMotionProgress()
            Column(Modifier.fillMaxSize().backPreview(backPreview, travel = phase).background(scheme.primaryContainer)
                .testTag("lyrics-page").windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp)) {
                Header(true)
                Box(Modifier.weight(1f)) { LyricsContent(model) }
                Row(Modifier.padding(top = 8.dp, bottom = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledIconToggleButton(checked = model.playing, onCheckedChange = { model.togglePlay() },
                        shapes = IconButtonDefaults.toggleableShapes(shape = CircleShape, pressedShape = CircleShape, checkedShape = CircleShape),
                        modifier = Modifier.size(56.dp)) {
                        Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (model.playing) "暂停" else "播放")
                    }
                    SeekControl(model, Modifier.weight(1f))
                }
            }
        }
    }
    }
}

private const val TitleMarqueeDelayMillis = 1800
private val TitleMarqueeVelocity = 28.dp
// Wide enough that the last glyph dissolves instead of being cut by a hard line.
private val TitleFadeWidth = 24.dp
// 24dp at 28dp/s: the leading fade is complete once the first glyph has cleared it.
private const val TitleFadeRampMillis = 860

/**
 * One-line title ticker with soft edges: the trailing edge always fades out, the leading edge only
 * once the ticker has started, so a short resting title keeps its first glyph solid.
 *
 * Both fades are painted by the title itself rather than by sibling overlays. A sibling is not part
 * of the shared element, so it is skipped while the title cross-fades in the transition overlay and
 * only covers the text once the transition lands: that read as a mask snapping over the last glyph.
 * The width is measured during composition for the same reason, instead of via onTextLayout, which
 * leaves a new title without its fade for the first frames.
 */
@Composable
private fun MarqueeTitle(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.titleLarge.copy(color = scheme.primary, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth
        val natural = remember(text, style) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width }
        val overflowing = natural > available
        var ticking by remember(text) { mutableStateOf(false) }
        LaunchedEffect(text, overflowing) {
            ticking = false
            if (overflowing) { delay(TitleMarqueeDelayMillis.toLong()); ticking = true }
        }
        // Seeded from the measured width so the trailing fade exists on the title's first frame;
        // only a later width change (rotation, split screen) animates.
        val trailing = remember(text) { Animatable(if (overflowing) 1f else 0f) }
        LaunchedEffect(overflowing) { trailing.animateTo(if (overflowing) 1f else 0f, tween(200)) }
        // Recreated per title, so a new title starts with a clean leading edge instead of fading
        // the previous state out over the first glyph.
        val leading = remember(text) { Animatable(0f) }
        LaunchedEffect(ticking) {
            leading.animateTo(if (ticking) 1f else 0f, tween(TitleFadeRampMillis, easing = LinearEasing))
        }
        Text(text, modifier = modifier.fillMaxWidth()
            // Outside basicMarquee so the fade stays pinned to the edge while the text travels.
            .drawWithContent {
                drawContent()
                val width = TitleFadeWidth.toPx()
                val background = scheme.primaryContainer
                if (trailing.value > 0.01f) drawRect(
                    Brush.horizontalGradient(listOf(background.copy(alpha = 0f), background),
                        startX = size.width - width, endX = size.width), alpha = trailing.value)
                if (leading.value > 0.01f) drawRect(
                    Brush.horizontalGradient(listOf(background, background.copy(alpha = 0f)),
                        startX = 0f, endX = width), alpha = leading.value)
            }
            .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = TitleMarqueeDelayMillis,
                velocity = TitleMarqueeVelocity),
            maxLines = 1, softWrap = false, overflow = TextOverflow.Clip, style = style)
    }
}

@Composable
internal fun PlayerTopActions(onOutput: () -> Unit, onQueue: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = scheme.onPrimary.copy(alpha = .7f), contentColor = scheme.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        FilledTonalIconButton(onClick = onOutput, shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 8.dp, bottomEnd = 8.dp),
            colors = colors, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.SpeakerGroup, "媒体输出切换") }
        FilledTonalIconButton(onClick = onQueue, shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 24.dp, bottomEnd = 24.dp),
            colors = colors, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.QueueMusic, "播放队列") }
    }
}

@UnstableApi
@Composable
private fun NowPlaying(model: MusicViewModel, shared: SharedTransitionScope, visibility: AnimatedVisibilityScope, coverShape: Shape,
    boldTitle: Transition<Boolean>, headerBottomInset: Dp, compact: Boolean, canSwitchStyle: Boolean) {
    val song = model.current ?: return
    val displayedBold = model.boldPlayer
    val motion = MaterialTheme.motionScheme
    val scheme = MaterialTheme.colorScheme
    val playInteraction = remember { MutableInteractionSource() }
    val prevInteraction = remember { MutableInteractionSource() }
    val nextInteraction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val playPressed by playInteraction.collectIsPressedAsState()
    val playScale by animateFloatAsState(if (playPressed) .96f else 1f,
        motion.fastSpatialSpec(), label = "play-press-scale")
    val timeLineHeight = with(LocalDensity.current) { MaterialTheme.typography.labelLarge.lineHeight.toDp() }
    with(shared) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bottomPadding = if (compact) 16.dp else 28.dp
            val modeTopPadding = if (compact) 0.dp else 8.dp
            val seekHeight = (36.dp + timeLineHeight).coerceAtLeast(SeekControlHeight)
            val preferredControlHeight = (maxWidth * .9f - 16.dp) / 3 / 1.15f
            // In a short window, width alone makes the controls consume the cover's space.
            // Size both axes together; full-screen sizing keeps its existing formula.
            val controlHeight = if (compact) preferredControlHeight
                .coerceAtMost((maxHeight * .13f).coerceIn(56.dp, 72.dp)).coerceAtLeast(48.dp)
                else preferredControlHeight.coerceAtMost((maxHeight * .15f).coerceIn(64.dp, 96.dp))
            val compactRoom = ((controlHeight - 56.dp) / 16.dp).coerceIn(0f, 1f)
            val sectionSpacing = if (compact) 8.dp + 4.dp * compactRoom else 16.dp
            val modeBarHeight = if (compact) 48.dp + 4.dp * compactRoom else PlayerModeBarHeight
            val controlWidth = if (compact) (controlHeight * 1.15f * 3 + 16.dp).coerceAtMost(maxWidth * .9f)
                else maxWidth * .9f
            val playIconSize = if (compact) (controlHeight * .5f).coerceIn(32.dp, 36.dp) else 40.dp
            val skipIconSize = if (compact) playIconSize * .8f else 32.dp
            val compactModeBarWidth = (controlWidth * .9f).coerceIn(176.dp, 296.dp).coerceAtMost(maxWidth)
            val footerHeight = seekHeight + controlHeight + modeBarHeight +
                sectionSpacing * (if (compact) 2 else 3) + modeTopPadding + bottomPadding
            val contentHeight = (maxHeight - footerHeight).coerceAtLeast(0.dp)
            val contentInset = if (compact) ((contentHeight - maxWidth) / 2)
                .coerceIn(sectionSpacing, sectionSpacing * 1.5f) else 0.dp
            // Press feedback on the transport: the touched key gathers width while the other two
            // give way, and its corners tighten. Both follow the finger, so nothing lags the audio.
            val prevPressed by prevInteraction.collectIsPressedAsState()
            val nextPressed by nextInteraction.collectIsPressedAsState()
            // Hold the pressed shape for a beat after release so a quick tap still reads as a
            // deliberate press instead of a blink.
            val prevLatched = pressLatch(prevPressed)
            val nextLatched = pressLatch(nextPressed)
            val playLatched = pressLatch(playPressed)
            val anyTransportPressed = prevLatched || nextLatched || playLatched
            val weightSpec = motion.fastSpatialSpec<Float>()
            val prevWeight by animateFloatAsState(
                if (prevLatched) 1.12f else if (anyTransportPressed) .9f else 1f, weightSpec, label = "prev-weight")
            val playWeight by animateFloatAsState(
                if (playLatched) 1.12f else if (anyTransportPressed) .9f else 1f, weightSpec, label = "play-weight")
            val nextWeight by animateFloatAsState(
                if (nextLatched) 1.12f else if (anyTransportPressed) .9f else 1f, weightSpec, label = "next-weight")
            val cornerSpec = motion.fastSpatialSpec<Dp>()
            val prevCorner by animateDpAsState(
                if (prevLatched) controlHeight * .26f else controlHeight * .5f, cornerSpec, label = "prev-corner")
            val playCorner by animateDpAsState(
                if (playLatched) controlHeight * .26f else controlHeight * .5f, cornerSpec, label = "play-corner")
            val nextCorner by animateDpAsState(
                if (nextLatched) controlHeight * .26f else controlHeight * .5f, cornerSpec, label = "next-corner")
            Column(Modifier.fillMaxSize().padding(bottom = bottomPadding)) {
                SongHero(song, model.position, model.duration, Modifier.weight(1f).padding(vertical = contentInset),
                    buffering = model.buffering, coverShape = coverShape, classic = !displayedBold, compactWindow = compact,
                    compactSpacing = sectionSpacing,
                    onInfo = { model.showDetails(song) },
                    classicTopExtent = headerBottomInset,
                    classicBottomExtent = (if (compact) 0.dp else sectionSpacing) + SeekControlHeight / 2,
                    coverLyrics = if (model.coverLyrics && !displayedBold) ({ CoverLyrics(model, compact = compact) }) else null,
                    // Outgoing/shared artwork can still be drawn over the mini player.
                    // It must not accept the tap that opens the player again.
                    onCoverClick = if (canSwitchStyle && model.playerStyleMode == PlayerStyleMode.TapToSwitch)
                        ({ model.togglePlayerStyle(displayedBold) }) else null,
                    // Style changes animate the titles but do not match a second artwork node.
                    // Lift the whole moving cover so it stays above the title until both land.
                    artworkModifier = Modifier.renderInSharedTransitionScopeOverlay(zIndexInOverlay = 1f,
                        renderInOverlay = { isTransitionActive &&
                            visibility.transition.currentState == EnterExitState.Visible &&
                            visibility.transition.targetState == EnterExitState.Visible })
                        .sharedElement(rememberSharedContentState("art:${song.key}"), visibility,
                        boundsTransform = { _, _ -> motion.defaultSpatialSpec<Rect>() }, zIndexInOverlay = 1f),
                    titleTransition = boldTitle,
                    titleModifier = { titleVisibility ->
                        // Keep the continuous title move beneath the cover's transition layer.
                        Modifier.sharedBounds(rememberSharedContentState("title:${song.id}"), titleVisibility,
                            enter = fadeIn(tween(300)), exit = fadeOut(tween(300)),
                            boundsTransform = { _, _ -> tween(300) },
                            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Fit, Alignment.TopStart))
                    })
                if (!compact) Spacer(Modifier.height(sectionSpacing))
                // Both styles reserve the time row so switching never moves the controls.
                Box(Modifier.fillMaxWidth().height(seekHeight)) {
                    SeekControl(model, Modifier.fillMaxWidth().align(Alignment.TopCenter))
                    androidx.compose.animation.AnimatedVisibility(!model.boldPlayer, modifier = Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn(tween(300)), exit = fadeOut(tween(300))) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatTime(model.position), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                        Text(formatTime(model.duration), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                    }
                    }
                }
                Spacer(Modifier.height(sectionSpacing))
                Row(Modifier.width(controlWidth).align(Alignment.CenterHorizontally).height(controlHeight),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = model::previous, shape = RoundedCornerShape(prevCorner),
                        interactionSource = prevInteraction,
                        modifier = Modifier.weight(prevWeight).height(controlHeight),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary)) { Icon(Icons.Rounded.SkipPrevious, "上一首", Modifier.size(skipIconSize)) }
                    FilledIconButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                        model.togglePlay()
                    }, shape = RoundedCornerShape(playCorner), interactionSource = playInteraction,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = scheme.tertiaryFixedDim,
                            contentColor = scheme.onTertiaryFixed),
                        modifier = Modifier.weight(playWeight).height(controlHeight).graphicsLayer { scaleX = playScale; scaleY = playScale }
                            .sharedBounds(rememberSharedContentState("play-button"), visibility, boundsTransform = { _, _ -> motion.defaultSpatialSpec<Rect>() })) {
                        Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (model.playing) "暂停" else "播放", Modifier.size(playIconSize))
                    }
                    FilledTonalIconButton(onClick = model::next, shape = RoundedCornerShape(nextCorner),
                        interactionSource = nextInteraction,
                        modifier = Modifier.weight(nextWeight).height(controlHeight),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary)) { Icon(Icons.Rounded.SkipNext, "下一首", Modifier.size(skipIconSize)) }
                }
                Spacer(Modifier.height(sectionSpacing))
                PlayerModeBar(model.shuffled, model.repeat, model.isLiked(song), { model.setPlaybackMode(it, PlaybackOrigin.OutsideList) },
                    { model.lyricsVisible = true }, model::toggleLike,
                    Modifier.align(Alignment.CenterHorizontally).padding(top = modeTopPadding)
                        .then(if (compact) Modifier.width(compactModeBarWidth) else Modifier.widthIn(max = 296.dp).fillMaxWidth(.86f)),
                    height = modeBarHeight)
            }
        }
    }
}

/** Keeps a press visible briefly after the finger lifts, then lets the spring return. */
@Composable
private fun pressLatch(pressed: Boolean, holdMillis: Long = 140L): Boolean {
    var latched by remember { mutableStateOf(pressed) }
    LaunchedEffect(pressed) {
        if (pressed) latched = true
        else {
            delay(holdMillis)
            latched = false
        }
    }
    return latched
}

@Composable
internal fun SongHero(song: Song, position: Long, duration: Long,
    modifier: Modifier = Modifier, artworkModifier: Modifier = Modifier,
    titleModifier: @Composable (AnimatedVisibilityScope) -> Modifier = { Modifier }, buffering: Boolean = false,
    coverShape: Shape = MaterialShapes.Cookie9Sided.toShape(), classic: Boolean = false, onCoverClick: (() -> Unit)? = null,
    showMetadata: Boolean = true, coverHorizontalOffset: Dp = 12.dp, showPlaybackTime: Boolean = true,
    boldCoverLift: Dp = 16.dp, boldCoverScale: Float = 1f,
    compactBoldTitle: Boolean = false, compactWindow: Boolean = false, compactSpacing: Dp = 12.dp, onInfo: (() -> Unit)? = null,
    classicTopExtent: Dp = 0.dp, classicBottomExtent: Dp = 0.dp,
    coverLyrics: (@Composable () -> Unit)? = null,
    titleTransition: Transition<Boolean> = updateTransition(!classic, label = "hero-title")) {
    val title = remember(song.title) { playerTitle(song.title) }
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val topInset = if (compactBoldTitle || compactWindow) 0.dp else 12.dp
    LookaheadScope {
    val lookahead = this
    BoxWithConstraints(modifier.fillMaxWidth().padding(top = topInset)) {
        val boldCoverSize = if (compactWindow) (maxWidth * .48f).coerceAtMost(maxHeight * .50f)
            else if (compactBoldTitle) (maxWidth * .44f).coerceAtMost(maxHeight * .62f)
            else ((maxWidth * 0.70f).coerceAtMost(maxHeight * 0.58f) * boldCoverScale)
                .coerceAtMost(maxWidth * 0.70f).coerceAtMost(maxHeight)
        val lyricSpace = if (classic && coverLyrics != null) (if (compactWindow) 48.dp else 64.dp) else 0.dp
        val coverSize = if (classic) maxWidth.coerceAtMost((maxHeight - maxOf(if (compactWindow) 8.dp else 48.dp, lyricSpace)).coerceAtLeast(1.dp)) else boldCoverSize
        // Centre the whole group between visible header content and the seek track, including their layout insets.
        val coverTop = if (classic) ((maxHeight + classicBottomExtent - topInset - classicTopExtent - coverSize - lyricSpace) / 2)
            .coerceAtLeast(0.dp) else 0.dp
        val metaWidth = (maxWidth - boldCoverSize - 8.dp).coerceAtLeast(96.dp)
        // The landscape text group has its own column, so four-character titles can stay large.
        val titleFraction = when {
            compactBoldTitle -> 1f
            // A forced two-line break sizes itself from the column count, so the compact layout
            // can hand it the whole width instead of the short-title 70%.
            compactWindow && title.boldColumns != null -> 1f
            title.isShortCjk -> 0.70f
            // Seven-character titles keep the 4+3 break but size like five columns, matching 8-10-character titles.
            title.boldColumns == 4 -> 0.80f
            else -> 1f
        }
        // Restore the portrait title canvas independently of the cover's height.
        // Landscape measures its title beside the cover in the grouped layout below.
        // A broken title may run under the compact cover, so its size only has to keep the last
        // line mostly visible rather than the whole width; the cover overlaps it from the right.
        val compactCoverSide = if (compactWindow) minOf(maxWidth * .56f, maxHeight * .60f) else 0.dp
        val compactColumns = if (compactWindow) title.boldColumns else null
        val titleMaxFont = when {
            compactColumns != null -> {
                val visible = (maxWidth - compactCoverSide * .55f).coerceAtLeast(24.dp)
                minOf(maxWidth.value * .30f, visible.value / compactColumns, maxHeight.value * .26f)
                    .coerceAtLeast(24f).sp
            }
            compactWindow -> minOf(maxWidth.value * .28f,
                with(LocalDensity.current) { (maxHeight * .40f).toSp().value }).coerceAtLeast(24f).sp
            else -> (maxWidth.value * if (compactBoldTitle) .26f else .28f)
                .coerceIn(24f, if (compactBoldTitle) 102f else 110f).sp
        }
        val titleHeight = with(LocalDensity.current) { (titleMaxFont.value * 2.5f).sp.toDp() }
            .coerceAtMost(maxHeight * 0.78f)
        // Keep the existing CJK breaks and allow mixed-language names to wrap in the safe area.
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val titleMeasureStyle = MaterialTheme.typography.displayLarge
        val titleWidth = if (compactBoldTitle) (maxWidth - boldCoverSize - 12.dp).coerceAtLeast(1.dp)
            else maxWidth * titleFraction
        val singleLineFits = remember(title, titleMaxFont, titleWidth, density, measurer, titleMeasureStyle) {
            title.boldColumns == null && !title.isShortCjk && !title.isLongCjk &&
            '\n' !in title.boldText && measurer.measure(title.boldText,
                style = titleMeasureStyle.copy(fontSize = (titleMaxFont.value * .70f).coerceAtLeast(24f).sp,
                    fontWeight = FontWeight.Black), softWrap = false, maxLines = 1).size.width <=
                with(density) { titleWidth.toPx() }
        }
        val titleMaxLines = if (singleLineFits || (compactBoldTitle && title.isShortCjk && title.boldColumns == null)) 1
            else if (title.boldColumns != null) 2 else if (title.isLongCjk) if (title.main.codePointCount(0, title.main.length) > 10) 3 else 2 else 3
        @Composable fun Title(modifier: Modifier) {
        titleTransition.AnimatedVisibility({ it },
            modifier = modifier,
            enter = EnterTransition.None, exit = ExitTransition.None) {
        BasicText(title.boldText, modifier = titleModifier(this).then(if (onInfo != null) Modifier.clickable(onClick = onInfo) else Modifier)
            .then(if (compactBoldTitle || compactWindow) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
            .then(if (compactBoldTitle) Modifier.padding(bottom = 4.dp) else Modifier).testTag("player-title"),
            style = MaterialTheme.typography.displayLarge.copy(color = scheme.primary,
                platformStyle = if (compactBoldTitle || compactWindow) PlatformTextStyle(includeFontPadding = true)
                    else MaterialTheme.typography.displayLarge.platformStyle,
                fontWeight = FontWeight.Black, lineHeight = TextUnit.Unspecified),
            maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = titleMaxFont, stepSize = 2.sp))
        }
        }
        @Composable fun Metadata(modifier: Modifier) {
        Column(modifier,
            horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (title.version.isNotBlank()) Text(title.version, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
                Text(song.artist, modifier = if (onInfo != null) Modifier.clickable(onClick = onInfo) else Modifier, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (song.album.isNotBlank()) {
                    Text(song.album, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
                if (showPlaybackTime) BasicText("${formatTime(position)} / ${formatTime(duration)}", Modifier.fillMaxWidth(), maxLines = 1,
                    style = MaterialTheme.typography.headlineSmall.copy(color = scheme.onSurface, fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Start),
                    autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 25.sp))
        }
        }
        @Composable fun Cover(modifier: Modifier) {
        Box(modifier.then(artworkModifier)
            .clip(coverShape).then(if (onCoverClick != null) Modifier.clickable(onClickLabel = "切换播放页样式", onClick = onCoverClick) else Modifier)
            .testTag("player-artwork")) {
            BufferingArtwork(song, buffering, coverShape, Modifier.fillMaxSize())
        }
        }
        if (compactWindow) {
            Layout(modifier = Modifier.fillMaxSize(), content = {
                Box { Title(Modifier.fillMaxWidth()) }
                Box {
                    AnimatedVisibility(!classic && showMetadata, enter = fadeIn(tween(300)), exit = fadeOut(tween(300))) {
                        Metadata(Modifier.fillMaxWidth())
                    }
                }
                Cover(Modifier.animateBounds(lookahead, boundsTransform = { _, _ -> motion.defaultSpatialSpec() }))
                Box { coverLyrics?.invoke() }
            }) { children, limits ->
                val width = limits.maxWidth
                val height = limits.maxHeight
                val gap = compactSpacing.roundToPx()
                val boldSide = minOf((width * .56f).roundToInt(), (height * .60f).roundToInt(),
                    (width - 96.dp.roundToPx() - gap).coerceAtLeast(0))
                val metadata = children[1].measure(Constraints(
                    maxWidth = (width - boldSide - gap).coerceAtLeast(0), maxHeight = height))
                // Bold keeps the full-screen anchoring: the cover sits on the bottom edge and the
                // title's last line runs under it, so the title is not squeezed into the leftover
                // height the cover leaves behind.
                val titleRoom = (if (classic) height - maxOf(boldSide, metadata.height) - gap
                    else height - metadata.height - gap).coerceAtLeast(0)
                val heading = children[0].measure(Constraints(maxWidth = (width * titleFraction).roundToInt(), maxHeight = titleRoom))

                val hasLyrics = coverLyrics != null
                val lyricHeight = if (hasLyrics) children[3].maxIntrinsicHeight(width) else 0
                val lyricGap = if (hasLyrics) gap else 0
                // The seek track sits below its layout edge. Reserve the centring offset before
                // sizing the cover, otherwise a height-filling group cannot move to the midpoint.
                val centreOffset = classicBottomExtent.roundToPx() - classicTopExtent.roundToPx()
                val classicHeightLimit = (height - abs(centreOffset)).coerceAtLeast(0)
                val stackedSide = minOf(width, (classicHeightLimit - lyricHeight - lyricGap).coerceAtLeast(0))
                // When a short window cannot stack a readable cover and two lyric lines, place the
                // same pieces next to each other instead of squeezing the controls or clipping them.
                val lyricsBesideCover = hasLyrics && width >= 280.dp.roundToPx() &&
                    stackedSide < minOf(160.dp.roundToPx(), (width * .55f).roundToInt())
                val classicSide = if (lyricsBesideCover)
                    minOf(classicHeightLimit, (width - 160.dp.roundToPx() - gap).coerceAtLeast(0)) else stackedSide
                val lyricWidth = if (lyricsBesideCover) (width - classicSide - gap).coerceAtLeast(0) else classicSide
                val lyrics = children[3].measure(Constraints(minWidth = lyricWidth, maxWidth = lyricWidth,
                    maxHeight = if (lyricsBesideCover) classicHeightLimit else (classicHeightLimit - classicSide - lyricGap).coerceAtLeast(0)))
                val side = if (classic) classicSide else boldSide
                val artwork = children[2].measure(Constraints.fixed(side, side))
                val classicHeight = if (lyricsBesideCover) maxOf(classicSide, lyrics.height)
                    else classicSide + lyricGap + lyrics.height
                // Centre between the visible header and seek track, accounting for their own insets.
                val classicTop = ((height - classicHeight + centreOffset) / 2)
                    .coerceIn(0, (height - classicHeight).coerceAtLeast(0))
                layout(width, height) {
                    heading.placeRelative(0, 0)
                    // Match the full-screen BottomStart anchor without moving the title or cover.
                    metadata.placeRelative(0, height - metadata.height)
                    if (classic) {
                        if (lyricsBesideCover) {
                            artwork.placeRelative(0, classicTop + (classicHeight - side) / 2)
                            lyrics.placeRelative(side + gap, classicTop + (classicHeight - lyrics.height) / 2)
                        } else {
                            val left = (width - side) / 2
                            artwork.placeRelative(left, classicTop)
                            lyrics.placeRelative(left, classicTop + side + lyricGap)
                        }
                    } else {
                        artwork.placeRelative(width - side, (height - side).coerceAtLeast(0))
                    }
                }
            }
        } else if (compactBoldTitle) {
            // Wrap the title and metadata together. Bottom alignment brings the cover beside
            // the information group instead of pinning three separate pieces to the pane's corners.
            Row(Modifier.fillMaxWidth().align(Alignment.CenterStart),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Title(Modifier.fillMaxWidth().weight(1f, fill = false))
                    if (showMetadata) Metadata(Modifier.fillMaxWidth())
                }
                Cover(Modifier.size(boldCoverSize))
            }
        } else {
            Title(Modifier.fillMaxWidth(titleFraction).height(titleHeight))
            AnimatedVisibility(!classic && showMetadata, modifier = Modifier.align(Alignment.BottomStart).width(metaWidth),
                enter = fadeIn(tween(300)), exit = fadeOut(tween(300))) {
                Metadata(Modifier.fillMaxWidth())
            }
            val coverLift = if (classic) 0.dp else boldCoverLift
            Cover(Modifier.align(if (classic) Alignment.TopCenter else Alignment.BottomEnd)
                .animateBounds(lookahead, boundsTransform = { _, _ -> motion.defaultSpatialSpec() })
                .offset(x = if (classic) 0.dp else coverHorizontalOffset, y = coverTop - coverLift).size(coverSize))
            if (classic && coverLyrics != null) Box(Modifier.align(Alignment.TopCenter)
                .width(if (compactWindow) maxWidth else coverSize)
                .offset(y = coverTop + coverSize + if (compactWindow) 8.dp else 12.dp)) { coverLyrics() }
        }
    }
    }
}

@UnstableApi
@Composable
internal fun CoverLyrics(model: MusicViewModel, modifier: Modifier = Modifier, compact: Boolean = false) {
    val lines = model.lyrics
    val active = activeLyric(lines, model.position).coerceAtLeast(0)
    val current = lines.getOrNull(active)
    val first = current?.text.orEmpty()
    val second = current?.translation?.takeIf { it.isNotBlank() }
        ?: lines.getOrNull(active + 1)?.text.orEmpty()
    Column(modifier.fillMaxWidth().then(if (compact) Modifier.heightIn(min = 52.dp) else Modifier.height(52.dp)), horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        Text(first, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Start,
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(second, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Start,
            color = MaterialTheme.colorScheme.primary.copy(alpha = .65f), style = MaterialTheme.typography.bodyMedium)
    }
}

private val PlayerModeBarHeight = 58.dp

@Composable
internal fun PlayerModeBar(shuffled: Boolean, repeat: Int, liked: Boolean, onMode: (PlaybackMode) -> Unit,
    onLyrics: () -> Unit, onLike: () -> Unit, modifier: Modifier = Modifier, height: Dp = PlayerModeBarHeight) {
    val scheme = MaterialTheme.colorScheme
    val barHeight = height.coerceAtLeast(48.dp)
    val scale = barHeight / PlayerModeBarHeight
    val frameInset = 5.dp * scale
    // Compact segments keep a full-height touch target around the smaller visual fill.
    val touchInset = if (barHeight < PlayerModeBarHeight) frameInset else 0.dp
    val outerInset = frameInset - touchInset
    val segmentHeight = barHeight - outerInset * 2
    val edgeRadius = (segmentHeight - touchInset * 2) / 2
    val mode = when {
        shuffled -> PlaybackMode.Shuffle
        repeat == Player.REPEAT_MODE_ONE -> PlaybackMode.RepeatOne
        repeat == Player.REPEAT_MODE_ALL -> PlaybackMode.RepeatAll
        else -> PlaybackMode.Sequential
    }
    val icon = when (mode) {
        PlaybackMode.Shuffle -> Icons.Rounded.Shuffle
        PlaybackMode.RepeatOne -> Icons.Rounded.RepeatOne
        PlaybackMode.RepeatAll -> Icons.Rounded.Repeat
        PlaybackMode.Sequential -> Icons.Rounded.ArrowForward
    }
    // Fade the whole cluster once instead of per element: alpha on the group keeps the fills and
    // the track in the same relationship, while per-element alpha would muddy them against the track.
    Row(modifier.alpha(.85f), horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalAlignment = Alignment.CenterVertically) {
        // Both state segments share the playback-mode fill, so the bottom row stays one colour;
        // the neutral track keeps them from competing with the transport row above.
        Box(Modifier.weight(1f).background(scheme.surfaceContainerLowest.copy(alpha = .7f), CircleShape)
            .padding(horizontal = frameInset, vertical = outerInset)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp * scale)) {
            ModeSegment(mode != PlaybackMode.Sequential, icon, mode.label, {
                onMode(when (mode) {
                    PlaybackMode.Sequential -> PlaybackMode.RepeatOne
                    PlaybackMode.RepeatOne -> PlaybackMode.RepeatAll
                    PlaybackMode.RepeatAll -> PlaybackMode.Shuffle
                    PlaybackMode.Shuffle -> PlaybackMode.Sequential
                })
            }, Modifier.weight(1f), scheme.primaryFixed, scheme.onPrimaryFixed, startRadius = edgeRadius, description = "播放模式",
                height = segmentHeight, verticalInset = touchInset, iconSize = 24.dp * scale)
            ModeSegment(liked, if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "喜欢", onLike,
                Modifier.weight(1f), scheme.primaryFixed, scheme.onPrimaryFixed, endRadius = edgeRadius,
                height = segmentHeight, verticalInset = touchInset, iconSize = 24.dp * scale)
        }
        }
        // The capsule's recipe, wrapped into a circle: track-coloured disc, 5dp inset, glass chip.
        // A glass fill alone would show the page colour through it and read as purple.
        Surface(onClick = onLyrics, modifier = Modifier.size(barHeight), shape = CircleShape,
            color = scheme.surfaceContainerLowest.copy(alpha = .7f), contentColor = scheme.primary) {
            Box(Modifier.fillMaxSize().padding(frameInset)
                .background(scheme.onSurface.copy(alpha = .07f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Subtitles, "打开歌词", Modifier.size(24.dp * scale))
            }
        }
    }
}

@Composable
private fun ModeSegment(active: Boolean, icon: ImageVector, status: String, onClick: () -> Unit,
    modifier: Modifier, activeColor: androidx.compose.ui.graphics.Color, activeContent: androidx.compose.ui.graphics.Color,
    startRadius: Dp? = null, endRadius: Dp? = null, description: String = status,
    height: Dp = 48.dp, verticalInset: Dp = 0.dp, iconSize: Dp = 24.dp) {
    val scale = iconSize / 24.dp
    val radius by animateDpAsState((if (active) 16.dp else 8.dp) * scale, MaterialTheme.motionScheme.fastSpatialSpec(), label = "mode-shape")
    val background by animateColorAsState(if (active) activeColor else MaterialTheme.colorScheme.onSurface.copy(alpha = .07f),
        MaterialTheme.motionScheme.fastEffectsSpec(), label = "mode-color")
    // The icon colour has to travel with the fill, or a filled heart turns dark on a still-dark
    // segment for the length of the transition and reads as if it vanished and came back.
    val content by animateColorAsState(if (active) activeContent else MaterialTheme.colorScheme.onSurface,
        MaterialTheme.motionScheme.fastEffectsSpec(), label = "mode-content")
    val shape = RoundedCornerShape(topStart = startRadius ?: radius, bottomStart = startRadius ?: radius,
        topEnd = endRadius ?: radius, bottomEnd = endRadius ?: radius)
    val interaction = remember { MutableInteractionSource() }
    Box(modifier.height(height.coerceAtLeast(48.dp)).semantics { stateDescription = status }
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)) {
    Surface(shape = shape, color = background,
        contentColor = content,
        modifier = Modifier.fillMaxSize().padding(vertical = verticalInset).clip(shape).indication(interaction, ripple())) {
        Column(Modifier.padding(vertical = 8.dp * scale, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(icon, description, Modifier.size(iconSize))
        }
    }
    }
}

@UnstableApi
@Composable
fun SeekControl(model: MusicViewModel, modifier: Modifier = Modifier) {
    WaveSeekBar(model.position, model.duration, model.playing, !model.buffering, model::seek, modifier, model.current?.id)
}

@UnstableApi
@Composable
internal fun LyricsContent(model: MusicViewModel, compact: Boolean = false,
    onManualScrollChanged: ((Boolean) -> Unit)? = null) {
    val songKey = model.current?.key
    val local = model.current?.isLocal == true
    val lines = model.lyrics
    val active = activeLyric(lines, model.position)
    val state = rememberLazyListState()
    val plainState = rememberScrollState()
    val plain = model.plainLyrics.isNotBlank()
    val interactionSource = if (plain) plainState.interactionSource else state.interactionSource
    val dragging by interactionSource.collectIsDraggedAsState()
    val scrolling = if (plain) plainState.isScrollInProgress else state.isScrollInProgress
    var manualScroll by remember(songKey, plain) { mutableStateOf(false) }
    val scrollCallback by rememberUpdatedState(onManualScrollChanged)
    LaunchedEffect(dragging, scrolling, songKey, plain) {
        if (dragging) manualScroll = true
        scrollCallback?.invoke(manualScroll && (dragging || scrolling))
        if (!dragging && !scrolling) manualScroll = false
    }
    DisposableEffect(songKey, plain) {
        onDispose { scrollCallback?.invoke(false) }
    }
    var follow by remember(songKey) { mutableStateOf(true) }
    LaunchedEffect(dragging) {
        if (dragging) follow = false
    }
    LaunchedEffect(follow, dragging, scrolling) {
        if (!follow && !dragging && !scrolling) { delay(3000); follow = true }
    }
    LaunchedEffect(songKey) { plainState.scrollTo(0) }
    Column(Modifier.fillMaxSize()) {
        if (model.lyricsLoading) Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { LoadingIndicator() }
        else if (model.plainLyrics.isNotBlank()) key(songKey, model.plainLyrics) {
            LyricsViewport(compact) {
                Column(Modifier.fillMaxSize()
                    .verticalScroll(plainState).padding(top = if (compact) 16.dp else 48.dp, bottom = if (compact) 24.dp else 64.dp)) {
                    Text(model.plainLyrics, style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                        lineHeight = if (compact) 30.sp else 36.sp,
                        modifier = Modifier.testTag("plain-lyrics"))
                }
            }
        }
        else if (lines.isEmpty() && compact) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Lyrics, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                Text(if (model.lyricsError != null) "歌词加载失败" else "暂无歌词", color = MaterialTheme.colorScheme.primary)
                if (model.lyricsError != null) TextButton(onClick = { model.current?.let { model.loadLyrics(it.id) } }) { Text("重试") }
            }
        }
        else if (lines.isEmpty()) EmptyState(if (local) "未找到本地歌词" else "让音乐说话",
            model.lyricsError ?: if (local) "这首歌曲没有检测到内嵌歌词或可用的本地 LRC。" else "这首歌曲暂时没有歌词", Icons.Rounded.Lyrics,
            if (model.lyricsError != null) "重试" else null) {
                model.current?.let { model.loadLyrics(it.id) }
            }
        else {
            LyricsViewport(compact) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                // Half-viewport padding lets even the first and last lyric reach the centre.
                val centrePadding = maxHeight / 2
                var positioned by remember(songKey) { mutableStateOf(false) }
                LaunchedEffect(active, follow, songKey, constraints.maxWidth, constraints.maxHeight, lines) {
                    if (!follow || dragging) return@LaunchedEffect
                    val target = active.coerceIn(0, lines.lastIndex)
                    snapshotFlow { state.layoutInfo }.first {
                        it.totalItemsCount == lines.size && it.viewportSize.height > 0
                    }
                    if (!positioned) state.scrollToItem(target)
                    else if (state.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                        val layout = state.layoutInfo
                        val estimatedHeight = layout.visibleItemsInfo.firstOrNull()?.size ?: 0
                        val centre = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
                        state.animateScrollToItem(target, (estimatedHeight / 2f - centre).roundToInt())
                    }
                    val layout = state.layoutInfo
                    val item = layout.visibleItemsInfo.firstOrNull { it.index == target } ?: return@LaunchedEffect
                    val distance = item.offset + item.size / 2f -
                        (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
                    if (abs(distance) > 1f) {
                        if (positioned) state.animateScrollBy(distance, tween(420, easing = FastOutSlowInEasing))
                        else state.scrollBy(distance)
                    }
                    positioned = true
                }
                LazyColumn(state = state, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = centrePadding),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 24.dp)) {
                    itemsIndexed(lines, key = { index, line -> "$songKey:${line.timeMs}:$index" }) { index, line ->
                        val color by animateColorAsState(if (index == active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                            tween(320, easing = FastOutSlowInEasing), label = "lyric-highlight")
                        val scale by animateFloatAsState(if (index == active) 1f else if (compact) 19f / 24f else 23f / 28f,
                            tween(320, easing = FastOutSlowInEasing), label = "lyric-emphasis")
                        Column(Modifier.fillMaxWidth().clickable { model.seek(line.timeMs); follow = true }.padding(vertical = 4.dp)) {
                            // Scale the drawing, keeping measured line breaks/heights stable while highlighting.
                            Text(line.text, modifier = Modifier.graphicsLayer {
                                scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, .5f)
                            }, color = color, fontSize = if (compact) 24.sp else 28.sp,
                                lineHeight = if (compact) 30.sp else 34.sp, fontWeight = FontWeight.Bold)
                            if (line.translation.isNotBlank()) Text(line.translation, Modifier.padding(top = 6.dp), color = color, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                }
            }
        }
    }
}

/** Fades lyrics into the page colour at both edges instead of clipping them on a hard line. */
@Composable
private fun ColumnScope.LyricsViewport(compact: Boolean = false, content: @Composable () -> Unit) {
    val background = MaterialTheme.colorScheme.primaryContainer
    Box(Modifier.fillMaxWidth().weight(1f)) {
        content()
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(if (compact) 16.dp else 48.dp)
            .background(Brush.verticalGradient(listOf(background, background.copy(alpha = 0f)))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(if (compact) 24.dp else 64.dp)
            .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background))))
    }
}

@UnstableApi
@Composable
@Suppress("DEPRECATION")
fun QueueSheet(model: MusicViewModel) {
    val queue = model.queue
    val queueMediaIndices = model.queueMediaIndices
    val state = rememberLazyListState(initialFirstVisibleItemIndex = model.queueIndex.coerceAtLeast(0))
    val containerColor = BottomSheetDefaults.ContainerColor
    val bottomPadding = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + 16.dp
    ModalBottomSheet(onDismissRequest = { model.queueVisible = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = containerColor,
        // Keep the scrolling viewport edge-to-edge; reserve the bottom inset inside the list.
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = MaterialTheme.colorScheme.surface.luminance() > 0.5f,
            isAppearanceLightNavigationBars = containerColor.luminance() > 0.5f)) {
        SheetSystemBars(containerColor)
        val mode = when {
            model.shuffled -> PlaybackMode.Shuffle
            model.repeat == Player.REPEAT_MODE_ALL -> PlaybackMode.RepeatAll
            model.repeat == Player.REPEAT_MODE_ONE -> PlaybackMode.RepeatOne
            else -> PlaybackMode.Sequential
        }
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("接下来播放", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
                Text("${queue.size} 首 · ${mode.label}", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LocatePlayingButton(state, queue, model.current?.key, bottomInset = bottomPadding)
            FilledTonalIconButton(onClick = model::cycleQueueMode, shape = CircleShape,
                modifier = Modifier.size(48.dp).semantics { stateDescription = mode.label }) {
                Icon(when (mode) {
                    PlaybackMode.Shuffle -> Icons.Rounded.Shuffle
                    PlaybackMode.RepeatAll -> Icons.Rounded.Repeat
                    PlaybackMode.RepeatOne -> Icons.Rounded.RepeatOne
                    PlaybackMode.Sequential -> Icons.Rounded.ArrowDownward
                }, "切换播放模式，当前${mode.label}")
            }
        }
        LazyColumn(state = state, modifier = Modifier.fillMaxWidth().weight(1f, fill = false).scrollViewport(16.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(queue, key = { index, _ -> queueMediaIndices[index] }) { index, song ->
                val current = index == model.queueIndex
                val scheme = MaterialTheme.colorScheme
                SegmentedListItem(onClick = { model.selectQueue(index) },
                    modifier = Modifier.animateItem(),
                    shapes = if (current) ListItemDefaults.segmentedShapes(0, 1).copy(shape = outerCornerShape)
                        else ListItemDefaults.segmentedShapes(index, model.queue.size).copy(shape = segmentedOuterShape(index, model.queue.size)),
                    colors = ListItemDefaults.segmentedColors(
                        containerColor = if (current) scheme.primaryContainer else scheme.surfaceContainerHigh,
                        contentColor = if (current) scheme.onPrimaryContainer else scheme.onSurface,
                        supportingContentColor = if (current) scheme.onPrimaryContainer.copy(alpha = .8f) else scheme.onSurfaceVariant),
                    leadingContent = { Artwork(song.cover, Modifier.size(44.dp).clip(if (current) CircleShape else MaterialTheme.shapes.medium)) },
                    supportingContent = { Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = { SongInfoButton(song) }) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (current) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
