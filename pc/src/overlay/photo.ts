// A picture as it lies on the screen. The overlay and the window that takes over
// from it both draw it here, so that they have the very same pixels.

import { cover, type Picture } from "../cloth/faces";

/** As large as it is, in pixels of the screen. */
export function photo(image: Picture, width: number, height: number): HTMLCanvasElement {
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;
  const brush = canvas.getContext("2d") as CanvasRenderingContext2D;
  brush.imageSmoothingQuality = "high";
  // Cloth shows through a picture with holes in it.
  brush.fillStyle = "#FFF6E2";
  brush.fillRect(0, 0, width, height);
  cover(brush, image, 0, 0, width, height);
  return canvas;
}
