package expo.modules.karaokeview

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import kotlin.math.abs

/** How long a line-timed row takes to ease from dim to lit when its line starts. */
private const val LINE_LIGHT_MS = 220f
/** Tone every line reaches while the listener scrolls through the words. */
private const val BROWSE_ALPHA = 168
/** Share of the line's lit tone a translation rests at (as it always has), burns at while being sung, and waits at unsung. */
private const val TRANSLATION_REST_ALPHA = 0.5f
private const val TRANSLATION_SUNG_ALPHA = 0.92f
private const val TRANSLATION_UNSUNG_ALPHA = 0.34f
/** How long a sung translation takes to settle back to its resting tone. */
private const val TRANSLATION_SETTLE_MS = 700.0

internal data class KaraokeLineRenderConfig(
    val density: Float,
    val marginLeft: Float,
    val marginRight: Float,
    /** The lyric view's own width; a canvas can be wider (a parent's bitmap, an offscreen layer). */
    val viewWidth: Float,
    /** 0 following the song, 1 browsing by hand: distant lines lose their blur and dimming. */
    val browseFocus: Float,
    val lineHeight: Float,
    val backgroundLineHeight: Float,
    val hierarchyTransitionWindowMs: Float,
    val backgroundRevealDurationMs: Float,
    val backgroundFadeOutDurationMs: Float,
    val featherPx: Float,
    val foregroundLiftRatio: Float,
    val backgroundLiftRatio: Float,
    val isLineByLine: Boolean,
    val basePaint: Paint,
    val highlightPaint: Paint,
    val backgroundBasePaint: Paint,
    val backgroundHighlightPaint: Paint,
    val displayMode: String,
)

internal interface KaraokeLineRenderCallbacks {
    fun smootherStep(value: Float): Float
    fun drawWord(canvas: Canvas, line: LyricLine, word: LyricWord, paint: Paint)
    /**
     * Draw [words] of a word-synced line in one two-tone pass: lit up to the
     * karaoke head at [timeMs], dim after it. Replaces the separate base and
     * highlight layers for that line.
     */
    fun drawSweptWords(
        canvas: Canvas,
        line: LyricLine,
        words: List<LyricWord>,
        timeMs: Double,
        isBackground: Boolean,
        dimAlpha: Int,
        litAlpha: Int,
    )
    fun drawMotionAccent(
        canvas: Canvas,
        line: LyricLine,
        words: List<LyricWord>,
        currentTimeMs: Long,
        rowHeight: Float,
        translateY: Float,
    )
}

internal class KaraokeLineRenderer {
    private val lineSweepMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    fun drawLine(
        canvas: Canvas,
        line: LyricLine,
        lineIndex: Int,
        activeLineIndex: Int,
        currentTimeMs: Long,
        // Sub-millisecond clock for the sweep; whole milliseconds visibly step at 120 Hz.
        exactTimeMs: Double,
        config: KaraokeLineRenderConfig,
        callbacks: KaraokeLineRenderCallbacks,
        stanza: StanzaFrame? = null,
    ) {
        if (stanza != null && config.isLineByLine && !line.isGap) {
            drawStanzaLine(canvas, line, currentTimeMs, stanza, config, callbacks)
            return
        }
        val timeSec = currentTimeMs / 1000f
        val lineStartSec = line.startMs / 1000f
        val lineEndSec = line.endMs / 1000f

        val isActive = timeSec in lineStartSec..lineEndSec
        val isPast = timeSec > lineEndSec
        val relativeIndex = if (activeLineIndex >= 0) lineIndex - activeLineIndex else 0
        val postLineGraceMs = calculatePostLineGraceMs(line)
        val timeSinceLineEndMs = (currentTimeMs - line.endMs).coerceAtLeast(0L)
        val isFinishingAfterEnd = isPast && timeSinceLineEndMs < postLineGraceMs
        val recedingAgeMs = if (isPast) {
            (timeSinceLineEndMs - postLineGraceMs).coerceAtLeast(0L)
        } else {
            0L
        }
        // Keep sung lines in the active visual state instead of shrinking/fading
        // into the inactive hierarchy once they move above the current phrase.
        val visualRelativeIndex = if (isActive || isPast || isFinishingAfterEnd) 0 else relativeIndex
        val distance = abs(visualRelativeIndex)
        val isAboveActive = visualRelativeIndex < 0
        val isBelowActive = visualRelativeIndex > 0
        val transitionProgress = when {
            lineIndex == activeLineIndex + 1 -> {
                val timeUntilStart = (line.startMs - currentTimeMs).toFloat()
                (1f - (timeUntilStart / config.hierarchyTransitionWindowMs)).coerceIn(0f, 1f)
            }
            lineIndex == activeLineIndex - 1 -> {
                val timeSinceEnd = recedingAgeMs.toFloat()
                (1f - (timeSinceEnd / config.hierarchyTransitionWindowMs)).coerceIn(0f, 1f)
            }
            else -> 0f
        }
        val transitionEase = callbacks.smootherStep(transitionProgress)

        val scale = when {
            visualRelativeIndex == 0 -> 1.0f
            visualRelativeIndex == 1 -> 0.94f + 0.06f * transitionEase
            // Fades from 1.0 → 0.94 as the line recedes above active.
            isAboveActive && distance == 1 -> 1.0f - 0.06f * (1f - transitionEase)
            else -> 0.94f
        }
        val restBaseAlpha = when {
            visualRelativeIndex == 0  -> 210
            visualRelativeIndex == 1  -> (175 + 35 * transitionEase).toInt()
            isBelowActive && distance == 2 -> 130
            isBelowActive       -> 95
            // Fades from 210 → 110 over the transition window after line ends.
            isAboveActive && distance == 1 -> (210f - (210f - 110f) * (1f - transitionEase)).toInt()
            isAboveActive && distance == 2 -> (110f - (110f - 82f) * (1f - transitionEase)).toInt()
            isAboveActive       -> 62
            else                -> 140
        }.coerceIn(50, 255)
        // Soft BlurMaskFilter for lines far from active (both above and below)
        val restBlurRadius = when {
            isBelowActive && distance == 2 -> 3.5f * config.density
            isBelowActive && distance >= 3 -> 5.5f * config.density
            // Past lines: progressive blur so they don't compete with song info header
            isAboveActive && distance == 2 -> 2.5f * config.density
            isAboveActive && distance == 3 -> 4.5f * config.density
            isAboveActive && distance >= 4 -> 6f * config.density
            else -> 0f
        }
        val blurRadius = restBlurRadius * (1f - config.browseFocus)
        val baseAlpha = browseLift(restBaseAlpha, config.browseFocus)
        val restHighlightAlpha = when {
            visualRelativeIndex == 0 -> 255
            // Line just above active (distance=1): transitionEase goes 1→0 as time passes since it ended.
            // So (1 - transitionEase) goes 0→1 → alpha fades from 255 down to 72 over the window.
            isAboveActive && distance == 1 -> (255f - (255f - 72f) * (1f - transitionEase)).toInt()
            // Two lines above: blend 72 → 46 as it recedes further.
            isAboveActive && distance == 2 -> (72f - (72f - 46f) * (1f - transitionEase)).toInt()
            isAboveActive -> 46
            isBelowActive && distance == 1 -> 182
            isBelowActive && distance == 2 -> 100
            isBelowActive -> 68
            else -> 180
        }.coerceIn(24, 255)
        val highlightAlpha = browseLift(restHighlightAlpha, config.browseFocus)
        canvas.save()
        canvas.scale(scale, scale, scalePivotX(line, config), line.y + line.focusCenterYOffset)

        if (line.isGap) {
            config.basePaint.alpha = baseAlpha
            config.highlightPaint.alpha = highlightAlpha

            val dotRadius = 3.1f * config.density
            val activeRadiusLift = 0.45f * config.density
            val dotSpacing = 11f * config.density
            val firstDotCenterX = config.marginLeft + dotRadius
            val idleAlpha = (baseAlpha * 0.46f).toInt().coerceIn(34, 118)
            val completedAlpha = (highlightAlpha * 0.64f).toInt().coerceIn(74, 178)
            val activeAlpha = (highlightAlpha * 0.86f).toInt().coerceIn(118, 218)

            for ((index, word) in line.words.withIndex()) {
                val isWordCompleted = currentTimeMs >= word.endMs
                val isWordCurrent = currentTimeMs in word.startMs..word.endMs
                val dotCenterX = firstDotCenterX + index * dotSpacing
                val dotCenterY = line.y + word.yOffset + config.lineHeight * 0.55f

                if (isWordCurrent) {
                    val duration = (word.endMs - word.startMs).coerceAtLeast(1L).toFloat()
                    val progress = ((currentTimeMs - word.startMs).toFloat() / duration).coerceIn(0f, 1f)
                    val ease = smoothStep(progress)
                    val settle = 1f - smoothStep(((progress - 0.78f) / 0.22f).coerceIn(0f, 1f))
                    val radius = dotRadius + activeRadiusLift * ease * (0.72f + 0.28f * settle)
                    val alpha = (idleAlpha + (activeAlpha - idleAlpha) * ease).toInt().coerceIn(0, 255)

                    config.highlightPaint.alpha = alpha
                    canvas.drawCircle(dotCenterX, dotCenterY, radius, config.highlightPaint)
                    config.highlightPaint.alpha = highlightAlpha
                } else if (isWordCompleted || isPast) {
                    config.highlightPaint.alpha = completedAlpha
                    canvas.drawCircle(dotCenterX, dotCenterY, dotRadius, config.highlightPaint)
                    config.highlightPaint.alpha = highlightAlpha
                } else {
                    val timeUntilMs = (word.startMs - currentTimeMs).coerceAtLeast(0L).toFloat()
                    val anticipationWindow = 1100f
                    val anticipation = (1f - timeUntilMs / anticipationWindow).coerceIn(0f, 1f)
                    val alpha = (idleAlpha + 28f * smoothStep(anticipation)).toInt().coerceIn(0, 255)
                    config.basePaint.alpha = alpha
                    canvas.drawCircle(dotCenterX, dotCenterY, dotRadius, config.basePaint)
                    config.basePaint.alpha = baseAlpha
                }
            }
            canvas.restore()
            return
        }

        config.basePaint.alpha = baseAlpha
        // Apply subtle BlurMaskFilter only to lines that are far below active
        // (never use setShadowLayer on basePaint — it produces low-quality system blur)
        if (blurRadius > 0f) {
            config.basePaint.maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
        } else {
            config.basePaint.maskFilter = null
        }
        config.basePaint.clearShadowLayer()

        // A word-synced line that is being (or has been) sung is drawn in a single
        // two-tone pass, so it has no separate dim layer to keep in step.
        val sweepsWords = (isActive || isPast) && !config.isLineByLine
        if (sweepsWords) {
            config.basePaint.maskFilter = null
            callbacks.drawMotionAccent(
                canvas = canvas, line = line, words = line.words,
                currentTimeMs = currentTimeMs, rowHeight = config.lineHeight,
                translateY = -config.lineHeight * config.foregroundLiftRatio,
            )
            callbacks.drawSweptWords(
                canvas = canvas,
                line = line,
                words = line.words,
                timeMs = exactTimeMs,
                isBackground = false,
                dimAlpha = baseAlpha,
                litAlpha = highlightAlpha,
            )
            if (line.backgroundWords.isNotEmpty()) {
                drawBackgroundVocalLayer(
                    canvas = canvas,
                    line = line,
                    currentTimeMs = currentTimeMs,
                    exactTimeMs = exactTimeMs,
                    fadeOutDelayMs = postLineGraceMs,
                    config = config,
                    callbacks = callbacks,
                )
            }
            // A line being (or just) sung: its translation is swept by the voice.
            drawLineTranslation(canvas, line, visualRelativeIndex == 0, blurRadius, config, sweepTimeMs = exactTimeMs)
            canvas.restore()
            return
        }

        // A line-timed line split into words (to wrap) still lights as one: its words' times are only shares of the line's.
        val completedWordCount = if (isActive && !config.isLineByLine) line.words.count { currentTimeMs >= it.endMs } else 0
        for ((index, word) in line.words.withIndex()) {
            if (isPast || index < completedWordCount) continue
            callbacks.drawWord(canvas, line, word, config.basePaint)
        }
        config.basePaint.maskFilter = null
        config.basePaint.clearShadowLayer()

        if (isActive || isPast) {
            val rows = line.words.groupBy { it.yOffset }
            val sortedRowOffsets = rows.keys.sorted()

            for (rowY in sortedRowOffsets) {
                val rowWords = rows[rowY] ?: continue
                val rowStartSec = rowWords.first().startMs / 1000f
                val rowEndSec = rowWords.last().endMs / 1000f
                val isRowPast = timeSec > rowEndSec
                val shouldDrawRowHighlight = config.isLineByLine || isRowPast || (timeSec in rowStartSec..rowEndSec) || isPast
                if (!shouldDrawRowHighlight) continue

                val rowTop = line.y + rowY
                val rowBottom = rowTop + config.lineHeight
                val rowRight = config.marginLeft + rowWords.last().xOffset + rowWords.last().width + config.featherPx * 2

                if (config.isLineByLine) {
                    // Line-timed lyrics carry no word timing, so nothing sweeps: the whole row
                    // eases into the lit colour when its line starts and then stays lit.
                    val ramp = if (isPast) 1f else smoothStep(((currentTimeMs - line.startMs) / LINE_LIGHT_MS).coerceIn(0f, 1f))
                    config.highlightPaint.alpha = (highlightAlpha * ramp).toInt().coerceIn(0, 255)
                    for (word in rowWords) {
                        canvas.drawText(
                            word.text,
                            config.marginLeft + word.xOffset,
                            line.y + word.yOffset + config.lineHeight * 0.7f,
                            config.highlightPaint,
                        )
                    }
                    config.highlightPaint.alpha = 255
                    continue
                }

                canvas.saveLayer(
                    config.marginLeft - config.featherPx,
                    rowTop - config.lineHeight,
                    rowRight,
                    rowBottom + config.lineHeight,
                    null,
                )

                config.highlightPaint.alpha = 255
                for (word in rowWords) {
                    canvas.drawText(
                        word.text,
                        config.marginLeft + word.xOffset,
                        line.y + word.yOffset + config.lineHeight * 0.7f,
                        config.highlightPaint,
                    )
                }

                if (!isRowPast && !isPast) {
                    var sweepX = config.marginLeft
                    val rowTimeSec = timeSec.coerceIn(rowStartSec, rowEndSec)

                    for (index in rowWords.indices) {
                        val word = rowWords[index]
                        val wordStartSec = word.startMs / 1000f
                        val wordEndSec = word.endMs / 1000f
                        val wordX = config.marginLeft + word.xOffset

                        if (rowTimeSec >= wordEndSec) {
                            sweepX = wordX + word.width + config.featherPx
                        } else if (rowTimeSec >= wordStartSec) {
                            val wordProgress = ((rowTimeSec - wordStartSec) / (wordEndSec - wordStartSec)).coerceIn(0f, 1f)
                            sweepX = wordX + word.width * callbacks.smootherStep(wordProgress)
                            break
                        } else {
                            if (index > 0) {
                                val previousWord = rowWords[index - 1]
                                val previousEndSec = previousWord.endMs / 1000f
                                val gapDuration = wordStartSec - previousEndSec
                                if (gapDuration > 0f) {
                                    val gapProgress = ((rowTimeSec - previousEndSec) / gapDuration).coerceIn(0f, 1f)
                                    val previousEndX = config.marginLeft + previousWord.xOffset + previousWord.width
                                    sweepX = previousEndX + (wordX - previousEndX) * gapProgress
                                }
                            }
                            break
                        }
                    }

                    val maskShader = LinearGradient(
                        sweepX - config.featherPx,
                        0f,
                        sweepX,
                        0f,
                        intArrayOf(Color.BLACK, Color.TRANSPARENT),
                        null,
                        Shader.TileMode.CLAMP,
                    )
                    lineSweepMaskPaint.shader = maskShader
                    canvas.drawRect(
                        config.marginLeft - config.featherPx,
                        rowTop,
                        rowRight,
                        rowBottom + config.lineHeight,
                        lineSweepMaskPaint,
                    )
                }

                canvas.restore()
            }

            if (!config.isLineByLine) callbacks.drawMotionAccent(
                canvas = canvas,
                line = line,
                words = line.words,
                currentTimeMs = currentTimeMs,
                rowHeight = config.lineHeight,
                translateY = 0f,
            )
        }

        if (line.backgroundWords.isNotEmpty()) {
            drawBackgroundVocalLayer(
                canvas = canvas,
                line = line,
                currentTimeMs = currentTimeMs,
                exactTimeMs = exactTimeMs,
                fadeOutDelayMs = 0L,
                config = config,
                callbacks = callbacks,
            )
        }

        drawLineTranslation(
            canvas, line, visualRelativeIndex == 0, blurRadius, config,
            sweepTimeMs = if (currentTimeMs >= line.startMs && visualRelativeIndex == 0) exactTimeMs else null,
        )

        // Draw Block Romanization
        if (line.romanizationRows.isNotEmpty()) {
            val romPaint = if (visualRelativeIndex == 0) config.backgroundHighlightPaint else config.backgroundBasePaint
            LyricsTranslationManager.drawRomanizationBlock(
                canvas = canvas,
                line = line,
                paint = romPaint,
                marginLeft = config.marginLeft,
                lineHeight = config.backgroundLineHeight,
                alignEnd = alignsToEnd(line),
                maxWidth = config.viewWidth - config.marginLeft - config.marginRight
            )
        }

        canvas.restore()
    }

    /**
     * Line-timed lyrics. The whole stanza is on stage at once: every line is readable, the one
     * being sung lights up and lifts a touch, sung lines settle to a softer lit tone, and the
     * stanza as a block rises in (staggered line by line) before it is sung and drifts away after.
     */
    private fun drawStanzaLine(
        canvas: Canvas,
        line: LyricLine,
        timeMs: Long,
        stanza: StanzaFrame,
        config: KaraokeLineRenderConfig,
        callbacks: KaraokeLineRenderCallbacks,
    ) {
        val density = config.density
        val present = stanza.presence * (1f - stanza.exit)

        // Resting look by stanza distance; the active look is blended in as the line arrives.
        val restAlpha: Int; val restScale: Float; val restBlurDp: Float
        when {
            stanza.distance >= 3 -> { restAlpha = 70; restScale = 0.92f; restBlurDp = 5f }
            stanza.distance == 2 -> { restAlpha = 100; restScale = 0.93f; restBlurDp = 3f }
            stanza.distance == 1 -> { restAlpha = 135; restScale = 0.95f; restBlurDp = 1.2f }
            stanza.distance == 0 -> { restAlpha = 150; restScale = 1f; restBlurDp = 0f }
            stanza.distance == -1 -> { restAlpha = 105; restScale = 0.96f; restBlurDp = 1.5f }
            stanza.distance == -2 -> { restAlpha = 70; restScale = 0.93f; restBlurDp = 3f }
            else -> { restAlpha = 52; restScale = 0.92f; restBlurDp = 5f }
        }
        // A stanza that has just been sung eases back into its past look instead of snapping.
        val activeAlpha = 165
        val alphaBase = restAlpha + (activeAlpha - restAlpha) * present
        val scaleBase = restScale + (1f - restScale) * present
        val blurDp = restBlurDp * (1f - present) * (1f - config.browseFocus)

        val started = timeMs >= line.startMs
        val finished = timeMs > line.endMs
        val lightIn = smoothStep(((timeMs - line.startMs) / LINE_LIGHT_MS).coerceIn(0f, 1f))
        val settle = if (finished) smoothStep(((timeMs - line.endMs) / 520f).coerceIn(0f, 1f)) else 0f
        // 255 while sung, easing to a softer lit tone once the next line takes over.
        val litAlpha = when {
            !started -> 0f
            finished -> 255f + (176f - 255f) * settle
            else -> 255f * lightIn
        } * (1f - stanza.exit)
        // A line about to be sung brightens slightly so the eye is already there.
        val anticipation = if (!started) {
            smoothStep(((timeMs - (line.startMs - 420L)) / 420f).coerceIn(0f, 1f)) * 42f * present
        } else 0f
        val baseAlpha = browseLift((alphaBase + anticipation).toInt().coerceIn(30, 255), config.browseFocus)

        // The sung line lifts a hair; it relaxes when the next one starts.
        val lift = when {
            !started -> 0f
            finished -> 1f - settle
            else -> lightIn
        } * (1f - stanza.exit)
        val scale = scaleBase * (1f + 0.022f * lift)
        // Stanza rises in from below, line by line, and drifts up slightly while leaving.
        val rise = (1f - stanza.arrival) * 14f * density - stanza.exit * 7f * density

        canvas.save()
        canvas.translate(0f, rise)
        canvas.scale(scale, scale, scalePivotX(line, config), line.y + line.focusCenterYOffset)

        config.basePaint.alpha = baseAlpha
        // Quantised so a continuously changing radius does not rebuild a filter every frame.
        val blurPx = Math.round(blurDp * density * 2f) / 2f
        config.basePaint.maskFilter = if (blurPx > 0.4f) BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL) else null
        config.basePaint.clearShadowLayer()
        for (word in line.words) callbacks.drawWord(canvas, line, word, config.basePaint)
        config.basePaint.maskFilter = null

        if (litAlpha >= 1f) {
            config.highlightPaint.maskFilter = null
            config.highlightPaint.alpha = litAlpha.toInt().coerceIn(0, 255)
            for (word in line.words) callbacks.drawWord(canvas, line, word, config.highlightPaint)
            config.highlightPaint.alpha = 255
        }
        if (line.translationRows.isNotEmpty()) {
            // The translation follows its line: resting tone, brightening while the line is sung.
            val paint = config.backgroundHighlightPaint
            val restoreAlpha = paint.alpha
            val restoreFilter = paint.maskFilter
            paint.alpha = maxOf(baseAlpha.toFloat(), litAlpha).toInt().coerceIn(0, 255)
            paint.maskFilter = if (blurPx > 0.4f) BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL) else null
            if (started) drawTranslationEcho(canvas, line, timeMs.toDouble(), paint, config) else drawTranslation(canvas, line, paint, config)
            paint.alpha = restoreAlpha
            paint.maskFilter = restoreFilter
        }
        canvas.restore()
    }

    private fun calculatePostLineGraceMs(line: LyricLine): Long {
        val mainSettleMs = calculateWordsSettleMs(line.words)
        val backgroundSettleMs = calculateWordsSettleMs(line.backgroundWords)
        return maxOf(mainSettleMs, backgroundSettleMs)
            .coerceAtLeast(900L)
            .coerceAtMost(2600L)
    }

    private fun calculateWordsSettleMs(words: List<LyricWord>): Long {
        val lastWord = words.lastOrNull() ?: return 0L
        val durationMs = (lastWord.endMs - lastWord.startMs).coerceAtLeast(1L)
        val glyphCount = getDrawableGlyphCount(lastWord).coerceAtLeast(1)
        return (durationMs * (0.55f + glyphCount * 0.09f)).toLong()
    }

    private fun getDrawableGlyphCount(word: LyricWord): Int {
        return if (word.drawableGlyphCount > 0) {
            word.drawableGlyphCount
        } else {
            word.text.count { !it.isWhitespace() }
        }
    }

    private fun drawBackgroundVocalLayer(
        canvas: Canvas,
        line: LyricLine,
        currentTimeMs: Long,
        exactTimeMs: Double,
        fadeOutDelayMs: Long,
        config: KaraokeLineRenderConfig,
        callbacks: KaraokeLineRenderCallbacks,
    ) {
        if (line.backgroundWords.isEmpty()) return

        val revealProgress = ((currentTimeMs - line.startMs).toFloat() / config.backgroundRevealDurationMs).coerceIn(0f, 1f)
        val revealEase = smoothStep(revealProgress)
        val fadeOutStartMs = line.endMs + fadeOutDelayMs.coerceAtLeast(0L)
        val fadeOutProgress = ((currentTimeMs - fadeOutStartMs).toFloat() / config.backgroundFadeOutDurationMs).coerceIn(0f, 1f)
        val fadeOutEase = 1f - smoothStep(fadeOutProgress)
        val layerVisibility = (revealEase * fadeOutEase).coerceIn(0f, 1f)
        if (layerVisibility <= 0.01f) return

        callbacks.drawMotionAccent(
            canvas = canvas,
            line = line,
            words = line.backgroundWords,
            currentTimeMs = currentTimeMs,
            rowHeight = config.backgroundLineHeight,
            translateY = -config.backgroundLineHeight * config.backgroundLiftRatio,
        )
        callbacks.drawSweptWords(
            canvas = canvas,
            line = line,
            words = line.backgroundWords,
            timeMs = exactTimeMs,
            isBackground = true,
            dimAlpha = (188f * layerVisibility).toInt().coerceIn(0, 188),
            litAlpha = (255f * layerVisibility).toInt().coerceIn(0, 255),
        )
    }

    /** Raises a line's tone toward a readable floor as browsing takes over. */
    private fun browseLift(alpha: Int, browse: Float): Int {
        if (browse <= 0f) return alpha
        val floor = maxOf(alpha, BROWSE_ALPHA)
        return (alpha + (floor - alpha) * browse).toInt()
    }

    private fun alignsToEnd(line: LyricLine): Boolean =
        line.oppositeTurn || line.words.any { LyricsBidiHelper.isRtl(it.text) }

    /** Lines grow and shrink from the edge they hang on, so the second voice anchors right. */
    private fun scalePivotX(line: LyricLine, config: KaraokeLineRenderConfig): Float =
        if (line.oppositeTurn) config.viewWidth - config.marginRight else config.marginLeft

    /**
     * The translation shares its line's focus: lit while sung, blurred as far as the line is.
     * With [sweepTimeMs] it is swept by the voice instead of lighting up all at once.
     */
    private fun drawLineTranslation(
        canvas: Canvas,
        line: LyricLine,
        isActive: Boolean,
        blurRadius: Float,
        config: KaraokeLineRenderConfig,
        sweepTimeMs: Double? = null,
    ) {
        if (line.translationRows.isEmpty()) return
        val paint = if (isActive) config.backgroundHighlightPaint else config.backgroundBasePaint
        val restoreFilter = paint.maskFilter
        paint.maskFilter = if (blurRadius > 0f) BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL) else null
        if (sweepTimeMs != null && isActive) drawTranslationEcho(canvas, line, sweepTimeMs, paint, config) else drawTranslation(canvas, line, paint, config)
        paint.maskFilter = restoreFilter
    }

    /**
     * [TranslationSweep] over the translation rows. [paint]'s alpha is the line's lit tone; the
     * swept part burns brighter than the resting translation while sung and settles back to it
     * once the line is over, so lines that have been sung look exactly as they did before.
     */
    private fun drawTranslationEcho(canvas: Canvas, line: LyricLine, timeMs: Double, paint: Paint, config: KaraokeLineRenderConfig) {
        val alpha = paint.alpha.toFloat()
        val settle = smoothStep(((timeMs - line.endMs - TranslationSweep.ECHO_LAG_MS) / TRANSLATION_SETTLE_MS).toFloat())
        val litAlpha = alpha * (TRANSLATION_SUNG_ALPHA + (TRANSLATION_REST_ALPHA - TRANSLATION_SUNG_ALPHA) * settle)
        val lit = withAlpha(paint.color, litAlpha)
        val dim = withAlpha(config.backgroundBasePaint.color, alpha * TRANSLATION_UNSUNG_ALPHA)
        // White-hot, but still tinted by the lyric colour so it belongs to the palette.
        val hot = KaraokeWipeShader.mixColors(withAlpha(paint.color, 255f), Color.WHITE, 0.62f)
        LyricsTranslationManager.drawTranslationSweep(
            canvas = canvas,
            line = line,
            paint = paint,
            marginLeft = config.marginLeft,
            lineHeight = config.backgroundLineHeight,
            alignEnd = alignsToEnd(line),
            maxWidth = config.viewWidth - config.marginLeft - config.marginRight,
            progress = TranslationSweep.progress(line, timeMs),
            glow = TranslationSweep.glow(line, timeMs),
            dimColor = dim,
            litColor = lit,
            hotColor = hot,
        )
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        Color.argb(alpha.toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun drawTranslation(canvas: Canvas, line: LyricLine, paint: Paint, config: KaraokeLineRenderConfig) {
        LyricsTranslationManager.drawTranslationBlock(
            canvas = canvas,
            line = line,
            paint = paint,
            marginLeft = config.marginLeft,
            lineHeight = config.backgroundLineHeight,
            alignEnd = alignsToEnd(line),
            maxWidth = config.viewWidth - config.marginLeft - config.marginRight
        )
    }

    private fun smoothStep(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
