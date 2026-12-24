import { useEffect, useLayoutEffect, useRef, useState, type PointerEvent } from "react";
import { paint, prints, ready } from "./prints";
import { LandingView } from "./LandingView";

function Hint() {
  return (
    <svg
      className="hint"
      viewBox="0 0 165 115"
      aria-hidden="true"
      fill="none"
      stroke="currentColor"
      strokeWidth="2.8"
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <g transform="rotate(8 87 28)">
        <path
          d="M23 47Q27 30 32 13 M24 15Q38 10 52 11 M23 31L44 27
        M61 6Q38 61 60 39 M68 24Q54 59 73 39 M71 15l1 -2
        M89 29C92 17 70 36 76 44Q79 48 93 36
        M107 7L93 46 M112 24L96 35Q103 46 110 44
        M127 24L120 44Q137 12 131 35L129 43Q145 11 141 37Q140 46 146 42
        M148 37C167 29 157 17 150 31Q140 54 162 40"
        />
      </g>
      <path d="M108 70C89 111 32 111 8 67 M7 89L6 64L28 74" />
    </svg>
  );
}

type Props = { active: boolean; show: boolean; launch: () => void; back: () => void };
type Hold = {
  x: number;
  y: number;
  t: number;
  id: number;
  el: HTMLButtonElement;
  vx: number;
  vy: number;
  px: number;
  py: number;
};

export function Stage({ active, show, launch, back }: Props) {
  const deck = useRef<HTMLDivElement>(null);
  const hold = useRef<Hold | null>(null);
  const [printed, setPrinted] = useState(false);
  const [selected, select] = useState(2);
  const [flight, nextFlight] = useState(0);
  const [offset, shift] = useState(0);
  function pluck(x: number, speed: number) {
    deck.current!.parentElement!.dispatchEvent(new CustomEvent("pluck", { detail: { x, speed } }));
  }
  // When the desktop lets go, catch the very same print at its last
  // rectangle and tuck it under the seam. The rest follow from below.
  const [visible, keep] = useState(false);
  useLayoutEffect(() => {
    if (show) {
      keep(true);
      return;
    }
    if (!visible) return;
    const hide = setTimeout(() => keep(false), 510);
    const sheet = deck.current!.parentElement!.querySelector<HTMLCanvasElement>(".landed");
    const still = matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (!sheet || sheet.hidden || still) return () => clearTimeout(hide);
    const start = sheet.getBoundingClientRect();
    sheet.hidden = true;
    const el = deck.current!.querySelectorAll("button")[selected];
    el.getAnimations().forEach((a) => a.cancel());
    const scale = start.width / el.offsetWidth;
    const dx = start.left + start.width / 2 - el.offsetLeft - el.offsetWidth / 2;
    const dy = start.top + start.height / 2 - el.offsetTop - el.offsetHeight / 2;
    el.animate(
      [
        { transform: `translate(${dx}px,${dy}px) rotate(0deg) scale(${scale})`, translate: "0px", rotate: "0deg" },
        { transform: getComputedStyle(el).transform, translate: "0px", rotate: "0deg" },
      ],
      { duration: 470, easing: "cubic-bezier(.38,0,.12,1)" },
    );
    pluck(0.5, 950);
    return () => clearTimeout(hide);
  }, [show, selected, visible]);
  const [aim, setAim] = useState({ x: 0.5, y: 0.43, power: 0.7 });
  useEffect(() => {
    let mounted = true;
    Promise.allSettled([ready, document.fonts.load('800 42px "Gabarito Variable"')]).then(() => {
      if (!mounted) return;
      deck.current!.querySelectorAll("canvas").forEach(paint);
      setPrinted(true);
    });
    return () => {
      mounted = false;
    };
  }, []);
  function toss(i: number, x = 0.5, y = 0.43, power = 0.7) {
    pluck(x, -1750);
    // Throwing the same print during its return starts a fresh landing.
    nextFlight((n) => n + 1);
    select(i);
    setAim({ x, y, power });
    launch();
  }
  function begin(e: PointerEvent<HTMLButtonElement>) {
    if (e.button !== 0 || hold.current || !active) return;
    const el = e.currentTarget;
    pluck(e.clientX / innerWidth, -540);
    el.getAnimations().forEach((a) => a.cancel());
    el.setPointerCapture(e.pointerId);
    hold.current = {
      x: e.clientX,
      y: e.clientY,
      t: e.timeStamp,
      id: e.pointerId,
      el,
      vx: 0,
      vy: 0,
      px: e.clientX,
      py: e.clientY,
    };
    el.classList.add("held");
  }
  function move(e: PointerEvent<HTMLButtonElement>) {
    const h = hold.current;
    if (!h || e.pointerId !== h.id) return;
    const dt = Math.max(5, e.timeStamp - h.t);
    h.vx = 0.4 * h.vx + (0.6 * (e.clientX - h.px)) / dt;
    h.vy = 0.4 * h.vy + (0.6 * (e.clientY - h.py)) / dt;
    h.px = e.clientX;
    h.py = e.clientY;
    h.t = e.timeStamp;
    h.el.style.translate = `${e.clientX - h.x}px ${e.clientY - h.y - 10}px`;
    h.el.style.rotate = `${Math.max(-18, Math.min(18, h.vx * 6))}deg`;
  }
  function end(e: PointerEvent<HTMLButtonElement>, i: number, cancel = false) {
    const h = hold.current;
    if (!h || h.id !== e.pointerId) return;
    hold.current = null;
    h.el.classList.remove("held");
    const dy = e.clientY - h.y,
      dx = e.clientX - h.x;
    const speed = e.timeStamp - h.t < 100 ? -h.vy : 0;
    if (!cancel && Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.4) {
      shift((o) => (o + (dx < 0 ? 4 : 1)) % 5);
      pluck(e.clientX / innerWidth, 650);
    } else if (!cancel && (Math.hypot(dx, dy) < 8 || dy < -55 || (dy < -14 && speed > 0.4))) {
      if (Math.hypot(dx, dy) < 8) toss(i);
      else
        toss(
          i,
          (e.clientX + h.vx * 140) / innerWidth,
          (e.clientY - speed * 100) / innerHeight,
          Math.max(0.28, Math.min(1, speed * 0.5)),
        );
      h.el.style.setProperty("--drift", dx + h.vx * 180 + "px");
    }
    h.el.style.translate = "";
    h.el.style.rotate = "";
  }
  return (
    <>
      {(show || visible) && (
        <LandingView
          key={flight}
          closing={!show}
          index={selected}
          source={deck.current!.querySelectorAll("canvas")[selected]}
          aim={aim}
          back={back}
        />
      )}
      <div
        ref={deck}
        className="deck"
        inert={!active || !printed}
        data-printed={printed}
        role="group"
        aria-label="Flick up or press a sample to try a landing"
      >
        {prints.map(({ name, effect }, i) => (
          <button
            key={name}
            aria-label={`Throw ${name} with ${effect}`}
            className={`print ${visible && !show ? "returning" : ""} p${(i + offset) % 5} ${i === 3 ? "vinyl" : i === 2 ? "" : "rounded"} ${show && selected === i ? "launched" : selected === i ? "caught" : ""}`}
            onKeyDown={(e) => {
              if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
                e.preventDefault();
                const direction = e.key === "ArrowRight" ? 1 : -1;
                const next = (i + 5 + direction) % 5;
                shift((7 - next) % 5);
                deck.current!.querySelectorAll("button")[next].focus({ preventScroll: true });
              }
            }}
            onPointerDown={begin}
            onPointerMove={move}
            onPointerUp={(e) => end(e, i)}
            onLostPointerCapture={(e) => end(e, i, true)}
            onClick={(e) => {
              if (!e.detail) toss(i);
            }}
          >
            <canvas />
          </button>
        ))}
        <Hint />
      </div>
    </>
  );
}
