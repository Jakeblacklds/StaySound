/**
 * Films a world: a fluid the singer can stir, the world itself, the glow of
 * its lights, and a final grade that keeps the lyric readable.
 *
 * The world is drawn at a lower resolution than the screen and in high dynamic
 * range; the grade runs at full resolution, so grain and edges stay fine while
 * the expensive part stays cheap.
 */
import type { KaraokeScene } from '../karaokeScenes';
import { SPECTRUM_BANDS } from '../karaokeSpectrum';
import { BURST_SLOTS, type DirectorState } from './worldDirector';
import type { LightColor } from './worldPalette';
import {
  ADVECT_SHADER,
  BLOOM_DOWN_SHADER,
  BLOOM_UP_SHADER,
  CURL_SHADER,
  DIVERGENCE_SHADER,
  FLUID_MARGIN,
  GRADE_SHADER,
  IMPRINT_SHADER,
  PRESSURE_SHADER,
  PROJECT_SHADER,
  SPLAT_SHADER,
  VERTEX_SHADER,
  WORLD_SHADERS,
} from './worldShaders';

export interface WorldColors {
  primary: LightColor;
  secondary: LightColor;
  accent: LightColor;
}

/** The lyric's box on screen, in fractions from the bottom-left corner. */
export interface LyricBox {
  x: number;
  y: number;
  halfWidth: number;
  halfHeight: number;
  /** 0 when there is nothing to read. */
  presence: number;
}

interface Target {
  texture: WebGLTexture;
  framebuffer: WebGLFramebuffer;
  width: number;
  height: number;
}

interface Program {
  handle: WebGLProgram;
  ready: boolean;
  locations: Map<string, WebGLUniformLocation | null>;
}

type UniformValue = number | readonly number[] | Float32Array;

interface Splat {
  x: number;
  y: number;
  radius: number;
  force: [number, number];
  dye: LightColor;
}

const FLUID_ROWS = 120;
const PRESSURE_STEPS = 12;
const BLOOM_LEVELS = 5;
const MAX_SPLATS = 8;
const COVER_SIZE = 512;

/** Share of the screen's resolution each world needs to look sharp. */
const WORLD_DETAIL: Record<KaraokeScene, number> = {
  clouds: 0.62,
  droplets: 0.76,
  liquid: 1,
  grid: 0.8,
  laser: 0.74,
  blaze: 0.8,
};

function noisePixels(): Uint8Array {
  const size = 256;
  const pixels = new Uint8Array(size * size * 4);
  let seed = 0x9e3779b9;
  const random = () => {
    seed = Math.imul(seed ^ (seed >>> 15), 0x2c1b3c6d);
    seed = Math.imul(seed ^ (seed >>> 12), 0x297a2d39);
    seed ^= seed >>> 15;
    return seed >>> 24;
  };
  for (let index = 0; index < pixels.length; index += 1) {
    seed = (seed + 0x6d2b79f5) | 0;
    pixels[index] = random();
  }
  // Red is green one slice further, so one fetch reads two layers of 3D noise.
  for (let y = 0; y < size; y += 1) {
    for (let x = 0; x < size; x += 1) {
      const from = (((y + 17) % size) * size + ((x + 37) % size)) * 4;
      pixels[(y * size + x) * 4] = pixels[from + 1];
    }
  }
  return pixels;
}

export class WorldRenderer {
  readonly canvas: HTMLCanvasElement;

  private readonly gl: WebGL2RenderingContext;

  private readonly parallel: { COMPLETION_STATUS_KHR: number } | null;

  private readonly programs = new Map<string, Program>();

  private readonly noise: WebGLTexture;

  private readonly cover: WebGLTexture;

  private hasCover = 0;

  private velocity: [Target, Target] | null = null;

  private pressure: [Target, Target] | null = null;

  private dye: [Target, Target] | null = null;

  private scratch: Target | null = null;

  private film: Target | null = null;

  private bloom: Target[] = [];

  private width = 1;

  private height = 1;

  private detail = 1;

  private shown: KaraokeScene | null = null;

  /** 0 black .. 1 fully lit: worlds change through black, like a cut. */
  private exposure = 0;

  private lastPointer: { x: number; y: number } | null = null;

  private lastVoice: { x: number; y: number } | null = null;

  private lastBeat = 0;

  /** Seconds since this world came on. */
  private shownFor = 0;

  private emitterTurn = 0;

  private elapsed = 0;

  lost = false;

  /** Keeps the room dark until the next song is ready to be shown. */
  hold = false;

  get dark(): boolean {
    return this.exposure === 0;
  }

  constructor(canvas: HTMLCanvasElement) {
    this.canvas = canvas;
    const gl = canvas.getContext('webgl2', {
      alpha: false,
      antialias: false,
      depth: false,
      stencil: false,
      powerPreference: 'high-performance',
    });
    if (!gl || !gl.getExtension('EXT_color_buffer_float')) throw new Error('WebGL2 HDR unavailable');
    this.gl = gl;
    this.parallel = gl.getExtension('KHR_parallel_shader_compile');
    canvas.addEventListener('webglcontextlost', () => { this.lost = true; });
    gl.bindVertexArray(gl.createVertexArray());
    gl.disable(gl.DEPTH_TEST);

    this.noise = gl.createTexture()!;
    gl.bindTexture(gl.TEXTURE_2D, this.noise);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 256, 256, 0, gl.RGBA, gl.UNSIGNED_BYTE, noisePixels());
    this.filter(gl.LINEAR, gl.LINEAR, gl.REPEAT);

    this.cover = gl.createTexture()!;
    gl.bindTexture(gl.TEXTURE_2D, this.cover);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([0, 0, 0, 255]));
    this.filter(gl.LINEAR, gl.LINEAR, gl.CLAMP_TO_EDGE);
  }

  private filter(min: number, mag: number, wrap: number): void {
    const { gl } = this;
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, min);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, mag);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap);
  }

  /** The song's cover, or null to fall back to its colours. */
  setCover(image: HTMLImageElement | HTMLCanvasElement | null): void {
    const { gl } = this;
    this.hasCover = 0;
    if (!image || this.lost) return;
    const square = document.createElement('canvas');
    square.width = COVER_SIZE;
    square.height = COVER_SIZE;
    const context = square.getContext('2d');
    if (!context) return;
    const side = Math.min(image.width, image.height);
    context.imageSmoothingQuality = 'high';
    context.drawImage(image, (image.width - side) / 2, (image.height - side) / 2, side, side,
      0, 0, COVER_SIZE, COVER_SIZE);
    try {
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
      gl.bindTexture(gl.TEXTURE_2D, this.cover);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.SRGB8_ALPHA8, gl.RGBA, gl.UNSIGNED_BYTE, square);
      gl.generateMipmap(gl.TEXTURE_2D);
      this.filter(gl.LINEAR_MIPMAP_LINEAR, gl.LINEAR, gl.CLAMP_TO_EDGE);
      this.hasCover = 1;
    } catch {
      // The cover's host does not let its pixels be read.
    }
  }

  /** Size of the canvas in device pixels, and how much detail to spend on it. */
  resize(width: number, height: number, detail: number): void {
    this.width = Math.max(2, Math.round(width));
    this.height = Math.max(2, Math.round(height));
    this.detail = detail;
    if (this.canvas.width !== this.width) this.canvas.width = this.width;
    if (this.canvas.height !== this.height) this.canvas.height = this.height;
  }

  // ---- programs ------------------------------------------------------------

  private program(name: string, fragment: string): Program {
    const known = this.programs.get(name);
    if (known) {
      if (!known.ready) this.settle(name, known);
      return known;
    }
    const { gl } = this;
    const handle = gl.createProgram()!;
    for (const [type, source] of [[gl.VERTEX_SHADER, VERTEX_SHADER], [gl.FRAGMENT_SHADER, fragment]] as const) {
      const shader = gl.createShader(type)!;
      gl.shaderSource(shader, source);
      gl.compileShader(shader);
      gl.attachShader(handle, shader);
    }
    gl.linkProgram(handle);
    const program: Program = { handle, ready: false, locations: new Map() };
    this.programs.set(name, program);
    if (!this.parallel) this.settle(name, program);
    return program;
  }

  private settle(name: string, program: Program): void {
    const { gl } = this;
    if (this.parallel && !gl.getProgramParameter(program.handle, this.parallel.COMPLETION_STATUS_KHR)) return;
    if (!gl.getProgramParameter(program.handle, gl.LINK_STATUS)) {
      const logs = (gl.getAttachedShaders(program.handle) ?? []).map(shader => gl.getShaderInfoLog(shader));
      throw new Error(`Karaoke world "${name}": ${logs.join(' ')} ${gl.getProgramInfoLog(program.handle)}`);
    }
    program.ready = true;
  }

  /** Compiles a world ahead of time, so switching to it does not stall. */
  warm(scene: KaraokeScene): boolean {
    return this.program(scene, WORLD_SHADERS[scene]).ready;
  }

  private draw(
    name: string,
    fragment: string,
    target: Target | null,
    uniforms: Record<string, UniformValue>,
    textures: Record<string, WebGLTexture>,
  ): void {
    const { gl } = this;
    const program = this.program(name, fragment);
    // The small passes are compiled here if they are not done yet; worlds are
    // only drawn once `warm` says so.
    if (!program.ready) {
      gl.getProgramParameter(program.handle, gl.LINK_STATUS);
      program.ready = true;
    }
    const at = (uniform: string) => {
      let location = program.locations.get(uniform);
      if (location === undefined) {
        location = gl.getUniformLocation(program.handle, uniform);
        program.locations.set(uniform, location);
      }
      return location;
    };
    gl.useProgram(program.handle);
    gl.bindFramebuffer(gl.FRAMEBUFFER, target?.framebuffer ?? null);
    const width = target?.width ?? this.width;
    const height = target?.height ?? this.height;
    gl.viewport(0, 0, width, height);
    gl.uniform2f(at('uRes'), width, height);
    for (const key in uniforms) {
      const location = at(key);
      if (!location) continue;
      const value = uniforms[key];
      if (typeof value === 'number') gl.uniform1f(location, value);
      else if (value instanceof Float32Array) {
        if (key.startsWith('v4')) gl.uniform4fv(location, value);
        else gl.uniform1fv(location, value);
      } else if (value.length === 2) gl.uniform2f(location, value[0], value[1]);
      else if (value.length === 3) gl.uniform3f(location, value[0], value[1], value[2]);
      else gl.uniform4f(location, value[0], value[1], value[2], value[3]);
    }
    let unit = 0;
    for (const key in textures) {
      const location = at(key);
      if (!location) continue;
      gl.activeTexture(gl.TEXTURE0 + unit);
      gl.bindTexture(gl.TEXTURE_2D, textures[key]);
      gl.uniform1i(location, unit);
      unit += 1;
    }
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  }

  // ---- targets -------------------------------------------------------------

  private target(width: number, height: number, internal: number, format: number): Target {
    const { gl } = this;
    const texture = gl.createTexture()!;
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, texture);
    gl.texImage2D(gl.TEXTURE_2D, 0, internal, width, height, 0, format, gl.HALF_FLOAT, null);
    this.filter(gl.LINEAR, gl.LINEAR, gl.CLAMP_TO_EDGE);
    const framebuffer = gl.createFramebuffer()!;
    gl.bindFramebuffer(gl.FRAMEBUFFER, framebuffer);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, texture, 0);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    return { texture, framebuffer, width, height };
  }

  private free(...targets: Array<Target | null>): void {
    for (const target of targets) {
      if (!target) continue;
      this.gl.deleteTexture(target.texture);
      this.gl.deleteFramebuffer(target.framebuffer);
    }
  }

  private prepareTargets(scene: KaraokeScene): void {
    const { gl } = this;
    const aspect = this.width / this.height;
    const columns = Math.round(FLUID_ROWS * aspect);
    if (!this.velocity || this.velocity[0].width !== columns) {
      this.free(...(this.velocity ?? []), ...(this.pressure ?? []), this.scratch);
      const pair = (internal: number, format: number): [Target, Target] => [
        this.target(columns, FLUID_ROWS, internal, format),
        this.target(columns, FLUID_ROWS, internal, format),
      ];
      this.velocity = pair(gl.RG16F, gl.RG);
      this.pressure = pair(gl.R16F, gl.RED);
      this.scratch = this.target(columns, FLUID_ROWS, gl.R16F, gl.RED);
    }
    // Ink is looked at directly; elsewhere the dye is only a soft mask.
    const dyeRows = scene === 'liquid' ? 640 : 240;
    const dyeColumns = Math.round(dyeRows * aspect);
    if (!this.dye || this.dye[0].width !== dyeColumns || this.dye[0].height !== dyeRows) {
      this.free(...(this.dye ?? []));
      this.dye = [
        this.target(dyeColumns, dyeRows, gl.RGBA16F, gl.RGBA),
        this.target(dyeColumns, dyeRows, gl.RGBA16F, gl.RGBA),
      ];
    }
    const width = Math.max(2, Math.round(this.width * this.detail * WORLD_DETAIL[scene]));
    const height = Math.max(2, Math.round(this.height * this.detail * WORLD_DETAIL[scene]));
    if (!this.film || this.film.width !== width || this.film.height !== height) {
      this.free(this.film, ...this.bloom);
      this.film = this.target(width, height, gl.RGBA16F, gl.RGBA);
      this.bloom = [];
      // The glow starts from a fixed size, so it is as wide on every screen.
      let rows = 360;
      for (let level = 0; level < BLOOM_LEVELS; level += 1) {
        this.bloom.push(this.target(Math.max(2, Math.round(rows * aspect)), rows, gl.RGBA16F, gl.RGBA));
        rows = Math.max(2, rows >> 1);
      }
    }
  }

  // ---- fluid ---------------------------------------------------------------

  private stir(scene: KaraokeScene, dt: number, state: DirectorState, colors: WorldColors): void {
    const velocity = this.velocity!;
    const pressure = this.pressure!;
    const dye = this.dye!;
    const scratch = this.scratch!;
    const aspect = this.width / this.height;
    const ink = scene === 'liquid';
    const splats: Splat[] = [];
    const palette = [colors.primary, colors.secondary, colors.accent];
    const tint = (color: LightColor, amount: number): LightColor => (
      [color[0] * amount, color[1] * amount, color[2] * amount]
    );
    const push = (from: { x: number; y: number } | null, to: { x: number; y: number }, gain: number) => {
      const limit = (value: number) => Math.max(-2.5, Math.min(2.5, value));
      return (from
        ? [limit((to.x - from.x) * aspect / dt) * gain, limit((to.y - from.y) / dt) * gain]
        : [0, 0]) as [number, number];
    };

    const { pointer, voice } = state;
    if (pointer.presence > 0.02) {
      const force = push(this.lastPointer, pointer, 0.5);
      const moving = Math.min(1, Math.hypot(force[0], force[1]) * 2.2);
      splats.push({
        x: pointer.x,
        y: pointer.y,
        radius: ink ? 0.045 : 0.075,
        force,
        dye: ink
          ? tint(palette[Math.floor(state.time * 0.4) % 3], moving * 3.4 * dt * 8)
          : [(0.6 + moving * 5) * pointer.presence * dt * 2, 0, 0],
      });
      this.lastPointer = { x: pointer.x, y: pointer.y };
    } else {
      this.lastPointer = null;
    }

    if (voice.level > 0.02) {
      const jump = this.lastVoice ? Math.abs(voice.x - this.lastVoice.x) : 1;
      const force = push(jump < 0.08 ? this.lastVoice : null, voice, 0.16);
      splats.push({
        x: voice.x,
        y: voice.y,
        radius: ink ? 0.06 : 0.11,
        force: [force[0], force[1] + 0.05 * voice.level],
        dye: ink ? tint(colors.primary, voice.level * dt * 2.2) : [0, voice.level * dt * 2.4, 0],
      });
      this.lastVoice = { x: voice.x, y: voice.y };
    } else {
      this.lastVoice = null;
    }

    for (const burst of state.bursts) {
      if (burst.age > 0.12 || burst.strength <= 0) continue;
      // A touch pushes outwards: four jets around the finger.
      for (let side = 0; side < 4 && splats.length < MAX_SPLATS; side += 1) {
        const angle = side * Math.PI / 2 + burst.x * 9;
        const [dx, dy] = [Math.cos(angle), Math.sin(angle)];
        splats.push({
          x: burst.x + dx * 0.03 / aspect,
          y: burst.y + dy * 0.03,
          radius: 0.05,
          force: [dx * 0.9 * burst.strength, dy * 0.9 * burst.strength],
          dye: ink
            ? tint(palette[side % 3], 14 * dt * burst.strength)
            : [0, 0, 9 * dt * burst.strength],
        });
      }
    }

    if (ink) {
      // The band pours the ink: two slow nozzles, and a squirt on every beat.
      const pour = 1 + 3 * Math.exp(-this.shownFor * 0.9);
      const beat = state.beat !== this.lastBeat;
      if (beat) this.emitterTurn += 1;
      for (let index = 0; index < 2 && splats.length < MAX_SPLATS; index += 1) {
        const angle = state.travel * 0.55 + index * Math.PI + state.beat * 0.13;
        const color = palette[(index + Math.floor(this.emitterTurn / 8)) % 3];
        const power = 0.05 + state.lift * 0.16 + state.kick * 0.5 + state.drop * 0.8;
        // Alone with the cover, the nozzles circle it instead of crossing it.
        const spread = 0.62 + 0.2 * Math.sin(state.time * 0.21 + index) + state.solo * 0.3;
        splats.push({
          x: 0.5 + Math.cos(angle) * 0.42 * spread * 1.15,
          y: 0.5 + Math.sin(angle) * 0.4 * spread * 1.25,
          radius: 0.05 + state.kick * 0.03,
          force: [-Math.sin(angle) * power * 0.42, Math.cos(angle) * power * 0.42],
          dye: tint(color, (0.4 + state.lift * 0.7 + state.kick * 2.6) * dt * 1.7 * pour),
        });
      }
    }
    this.lastBeat = state.beat;

    const swap = (pair: [Target, Target]) => pair.reverse();
    const texel = [1 / velocity[0].width, 1 / velocity[0].height];

    this.draw('curl', CURL_SHADER, velocity[1], { uTexel: texel, uDt: dt, uSwirl: ink ? 0.32 : 0.2 },
      { uVelocity: velocity[0].texture });
    swap(velocity);
    this.draw('advect', ADVECT_SHADER, velocity[1], {
      uDt: dt, uAspect: aspect, uKeep: Math.exp(-dt * (ink ? 0.35 : 0.9)),
    }, { uVelocity: velocity[0].texture, uSource: velocity[0].texture });
    swap(velocity);
    const shapes = new Float32Array(MAX_SPLATS * 4);
    const forces = new Float32Array(MAX_SPLATS * 4);
    const dyes = new Float32Array(MAX_SPLATS * 4);
    splats.slice(0, MAX_SPLATS).forEach((splat, index) => {
      const inside = 1 - FLUID_MARGIN * 2;
      shapes.set([
        FLUID_MARGIN + splat.x * inside, FLUID_MARGIN + splat.y * inside, splat.radius * inside, 1,
      ], index * 4);
      forces.set([splat.force[0] * dt * 60, splat.force[1] * dt * 60, 0, 0], index * 4);
      dyes.set([...splat.dye, 0], index * 4);
    });
    this.draw('splat', SPLAT_SHADER, velocity[1], { uAspect: aspect, v4Shapes: shapes, v4Amounts: forces },
      { uSource: velocity[0].texture });
    swap(velocity);
    this.draw('divergence', DIVERGENCE_SHADER, scratch, { uTexel: texel }, { uVelocity: velocity[0].texture });
    for (let step = 0; step < PRESSURE_STEPS; step += 1) {
      this.draw('pressure', PRESSURE_SHADER, pressure[1], { uTexel: texel },
        { uPressure: pressure[0].texture, uDivergence: scratch.texture });
      swap(pressure);
    }
    this.draw('project', PROJECT_SHADER, velocity[1], { uTexel: texel },
      { uVelocity: velocity[0].texture, uPressure: pressure[0].texture });
    swap(velocity);

    this.draw('advect', ADVECT_SHADER, dye[1], {
      uDt: dt, uAspect: aspect, uKeep: Math.exp(-dt * (ink ? 0.2 : 0.8)),
    }, { uVelocity: velocity[0].texture, uSource: dye[0].texture });
    swap(dye);
    this.draw('splat', SPLAT_SHADER, dye[1], { uAspect: aspect, v4Shapes: shapes, v4Amounts: dyes },
      { uSource: dye[0].texture });
    swap(dye);
    if (ink && this.hasCover && state.solo > 0.02) {
      // Alone with the music, the cover surfaces in the ink and melts again.
      this.draw('imprint', IMPRINT_SHADER, dye[1], {
        uAspect: aspect,
        uAmount: 1 - Math.exp(-dt * 6 * state.solo * (1 - Math.min(0.8, state.kick))),
      }, { uSource: dye[0].texture, uCover: this.cover });
      swap(dye);
    }
  }

  // ---- frame ---------------------------------------------------------------

  frame(
    scene: KaraokeScene,
    dt: number,
    state: DirectorState,
    colors: WorldColors,
    bands: Float32Array,
    lyric: LyricBox,
    seed: number,
  ): void {
    if (this.lost) return;
    const { gl } = this;
    const step = Math.min(0.05, Math.max(0.001, dt));
    this.elapsed += step;
    const compiled = this.warm(scene);
    if (this.shown !== scene || this.hold) {
      // Leave through black while the next world gets ready.
      this.exposure = this.shown ? Math.max(0, this.exposure - step / 0.24) : 0;
      if (compiled && this.exposure === 0 && this.shown !== scene) {
        this.shown = scene;
        this.shownFor = 0;
        this.free(...(this.dye ?? []));
        this.dye = null;
      }
    } else {
      this.exposure = Math.min(1, this.exposure + step / 0.9);
      this.shownFor += step;
    }
    const world = this.shown;
    if (!world) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.clearColor(0, 0, 0, 1);
      gl.clear(gl.COLOR_BUFFER_BIT);
      return;
    }

    this.prepareTargets(world);
    this.stir(world, step, state, colors);
    const film = this.film!;
    const bursts = new Float32Array(BURST_SLOTS * 4);
    state.bursts.forEach((burst, index) => bursts.set([burst.x, burst.y, burst.age, burst.strength], index * 4));
    this.draw(world, WORLD_SHADERS[world], film, {
      uTime: state.time,
      uTravel: state.travel,
      uLift: state.lift,
      uKick: state.kick,
      uHit: state.hit,
      uSpark: state.spark,
      uVocal: state.vocal,
      uBeat: state.beat,
      uBeatAge: state.beatAge,
      uSolo: state.solo,
      uTension: state.tension,
      uDrop: state.drop,
      uSeed: seed,
      uCamera: [state.camera.x, state.camera.y],
      uPointer: [state.pointer.x, state.pointer.y, state.pointer.presence],
      uVoice: [state.voice.x, state.voice.y, state.voice.level],
      uPrimary: colors.primary,
      uSecondary: colors.secondary,
      uAccent: colors.accent,
      uBands: bands.length === SPECTRUM_BANDS ? bands : new Float32Array(SPECTRUM_BANDS),
      v4Bursts: bursts,
      uHasCover: this.hasCover,
    }, {
      uNoise: this.noise,
      uCover: this.cover,
      uFlow: this.velocity![0].texture,
      uDye: this.dye![0].texture,
    });

    let source = film;
    this.bloom.forEach((level, index) => {
      this.draw('bloom-down', BLOOM_DOWN_SHADER, level, {
        uTexel: [1 / source.width, 1 / source.height],
        uFirst: index === 0 ? 1 : 0,
      }, { uSource: source.texture });
      source = level;
    });
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.ONE, gl.ONE);
    for (let level = this.bloom.length - 1; level > 0; level -= 1) {
      const small = this.bloom[level];
      this.draw('bloom-up', BLOOM_UP_SHADER, this.bloom[level - 1], {
        uTexel: [1 / small.width, 1 / small.height],
      }, { uSource: small.texture });
    }
    gl.disable(gl.BLEND);

    const lit = this.exposure * this.exposure * (3 - 2 * this.exposure);
    this.draw('grade', GRADE_SHADER, null, {
      uFilmTexel: [1 / film.width, 1 / film.height],
      uTime: this.elapsed,
      uExposure: lit * (1 - state.tension * 0.45) * (1 + state.drop * 0.55),
      uKick: state.kick,
      uDrop: state.drop,
      uSolo: state.solo,
      uLyric: [lyric.x, lyric.y, lyric.halfWidth, lyric.halfHeight],
      uReading: lyric.presence,
      v4Bursts: bursts,
    }, { uFilm: film.texture, uGlow: this.bloom[0].texture });
  }

  dispose(): void {
    this.lost = true;
    this.gl.getExtension('WEBGL_lose_context')?.loseContext();
  }
}
