package expo.modules.nearbyshare

import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The Wi‑Fi path between StaySounds, the one a computer can take part in (Android ↔ Android keeps
 * Nearby Connections). Mirrors src-tauri/src/lan_protocol.rs; both test against
 * modules/nearby-share/lan-protocol-golden.json. Pure Kotlin, unit-tested off-device.
 *
 * Discovery is DNS-SD `_staysound._tcp` (TXT v, id, name, os). A session is one TCP connection from
 * sender to receiver: "SSL1", an offer frame, the receiver's answer, the manifest + artwork + audio
 * bytes back to back, and the receiver's ack. A frame is a 4-byte big-endian length then UTF-8 JSON.
 *
 * Several songs are one session each, tied by the offer's `batch` (id, index, count): the receiver
 * answers the first, then takes the rest of the same batch, in order, without asking again.
 */
internal object LanProtocol {
    const val SERVICE_TYPE = "_staysound._tcp"
    val MAGIC = byteArrayOf('S'.code.toByte(), 'S'.code.toByte(), 'L'.code.toByte(), '1'.code.toByte())
    const val MAX_FRAME_BYTES = 64 * 1024

    /** Places a song inside a batch of [count]; [index] counts from 0. */
    data class Batch(val id: String, val index: Int, val count: Int)

    data class Offer(
        val sender: String, val title: String, val artist: String, val accent: String,
        val audioExt: String, val artworkExt: String?, val manifest: Long, val artwork: Long, val audio: Long,
        val batch: Batch? = null,
    ) {
        val total get() = manifest + artwork + audio
    }

    sealed interface Message
    data class OfferMessage(val offer: Offer) : Message
    data class Answer(val accepted: Boolean, val reason: String? = null) : Message
    data class Ack(val ok: Boolean, val message: String) : Message

    private fun clean(value: String, limit: Int) = value.filter { !it.isISOControl() }.take(limit).trim()

    fun validate(offer: Offer): Offer? {
        val audioExt = offer.audioExt.lowercase()
        if (audioExt !in ShareProtocol.AUDIO_EXTENSIONS) return null
        val artworkExt = offer.artworkExt?.lowercase()?.takeIf { it in ShareProtocol.ARTWORK_EXTENSIONS }
        if (artworkExt == null && offer.artwork > 0) return null
        if (offer.manifest <= 0 || offer.manifest > ShareProtocol.MAX_MANIFEST_BYTES) return null
        if (offer.audio <= 0 || offer.audio > ShareProtocol.MAX_AUDIO_BYTES) return null
        if (offer.artwork < 0 || offer.artwork > ShareProtocol.MAX_ARTWORK_BYTES) return null
        val title = clean(offer.title, 200).ifEmpty { return null }
        val accent = offer.accent.lowercase().takeIf { Regex("#[0-9a-f]{6}").matches(it) } ?: "#8b7cf6"
        val batch = offer.batch?.let { validate(it) ?: return null }
        return Offer(clean(offer.sender, 40).ifEmpty { "Alguien" }, title, clean(offer.artist, 200), accent,
            audioExt, artworkExt, offer.manifest, if (artworkExt != null) offer.artwork else 0, offer.audio, batch)
    }

    fun validate(batch: Batch): Batch? = batch.takeIf {
        Regex("[0-9a-z]{1,32}").matches(it.id) && it.count in 1..ShareProtocol.MAX_BATCH && it.index in 0 until it.count
    }

    /** JSON string literal; non-ASCII stays as UTF-8, like serde_json and JSON.stringify. */
    private fun q(value: String): String = buildString {
        append('"')
        for (c in value) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            '\b' -> append("\\b"); '\u000C' -> append("\\f")
            else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
        }
        append('"')
    }

    /** Key order is fixed so the bytes match the golden fixture and the Rust encoder. */
    fun encode(message: Message): ByteArray {
        val body = when (message) {
            is OfferMessage -> with(message.offer) {
                "{\"v\":1,\"kind\":\"offer\",\"sender\":${q(sender)},\"title\":${q(title)},\"artist\":${q(artist)}," +
                    "\"accent\":${q(accent)},\"audioExt\":${q(audioExt)},\"artworkExt\":${artworkExt?.let(::q) ?: "null"}," +
                    "\"manifest\":$manifest,\"artwork\":$artwork,\"audio\":$audio" +
                    (batch?.let { ",\"batch\":{\"id\":${q(it.id)},\"index\":${it.index},\"count\":${it.count}}" } ?: "") + "}"
            }
            is Answer -> if (message.reason != null) "{\"v\":1,\"kind\":\"answer\",\"accepted\":${message.accepted},\"reason\":${q(message.reason)}}"
                else "{\"v\":1,\"kind\":\"answer\",\"accepted\":${message.accepted}}"
            is Ack -> "{\"v\":1,\"kind\":\"ack\",\"ok\":${message.ok},\"message\":${q(message.message)}}"
        }.toByteArray(Charsets.UTF_8)
        val frame = ByteArray(4 + body.size)
        frame[0] = (body.size ushr 24).toByte(); frame[1] = (body.size ushr 16).toByte()
        frame[2] = (body.size ushr 8).toByte(); frame[3] = body.size.toByte()
        body.copyInto(frame, 4)
        return frame
    }

    fun decode(body: ByteArray): Message? {
        val json = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull() ?: return null
        if (json.optInt("v") != 1) return null
        return when (json.optString("kind")) {
            "offer" -> {
                if (!json.has("manifest") || !json.has("audio")) return null
                validate(Offer(
                    json.optString("sender"), json.optString("title"), json.optString("artist"), json.optString("accent"),
                    json.optString("audioExt"), if (json.isNull("artworkExt")) null else json.optString("artworkExt"),
                    json.optLong("manifest"), json.optLong("artwork", 0), json.optLong("audio"),
                    json.optJSONObject("batch")?.let { Batch(it.optString("id"), it.optInt("index", -1), it.optInt("count", 0)) },
                ))?.let(::OfferMessage)
            }
            "answer" -> if (json.has("accepted")) Answer(json.getBoolean("accepted"), json.optString("reason").ifEmpty { null }) else null
            "ack" -> if (json.has("ok")) Ack(json.getBoolean("ok"), json.optString("message")) else null
            else -> null
        }
    }

    fun write(output: OutputStream, message: Message) { output.write(encode(message)); output.flush() }

    fun read(input: InputStream): Message {
        val data = DataInputStream(input)
        val length = data.readInt()
        if (length <= 0 || length > MAX_FRAME_BYTES) throw IOException("frame size")
        val body = ByteArray(length)
        data.readFully(body)
        return decode(body) ?: throw IOException("not a StaySound message")
    }

    fun readMagic(input: InputStream) {
        val magic = ByteArray(4)
        DataInputStream(input).readFully(magic)
        if (!magic.contentEquals(MAGIC)) throw IOException("magic")
    }

    /** Copies exactly [length] bytes, reporting each chunk; throws if the stream ends early or [cancelled]. */
    fun copyExact(input: InputStream, output: OutputStream, length: Long, cancelled: () -> Boolean = { false }, progress: (Int) -> Unit = {}) {
        val buffer = ByteArray(64 * 1024)
        var left = length
        while (left > 0) {
            if (cancelled()) throw IOException("cancelled")
            val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) throw IOException("cut short")
            output.write(buffer, 0, read)
            left -= read
            progress(read)
        }
    }
}
