package expo.modules.homeview

import org.json.JSONArray
import org.json.JSONObject

internal data class HomeItem(
    val id: String,
    val title: String,
    val artist: String = "",
    val artwork: String = "",
    val thumbnail: String = "",
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val dateAdded: Long = 0,
    val downloadedAt: Long? = null,
    val trackIds: List<String> = emptyList(),
    /** Milliseconds. */
    val duration: Long = 0,
) {
    /** One honest quality mark for list rows: 24-BIT beats the codec name when it applies. */
    val qualityBadge: String get() = when {
        bitDepth >= 24 -> "${bitDepth}-BIT"
        codec.isNotBlank() -> codec.uppercase(java.util.Locale.ROOT).take(5)
        else -> ""
    }
    val durationLabel: String get() {
        if (duration <= 0) return ""
        val total = duration / 1000
        return "%d:%02d".format(total / 60, total % 60)
    }
    /**
     * Home cards can be considerably larger than the 128 px thumbnail generated for
     * compact lists. Prefer the full artwork and let Glide downsample it to the exact
     * rendered size; the thumbnail remains a cheap fallback for missing/broken art.
     */
    val displayArtwork: String get() = artwork.ifEmpty { thumbnail }
    val fallbackThumbnail: String get() = thumbnail.takeUnless { it == displayArtwork }.orEmpty()

    companion object {
        fun parse(item: JSONObject) = HomeItem(
            id = item.getString("id"), title = item.optString("title"), artist = item.optString("artist"),
            artwork = item.optString("artwork"), thumbnail = item.optString("thumbnail"),
            codec = item.optString("codec"), sampleRate = item.optInt("sampleRate"), bitDepth = item.optInt("bitDepth"),
            dateAdded = item.optLong("dateAdded"),
            downloadedAt = if (item.opt("downloadedAt") is Number) item.optLong("downloadedAt") else null,
            trackIds = item.optJSONArray("trackIds")?.let { ids -> (0 until ids.length()).map { ids.getString(it) } }.orEmpty(),
            duration = item.optLong("duration"),
        )
        fun parseList(array: JSONArray): List<HomeItem> = (0 until array.length())
            .map { parse(array.getJSONObject(it)) }.filter { it.id.isNotBlank() }.distinctBy { it.id }
    }
}

internal data class HomePlaylist(val id: String, val name: String, val updatedAt: Long)
/** `text` carries a row's own words (a day heading); `items` its music. */
internal data class HomeRow(val key: String, val items: List<HomeItem> = emptyList(), val text: String = "")

/** What "Seguir escuchando" shows: the loaded track, or the last one played. */
internal data class HomeNowPlaying(val item: HomeItem, val playing: Boolean, val progress: Float, val loaded: Boolean) {
    companion object {
        fun parse(raw: String): HomeNowPlaying? = runCatching {
            val json = JSONObject(raw)
            if (!json.has("id")) return null
            HomeNowPlaying(HomeItem.parse(json), json.optBoolean("playing"),
                json.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f), json.optBoolean("loaded"))
        }.getOrNull()
    }
}

internal data class HomeCounts(val songs: Int, val playlists: Int, val albums: Int, val artists: Int)

/** Immutable projections calculated on the worker; no sorting on the UI thread or during playback. */
internal class HomeCatalog(raw: String) {
    private val json = JSONObject(raw)
    val songs = HomeItem.parseList(json.optJSONArray("songs") ?: JSONArray())
    private val byId = songs.associateBy { it.id }
    private val added = songs.sortedByDescending { it.dateAdded }.take(8)
    private val allAlbums = HomeItem.parseList(json.optJSONArray("albums") ?: JSONArray())
    private val albums = allAlbums
        .sortedByDescending { album -> album.trackIds.maxOfOrNull { byId[it]?.dateAdded ?: 0 } ?: 0 }.take(4)
    val playlists = (json.optJSONArray("playlists") ?: JSONArray()).let { items ->
        (0 until items.length()).map { index -> items.getJSONObject(index).let {
            HomePlaylist(it.getString("id"), it.optString("name"), it.optLong("updatedAt"))
        } }.sortedByDescending { it.updatedAt }
    }
    val counts = HomeCounts(
        songs = songs.size,
        playlists = playlists.size,
        albums = allAlbums.size,
        artists = songs.asSequence().map { it.artist.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().count(),
    )

    fun rows(recent: List<HomeItem>, today: (Long) -> String): List<HomeRow> = buildList {
        add(HomeRow("top"))
        if (recent.isNotEmpty()) add(HomeRow("recentlyPlayed", recent.take(10).map { byId[it.id] ?: it }))
        if (added.isNotEmpty()) {
            add(HomeRow("section:recentlyAdded"))
            var day = ""
            added.forEach { item ->
                val label = today(item.dateAdded)
                if (label != day) { day = label; add(HomeRow("day:$label", text = label)) }
                add(HomeRow("track:${item.id}", listOf(item)))
            }
        }
        if (albums.isNotEmpty()) {
            add(HomeRow("section:albumsSection"))
            albums.chunked(2).forEachIndexed { index, pair -> add(HomeRow("albums:$index", pair)) }
        }
        if (songs.isEmpty()) add(HomeRow("empty"))
    }
}
