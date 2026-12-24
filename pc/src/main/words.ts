// Words that have to fit on one line, and how long ago something was.

const ruler = document.createElement("canvas").getContext("2d")!;

/** Cut in the middle, because the end of a file's name says what it is. */
export function shorten(text: string, width: number, font: string): string {
  ruler.font = `${font} "Gabarito Variable", "Gabarito", "Segoe UI", sans-serif`;
  const fits = (words: string) => ruler.measureText(words).width <= width;
  if (fits(text)) return text;
  const all = [...text];
  for (let kept = all.length - 1; kept > 1; kept--) {
    const before = Math.ceil(kept * 0.56);
    const cut = `${all.slice(0, before).join("").trimEnd()}…${all.slice(all.length - (kept - before)).join("").trimStart()}`;
    if (fits(cut)) return cut;
  }
  return "…";
}

export function ago(then: number): string {
  const minutes = Math.floor((Date.now() - then) / 60_000);
  if (minutes < 1) return "Just now";
  if (minutes < 60) return `${minutes} min ago`;
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return hours === 1 ? "An hour ago" : `${hours} hours ago`;
  const days = Math.floor(hours / 24);
  if (days < 7) return days === 1 ? "Yesterday" : `${days} days ago`;
  return new Date(then).toLocaleDateString(undefined, { day: "numeric", month: "long" });
}
