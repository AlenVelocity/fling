import { useLayoutEffect, useRef, useState } from "react";
import { prints } from "./prints";
import { Air, wallpaper } from "./screen";

const effects = ["silk", "flock", "glass", "slam", "surface"] as const;
type Effect = (typeof effects)[number];
type Aim = { x: number; y: number; power: number };
type Props = { closing: boolean; index: number; source: HTMLCanvasElement; aim: Aim; back: () => void };
const clamp = (x: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, x));

export function LandingView({ closing, index, source, aim, back }: Props) {
  const [shot, shoot] = useState<{ effect: Effect; aim: Aim }>({ effect: prints[index].effect, aim });
  const box = useRef<HTMLDivElement>(null);
  const desk = useRef<HTMLCanvasElement>(null);
  const still = useRef<HTMLCanvasElement>(null);
  const air = useRef<Air | null>(null);
  const [[w, h], resize] = useState([0, 0]);
  const settled = useRef<typeof shot | null>(null);
  const width = Math.round(Math.min(w * 0.54, h * 0.4, 435));
  const last = useRef({ x: 0, y: 0 });
  const x = clamp(shot.aim.x * w, width / 2 + 12, w - width / 2 - 12);
  const y = clamp(shot.aim.y * h, h * 0.12 + width * 0.55, h * 0.77 - width * 0.55);
  useLayoutEffect(() => {
    // Use the actual CSS box, which can differ from innerHeight by
    // a fraction of a pixel even before the phone toolbar moves.
    if (!w) {
      const { width, height } = box.current!.getBoundingClientRect();
      resize([width, height]);
      return;
    }
    // Resizing rebuilds the GPU context. Keep it alive through launch and
    // flight, then pick up the latest size when the print comes to rest.
    let pending: number | undefined;
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry.contentRect;
      clearTimeout(pending);
      if (settled.current !== shot || !width || !height || (w === width && h === height)) return;
      pending = window.setTimeout(() => resize([width, height]), 150);
    });
    observer.observe(box.current!);
    return () => {
      clearTimeout(pending);
      observer.disconnect();
    };
  }, [w, h, shot]);
  useLayoutEffect(() => {
    if (!w) return;
    const pen = wallpaper(desk.current!, w, h);
    const layer = document.createElement("canvas");
    layer.hidden = true;
    box.current!.append(layer);
    const reduced = matchMedia("(prefers-reduced-motion: reduce)");
    if (!reduced.matches) {
      try {
        air.current = new Air(layer, pen, w, h);
      } catch {
        /* The paper can land without a GPU. */
      }
    }
    return () => {
      air.current?.dispose();
      air.current = null;
      layer.remove();
    };
  }, [w, h]);
  useLayoutEffect(() => {
    if (!w) return;
    const sheet = still.current!;
    sheet.width = source.width;
    sheet.height = source.height;
    sheet.getContext("2d")!.drawImage(source, 0, 0);
    if (settled.current === shot) {
      // Reposition the print without throwing it again.
      last.current = { x, y };
      sheet.hidden = false;
      return;
    }
    const replay = !sheet.hidden && shot.aim !== aim;
    sheet.hidden = true;
    const reduced = matchMedia("(prefers-reduced-motion: reduce)").matches;
    let fallbackAnimation: Animation | undefined;
    const settle = () => {
      settled.current = shot;
      const rect = box.current!.getBoundingClientRect();
      if (rect.width !== w || rect.height !== h) resize([rect.width, rect.height]);
    };
    const land = (failed: boolean) => {
      sheet.hidden = false;
      last.current = { x, y };
      if (!failed || reduced) {
        settle();
        return;
      }
      const fallback: Record<Effect, Keyframe[]> = {
        glass: [
          { transform: "scale(.25)", opacity: 0 },
          { transform: "scale(1.06)", offset: 0.7 },
          { transform: "none" },
        ],
        flock: [
          { opacity: 0, clipPath: "inset(100% 0 0 0)", transform: "translateY(80px)" },
          { opacity: 1, clipPath: "inset(0)", transform: "none" },
        ],
        slam: [
          { transform: "scale(1.9) rotate(9deg)", opacity: 0 },
          { transform: "scale(.95)", opacity: 1, offset: 0.45 },
          { transform: "none" },
        ],
        surface: [
          { opacity: 0, transform: "translateY(55px) scale(.72)" },
          { opacity: 1, transform: "none" },
        ],
        silk: [
          { transform: `translate(${(w / 2 - x) * 0.6}px,${h - y + width}px) rotate(-17deg)` },
          { transform: "translateY(-12px) rotate(3deg)", offset: 0.76 },
          { transform: "none" },
        ],
      };
      fallbackAnimation = sheet.animate(fallback[shot.effect], {
        duration: 520,
        easing: "cubic-bezier(.2,.72,.25,1)",
      });
      fallbackAnimation.onfinish = settle;
    };
    const play = () => {
      if (!air.current || reduced) return land(true);
      try {
        air.current.throw(shot.effect, source, width, { x, y }, shot.aim.power, land);
      } catch {
        land(true);
      }
    };
    // Let the print clear the top edge before entering through the bottom.
    if (replay && !reduced) {
      sheet.hidden = false;
      const old = `translate(${last.current.x - x}px,${last.current.y - y}px)`;
      sheet.animate(
        [
          { opacity: 1, transform: old },
          { opacity: 0, transform: old + " scale(.78) translateY(30px)" },
        ],
        { duration: 135, fill: "forwards" },
      );
    }
    const timer = setTimeout(
      () => {
        sheet.getAnimations().forEach((a) => a.cancel());
        sheet.hidden = true;
        play();
      },
      reduced ? 0 : shot.aim === aim ? 290 : replay ? 135 : 0,
    );
    return () => {
      clearTimeout(timer);
      if (fallbackAnimation) fallbackAnimation.onfinish = null;
      air.current?.stop();
      sheet.getAnimations().forEach((a) => a.cancel());
    };
  }, [shot, w, h, source, aim, width, x, y]);
  const start = useRef(0);
  const drag = useRef(false);
  return (
    <div className="demo" inert={closing}>
      <div
        className="screen"
        data-effect={shot.effect}
        ref={box}
        onPointerDown={(e) => {
          start.current = e.clientY;
          e.currentTarget.setPointerCapture(e.pointerId);
          drag.current = true;
        }}
        onPointerMove={(e) => {
          if (!drag.current) return;
          const el = still.current!;
          el.style.translate = `0 ${Math.max(0, e.clientY - start.current) * 0.76}px`;
        }}
        onLostPointerCapture={() => {
          drag.current = false;
          const el = still.current;
          if (!el) return;
          if (el.style.translate && !matchMedia("(prefers-reduced-motion: reduce)").matches)
            el.animate([{ translate: el.style.translate }, { translate: "0px" }], {
              duration: 230,
              easing: "ease-out",
            });
          el.style.translate = "";
        }}
        onPointerUp={(e) => {
          if (e.clientY - start.current > 70) back();
          else if (e.clientY - start.current < 10) {
            const rect = e.currentTarget.getBoundingClientRect();
            const x = (e.clientX - rect.left) / rect.width;
            const y = (e.clientY - rect.top) / rect.height;
            shoot({ effect: shot.effect, aim: { x, y, power: 0.8 } });
          }
        }}
      >
        <canvas ref={desk} />
        <canvas className="landed" style={{ width, left: x - width / 2, top: y - width * 0.55 }} ref={still} />
      </div>
      <div className="choices">
        <div className="line" aria-live="polite">
          <p aria-hidden={shot.effect === "glass"}>Tap to aim. Pull down to return.</p>
          <p aria-hidden={shot.effect !== "glass"} className="joke">
            If the cracks stay, that wasn’t me.
          </p>
        </div>
        <div
          role="group"
          aria-label="Try a landing. Use arrow keys to aim."
          onKeyDown={(e) => {
            const dx = Number(e.key === "ArrowRight") - Number(e.key === "ArrowLeft");
            const dy = Number(e.key === "ArrowDown") - Number(e.key === "ArrowUp");
            if (!dx && !dy) return;
            e.preventDefault();
            shoot({ effect: shot.effect, aim: { x: x / w + dx * 0.12, y: y / h + dy * 0.1, power: 0.65 } });
          }}
        >
          {effects.map((effect) => (
            <button
              key={effect}
              aria-pressed={shot.effect === effect}
              onPointerEnter={() => air.current?.prepare(effect)}
              onFocus={() => air.current?.prepare(effect)}
              onClick={() => shoot({ effect, aim: { ...shot.aim } })}
            >
              {effect[0].toUpperCase() + effect.slice(1)}
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}
