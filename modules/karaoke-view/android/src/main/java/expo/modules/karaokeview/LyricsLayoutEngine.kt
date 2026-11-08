package expo.modules.karaokeview

import android.graphics.Paint
import java.text.BreakIterator

internal data class LyricsLayoutConfig(
    val width: Int,
    val marginLeft: Float,
    val marginRight: Float,
    val lineHeight: Float,
    val lineSpacing: Float,
    val spaceWidth: Float,
    val backgroundLineHeight: Float,
    val backgroundSpaceWidth: Float,
    val backgroundGap: Float,
)

internal class LyricsLayoutEngine {
    fun layout(
        lines: List<LyricLine>,
        mainPaint: Paint,
        backgroundPaint: Paint,
        config: LyricsLayoutConfig,
        displayMode: String = "none"
    ) {
        if (config.width <= 0) return

        val maxWidth = config.width - config.marginLeft - config.marginRight
        // In a duet every voiced line wraps a little short of the full measure, so the second
        // voice, pushed to the right edge, never reads as just another left-aligned line.
        val isDuet = lines.any { it.oppositeTurn }
        val voiceWidth = if (isDuet) maxWidth * DUET_MEASURE else maxWidth
        var currentY = 0f

        val showTranslation = displayMode == "translate" || displayMode == "both"
        val showRomanization = displayMode == "romanize" || displayMode == "both"

        for (line in lines) {
            currentY += line.stanzaGapBefore
            line.y = currentY
            val hasMain = line.words.isNotEmpty()
            val hasBackground = line.backgroundWords.isNotEmpty()

            // Check if this line has word-synced romanization (words contain non-null romanizedText)
            val hasWordSyncedRom = showRomanization && line.words.any { it.romanizedText != null }

            val mainMetrics = if (hasMain) {
                layoutWords(
                    words = line.words,
                    paint = mainPaint,
                    subtextPaint = backgroundPaint,
                    maxWidth = voiceWidth,
                    topOffset = 0f,
                    rowHeight = config.lineHeight,
                    subtextRowHeight = config.backgroundLineHeight,
                    spacingWidth = config.spaceWidth,
                    showRomanization = hasWordSyncedRom
                )
            } else {
                LayoutMetrics(0f, 0f)
            }

            line.backgroundPlacement = BackgroundPlacement.AFTER
            line.mainTopOffset = 0f
            line.mainHeight = mainMetrics.height
            line.backgroundTopOffset = if (hasBackground && hasMain) {
                mainMetrics.height + config.backgroundGap
            } else {
                0f
            }

            val backgroundMetrics = if (hasBackground) {
                layoutWords(
                    words = line.backgroundWords,
                    paint = backgroundPaint,
                    subtextPaint = backgroundPaint,
                    maxWidth = voiceWidth,
                    topOffset = line.backgroundTopOffset,
                    rowHeight = config.backgroundLineHeight,
                    subtextRowHeight = config.backgroundLineHeight,
                    spacingWidth = config.backgroundSpaceWidth,
                    showRomanization = false // No word-synced romanization for background vocals
                )
            } else {
                LayoutMetrics(0f, 0f)
            }

            line.backgroundHeight = backgroundMetrics.height
            
            // RTL shifting helper
            val isRtl = line.words.any { LyricsBidiHelper.isRtl(it.text) }
            if (isRtl) {
                val mainRows = line.words.groupBy { it.yOffset }
                for ((_, rowWords) in mainRows) {
                    LyricsBidiHelper.adjustOffsetsForRtl(rowWords, maxWidth)
                }
                val bgRows = line.backgroundWords.groupBy { it.yOffset }
                for ((_, rowWords) in bgRows) {
                    LyricsBidiHelper.adjustOffsetsForRtl(rowWords, maxWidth)
                }
            } else if (line.oppositeTurn) {
                alignRowsToEnd(line.words, maxWidth)
                alignRowsToEnd(line.backgroundWords, maxWidth)
            }
            // Translation & Romanization block layouts
            var blockY = maxOf(
                line.mainTopOffset + line.mainHeight,
                line.backgroundTopOffset + line.backgroundHeight
            )

            // Block Translation:
            if (showTranslation && !line.translatedText.isNullOrBlank()) {
                val gap = if (blockY > 0f) config.backgroundGap else 0f
                val (rows, offset, height) = LyricsTranslationManager.layoutBlockText(
                    text = line.translatedText!!,
                    paint = backgroundPaint,
                    maxWidth = voiceWidth,
                    topOffset = blockY + gap,
                    lineHeight = config.backgroundLineHeight
                )
                line.translationRows = rows
                line.translationY = offset
                line.translationHeight = height
                blockY = offset + height
            } else {
                line.translationRows = emptyList()
                line.translationY = 0f
                line.translationHeight = 0f
            }

            // Block Romanization (only if line has romanizedText and is NOT word-synced):
            if (showRomanization && !line.romanizedText.isNullOrBlank() && !hasWordSyncedRom) {
                val gap = if (blockY > 0f) config.backgroundGap else 0f
                val (rows, offset, height) = LyricsTranslationManager.layoutBlockText(
                    text = line.romanizedText!!,
                    paint = backgroundPaint,
                    maxWidth = voiceWidth,
                    topOffset = blockY + gap,
                    lineHeight = config.backgroundLineHeight
                )
                line.romanizationRows = rows
                line.romanizationY = offset
                line.romanizationHeight = height
                blockY = offset + height
            } else {
                line.romanizationRows = emptyList()
                line.romanizationY = 0f
                line.romanizationHeight = 0f
            }

            line.totalWidth = maxOf(mainMetrics.width, backgroundMetrics.width)
            line.totalHeight = blockY.coerceAtLeast(config.lineHeight)
            line.focusCenterYOffset = if (line.mainHeight > 0f) {
                line.mainTopOffset + line.mainHeight * 0.5f
            } else {
                line.totalHeight * 0.5f
            }

            currentY += line.totalHeight + config.lineSpacing
        }
    }

    /** Slides each wrapped row right until it ends on the right edge, keeping reading order. */
    private fun alignRowsToEnd(words: List<LyricWord>, maxWidth: Float) {
        for ((_, rowWords) in words.groupBy { it.yOffset }) {
            val rowRight = rowWords.maxOf { it.xOffset + it.width }
            val shift = maxWidth - rowRight
            for (word in rowWords) word.xOffset += shift
        }
    }

    private fun layoutWords(
        words: MutableList<LyricWord>,
        paint: Paint,
        subtextPaint: Paint,
        maxWidth: Float,
        topOffset: Float,
        rowHeight: Float,
        subtextRowHeight: Float,
        spacingWidth: Float,
        showRomanization: Boolean
    ): LayoutMetrics {
        if (words.isEmpty()) {
            return LayoutMetrics(0f, 0f)
        }

        splitOverwideWords(words, paint, maxWidth)
        var offsetX = 0f
        var rowOffset = 0f
        var maxRowWidth = 0f
        var previousWord: LyricWord? = null
        var rowMaxHeight = rowHeight

        for (word in words) {
            var wordWidth = paint.measureText(word.text)
            
            // Adjust size for word-synced romanization if active
            if (showRomanization && word.romanizedText != null) {
                val romWidth = subtextPaint.measureText(word.romanizedText!!)
                wordWidth = maxOf(wordWidth, romWidth)
                rowMaxHeight = rowHeight + subtextRowHeight
            }

            word.width = wordWidth
            val (glyphUnits, drawableGlyphCount) = buildGlyphUnits(word.text, paint, word.width)
            word.glyphUnits = glyphUnits
            word.drawableGlyphCount = drawableGlyphCount
            val spacingBefore = if (LyricsVisualWords.shouldInsertSpacing(previousWord, word)) {
                spacingWidth
            } else {
                0f
            }

            if (offsetX + spacingBefore + word.width > maxWidth && offsetX > 0f) {
                maxRowWidth = maxOf(maxRowWidth, offsetX)
                offsetX = 0f
                rowOffset += rowMaxHeight
                rowMaxHeight = rowHeight // Reset row height
                if (showRomanization && word.romanizedText != null) {
                    rowMaxHeight = rowHeight + subtextRowHeight
                }
            }

            if (offsetX > 0f) {
                offsetX += spacingBefore
            }

            word.xOffset = offsetX
            word.yOffset = topOffset + rowOffset
            offsetX += word.width
            previousWord = word
        }

        maxRowWidth = maxOf(maxRowWidth, offsetX)
        return LayoutMetrics(
            height = rowOffset + rowMaxHeight,
            width = maxRowWidth,
        )
    }

    /**
     * Wrapping happens between words, so one word wider than the measure (a line-timed line in a script written
     * without spaces, or a single huge word) would run off the screen. Cut it at line-break opportunities, or at
     * graphemes when even one of those is too wide; the pieces join without spacing and share its time by length.
     */
    private fun splitOverwideWords(words: MutableList<LyricWord>, paint: Paint, maxWidth: Float) {
        if (maxWidth <= 0f) return
        var index = 0
        while (index < words.size) {
            val word = words[index]
            if (word.romanizedText != null || paint.measureText(word.text) <= maxWidth) { index++; continue }
            val pieces = wrapToWidth(word.text, paint, maxWidth)
            if (pieces.size <= 1) { index++; continue }
            val total = (word.endMs - word.startMs).coerceAtLeast(0L)
            val sum = pieces.sumOf { it.length }.coerceAtLeast(1)
            var before = 0
            val replacement = pieces.mapIndexed { i, piece ->
                val start = word.startMs + total * before / sum
                before += piece.length
                val end = if (i == pieces.lastIndex) word.endMs else word.startMs + total * before / sum
                word.copy(text = piece, startMs = start, endMs = end,
                    trailingSpace = if (i == pieces.lastIndex) word.trailingSpace else false,
                    isPart = if (i == 0) word.isPart else true, glyphUnits = emptyList(), drawableGlyphCount = 0)
            }
            words.removeAt(index); words.addAll(index, replacement)
            index += replacement.size
        }
    }

    private fun wrapToWidth(text: String, paint: Paint, maxWidth: Float): List<String> {
        fun boundaries(iterator: BreakIterator, source: String): List<Int> {
            iterator.setText(source)
            val result = mutableListOf<Int>(); var at = iterator.first()
            while (at != BreakIterator.DONE) { result.add(at); at = iterator.next() }
            return result
        }
        val pieces = mutableListOf<String>()
        val breaks = boundaries(BreakIterator.getLineInstance(), text)
        var start = 0
        var fit = 0
        for (end in breaks.drop(1)) {
            if (paint.measureText(text, start, end) <= maxWidth) { fit = end; continue }
            if (fit > start) { pieces.add(text.substring(start, fit)); start = fit }
            // Still too wide from the new start: cut that run at graphemes.
            if (paint.measureText(text, start, end) > maxWidth) {
                val run = text.substring(start, end)
                val graphemes = boundaries(BreakIterator.getCharacterInstance(), run)
                var runStart = 0; var runFit = 0
                for (g in graphemes.drop(1)) {
                    if (paint.measureText(run, runStart, g) <= maxWidth || runFit == runStart) { runFit = g; continue }
                    pieces.add(run.substring(runStart, runFit)); runStart = runFit; runFit = g
                }
                start += runStart
            }
            fit = end
        }
        if (start < text.length) pieces.add(text.substring(start))
        return pieces.map { it.trimEnd() }.filter { it.isNotEmpty() }
    }

    private fun buildGlyphUnits(
        text: String,
        paint: Paint,
        measuredWordWidth: Float,
    ): Pair<List<LyricGlyphUnit>, Int> {
        if (text.isEmpty()) return emptyList<LyricGlyphUnit>() to 0

        // Per-character advances measured IN RUN CONTEXT (getTextWidths) so they include
        // the paint's letterSpacing exactly the way drawText lays the whole word out.
        // Measuring each glyph in isolation (measureText) diverges from the run once
        // letterSpacing != 0, which desynced the per-glyph highlight/sweep from the
        // whole-word base text — producing ghosting ("double letters") and jammed glyphs.
        val charWidths = FloatArray(text.length)
        paint.getTextWidths(text, charWidths)

        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        val rawUnits = mutableListOf<LyricGlyphUnit>()
        var advanceX = 0f
        var start = iterator.first()
        var end = iterator.next()
        var drawableWidth = 0f
        var drawableCount = 0

        while (end != BreakIterator.DONE) {
            val glyphText = text.substring(start, end)
            var glyphWidth = 0f
            for (i in start until end) glyphWidth += charWidths[i]
            val isWhitespace = glyphText.all { it.isWhitespace() }
            rawUnits += LyricGlyphUnit(
                text = glyphText,
                width = glyphWidth,
                advanceX = advanceX,
                centerRatio = 0.5f,
                isWhitespace = isWhitespace,
            )
            if (!isWhitespace && glyphWidth > 0f) {
                drawableWidth += glyphWidth
                drawableCount += 1
            }
            advanceX += glyphWidth
            start = end
            end = iterator.next()
        }

        val targetWidth = when {
            measuredWordWidth > 0f -> measuredWordWidth
            drawableWidth > 0f -> drawableWidth
            else -> 1f
        }

        var drawableCursor = 0f
        val units = rawUnits.map { unit ->
            if (unit.isWhitespace || unit.width <= 0f) {
                unit
            } else {
                val center = drawableCursor + unit.width * 0.5f
                val ratio = (center / targetWidth).coerceIn(0f, 1f)
                drawableCursor += unit.width
                unit.copy(centerRatio = ratio)
            }
        }

        return units to drawableCount
    }

    private data class LayoutMetrics(
        val height: Float,
        val width: Float,
    )

    private companion object {
        /** Share of the measure a duet's lines may fill before wrapping. */
        const val DUET_MEASURE = 0.84f
    }
}
