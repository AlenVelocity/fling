// The one animation loop of the overlay. It runs while something moves and
// stops when nothing does, so an idle overlay costs nothing.

export interface Moving {
  /** Moves on by `dt` seconds and puts itself on the screen. False when it has
   *  come to rest. */
  frame(dt: number): boolean;
}

// Add ?slow=4 to the page address to watch everything at a quarter speed.
// It is the quickest way to see what a movement is really doing.
export const SLOW = Math.max(1, Number(new URLSearchParams(location.search).get("slow")) || 1);

const moving = new Set<Moving>();
let asked = 0;
let last = 0;
let byHand = false;

/** Puts something in the loop until it says it is at rest. */
export function stir(thing: Moving) {
  moving.add(thing);
  if (asked || byHand) return;
  last = performance.now();
  asked = requestAnimationFrame(run);
}

export function settle(thing: Moving) {
  moving.delete(thing);
}

function run(now: number) {
  // A long gap (the window was just shown) must not become one huge step. The
  // first frame can carry a time from before it was asked for.
  advance(Math.max(0, Math.min((now - last) / 1000, 1 / 25)) / SLOW);
  last = now;
  asked = moving.size ? requestAnimationFrame(run) : 0;
}

function advance(dt: number) {
  for (const thing of [...moving]) {
    if (!moving.has(thing)) continue;
    let on = false;
    try {
      on = thing.frame(dt);
    } catch (error) {
      // The others go on.
      console.error("[fling] something stopped moving", error);
    }
    if (!on) moving.delete(thing);
  }
}

/** For the demo page: stops the clock and moves it on by hand, which is how a
 *  movement is looked at frame by frame. */
export function tick(ms: number, fps = 60) {
  byHand = true;
  cancelAnimationFrame(asked);
  asked = 0;
  for (let left = ms / 1000; left > 1e-6; left -= 1 / fps) advance(Math.min(left, 1 / fps));
}
