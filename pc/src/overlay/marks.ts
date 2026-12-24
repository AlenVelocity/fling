// The marks over somebody's desktop: where the phone points, the target of a
// calibration, and the frame around what a grab would take.
//
// The frame of a grab closes around a thing and slides over to the next one. It is
// there in a tenth of a second, and what is taken is decided by then: the words on
// it change at once.

import { reducedMotion } from "../bridge";
import type { Point, Rect } from "../landings/landing";
import { stir, type Moving } from "./loop";

export interface GrabAim {
  marker: Point | null;
  box: Rect | null;
}

export interface GrabTarget {
  kind: "link" | "file" | "image" | "window" | "screen";
  label: string;
  rect: Rect;
}

const KIND_WORDS: Record<GrabTarget["kind"], string> = {
  link: "Link",
  file: "File",
  image: "Picture",
  window: "Window",
  screen: "This screen",
};

/** How wide the frame is. --frame in overlay.css is the same. */
const FRAME = 5;
/** How quickly the frame closes in on a thing, and on the box a thumb draws. */
const CLOSES = 30;
const DRAWN = 60;
/** How far outside a thing it begins. */
const OPEN = 14;
/** The dot of a grab is steadied by the phone already. */
const FOLLOWS = { throw: 26, grab: 40 };
const SMALL = 0.5;
/** How far the dot is drawn into a small thing. The rest is left to the hand,
 *  or it would seem stuck there. */
const DRAWN_IN = 0.7;

/** On the way from `p` to the nearest place well inside a thing. */
function into({ x, y, width, height }: Rect, p: Point): Point {
  const inside = (at: number, size: number, from: number) => {
    const edge = Math.min(8, size / 2);
    return from + (Math.min(Math.max(from, at + edge), at + size - edge) - from) * DRAWN_IN;
  };
  return { x: inside(x, width, p.x), y: inside(y, height, p.y) };
}

function make(className: string, inside = ""): HTMLElement {
  const el = document.createElement("div");
  el.className = className;
  el.innerHTML = inside;
  return el;
}

export class Marks implements Moving {
  private readonly aim = make("aim", '<div class="aim__dot"></div>');
  private readonly target = make("target", '<div class="target__round"></div><div class="target__words">Point here, then tap</div>');
  private readonly frame_ = make("grab");
  private readonly label = make("grab__label");

  private goal: Point | null = null;
  private shown: Point | null = null;
  private swept = { pace: 0, way: 0 };
  /** How large the dot is. Small in a line of text, which it would hide. */
  private size = 1;
  private aimTimeout: number | undefined;
  private grabTimeout: number | undefined;
  private calibrating = false;
  private grabbing = false;
  /** The box somebody draws goes before whatever the phone points at. */
  private boxed = false;
  /** Where the frame is, and what it closes around. */
  private framed: Rect | null = null;
  private around: Rect | null = null;
  /** A link or a file. The dot is drawn into it, from near by as well. */
  private caught: Rect | null = null;

  constructor(
    private readonly root: HTMLElement,
    /** Called when a mark has gone, so the window can be hidden. */
    private readonly cleared: () => void,
  ) {
    root.append(this.frame_, this.label, this.target, this.aim);
  }

  get busy(): boolean {
    return this.goal !== null || this.calibrating || this.grabbing;
  }

  // ----- the aim --------------------------------------------------------------

  aimAt(p: Point) {
    this.root.classList.remove("is-wiped");
    this.goal = p;
    if (!this.shown) this.shown = { ...p };
    this.aim.classList.add("is-on");
    window.clearTimeout(this.aimTimeout);
    // PROTOCOL.md: the marker goes away after a second without an update.
    this.aimTimeout = window.setTimeout(() => this.aimOff(), 1000);
    stir(this);
  }

  aimOff() {
    window.clearTimeout(this.aimTimeout);
    this.aim.classList.remove("is-on");
    this.goal = null;
    window.setTimeout(() => {
      if (!this.goal) this.shown = null;
      this.cleared();
    }, 160);
  }

  frame(dt: number): boolean {
    const closing = this.close(dt);
    return this.glide(dt) || closing;
  }

  /** Glides the marker toward the latest aim. */
  private glide(dt: number): boolean {
    if (!this.goal || !this.shown) return false;
    // Updates arrive 30 times a second or more and the hand shakes. Closing most of
    // the gap each frame hides both without making the marker feel late.
    const blend = reducedMotion.matches ? 1 : 1 - Math.exp(-dt * (this.grabbing ? FOLLOWS.grab : FOLLOWS.throw));
    const goal = this.caught ? into(this.caught, this.goal) : this.goal;
    const dx = (goal.x - this.shown.x) * blend;
    const dy = (goal.y - this.shown.y) * blend;
    this.shown.x += dx;
    this.shown.y += dy;
    const pace = Math.min(1, Math.hypot(dx, dy) / Math.max(dt, 0.001) / 5200);
    this.swept = { pace: this.swept.pace + (pace - this.swept.pace) * blend, way: Math.atan2(dy, dx) };
    // The dot draws out along its way when it is swept across. Its middle stays
    // where the aim is, and while grabbing it stays round.
    const long = reducedMotion.matches || this.grabbing ? 0 : this.swept.pace;
    this.size += ((this.caught ? SMALL : 1) - this.size) * blend;
    this.aim.style.transform = `translate3d(${this.shown.x.toFixed(1)}px, ${this.shown.y.toFixed(1)}px, 0) rotate(${this.swept.way.toFixed(3)}rad) scale(${(this.size * (1 + long * 1.1)).toFixed(3)}, ${(this.size * (1 - long * 0.3)).toFixed(3)})`;
    return true;
  }

  // ----- calibration ----------------------------------------------------------

  calibrate(on: boolean) {
    this.calibrating = on;
    this.target.classList.toggle("is-on", on);
    if (!on) window.setTimeout(() => this.cleared(), 200);
  }

  // ----- a grab ---------------------------------------------------------------

  /** Has the frame close around `rect`, dims everything else, and says what it is. */
  private enclose(rect: Rect, words: string) {
    // What reaches the edge of the screen has its frame just inside it.
    const x = Math.max(FRAME, rect.x);
    const y = Math.max(FRAME, rect.y);
    this.around = {
      x,
      y,
      width: Math.max(0, Math.min(window.innerWidth - FRAME, rect.x + rect.width) - x),
      height: Math.max(0, Math.min(window.innerHeight - FRAME, rect.y + rect.height) - y),
    };
    if (!this.framed || reducedMotion.matches) {
      const open = reducedMotion.matches || this.boxed ? 0 : OPEN;
      this.framed = { x: x - open, y: y - open, width: this.around.width + 2 * open, height: this.around.height + 2 * open };
      this.lay(this.framed);
    }
    this.frame_.classList.add("is-on");
    if (this.label.textContent !== words) this.label.textContent = words;
    this.label.classList.toggle("is-on", words !== "");
    stir(this);
  }

  private close(dt: number): boolean {
    const { framed, around } = this;
    if (!framed || !around) return false;
    const blend = reducedMotion.matches ? 1 : 1 - Math.exp(-dt * (this.boxed ? DRAWN : CLOSES));
    let far = 0;
    // Edge by edge, so that all four arrive together.
    for (const [at, size] of [["x", "width"], ["y", "height"]] as const) {
      const near = framed[at] + (around[at] - framed[at]) * blend;
      const end = framed[at] + framed[size];
      const beyond = end + (around[at] + around[size] - end) * blend;
      far = Math.max(far, Math.abs(around[at] - near), Math.abs(around[at] + around[size] - beyond));
      framed[at] = near;
      framed[size] = beyond - near;
    }
    const still = far < 0.3;
    if (still) Object.assign(framed, around);
    this.lay(framed);
    return !still;
  }

  private lay({ x, y, width, height }: Rect) {
    const { style } = this.frame_;
    style.width = `${width.toFixed(1)}px`;
    style.height = `${height.toFixed(1)}px`;
    style.transform = `translate3d(${x.toFixed(1)}px, ${y.toFixed(1)}px, 0)`;
    // The words stand on the frame when there is room, otherwise they hang inside it.
    const tall = this.label.offsetHeight;
    const over = y - FRAME >= tall ? y - FRAME - tall : Math.max(y, 0);
    const left = Math.min(Math.max(x - FRAME, 0), Math.max(0, window.innerWidth - this.label.offsetWidth));
    this.label.style.transform = `translate3d(${left.toFixed(1)}px, ${over.toFixed(1)}px, 0)`;
  }

  private unframe() {
    this.frame_.classList.remove("is-on");
    this.label.classList.remove("is-on");
    this.framed = this.around = this.caught = null;
  }

  grabAim(event: GrabAim) {
    this.root.classList.remove("is-wiped");
    this.grabbing = true;
    if (event.marker) this.aimAt(event.marker);
    else this.aimOff();

    if (event.box) {
      if (!this.boxed) this.unframe();
      this.boxed = true;
      // Its size in real pixels, which is what arrives.
      const scale = window.devicePixelRatio || 1;
      this.enclose(event.box, `${Math.round(event.box.width * scale)} × ${Math.round(event.box.height * scale)}`);
    } else if (this.boxed) {
      this.boxed = false;
      this.unframe();
    }

    window.clearTimeout(this.grabTimeout);
    // Like the aim marker: gone after a second without news from the phone.
    this.grabTimeout = window.setTimeout(() => this.grabOff(), 1000);
  }

  grabTarget(target: GrabTarget) {
    if (!this.grabbing || this.boxed) return;
    const kind = KIND_WORDS[target.kind] ?? "";
    this.caught = target.kind === "link" || target.kind === "file" ? target.rect : null;
    this.enclose(target.rect, target.label && target.kind !== "screen" ? `${kind}: ${target.label}` : kind);
  }

  grabOff() {
    window.clearTimeout(this.grabTimeout);
    if (!this.grabbing) return;
    this.grabbing = this.boxed = false;
    this.unframe();
    this.aimOff();
    window.setTimeout(() => this.cleared(), 200);
  }

  /** The screen is about to be photographed: every mark comes off now, with no
   *  fade. */
  wipe() {
    this.root.classList.add("is-wiped");
    this.grabOff();
  }

  /** What was in the frame is coming off the screen. */
  unwipe() {
    this.root.classList.remove("is-wiped");
  }
}
