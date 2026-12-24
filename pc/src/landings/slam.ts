// Slam: the screen is a table and the windows lie on it. What is thrown slams down
// between them, and everything on the table jumps. A hard throw turns the window
// it lands on right over, with the thing still on it.
//
// What jumps comes down exactly where it was. As soon as it lies there again the
// live screen shows.
//
// Without a still of the screen nothing on it can jump. Then the table shows how
// hard it was: it is dented where the thing comes down (slam-dent.ts).

import { QUAD, Spring, clamp, easeIn, easeInOut, easeOut, lerp, rng, smooth, type Gl, type Mesh, type Program, type Values, type Vec2, type Vec3 } from "./gl";
import { APART, Later, SLANT, type Body, type Landing, type Lying, type Picture, type Point, type Rect, type Throw } from "./landing";
import { NOTHING, rim, type Layer, type OpenWindow, type Screen } from "./screen";
import { Dent, DentKit } from "./slam-dent";
import { CASTERS, HIDDEN, MASK, SLAB, TABLE, UNDER } from "./slam-shaders";

/** How fast things fall, in pixels a second each second. */
const FALL = 5600;
/** How far off the table something is carried. */
const CARRIED = 126;
/** A hop that is cut short by the next one goes over into it in this time. */
const OVER = 0.16;
/** A window reaches this far to each side at most to be turned over. */
const TURNABLE = 480;
/** This many dents with cracks in them at a time. */
const DENTS = 4;
/** How far around a thing the page shows its shadow. */
const SKIRT = 12;

type Basis = [Vec3, Vec3, Vec3];

/** The axes of something turned about its width, its height and its face. */
function basis(rx: number, ry: number, rz: number): Basis {
  const [cx, sx, cy, sy, cz, sz] = [Math.cos(rx), Math.sin(rx), Math.cos(ry), Math.sin(ry), Math.cos(rz), Math.sin(rz)];
  return [
    [cz * cy, sz * cy, -sy],
    [cz * sy * sx - sz * cx, sz * sy * sx + cz * cx, cy * sx],
    [cz * sy * cx + sz * sx, sz * sy * cx - cz * sx, cy * cx],
  ];
}

const FLAT = basis(0, 0, 0);

const along = (b: Basis, x: number, y: number, z: number): Vec3 => [0, 1, 2].map((i) => b[0][i] * x + b[1][i] * y + b[2][i] * z) as Vec3;

/** Up, over and exactly back, with two smaller ones after it. */
interface Hop {
  at: number;
  /** How fast it goes up. */
  v: number;
  /** How much of that is left after coming down. */
  keeps: number;
  /** Away from where it was hit. */
  away: Vec2;
  /** How far it leans. */
  leans: number;
  twist: number;
  /** All the way round, about its width or its height. */
  turn: "x" | "y" | null;
  /** When the next one took over. */
  cut: number;
}

interface Moment {
  z: number;
  /** How far through this one it is, and which of the three it is. */
  part: number;
  which: number;
}

function hopAt(h: Hop, now: number): Moment | null {
  let u = now - h.at;
  if (u < 0) return null;
  let { v } = h;
  for (let which = 0; which < 3; which++) {
    const long = (2 * v) / FALL;
    if (u < long) return { z: v * u - (FALL * u * u) / 2, part: u / long, which };
    u -= long;
    v *= h.keeps;
  }
  return { z: 0, part: 1, which: 3 };
}

function hopEnd(h: Hop): number {
  let sum = 0;
  let { v } = h;
  for (let i = 0; i < 3; i++) {
    sum += (2 * v) / FALL;
    v *= h.keeps;
  }
  return h.at + sum;
}

/** Anything flat that can be in the air: a window, the table, a board. */
abstract class Slab {
  hops: Hop[] = [];
  order = 0;
  at: Vec3;
  axes: Basis = FLAT;
  /** 0 on the table, 1 as soon as it is off it. */
  air = 0;
  drawn = false;
  constructor(
    readonly home: Point,
    readonly hw: number,
    readonly hh: number,
  ) {
    this.at = [home.x, home.y, 0];
  }

  get moving(): boolean {
    return this.hops.length > 0;
  }

  hop(h: Hop, now: number) {
    for (const old of this.hops) old.cut = Math.min(old.cut, Math.max(now, h.at));
    this.hops.push(h);
  }

  turning(now: number): number {
    const turn = this.hops.find((h) => h.turn && h.cut === Infinity);
    return turn ? Math.max(0, turn.at + (2 * turn.v) / FALL - now) : 0;
  }

  /** Whether it lies on the same place as `b`, or nearly. */
  over(b: { home: Point; hw: number; hh: number }, more = 0): boolean {
    return Math.abs(this.home.x - b.home.x) < this.hw + b.hw + more && Math.abs(this.home.y - b.home.y) < this.hh + b.hh + more;
  }

  /** All hops together: how high, how far off its place, how it is turned. */
  protected sum(now: number) {
    const s = { x: 0, y: 0, z: 0, rx: 0, ry: 0, rz: 0 };
    this.hops = this.hops.filter((h) => now < hopEnd(h) && now < h.cut + OVER);
    for (const h of this.hops) {
      const m = hopAt(h, now);
      if (!m) continue;
      const k = h.cut === Infinity ? 1 : 1 - smooth(h.cut, h.cut + OVER, now);
      const arc = Math.sin(Math.PI * m.part);
      const drift = arc * 9 * (m.which ? 0.2 : 1) * k;
      // No corner goes into the table.
      const lean = (half: number) => Math.asin(clamp((m.z / half) * 0.92, 0, 0.9)) * h.leans * (m.which % 2 ? -0.8 : 1);
      let ry = h.away[0] * lean(this.hw);
      let rx = -h.away[1] * lean(this.hh);
      if (h.turn && m.which === 0) {
        const full = Math.PI * 2 * lerp(m.part, easeInOut(m.part), 0.55);
        if (h.turn === "x") {
          rx = -Math.sign(h.away[1] || 1) * full;
          ry *= 0.4;
        } else {
          ry = Math.sign(h.away[0] || 1) * full;
          rx *= 0.4;
        }
      }
      s.x += h.away[0] * drift;
      s.y += h.away[1] * drift;
      s.z += m.z * k;
      s.rx += rx * k;
      s.ry += ry * k;
      s.rz += h.twist * arc * k;
    }
    return s;
  }
}

/** A window, or the table itself. */
class Plate extends Slab {
  /** 0 in its place, 1 as soon as any corner is out of it. */
  off = 0;
  constructor(
    readonly layer: Layer,
    readonly isTable: boolean,
  ) {
    const { x, y, width, height } = layer.rect;
    super({ x: x + width / 2, y: y + height / 2 }, width / 2, height / 2);
  }

  step(now: number) {
    const s = this.sum(now);
    this.at = [this.home.x + s.x, this.home.y + s.y, s.z];
    this.axes = basis(s.rx, s.ry, s.rz);
    this.air = smooth(0, 14, s.z);
    this.off = smooth(0, 1.5, Math.hypot(s.x, s.y) + Math.abs(s.rz) * Math.hypot(this.hw, this.hh) + s.z);
  }
}

/** A thrown thing: a thin board. */
class Board extends Slab implements Body {
  state: "fly" | "lie" | "wait" | "leave" | "tossed" | "gone" = "lie";
  /** What it lies on, and goes along with. */
  on: Plate | null = null;
  /** Seconds since it was thrown, or sent away. */
  t = 0;
  long = 1;
  from: Point = { x: 0, y: 0 };
  door: Point = { x: 0, y: 0 };
  power = 0.5;
  private spin: Vec3 = [0, 0, 0];
  private top = 0;
  private rz = 0;
  /** Where in the hand it is held. */
  held: Point | null = null;
  /** How far it is lifted, from 0 to 1. */
  readonly high = new Spring(0, 210, 19);
  readonly x: Spring;
  readonly y: Spring;
  private readonly leanX = new Spring(0, 160, 14);
  private readonly leanY = new Spring(0, 160, 14);
  private falling = false;
  onHit: ((board: Board, power: number) => void) | null = null;
  /** The dent it is going to make. */
  dent: Dent | null = null;

  constructor(
    readonly picture: Picture,
    readonly home: Point,
    readonly seed: number,
  ) {
    super(home, picture.width / 2, picture.height / 2);
    this.x = new Spring(home.x, 340, 30);
    this.y = new Spring(home.y, 340, 30);
  }

  get gone(): boolean {
    return this.state === "gone";
  }

  get landed(): boolean {
    return this.state === "lie" && !this.held && !this.falling;
  }

  settled = false;
  get still(): boolean {
    return this.settled && this.landed && !this.moving;
  }

  fly(t: Throw) {
    const rnd = rng(t.seed * 77);
    const P = t.power;
    this.state = "fly";
    this.t = t.late;
    this.from = t.from;
    this.power = P;
    this.long = lerp(0.78, 0.56, P);
    this.top = lerp(330, 620, P);
    this.rz = (rnd() - 0.5) * 0.16;
    this.spin = [(P > 0.6 ? -1 : -0.5) * Math.PI * 2, (rnd() - 0.5) * 1.4, (rnd() - 0.5) * 2.2];
  }

  go(door: Point) {
    this.state = "leave";
    this.t = 0;
    this.door = door;
  }

  toss(v: Point) {
    this.state = "tossed";
    this.held = null;
    this.x.v = v.x;
    this.y.v = v.y;
  }

  drop(to: Point, vx: number, vy: number) {
    this.held = null;
    this.falling = true;
    this.home.x = to.x;
    this.home.y = to.y;
    this.x.v = clamp(vx, -3000, 3000);
    this.y.v = clamp(vy, -3000, 3000);
  }

  step(dt: number, now: number, W: number, H: number) {
    this.t += dt;
    let [x, y, z, rx, ry, rz] = [this.home.x, this.home.y, 0, 0, 0, 0];
    /** How much it goes along with what it lies on. */
    let along_ = 1;
    switch (this.state) {
      case "fly": {
        const p = clamp(this.t / this.long);
        const { from, home, top, spin } = this;
        const k = 1 - Math.pow(1 - p, 1.25);
        x = lerp(from.x, home.x, k);
        y = lerp(from.y + 60, home.y, k);
        z = p < 0.43 ? lerp(120, top, easeOut(p / 0.43, 2)) : top * (1 - Math.pow((p - 0.43) / 0.57, 2.3));
        const q = 1 - easeInOut(p / 0.97);
        rx = spin[0] * q;
        ry = spin[1] * q;
        rz = spin[2] * q + this.rz;
        along_ = smooth(0.7, 1, p);
        if (p < 1) break;
        this.state = "lie";
        this.onHit?.(this, this.power);
        break;
      }
      case "wait":
      case "lie": {
        const { high, home, held, leanX, leanY } = this;
        // It lands a little askew and lies straight after its last small hop.
        this.rz *= this.moving ? Math.exp(-dt * 26) : 0;
        high.to = held ? 1 : 0;
        high.step(dt);
        if (!held) {
          this.x.to = home.x;
          this.y.to = home.y;
        }
        const up = Math.max(0, high.x);
        const wasX = this.x.x;
        const wasY = this.y.x;
        x = this.x.step(dt);
        y = this.y.step(dt);
        leanX.to = held ? clamp((x - wasX) / dt / 2600, -0.6, 0.6) : 0;
        leanY.to = held ? clamp((y - wasY) / dt / 2600, -0.6, 0.6) : 0;
        z = up * CARRIED;
        const free = Math.min(1, z / 60);
        ry = -leanX.step(dt) * free;
        rx = leanY.step(dt) * free;
        rz = this.rz;
        along_ = 1 - smooth(0, 0.3, up);
        if (this.falling && high.x < 0.03 && Math.hypot(x - home.x, y - home.y) < 0.6) {
          this.falling = false;
          high.x = high.v = 0;
          for (const [s, v] of [[this.x, home.x], [this.y, home.y]] as const) {
            s.x = v;
            s.v = 0;
          }
          this.onHit?.(this, 0.06);
        }
        break;
      }
      case "leave": {
        const p = this.t / 0.62;
        const k = easeIn(p, 1.7);
        x = lerp(this.x.x, lerp(this.x.x, this.door.x, 0.6), k);
        y = lerp(this.y.x, H + this.hh * 2.4, k);
        z = 930 * p * (1 - p * 0.72);
        rx = -Math.PI * 2 * easeIn(p, 1.25);
        ry = p * 0.6;
        rz = p * 0.5;
        along_ = 1 - smooth(0, 0.2, p);
        if (p >= 1) this.state = "gone";
        break;
      }
      case "tossed": {
        const faster = Math.exp(dt * 1.8);
        for (const s of [this.x, this.y]) {
          s.v *= faster;
          s.x += s.v * dt;
        }
        this.high.to = 1.5;
        this.leanX.to = clamp(this.x.v / 5200, -0.6, 0.6);
        this.leanY.to = clamp(this.y.v / 5200, -0.6, 0.6);
        x = this.x.x;
        y = this.y.x;
        z = Math.max(0, this.high.step(dt)) * CARRIED;
        ry = -this.leanX.step(dt);
        rx = this.leanY.step(dt);
        along_ = 0;
        const r = Math.hypot(this.hw, this.hh) * 1.25;
        if (x < -r || x > W + r || y < -r || y > H + r) this.state = "gone";
      }
    }

    // Its own small hops, on whatever it lies on.
    const s = this.sum(now);
    x += s.x;
    y += s.y;
    z += s.z;
    this.at = [x, y, Math.max(0, z)];
    this.axes = basis(rx + s.rx, ry + s.ry, rz + s.rz);
    this.air = smooth(0, 14, z);
    if (this.on && this.on.moving && along_ > 0) this.ride(this.on, along_);
  }

  private ride(on: Plate, k: number) {
    const [x, y, z] = this.at;
    const up = z + 7 * on.air;
    const [dx, dy, dz] = along(on.axes, x - on.home.x, y - on.home.y, up);
    const there: Vec3 = [on.at[0] + dx, on.at[1] + dy, on.at[2] + dz];
    const turned = this.axes.map((a) => along(on.axes, ...a)) as Basis;
    this.at = this.at.map((v, i) => lerp(v, there[i], k)) as Vec3;
    this.axes = this.axes.map((a, i) => {
      const mixed = a.map((v, j) => lerp(v, turned[i][j], k)) as Vec3;
      const long = Math.hypot(...mixed) || 1;
      return mixed.map((v) => v / long) as Vec3;
    }) as Basis;
    this.air = Math.max(this.air, on.air * k);
  }
}

/** Whether the shadow of one can fall on the other. */
function reaches(from: Slab, on: Slab): boolean {
  const wide = (s: Slab) => Math.abs(s.axes[0][0]) * s.hw + Math.abs(s.axes[1][0]) * s.hh;
  const tall = (s: Slab) => Math.abs(s.axes[0][1]) * s.hw + Math.abs(s.axes[1][1]) * s.hh;
  const up = Math.max(0, from.at[2] - on.at[2]) + 0.5 * Math.max(from.hw, from.hh) * from.air;
  const soft = 75 + up * 0.55;
  const dx = on.at[0] - from.at[0];
  const dy = on.at[1] - from.at[1];
  return dx > -(wide(from) + wide(on) + soft) && dx < wide(from) + wide(on) + soft + up * SLANT[0] && dy > -(tall(from) + tall(on) + soft) && dy < tall(from) + tall(on) + soft + up * SLANT[1];
}

/** How much of a board is on a window, and not on one in front of that. */
function shared(b: Board, p: Plate, front: readonly Plate[]): number {
  if (!b.over(p)) return 0;
  const N = 9;
  const inside = (s: Slab, x: number, y: number) => Math.abs(x - s.home.x) < s.hw && Math.abs(y - s.home.y) < s.hh;
  let n = 0;
  for (let i = 0; i < N * N; i++) {
    const x = b.home.x + ((((i % N) + 0.5) / N) * 2 - 1) * b.hw;
    const y = b.home.y + (((((i / N) | 0) + 0.5) / N) * 2 - 1) * b.hh;
    if (inside(p, x, y) && !front.some((f) => inside(f, x, y))) n++;
  }
  return n / (N * N);
}

export class Slam implements Landing {
  private readonly table: Program;
  private readonly slab: Program;
  private readonly under: Program;
  private readonly mask: Program;
  private readonly dentKit: DentKit;
  private readonly shape: Mesh;
  private readonly later = new Later();
  private screen: Screen | null = null;
  /** The lowest first. */
  private plates: Plate[] = [];
  private floor: Plate | null = null;
  private boards: Board[] = [];
  /** What lies there as plain elements. They jump too. */
  private lying: Board[] = [];
  private shock = { x: 0, y: 0, r: 0, a: 0 };
  private dents: Dent[] = [];

  constructor(private readonly g: Gl) {
    this.table = g.program(QUAD, TABLE);
    this.slab = g.program(SLAB.vertex, SLAB.fragment);
    this.under = g.program(UNDER.vertex, UNDER.fragment);
    this.mask = g.program(MASK.vertex, MASK.fragment);
    this.dentKit = new DentKit(g);
    this.shape = roundSlab(g, this.slab);
  }

  // ----- what happens ---------------------------------------------------------

  see(screen: Screen | null) {
    // A dent in the live screen cannot become one that shakes it.
    if (screen === this.screen || (screen && this.dents.some((d) => d.q > 0))) return;
    this.screen = screen;
    screen?.paint(NOTHING);
    this.plates = screen ? screen.windows.map((w) => new Plate(w, false)) : [];
    this.floor = screen ? new Plate(screen.wall, true) : null;
    this.plates.forEach((p, i) => (p.order = i + 1));
    if (!screen) this.shock.a = 0;
    this.seat();
  }

  around(lying: readonly Lying[]) {
    this.lying = lying.map(({ picture, at }) => {
      const known = this.lying.find((b) => b.picture === picture && b.home.x === at.x && b.home.y === at.y);
      return known ?? new Board(picture, { ...at }, 1);
    });
    this.seat();
  }

  /** Finds out what lies on what. A board goes along with the window that most of
   *  it is on, and one that lies on others with theirs. */
  private seat() {
    const base = this.plates.length + 1;
    const all = [...this.lying, ...this.boards];
    all.forEach((b, i) => {
      b.order = base + i * 0.4;
      b.on = this.plates.length === 0 ? this.floor : null;
      let most = 0;
      this.plates.forEach((p, j) => {
        const share = shared(b, p, this.plates.slice(j + 1));
        if (share > most) [most, b.on] = [share, p];
      });
      for (const lower of all.slice(0, i)) if (lower.on && b.over(lower) && lower.on.order > (b.on?.order ?? -1)) b.on = lower.on;
    });
  }

  get bodies(): readonly Board[] {
    return this.boards;
  }

  get busy(): boolean {
    return this.boards.length > 0 || this.dents.length > 0 || this.using;
  }

  get using(): boolean {
    return this.shock.a > 0 || [...this.plates, ...this.lying].some((p) => p.moving) || (this.floor?.moving ?? false);
  }

  reset() {
    this.boards = [];
    this.lying = [];
    for (const d of this.dents) d.free();
    this.dents = [];
    this.later.clear();
    this.see(null);
  }

  throw(t: Throw): Board {
    const board = new Board(t.picture, { ...t.to }, t.seed);
    board.fly(t);
    board.onHit = (b, power) => this.slam(b, power, t.crowd);
    this.boards.push(board);
    // Made now, or it would hold up the very frame in which it hits.
    if (!this.screen) board.dent = this.dent(board, t.power / (1 + 0.12 * t.crowd));
    this.seat();
    // It does not come down on a window that is upside down.
    if (board.on) board.long = Math.max(board.long, board.on.turning(this.g.time) + 0.06);
    return board;
  }

  lift(picture: Picture, at: Point, seed: number): Board {
    const board = new Board(picture, { ...at }, seed);
    board.onHit = (b, power) => this.slam(b, power, 1);
    // It may be in the middle of a hop.
    board.hops = this.lying.find((b) => b.picture === picture)?.hops ?? [];
    this.boards.push(board);
    this.seat();
    return board;
  }

  forget(body: Board) {
    this.boards = this.boards.filter((b) => b !== body);
    this.seat();
  }

  leave(bodies: readonly Board[], door: Point, thrown?: Point) {
    if (thrown) {
      for (const b of bodies) b.toss(thrown);
      return;
    }
    // The table gives them a push, the top one first.
    [...bodies].reverse().forEach((b, i) => {
      b.state = "wait";
      this.later.in(i * APART, () => {
        b.go(door);
        if (i > 0) return;
        if (this.screen) this.jump(b, 0.12, 1, null);
        else this.dent(b, 0.16).strike();
      });
    });
  }

  grab(body: Board, x: number, y: number) {
    body.held = { x: x - body.x.x, y: y - body.y.x };
    body.x.to = body.x.x;
    body.y.to = body.y.x;
  }

  drag(body: Board, x: number, y: number) {
    if (!body.held) return;
    body.x.to = x - body.held.x;
    body.y.to = y - body.held.y;
  }

  where(body: Board): Point {
    return { x: body.x.x, y: body.y.x };
  }

  drop(body: Board, to: Point, vx: number, vy: number) {
    body.drop(to, vx, vy);
    this.seat();
  }

  private dent(board: Board, force: number): Dent {
    const { home, hw, hh, seed } = board;
    const many = this.dents.length >= DENTS;
    const made = new Dent(this.g, this.dentKit, { ...home, hw, hh, seed, force: many ? Math.min(force, 0.19) : force });
    this.dents.push(made);
    return made;
  }

  private slam(board: Board, power: number, crowd: number) {
    const now = this.g.time;
    const { on } = board;
    if (!this.screen) {
      (board.dent ?? this.dent(board, power)).strike();
      board.dent = null;
      // It rocks, because the ground it came down on is no longer even.
      const twist = (rng(board.seed * 13)() - 0.5) * 0.16;
      board.hop({ at: now + 0.02, v: 230 + 400 * power, keeps: 0.34, away: [twist * 3, -1], leans: 1, twist, turn: null, cut: Infinity }, now);
      return;
    }
    // Only one that comes alone turns a window over.
    const alone = crowd === 0 && this.boards.length === 1;
    this.jump(board, power, crowd, alone && power > 0.84 ? this.turned(board) : null);
    const up = on ? 170 + 150 * power : 260 + 420 * power;
    board.hop({ at: now + 0.02, v: up, keeps: 0.3, away: [0, -1], leans: 0.85, twist: 0, turn: null, cut: Infinity }, now);
  }

  /** The window that goes over: the one it landed on, or one close by. */
  private turned(board: Board): Plate | null {
    const far = (p: Plate) => Math.hypot(Math.max(0, Math.abs(p.home.x - board.home.x) - p.hw), Math.max(0, Math.abs(p.home.y - board.home.y) - p.hh));
    const near = this.plates.filter((p) => Math.min(p.hw, p.hh) < TURNABLE && far(p) < 260).sort((a, b) => far(a) - far(b) || b.order - a.order);
    const on = board.on && near.includes(board.on) ? board.on : null;
    return on ?? near[0] ?? null;
  }

  /** Everything on the table jumps, away from `from`. What lies on top jumps higher
   *  and sooner than what is under it, so nothing goes through anything. */
  private jump(from: Board, power: number, crowd: number, turn: Plate | null) {
    const { floor, plates, lying, boards } = this;
    if (!floor) return;
    const now = this.g.time;
    const { x, y } = from.home;
    // Many at once would keep the windows in the air for good.
    const force = power / (1 + 0.35 * Math.max(0, crowd - 1));
    this.shock = { x, y, r: 0, a: Math.max(this.shock.a, 9 + 17 * force) };
    const rnd = rng(Math.round(now * 977) + from.seed);
    const strike = (b: Slab, v: number, leans: number): Hop => {
      const dx = b.home.x - x;
      const dy = b.home.y - y;
      const far = Math.hypot(Math.max(0, Math.abs(dx) - b.hw), Math.max(0, Math.abs(dy) - b.hh));
      const long = Math.hypot(dx, dy) || 1;
      return {
        at: now + far / 3200 + 0.008,
        v: v * lerp(0.6, 1, Math.exp(-far / 900)),
        keeps: 0.33,
        away: [dx / long, dy / long],
        leans,
        twist: (rnd() - 0.5) * 0.07,
        turn: null,
        cut: Infinity,
      };
    };

    const struck = plates.map((plate) => ({ plate, hop: strike(plate, lerp(420, 1330, Math.pow(force, 0.85)), 0.82) }));
    for (const { plate, hop } of struck) {
      if (plate !== turn) continue;
      const wide = Math.abs(hop.away[0] / plate.hw) > Math.abs(hop.away[1] / plate.hh);
      hop.turn = (wide && plate.hw < TURNABLE) || plate.hh >= TURNABLE ? "y" : "x";
      hop.keeps = 0.2;
      // High enough for its far edge to clear the table.
      hop.v = Math.max(2150, Math.sqrt(2.5 * FALL * (hop.turn === "y" ? plate.hw : plate.hh)));
    }
    // Two that carry the same thing count as lying on each other.
    const touch = (a: Plate, b: Plate) => a.over(b) || [...lying, ...boards].some((o) => o.on === a && o.over(b));
    struck.forEach((low, i) => {
      for (const high of struck.slice(i + 1)) {
        if (!touch(high.plate, low.plate)) continue;
        high.hop.v = Math.max(high.hop.v, low.hop.v * 1.14);
        high.hop.at = Math.min(high.hop.at, low.hop.at - 0.012);
        high.hop.leans = Math.min(high.hop.leans, 0.6);
      }
    });
    for (const { plate, hop } of struck) if (plate.turning(now) === 0) plate.hop(hop, now);

    // With no window on it, it is the one window over the whole screen that jumps.
    if (plates.length === 0) floor.hop({ ...strike(floor, lerp(260, 640, force), 0.3), at: now, twist: 0 }, now);
    lying.forEach((b, i) => b.hop({ ...strike(b, (b.on ? 130 + 150 * force : 220 + 400 * force) * (1 + 0.06 * i), 0.7) }, now));
  }

  step(dt: number) {
    const { g, shock, boards, plates, lying, floor } = this;
    const now = g.time;
    this.later.step(dt);
    if (shock.a > 0) {
      shock.r += dt * 2300;
      shock.a *= Math.exp(-dt * 5.2);
      if (shock.a < 0.12 || shock.r > Math.hypot(g.W, g.H) + 250) shock.a = 0;
    }
    floor?.step(now);
    for (const p of plates) p.step(now);
    for (const b of [...lying, ...boards]) b.step(dt, now, g.W, g.H);
    for (const b of boards) {
      b.settled = !(floor?.moving ?? false) && ![...plates, ...lying].some((p) => p.moving && b.over(p, 60)) && b.on?.moving !== true;
    }
    for (const b of boards) {
      // It will not come down any more, so its dent will not come either.
      if (b.dent && b.state !== "fly") {
        this.dents = this.dents.filter((d) => d !== b.dent);
        b.dent.free();
        b.dent = null;
      }
    }
    for (const d of this.dents) d.step(dt);
    for (const d of this.dents) if (d.over) d.free();
    this.dents = this.dents.filter((d) => !d.over);
    this.boards = boards.filter((b) => !b.gone);
  }

  // ----- drawing --------------------------------------------------------------

  /** What has to be drawn: all that moves, and what lies on any of that. And the
   *  windows under a plain element that jumps: the live screen has that element on
   *  it, so around its place nothing of the live screen can show. */
  private choose(): Slab[] {
    const { boards, lying } = this;
    const there: Slab[] = [...this.plates, ...lying];
    const all: Slab[] = [...there, ...boards];
    const floor = this.floor?.moving ?? false;
    for (const s of all) s.drawn = floor || s.moving || (s instanceof Board && (s.on?.moving === true || boards.includes(s)));
    const joins = (s: Slab, i: number) =>
      there.slice(0, i).some((low) => low.drawn && s.over(low, SKIRT)) || (s instanceof Plate && lying.some((b) => b.drawn && b.over(s, SKIRT)));
    for (let more = true; more; ) {
      more = false;
      there.forEach((s, i) => {
        if (!s.drawn && joins(s, i)) s.drawn = more = true;
      });
    }
    return all.filter((s) => s.drawn);
  }

  /** From the back to the front. What is on top stays on top, however much they
   *  lean, and only what lies on a window that shows its back is behind that. */
  private stack(shown: readonly Slab[]): Slab[] {
    const eye = this.g.eyeAt;
    const away = (p: Plate) => p.axes[2].reduce((sum, v, i) => sum + v * (eye[i] - p.at[i]), 0) < 0;
    const behind = (s: Slab, p: Slab) => s instanceof Board && s.on === p && (s.landed || s.state === "wait") && away(s.on);
    const all: Slab[] = [];
    for (const s of shown) {
      if (s instanceof Plate) all.push(...shown.filter((b) => behind(b, s)).reverse(), s);
      else if (!all.includes(s)) all.push(s);
    }
    return all;
  }

  draw() {
    const { g, screen, floor, plates, shock } = this;
    const { gl } = g;
    if (!this.busy) return;
    const shown = this.stack(this.choose());
    const proj = g.proj(true);

    // What is in the air throws a shadow, the boards that are thrown before all else.
    const casters = shown
      .filter((s) => s.air > 0.001)
      .sort((a, b) => Number(b instanceof Board) - Number(a instanceof Board) || b.order - a.order)
      .slice(0, CASTERS);
    const light: Values = { uEye: g.eyeAt, uProj: proj };
    /** The shadows that can fall on something. */
    const shadows = (on: Slab | null): Values => {
      const near = on ? casters.filter((s) => s !== on && reaches(s, on)) : casters;
      const C = new Float32Array(CASTERS * 4);
      const [X, Y, Z, half] = Array.from({ length: 4 }, () => new Float32Array(CASTERS * 3));
      near.forEach((s, i) => {
        C.set([...s.at, s.order], i * 4);
        X.set(s.axes[0], i * 3);
        Y.set(s.axes[1], i * 3);
        Z.set(s.axes[2], i * 3);
        half.set([s.hw, s.hh, (s instanceof Board ? 0.46 : 0.42) * s.air], i * 3);
      });
      return { uN: near.length, uC: C, uX: X, uY: Y, uZ: Z, uH: half };
    };

    // ----- the table
    const hide = new Float32Array(HIDDEN * 4);
    let hidden = 0;
    const conceal = (r: Rect, more: number) => {
      if (hidden < HIDDEN) hide.set([r.x - more, r.y - more, r.width + 2 * more, r.height + 2 * more], 4 * hidden++);
    };
    const fronts = [...plates].reverse();
    const drawn = new Float32Array(6);
    fronts.forEach((p, i) => {
      drawn[i] = p.drawn ? 1 : 0;
      if (p.drawn) conceal(p.layer.rect, 1);
    });
    const edge = (window: OpenWindow) => rim(plates.find((p) => p.layer.rect === window)?.off ?? 0);
    for (const b of this.lying) if (b.drawn) conceal({ x: b.home.x - b.hw, y: b.home.y - b.hh, width: b.hw * 2, height: b.hh * 2 }, SKIRT);
    const layer: Values = screen && floor ? { ...screen.of(floor.layer, edge), uSeen: true } : { uSeen: false, uOverCount: 0 };
    const pose: Values = floor ? { uAt: floor.at, uAx: floor.axes[0], uAy: floor.axes[1], uAz: floor.axes[2] } : {};
    g.blend(null);
    if (hidden > 0 || casters.length > 0 || shock.a > 0 || floor?.moving) {
      this.table.use({
        ...light,
        ...shadows(null),
        ...layer,
        ...pose,
        uMoves: floor?.moving ?? false,
        uShock: [shock.x, shock.y, shock.r, shock.a],
        uHide: hide,
        uHideCount: hidden,
        uDrawn: drawn,
      });
      g.fill();
    }

    // ----- what a slam did to it
    gl.clearDepth(1);
    gl.clear(gl.DEPTH_BUFFER_BIT);
    g.blend("over");
    if (this.dents.length > 0) {
      this.keepClear();
      for (const d of this.dents) d.ground();
      gl.clear(gl.DEPTH_BUFFER_BIT);
    }

    // ----- what lies on it
    gl.depthFunc(gl.LEQUAL);
    shown.forEach((s, i) => {
      const board = s instanceof Board ? s : null;
      if (board && s.air < 1) {
        this.under.use({ uProj: proj, uAt: s.at, uAx: s.axes[0], uAy: s.axes[1], uHalf: [s.hw, s.hh], uK: 1 - s.air });
        g.strip();
      }
      // Each has a part of the depth to itself, in front of all before it.
      gl.enable(gl.DEPTH_TEST);
      gl.depthRange(1 - (i + 1) / shown.length, 1 - i / shown.length);
      this.slab.use({
        ...light,
        ...shadows(s),
        ...(board
          ? { uItem: board.picture, uWindow: false, uR: 0 }
          : { ...screen?.of((s as Plate).layer, edge), uWindow: true, uR: (s as Plate).layer.rect.round, uHome: [s.home.x, s.home.y] }),
        uAt: s.at,
        uAx: s.axes[0],
        uAy: s.axes[1],
        uAz: s.axes[2],
        uHalf: [s.hw, s.hh],
        uThick: Math.max(0.6, (board ? 5 : 9) * s.air),
        uAir: s.air,
        uOrder: s.order,
      });
      this.shape.draw();
      gl.disable(gl.DEPTH_TEST);
    });
    gl.depthRange(0, 1);
    gl.depthFunc(gl.LESS);
    for (const d of this.dents) d.air(g.proj());
    g.blend(null);
    gl.bindVertexArray(null);
  }

  /** The page shows what lies there, under this canvas. No dent may cover that. */
  private keepClear() {
    const { gl } = this.g;
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.ALWAYS);
    gl.colorMask(false, false, false, false);
    for (const { home, hw, hh } of this.lying) {
      this.mask.use({ uRect: [home.x, home.y, hw, hh] });
      this.g.strip();
    }
    gl.colorMask(true, true, true, true);
    gl.disable(gl.DEPTH_TEST);
  }
}

/** Front, back and sides of a slab, as circles of corners that the shader moves
 *  out to where they belong. */
function roundSlab(g: Gl, program: Program): Mesh {
  const places: number[] = [];
  const normals: number[] = [];
  const index: number[] = [];
  const PER_CORNER = 7;
  const ring: Vec2[] = [];
  for (let corner = 0; corner < 4; corner++) {
    const sx = corner === 0 || corner === 3 ? 1 : -1;
    const sy = corner < 2 ? 1 : -1;
    for (let i = 0; i <= PER_CORNER; i++) {
      const a = ((corner + i / PER_CORNER) * Math.PI) / 2;
      // Never quite 0, or it would not be known which corner it belongs to.
      ring.push([sx * Math.max(2e-3, Math.abs(Math.cos(a))), sy * Math.max(2e-3, Math.abs(Math.sin(a)))]);
    }
  }
  const count = ring.length;
  for (const [z, nz] of [
    [1, 1],
    [0, -1],
  ]) {
    const middle = places.length / 3;
    places.push(0, 0, z);
    normals.push(0, 0, nz);
    for (const [x, y] of ring) {
      places.push(x, y, z);
      normals.push(0, 0, nz);
    }
    for (let i = 0; i < count; i++) index.push(middle, middle + 1 + i, middle + 1 + ((i + 1) % count));
  }
  const first = places.length / 3;
  for (const [x, y] of ring) {
    const long = Math.hypot(x, y);
    for (const z of [1, 0]) {
      places.push(x, y, z);
      normals.push(x / long, y / long, 0);
    }
  }
  for (let i = 0; i < count; i++) {
    const a = first + i * 2;
    const b = first + ((i + 1) % count) * 2;
    index.push(a, a + 1, b, b, a + 1, b + 1);
  }
  return g.mesh({ aP: [3, new Float32Array(places)], aN: [3, new Float32Array(normals)] }, new Uint16Array(index), program);
}
