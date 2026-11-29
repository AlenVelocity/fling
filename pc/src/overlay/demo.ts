// Demo mode: the overlay in a plain browser tab, with no app behind it.
// Run `npm run dev` in pc/ and open http://localhost:1420/overlay.html.
// It exists so the animation can be judged and tuned without a phone.

import type { Incoming, Progress, Settled } from "./overlay";

interface Handlers {
  onIncoming(inc: Incoming): void;
  onProgress(p: Progress): void;
  onSettled(s: Settled): void;
  onAim(p: { x: number; y: number }): void;
  onAimOff(): void;
  onCalibrate(state: { on: boolean }): void;
  onLiftoff(p: { x: number; y: number }): void;
}

type Kind = Incoming["kind"];

const SAMPLES: Record<Kind, { title: string; subtitle: string }> = {
  text: { title: "Standup moved to 10:30, room 4. Bring the printouts.", subtitle: "Text" },
  url: { title: "en.wikipedia.org", subtitle: "/wiki/Paper_plane" },
  file: { title: "Q3 report final.pdf", subtitle: "1.2 MB" },
  image: { title: "IMG_2041.jpg", subtitle: "3.4 MB" },
};

export function run(h: Handlers) {
  document.body.classList.add("demo");

  const hint = document.createElement("div");
  hint.className = "demo-hint";
  document.body.append(hint);

  let kind: Kind = "file";
  let speed = 0.6;
  let aiming = false;
  let calibrating = false;
  let count = 0;

  const describe = () => {
    hint.textContent = `Click to throw a ${kind} (keys 1 text, 2 link, 3 file, 4 picture). Speed ${speed.toFixed(1)} (arrow keys). A aim, C calibrate, P pull.`;
  };
  describe();

  function throwAt(x: number, y: number, as: Kind = kind, flick = speed, fail = false) {
    const key = `demo:${++count}`;
    const sample = SAMPLES[as];
    h.onIncoming({ key, kind: as, ...sample, x, y, origin_x: window.innerWidth / 2, speed: flick });

    const landsIn = 900 - 340 * flick;
    if (as === "file" || as === "image") {
      // Bytes trickle in for a while after the card has landed.
      const size = 1_200_000;
      let received = 0;
      const timer = window.setInterval(() => {
        received = Math.min(size, received + size / 14);
        h.onProgress({ key, received, size });
        if (received >= size) {
          window.clearInterval(timer);
          h.onSettled(
            fail
              ? { key, ok: false, action: "saved", title: null, subtitle: "It arrived damaged", path: null, rect: null, preview: null }
              : as === "image"
                ? {
                    key,
                    ok: true,
                    action: "previewed",
                    title: sample.title,
                    subtitle: "",
                    path: "demo",
                    rect: { x: x - 240, y: y - 180, width: 480, height: 360 },
                    preview: "demo",
                  }
                : { key, ok: true, action: "saved", title: sample.title, subtitle: "Saved to Downloads/Fling", path: "demo", rect: null, preview: null },
          );
        }
      }, 90);
      return;
    }
    window.setTimeout(() => {
      h.onSettled({
        key,
        ok: !fail,
        action: as === "url" ? "opened" : "copied",
        title: null,
        subtitle: fail ? "Could not reach the clipboard" : as === "url" ? "Opened in your browser" : "Copied to clipboard",
        path: null,
        rect: null,
        preview: null,
      });
    }, landsIn + 80);
  }

  window.addEventListener("pointerdown", (e) => {
    if ((e.target as HTMLElement).closest(".card")) return;
    throwAt(e.clientX, e.clientY);
  });
  window.addEventListener("pointermove", (e) => {
    if (aiming) h.onAim({ x: e.clientX, y: e.clientY });
  });
  window.addEventListener("keydown", (e) => {
    const kinds: Record<string, Kind> = { "1": "text", "2": "url", "3": "file", "4": "image" };
    if (kinds[e.key]) kind = kinds[e.key];
    if (e.key === "ArrowUp") speed = Math.min(1, speed + 0.2);
    if (e.key === "ArrowDown") speed = Math.max(0, speed - 0.2);
    if (e.key === "a") {
      aiming = !aiming;
      if (!aiming) h.onAimOff();
    }
    if (e.key === "c") {
      calibrating = !calibrating;
      h.onCalibrate({ on: calibrating });
    }
    if (e.key === "p") h.onLiftoff({ x: window.innerWidth / 2, y: window.innerHeight / 2 });
    describe();
  });

  // For driving the demo from a script.
  Object.assign(window, { flingDemo: { throwAt, ...h } });
}
