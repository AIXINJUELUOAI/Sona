package app.sona.music

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class MusicApplication : Application() {
    internal val audioCache by lazy {
        SimpleCache(File(cacheDir, "audio"), NoOpCacheEvictor(), StandaloneDatabaseProvider(this))
    }
    @Volatile private var lastAudioCleanupAt = 0L

    internal fun markAudioPlayed(key: String) {
        runCatching {
            val cache = audioCache
            synchronized(cache) {
                val now = System.currentTimeMillis()
                val last = cache.getContentMetadata(key).get("sona_last_played", 0L)
                if (now - last >= 60_000L || now < last) {
                    cache.applyContentMetadataMutations(key, ContentMetadataMutations().set("sona_last_played", now))
                }
            }
        }.onFailure { android.util.Log.w("SonaAudioCache", "Cache use time not saved", it) }
    }

    internal fun pruneAudioCache(protectedSongIds: Set<Long>) {
        val elapsed = android.os.SystemClock.elapsedRealtime()
        if (lastAudioCleanupAt != 0L && elapsed - lastAudioCleanupAt < TimeUnit.DAYS.toMillis(1)) return
        runCatching {
            val cache = audioCache
            synchronized(cache) {
                val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
                for (key in cache.keys.toList()) {
                    if (key.substringBefore(':').toLongOrNull() in protectedSongIds) continue
                    val spans = cache.getCachedSpans(key)
                    if (spans.isEmpty()) continue
                    // Existing caches and unplayed preloads age from their creation time.
                    val created = spans.maxOf { it.file?.lastModified() ?: 0L }
                    val lastPlayed = cache.getContentMetadata(key).get("sona_last_played", created)
                    if (lastPlayed < cutoff) cache.removeResource(key)
                }
                lastAudioCleanupAt = elapsed
            }
        }.onFailure { android.util.Log.w("SonaAudioCache", "Expired cache cleanup deferred", it) }
    }
    internal val localLibrary by lazy { LocalLibrary(this) }
    internal val restoredQueuePresent = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)
    internal val artistCache by lazy { ArtistCache(this) }
    internal val quality by lazy { PlaybackQuality(this) }
    internal val output by lazy { PlaybackOutput(this) }
    internal val floatingLyrics by lazy { FloatingLyricsController(this) }
    internal val favorites by lazy { MusicFavorites(this) }
    val settings by lazy { MusicSettings(this) }
    val api by lazy { NeteaseApi({ settings.cookie }, { settings.cookie = it }) }
}
