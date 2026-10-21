package expo.modules.homeview

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import expo.modules.kotlin.AppContext
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Home on the Fold's cover screen and beside the rail on the inner screen, into build/fold-previews. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w840dp-h904dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeFoldPreviewTest {
    @Test fun renderHome() {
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
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val directory = File("build/fold-previews").apply { mkdirs() }
        val host = FrameLayout(activity); activity.setContentView(host)
        for ((name, w, h) in listOf(Triple("cover", 411, 900), Triple("inner", 744, 904))) {
            val view = HomeView(activity, appContext)
            val density = activity.resources.displayMetrics.density
            val pw = (w * density).toInt(); val ph = (h * density).toInt()
            host.removeAllViews(); host.addView(view, FrameLayout.LayoutParams(pw, ph))
            view.setAppearance(mapOf("background" to "#0E0C12", "surface" to "#1A1720", "primary" to "#F2B36B", "onPrimary" to "#1B1205",
                "onBackground" to "#FFFFFF", "onSurface" to "#FFFFFF", "onSurfaceVariant" to "#B9B3C4"))
            view.setUserName("Jake"); view.setTopInset(32.0); view.setBottomInset(110.0)
            view.setCatalog(JSONObject().put("songs", JSONArray((1..16).map {
                JSONObject().put("id", "s$it").put("title", "Canción $it").put("artist", "Artista $it").put("codec", "flac")
                    .put("sampleRate", 96000).put("bitDepth", 24).put("dateAdded", it.toLong())
            })).put("albums", JSONArray((1..6).map { JSONObject().put("id", "a$it").put("title", "Álbum $it").put("artist", "Artista").put("trackIds", JSONArray().put("s$it")) })).toString())
            view.setRecentlyPlayed("[]")
            repeat(4) {
                Thread.sleep(200); ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                view.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, pw, ph)
            }
            val image = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            Canvas(image).apply { drawColor(0xff0e0c12.toInt()); view.draw(this) }
            File(directory, "home-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
}
