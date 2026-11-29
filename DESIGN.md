# Fling design

Read this before changing anything a person can see, on either device. The
tokens live in `pc/src/tokens.css` and
`android/app/src/main/java/dev/fling/app/ui/Theme.kt`. The two files hold the
same values; change them together.

## Brief

- **Subject.** Tossing something from your hand onto a screen across the desk,
  the way you would flick a sticky note at a monitor and have it stay where it
  hit.
- **Audience.** One person at a desk with two monitors and a phone in their
  hand. They use it many times a day, for two seconds at a time.
- **Job.** Phone: hold the thing, aim, let go. PC: get out of the way until
  something lands.
- **Surface.** The phone is a tool with exactly one object on it. The PC is
  chrome over somebody's desktop, so it shows nothing at all unless a throw is
  in the air.
- **Concept.** One thing in the air. Each screen holds at most one object, the
  card, and the card is the same object on both devices: it leaves the top of
  the phone and comes in over the bottom edge of the monitor.

## Colour

Sticky-note yellow, warm black, and white for the card. Nothing else.

| Token | Light | Dark | Role |
| --- | --- | --- | --- |
| `field` | `#FFD644` | `#14120C` | The phone screen, the PC window |
| `field-sunk` | `#F2C22B` | `#0C0B07` | Pressed surfaces, the empty-hand outline |
| `card` | `#FFFDF7` | `#24211A` | The card, toasts |
| `ink` | `#17140D` | `#F5EED8` | Text, the primary button |
| `ink-soft` | `#5C5120` | `#A69E88` | Secondary text on `field` (4.6:1 and 7:1) |
| `card-soft` | `#6B665A` | `#A69E88` | Secondary text on `card` |
| `sun` | `#FFD644` | `#FFD644` | The aim marker, the pairing digits in dark, the progress ring |
| `danger` | `#C7341C` | `#FF8A70` | Errors only |

Rules:

- In light mode the yellow is the whole field. In dark mode the field is warm
  black and yellow shrinks to the three things under `sun`.
- Yellow on white is unreadable (1.4:1), so `sun` is never text on `card`.
- The primary button is `ink` with `field`-coloured text. One per screen.
- No second hue. Kind of item (link, picture, file) is shown by shape and
  words, not by colour.
- No gradients, no glass, no glow. The only shadow is under the card, because
  the card is the only thing that floats.

## Type

One family: **Gabarito** (OFL), weights 400, 500, 700 and 800. Round bowls and
soft terminals make the digits of the pairing code friendly at 64px, and it
stays legible at 13px. It is bundled in both apps, so nothing is fetched at
run time.

Scale: 13 / 15 / 17 / 22 / 30 / 44 / 64. Headings are 700, tracking -0.02em,
line-height 1.1, sentence case. Body is 400 at 1.45. Numbers that line up use
tabular figures.

## Shape

Radius grows with size: 10 (chips, small buttons), 16 (fields), 28 (the card
on the phone), 20 (the card on the PC), and a full pill for primary buttons.
An image inside a card uses the card's radius minus the card's padding.

## Layout

Phone, both screens of the Fold:

```
+---------------------------+
| Fling     [ALEN-PC] Mac   |   wordmark left, where it lands right
|                           |
|      +-------------+      |
|      |             |      |
|      |    card     |      |   one object, centred, max 340dp wide
|      |             |      |
|      +-------------+      |
|                           |
|  Flick to throw.          |   one line: what can be done right now
|   Save   Share   Put down |   what to do with the card, or with an empty hand
|                           |
|  [ [][.] Recalibrate ] [Grab]   the two monitors with the live aim dot;
|     Use buttons instead   |     Grab only while the hand is empty
+---------------------------+
```

Where it lands is a computer. With one computer its name is plain text.
With several, each is a chip (radius 10, `field-sunk`), and the one things go
to has an `ink` outline instead of a fill: an outline, not a filled chip,
because the filled shape on a screen is its one primary button. A computer
that is found but not paired is a chip too, reading "Pair" and its name. The
outline moves when a chip is tapped and when the phone is swung to point at
another computer; it does not slide, for the same reason the grab outline
does not.

With motion switched off the recalibrate pill is replaced by a larger map of
the monitors that takes touches: a tap or a drag on it moves the dot, and the
dot is where throws land. Nothing else on the page changes place, so someone
who switches back and forth finds everything where it was.

The cover screen and the inner screen use the same layout. The card keeps its
width cap, so the inner screen simply has more yellow around it.

PC window (tray click, or a phone asks to pair): 340 x 420, no title bar.
Pairing shows six digits and one sentence. Otherwise it shows who is linked.

PC overlay: nothing, then a card, then nothing.

## The signature: the throw

Everything else is flat and still so that this can move.

1. **Held.** The card leans with the phone (a few degrees, from the rotation
   sensor), so it reads as an object resting on glass and not a picture of one.
2. **Wind-up.** None. A flick is too fast for anticipation to be seen; adding
   it would only delay the release.
3. **Release.** The card stretches along its travel (up to 1.12 tall, 0.94
   wide) and leaves through the top edge in 190 to 300ms, faster for a harder
   flick. It moves at a constant speed: a thrown thing is at full speed the
   moment it leaves the hand. The phone taps once.
4. **Arrival.** On the monitor the card comes in over the bottom edge, below
   and slightly inside the aim point, still stretched and tilted along its
   path. It follows a shallow arc and slows down as it goes: 420 to 760ms,
   again by flick speed.
5. **Landing.** It squashes (1.06 wide, 0.94 tall), settles on a spring, and
   comes to rest a couple of degrees off square, the way a tossed note does.
   One ring spreads from the landing point and is gone in 400ms. The phone
   taps a second, softer time: you feel it land.
6. **After.** The landed card is the toast; nothing swaps in for it. A
   link's card stays under two seconds while the browser opens. A file or
   text card stays about five, longer while the pointer is on it. All of
   them leave downward, the way they came. A picture's card grows to the
   size of its preview window, and the real window appears in its place.

A pull runs the same film backwards: a ghost of the card lifts off the monitor
toward the bottom edge, and the real card drops in from the top of the phone.

Both gestures have a touch twin with the same motion: drag the card up off
the screen to throw, drag the empty outline down to pull.

## The grab

A grab is the one moment the PC shows something that is not a card, so it
borrows everything from the aim marker and adds one shape.

- **Marker.** The same yellow dot in its two rings. While Grab is held it is
  steadier than when throwing (it has to rest on a line of text), and the
  phone takes its place from a moment before the thumb lifted.
- **Outline.** A frame around what would be taken, in the marker's own
  colours: yellow between two dark hairlines, so it reads on a white page and
  on a dark editor. A link or a picture gets 4px of air; a window is framed
  exactly. Corners are 10px, less on a one-line link.
- **Label.** A dark pill with yellow text just above the frame: "Link ·
  example.com", "Window · Notes", "File · report.pdf". Inside the frame's
  top edge when there is no room above.
- **No travel.** The outline does not slide from one thing to the next. It
  has to be exactly where the thing is at once; an outline in transit points
  at nothing. It only fades, in 120ms.
- **Box.** Same frame, faintly filled with yellow, labelled with its size in
  real pixels in tabular figures.
- **Taken.** The frame blinks once in the card colour, like a shutter, and
  the pull's ghost card lifts off from its middle. Every mark comes off the
  screen, without a fade, before the screenshot is made.
- **On the phone.** Nothing moves. The line under the card names what is
  outlined and what letting go will do, and the phone ticks when the marker
  catches on something small.

The Grab button is the screen's one filled button while the hand is empty.
It presses to 0.97 like every other control and stays pressed while held.

## Without motion

"Use buttons instead" is a plain text switch at the bottom, not a settings
page: one choice does not earn a page. It turns the sensors' gestures off and
puts a button where each one was: Send for the flick, Pull clipboard for the
yank, the touchable map for pointing. Send is then the filled button, and
Save or Open step down to an outline so there is still only one.

The flight of the card is a separate matter and follows the system's
reduced-motion setting, as before.

## Motion rules

- The card moves on springs, because a spring keeps its velocity when
  something interrupts it. Chrome (buttons, text, the window) uses
  `cubic-bezier(0.23, 1, 0.32, 1)` and stays under 220ms.
- Only `transform` and `opacity` animate.
- A calibration is checked by eye, not taken on trust: for six seconds
  after the last tap the aim marker shows on the PC with nothing in hand.
- Choosing a computer by pointing is confirmed where the eyes already are:
  the computer now aimed at shows the aim marker for a second and a half, and
  the phone gives one light tick.
- Nothing moves unless the person did something. No idle loops, no pulsing
  status dots. The calibration target is the one exception: it breathes while
  it waits for a tap, and stops when it gets one.
- Pressed controls scale to 0.97. Hover styles sit behind
  `(hover: hover) and (pointer: fine)`.
- Exits are quicker than entrances.
- With reduced motion (Windows "Animation effects" off, or Android's
  animation scale at 0) the card fades in where it lands, with no flight, no
  squash and no ring.

## Words

| Moment | Text |
| --- | --- |
| Nothing shared yet | "Nothing in hand." |
| Holding | "Flick to throw." |
| No computer found | "Looking for your computer" / "Open Fling on your computer. Both need to be on the same Wi-Fi." |
| A second computer, not paired | chip: "Pair Alen's MacBook Pro" |
| Pairing, phone | "Type the code showing on ALEN-PC" |
| Pairing, PC | "Type this on Galaxy Z Fold7" |
| Wrong code | "That code didn't match. 3 tries left." |
| Calibrating | "Point at the middle of the left monitor, then tap." |
| Calibrating, several computers | "Point at the middle of the screen of Alen's MacBook Pro, then tap." |
| Calibrated | "Calibrated. The dot on ALEN-PC is your aim." |
| Calibrated, and now two are | "Calibrated. Point at a computer to choose it." |
| Compass not trusted | "The compass is unsure here. Calibrate once more." |
| Nothing in hand | "Tap here to pick a file, or share to Fling from any app." |
| Hand empty, motion on | "Yank toward you for ALEN-PC's clipboard, or hold Grab and point at its screen." |
| Holding, several computers | "Flick to throw it at Alen's MacBook Pro." |
| Holding Grab, on a link | "example.com. Let go to open it here." |
| Holding Grab, on a window | "Notes. Let go for a screenshot of it." |
| Holding Grab, drawing a box | "Let go to take what is in the box." |
| Holding Grab, pointing away | "Pointing away from ALEN-PC. Let go to cancel." |
| Grabbed | "Grabbed from ALEN-PC" / "Opened from ALEN-PC" |
| Motion switched off | "Buttons only. The phone can stay on the desk." |
| Holding, motion off | "Tap Send. The dot on the map is where it lands." |
| Holding, motion off, several computers | "Tap Send. It goes to ALEN-PC, where the dot is on the map." |
| Landed | "Landed on ALEN-PC" |
| Pulled | "Caught from ALEN-PC" |
| Empty clipboard | "ALEN-PC's clipboard is empty." |
| PC toast, file | "report.pdf" / "Saved to Downloads/Fling" |
| PC toast, text | "Copied to clipboard" |

Errors say what happened and what to do next. No exclamation marks.

## Checked against the defaults

Yellow is here because of the sticky note, not because it was free. No
gradient, no glass, no card grid, no uppercase micro-labels, no emoji icons,
no status dots, no counters. The near-black dark mode keeps a single accent,
which is the usual default; it stays because dark mode is the light design
with the field switched off, and the accent is the same sticky-note yellow.
