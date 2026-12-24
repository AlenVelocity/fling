// What a landing is: one way for a thrown thing to arrive on the screen, be
// moved about and leave again. The stage (overlay/stage.ts) runs it, tells it
// what is thrown, and puts a plain element in the place of everything that has
// come to rest, so a landing only ever draws what moves.

import type { Texture, Vec2, Vec3 } from "./gl";
import type { Screen } from "./screen";

export interface Point {
  x: number;
  y: number;
}

export interface Rect extends Point {
  width: number;
  height: number;
}

/** What a thing looks like. The sizes are CSS pixels; the texture holds as many
 *  texels as the screen has pixels there. */
export interface Picture extends Texture {
  width: number;
  height: number;
}

export interface Throw {
  picture: Picture;
  /** Below the bottom edge, on the side of whoever threw it. */
  from: Point;
  /** Where its middle comes to lie. */
  to: Point;
  /** 0 to 1, how hard the flick was. */
  power: number;
  seed: number;
  /** How many others are in the air. In a crowd each gets less work. */
  crowd: number;
  /** Seconds that have gone by since it was thrown. */
  late: number;
}

/** One thing while a landing has it. */
export interface Body {
  readonly picture: Picture;
  /** Where its middle lies, or will. */
  readonly home: Point;
  /** It is on the screen and can be read. */
  readonly landed: boolean;
  /** It lies flat and still at `home`, looking exactly like its picture. */
  readonly still: boolean;
  /** It has left the screen. */
  readonly gone: boolean;
}

/** Something that has come to rest and is a plain element of the page now. */
export interface Lying {
  picture: Picture;
  at: Point;
}

export interface Landing {
  /** The still of the screen, once there is one, and `null` when it must not be
   *  used any more. Told again before every throw: a landing that is in the middle
   *  of something without a still ends that without it, and takes the next offer. */
  see(screen: Screen | null): void;
  /** What lies on the screen as plain elements. Called when that changes. */
  around(lying: readonly Lying[]): void;
  throw(t: Throw): Body;
  /** Takes back a thing that was lying still as a plain element. */
  lift(picture: Picture, at: Point, seed: number): Body;
  /** A plain element has taken its place. */
  forget(body: Body): void;
  /** Sends them off the screen the way they came, toward `door`. They may lie on
   *  one another, the lowest is the first. With a speed they go that way instead:
   *  somebody threw them. */
  leave(bodies: readonly Body[], door: Point, thrown?: Point): void;
  /** It is held at this place on the screen. */
  grab(body: Body, x: number, y: number): void;
  drag(body: Body, x: number, y: number): void;
  /** Where its middle is while it is held. */
  where(body: Body): Point;
  /** Let go: it lies down close by, `to` says where. */
  drop(body: Body, to: Point, vx: number, vy: number): void;
  step(dt: number): void;
  /** Onto a canvas that is empty. Where nothing is drawn, the page and the live
   *  desktop show. */
  draw(): void;
  /** What it has in its hands. */
  readonly bodies: readonly Body[];
  /** Something is not yet where it belongs. */
  readonly busy: boolean;
  /** Some of the still is on the screen now, so it cannot be changed for a newer
   *  one without anybody seeing it. */
  readonly using: boolean;
  /** Nothing on the screen any more, at once. */
  reset(): void;
}

/** Runs things later, on the clock of the landing. */
export class Later {
  private list: { left: number; what: () => void }[] = [];
  in(seconds: number, what: () => void) {
    if (seconds <= 0) what();
    else this.list.push({ left: seconds, what });
  }
  step(dt: number) {
    if (this.list.length === 0) return;
    const now = this.list;
    this.list = [];
    for (const l of now) {
      l.left -= dt;
      if (l.left <= 0) l.what();
      else this.list.push(l);
    }
  }
  clear() {
    this.list = [];
  }
}

/** Seconds between two that leave a pile, the top one first. */
export const APART = 0.055;

// ----- the one light ----------------------------------------------------------
// From the top left and a little in front, in every landing.

const along = Math.hypot(-0.42, -0.62, 0.72);
export const LIGHT: Vec3 = [-0.42 / along, -0.62 / along, 0.72 / along];
/** How far a shadow moves for each pixel of height. */
export const SLANT: Vec2 = [-LIGHT[0] / LIGHT[2], -LIGHT[1] / LIGHT[2]];

const glsl = (v: readonly number[]) => `vec${v.length}(${v.map((n) => n.toFixed(5)).join(",")})`;

export const LIGHT_GLSL = `const vec3 LD=${glsl(LIGHT)}; const vec2 SL=${glsl(SLANT)};
`;

/** The shadow of a thing that lies flat. The page draws the same one with CSS
 *  (--rest-shadow in overlay.css), so nothing changes when a plain element takes
 *  over, or the preview window does. */
export const REST = { x: 1.5, y: 2, sigma: 2.6, alpha: 0.31, tint: [9 / 255, 5 / 255, 28 / 255] as Vec3 };

export const REST_GLSL = `const vec3 TINT=${glsl(REST.tint)};
float restShade(vec2 p, vec2 half_){ return boxShadow(p-${glsl([REST.x, REST.y])},half_,${REST.sigma.toFixed(2)})*${REST.alpha.toFixed(3)}; }
`;
