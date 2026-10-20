import type { UniformMap } from './effectModels';

const VERTEX = `#version 300 es
void main() {
  // One triangle that covers the viewport; no buffers to manage.
  vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}`;

/**
 * A canvas that runs one fragment shader. Owns its WebGL2 context, survives the
 * context being lost and handed back, and gives its GPU memory up on dispose —
 * WebKit caps how many live contexts a page may hold.
 */
export class EffectSurface {
  private gl: WebGL2RenderingContext | null;
  private program: WebGLProgram | null = null;
  private vertexArray: WebGLVertexArrayObject | null = null;
  private cover: WebGLTexture | null = null;
  private readonly locations = new Map<string, WebGLUniformLocation | null>();

  constructor(private readonly canvas: HTMLCanvasElement, private readonly fragment: string) {
    this.gl = canvas.getContext('webgl2', {
      alpha: true,
      premultipliedAlpha: true,
      antialias: false,
      depth: false,
      stencil: false,
    });
    canvas.addEventListener('webglcontextlost', this.handleLost);
    canvas.addEventListener('webglcontextrestored', this.handleRestored);
    this.build();
  }

  /** False when WebGL2 is unavailable, the shader was rejected, or the context is lost. */
  get ready(): boolean {
    return this.program !== null;
  }

  private readonly handleLost = (event: Event) => {
    // Without preventDefault the browser never offers the context back.
    event.preventDefault();
    this.program = null;
    this.cover = null;
    this.locations.clear();
  };

  private readonly handleRestored = () => {
    this.build();
    this.onRestored?.();
  };

  /** Called after a lost context comes back, so the owner can re-upload its cover. */
  onRestored: (() => void) | null = null;

  private build(): void {
    const gl = this.gl;
    if (!gl || gl.isContextLost()) return;
    const vertex = this.compile(gl.VERTEX_SHADER, VERTEX);
    const fragment = this.compile(gl.FRAGMENT_SHADER, this.fragment);
    if (!vertex || !fragment) return;
    const program = gl.createProgram();
    if (!program) return;
    gl.attachShader(program, vertex);
    gl.attachShader(program, fragment);
    gl.linkProgram(program);
    gl.deleteShader(vertex);
    gl.deleteShader(fragment);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
      console.warn('Player effect shader did not link:', gl.getProgramInfoLog(program));
      gl.deleteProgram(program);
      return;
    }
    this.program = program;
    this.vertexArray = gl.createVertexArray();
    this.locations.clear();

    // A 1x1 stand-in so the sampler is always complete, cover or not.
    this.cover = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, this.cover);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([0, 0, 0, 255]));
    gl.disable(gl.DEPTH_TEST);
    gl.disable(gl.BLEND);
  }

  private compile(type: number, source: string): WebGLShader | null {
    const gl = this.gl;
    if (!gl) return null;
    const shader = gl.createShader(type);
    if (!shader) return null;
    gl.shaderSource(shader, source);
    gl.compileShader(shader);
    if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
      console.warn('Player effect shader did not compile:', gl.getShaderInfoLog(shader));
      gl.deleteShader(shader);
      return null;
    }
    return shader;
  }

  resize(width: number, height: number): void {
    const w = Math.max(1, Math.round(width));
    const h = Math.max(1, Math.round(height));
    if (this.canvas.width !== w) this.canvas.width = w;
    if (this.canvas.height !== h) this.canvas.height = h;
  }

  /**
   * Uploads the picture the glass refracts. Returns false when the browser will
   * not let the page read it (a cross-origin image served without CORS).
   */
  setCover(source: TexImageSource): boolean {
    const gl = this.gl;
    if (!gl || !this.program || !this.cover) return false;
    try {
      gl.bindTexture(gl.TEXTURE_2D, this.cover);
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      return true;
    } catch {
      return false;
    }
  }

  draw(uniforms: UniformMap): void {
    const gl = this.gl;
    const program = this.program;
    if (!gl || !program) return;
    gl.viewport(0, 0, this.canvas.width, this.canvas.height);
    gl.useProgram(program);
    gl.bindVertexArray(this.vertexArray);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, this.cover);
    gl.uniform1i(this.location('uCover'), 0);
    for (const name in uniforms) {
      const location = this.location(name);
      if (!location) continue;
      const value = uniforms[name];
      if (typeof value === 'number') gl.uniform1f(location, value);
      else if (value instanceof Float32Array) gl.uniform1fv(location, value);
      else if (value.length === 2) gl.uniform2f(location, value[0], value[1]);
      else if (value.length === 3) gl.uniform3f(location, value[0], value[1], value[2]);
      else if (value.length === 4) gl.uniform4f(location, value[0], value[1], value[2], value[3]);
    }
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  }

  private location(name: string): WebGLUniformLocation | null {
    let location = this.locations.get(name);
    if (location === undefined) {
      location = this.gl && this.program ? this.gl.getUniformLocation(this.program, name) : null;
      this.locations.set(name, location);
    }
    return location;
  }

  dispose(): void {
    this.canvas.removeEventListener('webglcontextlost', this.handleLost);
    this.canvas.removeEventListener('webglcontextrestored', this.handleRestored);
    this.onRestored = null;
    const gl = this.gl;
    this.program = null;
    this.gl = null;
    if (!gl) return;
    // Hand the GPU memory back now rather than whenever GC notices the canvas.
    try {
      gl.getExtension('WEBGL_lose_context')?.loseContext();
    } catch {
      // Already gone.
    }
    try {
      this.canvas.width = 1;
      this.canvas.height = 1;
    } catch {
      // Detached.
    }
  }
}
