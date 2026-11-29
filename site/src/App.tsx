import { useState } from "react";
import { DOWNLOADS, REPO, VERSION } from "./release";
import { Stage } from "./Stage";
import { ThemeToggle } from "./Theme";

// What Fling does, one gesture a row. `move` names the little animation the
// phone drawing plays when the row is pointed at (see styles.css).
const MOVES = [
  {
    move: "flick",
    verb: "Flick",
    what: "Share anything to Fling, point the phone at a screen and flick. It lands where you aimed. A link opens, text is copied, a picture opens, a file is saved.",
  },
  {
    move: "yank",
    verb: "Yank",
    what: "Pull the phone back toward you and that computer's clipboard arrives as a card. Text you have only selected comes too, without copying it first.",
  },
  {
    move: "grab",
    verb: "Grab",
    what: "Hold Grab and point. An outline shows what you would take: a link, a picture, a file, a whole window, or a box you draw with your thumb.",
  },
  {
    move: "carry",
    verb: "Carry",
    what: "Stay linked with a PC and a Mac at once. Point at one and yank, turn to the other and flick. The card never leaves your hand in between.",
  },
  {
    move: "tap",
    verb: "Or tap",
    what: "Every gesture has a button. Leave the phone on the desk and it all still works.",
  },
] as const;

export function App() {
  return (
    <>
      <header className="top">
        <a className="wordmark" href="/" aria-label="Fling, home">
          Fling
        </a>
        <nav>
          <a href="#get">Download</a>
          <a href={REPO}>GitHub</a>
          <ThemeToggle />
        </nav>
      </header>

      <main>
        <section className="hero">
          <div className="pitch">
            <h1>Throw it at the screen.</h1>
            <p>
              Fling sends what is on your phone to your computer the way you would toss a sticky note at a monitor:
              point, flick, and it lands where you aimed.
            </p>
            <div className="actions">
              <a className="primary" href="#get">
                Download {VERSION}
              </a>
              <a className="text" href={REPO}>
                Read the source
              </a>
            </div>
            <p className="fine">Android phone. Windows PC or Mac. Your own Wi-Fi, no account.</p>
          </div>
          <Stage />
        </section>

        <section className="moves" aria-labelledby="moves-title">
          <h2 id="moves-title">Five things to do with it</h2>
          <ul>
            {MOVES.map((m) => (
              <li key={m.move} className={`move move-${m.move}`}>
                <span className="glyph" aria-hidden="true">
                  <i />
                </span>
                <h3>{m.verb}</h3>
                <p>{m.what}</p>
              </li>
            ))}
          </ul>
        </section>

        <section className="plain" aria-labelledby="plain-title">
          <h2 id="plain-title">Nothing between the two but your Wi-Fi</h2>
          <div className="facts">
            <p>
              The phone finds the computer on your network and connects to it directly. There is no account to make and
              no server in the middle, so nothing you throw leaves the room.
            </p>
            <p>
              A phone pairs once, with a six-digit code the computer shows. After that it reconnects by itself, and the
              computer's window can forget it again with one click.
            </p>
            <p>
              It is open source under the MIT licence. The wire format is one readable file, and the thresholds for a
              flick and a yank are in another, each with a comment saying what it does.
            </p>
          </div>
        </section>

        <section className="get" id="get" aria-labelledby="get-title">
          <h2 id="get-title">Get Fling {VERSION}</h2>
          <p className="lead">You need the phone app and the app for each computer you want to throw at.</p>
          <ul>
            {DOWNLOADS.map((d) => (
              <li key={d.system}>
                <div>
                  <h3>{d.system}</h3>
                  <p>{d.needs}</p>
                </div>
                <div className="note">
                  <p>{d.note}</p>
                  {d.command && <Command text={d.command} />}
                </div>
                <a className="outline" href={d.href} aria-label={`Download Fling for ${d.system}, ${d.name}`}>
                  {d.name}
                </a>
              </li>
            ))}
          </ul>
          <p className="fine">
            Then put them on the same Wi-Fi and open Fling on each. The <a href={`${REPO}#readme`}>README</a> walks
            through pairing, calibrating and everything a release has and has not been tried on.
          </p>
        </section>
      </main>

      <footer>
        <span className="wordmark">Fling</span>
        <span>
          {VERSION} · MIT · <a href={REPO}>github.com/AlenVelocity/fling</a>
        </span>
      </footer>
    </>
  );
}

/** A command to paste into a terminal, with a button that copies it. */
function Command({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      setTimeout(() => setCopied(false), 1600);
    } catch {
      // No clipboard access: the command is still there to select by hand.
    }
  };
  return (
    <div className="command">
      <code>{text}</code>
      <button type="button" className="quiet" onClick={copy} aria-label="Copy the install command">
        {copied ? "Copied" : "Copy"}
      </button>
    </div>
  );
}
