package app.sona.music

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.media.MediaScannerConnection
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

val audioPermission: String
    get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

fun canReadLocalMusic(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED

// Match complete directory segments, not titles, extensions or arbitrary "record" substrings.
private val recordingFolders = setOf("recordings", "recording", "soundrecorder", "voicerecorder",
    "call", "callrecord", "callrecords", "callrecording", "callrecordings", "callrec", "recorder",
    "录音", "录音机", "通话录音", "电话录音")
private val toneFolders = setOf("ringtones", "notifications", "alarms", "铃声", "通知音", "闹钟")
private val separators = Regex("[ _-]")

/** MediaStore owns indexing and storage access; no raw paths or all-files permission. */
@UnstableApi
suspend fun scanLocalMusic(context: Context, force: Boolean = false): List<Song> {
    val app = context.applicationContext as MusicApplication
    return app.localLibrary.read(force).visible(app.settings.localFilter)
}

@UnstableApi
internal suspend fun scanAudioIndex(context: Context, force: Boolean, existing: Map<Long, IndexedAudio>): List<IndexedAudio> {
    check(canReadLocalMusic(context)) { "请允许读取音乐后再扫描" }
    val media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val columns = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID,
        MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DISPLAY_NAME,
        MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_ADDED,
        MediaStore.Audio.Media.RELATIVE_PATH, MediaStore.Audio.Media.IS_RINGTONE,
        MediaStore.Audio.Media.IS_ALARM, MediaStore.Audio.Media.IS_NOTIFICATION,
        MediaStore.Audio.Media.VOLUME_NAME).toMutableList()
    if (Build.VERSION.SDK_INT >= 30) columns.add(MediaStore.Audio.Media.GENERATION_MODIFIED)
    if (Build.VERSION.SDK_INT >= 31) columns.add(MediaStore.Audio.Media.IS_RECORDING)
    val songs = mutableListOf<IndexedAudio>()
    val cursor = context.contentResolver.query(media, columns.toTypedArray(),
        "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.IS_PENDING} = 0", null,
        "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC") ?: error("本地音乐列表暂时不可用，请重试")
    cursor.use {
        while (it.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val id = it.getLong(0)
            val generation = if (Build.VERSION.SDK_INT >= 30) it.getLong(15) else 0
            val old = existing[-id]
            if (generation > 0 && old != null && generation == old.generation) {
                songs += old
                continue
            }
            val path = it.getString(10).orEmpty().trim('/')
            val volume = it.getString(14).orEmpty()
            val folder = if (volume.isEmpty() || volume == MediaStore.VOLUME_EXTERNAL_PRIMARY)
                path.ifEmpty { "/" } else "$volume:/$path"
            val parts = path.lowercase(java.util.Locale.ROOT).split('/').map { name -> name.replace(separators, "") }
            val recording = (Build.VERSION.SDK_INT >= 31 && it.getInt(16) != 0) || parts.any(recordingFolders::contains)
            val tone = it.getInt(11) != 0 || it.getInt(12) != 0 || it.getInt(13) != 0 || parts.any(toneFolders::contains)
            val albumId = it.getLong(4)
            val artist = it.getString(2).orEmpty().takeUnless { name -> name == "<unknown>" || name.isBlank() } ?: "未知歌手"
            val song = Song(-id, it.getString(1).orEmpty().ifBlank { it.getString(6).orEmpty().substringBeforeLast('.') },
                artist, it.getString(3).orEmpty().takeUnless { name -> name == "<unknown>" }.orEmpty(),
                if (albumId > 0) "content://media/external/audio/albumart/$albumId" else "", it.getLong(5),
                ContentUris.withAppendedId(media, id).toString(), it.getLong(9))
            songs += IndexedAudio(enrichWavSong(context, song, it.getString(6).orEmpty(), it.getLong(7), it.getLong(8), force),
                folder, it.getLong(8), recording, tone, generation)
        }
    }
    return songs.distinctBy { it.song.key }
}

/** Re-index known audio paths and discover files in accessible Music/Download folders. */
@Suppress("DEPRECATION")
internal suspend fun rescanLocalFiles(context: Context): Int {
    val paths = linkedSetOf<String>()
    context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Audio.Media.DATA), "${MediaStore.Audio.Media.IS_PENDING} = 0", null, null)?.use { cursor ->
        while (cursor.moveToNext()) {
            currentCoroutineContext().ensureActive()
            cursor.getString(0)?.takeIf { it.isNotBlank() }?.let(paths::add)
        }
    }
    val roots = (listOf(Environment.getExternalStorageDirectory()) + context.getExternalFilesDirs(null)
        .mapNotNull { it?.parentFile?.parentFile?.parentFile?.parentFile }).distinct()
    val extensions = setOf("mp3", "flac", "wav", "wave", "m4a", "m4b", "aac", "ogg", "opus", "amr", "aiff", "aif")
    for (root in roots) for (name in listOf(Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_DOWNLOADS)) {
        for (file in File(root, name).walkTopDown().onFail { _, _ -> }) {
            currentCoroutineContext().ensureActive()
            if (file.isFile && file.extension.lowercase(java.util.Locale.ROOT) in extensions) paths += file.absolutePath
        }
    }
    if (paths.isEmpty()) return 0
    return try { withTimeout(90_000) {
        suspendCancellableCoroutine { continuation ->
            val remaining = AtomicInteger(paths.size)
            val failed = AtomicInteger()
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { path, uri ->
                if (uri == null && path != null && File(path).isFile) failed.incrementAndGet()
                if (remaining.decrementAndGet() == 0 && continuation.isActive) continuation.resume(failed.get())
            }
        }
    } } catch (e: TimeoutCancellationException) { throw java.io.IOException("系统音乐库重新索引超时，请重试", e) }
}
