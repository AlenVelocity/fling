// The five ways a throw can arrive. The app sends the name of the chosen one
// with every throw (settings.rs).

import { Flock } from "./flock";
import type { Gl } from "./gl";
import { Glass } from "./glass";
import type { Landing } from "./landing";
import { Silk } from "./silk";
import { Slam } from "./slam";
import { Surface } from "./surface";

export type LandingName = "silk" | "flock" | "glass" | "slam" | "surface";

/** What a still of the screen is to a landing. Every one of them works without.
 *  "none": it has no use for it. "joins": it may come in the middle. "better": it
 *  is worth waiting a moment for, because what has begun without it also ends
 *  without it. */
type Sight = "none" | "joins" | "better";

interface Kind {
  arriving: Sight;
  leaving: Sight;
  make(g: Gl): Landing;
}

export const LANDINGS: Record<LandingName, Kind> = {
  silk: { arriving: "joins", leaving: "none", make: (g) => new Silk(g) },
  flock: { arriving: "joins", leaving: "joins", make: (g) => new Flock(g) },
  glass: { arriving: "better", leaving: "better", make: (g) => new Glass(g) },
  slam: { arriving: "better", leaving: "better", make: (g) => new Slam(g) },
  surface: { arriving: "better", leaving: "better", make: (g) => new Surface(g) },
};

export const named = (name: string): LandingName => (name in LANDINGS ? (name as LandingName) : "silk");
