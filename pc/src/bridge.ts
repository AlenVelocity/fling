// The only place the pages touch Tauri. Outside the app (a plain browser tab
// on the Vite dev server) every call is a no-op, which is what lets the
// overlay run its demo mode in a browser.

export const inTauri = "__TAURI_INTERNALS__" in window;

/** Calls a Rust command. Resolves to `undefined` outside the app. */
export async function call<T = void>(command: string, args?: Record<string, unknown>): Promise<T | undefined> {
  if (!inTauri) {
    console.debug("[fling] call", command, args ?? "");
    return undefined;
  }
  const { invoke } = await import("@tauri-apps/api/core");
  try {
    return await invoke<T>(command, args);
  } catch (error) {
    console.error(`[fling] ${command} failed`, error);
    return undefined;
  }
}

/** Listens for an event the Rust side sends to this window. */
export async function on<T>(event: string, handler: (payload: T) => void): Promise<void> {
  if (!inTauri) return;
  const { getCurrentWebviewWindow } = await import("@tauri-apps/api/webviewWindow");
  await getCurrentWebviewWindow().listen<T>(event, (e) => handler(e.payload));
}

/** This window's label, for example "overlay-0-1". Empty outside the app. */
export async function windowLabel(): Promise<string> {
  if (!inTauri) return "";
  const { getCurrentWebviewWindow } = await import("@tauri-apps/api/webviewWindow");
  return getCurrentWebviewWindow().label;
}

/** A URL the page can load a stored file from. */
export async function fileUrl(path: string): Promise<string> {
  if (!inTauri) return path;
  const { convertFileSrc } = await import("@tauri-apps/api/core");
  return convertFileSrc(path);
}

/** Where a page finds a picture the app holds for it (handoff.rs). In the
 *  demo a picture is an address already. */
export async function pictureUrl(picture: number | string): Promise<string> {
  if (typeof picture === "string") return picture;
  const { convertFileSrc } = await import("@tauri-apps/api/core");
  return convertFileSrc(String(picture), "fling");
}

/** On a Mac the overlay is told where the pointer is, because the web view only
 *  hears of it while it is pressed, and goes by that place ever after. */
export const toldPointer = inTauri && navigator.userAgent.includes("Macintosh");

export const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
