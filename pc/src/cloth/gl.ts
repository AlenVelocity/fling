// A thin layer over WebGL2, shared by the line (cloth.ts) and the landings.
//
// Everything is in CSS pixels: y goes down, the origin is the top left corner
// and z comes towards the viewer. `width` and `height` below are the size of
// the page area the canvas covers, not of its bitmap.

/** Put in front of every shader. */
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
// The soft shadow of a box: sigma in px, p from the middle of the box.
float boxShadow(vec2 p, vec2 half_, float sigma){
  vec4 q=vec4(p.x-half_.x,p.x+half_.x,p.y-half_.y,p.y+half_.y), e=.5+.5*erf4(q*(sqrt(.5)/sigma));
  return (e.y-e.x)*(e.w-e.z);
}
vec3 toLin(vec3 c){ return c*c; }
vec3 toSrgb(vec3 c){ return sqrt(max(c,0.)); }
`;

/** A whole-canvas pass. `vUv` is 0..1 with y down, `vPx` is in CSS pixels. */
export const QUAD_VERTEX = `out vec2 vUv; out vec2 vPx;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); vUv=vec2(p.x,1.-p.y); vPx=vUv*uRes; gl_Position=vec4(p*2.-1.,0,1); }`;

/** A whole-target pass. What it writes is read back with the same y-down uv. */
export const TARGET_VERTEX = `out vec2 vUv;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); vUv=p; gl_Position=vec4(p*2.-1.,0,1); }`;

export interface Texture {
  readonly tex: WebGLTexture;
  readonly width: number;
  readonly height: number;
}

/** A texture that can be drawn into. Row 0 is the top. */
export interface Target extends Texture {
  readonly frame: WebGLFramebuffer;
  /** Rebuilds the smaller copies. Only for targets made with `mip`. */
  mip(): void;
  free(): void;
}

export interface TargetOptions {
  /** Half floats instead of bytes. */
  float?: boolean;
  mip?: boolean;
  nearest?: boolean;
  depth?: boolean;
}

export type Uniform = number | readonly number[] | Float32Array | Texture;

export interface Program {
  attribute(name: string): number;
  /** Makes it current and sets uniforms. Names it does not have are skipped. */
  use(values?: Record<string, Uniform>): void;
}

export interface Mesh {
  update(name: string, data: Float32Array): void;
  draw(mode?: number): void;
  free(): void;
}

/** size per vertex, the numbers, and how often they change. */
export type Attribute = [size: number, data: Float32Array, usage?: number];

export type TextureSource = HTMLCanvasElement | HTMLImageElement | ImageBitmap | ImageData | OffscreenCanvas;

export interface GlOptions {
  antialias?: boolean;
}

export class Gl {
  readonly gl: WebGL2RenderingContext;
  width = 1;
  height = 1;
  /** Seconds, for shaders that move by themselves. */
  time = 0;

  private readonly noVertices: WebGLVertexArrayObject;
  private readonly sharp: EXT_texture_filter_anisotropic | null;

  constructor(readonly canvas: HTMLCanvasElement, options: GlOptions = {}) {
    const gl = canvas.getContext("webgl2", {
      alpha: true,
      premultipliedAlpha: true,
      antialias: options.antialias ?? true,
      // The last frame stays up while nothing moves and nothing is drawn.
      preserveDrawingBuffer: true,
      powerPreference: "low-power",
    });
    if (!gl) throw new Error("this web view has no WebGL2");
    gl.getExtension("EXT_color_buffer_float");
    gl.getExtension("OES_texture_float_linear");
    this.sharp = gl.getExtension("EXT_texture_filter_anisotropic");
    this.gl = gl;
    this.noVertices = gl.createVertexArray();
  }

  /** Gives the canvas `density` bitmap pixels for each CSS pixel. */
  resize(width: number, height: number, density: number) {
    this.width = width;
    this.height = height;
    const w = Math.max(1, Math.round(width * density));
    const h = Math.max(1, Math.round(height * density));
    if (this.canvas.width !== w) this.canvas.width = w;
    if (this.canvas.height !== h) this.canvas.height = h;
  }

  program(vertex: string, fragment: string, feedback?: string[]): Program {
    const { gl } = this;
    const program = gl.createProgram();
    gl.attachShader(program, this.shader(gl.VERTEX_SHADER, vertex));
    gl.attachShader(program, this.shader(gl.FRAGMENT_SHADER, fragment));
    if (feedback) gl.transformFeedbackVaryings(program, feedback, gl.SEPARATE_ATTRIBS);
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS) && !gl.isContextLost()) {
      throw new Error(`shader does not link: ${gl.getProgramInfoLog(program)}`);
    }

    const known = new Map<string, { at: WebGLUniformLocation | null; type: number; size: number }>();
    const count = (gl.getProgramParameter(program, gl.ACTIVE_UNIFORMS) as number | null) ?? 0;
    for (let i = 0; i < count; i++) {
      const info = gl.getActiveUniform(program, i);
      if (info) known.set(info.name.replace("[0]", ""), { at: gl.getUniformLocation(program, info.name), type: info.type, size: info.size });
    }

    return {
      attribute: (name) => gl.getAttribLocation(program, name),
      use: (values = {}) => {
        gl.useProgram(program);
        let unit = 0;
        const set = (name: string, value: Uniform) => {
          const uniform = known.get(name);
          if (!uniform) return;
          const { at, type, size } = uniform;
          if (type === gl.SAMPLER_2D) {
            gl.activeTexture(gl.TEXTURE0 + unit);
            gl.bindTexture(gl.TEXTURE_2D, (value as Texture).tex);
            gl.uniform1i(at, unit++);
          } else if (type === gl.FLOAT) {
            if (size > 1) gl.uniform1fv(at, value as Float32Array);
            else gl.uniform1f(at, value as number);
          } else if (type === gl.INT || type === gl.BOOL) gl.uniform1i(at, value as number);
          else if (type === gl.FLOAT_VEC2) gl.uniform2fv(at, value as Float32Array);
          else if (type === gl.FLOAT_VEC3) gl.uniform3fv(at, value as Float32Array);
          else if (type === gl.FLOAT_VEC4) gl.uniform4fv(at, value as Float32Array);
          else if (type === gl.FLOAT_MAT4) gl.uniformMatrix4fv(at, false, value as Float32Array);
        };
        set("uRes", [this.width, this.height]);
        set("uTime", this.time);
        for (const name in values) set(name, values[name]);
      },
    };
  }

  private shader(type: number, source: string): WebGLShader {
    const { gl } = this;
    const shader = gl.createShader(type)!;
    gl.shaderSource(shader, PRELUDE + source);
    gl.compileShader(shader);
    if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS) && !gl.isContextLost()) {
      const log = gl.getShaderInfoLog(shader) ?? "";
      const line = Number(/ERROR: \d+:(\d+)/.exec(log)?.[1] ?? 1);
      const near = (PRELUDE + source).split("\n").slice(Math.max(0, line - 3), line + 2).join("\n");
      throw new Error(`shader does not compile: ${log}\n${near}`);
    }
    return shader;
  }

  /** Draws the pass of `QUAD_VERTEX` or `TARGET_VERTEX`. */
  fill() {
    this.gl.bindVertexArray(this.noVertices);
    this.gl.drawArrays(this.gl.TRIANGLES, 0, 3);
  }

  texture(source: TextureSource, wrap?: number): Texture {
    const { gl } = this;
    const tex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, source);
    gl.generateMipmap(gl.TEXTURE_2D);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap ?? gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap ?? gl.CLAMP_TO_EDGE);
    if (this.sharp) gl.texParameterf(gl.TEXTURE_2D, this.sharp.TEXTURE_MAX_ANISOTROPY_EXT, 8);
    return { tex, width: source.width, height: source.height };
  }

  target(width: number, height: number, options: TargetOptions = {}): Target {
    const { gl } = this;
    const tex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    if (options.float) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA16F, width, height, 0, gl.RGBA, gl.HALF_FLOAT, null);
    else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, width, height, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    const filter = options.nearest ? gl.NEAREST : gl.LINEAR;
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, options.mip ? gl.LINEAR_MIPMAP_LINEAR : filter);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);

    const frame = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, frame);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
    let depth: WebGLRenderbuffer | null = null;
    if (options.depth) {
      depth = gl.createRenderbuffer();
      gl.bindRenderbuffer(gl.RENDERBUFFER, depth);
      gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH_COMPONENT24, width, height);
      gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, depth);
    }
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    return {
      tex,
      frame,
      width,
      height,
      mip() {
        gl.bindTexture(gl.TEXTURE_2D, tex);
        gl.generateMipmap(gl.TEXTURE_2D);
      },
      free() {
        gl.deleteFramebuffer(frame);
        gl.deleteRenderbuffer(depth);
        gl.deleteTexture(tex);
      },
    };
  }

  /** From here on, drawing goes into `target`, or onto the canvas. */
  into(target: Target | null) {
    const { gl } = this;
    gl.bindFramebuffer(gl.FRAMEBUFFER, target?.frame ?? null);
    if (target) gl.viewport(0, 0, target.width, target.height);
    else gl.viewport(0, 0, this.canvas.width, this.canvas.height);
  }

  /** Colours carry their alpha already multiplied in. */
  blend(mode: "over" | "add" | null) {
    const { gl } = this;
    if (!mode) return gl.disable(gl.BLEND);
    gl.enable(gl.BLEND);
    gl.blendEquation(gl.FUNC_ADD);
    gl.blendFunc(gl.ONE, mode === "add" ? gl.ONE : gl.ONE_MINUS_SRC_ALPHA);
  }

  /** Perspective in which z = 0 is exactly the page, seen from `distance`
   *  above its middle. Nearer things get the LARGER depth, so test with
   *  GREATER and clear to 0. `flip` is for drawing into a target. */
  perspective(distance = 1700, flip = false): Float32Array {
    const near = 60;
    const far = distance + 6000;
    const s = flip ? -1 : 1;
    const a = (far + near) / (far - near);
    const b = (2 * far * near) / (far - near);
    return new Float32Array([
      (2 * distance) / this.width, 0, 0, 0,
      0, ((-2 * distance) / this.height) * s, 0, 0,
      0, 0, a, -1,
      -distance, distance * s, b - distance * a, distance,
    ]);
  }

  mesh(attributes: Record<string, Attribute>, index: Uint16Array | Uint32Array | null, program: Program): Mesh {
    const { gl } = this;
    const vertices = gl.createVertexArray();
    gl.bindVertexArray(vertices);
    const buffers = new Map<string, WebGLBuffer>();
    let count = 0;
    for (const name in attributes) {
      const [size, data, usage] = attributes[name];
      const buffer = gl.createBuffer();
      buffers.set(name, buffer);
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.bufferData(gl.ARRAY_BUFFER, data, usage ?? gl.STATIC_DRAW);
      count = data.length / size;
      const at = program.attribute(name);
      if (at >= 0) {
        gl.enableVertexAttribArray(at);
        gl.vertexAttribPointer(at, size, gl.FLOAT, false, 0, 0);
      }
    }
    let indices: WebGLBuffer | null = null;
    if (index) {
      indices = gl.createBuffer();
      gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, indices);
      gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, index, gl.STATIC_DRAW);
      count = index.length;
    }
    gl.bindVertexArray(null);
    return {
      update(name, data) {
        gl.bindBuffer(gl.ARRAY_BUFFER, buffers.get(name)!);
        gl.bufferSubData(gl.ARRAY_BUFFER, 0, data);
      },
      draw(mode = gl.TRIANGLES) {
        gl.bindVertexArray(vertices);
        if (index) gl.drawElements(mode, count, index instanceof Uint32Array ? gl.UNSIGNED_INT : gl.UNSIGNED_SHORT, 0);
        else gl.drawArrays(mode, 0, count);
      },
      free() {
        gl.deleteVertexArray(vertices);
        for (const buffer of buffers.values()) gl.deleteBuffer(buffer);
        gl.deleteBuffer(indices);
      },
    };
  }

  /** Lets go of the context now, not when the page gets around to it. */
  lose() {
    this.gl.getExtension("WEBGL_lose_context")?.loseContext();
  }
}

export const clamp = (value: number, low = 0, high = 1) => Math.min(high, Math.max(low, value));
export const lerp = (from: number, to: number, t: number) => from + (to - from) * t;
export const smooth = (from: number, to: number, value: number) => {
  const t = clamp((value - from) / (to - from));
  return t * t * (3 - 2 * t);
};

/** Numbers that look random and are the same every time. */
export function dice(seed: number): () => number {
  let s = seed;
  return () => {
    s = (s + 0x6d2b79f5) | 0;
    let t = Math.imul(s ^ (s >>> 15), 1 | s);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** A number on a spring. Set `to` and call `step`. */
export class Spring {
  v = 0;
  to: number;

  constructor(public x = 0, public stiffness = 200, public damping = 20) {
    this.to = x;
  }

  step(dt: number): number {
    const steps = Math.ceil(dt / 0.004);
    const h = dt / steps;
    for (let i = 0; i < steps; i++) {
      this.v += (this.stiffness * (this.to - this.x) - this.damping * this.v) * h;
      this.x += this.v * h;
    }
    return this.x;
  }

  /** Is there, without moving. */
  jump(x: number) {
    this.x = this.to = x;
    this.v = 0;
  }

  /** Close enough to where it is going that nobody would see the rest. */
  still(near = 0.05): boolean {
    return Math.abs(this.x - this.to) < near && Math.abs(this.v) < near * 10;
  }
}
