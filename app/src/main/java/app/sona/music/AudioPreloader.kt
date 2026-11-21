package app.sona.music

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import java.util.concurrent.Executors

@UnstableApi
internal class AudioPreloader(cache: Cache, upstream: DataSource.Factory, resolver: androidx.media3.datasource.ResolvingDataSource.Resolver, private val prefetchResolver: androidx.media3.datasource.ResolvingDataSource.Resolver) {
    // Resolve quality before cache lookup; requested variants never share unrelated bytes.
    // Playback never waits for a prefetch lock and does not copy local files into the cache.
    val playbackSource = androidx.media3.datasource.ResolvingDataSource.Factory(CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR), resolver)
    private val writerSource = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
    private val worker = Executors.newSingleThreadExecutor()
    private var targets = emptyList<Uri>()
    @Volatile private var generation = 0
    @Volatile private var writer: CacheWriter? = null
    @Volatile var writingSongId: Long? = null
        private set

    // Called on the player's application thread; the worker only receives immutable URIs.
    fun update(player: Player) {
        val upcoming = if (player.isPlaying) nextPlaybackIndices(player).mapNotNull { index ->
            player.getMediaItemAt(index).localConfiguration?.uri?.takeIf { it.scheme == "sona" }
        }.distinct() else emptyList()
        if (upcoming == targets) return
        targets = upcoming
        val token = ++generation
        writer?.cancel()
        if (upcoming.isEmpty()) return
        worker.execute {
            for (uri in upcoming) {
                if (token != generation) break
                try {
                    writingSongId = uri.lastPathSegment?.toLongOrNull()
                    val spec = prefetchResolver.resolveDataSpec(DataSpec.Builder().setUri(uri).build())
                    if (token != generation) break
                    val task = CacheWriter(writerSource.createDataSource(), spec, null, null)
                    writer = task
                    if (token != generation) break
                    task.cache()
                } catch (e: Exception) {
                    // A failed prefetch must not interrupt playback; normal playback can retry upstream.
                    if (token == generation) Log.w("AudioPreloader", "Prefetch skipped for $uri", e)
                } finally {
                    writer = null
                    writingSongId = null
                }
            }
        }
    }

    fun invalidate(player: Player) { targets = emptyList(); generation++; writer?.cancel(); update(player) }

    fun close() {
        generation++
        writer?.cancel()
        worker.shutdown()
    }
}

/** Shared with metadata preloading: count actual queue positions, including local tracks. */
@UnstableApi
internal fun nextPlaybackIndices(player: Player): List<Int> {
    val timeline = player.currentTimeline
    if (timeline.isEmpty || player.currentMediaItemIndex !in 0 until player.mediaItemCount) return emptyList()
    var index = player.currentMediaItemIndex
    val visited = mutableSetOf(index)
    val repeatMode = if (player.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else player.repeatMode
    return buildList {
        repeat(3) {
            index = timeline.getNextWindowIndex(index, repeatMode, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET || !visited.add(index)) return@buildList
            add(index)
        }
    }
}
