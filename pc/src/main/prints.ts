// The faces of the things that landed.
//
// A photo from a phone is 12 megapixels, and unpacking nine of those would
// hold up the window. So each is unpacked once, one at a time, while nobody
// is waiting for it, and only a copy the size of its sheet is kept.

import { fileUrl } from "../bridge";
import { dyeOf, type Face, face, type Picture, sizeOf } from "../cloth/faces";

export interface Peek {
  path: string;
  name: string;
  kind: "image" | "file";
}

/** What the Rust side lists. See recent.rs. */
export interface RecentFile {
  path: string;
  name: string;
  size: string;
  kind: "image" | "file" | "folder";
  modified: number;
  peek: Peek[];
}

/** The longest side a picture is kept at. */
const PRINT = 720;
const PEEK = 320;
/** Bitmap pixels for each CSS pixel of a face, which stand at two thirds of it. */
const DENSITY = 2;

const made = new Map<string, Face>();
let busy: Promise<unknown> = Promise.resolve();

/** The same path can be another file later. */
export const keyOf = (file: RecentFile) => `${file.path}\n${file.modified}\n${file.size}`;

/** Pockets, and cloth as black as the night, are drawn for the light or the dark. */
const drawnAs = (file: RecentFile, dark: boolean) =>
  dark && (file.kind === "folder" || (file.kind === "file" && dyeOf(file.name) === "ink")) ? `${keyOf(file)}\ndark` : keyOf(file);

/** The face, if there is nothing left to wait for. */
export function ready(file: RecentFile, dark: boolean): Face | null {
  return made.get(drawnAs(file, dark)) ?? null;
}

/** Makes the faces that are missing and forgets those that are not needed. */
export function prepare(files: RecentFile[], dark: boolean): Promise<unknown> {
  const wanted = new Set(files.map((file) => drawnAs(file, dark)));
  for (const key of made.keys()) if (!wanted.has(key)) made.delete(key);
  for (const file of files) {
    busy = busy.then(async () => {
      const key = drawnAs(file, dark);
      if (!made.has(key)) made.set(key, await draw(file, dark));
    });
  }
  return busy;
}

async function draw(file: RecentFile, dark: boolean): Promise<Face> {
  const { name, size } = file;
  const options = { density: DENSITY, dark, small: true };
  if (file.kind === "folder") {
    const peek: Picture[] = [];
    for (const thing of file.peek) {
      const picture = thing.kind === "image" ? await load(thing.path, PEEK) : null;
      peek.push(picture ?? face({ kind: "file", name: thing.name }, { density: 1 }).canvas);
    }
    // The one in front is drawn last, and that should be the first of them.
    return face({ kind: "folder", name, note: size, peek: peek.reverse() }, options);
  }
  const picture = file.kind === "image" ? await load(file.path, PRINT) : null;
  // A picture this browser cannot draw is a file like any other.
  return picture ? face({ kind: "image", image: picture }, options) : face({ kind: "file", name, size }, options);
}

async function load(path: string, longest: number): Promise<HTMLCanvasElement | null> {
  const picture = new Image();
  // Without this it could be looked at but not read, and cloth reads it.
  picture.crossOrigin = "anonymous";
  picture.src = await fileUrl(path);
  try {
    await picture.decode();
  } catch {
    return null;
  }
  const [width, height] = sizeOf(picture);
  if (!width || !height) return null;
  const scale = Math.min(1, longest / Math.max(width, height));
  const canvas = document.createElement("canvas");
  canvas.width = Math.max(1, Math.round(width * scale));
  canvas.height = Math.max(1, Math.round(height * scale));
  const brush = canvas.getContext("2d")!;
  brush.imageSmoothingQuality = "high";
  brush.drawImage(picture, 0, 0, canvas.width, canvas.height);
  return canvas;
}
