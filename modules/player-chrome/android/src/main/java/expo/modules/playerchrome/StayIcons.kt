package expo.modules.playerchrome

import expo.modules.playerchrome.TabBeats.hop
import expo.modules.playerchrome.TabBeats.seg
import expo.modules.playerchrome.TabBeats.wobble
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
 * "Corte": built on a disciplined 24-unit optical grid with a unified 2.1u stroke weight,
 * pure-fill rounded geometry (zero alpha-halo artifacts), and StaySound's 40° angled cut
 * used selectively where a bevel adds voice. Only the S logo leans.
 *
 * How an icon moves depends on its [role]: "state" icons hold the pose [draw]'s state gives them
 * (selected tab, shuffle on, loved) for as long as it lasts; "action" icons play [ANIMATED]'s
 * flourish once per tap and complete it; "morph" turns play into pause; "still" never moves.
 */
object StayIcons {
    const val W = 2.1f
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
        when (kind) {
            "back" -> { pen.scale(-1f, 1f, 12f, 12f); chevron(pen, p, f) }
            "forward" -> chevron(pen, p, f)
            "down" -> {
                val y = .8f * p + 2f * hop(f, 0f, .4f) - .5f * hop(f, .4f, .25f)
                pen.begin(); pen.moveTo(5.8f, 9.2f + y); pen.lineTo(12f, 15.4f + y); pen.lineTo(18.2f, 9.2f + y); pen.stroke(2.2f)
            }
            "close", "add" -> {
                pen.rotate(90f * outBack(seg(f, 0f, .55f)) - 90f, 12f, 12f)
                pen.begin()
                if (kind == "close") { pen.moveTo(6.4f, 6.4f); pen.lineTo(17.6f, 17.6f); pen.moveTo(17.6f, 6.4f); pen.lineTo(6.4f, 17.6f) }
                else { pen.moveTo(12f, 4.8f); pen.lineTo(12f, 19.2f); pen.moveTo(4.8f, 12f); pen.lineTo(19.2f, 12f) }
                pen.stroke(2.2f)
            }
            "more", "more-vertical" -> {
                if (kind == "more-vertical") pen.rotate(90f, 12f, 12f)
                // A refined wave runs through three crisp dots: each hops and settles softly.
                for (i in 0..2) {
                    val jump = hop(f, .08f + i * .1f, .32f); val land = hop(f, .32f + i * .1f, .16f)
                    val y = -2.8f * jump; val sq = .22f * land - .14f * jump
                    val cx = 5.5f + i * 6.5f; val r = 1.75f
                    pen.begin()
                    pen.roundRect(cx - r * (1f + sq), 12f + y - r * (1f - sq), cx + r * (1f + sq), 12f + y + r * (1f - sq), r * (1f - abs(sq)))
                    pen.fill()
                }
            }
            "check" -> {
                pen.begin(); pen.moveTo(5f, 12.6f); pen.lineTo(9.8f, 17.4f); pen.lineTo(19.2f, 6.8f)
                pen.strokeTrim(2.25f, outCubic(seg(f, 0f, .45f)))
            }
            "check-circle", "circle" -> {
                // Ticking a box: the disc softly fills and its check draws on, and both stay.
                pen.begin(); pen.circle(12f, 12f, 8.9f)
                if (s > 0f) pen.fill(.2f * clamp01(s))
                pen.stroke(W)
                if (kind == "check-circle") {
                    pen.begin(); pen.moveTo(8f, 12.3f); pen.lineTo(10.8f, 15.1f); pen.lineTo(16.2f, 9.1f)
                    pen.strokeTrim(2.15f, clamp01(s))
                }
            }
            "search" -> {
                // The lens sweeps gently like an eye scanning, then settles home.
                val dx = 1.2f * wobble(f, 0f, .72f) - .5f * p; val dy = -.9f * hop(f, 0f, .48f)
                lens(pen, 10.6f + dx, 10.6f + dy, 6.1f, 0f)
            }
            "settings" -> {
                for (i in 0..1) {
                    val y = if (i == 0) 7.6f else 16.4f
                    pen.begin(); pen.moveTo(3.4f, y); pen.lineTo(20.6f, y); pen.stroke(2f, .36f)
                    val x = SLIDER_KNOB[i] + 2.4f * wobble(f, i * .12f, .68f) * (if (i == 0) 1f else -1f)
                    pen.begin(); pen.circle(x, y, 2.65f); pen.fill()
                }
            }
            "equalizer" -> {
                for (i in 0..2) {
                    val x = 5.4f + i * 6.6f
                    pen.begin(); pen.moveTo(x, 4f); pen.lineTo(x, 20f); pen.stroke(2f, .36f)
                    val y = EQ_KNOB[i] + 2.4f * wobble(f, i * .1f, .68f) * (if (i == 1) 1f else -1f)
                    pen.begin(); pen.circle(x, y, 2.2f); pen.fill()
                }
            }
            "refresh" -> {
                pen.rotate(360f * outCubic(seg(f, 0f, .7f)) - 360f + 26f * p, 12f, 12f)
                pen.begin(); pen.arc(12f, 12f, 7.8f, -50f, 282f); pen.stroke(W)
                chevronOnCircle(pen, 12f, 12f, 7.8f, 232f, 2.5f, W)
            }
            "sync" -> {
                // Two half-loops chasing each other; the pair turns half a lap on release.
                pen.rotate(180f * outCubic(seg(f, 0f, .7f)) - 180f + 22f * p, 12f, 12f)
                for (start in floatArrayOf(198f, 18f)) {
                    pen.begin(); pen.arc(12f, 12f, 7.6f, start, 124f); pen.stroke(2.05f)
                    chevronOnCircle(pen, 12f, 12f, 7.6f, start + 124f, 2.25f, 2.05f)
                }
            }
            "spinner" -> {
                pen.begin(); pen.arc(12f, 12f, 8.2f, -90f, 270f); pen.stroke(2.15f)
                pen.begin(); pen.circle(20.2f, 12f, 1.3f); pen.fill(.45f)
            }
            "download" -> {
                // Lifts gently, drops cleanly into the tray (never piercing it), and the tray cushions the landing.
                val drop = .8f * p + 2.4f * windup(f, 0f, .44f)
                val land = hop(f, .3f, .28f)
                pen.begin(); pen.moveTo(12f, 3.8f + drop * .85f); pen.lineTo(12f, 14.8f + drop); pen.stroke(2.15f)
                pen.begin()
                pen.moveTo(7.4f - .5f * land, 10.6f + drop)
                pen.lineTo(12f, 15.2f + drop - .3f * land)
                pen.lineTo(16.6f + .5f * land, 10.6f + drop)
                pen.stroke(2.15f)
                val ty = .9f * land
                pen.begin()
                pen.moveTo(4.4f - .6f * land, 15.4f + ty)
                pen.lineTo(4.4f - .6f * land, 18f + ty)
                pen.quadTo(4.4f - .6f * land, 19.8f + ty, 6.2f, 19.8f + ty)
                pen.lineTo(17.8f, 19.8f + ty)
                pen.quadTo(19.6f + .6f * land, 19.8f + ty, 19.6f + .6f * land, 18f + ty)
                pen.lineTo(19.6f + .6f * land, 15.4f + ty)
                pen.stroke(2.15f)
            }
            "heart" -> {
                // Loved: swells cleanly with a subtle beat and settles filled; stays filled while loved.
                val t = clamp01(s); val mid = between(s)
                val beat = .94f + .06f * s + .12f * mid
                pen.rotate(-5f * mid, 12f, 20f)
                pen.scale(beat, beat, 12f, 12.2f)
                pen.begin(); heart(pen)
                if (t > 0f) pen.fill(t)
                pen.stroke(W)
            }
            "trash" -> {
                val lift = hop(f, 0f, .48f)
                pen.save(); pen.translate(0f, -1.8f * lift); pen.rotate(-15f * lift, 4.4f, 6.8f)
                // Contoured lid bar + arched handle.
                pen.begin(); pen.moveTo(4.2f, 6.8f); pen.lineTo(19.8f, 6.8f); pen.stroke(2.1f)
                pen.begin()
                pen.moveTo(8.8f, 6.8f); pen.lineTo(9.3f, 4.6f); pen.quadTo(9.6f, 3.6f, 10.6f, 3.6f)
                pen.lineTo(13.4f, 3.6f); pen.quadTo(14.4f, 3.6f, 14.7f, 4.6f); pen.lineTo(15.2f, 6.8f)
                pen.stroke(1.95f)
                pen.restore()
                // Tapered architectural body with subtle duotone fill and twin ribs.
                pen.begin()
                pen.moveTo(6f, 6.8f); pen.lineTo(7f, 18.8f); pen.quadTo(7.15f, 20.4f, 8.75f, 20.4f)
                pen.lineTo(15.25f, 20.4f); pen.quadTo(16.85f, 20.4f, 17f, 18.8f); pen.lineTo(18f, 6.8f)
                pen.fill(.14f)
                pen.stroke(2.05f)
                pen.begin(); pen.moveTo(10.1f, 10.4f); pen.lineTo(10.4f, 16.6f); pen.moveTo(13.9f, 10.4f); pen.lineTo(13.6f, 16.6f)
                pen.stroke(1.65f, .65f)
            }
            "drag" -> {
                pen.begin(); pen.moveTo(5f, 9.2f); pen.lineTo(19f, 9.2f); pen.moveTo(5f, 14.8f); pen.lineTo(19f, 14.8f); pen.stroke(2.1f)
            }
            "queue" -> {
                // "This one, then these": each song a disc, the playing one holed and lit, the next ones stepping up.
                val pulse = hop(f, 0f, .35f)
                pen.begin(); pen.circle(6f, 5.8f, 2.25f + .35f * pulse - .2f * p); pen.stroke(2.3f)
                pen.begin(); pen.roundRect(11.4f, 4.6f, 21f - .6f * p, 7f, 1.2f); pen.fill()
                QUEUE_NEXT.forEachIndexed { i, (y, right, o) ->
                    val up = hop(f, .3f + i * .1f, .38f); val lift = .9f * up
                    pen.begin(); pen.circle(6f, y - lift, 2.2f); pen.fill(o + (1f - o) * up)
                    pen.begin(); pen.roundRect(11.4f, y - 1.2f - lift, right - .6f * p, y + 1.2f - lift, 1.2f); pen.fill(o + (1f - o) * up)
                }
            }
            "playlist", "playlist-add" -> {
                // Sleek Corte-bevelled track bars with crisp vinyl badge or + sign.
                for (i in 0..2) {
                    val head = PLAYLIST_HEADS[i] + 1.2f * wobble(f, i * .09f, .58f) - .9f * p
                    if (i < 2) {
                        slab(pen, 2.8f, head, 5f + i * 5.2f, 2.2f, false, true, .72f); pen.fill()
                    } else {
                        pen.begin(); pen.roundRect(2.8f, 5f + i * 5.2f, head, 5f + i * 5.2f + 2.2f, 1.1f); pen.fill()
                    }
                }
                if (kind == "playlist") miniDisc(pen, 17.2f, 16.8f, 4f, 360f * outCubic(seg(f, .1f, .7f)))
                else {
                    pen.save(); pen.rotate(90f * outBack(seg(f, 0f, .55f)) - 90f, 17.4f, 16.8f)
                    pen.begin(); pen.moveTo(17.4f, 13.4f); pen.lineTo(17.4f, 20.2f); pen.moveTo(14f, 16.8f); pen.lineTo(20.8f, 16.8f)
                    pen.stroke(2.15f); pen.restore()
                }
            }
            "lyrics" -> {
                // A karaoke mic held mid-song: its grille lit by the words' angled sweep, which runs across it on a tap.
                val tilt = 38f + 7f * wobble(f, .05f, .75f) - 3f * p
                pen.save(); pen.rotate(tilt, 12f, 12f)
                val lit = .6f + 4.6f * hop(f, 0f, .55f) - .8f * p
                pen.begin(); pen.circle(12f, 6.4f, 4.7f); pen.fill(.32f)
                micSweep(pen, 12f, 6.4f, 4.7f, lit)
                pen.begin(); pen.roundRect(9.3f, 11.3f, 14.7f, 13.4f, .7f); pen.fill()
                pen.begin(); pen.moveTo(9.9f, 14.1f); pen.lineTo(14.1f, 14.1f); pen.lineTo(13.1f, 21.4f); pen.quadTo(12f, 22.6f, 10.9f, 21.4f); pen.close(); pen.fill()
                pen.restore()
            }
            "disc" -> {
                val turn = 720f * outCubic(seg(f, 0f, .85f))
                pen.begin(); pen.circle(12f, 12f, 8.8f); pen.fill(.12f); pen.stroke(W)
                pen.begin(); pen.circle(12f, 12f, 2.5f); pen.stroke(1.85f)
                // Twin opposite sheen arcs so the disc reads unmistakably as spinning vinyl/CD.
                pen.begin(); pen.arc(12f, 12f, 5.6f, 205f + turn, 54f); pen.stroke(1.5f, .65f)
                pen.begin(); pen.arc(12f, 12f, 5.6f, 25f + turn, 54f); pen.stroke(1.5f, .4f)
            }
            "artist" -> {
                val bob = -1.4f * hop(f, 0f, .34f) + .4f * hop(f, .34f, .2f)
                pen.begin(); pen.circle(12f, 7.4f + bob, 3.7f); pen.fill()
                // Smooth modern shoulder arch with clean rounded bottom ends.
                pen.begin()
                pen.moveTo(4.4f, 19.2f)
                pen.cubicTo(4.6f, 15.2f, 7.8f, 13.4f, 12f, 13.4f)
                pen.cubicTo(16.2f, 13.4f, 19.4f, 15.2f, 19.6f, 19.2f)
                pen.quadTo(19.6f, 20.6f, 18f, 20.6f)
                pen.lineTo(6f, 20.6f)
                pen.quadTo(4.4f, 20.6f, 4.4f, 19.2f)
                pen.close(); pen.fill()
            }
            "music" -> {
                // Sculpted beamed eighth-note with StaySound's sloped top beam and tilted oval noteheads.
                val air = hop(f, 0f, .42f); val land = hop(f, .42f, .2f)
                pen.translate(0f, -2.4f * air)
                pen.rotate(-5f * air + 3f * land, 12f, 18f)
                pen.scale(1f + .06f * land, 1f - .1f * land, 12f, 19.6f)
                roundedPoly(pen, MUSIC_BEAM, .85f, 1f)
                pen.begin(); pen.moveTo(9.4f, 7f); pen.lineTo(9.4f, 17.4f); pen.moveTo(18.8f, 5.2f); pen.lineTo(18.8f, 15.6f); pen.stroke(2f)
                notehead(pen, 6.8f, 17.8f)
                notehead(pen, 16.2f, 16f)
            }
            "mic" -> {
                // Recording: the capsule fills cleanly while live; distinct cradle, stem and base.
                pen.begin(); pen.roundRect(9f, 3f, 15f, 13.2f, 3f); pen.fill(.18f + .82f * clamp01(s)); pen.stroke(2f)
                pen.begin(); pen.moveTo(5.8f, 10.6f); pen.cubicTo(5.8f, 14.6f, 8.4f, 16.8f, 12f, 16.8f); pen.cubicTo(15.6f, 16.8f, 18.2f, 14.6f, 18.2f, 10.6f); pen.stroke(2f)
                pen.begin(); pen.moveTo(12f, 16.8f); pen.lineTo(12f, 20.4f); pen.stroke(2f)
                pen.begin(); pen.moveTo(8.6f, 20.4f); pen.lineTo(15.4f, 20.4f); pen.stroke(2.1f)
            }
            "edit" -> {
                pen.save()
                pen.rotate(-10f * wobble(f, 0f, .68f), 5.2f, 18.8f)
                // Sleek architectural pencil with inner ferrule cut.
                pen.begin()
                pen.moveTo(15.8f, 4f); pen.lineTo(20f, 8.2f); pen.lineTo(9.2f, 19f)
                pen.lineTo(4.4f, 20f); pen.lineTo(5.4f, 15.2f); pen.close()
                pen.fill(.14f); pen.stroke(2f)
                pen.begin(); pen.moveTo(13.6f, 6.2f); pen.lineTo(17.8f, 10.4f); pen.stroke(1.7f)
                pen.restore()
                pen.begin(); pen.moveTo(13.2f, 20f); pen.lineTo(20f, 20f); pen.stroke(2f, .45f)
            }
            "playing" -> {
                // The now-playing bars stand up while the track plays and rest low when paused.
                for (i in 0..2) {
                    val x = 4.9f + i * 5.7f
                    val h = mix(2.8f, PLAYING[i], clamp01(s)) * (1f + .22f * wobble(f, i * .08f, .6f))
                    pen.begin(); pen.roundRect(x, 20f - h, x + 2.8f, 20f, 1.4f); pen.fill()
                }
            }
            "columns" -> {
                for (i in 0..2) {
                    val x = 4.9f + i * 5.7f
                    val h = COLUMNS[i] * (1f + .22f * wobble(f, i * .08f, .6f))
                    pen.begin(); pen.roundRect(x, 20f - h, x + 2.8f, 20f, 1.4f); pen.fill(.55f + .45f * (i % 2))
                }
            }
            "play", "pause" -> {
                val go = windup(f, 0f, .4f)
                pen.translate(-.8f * p + 1.6f * go, 0f)
                pen.scale(1f + .08f * max(0f, go), 1f - .06f * max(0f, go), 12f, 12f)
                if (kind == "play") {
                    wedge(pen, 6.2f, 4.8f, 6.2f, 19.2f, 19.4f, 12f, 1f, 1.5f)
                } else {
                    pen.begin(); pen.roundRect(5.8f, 4.8f, 10f, 19.2f, 1.5f); pen.roundRect(14f, 4.8f, 18.2f, 19.2f, 1.5f); pen.fill()
                }
            }
            "play-pause" -> {
                // The wedge splits into two crisp pause bars (state 0 = play, 1 = pause); spring may overshoot.
                pen.save()
                val mid = between(s)
                pen.scale((1f - .07f * p) * (1f + .08f * mid), (1f - .07f * p) * (1f - .06f * mid), 12f, 12f)
                for (half in 0..1) {
                    pen.begin()
                    for (corner in 0..3) {
                        val i = half * 8 + corner * 2
                        val x = mix(PLAY_QUADS[i], PAUSE_QUADS[i], s)
                        val y = mix(PLAY_QUADS[i + 1], PAUSE_QUADS[i + 1], s)
                        if (corner == 0) pen.moveTo(x, y) else pen.lineTo(x, y)
                    }
                    pen.close(); pen.solid(1.5f)
                }
                pen.restore()
            }
            "next", "previous" -> {
                if (kind == "previous") pen.scale(-1f, 1f, 12f, 12f)
                // Pure-fill rounded wedge eliminates double-alpha halo artifacts during the dash/fade.
                val run = seg(f, .08f, .36f)
                val out = 5.6f * outCubic(run) - 1.3f * hop(f, 0f, .12f) - 1f * p
                val stretch = 1f + .24f * hop(f, .08f, .36f)
                val leaving = 1f - seg(f, .12f, .28f)
                if (leaving > .01f) {
                    wedge(pen, 4.4f + out, 5.6f + 1.1f * (stretch - 1f), 4.4f + out, 18.4f - 1.1f * (stretch - 1f), 4.4f + out + 10.2f * stretch, 12f, leaving, 1.35f)
                }
                val arriving = seg(f, .34f, .2f)
                if (arriving > .01f) {
                    val x = -6.2f * (1f - outBack(seg(f, .34f, .5f))) - 1f * p
                    wedge(pen, 4.4f + x, 5.6f, 4.4f + x, 18.4f, 14.6f + x, 12f, arriving, 1.35f)
                }
                val hit = hop(f, .2f, .3f)
                pen.begin(); pen.roundRect(16.4f + .9f * hit, 5.6f - .8f * hit, 19f + .9f * hit, 18.4f + .8f * hit, 1.2f); pen.fill()
            }
            "seek-back", "seek-forward" -> {
                // Ten seconds either way: clean outer loop + sharp typographic "10" with generous air.
                pen.save()
                if (kind == "seek-back") pen.scale(-1f, 1f, 12f, 12f)
                pen.rotate(-22f * p + 26f * wobble(f, 0f, .7f), 12f, 12f)
                pen.begin(); pen.arc(12f, 12f, 8.6f, -12f, 282f); pen.stroke(2f)
                chevronOnCircle(pen, 12f, 12f, 8.6f, 270f, 2.2f, 2f)
                pen.restore()
                // Typographic "1" with subtle top flag + sleek oval "0".
                pen.begin(); pen.moveTo(8.1f, 10.6f); pen.lineTo(9.4f, 9.5f); pen.lineTo(9.4f, 14.9f); pen.stroke(1.65f)
                pen.begin(); pen.roundRect(11.9f, 9.5f, 15.7f, 14.9f, 1.9f); pen.stroke(1.65f)
            }
            "shuffle" -> {
                // Symmetric S-curves with crisp open chevrons; horizontal lead/trail separates the heads as they cross.
                val mid = between(s)
                for (lane in 0..1) {
                    val from = if (lane == 0) 16.8f else 7.2f; val to = mix(from, if (lane == 0) 7.2f else 16.8f, s)
                    val bow = (if (lane == 0) 2f else -2f) * mid; val head = 19f + (if (lane == 0) 1.3f else -.9f) * mid
                    pen.begin(); pen.moveTo(3.2f, from); pen.cubicTo(9.8f, from + bow, 12.2f, to + bow, head, to); pen.stroke(2.15f)
                    pen.begin(); pen.moveTo(head - 2.6f, to - 2.6f); pen.lineTo(head + .4f, to); pen.lineTo(head - 2.6f, to + 2.6f); pen.stroke(2.15f)
                }
            }
            "repeat", "repeat-one" -> {
                // Clean stadium loop with horizontal top arrowhead; closes smoothly when on, with ample room for "1".
                val t = clamp01(s)
                pen.save(); pen.rotate(20f * between(s), 12f, 12f)
                pen.begin()
                val from = .25f; val to = from + mix(.77f, .89f, t)
                for (i in 0..LOOP_SAMPLES) {
                    val (x, y) = loopPoint(from + (to - from) * i / LOOP_SAMPLES)
                    if (i == 0) pen.moveTo(x, y) else pen.lineTo(x, y)
                }
                pen.stroke(W)
                val (hx, hy, angle) = loopPoint(to)
                pen.save(); pen.translate(hx, hy); pen.rotate(angle, 0f, 0f)
                pen.begin(); pen.moveTo(-2.2f, -2.2f); pen.lineTo(.6f, 0f); pen.lineTo(-2.2f, 2.2f); pen.stroke(W)
                pen.restore()
                pen.restore()
                if (kind == "repeat-one") {
                    pen.begin(); pen.moveTo(10.7f, 11.2f); pen.lineTo(12.2f, 10f); pen.lineTo(12.2f, 15f); pen.stroke(1.85f)
                }
            }
            "github" -> {
                pen.scale(.88f, .88f, 12f, 12f)
                pen.begin(); pen.svgPath(GITHUB_MARK); pen.fill()
            }
            "undo", "redo" -> {
                if (kind == "redo") pen.scale(-1f, 1f, 12f, 12f)
                val dash = -1.5f * hop(f, 0f, .4f) + 1f * p
                pen.begin(); pen.moveTo(5f + dash, 9.2f); pen.lineTo(14.4f, 9.2f); pen.cubicTo(18f, 9.2f, 20f, 11.4f, 20f, 14.5f)
                pen.cubicTo(20f, 17.6f, 18f, 19.8f, 14.4f, 19.8f); pen.lineTo(10f, 19.8f); pen.stroke(W)
                pen.begin(); pen.moveTo(8.2f + dash, 5.8f); pen.lineTo(4.6f + dash, 9.2f); pen.lineTo(8.2f + dash, 12.6f); pen.stroke(W)
            }
            "error", "alert", "info", "warning" -> {
                if (kind == "error") { pen.begin(); pen.circle(12f, 12f, 8.9f); pen.stroke(W) }
                if (kind == "warning") {
                    pen.begin(); pen.moveTo(12f, 3.8f); pen.lineTo(20.8f, 19.4f); pen.lineTo(3.2f, 19.4f); pen.close(); pen.stroke(W)
                }
                val (top, bottom, dot) = when (kind) {
                    "info" -> Triple(11f, 16.8f, 7.2f); "warning" -> Triple(9.8f, 14f, 16.8f)
                    "error" -> Triple(7.4f, 13f, 16.4f); else -> Triple(5.2f, 13.8f, 18.2f)
                }
                pen.begin(); pen.moveTo(12f, top); pen.lineTo(12f, bottom); pen.stroke(2.15f)
                pen.begin(); pen.circle(12f, dot, 1.3f); pen.fill()
            }
            "share" -> {
                val launch = -2.4f * hop(f, 0f, .42f) + .9f * p
                pen.begin(); pen.moveTo(4.6f, 12.8f); pen.lineTo(4.6f, 18f); pen.quadTo(4.6f, 20f, 6.6f, 20f)
                pen.lineTo(17.4f, 20f); pen.quadTo(19.4f, 20f, 19.4f, 18f); pen.lineTo(19.4f, 12.8f); pen.stroke(2.15f)
                pen.begin(); pen.moveTo(12f, 4.4f + launch); pen.lineTo(12f, 14.8f + launch * .85f); pen.stroke(2.15f)
                pen.begin(); pen.moveTo(7.6f, 8.6f + launch); pen.lineTo(12f, 4.2f + launch); pen.lineTo(16.4f, 8.6f + launch); pen.stroke(2.15f)
            }
            "layers" -> {
                // Iconic stacked isometric planes that lift cleanly in cascade on tap.
                val l0 = -1.2f * hop(f, 0f, .36f)
                val l1 = -1f * hop(f, .1f, .36f)
                val l2 = -.8f * hop(f, .2f, .36f)
                roundedPoly(pen, floatArrayOf(12f, 3.6f + l0, 20.4f, 8.2f + l0, 12f, 12.8f + l0, 3.6f, 8.2f + l0), .9f, 1f)
                pen.begin(); pen.moveTo(3.8f, 12.4f + l1); pen.lineTo(12f, 16.8f + l1); pen.lineTo(20.2f, 12.4f + l1); pen.stroke(2.05f, .72f)
                pen.begin(); pen.moveTo(3.8f, 16.4f + l2); pen.lineTo(12f, 20.6f + l2); pen.lineTo(20.2f, 16.4f + l2); pen.stroke(2.05f, .42f)
            }
            "font" -> {
                pen.begin(); pen.moveTo(5f, 19.6f); pen.lineTo(12f, 4.4f); pen.lineTo(19f, 19.6f); pen.moveTo(7.8f, 14.2f); pen.lineTo(16.2f, 14.2f)
                pen.stroke(2.2f)
            }
            "keyboard" -> {
                pen.begin(); pen.roundRect(2.8f, 6.2f, 21.2f, 17.8f, 2.4f); pen.fill(.1f); pen.stroke(W)
                for (i in 0..3) { val x = 6.1f + i * 3.5f; pen.begin(); pen.roundRect(x, 9.1f, x + 1.8f, 10.9f, .6f); pen.fill() }
                pen.begin(); pen.roundRect(7.8f, 13.4f, 16.2f, 15f, .8f); pen.fill()
            }
            "phone" -> {
                pen.begin(); pen.roundRect(6.8f, 2.8f, 17.2f, 21.2f, 2.6f); pen.fill(.1f); pen.stroke(W)
                pen.begin(); pen.moveTo(10.2f, 17.8f); pen.lineTo(13.8f, 17.8f); pen.stroke(1.9f)
            }
            "folder" -> {
                pen.begin(); pen.moveTo(3.2f, 7.2f); pen.quadTo(3.2f, 5.2f, 5.2f, 5.2f); pen.lineTo(9.4f, 5.2f); pen.lineTo(11.4f, 7.6f)
                pen.lineTo(18.8f, 7.6f); pen.quadTo(20.8f, 7.6f, 20.8f, 9.6f); pen.lineTo(20.8f, 17.2f); pen.quadTo(20.8f, 19.2f, 18.8f, 19.2f)
                pen.lineTo(5.2f, 19.2f); pen.quadTo(3.2f, 19.2f, 3.2f, 17.2f); pen.close(); pen.fill(.18f); pen.stroke(W)
            }
            "volume", "volume-mute" -> {
                speaker(pen)
                if (kind == "volume-mute") {
                    pen.save(); pen.rotate(90f * outBack(seg(f, 0f, .55f)) - 90f, 17.6f, 12f)
                    pen.begin(); pen.moveTo(15.2f, 9.6f); pen.lineTo(20f, 14.4f); pen.moveTo(20f, 9.6f); pen.lineTo(15.2f, 14.4f); pen.stroke(W)
                    pen.restore()
                } else {
                    // state is the level: the near wave shows from 0, the far one fades in past half.
                    for (i in 0..1) {
                        val level = if (i == 0) min(1f, s * 3f) else max(0f, s * 2f - 1f)
                        if (level <= .01f) continue
                        pen.begin(); pen.arc(11.2f, 12f, if (i == 0) 4f else 7.3f, -46f, 92f); pen.stroke(2.05f, level)
                    }
                }
            }
            "tab-home" -> {
                // The S itself. Held: full size, standing on a Corte floor. Arriving (f): it crouches,
                // springs up leaning into its own lean while its shadow shrinks, lands with a squash that
                // spreads the floor, and sways once before it stands still.
                val t = s; val mid = between(s)
                val crouch = hop(f, 0f, .26f); val stretch = hop(f, .12f, .22f)
                val air = hop(f, .12f, .46f); val land = hop(f, .52f, .2f); val sway = wobble(f, .62f, .38f)
                pen.save()
                pen.translate(12f + .4f * mid, 12f - .9f * t + .9f * crouch - 2.6f * air)
                pen.rotate(-7f * hop(f, .14f, .42f) + 3f * sway, 0f, 6.2f)
                pen.scale(1f + .1f * crouch - .07f * stretch + .09f * land, 1f - .13f * crouch + .12f * stretch - .11f * land, 0f, 6.2f)
                val k = mix(.88f, 1f, t) * (1f - .05f * p)
                pen.scale(k * (1f + .08f * mid), k * (1f - .06f * mid), 0f, 0f)
                pen.scale(S_SCALE, S_SCALE, 0f, 0f)
                pen.translate(-503f, -511f)
                pen.begin(); pen.svgPath(S_MARK); pen.fill()
                pen.restore()
                val floor = clamp01(t * 1.35f - .35f)
                val spread = floor * (1f - .42f * air + .24f * land)
                if (floor > .01f && spread > .12f) {
                    slab(pen, 12f - 5.4f * spread, 12f + 5f * spread, 19.8f, 1.65f, true, true, .8f)
                    pen.fill(floor * (.55f - .25f * air + .3f * land))
                }
            }
            "tab-library" -> {
                // The jacket and its record. Held: the record has slid out and turned. Arriving (f): the
                // record tucks in, shoots out past its mark with a light running over its grooves, and the
                // whole jacket rocks on its foot as it comes back.
                val t = s; val mid = between(s)
                val tuck = hop(f, 0f, .3f); val shoot = hop(f, .16f, .42f); val rock = wobble(f, .3f, .7f)
                pen.save(); pen.rotate(3f * tuck - 4f * rock, 8.4f, 18f)
                val recoil = -.6f * mid
                val clipX = 15.1f + recoil
                val cx = 14.8f + 2f * t - .6f * p - 1.6f * tuck + 1.2f * shoot
                val cy = 12f - .3f * mid - .5f * shoot
                val r = 5.3f
                clippedVinyl(pen, cx, cy, r, clipX, 160f * t + 90f * mid, clamp01(t))
                val shine = hop(f, .2f, .5f)
                if (shine > .01f && cx > clipX + 1f) {
                    val gr = r * .62f
                    val gHalf = (acos(((clipX - cx) / gr).coerceIn(-.95f, .95f).toDouble()) * 180.0 / PI).toFloat()
                    val a0 = -gHalf + 6f + (2f * gHalf - 34f) * seg(f, .2f, .5f)
                    pen.begin(); pen.arc(cx, cy, gr, a0, 22f); pen.stroke(1.4f, .95f * shine)
                }
                pen.save(); pen.translate(recoil, 0f)
                pen.begin(); pen.roundRect(2.4f, 6f, 14.4f, 18f, 2f); pen.fill(.14f + .18f * clamp01(t)); pen.stroke(2f)
                pen.begin(); pen.moveTo(5.4f, 6.4f); pen.lineTo(5.4f, 17.6f); pen.stroke(1.4f, .42f)
                pen.restore()
                pen.restore()
            }
            "tab-search" -> {
                // The lens. Held: tilted into focus with tinted glass and a glint. Arriving (f): it cocks
                // back, swings forward, a shine crosses the glass and a focus ring opens out while it
                // scans left and right before settling.
                val t = s; val mid = between(s)
                val cock = hop(f, 0f, .28f); val swing = hop(f, .12f, .5f); val scan = wobble(f, .36f, .64f)
                pen.save(); pen.rotate(-8f * t - 7f * mid + 12f * cock - 10f * swing, 19.2f, 19.2f)
                val cx = 10.6f - .35f * p - .7f * mid - .6f * swing + 1.5f * scan
                val cy = 10.6f - .35f * p - .7f * mid - .6f * swing
                val r = 6.1f + .3f * t + .45f * mid - .5f * cock + .35f * swing
                lens(pen, cx, cy, r, .18f * clamp01(t))
                val glint = clamp01(t * 1.5f - .5f)
                if (glint > .01f) { pen.begin(); pen.arc(cx, cy, r - 2.3f, 204f, 56f * glint); pen.stroke(1.5f, .78f * glint) }
                val shine = hop(f, .2f, .42f)
                if (shine > .01f) { pen.begin(); pen.arc(cx, cy, r - 2.3f, 150f + 150f * seg(f, .2f, .42f), 34f); pen.stroke(1.5f, .9f * shine) }
                val ping = seg(f, .34f, .46f)
                val ring = .45f * (1f - ping) * min(1f, ping * 6f)
                if (ring > .01f) { pen.begin(); pen.circle(cx, cy, r + .4f + 3.2f * outCubic(ping)); pen.stroke(.4f + 1.3f * (1f - ping), ring) }
                pen.restore()
            }
            "tab-playlists" -> {
                // Corte track bars and a disc. Held: the bars reach out and the disc has turned. Arriving
                // (f): the bars pull in and fire out one after another; the disc hops, spins and bounces.
                val t = s; val mid = between(s)
                val pull = hop(f, 0f, .28f)
                for (i in 0..2) {
                    val reach = clamp01(t * 1.4f - i * .2f)
                    val head = PLAYLIST_HEADS[i] - 1.8f + 1.8f * reach + 1.2f * between(reach) - .8f * p -
                        1.4f * pull + 1.8f * hop(f, .14f + i * .07f, .36f)
                    if (i < 2) {
                        slab(pen, 2.8f, head, 5f + i * 5.2f, 2.2f, false, true, .72f); pen.fill()
                    } else {
                        pen.begin(); pen.roundRect(2.8f, 5f + i * 5.2f, head, 5f + i * 5.2f + 2.2f, 1.1f); pen.fill()
                    }
                }
                val spin = (360f * inOut(seg(f, .1f, .8f))) % 360f
                miniDisc(pen, 17.2f, 16.8f - 1.8f * mid - 3.2f * hop(f, .1f, .34f) - .9f * hop(f, .44f, .16f), 4f, 150f * t + 90f * mid + spin)
            }
            "stardust" -> {
                val tw = 1f + .24f * hop(f, 0f, .35f); val tw2 = 1f + .4f * hop(f, .18f, .35f)
                star(pen, 10.2f, 13f, 7.6f * tw); pen.fill()
                star(pen, 18.4f, 5.4f, 3.2f * tw2); pen.fill(.72f)
            }
            "aurora", "silk", "caustics" -> {
                val phase = 2.6f * wobble(f, 0f, .78f)
                when (kind) {
                    "aurora" -> for (i in 0..2) {
                        val y = 6.6f + i * 5.4f; val sh = phase * (1f - i * .3f)
                        pen.begin(); pen.moveTo(3.2f, y + 1.5f); pen.cubicTo(8.2f + sh, y - 2.8f, 13.2f + sh, y + 4f, 20.8f, y - .6f)
                        pen.stroke(2.15f, AURORA[i])
                    }
                    "silk" -> for (i in 0..1) {
                        val y = 9.2f + i * 5.6f
                        pen.begin(); pen.moveTo(3.2f, y); pen.cubicTo(8.2f + phase, y - 4.6f, 12.2f - phase, y + 4.6f, 20.8f, y - 1.6f)
                        pen.stroke(if (i == 0) 2.2f else 1.8f, if (i == 0) 1f else .6f)
                    }
                    else -> {
                        pen.begin(); pen.moveTo(2.8f, 12f); pen.cubicTo(5.6f, 5f + phase, 8.8f, 5f + phase, 12f, 12f)
                        pen.cubicTo(15.2f, 19f - phase, 18.4f, 19f - phase, 21.2f, 12f); pen.stroke(2.2f)
                    }
                }
            }
            "neon" -> {
                val flick = 1f - .55f * hop(f, .05f, .12f) + .35f * hop(f, .2f, .2f)
                pen.begin(); pen.moveTo(3.2f, 15f); pen.lineTo(7.6f, 8.6f); pen.lineTo(12f, 15f); pen.lineTo(16.4f, 8.6f); pen.lineTo(20.8f, 13f)
                pen.stroke(4.8f, .18f * flick); pen.stroke(2.15f, min(1f, flick))
            }
            "ember" -> {
                val flick = hop(f, 0f, .3f) - .5f * hop(f, .3f, .3f)
                pen.scale(1f - .05f * flick, 1f + .12f * flick, 12f, 20.2f)
                pen.begin(); pen.moveTo(12f, 3.4f); pen.cubicTo(16f, 7.8f, 18.2f, 11f, 18.2f, 14.3f)
                pen.cubicTo(18.2f, 17.8f, 15.4f, 20.4f, 12f, 20.4f); pen.cubicTo(8.6f, 20.4f, 5.8f, 17.8f, 5.8f, 14.3f)
                pen.cubicTo(5.8f, 11.6f, 7.4f, 9.6f, 9f, 8.4f); pen.cubicTo(9.4f, 10.6f, 10.4f, 11.5f, 11.5f, 11.9f)
                pen.cubicTo(10.8f, 9f, 11f, 6.2f, 12f, 3.4f); pen.close(); pen.fill()
            }
            "refraction" -> {
                pen.rotate(7f * wobble(f, 0f, .7f), 12f, 12f)
                pen.begin(); pen.moveTo(4.6f, 9.4f); pen.lineTo(8.4f, 4.6f); pen.lineTo(15.6f, 4.6f); pen.lineTo(19.4f, 9.4f)
                pen.lineTo(12f, 19.8f); pen.close(); pen.fill(.2f); pen.stroke(2f)
                pen.begin()
                pen.moveTo(4.6f, 9.4f); pen.lineTo(19.4f, 9.4f)
                pen.moveTo(8.4f, 4.6f); pen.lineTo(12f, 9.4f); pen.lineTo(15.6f, 4.6f)
                pen.moveTo(12f, 9.4f); pen.lineTo(12f, 19.8f)
                pen.stroke(1.4f, .58f)
            }
        }
        pen.restore()
    }

    /** Play splits into two quads inset by 0.75 (half of solid(1.5)) so pause bars have a crisp 4.0u gap. */
    private val PLAY_QUADS = floatArrayOf(
        6.95f, 5.55f, 12.8f, 8.775f, 12.8f, 15.225f, 6.95f, 18.45f,
        12.8f, 8.775f, 18.65f, 12f, 18.65f, 12f, 12.8f, 15.225f,
    )
    private val PAUSE_QUADS = floatArrayOf(
        6.55f, 5.55f, 9.25f, 5.55f, 9.25f, 18.45f, 6.55f, 18.45f,
        14.75f, 5.55f, 17.45f, 5.55f, 17.45f, 18.45f, 14.75f, 18.45f,
    )
    private val SLIDER_KNOB = floatArrayOf(8.2f, 15.8f)
    private val EQ_KNOB = floatArrayOf(14.4f, 8.4f, 12.8f)
    private val PLAYING = floatArrayOf(6.6f, 13.8f, 9.8f)
    private val COLUMNS = floatArrayOf(10.4f, 15.4f, 7.6f)
    private val AURORA = floatArrayOf(1f, .72f, .45f)
    private val PLAYLIST_HEADS = floatArrayOf(20.8f, 15.4f, 10.6f)
    private val MUSIC_BEAM = floatArrayOf(8.4f, 5.8f, 19.8f, 3.8f, 19.8f, 6.4f, 8.4f, 8.4f)
    private val SPEAKER_POLY = floatArrayOf(3.4f, 9.2f, 7f, 9.2f, 11.2f, 5.4f, 11.2f, 18.6f, 7f, 14.8f, 3.4f, 14.8f)
    /** Queue rows below the play wedge: left, top, bottom, resting opacity. */
    /** The queue's waiting songs: centre y, bar end, resting opacity. */
    private val QUEUE_NEXT = listOf(floatArrayOf(12.2f, 21f, .6f), floatArrayOf(18.6f, 18f, .4f))
    private const val DIAGONAL = .70710677f
    private const val LOOP_SAMPLES = 72
    private const val S_SCALE = 20.2f / 610f

    /** GitHub's mark, in its own 24-unit box. */
    const val GITHUB_MARK = "M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12"
    /** assets/images/icon.png traced in its 1024 space, centred on (503, 511). */
    const val S_MARK = "M198 510C250 508 280 500 300 490C380 440 430 340 580 320L808 320L715 400C700 412 680 418 660 418" +
        "L515 418C470 418 452 448 458 470C462 486 478 493 495 493L690 493C715 495 722 515 715 535" +
        "C700 570 650 640 560 680C520 698 470 702 430 702L232 702L365 592L490 592C540 592 568 565 572 540" +
        "C574 522 560 512 540 512L198 512Z"
    private operator fun FloatArray.component5() = this[4]

    /** A chevron: winds back, dashes forward stretched thin, then recoils softly before settling. */
    private fun chevron(pen: IconPen, p: Float, f: Float) {
        val go = windup(f, 0f, .45f)
        val x = -.9f * p + 2.8f * go - .55f * hop(f, .45f, .25f)
        val reach = 1.2f * max(0f, go)
        pen.begin(); pen.moveTo(9.2f + x - reach, 5.4f + reach * .5f); pen.lineTo(15.4f + x, 12f); pen.lineTo(9.2f + x - reach, 18.6f - reach * .5f)
        pen.stroke(2.2f)
    }

    /** Sleek magnifying lens: consistent stroke ring joined seamlessly to its handle. */
    private fun lens(pen: IconPen, cx: Float, cy: Float, r: Float, glass: Float) {
        pen.begin(); pen.circle(cx, cy, r)
        if (glass > 0f) pen.fill(glass)
        pen.stroke(2.15f)
        val hx = cx + r * DIAGONAL; val hy = cy + r * DIAGONAL
        pen.begin(); pen.moveTo(hx, hy); pen.lineTo(hx + 4.4f, hy + 4.4f); pen.stroke(2.35f)
    }

    /** One of the S's bars from [x0] to [x1], with optional bevelled ends on StaySound's angle. */
    private fun slab(pen: IconPen, x0: Float, x1: Float, y: Float, h: Float, cutLeft: Boolean, cutRight: Boolean, ratio: Float = CUT) {
        val k = h * ratio
        pen.begin(); pen.moveTo(x0 + (if (cutLeft) k else 0f), y); pen.lineTo(x1, y)
        pen.lineTo(x1 - (if (cutRight) k else 0f), y + h); pen.lineTo(x0, y + h); pen.close()
    }

    /** Crisp compact vinyl badge with clear negative space at 24px (no muddy rim-groove collisions). */
    /** The lit part of a mic grille: the circle left of the chord at x = cx + edge (all of it once edge reaches r). */
    private fun micSweep(pen: IconPen, cx: Float, cy: Float, r: Float, edge: Float) {
        if (edge <= -r) return
        pen.begin()
        if (edge >= r) { pen.circle(cx, cy, r); pen.fill(); return }
        val half = Math.toDegrees(kotlin.math.acos((edge / r).toDouble())).toFloat()
        pen.arc(cx, cy, r, half, 360f - 2f * half); pen.close(); pen.fill()
    }
    private fun miniDisc(pen: IconPen, cx: Float, cy: Float, r: Float, turn: Float) {
        pen.begin(); pen.circle(cx, cy, r); pen.fill(.14f); pen.stroke(1.9f)
        pen.begin(); pen.circle(cx, cy, 1.25f); pen.fill()
        pen.begin(); pen.arc(cx, cy, r * .62f, 200f + turn, 56f); pen.stroke(1.05f, .65f)
    }

    /** Vinyl disc emerging to the right of x = [clipX]: draws only the visible arcs so it never bleeds into the sleeve. */
    private fun clippedVinyl(pen: IconPen, cx: Float, cy: Float, r: Float, clipX: Float, turn: Float, tint: Float) {
        val ratio = ((clipX - cx) / r).coerceIn(-.98f, .98f)
        val half = (acos(ratio.toDouble()) * 180.0 / PI).toFloat()
        pen.begin(); pen.arc(cx, cy, r, -half, 2f * half); pen.close(); pen.fill(.12f + .1f * tint)
        pen.begin(); pen.arc(cx, cy, r, -half, 2f * half); pen.stroke(2f)
        val gr = r * .62f
        val gRatio = ((clipX - cx) / gr).coerceIn(-.95f, .95f)
        val gHalf = (acos(gRatio.toDouble()) * 180.0 / PI).toFloat()
        val raw = (((turn % 360f) + 360f) % 360f) - 180f
        val a0 = max(-gHalf + 10f, min(gHalf - 44f, -22f + raw * .14f))
        val sweep = min(44f, gHalf - a0 - 6f)
        if (sweep > 12f) {
            pen.begin(); pen.arc(cx, cy, gr, a0, sweep); pen.stroke(1.3f, .65f)
        }
        if (cx > clipX + .4f) {
            val lr = 1.25f
            val vis = clamp01((cx - (clipX + .4f)) / .8f)
            pen.begin(); pen.circle(cx, cy, lr); pen.fill(.85f * vis)
        }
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

    /** A crisp open chevron sitting on a circle at [angle], optically tucked 10° into the arc curvature. */
    private fun chevronOnCircle(pen: IconPen, cx: Float, cy: Float, r: Float, angle: Float, size: Float, strokeWidth: Float) {
        val a = Math.toRadians(angle.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val ex = cx + r * c; val ey = cy + r * s
        pen.save(); pen.translate(ex, ey); pen.rotate(angle + 80f, 0f, 0f)
        pen.begin(); pen.moveTo(-size, -size); pen.lineTo(.2f, 0f); pen.lineTo(-size, size); pen.stroke(strokeWidth)
        pen.restore()
    }

    private fun speaker(pen: IconPen) = roundedPoly(pen, SPEAKER_POLY, 1.05f, 1f)

    private fun notehead(pen: IconPen, cx: Float, cy: Float) {
        pen.save(); pen.translate(cx, cy); pen.rotate(-20f, 0f, 0f); pen.scale(1f, .76f, 0f, 0f)
        pen.begin(); pen.circle(0f, 0f, 2.85f); pen.fill()
        pen.restore()
    }

    /** The repeat loop (a stadium rounded rect) walked clockwise from its top-left straight: x, y and tangent angle at [u] laps. */
    private fun loopPoint(u: Float): Triple<Float, Float, Float> {
        val x0 = 3.8f; val y0 = 5.8f; val x1 = 20.2f; val y1 = 18.2f; val r = 4.4f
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
        pen.moveTo(12f, 20f)
        pen.cubicTo(5.6f, 15.6f, 3.2f, 12.2f, 3.2f, 8.8f); pen.cubicTo(3.2f, 6f, 5.3f, 4f, 7.8f, 4f)
        pen.cubicTo(9.6f, 4f, 11f, 5f, 12f, 6.5f); pen.cubicTo(13f, 5f, 14.4f, 4f, 16.2f, 4f)
        pen.cubicTo(18.7f, 4f, 20.8f, 6f, 20.8f, 8.8f); pen.cubicTo(20.8f, 12.2f, 18.4f, 15.6f, 12f, 20f); pen.close()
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
