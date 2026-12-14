package app.sona.music

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Display metadata only. Session credentials and expiring audio links never belong here. */
internal data class HomeCache(
    val user: Profile?, val likes: Set<Long>, val lists: List<MusicList>,
    val discovery: List<MusicList>, val daily: List<Song>, val date: LocalDate?, val refreshedAt: Long
) {
    fun encode(): String {
        fun playlists(items: List<MusicList>) = JSONArray(items.map {
            JSONObject().put("id", it.id).put("name", it.name).put("picUrl", it.cover).put("trackCount", it.count)
        })
        return JSONObject().put("id", user?.id ?: 0L).put("name", user?.name).put("avatar", user?.avatarUrl)
            .put("likes", JSONArray(likes.toList())).put("lists", playlists(lists))
            .put("discovery", playlists(discovery)).put("daily", JSONArray(daily.map(::songJson)))
            .put("day", date?.toString()).put("updated", refreshedAt).toString()
    }

    companion object {
        fun decode(text: String): HomeCache? = runCatching {
            val data = JSONObject(text)
            val user = data.getLong("id").takeIf { it > 0 }?.let { Profile(it, data.getString("name"), data.optString("avatar")) }
            val ids = data.getJSONArray("likes")
            HomeCache(user, (0 until ids.length()).map(ids::getLong).toSet(),
                data.getJSONArray("lists").objects().map(::parseList),
                data.getJSONArray("discovery").objects().map(::parseList),
                data.getJSONArray("daily").objects().map(::parseSong),
                data.optString("day").takeIf { it.isNotBlank() }?.let(LocalDate::parse), data.getLong("updated"))
        }.getOrNull()
    }
}

internal data class PlayerPreview(val song: Song, val position: Long)

/** Small first-paint data, not a second copy of the whole library. */
internal data class LocalHomePreview(val daily: List<Song>, val collections: List<LocalCollection>) {
    fun encode(filter: LocalFilter): String {
        val cards = collections.map { card ->
            val songs = if (card.key == "favorites") emptyList() else card.songs.take(60)
            JSONObject().put("key", card.key).put("title", card.title).put("songs", JSONArray(songs.map(::songJson)))
        }
        return JSONObject().put("filter", filter.encode()).put("daily", JSONArray(daily.map(::songJson)))
            .put("cards", JSONArray(cards)).toString()
    }

    companion object {
        fun decode(text: String, filter: LocalFilter): LocalHomePreview? = runCatching {
            val data = JSONObject(text)
            if (data.getString("filter") != filter.encode()) return null
            fun songs(array: JSONArray) = array.objects().map { parseSong(it).copy(artists = emptyList()) }
            LocalHomePreview(songs(data.getJSONArray("daily")), data.getJSONArray("cards").objects().map {
                LocalCollection(it.getString("key"), it.getString("title"), songs(it.getJSONArray("songs")))
            })
        }.getOrNull()
    }
}
