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
    private class PendingFavorite(val liked: Boolean, val at: Long = System.currentTimeMillis())
    private val pendingCloud = mutableStateMapOf<Long, PendingFavorite>()
    val cloud: Set<Long>
        get() = if (pendingCloud.isEmpty()) confirmedCloud else confirmedCloud.toMutableSet().apply {
            pendingCloud.forEach { (id, request) -> if (request.liked) add(id) else remove(id) }
        }
    var local by mutableStateOf(app.settings.localFavorites())
    var localTimes by mutableStateOf(app.settings.favoriteTimes())
        private set
    private var recordedCloudTimes by mutableStateOf(emptyMap<String, Long>())
    var cloudOrder by mutableStateOf(emptyList<Long>())
        private set
    private var remoteCloudTimes by mutableStateOf(emptyMap<String, Long>())
    val cloudTimes: Map<String, Long> get() = recordedCloudTimes + remoteCloudTimes
    val changing: Boolean get() = pendingCloud.isNotEmpty()
    private var loadedFor: Long? = null
    private var generation = 0
    private var cloudTimesVersion = 0
    private val mutex = Mutex()

    fun restoreHome(data: HomeCache) {
        if (profile != null || generation != 0 || data.user == null) return
        updateProfile(data.user)
        confirmedCloud = data.likes
        // Do not mark the cache as server-confirmed; a real refresh still has to run.
    }

    fun updateProfile(user: Profile?) {
        if (user == null || profile?.id != user.id) {
            generation++; loadedFor = null; confirmedCloud = emptySet(); pendingCloud.clear()
            recordedCloudTimes = user?.let { app.settings.favoriteTimes(it.id) }.orEmpty()
            remoteCloudTimes = emptyMap(); cloudOrder = emptyList()
        }
        profile = user
    }
    private fun saveCloudTimes(accountId: Long, times: Map<String, Long>) {
        if (times == recordedCloudTimes) return
        app.settings.setCloudFavoriteTimes(accountId, times)
        recordedCloudTimes = times
    }
    fun replaceCloud(ids: Set<Long>) {
        confirmedCloud = ids
        loadedFor = profile?.id
        profile?.id?.let { accountId -> saveCloudTimes(accountId, recordedCloudTimes.filterKeys { it.toLongOrNull()?.let(ids::contains) == true }) }
        remoteCloudTimes = remoteCloudTimes.filterKeys { it.toLongOrNull()?.let(ids::contains) == true }
    }
    suspend fun refreshCloudTimes(user: Profile) {
        val accountGeneration = generation
        val version = cloudTimesVersion
        val times = withContext(Dispatchers.IO) { app.api.favoriteTrackTimes(user.id) }
        if (generation == accountGeneration && profile?.id == user.id && cloudTimesVersion == version) {
            cloudOrder = times.ids
            remoteCloudTimes = times.times
        }
    }
    fun isLiked(song: Song) = if (song.isLocal) song.key in local else song.id in cloud

    suspend fun refresh(force: Boolean = true) = mutex.withLock {
        if (!force && profile != null && loadedFor == profile?.id) return@withLock
        val start = generation
        val session = app.settings.sessionVersion
        val user = withContext(Dispatchers.IO) { if (app.settings.cookie.isBlank()) null else app.api.profile() }
        if (generation != start || session != app.settings.sessionVersion) return@withLock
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
                val times = if (next) localTimes + (song.key to System.currentTimeMillis()) else localTimes - song.key
                app.settings.setLocalFavorite(song, next, times)
                localTimes = times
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
                cloudTimesVersion++
                cloudOrder = cloudOrder - song.id
                remoteCloudTimes = remoteCloudTimes - song.key
                saveCloudTimes(user.id, if (request.liked) recordedCloudTimes + (song.key to request.at) else recordedCloudTimes - song.key)
                request.liked
            }
        } finally {
            // An older result must not clear a newer click; failure reveals the confirmed state.
            if (pendingCloud[song.id] === request) pendingCloud.remove(song.id)
        }
    }
}
