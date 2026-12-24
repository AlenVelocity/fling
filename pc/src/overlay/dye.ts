// The colour of a sheet whose bytes are still on their way.
//
// The sheet is there, pale, and the dye rises in it from the bottom as they come
// in. The same canvas is what a landing throws and what lies on the screen, so
// there is only ever one picture of a thing.

import { CREAM } from "../cloth/faces";

/** How much of the colour an undyed sheet has. */
const PALE = 0.2;
/** The dye goes on by itself this fast at most, in heights of the sheet a
 *  second, so that it never jumps. */
const PACE = 1.7;

const copy = (width: number, height: number) => {
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;
  return { canvas, brush: canvas.getContext("2d") as CanvasRenderingContext2D };
};

export class Dye {
  readonly canvas: HTMLCanvasElement;
  private readonly brush: CanvasRenderingContext2D;
  private pale: HTMLCanvasElement;
  /** A better picture of the same thing, coming in over the first one. */
  private better: { canvas: HTMLCanvasElement; shown: number } | null = null;
  private level: number;
  private goal: number;
  private time = 0;

  constructor(
    private full: HTMLCanvasElement,
    /** 0 undyed, 1 finished. */
    level: number,
    private readonly density: number,
  ) {
    const { canvas, brush } = copy(full.width, full.height);
    this.canvas = canvas;
    this.brush = brush;
    this.pale = this.fade(full);
    this.level = this.goal = level;
    this.paint();
  }

  private fade(full: HTMLCanvasElement): HTMLCanvasElement {
    const { canvas, brush } = copy(full.width, full.height);
    brush.fillStyle = CREAM;
    brush.fillRect(0, 0, canvas.width, canvas.height);
    brush.globalAlpha = PALE;
    brush.drawImage(full, 0, 0);
    return canvas;
  }

  /** It has its full colour, and nothing is on its way. */
  get done(): boolean {
    return this.level >= 1 && this.better === null;
  }

  rise(to: number) {
    this.goal = Math.max(this.goal, Math.min(1, to));
  }

  sharpen(canvas: HTMLCanvasElement) {
    this.better = { canvas, shown: 0 };
  }

  /** Moves on. True when the picture has changed. */
  step(dt: number): boolean {
    const before = this.level;
    if (this.level < this.goal) {
      // Most of the way at once, and the rest slower and slower.
      const pace = Math.min(PACE, 0.12 + (this.goal - this.level) * 5);
      this.level = Math.min(this.goal, this.level + pace * dt);
    }
    if (this.better) this.better.shown = Math.min(1, this.better.shown + dt / 0.22);
    if (this.level === before && !this.better && (this.level <= 0 || this.level >= 1)) return false;
    this.time += dt;
    this.paint();
    if (this.better && this.better.shown >= 1) {
      this.full = this.better.canvas;
      this.pale = this.fade(this.full);
      this.better = null;
    }
    return true;
  }

  private paint() {
    const { brush, canvas, full, pale, better, level } = this;
    const { width, height } = canvas;
    const whole = () => {
      brush.drawImage(full, 0, 0);
      if (!better) return;
      brush.globalAlpha = better.shown;
      brush.drawImage(better.canvas, 0, 0);
      brush.globalAlpha = 1;
    };
    if (level >= 1) return whole();
    brush.drawImage(pale, 0, 0);
    if (level <= 0) return;

    // It soaks up unevenly, and a little darker where it is still wet.
    const s = this.density;
    const calm = Math.min(1, level * 8, (1 - level) * 8);
    const edge = (x: number) =>
      height * (1 - level) +
      calm * s * (5 * Math.sin(x / (47 * s) + this.time * 1.3) + 3 * Math.sin(x / (19 * s) - this.time * 1.9 + 2) + 2 * Math.sin(x / (8.3 * s) + 5));
    const line = () => {
      brush.beginPath();
      brush.moveTo(-20 * s, edge(-20 * s));
      for (let x = -20 * s; x <= width + 20 * s; x += 4 * s) brush.lineTo(x, edge(x));
    };
    brush.save();
    line();
    brush.lineTo(width + 20 * s, height + 20 * s);
    brush.lineTo(-20 * s, height + 20 * s);
    brush.closePath();
    brush.clip();
    whole();
    brush.globalCompositeOperation = "multiply";
    line();
    for (const [wide, dark] of [
      [30, 0.05],
      [16, 0.07],
      [6, 0.1],
    ]) {
      brush.lineWidth = wide * s;
      brush.strokeStyle = `rgb(40 22 0 / ${(dark * calm).toFixed(3)})`;
      brush.stroke();
    }
    brush.restore();
  }
}
