package app.sona.music

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.concurrent.ConcurrentHashMap

internal val qualityOptions = linkedMapOf("standard" to "标准", "exhigh" to "极高", "lossless" to "无损", "hires" to "Hi-Res")
data class StreamInfo(val url: String, val level: String, val format: String, val bitrate: Long, val size: Long)

internal class PlaybackQuality(private val app: MusicApplication) {
    val overrides = ConcurrentHashMap<Long, String>()
    val actual = ConcurrentHashMap<Long, StreamInfo>()
    private val resolved = ConcurrentHashMap<String, Pair<Long, StreamInfo>>()
    private val pinned = ConcurrentHashMap<String, StreamInfo>()
    private var previousId: Long? = null
    @Volatile var policyChanged: (() -> Unit)? = null
    fun transition(uri: String?, id: Long?) {
        if (previousId != id) previousId?.let { overrides.remove(it) }
        previousId = id
        pinned.keys.removeAll { it != uri }
    }
    fun forPlayback(id: Long, uri: String): StreamInfo {
        val info = pinned[uri] ?: resolve(id).also { pinned[uri] = it }
        actual[id] = info
        return info
    }
    fun preferred(id: Long): String = overrides[id] ?: run {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        val mobile = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true || manager.isActiveNetworkMetered
        if (mobile) app.settings.mobileQuality.takeUnless { it == "default" } ?: app.settings.defaultQuality else app.settings.defaultQuality
    }
    fun resolve(id: Long, explicit: String? = null): StreamInfo {
        val level = explicit ?: preferred(id)
        val key = "$id:$level"
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = resolved[key]?.takeIf { now - it.first < 60_000 }?.second
        val info = cached ?: run {
            try { app.api.streamInfo(id, level) }
            catch (e: java.io.IOException) {
                if (explicit != null || level == "standard") throw e
                app.api.streamInfo(id, "standard")
            }
        }.also { resolved[key] = now to it }
        return info
    }
}
