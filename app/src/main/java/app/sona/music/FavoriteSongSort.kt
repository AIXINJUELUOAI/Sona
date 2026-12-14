package app.sona.music

internal enum class FavoriteSongSort(val label: String, val metadataSort: LocalSongSort? = null) {
    Title("歌名", LocalSongSort.Title), Artist("歌手", LocalSongSort.Artist),
    Album("专辑", LocalSongSort.Album), FavoritedAt("收藏时间")
}

internal data class FavoriteSort(val field: FavoriteSongSort = FavoriteSongSort.FavoritedAt,
    val descending: Boolean = field == FavoriteSongSort.FavoritedAt)

/** Retain the existing song-name order for ties and for songs without a reliable date. */
internal fun orderByFavoriteTime(songsByTitle: List<Song>, times: Map<String, Long>, descending: Boolean): List<Song> {
    val timeOrder = nullsLast(if (descending) reverseOrder<Long>() else naturalOrder<Long>())
    return songsByTitle.sortedWith(compareBy(timeOrder) { times[it.key] })
}

internal data class FavoriteTracks(val ids: List<Long> = emptyList(), val times: Map<String, Long> = emptyMap())

/** Keep the server's track sequence intact. Insert dated local and newly liked tracks
 * before the next older cloud track; no synthetic date is assigned to a missing timestamp. */
internal fun mergeFavoriteTracks(songs: List<Song>, ids: List<Long>, times: Map<String, Long>, descending: Boolean): List<Song> {
    val byId = songs.filterNot { it.isLocal }.associateBy { it.id }
    val cloud = ids.mapNotNull(byId::get)
    val placed = cloud.mapTo(hashSetOf()) { it.key }
    val extra = orderByFavoriteTime(songs.filterNot { it.key in placed }, times, descending)
    var cursor = 0
    return buildList {
        for (song in if (descending) cloud else cloud.asReversed()) {
            val at = times[song.key]
            while (at != null && cursor < extra.size) {
                val next = times[extra[cursor].key] ?: break
                if (if (descending) next < at else next > at) break
                add(extra[cursor++])
            }
            add(song)
        }
        addAll(extra.drop(cursor))
    }
}
