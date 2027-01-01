/**
 * The six worlds of the karaoke, and the passes that surround them.
 *
 * Every world films the same song through the same inputs: the cover as a
 * source of light, the section and the beat, the singer's hand (`uDye.r`) and
 * the light the sung words leave behind (`uDye.g`). Colours are linear light
 * and may go over 1; the grade brings them to the screen.
 */
import type { KaraokeScene } from '../karaokeScenes';
import { SPECTRUM_BANDS } from '../karaokeSpectrum';
import { BURST_SLOTS } from './worldDirector';

export const VERTEX_SHADER = `#version 300 es
out vec2 vUv;
void main() {
  vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  vUv = corner;
  gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}`;

/**
 * The fluid reaches past the screen on every side, so its walls, where nothing
 * flows, are never in the picture.
 */
export const FLUID_MARGIN = 0.07;

const HEAD = `#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform vec2 uRes;
`;

// ---- fluid ----------------------------------------------------------------

/** Moves a field along the flow. Velocity is in screen heights per second. */
export const ADVECT_SHADER = `${HEAD}
uniform sampler2D uVelocity, uSource;
uniform float uDt, uAspect, uKeep;
void main() {
  vec2 velocity = texture(uVelocity, vUv).xy;
  fragColor = texture(uSource, vUv - velocity * vec2(1.0 / uAspect, 1.0) * uDt) * uKeep;
}`;

export const SPLAT_SHADER = `${HEAD}
uniform sampler2D uSource;
uniform float uAspect;
uniform vec4 v4Shapes[8];
uniform vec4 v4Amounts[8];
void main() {
  vec4 value = texture(uSource, vUv);
  for (int i = 0; i < 8; i++) {
    if (v4Shapes[i].w < 0.5) break;
    vec2 away = (vUv - v4Shapes[i].xy) * vec2(uAspect, 1.0) / v4Shapes[i].z;
    value += v4Amounts[i] * exp(-dot(away, away));
  }
  fragColor = clamp(value, -30.0, 30.0);
}`;

/** Gives back the small whirls the coarse grid smooths away. */
export const CURL_SHADER = `${HEAD}
uniform sampler2D uVelocity;
uniform vec2 uTexel;
uniform float uDt, uSwirl;
float curl(vec2 uv) {
  return 0.5 * (texture(uVelocity, uv + vec2(uTexel.x, 0.0)).y - texture(uVelocity, uv - vec2(uTexel.x, 0.0)).y
    - texture(uVelocity, uv + vec2(0.0, uTexel.y)).x + texture(uVelocity, uv - vec2(0.0, uTexel.y)).x);
}
void main() {
  float here = curl(vUv);
  vec2 slope = vec2(
    abs(curl(vUv + vec2(uTexel.x, 0.0))) - abs(curl(vUv - vec2(uTexel.x, 0.0))),
    abs(curl(vUv + vec2(0.0, uTexel.y))) - abs(curl(vUv - vec2(0.0, uTexel.y))));
  slope /= length(slope) + 1e-4;
  vec2 force = vec2(slope.y, -slope.x) * here * uSwirl * 60.0 * uDt;
  fragColor = vec4(texture(uVelocity, vUv).xy + force, 0.0, 0.0);
}`;

export const DIVERGENCE_SHADER = `${HEAD}
uniform sampler2D uVelocity;
uniform vec2 uTexel;
void main() {
  fragColor = vec4(0.5 * (
    texture(uVelocity, vUv + vec2(uTexel.x, 0.0)).x - texture(uVelocity, vUv - vec2(uTexel.x, 0.0)).x
    + texture(uVelocity, vUv + vec2(0.0, uTexel.y)).y - texture(uVelocity, vUv - vec2(0.0, uTexel.y)).y));
}`;

export const PRESSURE_SHADER = `${HEAD}
uniform sampler2D uPressure, uDivergence;
uniform vec2 uTexel;
void main() {
  fragColor = vec4(0.25 * (
    texture(uPressure, vUv + vec2(uTexel.x, 0.0)).x + texture(uPressure, vUv - vec2(uTexel.x, 0.0)).x
    + texture(uPressure, vUv + vec2(0.0, uTexel.y)).x + texture(uPressure, vUv - vec2(0.0, uTexel.y)).x
    - texture(uDivergence, vUv).x));
}`;

export const PROJECT_SHADER = `${HEAD}
uniform sampler2D uVelocity, uPressure;
uniform vec2 uTexel;
void main() {
  vec2 slope = 0.5 * vec2(
    texture(uPressure, vUv + vec2(uTexel.x, 0.0)).x - texture(uPressure, vUv - vec2(uTexel.x, 0.0)).x,
    texture(uPressure, vUv + vec2(0.0, uTexel.y)).x - texture(uPressure, vUv - vec2(0.0, uTexel.y)).x);
  // Nothing flows through the edges of the screen; it slides along them.
  vec2 wall = smoothstep(vec2(0.0), vec2(0.045), min(vUv, 1.0 - vUv));
  fragColor = vec4((texture(uVelocity, vUv).xy - slope) * wall, 0.0, 0.0);
}`;

/** Presses the cover into the ink, as a disc in the middle of the room. */
export const IMPRINT_SHADER = `${HEAD}
uniform sampler2D uSource, uCover;
uniform float uAspect, uAmount;
void main() {
  vec2 p = ((vUv - ${FLUID_MARGIN}) / ${1 - FLUID_MARGIN * 2} * 2.0 - 1.0) * vec2(uAspect, 1.0);
  float disc = smoothstep(0.64, 0.56, length(p));
  vec3 cover = texture(uCover, p / 0.6 * 0.5 + 0.5).rgb;
  vec4 ink = texture(uSource, vUv);
  fragColor = mix(ink, vec4(cover * 1.5, 0.0), disc * uAmount);
}`;

// ---- glow -----------------------------------------------------------------

export const BLOOM_DOWN_SHADER = `${HEAD}
uniform sampler2D uSource;
uniform vec2 uTexel;
uniform float uFirst;
vec3 tap(vec2 offset) {
  vec3 color = texture(uSource, vUv + offset * uTexel).rgb;
  // Single very bright texels would shimmer as they move.
  return uFirst > 0.5 ? color / (1.0 + 0.25 * max(color.r, max(color.g, color.b))) : color;
}
void main() {
  vec3 color = tap(vec2(0.0)) * 0.25;
  color += (tap(vec2(-1.0, -1.0)) + tap(vec2(1.0, -1.0)) + tap(vec2(-1.0, 1.0)) + tap(vec2(1.0, 1.0))) * 0.125;
  color += (tap(vec2(-2.0, 0.0)) + tap(vec2(2.0, 0.0)) + tap(vec2(0.0, -2.0)) + tap(vec2(0.0, 2.0))) * 0.0625;
  fragColor = vec4(color, 1.0);
}`;

export const BLOOM_UP_SHADER = `${HEAD}
uniform sampler2D uSource;
uniform vec2 uTexel;
void main() {
  vec3 color = texture(uSource, vUv).rgb * 0.25;
  for (int i = 0; i < 4; i++) {
    vec2 side = vec2(i < 2 ? -1.0 : 1.0, i % 2 == 0 ? -1.0 : 1.0);
    color += texture(uSource, vUv + side * uTexel).rgb * 0.0625;
    vec2 axis = i < 2 ? vec2(side.y, 0.0) : vec2(0.0, side.y);
    color += texture(uSource, vUv + axis * uTexel).rgb * 0.125;
  }
  fragColor = vec4(color * 0.82, 1.0);
}`;

/** The last pass: glow, lens, the quiet place for the lyric, and film grain. */
export const GRADE_SHADER = `${HEAD}
uniform sampler2D uFilm, uGlow;
uniform vec2 uFilmTexel;
uniform float uTime, uExposure, uKick, uDrop, uSolo, uReading;
uniform vec4 uLyric;
uniform vec4 v4Bursts[${BURST_SLOTS}];
float hash(vec2 p) {
  vec3 q = fract(vec3(p.xyx) * 0.1031);
  q += dot(q, q.yzx + 33.33);
  return fract((q.x + q.y) * q.z);
}
void main() {
  float aspect = uRes.x / uRes.y;
  vec2 uv = vUv;
  vec2 fromCenter = uv - 0.5;
  // A touch sends a ring through the lens itself.
  for (int i = 0; i < ${BURST_SLOTS}; i++) {
    vec4 burst = v4Bursts[i];
    if (burst.z > 1.6) continue;
    vec2 away = (vUv - burst.xy) * vec2(aspect, 1.0);
    float distance = length(away);
    float ring = exp(-pow((distance - burst.z * 0.95) / 0.07, 2.0)) * exp(-burst.z * 2.6);
    uv -= away / max(distance, 1e-3) * vec2(1.0 / aspect, 1.0) * ring * 0.028 * burst.w;
  }
  // Colours only part ways near the edges, a little more on the drop.
  vec2 split = fromCenter * dot(fromCenter, fromCenter) * (0.006 + uDrop * 0.02);
  vec3 color = vec3(texture(uFilm, uv - split).r, texture(uFilm, uv).g, texture(uFilm, uv + split).b);
  color += texture(uGlow, uv).rgb * (0.13 + uDrop * 0.10);
  color *= uExposure;

  // The lyric's quiet place: darker, and never brighter than a white word can
  // stand on. It follows the words instead of cutting a band across the room.
  vec2 box = abs((vUv - uLyric.xy) * vec2(aspect, 1.0)) - vec2(uLyric.z * aspect, uLyric.w) * 0.86;
  float outside = length(max(box, 0.0));
  float quiet = (1.0 - smoothstep(0.0, 0.30, outside)) * uReading;
  float light = dot(color, vec3(0.2126, 0.7152, 0.0722));
  color *= mix(1.0, 0.44, quiet);
  float level = max(light * 0.44, 1e-4);
  color *= mix(1.0, min(1.0, 0.075 * log(1.0 + level / 0.075) / level), quiet);

  color *= 1.0 - smoothstep(0.35, 1.05, length(fromCenter * vec2(1.1, 1.0)) * 1.25) * 0.5;

  // A filmic shoulder that keeps the hue of bright lights.
  float peak = max(color.r, max(color.g, color.b));
  vec3 rolled = color / (1.0 + peak * 0.62);
  color = mix(rolled, vec3(dot(rolled, vec3(0.3333))), smoothstep(1.2, 7.0, peak) * 0.6);
  color = pow(clamp(color * 1.22, 0.0, 1.0), vec3(1.0 / 2.2));
  // Deep blacks and a firm middle: a night room, not a grey one.
  color = mix(color, color * color * (3.0 - 2.0 * color), 0.62);
  color = max(mix(vec3(dot(color, vec3(0.3, 0.6, 0.1))), color, 1.14), 0.0);
  float grain = hash(gl_FragCoord.xy + fract(uTime * 7.13) * 511.0) - 0.5;
  color += grain * (0.022 + 0.018 * (1.0 - smoothstep(0.0, 0.5, peak)));
  fragColor = vec4(color, 1.0);
}`;

// ---- worlds ---------------------------------------------------------------

const WORLD_HEAD = `${HEAD}
uniform float uTime, uTravel, uLift, uKick, uHit, uSpark, uVocal, uBeat, uBeatAge;
uniform float uSolo, uTension, uDrop, uSeed, uHasCover;
uniform vec2 uCamera;
uniform vec3 uPointer, uVoice, uPrimary, uSecondary, uAccent;
uniform float uBands[${SPECTRUM_BANDS}];
uniform vec4 v4Bursts[${BURST_SLOTS}];
uniform sampler2D uNoise, uCover, uFlow, uDye;

const float TAU = 6.2831853;

float hash1(float n) { return fract(sin(n * 127.1 + 11.7) * 43758.5453); }
float hash2(vec2 p) {
  vec3 q = fract(vec3(p.xyx) * 0.1031);
  q += dot(q, q.yzx + 33.33);
  return fract((q.x + q.y) * q.z);
}
vec2 hash22(vec2 p) { return vec2(hash2(p), hash2(p + 47.13)); }

float noise2(vec2 x) {
  vec2 i = floor(x), f = fract(x);
  f = f * f * (3.0 - 2.0 * f);
  return textureLod(uNoise, (i + f + 0.5) / 256.0, 0.0).g;
}
float noise3(vec3 x) {
  vec3 i = floor(x), f = fract(x);
  f = f * f * (3.0 - 2.0 * f);
  vec2 rg = textureLod(uNoise, (i.xy + vec2(37.0, 17.0) * i.z + f.xy + 0.5) / 256.0, 0.0).gr;
  return mix(rg.x, rg.y, f.z);
}
float fbm2(vec2 x) {
  float sum = 0.0, gain = 0.5;
  for (int i = 0; i < 4; i++) {
    sum += noise2(x) * gain;
    x = mat2(1.6, 1.2, -1.2, 1.6) * x + 7.3;
    gain *= 0.5;
  }
  return sum;
}
mat2 turn(float a) { float c = cos(a), s = sin(a); return mat2(c, -s, s, c); }
float band(float x) { return uBands[int(clamp(x, 0.0, 0.999) * ${SPECTRUM_BANDS}.0)]; }

/** The cover, or a disc in its colours when there is none. q runs -1..1. */
vec3 coverAt(vec2 q, float blur) {
  if (uHasCover > 0.5) return textureLod(uCover, q * 0.5 + 0.5, blur).rgb;
  float mixAt = 0.5 + 0.5 * sin(q.x * 1.7 + q.y * 2.3 + uSeed * TAU);
  return mix(uPrimary, uSecondary, mixAt) * (0.55 + 0.45 * q.y);
}
/** What the hand (r), the voice (g) and a touch (b) left here, 0..1. */
vec2 pool(vec2 uv) { return uv * ${1 - FLUID_MARGIN * 2} + ${FLUID_MARGIN}; }
vec3 wake() { return 1.0 - exp(-max(texture(uDye, pool(vUv)).rgb, 0.0) * 0.55); }
/** Screen position: height runs -1..1, width follows the aspect ratio. */
vec2 stage(vec2 uv) { return (uv * 2.0 - 1.0) * vec2(uRes.x / uRes.y, 1.0); }
`;

/** Niebla: flying over a sea of clouds, with the cover as the moon. */
const CLOUDS = `${WORLD_HEAD}
float cloud(vec3 q, float fine) {
  float hills = noise2(q.xz * 0.21 + 3.1);
  vec3 r = q + vec3(0.0, 0.0, uTime * 0.03);
  float sum = noise3(r * 0.75) * 0.50 + noise3(r * 1.6 + 5.2) * 0.27
    + noise3(r * 3.5 + 1.7) * 0.15 + mix(0.5, noise3(r * 7.4), fine) * 0.08;
  // Billows: sharp valleys between round heads.
  return sum * 4.6 - 2.30 + (hills - 0.42) * 1.9 - q.y * 1.35;
}
void main() {
  vec2 p = stage(vUv);
  vec2 flow = texture(uFlow, pool(vUv)).xy;
  vec3 dye = wake();

  vec2 moonAt = mix(vec2(0.0, 0.60), vec2(0.0, 0.20), uSolo) - uCamera * vec2(0.05, 0.03);
  float moonSize = mix(0.27, 0.46, uSolo) * (1.0 + uKick * 0.012);
  vec2 q = (p - moonAt) / moonSize;
  float away = length(p - moonAt);

  vec3 moonLight = mix(uPrimary, coverAt(vec2(0.0), 8.0) * 1.6 + 0.02, 0.35);
  float height = p.y + 0.18;
  vec3 color = mix(uSecondary * 0.030, uPrimary * 0.006, smoothstep(-0.1, 1.0, height));
  color += uSecondary * 0.045 * exp(-abs(height) * 3.0) * (0.5 + uLift);
  // Stars, thinned out by the moon's own light.
  vec2 cell = p * 26.0 + uCamera * 0.4;
  vec2 id = floor(cell);
  vec2 star = hash22(id) * 0.7 + 0.15;
  float twinkle = 0.6 + 0.4 * sin(uTime * (0.6 + 2.0 * hash2(id + 3.0)) + hash2(id) * 60.0);
  color += vec3(0.9, 0.95, 1.0) * smoothstep(0.075, 0.0, length(fract(cell) - star))
    * step(0.86, hash2(id + 9.0)) * twinkle * (0.5 + uSpark) * smoothstep(0.0, 0.5, height);
  color += moonLight * (0.030 / (away * away + 0.045)) * (0.5 + uLift * 0.7 + uKick * 0.5 + uDrop);
  float disc = smoothstep(1.0, 0.985, length(q));
  vec3 face = coverAt(q, 0.0) * (0.75 + 0.25 * sqrt(max(0.0, 1.0 - dot(q, q)))) * (0.8 + uSolo * 0.55 + uKick * 0.15);
  color = mix(color, face, disc);
  color += moonLight * exp(-pow((length(q) - 1.0) * 26.0, 2.0)) * (0.45 + uKick * 0.9);

  vec3 origin = vec3(uCamera.x * 0.9 + sin(uTravel * 0.11) * 0.8, 1.25 + uCamera.y * 0.22 - uLift * 0.16, uTravel * 1.7 + uSeed * 90.0);
  vec3 ray = normalize(vec3(p.x, p.y + 0.14, 1.75) - vec3(flow * 0.10, 0.0));
  ray.xy = turn(-uCamera.x * 0.035) * ray.xy;
  vec3 toMoon = normalize(vec3(moonAt.x, moonAt.y + 0.5, 1.2));
  vec4 sum = vec4(0.0);
  float grain = hash2(gl_FragCoord.xy + fract(uTime) * 61.0);
  if (ray.y < 0.30) {
    float t = 0.7 + grain * 0.10;
    vec2 storm = vec2(hash1(uBeat) - 0.5, 0.35 + hash1(uBeat + 5.0) * 0.9) * vec2(8.0, 7.0);
    float strike = exp(-uBeatAge * 5.0) * (0.06 + uLift * 0.50);
    for (int i = 0; i < 72; i++) {
      vec3 at = origin + ray * t;
      if (at.y > 1.5 && ray.y > 0.0) break;
      float fine = smoothstep(9.0, 3.0, t);
      float d = cloud(at, fine);
      if (d > 0.0) {
        float lit = clamp((d - cloud(at + toMoon * 0.34, fine)) * 0.85, 0.0, 1.0);
        float crown = smoothstep(-0.75, 0.55, at.y);
        vec3 tone = uSecondary * 0.007 + mix(uSecondary, moonLight, 0.4) * crown * crown * 0.06;
        tone += mix(moonLight, vec3(1.0), 0.30) * lit * (0.05 + crown * 1.35) * (0.42 + uLift * 0.75);
        // The beat lights the clouds from inside, somewhere new each time.
        vec2 gap = at.xz - origin.xz - storm;
        tone += mix(uAccent, moonLight, 0.3) * exp(-dot(gap, gap) * 0.30) * strike * (1.1 - crown * 0.6);
        tone += moonLight * (dye.r * 0.20 + dye.b * 0.7) * (0.3 + lit) + uPrimary * dye.g * 0.05;
        float alpha = clamp(d * 0.55, 0.0, 0.85);
        // Distance dissolves into the colour of the horizon.
        tone = mix(uSecondary * 0.045 * (0.5 + uLift), tone, exp(-t * 0.075));
        sum += vec4(tone * alpha, alpha) * (1.0 - sum.a);
        if (sum.a > 0.985) break;
      }
      t += max(0.05, t * 0.030) * (d < -0.35 ? 1.9 : 1.0);
      if (t > 24.0) break;
    }
  }
  color = color * (1.0 - sum.a) + sum.rgb;
  fragColor = vec4(color, 1.0);
}`;

/** Lluvia: the city through a wet window. The hand wipes the mist away. */
const DROPLETS = `${WORLD_HEAD}
float lamp(vec2 away, float radius, float soft) {
  float d = length(away);
  float disc = smoothstep(radius + soft, radius - soft, d);
  // Real out-of-focus lights are a little brighter at the rim.
  return disc * (0.62 + 0.5 * smoothstep(0.35, 1.0, d / radius));
}
vec3 lamps(vec2 p, float mist) {
  vec3 color = vec3(0.0);
  for (int layer = 0; layer < 3; layer++) {
    float depth = float(layer);
    float scale = 2.1 + depth * 1.5;
    vec2 at = p * scale + vec2(uTravel * (0.34 - depth * 0.09) + uCamera.x * (0.32 - depth * 0.08), depth * 3.7 + uSeed * 20.0);
    vec2 id = floor(at);
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
      vec2 cell = id + vec2(x, y);
      vec2 rnd = hash22(cell + depth * 17.0);
      if (rnd.x > 0.62) continue;
      vec2 center = cell + 0.5 + (hash22(cell + 31.0) - 0.5) * 0.7;
      float radius = 0.24 + rnd.y * 0.22;
      float pick = hash2(cell + 71.0);
      vec3 tone = pick < 0.42 ? uPrimary : pick < 0.74 ? uSecondary : pick < 0.92 ? uAccent : vec3(1.0, 0.86, 0.66);
      float alive = 0.30 + 1.9 * band(rnd.y) * (0.6 + 1.2 * rnd.x) + 0.6 * uKick * step(0.6, pick);
      color += tone * lamp(at - center, radius, 0.035 + mist * 0.22) * alive / (1.0 + depth * 0.5);
    }
  }
  return color;
}
vec3 city(vec2 p, float mist) {
  float street = -0.42;
  float wetness = smoothstep(street + 0.02, street - 0.10, p.y);
  bool wet = p.y < street;
  vec2 at = p;
  if (wet) {
    // The road doubles the lights, stretched and broken by the water.
    float depth = street - p.y;
    at.y = street + depth * 0.55;
    at.x += (noise2(vec2(p.x * 5.0, p.y * 26.0 - uTime * 0.7)) - 0.5) * 0.24 * (0.4 + depth);
  }
  vec3 color = lamps(at, wet ? 0.8 : mist) * mix(1.0, 0.45, wetness);
  color *= smoothstep(1.35, 0.1, abs(at.y - 0.05)) * (0.16 + uLift * 0.42);
  // The cover is the big sign across the street.
  vec2 sign = (at - mix(vec2(0.0, 0.52), vec2(0.0, 0.14), uSolo) + uCamera * 0.05) / mix(0.34, 0.60, uSolo);
  float d = length(sign);
  float edge = 0.03 + mist * 0.30;
  vec3 face = coverAt(sign, 0.5 + mist * 5.0);
  color = mix(color, face * (0.8 + uKick * 0.35 + uSolo * 0.5) * (wet ? 0.5 : 1.0), smoothstep(1.0 + edge, 1.0 - edge, d) * 0.93);
  vec3 glow = mix(uPrimary, coverAt(vec2(0.0), 8.0) * 1.5, 0.5);
  color += glow * 0.10 / (d * d + 0.7) * (0.6 + uKick * 0.6 + uDrop);
  color += mix(uSecondary, uPrimary, 0.5) * 0.016;
  return color;
}
/** One sheet of running drops: xy bends the light, z is water, w is wiped glass. */
vec4 running(vec2 p, float scale, float speed, float amount) {
  vec2 at = p * scale;
  float column = floor(at.x);
  float rnd = hash1(column + scale * 13.0);
  if (rnd > amount) return vec4(0.0);
  float rate = speed * (0.55 + 0.9 * hash1(column + 3.0));
  float cycle = 2.9 * scale;
  float fall = uTime * rate + uTravel * rate * 0.5 + rnd * 40.0;
  // Drops hesitate and then let go.
  fall += 0.32 * sin(fall * 2.1) + 0.14 * sin(fall * 5.3 + rnd * 9.0);
  float turnId = floor(fall * scale / cycle);
  float y = 1.35 * scale - mod(fall * scale, cycle);
  float wander = (noise2(vec2(at.y * 0.55 + turnId * 7.0, column * 3.1)) - 0.5) * 0.52;
  float x = fract(at.x) - 0.5 - wander;
  float size = 0.15 + 0.10 * hash1(column + turnId * 5.0);
  vec2 away = vec2(x, (at.y - y) * (at.y > y ? 0.62 : 1.0));
  float d = length(away) / size;
  float body = smoothstep(1.0, 0.72, d);
  vec4 result = vec4(away / size * body, body, body);
  float above = at.y - y;
  if (above > 0.0) {
    float fade = exp(-above * 0.42);
    float lane = smoothstep(size * 0.85 * (0.4 + 0.6 * fade), 0.0, abs(x)) * fade;
    result.w = max(result.w, lane);
    // What the drop leaves behind breaks into beads.
    vec2 bead = vec2(x, (fract(at.y * 2.6) - 0.5) / 2.6);
    float beadSize = size * 0.42 * fade * (0.5 + hash2(vec2(floor(at.y * 2.6), column)));
    float beadBody = smoothstep(1.0, 0.6, length(bead) / max(beadSize, 0.001)) * step(0.01, beadSize) * step(size, above);
    result.xyz = max(result.z, beadBody) == beadBody ? vec3(bead / max(beadSize, 0.001) * beadBody, beadBody) : result.xyz;
  }
  return result;
}
vec3 beads(vec2 p, float scale) {
  vec2 at = p * scale;
  vec2 id = floor(at);
  vec2 rnd = hash22(id + scale);
  float life = fract(uTime * 0.06 * (0.5 + rnd.x) + rnd.y);
  vec2 away = fract(at) - 0.5 - (hash22(id + 5.0) - 0.5) * 0.6;
  float size = 0.22 * rnd.x * smoothstep(0.0, 0.1, life) * smoothstep(1.0, 0.8, life);
  float body = smoothstep(1.0, 0.55, length(away) / max(size, 0.001)) * step(0.03, size);
  return vec3(away / max(size, 0.001) * body, body);
}
void main() {
  vec2 p = stage(vUv);
  vec3 dye = wake();
  vec2 flow = texture(uFlow, pool(vUv)).xy;
  vec2 glass = p + flow * 0.05;
  float rain = 0.62 + uLift * 0.30 + uDrop * 0.2;
  vec4 near = running(glass, 3.2, 0.34, rain);
  vec4 far = running(glass + 7.7, 6.2, 0.24, rain + 0.1);
  vec3 small = beads(glass, 15.0) + beads(glass + 3.3, 27.0) * 0.7;
  vec2 bend = near.xy * near.z * 0.55 + far.xy * far.z * 0.32 + small.xy * 0.20;
  float water = clamp(near.z + far.z + small.z, 0.0, 1.0);
  float wiped = clamp(max(near.w, far.w) + dye.r * 1.3 + dye.b * 1.8, 0.0, 1.0);
  // The voice warms the glass and lets the city through.
  float mist = clamp(0.86 - wiped - water - dye.g * 0.35 - uDrop * 0.4 - uSolo * 0.35, 0.03, 1.0);
  vec3 color = city(p - bend + flow * 0.03, mist);
  vec3 breath = mix(uSecondary, uPrimary, 0.5 + 0.5 * p.y);
  color = mix(color, color * 0.62 + breath * (0.030 + uLift * 0.020), mist * 0.8);
  color += uPrimary * dye.g * 0.05;
  // Each drop holds a little sky.
  vec2 tilt = near.z > 0.1 ? near.xy : far.z > 0.1 ? far.xy : small.xy;
  color += (mix(uPrimary, vec3(1.0), 0.6)) * water * smoothstep(0.30, 0.95, dot(tilt, normalize(vec2(-0.45, 0.9)))) * (0.20 + uSpark * 0.4);
  color *= 1.0 - water * smoothstep(0.55, 1.0, length(tilt)) * 0.45;
  color += mix(uPrimary, vec3(1.0), 0.4) * uDrop * uDrop * 0.12 * smoothstep(-0.2, 1.0, p.y);
  fragColor = vec4(color, 1.0);
}`;

/** Tinta: glossy ink poured by the band and stirred by hand. */
const LIQUID = `${WORLD_HEAD}
float level(vec2 uv) {
  vec3 ink = texture(uDye, uv).rgb;
  // Keeps rising with thickness, so even a deep pool has a surface.
  return 1.0 - exp(-sqrt(max(dot(ink, vec3(1.0)), 0.0)) * 0.62);
}
void main() {
  vec2 p = stage(vUv);
  vec2 texel = 1.0 / vec2(textureSize(uDye, 0));
  vec2 at = pool(vUv);
  vec3 ink = max(texture(uDye, at).rgb, 0.0);
  float here = level(at);
  vec2 slope = vec2(
    level(at + vec2(texel.x * 1.5, 0.0)) - level(at - vec2(texel.x * 1.5, 0.0)),
    level(at + vec2(0.0, texel.y * 1.5)) - level(at - vec2(0.0, texel.y * 1.5)));
  vec2 wide = vec2(
    level(at + vec2(texel.x * 6.0, 0.0)) - level(at - vec2(texel.x * 6.0, 0.0)),
    level(at + vec2(0.0, texel.y * 6.0)) - level(at - vec2(0.0, texel.y * 6.0)));
  vec3 normal = normalize(vec3(-slope * 7.0 - wide * 3.4, 1.0));
  // The key light hangs from the pointer when there is one.
  vec2 lampAt = mix(vec2(-0.55 + uCamera.x * 0.4, 0.85), stage(uPointer.xy), uPointer.z * 0.75);
  vec3 toLamp = normalize(vec3(lampAt - p, 0.75));
  vec3 halfway = normalize(toLamp + vec3(0.0, 0.0, 1.0));
  float diffuse = max(dot(normal, toLamp), 0.0);
  float gloss = pow(max(dot(normal, halfway), 0.0), 70.0);
  float sheen = pow(max(dot(normal, halfway), 0.0), 9.0);
  float edge = 1.0 - normal.z;

  vec3 body = ink / (1.0 + dot(ink, vec3(0.28)));
  vec3 color = body * (0.10 + diffuse * 0.55 + sheen * 0.25) * (0.75 + uLift * 0.55 + uKick * 0.25);
  color += mix(uAccent, vec3(1.0), 0.65) * gloss * smoothstep(0.12, 0.6, here) * (0.55 + uSpark * 0.8);
  color += mix(uSecondary, uPrimary, 0.5 + 0.5 * normal.x) * edge * smoothstep(0.05, 0.4, here) * 0.55;
  vec2 haze = p * 0.9 + vec2(uTravel * 0.05, 0.0);
  color += mix(uPrimary, uSecondary, fbm2(haze)) * 0.004 * (1.0 - here);
  color += uPrimary * exp(-dot(p, p) * 1.4) * uDrop * 0.12;
  fragColor = vec4(color, 1.0);
}`;

/** Pista: a mirror-black floor between pillars of light that play the song. */
const GRID = `${WORLD_HEAD}
/** The light a ray gathers from the pillars and the disc at the end. */
vec3 lights(vec3 origin, vec3 ray, float rough) {
  vec3 color = vec3(0.0);
  float flat2 = dot(ray.xz, ray.xz);
  float base = floor(origin.z / 2.4);
  for (int k = 0; k < 12; k++) {
    float row = base + float(k) + 1.0;
    float z = row * 2.4 - origin.z;
    float fade = exp(-z * 0.055) * smoothstep(0.0, 2.2, z);
    float voice = band(fract(hash1(row) * 0.85 + 0.05));
    float tall = 1.0 + voice * 4.6 + uDrop * 2.0 + uSolo * 0.4;
    for (int side = -1; side <= 1; side += 2) {
      vec2 post = vec2(float(side) * (2.35 + 0.25 * sin(row * 1.7)) - origin.x, z);
      float t = max(dot(post, ray.xz) / flat2, 0.0);
      float across = length(post - ray.xz * t);
      float y = origin.y + ray.y * t;
      float over = max(max(y - tall, -y), 0.0);
      float d2 = across * across + over * over;
      float size = 0.0011 + rough * 0.010 + t * t * 0.000004;
      vec3 tone = mix(uPrimary, uSecondary, 0.5 + 0.5 * sin(row * 0.9 + float(side)));
      tone = mix(tone, uAccent, step(0.82, hash1(row + float(side) * 3.0)));
      color += tone * fade * (0.30 + voice * 1.7 + uKick * 0.5) * (size / (d2 + size) * 1.5 + 0.010 / (d2 + 0.12));
    }
  }
  vec2 screen = ray.xy / max(ray.z, 0.05);
  vec2 discAt = mix(vec2(0.0, 0.36), vec2(0.0, 0.17), uSolo) - vec2(uCamera.x * 0.03, 0.0);
  float discSize = mix(0.17, 0.27, uSolo) * (1.0 + uKick * 0.02);
  vec2 q = (screen - discAt) / discSize;
  float d = length(q);
  float soft = 0.015 + rough * 0.5;
  float disc = smoothstep(1.0 + soft, 1.0 - soft, d);
  color = mix(color, coverAt(q, 0.6 + rough * 5.0) * (0.95 + uSolo * 0.5 + uKick * 0.2), disc);
  float ring = exp(-pow((d - 1.10) / (0.035 + rough * 0.25), 2.0));
  color += uPrimary * ring * (0.6 + uKick * 1.6 + uDrop * 2.0);
  color += mix(uPrimary, coverAt(vec2(0.0), 8.0) * 1.4, 0.4) * 0.030 / (d * d + 0.55) * (0.6 + uLift);
  color += uSecondary * 0.03 * exp(-abs(screen.y) * 9.0) * (0.4 + uLift);
  return color;
}
void main() {
  vec2 p = stage(vUv);
  vec3 dye = wake();
  vec2 flow = texture(uFlow, pool(vUv)).xy;
  vec3 origin = vec3(uCamera.x * 0.55, 1.05 + uCamera.y * 0.22 + uDrop * 0.12, uTravel * 2.6);
  vec3 ray = normalize(vec3(p.x, p.y + 0.22, 1.9));
  ray.xy = turn(uCamera.x * 0.03) * ray.xy;
  ray = normalize(ray);
  vec3 color;
  if (ray.y >= 0.0) {
    color = lights(origin, ray, 0.0);
  } else {
    float t = -origin.y / ray.y;
    vec3 at = origin + ray * t;
    float far = exp(-t * 0.05);
    vec2 tile = at.xz * 1.35;
    vec2 id = floor(tile);
    vec2 inside = abs(fract(tile) - 0.5);
    float width = 0.012 + t * 0.0022;
    float seam = smoothstep(0.5 - width * 2.0, 0.5 - width * 0.4, max(inside.x, inside.y));
    float wear = fbm2(at.xz * 2.3);
    vec2 bump = (vec2(noise2(at.xz * 9.0), noise2(at.xz * 9.0 + 31.0)) - 0.5) * 0.035 + flow * 0.05;
    vec3 mirrored = normalize(vec3(ray.x + bump.x, -ray.y + abs(bump.y) * 0.5, ray.z));
    float grazing = pow(1.0 - max(-ray.y, 0.0), 3.0);
    color = lights(origin, mirrored, 0.10 + wear * 0.22) * (0.24 + 0.6 * grazing) * (1.0 - seam * 0.7);
    // Tiles take turns with the beat and rings run outwards from it.
    float reach = length(at.xz - origin.xz - vec2(0.0, 2.0));
    float wave = exp(-pow((reach - uBeatAge * 9.0) / 1.1, 2.0)) * exp(-uBeatAge * 1.6);
    float turnOn = step(0.74 - uLift * 0.22, hash2(id + floor(uBeat) * 3.7)) * exp(-uBeatAge * 2.6);
    float glow = wave * (0.5 + uLift) + turnOn * (0.12 + uLift * 0.45);
    for (int i = 0; i < ${BURST_SLOTS}; i++) {
      vec2 touch = stage(v4Bursts[i].xy);
      vec3 toTouch = vec3(touch.x, min(touch.y + 0.22, -0.12), 1.9);
      vec2 hit = toTouch.xz * (origin.y / -toTouch.y);
      float ring = (length(at.xz - origin.xz - hit) - v4Bursts[i].z * 6.0) / 0.55;
      glow += exp(-ring * ring) * exp(-v4Bursts[i].z * 1.5) * 2.4 * v4Bursts[i].w;
    }
    glow += dye.r * 1.5 + dye.g * 0.35;
    vec3 tone = mix(uPrimary, uSecondary, hash2(id + 0.5));
    tone = mix(tone, uAccent, step(0.88, hash2(id + 8.0)));
    float panel = smoothstep(0.5, 0.40, max(inside.x, inside.y));
    color += tone * glow * far * panel * 0.30 * (0.55 + 0.45 * wear * 2.0);
    color += mix(uPrimary, uSecondary, 0.5) * seam * far * (0.018 + uLift * 0.03 + glow * 0.10);
  }
  float smoke = noise3(vec3(p * vec2(1.6, 3.2) + vec2(uTravel * 0.15, 0.0) - flow, uTime * 0.12));
  color += mix(uPrimary, uSecondary, smoke) * smoke * smoke * exp(-abs(p.y + 0.22) * 2.8) * (0.015 + uLift * 0.035 + dye.g * 0.02);
  fragColor = vec4(color, 1.0);
}`;

/** Haz: the front row of a show. The singer's hand points the lights. */
const LASER = `${WORLD_HEAD}
/** A cone of light from a point: x is the core, y the halo around it. */
vec2 beam(vec2 p, vec2 from, float angle, float width, float reach) {
  vec2 dir = vec2(sin(angle), -cos(angle));
  vec2 away = p - from;
  float along = dot(away, dir);
  if (along < 0.0) return vec2(0.0);
  float across = abs(dot(away, vec2(dir.y, -dir.x)));
  float spread = width + along * width * 1.9;
  float core = exp(-pow(across / spread, 2.0));
  float halo = exp(-across / (spread * 2.6));
  return vec2(core, halo * 0.34) * exp(-along * reach) * smoothstep(0.0, 0.05, along);
}
float aim(vec2 from, float angle) {
  vec2 to = stage(uPointer.xy) - from;
  float wanted = atan(to.x, -to.y);
  return mix(angle, wanted, uPointer.z * 0.82);
}
/** Rows of people against the light. x is body, y its lit edge. */
vec2 crowd(vec2 p) {
  vec2 result = vec2(0.0);
  for (int row = 0; row < 3; row++) {
    float r = float(row);
    float scale = mix(8.2, 4.6, r * 0.5);
    float x = p.x * scale + r * 3.7 + uSeed * 30.0 + uCamera.x * (0.25 + r * 0.35);
    float cell = floor(x);
    float shape = 9.0, top = 0.0;
    for (int j = -1; j <= 1; j++) {
      float id = cell + float(j);
      float rnd = hash1(id + r * 41.0), rnd2 = hash1(id * 1.7 + r * 13.0 + 5.0);
      float bounce = (uKick * 0.13 + 0.04 * sin(uTravel * 3.0 + rnd * TAU)) * (0.4 + rnd2) * (0.35 + uLift);
      vec2 at = vec2(x - id - 0.5 - (rnd - 0.5) * 0.3, (p.y + 0.76 + r * 0.10 - rnd2 * 0.05) * scale - bounce);
      float head = length(at * vec2(1.14, 0.88)) - 0.235;
      // Shoulders run into the neighbours', so the row reads as one mass.
      float body = (length(vec2(at.x * 0.62, min(at.y + 0.62, 0.0) * 0.2 + max(at.y + 0.62, 0.0))) - 0.42) * 1.1;
      float person = min(head, body);
      if (rnd2 < 0.14 + uLift * 0.42 + uDrop * 0.3) {
        // An arm up, swaying with the song.
        float side = rnd > 0.5 ? 1.0 : -1.0;
        float sway = 0.14 * sin(uTravel * 1.7 + rnd * 9.0);
        vec2 a = vec2(side * 0.36, -0.42), elbow = vec2(side * (0.46 + sway * 0.4), 0.10);
        vec2 hand = vec2(side * (0.30 + sway * 1.6), 0.56 + 0.22 * rnd);
        vec2 pa = at - a, ba = elbow - a, pb = at - elbow, bb = hand - elbow;
        float h = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0), g = clamp(dot(pb, bb) / dot(bb, bb), 0.0, 1.0);
        person = min(person, length(pa - ba * h) - 0.095);
        person = min(person, length(pb - bb * g) - mix(0.085, 0.060, g));
        person = min(person, length((at - hand - vec2(0.0, 0.07)) * vec2(1.0, 0.8)) - 0.088);
      }
      shape = min(shape, person);
    }
    float blur = 0.022 + r * 0.030;
    float solid = smoothstep(blur, -blur, shape);
    float edge = smoothstep(-0.10 - blur, 0.02, shape) * solid * exp(-r * 1.6) * 0.16;
    result = vec2(max(result.x, solid), mix(result.y, edge, solid));
  }
  return result;
}
void main() {
  vec2 p = stage(vUv);
  float aspect = uRes.x / uRes.y;
  vec3 dye = wake();
  vec2 flow = texture(uFlow, pool(vUv)).xy;
  vec2 look = p + uCamera * vec2(0.05, 0.03);
  vec2 drift = look * 1.25 - flow * 0.35 + vec2(uTravel * 0.10, -uTime * 0.03);
  float smoke = noise3(vec3(drift, uTime * 0.10)) * 0.6 + noise3(vec3(drift * 2.7, uTime * 0.16 + 4.0)) * 0.4;
  smoke = 0.06 + pow(smoke, 2.6) * 3.2 + dye.r * 0.25;

  vec3 color = mix(uSecondary, uPrimary, 0.5 + 0.5 * p.y) * 0.012 * smoke;
  // The screen at the back of the stage, made of lamps.
  vec2 screenAt = mix(vec2(0.0, 0.50), vec2(0.0, 0.16), uSolo);
  float screenSize = mix(0.30, 0.56, uSolo);
  vec2 q = (look - screenAt) / screenSize;
  float pitch = 46.0;
  vec2 dot2 = fract(q * pitch * 0.5) - 0.5;
  vec3 face = coverAt((floor(q * pitch * 0.5) + 0.5) / (pitch * 0.5), 1.5);
  float bulb = smoothstep(0.50, 0.24, length(dot2));
  color += face * bulb * smoothstep(1.0, 0.985, length(q)) * (1.0 + uSolo * 1.1 + uKick * 0.4);
  color += mix(uPrimary, coverAt(vec2(0.0), 8.0) * 1.4, 0.5) * 0.014 / (dot(q, q) * 0.25 + 0.30) * (0.4 + uLift) * smoke;

  float open = 0.30 + uLift * 0.75 + uDrop * 0.45 - uTension * 0.25;
  // The rig above the band.
  for (int i = 0; i < 8; i++) {
    float n = float(i) - 3.5;
    vec2 from = vec2(n / 3.5 * aspect * 0.86, 1.06);
    float swing = n / 3.5 * open * 0.55 + sin(uTravel * 0.52 + n * 0.75 + uSeed * TAU) * 0.34 * open;
    vec2 light = beam(look, from, aim(from, -swing * 1.2), 0.026, 0.42);
    vec3 tone = i % 3 == 0 ? uSecondary : i % 3 == 1 ? uPrimary : mix(uPrimary, uAccent, 0.75);
    float power = 0.34 + uLift * 0.55 + band(0.08 + float(i) * 0.11) * 0.75 + uDrop * 0.7;
    color += tone * (light.x * 0.85 + light.y * 0.22) * smoke * power * 0.62;
    float lens = length(look - from);
    color += mix(tone, vec3(1.0), 0.5) * 0.0032 / (lens * lens + 0.0016) * power;
  }
  // Floor cannons: silent in the verse, a fan in the chorus.
  float fan = smoothstep(0.35, 0.85, uLift + uDrop * 0.5);
  if (fan > 0.01) {
    for (int side = -1; side <= 1; side += 2) {
      vec2 from = vec2(float(side) * aspect * 0.80, -0.62);
      for (int i = 0; i < 6; i++) {
        float n = float(i) - 2.5;
        float angle = 3.14159 + float(side) * (0.42 + 0.14 * sin(uTravel * 0.8)) + n * 0.115 * (0.6 + 0.4 * sin(uTravel * 1.1 + float(side)));
        vec2 light = beam(look, from, angle, 0.0036, 0.34);
        color += uAccent * (light.x * 2.2 + light.y * 0.5) * (0.4 + smoke) * fan * (0.35 + uKick * 0.8 + uSpark * 0.4);
      }
    }
  }
  color += uPrimary * dye.g * 0.05 * smoke + mix(uAccent, vec3(1.0), 0.5) * dye.b * 0.7 * smoke;
  // Light pools in the haze over the crowd.
  color += mix(uPrimary, uSecondary, 0.5 + 0.5 * sin(p.x * 1.3 + uTravel * 0.2)) * exp(-pow((p.y + 0.66) / 0.24, 2.0))
    * smoke * (0.04 + uLift * 0.09 + uKick * 0.10);
  if (p.y < -0.18) {
    vec2 people = crowd(p);
    vec3 rim = mix(uPrimary, uSecondary, 0.5 + 0.5 * sin(p.x * 2.1 + uTravel * 0.4)) * (0.08 + uLift * 0.22 + uKick * 0.30);
    color = mix(color, vec3(0.0015), people.x) + rim * people.y;
  }
  fragColor = vec4(color, 1.0);
}`;

/** Brasas: the cover eclipses a fire, and the night fills with embers. */
const BLAZE = `${WORLD_HEAD}
vec3 heat(float t) {
  // The song's own fire: from its deep colour, through its light, to white.
  vec3 deep = mix(uSecondary, vec3(1.0, 0.12, 0.02), 0.35);
  vec3 warm = mix(uPrimary, vec3(1.0, 0.42, 0.08), 0.35);
  vec3 tone = mix(deep * 0.30, warm, smoothstep(0.08, 0.55, t));
  tone = mix(tone, mix(uAccent, vec3(1.0, 0.92, 0.72), 0.6) * 1.7, smoothstep(0.5, 1.0, t));
  return tone * t * t * 1.9;
}
vec3 embers(vec2 p, vec2 flow) {
  vec3 color = vec3(0.0);
  for (int layer = 0; layer < 6; layer++) {
    float depth = float(layer);
    float scale = 2.6 + depth * 1.9;
    float rise = uTravel * (0.66 - depth * 0.07) + uTime * 0.06;
    vec2 at = p + flow * (0.16 - depth * 0.02) + uCamera * (0.14 - depth * 0.022);
    at.x += sin(at.y * 2.3 + uTime * 0.5 + depth * 2.0) * 0.07;
    at = at * scale - vec2(0.0, rise * scale) + depth * 9.1 + uSeed * 50.0;
    vec2 id = floor(at);
    vec2 rnd = hash22(id);
    if (rnd.x > 0.20 + uLift * 0.34 + uDrop * 0.3) continue;
    vec2 center = 0.5 + (hash22(id + 21.0) - 0.5) * 0.44
      + 0.07 * vec2(sin(uTime * 2.0 + rnd.y * 40.0), cos(uTime * 1.6 + rnd.x * 40.0));
    vec2 away = (fract(at) - center) * vec2(1.0, 0.72 - uLift * 0.2);
    float size = 0.010 + 0.016 * rnd.y * rnd.y;
    float d = length(away);
    float flicker = 0.55 + 0.45 * sin(uTime * (5.0 + rnd.y * 9.0) + rnd.x * 80.0);
    // The glow ends inside its own cell, so no spark is ever cut.
    float light = (size * size / (d * d + size * size * 0.4)) * smoothstep(0.14, 0.02, d);
    float near = smoothstep(1.15, -0.6, p.y);
    color += heat(0.34 + 0.30 * rnd.y) * light * flicker * (3.0 + uSpark * 3.5) * (0.35 + near) / (1.0 + depth * 0.2);
  }
  return color;
}
void main() {
  vec2 p = stage(vUv);
  vec3 dye = wake();
  vec2 flow = texture(uFlow, pool(vUv)).xy;
  // Hot air bends whatever is behind it.
  vec2 shimmer = vec2(noise2(p * vec2(7.0, 4.0) - vec2(0.0, uTime * 1.6)) - 0.5, 0.0) * 0.010 * (1.0 + uLift);
  vec2 at = p + shimmer - uCamera * vec2(-0.05, -0.03);

  vec2 center = mix(vec2(0.0, 0.50), vec2(0.0, 0.10), uSolo);
  float size = mix(0.30, 0.52, uSolo) * (1.0 + uKick * 0.018);
  vec2 q = (at - center) / size;
  float d = length(q);
  float angle = atan(q.x, q.y);
  vec3 color = heat(0.10) * 0.10 * exp(-length(at - center) * 0.9);

  // Tongues of flame, pulled outwards and slightly up.
  vec2 polar = vec2(cos(angle), sin(angle));
  float reach = (d - 1.0) / (0.42 + uLift * 0.55 + uKick * 0.38 + uDrop * 0.8 + uSolo * 0.15);
  float swirl = noise3(vec3(polar * 1.7 + uSeed * 9.0, d * 0.9 - uTravel * 0.75)) - 0.5;
  float tongues = noise3(vec3(polar * (3.4 + swirl * 1.2), d * 1.5 - uTravel * 1.25)) * 0.62
    + noise3(vec3(polar * 7.5 + swirl * 2.0, d * 2.4 - uTravel * 2.0)) * 0.38;
  float flame = clamp(tongues * 1.55 - max(reach, 0.0) * 1.05 + 0.10 * cos(angle), 0.0, 1.0);
  flame *= smoothstep(-0.06, 0.04, d - 1.0) * exp(-max(reach, 0.0) * 1.1);
  color += heat(flame) * (0.75 + uLift * 0.8 + uKick * 0.4);
  float rim = exp(-pow((d - 1.0) / 0.022, 2.0)) + 0.35 * exp(-abs(d - 1.0) / 0.07);
  color += mix(uAccent, vec3(1.0, 0.9, 0.75), 0.6) * rim * (0.8 + uKick * 1.6 + uDrop * 2.0);
  float disc = smoothstep(1.0, 0.985, d);
  float shade = pow(clamp(d, 0.0, 1.0), 2.2);
  color = mix(color, coverAt(q, 0.0) * (0.42 + 0.55 * uSolo + 0.25 * shade + uKick * 0.12), disc);

  // The ground burns low, and climbs with the chorus.
  vec2 fire = vec2(at.x * 1.5 + flow.x, at.y * 1.1 - uTravel * 0.85);
  float warp = fbm2(fire * 1.3 + vec2(0.0, uTravel * 0.2));
  float wall = fbm2(fire * vec2(1.5, 0.9) + warp * 1.1);
  float climb = (at.y + 1.05) / (0.30 + uLift * 0.30 + uDrop * 0.35 + uKick * 0.06);
  float ground = clamp(wall * 1.72 - 0.10 - climb * 0.86, 0.0, 1.0);
  color += heat(ground * 0.88) * 0.85 * (1.0 - disc);
  color += heat(0.42) * 0.32 * exp(-max(at.y + 1.0, 0.0) * 2.6) * (0.5 + uLift);

  vec3 sparks = embers(p, flow);
  color += sparks * (1.0 - disc * 0.75);
  // A touch throws sparks that fall back.
  for (int i = 0; i < ${BURST_SLOTS}; i++) {
    float age = v4Bursts[i].z;
    if (age > 1.8 || v4Bursts[i].w <= 0.0) continue;
    vec2 from = stage(v4Bursts[i].xy);
    if (length(p - from) > 1.5) continue;
    for (int s = 0; s < 22; s++) {
      float id = float(s) + v4Bursts[i].x * 91.0;
      float a = hash1(id) * TAU, speed = 0.30 + 0.85 * hash1(id + 7.0);
      vec2 spot = from + vec2(cos(a), sin(a)) * speed * (1.0 - exp(-age * 2.3)) * 0.85 - vec2(0.0, 0.30 * age * age);
      vec2 gap = p - spot;
      color += heat(0.95) * 0.00010 / (dot(gap, gap) + 0.00006) * exp(-age * 2.4) * v4Bursts[i].w;
    }
  }
  color += heat(clamp(dye.r * 0.45 + dye.g * 0.16 + dye.b * 0.6, 0.0, 0.8)) * 0.45 * smoothstep(0.2, 0.75, warp);
  fragColor = vec4(color, 1.0);
}`;

export const WORLD_SHADERS: Record<KaraokeScene, string> = {
  clouds: CLOUDS,
  droplets: DROPLETS,
  liquid: LIQUID,
  grid: GRID,
  laser: LASER,
  blaze: BLAZE,
};
