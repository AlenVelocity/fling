// The still of the monitor, as something to bend, break and turn over.
//
// A still is flat: where a window covers another, what is under it is not in the
// picture. A landing that moves a window shows a little of that, for a moment and
// in the shade. It is filled in from what can be seen around it, smoothly, and
// never sharp enough to be read as something real.
//
// It lives in the memory of the graphics card for as long as a landing shows any
// of it, and is gone after that.

import { PASS, lerp, type Gl, type Program, type Target, type Texture, type Values } from "./gl";
import { REST_GLSL, type Lying, type Rect } from "./landing";

export interface OpenWindow extends Rect {
  /** How round its corners are. */
  round: number;
}

/** What the app hands over (still.rs). Places are CSS pixels of this page. */
export interface Still {
  /** Four bytes to a pixel, row by row from the top. */
  bytes: Uint8Array;
  width: number;
  height: number;
  /** The bytes of a pixel are blue, green, red and one unused. Otherwise red
   *  comes first. */
  bgra: boolean;
  /** The windows on it, the front one first. */
  windows: OpenWindow[];
}

/** The wallpaper, or one window. */
export interface Layer {
  rect: OpenWindow;
  /** What can be seen of it, small, with nothing where it is covered. */
  fill: Target;
  /** The windows in front of it, the first one first. */
  front: OpenWindow[];
}

/** More windows than this are not told apart. */
const MOST = 6;
/** A window that covers this much of the screen is not one that lies on it: it is
 *  what everything lies on. */
const WHOLE = 0.8;

export const LAYER_GLSL = `
uniform sampler2D uDesk,uFill; uniform vec4 uOver[${MOST}]; uniform float uOverRound[${MOST}]; uniform int uOverCount;
bool coveredAt(vec2 px){
  for(int i=0;i<uOverCount;i++){ vec4 r=uOver[i]; if(rrect(px-r.xy-r.zw*.5,r.zw*.5,uOverRound[i])<0.) return true; }
  return false;
}
// From fine to coarse, until enough of what can be seen around here has come in.
vec3 guessAt(vec2 uv){
  vec4 c=vec4(0); for(int l=0;l<11;l++){ vec4 s=textureLod(uFill,uv,float(l)); c+=(1.-c.a)*s; if(c.a>.99) break; }
  if(c.a<.02) return textureLod(uDesk,uv,7.).rgb*.35;
  return c.rgb/c.a;
}
vec3 layerAt(vec2 px, float bias){ vec2 uv=px/uRes; vec3 c=texture(uDesk,uv,bias).rgb; return coveredAt(px)?guessAt(uv):c; }
`;

/** The programs outlive every still: they are built before the first is taken. */
export class ScreenKit {
  readonly develop: Program;
  readonly known: Program;
  readonly lay: Program;

  constructor(g: Gl) {
    this.develop = g.program(
      PASS,
      `in vec2 vUv; out vec4 o; uniform sampler2D uRaw; uniform bool uBgra;
       void main(){ vec4 c=texelFetch(uRaw,ivec2(gl_FragCoord.xy),0); o=vec4(uBgra?c.bgr:c.rgb,1.); }`,
    );
    this.known = g.program(
      PASS,
      `${LAYER_GLSL} in vec2 vUv; out vec4 o; uniform vec4 uRect; uniform float uRound; uniform bool uWindow;
       void main(){ vec2 px=vUv*uRes; bool on=!coveredAt(px);
         if(uWindow) on=on&&rrect(px-uRect.xy-uRect.zw*.5,uRect.zw*.5-2.,uRound)<0.;
         o=on?vec4(textureLod(uDesk,vUv,2.).rgb,1.):vec4(0); }`,
    );
    this.lay = g.program(
      `out vec2 vPx; uniform vec4 uRect; void main(){ vec2 q=vec2(gl_VertexID&1,gl_VertexID>>1); vPx=(q-.5)*(uRect.zw+40.); gl_Position=vec4((uRect.xy+vPx)/uRes*2.-1.,0,1); }`,
      `${REST_GLSL} in vec2 vPx; out vec4 o; uniform vec4 uRect; uniform sampler2D uItem;
       void main(){ vec2 h=uRect.zw*.5; o=abs(vPx.x)<h.x&&abs(vPx.y)<h.y?texture(uItem,vPx/uRect.zw+.5):vec4(TINT,1.)*restShade(vPx,h); }`,
    );
  }
}

/** How much of `rect` is not behind any of `front`, from 0 to 1. */
function visible(rect: Rect, front: Rect[]): number {
  const N = 20;
  let seen = 0;
  for (let i = 0; i < N * N; i++) {
    const x = rect.x + (((i % N) + 0.5) / N) * rect.width;
    const y = rect.y + ((((i / N) | 0) + 0.5) / N) * rect.height;
    if (!front.some((f) => x > f.x && x < f.x + f.width && y > f.y && y < f.y + f.height)) seen++;
  }
  return seen / (N * N);
}

/** The windows worth telling apart, the front one first. The rest stay part of
 *  what they lie on, and what is behind a window as large as the screen is not
 *  there at all. */
function worthMoving(windows: OpenWindow[], W: number, H: number): OpenWindow[] {
  const all = windows
    .map((r) => {
      const x = Math.max(0, r.x);
      const y = Math.max(0, r.y);
      return { x, y, width: Math.min(W, r.x + r.width) - x, height: Math.min(H, r.y + r.height) - y, round: r.round };
    })
    .filter((r) => r.width >= 140 && r.height >= 90);
  const whole = all.findIndex((r) => r.width * r.height > WHOLE * W * H);
  const inside = whole < 0 ? all : all.slice(0, whole);
  const seen = inside.map((r, i) => visible(r, inside.slice(0, i)));
  const big = inside
    .map((r, i) => ({ r, i, area: seen[i] * r.width * r.height, seen: seen[i] }))
    .filter((w) => w.seen > 0.12)
    .sort((a, b) => b.area - a.area)
    .slice(0, MOST);
  return big.sort((a, b) => a.i - b.i).map((w) => w.r);
}

/** The nearest size that can be halved down to one. With any other, the smaller
 *  versions leave some of the picture out. */
const half = (size: number) => 2 ** Math.round(Math.log2(size));

/** Systems draw a hair line around a window, outside of it. It belongs to the
 *  window as soon as that has come off (`up`, 0 to 1), or it would stay behind as
 *  the outline of a window that is not there. While the window lies in its place
 *  everything is as in the still, up to and under its edge. */
export const rim = (up: number) => lerp(-1.5, 1.5, up);

/** For a landing that leaves what lies on the screen alone. */
export const NOTHING: readonly Lying[] = [];

export class Screen {
  readonly desk: Target;
  readonly wall: Layer;
  /** Back to front. */
  readonly windows: Layer[];
  private readonly raw: Texture;
  private readonly bgra: boolean;
  private painted: readonly Lying[] | null = null;

  constructor(
    private readonly g: Gl,
    private readonly kit: ScreenKit,
    still: Still,
  ) {
    const { gl } = g;
    const { width: w, height: h } = still;
    this.bgra = still.bgra;
    const tex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, still.bytes);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
    this.raw = { tex, w, h };
    this.desk = g.target(w, h, { mip: true });
    this.paint(NOTHING);

    const front = worthMoving(still.windows, g.W, g.H);
    const layer = (rect: OpenWindow, over: OpenWindow[], window: boolean): Layer => {
      const made: Layer = { rect, front: over, fill: g.target(half(g.W / 4), half(g.H / 4), { mip: true }) };
      g.blend(null);
      g.to(made.fill);
      // Nothing of a window or its rim may end up in what is behind it.
      kit.known.use({ ...this.of(made, () => 4), uRect: [rect.x, rect.y, rect.width, rect.height], uRound: rect.round, uWindow: window });
      g.fill();
      made.fill.mip();
      return made;
    };
    this.wall = layer({ x: 0, y: 0, width: g.W, height: g.H, round: 0 }, front, false);
    this.windows = front.map((rect, i) => layer(rect, front.slice(0, i), true)).reverse();
  }

  /** What LAYER_GLSL needs for one layer. `edge` says how far beyond its place a
   *  window in front of it still covers it (see `rim`). */
  of(layer: Layer, edge: (window: OpenWindow) => number = () => 0): Values {
    const over = new Float32Array(MOST * 4);
    const round = new Float32Array(MOST);
    layer.front.forEach((r, i) => {
      const more = edge(r);
      over.set([r.x - more, r.y - more, r.width + 2 * more, r.height + 2 * more], i * 4);
      round[i] = r.round;
    });
    return { uDesk: this.desk, uFill: layer.fill, uOver: over, uOverRound: round, uOverCount: layer.front.length };
  }

  /** The desktop, with these things lying on it. For a landing that bends or
   *  breaks them together with what they lie on. */
  paint(lying: readonly Lying[]) {
    if (lying === this.painted) return;
    this.painted = lying;
    const { g, kit, desk } = this;
    g.blend(null);
    g.to(desk);
    kit.develop.use({ uRaw: this.raw, uBgra: this.bgra });
    g.fill();
    if (lying.length) {
      g.blend("over");
      for (const { picture, at } of lying) {
        kit.lay.use({ uItem: picture, uRect: [at.x, at.y, picture.width, picture.height] });
        g.strip();
      }
      g.blend(null);
    }
    desk.mip();
  }

  free() {
    this.g.drop(this.raw);
    this.desk.free();
    this.wall.fill.free();
    for (const w of this.windows) w.fill.free();
  }
}
