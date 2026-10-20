package expo.modules.karaokeview

import android.graphics.Color
import android.graphics.RuntimeShader
import android.os.Build

/** Receives the uniforms of one draw; see [AgslProgram.bind]. */
internal class AgslUniforms {
    internal var target: RuntimeShader? = null
    internal val recorded = LinkedHashMap<String, FloatArray>()

    fun set(name: String, vararg values: Float) {
        val shader = target
        if (shader == null) {
            recorded[name] = values
        } else if (Build.VERSION.SDK_INT >= 33) {
            shader.setFloatUniform(name, values)
        }
    }

    /** Straight RGB of [color] as a float4 with alpha 1. */
    fun color(name: String, color: Int) =
        set(name, Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f, 1f)
}

/**
 * One AGSL shader compiled lazily and reused across frames. On API < 33, or on
 * a device whose driver rejects the source, [bind] returns null and the caller
 * draws its fallback.
 */
internal class AgslProgram(private val source: String) {
    private val uniforms = AgslUniforms()
    private var shader: RuntimeShader? = null
    private var compiled = false

    val isAvailable: Boolean
        get() = compile() != null

    fun bind(write: AgslUniforms.() -> Unit): RuntimeShader? {
        if (Build.VERSION.SDK_INT < 33) return null
        if (bakeUniformsForPreview) {
            uniforms.target = null
            uniforms.recorded.clear()
            uniforms.write()
            return RuntimeShader(bake(source, uniforms.recorded))
        }
        val program = compile() ?: return null
        uniforms.target = program
        uniforms.write()
        return program
    }

    private fun compile(): RuntimeShader? {
        if (!compiled) {
            compiled = true
            if (Build.VERSION.SDK_INT >= 33) {
                shader = try {
                    RuntimeShader(source)
                } catch (_: Exception) {
                    null
                }
            }
        }
        return shader
    }

    companion object {
        /**
         * Off-device previews run on Robolectric, whose RuntimeShader ignores
         * uniform writes. With this set, every bind compiles a copy of the source
         * with the uniforms folded in as constants, so the body that renders is
         * still the shipping one. Never set outside tests.
         */
        @Volatile
        var bakeUniformsForPreview = false

        private val declaration = Regex("""uniform\s+(float[234]?)\s+(\w+)\s*;""")

        // Robolectric bundles an older Skia that spells child sampling `sample(child, p)`.
        private val childEval = Regex("""(\w+)\.eval\(""")

        fun bake(source: String, values: Map<String, FloatArray>): String {
            val folded = declaration.replace(source) { match ->
                val type = match.groupValues[1]
                val name = match.groupValues[2]
                val literals = (values[name] ?: FloatArray(0)).joinToString(", ") { "float($it)" }
                if (type == "float") "const float $name = $literals;" else "const $type $name = $type($literals);"
            }
            return childEval.replace(folded) { "sample(${it.groupValues[1]}, " }
        }
    }
}
