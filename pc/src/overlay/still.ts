// Asking the app for a still of this screen (still.rs). It comes without Fling's
// own overlay, is only ever in memory, and can be fetched once.

import { call, pictureUrl, toldPointer } from "../bridge";
import type { Still } from "../landings/screen";
import type { Wanted } from "./stage";

interface Offer {
  /** Its number, for `pictureUrl`. */
  picture: number;
  width: number;
  height: number;
  bgra: boolean;
  windows: Still["windows"];
}

/** Whether this screen shows more colours than sRGB has names for, and the app can
 *  tell which. Only on a Mac can it. */
export const wideColours = toldPointer && window.matchMedia("(color-gamut: p3)").matches;

/** `null` when the screen cannot be seen. */
export async function takeStill(display: number, wanted: Wanted): Promise<Still | null> {
  const offer = await call<Offer | null>("take_still", { ask: { display, ...wanted } });
  if (!offer) return null;
  const answer = await fetch(await pictureUrl(offer.picture));
  if (!answer.ok) return null;
  const bytes = new Uint8Array(await answer.arrayBuffer());
  const { width, height, bgra, windows } = offer;
  if (bytes.length !== width * height * 4) return null;
  return { bytes, width, height, bgra, windows };
}
