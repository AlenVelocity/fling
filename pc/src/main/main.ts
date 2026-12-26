// The window from the tray. What landed stands in a pocket and can be leafed
// through, opened and pulled out. Its phones, the ways to land and the few options
// are printed on the front of the same pocket, which goes up for that.
//
// pocket.ts moves the cloth and page.ts prints the front. This file decides what
// they are told.

import "@fontsource-variable/gabarito";
import "../tokens.css";
import "./main.css";
import { call, inTauri, on, reducedMotion } from "../bridge";
import { DARK_FRONT, DAY, NIGHT, YELLOW_FRONT } from "../cloth/cloth";
import { type Face, lettersReady } from "../cloth/faces";
import { digitCard, type LandingId, LANDINGS, updateCard, wordCard } from "./cards";
import { dye, hurry } from "./dye";
import { Page, type PageName } from "./page";
import { type PocketColours, PocketView, type Standing } from "./pocket";
import { keyOf, prepare, ready, type RecentFile } from "./prints";
import { sign } from "./signs";
import { ago, shorten } from "./words";

export interface UiState {
  server_name: string;
  address: string;
  phones: { id: string; name: string; connected: boolean }[];
  pairing: { code: string; device_name: string; seconds_left: number } | null;
  just_paired: string | null;
  landing: LandingId;
  dark: boolean;
  /** The Fling this is. */
  version: string;
  /** A newer one. `later`: it was put off. `asks_again`: this Mac will want to be
   *  asked for everything again. */
  update: { version: string; later: boolean; asks_again: boolean } | null;
}

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const ways = $("ways");
const here = $("here");
const front = $("front");
const tag = $("tag");
const said = $("said");

const YELLOW_POCKET: PocketColours = { ...DAY, ...YELLOW_FRONT };
const DARK_POCKET: PocketColours = { ...NIGHT, ...DARK_FRONT };

let pocket: PocketView;
let page: Page;

let state: UiState | null = null;
let files: RecentFile[] = [];
/** The page on the front of the pocket. `null` is the pocket itself. */
let open: PageName | null = null;
let codeShown: string | null = null;
let showing = false;
/** When the window was opened. While it is shut that is still to come. */
let openedAt = Infinity;
/** Something is on its way down into the pocket, and is not named before. */
let falling = 0;
let dark = false;

// ----- what is printed on the front --------------------------------------------

/** The file that a thing in the pocket stands for. */
const fileOf = (thing: Standing | null) => files.find((file) => keyOf(file) === thing?.key);

interface Tag {
  name: string;
  age: string;
  does: [text: string, act: () => void][];
}

function tagNow(): Tag | null {
  if (!state) return null;
  const { pairing, just_paired, phones } = state;
  if (pairing) return { name: "Type this on your phone", age: `To pair with ${pairing.device_name}`, does: [["Cancel", () => void call("cancel_pairing")]] };
  if (just_paired) return { name: `Paired with ${just_paired}`, age: "Now point it at each screen.", does: [] };
  if (state.update && pocket.front?.key === keyOfUpdate()) {
    return {
      name: `Fling ${state.update.version} is out`,
      age: state.update.asks_again ? "Your Mac will ask for permissions again." : `You have ${state.version}.`,
      does: [
        ["Download", () => void call("update_get")],
        ["Later", () => void call("update_later")],
      ],
    };
  }
  const file = fileOf(pocket.front);
  if (file) {
    return {
      name: file.name,
      age: ago(file.modified),
      does: [
        ["Open", () => void call("open_file", { path: file.path })],
        ["Show in folder", () => void call("reveal", { path: file.path })],
      ],
    };
  }
  if (!phones.length) return { name: "Open Fling on your phone", age: "On the same Wi-Fi as this computer.", does: [] };
  return { name: "Nothing has landed yet", age: phones.some((one) => one.connected) ? "Your turn." : `${phones.length === 1 ? phones[0].name : "Your phone"} is not here.`, does: [] };
}

let acts: (() => void)[] = [];
function writeTag() {
  const now = tagNow();
  const text = (id: string, words: string) => {
    if ($(id).textContent !== words) $(id).textContent = words;
  };
  const width = document.body.clientWidth - 32;
  text("name", shorten(now?.name ?? "", width, "800 22px"));
  text("age", shorten(now?.age ?? "", width, "500 15px"));
  acts = now?.does.map(([, act]) => act) ?? [];
  [$("open"), $("reveal")].forEach((button, i) => {
    const does = now?.does[i];
    button.hidden = !does;
    if (does && button.textContent !== does[0]) button.textContent = does[0];
  });
}

function writeBar() {
  if (!state) return;
  const { phones, landing } = state;
  const whole = phones.length === 0 ? "Pair a phone" : phones.length === 1 ? phones[0].name : `${phones.length} phones`;
  const isHere = phones.some((phone) => phone.connected);
  const way = LANDINGS.find((one) => one.id === landing) ?? LANDINGS[0];
  const phonesButton = $("phones");
  phonesButton.textContent = shorten(whole, 172, "700 16px");
  phonesButton.classList.toggle("is-away", phones.length > 0 && !isHere);
  phonesButton.setAttribute("aria-label", `${whole}${phones.length ? (isHere ? ", here" : ", not here") : ""}. Phones`);
  $("landing").textContent = way.name;
  $("landing").setAttribute("aria-label", `Things land as ${way.name}. Choose how`);
}

// ----- what stands in the pocket --------------------------------------------------

const once = new Map<string, Face>();
function keep(key: string, draw: () => Face): Face {
  let known = once.get(key);
  if (!known) once.set(key, (known = draw()));
  return known;
}

/** Megabytes in a file name are what pull at the lip. */
function heavy(file: RecentFile): number {
  const size = /([\d.,]+)\s*(KB|MB|GB|TB)/i.exec(file.size);
  if (!size) return 0;
  const power = { KB: 0, MB: 1, GB: 2, TB: 3 }[size[2].toUpperCase() as "KB"];
  const megabytes = parseFloat(size[1].replace(",", ".")) * 1024 ** (power - 1);
  return Math.min(1, Math.max(0, Math.log10(Math.max(megabytes, 1)) / 3.4));
}

function phone(name: string): Standing {
  return { key: `phone ${name}`, face: keep(`phone ${name}`, () => wordCard(name)), label: name, weight: 0, idle: true };
}

/** The newer Fling that somebody has not put off yet. */
const keyOfUpdate = () => (state?.update && !state.update.later ? `update ${state.update.version}` : null);

/** Everything that stands there. A newer Fling is in front when the window opens, and
 *  whatever lands after that is in front of it. */
function landed(): Standing[] {
  const all = things();
  const key = keyOfUpdate();
  if (!state?.update || !key) return all;
  const { version } = state.update;
  const at = files.findIndex((file) => file.modified < openedAt);
  const card = { key, face: keep(`${key} ${dark}`, () => updateCard(version, dark)), label: `Fling ${version} is out`, weight: 0, idle: true };
  const newer = at < 0 ? files.length : at;
  return [...all.slice(0, newer), card, ...all.slice(newer)];
}

function things(): Standing[] {
  if (files.length) {
    return files.flatMap((file) => {
      const print = ready(file, dark);
      return print ? [{ key: keyOf(file), face: print, label: `${file.name}, ${file.size}, ${ago(file.modified)}. Open`, weight: heavy(file) }] : [];
    });
  }
  // Nobody is asked to throw with a phone that is not here.
  if (!state?.phones.some((one) => one.connected)) return [phone(state?.phones.length === 1 ? state.phones[0].name : "Your phone")];
  const text = "Flick something up";
  return [{ key: text, face: keep(text, () => wordCard(text)), label: text, weight: 0, idle: true }];
}

function digits(code: string): Standing[] {
  return [...code].map((digit, i) => ({ key: `${code} ${i}`, face: keep(`digit ${digit}`, () => digitCard(digit)), label: digit, weight: 0, idle: true }));
}

// ----- up and down -------------------------------------------------------------

function go(to: PageName | null) {
  if (open === to) return;
  hurry();
  const from = open;
  open = to;
  // The header still says where one was while the words roll away.
  if (to) $("title").textContent = page.title(to);
  ways.classList.toggle("is-away", Boolean(to));
  here.hidden = !to;
  tag.classList.toggle("is-away", Boolean(to));
  page.show(to);
  pocket.lift(Boolean(to));
  if (to) $("done").focus({ preventScroll: true });
  else if (from) $(from).focus({ preventScroll: true });
}

function setDark(on: boolean, shown: boolean) {
  if (dark === on) return;
  dark = on;
  dye(() => {
    document.documentElement.toggleAttribute("data-dark", on);
    pocket.colours = on ? DARK_POCKET : YELLOW_POCKET;
    page.write();
    pocket.now();
  }, shown);
  // Some things are drawn differently in the dark. They are down in the pocket
  // while the switch is pressed.
  void prepare(files, on).then(() => {
    if (dark === on && !codeShown) pocket.redress(landed());
  });
}

function onOpen(thing: Standing) {
  const file = fileOf(thing);
  if (file) void call("open_file", { path: file.path });
}

// ----- pulled out ----------------------------------------------------------------

/** What the hand will hold, made while there is time for it. */
let inHand: { key: string; image: Promise<number[]> } | null = null;

function readyToGo() {
  const file = fileOf(pocket.front);
  const print = file && ready(file, dark);
  if (!file || !print || inHand?.key === keyOf(file)) return;
  inHand = { key: keyOf(file), image: pictureOf(print) };
}

/** As large as it stood there, with two pixels to a point. */
async function pictureOf({ canvas, width, height }: Face): Promise<number[]> {
  const scale = pocket.scaleOf(width, height) * 2;
  const small = document.createElement("canvas");
  small.width = Math.round(width * scale);
  small.height = Math.round(height * scale);
  const brush = small.getContext("2d")!;
  brush.imageSmoothingQuality = "high";
  brush.drawImage(canvas, 0, 0, small.width, small.height);
  const png = await new Promise<Blob | null>((done) => small.toBlob(done, "image/png"));
  return png ? [...new Uint8Array(await png.arrayBuffer())] : [];
}

async function onTake(thing: Standing) {
  const file = fileOf(thing);
  if (!file) return pocket.returned();
  readyToGo();
  const image = await inHand?.image;
  await call("carry_out", { path: file.path, image });
  // Nobody is told how it ends outside the app.
  if (!inTauri) window.setTimeout(() => pocket.returned(), 900);
}

// ----- what the Rust side says ------------------------------------------------

export function render(next: UiState) {
  const before = state;
  const known = keyOfUpdate();
  state = next;
  setDark(next.dark, showing);

  const code = next.pairing?.code ?? null;
  if (code !== codeShown) {
    codeShown = code;
    if (code) {
      go(null);
      pocket.fill(digits(code), true, true);
    } else pocket.fill(next.just_paired ? [phone(next.just_paired)] : landed());
  } else if (!code && next.just_paired && next.just_paired !== before?.just_paired) {
    pocket.fill([phone(next.just_paired)]);
  } else if (!code && before?.just_paired && !next.just_paired) {
    pocket.fill(landed());
  } else if (!code && !next.just_paired && (!files.length || known !== keyOfUpdate())) {
    pocket.update(landed());
  }
  page.write();
  writeBar();
  writeTag();
  const news = next.pairing
    ? `Type ${[...next.pairing.code].join(" ")} on ${next.pairing.device_name}`
    : next.just_paired
      ? `Paired with ${next.just_paired}`
      : "";
  if (said.textContent !== news) said.textContent = news;
}

let asked = 0;
/** Reads the folder again. `arrives` when that is because something landed. */
export async function refresh(arrives: boolean, list?: RecentFile[]) {
  const turn = ++asked;
  const found = list ?? (await call<RecentFile[]>("recent_files"));
  if (!found || turn !== asked) return; // no answer, or a newer list is on its way
  const hadNone = files.length === 0;
  await prepare(found, dark);
  if (turn !== asked) return;
  const isNew = found[0] && keyOf(found[0]) !== (files[0] && keyOf(files[0]));
  files = found;
  if (codeShown || state?.just_paired) return;
  if (hadNone || !arrives) {
    pocket.fill(landed(), arrives || !showing);
  } else {
    pocket.update(landed());
    // It gets its name when it is in.
    if (isNew && showing && !open && !reducedMotion.matches) {
      const mine = ++falling;
      window.setTimeout(() => mine === falling && named(), 900);
      return;
    }
  }
  named();
}

function named() {
  falling = 0;
  writeTag();
  readyToGo();
}

export async function shown() {
  if (showing) return;
  showing = true;
  openedAt = Date.now();
  pocket.run(true);
  void page.look();
  await refresh(false);
  if (!open && !codeShown) pocket.emerge();
}

export function hidden() {
  showing = false;
  openedAt = Infinity;
  pocket.run(false);
  // The next time it opens, it opens on what landed.
  go(null);
  pocket.tidy();
}

// ----- the window --------------------------------------------------------------

window.addEventListener("keydown", (event) => {
  if (event.key === "Escape") {
    if (state?.pairing) void call("cancel_pairing");
    else if (open) go(null);
    else void call("hide_main");
  }
  const by = event.key === "ArrowRight" ? 1 : event.key === "ArrowLeft" ? -1 : 0;
  if (!by || open || codeShown || !pocket.length) return;
  event.preventDefault();
  const to = Math.min(pocket.length - 1, Math.max(0, pocket.index + by));
  if (to === pocket.index) return;
  pocket.leaf(to);
  pocket.focus();
});
// A right click would offer "Reload" and "Inspect", which make no sense here.
window.addEventListener("contextmenu", (event) => event.preventDefault());

function make() {
  const canvas = $<HTMLCanvasElement>("cloth");
  const { clientWidth: width, clientHeight: height } = document.body;
  pocket = new PocketView($("pocket"), canvas, $("things"), width, height, YELLOW_POCKET);
  // What is on its way down is not named before it is in.
  pocket.onFront = () => falling || named();
  pocket.onLanded = named;
  pocket.onOpen = onOpen;
  pocket.onTake = (thing) => void onTake(thing);
  // Something heavy pulls the lip further down than there is room for the words.
  pocket.onLip = (y) => (front.style.transform = `translateY(${Math.min(y, height - 138).toFixed(2)}px)`);
  page = new Page($("page"), () => state);
  page.onDark = (on) => {
    if (state) state = { ...state, dark: on };
    setDark(on, true);
    void call("set_dark", { dark: on });
  };

  $("options").append(sign("more", 24));
  for (const name of ["phones", "landing", "options"] as const) $(name).addEventListener("click", () => go(name));
  $("done").addEventListener("click", () => go(null));
  $("open").addEventListener("click", () => acts[0]?.());
  $("reveal").addEventListener("click", () => acts[1]?.());

  // The graphics card went away, after sleep or a new driver. All that is known
  // here can be asked for again.
  canvas.addEventListener("webglcontextlost", () => location.reload());
  reducedMotion.addEventListener("change", () => pocket.wake());
}

async function start() {
  await lettersReady();
  make();
  if (!inTauri) {
    // A plain browser: made-up phones and files, so the window can be designed.
    const demo = await import("./demo");
    await demo.run({ render, refresh, shown, hidden, go, pocket });
    return;
  }
  await on<UiState>("state", render);
  await on("landed", () => void refresh(true));
  await on("shown", () => void shown());
  await on("hidden", hidden);
  await on("carried", () => pocket.returned());
  const first = await call<UiState>("get_state");
  if (first) render(first);

  const { getCurrentWebviewWindow } = await import("@tauri-apps/api/webviewWindow");
  // It may have been put on screen before this page was listening. If not,
  // the faces get made now, long before anybody opens it.
  if (await getCurrentWebviewWindow().isVisible()) void shown();
  else void refresh(false);
}

void start();
