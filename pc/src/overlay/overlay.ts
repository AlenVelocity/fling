// The overlay page: one per monitor, see-through and click-through.
//
//   - what is thrown, from its flight to its exit (thing.ts, stage.ts, landings/)
//   - the marks of aiming, calibrating and grabbing (marks.ts)
//   - what is pulled off the screen to the phone (away.ts)
// This file takes the app's events and hands them on.

import "@fontsource-variable/gabarito";
import "../tokens.css";
import "./overlay.css";
import { call, inTauri, on, pictureUrl, reducedMotion, windowLabel } from "../bridge";
import { face, lettersReady, sizeOf, type FaceInfo } from "../cloth/faces";
import { named, type LandingName } from "../landings";
import type { Point, Rect } from "../landings/landing";
import { Away } from "./away";
import { Marks, type GrabAim, type GrabTarget } from "./marks";
import { pictureSize, sheetScale } from "./place";
import { Stage } from "./stage";
import { takeStill, wideColours } from "./still";
import { Thing, type Incoming, type Kind, type Settled } from "./thing";

export type { Incoming, Settled } from "./thing";

export interface Progress {
  key: string;
  received: number;
  size: number;
}

/** Where the phone points, and how a throw would arrive. */
export interface Aim extends Point {
  landing?: string;
}

/** Something on its way to the phone. */
export interface Lifted {
  kind: Kind;
  title: string;
  subtitle: string;
  /** All the words of a text, or the whole of a link. */
  text?: string;
  /** Its picture, for `pictureUrl`. */
  picture: number | string | null;
}

export interface Liftoff extends Point {
  items: Lifted[];
  /** Where the phone is, as an x in this window. */
  origin_x: number;
}

export interface GrabTake {
  rect: Rect;
  /** The pixels that were taken, when it was a picture of the screen, with the
   *  part of the screen around them. */
  picture: number | string | null;
  /** What `picture` shows. */
  around: Rect | null;
  /** What it was, when it was a link or a file. */
  item: Lifted | null;
  origin_x: number;
}

const root = document.getElementById("stage") as HTMLElement;
const pile = document.createElement("div");
pile.className = "things";
root.append(pile);
const things = new Map<string, Thing>();
/** Things that are still being drawn, so their news can wait for them. */
const coming = new Map<string, Promise<void>>();
let display = 0;
let leaving = 0;

const stage = new Stage(
  root,
  (wanted) => (inTauri ? takeStill(display, { ...wanted, busy: wanted.busy || marks.busy || away.busy }) : import("./demo").then((demo) => demo.still())),
  () => {
    for (const thing of [...things.values()]) thing.lost();
  },
);
const marks = new Marks(root, maybeIdle);
const away = new Away(root, maybeIdle);

// ----- throws ---------------------------------------------------------------

/** All of them, the lowest first. */
const upward = () => [...things.values()].sort((a, b) => a.order - b.order);
const overlap = (a: Rect, b: Rect) => a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height;

const owner = {
  stage,
  root: pile,
  front: root,
  changed() {
    stage.around(upward().flatMap((t) => (t.phase === "lying" && t.picture ? [{ picture: t.picture, at: t.middle }] : [])));
    reportRegions();
  },
  /** Nothing leaves from under something else. A pile whose time is up goes all at
   *  once, as soon as that of its top one is. */
  partings() {
    const going = new Set<Thing>();
    const all = upward().reverse();
    for (const t of all) {
      const free = all.every((o) => o.order <= t.order || going.has(o) || ["leaving", "gone", "coming"].includes(o.phase) || !overlap(o.rect, t.rect));
      if (t.due && free) going.add(t);
    }
    if (going.size > 0) void Thing.leaveTogether([...going].reverse());
  },
  tooEarly: (thing: Thing) => [...things.values()].some((o) => o.order < thing.order && o.inTheAir && overlap(o.rect, thing.rect)),
  gone(thing: Thing) {
    if (things.get(thing.key) === thing) things.delete(thing.key);
    owner.changed();
    owner.partings();
    stage.rest();
    maybeIdle();
  },
};

function onIncoming(inc: Incoming) {
  cancelIdle();
  chosen = named(inc.landing);
  const thing = new Thing(inc, chosen, owner);
  things.set(inc.key, thing);
  const others = (): Rect[] => [
    ...[...things.values()].filter((t) => t !== thing && !["coming", "leaving", "gone"].includes(t.phase)).map((t) => t.rect),
    ...(inc.taken ?? []),
  ];
  const ready = thing.come(others).catch((error) => {
    console.error("[fling] a throw could not be shown", error);
    things.delete(inc.key);
    maybeIdle();
  });
  coming.set(inc.key, ready);
  void ready.finally(() => coming.delete(inc.key));
}

async function onProgress(p: Progress) {
  await coming.get(p.key);
  if (p.size > 0) things.get(p.key)?.progress(Math.min(p.received / p.size, 1));
}

async function onSettled(s: Settled) {
  await coming.get(s.key);
  const thing = things.get(s.key);
  // It was thrown before this page was there.
  if (!thing) return maybeIdle();
  await thing.settle(s);
}

/** Where the pointer is, on a Mac, where this page does not see it move. */
function onPointer(p: Point | null) {
  const at = p && document.elementFromPoint(p.x, p.y);
  for (const thing of things.values()) thing.hover(thing.isAt(at));
}

// ----- marks ----------------------------------------------------------------

/** How the next throw will arrive, as far as this page knows. */
let chosen: LandingName = "silk";

function onAim(p: Aim) {
  cancelIdle();
  marks.aimAt(p);
  if (p.landing) chosen = named(p.landing);
  // Somebody is about to throw.
  if (!reducedMotion.matches) stage.warm(chosen);
}

function onGrabAim(event: GrabAim) {
  cancelIdle();
  marks.grabAim(event);
  if (!reducedMotion.matches) away.warm();
}

function onCalibrate(state: { on: boolean }) {
  cancelIdle();
  marks.calibrate(state.on);
}

/** The app is about to photograph the screen. Say so once every mark is off it
 *  and that has been painted. */
function onGrabClear(event: { request: number }) {
  marks.wipe();
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      void call("overlay_grab_cleared", { request: event.request });
    }),
  );
}

// ----- to the phone ---------------------------------------------------------

async function loaded(picture: number | string | null): Promise<HTMLImageElement | null> {
  if (picture === null) return null;
  const image = new Image();
  image.crossOrigin = "anonymous";
  image.src = await pictureUrl(picture);
  return image.decode().then(
    () => (image.naturalWidth > 0 ? image : null),
    () => null,
  );
}

/** What something looks like that is not a piece of the screen. */
async function sheetOf(item: Lifted): Promise<HTMLCanvasElement> {
  const density = window.devicePixelRatio || 1;
  const image = await loaded(item.picture);
  let info: FaceInfo;
  if (image && item.kind === "image") {
    const [w, h] = sizeOf(image);
    const [width, height] = pictureSize(w / h, Math.max(w, h));
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(width * density);
    canvas.height = Math.round(height * density);
    const brush = canvas.getContext("2d") as CanvasRenderingContext2D;
    brush.imageSmoothingQuality = "high";
    brush.drawImage(image, 0, 0, canvas.width, canvas.height);
    return canvas;
  }
  if (item.kind === "text") info = { kind: "text", text: item.text || item.title };
  else if (item.kind === "url") info = { kind: "url", url: item.text || item.title + item.subtitle };
  else if (item.kind === "folder") info = { kind: "folder", name: item.title, note: item.subtitle };
  else info = { kind: "file", name: item.title, size: item.subtitle };
  return face(info, { density: density * sheetScale() }).canvas;
}

/** Runs something that ends up on its way to the phone, and keeps the window
 *  open until it does. */
function sending(work: () => Promise<void>) {
  cancelIdle();
  leaving++;
  void work()
    .catch((error) => console.error("[fling] could not show what was taken", error))
    .finally(() => {
      leaving--;
      maybeIdle();
    });
}

function onLiftoff(event: Liftoff) {
  if (reducedMotion.matches) return maybeIdle();
  event.items.slice(0, 5).forEach((item, i) => {
    sending(async () => {
      const wait = new Promise((r) => setTimeout(r, i * 70));
      const canvas = await sheetOf(item);
      await wait;
      const density = window.devicePixelRatio || 1;
      const width = canvas.width / density;
      const height = canvas.height / density;
      const x = event.x - width / 2 + i * 26;
      const y = event.y - height / 2 - i * 14;
      away.take({ canvas, rect: { x, y, width, height }, piece: false }, event.origin_x ?? window.innerWidth / 2);
    });
  });
}

function onGrabTake(event: GrabTake) {
  marks.unwipe();
  const door = event.origin_x ?? window.innerWidth / 2;
  const { rect, item } = event;
  if (reducedMotion.matches) return maybeIdle();
  if (event.picture !== null) {
    sending(async () => {
      const image = await loaded(event.picture);
      if (!image) return;
      // Only the pixels that were inside the frame.
      const around = event.around ?? rect;
      const k = image.naturalWidth / around.width;
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(rect.width * k));
      canvas.height = Math.max(1, Math.round(rect.height * k));
      canvas.getContext("2d", { colorSpace: wideColours ? "display-p3" : "srgb" })?.drawImage(image, Math.round((around.x - rect.x) * k), Math.round((around.y - rect.y) * k));
      away.take({ canvas, rect, piece: true }, door);
    });
  } else if (item) {
    onLiftoff({
      x: Math.min(Math.max(rect.x + rect.width / 2, 0), window.innerWidth),
      y: Math.min(Math.max(rect.y + rect.height / 2, 0), window.innerHeight),
      items: [item],
      origin_x: door,
    });
  }
}

// ----- telling the app what is on screen ------------------------------------

/** What should take clicks; everything else stays click-through. While something
 *  is being carried the whole monitor is, or a quick hand would drop it. */
function reportRegions() {
  const all = [...things.values()];
  const rects = all.some((t) => t.phase === "held")
    ? [{ x: 0, y: 0, width: window.innerWidth, height: window.innerHeight }]
    : all.map((t) => t.bounds).filter((r) => r !== null);
  void call("overlay_regions", { display, rects });
}

let idleTimer: number | undefined;

function cancelIdle() {
  window.clearTimeout(idleTimer);
}

function empty(): boolean {
  return things.size === 0 && coming.size === 0 && leaving === 0 && !marks.busy && !away.busy;
}

/** With nothing left to draw, ask the app to hide this window. */
function maybeIdle() {
  cancelIdle();
  if (!empty()) return;
  // The thing is gone, but what it did to the screen may still be healing.
  if (!stage.quiet) return stage.whenQuiet(maybeIdle);
  idleTimer = window.setTimeout(() => {
    if (empty() && stage.quiet) void call("overlay_idle", { display });
  }, 500);
}

// ----- start ----------------------------------------------------------------

async function start() {
  await lettersReady();
  if (!inTauri) {
    const demo = await import("./demo");
    demo.run({
      onIncoming,
      onProgress,
      onSettled,
      onAim,
      onAimOff: () => marks.aimOff(),
      onCalibrate,
      onLiftoff,
      onGrabAim,
      onGrabTarget: (t) => marks.grabTarget(t),
      onGrabClear,
      onGrabTake,
      stage,
      things,
    });
    return;
  }

  // "overlay-<generation>-<display id>"
  const label = await windowLabel();
  display = Number(label.split("-").pop()) || 0;

  await on<Incoming>("incoming", onIncoming);
  await on<Progress>("progress", onProgress);
  await on<Settled>("settled", onSettled);
  await on<Point | null>("pointer", onPointer);
  await on<Aim>("aim", onAim);
  await on<null>("aim-off", () => marks.aimOff());
  await on<{ on: boolean }>("calibrate", onCalibrate);
  await on<Liftoff>("liftoff", onLiftoff);
  await on<GrabAim>("grab-aim", onGrabAim);
  await on<GrabTarget>("grab-target", (t) => marks.grabTarget(t));
  await on<null>("grab-off", () => marks.grabOff());
  await on<{ request: number }>("grab-clear", onGrabClear);
  await on<GrabTake>("grab-take", onGrabTake);
  await call("overlay_ready");
}

void start();
