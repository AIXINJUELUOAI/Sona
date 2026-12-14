package app.sona.music

import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class LocalFilter(
    val recordings: Boolean = true, val tones: Boolean = true,
    val seconds: Int = 0, val kib: Int = 0,
    val include: Set<String> = emptySet(), val exclude: Set<String> = emptySet()
) {
    fun accepts(row: IndexedAudio): Boolean {
        if (row.folder in exclude || (include.isNotEmpty() && row.folder !in include)) return false
        if ((recordings && row.recording) || (tones && row.tone)) return false
        return row.song.duration >= seconds * 1000L && row.bytes >= kib * 1024L
    }

    fun encode(): String = JSONObject().put("recordings", recordings).put("tones", tones)
        .put("seconds", seconds).put("kib", kib).put("include", JSONArray(include.toList()))
        .put("exclude", JSONArray(exclude.toList())).toString()

    companion object {
        fun decode(value: String?): LocalFilter = runCatching {
            val json = JSONObject(value ?: return LocalFilter())
            fun folders(key: String) = json.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString).toSet() }
            LocalFilter(json.getBoolean("recordings"), json.getBoolean("tones"), json.getInt("seconds"),
                json.getInt("kib"), folders("include"), folders("exclude"))
        }.getOrDefault(LocalFilter())
    }
}

internal data class IndexedAudio(val song: Song, val folder: String, val bytes: Long,
    val recording: Boolean, val tone: Boolean, val generation: Long) {
    fun encode(): JSONArray = JSONArray().put(song.id).put(song.title).put(song.artist).put(song.album)
        .put(song.cover).put(song.duration).put(song.localUri).put(song.localDateAdded)
        .put(folder).put(bytes).put(recording).put(tone).put(generation)
}

internal class LocalIndex(val entries: List<IndexedAudio>) {
    val folders = entries.groupingBy { it.folder }.eachCount().toSortedMap()
    fun visible(filter: LocalFilter) = entries.asSequence().filter(filter::accepts).map { it.song }.toList()
}

/** Shared by the phone and car. Never use the persisted index without checking permission and volume identity. */
@UnstableApi
internal class LocalLibrary(private val context: Context) {
    private val disk = AtomicFile(File(context.cacheDir, "audio-index-v1.json"))
    private val lock = Mutex()
    private var volumes = ""
    private var stamp = ""
    private var index: LocalIndex? = null
    @Volatile private var invalidated = false

    fun invalidate() { invalidated = true }

    private fun restore(version: String) {
        runCatching {
            val json = JSONObject(disk.readFully().toString(Charsets.UTF_8))
            if (json.getString("volumes") != version) return
            val rows = json.getJSONArray("rows")
            val restored = LocalIndex((0 until rows.length()).map { n ->
                val a = rows.getJSONArray(n)
                val song = Song(a.getLong(0), a.getString(1), a.getString(2), a.getString(3),
                    a.getString(4), a.getLong(5), a.getString(6), a.getLong(7))
                IndexedAudio(song, a.getString(8), a.getLong(9), a.getBoolean(10), a.getBoolean(11), a.getLong(12))
            })
            stamp = json.getString("stamp")
            volumes = version
            index = restored
        }
    }

    private fun save(data: LocalIndex) {
        runCatching {
            val rows = JSONArray()
            data.entries.forEach { rows.put(it.encode()) }
            val bytes = JSONObject().put("volumes", volumes).put("stamp", stamp)
                .put("rows", rows).toString().toByteArray()
            val out = disk.startWrite()
            try { out.write(bytes); disk.finishWrite(out) }
            catch (e: Exception) { disk.failWrite(out); throw e }
        }
    }

    suspend fun read(force: Boolean = false): LocalIndex = withContext(Dispatchers.IO) {
        lock.withLock {
            check(canReadLocalMusic(context))
            // Android 10 has no generation counter; query it on foreground instead.
            val names = MediaStore.getExternalVolumeNames(context).sorted()
            val version = if (Build.VERSION.SDK_INT >= 30) runCatching {
                names.joinToString { "$it:${MediaStore.getVersion(context, it) ?: error("unmounted")}" }
            }.getOrDefault("") else ""
            val generation = if (Build.VERSION.SDK_INT >= 30 && version.isNotEmpty()) runCatching {
                names.joinToString { MediaStore.getGeneration(context, it).toString() }
            }.getOrDefault("") else ""
            if (!force && !invalidated && index == null && generation.isNotEmpty()) restore(version)
            val previous = index?.takeIf { version == volumes && generation.isNotEmpty() && !force && !invalidated }
            if (previous != null && generation == stamp) return@withLock previous
            invalidated = false
            val next = LocalIndex(scanAudioIndex(context, force, previous?.entries?.associateBy { it.song.id }.orEmpty()))
            index = next
            volumes = version
            stamp = generation
            if (generation.isNotEmpty()) save(next)
            next
        }
    }
}
