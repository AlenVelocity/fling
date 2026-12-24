// The mark one slam leaves in the live desktop, for when there is no still of it to
// shake. The ground is pressed in around the thing and breaks into plates, a ring
// runs out, chips and dust fly, and then all of it closes up again.

import { clamp, lerp, rng, smooth, type Gl, type Program, type Values } from "./gl";
import { triangles } from "./glass-cracks";
import { CHIP, CHIPS, CRACK, PLATE, PRESS, PUFF, PUFFS } from "./slam-dent-shaders";

/** Seconds until the middle has closed up again, for a gentle and for a hard hit. */
const LASTS = [0.5, 1.12];
/** Below this force the ground gives a little, but does not break. */
const BREAKS_AT = 0.2;
/** Pixels a second, for the cracks. */
const SPEED = 4200;

export class DentKit {
  readonly press: Program;
  readonly plate: Program;
  readonly crack: Program;
  readonly chip: Program;
  readonly puff: Program;
  /** What has been drawn with them at least once. */
  readonly used = new Set<"ground" | "air">();
  constructor(g: Gl) {
    this.press = g.program(PRESS.vertex, PRESS.fragment);
    this.plate = g.program(PLATE.vertex, PLATE.fragment);
    this.crack = g.program(CRACK.vertex, CRACK.fragment);
    this.chip = g.program(CHIP.vertex, CHIP.fragment);
    this.puff = g.program(PUFF.vertex, PUFF.fragment);
  }
}

interface Shape {
  vao: WebGLVertexArrayObject;
  buffer: WebGLBuffer;
  count: number;
}

/** What hit the ground: its middle, half its size, and how hard. */
export interface Blunt {
  x: number;
  y: number;
  hw: number;
  hh: number;
  force: number;
  seed: number;
}

/** A place on a crack: how far from the thing, and when the crack gets there. */
interface Point {
  x: number;
  y: number;
  d: number;
  t: number;
}

interface Ray {
  points: Point[];
  length: number;
  /** The way it runs. */
  turn: number;
}

/** The place `s` pixels along the edge of a box, clockwise from its top left. */
function along(s: number, hw: number, hh: number): [number, number] {
  if (s < 2 * hw) return [s - hw, -hh];
  if ((s -= 2 * hw) < 2 * hh) return [hw, s - hh];
  if ((s -= 2 * hh) < 2 * hw) return [hw - s, hh];
  return [-hw, hh - (s - 2 * hw)];
}

/** Where a crack is this far from the thing, or nothing if it is shorter. */
function at({ points, length }: Ray, d: number): Point | null {
  if (d > length) return null;
  const i = Math.max(1, points.findIndex((p) => p.d >= d));
  const [p, q] = [points[i - 1], points[i]];
  const k = clamp((d - p.d) / (q.d - p.d || 1));
  return { x: lerp(p.x, q.x, k), y: lerp(p.y, q.y, k), d, t: lerp(p.t, q.t, k) };
}

/** The same for both plates that share a crack. */
const spot = (seed: number, ray: number, level: number) => rng(seed * 31 + ray * 977 + Math.round(level) * 13)();

export class Dent {
  /** Seconds since the hit. Below 0 it is still to come. */
  q = -1;
  private hit = false;
  private readonly plates: Shape | null = null;
  private readonly cracks: Shape | null = null;
  private readonly lasts: number;

  constructor(
    private readonly g: Gl,
    private readonly kit: DentKit,
    private readonly by: Blunt,
  ) {
    this.lasts = lerp(LASTS[0], LASTS[1], by.force);
    if (by.force > BREAKS_AT) [this.plates, this.cracks] = this.shatter();
  }

  /** The thing is down. */
  strike() {
    this.hit = true;
    this.q = 0;
  }

  step(dt: number) {
    if (this.hit) this.q += dt;
  }

  get over(): boolean {
    return this.q > this.lasts + 0.26;
  }

  /** The ground breaks along the edge of the thing, not in one point like glass.
   *  Cracks leave from all around it, others cross from one to the next, and what
   *  they cut out are the plates. */
  private shatter(): [Shape, Shape] {
    const { by, lasts } = this;
    const { x, y, hw, hh, force } = by;
    const rnd = rng(by.seed * 6151 + 7);
    const spread = (much: number) => (rnd() - 0.5) * 2 * much;
    const plates: number[] = [];
    const lines: number[] = [];

    const reach = lerp(70, 330, force ** 1.2);
    /** It closes up from the outside to the middle. */
    const shut = (d: number) => lasts - 0.36 * smooth(0, reach, d);
    const line = (p: Point, q: Point, wp: number, wq: number) => {
      for (const c of [0, 1, 2, 2, 1, 3]) lines.push(p.x, p.y, q.x, q.y, p.t, q.t, shut(p.d) - 0.1, shut(q.d) - 0.1, c, wp, wq);
    };

    // ----- away from it
    const around = 4 * (hw + hh);
    const many = clamp(Math.round(around / lerp(150, 100, force)), 9, 26);
    const thick = lerp(1.7, 3, force);
    const inner = Math.min(hw, hh);
    const rays: Ray[] = [];
    for (let i = 0; i < many; i++) {
      const [ex, ey] = along(((i + 0.5 + spread(0.38)) / many) * around, hw, hh);
      // Away from the long middle of the thing, so that they fan out at its ends.
      const wx = ex - clamp(ex, inner - hw, hw - inner);
      const wy = ey - clamp(ey, inner - hh, hh - inner);
      const long = Math.hypot(wx, wy) || 1;
      const turn = Math.atan2(wy / long, wx / long) + spread(0.26);
      const length = reach * (rnd() < lerp(0.3, 0.55, force) ? lerp(0.85, 1.25, rnd()) : lerp(0.3, 0.75, rnd()));
      const points: Point[] = [];
      let aside = 0;
      for (let d = -16; ; ) {
        points.push({ x: x + ex + Math.cos(turn) * d - Math.sin(turn) * aside, y: y + ey + Math.sin(turn) * d + Math.cos(turn) * aside, d: Math.max(d, 0), t: 0.006 + Math.max(d, 0) / SPEED });
        if (d >= length) break;
        const step = Math.min(lerp(9, 24, rnd()), length - d + 0.01);
        d += step;
        aside = clamp(aside * 0.93 + spread(0.42) * step, -20, 20);
      }
      rays.push({ points, length, turn });
      const wide = (p: Point) => thick * (1 - clamp(p.d / length)) ** 0.75 * lerp(0.75, 1.15, rnd());
      points.forEach((p, k) => {
        const q = points[k + 1];
        if (q) line(p, q, wide(p), wide(q));
        if (k < 2 || !q || rnd() > 0.2) return;
        // A fork, which soon ends.
        let from = p;
        let head = turn + (rnd() < 0.5 ? -1 : 1) * lerp(0.5, 0.95, rnd());
        const steps = 2 + Math.floor(rnd() * 3);
        for (let n = 0; n < steps; n++) {
          const step = lerp(7, 17, rnd());
          head += spread(0.3);
          const to = { x: from.x + Math.cos(head) * step, y: from.y + Math.sin(head) * step, d: from.d + step * 0.7, t: from.t + step / SPEED };
          const w = wide(p) * 0.62;
          line(from, to, w * (1 - n / steps), w * (1 - (n + 1) / steps));
          from = to;
        }
      });
    }

    // ----- and across, in broken rings
    const levels = [lerp(20, 38, force), lerp(54, 98, force), lerp(122, 232, force)];
    rays.forEach((A, i) => {
      const B = rays[(i + 1) % many];
      let before: Point[] = [A.points[0], B.points[0]];
      for (const level of levels) {
        const a = at(A, level * lerp(0.63, 1.34, spot(by.seed, i, level)));
        const b = at(B, level * lerp(0.63, 1.34, spot(by.seed, (i + 1) % many, level)));
        if (!a || !b) break;
        if (rnd() < 0.16) continue;
        const parts = Math.max(2, Math.round(Math.hypot(b.x - a.x, b.y - a.y) / 26));
        const ring: Point[] = [a];
        const out = Math.cos((A.turn + B.turn) / 2);
        const up = Math.sin((A.turn + B.turn) / 2);
        const flip = Math.abs(A.turn - B.turn) > Math.PI ? -1 : 1;
        const bow = lerp(-0.03, 0.12, rnd()) * Math.hypot(b.x - a.x, b.y - a.y) * flip;
        for (let k = 1; k < parts; k++) {
          const f = k / parts;
          const push = bow * Math.sin(f * Math.PI) + spread(3.4);
          ring.push({ x: lerp(a.x, b.x, f) + out * push, y: lerp(a.y, b.y, f) + up * push, d: lerp(a.d, b.d, f), t: Math.max(a.t, b.t) + 0.02 + 0.03 * Math.min(f, 1 - f) });
        }
        ring.push(b);
        const w = thick * 0.72 * (1 - smooth(0, reach * 1.1, level));
        for (let k = 0; k < parts; k++) line(ring[k], ring[k + 1], w * lerp(0.6, 1.1, rnd()), w * lerp(0.6, 1.1, rnd()));

        const [c, e] = [before[0], before[before.length - 1]];
        const side = (r: Ray, from: number, to: number) => r.points.filter((p) => p.d > from + 0.5 && p.d < to - 0.5);
        const inside = [...before, ...side(B, e.d, b.d)];
        const outside = [...ring.slice().reverse(), ...side(A, c.d, a.d).reverse()];
        const add = (outline: Point[]) => plates.push(...this.plate(outline, (Math.min(c.d, e.d) + level) / 2, [out * flip, up * flip], shut(level), rnd));
        if (rnd() < 0.36) {
          // It breaks once more, from corner to corner.
          const m = { x: lerp(c.x, b.x, 0.5) + spread(6), y: lerp(c.y, b.y, 0.5) + spread(6), d: (c.d + b.d) / 2, t: b.t + 0.03 };
          line(c, m, w * 0.4, w * 0.8);
          line(m, b, w * 0.8, w * 0.5);
          add([...inside, b, m]);
          add([m, ...outside, c]);
        } else add([...inside, ...outside]);
        before = ring;
      }
    });
    return [this.shape(plates, [4, 3]), this.shape(lines, [4, 4, 3])];
  }

  private plate(outline: Point[], d: number, [ox, oy]: [number, number], shuts: number, rnd: () => number): number[] {
    const { force } = this.by;
    const much = Math.exp(-d / lerp(45, 150, force));
    const tip = much * lerp(0.16, 0.5, force) * lerp(0.3, 1.4, rnd());
    const aside = much * lerp(0.14, 0.42, force);
    const slope = [ox * tip + (rnd() - 0.5) * 2 * aside, oy * tip + (rnd() - 0.5) * 2 * aside];
    // Not before the cracks around it are there.
    const begins = Math.max(...outline.map((p) => p.t)) - 0.012;
    // Positive the way round that `triangles` wants it.
    const size = outline.reduce((sum, p, i) => sum + p.x * outline[(i + 1) % outline.length].y - outline[(i + 1) % outline.length].x * p.y, 0);
    const P = (size > 0 ? outline : outline.slice().reverse()).map((p) => [p.x, p.y] as const);
    return triangles(P).flatMap((i) => [P[i][0], P[i][1], slope[0], slope[1], begins, shuts, much]);
  }

  private shape(numbers: number[], parts: number[]): Shape {
    const { gl } = this.g;
    const each = parts.reduce((sum, n) => sum + n, 0);
    const vao = gl.createVertexArray();
    const buffer = gl.createBuffer();
    gl.bindVertexArray(vao);
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(numbers), gl.STATIC_DRAW);
    let at = 0;
    parts.forEach((n, i) => {
      gl.enableVertexAttribArray(i);
      gl.vertexAttribPointer(i, n, gl.FLOAT, false, each * 4, at);
      at += n * 4;
    });
    gl.bindVertexArray(null);
    return { vao, buffer, count: numbers.length / each };
  }

  private get values(): Values {
    const { x, y, hw, hh, force, seed } = this.by;
    return { uThing: [x, y, hw, hh], uQ: Math.max(this.q, 0), uForce: force, uSeed: seed % 97 };
  }

  /** Draws it once it has been hit. The very first one is also drawn before that,
   *  where nobody sees it: the driver finishes a program when it is first drawn
   *  with, and the frame of the hit would have to wait for it. */
  private show(what: "ground" | "air", draw: () => void) {
    const { gl } = this.g;
    const { used } = this.kit;
    if (this.q > 0) draw();
    else if (!used.has(what)) {
      gl.enable(gl.SCISSOR_TEST);
      gl.scissor(0, 0, 1, 1);
      draw();
      gl.disable(gl.SCISSOR_TEST);
    }
    used.add(what);
  }

  /** What is on the ground. Nothing of it may cover what lies there, which has a
   *  depth of 0 by now. */
  ground() {
    this.show("ground", () => this.drawGround());
  }

  /** What flies about, over the thing as well. */
  air(proj: Float32Array) {
    this.show("air", () => this.drawAir(proj));
  }

  private drawGround() {
    const { g, kit, plates, cracks, values, lasts } = this;
    const { gl } = g;
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LESS);
    gl.depthMask(false);
    kit.press.use({ ...values, uWide: 90 + 520 * this.by.force, uBack: lasts });
    g.strip();
    if (plates) {
      gl.bindVertexArray(plates.vao);
      kit.plate.use(values);
      gl.drawArrays(gl.TRIANGLES, 0, plates.count);
    }
    if (cracks) {
      gl.bindVertexArray(cracks.vao);
      kit.crack.use(values);
      gl.depthMask(true);
      gl.colorMask(false, false, false, false);
      gl.drawArrays(gl.TRIANGLES, 0, cracks.count);
      gl.colorMask(true, true, true, true);
      gl.depthMask(false);
      gl.depthFunc(gl.EQUAL);
      gl.drawArrays(gl.TRIANGLES, 0, cracks.count);
      gl.depthFunc(gl.LESS);
    }
    gl.depthMask(true);
    gl.disable(gl.DEPTH_TEST);
  }

  private drawAir(proj: Float32Array) {
    const { g, kit, values } = this;
    const share = smooth(0, 0.6, this.by.force);
    kit.puff.use(values);
    g.instances(4, Math.round(PUFFS * lerp(0.4, 1, share)));
    const chips = Math.round(CHIPS * share);
    if (chips === 0) return;
    for (const shadow of [true, false]) {
      kit.chip.use({ ...values, uProj: proj, uShadow: shadow });
      g.instances(4, chips);
    }
  }

  free() {
    const { gl } = this.g;
    for (const s of [this.plates, this.cracks]) {
      if (!s) continue;
      gl.deleteVertexArray(s.vao);
      gl.deleteBuffer(s.buffer);
    }
  }
}
