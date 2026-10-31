package app.sona.music

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil.imageLoader
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private const val ArtistCacheLifetime = 60 * 60 * 1000L

/** Successful responses expire one hour after fetching; reads never extend their lifetime. */
private class ArtistRequests<K, V>(private val scope: CoroutineScope, private val network: Semaphore) {
    private data class Entry<V>(val value: V, val expires: Long)
    private val entries = LinkedHashMap<K, Entry<V>>(16, .75f, true)
    private val requests = mutableMapOf<K, Deferred<V>>()

    @Synchronized fun peek(key: K): V? {
        val now = SystemClock.elapsedRealtime()
        entries.entries.removeAll { it.value.expires <= now }
        return entries[key]?.value
    }

    suspend fun get(key: K, fetch: () -> V): V {
        val request = synchronized(this) {
            peek(key)?.let { return it }
            requests[key] ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    val value = network.withPermit { fetch() }
                    synchronized(this@ArtistRequests) {
                        entries[key] = Entry(value, SystemClock.elapsedRealtime() + ArtistCacheLifetime)
                        while (entries.size > 96) entries.remove(entries.keys.first())
                    }
                    value
                } finally {
                    synchronized(this@ArtistRequests) { requests.remove(key) }
                }
            }.also { requests[key] = it; it.start() }
        }
        return request.await()
    }
}

/** App-scoped metadata cache; independent of audio downloads and their cache lifetime. */
@UnstableApi
internal class ArtistCache(private val app: MusicApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val network = Semaphore(2)
    private val artists = ArtistRequests<Long, List<MusicArtist>>(scope, network)
    private val tracks = ArtistRequests<Long, List<Song>>(scope, network)
    private val images = ArtistRequests<Long, String>(scope, network)
    private val albums = ArtistRequests<Pair<Long, Int>, Pair<List<ArtistAlbum>, Boolean>>(scope, network)
    private val albumTracks = ArtistRequests<Long, List<Song>>(scope, network)

    fun peekArtists(song: Song): List<MusicArtist>? = song.artists.filter { it.id > 0 && it.name.isNotBlank() }
        .takeIf { it.isNotEmpty() } ?: artists.peek(song.id)
    suspend fun artists(song: Song): List<MusicArtist> = peekArtists(song) ?: artists.get(song.id) {
        app.api.songDetails(listOf(song.id)).firstOrNull()?.artists.orEmpty().filter { it.id > 0 && it.name.isNotBlank() }
            .ifEmpty { throw java.io.IOException("暂未读取到音乐人信息") }
    }
    fun peekSongs(id: Long) = tracks.peek(id)
    suspend fun songs(id: Long) = tracks.get(id) { app.api.artistSongs(id) }
    fun peekImage(id: Long) = images.peek(id)
    suspend fun image(id: Long) = images.get(id) { app.api.artistImage(id) }
    fun peekAlbums(id: Long, offset: Int = 0) = albums.peek(id to offset)
    suspend fun albums(id: Long, offset: Int) = albums.get(id to offset) { app.api.artistAlbums(id, offset) }
    suspend fun albumSongs(id: Long) = albumTracks.get(id) { app.api.albumSongs(id) }
    fun peekAlbumSongs(id: Long) = albumTracks.peek(id)

    private var targets = emptyList<Song>()
    private var scheduledAt = 0L
    private var prefetch: Job? = null

    // Invoked on the player's application thread. Workers only receive immutable Song values.
    fun update(player: Player) {
        val next = if (player.isPlaying && player.currentMediaItemIndex in 0 until player.mediaItemCount) {
            (listOf(player.currentMediaItemIndex) + nextPlaybackIndices(player))
                .map { songFromItem(player.getMediaItemAt(it)) }.filter { !it.isLocal && it.id > 0 }.distinctBy { it.id }
        } else emptyList()
        val now = SystemClock.elapsedRealtime()
        if (next == targets && now - scheduledAt < ArtistCacheLifetime) return
        targets = next
        scheduledAt = now
        prefetch?.cancel()
        if (next.isEmpty()) return
        prefetch = scope.launch {
            delay(200) // Rapid skips should not enqueue a new artist for every intermediate track.
            val visited = mutableSetOf<Long>()
            for (song in next) {
                val people = quietly { artists(song) } ?: continue
                for (artist in people) {
                    if (!visited.add(artist.id)) continue
                    ensureActive()
                    quietly { image(artist.id) }?.takeIf { it.isNotBlank() }?.let { warm(it) }
                    quietly { songs(artist.id) }
                    quietly { albums(artist.id, 0) }?.first?.take(3)?.forEach { warm(it.cover) }
                }
            }
        }
    }

    fun stopPrefetch() { prefetch?.cancel(); targets = emptyList(); scheduledAt = 0L }

    private fun warm(cover: String) {
        if (cover.isNotBlank()) app.imageLoader.enqueue(artworkRequest(app, cover, 0L).size(512).build())
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}
