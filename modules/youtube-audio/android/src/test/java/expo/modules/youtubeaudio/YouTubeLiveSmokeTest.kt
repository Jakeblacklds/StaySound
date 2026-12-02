package expo.modules.youtubeaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Hits real YouTube, so it only runs with YOUTUBE_LIVE=1:
 *   YOUTUBE_LIVE=1 ./gradlew :youtube-audio:testDebugUnitTest --tests '*YouTubeLiveSmokeTest*'
 * Use it after bumping NewPipeExtractor, when YouTube changes break extraction.
 */
class YouTubeLiveSmokeTest {
  @Test
  fun searchResolveAndFetchTheFirstRange() {
    assumeTrue(System.getenv("YOUTUBE_LIVE") == "1")
    val downloader = OkHttpExtractorDownloader.create()
    NewPipe.init(downloader)

    val search = ServiceList.YouTube.getSearchExtractor(
      "Bad Bunny Tití Me Preguntó",
      listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
      "",
    )
    search.fetchPage()
    val songs = search.initialPage.items.filterIsInstance<StreamInfoItem>()
    println("songs: " + songs.take(5).map { "${it.name} | ${it.uploaderName} | ${it.duration}s" })
    val first = songs.firstOrNull()
    assertNotNull("YouTube Music returned no songs", first)

    val info = StreamInfo.getInfo(ServiceList.YouTube, first!!.url)
    val candidates = info.audioStreams.map { stream ->
      AudioCandidate(
        url = if (stream.isUrl) stream.content else "",
        extension = stream.format?.suffix ?: "",
        bitrate = stream.averageBitrate.takeIf { it > 0 } ?: stream.bitrate,
        progressive = stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP,
        original = stream.audioTrackType == null || stream.audioTrackType == AudioTrackType.ORIGINAL,
        codec = stream.itagItem?.codec,
        contentLength = stream.itagItem?.contentLength ?: -1L,
      )
    }
    println("streams: " + candidates.map { "${it.extension} ${it.bitrate} progressive=${it.progressive} len=${it.contentLength}" })
    val normal = AudioStreamPicker.pick(candidates, AudioQuality.NORMAL)
    val low = AudioStreamPicker.pick(candidates, AudioQuality.LOW)
    assertNotNull("no progressive m4a stream", normal)
    println("normal=${normal!!.bitrate} low=${low?.bitrate}")

    val userAgent = if (YoutubeParsingHelper.isVisionOsStreamingUrl(normal.url)) {
      YoutubeParsingHelper.getVisionOsUserAgent(null)
    } else {
      OkHttpExtractorDownloader.BROWSER_USER_AGENT
    }
    val request = okhttp3.Request.Builder()
      .url(normal.url)
      .header("User-Agent", userAgent)
      .header("Range", "bytes=0-262143")
      .build()
    downloader.client.newCall(request).execute().use { response ->
      println("range status=${response.code} content-range=${response.header("Content-Range")}")
      assertEquals(206, response.code)
      val bytes = response.body!!.bytes()
      assertEquals(262_144, bytes.size)
      // MP4 container: "ftyp" box at offset 4.
      assertTrue(String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp")
    }
  }
}
