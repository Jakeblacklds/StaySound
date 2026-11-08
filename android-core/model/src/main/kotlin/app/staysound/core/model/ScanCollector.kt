package app.staysound.core.model

/**
 * Port of `src/services/scanCollect.ts`: how one MediaStore row, plus what sits next to the file, becomes a track.
 * Pure, like [ScanReconciler], which takes its output: the caller reads folders and sidecars. Pinned to the
 * TypeScript by scan-collect-golden.json. Change both together.
 */
object ScanCollector {
    data class Entry(val name: String, val uri: String)

    data class Row(
        val id: String,
        val uri: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val dateAddedMs: Long,
        val artwork: String? = null,
        val albumId: String? = null,
        val relativePath: String? = null,
        val displayName: String? = null,
        val size: Long? = null,
        val artworkEntries: List<Entry> = emptyList(),
    )

    /** The "<name>.json" a download leaves beside its audio. */
    data class Sidecar(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val artwork: String? = null,
        val trackNumber: Int? = null,
        val year: Int? = null,
        val quality: String? = null,
        val codec: String? = null,
        val sampleRate: Int? = null,
        val bitDepth: Int? = null,
        val source: String? = null,
        val tidalId: Long? = null,
        val tidalAlbumId: Long? = null,
        val isrc: String? = null,
    )

    private val unknownArtists = setOf("unknown", "unknown artist")
    private val unknownTitles = setOf("unknown", "unknown title")
    private val genericAlbums = setOf("unknown", "unknown album", "staysound", "download", "downloads", "music")
    private val imageExtensions = listOf(".jpg", ".jpeg", ".png")
    private val supportedAudio = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")
    private const val MIN_DOWNLOAD_BYTES = 16 * 1024L
    private const val UNKNOWN_ALBUM = "Unknown Album"
    private val stripped = Regex("\\.[^/.]+\\z")
    private val audioExtension = Regex("\\.([a-z0-9]+)\\z")
    private val formatToken = Regex("\\.([a-z0-9]+)(\\?|\\z)")
    private val audioName = Regex("\\.(flac|mp3|m4a|aac|wav|ogg|opus)\\z", RegexOption.IGNORE_CASE)

    private fun normalized(value: String?) = JsText.lower(JsText.trim(value.orEmpty()))
    private fun String?.orIfEmpty(other: () -> String?) = if (isNullOrEmpty()) other() else this

    fun normalizeArtwork(value: String?): String? {
        val trimmed = JsText.trim(value ?: return null)
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("http://")) "https://${trimmed.removePrefix("http://")}" else trimmed
    }
    fun stripExtension(value: String) = JsText.trim(value.replace(stripped, ""))
    fun isLikelyDownload(relativePath: String?) = "staysound" in normalized(relativePath)

    private fun extensionOf(value: String?): String? {
        if (value.isNullOrEmpty()) return null
        return audioExtension.find(JsText.lower(value).substringBefore('?'))?.groupValues?.get(1)
    }
    private fun isSupportedContainer(row: Row): Boolean {
        // Unknown extensions stay: some MediaStore rows expose content:// URIs without a visible one.
        val extension = extensionOf(row.displayName) ?: extensionOf(row.uri) ?: return true
        return extension in supportedAudio
    }
    private fun isJunk(row: Row): Boolean {
        val path = normalized(row.relativePath).replace('\\', '/')
        val combined = "$path/${normalized(row.uri).replace('\\', '/')}/${normalized(row.displayName)}"
        if ("/cache/staysound/downloads/" in combined) return true
        if ("/android/data/" in combined && "/cache/" in combined) return true
        val looksLikeAudio = audioName.containsMatchIn(row.displayName ?: row.uri)
        return "staysound" in path && looksLikeAudio && ((row.size != null && row.size < MIN_DOWNLOAD_BYTES) || row.durationMs <= 0)
    }
    fun isPlayable(row: Row) = isSupportedContainer(row) && !isJunk(row)

    private fun shouldUseParsedTitle(title: String, name: String): Boolean {
        val current = normalized(title)
        if (current.isEmpty() || current in unknownTitles) return true
        val stem = normalized(stripExtension(name))
        return stem.isNotEmpty() && current == stem
    }
    private fun shouldUseParsedAlbum(album: String) = normalized(album).let { it.isEmpty() || it in genericAlbums }

    /** A downloaded album leaves "Artist - Album.jpg" beside its songs: the cover names the album. */
    private fun inferAlbum(entries: List<Entry>, artist: String): String? {
        val safeArtist = JsText.trim(artist)
        if (safeArtist.isEmpty() || entries.isEmpty()) return null
        val sanitizedPrefix = JsText.lower("${Filenames.sanitize(safeArtist)} - ")
        val rawPrefix = JsText.lower("$safeArtist - ")
        val match = entries.firstOrNull { entry ->
            val lower = JsText.lower(entry.name)
            imageExtensions.any(lower::endsWith) && (lower.startsWith(sanitizedPrefix) || lower.startsWith(rawPrefix))
        } ?: return null
        val stem = stripExtension(match.name)
        if (stem.length <= safeArtist.length + 3) return null
        return JsText.trim(stem.substring(stem.indexOf(" - ") + 3)).ifEmpty { null }
    }

    private fun findArtwork(entries: List<Entry>, artist: String, album: String): String? {
        val safeArtist = JsText.trim(artist); val safeAlbum = JsText.trim(album)
        if (safeArtist.isEmpty() || safeAlbum.isEmpty() || entries.isEmpty()) return null
        val stems = listOf(Filenames.sanitize("$safeArtist - $safeAlbum"), "$safeArtist - $safeAlbum")
        val candidates = stems.flatMapTo(HashSet()) { stem -> imageExtensions.map { JsText.lower(stem + it) } }
        return entries.firstOrNull { JsText.lower(it.name) in candidates }?.uri
    }

    private fun formatOf(value: String) = formatToken.find(JsText.lower(value))?.groupValues?.get(1)?.uppercase(java.util.Locale.ROOT)

    /**
     * [entries] is the folder listing beside the file and [sidecar] its "<name>.json", when there is one.
     * [now] dates a row MediaStore left undated.
     */
    fun collect(row: Row, sidecar: Sidecar?, entries: List<Entry>, now: Long): ScannedTrack {
        val name = row.displayName.orIfEmpty { row.uri }!!
        val parsed = ScanReconciler.parseFilename(name)
        val artist = sidecar?.artist.orIfEmpty {
            if (row.artist.isEmpty() || normalized(row.artist) in unknownArtists) parsed.artist else row.artist
        }!!
        val album = sidecar?.album.orIfEmpty {
            when {
                !shouldUseParsedAlbum(row.album) -> row.album
                parsed.album != UNKNOWN_ALBUM -> parsed.album
                else -> inferAlbum(entries, artist) ?: inferAlbum(row.artworkEntries, artist) ?: UNKNOWN_ALBUM
            }
        }!!
        val title = sidecar?.title.orIfEmpty { if (shouldUseParsedTitle(row.title, name)) parsed.title else row.title }!!
        val artwork = findArtwork(entries, artist, album)
            ?: findArtwork(row.artworkEntries, artist, album)
            ?: sidecar?.artwork.orIfEmpty { row.artwork }
        val track = Track(
            id = row.id, uri = row.uri, title = title, artist = artist, album = album,
            duration = row.durationMs,
            dateAdded = row.dateAddedMs.takeIf { it != 0L } ?: now,
            artwork = normalizeArtwork(artwork),
            albumId = row.albumId,
            trackNumber = sidecar?.trackNumber, year = sidecar?.year,
            quality = sidecar?.quality, codec = sidecar?.codec, sampleRate = sidecar?.sampleRate, bitDepth = sidecar?.bitDepth,
            source = sidecar?.source.orIfEmpty { "tidal".takeIf { isLikelyDownload(row.relativePath) } },
            tidalId = sidecar?.tidalId, tidalAlbumId = sidecar?.tidalAlbumId, isrc = sidecar?.isrc,
            format = formatOf(name),
            relativePath = row.relativePath,
        )
        return ScannedTrack(track, row.displayName?.takeIf { it.isNotEmpty() })
    }
}
