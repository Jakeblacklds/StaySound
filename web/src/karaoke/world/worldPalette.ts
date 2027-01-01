export type LightColor = [number, number, number];

/**
 * A palette colour as light instead of paint. The app's accents are pastel so
 * text reads on them; as light sources they would wash the room milky.
 */
export function lightColor(hex: string): LightColor {
  const digits = /^#?([0-9a-f]{6})/i.exec(hex.trim())?.[1] ?? '8ce8ff';
  const linear = [0, 2, 4].map(at => (parseInt(digits.slice(at, at + 2), 16) / 255) ** 2.2);
  const peak = Math.max(...linear, 0.001);
  return linear.map(value => Math.max(0.004, 1 - (1 - value / peak) * 1.22)) as LightColor;
}
