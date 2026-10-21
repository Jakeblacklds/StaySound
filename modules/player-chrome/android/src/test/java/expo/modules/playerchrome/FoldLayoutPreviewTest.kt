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
            for (pane in listOf("player", "queue", "lyrics")) {
                val view = FullPlayerView(context, appContext)
                view.setGeometry(mapOf("width" to w.toDouble(), "height" to h.toDouble(), "top" to 32.0, "bottom" to 24.0))
                view.setPalette(PALETTE)
                view.setModel(MODEL.toString())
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
        for ((name, vertical, w, h) in listOf(Quad("dock", false, 371, 62), Quad("rail", true, 84, 836))) {
            val view = NavigationBarView(context, appContext())
            view.setVertical(vertical)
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
            .put("playing", true).put("dark", true).put("effects", false)
            .put("lyricsState", JSONObject().put("hasLyrics", true).put("resolved", true))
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
