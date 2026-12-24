import { useEffect, useRef, useState } from "react";
import { DOWNLOADS, MAC_INSTALL, REPO, RELEASE, VERSION } from "./release";
import { ThemeToggle } from "./Theme";
import { Lip } from "./Lip";
import { Stage } from "./Stage";

function CopyInstall() {
  const [label, setLabel] = useState("Copy");
  return (
    <div className="command">
      <code>{MAC_INSTALL}</code>
      <button
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(MAC_INSTALL);
            setLabel("Copied");
          } catch {
            setLabel("Select the command to copy");
          }
        }}
      >
        {label}
      </button>
    </div>
  );
}

function Downloads() {
  return (
    <>
      <h2>Get Fling</h2>
      <p>
        Install the same <a href={RELEASE}>{VERSION} pre-release</a> on your phone and computer.
      </p>
      {DOWNLOADS.map(({ system, needs, name, href, note }) => (
        <div className="download" key={system}>
          <h3>
            <a href={href} download={name} title={name}>
              {system} ↓
            </a>
          </h3>
          <div>
            <strong>{needs}</strong>
            <p>{note}</p>
            {system === "Mac" && (
              <>
                <strong>Or install from Terminal</strong>
                <CopyInstall />
              </>
            )}
          </div>
        </div>
      ))}
      <a href={REPO + "#pair-the-phone-with-the-pc"}>Pair your devices</a>
    </>
  );
}

function Guide() {
  return (
    <>
      <h2>How it works</h2>
      <p>Pair your Android phone with a Mac or Windows PC on your Wi-Fi. No account. No server.</p>
      <h3>Flick</h3>
      <p>
        Pick a photo, file, link, text, album or folder. Point your phone at the screen and flick your wrist. It
        lands where you aimed.
      </p>
      <h3>Yank</h3>
      <p>Pull your phone back towards you to bring the computer’s clipboard to your phone.</p>
      <h3>Grab</h3>
      <p>Hold Receive and point at a link, file or window. Let go to take it. Every gesture has a button, too.</p>
      <p className="credits">
        <a href={REPO}>Open source</a> by <a href="https://alen.is">Alen</a>. Type set in{" "}
        <a href="https://github.com/naipefoundry/gabarito">Gabarito</a> by Naipe Foundry.{" "}
        <a href="https://www.metmuseum.org/art/collection/search/45434">The Great Wave</a> by Katsushika Hokusai.{" "}
        <a href="https://www.metmuseum.org/policies/image-resources">The Met Open Access</a> (CC0).
      </p>
    </>
  );
}

type Page = "get" | "guide" | "show" | "home";
export function App() {
  const [page, setPage] = useState<Page>(location.hash === "#get" ? "get" : "home");
  const [details, setDetails] = useState(page);
  const notes = useRef<HTMLElement>(null);
  const panel = page === "get" || page === "guide";
  const show = page === "show";
  const previous = useRef<HTMLElement | null>(null);
  const done = useRef<HTMLButtonElement>(null);
  const back = useRef<HTMLButtonElement>(null);
  function open(next: Page) {
    if (page === "home") previous.current = document.activeElement as HTMLElement;
    if (next === "guide" || next === "get") setDetails(next);
    setPage(next);
    if (location.hash === "#get" && next !== "get")
      history.replaceState(null, "", location.pathname + location.search);
  }
  useEffect(() => {
    if (panel) notes.current?.scrollTo(0, 0);
    if (page === "home") previous.current?.focus({ preventScroll: true });
    else (show ? back : done).current?.focus({ preventScroll: true });
    function close(e: KeyboardEvent) {
      if (e.key === "Escape") open("home");
    }
    window.addEventListener("keydown", close);
    return () => window.removeEventListener("keydown", close);
  }, [page]);
  return (
    <main data-page={page}>
      <header>
        <div className="brand">
          <svg viewBox="190 130 834 742" aria-hidden="true">
            <path
              fill="currentColor"
              d="M230 816C230 384 386 188 1290 166V318C713 335 509 437 454 540H712V680H412V816Z"
            />
          </svg>
          Fling
        </div>
        <nav inert={page !== "home"}>
          <button onClick={() => open("guide")}>How it works</button>
          <a href={REPO}>GitHub</a>
          <ThemeToggle />
        </nav>
        <button className="exit" inert={!show} ref={back} onClick={() => open("home")}>
          Back to pocket
        </button>
        <button className="exit" inert={!panel} ref={done} onClick={() => open("home")}>
          Done
        </button>
      </header>
      <Stage active={page === "home"} show={show} launch={() => open("show")} back={() => open("home")} />
      <div className="front">
        <Lip open={() => open("get")} close={() => open("home")} hidden={show} raised={panel} />
        <div className="pitch" inert={page !== "home"}>
          <h1>Throw it at the screen.</h1>
          <p>
            Flick your Android phone. Your files land
            <br className="narrow" /> where you aim
            <br className="wide" /> on your Mac or Windows PC.
          </p>
          <button className="primary" onClick={() => open("get")}>
            Download Fling
          </button>
        </div>
        <section ref={notes} className="details" inert={!panel} key={details}>
          <div>{details === "guide" ? <Guide /> : <Downloads />}</div>
        </section>
      </div>
    </main>
  );
}
