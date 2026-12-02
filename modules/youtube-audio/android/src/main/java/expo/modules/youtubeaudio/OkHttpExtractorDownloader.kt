package expo.modules.youtubeaudio

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.TimeUnit

/** The HTTP client NewPipeExtractor uses for every YouTube request. */
class OkHttpExtractorDownloader(val client: OkHttpClient) : Downloader() {
  override fun execute(request: Request): Response {
    val body = request.dataToSend()?.toRequestBody()
    val builder = okhttp3.Request.Builder()
      .method(request.httpMethod(), body)
      .url(request.url())
      .header("User-Agent", BROWSER_USER_AGENT)

    request.headers().forEach { (name, values) ->
      builder.removeHeader(name)
      values.forEach { builder.addHeader(name, it) }
    }

    client.newCall(builder.build()).execute().use { response ->
      if (response.code == 429) {
        throw ReCaptchaException("YouTube pidió verificación (429)", request.url())
      }
      return Response(
        response.code,
        response.message,
        response.headers.toMultimap(),
        response.body?.string(),
        response.request.url.toString(),
      )
    }
  }

  companion object {
    const val BROWSER_USER_AGENT =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    fun create(): OkHttpExtractorDownloader = OkHttpExtractorDownloader(
      OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    )
  }
}
