package expo.modules.karaokeview

import android.graphics.Shader

/**
 * "Escenario": the disc lit like a performer.
 *
 * Three fixtures (a key above, two fills from the top corners) aim at the cover.
 * Each throws a volumetric cone: a soft bell across its width, ray streaks that
 * drift like haze, and three lobes that brighten with their own slice of the
 * mids so a chord fans the light open. The disc occludes the cones, so the light
 * wraps its edge and leaves the title and transport underneath in its shadow.
 * A rim light along the upper edge and treble-lit dust in the beams finish it.
 *
 * Output is premultiplied for PorterDuff.ADD. API 33+; [get] returns null below.
 */
internal object KaraokeStageShader {
    internal const val AGSL = """
        uniform float2 res;
        uniform float time;
        uniform float2 disc;
        uniform float discR;
        uniform float unit;        // one dp in pixels
        uniform float bass;
        uniform float level;
        uniform float treble;
        uniform float pulse;
        uniform float3 raysLow;    // three lower mid slices, 0..1
        uniform float3 raysHigh;   // three upper mid slices, 0..1
        uniform float floorGain;   // 0 mutes the floor up-lights
        uniform float master;
        uniform float4 tint;
        uniform float4 hot;

        float hash(float2 p) {
            p = fract(p * float2(123.34, 456.21));
            p += dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        float vnoise(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);
            float2 u = f * f * (3.0 - 2.0 * f);
            return mix(
                mix(hash(i), hash(i + float2(1.0, 0.0)), u.x),
                mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x),
                u.y
            );
        }

        float bell(float x, float width) {
            // Clamped: a huge exponent wraps on some GPUs and paints stray rings.
            float t = x / width;
            return exp(-min(t * t, 24.0));
        }

        // One fixture's light at p. spread widens the cone past the disc's edge.
        float fixture(float2 p, float2 src, float spread, float seed, float3 lobes, float reach) {
            float2 toDisc = disc - src;
            float dist = length(toDisc);
            float2 axis = toDisc / dist;
            float2 v = p - src;
            float along = dot(v, axis);
            if (along <= 0.0) { return 0.0; }
            float across = dot(v, float2(-axis.y, axis.x));
            float slope = across / along;
            float discSlope = discR / dist;
            float u = slope / (discSlope * spread);

            float body = exp(-min(u * u * 1.7, 24.0));
            float streak = 0.58 + 0.42 * vnoise(float2(u * 6.0 + seed, time * 0.10 + seed * 3.0));
            streak *= 0.80 + 0.20 * vnoise(float2(u * 21.0 - seed, time * 0.19));
            float chord = lobes.x * bell(u + 0.62, 0.34) + lobes.y * bell(u, 0.34) + lobes.z * bell(u - 0.62, 0.34);

            float nd = along / dist;
            float fall = smoothstep(0.0, 0.16, nd) / (1.0 + nd * nd * 0.7);
            fall *= 1.0 - smoothstep(1.0, reach, nd);

            // The disc blocks the cone: past its centre only the edges get through.
            float behind = smoothstep(dist - discR * 0.15, dist + discR * 0.35, along);
            float lit = smoothstep(discSlope * 0.93, discSlope * 1.16, abs(slope));
            float shadow = mix(1.0, lit, behind);

            return body * streak * (0.30 + 0.70 * chord) * fall * shadow;
        }

        half4 main(float2 p) {
            float2 keySrc = float2(res.x * 0.5, -res.y * 0.13);
            float2 leftSrc = float2(-res.x * 0.16, res.y * 0.015);
            float2 rightSrc = float2(res.x * 1.16, res.y * 0.015);

            float key = fixture(p, keySrc, 1.30 + 0.10 * bass, 1.7,
                float3(raysLow.y, 0.45 + 0.55 * bass, raysHigh.y), 1.75);
            float left = fixture(p, leftSrc, 1.22, 5.3, raysLow, 1.55);
            float right = fixture(p, rightSrc, 1.22, 9.1, raysHigh.zyx, 1.55);

            // Two narrow up-lights from the floor give the lower half depth.
            float2 floorLeft = float2(-res.x * 0.10, res.y * 1.05);
            float2 floorRight = float2(res.x * 1.10, res.y * 1.05);
            float up = fixture(p, floorLeft, 0.50, 13.7, float3(raysLow.x, raysLow.z, raysLow.y), 1.2)
                     + fixture(p, floorRight, 0.50, 17.9, float3(raysHigh.z, raysHigh.x, raysHigh.y), 1.2);

            up *= floorGain;

            float light = key * (0.85 + 0.70 * level + 0.45 * pulse)
                        + (left + right) * (0.55 + 0.50 * level)
                        + up * (0.22 + 0.30 * level);

            // Slow smoke so the cones never look like flat gradients.
            float2 q = p / res.y;
            float haze = 0.78 + 0.34 * vnoise(q * 3.2 + float2(time * 0.021, -time * 0.034));
            haze *= 0.90 + 0.16 * vnoise(q * 9.0 - float2(time * 0.05, time * 0.013));
            light *= haze;

            // Rim light where the key grazes the top of the disc.
            float2 rel = p - disc;
            float d = length(rel);
            float2 dir = rel / max(d, 0.001);
            float facing = max(dot(dir, normalize(keySrc - disc)), 0.0);
            float rim = step(discR, d) * bell(d - discR, 5.5 * unit) * pow(facing, 1.6);
            light += rim * (0.34 + 0.50 * bass + 0.30 * pulse);

            // Dust caught in the beams, lit by the highs.
            float cell = 26.0 * unit;
            float2 g = p / cell + float2(time * 0.012, -time * 0.035);
            float2 id = floor(g);
            float seed = hash(id);
            float2 centre = float2(hash(id + 3.1), hash(id + 7.7)) * 0.7 + 0.15;
            float mote = 1.0 - smoothstep(0.0, 1.5 * unit / cell, length(fract(g) - centre));
            float twinkle = 0.5 + 0.5 * sin(time * (0.8 + seed * 1.7) + seed * 40.0);
            float dust = mote * step(0.66, seed) * twinkle * (0.25 + 1.4 * treble) * min(light * 2.2, 1.0);

            // Filmic shoulder: beams can stack without clipping to a flat white.
            float a = (1.0 - exp(-(light * 1.7 + dust * 0.9))) * master;
            float warmth = clamp(light * 1.1 + dust, 0.0, 1.0);
            // Stay in the album's hue; only the hottest cores lean toward white.
            float3 pure = tint.rgb / max(max(tint.r, max(tint.g, tint.b)), 0.001);
            float3 col = mix(pure, hot.rgb, warmth * warmth * 0.42);
            return half4(col * a, a);
        }
    """

    private val program = AgslProgram(AGSL)

    val isAvailable: Boolean
        get() = program.isAvailable

    fun get(
        width: Float,
        height: Float,
        timeSec: Float,
        discX: Float,
        discY: Float,
        discRadius: Float,
        density: Float,
        bass: Float,
        level: Float,
        treble: Float,
        pulse: Float,
        rays: FloatArray,
        floorGain: Float,
        master: Float,
        tint: Int,
        hot: Int,
    ): Shader? = program.bind {
        set("res", width, height)
        set("time", timeSec)
        set("disc", discX, discY)
        set("discR", discRadius)
        set("unit", density)
        set("bass", bass)
        set("level", level)
        set("treble", treble)
        set("pulse", pulse)
        set("raysLow", rays[0], rays[1], rays[2])
        set("raysHigh", rays[3], rays[4], rays[5])
        set("floorGain", floorGain)
        set("master", master)
        color("tint", tint)
        color("hot", hot)
    }
}
