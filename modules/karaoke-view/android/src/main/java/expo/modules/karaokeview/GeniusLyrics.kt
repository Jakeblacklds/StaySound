package expo.modules.karaokeview

import java.util.Locale

/**
 * The pure half of Genius translations: reading lyric lines out of a Genius page, finding the
 * song among search hits, and lining a translation up with the lines we actually show.
 *
 * Genius publishes community translations as songs of their own whose lines mirror the original
 * page section by section. So the original page is the bridge: each of our lines is matched to an
 * original Genius line by spelling, and takes the translated line in the same place. Lines with no
 * convincing match stay null and fall through to machine translation.
 *
 * src-tauri/src/genius.rs is the same code for the desktop app; both are tested against
 * modules/karaoke-view/genius-translation-golden.json.
 */
internal object GeniusLyrics {
    const val MIN_SIMILARITY = 0.6

    data class Hit(val id: Long, val title: String, val artist: String)

    /** Every line inside the page's lyric containers, section headers like "[Chorus]" included. */
    fun lyricLines(html: String): List<String> {
        val out = StringBuilder()
        var depth = 0
        var skip = 0
        var i = 0
        while (i < html.length) {
            if (html[i] == '<') {
                val end = html.indexOf('>', i)
                if (end < 0) break
                val raw = html.substring(i + 1, end)
                i = end + 1
                val close = raw.startsWith("/")
                val body = if (close) raw.substring(1) else raw
                val name = body.takeWhile { it.isLetterOrDigit() && it.code < 128 }.lowercase(Locale.ROOT)
                val selfClosing = body.trimEnd().endsWith("/")
                if (depth == 0) {
                    if (!close && name == "div" && body.contains("data-lyrics-container=\"true\"")) { depth = 1; out.append('\n') }
                    continue
                }
                if (name == "br") { out.append('\n'); continue }
                if (name == "div" && !selfClosing) {
                    if (close) {
                        if (skip == depth) skip = 0
                        depth--
                    } else {
                        depth++
                        // Contributor credits, translation menus and ads sit inside the containers.
                        if (skip == 0 && body.contains("data-exclude-from-selection=\"true\"")) skip = depth
                    }
                }
            } else {
                val end = html.indexOf('<', i).let { if (it < 0) html.length else it }
                if (depth > 0 && skip == 0) out.append(html, i, end)
                i = end
            }
        }
        return unescape(out.toString()).split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The first hit by the same artist with the same title, ignoring "(Remix)"-style suffixes. */
    fun pickSong(hits: List<Hit>, title: String, artist: String): Long? {
        val wanted = normalize(artist)
        if (wanted.isEmpty()) return null
        for (hit in hits) {
            // "Genius English Translations" and friends publish the translations themselves.
            if (hit.artist.startsWith("Genius ")) continue
            val found = normalize(hit.artist)
            if (found.isEmpty() || (!wanted.contains(found) && !found.contains(wanted))) continue
            if (similarity(cleanTitle(hit.title), cleanTitle(title)) >= 0.8) return hit.id
        }
        return null
    }

    /** Translation for each of [synced], taken from the Genius [original] / [translated] page pair. */
    fun align(synced: List<String>, original: List<String>, translated: List<String>): List<String?> {
        val pairs = pairs(original, translated)
        val n = synced.size
        val m = pairs.size
        // A global, order-keeping alignment: repeated choruses map to their own repeat, and a line
        // that lines up badly can't drag every later line one place off.
        val best = Array(n + 1) { DoubleArray(m + 1) }
        val step = Array(n + 1) { CharArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            var score = best[i + 1][j]; var move = 's'
            if (best[i][j + 1] > score) { score = best[i][j + 1]; move = 'o' }
            val single = similarity(synced[i], pairs[j].first)
            if (single >= MIN_SIMILARITY && best[i + 1][j + 1] + single > score) { score = best[i + 1][j + 1] + single; move = '1' }
            if (j + 1 < m) {
                // One of our lines may be two lines on Genius.
                val double = similarity(synced[i], pairs[j].first + " " + pairs[j + 1].first)
                if (double >= MIN_SIMILARITY && double > single && best[i + 1][j + 2] + double > score) {
                    score = best[i + 1][j + 2] + double; move = '2'
                }
            }
            best[i][j] = score; step[i][j] = move
        }
        val out = arrayOfNulls<String>(n)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when (step[i][j]) {
                's' -> i++
                'o' -> j++
                '1' -> { out[i] = pairs[j].second; i++; j++ }
                else -> { out[i] = joinTranslation(pairs[j].second, pairs[j + 1].second); i++; j += 2 }
            }
        }
        return out.toList()
    }

    /** Dice coefficient over letter/digit bigrams: 1 for the same words, 0 for nothing shared. */
    fun similarity(a: String, b: String): Double {
        val left = bigrams(a)
        val right = bigrams(b)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        val counts = HashMap<String, Int>()
        for (gram in left) counts[gram] = (counts[gram] ?: 0) + 1
        var shared = 0
        for (gram in right) {
            val count = counts[gram] ?: 0
            if (count > 0) { shared++; counts[gram] = count - 1 }
        }
        return 2.0 * shared / (left.size + right.size)
    }

    /** Original/translated line pairs, section by section; a section whose line counts differ is skipped. */
    private fun pairs(original: List<String>, translated: List<String>): List<Pair<String, String>> {
        val left = sections(original)
        val right = sections(translated)
        if (left.size == right.size) {
            return left.zip(right).filter { (a, b) -> a.size == b.size }.flatMap { (a, b) -> a.zip(b) }
        }
        val flatLeft = left.flatten()
        val flatRight = right.flatten()
        return if (flatLeft.size == flatRight.size) flatLeft.zip(flatRight) else emptyList()
    }

    private fun sections(lines: List<String>): List<List<String>> {
        val out = mutableListOf(mutableListOf<String>())
        for (line in lines) {
            if (line.startsWith("[") && line.endsWith("]")) out += mutableListOf<String>() else out.last() += line
        }
        return out.filter { it.isNotEmpty() }
    }

    private fun joinTranslation(a: String, b: String): String {
        if (b.isEmpty()) return a
        if (a.isNotEmpty() && a.last() in ".!?,;:…") return "$a $b"
        val first = b.substringBefore(' ')
        val keep = first == "I" || first.startsWith("I'") || (b.length > 1 && b[1].isUpperCase())
        return "$a, " + if (keep) b else b.substring(0, 1).lowercase(Locale.ROOT) + b.substring(1)
    }

    fun cleanTitle(title: String): String =
        title.replace(Regex("""\([^)]*\)|\[[^\]]*]"""), "").substringBefore(" - ")

    private fun normalize(text: String): String {
        val out = StringBuilder()
        text.lowercase(Locale.ROOT).codePoints().forEach { cp ->
            val type = Character.getType(cp)
            if (Character.isLetterOrDigit(cp) || type == Character.LETTER_NUMBER.toInt() || type == Character.OTHER_NUMBER.toInt()) {
                out.appendCodePoint(cp)
            }
        }
        return out.toString()
    }

    private fun bigrams(text: String): List<String> {
        val points = normalize(text).codePoints().toArray()
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) return listOf(String(points, 0, 1))
        return (0 until points.size - 1).map { String(points, it, 2) }
    }

    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")

    private fun unescape(text: String): String {
        if (!text.contains('&')) return text
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val end = if (c == '&') text.indexOf(';', i) else -1
            if (end in (i + 2)..(i + 10)) {
                val entity = text.substring(i + 1, end)
                val decoded = when {
                    entity.startsWith("#x") || entity.startsWith("#X") -> entity.substring(2).toIntOrNull(16)
                    entity.startsWith("#") -> entity.substring(1).toIntOrNull()
                    else -> null
                }?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: NAMED[entity]
                if (decoded != null) { out.append(decoded); i = end + 1; continue }
            }
            out.append(c); i++
        }
        return out.toString()
    }
}
