package expo.modules.playerchrome

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import expo.modules.kotlin.AppContext
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Full player, queue and lyrics at the Fold's cover and inner sizes, into build/fold-previews. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FoldLayoutPreviewTest {
    @Test fun renderScreens() {
        // React's JNI classes only need their libraries to *appear* loaded; nothing native runs here.
        com.facebook.soloader.SoLoader.setInTestMode()
        com.facebook.soloader.nativeloader.NativeLoader.initIfUninitialized(object : com.facebook.soloader.nativeloader.NativeLoaderDelegate {
            override fun loadLibrary(name: String, flags: Int) = true
            override fun getLibraryPath(name: String): String? = null
            override fun getSoSourcesVersion() = 0
        })
        // ...and its feature flags read their defaults in Kotlin instead of through C++.
        val flags = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlags")
        val local = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlagsLocalAccessor").getDeclaredConstructor().apply { isAccessible = true }
        flags.declaredMethods.first { it.name.startsWith("setAccessorProvider") }
            .invoke(flags.getField("INSTANCE").get(null), { local.newInstance() })
        // Events reach a bare React context with no catalyst instance and go nowhere.
        val context = object : com.facebook.react.bridge.BridgeReactContext(RuntimeEnvironment.getApplication()) {
            private val none = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
                arrayOf(com.facebook.react.bridge.CatalystInstance::class.java)) { _, _, _ -> null } as com.facebook.react.bridge.CatalystInstance
            @Suppress("DEPRECATION") override fun getCatalystInstance() = none
        }
        // The views only hand AppContext to their event dispatchers, which these snapshots never fire.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val appContext = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, AppContext::class.java) as AppContext
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, 0f)
        val directory = File("build/fold-previews").apply { mkdirs() }
        for ((name, w, h) in listOf(Triple("cover", 411, 900), Triple("inner-portrait", 840, 904), Triple("inner-landscape", 904, 760))) {
            for (pane in listOf("player", "queue", "lyrics", "lyrics-tools")) {
                val view = FullPlayerView(context, appContext)
                view.setGeometry(mapOf("width" to w.toDouble(), "height" to h.toDouble(), "top" to 32.0, "bottom" to 24.0))
                view.setPalette(PALETTE)
                view.setModel((if (pane == "lyrics-tools") TOOLS_MODEL else MODEL).toString())
                view.setQueue(QUEUE.toString())
                view.setLyrics(JSONObject().put("lines", LINES).put("previewLines", PREVIEW).toString())
                view.setExpanded(true)
                if (pane != "player") FullPlayerView::class.java.getDeclaredMethod(if (pane == "queue") "openQueue" else "openLyrics").apply { isAccessible = true }.invoke(view)
                val density = context.resources.displayMetrics.density
                val pw = (w * density).toInt(); val ph = (h * density).toInt()
                view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, pw, ph)
                view.setPosition(14_000)
                ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
                view.setPosition(14_600)
                ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, pw, ph)
                // Robolectric lays centred single-line text out as if it scrolled sideways and draws it off-view.
                fun unscroll(v: View) {
                    if (v is android.widget.TextView) v.setHorizontallyScrolling(false)
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) unscroll(v.getChildAt(i))
                }
                unscroll(view)
                view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, pw, ph)
                val image = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                File(directory, "$name-$pane.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
        }
    }
    @Test fun renderNavigation() {
        setUpReact()
        val context = reactContext()
        val directory = File("build/fold-previews").apply { mkdirs() }
        val density = context.resources.displayMetrics.density
        for ((name, vertical, w, h) in listOf(Quad("dock", false, 371, 62), Quad("strip", true, 64, StripGeometry.HEIGHT.toInt()))) {
            val view = NavigationBarView(context, appContext())
            view.setVertical(vertical); view.setIconOnly(vertical)
            view.setItems(listOf("index" to "Inicio", "library" to "Biblioteca", "tidal" to "Buscar", "playlists" to "Playlists")
                .map { (key, label) -> mapOf("key" to key, "name" to key, "label" to label) })
            view.setAppearance(mapOf("muted" to "#B9B3C4", "accent" to "#F2B36B", "motion" to "on"))
            view.setSurfaceColor(0xff1a1720.toInt()); view.setShadeOpacity(1f); view.setDark(true)
            view.setActiveKey("library")
            val pw = (w * density).toInt(); val ph = (h * density).toInt()
            repeat(2) {
                view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, pw, ph); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
            }
            val image = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            Canvas(image).apply { drawColor(0xff0e0c12.toInt()); view.draw(this) }
            File(directory, "nav-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
    /** The mini's first entrance as a filmstrip, composed the way the host does (disc rising, then opening). */
    @Test fun renderMiniIntro() {
        setUpReact()
        val context = reactContext()
        val directory = File("build/fold-previews").apply { mkdirs() }
        val density = context.resources.displayMetrics.density
        val steps = listOf(0.08f, 0.2f, 0.32f, 0.44f, 0.56f, 0.68f, 0.8f, 1f)
        for ((name, barW, barH, radius) in listOf(Quad("pill", true, 420, 58).let { listOf(it.name, it.w, it.h, 29) },
            Quad("dock", false, 371, 66).let { listOf(it.name, it.w, it.h, 24) }).map { Quad4(it[0] as String, it[1] as Int, it[2] as Int, it[3] as Int) }) {
            val rowH = barH + 70
            val image = Bitmap.createBitmap(((barW + 40) * density).toInt(), (rowH * steps.size * density).toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image).apply { drawColor(0xff0e0c12.toInt()) }
            steps.forEachIndexed { row, t ->
                val view = FullPlayerView(context, appContext())
                view.setGeometry(mapOf("width" to 840.0, "height" to 904.0, "top" to 32.0, "bottom" to 24.0,
                    "miniHeight" to barH.toDouble(), "miniBottom" to 20.0, "miniRadius" to radius.toDouble(), "miniWidth" to barW.toDouble()))
                view.setPalette(PALETTE); view.setModel(MODEL.toString())
                view.setIntro(t.toDouble())
                val rise = MiniIntro.rise(t)
                val w = FullPlayerMotion.mix(barH.toFloat(), barW.toFloat(), MiniIntro.widen(t))
                val pw = (w * density).toInt(); val ph = (barH * density).toInt()
                repeat(2) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, pw, ph); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                }
                val frame = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                val clip = android.graphics.Path().apply {
                    val r = FullPlayerMotion.mix(minOf(radius * density, ph / 2f), ph / 2f, MiniIntro.round(t))
                    addRoundRect(0f, 0f, pw.toFloat(), ph.toFloat(), r, r, android.graphics.Path.Direction.CW)
                }
                Canvas(frame).apply { clipPath(clip); view.draw(this) }
                val cx = (20 + barW / 2f) * density; val cy = (row * rowH + 20 + barH / 2f + (1 - rise) * 44) * density
                val scale = 0.6f + 0.4f * rise
                canvas.save(); canvas.translate(cx, cy); canvas.scale(scale, scale)
                canvas.drawBitmap(frame, -pw / 2f, -ph / 2f, android.graphics.Paint().apply { alpha = (minOf(1f, t / 0.2f) * 255).toInt() })
                canvas.restore(); frame.recycle()
                canvas.drawText("t=$t", 6 * density, (row * rowH + 14) * density, android.graphics.Paint().apply { color = 0x88ffffff.toInt(); textSize = 10 * density })
            }
            File(directory, "mini-intro-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
    /**
     * The phone player as one page: frames of the disc shrinking into the header while the preview grows into the
     * words, the words sliding over to the queue, and the options card growing out of the ⋯ button. Into
     * build/fold-previews/page-*.png.
     */
    @Test fun renderPageMotion() {
        setUpReact()
        val context = reactContext()
        val directory = File("build/fold-previews").apply { mkdirs() }
        val density = context.resources.displayMetrics.density
        val w = 411; val h = 900
        val pw = (w * density).toInt(); val ph = (h * density).toInt()
        fun motion(view: FullPlayerView, name: String) = FullPlayerView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(view) as ChromeMotion
        fun call(view: FullPlayerView, name: String) = FullPlayerView::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(view)
        val frames = listOf(
            "depth" to listOf(0f, 0.25f, 0.5f, 0.75f, 1f),
            "strip" to listOf(0f, 0.33f, 0.66f, 1f),
            "options" to listOf(0f, 0.3f, 0.6f, 1f))
        for ((kind, steps) in frames) {
            val scale = 0.5f
            val image = Bitmap.createBitmap((pw * scale * steps.size).toInt(), (ph * scale).toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image).apply { drawColor(0xff000000.toInt()) }
            steps.forEachIndexed { i, t ->
                val view = FullPlayerView(context, appContext())
                view.setGeometry(mapOf("width" to w.toDouble(), "height" to h.toDouble(), "top" to 32.0, "bottom" to 24.0))
                view.setPalette(PALETTE); view.setModel(MODEL.toString()); view.setQueue(QUEUE.toString())
                view.setLyrics(JSONObject().put("lines", LINES).put("previewLines", PREVIEW).toString())
                view.setExpanded(true)
                fun lay() { view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY)); view.layout(0, 0, pw, ph) }
                lay(); view.setPosition(14_000); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                when (kind) {
                    "depth" -> { call(view, "openLyrics"); lay(); motion(view, "depthMotion").snap(t) }
                    "strip" -> { call(view, "openLyrics"); lay(); motion(view, "stripMotion").snap(t) }
                    else -> { lay(); call(view, "openOptions"); motion(view, "optionsMotion").snap(t) }
                }
                view.setPosition(14_600); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                fun unscroll(v: View) {
                    if (v is android.widget.TextView) v.setHorizontallyScrolling(false)
                    if (v is android.view.ViewGroup) for (c in 0 until v.childCount) unscroll(v.getChildAt(c))
                }
                unscroll(view); lay()
                val frame = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(frame))
                canvas.save(); canvas.translate(i * pw * scale, 0f); canvas.scale(scale, scale); canvas.drawBitmap(frame, 0f, 0f, null); canvas.restore()
                canvas.drawText("$kind $t", (i * pw * scale) + 8 * density, 14 * density, android.graphics.Paint().apply { color = 0xaaffffff.toInt(); textSize = 10 * density })
                frame.recycle()
            }
            File(directory, "page-$kind.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
    private data class Quad4(val name: String, val w: Int, val h: Int, val radius: Int)
    private data class Quad(val name: String, val vertical: Boolean, val w: Int, val h: Int)
    private fun setUpReact() {
        com.facebook.soloader.SoLoader.setInTestMode()
        com.facebook.soloader.nativeloader.NativeLoader.initIfUninitialized(object : com.facebook.soloader.nativeloader.NativeLoaderDelegate {
            override fun loadLibrary(name: String, flags: Int) = true
            override fun getLibraryPath(name: String): String? = null
            override fun getSoSourcesVersion() = 0
        })
        val flags = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlags")
        val local = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlagsLocalAccessor").getDeclaredConstructor().apply { isAccessible = true }
        flags.declaredMethods.first { it.name.startsWith("setAccessorProvider") }.invoke(flags.getField("INSTANCE").get(null), { local.newInstance() })
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, 0f)
    }
    private fun reactContext() = object : com.facebook.react.bridge.BridgeReactContext(RuntimeEnvironment.getApplication()) {
        private val none = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(com.facebook.react.bridge.CatalystInstance::class.java)) { _, _, _ -> null } as com.facebook.react.bridge.CatalystInstance
        @Suppress("DEPRECATION") override fun getCatalystInstance() = none
    }
    private fun appContext(): AppContext {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, AppContext::class.java) as AppContext
    }
    private companion object {
        val PALETTE = mapOf("accent" to "#F2B36B", "meshAccent" to "#E0795A", "secondary" to "#8E5BD8", "text" to "#FFFFFF",
            "background" to "#2A1636", "surface" to "#1B1720", "onPrimary" to "#1B1205", "spectrum" to "#F2B36B",
            "miniFill" to "#3A2C48", "miniInk" to "#FFFFFF", "miniControl" to "#E8D9F5",
            "lyricsSurface" to "#1B1020", "lyricsText" to "#FFFFFF", "lyricsAccent" to "#F2B36B", "lyricsHighlight" to "#FFFFFF",
            "lyricsGlow" to "#F2B36B", "lyricsSpectrum" to "#F2B36B", "lyricsInactive" to "#FFFFFF66", "lyricsSecondary" to "#FFFFFFCC",
            "lyricsRail" to "#FFFFFF16", "lyricsBorder" to "#FFFFFF24", "lyricsChrome" to "#221A28")
        val MODEL: JSONObject = JSONObject()
            .put("track", JSONObject().put("id", "t1").put("title", "Luna de Papel").put("artist", "Natalia Lafourcade")
                .put("tech", "FLAC · 24 bit · 96 kHz").put("quality", "HI-RES").put("duration", 214_000).put("artwork", ""))
            .put("playing", true).put("dark", true).put("effects", false).put("nearby", true)
            .put("lyricsState", JSONObject().put("hasLyrics", true).put("resolved", true))
        /** The lyrics screen with its tools card open: a style picked, translation on, two lyrics to choose from. */
        val TOOLS_MODEL: JSONObject = JSONObject(MODEL.toString()).put("lyricsState", JSONObject().put("hasLyrics", true).put("resolved", true)
            .put("controlsExpanded", true).put("motionId", "aurora").put("motionIcon", "aurora").put("fontLabel", "Editorial")
            .put("translate", true).put("translateTo", "en").put("offset", 150).put("choiceLabel", "Apple Music · palabra")
            .put("choices", JSONArray().put(JSONObject().put("id", "a")).put(JSONObject().put("id", "b"))))
        val QUEUE: JSONObject = JSONObject().put("revision", "r").put("base", 1)
            .put("current", JSONObject().put("index", 0).put("id", "t1").put("title", "Luna de Papel").put("artist", "Natalia Lafourcade").put("artwork", ""))
            .put("upcoming", JSONArray((1..8).map { JSONObject().put("index", it).put("id", "t${it + 1}").put("title", "Canción $it").put("artist", "Artista $it").put("artwork", "") }))
        val TEXT = listOf("Bajo la luna de papel", "te dibujé con un pincel", "y aunque la noche se apagó", "tu voz quedó en mi corazón",
            "No hay mapa para regresar", "solo el camino del mar")
        val LINES = JSONArray().apply {
            TEXT.forEachIndexed { line, text ->
                val words = text.split(" ")
                words.forEachIndexed { i, word ->
                    val start = 10.0 + line * 4 + i * 0.5
                    put(JSONObject().put("w", word).put("s", start).put("e", start + 0.45).put("sp", i < words.size - 1).put("n", i == words.size - 1))
                }
            }
        }
        val PREVIEW = JSONArray(TEXT.mapIndexed { line, text -> JSONObject().put("startMs", 10_000 + line * 4000).put("text", text) })
    }
}
