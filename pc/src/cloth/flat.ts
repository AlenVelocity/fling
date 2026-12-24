// The pocket on a computer that has no WebGL2 for a page: a virtual machine, a
// remote desktop, a graphics driver the web view does not trust. The cloth moves as
// it always does, and every piece of it is drawn flat. Nobody may be left without a
// code to type because of a missing shadow.

import { Cloths, type Palette, type Pocket, type Sheet, World } from "./cloth";
import type { Texture } from "./gl";

const css = (colour: readonly number[]) => `rgb(${colour.map((c) => Math.round(c * 255)).join(" ")})`;

export class FlatWorld extends Cloths {
  private readonly brush: CanvasRenderingContext2D;
  private readonly sources = new Map<Texture, HTMLCanvasElement>();

  constructor(canvas: HTMLCanvasElement, width: number, height: number, palette: Palette) {
    super(canvas, width, height, palette);
    this.brush = canvas.getContext("2d")!;
  }

  texture(source: HTMLCanvasElement): Texture {
    const texture = { tex: {}, width: source.width, height: source.height };
    this.sources.set(texture, source);
    return texture;
  }

  forget(texture: Texture) {
    this.sources.delete(texture);
  }

  draw(density: number) {
    const { canvas, brush, width, height } = this;
    const [across, down] = [Math.round(width * density), Math.round(height * density)];
    if (canvas.width !== across) canvas.width = across;
    if (canvas.height !== down) canvas.height = down;
    brush.setTransform(density, 0, 0, density, 0, 0);
    brush.clearRect(0, 0, width, height);
    for (const sheet of this.seen()) this.sheet(sheet, density);
    if (this.pocket) this.front(this.pocket);
  }

  private sheet({ cloth: c, thing, dim, hushed }: Sheet, density: number) {
    const source = this.sources.get(thing.front);
    if (!source) return;
    const { brush } = this;
    const { width, height } = thing;
    const [right, under] = [c.columns, c.rows * c.stride];
    brush.save();
    brush.globalAlpha = 1 - dim.x;
    // Three of its corners say where it is and how it leans.
    brush.transform((c.x[right] - c.x[0]) / width, (c.y[right] - c.y[0]) / width, (c.x[under] - c.x[0]) / height, (c.y[under] - c.y[0]) / height, c.x[0], c.y[0]);
    brush.shadowColor = `rgb(${this.palette.shadow.map((s) => Math.round(s * 255)).join(" ")} / ${this.palette.shade * 0.8})`;
    brush.shadowBlur = 14 * density;
    brush.shadowOffsetY = 5 * density;
    brush.drawImage(source, 0, 0, width, height);
    if (thing.plain && hushed > 0) {
      brush.shadowColor = "transparent";
      brush.globalAlpha *= hushed;
      brush.fillStyle = css(thing.plain.colour);
      brush.fillRect(0, thing.plain.from * height, width, (1 - thing.plain.from) * height);
    }
    brush.restore();
  }

  private front({ lip, front, seam }: Pocket) {
    const { brush, width, height } = this;
    const along = (down: number) => {
      brush.beginPath();
      lip.sag.forEach((sag, i) => brush.lineTo(lip.left + i * lip.gap, lip.y + sag + down));
    };
    along(0);
    brush.lineTo(width + 60, height + 60);
    brush.lineTo(-60, height + 60);
    brush.closePath();
    brush.fillStyle = css(front);
    brush.fill();
    along(12);
    brush.setLineDash([7, 4]);
    brush.lineWidth = 1.7;
    brush.strokeStyle = css(seam);
    brush.stroke();
    brush.setLineDash([]);
  }
}

/** The best this computer can do. */
export function worldOn(canvas: HTMLCanvasElement, width: number, height: number, palette: Palette): Cloths {
  try {
    return new World(canvas, width, height, palette);
  } catch (error) {
    console.warn("[fling] drawn flat:", error);
    // One that was promised to WebGL cannot be drawn on in any other way.
    const other = canvas.cloneNode() as HTMLCanvasElement;
    canvas.replaceWith(other);
    return new FlatWorld(other, width, height, palette);
  }
}
