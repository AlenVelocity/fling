// A fake phone for the Fling PC app.
//
// It speaks PROTOCOL.md over a WebSocket, so the PC side can be exercised
// without the Android app. Node 24 runs this file as it is:
//
//   node fling-test.ts discover
//   node fling-test.ts pair
//   node fling-test.ts throw text "hello" --at 1280,720
//   node fling-test.ts throw url https://example.com --at 3800,400 --speed 0.9
//   node fling-test.ts throw image photo.png --at 600,500
//   node fling-test.ts throw file report.pdf
//   node fling-test.ts throw folder photos/Lisbon
//   node fling-test.ts landing flock --at 1280,720
//   node fling-test.ts pull
//   node fling-test.ts test --code 246810
//
// `test` runs every check and exits non-zero if one fails.

import { execFileSync } from "node:child_process";
import { createHash, createHmac, randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { mkdir, readdir, readFile, rm, stat, writeFile } from "node:fs/promises";
import { networkInterfaces } from "node:os";
import { basename, dirname, join, relative, resolve, sep } from "node:path";
import { createInterface } from "node:readline/promises";
import { fileURLToPath } from "node:url";
import { crc32, deflateSync } from "node:zlib";

const HERE = dirname(fileURLToPath(import.meta.url));
const STATE_FILE = join(HERE, ".fling-test.json");
const PROTOCOL = 1;
const DEFAULT_PORT = 47800;
const CHUNK = 256 * 1024;

// ----- small helpers ---------------------------------------------------------

type Msg = { type: string; [key: string]: any };
type Frame = { json: Msg } | { bytes: Uint8Array };
type Point = { x: number; y: number };
type Display = { id: number; x: number; y: number; width: number; height: number; scale: number; primary: boolean };

const sleep = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));
const sha256 = (bytes: Uint8Array) => createHash("sha256").update(bytes).digest("hex");

/** PROTOCOL.md 3.1: HMAC-SHA256 keyed with the token text over the nonce text. */
const proofFor = (token: string, nonce: string) => createHmac("sha256", token).update(nonce).digest("hex");

function centre(d: Display, dx = 0, dy = 0): Point {
  return { x: d.x + d.width / 2 + dx, y: d.y + d.height / 2 + dy };
}

// ----- what this fake phone remembers ---------------------------------------

interface State {
  deviceId: string;
  /** Tokens by the PC's server_id. */
  tokens: Record<string, string>;
}

async function loadState(): Promise<State> {
  try {
    return JSON.parse(await readFile(STATE_FILE, "utf8"));
  } catch {
    return { deviceId: `fling-test-${randomBytes(6).toString("hex")}`, tokens: {} };
  }
}

async function saveState(state: State) {
  await writeFile(STATE_FILE, JSON.stringify(state, null, 2));
}

// ----- the connection --------------------------------------------------------

class Phone {
  hello!: Msg;
  displays: Display[] = [];
  /** What `auth_ok` or `pair_ok` said this PC can do, and how things arrive on it. */
  features: string[] = [];
  landing = "";
  closed = false;
  /** JSON messages that arrived while waiting for a different one. */
  aside: Msg[] = [];

  private socket: WebSocket;
  private inbox: Frame[] = [];
  private wake: (() => void) | null = null;
  private opened: Promise<void>;
  private nextId = 1;

  private constructor(url: string) {
    this.socket = new WebSocket(url);
    this.socket.binaryType = "arraybuffer";
    this.opened = new Promise((ok, fail) => {
      this.socket.addEventListener("open", () => ok());
      this.socket.addEventListener("error", () => fail(new Error(`could not connect to ${url}`)));
    });
    this.socket.addEventListener("message", (event) => {
      const frame: Frame =
        typeof event.data === "string" ? { json: JSON.parse(event.data) } : { bytes: new Uint8Array(event.data as ArrayBuffer) };
      this.inbox.push(frame);
      this.wake?.();
    });
    this.socket.addEventListener("close", () => {
      this.closed = true;
      this.wake?.();
    });
  }

  /** Opens a connection and reads the PC's `hello`. */
  static async connect(url: string): Promise<Phone> {
    const phone = new Phone(url);
    await phone.opened;
    phone.hello = await phone.expect("hello");
    return phone;
  }

  id(prefix: string): string {
    return `${prefix}${this.nextId++}`;
  }

  send(msg: Msg) {
    this.socket.send(JSON.stringify(msg));
  }

  /** Sends one binary frame, waiting when the socket's buffer is filling up. */
  async sendBytes(bytes: Uint8Array) {
    this.socket.send(bytes);
    while (this.socket.bufferedAmount > 4 * 1024 * 1024) await sleep(4);
  }

  /** The next frame of any kind. */
  async next(timeoutMs = 8000): Promise<Frame> {
    const deadline = Date.now() + timeoutMs;
    while (this.inbox.length === 0) {
      if (this.closed) throw new Error("the PC closed the connection");
      const left = deadline - Date.now();
      if (left <= 0) throw new Error(`nothing arrived within ${timeoutMs} ms`);
      await new Promise<void>((done) => {
        const timer = setTimeout(done, left);
        this.wake = () => {
          clearTimeout(timer);
          done();
        };
      });
      this.wake = null;
    }
    return this.inbox.shift()!;
  }

  /** Reads until a JSON message of `type` arrives. Others are set aside. */
  async expect(type: string, timeoutMs = 8000): Promise<Msg> {
    const already = this.aside.findIndex((m) => m.type === type);
    if (already >= 0) return this.aside.splice(already, 1)[0];
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const left = deadline - Date.now();
      if (left <= 0) throw new Error(`no "${type}" within ${timeoutMs} ms`);
      const frame = await this.next(left);
      if ("bytes" in frame) throw new Error(`got ${frame.bytes.length} bytes while waiting for "${type}"`);
      if (frame.json.type === type) return frame.json;
      if (frame.json.type === "displays") this.displays = frame.json.displays;
      this.aside.push(frame.json);
    }
  }

  /** Waits for the card of throw `id` to touch down. Those of failed throws do too, and later. */
  async landed(id: string): Promise<boolean> {
    for (;;) if ((await this.expect("landed", 6000)).id === id) return true;
  }

  /** Resolves once the PC has closed the connection. */
  async untilClosed(timeoutMs = 4000) {
    const deadline = Date.now() + timeoutMs;
    while (!this.closed) {
      if (Date.now() > deadline) throw new Error("the PC kept the connection open");
      await sleep(20);
    }
  }

  close() {
    this.socket.close();
  }

  /** PROTOCOL.md 3.1. Returns the reply, `auth_ok` or `auth_failed`. */
  async auth(deviceId: string, token: string): Promise<Msg> {
    this.send({ type: "auth", protocol: PROTOCOL, device_id: deviceId, proof: proofFor(token, this.hello.nonce) });
    const reply = await this.next();
    if ("bytes" in reply) throw new Error("bytes in reply to auth");
    if (reply.json.type === "auth_ok") {
      this.displays = reply.json.displays;
      this.features = reply.json.features ?? [];
      this.landing = reply.json.landing ?? "";
    }
    return reply.json;
  }
}

// ----- finding the PC --------------------------------------------------------

interface Found {
  name: string;
  host: string;
  port: number;
  addresses: string[];
  txt: Record<string, string>;
}

/** This machine's own IPv4 addresses on real networks (not loopback). */
function lanAddresses(): string[] {
  return Object.values(networkInterfaces())
    .flat()
    .filter((i) => i && i.family === "IPv4" && !i.internal)
    .map((i) => i!.address);
}

/** Browses mDNS for `_fling._tcp` the way the Android app does.
 *
 *  A browse only hears answers on the interface it listens on. On the PC
 *  itself the default one is often loopback, which would hide the address a
 *  phone gets, so this listens on every network interface and merges what it
 *  hears. */
async function discover(waitMs = 4000): Promise<Found[]> {
  const { Bonjour } = await import("bonjour-service");
  const byId = new Map<string, Found>();
  let firstAt = 0;

  const browsers = [undefined, ...lanAddresses()].map((address) => {
    const bonjour = new Bonjour(address ? ({ interface: address } as any) : undefined);
    bonjour.find({ type: "fling", protocol: "tcp" }, (service) => {
      const txt = (service.txt ?? {}) as Record<string, string>;
      const key = txt.id ?? service.name;
      const known = byId.get(key) ?? { name: service.name, host: service.host, port: service.port, addresses: [], txt };
      for (const a of service.addresses ?? []) if (!known.addresses.includes(a)) known.addresses.push(a);
      byId.set(key, known);
      firstAt ||= Date.now();
    });
    return bonjour;
  });

  const started = Date.now();
  // Stop a little after the first answer, giving the other interfaces time.
  while (Date.now() - started < waitMs && !(firstAt && Date.now() - firstAt > 900)) await sleep(50);
  for (const bonjour of browsers) bonjour.destroy();
  return [...byId.values()];
}

async function findUrl(flags: Flags): Promise<string> {
  if (flags.url) return flags.url;
  const found = await discover(2500).catch(() => []);
  if (found.length > 0) {
    // This client normally runs on the PC itself, where loopback always works
    // even if the firewall blocks the LAN address.
    const host = flags.lan ? (found[0].addresses.find((a) => a.includes(".")) ?? "127.0.0.1") : "127.0.0.1";
    return `ws://${host}:${found[0].port}/`;
  }
  return `ws://127.0.0.1:${DEFAULT_PORT}/`;
}

// ----- pairing ---------------------------------------------------------------

async function askCode(flags: Flags): Promise<string> {
  const given = flags.code ?? process.env.FLING_TEST_PAIR_CODE;
  if (given) return given;
  const prompt = createInterface({ input: process.stdin, output: process.stdout });
  const code = (await prompt.question("Code shown on the PC: ")).trim();
  prompt.close();
  return code;
}

/** Pairs on an open connection and stores the token. */
async function pairOn(phone: Phone, state: State, code: string, name: string): Promise<Msg> {
  phone.send({ type: "pair_request", protocol: PROTOCOL, device_id: state.deviceId, device_name: name });
  await phone.expect("pair_pending");
  phone.send({ type: "pair_confirm", code });
  const reply = await phone.next();
  if ("bytes" in reply) throw new Error("bytes in reply to pair_confirm");
  if (reply.json.type === "pair_ok") {
    state.tokens[phone.hello.server_id] = reply.json.token;
    phone.displays = reply.json.displays;
    await saveState(state);
  }
  return reply.json;
}

/** Connects and authenticates with the stored token. */
async function connectPaired(url: string, state: State): Promise<Phone> {
  const phone = await Phone.connect(url);
  const token = state.tokens[phone.hello.server_id];
  if (!token) {
    phone.close();
    throw new Error(`not paired with ${phone.hello.server_name}. Run: node fling-test.ts pair`);
  }
  const reply = await phone.auth(state.deviceId, token);
  if (reply.type !== "auth_ok") {
    phone.close();
    throw new Error(`the PC refused the stored token (${reply.reason}). Run: node fling-test.ts pair`);
  }
  return phone;
}

// ----- throwing --------------------------------------------------------------

type Item =
  | { kind: "text"; text: string }
  | { kind: "url"; url: string }
  | { kind: "image" | "file"; name: string; mime: string; size: number };

interface ThrowOptions {
  aim?: Point | null;
  speed?: number;
  /** For image and file items. */
  bytes?: Uint8Array;
  /** Send a wrong hash in `throw_end`. */
  corruptHash?: boolean;
  /** Stop after this many bytes and send `throw_cancel`. */
  cancelAfter?: number;
  /** Wait for `landed` as well as `throw_result`. */
  waitForLanding?: boolean;
}

interface ThrowOutcome {
  id: string;
  result: Msg;
  landed: boolean;
  seconds: number;
}

async function throwItem(phone: Phone, item: Item, options: ThrowOptions = {}): Promise<ThrowOutcome> {
  const id = phone.id("t");
  const started = Date.now();
  phone.send({ type: "throw", id, aim: options.aim ?? null, speed: options.speed ?? 0.5, item });

  if (item.kind === "image" || item.kind === "file") {
    const bytes = options.bytes ?? new Uint8Array(0);
    const stopAt = options.cancelAfter ?? bytes.length;
    for (let at = 0; at < stopAt; at += CHUNK) {
      await phone.sendBytes(bytes.subarray(at, Math.min(at + CHUNK, stopAt)));
    }
    if (options.cancelAfter !== undefined) {
      phone.send({ type: "throw_cancel", id });
    } else {
      const hash = options.corruptHash ? "0".repeat(64) : sha256(bytes);
      phone.send({ type: "throw_end", id, sha256: hash });
    }
  }

  const result = await phone.expect("throw_result", 30000);
  if (result.id !== id) throw new Error(`throw_result for ${result.id}, expected ${id}`);
  let landed = false;
  if (options.waitForLanding ?? result.ok) landed = await phone.landed(id);
  return { id, result, landed, seconds: (Date.now() - started) / 1000 };
}

interface Inside {
  /** Where it goes in the folder, with `/` between the parts. */
  path: string;
  bytes: () => Promise<Uint8Array>;
  size: number;
}

interface FolderOptions extends ThrowOptions {
  /** Send a wrong hash for the last file. */
  corruptLast?: boolean;
  /** Give up after this many files. */
  cancelAfterFiles?: number;
  /** Say another number of files in `throw_end`. */
  claim?: number;
}

/** PROTOCOL.md 4, "A folder": one throw, then every file in it by itself. */
async function throwFolder(phone: Phone, name: string, files: Inside[], options: FolderOptions = {}): Promise<ThrowOutcome> {
  const id = phone.id("t");
  const started = Date.now();
  const size = files.reduce((all, f) => all + f.size, 0);
  phone.send({ type: "throw", id, aim: options.aim ?? null, speed: options.speed ?? 0.5, item: { kind: "folder", name, count: files.length, size } });

  const stop = options.cancelAfterFiles ?? files.length;
  for (const [index, file] of files.slice(0, stop).entries()) {
    const bytes = await file.bytes();
    phone.send({ type: "folder_file", id, path: file.path, size: bytes.length });
    for (let at = 0; at < bytes.length; at += CHUNK) await phone.sendBytes(bytes.subarray(at, at + CHUNK));
    const wrong = options.corruptLast && index === files.length - 1;
    phone.send({ type: "folder_file_end", id, sha256: wrong ? "0".repeat(64) : sha256(bytes) });
  }
  if (options.cancelAfterFiles !== undefined) phone.send({ type: "throw_cancel", id });
  else phone.send({ type: "throw_end", id, files: options.claim ?? files.length });

  const result = await phone.expect("throw_result", 60000);
  if (result.id !== id) throw new Error(`throw_result for ${result.id}, expected ${id}`);
  let landed = false;
  if (options.waitForLanding ?? result.ok) landed = await phone.landed(id);
  return { id, result, landed, seconds: (Date.now() - started) / 1000 };
}

/** Every file under `root`, in the order a person would read them. */
async function filesUnder(root: string): Promise<Inside[]> {
  const found: Inside[] = [];
  for (const entry of await readdir(root, { recursive: true, withFileTypes: true })) {
    if (!entry.isFile()) continue;
    const full = join(entry.parentPath, entry.name);
    found.push({ path: relative(root, full).split(sep).join("/"), bytes: () => readFile(full), size: (await stat(full)).size });
  }
  return found.sort((a, b) => a.path.localeCompare(b.path));
}

const LANDINGS = ["silk", "flock", "glass", "slam", "surface"];

const MIME: Record<string, string> = {
  png: "image/png",
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  gif: "image/gif",
  webp: "image/webp",
  pdf: "application/pdf",
  txt: "text/plain",
  zip: "application/zip",
  mp4: "video/mp4",
};

function mimeOf(name: string): string {
  return MIME[name.split(".").pop()?.toLowerCase() ?? ""] ?? "application/octet-stream";
}

// ----- pulling ---------------------------------------------------------------

interface Pulled {
  item: Msg;
  bytes?: Uint8Array;
}

/** Sends `pull` and collects everything up to `clip_end`. */
async function pull(phone: Phone, aim: Point | null = null): Promise<Pulled[]> {
  const id = phone.id("p");
  phone.send({ type: "pull", id, aim });
  return collectClip(phone, id);
}

interface Box {
  x: number;
  y: number;
  width: number;
  height: number;
}

interface GrabOptions {
  /** Draw this box instead of taking what is under the marker. */
  box?: Box | null;
  /** Hold the Grab button this long first, the way a thumb would. */
  hoverMs?: number;
}

interface Grabbed {
  /** Every `grab_target` the PC sent while the button was held. */
  targets: Msg[];
  items: Pulled[];
}

/** Holds the Grab button at `aim`, then lets go: `grab_aim` 30 times a
 *  second, then `grab`, then everything up to `clip_end`. */
async function grab(phone: Phone, aim: Point, options: GrabOptions = {}): Promise<Grabbed> {
  const box = options.box ?? null;
  const ticks = Math.round((options.hoverMs ?? 0) / 33);
  for (let i = 0; i < ticks; i++) {
    phone.send({ type: "grab_aim", ...aim, box });
    await sleep(33);
  }
  const id = phone.id("g");
  phone.send({ type: "grab", id, aim, box });
  const items = await collectClip(phone, id);
  const targets = phone.aside.filter((m) => m.type === "grab_target");
  phone.aside = phone.aside.filter((m) => m.type !== "grab_target");
  return { targets, items };
}

/** Reads the answer to a `pull` or a `grab`. */
async function collectClip(phone: Phone, id: string): Promise<Pulled[]> {
  const clip = await phone.expect("clip", 10000);
  if (clip.id !== id) throw new Error(`clip for ${clip.id}, expected ${id}`);

  const pulled: Pulled[] = [];
  for (const [index, item] of (clip.items as Msg[]).entries()) {
    if (item.kind !== "image" && item.kind !== "file") {
      pulled.push({ item });
      continue;
    }
    const bytes = new Uint8Array(item.size);
    let got = 0;
    for (;;) {
      const frame = await phone.next(30000);
      if ("bytes" in frame) {
        if (got + frame.bytes.length > item.size) throw new Error(`item ${index}: more than ${item.size} bytes arrived`);
        bytes.set(frame.bytes, got);
        got += frame.bytes.length;
        continue;
      }
      if (frame.json.type !== "clip_item_end") {
        phone.aside.push(frame.json);
        continue;
      }
      if (frame.json.index !== index) throw new Error(`clip_item_end for ${frame.json.index}, expected ${index}`);
      if (got !== item.size) throw new Error(`item ${index}: ${got} of ${item.size} bytes arrived`);
      if (frame.json.sha256 !== sha256(bytes)) throw new Error(`item ${index}: sha256 does not match`);
      break;
    }
    pulled.push({ item, bytes });
  }
  await phone.expect("clip_end");
  return pulled;
}

// ----- the computer's clipboard, for the pull checks -------------------------

interface TestClipboard {
  getText(): string;
  setText(text: string): void;
  setFiles(paths: string[]): void;
  setImage(path: string): void;
  clear(): void;
}

function powershell(script: string, env: Record<string, string> = {}): string {
  // Without this PowerShell writes in the console's code page and anything
  // outside ASCII arrives mangled.
  const utf8 = "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; ";
  return execFileSync("powershell.exe", ["-NoProfile", "-NonInteractive", "-STA", "-Command", utf8 + script], {
    encoding: "utf8",
    env: { ...process.env, ...env },
  });
}

const windowsClipboard: TestClipboard = {
  getText: () => powershell("Get-Clipboard -Raw").replace(/\r?\n$/, ""),
  setText: (text: string) => void powershell("Set-Clipboard -Value $env:FLING_TEXT", { FLING_TEXT: text }),
  setFiles: (paths: string[]) =>
    void powershell("Set-Clipboard -LiteralPath ($env:FLING_PATHS -split '\\|')", { FLING_PATHS: paths.join("|") }),
  setImage: (path: string) =>
    void powershell(
      "Add-Type -AssemblyName System.Windows.Forms, System.Drawing; $i = [System.Drawing.Image]::FromFile($env:FLING_IMAGE); [System.Windows.Forms.Clipboard]::SetImage($i); $i.Dispose()",
      { FLING_IMAGE: path },
    ),
  clear: () => void powershell("Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.Clipboard]::Clear()"),
};

/** Runs a few lines of JavaScript that can call macOS's own classes. `body`
 *  sees the general pasteboard as `pb` and the arguments as `argv`. */
function pasteboard(body: string, ...args: string[]): void {
  // macOS collects what was written a moment after the call returns. A
  // script that ends at once leaves only the first file or two behind, so
  // it waits a little before it goes.
  const script = `ObjC.import("AppKit"); function run(argv) { const pb = $.NSPasteboard.generalPasteboard; ${body} delay(0.3); }`;
  execFileSync("/usr/bin/osascript", ["-l", "JavaScript", "-e", script, ...args], { encoding: "utf8" });
}

// pbcopy and pbpaste read and write in the terminal's language setting. Say
// UTF-8, or anything outside ASCII arrives mangled.
const macEnv = { ...process.env, LC_CTYPE: "UTF-8" };

const macClipboard: TestClipboard = {
  getText: () => execFileSync("/usr/bin/pbpaste", { encoding: "utf8", env: macEnv }),
  setText: (text: string) => void execFileSync("/usr/bin/pbcopy", { input: text, env: macEnv }),
  // What Finder puts there for Copy: one file address per file.
  setFiles: (paths: string[]) =>
    pasteboard("pb.clearContents; pb.writeObjects($(argv.map((p) => $.NSURL.fileURLWithPath(p))));", ...paths),
  setImage: (path: string) =>
    pasteboard("pb.clearContents; pb.writeObjects($([$.NSImage.alloc.initWithContentsOfFile(argv[0])]));", path),
  clear: () => pasteboard("pb.clearContents;"),
};

const clipboard: TestClipboard = process.platform === "darwin" ? macClipboard : windowsClipboard;

// ----- a picture to throw ----------------------------------------------------

/** A small valid PNG: a yellow field with a dark diagonal band. */
function makePng(width: number, height: number): Uint8Array {
  const row = width * 4 + 1;
  const raw = Buffer.alloc(row * height);
  for (let y = 0; y < height; y++) {
    raw[y * row] = 0; // filter: none
    for (let x = 0; x < width; x++) {
      const band = Math.abs(x - y * (width / height)) < width * 0.08;
      const [r, g, b] = band ? [0x17, 0x14, 0x0d] : [0xff, 0xd6, 0x44];
      raw.set([r, g, b, 0xff], y * row + 1 + x * 4);
    }
  }
  const chunk = (type: string, data: Buffer) => {
    const body = Buffer.concat([Buffer.from(type, "ascii"), data]);
    const length = Buffer.alloc(4);
    length.writeUInt32BE(data.length);
    const check = Buffer.alloc(4);
    check.writeUInt32BE(crc32(body));
    return Buffer.concat([length, body, check]);
  };
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header.set([8, 6, 0, 0, 0], 8); // 8 bits, RGBA
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk("IHDR", header),
    chunk("IDAT", deflateSync(raw)),
    chunk("IEND", Buffer.alloc(0)),
  ]);
}

// ----- the test run ----------------------------------------------------------

let passed = 0;
let failed = 0;

async function check(name: string, body: () => Promise<void>) {
  try {
    await body();
    passed++;
    console.log(`  ok    ${name}`);
  } catch (error) {
    failed++;
    console.log(`  FAIL  ${name}\n        ${(error as Error).message}`);
  }
}

function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw new Error(message);
}

function assertEqual<T>(actual: T, expected: T, what: string) {
  if (actual !== expected) throw new Error(`${what}: expected ${JSON.stringify(expected)}, got ${JSON.stringify(actual)}`);
}

async function runTests(flags: Flags) {
  const bigMb = Number(flags["big-mb"] ?? 24);
  /** Files this run made on the PC, removed at the end unless --keep. */
  const created: string[] = [];
  const scratch = join(HERE, ".scratch");
  await mkdir(scratch, { recursive: true });

  // A new identity each run, so pairing is exercised every time.
  const state: State = { deviceId: `fling-test-${randomBytes(6).toString("hex")}`, tokens: {} };
  let url = flags.url ?? "";
  let displays: Display[] = [];

  /** Reads the stored file back and compares it with what was sent. */
  const assertStored = async (path: string, bytes: Uint8Array) => {
    assert(existsSync(path), `${path} does not exist`);
    created.push(path);
    assertEqual(sha256(await readFile(path)), sha256(bytes), "sha256 of the stored file");
  };

  console.log("\nDiscovery");
  await check("the PC answers an mDNS browse for _fling._tcp", async () => {
    const found = await discover(5000);
    assert(found.length > 0, "no _fling._tcp service was found");
    const service = found[0];
    assertEqual(service.txt.v, "1", "TXT v");
    assert(/^[0-9a-f]{8}$/.test(service.txt.id ?? ""), `TXT id looks wrong: ${service.txt.id}`);
    assert((service.txt.name ?? "").length > 0, "TXT name is empty");
    assert(service.port > 0, "no port");
    console.log(`        ${service.txt.name} on port ${service.port}, addresses ${service.addresses.join(", ")}`);
    // A phone can only use an address on the network, never loopback.
    const lan = lanAddresses();
    if (lan.length > 0) {
      const announced = service.addresses.filter((a) => lan.includes(a));
      assert(announced.length > 0, `none of this PC's network addresses (${lan.join(", ")}) is announced`);
    }
    url ||= `ws://127.0.0.1:${service.port}/`;
  });
  url ||= `ws://127.0.0.1:${DEFAULT_PORT}/`;
  console.log(`        using ${url}`);

  console.log("\nHandshake");
  await check("hello carries protocol 1 and a fresh 32-character nonce", async () => {
    const a = await Phone.connect(url);
    const b = await Phone.connect(url);
    assertEqual(a.hello.protocol, 1, "protocol");
    assert(/^[0-9a-f]{32}$/.test(a.hello.nonce), `nonce looks wrong: ${a.hello.nonce}`);
    assert(a.hello.nonce !== b.hello.nonce, "two connections got the same nonce");
    a.close();
    b.close();
  });

  await check("a throw before pairing is refused and the connection is closed", async () => {
    const phone = await Phone.connect(url);
    phone.send({ type: "throw", id: "x", aim: null, speed: 0, item: { kind: "text", text: "sneaky" } });
    const reply = await phone.expect("error");
    assertEqual(reply.code, "unauthenticated", "error code");
    await phone.untilClosed();
  });

  await check("bytes before pairing are refused", async () => {
    const phone = await Phone.connect(url);
    await phone.sendBytes(new Uint8Array(16));
    assertEqual((await phone.expect("error")).code, "unauthenticated", "error code");
    await phone.untilClosed();
  });

  await check("an unknown device cannot authenticate", async () => {
    const phone = await Phone.connect(url);
    const reply = await phone.auth("never-paired", "f".repeat(64));
    assertEqual(reply.type, "auth_failed", "reply");
    assertEqual(reply.reason, "unknown_device", "reason");
    phone.close();
  });

  await check("a different protocol version is refused", async () => {
    const phone = await Phone.connect(url);
    phone.send({ type: "pair_request", protocol: 99, device_id: "x", device_name: "x" });
    assertEqual((await phone.expect("error")).code, "protocol", "error code");
    await phone.untilClosed();
  });

  console.log("\nPairing");
  const code = await askCode(flags);
  await check("a wrong code is refused with attempts left, then the right code pairs", async () => {
    const phone = await Phone.connect(url);
    phone.send({ type: "pair_request", protocol: PROTOCOL, device_id: state.deviceId, device_name: "Fling test client" });
    assertEqual((await phone.expect("pair_pending")).expires_in, 120, "expires_in");

    const wrong = code === "000000" ? "111111" : "000000";
    phone.send({ type: "pair_confirm", code: wrong });
    const refused = await phone.expect("pair_failed");
    assertEqual(refused.reason, "wrong_code", "reason");
    assertEqual(refused.attempts_left, 4, "attempts_left");

    phone.send({ type: "pair_confirm", code });
    const ok = await phone.expect("pair_ok");
    assert(/^[0-9a-f]{64}$/.test(ok.token), "token is not 64 hex characters");
    assert(Array.isArray(ok.displays) && ok.displays.length > 0, "no displays in pair_ok");
    state.tokens[phone.hello.server_id] = ok.token;
    displays = ok.displays;
    console.log(`        ${displays.length} display(s): ${displays.map((d) => `${d.width}x${d.height} at ${d.x},${d.y}`).join(" | ")}`);
    phone.close();
  });
  assert(displays.length > 0, "pairing failed, so the remaining checks cannot run");

  await check("displays are sorted left to right and exactly one is primary", async () => {
    assertEqual(displays.filter((d) => d.primary).length, 1, "primary displays");
    for (const [index, d] of displays.entries()) {
      assertEqual(d.id, index, "display id");
      if (index > 0) assert(d.x >= displays[index - 1].x, "displays are not sorted by x");
    }
  });

  await check("a wrong proof is refused", async () => {
    const phone = await Phone.connect(url);
    const reply = await phone.auth(state.deviceId, "0".repeat(64));
    assertEqual(reply.type, "auth_failed", "reply");
    assertEqual(reply.reason, "bad_proof", "reason");
    phone.close();
  });

  const serverId = Object.keys(state.tokens)[0];
  await check("the stored token authenticates a new connection", async () => {
    const phone = await Phone.connect(url);
    assertEqual(phone.hello.server_id, serverId, "server_id");
    const reply = await phone.auth(state.deviceId, state.tokens[serverId]);
    assertEqual(reply.type, "auth_ok", "reply");
    assertEqual(reply.displays.length, displays.length, "display count");
    phone.close();
  });

  const phone = await connectPaired(url, state);
  const left = displays[0];
  const right = displays[displays.length - 1];

  console.log("\nAim and calibration");
  await check("calibration targets and the aim marker are accepted on every display", async () => {
    for (const d of displays) {
      phone.send({ type: "calibrate", display: d.id });
      await sleep(350);
    }
    phone.send({ type: "calibrate", display: null });
    // Sweep the marker across the whole desk, 30 updates a second.
    const from = centre(left, -300, 200);
    const to = centre(right, 300, -200);
    for (let i = 0; i <= 30; i++) {
      phone.send({ type: "aim", x: from.x + ((to.x - from.x) * i) / 30, y: from.y + ((to.y - from.y) * i) / 30 });
      await sleep(33);
    }
    phone.send({ type: "aim_off" });
    // The connection is still healthy if a throw goes through afterwards.
    assert(!phone.closed, "the PC closed the connection");
  });

  console.log("\nThrows");
  const text = `Fling test ${new Date().toISOString()} ✓ héllo`;
  const clipboardBefore = clipboard.getText();
  await check("text lands at the aim and ends up on the PC clipboard", async () => {
    const out = await throwItem(phone, { kind: "text", text }, { aim: centre(left, -200, -150), speed: 0.3 });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(out.result.action, "copied", "action");
    assert(out.landed, "no landed message");
    assertEqual(clipboard.getText(), text, "PC clipboard");
  });

  await check("a link is opened", async () => {
    const out = await throwItem(phone, { kind: "url", url: "https://example.com/fling-test" }, { aim: centre(right, 150, -100), speed: 0.9 });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(out.result.action, "opened", "action");
    assert(out.landed, "no landed message");
  });

  await check("a link that is not http or https is refused", async () => {
    const out = await throwItem(phone, { kind: "url", url: "javascript:alert(1)" }, { waitForLanding: false });
    assertEqual(out.result.ok, false, "ok");
    assertEqual(out.result.error, "bad_request", "error");
  });

  const png = makePng(640, 420);
  await check("a picture is stored and previewed", async () => {
    const item: Item = { kind: "image", name: "fling-test.png", mime: "image/png", size: png.length };
    const out = await throwItem(phone, item, { aim: centre(right, -250, 80), speed: 0.6, bytes: png });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(out.result.action, "previewed", "action");
    assertEqual(out.result.sha256, sha256(png), "sha256 from the PC");
    assert(out.landed, "no landed message");
    await assertStored(out.result.path, png);
  });

  const small = Buffer.from("A small file thrown by the Fling test client.\n".repeat(40));
  let firstPath = "";
  await check("a file is stored in Downloads/Fling", async () => {
    const item: Item = { kind: "file", name: "fling-test.txt", mime: "text/plain", size: small.length };
    const out = await throwItem(phone, item, { aim: centre(left, 250, 120), speed: 0.5, bytes: small });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(out.result.action, "saved", "action");
    assertEqual(out.result.sha256, sha256(small), "sha256 from the PC");
    assert(/[\\/]Fling[\\/]/.test(out.result.path), `not in a Fling folder: ${out.result.path}`);
    firstPath = out.result.path;
    await assertStored(firstPath, small);
  });

  await check("the same name again gets a number instead of overwriting", async () => {
    const item: Item = { kind: "file", name: "fling-test.txt", mime: "text/plain", size: small.length };
    const out = await throwItem(phone, item, { aim: centre(left, 250, 120), bytes: small });
    assert(out.result.path !== firstPath, "the second file reused the first one's path");
    assert(/ \(\d+\)\.txt$/.test(out.result.path), `no number in ${basename(out.result.path)}`);
    await assertStored(out.result.path, small);
    await assertStored(firstPath, small);
  });

  await check("a name with a path in it cannot leave the folder", async () => {
    const item: Item = { kind: "file", name: "..\\..\\fling-escape.txt", mime: "text/plain", size: small.length };
    const out = await throwItem(phone, item, { aim: null, bytes: small });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(dirname(out.result.path), dirname(firstPath), "folder");
    assertEqual(basename(out.result.path).replace(/ \(\d+\)/, ""), "fling-escape.txt", "name");
    await assertStored(out.result.path, small);
  });

  const big = randomBytes(bigMb * 1024 * 1024);
  await check(`a ${bigMb} MB file arrives intact in ${Math.ceil(big.length / CHUNK)} chunks`, async () => {
    const item: Item = { kind: "file", name: "fling-test-big.bin", mime: "application/octet-stream", size: big.length };
    const out = await throwItem(phone, item, { aim: centre(right, 0, 200), speed: 1, bytes: big });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(out.result.sha256, sha256(big), "sha256 from the PC");
    await assertStored(out.result.path, big);
    console.log(`        ${(bigMb / out.seconds).toFixed(0)} MB/s`);
  });

  await check("an empty file is accepted", async () => {
    const item: Item = { kind: "file", name: "fling-test-empty.txt", mime: "text/plain", size: 0 };
    const out = await throwItem(phone, item, { bytes: new Uint8Array(0) });
    assertEqual(out.result.ok, true, "ok");
    assertEqual((await stat(out.result.path)).size, 0, "size on disk");
    created.push(out.result.path);
  });

  await check("a wrong hash is rejected and nothing is left behind", async () => {
    const item: Item = { kind: "file", name: "fling-test-corrupt.txt", mime: "text/plain", size: small.length };
    const out = await throwItem(phone, item, { bytes: small, corruptHash: true, waitForLanding: false });
    assertEqual(out.result.ok, false, "ok");
    assertEqual(out.result.error, "hash_mismatch", "error");
    assert(!existsSync(join(dirname(firstPath), "fling-test-corrupt.txt")), "the corrupt file was kept");
  });

  await check("fewer bytes than announced are rejected", async () => {
    const item: Item = { kind: "file", name: "fling-test-short.txt", mime: "text/plain", size: small.length + 100 };
    const out = await throwItem(phone, item, { bytes: small, waitForLanding: false });
    assertEqual(out.result.ok, false, "ok");
    assertEqual(out.result.error, "size_mismatch", "error");
  });

  await check("more bytes than announced are rejected", async () => {
    const item: Item = { kind: "file", name: "fling-test-long.txt", mime: "text/plain", size: 10 };
    const out = await throwItem(phone, item, { bytes: small, waitForLanding: false });
    assertEqual(out.result.ok, false, "ok");
    assertEqual(out.result.error, "size_mismatch", "error");
  });

  await check("a cancelled transfer is dropped", async () => {
    const item: Item = { kind: "file", name: "fling-test-cancel.bin", mime: "application/octet-stream", size: big.length };
    const out = await throwItem(phone, item, { bytes: big, cancelAfter: CHUNK * 3, waitForLanding: false });
    assertEqual(out.result.ok, false, "ok");
    assertEqual(out.result.error, "cancelled", "error");
    assert(!existsSync(join(dirname(firstPath), "fling-test-cancel.bin")), "the cancelled file was kept");
  });

  console.log("\nFolders");
  const inside = (path: string, bytes: Uint8Array): Inside => ({ path, bytes: async () => bytes, size: bytes.length });
  const pages = [inside("read me.txt", small), inside("Day 1/one.png", png), inside("Day 2/late/two.bin", big.subarray(0, 3 * CHUNK + 17)), inside("empty.txt", new Uint8Array(0))];
  // A name nobody else has, so that cleaning up cannot take anything of the person's.
  const ours = `fling-test-${randomBytes(5).toString("hex")}`;
  const folders: string[] = [];
  /** Compares a stored folder with what was sent, file by file. */
  const assertFolder = async (path: string) => {
    folders.push(path);
    const there = await filesUnder(path);
    assertEqual(there.map((f) => f.path).join(" | "), pages.map((f) => f.path).sort((a, b) => a.localeCompare(b)).join(" | "), "files in the folder");
    for (const page of pages) assertEqual(sha256(await readFile(join(path, page.path))), sha256(await page.bytes()), `sha256 of ${page.path}`);
  };
  let firstFolder = "";
  await check("the PC says it takes folders", async () => {
    assert(phone.features.includes("folder"), `features: ${phone.features.join(", ")}`);
  });

  await check("a folder arrives whole, with the folders in it", async () => {
    const out = await throwFolder(phone, ours, pages, { aim: centre(right, -150, 60), speed: 0.7 });
    assertEqual(out.result.ok, true, "ok");
    assertEqual(out.result.action, "saved", "action");
    assert(out.landed, "no landed message");
    firstFolder = out.result.path;
    assertEqual(dirname(firstFolder), dirname(firstPath), "where it is");
    await assertFolder(firstFolder);
  });

  await check("the same folder again gets a number", async () => {
    const out = await throwFolder(phone, ours, pages);
    assertEqual(basename(out.result.path), `${ours} (2)`, "name");
    await assertFolder(out.result.path);
    await assertFolder(firstFolder);
  });

  await check("a text gets through while a folder is on its way", async () => {
    // The phone may throw words at any time; only files have to queue.
    const id = phone.id("t");
    phone.send({ type: "throw", id, aim: null, speed: 0.5, item: { kind: "folder", name: `${ours} during`, count: 1, size: small.length } });
    phone.send({ type: "folder_file", id, path: "a.txt", size: small.length });
    const words = await throwItem(phone, { kind: "text", text }, { aim: centre(left) });
    assertEqual(words.result.ok, true, "the text");
    await phone.sendBytes(small);
    phone.send({ type: "folder_file_end", id, sha256: sha256(small) });
    phone.send({ type: "throw_end", id, files: 1 });
    const result = await phone.expect("throw_result");
    assertEqual(result.id, id, "id");
    assertEqual(result.ok, true, "the folder");
    folders.push(result.path);
    await phone.expect("landed");
  });

  for (const [what, options, error] of [
    ["one file in it with a wrong hash", { corruptLast: true }, "hash_mismatch"],
    ["fewer files than the end says", { claim: 9 }, "size_mismatch"],
    ["giving up half-way", { cancelAfterFiles: 2 }, "cancelled"],
  ] as [string, FolderOptions, string][]) {
    await check(`${what} drops the whole folder`, async () => {
      const out = await throwFolder(phone, "fling-test-broken", pages, { ...options, waitForLanding: false });
      assertEqual(out.result.ok, false, "ok");
      assertEqual(out.result.error, error, "error");
      assert(!existsSync(join(dirname(firstPath), "fling-test-broken")), "the broken folder was kept");
    });
  }

  await check("a folder that does not say how many files it has is refused", async () => {
    const id = phone.id("t");
    phone.send({ type: "throw", id, aim: null, speed: 0.5, item: { kind: "folder", name: `${ours} uncounted`, count: 0, size: 0 } });
    phone.send({ type: "throw_end", id });
    const result = await phone.expect("throw_result");
    assertEqual(result.ok, false, "ok");
    assertEqual(result.error, "bad_request", "error");
  });

  await check("a file in it cannot leave the folder", async () => {
    const out = await throwFolder(phone, "fling-test-broken", [inside("../fling-escape-2.txt", small)], { waitForLanding: false });
    assertEqual(out.result.ok, false, "ok");
    assertEqual(out.result.error, "bad_request", "error");
    assert(!existsSync(join(dirname(firstPath), "fling-escape-2.txt")), "a file was written outside its folder");
  });

  await check("the connection still works after the failed transfers", async () => {
    const out = await throwItem(phone, { kind: "text", text }, { aim: centre(left) });
    assertEqual(out.result.ok, true, "ok");
  });

  await check("no temporary files are left in the folder", async () => {
    const leftovers = await readdir(join(dirname(firstPath), ".fling-arriving")).catch(() => []);
    assertEqual(leftovers.join(", "), "", "what is in .fling-arriving");
  });

  console.log("\nLandings");
  await check("a phone can choose how things arrive, and every phone hears of it", async () => {
    assert(phone.features.includes("landing"), `features: ${phone.features.join(", ")}`);
    assert(LANDINGS.includes(phone.landing), `unknown landing "${phone.landing}"`);
    const other = await connectPaired(url, state);
    const before = phone.landing;
    for (const landing of [...LANDINGS.filter((l) => l !== before), before]) {
      phone.send({ type: "set_landing", landing });
      assertEqual((await phone.expect("landing")).landing, landing, "what this phone hears");
      assertEqual((await other.expect("landing")).landing, landing, "what the other phone hears");
    }
    other.close();
    const again = await connectPaired(url, state);
    assertEqual(again.landing, before, "what a new connection is told");
    again.close();
  });

  await check("a landing nobody knows changes nothing", async () => {
    phone.send({ type: "set_landing", landing: "confetti" });
    const again = await connectPaired(url, state);
    assertEqual(again.landing, phone.landing, "landing");
    again.close();
    assert(!phone.closed, "the PC closed the connection");
  });

  console.log("\nPull");
  await check("copied text comes back as text", async () => {
    clipboard.setText("pulled by the test client → ok");
    const got = await pull(phone, centre(left));
    assertEqual(got.length, 1, "item count");
    assertEqual(got[0].item.kind, "text", "kind");
    assertEqual(got[0].item.text, "pulled by the test client → ok", "text");
  });

  await check("a copied address comes back as a link", async () => {
    clipboard.setText("https://example.com/pulled?x=1");
    const got = await pull(phone);
    assertEqual(got[0].item.kind, "url", "kind");
    assertEqual(got[0].item.url, "https://example.com/pulled?x=1", "url");
  });

  const pngPath = join(scratch, "clipboard-source.png");
  await writeFile(pngPath, png);
  await check("a copied bitmap comes back as a PNG", async () => {
    clipboard.setImage(pngPath);
    const got = await pull(phone, centre(right));
    assertEqual(got.length, 1, "item count");
    assertEqual(got[0].item.kind, "image", "kind");
    assertEqual(got[0].item.mime, "image/png", "mime");
    const bytes = got[0].bytes!;
    assertEqual(Buffer.from(bytes.subarray(0, 8)).toString("latin1"), "\x89PNG\r\n\x1a\n", "PNG signature");
    // IHDR holds the size: width at byte 16, height at byte 20.
    const view = new DataView(bytes.buffer, bytes.byteOffset);
    assertEqual(`${view.getUint32(16)}x${view.getUint32(20)}`, "640x420", "picture size");
  });

  const fileA = join(scratch, "pulled-a.txt");
  const fileB = join(scratch, "pulled-b.bin");
  const bytesB = randomBytes(700 * 1024);
  await writeFile(fileA, small);
  await writeFile(fileB, bytesB);
  await check("copied files come back byte for byte, in chunks", async () => {
    clipboard.setFiles([fileA, fileB, pngPath]);
    const got = await pull(phone);
    assertEqual(got.length, 3, "item count");
    const byName = Object.fromEntries(got.map((g) => [g.item.name, g]));
    assertEqual(byName["pulled-a.txt"].item.kind, "file", "kind of the text file");
    assertEqual(byName["clipboard-source.png"].item.kind, "image", "kind of the picture");
    assertEqual(sha256(byName["pulled-a.txt"].bytes!), sha256(small), "bytes of pulled-a.txt");
    assertEqual(sha256(byName["pulled-b.bin"].bytes!), sha256(bytesB), "bytes of pulled-b.bin");
    assertEqual(sha256(byName["clipboard-source.png"].bytes!), sha256(png), "bytes of the picture");
  });

  await check("an empty clipboard gives no items", async () => {
    clipboard.clear();
    const got = await pull(phone);
    assertEqual(got.length, 0, "item count");
  });

  console.log("\nGrab");
  // The PNG header holds the picture's size: width at byte 16, height at 20.
  const pngSize = (bytes: Uint8Array) => {
    const view = new DataView(bytes.buffer, bytes.byteOffset);
    return `${view.getUint32(16)}x${view.getUint32(20)}`;
  };

  await check("a drawn box comes back as a picture of exactly that size", async () => {
    const box = { x: left.x + 200, y: left.y + 300, width: 420, height: 260 };
    const got = await grab(phone, centre(left), { box, hoverMs: 300 });
    assertEqual(got.items.length, 1, "item count");
    assertEqual(got.items[0].item.kind, "image", "kind");
    assertEqual(got.items[0].item.mime, "image/png", "mime");
    assertEqual(pngSize(got.items[0].bytes!), "420x260", "picture size");
    assert(got.targets.some((t) => t.kind === "region"), "the phone was never told a box is the target");
  });

  await check("a box drawn up and to the left is the same box", async () => {
    const box = { x: right.x + 700, y: right.y + 500, width: -300, height: -200 };
    const got = await grab(phone, centre(right), { box });
    assertEqual(pngSize(got.items[0].bytes!), "300x200", "picture size");
  });

  await check("holding the button says what is under the marker", async () => {
    const got = await grab(phone, centre(right), { hoverMs: 600 });
    assert(got.targets.length > 0, "no grab_target arrived");
    const kinds = ["link", "file", "image", "window", "screen"];
    assert(kinds.includes(got.targets[0].kind), `unknown kind "${got.targets[0].kind}"`);
    assertEqual(got.items.length, 1, "item count");
  });

  await check("letting go at once still takes something", async () => {
    const got = await grab(phone, centre(left));
    assertEqual(got.items.length, 1, "item count");
  });

  await check("a box off every screen gives no items", async () => {
    const box = { x: 90000, y: 90000, width: 300, height: 200 };
    const got = await grab(phone, centre(left), { box });
    assertEqual(got.items.length, 0, "item count");
  });

  await check("a cancelled grab leaves the connection usable", async () => {
    phone.send({ type: "grab_aim", ...centre(left), box: null });
    await sleep(150);
    phone.send({ type: "grab_off" });
    clipboard.setText("after the cancelled grab");
    const got = await pull(phone);
    assertEqual(got[0].item.text, "after the cancelled grab", "text");
  });

  // Put back what was on the clipboard before the run, if it was text.
  if (clipboardBefore) clipboard.setText(clipboardBefore);
  phone.close();

  if (!flags.keep) {
    for (const path of new Set(created)) await rm(path, { force: true });
    // Only folders this run was told it made, by their own name.
    for (const path of new Set(folders)) if (basename(path).startsWith(ours)) await rm(path, { recursive: true, force: true });
    await rm(scratch, { recursive: true, force: true });
  }

  console.log(`\n${passed} passed, ${failed} failed${flags.keep ? "" : `, ${new Set(created).size} test files removed`}`);
  process.exitCode = failed > 0 ? 1 : 0;
}

// ----- command line ----------------------------------------------------------

type Flags = Record<string, string | undefined> & { url?: string; code?: string; lan?: string; keep?: string };

function parseArgs(argv: string[]): { words: string[]; flags: Flags } {
  const words: string[] = [];
  const flags: Flags = {};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (!arg.startsWith("--")) {
      words.push(arg);
      continue;
    }
    const name = arg.slice(2);
    const value = argv[i + 1];
    // A flag followed by another flag, or by nothing, is a switch.
    if (value === undefined || value.startsWith("--")) flags[name] = "true";
    else {
      flags[name] = value;
      i++;
    }
  }
  return { words, flags };
}

function parseBox(text: string | undefined): Box | null {
  if (!text) return null;
  const [x, y, width, height] = text.split(",").map(Number);
  if (![x, y, width, height].every(Number.isFinite)) throw new Error(`--box wants x,y,width,height in desktop pixels, got "${text}"`);
  return { x, y, width, height };
}

function parsePoint(text: string | undefined): Point | null {
  if (!text) return null;
  const [x, y] = text.split(",").map(Number);
  if (!Number.isFinite(x) || !Number.isFinite(y)) throw new Error(`--at wants x,y in desktop pixels, got "${text}"`);
  return { x, y };
}

const USAGE = `Fling test client: a fake phone for the PC app.

  node fling-test.ts discover                     list PCs found over mDNS
  node fling-test.ts pair [--code 123456]         pair and remember the token
  node fling-test.ts throw text <words>           throw text
  node fling-test.ts throw url <address>          throw a link
  node fling-test.ts throw image <path>           throw a picture
  node fling-test.ts throw file <path>            throw any file
  node fling-test.ts throw folder <path>          throw a folder with everything in it
  node fling-test.ts landing [name]               say how things arrive, or choose: silk, flock, glass, slam, surface
  node fling-test.ts pull [--out folder]          fetch the PC clipboard
  node fling-test.ts grab <x,y> [--hold seconds]  hold Grab there, then take what is outlined
  node fling-test.ts grab <x,y> --box x,y,w,h     take a screenshot of that box
  node fling-test.ts hover <x,y> [<x,y> ...]      hold Grab over each point and say what is outlined
  node fling-test.ts aim <x,y> [--for seconds]    hold the aim marker somewhere
  node fling-test.ts calibrate                    show the target on each display
  node fling-test.ts test [--code 123456]         run every check

Options
  --at x,y        where a throw lands, in desktop pixels (default: not calibrated)
  --speed 0..1    how hard the flick was (default 0.5)
  --url ws://...  skip discovery and connect here
  --lan           connect to the PC's network address instead of 127.0.0.1
  --big-mb N      size of the large file in "test" (default 24)
  --keep          leave the files "test" created in Downloads/Fling`;

async function main() {
  const { words, flags } = parseArgs(process.argv.slice(2));
  const [command, ...rest] = words;

  if (!command || command === "help" || flags.help) {
    console.log(USAGE);
    return;
  }

  if (command === "discover") {
    const found = await discover();
    if (found.length === 0) console.log("No Fling PC answered. Is the app running, and is mDNS allowed through the firewall?");
    for (const f of found) console.log(`${f.txt.name ?? f.name}  id ${f.txt.id}  port ${f.port}  ${f.addresses.join(", ")}`);
    return;
  }

  if (command === "test") {
    await runTests(flags);
    return;
  }

  const url = await findUrl(flags);
  const state = await loadState();

  if (command === "pair") {
    const phone = await Phone.connect(url);
    console.log(`Connected to ${phone.hello.server_name}. A code should now be showing on it.`);
    // Ask for the pairing first, then for the code: the PC only shows a code
    // once it has a request.
    phone.send({ type: "pair_request", protocol: PROTOCOL, device_id: state.deviceId, device_name: flags.name ?? "Fling test client" });
    await phone.expect("pair_pending");
    for (;;) {
      phone.send({ type: "pair_confirm", code: await askCode(flags) });
      const reply = await phone.next();
      if ("bytes" in reply) throw new Error("bytes in reply to pair_confirm");
      if (reply.json.type === "pair_ok") {
        state.tokens[phone.hello.server_id] = reply.json.token;
        await saveState(state);
        console.log(`Paired. ${reply.json.displays.length} display(s). Token saved to ${STATE_FILE}`);
        break;
      }
      console.log(`Refused: ${reply.json.reason}${reply.json.attempts_left ? `, ${reply.json.attempts_left} tries left` : ""}`);
      if (reply.json.reason !== "wrong_code" || flags.code) break;
    }
    phone.close();
    return;
  }

  const phone = await connectPaired(url, state);
  try {
    if (command === "throw") {
      const [kind, ...valueWords] = rest;
      const value = valueWords.join(" ");
      if (!value) throw new Error("throw needs a kind and a value. See: node fling-test.ts help");
      const options: ThrowOptions = { aim: parsePoint(flags.at), speed: Number(flags.speed ?? 0.5) };
      if (kind === "folder") {
        const files = await filesUnder(resolve(value));
        const out = await throwFolder(phone, basename(resolve(value)), files, options);
        console.log(out.result.ok ? `Landed: ${files.length} files -> ${out.result.path}` : `Failed: ${out.result.error} (${out.result.message})`);
        await sleep(400);
        return;
      }
      let item: Item;
      if (kind === "text") item = { kind, text: value };
      else if (kind === "url") item = { kind, url: value };
      else if (kind === "image" || kind === "file") {
        options.bytes = await readFile(resolve(value));
        item = { kind, name: basename(value), mime: mimeOf(value), size: options.bytes.length };
      } else throw new Error(`unknown kind "${kind}". Use text, url, image, file or folder.`);

      const out = await throwItem(phone, item, options);
      console.log(out.result.ok ? `Landed: ${out.result.action}${out.result.path ? ` -> ${out.result.path}` : ""}` : `Failed: ${out.result.error} (${out.result.message})`);
      // Stay connected a moment so the landing animation is not cut short.
      await sleep(400);
    } else if (command === "landing") {
      const [landing] = rest;
      if (!landing) {
        console.log(phone.landing || "This PC has only one way.");
        return;
      }
      if (!LANDINGS.includes(landing)) throw new Error(`landing wants one of ${LANDINGS.join(", ")}`);
      phone.send({ type: "set_landing", landing, try: true, aim: parsePoint(flags.at), speed: Number(flags.speed ?? 0.6) });
      if (landing !== phone.landing) await phone.expect("landing");
      console.log(`Things now arrive as ${landing}.`);
      await sleep(400);
    } else if (command === "pull") {
      const pulled = await pull(phone, parsePoint(flags.at));
      if (pulled.length === 0) console.log("The PC clipboard is empty.");
      const out = resolve(flags.out ?? join(HERE, "pulled"));
      for (const { item, bytes } of pulled) {
        if (!bytes) console.log(`${item.kind}: ${item.text ?? item.url}`);
        else {
          await mkdir(out, { recursive: true });
          const path = join(out, basename(item.name));
          await writeFile(path, bytes);
          console.log(`${item.kind}: ${item.name} (${bytes.length} bytes) -> ${path}`);
        }
      }
    } else if (command === "grab") {
      const at = parsePoint(rest[0]);
      if (!at) throw new Error("grab wants x,y in desktop pixels");
      const got = await grab(phone, at, { box: parseBox(flags.box), hoverMs: Number(flags.hold ?? 1) * 1000 });
      for (const t of got.targets) console.log(`outlined: ${t.kind}${t.label ? ` (${t.label})` : ""}`);
      if (got.items.length === 0) console.log("Nothing came back.");
      const out = resolve(flags.out ?? join(HERE, "pulled"));
      for (const { item, bytes } of got.items) {
        if (!bytes) console.log(`${item.kind}: ${item.text ?? item.url}`);
        else {
          await mkdir(out, { recursive: true });
          const path = join(out, basename(item.name));
          await writeFile(path, bytes);
          console.log(`${item.kind}: ${item.name} (${bytes.length} bytes) -> ${path}`);
        }
      }
      await sleep(500);
    } else if (command === "hover") {
      // Hold Grab over each point in turn and print what the PC outlines.
      const seconds = Number(flags.for ?? 0.7);
      for (const word of rest) {
        const at = parsePoint(word)!;
        for (let i = 0; i < seconds * 30; i++) {
          phone.send({ type: "grab_aim", ...at, box: null });
          await sleep(33);
        }
        // Collect what arrived while the marker sat there.
        await sleep(150);
        try {
          await phone.expect("__nothing__", 50);
        } catch {
          /* only here to drain the socket into phone.aside */
        }
        const seen = phone.aside.filter((m) => m.type === "grab_target");
        phone.aside = phone.aside.filter((m) => m.type !== "grab_target");
        const last = seen[seen.length - 1];
        console.log(`${word}: ${last ? `${last.kind}${last.label ? ` (${last.label})` : ""}` : "no change"}`);
      }
      phone.send({ type: "grab_off" });
      await sleep(200);
    } else if (command === "aim") {
      const at = parsePoint(rest[0]);
      if (!at) throw new Error("aim wants x,y in desktop pixels");
      const seconds = Number(flags.for ?? 3);
      for (let i = 0; i < seconds * 30; i++) {
        phone.send({ type: "aim", ...at });
        await sleep(33);
      }
      phone.send({ type: "aim_off" });
    } else if (command === "calibrate") {
      for (const d of phone.displays) {
        console.log(`Target on display ${d.id} (${d.width}x${d.height} at ${d.x},${d.y})`);
        phone.send({ type: "calibrate", display: d.id });
        await sleep(2000);
      }
      phone.send({ type: "calibrate", display: null });
      await sleep(200);
    } else {
      console.log(USAGE);
    }
  } finally {
    phone.close();
  }
}

main().catch((error) => {
  console.error(`\n${(error as Error).message}`);
  process.exitCode = 1;
});
