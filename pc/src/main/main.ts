// The tray window. It shows one of three things: a pairing code, a short
// confirmation right after pairing, or who is linked.

import "@fontsource-variable/gabarito";
import "../tokens.css";
import "./main.css";
import { call, inTauri, on } from "../bridge";

interface UiState {
  server_name: string;
  address: string;
  phones: { id: string; name: string; connected: boolean }[];
  pairing: { code: string; device_name: string; seconds_left: number } | null;
  just_paired: string | null;
}

type Mode = "pairing" | "paired" | "idle";

const view = document.getElementById("view") as HTMLElement;
const address = document.getElementById("address") as HTMLElement;
const closeButton = document.getElementById("close") as HTMLButtonElement;
const folderButton = document.getElementById("folder") as HTMLButtonElement;

let state: UiState | null = null;
let shownMode: Mode | null = null;
let shownKey = "";
/** The phone whose "Forget" was pressed once and is waiting for a second press. */
let confirmingForget: string | null = null;
let confirmTimer: number | undefined;

function modeOf(s: UiState): Mode {
  if (s.pairing) return "pairing";
  if (s.just_paired) return "paired";
  return "idle";
}

function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
}

function markup(s: UiState): string {
  if (s.pairing) {
    const digits = [...s.pairing.code]
      .map((d, i) => `${i === 3 ? '<span class="gap"></span>' : ""}<span style="--i:${i}">${escapeHtml(d)}</span>`)
      .join("");
    return `
      <p class="lead">Type this on</p>
      <h1>${escapeHtml(s.pairing.device_name)}</h1>
      <div class="code" role="img" aria-label="Pairing code ${[...s.pairing.code].join(" ")}">${digits}</div>
      <button class="quiet" id="cancel" type="button">Cancel</button>`;
  }

  if (s.just_paired) {
    return `
      <h1>Linked with ${escapeHtml(s.just_paired)}.</h1>
      <p>On the phone, point at the middle of each screen and tap to calibrate.</p>`;
  }

  const here = s.phones.find((p) => p.connected);
  const heading = here
    ? `<h1>${escapeHtml(here.name)} is here.</h1><p>Share something to Fling on it, aim at a screen and flick.</p>`
    : s.phones.length > 0
      ? `<h1>Waiting for your phone.</h1><p>Open Fling on it. It finds this computer by itself.</p>`
      : `<h1>No phone yet.</h1><p>Open Fling on your phone, on the same Wi-Fi. It finds this computer and asks for a code.</p>`;

  const rows = s.phones
    .map((p) => {
      const asking = confirmingForget === p.id;
      return `
        <li>
          <span class="name">${escapeHtml(p.name)}</span>
          ${p.connected ? '<span class="here">here now</span>' : ""}
          <button class="quiet" type="button" data-forget="${escapeHtml(p.id)}">${asking ? "Click again to forget" : "Forget"}</button>
        </li>`;
    })
    .join("");

  return heading + (rows ? `<ul class="phones">${rows}</ul>` : "");
}

function render(s: UiState) {
  state = s;
  address.textContent = s.address;
  closeButton.setAttribute("aria-label", s.pairing ? "Cancel pairing" : "Hide Fling");

  const mode = modeOf(s);
  const key = JSON.stringify([mode, s.pairing?.code, s.pairing?.device_name, s.just_paired, s.phones, confirmingForget]);
  if (key === shownKey) return;
  shownKey = key;

  // Within the same mode (a phone connects, "Forget" is armed) the content
  // just updates. Only a change of mode gets the fade.
  const current = view.firstElementChild as HTMLElement | null;
  if (mode === shownMode && current) {
    current.innerHTML = markup(s);
    return;
  }
  shownMode = mode;

  const next = document.createElement("div");
  next.className = "view is-entering";
  next.innerHTML = markup(s);

  const swapIn = () => {
    view.replaceChildren(next);
    // Read a layout value so the starting style is applied before it changes.
    void next.offsetWidth;
    next.classList.remove("is-entering");
  };

  if (current) {
    current.classList.add("is-leaving");
    window.setTimeout(swapIn, 110);
  } else {
    swapIn();
  }
}

view.addEventListener("click", (event) => {
  const button = (event.target as HTMLElement).closest("button");
  if (!button || !state) return;

  if (button.id === "cancel") {
    void call("cancel_pairing");
    return;
  }

  const id = button.dataset.forget;
  if (!id) return;
  window.clearTimeout(confirmTimer);
  if (confirmingForget === id) {
    confirmingForget = null;
    void call("forget_device", { id });
  } else {
    // Forgetting a phone means pairing it again, so ask once, in place.
    confirmingForget = id;
    confirmTimer = window.setTimeout(() => {
      confirmingForget = null;
      if (state) render(state);
    }, 3000);
  }
  render(state);
});

closeButton.addEventListener("click", () => {
  void call(state?.pairing ? "cancel_pairing" : "hide_main");
});
folderButton.addEventListener("click", () => void call("open_downloads"));
window.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !state?.pairing) void call("hide_main");
});
// A right click would offer "Reload" and "Inspect", which make no sense here.
window.addEventListener("contextmenu", (event) => event.preventDefault());

async function start() {
  await on<UiState>("state", render);
  const first = await call<UiState>("get_state");
  if (first) render(first);

  if (!inTauri) {
    // Plain browser: show sample states so the window can be designed.
    // ?view=pairing | paired | empty | waiting, default is "here".
    const sample = new URLSearchParams(location.search).get("view") ?? "here";
    const fold = { id: "a", name: "Galaxy Z Fold7", connected: sample === "here" };
    render({
      server_name: "ALEN-PC",
      address: "192.168.1.24:47800",
      phones: sample === "empty" || sample === "pairing" ? [] : [fold, { id: "b", name: "Pixel 9", connected: false }],
      pairing: sample === "pairing" ? { code: "483920", device_name: "Galaxy Z Fold7", seconds_left: 120 } : null,
      just_paired: sample === "paired" ? "Galaxy Z Fold7" : null,
    });
  }
}

void start();
