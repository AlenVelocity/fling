// The desktop, hung up. Every window hangs by its top edge, the wallpaper is held
// all round, and the gust of a sheet that lands goes through all of it.
//
// It starts flat and ends flat, and flat it looks exactly like the live desktop
// behind it. So nothing has to be faded in or out: what does not move is simply
// not drawn, and the real screen shows there.

import { clamp, lerp, smooth } from "./gl";
import { SLANT } from "./landing";
import { rim, type Layer, type OpenWindow, type Screen } from "./screen";
import { Weave, air } from "./weave";

/** The air behind something that passes. */
export interface Wake {
  x: number;
  y: number;
  vx: number;
  vy: number;
  strength: number;
  /** How much of it reaches the desktop. */
  reach: number;
}

/** The air that is pushed out from under something that comes down. */
export interface Ring {
  x: number;
  y: number;
  t: number;
  strength: number;
}

/** What the room needs to know about a sheet. */
export interface Weight {
  home: { x: number; y: number };
  width: number;
  height: number;
  /** 0 to 1, how firmly it holds down what is under it. */
  press: number;
}

const STEP = 1 / 360;
const STEPS = 3;
const TICK = STEP * STEPS;
/** Wakes and rings that are felt at the same time. A crowd only blows harder. */
const FELT = 5;

export class Winds {
  wakes: Wake[] = [];
  rings: Ring[] = [];

  /** The wind at a place, along the screen and out of it, and how much air moves. */
  at(x: number, y: number, t: number, out: Float64Array) {
    let wx = 0;
    let wy = 0;
    let moved = 0;
    for (const w of this.wakes) {
      const dx = x - w.x;
      const dy = y - w.y;
      const f = w.reach * Math.exp(-(dx * dx + dy * dy) / 62500);
      if (f < 0.01) continue;
      wx += w.vx * f;
      wy += w.vy * f;
      moved += w.strength * f;
    }
    for (const r of this.rings) {
      const dx = x - r.x;
      const dy = y - r.y;
      const d = Math.sqrt(dx * dx + dy * dy) + 1;
      const q = (d - 40 - r.t * 1500) / 150;
      if (q > 2.6 || q < -3.4) continue;
      const f = r.strength * Math.exp(-q * q * (q > 0 ? 1.6 : 0.6) - d / 520);
      wx += (dx / d) * f;
      wy += (dy / d) * f;
      moved += f;
    }
    out[0] = wx;
    out[1] = wy;
    out[2] = moved > 1 ? moved * (0.22 + 1.5 * air(x / 92 + wy * 0.0001 + 7, y / 118 - t * 6)) : 0;
    out[3] = moved;
  }

  limit() {
    this.wakes = this.wakes.sort((a, b) => b.strength * b.reach - a.strength * a.reach).slice(0, FELT);
    if (this.rings.length > FELT) this.rings = this.rings.slice(-FELT);
  }
}

const wind = new Float64Array(4);
/** Less wind than this moves nothing. */
const BREEZE = 40;

/** A window. */
export class Pane {
  readonly cloth: Weave;
  readonly middleX: number;
  readonly middleY: number;
  awake = false;
  /** Off its place, from 0 to 1. */
  up = 0;
  /** It has moved since the graphics card last heard of it. */
  moved = true;
  private quiet = 9;
  private readonly felt: Float32Array;

  constructor(
    readonly layer: Layer,
    cell: number,
  ) {
    const { x, y, width, height } = layer.rect;
    this.cloth = new Weave(width, height, cell);
    this.cloth.bend = 0.035;
    this.cloth.shear = 0.3;
    this.cloth.squash = 0.8;
    this.middleX = x + width / 2;
    this.middleY = y + height / 2;
    this.felt = new Float32Array(this.cloth.n * 4);
    this.back();
  }

  back() {
    const { cloth: c } = this;
    for (let k = 0; k < c.n; k++) {
      c.X[k] = this.middleX + c.U[k];
      c.Y[k] = this.middleY + c.V[k];
      c.Z[k] = 0;
    }
    c.stop();
    this.quiet = 9;
    this.awake = false;
    this.up = 0;
    this.moved = true;
  }

  /** `first` when the wind has to be asked again; it hardly changes within one
   *  frame. */
  tick(winds: Winds, t: number, first: boolean, weights: Weight[]) {
    const { cloth: c, felt } = this;
    const { X, Y, Z, PX, PY, PZ, AX, AY, AZ, U, V, hold, S, n, nx, ny } = c;
    if (first && !this.awake) {
      // Asleep it is flat, and only a few places have to be looked at.
      let any = 0;
      for (let k = S; k < n; k += 7) {
        winds.at(X[k], Y[k], t, wind);
        if (wind[3] > any) any = wind[3];
      }
      if (any <= BREEZE) return;
      this.awake = true;
      this.quiet = 0;
    }
    if (!this.awake) return;

    // It hangs, but its own weight must not hold it off the screen for ever.
    const weight = 4200 * (1 - smooth(0.35, 0.8, this.quiet));
    let most = 0;
    for (let j = 1, k = S; j <= ny; j++) {
      for (let i = 0; i <= nx; i++, k++) {
        const l = i ? k - 1 : k;
        const r = i < nx ? k + 1 : k;
        const u = k - S;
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
        const o = k * 4;
        if (first) {
          winds.at(X[k], Y[k], t, wind);
          felt[o] = wind[0];
          felt[o + 1] = wind[1];
          felt[o + 2] = wind[2];
          felt[o + 3] = wind[3];
        }
        if (felt[o + 3] > most) most = felt[o + 3];
        const vx = (X[k] - PX[k]) / STEP;
        const vy = (Y[k] - PY[k]) / STEP;
        const vz = (Z[k] - PZ[k]) / STEP;
        const against = (felt[o] - vx) * mx + (felt[o + 1] - vy) * my + (felt[o + 2] - vz) * mz;
        const f = against * Math.min(30, 0.0075 * Math.abs(against) + 2.4);
        AX[k] = f * mx;
        AY[k] = f * my + weight;
        AZ[k] = f * mz - 900 * Math.tanh(Z[k] / 20);
      }
    }
    this.quiet = most > BREEZE ? 0 : this.quiet + TICK;
    const home = 0.029 * smooth(0, 0.55, this.quiet);
    const drag = 0.02 + 0.1 * smooth(0.05, 0.6, this.quiet);

    // What lies on it holds it down.
    hold.fill(0);
    for (const w of weights) {
      if (w.press <= 0) continue;
      const hw = w.width / 2 - 8;
      const hh = w.height / 2 - 8;
      if (Math.abs(w.home.x - this.middleX) > hw + c.w / 2 || Math.abs(w.home.y - this.middleY) > hh + c.h / 2) continue;
      for (let k = 0; k < n; k++) {
        const dx = this.middleX + U[k] - w.home.x;
        const dy = this.middleY + V[k] - w.home.y;
        if (Math.abs(dx) < hw && Math.abs(dy) < hh && w.press > hold[k]) hold[k] = w.press;
      }
    }

    const damp = Math.exp(-STEP * 0.8);
    for (let s = 0; s < STEPS; s++) {
      c.step(STEP, damp);
      for (let k = 0; k < S; k++) {
        X[k] = PX[k] = this.middleX + U[k];
        Y[k] = PY[k] = this.middleY + V[k];
        Z[k] = PZ[k] = 0;
      }
      for (let k = S; k < n; k++) {
        const a = home + hold[k] * 0.13;
        const b = drag + hold[k] * 0.13;
        X[k] += (this.middleX + U[k] - X[k]) * a;
        Y[k] += (this.middleY + V[k] - Y[k]) * a;
        Z[k] -= Z[k] * a;
        PX[k] += (X[k] - PX[k]) * b;
        PY[k] += (Y[k] - PY[k]) * b;
        PZ[k] += (Z[k] - PZ[k]) * b;
      }
    }
    c.calm(0.15);

    let off = 0;
    for (let k = 0; k < n; k++) {
      const d = Math.abs(Z[k]) + Math.abs(X[k] - this.middleX - U[k]) + Math.abs(Y[k] - this.middleY - V[k]);
      if (!(d <= off)) off = d;
    }
    this.up = smooth(0.5, 6, off);
    this.moved = true;
    // So close to its place that nobody sees it go there; or a sum went wrong.
    if (!Number.isFinite(off) || (off < 0.03 && this.quiet > 0.3)) this.back();
  }

  /** The part of the screen it surely covers, from its left, its top, its right
   *  and its bottom edge. Nothing under that has to be drawn. */
  inner(W: number, H: number, eye: number): [number, number, number, number] {
    const { X, Y, Z, S, n, nx } = this.cloth;
    let left = -1e9;
    let top = -1e9;
    let right = 1e9;
    let bottom = 1e9;
    const x = (k: number) => W / 2 + ((X[k] - W / 2) * eye) / (eye - Z[k]);
    const y = (k: number) => H / 2 + ((Y[k] - H / 2) * eye) / (eye - Z[k]);
    for (let k = 0; k < n; k += S) {
      left = Math.max(left, x(k));
      right = Math.min(right, x(k + nx));
    }
    for (let i = 0; i <= nx; i++) {
      top = Math.max(top, y(i));
      bottom = Math.min(bottom, y(n - S + i));
    }
    // Its corners are round.
    return [left + 12, top + 12, right - 12, bottom - 12];
  }

  /** The part of the screen it and its shadow are on. */
  reach(margin: number): [number, number, number, number] {
    const { X, Y, Z, n } = this.cloth;
    let left = 1e9;
    let top = 1e9;
    let right = -1e9;
    let bottom = -1e9;
    for (let k = 0; k < n; k++) {
      const h = Math.max(0, Z[k]);
      const x = X[k] + SLANT[0] * h;
      const y = Y[k] + SLANT[1] * h + 22;
      if (x < left) left = x;
      if (x > right) right = x;
      if (y < top) top = y;
      if (y > bottom) bottom = y;
    }
    return [left - margin, top - margin, right + margin, bottom + margin];
  }
}

/** The wallpaper. Too big to flap: it only swells, like a sail held on all
 *  sides. */
export class Wall {
  readonly cloth: Weave;
  awake = false;
  moved = true;
  private readonly speed: Float64Array;
  private readonly push: Float64Array;
  private quiet = 9;
  private most = 0;
  private readonly cell: number;

  constructor(
    readonly layer: Layer,
    readonly W: number,
    readonly H: number,
  ) {
    this.cell = Math.max(20, Math.sqrt((W * H) / 4200));
    this.cloth = new Weave(W, H, this.cell);
    this.speed = new Float64Array(this.cloth.n);
    this.push = new Float64Array(this.cloth.n);
    this.back();
  }

  back() {
    this.cloth.Z.fill(0);
    this.speed.fill(0);
    this.push.fill(0);
    this.quiet = 9;
    this.awake = false;
    this.moved = true;
    this.lay();
  }

  tick(winds: Winds, t: number, first: boolean) {
    const { cloth: c, speed, push } = this;
    const { Z, S, n, nx, ny, lx, ly } = c;
    if (first) {
      let most = 0;
      for (let j = 1; j < ny; j++) {
        for (let i = 1, k = j * S + 1; i < nx; i++, k++) {
          winds.at(i * lx, j * ly, t, wind);
          if (wind[3] > most) most = wind[3];
          push[k] = wind[2] * 1.7;
        }
      }
      this.most = most;
      if (most > BREEZE) this.awake = true;
    }
    if (!this.awake) return;
    this.quiet = this.most > BREEZE ? 0 : this.quiet + TICK;
    const calming = smooth(0.1, 0.8, this.quiet);
    const stiff = lerp(60, 160, calming);
    const drag = lerp(3, 13, calming);
    const tension = (760 / this.cell) ** 2;
    let off = 0;
    for (let q = 0; q < 2; q++) {
      const d = TICK / 2;
      for (let j = 1; j < ny; j++) {
        for (let k = j * S + 1, e = k + nx - 1; k < e; k++) {
          speed[k] +=
            (tension * (Z[k - 1] + Z[k + 1] + Z[k - S] + Z[k + S] - 4 * Z[k]) -
              stiff * Z[k] -
              drag * speed[k] +
              push[k] * 1.6 +
              20 * (speed[k - 1] + speed[k + 1] + speed[k - S] + speed[k + S] - 4 * speed[k])) *
            d;
        }
      }
      for (let k = 0; k < n; k++) {
        Z[k] += speed[k] * d;
        const a = Math.abs(Z[k]);
        if (!(a <= off)) off = a;
      }
    }
    this.moved = true;
    if (!Number.isFinite(off) || (off < 0.05 && this.quiet > 0.3)) this.back();
  }

  /** Where it swells it is drawn together a little. */
  lay() {
    const { X, Y, Z, U, V, S, nx, ny } = this.cloth;
    for (let j = 0, k = 0; j <= ny; j++) {
      for (let i = 0; i <= nx; i++, k++) {
        const free = i && j && i < nx && j < ny;
        X[k] = this.W / 2 + U[k] - (free ? (Z[k + 1] - Z[k - 1]) * 0.3 : 0);
        Y[k] = this.H / 2 + V[k] - (free ? (Z[k + S] - Z[k - S]) * 0.3 : 0);
      }
    }
  }
}

/** Points in all the windows together. Large windows get a wider weave. */
const POINTS = 4600;
/** One colour channel each for their shadows. */
const PANES = 4;

export class Room {
  readonly wall: Wall;
  /** Back to front. */
  readonly panes: Pane[];
  private readonly winds = new Winds();
  private t = 0;
  private owed = 0;

  constructor(screen: Screen, W: number, H: number) {
    this.wall = new Wall(screen.wall, W, H);
    const windows = screen.windows.slice(-PANES);
    const area = windows.reduce((sum, w) => sum + w.rect.width * w.rect.height, 0);
    const cell = clamp(Math.sqrt(area / POINTS), 17, 44);
    this.panes = windows.map((w) => new Pane(w, cell));
  }

  get awake(): boolean {
    return this.wall.awake || this.panes.some((p) => p.awake);
  }

  step(dt: number, wakes: Wake[], rings: Ring[], weights: Weight[]) {
    this.t += dt;
    this.winds.wakes = wakes;
    this.winds.rings = rings;
    this.winds.limit();
    this.owed += dt;
    const ticks = Math.min(5, Math.floor(this.owed / TICK + 1e-6));
    this.owed = Math.min(TICK, this.owed - ticks * TICK);
    for (let i = 0; i < ticks; i++) {
      const t = this.t + i * TICK;
      this.wall.tick(this.winds, t, i === 0);
      for (const p of this.panes) p.tick(this.winds, t, i === 0, weights);
    }
    if (this.wall.awake) this.wall.lay();
  }

  /** How far a window goes beyond its place. */
  edge(window: OpenWindow): number {
    const pane = this.panes.find((p) => p.layer.rect === window);
    return pane?.awake ? rim(pane.up) : 0;
  }

  /** The places of the windows in front of layer `from` (0 is the wallpaper),
   *  how round they are, whether each of them moves, and what that one covers all
   *  the same. */
  infront(from: number, eye: number): { rects: Float32Array; round: Float32Array; moves: Float32Array; inner: Float32Array; count: number } {
    const rects = new Float32Array(PANES * 4);
    const round = new Float32Array(PANES);
    const inner = new Float32Array(PANES * 4);
    const moves = new Float32Array(PANES);
    const front = this.panes.slice(from);
    front.forEach((p, i) => {
      const r = p.layer.rect;
      const more = p.awake ? rim(p.up) : 0;
      rects.set([r.x - more, r.y - more, r.width + 2 * more, r.height + 2 * more], i * 4);
      round[i] = r.round;
      moves[i] = p.awake ? 1 : 0;
      if (p.awake) inner.set(p.inner(this.wall.W, this.wall.H, eye), i * 4);
    });
    return { rects, round, moves, inner, count: front.length };
  }
}
