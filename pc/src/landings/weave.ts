// Cloth: points in a grid, held together by threads that do not stretch. Each
// point remembers where it was, and that is its speed (Verlet). What moves a
// sheet only ever touches its middle, its tilt and its spread; every fold is the
// cloth's own answer to having too little room.

import { clamp, rng } from "./gl";

/** Smooth noise that tiles, for the air. */
const NOISE = (() => {
  const next = rng(77);
  return Float32Array.from({ length: 64 * 64 }, () => next() * 2 - 1);
})();

export function air(x: number, y: number): number {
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

/** Where a cloth is as a whole: its middle, its two directions, and how fast each
 *  of them changes. */
export interface Pose {
  c: number[];
  v: number[];
  u: number[];
  w: number[];
  du: number[];
  dw: number[];
}

/** Buckets for finding points that are close in the air. */
const BUCKETS = 4095;

interface Near {
  start: Int32Array;
  list: Int32Array;
  key: Int32Array;
  span: Int32Array;
  column: Int32Array;
  row: Int32Array;
  dx: Float64Array;
  dy: Float64Array;
  dz: Float64Array;
  spare: Float64Array;
}

export class Weave {
  /** Threads across and down, points in a row, points in all. */
  readonly nx: number;
  readonly ny: number;
  readonly S: number;
  readonly n: number;
  readonly lx: number;
  readonly ly: number;

  // Place, place before, push, place in the flat sheet, how firmly it is held
  // down, and how creased it is.
  readonly X: Float64Array;
  readonly Y: Float64Array;
  readonly Z: Float64Array;
  readonly PX: Float64Array;
  readonly PY: Float64Array;
  readonly PZ: Float64Array;
  readonly AX: Float64Array;
  readonly AY: Float64Array;
  readonly AZ: Float64Array;
  readonly U: Float64Array;
  readonly V: Float64Array;
  readonly hold: Float64Array;
  readonly crease: Float64Array;
  /** How high a point lies on a layer of the same cloth under it. */
  lifted: Float64Array | null = null;

  squash = 0.55;
  shear = 0.28;
  bend = 0.038;

  /** The grid as the graphics card gets it, with one more row all round so the
   *  smoothed edge stays where the edge is. */
  readonly tw: number;
  readonly th: number;
  private readonly packed: Float32Array;
  private flip = 0;
  private near: Near | null = null;
  private readonly su: number;
  private readonly sv: number;

  constructor(
    readonly w: number,
    readonly h: number,
    cell: number,
  ) {
    const nx = (this.nx = Math.max(2, Math.round(w / cell)));
    const ny = (this.ny = Math.max(2, Math.round(h / cell)));
    const S = (this.S = nx + 1);
    const n = (this.n = S * (ny + 1));
    this.lx = w / nx;
    this.ly = h / ny;
    const row = () => new Float64Array(n);
    this.X = row();
    this.Y = row();
    this.Z = row();
    this.PX = row();
    this.PY = row();
    this.PZ = row();
    this.AX = row();
    this.AY = row();
    this.AZ = row();
    this.U = row();
    this.V = row();
    this.hold = row();
    this.crease = row();
    let su = 0;
    let sv = 0;
    for (let j = 0, k = 0; j <= ny; j++) {
      for (let i = 0; i <= nx; i++, k++) {
        this.U[k] = (i / nx - 0.5) * w;
        this.V[k] = (j / ny - 0.5) * h;
        su += this.U[k] ** 2;
        sv += this.V[k] ** 2;
      }
    }
    this.su = su;
    this.sv = sv;
    this.tw = nx + 3;
    this.th = ny + 3;
    this.packed = new Float32Array(this.tw * this.th * 4);
  }

  /** Takes all its speed away. */
  stop() {
    this.PX.set(this.X);
    this.PY.set(this.Y);
    this.PZ.set(this.Z);
  }

  /** One small step: move, then pull every thread back to its length. */
  step(h: number, damp: number) {
    const { X, Y, Z, PX, PY, PZ, AX, AY, AZ, n } = this;
    const hh = h * h;
    for (let i = 0; i < n; i++) {
      const x = X[i];
      const y = Y[i];
      const z = Z[i];
      X[i] = x + (x - PX[i]) * damp + AX[i] * hh;
      Y[i] = y + (y - PY[i]) * damp + AY[i] * hh;
      Z[i] = z + (z - PZ[i]) * damp + AZ[i] * hh;
      PX[i] = x;
      PY[i] = y;
      PZ[i] = z;
    }
    this.solve();
  }

  /** Rows are walked side by side and not one after the other. The sum is the
   *  same, but the processor can overlap them. Every other time it goes the
   *  other way round, so that no side is favoured. */
  solve() {
    const { X, Y, Z, nx, ny, n, S, lx, ly } = this;
    const back = (this.flip ^= 1);
    const pull = 0.5;
    const push = this.squash * 0.5;
    const slant = this.shear * 0.5;
    const stiff = this.bend * 2;
    const across = Math.hypot(lx, ly);

    const link = (a: number, b: number, length: number, long: number, short: number) => {
      const dx = X[b] - X[a];
      const dy = Y[b] - Y[a];
      const dz = Z[b] - Z[a];
      const d = Math.sqrt(dx * dx + dy * dy + dz * dz) + 1e-9;
      const e = d - length;
      const f = ((e > 0 ? long : short) * e) / d;
      X[a] += dx * f;
      Y[a] += dy * f;
      Z[a] += dz * f;
      X[b] -= dx * f;
      Y[b] -= dy * f;
      Z[b] -= dz * f;
    };
    // Stiffness: every point wants to be on the line between its neighbours.
    const straighten = (k: number, p: number, q: number) => {
      const dx = (X[k] - 0.5 * (X[p] + X[q])) * stiff;
      const dy = (Y[k] - 0.5 * (Y[p] + Y[q])) * stiff;
      const dz = (Z[k] - 0.5 * (Z[p] + Z[q])) * stiff;
      X[k] -= dx;
      Y[k] -= dy;
      Z[k] -= dz;
      X[p] += dx * 0.5;
      Y[p] += dy * 0.5;
      Z[p] += dz * 0.5;
      X[q] += dx * 0.5;
      Y[q] += dy * 0.5;
      Z[q] += dz * 0.5;
    };

    if (back) {
      for (let i = 1; i < nx; i++) for (let k = i; k < n; k += S) straighten(k, k - 1, k + 1);
      for (let j = 0; j < ny; j++) for (let k = j * S, e = k + nx; k < e; k++) link(k, k + S + 1, across, slant, slant * 0.5);
      for (let i = nx - 1; i >= 0; i--) for (let k = i; k < n; k += S) link(k, k + 1, lx, pull, push);
      for (let k = ny * S - 1; k >= 0; k--) link(k, k + S, ly, pull, push);
    } else {
      for (let j = 1; j < ny; j++) for (let k = j * S, e = k + S; k < e; k++) straighten(k, k - S, k + S);
      for (let j = 0; j < ny; j++) for (let k = j * S + 1, e = k + nx; k < e; k++) link(k, k + S - 1, across, slant, slant * 0.5);
      for (let k = 0, e = ny * S; k < e; k++) link(k, k + S, ly, pull, push);
      for (let i = 0; i < nx; i++) for (let k = i; k < n; k += S) link(k, k + 1, lx, pull, push);
    }
  }

  /** Flutter dies inside the cloth and not in its flight: neighbours drag each
   *  other's speed along. */
  calm(amount: number) {
    const { X, Y, Z, PX, PY, PZ, S, n } = this;
    for (const [P, Q] of [
      [X, PX],
      [Y, PY],
      [Z, PZ],
    ]) {
      for (let k = S + 1; k < n - S - 1; k++) {
        const v = P[k] - Q[k];
        const around = 0.25 * (P[k - 1] - Q[k - 1] + P[k + 1] - Q[k + 1] + P[k - S] - Q[k - S] + P[k + S] - Q[k + S]);
        Q[k] -= (around - v) * amount;
      }
    }
  }

  /** Cloth does not pass through itself. Points that are near in the air but no
   *  neighbours in the weave push each other away, up to `r`. True when any
   *  were. */
  apart(r: number): boolean {
    const { X, Y, Z, PX, PY, PZ, S, n } = this;
    const floor = Math.floor;
    const near = (this.near ??= {
      start: new Int32Array(BUCKETS + 2),
      list: new Int32Array(n),
      key: new Int32Array(n),
      span: new Int32Array((BUCKETS + 1) * 4),
      column: Int32Array.from({ length: n }, (_, k) => k % S),
      row: Int32Array.from({ length: n }, (_, k) => (k / S) | 0),
      dx: new Float64Array(n),
      dy: new Float64Array(n),
      dz: new Float64Array(n),
      spare: new Float64Array(n),
    });
    const { start, list, key, span, column, row, dx: DX, dy: DY, dz: DZ, spare } = near;
    const lifted = (this.lifted ??= new Float64Array(n));
    const s = 1 / (2 * r);
    const r2 = r * r;
    const A = 73856093;
    const B = 19349663;
    const C = 83492791;
    start.fill(0);
    lifted.fill(0);

    // Which bucket each point is in, and which part of the weave a bucket holds.
    let sum = 0;
    for (let k = 0; k < n; k++) {
      const h = (key[k] = (Math.imul(floor(X[k] * s), A) ^ Math.imul(floor(Y[k] * s), B) ^ Math.imul(floor(Z[k] * s), C)) & BUCKETS);
      const q = h << 2;
      const i = column[k];
      const j = row[k];
      sum += X[k] + Y[k] + Z[k];
      if (start[h]++ === 0) {
        span[q] = span[q + 1] = i;
        span[q + 2] = span[q + 3] = j;
      } else {
        if (i < span[q]) span[q] = i;
        if (i > span[q + 1]) span[q + 1] = i;
        if (j < span[q + 2]) span[q + 2] = j;
        if (j > span[q + 3]) span[q + 3] = j;
      }
    }
    // One broken number would put every point in the same bucket and stop the
    // clock.
    if (!Number.isFinite(sum)) return false;
    for (let i = 1; i <= BUCKETS + 1; i++) start[i] += start[i - 1];
    for (let k = 0; k < n; k++) list[--start[key[k]]] = k;

    let hits = 0;
    for (let k = 0; k < n; k++) {
      const x0 = floor(X[k] * s - 0.5);
      const y0 = floor(Y[k] * s - 0.5);
      const z0 = floor(Z[k] * s - 0.5);
      const ki = column[k];
      const kj = row[k];
      for (let a = 0; a < 2; a++) {
        const ha = Math.imul(x0 + a, A);
        for (let b = 0; b < 2; b++) {
          const hb = ha ^ Math.imul(y0 + b, B);
          for (let c = 0; c < 2; c++) {
            const h = (hb ^ Math.imul(z0 + c, C)) & BUCKETS;
            let q = start[h];
            const end = start[h + 1];
            if (q === end) continue;
            // Only its own neighbours are in there.
            const w = h << 2;
            if (span[w + 1] - ki < 5 && ki - span[w] < 5 && span[w + 3] - kj < 5 && kj - span[w + 2] < 5) continue;
            for (; q < end; q++) {
              const o = list[q];
              if (o <= k) continue;
              const di = column[o] - ki;
              const dj = row[o] - kj;
              if (di < 5 && di > -5 && dj < 5 && dj > -5) continue;
              const dx = X[o] - X[k];
              const dy = Y[o] - Y[k];
              const dz = Z[o] - Z[k];
              const d2 = dx * dx + dy * dy + dz * dz;
              if (d2 >= r2 || d2 < 1e-6) continue;
              const d = Math.sqrt(d2);
              const f = (0.5 * (r - d)) / d;
              if (hits++ === 0) {
                DX.fill(0);
                DY.fill(0);
                DZ.fill(0);
              }
              DX[k] -= dx * f;
              DY[k] -= dy * f;
              DZ[k] -= dz * f;
              DX[o] += dx * f;
              DY[o] += dy * f;
              DZ[o] += dz * f;
              if (dz > 0) lifted[o] = r;
              else lifted[k] = r;
              // They drag on each other instead of bouncing.
              const rx = (X[o] - PX[o] - X[k] + PX[k]) * 0.25;
              const ry = (Y[o] - PY[o] - Y[k] + PY[k]) * 0.25;
              const rz = (Z[o] - PZ[o] - Z[k] + PZ[k]) * 0.45;
              PX[k] -= rx;
              PY[k] -= ry;
              PZ[k] -= rz;
              PX[o] += rx;
              PY[o] += ry;
              PZ[o] += rz;
            }
          }
        }
      }
    }
    if (!hits) return false;

    // Spread over the neighbours, so a touch bends the cloth and does not dent it.
    for (const [D, P] of [
      [DX, X],
      [DY, Y],
      [DZ, Z],
    ]) {
      for (let q = 0; q < 2; q++) {
        spare.set(D);
        for (let k = S + 1; k < n - S - 1; k++) {
          D[k] =
            0.25 * spare[k] +
            0.125 * (spare[k - 1] + spare[k + 1] + spare[k - S] + spare[k + S]) +
            0.0625 * (spare[k - S - 1] + spare[k - S + 1] + spare[k + S - 1] + spare[k + S + 1]);
        }
      }
      for (let k = 0; k < n; k++) P[k] += clamp(D[k], -5, 5);
    }
    return true;
  }

  pose(h: number): Pose {
    const { X, Y, Z, PX, PY, PZ, U, V, n } = this;
    const at = [0, 0, 0];
    const speed = [0, 0, 0];
    const u = [0, 0, 0];
    const w = [0, 0, 0];
    const du = [0, 0, 0];
    const dw = [0, 0, 0];
    for (let axis = 0; axis < 3; axis++) {
      const P = axis === 0 ? X : axis === 1 ? Y : Z;
      const Q = axis === 0 ? PX : axis === 1 ? PY : PZ;
      let a = 0;
      let b = 0;
      let c = 0;
      let d = 0;
      let e = 0;
      let f = 0;
      for (let i = 0; i < n; i++) {
        const p = P[i];
        const m = p - Q[i];
        a += p;
        b += m;
        c += p * U[i];
        d += p * V[i];
        e += m * U[i];
        f += m * V[i];
      }
      at[axis] = a / n;
      speed[axis] = b / n / h;
      u[axis] = c / this.su;
      w[axis] = d / this.sv;
      du[axis] = e / this.su / h;
      dw[axis] = f / this.sv / h;
    }
    return { c: at, v: speed, u, w, du, dw };
  }

  /** The points for the graphics card. */
  pack(): Float32Array {
    const { X, Y, Z, crease, S, nx, ny, tw, th, packed } = this;
    for (let j = 0; j <= ny; j++) {
      for (let i = 0, k = j * S, o = ((j + 1) * tw + 1) * 4; i <= nx; i++, k++, o += 4) {
        packed[o] = X[k];
        packed[o + 1] = Y[k];
        packed[o + 2] = Z[k];
        packed[o + 3] = crease[k];
      }
    }
    const beyond = (o: number, a: number, b: number) => {
      for (let c = 0; c < 4; c++) packed[o * 4 + c] = 2 * packed[a * 4 + c] - packed[b * 4 + c];
    };
    for (let j = 1; j < th - 1; j++) {
      beyond(j * tw, j * tw + 1, j * tw + 2);
      beyond(j * tw + tw - 1, j * tw + tw - 2, j * tw + tw - 3);
    }
    for (let i = 0; i < tw; i++) {
      beyond(i, i + tw, i + 2 * tw);
      beyond((th - 1) * tw + i, (th - 2) * tw + i, (th - 3) * tw + i);
    }
    return packed;
  }
}
