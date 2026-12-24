import { useState, type MouseEvent } from "react";
import { flushSync } from "react-dom";

function current() {
  return document.documentElement.dataset.theme === "dark" ? "dark" : "light";
}

type Theme = ReturnType<typeof current>;
function apply(theme: Theme) {
  document.documentElement.dataset.theme = theme;
  try {
    localStorage.setItem("theme", theme);
  } catch {
    /* Private tab */
  }
  document
    .querySelector("meta[name=theme-color]")
    ?.setAttribute("content", theme === "dark" ? "#15110C" : "#FFD21F");
}

/** Swaps the theme, revealing the new one in a circle that grows from (x, y). */
function reveal(swap: () => void, x: number, y: number) {
  const still = matchMedia("(prefers-reduced-motion: reduce)").matches;
  if (!document.startViewTransition || still) {
    swap();
    return;
  }
  // Far enough to reach the corner of the window furthest from the button.
  const radius = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
  const root = document.documentElement;
  root.classList.add("theme-switching");
  const transition = document.startViewTransition(swap);
  transition.ready
    .then(() => {
      root.animate(
        { clipPath: [`circle(0px at ${x}px ${y}px)`, `circle(${radius}px at ${x}px ${y}px)`] },
        { duration: 520, easing: "cubic-bezier(0.23, 1, 0.32, 1)", pseudoElement: "::view-transition-new(root)" },
      );
    })
    .catch(() => {});
  transition.finished.finally(() => root.classList.remove("theme-switching"));
}

export function ThemeToggle() {
  const [theme, setTheme] = useState<Theme>(current);

  const next: Theme = theme === "dark" ? "light" : "dark";
  return (
    <button
      type="button"
      className="theme"
      aria-label={`Switch to ${next} theme`}
      title={`Switch to ${next} theme`}
      onClick={(event: MouseEvent<HTMLButtonElement>) => {
        // From the middle of the button, also when it is pressed from the keyboard.
        const box = event.currentTarget.getBoundingClientRect();
        reveal(
          () => {
            apply(next);
            // The icon has to change inside the snapshot too.
            flushSync(() => setTheme(next));
          },
          box.left + box.width / 2,
          box.top + box.height / 2,
        );
      }}
    >
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <circle cx="12" cy="12" r="9" stroke="currentColor" strokeWidth="2.5" fill="none" />
        <path d="M12 3a9 9 0 0 0 0 18Z" fill="currentColor" />
      </svg>
    </button>
  );
}
