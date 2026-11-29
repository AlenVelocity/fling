import { AnimatePresence, motion, useReducedMotion, type PanInfo } from "motion/react";
import { useCallback, useEffect, useRef, useState } from "react";

// The page's one moving part: a phone, a monitor, and a card you can throw
// from one to the other. It follows the app's own rules for the throw
// (DESIGN.md, "The signature"): the card stretches as it leaves, flies at a
// steady pace sideways while slowing on the way up, squashes when it lands
// and comes to rest a little off square.

type Kind = "link" | "text" | "picture" | "file";

type Item = {
  kind: Kind;
  title: string;
  detail: string;
  /** What the computer did with it, in the app's own words. */
  landed: string;
};

const ITEMS: Item[] = [
  { kind: "link", title: "github.com/AlenVelocity/fling", detail: "Link", landed: "Opened in the browser." },
  { kind: "text", title: "Gate B14, boards 18:40", detail: "Text", landed: "Copied to the clipboard." },
  { kind: "picture", title: "IMG_2291.jpg", detail: "Picture, 3.1 MB", landed: "Opened where it landed." },
  { kind: "file", title: "boarding-pass.pdf", detail: "File, 184 KB", landed: "Saved to Downloads/Fling." },
];

/** A card resting on the monitor. Its place is a fraction of the screen, so it survives a resize. */
type Landed = { id: number; item: Item; x: number; y: number; tilt: number };

/** A card in the air, drawn in the phone's slot and moved from there. */
type Flight = {
  id: number;
  item: Item;
  from: Pose;
  to: Pose;
  seconds: number;
  /** Where it ends up: on the monitor, or back in the hand. */
  then: { land: Landed } | { hold: true };
};

type Pose = { x: number; y: number; scaleX: number; scaleY: number; rotate: number };

const REST: Pose = { x: 0, y: 0, scaleX: 1, scaleY: 1, rotate: 0 };

/** A landed card is this wide, as a fraction of the monitor. */
const LANDED_WIDTH = 0.21;
/** Where button throws land, in turn, so they do not pile up. */
const SPOTS = [0.3, 0.66, 0.46, 0.8];
const EASE_OUT = [0.23, 1, 0.32, 1] as const;

export function Stage() {
  const still = useReducedMotion() ?? false;
  const stage = useRef<HTMLDivElement>(null);
  const slot = useRef<HTMLDivElement>(null);
  const screen = useRef<HTMLDivElement>(null);

  const [hand, setHand] = useState<Item | null>(null);
  const [landed, setLanded] = useState<Landed[]>([]);
  const [flight, setFlight] = useState<Flight | null>(null);
  const [aim, setAim] = useState<number | null>(null);
  const [line, setLine] = useState("Drag the card up and let go.");
  const count = useRef(0);
  const ids = useRef(0);
  /** How the card in hand got there: dropped in from above, or caught at the end of a yank's flight. */
  const arrival = useRef<"drop" | "catch">("drop");
  /** The landed card a yank just lifted. The flight takes its place, so it leaves at once instead of fading. */
  const lifted = useRef<number | null>(null);

  // The first card drops into the hand a moment after the page appears.
  useEffect(() => {
    const timer = setTimeout(() => setHand(ITEMS[0]), 450);
    return () => clearTimeout(timer);
  }, []);

  /** Where a spot on the monitor is, measured from the middle of the phone's slot. */
  const poseOnScreen = useCallback((x: number, y: number, tilt: number): Pose | null => {
    const s = slot.current?.getBoundingClientRect();
    const m = screen.current?.getBoundingClientRect();
    if (!s || !m) return null;
    const scale = (m.width * LANDED_WIDTH) / s.width;
    return {
      x: m.left + m.width * x - (s.left + s.width / 2),
      y: m.top + m.height * y - (s.top + s.height / 2),
      scaleX: scale,
      scaleY: scale,
      rotate: tilt,
    };
  }, []);

  const land = useCallback((card: Landed) => {
    // Four cards are enough to make the point; the oldest makes room.
    setLanded((all) => [...all, card].slice(-4));
    setLine(card.item.landed);
  }, []);

  /** Throws what is in hand. `offset` is how far it had been dragged; `speed` how hard, 0 to 1. */
  const throwIt = useCallback(
    (x: number, speed: number, offset = { x: 0, y: 0 }) => {
      if (!hand || flight) return;
      const item = hand;
      count.current += 1;
      // A harder throw lands higher. A little scatter keeps cards apart.
      const y = 0.56 - speed * 0.16 + ((count.current * 37) % 9) / 100;
      const card: Landed = { id: ++ids.current, item, x, y, tilt: (count.current % 2 ? 1 : -1) * (1.5 + (count.current % 3)) };
      const to = poseOnScreen(card.x, card.y, card.tilt);
      setHand(null);
      setAim(null);
      if (still || !to) {
        land(card);
        return;
      }
      setFlight({
        id: card.id,
        item,
        // It leaves stretched along its travel and leaning into it.
        from: { x: offset.x, y: offset.y, scaleX: 0.94, scaleY: 1.12, rotate: Math.max(-10, Math.min(10, to.x / 28)) },
        to,
        seconds: 0.72 - 0.3 * speed,
        then: { land: card },
      });
    },
    [hand, flight, still, poseOnScreen, land],
  );

  const throwByButton = () => throwIt(SPOTS[count.current % SPOTS.length], 0.5);

  /** Brings the last card on the monitor back to the hand, the way a yank does. */
  const yank = useCallback(() => {
    if (hand || flight) return;
    const last = landed[landed.length - 1];
    if (!last) return;
    const from = poseOnScreen(last.x, last.y, last.tilt);
    lifted.current = last.id;
    setLanded((all) => all.filter((c) => c.id !== last.id));
    setLine("Caught it.");
    if (still || !from) {
      arrival.current = "drop";
      setHand(last.item);
      return;
    }
    setFlight({ id: ++ids.current, item: last.item, from, to: REST, seconds: 0.5, then: { hold: true } });
  }, [hand, flight, landed, still, poseOnScreen]);

  /** Puts the next example in the hand. */
  const share = () => {
    if (hand || flight) return;
    arrival.current = "drop";
    setHand(ITEMS[count.current % ITEMS.length]);
    setLine("Drag the card up and let go.");
  };

  /** How far along the monitor a drag is aiming, 0 to 1. */
  const aimOf = (info: PanInfo) => {
    const m = screen.current?.getBoundingClientRect();
    if (!m) return 0.5;
    // Straight up lands mid-screen; leaning the drag to one side aims there.
    const lean = (info.offset.x * 3 + info.velocity.x * 0.15) / m.width;
    return Math.max(0.14, Math.min(0.86, 0.5 + lean));
  };

  const onDragEnd = (_: unknown, info: PanInfo) => {
    const thrown = info.offset.y < -64 || info.velocity.y < -520;
    if (!thrown) {
      setAim(null);
      return;
    }
    const speed = Math.max(0, Math.min(1, (-info.velocity.y - 500) / 2200));
    throwIt(aimOf(info), speed, info.offset);
  };

  const onFlightDone = () => {
    if (!flight) return;
    if ("land" in flight.then) land(flight.then.land);
    else {
      // The flight already brought it to rest in the slot; it must not drop in again.
      arrival.current = "catch";
      setHand(flight.item);
    }
    setFlight(null);
  };

  return (
    <div className="demo">
      <div className="stage" ref={stage}>
        <div className="monitor">
          <div className="screen" ref={screen}>
            {/* The aim marker: where the throw would come down. */}
            <AnimatePresence>
              {aim !== null && (
                <motion.span
                  className="aim"
                  style={{ left: `${aim * 100}%` }}
                  initial={{ opacity: 0, scale: 0.6 }}
                  animate={{ opacity: 1, scale: 1 }}
                  exit={{ opacity: 0, scale: 0.6 }}
                  transition={{ duration: 0.12 }}
                />
              )}
            </AnimatePresence>
            <AnimatePresence custom={lifted.current}>
              {landed.map((card) => (
                <div
                  key={card.id}
                  className="spot"
                  style={{ left: `${card.x * 100}%`, top: `${card.y * 100}%`, width: `${LANDED_WIDTH * 100}%` }}
                >
                  {!still && (
                    <motion.span
                      className="ring"
                      initial={{ opacity: 0.7, scale: 0.5 }}
                      animate={{ opacity: 0, scale: 2.1 }}
                      transition={{ duration: 0.4, ease: EASE_OUT }}
                    />
                  )}
                  <motion.div
                    className="card"
                    style={{ rotate: card.tilt }}
                    // It squashes on touching down and settles on a spring.
                    initial={still ? { opacity: 0 } : { scaleX: 1.08, scaleY: 0.92 }}
                    animate={still ? { opacity: 1 } : { scaleX: 1, scaleY: 1 }}
                    variants={{
                      // A yanked card is already on its way back as the flight; anything else fades out.
                      gone: (liftedId: number | null) =>
                        liftedId === card.id
                          ? { opacity: 0, transition: { duration: 0 } }
                          : { opacity: 0, y: 14, transition: { duration: 0.16 } },
                    }}
                    exit="gone"
                    transition={{ type: "spring", stiffness: 520, damping: 17 }}
                  >
                    <Face item={card.item} />
                  </motion.div>
                </div>
              ))}
            </AnimatePresence>
          </div>
          <div className="stand" />
        </div>

        <div className="phone">
          <div className="slot" ref={slot}>
            <div className="empty" aria-hidden={hand !== null}>
              <span>Nothing in hand.</span>
            </div>
            <AnimatePresence>
              {hand && !flight && (
                <motion.div
                  key={hand.title}
                  className="card held"
                  drag
                  dragSnapToOrigin
                  dragMomentum={false}
                  onDrag={(_, info) => setAim(info.offset.y < -8 ? aimOf(info) : null)}
                  onDragEnd={onDragEnd}
                  whileTap={{ scale: 0.97 }}
                  // A new card drops in from above. A caught one is already in place
                  // and only squashes a little, the way a card does landing on the monitor.
                  initial={
                    still
                      ? { opacity: 0 }
                      : arrival.current === "catch"
                        ? { scaleX: 1.06, scaleY: 0.94 }
                        : { y: "-135%", rotate: -4 }
                  }
                  animate={still ? { opacity: 1 } : { y: 0, rotate: 0, scaleX: 1, scaleY: 1 }}
                  transition={{ type: "spring", stiffness: 260, damping: 22 }}
                >
                  <Face item={hand} />
                </motion.div>
              )}
            </AnimatePresence>
            {flight && (
              <motion.div
                key={flight.id}
                className="card flying"
                initial={flight.from}
                animate={flight.to}
                transition={{
                  // Steady sideways, slowing on the way up: thrown, not carried.
                  x: { duration: flight.seconds, ease: "linear" },
                  y: { duration: flight.seconds, ease: EASE_OUT },
                  default: { duration: flight.seconds, ease: EASE_OUT },
                }}
                onAnimationComplete={onFlightDone}
              >
                <Face item={flight.item} />
              </motion.div>
            )}
          </div>
        </div>
      </div>

      <div className="controls">
        <p className="line" aria-live="polite">
          {line}
        </p>
        <div className="buttons">
          {hand ? (
            <button type="button" className="outline" onClick={throwByButton} disabled={flight !== null}>
              Throw it
            </button>
          ) : (
            <>
              <button type="button" className="outline" onClick={yank} disabled={flight !== null || landed.length === 0}>
                Yank it back
              </button>
              <button type="button" className="quiet" onClick={share} disabled={flight !== null}>
                Share something else
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  );
}

/** What a card shows: a drawing of its kind, its name, and a word about it. */
function Face({ item }: { item: Item }) {
  return (
    <div className="face">
      <span className="kind">
        <Glyph kind={item.kind} />
      </span>
      <strong>{item.title}</strong>
      <small>{item.detail}</small>
    </div>
  );
}

function Glyph({ kind }: { kind: Kind }) {
  if (kind === "text") return <b>Aa</b>;
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      {kind === "link" && (
        <>
          <path d="M10.5 13.5a4 4 0 0 0 5.7 0l2.6-2.6a4 4 0 0 0-5.7-5.7l-1 1" />
          <path d="M13.5 10.5a4 4 0 0 0-5.7 0l-2.6 2.6a4 4 0 0 0 5.7 5.7l1-1" />
        </>
      )}
      {kind === "picture" && (
        <>
          <rect x="3.5" y="5" width="17" height="14" rx="3" />
          <circle cx="9" cy="10" r="1.6" />
          <path d="M4.5 17l4.5-4 3.5 3 2.5-2 4.5 4" />
        </>
      )}
      {kind === "file" && (
        <>
          <path d="M7 3.5h6.5L18 8v10.5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-13a2 2 0 0 1 2-2z" />
          <path d="M13.5 3.5V8H18" />
        </>
      )}
    </svg>
  );
}
