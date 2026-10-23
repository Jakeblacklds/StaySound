package expo.modules.karaokeview

import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Translates lyric lines the source did not translate itself, through the same keyless Google
 * endpoint am-lyrics uses. Lines go in batches joined by newlines; a batch whose detected language
 * already is the target comes back empty, so a song in the listener's language gains no echo.
 */
internal class LyricsMachineTranslator {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "lyrics-translate").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LinkedHashMap<String, List<String?>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String?>>) = size > CACHE_SIZE
    }
    private var generation = 0

    /**
     * Translates [texts] into [target] and hands back one entry per input, null where nothing
     * should be shown. [onResult] runs on the main thread, and only for the newest request.
     */
    fun translate(key: String, texts: List<String>, target: String, onResult: (List<String?>) -> Unit) {
        val request = ++generation
        val cacheKey = "$target|$key"
        cache[cacheKey]?.let { onResult(it); return }
        executor.execute {
            val result = translateAll(texts, target)
            main.post {
                if (result != null) cache[cacheKey] = result
                if (request == generation && result != null) onResult(result)
            }
        }
    }

    fun cancel() { generation++ }

    private fun translateAll(texts: List<String>, target: String): List<String?>? {
        val out = arrayOfNulls<String>(texts.size)
        val batch = mutableListOf<Int>()
        var batchChars = 0
        fun flush(): Boolean {
            if (batch.isEmpty()) return true
            val translated = translateBatch(batch.map { texts[it] }, target) ?: return false
            batch.forEachIndexed { i, index -> out[index] = translated.getOrNull(i) }
            batch.clear(); batchChars = 0
            return true
        }
        for ((index, text) in texts.withIndex()) {
            if (text.isBlank()) continue
            if (batchChars + text.length > BATCH_CHARS && !flush()) return null
            batch += index; batchChars += text.length
        }
        if (!flush()) return null
        return texts.indices.map { index ->
            out[index]?.trim()?.takeIf { it.isNotEmpty() && normalize(it) != normalize(texts[index]) }
        }
    }

    private fun translateBatch(lines: List<String>, target: String): List<String?>? {
        val url = "$ENDPOINT?client=gtx&sl=auto&tl=${Uri.encode(target)}&dt=t&q=${Uri.encode(lines.joinToString("\n"))}"
        repeat(MAX_ATTEMPTS) { attempt ->
            val connection = try {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
                    setRequestProperty("Connection", "close")
                }
            } catch (_: Exception) { return null }
            try {
                if (connection.responseCode in 200..299) {
                    val data = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                    // Nothing to translate when the lyric is already in the listener's language.
                    if (data.optString(2).substringBefore('-').equals(target.substringBefore('-'), ignoreCase = true)) {
                        return lines.map { null }
                    }
                    val segments = data.optJSONArray(0) ?: return lines.map { null }
                    val joined = buildString {
                        for (i in 0 until segments.length()) append(segments.optJSONArray(i)?.optString(0).orEmpty())
                    }
                    val rows = joined.split('\n')
                    return lines.indices.map { rows.getOrNull(it) }
                }
            } catch (_: Exception) {
            } finally {
                connection.disconnect()
            }
            try { Thread.sleep(RETRY_MS shl attempt) } catch (_: InterruptedException) { return null }
        }
        return null
    }

    private fun normalize(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private companion object {
        const val ENDPOINT = "https://translate.googleapis.com/translate_a/single"
        const val BATCH_CHARS = 1500
        const val MAX_ATTEMPTS = 3
        const val RETRY_MS = 1000L
        const val TIMEOUT_MS = 6000
        const val CACHE_SIZE = 12
    }
}
