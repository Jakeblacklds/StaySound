/** Position in disc radii; tilt, dispersion, section intensity and treble;
 * and the same swell delayed from the inner rim to the room. */
export const GLASS_OPTICS = `
uniform vec2 uGlassPoint;
uniform vec4 uGlassOptics;
uniform vec4 uGlassWave;
uniform vec4 uGlassGesture;
uniform vec2 uGlassTurn; // the crystal's rotation, and facets travelled outward

// Use identical optical coordinates on the sleeve and on the backdrop.
vec2 glassRay(vec2 q) {
  vec2 p = q - uGlassPoint;
  float a = uGlassOptics.x + .145*uGlassGesture.z + uGlassTurn.x;
  vec2 axis = vec2(cos(a),sin(a));
  float x = dot(p,axis);
  float y = dot(p,vec2(-axis.y,axis.x));
  float bend = (.28+.34*uGlassGesture.y+.15*uGlassGesture.w)*(sin(x*1.35 + uGlassPoint.x)-sin(uGlassPoint.x));
  return vec2(x,y + bend*(.52+.48*uGlassOptics.z));
}
`;
