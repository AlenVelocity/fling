// What a thing looks like as a flat piece of cloth. Every landing throws this
// picture, it is what lies there afterwards, and it is what hangs in Fling's
// own window.
//
// A photo is itself. A file is a dyed sheet with its ending written as large
// as it goes. Words are printed on cream. A folder is a pocket that what is in
// it peeks out of.

export interface Face {
  canvas: HTMLCanvasElement;
  /** In CSS pixels. The canvas has `density` times as many. */
  width: number;
  height: number;
  /** For Fling's window: the colour of its cloth, and how far down its letters
   *  begin, from 0 to 1. */
  plain?: { colour: readonly [number, number, number]; from: number };
}

export type Picture = HTMLImageElement | HTMLCanvasElement | ImageBitmap;

export type FaceInfo =
  | { kind: "text"; text: string }
  | { kind: "url"; url: string }
  | { kind: "image"; image: Picture }
  | { kind: "file"; name: string; size?: string }
  /** `note` is how much is in it: "214 photos, 900 MB". */
  | { kind: "folder"; name: string; note: string; peek?: Picture[] }
  /** Thrown when somebody tries a landing. `as` is how it lands. */
  | { kind: "sample"; as: string };

export interface FaceOptions {
  /** Bitmap pixels for each CSS pixel. Cloth is looked at from close by and at
   *  an angle, so more than the screen has is not wasted. */
  density?: number;
  /** For Fling's window in the dark, where pockets are yellow and ink cloth is
   *  brown, or its edges would be lost. */
  dark?: boolean;
  /** For Fling's window: a photo has a border there, and no thing says how large
   *  it is. */
  small?: boolean;
}

export const INK = "#1A1209";
export const YELLOW = "#FFD21F";
export const CREAM = "#FFF6E2";

export type Dye = "tomato" | "cobalt" | "ink" | "cream" | "moss" | "pink";

/** The cloth, and what is printed on it. */
export const DYES: Record<Dye, readonly [cloth: string, print: string]> = {
  tomato: ["#CC3516", "#FFF3DC"],
  cobalt: ["#2C46C8", "#FFF3DC"],
  ink: [INK, YELLOW],
  cream: [CREAM, INK],
  moss: ["#12684A", "#FFE9A8"],
  pink: ["#FF5C93", INK],
};

const ENDINGS: Record<Exclude<Dye, "cream">, string> = {
  tomato: "pdf ppt pptx key odp ps ai indd",
  cobalt: "doc docx odt rtf txt md pages epub mobi tex log",
  moss: "xls xlsx csv tsv numbers ods json xml yaml sql db",
  pink: "mp3 m4a wav flac ogg opus aac mid mp4 mov mkv webm avi m4v srt",
  ink: "zip rar 7z gz tar xz apk aab exe msi dmg pkg iso deb jar bin",
};
const DYE_OF = new Map<string, Dye>();
for (const dye of Object.keys(ENDINGS) as (keyof typeof ENDINGS)[]) for (const ending of ENDINGS[dye].split(" ")) DYE_OF.set(ending, dye);

export function dyeOf(name: string): Dye {
  return DYE_OF.get(ending(name).toLowerCase()) ?? "cream";
}

/** The ending of a name if it is one, without the dot. */
export function ending(name: string): string {
  const found = /\.([\p{L}\p{N}]{1,8})$/u.exec(name)?.[1] ?? "";
  return /^\d+$/.test(found) ? "" : found;
}

function withoutEnding(name: string): string {
  const end = ending(name);
  return end && name.length > end.length + 1 ? name.slice(0, -end.length - 1) : name;
}

// ----- drawing -----------------------------------------------------------------

export const parts = (hex: string) => [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16) / 255) as [number, number, number];

const FAMILY = '"Gabarito Variable", "Gabarito", "Segoe UI Variable Text", "Segoe UI", system-ui, sans-serif';

/** Nothing can be drawn with letters that are not there yet. */
export async function lettersReady(): Promise<void> {
  await Promise.all([500, 700, 800].map((weight) => document.fonts.load(`${weight} 20px "Gabarito Variable"`).catch(() => [])));
}

export type Brush = CanvasRenderingContext2D;

export function sheet(width: number, height: number, density: number): { face: Face; brush: Brush } {
  const canvas = document.createElement("canvas");
  canvas.width = Math.round(width * density);
  canvas.height = Math.round(height * density);
  const brush = canvas.getContext("2d")!;
  brush.scale(canvas.width / width, canvas.height / height);
  brush.imageSmoothingQuality = "high";
  return { face: { canvas, width, height }, brush };
}

/** Sets the letters. `track` is the space between them as a part of their size. */
export function letters(brush: Brush, weight: number, size: number, track = 0) {
  brush.font = `${weight} ${size}px ${FAMILY}`;
  brush.letterSpacing = `${(track * size).toFixed(2)}px`;
}

/** The largest size, up to `most`, at which `text` is no wider than `width`. */
export function fit(brush: Brush, text: string, width: number, most: number, weight = 800, track = -0.03): number {
  let size = most;
  letters(brush, weight, size, track);
  while (size > 8 && brush.measureText(text).width > width) letters(brush, weight, --size, track);
  return size;
}

const PIECES = typeof Intl.Segmenter === "function" ? new Intl.Segmenter() : null;
const characters = (text: string) => (PIECES ? Array.from(PIECES.segment(text), (s) => s.segment) : Array.from(text));

/** Breaks lines between words, and words that are too long anywhere. */
export function wrap(brush: Brush, text: string, width: number, words = /(?<=[\s\-_/])/u): string[] {
  const lines: string[] = [];
  const fits = (line: string) => brush.measureText(line.trimEnd()).width <= width;
  for (const paragraph of text.split(/\r?\n/)) {
    let line = "";
    for (const word of paragraph.split(words)) {
      if (fits(line + word)) {
        line += word;
        continue;
      }
      if (line) lines.push(line.trimEnd());
      line = "";
      if (fits(word)) line = word;
      else {
        for (const one of characters(word)) {
          if (line && !fits(line + one)) {
            lines.push(line);
            line = "";
          }
          line += one;
        }
      }
    }
    lines.push(line.trimEnd());
  }
  return lines;
}

/** At most `count` lines, the last one ending in dots if there were more. */
export function cut(brush: Brush, lines: string[], count: number, width: number): string[] {
  if (lines.length <= count) return lines;
  const kept = lines.slice(0, count);
  const last = characters(kept[count - 1]);
  while (last.length && brush.measureText(`${last.join("")}…`).width > width) last.pop();
  kept[count - 1] = `${last.join("").trimEnd()}…`;
  return kept;
}

export function sizeOf(picture: Picture): [width: number, height: number] {
  return picture instanceof HTMLImageElement ? [picture.naturalWidth, picture.naturalHeight] : [picture.width, picture.height];
}

/** Fills a box with a picture and lets what does not fit stick out. */
export function cover(brush: Brush, picture: Picture, x: number, y: number, width: number, height: number) {
  const [w, h] = sizeOf(picture);
  if (!w || !h) return;
  const k = Math.max(width / w, height / h);
  brush.drawImage(picture, (w - width / k) / 2, (h - height / k) / 2, width / k, height / k, x, y, width, height);
}

// ----- the faces ---------------------------------------------------------------

export function face(info: FaceInfo, options: FaceOptions = {}): Face {
  const density = options.density ?? 2;
  switch (info.kind) {
    case "image":
      return options.small ? print(info.image, density) : photo(info.image, density);
    case "text":
      return words(info.text, density);
    case "url":
      return link(info.url, density);
    case "file":
      return options.small ? smallFile(info.name, density, options.dark ?? false) : file(info.name, info.size ?? "", density, options.dark ?? false);
    case "folder":
      return pocket(info.name, options.small ? "" : info.note, info.peek ?? [], density, options.dark ?? false);
    case "sample":
      return sample(info.as, density);
  }
}

/** How large a picture of these proportions hangs. */
export function photoSize(aspect: number): [width: number, height: number] {
  let width = Math.min(334, Math.max(206, 318 * Math.pow(aspect, 0.3)));
  let height = width / aspect;
  if (height > 446) {
    height = 446;
    width = Math.max(120, height * aspect);
  }
  return [Math.round(width), Math.round(Math.max(70, height))];
}

function photo(picture: Picture, density: number): Face {
  const [w, h] = sizeOf(picture);
  const [width, height] = photoSize(w && h ? w / h : 1);
  const { face, brush } = sheet(width, height, density);
  // Cloth shows through a picture with holes in it.
  brush.fillStyle = CREAM;
  brush.fillRect(0, 0, width, height);
  cover(brush, picture, 0, 0, width, height);
  return face;
}

/** The same photo for Fling's window: a print with a border. Nothing is so wide or
 *  so tall that what stands beside it is out of sight. */
function print(picture: Picture, density: number): Face {
  const border = 11;
  const [w, h] = sizeOf(picture);
  const aspect = Math.min(1.16, Math.max(0.8, w && h ? w / h : 1));
  const [width, height] = aspect < 1 ? [Math.round(320 * aspect), 320] : [320, Math.round(320 / aspect)];
  const { face, brush } = sheet(width, height, density);
  brush.fillStyle = CREAM;
  brush.fillRect(0, 0, width, height);
  cover(brush, picture, border, border, width - 2 * border, height - 2 * border);
  return face;
}

const clothOf = (dye: Dye, dark: boolean) => (dark && dye === "ink" ? "#3D2D18" : DYES[dye][0]);

function dyed(width: number, height: number, density: number, dye: Dye, dark = false) {
  const made = sheet(width, height, density);
  const [, print] = DYES[dye];
  made.brush.fillStyle = clothOf(dye, dark);
  made.brush.fillRect(0, 0, width, height);
  made.brush.fillStyle = print;
  return made;
}

function file(name: string, size: string, density: number, dark: boolean): Face {
  const [width, height] = [268, 356];
  const { face, brush } = dyed(width, height, density, dyeOf(name), dark);
  const end = (ending(name) || "File").toUpperCase();
  const large = fit(brush, end, width - 34, 190);
  brush.fillText(end, 15, 22 + large * 0.74);
  letters(brush, 700, 23, -0.013);
  const lines = cut(brush, wrap(brush, withoutEnding(name), width - 40), 4, width - 40);
  lines.forEach((line, i) => brush.fillText(line, 19, height - 48 - (lines.length - 1 - i) * 26));
  brush.globalAlpha = 0.7;
  letters(brush, 500, 15);
  brush.fillText(size, 19, height - 22);
  return face;
}

/** The same file for Fling's window, where its lower part is down in the pocket and
 *  what it is called is on the front of that. */
function smallFile(name: string, density: number, dark: boolean): Face {
  return upright((ending(name) || "File").toUpperCase(), withoutEnding(name), dyeOf(name), density, dark);
}

/** One word as large as it fits, and up to four lines under it. */
export function upright(word: string, under: string, dye: Dye, density: number, dark: boolean): Face {
  const [width, height] = [268, 340];
  const { face, brush } = dyed(width, height, density, dye, dark);
  const large = fit(brush, word, width - 34, 150);
  const below = 20 + large * 0.74;
  brush.fillText(word, 16, below);
  letters(brush, 700, 32, -0.02);
  brush.globalAlpha = 0.86;
  const lines = cut(brush, wrap(brush, under, width - 34), 4, width - 34);
  lines.forEach((line, i) => brush.fillText(line, 17, below + 46 + i * 33));
  face.plain = { colour: parts(clothOf(dye, dark)), from: 0 };
  return face;
}

function words(text: string, density: number): Face {
  const width = 290;
  const room = width - 44;
  const measure = sheet(1, 1, 1).brush;
  // As much as anybody will read here. The rest is on the clipboard.
  const shown = text.trim().slice(0, 900) || " ";
  // A code or a name is set large, a paragraph so that it stays a sheet.
  let size = 104;
  let lines: string[] = [];
  for (; size >= 17; size--) {
    letters(measure, 700, size, -0.02);
    lines = wrap(measure, shown, room);
    // A word is only broken when it would not fit at the smallest size either.
    const broken = shown.split(/\s+/).some((word) => measure.measureText(word).width > room);
    if (lines.length * size * 1.06 < (size > 40 ? 200 : 300) && (!broken || size < 24)) break;
  }
  size = Math.max(size, 17);
  lines = cut(measure, lines, Math.floor(372 / (size * 1.06)), room);
  const height = Math.max(170, Math.round(lines.length * size * 1.06 + 56));
  const { face, brush } = dyed(width, height, density, "cream");
  letters(brush, 700, size, -0.02);
  lines.forEach((line, i) => brush.fillText(line, 22, 30 + size * 0.74 + i * size * 1.06));
  return face;
}

function link(address: string, density: number): Face {
  let host = address;
  let rest = "";
  try {
    const url = new URL(address);
    host = url.hostname.replace(/^www\./, "") || url.protocol.replace(":", "");
    rest = decodeURI(url.hostname ? url.pathname + url.search : url.pathname).replace(/^\/$/, "");
  } catch {
    // Not one the browser can take apart, so it is shown as it is.
  }
  const width = 300;
  const room = width - 40;
  const measure = sheet(1, 1, 1).brush;
  // On one line if that leaves it large enough, or else broken at its dots.
  const longest = host.split(/(?<=\.)/).reduce((a, b) => (a.length > b.length ? a : b), "");
  const whole = fit(measure, host, room, 62);
  const size = Math.max(26, whole >= 42 ? whole : fit(measure, longest, room, 62));
  letters(measure, 800, size, -0.03);
  const hostLines = cut(measure, wrap(measure, host, room, /(?<=\.)/), 4, room);
  letters(measure, 500, 19);
  const restLines = rest ? cut(measure, wrap(measure, rest, room), 3, room) : [];
  const height = Math.max(180, Math.round(34 + hostLines.length * size * 0.98 + (restLines.length ? 34 + restLines.length * 23 : 26)));
  const { face, brush } = dyed(width, height, density, "ink");
  letters(brush, 800, size, -0.03);
  hostLines.forEach((line, i) => brush.fillText(line, 18, 24 + size * 0.76 + i * size * 0.98));
  letters(brush, 500, 19);
  brush.globalAlpha = 0.8;
  restLines.forEach((line, i) => brush.fillText(line, 20, height - 22 - (restLines.length - 1 - i) * 23));
  return face;
}

function sample(as: string, density: number): Face {
  const [width, height] = [320, 236];
  const { face, brush } = sheet(width, height, density);
  brush.fillStyle = YELLOW;
  brush.fillRect(0, 0, width, height);
  brush.fillStyle = INK;
  const large = fit(brush, "Flung", width - 36, 132);
  brush.fillText("Flung", 16, 26 + large * 0.74);
  const line = fit(brush, as, width - 40, 56);
  brush.fillText(as, 19, height - 28 - (56 - line) * 0.2);
  return face;
}

/** Up to three things that stand in a pocket: middle, top and lean of each,
 *  from the back to the front. */
const PLACES: readonly (readonly (readonly [number, number, number])[])[] = [
  [],
  [[134, 22, -2.5]],
  [[88, 34, -6], [182, 24, 5]],
  [[62, 46, -8], [204, 38, 7], [134, 20, -1.5]],
];

function pocket(name: string, note: string, peek: Picture[], density: number, dark: boolean): Face {
  const [width, height, mouth, dip] = [268, 306, 132, 15];
  const { face, brush } = sheet(width, height, density);
  const cloth = dark ? YELLOW : INK;
  const print = dark ? INK : YELLOW;
  // The mouth sags a little under what is in it.
  const edge = () => {
    brush.beginPath();
    brush.moveTo(-2, mouth);
    brush.bezierCurveTo(width * 0.22, mouth + dip * 1.25, width * 0.78, mouth + dip * 1.25, width + 2, mouth);
  };

  const back = brush.createLinearGradient(0, 0, 0, mouth + dip);
  back.addColorStop(0, dark ? "#E2B70E" : "#33271A");
  back.addColorStop(1, dark ? "#8C6D00" : "#0C0804");
  brush.fillStyle = back;
  brush.fillRect(0, 0, width, height);

  const shown = peek.filter((picture) => sizeOf(picture)[0] > 0).slice(0, 3);
  shown.forEach((picture, i) => {
    const [middle, top, lean] = PLACES[shown.length][i];
    const [w, h] = sizeOf(picture);
    const wide = shown.length === 3 ? 116 : 128;
    const tall = Math.max(118, Math.min(190, (wide * h) / w));
    brush.save();
    brush.translate(middle, top);
    brush.rotate((lean * Math.PI) / 180);
    brush.shadowColor = "rgba(0,0,0,.42)";
    brush.shadowBlur = 16 * density;
    brush.shadowOffsetX = 5 * density;
    brush.shadowOffsetY = 7 * density;
    brush.fillRect(-wide / 2, 0, wide, tall);
    brush.shadowColor = "transparent";
    // From its top, because that is the part that can be seen.
    const k = Math.max(wide / w, tall / h);
    brush.drawImage(picture, (w - wide / k) / 2, 0, wide / k, tall / k, -wide / 2, 0, wide, tall);
    brush.restore();
  });

  // It gets darker towards the inside.
  brush.save();
  edge();
  brush.lineTo(width, mouth - 40);
  brush.lineTo(0, mouth - 40);
  brush.closePath();
  brush.clip();
  const shade = brush.createLinearGradient(0, mouth - 22, 0, mouth + dip);
  shade.addColorStop(0, "rgba(0,0,0,0)");
  shade.addColorStop(1, "rgba(0,0,0,.5)");
  brush.fillStyle = shade;
  brush.fillRect(0, mouth - 40, width, 70);
  brush.restore();

  // The front, with a hem and a seam along the mouth.
  brush.save();
  edge();
  brush.lineTo(width + 2, height + 2);
  brush.lineTo(-2, height + 2);
  brush.closePath();
  brush.fillStyle = cloth;
  brush.fill();
  brush.clip();
  edge();
  brush.strokeStyle = dark ? "rgba(255,255,255,.55)" : "rgba(255,226,150,.38)";
  brush.lineWidth = 3;
  brush.stroke();
  brush.translate(0, 9);
  edge();
  brush.strokeStyle = print;
  brush.globalAlpha = dark ? 0.5 : 0.45;
  brush.lineWidth = 1.6;
  brush.setLineDash([7, 5]);
  brush.stroke();
  brush.restore();

  brush.fillStyle = print;
  const room = width - 38;
  let size = fit(brush, name, room, 50);
  let lines = [name];
  if (size < 36) {
    // Two lines are better than small letters.
    for (size = 40; size > 24; size--) {
      letters(brush, 800, size, -0.03);
      lines = wrap(brush, name, room);
      if (lines.length <= 2 && name.split(/[\s\-_]+/).every((word) => brush.measureText(word).width <= room)) break;
    }
    lines = cut(brush, lines, 2, room);
  }
  const first = mouth + dip + 26 + size * 0.74;
  lines.forEach((line, i) => brush.fillText(line, 17, first + i * size * 0.98));
  brush.globalAlpha = 0.82;
  fit(brush, note, room, 23, 500, 0);
  brush.fillText(note, 18, height - 21);
  face.plain = { colour: parts(cloth), from: (mouth + dip + 14) / height };
  return face;
}
