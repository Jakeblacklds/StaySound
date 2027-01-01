import { GLASS_OPTICS } from './glassOptics';

/**
 * Everything a theme draws on and around the disc, in one small canvas centred
 * on the cover:
 *
 *  - RING (Waveform): the spectrum worn as a mirrored ring of round-capped bars,
 *    lows at six o'clock and air at twelve. At rest every bar is a dot.
 *  - GLASS (Refracción): palette-lit facets and a transparent highlight over
 *    the original artwork, identical for video and still covers.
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
uniform float uBreath;     // 1 while playing; fades to a steady idle level
uniform float uMargin;     // px between the disc and the canvas edge

// Glass
uniform vec4 uRipple;      // progressively delayed accents from rim to outer glass

out vec4 fragColor;
${GLASS_OPTICS}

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
  if (peak > level + 0.035) {
    float capD = length(vec2(lateral, radial - capAt)) - stroke * 0.55;
    cap = (1.0 - smoothstep(-aa, aa, capD)) * 0.52 * uBreath
        * smoothstep(0.035, 0.24, peak - level) * smoothstep(0.10, 0.55, peak);
  }

  vec3 rgb = col * a + tip * cap + uTint * bloom;
  return vec4(rgb, max(max(a, cap), bloom)) * uMaster;
}

// --- Refracción ---------------------------------------------------------------
vec4 glassInside(vec2 rel, float d) {
  float breath = uBass;
  vec2 dir = rel / max(d, 0.0001);
  float u = d / uRadius;

  // Keep typography and faces steady. Let the bevel pick up the attack.
  float crest = smoothstep(.56,1.,u) * (.91*uGlassWave.x+.09*uRipple.x);
  vec2 ray = glassRay(rel/uRadius);
  float narrow = gauss(ray.y/.054)*gauss(ray.x/1.12);
  float broad = gauss(ray.y/.26)*gauss(ray.x/1.42);
  // The crest catches the light.
  float glow = crest * 0.078;

  glow += broad*(.054+.11*uGlassWave.x) + narrow*(.08+.10*uGlassOptics.w);
  glow += gauss(length(rel/uRadius-uGlassPoint)/.18)*.22;
  vec2 source = uGlassPoint/max(length(uGlassPoint),.15);
  float w = uRadius * 0.016;
  float arc = smoothstep(uRadius - w * 2.2, uRadius - w * 1.2, d)
            * (1.0 - smoothstep(uRadius - w * 1.2, uRadius - w * 0.2, d));
  float key = pow(max(dot(dir, source), 0.0), 7.0);
  float fill = pow(max(dot(dir,-source), 0.0), 12.0) * 0.42;
  float spec = clamp(arc * (key + fill) * (0.72 + 0.28 * breath), 0.0, 1.0);

  float light = clamp(glow * 1.6 + spec, 0.0, 1.0);
  return vec4(uHot * light, light);
}

// Cartesian coordinates avoid an angular seam when a reflection turns.
vec4 glassOutside(vec2 rel, float d) {
  float x = (d - uRadius) / uMargin;
  if (x >= 1.) return vec4(0.);
  vec2 n = rel / d;
  float t = uTime;
  vec2 axis = uGlassPoint/max(length(uGlassPoint),.68);
  vec2 light = uGlassPoint/max(length(uGlassPoint),.58);
  vec2 caustic = glassRay(rel/uRadius);
  float dispersion = uGlassOptics.y;
  float tilt = dot(n,axis);
  float facing = dot(n,light);
  float fold = dot(n,vec2(-axis.y,axis.x));
  // Let the accent travel through the cuts instead of resetting the
  // entire lens on each onset. Cubic interpolation keeps the edges smooth.
  float depth = clamp(x * 1.48, 0., 1.);
  vec4 wave = .93*uGlassWave+.07*uRipple;
  float ray = mix(wave.x, wave.y, smoothstep(0.,.33,depth));
  ray = mix(ray, wave.z, smoothstep(.33,.67,depth));
  ray = mix(ray, wave.w, smoothstep(.67,1.,depth));
  // Recover some of the impulse lost through the slower outer facets.
  ray += (.28 + .22*depth) * ray * (1.-ray);
  float span = .54 + .16*tilt + .065*sin(t*.38+3.*fold) + .10*uGlassOptics.z + .12*ray;
  float push = mix(uGlassGesture.x, uGlassGesture.y, depth);
  span += .2*push + .115*uGlassGesture.z*fold + .09*uGlassGesture.w;
  // Taper the facets around the bottom pole, above the format label.
  if (uRadius >= 65.*uUnit) {
    float foot = pow(max(0., n.y), 2.);
    span = mix(span, min(span, 17.*uUnit/uMargin), foot);
  }
  float v = x / max(.12,span);
  float count = uRadius < 65.*uUnit ? 3. : 5.;
  // Each beat sends the cuts one facet further out; they never snap back.
  float phase = v*count - uGlassTurn.y + .24*sin(4.*v + 2.5*fold + t*.53) * v;
  float face = fract(phase);
  float ridge = min(face,1.-face);
  float aa = clamp(fwidth(phase),.004,.22);
  float cut = 1.-smoothstep(.0,aa+.022,ridge);
  float bevel = gauss(ridge/.135);
  float key = pow(abs(facing), 7.);
  float flash = pow(abs(dot(n,vec2(-light.y,light.x))),18.);
  float focus = .5+.5*sin(phase*1.3 + fold*3. + t*.54);
  vec3 tint = mix(uTint2,uTint,.5+.5*tilt);
  float shine = (cut*.76 + bevel*.26) * (.18 + key + .58*flash + .68*ray);
  shine += (.14 + .42*focus) * key * (1.-face) + (.14+.08*focus)*ray;
  // Each cut bends the passing band by a slightly different amount.
  float stripe = caustic.y + (face-.5)*(.09+.08*dispersion);
  float prism = gauss(stripe/.085)*gauss(caustic.x/1.6);
  shine += prism*(.46+.48*ray) + .52*gauss(length(rel/uRadius-uGlassPoint)/.15);
  float rim = gauss(x*uMargin/(1.6*uUnit));
  vec3 col = tint*(.54+.48*face+.15*focus);
  col = mix(col,uHot,clamp(shine+.64*rim,0.,1.));
  col += .26*dispersion*vec3(gauss((stripe-.09)/.044),0.,gauss((stripe+.09)/.044));
  col = min(col,vec3(1.));
  float fade = (1.-smoothstep(.46,1.,v)) * (1.-smoothstep(.88,1.,x));
  // Leave the artist and title below the sleeve clear.
  fade *= 1.-smoothstep(.1,.6,x)*smoothstep(.56,.94,n.y);

  float a = fade * min(1.,.44+.28*focus+.45*shine+.32*rim);
  return vec4(col*a,a);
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
    vec4 inner = inside > 0.0 ? glassInside(rel, min(d, uRadius)) : vec4(0.0);
    vec4 outer = inside < 1.0 ? glassOutside(rel, d) : vec4(0.0);
    fragColor = mix(outer, inner, inside) * uMaster;
  } else {
    fragColor = halftone(p, rel);
  }
}
`;
