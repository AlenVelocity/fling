// What the landings need of WebGL2, and nothing more.
//
// Units are CSS pixels, y down, origin top left, z toward the viewer. Colours
// are premultiplied: where nothing is drawn, the real desktop shows.

export type Vec2 = [number, number];
export type Vec3 = [number, number, number];

/** What a uniform can be set to. A picture takes the next free unit. */
type Value = number | boolean | readonly number[] | Float32Array | Texture | WebGLTexture;
export type Values = Record<string, Value>;

export interface Texture {
  tex: WebGLTexture;
  /** In texels. */
  w: number;
  h: number;
}

export interface Target extends Texture {
  fb: WebGLFramebuffer;
  /** Works out the smaller versions of what was just drawn. */
  mip(): void;
  free(): void;
}

export interface TargetOptions {
  float?: boolean;
  mip?: boolean;
  nearest?: boolean;
  depth?: boolean;
}

export interface Mesh {
  update(name: string, data: Float32Array): void;
  draw(mode?: number): void;
}

/** In front of every shader. */
const PRELUDE = `#version 300 es
precision highp float; precision highp int;
#define PI 3.14159265
uniform vec2 uRes; uniform float uTime;
float hash1(vec2 p){ p=fract(p*vec2(123.34,456.21)); p+=dot(p,p+45.32); return fract(p.x*p.y); }
vec2 hash2(vec2 p){ return vec2(hash1(p),hash1(p+17.17)); }
float vnoise(vec2 p){
  vec2 i=floor(p),f=fract(p); f=f*f*(3.-2.*f);
  return mix(mix(hash1(i),hash1(i+vec2(1,0)),f.x),mix(hash1(i+vec2(0,1)),hash1(i+vec2(1,1)),f.x),f.y);
}
float fbm(vec2 p){ float a=.5,s=0.; for(int i=0;i<5;i++){ s+=a*vnoise(p); p=mat2(1.6,1.2,-1.2,1.6)*p; a*=.5; } return s; }
float rrect(vec2 p, vec2 half_, float r){ vec2 q=abs(p)-half_+r; return length(max(q,0.))+min(max(q.x,q.y),0.)-r; }
mat2 rot(float a){ float c=cos(a),s=sin(a); return mat2(c,s,-s,c); }
vec4 erf4(vec4 x){ vec4 s=sign(x),a=abs(x); x=1.+(.278393+(.230389+.078108*(a*a))*a)*a; x*=x; return s-s/(x*x); }
// The soft shadow of a box. Sigma in px, p measured from its middle.
float boxShadow(vec2 p, vec2 half_, float sigma){
  vec4 q=vec4(p.x-half_.x,p.x+half_.x,p.y-half_.y,p.y+half_.y);
  vec4 e=.5+.5*erf4(q*(sqrt(.5)/sigma)); return (e.y-e.x)*(e.w-e.z);
}
vec3 toLin(vec3 c){ return c*c; } vec3 toSrgb(vec3 c){ return sqrt(max(c,0.)); }
`;

/** One triangle over the whole target. `vUv` is 0 to 1 with y down, `vPx` is
 *  CSS pixels. */
export const QUAD = `out vec2 vUv; out vec2 vPx;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); vUv=vec2(p.x,1.-p.y); vPx=vUv*uRes; gl_Position=vec4(p*2.-1.,0,1); }`;

/** The same for a target that is read back with y-down places: its first row
 *  is the top. */
export const PASS = `out vec2 vUv;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); vUv=p; gl_Position=vec4(p*2.-1.,0,1); }`;

export class Program {
  private places: Map<string, { at: WebGLUniformLocation; type: number; size: number }> | null = null;

  constructor(
    private readonly g: Gl,
    private readonly program: WebGLProgram,
    private readonly shaders: WebGLShader[],
  ) {}

  /** Whether the driver has finished with it. Asking for anything else before
   *  that would wait for it. */
  get ready(): boolean {
    const { gl, parallel } = this.g;
    return !parallel || (gl.getProgramParameter(this.program, parallel.COMPLETION_STATUS_KHR) as boolean);
  }

  attr(name: string): number {
    return this.g.gl.getAttribLocation(this.program, name);
  }

  private look() {
    const { gl } = this.g;
    if (!gl.getProgramParameter(this.program, gl.LINK_STATUS) && !gl.isContextLost()) {
      const said = this.shaders.map((s) => gl.getShaderInfoLog(s)).filter(Boolean);
      throw new Error(`a shader did not build: ${said.join("\n") || gl.getProgramInfoLog(this.program)}`);
    }
    this.places = new Map();
    const count = (gl.getProgramParameter(this.program, gl.ACTIVE_UNIFORMS) as number) ?? 0;
    for (let i = 0; i < count; i++) {
      const info = gl.getActiveUniform(this.program, i);
      const at = info && gl.getUniformLocation(this.program, info.name);
      if (info && at) this.places.set(info.name.replace("[0]", ""), { at, type: info.type, size: info.size });
    }
    return this.places;
  }

  /** Makes this the program that draws, with these values. A name the shader
   *  does not use is ignored, so programs can share a set. */
  use(values: Values = {}) {
    const { g } = this;
    const { gl } = g;
    const places = this.places ?? this.look();
    gl.useProgram(this.program);
    let unit = 0;
    const set = (name: string, value: Value) => {
      const place = places.get(name);
      if (!place) return;
      const { at, type, size } = place;
      const list = value as Float32Array;
      if (type === gl.SAMPLER_2D) {
        gl.activeTexture(gl.TEXTURE0 + unit);
        gl.bindTexture(gl.TEXTURE_2D, (value as Texture).tex ?? (value as WebGLTexture));
        gl.uniform1i(at, unit++);
      } else if (type === gl.FLOAT) {
        if (size > 1) gl.uniform1fv(at, list);
        else gl.uniform1f(at, value as number);
      } else if (type === gl.INT || type === gl.BOOL) gl.uniform1i(at, Number(value));
      else if (type === gl.INT_VEC2) gl.uniform2iv(at, list);
      else if (type === gl.FLOAT_VEC2) gl.uniform2fv(at, list);
      else if (type === gl.FLOAT_VEC3) gl.uniform3fv(at, list);
      else if (type === gl.FLOAT_VEC4) gl.uniform4fv(at, list);
      else if (type === gl.FLOAT_MAT4) gl.uniformMatrix4fv(at, false, list);
    };
    if (!("uRes" in values)) set("uRes", [g.W, g.H]);
    if (!("uTime" in values)) set("uTime", g.time);
    for (const name in values) set(name, values[name]);
    gl.activeTexture(gl.TEXTURE0);
  }
}

/** Has a canvas draw in the colours of Display P3. False when it cannot. */
export function widen(gl: WebGL2RenderingContext): boolean {
  if (!("drawingBufferColorSpace" in gl)) return false;
  gl.drawingBufferColorSpace = "display-p3";
  gl.unpackColorSpace = "display-p3";
  return gl.drawingBufferColorSpace === "display-p3";
}

/** The same picture in the numbers of Display P3. WebGL would turn them into those
 *  itself, but WebKit hands them over as they are, and then everything is a little
 *  too strong until the page shows it. */
export function widened(source: HTMLCanvasElement, copy = document.createElement("canvas")): HTMLCanvasElement {
  copy.width = source.width;
  copy.height = source.height;
  copy.getContext("2d", { colorSpace: "display-p3" })?.drawImage(source, 0, 0);
  return copy;
}

export class Gl {
  readonly gl: WebGL2RenderingContext;
  readonly wide: boolean;
  time = 0;
  readonly parallel: { COMPLETION_STATUS_KHR: number } | null;
  readonly programs: Program[] = [];
  private readonly sharper: EXT_texture_filter_anisotropic | null;
  private readonly nothing: WebGLVertexArrayObject;
  private readonly copy = document.createElement("canvas");

  /** `W` and `H` are the size of the screen in CSS pixels. */
  constructor(
    readonly canvas: HTMLCanvasElement,
    readonly W: number,
    readonly H: number,
    /** The still is in the colours of Display P3, and so is the canvas. Without that
     *  the strongest colours of a Mac's screen would lose a little when a landing
     *  takes over, and get it back afterwards. */
    wide = false,
  ) {
    const gl = canvas.getContext("webgl2", { alpha: true, premultipliedAlpha: true, antialias: true, powerPreference: "high-performance" });
    if (!gl || !gl.getExtension("EXT_color_buffer_float")) throw new Error("no WebGL2 here");
    this.gl = gl;
    this.wide = wide && widen(gl);
    gl.getExtension("OES_texture_float_linear");
    this.sharper = gl.getExtension("EXT_texture_filter_anisotropic");
    this.parallel = gl.getExtension("KHR_parallel_shader_compile") as { COMPLETION_STATUS_KHR: number } | null;
    this.nothing = gl.createVertexArray();
  }

  /** One of Fling's own colours, as the numbers this canvas has for it. */
  colour(r: number, g: number, b: number): Vec3 {
    if (!this.wide) return [r, g, b];
    const [x, y, z] = [r, g, b].map((v) => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
    const p3: Vec3 = [0.8225 * x + 0.1774 * y, 0.0332 * x + 0.9669 * y, 0.0171 * x + 0.0724 * y + 0.9108 * z];
    return p3.map((v) => (v <= 0.0031308 ? v * 12.92 : 1.055 * v ** (1 / 2.4) - 0.055)) as Vec3;
  }

  /** Whether the driver has built everything it was given. */
  get ready(): boolean {
    return this.programs.every((p) => p.ready);
  }

  /** How far the eye is from the screen. Further for a larger one, or what
   *  rises near its edges would lean outward more than it does in the middle
   *  of a small one. */
  get eye(): number {
    return 1700 * Math.max(1, this.W / 1600, this.H / 1000);
  }

  get eyeAt(): Vec3 {
    return [this.W / 2, this.H / 2, this.eye];
  }

  /** Hands two shaders to the driver, which goes on building them while the
   *  page does other things. */
  program(vertex: string, fragment: string): Program {
    const { gl } = this;
    const program = gl.createProgram();
    const shaders = ([
      [gl.VERTEX_SHADER, vertex],
      [gl.FRAGMENT_SHADER, fragment],
    ] as const).map(([type, source]) => {
      const shader = gl.createShader(type) as WebGLShader;
      gl.shaderSource(shader, PRELUDE + source);
      gl.compileShader(shader);
      gl.attachShader(program, shader);
      return shader;
    });
    gl.linkProgram(program);
    const made = new Program(this, program, shaders);
    this.programs.push(made);
    return made;
  }

  /** Draws the triangle of QUAD or PASS. */
  fill() {
    this.gl.bindVertexArray(this.nothing);
    this.gl.drawArrays(this.gl.TRIANGLES, 0, 3);
  }

  /** The same, but only inside a rectangle in CSS pixels. */
  fillInside(left: number, top: number, right: number, bottom: number) {
    const { gl, canvas } = this;
    const k = canvas.width / this.W;
    const x0 = clamp(Math.floor(left * k), 0, canvas.width);
    const x1 = clamp(Math.ceil(right * k), 0, canvas.width);
    const y0 = clamp(Math.floor(top * k), 0, canvas.height);
    const y1 = clamp(Math.ceil(bottom * k), 0, canvas.height);
    if (x1 <= x0 || y1 <= y0) return;
    gl.enable(gl.SCISSOR_TEST);
    gl.scissor(x0, canvas.height - y1, x1 - x0, y1 - y0);
    this.fill();
    gl.disable(gl.SCISSOR_TEST);
  }

  /** Four corners that the vertex shader places by their number. */
  strip() {
    this.gl.bindVertexArray(this.nothing);
    this.gl.drawArrays(this.gl.TRIANGLE_STRIP, 0, 4);
  }

  /** The same strip many times over. The vertex shader tells them apart. */
  instances(corners: number, count: number) {
    this.gl.bindVertexArray(this.nothing);
    this.gl.drawArraysInstanced(this.gl.TRIANGLE_STRIP, 0, corners, count);
  }

  texture(source: HTMLCanvasElement): Texture {
    const { gl } = this;
    const made: Texture = { tex: gl.createTexture(), w: source.width, h: source.height };
    this.upload(made, source);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    if (this.sharper) gl.texParameterf(gl.TEXTURE_2D, this.sharper.TEXTURE_MAX_ANISOTROPY_EXT, 8);
    return made;
  }

  /** Puts a changed picture into a texture that is already in use. */
  upload(to: Texture, source: HTMLCanvasElement) {
    const { gl } = this;
    gl.bindTexture(gl.TEXTURE_2D, to.tex);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, this.wide ? widened(source, this.copy) : source);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.generateMipmap(gl.TEXTURE_2D);
    to.w = source.width;
    to.h = source.height;
  }

  /** A grid of numbers for a shader to read one by one, four to a place. */
  numbers(w: number, h: number): Texture {
    const { gl } = this;
    const tex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA32F, w, h, 0, gl.RGBA, gl.FLOAT, null);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
    return { tex, w, h };
  }

  write(to: Texture, data: Float32Array) {
    const { gl } = this;
    gl.bindTexture(gl.TEXTURE_2D, to.tex);
    gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, to.w, to.h, gl.RGBA, gl.FLOAT, data);
  }

  drop(texture: Texture | null | undefined) {
    if (texture) this.gl.deleteTexture(texture.tex);
  }

  /** A picture that can be drawn into. */
  target(w: number, h: number, o: TargetOptions = {}): Target {
    const { gl } = this;
    const tex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    if (o.float) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA16F, w, h, 0, gl.RGBA, gl.HALF_FLOAT, null);
    else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    const plain = o.nearest ? gl.NEAREST : gl.LINEAR;
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, o.mip ? gl.LINEAR_MIPMAP_LINEAR : plain);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, plain);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    const fb = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, fb);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
    let depth: WebGLRenderbuffer | null = null;
    if (o.depth) {
      depth = gl.createRenderbuffer();
      gl.bindRenderbuffer(gl.RENDERBUFFER, depth);
      gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH_COMPONENT24, w, h);
      gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, depth);
    }
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    return {
      tex,
      fb,
      w,
      h,
      mip() {
        gl.bindTexture(gl.TEXTURE_2D, tex);
        gl.generateMipmap(gl.TEXTURE_2D);
      },
      free() {
        gl.deleteFramebuffer(fb);
        gl.deleteTexture(tex);
        gl.deleteRenderbuffer(depth);
      },
    };
  }

  /** Where the next draws go: a target, or the page. */
  to(target: Target | null) {
    const { gl, canvas } = this;
    gl.bindFramebuffer(gl.FRAMEBUFFER, target ? target.fb : null);
    if (target) gl.viewport(0, 0, target.w, target.h);
    else gl.viewport(0, 0, canvas.width, canvas.height);
  }

  /** Points drawing at a target and empties it. */
  onto(target: Target, r = 0, g = 0, b = 0, a = 0) {
    this.to(target);
    this.gl.clearColor(r, g, b, a);
    this.gl.clear(this.gl.COLOR_BUFFER_BIT);
  }

  blend(mode: "over" | "add" | "max" | null) {
    const { gl } = this;
    gl.blendEquation(mode === "max" ? gl.MAX : gl.FUNC_ADD);
    if (!mode) return gl.disable(gl.BLEND);
    gl.enable(gl.BLEND);
    if (mode === "over") gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
    else gl.blendFunc(gl.ONE, gl.ONE);
  }

  /** A perspective in which z = 0 is exactly the screen. Near is 1 and far is
   *  0; `nearIsLess` turns that round for the usual depth test. */
  proj(nearIsLess = false): Float32Array {
    const { W, H, eye } = this;
    const n = 60;
    const f = eye + 6000;
    const k = (f + n) / (f - n);
    const m = [(2 * eye) / W, 0, 0, 0, 0, (-2 * eye) / H, 0, 0, 0, 0, k, -1, -eye, eye, (2 * f * n) / (f - n) - eye * k, eye];
    if (nearIsLess) {
      m[10] = -k;
      m[14] = eye * k - (2 * f * n) / (f - n);
    }
    return new Float32Array(m);
  }

  mesh(attributes: Record<string, [size: number, data: Float32Array]>, index: Uint16Array | Uint32Array | null, program: Program): Mesh {
    const { gl } = this;
    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);
    const buffers = new Map<string, WebGLBuffer>();
    let count = 0;
    for (const name in attributes) {
      const [size, data] = attributes[name];
      const buffer = gl.createBuffer();
      buffers.set(name, buffer);
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
      count = data.length / size;
      const at = program.attr(name);
      if (at < 0) continue;
      gl.enableVertexAttribArray(at);
      gl.vertexAttribPointer(at, size, gl.FLOAT, false, 0, 0);
    }
    if (index) {
      gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer());
      gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, index, gl.STATIC_DRAW);
      count = index.length;
    }
    gl.bindVertexArray(null);
    const type = index instanceof Uint32Array ? gl.UNSIGNED_INT : gl.UNSIGNED_SHORT;
    return {
      update(name, data) {
        gl.bindBuffer(gl.ARRAY_BUFFER, buffers.get(name) ?? null);
        gl.bufferSubData(gl.ARRAY_BUFFER, 0, data);
      },
      draw(mode = gl.TRIANGLES) {
        gl.bindVertexArray(vao);
        if (index) gl.drawElements(mode, count, type, 0);
        else gl.drawArrays(mode, 0, count);
      },
    };
  }
}

// ----- numbers ----------------------------------------------------------------

export const clamp = (v: number, a = 0, b = 1) => Math.min(b, Math.max(a, v));
export const lerp = (a: number, b: number, t: number) => a + (b - a) * t;
export const smooth = (a: number, b: number, v: number) => {
  const t = clamp((v - a) / (b - a));
  return t * t * (3 - 2 * t);
};
export const easeOut = (t: number, p = 3) => 1 - Math.pow(1 - clamp(t), p);
export const easeIn = (t: number, p = 3) => Math.pow(clamp(t), p);
export const easeInOut = (t: number) => smooth(0, 1, t);

/** Random numbers that come out the same for the same seed, so a movement can
 *  be looked at twice. */
export const rng = (seed: number) => () => {
  seed |= 0;
  seed = (seed + 0x6d2b79f5) | 0;
  let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
};

export class Spring {
  v = 0;
  to: number;
  constructor(
    public x = 0,
    public k = 200,
    public c = 20,
  ) {
    this.to = x;
  }
  step(dt: number): number {
    const n = Math.ceil(dt / 0.004);
    dt /= n;
    for (let i = 0; i < n; i++) {
      this.v += (this.k * (this.to - this.x) - this.c * this.v) * dt;
      this.x += this.v * dt;
    }
    return this.x;
  }
}
