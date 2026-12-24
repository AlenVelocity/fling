// The monitor on the page about landings, which plays how each one looks.

import { FILM, type Landing, type LandingId, LANDINGS } from "./cards";

export class Monitor {
  readonly el = document.createElement("canvas");
  private readonly films = new Map<LandingId, HTMLImageElement>();
  private playing: LandingId = "silk";
  private began = 0;
  private frame = 0;
  private drawn = "";

  constructor(private readonly still: MediaQueryList) {
    this.el.className = "monitor";
    this.el.setAttribute("aria-hidden", "true");
  }

  /** The films are only needed by somebody who wants to choose. */
  async load(): Promise<void> {
    await Promise.all(
      LANDINGS.map(async ({ id, film }: Landing) => {
        if (this.films.has(id)) return;
        const picture = new Image();
        picture.src = film;
        await picture.decode().then(
          () => this.films.set(id, picture),
          () => {},
        );
      }),
    );
  }

  play(id: LandingId) {
    this.playing = id;
    this.began = performance.now();
    cancelAnimationFrame(this.frame);
    this.tick(this.began);
  }

  stop() {
    cancelAnimationFrame(this.frame);
    this.films.clear();
  }

  private tick(now: number) {
    this.frame = requestAnimationFrame((then) => this.tick(then));
    const film = this.films.get(this.playing);
    if (!film) return;
    const { frames, columns, rows, perSecond, rest } = FILM;
    const at = Math.floor((Math.max(0, now - this.began) / 1000) * perSecond) % (frames + rest);
    const n = this.still.matches ? frames - 1 : Math.min(frames - 1, at);
    const key = `${this.playing} ${n}`;
    if (key === this.drawn) return;
    this.drawn = key;
    const [w, h] = [film.naturalWidth / columns, film.naturalHeight / rows];
    if (this.el.width !== w) [this.el.width, this.el.height] = [w, h];
    this.el.getContext("2d")!.drawImage(film, (n % columns) * w, Math.floor(n / columns) * h, w, h, 0, 0, w, h);
  }
}
