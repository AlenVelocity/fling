// Surface: the desktop is a skin of liquid. A thing swims up under it, the skin
// domes over it, breaks and runs off, and it floats there while the waves die down.
// It leaves by going under again.
//
// Everything that already lies on the screen is part of the picture on the skin, so
// the next one can come up through it.
//
// Without a still of the screen the water is clear: the live desktop shows through
// it unmoved, under the light and shade of the waves.

import { PASS, QUAD, Spring, clamp, easeInOut, easeOut, lerp, rng, smooth, type Gl, type Program, type Target, type Values } from "./gl";
import { APART, Later, type Body, type Landing, type Lying, type Picture, type Point, type Throw } from "./landing";
import type { Screen } from "./screen";
import { AROUND, CALM, DROPS, OVER, PUSHES, SHOW, WAVES } from "./surface-shaders";

/** The waves are worked out on squares this wide, this often a second. */
const CELL = 3;
const RATE = 360;
/** A longer step than this one, and the waves grow teeth instead of dying down. */
const LONGEST = 1 / 300;
/** A hole that is as open as it gets. */
const OPEN = 1.02;
/** How long the skin holds before it breaks, and how long it takes to run off. */
const HOLDS = 0.1;
const RUNS_OFF = 0.5;
/** Seconds after the last disturbance in which the waves are gone. */
const CALMS = [0.85, 1.35];

type Four = [number, number, number, number];
/** Where, how wide, and how high at first. */
type Drop = Four;

class Raft implements Body {
  state: "swim" | "break" | "float" | "wait" | "sink" | "tossed" | "gone" = "float";
  readonly hw: number;
  readonly hh: number;
  /** Seconds since it was thrown, and since this part of it began. */
  t = 0;
  since = 0;
  x: number;
  y: number;
  /** How it is turned. */
  a = 0;
  /** How far it pushes the skin up. */
  readonly push = new Spring(0, 150, 15);
  /** How far it is out of the water: its shadow says so. */
  readonly lift = new Spring(0, 90, 15);
  private readonly turn = new Spring(0, 60, 9);
  /** How far the skin over it has opened. */
  open = OPEN;
  wet = 0;
  /** The skin clings to its edge, for longer where that is most of what shows. */
  clings = 0;
  slack = 6;
  held: Point | null = null;
  private to: Point | null = null;
  door: Point = { x: 0, y: 0 };
  private from: Point = { x: 0, y: 0 };
  private long = 1;
  private bend = 0;
  private broke = false;
  force = 0.5;
  private vx = 0;
  private vy = 0;
  was: Four;

  constructor(
    readonly picture: Picture,
    public home: Point,
    readonly seed: number,
  ) {
    this.hw = picture.width / 2;
    this.hh = picture.height / 2;
    this.x = home.x;
    this.y = home.y;
    this.was = this.now;
  }

  get now(): Four {
    return [this.x, this.y, this.a, this.push.x];
  }

  get gone(): boolean {
    return this.state === "gone";
  }

  get landed(): boolean {
    return !this.held && (this.state === "float" || (this.state === "break" && this.open > 0.9));
  }

  /** Nothing about it moves any more. */
  get flat(): boolean {
    return this.state === "float" && !this.held && this.wet === 0 && this.lift.x === 0 && this.a === 0 && this.x === this.home.x && this.y === this.home.y;
  }

  /** The water is calm as well. */
  settled = false;
  get still(): boolean {
    return this.settled && this.flat;
  }

  /** It bends the skin around it. */
  get bends(): boolean {
    return this.open < OPEN || this.push.x !== 0 || this.clings > 0.05;
  }

  /** It moves the water. */
  get stirs(): boolean {
    return this.state === "swim" || this.state === "sink" || (this.state === "break" && this.open < 0.8);
  }

  swim(t: Throw) {
    const rnd = rng(t.seed);
    const P = t.power;
    this.state = "swim";
    this.t = t.late;
    this.from = t.from;
    this.long = lerp(0.74, 0.46, P);
    // Many at once would whip it up.
    const less = 1 / (1 + 0.2 * t.crowd);
    this.force = P * less;
    this.bend = (rnd() - 0.5) * 260;
    this.turn.x = clamp((t.to.x - t.from.x) * 0.0006, -0.3, 0.3);
    this.push.x = 44 * less;
    this.push.to = (58 + 26 * P) * less;
    this.open = 0;
    this.wet = 1;
    [this.x, this.y] = [t.from.x, t.from.y];
    this.was = this.now;
  }

  sink(door: Point) {
    this.state = "sink";
    this.since = 0;
    this.door = door;
    this.held = null;
    this.push.k = 160;
    this.push.c = 18;
  }

  toss(v: Point) {
    this.state = "tossed";
    this.held = null;
    this.vx = v.x;
    this.vy = v.y;
  }

  grab(x: number, y: number) {
    this.held = { x: x - this.x, y: y - this.y };
    this.to = { x: this.x, y: this.y };
  }

  drag(x: number, y: number) {
    if (this.held) this.to = { x: x - this.held.x, y: y - this.held.y };
  }

  drop(to: Point, vx: number, vy: number) {
    this.held = null;
    this.home = to;
    this.vx = vx;
    this.vy = vy;
  }

  step(dt: number, W: number, H: number, fall: (drop: Drop) => void) {
    this.t += dt;
    this.since += dt;
    const { home, from, push, lift, turn } = this;
    switch (this.state) {
      case "swim": {
        const k = clamp(this.t / this.long);
        const e = easeOut(k, 2.1);
        const side = Math.sin(e * Math.PI) * this.bend;
        this.x = lerp(from.x, home.x, e) + side * 0.5;
        this.y = lerp(from.y, home.y, e);
        this.a = side * 0.0011 * (1 - e) + turn.step(dt);
        if (k > 0.7) push.step(dt);
        if (k < 1) return;
        this.state = "break";
        this.since = 0;
        turn.to = (rng(this.seed + 7)() - 0.5) * 0.09;
        return;
      }
      case "break": {
        push.step(dt);
        this.a = turn.step(dt);
        if (this.since < HOLDS) return;
        if (!this.broke) {
          this.broke = true;
          fall([this.x, this.y, 90, -(20 + 24 * this.force) * Math.min(1, 0.3 + this.force * 2)]);
          push.to = 0;
          push.k = 70;
          push.c = 13;
          lift.to = 1;
        }
        lift.step(dt);
        this.open = easeInOut((this.since - HOLDS) / RUNS_OFF) * OPEN;
        this.clings = 6 * smooth(0.35, 1, this.open);
        if (this.open < OPEN) return;
        this.state = "float";
        turn.to = 0;
        lift.to = 0;
        return;
      }
      case "wait":
      case "float": {
        push.step(dt);
        if (Math.abs(push.x) < 0.2 && Math.abs(push.v) < 2) push.x = push.v = 0;
        this.wet = Math.max(0, this.wet - dt * 1.15);
        this.clings = this.held ? lerp(this.clings, 4, 1 - Math.exp(-dt * 5)) : this.clings * Math.exp(-dt * this.slack);
        lift.to = this.held ? 1.5 : 0;
        lift.step(dt);
        if (this.held && this.to) {
          const k = 1 - Math.exp(-dt * 16);
          this.a = lerp(this.a, clamp((this.to.x - this.x) * 0.004, -0.2, 0.2), k * 0.6);
          turn.x = this.a;
          turn.v = 0;
          this.x = lerp(this.x, this.to.x, k);
          this.y = lerp(this.y, this.to.y, k);
          return;
        }
        // It drifts to where it is to lie, and comes to rest there.
        const near = 1 - Math.exp(-dt * 9);
        this.x += this.vx * dt * 0.4;
        this.y += this.vy * dt * 0.4;
        this.vx *= Math.exp(-dt * 9);
        this.vy *= Math.exp(-dt * 9);
        this.x = lerp(this.x, home.x, near);
        this.y = lerp(this.y, home.y, near);
        this.a = turn.step(dt);
        if (Math.abs(this.x - home.x) + Math.abs(this.y - home.y) < 0.06 && Math.hypot(this.vx, this.vy) < 4) {
          this.x = home.x;
          this.y = home.y;
        }
        const reach = Math.max(this.hw, this.hh);
        if (Math.abs(this.a) * reach < 0.12 && Math.abs(turn.v) * reach < 2) this.a = turn.x = turn.v = 0;
        if (!this.held && lift.x < 0.012 && Math.abs(lift.v) < 0.1) lift.x = lift.v = 0;
        return;
      }
      case "sink": {
        const s = this.since;
        this.open = OPEN * (1 - easeInOut(s / 0.34));
        lift.to = 0;
        lift.step(dt);
        push.to = s < 0.3 ? 30 : -14;
        push.step(dt);
        this.clings = 6 * smooth(0.35, 1, this.open);
        if (s > 0.3) {
          this.y += 360 * dt;
          this.x += clamp(this.door.x - this.x, -90, 90) * dt;
        }
        if (s < 0.62) return;
        this.state = "gone";
        fall([this.x, this.y, 60, 22]);
        return;
      }
      case "tossed": {
        const faster = Math.exp(dt * 1.8);
        this.vx *= faster;
        this.vy *= faster;
        this.x += this.vx * dt;
        this.y += this.vy * dt;
        this.a = lerp(this.a, clamp(this.vx * 0.00008, -0.25, 0.25), 1 - Math.exp(-dt * 8));
        lift.to = 1.8;
        lift.step(dt);
        const r = Math.hypot(this.hw, this.hh) * 1.1;
        if (this.x < -r || this.x > W + r || this.y < -r || this.y > H + r) this.state = "gone";
      }
    }
  }
}

export class Surface implements Landing {
  private readonly waves: Program;
  private readonly calm: Program;
  private readonly over: Program;
  private readonly show: Program;
  /** The height of the skin, now and a moment ago. */
  private pool: [Target, Target];
  private readonly size: [number, number];
  /** Where things are drawn when one comes up through another, and what of that is
   *  under the next one. */
  private aside: [Target, Target] | null = null;
  private readonly later = new Later();
  private rafts: Raft[] = [];
  private lying: readonly Lying[] = [];
  private screen: Screen | null = null;
  private drops: Drop[] = [];
  /** Seconds since anything stirred the water. */
  private quiet = Infinity;

  constructor(private readonly g: Gl) {
    this.waves = g.program(PASS, WAVES);
    this.calm = g.program(QUAD, CALM);
    this.over = g.program(QUAD, OVER);
    this.show = g.program(QUAD, SHOW);
    this.size = [Math.ceil(g.W / CELL), Math.ceil(g.H / CELL)];
    this.pool = [g.target(...this.size, { float: true }), g.target(...this.size, { float: true })];
  }

  // ----- what happens ---------------------------------------------------------

  see(screen: Screen | null) {
    // Clear water cannot become a picture of the desktop while it moves.
    if (screen === this.screen || (screen && !this.screen && this.moving)) return;
    this.screen = screen;
    screen?.paint(this.lying);
    if (!screen) this.smooth();
  }

  /** No waves at all, at once. */
  private smooth() {
    for (const t of this.pool) this.g.onto(t);
    this.g.to(null);
    this.quiet = Infinity;
    this.drops = [];
  }

  around(lying: readonly Lying[]) {
    this.lying = lying;
    if (this.using) this.screen?.paint(lying);
  }

  get bodies(): readonly Raft[] {
    return this.rafts;
  }

  get busy(): boolean {
    return this.rafts.length > 0 || this.moving;
  }

  get using(): boolean {
    return this.screen !== null && this.moving;
  }

  /** The water is not calm yet. */
  private get moving(): boolean {
    return this.quiet < CALMS[1] || this.rafts.some((r) => r.stirs || r.open < OPEN);
  }

  reset() {
    this.rafts = [];
    this.later.clear();
    this.screen = null;
    this.smooth();
    for (const t of this.aside ?? []) t.free();
    this.aside = null;
  }

  throw(t: Throw): Raft {
    this.screen?.paint(this.lying);
    const raft = new Raft(t.picture, t.to, t.seed);
    raft.swim(t);
    if (!this.screen) raft.slack = 3.2;
    this.rafts.push(raft);
    return raft;
  }

  lift(picture: Picture, at: Point, seed: number): Raft {
    const raft = new Raft(picture, at, seed);
    this.rafts.push(raft);
    return raft;
  }

  forget(body: Raft) {
    this.rafts = this.rafts.filter((r) => r !== body);
  }

  leave(bodies: readonly Raft[], door: Point, thrown?: Point) {
    if (thrown) {
      for (const b of bodies) b.toss(thrown);
      return;
    }
    this.screen?.paint(this.lying);
    [...bodies].reverse().forEach((b, i) => {
      b.state = "wait";
      this.later.in(i * APART, () => b.sink(door));
    });
  }

  grab(body: Raft, x: number, y: number) {
    body.grab(x, y);
    this.rafts = [...this.rafts.filter((r) => r !== body), body];
  }

  drag(body: Raft, x: number, y: number) {
    body.drag(x, y);
  }

  where(body: Raft): Point {
    return { x: body.x, y: body.y };
  }

  drop(body: Raft, to: Point, vx: number, vy: number) {
    body.drop(to, vx, vy);
  }

  step(dt: number) {
    const { g } = this;
    this.later.step(dt);
    for (const r of this.rafts) {
      r.was = r.now;
      r.step(dt, g.W, g.H, (drop) => this.drops.push(drop));
    }
    if (this.rafts.some((r) => r.stirs) || this.drops.length > 0) this.quiet = 0;
    else this.quiet += dt;
    if (this.quiet < CALMS[1]) this.move(dt);
    else if (this.quiet !== Infinity) this.smooth();
    for (const r of this.rafts) r.settled = !this.moving;
    this.rafts = this.rafts.filter((r) => !r.gone);
  }

  /** The waves, in small steps. */
  private move(dt: number) {
    const { g, size } = this;
    const steps = clamp(Math.max(Math.round(dt * RATE), Math.ceil(dt / LONGEST)), 1, 14);
    const pushing = this.rafts.filter((r) => r.was[3] !== 0 || r.push.x !== 0).slice(-PUSHES);
    const at = (part: number) => new Float32Array(Array.from({ length: PUSHES }, (_, i) => (pushing[i] ? pushing[i].was.map((v, k) => lerp(v, pushing[i].now[k], part)) : [0, 0, 0, 0])).flat());
    const halfs = new Float32Array(PUSHES * 2);
    pushing.forEach((r, i) => halfs.set([r.hw, r.hh], i * 2));
    const fell = new Float32Array(DROPS * 4);
    this.drops.splice(0, DROPS).forEach((d, i) => fell.set(d, i * 4));
    const none = new Float32Array(DROPS * 4);
    const damp = lerp(1.15, 9, smooth(0.05, 0.5, this.quiet));
    g.blend(null);
    for (let i = 0; i < steps; i++) {
      const [from, to] = this.pool;
      g.to(to);
      this.waves.use({
        uS: from,
        uN: size,
        uCell: CELL,
        uDt: dt / steps,
        uDamp: damp,
        uCount: pushing.length,
        uNow: at((i + 1) / steps),
        uWas: at(i / steps),
        uHalfs: halfs,
        uDrop: i ? none : fell,
      });
      g.fill();
      this.pool = [to, from];
    }
    g.to(null);
  }

  // ----- drawing --------------------------------------------------------------

  /** The part of the screen a thing changes. */
  private bounds(r: Raft): [number, number, number, number] {
    const [c, s] = [Math.abs(Math.cos(r.a)), Math.abs(Math.sin(r.a))];
    const more = r.bends ? AROUND : 24 + 70 * Math.max(0, r.lift.x);
    const w = r.hw * c + r.hh * s + more;
    const h = r.hw * s + r.hh * c + more;
    return [r.x - w, r.y - h, r.x + w, r.y + h];
  }

  draw() {
    const { g, rafts, screen } = this;
    const waves = this.quiet < CALMS[1];
    const bare = screen === null;
    if (!this.busy) return;
    const skin: Values = {
      uS: this.pool[0],
      uN: this.size,
      uCell: CELL,
      uCalm: waves ? 1 - smooth(CALMS[0], CALMS[1], this.quiet) : 0,
      uDesk: screen?.desk ?? this.pool[0],
      uBare: bare,
    };
    // One that comes up through another needs to see what has been drawn of it.
    const boxes = rafts.map((r) => this.bounds(r));
    const meets = (i: number) => boxes.slice(0, i).some((b) => b[0] < boxes[i][2] && b[2] > boxes[i][0] && b[1] < boxes[i][3] && b[3] > boxes[i][1]);
    const stacked = rafts.map((r, i) => !bare && r.bends && meets(i));
    const [onto, under] = stacked.some(Boolean) ? this.two() : [null, null];
    if (onto) g.onto(onto);
    g.blend(null);
    if (waves) {
      this.calm.use(skin);
      g.fill();
    }
    rafts.forEach((r, i) => {
      const [left, top, right, bottom] = boxes[i];
      if (stacked[i] && under) this.copy(under, boxes[i]);
      // What is transparent in it lets the waves through that are there already.
      g.blend("over");
      this.over.use({
        ...skin,
        // They are in what it sees of the others too, or already under it if there
        // is no screen, and must not be there twice.
        uCalm: stacked[i] || bare ? 0 : skin.uCalm,
        uSeen: r.bends,
        uStacked: stacked[i],
        uUnder: under ?? this.pool[0],
        uItem: r.picture,
        uB: r.now,
        uHalf: [r.hw, r.hh],
        uOpen: r.open,
        uSeed: r.seed * 3.7,
        uWet: r.wet,
        uLift: Math.max(0, r.lift.x),
        uClear: r.state === "float" ? clamp((1 - r.wet) * 1.2) : 0,
        uMen: r.clings,
        uEdge: r.state === "float" || r.state === "wait" ? (1 - clamp(r.lift.x)) * (1 - r.wet) : 0,
      });
      g.fillInside(left, top, right, bottom);
    });
    g.blend(null);
    if (!onto) return;
    g.to(null);
    this.show.use({ uUnder: onto });
    g.fill();
  }

  private two(): [Target, Target] {
    const { canvas } = this.g;
    this.aside ??= [this.g.target(canvas.width, canvas.height), this.g.target(canvas.width, canvas.height)];
    return this.aside;
  }

  /** Copies this part of what is being drawn, and what can be seen from it through
   *  the bent skin. */
  private copy(to: Target, [left, top, right, bottom]: readonly number[]) {
    const { gl, canvas, W } = this.g;
    const k = canvas.width / W;
    const more = 60;
    const x0 = Math.floor(clamp((left - more) * k, 0, canvas.width));
    const x1 = Math.ceil(clamp((right + more) * k, 0, canvas.width));
    const y0 = Math.floor(clamp((top - more) * k, 0, canvas.height));
    const y1 = Math.ceil(clamp((bottom + more) * k, 0, canvas.height));
    if (x1 <= x0 || y1 <= y0) return;
    gl.bindTexture(gl.TEXTURE_2D, to.tex);
    gl.copyTexSubImage2D(gl.TEXTURE_2D, 0, x0, canvas.height - y1, x0, canvas.height - y1, x1 - x0, y1 - y0);
  }
}
