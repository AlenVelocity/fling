// The pocket in Fling's window, what stands in it, and the hand that touches it.
//
// What landed peeks out behind the lip, the newest in front. The lip is a line that
// springs (cloth.ts). It goes up when something is to be read on the front of the
// pocket, and swallows what stands in it. Nothing is drawn while nothing moves:
// `wake` starts the frames and they stop by themselves.

import { reducedMotion } from "../bridge";
import { type Cloths, type Palette, type Pocket, Rope, Sheet } from "../cloth/cloth";
import type { Face } from "../cloth/faces";
import { worldOn } from "../cloth/flat";
import { clamp, Spring, type Texture } from "../cloth/gl";

export interface Standing {
  key: string;
  face: Face;
  /** For somebody who cannot see it. */
  label: string;
  /** How much it pulls the lip down, 0 to 1. */
  weight: number;
  /** It only says something. It is not there to be opened or pulled out. */
  idle?: boolean;
}

interface Place {
  thing: Standing;
  sheet: Sheet;
  /** Its width as it stands there. */
  wide: number;
}

interface Touch {
  id: number;
  startX: number;
  startY: number;
  trail: { x: number; at: number }[];
  place: Place | null;
  kind: "press" | "leaf";
  from: number;
  /** How far the hand moves for one thing. It stays what it was when it began, or
   *  a slow hand would go back and forth between a wide thing and a narrow one. */
  step: number;
}

export type PocketColours = Palette & Pick<Pocket, "front" | "seam">;

/** Where the lip is: over the prints' feet, or up under the header. */
const LIP = { home: 248, up: 52 };
const SLACK = 22;
/** The most room a print gets, of which the lowest part is behind the lip. */
const PRINT = { width: 214, height: 222, hidden: 30 };
/** The same for a digit, and how far one is from the next. */
const DIGIT = { width: 46, height: 134, hidden: 30, apart: 52 };
/** How far one thing is from the next, as a part of both their half widths. It has
 *  to be past each other before the one behind may come to the front. */
const APART = (d: number) => {
  const t = Math.min(1, d);
  return 1.04 * (t * (2.12 - 1.06 * t)) * 0.62 + 0.24 * Math.max(0, d - 1);
};

export class PocketView {
  /** Another thing is in the middle now. */
  onFront: () => void = () => {};
  /** The front thing was clicked. */
  onOpen: (thing: Standing) => void = () => {};
  /** The front thing is being pulled out, and belongs to the pointer from now on. */
  onTake: (thing: Standing) => void = () => {};
  /** Something new has come down into it. */
  onLanded: () => void = () => {};
  /** Where the middle of the lip is, in every frame it is drawn in. */
  onLip: (y: number) => void = () => {};
  /** The thing that is in the middle or on its way there. */
  index = 0;
  /** The one in the middle, which the words under it are about. */
  private middle: Standing | null = null;

  private readonly world: Cloths;
  private readonly lip: Rope;
  private readonly level = new Spring(LIP.home, 170, 21);
  private readonly turn = new Spring(0, 150, 21);
  private readonly hover = new Spring(0, 260, 24);
  private row: Place[] = [];
  private touch: Touch | null = null;
  private frame = 0;
  private last = 0;
  private later: { in: number; act: () => void }[] = [];
  private wheelRests: number | undefined;
  private readonly textures = new Map<HTMLCanvasElement, Texture>();
  private running = false;
  private taken: Sheet | null = null;
  /** Side by side and not one behind the other: the digits of a code. */
  private abreast = false;
  private lifted = false;

  constructor(
    private readonly el: HTMLElement,
    canvas: HTMLCanvasElement,
    /** Real buttons at the places of the things, for the keyboard. */
    private readonly list: HTMLElement,
    private readonly width: number,
    height: number,
    colours: PocketColours,
  ) {
    this.world = worldOn(canvas, width, height, colours);
    this.lip = new Rope(width, LIP.home);
    this.lip.slack = SLACK;
    this.lip.offset = width / 2;
    this.lip.jump(LIP.home);
    this.world.pocket = { lip: this.lip, front: colours.front, seam: colours.seam };
    el.addEventListener("pointerdown", (event) => this.down(event));
    el.addEventListener("pointermove", (event) => this.move(event));
    el.addEventListener("pointerup", (event) => this.up(event));
    el.addEventListener("pointercancel", (event) => this.up(event));
    el.addEventListener("pointerleave", () => this.point(false));
    el.addEventListener("wheel", (event) => this.wheel(event), { passive: false });
  }

  set colours(colours: PocketColours) {
    this.world.palette = colours;
    this.world.pocket = { lip: this.lip, front: colours.front, seam: colours.seam };
    this.wake();
  }

  get length(): number {
    return this.row.length;
  }

  /** What is in the middle, whether or not it stays there. */
  get front(): Standing | null {
    return this.row[clamp(Math.round(this.turn.x), 0, this.row.length - 1)]?.thing ?? null;
  }

  /** The words change when something else gets to the middle, not before. */
  private tell() {
    const { front } = this;
    if (front?.key === this.middle?.key) return;
    this.middle = front;
    this.onFront();
  }

  // ----- what stands there -------------------------------------------------------

  /** Other things. Those that were there sink, and these come up out of the pocket
   *  one after the other. */
  fill(things: Standing[], rises = true, abreast = false) {
    for (const { sheet } of this.row) {
      if (rises) this.sink(sheet);
      else sheet.dead = true;
    }
    this.sunk.clear();
    this.abreast = abreast;
    this.index = 0;
    this.turn.jump(0);
    this.row = things.map((thing) => this.put(thing));
    this.arrange(true);
    this.middle = this.front;
    if (rises && !reducedMotion.matches) this.rise();
    this.listThings();
    this.wake();
  }

  /** The same things in other colours. */
  redress(things: Standing[]) {
    for (const place of this.row) {
      const thing = things.find((one) => one.key === place.thing.key);
      if (!thing) continue;
      place.thing = thing;
      place.sheet.thing.front = this.texture(thing.face.canvas);
      place.sheet.thing.plain = thing.face.plain;
    }
    this.wake();
  }

  /** The same pocket with other things in it. New ones fall in, those that are gone
   *  sink, and the rest make room. */
  update(things: Standing[]) {
    const known = new Map(this.row.map((place) => [place.thing.key, place]));
    if (!things.some((thing) => known.has(thing.key))) {
      this.fill(things);
      return;
    }
    const keys = new Set(things.map((thing) => thing.key));
    for (const { thing, sheet } of this.row) if (!keys.has(thing.key)) this.sink(sheet);
    const front = this.row[this.index]?.thing.key;
    const added = things.filter((thing) => !known.has(thing.key));
    this.row = things.map((thing) => {
      const place = known.get(thing.key);
      if (place) {
        place.thing = thing;
        return place;
      }
      return this.put(thing);
    });
    const at = things.findIndex((thing) => thing.key === front);
    // Everything stays where it was, and then turns to what is new.
    this.turn.x = at < 0 ? clamp(this.turn.x, 0, things.length - 1) : at + (this.turn.x - this.index);
    this.index = 0;
    this.turn.to = 0;
    this.arrange(false);
    added.forEach((thing, i) => {
      const place = this.row.find((one) => one.thing === thing);
      if (!place || reducedMotion.matches) return;
      const { sheet } = place;
      sheet.dim.jump(0);
      this.world.sheets.splice(this.world.sheets.indexOf(sheet), 1);
      this.after(0.12 + i * 0.12, () => {
        this.world.sheets.push(sheet);
        this.arrange(true, place);
        sheet.onLanded = () => this.onLanded();
        sheet.fall(sheet.along.x);
      });
    });
    this.listThings();
    this.wake();
  }

  /** The thing at `index` comes to the front. */
  leaf(index: number) {
    this.index = clamp(index, 0, Math.max(0, this.row.length - 1));
    this.turn.to = this.index;
    this.placeList();
    this.wake();
  }

  /** The lip goes up over everything, so that its front can be read, or comes down
   *  again and lets it out. */
  lift(up: boolean) {
    if (this.lifted === up) return;
    this.lifted = up;
    this.level.to = up ? LIP.up : LIP.home;
    this.list.hidden = up;
    if (!reducedMotion.matches) {
      // A line that is pulled away quickly trails in its middle.
      this.lip.hit(this.width / 2, 150, up ? 900 : -700);
      if (!up) this.rise(0.05);
    }
    this.wake();
  }

  /** Everything comes up out of the pocket. */
  emerge() {
    if (!reducedMotion.matches) this.rise();
    this.wake();
  }

  /** How large something of this size stands there. */
  scaleOf(width: number, height: number): number {
    return Math.min(PRINT.width / width, PRINT.height / height);
  }

  /** The front thing answers. */
  nudge() {
    const place = this.row[this.index];
    if (!place || reducedMotion.matches) return;
    place.sheet.deep.v -= 330;
    this.lip.hit(this.width / 2, 70, 260);
    this.wake();
  }

  /** What was pulled out is back, or gone from the hand. */
  returned() {
    const { taken } = this;
    if (!taken) return;
    this.taken = null;
    taken.dead = false;
    if (!this.world.sheets.includes(taken)) this.world.sheets.push(taken);
    this.arrange(true);
    if (!reducedMotion.matches) taken.fall(taken.along.x);
    this.wake();
  }

  /** Each comes up when it is its turn, the front one first. */
  private rise(after = 0) {
    this.row.forEach(({ sheet }, i) => {
      const far = this.abreast ? i : Math.min(3, Math.abs(i - this.turn.x));
      sheet.deep.jump(sheet.tall + 40);
      sheet.hang(sheet.along.x);
      this.sunk.add(sheet);
      this.after(after + far * 0.055, () => {
        this.sunk.delete(sheet);
      });
    });
  }
  /** Down in the pocket, until it is their turn to come up. */
  private readonly sunk = new Set<Sheet>();

  private sink(sheet: Sheet) {
    if (reducedMotion.matches) {
      sheet.dead = true;
      return;
    }
    sheet.leaving = true;
    sheet.deep.to = sheet.tall + 90;
    this.after(0.5, () => (sheet.dead = true));
  }

  private put(thing: Standing): Place {
    const { width, height } = thing.face;
    const most = this.abreast ? DIGIT : PRINT;
    const scale = Math.min(most.width / width, most.height / height);
    const sheet = new Sheet({ width, height, front: this.texture(thing.face.canvas), bare: true, plain: thing.face.plain }, this.lip, Math.max(9.5, Math.min(width, height) / 16));
    sheet.stands = true;
    sheet.scale.jump(scale);
    this.world.sheets.push(sheet);
    return { thing, sheet, wide: width * scale };
  }

  /** Where everything is for how far it has been leafed. */
  private arrange(now: boolean, only?: Place) {
    const { x: turn } = this.turn;
    this.row.forEach((place, i) => {
      if (only && only !== place) return;
      const { sheet } = place;
      if (this.abreast) {
        sheet.z = 20 + (i % 2) * 5;
        this.stand(sheet, (i - (this.row.length - 1) / 2) * DIGIT.apart, DIGIT.hidden - [0, 5, 1, 6, 2, 4][i % 6], [-0.022, 0.016, -0.012, 0.02, -0.016, 0.022][i % 6], now);
        return;
      }
      const d = i - turn;
      const far = Math.abs(d);
      const beside = this.row[clamp(i - Math.sign(d), 0, this.row.length - 1)] ?? place;
      const near = clamp(1 - far);
      const along = Math.sign(d) * APART(far) * (place.wide + beside.wide) * 0.5;
      const low = PRINT.hidden + (1 - near) * 20 + Math.max(0, far - 1) * 34 - near * 10 * this.hover.x;
      const lean = Math.sign(d) * Math.min(1.6, far) * 0.085;
      sheet.z = 12 + near * 26;
      sheet.hushed = clamp((far - 0.22) / 0.32);
      // Under a page nothing pulls at the lip, or the page would move with it.
      sheet.weight = this.lifted ? 0 : near * (2000 + place.thing.weight * 26000);
      this.stand(sheet, along, low, lean, now);
    });
  }

  private stand(sheet: Sheet, along: number, low: number, lean: number, now: boolean) {
    const deep = this.lifted ? sheet.tall + 40 : low;
    // Leafing is moved by the hand or by one spring, so nothing lags behind it.
    sheet.along.jump(along);
    sheet.lean.jump(lean);
    if (now) {
      sheet.deep.jump(deep);
      sheet.hang(along);
    } else if (!this.sunk.has(sheet)) sheet.deep.to = deep;
  }

  private texture(source: HTMLCanvasElement): Texture {
    let texture = this.textures.get(source);
    if (!texture) this.textures.set(source, (texture = this.world.texture(source)));
    return texture;
  }

  /** Lets go of the pictures nothing stands with any more. */
  tidy() {
    const used = new Set(this.world.sheets.map((sheet) => sheet.thing.front));
    for (const [source, texture] of this.textures) {
      if (used.has(texture)) continue;
      this.world.forget(texture);
      this.textures.delete(source);
    }
  }

  // ----- buttons at the places of the things ------------------------------------

  private listThings() {
    const focused = this.list.contains(document.activeElement);
    this.list.replaceChildren(
      ...this.row.map(({ thing }, i) => {
        const item = document.createElement("li");
        if (thing.idle) {
          item.setAttribute("aria-label", thing.label);
          return item;
        }
        const button = document.createElement("button");
        button.type = "button";
        button.setAttribute("aria-label", thing.label);
        button.addEventListener("focus", () => {
          if (this.index !== i) this.leaf(i);
        });
        button.addEventListener("click", () => {
          this.nudge();
          this.onOpen(this.row[i].thing);
        });
        item.append(button);
        return item;
      }),
    );
    if (focused) this.focus();
    this.placeList();
  }

  private placeList() {
    // Whoever has the keyboard on one of them goes along.
    if (this.list.contains(document.activeElement)) this.focus();
    this.row.forEach((_, i) => this.placeButton(i));
  }

  /** As much of a thing as can be seen over the lip. The lip gives under a heavy one. */
  private placeButton(i: number) {
    const button = this.list.children[i]?.firstElementChild as HTMLElement | null | undefined;
    if (!button) return;
    const { wide, sheet } = this.row[i];
    const mouth = this.lip.at(this.width / 2);
    const tall = sheet.tall - PRINT.hidden;
    Object.assign(button.style, {
      left: `${this.width / 2 - wide / 2}px`,
      top: `${mouth - tall}px`,
      width: `${wide}px`,
      height: `${tall - 8}px`,
    });
  }

  /** Gives the keyboard to the front thing. */
  focus() {
    this.list.children[this.index]?.querySelector("button")?.focus({ preventScroll: true });
  }

  // ----- the hand ----------------------------------------------------------------

  private at(event: PointerEvent): { x: number; y: number } {
    const box = this.world.canvas.getBoundingClientRect();
    return { x: event.clientX - box.left, y: event.clientY - box.top };
  }

  private under(x: number, y: number): Place | null {
    if (this.lifted || this.abreast || y > this.lip.at(clamp(x, 0, this.width))) return null;
    const order = [...this.row].sort((a, b) => Math.abs(a.sheet.middle - this.width / 2) - Math.abs(b.sheet.middle - this.width / 2));
    return order.find(({ thing, sheet }) => !thing.idle && sheet !== this.taken && sheet.state === "hangs" && sheet.near(x, y) >= 0) ?? null;
  }

  /** The front one comes up a little under the pointer. */
  private point(over: boolean) {
    const to = over && !reducedMotion.matches ? 1 : 0;
    this.el.style.cursor = over ? "grab" : "";
    if (this.hover.to === to) return;
    this.hover.to = to;
    this.wake();
  }

  private down(event: PointerEvent) {
    if (event.button !== 0 || (event.target as HTMLElement).closest("button")) return;
    const { x, y } = this.at(event);
    this.el.setPointerCapture(event.pointerId);
    this.touch = { id: event.pointerId, startX: x, startY: y, trail: [{ x, at: event.timeStamp }], place: this.under(x, y), kind: "press", from: this.turn.x, step: (this.row[this.index]?.wide ?? this.width) * 0.72 };
    this.wake();
  }

  private move(event: PointerEvent) {
    const { x, y } = this.at(event);
    const { touch } = this;
    if (!touch) {
      const place = event.pointerType === "mouse" ? this.under(x, y) : null;
      this.point(Boolean(place) && place === this.row[this.index]);
      return;
    }
    if (event.pointerId !== touch.id) return;
    touch.trail = [...touch.trail.filter((spot) => event.timeStamp - spot.at < 100), { x, at: event.timeStamp }];
    const dx = x - touch.startX;
    const dy = y - touch.startY;
    if (touch.kind === "press" && Math.hypot(dx, dy) > 6) {
      const index = touch.place ? this.row.indexOf(touch.place) : -1;
      if (index === this.index && Math.abs(dy) > Math.abs(dx) * 0.9) {
        this.take(index);
        return;
      }
      touch.kind = "leaf";
      touch.startX = x;
    }
    if (touch.kind === "leaf" && this.row.length && !this.lifted && !this.abreast) {
      const to = touch.from - (x - touch.startX) / touch.step;
      const last = this.row.length - 1;
      // Beyond the first and the last it gives a little and no more.
      this.turn.jump(to < 0 ? -0.35 * (1 - Math.exp(to * 1.6)) : to > last ? last + 0.35 * (1 - Math.exp((last - to) * 1.6)) : to);
      this.peek();
    }
    this.wake();
  }

  private take(index: number) {
    this.touch = null;
    this.point(false);
    const { sheet, thing } = this.row[index];
    this.taken = sheet;
    sheet.dead = true;
    this.lip.hit(this.width / 2, 90, -760);
    this.wake();
    this.onTake(thing);
  }

  private up(event: PointerEvent) {
    const { touch } = this;
    if (!touch || event.pointerId !== touch.id) return;
    this.touch = null;
    if (touch.kind === "leaf") {
      const [first, last] = [touch.trail[0], touch.trail[touch.trail.length - 1]];
      const speed = (first.x - last.x) / Math.max(1 / 60, (last.at - first.at) / 1000);
      this.settle(speed);
    } else if (touch.place && event.type === "pointerup") {
      const index = this.row.indexOf(touch.place);
      if (index === this.index) {
        this.nudge();
        this.onOpen(touch.place.thing);
      } else if (index >= 0) this.leaf(index);
    }
    this.wake();
  }

  private wheel(event: WheelEvent) {
    event.preventDefault();
    if (this.row.length < 2 || this.touch || this.lifted || this.abreast) return;
    const by = Math.abs(event.deltaX) > Math.abs(event.deltaY) ? event.deltaX : event.deltaY;
    const unit = event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 24 : 1;
    this.turn.jump(clamp(this.turn.x + (by * unit) / 170, -0.2, this.row.length - 0.8));
    this.peek();
    window.clearTimeout(this.wheelRests);
    this.wheelRests = window.setTimeout(() => this.settle(0), 90);
    this.wake();
  }

  /** By hand it is always the one in the middle. */
  private peek() {
    const index = clamp(Math.round(this.turn.x), 0, this.row.length - 1);
    if (index === this.index) return;
    this.index = index;
    this.placeList();
  }

  private settle(speed: number) {
    if (!this.row.length) return;
    // A flick goes one further, never past things unseen.
    const flick = Math.abs(speed) > 320 ? Math.sign(speed) * 0.5 : 0;
    const index = clamp(Math.round(this.turn.x + flick), 0, this.row.length - 1);
    this.turn.v = clamp(speed / 160, -9, 9);
    this.leaf(index);
  }

  // ----- the clock ----------------------------------------------------------------

  private after(seconds: number, act: () => void) {
    this.later.push({ in: seconds, act });
  }

  /** Frames only while the window can be seen. */
  run(on: boolean) {
    this.running = on;
    if (on) this.wake();
    else {
      cancelAnimationFrame(this.frame);
      this.frame = 0;
    }
  }

  wake() {
    if (this.frame || !this.running) return;
    this.last = performance.now();
    this.frame = requestAnimationFrame((now) => this.tick(now));
  }

  private tick(now: number) {
    this.frame = 0;
    // After a hiccup it carries on instead of catching up.
    const dt = clamp((now - this.last) / 1000, 1 / 240, 1 / 30);
    this.last = now;
    this.step(dt);
    this.draw(Math.min(3, window.devicePixelRatio || 1));
    if (this.busy) this.frame = requestAnimationFrame((then) => this.tick(then));
  }

  private get busy(): boolean {
    return this.world.busy || this.later.length > 0 || Boolean(this.touch) || !this.level.still() || !this.turn.still(0.001) || !this.hover.still(0.01);
  }

  /** One step of everything. The demo page calls this by hand. */
  step(dt: number) {
    for (const item of this.later) item.in -= dt;
    const due = this.later.filter((item) => item.in <= 0);
    this.later = this.later.filter((item) => item.in > 0);
    for (const item of due) item.act();

    if (reducedMotion.matches) {
      this.beStill();
      return;
    }
    this.level.step(dt);
    if (!this.touch || this.touch.kind === "press") this.turn.step(dt);
    this.hover.step(dt);
    this.lip.y = this.level.x;
    this.arrange(false);
    this.tell();
    this.world.step(dt);
  }

  /** With motion turned off everything is where it belongs, flat and at once. */
  private beStill() {
    for (const spring of [this.level, this.turn, this.hover]) spring.jump(spring.to);
    this.lip.jump(this.level.x);
    this.sunk.clear();
    this.world.sweep();
    this.arrange(true);
    this.tell();
    for (const sheet of this.world.sheets) sheet.asleep = true;
  }

  /** Draws at once, for a picture that is about to be taken of the page. */
  now() {
    this.draw(Math.min(3, window.devicePixelRatio || 1));
  }

  draw(density: number) {
    this.world.draw(density);
    this.onLip(this.lip.at(this.width / 2));
    if (this.list.contains(document.activeElement)) this.placeButton(this.index);
  }
}
