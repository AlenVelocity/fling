// One thrown thing on this screen, from the moment it is thrown until it has gone.
//
// While it moves a landing has it, on the canvas. As soon as it lies still a plain
// element with the very same picture takes its place, and the canvas has nothing
// left to do. When it is picked up or leaves, the landing takes it back.

import { call, fileUrl, reducedMotion, toldPointer } from "../bridge";
import { face, sizeOf, type FaceInfo } from "../cloth/faces";
import type { LandingName } from "../landings";
import type { Body, Picture, Point, Rect } from "../landings/landing";
import { Dye } from "./dye";
import { stir, type Moving } from "./loop";
import { photo } from "./photo";
import { EDGE, pictureSize, placeFor, sheetScale, snap, trimmed } from "./place";
import type { Flight, Stage } from "./stage";

export type Kind = "text" | "url" | "image" | "file" | "folder" | "sample";

export interface Incoming {
  key: string;
  kind: Kind;
  title: string;
  subtitle: string;
  /** All the words of a text, or the whole of a link. */
  text: string;
  /** How many bytes are coming. */
  size: number;
  /** A small picture of it, as a data: address, when the phone sent one. */
  thumb: string | null;
  /** Small pictures of what is in a folder. */
  peek: string[];
  /** Where to land, in this window's CSS pixels. */
  x: number;
  y: number;
  /** Where the person sits, as an x in this window. May lie outside it. */
  origin_x: number;
  /** 0 to 1, how hard the flick was. */
  speed: number;
  /** The way it arrives. */
  landing: string;
  /** Where picture windows of Fling's already are on this screen. */
  taken: Rect[];
}

/** How a throw ended: copied, opened, saved, or on its way into a window. */
export interface Settled {
  key: string;
  ok: boolean;
  action: "copied" | "opened" | "saved" | "previewed";
  title: string | null;
  /** What to say about it, in plain words. */
  subtitle: string;
  /** The stored file. */
  path: string | null;
  /** The window that takes over from a picture. */
  preview: string | null;
}

export interface Owner {
  readonly stage: Stage;
  readonly root: HTMLElement;
  /** In front of the canvas. */
  readonly front: HTMLElement;
  /** What takes clicks, or lies on the screen, is not the same any more. */
  changed(): void;
  /** The time of some of them is up. */
  partings(): void;
  /** Something it lies on is still on the canvas, which is above every element. */
  tooEarly(thing: Thing): boolean;
  gone(thing: Thing): void;
}

/** Milliseconds a thing stays once everything about it is said. */
const STAY = { copied: 5000, saved: 5000, opened: 1800, failed: 7000, sample: 1600 };
const AFTER_HOVER = 1600;
/** Fewer bytes than this are here before anybody could see them come. */
const AT_ONCE = 5_000_000;
/** A pointer that moves this far means to carry it. */
const SLOP = 5;
/** Let go of faster than this, it is thrown away. Pixels a second. */
const TOSS = 850;

type Phase = "coming" | "flying" | "lying" | "held" | "hanging" | "leaving" | "gone";

let seeds = 0;
/** What was thrown or picked up last lies on top. */
let tops = 0;

async function decoded(url: string | null): Promise<HTMLImageElement | null> {
  if (!url) return null;
  const image = new Image();
  // A stored picture comes from another address than this page, and the graphics
  // card only takes pictures the page is allowed to read.
  if (!url.startsWith("data:")) image.crossOrigin = "anonymous";
  image.src = url;
  try {
    await image.decode();
    return image.naturalWidth > 0 ? image : null;
  } catch {
    return null;
  }
}

/** What it looks like, in as many pixels as it has on the screen, and whether that is
 *  the picture itself. */
async function draw(inc: Incoming): Promise<[canvas: HTMLCanvasElement, itself: boolean]> {
  const density = window.devicePixelRatio || 1;
  if (inc.kind === "image") {
    const image = await decoded(inc.thumb);
    if (image) {
      const [w, h] = sizeOf(image);
      const [width, height] = pictureSize(w / h, Math.max(w, h));
      return [photo(image, Math.round(width * density), Math.round(height * density)), true];
    }
  }
  let info: FaceInfo;
  if (inc.kind === "text") info = { kind: "text", text: inc.text || inc.title };
  else if (inc.kind === "url") info = { kind: "url", url: inc.text || inc.title + inc.subtitle };
  else if (inc.kind === "folder") {
    const peek = (await Promise.all(inc.peek.map(decoded))).filter((p) => p !== null);
    info = { kind: "folder", name: inc.title, note: inc.subtitle, peek };
  } else if (inc.kind === "sample") info = { kind: "sample", as: inc.title || LANDING_NAMES[inc.landing] || "Silk" };
  else info = { kind: "file", name: inc.title, size: inc.subtitle };
  return [trimmed(face(info, { density: density * sheetScale() }).canvas), false];
}

const LANDING_NAMES: Record<string, string> = { silk: "Silk", flock: "Flock", glass: "Glass", slam: "Slam", surface: "Surface" };

export class Thing implements Moving {
  phase: Phase = "coming";
  rect: Rect = { x: 0, y: 0, width: 0, height: 0 };
  /** Its picture on the graphics card, once it has been there. */
  picture: Picture | null = null;
  readonly key: string;

  private readonly el = document.createElement("div");
  private readonly tag = document.createElement("div");
  private readonly seed = ++seeds;
  private readonly landing: LandingName;
  private readonly plain = reducedMotion.matches;
  private dye!: Dye;
  /** It is a picture and looks like it. An older phone sends no small one along, and
   *  then there is only a sheet with its name until its window is here. */
  private itself = false;
  private flight: Flight | null = null;
  /** What to do in the frame in which the landing has it back. */
  private taken: (() => void) | null = null;
  private handing = false;
  private told = false;
  private end: Settled | null = null;
  private failing = false;
  private over = false;
  private kept = false;
  /** Its window is there, in the same place. */
  private handed = false;
  /** Its time is up. It leaves as soon as nothing lies on it any more. */
  due = false;
  order = 0;
  private timer: number | undefined;
  private press: { id: number; from: Point; at: Point; last: number; vx: number; vy: number; moved: boolean } | null = null;
  private readonly watcher = () => this.watch();

  constructor(
    private readonly inc: Incoming,
    landing: LandingName,
    private readonly owner: Owner,
  ) {
    this.key = inc.key;
    this.landing = landing;
    this.el.className = "thing";
    this.tag.className = "tag";
    this.tag.append(document.createElement("span"));
    this.listen();
  }

  // ----- on its way -----------------------------------------------------------

  /** Draws it, finds its place among `others`, and sends it off. */
  async come(others: () => readonly Rect[]): Promise<void> {
    const { inc, owner } = this;
    const [face, itself] = await draw(inc);
    if (this.phase === "gone") return;
    this.itself = itself;
    const density = window.devicePixelRatio || 1;
    const bytes = inc.kind === "image" || inc.kind === "file" || inc.kind === "folder";
    this.dye = new Dye(face, bytes && inc.size > AT_ONCE ? 0 : 1, density);
    this.rect = placeFor(inc.x, inc.y, face.width / density, face.height / density, others());
    this.phase = "flying";
    this.onTop();
    owner.changed();
    if (this.plain) return this.appear();

    const { width, height } = this.rect;
    const middle = this.middle;
    const W = window.innerWidth;
    this.flight = await owner.stage.launch(this.landing, () => {
      this.picture = owner.stage.picture(this.dye.canvas) as Picture;
      // Somewhere between whoever threw it and where it goes, so that it comes
      // from their side and still gets there.
      const x = middle.x + (inc.origin_x - middle.x) * 0.65;
      return {
        picture: this.picture,
        from: { x: Math.min(W * 1.08, Math.max(W * -0.08, x)), y: window.innerHeight + height * 0.7 },
        to: middle,
        power: Math.min(1, Math.max(0, inc.speed)),
        seed: this.seed,
      };
    });
    // It may have failed or been thrown out while it was still being drawn.
    if (!this.flight) return this.appear();
    this.place(width, height);
    owner.stage.watch(this.watcher);
  }

  /** The canvas shows it. */
  get inTheAir(): boolean {
    return this.flight !== null && !this.el.classList.contains("is-shot");
  }

  private onTop() {
    this.order = ++tops;
    this.el.style.zIndex = String(this.order);
  }

  get middle(): Point {
    return { x: this.rect.x + this.rect.width / 2, y: this.rect.y + this.rect.height / 2 };
  }

  private place(width = this.rect.width, height = this.rect.height) {
    const { style } = this.el;
    style.left = `${this.rect.x}px`;
    style.top = `${this.rect.y}px`;
    style.width = `${width}px`;
    style.height = `${height}px`;
  }

  /** Is there, with nothing but a short fade: for people who do not want things
   *  to fly, and for screens where nothing can. */
  private appear() {
    this.place();
    this.el.append(this.tag, this.dye.canvas);
    this.owner.root.append(this.el);
    this.el.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 160, easing: "ease-out" });
    this.phase = "lying";
    this.reportLanded();
    this.owner.changed();
    this.carryOn();
  }

  private reportLanded() {
    if (this.told) return;
    this.told = true;
    const { x, y, width, height } = this.rect;
    if (this.inc.kind !== "sample") void call("overlay_landed", { key: this.key, rect: { x, y, width, height } });
  }

  /** After every step of the landing that has it. */
  private watch() {
    const { flight } = this;
    if (!flight) return;
    const { body, landing } = flight;
    if (this.taken) {
      // The landing draws it from this frame on, so its element goes now.
      const next = this.taken;
      this.taken = null;
      this.el.classList.remove("is-shot");
      this.el.classList.add("is-away");
      next();
      return;
    }
    if (body.gone) return this.finish();
    if (this.phase === "hanging") {
      if (body.still) this.settleCrooked();
      return;
    }
    if (this.phase !== "flying") return;
    if (body.landed) this.reportLanded();
    if (this.handing) {
      this.handing = false;
      landing.forget(body);
      this.flight = null;
      this.owner.stage.unwatch(this.watcher);
      this.el.classList.remove("is-under");
      this.phase = "lying";
      this.owner.changed();
      this.carryOn();
    } else if (body.still && !this.owner.tooEarly(this)) {
      // For one frame it is there twice, exactly over itself. Without that, a
      // page and a canvas that are not shown in the same moment would blink.
      this.handing = true;
      this.el.className = "thing is-under";
      this.place();
      if (!this.el.isConnected) {
        this.el.append(this.tag, this.dye.canvas);
        this.owner.root.append(this.el);
      }
    }
  }

  // ----- its colour -----------------------------------------------------------

  progress(part: number) {
    if (!this.dye) return;
    // The last of it comes when the file is really there.
    this.dye.rise(part * 0.97);
    stir(this);
  }

  frame(dt: number): boolean {
    if (this.phase === "gone") return false;
    const changed = this.dye.step(dt);
    if (changed && this.flight && this.picture) this.owner.stage.repaint(this.picture, this.dye.canvas);
    if (!changed) this.carryOn();
    return changed;
  }

  // ----- what became of it ----------------------------------------------------

  async settle(end: Settled) {
    this.end = end;
    if (!end.ok) {
      this.carryOn();
      return;
    }
    if (end.action === "previewed" && end.path && this.itself) {
      const image = await decoded(await fileUrl(end.path));
      if (image && this.dye) this.dye.sharpen(photo(image, this.dye.canvas.width, this.dye.canvas.height));
    }
    this.dye?.rise(1);
    stir(this);
  }

  /** Goes on to whatever comes next, as soon as it lies there and that is known. */
  private carryOn() {
    if (this.phase !== "lying") return;
    if (this.inc.kind === "sample") return this.stay(STAY.sample);
    const { end } = this;
    if (!end) return;
    if (!end.ok) return this.fail(end.subtitle);
    if (!this.dye.done) return;
    if (end.action === "previewed") return void this.giveToWindow(end.preview);
    this.say(end.subtitle);
    this.stay(STAY[end.action]);
  }

  private say(words: string) {
    const span = this.tag.firstElementChild as HTMLElement;
    // The words go in together with the strip they are on.
    if (words !== "") span.textContent = words;
    this.tag.classList.toggle("is-on", words !== "");
  }

  private stay(ms: number) {
    window.clearTimeout(this.timer);
    this.due = false;
    if (this.kept && this.inc.kind !== "sample") return;
    this.timer = window.setTimeout(() => {
      if (this.over || this.press) return this.stay(AFTER_HOVER);
      this.due = true;
      this.owner.partings();
    }, ms);
  }

  /** A window with the same picture takes over, here. That is under the canvas, so
   *  it has to wait until there is nothing on it. */
  private async giveToWindow(label: string | null) {
    const { stage } = this.owner;
    if (!label || this.handed || this.press) return;
    if (!stage.quiet) return stage.whenQuiet(() => this.carryOn());
    this.handed = true;
    this.owner.changed();
    const { x, y, width, height } = this.rect;
    await call("preview_show", { label, rect: { x, y, width, height }, itself: this.itself });
    // It has been told to show itself, and has once a few frames went by. Should
    // the next throw be here before that, this one stays for as long as it takes.
    await new Promise((done) => setTimeout(done, 120));
    const go = () => (this.itself ? this.finish() : this.fade());
    if (stage.quiet) go();
    else stage.whenQuiet(go);
  }

  // ----- it did not work ------------------------------------------------------

  /** One corner lets go, and it hangs there crooked and says why. */
  private fail(why: string) {
    if (this.failing) return;
    this.failing = true;
    this.phase = "hanging";
    this.onTop();
    this.say("");
    this.owner.changed();
    const { stage } = this.owner;
    const flight = this.plain ? null : this.takeBack("silk");
    if (!flight) {
      this.el.classList.add("is-crooked");
      this.phase = "lying";
      this.say(why);
      this.stay(STAY.failed);
      this.owner.changed();
      return;
    }
    this.taken = () => {
      stage.letSlip(flight.body);
      window.setTimeout(() => this.complain(why), 420);
    };
  }

  private complain(why: string) {
    if (this.phase !== "hanging") return;
    // The sheet still swings on the canvas, and would hide the words.
    const { x, y, height } = this.rect;
    this.tag.classList.add("is-complaint");
    this.tag.style.left = `${x}px`;
    this.tag.style.top = `${y + height}px`;
    this.owner.front.append(this.tag);
    // Laid out once without them, or they would not slide in.
    void this.tag.offsetHeight;
    this.say(why);
  }

  /** It hangs still: what the canvas shows of it becomes a plain picture. */
  private settleCrooked() {
    const { flight } = this;
    if (!flight) return;
    const shot = this.owner.stage.keep(flight.body);
    if (!shot) return;
    shot.canvas.className = "thing__shot";
    shot.canvas.style.cssText = `left:${shot.rect.x - this.rect.x}px;top:${shot.rect.y - this.rect.y}px;width:${shot.rect.width}px;height:${shot.rect.height}px`;
    this.el.prepend(shot.canvas);
    this.el.classList.add("is-shot");
    this.owner.changed();
    this.stay(STAY.failed);
  }

  // ----- leaving --------------------------------------------------------------

  /** Has the landing take it back. What follows goes into `taken`. */
  private takeBack(name = this.landing): Flight | null {
    const { stage } = this.owner;
    if (this.flight) return this.flight;
    if (this.plain || !stage.works) return null;
    // The graphics card may have forgotten it in the meantime.
    if (!this.picture || !stage.holds(this.picture)) this.picture = stage.picture(this.dye.canvas);
    if (!this.picture) return null;
    this.flight = stage.lift(name, this.picture, this.middle, this.seed);
    if (this.flight) stage.watch(this.watcher);
    return this.flight;
  }

  /** Out of the way. Thrown when `toss` says how fast. */
  leave(toss?: Point) {
    void Thing.leaveTogether([this], toss);
  }

  /** Several that lie on one another leave together, the lowest is the first. */
  static async leaveTogether(things: readonly Thing[], toss?: Point) {
    const going = things.filter((t) => t.phase !== "leaving" && t.phase !== "gone" && t.phase !== "coming");
    const lying: Thing[] = [];
    for (const t of going) {
      const was = t.phase;
      window.clearTimeout(t.timer);
      t.phase = "leaving";
      t.say("");
      if (!t.flight) lying.push(t);
      else if (was === "hanging") {
        const { flight } = t;
        t.owner.stage.unkeep(flight.body);
        t.taken = () => flight.landing.leave([flight.body], t.door);
      } else t.flight.landing.leave([t.flight.body], t.door, toss);
    }
    const [any] = going;
    if (!any) return;
    any.owner.changed();
    stir(any.owner.stage);

    for (const landing of new Set(lying.map((t) => t.landing))) {
      const group = lying.filter((t) => t.landing === landing);
      if (!toss && !group[0].plain) await any.owner.stage.parting(landing);
      const flights = group.flatMap((t) => (t.phase === "leaving" ? [{ t, flight: t.takeBack() }] : []));
      let left = 0;
      const bodies: Body[] = [];
      for (const { t, flight } of flights) {
        if (!flight) {
          t.fade();
          continue;
        }
        left++;
        bodies.push(flight.body);
        // They all go in the frame in which the landing has the last of them.
        t.taken = () => {
          if (--left === 0) flight.landing.leave(bodies, t.door, toss);
        };
      }
    }
  }

  private get door(): Point {
    return { x: this.inc.origin_x, y: window.innerHeight };
  }

  private fade() {
    const gone = this.el.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 160, easing: "ease-in", fill: "forwards" });
    gone.onfinish = () => this.finish();
  }

  /** The graphics card gave up. It goes on as a plain element. */
  lost() {
    if (!this.flight) return;
    this.flight = null;
    this.taken = null;
    this.handing = false;
    this.owner.stage.unwatch(this.watcher);
    this.picture = null;
    if (this.phase === "leaving") return this.finish();
    this.el.className = "thing";
    this.press = null;
    this.appear();
  }

  private finish() {
    if (this.phase === "gone") return;
    this.phase = "gone";
    window.clearTimeout(this.timer);
    const { stage } = this.owner;
    stage.unwatch(this.watcher);
    if (this.end?.preview && !this.handed) void call("preview_drop", { label: this.end.preview });
    if (this.flight && !this.flight.body.gone) this.flight.landing.forget(this.flight.body);
    this.flight = null;
    stage.drop(this.picture);
    this.picture = null;
    this.el.remove();
    this.tag.remove();
    this.owner.gone(this);
  }

  // ----- the pointer ----------------------------------------------------------

  /** The part of the screen that takes clicks. */
  get bounds(): Rect | null {
    if (this.phase === "hanging") return this.rect;
    if (this.phase !== "lying" || this.handed) return null;
    const tag = this.tag.classList.contains("is-on") ? this.tag.offsetHeight : 0;
    return { ...this.rect, height: this.rect.height + tag };
  }

  hover(over: boolean) {
    if (over === this.over) return;
    this.over = over;
    const path = this.end?.ok ? this.end.path : null;
    if (path && this.phase === "lying" && this.end?.action === "saved") this.say(over ? "Show in folder" : this.end.subtitle);
  }

  isAt(at: Element | null): boolean {
    return at !== null && this.el.contains(at);
  }

  private listen() {
    const { el } = this;
    if (!toldPointer) {
      el.addEventListener("pointerenter", () => this.hover(true));
      el.addEventListener("pointerleave", () => this.hover(false));
    }
    el.addEventListener("pointerdown", (event) => {
      if (event.button !== 0 || this.handed || (this.phase !== "lying" && this.phase !== "hanging")) return;
      const at = { x: event.clientX, y: event.clientY };
      this.press = { id: event.pointerId, from: at, at, last: event.timeStamp, vx: 0, vy: 0, moved: false };
      el.setPointerCapture(event.pointerId);
    });
    el.addEventListener("pointermove", (event) => {
      const p = this.press;
      if (!p || event.pointerId !== p.id) return;
      const at = { x: event.clientX, y: event.clientY };
      const dt = Math.max(1, event.timeStamp - p.last) / 1000;
      const blend = 1 - Math.exp(-dt / 0.03);
      p.vx += ((at.x - p.at.x) / dt - p.vx) * blend;
      p.vy += ((at.y - p.at.y) / dt - p.vy) * blend;
      p.at = at;
      p.last = event.timeStamp;
      if (!p.moved && Math.hypot(at.x - p.from.x, at.y - p.from.y) > SLOP && this.phase === "lying") {
        p.moved = true;
        this.pickUp(p.from);
      }
      if (p.moved) this.carry(at);
    });
    const release = (event: PointerEvent) => {
      const p = this.press;
      if (!p || event.pointerId !== p.id) return;
      this.press = null;
      // On a Mac the window took the keyboard with the press.
      void call("overlay_let_go");
      if (!p.moved) {
        if (event.type === "pointerup") this.click();
        return;
      }
      // A hand that stopped before it let go did not throw.
      const [vx, vy] = event.timeStamp - p.last < 80 ? [p.vx, p.vy] : [0, 0];
      if (Math.hypot(vx, vy) > TOSS) this.leave({ x: vx, y: vy });
      else this.putDown(vx, vy);
    };
    el.addEventListener("pointerup", release);
    el.addEventListener("pointercancel", release);
  }

  private click() {
    // Its window is on the way, and a click on that says more.
    if (this.phase === "lying" && this.end?.action === "previewed") return this.carryOn();
    if (this.end?.ok && this.end.path) void call("reveal", { path: this.end.path });
    this.leave();
  }

  private pickUp(from: Point) {
    window.clearTimeout(this.timer);
    this.say("");
    const flight = this.takeBack();
    this.phase = "held";
    this.onTop();
    this.owner.changed();
    if (!flight) return;
    this.taken = () => {
      flight.landing.grab(flight.body, from.x, from.y);
      if (this.press) flight.landing.drag(flight.body, this.press.at.x, this.press.at.y);
    };
  }

  private carry(at: Point) {
    if (this.phase !== "held") return;
    if (this.flight) {
      if (!this.taken) this.flight.landing.drag(this.flight.body, at.x, at.y);
      return stir(this.owner.stage);
    }
    const from = this.press?.from ?? at;
    this.el.style.translate = `${at.x - from.x}px ${at.y - from.y}px`;
  }

  /** It lies down where it is, inside the screen. From now on it stays there. */
  private putDown(vx: number, vy: number) {
    if (this.phase !== "held") return;
    this.kept = true;
    const { flight } = this;
    const { width, height } = this.rect;
    const inside = (x: number, y: number): Point => ({
      x: snap(Math.max(EDGE.side, Math.min(x, window.innerWidth - width - EDGE.side))),
      y: snap(Math.max(EDGE.top, Math.min(y, window.innerHeight - height - EDGE.bottom))),
    });
    if (!flight) {
      const [dx, dy] = (this.el.style.translate || "0px 0px").split(" ").map(parseFloat);
      Object.assign(this.rect, inside(this.rect.x + dx, this.rect.y + (dy || 0)));
      this.el.style.translate = "";
      this.place();
      this.phase = "lying";
      this.owner.changed();
      return this.carryOn();
    }
    if (this.taken) {
      // Let go of before the landing even had it.
      this.taken();
      this.taken = null;
    }
    const at = flight.landing.where(flight.body);
    Object.assign(this.rect, inside(at.x + vx * 0.12 - width / 2, at.y + vy * 0.12 - height / 2));
    flight.landing.drop(flight.body, this.middle, vx, vy);
    this.phase = "flying";
    this.owner.changed();
  }
}
