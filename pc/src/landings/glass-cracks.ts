// How a sheet of glass breaks.
//
// A small crushed middle. Radial cracks first, more of them the harder the hit:
// they wander a little, fork, and some stop short. Then cracks across, from one
// radial to the next, never one clean circle. A crack that meets another stops
// there. So the pieces are crumbs in the middle and long daggers further out.
//
// The cracks are grown as a graph; the pieces are the faces of that graph.

import { clamp, lerp, smooth } from "./gl";

const TURN = Math.PI * 2;

export const wrap = (a: number) => {
  while (a > Math.PI) a -= TURN;
  while (a < -Math.PI) a += TURN;
  return a;
};

export interface Vertex {
  x: number;
  y: number;
  /** When the crack gets here, in seconds after the hit. */
  t: number;
  /** The cracks that meet here. */
  edges: Set<number>;
}

export interface Crack {
  a: number;
  b: number;
  kind: "radial" | "across" | "edge";
}

/** A box around a middle: `hw` and `hh` are half of its size. */
export interface Box {
  x: number;
  y: number;
  hw: number;
  hh: number;
}

export interface Blow {
  x: number;
  y: number;
  /** How far the longest radials go. */
  reach: number;
  /** Cracks across are made out to here. */
  rings: number;
  radials: number;
  /** Pixels a second. */
  speed: number;
  /** Seconds before the first crack across. */
  hold: number;
  /** Leaves hardly any gap in the cracks across. */
  dense: boolean;
  /** One ring at this distance that goes all the way round. */
  rim: number;
  /** What must be broken up, because something goes through there. */
  way: Box;
  /** A piece in the way may not reach further than this many times the way. */
  long: number;
}

/** No crack has reached it: the corners of the screen, and the middle before
 *  anything happened. */
const NEVER = 9;
const CELL = 48;
/** The four corners of the screen come first, then the middle of the blow. */
const MIDDLE = 4;

interface Tip {
  v: number;
  angle: number;
  length: number;
  t: number;
  home: number;
  bend: number;
  fork: number;
  wobble: number;
}

export class Cracks {
  readonly V: Vertex[] = [];
  readonly E: Crack[] = [];
  /** Which cracks pass through each square of the screen. */
  private readonly grid = new Map<number, number[]>();
  private readonly cx: number;
  private readonly cy: number;

  constructor(
    private readonly blow: Blow,
    private readonly W: number,
    private readonly H: number,
    private readonly rnd: () => number,
  ) {
    this.cx = blow.x;
    this.cy = blow.y;
    const corners = [this.vertex(0, 0, NEVER), this.vertex(W, 0, NEVER), this.vertex(W, H, NEVER), this.vertex(0, H, NEVER)];
    for (let i = 0; i < 4; i++) this.crack(corners[i], corners[(i + 1) % 4], "edge");
    this.radials();
    this.across();
    this.clearTheWay();
    this.chips();
  }

  // ----- the graph ------------------------------------------------------------

  private squares(x0: number, y0: number, x1: number, y1: number): number[] {
    const out: number[] = [];
    for (let i = Math.floor(Math.min(x0, x1) / CELL); i <= Math.floor(Math.max(x0, x1) / CELL); i++) {
      for (let j = Math.floor(Math.min(y0, y1) / CELL); j <= Math.floor(Math.max(y0, y1) / CELL); j++) out.push((i + 9) * 4096 + j + 9);
    }
    return out;
  }

  private file(e: number) {
    const p = this.V[this.E[e].a];
    const q = this.V[this.E[e].b];
    for (const k of this.squares(p.x, p.y, q.x, q.y)) {
      const there = this.grid.get(k);
      if (there) there.push(e);
      else this.grid.set(k, [e]);
    }
  }

  private vertex(x: number, y: number, t: number): number {
    return this.V.push({ x, y, t, edges: new Set() }) - 1;
  }

  private crack(a: number, b: number, kind: Crack["kind"]) {
    if (a === b) return;
    for (const e of this.V[a].edges) if (this.E[e].a === b || this.E[e].b === b) return;
    const e = this.E.push({ a, b, kind }) - 1;
    this.V[a].edges.add(e);
    this.V[b].edges.add(e);
    this.file(e);
  }

  private other(e: number, v: number): number {
    return this.E[e].a === v ? this.E[e].b : this.E[e].a;
  }

  /** A vertex on a crack, at this place or at an end that is very near. */
  private split(e: number, x: number, y: number): number {
    const { V, E } = this;
    const { a, b, kind } = E[e];
    const p = V[a];
    const q = V[b];
    const length = Math.hypot(q.x - p.x, q.y - p.y);
    const k = Math.hypot(x - p.x, y - p.y) / length;
    if (k * length < 2.5) return a;
    if ((1 - k) * length < 2.5) return b;
    const v = this.vertex(x, y, kind === "edge" ? NEVER : lerp(p.t, q.t, k));
    V[b].edges.delete(e);
    E[e].b = v;
    V[v].edges.add(e);
    const rest = E.push({ a: v, b, kind }) - 1;
    V[v].edges.add(rest);
    V[b].edges.add(rest);
    this.file(rest);
    return v;
  }

  /** The first crack in the way from vertex `v` to this place. */
  private hit(v: number, x: number, y: number) {
    const { V, E } = this;
    const p = V[v];
    const dx = x - p.x;
    const dy = y - p.y;
    let best: { s: number; e: number; x: number; y: number } | null = null;
    const seen = new Set<number>();
    for (const k of this.squares(p.x, p.y, x, y)) {
      for (const e of this.grid.get(k) ?? []) {
        if (seen.has(e)) continue;
        seen.add(e);
        const { a, b } = E[e];
        if (a === v || b === v) continue;
        const q = V[a];
        const ex = V[b].x - q.x;
        const ey = V[b].y - q.y;
        const det = dx * ey - dy * ex;
        if (Math.abs(det) < 1e-6) continue;
        const s = ((q.x - p.x) * ey - (q.y - p.y) * ex) / det;
        const u = ((q.x - p.x) * dy - (q.y - p.y) * dx) / det;
        const slack = Math.min(0.02, 1.5 / Math.hypot(ex, ey));
        if (s > 1e-4 && s <= 1 && u >= -slack && u <= 1 + slack && (!best || s < best.s)) best = { s, e, x: p.x + dx * s, y: p.y + dy * s };
      }
    }
    return best;
  }

  /** On the edge of the screen, or past it. */
  private outside({ x, y }: { x: number; y: number }): boolean {
    return x < 1 || x > this.W - 1 || y < 1 || y > this.H - 1;
  }

  /** One step of a crack. It looks a little ahead, so that it joins what it was
   *  about to touch. */
  private advance(v: number, angle: number, step: number, t: number, kind: Crack["kind"]): { v: number; end: boolean; stuck: boolean } {
    const { V } = this;
    const p = V[v];
    const x = p.x + Math.cos(angle) * step;
    const y = p.y + Math.sin(angle) * step;
    if (this.outside(p) && this.outside({ x, y })) return { v, end: true, stuck: true };
    const hit = this.hit(v, p.x + Math.cos(angle) * step * 1.4, p.y + Math.sin(angle) * step * 1.4);
    if (hit) {
      const w = this.split(hit.e, hit.x, hit.y);
      if (V[w].t > NEVER - 1) V[w].t = t;
      this.crack(v, w, kind);
      return { v: w, end: true, stuck: false };
    }
    const w = this.vertex(x, y, t);
    this.crack(v, w, kind);
    return { v: w, end: false, stuck: false };
  }

  private far(o: { x: number; y: number }): number {
    return Math.hypot(o.x - this.cx, o.y - this.cy);
  }

  private around(o: { x: number; y: number }): number {
    return Math.atan2(o.y - this.cy, o.x - this.cx);
  }

  /** Where the radials cross a circle, in order around it. */
  private crossing(r: number) {
    const { V, E } = this;
    const out: { e: number; x: number; y: number; angle: number }[] = [];
    E.forEach((crack, e) => {
      if (crack.kind !== "radial") return;
      const p = V[crack.a];
      const q = V[crack.b];
      const a = this.far(p) - r;
      const b = this.far(q) - r;
      if (a * b > 0 || a === b) return;
      const k = a / (a - b);
      const at = { x: lerp(p.x, q.x, k), y: lerp(p.y, q.y, k) };
      out.push({ e, ...at, angle: this.around(at) });
    });
    return out.sort((a, b) => a.angle - b.angle);
  }

  // ----- radials --------------------------------------------------------------

  /** All of them grow at once: the one that is earliest in time takes the next
   *  step. */
  private radials() {
    const { V, rnd, cx, cy } = this;
    const { reach, radials, speed } = this.blow;
    const tips: Tip[] = [];
    const first = Math.min(radials, 7);
    const turned = rnd() * TURN;
    const middle = this.vertex(cx, cy, 0);
    const length = () => {
      const r = rnd();
      return reach * (r < 0.34 ? 0.92 + 0.3 * rnd() : 0.34 + 0.5 * rnd());
    };
    const tip = (v: number, angle: number, long: number, t: number, home: number) =>
      tips.push({ v, angle, length: long, t, home, bend: (rnd() - 0.5) * 0.34, fork: 46 + 80 * rnd(), wobble: 0 });
    for (let i = 0; i < first; i++) {
      const a = turned + ((i + (rnd() - 0.5) * 0.62) / first) * TURN;
      tip(middle, a, length(), 0, a);
    }

    // The crushed middle: a broken ring, from which the other radials start.
    const crush = () => {
      const r = 15 + 7 * rnd();
      const on = this.E.flatMap((crack, e) => (crack.kind === "radial" ? [e] : []));
      const ring: number[] = [];
      for (const e of on) {
        const p = V[this.E[e].a];
        const q = V[this.E[e].b];
        const here = r * (0.72 + 0.62 * rnd());
        const rp = this.far(p);
        const rq = this.far(q);
        if (rp > here || rq <= here) continue;
        const k = (here - rp) / (rq - rp);
        ring.push(this.split(e, lerp(p.x, q.x, k), lerp(p.y, q.y, k)));
      }
      ring.sort((i, j) => this.around(V[i]) - this.around(V[j]));
      const extra = radials - first;
      const t = 0.012;
      let given = 0;
      ring.forEach((v, i) => {
        const w = ring[(i + 1) % ring.length];
        const p = V[v];
        const q = V[w];
        const want = Math.round(((i + 1) * extra) / ring.length) - given;
        given += want;
        let last = v;
        for (let k = 1; k <= want; k++) {
          const f = k / (want + 1);
          const x = lerp(p.x, q.x, f);
          const y = lerp(p.y, q.y, f);
          const out = 1 + 0.16 * (rnd() - 0.2);
          const m = this.vertex(cx + (x - cx) * out, cy + (y - cy) * out, t);
          this.crack(last, m, "across");
          const a = Math.atan2(y - cy, x - cx) + (rnd() - 0.5) * 0.18;
          tip(m, a, length(), t, a);
          last = m;
        }
        this.crack(last, w, "across");
      });
    };

    let crushed = false;
    for (let guard = 0; guard < 6000 && tips.length > 0; guard++) {
      let next = 0;
      for (let i = 1; i < tips.length; i++) if (tips[i].t < tips[next].t) next = i;
      const k = tips[next];
      const p = V[k.v];
      const r = this.far(p);
      if (!crushed && r > 34) {
        crushed = true;
        crush();
        continue;
      }
      const step = clamp(r * 0.11, 7, 25) * (0.7 + 0.6 * rnd());
      const left = 1 - r / k.length;
      const pace = speed * (0.35 + 0.65 * clamp(left * 3.2));
      k.wobble = k.wobble * 0.72 + (rnd() - 0.5) * 0.17;
      if (rnd() < 0.07) k.wobble += (rnd() - 0.5) * 0.5;
      const want = (r < 4 ? k.home : this.around(p)) + k.bend;
      k.angle += wrap(want - k.angle) * 0.3 + k.wobble * (r < 30 ? 0.4 : 1);
      k.t += step / pace;
      const s = this.advance(k.v, k.angle, step, k.t, "radial");
      if (s.end || r + step > k.length) {
        tips.splice(next, 1);
        continue;
      }
      k.v = s.v;
      if (r > k.fork && r < reach * 0.62) {
        k.fork = r * (1.75 + 1.1 * rnd()) + 20;
        if (rnd() < 0.8) {
          const to = rnd() < 0.5 ? -1 : 1;
          k.angle -= to * 0.15;
          tip(k.v, k.angle + to * (0.42 + 0.3 * rnd()), Math.min(reach * 1.1, r + (k.length - r) * (0.3 + 0.8 * rnd())), k.t, 0);
        }
      }
    }
    if (!crushed) crush();
  }

  // ----- cracks across --------------------------------------------------------

  private across() {
    const { V, rnd, cx, cy } = this;
    const { rings, rim, dense, hold, speed } = this.blow;
    let rimmed = rim === 0;
    for (let r = 27 + 6 * rnd(); r < rings; r *= 1.42 + 0.36 * rnd()) {
      let whole = false;
      if (!rimmed && r > rim * 0.74) {
        r = rim;
        rimmed = whole = true;
      }
      const list = this.crossing(r);
      if (list.length < 3) break;
      const skip = whole ? 0.04 : dense ? 0.12 : 0.2 + 0.34 * smooth(40, rings, r);
      const start = Math.floor(rnd() * list.length);
      // Where the last one ended, so that the next can go on from there.
      let from: number | null = null;
      for (let i = 0; i < list.length; i++) {
        const A = list[(start + i) % list.length];
        const B = list[(start + i + 1) % list.length];
        let gap = B.angle - A.angle;
        if (gap <= 0) gap += TURN;
        if (gap > (whole ? 2.7 : 1.25) || gap * r < 7 || rnd() < skip) {
          from = null;
          continue;
        }
        let v: number | null = from;
        if (v === null || (!whole && rnd() < 0.42)) {
          const k = r * (1 + (rnd() - 0.5) * 0.26);
          const near = this.crossing(k)
            .filter((o) => Math.abs(wrap(o.angle - A.angle)) < 0.12)
            .sort((a, b) => Math.abs(wrap(a.angle - A.angle)) - Math.abs(wrap(b.angle - A.angle)))[0];
          if (!near) {
            from = null;
            continue;
          }
          v = this.split(near.e, near.x, near.y);
        }
        const p = V[v];
        const r1 = this.far(p) * (1 + (rnd() - 0.5) * 0.2);
        const tx = cx + Math.cos(B.angle) * r1;
        const ty = cy + Math.sin(B.angle) * r1;
        const D = Math.hypot(tx - p.x, ty - p.y);
        const step = Math.max(5, D / Math.max(2, Math.round(D / 22)));
        const bow = (rnd() - 0.25) * 0.5;
        let t = p.t + hold + 0.018 * rnd() + r * 0.00003;
        let w: number = v;
        let past = 0;
        from = null;
        for (let k = 0; k < 40; k++) {
          const q = V[w];
          const togo = Math.hypot(tx - q.x, ty - q.y);
          const a = !past && togo > step * 0.8 ? Math.atan2(ty - q.y, tx - q.x) + bow * clamp(togo / D - 0.35, -0.35, 0.65) : Math.atan2(ty - p.y, tx - p.x);
          t += step / (speed * 0.62);
          const s = this.advance(w, a + (rnd() - 0.5) * 0.16, step, t, "across");
          w = s.v;
          if (s.end) {
            from = w;
            break;
          }
          if ((past || togo < step * 0.8) && ++past > 5) break;
        }
      }
    }
  }

  // ----- the way of the thing -------------------------------------------------

  /** Nothing big may reach into the way of the thing: no large piece, and not the
   *  whole sheet around the cracks either. Where something does, a crack runs
   *  around the way, through it, from side to side. */
  private clearTheWay() {
    const { V, E } = this;
    const { rim, way, long } = this.blow;
    const out = Math.max(rim, Math.hypot(way.hw + Math.abs(way.x - this.cx), way.hh + Math.abs(way.y - this.cy)) * 1.05);
    for (let pass = 0; pass < 7; pass++) {
      const far = out * (1 + pass * 0.06);
      const { faces, outer } = piecesOf(this);
      const big = faces.filter((f) => (f.area > 9e4 || f.ring.some((v) => this.far(V[v]) > far * long)) && inWay(way, f.ring.map((v) => V[v]))).map((f) => f.ring);
      const open = outer.length === 0 ? big.length === 0 && faces.length === 0 : !this.takesIn(outer[0], way);
      if (open) big.push(outer[0] ?? []);
      if (big.length === 0) break;

      for (const ring of big) {
        const P = ring.map((v) => ({ x: V[v].x, y: V[v].y, r: this.far(V[v]) }));
        const onBorder = (o: Vertex) =>
          P.some((p, i) => {
            const q = P[(i + 1) % P.length];
            const ex = q.x - p.x;
            const ey = q.y - p.y;
            const k = clamp(((o.x - p.x) * ex + (o.y - p.y) * ey) / (ex * ex + ey * ey || 1));
            return Math.hypot(p.x + ex * k - o.x, p.y + ey * k - o.y) < 0.6;
          });
        let any = false;
        for (let i = 0; i < P.length; i++) {
          const p = P[i];
          const q = P[(i + 1) % P.length];
          const u = ring[i];
          const w = ring[(i + 1) % P.length];
          if (p.r >= far || q.r < far) continue;
          const e = [...V[u].edges].find((e) => E[e].a === w || E[e].b === w);
          if (e === undefined) continue;
          any = true;
          const ex = q.x - p.x;
          const ey = q.y - p.y;
          const A = ex * ex + ey * ey;
          const B = (p.x - this.cx) * ex + (p.y - this.cy) * ey;
          const k = clamp((-B + Math.sqrt(Math.max(0, B * B - A * (p.r * p.r - far * far)))) / A);
          this.runRound(this.split(e, lerp(p.x, q.x, k), lerp(p.y, q.y, k)), far, pass, onBorder);
        }
        if (!any) {
          const start = this.crossing(far)[0];
          if (start) this.runRound(this.split(start.e, start.x, start.y), far, pass, onBorder);
        }
      }
      if (open && outer.length > 0) this.holdTheRing(outer[0], far);
    }
  }

  /** Whether the broken part takes in the whole way. */
  private takesIn(ring: number[], way: Box): boolean {
    const P = ring.map((v) => this.V[v]);
    if (P.some((p) => Math.abs(p.x - way.x) < way.hw * 0.97 && Math.abs(p.y - way.y) < way.hh * 0.97)) return false;
    for (const i of [-1, 0, 1]) {
      for (const j of [-1, 0, 1]) {
        if (i === 0 && j === 0) continue;
        const x = clamp(way.x + i * way.hw * 0.97, 2, this.W - 2);
        const y = clamp(way.y + j * way.hh * 0.97, 2, this.H - 2);
        if (!inside(P, x, y)) return false;
      }
    }
    return true;
  }

  /** The crack left the screen at this angle: where does it come in again? */
  private comeBack(angle: number, far: number): { v: number; by: number } | null {
    const { V, E, W, H, cx, cy } = this;
    for (let a = angle + 0.02; a < angle + TURN; a += 0.02) {
      const x = cx + Math.cos(a) * far * 1.08;
      const y = cy + Math.sin(a) * far * 1.08;
      if (x < 3 || x > W - 3 || y < 3 || y > H - 3) continue;
      const b = a - 0.02;
      const u = clamp(cx + Math.cos(b) * far * 1.08, 0, W);
      const w = clamp(cy + Math.sin(b) * far * 1.08, 0, H);
      const near = Math.min(u, W - u, w, H - w);
      const X = near === u ? 0 : near === W - u ? W : u;
      const Y = near === u || near === W - u ? w : near === w ? 0 : H;
      for (let e = 0; e < E.length; e++) {
        if (E[e].kind !== "edge") continue;
        const p = V[E[e].a];
        const q = V[E[e].b];
        const on = X >= Math.min(p.x, q.x) - 0.01 && X <= Math.max(p.x, q.x) + 0.01 && Y >= Math.min(p.y, q.y) - 0.01 && Y <= Math.max(p.y, q.y) + 0.01;
        if (on && Math.hypot(q.x - p.x, q.y - p.y) > 0.01) return { v: this.split(e, X, Y), by: a - angle };
      }
    }
    return null;
  }

  /** Runs once around the middle, nearly straight from crack to crack and then in
   *  a new direction. */
  private runRound(v: number, far: number, pass: number, onBorder: (o: Vertex) => boolean) {
    const { V, rnd } = this;
    const { speed, hold } = this.blow;
    const firm = pass > 1;
    let fresh = true;
    let t = far / speed + hold;
    let head = 0;
    let left = 0;
    let gone = 0;
    for (let n = 0; n < 260 && gone < TURN * 1.04; n++) {
      const o = V[v];
      const step = 13 + 11 * rnd();
      const angle = this.around(o);
      if (left-- <= 0) {
        const out = far * (1 + (firm ? 0.08 : 0.24) * rnd()) - this.far(o);
        head = angle + Math.PI / 2 - clamp(out / (firm ? 40 : 70), -0.8, 0.6) + (firm ? 0 : (rnd() - 0.5) * 0.3);
        left = firm ? 0 : 2 + Math.floor(5 * rnd());
        if (fresh && this.outside(o)) {
          head = angle + Math.PI / 2 + 0.12;
          left = 3;
        }
      }
      // Starting on the edge of the screen: inwards.
      for (let j = 0; fresh && j < 9 && this.outside(o) && this.outside({ x: o.x + Math.cos(head) * step, y: o.y + Math.sin(head) * step }); j++) head += 0.3;
      fresh = false;
      t += step / (speed * 0.8);
      const s = this.advance(v, head + (rnd() - 0.5) * 0.14, step, t, "across");
      v = s.v;
      if (s.end && rnd() < 0.7) left = 0;
      gone += wrap(this.around(V[v]) - angle);
      if (s.end && (onBorder(V[v]) || gone > TURN * 0.98)) break;
      if (s.end && this.outside(V[v])) {
        const back = this.comeBack(this.around(V[v]), far);
        if (!back) break;
        gone += back.by;
        if (gone > TURN * 0.98) break;
        v = back.v;
        left = 0;
        fresh = true;
      }
    }
  }

  /** Enough cracks from the broken part out to the ring around it, on all sides,
   *  to hold it. */
  private holdTheRing(outline: number[], far: number) {
    const { V, rnd } = this;
    const { speed, hold } = this.blow;
    const on = this.crossing(far * 0.97);
    const turned = rnd() * TURN;
    for (let k = 0; k < 6; k++) {
      const to = turned + ((k + (rnd() - 0.5) * 0.4) * TURN) / 6;
      if (on.some((o) => Math.abs(wrap(o.angle - to)) < 0.4)) continue;
      let v = -1;
      let top = -1;
      for (const i of outline) {
        const d = Math.cos(wrap(this.around(V[i]) - to)) * this.far(V[i]);
        if (d > top) {
          top = d;
          v = i;
        }
      }
      if (v < 0) continue;
      let t = V[v].t < NEVER ? V[v].t + 0.01 : hold;
      let head = to;
      for (let n = 0; n < 60; n++) {
        const step = 12 + 9 * rnd();
        if (this.far(V[v]) > far * 1.35) break;
        head += (rnd() - 0.5) * 0.22 + wrap(to - head) * 0.2;
        t += step / speed;
        const s = this.advance(v, head, step, t, "radial");
        v = s.v;
        if (s.stuck || (s.end && n > 0)) break;
      }
    }
  }

  /** Little chips at the corners where cracks meet. */
  private chips() {
    const { V, E, rnd } = this;
    for (let v = 0, n = V.length; v < n; v++) {
      const o = V[v];
      if (this.far(o) < 40 || o.edges.size < 3 || rnd() > 0.2) continue;
      const arms = [...o.edges]
        .filter((e) => E[e].kind !== "edge")
        .map((e) => {
          const q = V[this.other(e, v)];
          return { e, angle: Math.atan2(q.y - o.y, q.x - o.x), length: Math.hypot(q.x - o.x, q.y - o.y) };
        })
        .sort((a, b) => a.angle - b.angle);
      if (arms.length < 3) continue;
      const i = Math.floor(rnd() * arms.length);
      const A = arms[i];
      const B = arms[(i + 1) % arms.length];
      let gap = B.angle - A.angle;
      if (gap < 0) gap += TURN;
      if (gap < 0.6 || gap > 2.3) continue;
      const la = Math.min(A.length * 0.8, 7 + 17 * rnd());
      const lb = Math.min(B.length * 0.8, 7 + 17 * rnd());
      if (la < 5 || lb < 5) continue;
      const p = this.split(A.e, o.x + Math.cos(A.angle) * la, o.y + Math.sin(A.angle) * la);
      const q = this.split(B.e, o.x + Math.cos(B.angle) * lb, o.y + Math.sin(B.angle) * lb);
      const mx = (V[p].x + V[q].x) / 2;
      const my = (V[p].y + V[q].y) / 2;
      const m = this.vertex(mx - (o.x - mx) * 0.16, my - (o.y - my) * 0.16, o.t + 0.05);
      this.crack(p, m, "across");
      this.crack(m, q, "across");
    }
  }
}

function inside(P: readonly { x: number; y: number }[], x: number, y: number): boolean {
  let on = false;
  for (let a = 0, b = P.length - 1; a < P.length; b = a++) {
    if (P[a].y > y !== P[b].y > y && x < ((P[b].x - P[a].x) * (y - P[a].y)) / (P[b].y - P[a].y) + P[a].x) on = !on;
  }
  return on;
}

export const inWay = (way: Box, points: readonly { x: number; y: number }[]) => points.some((p) => Math.abs(p.x - way.x) < way.hw && Math.abs(p.y - way.y) < way.hh);

// ----- the pieces ---------------------------------------------------------------

export interface Face {
  ring: number[];
  area: number;
  /** It goes all the way round the pattern: not a piece, but the sheet. */
  around: boolean;
}

export interface Pieces {
  faces: Face[];
  /** Which face lies along `from * SIDE + to`, counted from 1; -1 for a sliver. */
  sides: Map<number, number>;
  /** The outlines of the broken part. */
  outer: number[][];
}

export const SIDE = 65536;

/** Walks round every face of the graph. Cracks that end nowhere, and loops that
 *  hang on by one thread, are left out: they only show as cracks. What remains
 *  are plain polygons. */
export function piecesOf({ V, E }: Pick<Cracks, "V" | "E">): Pieces {
  const dead = new Uint8Array(E.length);
  const other = (e: number, v: number) => (E[e].a === v ? E[e].b : E[e].a);
  const live = (v: number) => [...V[v].edges].filter((e) => !dead[e]);
  const area = (ring: number[]) => {
    let sum = 0;
    for (let i = 0; i < ring.length; i++) {
      const p = V[ring[i]];
      const q = V[ring[(i + 1) % ring.length]];
      sum += p.x * q.y - q.x * p.y;
    }
    return sum / 2;
  };
  /** Everything that hangs together with these. */
  const reached = (from: number[]) => {
    const on = new Uint8Array(V.length);
    const todo = [...from];
    for (const v of from) on[v] = 1;
    while (todo.length > 0) {
      const v = todo.pop() as number;
      for (const e of live(v)) {
        const w = other(e, v);
        if (on[w]) continue;
        on[w] = 1;
        todo.push(w);
      }
    }
    return on;
  };

  for (let pass = 0; ; pass++) {
    const ends = V.map((_, i) => i);
    while (ends.length > 0) {
      const v = ends.pop() as number;
      const l = live(v);
      if (l.length !== 1) continue;
      dead[l[0]] = 1;
      ends.push(other(l[0], v));
    }
    const near = reached([0, MIDDLE]);
    E.forEach((e, i) => {
      if (!near[e.a]) dead[i] = 1;
    });

    const round = V.map((v, i) =>
      live(i)
        .map((e) => {
          const w = other(e, i);
          return { e, w, angle: Math.atan2(V[w].y - v.y, V[w].x - v.x) };
        })
        .sort((a, b) => a.angle - b.angle),
    );
    const used = new Set<number>();
    const faces: Face[] = [];
    const outer: number[][] = [];
    const sides = new Map<number, number>();
    const cut = new Set<number>();
    for (let u = 0; u < V.length; u++) {
      for (const first of round[u]) {
        if (used.has(u * SIDE + first.w)) continue;
        const ring: number[] = [];
        const keys: number[] = [];
        const mine = new Set<number>();
        let onlyEdge = true;
        let a = u;
        let b = first.w;
        for (let guard = 0; guard < 6000; guard++) {
          const k = a * SIDE + b;
          if (used.has(k)) break;
          used.add(k);
          keys.push(k);
          ring.push(a);
          const at = round[b];
          const i = at.findIndex((o) => o.w === a);
          const { e } = at[i];
          const edge = E[e].kind === "edge";
          if (!edge) onlyEdge = false;
          // Both sides of a crack in one face: it holds on by that crack alone.
          if (mine.has(e) && !edge) cut.add(e);
          mine.add(e);
          a = b;
          b = at[(i + at.length - 1) % at.length].w;
        }
        const size = area(ring);
        if (size < -1 && !onlyEdge) outer.push(ring);
        if (size > 0 && size <= 1) for (const q of keys) sides.set(q, -1);
        if (size <= 1 || onlyEdge) continue;
        if (new Set(ring).size < ring.length) {
          // It touches itself. The loop inside it goes.
          const was = new Map<number, number>();
          ring.forEach((v, i) => {
            const before = was.get(v);
            if (before !== undefined) {
              const loop = ring.slice(before, i);
              if (area(loop) < 0) {
                loop.forEach((p, j) => {
                  const q = loop[(j + 1) % loop.length];
                  for (const e of V[p].edges) if (other(e, p) === q && E[e].kind !== "edge") cut.add(e);
                });
              }
            }
            was.set(v, i);
          });
        }
        faces.push({ ring, area: size, around: false });
        for (const q of keys) sides.set(q, faces.length);
      }
    }
    if (cut.size === 0 || pass > 7) {
      const mine = reached([MIDDLE]);
      const m = V[MIDDLE];
      if (outer.length > 0) {
        for (const f of faces) {
          if (!mine[f.ring[0]]) f.around = inside(f.ring.map((v) => V[v]), m.x, m.y);
        }
      }
      return { faces, sides, outer };
    }
    for (const e of cut) dead[e] = 1;
  }
}

/** Cuts a polygon into triangles, the least pointed ones first. Returns places in
 *  `P`, three to a triangle. */
export function triangles(P: readonly (readonly [number, number])[]): number[] {
  type Point = readonly [number, number];
  const n = P.length;
  const left = P.map((_, i) => i);
  const out: number[] = [];
  const cross = (a: Point, b: Point, c: Point) => (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
  const same = (a: Point, b: Point) => Math.abs(a[0] - b[0]) < 1e-6 && Math.abs(a[1] - b[1]) < 1e-6;
  const square = (a: Point, b: Point) => (b[0] - a[0]) ** 2 + (b[1] - a[1]) ** 2;
  for (let guard = 0; left.length > 3 && guard < n * 3; guard++) {
    const count = left.length;
    let best = -1;
    let score = -1;
    let flat = false;
    for (let i = 0; i < count; i++) {
      const a = P[left[(i + count - 1) % count]];
      const b = P[left[i]];
      const c = P[left[(i + 1) % count]];
      const area = cross(a, b, c);
      if (area <= 1e-7) {
        if (area > -1e-7) {
          best = i;
          flat = true;
          break;
        }
        continue;
      }
      const shape = area / (square(a, b) + square(b, c) + square(c, a));
      if (shape <= score) continue;
      const free = left.every((j) => {
        const p = P[j];
        if (p === a || p === b || p === c || same(p, a) || same(p, b) || same(p, c)) return true;
        return !(cross(a, b, p) >= 0 && cross(b, c, p) >= 0 && cross(c, a, p) >= 0);
      });
      if (free) {
        best = i;
        score = shape;
      }
    }
    if (best < 0) best = 0;
    if (!flat) out.push(left[(best + count - 1) % count], left[best], left[(best + 1) % count]);
    left.splice(best, 1);
  }
  if (left.length === 3) out.push(left[0], left[1], left[2]);
  return out;
}
