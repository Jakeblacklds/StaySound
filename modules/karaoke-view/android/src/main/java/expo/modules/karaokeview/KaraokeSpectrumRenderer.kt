package expo.modules.karaokeview

import android.graphics.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * KaraokeSpectrumRenderer — full-screen "cinematic aurora" visualizer.
 *
 * Design philosophy (vs. the old literal bottom ribbon):
 * - NOT A SPECTRUM. The X axis no longer maps 1:1 to frequency bands. That literal
 *   mapping read as a "data chart" and killed the cinematic feel. Instead we collapse
 *   the bands into perceptual energies and let each DRIVE a distinct, generative
 *   visual. The form is its own; the audio is the soul.
 *
 *     · GRAVES (bass, lowest ~25%)  → a slow-breathing radial BLOOM + a grounding
 *       horizon glow. Spring-smoothed so it has momentum and inertia.
 *     · MEDIOS (mid, ~25–62%)       → STAGE LIGHTS. In artwork (player) mode the mid slice
 *       is split into [MID_BEAMS] sub-bands, each driving its OWN diagonal light column
 *       anchored at the top edge, that ignites/grows long with its frequency. Play a chord
 *       and several columns light up at once. In lyrics mode it stays the discreet MIST.
 *     · AGUDOS (treble, ~62–100%)   → a whisper-faint airy VEIL along the very top that
 *       gently breathes with the treble level. Deliberately subtle — no flashes, no
 *       glints — just a hint of "air" that never draws the eye.
 *
 * - READABILITY FIRST. This draws full-screen BEHIND the lyrics/controls. All alphas
 *   are conservative; a vertical reading-safe falloff keeps the text band calm.
 *
 * - SAME PERF DISCIPLINE. Zero BlurMaskFilter. Cached radial/linear shaders scaled via
 *   the canvas (GPU). A handful of drawRect / drawCircle ops per frame.
 */
internal class KaraokeSpectrumRenderer(
    private val density: Float,
    private val bandCount: Int,
) {
    /**
     * Where the composition is anchored — this flips the readability rules:
     *  · LYRICS  : bright core low (behind the transport), the upper-middle reading band
     *              is dimmed so the words stay legible. (Karaoke default.)
     *  · ARTWORK : bright core centered low behind the album cover so the glow reads as a
     *              HALO breathing out — Apple "now playing" feel. Stage lights + shimmer
     *              veil are the hero here.
     */
    enum class AnchorMode { LYRICS, ARTWORK }

    /**
     * The visual treatment for the medios+agudos in ARTWORK (player) mode — user-selectable
     * from the FullPlayer options sheet. Graves (horizon + bloom) are unaffected:
     *  · COLUMNS  : the diagonal stage-light rig (directional, energetic).
     *  · AURORA   : a domain-warped curtain field framing the bloom (ambient).
     *  · CAUSTICS : a liquid water-light web (ambient, "liquid").
     *  · WAVEFORM_ARC : a sparse mid-frequency waveform that grazes the album edge.
     * AURORA/CAUSTICS need AGSL (API 33+); on older devices they fall back to mist + veil.
     */
    enum class Theme { COLUMNS, AURORA, CAUSTICS, WAVEFORM_ARC, REFRACTION_VEIL }

    private var anchorMode = AnchorMode.LYRICS
    private var theme = Theme.AURORA
    private var focusXNorm = 0.5f
    private var focusYNorm = 0.62f
    /** Lyrics screen: the cover is a small disc in the header and the words own the room. */
    private var compact = false
    private var particleIntensity = 1f
    private var artworkDiameterPx = 0f

    // --- Perceptual energy envelopes -------------------------------------------------
    // Bass uses a light spring (position + velocity) for that weighty, inertial breath.
    private var bassDisplay = 0f
    private var bassVel = 0f
    private var midDisplay = 0f
    private var trebleDisplay = 0f
    // Shared musical envelope (after web/src/audio/dotMatrixReactor.ts): gain-normalized
    // bands, a percussive pulse and the time since the last onset. The stage and the
    // lens ride it; the dot matrix has its own calmer one below.
    private var mxBass = 0f
    private var mxMid = 0f
    private var mxTreble = 0f
    private var mxLevel = 0f
    /** Slow running peak: maps the PCM bands (0..1.8) onto the web engine's 0..1 scale. */
    private var mxGain = 0.35f
    private var mxBaseline = 0f
    private var mxPreviousOnset = 0f
    private var mxPulse = 0f
    private var mxPulseAge = 4f
    private var mxPulseStrength = 0f

    // The dot matrix listens through its own, calmer ear. The PCM bands swing from
    // nothing to full on every kick; it hears them in decibels, the way the desktop
    // analyser reports them, so a kick is a lift above the bed rather than a spike.
    private var dmHeardBass = 0f
    private var dmBass = 0f
    private var dmMid = 0f
    private var dmTreble = 0f
    private var dmLevel = 0f
    private var dmBaseline = 0f
    private var dmPreviousOnset = 0f
    private var dmOnsetHeld = 0f
    private var dmPulse = 0f
    private var dmSwell = 0f
    private var dmPulseAge = 4f
    private var dmPhase = 0f
    private var dmDriftX = 0f
    private var dmDriftY = 0f

    // Per-ray smoothed levels for the mid god-rays (one envelope per ray).
    private val midBeamDisplay = FloatArray(MID_BEAMS)
    private val stageRays = FloatArray(STAGE_RAYS)
    // Waveform ring: one smoothed level per bar of the mirrored half.
    private val ringLevels = FloatArray(RING_HALF)
    private val ringRaw = FloatArray(RING_HALF)
    private var ringGain = 0.3f
    private val ringLines = FloatArray(RING_HALF * 2 * 4)

    private var lastTimeMs = -1f

    // --- Paints ----------------------------------------------------------------------
    private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val waveformPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private var glowColor = Color.WHITE
    private var whiteGlow = Color.WHITE

    // --- Cached geometry / shaders ---------------------------------------------------
    private var cx = 0f
    private var cy = 0f
    private var bloomBaseR = 1f
    private var bloomShader: RadialGradient? = null
    private var horizonShader: LinearGradient? = null
    private var mistShader: LinearGradient? = null
    private var waveformShader: RadialGradient? = null
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var haloShader: RadialGradient? = null
    // Stage-light column: a cone narrow at the top-edge fixture, widening toward the far
    // tip. Three nested trapezoids (halo → body → hot core) drawn ADDITIVELY sum into a
    // soft bell across the width — feathered lateral edges with zero blur cost.
    private var beamShader: LinearGradient? = null     // tinted (halo + body)
    private var beamShaderHot: LinearGradient? = null   // near-white ignite core
    private var beamBaseLen = 1f
    private val beamCore = Path()
    private val beamBody = Path()
    private val beamHalo = Path()
    // Local geometry the AGSL liquid shader samples in (apex/glow half-widths).
    private var beamApexHalf = 1f
    private var beamGlowHalf = 1f
    // The soft hotspot pool where each column is born (the "fixture lens").
    private val fixturePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var fixtureShader: RadialGradient? = null
    private var fixtureBaseR = 1f
    // Premium finish detail: a crisp inner filament, the bright spine of the column.
    private val beamFilament = Path()
    // Light is additive: crossings BRIGHTEN instead of muddying.
    private val addXfer = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private var veilShader: LinearGradient? = null
    private var cachedW = -1
    private var cachedH = -1
    private var cachedColor = 0

    fun setGlowColor(color: Int) {
        glowColor = color
        // Was blendToWhite(color, 0.55f) → washed every hot core to white.
        // Now a LUMINOUS TINT of the album color: bright ignite, same hue family.
        whiteGlow = luminousTint(color, lift = 0.52f, satBoost = 0.12f)
    }

    fun setAnchorMode(mode: AnchorMode) {
        if (mode == anchorMode) return
        anchorMode = mode
        cachedW = -1 // force a geometry/shader rebuild on the next frame
    }

    fun setTheme(value: Theme) {
        theme = value
    }

    /** Vertical focus of the bright core, normalized [0,1] (e.g. the album-cover center). */
    fun setFocusY(norm: Float) {
        val v = norm.coerceIn(0.12f, 0.9f)
        if (kotlin.math.abs(v - focusYNorm) < 0.002f) return
        focusYNorm = v
        cachedW = -1
    }

    /** Horizontal centre of the cover, normalized [0,1]. */
    fun setFocusX(norm: Float) {
        val v = norm.coerceIn(0.05f, 0.95f)
        if (abs(v - focusXNorm) < 0.002f) return
        focusXNorm = v
        cachedW = -1
    }

    fun setCompact(value: Boolean) {
        if (value == compact) return
        compact = value
        cachedW = -1
    }

    fun setArtworkSize(diameterPx: Float) {
        val v = diameterPx.coerceAtLeast(0f)
        if (abs(v - artworkDiameterPx) < 1f) return
        artworkDiameterPx = v
        cachedW = -1
    }

    fun setParticleIntensity(value: Float) {
        particleIntensity = value.coerceIn(0.15f, 1.2f)
    }

    fun draw(
        canvas: Canvas,
        bands: FloatArray,
        width: Int,
        height: Int,
        currentTimeMs: Long,
        isPlaying: Boolean,
        alphaScale: Float,
    ) {
        if (width <= 0 || height <= 0 || alphaScale <= 0.01f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val alpha = alphaScale.coerceIn(0f, 1f)
        val t = currentTimeMs.toFloat()

        val dt = if (lastTimeMs < 0f) 16f else (t - lastTimeMs).coerceIn(0f, 64f)
        lastTimeMs = t

        rebuildIfNeeded(width, height)

        // --- Collapse the FFT bands into three perceptual energies -------------------
        val bass = bandAverage(bands, 0, bandCount * 25 / 100)        // lowest ~25%
        val mid = bandAverage(bands, bandCount * 25 / 100, bandCount * 62 / 100)
        val treble = bandAverage(bands, bandCount * 62 / 100, bandCount)

        // Bass → light spring (momentum). Quiet idle breath so it never looks dead.
        val idleBreath = if (!isPlaying) (0.5f + 0.5f * sin(t * 0.0011f)) * 0.06f else 0f
        val bassTarget = max(bass, idleBreath)
        // Semi-implicit spring integration (framerate independent via dt).
        bassVel += (bassTarget - bassDisplay) * BASS_STIFFNESS * dt
        bassVel *= 1f - (BASS_DAMPING * dt).coerceAtMost(0.95f)
        bassDisplay += bassVel * dt
        bassDisplay = bassDisplay.coerceIn(0f, 1.4f)

        // Mid → continuous level driving the low mist density (lyrics mode).
        // Treble → gentle easing for the subtle airy veil.
        midDisplay = ease(midDisplay, mid, dt, attack = 0.05f, release = 0.006f)
        trebleDisplay = ease(trebleDisplay, treble, dt, attack = 0.06f, release = 0.014f)

        advanceMatrix(bass, mid, treble, dt / 1000f, isPlaying)

        // --- Draw order: horizon → bloom → mids/agudos → (lyrics veil) ---------------
        // GRAVES stay the hero (horizon + bloom). In ARTWORK mode the medios+agudos are
        // one cohesive AGSL AURORA field framing that core; in LYRICS mode they remain the
        // discreet mist + airy veil.
        if (anchorMode == AnchorMode.ARTWORK && compact) {
            drawCompact(canvas, bands, w, h, t, dt, isPlaying, alpha)
        } else if (anchorMode == AnchorMode.ARTWORK) {
            when (theme) {
                Theme.WAVEFORM_ARC -> {
                    drawHorizon(canvas, w, h, alpha * 0.55f)
                    drawBloom(canvas, alpha * 0.6f)
                    drawWaveformRing(canvas, bands, t, dt, isPlaying, alpha)
                }
                Theme.REFRACTION_VEIL -> {
                    // The lens itself is a RenderEffect on the cover (KaraokeLensController).
                    // Here the light it throws: a caustic halo and the wake of each ripple.
                    drawHorizon(canvas, w, h, alpha * 0.5f)
                    drawLensWake(canvas, alpha)
                }
                Theme.COLUMNS -> {
                    drawHorizon(canvas, w, h, alpha * 0.8f)
                    if (!drawStage(canvas, bands, w, h, t, dt, alpha)) {
                        drawBloom(canvas, alpha)
                        drawStageLights(canvas, bands, w, h, t, dt, alpha)
                        drawShimmerVeil(canvas, w, h, t, alpha)
                    }
                }
                Theme.AURORA, Theme.CAUSTICS -> {
                    // Aurora is composited over the album-color Skia field in
                    // FullPlayer, so it only contributes translucent audio-led
                    // dot highlights. Caustics remains a complete standalone theme.
                    if (theme == Theme.CAUSTICS) {
                        drawHorizon(canvas, w, h, alpha)
                        drawBloom(canvas, alpha)
                    }
                    val style = if (theme == Theme.CAUSTICS) {
                        KaraokeAuroraShader.STYLE_CAUSTICS
                    } else {
                        KaraokeAuroraShader.STYLE_AURORA
                    }
                    if (!drawAurora(canvas, w, h, t, alpha, style)) {
                        // API < 33 (no AGSL): soft, column-free ambient fallback.
                        drawMist(canvas, w, h, t, alpha)
                        drawShimmerVeil(canvas, w, h, t, alpha)
                    }
                }
            }
        } else {
            drawHorizon(canvas, w, h, alpha)
            drawBloom(canvas, alpha)
            drawMist(canvas, w, h, t, alpha)
            drawShimmerVeil(canvas, w, h, t, alpha)
        }
    }

    // --- Lyrics screen: every theme shrunk onto the header disc -----------------------
    // The same four characters as the player, but the light stays on the small cover and
    // along the floor, so the reading band is left alone.
    private fun drawCompact(
        canvas: Canvas,
        bands: FloatArray,
        w: Float,
        h: Float,
        t: Float,
        dt: Float,
        isPlaying: Boolean,
        alpha: Float,
    ) {
        when (theme) {
            Theme.AURORA, Theme.CAUSTICS -> {
                val style = if (theme == Theme.CAUSTICS) KaraokeAuroraShader.STYLE_CAUSTICS else KaraokeAuroraShader.STYLE_AURORA
                // Fused blob cores are bright; behind the words they are held well back.
                if (!drawAurora(canvas, w, h, t, alpha * COMPACT_MATRIX, style)) drawCompactFallback(canvas, w, h, t, alpha)
            }
            Theme.COLUMNS -> {
                drawHorizon(canvas, w, h, alpha * COMPACT_HORIZON)
                // No floor up-lights here: they would cross the words.
                if (!drawStage(canvas, bands, w, h, t, dt, alpha * COMPACT_STAGE, floorGain = 0f)) {
                    drawCompactFallback(canvas, w, h, t, alpha)
                }
            }
            Theme.WAVEFORM_ARC -> {
                drawHorizon(canvas, w, h, alpha * COMPACT_HORIZON)
                drawWaveformRing(canvas, bands, t, dt, isPlaying, alpha)
            }
            Theme.REFRACTION_VEIL -> {
                drawHorizon(canvas, w, h, alpha * COMPACT_HORIZON)
                drawLensWake(canvas, alpha)
            }
        }
    }

    private fun drawCompactFallback(canvas: Canvas, w: Float, h: Float, t: Float, alpha: Float) {
        drawMist(canvas, w, h, t, alpha)
        drawShimmerVeil(canvas, w, h, t, alpha)
    }

    // --- Waveform: a full spectrum ring worn by the disc ------------------------------
    // The spectrum wraps the cover mirrored left/right, lows at the bottom and air at the
    // top, as fine round-capped bars. At rest every bar is a dot, so silence is a dotted ring.
    private fun drawWaveformRing(
        canvas: Canvas,
        bands: FloatArray,
        t: Float,
        dt: Float,
        isPlaying: Boolean,
        alpha: Float,
    ) {
        val coverRadius = coverRadiusPx()
        if (coverRadius <= 0f || bands.isEmpty()) return
        val dtSec = dt / 1000f
        val half = ringHalf()
        val specLo = bandCount * 0.04f
        val specSpan = bandCount * 0.94f - specLo

        // The ring keeps its own gain: the tallest bar of the last few seconds reaches the
        // top, whatever the master level, and everything else keeps its distance from it.
        var loudest = 0f
        for (i in 0 until half) {
            val position = (i + 0.5f) / half
            // Recorded music tilts steeply toward the lows; lift the top so the whole ring speaks.
            val raw = if (isPlaying) {
                sampleBands(bands, specLo + position * specSpan) * (0.7f + 1.5f * position)
            } else {
                0f
            }
            ringRaw[i] = raw
            if (raw > loudest) loudest = raw
        }
        ringGain = if (loudest > ringGain) approach(ringGain, loudest, dtSec, 0.12f) else approach(ringGain, loudest, dtSec, 5f)
        ringGain = ringGain.coerceAtLeast(0.3f)
        for (i in 0 until half) {
            val normalized = (ringRaw[i] / ringGain).coerceIn(0f, 1f)
            // Expand: quiet bins stay near the dotted ring so the peaks have somewhere to go.
            val target = Math.pow(normalized.toDouble(), 1.7).toFloat()
            val level = approach(ringLevels[i], target, dtSec, if (target > ringLevels[i]) 0.03f else 0.2f)
            ringLevels[i] = level
        }

        val base = coverRadius + ringGap()
        val dot = 0.6f * density
        val reach = ringReach()
        val breath = if (isPlaying) 1f else 0.62f + 0.18f * sin(t * 0.0011f)
        val bars = half * 2
        for (k in 0 until bars) {
            // Blur across neighbours so the bars trace one contour instead of jittering alone.
            var level = 0f
            for (tap in -2..2) {
                level += ringLevels[mirrored((k + tap + bars) % bars, half)] * CONTOUR_KERNEL[tap + 2]
            }
            val angle = ringAngle(k + 0.5f, half)
            val nx = cos(angle)
            val ny = sin(angle)
            val outer = base + dot + reach * level
            ringLines[k * 4] = cx + nx * base
            ringLines[k * 4 + 1] = cy + ny * base
            ringLines[k * 4 + 2] = cx + nx * outer
            ringLines[k * 4 + 3] = cy + ny * outer
        }

        // A wide, faint pass under a crisp one: each bar reads as a lit filament, no blur needed.
        waveformPaint.xfermode = null
        waveformPaint.style = Paint.Style.STROKE
        waveformPaint.strokeCap = Paint.Cap.ROUND
        waveformPaint.shader = waveformShader
        waveformPaint.strokeWidth = (if (compact) 3.6f else 5.4f) * density
        waveformPaint.alpha = (alpha * breath * 44f).toInt().coerceIn(0, 255)
        canvas.drawLines(ringLines, 0, bars * 4, waveformPaint)
        waveformPaint.strokeWidth = (if (compact) 1.5f else 2f) * density
        waveformPaint.alpha = (alpha * breath * 255f).toInt().coerceIn(0, 255)
        canvas.drawLines(ringLines, 0, bars * 4, waveformPaint)
        waveformPaint.shader = null
    }

    private fun mirrored(bar: Int, half: Int): Int = if (bar < half) bar else half * 2 - 1 - bar

    /** Bar 0 sits just right of six o'clock; the ring runs counter-clockwise from there. */
    private fun ringAngle(bar: Float, half: Int): Float = (PI * 0.5 - bar * PI / half).toFloat()

    // A small disc carries fewer, shorter bars so the ring stays a ring of filaments.
    private fun ringHalf(): Int = if (compact) RING_HALF_COMPACT else RING_HALF
    private fun ringGap(): Float = (if (compact) 5f else 8f) * density
    private fun ringReach(): Float = (if (compact) 13f else 23f) * density

    // --- Refraction: the light the glass throws onto the room ------------------------
    private fun drawLensWake(canvas: Canvas, alpha: Float) {
        val coverRadius = coverRadiusPx()
        val shader = haloShader
        if (coverRadius <= 0f || shader == null) return

        // Caustic halo hugging the rim; it swells with the low end.
        haloPaint.style = Paint.Style.FILL
        haloPaint.shader = shader
        haloPaint.alpha = (alpha * (110f + 110f * mxBass + 35f * mxPulse)).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, coverRadius * HALO_EXTENT, haloPaint)

        // Each ripple leaves the glass at the rim and keeps travelling as a thinning ring.
        val exit = mxPulseAge - LENS_RIPPLE_SECONDS
        if (exit <= 0f || exit >= LENS_WAKE_SECONDS || mxPulseStrength <= 0.02f) return
        val k = exit / LENS_WAKE_SECONDS
        val fade = (1f - k) * (1f - k) * mxPulseStrength
        // Around the small disc the ring travels further, as a finer line.
        val travel = if (compact) 0.85f else 0.42f
        val weight = if (compact) 0.5f else 1f
        val radius = coverRadius * (1.02f + travel * (1f - (1f - k) * (1f - k)))
        haloPaint.shader = null
        haloPaint.style = Paint.Style.STROKE
        haloPaint.color = glowColor
        haloPaint.strokeWidth = (5f + 16f * k) * weight * density
        haloPaint.alpha = (alpha * 70f * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, radius, haloPaint)
        haloPaint.color = whiteGlow
        haloPaint.strokeWidth = 1.2f * density
        haloPaint.alpha = (alpha * 190f * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, radius, haloPaint)
    }

    // --- Stage (API 33+): three volumetric fixtures aimed at the disc ------------------
    private fun drawStage(
        canvas: Canvas,
        bands: FloatArray,
        w: Float,
        h: Float,
        t: Float,
        dt: Float,
        alpha: Float,
        floorGain: Float = 1f,
    ): Boolean {
        if (!KaraokeStageShader.isAvailable) return false
        val coverRadius = coverRadiusPx()
        if (coverRadius <= 0f) return false
        val dtSec = dt / 1000f
        val norm = 1f / mxGain
        val midLo = bandCount * 0.2f
        val midSpan = bandCount * 0.52f
        for (i in 0 until STAGE_RAYS) {
            val from = (midLo + midSpan * i / STAGE_RAYS).toInt()
            val to = (midLo + midSpan * (i + 1) / STAGE_RAYS).toInt().coerceAtLeast(from + 1)
            val target = (bandAverage(bands, from, to) * norm * 1.25f).coerceIn(0f, 1f)
            stageRays[i] = approach(stageRays[i], target, dtSec, if (target > stageRays[i]) 0.06f else 0.34f)
        }
        val shader = KaraokeStageShader.get(
            width = w,
            height = h,
            timeSec = t / 1000f,
            discX = cx,
            discY = cy,
            discRadius = coverRadius,
            density = density,
            bass = mxBass,
            level = mxLevel,
            treble = (mxTreble * particleIntensity * 1.6f).coerceIn(0f, 1f),
            pulse = mxPulse,
            rays = stageRays,
            floorGain = floorGain,
            master = alpha,
            tint = glowColor,
            hot = whiteGlow,
        ) ?: return false
        auroraPaint.shader = shader
        auroraPaint.alpha = 255
        auroraPaint.xfermode = addXfer
        canvas.drawRect(0f, 0f, w, h, auroraPaint)
        auroraPaint.xfermode = null
        auroraPaint.shader = null
        return true
    }

    private fun coverRadiusPx(): Float = artworkDiameterPx * 0.5f

    /** Catmull-Rom sample of the analysis bands at a fractional index. */
    private fun sampleBands(bands: FloatArray, index: Float): Float {
        val last = bands.size - 1
        val i1 = index.toInt().coerceIn(0, last)
        val f = (index - i1).coerceIn(0f, 1f)
        val p0 = bands[(i1 - 1).coerceAtLeast(0)]
        val p1 = bands[i1]
        val p2 = bands[(i1 + 1).coerceAtMost(last)]
        val p3 = bands[(i1 + 2).coerceAtMost(last)]
        val value = 0.5f * (2f * p1 + (p2 - p0) * f +
            (2f * p0 - 5f * p1 + 4f * p2 - p3) * f * f +
            (3f * p1 - p0 - 3f * p2 + p3) * f * f * f)
        return value.coerceAtLeast(0f)
    }

    /**
     * The beat the lens rides: seconds since the last onset, that onset's strength,
     * and the smoothed bass and loudness (all 0..1 after automatic gain).
     */
    fun readBeat(out: FloatArray) {
        out[0] = mxPulseAge
        out[1] = mxPulseStrength
        out[2] = mxBass
        out[3] = mxLevel
    }

    // --- Horizon: a soft grounding glow rising from the bottom edge -------------------
    private fun drawHorizon(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val shader = horizonShader ?: return
        horizonPaint.shader = shader
        val e = bassDisplay.coerceIn(0f, 1f)
        // In artwork (player) mode the bottom breathing IS the hero, so give it more
        // presence than the karaoke variant.
        val artwork = anchorMode == AnchorMode.ARTWORK
        val modeFactor = if (artwork) 1.40f else 1f
        horizonPaint.alpha = (alpha * (22f + 55f * e) * modeFactor).toInt().coerceIn(0, if (artwork) 130 else 90)
        canvas.drawRect(0f, h * 0.45f, w, h, horizonPaint)
    }

    // --- Bloom: spring-driven radial core centered low on screen ----------------------
    private fun drawBloom(canvas: Canvas, alpha: Float) {
        val shader = bloomShader ?: return
        val e = bassDisplay.coerceIn(0f, 1.2f)
        val scale = 0.58f + 0.56f * e
        bloomPaint.shader = shader
        val artwork = anchorMode == AnchorMode.ARTWORK
        val boost = if (artwork) 1.55f else 1f
        bloomPaint.alpha = (alpha * (34f + 90f * e) * boost).toInt().coerceIn(0, if (artwork) 190 else 130)
        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        canvas.drawCircle(cx, cy, bloomBaseR, bloomPaint)
        canvas.restore()
    }

    // --- Mist: a formless low haze whose density gently thickens with the mids --------
    // (Lyrics/karaoke mode only — the deliberately discreet mid layer.)
    private fun drawMist(canvas: Canvas, w: Float, h: Float, t: Float, alpha: Float) {
        val shader = mistShader ?: return
        val mid = midDisplay.coerceIn(0f, 1f)
        // Slow breath + a tiny vertical bob so the haze feels alive without any shape.
        val breath = 0.5f + 0.5f * sin(t * 0.0007f)
        val bob = sin(t * 0.0005f) * h * 0.012f
        mistPaint.shader = shader
        mistPaint.alpha = (alpha * (18f + 46f * mid) * (0.7f + 0.3f * breath))
            .toInt().coerceIn(0, 80)
        canvas.save()
        canvas.translate(0f, bob)
        // Generous rect; the shader fades to transparent on all sides so there are no
        // hard edges even as the band bobs past the screen bottom.
        canvas.drawRect(0f, h * 0.40f, w, h + 40f, mistPaint)
        canvas.restore()
    }

    // --- Aurora (artwork/player mode): one ambient AGSL field for medios + agudos --------
    // Replaces the old diagonal light columns. A single domain-warped noise field paints
    // slow aurora curtains (driven by the mids) woven with a fine treble grain — formless,
    // atmospheric, and confined to the upper canopy so it FRAMES the grave bloom instead of
    // competing with it. Premultiplied additive output. Returns false when AGSL is
    // unavailable so the caller can fall back to the mist + veil.
    private fun drawAurora(canvas: Canvas, w: Float, h: Float, t: Float, alpha: Float, style: Int): Boolean {
        if (!KaraokeAuroraShader.isAvailable) return false
        val mid = midDisplay.coerceIn(0f, 1f)
        val tre = (trebleDisplay * particleIntensity).coerceIn(0f, 1f)
        val shader = KaraokeAuroraShader.get(
            width = w,
            height = h,
            timeSec = t / 1000f,
            bass = bassDisplay.coerceIn(0f, 1f),
            mid = mid,
            treble = tre,
            flowX = dmDriftX,
            flowY = dmDriftY,
            phase = dmPhase,
            level = dmLevel,
            pulse = dmPulse,
            swell = dmSwell,
            pulseAge = dmPulseAge,
            master = alpha,
            topFrac = AURORA_TOP_FRAC,
            density = density,
            // The field is measured in short sides, so a blob is as wide on a portrait
            // phone as it is tall in the desktop window it was designed in.
            fieldScale = (h / w * MATRIX_VIEW).coerceIn(1f, 3.6f),
            focusX = focusXNorm,
            focusY = focusYNorm,
            style = style,
            tintR = Color.red(glowColor) / 255f,
            tintG = Color.green(glowColor) / 255f,
            tintB = Color.blue(glowColor) / 255f,
            hotR = Color.red(whiteGlow) / 255f,
            hotG = Color.green(whiteGlow) / 255f,
            hotB = Color.blue(whiteGlow) / 255f,
        ) ?: return false
        auroraPaint.shader = shader
        auroraPaint.alpha = 255 // intensity baked into the uniforms (premultiplied)
        auroraPaint.xfermode = if (style == KaraokeAuroraShader.STYLE_DOT_MATRIX) null else addXfer
        canvas.drawRect(0f, 0f, w, h, auroraPaint)
        auroraPaint.xfermode = null
        return true
    }

    // --- Stage lights fallback: diagonal light columns for the mids -----------------------
    // The mid slice is split into MID_BEAMS sub-bands, each driving its own column anchored
    // at the top edge and rotated to a diagonal. A column ignites, grows long and brightens
    // with ITS sub-band, so a chord lights several at once. Each sways slowly like a
    // moving-head fixture.
    //
    // This is the API < 33 fallback for [drawStage]: four additive trapezoids per column
    // (halo → body → hot core → filament) and a multi-stop lens bloom at each fixture.
    private fun drawStageLights(
        canvas: Canvas,
        bands: FloatArray,
        w: Float,
        h: Float,
        t: Float,
        dt: Float,
        alpha: Float,
    ) {
        val tintShader = beamShader ?: return
        val hotShader = beamShaderHot ?: return
        val midLo = bandCount * 25 / 100
        val midHi = (bandCount * 62 / 100).coerceAtLeast(midLo + 1)
        val span = midHi - midLo
        beamPaint.xfermode = addXfer
        for (i in 0 until MID_BEAMS) {
            // Each column owns a contiguous chunk of the mid slice.
            val from = midLo + span * i / MID_BEAMS
            val to = (midLo + span * (i + 1) / MID_BEAMS).coerceAtLeast(from + 1)
            val target = bandAverage(bands, from, to)
            midBeamDisplay[i] = ease(midBeamDisplay[i], target, dt, attack = 0.06f, release = 0.010f)
            val raw = midBeamDisplay[i].coerceIn(0f, 1f)
            // Perceptual curve: light VOLUME swelling, not a meter tracking the FFT 1:1.
            val level = Math.pow(raw.toDouble(), 0.62).toFloat()

            // Origin spread evenly across the top edge.
            val ox = w * ((i + 0.5f) / MID_BEAMS)
            val pulse = 0.5f + 0.5f * sin(t * 0.0007f + i * 2f)
            // Slow moving-head sway. Hand-placed-feeling tilt: alternate side but vary the
            // magnitude per fixture so the rig never reads as a mechanical mirror.
            val sway = 3.8f * sin(t * 0.00035f + i * 1.3f)
            val baseTilt = (if (i % 2 == 0) 1f else -1f) * (12f + 7f * (0.5f + 0.5f * sin(i * 2.4f)))
            val angleDeg = baseTilt + sway
            val lengthScale = 0.66f + 1.42f * level + 0.06f * pulse * level
            val widthScale = 0.78f + 0.30f * level
            // Slow exposure drift, not a nightclub flicker.
            val flicker = 0.97f + 0.03f * sin(t * 0.004f + i * 5.3f)
            val a = alpha * (6f + 72f * level) * flicker

            canvas.save()
            canvas.translate(ox, 0f)
            canvas.rotate(angleDeg)
            canvas.scale(widthScale, lengthScale)
            // Four additive passes sum to a soft, feathered cross-section (no blur):
            // wide faint halo → tinted body → near-white core → crisp hot filament.
            beamPaint.shader = tintShader
            beamPaint.alpha = (a * 0.30f).toInt().coerceIn(0, 70)
            canvas.drawPath(beamHalo, beamPaint)
            beamPaint.alpha = (a * 0.58f).toInt().coerceIn(0, 120)
            canvas.drawPath(beamBody, beamPaint)
            beamPaint.shader = hotShader
            beamPaint.alpha = a.toInt().coerceIn(0, 165)
            canvas.drawPath(beamCore, beamPaint)
            beamPaint.alpha = (a * 0.7f).toInt().coerceIn(0, 150)
            canvas.drawPath(beamFilament, beamPaint)
            canvas.restore()

            // Fixture pool: the soft round hotspot where the column is born sells the source.
            if (level > 0.04f) {
                canvas.save()
                canvas.translate(ox, 0f)
                val pr = 0.55f + 0.9f * level
                canvas.scale(pr, pr)
                fixturePaint.xfermode = addXfer
                fixturePaint.shader = fixtureShader
                fixturePaint.alpha = (alpha * 74f * level).toInt().coerceIn(0, 82)
                canvas.drawCircle(0f, 0f, fixtureBaseR, fixturePaint)
                canvas.restore()
            }

        }
        beamPaint.xfermode = null
        fixturePaint.xfermode = null
    }

    // --- Treble: a whisper-faint airy veil along the very top --------------------------
    // Deliberately subtle: NO onset flashes and NO bright drifting glints (those read too
    // busy). Just a barely-there band of light that gently breathes with the treble level,
    // so the agudos add a hint of "air" above the reading band without ever drawing the eye.
    private fun drawShimmerVeil(canvas: Canvas, w: Float, h: Float, t: Float, alpha: Float) {
        val shader = veilShader ?: return
        val tre = trebleDisplay.coerceIn(0f, 1f)
        val energy = tre * particleIntensity
        if (energy < 0.02f) return

        // Slow, soft waver so it never reads as a static bar — but kept very low alpha.
        val wave = 0.6f + 0.4f * sin(t * 0.0022f)
        veilPaint.shader = shader
        veilPaint.alpha = (alpha * (3f + 44f * energy) * wave).toInt().coerceIn(0, 46)
        canvas.drawRect(0f, 0f, w, h * 0.20f, veilPaint)
    }

    // --- Helpers ---------------------------------------------------------------------
    private fun bandAverage(bands: FloatArray, from: Int, to: Int): Float {
        if (bands.isEmpty()) return 0f
        val lo = from.coerceIn(0, bands.size)
        val hi = to.coerceIn(lo + 1, bands.size)
        var sum = 0f
        for (i in lo until hi) sum += bands[i].coerceAtLeast(0f)
        return (sum / (hi - lo)).coerceIn(0f, 1.5f)
    }

    private fun advanceMatrix(rawBass: Float, rawMid: Float, rawTreble: Float, dtSec: Float, isPlaying: Boolean) {
        val dt = dtSec.coerceIn(1f / 240f, 0.1f)
        // Automatic gain: a fast-rising, ~6s-decaying peak so a quiet master and a
        // brickwalled one both land in the range the onset thresholds were tuned for.
        val loudest = max(rawBass, max(rawMid, rawTreble))
        mxGain = if (loudest > mxGain) approach(mxGain, loudest, dt, 0.25f) else approach(mxGain, loudest, dt, 6f)
        mxGain = mxGain.coerceAtLeast(0.35f)
        val norm = 1f / mxGain
        val bass = if (isPlaying) (rawBass * norm).coerceIn(0f, 1f) else 0f
        val mid = if (isPlaying) (rawMid * norm).coerceIn(0f, 1f) else 0f
        val treble = if (isPlaying) (rawTreble * norm).coerceIn(0f, 1f) else 0f
        val level = min(1f, bass * 0.5f + mid * 0.35f + treble * 0.15f)

        // Visual smoothing: attached to the music, but nothing strobes.
        mxBass = approach(mxBass, bass, dt, if (bass > mxBass) 0.06f else 0.30f)
        mxMid = approach(mxMid, mid, dt, if (mid > mxMid) 0.07f else 0.34f)
        mxTreble = approach(mxTreble, treble, dt, if (treble > mxTreble) 0.07f else 0.38f)
        mxLevel = approach(mxLevel, level, dt, if (level > mxLevel) 0.10f else 0.42f)

        // Onsets are what rises *above* the running bass floor, so a sustained low end
        // reads as calm and only the hits pull the dots together.
        mxBaseline = approach(mxBaseline, bass, dt, 1.1f)
        val flux = max(0f, bass - mxBaseline)
        val onset = ((flux - 0.012f) * 4.2f).coerceIn(0f, 1f)
        mxPulseAge = if (onset > 0.28f && onset > mxPreviousOnset + 0.015f && mxPulseAge > 0.2f) {
            mxPulseStrength = onset
            0f
        } else {
            min(8f, mxPulseAge + dt)
        }
        mxPreviousOnset = onset
        mxPulse = approach(mxPulse, onset, dt, if (onset > mxPulse) 0.045f else 0.38f)

        advanceDotMatrix(bass, mid, treble, dt)
    }

    private fun advanceDotMatrix(rawBass: Float, rawMid: Float, rawTreble: Float, dt: Float) {
        val bass = loudness(rawBass)
        val mid = loudness(rawMid)
        val treble = loudness(rawTreble)
        val level = min(1f, bass * 0.5f + mid * 0.35f + treble * 0.15f)

        dmBass = approach(dmBass, bass, dt, if (bass > dmBass) 0.09f else 0.30f)
        dmMid = approach(dmMid, mid, dt, if (mid > dmMid) 0.09f else 0.34f)
        dmTreble = approach(dmTreble, treble, dt, if (treble > dmTreble) 0.09f else 0.38f)
        dmLevel = approach(dmLevel, level, dt, if (level > dmLevel) 0.14f else 0.42f)

        // A beat is what rises above the running bass floor; a held low end is calm.
        dmHeardBass = approach(dmHeardBass, bass, dt, if (bass > dmHeardBass) 0.035f else 0.16f)
        dmBaseline = approach(dmBaseline, dmHeardBass, dt, 1.1f)
        val flux = max(0f, dmHeardBass - dmBaseline)
        val onset = ((flux - 0.02f) * 6f).coerceIn(0f, 1f)
        dmPulseAge = if (onset > 0.25f && onset > dmPreviousOnset + 0.01f && dmPulseAge > MATRIX_RING_SECONDS) 0f else min(8f, dmPulseAge + dt)
        dmPreviousOnset = onset
        // A transient is over in a few frames, too brief to follow directly. Remember its
        // height for a moment and ease toward that: the pulse rises over about a tenth
        // of a second and lets go over half a second. A swell, never a flash.
        dmOnsetHeld = max(onset, dmOnsetHeld * exp(-dt / 0.14f))
        dmPulse = approach(dmPulse, dmOnsetHeld, dt, if (dmOnsetHeld > dmPulse) 0.07f else 0.36f)
        dmSwell = approach(dmSwell, level, dt, if (level > dmSwell) 0.7f else 1.6f)

        // Slower than the desktop's 0.12 noise units/s: a phone shows so little of the
        // field that at that pace the whole screen turns over in a second. The music
        // only leans on the velocity.
        dmPhase += dt * MATRIX_SPEED * (1f + dmLevel * 0.22f + dmPulse * 0.26f)

        // Leaky integration: bands push the current, it always eases back to rest.
        val decay = exp(-dt / 6f)
        dmDriftX = (dmDriftX + (dmTreble - dmBass * 0.55f) * 0.09f * dt) * decay
        dmDriftY = (dmDriftY + (dmMid - dmBass * 0.42f) * 0.075f * dt) * decay
    }

    /** The dot matrix's own beat (pulse, swell, loudness, seconds since the onset), for previews. */
    internal fun readMatrixBeat(out: FloatArray) {
        out[0] = dmPulse
        out[1] = dmSwell
        out[2] = dmLevel
        out[3] = dmPulseAge
    }

    /** A gain-normalized band (0..1, linear-ish) on the desktop analyser's decibel scale. */
    private fun loudness(normalized: Float): Float {
        if (normalized <= 0.001f) return 0f
        val decibel = (1f + 0.49f * kotlin.math.log10(normalized)).coerceIn(0f, 1f)
        return Math.pow(decibel.toDouble(), 1.25).toFloat()
    }

    /** Time-constant follower (seconds): frame-rate independent. */
    private fun approach(current: Float, target: Float, dt: Float, tau: Float): Float {
        if (tau <= 0f) return target
        return current + (target - current) * (1f - exp(-dt / tau))
    }

    private fun ease(cur: Float, target: Float, dt: Float, attack: Float, release: Float): Float {
        val coef = (if (target > cur) attack else release) * dt
        return cur + (target - cur) * coef.coerceIn(0f, 1f)
    }

    private fun rebuildIfNeeded(width: Int, height: Int) {
        if (cachedW == width && cachedH == height && cachedColor == glowColor) return
        cachedW = width
        cachedH = height
        cachedColor = glowColor

        val w = width.toFloat()
        val h = height.toFloat()
        cx = w * focusXNorm
        cy = h * focusYNorm
        bloomBaseR = if (anchorMode == AnchorMode.ARTWORK) {
            hypot(w, h) * 0.42f
        } else {
            hypot(w, h) * 0.42f
        }

        val r = Color.red(glowColor)
        val g = Color.green(glowColor)
        val b = Color.blue(glowColor)

        bloomShader = RadialGradient(
            cx, cy, bloomBaseR,
            intArrayOf(
                Color.argb(150, r, g, b),
                Color.argb(70, r, g, b),
                Color.argb(0, r, g, b),
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )

        horizonShader = LinearGradient(
            0f, h * 0.45f, 0f, h,
            intArrayOf(Color.argb(0, r, g, b), Color.argb(200, r, g, b)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )

        // A soft floating haze band (lyrics mode mids).
        mistShader = LinearGradient(
            0f, h * 0.48f, 0f, h,
            intArrayOf(
                Color.argb(0, r, g, b),
                Color.argb(40, r, g, b),
                Color.argb(64, r, g, b),
                Color.argb(0, r, g, b),
            ),
            floatArrayOf(0f, 0.5f, 0.82f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Ring bars run from the album colour at the rim to a luminous tip.
        val coverRadius = coverRadiusPx()
        if (coverRadius > 0f) {
            val ringInner = coverRadius + ringGap()
            val ringOuter = ringInner + ringReach() + density
            val root = luminousTint(glowColor, lift = 0.12f, satBoost = 0.16f)
            val tip = luminousTint(glowColor, lift = 0.55f, satBoost = 0.12f)
            waveformShader = RadialGradient(
                cx, cy, ringOuter,
                // Dim at the root, lit at the tip: a short bar stays quiet, a tall one glows.
                intArrayOf(root, Color.argb(150, Color.red(root), Color.green(root), Color.blue(root)), tip),
                floatArrayOf(0f, ringInner / ringOuter, 1f),
                Shader.TileMode.CLAMP,
            )
            // Caustic halo: nothing under the disc, brightest right at its edge.
            val edge = 1f / HALO_EXTENT
            haloShader = RadialGradient(
                cx, cy, coverRadius * HALO_EXTENT,
                intArrayOf(
                    Color.argb(0, r, g, b),
                    Color.argb(0, r, g, b),
                    Color.argb(190, Color.red(whiteGlow), Color.green(whiteGlow), Color.blue(whiteGlow)),
                    Color.argb(64, r, g, b),
                    Color.argb(0, r, g, b),
                ),
                floatArrayOf(0f, edge * 0.97f, edge * 1.005f, edge * 1.10f, 1f),
                Shader.TileMode.CLAMP,
            )
        } else {
            waveformShader = null
            haloShader = null
        }

        // Stage-light column geometry, built in local space with the fixture at the origin
        // (0,0) and the column running straight down +Y. Per frame it gets translated to the
        // top edge, rotated to its diagonal and scaled (length + width) into the cone.
        val wr = Color.red(whiteGlow)
        val wg = Color.green(whiteGlow)
        val wb = Color.blue(whiteGlow)

        beamBaseLen = h * 0.72f
        val apexHalf = w * 0.006f             // narrow at the fixture (top edge)
        // Three nested base widths → the additive stack feathers from a hot center out.
        val coreBaseHalf = w * 0.032f         // tight hot core
        val bodyBaseHalf = w * 0.068f         // tinted body
        val haloBaseHalf = w * 0.13f          // wide, faint outer feather
        fun cone(path: Path, apex: Float, base: Float) {
            path.reset()
            path.moveTo(-apex, 0f)
            path.lineTo(apex, 0f)
            path.lineTo(base, beamBaseLen)
            path.lineTo(-base, beamBaseLen)
            path.close()
        }
        cone(beamCore, apexHalf, coreBaseHalf)
        cone(beamBody, apexHalf * 1.2f, bodyBaseHalf)
        cone(beamHalo, apexHalf * 1.5f, haloBaseHalf)
        // The crisp inner filament — a tight spine for internal structure.
        cone(beamFilament, apexHalf * 0.6f, coreBaseHalf * 0.4f)
        // Local widths the AGSL liquid shader samples (a generous glow spread).
        beamApexHalf = apexHalf
        beamGlowHalf = haloBaseHalf

        // Length gradient with COLOR DEPTH (kills the flat look): a luminous-tinted mouth at
        // the fixture → pure tint through the body → fading to nothing at the far tip.
        val hot = luminousTint(glowColor, lift = 0.4f, satBoost = 0.1f)
        val hr = Color.red(hot); val hg = Color.green(hot); val hb = Color.blue(hot)
        beamShader = LinearGradient(
            0f, 0f, 0f, beamBaseLen,
            intArrayOf(
                Color.argb(190, hr, hg, hb),
                Color.argb(150, r, g, b),
                Color.argb(60, r, g, b),
                Color.argb(0, r, g, b),
            ),
            floatArrayOf(0f, 0.18f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        // Hot core runs near-white and burns out a touch sooner → the "ignite" highlight.
        beamShaderHot = LinearGradient(
            0f, 0f, 0f, beamBaseLen,
            intArrayOf(
                Color.argb(215, wr, wg, wb),
                Color.argb(120, wr, wg, wb),
                Color.argb(0, wr, wg, wb),
            ),
            floatArrayOf(0f, 0.32f, 1f),
            Shader.TileMode.CLAMP,
        )
        // Fixture lens: a richer multi-stop bloom — white-hot pinpoint → tint glow → air.
        fixtureBaseR = w * 0.075f
        fixtureShader = RadialGradient(
            0f, 0f, fixtureBaseR,
            intArrayOf(
                Color.argb(240, wr, wg, wb),
                Color.argb(150, wr, wg, wb),
                Color.argb(55, r, g, b),
                Color.argb(0, r, g, b),
            ),
            floatArrayOf(0f, 0.25f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        veilShader = LinearGradient(
            0f, 0f, 0f, h * 0.20f,
            intArrayOf(Color.argb(150, wr, wg, wb), Color.argb(0, wr, wg, wb)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    companion object {
        // Fraction of the screen height the aurora field occupies, from the top edge down.
        // It fades to nothing well before the low grave bloom so the bass stays the hero.
        private const val AURORA_TOP_FRAC = 0.68f

        // Number of diagonal light columns across the mid slice (artwork mode).
        private const val MATRIX_SPEED = 0.03f
        /** Life of one wavefront; the next onset cannot start another before it has faded. */
        private const val MATRIX_RING_SECONDS = 0.42f
        private const val MATRIX_VIEW = 1.5f
        private const val MID_BEAMS = 5
        private const val STAGE_RAYS = 6
        /** Bars in half of the waveform ring; the other half mirrors it. */
        private const val RING_HALF = 64
        private const val RING_HALF_COMPACT = 32
        /** Lyrics screen: how much of the floor glow and of the stage rig is let through. */
        private const val COMPACT_HORIZON = 1f
        private const val COMPACT_STAGE = 0.7f
        private const val COMPACT_MATRIX = 0.5f
        private const val HALO_EXTENT = 1.5f
        private val CONTOUR_KERNEL = floatArrayOf(0.1f, 0.24f, 0.32f, 0.24f, 0.1f)
        /** Time a ripple takes to cross the glass, and how long its wake lasts outside. */
        const val LENS_RIPPLE_SECONDS = 0.55f
        private const val LENS_WAKE_SECONDS = 0.9f

        // Bass spring tuning (per-ms). Stiffer + a touch more damping so the breath
        // punches ON the beat while still keeping some inertia.
        private const val BASS_STIFFNESS = 0.00048f
        private const val BASS_DAMPING = 0.016f
    }
}
