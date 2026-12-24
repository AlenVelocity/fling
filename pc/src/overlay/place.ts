// How large a thrown thing is on this screen, and where it comes to lie.

import type { Rect } from "../landings/landing";

/** Kept free along the edges: the menu bar of a Mac, and a taskbar or Dock. */
export const EDGE = { side: 16, top: 40, bottom: 72 };

/** The page in pixels of the screen, and from that in CSS pixels. It can be half of
 *  one high somewhere, which `innerHeight` does not say, and a canvas that is not
 *  exactly as large as the page is not sharp. */
export function page(): { across: number; down: number; W: number; H: number } {
  const { width, height } = document.documentElement.getBoundingClientRect();
  const s = window.devicePixelRatio || 1;
  const across = Math.round(width * s);
  const down = Math.round(height * s);
  return { across, down, W: across / s, H: down / s };
}

/** Whether a CSS pixel is a whole number of pixels of the screen. */
const even = () => Number.isInteger(window.devicePixelRatio || 1);

/** The nearest place where the page shows a picture as sharp as it is and exactly
 *  there. WebKit has pictures begin and end on CSS pixels, also on a screen with
 *  finer ones, and would move the others by half a pixel. */
export function snap(at: number): number {
  const s = even() ? 1 : window.devicePixelRatio;
  return Math.round(at * s) / s;
}

/** The picture without what sticks out over its last whole CSS pixel. */
export function trimmed(canvas: HTMLCanvasElement): HTMLCanvasElement {
  const s = even() ? window.devicePixelRatio || 1 : 1;
  const width = canvas.width - (canvas.width % s);
  const height = canvas.height - (canvas.height % s);
  if (width === canvas.width && height === canvas.height) return canvas;
  const cut = document.createElement("canvas");
  cut.width = width;
  cut.height = height;
  cut.getContext("2d")?.drawImage(canvas, 0, 0);
  return cut;
}

/** Sheets are drawn for a screen of about 1500 by 1000. A small one gets them
 *  a little smaller and a large one a little larger. */
export function sheetScale(): number {
  const k = Math.sqrt((window.innerWidth * window.innerHeight) / (1512 * 982));
  return Math.min(1.35, Math.max(0.8, k));
}

/** The size of a picture of these proportions. `known` is the longest side of the
 *  small picture the phone sent: one that is smaller than those are is all there
 *  is, and is not blown up much. */
export function pictureSize(aspect: number, known: number): [width: number, height: number] {
  const W = window.innerWidth;
  const H = window.innerHeight;
  const area = Math.min(190_000, Math.max(84_000, W * H * 0.095));
  let width = Math.sqrt(area * aspect);
  let height = width / aspect;
  const most = known >= 300 ? Infinity : Math.max(180, (known / (window.devicePixelRatio || 1)) * 1.5);
  const k = Math.min(1, (W * 0.5) / width, (H * 0.56) / height, most / Math.max(width, height));
  width *= k;
  height *= k;
  // A panorama would otherwise become a sliver. What sticks out is cut off.
  return [Math.round(Math.max(120, width)), Math.round(Math.max(100, height))];
}

/** Down and along from one to the next: enough to read the top of each. */
const DOWN = 46;
const ALONG = 26;
/** The part of a sheet that says what it is. */
const TOP = 46;

/** How much of the top of any of `lying` a sheet here would cover, from 0. */
function covers(at: Rect, lying: readonly Rect[]): number {
  let sum = 0;
  for (const r of lying) {
    const wide = Math.min(at.x + at.width, r.x + r.width) - Math.max(at.x, r.x);
    const tall = Math.min(at.y + at.height, r.y + TOP) - Math.max(at.y, r.y);
    if (wide > 0 && tall > 0) sum += (wide * tall) / (r.width * TOP);
  }
  return sum;
}

/** Where a sheet of this size lies when it is thrown at `x`, `y`: there, if there
 *  is room. Things for the same spot are dealt down it like a column of cards, so
 *  the top of each shows, and beside it once the column is full. */
export function placeFor(x: number, y: number, width: number, height: number, lying: readonly Rect[]): Rect {
  const W = window.innerWidth;
  const H = window.innerHeight;
  const inside = (left: number, top: number): Rect => ({
    x: Math.max(EDGE.side, Math.min(left, W - width - EDGE.side)),
    y: Math.max(EDGE.top, Math.min(top, H - height - EDGE.bottom)),
    width,
    height,
  });
  const home = inside(x - width / 2, y - height / 2);
  let best = home;
  const near = lying.filter((r) => r.x < home.x + width && r.x + r.width > home.x && r.y < home.y + height && r.y + r.height > home.y);
  if (near.length > 0) {
    const side = home.x + width / 2 > W * 0.6 ? -1 : 1;
    let least = Infinity;
    const steps = Math.ceil(H / DOWN);
    // Along the column first; further away only when that hides something.
    for (let column = -6; column <= 6; column++) {
      for (let row = -steps; row <= steps; row++) {
        const left = home.x + row * ALONG * side + column * (width * 0.5 + 20);
        const top = home.y + row * DOWN;
        const at = inside(left, top);
        const pushed = Math.abs(at.x - left) + Math.abs(at.y - top);
        const cost = covers(at, lying) * 4000 + Math.abs(row) * 14 + (row < 0 ? 60 : 0) + Math.abs(column) * 160 + pushed * 0.8;
        if (cost < least - 0.01) {
          least = cost;
          best = at;
        }
      }
    }
  }
  return { x: snap(best.x), y: snap(best.y), width, height };
}
