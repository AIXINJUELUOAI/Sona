package app.sona.music

import android.os.Bundle
import android.os.Process
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
internal open class AndroidAutoLibrary(private val app: MusicApplication, private val scope: CoroutineScope) :
    MediaLibrarySession.Callback {
    private var localSnapshot: Pair<LocalFilter, List<Song>>? = null

    fun isTrustedAuto(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean {
        if (!session.isAutoCompanionController(controller)) return false
        val info = try { app.packageManager.getApplicationInfo(controller.packageName, 0) }
        catch (_: PackageManager.NameNotFoundException) { return false }
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        return info.uid == controller.uid && (controller.isTrusted || info.flags and systemFlags != 0)
    }

    private fun canBrowse(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() || isTrustedAuto(session, controller)

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
        params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
        if (canBrowse(session, browser)) LibraryResult.ofItem(folder(Root, "Sona"), params)
        else LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))

    override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
        parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if (!canBrowse(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
        return request {
            val items = when (parentId) {
                Root -> listOf(folder(Recent, "最近播放"), folder(Local, "本地音乐"))
                Local -> {
                    val songs = localSongs(refresh = true)
                    if (songs.size <= LocalPageSize) songs.map { it.browserItem(Local) }
                    else (0..songs.lastIndex / LocalPageSize).map { index ->
                        val start = index * LocalPageSize
                        folder("$LocalPage$index", "第 ${start + 1}–${minOf(start + LocalPageSize, songs.size)} 首")
                    }
                }
                else -> songsIn(parentId)?.map { it.browserItem(parentId) }
                    ?: return@request LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
            LibraryResult.ofItemList(items, params)
        }
    }

    override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
        mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
        if (!canBrowse(session, browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
        return request {
            val item = when (mediaId) {
                Root -> folder(Root, "Sona")
                Recent -> folder(Recent, "最近播放")
                Local -> folder(Local, "本地音乐")
                else -> {
                    val pageIndex = pageIndex(mediaId)
                    if (pageIndex != null) {
                        val total = localSongs().size
                        if (pageIndex > (total - 1) / LocalPageSize || total == 0) null else {
                            val start = pageIndex * LocalPageSize
                            folder(mediaId, "第 ${start + 1}–${minOf(start + LocalPageSize, total)} 首")
                        }
                    } else {
                        val parent = mediaId.substringBefore('|')
                        val id = trackId(mediaId)
                        if (id == null) null else songsIn(parent)?.find { it.id == id }?.browserItem(parent)
                    }
                }
            }
            if (item == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) else LibraryResult.ofItem(item, null)
        }
    }

    override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (!session.isAutoCompanionController(controller)) {
            return super.onSetMediaItems(session, controller, mediaItems, startIndex, startPositionMs)
        }
        if (!isTrustedAuto(session, controller)) return Futures.immediateFailedFuture(SecurityException())
        return request {
            val mediaId = requireNotNull(mediaItems.singleOrNull()).mediaId
            val parent = mediaId.substringBefore('|')
            val id = requireNotNull(trackId(mediaId))
            val songs = requireNotNull(songsIn(parent))
            val playable = withContext(Dispatchers.IO) {
                songs.filter { song ->
                    !song.isLocal || runCatching {
                        app.contentResolver.openFileDescriptor(android.net.Uri.parse(song.localUri), "r")?.use { true } == true
                    }.getOrDefault(false)
                }
            }
            val selected = playable.indexOfFirst { it.id == id }
            require(selected >= 0) { "The requested song is no longer available" }
            session.player.playlistMetadata = MediaMetadata.Builder().setExtras(Bundle().apply {
                putString(PlaybackService.QUEUE_SOURCE, QueueSource)
            }).build()
            MediaSession.MediaItemsWithStartPosition(playable.map { it.mediaItem() }, selected, C.TIME_UNSET)
        }
    }

    fun observeRecent(session: MediaLibrarySession) {
        scope.launch {
            androidx.compose.runtime.snapshotFlow { app.settings.localFilter }.collect {
                localSnapshot = null
                session.notifyChildrenChanged(Local, Int.MAX_VALUE, null)
                session.notifyChildrenChanged(Recent, Int.MAX_VALUE, null)
            }
        }
        scope.launch {
            app.settings.recentSongsState.collect { songs -> session.notifyChildrenChanged(Recent, songs.size, null) }
        }
    }

    private suspend fun songsIn(parentId: String): List<Song>? = when (parentId) {
        Recent -> app.settings.recentSongsState.value.let { recent ->
            val localKeys = if (recent.any { it.isLocal }) localSongs().mapTo(hashSetOf()) { it.key } else emptySet()
            recent.filter { !it.isLocal || it.key in localKeys }
        }
        Local -> localSongs().take(LocalPageSize)
        else -> pageIndex(parentId)?.let { index ->
            val songs = localSongs()
            if (songs.isEmpty() || index > songs.lastIndex / LocalPageSize) null else {
                val start = index * LocalPageSize
                songs.subList(start, minOf(start + LocalPageSize, songs.size))
            }
        }
    }

    private suspend fun localSongs(refresh: Boolean = false): List<Song> {
        if (!canReadLocalMusic(app)) { localSnapshot = null; return emptyList() }
        val filter = app.settings.localFilter
        if (!refresh) localSnapshot?.takeIf { it.first == filter }?.let { return it.second }
        return withContext(Dispatchers.IO) { app.localLibrary.read().visible(filter) }
            .also { localSnapshot = filter to it }
    }

    private fun folder(id: String, title: String): MediaItem = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()).build()

    private fun Song.browserItem(parent: String): MediaItem = MediaItem.Builder().setMediaId("$parent|$id")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
            .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()

    private fun pageIndex(id: String): Int? = id.takeIf { it.startsWith(LocalPage) }
        ?.removePrefix(LocalPage)?.toIntOrNull()?.takeIf { it >= 0 }

    private fun trackId(mediaId: String): Long? = mediaId.substringAfter('|', "").toLongOrNull()

    private fun <T> request(block: suspend () -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val job = scope.launch {
            try { result.set(block()) }
            catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
            catch (error: Exception) { result.setException(error) }
        }
        job.invokeOnCompletion { if (it != null) result.cancel(false) }
        result.addListener({ if (result.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return result
    }

    companion object {
        const val QueueSource = "android_auto"
        private const val Root = "car:root"
        private const val Recent = "car:recent"
        private const val Local = "car:local"
        private const val LocalPage = "car:local:"
        private const val LocalPageSize = 100
    }
}
