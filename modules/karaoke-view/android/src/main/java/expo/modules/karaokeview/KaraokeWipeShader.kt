package expo.modules.karaokeview

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build

/**
 * The karaoke fill as a single text shader: lit colour left of the head, dim
 * colour right of it, and a smoothstep blend across the feather in between.
 *
 * Painting both tones in one pass is what the desktop engine does (a gradient
 * over the dim `background-color`, clipped to the same glyphs), so there is no
 * second text layer to drift, ghost or leave a seam at the head.
 *
 * AGSL on API 33+; a five-stop LinearGradient approximates the curve elsewhere.
 */
internal object KaraokeWipeShader {
    private const val TWO_TONE_AGSL = """
        uniform float solidX;
        uniform float feather;
        uniform float4 dimColor;
        uniform float4 litColor;

        half4 main(float2 coord) {
            float t = clamp((coord.x - solidX) / max(feather, 0.001), 0.0, 1.0);
            float lit = 1.0 - t * t * (3.0 - 2.0 * t);
            float4 dim = float4(dimColor.rgb * dimColor.a, dimColor.a);
            float4 bright = float4(litColor.rgb * litColor.a, litColor.a);
            return half4(mix(dim, bright, lit));
        }
    """

    private val fallbackStops = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
    // smoothstep coverage of the lit colour at each stop above.
    private val fallbackCoverage = floatArrayOf(1f, 0.84375f, 0.5f, 0.15625f, 0f)

    private var twoToneShader: RuntimeShader? = null
    private var initialized = false

    private fun ensureInitialized() {
        if (initialized) return
        initialized = true
        if (Build.VERSION.SDK_INT >= 33) {
            twoToneShader = try {
                RuntimeShader(TWO_TONE_AGSL)
            } catch (_: Exception) {
                // Some devices fail to compile AGSL; the gradient fallback covers them.
                null
            }
        }
    }

    /**
     * @param solidX head position in the local space of the upcoming draw call.
     * @param dimColor straight ARGB for the unsung text.
     * @param litColor straight ARGB for the sung text.
     */
    fun twoTone(solidX: Float, feather: Float, dimColor: Int, litColor: Int): Shader {
        ensureInitialized()
        val shader = twoToneShader
        if (shader != null && Build.VERSION.SDK_INT >= 33) {
            shader.setFloatUniform("solidX", solidX)
            shader.setFloatUniform("feather", feather)
            setColorUniform(shader, "dimColor", dimColor)
            setColorUniform(shader, "litColor", litColor)
            return shader
        }

        val colors = IntArray(fallbackStops.size) { mixColors(dimColor, litColor, fallbackCoverage[it]) }
        return LinearGradient(
            solidX, 0f,
            solidX + feather.coerceAtLeast(0.5f), 0f,
            colors,
            fallbackStops,
            Shader.TileMode.CLAMP,
        )
    }

    /** Premultiplied blend from [from] to [to], returned as straight ARGB. */
    fun mixColors(from: Int, to: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        val fromA = Color.alpha(from) / 255f
        val toA = Color.alpha(to) / 255f
        val alpha = fromA + (toA - fromA) * t
        if (alpha <= 0.001f) return Color.TRANSPARENT
        fun channel(a: Int, b: Int): Int =
            ((a * fromA + (b * toA - a * fromA) * t) / alpha).toInt().coerceIn(0, 255)
        return Color.argb(
            (alpha * 255f).toInt().coerceIn(0, 255),
            channel(Color.red(from), Color.red(to)),
            channel(Color.green(from), Color.green(to)),
            channel(Color.blue(from), Color.blue(to)),
        )
    }

    /**
     * The translation's sweep: [twoTone]'s fill with a soft, white-hot band riding just inside
     * the head. [glow] (0..1) sets how hot it burns; the band only ever brightens glyphs, it
     * never paints outside them.
     */
    private const val ECHO_AGSL = """
        uniform float solidX;
        uniform float feather;
        uniform float4 dimColor;
        uniform float4 litColor;
        uniform float4 hotColor;
        uniform float glow;

        half4 main(float2 coord) {
            float f = max(feather, 0.001);
            float t = clamp((coord.x - solidX) / f, 0.0, 1.0);
            float lit = 1.0 - t * t * (3.0 - 2.0 * t);
            float4 dim = float4(dimColor.rgb * dimColor.a, dimColor.a);
            float4 bright = float4(litColor.rgb * litColor.a, litColor.a);
            float4 c = mix(dim, bright, lit);
            // Gaussian band centred a little inside the feather, longer tail behind the head.
            float d = coord.x - (solidX + f * 0.28);
            float spread = d < 0.0 ? f * 0.95 : f * 0.38;
            float k = d / spread;
            float band = exp(-min(k * k, 24.0)) * glow;
            float alpha = min(1.0, c.a + band * 0.45 * (1.0 - c.a));
            float3 rgb = c.a > 0.001 ? c.rgb / c.a : float3(0.0);
            rgb = mix(rgb, hotColor.rgb, clamp(band * 0.8, 0.0, 1.0));
            return half4(rgb * alpha, alpha);
        }
    """

    private val echoProgram = AgslProgram(ECHO_AGSL)

    /** Same arguments as [twoTone], plus the band's [hotColor] and how hot it is ([glow]). */
    fun echo(solidX: Float, feather: Float, dimColor: Int, litColor: Int, hotColor: Int, glow: Float): Shader {
        fun AgslUniforms.argb(name: String, color: Int) =
            set(name, Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f, Color.alpha(color) / 255f)
        return echoProgram.bind {
            set("solidX", solidX)
            set("feather", feather)
            argb("dimColor", dimColor)
            argb("litColor", litColor)
            argb("hotColor", hotColor)
            set("glow", glow.coerceIn(0f, 1f))
        } ?: twoTone(solidX, feather, dimColor, litColor)
    }

    private fun setColorUniform(shader: RuntimeShader, name: String, color: Int) {
        if (Build.VERSION.SDK_INT < 33) return
        shader.setFloatUniform(
            name,
            Color.red(color) / 255f,
            Color.green(color) / 255f,
            Color.blue(color) / 255f,
            Color.alpha(color) / 255f,
        )
    }
}
