package expo.modules.libraryview

import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

internal data class LibraryEntry(
    val id: String,
    val kind: String,
    val title: String,
    val subtitle: String,
    val artwork: String,
    val fallbackArtwork: String,
    val duration: Long,
    val favorite: Boolean,
    val count: Int,
    val searchKey: String,
    val playback: PlaybackTrack? = null,
) {
    /**
     * The bridge keeps the small thumbnail in artwork and the original in
     * fallbackArtwork. Library renders the original first and Glide downsamples it
     * to the view bounds, retaining the thumbnail only as a resilient fallback.
     */
    val displayArtwork: String get() = fallbackArtwork.ifEmpty { artwork }
    val fallbackThumbnail: String get() = artwork.takeUnless { it == displayArtwork }.orEmpty()
    /** Title + artist, so a song gets the same StaySound cover here as on Home and in Buscar. */
    val coverSeed: String get() = title + subtitle.substringBefore(" · ")
}

internal data class LibraryPlaylist(val id: String, val name: String)

/** One line of the page: the controls, a letter, the crate, or an entry ([span] of 6 columns for artists). */
internal data class LibraryRow(val type: Int, val entry: LibraryEntry? = null, val letter: String = "", val span: Int = 0) {
    val id get() = entry?.id ?: letter
    companion object { const val SONG = 0; const val ALBUM = 1; const val ARTIST = 2; const val LETTER = 3; const val HEAD = 4; const val CRATE = 5 }
}

internal data class LibraryCatalog(
    val songs: List<LibraryEntry> = emptyList(),
    val albums: List<LibraryEntry> = emptyList(),
    val artists: List<LibraryEntry> = emptyList(),
    val playlists: List<LibraryPlaylist> = emptyList(),
) {
    fun entries(tab: String): List<LibraryEntry> = when (tab) {
        "albums" -> albums
        "artists" -> artists
        else -> songs
    }

    fun search(tab: String, query: String): List<LibraryEntry> {
        val entries = entries(tab)
        val key = normalize(query)
        return if (key.isEmpty()) entries else entries.filter {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            it.searchKey.contains(key)
        }
    }

    companion object {
        /**
         * What the page shows for [entries]. Browsing gets the structure (letters, crate, discs sized
         * by how much there is of each artist); a search is just its matches.
         */
        fun rows(tab: String, entries: List<LibraryEntry>, browsing: Boolean): List<LibraryRow> = when (tab) {
            "albums" -> (if (browsing && entries.size >= CRATE_FROM) listOf(LibraryRow(LibraryRow.CRATE)) else emptyList()) + entries.map { LibraryRow(LibraryRow.ALBUM, it) }
            "artists" -> entries.mapIndexed { i, entry -> LibraryRow(LibraryRow.ARTIST, entry, span = artistSpan(entries, i)) }
            else -> buildList {
                if (browsing && entries.isNotEmpty()) add(LibraryRow(LibraryRow.HEAD))
                val seen = HashSet<String>()
                val lettered = browsing && entries.size >= LETTERS_FROM
                entries.forEach { entry ->
                    // Collation and the alphabet can disagree on odd titles; a letter never opens twice.
                    val letter = letter(entry.title)
                    if (lettered && seen.add(letter)) add(LibraryRow(LibraryRow.LETTER, letter = letter))
                    add(LibraryRow(LibraryRow.SONG, entry))
                }
            }
        }
        fun letter(title: String): String = normalize(title).firstOrNull()?.takeIf { it.isLetter() }?.uppercase() ?: "#"
        /** Rows alternate a pair (one large, one small) with three equal discs. Of a pair, whoever has more albums is the large one. */
        fun artistSpan(entries: List<LibraryEntry>, index: Int): Int {
            val place = index % 5; val start = index - place
            if (place >= 2) return 2
            val a = entries[start]; val b = entries.getOrNull(start + 1) ?: return 4
            val first = a.count >= b.count
            return if ((place == 0) == first) 4 else 2
        }
        private const val CRATE_FROM = 4
        /** Below this, letters would outnumber the songs they sort. */
        private const val LETTERS_FROM = 40
        private val accents = Regex("\\p{M}+")
        fun normalize(value: String): String = accents.replace(
            Normalizer.normalize(value, Normalizer.Form.NFD), ""
        ).lowercase(Locale.ROOT).trim()

        // Called on a worker. No JSON parsing, sorting or filtering in onBindViewHolder.
        fun parse(json: String, locale: Locale): LibraryCatalog {
            val root = JSONObject(json)
            val collator = Collator.getInstance(locale)
            fun entries(kind: String): List<LibraryEntry> {
                val array = root.optJSONArray(kind) ?: return emptyList()
                val seen = HashSet<String>()
                val result = ArrayList<LibraryEntry>(array.length())
                for (index in 0 until array.length()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val item = array.getJSONObject(index)
                    val id = item.getString("id")
                    if (!seen.add(id)) continue
                    val title = item.optString("title")
                    val subtitle = item.optString("subtitle")
                    result.add(LibraryEntry(
                        id, kind, title, subtitle, item.optString("artwork"),
                        item.optString("fallbackArtwork"), item.optLong("duration"),
                        item.optBoolean("favorite"), item.optInt("count"),
                        normalize("$title $subtitle"),
                        if (kind == "songs") PlaybackTrack.parse(item) else null,
                    ))
                }
                // Album order remains the store's order, as in the existing library.
                return if (kind == "albums") result else result.sortedWith { a, b ->
                    collator.compare(a.title, b.title).takeIf { it != 0 } ?: a.id.compareTo(b.id)
                }
            }
            val playlists = root.optJSONArray("playlists")
            return LibraryCatalog(entries("songs"), entries("albums"), entries("artists"),
                (0 until (playlists?.length() ?: 0)).map { index ->
                    val item = playlists!!.getJSONObject(index)
                    LibraryPlaylist(item.getString("id"), item.getString("name"))
                })
        }
    }
}
