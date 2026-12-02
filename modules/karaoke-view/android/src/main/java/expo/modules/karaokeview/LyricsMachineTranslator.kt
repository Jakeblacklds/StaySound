package expo.modules.karaokeview

import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/** What a translation request produced: one entry per line (null where nothing shows) and the language used. */
internal data class LyricsTranslation(val lines: List<String?>, val language: String?)

/** The song a set of lyric lines belongs to, used to look its translation up on Genius. */
internal data class LyricsSong(val title: String, val artist: String)

/**
 * Translates lyric lines the source did not translate itself. A person's translation on Genius
 * comes first: Google's keyless endpoint splits a newline-joined batch back into one sentence per
 * line, so it never sees that a line finishes the one before it. Google, the same endpoint
 * am-lyrics uses, fills whatever Genius has no line for. Lyrics already in the target language
 * are translated into the fallback instead (English, am-lyrics' default), so the toggle always
 * shows something rather than echoing the song back.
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
    fun translate(
        key: String, texts: List<String>, target: String, fallback: String, song: LyricsSong?, onResult: (LyricsTranslation?) -> Unit,
    ) {
        val request = ++generation
        val cacheKey = "$target|$fallback|$key|${song?.artist}|${song?.title}"
        cache[cacheKey]?.let { onResult(it); return }
        executor.execute {
            val result = translateAll(texts, target, fallback, song)
            main.post {
                if (result != null) cache[cacheKey] = result
                if (request == generation) onResult(result)
            }
        }
    }

    fun cancel() { generation++ }

    private fun translateAll(texts: List<String>, target: String, fallback: String, song: LyricsSong?): LyricsTranslation? {
        val genius = song?.let { runCatching { geniusTranslation(it, texts, target, fallback) }.getOrNull() }
        if (genius == null) return machineTranslateAll(texts, target, fallback)
        val missing = texts.indices.filter { genius.lines[it] == null }
        // The rest goes into whichever language Genius answered in, so a song never mixes two.
        val machine = if (missing.isEmpty()) null else machineTranslateAll(missing.map { texts[it] }, genius.language!!, genius.language)
        val lines = genius.lines.toMutableList()
        machine?.lines?.forEachIndexed { i, line -> if (line != null) lines[missing[i]] = line }
        return LyricsTranslation(lines, genius.language)
    }

    /**
     * Genius's community translation of [song], lined up with [texts]: null when Genius doesn't
     * know the song, has no translation in the language wanted, or none of its lines match ours.
     */
    private fun geniusTranslation(song: LyricsSong, texts: List<String>, target: String, fallback: String): LyricsTranslation? {
        val query = Uri.encode("${GeniusLyrics.cleanTitle(song.title)} ${song.artist}".trim())
        val hits = JSONObject(fetchText("$GENIUS/api/search/song?q=$query") ?: return null)
            .optJSONObject("response")?.optJSONArray("sections")?.optJSONObject(0)?.optJSONArray("hits") ?: return null
        val candidates = (0 until hits.length()).mapNotNull { hits.optJSONObject(it)?.optJSONObject("result") }.map {
            GeniusLyrics.Hit(it.optLong("id"), it.optString("title"), it.optJSONObject("primary_artist")?.optString("name").orEmpty())
        }
        val id = GeniusLyrics.pickSong(candidates, song.title, song.artist) ?: return null
        val info = JSONObject(fetchText("$GENIUS/api/songs/$id") ?: return null).optJSONObject("response")?.optJSONObject("song") ?: return null
        val songLanguage = info.optString("language").takeIf { it.isNotEmpty() && it != "null" }
        val language = if (songLanguage != null && sameLanguage(songLanguage, target)) fallback else target
        if (songLanguage != null && sameLanguage(songLanguage, language)) return null
        val translations = info.optJSONArray("translation_songs") ?: return null
        val translation = (0 until translations.length()).mapNotNull { translations.optJSONObject(it) }
            .firstOrNull { sameLanguage(it.optString("language"), language) } ?: return null
        val original = GeniusLyrics.lyricLines(fetchText(info.optString("url")) ?: return null)
        val translated = GeniusLyrics.lyricLines(fetchText(translation.optString("url")) ?: return null)
        val lines = GeniusLyrics.align(texts, original, translated).mapIndexed { i, line ->
            line?.takeIf { normalize(it) != normalize(texts[i]) }
        }
        return if (lines.any { it != null }) LyricsTranslation(lines, language) else null
    }

    private fun fetchText(url: String): String? {
        if (!url.startsWith("$GENIUS/")) return null
        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Connection", "close")
            }
        } catch (_: Exception) { return null }
        return try {
            if (connection.responseCode in 200..299) connection.inputStream.bufferedReader().use { it.readText() } else null
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun machineTranslateAll(texts: List<String>, target: String, fallback: String): LyricsTranslation? {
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
        const val GENIUS = "https://genius.com"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Mobile Safari/537.36"
        const val BATCH_CHARS = 1500
        const val MAX_ATTEMPTS = 3
        const val RETRY_MS = 1000L
        const val TIMEOUT_MS = 6000
        const val CACHE_SIZE = 12
    }
}
