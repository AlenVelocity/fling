// The window of a thrown picture.
//
// The app makes it hidden, waits for `preview_ready`, and shows it when the
// picture on the overlay has come to rest, exactly over that one. So it draws the
// same pixels in the same place, and the shadow the overlay has.

import "../tokens.css";
import "./preview.css";
import { call, fileUrl, on } from "../bridge";
import { photo } from "../overlay/photo";

/** Room for the shadow, in CSS pixels. AIR in preview.rs is the same. */
const AIR = 10;

const frame = document.getElementById("frame") as HTMLElement;
const grip = document.getElementById("grip") as HTMLElement;

/** Draws it as large as the window has room for. */
function draw(image: HTMLImageElement) {
  const s = window.devicePixelRatio || 1;
  // A whole number of the screen's pixels, or it would lie between them.
  const air = Math.ceil(AIR * s);
  const page = document.documentElement.getBoundingClientRect();
  const width = Math.max(1, Math.round(page.width * s) - 2 * air);
  const height = Math.max(1, Math.round(page.height * s) - 2 * air);
  document.body.style.setProperty("--air", `${air / s}px`);
  const shown = frame.firstElementChild as HTMLCanvasElement | null;
  if (shown?.width === width && shown.height === height) return;
  const picture = photo(image, width, height);
  picture.setAttribute("role", "img");
  picture.setAttribute("aria-label", image.alt);
  picture.style.width = `${width / s}px`;
  picture.style.height = `${height / s}px`;
  frame.replaceChildren(picture);
}

async function start() {
  const info = await call<{ path: string; name: string }>("preview_info");
  if (!info) {
    await call("preview_ready", { ok: false });
    return;
  }
  document.title = info.name;

  const image = new Image();
  image.alt = info.name;
  image.src = await fileUrl(info.path);
  try {
    await image.decode();
  } catch {
    // A format the browser engine cannot decode (HEIC, for one). The app
    // closes this window and the picture is saved like any other file.
    await call("preview_ready", { ok: false });
    return;
  }
  draw(image);
  // Moved to a monitor with another scale, it has other pixels to fill.
  window.addEventListener("resize", () => draw(image));
  await call("preview_ready", { ok: true });

  document.getElementById("reveal")?.addEventListener("click", () => void call("reveal", { path: info.path }));
  document.getElementById("close")?.addEventListener("click", () => void call("preview_close"));
  grip.addEventListener("dblclick", () => void call("open_file", { path: info.path }));
  window.addEventListener("keydown", (event) => {
    if (event.key === "Escape") void call("preview_close");
  });
  window.addEventListener("contextmenu", (event) => event.preventDefault());
  await on<boolean>("pointer", (over) => document.body.classList.toggle("is-under", over));
}

void start();
