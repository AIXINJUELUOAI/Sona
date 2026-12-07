package app.sona.music

import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song as LyriconSong
import io.github.proify.lyricon.provider.ConnectionStatus
import io.github.proify.lyricon.provider.LyriconFactory
import io.github.proify.lyricon.provider.LyriconProvider
import io.github.proify.lyricon.provider.ProviderLogo
import io.github.proify.lyricon.provider.service.addConnectionListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Publishes the Media3 player's lyrics for Lyricon, including during background playback. */
@UnstableApi
internal class LyriconOutput(
    private val app: MusicApplication,
    private val player: Player,
    private val scope: CoroutineScope,
) : Player.Listener {
    private var provider: LyriconProvider? = null
    private var lyricSource: Pair<String, Long>? = null
    private var lines: List<LyricLine> = emptyList()
    private var lyricLoad: Job? = null
    private var positionFeed: Job? = null
    private var publishedSong: LyriconSong? = null
    private var publishedPlaying = false

    init {
        player.addListener(this)
        scope.launch {
            app.settings.lyriconEnabled.combine(app.settings.localLyricRevision) { enabled, _ -> enabled }
                .collect { enabled ->
                    if (enabled) {
                        if (provider == null) connect()
                        refresh()
                    } else {
                        disconnect()
                    }
                }
        }
    }

    private fun connect() {
        try {
            val connection = LyriconFactory.createProvider(app, logo = ProviderLogo.fromDrawable(app, R.drawable.ic_lyrics_word))
            provider = connection
            connection.service.addConnectionListener {
                onConnected { updateConnection(it) }
                onReconnected { updateConnection(it) }
                onDisconnected { updateConnection(it) }
            }
            connection.register()
        } catch (error: Exception) {
            disconnect()
            Log.w("SonaLyricon", "Could not register the lyrics provider", error)
        }
    }

    private fun updateConnection(connection: LyriconProvider) {
        scope.launch {
            if (provider === connection) refresh(seek = true)
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val connection = provider ?: return
        if (player.isPlaying && events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED) &&
            connection.service.connectionStatus == ConnectionStatus.DISCONNECTED) {
            runCatching { connection.register() }.onFailure { Log.w("SonaLyricon", "Could not reconnect the lyrics provider", it) }
        }
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY)) {
            refresh(seek = events.contains(Player.EVENT_POSITION_DISCONTINUITY))
        }
    }

    private fun refresh(seek: Boolean = false) {
        val remote = provider?.player ?: return
        val song = player.currentMediaItem?.takeIf {
            player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
        }?.let(::songFromItem)
        val source = song?.let { it.key to if (it.isLocal) app.settings.localLyricRevision.value else 0L }
        if (source != lyricSource) {
            lyricSource = source
            lyricLoad?.cancel()
            lines = emptyList()
            lyricLoad = song?.let { current ->
                scope.launch {
                    try {
                        lines = withContext(Dispatchers.IO) { app.loadLyrics(current).lines }
                        refresh(seek = true)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (isActive) lyricSource = null
                        Log.w("SonaLyricon", "Could not load lyrics", error)
                    }
                }
            }
        }
        val outputSong = song?.let {
            val duration = player.duration.takeIf { it > 0 } ?: it.duration.coerceAtLeast(0)
            LyriconSong(id = it.key, name = it.title, artist = it.artist, duration = duration,
                lyrics = lyriconLines(lines, duration))
        }
        val songChanged = outputSong != publishedSong
        if (songChanged) {
            remote.setDisplayTranslation(outputSong?.lyrics.orEmpty().any { it.translation != null })
            remote.setSong(outputSong)
            publishedSong = outputSong
        }
        val playing = outputSong != null && player.isPlaying
        if (outputSong != null && (songChanged || seek || publishedPlaying != playing)) {
            val position = player.currentPosition.coerceAtLeast(0)
            remote.setPosition(position)
            remote.seekTo(position)
        }
        if (publishedPlaying != playing) {
            remote.setPlaybackState(playing)
            publishedPlaying = playing
        }
        updatePositionFeed(playing && remote.isActive)
    }

    private fun updatePositionFeed(active: Boolean) {
        if (!active) {
            positionFeed?.cancel()
            positionFeed = null
        } else if (positionFeed?.isActive != true) {
            val remote = provider?.player ?: return
            positionFeed = scope.launch {
                while (isActive && remote.isActive) {
                    remote.setPosition(player.currentPosition.coerceAtLeast(0))
                    delay(200)
                }
            }
        }
    }

    fun close() {
        player.removeListener(this)
        disconnect()
    }

    private fun disconnect() {
        updatePositionFeed(false)
        lyricLoad?.cancel()
        lyricLoad = null
        lyricSource = null
        lines = emptyList()
        publishedSong = null
        publishedPlaying = false
        val connection = provider ?: return
        provider = null
        runCatching { connection.player.setPlaybackState(false) }
        runCatching { connection.player.setSong(null) }
        runCatching { connection.destroy() }.onFailure { Log.w("SonaLyricon", "Could not close the lyrics provider", it) }
    }
}

private fun lyriconLines(lines: List<LyricLine>, duration: Long): List<RichLyricLine> {
    val timed = lines.filter { it.text.isNotBlank() && it.timeMs in 0 until Long.MAX_VALUE }
        .associateBy { it.timeMs }.values.sortedBy { it.timeMs }
    return timed.mapIndexed { index, line ->
        RichLyricLine(
            begin = line.timeMs,
            end = timed.getOrNull(index + 1)?.timeMs ?: maxOf(duration, line.timeMs + 1),
            text = line.text,
            translation = line.translation.takeIf(String::isNotBlank),
        )
    }
}
