/**
 * "Escenario": the disc lit like a performer. The GLSL twin of Android's
 * KaraokeStageShader — a key above and two fills aim at the cover, each a
 * volumetric cone with drifting ray streaks and three lobes that open with
 * their own slice of the mids; the disc occludes the cones, so light wraps
 * its edge. A rim light and treble-lit dust finish it.
 *
 * Fixtures are placed by the caller relative to the disc, so the rig keeps its
 * shape whether the disc is the full player's or the 64px one in the bar.
 * Output is premultiplied.
 */
export const STAGE_LIGHTS_FRAGMENT = `#version 300 es
precision highp float;

uniform vec2 uRes;
uniform float uTime;
uniform vec2 uDisc;       // disc centre, px from the top-left
uniform float uDiscR;
uniform float uUnit;      // one CSS px in canvas px
uniform float uBass;
uniform float uLevel;
uniform float uTreble;
uniform float uPulse;
uniform vec3 uRaysLow;    // three lower mid slices, 0..1
uniform vec3 uRaysHigh;   // three upper mid slices, 0..1
uniform vec2 uKey;        // fixture positions, px
uniform vec2 uFillLeft;
uniform vec2 uFillRight;
uniform vec2 uFloorLeft;
uniform vec2 uFloorRight;
uniform float uFloorGain; // 0 mutes the floor up-lights
uniform float uMaster;
uniform vec3 uTint;       // the key: the track's accent
uniform vec3 uTint2;      // the fills: its second colour, so the rig is never one flat hue
uniform vec3 uHot;
uniform float uFloorPool; // light the disc throws onto the stage floor, 0 in the bar
out vec4 fragColor;

float hash(vec2 p) {
  p = fract(p * vec2(123.34, 456.21));
  p += dot(p, p + 45.32);
  return fract(p.x * p.y);
}

float vnoise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(
    mix(hash(i), hash(i + vec2(1.0, 0.0)), u.x),
    mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x),
    u.y
  );
}

float bell(float x, float width) {
  // Clamped: a huge exponent wraps on some GPUs and paints stray rings.
  float t = x / width;
  return exp(-min(t * t, 24.0));
}

// One fixture's light at p. spread widens the cone past the disc's edge.
float fixture(vec2 p, vec2 src, float spread, float seed, vec3 lobes, float reach) {
  vec2 toDisc = uDisc - src;
  float dist = max(length(toDisc), 1.0);
  vec2 axis = toDisc / dist;
  vec2 v = p - src;
  float along = dot(v, axis);
  if (along <= 0.0) { return 0.0; }
  float across = dot(v, vec2(-axis.y, axis.x));
  float slope = across / along;
  float discSlope = uDiscR / dist;
  float u = slope / (discSlope * spread);

  // A soft body and a tighter core: the beam has an edge you can see through the haze.
  float body = exp(-min(u * u * 1.7, 24.0)) + 0.45 * exp(-min(u * u * 9.0, 24.0));
  float streak = 0.58 + 0.42 * vnoise(vec2(u * 6.0 + seed, uTime * 0.10 + seed * 3.0));
  streak *= 0.80 + 0.20 * vnoise(vec2(u * 21.0 - seed, uTime * 0.19));
  float chord = lobes.x * bell(u + 0.62, 0.34) + lobes.y * bell(u, 0.34) + lobes.z * bell(u - 0.62, 0.34);

  float nd = along / dist;
  float fall = smoothstep(0.0, 0.16, nd) / (1.0 + nd * nd * 0.7);
  fall *= 1.0 - smoothstep(1.0, reach, nd);

  // The disc blocks the cone: past its centre only the edges get through.
  float behind = smoothstep(dist - uDiscR * 0.15, dist + uDiscR * 0.35, along);
  float lit = smoothstep(discSlope * 0.93, discSlope * 1.16, abs(slope));
  float shadow = mix(1.0, lit, behind);

  return body * streak * (0.30 + 0.70 * chord) * fall * shadow;
}

void main() {
  vec2 p = vec2(gl_FragCoord.x, uRes.y - gl_FragCoord.y);

  float key = fixture(p, uKey, 1.30 + 0.10 * uBass, 1.7,
    vec3(uRaysLow.y, 0.45 + 0.55 * uBass, uRaysHigh.y), 1.75);
  float left = fixture(p, uFillLeft, 1.22, 5.3, uRaysLow, 1.55);
  float right = fixture(p, uFillRight, 1.22, 9.1, uRaysHigh.zyx, 1.55);

  // Two narrow up-lights from the floor give the lower half depth.
  float up = 0.0;
  if (uFloorGain > 0.001) {
    up = fixture(p, uFloorLeft, 0.50, 13.7, vec3(uRaysLow.x, uRaysLow.z, uRaysLow.y), 1.2)
       + fixture(p, uFloorRight, 0.50, 17.9, vec3(uRaysHigh.z, uRaysHigh.x, uRaysHigh.y), 1.2);
    up *= uFloorGain;
  }

  float keyLight = key * (0.85 + 0.70 * uLevel + 0.45 * uPulse);
  float fillLight = (left + right) * (0.55 + 0.50 * uLevel) + up * (0.22 + 0.30 * uLevel);

  // Slow smoke so the cones never look like flat gradients. Scaled to the disc.
  vec2 q = (p - uDisc) / (uDiscR * 5.4);
  float haze = 0.78 + 0.34 * vnoise(q * 3.2 + vec2(uTime * 0.021, -uTime * 0.034));
  haze *= 0.90 + 0.16 * vnoise(q * 9.0 - vec2(uTime * 0.05, uTime * 0.013));
  keyLight *= haze;
  fillLight *= haze;

  // The pool on the floor below the disc, and the air around it catching the key.
  vec2 pool = (p - (uDisc + vec2(0.0, uDiscR * 2.05))) / vec2(uDiscR * 2.4, uDiscR * 0.34);
  float floorLight = exp(-min(dot(pool, pool), 24.0)) * uFloorPool * (0.14 + 0.30 * uBass + 0.12 * uPulse);
  floorLight *= 0.75 + 0.5 * vnoise(pool * 1.7 + vec2(uTime * 0.04, 0.0));
  float air = exp(-length(p - uDisc) / (uDiscR * 2.6)) * (0.05 + 0.10 * uLevel) * haze;
  keyLight += air + floorLight;
  float light = keyLight + fillLight;

  // Rim light where the key grazes the top of the disc.
  vec2 rel = p - uDisc;
  float d = length(rel);
  vec2 dir = rel / max(d, 0.001);
  float facing = max(dot(dir, normalize(uKey - uDisc)), 0.0);
  float rim = step(uDiscR, d) * bell(d - uDiscR, 5.5 * uUnit) * pow(facing, 1.6);
  float rimLight = rim * (0.34 + 0.50 * uBass + 0.30 * uPulse);
  light += rimLight;
  keyLight += rimLight;

  // Dust caught in the beams, lit by the highs.
  float cell = 26.0 * uUnit;
  vec2 g = p / cell + vec2(uTime * 0.012, -uTime * 0.035);
  vec2 id = floor(g);
  float seed = hash(id);
  vec2 centre = vec2(hash(id + 3.1), hash(id + 7.7)) * 0.7 + 0.15;
  float mote = 1.0 - smoothstep(0.0, 1.5 * uUnit / cell, length(fract(g) - centre));
  float twinkle = 0.5 + 0.5 * sin(uTime * (0.8 + seed * 1.7) + seed * 40.0);
  float dust = mote * step(0.66, seed) * twinkle * (0.25 + 1.4 * uTreble) * min(light * 2.2, 1.0);

  // Filmic shoulder: beams can stack without clipping to a flat white.
  float a = (1.0 - exp(-(light * 1.7 + dust * 0.9))) * uMaster;
  float warmth = clamp(light * 1.1 + dust, 0.0, 1.0);
  // Stay in the album's hues; only the hottest cores lean toward white.
  vec3 pure = uTint / max(max(uTint.r, max(uTint.g, uTint.b)), 0.001);
  vec3 pure2 = uTint2 / max(max(uTint2.r, max(uTint2.g, uTint2.b)), 0.001);
  vec3 hue = mix(pure, pure2, fillLight / max(light, 0.0001) * 0.85);
  vec3 col = mix(hue, uHot, warmth * warmth * 0.42);
  fragColor = vec4(col * a, a);
}
`;
