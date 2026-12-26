// What is printed on the front of the pocket once it has gone up: the phones, the
// ways to land, and the options.

import { call, reducedMotion } from "../bridge";
import { type LandingId, LANDINGS } from "./cards";
import type { UiState } from "./main";
import { Monitor } from "./monitor";
import { shorten } from "./words";

export type PageName = "phones" | "landing" | "options";

/** How long a landing is looked at before it is meant. */
const MEANT = 420;

type Child = Node | string;
function el<K extends keyof HTMLElementTagNameMap>(name: K, about: Record<string, string> = {}, ...children: Child[]): HTMLElementTagNameMap[K] {
  const made = document.createElement(name);
  for (const [key, value] of Object.entries(about)) made.setAttribute(key, value);
  made.append(...children);
  return made;
}

function button(text: Child[], act: () => void, about: Record<string, string> = {}): HTMLButtonElement {
  const made = el("button", { type: "button", ...about }, ...text);
  made.addEventListener("click", act);
  return made;
}

export class Page {
  onDark: (dark: boolean) => void = () => {};

  private name: PageName | null = null;
  private readonly monitor = new Monitor(reducedMotion);
  /** The phone whose "Forget" was pressed once and is waiting for a second press. */
  private confirming: string | null = null;
  /** The phone that was to be forgotten and is still paired. */
  private stuck: string | null = null;
  private confirmTimer: number | undefined;
  private copied = false;
  /** On a Mac, what Fling may do. */
  private may = { screen: true, apps: true };
  private chosen: LandingId | null = null;
  private choosing: number | undefined;
  private clearing: number | undefined;

  constructor(private readonly el: HTMLElement, private readonly state: () => UiState | null) {}

  title(name: PageName): string {
    return { phones: "Phones", landing: "Landing", options: "Options" }[name];
  }

  show(name: PageName | null) {
    window.clearTimeout(this.clearing);
    this.confirming = this.stuck = null;
    if (!name) {
      // It goes down with the lip, and is gone when nobody can see it.
      this.el.classList.add("is-away");
      this.clearing = window.setTimeout(() => {
        this.name = null;
        this.el.hidden = true;
        this.el.replaceChildren();
        this.monitor.stop();
      }, 260);
      return;
    }
    this.name = name;
    this.el.hidden = false;
    this.write();
    this.el.classList.add("is-away");
    requestAnimationFrame(() => this.el.classList.remove("is-away"));
    if (name === "landing") {
      void this.monitor.load().then(() => this.name === "landing" && this.monitor.play(this.landing));
    }
    void this.look();
  }

  /** Whether Fling may look at the screen can change while it runs. */
  async look() {
    const may = await call<{ screen: boolean; apps: boolean }>("allowed");
    if (!may || (may.screen === this.may.screen && may.apps === this.may.apps)) return;
    this.may = may;
    this.write();
  }

  write() {
    const state = this.state();
    if (!state || !this.name) return;
    const at = [...this.el.querySelectorAll("button")].indexOf(document.activeElement as HTMLButtonElement);
    this.el.replaceChildren(...{ phones: () => this.phones(state), landing: () => this.landings(), options: () => this.options(state) }[this.name]());
    if (at >= 0) this.el.querySelectorAll("button")[at]?.focus();
  }

  // ----- phones --------------------------------------------------------------------

  private phones({ phones, address }: UiState): Child[] {
    const rows = phones.map((phone) => {
      const asked = this.confirming === phone.id;
      const how = this.stuck === phone.id ? "Could not forget it. Is the disk full?" : phone.connected ? "Here now" : "Not here";
      const words = el("div", {}, el("b", {}, shorten(phone.name, 236, "750 21px")), el("small", {}, how));
      const forget = button([asked ? "Sure?" : "Forget"], () => this.forget(phone.id), { "aria-label": asked ? `Really forget ${phone.name}?` : `Forget ${phone.name}` });
      return el("div", { class: "row" }, words, forget);
    });
    const more = el("p", { style: "margin-top:14px" }, `Open Fling on ${phones.length ? "another" : "a"} phone to pair it. If it cannot find this computer, enter this address:`);
    const where = button([this.copied ? "Copied" : address], () => this.copy(address), { class: "plain seam", "aria-label": `Copy ${address}` });
    return [el("div", { class: "phones" }, ...rows), more, where];
  }

  private forget(id: string) {
    window.clearTimeout(this.confirmTimer);
    if (this.confirming === id) {
      this.confirming = null;
      void call<boolean>("forget_device", { id }).then((done) => {
        this.stuck = done === false ? id : null;
        this.write();
      });
    } else {
      // Forgetting a phone means pairing it again, so ask once, in place.
      this.confirming = id;
      this.confirmTimer = window.setTimeout(() => {
        this.confirming = null;
        this.write();
      }, 3000);
    }
    this.write();
  }

  private copy(address: string) {
    const say = (copied: boolean) => {
      this.copied = copied;
      this.write();
    };
    void navigator.clipboard.writeText(address).then(() => {
      say(true);
      window.setTimeout(() => say(false), 1400);
    });
  }

  // ----- landing --------------------------------------------------------------------

  private get landing(): LandingId {
    return this.chosen ?? this.state()?.landing ?? "silk";
  }

  private landings(): Child[] {
    const all = LANDINGS.map(({ id, name }, i) => {
      const on = id === this.landing;
      const one = button([name], () => this.choose(id), { role: "radio", "aria-checked": String(on), tabindex: on ? "0" : "-1" });
      one.addEventListener("keydown", (event) => {
        const by = event.key === "ArrowRight" ? 1 : event.key === "ArrowLeft" ? -1 : 0;
        if (!by) return;
        event.preventDefault();
        const next = LANDINGS[(i + by + LANDINGS.length) % LANDINGS.length];
        this.choose(next.id);
        this.el.querySelector<HTMLElement>('[aria-checked="true"]')?.focus();
      });
      return one;
    });
    const under = [button(["Try it"], () => this.choose(this.landing, 0), { class: "plain seam" })];
    // It lands without that as well, and has less to work with.
    if (!this.may.screen && LANDINGS.find(({ id }) => id === this.landing)?.sees) {
      under.push(button(["Let it see the screen"], () => void call("permit", { kind: "screen" }), { class: "plain seam" }));
    }
    return [
      this.monitor.el,
      el("div", { class: "ways", role: "radiogroup", "aria-label": "How things land" }, ...all),
      el("div", { class: "under" }, ...under),
    ];
  }

  /** The computer changes over, and plays it once on the screen. Going past one on
   *  the way to another does not count. */
  private choose(id: LandingId, wait = MEANT) {
    if (id !== this.landing) {
      this.chosen = id;
      this.write();
    }
    this.monitor.play(id);
    window.clearTimeout(this.choosing);
    this.choosing = window.setTimeout(() => {
      void call("set_landing", { landing: id }).then(() => {
        if (this.chosen === id) this.chosen = null;
      });
    }, wait);
  }

  // ----- options --------------------------------------------------------------------

  private options({ dark, version, update }: UiState): Child[] {
    const colour = (on: boolean, name: string) => button([name], () => this.onDark(on), { role: "radio", "aria-checked": String(dark === on) });
    const rows: Child[] = [
      el("div", { class: "row" }, el("b", {}, "Theme"), el("div", { class: "either", role: "radiogroup", "aria-label": "Theme" }, colour(false, "Yellow"), colour(true, "Dark"))),
    ];
    if (!this.may.screen) rows.push(this.allow("See the screen", "For grabs, and for how things land", "screen"));
    if (!this.may.apps) rows.push(this.allow("Look into apps", "To grab links and pull selected text", "apps"));
    rows.push(this.act("What landed", "Downloads/Fling", "Open", "Open the folder Downloads/Fling", () => void call("open_downloads")));
    const get = update ? [button(["Download"], () => void call("update_get"), { "aria-label": `Download Fling ${update.version}` })] : [];
    const fling = el("div", {}, el("b", {}, "Fling"), el("small", {}, update ? `${update.version} is out` : version));
    rows.push(el("div", { class: "row" }, fling, el("div", { class: "both" }, ...get, button(["Quit"], () => void call("quit"), { "aria-label": "Quit Fling" }))));
    return rows;
  }

  private allow(name: string, why: string, kind: "screen" | "apps") {
    return this.act(name, why, "Allow", `Allow: ${name}`, () => void call("permit", { kind }));
  }

  /** What it is on the left, and what can be done with it on the right. */
  private act(name: string, more: string, does: string, label: string, act: () => void) {
    return el("div", { class: "row" }, el("div", {}, el("b", {}, name), el("small", {}, more)), button([does], act, { "aria-label": label }));
  }
}
