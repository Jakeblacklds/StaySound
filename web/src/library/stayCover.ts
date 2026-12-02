/** StaySound's generated cover: slabs and discs, deterministic per seed, as a data URI. */
const PALETTES = [
  ['#D9472B', '#F2C14E', '#1C1C1C', '#F3EBDD'], ['#1F3B5A', '#E8DCC4', '#C8553D', '#0E1A26'],
  ['#2F4A3A', '#9BC4A5', '#F2E8CF', '#141A16'], ['#6B2D5C', '#F4B6C2', '#F0E3A0', '#1E0F1B'],
  ['#E9E4D8', '#1C1C1C', '#D9472B', '#B9B2A2'], ['#3C5BD8', '#84D2F6', '#F5F1E8', '#101A3D'],
  ['#E9A23B', '#B5452E', '#F0E3A0', '#2A1A12'],
];

function hash(text: string): number {
  let h = 2166136261;
  for (const char of text) { h ^= char.codePointAt(0)!; h = Math.imul(h, 16777619); }
  return h >>> 0;
}

export function stayCover(seed: string): string {
  let state = hash(seed) || 1;
  const random = () => {
    state = state + 0x6D2B79F5 | 0;
    let t = Math.imul(state ^ state >>> 15, 1 | state);
    t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
    return ((t ^ t >>> 14) >>> 0) / 4294967296;
  };
  const palette = PALETTES[hash(seed) % PALETTES.length];
  const [bg, a, b, c] = random() < .5 ? palette : [palette[3], palette[1], palette[2], palette[0]];
  const cut = Math.tan(40 * Math.PI / 180); // the logo's 40° cut
  const slab = (y: number, h: number, fill: string) => `<path d="M-20 ${y + h}L${-20 + h / cut} ${y}L120 ${y}L${120 - h / cut} ${y + h}Z" fill="${fill}"/>`;
  const layout = Math.floor(random() * 3);
  let shapes = '';
  if (layout === 0) shapes = slab(60 + random() * 18, 16, a) + `<circle cx="${30 + random() * 40}" cy="${30 + random() * 24}" r="${24 + random() * 10}" fill="${b}"/>`;
  else if (layout === 1) for (let i = 0; i < 4; i += 1) shapes += slab(8 + i * 23, 15, [a, b, c][i % 3]);
  else shapes = `<circle cx="50" cy="50" r="34" fill="${a}"/><path d="M0 100L75 0H100V100Z" fill="${b}" opacity=".85"/><circle cx="50" cy="50" r="9" fill="${c}"/>`;
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" width="300" height="300"><rect width="100" height="100" fill="${bg}"/>${shapes}</svg>`;
  return `data:image/svg+xml,${encodeURIComponent(svg)}`;
}
