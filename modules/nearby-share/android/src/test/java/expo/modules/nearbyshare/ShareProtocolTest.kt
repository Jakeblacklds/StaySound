package expo.modules.nearbyshare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric only for org.json, which the JVM does not ship.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ShareProtocolTest {
    @Test fun requestRoundTripsNameSongAndAccent() {
        val request = ShareProtocol.Request("Jake", "Ojitos Lindos", "Bad Bunny", 0xff3fa7d6.toInt())
        assertEquals(request, ShareProtocol.decodeRequest(ShareProtocol.encodeRequest(request)))
    }

    @Test fun longNamesFitNearbysEndpointInfoWithoutSplittingCharacters() {
        val request = ShareProtocol.Request("Ñandú ".repeat(20), "Canción muy larga 🎶 ".repeat(20), "Artista ñ ".repeat(20), 0xff112233.toInt())
        val bytes = ShareProtocol.encodeRequest(request)
        assertTrue(bytes.size <= 131)
        val decoded = ShareProtocol.decodeRequest(bytes)!!
        assertTrue(request.title.startsWith(decoded.title))
        assertTrue(request.sender.trim().startsWith(decoded.sender))
        assertTrue(request.artist.trim().startsWith(decoded.artist))
        assertTrue(decoded.title.none { it == '�' })
    }

    @Test fun separatorsInsideFieldsCannotForgeFields() {
        val request = ShareProtocol.Request("a\u001Fb", "t\u001Fx", "r", 0xff000000.toInt())
        val decoded = ShareProtocol.decodeRequest(ShareProtocol.encodeRequest(request))!!
        assertEquals("ab", decoded.sender)
        assertEquals("tx", decoded.title)
    }

    @Test fun foreignEndpointInfoIsIgnored() {
        assertNull(ShareProtocol.decodeRequest("hello".toByteArray()))
        assertNull(ShareProtocol.decodeRequest(null))
    }

    @Test fun headerRoundTripsAndRejectsUnknownAudio() {
        val header = ShareProtocol.Header(1, 2, 3, "flac", "jpg", 42_000_000)
        val decoded = ShareProtocol.decodeMessage(ShareProtocol.encodeHeader(header)) as ShareProtocol.HeaderMessage
        assertEquals(header, decoded.header)
        assertNull(ShareProtocol.decodeMessage(ShareProtocol.encodeHeader(header.copy(audioExtension = "apk"))))
        assertNull(ShareProtocol.decodeMessage(ShareProtocol.encodeHeader(header.copy(totalBytes = 5L * 1024 * 1024 * 1024))))
    }

    @Test fun artworkWithUnknownExtensionIsDropped() {
        val header = ShareProtocol.Header(1, 2, 3, "mp3", "svg", 10)
        val decoded = ShareProtocol.decodeMessage(ShareProtocol.encodeHeader(header)) as ShareProtocol.HeaderMessage
        assertNull(decoded.header.artwork)
        assertEquals(listOf(1L, 2L), decoded.header.ids)
    }

    @Test fun aBatchRequestCarriesItsCountAndASingleSongKeepsTheOldBytes() {
        val single = ShareProtocol.Request("Jake", "Ojitos Lindos", "Bad Bunny", 0xff3fa7d6.toInt())
        assertEquals('1'.code.toByte(), ShareProtocol.encodeRequest(single)[2])
        val batch = single.copy(count = 312)
        val bytes = ShareProtocol.encodeRequest(batch)
        assertEquals('2'.code.toByte(), bytes[2])
        assertTrue(bytes.size <= 131)
        assertEquals(batch, ShareProtocol.decodeRequest(bytes))
        assertEquals(ShareProtocol.MAX_BATCH, ShareProtocol.decodeRequest(ShareProtocol.encodeRequest(single.copy(count = 9999)))!!.count)
    }

    @Test fun aBatchHeaderNamesItsSong() {
        val header = ShareProtocol.Header(1, 2, null, "mp3", null, 10, index = 4, title = "Tití Me Preguntó", artist = "Bad Bunny")
        val decoded = ShareProtocol.decodeMessage(ShareProtocol.encodeHeader(header)) as ShareProtocol.HeaderMessage
        assertEquals(header, decoded.header)
        val plain = ShareProtocol.Header(1, 2, null, "mp3", null, 10)
        assertEquals(plain, (ShareProtocol.decodeMessage(ShareProtocol.encodeHeader(plain)) as ShareProtocol.HeaderMessage).header)
    }

    @Test fun ackRoundTrips() {
        assertEquals(ShareProtocol.AckMessage(true), ShareProtocol.decodeMessage(ShareProtocol.encodeAck(true)))
        assertEquals(ShareProtocol.AckMessage(false), ShareProtocol.decodeMessage(ShareProtocol.encodeAck(false)))
    }

    @Test fun fileNamesAreSafe() {
        assertEquals("AC_DC - Back In Black.flac".replace("_", " "), ShareProtocol.fileName("Back In Black", "AC/DC", "flac"))
        assertEquals("Canción compartida.mp3", ShareProtocol.fileName("  ", "", "mp3"))
        assertEquals("flac", ShareProtocol.extensionOf("content://x/Song.FLAC", "mp3"))
        assertEquals("mp3", ShareProtocol.extensionOf(null, "mp3"))
    }
}
