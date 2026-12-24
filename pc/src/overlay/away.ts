// What leaves for the phone. It comes off the screen as cloth, taken by a lower
// corner, and is pulled down over the bottom edge toward whoever holds the phone.
//
// It has a canvas of its own, which is there only while something leaves.

import { EYE, Sheet, World, type Palette } from "../cloth/cloth";
import { clamp } from "../cloth/gl";
import { widen, widened } from "../landings/gl";
import { REST, type Point, type Rect } from "../landings/landing";
import { settle, stir, type Moving } from "./loop";
import { page } from "./place";
import { wideColours } from "./still";

/** Over somebody's windows and not over Fling's yellow. */
const OVER_WINDOWS: Palette = { line: [0, 0, 0], shadow: REST.tint, shade: 0.4, field: [0.78, 0.78, 0.8] };
/** Cloth that lies on the screen is this far above it (cloth.ts). */
const FLOOR = 3;
/** Points in one sheet, at most about. */
const POINTS = 2600;

/** Something that is taken off the screen. */
export interface Taken {
  canvas: HTMLCanvasElement;
  rect: Rect;
  /** It is a piece of the screen itself, and lies over that piece exactly. */
  piece: boolean;
}

interface Pulled {
  sheet: Sheet;
  t: number;
  from: Point;
  flown: boolean;
}

export class Away implements Moving {
  private world: World | null = null;
  private canvas: HTMLCanvasElement | null = null;
  /** That draws in the colours of Display P3. */
  private wide = false;
  private pulled: Pulled[] = [];
  private lostAt: number | undefined;

  constructor(
    private readonly root: HTMLElement,
    /** Nothing is leaving any more. */
    private readonly cleared: () => void,
  ) {}

  get busy(): boolean {
    return this.pulled.length > 0;
  }

  /** Builds what it draws with, so that the first one does not have to wait. */
  warm() {
    if (this.open()) this.dropLater();
  }

  private open(): World | null {
    window.clearTimeout(this.lostAt);
    if (this.world) return this.world;
    const canvas = document.createElement("canvas");
    canvas.className = "air";
    canvas.addEventListener("webglcontextlost", () => {
      if (this.canvas === canvas) this.close();
    });
    try {
      const { W, H } = page();
      this.world = new World(canvas, W, H, OVER_WINDOWS);
      const gl = canvas.getContext("webgl2");
      this.wide = gl !== null && wideColours && widen(gl);
      this.canvas = canvas;
      // Drawing once, where nobody sees it, has the driver build everything.
      const dot = document.createElement("canvas");
      dot.width = dot.height = 8;
      const thing = { width: 80, height: 80, front: this.world.gl.texture(dot) };
      const sheet = new Sheet(thing, null);
      sheet.lay(-200, -200);
      this.world.sheets.push(sheet);
      this.world.draw(this.density);
      sheet.dead = true;
      this.world.sweep();
    } catch (error) {
      console.warn("[fling] nothing can be drawn here:", error);
      this.world = null;
    }
    return this.world;
  }

  private get density(): number {
    return Math.min(window.devicePixelRatio || 1, Math.sqrt(9.2e6 / (window.innerWidth * window.innerHeight)));
  }

  /** `door` is where the phone is, as an x on this screen. False when nothing can
   *  be drawn here. */
  take({ canvas, rect, piece }: Taken, door: number): boolean {
    const world = this.open();
    if (!world || !this.canvas) return false;
    const { width, height } = rect;
    const sheet = new Sheet({ width, height, front: world.gl.texture(this.wide ? widened(canvas) : canvas), bare: piece }, null, Math.max(11, Math.sqrt((width * height) / POINTS)));
    // Seen from in front of the middle, what lies a little above the screen would
    // look a little larger than it is.
    const [cx, cy, k] = [window.innerWidth / 2, window.innerHeight / 2, (EYE - FLOOR) / EYE];
    const flat = (x: number, y: number): Point => ({ x: cx + (x - cx) * k, y: cy + (y - cy) * k });
    sheet.scale.jump(piece ? k : k * 0.6);
    const corner = flat(rect.x + (width * (1 - sheet.scale.x / k)) / 2, rect.y + (height * (1 - sheet.scale.x / k)) / 2);
    sheet.lay(corner.x, corner.y, FLOOR);
    // A whole screen does not fit through the bottom edge as it is.
    sheet.scale.to = piece ? k * clamp(700 / Math.max(width, height), 0.45, 1) : k;

    const { cloth } = sheet;
    const right = door > rect.x + width / 2;
    const at = cloth.rows * cloth.stride + (right ? cloth.columns : 0);
    sheet.hold(at, cloth.x[at], cloth.y[at]);
    world.sheets.push(sheet);
    this.pulled.push({ sheet, t: 0, from: { x: cloth.x[at], y: cloth.y[at] }, flown: false });
    this.door = door;

    if (!this.canvas.isConnected) {
      world.draw(this.density);
      this.root.append(this.canvas);
      this.canvas.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 90, easing: "ease-out" });
    }
    stir(this);
    return true;
  }

  private door = 0;

  frame(dt: number): boolean {
    const { world } = this;
    if (!world) return false;
    const H = window.innerHeight;
    for (const p of this.pulled) {
      p.t += dt;
      if (p.flown) continue;
      // A short tug to get it off, then down, faster and faster.
      const k = Math.max(0, p.t - 0.1) / 0.58;
      const down = H + 60 - p.from.y;
      const tug = -22 * Math.sin(Math.PI * clamp(p.t / 0.26));
      const x = p.from.x + (this.door - p.from.x) * 0.55 * Math.min(1, k) ** 1.6;
      p.sheet.carry(x, p.from.y + tug + down * k ** 2.1);
      if (k < 1) continue;
      p.flown = true;
      p.sheet.fly((this.door - p.from.x) * 0.9, Math.max(1500, (down * 2.1) / 0.58));
    }
    world.step(dt);
    this.pulled = this.pulled.filter((p) => p.sheet.state !== "gone");
    if (this.pulled.length > 0) {
      world.draw(this.density);
      return true;
    }
    this.canvas?.remove();
    this.dropLater();
    this.cleared();
    return false;
  }

  private dropLater() {
    window.clearTimeout(this.lostAt);
    if (!this.busy) this.lostAt = window.setTimeout(() => this.close(), 12_000);
  }

  private close() {
    window.clearTimeout(this.lostAt);
    settle(this);
    const { world, canvas } = this;
    const wasBusy = this.busy;
    this.world = this.canvas = null;
    this.pulled = [];
    canvas?.remove();
    world?.gl.lose();
    if (wasBusy) this.cleared();
  }
}
