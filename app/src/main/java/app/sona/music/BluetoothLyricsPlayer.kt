package app.sona.music

import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/** Publishes the active lyric to the system media card and Bluetooth displays. */
@UnstableApi
internal class BluetoothLyricsPlayer(
    private val source: Player,
    private val app: MusicApplication,
    private val scope: CoroutineScope,
) : ForwardingSimpleBasePlayer(source) {
    private var enabled = false
    private var songKey: String? = null
    private var lines = emptyList<LyricLine>()
    private val publishedLine = MutableStateFlow<String?>(null)
    val lyricUpdates = publishedLine.asStateFlow()
    private var originalSessionTitle = false
    private var loadJob: Job? = null
    private var nextLineJob: Job? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (enabled && events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) refresh()
        }
    }

    fun attachLyrics() {
        source.addListener(listener)
        scope.launch {
            snapshotFlow { app.settings.bluetoothLyricsEnabled }.collect { active ->
                enabled = active
                refresh()
            }
        }
    }

    fun detachLyrics() {
        source.removeListener(listener)
        loadJob?.cancel()
        nextLineJob?.cancel()
    }

    override fun getState(): State {
        val state = super.getState()
        if (originalSessionTitle) return state
        val line = lyricFor(source.currentMediaItem?.mediaId) ?: return state
        val metadata = state.currentMetadata.buildUpon().setTitle(line).setDisplayTitle(line).build()
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, metadata).build()
    }

    fun lyricFor(mediaId: String?): String? = publishedLine.value?.takeIf {
        mediaId != null && mediaId == songKey && source.playbackState != Player.STATE_IDLE &&
            source.playbackState != Player.STATE_ENDED
    }

    fun useOriginalSessionTitle(value: Boolean) {
        if (originalSessionTitle == value) return
        originalSessionTitle = value
        invalidateState()
    }

    private fun refresh() {
        val item = source.currentMediaItem?.takeIf {
            enabled && source.playbackState != Player.STATE_IDLE && source.playbackState != Player.STATE_ENDED
        }
        if (item?.mediaId != songKey) {
            loadJob?.cancel()
            songKey = item?.mediaId
            lines = emptyList()
            if (item != null) {
                val song = songFromItem(item)
                loadJob = scope.launch {
                    try {
                        lines = withContext(Dispatchers.IO) {
                            val lyrics = if (song.isLocal) LocalLyricsReader(app, app.settings).load(song).lines
                                else app.api.lyrics(song.id)
                            val rules = app.settings.lyricFilterRules
                            lyrics.map { if (rules.matches(it.text)) it.copy(text = "") else it }
                        }
                        publishLine()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SonaBluetoothLyrics", "Could not load timed lyrics")
                    }
                }
            }
        }
        publishLine()
    }

    private fun publishLine() {
        nextLineJob?.cancel()
        nextLineJob = null
        val position = source.currentPosition
        val index = activeLyric(lines, position)
        val line = lines.getOrNull(index)?.text?.takeIf(String::isNotBlank)
        if (line != publishedLine.value) {
            publishedLine.value = line
            if (!originalSessionTitle) invalidateState()
        }
        if (source.isPlaying) {
            val next = lines.getOrNull(index + 1) ?: return
            val waitMs = ceil((next.timeMs - position) / source.playbackParameters.speed.toDouble()).toLong()
            nextLineJob = scope.launch {
                delay(waitMs.coerceAtLeast(16L))
                nextLineJob = null
                publishLine()
            }
        }
    }
}
