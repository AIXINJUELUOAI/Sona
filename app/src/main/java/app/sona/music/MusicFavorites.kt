package app.sona.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One account-scoped state and write path for the app and the system media controls. */
internal class MusicFavorites(private val app: MusicApplication) {
    var profile by mutableStateOf<Profile?>(null)
        private set
    private var confirmedCloud by mutableStateOf(emptySet<Long>())
    private class PendingFavorite(val liked: Boolean)
    private val pendingCloud = mutableStateMapOf<Long, PendingFavorite>()
    val cloud: Set<Long>
        get() = if (pendingCloud.isEmpty()) confirmedCloud else confirmedCloud.toMutableSet().apply {
            pendingCloud.forEach { (id, request) -> if (request.liked) add(id) else remove(id) }
        }
    var local by mutableStateOf(app.settings.localFavorites())
    val changing: Boolean get() = pendingCloud.isNotEmpty()
    private var loadedFor: Long? = null
    private var generation = 0
    private val mutex = Mutex()

    fun updateProfile(user: Profile?) {
        if (user == null || profile?.id != user.id) {
            generation++; loadedFor = null; confirmedCloud = emptySet(); pendingCloud.clear()
        }
        profile = user
    }
    fun replaceCloud(ids: Set<Long>) { confirmedCloud = ids; loadedFor = profile?.id }
    fun isLiked(song: Song) = if (song.isLocal) song.key in local else song.id in cloud

    suspend fun refresh(force: Boolean = true) = mutex.withLock {
        if (!force && profile != null && loadedFor == profile?.id) return@withLock
        val start = generation
        val user = withContext(Dispatchers.IO) { if (app.settings.cookie.isBlank()) null else app.api.profile() }
        if (generation != start) return@withLock
        // Account information remains usable if loading the favorite list fails separately.
        updateProfile(user)
        if (user == null) { replaceCloud(emptySet()); return@withLock }
        val accountGeneration = generation
        val ids = withContext(Dispatchers.IO) { app.api.liked(user.id) }
        if (generation == accountGeneration && profile?.id == user.id) replaceCloud(ids)
    }

    suspend fun refreshIds(user: Profile): Set<Long> = mutex.withLock {
        val start = generation
        val ids = withContext(Dispatchers.IO) { app.api.liked(user.id) }
        if (generation == start && profile?.id == user.id) replaceCloud(ids)
        cloud
    }

    suspend fun toggle(song: Song): Boolean {
        if (song.isLocal) {
            val previous = local
            val next = !isLiked(song)
            local = if (next) local + song.key else local - song.key
            try {
                app.settings.setLocalFavorite(song, next)
            } catch (e: Exception) {
                local = previous
                throw e
            }
            return next
        }
        check(app.settings.cookie.isNotBlank()) { "请先在 Sona 中登录网易云账号" }
        val user = profile ?: mutex.withLock {
            val start = generation
            val loaded = profile ?: withContext(Dispatchers.IO) { app.api.profile() }
                ?: error("请先在 Sona 中登录网易云账号")
            check(generation == start) { "账号已切换，请重试" }
            updateProfile(loaded)
            loaded
        }
        val start = generation
        val request = PendingFavorite(!isLiked(song))
        // Publish before waiting for network work; refreshes keep the latest pending choice visible.
        pendingCloud[song.id] = request
        try {
            return mutex.withLock {
                check(generation == start && profile?.id == user.id) { "账号已切换，请重试" }
                if (loadedFor != user.id) {
                    val ids = withContext(Dispatchers.IO) { app.api.liked(user.id) }
                    check(generation == start && profile?.id == user.id) { "账号已切换，请重试" }
                    replaceCloud(ids)
                }
                withContext(Dispatchers.IO) { app.api.like(song.id, request.liked, user.id) }
                check(generation == start && profile?.id == user.id) { "账号已切换，请重试" }
                confirmedCloud = if (request.liked) confirmedCloud + song.id else confirmedCloud - song.id
                request.liked
            }
        } finally {
            // An older result must not clear a newer click; failure reveals the confirmed state.
            if (pendingCloud[song.id] === request) pendingCloud.remove(song.id)
        }
    }
}
