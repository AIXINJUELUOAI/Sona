@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package app.sona.music

import androidx.compose.animation.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.text.lerp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.SuccessResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
@Composable
internal fun ArtistOverlay(model: MusicViewModel, origin: Song, exitProgress: Float = 0f) {
    val app = LocalContext.current.applicationContext as MusicApplication
    val scope = rememberCoroutineScope()
    val cache = app.artistCache
    var artists by remember(origin.key) { mutableStateOf(if (origin.isLocal) origin.artists else cache.peekArtists(origin) ?: origin.artists.filter { it.name.isNotBlank() }) }
    var selected by remember(origin.key) {
        mutableStateOf(if (origin.isLocal) MusicArtist(0, origin.artist) else artists.singleOrNull()?.takeIf { it.id > 0 })
    }
    var resolving by remember(origin.key) { mutableStateOf(selected == null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(origin.key, retry) {
        try {
            if (!origin.isLocal && artists.none { it.id > 0 }) {
                resolving = true
                artists = cache.artists(origin)
            }
            if (origin.isLocal) artists = listOf(MusicArtist(0, origin.artist))
            if (artists.size == 1) selected = artists.first()
            if (artists.isEmpty()) failure = "暂未读取到音乐人信息"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.message ?: "加载失败" }
        finally { resolving = false }
    }
    val artist = selected
    SideEffect { if (model.artistSong?.key == origin.key) model.activeArtist = artist }
    if (artist == null) {
        val back = rememberBackPreview(enabled = model.artistSong?.key == origin.key && !model.playerExpanded && model.detailSong == null && !model.queueVisible && !model.outputVisible) { model.closeArtist() }
        SideEffect { if (model.artistSong?.key == origin.key) model.artistBackPreviewing = back.gesturing || back.progress.value > 0f }
        Surface(Modifier.fillMaxSize().backPreview(back, exitProgress, scaleAmount = if (model.richMotion) .1f else 0f)) {
            BoxWithConstraints {
                val tileSize = featuredTileSize(maxWidth, maxHeight)
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = contentBottomPadding(model.current != null))) {
                    item { ArtistHero(origin.artist, "", null) }
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (resolving) {
                                AlbumLoadingPlaceholder(tileSize)
                                LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                            } else {
                                if (artists.size > 1) Text("选择音乐人", style = MaterialTheme.typography.titleLarge)
                                artists.forEach { item ->
                                    FilledTonalButton(onClick = { selected = item }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) { Text(item.name) }
                                }
                                failure?.let { Text(it); TextButton(onClick = { failure = null; retry++ }) { Text("重试") } }
                            }
                        }
                    }
                }
                PageHeader("", model::closeArtist)
            }
        }
        return
    }
    key(origin.key, artist.id, artist.name) {
        val cachedSongs = remember { if (origin.isLocal) null else cache.peekSongs(artist.id) }
        val cachedAlbums = remember { if (origin.isLocal) null else cache.peekAlbums(artist.id) }
        var loading by remember { mutableStateOf(cachedSongs == null) }
        var heroImage by remember { mutableStateOf(if (origin.isLocal) "" else cache.peekImage(artist.id).orEmpty()) }
        val entrySong = remember { model.current }
        var localCoverChosen by remember { mutableStateOf(false) }
        LaunchedEffect(artist.id) {
            if (!origin.isLocal) try { heroImage = cache.image(artist.id) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { heroImage = "" }
        }
        var songs by remember { mutableStateOf(cachedSongs.orEmpty()) }
        var albums by remember { mutableStateOf(cachedAlbums?.first.orEmpty()) }
        var more by remember { mutableStateOf(cachedAlbums?.second ?: false) }
        var albumsLoading by remember { mutableStateOf(false) }
        var albumError by remember { mutableStateOf<String?>(null) }
        var albumOffset by remember { mutableIntStateOf(cachedAlbums?.first?.size ?: 0) }
        var album by remember { mutableStateOf<ArtistAlbum?>(null) }
        var albumSongs by remember { mutableStateOf(emptyList<Song>()) }
        var albumLoading by remember { mutableStateOf(false) }
        var albumFailure by remember { mutableStateOf<String?>(null) }
        var albumRetry by remember { mutableIntStateOf(0) }
        val scroll = rememberLazyListState()
        val albumScroll = rememberLazyListState()
        fun loadAlbums() {
            if (albumsLoading || origin.isLocal) return
            scope.launch {
                albumsLoading = true; albumError = null
                try {
                    val result = cache.albums(artist.id, albumOffset)
                    albums = (albums + result.first).distinctBy { it.id }
                    albumOffset += result.first.size; more = result.second && result.first.isNotEmpty()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { albumError = "专辑加载失败" }
                finally { albumsLoading = false }
            }
        }
        LaunchedEffect(retry, if (origin.isLocal) model.localSongs else null) {
            loading = if (origin.isLocal) songs.isEmpty() else cache.peekSongs(artist.id) == null
            failure = null
            try {
                if (origin.isLocal) {
                    songs = withContext(Dispatchers.Default) { orderLocalSongs(model.localSongs.filter { it.artist == artist.name }, model.localSort, model.localSortDescending).songs }
                    albums = songs.filter { it.album.isNotBlank() }.groupBy { it.album }.map { (name, tracks) ->
                        ArtistAlbum(tracks.first().id, name, tracks.first().cover, songs = tracks)
                    }
                } else {
                    if (cachedAlbums == null) loadAlbums()
                    songs = cache.songs(artist.id)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: "歌曲加载失败" }
            finally { loading = false }
        }
        LaunchedEffect(songs, loading) {
            if (!origin.isLocal || loading || localCoverChosen || songs.isEmpty()) return@LaunchedEffect
            // Freeze this visit's image, even when playback moves to another track.
            val preferred = entrySong?.takeIf { it.isLocal && it.artist == artist.name }?.cover
            val candidates = (listOfNotNull(preferred) + songs.map { it.cover }.distinct().shuffled())
                .filter { it.isNotBlank() }.distinct()
            for (cover in candidates) {
                val result = app.imageLoader.execute(artworkRequest(app, cover, localArtworkRevision).size(512).build())
                if (result is SuccessResult) {
                    heroImage = cover
                    break
                }
            }
            localCoverChosen = true
        }
        LaunchedEffect(album, albumRetry) {
            val target = album ?: return@LaunchedEffect
            val cached = if (origin.isLocal) target.songs else cache.peekAlbumSongs(target.id)
            albumSongs = cached.orEmpty(); albumLoading = cached == null; albumFailure = null
            try { albumSongs = cached ?: cache.albumSongs(target.id) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { albumFailure = e.message ?: "专辑加载失败" }
            finally { albumLoading = false }
        }
        fun back() { if (album != null) album = null else model.closeArtist() }
        val canGoBack = model.artistSong?.key == origin.key && !model.playerExpanded && model.detailSong == null && !model.queueVisible && !model.outputVisible
        val artistBack = rememberBackPreview(enabled = canGoBack && album == null) { model.closeArtist() }
        SideEffect { if (model.artistSong?.key == origin.key) model.artistBackPreviewing = artistBack.gesturing || artistBack.progress.value > 0f }
        DisposableEffect(Unit) { onDispose { if (model.artistSong == null) model.artistBackPreviewing = false } }
        @Composable fun Content(target: ArtistAlbum?, modifier: Modifier = Modifier) {
        Surface(modifier.fillMaxSize()) {
            val tracks = if (target == null) songs else albumSongs
            val activeScroll = if (target == null) scroll else albumScroll
            val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp
            val artHeight = (LocalConfiguration.current.screenHeightDp.dp * .23f).coerceIn(144.dp, 220.dp)
            val artPx = with(LocalDensity.current) { artHeight.toPx() }
            val collapse by remember(scroll, artPx) { derivedStateOf {
                if (scroll.firstVisibleItemIndex > 0) 1f else (scroll.firstVisibleItemScrollOffset / artPx).coerceIn(0f, 1f)
            } }
            val headerHeight = if (target != null) topInset else topInset + artHeight * (1f - collapse)
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val tileSize = featuredTileSize(maxWidth, maxHeight)
                LazyColumn(state = activeScroll, modifier = Modifier.fillMaxSize().scrollViewport(16.dp, headerHeight, if (target != null) 1f else collapse),
                    contentPadding = PaddingValues(top = topInset,
                        bottom = contentBottomPadding(model.current != null)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (target == null) item(key = "artist-hero") {
                        Spacer(Modifier.height(artHeight))
                    }
                    if (target == null && albums.isNotEmpty()) item(key = "artist-albums") {
                        val hasMore = more || albumError != null
                        val carousel = rememberCarouselState { albums.size + if (hasMore) 1 else 0 }
                        val hasYear = albums.any { it.year.isNotBlank() }
                        val cardHeight = tileSize + featuredCaptionHeight(hasYear)
                        HorizontalMultiBrowseCarousel(state = carousel, preferredItemWidth = tileSize,
                            itemSpacing = 8.dp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(cardHeight)) { index ->
                            if (index < albums.size) {
                                val item = albums[index]
                                Column(Modifier.fillMaxSize().clickable { album = item }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Surface(shape = outerCornerShape, modifier = Modifier.fillMaxWidth().height(tileSize).maskClip(outerCornerShape)) {
                                        Artwork(item.cover, Modifier.fillMaxSize(), item.name)
                                    }
                                    Column(Modifier.carouselCaption(carouselItemDrawInfo), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                                        if (hasYear) Text(item.year, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            } else {
                                Column(Modifier.fillMaxSize().clickable(enabled = !albumsLoading) { loadAlbums() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Surface(shape = outerCornerShape, color = MaterialTheme.colorScheme.secondaryContainer,
                                        modifier = Modifier.fillMaxWidth().height(tileSize).maskClip(outerCornerShape)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            if (albumsLoading) LoadingIndicator() else Icon(Icons.Rounded.LibraryMusic, "更多专辑", Modifier.size(40.dp))
                                        }
                                    }
                                    Text(if (albumError != null) "重试加载专辑" else "更多专辑", Modifier.carouselCaption(carouselItemDrawInfo),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                    if (target == null && albums.isEmpty() && (albumsLoading || loading)) item { Box(Modifier.padding(horizontal = 16.dp)) { AlbumLoadingPlaceholder(tileSize) } }
                    if (target == null && albums.isEmpty() && albumError != null) item {
                        TextButton(onClick = { loadAlbums() }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("重试加载专辑") }
                    }
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (target != null) "专辑歌曲" else if (origin.isLocal) "全部歌曲" else "热门歌曲", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            FilledTonalIconButton(enabled = tracks.isNotEmpty(), shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp), onClick = {
                                model.play(tracks, tracks.indices.random(), restartQueue = true)
                                model.setPlaybackMode(PlaybackMode.Shuffle, PlaybackOrigin.SongList)
                            }) { Icon(Icons.Rounded.Shuffle, "随机播放此列表") }
                        }
                    }
                    if (if (target == null) loading else albumLoading) item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { LoadingIndicator() } }
                    val error = if (target == null) failure else albumFailure
                    if (error != null) item {
                        Column(Modifier.padding(horizontal = 16.dp)) { Text(error); TextButton(onClick = { if (target == null) retry++ else albumRetry++ }) { Text("重试") } }
                    }
                    if (tracks.isEmpty() && !(if (target == null) loading else albumLoading) && error == null) item { Text("暂无歌曲", Modifier.padding(16.dp)) }
                    itemsIndexed(tracks, key = { index, song -> "${song.key}:$index" }) { index, song ->
                        Box(Modifier.padding(horizontal = 16.dp)) {
                            SongRow(song, model.current?.key == song.key, index, tracks.size) { model.play(tracks, index) }
                        }
                    }
                }
                if (target == null) ArtistHero(artist.name, heroImage,
                    if (origin.isLocal && !loading) "${songs.size} 首歌曲" else null, collapse)
                PageHeader(if (target != null) target.name else "", ::back,
                    modifier = Modifier.background(if (target != null) MaterialTheme.colorScheme.surface else Color.Transparent))
            }
        }
        }
        Box(Modifier.fillMaxSize().backPreview(artistBack, exitProgress, scaleAmount = if (model.richMotion) .1f else 0f)) {
            Content(null)
            AnimatedContent(targetState = album, modifier = Modifier.fillMaxSize(),
                transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(null) },
                label = "artist-album") { target ->
                if (target != null) {
                    val albumBack = rememberBackPreview(enabled = canGoBack && album == target) { album = null }
                    val phase = pageMotionProgress()
                    val travel = if (transition.targetState == EnterExitState.PostExit || album == target) phase else 0f
                    Content(target, Modifier.backPreview(albumBack, travel))
                }
            }
        }
    }
}

@Composable
private fun AlbumLoadingPlaceholder(tileSize: androidx.compose.ui.unit.Dp) {
    Row(Modifier.fillMaxWidth().height(tileSize + featuredCaptionHeight()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(2) {
            Surface(shape = outerCornerShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.weight(1f).height(tileSize)) {}
        }
    }
}

@Composable
private fun ArtistHero(name: String, image: String, subtitle: String?, collapse: Float = 0f) {
    val scheme = MaterialTheme.colorScheme
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp
    val artHeight = (LocalConfiguration.current.screenHeightDp.dp * .23f).coerceIn(144.dp, 220.dp)
    val context = LocalContext.current
    val revision = if (image.startsWith("content://media/")) localArtworkRevision else 0L
    val request = remember(image, revision) { artworkRequest(context, image, revision).build() }
    var hasImage by remember(image) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(topInset + artHeight * (1f - collapse)).clipToBounds()
        .background(Brush.verticalGradient(listOf(scheme.secondaryContainer, scheme.surface)))) {
        Icon(Icons.Rounded.Person, null, Modifier.align(Alignment.Center).padding(top = topInset / 2).size(176.dp),
            tint = scheme.onSecondaryContainer.copy(alpha = .12f))
        if (image.isNotBlank()) AsyncImage(model = request, contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter,
            onSuccess = { hasImage = true }, onError = { hasImage = false }, alpha = if (hasImage) 1f - collapse else 0f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            scheme.surface.copy(alpha = .35f), scheme.surface.copy(alpha = .08f), scheme.surface))))
        Box(Modifier.fillMaxSize().background(scheme.surface.copy(alpha = collapse)))
        val titleStyle = lerp(MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Black),
            MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), collapse)
        val lineHeight = with(LocalDensity.current) { titleStyle.lineHeight.toDp() }
        val subtitleSpace = if (subtitle != null) with(LocalDensity.current) { MaterialTheme.typography.titleSmall.lineHeight.toDp() } + 4.dp else 0.dp
        val bottom = lerp(20.dp + subtitleSpace, (64.dp - lineHeight) / 2, collapse)
        Text(name, Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .padding(start = lerp(16.dp, 76.dp, collapse), end = 16.dp, bottom = bottom),
            style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = scheme.onSurface)
        if (subtitle != null) Text(subtitle,
            Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 20.dp)
                .graphicsLayer { alpha = (1f - collapse * 3f).coerceIn(0f, 1f) },
            style = MaterialTheme.typography.titleSmall, color = scheme.onSurfaceVariant)
    }
}
