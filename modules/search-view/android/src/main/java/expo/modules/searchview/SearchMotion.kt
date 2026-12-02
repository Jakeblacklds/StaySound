package expo.modules.searchview

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal object SearchMotion {
    /** Material "emphasized decelerate": fast out, long settle. */
    val SETTLE = PathInterpolator(.05f, .7f, .1f, 1f)
    val STANDARD = PathInterpolator(.2f, 0f, 0f, 1f)
    val EXIT = PathInterpolator(.3f, 0f, .8f, .15f)
    fun enabled(): Boolean = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()
}

/** The shared download control ([expo.modules.playerchrome.DownloadStateButton]) in Buscar's palette. */
internal class DownloadStateButton(context: Context, private val style: SearchStyle) :
    expo.modules.playerchrome.DownloadStateButton(context) {
    override fun onDraw(canvas: Canvas) {
        accent = style.ink("primary"); errorInk = style.ink("error")
        super.onDraw(canvas)
    }
}

/**
 * Placeholder row shown while results load: artwork tile and two text bars
 * with a light sweep, time-based so every row shimmers in sync.
 */
internal class SkeletonRowView(context: Context, private val style: SearchStyle) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var titleFraction = .62f
    var subtitleFraction = .38f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (52 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val base = if (style.dark) {
            ColorUtils.setAlphaComponent(style.color("surfaceVariant"), 150)
        } else {
            ColorUtils.blendARGB(style.color("background"), style.color("onSurface"), 0.08f)
        }
        paint.color = base
        val art = 52f * density
        val copyStart = art + 14f * density
        val copyWidth = width - copyStart - 56f * density
        rect.set(0f, 0f, art, art)
        canvas.drawRoundRect(rect, 12f * density, 12f * density, paint)
        val bar = 11f * density
        rect.set(copyStart, 12f * density, copyStart + copyWidth * titleFraction, 12f * density + bar)
        canvas.drawRoundRect(rect, bar / 2, bar / 2, paint)
        rect.set(copyStart, 31f * density, copyStart + copyWidth * subtitleFraction, 31f * density + bar)
        canvas.drawRoundRect(rect, bar / 2, bar / 2, paint)

        if (!SearchMotion.enabled()) return
        val span = width * 1.6f
        val phase = (SystemClock.uptimeMillis() % 1500L) / 1500f
        val x = -width * 0.6f + span * phase
        val highlight = if (style.dark) {
            ColorUtils.setAlphaComponent(style.color("onSurface"), 22)
        } else {
            0xB8FFFFFF.toInt()
        }
        shine.shader = LinearGradient(x - 90f * density, 0f, x + 90f * density, 0f,
            intArrayOf(0, highlight, 0), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        rect.set(0f, 0f, art, art); canvas.drawRoundRect(rect, 12f * density, 12f * density, shine)
        rect.set(copyStart, 12f * density, copyStart + copyWidth * titleFraction, 12f * density + bar)
        canvas.drawRoundRect(rect, bar / 2, bar / 2, shine)
        rect.set(copyStart, 31f * density, copyStart + copyWidth * subtitleFraction, 31f * density + bar)
        canvas.drawRoundRect(rect, bar / 2, bar / 2, shine)
        if (isShown) postInvalidateOnAnimation()
    }
}
