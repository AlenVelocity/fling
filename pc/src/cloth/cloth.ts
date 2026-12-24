// A line across the page, and cloth that hangs from it, or stands up behind it.
//
// A `Rope` is a string held at both ends. A `Sheet` is one thing on it: a grid
// of points (`Cloth`) that are moved by gravity, air and whatever holds them,
// and kept at their distances from each other. With a `Pocket` the rope is the
// lip of a pocket across the page, and the sheets stand in it and peek out. A
// `World` steps and draws them all. Units are CSS pixels and seconds, y goes down, z comes towards the
// viewer and the wall behind everything is z = 0.

import { clamp, dice, Gl, type Mesh, type Program, smooth, Spring, type Target, TARGET_VERTEX, type Texture, QUAD_VERTEX } from "./gl";

/** Where the light comes from: up and to the left, in front of the wall. */
const LIGHT = (() => {
  const v = [-0.42, -0.62, 0.72];
  const l = Math.hypot(...v);
  return v.map((a) => a / l);
})();
/** How far a shadow falls for each pixel a thing is off the wall. */
const SHADOW_X = -LIGHT[0] / LIGHT[2];
const SHADOW_Y = -LIGHT[1] / LIGHT[2];

/** How far the line is off the wall. */
const LINE_Z = 24;
/** The cloth is stepped this often, whatever the screen does. */
const STEP = 1 / 360;
const GRAVITY = 3400;
/** The eye, in front of the middle of the page. */
export const EYE = 1300;

// ----- air ---------------------------------------------------------------------

const NOISE = (() => {
  const roll = dice(77);
  return Float32Array.from({ length: 4096 }, () => roll() * 2 - 1);
})();

/** Still air is never quite still. */
function air(x: number, y: number): number {
  const xi = Math.floor(x);
  const yi = Math.floor(y);
  let fx = x - xi;
  let fy = y - yi;
  fx = fx * fx * (3 - 2 * fx);
  fy = fy * fy * (3 - 2 * fy);
  const a = xi & 63;
  const b = (xi + 1) & 63;
  const c = (yi & 63) << 6;
  const d = ((yi + 1) & 63) << 6;
  return (NOISE[c + a] * (1 - fx) + NOISE[c + b] * fx) * (1 - fy) + (NOISE[d + a] * (1 - fx) + NOISE[d + b] * fx) * fy;
}

interface Gust {
  x: number;
  y: number;
  vx: number;
  vy: number;
  radius: number;
  life: number;
  age: number;
  force: number;
  seed: number;
}

// ----- the line ----------------------------------------------------------------

const LINE_POINTS = 71;

export class Rope {
  /** How far each point is below where the line is strung. */
  readonly sag = new Float64Array(LINE_POINTS);
  readonly speed = new Float64Array(LINE_POINTS);
  readonly load = new Float64Array(LINE_POINTS);
  readonly left = -36;
  readonly gap: number;
  /** A finger pulls it down here, by `y`. */
  tug: { x: number; y: number } | null = null;
  /** Added to every sheet's place, which is how the line is scrolled. */
  offset: number;
  thickness = 1.6;
  /** How much of the line's own movement the cloth goes along with. 0 leaves
   *  it to the cloth, 1 carries it stiffly. */
  carry = 0;
  /** How far its middle hangs down with nothing on it. A line is taut, the lip of a
   *  pocket is not. */
  slack = 0;
  /** The fastest point, and how fast the whole line is being moved. */
  liveliness = 0;
  moved = 0;
  private lastY: number;

  constructor(readonly width: number, public y: number) {
    this.gap = (width + 72) / (LINE_POINTS - 1);
    this.offset = width / 2;
    this.lastY = y;
  }

  /** The height of the line at `x`. */
  at(x: number): number {
    const q = clamp((x - this.left) / this.gap, 0, LINE_POINTS - 1.001);
    const i = q | 0;
    const f = q - i;
    return this.y + this.sag[i] * (1 - f) + this.sag[i + 1] * f;
  }

  /** How far point `i` hangs down by itself. */
  private own(i: number): number {
    const u = (2 * i) / (LINE_POINTS - 1) - 1;
    return this.slack * (1 - u * u);
  }

  /** How far the line is pulled away from how it hangs by itself, at `x`. */
  pulled(x: number): number {
    const i = clamp((x - this.left) / this.gap, 0, LINE_POINTS - 1);
    return this.at(x) - this.y - this.own(i);
  }

  /** Something lands on it, or leaves it, around `x`. */
  hit(x: number, half: number, speed: number) {
    for (let i = 1; i < LINE_POINTS - 1; i++) {
      const u = (this.left + i * this.gap - x) / half;
      if (Math.abs(u) < 1.6) this.speed[i] += speed * Math.exp(-u * u * 1.4);
    }
  }

  /** Is somewhere else at once, with nothing swinging. */
  jump(y: number) {
    this.y = this.lastY = y;
    for (let i = 0; i < LINE_POINTS; i++) this.sag[i] = this.own(i);
    this.speed.fill(0);
  }

  step(dt: number) {
    this.moved = (this.y - this.lastY) / dt;
    this.lastY = this.y;
    const { sag, speed, gap, load, tug } = this;
    const wave = 2 * (this.width + 72) * 5.6;
    const steps = Math.max(1, Math.ceil((dt * wave) / gap / 0.7));
    const h = dt / steps;
    const pull = (wave * wave) / gap / gap;
    const last = LINE_POINTS - 1;
    // What a line of this tension needs on it to hang down by its slack.
    const own = (8 * this.slack * wave * wave) / (gap * gap * last * last);
    const held = tug && Math.round(clamp((tug.x - this.left) / gap, 2, last - 2));
    for (let s = 0; s < steps; s++) {
      for (let i = 1; i < last; i++) {
        speed[i] +=
          (pull * (sag[i - 1] + sag[i + 1] - 2 * sag[i]) +
            load[i] +
            own -
            (2.2 + 0.0055 * Math.abs(speed[i])) * speed[i] +
            260 * (speed[i - 1] + speed[i + 1] - 2 * speed[i])) *
          h;
      }
      if (tug && held) for (let i = held - 1; i <= held + 1; i++) speed[i] = ((tug.y - sag[i]) * 0.175) / h;
      for (let i = 1; i < last; i++) sag[i] += speed[i] * h;
    }
    this.liveliness = 0;
    for (let i = 1; i < last; i++) this.liveliness = Math.max(this.liveliness, Math.abs(speed[i]));
    load.fill(0);
  }
}

// ----- the cloth ---------------------------------------------------------------

/** A grid of points that remember where they just were, which is their speed. */
export class Cloth {
  readonly columns: number;
  readonly rows: number;
  readonly stride: number;
  readonly count: number;
  readonly x: Float64Array;
  readonly y: Float64Array;
  readonly z: Float64Array;
  readonly px: Float64Array;
  readonly py: Float64Array;
  readonly pz: Float64Array;
  readonly ax: Float64Array;
  readonly ay: Float64Array;
  readonly az: Float64Array;
  /** Where each point is on the flat sheet, from the middle of its top edge. */
  readonly u: Float64Array;
  readonly v: Float64Array;
  scale = 1;
  /** Resistance to folding, to slanting and to being pushed together. */
  bend = 0.03;
  shear = 0.22;
  squash = 0.5;
  private turn = 0;
  private readonly packed: Float32Array;

  constructor(readonly width: number, readonly height: number, cell: number) {
    this.columns = Math.max(5, Math.round(width / cell));
    this.rows = Math.max(5, Math.round(height / cell));
    this.stride = this.columns + 1;
    this.count = this.stride * (this.rows + 1);
    const list = () => new Float64Array(this.count);
    [this.x, this.y, this.z] = [list(), list(), list()];
    [this.px, this.py, this.pz] = [list(), list(), list()];
    [this.ax, this.ay, this.az] = [list(), list(), list()];
    [this.u, this.v] = [list(), list()];
    for (let j = 0, k = 0; j <= this.rows; j++) {
      for (let i = 0; i <= this.columns; i++, k++) {
        this.u[k] = (i / this.columns - 0.5) * width;
        this.v[k] = (j / this.rows) * height;
      }
    }
    this.packed = new Float32Array(this.packedWidth * this.packedHeight * 4);
  }

  /** The points as a texture, with one more all around to draw smooth edges. */
  get packedWidth() {
    return this.columns + 3;
  }
  get packedHeight() {
    return this.rows + 3;
  }

  still() {
    this.px.set(this.x);
    this.py.set(this.y);
    this.pz.set(this.z);
  }

  step(h: number, keep: number) {
    const { x, y, z, px, py, pz, ax, ay, az, count } = this;
    const hh = h * h;
    for (let i = 0; i < count; i++) {
      const [x0, y0, z0] = [x[i], y[i], z[i]];
      x[i] = x0 + (x0 - px[i]) * keep + ax[i] * hh;
      y[i] = y0 + (y0 - py[i]) * keep + ay[i] * hh;
      z[i] = z0 + (z0 - pz[i]) * keep + az[i] * hh;
      px[i] = x0;
      py[i] = y0;
      pz[i] = z0;
    }
    this.solve();
  }

  /** Puts neighbours back at their distance. Rows are walked from the left and
   *  from the right in turn, so the cloth does not lean one way. */
  private solve() {
    const { x, y, z, columns, rows, count, stride } = this;
    const across = (this.width / columns) * this.scale;
    const down = (this.height / rows) * this.scale;
    const slant = Math.hypot(across, down);
    const push = this.squash * 0.5;
    const shear = this.shear * 0.5;
    const bend = this.bend * 2;
    const back = (this.turn ^= 1);

    const link = (a: number, b: number, length: number, whenLong: number, whenShort: number) => {
      const dx = x[b] - x[a];
      const dy = y[b] - y[a];
      const dz = z[b] - z[a];
      const d = Math.sqrt(dx * dx + dy * dy + dz * dz) + 1e-9;
      const e = d - length;
      const f = ((e > 0 ? whenLong : whenShort) * e) / d;
      x[a] += dx * f;
      y[a] += dy * f;
      z[a] += dz * f;
      x[b] -= dx * f;
      y[b] -= dy * f;
      z[b] -= dz * f;
    };
    const flatten = (k: number, a: number, b: number) => {
      const dx = (x[k] - 0.5 * (x[a] + x[b])) * bend;
      const dy = (y[k] - 0.5 * (y[a] + y[b])) * bend;
      const dz = (z[k] - 0.5 * (z[a] + z[b])) * bend;
      x[k] -= dx;
      y[k] -= dy;
      z[k] -= dz;
      x[a] += dx * 0.5;
      y[a] += dy * 0.5;
      z[a] += dz * 0.5;
      x[b] += dx * 0.5;
      y[b] += dy * 0.5;
      z[b] += dz * 0.5;
    };

    if (back) {
      for (let j = 0; j <= rows; j++) for (let k = j * stride + 1, end = k + columns - 1; k < end; k++) flatten(k, k - 1, k + 1);
      for (let j = 0; j < rows; j++) for (let k = j * stride, end = k + columns; k < end; k++) link(k, k + stride + 1, slant, shear, shear * 0.5);
      for (let j = 0; j <= rows; j++) for (let k = j * stride + columns - 1, end = j * stride; k >= end; k--) link(k, k + 1, across, 0.5, push);
    } else {
      for (let k = stride, end = count - stride; k < end; k++) flatten(k, k - stride, k + stride);
      for (let j = 0; j < rows; j++) for (let k = j * stride + 1, end = k + columns; k < end; k++) link(k, k + stride - 1, slant, shear, shear * 0.5);
      for (let j = 0; j <= rows; j++) for (let k = j * stride, end = k + columns; k < end; k++) link(k, k + 1, across, 0.5, push);
    }
    for (let k = 0, end = rows * stride; k < end; k++) link(k, k + stride, down, 0.5, push);
  }

  /** Neighbours take on some of each other's speed, which stops shivering. */
  calm(amount: number) {
    const { stride, count } = this;
    for (const [p, q] of [[this.x, this.px], [this.y, this.py], [this.z, this.pz]]) {
      for (let k = stride + 1; k < count - stride - 1; k++) {
        const own = p[k] - q[k];
        const around = 0.25 * (p[k - 1] - q[k - 1] + p[k + 1] - q[k + 1] + p[k - stride] - q[k - stride] + p[k + stride] - q[k + stride]);
        q[k] -= (around - own) * amount;
      }
    }
  }

  /** Nothing may be further from its point on `from` than the cloth is long. */
  reach(first: number, from: (i: number) => number, length: (i: number, from: number) => number) {
    const { x, y, z, count } = this;
    for (let i = first; i < count; i++) {
      const a = from(i);
      const dx = x[i] - x[a];
      const dy = y[i] - y[a];
      const dz = z[i] - z[a];
      const d2 = dx * dx + dy * dy + dz * dz;
      const most = length(i, a) * this.scale * 1.003;
      if (d2 <= most * most) continue;
      const e = 1 - most / Math.sqrt(d2);
      x[i] -= dx * e;
      y[i] -= dy * e;
      z[i] -= dz * e;
    }
  }

  pack(): Float32Array {
    const { x, y, z, stride, columns, rows, packed, packedWidth: w, packedHeight: h } = this;
    for (let j = 0; j <= rows; j++) {
      for (let i = 0, k = j * stride, o = ((j + 1) * w + 1) * 4; i <= columns; i++, k++, o += 4) {
        packed[o] = x[k];
        packed[o + 1] = y[k];
        packed[o + 2] = z[k];
      }
    }
    // The ones around it carry on in the direction of the last two.
    const beyond = (o: number, a: number, b: number) => {
      for (let c = 0; c < 3; c++) packed[o * 4 + c] = 2 * packed[a * 4 + c] - packed[b * 4 + c];
    };
    for (let j = 1; j < h - 1; j++) {
      beyond(j * w, j * w + 1, j * w + 2);
      beyond(j * w + w - 1, j * w + w - 2, j * w + w - 3);
    }
    for (let i = 0; i < w; i++) {
      beyond(i, i + w, i + 2 * w);
      beyond((h - 1) * w + i, (h - 2) * w + i, (h - 3) * w + i);
    }
    return packed;
  }
}

// ----- a thing on the line -----------------------------------------------------

/** Pictures in a grid that play one after the other in a part of a sheet. */
export interface Film {
  texture: Texture;
  frames: number;
  columns: number;
  rows: number;
  perSecond: number;
  /** Frames it rests on the last one before it starts again. */
  rest: number;
  /** Where on the sheet: x, y, width, height, each from 0 to 1. */
  place: readonly [number, number, number, number];
  /** So that several do not run in step. */
  phase: number;
}

/** What a sheet shows, at its natural size. */
export interface Thing {
  width: number;
  height: number;
  front: Texture;
  film?: Film;
  /** Without hems. For a piece of the screen that has just been taken off it. */
  bare?: boolean;
  /** The colour of its cloth, and how far down its letters begin, from 0 to 1. For
   *  one that can be shown without them: see `Sheet.hushed`. */
  plain?: { colour: Colour; from: number };
}

export type SheetState =
  /** On the line. */
  | "hangs"
  /** On its way down to the line. */
  | "falls"
  /** In the hand, by one point. */
  | "held"
  /** Thrown, and off the page before long. */
  | "flies"
  /** Let go of, and falling off the page. */
  | "drops"
  | "gone";

/** How a sheet that stands resists bending. It is paper until somebody takes it. */
const PAPER = { bend: 0.16, shear: 0.42 };
const SILK = { bend: 0.03, shear: 0.22 };
const STIFF = 0.012;
/** What pulls a standing sheet up. */
const LIFT = 1500;

let sheets = 0;

export class Sheet {
  readonly id = ++sheets;
  readonly cloth: Cloth;
  state: SheetState = "hangs";
  /** Its place along the line, before the line's `offset`. */
  readonly along = new Spring(0, 150, 21);
  readonly scale = new Spring(1, 130, 20);
  /** 0 as it is, 1 faded into the wall. */
  readonly dim = new Spring(0, 120, 20);
  /** The middle of its top edge, and how fast that moves. */
  middle = 0;
  middleSpeed = 0;
  /** It stands in a pocket: its bottom edge is held, below the lip, and the rest
   *  of it goes up. */
  stands = false;
  /** For one that stands: how far below the lip its bottom edge is, and how far
   *  it leans to the right, in radians. */
  readonly deep = new Spring(40, 150, 19);
  readonly lean = new Spring(0, 130, 17);
  /** How much one that stands pulls the lip down. */
  weight = 0;
  /** 1 without its letters. What stands beside another is cut off, and large
   *  letters that are cut off only make noise. */
  hushed = 0;
  /** On its way off the page. */
  leaving = false;
  dead = false;
  age = 0;
  asleep = false;
  /** Called once, when it has come down to the line. */
  onLanded?: () => void;

  /** Where the hand is, and where it is going. */
  hand = { x: 0, y: 0, z: 0 };
  aim = { x: 0, y: 0 };
  /** From the pointer to the point that was taken. */
  grip = { x: 0, y: 0 };
  speed = { x: 0, y: 0 };

  // For the renderer.
  points: WebGLTexture | null = null;
  changed = true;

  /** How far it is off the wall. */
  z: number;
  /** Added to its place along the line, for one that was let go of elsewhere. */
  readonly aside = new Spring(0, 190, 22);

  private readonly phase: number;
  private quiet = 0;
  private sinceState = 0;
  private owed = 0;
  private fallsFrom = 0;
  private tilt = 0.16;
  private pinned = 0;
  /** The corner that is last to leave the line, and for how long it holds. */
  private peg = 0;
  private pegged = 0;
  private pegX = 0;
  private fromPin: Float64Array | null = null;
  /** Where the line had it in the last frame. */
  private lastMiddle = 0;
  private lastFoot = 0;
  private lastLean = 0;
  private readonly lastTop: Float64Array;

  constructor(readonly thing: Thing, public rope: Rope | null, cell = 11) {
    this.cloth = new Cloth(thing.width, thing.height, cell);
    this.phase = (this.id * 7.31) % 60;
    this.z = LINE_Z + (this.id % 3) * 1.6;
    this.lastTop = new Float64Array(this.cloth.stride);
  }

  get halfWidth() {
    return (this.thing.width * this.scale.x) / 2;
  }
  get tall() {
    return this.thing.height * this.scale.x;
  }

  private home(): number {
    return this.along.x + (this.rope?.offset ?? 0) + this.aside.x;
  }

  /** The first point of the edge that is held. */
  private get root(): number {
    return this.stands ? this.cloth.rows * this.cloth.stride : 0;
  }

  /** How high the held edge of a standing sheet is, in its middle. */
  private foot(): number {
    const { rope } = this;
    return (rope?.y ?? 0) + (rope?.slack ?? 0) + (rope?.pulled(this.middle) ?? 0) * 0.6 + this.deep.x;
  }

  /** Where point `i` is with nothing going on. `held` is where its edge is held. */
  private rest(i: number, held: number | null): [x: number, y: number] {
    const { cloth: c } = this;
    const u = c.u[i] * c.scale;
    if (!this.stands) {
      const x = this.middle + u;
      return [x, (held ?? this.rope?.at(x) ?? 0) + c.v[i] * c.scale];
    }
    const w = (c.v[i] - c.height) * c.scale;
    const cos = Math.cos(this.lean.x);
    const sin = Math.sin(this.lean.x);
    return [this.middle + u * cos - w * sin, (held ?? this.foot()) + u * sin + w * cos];
  }

  /** Is held by its edge, and by nothing else. */
  private get isHeld(): boolean {
    return this.state === "hangs" || this.state === "falls";
  }

  private start(along: number) {
    this.along.jump(along);
    this.middle = this.lastMiddle = this.home();
    this.middleSpeed = 0;
    this.lastFoot = this.foot();
    this.lastLean = this.lean.x;
    this.weave();
    this.cloth.scale = this.scale.x;
    this.wake();
    this.changed = true;
  }

  /** Hangs still at once. `folded` below 1 starts it gathered up at the line,
   *  from where it lets itself down. */
  hang(along: number, folded = 1) {
    this.start(along);
    this.state = "hangs";
    const { cloth: c } = this;
    for (let i = 0; i < c.count; i++) {
      [c.x[i], c.y[i]] = this.rest(i, null);
      c.y[i] -= c.v[i] * c.scale * (1 - folded);
      c.z[i] = this.z - (folded < 1 ? 5 + 2.5 * Math.sin(c.v[i] * 0.13 + c.u[i] * 0.02) : 0);
    }
    this.still();
  }

  /** Comes down from above the page. */
  fall(along: number) {
    this.start(along);
    this.enter("falls");
    this.tilt = this.id % 2 ? 0.16 : -0.16;
    this.fallsFrom = -(this.stands ? 0 : this.tall) - 60;
    const { cloth: c } = this;
    for (let i = 0; i < c.count; i++) {
      [c.x[i], c.y[i]] = this.rest(i, this.fallsFrom);
      c.z[i] = this.z;
    }
    this.still();
  }

  /** Lies flat on the page at `left`, `top`, with nothing holding it. */
  lay(left: number, top: number, z = 3) {
    this.start(left + this.halfWidth);
    const { cloth: c } = this;
    for (let i = 0; i < c.count; i++) {
      c.x[i] = this.middle + c.u[i] * c.scale;
      c.y[i] = top + c.v[i] * c.scale;
      c.z[i] = z;
    }
    this.still();
  }

  /** Where it has just been put is where it was all along. */
  private still() {
    this.cloth.still();
    this.lastTop.set(this.cloth.y.subarray(0, this.cloth.stride));
  }

  /** The point nearest to `x`, `y`, or -1 if that is not on the sheet. */
  near(x: number, y: number): number {
    const { cloth: c } = this;
    let best = Infinity;
    let at = -1;
    for (let i = 0; i < c.count; i++) {
      const dx = c.x[i] - x;
      const dy = c.y[i] - y;
      const d = dx * dx + dy * dy - c.z[i] * 0.3;
      if (d < best) {
        best = d;
        at = i;
      }
    }
    const most = 18 + 10 * this.scale.x;
    return best < most * most ? at : -1;
  }

  /** Taken by the point `at` with the pointer at `x`, `y`. */
  hold(at: number, x: number, y: number) {
    const { cloth: c } = this;
    this.pinned = at;
    this.fromPin ??= new Float64Array(c.count);
    for (let i = 0; i < c.count; i++) this.fromPin[i] = Math.hypot(c.u[i] - c.u[at], c.v[i] - c.v[at]);
    this.hand = { x: c.x[at], y: c.y[at], z: c.z[at] };
    this.aim = { x: c.x[at], y: c.y[at] };
    this.grip = { x: c.x[at] - x, y: c.y[at] - y };
    this.enter("held");
  }

  carry(x: number, y: number) {
    this.aim = { x: x + this.grip.x, y: y + this.grip.y };
    this.wake();
  }

  /** Thrown. Whoever was holding it lets go of the page with it. */
  fly(vx: number, vy: number) {
    this.speed = { x: vx, y: vy };
    this.enter("flies");
  }

  /** Lets go of the line. With `peg` seconds one of its corners stays on a
   *  little longer than the rest, so it swings open and falls turning. */
  drop(peg = 0) {
    this.peg = this.id % 2 ? this.cloth.columns : 0;
    this.pegged = peg;
    this.pegX = this.cloth.x[this.peg];
    this.enter("drops");
  }

  /** Back on the line, from the hand. One that stood falls back into its pocket
   *  from where it was let go. */
  release() {
    if (!this.stands) {
      this.enter("hangs");
      return;
    }
    const { cloth: c, root } = this;
    const half = root + (c.columns >> 1);
    this.aside.x += c.x[half] - this.middle;
    this.aside.v = 0;
    this.middle = this.lastMiddle = this.home();
    this.fallsFrom = this.lastFoot = c.y[half];
    this.tilt = 0;
    this.enter(this.fallsFrom < this.foot() - 4 ? "falls" : "hangs");
  }

  private enter(state: SheetState) {
    this.state = state;
    this.sinceState = 0;
    this.weave();
    this.wake();
  }

  private weave() {
    Object.assign(this.cloth, this.stands && this.isHeld ? PAPER : SILK);
  }

  wake() {
    this.asleep = false;
    this.quiet = 0;
  }

  step(dt: number, world: Cloths) {
    const { cloth: c, rope } = this;
    this.age += dt;
    this.along.step(dt);
    this.aside.step(dt);
    this.deep.step(dt);
    this.lean.step(dt);
    this.dim.step(dt);
    const middle = this.home();
    this.middleSpeed = (middle - this.middle) / dt;
    this.middle = middle;
    this.scale.step(dt);
    this.resize();

    if (Math.abs(this.middleSpeed) > 26 || Math.abs(rope?.moved ?? 0) > 2 || (rope?.liveliness ?? 0) > 60 || world.gusty) this.wake();
    else if (Math.abs(this.middleSpeed) > 0.6 || (rope?.liveliness ?? 0) > 7) this.asleep = false;
    if (this.stands && !(this.deep.still() && this.lean.still(0.0005))) this.wake();

    if (rope && this.state === "hangs") {
      const weight = this.stands ? this.weight : 8200 * clamp(this.scale.x * 1.1, 0.25, 1);
      for (let i = 0; i < LINE_POINTS; i++) {
        if (Math.abs(rope.left + i * rope.gap - this.middle) < this.halfWidth) rope.load[i] += weight;
      }
    }
    if (this.asleep) return;

    this.changed = true;
    this.sinceState += dt;
    this.owed += dt;
    const steps = Math.min(8, Math.floor(this.owed / STEP + 1e-6));
    this.owed -= steps * STEP;
    if (this.owed > STEP) this.owed = 0;

    // How whatever holds it moves in this frame.
    let top: number | null = null;
    if (this.state === "falls" && rope) {
      const y = this.fallsFrom + 500 * this.sinceState + 1650 * this.sinceState * this.sinceState;
      if (y >= (this.stands ? this.foot() : rope.at(this.middle)) - 2) {
        rope.hit(this.middle, this.halfWidth, 520 + 300 * Math.min(1, c.scale));
        // Into the pocket a little too far, and up again.
        this.deep.v += 420;
        this.enter("hangs");
        this.onLanded?.();
      } else top = y;
    }
    if (this.state === "held") {
      const near = 1 - Math.exp(-dt * 45);
      this.hand.x += (this.aim.x - this.hand.x) * near;
      this.hand.y += (this.aim.y - this.hand.y) * near;
      this.hand.z += (this.z + 46 - this.hand.z) * (1 - Math.exp(-dt * 14));
    }
    if (this.state === "flies") {
      this.speed.y += Math.sign(this.speed.y || -1) * 5200 * dt;
      this.hand.x += this.speed.x * dt;
      this.hand.y += this.speed.y * dt;
      this.hand.z += (120 - this.hand.z) * (1 - Math.exp(-dt * 7));
    }
    if (this.isHeld) {
      if (this.stands) this.goUpright(top);
      else this.goAlong(top);
    }

    for (let s = 0; s < steps; s++) {
      // The air changes slowly enough to be asked every other step.
      if (s % 2 === 0) this.blow(world);
      c.step(STEP, 0.9985);
      if (this.isHeld) this.pin(top);
      if (this.state === "held" || this.state === "flies") this.pinToHand();
      if (this.state === "drops" && this.sinceState < this.pegged) this.pinToPeg();
      this.wall();
      if (this.state === "hangs" || (this.stands && this.isHeld)) this.settle(top);
    }
    c.calm(this.state === "flies" ? 0.22 : 0.3);
    if (!Number.isFinite(c.x[c.count - 1] + c.x[0] + c.y[c.count >> 1] + c.z[c.stride])) this.hang(this.along.x);
    this.finish(dt, world);
  }

  /** Grows or shrinks stiffly around the middle of its top edge. */
  private resize() {
    const { cloth: c } = this;
    if (Math.abs(c.scale - this.scale.x) < 1e-5) return;
    this.wake();
    if (this.state === "hangs") {
      const r = this.scale.x / c.scale;
      const { root } = this;
      for (let i = 0; i < c.count; i++) {
        const top = c.y[root + (i % c.stride)];
        if (i < root || i >= root + c.stride) {
          c.y[i] = top + (c.y[i] - top) * r;
          c.py[i] = top + (c.py[i] - top) * r;
        }
        c.x[i] = this.middle + (c.x[i] - this.middle) * r;
        c.px[i] = this.middle + (c.px[i] - this.middle) * r;
        c.z[i] = this.z + (c.z[i] - this.z) * r;
        c.pz[i] = this.z + (c.pz[i] - this.z) * r;
      }
    }
    c.scale = this.scale.x;
  }

  /** When the line moves, the cloth under it goes most of the way at once. The
   *  rest is what makes it swing. */
  private goAlong(top: number | null) {
    const { cloth: c, rope } = this;
    const falls = this.state === "falls";
    const mx = this.middle - this.lastMiddle;
    this.lastMiddle = this.middle;
    const carry = rope?.carry || 0;
    for (let i = 0; i <= c.columns; i++) {
      const y = top ?? rope?.at(this.middle + c.u[i] * c.scale) ?? 0;
      const my = y - this.lastTop[i];
      this.lastTop[i] = y;
      const qx = mx * (carry || (falls ? 0.96 : 0.84));
      const qy = my * (carry || (falls ? 0.9 : Math.abs(my) > 3 ? 0.86 : 0.35));
      for (let j = 1, o = c.stride + i; j <= c.rows; j++, o += c.stride) {
        c.x[o] += qx;
        c.px[o] += qx;
        c.y[o] += qy;
        c.py[o] += qy;
      }
    }
  }

  /** The same for one that stands: it goes nearly all the way with its edge, and
   *  its top comes after. */
  private goUpright(held: number | null) {
    const { cloth: c, root } = this;
    const foot = held ?? this.foot();
    const mx = (this.middle - this.lastMiddle) * 0.93;
    const my = (foot - this.lastFoot) * 0.93;
    const turn = (this.lean.x - this.lastLean) * 0.9;
    for (let i = 0; i < c.count; i++) {
      if (i >= root) continue;
      const qx = mx - (c.y[i] - this.lastFoot) * turn;
      const qy = my + (c.x[i] - this.lastMiddle) * turn;
      c.x[i] += qx;
      c.px[i] += qx;
      c.y[i] += qy;
      c.py[i] += qy;
    }
    this.lastMiddle = this.middle;
    this.lastFoot = foot;
    this.lastLean = this.lean.x;
  }

  private blow(world: Cloths) {
    const { cloth: c } = this;
    const { x, y, z, px, py, pz, stride, columns, rows } = c;
    const t = world.time;
    const upright = this.stands && this.isHeld;
    const thick = upright ? 0.55 : this.state === "falls" ? 0.12 : this.state === "drops" ? 0.5 : 1;
    const gx = upright ? Math.sin(this.lean.x) * LIFT : 0;
    const gy = upright ? -Math.cos(this.lean.x) * LIFT : GRAVITY;
    for (let j = 0, i = 0; j <= rows; j++) {
      for (let q = 0; q <= columns; q++, i++) {
        const l = q ? i - 1 : i;
        const r = q < columns ? i + 1 : i;
        const u = j ? i - stride : i;
        const d = j < rows ? i + stride : i;
        const [ax, ay, az] = [x[r] - x[l], y[r] - y[l], z[r] - z[l]];
        const [bx, by, bz] = [x[d] - x[u], y[d] - y[u], z[d] - z[u]];
        let nx = ay * bz - az * by;
        let ny = az * bx - ax * bz;
        let nz = ax * by - ay * bx;
        const il = 1 / (Math.sqrt(nx * nx + ny * ny + nz * nz) + 1e-6);
        nx *= il;
        ny *= il;
        nz *= il;
        const vx = (x[i] - px[i]) / STEP;
        const vy = (y[i] - py[i]) / STEP;
        const vz = (z[i] - pz[i]) / STEP;
        let wx = 0;
        let wy = 0;
        let wz = 26 * air(x[i] / 210 + t * 0.33 + this.phase, y[i] / 260 - t * 0.21);
        for (const gust of world.gusts) {
          const ex = x[i] - gust.x;
          const ey = y[i] - gust.y;
          const f = gust.force * Math.exp(-(ex * ex + ey * ey) / (gust.radius * gust.radius));
          if (f < 0.004) continue;
          wx += gust.vx * f;
          wy += gust.vy * f;
          wz += Math.hypot(gust.vx, gust.vy) * f * (0.12 + 0.9 * air(x[i] / 88 + gust.seed, y[i] / 120 - t * 5));
        }
        // Air pushes a sheet from the front, hardly along it.
        const across = (wx - vx) * nx + (wy - vy) * ny + (wz - vz) * nz;
        const f = across * Math.min(26, 0.0052 * Math.abs(across) + 2.1) * thick;
        c.ax[i] = f * nx + (wx - vx) * 0.35 + gx;
        c.ay[i] = f * ny + gy - vy * 0.12;
        c.az[i] = f * nz - vz * 0.6;
      }
    }
  }

  /** The top edge is on the line, or on its way down to it. */
  private pin(top: number | null) {
    const { cloth: c, rope, root } = this;
    if (this.stands) {
      for (let i = root; i < c.count; i++) {
        const [x, y] = this.rest(i, top);
        c.x[i] = c.px[i] = x;
        c.y[i] = c.py[i] = y;
        c.z[i] = c.pz[i] = this.z;
      }
      c.reach(0, (i) => root + (i % c.stride), (i) => c.height - c.v[i]);
      return;
    }
    for (let i = 0; i <= c.columns; i++) {
      const x = this.middle + c.u[i] * c.scale;
      const y = top === null ? (rope?.at(x) ?? 0) : top + c.u[i] * c.scale * this.tilt * (1 - clamp(this.sinceState / 0.36));
      c.x[i] = c.px[i] = x;
      c.y[i] = c.py[i] = y;
      c.z[i] = c.pz[i] = this.z;
    }
    c.reach(c.stride, (i) => i % c.stride, (i) => c.v[i]);
  }

  private pinToHand() {
    const { cloth: c, hand, pinned } = this;
    const fromPin = this.fromPin!;
    const flies = this.state === "flies";
    const k = c.scale;
    for (let i = 0; i < c.count; i++) {
      const length = fromPin[i] * k;
      if (!flies && length < 34 * k) {
        const w = (1 - length / (34 * k)) * 0.5;
        c.x[i] += (hand.x + (c.u[i] - c.u[pinned]) * k - c.x[i]) * w;
        c.y[i] += (hand.y + (c.v[i] - c.v[pinned]) * k - c.y[i]) * w;
        c.z[i] += (hand.z - c.z[i]) * w;
      }
      const dx = c.x[i] - hand.x;
      const dy = c.y[i] - hand.y;
      const dz = c.z[i] - hand.z;
      const d = Math.sqrt(dx * dx + dy * dy + dz * dz);
      if (d <= length || (!flies && length >= 40 * k)) continue;
      const e = (length / (d + 1e-9) - 1) * (length < 12 ? 1 : 0.7);
      c.x[i] += dx * e;
      c.y[i] += dy * e;
      c.z[i] += dz * e;
    }
  }

  private wall() {
    const { cloth: c } = this;
    for (let i = 0; i < c.count; i++) {
      if (c.z[i] >= 3) continue;
      c.z[i] = c.pz[i] = 3;
      c.px[i] += (c.x[i] - c.px[i]) * 0.1;
      c.py[i] += (c.y[i] - c.py[i]) * 0.1;
    }
  }

  private pinToPeg() {
    const { cloth: c, peg } = this;
    c.x[peg] = c.px[peg] = this.pegX;
    c.y[peg] = c.py[peg] = this.rope?.at(c.x[peg]) ?? c.y[peg];
    c.z[peg] = c.pz[peg] = this.z;
  }

  /** With nothing going on it comes to rest flat, so that it can be read. Paper
   *  wants to be flat all the time. */
  private settle(held: number | null) {
    const { cloth: c, root } = this;
    const a = 0.012 * smooth(0.1, 0.9, this.quiet) + (this.stands ? STIFF : 0);
    if (a <= 0) return;
    const b = a * 2.4;
    for (let i = 0; i < c.count; i++) {
      if (i >= root && i < root + c.stride) continue;
      const [x, y] = this.rest(i, held);
      c.x[i] += (x - c.x[i]) * a;
      c.y[i] += (y - c.y[i]) * a;
      c.z[i] += (this.z - c.z[i]) * a * 0.8;
      c.px[i] += (c.x[i] - c.px[i]) * b;
      c.py[i] += (c.y[i] - c.py[i]) * b;
      c.pz[i] += (c.z[i] - c.pz[i]) * b;
    }
  }

  private finish(dt: number, world: Cloths) {
    const { cloth: c } = this;
    if (this.state === "hangs") {
      this.quiet += dt;
      if (this.quiet > 2.4 && !world.touched) {
        let far = 0;
        for (let i = 0; i < c.count; i += 3) far = Math.max(far, Math.abs(c.x[i] - c.px[i]) + Math.abs(c.y[i] - c.py[i]) + Math.abs(c.z[i] - c.pz[i]));
        // Two that touch keep correcting each other by a few thousandths of a pixel for ever.
        if (far < 0.015) this.asleep = true;
      }
      return;
    }
    if (this.state !== "drops" && this.state !== "flies") return;
    const [top, bottom] = this.extent();
    if (top > world.height + 30 || bottom < -30 || this.sinceState > 1.6) this.state = "gone";
  }

  /** The highest and the lowest it reaches. */
  extent(): [top: number, bottom: number] {
    const { y, count } = this.cloth;
    let top = Infinity;
    let bottom = -Infinity;
    for (let i = 0; i < count; i += 3) {
      top = Math.min(top, y[i]);
      bottom = Math.max(bottom, y[i]);
    }
    return [top, bottom];
  }
}

// ----- all of it ---------------------------------------------------------------

type Colour = readonly [number, number, number];

export interface Palette {
  line: Colour;
  /** What a shadow is made of, and how much of it there is. */
  shadow: Colour;
  shade: number;
  /** The wall, which shines back onto the cloth. */
  field: Colour;
}

/** The front of a pocket whose lip is a rope. */
export interface Pocket {
  lip: Rope;
  front: Colour;
  /** The seam along the lip. */
  seam: Colour;
}

/** The two fronts there are: a yellow one, and the one in the dark. */
export const YELLOW_FRONT = { front: [1, 0.824, 0.122], seam: [0.533, 0.408, 0.063] } as const;
export const DARK_FRONT = { front: [0.114, 0.094, 0.067], seam: [0.682, 0.533, 0.216] } as const;

export const DAY: Palette = { line: [0.102, 0.071, 0.035], shadow: [0.42, 0.2, 0], shade: 0.42, field: [1, 0.824, 0.122] };
export const NIGHT: Palette = { line: [1, 0.824, 0.122], shadow: [0, 0, 0], shade: 0.62, field: [0.082, 0.067, 0.047] };

/** The cloth and how it moves. Who draws it is up to `World`, or to `FlatWorld`
 *  (flat.ts) where there is no graphics card to ask. */
export abstract class Cloths {
  readonly ropes: Rope[] = [];
  sheets: Sheet[] = [];
  /** What stands is behind it. */
  pocket: Pocket | null = null;
  gusts: Gust[] = [];
  time = 0;
  /** Somebody has a hand in it, so nothing goes to sleep. */
  touched = false;

  constructor(readonly canvas: HTMLCanvasElement, public width: number, public height: number, public palette: Palette) {}

  /** What a sheet is to show. */
  abstract texture(source: HTMLCanvasElement): Texture;
  abstract forget(texture: Texture): void;
  abstract draw(density: number): void;
  /** A sheet is not there any more. */
  protected release(_sheet: Sheet) {}

  /** Something is still moving, so another frame is needed. */
  get busy(): boolean {
    return (
      this.gusty ||
      this.touched ||
      this.sheets.some((s) => !s.asleep || s.thing.film || !s.dim.still(0.002)) ||
      [...this.ropes, this.pocket?.lip].some((r) => r && (r.liveliness > 0.6 || Math.abs(r.moved) > 0.5))
    );
  }

  get gusty(): boolean {
    return this.gusts.length > 0;
  }

  gust(x: number, y: number, vx: number, vy: number, radius = 200, life = 0.5) {
    this.gusts.push({ x, y, vx, vy, radius, life, age: 0, force: 1, seed: this.gusts.length * 9 + this.time * 3 });
  }

  step(dt: number) {
    this.time += dt;
    for (const gust of this.gusts) {
      gust.age += dt;
      gust.force = Math.pow(Math.max(0, 1 - gust.age / gust.life), 1.6);
      gust.x += gust.vx * dt * 0.5;
      gust.y += gust.vy * dt * 0.5;
    }
    this.gusts = this.gusts.filter((gust) => gust.age < gust.life);
    for (const sheet of this.sheets) sheet.step(dt, this);
    for (const rope of this.ropes) rope.step(dt);
    this.pocket?.lip.step(dt);
    this.sweep();
  }

  /** Takes away what is off the page. */
  sweep() {
    this.sheets = this.sheets.filter((sheet) => {
      if (sheet.state !== "gone" && !sheet.dead) return true;
      this.release(sheet);
      return false;
    });
  }

  private inView(sheet: Sheet): boolean {
    if (sheet.state !== "hangs") return true;
    const { cloth: c, halfWidth, middle } = sheet;
    return middle > -halfWidth - 90 && middle < this.width + halfWidth + 90 && c.y[0] < this.height + 60 && c.y[c.count - 1] > -40;
  }

  /** What there is to draw. What is in the hand is in front, then what hangs nearest
   *  to the middle, and it comes last. */
  protected seen(): Sheet[] {
    const rank = (s: Sheet) => (s.state !== "hangs" ? 1e6 : 0) - (s.leaving ? 1e5 : 0) - Math.abs(s.middle - this.width / 2);
    return this.sheets.filter((sheet) => this.inView(sheet)).sort((a, b) => rank(a) - rank(b));
  }
}

export class World extends Cloths {
  readonly gl: Gl;
  private readonly draws: Shaders;
  private readonly soft: [Target, Target];
  private readonly nothing: Target;
  private readonly line: Mesh;
  private readonly lineData = new Float32Array(LINE_POINTS * 2 * 4);
  private readonly grids = new Map<string, Mesh>();

  constructor(canvas: HTMLCanvasElement, width: number, height: number, palette: Palette) {
    super(canvas, width, height, palette);
    this.gl = new Gl(canvas);
    this.draws = shaders(this.gl);
    // Shadows are soft, so they need few pixels, but square ones: with others the
    // blur skips some, and the edge of a shadow turns into stairs.
    const part = Math.min(2 / 3, 640 / Math.max(width, height));
    const soft = () => this.gl.target(Math.max(16, Math.round(width * part)), Math.max(16, Math.round(height * part)), { mip: true });
    this.soft = [soft(), soft()];
    this.nothing = this.gl.target(4, 4);
    const index = new Uint16Array((LINE_POINTS - 1) * 6);
    for (let i = 0; i < LINE_POINTS - 1; i++) index.set([i * 2, i * 2 + 1, i * 2 + 2, i * 2 + 1, i * 2 + 3, i * 2 + 2], i * 6);
    this.line = this.gl.mesh({ aLine: [4, this.lineData, this.gl.gl.DYNAMIC_DRAW] }, index, this.draws.line);
  }

  texture(source: HTMLCanvasElement): Texture {
    return this.gl.texture(source);
  }

  forget(texture: Texture) {
    this.gl.gl.deleteTexture(texture.tex);
  }

  protected release(sheet: Sheet) {
    if (sheet.points) this.gl.gl.deleteTexture(sheet.points);
    sheet.points = null;
  }

  private upload(sheet: Sheet) {
    if (sheet.points && !sheet.changed) return;
    const { gl } = this.gl;
    const { cloth: c } = sheet;
    if (!sheet.points) {
      sheet.points = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, sheet.points);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA32F, c.packedWidth, c.packedHeight, 0, gl.RGBA, gl.FLOAT, null);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
    }
    gl.bindTexture(gl.TEXTURE_2D, sheet.points);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, c.packedWidth, c.packedHeight, gl.RGBA, gl.FLOAT, c.pack());
    sheet.changed = false;
  }

  /** A mesh for the cloth's grid, `fine` times finer than its points. */
  private grid(cloth: Cloth, fine: number): Mesh {
    const key = `${cloth.columns} ${cloth.rows} ${fine}`;
    const known = this.grids.get(key);
    if (known) return known;
    const w = cloth.columns * fine;
    const h = cloth.rows * fine;
    const at = new Float32Array((w + 1) * (h + 1) * 2);
    const index = new Uint32Array(w * h * 6);
    let o = 0;
    for (let j = 0; j <= h; j++) {
      for (let i = 0; i <= w; i++) {
        at[o++] = i / fine;
        at[o++] = j / fine;
      }
    }
    o = 0;
    for (let j = 0; j < h; j++) {
      for (let i = 0; i < w; i++) {
        const k = j * (w + 1) + i;
        index.set([k, k + 1, k + w + 1, k + 1, k + w + 2, k + w + 1], o);
        o += 6;
      }
    }
    const mesh = this.gl.mesh({ a: [2, at] }, index, this.draws.sheet);
    this.grids.set(key, mesh);
    return mesh;
  }

  draw(density: number) {
    const { gl: g, draws, soft, palette, width, height } = this;
    const { gl } = g;
    g.resize(width, height, density);
    g.time = this.time;
    const seen = this.seen();
    for (const sheet of seen) this.upload(sheet);
    const view = this.view();
    // What stands in a pocket overlaps, so the one in front throws its shadow on
    // the others too.
    const front = this.pocket ? seen.splice(-1) : [];
    this.shadows(seen);
    g.into(null);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    const drawAll = (some: Sheet[]) => {
      g.blend("over");
      draws.wall.use({ uFrom: soft[0], uTint: palette.shadow, uAmount: palette.shade });
      g.fill();
      if (some === seen) for (const rope of this.ropes) this.drawLine(rope, view);
      gl.enable(gl.DEPTH_TEST);
      gl.depthFunc(gl.LEQUAL);
      for (const sheet of some) {
        gl.clear(gl.DEPTH_BUFFER_BIT);
        this.drawSheet(sheet, view);
      }
      gl.disable(gl.DEPTH_TEST);
    };
    drawAll(seen);
    if (front.length) {
      this.shadows(front);
      g.into(null);
      drawAll(front);
    }
    if (this.pocket) this.drawPocket(this.pocket);
  }

  /** The front of the pocket, and the dark right behind its lip. */
  private drawPocket({ lip, front, seam }: Pocket) {
    const { lineData: data, draws, palette, width, height } = this;
    const { gl } = this.gl;
    const strip = (over: number, under: number) => {
      for (let i = 0, along = 0; i < LINE_POINTS; i++) {
        const x = lip.left + i * lip.gap;
        const y = lip.y + lip.sag[i];
        if (i) along += Math.hypot(lip.gap, lip.sag[i] - lip.sag[i - 1]);
        data.set([x, y - over, -over, along, x, y + under, under, along], i * 8);
      }
      this.line.update("aLine", data);
    };
    this.gl.blend("over");
    strip(DARK_BEHIND, 2);
    draws.behind.use({ uPage: [width, height], uTint: palette.shadow, uAmount: palette.shade * 0.95 });
    this.line.draw();
    strip(1, Math.max(1, height - lip.y + 60));
    draws.front.use({ uPage: [width, height], uFront: front, uSeam: seam });
    this.line.draw();
    gl.disable(gl.DEPTH_TEST);
  }

  /** Cloth throws two shadows: a close one that is sharper, and a far one. */
  private shadows(seen: Sheet[]) {
    const { gl: g, draws, soft, width, height } = this;
    const { gl } = g;
    gl.disable(gl.DEPTH_TEST);
    g.into(soft[0]);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.enable(gl.BLEND);
    gl.blendEquation(gl.MAX);
    for (const sheet of seen) {
      const { cloth: c } = sheet;
      draws.cast.use({ uPoints: { tex: sheet.points!, width: 0, height: 0 }, uGrid: [c.columns, c.rows], uAmount: 1 - sheet.dim.x });
      this.grid(c, 1).draw();
    }
    g.blend("over");
    g.blend(null);
    soft[0].mip();
    g.into(soft[1]);
    draws.blur.use({ uFrom: soft[0], uAlong: [1 / width, 0], uSigma: [7, 26] });
    g.fill();
    soft[1].mip();
    g.into(soft[0]);
    draws.blur.use({ uFrom: soft[1], uAlong: [0, 1 / height], uSigma: [7, 26] });
    g.fill();
  }

  private drawLine(rope: Rope, view: Float32Array) {
    if (rope.y < -60 || rope.y > this.height + 60) return;
    const { lineData: data, draws, palette } = this;
    for (let i = 0; i < LINE_POINTS; i++) {
      const x = rope.left + i * rope.gap;
      const y = rope.y + rope.sag[i] + 3;
      const slope = (rope.sag[Math.min(LINE_POINTS - 1, i + 1)] - rope.sag[Math.max(0, i - 1)]) / (2 * rope.gap);
      data.set([x, y, -1, slope, x, y, 1, slope], i * 8);
    }
    this.line.update("aLine", data);
    draws.line.use({ uView: view, uHalf: 2.4, uShift: [SHADOW_X, SHADOW_Y], uColour: palette.shadow, uAmount: palette.shade * 0.55 });
    this.line.draw();
    draws.line.use({ uView: view, uHalf: rope.thickness, uShift: [0, 0], uColour: palette.line, uAmount: 1 });
    this.line.draw();
  }

  private drawSheet(sheet: Sheet, view: Float32Array) {
    const { cloth: c, thing } = sheet;
    const { film } = thing;
    const size = [c.width * c.scale, c.height * c.scale];
    let frame = [0, 0, 0, 0];
    if (film) {
      const n = Math.min(film.frames - 1, Math.floor(this.time * film.perSecond + film.phase) % (film.frames + film.rest));
      frame = [(n % film.columns) / film.columns, Math.floor(n / film.columns) / film.rows, 1 / film.columns, 1 / film.rows];
    }
    this.draws.sheet.use({
      uView: view,
      uPoints: { tex: sheet.points!, width: 0, height: 0 },
      uGrid: [c.columns, c.rows],
      uCell: [size[0] / c.columns, size[1] / c.rows],
      uSize: size,
      uEye: [this.width / 2, this.height / 2, EYE],
      uFront: thing.front,
      uFilm: film?.texture ?? this.nothing,
      uFilmPlace: film?.place ?? [0, 0, 0, 0],
      uFilmFrame: frame,
      uField: this.palette.field,
      uFade: sheet.dim.x,
      // The hem that goes around the line is only there while it hangs.
      uHem: !thing.bare && !sheet.stands && (sheet.state === "hangs" || sheet.state === "held") ? 1 : 0,
      uSeam: thing.bare || sheet.stands ? 0 : 1,
      uPlain: [...(thing.plain?.colour ?? [0, 0, 0]), thing.plain ? sheet.hushed : 0],
      uPlainFrom: thing.plain?.from ?? 0,
    });
    this.grid(c, sheet.scale.x > 0.6 ? 3 : 2).draw();
  }

  /** z = 0 is the page. Nearer things get the smaller depth. */
  private view(): Float32Array {
    const near = 60;
    const far = EYE + 3000;
    const a = (far + near) / (far - near);
    return new Float32Array([
      (2 * EYE) / this.width, 0, 0, 0,
      0, (-2 * EYE) / this.height, 0, 0,
      0, 0, -a, -1,
      -EYE, EYE, EYE * a - (2 * far * near) / (far - near), EYE,
    ]);
  }
}

// ----- shaders -----------------------------------------------------------------

interface Shaders {
  cast: Program;
  blur: Program;
  wall: Program;
  line: Program;
  behind: Program;
  front: Program;
  sheet: Program;
}

/** How far up the dark behind a pocket's lip goes. */
const DARK_BEHIND = 44;
/** A strip along the lip: x, y, how far below the lip, how far along it. */
const LIP_VERTEX = `in vec4 aLine; uniform vec2 uPage; out float vBelow,vAlong;
void main(){ vBelow=aLine.z; vAlong=aLine.w; gl_Position=vec4(aLine.x/uPage.x*2.-1.,1.-aLine.y/uPage.y*2.,0.,1.); }`;

/** The smooth surface through the cloth's points: a cubic B-spline. */
const SURFACE = `uniform highp sampler2D uPoints; uniform vec2 uGrid; in vec2 a;
void weights(float t, out vec4 w, out vec4 d, out vec4 q){
  float s=1.-t;
  w=vec4(s*s*s,3.*t*t*t-6.*t*t+4.,-3.*t*t*t+3.*t*t+3.*t+1.,t*t*t)/6.;
  d=vec4(-s*s,3.*t*t-4.*t,-3.*t*t+2.*t+1.,t*t)*.5;
  q=vec4(s,3.*t-2.,1.-3.*t,t);
}
void surface(vec2 g, out vec3 p, out vec3 across, out vec3 down, out vec3 curve){
  g=clamp(g,vec2(0),uGrid); vec2 i=min(floor(g),uGrid-1.),f=g-i;
  vec4 wx,dx,qx,wy,dy,qy; weights(f.x,wx,dx,qx); weights(f.y,wy,dy,qy);
  p=across=down=curve=vec3(0); ivec2 o=ivec2(i);
  for(int y=0;y<4;y++) for(int x=0;x<4;x++){
    vec3 c=texelFetch(uPoints,o+ivec2(x,y),0).xyz;
    p+=c*wx[x]*wy[y]; across+=c*dx[x]*wy[y]; down+=c*wx[x]*dy[y]; curve+=c*(qx[x]*wy[y]+wx[x]*qy[y]);
  }
}
`;

const LIT = `const vec3 LIGHT=vec3(${LIGHT.map((v) => v.toFixed(5))}); const vec2 SHADOW=vec2(${SHADOW_X.toFixed(5)},${SHADOW_Y.toFixed(5)});
`;

const SHEET_FRAGMENT = `${LIT}
// The shine along the threads (Ward), nl and nv being how much n faces light and eye.
float ward(vec3 n, vec3 t, vec3 h, float nl, float nv, float ax, float ay){
  vec3 b=cross(n,t); float hn=dot(h,n),ht=dot(h,t)/ax,hb=dot(h,b)/ay;
  return exp(-(ht*ht+hb*hb)/(hn*hn))*sqrt(max(nl,0.)/max(nv,.08));
}
in vec3 vPos,vNormal,vAcross; in vec2 vUv; in float vCurve; out vec4 o;
uniform sampler2D uFront,uFilm; uniform vec4 uFilmPlace,uFilmFrame; uniform vec3 uEye,uField; uniform vec2 uSize; uniform vec4 uPlain; uniform float uFade,uHem,uSeam,uPlainFrom;
void main(){
  vec3 eye=normalize(uEye-vPos),n=normalize(vNormal); float below=vUv.y*uSize.y;
  n=normalize(n-vec3(0,1.1,0)*smoothstep(7.,0.,below)*uHem*step(0.,n.z));
  vec3 t=normalize(vAcross-n*dot(vAcross,n)); float side=dot(n,eye)<0.?-1.:1.; n*=side; float curve=vCurve*side;

  vec3 dye=toLin(texture(uFront,vUv,-.6).rgb);
  if(uPlain.a>0.&&vUv.y>=uPlainFrom) dye=mix(dye,toLin(uPlain.rgb),uPlain.a);
  if(uFilmPlace.z>0.){ vec2 q=(vUv-uFilmPlace.xy)/uFilmPlace.zw; if(q.x>0.&&q.x<1.&&q.y>0.&&q.y<1.) dye=toLin(texture(uFilm,uFilmFrame.xy+q*uFilmFrame.zw).rgb); }
  vec3 mean=toLin(textureLod(uFront,vec2(.5),7.).rgb);
  // From behind, the colour has only come through.
  if(side<0.) dye=mix(mix(mean,dye,.62),mean*.6+vec3(.36,.34,.30),.45);

  float nl=dot(n,LIGHT),nv=abs(dot(n,eye)); vec3 h=normalize(LIGHT+eye),flat_=normalize(LIGHT+normalize(uEye-vec3(vPos.xy,0)));
  float edge=1.-n.z; float thread=.93+.14*vnoise(vec2(vUv.y*uSize.y*.42,vUv.x*uSize.x*.010));
  float s1=ward(n,t,h,nl,nv,.21,.60)-ward(vec3(0,0,1),vec3(1,0,0),flat_,LIGHT.z,1.,.21,.60);
  float s2=ward(n,t,h,nl,nv,.44,.20)-ward(vec3(0,0,1),vec3(1,0,0),flat_,LIGHT.z,1.,.44,.20);

  // A sheet that hangs flat has exactly the colours it was drawn with.
  float sky=.5-.5*n.y,lit=(max(nl,0.)*.91+.30*(.55+.45*sky)*(.6+.4*n.z))/(LIGHT.z*.91+.30*.775);
  float s=lit*clamp(1.-max(curve,0.)*11.,.5,1.);
  vec3 col=dye*mix(vec3(s),vec3(s)/(1.-.8*min(dye,.95)*(1.-min(s,1.))),step(s,1.));
  col+=dye*sqrt(dye)*max(-nl,0.)*1.05;
  col+=toLin(uField)*edge*(.05+.42*pow(1.-nv,2.))*(.45+.55*dye);
  vec3 tint=mean/max(max(mean.r,mean.g),max(mean.b,.02));
  col+=mix(vec3(1.,.97,.93),tint,.42)*max(s1*.85+s2*.35,0.)*thread*mix(vec3(.40),vec3(.25),min(dye,1.))*(.72+.9*sqrt(max(max(mean.r,mean.g),mean.b)))*smoothstep(0.,.06,edge+.01);
  col+=vec3(1.,.95,.86)*pow(1.-nv,4.)*.2;

  // Hems.
  vec2 e=min(vUv,1.-vUv)*uSize; float inner=min(e.x,uSize.y*(1.-vUv.y));
  col*=1.-.10*smoothstep(1.1,.3,abs(inner-5.))*uSeam; col=mix(col,col*.80,smoothstep(1.2,.2,inner)*.7*uSeam);
  col*=1.-.30*smoothstep(4.,9.,below)*smoothstep(18.,9.,below)*uHem;
  col*=mix(1.,.86,smoothstep(0.,.30,edge));
  o=vec4(toSrgb(mix(col,toLin(uField)*.96,uFade)),1.);
}`;

function shaders(g: Gl): Shaders {
  return {
    cast: g.program(
      `${SURFACE}${LIT} out float vHeight;
      void main(){ vec3 p,s,t,c; surface(a,p,s,t,c); vHeight=p.z; vec2 q=(p.xy+SHADOW*p.z)/uRes; gl_Position=vec4(q*2.-1.,0,1); }`,
      `in float vHeight; out vec4 o; uniform float uAmount;
      void main(){ float h=smoothstep(20.,110.,vHeight); o=vec4(1.-h,h,0,1)*uAmount; }`,
    ),
    blur: g.program(
      TARGET_VERTEX,
      `in vec2 vUv; out vec4 o; uniform sampler2D uFrom; uniform vec2 uAlong,uSigma;
      void main(){
        vec4 s=vec4(0); float t=0.; vec2 level=max(log2(uSigma*.5*length(uAlong*vec2(textureSize(uFrom,0)))),0.);
        for(int i=-6;i<=6;i++){ float x=float(i)*.5,w=exp(-.5*x*x); t+=w;
          s.r+=w*textureLod(uFrom,vUv+uAlong*x*uSigma.r,level.r).r; s.g+=w*textureLod(uFrom,vUv+uAlong*x*uSigma.g,level.g).g; }
        o=vec4((s/t).rg,0,1);
      }`,
    ),
    wall: g.program(
      QUAD_VERTEX,
      `in vec2 vUv; out vec4 o; uniform sampler2D uFrom; uniform vec3 uTint; uniform float uAmount;
      void main(){ vec2 s=texture(uFrom,vUv).rg; float a=1.-(1.-uAmount*s.r)*(1.-uAmount*.62*s.g); o=vec4(uTint*a,a); }`,
    ),
    line: g.program(
      `in vec4 aLine; uniform mat4 uView; uniform float uHalf; uniform vec2 uShift; out float vSide;
      void main(){ vec2 n=vec2(-aLine.w,1.)/length(vec2(aLine.w,1.)); vSide=aLine.z; vec3 p=vec3(aLine.xy+n*aLine.z*uHalf,${(LINE_Z - 3).toFixed(1)}); p.xy+=uShift*p.z; gl_Position=uView*vec4(p,1.); }`,
      `in float vSide; out vec4 o; uniform vec3 uColour; uniform float uAmount;
      void main(){ float r=1.+.35*smoothstep(.1,-.9,vSide)-.25*smoothstep(0.,1.,vSide); o=vec4(uColour*r,1.)*uAmount; }`,
    ),
    behind: g.program(
      LIP_VERTEX,
      `in float vBelow,vAlong; out vec4 o; uniform vec3 uTint; uniform float uAmount;
      void main(){ float t=clamp(1.+vBelow/${DARK_BEHIND.toFixed(1)},0.,1.); float a=uAmount*(.55*t*t*t+.45*smoothstep(.72,1.,t)); o=vec4(uTint*a,a); }`,
    ),
    front: g.program(
      LIP_VERTEX,
      `in float vBelow,vAlong; out vec4 o; uniform vec3 uFront,uSeam;
      void main(){
        float px=fwidth(vBelow),cover=smoothstep(-px,px*.2,vBelow);
        // The cloth is folded over at the lip: it catches the light, and ends in a step.
        vec3 c=uFront*(1.+.10*smoothstep(3.4,.6,vBelow)-.07*smoothstep(1.6,.0,abs(vBelow-17.5)));
        float dash=abs(fract(vAlong/11.)-.5)*11.,stitch=smoothstep(3.5+px*.5,3.5-px*.5,dash)*smoothstep(.85+px*.6,.85-px*.6,abs(vBelow-12.));
        c=mix(c,uSeam,stitch);
        o=vec4(c,1.)*cover;
      }`,
    ),
    sheet: g.program(
      `${SURFACE} uniform mat4 uView; uniform vec2 uCell; out vec3 vPos,vNormal,vAcross; out vec2 vUv; out float vCurve;
      void main(){ vec3 p,s,t,c; surface(a,p,s,t,c); vPos=p; s/=uCell.x; t/=uCell.y; vNormal=normalize(cross(s,t)); vCurve=dot(c,vNormal)/(uCell.x*uCell.y); vAcross=s; vUv=a/uGrid; gl_Position=uView*vec4(p,1.); }`,
      SHEET_FRAGMENT,
    ),
  };
}
