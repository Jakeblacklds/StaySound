package expo.modules.karaokeview

import android.content.Context
import android.graphics.*
import android.os.Build
import android.view.MotionEvent
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.views.ExpoView
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.karaokeview.motionprofiles.AmbientProfileRenderer
import expo.modules.karaokeview.motionprofiles.CosmicProfileRenderer
import expo.modules.karaokeview.motionprofiles.FireProfileRenderer
import expo.modules.karaokeview.motionprofiles.PulseProfileRenderer
import expo.modules.karaokeview.motionprofiles.VelvetProfileRenderer

/**
 * KaraokeView - Apple Music-style 120fps lyrics renderer
 *
 * Architecture:
 * - GLOBAL LINE SWEEP: One continuous mask per line (not per word)
 * - LEADING GLOW: Soft aura runs slightly ahead of the sweep
 * - TOUCH-TO-SEEK: Tap any line to jump to that point in the song
 * - MANUAL SCROLL: Drag to browse lyrics, auto-scroll resumes after 3s
 * - 120FPS: Choreographer-synced animator for butter-smooth rendering
 */
class KaraokeView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
    private companion object {
        /** How long a released drag keeps its spot while the player's seek catches up. */
        private const val SCRUB_HOLD_NS = 1_500_000_000L
        /** A player sample this close to the released spot means the seek has landed. */
        private const val SCRUB_LANDING_MS = 1_200L
        private const val MONOCHROME_FONT_SIZE_MIN_DP = 28f
        private const val MONOCHROME_FONT_SIZE_MAX_DP = 37.6f
        private const val MONOCHROME_FONT_SIZE_VW = 0.07f
        // Leading WITHIN a phrase (between wrapped rows of the same line). Matches the
        // web reference's "normal" (~1.2) so wrapped rows read as one phrase instead of
        // looking like separate verses. Inter-phrase separation comes from PADDING_LINE.
        private const val MONOCHROME_PADDING_LINE_DP = 10f
        private const val MONOCHROME_SUBTEXT_SCALE = 0.6f
        private const val MAX_SPECTRAL_PARTICLES = 128
        private const val MAX_RETAINED_PROFILE_ACCENTS = 128
        private const val SPECTRUM_BANDS = 28
    }

    private val lyricsParser = LyricsParser()
    private val machineTranslator = LyricsMachineTranslator()
    /** Position a progress-bar drag is showing, or null while the playback clock drives the words. */
    private var scrubTimeMs: Long? = null
    private var scrubHoldUntilNanos = 0L
    /** 0 following the song, 1 browsing by hand: every line unblurs and brightens enough to read. */
    private var browseFocus = 0f
    /** Language translations are shown in, or null while translations are off. */
    private var translationTarget: String? = null
    /**
     * What the translation toggle is doing, for the host's caption: "loading", "ready:<language>"
     * (empty language for the source's own), "none" (nothing to translate), "failed", or "" while off.
     */
    var translationStatusListener: ((String) -> Unit)? = null
    private var translationStatus = ""
        set(value) { if (field != value) { field = value; translationStatusListener?.invoke(value) } }
    /** Each line's translation as the source shipped it; machine translations only fill the gaps. */
    private var sourceTranslations: List<String?> = emptyList()
    /** The playing song, so its translation can be looked up on Genius before machine translating. */
    private var translationSong: LyricsSong? = null
    private val lyricsLayoutEngine = LyricsLayoutEngine()
    private val touchController = KaraokeTouchController(resources.displayMetrics.density)
    private val introRenderer = KaraokeIntroRenderer(resources.displayMetrics.density)
    private val lineRenderer = KaraokeLineRenderer()
    private val sweepRenderer = KaraokeSweepRenderer()
    private val sweepStyle = KaraokeSweepStyle()
    private val lineRenderCallbacks = object : KaraokeLineRenderCallbacks {
        override fun smootherStep(value: Float): Float = this@KaraokeView.smootherStep(value)

        override fun drawWord(canvas: Canvas, line: LyricLine, word: LyricWord, paint: Paint) {
            this@KaraokeView.drawWord(canvas, line, word, paint)
        }

        override fun drawMotionAccent(
            canvas: Canvas,
            line: LyricLine,
            words: List<LyricWord>,
            currentTimeMs: Long,
            rowHeight: Float,
            translateY: Float,
        ) {
            profileRenderer.drawContinuous(
                KaraokeContinuousContext(
                    canvas = canvas,
                    line = line,
                    words = words,
                    currentTimeMs = currentTimeMs,
                    rowHeight = rowHeight,
                    translateY = translateY,
                    glowColor = glowColor,
                    density = density,
                    marginLeft = marginLeft,
                    sparklePaint = sparklePaint,
                    fireTrailFadeOutDurationMs = fireTrailFadeOutDurationMs,
                    calculateContinuousSweepX = ::calculateContinuousSweepX,
                    smootherStep = ::smootherStep,
                )
            )
        }

        override fun drawSweptWords(
            canvas: Canvas,
            line: LyricLine,
            words: List<LyricWord>,
            timeMs: Double,
            isBackground: Boolean,
            dimAlpha: Int,
            litAlpha: Int,
        ) {
            val dimPaint = if (isBackground) backgroundBasePaint else basePaint
            val litPaint = if (isBackground) backgroundHighlightPaint else highlightPaint
            val showRomanization = !isBackground && (displayMode == "romanize" || displayMode == "both")
            sweepStyle.textPaint = litPaint
            sweepStyle.dimColor = (dimPaint.color and 0x00FFFFFF) or (dimAlpha.coerceIn(0, 255) shl 24)
            sweepStyle.litColor = (litPaint.color and 0x00FFFFFF) or (litAlpha.coerceIn(0, 255) shl 24)
            sweepStyle.glowColor = glowColor
            sweepStyle.marginLeft = marginLeft
            sweepStyle.rowHeight = if (isBackground) backgroundLineHeight else lineHeight
            sweepStyle.liftRatio = if (isBackground) {
                lyricsTypography.backgroundLiftRatio
            } else {
                lyricsTypography.foregroundLiftRatio
            }
            sweepStyle.wipeWidthEm = lyricsTypography.wipeWidthEm
            sweepStyle.density = density
            sweepStyle.romanizationTextSize = if (showRomanization) backgroundFontSize else 0f
            sweepStyle.romanizationRowHeight = backgroundLineHeight
            sweepRenderer.draw(canvas, line, words, timeMs, sweepStyle)
        }
    }

    // --- Layout ---
    private var lineHeight = 0f
    private var fontSize = 0f
    private var marginLeft = 40f
    private var marginRight = 64f
    private var fadeHeight = 160f
    private var lineSpacing = 0f
    private var spaceWidth = 0f
    private var backgroundFontSize = 0f
    private var backgroundLineHeight = 0f
    private var backgroundSpaceWidth = 0f
    private var backgroundGap = 0f
    private var density = 1f
    private var lyricsTypography = LyricsTypography.CLASSIC

    // --- Colors ---
    private var activeColor: Int = Color.WHITE
    private var inactiveColor: Int = Color.parseColor("#4DFFFFFF")
    private var glowColor: Int = Color.WHITE
    private var backgroundColor: Int = Color.BLACK
    private var introTitle: String = ""
    private var introSubtitle: String = ""

    // --- Ambient background ---
    // Enabled by default; React can still disable it for lite mode.
    private var enableAmbientBackground = true
    private val ambientBackgroundRenderer = KaraokeAmbientBackgroundRenderer(resources.displayMetrics.density)
    private var firstLineStartMs: Long = 0L

    // --- Bottom spectrum ("aurora ridge") ---
    // Reacts to the live audio spectrum (FFT) of the playing track. Disabled until
    // both a valid ExoPlayer audio session id and the enable flag arrive from JS.
    private val spectrumCapture = KaraokeSpectrumCapture(SPECTRUM_BANDS)
    private val spectrumRenderer = KaraokeSpectrumRenderer(resources.displayMetrics.density, SPECTRUM_BANDS)
    private var audioSessionId: Int = 0
    private var enableBottomSpectrum = false

    // --- Paints ---
    private var lyricsTypeface: Typeface = createLyricsTypeface(lyricsTypography)
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = lyricsTypeface
        textAlign = Paint.Align.LEFT
        letterSpacing = lyricsTypography.letterSpacingEm
    }
    private val highlightPaint = Paint(basePaint)
    private val backgroundBasePaint = Paint(basePaint)
    private val backgroundHighlightPaint = Paint(basePaint)
    private val fadePaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val sweepMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private var fadeShaderTop: Shader? = null
    private var fadeShaderBottom: Shader? = null
    // Edge fades ("blur") melt away while the user is browsing the lyrics and ease back
    // in once auto-scroll resumes. 1f = full fade, 0f = no fade (edges fully visible).
    private var edgeFadeStrength = 1f
    private var builtFadeStrength = -1f

    // --- Data ---
    private var lines: List<LyricLine> = emptyList()
    private var lookupTable: LyricsLookupTable? = null
    private var stanzas: LyricsStanzas = LyricsStanzas.EMPTY
    private val stanzaFrame = StanzaFrame()
    private var lyricsSignature: String = ""
    private var outgoingLines: List<LyricLine>? = null
    private var outgoingLookupTable: LyricsLookupTable? = null
    private var outgoingScrollY: Float = 0f
    private var lyricsTransitionStartNanos: Long = 0L
    private val lyricsTransitionDurationNanos = 420_000_000L

    // --- Look changes (style, typeface, translation) ---
    // The frame on screen is frozen into a display list just before the change and dissolved
    // into the new look, so a tap restyles the words instead of making them pop.
    /** A [RenderNode] on API 29+; older systems dissolve in the new look without the frozen frame. */
    private var morphSnapshot: Any? = null
    private var morph: KaraokeMorph? = null
    private var morphStartNanos = 0L
    private var capturingMorph = false
    /** The new layout's scroll lands at once; gliding there would smear the dissolve. */
    private var snapScrollPending = false

    // --- Time interpolation ---
    // A continuously-advancing render clock. Instead of hard-resetting to each JS time
    // update (which makes the sweep jump by the full error every update — very visible
    // when JS delivers updates late/unevenly, e.g. heavy animated themes), the clock
    // runs off nanoTime and gently ABSORBS the small drift between its prediction and
    // the authoritative JS time. Real discontinuities (seeks) still snap immediately.
    private var renderBaseTimeMs: Double = 0.0
    private var renderBaseNanos: Long = System.nanoTime()
    private var hasTimeBase: Boolean = false
    private var isPlaying: Boolean = false

    private val seekBackThresholdMs = 300.0   // backward jump beyond this = real seek → snap
    private val seekFwdThresholdMs = 400.0     // forward jump beyond this = real seek → snap
    private val timeCorrectionFactor = 0.2     // fraction of drift absorbed per update

    // --- Scrolling ---
    private val scrollDampingDefault = 0.08f
    private val scrollDampingLineByLine = 0.115f

    // --- Animator ---
    private var animator: LyricsAnimator? = null
    private var lastEmittedLineIndex = -1

    // --- Event dispatchers (Expo Modules pattern) ---
    private val onSeek by EventDispatcher<Map<String, Any>>()
    // Native containers can own this view without registering a second Expo event target.
    var nativeSeekListener: ((Double) -> Unit)? = null

    // --- Feather width for liquid effect ---
    private val FEATHER_PX: Float
    private val LEADING_GLOW_WIDTH_PX: Float
    private val scrollAnchorRatio = 0.38f
    private val hierarchyTransitionWindowMs = 700f
    private val backgroundRevealDurationMs = 450f
    private val backgroundFadeOutDurationMs = 420f
    private val fireTrailFadeOutDurationMs = 520f

    init {
        density = resources.displayMetrics.density
        marginLeft = 42f * density
        marginRight = 42f * density
        fadeHeight = 180f * density
        FEATHER_PX = 22f * density // Wider feather for organic liquid fill
        LEADING_GLOW_WIDTH_PX = 24f * density

        basePaint.color = inactiveColor
        highlightPaint.color = activeColor
        backgroundBasePaint.color = inactiveColor
        backgroundHighlightPaint.color = activeColor
        applyMonochromeTypography()
        applyReadablePalette()

        setBackgroundColor(Color.TRANSPARENT)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // --- Public setters (called from JS via props) ---

    // --- Settings ---
    private var isLineByLine = false
    private var enableSpectralParticles = true
    private var displayMode = "none"
    private var motionProfile = MotionProfile.COSMIC
    private var profileRenderer: MotionProfileRenderer = CosmicProfileRenderer()
    private val suspendedParticles = Array(MAX_SPECTRAL_PARTICLES) { SuspendedParticle() }
    private val particleEmissionBuckets = mutableMapOf<Long, Long>()
    private val retainedProfileAccents = Array(MAX_RETAINED_PROFILE_ACCENTS) { RetainedProfileAccent() }
    private val retainedAccentEmissionBuckets = mutableMapOf<Long, Long>()
    private val particleSystem = KaraokeParticleSystem(suspendedParticles, particleEmissionBuckets)
    private val retainedAccents = KaraokeRetainedAccents(retainedProfileAccents, retainedAccentEmissionBuckets)

    /** Side insets and edge-fade depth in dp, for a host whose chrome sets the grid. */
    fun setContentInsets(leftDp: Float, rightDp: Float, fadeDp: Float) {
        val left = leftDp * density
        val right = rightDp * density
        val fade = fadeDp * density
        if (left == marginLeft && right == marginRight && fade == fadeHeight) return
        marginLeft = left
        marginRight = right
        fadeHeight = fade
        buildFadeShaders(edgeFadeStrength)
        if (width > 0) precomputePositions()
        invalidate()
    }

    fun setIsLineByLine(isLineByLine: Boolean) {
        if (this.isLineByLine == isLineByLine) return
        beginMorph(KaraokeMorph.TYPEFACE)
        this.isLineByLine = isLineByLine
        // Stanza grouping changes the vertical rhythm, so positions must be laid out again.
        precomputePositions()
        invalidate()
    }

    fun setDisplayMode(mode: String?) {
        val newMode = mode?.trim()?.lowercase() ?: "none"
        if (displayMode == newMode) return
        displayMode = newMode
        precomputePositions()
        invalidate()
    }

    /** The playing song's title and artist; a person's translation on Genius beats a machine's. */
    fun setTranslationSong(title: String?, artist: String?) {
        val next = if (title.isNullOrBlank() || artist.isNullOrBlank()) null else LyricsSong(title.trim(), artist.trim())
        if (translationSong == next) return
        val first = translationSong == null
        translationSong = next
        // A new song's lyrics arrive after its title and request their own translation; only the
        // first identity has to retry lyrics that were already up without one.
        if (first && next != null && translationTarget != null && lines.isNotEmpty()) requestMachineTranslations()
    }

    /** Shows each line's translation in [target] (a language code), or hides them for null. */
    fun setTranslationTarget(target: String?) {
        val next = target?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (translationTarget == next) return
        beginMorph(KaraokeMorph.TRANSLATION)
        translationTarget = next
        val romanize = displayMode == "romanize" || displayMode == "both"
        displayMode = when {
            next != null && romanize -> "both"
            next != null -> "translate"
            romanize -> "romanize"
            else -> "none"
        }
        requestMachineTranslations()
        precomputePositions()
        invalidate()
    }

    private fun requestMachineTranslations() {
        for ((index, line) in lines.withIndex()) line.translatedText = sourceTranslations.getOrNull(index)
        val target = translationTarget
        if (target == null) { machineTranslator.cancel(); translationStatus = ""; return }
        val missing = lines.indices.filter { lines[it].translatedText == null && !lines[it].isGap && lines[it].words.isNotEmpty() }
        if (missing.isEmpty()) { translationStatus = if (lines.isEmpty()) "" else "ready:"; return }
        translationStatus = "loading"
        val texts = missing.map { index ->
            val words = lines[index].words
            buildString {
                words.forEachIndexed { i, word ->
                    if (LyricsVisualWords.shouldInsertSpacing(words.getOrNull(i - 1), word)) append(' ')
                    append(word.text)
                }
            }
        }
        val requested = lines
        val fallback = if (target.startsWith("en")) "es" else "en"
        machineTranslator.translate("$lyricsSignature:${texts.hashCode()}", texts, target, fallback, translationSong) { result ->
            if (lines !== requested || translationTarget != target) return@translate
            translationStatus = when {
                result == null -> "failed"
                result.language == null -> "none"
                else -> "ready:${result.language}"
            }
            if (result == null) return@translate
            // Late translations unfold under their lines instead of shoving the page.
            beginMorph(KaraokeMorph.TRANSLATION)
            missing.forEachIndexed { i, index -> result.lines.getOrNull(i)?.let { lines[index].translatedText = it } }
            precomputePositions()
            invalidate()
        }
    }

    fun setEnableSpectralParticles(enabled: Boolean) {
        enableSpectralParticles = enabled
        if (!enabled) {
            clearSpectralParticles()
        }
        invalidate()
    }

    fun setMotionProfile(profileName: String?) {
        val resolved = MotionProfile.from(profileName)
        if (resolved == motionProfile) return
        beginMorph(KaraokeMorph.STYLE)
        motionProfile = resolved
        profileRenderer = when (resolved) {
            MotionProfile.FIRE -> FireProfileRenderer()
            MotionProfile.VELVET -> VelvetProfileRenderer()
            MotionProfile.PULSE -> PulseProfileRenderer()
            MotionProfile.AMBIENT -> AmbientProfileRenderer()
            MotionProfile.COSMIC -> CosmicProfileRenderer()
        }
        clearSpectralParticles()
        invalidate()
    }

    private fun getScrollDamping(): Float {
        return if (isLineByLine) scrollDampingLineByLine else scrollDampingDefault
    }

    fun setFontSize(_size: Float) {
        applyMonochromeTypography()
        precomputePositions()
        invalidate()
    }

    fun setLyricsFont(fontName: String?) {
        val resolved = LyricsTypography.from(fontName)
        if (resolved == lyricsTypography) return
        beginMorph(KaraokeMorph.TYPEFACE)
        lyricsTypography = resolved
        lyricsTypeface = createLyricsTypeface(resolved)
        applyMonochromeTypography()
        precomputePositions()
        requestLayout()
        invalidate()
    }

    private fun createLyricsTypeface(typography: LyricsTypography): Typeface {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Typeface.Builder(context.assets, typography.assetPath)
                    .setWeight(typography.weight)
                    .setItalic(false)
                    .setFontVariationSettings(typography.variationSettings)
                    .build()
            } else {
                Typeface.create(Typeface.createFromAsset(context.assets, typography.assetPath), Typeface.BOLD)
            }
        } catch (_: Throwable) {
            Typeface.create(typography.fallbackFamily, Typeface.BOLD)
        }
    }

    private fun resolveMonochromeFontSizePx(viewWidthPx: Int = width): Float {
        val widthDp = if (viewWidthPx > 0 && density > 0f) {
            viewWidthPx / density
        } else {
            360f
        }
        return ((widthDp * MONOCHROME_FONT_SIZE_VW)
            .coerceIn(MONOCHROME_FONT_SIZE_MIN_DP, MONOCHROME_FONT_SIZE_MAX_DP) * density
            * lyricsTypography.fontScale)
    }

    private fun applyMonochromeTypography(viewWidthPx: Int = width) {
        fontSize = resolveMonochromeFontSizePx(viewWidthPx)
        lineHeight = fontSize * lyricsTypography.lineHeight
        lineSpacing = MONOCHROME_PADDING_LINE_DP * density
        backgroundFontSize = fontSize * MONOCHROME_SUBTEXT_SCALE
        backgroundLineHeight = backgroundFontSize * 1.15f
        backgroundGap = fontSize * 0.3f

        listOf(basePaint, highlightPaint).forEach { paint ->
            paint.typeface = lyricsTypeface
            paint.textSize = fontSize
            paint.letterSpacing = lyricsTypography.letterSpacingEm
        }
        listOf(backgroundBasePaint, backgroundHighlightPaint).forEach { paint ->
            paint.typeface = lyricsTypeface
            paint.textSize = backgroundFontSize
            paint.letterSpacing = lyricsTypography.letterSpacingEm
        }

        spaceWidth = basePaint.measureText(" ")
        backgroundSpaceWidth = backgroundBasePaint.measureText(" ")
    }

    fun setActiveColor(color: Int) {
        activeColor = color
        applyReadablePalette()
        invalidate()
    }

    fun setInactiveColor(color: Int) {
        inactiveColor = color
        applyReadablePalette()
        invalidate()
    }

    fun setGlowColor(color: Int) {
        glowColor = color
        applyReadablePalette()
        invalidate()
    }

    fun setPlayerBackgroundColor(color: Int) {
        backgroundColor = color
        applyReadablePalette()
        invalidate()
    }

    fun setEnableAmbientBackground(enabled: Boolean) {
        enableAmbientBackground = enabled
        invalidate()
    }

    fun setAudioSessionId(sessionId: Int) {
        if (sessionId == audioSessionId) return
        audioSessionId = sessionId
        updateSpectrumCaptureState()
    }

    fun setEnableBottomSpectrum(enabled: Boolean) {
        if (enabled == enableBottomSpectrum) return
        enableBottomSpectrum = enabled
        updateSpectrumCaptureState()
        invalidate()
    }

    private fun updateSpectrumCaptureState() {
        if (enableBottomSpectrum && renderingActive && isAttachedToWindow) {
            // Prefer an explicit session id from JS; otherwise read the ExoPlayer
            // session id that the track-player MusicService persisted to prefs so we
            // capture the player's OWN session (no RECORD_AUDIO prompt). Falling back
            // to 0 would capture the global output mix (requires the mic permission).
            val resolved = if (audioSessionId > 0) audioSessionId else readExoAudioSessionId()
            spectrumCapture.attach(resolved.coerceAtLeast(0))
            if (isPlaying) spectrumCapture.start() else spectrumCapture.stop()
        } else {
            spectrumCapture.release()
        }
    }

    private fun readExoAudioSessionId(): Int {
        return try {
            context.getSharedPreferences("staysound_audio", Context.MODE_PRIVATE)
                .getInt("exo_audio_session_id", 0)
        } catch (_: Throwable) {
            0
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyMonochromeTypography(w)
        buildFadeShaders(edgeFadeStrength)
        precomputePositions()
    }

    /**
     * Multi-stop DST_IN mask gradient for a premium cinematic edge fade.
     *
     * [strength] scales how much the top/bottom edges are eaten away:
     *  - 1f → full fade (top/bottom fully transparent, the default cinematic look).
     *  - 0f → no fade at all (the gradient becomes solid black, so DST_IN keeps every
     *         pixel and the lyrics are fully visible to the screen edges).
     * Interpolating the per-stop alpha lets the fade dissolve smoothly while scrolling.
     */
    private fun buildFadeShaders(strength: Float) {
        val s = strength.coerceIn(0f, 1f)
        val inv = 1f - s
        // Edge stop: TRANSPARENT at full strength → BLACK as the fade dissolves.
        val edgeAlpha = (255f * inv).toInt().coerceIn(0, 255)
        // Mid stop: argb(80) at full strength → BLACK as the fade dissolves.
        val midAlpha = (80f + (255f - 80f) * inv).toInt().coerceIn(0, 255)
        fadeShaderTop = LinearGradient(
            0f, 0f, 0f, fadeHeight,
            intArrayOf(Color.argb(edgeAlpha, 0, 0, 0), Color.argb(midAlpha, 0, 0, 0), Color.BLACK),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        fadeShaderBottom = LinearGradient(
            0f, 0f, 0f, fadeHeight,
            intArrayOf(Color.BLACK, Color.argb(midAlpha, 0, 0, 0), Color.argb(edgeAlpha, 0, 0, 0)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        builtFadeStrength = s
    }

    fun setLyrics(lyricsData: List<Map<String, Any>>) {
        val parsedLines = lyricsParser.parse(lyricsData)
        val retimedLines = LyricsRetimer.retime(parsedLines)
        val nextLines = LyricsGapGenerator.generateGaps(retimedLines)
        val nextSignature = buildLyricsSignature(nextLines)
        val shouldTransitionLyrics =
            lines.isNotEmpty() &&
                nextLines.isNotEmpty() &&
                nextSignature.isNotEmpty() &&
                nextSignature != lyricsSignature &&
                width > 0 &&
                height > 0

        if (shouldTransitionLyrics) {
            outgoingLines = lines
            outgoingLookupTable = lookupTable
            outgoingScrollY = touchController.scrollY
            lyricsTransitionStartNanos = System.nanoTime()
        } else if (nextSignature != lyricsSignature) {
            outgoingLines = null
            outgoingLookupTable = null
            lyricsTransitionStartNanos = 0L
        }

        lines = nextLines
        lyricsSignature = nextSignature
        sourceTranslations = nextLines.map { it.translatedText }
        requestMachineTranslations()
        firstLineStartMs = lines.firstOrNull()?.startMs ?: 0L
        lookupTable = if (lines.isNotEmpty()) LyricsLookupTable(lines) else null
        lastEmittedLineIndex = -1
        clearSpectralParticles()
        precomputePositions()
        startAnimator()
        invalidate()
    }

    /** Drives the words from a progress-bar drag: they fill or empty and scroll with the thumb. */
    fun scrubTo(timeMs: Long) {
        if (scrubTimeMs == null) {
            touchController.cancelManualScroll()
            clearSpectralParticles()
        }
        scrubTimeMs = timeMs.coerceAtLeast(0L)
        scrubHoldUntilNanos = 0L
        invalidate()
    }

    /**
     * Ends a drag. A committed one keeps the released spot until the player reports the seek
     * landing; a cancelled one hands the words straight back to the playback clock.
     */
    fun endScrub(committed: Boolean) {
        val released = scrubTimeMs ?: return
        scrubTimeMs = null
        if (committed) {
            val now = System.nanoTime()
            scrubHoldUntilNanos = now + SCRUB_HOLD_NS
            renderBaseTimeMs = released.toDouble()
            renderBaseNanos = now
            hasTimeBase = true
        }
        invalidate()
    }

    fun updateTime(timeMs: Long) {
        val now = System.nanoTime()
        if (scrubTimeMs != null) return
        if (scrubHoldUntilNanos != 0L) {
            // Until the seek lands the player still reports where it was; those samples would yank the words back.
            if (now < scrubHoldUntilNanos && Math.abs(timeMs - liveTimeMs()) > SCRUB_LANDING_MS) return
            scrubHoldUntilNanos = 0L
            renderBaseTimeMs = timeMs.toDouble()
            renderBaseNanos = now
            return
        }
        if (!hasTimeBase || !isPlaying) {
            // First sample, or paused → authoritative time is exact; anchor directly.
            renderBaseTimeMs = timeMs.toDouble()
            renderBaseNanos = now
            hasTimeBase = true
            return
        }

        val predicted = renderBaseTimeMs + (now - renderBaseNanos) / 1_000_000.0
        val error = timeMs - predicted
        renderBaseTimeMs = if (error < -seekBackThresholdMs || error > seekFwdThresholdMs) {
            timeMs.toDouble() // seek / large discontinuity → snap
        } else {
            predicted + error * timeCorrectionFactor // absorb small drift smoothly
        }
        renderBaseNanos = now
    }

    fun setIsPlaying(isPlaying: Boolean) {
        if (isPlaying != this.isPlaying && hasTimeBase) {
            if (isPlaying) {
                // Resuming: re-anchor so wall-clock time spent paused isn't counted.
                renderBaseNanos = System.nanoTime()
            } else {
                // Pausing: freeze the clock at the current interpolated value.
                renderBaseTimeMs = liveTimeMs()
                renderBaseNanos = System.nanoTime()
            }
        }
        this.isPlaying = isPlaying
        updateSpectrumCaptureState()
    }

    fun setSeekOnTapEnabled(enabled: Boolean) {
        touchController.setSeekOnTapEnabled(enabled)
    }

    fun setIntroTitle(value: String?) {
        introTitle = value?.trim().orEmpty()
        invalidate()
    }

    fun setIntroSubtitle(value: String?) {
        introSubtitle = value?.trim().orEmpty()
        invalidate()
    }

    private fun liveTimeMs(): Double {
        scrubTimeMs?.let { return it.toDouble() }
        if (!hasTimeBase) return 0.0
        if (!isPlaying) return renderBaseTimeMs
        return renderBaseTimeMs + (System.nanoTime() - renderBaseNanos) / 1_000_000.0
    }

    private var renderingActive = true
    /** Native hosts can retain parsed lyrics while suspending a hidden scene. */
    fun setRenderingActive(value: Boolean) {
        if (renderingActive == value) return
        renderingActive = value
        if (value && isAttachedToWindow && lines.isNotEmpty()) startAnimator()
        else { animator?.stop(); animator = null }
        updateSpectrumCaptureState()
    }

    private fun startAnimator() {
        if (!renderingActive || !isAttachedToWindow) return
        animator?.stop()
        animator = LyricsAnimator {
            lines.firstOrNull()?.let { first ->
                val last = lines.last()
                val anchor = height * scrollAnchorRatio
                touchController.setScrollBounds(
                    min = -(last.y + last.focusCenterYOffset) + anchor,
                    max = -(first.y + first.focusCenterYOffset) + anchor,
                )
            }
            touchController.onFrame(System.nanoTime())
            val diff = touchController.targetScrollY - touchController.scrollY
            val damping = getScrollDamping()
            if (Math.abs(diff) > 0.01f) {
                touchController.scrollY += diff * damping
            } else {
                touchController.scrollY = touchController.targetScrollY
            }

            // Dissolve the edge fades while browsing, ease them back when auto-scroll resumes.
            val fadeTarget = if (touchController.isManualScrolling) 0f else 1f
            if (edgeFadeStrength != fadeTarget) {
                edgeFadeStrength += (fadeTarget - edgeFadeStrength) * 0.12f
                if (Math.abs(edgeFadeStrength - fadeTarget) < 0.004f) edgeFadeStrength = fadeTarget
            }
            val browseTarget = 1f - fadeTarget
            if (browseFocus != browseTarget) {
                browseFocus += (browseTarget - browseFocus) * 0.14f
                if (Math.abs(browseFocus - browseTarget) < 0.004f) browseFocus = browseTarget
            }

            invalidate()
        }.also { it.start() }
    }

    // ========================================================================
    // TOUCH HANDLING: Tap-to-seek + Manual scroll
    // ========================================================================

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touchController.dispatchTouchEvent(event, parent)
        return onTouchEvent(event) || super.dispatchTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = touchController.onTouchEvent(
            event = event,
            parent = parent,
            lines = lines,
            layout = KaraokeTouchLayout(
                marginLeft = marginLeft,
                lineHeight = lineHeight,
                backgroundLineHeight = backgroundLineHeight,
                density = density,
            ),
            invalidate = ::invalidate,
            onSeek = { timeMs ->
                val listener = nativeSeekListener
                if (listener != null) listener(timeMs.toDouble()) else onSeek(mapOf("timeMs" to timeMs))
            },
        )
        return handled || super.onTouchEvent(event)
    }

    // ========================================================================
    // DRAWING
    // ========================================================================

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawComposite(canvas)
    }

    /** Freezes what is on screen, so the change that follows can dissolve out of it. */
    private fun beginMorph(kind: KaraokeMorph) {
        if (width <= 0 || height <= 0 || lines.isEmpty() || !renderingActive || !isAttachedToWindow) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isHardwareAccelerated) {
            // A fresh node each time: one caught mid-dissolve still draws the node before it.
            val node = RenderNode("karaoke-morph")
            node.setPosition(0, 0, width, height)
            val recording = node.beginRecording(width, height)
            capturingMorph = true
            try { drawComposite(recording) } finally { capturingMorph = false; node.endRecording() }
            morphSnapshot = node
        }
        morph = kind
        morphStartNanos = System.nanoTime()
        snapScrollPending = true
        invalidate()
    }

    private fun endMorph() {
        morph = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) (morphSnapshot as? RenderNode)?.discardDisplayList()
        morphSnapshot = null
    }

    private fun drawComposite(canvas: Canvas) {
        val kind = morph
        val t = if (kind == null) 1f
            else ((System.nanoTime() - morphStartNanos) / 1_000_000f / kind.durationMs).coerceIn(0f, 1f)
        if (kind == null || t >= 1f) {
            if (kind != null && !capturingMorph) endMorph()
            drawScene(canvas)
            return
        }
        val snapshot = morphSnapshot
        val drawsSnapshot = snapshot != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.isHardwareAccelerated
        if (drawsSnapshot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val node = snapshot as RenderNode
            val leaving = kind.outgoing(t)
            node.alpha = 1f - leaving
            val save = canvas.save()
            canvas.translate(0f, -kind.outgoingRiseDp * density * leaving)
            canvas.drawRenderNode(node)
            canvas.restoreToCount(save)
        }
        // Without the frozen frame the words only dip, never vanish.
        val entering = kind.incoming(t).let { if (drawsSnapshot) it else 0.45f + it * 0.55f }
        val save = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (entering * 255f).toInt().coerceIn(0, 255))
        canvas.translate(0f, kind.incomingRiseDp * density * (1f - entering))
        drawScene(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawScene(canvas: Canvas) {
        if (lines.isEmpty() && outgoingLines.isNullOrEmpty()) return

        val exactTimeMs = liveTimeMs()
        val currentTimeMs = exactTimeMs.toLong()
        val activeLineIndex = lookupTable?.getLineIndexAt(currentTimeMs) ?: -1
        val transitionProgress = getLyricsTransitionProgress()

        // Update auto-scroll target (only if not manually scrolling)
        if (!touchController.isManualScrolling) {
            if (activeLineIndex >= 0 && activeLineIndex < lines.size) {
                val activeLine = lines[activeLineIndex]
                touchController.targetScrollY = stanzaScrollTarget(activeLineIndex, currentTimeMs)
                    ?: (-(activeLine.y + activeLine.focusCenterYOffset) + height * scrollAnchorRatio)
                if (snapScrollPending) touchController.scrollY = touchController.targetScrollY
                emitLineChangeIfNeeded(activeLineIndex)
            }
        }

        if (!capturingMorph) snapScrollPending = false

        // Background radial animation intentionally disabled.

        // Main drawing layer (for edge fades)
        val saveCount = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)

        val oldLines = outgoingLines
        if (oldLines != null && transitionProgress < 1f) {
            val oldActiveLineIndex = outgoingLookupTable?.getLineIndexAt(currentTimeMs) ?: -1
            drawLyricsLayer(
                canvas = canvas,
                layerLines = oldLines,
                activeLineIndex = oldActiveLineIndex,
                currentTimeMs = currentTimeMs,
                exactTimeMs = exactTimeMs,
                layerScrollY = outgoingScrollY - 10f * density * transitionProgress,
                alpha = ((1f - transitionProgress) * 255f).toInt().coerceIn(0, 255),
                includeAccents = false,
            )
            drawLyricsLayer(
                canvas = canvas,
                layerLines = lines,
                activeLineIndex = activeLineIndex,
                currentTimeMs = currentTimeMs,
                exactTimeMs = exactTimeMs,
                layerScrollY = touchController.scrollY + 14f * density * (1f - transitionProgress),
                alpha = (transitionProgress * 255f).toInt().coerceIn(0, 255),
                includeAccents = true,
            )
        } else {
            outgoingLines = null
            outgoingLookupTable = null
            drawLyricsLayer(
                canvas = canvas,
                layerLines = lines,
                activeLineIndex = activeLineIndex,
                currentTimeMs = currentTimeMs,
                exactTimeMs = exactTimeMs,
                layerScrollY = touchController.scrollY,
                alpha = 255,
                includeAccents = true,
            )
        }

        introRenderer.draw(
            canvas = canvas,
            currentTimeMs = currentTimeMs,
            state = KaraokeIntroState(
                title = introTitle,
                subtitle = introSubtitle,
                firstLineStartMs = firstLineStartMs,
                activeColor = activeColor,
            ),
            layout = KaraokeIntroLayout(
                width = width,
                height = height,
                density = density,
            ),
        )
        drawFades(canvas)
        canvas.restoreToCount(saveCount)

        // Bottom spectrum is drawn on the raw view canvas (outside the lyrics fade
        // layer) so the live audio "aurora ridge" sits cleanly along the bottom edge.
        if (enableBottomSpectrum && renderingActive && isAttachedToWindow) {
            spectrumRenderer.draw(
                canvas = canvas,
                bands = spectrumCapture.snapshot(),
                width = width,
                height = height,
                currentTimeMs = currentTimeMs,
                isPlaying = isPlaying,
                alphaScale = 1f,
            )
        }
    }

    private fun drawLyricsLayer(
        canvas: Canvas,
        layerLines: List<LyricLine>,
        activeLineIndex: Int,
        currentTimeMs: Long,
        exactTimeMs: Double,
        layerScrollY: Float,
        alpha: Int,
        includeAccents: Boolean,
    ) {
        if (layerLines.isEmpty() || alpha <= 0) return

        val layerSave = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha)
        canvas.translate(0f, layerScrollY)
        if (includeAccents) {
            // Keep retained accents under text so they don't compete with lyrics readability.
            retainedAccents.drawRetainedProfileAccents(
                canvas = canvas,
                currentTimeMs = currentTimeMs,
                enableSpectralParticles = enableSpectralParticles && scrubTimeMs == null,
                density = density,
                particlePaint = particlePaint,
            )
        }
        // Stanza grouping describes the current lyrics only, not an outgoing layer.
        val stanzaMode = isLineByLine && layerLines === lines && !stanzas.isEmpty
        val currentStanza = if (stanzaMode) stanzas.currentStanza(currentTimeMs) else -1
        for (index in layerLines.indices) {
            val line = layerLines[index]
            val screenY = line.y + layerScrollY
            if (screenY < -line.totalHeight * 2f || screenY > height + line.totalHeight * 2f) continue
            val stanza = if (stanzaMode && stanzas.stanzaOf[index] >= 0) stanzas.frame(index, currentTimeMs, currentStanza, stanzaFrame) else null
            lineRenderer.drawLine(
                canvas = canvas,
                line = line,
                lineIndex = index,
                activeLineIndex = activeLineIndex,
                currentTimeMs = currentTimeMs,
                exactTimeMs = exactTimeMs,
                config = KaraokeLineRenderConfig(
                    density = density,
                    marginLeft = marginLeft,
                    marginRight = marginRight,
                    viewWidth = width.toFloat(),
                    browseFocus = browseFocus,
                    lineHeight = lineHeight,
                    backgroundLineHeight = backgroundLineHeight,
                    hierarchyTransitionWindowMs = hierarchyTransitionWindowMs,
                    backgroundRevealDurationMs = backgroundRevealDurationMs,
                    backgroundFadeOutDurationMs = backgroundFadeOutDurationMs,
                    featherPx = FEATHER_PX,
                    foregroundLiftRatio = lyricsTypography.foregroundLiftRatio,
                    backgroundLiftRatio = lyricsTypography.backgroundLiftRatio,
                    isLineByLine = isLineByLine,
                    basePaint = basePaint,
                    highlightPaint = highlightPaint,
                    backgroundBasePaint = backgroundBasePaint,
                    backgroundHighlightPaint = backgroundHighlightPaint,
                    displayMode = displayMode,
                ),
                callbacks = lineRenderCallbacks,
                stanza = stanza,
            )
        }
        if (includeAccents) {
            particleSystem.drawSuspendedSpectralParticles(
                canvas = canvas,
                currentTimeMs = currentTimeMs,
                enableSpectralParticles = enableSpectralParticles && scrubTimeMs == null,
                particlePaint = particlePaint,
            )
        }
        canvas.restoreToCount(layerSave)
    }

    private fun getLyricsTransitionProgress(): Float {
        if (outgoingLines == null || lyricsTransitionStartNanos <= 0L) return 1f

        val elapsed = (System.nanoTime() - lyricsTransitionStartNanos).coerceAtLeast(0L)
        val raw = (elapsed.toFloat() / lyricsTransitionDurationNanos.toFloat()).coerceIn(0f, 1f)
        if (raw >= 1f) {
            outgoingLines = null
            outgoingLookupTable = null
            lyricsTransitionStartNanos = 0L
            return 1f
        }
        return smootherStep(raw)
    }

    private fun buildLyricsSignature(value: List<LyricLine>): String {
        if (value.isEmpty()) return ""

        val first = value.first()
        val last = value.last()
        val wordCount = value.sumOf { it.words.size + it.backgroundWords.size }
        return "${value.size}:${wordCount}:${first.startMs}:${first.endMs}:${last.startMs}:${last.endMs}"
    }



    private fun smootherStep(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * t * (t * (t * 6f - 15f) + 10f)
    }

    private fun ellipsizeCenter(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        return value.take(maxChars - 1) + "…"
    }

    // ========================================================================
    // WORD DRAWING
    // ========================================================================

    private fun drawWord(canvas: Canvas, line: LyricLine, word: LyricWord, paint: Paint) {
        val wordX = marginLeft + word.xOffset
        val rowHeight = if (word.isBackground) backgroundLineHeight else lineHeight
        val wordY = line.y + word.yOffset + rowHeight * 0.7f
        canvas.drawText(word.text, wordX, wordY, paint)

        // Inline Romanization (Word-Synced)
        val showRomanization = displayMode == "romanize" || displayMode == "both"
        if (showRomanization && word.romanizedText != null && !word.isBackground) {
            val romPaint = Paint(paint).apply {
                textSize = backgroundFontSize
                shader = null // Clear wipe shader for transliterations
                alpha = (paint.alpha * 0.7f).toInt().coerceIn(0, 255)
            }
            LyricsTranslationManager.drawWordSyncedRomanization(
                canvas = canvas,
                word = word,
                paint = romPaint,
                line = line,
                originalRowHeight = rowHeight,
                subtextRowHeight = backgroundLineHeight,
                marginLeft = marginLeft,
                isRtl = false
            )
        }
    }

    private fun drawSweepGlowForWords(
        canvas: Canvas,
        line: LyricLine,
        words: List<LyricWord>,
        sweepX: Float,
        glowProgress: Float,
        paint: Paint,
        rowHeight: Float,
        translateY: Float,
        currentTimeMs: Long,
    ) {
        if (words.isEmpty() || glowProgress <= 0f) return
        val preset = motionProfile.preset

        val firstWord = words.first()
        val lastWord = words.last()
        val wordLeft = marginLeft + firstWord.xOffset
        val profileGlowWidth = LEADING_GLOW_WIDTH_PX * preset.glowWidthScale
        val wordRight = marginLeft + lastWord.xOffset + lastWord.width
        if (sweepX <= wordLeft || sweepX >= wordRight + profileGlowWidth) return

        val wordTop = line.y + words.minOf { it.yOffset }
        val wordBottom = line.y + words.maxOf { it.yOffset } + rowHeight
        val glowAlpha = ((preset.glowAlphaBase + preset.glowAlphaRange * glowProgress) * preset.glowAlphaMultiplier)
            .toInt()
            .coerceIn(0, preset.glowAlphaClamp)
        val glowRadius = rowHeight * (preset.glowRadiusBase + preset.glowRadiusRange * glowProgress)
        val glowBandStart = sweepX - profileGlowWidth * preset.glowBandStartScale
        val glowBandEnd = sweepX + profileGlowWidth * preset.glowBandEndScale
        val glowFadeWidth = profileGlowWidth * preset.glowFadeScale
        val originalAlpha = paint.alpha
        val glowCoreAlpha = (glowAlpha * 0.78f).toInt().coerceIn(72, 178)
        val profileGlowColor = getProfileGlowColor(motionProfile, glowColor)
        val baseGlowRadius = glowRadius * 0.58f

        // Core first: keep letterforms bright/defined inside the glow band
        paint.alpha = glowCoreAlpha
        paint.setShadowLayer(
            baseGlowRadius,
            0f,
            0f,
            Color.argb(
                (glowAlpha * 0.52f).toInt().coerceIn(0, (preset.glowShadowClamp * 0.72f).toInt()),
                Color.red(profileGlowColor),
                Color.green(profileGlowColor),
                Color.blue(profileGlowColor)
            )
        )

        canvas.saveLayer(
            glowBandStart - glowFadeWidth,
            wordTop - rowHeight,
            glowBandEnd + glowFadeWidth,
            wordBottom + rowHeight,
            null
        )
        canvas.translate(0f, translateY)
        for (word in words) {
            drawWord(canvas, line, word, paint)
        }
        canvas.translate(0f, -translateY)

        val glowMaskShader = LinearGradient(
            glowBandStart - glowFadeWidth,
            0f,
            glowBandEnd + glowFadeWidth,
            0f,
            intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
            getProfileGlowStops(motionProfile),
            Shader.TileMode.CLAMP,
        )
        sweepMaskPaint.shader = glowMaskShader
        canvas.drawRect(
            glowBandStart - glowFadeWidth,
            wordTop - rowHeight,
            glowBandEnd + glowFadeWidth,
            wordBottom + rowHeight,
            sweepMaskPaint
        )
        canvas.restore()

        paint.clearShadowLayer()
        paint.alpha = originalAlpha
    }

    private fun drawProfileAccent(
        canvas: Canvas,
        line: LyricLine,
        words: List<LyricWord>,
        sweepX: Float,
        glowProgress: Float,
        rowHeight: Float,
        translateY: Float,
        currentTimeMs: Long,
    ) {
        retainedAccents.emitRetainedProfileAccent(
            enableSpectralParticles = enableSpectralParticles && scrubTimeMs == null,
            motionProfile = motionProfile,
            currentTimeMs = currentTimeMs,
            line = line,
            words = words,
            sweepX = sweepX,
            rowHeight = rowHeight,
            translateY = translateY,
            glowProgress = glowProgress,
            density = density,
            glowColor = glowColor,
        )
        particleSystem.emitSpectralParticles(
            enableSpectralParticles = enableSpectralParticles && scrubTimeMs == null,
            motionProfile = motionProfile,
            currentTimeMs = currentTimeMs,
            line = line,
            words = words,
            sweepX = sweepX,
            glowProgress = glowProgress,
            rowHeight = rowHeight,
            translateY = translateY,
            density = density,
            glowColor = glowColor,
        )
        profileRenderer.drawAccent(
            KaraokeAccentContext(
                canvas = canvas,
                line = line,
                words = words,
                sweepX = sweepX,
                glowProgress = glowProgress,
                rowHeight = rowHeight,
                translateY = translateY,
                currentTimeMs = currentTimeMs,
                glowColor = glowColor,
                density = density,
                marginLeft = marginLeft,
                sparklePaint = sparklePaint,
                preset = motionProfile.preset,
                leadingGlowWidthPx = LEADING_GLOW_WIDTH_PX,
            )
        )
    }

    private fun calculateContinuousSweepX(rowWords: List<LyricWord>, currentTimeMs: Long): Float {
        val firstWord = rowWords.first()
        val firstWordLeft = marginLeft + firstWord.xOffset
        val lastWord = rowWords.last()
        val rowRight = marginLeft + lastWord.xOffset + lastWord.width
        val rowStart = firstWord.startMs
        val rowEnd = rowWords.maxOf { it.endMs }
        val rowDuration = (rowEnd - rowStart).coerceAtLeast(1L).toFloat()
        val rowProgress = ((currentTimeMs - rowStart).toFloat() / rowDuration).coerceIn(0f, 1f)
        val rowSweepX = firstWordLeft + (rowRight - firstWordLeft) * smootherStep(rowProgress)
        var syncedSweepX = rowSweepX

        for (index in rowWords.indices) {
            val word = rowWords[index]
            val wordLeft = marginLeft + word.xOffset
            val wordRight = wordLeft + word.width
            val wordStart = word.startMs
            val wordEnd = word.endMs

            if (currentTimeMs < wordStart) {
                if (index == 0) {
                    syncedSweepX = firstWordLeft
                    break
                }

                val previousWord = rowWords[index - 1]
                val previousRight = marginLeft + previousWord.xOffset + previousWord.width
                val gapDuration = (wordStart - previousWord.endMs).coerceAtLeast(1L).toFloat()
                val gapProgress = ((currentTimeMs - previousWord.endMs).toFloat() / gapDuration).coerceIn(0f, 1f)
                syncedSweepX = previousRight + (wordLeft - previousRight) * smootherStep(gapProgress)
                break
            }

            if (currentTimeMs <= wordEnd) {
                val duration = (wordEnd - wordStart).coerceAtLeast(1L).toFloat()
                val wordProgress = ((currentTimeMs - wordStart).toFloat() / duration).coerceIn(0f, 1f)
                syncedSweepX = wordLeft + word.width * smootherStep(wordProgress)
                break
            }

            if (index == rowWords.lastIndex) {
                syncedSweepX = wordRight
                break
            }
        }

        return (syncedSweepX * 0.68f + rowSweepX * 0.32f).coerceIn(firstWordLeft, rowRight)
    }

    private fun clearSpectralParticles() {
        particleSystem.clearSpectralParticles()
        retainedAccents.clearRetainedProfileAccents()
    }

    private fun applyReadablePalette() {
        val readableActive = ensureContrast(activeColor, backgroundColor, 4.6f)
        val readableInactive = ensureContrast(inactiveColor, backgroundColor, 2.35f)
        val softenedGlowSource = blendColors(glowColor, readableActive, 0.38f)
        val readableGlow = ensureContrast(softenedGlowSource, backgroundColor, 3.15f)

        activeColor = readableActive
        inactiveColor = readableInactive
        glowColor = readableGlow

        highlightPaint.color = readableActive
        backgroundHighlightPaint.color = readableActive
        basePaint.color = readableInactive
        backgroundBasePaint.color = readableInactive
        ambientBackgroundRenderer.setColors(readableGlow, backgroundColor)
        spectrumRenderer.setGlowColor(readableGlow)
    }


    // EDGE FADES
    // ========================================================================

    private fun drawFades(canvas: Canvas) {
        // Rebuild the gradients only when the browse-driven strength has actually moved.
        if (Math.abs(edgeFadeStrength - builtFadeStrength) > 0.01f) {
            buildFadeShaders(edgeFadeStrength)
        }
        fadeShaderTop?.let {
            fadePaint.shader = it
            canvas.drawRect(0f, 0f, width.toFloat(), fadeHeight, fadePaint)
        }
        fadeShaderBottom?.let {
            canvas.save()
            canvas.translate(0f, height - fadeHeight)
            fadePaint.shader = it
            canvas.drawRect(0f, 0f, width.toFloat(), fadeHeight, fadePaint)
            canvas.restore()
        }
    }

    // ========================================================================
    // PRE-COMPUTATION & PARSING
    // ========================================================================

    /**
     * Line-timed lyrics scroll one stanza at a time: the block is centred as a whole and only
     * moves when the next stanza is about to start. Returns null for gap rows and word-timed lyrics.
     */
    private fun stanzaScrollTarget(activeLineIndex: Int, currentTimeMs: Long): Float? {
        if (!isLineByLine || stanzas.isEmpty || lines.getOrNull(activeLineIndex)?.isGap != false) return null
        val anchor = stanzas.anchorStanza(currentTimeMs)
        val stanza = stanzas.stanzas.getOrNull(anchor) ?: return null
        val first = lines[stanza.first]
        val last = lines[stanza.last]
        val top = first.y
        val bottom = last.y + last.totalHeight
        // A stanza taller than the stage cannot be centred whole; follow the sung line instead.
        if (bottom - top > height * 0.62f) {
            val sung = lines[activeLineIndex.coerceIn(stanza.first, stanza.last)]
            return -(sung.y + sung.focusCenterYOffset) + height * scrollAnchorRatio
        }
        return -((top + bottom) * 0.5f) + height * 0.42f
    }

    private fun precomputePositions() {
        stanzas = if (isLineByLine) LyricsStanzas.build(lines) else LyricsStanzas.EMPTY
        for ((index, line) in lines.withIndex()) {
            val startsStanza = !stanzas.isEmpty && index > 0 && stanzas.stanzaOf[index] >= 0 &&
                stanzas.stanzaOf[index] != stanzas.stanzaOf[index - 1]
            line.stanzaGapBefore = if (startsStanza) lineHeight * 0.62f else 0f
        }
        lyricsLayoutEngine.layout(
            lines = lines,
            mainPaint = basePaint,
            backgroundPaint = backgroundBasePaint,
            config = LyricsLayoutConfig(
                width = width,
                marginLeft = marginLeft,
                marginRight = marginRight,
                lineHeight = lineHeight,
                lineSpacing = lineSpacing,
                spaceWidth = spaceWidth,
                backgroundLineHeight = backgroundLineHeight,
                backgroundSpaceWidth = backgroundSpaceWidth,
                backgroundGap = backgroundGap,
            ),
            displayMode = displayMode,
        )
    }

    private fun emitLineChangeIfNeeded(lineIndex: Int) {
        if (lineIndex != lastEmittedLineIndex && lineIndex >= 0) {
            lastEmittedLineIndex = lineIndex
        }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); endMorph(); animator?.stop(); animator = null; spectrumCapture.release() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (lines.isNotEmpty() && animator?.isRunning != true) startAnimator(); updateSpectrumCaptureState() }
}

/** How each kind of look change hands the words over. Times are fractions of [durationMs]. */
internal enum class KaraokeMorph(
    val durationMs: Float,
    private val outEnd: Float,
    private val inStart: Float,
    private val inEnd: Float,
    val outgoingRiseDp: Float,
    val incomingRiseDp: Float,
) {
    /** Same words in a new light: the new style is up early, the old one lingers and melts. */
    STYLE(560f, 1f, 0f, 0.6f, 0f, 0f),
    /** New letterforms: the old ones lift away first, the new settle up from just below. */
    TYPEFACE(480f, 0.6f, 0.2f, 1f, 6f, 10f),
    /** Rows open for the translation: the page rises a touch as it arrives. */
    TRANSLATION(520f, 0.55f, 0.16f, 1f, 4f, 12f);

    fun outgoing(t: Float): Float {
        val x = (t / outEnd).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    fun incoming(t: Float): Float {
        val x = ((t - inStart) / (inEnd - inStart)).coerceIn(0f, 1f)
        val inv = 1f - x
        return 1f - inv * inv * inv
    }
}
