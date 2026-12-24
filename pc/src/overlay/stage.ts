// The canvas the landings draw on, and everything they share: the graphics
// context, the still of the screen, and the clock.
//
// There is none of it while nothing is on the screen. It is built when the phone
// begins to aim, so that it is ready before the first throw.

import { Gl, clamp } from "../landings/gl";
import { LANDINGS, type LandingName } from "../landings";
import type { Body, Landing, Lying, Picture, Rect, Throw } from "../landings/landing";
import { Screen, ScreenKit, type Still } from "../landings/screen";
import type { Silk } from "../landings/silk";
import type { Sheet } from "../landings/silk-sheet";
import { settle, stir, type Moving } from "./loop";
import { page } from "./place";
import { wideColours } from "./still";

/** Above this many pixels a canvas costs more than its sharpness is worth. Only
 *  a 5K screen or a larger one has as many. */
const MOST_PIXELS = 9.2e6;
/** A landing that is better with a still waits this long for it. */
const PATIENCE = 260;
/** A still older than this is taken again for the next throw, if it can be. */
const FRESH = 600;
/** With nothing on the screen, all of it is dropped after this long. */
const KEPT = 12_000;

interface Kit {
  canvas: HTMLCanvasElement;
  g: Gl;
  screens: ScreenKit;
  landings: Map<LandingName, Landing>;
  /** Landings that have drawn once, so that the driver has built everything. */
  rehearsed: Set<LandingName>;
}

/** One thing in the hands of a landing. */
export interface Flight {
  landing: Landing;
  name: LandingName;
  body: Body;
}

/** What a still has to be like. */
export interface Wanted {
  /** The size of this page in pixels of the screen. */
  width: number;
  height: number;
  /** More than this is not worth having. */
  most: [width: number, height: number];
  /** In the colours of Display P3. */
  wide: boolean;
  /** Something of Fling's is on the screen now. */
  busy: boolean;
}

const pause = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));

/** Lets the page do something else for a moment. The first event may come before
 *  the window is on the screen, and until then a timer runs once a second. */
const breath = (ms: number) =>
  document.hidden
    ? new Promise<void>((done) => {
        const { port1, port2 } = new MessageChannel();
        port1.onmessage = () => {
          port1.close();
          done();
        };
        port2.postMessage(0);
      })
    : pause(ms);

export class Stage implements Moving {
  private kit: Kit | null = null;
  private impossible = false;
  private screen: Screen | null = null;
  private taken = 0;
  private asking: Promise<Screen | null> | null = null;
  /** Things that will be on their way in a moment. */
  private starting = 0;
  private lying: Lying[] = [];
  private readonly watchers = new Set<() => void>();
  private readonly waiting = new Set<() => void>();
  private rehearsal: { stop(): void } | null = null;
  private dropTimer: number | undefined;
  private shown = false;

  constructor(
    private readonly root: HTMLElement,
    /** Takes a still of the screen, or says that there is none to be had. */
    private readonly look: (wanted: Wanted) => Promise<Still | null>,
    /** The graphics card has let go of everything. */
    private readonly lost: () => void,
  ) {}

  get density(): number {
    return window.devicePixelRatio || 1;
  }

  /** Whether anything can be drawn here at all. */
  get works(): boolean {
    return this.open() !== null;
  }

  // ----- getting ready --------------------------------------------------------

  private open(): Kit | null {
    window.clearTimeout(this.dropTimer);
    if (this.kit || this.impossible) return this.kit;
    const canvas = document.createElement("canvas");
    canvas.className = "air";
    const { across, down, W, H } = page();
    const fewer = Math.min(1, Math.sqrt(MOST_PIXELS / (across * down)));
    canvas.width = Math.round(across * fewer);
    canvas.height = Math.round(down * fewer);
    canvas.style.width = `${W}px`;
    canvas.style.height = `${H}px`;
    canvas.addEventListener("webglcontextlost", (event) => {
      event.preventDefault();
      if (this.kit?.canvas !== canvas) return;
      this.close();
      this.lost();
    });
    try {
      const g = new Gl(canvas, W, H, wideColours);
      this.kit = { canvas, g, screens: new ScreenKit(g), landings: new Map(), rehearsed: new Set() };
    } catch (error) {
      console.warn("[fling] no landings on this screen:", error);
      this.impossible = true;
    }
    return this.kit;
  }

  private landing(name: LandingName): Landing | null {
    const kit = this.open();
    if (!kit) return null;
    const known = kit.landings.get(name);
    if (known) return known;
    const made = LANDINGS[name].make(kit.g);
    made.around(this.lying);
    kit.landings.set(name, made);
    return made;
  }

  /** Somebody is about to throw. Builds what that takes, a little at a time. */
  warm(name: LandingName) {
    const kit = this.open();
    if (!kit) return;
    this.dropLater();
    // Whatever fails hangs there as silk.
    const names = [...new Set([name, "silk" as const])].filter((n) => !kit.rehearsed.has(n));
    if (this.rehearsal || names.length === 0) return;
    let stopped = false;
    this.rehearsal = {
      stop: () => {
        stopped = true;
        this.rehearsal = null;
      },
    };
    void (async () => {
      for (const n of names) {
        const landing = this.landing(n);
        if (!landing) break;
        while (!stopped && !kit.g.ready) await breath(12);
        for (const _ of rehearse(kit, landing, LANDINGS[n].arriving === "better")) {
          await breath(4);
          if (stopped) break;
        }
        landing.reset();
        this.clear(kit);
        if (stopped) return;
        kit.rehearsed.add(n);
      }
      this.rehearsal = null;
    })();
  }

  // ----- the still ------------------------------------------------------------

  /** The still of the screen, taken now if there is none, or if the one there is
   *  has grown old and nobody would see it change. */
  private see(): Promise<Screen | null> {
    const using = () => [...(this.kit?.landings.values() ?? [])].some((l) => l.using);
    if (this.screen && (using() || performance.now() - this.taken < FRESH)) return Promise.resolve(this.screen);
    const kit = this.open();
    if (!kit) return Promise.resolve(null);
    const asked = performance.now();
    const { across, down } = page();
    const { canvas, g } = kit;
    this.asking ??= this.look({ width: across, height: down, most: [canvas.width, canvas.height], wide: g.wide, busy: this.shown || this.lying.length > 0 })
      .catch(() => null)
      .then((still) => {
        this.asking = null;
        const { kit } = this;
        if (!still || !kit || (this.screen && using())) return this.screen;
        this.forgetScreen();
        this.taken = asked;
        this.screen = new Screen(kit.g, kit.screens, still);
        for (const landing of kit.landings.values()) landing.see(this.screen);
        // It may have come too late to be of any use.
        stir(this);
        return this.screen;
      });
    return this.asking;
  }

  /** Something is about to leave. Has the still taken, if that is of any use, and
   *  waits for it if it has to be there from the start. */
  async parting(name: LandingName): Promise<void> {
    const { leaving } = LANDINGS[name];
    if (leaving === "none" || !this.landing(name)) return;
    const seen = this.seen();
    if (leaving === "better") await seen;
  }

  /** The still, or an older one, or none, but soon. */
  private seen(): Promise<Screen | null> {
    return Promise.race([this.see(), pause(PATIENCE).then(() => this.screen)]);
  }

  private forgetScreen() {
    if (!this.screen) return;
    for (const landing of this.kit?.landings.values() ?? []) landing.see(null);
    this.screen.free();
    this.screen = null;
  }

  // ----- things ---------------------------------------------------------------

  /** Sends something on its way. `null` when nothing can be drawn here. */
  async launch(name: LandingName, make: (g: Gl) => Omit<Throw, "crowd" | "late">): Promise<Flight | null> {
    this.starting++;
    try {
      return await this.start(name, make);
    } finally {
      this.starting--;
      stir(this);
    }
  }

  private async start(name: LandingName, make: (g: Gl) => Omit<Throw, "crowd" | "late">): Promise<Flight | null> {
    const began = performance.now();
    this.rehearsal?.stop();
    const landing = this.landing(name);
    if (!landing) return null;
    const { kit } = this;
    const seen = this.seen();
    if (LANDINGS[name].arriving === "better") await seen;
    // Drawing with a program that is still being built stops the whole page.
    while (kit && kit === this.kit && !kit.g.ready) await breath(6);
    if (!kit || kit !== this.kit) return null;
    kit.rehearsed.add(name);
    landing.see(this.screen);
    // The time that went by belongs to the flight. It is still below the edge of
    // the screen then.
    const late = Math.min(0.1, (performance.now() - began) / 1000);
    const body = landing.throw({ ...make(kit.g), crowd: this.crowd, late });
    return { landing, name, body };
  }

  /** Takes back something that lies on the screen. */
  lift(name: LandingName, picture: Picture, at: { x: number; y: number }, seed: number): Flight | null {
    const landing = this.landing(name);
    if (!landing) return null;
    landing.see(this.screen);
    const body = landing.lift(picture, at, seed);
    stir(this);
    return { landing, name, body };
  }

  private get crowd(): number {
    let n = 0;
    for (const landing of this.kit?.landings.values() ?? []) n += landing.bodies.length;
    return n;
  }

  picture(canvas: HTMLCanvasElement): Picture | null {
    const kit = this.open();
    return kit && { ...kit.g.texture(canvas), width: canvas.width / this.density, height: canvas.height / this.density };
  }

  repaint(picture: Picture, canvas: HTMLCanvasElement) {
    this.kit?.g.upload(picture, canvas);
  }

  drop(picture: Picture | null) {
    this.kit?.g.drop(picture);
  }

  holds(picture: Picture): boolean {
    return this.kit !== null && this.kit.g.gl.isTexture(picture.tex);
  }

  /** One corner lets go of something that lies there. Silk does this for every
   *  landing: whatever a thing did in the air, on the screen it is cloth. */
  letSlip(body: Body) {
    this.silk?.slip(body as Sheet);
    stir(this);
  }

  /** A picture of something that hangs still, to take its place. */
  keep(body: Body): { canvas: HTMLCanvasElement; rect: Rect } | null {
    const { kit, silk } = this;
    if (!kit || !silk) return null;
    const s = kit.canvas.width / kit.g.W;
    const at = (body as Sheet).bounds;
    // Whole CSS pixels, where those are whole pixels of the canvas (see `snap`).
    const unit = Number.isInteger(s) ? s : 1;
    const out = (v: number, most: number) => clamp(Math.ceil((v * s) / unit) * unit, 0, most);
    const left = out(at.x - 1, kit.canvas.width);
    const top = out(at.y - 1, kit.canvas.height);
    const width = out(at.x + at.width, kit.canvas.width) - left;
    const height = out(at.y + at.height, kit.canvas.height) - top;
    if (width <= 0 || height <= 0) return null;
    this.clear(kit);
    silk.portrait(body as Sheet);
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    canvas.getContext("2d")?.drawImage(kit.canvas, left, top, width, height, 0, 0, width, height);
    silk.park(body as Sheet, true);
    return { canvas, rect: { x: left / s, y: top / s, width: width / s, height: height / s } };
  }

  unkeep(body: Body) {
    this.silk?.park(body as Sheet, false);
  }

  private get silk(): Silk | undefined {
    return this.kit?.landings.get("silk") as Silk | undefined;
  }

  /** What lies on the screen as plain elements now. */
  around(lying: Lying[]) {
    this.lying = lying;
    for (const landing of this.kit?.landings.values() ?? []) landing.around(lying);
  }

  /** Called after every step, before that is drawn. */
  watch(watcher: () => void) {
    this.watchers.add(watcher);
  }

  unwatch(watcher: () => void) {
    this.watchers.delete(watcher);
  }

  /** Nothing is on the canvas, so a window under it can be seen. */
  get quiet(): boolean {
    return !this.shown;
  }

  whenQuiet(then: () => void) {
    this.waiting.add(then);
  }

  private quieten(kit: Kit) {
    kit.canvas.remove();
    this.shown = false;
    const waiting = [...this.waiting];
    this.waiting.clear();
    for (const then of waiting) then();
  }

  // ----- the clock ------------------------------------------------------------

  frame(dt: number): boolean {
    try {
      return this.advance(dt);
    } catch (error) {
      // Better a thing that simply lies there than one that hangs in the air.
      console.error("[fling] a landing failed", error);
      this.close();
      this.lost();
      return false;
    }
  }

  private advance(dt: number): boolean {
    const { kit } = this;
    if (!kit) return false;
    kit.g.time += dt;
    const busy = [...kit.landings.values()].filter((l) => l.busy);
    for (const landing of busy) landing.step(dt);
    for (const watcher of [...this.watchers]) watcher();
    if (this.kit !== kit) return false;
    this.clear(kit);
    const left = busy.filter((l) => l.busy);
    for (const landing of left) landing.draw();
    if (left.length > 0 && !this.shown) {
      this.root.append(kit.canvas);
      this.shown = true;
    }
    if (left.length > 0) return true;
    // The still may be here before the first one that wants it.
    if (this.starting > 0) return false;
    this.forgetScreen();
    this.quieten(kit);
    this.dropLater();
    return false;
  }

  private clear({ g }: Kit) {
    const { gl } = g;
    g.to(null);
    gl.disable(gl.DEPTH_TEST);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
  }

  // ----- the end --------------------------------------------------------------

  /** While something lies on the screen it will want to leave it again. */
  private dropLater() {
    window.clearTimeout(this.dropTimer);
    if (this.lying.length === 0) this.dropTimer = window.setTimeout(() => this.close(), KEPT);
  }

  /** Nothing is left on the screen, or may be left on it. */
  rest() {
    this.dropLater();
  }

  private close() {
    window.clearTimeout(this.dropTimer);
    this.rehearsal?.stop();
    settle(this);
    const { kit } = this;
    this.kit = null;
    this.screen = null;
    if (!kit) return;
    this.quieten(kit);
    kit.g.gl.getExtension("WEBGL_lose_context")?.loseContext();
  }
}

/** Runs a landing once where nobody sees it, or the first real one would stand
 *  still while the driver builds what it draws with. `twice`: it looks different
 *  without a still. */
function* rehearse(kit: Kit, landing: Landing, twice: boolean) {
  const { g } = kit;
  const { W, H } = g;
  const still: Still = {
    bytes: new Uint8Array(64 * 40 * 4).fill(128),
    width: 64,
    height: 40,
    bgra: false,
    windows: [
      { x: W * 0.3, y: H * 0.25, width: W * 0.4, height: H * 0.5, round: 10 },
      { x: W * 0.1, y: H * 0.1, width: W * 0.35, height: H * 0.4, round: 10 },
    ],
  };
  const face = document.createElement("canvas");
  face.width = 64;
  face.height = 48;
  face.getContext("2d")?.fillRect(0, 0, 64, 48);
  const picture: Picture = { ...g.texture(face), width: 320, height: 240 };
  const screen = new Screen(g, kit.screens, still);
  try {
    yield;
    const to = { x: W / 2, y: H / 2 };
    const clear = () => {
      g.to(null);
      g.gl.clearColor(0, 0, 0, 0);
      g.gl.clear(g.gl.COLOR_BUFFER_BIT | g.gl.DEPTH_BUFFER_BIT);
    };
    for (const sight of twice ? [null, screen] : [screen]) {
      landing.reset();
      landing.see(sight);
      landing.throw({ picture, from: { x: W / 2, y: H + 200 }, to, power: 1, seed: 1, crowd: 6, late: 0 });
      for (let i = 0; i < 26; i++) {
        landing.step(1 / 25);
        clear();
        landing.draw();
        clear();
        yield;
      }
    }
  } finally {
    landing.reset();
    screen.free();
    g.drop(picture);
  }
}
