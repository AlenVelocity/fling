import { useLayoutEffect, useRef } from "react";
import { Rope } from "../../pc/src/cloth/cloth";

// The app's string with the page's seam sewn onto it. Units along the
// string are the 1000 units of the SVG. The front follows its centre.
export function Lip({
  open,
  close,
  raised,
  hidden,
}: {
  open: () => void;
  close: () => void;
  raised: boolean;
  hidden: boolean;
}) {
  const svg = useRef<SVGSVGElement>(null);
  const rope = useRef(new Rope(1000, 0));
  const wake = useRef(() => {});
  const hand = useRef<{ id: number; y: number } | null>(null);
  useLayoutEffect(() => {
    const el = svg.current!,
      line = rope.current;
    const front = el.parentElement!;
    const paths = el.querySelectorAll("path");
    const quiet = matchMedia("(prefers-reduced-motion:reduce)");
    line.slack = 100;
    line.jump(0);
    let frame = 0,
      last = 0;
    function draw(now: number) {
      frame = 0;
      line.step(Math.max(0.001, Math.min(0.034, (now - last) / 1000)));
      last = now;
      let d = "M-36 0";
      line.sag.forEach((y, i) => {
        if (i) d += " L" + (line.left + i * line.gap).toFixed(1) + " " + y.toFixed(2);
      });
      paths.forEach((path) => path.setAttribute("d", d + (path.classList.contains("cloth") ? " V250 H-36Z" : "")));
      if (line.liveliness > 1) frame = requestAnimationFrame(draw);
    }
    wake.current = () => {
      if (frame || quiet.matches) return;
      last = performance.now();
      frame = requestAnimationFrame(draw);
    };
    function pluck(event: Event) {
      const { x, speed } = (event as CustomEvent).detail;
      line.hit(x * 1000, 185, speed);
      wake.current();
    }
    front.parentElement!.addEventListener("pluck", pluck);
    return () => {
      cancelAnimationFrame(frame);
      front.parentElement?.removeEventListener("pluck", pluck);
    };
  }, []);
  function release(id: number, y?: number) {
    const start = hand.current;
    if (start?.id !== id) return;
    hand.current = null;
    const front = svg.current!.parentElement!;
    front.classList.remove("pulling");
    front.style.removeProperty("--pull");
    rope.current.tug = null;
    wake.current();
    if (y !== undefined) {
      if (raised && y - start.y > 48) close();
      if (!raised && start.y - y > 48) open();
    }
  }
  return (
    <svg
      ref={svg}
      className="lip"
      viewBox="0 0 1000 150"
      preserveAspectRatio="none"
      aria-hidden="true"
      onPointerDown={(e) => {
        if (hidden || hand.current || e.button !== 0) return;
        e.currentTarget.setPointerCapture(e.pointerId);
        hand.current = { id: e.pointerId, y: e.clientY };
      }}
      onPointerMove={(e) => {
        if (e.pointerId !== hand.current?.id) return;
        const front = e.currentTarget.parentElement!,
          dy = e.clientY - hand.current.y;
        const distance = raised
          ? Math.max(-14, Math.min(innerHeight * 0.4, dy))
          : Math.min(25, Math.max(-innerHeight * 0.4, dy));
        front.classList.add("pulling");
        front.style.setProperty("--pull", distance + "px");
        const line = rope.current;
        const x = (1000 * e.clientX) / innerWidth;
        const sag = 100 * (1 - ((x - 500) / 536) ** 2);
        line.tug = { x, y: sag + Math.max(-42, Math.min(24, dy * 0.65)) };
        wake.current();
      }}
      onPointerUp={(e) => release(e.pointerId, e.clientY)}
      onLostPointerCapture={(e) => release(e.pointerId)}
    >
      <path className="cloth" d="M-36 0 Q500 200 1036 0 V250 H-36Z" />
      <path className="hem" d="M-36 0 Q500 200 1036 0" />
      <path className="seam" d="M-36 0 Q500 200 1036 0" />
      <path className="grip" d="M-36 0 Q500 200 1036 0" />
    </svg>
  );
}
