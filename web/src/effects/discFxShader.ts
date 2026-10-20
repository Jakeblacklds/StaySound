/**
 * Everything a theme draws on and around the disc, in one small canvas centred
 * on the cover:
 *
 *  - RING (Waveform): the spectrum worn as a mirrored ring of round-capped bars,
 *    lows at six o'clock and air at twelve. At rest every bar is a dot.
 *  - GLASS (Refracción): the cover seen through a glass dome — a bevel, a breath
 *    with the low end, one ripple per beat — plus the caustic halo it throws and
 *    the wake of each ripple leaving the rim. Without a readable cover (a video,
 *    a tainted image) only the glass's highlights are drawn over what is there.
 *  - MATRIX (Psicodelia, in the bar): a halftone bloom around the disc whose
 *    dots swell as each beat's wavefront passes.
 *
 * GLSL twins of Android's KaraokeLensShader, the waveform ring and the dot
 * matrix's halftone. Output is premultiplied.
 */
export const DISC_FX_RING = 0;
export const DISC_FX_GLASS = 1;
export const DISC_FX_MATRIX = 2;

/** Bars in half of the ring at most; the other half mirrors it. */
export const DISC_FX_MAX_BARS = 64;

export const DISC_FX_FRAGMENT = `#version 300 es
precision highp float;

uniform vec2 uRes;
uniform vec2 uCenter;      // disc centre, px from the top-left
uniform float uRadius;
uniform float uUnit;       // one CSS px in canvas px
uniform float uTime;
uniform float uMode;
uniform float uMaster;
uniform vec3 uTint;
uniform vec3 uTint2;       // the track's second colour, for the top of the ring and the caustics
uniform vec3 uHot;
uniform vec3 uBeat;        // pulse, swell, seconds since the onset
uniform float uBass;

// Ring
uniform float uLevels[64];
uniform float uPeaks[64];  // where each bar last reached, falling slowly
uniform float uBars;       // bars in half of the ring
uniform vec3 uRing;        // gap, reach, stroke — px
uniform vec3 uRoot;        // bar colour at the rim
uniform vec3 uTip;         // bar colour at full height, low bands
uniform vec3 uTip2;        // the same for the high bands
uniform float uBreath;     // 1 while playing; a slow dim breath when paused
uniform float uMargin;     // px between the disc and the canvas edge

// Glass
uniform sampler2D uCover;
uniform float uHasCover;
uniform vec2 uCoverScale;  // crops a non-square cover to the disc
uniform vec3 uRipple;      // seconds a ripple takes to cross, its strength, wake seconds
uniform vec2 uWake;        // how far the wake travels (in radii), its weight

out vec4 fragColor;

const float PI = 3.14159265;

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

float gauss(float x) {
  return exp(-min(x * x, 24.0));
}

// --- Waveform -----------------------------------------------------------------
vec4 ring(vec2 rel, float d) {
  float gap = uRing.x;
  float reach = uRing.y;
  float stroke = uRing.z;
  float dotLen = 0.6 * uUnit;

  // A soft bloom behind the disc, breathing with the low end. It is spent by the
  // canvas edge, so the square it is drawn in never shows.
  float away = 1.0 - clamp((d - uRadius) / uMargin, 0.0, 1.0);
  float bloom = step(uRadius, d) * away * away * away * (0.07 + 0.15 * uBass);

  // Bar 0 sits just right of six o'clock; the ring runs counter-clockwise.
  float bars = uBars * 2.0;
  float barF = mod((PI * 0.5 - atan(rel.y, rel.x)) * uBars / PI, bars);
  float k = floor(barF);
  float mirrored = k < uBars ? k : bars - 1.0 - k;
  int index = int(clamp(mirrored, 0.0, 63.0));
  float level = uLevels[index];
  float peak = max(uPeaks[index], level);
  // Lows at the bottom in the accent, the air at the top in the second colour.
  float height = mirrored / max(uBars - 1.0, 1.0);

  float da = (barF - (k + 0.5)) * PI / uBars;
  float radial = d * cos(da);
  float lateral = d * sin(da);
  float base = uRadius + gap;
  float outer = base + dotLen + reach * level;
  float sd = length(vec2(lateral, radial - clamp(radial, base, outer))) - stroke * 0.5;

  // A wide, faint pass under a crisp one: each bar reads as a lit filament.
  float aa = 0.75;
  float crisp = 1.0 - smoothstep(-aa, aa, sd);
  float wide = (1.0 - smoothstep(-aa, aa, sd - stroke * 0.85)) * 0.17;
  float t = clamp((radial - base) / (reach + dotLen), 0.0, 1.0);
  // Dim at the root, lit at the tip: a short bar stays quiet, a tall one glows.
  vec3 tip = mix(uTip, uTip2, smoothstep(0.25, 0.95, height));
  vec3 col = mix(uRoot, tip, t);
  float a = max(crisp, wide * (1.0 + level)) * mix(0.59, 1.0, t) * uBreath;

  // A cap that marks where the bar last reached and drifts back down to it.
  float capAt = base + dotLen + reach * peak + stroke * 1.6;
  float cap = 0.0;
  if (peak > level + 0.04) {
    float capD = length(vec2(lateral, radial - capAt)) - stroke * 0.55;
    cap = (1.0 - smoothstep(-aa, aa, capD)) * 0.8 * uBreath;
  }

  vec3 rgb = col * a + tip * cap + uTint * bloom;
  return vec4(rgb, max(max(a, cap), bloom)) * uMaster;
}

// --- Refracción ---------------------------------------------------------------
vec4 glassInside(vec2 p, vec2 rel, float d) {
  float age = uBeat.z;
  float rippleSeconds = uRipple.x;
  float strength = uRipple.y;
  float breath = uBass;
  vec2 dir = rel / max(d, 0.0001);
  float u = d / uRadius;

  float bevel = smoothstep(0.78, 1.0, u);
  bevel *= bevel;
  float disp = -bevel * uRadius * 0.075;
  disp -= u * (1.0 - bevel) * uRadius * 0.014 * breath;

  // One travelling crest: the derivative of a gaussian, so the picture is
  // pushed out ahead of the front and drawn back behind it.
  float life = age / rippleSeconds;
  float front = life * uRadius;
  float x = (d - front) / (uRadius * 0.085);
  float fade = strength * (1.0 - smoothstep(0.55, 1.05, life)) * smoothstep(0.0, 0.12, life);
  float crest = gauss(x);
  float wave = -x * crest * 1.65;
  disp += wave * fade * uRadius * 0.016;

  vec2 off = dir * disp;
  float split = (bevel * 0.5 + abs(wave) * fade * 0.6) * uRadius * 0.006;

  vec3 col = vec3(0.0);
  float a = 0.0;
  if (uHasCover > 0.5) {
    vec2 origin = uCenter - vec2(uRadius);
    float size = uRadius * 2.0;
    vec2 uv = (p + off - origin) / size;
    vec2 uvR = (p + off + dir * split - origin) / size;
    vec2 uvB = (p + off - dir * split - origin) / size;
    col = vec3(
      texture(uCover, 0.5 + (uvR - 0.5) * uCoverScale).r,
      texture(uCover, 0.5 + (uv - 0.5) * uCoverScale).g,
      texture(uCover, 0.5 + (uvB - 0.5) * uCoverScale).b
    );
    a = 1.0;
    // Depth where the bevel begins.
    col *= 1.0 - bevel * (1.0 - bevel) * 0.34;
  }

  // The crest catches the light.
  float glow = crest * fade * 0.11;

  // Broad sheen: a soft diagonal band that drifts very slowly.
  float along = dot(rel, normalize(vec2(0.5, 0.86))) / uRadius;
  float band = (along + 0.46 + 0.05 * sin(uTime * 0.21)) / 0.24;
  glow += gauss(band) * (1.0 - u * u) * 0.075;

  // Specular arcs hugging the rim: key from the upper left, fill opposite.
  float w = uRadius * 0.016;
  float arc = smoothstep(uRadius - w * 2.2, uRadius - w * 1.2, d)
            * (1.0 - smoothstep(uRadius - w * 1.2, uRadius - w * 0.2, d));
  float key = pow(max(dot(dir, normalize(vec2(-0.55, -0.84))), 0.0), 7.0);
  float fill = pow(max(dot(dir, normalize(vec2(0.62, 0.78))), 0.0), 12.0) * 0.42;
  float spec = clamp(arc * (key + fill) * (0.72 + 0.28 * breath), 0.0, 1.0);

  // With a cover the glass is opaque; without one only its light is laid over.
  if (a > 0.5) {
    col += uHot * glow;
    return vec4(mix(col, uHot, spec), 1.0);
  }
  float light = clamp(glow * 1.6 + spec, 0.0, 1.0);
  return vec4(uHot * light, light);
}

vec4 glassOutside(vec2 rel, float d) {
  float pulse = clamp(uBeat.x, 0.0, 1.0);
  float u = d / uRadius;

  // Caustic halo hugging the rim; it swells with the low end.
  float halo;
  vec3 haloCol;
  if (u < 1.005) {
    halo = smoothstep(0.97, 1.005, u) * 0.745;
    haloCol = uHot;
  } else if (u < 1.10) {
    float t = (u - 1.005) / 0.095;
    halo = mix(0.745, 0.25, t);
    haloCol = mix(uHot, uTint, t);
  } else {
    halo = mix(0.25, 0.0, clamp((u - 1.10) / 0.40, 0.0, 1.0));
    haloCol = uTint;
  }
  halo *= 0.43 + 0.43 * uBass + 0.14 * pulse;

  // Light through glass: slow caustic threads on the floor around the disc.
  float angle = atan(rel.y, rel.x);
  vec2 cq = vec2(angle * 3.0, (u - 1.0) * 7.0);
  float n = vnoise(cq + vec2(uTime * 0.11, -uTime * 0.07)) + 0.5 * vnoise(cq * 2.1 - vec2(uTime * 0.05, uTime * 0.09));
  float thread = pow(1.0 - abs(sin(n * 4.2)), 14.0);
  float band = smoothstep(1.0, 1.06, u) * (1.0 - smoothstep(1.12, 1.48, u));
  float caustic = thread * band * (0.08 + 0.22 * uBass + 0.08 * pulse);

  // Each ripple leaves the glass at the rim and keeps travelling as a thinning ring.
  float exit = uBeat.z - uRipple.x;
  float wakeSeconds = uRipple.z;
  vec3 rgb = haloCol * halo + mix(uHot, uTint2, 0.35) * caustic;
  float a = max(halo, caustic);
  if (exit > 0.0 && exit < wakeSeconds && uRipple.y > 0.02) {
    float k = exit / wakeSeconds;
    float fade = (1.0 - k) * (1.0 - k) * uRipple.y;
    float radius = uRadius * (1.02 + uWake.x * (1.0 - (1.0 - k) * (1.0 - k)));
    float soft = (5.0 + 16.0 * k) * uWake.y * uUnit * 0.5;
    float broad = gauss((d - radius) / max(soft, 0.5)) * 0.27 * fade;
    // The crest splits a hair, warm outside and cool inside, as light through glass does.
    float spread = (1.0 + 2.5 * k) * uUnit;
    float lineOut = gauss((d - radius - spread) / (0.9 * uUnit)) * 0.55 * fade;
    float line = gauss((d - radius) / (0.9 * uUnit)) * 0.75 * fade;
    float lineIn = gauss((d - radius + spread) / (0.9 * uUnit)) * 0.55 * fade;
    rgb += uTint * broad + uHot * line + uTint * lineOut + uTint2 * lineIn;
    a = max(a, max(broad, max(line, max(lineOut, lineIn))));
  }
  return vec4(rgb, a);
}

// --- Psicodelia in the bar ------------------------------------------------------
vec4 halftone(vec2 p, vec2 rel) {
  float pulse = clamp(uBeat.x, 0.0, 1.0);
  float age = uBeat.z;
  float cell = 5.4545 * uUnit;
  vec2 cellIndex = floor(p / cell);
  vec2 centre = (cellIndex + 0.5) * cell;
  float d = length(centre - uCenter);
  float u = d / uRadius;
  if (u < 1.06) { return vec4(0.0); }

  // A slow field decides where the bloom reaches; the beat only swells its edge.
  vec2 q = (centre - uCenter) / uRadius;
  float field = vnoise(q * 0.9 + vec2(uTime * 0.05, -uTime * 0.035));
  float reachOut = 1.55 + 1.05 * field;
  float body = 1.0 - smoothstep(1.0, reachOut, u);

  // One wavefront per onset, leaving the cover.
  float front = (u - 1.0 - age * 2.6) / 0.42;
  float life = smoothstep(0.0, 0.12, age) * (1.0 - smoothstep(0.20, 0.42, age));
  float wave = gauss(front) * pulse * life;

  float lit = clamp(body * (0.55 + 0.45 * field) + pulse * 0.10 * body + wave * 0.22, 0.0, 1.0);
  float radius = mix(0.09, 0.47, lit * lit * (3.0 - 2.0 * lit)) * (1.0 + pulse * 0.06 + wave * 0.05);
  float dist = length(fract(p / cell) - 0.5);
  float aa = 1.0 / cell + 0.0001;
  float mark = 1.0 - smoothstep(radius - aa, radius + aa, dist);
  float a = mark * lit * 0.72 * uMaster;
  // Inner dots in the accent, the bloom's edge in the second colour.
  return vec4(mix(uTint, uTint2, smoothstep(1.3, 2.4, u)) * a, a);
}

void main() {
  vec2 p = vec2(gl_FragCoord.x, uRes.y - gl_FragCoord.y);
  vec2 rel = p - uCenter;
  float d = length(rel);

  if (uMode < 0.5) {
    fragColor = ring(rel, d);
  } else if (uMode < 1.5) {
    float inside = 1.0 - smoothstep(uRadius - 0.75, uRadius + 0.75, d);
    vec4 inner = inside > 0.0 ? glassInside(p, rel, min(d, uRadius)) : vec4(0.0);
    vec4 outer = inside < 1.0 ? glassOutside(rel, d) : vec4(0.0);
    fragColor = mix(outer, inner, inside) * uMaster;
  } else {
    fragColor = halftone(p, rel);
  }
}
`;
