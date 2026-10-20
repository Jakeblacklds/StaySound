package expo.modules.playerchrome

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import java.io.File
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

/** Real Canvas snapshots for checking the loader at phone sizes and during its sweep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerLyricsSkeletonPreviewTest {
    @Test fun renderLoadingStates() {
        val context = RuntimeEnvironment.getApplication()
        val directory = File("build/lyrics-skeleton-previews").apply { mkdirs() }
        for ((name, widthDp, stageDp, dark, elapsed) in listOf(
            Case("dark-rest", 360, 400, true, 0),
            Case("dark-sweep", 360, 400, true, 900),
            Case("dark-second-row", 360, 400, true, 1700),
            Case("dark-release", 360, 400, true, 2600),
            Case("light-sweep", 412, 540, false, 900),
            Case("compact", 320, 300, true, 900),
        )) {
            val density = context.resources.displayMetrics.density
            val width = (widthDp * density).toInt()
            val height = (stageDp * density).toInt()
            val view = PlayerLyricsSkeleton(context).apply {
                colors(if (dark) Color.WHITE else 0xff131722.toInt(), 0xffb9c6ff.toInt(), dark)
                setContentInsets(24f, 44f)
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layout(0, 0, width, height)
                setActive(true)
            }
            ShadowSystemClock.advanceBy(Duration.ofMillis(elapsed.toLong()))
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(if (dark) 0xff131722.toInt() else 0xfff4f5fa.toInt())
            view.draw(canvas)
            File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            view.setActive(false)
            image.recycle()
        }
    }
    private data class Case(val name: String, val width: Int, val height: Int, val dark: Boolean, val elapsed: Int)
}
