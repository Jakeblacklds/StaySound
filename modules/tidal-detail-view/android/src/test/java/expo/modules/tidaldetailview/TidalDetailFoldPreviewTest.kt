package expo.modules.tidaldetailview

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

/** Album and artist pages on the Fold's cover screen and beside the rail on the inner screen, into build/fold-previews. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TidalDetailFoldPreviewTest {
    @Test fun renderPages() {
        // Same stand-ins as player-chrome's FoldLayoutPreviewTest: React's JNI and event plumbing never run here.
        com.facebook.soloader.SoLoader.setInTestMode()
        com.facebook.soloader.nativeloader.NativeLoader.initIfUninitialized(object : com.facebook.soloader.nativeloader.NativeLoaderDelegate {
            override fun loadLibrary(name: String, flags: Int) = true
            override fun getLibraryPath(name: String): String? = null
            override fun getSoSourcesVersion() = 0
        })
        val flags = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlags")
        val local = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlagsLocalAccessor").getDeclaredConstructor().apply { isAccessible = true }
        flags.declaredMethods.first { it.name.startsWith("setAccessorProvider") }.invoke(flags.getField("INSTANCE").get(null), { local.newInstance() })
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val appContext = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, AppContext::class.java) as AppContext
        val context = RuntimeEnvironment.getApplication()
        val directory = File("build/fold-previews").apply { mkdirs() }
        for ((size, w, h) in listOf(Triple("cover", 411, 900), Triple("inner", 744, 904))) for (kind in listOf("album", "artist")) {
            val view = TidalDetailView(context, appContext)
            view.setAppearance(mapOf("background" to "#0E0C12", "surface" to "#1A1720", "primary" to "#F2B36B", "onPrimary" to "#1B1205",
                "text" to "#FFFFFF", "subtle" to "#B9B3C4", "outline" to "#3A3442", "dark" to "true"))
            view.setTopInset(32.0); view.setBottomInset(110.0)
            val density = context.resources.displayMetrics.density
            val pw = (w * density).toInt(); val ph = (h * density).toInt()
            fun lay() { view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY)); view.layout(0, 0, pw, ph) }
            lay()
            view.setModel(model(kind).toString())
            // ListAdapter diffs on a background thread; let it land before each pass.
            repeat(3) { Thread.sleep(150); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS); lay() }
            val image = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            File(directory, "$size-$kind.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
    private fun model(kind: String) = JSONObject().put("version", 1).put("kind", kind).put("screenKey", "k-$kind").put("id", "42")
        .put("title", if (kind == "artist") "Natalia Lafourcade" else "Hasta la Raíz").put("kicker", if (kind == "artist") "ARTISTA" else "ÁLBUM")
        .put("subtitle", if (kind == "artist") "" else "Natalia Lafourcade").put("meta", "2015 · 12 canciones · 47 min").put("quality", "HI-RES")
        .put("tracks", JSONArray((1..12).map { JSONObject().put("id", "$it").put("title", "Canción número $it").put("artist", "Natalia Lafourcade").put("durationMs", 214_000) }))
        .put("sections", JSONArray().put(JSONObject().put("title", "Más de la artista").put("kicker", "DISCOGRAFÍA").put("size", 150)
            .put("items", JSONArray((1..6).map { JSONObject().put("kind", "album").put("id", "a$it").put("title", "Álbum $it").put("subtitle", "2019").put("artwork", "") }))))
}
