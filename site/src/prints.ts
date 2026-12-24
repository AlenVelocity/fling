import waveUrl from "./great-wave.webp";

// Five pieces of the same trip. A print is drawn once, at press resolution.
// The pocket, the GPU and the plain browser all get the same pixels.
type Pen = CanvasRenderingContext2D;
const cream = "#fff6e2",
  black = "#17141a";
// The Met, JP1847. See DESIGN.md for the source and Open Access terms.
const wave = new Image();
wave.src = waveUrl;
export const ready = wave.decode();

function path(c: Pen, ink: string, d: string) {
  c.fillStyle = ink;
  c.fill(new Path2D(d));
}
function disc(c: Pen, ink: string | CanvasGradient, x: number, y: number, r: number) {
  c.fillStyle = ink;
  c.beginPath();
  c.arc(x, y, r, 0, Math.PI * 2);
  c.fill();
}
function roll(seed: number) {
  return () => (seed = (seed * 16807) % 2147483647) / 2147483647;
}
function greatWave(c: Pen) {
  c.fillStyle = cream;
  c.fillRect(0, 0, 600, 660);
  if (!wave.naturalWidth) {
    film(c);
    return;
  }
  const side = wave.naturalHeight;
  // Keep the crest and Fuji together in a square print.
  c.drawImage(wave, (wave.naturalWidth - side) * 0.27, 0, side, side, 23, 23, 554, 554);
}

function documentPrint(c: Pen) {
  c.fillStyle = "#df3618";
  c.fillRect(0, 0, 600, 660);
  c.fillStyle = cream;
  c.font = '800 171px "Gabarito Variable"';
  c.letterSpacing = "-7px";
  c.fillText("PDF", 37, 169);
  c.letterSpacing = "0px";
  c.font = '600 42px "Gabarito Variable"';
  c.fillText("Boarding pass", 47, 237);
  c.fillRect(47, 275, 505, 4);
  c.fillText("HND", 47, 345);
  c.fillText("KIX", 465, 345);
  path(c, cream, "M228 326h47l-26 -43h14l40 43h37q16 6 0 12h-37l-40 43h-14l26 -43h-47l-9 12h-8l4 -18l-4 -18h8Z");
  for (let x = 46; x < 555; x += 9) c.fillRect(x, 500, 2 + ((x * x) % 7), 109);
}
function vinyl(c: Pen) {
  disc(c, black, 300, 300, 299);
  for (let i = 115; i < 295; i += 4) {
    c.beginPath();
    c.arc(300, 300, i, 0, Math.PI * 2);
    c.strokeStyle = i % 20 === 3 ? "#635754" : "#393239";
    c.lineWidth = 1.5;
    c.stroke();
  }
  const shine = c.createConicGradient(0, 300, 300);
  for (let i = 0; i < 2; i++) {
    shine.addColorStop(i * 0.5, "#ffefdb00");
    shine.addColorStop(i * 0.5 + 0.055, "#fff7ea40");
    shine.addColorStop(i * 0.5 + 0.1, "#ffffff00");
  }
  disc(c, shine, 300, 300, 294);
  disc(c, "#ff689c", 300, 300, 110);
  disc(c, black, 300, 300, 12);
  path(c, "#ff6095", "M0 339H168 Q300 461 432 339H600V660H0Z");
  c.fillStyle = black;
  c.font = '800 122px "Gabarito Variable"';
  c.fillText("Side A", 39, 578);
}
function timetable(c: Pen) {
  c.fillStyle = "#087b56";
  c.fillRect(0, 0, 600, 660);
  c.fillStyle = "#ffeeb5";
  c.font = '800 117px "Gabarito Variable"';
  c.fillText("CSV", 39, 139);
  for (let x = 43; x < 570; x += 103) c.fillRect(x, 190, 4, 410);
  for (let y = 190; y < 610; y += 68) c.fillRect(43, y, 519, 4);
}
function film(c: Pen) {
  c.fillStyle = "#253ebe";
  c.fillRect(0, 0, 600, 660);
  c.fillStyle = cream;
  for (let y = 23; y < 650; y += 57) for (const x of [17, 541]) c.fillRect(x, y, 42, 31);
  for (let i = 0; i < 2; i++) {
    c.save();
    c.translate(0, 320 * i);
    c.fillStyle = i ? "#ff7281" : "#ff995b";
    c.fillRect(80, 25, 440, 287);
    disc(c, cream, 356, 114 + i * 76, 59);
    path(c, "#2e2042", "M80 246L232 110L338 235L480 171L520 200V312H80Z");
    c.restore();
  }
}
export const prints = [
  { name: "Timetable.csv", draw: timetable, effect: "slam" },
  { name: "Boarding pass.pdf", draw: documentPrint, effect: "glass" },
  { name: "The Great Wave.webp", draw: greatWave, effect: "silk" },
  { name: "Side A.mp3", draw: vinyl, effect: "flock" },
  { name: "Sunset.mov", draw: film, effect: "surface" },
] as const;

export function paint(canvas: HTMLCanvasElement, index: number) {
  canvas.width = 900;
  canvas.height = 990;
  const c = canvas.getContext("2d")!;
  c.scale(1.5, 1.5);
  prints[index].draw(c);
  if (prints[index].draw === greatWave) return;
  const rand = roll(299);
  const image = c.getImageData(0, 0, 900, 990),
    pixels = image.data;
  for (let i = 0; i < pixels.length; i += 4) {
    const ink = (rand() + rand() - 1) * 36;
    for (let j = i; j < i + 3; j++) pixels[j] += ink;
  }
  c.putImageData(image, 0, 0);
}
