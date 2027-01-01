package expo.modules.playerchrome

import expo.modules.playerchrome.TabBeats.hop
import expo.modules.playerchrome.TabBeats.seg
import expo.modules.playerchrome.TabBeats.wobble
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Drawing surface for [StayIcons]. Kept free of android.graphics so the catalogue can be
 * rendered and bounds-checked on the JVM (see StayIconsTest); [CanvasPen] is the device side.
 * Transforms pre-concatenate like Canvas; shape calls append to one current path.
 */
interface IconPen {
    fun save()
    fun restore()
    fun translate(x: Float, y: Float)
    fun rotate(degrees: Float, px: Float, py: Float)
    fun scale(sx: Float, sy: Float, px: Float, py: Float)
    fun skewX(k: Float)
    fun begin()
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun quadTo(x1: Float, y1: Float, x: Float, y: Float)
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
    /** Appends an arc of the circle ([cx], [cy], [r]); clockwise for positive [sweep]. */
    fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float)
    fun circle(cx: Float, cy: Float, r: Float)
    fun roundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float)
    /** Appends SVG path data (used for the S mark, authored in its own 1024 space). */
    fun svgPath(d: String)
    fun close()
    fun stroke(width: Float, opacity: Float = 1f)
    fun fill(opacity: Float = 1f)
    /** Fill plus a round-joined stroke, which softens hard polygon corners. */
    fun solid(round: Float = 2f, opacity: Float = 1f)
    /** Strokes the leading [end] fraction (0..1) of the current path. */
    fun strokeTrim(width: Float, end: Float)
}

/**
 * Android port of web/src/icons/stayIcons.ts, which is the source of truth: the golden fixture
 * (scripts/tests/stay-icons-golden-cases.ts → StayIconsGoldenTest) pins every pen call. Change both.
 *
 * At 24 units the main stroke is 2. Short secondary marks are optically lighter.
 * The track lines echo the angled ends of the S.
 * Negative space separates overlapping forms even on top of album artwork.
 *
 * How an icon moves depends on its [role]: "state" icons hold the pose [draw]'s state gives them
 * (selected tab, shuffle on, loved) for as long as it lasts; "action" icons play [ANIMATED]'s
 * flourish once per tap and complete it; "morph" turns play into pause; "still" never moves.
 */
object StayIcons {
    const val W = 2f
    /** Run per unit of height of the logo's terminal cut (its ends are sliced at 40°). */
    const val CUT = 1.19175f

    /** MaterialCommunityIcons and legacy drawable names → catalogue kinds. */
    private val ALIASES = mapOf(
        "chevron-down" to "down", "chevron-right" to "forward", "arrow-left" to "back",
        "dots-horizontal" to "more", "dots-vertical" to "more-vertical",
        "heart-outline" to "heart", "trash-can-outline" to "trash",
        "playlist-play" to "queue", "playlist-music" to "lyrics", "playlist-plus" to "playlist-add",
        "layers-outline" to "layers", "format-font" to "font", "magnify" to "search",
        "account-music" to "artist", "person" to "artist", "album" to "disc", "music-note" to "music",
        "share-variant" to "share", "star-four-points" to "stardust", "cricket" to "neon",
        "candle" to "ember", "water" to "silk", "blur" to "aurora", "spotlight-beam" to "columns",
        "sine-wave" to "caustics", "diamond-stone" to "refraction", "check-circle" to "check-circle",
        "circle-outline" to "circle", "done" to "check", "success" to "check", "skip-next" to "next",
        "skip-previous" to "previous", "repeat-once" to "repeat-one",
    )
    val KINDS = setOf(
        "back", "forward", "down", "close", "add", "more", "more-vertical", "check", "search",
        "settings", "refresh", "download", "heart", "trash", "drag", "queue", "lyrics", "playlist",
        "playlist-add", "disc", "artist", "music", "edit", "playing", "play", "pause", "shuffle",
        "next", "previous", "error", "alert", "warning", "info", "equalizer", "share", "layers",
        "check-circle", "circle", "font", "stardust", "aurora", "neon", "ember", "silk", "columns",
        "caustics", "refraction",
        // Dock, transport and desktop-only kinds.
        "tab-home", "tab-library", "tab-search", "tab-playlists", "play-pause", "repeat", "repeat-one",
        "volume", "volume-mute", "mic", "seek-back", "seek-forward", "keyboard", "phone", "folder",
        "sync", "spinner", "undo", "redo", "history", "fullscreen",
        // The one mark that is not ours: it has to be recognised, so it keeps its own shape.
        "github",
    )
    /** What each icon's motion means. Kinds not listed are actions. */
    private val ROLES = mapOf(
        // Held poses: a tab while its screen is open, a toggle while it is on.
        "tab-home" to "state", "tab-library" to "state", "tab-search" to "state", "tab-playlists" to "state",
        "heart" to "state", "shuffle" to "state", "repeat" to "state", "repeat-one" to "state", "check-circle" to "state",
        "circle" to "state", "mic" to "state", "volume" to "state", "playing" to "state",
        "play-pause" to "morph", "fullscreen" to "morph",
        "drag" to "still", "error" to "still", "alert" to "still", "warning" to "still", "info" to "still", "spinner" to "still",
        "keyboard" to "still", "phone" to "still", "folder" to "still", "github" to "still", "font" to "still",
    )
    // Actions that also have a held pose when used as selectors.
    val SELECTABLE_ACTIONS = setOf(
        "lyrics", "queue", "settings", "download", "music", "artist", "disc", "add",
        "stardust", "aurora", "neon", "ember", "silk", "columns", "caustics", "refraction",
    )
    fun role(kind: String): String = ROLES[kind] ?: "action"
    /** Kinds that play their flourish once per tap. State, morph and still icons never do. */
    val ANIMATED = KINDS.filter { role(it) == "action" }.toSet()
    /**
     * State icons that also play an arrival when they take their pose (a tab whose screen opens):
     * the host runs flourish 0→1 over [ARRIVAL_MS] and starts the state spring [ARRIVAL_DELAY_MS]
     * later, so the anticipation reads before the pose. Arrival beats are 0 at both ends of the flourish.
     */
    val ARRIVES = setOf("tab-home", "tab-library", "tab-search", "tab-playlists")
    const val ARRIVAL_MS = 900L
    const val ARRIVAL_DELAY_MS = 110L
    /** True for icons whose pose follows their state and holds it (tabs, toggles, the heart). */
    fun holdsState(kind: String?) = kind != null && role(kind) == "state"
    /**
     * The state an icon shows when nobody drives it: a heart named "heart" is filled, and a shuffle
     * or repeat used as a plain button (play shuffled) shows its "on" pose so it reads at a glance.
     */
    fun stateOf(name: String): Float = when (name) {
        "heart", "check-circle", "shuffle", "repeat", "repeat-one", "repeat-once", "volume" -> 1f
        else -> 0f
    }
    fun resolve(name: String): String? = (ALIASES[name] ?: name).takeIf { it in KINDS }

    fun draw(pen: IconPen, kind: String, press: Float = 0f, flourish: Float = 1f, state: Float = 0f) {
        val p = press; val f = flourish; val s = state
        pen.save()
        // Every interactive icon gives subtly under the finger; still marks don't.
        val squash = if (role(kind) == "still") 0f else p
        pen.scale(1f - .07f * squash, 1f - .07f * squash, 12f, 12f)
        // Let the spring overshoot the silhouette, but keep fills and stroke trims within 0..1.
        val active = clamp01(s)
        if (kind in SELECTABLE_ACTIONS && s != 0f) {
            val lift = between(s)
            val size = 1f + 0.04f * active + 0.06f * lift + 0.35f * (s - active)
            pen.translate(0f, -0.85f * lift)
            pen.scale(size, size - 0.065f * lift, 12f, 12f)
        }
        when (kind) {
            "back" -> { pen.scale(-1f, 1f, 12f, 12f); chevron(pen, p, f) }
            "forward" -> chevron(pen, p, f)
            "down" -> {
                val y = 0.8f * p + 2f * hop(f, 0f, 0.4f) - 0.5f * hop(f, 0.4f, 0.25f)
                pen.begin(); pen.moveTo(5.4f, 9f + y); pen.lineTo(12f, 15f + y); pen.lineTo(18.6f, 9f + y); pen.stroke(2.1f)
            }
            "close", "add" -> {
                if (kind == "add") pen.rotate(45f * s, 12f, 12f)
                pen.rotate(90f * outBack(seg(f, 0f, 0.55f)) - 90f, 12f, 12f)
                pen.begin()
                if (kind == "close") { pen.moveTo(5.8f, 5.8f); pen.lineTo(18.2f, 18.2f); pen.moveTo(18.2f, 5.8f); pen.lineTo(5.8f, 18.2f); }
                else { pen.moveTo(12f, 4f); pen.lineTo(12f, 20f); pen.moveTo(4f, 12f); pen.lineTo(20f, 12f); }
                pen.stroke(2.1f)
            }
            "more", "more-vertical" -> {
                if (kind == "more-vertical") pen.rotate(90f, 12f, 12f)
                // A refined wave runs through three crisp dots: each hops and settles softly.
                for (i in 0..2) {
                    val jump = hop(f, 0.08f + i * 0.1f, 0.32f); val land = hop(f, 0.32f + i * 0.1f, 0.16f)
                    val y = -2.8f * jump; val sq = 0.22f * land - 0.14f * jump
                    val cx = 5f + i * 7f; val r = 1.8f
                    pen.begin()
                    pen.roundRect(cx - r * (1f + sq), 12f + y - r * (1f - sq), cx + r * (1f + sq), 12f + y + r * (1f - sq), r * (1f - abs(sq)))
                    pen.fill()
                }
            }
            "check" -> {
                pen.begin(); pen.moveTo(4f, 12.2f); pen.lineTo(9.5f, 17.5f); pen.lineTo(20f, 6.5f)
                pen.strokeTrim(2.25f, outCubic(seg(f, 0f, 0.45f)))
            }
            "check-circle", "circle" -> {
                val pulse = 1f + 0.09f * between(s) + 0.32f * (s - active)
                pen.scale(pulse, pulse, 12f, 12f)
                pen.rotate(-14f * between(s), 12f, 12f)
                pen.begin(); pen.circle(12f, 12f, 9f)
                if (s > 0f) pen.fill(0.3f * active)
                pen.stroke(W)
                if (kind == "check-circle") {
                    pen.begin(); pen.moveTo(7.8f, 12.2f); pen.lineTo(10.7f, 15f); pen.lineTo(16.5f, 9f)
                    pen.strokeTrim(2.45f, active)
                } else if (s > 0f) {
                    pen.begin(); pen.circle(12f, 12f, 4.6f * s); pen.fill()
                }
            }
            "search", "tab-search" -> {
                val tab = kind == "tab-search"
                val t = if (tab) clamp01(s) else 0f
                val sweep = hop(f, 0.12f, 0.5f)
                val scan = wobble(f, 0.28f, 0.7f)
                pen.translate(0.95f * scan - 0.45f * p, -0.8f * sweep)
                pen.rotate(-9f * sweep + 6f * scan, 12f, 12f)
                val r = 6.9f + 0.35f * t
                if (tab) twinkle(pen, 10.5f, 10.5f, 4.35f, s)
                pen.begin(); pen.circle(10.5f, 10.5f, r)
                if (t > 0f) pen.fill(0.22f * t)
                pen.stroke(W + 0.3f * t)
                val joint = 10.5f + r * DIAGONAL
                pen.begin(); pen.moveTo(joint, joint); pen.lineTo(20.4f, 20.4f); pen.stroke(2.65f)
                val glint = sweep * (1f - t)
                if (glint > 0f) {
                    pen.begin(); pen.arc(10.5f, 10.5f, r - 3.1f, 197f + 50f * sweep, 53f); pen.stroke(1.75f, glint)
                }
            }
            "settings" -> {
                // Six scallops with a circular bore. Rotate about the bore on release.
                pen.rotate(32f * windup(f, 0f, 0.72f) - 9f * p, 12f, 12f)
                pen.begin(); pen.moveTo(10.8f, 2.6f); pen.lineTo(13.2f, 2.6f)
                pen.cubicTo(15.2f, 2.6f, 14.5f, 5.5f, 17.8f, 5.1f)
                pen.quadTo(19.1f, 4.9f, 19.8f, 6.1f); pen.lineTo(21f, 8.2f)
                pen.cubicTo(22f, 9.9f, 18.7f, 10.5f, 20.7f, 13.4f)
                pen.quadTo(21.7f, 14.6f, 21f, 15.8f); pen.lineTo(19.8f, 17.9f)
                pen.cubicTo(18.8f, 19.6f, 16.2f, 17.3f, 14.8f, 20.3f)
                pen.quadTo(14.3f, 21.4f, 13.2f, 21.4f); pen.lineTo(10.8f, 21.4f)
                pen.quadTo(9.7f, 21.4f, 9.2f, 20.3f)
                pen.cubicTo(7.8f, 17.3f, 5.2f, 19.6f, 4.2f, 17.9f); pen.lineTo(3f, 15.8f)
                pen.quadTo(2.3f, 14.6f, 3.3f, 13.4f)
                pen.cubicTo(5.3f, 10.5f, 2f, 9.9f, 3f, 8.2f); pen.lineTo(4.2f, 6.1f)
                pen.quadTo(4.9f, 4.9f, 6.2f, 5.1f)
                pen.cubicTo(9.5f, 5.5f, 8.8f, 2.6f, 10.8f, 2.6f); pen.close(); pen.stroke(W)
                pen.begin(); pen.circle(12f, 12f, 3.35f); pen.stroke(W)
                if (active > 0f) pen.fill(active)
            }
            "equalizer" -> {
                for (i in 0..2) {
                    val x = 5f + i * 7f
                    val y = EQ_KNOB[i] + 2.6f * wobble(f, i * 0.1f, 0.68f)
                    pen.begin(); pen.moveTo(x, 4f); pen.lineTo(x, y - 3.5f)
                    pen.moveTo(x, y + 3.5f); pen.lineTo(x, 20f); pen.stroke(1.85f)
                    pen.begin(); pen.roundRect(x - 2.65f, y - 1.55f, x + 2.65f, y + 1.55f, 1.2f); pen.fill()
                }
            }
            "refresh", "sync" -> {
                val sync = kind == "sync"
                val turn = if (sync) 180f else 360f
                pen.rotate(turn * (outCubic(seg(f, 0f, 0.7f)) - 1f) + 22f * p, 12f, 12f)
                val start = if (sync) 174f else 14f
                for (i in 0..1) {
                    pen.begin(); pen.arc(12f, 12f, 8f, start, 324f - start); pen.stroke(W)
                    pen.begin(); pen.moveTo(14.3f, 7.4f); pen.lineTo(18.8f, 7.4f); pen.lineTo(18.8f, 2.9f); pen.stroke(W)
                    if (!sync) break
                    pen.rotate(180f, 12f, 12f)
                }
            }
            "spinner" -> {
                for (i in 0..7) {
                    pen.begin(); pen.moveTo(12f, 3f); pen.lineTo(12f, 6.4f); pen.stroke(2.35f, 1f - 0.11f * i)
                    pen.rotate(-45f, 12f, 12f)
                }
            }
            "download", "share" -> {
                val up = kind == "share"
                val dir = if (up) -1f else 1f
                if (!up) twinkle(pen, 19.4f, 5f, 3.45f, s)
                val toss = dir * (0.6f * p + 1.9f * windup(f, 0f, 0.44f))
                val land = hop(f, 0.3f, 0.28f)
                pen.save(); pen.translate(0f, toss)
                if (up) pen.scale(1f, -1f, 12f, 9f)
                pen.begin(); pen.moveTo(12f, 3f); pen.lineTo(12f, 15f)
                pen.moveTo(7.4f, 10.6f); pen.lineTo(12f, 15f); pen.lineTo(16.6f, 10.6f); pen.stroke(2.15f)
                pen.restore()
                pen.translate(0f, dir * 0.65f * land)
                val rim = if (up) 11.5f else 15f
                pen.begin(); pen.moveTo(3.5f, rim); pen.lineTo(3.5f, 16.5f)
                pen.quadTo(3.5f, 20.5f, 7.5f, 20.5f); pen.lineTo(16.5f, 20.5f)
                pen.quadTo(20.5f, 20.5f, 20.5f, 16.5f); pen.lineTo(20.5f, rim); pen.stroke(W)
            }
            "heart" -> {
                // Loved: swells cleanly with a subtle beat and settles filled; stays filled while loved.
                val t = clamp01(s); val mid = between(s)
                val beat = 0.94f + 0.06f * s + 0.12f * mid
                pen.rotate(-5f * mid, 12f, 20f)
                pen.scale(beat, beat, 12f, 12.2f)
                pen.begin(); heart(pen); pen.stroke(W)
                if (t > 0f) {
                    // Opposite winding cuts a glint through the heart, even over a moving cover.
                    sparkPath(pen, 15.9f, 9.1f, 3.35f * t)
                    pen.fill(t)
                }
            }
            "trash" -> {
                val lift = hop(f, 0f, 0.48f)
                pen.save(); pen.translate(0f, -lift); pen.rotate(-12f * lift, 5f, 6f)
                pen.begin(); pen.moveTo(3.5f, 6f); pen.lineTo(20.5f, 6f)
                pen.moveTo(9f, 6f); pen.quadTo(9f, 3f, 11f, 3f); pen.lineTo(13f, 3f)
                pen.quadTo(15f, 3f, 15f, 6f); pen.stroke(W)
                pen.restore()
                pen.begin(); pen.moveTo(5.2f, 6f); pen.lineTo(6f, 17.4f)
                pen.quadTo(6.25f, 21f, 9.8f, 21f); pen.lineTo(14.2f, 21f)
                pen.quadTo(17.75f, 21f, 18f, 17.4f); pen.lineTo(18.8f, 6f); pen.stroke(W)
                pen.begin(); pen.moveTo(10f, 10.4f); pen.lineTo(10.2f, 16.5f)
                pen.moveTo(14f, 10.4f); pen.lineTo(13.8f, 16.5f); pen.stroke(1.75f)
            }
            "drag" -> {
                pen.begin(); pen.moveTo(5f, 9.5f); pen.lineTo(19f, 9.5f)
                pen.moveTo(5f, 14.5f); pen.lineTo(19f, 14.5f); pen.stroke(W)
            }
            "queue" -> {
                // The play head gives way to a three-bar meter as the queue opens.
                if (active < 1f) {
                    pen.save(); pen.translate(1.1f * windup(f, 0f, 0.42f), 0f)
                    pen.scale(1f - active, 1f - active, 5.2f, 6.6f)
                    pen.begin(); pen.moveTo(3f, 3.6f); pen.lineTo(8.2f, 6.6f); pen.lineTo(3f, 9.6f); pen.close(); pen.solid(1.6f)
                    pen.restore()
                }
                if (s > 0f) {
                    for (i in 0..2) {
                        val x = 2.8f + i * 2.95f
                        val h = (1.65f + 1.7f * (i % 2) + 0.25f * i) * seg(s, i * 0.16f, 0.68f)
                        pen.begin(); pen.moveTo(x, 6.4f - h); pen.lineTo(x, 6.4f + h); pen.stroke(1.9f, active)
                    }
                }
                twinkle(pen, 20f, 18.6f, 3.15f, s)
                for (i in 0..2) {
                    val y = 6.6f + 6f * i - 0.85f * hop(f, 0.14f + 0.09f * i, 0.36f)
                    val x = if (i == 0) 12f else 3.3f
                    val end = if (i == 2) 15.6f - 1.6f * active else 20.6f
                    pen.begin(); pen.moveTo(x, y); pen.lineTo(end - p, y); pen.stroke(2.2f)
                }
            }
            "playlist", "playlist-add", "tab-playlists" -> {
                val tab = kind == "tab-playlists"
                val t = if (tab) clamp01(s) else 1f
                if (tab) twinkle(pen, 9.85f, 20.45f, 2.65f, s)
                val pull = hop(f, 0f, 0.28f)
                for (i in 0..2) {
                    val reach = clamp01(t * 1.4f - i * 0.2f)
                    val head = PLAYLIST_HEADS[i] - 1.6f * (1f - reach) - 0.6f * p - pull + 1.45f * hop(f, 0.14f + i * 0.07f, 0.36f)
                    trackLine(pen, 2.5f, head, 4.9f + i * 5.8f, 2.2f + 0.45f * t)
                }
                if (kind == "playlist-add") {
                    pen.rotate(90f * outBack(seg(f, 0f, 0.55f)) - 90f, 17.2f, 15.6f)
                    pen.begin(); pen.moveTo(17.2f, 11.6f); pen.lineTo(17.2f, 19.6f)
                    pen.moveTo(13.2f, 15.6f); pen.lineTo(21.2f, 15.6f); pen.stroke(2.2f)
                } else {
                    val jump = windup(f, 0.08f, 0.54f)
                    pen.translate(0f, -1.35f * jump)
                    pen.rotate(-12f * wobble(f, 0.2f, 0.74f), 16f, 18f)
                    pen.begin(); pen.moveTo(17.5f, 18f); pen.lineTo(17.5f, 10f)
                    pen.cubicTo(17.5f, 8.7f, 18.5f, 8.4f, 19.3f, 9f)
                    pen.quadTo(22.5f, 10.5f, 22f, 13.8f); pen.lineTo(19.7f, 12.35f)
                    pen.lineTo(19.7f, 18f); pen.close(); pen.fill()
                    notehead(pen, 16.25f, 18.25f)
                }
            }
            "lyrics" -> {
                // Pivot at the grip. The two halves of the grille roll slightly on the beat.
                twinkle(pen, 18.25f, 18f, 4.05f, s)
                twinkle(pen, 4.35f, 6.4f, 2.65f, s * active)
                pen.translate(15.55f - 1.8f * s, 8.4f - 1.05f * active)
                pen.rotate(43f - 14f * s - 6f * between(s), 0f, 0f)
                pen.rotate(8f * wobble(f, 0f, 0.76f) - 3f * p, 0f, 13f)
                pen.save()
                pen.rotate(-13f * wobble(f, 0.06f, 0.74f), 0f, 0f)
                pen.begin(); pen.arc(0f, 0f, 5.6f, 188f, 164f)
                pen.quadTo(0f, 0.85f, -5.546f, -0.78f); pen.close(); pen.fill()
                pen.begin(); pen.arc(0f, 0f, 5.6f, 8f, 164f)
                pen.quadTo(0f, 2.45f, 5.546f, 0.78f); pen.close(); pen.fill()
                pen.restore()

                // The collar follows the grille. Reverse the switch contour to leave a clear slot.
                pen.begin(); pen.moveTo(-2.92f, 6.43f); pen.quadTo(0f, 7.78f, 2.92f, 6.43f)
                pen.quadTo(3.46f, 6.18f, 3.36f, 6.8f); pen.lineTo(1.83f, 15.55f)
                pen.quadTo(1.6f, 16.9f, 0.5f, 16.9f); pen.lineTo(-0.5f, 16.9f)
                pen.quadTo(-1.6f, 16.9f, -1.83f, 15.55f); pen.lineTo(-3.36f, 6.8f)
                pen.quadTo(-3.46f, 6.18f, -2.92f, 6.43f); pen.close()
                pen.moveTo(-0.8f, 9.5f); pen.lineTo(-0.8f, 11f)
                pen.cubicTo(-0.8f, 12.1f, 0.8f, 12.1f, 0.8f, 11f); pen.lineTo(0.8f, 9.5f)
                pen.cubicTo(0.8f, 8.4f, -0.8f, 8.4f, -0.8f, 9.5f); pen.close(); pen.fill()
            }
            "disc" -> {
                val turn = 720f * outCubic(seg(f, 0f, 0.85f))
                pen.begin(); pen.circle(12f, 12f, 9.2f); pen.stroke(W)
                if (active > 0f) pen.fill(0.28f * active)
                pen.begin(); pen.circle(12f, 12f, 2.25f); pen.stroke(2.15f)
                for (i in 0..1) {
                    pen.begin(); pen.arc(12f, 12f, 5.85f, 186f + turn + 180f * i, 58f); pen.stroke(1.7f)
                }
            }
            "artist" -> {
                val bob = -1.15f * hop(f, 0f, 0.34f) + 0.4f * hop(f, 0.34f, 0.2f)
                pen.begin(); pen.circle(12f, 7.25f + bob, 4.2f); pen.stroke(W)
                if (active > 0f) pen.fill(active)
                pen.begin(); pen.moveTo(4f, 20.5f)
                pen.cubicTo(4.3f, 16.5f, 7.8f, 14.8f, 12f, 14.8f)
                pen.cubicTo(16.2f, 14.8f, 19.7f, 16.5f, 20f, 20.5f); pen.stroke(W)
            }
            "music" -> {
                twinkle(pen, 3.65f, 7.5f, 3.05f, s)
                val air = hop(f, 0f, 0.42f); val land = hop(f, 0.42f, 0.2f)
                pen.translate(0f, -1.8f * air); pen.rotate(-5f * air + 3f * land, 12f, 18f)
                pen.scale(1f + 0.06f * land, 1f - 0.1f * land, 12f, 19.6f)
                pen.begin(); pen.moveTo(7.8f, 18.4f); pen.lineTo(7.8f, 6.9f)
                pen.quadTo(7.8f, 5.3f, 9.4f, 5f); pen.lineTo(18.9f, 3f)
                pen.quadTo(20.6f, 2.65f, 20.6f, 4.3f); pen.lineTo(20.6f, 16.1f)
                pen.lineTo(18.4f, 16.1f); pen.lineTo(18.4f, 7.1f)
                pen.lineTo(10f, 8.9f); pen.lineTo(10f, 18.4f); pen.close(); pen.fill()
                notehead(pen, 6.55f, 18.5f); notehead(pen, 17.15f, 16.2f)
            }
            "mic" -> {
                twinkle(pen, 20.2f, 5.3f, 2.85f, s)
                pen.rotate(-7f * between(s), 12f, 20f)
                pen.begin(); pen.roundRect(8.75f, 2.5f, 15.25f, 13.1f, 3.25f)
                if (s > 0f) pen.fill(clamp01(s))
                pen.stroke(W)
                pen.begin(); pen.moveTo(5.1f, 10f); pen.cubicTo(5.1f, 14.3f, 8f, 16.9f, 12f, 16.9f)
                pen.cubicTo(16f, 16.9f, 18.9f, 14.3f, 18.9f, 10f)
                pen.moveTo(12f, 17f); pen.lineTo(12f, 21f); pen.moveTo(9f, 21f); pen.lineTo(15f, 21f); pen.stroke(W)
            }
            "edit" -> {
                pen.rotate(-10f * wobble(f, 0f, 0.68f), 4f, 20f)
                pen.begin(); pen.moveTo(3f, 21f); pen.lineTo(4.4f, 15.4f); pen.lineTo(15.7f, 4.1f)
                pen.quadTo(17.8f, 2f, 19.9f, 4.1f); pen.quadTo(22f, 6.2f, 19.9f, 8.3f)
                pen.lineTo(8.6f, 19.6f); pen.close(); pen.moveTo(13.4f, 6.4f); pen.lineTo(17.6f, 10.6f); pen.stroke(W)
            }
            "playing" -> {
                for (i in 0..3) {
                    val x = 4.5f + i * 5f
                    val h = mix(3f, PLAYING[i], seg(s, 0.09f * i, 0.73f)) + 4f * hop(s, 0.09f * i, 0.69f)
                    pen.begin(); pen.roundRect(x - 1.45f, 12f - h / 2f, x + 1.45f, 12f + h / 2f, 1.45f); pen.fill()
                }
            }
            "columns" -> {
                twinkle(pen, 5.35f, 5.55f, 3.05f, s)
                for (i in 0..2) {
                    val x = 4f + i * 6f
                    val h = COLUMNS[i] * (1f + 0.14f * wobble(f, i * 0.08f, 0.6f))
                    pen.begin(); pen.roundRect(x, 20f - h, x + 4f, 20f, 1.5f); pen.fill(0.64f + 0.36f * (i % 2))
                }
            }
            "play", "pause", "play-pause" -> {
                // Build both halves in one path so the split never leaves a hairline.
                val morph = kind == "play-pause"
                val t = if (morph) clamp01(s) else if (kind == "pause") 1f else 0f
                val go = if (morph) 0f else windup(f, 0f, 0.4f)
                val stretch = between(t) + max(0f, go)
                pen.translate(-0.65f * p + 1.45f * go, 0f)
                pen.translate(0f, -1.05f * between(t))
                pen.scale(1f + 0.1f * stretch, 1f - 0.08f * stretch, 12f, 12f)
                val left = mix(7f, 6.8f, t)
                val split = mix(12.75f, 8.8f, t)
                val right = mix(12.75f, 15.2f, t)
                val tip = mix(18.5f, 17.2f, t)
                val shoulder = mix(8.75f, 5.5f, t)
                val nose = mix(12f, 5.5f, t)
                pen.begin(); pen.moveTo(left, 5.5f); pen.lineTo(split, shoulder)
                pen.lineTo(split, 24f - shoulder); pen.lineTo(left, 18.5f); pen.close()
                pen.moveTo(right, shoulder); pen.lineTo(tip, nose)
                pen.lineTo(tip, 24f - nose); pen.lineTo(right, 24f - shoulder); pen.close()
                pen.solid(2.65f)
            }
            "next", "previous" -> {
                if (kind == "previous") pen.scale(-1f, 1f, 12f, 12f)
                // Pure-fill rounded wedge eliminates double-alpha halo artifacts during the dash/fade.
                val run = seg(f, 0.08f, 0.36f)
                val out = 5.6f * outCubic(run) - 1.3f * hop(f, 0f, 0.12f) - 1f * p
                val stretch = 1f + 0.24f * hop(f, 0.08f, 0.36f)
                val leaving = 1f - seg(f, 0.12f, 0.28f)
                if (leaving > 0.01f) {
                    wedge(pen, 4f + out, 4.6f + 1.1f * (stretch - 1f), 4f + out, 19.4f - 1.1f * (stretch - 1f), 4f + out + 11.3f * stretch, 12f, leaving, 2.25f)
                }
                val arriving = seg(f, 0.34f, 0.2f)
                if (arriving > 0.01f) {
                    val x = -6.2f * (1f - outBack(seg(f, 0.34f, 0.5f))) - 1f * p
                    wedge(pen, 4f + x, 4.6f, 4f + x, 19.4f, 15.3f + x, 12f, arriving, 2.25f)
                }
                val hit = hop(f, 0.2f, 0.3f)
                pen.begin(); pen.roundRect(16.7f + 0.9f * hit, 5f - 0.8f * hit, 20f + 0.9f * hit, 19f + 0.8f * hit, 1.5f); pen.fill()
            }
            "fullscreen" -> {
                // Four corners that open to the edges and fold through themselves to come back.
                val elbow = mix(7f, 3.2f, s) + 0.5f * p * (1f - 2f * active)
                val arm = mix(2.8f, 7.4f, s)
                pen.begin()
                for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) {
                    pen.moveTo(12f + x * arm, 12f + y * elbow)
                    pen.lineTo(12f + x * elbow, 12f + y * elbow)
                    pen.lineTo(12f + x * elbow, 12f + y * arm)
                }
                pen.stroke(W)
            }
            "seek-back", "seek-forward" -> {
                // Mirror the loop only. The digits keep their reading direction.
                pen.save()
                if (kind == "seek-back") pen.scale(-1f, 1f, 12f, 12f)
                pen.rotate(-22f * p + 26f * wobble(f, 0f, 0.7f), 12f, 12f)
                pen.begin(); pen.arc(12f, 12.7f, 8.65f, -18f, 288f); pen.stroke(W)
                arrow(pen, 12.4f, 4.05f, 2.45f, W)
                pen.restore()
                pen.begin(); pen.moveTo(7.5f, 11.1f); pen.lineTo(9.2f, 9.9f); pen.lineTo(9.2f, 15.7f); pen.stroke(1.65f)
                pen.begin(); pen.roundRect(12.1f, 9.8f, 16.1f, 15.8f, 2f); pen.stroke(1.65f)
            }
            "shuffle" -> {
                // Both states cross. Break the descending lane where it passes under the other one.
                val t = clamp01(s)
                pen.rotate(-9f * between(s), 12f, 12f)
                twinkle(pen, 3.8f, 12f, 3.05f, s)
                val dx = 0.6f * t + 0.8f * between(t)
                val weight = W + 0.25f * t
                pen.begin(); pen.moveTo(3f, 17.5f)
                pen.cubicTo(10f, 17.5f, 10.5f, 6.5f, 17.5f, 6.5f); pen.lineTo(19.8f + dx, 6.5f)
                pen.moveTo(3f, 6.5f); pen.quadTo(6f, 6.5f, 8.1f, 9.2f)
                pen.moveTo(12.5f, 14.8f); pen.quadTo(14.6f, 17.5f, 17.5f, 17.5f)
                pen.lineTo(19.8f + dx, 17.5f); pen.stroke(weight)
                for (i in 0..1) {
                    arrow(pen, 20.2f + dx, 6.5f + 11f * i, 2.85f, weight)
                }
            }
            "repeat", "repeat-one" -> {
                val t = clamp01(s)
                val weight = W + 0.15f * t
                pen.save(); pen.rotate(16f * between(t), 12f, 12f)
                for (i in 0..1) {
                    pen.begin(); pen.moveTo(3f, 13f + 1.2f * t); pen.lineTo(3f, 11f)
                    pen.quadTo(3f, 6f, 8f, 6f); pen.lineTo(17.6f, 6f); pen.stroke(weight)
                    arrow(pen, 17.9f, 6f, 2.65f, weight)
                    pen.rotate(180f, 12f, 12f)
                }
                pen.restore()
                if (kind == "repeat") twinkle(pen, 12f, 12f, 3.35f, s)
                if (kind == "repeat-one") {
                    val zoom = 0.8f + 0.27f * s + 0.15f * between(s)
                    pen.scale(zoom, zoom, 12f, 12f)
                    pen.begin(); pen.moveTo(10.8f, 10.9f); pen.lineTo(12.45f, 9.75f); pen.lineTo(12.45f, 14.25f); pen.stroke(1.7f)
                }
            }
            "github" -> {
                pen.scale(.88f, .88f, 12f, 12f)
                pen.begin(); pen.svgPath(GITHUB_MARK); pen.fill()
            }
            "history" -> {
                pen.begin(); pen.arc(12f, 12f, 8.8f, 199f, 307f); pen.stroke(W)
                pen.begin(); pen.moveTo(3.2f, 4.9f); pen.lineTo(3.2f, 9.4f); pen.lineTo(7.7f, 9.4f); pen.stroke(W)
                pen.rotate(-360f * outCubic(seg(f, 0f, 0.75f)) + 360f, 12f, 12f)
                pen.begin(); pen.moveTo(12f, 7.6f); pen.lineTo(12f, 12f); pen.lineTo(15.4f, 14.3f); pen.stroke(W)
            }
            "undo", "redo" -> {
                if (kind == "redo") pen.scale(-1f, 1f, 12f, 12f)
                val dash = -1.5f * hop(f, 0f, 0.4f) + 1f * p
                pen.begin(); pen.moveTo(3.9f + dash, 8.5f); pen.lineTo(14.4f, 8.5f); pen.cubicTo(18.6f, 8.5f, 20.8f, 10.5f, 20.8f, 14f)
                pen.cubicTo(20.8f, 17.5f, 18.6f, 19.5f, 14.4f, 19.5f); pen.lineTo(8.7f, 19.5f); pen.stroke(W)
                pen.begin(); pen.moveTo(7.6f + dash, 4.5f); pen.lineTo(3.6f + dash, 8.5f); pen.lineTo(7.6f + dash, 12.5f); pen.stroke(W)
            }
            "error", "alert", "info", "warning" -> {
                if (kind == "error" || kind == "info") {
                    pen.begin(); pen.circle(12f, 12f, 9f); pen.stroke(W)
                }
                if (kind == "warning") {
                    pen.begin(); pen.moveTo(10.1f, 5f); pen.quadTo(12f, 1.5f, 13.9f, 5f)
                    pen.lineTo(21f, 17.3f); pen.quadTo(22.8f, 20.5f, 19f, 20.5f)
                    pen.lineTo(5f, 20.5f); pen.quadTo(1.2f, 20.5f, 3f, 17.3f); pen.close(); pen.stroke(W)
                }
                if (kind == "info") pen.rotate(180f, 12f, 12f)
                if (kind == "alert") pen.scale(1.18f, 1.45f, 12f, 12f)
                val warn = kind == "warning"
                val top = if (warn) 9.5f else 7.5f
                val bottom = if (warn) 13.1f else 12.7f
                val dot = if (warn) 16.7f else 16.5f
                pen.begin(); pen.moveTo(12f, top); pen.lineTo(12f, bottom); pen.stroke(2.1f)
                pen.begin(); pen.circle(12f, dot, 1.2f); pen.fill()
            }
            "layers" -> {
                // The planes lift in sequence, keeping a clear gap between the edges.
                val y = 7.3f - 0.95f * hop(f, 0f, 0.36f)
                pen.begin(); pen.moveTo(3f, y); pen.lineTo(12f, y - 4.3f)
                pen.lineTo(21f, y); pen.lineTo(12f, y + 4.3f); pen.close(); pen.stroke(W)
                for (i in 0..1) {
                    val row = 12f + 4.6f * i - 0.85f * hop(f, 0.1f + 0.1f * i, 0.36f)
                    pen.begin(); pen.moveTo(3f, row); pen.lineTo(12f, row + 4.3f); pen.lineTo(21f, row)
                    pen.stroke(W, 0.86f - 0.22f * i)
                }
            }
            "font" -> {
                pen.begin(); pen.moveTo(4.9f, 19.6f); pen.lineTo(12f, 4.4f); pen.lineTo(19f, 19.6f); pen.moveTo(7.5f, 14.2f); pen.lineTo(16.5f, 14.2f)
                pen.stroke(2.1f)
            }
            "keyboard" -> {
                pen.begin(); pen.roundRect(2.2f, 5f, 21.8f, 19f, 3.2f); pen.fill(0.1f); pen.stroke(W)
                for (i in 0..3) { val x = 5f + i * 4f; pen.begin(); pen.roundRect(x, 8.9f, x + 2f, 10.9f, 0.7f); pen.fill(); }
                pen.begin(); pen.roundRect(7f, 13.4f, 17f, 15.4f, 1f); pen.fill()
            }
            "phone" -> {
                pen.begin(); pen.roundRect(6f, 2.5f, 18f, 21.5f, 3.3f); pen.fill(0.1f); pen.stroke(W)
                pen.begin(); pen.moveTo(10.2f, 17.8f); pen.lineTo(13.8f, 17.8f); pen.stroke(1.9f)
            }
            "folder" -> {
                pen.begin(); pen.moveTo(2.5f, 8f); pen.quadTo(2.5f, 4.5f, 6f, 4.5f)
                pen.lineTo(8.6f, 4.5f); pen.quadTo(9.8f, 4.5f, 10.8f, 5.6f); pen.lineTo(12.1f, 7f)
                pen.lineTo(18f, 7f); pen.quadTo(21.5f, 7f, 21.5f, 10.5f); pen.lineTo(21.5f, 16f)
                pen.quadTo(21.5f, 20f, 17.5f, 20f); pen.lineTo(6.5f, 20f); pen.quadTo(2.5f, 20f, 2.5f, 16f)
                pen.close(); pen.stroke(W)
                pen.begin(); pen.moveTo(3f, 10.7f); pen.lineTo(21f, 10.7f); pen.stroke(1.7f)
            }
            "volume", "volume-mute" -> {
                speaker(pen)
                if (kind == "volume-mute") {
                    pen.save(); pen.rotate(90f * outBack(seg(f, 0f, 0.55f)) - 90f, 18.1f, 12f)
                    pen.begin(); pen.moveTo(15.7f, 9.6f); pen.lineTo(20.5f, 14.4f); pen.moveTo(20.5f, 9.6f); pen.lineTo(15.7f, 14.4f); pen.stroke(W)
                    pen.restore()
                } else {
                    // state is the level: the near wave shows from 0, the far one fades in past half.
                    for (i in 0..1) {
                        val level = if (i == 0) min(1f, s * 3f) else clamp01(s * 2f - 1f)
                        if (level <= 0.01f) continue
                        pen.begin(); pen.arc(11.2f, 12f, if (i == 0) 5.3f else 9.2f, -42f * level, 84f * level); pen.stroke(W, level)
                    }
                }
            }
            "tab-home" -> {
                // The S itself. Held: full size, standing on a Corte floor. Arriving (f): it crouches,
                // springs up leaning into its own lean while its shadow shrinks, lands with a squash that
                // spreads the floor, and sways once before it stands still.
                val t = s; val mid = between(s)
                val crouch = hop(f, 0f, 0.26f); val stretch = hop(f, 0.12f, 0.22f)
                val air = hop(f, 0.12f, 0.46f); val land = hop(f, 0.52f, 0.2f); val sway = wobble(f, 0.62f, 0.38f)
                pen.save()
                pen.translate(12f + 0.4f * mid, 12f - 0.9f * t + 0.9f * crouch - 2.6f * air)
                pen.rotate(-7f * hop(f, 0.14f, 0.42f) + 3f * sway, 0f, 6.2f)
                pen.scale(1f + 0.1f * crouch - 0.07f * stretch + 0.09f * land, 1f - 0.13f * crouch + 0.12f * stretch - 0.11f * land, 0f, 6.2f)
                val k = mix(0.95f, 1.03f, t) * (1f - 0.05f * p)
                pen.scale(k * (1f + 0.08f * mid), k * (1f - 0.06f * mid), 0f, 0f)
                pen.scale(S_SCALE, S_SCALE, 0f, 0f)
                pen.translate(-503f, -511f)
                pen.begin(); pen.svgPath(S_MARK); pen.fill()
                pen.restore()
                twinkle(pen, 4.7f, 5.15f, 3.05f, t)
                val floor = clamp01(t * 1.35f - 0.35f)
                val spread = floor * (1f - 0.42f * air + 0.24f * land)
                if (floor > 0.01f && spread > 0.16f) {
                    slab(pen, 12f - 5.4f * spread, 12f + 5f * spread, 19.8f, 1.65f, true, true, 0.8f)
                    pen.fill(floor * (0.55f - 0.25f * air + 0.3f * land))
                }
            }
            "tab-library" -> {
                // Two record spines and an LP sliding off the shelf.
                val tuck = hop(f, 0f, 0.29f)
                val roll = hop(f, 0.14f, 0.48f)
                val rock = wobble(f, 0.31f, 0.67f)
                val t = clamp01(s)
                val cx = 16.1f + 0.35f * t - 0.45f * tuck + 0.45f * roll
                val cy = 13.6f - t - 1.65f * roll
                pen.begin(); pen.moveTo(3f, 4f); pen.lineTo(3f, 19.8f); pen.stroke(2.2f)
                pen.save(); pen.rotate(-5f * tuck + 4f * rock - 5f * t, 7f, 19.8f)
                pen.begin(); pen.moveTo(7f, 5.8f); pen.lineTo(7f, 19.8f); pen.stroke(2.2f); pen.restore()
                pen.begin(); pen.circle(cx, cy, 5.45f); pen.stroke(W)
                if (t > 0f) pen.fill(0.24f * t)
                pen.begin(); pen.circle(cx, cy, 1.45f + 0.2f * t); pen.fill()
                twinkle(pen, 11.75f, 4.1f, 2.7f, s)
                val light = max(t, roll)
                if (light > 0f) {
                    pen.begin(); pen.arc(cx, cy, 3.2f, 195f + 360f * inOut(seg(f, 0.1f, 0.8f)), 62f); pen.stroke(1.25f, light)
                }
            }
            "stardust" -> {
                pen.rotate(12f * s, 12f, 12f)
                star(pen, 10f, 12.7f, 7.9f + 1.45f * hop(f, 0f, 0.35f)); pen.fill()
                star(pen, 18.6f, 5.1f, 3.35f + 0.95f * hop(f, 0.18f, 0.35f)); pen.fill()
                pen.begin(); pen.circle(18.7f, 18.7f, 1.5f + 0.55f * hop(f, 0.31f, 0.38f)); pen.fill()
            }
            "aurora", "silk", "caustics" -> {
                val phase = 2.6f * wobble(f, 0f, 0.78f)
                if (kind == "caustics") twinkle(pen, 17.8f, 6.15f, 3.4f, s)
                if (kind == "aurora" || kind == "silk") pen.rotate(-12f * s, 12f, 12f)
                if (kind == "aurora") {
                    for (i in 0..2) {
                        val y = 6.6f + i * 5.4f; val sh = phase * (1f - i * 0.3f)
                        pen.begin(); pen.moveTo(3.2f, y + 1.5f); pen.cubicTo(8.2f + sh, y - 2.8f, 13.2f + sh, y + 4f, 20.8f, y - 0.6f)
                        pen.stroke(2.15f, AURORA[i])
                    }
                } else if (kind == "silk") {
                    // A ribbon folding back on itself.
                    pen.begin(); pen.moveTo(3f, 10.3f); pen.cubicTo(6f + phase, 3f, 21f, 2.9f, 17f, 8.6f)
                    pen.cubicTo(14f, 12.4f, 5f, 12f, 5f, 16.6f); pen.cubicTo(5f, 20.9f, 17f - phase, 19.3f, 21f, 12.8f)
                    pen.stroke(2.15f)
                } else {
                    pen.begin(); pen.moveTo(2.5f, 12f); pen.cubicTo(5.8f, 3f + phase, 8.7f, 3f + phase, 12f, 12f)
                    pen.cubicTo(15.3f, 21f - phase, 18.2f, 21f - phase, 21.5f, 12f); pen.stroke(2.1f)
                }
            }
            "neon" -> {
                val flick = 1f - 0.55f * hop(f, 0.05f, 0.12f) + 0.35f * hop(f, 0.2f, 0.2f)
                pen.begin(); pen.moveTo(3f, 13f); pen.lineTo(7f, 13f); pen.lineTo(10f, 5f); pen.lineTo(14f, 19f); pen.lineTo(17f, 11f); pen.lineTo(21f, 11f)
                pen.stroke(4.8f + 1.2f * active, (0.18f + 0.16f * active) * flick); pen.stroke(2.15f, min(1f, flick))
            }
            "ember" -> {
                twinkle(pen, 19.65f, 5.25f, 2.75f, s)
                val flick = hop(f, 0f, 0.3f) - 0.5f * hop(f, 0.3f, 0.3f)
                pen.scale(1f - 0.05f * flick, 1f + 0.12f * flick, 12f, 20.2f)
                pen.begin(); pen.moveTo(10.6f, 2.4f)
                pen.cubicTo(11.7f, 8f, 4.6f, 10f, 4.6f, 15f)
                pen.cubicTo(4.6f, 18.5f, 7.5f, 21.4f, 12f, 21.4f)
                pen.cubicTo(17.5f, 21.4f, 21f, 16.6f, 18.6f, 10.6f)
                pen.quadTo(17.8f, 12.5f, 16.1f, 13.1f)
                pen.cubicTo(17.7f, 8.1f, 14.9f, 4f, 10.6f, 2.4f); pen.close()
                // Opposite winding punches the smaller flame through the silhouette.
                pen.moveTo(12f, 19.2f); pen.cubicTo(10.5f, 19.2f, 9.4f, 18.2f, 9.4f, 16.7f)
                pen.quadTo(9.4f, 14.8f, 12.6f, 11.5f)
                pen.cubicTo(12.2f, 14.5f, 14.6f, 15.1f, 14.6f, 16.8f)
                pen.quadTo(14.6f, 19.2f, 12f, 19.2f); pen.close(); pen.fill()
            }
            "refraction" -> {
                twinkle(pen, 20.25f, 4f, 2.7f, s)
                pen.rotate(7f * wobble(f, 0f, 0.7f), 12f, 12f)
                pen.begin(); pen.moveTo(2.8f, 9.4f); pen.lineTo(7.2f, 4f); pen.lineTo(16.8f, 4f); pen.lineTo(21.2f, 9.4f)
                pen.lineTo(12f, 19.8f); pen.close(); pen.fill(0.2f + 0.24f * active); pen.stroke(2f)
                pen.begin()
                pen.moveTo(2.8f, 9.4f); pen.lineTo(21.2f, 9.4f)
                pen.moveTo(7.2f, 4f); pen.lineTo(12f, 9.4f); pen.lineTo(16.8f, 4f)
                pen.moveTo(12f, 9.4f); pen.lineTo(12f, 19.8f)
                pen.stroke(1.4f, 0.58f)
            }
        }
        pen.restore()
    }

    private val EQ_KNOB = floatArrayOf(14.5f, 8f, 12f)
    private val PLAYING = floatArrayOf(8f, 15f, 11f, 6f)
    private val AURORA = floatArrayOf(1f, 0.8f, 0.6f)
    private val COLUMNS = floatArrayOf(10f, 16f, 12f)
    private val PLAYLIST_HEADS = floatArrayOf(20.8f, 12.6f, 9.7f)

    private const val DIAGONAL = .70710677f
    private const val S_SCALE = 20.2f / 610f

    /** GitHub's mark, in its own 24-unit box. */
    const val GITHUB_MARK = "M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12"
    /** assets/images/icon.png traced in its 1024 space, centred on (503, 511). */
    const val S_MARK = "M198 510C250 508 280 500 300 490C380 440 430 340 580 320L808 320L715 400C700 412 680 418 660 418" +
        "L515 418C470 418 452 448 458 470C462 486 478 493 495 493L690 493C715 495 722 515 715 535" +
        "C700 570 650 640 560 680C520 698 470 702 430 702L232 702L365 592L490 592C540 592 568 565 572 540" +
        "C574 522 560 512 540 512L198 512Z"

    /** A chevron: winds back, dashes forward stretched thin, then recoils softly before settling. */
    private fun chevron(pen: IconPen, p: Float, f: Float) {
        val go = windup(f, 0f, 0.45f)
        val x = -0.9f * p + 2.8f * go - 0.55f * hop(f, 0.45f, 0.25f)
        val reach = 1.2f * max(0f, go)
        pen.begin(); pen.moveTo(9f + x - reach, 5.4f + reach * 0.5f); pen.lineTo(15f + x, 12f); pen.lineTo(9f + x - reach, 18.6f - reach * 0.5f)
        pen.stroke(2.1f)
    }

    private fun arrow(pen: IconPen, x: Float, y: Float, r: Float, weight: Float) {
        pen.begin(); pen.moveTo(x - r, y - r); pen.lineTo(x, y); pen.lineTo(x - r, y + r); pen.stroke(weight)
    }

    /** A rounded lead-in and a cut following the S terminal. */
    private fun trackLine(pen: IconPen, x: Float, end: Float, y: Float, h: Float) {
        val r = h / 2f
        pen.begin(); pen.arc(x + r, y, r, 90f, 180f)
        pen.lineTo(end, y - r); pen.lineTo(end - CUT * h, y + r); pen.close(); pen.fill()
    }

    private fun slab(pen: IconPen, x0: Float, x1: Float, y: Float, h: Float, cutLeft: Boolean, cutRight: Boolean, ratio: Float = CUT) {
        val k = h * ratio
        pen.begin(); pen.moveTo(x0 + (if (cutLeft) k else 0f), y); pen.lineTo(x1, y)
        pen.lineTo(x1 - (if (cutRight) k else 0f), y + h); pen.lineTo(x0, y + h); pen.close()
    }

    /** Pure-fill polygon with smooth quadratic corner fillets (zero double-alpha stroke halo). */
    private fun roundedPoly(pen: IconPen, pts: FloatArray, r: Float, opacity: Float = 1f) {
        val n = pts.size / 2
        pen.begin()
        for (i in 0 until n) {
            val pi = ((i - 1 + n) % n) * 2
            val ci = i * 2
            val ni = ((i + 1) % n) * 2
            val px = pts[pi]; val py = pts[pi + 1]
            val cx = pts[ci]; val cy = pts[ci + 1]
            val nx = pts[ni]; val ny = pts[ni + 1]
            val d1 = hypot(px - cx, py - cy)
            val d2 = hypot(nx - cx, ny - cy)
            val c = min(r, min(d1 * .45f, d2 * .45f))
            val ax = cx + ((px - cx) / d1) * c; val ay = cy + ((py - cy) / d1) * c
            val bx = cx + ((nx - cx) / d2) * c; val by = cy + ((ny - cy) / d2) * c
            if (i == 0) pen.moveTo(ax, ay) else pen.lineTo(ax, ay)
            pen.quadTo(cx, cy, bx, by)
        }
        pen.close(); pen.fill(opacity)
    }

    private fun wedge(pen: IconPen, ax: Float, ay: Float, bx: Float, by: Float, tipX: Float, tipY: Float, opacity: Float = 1f, radius: Float = 1.25f) {
        roundedPoly(pen, floatArrayOf(ax, ay, tipX, tipY, bx, by), radius, opacity)
    }

    private fun speaker(pen: IconPen) {
        pen.begin(); pen.moveTo(3.8f, 8.3f); pen.lineTo(6.2f, 8.3f); pen.lineTo(10.6f, 4.6f)
        pen.quadTo(12f, 3.5f, 12f, 5.4f); pen.lineTo(12f, 18.6f)
        pen.quadTo(12f, 20.5f, 10.6f, 19.4f); pen.lineTo(6.2f, 15.7f); pen.lineTo(3.8f, 15.7f)
        pen.quadTo(2.1f, 15.7f, 2.1f, 14f); pen.lineTo(2.1f, 10f); pen.quadTo(2.1f, 8.3f, 3.8f, 8.3f)
        pen.close(); pen.fill()
    }

    private fun notehead(pen: IconPen, cx: Float, cy: Float) {
        pen.save(); pen.translate(cx, cy); pen.rotate(-18f, 0f, 0f); pen.scale(1f, 0.78f, 0f, 0f)
        pen.begin(); pen.circle(0f, 0f, 3.52f); pen.fill(); pen.restore()
    }

    private fun heart(pen: IconPen) {
        pen.moveTo(12f, 6.6f)
        pen.cubicTo(8.8f, 2f, 2.6f, 4f, 2.6f, 9.3f)
        pen.cubicTo(2.6f, 13.9f, 7.4f, 17.8f, 11.1f, 20f)
        pen.quadTo(12f, 20.55f, 12.9f, 20f)
        pen.cubicTo(16.6f, 17.8f, 21.4f, 13.9f, 21.4f, 9.3f)
        pen.cubicTo(21.4f, 4f, 15.2f, 2f, 12f, 6.6f); pen.close()
    }

    // A four-point glint opens from its centre and tucks back into the glyph on release.
    private fun twinkle(pen: IconPen, x: Float, y: Float, r: Float, state: Float) {
        if (state <= 0f) return
        val t = clamp01(state)
        val size = r * (t + 0.45f * between(t) + 1.35f * (state - t))
        pen.save(); pen.rotate(-55f * (1f - t), x, y)
        pen.begin(); sparkPath(pen, x, y, size); pen.fill(t)
        pen.restore()
    }

    private fun sparkPath(pen: IconPen, x: Float, y: Float, r: Float) {
        val c = 0.24f * r
        pen.moveTo(x, y - r)
        pen.quadTo(x + c, y - c, x + r, y); pen.quadTo(x + c, y + c, x, y + r)
        pen.quadTo(x - c, y + c, x - r, y); pen.quadTo(x - c, y - c, x, y - r); pen.close()
    }

    private fun star(pen: IconPen, x: Float, y: Float, r: Float) {
        pen.begin(); pen.moveTo(x, y - r)
        pen.quadTo(x + r * .16f, y - r * .16f, x + r, y); pen.quadTo(x + r * .16f, y + r * .16f, x, y + r)
        pen.quadTo(x - r * .16f, y + r * .16f, x - r, y); pen.quadTo(x - r * .16f, y - r * .16f, x, y - r); pen.close()
    }

    private fun outCubic(u: Float) = 1f - (1f - u) * (1f - u) * (1f - u)
    private fun inOut(u: Float): Float { if (u < .5f) return 4f * u * u * u; val v = -2f * u + 2f; return 1f - v * v * v / 2f }
    private fun outBack(u: Float): Float { val c = 1.7f; val v = u - 1f; return 1f + (c + 1f) * v * v * v + c * v * v }
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun clamp01(v: Float) = v.coerceIn(0f, 1f)
    /** 0 at both ends of a state change and 1 halfway: motion that only exists while an icon changes pose. */
    private fun between(s: Float): Float { val t = clamp01(s); return 4f * t * (1f - t) }
    /** Pulls back before it goes: a dip below zero, then the hop. Zero outside its beat. */
    private fun windup(f: Float, start: Float, duration: Float) = hop(f, start + duration * .3f, duration * .7f) - .35f * hop(f, start, duration * .3f)
}
