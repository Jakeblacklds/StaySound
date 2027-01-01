import { GLASS_OPTICS } from './glassOptics';

/** Moving light banks, reflected stage and grazing light on the record. */
export const STAGE_LIGHTS_FRAGMENT = `#version 300 es
precision highp float;

uniform vec2 uRes;
uniform float uTime;
uniform float uScene; // 0 stage, 1 waveform, 2 refraction
uniform vec2 uDisc;       // disc centre, px from the top-left
uniform float uDiscR;
uniform float uUnit;      // one CSS px in canvas px
uniform float uBass;
uniform float uLevel;
uniform float uPulse;
uniform vec4 uAccents;    // changes across the bass, low mids, presence and air
uniform vec4 uPhrase;
uniform vec2 uOptics;
uniform vec2 uSweep;     // grazing highlight shared with the artwork
uniform vec2 uFlow;       // integrated spectral motion
uniform float uReflection; // the same accent reaches the floor a little later
uniform vec3 uRaysLow;    // three lower mid slices, 0..1
uniform vec3 uRaysHigh;   // three upper mid slices, 0..1
uniform vec2 uKey;        // fixture positions, px
uniform vec2 uFillLeft;
uniform vec2 uFillRight;
uniform float uFloorGain; // 0 mutes the reflection
uniform float uMaster;
uniform vec3 uTint;       // the key: the track's accent
uniform vec3 uTint2;      // the fills: its second colour, so the rig is never one flat hue
uniform vec3 uHot;
uniform float uFloorPool; // light the disc throws onto the stage floor, 0 in the bar
uniform vec4 uBeamSources; // moving-head x positions above the top edge, viewport fractions
uniform vec4 uBeam0;      // per head: aim x, aim y (viewport fractions), cone width, intensity
uniform vec4 uBeam1;
uniform vec4 uBeam2;
uniform vec4 uBeam3;
uniform float uOpen;      // 0 a break: the key light alone; 1 the fullest passage
out vec4 fragColor;
${GLASS_OPTICS}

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

// A rotating shutter in each bank of lights. Project in angular space:
// every slit converges at the fixture, even while the bank pans.
float bank(vec2 p, vec2 source, vec3 chord, float pan, float spread) {
  vec2 axis = uDisc - source;
  float len = max(length(axis), 1.0);
  axis /= len;
  vec2 ray = p - source;
  float z = dot(ray, axis) / len;
  float x = dot(ray, vec2(-axis.y,axis.x)) / (uDiscR * max(z, .12));
  float s = (x - pan) / spread;
  float fan = bell(s, .95) * .24;
  fan += (.38 + chord.x) * bell(s + .56, .125);
  fan += (.56 + chord.y) * bell(s, .19);
  fan += (.28 + chord.z) * bell(s - .46, .085);
  float blades = .68 + .32 * vnoise(vec2(s * 18., pan * 2.));
  return fan * blades * smoothstep(.0,.25,z) * (1. - smoothstep(.68,1.32,z));
}

// The disc uses physical radii. Its projected light uses viewport coordinates
// so the far edge stays lit on a wide display. Ease contrast under the lyric.
float readingLight(vec2 uv) {
  float lyric = smoothstep(.43,.56,uv.x) * (1.-smoothstep(.83,1.,uv.x));
  return (1. - .63*lyric*bell(uv.y-.44,.19)) * (1. + .44*smoothstep(.74,1.,uv.x));
}

vec4 illuminate(float warm, float cool, float hot) {
  float total = warm + cool;
  vec3 hue = mix(uTint2,uTint,warm/max(total,.001));
  hue /= max(.38,max(hue.r,max(hue.g,hue.b)));
  float opacity = (1.-exp(-1.45*(total+hot))) * uMaster;
  return vec4(mix(hue,uHot,1.-exp(-hot))*opacity,opacity);
}

// Wide bands of light around a narrow moving interference fringe.
float caustic(float x) {
  return .28*bell(x,.16) + .36*bell(x,.047) + .4*bell(x,.009);
}

vec4 projection(vec2 uv, vec2 dir, float edge) {
  float t = uTime;
  float x = uv.x - uDisc.x/uRes.x;
  float y = uv.y - uDisc.y/uRes.y;
  float side = dot(dir, vec2(cos(t*.39),sin(t*.39)));
  float energy = .65 + .43*uLevel + .23*uReflection;
  float warm, cool, hot;
  if (uScene > 1.5) {
    vec2 q = (uv*uRes-uDisc)/uDiscR;
    vec2 ray = glassRay(q);
    float openness = uGlassOptics.z;
    float dispersion = uGlassOptics.y;
    float swell = uGlassWave.w;
    float split = .047+.087*dispersion+.06*swell+.14*uGlassGesture.y+.11*uGlassGesture.w;
    // Trace the same curved band out of the bevel. A secondary reflection
    // reaches the far wall even on an ultrawide display.
    float arc = ray.y/(1.+.32*abs(ray.x));
    float echo = y + .23*sin(4.6*x+uGlassPoint.y+.48*uGlassGesture.z+1.6*uGlassTurn.x) + .33*x - .20 + .16*uGlassGesture.y + .11*uGlassOptics.x;
    float rim = bell(edge,.54+.17*openness+.26*uGlassWave.z+.42*uGlassGesture.y);
    float sideLight = dot(dir,uGlassPoint/max(.3,length(uGlassPoint)));
    float glint = bell(length(q-uGlassPoint),.26+.13*swell);
    float fan = (.54+.62*swell+.37*dispersion)*bell(x,1.15);
    warm = .68*rim*(.58+.38*sideLight) + fan*caustic(arc-split) + .26*caustic(echo+.024);
    cool = .78*rim*(.58-.38*sideLight) + fan*caustic(arc+split) + .45*caustic(echo);
    hot = glint*(.64+.72*swell) + .64*fan*caustic(arc) + .38*rim*pow(abs(sideLight),6.);
    energy = .78+.31*openness+.18*swell;
  } else {
    // Two broad waves and the fine luminous strands between them. Mids
    // determine the height, while the incoming beat lifts the whole envelope.
    float amp = .12+.07*uLevel+.045*uReflection;
    float phase = 9.*x - t*.82;
    float wave = amp*sin(phase) + .06*sin(15.*x+t*.67);
    float overtone = (.10+.065*uRaysHigh.y)*cos(phase*.79+t*.34);
    float path = y - .055 - wave;
    float echo = y - .055 - overtone;
    float threads = 0.;
    for (int i = 0; i < 5; i++) {
      float k = float(i)*.25;
      float strand = mix(path,echo,k) + .035*sin(k*3.14)*sin(17.*x-t);
      threads += bell(strand,.0035+.002*k);
    }
    float rim = bell(edge,.40+.12*uBass);
    float halo = rim * (.76+.26*cos(phase+dir.y*3.)) + .62*bell(edge,.11);
    warm = halo*(.55+.39*dir.y) + .44*bell(path,.14) + .14*threads;
    cool = halo*(.55-.39*dir.y) + .46*bell(echo,.12) + .12*threads;
    hot = .22*rim + .17*threads*(.45+.55*uRaysLow.y);
  }
  float gain = readingLight(uv)*energy;
  return illuminate(warm*gain,cool*gain,hot*gain);
}

// A moving head's cone through the haze, and the spot it throws where it lands.
// Works in aspect-correct space so the cone keeps its angle on any window.
float beam(vec2 p, float sourceX, vec4 b, float haze) {
  float aspect = uRes.x/uRes.y;
  vec2 s = vec2(sourceX*aspect, -.12);
  vec2 a = vec2(b.x*aspect, b.y);
  vec2 d = a - s;
  float len2 = max(dot(d,d), 1e-4);
  float along = dot(p - s, d) / len2;
  float perp = length(p - s - d*clamp(along,0.,1.6));
  float width = b.z*max(along,0.)*sqrt(len2) + .004;
  float cone = exp(-min(pow(perp/width,2.),24.)) * smoothstep(0.,.18,along) * (1.-smoothstep(.95,1.55,along));
  // Brighter near the lens, thinning as it travels; the haze breaks it up.
  cone *= (.45 + .55*(1.-clamp(along,0.,1.))) * haze;
  float spot = bell(length(p - a), b.z*sqrt(len2)*.9 + .03);
  return b.w * (.55*cone + .5*spot*(.6+.4*haze));
}

// The sleeve eclipses two diffused lights. Give the edge, bloom and room
// separate falloffs so a beat can spread light without flashing the frame.
vec4 concert(vec2 uv, vec2 q, vec2 dir, float edge) {
  float t = uTime;
  float breath = .45*uLevel + .55*uBass;
  float hit = .82*uPhrase.x + .12*uReflection;
  float tail = .58*uPhrase.x + .36*uPhrase.y;
  // Slow wandering with no repeating pan. Move the noise field continuously;
  // the spectral envelopes control local bloom rather than jumping the flare.
  vec2 path = uFlow + vec2(.19,-.14)*t;
  float wander = vnoise(path + vec2(8.23,3.7));
  float angle = -.82 + 2.76*(wander-.5) + .36*sin(path.y+1.4*path.x);
  vec2 axis = vec2(cos(angle),sin(angle));
  float backAngle = angle + 3.14 + .93*(vnoise(path.yx+4.3)-.5);
  vec2 fill = vec2(cos(backAngle),sin(backAngle));
  float key = max(0.,dot(dir,axis));
  float opposite = max(0.,dot(dir,fill));
  float drift = vnoise(q*.79+path*.72);
  float eddy = vnoise(q*1.9+vec2(drift,-drift)-path*.91);
  // A break thins the haze into pockets; a drive fills the room.
  float air = (.59 + .54*drift + .28*eddy) * mix(.55,1.,uOpen) * smoothstep(-.45,.45,drift+.5*uOpen-.2);

  // Different frequencies illuminate overlapping parts of the same haze.
  // The low end pools to the left; brighter notes travel over the upper rim.
  vec4 accents = min(vec4(1.), uPhrase + .075*uAccents);
  float low = accents.x;
  float body = accents.y;
  float voice = accents.z;
  float highs = accents.w;
  float west = max(0.,-dir.x+.18*dir.y);
  float crest = max(0.,-dir.y);
  float lobe = smoothstep(.23,.84,vnoise(dir*2.2+path+drift));
  // Separate the broad bass reflection, the two moving midrange arcs
  // and a smaller treble highlight. Preserve pockets of darkness between.
  float westLight = pow(west,4.) * low;
  float topLight = pow(crest,7.) * highs;
  float midLight = pow(opposite,5.) * body;
  float vocalLight = pow(key,6.) * voice;
  float rim = bell(edge,.018) + .45*bell(edge,.066);
  float bloom = exp(-edge/(.155+.075*breath+.16*hit));
  float diffusion = bell(edge,(.34+.38*uOpen)+.22*breath+.35*tail)*air;
  float warm = (.105+.59*pow(key,4.))*(rim+1.05*bloom+.42*diffusion);
  float cool = (.08+.63*pow(opposite,4.))*(rim+1.12*bloom+.42*diffusion);
  float swell = bell(edge,.36+.74*low+.42*tail)*(.56+.78*lobe);
  float arch = bell(edge,.34+.53*voice+.26*highs)*air;
  warm += .8*westLight*swell + .7*vocalLight*arch;
  cool += .85*midLight*diffusion + .8*topLight*arch;
  float white = rim*(.095+.52*pow(key,8.)+.35*pow(opposite,9.));
  white += .5*(.72*westLight + .92*topLight + .47*midLight + .58*vocalLight)
         * bell(edge,.056+.095*eddy);
  // A local glint can crest and disappear while the low end stays full.
  white += 1.06*highs*bell(length(q-vec2(.38*sin(path.y),-.98)),.16+.15*highs);

  // Match the reflection on the sleeve. Outside the disc, disperse
  // the glint into a pair of tinted fringes and a faint optical ghost.
  vec2 axisX = vec2(cos(uOptics.x),sin(uOptics.x));
  vec2 offset = q-uSweep;
  vec2 delta = vec2(dot(offset,axisX),dot(offset,vec2(-axisX.y,axisX.x)));
  float split = uOptics.y;
  float sparkle = bell(length(delta),.13+.065*hit);
  // The streak may graze the lyrics, never cross them.
  float lane = smoothstep(.40,.52,uv.x)*(1.-smoothstep(.92,1.,uv.x))*bell(uv.y-.44,.26);
  float reach = bell(delta.x,(.7+.55*uOpen)+.38*voice)*(1.-.92*lane);
  float flare = bell(delta.y,.028)*reach;
  white += (.48+.55*hit+.91*highs)*(sparkle+.51*flare);
  warm += bell(delta.y,.15)*reach*(.13+.24*voice);
  float fringe = .044+.055*abs(delta.x);
  warm += split*reach*.49*bell(delta.y-fringe,.028);
  cool += split*reach*.61*bell(delta.y+fringe,.033);

  // Indirect light reaches both edges of the window. Keep the lyric lane
  // dark and let the reflection arrive after the attack.
  float h = uv.y - clamp((uDisc.y+.86*uDiscR)/uRes.y,.59,.71);
  float x = uv.x;
  float mask = readingLight(uv);
  float canopy = bell(uv.y-.14-.31*vnoise(vec2(x*2.3,path.y)+path*.5),.25+.07*voice)*(.15+.85*uOpen*uOpen);
  float spill = bell(x-.96,.28)*canopy*(.4+.6*vnoise(vec2(path.x*.6,3.1)));
  float mist = bell(h,.11+.06*tail)*air;
  float floorMix = smoothstep(-.01,.05,h);
  float grain = vnoise(vec2(q.x*2.,q.y*84.-.38*t));
  float floorLight = floorMix*bell(h,.16+.055*tail)*(.46+.54*grain);
  float pool = bell(q.x-.7*axis.x,1.36+.4*tail+.41*low);
  warm += mask*(.12*mist + (.22+.48*low+.76*tail)*pool*floorLight + (.07+.19*body)*canopy*air);
  cool += mask*(.08*mist + (.26+.15*breath+.15*tail+.52*highs+.43*voice)*spill*air
               + (.18+.36*tail)*floorLight*bell(x-.83,.30));
  white += (.04+.19*tail)*bell(h,.019)*pool*air;

  // Moving heads carry the rhythm across the whole room.
  vec2 bp = vec2(uv.x*uRes.x/uRes.y, uv.y);
  float smoke = .55 + .6*vnoise(bp*3.1 + path*.35) + .25*vnoise(bp*7.3 - path*.6);
  float lyricHold = 1. - .78*smoothstep(.42,.54,uv.x)*(1.-smoothstep(.9,1.,uv.x))*bell(uv.y-.42,.24);
  float h0 = beam(bp,uBeamSources.x,uBeam0,smoke);
  float h1 = beam(bp,uBeamSources.y,uBeam1,smoke);
  float h2 = beam(bp,uBeamSources.z,uBeam2,smoke);
  float h3 = beam(bp,uBeamSources.w,uBeam3,smoke);
  warm += lyricHold*(h0 + h2)*1.1;
  cool += lyricHold*(h1 + h3)*1.1;
  white += lyricHold*.22*(h0+h1+h2+h3)*(h0+h1+h2+h3);
  // A head aimed at the record lights its rim.
  vec2 dq = vec2(uDisc.x/uRes.x*uRes.x/uRes.y, uDisc.y/uRes.y);
  float onDisc = uBeam0.w*bell(length(vec2(uBeam0.x*uRes.x/uRes.y,uBeam0.y)-dq),.12)
               + uBeam1.w*bell(length(vec2(uBeam1.x*uRes.x/uRes.y,uBeam1.y)-dq),.12)
               + uBeam2.w*bell(length(vec2(uBeam2.x*uRes.x/uRes.y,uBeam2.y)-dq),.12)
               + uBeam3.w*bell(length(vec2(uBeam3.x*uRes.x/uRes.y,uBeam3.y)-dq),.12);
  white += onDisc*(.9*bell(edge,.03) + .35*bell(edge,.18));

  // Add radiance before applying the shoulder. Bright cores turn ivory
  // while their weaker outskirts keep the two colours of the artwork.
  vec3 a = uTint / max(.36,max(uTint.r,max(uTint.g,uTint.b)));
  vec3 b = uTint2 / max(.36,max(uTint2.r,max(uTint2.g,uTint2.b)));
  vec3 radiance = pow(a,vec3(2.45))*warm + pow(b,vec3(2.45))*cool + uHot*white;
  // The whole rig dims in a break; the rim keeps the record lit.
  radiance *= mix(.72,1.06,uOpen);
  // Allow the pool to shine near the rim, then ease it under the title.
  float title = smoothstep(1.06,1.39,q.y)*bell(q.x,1.42);
  vec3 color = 1.-exp(-1.62*radiance*(1.-.57*title));
  float alpha = max(color.r,max(color.g,color.b));
  return vec4(color,alpha);
}

void main() {
  vec2 p = vec2(gl_FragCoord.x, uRes.y - gl_FragCoord.y);
  vec2 q = (p - uDisc) / uDiscR;
  float r = length(q);
  if (r < .99) { fragColor = vec4(0.); return; }
  vec2 dir = q / max(r,.01);
  vec2 uv = p/uRes;
  float edge = max(0.,r-1.);
  if (uScene > .5) {
    fragColor = projection(uv,dir,edge);
    return;
  }
  if (uFloorGain > .5) {
    fragColor = concert(uv,q,dir,edge);
    return;
  }
  // Compact player: the overhead rig leaves room for the track title.
  float t = uTime;
  // Noise, not sines: the bar is on screen for hours and a loop shows.
  float pan = 2.1*(vnoise(vec2(t*.23,3.1))-.5) + .8*(vnoise(vec2(t*.61,7.4))-.5);
  float tilt = 2.2*(vnoise(vec2(t*.19,11.3))-.5) + .6*(vnoise(vec2(t*.53,5.2))-.5);
  float haze = .52 + .62*vnoise(q*1.24 + vec2(-.105,.07)*t)
                    + .25*vnoise(q*3.4 - vec2(.06,.12)*t);
  float accent = uPulse + .38*uPulse*(1.-uPulse);
  float spread = 1.08 + .30*uLevel + .21*uBass + .30*accent;
  float a = bank(p,uFillLeft,uRaysLow,pan-.38-.13*accent,spread);
  float b = bank(p,uFillRight,uRaysHigh,tilt+.28+.13*accent,spread*.88);
  float wash = bank(p,uKey,vec3(.2,.54,.1),pan*.4,2.25);
  float shafts = haze * (.84+.36*uLevel+.11*accent) * (.6+.55*uOpen);
  float side = dot(dir,vec2(cos(t*.41),sin(t*.41)));
  float corona = (.18 + .58*pow(abs(side),4.)) * (.75 + .38*uBass + .23*uPulse);
  float glow = corona * (bell(edge,.38)*haze + 1.6*bell(edge,.036));
  float warm = shafts*(a+.36*wash) + glow*(.65+.35*side);
  float cool = shafts*b*.84 + glow*(.55-.35*side);
  float total = warm+cool;
  fragColor = illuminate(warm,cool,.4*glow+.16*total*total);
}
`;
