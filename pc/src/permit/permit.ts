// What stands next to System Settings while a Mac wants to be told that Fling is
// allowed something: a pocket with Fling itself in it, to be thrown onto the list
// there.
//
// permit.rs keeps this window next to the other one, finds out when it is done and
// starts the real drag, which macOS runs. From then on the page hears nothing of
// the pointer until it is told that it was let go.

import "@fontsource-variable/gabarito";
import "../tokens.css";
import "./permit.css";
import icon from "../../app-icon.svg?url";
import { call, inTauri, on, reducedMotion } from "../bridge";
import { type Cloths, DAY, Rope, Sheet, YELLOW_FRONT } from "../cloth/cloth";
import { INK, sheet, YELLOW } from "../cloth/faces";
import { worldOn } from "../cloth/flat";
import type { Texture } from "../cloth/gl";

type Kind = "screen" | "apps";
interface Say {
  kind: Kind;
  towards: "up" | "left" | "right" | "inside";
  state: "hangs" | "allowed";
}

const WHY: Record<Kind, string> = {
  screen: "Then things can land on what is on your screen.",
  apps: "Then a grab can take links, and a pull what you selected.",
};
/** Where the list is, as a lean. */
const TOWARDS = { up: 0.05, left: -0.17, right: 0.17, inside: 0.05 } as const;

const SIDE = 108;
const LIP_Y = 98;
const SLACK = 14;
/** How much of it is behind the lip. */
const HIDDEN = 16;
/** How far the pointer goes before it is a throw and not a click. */
const SLOP = 5;
/** Between two reminders of where to. */
const EVERY = 2.6;
/** The list may want a password. After this long it was not that. */
const LET_GO = 14_000;

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const card = $("card");
const me = $<HTMLButtonElement>("me");
const title = $("say");
const why = $("why");

let world: Cloths;
let rope: Rope;
let self: Sheet | null = null;
let now: Say = { kind: "screen", towards: "up", state: "hangs" };
let taken: { id: number; x: number; y: number } | null = null;
let away = false;
let frame = 0;
let last = 0;
let sinceHop = 0;
let back: number | undefined;

function words(heading: string, small: string) {
  if (title.textContent !== heading) title.textContent = heading;
  if (why.textContent !== small) why.textContent = small;
}

function write() {
  card.classList.toggle("is-allowed", now.state === "allowed");
  if (now.state === "allowed") words("Got it", now.kind === "screen" ? "Back in a second." : "Off you go.");
  else if (away) words("Let go over the list", "Your Mac may want your password.");
  else words("Throw me onto that list", WHY[now.kind]);
}

/** Its own icon, as cloth. The ground is yellow already, so the two colours of the
 *  icon change places. */
async function flag(): Promise<HTMLCanvasElement> {
  const picture = new Image();
  picture.src = icon;
  await picture.decode();
  const { face, brush } = sheet(SIDE, SIDE, 3);
  brush.fillStyle = YELLOW;
  brush.fillRect(0, 0, SIDE, SIDE);
  brush.drawImage(picture, 0, 0, SIDE, SIDE);
  const { width, height } = face.canvas;
  const all = brush.getImageData(0, 0, width, height);
  const rgb = (hex: string) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
  const [from, to] = [rgb(INK), rgb(YELLOW)];
  for (let i = 0; i < all.data.length; i += 4) {
    const ink = 1 - (all.data[i] - from[0]) / (to[0] - from[0]);
    for (let c = 0; c < 3; c++) all.data[i + c] = from[c] + (to[c] - from[c]) * ink;
  }
  brush.putImageData(all, 0, 0);
  return face.canvas;
}

let front: Texture;
function stand(falls: boolean) {
  if (self) return;
  self = new Sheet({ width: SIDE, height: SIDE, front, bare: true }, rope, 7);
  self.stands = true;
  self.z = 34;
  self.weight = 1500;
  self.deep.jump(HIDDEN);
  if (falls && !reducedMotion.matches) self.fall(0);
  else self.hang(0);
  world.sheets.push(self);
  wake();
}

/** Up a little and over to where it wants to go, and back. */
function hop() {
  if (!self || reducedMotion.matches) return;
  self.deep.v -= 420;
  self.lean.v += TOWARDS[now.towards] * 26;
  rope.hit(world.width / 2, 60, 240);
}

/** It is in the hand now, which macOS draws. */
function takeOff() {
  if (!self) return;
  self.dead = true;
  self = null;
  rope.hit(world.width / 2, 70, -620);
  away = true;
  write();
  wake();
}

function letGo(dropped: boolean) {
  taken = null;
  window.clearTimeout(back);
  const again = () => {
    away = false;
    if (now.state === "hangs") write();
    stand(true);
  };
  if (dropped) back = window.setTimeout(again, LET_GO);
  else again();
}

function tick(time: number) {
  frame = requestAnimationFrame(tick);
  // A frame can carry an earlier time than the clock had when it was asked for.
  const dt = Math.min(0.034, Math.max(0, time - last) / 1000 || 0.016);
  last = time;
  sinceHop += dt;
  if (self && !taken && sinceHop > EVERY && now.state === "hangs") {
    sinceHop = 0;
    hop();
  }
  world.step(dt);
  world.draw(Math.min(3, window.devicePixelRatio || 1));
}

function wake() {
  if (frame) return;
  last = performance.now();
  frame = requestAnimationFrame(tick);
}

function show(next: Say) {
  const before = now;
  now = next;
  card.style.setProperty("--from", next.towards === "up" ? "-28px" : "28px");
  if (card.classList.contains("is-away")) {
    requestAnimationFrame(() => card.classList.remove("is-away"));
    sinceHop = EVERY - 1.1;
  }
  if (next.state === "allowed" && before.state !== "allowed") {
    window.clearTimeout(back);
    if (self) hop();
    else stand(true);
  }
  write();
}

me.setAttribute("aria-label", "Fling. Drag it onto the list in System Settings, or press to have your Mac ask");
me.addEventListener("pointerdown", (event) => {
  if (!self || event.button !== 0) return;
  const at = self.near(event.clientX, event.clientY);
  if (at < 0) return;
  me.setPointerCapture(event.pointerId);
  taken = { id: event.pointerId, x: event.clientX, y: event.clientY };
  self.hold(at, event.clientX, event.clientY);
  wake();
});
me.addEventListener("pointermove", (event) => {
  if (!taken || taken.id !== event.pointerId || !self) return;
  self.carry(event.clientX, event.clientY);
  if (Math.hypot(event.clientX - taken.x, event.clientY - taken.y) < SLOP) return;
  taken = null;
  takeOff();
  if (inTauri) void call("permit_drag");
});
const put = () => {
  taken = null;
  if (self?.state === "held") self.release();
};
me.addEventListener("pointerup", put);
me.addEventListener("pointercancel", put);
// Also what the keyboard and a screen reader do. macOS then asks by itself.
me.addEventListener("click", () => {
  if (self) void call("permit_ask");
});
$("close").addEventListener("click", () => void call("permit_close"));
window.addEventListener("contextmenu", (event) => event.preventDefault());

async function start() {
  card.classList.add("is-away");
  const cloth = await flag();
  world = worldOn($<HTMLCanvasElement>("cloth"), window.innerWidth, window.innerHeight, DAY);
  front = world.texture(cloth);
  rope = new Rope(window.innerWidth, LIP_Y);
  rope.slack = SLACK;
  rope.jump(LIP_Y);
  world.pocket = { lip: rope, ...YELLOW_FRONT };
  stand(false);
  write();
  await on<Say>("permit", show);
  await on<boolean>("permit-let-go", letGo);
  if (inTauri) {
    // It was told where it stands before this page was listening.
    const said = await call<Say | null>("permit_now");
    if (said) show(said);
    return;
  }
  // A plain browser: the states can be looked at one by one.
  const lab = { show, takeOff, letGo, world, rope };
  Object.assign(window, { lab });
  show(now);
}

void start();
