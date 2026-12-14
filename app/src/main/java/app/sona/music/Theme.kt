@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@file:SuppressLint("RestrictedApi")
package app.sona.music

import android.annotation.SuppressLint
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.SuccessResult
import com.google.android.material.color.utilities.ColorUtils
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.MathUtils
import com.google.android.material.color.utilities.QuantizerCelebi
import com.google.android.material.color.utilities.SchemeTonalSpot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
fun SonaTheme(appearance: String, content: @Composable (Boolean, ColorScheme) -> Unit) {
    val dark = when (appearance) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    val scheme = remember(dark, context) {
        if (Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else coverColorScheme(0xff73519a.toInt(), dark)
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        // Shared by app controls and nested player themes; keep shape/scale press feedback.
        CompositionLocalProvider(LocalRippleConfiguration provides null) { content(dark, scheme) }
    }
}

@Composable
fun rememberCoverScheme(cover: String?, dark: Boolean, fallback: ColorScheme, fadeMillis: Int = 600, player: Boolean = false): ColorScheme {
    val context = LocalContext.current
    val artwork = cover?.takeIf(String::isNotBlank)
    val revision = if (artwork?.startsWith("content://media/") == true) localArtworkRevision else 0L
    // Retain the last palette during decoding, then replace it even when extraction fails.
    val stored = remember(context, player) {
        if (player) context.getSharedPreferences("player-palette", android.content.Context.MODE_PRIVATE) else null
    }
    var seed by remember {
        mutableStateOf(artwork?.let { url ->
            CoverPaletteCache.get("$url:$revision") ?: stored?.takeIf { it.getString("cover", null) == url }
                ?.getInt("seed", 0)
        })
    }
    LaunchedEffect(artwork, revision, context) {
        val nextSeed = artwork?.let { coverPaletteSeed(context, "$it:$revision", it, revision) }
        ensureActive()
        seed = nextSeed
        if (nextSeed != null && stored != null && (stored.getString("cover", null) != artwork ||
                stored.getInt("seed", 0) != nextSeed)) {
            stored.edit().putString("cover", artwork).putInt("seed", nextSeed).apply()
        } else if (artwork == null) stored?.edit()?.clear()?.apply()
    }
    val target = remember(seed, dark, fallback, artwork) {
        if (artwork == null) fallback else seed?.let { coverColorScheme(it, dark) } ?: fallback
    }
    // Keep the last palette while the next cover loads, then cross-fade every role together.
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    val spec = tween<Float>(fadeMillis)
    LaunchedEffect(target) {
        if (target == to) return@LaunchedEffect
        from = lerpScheme(from, to, progress.value); to = target
        progress.snapTo(0f); progress.animateTo(1f, spec)
    }
    return if (progress.value >= 1f) to else lerpScheme(from, to, progress.value)
}

/** Seeds keyed by artwork identity; computing one costs a decode plus quantization. */
private object CoverPaletteCache {
    private const val Capacity = 24
    private val seeds = object : LinkedHashMap<String, Int>(Capacity, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>) = size > Capacity
    }
    @Synchronized fun get(key: String): Int? = seeds[key]
    @Synchronized fun put(key: String, seed: Int) { seeds[key] = seed }
}

/** Palette seed for one artwork, computed once and reused by the player and the sheet. */
internal suspend fun coverPaletteSeed(context: android.content.Context, key: String, cover: String, revision: Long): Int? {
    CoverPaletteCache.get(key)?.let { return it }
    val seed = try {
        val result = context.imageLoader.execute(artworkRequest(context, cover, revision).size(128).allowHardware(false).build())
        if (result !is SuccessResult) return null
        withContext(Dispatchers.Default) { coverSeed(result.drawable.toBitmap(128, 128)) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    if (seed != null) CoverPaletteCache.put(key, seed)
    return seed
}

private const val MonochromeSeed = 0xff808080.toInt()
private const val MinColorChroma = 8.0

private data class CoverSwatch(val color: Hct, val population: Int)

private fun coverSeed(bitmap: android.graphics.Bitmap): Int? {
    val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    val visible = pixels.filter { (it ushr 24) >= 128 }.toIntArray()
    if (visible.isEmpty()) return null

    val colorful = QuantizerCelebi.quantize(visible, 128).mapNotNull { (argb, population) ->
        val color = Hct.fromInt(argb)
        if (color.chroma >= MinColorChroma && color.tone in 8.0..96.0) CoverSwatch(color, population) else null
    }
    // A small logo or sharp accent should not color an otherwise grayscale cover.
    if (colorful.isEmpty() || colorful.sumOf { it.population } < visible.size * .05) return MonochromeSeed

    return colorful.maxBy { swatch ->
        val huePopulation = colorful.sumOf { other ->
            val distance = MathUtils.differenceDegrees(swatch.color.hue, other.color.hue)
            other.population * (1.0 - distance / 30.0).coerceAtLeast(0.0)
        }
        val chromaBonus = swatch.color.chroma.coerceAtMost(40.0) / 400.0
        huePopulation * (1.0 + chromaBonus) + swatch.population * .2
    }.color.toInt()
}

/** Keeps Tonal Spot's contrast and removes tint for near-monochrome artwork. */
fun coverColorScheme(seed: Int, dark: Boolean): ColorScheme {
    val source = Hct.fromInt(seed)
    val scheme = SchemeTonalSpot(source, dark, 0.0)
    val grayscale = source.chroma < MinColorChroma
    val roles = MaterialDynamicColors()
    // The player draws accents over primaryContainer, so keep its light/dark tone relationships.
    fun c(color: DynamicColor) = Color(if (grayscale) ColorUtils.argbFromLstar(color.getTone(scheme)) else color.getArgb(scheme))
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(roles.primary()), onPrimary = c(roles.onPrimary()),
        primaryContainer = c(roles.primaryContainer()), onPrimaryContainer = c(roles.onPrimaryContainer()),
        inversePrimary = c(roles.inversePrimary()),
        secondary = c(roles.secondary()), onSecondary = c(roles.onSecondary()),
        secondaryContainer = c(roles.secondaryContainer()), onSecondaryContainer = c(roles.onSecondaryContainer()),
        tertiary = c(roles.tertiary()), onTertiary = c(roles.onTertiary()),
        tertiaryContainer = c(roles.tertiaryContainer()), onTertiaryContainer = c(roles.onTertiaryContainer()),
        background = c(roles.background()), onBackground = c(roles.onBackground()),
        surface = c(roles.surface()), onSurface = c(roles.onSurface()),
        surfaceVariant = c(roles.surfaceVariant()), onSurfaceVariant = c(roles.onSurfaceVariant()),
        surfaceTint = c(roles.surfaceTint()), inverseSurface = c(roles.inverseSurface()), inverseOnSurface = c(roles.inverseOnSurface()),
        error = c(roles.error()), onError = c(roles.onError()), errorContainer = c(roles.errorContainer()), onErrorContainer = c(roles.onErrorContainer()),
        outline = c(roles.outline()), outlineVariant = c(roles.outlineVariant()), scrim = c(roles.scrim()),
        surfaceBright = c(roles.surfaceBright()), surfaceDim = c(roles.surfaceDim()),
        surfaceContainer = c(roles.surfaceContainer()), surfaceContainerHigh = c(roles.surfaceContainerHigh()),
        surfaceContainerHighest = c(roles.surfaceContainerHighest()), surfaceContainerLow = c(roles.surfaceContainerLow()),
        surfaceContainerLowest = c(roles.surfaceContainerLowest()),
        primaryFixed = c(roles.primaryFixed()), primaryFixedDim = c(roles.primaryFixedDim()),
        onPrimaryFixed = c(roles.onPrimaryFixed()), onPrimaryFixedVariant = c(roles.onPrimaryFixedVariant()),
        secondaryFixed = c(roles.secondaryFixed()), secondaryFixedDim = c(roles.secondaryFixedDim()),
        onSecondaryFixed = c(roles.onSecondaryFixed()), onSecondaryFixedVariant = c(roles.onSecondaryFixedVariant()),
        tertiaryFixed = c(roles.tertiaryFixed()), tertiaryFixedDim = c(roles.tertiaryFixedDim()),
        onTertiaryFixed = c(roles.onTertiaryFixed()), onTertiaryFixedVariant = c(roles.onTertiaryFixedVariant()))
}

private fun lerpScheme(a: ColorScheme, b: ColorScheme, t: Float): ColorScheme {
    fun l(x: Color, y: Color) = lerp(x, y, t)
    return b.copy(
        primary = l(a.primary, b.primary), onPrimary = l(a.onPrimary, b.onPrimary),
        primaryContainer = l(a.primaryContainer, b.primaryContainer), onPrimaryContainer = l(a.onPrimaryContainer, b.onPrimaryContainer),
        inversePrimary = l(a.inversePrimary, b.inversePrimary),
        secondary = l(a.secondary, b.secondary), onSecondary = l(a.onSecondary, b.onSecondary),
        secondaryContainer = l(a.secondaryContainer, b.secondaryContainer), onSecondaryContainer = l(a.onSecondaryContainer, b.onSecondaryContainer),
        tertiary = l(a.tertiary, b.tertiary), onTertiary = l(a.onTertiary, b.onTertiary),
        tertiaryContainer = l(a.tertiaryContainer, b.tertiaryContainer), onTertiaryContainer = l(a.onTertiaryContainer, b.onTertiaryContainer),
        background = l(a.background, b.background), onBackground = l(a.onBackground, b.onBackground),
        surface = l(a.surface, b.surface), onSurface = l(a.onSurface, b.onSurface),
        surfaceVariant = l(a.surfaceVariant, b.surfaceVariant), onSurfaceVariant = l(a.onSurfaceVariant, b.onSurfaceVariant),
        outline = l(a.outline, b.outline), outlineVariant = l(a.outlineVariant, b.outlineVariant),
        surfaceContainer = l(a.surfaceContainer, b.surfaceContainer), surfaceContainerHigh = l(a.surfaceContainerHigh, b.surfaceContainerHigh),
        surfaceContainerHighest = l(a.surfaceContainerHighest, b.surfaceContainerHighest), surfaceContainerLow = l(a.surfaceContainerLow, b.surfaceContainerLow),
        surfaceContainerLowest = l(a.surfaceContainerLowest, b.surfaceContainerLowest),
        primaryFixed = l(a.primaryFixed, b.primaryFixed), primaryFixedDim = l(a.primaryFixedDim, b.primaryFixedDim),
        onPrimaryFixed = l(a.onPrimaryFixed, b.onPrimaryFixed), onPrimaryFixedVariant = l(a.onPrimaryFixedVariant, b.onPrimaryFixedVariant),
        secondaryFixed = l(a.secondaryFixed, b.secondaryFixed), secondaryFixedDim = l(a.secondaryFixedDim, b.secondaryFixedDim),
        onSecondaryFixed = l(a.onSecondaryFixed, b.onSecondaryFixed), onSecondaryFixedVariant = l(a.onSecondaryFixedVariant, b.onSecondaryFixedVariant),
        tertiaryFixed = l(a.tertiaryFixed, b.tertiaryFixed), tertiaryFixedDim = l(a.tertiaryFixedDim, b.tertiaryFixedDim),
        onTertiaryFixed = l(a.onTertiaryFixed, b.onTertiaryFixed), onTertiaryFixedVariant = l(a.onTertiaryFixedVariant, b.onTertiaryFixedVariant))
}
