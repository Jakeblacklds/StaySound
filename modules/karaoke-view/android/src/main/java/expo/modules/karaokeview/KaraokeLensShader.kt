package expo.modules.karaokeview

import android.graphics.RuntimeShader

/**
 * "Refracción": the cover seen through a glass dome that sound travels across.
 *
 * Runs as a RenderEffect over the real artwork view (`content`), so the image
 * stays as sharp as the player draws it. Three things bend it:
 *  - a bevel in the outer fifth pulls the picture inward, like a watch crystal,
 *    with a touch of chromatic split;
 *  - the whole dome swells a hair with the low end;
 *  - every beat sends one ripple from the centre to the rim, displacing the
 *    picture as its crest passes.
 * A crisp specular arc where the light enters, a fainter one opposite and a
 * broad sheen make the surface read as glass even when the music is silent.
 */
internal object KaraokeLensShader {
    internal const val AGSL = """
        uniform shader content;
        uniform float2 center;
        uniform float radius;
        uniform float amount;          // lens presence, 0..1
        uniform float time;
        uniform float rippleAge;       // seconds since the last beat
        uniform float rippleSeconds;   // time a ripple takes to reach the rim
        uniform float rippleStrength;  // 0..1
        uniform float breath;          // smoothed bass, 0..1
        uniform float4 hot;

        half4 main(float2 p) {
            float2 rel = p - center;
            float d = length(rel);
            if (amount <= 0.001 || radius < 1.0 || d > radius * 1.01) { return content.eval(p); }

            float2 dir = rel / max(d, 0.0001);
            float u = d / radius;

            float bevel = smoothstep(0.78, 1.0, u);
            bevel *= bevel;
            float disp = -bevel * radius * 0.075;
            disp -= u * (1.0 - bevel) * radius * 0.014 * breath;

            // One travelling crest: the derivative of a gaussian, so the picture is
            // pushed out ahead of the front and drawn back behind it.
            float front = rippleAge / rippleSeconds * radius;
            float x = (d - front) / (radius * 0.085);
            float fade = rippleStrength * (1.0 - smoothstep(0.55, 1.05, rippleAge / rippleSeconds))
                       * smoothstep(0.0, 0.12, rippleAge / rippleSeconds);
            float gauss = exp(-min(x * x, 24.0));
            float wave = -x * gauss * 1.65;
            disp += wave * fade * radius * 0.016;

            float2 off = dir * disp * amount;
            float split = (bevel * 0.5 + abs(wave) * fade * 0.6) * radius * 0.006 * amount;
            half4 mid = content.eval(p + off);
            float3 col = float3(
                content.eval(p + off + dir * split).r,
                mid.g,
                content.eval(p + off - dir * split).b
            );
            float a = mid.a;

            // The crest catches the light.
            col += hot.rgb * gauss * fade * 0.11 * a * amount;

            // Depth where the bevel begins.
            col *= 1.0 - bevel * (1.0 - bevel) * 0.34 * amount;

            // Broad sheen: a soft diagonal band that drifts very slowly.
            float along = dot(rel, normalize(float2(0.5, 0.86))) / radius;
            float band = (along + 0.46 + 0.05 * sin(time * 0.21)) / 0.24;
            float sheen = exp(-min(band * band, 24.0)) * (1.0 - u * u) * 0.075;
            col += hot.rgb * sheen * a * amount;

            // Specular arcs hugging the rim: key from the upper left, fill opposite.
            float w = radius * 0.016;
            float ring = smoothstep(radius - w * 2.2, radius - w * 1.2, d)
                       * (1.0 - smoothstep(radius - w * 1.2, radius - w * 0.2, d));
            float key = pow(max(dot(dir, normalize(float2(-0.55, -0.84))), 0.0), 7.0);
            float fill = pow(max(dot(dir, normalize(float2(0.62, 0.78))), 0.0), 12.0) * 0.42;
            float spec = ring * (key + fill) * (0.72 + 0.28 * breath) * amount;
            col = mix(col, hot.rgb * a, clamp(spec, 0.0, 1.0));

            return half4(col, a);
        }
    """

    private val program = AgslProgram(AGSL)

    val isAvailable: Boolean
        get() = program.isAvailable

    fun build(
        centerX: Float,
        centerY: Float,
        radius: Float,
        amount: Float,
        timeSec: Float,
        rippleAge: Float,
        rippleSeconds: Float,
        rippleStrength: Float,
        breath: Float,
        hot: Int,
    ): RuntimeShader? = program.bind {
        set("center", centerX, centerY)
        set("radius", radius)
        set("amount", amount)
        set("time", timeSec)
        set("rippleAge", rippleAge)
        set("rippleSeconds", rippleSeconds)
        set("rippleStrength", rippleStrength)
        set("breath", breath)
        color("hot", hot)
    }
}
