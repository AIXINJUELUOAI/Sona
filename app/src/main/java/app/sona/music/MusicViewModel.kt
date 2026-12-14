package app.sona.music

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionCommand
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

enum class Page { Home, Search, Library, Login, Songs, Local, Daily, Stats, FloatingLyrics, LyricColors, LyricRules }

@UnstableApi
class MusicViewModel(app: Application) : AndroidViewModel(app) {
    private val music = app as MusicApplication
    private val api = music.api
    val settings = music.settings
    private val history = mutableListOf<Page>()
    var navigatingBack by mutableStateOf(false)
        private set
    private var currentPage by mutableStateOf(Page.Home)
    val previousPage: Page get() = history.lastOrNull() ?: Page.Home
    val navigationDepth: Int get() = history.size
    // Home is the root; every other page remembers where it was opened from.
    var page: Page
        get() = currentPage
        set(value) {
            if (value == currentPage) return
            if (currentPage == Page.Search) updateQuery("")
            navigatingBack = value == Page.Home
            if (value == Page.Home) history.clear() else history += currentPage
            currentPage = value
        }
    fun back() {
        if (currentPage == Page.Home) return
        if (currentPage == Page.Search) updateQuery("")
        navigatingBack = true
        currentPage = history.removeLastOrNull() ?: Page.Home
    }
    internal fun saveNavigation(out: Bundle) {
        out.putStringArrayList("pages", ArrayList((history + page).map { it.name }))
        out.putString("listSource", songListSource)
        out.putString("listTitle", songListTitle)
        out.putString("query", query)
        out.putString("searchSource", searchSource.name)
        out.putBoolean("lyricsVisible", lyricsVisible)
        out.putLong("sessionVersion", settings.sessionVersion)
    }

    internal fun restoreNavigation(state: Bundle) {
        if (page != Page.Home || history.isNotEmpty() || state.getLong("sessionVersion", -1L) != settings.sessionVersion) return
        val pages = state.getStringArrayList("pages")?.mapNotNull { name -> Page.entries.find { it.name == name } } ?: return
        val destination = pages.lastOrNull() ?: return
        lyricsVisible = state.getBoolean("lyricsVisible") && state.getBoolean("playerExpanded")
        history.addAll(pages.dropLast(1))
        currentPage = destination
        if (destination == Page.Search) {
            searchSource = SearchSource.entries.find { it.name == state.getString("searchSource") } ?: SearchSource.All
            query = state.getString("query").orEmpty()
        }
        if (destination != Page.Songs) return
        val source = state.getString("listSource").orEmpty()
        val title = state.getString("listTitle").orEmpty()
        when {
            source.startsWith("favorites:") -> openLikedSongs()
            source.startsWith("playlist:") -> source.substringAfter(':').toLongOrNull()?.let { openList(MusicList(it, title, "")) } ?: back()
            source == "recent" -> openRecent()
            source == "local-favorites" || source.startsWith("local-daily:") || source.startsWith("local-collection:") ->
                openSongs(title, emptyList(), source)
            else -> back()
        }
    }

    var detailSong by mutableStateOf<Song?>(null)
    var artistSong by mutableStateOf<Song?>(null)
    var qualityChanging by mutableStateOf(false)
        private set
    fun showDetails(song: Song) { detailSong = song }
    var artistReturnExpanded = false
        private set
    var artistBackPreviewing by mutableStateOf(false)
    var activeArtist: MusicArtist? = null
    fun showArtist(song: Song, dismissDetails: Boolean = true) {
        if (dismissDetails) detailSong = null
        val currentArtist = activeArtist
        val sameArtist = artistSong?.isLocal == song.isLocal && currentArtist != null &&
            (if (song.isLocal) song.artist == currentArtist.name
             else song.artists.any { it.id > 0 && it.id == currentArtist.id } ||
                 (song.artists.none { it.id > 0 } && song.artist == currentArtist.name))
        if (sameArtist || artistSong?.key == song.key) { playerExpanded = false; return }
        if (artistSong == null) artistReturnExpanded = playerExpanded
        playerExpanded = false
        activeArtist = null
        artistSong = song
    }
    fun closeArtist() {
        artistSong = null
        activeArtist = null
        artistBackPreviewing = false
        playerExpanded = artistReturnExpanded
    }
    fun changeQuality(song: Song, level: String) {
        if (qualityChanging || song.isLocal) return
        viewModelScope.launch {
            qualityChanging = true
            val previous = music.quality.overrides[song.id]
            try {
                withContext(Dispatchers.IO) { music.quality.resolve(song.id, level) }
                music.quality.overrides[song.id] = level
                val player = controller
                if (player != null && player.currentMediaItem?.mediaId == song.key) {
                    val index = player.currentMediaItemIndex
                    val old = player.getMediaItemAt(index)
                    val position = player.currentPosition
                    val playing = player.playWhenReady
                    val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
                    val listener = object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_READY) ready.complete(Unit)
                        }
                        override fun onMediaItemTransition(item: androidx.media3.common.MediaItem?, reason: Int) {
                            if (item?.mediaId != song.key) ready.complete(Unit)
                        }
                        override fun onPlayerError(exception: PlaybackException) { ready.completeExceptionally(exception) }
                    }
                    player.addListener(listener)
                    try {
                        player.replaceMediaItem(index, old.buildUpon().setUri("sona://song/${song.id}?revision=${System.nanoTime()}").build())
                        player.seekTo(index, position); player.prepare(); player.playWhenReady = playing
                        kotlinx.coroutines.withTimeout(30_000) { ready.await() }
                    } catch (e: Exception) {
                        player.removeListener(listener)
                        if (previous == null) music.quality.overrides.remove(song.id) else music.quality.overrides[song.id] = previous
                        if (player.currentMediaItem?.mediaId == song.key) {
                            val currentIndex = player.currentMediaItemIndex
                            player.replaceMediaItem(currentIndex, old); player.seekTo(currentIndex, position)
                            player.prepare(); player.playWhenReady = playing
                        }
                        if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                        error = "音质切换失败，已恢复原音源"
                    } finally { player.removeListener(listener) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "音质切换失败，保留原音源" }
            finally { qualityChanging = false }
        }
    }
    fun refreshEditedSong(song: Song) {
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) { refreshLocalSong(getApplication(), song) }
                settings.updateSongMetadata(updated)
                localSongs = localSongs.map { if (it.key == song.key) updated else it }
                localByKey = localByKey + (updated.key to updated)
                music.localLibrary.invalidate()
                localIndex = null
                controller?.let { player ->
                    for (i in 0 until player.mediaItemCount) if (player.getMediaItemAt(i).mediaId == song.key) player.replaceMediaItem(i, updated.mediaItem())
                    syncPlayer()
                }
                if (detailSong?.key == song.key) detailSong = updated
                localArtworkRevision++
                if (current?.key == updated.key) loadLyrics(updated.id)
                rebuildLocalHome(); rebuildRecommendations()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = "文件已移动或暂不可读取，请在本地音乐中刷新" }
        }
    }
    var playerExpanded by mutableStateOf(false)
    var deskMode by mutableStateOf(false)
        private set
    internal var forcedLandscape by mutableStateOf(false)
        private set
    var deskLyricsOpen by mutableStateOf(false)
    var lyricsVisible by mutableStateOf(false)
    var queueVisible by mutableStateOf(false)
    var outputVisible by mutableStateOf(false)

    internal fun updateDeskMode(landscape: Boolean) {
        deskMode = landscape
        if (!playerExpanded) forcedLandscape = false
    }

    internal fun openDeskPlayer() {
        if (playerExpanded) forcedLandscape = true
    }

    internal fun closeDeskPlayer() {
        if (forcedLandscape) forcedLandscape = false
        else playerExpanded = false
    }

    var theme by mutableStateOf(settings.theme)
    var richMotion by mutableStateOf(settings.richMotion)
        private set
    var coverLyrics by mutableStateOf(settings.coverLyrics)
        private set
    var playerSystemColors by mutableStateOf(settings.playerSystemColors)
        private set
    var playerStyleMode by mutableStateOf(settings.playerStyleMode)
        private set
    var coverShapeMode by mutableStateOf(settings.coverShapeMode)
        private set
    var coverShapeIndex by mutableIntStateOf(1)
        private set
    var coverFixedShapeIndex by mutableIntStateOf(settings.coverFixedShape)
        private set
    private var lastCoverShapeIndex = 1
    private var lastBoldPlayer by mutableStateOf(settings.lastBoldPlayer)
    val boldPlayer: Boolean get() = when (playerStyleMode) {
        PlayerStyleMode.Default -> false
        PlayerStyleMode.Bold -> true
        PlayerStyleMode.TapToSwitch -> lastBoldPlayer
    }
    var profile: Profile?
        get() = music.favorites.profile
        private set(value) { music.favorites.updateProfile(value) }
    var accountVisible by mutableStateOf(false)
    var localName by mutableStateOf(settings.localName)
        private set
    var localAvatar by mutableStateOf(settings.localAvatar)
        private set
    var localDaily by mutableStateOf(emptyList<Song>())
        private set
    var localCollections by mutableStateOf(emptyList<LocalCollection>())
        private set
    var lists by mutableStateOf(emptyList<MusicList>())
        private set
    var discovery by mutableStateOf(emptyList<MusicList>())
        private set
    var daily by mutableStateOf(emptyList<Song>())
        private set
    var dailyDate by mutableStateOf<LocalDate?>(null)
        private set
    private var historySongs by mutableStateOf(settings.recentSongsState.value)
    private var localByKey by mutableStateOf(emptyMap<String, Song>())
    val recent by derivedStateOf { historySongs.mapNotNull { if (it.isLocal) localByKey[it.key] else it } }
    var liked: Set<Long>
        get() = music.favorites.cloud
        private set(value) { music.favorites.replaceCloud(value) }
    var localSongs by mutableStateOf(emptyList<Song>())
        private set
    var localSort by mutableStateOf(settings.localSort)
        private set
    var localSortDescending by mutableStateOf(settings.localSortDescending)
        private set
    fun sortLocalSongs(sort: LocalSongSort, descending: Boolean) {
        localSort = sort
        localSortDescending = descending
        settings.localSort = sort
        settings.localSortDescending = descending
    }
    internal var favoriteSort by mutableStateOf(settings.favoriteSort)
        private set
    internal var appliedFavoriteSort by mutableStateOf(favoriteSort)
        private set
    internal fun sortFavoriteSongs(sort: FavoriteSort) {
        if (favoriteSort == sort) return
        val fieldChanged = favoriteSort.field != sort.field
        favoriteSort = sort
        settings.favoriteSort = sort
        refreshFavoriteRows()
        if (fieldChanged) loadFavoriteTimes()
    }
    var localPermission by mutableStateOf(canReadLocalMusic(app))
        private set
    var localLoading by mutableStateOf(false)
        private set
    var localError by mutableStateOf<String?>(null)
        private set
    var localRefreshMessage by mutableStateOf<String?>(null)
        private set
    var localFavorites: Set<String>
        get() = music.favorites.local
        private set(value) { music.favorites.local = value }
    var recommendations by mutableStateOf(emptyList<Song>())
        private set
    private var localJob: Job? = null
    private var localIndex: LocalIndex? = null
    internal var localFolders by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private var appliedFilter: LocalFilter? = null
    private var localHomeJob: Job? = null
    private var recommendationJob: Job? = null
    private var localDay: LocalDate? = null
    private var lastLocalCheck = 0L
    var searchSource by mutableStateOf(SearchSource.All)
        private set
    var submittedQuery by mutableStateOf("")
        private set
    var cloudSearchError by mutableStateOf<String?>(null)
        private set
    private var cloudResults by mutableStateOf(emptyList<Song>())
    private var cloudOffset = 0
    private var searchGeneration = 0
    var query by mutableStateOf("")
    var searches by mutableStateOf(settings.searches())
        private set
    val localResults: List<Song> by derivedStateOf { searchLocalSongs(localSongs, submittedQuery) }
    val results: List<Song> by derivedStateOf {
        when (searchSource) {
            SearchSource.All -> localResults + cloudResults
            SearchSource.Local -> localResults
            SearchSource.Cloud -> cloudResults
        }
    }
    var searchHasMore by mutableStateOf(false)
        private set
    var searchLoading by mutableStateOf(false)
        private set
    var songListTitle by mutableStateOf("")
        private set
    var songList by mutableStateOf(emptyList<Song>())
        private set
    var songListSource by mutableStateOf("")
        private set
    val dailySource: String get() = "daily:${profile?.id}:$dailyDate"
    val localDailySource: String get() = "local-daily:${settings.localDailyDate}"
    val searchQueueSource: String get() = "search:${searchSource.name}:$submittedQuery"
    var listHasMore by mutableStateOf(false)
        private set
    var listLoading by mutableStateOf(false)
        private set
    private var openedList: MusicList? = null
    private var playlistIds: List<Long>? = null
    private var playlistOffset = 0
    internal var playlistTotal by mutableIntStateOf(0)
        private set
    internal var pageFailed by mutableStateOf(false)
        private set
    val songListIsCloudOnly: Boolean get() = openedList != null
    private var favoritesOpen = false
    private var favoriteCloudSongs = emptyList<Song>()
    private var favoriteRowsJob: Job? = null
    private var favoriteTimesJob: Job? = null
    private var listGeneration = 0
    private var listJob: Job? = null
    private var searchJob: Job? = null
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set
    private var preview = settings.playerPreview?.takeIf { !it.song.isLocal || localPermission }
    private var pendingPreviewPlay = false
    private var queueJob: Job? = null
    private var prefetchJob: Job? = null
    private var prefetchKey: String? = null
    var current by mutableStateOf(preview?.song)
        private set
    var queue by mutableStateOf(emptyList<Song>())
        private set
    var queueIndex by mutableStateOf(-1)
        private set
    var queueMediaIndices by mutableStateOf(emptyList<Int>())
        private set
    var playing by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var canSkipPrevious by mutableStateOf(false)
        private set
    var canSkipNext by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    var position by mutableStateOf(preview?.position ?: 0L)
        private set
    var duration by mutableStateOf(preview?.song?.duration ?: 0L)
        private set
    var shuffled by mutableStateOf(false)
        private set
    var repeat by mutableStateOf(Player.REPEAT_MODE_OFF)
        private set
    var lyrics by mutableStateOf(emptyList<LyricLine>())
        private set
    var plainLyrics by mutableStateOf("")
        private set
    var lyricsSource by mutableStateOf("")
        private set
    var hasManualLyrics by mutableStateOf(false)
        private set
    var lyricsLoading by mutableStateOf(false)
        private set
    var lyricsError by mutableStateOf<String?>(null)
        private set
    var qrBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var qrMessage by mutableStateOf("正在生成二维码…")
        private set
    private var qrJob: Job? = null
    private var lyricJob: Job? = null
    private var lyricGeneration = 0
    private val localLyricsReader = LocalLyricsReader(app, settings)
    private var controller: MediaController? = null
    private var uiActive = false
    private var positionJob: Job? = null
    fun setUiActive(active: Boolean) {
        uiActive = active
        updatePositionPolling()
        if (active && page == Page.Home) refreshIfStale()
    }
    private fun updatePositionPolling() {
        if (!uiActive || controller?.isPlaying != true) {
            positionJob?.cancel()
            positionJob = null
            return
        }
        if (positionJob?.isActive == true) return
        positionJob = viewModelScope.launch {
            while (true) {
                controller?.let { position = it.currentPosition.coerceAtLeast(0) }
                delay(if (playerExpanded) 250 else 1000)
            }
        }
    }
    internal var manualRefresh by mutableStateOf(false)
        private set
    private var restoringHome = true
    private var homeJob: Job? = null
    private var cacheJob: Job? = null
    private var homeOwner: Long? = null
    private var lastHomeRefreshAt = 0L
    private var lastHomeRefreshAttemptAt = 0L
    private var radioEntryJob: Job? = null
    private val radioHistory = ArrayDeque<String>()
    private var radioLastAppendAt = 0L
    private var radioActive = false
    private var radioJob: Job? = null
    private val controllerFuture = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { syncPlayer(events) }
        override fun onPlayerError(exception: PlaybackException) {
            val messages = generateSequence<Throwable>(exception) { it.cause }.mapNotNull { it.message }.toList()
            if (current?.isLocal == true) {
                error = "本地歌曲读取失败，请检查音乐权限或文件是否已移动、删除"
                refreshLocalMusic()
                return
            }
            error = messages.lastOrNull { it.any { c -> c.code in 0x4e00..0x9fff } } ?: "播放连接中断，请重试或换一首歌曲"
        }
    }
    init {
        preview?.let {
            coverShapeKey = it.song.key
            updateCoverShape()
        }
        viewModelScope.launch {
            music.restoredQueuePresent.collect { present ->
                if (present == false && preview != null) syncPlayer()
            }
        }
        viewModelScope.launch {
            snapshotFlow { localFavorites }.collect {
                rebuildLocalHome()
                rebuildRecommendations()
            }
        }
        viewModelScope.launch {
            snapshotFlow { liked to music.favorites.changing }.collect {
                rebuildRecommendations()
                if (!busy && !music.favorites.changing) cacheHome()
                if (favoritesOpen) loadFavoriteSongs(refreshIds = false)
            }
        }
        viewModelScope.launch {
            snapshotFlow { Triple(music.favorites.localTimes, music.favorites.cloudTimes, music.favorites.cloudOrder) }.collect {
                if (favoriteSort.field == FavoriteSongSort.FavoritedAt) refreshFavoriteRows()
            }
        }
        viewModelScope.launch {
            settings.recentSongsState.collect { historySongs = it }
        }
        controllerFuture.addListener({
            runCatching { controllerFuture.get() }.onSuccess {
                controller = it; it.addListener(listener); connected = true; syncPlayer()
            }.onFailure { android.util.Log.e("SonaPlayback", "Media controller connection failed", it); error = "播放器启动失败，请重新打开 Sona" }
        }, ContextCompat.getMainExecutor(app))
        viewModelScope.launch {
            val version = settings.sessionVersion
            val cached = withContext(Dispatchers.IO) { settings.readHome(version) }
            if (version == settings.sessionVersion && cached != null && !busy &&
                (profile == null || profile?.id == cached.user?.id)) {
                music.favorites.restoreHome(cached)
                if (profile?.id == cached.user?.id) {
                    homeOwner = cached.user?.id
                    lists = cached.lists
                    discovery = cached.discovery
                    daily = cached.daily
                    dailyDate = cached.date
                    lastHomeRefreshAt = cached.refreshedAt
                }
            }
            restoringHome = false
            refreshIfStale()
            if (localPermission && localIndex == null && profile == null) {
                val filter = settings.localFilter
                val cachedLocal = withContext(Dispatchers.IO) { settings.localHomePreview(filter) }
                if (cachedLocal != null && localPermission && localIndex == null && filter == settings.localFilter) {
                    localDaily = cachedLocal.daily
                    localCollections = cachedLocal.collections
                }
            }
        }
        viewModelScope.launch {
            snapshotFlow { profile?.id }.collect { account ->
                if (account != homeOwner) {
                    homeOwner = account
                    lists = emptyList(); daily = emptyList(); dailyDate = null
                    favoriteCloudSongs = emptyList()
                    lastHomeRefreshAt = 0L
                    if (favoritesOpen) { loadFavoriteSongs(refreshIds = false); loadFavoriteTimes() }
                    if (!restoringHome && !busy) startRefresh(manual = false)
                }
            }
        }
    }
    private fun syncPlayer(events: Player.Events? = null) {
        val player = controller ?: return
        val pending = preview
        if (pending != null && player.currentMediaItem == null && music.restoredQueuePresent.value != false) return
        preview = null
        if (radioActive && player.playlistMetadata.extras?.getString(PlaybackService.QUEUE_SOURCE) == AndroidAutoLibrary.QueueSource) {
            radioActive = false
            radioJob?.cancel()
        }
        playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        buffering = player.playbackState == Player.STATE_BUFFERING
        canSkipPrevious = player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)
        canSkipNext = (player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) && player.hasNextMediaItem()) ||
            (player.shuffleModeEnabled && player.mediaItemCount > 1 && player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
        shuffled = player.shuffleModeEnabled
        repeat = player.repeatMode
        if (events == null || events.containsAny(Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_PLAYLIST_METADATA_CHANGED)) {
            val timeline = player.currentTimeline
            val count = player.mediaItemCount
            val shuffle = shuffled
            // The Media3 timeline is immutable; never access the controller off its application looper.
            val fallback = if (timeline.windowCount == count) null else (0 until count).map(player::getMediaItemAt)
            queueJob?.cancel()
            queueJob = viewModelScope.launch {
                val (indices, tracks) = withContext(Dispatchers.Default) {
                    val order = if (fallback == null) queueOrder(count, timeline.getFirstWindowIndex(shuffle)) {
                        timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, shuffle)
                    } else (0 until count).toList()
                    val window = androidx.media3.common.Timeline.Window()
                    order to order.map { songFromItem(fallback?.get(it) ?: timeline.getWindow(it, window).mediaItem) }
                }
                queueMediaIndices = indices
                queue = tracks
                prefetchKey = null
                updateQueuePosition(player)
                prefetchUpcomingCovers()
            }
        } else updateQueuePosition(player)
        val next = player.currentMediaItem?.let(::songFromItem)
        position = player.currentPosition.coerceAtLeast(0)
        duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: next?.duration ?: 0
        if (pending != null || next?.key != current?.key) {
            if (radioActive && next != null) {
                radioHistory.remove(next.key)
                radioHistory.addLast(next.key)
                while (radioHistory.size > 50) radioHistory.removeFirst()
            }
            lyricJob?.cancel(); lyricGeneration++
            current = next
            lyrics = emptyList(); plainLyrics = ""; lyricsSource = ""; lyricsError = null; lyricsLoading = false
            hasManualLyrics = next?.isLocal == true && settings.lyricFile(next.key).isNotBlank()
            next?.let { song ->
                loadLyrics(song.id)
            }
        } else current = next
        if (next?.key != coverShapeKey) {
            coverShapeKey = next?.key
            updateCoverShape()
        }
        if (pending != null) {
            val resume = pendingPreviewPlay && next?.key == pending.song.key && !player.playWhenReady
            pendingPreviewPlay = false
            if (next == null) { playerExpanded = false; lyricsVisible = false }
            if (resume) togglePlay()
        }
        if (queueJob?.isActive != true) prefetchUpcomingCovers()
        updatePositionPolling()
    }
    private fun updateQueuePosition(player: Player) {
        queueIndex = queueMediaIndices.indexOf(player.currentMediaItemIndex)
        if (radioActive && queue.size - queueIndex <= 2 && radioJob?.isActive != true) appendRadio()
    }
    private var coverShapeKey: String? = null
    private val prefetchedCovers = HashSet<String>()

    /** fixed / perSong / cycle; per-song keeps each track's silhouette but never repeats the previous one. */
    private fun updateCoverShape() {
        val count = coverPolygons.size
        val key = current?.key
        val base = if (key.isNullOrBlank()) 1 else (key.hashCode() and 0x7fffffff) % count
        val index = when (coverShapeMode) {
            "fixed" -> coverFixedShapeIndex.coerceIn(0, count - 1)
            "cycle" -> (lastCoverShapeIndex + 1) % count
            else -> if (base == lastCoverShapeIndex) (base + 1) % count else base
        }
        lastCoverShapeIndex = index
        coverShapeIndex = index
    }
    fun selectFixedCoverShape(index: Int) {
        coverFixedShapeIndex = index.coerceIn(0, coverPolygons.size - 1)
        settings.coverFixedShape = coverFixedShapeIndex
        selectCoverShapeMode("fixed")
    }
    fun selectCoverShapeMode(value: String) {
        coverShapeMode = value
        settings.coverShapeMode = value
        lastCoverShapeIndex = -1
        updateCoverShape()
    }
    private fun prefetchUpcomingCovers() {
        val song = current ?: return
        if (queue.isEmpty() || prefetchKey == song.key) return
        prefetchKey = song.key
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            // Give the current artwork and player controls priority over speculative network traffic.
            delay(850)
            if (current?.key != song.key) return@launch
            if (prefetchedCovers.size > 256) prefetchedCovers.clear()
            val pending = queue.asSequence().drop(queueIndex + 1).take(6).map { it.cover }
                .filter { it.isNotBlank() && prefetchedCovers.add(it) }.toList()
            if (pending.isEmpty()) return@launch
            prefetchArtwork(music, pending)
            withContext(Dispatchers.IO) {
                pending.take(2).forEach { url -> coverPaletteSeed(music, "$url:0", url, 0L) }
            }
        }
    }

    private var observedRefresh: Job? = null
    internal fun audioLibraryChanged() {
        observedRefresh?.cancel()
        observedRefresh = viewModelScope.launch {
            delay(600)
            localJob?.join()
            if (uiActive) {
                lastLocalCheck = -15_000L
                refreshLocalMusic()
            }
        }
    }

    fun forceRefreshLocalMusic() = refreshLocalMusic(force = true)

    internal fun applyLocalFilter(filter: LocalFilter) {
        if (filter == settings.localFilter) return
        settings.setFilter(filter)
        refreshLocalMusic()
    }

    fun refreshLocalMusic(force: Boolean = false) {
        localPermission = canReadLocalMusic(getApplication())
        if (!localPermission) {
            localJob?.cancel()
            localIndex = null; localByKey = emptyMap(); localFolders = emptyMap()
            localSongs = emptyList(); localLoading = false; localError = null; localRefreshMessage = null
            rebuildRecommendations(); rebuildLocalHome()
            return
        }
        if (localJob?.isActive == true) {
            if (force) viewModelScope.launch { localJob?.join(); refreshLocalMusic(force = true) }
            return
        }
        localJob = viewModelScope.launch {
            val previous = localByKey
            val filterChanged = appliedFilter != settings.localFilter
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && !filterChanged && localIndex != null && android.os.Build.VERSION.SDK_INT == 29 &&
                now - lastLocalCheck < 15_000L && localDay == LocalDate.now()) return@launch
            localLoading = force || localIndex == null
            localError = null
            if (force || filterChanged) localRefreshMessage = null
            try {
                val failed = if (force) withContext(Dispatchers.IO) { rescanLocalFiles(music) } else 0
                val index = music.localLibrary.read(force)
                lastLocalCheck = now
                if (!force && index === localIndex && appliedFilter == settings.localFilter) {
                    if (localDay != LocalDate.now()) { rebuildLocalHome(); rebuildRecommendations() }
                    return@launch
                }
                // A filter may be changed while a rescan is running. Publish only the latest selection.
                do {
                    val filter = settings.localFilter
                    val (songs, lookup) = withContext(Dispatchers.Default) {
                        val visible = index.visible(filter)
                        visible to visible.associateBy { it.key }
                    }
                    if (filter != settings.localFilter) continue
                    localIndex = index
                    appliedFilter = filter
                    localFolders = index.folders
                    localSongs = songs
                    localByKey = lookup
                    break
                } while (true)
                if (force || previous.isNotEmpty()) {
                    val player = controller
                    if (player != null) {
                        for (i in 0 until player.mediaItemCount) {
                            val item = player.getMediaItemAt(i)
                            val updated = localByKey[item.mediaId] ?: continue
                            if ((force || previous[item.mediaId] != updated) && songFromItem(item) != updated)
                                player.replaceMediaItem(i, updated.mediaItem())
                        }
                    }
                }
                if (force) {
                    localArtworkRevision++
                    val added = localSongs.count { it.key !in previous }
                    val changed = localSongs.count { it.key in previous && it != previous[it.key] }
                    val removed = previous.keys.count { it !in localByKey }
                    localRefreshMessage = "已刷新 ${localSongs.size} 首 · 新增 $added · 更新 $changed · 移除 $removed" +
                        if (failed > 0) "（$failed 个文件未重新索引）" else ""
                    current?.takeIf { it.isLocal }?.let { loadLyrics(it.id) }
                }
                rebuildLocalHome(); rebuildRecommendations()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                localPermission = canReadLocalMusic(getApplication())
                if (!localPermission) {
                    localIndex = null; localSongs = emptyList(); localByKey = emptyMap(); localFolders = emptyMap()
                    rebuildRecommendations(); rebuildLocalHome()
                }
                localError = "扫描未完成，请检查音乐权限后重试"
            } finally { localLoading = false }
        }
    }

    fun isLiked(song: Song): Boolean = if (song.isLocal) song.key in localFavorites else song.id in liked
    private fun rebuildRecommendations() {
        recommendationJob?.cancel()
        recommendationJob = viewModelScope.launch {
            delay(120)
            val local = localSongs
            val online = daily
            val history = recent
            val localLikes = localFavorites
            val cloudLikes = liked
            recommendations = withContext(Dispatchers.Default) {
                recommendSongs(local + online + history, settings.listeningStats(), localLikes + cloudLikes.map(Long::toString))
            }
        }
    }
    fun openRecommendations() {
        openSongs("为你混合推荐", recommendations, "recommendations")
    }

    private fun rebuildLocalHome() {
        refreshFavoriteRows()
        localHomeJob?.cancel()
        val songs = localSongs
        if (songs.isEmpty()) {
            // A pending permission check or initial scan is not evidence that the saved mix is obsolete.
            if (localIndex != null || !localPermission) {
                localDaily = emptyList(); localCollections = emptyList()
                if (page == Page.Songs && songListSource.startsWith("local-")) songList = emptyList()
                if (page == Page.Songs && songListSource == "recent") songList = recent
                if (localIndex != null) {
                    val filter = settings.localFilter
                    localHomeJob = viewModelScope.launch(Dispatchers.IO) {
                        settings.saveLocalHome(filter, LocalHomePreview(emptyList(), emptyList()))
                    }
                }
            }
            return
        }
        val favorites = localFavorites
        val lookup = localByKey
        val day = LocalDate.now()
        localHomeJob = viewModelScope.launch {
            val (mix, collections) = withContext(Dispatchers.Default) {
                val stats = settings.listeningStats()
                val now = System.currentTimeMillis()
                val saved = if (settings.localDailyDate == day.toString()) settings.localDailyKeys else emptyList()
                val restored = saved.mapNotNull(lookup::get)
                val dailyMix = if (saved.isNotEmpty() && restored.size == saved.size) restored
                    else buildLocalDaily(songs, stats, favorites, now)
                dailyMix to buildLocalCollections(songs, stats, favorites, now)
            }
            localDay = day
            localDaily = mix
            localCollections = collections
            if (page == Page.Songs) {
                when {
                    songListSource == "local-favorites" -> songList = songs.filter(::isLiked)
                    songListSource.startsWith("local-daily:") -> songList = mix
                    songListSource.startsWith("local-collection:") -> songList = collections
                        .find { it.key == songListSource.substringAfter(':') }?.songs.orEmpty()
                    songListSource == "recent" -> songList = recent
                }
            }
            if (settings.localDailyDate != day.toString() || settings.localDailyKeys != mix.map { it.key }) {
                settings.localDailyDate = day.toString()
                settings.localDailyKeys = mix.map { it.key }
            }
            val filter = appliedFilter ?: return@launch
            withContext(Dispatchers.IO) { settings.saveLocalHome(filter, LocalHomePreview(mix, collections)) }
        }
    }
    fun openLocalDaily() = openSongs("今日推荐", localDaily, localDailySource)
    fun openLocalCollection(collection: LocalCollection) = openSongs(collection.title, collection.songs, "local-collection:${collection.key}")
    fun openLocalFavorites() = openSongs("本地收藏", localSongs.filter(::isLiked), "local-favorites")
    private fun cacheHome() {
        if (restoringHome || profile?.id != homeOwner) return
        val version = settings.sessionVersion
        val value = HomeCache(profile, liked, lists, discovery, daily, dailyDate, lastHomeRefreshAt)
        cacheJob?.cancel()
        cacheJob = viewModelScope.launch(Dispatchers.IO) { settings.saveHome(version, value) }
    }

    fun refreshIfStale() {
        if (restoringHome || busy) return
        val elapsed = android.os.SystemClock.elapsedRealtime()
        if (lastHomeRefreshAttemptAt != 0L && elapsed - lastHomeRefreshAttemptAt < 60_000L) return
        val dayChanged = profile != null && dailyDate != LocalDate.now()
        val age = System.currentTimeMillis() - lastHomeRefreshAt
        if (age !in 0L until 30 * 60_000L || dayChanged) startRefresh(manual = false)
    }

    fun refresh() {
        refreshLocalMusic()
        startRefresh(manual = true)
    }

    private fun startRefresh(manual: Boolean, retrySession: Boolean = true) {
        if (busy) {
            if (manual) manualRefresh = true
            return
        }
        busy = true
        manualRefresh = manual
        lastHomeRefreshAttemptAt = android.os.SystemClock.elapsedRealtime()
        val version = settings.sessionVersion
        homeJob = viewModelScope.launch {
            val failures = mutableListOf<String>()
            suspend fun attempt(block: suspend () -> Unit) {
                try { block() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { failures += e.message ?: "加载未完成" }
            }
            try {
                // Preserve each successful section on transient network errors.
                attempt { music.favorites.refresh(force = manual || !retrySession || lastHomeRefreshAt != 0L) }
                if (version != settings.sessionVersion) return@launch
                val user = profile
                if (homeOwner != user?.id) {
                    homeOwner = user?.id
                    lists = emptyList(); daily = emptyList(); dailyDate = null
                    favoriteCloudSongs = emptyList()
                }
                if (user != null) {
                    if (manual || daily.isEmpty() || dailyDate != LocalDate.now()) attempt {
                        val songs = withContext(Dispatchers.IO) { api.recommendations() }
                        if (profile?.id == user.id && version == settings.sessionVersion) {
                            daily = songs
                            dailyDate = LocalDate.now()
                        }
                    }
                    attempt {
                        val items = withContext(Dispatchers.IO) { api.lists(user.id) }
                        if (profile?.id == user.id && version == settings.sessionVersion) lists = items
                    }
                }
                attempt { discovery = withContext(Dispatchers.IO) { api.discovery().distinctBy { it.id } } }
                if (version != settings.sessionVersion || user?.id != profile?.id) return@launch
                if (failures.isEmpty()) lastHomeRefreshAt = System.currentTimeMillis()
                else if (manualRefresh || (discovery.isEmpty() && daily.isEmpty() && localSongs.isEmpty()))
                    error = "部分内容未刷新：${failures.first()}"
                cacheHome()
            } finally {
                rebuildRecommendations(); busy = false; manualRefresh = false
                if (favoritesOpen && version == settings.sessionVersion) {
                    if (listJob?.isActive != true) loadFavoriteSongs(refreshIds = false)
                    loadFavoriteTimes()
                }
                if (version != settings.sessionVersion && kotlinx.coroutines.currentCoroutineContext().isActive) {
                    lastHomeRefreshAt = 0L
                    lastHomeRefreshAttemptAt = 0L
                    if (retrySession) startRefresh(manual = false, retrySession = false)
                }
            }
        }
    }
    fun updateQuery(text: String) {
        query = text
        searchGeneration++; searchJob?.cancel(); searchLoading = false
        searchHasMore = false; cloudSearchError = null
        submittedQuery = ""; cloudResults = emptyList(); cloudOffset = 0
    }
    fun selectSearchSource(source: SearchSource) {
        if (source == searchSource) return
        searchSource = source
        if (query.isNotBlank()) search() else updateQuery("")
    }
    fun search(text: String = query, more: Boolean = false) {
        if (text.isBlank() || (more && (searchLoading || !searchHasMore))) return
        searchJob?.cancel()
        val generation = ++searchGeneration
        query = text.trim(); submittedQuery = query
        settings.rememberSearch(query); searches = settings.searches()
        val keyword = query
        if (!more) { cloudResults = emptyList(); cloudOffset = 0; searchHasMore = false }
        cloudSearchError = null
        if (searchSource == SearchSource.Local) { searchLoading = false; return }
        val offset = cloudOffset
        searchJob = viewModelScope.launch {
            searchLoading = true
            try {
                val songs = withContext(Dispatchers.IO) { api.search(keyword, offset) }
                if (generation == searchGeneration && query == keyword) {
                    cloudResults = ((if (more) cloudResults else emptyList()) + songs).distinctBy { it.key }
                    cloudOffset = offset + songs.size
                    searchHasMore = songs.size == 30
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == searchGeneration) {
                    cloudSearchError = "网易云搜索未完成，请检查网络后重试"
                    searchHasMore = more
                }
            } finally { if (generation == searchGeneration) searchLoading = false }
        }
    }
    fun clearSearches() { settings.clearSearches(); searches = emptyList() }
    fun openList(list: MusicList) {
        openSongs(list.name, emptyList(), "playlist:${list.id}")
        openedList = list
        playlistTotal = list.count
        loadMoreList()
    }
    fun openLikedSongs() {
        openSongs("我喜欢的音乐", localSongs.filter(::isLiked), "favorites:${profile?.id ?: 0}")
        favoritesOpen = true
        loadFavoriteSongs()
        loadFavoriteTimes()
    }
    private fun loadFavoriteTimes() {
        val user = profile ?: return
        if (!favoritesOpen || favoriteSort.field != FavoriteSongSort.FavoritedAt || favoriteTimesJob?.isActive == true) return
        favoriteTimesJob = viewModelScope.launch {
            try { music.favorites.refreshCloudTimes(user) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Dates are optional; the saved favorites are still usable. */ }
        }
    }
    private fun refreshFavoriteRows() {
        if (!favoritesOpen) return
        favoriteRowsJob?.cancel()
        val generation = listGeneration
        val local = localSongs
        val favorites = localFavorites
        val ids = liked
        val cloud = if (profile != null) favoriteCloudSongs else emptyList()
        val originalOrder = music.favorites.cloudOrder
        val sort = favoriteSort
        val byTime = sort.field == FavoriteSongSort.FavoritedAt
        val times = if (byTime) music.favorites.localTimes + music.favorites.cloudTimes else emptyMap()
        favoriteRowsJob = viewModelScope.launch {
            val ordered = withContext(Dispatchers.Default) {
                val songs = local.filter { it.key in favorites } + cloud.filter { it.id in ids }
                if (byTime && originalOrder.isNotEmpty()) mergeFavoriteTracks(songs, originalOrder, times, sort.descending)
                else if (byTime) {
                    val indexed = songs.filterNot { it.isLocal }.associateBy { it.id }
                    val fallback = ids.mapNotNull(indexed::get)
                    orderByFavoriteTime((if (sort.descending) fallback else fallback.asReversed()) +
                        songs.filter { it.isLocal }, times, sort.descending)
                }
                else orderLocalSongs(songs, sort.field.metadataSort ?: LocalSongSort.Title, sort.descending).songs
            }
            if (favoritesOpen && generation == listGeneration) {
                songList = ordered
                appliedFavoriteSort = sort
            }
        }
    }
    private fun loadFavoriteSongs(refreshIds: Boolean = true) {
        listJob?.cancel()
        val generation = ++listGeneration
        val user = profile
        listLoading = user != null
        listHasMore = false
        refreshFavoriteRows()
        if (user == null) return
        listJob = viewModelScope.launch {
            try {
                val ids = if (refreshIds) music.favorites.refreshIds(user) else liked
                if (generation != listGeneration || profile?.id != user.id) return@launch
                favoriteCloudSongs = favoriteCloudSongs.filter { it.id in ids }
                val known = favoriteCloudSongs.map { it.id }.toSet()
                for (batch in (ids - known).toList().chunked(100)) {
                    val tracks = withContext(Dispatchers.IO) { api.songDetails(batch) }
                    if (generation != listGeneration || profile?.id != user.id) return@launch
                    favoriteCloudSongs = (favoriteCloudSongs + tracks).distinctBy { it.key }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (generation == listGeneration) error = e.message ?: "网易云收藏加载失败" }
            finally {
                if (generation == listGeneration) {
                    listLoading = false
                    refreshFavoriteRows()
                }
            }
        }
    }
    fun loadMoreList(playAll: Boolean = false) {
        val list = openedList ?: return
        if (listLoading) return
        val offset = playlistOffset
        val known = playlistIds
        pageFailed = false
        val generation = listGeneration
        listLoading = true
        listJob = viewModelScope.launch {
            try {
                val ids = known ?: withContext(Dispatchers.IO) { api.playlistIds(list.id) }
                if (generation != listGeneration) return@launch
                playlistIds = ids
                playlistTotal = ids.size
                var start = offset
                do {
                    val end = minOf(start + 100, ids.size)
                    val tracks = withContext(Dispatchers.IO) { api.tracks(ids.subList(start, end)) }
                    if (generation != listGeneration) return@launch
                    songList = songList + tracks
                    start = end
                    playlistOffset = end
                    listHasMore = end < ids.size
                } while (listHasMore && page == Page.Songs && (playAll || songList.isEmpty()))
                if (playAll && page == Page.Songs && songList.isNotEmpty() && !playerExpanded) {
                    play(songList, source = songListSource, restartQueue = true, origin = PlaybackOrigin.OutsideList)
                    playerExpanded = true
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == listGeneration) { error = e.message; listHasMore = true; pageFailed = true }
            }
            finally { if (generation == listGeneration) listLoading = false }
        }
    }
    fun openSongs(title: String, songs: List<Song>, source: String = "songs:$title") {
        listGeneration++
        listJob?.cancel(); favoriteRowsJob?.cancel(); favoriteTimesJob?.cancel()
        listLoading = false; openedList = null; favoritesOpen = false
        playlistIds = null; playlistOffset = 0; playlistTotal = 0; pageFailed = false
        songListSource = source; songListTitle = title; songList = songs; listHasMore = false; page = Page.Songs
    }
    fun openRecent() {
        // Keep this visit's row order stable while the underlying history keeps updating.
        openSongs("最近播放", recent, "recent")
    }
    fun play(songs: List<Song>, index: Int = 0, radio: Boolean = false,
        origin: PlaybackOrigin = PlaybackOrigin.SongList, source: String = "", restartQueue: Boolean = false) {
        val player = controller ?: run { error = "播放器正在准备，请稍候"; return }
        if (songs.isEmpty()) return
        if (!radio) radioEntryJob?.cancel()
        val targetIndex = index.coerceIn(songs.indices)
        if (songs[targetIndex].isLocal && !canReadLocalMusic(getApplication())) {
            refreshLocalMusic(); error = "请先在本地音乐页面允许读取音频"; return
        }
        val targetKey = songs[targetIndex].key
        val queueSource = player.playlistMetadata.extras?.getString(PlaybackService.QUEUE_SOURCE).orEmpty()
        val sameSource = source.isNotEmpty() && source == queueSource
        val sameQueue = radioActive == radio && player.mediaItemCount == songs.size &&
            songs.indices.all { player.getMediaItemAt(it).mediaId == songs[it].key }
        val filteredOut = sameSource && localIndex != null && (0 until player.mediaItemCount).any {
            val key = player.getMediaItemAt(it).mediaId
            key.startsWith("content://") && key !in localByKey
        }
        if (!restartQueue && !filteredOut && (sameSource || (sameQueue && (source.isEmpty() || queueSource.isEmpty()))) &&
            player.mediaItemCount > 0 && radioActive == radio) {
            if (source.isNotEmpty() && queueSource.isEmpty()) player.playlistMetadata = MediaMetadata.Builder().setExtras(Bundle().apply {
                putString(PlaybackService.QUEUE_SOURCE, source)
            }).build()
            // A source can be re-sorted or paginated without replacing its active queue.
            val queued = (0 until player.mediaItemCount).associateBy { player.getMediaItemAt(it).mediaId }
            val missing = songs.distinctBy { it.key }.filter { it.key !in queued }
            if (missing.isNotEmpty()) {
                val count = player.mediaItemCount
                val timeline = player.currentTimeline
                val order = queueOrder(count, timeline.getFirstWindowIndex(true)) {
                    timeline.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, true)
                } + (count until count + missing.size).shuffled()
                player.addMediaItems(missing.map { it.mediaItem() })
                if (player.shuffleModeEnabled) player.sendCustomCommand(
                    SessionCommand(PlaybackService.KEEP_SHUFFLE_ORDER, Bundle.EMPTY), Bundle().apply {
                        putString(PlaybackService.QUEUE_SOURCE, player.playlistMetadata.extras?.getString(PlaybackService.QUEUE_SOURCE).orEmpty())
                        putIntArray("order", order.toIntArray())
                    })
            }
            val mediaIndex = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == targetKey } ?: return
            if (player.currentMediaItemIndex != mediaIndex || player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(mediaIndex)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            anchorShuffle(origin)
            player.play()
            return
        }
        radioJob?.cancel(); radioActive = radio
        player.playlistMetadata = MediaMetadata.Builder().setExtras(Bundle().apply {
            putString(PlaybackService.QUEUE_SOURCE, source)
        }).build()
        player.setMediaItems(songs.map { (if (it.isLocal) localByKey[it.key] ?: it else it).mediaItem() }, targetIndex, 0)
        if (player.shuffleModeEnabled) player.repeatMode = Player.REPEAT_MODE_ALL
        anchorShuffle(origin)
        player.prepare(); player.play()
    }
    fun togglePlay() {
        if (preview != null) { pendingPreviewPlay = !pendingPreviewPlay; return }
        val player = controller ?: return
        if (player.playWhenReady) { player.pause(); return }
        if (current?.isLocal == true && !canReadLocalMusic(getApplication())) {
            refreshLocalMusic(); error = "请先在本地音乐页面允许读取音频"; return
        }
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }
    fun next() { controller?.let { player ->
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
        else if (player.shuffleModeEnabled && player.mediaItemCount > 1) {
            val first = player.currentTimeline.getFirstWindowIndex(true)
            if (first == C.INDEX_UNSET) return@let
            player.seekToDefaultPosition(first)
        } else return@let
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    } }
    fun previous() { controller?.let { player ->
        if (player.mediaItemCount == 0) return@let
        player.seekToPrevious()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    } }
    fun seek(ms: Long) { position = ms.coerceIn(0, duration.coerceAtLeast(0)); controller?.seekTo(position) }
    fun selectQueue(index: Int) {
        val mediaIndex = queueMediaIndices.getOrNull(index) ?: return
        val player = controller ?: return
        if (queueJob?.isActive == true || mediaIndex !in 0 until player.mediaItemCount ||
            player.getMediaItemAt(mediaIndex).mediaId != queue.getOrNull(index)?.key) return
        player.seekToDefaultPosition(mediaIndex); player.play()
    }
    fun cycleQueueMode() = setPlaybackMode(when {
        shuffled -> PlaybackMode.Sequential
        repeat == Player.REPEAT_MODE_ALL -> PlaybackMode.Shuffle
        else -> PlaybackMode.RepeatAll
    }, PlaybackOrigin.SongList)
    private fun anchorShuffle(origin: PlaybackOrigin) {
        if (origin == PlaybackOrigin.OutsideList) {
            controller?.let { player ->
                player.sendCustomCommand(SessionCommand(PlaybackService.ANCHOR_SHUFFLE, Bundle.EMPTY), Bundle().apply {
                    putString(PlaybackService.QUEUE_SOURCE, player.playlistMetadata.extras?.getString(PlaybackService.QUEUE_SOURCE).orEmpty())
                    putString("song", player.currentMediaItem?.mediaId)
                })
            }
        }
    }
    fun setPlaybackMode(mode: PlaybackMode, origin: PlaybackOrigin) {
        controller?.let {
            it.shuffleModeEnabled = mode == PlaybackMode.Shuffle
            it.repeatMode = when (mode) {
                PlaybackMode.RepeatOne -> Player.REPEAT_MODE_ONE
                PlaybackMode.RepeatAll, PlaybackMode.Shuffle -> Player.REPEAT_MODE_ALL
                else -> Player.REPEAT_MODE_OFF
            }
            if (mode == PlaybackMode.Shuffle) anchorShuffle(origin)
        }
    }
    fun toggleLike() {
        val song = current ?: return
        if (!song.isLocal && profile == null) { playerExpanded = false; page = Page.Login; return }
        viewModelScope.launch {
            try {
                music.favorites.toggle(song)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "收藏未完成，请重试" }
        }
    }
    fun playRadio() {
        val user = profile ?: run { page = Page.Login; return }
        if (radioEntryJob?.isActive == true) return
        radioEntryJob = viewModelScope.launch {
            try {
                val heard = radioHistory.toSet() + listOfNotNull(current?.key)
                val candidates = mutableListOf<Song>()
                var fresh = emptyList<Song>()
                // A few bounded batches let the service supply new recommendations.
                repeat(3) {
                    if (fresh.isEmpty()) {
                        val batch = withContext(Dispatchers.IO) { api.radio() }
                        candidates += batch
                        fresh = batch.distinctBy { it.key }.filter { it.key !in heard }
                    }
                }
                if (profile?.id != user.id) return@launch
                val songs = fresh.ifEmpty {
                    candidates.distinctBy { it.key }.filter { it.key != current?.key }
                }.ifEmpty { candidates.distinctBy { it.key } }
                if (songs.isEmpty()) { error = "私人 FM 暂未加载到音乐，请稍后重试"; return@launch }
                play(songs, radio = true, origin = PlaybackOrigin.OutsideList,
                    source = "radio:${user.id}", restartQueue = true)
                playerExpanded = true
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
        }
    }
    private fun appendRadio() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - radioLastAppendAt < 15_000L) return
        radioLastAppendAt = now
        val userId = profile?.id
        radioJob = viewModelScope.launch {
            try {
                val songs = withContext(Dispatchers.IO) { api.radio() }
                if (radioActive && profile?.id == userId) {
                    val existing = queue.map { it.key }.toSet()
                    val fresh = songs.distinctBy { it.key }.filter { it.key !in existing && it.key !in radioHistory }
                    if (fresh.isNotEmpty()) controller?.addMediaItems(fresh.map { it.mediaItem() })
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { radioActive = false; error = e.message ?: "私人 FM 暂未加载到更多音乐" }
        }
    }
    fun openDaily() {
        if (profile == null) { page = Page.Login; return }
        page = Page.Daily
        if (daily.isEmpty() || dailyDate != LocalDate.now()) startRefresh(manual = false)
    }
    fun playDaily() {
        if (daily.isNotEmpty()) { play(daily, origin = PlaybackOrigin.OutsideList, source = dailySource, restartQueue = true); playerExpanded = true } else openDaily()
    }
    fun loadLyrics(id: Long) {
        val song = current?.takeIf { it.id == id } ?: return
        lyricJob?.cancel()
        val generation = ++lyricGeneration
        lyrics = emptyList(); plainLyrics = ""; lyricsSource = ""
        hasManualLyrics = song.isLocal && settings.lyricFile(song.key).isNotBlank()
        lyricJob = viewModelScope.launch {
            lyricsLoading = true; lyricsError = null
            try {
                val result = withContext(Dispatchers.IO) {
                    if (song.isLocal) localLyricsReader.load(song)
                    else LocalLyricContent(lines = api.lyrics(id))
                }
                if (generation == lyricGeneration && current?.key == song.key) {
                    lyrics = result.lines; plainLyrics = result.text; lyricsSource = result.source
                }
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == lyricGeneration) lyricsError = when (e) {
                    is SecurityException -> "歌词文件或音乐文件夹的访问已失效，请重新选择"
                    else -> e.message ?: "歌词加载未完成"
                }
            }
            finally { if (generation == lyricGeneration) lyricsLoading = false }
        }
    }
    fun selectLocalLyricFile(songKey: String, uri: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }.orEmpty()
                    require(name.endsWith(".lrc", ignoreCase = true)) { "请选择 .lrc 歌词文件" }
                    localLyricsReader.readFile(uri, "手动选择的 LRC")
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    settings.setLyricFile(songKey, uri.toString())
                }
                if (current?.key == songKey) current?.let { loadLyrics(it.id) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "歌词文件读取未完成，请重新选择" }
        }
    }
    fun selectLyricsTree(uri: Uri) {
        try {
            require(DocumentsContract.isTreeUri(uri) && uri.authority == "com.android.externalstorage.documents") {
                "请选择手机或 SD 卡中的音乐文件夹"
            }
            getApplication<Application>().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            settings.lyricsTree = uri.toString()
            current?.takeIf { it.isLocal }?.let { loadLyrics(it.id) }
        } catch (e: Exception) { error = e.message ?: "音乐文件夹读取未完成，请重新选择" }
    }
    fun clearLocalLyricFile() {
        val song = current?.takeIf { it.isLocal } ?: return
        settings.setLyricFile(song.key, null)
        loadLyrics(song.id)
    }
    fun startQrLogin() {
        qrJob?.cancel(); qrBitmap = null; qrMessage = "正在生成二维码…"
        qrJob = viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { api.qrKey() }
                qrBitmap = withContext(Dispatchers.Default) {
                    val matrix = MultiFormatWriter().encode("https://music.163.com/login?codekey=$key", BarcodeFormat.QR_CODE, 512, 512)
                    Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply {
                        setPixels(IntArray(512 * 512) { i -> if (matrix[i % 512, i / 512]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }, 0, 512, 0, 0, 512, 512)
                    }
                }
                qrMessage = "使用网易云音乐扫一扫"
                repeat(90) {
                    delay(2000)
                    when (withContext(Dispatchers.IO) { api.qrStatus(key) }) {
                        800 -> { qrMessage = "二维码已过期，点击刷新"; return@launch }
                        802 -> qrMessage = "已扫码，请在网易云音乐中确认"
                        803 -> { qrMessage = "登录成功"; refresh(); page = Page.Home; return@launch }
                    }
                }
                qrMessage = "二维码已过期，点击刷新"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { qrMessage = e.message ?: "二维码生成未完成，请重试" }
        }
    }
    fun stopQrLogin() { qrJob?.cancel() }
    fun logout() {
        homeJob?.cancel(); cacheJob?.cancel()
        radioActive = false; radioJob?.cancel()
        listGeneration++; listJob?.cancel(); favoriteRowsJob?.cancel(); favoriteTimesJob?.cancel(); listLoading = false
        favoritesOpen = false; favoriteCloudSongs = emptyList()
        settings.clearSession(); profile = null; lists = emptyList(); daily = emptyList(); dailyDate = null; liked = emptySet()
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        if (current?.isLocal != true) { controller?.stop(); controller?.clearMediaItems() }
        rebuildRecommendations(); page = Page.Home; accountVisible = false
    }
    fun saveLocalName(value: String) {
        localName = value.trim().take(24)
        settings.localName = localName
    }
    // Copies the picked photo into app storage: a content:// grant would not survive a restart.
    fun saveLocalAvatar(uri: Uri) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val path = withContext(Dispatchers.IO) {
                    val target = File(app.filesDir, "profile-avatar-${System.currentTimeMillis()}")
                    val previous = settings.localAvatar
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalStateException("无法读取所选图片")
                    if (previous.isNotBlank()) File(previous).takeIf { it.parentFile == app.filesDir }?.delete()
                    target.absolutePath
                }
                localAvatar = path
                settings.localAvatar = path
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = "头像读取失败，请换一张图片" }
        }
    }
    fun refreshProfile() {
        if (settings.cookie.isBlank()) return
        viewModelScope.launch {
            try {
                profile = withContext(Dispatchers.IO) { api.profile() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = "资料刷新失败，请检查网络" }
        }
    }
    fun setAppearance(value: String) { theme = value; settings.theme = value }
    fun updateRichMotion(value: Boolean) { richMotion = value; settings.richMotion = value }
    fun updateCoverLyrics(value: Boolean) { coverLyrics = value; settings.coverLyrics = value }
    fun updatePlayerSystemColors(value: Boolean) { playerSystemColors = value; settings.playerSystemColors = value }
    fun setPlayerStyle(value: PlayerStyleMode) {
        playerStyleMode = value
        settings.playerStyleMode = value
        if (value != PlayerStyleMode.TapToSwitch) {
            lastBoldPlayer = value == PlayerStyleMode.Bold
            settings.lastBoldPlayer = lastBoldPlayer
        }
    }
    fun togglePlayerStyle(displayedBold: Boolean) {
        if (!playerExpanded || (!deskMode && lyricsVisible) || queueVisible || outputVisible ||
            playerStyleMode != PlayerStyleMode.TapToSwitch || displayedBold != boldPlayer) return
        lastBoldPlayer = !displayedBold
        settings.lastBoldPlayer = lastBoldPlayer
    }
    override fun onCleared() {
        controller?.removeListener(listener)
        MediaController.releaseFuture(controllerFuture)
    }
}
