// The overlay page: one per monitor, see-through and click-through.
//
// It draws four things, all described in DESIGN.md:
//   - a card for each throw, from its flight to its exit
//   - a marker where the phone is pointing
//   - a target during calibration
//   - a ghost card lifting off when the phone pulls the clipboard
//   - an outline around what the phone would grab, or the box it is drawing

import "@fontsource-variable/gabarito";
import "../tokens.css";
import "./overlay.css";
import { call, inTauri, on, reducedMotion, windowLabel } from "../bridge";

type Kind = "text" | "url" | "image" | "file";

export interface Incoming {
  key: string;
  kind: Kind;
  title: string;
  subtitle: string;
  /** Where to land, in this window's CSS pixels. */
  x: number;
  y: number;
  /** Where the person sits, as an x in this window. May lie outside it. */
  origin_x: number;
  /** 0 to 1, how hard the flick was. */
  speed: number;
}

export interface Progress {
  key: string;
  received: number;
  size: number;
}

interface Rect {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface Settled {
  key: string;
  ok: boolean;
  action: "copied" | "opened" | "saved" | "previewed";
  title: string | null;
  subtitle: string;
  path: string | null;
  /** For a picture: where its preview window will sit, and that window. */
  rect: Rect | null;
  preview: string | null;
}

interface Vec {
  x: number;
  y: number;
}

interface Card {
  key: string;
  kind: Kind;
  flyer: HTMLElement;
  body: HTMLElement;
  far: HTMLElement;
  near: HTMLElement;
  title: HTMLElement;
  sub: HTMLElement;
  ring: SVGSVGElement | null;
  ringFill: SVGCircleElement | null;
  width: number;
  height: number;
  phase: "flying" | "landing" | "resting" | "gone";
  // Flight: a quadratic curve from `from` through `bend` to `to` (centres).
  from: Vec;
  bend: Vec;
  to: Vec;
  startedAt: number;
  duration: number;
  speed: number;
  // Landing springs.
  squash: number;
  squashVelocity: number;
  angle: number;
  angleVelocity: number;
  restAngle: number;
  // What happens after the landing.
  settled: Settled | null;
  path: string | null;
  leaveTimer: number | undefined;
}

const stage = document.getElementById("stage") as HTMLElement;
const cards = new Map<string, Card>();
let display = 0;

// ----- tuning ---------------------------------------------------------------
// The numbers that decide how a throw feels on the PC. DESIGN.md gives the
// reasons; change them here.

const FLIGHT_SLOWEST_MS = 760; // a flick that barely cleared the threshold
const FLIGHT_FASTEST_MS = 420; // the hardest flick
const DEPTH_START = 1.2; // the card starts closer to the eye and shrinks to 1
const STRETCH_LONG = 0.12; // extra length along the travel at full speed
const STRETCH_NARROW = 0.05; // lost width at full speed
const MAX_TILT_DEG = 22; // how far the card leans into its path
const SQUASH_KICK = 2.8; // impulse on landing; peaks near 6% squash
const SQUASH_STIFFNESS = 520;
const SQUASH_DAMPING = 28; // damping ratio about 0.6: one small rebound
const TILT_STIFFNESS = 260;
const TILT_DAMPING = 22;
const REST_TILT_DEG = 2.2; // a tossed note never lands square
const EDGE_MARGIN = 16;

// Add ?slow=4 to the page address to watch everything at a quarter speed.
// It is the quickest way to see what a spring or a curve is really doing.
const SLOW = Math.max(1, Number(new URLSearchParams(location.search).get("slow")) || 1);

const STAY_MS: Record<Settled["action"], number> = {
  copied: 4200,
  opened: 1700,
  saved: 5200,
  previewed: 0,
};
const STAY_AFTER_HOVER_MS = 1600;
const STAY_FAILED_MS = 5200;

// ----- pictograms -----------------------------------------------------------

const ICON_LINK =
  '<svg viewBox="0 0 20 20"><path d="M8.6 11.4a3 3 0 0 0 4.24 0l2.4-2.4a3 3 0 0 0-4.24-4.24l-.9.9"/><path d="M11.4 8.6a3 3 0 0 0-4.24 0l-2.4 2.4a3 3 0 0 0 4.24 4.24l.9-.9"/></svg>';
const ICON_FILE =
  '<svg viewBox="0 0 20 20"><path d="M6 2.5h5l4.5 4.5v9A1.5 1.5 0 0 1 14 17.5H6A1.5 1.5 0 0 1 4.5 16V4A1.5 1.5 0 0 1 6 2.5z"/><path d="M11 2.5V7h4.5"/></svg>';
const ICON_IMAGE =
  '<svg viewBox="0 0 20 20"><rect x="2.5" y="3.5" width="15" height="13" rx="2.5"/><circle cx="7" cy="8" r="1.4"/><path d="M3 14.5l4.2-3.7 3 2.6 2.6-2.1 4.2 3.7"/></svg>';

/** The yellow tag on the left of a card: what kind of thing this is. */
function tagFor(kind: Kind, title: string): { html: string; letters: boolean } {
  if (kind === "url") return { html: ICON_LINK, letters: false };
  if (kind === "image") return { html: ICON_IMAGE, letters: false };
  if (kind === "text") return { html: "Aa", letters: true };
  // A file shows its extension when it has a short one: PDF, ZIP, MP4.
  const dot = title.lastIndexOf(".");
  const ext = dot > 0 ? title.slice(dot + 1) : "";
  if (/^[a-z0-9]{1,4}$/i.test(ext)) return { html: escapeHtml(ext.toUpperCase()), letters: false };
  return { html: ICON_FILE, letters: false };
}

function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
}

// ----- building a card ------------------------------------------------------

function buildCard(inc: Incoming): Card {
  const flyer = document.createElement("div");
  flyer.className = "flyer";

  const body = document.createElement("div");
  body.className = `card card--${inc.kind}`;

  const far = document.createElement("div");
  far.className = "card__shadow card__shadow--far";
  const near = document.createElement("div");
  near.className = "card__shadow card__shadow--near";

  const tag = document.createElement("div");
  const tagContent = tagFor(inc.kind, inc.title);
  tag.className = tagContent.letters ? "card__tag card__tag--letters" : "card__tag";
  tag.innerHTML = tagContent.html;

  const text = document.createElement("div");
  text.className = "card__text";
  const title = document.createElement("div");
  title.className = "card__title";
  title.textContent = inc.title;
  const sub = document.createElement("div");
  sub.className = "card__sub";
  sub.textContent = inc.subtitle;
  text.append(title, sub);

  body.append(far, near, tag, text);

  // Files and pictures can take a while; they get a progress ring.
  let ring: SVGSVGElement | null = null;
  let ringFill: SVGCircleElement | null = null;
  if (inc.kind === "file" || inc.kind === "image") {
    const svgNs = "http://www.w3.org/2000/svg";
    ring = document.createElementNS(svgNs, "svg");
    ring.setAttribute("viewBox", "0 0 22 22");
    ring.classList.add("card__ring");
    const track = document.createElementNS(svgNs, "circle");
    track.classList.add("track");
    ringFill = document.createElementNS(svgNs, "circle");
    ringFill.classList.add("fill");
    for (const circle of [track, ringFill]) {
      circle.setAttribute("cx", "11");
      circle.setAttribute("cy", "11");
      circle.setAttribute("r", "8.5");
    }
    const circumference = 2 * Math.PI * 8.5;
    ringFill.style.strokeDasharray = `${circumference}`;
    ringFill.style.strokeDashoffset = `${circumference}`;
    ring.append(track, ringFill);
    body.append(ring);
  }

  flyer.append(body);
  // Keep it off screen and unseen until it has been measured and placed.
  flyer.style.opacity = "0";
  stage.append(flyer);

  const width = body.offsetWidth;
  const height = body.offsetHeight;

  const to = freeSpot(clampToStage({ x: inc.x, y: inc.y }, width, height), width, height);

  // Come in over the bottom edge, from the side the person is sitting on.
  const stageWidth = window.innerWidth;
  const stageHeight = window.innerHeight;
  const seat = Math.min(Math.max(inc.origin_x, 0), stageWidth);
  const from: Vec = {
    x: to.x + (seat - to.x) * 0.38,
    y: stageHeight + height * DEPTH_START,
  };
  // Bend the path a little, away from the straight line, so it reads as an
  // arc. The bend is to the outside of the turn toward the target.
  const dx = to.x - from.x;
  const dy = to.y - from.y;
  const length = Math.hypot(dx, dy) || 1;
  const side = dx >= 0 ? -1 : 1;
  const bend: Vec = {
    x: from.x + dx * 0.5 + (-dy / length) * length * 0.09 * side,
    y: from.y + dy * 0.5 + (dx / length) * length * 0.09 * side,
  };

  const speed = Math.min(Math.max(inc.speed, 0), 1);
  // A longer flight takes a little longer, within the limits.
  const distanceFactor = Math.min(Math.max(length / stageHeight, 0.55), 1.15);
  const duration = (FLIGHT_SLOWEST_MS + (FLIGHT_FASTEST_MS - FLIGHT_SLOWEST_MS) * speed) * distanceFactor * SLOW;

  return {
    key: inc.key,
    kind: inc.kind,
    flyer,
    body,
    far,
    near,
    title,
    sub,
    ring,
    ringFill,
    width,
    height,
    phase: "flying",
    from,
    bend,
    to,
    startedAt: performance.now(),
    duration,
    speed,
    squash: 0,
    squashVelocity: 0,
    angle: 0,
    angleVelocity: 0,
    restAngle: (Math.random() * 2 - 1) * REST_TILT_DEG,
    settled: null,
    path: null,
    leaveTimer: undefined,
  };
}

function clampToStage(p: Vec, width: number, height: number): Vec {
  const halfW = width / 2 + EDGE_MARGIN;
  const halfH = height / 2 + EDGE_MARGIN;
  return {
    x: Math.min(Math.max(p.x, halfW), Math.max(halfW, window.innerWidth - halfW)),
    y: Math.min(Math.max(p.y, halfH), Math.max(halfH, window.innerHeight - halfH)),
  };
}

/** Moves a landing spot up until it no longer covers a card already there. */
function freeSpot(wanted: Vec, width: number, height: number): Vec {
  const spot = { ...wanted };
  for (let tries = 0; tries < 8; tries++) {
    const blocker = [...cards.values()].find(
      (c) =>
        c.phase !== "gone" &&
        Math.abs(c.to.x - spot.x) < (c.width + width) / 2 + 8 &&
        Math.abs(c.to.y - spot.y) < (c.height + height) / 2 + 8,
    );
    if (!blocker) break;
    const up = blocker.to.y - (blocker.height + height) / 2 - 10;
    // No room above: go below the original spot instead.
    spot.y = up - height / 2 > EDGE_MARGIN ? up : blocker.to.y + (blocker.height + height) / 2 + 10;
  }
  return spot;
}

// ----- the flight -----------------------------------------------------------

/** Position along the flight: fast out of the hand, slowing all the way, but
 *  still moving a little when it arrives so that it lands instead of parking. */
function travel(t: number): number {
  return 0.86 * (1 - Math.pow(1 - t, 3)) + 0.14 * t;
}
/** Speed along the flight, 1 at release. */
function travelSpeed(t: number): number {
  return (0.86 * 3 * Math.pow(1 - t, 2) + 0.14) / (0.86 * 3 + 0.14);
}

function place(card: Card, centre: Vec, angleDeg: number, depth: number, stretchX: number, stretchY: number) {
  const x = centre.x - card.width / 2;
  const y = centre.y - card.height / 2;
  card.flyer.style.transform = `translate3d(${x.toFixed(2)}px, ${y.toFixed(2)}px, 0) rotate(${angleDeg.toFixed(3)}deg) scale(${depth.toFixed(4)})`;
  card.body.style.transform = `scale(${stretchX.toFixed(4)}, ${stretchY.toFixed(4)})`;
}

function stepFlight(card: Card, now: number) {
  const t = Math.min((now - card.startedAt) / card.duration, 1);
  const e = travel(t);
  const u = 1 - e;

  // Point on the curve and the direction of travel there.
  const centre: Vec = {
    x: u * u * card.from.x + 2 * u * e * card.bend.x + e * e * card.to.x,
    y: u * u * card.from.y + 2 * u * e * card.bend.y + e * e * card.to.y,
  };
  const heading: Vec = {
    x: 2 * u * (card.bend.x - card.from.x) + 2 * e * (card.to.x - card.bend.x),
    y: 2 * u * (card.bend.y - card.from.y) + 2 * e * (card.to.y - card.bend.y),
  };

  const pace = travelSpeed(t); // 1 at release, near 0 on arrival
  // Lean into the path while moving fast; ease toward the resting tilt.
  const lean = Math.max(-MAX_TILT_DEG, Math.min(MAX_TILT_DEG, (Math.atan2(heading.x, -heading.y) * 180) / Math.PI));
  const weight = Math.sqrt(pace);
  card.angle = lean * weight + card.restAngle * (1 - weight);

  const push = pace * (0.6 + 0.4 * card.speed);
  const depth = 1 + (DEPTH_START - 1) * (1 - e);
  place(card, centre, card.angle, depth, 1 - STRETCH_NARROW * push, 1 + STRETCH_LONG * push);

  // Fade in over the first few frames so it does not pop at the edge.
  card.flyer.style.opacity = Math.min(1, t * 9).toFixed(3);
  card.far.style.opacity = (1 - e).toFixed(3);
  card.near.style.opacity = e.toFixed(3);

  if (t >= 1) touchDown(card);
}

function touchDown(card: Card) {
  card.phase = "landing";
  card.squash = 0;
  card.squashVelocity = SQUASH_KICK * (0.6 + 0.4 * card.speed);
  card.angleVelocity = 0;
  card.far.style.opacity = "0";
  card.near.style.opacity = "1";
  ripple(card.to);
  void call("overlay_landed", { key: card.key });
}

function stepLanding(card: Card, dt: number) {
  // Two damped springs: the squash returning to 0, the tilt to its rest.
  card.squashVelocity += (-SQUASH_STIFFNESS * card.squash - SQUASH_DAMPING * card.squashVelocity) * dt;
  card.squash += card.squashVelocity * dt;
  card.angleVelocity += (-TILT_STIFFNESS * (card.angle - card.restAngle) - TILT_DAMPING * card.angleVelocity) * dt;
  card.angle += card.angleVelocity * dt;

  place(card, card.to, card.angle, 1, 1 + card.squash, 1 - card.squash);

  const still =
    Math.abs(card.squash) < 0.0015 &&
    Math.abs(card.squashVelocity) < 0.02 &&
    Math.abs(card.angle - card.restAngle) < 0.02 &&
    Math.abs(card.angleVelocity) < 0.2;
  if (still) rest(card);
}

function rest(card: Card) {
  card.phase = "resting";
  card.angle = card.restAngle;
  place(card, card.to, card.angle, 1, 1, 1);
  // From here on CSS owns the card's own transform (the press state).
  card.body.style.transform = "";
  card.flyer.classList.add("is-resting");
  if (card.settled) finish(card, card.settled);
  reportRegions();
}

function ripple(at: Vec) {
  if (reducedMotion.matches) return;
  const ring = document.createElement("div");
  ring.className = "ripple";
  stage.prepend(ring); // under the card
  const animation = ring.animate(
    [
      { transform: `translate3d(${at.x}px, ${at.y}px, 0) scale(0.45)`, opacity: 0.75 },
      { transform: `translate3d(${at.x}px, ${at.y}px, 0) scale(1.5)`, opacity: 0 },
    ],
    { duration: 420, easing: "cubic-bezier(0.23, 1, 0.32, 1)", fill: "forwards" },
  );
  animation.onfinish = () => ring.remove();
}

// ----- the animation loop ---------------------------------------------------

let frame = 0;
let lastFrameAt = 0;

function loop(now: number) {
  // A long gap (the window was just shown) must not become one huge step.
  const dt = Math.min((now - lastFrameAt) / 1000, 1 / 30) / SLOW;
  lastFrameAt = now;

  let busy = false;
  for (const card of cards.values()) {
    if (card.phase === "flying") {
      stepFlight(card, now);
      busy = true;
    } else if (card.phase === "landing") {
      stepLanding(card, dt);
      busy = true;
    }
  }
  if (stepAim(dt)) busy = true;

  frame = busy ? requestAnimationFrame(loop) : 0;
}

function wake() {
  if (frame) return;
  lastFrameAt = performance.now();
  frame = requestAnimationFrame(loop);
}

// ----- events from the app --------------------------------------------------

function onIncoming(inc: Incoming) {
  cancelIdle();
  cards.get(inc.key)?.flyer.remove();

  const card = buildCard(inc);
  cards.set(inc.key, card);

  if (reducedMotion.matches) {
    // No flight: the card fades in where it lands.
    card.phase = "landing";
    place(card, card.to, 0, 1, 1, 1);
    card.far.style.opacity = "0";
    card.near.style.opacity = "1";
    card.restAngle = 0;
    card.flyer.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 200, easing: "ease" });
    card.flyer.style.opacity = "1";
    void call("overlay_landed", { key: card.key });
    rest(card);
    return;
  }

  // The flight starts from the frame after the card was built, not from when
  // it was measured, so a slow first frame cannot eat the start of the arc.
  card.startedAt = performance.now();
  wake();
}

function onProgress(p: Progress) {
  const card = cards.get(p.key);
  if (!card?.ring || !card.ringFill || p.size <= 0) return;
  const circumference = 2 * Math.PI * 8.5;
  const done = Math.min(p.received / p.size, 1);
  card.ringFill.style.strokeDashoffset = `${circumference * (1 - done)}`;
  card.ring.classList.toggle("is-on", done < 1);
}

function onSettled(s: Settled) {
  const card = cards.get(s.key);
  if (!card) return;
  card.settled = s;
  // A result that arrives mid-flight waits for the landing.
  if (card.phase === "resting") finish(card, s);
}

/** The card has landed and the PC knows how the throw ended. */
function finish(card: Card, s: Settled) {
  card.ring?.classList.remove("is-on");
  card.path = s.path;

  if (s.ok && s.action === "previewed" && s.rect && s.preview) {
    growIntoPreview(card, s.rect, s.preview);
    return;
  }

  if (s.title) card.title.textContent = s.title;
  if (!s.ok) card.body.classList.add("card--failed");
  swapSubtitle(card, s.subtitle);

  const stay = s.ok ? STAY_MS[s.action] : STAY_FAILED_MS;
  scheduleLeave(card, stay);

  // A stored file can be clicked to find it; the subtitle says so on hover.
  if (s.ok && s.action === "saved" && s.path) {
    card.body.addEventListener("pointerenter", () => {
      window.clearTimeout(card.leaveTimer);
      swapSubtitle(card, "Show in folder");
    });
    card.body.addEventListener("pointerleave", () => {
      swapSubtitle(card, s.subtitle);
      scheduleLeave(card, STAY_AFTER_HOVER_MS);
    });
    card.body.addEventListener("click", () => {
      void call("reveal", { path: s.path });
      leave(card);
    });
  } else {
    card.body.addEventListener("pointerenter", () => window.clearTimeout(card.leaveTimer));
    card.body.addEventListener("pointerleave", () => scheduleLeave(card, STAY_AFTER_HOVER_MS));
    card.body.addEventListener("click", () => leave(card));
  }
  reportRegions();
}

function swapSubtitle(card: Card, text: string) {
  if (card.sub.textContent === text) return;
  card.sub.classList.add("is-swapping");
  window.setTimeout(() => {
    card.sub.textContent = text;
    card.sub.classList.remove("is-swapping");
  }, 150);
}

function scheduleLeave(card: Card, afterMs: number) {
  window.clearTimeout(card.leaveTimer);
  card.leaveTimer = window.setTimeout(() => leave(card), afterMs);
}

/** A toast leaves downward, the way it came. */
function leave(card: Card) {
  if (card.phase === "gone") return;
  card.phase = "gone";
  window.clearTimeout(card.leaveTimer);
  card.flyer.classList.remove("is-resting");
  card.flyer.classList.add("is-leaving");
  const x = card.to.x - card.width / 2;
  const y = card.to.y - card.height / 2 + 14;
  card.flyer.style.transform = `translate3d(${x}px, ${y}px, 0) rotate(${card.angle}deg) scale(0.96)`;
  reportRegions();
  window.setTimeout(() => remove(card), 220);
}

function remove(card: Card) {
  card.flyer.remove();
  if (cards.get(card.key) === card) cards.delete(card.key);
  reportRegions();
  maybeIdle();
}

/** A picture's blank card grows to the size and place of its preview window,
 *  then the real window takes over and the card steps aside. */
function growIntoPreview(card: Card, rect: Rect, preview: string) {
  card.phase = "gone";
  reportRegions();

  const scaleX = rect.width / card.width;
  const scaleY = rect.height / card.height;
  const x = rect.x + rect.width / 2 - card.width / 2;
  const y = rect.y + rect.height / 2 - card.height / 2;

  card.flyer.classList.remove("is-resting");
  card.flyer.classList.add("is-morphing");
  // Force the starting styles to apply before the transition's end state.
  void card.flyer.offsetWidth;
  card.flyer.style.transform = `translate3d(${x}px, ${y}px, 0) rotate(0deg) scale(1)`;
  card.body.style.transform = `scale(${scaleX}, ${scaleY})`;
  // Windows 11 rounds a window's corners at 8px. Scaling stretches a radius,
  // so divide it out to arrive at exactly that.
  card.body.style.borderRadius = `${8 / scaleX}px / ${8 / scaleY}px`;

  const grown = reducedMotion.matches ? 0 : 300;
  window.setTimeout(async () => {
    await call("preview_show", { label: preview });
    // Give the window a moment to paint before the stand-in fades.
    window.setTimeout(() => {
      card.flyer.classList.add("is-handed-over");
      window.setTimeout(() => remove(card), 160);
    }, 60);
  }, grown);
}

// ----- the aim marker -------------------------------------------------------

const aim = document.createElement("div");
aim.className = "aim";
stage.append(aim);
let aimTarget: Vec | null = null;
let aimShown: Vec | null = null;
let aimTimeout: number | undefined;

function onAim(p: Vec) {
  cancelIdle();
  stage.classList.remove("is-wiped");
  aimTarget = p;
  if (!aimShown) aimShown = { ...p };
  aim.classList.add("is-on");
  window.clearTimeout(aimTimeout);
  // PROTOCOL.md: the marker goes away after a second without an update.
  aimTimeout = window.setTimeout(onAimOff, 1000);
  wake();
}

function onAimOff() {
  window.clearTimeout(aimTimeout);
  aim.classList.remove("is-on");
  aimTarget = null;
  window.setTimeout(() => {
    if (!aimTarget) aimShown = null;
    maybeIdle();
  }, 160);
}

/** Glides the marker toward the latest aim. Returns true while it moves. */
function stepAim(dt: number): boolean {
  if (!aimTarget || !aimShown) return false;
  // Updates arrive 30 times a second and the hand shakes. Closing most of
  // the gap each frame hides both without making the marker feel late.
  const blend = reducedMotion.matches ? 1 : 1 - Math.exp(-dt * 26);
  aimShown.x += (aimTarget.x - aimShown.x) * blend;
  aimShown.y += (aimTarget.y - aimShown.y) * blend;
  aim.style.transform = `translate3d(${aimShown.x.toFixed(1)}px, ${aimShown.y.toFixed(1)}px, 0)`;
  return true;
}

// ----- the calibration target -----------------------------------------------

const target = document.createElement("div");
target.className = "target";
target.innerHTML =
  '<div class="target__ring"></div><div class="target__dot"></div><div class="target__label">Point your phone here, then tap its screen</div>';
stage.append(target);
let calibrating = false;

function onCalibrate(state: { on: boolean }) {
  calibrating = state.on;
  if (state.on) cancelIdle();
  target.classList.toggle("is-on", state.on);
  if (!state.on) window.setTimeout(maybeIdle, 200);
}

// ----- a pull lifting off ---------------------------------------------------

let ghosts = 0;

function onLiftoff(p: Vec) {
  cancelIdle();
  const ghost = document.createElement("div");
  ghost.className = "ghost";
  stage.append(ghost);
  ghosts++;

  const at = `translate3d(${p.x}px, ${p.y}px, 0)`;
  const out = `translate3d(${p.x}px, ${window.innerHeight + 120}px, 0)`;
  const frames: Keyframe[] = reducedMotion.matches
    ? [
        { transform: at, opacity: 0 },
        { transform: at, opacity: 1, offset: 0.3 },
        { transform: at, opacity: 0 },
      ]
    : [
        { transform: `${at} scale(0.9)`, opacity: 0, easing: "cubic-bezier(0.23, 1, 0.32, 1)" },
        // A small pluck upward first, as if a thread went taut.
        { transform: `translate3d(${p.x}px, ${p.y - 10}px, 0) scale(1.04)`, opacity: 1, offset: 0.28, easing: "cubic-bezier(0.5, 0, 0.9, 0.35)" },
        // Then it is pulled away, gathering speed toward the phone.
        { transform: `${out} scale(1.18) rotate(7deg)`, opacity: 0.9 },
      ];
  const animation = ghost.animate(frames, { duration: 460, fill: "forwards" });
  animation.onfinish = () => {
    ghost.remove();
    ghosts--;
    maybeIdle();
  };
}

// ----- a grab: the marker, what it is on, and a drawn box -------------------
//
// While the phone's Grab button is held the aim marker shows where it
// points, and an outline shows what letting go would take: a link, a file, a
// picture, or failing those the whole window. Sliding the thumb draws a box
// instead. None of this animates between places: the outline has to be
// exactly where the thing is, at once.

interface GrabAim {
  marker: Vec | null;
  box: Rect | null;
}

interface GrabTarget {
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

function makeFrame(className: string): { frame: HTMLElement; label: HTMLElement } {
  const frame = document.createElement("div");
  frame.className = className;
  const label = document.createElement("div");
  label.className = "grab-label";
  stage.append(frame, label);
  return { frame, label };
}

const outline = makeFrame("grab-frame");
const box = makeFrame("grab-frame grab-frame--box");
let grabbing = false;
let grabTimeout: number | undefined;

/** Puts a frame around `rect` and its label just above it. */
function showFrame(parts: { frame: HTMLElement; label: HTMLElement }, rect: Rect, text: string, pad: number) {
  const x = rect.x - pad;
  const y = rect.y - pad;
  const width = rect.width + pad * 2;
  const height = rect.height + pad * 2;
  parts.frame.style.width = `${width}px`;
  parts.frame.style.height = `${height}px`;
  parts.frame.style.transform = `translate3d(${x}px, ${y}px, 0)`;
  // A corner as round as the others in Fling, but never rounder than a
  // one-line link can take.
  parts.frame.style.borderRadius = `${Math.min(10, height / 3)}px`;
  parts.frame.classList.add("is-on");

  parts.label.textContent = text;
  parts.label.classList.toggle("is-on", text !== "");
  // Above the frame when there is room, otherwise just inside its top edge.
  const labelY = y >= 38 ? y - 34 : Math.max(y, 0) + 8;
  const labelX = Math.min(Math.max(x, 8), Math.max(8, window.innerWidth - parts.label.offsetWidth - 8));
  parts.label.style.transform = `translate3d(${labelX}px, ${labelY}px, 0)`;
}

function hideFrame(parts: { frame: HTMLElement; label: HTMLElement }) {
  parts.frame.classList.remove("is-on");
  parts.label.classList.remove("is-on");
}

function onGrabAim(event: GrabAim) {
  cancelIdle();
  stage.classList.remove("is-wiped");
  grabbing = true;
  if (event.marker) onAim(event.marker);
  else onAimOff();

  if (event.box) {
    hideFrame(outline);
    // The label is the box's size in real pixels, which is what arrives.
    const scale = window.devicePixelRatio || 1;
    const size = `${Math.round(event.box.width * scale)} × ${Math.round(event.box.height * scale)}`;
    showFrame(box, event.box, size, 0);
  } else {
    hideFrame(box);
  }

  window.clearTimeout(grabTimeout);
  // Like the aim marker: gone after a second without news from the phone.
  grabTimeout = window.setTimeout(onGrabOff, 1000);
}

function onGrabTarget(target: GrabTarget) {
  if (!grabbing || box.frame.classList.contains("is-on")) return;
  const words = KIND_WORDS[target.kind] ?? "";
  const text = target.label && target.kind !== "screen" ? `${words} · ${target.label}` : words;
  // A little air around a link or a picture; a window is outlined exactly.
  const pad = target.kind === "window" || target.kind === "screen" ? 0 : 4;
  showFrame(outline, target.rect, text, pad);
}

function onGrabOff() {
  window.clearTimeout(grabTimeout);
  if (!grabbing) return;
  grabbing = false;
  hideFrame(outline);
  hideFrame(box);
  onAimOff();
  window.setTimeout(maybeIdle, 200);
}

/** The app is about to photograph the screen: take every mark off it now,
 *  with no fade, and say so once that has been painted. */
function onGrabClear(event: { request: number }) {
  stage.classList.add("is-wiped");
  onGrabOff();
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      void call("overlay_grab_cleared", { request: event.request });
    }),
  );
}

/** What was taken blinks once, like a shutter, and a ghost of it leaves for
 *  the phone the way a pulled card does. */
function onGrabTake(rect: Rect) {
  cancelIdle();
  stage.classList.remove("is-wiped");
  const flash = document.createElement("div");
  flash.className = "grab-flash";
  flash.style.width = `${rect.width}px`;
  flash.style.height = `${rect.height}px`;
  flash.style.transform = `translate3d(${rect.x}px, ${rect.y}px, 0)`;
  flash.style.borderRadius = `${Math.min(10, rect.height / 3)}px`;
  stage.append(flash);
  ghosts++;
  const animation = flash.animate([{ opacity: 0.55 }, { opacity: 0 }], {
    duration: reducedMotion.matches ? 200 : 260,
    easing: "cubic-bezier(0.23, 1, 0.32, 1)",
    fill: "forwards",
  });
  animation.onfinish = () => {
    flash.remove();
    ghosts--;
    maybeIdle();
  };
  onLiftoff({
    x: Math.min(Math.max(rect.x + rect.width / 2, 0), window.innerWidth),
    y: Math.min(Math.max(rect.y + rect.height / 2, 0), window.innerHeight),
  });
}

// ----- telling the app what is on screen ------------------------------------

/** The toasts that should take clicks; everything else stays click-through. */
function reportRegions() {
  const rects = [...cards.values()]
    .filter((c) => c.phase === "resting")
    .map((c) => ({ x: c.to.x - c.width / 2, y: c.to.y - c.height / 2, width: c.width, height: c.height }));
  void call("overlay_regions", { display, rects });
}

let idleTimer: number | undefined;

function cancelIdle() {
  window.clearTimeout(idleTimer);
}

/** With nothing left to draw, ask the app to hide this window. */
function maybeIdle() {
  cancelIdle();
  if (cards.size > 0 || aimTarget || calibrating || grabbing || ghosts > 0) return;
  idleTimer = window.setTimeout(() => {
    if (cards.size === 0 && !aimTarget && !calibrating && !grabbing && ghosts === 0) {
      void call("overlay_idle", { display });
    }
  }, 500);
}

// ----- start ----------------------------------------------------------------

async function start() {
  if (!inTauri) {
    const demo = await import("./demo");
    demo.run({ onIncoming, onProgress, onSettled, onAim, onAimOff, onCalibrate, onLiftoff });
    return;
  }

  // "overlay-<generation>-<display id>"
  const label = await windowLabel();
  display = Number(label.split("-").pop()) || 0;

  await on<Incoming>("incoming", onIncoming);
  await on<Progress>("progress", onProgress);
  await on<Settled>("settled", onSettled);
  await on<Vec>("aim", onAim);
  await on<null>("aim-off", onAimOff);
  await on<{ on: boolean }>("calibrate", onCalibrate);
  await on<Vec>("liftoff", onLiftoff);
  await on<GrabAim>("grab-aim", onGrabAim);
  await on<GrabTarget>("grab-target", onGrabTarget);
  await on<null>("grab-off", onGrabOff);
  await on<{ request: number }>("grab-clear", onGrabClear);
  await on<Rect>("grab-take", onGrabTake);
  await call("overlay_ready");
}

void start();
