// Yellow or dark. The other colour comes up out of the bottom of the window like
// the pocket being pulled over it, and everything the edge has passed is dyed.

import { reducedMotion } from "../bridge";

const HOW_LONG = 620;
const POINTS = 24;
const KEYS = 30;

/** The edge at `t` from 0 to 1, as a polygon that holds everything under it. */
function edge(t: number): string {
  // Fast at first and soft at the end, with its middle behind until it is there.
  const y = 100 - 112 * (1 - Math.pow(1 - t, 3.2));
  const lag = 13 * Math.sin(Math.PI * Math.min(1, t * 1.15)) * (1 - t * 0.35);
  const line = Array.from({ length: POINTS + 1 }, (_, i) => {
    const u = i / POINTS;
    const bend = lag * (1 - Math.pow(2 * u - 1, 2)) + 1.6 * Math.sin(u * 7 + t * 9) * Math.sin(Math.PI * t);
    return `${(u * 100).toFixed(2)}% ${(y + bend).toFixed(2)}%`;
  });
  return `polygon(${[...line, "100% 102%", "0% 102%"].join(",")})`;
}

let under: ViewTransition | null = null;

/** `change` does it. The change is seen to go up the window if that is `shown`. */
export function dye(change: () => void, shown: boolean) {
  // Another one while it is on its way starts from where that one was going.
  under?.skipTransition();
  if (!shown || reducedMotion.matches || !document.startViewTransition) {
    change();
    return;
  }
  const wave = document.startViewTransition(change);
  under = wave;
  void wave.finished.finally(() => {
    if (under === wave) under = null;
  });
  void wave.ready.then(
    () => {
      document.documentElement.animate(
        { clipPath: Array.from({ length: KEYS + 1 }, (_, i) => edge(i / KEYS)) },
        { duration: HOW_LONG, fill: "both", pseudoElement: "::view-transition-new(root)" },
      );
    },
    () => {}, // skipped before it began
  );
}

/** Something else was pressed, and nothing should wait for a colour. */
export function hurry() {
  under?.skipTransition();
}
