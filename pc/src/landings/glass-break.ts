// One break in the glass: the pieces, where each of them is at any time, and how
// the glass heals. Where they are follows from the time alone, so a break can be
// slowed down, held open and hurried along.

import { clamp, lerp, rng, smooth, type Gl, type Program, type Target, type Texture } from "./gl";
import { Cracks, SIDE, inWay, piecesOf, triangles, type Blow, type Box } from "./glass-cracks";

/** How thick the glass is, in pixels. */
export const THICK = 22;
/** A break has at most this many pieces. */
export const MOST = 2048;
const TURN = Math.PI * 2;

/** What the graphics card needs for one break while it lasts. */
export interface Slot {
  /** Three rows: where each piece is, how it is turned, and what it is. */
  pose: Texture;
  /** For every point of the sheet: the way to the nearest crack, when that got
   *  there and when it closes. */
  near: Target;
  /** How wide that crack is, to which side it slants, how far it is. */
  shape: Target;
  busy: boolean;
}

export interface Hit extends Omit<Blow, "hold" | "dense" | "long"> {
  /** `out`: something came through toward us. `in`: something goes back. */
  mode: "out" | "in";
  seed: number;
  power: number;
  /** The way it came, in radians. */
  dir: number;
  /** Seconds until the glass gives way. */
  t0: number;
  wait: number;
  /** Half the size of the hole. */
  hole: [number, number];
  /** What goes through there. */
  box: Box;
  /** Seconds after `t0` until the outermost pieces are back, and how long after
   *  them the ones in the middle are. */
  heal: number;
  close: number;
  sweep: number;
  /** What the glass around the hole does: tips, lifts, moves aside, and how far
   *  out that reaches. */
  tip: number;
  lift: number;
  push: number;
  fall: number;
}

/** How a piece that comes off flies. */
interface Flight {
  far: number;
  up: number;
  turn: number;
  spin: number;
  drift: number;
  home: number;
}

/** What a piece that stays in the sheet does. */
interface Lean {
  much: number;
  tip: number;
  up: number;
  push: number;
}

interface Piece {
  x: number;
  y: number;
  size: number;
  thick: number;
  /** It is turned about this. */
  axis: [number, number, number];
  out: [number, number];
  begins: number;
  /** The smaller, the sooner it is at full speed. */
  tau: number;
  /** When it is home, how long the way back takes, and when it is glass again. */
  seat: number;
  way: number;
  done: number;
  flight: Flight | null;
  lean: Lean | null;
  /** How much further out it goes, because more than one thing came through. */
  further: number;
}

/** Something that has come through, for the pieces to find their way under. */
export interface Over {
  x: number;
  y: number;
  z: number;
  hw: number;
  hh: number;
}

const ease = (h: number) => {
  h = clamp(h);
  return h * h * h * (h * (h * 6 - 15) + 10);
};

export class Break {
  t = 0;
  /** The first moment at which every piece is home, and the last crack closed. */
  readonly home: number;
  readonly end: number;
  /** When half of the pieces are on their way back. Until then things can still
   *  come through. */
  readonly closes: number;
  readonly mode: Hit["mode"];
  readonly t0: number;
  readonly x: number;
  readonly y: number;
  readonly hole: [number, number];
  readonly reach: number;
  /** Things that came through here, or are about to. */
  readonly guests = new Set<object>();
  /** Things the pieces have to stay under. */
  above: readonly Over[] = [];
  readonly vao: WebGLVertexArrayObject;
  readonly fronts: number;
  readonly corners: number;
  haste = 1;

  private readonly pieces: Piece[];
  private readonly data = new Float32Array(MOST * 12);
  private readonly buffers: WebGLBuffer[];
  private hurry: { from: number; seconds: number; all: number; t: number; pace: number } | null = null;

  constructor(
    private readonly g: Gl,
    nearest: Program,
    readonly slot: Slot,
    hit: Hit,
  ) {
    const { gl, W, H } = g;
    slot.busy = true;
    const rnd = rng(hit.seed * 7919 + 13);
    const blow: Blow = { ...hit, hold: 0.035, dense: hit.mode === "in", long: hit.mode === "in" ? 1.45 : 2 };
    const cracks = new Cracks(blow, W, H, rnd);
    const { V, E } = cracks;
    const all = piecesOf(cracks);
    const faces = all.faces.slice(0, MOST - 1);
    const { t0 } = hit;
    const R = hit.reach;
    this.mode = hit.mode;
    this.t0 = t0;
    this.x = hit.x;
    this.y = hit.y;
    this.hole = hit.hole;
    this.reach = R;

    this.pieces = faces.map((f) => {
      let x = 0;
      let y = 0;
      let cracked = 9;
      f.ring.forEach((v, i) => {
        const p = V[v];
        const q = V[f.ring[(i + 1) % f.ring.length]];
        const c = p.x * q.y - q.x * p.y;
        x += (p.x + q.x) * c;
        y += (p.y + q.y) * c;
        cracked = Math.min(cracked, p.t);
      });
      x /= 6 * f.area;
      y /= 6 * f.area;
      const points = f.ring.map((v) => V[v]);
      return this.piece(hit, rnd, { x, y, area: f.area, points, cracked, around: f.around });
    });
    const returns = this.pieces.flatMap((p) => (p.flight ? [p.seat - p.way] : [])).sort((a, b) => a - b);
    this.closes = returns[returns.length >> 1] ?? t0 + 0.2;

    // Every crack closes once the pieces on both sides are home; the ones that end
    // nowhere close from their tips.
    const shut = V.map((v) => t0 + hit.heal - 0.06 - hit.sweep * smooth(hit.hole[0] * 0.7, R, Math.hypot(v.x - hit.x, v.y - hit.y)));
    faces.forEach((f, i) => {
      for (const v of f.ring) shut[v] = Math.max(shut[v], this.pieces[i].seat + 0.05);
    });
    faces.forEach((f, i) => {
      this.pieces[i].done = Math.max(...f.ring.map((v) => shut[v])) + 0.24;
    });
    this.home = this.pieces.reduce((m, p) => Math.max(m, p.seat), 0);
    this.end = shut.reduce((m, s) => Math.max(m, s), 0) + 0.4;

    // The sides slant a little, both neighbours the same way.
    const slant = V.map((v): [number, number] => {
      let shortest = 40;
      for (const e of v.edges) shortest = Math.min(shortest, Math.hypot(V[E[e].a].x - V[E[e].b].x, V[E[e].a].y - V[E[e].b].y));
      const s = Math.min(8, shortest * 0.3);
      const a = Math.sin(v.x * 0.021 + hit.seed) * 3 + Math.cos(v.y * 0.017) * 3;
      return [Math.cos(a) * s, Math.sin(a) * s];
    });

    // ----- the pieces as triangles: fronts first, then sides and backs
    const places: number[] = [];
    const normals: number[] = [];
    const corner = (x: number, y: number, z: number, id: number, nx: number, ny: number, nz: number, along: number) => {
      places.push(x, y, z, id);
      normals.push(nx, ny, nz, along);
    };
    const cut = faces.map((f) => triangles(f.ring.map((v) => [V[v].x, V[v].y] as const)));
    faces.forEach((f, i) => {
      for (const j of cut[i]) corner(V[f.ring[j]].x, V[f.ring[j]].y, 0, i + 1, 0, 0, 1, 0);
    });
    this.fronts = places.length / 4;
    let along = 0;
    const wall = (u: number, w: number, id: number) => {
      const p = V[u];
      const q = V[w];
      const length = Math.hypot(q.x - p.x, q.y - p.y) || 1;
      const nx = (q.y - p.y) / length;
      const ny = -(q.x - p.x) / length;
      const s = slant[u];
      const t = slant[w];
      const nz = ((nx * (s[0] + t[0]) + ny * (s[1] + t[1])) * 0.5) / THICK;
      const a = along;
      const b = (along += length);
      const top = (v: typeof p, c: number) => corner(v.x, v.y, 0, id, nx, ny, nz, c);
      const foot = (v: typeof p, o: [number, number], c: number) => corner(v.x + o[0], v.y + o[1], -1, id, nx, ny, nz, c);
      top(p, a);
      top(q, b);
      foot(q, t, b);
      top(p, a);
      foot(q, t, b);
      foot(p, s, a);
    };
    faces.forEach((f, i) => {
      f.ring.forEach((u, j) => {
        const w = f.ring[(j + 1) % f.ring.length];
        wall(u, w, i + 1);
        // Beyond it is the sheet, which has a side here as well.
        if (!all.sides.has(w * SIDE + u)) wall(w, u, 0);
      });
    });
    faces.forEach((f, i) => {
      const t = cut[i];
      for (let j = 0; j < t.length; j += 3) {
        for (const m of [0, 2, 1]) {
          const v = f.ring[t[j + m]];
          corner(V[v].x + slant[v][0], V[v].y + slant[v][1], -1, i + 1, 0, 0, -1, 0);
        }
      }
    });
    this.corners = places.length / 4;
    this.vao = gl.createVertexArray();
    gl.bindVertexArray(this.vao);
    this.buffers = [places, normals].map((list, i) => {
      const buffer = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(list), gl.STATIC_DRAW);
      gl.enableVertexAttribArray(i);
      gl.vertexAttribPointer(i, 4, gl.FLOAT, false, 0, 0);
      return buffer;
    });
    gl.bindVertexArray(null);

    // ----- the way to the nearest crack, for every point of the sheet
    const wide = (v: number) => (V[v].edges.size < 2 ? 0 : clamp(1.15 - Math.hypot(V[v].x - hit.x, V[v].y - hit.y) / (R * 1.5), 0.3, 1));
    const lines: number[] = [];
    for (const { a, b, kind } of E) {
      if (kind === "edge") continue;
      const p = V[a];
      const q = V[b];
      for (const c of [0, 1, 2, 2, 1, 3]) lines.push(p.x, p.y, q.x, q.y, t0 + p.t, t0 + q.t, shut[a], shut[b], c, ...slant[a], ...slant[b], wide(a), wide(b));
    }
    this.measure(nearest, new Float32Array(lines));
    this.place();
  }

  /** What becomes of one piece. */
  private piece(hit: Hit, rnd: () => number, f: { x: number; y: number; area: number; points: { x: number; y: number }[]; cracked: number; around: boolean }): Piece {
    const { W, H } = this.g;
    const { mode, power, t0, box, way } = hit;
    const { x, y, points } = f;
    const dx = x - hit.x;
    const dy = y - hit.y;
    const r = Math.hypot(dx, dy) || 1;
    const size = Math.sqrt(f.area);
    const [r1, r2, r3] = [rnd(), rnd(), rnd()];
    let ox = dx / r;
    let oy = dy / r;
    // Whatever stands where the thing goes through gives way.
    const inTheWay = inWay(way, [...points, { x, y }]);
    const out = Math.hypot(dx / hit.hole[0], dy / hit.hole[1]);
    const from = inTheWay ? Math.min(out, 0.99) : mode === "in" ? Math.max(out, 1.01) : out + (r1 - 0.5) * 0.22;
    const small = clamp(1.25 - size / 120, 0.35, 1.2);
    const made = { x, y, size, thick: clamp(size / 92, 0.16, 0.98), done: 0, further: 0 };

    if (from < 1 && size < (inTheWay ? 420 : 260)) {
      const mx = ox + Math.cos(hit.dir) * 0.34 + (r3 - 0.5) * 0.5;
      const my = oy + Math.sin(hit.dir) * 0.34 + (r1 - 0.5) * 0.5;
      const ml = Math.hypot(mx, my) || 1;
      ox = mx / ml;
      oy = my / ml;
      // Far enough to clear the thing, so that it can come home under it.
      const clear = Math.min(ox ? ((ox > 0 ? box.x + box.hw : box.x - box.hw) - x) / ox : 1e9, oy ? ((oy > 0 ? box.y + box.hh : box.y - box.hh) - y) / oy : 1e9);
      let flight: Flight;
      let tau: number;
      let begins: number;
      let seat: number;
      let back: number;
      if (mode === "out") {
        begins = t0 + hit.wait + 0.035 * from + 0.022 * r3;
        tau = lerp(0.11, 0.2, r1);
        const turn = lerp(0.45, 1.5, lerp(0.55, 1, r2)) * lerp(0.7, 1.15, power) * small + (rnd() < 0.2 && size < 60 ? 3.4 : 0);
        flight = {
          far: Math.max(clear, 0) + lerp(24, 130 + 170 * power, r2 * r2) + size * 0.4,
          up: lerp(150, 480, power) * lerp(1.15, 0.42, clamp(from)) * lerp(0.45, 1.35, r3) * lerp(0.8, 1.15, small),
          turn,
          spin: (0.35 + 1.1 * rnd()) * small,
          drift: 26 + 46 * r1,
          home: turn > 2.6 ? TURN : 0,
        };
        seat = t0 + hit.heal + (1 - clamp(from)) * hit.close + 0.07 * r2;
        back = lerp(0.42, 0.62, r1) + 0.08 * power;
      } else {
        begins = t0 + hit.wait + 0.035 * from;
        tau = 0.045 + 0.025 * r1;
        flight = { far: Math.max(clear, 0) * 0.7 + 34 * r2, up: -(95 + 150 * r3), turn: -(0.4 + 0.8 * r1), spin: 0.2, drift: 0, home: 0 };
        seat = t0 + hit.heal + (1 - clamp(from)) * hit.close + 0.03 * r2;
        back = 0.27 + 0.05 * r1;
      }
      const loose = 0.55 * small;
      const v = [-oy + (rnd() - 0.5) * loose * 2, ox + (rnd() - 0.5) * loose * 2, (rnd() - 0.5) * loose * 1.5];
      const vl = Math.hypot(v[0], v[1], v[2]);
      return { ...made, axis: [v[0] / vl, v[1] / vl, v[2] / vl], out: [ox, oy], begins, tau, seat, way: back, flight, lean: null };
    }

    // It stays in the sheet and only gives a little, less at the edge of the screen.
    const edge = Math.min(x, W - x, y, H - y);
    const touches = points.some((p) => p.x < 1 || p.x > W - 1 || p.y < 1 || p.y > H - 1);
    const much = Math.exp((-Math.max(0, from - 1) * hit.hole[0]) / hit.fall) * clamp(1.5 - size / 330, 0.06, 1) * smooth(-10, 90, edge) * (touches ? 0.3 : 1);
    const lean: Lean = { much, tip: hit.tip * much * lerp(0.35, 1.25, r2), up: hit.lift * much * lerp(0.4, 1.2, r3), push: hit.push * much };
    const vx = -oy + (rnd() - 0.5) * 1.6;
    const vy = ox + (rnd() - 0.5) * 1.6;
    const vl = Math.hypot(vx, vy);
    return {
      ...made,
      axis: [vx / vl, vy / vl, 0],
      out: [ox, oy],
      begins: t0 + f.cracked + 0.02 + 0.3 * hit.wait,
      tau: 0.035 + 0.03 * r1,
      seat: t0 + hit.heal - 0.02 - hit.sweep * smooth(hit.hole[0] * 0.8, hit.reach, r) + 0.05 * r1,
      way: 0.2 + 0.14 * r2,
      flight: null,
      lean: much < 0.012 || f.around ? null : lean,
    };
  }

  private measure(nearest: Program, lines: Float32Array) {
    const { g, slot } = this;
    const { gl } = g;
    const vao = gl.createVertexArray();
    const buffer = gl.createBuffer();
    gl.bindVertexArray(vao);
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, lines, gl.STATIC_DRAW);
    const parts = [4, 4, 1, 4, 2];
    let at = 0;
    parts.forEach((n, i) => {
      gl.enableVertexAttribArray(i);
      gl.vertexAttribPointer(i, n, gl.FLOAT, false, 60, at);
      at += n * 4;
    });
    g.to(slot.near);
    g.blend(null);
    gl.clearColor(60, 0, 90, 0);
    gl.clearDepth(1);
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LESS);
    gl.depthMask(true);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    nearest.use();
    gl.drawArrays(gl.TRIANGLES, 0, lines.length / 15);
    gl.disable(gl.DEPTH_TEST);
    gl.bindVertexArray(null);
    gl.deleteVertexArray(vao);
    gl.deleteBuffer(buffer);
    g.to(null);
  }

  // ----- time -----------------------------------------------------------------

  /** Things can still come through. */
  get open(): boolean {
    return this.t < this.closes;
  }

  /** Be done in this many seconds. It gathers speed, so nothing jumps. */
  hasten(seconds: number, to = this.end) {
    const all = to - this.t;
    if (all > seconds) this.hurry = { from: this.t, seconds, all, t: 0, pace: this.haste };
  }

  get hurried(): boolean {
    return this.hurry !== null;
  }

  /** `held`: somebody still has to come through. */
  step(dt: number, held: boolean) {
    const h = this.hurry;
    if (h) {
      h.t = Math.min(h.seconds, h.t + dt);
      this.t = h.from + h.pace * h.t + (h.all - h.pace * h.seconds) * Math.pow(h.t / h.seconds, 2.3);
      if (h.t >= h.seconds) this.hurry = null;
    } else {
      // The pieces hang in the air, nearly still, until everybody is through.
      const most = held ? clamp((this.closes - this.t) / 0.3) : 1;
      this.haste += (most - this.haste) * (1 - Math.exp(-dt * 16));
      this.t += dt * this.haste;
    }
    if (this.above.length > 1) this.makeRoom(dt);
    this.place();
  }

  /** The pieces were thrown clear of the first thing. With more of them lying there
   *  they have to go further, or they would come home through one. */
  private makeRoom(dt: number) {
    const { above, pieces } = this;
    const left = Math.min(...above.map((b) => b.x - b.hw));
    const right = Math.max(...above.map((b) => b.x + b.hw));
    const upper = Math.min(...above.map((b) => b.y - b.hh));
    const lower = Math.max(...above.map((b) => b.y + b.hh));
    const soon = 1 - Math.exp(-dt * 7);
    for (const k of pieces) {
      if (!k.flight || k.x < left || k.x > right || k.y < upper || k.y > lower) continue;
      const [ox, oy] = k.out;
      const clear = Math.min(ox ? ((ox > 0 ? right : left) - k.x) / ox : 1e9, oy ? ((oy > 0 ? lower : upper) - k.y) / oy : 1e9);
      k.further += (Math.max(0, clear + k.size * 0.6 - k.flight.far) - k.further) * soon;
    }
  }

  get healed(): boolean {
    return this.t >= this.end;
  }

  /** Where every piece is right now. */
  private place() {
    const { data, t } = this;
    const row = MOST * 4;
    // Number 0 is the sheet itself.
    data[3] = 0;
    data[row + 3] = 1;
    data[row * 2 + 3] = 0;
    this.pieces.forEach((k, i) => {
      const o = (i + 1) * 4;
      const q = t - k.begins;
      const after = t - k.seat;
      let x = 0;
      let y = 0;
      let z = 0;
      let a = 0;
      let loose = 0;
      const live = (k.flight || k.lean) && q > 0 && t < k.done + 0.12;
      if (live) {
        const h = clamp((t - (k.seat - k.way)) / k.way);
        if (k.flight) {
          const f = k.flight;
          const forward = this.mode === "out";
          const e = 1 - Math.exp(-q / k.tau);
          const far = ((f.far + k.further) * e + f.drift * q) * (1 - ease(((h - 0.1) / 0.9) * lerp(0.86, 1, h)));
          x = k.out[0] * far;
          y = k.out[1] * far;
          z = (f.up * e + (forward ? f.drift * 0.5 * q : 0)) * (1 - ease(Math.pow(h, 0.9) / 0.74)) + (forward ? 5 * Math.sin(Math.PI * smooth(0.3, 1, h)) : 0);
          a = h >= 1 ? 0 : lerp(f.home, f.turn * (1 - Math.exp(-q / (k.tau * 1.9))) + f.spin * q, 1 - ease(Math.pow(h, 0.85) / 0.86));
          if (h > 0) {
            for (const b of this.above) {
              const beside = Math.max(Math.abs(k.x + x - b.x) - b.hw, Math.abs(k.y + y - b.y) - b.hh) - k.size * 0.75;
              const under = b.z - 12 - k.size * 0.45 * Math.abs(Math.sin(a)) + Math.max(0, beside) * 1.4;
              z = lerp(z, Math.min(z, Math.max(2, under)), ease(h / 0.42));
            }
          }
          loose = smooth(0, 0.05, q) * (1 - smooth(-0.02, 0.08, after));
        } else if (k.lean) {
          const s = k.lean;
          const e = (1 - Math.exp(-q / k.tau) * Math.cos(q * 26)) * (1 - ease(h));
          a = s.tip * e;
          z = s.up * e;
          x = k.out[0] * s.push * e;
          y = k.out[1] * s.push * e;
          loose = clamp(s.much * 1.6) * smooth(0, 0.06, q) * (1 - smooth(-0.03, 0.08, after));
        }
        // It sits down with a tremble.
        if (after > 0 && after < 0.2) {
          const w = Math.exp(-after / 0.05) * Math.sin(after * 52) * (1 - smooth(0.12, 0.2, after));
          a += w * (k.lean ? 0.3 * Math.abs(k.lean.tip) : 0.035);
          z += -w * (k.lean ? 0.25 * Math.abs(k.lean.up) : 2.2);
        }
        if (after > 0.2) x = y = z = a = 0;
      }
      const s = Math.sin(a / 2);
      data[o] = x;
      data[o + 1] = y;
      data[o + 2] = z;
      data[o + 3] = live ? 1 - smooth(k.done, k.done + 0.1, t) : 0;
      data[row + o] = k.axis[0] * s;
      data[row + o + 1] = k.axis[1] * s;
      data[row + o + 2] = k.axis[2] * s;
      data[row + o + 3] = Math.cos(a / 2);
      data[row * 2 + o] = k.x;
      data[row * 2 + o + 1] = k.y;
      data[row * 2 + o + 2] = k.flight ? k.thick : 1;
      data[row * 2 + o + 3] = live && (x || y || z || a) ? Math.max(loose, 0.002) : 0;
    });
    this.g.write(this.slot.pose, data);
  }

  free() {
    const { gl } = this.g;
    gl.deleteVertexArray(this.vao);
    for (const b of this.buffers) gl.deleteBuffer(b);
    this.slot.busy = false;
  }
}
