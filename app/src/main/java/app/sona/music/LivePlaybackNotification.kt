package app.sona.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import android.net.Uri
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** A separate promoted notification that uses the existing player and lyric metadata. */
@RequiresApi(36)
@UnstableApi
internal class LivePlaybackNotification(
    private val context: Context,
    private val session: MediaSession,
    private val settings: MusicSettings,
    private val lyricsPlayer: BluetoothLyricsPlayer,
    private val scope: CoroutineScope,
) {
    private data class Card(val title: String, val chipTitle: String, val artist: String?, val playing: Boolean, val cover: Bitmap?)

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val player = session.player
    private val executor = ContextCompat.getMainExecutor(context)
    private var posted: Card? = null
    private var playedInSession = false
    private var dismissed = false
    private var coverUri: Uri? = null
    private var cover: Bitmap? = null
    private var attached = false
    private var settingsJob: Job? = null
    private var promotionCheck: Job? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED)) refresh()
        }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (posted == null || !settings.livePlaybackNotification) return
            when (intent.action) {
                Next -> if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.play() }
                Previous -> { player.seekToPrevious(); player.play() }
                PlayPause -> if (player.playWhenReady) player.pause() else player.play()
                Dismiss -> { dismissed = true; clearNotification() }
            }
        }
    }

    fun attach() {
        attached = true
        manager.cancel(NotificationId)
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(Next); addAction(Previous); addAction(PlayPause); addAction(Dismiss)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        player.addListener(listener)
        settingsJob = scope.launch {
            snapshotFlow { settings.livePlaybackNotification to settings.bluetoothLyricsEnabled }
                .combine(lyricsPlayer.lyricUpdates) { _, _ -> Unit }.collect { refresh() }
        }
    }

    fun detach() {
        attached = false
        settingsJob?.cancel()
        player.removeListener(listener)
        context.unregisterReceiver(receiver)
        clearNotification()
    }

    private fun refresh() {
        val item = player.currentMediaItem?.takeIf {
            player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
        }
        if (item == null) playedInSession = false
        else if (player.playWhenReady) playedInSession = true
        if (!settings.livePlaybackNotification || !playedInSession) dismissed = false
        if (item == null || !settings.livePlaybackNotification || !playedInSession || dismissed ||
            !manager.areNotificationsEnabled() || !manager.canPostPromotedNotifications()) {
            clearNotification()
            return
        }
        val original = item.mediaMetadata
        loadCover(original.artworkUri)
        val songTitle = original.title?.toString()?.takeIf(String::isNotBlank) ?: "正在播放"
        val lyricTitle = if (settings.bluetoothLyricsEnabled) lyricsPlayer.lyricFor(item.mediaId) else null
        val card = Card(lyricTitle ?: songTitle, shortSongTitle(songTitle),
            original.artist?.toString(), player.playWhenReady, cover)
        if (card == posted) return

        val firstPost = posted == null
        if (firstPost) manager.createNotificationChannel(
            NotificationChannel(ChannelId, "播放实时通知", NotificationManager.IMPORTANCE_LOW))
        val builder = Notification.Builder(context, ChannelId)
            .setSmallIcon(R.drawable.ic_live_music)
            .setShortCriticalText(card.chipTitle)
            .setContentTitle(card.title)
            .setContentText(card.artist)
            .setContentIntent(session.sessionActivity)
            .setDeleteIntent(actionIntent(Dismiss))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            // The extra is supported from API 36. The builder convenience method arrived in 36.1.
            .addExtras(Bundle().apply { putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true) })
            .addAction(action(Previous, android.R.drawable.ic_media_previous, "上一首"))
            .addAction(if (card.playing) action(PlayPause, android.R.drawable.ic_media_pause, "暂停")
                else action(PlayPause, android.R.drawable.ic_media_play, "播放"))
            .addAction(action(Next, android.R.drawable.ic_media_next, "下一首"))
        card.cover?.let { builder.setLargeIcon(it) }
        val notification = builder.build()
        if (!notification.hasPromotableCharacteristics()) return
        try {
            manager.notify(NotificationId, notification)
        } catch (_: SecurityException) {
            clearNotification()
            return
        }
        posted = card
        if (firstPost) {
            promotionCheck = scope.launch {
                delay(1_500)
                val active = manager.activeNotifications.firstOrNull { it.id == NotificationId && it.tag == null }
                if (active != null && active.notification.flags and Notification.FLAG_PROMOTED_ONGOING == 0) {
                    dismissed = true
                    clearNotification()
                }
            }
        }
    }

    private fun loadCover(uri: Uri?) {
        if (uri == coverUri) return
        coverUri = uri
        cover = null
        uri ?: return
        val artwork = session.bitmapLoader.loadBitmap(uri)
        artwork.addListener({
            if (attached && uri == coverUri) {
                cover = runCatching { Futures.getDone(artwork) }.getOrNull()?.let { bitmap ->
                    val largestSide = maxOf(bitmap.width, bitmap.height)
                    if (largestSide <= 192) bitmap else Bitmap.createScaledBitmap(bitmap,
                        (bitmap.width * 192 / largestSide).coerceAtLeast(1),
                        (bitmap.height * 192 / largestSide).coerceAtLeast(1), true)
                }
                refresh()
            }
        }, executor)
    }

    private fun shortSongTitle(title: String): String {
        val text = title.replace('\n', ' ').replace('\r', ' ').trim()
        val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        var start = boundaries.first()
        var ellipsisEnd = start
        var count = 0
        var width = 0
        while (start < text.length) {
            val end = boundaries.next()
            val codePoint = text.codePointAt(start)
            val eastAsianWidth = UCharacter.getIntPropertyValue(codePoint, UProperty.EAST_ASIAN_WIDTH)
            val wide = eastAsianWidth == UCharacter.EastAsianWidth.WIDE || eastAsianWidth == UCharacter.EastAsianWidth.FULLWIDTH ||
                UCharacter.hasBinaryProperty(codePoint, UProperty.EMOJI_PRESENTATION)
            width += if (wide) 2 else 1
            count++
            if (width > 8 || count > 7) return text.substring(0, ellipsisEnd).trimEnd() + "…"
            if (count < 7) ellipsisEnd = end
            start = end
        }
        return text
    }

    private fun action(action: String, icon: Int, label: String) =
        Notification.Action.Builder(Icon.createWithResource(context, icon), label, actionIntent(action)).build()

    private fun actionIntent(action: String) = PendingIntent.getBroadcast(context, 0,
        Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)

    private fun clearNotification() {
        promotionCheck?.cancel()
        promotionCheck = null
        if (posted != null) manager.cancel(NotificationId)
        posted = null
    }

    private companion object {
        const val ChannelId = "live_playback"
        const val NotificationId = 2_025_036
        const val Next = "app.sona.music.live.NEXT"
        const val Previous = "app.sona.music.live.PREVIOUS"
        const val PlayPause = "app.sona.music.live.PLAY_PAUSE"
        const val Dismiss = "app.sona.music.live.DISMISS"
    }
}
