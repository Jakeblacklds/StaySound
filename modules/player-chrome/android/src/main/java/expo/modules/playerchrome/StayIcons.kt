package expo.modules.playerchrome

import expo.modules.playerchrome.TabBeats.hop
import expo.modules.playerchrome.TabBeats.seg
import expo.modules.playerchrome.TabBeats.wobble
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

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
 * "Corte": built from the S logo's construction, not its motion. Solid and upright, slabs like the
 * S's bars, ends sliced on the logo's 40° cut where a cut says something; only the S itself leans.
 *
 * How an icon moves depends on its [role]: "state" icons hold the pose [draw]'s state gives them
 * (selected tab, shuffle on, loved) for as long as it lasts; "action" icons play [ANIMATED]'s
 * flourish once per tap and complete it; "morph" turns play into pause; "still" never moves.
 */
object StayIcons {
    const val W = 2.4f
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
        "sync", "spinner", "undo", "redo",
        // The one mark that is not ours: it has to be recognised, so it keeps its own shape.
        "github",
    )
    /** What each icon's motion means. Kinds not listed are actions. */
    private val ROLES = mapOf(
        // Held poses: a tab while its screen is open, a toggle while it is on.
        "tab-home" to "state", "tab-library" to "state", "tab-search" to "state", "tab-playlists" to "state",
        "heart" to "state", "shuffle" to "state", "repeat" to "state", "repeat-one" to "state", "check-circle" to "state",
        "circle" to "state", "mic" to "state", "volume" to "state", "playing" to "state",
        "play-pause" to "morph",
        "drag" to "still", "error" to "still", "alert" to "still", "warning" to "still", "info" to "still", "spinner" to "still",
        "keyboard" to "still", "phone" to "still", "folder" to "still", "github" to "still", "font" to "still",
    )
    fun role(kind: String): String = ROLES[kind] ?: "action"
    /** Kinds that play their flourish once per tap. State, morph and still icons never do. */
    val ANIMATED = KINDS.filter { role(it) == "action" }.toSet()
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
        // Every icon gives a little under the finger; still marks don't.
        val squash = if (role(kind) == "still") 0f else p
        pen.scale(1f - .08f * squash, 1f - .08f * squash, 12f, 12f)
        when (kind) {
            "back" -> { pen.scale(-1f, 1f, 12f, 12f); chevron(pen, p, f) }
            "forward" -> chevron(pen, p, f)
            "down" -> {
                val y = 1f * p + 2.4f * hop(f, 0f, .4f) - .6f * hop(f, .4f, .25f)
                pen.begin(); pen.moveTo(5f, 9f + y); pen.lineTo(12f, 16f + y); pen.lineTo(19f, 9f + y); pen.stroke(2.6f)
            }
            "close", "add" -> {
                pen.rotate(90f * outBack(seg(f, 0f, .55f)) - 90f, 12f, 12f)
                pen.begin()
                if (kind == "close") { pen.moveTo(6f, 6f); pen.lineTo(18f, 18f); pen.moveTo(18f, 6f); pen.lineTo(6f, 18f) }
                else { pen.moveTo(12f, 4.2f); pen.lineTo(12f, 19.8f); pen.moveTo(4.2f, 12f); pen.lineTo(19.8f, 12f) }
                pen.stroke(2.6f)
            }
            "more", "more-vertical" -> {
                if (kind == "more-vertical") pen.rotate(90f, 12f, 12f)
                // A wave runs through the dots: each squashes, jumps and lands in turn.
                for (i in 0..2) {
                    val jump = hop(f, .08f + i * .1f, .32f); val land = hop(f, .32f + i * .1f, .16f)
                    val y = -3.6f * jump; val sq = .3f * land - .18f * jump
                    pen.begin(); pen.roundRect(5f + i * 7f - 2.3f * (1f + sq), 12f + y - 2.3f * (1f - sq), 5f + i * 7f + 2.3f * (1f + sq), 12f + y + 2.3f * (1f - sq), 2.3f * (1f - kotlin.math.abs(sq)))
                    pen.fill()
                }
            }
            "check" -> {
                pen.begin(); pen.moveTo(4.6f, 12.8f); pen.lineTo(9.8f, 18f); pen.lineTo(19.8f, 6.4f)
                pen.strokeTrim(2.7f, outCubic(seg(f, 0f, .45f)))
            }
            "check-circle", "circle" -> {
                // Ticking a box: the disc fills in and its check draws on, and both stay.
                pen.begin(); pen.circle(12f, 12f, 9.2f)
                if (s > 0f) pen.fill(.24f * clamp01(s))
                pen.stroke(W)
                if (kind == "check-circle") {
                    pen.begin(); pen.moveTo(7.6f, 12.4f); pen.lineTo(10.8f, 15.6f); pen.lineTo(16.6f, 8.8f)
                    pen.strokeTrim(2.6f, clamp01(s))
                }
            }
            "search" -> {
                // The lens sweeps a small circle, the way an eye scans a page, and settles.
                val dx = 1.6f * wobble(f, 0f, .75f) - .6f * p; val dy = -1.2f * hop(f, 0f, .5f)
                lens(pen, 10.4f + dx, 10.4f + dy, 6.2f, 0f)
            }
            "settings" -> {
                for (i in 0..1) {
                    val y = if (i == 0) 7.2f else 16.8f
                    pen.begin(); pen.roundRect(2.4f, y - 1.2f, 21.6f, y + 1.2f, 1.2f); pen.fill(.45f)
                    val x = SLIDER_KNOB[i] + 3f * wobble(f, i * .12f, .7f) * (if (i == 0) 1f else -1f)
                    pen.begin(); pen.circle(x, y, 3.4f); pen.fill()
                }
            }
            "equalizer" -> {
                for (i in 0..2) {
                    val x = 6f + i * 6f
                    pen.begin(); pen.roundRect(x - 1.1f, 3.4f, x + 1.1f, 20.6f, 1.1f); pen.fill(.45f)
                    val y = EQ_KNOB[i] + 3f * wobble(f, i * .1f, .7f) * (if (i == 1) 1f else -1f)
                    pen.begin(); pen.circle(x, y, 2.9f); pen.fill()
                }
            }
            "refresh" -> {
                pen.rotate(360f * outCubic(seg(f, 0f, .7f)) - 360f + 30f * p, 12f, 12f)
                pen.begin(); pen.arc(12f, 12f, 7.4f, -50f, 272f); pen.stroke(2.6f)
                arrowOnCircle(pen, 12f, 12f, 7.4f, 230f, 1.1f)
            }
            "sync" -> {
                // Two half-loops chasing each other; the pair turns half a lap on release.
                pen.rotate(180f * outCubic(seg(f, 0f, .7f)) - 180f + 24f * p, 12f, 12f)
                for (start in floatArrayOf(200f, 20f)) {
                    pen.begin(); pen.arc(12f, 12f, 7.2f, start, 118f); pen.stroke(2.5f)
                    arrowOnCircle(pen, 12f, 12f, 7.2f, start + 124f, .95f)
                }
            }
            "spinner" -> {
                pen.begin(); pen.arc(12f, 12f, 8.2f, -90f, 270f); pen.stroke(2.5f)
                pen.begin(); pen.circle(20.2f, 12f, 1.6f); pen.fill()
            }
            "download" -> {
                // Lifts, then drops hard onto its slab, which squashes under the landing and springs back.
                val drop = 1.2f * p + 4.2f * windup(f, 0f, .42f)
                val land = hop(f, .3f, .3f)
                val stretch = 1f + .25f * maxOf(0f, windup(f, 0f, .42f))
                pen.begin(); pen.roundRect(10.4f, 11.2f + drop - 8.4f * stretch, 13.6f, 11.2f + drop, .8f); pen.fill()
                wedge(pen, 5.8f - land, 10.2f + drop, 18.2f + land, 10.2f + drop, 12f, 17f + drop - .8f * land)
                slab(pen, 3f - 1.6f * land, 21f + 1.6f * land, 18.6f + 1.1f * land, 2.8f - .9f * land, true, true); pen.fill()
            }
            "heart" -> {
                // Loved: it swells past full, beats once on the way and settles filled, a size larger; it stays.
                val t = clamp01(s); val mid = between(s)
                val beat = .92f + .08f * s + .16f * mid
                pen.rotate(-8f * mid, 12f, 20.4f)
                pen.scale(beat, beat, 12f, 12.4f)
                pen.begin(); heart(pen)
                if (t > 0f) pen.fill(t)
                pen.stroke(W)
            }
            "trash" -> {
                val lift = hop(f, 0f, .5f)
                pen.save(); pen.translate(0f, -2.2f * lift); pen.rotate(-14f * lift, 4f, 6.4f)
                pen.begin(); pen.roundRect(3.6f, 5.2f, 20.4f, 7.6f, 1.2f); pen.fill()
                pen.begin(); pen.roundRect(9.4f, 2.6f, 14.6f, 5.6f, 1f); pen.fill()
                pen.restore()
                pen.begin(); pen.moveTo(5.6f, 9.2f); pen.lineTo(18.4f, 9.2f); pen.lineTo(17.2f, 19.8f); pen.quadTo(17f, 21.4f, 15.4f, 21.4f)
                pen.lineTo(8.6f, 21.4f); pen.quadTo(7f, 21.4f, 6.8f, 19.8f); pen.close(); pen.fill()
            }
            "drag" -> {
                pen.begin(); pen.roundRect(4.4f, 7.6f, 19.6f, 10.2f, 1.3f); pen.roundRect(4.4f, 13.8f, 19.6f, 16.4f, 1.3f); pen.fill()
            }
            "queue" -> {
                // "This one, then these": the wedge kicks forward and the rows cascade up behind it.
                val kick = 3f * windup(f, 0f, .4f) - .8f * p
                wedge(pen, 2.6f + kick, 4f, 2.6f + kick, 11.4f, 9.6f + kick * 1.25f, 7.7f)
                QUEUE_ROWS.forEachIndexed { i, (x0, y0, y1, o) ->
                    val up = hop(f, .12f + i * .09f, .36f); val dx = if (i == 0) 1.6f * hop(f, .08f, .3f) else 0f
                    pen.begin(); pen.roundRect(x0 + dx, y0 - 2f * up, 21.6f, y1 - 2f * up, 1.6f); pen.fill(o + (1f - o) * up)
                }
            }
            "playlist", "playlist-add" -> {
                // The S's slabs, cut on the logo's angle, with the record they belong to.
                val rows = if (kind == "playlist") 3 else 2
                for (i in 0 until rows) {
                    val head = PLAYLIST_HEADS[i] + 1.6f * wobble(f, i * .09f, .6f) - 1.2f * p
                    slab(pen, 2.4f, head, 4.6f + i * 5.8f, 3.2f, false, true); pen.fill()
                }
                if (kind == "playlist") disc(pen, 17.6f, 17.6f, 3.9f, 360f * outCubic(seg(f, .1f, .7f)))
                else {
                    pen.save(); pen.rotate(90f * outBack(seg(f, 0f, .55f)) - 90f, 17.6f, 17.6f)
                    pen.begin(); pen.moveTo(17.6f, 13.4f); pen.lineTo(17.6f, 21.8f); pen.moveTo(13.4f, 17.6f); pen.lineTo(21.8f, 17.6f)
                    pen.stroke(2.6f); pen.restore()
                }
            }
            "lyrics" -> {
                // The karaoke line: the sung part is lit and ends on a slice; a tap sings the line through and
                // the next lines light up after it, then the verse settles back.
                val sweep = 14.4f + 4.4f * hop(f, 0f, .55f) - .8f * p
                pen.begin(); pen.roundRect(2.4f, 4.2f, 21.6f, 9.6f, 2.7f); pen.fill(.35f)
                pen.begin(); pen.moveTo(5.1f, 4.2f); pen.lineTo(sweep, 4.2f); pen.lineTo(sweep - 4.5f, 9.6f); pen.lineTo(5.1f, 9.6f)
                pen.arc(5.1f, 6.9f, 2.7f, 90f, 180f); pen.close(); pen.fill()
                val second = hop(f, .25f, .4f); val third = hop(f, .4f, .4f)
                pen.begin(); pen.roundRect(2.4f, 12.8f - .8f * second, 17.2f + 1.6f * second, 15.8f - .8f * second, 1.5f); pen.fill(.35f + .65f * second)
                pen.begin(); pen.roundRect(2.4f, 18.4f - .8f * third, 12.4f + 1.6f * third, 21.4f - .8f * third, 1.5f); pen.fill(.35f + .65f * third)
            }
            "disc" -> {
                pen.begin(); pen.circle(12f, 12f, 8.4f); pen.stroke(2.6f)
                pen.begin(); pen.circle(12f, 12f, 2.6f); pen.fill()
                pen.begin(); pen.arc(12f, 12f, 5.4f, 205f + 720f * outCubic(seg(f, 0f, .85f)), 70f); pen.stroke(1.8f, .65f)
            }
            "artist" -> {
                val bob = -1.6f * hop(f, 0f, .34f) + .5f * hop(f, .34f, .2f)
                pen.begin(); pen.circle(12f, 7.6f + bob, 4.2f); pen.fill()
                pen.begin(); pen.moveTo(3.8f, 21f); pen.cubicTo(4.4f, 16f, 7.8f, 13.6f, 12f, 13.6f)
                pen.cubicTo(16.2f, 13.6f, 19.6f, 16f, 20.2f, 21f); pen.close(); pen.solid(1.6f)
            }
            "music" -> {
                val air = hop(f, 0f, .42f); val land = hop(f, .42f, .2f)
                pen.translate(0f, -3f * air)
                pen.scale(1f + .08f * land, 1f - .12f * land, 12f, 20.4f)
                pen.begin(); pen.roundRect(13f, 3.4f, 15.6f, 17.6f, 1f); pen.fill()
                slab(pen, 13f, 20.2f, 3.4f, 3.6f, false, true); pen.fill()
                pen.begin(); pen.circle(10.4f, 17.6f, 4f); pen.fill()
            }
            "mic" -> {
                // Recording: the capsule fills, and stays filled while the mic is live.
                pen.begin(); pen.roundRect(8.6f, 2.6f, 15.4f, 14.2f, 3.4f); pen.fill(.25f + .75f * clamp01(s)); pen.stroke(W)
                pen.begin(); pen.moveTo(5.4f, 10.8f); pen.quadTo(5.4f, 17.8f, 12f, 17.8f); pen.quadTo(18.6f, 17.8f, 18.6f, 10.8f); pen.stroke(W)
                pen.begin(); pen.roundRect(10.8f, 17.4f, 13.2f, 21.6f, .8f); pen.fill()
                slab(pen, 7.6f, 16.4f, 19.8f, 2.2f, true, true); pen.fill()
            }
            "edit" -> {
                pen.rotate(-12f * wobble(f, 0f, .7f), 5f, 19f)
                pen.begin(); pen.moveTo(15f, 3.8f); pen.lineTo(20.2f, 9f); pen.lineTo(9.4f, 19.8f); pen.lineTo(4.2f, 19.8f)
                pen.lineTo(4.2f, 14.6f); pen.close(); pen.solid(1.4f)
                slab(pen, 4.2f, 20f, 21f, 1.8f, false, true); pen.fill(.5f)
            }
            "playing" -> {
                // The now-playing bars stand up while the track plays and lie low when it pauses.
                for (i in 0..2) {
                    val x = 4.2f + i * 5.8f
                    val h = mix(3.2f, PLAYING[i], clamp01(s)) * (1f + .25f * wobble(f, i * .08f, .6f))
                    pen.begin(); pen.roundRect(x, 20.4f - h, x + 3.6f, 20.4f, 1.2f); pen.fill()
                }
            }
            "columns" -> {
                for (i in 0..2) {
                    val x = 4.2f + i * 5.8f
                    val h = COLUMNS[i] * (1f + .25f * wobble(f, i * .08f, .6f))
                    pen.begin(); pen.roundRect(x, 20.4f - h, x + 3.6f, 20.4f, 1.2f); pen.fill(.55f + .45f * (i % 2))
                }
            }
            "play", "pause" -> {
                val go = windup(f, 0f, .4f)
                pen.translate(-p + 2f * go, 0f)
                pen.scale(1f + .1f * maxOf(0f, go), 1f - .08f * maxOf(0f, go), 12f, 12f)
                pen.begin()
                if (kind == "play") { pen.moveTo(6f, 4.2f); pen.lineTo(20.2f, 12f); pen.lineTo(6f, 19.8f); pen.close(); pen.solid(2.4f) }
                else { pen.roundRect(5.2f, 4.4f, 10.2f, 19.6f, 1.4f); pen.roundRect(13.8f, 4.4f, 18.8f, 19.6f, 1.4f); pen.fill() }
            }
            "play-pause" -> {
                // The wedge splits into two slabs (state 0 = play, 1 = pause); the host's spring may overshoot.
                pen.save()
                // Elastic on the way: it squashes wide mid-morph and springs back to size.
                val mid = between(s)
                pen.scale((1f - .08f * p) * (1f + .12f * mid), (1f - .08f * p) * (1f - .1f * mid), 12f, 12f)
                for (half in 0..1) {
                    pen.begin()
                    for (corner in 0..3) {
                        val i = half * 8 + corner * 2
                        val x = mix(PLAY_QUADS[i], PAUSE_QUADS[i], s)
                        val y = mix(PLAY_QUADS[i + 1], PAUSE_QUADS[i + 1], s)
                        if (corner == 0) pen.moveTo(x, y) else pen.lineTo(x, y)
                    }
                    pen.close(); pen.solid(2.4f)
                }
                pen.restore()
            }
            "next", "previous" -> {
                if (kind == "previous") pen.scale(-1f, 1f, 12f, 12f)
                // Skip: the wedge winds back, then runs out through the bar stretched long, the bar takes the
                // hit, and a fresh wedge slides in behind. At f = 0 only the leaving wedge shows, at rest only
                // the arriving one: both poses match.
                val run = seg(f, .08f, .36f)
                val out = 6.4f * outCubic(run) - 1.6f * hop(f, 0f, .12f) - 1.2f * p
                val stretch = 1f + .32f * hop(f, .08f, .36f)
                val leaving = 1f - seg(f, .12f, .3f)
                if (leaving > .01f) wedge(pen, 3.8f + out, 5f + 1.4f * (stretch - 1f), 3.8f + out, 19f - 1.4f * (stretch - 1f), 3.8f + out + 10.8f * stretch, 12f, leaving)
                val arriving = seg(f, .34f, .2f)
                if (arriving > .01f) {
                    val x = -7f * (1f - outBack(seg(f, .34f, .5f))) - 1.2f * p
                    wedge(pen, 3.8f + x, 5f, 3.8f + x, 19f, 14.6f + x, 12f, arriving)
                }
                val hit = hop(f, .2f, .3f)
                pen.begin(); pen.roundRect(16.2f + 1.2f * hit, 4.6f - 1.4f * hit, 19.8f + 1.2f * hit, 19.4f + 1.4f * hit, 1.2f); pen.fill()
            }
            "seek-back", "seek-forward" -> {
                // Ten seconds either way: a loop that kicks round with the digits riding inside.
                // Only the loop mirrors for seek-back; the digits must still read "10".
                pen.save()
                if (kind == "seek-back") pen.scale(-1f, 1f, 12f, 12f)
                pen.rotate(-26f * p + 30f * wobble(f, 0f, .7f), 12f, 12f)
                pen.begin(); pen.arc(12f, 12f, 8.4f, -5f, 290f); pen.stroke(2.4f)
                arrowOnCircle(pen, 12f, 12f, 8.4f, 291f, 1f)
                pen.restore()
                pen.begin(); pen.roundRect(8f, 9f, 10.2f, 15.2f, .8f); pen.fill()
                pen.begin(); pen.circle(14.2f, 12.1f, 2.35f); pen.stroke(2f)
            }
            "shuffle" -> {
                // Off: two lanes run straight, in order. On: they cross, and stay crossed while it's on.
                // While switching the lanes bow out and the arrowheads overshoot forward.
                val mid = between(s)
                for (lane in 0..1) {
                    val from = if (lane == 0) 17f else 7f; val to = mix(from, if (lane == 0) 7f else 17f, s)
                    val bow = (if (lane == 0) 3f else -3f) * mid; val head = 17.6f + 1.4f * mid
                    pen.begin(); pen.moveTo(2.6f, from); pen.cubicTo(9.4f, from + bow, 11f, to + bow, head, to); pen.stroke(2.8f)
                    wedge(pen, head - .2f, to - 3.4f, head - .2f, to + 3.4f, head + 4.2f, to)
                }
            }
            "repeat", "repeat-one" -> {
                // Off: the loop stands open. On: its arrow runs on round and closes the gap, and holds there;
                // the whole loop swings round on the way.
                val t = clamp01(s)
                pen.save(); pen.rotate(60f * between(s), 12f, 12f)
                pen.begin()
                val from = .22f; val to = from + mix(.7f, .9f, t)
                for (i in 0..LOOP_SAMPLES) {
                    val (x, y) = loopPoint(from + (to - from) * i / LOOP_SAMPLES)
                    if (i == 0) pen.moveTo(x, y) else pen.lineTo(x, y)
                }
                pen.stroke(2.6f)
                val (hx, hy, angle) = loopPoint(to)
                pen.save(); pen.translate(hx, hy); pen.rotate(angle, 0f, 0f)
                pen.begin(); pen.moveTo(-1.4f, -3.4f); pen.lineTo(3.4f, 0f); pen.lineTo(-1.4f, 3.4f); pen.close(); pen.solid(1.4f)
                pen.restore()
                pen.restore()
                if (kind == "repeat-one") { pen.begin(); pen.roundRect(10.8f, 9.2f, 13.2f, 14.8f, .9f); pen.fill() }
            }
            "github" -> {
                pen.scale(.9f, .9f, 12f, 12f)
                pen.begin(); pen.svgPath(GITHUB_MARK); pen.fill()
            }
            "undo", "redo" -> {
                if (kind == "redo") pen.scale(-1f, 1f, 12f, 12f)
                val dash = -1.8f * hop(f, 0f, .4f) + 1.2f * p
                pen.begin(); pen.moveTo(7.4f + dash, 9.4f); pen.lineTo(14.6f, 9.4f); pen.cubicTo(18.2f, 9.4f, 20.4f, 11.8f, 20.4f, 14.9f)
                pen.cubicTo(20.4f, 18.1f, 18.1f, 20.4f, 14.6f, 20.4f); pen.lineTo(10.6f, 20.4f); pen.stroke(2.5f)
                wedge(pen, 8.8f + dash, 5f, 8.8f + dash, 13.8f, 3f + dash, 9.4f)
            }
            "error", "alert", "info", "warning" -> {
                if (kind == "error") { pen.begin(); pen.circle(12f, 12f, 9.2f); pen.stroke(W) }
                if (kind == "warning") {
                    pen.begin(); pen.moveTo(12f, 3.6f); pen.lineTo(21.2f, 19.8f); pen.lineTo(2.8f, 19.8f); pen.close(); pen.stroke(W)
                }
                val (top, bottom, dot) = when (kind) {
                    "info" -> Triple(10.6f, 17.4f, 6.8f); "warning" -> Triple(9.4f, 14.2f, 17f)
                    "error" -> Triple(6.8f, 13.2f, 16.8f); else -> Triple(5f, 14f, 18.6f)
                }
                pen.begin(); pen.roundRect(10.8f, top, 13.2f, bottom, 1.1f); pen.fill()
                pen.begin(); pen.circle(12f, dot, 1.45f); pen.fill()
            }
            "share" -> {
                val launch = -3f * hop(f, 0f, .4f) + 1.2f * p
                pen.begin(); pen.moveTo(4.8f, 12.4f); pen.lineTo(4.8f, 18.6f); pen.quadTo(4.8f, 20.8f, 7f, 20.8f)
                pen.lineTo(17f, 20.8f); pen.quadTo(19.2f, 20.8f, 19.2f, 18.6f); pen.lineTo(19.2f, 12.4f); pen.stroke(W)
                pen.begin(); pen.roundRect(10.6f, 7f + launch, 13.4f, 15.6f, .8f); pen.fill()
                wedge(pen, 7.4f, 8.8f + launch, 16.6f, 8.8f + launch, 12f, 2.8f + launch)
            }
            "layers" -> {
                for (i in 0..2) {
                    val y = 4.6f + i * 5.4f - 1.2f * hop(f, i * .1f, .35f)
                    slab(pen, 3f + i * 1.4f, 21f - (2 - i) * 1.4f, y, 3.8f, true, true); pen.fill(if (i == 2) 1f else .45f + i * .25f)
                }
            }
            "font" -> {
                pen.begin(); pen.moveTo(4.6f, 20f); pen.lineTo(12f, 4f); pen.lineTo(19.4f, 20f); pen.moveTo(7.8f, 14.4f); pen.lineTo(16.2f, 14.4f)
                pen.stroke(2.6f)
            }
            "keyboard" -> {
                pen.begin(); pen.roundRect(2.6f, 6.2f, 21.4f, 17.8f, 2.4f); pen.stroke(W)
                for (i in 0..3) { val x = 5.9f + i * 3.6f; pen.begin(); pen.roundRect(x, 8.9f, x + 2f, 10.9f, .6f); pen.fill() }
                pen.begin(); pen.roundRect(8f, 13.2f, 16f, 15f, .9f); pen.fill()
            }
            "phone" -> {
                pen.begin(); pen.roundRect(6.8f, 2.6f, 17.2f, 21.4f, 2.6f); pen.stroke(W)
                pen.begin(); pen.roundRect(10.4f, 17.2f, 13.6f, 18.6f, .7f); pen.fill()
            }
            "folder" -> {
                pen.begin(); pen.moveTo(3.2f, 7f); pen.quadTo(3.2f, 5.2f, 5f, 5.2f); pen.lineTo(9.2f, 5.2f); pen.lineTo(11.2f, 7.6f)
                pen.lineTo(19f, 7.6f); pen.quadTo(20.8f, 7.6f, 20.8f, 9.4f); pen.lineTo(20.8f, 17.4f); pen.quadTo(20.8f, 19.2f, 19f, 19.2f)
                pen.lineTo(5f, 19.2f); pen.quadTo(3.2f, 19.2f, 3.2f, 17.4f); pen.close(); pen.fill()
            }
            "volume", "volume-mute" -> {
                speaker(pen)
                if (kind == "volume-mute") {
                    pen.save(); pen.rotate(90f * outBack(seg(f, 0f, .55f)) - 90f, 17.6f, 12f)
                    pen.begin(); pen.moveTo(15f, 9.4f); pen.lineTo(20.2f, 14.6f); pen.moveTo(20.2f, 9.4f); pen.lineTo(15f, 14.6f); pen.stroke(2.5f)
                    pen.restore()
                } else {
                    // state is the level: the near wave shows from 0, the far one fades in past half.
                    for (i in 0..1) {
                        val level = if (i == 0) minOf(1f, s * 3f) else maxOf(0f, s * 2f - 1f)
                        if (level <= .01f) continue
                        pen.begin(); pen.arc(11.4f, 12f, if (i == 0) 4.4f else 7.8f, -48f, 96f); pen.stroke(2.4f, level)
                    }
                }
            }
            "tab-home" -> {
                // The S. At rest it stands back, a size smaller and upright-ish. Selected it lunges into the
                // logo's full stride (stretching on the way) and a cut slab slides in under it like a floor;
                // both hold for as long as you're on Inicio.
                val t = s; val mid = between(s)
                pen.save()
                pen.translate(12f + .8f * t - .6f * p + 1.4f * mid, 12f - .6f * t)
                pen.skewX(tan((12f * (1f - t) - 10f * mid + 8f * p) * PI.toFloat() / 180f))
                val k = mix(.86f, 1f, t) * (1f - .06f * p)
                pen.scale(k * (1f + .14f * mid), k * (1f - .1f * mid), 0f, 0f)
                pen.scale(S_SCALE, S_SCALE, 0f, 0f)
                pen.translate(-503f, -511f)
                pen.begin(); pen.svgPath(S_MARK); pen.fill()
                pen.restore()
                val floor = clamp01(t * 1.3f - .3f)
                if (floor > .01f) { slab(pen, 12f - 7f * floor, 12f + 6f * floor, 19.6f, 2.2f, true, true); pen.fill(.55f * floor) }
            }
            "tab-library" -> {
                // A record in its sleeve. At rest it barely peeks out. Open, it spins out the side (the sleeve
                // kicks back as it lets go) and stays out, turning to a stop.
                val t = s; val mid = between(s)
                disc(pen, 13.4f + 5f * t - .8f * p, 12.2f - .8f * mid, 5.2f, 160f * t + 120f * mid)
                pen.save(); pen.rotate(-7f * mid - 3f * t, 3.2f, 18.8f)
                pen.begin(); pen.roundRect(3.2f, 5.6f, 16.6f, 18.8f, 2.2f); pen.fill()
                pen.restore()
            }
            "tab-search" -> {
                // The lens. Selected it swoops in, tilts, and a glint lights its glass; held while you search.
                val t = s; val mid = between(s)
                pen.save(); pen.rotate(-12f * t - 10f * mid, 19.6f, 19.6f)
                val cx = 10.4f - .4f * p - 1.2f * mid; val cy = 10.4f - .4f * p - 1.2f * mid
                val r = 6.2f + .4f * t + .8f * mid
                lens(pen, cx, cy, r, .24f * clamp01(t))
                val glint = clamp01(t * 1.5f - .5f)
                if (glint > .01f) { pen.begin(); pen.arc(cx, cy, r - 2.6f, 200f, 60f * glint); pen.stroke(1.8f) }
                pen.restore()
            }
            "tab-playlists" -> {
                // The slabs and their record. Selected, the slabs whip out in turn past their length and the
                // record hops onto the list and turns, "playing"; they hold there.
                val t = s; val mid = between(s)
                for (i in 0..2) {
                    val reach = clamp01(t * 1.4f - i * .2f)
                    val head = PLAYLIST_HEADS[i] - 2.4f + 2.4f * reach + 1.8f * between(reach) - 1.2f * p
                    slab(pen, 2.4f, head, 4.6f + i * 5.8f, 3.2f, false, true); pen.fill()
                }
                disc(pen, 17.6f, 17.6f - 2.6f * mid, 3.9f, 150f * t + 90f * mid)
            }
            "stardust" -> {
                val tw = 1f + .3f * hop(f, 0f, .35f); val tw2 = 1f + .5f * hop(f, .18f, .35f)
                star(pen, 10.4f, 13f, 7.8f * tw); pen.fill()
                star(pen, 18.6f, 5.2f, 3.4f * tw2); pen.fill(.7f)
            }
            "aurora", "silk", "caustics" -> {
                val phase = 3f * wobble(f, 0f, .8f)
                when (kind) {
                    "aurora" -> for (i in 0..2) {
                        val y = 6.4f + i * 5.6f; val sh = phase * (1f - i * .3f)
                        pen.begin(); pen.moveTo(3f, y + 1.6f); pen.cubicTo(8f + sh, y - 3f, 13f + sh, y + 4.4f, 21f, y - .6f)
                        pen.stroke(2.5f, AURORA[i])
                    }
                    "silk" -> for (i in 0..1) {
                        val y = 9f + i * 6f
                        pen.begin(); pen.moveTo(3f, y); pen.cubicTo(8f + phase, y - 5f, 12f - phase, y + 5f, 21f, y - 1.8f)
                        pen.stroke(if (i == 0) 2.6f else 2f, if (i == 0) 1f else .6f)
                    }
                    else -> {
                        pen.begin(); pen.moveTo(2.4f, 12f); pen.cubicTo(5.4f, 4.6f + phase, 8.6f, 4.6f + phase, 12f, 12f)
                        pen.cubicTo(15.4f, 19.4f - phase, 18.6f, 19.4f - phase, 21.6f, 12f); pen.stroke(2.6f)
                    }
                }
            }
            "neon" -> {
                val flick = 1f - .6f * hop(f, .05f, .12f) + .4f * hop(f, .2f, .2f)
                pen.begin(); pen.moveTo(3f, 15.4f); pen.lineTo(7.6f, 8.4f); pen.lineTo(12.2f, 15.4f); pen.lineTo(16.8f, 8.4f); pen.lineTo(21f, 13f)
                pen.stroke(5.8f, .18f * flick); pen.stroke(2.6f, minOf(1f, flick))
            }
            "ember" -> {
                val flick = hop(f, 0f, .3f) - .5f * hop(f, .3f, .3f)
                pen.scale(1f - .06f * flick, 1f + .14f * flick, 12f, 20.5f)
                pen.begin(); pen.moveTo(12f, 3f); pen.cubicTo(16.2f, 7.8f, 18.6f, 11f, 18.6f, 14.4f)
                pen.cubicTo(18.6f, 18f, 15.6f, 20.8f, 12f, 20.8f); pen.cubicTo(8.4f, 20.8f, 5.4f, 18f, 5.4f, 14.4f)
                pen.cubicTo(5.4f, 11.6f, 7.2f, 9.6f, 8.8f, 8.2f); pen.cubicTo(9.2f, 10.6f, 10.4f, 11.6f, 11.6f, 12f)
                pen.cubicTo(10.8f, 9f, 11f, 6f, 12f, 3f); pen.close(); pen.fill()
            }
            "refraction" -> {
                pen.rotate(8f * wobble(f, 0f, .7f), 12f, 12f)
                pen.begin(); pen.moveTo(4.6f, 9.2f); pen.lineTo(8.8f, 4.4f); pen.lineTo(15.2f, 4.4f); pen.lineTo(19.4f, 9.2f)
                pen.lineTo(12f, 20.2f); pen.close(); pen.fill(.3f); pen.stroke(W)
                pen.begin(); pen.moveTo(4.6f, 9.2f); pen.lineTo(19.4f, 9.2f); pen.moveTo(12f, 9.2f); pen.lineTo(12f, 20.2f); pen.stroke(1.6f, .6f)
            }
        }
        pen.restore()
    }

    /** Play splits into two quads (a trapezoid and a degenerate tip) so it morphs vertex-for-vertex into pause. */
    private val PLAY_QUADS = floatArrayOf(6f, 4.2f, 13f, 8.1f, 13f, 15.9f, 6f, 19.8f, 13f, 8.1f, 20.2f, 12f, 20.2f, 12f, 13f, 15.9f)
    private val PAUSE_QUADS = floatArrayOf(5.2f, 4.4f, 10.2f, 4.4f, 10.2f, 19.6f, 5.2f, 19.6f, 13.8f, 4.4f, 18.8f, 4.4f, 18.8f, 19.6f, 13.8f, 19.6f)
    private val SLIDER_KNOB = floatArrayOf(8f, 16f)
    private val EQ_KNOB = floatArrayOf(14f, 8f, 12.4f)
    private val PLAYING = floatArrayOf(7f, 14.6f, 10.4f)
    private val COLUMNS = floatArrayOf(11f, 16.4f, 8.2f)
    private val AURORA = floatArrayOf(1f, .72f, .45f)
    private val PLAYLIST_HEADS = floatArrayOf(21.4f, 15.8f, 10.6f)
    /** Queue rows below the play wedge: left, top, bottom, resting opacity. */
    private val QUEUE_ROWS = listOf(floatArrayOf(12f, 6.1f, 9.3f, 1f), floatArrayOf(2.4f, 13f, 16.2f, .55f), floatArrayOf(2.4f, 18.6f, 21.8f, .55f))
    private const val DIAGONAL = .70710677f
    private const val LOOP_SAMPLES = 72
    private const val S_SCALE = 21f / 610f

    /** GitHub's mark, in its own 24-unit box. */
    const val GITHUB_MARK = "M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12"
    /** assets/images/icon.png traced in its 1024 space, centred on (503, 511). */
    const val S_MARK = "M198 510C250 508 280 500 300 490C380 440 430 340 580 320L808 320L715 400C700 412 680 418 660 418" +
        "L515 418C470 418 452 448 458 470C462 486 478 493 495 493L690 493C715 495 722 515 715 535" +
        "C700 570 650 640 560 680C520 698 470 702 430 702L232 702L365 592L490 592C540 592 568 565 572 540" +
        "C574 522 560 512 540 512L198 512Z"
    private operator fun FloatArray.component5() = this[4]

    /** A chevron: winds back, dashes forward stretched thin, then recoils a touch before settling. */
    private fun chevron(pen: IconPen, p: Float, f: Float) {
        val go = windup(f, 0f, .45f)
        val x = -1.2f * p + 3.4f * go - .7f * hop(f, .45f, .25f)
        val reach = 1.6f * maxOf(0f, go)
        pen.begin(); pen.moveTo(9f + x - reach, 4.8f + reach * .6f); pen.lineTo(16.2f + x, 12f); pen.lineTo(9f + x - reach, 19.2f - reach * .6f)
        pen.stroke(2.7f)
    }
    /** The lens: a heavy ring (washed by [glass]) and its handle. */
    private fun lens(pen: IconPen, cx: Float, cy: Float, r: Float, glass: Float) {
        pen.begin(); pen.circle(cx, cy, r)
        if (glass > 0f) pen.fill(glass)
        pen.stroke(3f)
        val hx = cx + (r + 1f) * DIAGONAL; val hy = cy + (r + 1f) * DIAGONAL
        pen.begin(); pen.moveTo(hx, hy); pen.lineTo(hx + 4.4f, hy + 4.4f); pen.stroke(3.6f)
    }
    /** One of the S's bars from [x0] to [x1]: ends sliced on the logo's 40° cut, like its terminals. */
    private fun slab(pen: IconPen, x0: Float, x1: Float, y: Float, h: Float, cutLeft: Boolean, cutRight: Boolean) {
        val k = h * CUT
        pen.begin(); pen.moveTo(x0 + (if (cutLeft) k else 0f), y); pen.lineTo(x1, y)
        pen.lineTo(x1 - (if (cutRight) k else 0f), y + h); pen.lineTo(x0, y + h); pen.close()
    }
    /** A record: a ring with its label, and a groove mark at [turn] degrees so it visibly spins. */
    private fun disc(pen: IconPen, cx: Float, cy: Float, r: Float, turn: Float) {
        pen.begin(); pen.circle(cx, cy, r); pen.stroke(2.5f)
        pen.begin(); pen.circle(cx, cy, 1.3f); pen.fill()
        pen.begin(); pen.arc(cx, cy, r * .55f, 200f + turn, 60f); pen.stroke(1.2f, .7f)
    }
    private fun wedge(pen: IconPen, ax: Float, ay: Float, bx: Float, by: Float, tipX: Float, tipY: Float, opacity: Float = 1f) {
        pen.begin(); pen.moveTo(ax, ay); pen.lineTo(tipX, tipY); pen.lineTo(bx, by); pen.close(); pen.solid(1.8f, opacity)
    }
    /** An arrowhead sitting on a circle at [angle], pointing along the clockwise tangent. */
    private fun arrowOnCircle(pen: IconPen, cx: Float, cy: Float, r: Float, angle: Float, size: Float) {
        val a = Math.toRadians(angle.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val ex = cx + r * c; val ey = cy + r * s
        wedge(pen, ex - 2.9f * size * c, ey - 2.9f * size * s, ex + 2.9f * size * c, ey + 2.9f * size * s, ex - 3.4f * size * s, ey + 3.4f * size * c)
    }
    private fun speaker(pen: IconPen) {
        pen.begin(); pen.moveTo(3.2f, 9.2f); pen.lineTo(6.8f, 9.2f); pen.lineTo(11.6f, 4.8f); pen.lineTo(11.6f, 19.2f)
        pen.lineTo(6.8f, 14.8f); pen.lineTo(3.2f, 14.8f); pen.close(); pen.solid(1.8f)
    }
    /** The repeat loop (a rounded rect) walked clockwise from its top-left straight: x, y and tangent angle at [u] laps. */
    private fun loopPoint(u: Float): Triple<Float, Float, Float> {
        val x0 = 3.6f; val y0 = 6.6f; val x1 = 20.4f; val y1 = 17.4f; val r = 4.6f
        val w = x1 - x0 - 2 * r; val h = y1 - y0 - 2 * r; val q = (PI * r / 2).toFloat()
        val total = 2 * w + 2 * h + 4 * q
        var d = (((u % 1f) + 1f) % 1f) * total
        val parts = arrayOf(
            floatArrayOf(0f, w, x0 + r, y0, 0f), floatArrayOf(1f, q, x1 - r, y0 + r, -90f), floatArrayOf(0f, h, x1, y0 + r, 90f),
            floatArrayOf(1f, q, x1 - r, y1 - r, 0f), floatArrayOf(0f, w, x1 - r, y1, 180f), floatArrayOf(1f, q, x0 + r, y1 - r, 90f),
            floatArrayOf(0f, h, x0, y1 - r, 270f), floatArrayOf(1f, q, x0 + r, y0 + r, 180f),
        )
        for ((arc, length, ox, oy, angle) in parts) {
            if (d <= length) {
                if (arc == 1f) {
                    val theta = Math.toRadians((angle + 90f * d / length).toDouble())
                    return Triple(ox + r * cos(theta).toFloat(), oy + r * sin(theta).toFloat(), angle + 90f * d / length + 90f)
                }
                val rad = Math.toRadians(angle.toDouble())
                return Triple(ox + d * cos(rad).toFloat(), oy + d * sin(rad).toFloat(), angle)
            }
            d -= length
        }
        return Triple(x0 + r, y0, 0f)
    }
    private fun heart(pen: IconPen) {
        pen.moveTo(12f, 20.4f)
        pen.cubicTo(5.2f, 15.6f, 2.6f, 12.2f, 2.6f, 8.7f); pen.cubicTo(2.6f, 5.7f, 4.9f, 3.6f, 7.6f, 3.6f)
        pen.cubicTo(9.5f, 3.6f, 11f, 4.7f, 12f, 6.3f); pen.cubicTo(13f, 4.7f, 14.5f, 3.6f, 16.4f, 3.6f)
        pen.cubicTo(19.1f, 3.6f, 21.4f, 5.7f, 21.4f, 8.7f); pen.cubicTo(21.4f, 12.2f, 18.8f, 15.6f, 12f, 20.4f); pen.close()
    }
    private fun star(pen: IconPen, x: Float, y: Float, r: Float) {
        pen.begin(); pen.moveTo(x, y - r)
        pen.quadTo(x + r * .16f, y - r * .16f, x + r, y); pen.quadTo(x + r * .16f, y + r * .16f, x, y + r)
        pen.quadTo(x - r * .16f, y + r * .16f, x - r, y); pen.quadTo(x - r * .16f, y - r * .16f, x, y - r); pen.close()
    }
    private fun outCubic(u: Float) = 1f - (1f - u) * (1f - u) * (1f - u)
    private fun outBack(u: Float): Float { val c = 1.7f; val v = u - 1f; return 1f + (c + 1f) * v * v * v + c * v * v }
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun clamp01(v: Float) = v.coerceIn(0f, 1f)
    /** 0 at both ends of a state change and 1 halfway: motion that only exists while an icon changes pose. */
    private fun between(s: Float): Float { val t = clamp01(s); return 4f * t * (1f - t) }
    /** Pulls back before it goes: a dip below zero, then the hop. Zero outside its beat. */
    private fun windup(f: Float, start: Float, duration: Float) = hop(f, start + duration * .3f, duration * .7f) - .35f * hop(f, start, duration * .3f)
}
