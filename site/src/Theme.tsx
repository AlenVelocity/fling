import { useEffect, useState, type MouseEvent } from "react";
import { flushSync } from "react-dom";

// The light/dark toggle in the top bar. The page follows the system until it
// is pressed; the pick is kept in localStorage and put on <html> as
// data-theme, which styles.css reads. index.html applies a kept pick before
// the page is drawn. Picking what the system already shows forgets the pick,
// so the page follows the system again.
//
// The switch is a view transition: the new theme grows out of the button as a
// circle until it covers the page. Without view transitions, or with reduced
// motion, it switches at once.

type Theme = "light" | "dark";

const FIELD: Record<Theme, string> = { light: "#FFD644", dark: "#14120C" };
const system = () => matchMedia("(prefers-color-scheme: dark)");

function current(): Theme {
  const picked = document.documentElement.dataset.theme;
  if (picked === "light" || picked === "dark") return picked;
  return system().matches ? "dark" : "light";
}

function apply(theme: Theme) {
  const followsSystem = theme === (system().matches ? "dark" : "light");
  const root = document.documentElement;
  if (followsSystem) delete root.dataset.theme;
  else root.dataset.theme = theme;
  try {
    if (followsSystem) localStorage.removeItem("theme");
    else localStorage.setItem("theme", theme);
  } catch {
    // No storage: the pick lasts until the page is closed.
  }
  // The browser's own bar matches the field.
  for (const meta of document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]')) {
    meta.content = followsSystem ? (meta.media.includes("dark") ? FIELD.dark : FIELD.light) : FIELD[theme];
  }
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

  // With no pick, the page follows the system when it changes, and so does the icon.
  useEffect(() => {
    const query = system();
    const follow = () => setTheme(current());
    query.addEventListener("change", follow);
    return () => query.removeEventListener("change", follow);
  }, []);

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
      {theme === "dark" ? (
        // In the dark, a sun: press for light.
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <circle cx="12" cy="12" r="4" />
          <path d="M12 2.5v2M12 19.5v2M4.6 4.6l1.4 1.4M18 18l1.4 1.4M2.5 12h2M19.5 12h2M4.6 19.4L6 18M18 6l1.4-1.4" />
        </svg>
      ) : (
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M20.5 14.5A8.5 8.5 0 0 1 9.5 3.5a8.5 8.5 0 1 0 11 11z" />
        </svg>
      )}
    </button>
  );
}
