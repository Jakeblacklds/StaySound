package expo.modules.playlistview

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else
    (0 until length()).mapNotNull { optJSONObject(it) }

internal fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

internal data class Song(val id: String, val title: String, val artist: String, val album: String,
    val artwork: String, val duration: Long, val dateAdded: Long, val remote: Boolean,
    val playable: Boolean, val tidalId: String, val spotifyId: String) {
    val subtitle get() = if (duration <= 0) artist else "$artist · ${clock(duration)}"
    companion object {
        fun parse(j: JSONObject) = Song(j.getString("id"), j.optString("title"), j.optString("artist"),
            j.optString("album"), j.optString("artwork"), j.optLong("duration").coerceAtLeast(0),
            j.optLong("dateAdded"), j.optBoolean("remote"), j.optBoolean("playable", true),
            j.optString("tidalId"), j.optString("spotifyId"))
    }
}
// memberId is the persisted relationship ID, song.id can be a downloaded local replacement.
internal data class Entry(val memberId: String, val song: Song)
internal data class LocalPlaylist(val id: String, val name: String, val description: String,
    val artwork: String, val updatedAt: Long, val readonly: Boolean, val entries: List<Entry>,
    /** Songs in it. The list of playlists carries only this, not the songs. */
    val count: Int = entries.size) {
    val playable get() = entries.filter { it.song.playable }
    val duration get() = entries.sumOf { it.song.duration }
}
internal data class Selection(val screen: String, val id: String = "") {
    companion object { fun parse(raw: String): Selection { val j = JSONObject(raw); return Selection(j.optString("screen"), j.optString("id")) } }
}
internal data class PlaylistAction(val action: String, val selection: Selection, val id: String = "",
    val memberId: String = "", val targetId: String = "", val name: String = "",
    val description: String = "", val artwork: String = "", val requestId: String = "",
    val trackIds: List<String> = emptyList()) {
    fun payload(): Map<String, Any> = mapOf("action" to action, "screen" to selection.screen,
        "playlistId" to selection.id, "id" to id, "memberId" to memberId, "targetId" to targetId,
        "name" to name, "description" to description, "artwork" to artwork, "requestId" to requestId, "trackIds" to trackIds)
}
internal class PlaylistCatalog(raw: String) {
    private val root = JSONObject(raw)
    val playlists = root.optJSONArray("playlists").objects().map { j ->
        LocalPlaylist(j.getString("id"), j.optString("name"), j.optString("description"), j.optString("artwork"),
            j.optLong("updatedAt"), j.optBoolean("readonly"), j.optJSONArray("entries").objects().map {
                Entry(it.getString("memberId"), Song.parse(it.getJSONObject("song")))
            }.distinctBy { it.memberId }, j.optInt("count", j.optJSONArray("entries")?.length() ?: 0))
    }.distinctBy { it.id }.sortedByDescending { it.updatedAt }
    val library = root.optJSONArray("library").objects().map(Song::parse).filter { !it.remote }
        .distinctBy { it.id }.sortedByDescending { it.dateAdded }
    fun find(id: String) = playlists.find { it.id == id }
    fun library(query: String): List<Song> {
        val needle = query.trim().lowercase(Locale.ROOT)
        return library.filter { needle.isEmpty() || "${it.title} ${it.artist} ${it.album}".lowercase(Locale.ROOT).contains(needle) }
    }
    /** Library songs by the artists already in the playlist, newest first: the sheet's opening offer. */
    fun suggestions(playlistId: String, limit: Int = 8): List<Song> {
        val playlist = find(playlistId) ?: return emptyList()
        val artists = playlist.entries.map { it.song.artist.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
        val present = playlist.entries.map { it.song.id }.toSet()
        return library.filter { it.id !in present && it.artist.trim().lowercase(Locale.ROOT) in artists }.take(limit)
    }
    fun contains(playlistId: String, song: Song) = find(playlistId)?.entries?.any { it.song.id == song.id } == true
    /** A catalogue song is a member under its own relationship ID or once resolved to a download. */
    fun contains(playlistId: String, song: CatalogSong) =
        find(playlistId)?.entries?.any { it.memberId == song.memberId || it.song.tidalId == song.id } == true
    fun owned(song: CatalogSong) = library.find { it.tidalId == song.id || it.id == song.memberId }
    fun emptyState(selection: Selection) = when {
        selection.screen == "list" && playlists.isEmpty() -> "emptyPlaylists"
        selection.screen == "detail" && find(selection.id) == null -> "notFound"
        selection.screen == "detail" && find(selection.id)?.entries?.isEmpty() == true -> "emptyTracks"
        else -> ""
    }
    fun action(selection: Selection, action: String, id: String = "", memberId: String = "",
        targetId: String = "", name: String = "", description: String = "", artwork: String = "",
        requestId: String = "", query: String = ""): PlaylistAction? {
        fun result(ids: List<String> = emptyList()) = PlaylistAction(action, selection, id, memberId, targetId,
            name.trim(), description, artwork, requestId, ids)
        if (action == "back") return result()
        if (selection.screen == "create") return when (action) {
            "create" -> if (name.isNotBlank()) result() else null
            "import" -> if (Regex("(spotify\\.com/playlist/|spotify:playlist:)", RegexOption.IGNORE_CASE).containsMatchIn(name)) result() else null
            "clipboard" -> result()
            else -> null
        }
        if (selection.screen == "list") return when (action) {
            "open" -> if (find(id) != null) result() else null
            "openCreate" -> result()
            else -> null
        }
        if (selection.screen != "detail") return null
        val playlist = find(selection.id) ?: return null
        val entry = playlist.entries.find { it.memberId == memberId && it.song.id == id }
        return when (action) {
            "edit" -> if (!playlist.readonly && name.isNotBlank()) result() else null
            "deletePlaylist", "pickCover", "cancelCover" -> if (!playlist.readonly) result() else null
            "play", "shuffle" -> if (entry?.song?.playable == true) result(playlist.playable.map { it.memberId }) else null
            "remove" -> if (!playlist.readonly && entry != null) result() else null
            "queue", "download" -> if (entry?.song?.playable == true && (action != "download" || entry.song.remote)) result() else null
            "deleteTrack", "deleteFile" -> if (entry != null && !entry.song.remote && library.any { it.id == id }) result() else null
            "addToPlaylist" -> if (entry != null && find(targetId)?.readonly == false) result() else null
            "newWithTrack" -> if (entry != null) result() else null
            "toggle" -> if (!playlist.readonly && library.any { it.id == id }) result() else null
            // Catalogue songs are not in this projection; TypeScript checks the ID against what it sent.
            "toggleRemote" -> if (!playlist.readonly && id.isNotBlank()) result() else null
            "discover", "catalogSearch" -> if (!playlist.readonly) result() else null
            // Every song saved on this phone goes, in playlist order; catalogue-only ones stay behind.
            "nearbySend" -> playlist.entries.filter { !it.song.remote }.map { it.memberId }.takeIf { it.isNotEmpty() }?.let(::result)
            "downloadAll" -> if (playlist.entries.any { it.song.remote && it.song.playable }) result() else null
            "cancelAll" -> result()
            "libraryPlay" -> if (library(query).any { it.id == id }) result(library(query).map { it.id }) else null
            else -> null
        }
    }
}

/** A catalogue result offered by the add sheet. [id] is the catalogue ID, never a library ID. */
internal data class CatalogSong(val id: String, val title: String, val artist: String, val album: String,
    val artwork: String, val duration: Long) {
    val memberId get() = "tidal_$id"
    val subtitle get() = if (duration <= 0) artist else "$artist · ${clock(duration)}"
    companion object {
        fun parse(array: JSONArray?) = array.objects().filter { it.optString("id").isNotBlank() }.map {
            CatalogSong(it.optString("id"), it.optString("title"), it.optString("artist"), it.optString("album"),
                it.optString("artwork"), it.optLong("duration").coerceAtLeast(0))
        }.distinctBy { it.id }
    }
}
/** What TypeScript found in the catalogue: one search answer plus the suggestions for this playlist. */
internal data class Discover(val requestId: Int = -1, val query: String = "", val status: String = "",
    val error: String = "", val results: List<CatalogSong> = emptyList(),
    val suggesting: Boolean = false, val suggestions: List<CatalogSong> = emptyList()) {
    companion object {
        fun parse(raw: String): Discover {
            val root = JSONObject(raw)
            val search = root.optJSONObject("search") ?: JSONObject()
            val offer = root.optJSONObject("suggestions") ?: JSONObject()
            return Discover(search.optInt("requestId", -1), search.optString("query"), search.optString("status"),
                search.optString("error"), CatalogSong.parse(search.optJSONArray("tracks")),
                offer.optBoolean("loading"), CatalogSong.parse(offer.optJSONArray("tracks")))
        }
    }
}
internal data class Transfer(val status: String = "idle", val progress: Int = 0)
internal data class Batch(val active: Boolean = false, val done: Int = 0, val total: Int = 0, val fraction: Float = 0f)
/** Download state per relationship ID, plus the "download everything" run when one is active. */
internal class Transfers(raw: String = "{}") {
    private val root = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    val items: Map<String, Transfer> = buildMap {
        val source = root.optJSONObject("items") ?: return@buildMap
        for (key in source.keys()) source.optJSONObject(key)?.let {
            put(key, Transfer(it.optString("status", "idle"), it.optInt("progress").coerceIn(0, 100)))
        }
    }
    val batch = root.optJSONObject("batch")?.let {
        Batch(it.optBoolean("active"), it.optInt("done"), it.optInt("total"), it.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f))
    } ?: Batch()
    operator fun get(memberId: String) = items[memberId] ?: Transfer()
}

internal data class AddRow(val key: String, val kind: Int, val title: String = "", val detail: String = "",
    val action: String = "", val song: Song? = null, val remote: CatalogSong? = null, val index: Int = 0) {
    companion object { const val SONG = 0; const val HEADING = 1; const val SKELETON = 2; const val MESSAGE = 3 }
}
/** Same debounce identity as Buscar: an edit invalidates the previous request before it answers. */
internal class AddSearch {
    var query = ""; private set
    var revision = 0; private set
    private var dispatched = -1
    fun edit(value: String) { query = value.trim(); revision++ }
    fun retry() { revision++ }
    fun dispatch(): Boolean { if (revision == dispatched) return false; dispatched = revision; return true }
    fun accepts(discover: Discover) = query.isNotEmpty() && discover.requestId == revision && discover.query == query
}
/** The add sheet's list as data, so its sections can be tested without a view. */
internal object AddSheet {
    val FILTERS = listOf("all" to "Todo", "library" to "Biblioteca", "catalog" to "Catálogo")
    private const val PREVIEW = 5
    fun rows(catalog: PlaylistCatalog, playlistId: String, query: String, filter: String,
        results: List<CatalogSong>, searching: Boolean, error: String,
        suggestions: List<CatalogSong>, suggesting: Boolean): List<AddRow> = buildList {
        val shown = HashSet<String>()
        fun heading(key: String, title: String, action: String = "") = add(AddRow("h:$key", AddRow.HEADING, title, action = action))
        fun local(song: Song) { if (shown.add(song.id)) add(AddRow("lib:${song.id}", AddRow.SONG, song = song)) }
        // A catalogue hit the listener already owns is offered as their own file.
        fun remote(song: CatalogSong) {
            val owned = catalog.owned(song)
            if (owned != null) local(owned) else if (shown.add(song.memberId)) add(AddRow("cat:${song.id}", AddRow.SONG, remote = song))
        }
        fun skeletons(count: Int) = repeat(count) { add(AddRow("skeleton:$it", AddRow.SKELETON, index = it)) }
        val matches = catalog.library(query)
        if (query.isEmpty()) {
            fun offers(limit: Int) {
                if (suggestions.isEmpty() && !suggesting) return
                heading("catalog", "Del catálogo, para esta playlist", if (suggestions.size > limit) "catalog" else "")
                if (suggestions.isEmpty()) skeletons(4) else suggestions.take(limit).forEach(::remote)
            }
            when (filter) {
                // The opening view samples all three sources; the catalogue sits above the long library tail.
                "all" -> {
                    val offer = catalog.suggestions(playlistId, PREVIEW - 1)
                    if (offer.isNotEmpty()) { heading("offer", "Va con esta playlist"); offer.forEach(::local) }
                    offers(PREVIEW)
                    val rest = matches.filter { it.id !in shown }.take(30)
                    if (rest.isNotEmpty()) {
                        heading("library", "Lo último en tu biblioteca", if (matches.size > rest.size + offer.size) "library" else "")
                        rest.forEach(::local)
                    }
                }
                "library" -> if (matches.isNotEmpty()) { heading("library", "Tu biblioteca · ${matches.size}"); matches.forEach(::local) }
                    else add(AddRow("empty", AddRow.MESSAGE, "Tu biblioteca está vacía",
                        "Busca una canción en el catálogo y agrégala; la descargas cuando quieras.", action = "catalog"))
                else -> offers(Int.MAX_VALUE)
            }
            if (isEmpty()) add(AddRow("welcome", AddRow.MESSAGE, "Busca cualquier canción",
                "Lo que no tengas en tu biblioteca se agrega desde el catálogo y lo descargas después."))
            return@buildList
        }
        if (filter != "catalog" && matches.isNotEmpty()) {
            val visible = if (filter == "all") matches.take(PREVIEW) else matches
            heading("library", "En tu biblioteca", if (matches.size > visible.size) "library" else "")
            visible.forEach(::local)
        }
        if (filter != "library") {
            val before = size
            when {
                error.isNotEmpty() && results.isEmpty() -> add(AddRow("error", AddRow.MESSAGE, "No se pudo consultar el catálogo", error, action = "retry"))
                results.isEmpty() && searching -> { heading("catalog", "En el catálogo"); skeletons(if (filter == "all" && matches.isNotEmpty()) 3 else 6) }
                else -> {
                    // Results the library section already lists leave the heading with nothing under it.
                    val start = size
                    heading("catalog", "En el catálogo")
                    results.forEach(::remote)
                    if (size == start + 1) removeAt(start)
                }
            }
            if (size == before && isEmpty()) add(AddRow("none", AddRow.MESSAGE, "Sin resultados",
                "No encontramos nada para “$query”. Revisa la ortografía o prueba con el artista."))
        } else if (isEmpty()) add(AddRow("none", AddRow.MESSAGE, "No está en tu biblioteca",
            "Búscala en el catálogo para agregarla y descargarla después.", action = "catalog"))
    }
}
