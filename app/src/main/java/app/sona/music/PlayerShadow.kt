@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package app.sona.music

import android.graphics.Color
import android.graphics.Paint
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val MiniPlayerHeight = 64.dp

/** One caster for the whole player. The content can cross-fade in the shared overlay
 * without fading or cropping the shadow on the underlying full-window canvas. */
internal class PlayerShadow(
    private val back: BackPreviewState,
    private val backProgress: () -> Float
) : SharedTransitionScope.OverlayClip {
    var root: LayoutCoordinates? = null
    private var bounds by mutableStateOf(Rect.Zero)
    private val outline = Path()
    private val mask = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // After sharedBounds' scaling layer: measure the actual transformed bar in the
    // shared scope, not its 64dp lookahead size or an independently timed animation.
    fun trackBounds(): Modifier = Modifier.layout { measurable, constraints ->
        val bar = measurable.measure(constraints)
        val lookahead = isLookingAhead
        layout(bar.width, bar.height) {
            if (!lookahead) {
                val parent = root
                val child = coordinates
                if (parent != null && parent.isAttached && child != null && child.isAttached) {
                    bounds = parent.localBoundingBoxOf(child, clipBounds = false)
                }
            }
            bar.place(0, 0)
        }
    }

    fun clearBounds() { bounds = Rect.Zero }

    private fun Density.collapse(height: Float, fullHeight: Float): Float =
        ((fullHeight - height) / (fullHeight - MiniPlayerHeight.toPx()).coerceAtLeast(1f)).coerceIn(0f, 1f)

    private fun Density.radius(fraction: Float, rect: Rect): Float {
        // On gesture commit the screen is already rounded. Carry that radius into the
        // morph instead of snapping to square as soon as the first pixel moves.
        val gesture = backProgress()
        val start = if (gesture > 0f) back.cornerRadius(p = gesture).toPx() else 0f
        val end = MiniPlayerHeight.toPx() * .5f
        return minOf(start + (end - start) * fraction, rect.minDimension * .5f)
    }

    // Both ends of the morph use the same rounded edge, independent of the artwork shape.
    override fun getClipPath(
        sharedContentState: SharedTransitionScope.SharedContentState,
        bounds: Rect,
        layoutDirection: LayoutDirection,
        density: Density
    ): Path? {
        val height = root?.size?.height?.toFloat() ?: return null
        val radius = with(density) { radius(collapse(bounds.height, height), bounds) }
        outline.rewind()
        outline.addRoundRect(RoundRect(bounds, CornerRadius(radius)))
        return outline
    }

    fun DrawScope.drawShadow(rich: Boolean, sheet: Float) {
        val gesture = backProgress()
        val rect = if (!bounds.isEmpty) bounds else {
            if (gesture <= 0f || !rich) return
            Rect(0f, 0f, size.width, size.height)
        }
        val progress = collapse(rect.height, size.height)
        // Reduced motion slides the page rather than resizing the mini player.
        val amount = if (rich) progress + (1f - progress) * gesture * .25f
            else (1f - sheet).coerceIn(0f, 1f)
        if (amount <= 0f) return
        val t = (amount / .8f).coerceIn(0f, 1f)
        val opacity = t * t * (3f - 2f * t)
        val transform = pageTransform(size.width, 8.dp.toPx(), gesture, back.direction,
            scaleAmount = if (rich) .1f else 0f)
        val corner = radius(progress, rect)

        // Mirror the predictive-back transform outside its clip. Draw only the exterior
        // so that neither shadow darkens the player during the shared content cross-fade.
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        try {
            canvas.translate(transform.translationX, 0f)
            canvas.scale(transform.scale, transform.scale, size.width / 2f, size.height / 2f)
            mask.rewind()
            mask.addRoundRect(RoundRect(rect, CornerRadius(corner)))
            canvas.clipOutPath(mask.asAndroidPath())
            fun cast(blur: Float, offset: Float, alpha: Float) {
                val intensity = (alpha * opacity * 255).roundToInt()
                if (intensity == 0) return
                paint.setShadowLayer(blur, 0f, offset, Color.argb(intensity, 0, 0, 0))
                canvas.drawRoundRect(rect.left, rect.top, rect.right, rect.bottom, corner, corner, paint)
            }
            cast(16.dp.toPx(), 4.dp.toPx(), .10f)
            cast(4.dp.toPx(), 2.dp.toPx(), .08f)
        } finally {
            canvas.restoreToCount(save)
        }
    }
}
