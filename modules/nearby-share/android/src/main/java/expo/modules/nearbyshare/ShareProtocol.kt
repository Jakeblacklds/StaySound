package expo.modules.nearbyshare

import org.json.JSONObject

/**
 * The wire format between two StaySounds. Pure Kotlin so it is unit-tested off-device.
 *
 * A transfer is: a connection request whose endpoint info names the song (so the receiver can
 * decide before a byte of audio moves), then one small BYTES header listing the FILE payload ids,
 * then the manifest, artwork and audio files. The receiver answers with an ack once the song is in
 * its library.
 */
internal object ShareProtocol {
    const val SERVICE_ID = "app.staysound.nearby.v1"
    const val MAX_AUDIO_BYTES = 600L * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 4L * 1024 * 1024
    const val MAX_ARTWORK_BYTES = 12L * 1024 * 1024
    val AUDIO_EXTENSIONS = setOf("flac", "mp3", "m4a", "aac", "alac", "ogg", "opus", "wav")
    val ARTWORK_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    /** Nearby caps endpoint info at 131 bytes. */
    private const val ENDPOINT_INFO_LIMIT = 131
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'S'.code.toByte(), '1'.code.toByte())
    private const val SEPARATOR = '\u001F'

    data class Request(val sender: String, val title: String, val artist: String, val accent: Int)

    data class Header(val manifest: Long, val audio: Long, val artwork: Long?, val audioExtension: String,
                      val artworkExtension: String?, val totalBytes: Long) {
        val ids get() = listOfNotNull(manifest, audio, artwork)
    }

    fun encodeRequest(request: Request): ByteArray {
        val budget = ENDPOINT_INFO_LIMIT - MAGIC.size - 3 - 2
        val sender = utf8Prefix(clean(request.sender), 28)
        val artist = utf8Prefix(clean(request.artist), 36)
        val title = utf8Prefix(clean(request.title), budget - sender.size - artist.size)
        val accent = byteArrayOf((request.accent shr 16).toByte(), (request.accent shr 8).toByte(), request.accent.toByte())
        val separator = byteArrayOf(SEPARATOR.code.toByte())
        return MAGIC + accent + sender + separator + title + separator + artist
    }

    fun decodeRequest(bytes: ByteArray?): Request? {
        if (bytes == null || bytes.size < MAGIC.size + 3 + 2 || bytes.size > ENDPOINT_INFO_LIMIT) return null
        if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        val rgb = bytes.copyOfRange(MAGIC.size, MAGIC.size + 3)
        val accent = (0xFF shl 24) or ((rgb[0].toInt() and 0xFF) shl 16) or ((rgb[1].toInt() and 0xFF) shl 8) or (rgb[2].toInt() and 0xFF)
        val fields = String(bytes, MAGIC.size + 3, bytes.size - MAGIC.size - 3, Charsets.UTF_8).split(SEPARATOR)
        if (fields.size != 3 || fields[1].isBlank()) return null
        return Request(fields[0].ifBlank { "Alguien" }, fields[1], fields[2], accent)
    }

    fun encodeHeader(header: Header): ByteArray = JSONObject().apply {
        put("v", 1); put("kind", "header")
        put("manifest", header.manifest); put("audio", header.audio)
        header.artwork?.let { put("artwork", it) }
        put("audioExt", header.audioExtension)
        header.artworkExtension?.let { put("artworkExt", it) }
        put("bytes", header.totalBytes)
    }.toString().toByteArray()

    fun encodeAck(ok: Boolean): ByteArray = JSONObject().apply { put("v", 1); put("kind", "ack"); put("ok", ok) }.toString().toByteArray()

    sealed interface Message
    data class HeaderMessage(val header: Header) : Message
    data class AckMessage(val ok: Boolean) : Message

    fun decodeMessage(bytes: ByteArray?): Message? {
        if (bytes == null || bytes.size > 4096) return null
        val json = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() ?: return null
        if (json.optInt("v") != 1) return null
        return when (json.optString("kind")) {
            "ack" -> AckMessage(json.optBoolean("ok"))
            "header" -> {
                if (!json.has("manifest") || !json.has("audio")) return null
                val audioExtension = json.optString("audioExt").lowercase()
                if (audioExtension !in AUDIO_EXTENSIONS) return null
                val artworkExtension = json.optString("artworkExt").lowercase().takeIf { it in ARTWORK_EXTENSIONS }
                val artwork = if (json.has("artwork") && artworkExtension != null) json.getLong("artwork") else null
                val total = json.optLong("bytes", -1)
                if (total > MAX_AUDIO_BYTES + MAX_MANIFEST_BYTES + MAX_ARTWORK_BYTES) return null
                HeaderMessage(Header(json.getLong("manifest"), json.getLong("audio"), artwork, audioExtension, artworkExtension, total))
            }
            else -> null
        }
    }

    /** "Artist - Title.flac", safe for any filesystem; never empty. */
    fun fileName(title: String, artist: String, extension: String): String {
        val base = listOf(artist, title).map { clean(it).replace(Regex("[\\\\/:*?\"<>|]"), " ").replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }.joinToString(" - ").ifEmpty { "Canción compartida" }
        return "${String(utf8Prefix(base, 120), Charsets.UTF_8).trim()}.$extension"
    }

    fun extensionOf(name: String?, fallback: String): String =
        name?.substringAfterLast('.', "")?.substringBefore('?')?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 5 } ?: fallback

    private fun clean(value: String) = value.filter { it != SEPARATOR && !it.isISOControl() }.trim()

    /** The longest UTF-8 prefix of [value] within [limit] bytes that never splits a code point. */
    private fun utf8Prefix(value: String, limit: Int): ByteArray {
        if (limit <= 0) return ByteArray(0)
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= limit) return bytes
        var end = limit
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOfRange(0, end)
    }
}
