package expo.modules.youtubeaudio

import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * YouTube audio for StaySound's last-resort source (and LOW-quality downloads), through
 * NewPipeExtractor: search YouTube Music songs, resolve a progressive AAC file, fetch it in ranges.
 */
class YouTubeAudioModule : Module() {
  private val downloader by lazy {
    OkHttpExtractorDownloader.create().also {
      NewPipe.init(it, Localization("es", "MX"), ContentCountry("MX"))
    }
  }
  private val worker = Executors.newFixedThreadPool(3) { runnable ->
    Thread(runnable, "StaySoundYouTubeAudio").apply { isDaemon = true }
  }
  private val cancellations = ConcurrentHashMap<String, AtomicBoolean>()

  override fun definition() = ModuleDefinition {
    Name("YouTubeAudio")
    Events("onDownloadProgress")

    Function("isAvailable") { true }

    /** filter: "songs" (YouTube Music album tracks) or "videos" (regular YouTube). */
    AsyncFunction("search") { query: String, filter: String, maxResults: Int, promise: Promise ->
      worker.execute {
        try {
          downloader
          val contentFilter = if (filter == "videos") {
            YoutubeSearchQueryHandlerFactory.VIDEOS
          } else {
            YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
          }
          val extractor = ServiceList.YouTube.getSearchExtractor(query.trim(), listOf(contentFilter), "")
          extractor.fetchPage()
          val items = extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .take(maxResults.coerceIn(1, 30))
            .map { item ->
              mapOf(
                "url" to item.url,
                "title" to item.name,
                "uploader" to item.uploaderName,
                "uploaderUrl" to item.uploaderUrl,
                "durationMs" to item.duration * 1000,
              )
            }
          promise.resolve(items)
        } catch (error: Throwable) {
          promise.reject("ERR_YOUTUBE_SEARCH", error.message ?: error::class.java.simpleName, error)
        }
      }
    }

    /** quality: "low" or "normal". */
    AsyncFunction("resolveAudio") { videoUrl: String, quality: String, promise: Promise ->
      worker.execute {
        try {
          downloader
          val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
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
          val target = if (quality == "low") AudioQuality.LOW else AudioQuality.NORMAL
          val chosen = AudioStreamPicker.pick(candidates, target)
          if (chosen == null) {
            promise.reject("ERR_YOUTUBE_NO_AUDIO", "YouTube no ofrece un archivo AAC para esta canción.", null)
            return@execute
          }
          promise.resolve(
            mapOf(
              "url" to chosen.url,
              "extension" to chosen.extension,
              "bitrate" to chosen.bitrate,
              "codec" to (chosen.codec ?: "mp4a.40.2"),
              "contentLength" to chosen.contentLength.toDouble(),
              "durationMs" to info.duration * 1000,
              "userAgent" to userAgentFor(chosen.url),
            ),
          )
        } catch (error: Throwable) {
          promise.reject("ERR_YOUTUBE_RESOLVE", error.message ?: error::class.java.simpleName, error)
        }
      }
    }

    AsyncFunction("download") { operationId: String, url: String, userAgent: String, outputUri: String, contentLength: Double, promise: Promise ->
      val cancelled = AtomicBoolean(false)
      cancellations[operationId] = cancelled
      worker.execute {
        val output = File(outputUri.removePrefix("file://"))
        try {
          val written = downloadInRanges(url, userAgent, output, contentLength.toLong(), cancelled) { received, total ->
            sendEvent(
              "onDownloadProgress",
              mapOf("operationId" to operationId, "received" to received.toDouble(), "total" to total.toDouble()),
            )
          }
          promise.resolve(mapOf("bytesWritten" to written.toDouble()))
        } catch (error: Throwable) {
          output.delete()
          if (cancelled.get()) {
            promise.reject("ERR_YOUTUBE_CANCELLED", "Descarga de YouTube cancelada", error)
          } else {
            promise.reject("ERR_YOUTUBE_DOWNLOAD", error.message ?: error::class.java.simpleName, error)
          }
        } finally {
          cancellations.remove(operationId)
        }
      }
    }

    Function("cancel") { operationId: String ->
      cancellations[operationId]?.set(true)
    }
  }

  private fun userAgentFor(url: String): String =
    if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
      YoutubeParsingHelper.getVisionOsUserAgent(null)
    } else {
      OkHttpExtractorDownloader.BROWSER_USER_AGENT
    }

  /**
   * googlevideo throttles or refuses long unranged reads, so the file comes down in fixed ranges
   * (as NewPipe's own downloader does). The total comes from Content-Range when it was unknown.
   */
  private fun downloadInRanges(
    url: String,
    userAgent: String,
    output: File,
    knownLength: Long,
    cancelled: AtomicBoolean,
    onProgress: (Long, Long) -> Unit,
  ): Long {
    output.parentFile?.mkdirs()
    output.delete()
    var total = knownLength
    var offset = 0L
    val buffer = ByteArray(64 * 1024)
    RandomAccessFile(output, "rw").use { file ->
      while (total <= 0 || offset < total) {
        if (cancelled.get()) throw IllegalStateException("cancelled")
        val end = offset + RANGE_BYTES - 1
        val request = okhttp3.Request.Builder()
          .url(url)
          .header("User-Agent", userAgent)
          .header("Range", "bytes=$offset-$end")
          .build()
        downloader.client.newCall(request).execute().use { response ->
          if (response.code == 416 && total <= 0) {
            total = offset
            return@use
          }
          if (!response.isSuccessful) throw IllegalStateException("YouTube respondió ${response.code}")
          if (total <= 0) {
            total = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
              ?: response.body?.contentLength()?.takeIf { it > 0 }
              ?: throw IllegalStateException("YouTube no dijo el tamaño del archivo")
          }
          val body = response.body ?: throw IllegalStateException("Respuesta vacía de YouTube")
          val chunkStart = offset
          body.byteStream().use { input ->
            while (true) {
              if (cancelled.get()) throw IllegalStateException("cancelled")
              val read = input.read(buffer)
              if (read < 0) break
              file.write(buffer, 0, read)
              offset += read
            }
          }
          if (offset == chunkStart) throw IllegalStateException("YouTube cortó la descarga")
          onProgress(offset, total)
        }
      }
    }
    return offset
  }

  companion object {
    private const val RANGE_BYTES = 2L * 1024 * 1024
  }
}
