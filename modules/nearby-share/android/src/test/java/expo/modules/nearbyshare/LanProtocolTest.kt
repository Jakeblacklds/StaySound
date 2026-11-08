package expo.modules.nearbyshare

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** The same golden bytes src-tauri/src/lan_protocol.rs is tested against, so the phone and the Mac agree. */
// Robolectric only for org.json, which the JVM does not ship.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LanProtocolTest {
    private val golden = JSONObject(listOf(File("../lan-protocol-golden.json"), File("lan-protocol-golden.json"),
        File("modules/nearby-share/lan-protocol-golden.json")).first { it.exists() }.readText())

    private fun hex(value: String) = ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val offer = golden.getJSONObject("offer").let {
        LanProtocol.Offer(it.getString("sender"), it.getString("title"), it.getString("artist"), it.getString("accent"),
            it.getString("audioExt"), it.getString("artworkExt"), it.getLong("manifest"), it.getLong("artwork"), it.getLong("audio"))
    }

    @Test fun encodesTheGoldenFrames() {
        assertArrayEquals(hex(golden.getString("magicHex")), LanProtocol.MAGIC)
        assertArrayEquals(hex(golden.getString("offerFrameHex")), LanProtocol.encode(LanProtocol.OfferMessage(offer)))
        assertArrayEquals(hex(golden.getString("answerDeclinedFrameHex")),
            LanProtocol.encode(LanProtocol.Answer(false, golden.getString("answerDeclinedReason"))))
        assertArrayEquals(hex(golden.getString("ackFrameHex")), LanProtocol.encode(LanProtocol.Ack(true, golden.getString("ackMessage"))))
    }

    private val batch = golden.getJSONObject("batch").let { LanProtocol.Batch(it.getString("id"), it.getInt("index"), it.getInt("count")) }

    @Test fun encodesAndDecodesTheGoldenBatchOffer() {
        val frame = hex(golden.getString("batchOfferFrameHex"))
        assertArrayEquals(frame, LanProtocol.encode(LanProtocol.OfferMessage(offer.copy(batch = batch))))
        assertEquals(LanProtocol.OfferMessage(offer.copy(batch = batch)), LanProtocol.read(ByteArrayInputStream(frame)))
    }

    @Test fun rejectsABatchThatDoesNotAddUp() {
        assertNull(LanProtocol.validate(offer.copy(batch = batch.copy(index = 12))))
        assertNull(LanProtocol.validate(offer.copy(batch = batch.copy(id = "../x"))))
        assertNull(LanProtocol.validate(offer.copy(batch = batch.copy(count = ShareProtocol.MAX_BATCH + 1))))
    }

    @Test fun decodesTheGoldenFrames() {
        assertEquals(LanProtocol.OfferMessage(offer), LanProtocol.read(ByteArrayInputStream(hex(golden.getString("offerFrameHex")))))
        assertEquals(LanProtocol.Answer(false, "noFolder"), LanProtocol.read(ByteArrayInputStream(hex(golden.getString("answerDeclinedFrameHex")))))
        assertEquals(LanProtocol.Ack(true, "Lista número 1"), LanProtocol.read(ByteArrayInputStream(hex(golden.getString("ackFrameHex")))))
    }

    @Test fun rejectsWhatIsNotASong() {
        assertNull(LanProtocol.validate(offer.copy(audioExt = "exe")))
        assertNull(LanProtocol.validate(offer.copy(audio = ShareProtocol.MAX_AUDIO_BYTES + 1)))
        assertNull(LanProtocol.validate(offer.copy(title = " \u0007 ")))
        assertNull(LanProtocol.validate(offer.copy(artworkExt = "gif")))
        val tidy = LanProtocol.validate(offer.copy(accent = "red", sender = "", artworkExt = null, artwork = 0))!!
        assertEquals("#8b7cf6", tidy.accent)
        assertEquals("Alguien", tidy.sender)
    }

    @Test fun rejectsOversizedOrForeignFrames() {
        assertThrows(IOException::class.java) { LanProtocol.read(ByteArrayInputStream(byteArrayOf(0, 1, 0, 1))) }
        val body = "{\"v\":2,\"kind\":\"ack\",\"ok\":true}".toByteArray()
        assertThrows(IOException::class.java) { LanProtocol.read(ByteArrayInputStream(byteArrayOf(0, 0, 0, body.size.toByte()) + body)) }
        assertThrows(IOException::class.java) { LanProtocol.readMagic(ByteArrayInputStream("HTTP".toByteArray())) }
    }

    @Test fun escapesLikeTheOtherSide() {
        val tricky = LanProtocol.Ack(true, "Dijo \"sí\" \\ ok\n")
        assertEquals(tricky, LanProtocol.read(ByteArrayInputStream(LanProtocol.encode(tricky))))
    }

    @Test fun copiesExactlyAndNoticesACut() {
        val out = ByteArrayOutputStream()
        var seen = 0
        LanProtocol.copyExact(ByteArrayInputStream(ByteArray(200_000) { 7 }), out, 150_000) { seen += it }
        assertEquals(150_000, out.size()); assertEquals(150_000, seen)
        assertThrows(IOException::class.java) { LanProtocol.copyExact(ByteArrayInputStream(ByteArray(10)), ByteArrayOutputStream(), 11) }
        assertThrows(IOException::class.java) { LanProtocol.copyExact(ByteArrayInputStream(ByteArray(10)), ByteArrayOutputStream(), 5, { true }) }
    }
}
