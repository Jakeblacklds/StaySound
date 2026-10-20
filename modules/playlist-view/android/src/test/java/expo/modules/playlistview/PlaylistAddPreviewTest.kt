package expo.modules.playlistview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.facebook.react.common.assets.ReactFontManager
import java.io.File
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

/**
 * Real Canvas snapshots of the add sheet and its controls, written to build/playlist-previews.
 * The panel is driven the way a finger would drive it (type, tap rows), so the frames also
 * check the search round trip and the tray's count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaylistAddPreviewTest {
    private val context = RuntimeEnvironment.getApplication()
    private val directory = File("build/playlist-previews").apply { mkdirs() }
    private val density get() = context.resources.displayMetrics.density
    private val style = PlaylistStyle(context).apply {
        colors = mapOf("background" to "#000000", "text" to "#FFFFFF", "subtle" to "#9C9CA6", "primary" to "#FFA31A",
            "onPrimary" to "#000000", "surface" to "#141416", "surfaceVariant" to "#232327", "outline" to "#5A5A62", "error" to "#FFB4AB")
    }
    private val hues = HashMap<String, Bitmap>()

    private fun setUp() {
        File("../../../android/app/src/main/res/font/sfprodisplaymedium.ttf").takeIf { it.exists() }?.let {
            ReactFontManager.getInstance().addCustomFont("StaySound", Typeface.createFromFile(it))
        }
        // Stand-in covers: one two-tone gradient per artwork key.
        PlaylistArtwork.preview = { uri ->
            if (uri.isEmpty()) null else hues.getOrPut(uri) {
                val hue = ((uri.hashCode() * 2654435761L ushr 8) % 360L).toFloat()
                Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { bitmap ->
                    Canvas(bitmap).drawPaint(Paint().apply {
                        shader = LinearGradient(0f, 0f, 96f, 96f, Color.HSVToColor(floatArrayOf(hue, .75f, .95f)),
                            Color.HSVToColor(floatArrayOf((hue + 70f) % 360f, .8f, .35f)), Shader.TileMode.CLAMP)
                    })
                }
            }
        }
    }
    private fun song(id: String, title: String, artist: String, date: Long, tidalId: String = "", remote: Boolean = false) = JSONObject()
        .put("id", id).put("title", title).put("artist", artist).put("album", "Album").put("artwork", "art:$id")
        .put("dateAdded", date).put("duration", 150000 + date * 9000).put("remote", remote).put("playable", true).put("tidalId", tidalId)
    private val library = listOf(
        song("l1", "Motomami", "Rosalía", 9), song("l2", "Saoko", "Rosalía", 8), song("l3", "Instant Crush", "Daft Punk", 7),
        song("l4", "Nights", "Frank Ocean", 6), song("l5", "Something About Us", "Daft Punk", 5), song("l6", "Pink + White", "Frank Ocean", 4),
        song("l7", "Bizcochito", "Rosalía", 3), song("l8", "Digital Love", "Daft Punk", 2))
    private fun catalog(members: List<JSONObject>) = PlaylistCatalog(JSONObject().put("playlists", JSONArray(listOf(JSONObject()
        .put("id", "p").put("name", "Para manejar de noche").put("entries", JSONArray(members.map {
            JSONObject().put("memberId", it.getString("id")).put("song", it)
        }))))).put("library", JSONArray(library)).toString())
    private val offer = listOf(CatalogSong("901", "Despechá", "Rosalía", "Motomami +", "art:901", 157000),
        CatalogSong("902", "Lost in Yesterday", "Tame Impala", "The Slow Rush", "art:902", 249000),
        CatalogSong("903", "Con Altura", "Rosalía, J Balvin", "Con Altura", "art:903", 162000))
    private val results = listOf(CatalogSong("911", "Get Lucky", "Daft Punk, Pharrell Williams", "Random Access Memories", "art:911", 369000),
        CatalogSong("912", "One More Time", "Daft Punk", "Discovery", "art:912", 320000),
        CatalogSong("913", "Around the World", "Daft Punk", "Homework", "art:913", 429000),
        CatalogSong("914", "Harder, Better, Faster, Stronger", "Daft Punk", "Discovery", "art:914", 224000))

    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
    private fun lay(view: View, widthDp: Int, heightDp: Int) {
        val w = (widthDp * density).toInt(); val h = (heightDp * density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
    }
    private fun shot(view: View, name: String, after: (Canvas) -> Unit = {}) {
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image); canvas.drawColor(Color.BLACK); view.draw(canvas); after(canvas)
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun View.tree(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).tree() } } ?: emptyList())
    private inline fun <reified T : View> View.all(): List<T> = tree().filterIsInstance<T>()

    @Test fun addSheetFromOpeningToAFullTray() {
        setUp()
        var members = listOf(library[0], library[2])
        var current = catalog(members)
        val sent = ArrayList<List<String>>()
        lateinit var panel: AddSongsPanel
        panel = AddSongsPanel(style, "p", { current }, { action, id, name, requestId ->
            sent.add(listOf(action, id, name, requestId))
            // Stand in for the store: a toggle changes the playlist the panel reads back.
            if (action == "toggle") { members = if (members.any { it.getString("id") == id }) members.filter { it.getString("id") != id } else members + library.first { it.getString("id") == id } }
            if (action == "toggleRemote") { members = if (members.any { it.getString("id") == "tidal_$id" }) members.filter { it.getString("id") != "tidal_$id" }
                else members + song("tidal_$id", "Remote", "Daft Punk", 1, tidalId = id, remote = true) }
            current = catalog(members)
        }) {}
        panel.refresh()
        panel.setDiscover(Discover(suggesting = true))
        lay(panel, 360, 780); settle(); lay(panel, 360, 780)
        shot(panel, "sheet-1-opening-loading")
        panel.setDiscover(Discover(suggestions = offer))
        settle(); lay(panel, 360, 780)
        shot(panel, "sheet-2-opening")

        // Typing asks the catalogue once, after the debounce, with the revision it will accept.
        panel.all<EditText>().single().setText("daft")
        lay(panel, 360, 780); settle(); lay(panel, 360, 780)
        shot(panel, "sheet-3-searching")
        ShadowSystemClock.advanceBy(Duration.ofMillis(400)); settle()
        val request = sent.single { it[0] == "catalogSearch" }
        assertEquals("daft", request[2])
        panel.setDiscover(Discover(request[3].toInt() - 1, "daft", "ready", results = results, suggestions = offer)) // stale: ignored
        panel.setDiscover(Discover(request[3].toInt(), "daft", "ready", results = results, suggestions = offer))
        settle(); lay(panel, 360, 780); settle(); lay(panel, 360, 780)
        shot(panel, "sheet-4-results")

        // Tap two library songs and one catalogue song.
        val list = panel.all<RecyclerView>().single()
        fun rowsOnScreen() = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.hasOnClickListeners() }
        val before = rowsOnScreen()
        assertTrue("rows: ${before.size}", before.size >= 5)
        before[1].performClick(); before[2].performClick(); before[3].performClick() // [0] is already a member
        panel.refresh(); settle(); lay(panel, 360, 780); settle(); lay(panel, 360, 780)
        assertEquals(listOf("toggle", "toggle", "toggleRemote"), sent.filter { it[0].startsWith("toggle") }.map { it[0] })
        assertEquals(5, current.find("p")!!.entries.size)

        // The throw, drawn as stills along its path: where a disc is at eight moments of the flight.
        val from = rowsOnScreen()[3].all<PlaylistArtwork>().first()
        val tray = panel.getChildAt(1) as ViewGroup
        val landing = tray.all<PlaylistArtwork>()[2]
        val a = IntArray(2); val b = IntArray(2); val base = IntArray(2)
        from.getLocationInWindow(a); landing.getLocationInWindow(b); panel.getLocationInWindow(base)
        shot(panel, "sheet-5-added") { canvas ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; color = 0x99FFA31A.toInt() }
            for (step in 1..7) {
                val t = Motion.STANDARD.getInterpolation(step / 8f)
                val size = Motion.lerp(from.width.toFloat(), landing.width.toFloat(), t)
                val x = Motion.arc(t, (a[0] - base[0]).toFloat(), (b[0] - base[0]) + (landing.width - from.width) / 2f) + from.width / 2f
                val y = Motion.arc(t, (a[1] - base[1]).toFloat(), (b[1] - base[1]) + (landing.height - from.height) / 2f, 64f * density) + from.height / 2f
                canvas.drawCircle(x, y, size / 2f, paint)
            }
        }

        // Removing one rolls the count back; the catalogue filter keeps only cloud songs.
        rowsOnScreen()[1].performClick()
        panel.refresh(); settle(); lay(panel, 360, 780)
        assertEquals(4, current.find("p")!!.entries.size)
        (panel.all<Segmented>().single().getChildAt(2)).performClick()
        settle(); lay(panel, 360, 780); settle(); lay(panel, 360, 780)
        shot(panel, "sheet-6-catalog-filter")
    }

    @Test fun controlsFrameByFrame() {
        setUp()
        val cell = (56 * density).toInt()
        fun strip(name: String, views: List<View>, widthDp: Int = 56) {
            val w = (widthDp * density).toInt()
            val row = FrameLayout(context)
            views.forEachIndexed { index, view -> row.addView(view, FrameLayout.LayoutParams(w, cell).apply { leftMargin = index * w }) }
            row.measure(View.MeasureSpec.makeMeasureSpec(w * views.size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(cell, View.MeasureSpec.EXACTLY))
            row.layout(0, 0, w * views.size, cell)
            shot(row, name)
        }
        // Add → added, sampled through the spring and the burst that follows it.
        strip("add-button", listOf(0f to 1f, .12f to 1f, .3f to 1f, .55f to .02f, .85f to .12f, 1.14f to .3f, 1.04f to .55f, 1f to .8f, 1f to 1f).map { (morph, burst) ->
            AddStateButton(style).apply { pose(morph, burst) }
        })
        strip("add-button-pressed", listOf(AddStateButton(style).apply { pose(0f, lift = 1f) }, AddStateButton(style).apply { pose(1f, lift = 1f) }))
        fun ring(block: expo.modules.playerchrome.DownloadStateButton.() -> Unit) =
            expo.modules.playerchrome.DownloadStateButton(context).apply { accent = style.primary; block() }
        strip("download-ring", listOf(
            ring { pose("idle") }, ring { pose("queued") }, ring { pose("downloading", 0f, previous = "idle", morph = .5f) },
            ring { pose("downloading", .08f) }, ring { pose("downloading", .45f) }, ring { pose("downloading", .9f) },
            ring { pose("done", 1f, previous = "downloading", morph = .4f, burst = .25f, check = .45f) },
            ring { pose("done", 1f, burst = .7f) }, ring { pose("done", 1f) }, ring { pose("error", previous = "downloading", morph = .5f) }, ring { pose("error") }))
        strip("playing-bars", listOf(0L, 90L, 180L, 270L, 360L).map { at -> PlayingBars(style).apply { playing = true; frozenAt = at } } +
            PlayingBars(style).apply { playing = false })
        strip("pills", listOf(
            PillButton(style, "add").apply { text = "Agregar canciones" },
            PillButton(style, "download").apply { text = "Descargar 12" },
            PillButton(style, "close").apply { text = "4 de 12"; progress(.3f, animate = false) },
            PillButton(style, "close").apply { text = "11 de 12"; progress(.92f, animate = false) }), widthDp = 210)
        val filters = Segmented(style, AddSheet.FILTERS) {}
        lay(filters, 330, 36); shot(filters, "filters-all")
        filters.select("catalog", animate = false); lay(filters, 330, 36); shot(filters, "filters-catalog")
        val skeletons = FrameLayout(context).apply {
            repeat(3) { index -> addView(SkeletonRow(style).apply { this.index = index }, FrameLayout.LayoutParams(-1, -2).apply { topMargin = (index * 64 * density).toInt() }) }
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(700))
        lay(skeletons, 320, 192); shot(skeletons, "skeletons")
    }
}
