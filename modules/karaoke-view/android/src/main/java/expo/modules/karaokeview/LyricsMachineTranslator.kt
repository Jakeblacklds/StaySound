package expo.modules.karaokeview

import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/** What a translation request produced: one entry per line (null where nothing shows) and the language used. */
internal data class LyricsTranslation(val lines: List<String?>, val language: String?)

/**
 * Translates lyric lines the source did not translate itself, through the same keyless Google
 * endpoint am-lyrics uses. Lines go in batches joined by newlines. A batch already in the target
 * language is translated into the fallback instead (English, am-lyrics' default), so the toggle
 * always shows something rather than echoing the song back.
 */
internal class LyricsMachineTranslator {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "lyrics-translate").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LinkedHashMap<String, LyricsTranslation>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsTranslation>) = size > CACHE_SIZE
    }
    private var generation = 0

    /**
     * Translates [texts] into [target] (or [fallback] for lyrics already in [target]). [onResult]
     * runs on the main thread, only for the newest request, with null when the network failed.
     */
    fun translate(key: String, texts: List<String>, target: String, fallback: String, onResult: (LyricsTranslation?) -> Unit) {
        val request = ++generation
        val cacheKey = "$target|$fallback|$key"
        cache[cacheKey]?.let { onResult(it); return }
        executor.execute {
            val result = translateAll(texts, target, fallback)
            main.post {
                if (result != null) cache[cacheKey] = result
                if (request == generation) onResult(result)
            }
        }
    }

    fun cancel() { generation++ }

    private fun translateAll(texts: List<String>, target: String, fallback: String): LyricsTranslation? {
        val out = arrayOfNulls<String>(texts.size)
        val batch = mutableListOf<Int>()
        var batchChars = 0
        var language: String? = null
        fun flush(): Boolean {
            if (batch.isEmpty()) return true
            val lines = batch.map { texts[it] }
            var used = target
            var translated = translateBatch(lines, target) ?: return false
            if (translated.all { it == null } && !sameLanguage(fallback, target)) {
                used = fallback
                translated = translateBatch(lines, fallback) ?: return false
            }
            if (translated.any { it != null }) language = language ?: used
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
        val lines = texts.indices.map { index ->
            out[index]?.trim()?.takeIf { it.isNotEmpty() && normalize(it) != normalize(texts[index]) }
        }
        return LyricsTranslation(lines, language.takeIf { lines.any { it != null } })
    }

    private fun sameLanguage(a: String, b: String) = a.substringBefore('-').equals(b.substringBefore('-'), ignoreCase = true)

    private fun translateBatch(lines: List<String>, target: String): List<String?>? {
        val url = "$ENDPOINT?client=gtx&sl=auto&tl=${Uri.encode(target)}&dt=t&q=${Uri.encode(lines.joinToString("\n"))}"
        repeat(MAX_ATTEMPTS) { attempt ->
            val connection = try {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
                    // Google answers Android's default "Dalvik/…" agent with a redirect to its bot
                    // check (google.com/sorry); a browser agent gets the JSON.
                    setRequestProperty("User-Agent", USER_AGENT)
                    instanceFollowRedirects = false
                    setRequestProperty("Connection", "close")
                }
            } catch (_: Exception) { return null }
            try {
                if (connection.responseCode in 200..299) {
                    val data = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                    // Nothing to translate when the lyric is already in the listener's language.
                    if (sameLanguage(data.optString(2), target)) {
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
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Mobile Safari/537.36"
        const val BATCH_CHARS = 1500
        const val MAX_ATTEMPTS = 3
        const val RETRY_MS = 1000L
        const val TIMEOUT_MS = 6000
        const val CACHE_SIZE = 12
    }
}
