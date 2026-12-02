package expo.modules.karaokeview

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.text.BreakIterator
import java.util.IdentityHashMap

/** Per-call inputs for [KaraokeSweepRenderer]; one instance is reused across frames. */
internal class KaraokeSweepStyle {
    /** Carries typeface, size and spacing. Never mutated by the renderer. */
    var textPaint: Paint = Paint()
    var dimColor: Int = Color.GRAY
    var litColor: Int = Color.WHITE
    var glowColor: Int = Color.WHITE
    var marginLeft: Float = 0f
    var rowHeight: Float = 0f
    var liftRatio: Float = 0f
    var wipeWidthEm: Float = 0.75f
    var density: Float = 1f
    /** Text size of the inline romanization under each word, or 0 to skip it. */
    var romanizationTextSize: Float = 0f
    var romanizationRowHeight: Float = 0f
}

/**
 * Draws word-synced lyrics as one pass of two-tone text.
 *
 * Every glyph is drawn exactly once with [KaraokeWipeShader.twoTone]; the head
 * position comes from a single [RowSweepTimeline] per row, and the motion of each
 * visual word from [LyricsWordMotion]. Because the dim and the lit tone share the
 * glyph, the unsung part of a word lifts and swells together with the sung part.
 */
internal class KaraokeSweepRenderer {
    private class GroupPlan(
        val words: List<LyricWord>,
        val glyphs: List<List<LyricGlyphUnit>>,
        val glyphCount: Int,
        val kind: WordMotionKind,
        val startMs: Long,
        val endMs: Long,
        val durationMs: Float,
        val settleMs: Float,
    )

    private class RowPlan(val groups: List<GroupPlan>, val timeline: RowSweepTimeline)

    private class LinePlan(val stamp: Int, val rows: List<RowPlan>)

    private val plans = IdentityHashMap<List<LyricWord>, LinePlan>()
    private val textPaint = Paint()
    private val glowPaint = Paint()
    private val romanizationPaint = Paint()
    private val pose = GlyphPose()
    private var glowFilter: BlurMaskFilter? = null
    private var glowFilterRadius = 0f

    fun draw(canvas: Canvas, line: LyricLine, words: List<LyricWord>, timeMs: Double, style: KaraokeSweepStyle) {
        if (words.isEmpty()) return

        textPaint.set(style.textPaint)
        textPaint.maskFilter = null
        textPaint.clearShadowLayer()
        textPaint.shader = null

        val plan = planFor(words, style)
        for (row in plan.rows) {
            val headX = style.marginLeft + row.timeline.solidX(timeMs)
            val feather = row.timeline.feather(timeMs)
            for (group in row.groups) {
                drawGroup(canvas, line, group, row.timeline.isMonotonic, timeMs, headX, feather, style)
            }
        }
        textPaint.shader = null
    }

    private fun drawGroup(
        canvas: Canvas,
        line: LyricLine,
        group: GroupPlan,
        sweeps: Boolean,
        timeMs: Double,
        headX: Float,
        feather: Float,
        style: KaraokeSweepStyle,
    ) {
        val elapsedMs = (timeMs - group.startMs).toFloat()
        val restLift = -style.rowHeight * style.liftRatio
        val perGlyph = group.kind != WordMotionKind.PLAIN && elapsedMs > 0f && elapsedMs < group.settleMs

        if (!perGlyph) {
            val lift = when {
                elapsedMs <= 0f -> 0f
                group.kind == WordMotionKind.PLAIN -> LyricsWordMotion.plainLift(elapsedMs)
                else -> 1f
            }
            for (word in group.words) {
                val left = style.marginLeft + word.xOffset
                val baseline = line.y + word.yOffset + style.rowHeight * 0.7f
                canvas.save()
                canvas.translate(0f, restLift * lift)
                applyTone(left, left + word.width, headX, feather, sweeps, word, timeMs, style)
                canvas.drawText(word.text, left, baseline, textPaint)
                drawRomanization(canvas, line, word, headX, feather, sweeps, timeMs, style)
                canvas.restore()
            }
            return
        }

        var glyphIndex = 0
        for ((wordIndex, word) in group.words.withIndex()) {
            val wordLeft = style.marginLeft + word.xOffset
            val baseline = line.y + word.yOffset + style.rowHeight * 0.7f
            val pivotY = baseline - style.rowHeight * 0.32f
            val syllableDurationMs = (word.endMs - word.startMs).coerceAtLeast(1L).toFloat()

            for (unit in group.glyphs[wordIndex]) {
                if (unit.isWhitespace || unit.width <= 0f) continue
                LyricsWordMotion.pose(
                    kind = group.kind,
                    elapsedMs = elapsedMs,
                    durationMs = group.durationMs,
                    syllableDurationMs = syllableDurationMs,
                    glyphIndex = glyphIndex,
                    glyphCount = group.glyphCount,
                    density = style.density,
                    out = pose,
                )
                glyphIndex += 1

                val glyphLeft = wordLeft + unit.advanceX
                val centerX = glyphLeft + unit.width * 0.5f
                val shiftX = pose.offsetX
                val shiftY = pose.offsetY + restLift * pose.lift
                val scale = pose.scale

                canvas.save()
                canvas.translate(shiftX, shiftY)
                canvas.scale(scale, scale, centerX, pivotY)

                if (pose.glow > 0.01f) {
                    val reveal = if (sweeps) {
                        RowSweepTimeline.coverage(centerX + shiftX, headX, feather)
                    } else {
                        wordReveal(word, timeMs)
                    }
                    // Like a drop-shadow, the unsung glyph still casts a fainter glow.
                    val glowAlpha = (Color.alpha(style.litColor) * pose.glow * (0.35f + 0.65f * reveal))
                        .toInt()
                        .coerceIn(0, 255)
                    if (glowAlpha > 0) {
                        glowPaint.set(textPaint)
                        glowPaint.shader = null
                        glowPaint.color = style.glowColor
                        glowPaint.alpha = glowAlpha
                        glowPaint.maskFilter = glowFilterFor(textPaint.textSize)
                        canvas.drawText(unit.text, glyphLeft, baseline, glowPaint)
                    }
                }

                // The shader is evaluated in the glyph's own (scaled, shifted) space.
                val localHead = centerX + (headX - shiftX - centerX) / scale
                applyTone(glyphLeft, glyphLeft + unit.width, localHead, feather / scale, sweeps, word, timeMs, style)
                canvas.drawText(unit.text, glyphLeft, baseline, textPaint)
                canvas.restore()
            }

            if (word.romanizedText != null) {
                canvas.save()
                canvas.translate(0f, restLift * LyricsWordMotion.plainLift(elapsedMs))
                drawRomanization(canvas, line, word, headX, feather, sweeps, timeMs, style)
                canvas.restore()
            }
        }
    }

    /** Picks a flat colour when the run sits wholly on one side of the head. */
    private fun applyTone(
        left: Float,
        right: Float,
        headX: Float,
        feather: Float,
        sweeps: Boolean,
        word: LyricWord,
        timeMs: Double,
        style: KaraokeSweepStyle,
    ) {
        if (!sweeps) {
            textPaint.shader = null
            textPaint.color = KaraokeWipeShader.mixColors(style.dimColor, style.litColor, wordReveal(word, timeMs))
            return
        }
        when {
            right <= headX -> {
                textPaint.shader = null
                textPaint.color = style.litColor
            }
            left >= headX + feather -> {
                textPaint.shader = null
                textPaint.color = style.dimColor
            }
            else -> {
                textPaint.color = Color.WHITE
                textPaint.shader = KaraokeWipeShader.twoTone(headX, feather, style.dimColor, style.litColor)
            }
        }
    }

    /** Rows that do not advance left to right (RTL) crossfade word by word instead. */
    private fun wordReveal(word: LyricWord, timeMs: Double): Float {
        val durationMs = (word.endMs - word.startMs).coerceAtLeast(1L).toFloat()
        return RowSweepTimeline.smooth(((timeMs - word.startMs) / durationMs).toFloat())
    }

    private fun drawRomanization(
        canvas: Canvas,
        line: LyricLine,
        word: LyricWord,
        headX: Float,
        feather: Float,
        sweeps: Boolean,
        timeMs: Double,
        style: KaraokeSweepStyle,
    ) {
        if (style.romanizationTextSize <= 0f || word.romanizedText == null) return
        val reveal = if (sweeps) {
            RowSweepTimeline.coverage(style.marginLeft + word.xOffset + word.width * 0.5f, headX, feather)
        } else {
            wordReveal(word, timeMs)
        }
        romanizationPaint.set(textPaint)
        romanizationPaint.shader = null
        romanizationPaint.textSize = style.romanizationTextSize
        romanizationPaint.color = KaraokeWipeShader.mixColors(style.dimColor, style.litColor, reveal)
        LyricsTranslationManager.drawWordSyncedRomanization(
            canvas = canvas,
            word = word,
            paint = romanizationPaint,
            line = line,
            originalRowHeight = style.rowHeight,
            subtextRowHeight = style.romanizationRowHeight,
            marginLeft = style.marginLeft,
            isRtl = false,
        )
    }

    private fun glowFilterFor(textSize: Float): BlurMaskFilter {
        // CSS drop-shadow(0 0 0.1em): sigma 0.05em, which is ~0.08em as a mask radius.
        val radius = (textSize * 0.08f).coerceAtLeast(1f)
        val cached = glowFilter
        if (cached != null && radius == glowFilterRadius) return cached
        return BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL).also {
            glowFilter = it
            glowFilterRadius = radius
        }
    }

    private fun planFor(words: List<LyricWord>, style: KaraokeSweepStyle): LinePlan {
        var stamp = words.size
        stamp = 31 * stamp + style.textPaint.textSize.toBits()
        stamp = 31 * stamp + style.wipeWidthEm.toBits()
        for (word in words) {
            stamp = 31 * stamp + word.xOffset.toBits()
            stamp = 31 * stamp + word.yOffset.toBits()
            stamp = 31 * stamp + word.width.toBits()
        }
        plans[words]?.let { if (it.stamp == stamp) return it }

        if (plans.size > MAX_CACHED_LINES) plans.clear()
        val rows = ArrayList<RowPlan>()
        var previousRowEndMs: Long? = null
        for (rowWords in words.groupBy { it.yOffset }.values) {
            val timeline = RowSweepTimeline.build(
                rowWords = rowWords,
                fontSizePx = style.textPaint.textSize,
                wipeWidthEm = style.wipeWidthEm,
                previousRowEndMs = previousRowEndMs,
            )
            rows += RowPlan(buildGroups(rowWords, style.textPaint), timeline)
            previousRowEndMs = rowWords.maxOf { it.endMs }
        }
        return LinePlan(stamp, rows).also { plans[words] = it }
    }

    private fun buildGroups(rowWords: List<LyricWord>, paint: Paint): List<GroupPlan> {
        val groups = ArrayList<GroupPlan>()
        var start = 0
        while (start < rowWords.size) {
            var end = start
            while (end < rowWords.lastIndex &&
                !LyricsVisualWords.shouldInsertSpacing(rowWords[end], rowWords[end + 1])
            ) {
                end += 1
            }
            val groupWords = rowWords.subList(start, end + 1)
            val glyphs = groupWords.map { word ->
                if (word.glyphUnits.isNotEmpty()) word.glyphUnits else buildGlyphUnits(word.text, paint)
            }
            val glyphCount = glyphs.sumOf { units -> units.count { !it.isWhitespace && it.width > 0f } }
            val startMs = groupWords.first().startMs
            val endMs = groupWords.last().endMs
            val durationMs = (endMs - startMs).coerceAtLeast(1L)
            val kind = if (glyphCount > 0) {
                LyricsWordMotion.classify(groupWords.joinToString(separator = "") { it.text }, durationMs)
            } else {
                WordMotionKind.PLAIN
            }
            groups += GroupPlan(
                words = groupWords,
                glyphs = glyphs,
                glyphCount = glyphCount,
                kind = kind,
                startMs = startMs,
                endMs = endMs,
                durationMs = durationMs.toFloat(),
                settleMs = LyricsWordMotion.settleMs(kind, durationMs.toFloat(), glyphCount),
            )
            start = end + 1
        }
        return groups
    }

    private fun buildGlyphUnits(text: String, paint: Paint): List<LyricGlyphUnit> {
        if (text.isEmpty()) return emptyList()
        // Run-context advances (getTextWidths) so letterSpacing is distributed exactly like
        // drawText. Isolated measureText per glyph drifts from the whole-word draw when
        // letterSpacing != 0 (ghosting / jammed glyphs).
        val charWidths = FloatArray(text.length)
        paint.getTextWidths(text, charWidths)
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        val units = mutableListOf<LyricGlyphUnit>()
        var advanceX = 0f
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val glyphText = text.substring(start, end)
            var glyphWidth = 0f
            for (i in start until end) glyphWidth += charWidths[i]
            units += LyricGlyphUnit(
                text = glyphText,
                width = glyphWidth,
                advanceX = advanceX,
                centerRatio = 0.5f,
                isWhitespace = glyphText.all { it.isWhitespace() },
            )
            advanceX += glyphWidth
            start = end
            end = iterator.next()
        }
        return units
    }

    private companion object {
        const val MAX_CACHED_LINES = 512
    }
}
