// What stands in the pocket of Fling's window besides the things that landed: a
// phone, the digits of a pairing code, and a newer Fling. And the ways to land, with
// their films.

import { CREAM, cut, type Face, fit, INK, letters, parts, sheet, upright, wrap } from "../cloth/faces";
import flock from "./films/flock.jpg";
import glass from "./films/glass.jpg";
import silk from "./films/silk.jpg";
import slam from "./films/slam.jpg";
import surface from "./films/surface.jpg";

export type LandingId = "silk" | "flock" | "glass" | "slam" | "surface";

export interface Landing {
  id: LandingId;
  name: string;
  /** It has more to work with when Fling can see the screen. */
  sees: boolean;
  film: string;
}

export const LANDINGS: readonly Landing[] = [
  { id: "silk", name: "Silk", sees: false, film: silk },
  { id: "flock", name: "Flock", sees: false, film: flock },
  { id: "glass", name: "Glass", sees: true, film: glass },
  { id: "slam", name: "Slam", sees: true, film: slam },
  { id: "surface", name: "Surface", sees: true, film: surface },
];

/** Every film is one picture: 24 frames in 6 columns. It rests on the last one
 *  before it starts again. */
export const FILM = { frames: 24, columns: 6, rows: 4, perSecond: 13, rest: 16 };

function blank(width: number, height: number) {
  const made = sheet(width, height, 2.2);
  made.brush.fillStyle = CREAM;
  made.brush.fillRect(0, 0, width, height);
  made.brush.fillStyle = INK;
  made.face.plain = { colour: parts(CREAM), from: 0 };
  return made;
}

/** A newer Fling, in the cloth that programs have. */
export const updateCard = (version: string, dark: boolean): Face => upright(version, "Fling", "ink", 2, dark);

/** Tall and pale: a phone, or a few words where nothing has landed yet. */
export function wordCard(text: string): Face {
  const [width, height] = [230, 330];
  const { face, brush } = blank(width, height);
  const room = width - 34;
  const words = text.trim().split(/\s+/);
  // "Galaxy" over "Z Fold7". A longer name is wrapped like any text.
  let lines = words.length > 2 ? [words[0], words.slice(1).join(" ")] : words;
  let size = Math.min(...lines.map((words) => fit(brush, words, room, 66)));
  if (size < 34) {
    size = 34;
    letters(brush, 800, size, -0.03);
    lines = cut(brush, wrap(brush, text, room), 4, room);
  }
  letters(brush, 800, size, -0.03);
  lines.forEach((line, i) => brush.fillText(line, 16, 26 + size * 0.8 + i * size * 0.98));
  return face;
}

export function digitCard(digit: string): Face {
  const [width, height] = [96, 280];
  const { face, brush } = blank(width, height);
  brush.textAlign = "center";
  letters(brush, 800, 136);
  brush.fillText(digit, width / 2, 148);
  return face;
}
