// One thrown sheet of heavy silk, from the hand to the screen and away again.

import { clamp, lerp, rng, smooth, type Vec2, type Vec3 } from "./gl";
import { SLANT, type Body, type Picture, type Point, type Rect, type Throw } from "./landing";
import type { Ring, Wake } from "./silk-room";
import { Weave, air } from "./weave";

const STEP = 1 / 720;
const STEPS = 3;
const TICK = STEP * STEPS;

/** How far apart the threads are, by how many others are in the air. */
const CELLS = [5.8, 6.6, 8, 10, 11, 12];
const CELL_CROWD = 13;

const turn = (a: number): Vec2 => [Math.cos(a), Math.sin(a)];
const axes = [0, 1, 2] as const;

/** Where the middle should be, and where the sheet's own right and down point,
 *  each as long as it is spread. Nothing here knows about folds. */
interface Plan {
  c: Vec3;
  u: Vec3;
  w: Vec3;
}

/** How it was when it was let go of. */
interface Fall {
  c: number[];
  v: Vec2;
  spreadU: number;
  spreadV: number;
  angle: number;
}

type State = "flying" | "flat" | "held" | "leaving" | "hanging" | "falling";

/** Lost by one corner: how much of its top edge still holds, and how far that
 *  gives way under the weight. */
const HOLDS = 0.42;
const SAGS = 0.075;

export interface Space {
  W: number;
  H: number;
  eye: number;
}

export class Sheet implements Body {
  readonly cloth: Weave;
  readonly picture: Picture;
  home: Point;
  state: State = "flying";
  gone = false;
  t = 0;
  /** When it touches the screen, and how long it takes to lie down after that. */
  touches = 0;
  laying = 0;
  press = 0;
  /** It has moved since the graphics card last heard of it. */
  moved = true;
  /** The air it has pushed out and not told anybody about. */
  ring: Ring | null = null;
  /** The points in front of the one it is held by, while it is. */
  texture: { tex: WebGLTexture; w: number; h: number } | null = null;
  fall: Fall | null = null;

  private readonly power: number;
  private readonly diagonal: number;
  private readonly side: number = 1;
  private readonly from: Point = { x: 0, y: 0 };
  /** Along the bundle it is thrown as, and across it. */
  private readonly d: Vec2 = [1, 0];
  private readonly e: Vec2 = [0, 1];
  private readonly turned: number = 0;
  private readonly overshoot: number = 0;
  private readonly highest: number = 0;
  private readonly phase: number;
  /** Where it touches first, from its middle. */
  private readonly first: Vec2 = [0, 0];
  private owed = 0;
  private at: number[] = [0, 0, 0];
  private speed: number[] = [0, 0, 0];
  private gust: Float32Array | null = null;
  private puffed = false;
  private soft = false;
  private beat = 0;
  private touching = false;
  private half = false;

  // While it hangs from a hand, or is pulled away.
  private pin = -1;
  private far: Float64Array | null = null;
  private hand: Vec3 = [0, 0, 0];
  private pull: Point = { x: 0, y: 0 };
  private grip: Point = { x: 0, y: 0 };
  private lasts = 0;
  private starts: Vec3 = [0, 0, 0];
  private ends: Point = { x: 0, y: 0 };
  private tossed: Point | null = null;

  // While it hangs by a part of its top edge.
  private pegs: Int32Array | null = null;
  private calmed = false;
  /** Somebody else shows it for now. */
  parked = false;
  /** How lit it was before it began what it does now. */
  private wasAiry = 0;

  constructor(
    private readonly space: Space,
    t: Throw | { picture: Picture; at: Point; seed: number; crowd: number },
  ) {
    const { picture } = t;
    this.picture = picture;
    const w = picture.width;
    const h = picture.height;
    this.cloth = new Weave(w, h, Math.min(CELLS[t.crowd] ?? CELL_CROWD, w / 8, h / 8));
    this.diagonal = Math.hypot(w, h);
    const next = rng(t.seed * 131 + 7);
    this.phase = next() * 60;
    if ("at" in t) {
      this.power = 0.5;
      this.home = { ...t.at };
      this.rest();
      return;
    }

    const c = this.cloth;
    const power = (this.power = t.power);
    const diag = this.diagonal;
    this.home = { ...t.to };
    this.side = t.from.x < this.home.x ? 1 : -1;
    if (Math.abs(t.from.x - this.home.x) < 60) this.side = next() < 0.5 ? -1 : 1;
    this.touches = lerp(0.96, 0.68, power);
    this.laying = lerp(0.48, 0.38, power);
    this.from = { x: t.from.x, y: space.H + diag * 0.5 + 40 };
    this.overshoot = lerp(14, 74, power);
    this.highest = lerp(150, 300, power);
    this.first = [(next() - 0.5) * 0.8 * w, (0.36 + next() * 0.2) * h];

    // It is thrown as a twisted bundle, along one of its diagonals and with a
    // corner in front.
    const s = this.side;
    this.d = [(s * w) / diag, -h / diag];
    this.e = [-this.d[1], this.d[0]];
    const way = Math.atan2(this.home.y - this.from.y, this.home.x - this.from.x);
    const angle = way - Math.atan2(this.d[1], this.d[0]);
    this.turned = Math.atan2(Math.sin(angle), Math.cos(angle));

    // Across, it is folded like a fan: a curve as long as the cloth is wide.
    const pleat = lerp(74, 96, next());
    const twist = lerp(2.2, 4.4, power) * s;
    const phase = next() * 6;
    const N = 400;
    const ds = (diag * 0.75) / N;
    const foldX = new Float64Array(2 * N + 1);
    const foldZ = new Float64Array(2 * N + 1);
    for (let i = 1; i <= 2 * N; i++) {
      const a = 1.28 * Math.sin(((i - N) * ds * 6.2832) / pleat + phase);
      foldX[i] = foldX[i - 1] + Math.cos(a) * ds;
      foldZ[i] = foldZ[i - 1] + Math.sin(a) * ds;
    }
    const [cos, sin] = turn(way);
    for (let k = 0; k < c.n; k++) {
      const a = c.U[k] * this.d[0] + c.V[k] * this.d[1];
      const b = c.U[k] * this.e[0] + c.V[k] * this.e[1];
      const i = clamp(Math.round(b / ds + N), 0, 2 * N);
      const x = foldX[i] - foldX[N];
      const z = foldZ[i] - foldZ[N];
      const [ca, sa] = turn((twist * a) / diag + 0.5);
      const across = x * ca - z * sa;
      c.X[k] = this.from.x + a * 0.97 * cos - across * sin;
      c.Y[k] = this.from.y + a * 0.97 * sin + across * cos;
      c.Z[k] = 70 + x * sa + z * ca;
    }
    c.stop();
    for (let i = 0; i < 24; i++) c.solve();
    const soon = this.plan(0.001);
    const now = this.plan(0);
    const start = axes.map((q) => ((soon.c[q] - now.c[q]) * STEP) / 0.001);
    for (let k = 0; k < c.n; k++) {
      c.PX[k] = c.X[k] - start[0];
      c.PY[k] = c.Y[k] - start[1];
      c.PZ[k] = c.Z[k] - start[2];
    }
  }

  get landed(): boolean {
    return this.state === "flat" || (this.state === "flying" && this.t > this.touches + this.laying * 0.6);
  }

  get still(): boolean {
    return this.state === "flat" || (this.state === "hanging" && this.calmed);
  }

  /** 0 in its place, 1 while it lies down and its edges still catch the light. */
  get airy(): number {
    if (this.state === "flat") return 0;
    if (this.state !== "flying") return Math.max(this.wasAiry, smooth(0, 0.12, this.t));
    // The last of it goes slowly, so that what takes its place looks the same.
    return 1 - smooth(this.touches + this.laying * 0.9, this.touches + this.laying * 1.6, this.t);
  }

  get creased(): number {
    if (this.state !== "flying" || this.fall) return 0;
    return 0.2 * smooth(this.touches, this.touches + this.laying, this.t) * this.airy;
  }

  /** What it does to the air around it. */
  get wake(): Wake | null {
    if (this.state === "flat") return null;
    const [vx, vy] = this.speed;
    const speed = Math.hypot(vx, vy);
    if (!(speed > 30)) return null;
    return { x: this.at[0], y: this.at[1], vx: vx * 0.55, vy: vy * 0.55, strength: speed * 2, reach: 1 / (1 + Math.max(0, this.at[2]) / 420) };
  }

  private plan(t: number): Plan {
    if (this.fall) return this.planFall(t, this.fall);
    const { power: p, touches: tf, home, from, d, e: across } = this;
    const k = clamp(t / (tf * 0.86));
    const along = 1 - Math.pow(1 - k, lerp(2, 2.5, p));
    const up = Math.sin(clamp((k - 0.35) / 0.65) * Math.PI) * this.overshoot;
    const z =
      t < tf * 0.45
        ? lerp(70, this.highest, Math.sin((clamp(t / (tf * 0.45)) * Math.PI) / 2))
        : lerp(this.highest, 7, smooth(tf * 0.45, tf * 1.05, t));

    const open = smooth(tf * 0.18, tf * lerp(0.86, 0.74, p), t);
    const [ca, sa] = turn(this.turned * (1 - smooth(tf * 0.12, tf * 0.92, t)));
    const full = smooth(tf * 0.95, tf + this.laying * 0.8, t);
    const wide = lerp(0.2, lerp(0.93, 0.87, p), open) * (1 - full) + full;
    const long = lerp(0.9, lerp(0.94, 0.9, p), open) * (1 - full) + full;
    const place = (x: number, y: number): Vec3 => {
      const a = (x * d[0] + y * d[1]) * long;
      const b = (x * across[0] + y * across[1]) * wide;
      const px = a * d[0] + b * across[0];
      const py = a * d[1] + b * across[1];
      return [px * ca - py * sa, px * sa + py * ca, 0];
    };
    // It leans into the wind on the way up and lies back as it comes down.
    const lean = (1 - smooth(tf * 0.55, tf, t)) * smooth(0, tf * 0.3, t);
    const leanY = lean * lerp(0.45, 0.85, p);
    const leanX = lean * -this.side * lerp(0.2, 0.4, p);
    const tilt = (v: Vec3): Vec3 => [v[0], v[1] * Math.cos(leanY), v[1] * Math.sin(leanY) + v[0] * Math.sin(leanX)];
    return {
      c: [lerp(from.x, home.x, along), lerp(from.y, home.y, along) - up, z],
      u: tilt(place(1, 0)),
      w: tilt(place(0, 1)),
    };
  }

  /** Let go of above the screen. */
  private planFall(t: number, f: Fall): Plan {
    const { touches: tf, home } = this;
    const k = clamp(t / tf);
    const e = smooth(0, 1, k);
    const slide = t < 0.3 ? t - t * clamp(t / 0.3) * 0.5 : 0.15;
    const [ca, sa] = turn(f.angle * (1 - smooth(0, 0.95, k)));
    const open = smooth(0, 0.8, k);
    const last = smooth(0.8, 1.5, t / tf);
    const a = lerp(f.spreadU, 0.88, open) * (1 - last) + last;
    const b = lerp(f.spreadV, 0.86, open) * (1 - last) + last;
    return {
      c: [lerp(f.c[0] + f.v[0] * slide, home.x, e), lerp(f.c[1] + f.v[1] * slide, home.y, e), lerp(f.c[2] + 60 * Math.sin(k * Math.PI), 7, e)],
      u: [ca * a, sa * a, 0],
      w: [-sa * b, ca * b, 0],
    };
  }

  /** The point of it that is seen at a place on the screen. */
  private near(x: number, y: number): number {
    const { X, Y, Z, n } = this.cloth;
    const { W, H, eye } = this.space;
    let best = 1e9;
    let at = -1;
    for (let k = 0; k < n; k++) {
      const s = eye / (eye - Z[k]);
      const dx = W / 2 + (X[k] - W / 2) * s - x;
      const dy = H / 2 + (Y[k] - H / 2) * s - y;
      const d = dx * dx + dy * dy - Z[k] * 0.5;
      if (d < best) {
        best = d;
        at = k;
      }
    }
    return at;
  }

  /** Where the middle of it is. */
  get place(): Point {
    return { x: this.at[0], y: this.at[1] };
  }

  /** The part of the screen it and its shadow are on. */
  get bounds(): Rect {
    const { X, Y, Z, n } = this.cloth;
    const { W, H, eye } = this.space;
    let left = 1e9;
    let top = 1e9;
    let right = -1e9;
    let bottom = -1e9;
    for (let k = 0; k < n; k++) {
      const s = eye / (eye - Z[k]);
      const x = W / 2 + (X[k] - W / 2) * s;
      const y = H / 2 + (Y[k] - H / 2) * s;
      const h = Math.max(0, Z[k]);
      const soft = 10 + h * 0.8;
      left = Math.min(left, x, X[k] + SLANT[0] * h - soft);
      top = Math.min(top, y, Y[k] + SLANT[1] * h - soft);
      right = Math.max(right, x, X[k] + SLANT[0] * h + soft);
      bottom = Math.max(bottom, y, Y[k] + SLANT[1] * h + soft);
    }
    return { x: left, y: top, width: right - left, height: bottom - top };
  }

  /** One corner lets go. The rest of its top edge holds it, a little crooked. */
  slip() {
    const { cloth: c } = this;
    const { U, V, S, n, nx } = c;
    this.wasAiry = this.airy;
    this.state = "hanging";
    this.t = 0;
    this.press = 0;
    this.fall = null;
    c.shear = 0.16;
    c.hold.fill(0);
    // The corner nearer to the middle of the screen goes, so that what falls has
    // room.
    const left = this.home.x > this.space.W / 2;
    const pegs = Math.max(2, Math.round(nx * HOLDS));
    this.pegs = Int32Array.from({ length: pegs + 1 }, (_, i) => (left ? nx - i : i));
    const far = (this.far ??= new Float64Array(n));
    const edge = this.pegs[pegs];
    for (let k = 0; k < n; k++) {
      const i = k % S;
      far[k] = this.pegs.includes(i) ? V[k] + c.h / 2 : Math.hypot(U[k] - U[edge], V[k] + c.h / 2);
    }
  }

  /** The pegs give a little, and hold. */
  private peg() {
    const { X, Y, Z, PX, PY, PZ, U, V, S, n, w } = this.cloth;
    const pegs = this.pegs as Int32Array;
    const first = pegs[0];
    const last = pegs[pegs.length - 1];
    const sag = SAGS * (1 - Math.exp(-this.t * 7) * Math.cos(this.t * 13));
    for (const i of pegs) {
      const along = U[i] - U[first];
      X[i] = PX[i] = this.home.x + U[first] + along * Math.cos(sag * 2);
      Y[i] = PY[i] = this.home.y + V[i] + (Math.abs(along) / (HOLDS * w)) ** 1.6 * w * sag;
      Z[i] = PZ[i] = 3;
    }
    const far = this.far as Float64Array;
    for (let k = S; k < n; k++) {
      const i = k % S;
      const a = pegs.includes(i) ? i : last;
      const dx = X[k] - X[a];
      const dy = Y[k] - Y[a];
      const dz = Z[k] - Z[a];
      const d = Math.sqrt(dx * dx + dy * dy + dz * dz);
      if (d <= far[k]) continue;
      const q = 1 - far[k] / d;
      X[k] -= dx * q;
      Y[k] -= dy * q;
      Z[k] -= dz * q;
    }
  }

  private hangFrom(k: number) {
    this.wasAiry = this.airy;
    const { U, V, X, Y, Z, n } = this.cloth;
    this.pin = k;
    const far = (this.far ??= new Float64Array(n));
    for (let i = 0; i < n; i++) far[i] = Math.hypot(U[i] - U[k], V[i] - V[k]);
    this.hand = [X[k], Y[k], Z[k]];
    this.fall = null;
    this.press = 0;
    this.t = 0;
  }

  grab(x: number, y: number): boolean {
    if (this.state === "leaving") return false;
    this.hangFrom(this.near(x, y));
    this.state = "held";
    this.cloth.shear = 0.06;
    this.pull = { x: this.hand[0], y: this.hand[1] };
    this.grip = { x: this.hand[0] - x, y: this.hand[1] - y };
    return true;
  }

  drag(x: number, y: number) {
    this.pull = { x: x + this.grip.x, y: y + this.grip.y };
  }

  /** Let go: it falls the little way to the screen and lies down. */
  drop(to: Point, vx: number, vy: number) {
    const c = this.cloth;
    const now = c.pose(STEP);
    const spread = (a: number[]) => clamp(Math.hypot(...a), 0.25, 1);
    const v: Vec2 = [clamp(vx, -2600, 2600) * 0.5 + now.v[0] * 0.5, clamp(vy, -2600, 2600) * 0.5 + now.v[1] * 0.5];
    this.home = { ...to };
    this.fall = { c: now.c, v, spreadU: spread(now.u), spreadV: spread(now.w), angle: Math.atan2(now.u[1] - now.w[0], now.u[0] + now.w[1]) };
    this.pin = -1;
    this.state = "flying";
    c.shear = 0.28;
    c.hold.fill(0);
    this.t = 0;
    this.touches = 0.46;
    this.laying = 0.4;
    this.puffed = false;
    this.soft = true;
  }

  /** Pulled away by one corner, down over the bottom edge, the way it came. With
   *  a speed it goes where it was thrown. */
  leave(door: Point, seconds: number, thrown?: Point) {
    const c = this.cloth;
    const { W, H } = this.space;
    this.parked = false;
    if (this.state === "hanging") {
      // The rest of it lets go as well.
      this.state = "falling";
      this.pegs = null;
      this.t = 0;
      this.wasAiry = 1;
      return;
    }
    const flying = this.state === "flying" && this.t < this.touches;
    if (thrown && this.pin >= 0) this.t = 1;
    else {
      const left = this.home.x > W / 2 ? 0 : c.nx;
      this.hangFrom(c.ny * c.S + (flying ? (this.side > 0 ? 0 : c.nx) : left));
    }
    this.state = "leaving";
    c.shear = 0.05;
    this.lasts = seconds;
    this.starts = [...this.hand];
    this.ends = { x: door.x, y: H + this.diagonal * 1.12 + 40 };
    this.tossed = thrown ? { ...thrown } : null;
  }

  step(dt: number) {
    this.owed += dt;
    let ticks = Math.floor(this.owed / TICK + 1e-6);
    this.owed -= ticks * TICK;
    ticks = Math.min(ticks, 9);
    this.gust = null;
    while (ticks-- > 0 && !this.still && !this.gone) this.tick();
  }

  private tick() {
    const c = this.cloth;
    const { X, Y, Z, PX, PY, PZ, AX, AY, AZ, U, V, hold, crease, S, n, nx, ny } = c;
    const dt = TICK;
    const t = (this.t += dt);
    this.moved = true;
    const p = this.power;
    const tf = this.touches;
    const now = c.pose(STEP);
    if (!Number.isFinite(now.c[0] + now.c[1] + now.c[2] + now.v[0] + now.v[1] + now.v[2])) return this.mend();
    this.at = now.c;
    this.speed = now.v;

    // What steers it: a push at its middle, one that turns and spreads it, one
    // that opens it, and one for its corners.
    const flying = this.state === "flying";
    const lies = flying ? (t - tf) / this.laying : 0;
    let push: number[] = [0, 0, 0];
    let spread: number[][] | null = null;
    let puff = 0;
    let hem = 0;
    let goal: Plan | null = null;
    if (flying) {
      const a = this.plan(t);
      const b = this.plan(t + dt);
      const z = this.plan(t - dt);
      const i = 1 / dt;
      const ease = 1 - smooth(0.1, 0.8, lies);
      push = axes.map((q) => ease * (420 * (a.c[q] - now.c[q]) + 34 * ((b.c[q] - a.c[q]) * i - now.v[q]) + 0.8 * (b.c[q] - 2 * a.c[q] + z.c[q]) * i * i));
      const ka = 420 * ease;
      const kq = 26 * ease;
      spread = axes.map((q) => [
        ka * (a.u[q] - now.u[q]) + kq * ((b.u[q] - a.u[q]) * i - now.du[q]),
        ka * (a.w[q] - now.w[q]) + kq * ((b.w[q] - a.w[q]) * i - now.dw[q]),
      ]);
      puff = lerp(5200, 9000, p) * smooth(tf * 0.4, tf * 0.7, t) * (1 - smooth(tf * 0.8, tf * 1.15, t));
      push[2] -= 1800 * smooth(tf * 0.7, tf, t);
      goal = a;
      hem = 15000 * smooth(tf * 0.28, tf * 0.45, t) * (1 - smooth(tf * 0.85, tf * 1.2, t));
    }
    const held = this.state === "held";
    const leaving = this.state === "leaving";
    if (held) {
      const e = 1 - Math.exp(-dt * 26);
      this.hand[0] += (this.pull.x - this.hand[0]) * e;
      this.hand[1] += (this.pull.y - this.hand[1]) * e;
      this.hand[2] += (130 - this.hand[2]) * (1 - Math.exp(-dt * 9));
      push[1] += 3000 * smooth(0, 0.12, t);
      push[2] -= 260;
    } else if (leaving) this.pullAway(push);
    const hanging = this.state === "hanging";
    if (hanging || this.state === "falling") {
      push[1] += 3400;
      push[2] -= hanging ? 420 : 60;
    }

    // The air only pushes square to the cloth, and harder the faster they pass.
    const above = this.pin >= 0 ? V[this.pin] : 0;
    const speed = Math.hypot(...now.v);
    const turbulence = 0.3 * speed + (flying ? 90 : 0);
    const L0 = 1 / 95;
    const drift = t * 2.6 + this.phase;
    const hw = 2 / c.w;
    const hh = 2 / c.h;
    // A wave runs through it as it opens.
    const crack = flying ? 52000 * p * p * (1 - smooth(tf * 0.5, tf * 0.8, t)) : 0;
    const crackAt = lerp(0.55, -0.75, clamp((t - tf * 0.16) / (tf * 0.5))) * this.diagonal;
    let G = this.gust;
    if (!G) {
      // The gusts hardly change within a frame.
      G = this.gust = new Float32Array(n * 2);
      for (let k = 0; k < n; k++) {
        G[2 * k] = air(X[k] * L0 + drift, Y[k] * L0 - drift * 0.7);
        G[2 * k + 1] = air(Y[k] * L0 + drift + 20, U[k] * L0 + 9);
      }
    }
    for (let j = 0, k = 0; j <= ny; j++) {
      for (let i = 0; i <= nx; i++, k++) {
        const l = i ? k - 1 : k;
        const r = i < nx ? k + 1 : k;
        const u = j ? k - S : k;
        const d = j < ny ? k + S : k;
        const px = X[r] - X[l];
        const py = Y[r] - Y[l];
        const pz = Z[r] - Z[l];
        const qx = X[d] - X[u];
        const qy = Y[d] - Y[u];
        const qz = Z[d] - Z[u];
        let mx = py * qz - pz * qy;
        let my = pz * qx - px * qz;
        let mz = px * qy - py * qx;
        const il = 1 / (Math.sqrt(mx * mx + my * my + mz * mz) + 1e-6);
        mx *= il;
        my *= il;
        mz *= il;
        const a = G[2 * k] * turbulence;
        const b = G[2 * k + 1] * turbulence;
        const wx = b * 0.6 - (X[k] - PX[k]) / STEP;
        const wy = b * 0.5 - (Y[k] - PY[k]) / STEP;
        const wz = a - (Z[k] - PZ[k]) / STEP;
        const against = wx * mx + wy * my + wz * mz;
        let f = against * Math.min(60, 0.0042 * Math.abs(against) + 1.2);
        const ru = U[k] * hw;
        const rv = V[k] * hh;
        const corner = ru * ru * rv * rv;
        if (puff) f += puff * (0.38 - 0.5 * (ru * ru + rv * rv) * (1 - 0.6 * corner));
        if (crack) {
          const s = (U[k] * this.d[0] + V[k] * this.d[1] - crackAt) / 60;
          if (s > -3 && s < 3) f += crack * Math.exp(-s * s) * s;
        }
        let x = push[0] + f * mx;
        let y = push[1] + f * my;
        let z = push[2] + f * mz;
        if (spread) {
          x += spread[0][0] * U[k] + spread[0][1] * V[k];
          y += spread[1][0] * U[k] + spread[1][1] * V[k];
          z += spread[2][0] * U[k] + spread[2][1] * V[k];
        }
        if (hem && goal) {
          const e = corner * hem * 0.022;
          z += hem * corner * clamp((now.c[2] - Z[k] + 14) / 50, 0.12, 1);
          x += (goal.c[0] + goal.u[0] * U[k] + goal.w[0] * V[k] - X[k]) * e;
          y += (goal.c[1] + goal.u[1] * U[k] + goal.w[1] * V[k] - Y[k]) * e;
        }
        if (held) z += V[k] < above ? -900 : 500;
        AX[k] = x;
        AY[k] = y;
        AZ[k] = z;
      }
    }

    // The air leaves from under it. A front runs out from where it first touched,
    // and behind that the silk lies in its place.
    const laying = flying && lies > 0;
    if (laying) {
      const width = 95;
      const front = (this.diagonal * 0.62 + Math.hypot(...this.first) + width) * (1 - Math.pow(1 - clamp(lies), 1.5));
      for (let k = 0; k < n; k++) {
        const dx = U[k] - this.first[0];
        const dy = V[k] - this.first[1];
        const D = Math.sqrt(dx * dx + dy * dy) * (1 + 0.22 * air(U[k] / 90 + this.phase, V[k] / 90));
        const s = smooth(D, D + width, front);
        hold[k] = s;
        if (s >= 0.2) continue;
        // How it was folded just before that stays in it as a crease.
        const i = k % S;
        const j = (k / S) | 0;
        const reach = Math.max(1, Math.round(35 / c.lx));
        const l = Math.max(0, i - reach);
        const r = Math.min(nx, i + reach);
        const u = Math.max(0, j - reach);
        const d = Math.min(ny, j + reach);
        crease[k] = clamp(Z[k] - 0.25 * (Z[j * S + l] + Z[j * S + r] + Z[u * S + i] + Z[d * S + i]), -12, 12);
      }
      this.press = smooth(0, 0.5, lies);
      if (!this.puffed) {
        this.puffed = true;
        this.ring = { x: this.home.x, y: this.home.y, t: 0, strength: lerp(600, 5200, p) * (this.soft ? 0.4 : 1) };
      }
    }
    if ((held || leaving) && this.far) {
      // It comes off the screen from the hand outward.
      const loose = t / (leaving ? 0.1 : 0.16);
      for (let k = 0; k < n; k++) if (hold[k] > 0) hold[k] = Math.min(hold[k], 1 - smooth(0, 1, loose * 1.6 - (this.far[k] / this.diagonal) * 0.6));
    }

    // What hangs comes to rest, or it would sway for as long as it is there.
    const damp = Math.exp(-STEP * (hanging ? 1.2 + 26 * smooth(0.7, 1.9, t) : 0.4));
    const holding = laying || (this.pin >= 0 && t < 0.2);
    for (let s = 0; s < STEPS; s++) {
      c.step(STEP, damp);
      for (let k = 0; k < n; k++) {
        if (Z[k] >= 0) continue;
        Z[k] = 0;
        PX[k] += (X[k] - PX[k]) * 0.12;
        PY[k] += (Y[k] - PY[k]) * 0.12;
        PZ[k] = 0;
      }
      if (this.pin >= 0) this.tether();
      if (hanging) this.peg();
      if (holding) this.layDown();
    }
    // Looked at half as often while no two layers are close, and less often still
    // when there are many sheets to look at.
    if (++this.beat >= (this.touching ? 2 : 4) + (this.cloth.lx > 9 ? 1 : 0)) {
      this.beat = 0;
      this.touching = c.apart(clamp(c.lx * 1.14, 6.6, 10));
    }
    if ((this.half = !this.half)) c.calm(held ? 0.22 : 0.44);

    if (hanging && t > 2.3) this.calmed = true;
    if (this.state === "falling" && this.bounds.y > this.space.H + 20) this.gone = true;
    if (laying && lies > 1.05) {
      let off = 0;
      for (let k = 0; k < n; k++) off = Math.max(off, Math.abs(Z[k]), Math.abs(X[k] - this.home.x - U[k]), Math.abs(Y[k] - this.home.y - V[k]));
      // Also when it takes too long: by then nobody sees the difference.
      if ((off < 0.04 && this.airy === 0) || lies > 2.6) this.rest();
    }
  }

  private pullAway(push: number[]) {
    const { t, lasts, starts, ends, hand, tossed } = this;
    if (tossed) {
      const s = this.t - 1;
      const { W, H } = this.space;
      hand[0] = starts[0] + tossed.x * s * (1 + s);
      hand[1] = starts[1] + tossed.y * s * (1 + s);
      hand[2] = Math.max(30, starts[2]);
      push[1] += 500;
      push[2] -= 260;
      const out = this.diagonal * 1.12 + 40;
      if (hand[0] < -out || hand[0] > W + out || hand[1] < -out || hand[1] > H + out || s > 2) this.gone = true;
      return;
    }
    const k = t / lasts;
    const e = Math.pow(k, 2.05);
    hand[0] = lerp(starts[0], lerp(starts[0], ends.x, 0.35), e);
    hand[1] = lerp(starts[1], ends.y, e) - 26 * Math.sin(clamp(k / 0.38) * Math.PI);
    hand[2] = starts[2] + 120 * smooth(0, 0.4, k) * (1 - 0.4 * k);
    push[1] += 900 * k;
    push[2] -= 500;
    if (k > 1.02) this.gone = true;
  }

  /** No point is further from the hand than there is cloth between them. */
  private tether() {
    const { X, Y, Z, n } = this.cloth;
    const [hx, hy, hz] = this.hand;
    const far = this.far as Float64Array;
    for (let k = 0; k < n; k++) {
      const dx = X[k] - hx;
      const dy = Y[k] - hy;
      const dz = Z[k] - hz;
      const d = Math.sqrt(dx * dx + dy * dy + dz * dz);
      const l = far[k];
      if (d <= l) continue;
      const q = (l / (d + 1e-9) - 1) * (l < 9 ? 1 : 0.8);
      X[k] += dx * q;
      Y[k] += dy * q;
      Z[k] += dz * q;
    }
  }

  private layDown() {
    const { X, Y, Z, PX, PY, PZ, U, V, hold, lifted, n } = this.cloth;
    for (let k = 0; k < n; k++) {
      const h = hold[k];
      if (h <= 0) continue;
      const a = h * h * 0.17;
      const b = h * 0.13;
      X[k] += (this.home.x + U[k] - X[k]) * a;
      Y[k] += (this.home.y + V[k] - Y[k]) * a;
      Z[k] -= (Z[k] - (lifted && Z[k] > 0.5 ? lifted[k] : 0)) * a;
      PX[k] += (X[k] - PX[k]) * b;
      PY[k] += (Y[k] - PY[k]) * b;
      PZ[k] += (Z[k] - PZ[k]) * b;
    }
  }

  /** Should a sum ever go wrong it is simply lying there, or gone, and nothing
   *  else notices. */
  private mend() {
    if (this.state === "leaving") this.gone = true;
    this.rest();
  }

  private rest() {
    const { X, Y, Z, U, V, AX, AY, AZ, crease, hold, n } = this.cloth;
    for (let k = 0; k < n; k++) {
      X[k] = this.home.x + U[k];
      Y[k] = this.home.y + V[k];
      Z[k] = 0;
    }
    for (const a of [AX, AY, AZ, crease]) a.fill(0);
    hold.fill(1);
    this.cloth.stop();
    this.pin = -1;
    this.press = 1;
    this.at = [this.home.x, this.home.y, 0];
    this.speed = [0, 0, 0];
    this.state = "flat";
    this.moved = true;
  }
}
