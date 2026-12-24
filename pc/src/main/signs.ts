// The signs in Fling's window, all cut from the same cloth: filled shapes with
// edges that are not quite straight. The phone has the same ones (Signs.kt).

const CUT = {
  more: "M2 10L6 9.6L6.4 14L2.2 14.3ZM10 9.8L14.2 9.6L14 14.2L9.8 14ZM18 9.6L22 10L21.7 14.3L17.8 14Z",
} as const;

export type Sign = keyof typeof CUT;

export function sign(which: Sign, size: number): SVGSVGElement {
  const NS = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(NS, "svg");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("width", String(size));
  svg.setAttribute("height", String(size));
  svg.setAttribute("aria-hidden", "true");
  const path = document.createElementNS(NS, "path");
  path.setAttribute("d", CUT[which]);
  path.setAttribute("fill", "currentColor");
  svg.append(path);
  return svg;
}
