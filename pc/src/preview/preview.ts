// The preview window for a thrown picture.
//
// The app creates this window hidden, waits for `preview_ready`, and shows it
// only after the overlay's card has grown to the same rectangle.

import "../tokens.css";
import "./preview.css";
import { call, fileUrl, on } from "../bridge";

const frame = document.getElementById("frame") as HTMLElement;
const grip = document.getElementById("grip") as HTMLElement;

async function start() {
  // The picture fades in once the window is actually on screen.
  await on<null>("shown", () => document.body.classList.add("is-shown"));

  const info = await call<{ path: string; name: string }>("preview_info");
  if (!info) {
    await call("preview_ready", { ok: false });
    return;
  }
  document.title = info.name;

  const picture = document.createElement("img");
  picture.id = "picture";
  picture.alt = info.name;
  picture.draggable = false;
  picture.src = await fileUrl(info.path);
  frame.append(picture);
  try {
    await picture.decode();
    await call("preview_ready", { ok: true });
  } catch {
    // A format the browser engine cannot decode (HEIC, for one). The app
    // closes this window and shows the file as a toast instead.
    await call("preview_ready", { ok: false });
    return;
  }

  document.getElementById("reveal")?.addEventListener("click", () => void call("reveal", { path: info.path }));
  document.getElementById("close")?.addEventListener("click", () => void call("preview_close"));
  grip.addEventListener("dblclick", () => void call("open_file", { path: info.path }));
  window.addEventListener("keydown", (event) => {
    if (event.key === "Escape") void call("preview_close");
  });
  window.addEventListener("contextmenu", (event) => event.preventDefault());
}

void start();
