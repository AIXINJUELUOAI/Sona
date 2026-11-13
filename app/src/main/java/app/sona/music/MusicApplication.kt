package app.sona.music

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class MusicApplication : Application() {
    // Played audio stays on disk for a month; the age replaces the old size cap.
    internal val audioCache by lazy {
        SimpleCache(File(cacheDir, "audio"), AudioRetention(TimeUnit.DAYS.toMillis(30)),
            StandaloneDatabaseProvider(this)).also { pruneExpired(it, TimeUnit.DAYS.toMillis(30)) }
    }
    internal val artistCache by lazy { ArtistCache(this) }
    internal val quality by lazy { PlaybackQuality(this) }
    internal val output by lazy { PlaybackOutput(this) }
    internal val floatingLyrics by lazy { FloatingLyricsController(this) }
    internal val favorites by lazy { MusicFavorites(this) }
    val settings by lazy { MusicSettings(this) }
    val api by lazy { NeteaseApi({ settings.cookie }, { settings.cookie = it }) }
}

/**
 * Keeps every cached track for [lifetimeMillis] and never evicts on size. Files are touched when
 * read so a song played again restarts its month instead of expiring from its download date.
 */
@androidx.media3.common.util.UnstableApi
private class AudioRetention(private val lifetimeMillis: Long) : CacheEvictor {
    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = Unit
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) = Unit
    override fun onSpanAdded(cache: Cache, span: CacheSpan) = touch(span)
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) = Unit
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = touch(newSpan)

    private fun touch(span: CacheSpan) { span.file?.setLastModified(System.currentTimeMillis()) }
}

/** Drops what the last month never played. Best effort: a failed sweep only costs disk space. */
@androidx.media3.common.util.UnstableApi
private fun pruneExpired(cache: Cache, lifetimeMillis: Long) {
    val cutoff = System.currentTimeMillis() - lifetimeMillis
    runCatching {
        for (key in cache.keys.toList()) {
            val spans = cache.getCachedSpans(key)
            if (spans.isEmpty()) continue
            val lastUse = spans.maxOf { it.file?.lastModified() ?: 0L }
            if (lastUse < cutoff) spans.forEach { cache.removeSpan(it) }
        }
    }
}
