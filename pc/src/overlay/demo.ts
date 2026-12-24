// Demo mode: the overlay in a plain browser tab, with no app behind it, over a
// desktop that is drawn here. Run `npm run dev` in pc/ and open
// http://localhost:1420/overlay.html.
//
// From a script, `flingDemo.tick(ms)` stops the clock and moves it on by hand, so
// any moment can be looked at frame by frame. ?landing=glass picks a landing,
// ?blind has the overlay find that it cannot see the screen.

import type { LandingName } from "../landings";
import { LANDINGS } from "../landings";
import type { Point, Rect } from "../landings/landing";
import type { Still } from "../landings/screen";
import { tick } from "./loop";
import type { GrabAim, GrabTarget } from "./marks";
import type { Aim, GrabTake, Incoming, Liftoff, Progress, Settled } from "./overlay";
import type { Stage } from "./stage";
import type { Kind, Thing } from "./thing";

interface Handlers {
  onIncoming(inc: Incoming): void;
  onProgress(p: Progress): void;
  onSettled(s: Settled): void;
  onAim(p: Aim): void;
  onAimOff(): void;
  onCalibrate(state: { on: boolean }): void;
  onLiftoff(event: Liftoff): void;
  onGrabAim(event: GrabAim): void;
  onGrabTarget(target: GrabTarget): void;
  onGrabClear(event: { request: number }): void;
  onGrabTake(event: GrabTake): void;
  stage: Stage;
  things: Map<string, Thing>;
}

const SAMPLES: Record<Kind, { title: string; subtitle: string; text: string }> = {
  text: { title: "", subtitle: "", text: "Standup moved to 10:30, room 4.\nBring the printouts." },
  url: { title: "en.wikipedia.org", subtitle: "/wiki/Paper_plane", text: "https://en.wikipedia.org/wiki/Paper_plane" },
  file: { title: "Q3 report final.pdf", subtitle: "1.2 MB", text: "" },
  image: { title: "IMG_2041.jpg", subtitle: "3.4 MB", text: "" },
  folder: { title: "Lisbon", subtitle: "214 files, 900 MB", text: "" },
  sample: { title: "", subtitle: "", text: "" },
};

// ----- the desktop ------------------------------------------------------------

const query = new URLSearchParams(location.search);
const desk = document.createElement("canvas");
let windows: Rect[] = [];

type Brush = CanvasRenderingContext2D;

/** A wallpaper and three windows: a light one, a dark one and a small one. */
function drawDesk() {
  const [W, H, s] = [window.innerWidth, window.innerHeight, window.devicePixelRatio || 1];
  desk.width = Math.round(W * s);
  desk.height = Math.round(H * s);
  const c = desk.getContext("2d") as Brush;
  c.scale(s, s);
  const sky = c.createLinearGradient(0, 0, W * 0.3, H);
  sky.addColorStop(0, "#f0a58b");
  sky.addColorStop(0.5, "#c9607a");
  sky.addColorStop(1, "#4a2f6b");
  c.fillStyle = sky;
  c.fillRect(0, 0, W, H);
  ["#7d3f72", "#5d3169", "#3d2456"].forEach((colour, i) => {
    c.fillStyle = colour;
    c.beginPath();
    c.moveTo(0, H);
    for (let x = 0; x <= W; x += 8) c.lineTo(x, H * (0.62 + i * 0.12) + Math.sin(x / (170 - i * 30) + i * 2) * H * 0.05);
    c.lineTo(W, H);
    c.fill();
  });

  // Front first, as the app says it.
  windows = [
    { x: W * 0.62, y: H * 0.58, width: W * 0.27, height: H * 0.3 },
    { x: W * 0.4, y: H * 0.12, width: W * 0.5, height: H * 0.58 },
    { x: W * 0.07, y: H * 0.16, width: W * 0.42, height: H * 0.66 },
  ];
  const [small, dark, light] = windows;
  const pane = (r: Rect, colour: string, inside: () => void) => {
    c.save();
    c.shadowColor = "rgb(12 6 40 / .42)";
    c.shadowBlur = 50 * s;
    c.shadowOffsetY = 22 * s;
    c.fillStyle = colour;
    c.beginPath();
    c.roundRect(r.x, r.y, r.width, r.height, 10);
    c.fill();
    c.restore();
    c.save();
    c.beginPath();
    c.roundRect(r.x, r.y, r.width, r.height, 10);
    c.clip();
    c.translate(r.x, r.y);
    inside();
    ["#ff6058", "#ffbd2e", "#28c93f"].forEach((dot, i) => {
      c.fillStyle = dot;
      c.beginPath();
      c.arc(20 + i * 20, 19, 6, 0, 7);
      c.fill();
    });
    c.restore();
  };
  pane(light, "#fdfdfb", () => {
    c.fillStyle = "#f1f0ec";
    c.fillRect(0, 0, light.width, 38);
    c.fillStyle = "#23201c";
    c.font = "700 30px system-ui";
    c.fillText("Notes for Thursday", 34, 92);
    c.font = "15px system-ui";
    const words = "the plan is simple we meet at nine and go through the list before anybody has had time to add to it ".split(" ");
    for (let y = 130, i = 0; y < light.height - 20; y += 25) {
      let line = "";
      while (c.measureText(line).width < light.width - 130) line += `${words[i++ % (words.length - 1)]} `;
      c.fillText(line, 34, y);
    }
  });
  pane(dark, "#17191f", () => {
    c.fillStyle = "#21242c";
    c.fillRect(0, 0, dark.width, 38);
    c.font = "14px ui-monospace, Menlo, monospace";
    const code = ["const sheet = new Sheet(space, thrown);", "for (const wind of winds) {", "  sheet.blow(wind.x, wind.y);", "}", "", "return sheet.landed ? home : null;"];
    const inks = ["#7ec8ff", "#ffcf6b", "#c9d1d9", "#ff8fa3"];
    for (let y = 70, i = 0; y < dark.height - 10; y += 22, i++) {
      c.fillStyle = "#4b5160";
      c.fillText(String(i + 1), 18, y);
      c.fillStyle = inks[i % 4];
      c.fillText(code[i % code.length], 56, y);
    }
  });
  pane(small, "#f7f2ff", () => {
    const g = c.createLinearGradient(0, 0, small.width, small.height);
    g.addColorStop(0, "#ffb199");
    g.addColorStop(1, "#ff5c93");
    c.fillStyle = g;
    c.fillRect(24, 54, small.height - 90, small.height - 90);
    c.fillStyle = "#2b2140";
    c.font = "700 20px system-ui";
    c.fillText("Low tide", small.height - 40, 84);
    c.fillStyle = "#d9cdf0";
    c.fillRect(small.height - 40, 120, small.width - small.height, 5);
  });
}

/** What the app would hand over (still.rs). */
export async function still(): Promise<Still | null> {
  if (query.has("blind")) return null;
  const { width, height } = desk;
  const data = (desk.getContext("2d", { willReadFrequently: false }) as Brush).getImageData(0, 0, width, height).data;
  return { bytes: new Uint8Array(data.buffer), width, height, bgra: false, windows: windows.map((w) => ({ round: 10, ...w })) };
}

/** A picture to throw, drawn here: a low sun over the sea. */
function samplePicture(width: number, height: number, seed = 0): string {
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;
  const c = canvas.getContext("2d") as Brush;
  const skies = ["#f3a27a", "#8ecae6", "#f6bd60", "#b8c0ff", "#90be6d"];
  c.fillStyle = skies[seed % skies.length];
  c.fillRect(0, 0, width, height);
  c.fillStyle = "#f7e6c0";
  c.beginPath();
  c.arc(width * (0.3 + ((seed * 0.17) % 0.5)), height * 0.42, Math.min(width, height) * 0.19, 0, Math.PI * 2);
  c.fill();
  ["#3b7a8c", "#2f6579", "#235062"].forEach((colour, i) => {
    c.fillStyle = colour;
    c.beginPath();
    const y = height * (0.56 + i * 0.14);
    c.moveTo(0, y);
    for (let x = 0; x <= width + 8; x += 8) c.lineTo(x, y + Math.sin(x / (34 + i * 9) + i * 2 + seed) * height * 0.016);
    c.lineTo(width, height);
    c.lineTo(0, height);
    c.fill();
  });
  return canvas.toDataURL("image/jpeg", 0.92);
}

// ----- playing the app --------------------------------------------------------

export interface Shot {
  kind?: Kind;
  power?: number;
  landing?: LandingName;
  from?: number;
  /** For a picture: how wide it is for its height. */
  aspect?: number;
  /** Bytes. */
  size?: number;
  /** Anything of `Incoming` to use instead. */
  with?: Partial<Incoming>;
}

export function run(h: Handlers) {
  document.body.prepend(desk);
  desk.className = "demo__desk";
  drawDesk();
  window.addEventListener("resize", drawDesk);

  const hint = document.createElement("div");
  hint.className = "demo__hint";
  document.body.append(hint);

  const names = Object.keys(LANDINGS) as LandingName[];
  const kinds: Kind[] = ["image", "file", "url", "text", "folder", "sample"];
  let landing = (query.get("landing") as LandingName) || "silk";
  let kind: Kind = "image";
  let speed = 0.7;
  let aiming = false;
  let count = 0;

  const describe = () => {
    hint.textContent = `${landing} (L), ${kind} (1 to 6), speed ${speed.toFixed(1)} (arrows). Click to throw. B a big one, F one that fails, M ten at once, X all leave, A aim, C calibrate, P pull, G grab.`;
  };
  describe();

  function throwAt(x: number, y: number, shot: Shot = {}): string {
    const as = shot.kind ?? kind;
    const key = `demo:${++count}`;
    const long = 320;
    const aspect = shot.aspect ?? 1.5;
    const thumb = as === "image" ? samplePicture(Math.round(aspect >= 1 ? long : long * aspect), Math.round(aspect >= 1 ? long / aspect : long), count) : null;
    h.onIncoming({
      key,
      kind: as,
      ...SAMPLES[as],
      size: shot.size ?? 1_200_000,
      thumb,
      peek: as === "folder" ? [samplePicture(200, 150, 1), samplePicture(150, 200, 2), samplePicture(200, 200, 3)] : [],
      x,
      y,
      origin_x: shot.from ?? window.innerWidth / 2,
      speed: shot.power ?? speed,
      landing: shot.landing ?? landing,
      taken: [],
      ...shot.with,
    });
    return key;
  }

  const end = (key: string, rest: Partial<Settled>) => h.onSettled({ key, ok: true, action: "saved", title: null, subtitle: "", path: null, preview: null, ...rest });
  const ends: Record<Kind, Partial<Settled>> = {
    text: { action: "copied", subtitle: "Copied to clipboard" },
    url: { action: "opened", subtitle: "Opened in your browser" },
    file: { subtitle: "Saved to Downloads", path: "demo" },
    folder: { subtitle: "Saved to Downloads", path: "demo" },
    image: { subtitle: "Saved to Downloads", path: "demo" },
    sample: {},
  };

  function play(x: number, y: number, shot: Shot = {}, fail = false) {
    const as = shot.kind ?? kind;
    const key = throwAt(x, y, shot);
    const size = shot.size ?? 1_200_000;
    const many = size > 5e6 ? 34 : 6;
    let part = 0;
    const timer = window.setInterval(() => {
      part += 1 / many;
      if (as !== "text" && as !== "url") h.onProgress({ key, received: Math.min(1, part) * size, size });
      if (part < 1 && !(fail && part > 0.55)) return;
      window.clearInterval(timer);
      end(key, fail ? { ok: false, subtitle: "Your phone lost the connection. Throw it again." } : ends[as]);
    }, 110);
  }

  const middle = () => ({ x: window.innerWidth / 2, y: window.innerHeight / 2 });
  const pullAt = (at: Point, as: Kind = "text", door = window.innerWidth / 2) =>
    h.onLiftoff({ ...at, origin_x: door, items: [{ kind: as, ...SAMPLES[as], picture: as === "image" ? samplePicture(640, 420, 1) : null }] });
  /** A grab takes the pixels of the drawn desktop. */
  const grabAt = (rect: Rect, door = window.innerWidth / 2) => {
    h.onGrabClear({ request: 0 });
    h.onGrabTake({ rect, picture: desk.toDataURL("image/png"), around: { x: 0, y: 0, width: window.innerWidth, height: window.innerHeight }, item: null, origin_x: door });
  };

  let boxed = 0;
  window.addEventListener("pointerdown", (e) => {
    if (!(e.target as HTMLElement).closest(".thing")) play(e.clientX, e.clientY);
  });
  window.addEventListener("pointermove", (e) => {
    if (aiming) h.onAim({ x: e.clientX, y: e.clientY, landing });
  });
  window.addEventListener("keydown", (e) => {
    const { x, y } = middle();
    if (kinds[Number(e.key) - 1]) kind = kinds[Number(e.key) - 1];
    if (e.key === "l") landing = names[(names.indexOf(landing) + 1) % names.length];
    if (e.key === "ArrowUp") speed = Math.min(1, speed + 0.1);
    if (e.key === "ArrowDown") speed = Math.max(0, speed - 0.1);
    if (e.key === "b") play(x, y, { size: 80e6 });
    if (e.key === "f") play(x, y, { size: 80e6 }, true);
    if (e.key === "m") for (let i = 0; i < 10; i++) window.setTimeout(() => play(x, y, { kind: "image", aspect: i % 3 ? 1.5 : 0.7 }), i * 90);
    if (e.key === "x") for (const thing of h.things.values()) thing.leave();
    if (e.key === "a" && !(aiming = !aiming)) h.onAimOff();
    if (e.key === "c") h.onCalibrate({ on: !document.querySelector(".target.is-on") });
    if (e.key === "p") pullAt({ x, y }, kind === "sample" ? "text" : kind);
    if (e.key === "g") {
      const rect = { x: x - 300, y: y - 170, width: 600, height: 340 };
      if (boxed) {
        window.clearInterval(boxed);
        boxed = 0;
        grabAt(rect);
      } else boxed = window.setInterval(() => h.onGrabAim({ marker: null, box: rect }), 100);
    }
    describe();
  });

  // For driving the demo from a script.
  Object.assign(window, {
    flingDemo: {
      throwAt,
      play,
      end,
      pullAt,
      grabAt,
      tick,
      ...h,
      /** Another desktop, as a picture of the page's size, with its windows. */
      desktop(picture: CanvasImageSource, rects: Rect[]) {
        const c = desk.getContext("2d") as Brush;
        c.setTransform(1, 0, 0, 1, 0, 0);
        c.drawImage(picture, 0, 0, desk.width, desk.height);
        windows = rects;
      },
      warm: (name: LandingName) => h.stage.warm(name),
    },
  });
  document.body.dataset.ready = "1";
}
