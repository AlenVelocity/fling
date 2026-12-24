import { LANDINGS, type LandingName } from "../../pc/src/landings";
import { Gl } from "../../pc/src/landings/gl";
import type { Landing, Point } from "../../pc/src/landings/landing";
import { Screen, ScreenKit } from "../../pc/src/landings/screen";

// A still of our own wallpaper, never a capture of the visitor's screen.
export function wallpaper(canvas: HTMLCanvasElement, w: number, h: number) {
  const density = Math.min(devicePixelRatio, 2, Math.sqrt(2200000 / (w * h)));
  canvas.width = Math.round(w * density);
  canvas.height = Math.round(h * density);
  const pen = canvas.getContext("2d", { willReadFrequently: true })!;
  pen.scale(density, density);
  const css = getComputedStyle(canvas);
  pen.fillStyle = css.getPropertyValue("--field");
  pen.fillRect(0, 0, w, h);
  const r = Math.min(w * 0.42, h * 0.32);
  pen.translate(w / 2, h * 0.44);
  pen.strokeStyle = css.getPropertyValue("--ink");
  pen.globalAlpha = 0.22;
  for (let i = 1; i <= 7; i++) {
    pen.lineWidth = i === 7 ? 3 : 1.5;
    pen.beginPath();
    pen.arc(0, 0, (r * i) / 7, 0, Math.PI * 2);
    pen.stroke();
  }
  for (let i = 0; i < 120; i++) {
    pen.rotate(Math.PI / 60);
    pen.fillStyle = pen.strokeStyle;
    pen.fillRect(-1, r + 5, 2, i % 5 === 0 ? 12 : 5);
  }
  pen.globalAlpha = 0.65;
  pen.fillRect(-16, -1.5, 32, 3);
  pen.fillRect(-1.5, -16, 3, 32);
  return pen;
}

export class Air {
  private gl: Gl;
  private screen?: Screen;
  private landings = new Map<LandingName, Landing>();
  private frame = 0;
  private cancel?: () => void;
  constructor(
    private canvas: HTMLCanvasElement,
    private desk: CanvasRenderingContext2D,
    w: number,
    h: number,
  ) {
    const density = Math.min(devicePixelRatio, 1.6, Math.sqrt(1350000 / (w * h)));
    canvas.width = Math.round(w * density);
    canvas.height = Math.round(h * density);
    this.gl = new Gl(canvas, w, h);
  }

  // Hover or keyboard focus gives the driver a head start on compiling
  // the next set of programs. Touch can go straight to throw.
  prepare(name: LandingName) {
    if (this.landings.has(name)) return;
    try {
      this.landings.set(name, LANDINGS[name].make(this.gl));
    } catch {
      /* Retry on demand. */
    }
  }

  throw(
    name: LandingName,
    source: HTMLCanvasElement,
    width: number,
    to: Point,
    power: number,
    finish: (failed: boolean) => void,
  ) {
    this.stop();
    const g = this.gl,
      gl = g.gl;
    this.prepare(name);
    const flight = this.landings.get(name)!;
    // Slam dents the bare surface. Glass and Surface need the rings to bend.
    if (name === "glass" || name === "surface") {
      if (!this.screen) {
        const { width, height } = this.desk.canvas;
        const data = this.desk.getImageData(0, 0, width, height).data;
        this.screen = new Screen(g, new ScreenKit(g), {
          width,
          height,
          bytes: new Uint8Array(data.buffer),
          bgra: false,
          windows: [],
        });
      }
      flight.see(this.screen);
    }
    const picture = { ...g.texture(source), width, height: width * 1.1 };
    const from = { x: g.W * 0.5, y: g.H + width };
    let last = performance.now(),
      elapsed = 0;
    let body: ReturnType<Landing["throw"]> | undefined;
    let settled = false;
    this.cancel = () => {
      flight.reset();
      g.drop(picture);
    };
    const draw = (now: number) => {
      try {
        if (gl.isContextLost() || elapsed > 6) throw Error("No more frames");
        const dt = Math.min(0.05, Math.max(0, (now - last) / 1000));
        last = now;
        elapsed += dt;
        if (g.ready) {
          body ??= flight.throw({ picture, from, to, power, crowd: 0, late: 0, seed: Math.random() * 1000 });
          g.time += dt;
          flight.step(dt);
          // Dust and ripples can outlast the print.
          if (!settled && body.still && !flight.using) {
            flight.forget(body);
            settled = true;
            finish(false);
          }
          if (settled && !flight.busy) {
            this.stop();
            return;
          }
          this.clear();
          flight.draw();
          this.canvas.hidden = false;
        }
        this.frame = requestAnimationFrame(draw);
      } catch {
        this.stop();
        if (!settled) finish(true);
      }
    };
    this.frame = requestAnimationFrame(draw);
  }

  private clear() {
    const g = this.gl,
      gl = g.gl;
    g.to(null);
    gl.disable(gl.DEPTH_TEST);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
  }
  stop() {
    cancelAnimationFrame(this.frame);
    this.canvas.hidden = true;
    this.cancel?.();
    this.cancel = undefined;
  }
  dispose() {
    this.stop();
    this.screen?.free();
    this.gl.gl.getExtension("WEBGL_lose_context")?.loseContext();
  }
}
