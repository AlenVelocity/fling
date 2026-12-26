// The window in a plain browser tab, with no app behind it. Run `npm run dev`
// in pc/ and open http://localhost:1420/. It is drawn at its real size in the
// corner of the page.
//
//   ?files=0..9   how many things have landed
//   ?view=pairing | paired | empty | away   (no phone, or one that is not here)
//   ?names=long   names nobody would give a file, but phones do
//   ?two          two phones
//   ?page=phones | landing | options
//   ?update       there is a newer Fling (=later once it was put off, =mac on a Mac)
//   ?dark
//   ?hand         nothing moves until flingDemo.step(ms) is called
//
// Keys: l something lands, p a phone asks to pair, y it typed the code,
// n the pairing is called off, o hide and open the window again.

import type { UiState } from "./main";
import type { PageName } from "./page";
import type { PocketView } from "./pocket";
import type { RecentFile } from "./prints";

interface Handlers {
  render(state: UiState): void;
  refresh(arrives: boolean, list?: RecentFile[]): Promise<void>;
  shown(): Promise<void>;
  hidden(): void;
  go(page: PageName | null): void;
  pocket: PocketView;
}

const LONG = "Quarterly_report_for_the_whole_of_the_northern_region_FINAL_final_v3_really_this_one (2).pdf";

export async function run(h: Handlers) {
  const ask = new URLSearchParams(location.search);
  const view = ask.get("view") ?? "here";
  const long = ask.get("names") === "long";
  document.documentElement.classList.add("demo");
  document.head.append(
    Object.assign(document.createElement("style"), {
      textContent: "html.demo{background:#8a8a8a}html.demo body{width:340px;height:420px}",
    }),
  );

  const minute = 60_000;
  type Thing = Omit<RecentFile, "modified">;
  const file = (path: string, name: string, size: string): Thing => ({ path, name, size, kind: "file", peek: [] });
  const picture = (path: string, name: string, size: string): Thing => ({ path, name, size, kind: "image", peek: [] });
  const [beach, dusk, fog] = [await photo(4000, 3000, 1), await photo(3000, 4000, 2), await photo(1920, 1080, 3)];
  const peek = (path: string, name: string) => ({ path, name, kind: "image" as const });
  const pool: Thing[] = [
    picture(beach, "IMG_20261224_053311.jpg", "3.4 MB"),
    { path: "demo/f", name: long ? "Photos from the trip we took last summer" : "Lisbon", size: "214 files, 1.7 GB", kind: "folder", peek: [peek(dusk, "a.jpg"), peek(beach, "b.jpg"), peek(fog, "c.jpg")] },
    file("demo/a", long ? LONG : "Q3 report final.pdf", "1.2 MB"),
    picture(dusk, "PXL_20261220_164502913.jpg", "2.9 MB"),
    file("demo/e", "invoices.zip", "14.8 MB"),
    file("demo/c", "boarding-pass.pkpass", "88 KB"),
    { path: "demo/g", name: "Taxes 2026", size: "38 files, 61.2 MB", kind: "folder", peek: [{ path: "", name: "form.pdf", kind: "file" }, { path: "", name: "sum.xlsx", kind: "file" }] },
    file("demo/h", "voice note 12.m4a", "2.2 MB"),
    file("demo/i", "budget.xlsx", "61 KB"),
  ];
  const landings: Thing[] = [
    file("demo/l1", "Lease, signed.docx", "640 KB"),
    picture(fog, "Screenshot_20261224-0601.png", "1.1 MB"),
    { path: "demo/l3", name: "Old", size: "Empty", kind: "folder", peek: [] },
  ];
  const ages = [0.4, 4, 26, 180, 27 * 60, 90 * 60, 5 * 24 * 60, 12 * 24 * 60, 40 * 24 * 60];
  let list = pool
    .slice(0, Number(ask.get("files") ?? (view === "empty" ? 0 : 9)))
    .map((thing, i) => ({ ...thing, modified: Date.now() - ages[i] * minute }));

  const fold = { id: "a", name: long ? "Alen's extremely long phone name, 40 let" : "Galaxy Z Fold7", connected: view !== "away" };
  let state: UiState = {
    server_name: "Desk PC",
    address: "192.168.1.24:47800",
    phones: view === "empty" ? [] : ask.has("two") ? [fold, { id: "b", name: "Pixel 9", connected: false }] : [fold],
    pairing: null,
    just_paired: view === "paired" ? fold.name : null,
    landing: "silk",
    dark: ask.has("dark"),
    version: "0.2.1",
    update: ask.has("update") ? { version: "0.3.0", later: ask.get("update") === "later", asks_again: ask.get("update") === "mac" } : null,
  };
  const set = (change: Partial<UiState>) => h.render((state = { ...state, ...change }));

  let count = 0;
  const demo = {
    pocket: h.pocket,
    go: h.go,
    set,
    show() {
      h.render(state);
      const done = h.shown();
      if (ask.has("hand")) h.pocket.run(false);
      return done;
    },
    hide: () => h.hidden(),
    pair: (code = "483920", name = fold.name) => set({ pairing: { code, device_name: name, seconds_left: 120 }, just_paired: null }),
    typed: () => set({ pairing: null, just_paired: fold.name, phones: [fold] }),
    done: () => set({ just_paired: null }),
    update: (version = "0.3.0") => set({ update: { version, later: false, asks_again: false } }),
    later: () => state.update && set({ update: { ...state.update, later: true } }),
    cancel: () => set({ pairing: null }),
    land() {
      const next = landings[count % landings.length];
      list = [{ ...next, modified: Date.now() + count++ }, ...list].slice(0, 9);
      return h.refresh(true, list);
    },
    remove(index = 0) {
      list = list.filter((_, i) => i !== index);
      return h.refresh(true, list);
    },
    /** For `?hand`: the cloth and the words move on together. */
    step(ms: number) {
      for (let rest = ms; rest > 0.01; rest -= 1000 / 60) h.pocket.step(Math.min(rest, 1000 / 60) / 1000);
      h.pocket.draw(window.devicePixelRatio || 1);
      for (const animation of document.getAnimations()) {
        animation.pause();
        const at = Number(animation.currentTime ?? 0) + ms;
        const end = Number(animation.effect?.getComputedTiming().endTime ?? 0);
        if (at >= end) animation.finish();
        else animation.currentTime = at;
      }
    },
  };
  Object.assign(window, { flingDemo: demo });

  window.addEventListener("keydown", (event) => {
    if (event.key === "l") void demo.land();
    if (event.key === "p") demo.pair(String(100000 + Math.floor(Math.random() * 900000)));
    if (event.key === "y") demo.typed();
    if (event.key === "n") demo.cancel();
    if (event.key === "o") {
      demo.hide();
      window.setTimeout(() => void demo.show(), 250);
    }
  });

  if (view === "pairing") state.pairing = { code: "483920", device_name: fold.name, seconds_left: 120 };
  await h.refresh(false, list); // the faces are made before it is opened
  if (!ask.has("closed")) await demo.show();
  const page = ask.get("page") as PageName | null;
  if (page) h.go(page);
}

/** A picture as big as a phone takes them, drawn here so none has to be
 *  shipped with the app. */
async function photo(width: number, height: number, which: number): Promise<string> {
  const canvas = Object.assign(document.createElement("canvas"), { width, height });
  const brush = canvas.getContext("2d")!;
  const [sky, sun, far, near] = [
    [],
    ["#7cc4e8", "#fff1c9", "#3f7f6b", "#1f4a3d"],
    ["#f2835c", "#ffe08a", "#7a3b58", "#2e1b33"],
    ["#e9eef2", "#4a78ff", "#cdd6de", "#1d242b"],
  ][which];
  const size = Math.max(width, height);
  brush.fillStyle = sky;
  brush.fillRect(0, 0, width, height);
  brush.fillStyle = sun;
  brush.beginPath();
  brush.arc(width * 0.68, height * 0.34, size * 0.11, 0, 7);
  brush.fill();
  [far, near].forEach((color, layer) => {
    brush.fillStyle = color;
    brush.beginPath();
    brush.moveTo(0, height);
    for (let x = 0; x <= width; x += width / 40) {
      const hill = Math.sin((x / width) * (4 + layer * 3) + which * 2 + layer) * size * 0.06;
      brush.lineTo(x, height * (0.58 + layer * 0.17) + hill);
    }
    brush.lineTo(width, height);
    brush.fill();
  });
  const blob = await new Promise<Blob | null>((done) => canvas.toBlob(done, "image/jpeg", 0.9));
  return URL.createObjectURL(blob!);
}
