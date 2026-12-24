// Glass: the desktop is the front of a thick sheet of glass. Things come through
// it from behind, and then the glass heals. They leave the way they came.
//
// Everything that lies on the screen is part of the picture in the glass, so a
// second throw at the same place goes through the first as well. A throw that
// comes while a hole nearby is still open takes that one.
//
// Without a still of the screen it is a clear sheet in front of the live desktop
// that breaks, and nothing behind it moves.

import { PASS, QUAD, Spring, clamp, easeOut, lerp, rng, smooth, type Gl, type Mesh, type Program, type Target, type Texture } from "./gl";
import { Break, MOST, THICK, type Hit, type Slot } from "./glass-break";
import { BEHIND, BLUR, CRACKS, HOLE, NEAREST, PIECE, PIECE_SHADOW, RESTING, SHEET, THING, THING_SHADOW } from "./glass-shaders";
import type { Body, Landing, Lying, Picture, Point, Throw } from "./landing";
import type { Screen } from "./screen";

/** This many breaks at a time. */
const BREAKS = 3;
/** Things start this far behind the glass, and are lost sight of there. */
const DEPTH = 1750;
/** While the last pieces go back it floats this far above them. */
const AFLOAT = 15;
/** How far off the glass something is carried. */
const CARRIED = 74;

const ease = (h: number) => {
  h = clamp(h);
  return h * h * h * (h * (h * 6 - 15) + 10);
};

type V3 = [number, number, number];

export class Board implements Body {
  readonly picture: Picture;
  home: Point;
  state: "come" | "push" | "rest" | "wait" | "sink" | "tossed" | "gone" = "come";
  t = 0;
  readonly hw: number;
  readonly hh: number;
  /** When it hits the glass, and how long it stands against it. */
  readonly hit: number;
  wait: number;
  /** The place on the glass it hits. */
  through: Point;
  readonly power: number;
  readonly from: Point;
  readonly seed: number;
  /** The break it comes through, or goes back through. */
  hole: Break | null = null;
  /** Which of the few places for something seen through the glass it has. */
  glimpse = -1;
  /** How much of it can be seen through the glass. */
  there = 1;
  held: Point | null = null;
  door: Point = { x: 0, y: 0 };
  readonly x = new Spring(0, 520, 41);
  readonly y = new Spring(0, 520, 41);
  readonly z = new Spring(0, 520, 41);
  /** Positive: the top edge comes toward us. */
  readonly pitch = new Spring(0, 300, 27);
  readonly yaw = new Spring(0, 260, 25);
  readonly roll = new Spring(0, 200, 21);
  private readonly tilt: number;
  private readonly lean: number;
  /** How far its foremost corner stands out when it hits. */
  private readonly ext: number;
  private rested = false;
  /** 1 once it is drawn as large as its picture, however high it floats. */
  sized = 0;
  private start: V3 = [0, 0, 0];
  private bent = 0;

  constructor(
    private readonly g: Gl,
    t: { picture: Picture; from: Point; to: Point; power: number; seed: number },
  ) {
    const { picture, from, to, power, seed } = t;
    this.picture = picture;
    this.home = to;
    this.from = from;
    this.power = power;
    this.seed = seed;
    const hw = (this.hw = picture.width / 2);
    const hh = (this.hh = picture.height / 2);
    const rnd = rng(seed + 5);
    this.hit = lerp(0.46, 0.31, power);
    this.wait = lerp(0.085, 0.05, power);
    this.tilt = lerp(0.98, 0.62, power) * lerp(1, 0.86, clamp((hh - 120) / 80));
    this.lean = clamp((to.x - from.x) * 0.0005, -0.22, 0.22) + (rnd() - 0.5) * 0.12;
    const way = Math.atan2(to.y - from.y, to.x - from.x);
    this.through = { x: to.x - Math.cos(way) * hh * 0.12, y: to.y - Math.sin(way) * hh * 0.26 };
    this.pitch.x = this.tilt;
    this.roll.x = this.lean;
    this.yaw.x = this.lean * 1.1;
    const { u, v } = this.axes();
    this.ext = Math.abs(u[2]) * hw + Math.abs(v[2]) * hh;
  }

  /** It was lying on the glass all along. */
  lieAt(at: Point) {
    this.state = "rest";
    this.home = at;
    this.x.x = this.x.to = at.x;
    this.y.x = this.y.to = at.y;
    for (const s of [this.pitch, this.yaw, this.roll]) s.x = 0;
    this.rested = true;
    this.sized = 1;
  }

  get springs() {
    return [this.x, this.y, this.z, this.pitch, this.yaw, this.roll];
  }

  /** Its own directions: along its width, down its height, and out of its face. */
  axes(): { u: V3; v: V3; n: V3 } {
    const { pitch, yaw, roll } = this;
    const [cp, sp, cy, sy, cr, sr] = [Math.cos(pitch.x), Math.sin(pitch.x), Math.cos(yaw.x), Math.sin(yaw.x), Math.cos(roll.x), Math.sin(roll.x)];
    const turn = (x: number, y: number, z: number): V3 => {
      const a = x * cr - y * sr;
      const b = x * sr + y * cr;
      const c = -b * sp + z * cp;
      return [a * cy + c * sy, b * cp + z * sp, -a * sy + c * cy];
    };
    return { u: turn(1, 0, 0), v: turn(0, 1, 0), n: turn(0, 0, 1) };
  }

  /** It is off the glass on the near side, all of it. */
  get out(): boolean {
    return this.state === "rest" || (this.state === "push" && this.t - this.hit - this.wait > 0.36);
  }

  get landed(): boolean {
    return this.rested || (this.state === "push" && this.t - this.hit - this.wait > 0.58);
  }

  private near(): boolean {
    const { x, y, z, pitch, yaw, roll, home } = this;
    const tilted = Math.max(Math.abs(pitch.x), Math.abs(yaw.x), Math.abs(roll.x)) * Math.max(this.hw, this.hh);
    return Math.abs(x.x - home.x) + Math.abs(y.x - home.y) + Math.abs(z.x) + tilted < 0.16 && Math.hypot(x.v, y.v, z.v) < 6;
  }

  get flat(): boolean {
    return this.state === "rest" && !this.held && this.near();
  }

  /** The glass around it is whole again as well. */
  settled = false;

  get still(): boolean {
    return this.settled && this.flat;
  }

  get gone(): boolean {
    return this.state === "gone";
  }

  /** What is drawn: its middle and half its size. */
  get shown(): { at: V3; half: [number, number] } {
    const { x, y, z, sized, hw, hh } = this;
    const [ax, ay] = this.at(x.x, y.x, z.x);
    const k = lerp(1, (this.g.eye - z.x) / this.g.eye, sized);
    return { at: [lerp(x.x, ax, sized), lerp(y.x, ay, sized), z.x], half: [hw * k, hh * k] };
  }

  /** The place at depth `z` that is seen at (x, y). */
  private at(x: number, y: number, z: number): [number, number] {
    const { W, H, eye } = this.g;
    const k = (eye - z) / eye;
    return [W / 2 + (x - W / 2) * k, H / 2 + (y - H / 2) * k];
  }

  private flight(t: number): V3 {
    const k = clamp(t / this.hit);
    const e = lerp(k, easeOut(k, 1.6), 0.5);
    const [x, y] = this.at(this.from.x, this.from.y + 40, -DEPTH);
    return [lerp(x, this.through.x, e), lerp(y, this.through.y + this.hh * Math.cos(this.tilt), e), lerp(-DEPTH, -THICK - 3 - this.ext, e)];
  }

  sink(door: Point) {
    this.state = "sink";
    this.rested = false;
    this.t = 0;
    this.door = door;
    this.held = null;
    this.start = [this.x.x, this.y.x, this.z.x];
    this.bent = this.pitch.x;
  }

  toss(v: Point) {
    this.state = "tossed";
    this.rested = false;
    this.held = null;
    this.t = 0;
    this.x.v = v.x;
    this.y.v = v.y;
  }

  step(dt: number) {
    this.t += dt;
    this.sized += ((this.state === "rest" && !this.held ? 1 : 0) - this.sized) * (1 - Math.exp(-dt * 9));
    // There may still be pieces on their way under it.
    const afloat = this.hole && this.hole.mode === "out" && this.hole.t < this.hole.home ? AFLOAT : 0;
    const { x, y, z, pitch, yaw, roll, hw, hh, power: P, through, home } = this;
    switch (this.state) {
      case "come": {
        const now = this.flight(this.t);
        const before = this.flight(this.t - 0.004);
        [x, y, z].forEach((s, i) => {
          s.x = now[i];
          s.v = (now[i] - before[i]) / 0.004;
        });
        const k = clamp(this.t / this.hit);
        pitch.x = this.tilt * lerp(0.72, 1, smooth(0, 1, k));
        roll.x = this.lean * lerp(1.7, 1, k);
        yaw.x = this.lean * 1.1;
        this.there = smooth(0, 0.22, k);
        if (k < 1) return;
        this.state = "push";
        for (const s of [x, y, z]) s.v *= 0.05;
        return;
      }
      case "push": {
        // It stands against the glass for a moment, then slides through along its own
        // plane, and lies down flat.
        const q = this.t - this.hit - this.wait;
        const s = Math.sin(this.tilt);
        const c = Math.cos(this.tilt);
        const go = ease((q + 0.03) / lerp(0.36, 0.27, P));
        const low = lerp(-THICK - 2 * hh * s, lerp(46, 74, P), go);
        const flat = ease((q - lerp(0.1, 0.07, P)) / lerp(0.46, 0.42, P));
        const down = ease((q - 0.62) / 0.5);
        pitch.to = this.tilt * (1 - flat) - 0.05 * Math.sin(Math.PI * clamp((q - 0.42) / 0.5));
        const high = lerp(low, lerp(58, 74, P), smooth(0.15, 0.5, q)) + hh * Math.sin(Math.max(0, pitch.to)) * (1 - 0.25 * flat);
        z.to = lerp(high - (this.ext - hh * s + 3) * (1 - go), afloat, down);
        y.to = lerp(through.y + hh * c - 2 * hh * c * go, home.y, ease((q - 0.12) / 0.5));
        x.to = lerp(through.x, home.x, go);
        roll.to = this.lean * 0.35 * (1 - ease(q / 0.8));
        yaw.to = this.lean * 0.9 * (1 - flat);
        for (const spring of this.springs) spring.step(dt);
        if (q < 1.14) return;
        this.state = "rest";
        this.rested = true;
        return;
      }
      case "wait":
      case "rest": {
        const { held } = this;
        x.k = y.k = held ? 340 : 260;
        x.c = y.c = held ? 30 : 29;
        if (!held) {
          x.to = home.x;
          y.to = home.y;
        }
        const much = held ? 0.00016 : 0.00012;
        const most = held ? 0.34 : 0.25;
        yaw.to = clamp(x.v * much, -most, most);
        pitch.to = clamp(-y.v * much, -most, most);
        roll.to = held ? clamp(x.v * 0.00003, -0.08, 0.08) : 0;
        // No corner may dip into the glass.
        const lift = (a: number, b: number) => Math.abs(Math.sin(a)) * hw + Math.abs(Math.sin(b)) * hh;
        z.to = Math.max(held ? CARRIED : afloat, lift(yaw.to, pitch.to), lift(yaw.x, pitch.x) - 0.05);
        for (const s of this.springs) s.step(dt);
        z.x = Math.max(0, z.x);
        if (this.flat) {
          for (const s of this.springs) s.x = s.v = 0;
          x.x = home.x;
          y.x = home.y;
        }
        return;
      }
      case "sink": {
        // It leans back, its foot goes in first, and it slides down and away.
        const q = this.t;
        const { H } = this.g;
        const e = clamp((q - 0.085) / 0.6);
        const f = Math.pow(e, 1.75);
        const dip = smooth(0, 0.1, q);
        pitch.x = lerp(this.bent, 0.66, smooth(0.05, 0.32, q));
        z.x = this.start[2] * (1 - dip) + 5 * dip + hh * Math.sin(Math.max(pitch.x, 0)) * 0.45 * (1 - smooth(0.1, 0.34, q)) - 1500 * f;
        const [ax, ay] = this.at(lerp(this.start[0], this.door.x, 0.45), H + hh * 0.8, -1500);
        x.x = lerp(this.start[0], ax, f);
        y.x = lerp(this.start[1], ay, Math.pow(e, 1.9));
        yaw.x *= Math.exp(-dt * 8);
        roll.x *= Math.exp(-dt * 8);
        this.there = 1 - smooth(0.42, 0.66, q);
        if (q > 0.68) this.state = "gone";
        return;
      }
      case "tossed": {
        const { W, H } = this.g;
        const faster = Math.exp(dt * 1.8);
        x.v *= faster;
        y.v *= faster;
        x.x += x.v * dt;
        y.x += y.v * dt;
        z.to = CARRIED + 60;
        yaw.to = clamp(x.v * 0.00016, -0.5, 0.5);
        pitch.to = clamp(-y.v * 0.00016, -0.5, 0.5);
        for (const s of [z, pitch, yaw, roll]) s.step(dt);
        const r = Math.hypot(hw, hh) * 1.15;
        if (x.x < -r || x.x > W + r || y.x < -r || y.x > H + r) this.state = "gone";
      }
    }
  }
}

/** A break waiting for a free place. */
interface Wanted {
  body: Board;
  hit: Hit;
}

export class Glass implements Landing {
  private readonly nearest: Program;
  private readonly sheet: Program;
  private readonly cracks: Program;
  private readonly holes: Program;
  private readonly piece: Program;
  private readonly pieceShadow: Program;
  private readonly blur: Program;
  private readonly thing: Program;
  private readonly thingShadow: Program;
  private readonly resting: Program;
  private readonly slots: Slot[];
  /** Shadows of the pieces, of the things, and room to blur them in. */
  private readonly shards: Target;
  private readonly things: Target;
  private readonly spare: Target;
  private readonly face: Mesh;
  private readonly sides: Mesh;

  private boards: Board[] = [];
  private breaks: Break[] = [];
  private wanted: Wanted[] = [];
  /** What goes down together with the one its break is for. */
  private readonly together = new Map<Board, readonly Board[]>();
  private screen: Screen | null = null;
  /** There is no picture in the glass. That stays so until all of it has healed. */
  private bare = false;
  private lying: readonly Lying[] = [];
  /** The map of the pieces' shadows has nothing on it. */
  private clear = false;

  constructor(private readonly g: Gl) {
    const { gl, W, H } = g;
    this.nearest = g.program(NEAREST.vertex, NEAREST.fragment);
    this.sheet = g.program(QUAD, SHEET);
    this.cracks = g.program(QUAD, CRACKS);
    this.holes = g.program(HOLE.vertex, HOLE.fragment);
    this.piece = g.program(PIECE.vertex, PIECE.fragment);
    this.pieceShadow = g.program(PIECE_SHADOW.vertex, PIECE_SHADOW.fragment);
    this.blur = g.program(PASS, BLUR);
    this.thing = g.program(THING.vertex, THING.fragment);
    this.thingShadow = g.program(THING_SHADOW.vertex, THING_SHADOW.fragment);
    this.resting = g.program(RESTING.vertex, RESTING.fragment);

    const k = Math.min(1.5, Math.sqrt(2.4e6 / (W * H)));
    const w = Math.round(W * k);
    const h = Math.round(H * k);
    const depth = gl.createRenderbuffer();
    gl.bindRenderbuffer(gl.RENDERBUFFER, depth);
    gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH_COMPONENT24, w, h);
    this.slots = Array.from({ length: BREAKS }, () => {
      const near = g.target(w, h, { float: true });
      const shape = g.target(w, h);
      gl.bindFramebuffer(gl.FRAMEBUFFER, near.fb);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT1, gl.TEXTURE_2D, shape.tex, 0);
      gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, depth);
      gl.drawBuffers([gl.COLOR_ATTACHMENT0, gl.COLOR_ATTACHMENT1]);
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      return { pose: g.numbers(MOST, 3), near, shape, busy: false };
    });
    const [sw, sh] = [Math.ceil(W / 4), Math.ceil(H / 4)];
    this.shards = g.target(sw, sh);
    this.things = g.target(sw, sh);
    this.spare = g.target(sw, sh);

    const round = [1, 1, -1, 1, -1, -1, 1, -1];
    const flat = [0, 1, 2, 0, 2, 3].flatMap((i) => [round[i * 2], round[i * 2 + 1], 0]);
    const band = [0, 1, 2, 3].flatMap((i) => {
      const j = (i + 1) % 4;
      const [a, b] = [[round[i * 2], round[i * 2 + 1]], [round[j * 2], round[j * 2 + 1]]];
      return [...a, 0, ...b, 0, ...b, 1, ...a, 0, ...b, 1, ...a, 1];
    });
    this.face = g.mesh({ aCorner: [3, new Float32Array(flat)] }, null, this.thing);
    this.sides = g.mesh({ aCorner: [3, new Float32Array(band)] }, null, this.thing);
  }

  // ----- what happens ---------------------------------------------------------

  see(screen: Screen | null) {
    // As long as nothing has cracked yet nobody can tell the difference.
    if (this.bare && this.breaks.some((b) => b.t > b.t0)) return;
    if (screen && this.breaks.length > 0 && this.bare) screen.paint(this.lying);
    this.screen = screen;
    this.bare = !screen;
  }

  around(lying: readonly Lying[]) {
    this.lying = lying;
  }

  get bodies(): readonly Board[] {
    return this.boards;
  }

  get busy(): boolean {
    return this.boards.length > 0 || this.breaks.length > 0;
  }

  get using(): boolean {
    return this.breaks.length > 0 && !this.bare;
  }

  reset() {
    for (const b of this.breaks) b.free();
    this.breaks = [];
    this.boards = [];
    this.wanted = [];
    this.screen = null;
  }

  throw(t: Throw): Board {
    const board = new Board(this.g, t);
    board.t = t.late;
    this.glimpse(board);
    this.boards.push(board);
    const { power: P, hw, hh, through } = board;
    const near = this.opened("out", t.to, 60);
    if (near) {
      this.take(board, near);
      return board;
    }
    const wide: [number, number] = [Math.max(hw * 0.92, lerp(120, 330, P)), lerp(92, 265, P)];
    const hit: Hit = {
      mode: "out",
      ...through,
      seed: t.seed,
      power: P,
      dir: Math.atan2(t.to.y - t.from.y, t.to.x - t.from.x),
      t0: board.hit,
      wait: board.wait,
      reach: lerp(330, 1250, Math.pow(P, 1.35)),
      rings: lerp(215, 640, P),
      radials: Math.round(8 + 9 * Math.sqrt(P)),
      speed: lerp(5200, 9200, P),
      rim: lerp(150, 285, P),
      hole: wide,
      box: { ...t.to, hw, hh },
      way: { x: through.x, y: through.y - 10, hw: hw * 0.99, hh: lerp(46, 84, P) },
      heal: lerp(0.72, 0.84, P),
      close: lerp(0.46, 0.62, P),
      sweep: 0.3,
      tip: lerp(0.13, 0.25, P),
      lift: lerp(7, 17, P),
      push: lerp(2, 5, P),
      fall: lerp(70, 230, P),
    };
    // What is still healing somewhere has to be done when this one hits.
    for (const b of this.breaks) if (!b.hurried && b.guests.size === 0) b.hasten(board.hit * 0.92);
    if (this.start(board, hit)) return board;
    const newest = this.breaks.filter((b) => b.mode === "out" && b.open).pop();
    if (newest) this.take(board, newest);
    else this.wanted.push({ body: board, hit });
    return board;
  }

  /** A hole that can still be used, near this place. */
  private opened(mode: Hit["mode"], at: Point, more: number): Break | undefined {
    return this.breaks.find((b) => b.mode === mode && b.open && !b.hurried && Math.abs(at.x - b.x) < b.hole[0] + more && Math.abs(at.y - b.y) < b.hole[1] + more);
  }

  private take(board: Board, hole: Break) {
    board.hole = hole;
    hole.guests.add(board);
    if (hole.mode === "in") return;
    board.through = { x: hole.x, y: hole.y };
    board.wait = 0;
  }

  private start(board: Board, hit: Hit): boolean {
    const slot = this.slots.find((s) => !s.busy);
    if (!slot) return false;
    // What lies on the glass breaks with it. While pieces are in the air the
    // picture on them stays as it is.
    if (this.breaks.length === 0) this.screen?.paint(this.lying);
    const made = new Break(this.g, this.nearest, slot, hit);
    // It may have had to wait.
    made.t = Math.max(0, hit.mode === "out" ? board.t : 0);
    this.breaks.push(made);
    this.take(board, made);
    if (hit.mode === "out") {
      board.through = { x: hit.x, y: hit.y };
      board.wait = hit.wait;
    }
    return true;
  }

  private glimpse(board: Board) {
    for (let i = 0; i < BEHIND; i++) {
      if (this.boards.some((b) => b.glimpse === i)) continue;
      board.glimpse = i;
      return;
    }
  }

  lift(picture: Picture, at: Point, seed: number): Board {
    const board = new Board(this.g, { picture, from: { x: at.x, y: this.g.H + 300 }, to: at, power: 0.5, seed });
    board.lieAt(at);
    this.boards.push(board);
    return board;
  }

  forget(body: Board) {
    this.boards = this.boards.filter((b) => b !== body);
    this.wanted = this.wanted.filter((w) => w.body !== body);
    for (const b of this.breaks) b.guests.delete(body);
  }

  /** Those that lie on one another go down together. */
  leave(bodies: readonly Board[], door: Point, thrown?: Point) {
    if (thrown) {
      for (const b of bodies) b.toss(thrown);
      return;
    }
    const top = bodies[bodies.length - 1];
    const left = Math.min(...bodies.map((b) => b.x.x - b.hw));
    const right = Math.max(...bodies.map((b) => b.x.x + b.hw));
    const upper = Math.min(...bodies.map((b) => b.y.x - b.hh));
    const lower = Math.max(...bodies.map((b) => b.y.x + b.hh));
    const hw = (right - left) / 2;
    const hh = (lower - upper) / 2;
    const x = (left + right) / 2;
    const y = (upper + lower) / 2;
    const size = Math.hypot(hw, hh);
    for (const b of bodies) {
      b.door = door;
      b.state = "wait";
    }
    const near = this.opened("in", { x, y }, 0);
    const hit: Hit = {
      mode: "in",
      x,
      y: y + hh * 0.1,
      seed: top.seed * 31 + 5,
      power: 0.4,
      dir: Math.PI / 2,
      t0: 0,
      wait: 0.035,
      reach: size * 1.7,
      rings: size * 1.4,
      radials: 17,
      speed: 7000,
      rim: size * 0.98,
      hole: [hw * 1.3, hh * 1.3],
      box: { x, y, hw, hh },
      way: { x, y, hw: hw * 0.93, hh: hh * 0.91 },
      heal: 0.4,
      close: 0.15,
      sweep: 0.06,
      tip: -0.2,
      lift: -9,
      push: -2,
      fall: 60,
    };
    if (near) this.go(bodies, near);
    else if (this.start(top, hit)) this.go(bodies, top.hole as Break);
    else {
      const oldest = this.breaks[0];
      if (oldest && !oldest.hurried && oldest.guests.size === 0) oldest.hasten(0.25);
      this.wanted.push({ body: top, hit });
      this.together.set(top, bodies);
    }
  }

  private go(bodies: readonly Board[], hole: Break) {
    for (const b of bodies) {
      this.take(b, hole);
      b.sink(b.door);
      this.glimpse(b);
    }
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

  drop(body: Board, to: Point) {
    body.held = null;
    body.home = to;
  }

  step(dt: number) {
    for (const w of [...this.wanted]) {
      if (this.start(w.body, w.hit)) {
        this.wanted.splice(this.wanted.indexOf(w), 1);
        const group = this.together.get(w.body);
        this.together.delete(w.body);
        if (group) this.go(group, w.body.hole as Break);
      } else if (w.hit.mode === "out") {
        // It stays out of sight until there is a place for its break.
        w.body.t = Math.min(w.body.t, 0.05) - dt;
      }
    }
    for (const b of this.breaks) {
      const mine = this.boards.filter((o) => o.hole === b);
      for (const o of mine) if (o.out || (o.state === "sink" && o.t > 0.3) || o.gone) b.guests.delete(o);
      b.above = mine.filter((o) => o.state === "push" || o.state === "rest").map((o) => ({ x: o.x.x, y: o.y.x, z: o.z.x, hw: o.hw, hh: o.hh }));
      b.step(dt, b.guests.size > (b.t < b.t0 ? 1 : 0));
      if (b.healed) b.free();
    }
    this.breaks = this.breaks.filter((b) => !b.healed);
    for (const o of this.boards) {
      o.step(dt);
      if (o.glimpse >= 0 && o.out) o.glimpse = -1;
      o.settled = !this.breaks.some((b) => b === o.hole || Math.hypot(o.home.x - b.x, o.home.y - b.y) < b.hole[0] + Math.hypot(o.hw, o.hh));
    }
    this.boards = this.boards.filter((o) => !o.gone);
  }

  // ----- drawing --------------------------------------------------------------

  private cast(onto: Target, what: () => void) {
    const { g, spare } = this;
    const { gl } = g;
    g.onto(onto);
    g.blend("add");
    // Two shadows on top of each other are not twice as dark.
    gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_COLOR);
    what();
    g.blend(null);
    g.to(spare);
    this.blur.use({ uS: onto, uD: [1 / spare.w, 0] });
    g.fill();
    g.to(onto);
    this.blur.use({ uS: spare, uD: [0, 1 / spare.h] });
    g.fill();
  }

  draw() {
    const { g, boards, breaks, bare, shards, things } = this;
    const { gl, eye } = g;
    if (!this.busy) return;
    const proj = g.proj();
    const axes = boards.map((b) => b.axes());
    const own = (i: number) => {
      const b = boards[i];
      const { u, v, n } = axes[i];
      const { at, half } = b.shown;
      return { uC: at, uU: u, uD: v, uN: n, uHalf: half, uItem: b.picture };
    };

    // ----- shadows
    gl.disable(gl.DEPTH_TEST);
    if (breaks.length > 0 || !this.clear) {
      this.cast(shards, () => {
        for (const f of breaks) {
          gl.bindVertexArray(f.vao);
          this.pieceShadow.use({ uPose: f.slot.pose });
          gl.drawArrays(gl.TRIANGLES, 0, f.fronts);
        }
      });
      this.clear = breaks.length === 0;
    }
    this.cast(things, () =>
      boards.forEach((b, i) => {
        if (b.z.x < -300 || b.flat) return;
        this.thingShadow.use(own(i));
        this.face.draw();
      }),
    );

    // ----- what is seen through the glass
    const seen = Array.from({ length: BEHIND }, (_, i) => boards.findIndex((b) => b.glimpse === i));
    const anything: Texture = this.screen?.desk ?? boards[0]?.picture ?? shards;
    const list = (f: (i: number) => readonly number[], none: number[]) => new Float32Array(seen.flatMap((i) => [...(i < 0 ? none : f(i))]));
    const base = {
      uProj: proj,
      uEye: g.eyeAt,
      uDesk: anything,
      uShards: shards,
      uThings: things,
      uItemA: boards[seen[0]]?.picture ?? anything,
      uItemB: boards[seen[1]]?.picture ?? anything,
      uAt: list((i) => [boards[i].x.x, boards[i].y.x, boards[i].z.x], [0, 0, -9000]),
      uAlong: list((i) => axes[i].u, [1, 0, 0]),
      uDown: list((i) => axes[i].v, [0, 1, 0]),
      uNormal: list((i) => axes[i].n, [0, 0, 1]),
      uHalfs: list((i) => [boards[i].hw, boards[i].hh], [1, 1]),
      uThere: list((i) => [boards[i].there], [0]),
      uBare: bare,
    };

    // ----- the sheet where it is whole. Its depth is that of the glass, so what is
    // behind it can only be seen through a hole.
    const far = eye + 6000;
    const depthAt = (z: number) => (((2 * far * 60) / (far - 60) - (eye - z) * ((far + 60) / (far - 60))) / (eye - z)) * 0.5 + 0.5;
    g.to(null);
    g.blend("over");
    gl.depthMask(true);
    gl.clearDepth(depthAt(-0.5));
    gl.clear(gl.DEPTH_BUFFER_BIT);
    gl.clearDepth(1);
    this.sheet.use(base);
    g.fill();
    const broken = breaks.filter((f) => f.t > f.t0);
    const cracks = () => {
      for (const f of broken) {
        this.cracks.use({ ...base, uNear: f.slot.near, uShape: f.slot.shape, uT: f.t });
        g.fillInside(f.x - f.reach * 1.3, f.y - f.reach * 1.3, f.x + f.reach * 1.3, f.y + f.reach * 1.3);
      }
    };
    if (!bare) cracks();

    // ----- the holes and the pieces, the oldest break first: a new hole also goes
    // through what an older one has already put back
    const pieces = (f: Break) => {
      gl.bindVertexArray(f.vao);
      gl.depthFunc(gl.GEQUAL);
      this.piece.use({ ...base, uPose: f.slot.pose, uNear: f.slot.near, uShape: f.slot.shape, uT: f.t });
      gl.drawArrays(gl.TRIANGLES, 0, f.corners);
    };
    gl.enable(gl.DEPTH_TEST);
    for (const f of broken) {
      gl.bindVertexArray(f.vao);
      gl.depthFunc(gl.ALWAYS);
      this.holes.use({ ...base, uPose: f.slot.pose, uHole: [f.x, f.y, f.hole[0], f.hole[1]], uDeep: 1 });
      gl.drawArrays(gl.TRIANGLES, 0, f.fronts);
      if (!bare) pieces(f);
    }
    if (bare) {
      // Nothing covers the cracks that were where a piece is missing now. There the
      // depth is no longer that of the sheet.
      const sheet = depthAt(-0.5);
      gl.depthRange(sheet / 2, sheet / 2);
      gl.depthMask(false);
      gl.depthFunc(gl.LESS);
      cracks();
      gl.depthMask(true);
      gl.depthRange(0, 1);
    }

    // ----- the things, the later ones on top of the earlier ones
    gl.depthFunc(gl.GEQUAL);
    boards.forEach((b, i) => {
      if (b.state === "come" && (!b.hole || b.hole.t <= b.hole.t0)) return;
      gl.depthMask(false);
      const flat = b.landed || b.state === "wait" ? 1 - smooth(0, 14, b.z.x) : 0;
      if (flat > 0) {
        this.resting.use({ uProj: proj, uRect: [b.x.x, b.y.x, b.picture.width, b.picture.height], uK: flat });
        g.strip();
      }
      const values = { ...base, ...own(i), uUnder: i < boards.length - 1 ? 1 : 0, uStamp: false };
      this.thing.use({ ...values, uSide: true });
      if (!b.flat) this.sides.draw();
      this.thing.use({ ...values, uSide: false });
      this.face.draw();
      gl.depthMask(true);
      if (i === boards.length - 1 || b.state === "sink" || b.state === "come") return;
      gl.colorMask(false, false, false, false);
      this.thing.use({ ...values, uSide: false, uStamp: true });
      this.face.draw();
      gl.colorMask(true, true, true, true);
    });

    // ----- clear pieces come last, because the things can be seen through them
    if (bare && broken.length > 0) {
      // How high the things really are, for the pieces that are under them.
      gl.colorMask(false, false, false, false);
      boards.forEach((b, i) => {
        if (b.state === "come") return;
        this.thing.use({ ...base, ...own(i), uUnder: 0, uSide: false, uStamp: false });
        this.face.draw();
      });
      gl.colorMask(true, true, true, true);
      gl.depthMask(false);
      for (const f of broken) pieces(f);
      gl.depthMask(true);
    }
    gl.disable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LESS);
    gl.bindVertexArray(null);
    g.blend(null);
  }
}
