<img src="pc/app-icon.svg" width="88" alt="Fling's icon: a dark card leaning on a yellow square">

# Fling

Share something on your Android phone, point the phone at a computer's screen
and flick. The item flies onto the computer and opens where you aimed. Yank
the phone back toward you and the computer's clipboard comes to the phone.
Hold Grab, point at a link, a file or a window on the screen, let go, and that
comes to the phone without being copied first.

The phone can be linked with several computers at once, Windows PCs and Macs.
Whichever one you point at is the one a throw lands on and a yank pulls from,
so the phone carries things between them: yank at the PC, turn, flick at the
Mac.

Every one of those also has a button, for when you would rather not move the
phone at all.

It works over your home Wi-Fi. There is no account and no server.

In this file "the PC" means whichever computer runs the desktop app. Where
Windows and macOS differ it says so.

## Get it

Download the three pieces from the
[latest release](https://github.com/AlenVelocity/fling/releases/latest):

| File | For | How |
| --- | --- | --- |
| `Fling_x.y.z_x64-setup.exe` | Windows 10 or 11 | Run it. It is not code-signed, so SmartScreen warns: choose **More info**, then **Run anyway**. Allow it through Windows Firewall when asked |
| `Fling_x.y.z_universal.dmg` | macOS 11 or later, Apple silicon and Intel | Quickest: run `curl -fsSL https://fling.alen.is/install.sh \| sh` in Terminal, which installs the latest release without the macOS warning. Or open the disk image and drag Fling to Applications. It is not notarised, so macOS refuses the first time: open System Settings > Privacy & Security, scroll down and choose **Open Anyway**. "On a Mac" below lists the permissions it asks for |
| `Fling_x.y.z.apk` | Android 13 or later | Open it on the phone and allow your browser or file manager to install apps when Android asks |

Put the phone and the computers on the same Wi-Fi, open Fling on each, and
follow "Pair the phone with the PC" below.

## What is in this repository

| Folder | What it is |
| --- | --- |
| [PROTOCOL.md](PROTOCOL.md) | What the phone and the PC say to each other. Both sides follow it |
| [DESIGN.md](DESIGN.md) | The look and the motion, with reasons |
| [pc/](pc) | The computer app, for Windows and macOS: Tauri v2, Rust backend, TypeScript pages |
| [testclient/](testclient) | A fake phone for testing the computer app from a terminal, and a fake computer for testing the phone app |
| [android/](android) | The phone app: Kotlin and Jetpack Compose |
| [site/](site) | The landing page: React and Vite |

Fling is released under the [MIT licence](LICENSE). The font, Gabarito, is
under the SIL Open Font Licence
([android/GABARITO-LICENSE.txt](android/GABARITO-LICENSE.txt)).

## The landing page

[site/](site) is one React page: what Fling does, a card you can throw from a
drawn phone onto a drawn monitor, and the download links. It wears the app's
own design, from [DESIGN.md](DESIGN.md).

```sh
cd site
npm install
npm run dev
```

`npm run build` leaves static files in `site/dist`. To publish it on Vercel,
import the repository and set the project's Root Directory to `site`;
[site/vercel.json](site/vercel.json) says the rest. The version and the download
links come from [site/src/release.ts](site/src/release.ts).

## What you need to build it

| Tool | Version used here | Notes |
| --- | --- | --- |
| Rust | 1.100 (stable, MSVC) on the PC, 1.90 on the Mac | Windows: `winget install Rustlang.Rustup`, and it needs the Visual Studio C++ build tools. macOS: Xcode's command line tools and `brew install rust` or rustup |
| Node.js | 24 | The test client relies on Node 24 running TypeScript files directly |
| WebView2 | any | Ships with Windows 11. A Mac uses the web view macOS has |
| JDK | 25 | Android Studio's bundled one, at `C:\Program Files\Android\Android Studio\jbr` |
| Android SDK | platform 36, build-tools 36 | Wherever Android Studio put it. Say where with `ANDROID_HOME`, or with `sdk.dir=` in `android/local.properties`, which is not committed |

Gradle 9.8.2 is fetched by the wrapper in `android/`.

## Run the PC app

For development, with live reload of the pages:

```powershell
cd pc
npm install
npm run tauri dev
```

To build the app you run day to day:

```powershell
cd pc
npm run tauri build -- --no-bundle
```

That produces `pc\src-tauri\target\release\fling.exe`. Start it and a yellow
icon appears in the tray. `npm run tauri build` without `--no-bundle` also
makes an installer; the first time it downloads NSIS to do so.

The first time the app listens on the network, Windows Firewall asks whether
to allow it. Say yes for the kind of network your Wi-Fi is set to, Private
or Public. Without that the phone cannot connect. Windows
asks again for each copy of the exe in a new location.

What the tray icon does:

- Left click opens a small window: who is linked, the address to type on the
  phone if it cannot find the PC, and "Forget" for each paired phone.
- Right click has "Open Downloads/Fling" and "Quit Fling".

What happens to each thing you throw:

| You throw | The PC |
| --- | --- |
| Text | Puts it on the clipboard and shows a toast where it landed |
| A link | Opens it in your default browser |
| A picture | Saves it to `Downloads\Fling` and opens a borderless preview where it landed. Drag it to move it, double-click to open it in your picture viewer, Esc to close |
| Any other file | Saves it to `Downloads\Fling` and shows a toast where it landed. Click the toast to show the file in Explorer |

Paired phones are remembered in `%APPDATA%\dev.fling.desktop\paired.json`.

## On a Mac

The same app runs on macOS as a menu-bar app. It needs Rust (1.90 or later
is enough) and Node 24; the web view is the one macOS has.

```sh
cd pc
npm install
npm run tauri build
cp -R src-tauri/target/release/bundle/macos/Fling.app /Applications/
open -a Fling
```

That build runs on the kind of Mac it was made on, and also leaves a disk
image in `src-tauri/target/release/bundle/dmg/`. For one that runs on Apple
silicon and Intel alike, which is what a release carries, add the other
target once with `rustup target add x86_64-apple-darwin aarch64-apple-darwin`
and build with `npm run tauri build -- --target universal-apple-darwin`.

To install a release instead, run this in Terminal. It downloads the latest
disk image, copies Fling.app into /Applications (or ~/Applications if that is
not writable) and opens it:

```sh
curl -fsSL https://fling.alen.is/install.sh | sh
```

The script is [`site/public/install.sh`](site/public/install.sh). A disk image
downloaded in a browser is held back by Gatekeeper, because Fling is not
notarised; one downloaded with curl is not, because curl does not mark the
file as downloaded. If you use the disk image, open Fling once from System
Settings > Privacy & Security > Open Anyway.

The yellow icon sits in the menu bar. A click opens the small window under
it, at the top right; a right click has "Open Downloads/Fling" and "Quit
Fling". There is no Dock icon. Paired phones are remembered in
`~/Library/Application Support/dev.fling.desktop/paired.json`, and thrown
files go to `~/Downloads/Fling`.

macOS asks before it lets an app do some of what Fling does. Each question
comes the first time it matters, and each can be changed later under System
Settings, Privacy & Security:

| macOS asks about | When | Without it |
| --- | --- | --- |
| Local Network | When Fling starts | The phone cannot find or reach the Mac |
| Screen Recording | The first grab that takes a picture | Screenshots show the wallpaper and no windows |
| Accessibility | The first grab, or the first pull with nothing newly copied | A grab finds windows but never a link or a picture inside one, and a pull never brings selected text |

The app is signed "ad hoc", without a developer certificate, so macOS ties
these permissions to the exact build. After rebuilding and copying a new
`Fling.app` over the old one it may ask again, and for Screen Recording and
Accessibility the old "Fling" line in System Settings may have to be removed
(the minus button) before the new build can be switched on.

What a grab finds on a Mac: a link or a picture in Safari and in apps built
on Chromium or Electron, otherwise the window under the marker, and the
whole screen over bare desktop, the Dock or the menu bar. A file in Finder
gives the Finder window, not the file: that is not written yet. Selected
text comes on a pull the same way as on Windows.

The test client works the same way (`node fling-test.ts test --code 246810`
against a debug run), with two things to know. The display has to be awake:
while it sleeps macOS reports no monitors at all, and pairing then answers
with none. And the check that copies files puts files from `testclient/` on
the clipboard, which makes a clipboard manager such as Raycast ask for
access to that folder.

Checked on a 14-inch MacBook Pro (one Retina display, macOS 27). Not
checked: two displays, above all two with different scale factors.

## Build and install the phone app

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
cd android
.\gradlew assembleDebug
```

The APK is `android\app\build\outputs\apk\debug\app-debug.apk`.

`.\gradlew assembleRelease` makes the smaller APK a release carries. It is
signed with your own key if `~/.gradle/gradle.properties` names one (the top
of [android/app/build.gradle.kts](android/app/build.gradle.kts) says how),
and with the debug key otherwise. Android refuses to install an APK over one
signed with a different key: uninstall the old one first, which also forgets
its pairings and calibrations.

To install it, turn on Developer options and USB debugging on the phone,
connect it by USB, accept the prompt on the phone, then:

```powershell
.\gradlew installDebug
```

`adb install -r app\build\outputs\apk\debug\app-debug.apk` does the same;
`adb` is in the SDK's `platform-tools` folder. You can also copy
the APK to the phone and open it there.

## Pair the phone with the PC

1. Start Fling on the PC. Put the phone on the same Wi-Fi.
2. Open Fling on the phone. Within a few seconds the top right corner says
   "Found" and the PC's name, and a button appears: "Pair with" that name.
3. Tap it. The PC shows a 6-digit code in its window.
4. Type the code on the phone. It sends itself on the sixth digit.

The phone now holds a token for that PC and reconnects by itself whenever
the app is open. A code lasts two minutes and allows five tries. "Forget" in
the PC's window removes a phone; it has to pair again after that.

If the phone keeps saying "Looking for your computer", tap "Type the
computer's address" and enter the address shown at the bottom of the PC's
window.

## Several computers

Pair with a second computer the same way. Once the phone is linked with one,
any other computer running Fling on the network shows up at the top right as
a chip that says "Pair" and its name. Tap it and type the code. A computer the
network search does not find can be added with "Add a computer" at the bottom:
type the address its window shows.

The phone then stays connected to all of them at once and remembers where
each one was, so the next time the app opens they are simply there. Each has a
chip at the top right. The outlined chip is the **target**: where a throw
lands, where a yank or a grab takes from, and whose screens the little map at
the bottom shows.

There are two ways to choose the target:

- **Tap its chip.** This always works, with motion on or off.
- **Point at it.** Calibrate each computer once (the pill at the bottom
  calibrates the target, so tap a chip, calibrate, tap the other, calibrate).
  From then on the target follows the phone: swing it from the PC's monitors
  to the Mac and the outline moves to the Mac's chip, the phone ticks, and the
  yellow dot shows on the Mac's screen for a moment so you can see it took.

So to move something from the PC to the Mac: point at the PC and yank (or
grab), turn to the Mac, flick. The card is in your hand in between; it never
has to be saved on the phone.

Pointing only changes the target when you swing from one computer's screens to
another's. It never overrides a chip you tapped while the phone is held still,
and aiming at the ceiling or your lap changes nothing. The changeover is
decided while the phone is steady, not during a flick or a yank.

## Calibrate

Fling needs to know which direction each monitor is in. Tap the pill at the
bottom of the phone screen ("Calibrate to aim", later "Recalibrate").

1. The PC draws a ring in the middle of one monitor, and the phone's map
   fills in the same monitor.
2. Hold the phone the way you will when throwing, and point its top edge at
   the ring, the way you point a TV remote.
3. Tap anywhere on the phone. Repeat for the next monitor.

That is one tap per monitor. If the taps do not make sense (the same spot
twice, or the monitors in the wrong order) the phone says so and starts over.
The tap itself knocks the phone a little, so what is measured is where it
pointed in the moment before your finger landed: hold still, then tap.

After calibrating, the yellow dot shows on the PC for a few seconds so you
can see whether it is right, and from then on whenever you hold something.
The map on the phone shows the same dot.

**A calibration is meant to last.** It is kept on the phone, one per
arrangement of monitors, and comes back by itself when you reopen the app,
when you come back from another app, and when a monitor that was asleep
wakes up. You should only need "Recalibrate" after moving your chair or the
monitors.

What makes that possible is the compass. The gyroscope alone drifts by a
degree or so a minute and can lose its bearings each time the app leaves the
screen, so the phone measures the gyroscope against the compass and takes
the difference out, slowly enough that the compass's own twitching never
shows. If the compass cannot be trusted where you sit (Android reports it
needs recalibrating, or a magnet is close) the phone says "The compass is
unsure here" and the calibration you then make lasts until the app next
leaves the screen. Waving the phone in a figure of eight usually settles it.

Before you calibrate, throws still work. They land in the middle of the
primary monitor.

## Throw and pull

- Share anything to "Fling to PC" from any app's share sheet. It appears as
  a card. Share several pictures at once and they stack. Or stay in Fling:
  tap the empty outline to pick files, or "Paste from this phone" to make a
  card of the phone's clipboard.
- Flick the phone forward, toward the monitor. The card leaves through the
  top of the screen. You feel one tap as it leaves and a softer one when it
  lands on the PC. A flick throws the whole stack.
- With nothing in hand, yank the phone toward you. The PC's clipboard arrives
  as a new card: text, a link, a picture, or copied files. "Save" keeps it on
  the phone (text and links go to the phone's clipboard, files to
  `Download/Fling`), "Share" passes it to another app, and a link has "Open".
- Select text on the PC and yank, without copying it. If you have copied
  something new since your last pull, that comes first; yank again for the
  selection.
- "Put down" drops a card without throwing it.

Both gestures have a touch version, which also works if the sensors are not
tuned yet: drag a card up off the screen to throw it, and drag the empty
outline down to pull.

The same layout runs on the cover screen and the inner screen of a Fold. A
card in hand stays in hand when you fold or unfold.

## Grab from the PC's screen

With nothing in hand a Grab button shows at the bottom. Hold it and point the
phone at the PC. The yellow marker appears there, and an outline shows what
letting go would take:

| The outline is round | Letting go |
| --- | --- |
| A link | Opens it in the phone's browser |
| A file in Explorer or on the desktop | Brings the file |
| A picture in a browser or an app | Brings a screenshot of just the picture |
| Anything else | Brings a screenshot of that window, or of the whole monitor over bare desktop |

The line under the card on the phone says the same thing in words, and the
phone ticks when the marker catches on a link, a file or a picture.

- **A box.** While holding, slide your thumb away from the button. The spot
  the marker was on becomes one corner and your thumb drags the other. Let go
  and that part of the screen arrives as a picture.
- **Cancel.** Point the phone away from the monitors and let go.
- **Not calibrated yet.** The marker starts mid-screen and your thumb moves
  it, like a laptop trackpad. There is no box in this mode.

How well the outline finds links and files depends on the app: it works in
browsers (checked in Edge and Zen) and in Explorer. An app that tells Windows
nothing about its contents only ever gives its window.

## Without moving the phone

"Use buttons instead", at the bottom of the phone screen, turns flick, yank
and pointing off. The phone can then lie on the desk.

- **Send** throws the card in hand.
- The map of your monitors becomes something to touch: tap or drag on it to
  choose where throws land. The dot shows the spot, and the PC shows its
  marker there while you hold something.
- **Pull clipboard** does what a yank does.
- With several computers, tap a chip at the top to say which one all of this
  is for.
- **Grab** works as above, steered by your thumb from the spot on the map.

"Use motion instead" switches back. The choice is remembered.

Separately from that, with Android's animations turned off ("Remove
animations") and Windows' "Animation effects" off, cards fade in where they
land instead of flying.

## Tune the flick and the pull

Every threshold is in one file:
[android/app/src/main/java/dev/fling/app/FlingConfig.kt](android/app/src/main/java/dev/fling/app/FlingConfig.kt).
Each value has a comment saying what it does. Change one, then run
`.\gradlew installDebug`.

| If this happens | Change this |
| --- | --- |
| A flick is not noticed | Lower `FLICK_MIN_SPEED` (1.3 m/s), but not much below 1.2 |
| It throws when you only moved the phone | Raise `FLICK_BURST` (0.8 m/s), then `FLICK_MIN_SPEED` |
| A yank throws instead of pulling | Raise `FLICK_MIN_SPEED`: the push forward before a yank reaches about 1.0 |
| A pull is not noticed | Lower `PULL_MIN_SPEED` (1.4 m/s), then `PULL_BURST` (1.0 m/s) |
| Winding up for a flick pulls instead | Raise `PULL_CONFIRM_MS` (350), or `PULL_MIN_SPEED` |
| A pull takes too long to register | Lower `PULL_CONFIRM_MS` |
| Bringing your hand back after a flick pulls | Raise `GESTURE_COOLDOWN_MS` (500), up to about 650 |
| The second of two quick flicks is ignored | Lower `GESTURE_COOLDOWN_MS` |
| Every throw looks equally fast | Lower `FLICK_FULL_SPEED` (3.0 m/s) so ordinary flicks span more of the range |
| It lands where the flick swung the phone, not where you aimed | Lower `STEADY_TURN_RATE` (0.8 rad/s) and `STEADY_ACCEL` (1.5 m/s²), so only a truly still phone sets the aim |
| The aim dot jitters | Raise `AIM_SMOOTHING_SECONDS` (0.045). It will lag more |
| The dot wanders slowly by itself while you hold still | Something magnetic bends the compass where your hand is. Raise `COMPASS_FOLLOW_SECONDS` (30) so it shows less, or set `COMPASS_ANCHOR` to false and recalibrate when the aim drifts, as before |
| The aim is off for longer than a moment after opening the app | Lower `COMPASS_FOLLOW_SECONDS`, and copy out the aim diary (below) |
| "The compass is unsure here" keeps coming up | Wave the phone in a figure of eight. If it never settles at your desk, set `COMPASS_ANCHOR` to false |
| With two computers, the target flips while you aim near the edge between them | Raise `TARGET_SWITCH_DEGREES` (3) |
| Pointing somewhere else entirely changes the target | Lower `TARGET_REACH_DEGREES` (25) |
| The grab marker will not sit still on a link | Raise `GRAB_SMOOTHING_SECONDS` (0.12). It will trail your hand more |
| A grab takes the thing next to the one outlined | Raise `GRAB_RELEASE_LOOKBACK_MS` (110): your thumb jolts the phone more than that allows for |
| A box starts when you only meant to hold | Raise `GRAB_BOX_START_DP` (14) |
| The box, or the thumb-steered marker, moves too fast or too slowly | Change `GRAB_PIXELS_PER_DP` (6) |

To see what your own movements measure, set `SHOW_TUNING_READOUT` to true
and reinstall. The lines under the
card then show, for your last movement, the top speed toward the screen and
toward you, how much of each came as a burst, and what the detector made of
it:

```
to screen 2.8 (burst 2.1) · to you 0.9 (burst 0.5) m/s
Flick: 2.8 m/s, strength 0.88
```

When nothing fired, the second line names the threshold that was missed.

How the gestures are told apart: the phone's acceleration is turned into room
coordinates and added up, which gives its speed toward the monitor you were
aiming at. Recordings of real gestures show a flick and a yank are mirror
images. A flick is a gentle draw back and then a burst toward the screen; a
yank is often a gentle push forward and then a burst toward you. So a gesture
is a burst: enough speed, most of it gained within about a tenth of a second,
in the gesture's own direction. The slow moves around it reach real speeds
too, but gradually. A pull also waits a third of a second to make sure it was
not the wind-up of a flick. The comment at the top of
[GestureDetector.kt](android/app/src/main/java/dev/fling/app/motion/GestureDetector.kt)
has the detail, including the three earlier versions and why each failed.

### The aim diary

When the aim misbehaves it is hard to say why by feel. So the app keeps a
small diary (`RECORD_AIM_LOG`, on by default): once a second which way the
gyroscope and the compass each think the phone points, and at every
calibration tap how far off the previous calibration had become. Copy it out
with the phone on USB:

```powershell
adb exec-out run-as dev.fling.app cat files/aim-log.csv | Set-Content -Encoding utf8 aim-log.csv
```

The format is at the top of
[AimLog.kt](android/app/src/main/java/dev/fling/app/motion/AimLog.kt). It is
about 3 kB a minute while the app is open, capped at 1.5 MB, and stays on the
phone unless you copy it.

### Recording your own movements

With `RECORD_TRACE` set to true the app also writes every raw sensor reading
to a file. Copy it to the PC with the phone on USB:

```powershell
adb exec-out run-as dev.fling.app cat files/trace.csv | Set-Content -Encoding utf8 trace.csv
```

A recording dropped into `android/app/src/test/resources` can be replayed
through the detector in a unit test.
[RecordedGesturesTest.kt](android/app/src/test/java/dev/fling/app/RecordedGesturesTest.kt)
does that with two real sessions recorded on the Fold, and is the model to copy.
The file format is described in
[TraceRecorder.kt](android/app/src/main/java/dev/fling/app/motion/TraceRecorder.kt).
Turn `RECORD_TRACE` off again afterwards; it writes about 30 kB a second
while the app is open.

The numbers for how a card flies are separate: on the PC at the top of
[pc/src/overlay/overlay.ts](pc/src/overlay/overlay.ts), on the phone at the
top of [Hand.kt](android/app/src/main/java/dev/fling/app/ui/Hand.kt).

## Test without the phone

The test client is a fake phone. Start the PC app first.

```powershell
cd testclient
npm install
node fling-test.ts discover
node fling-test.ts pair
node fling-test.ts throw text "hello from the terminal" --at 1280,720
node fling-test.ts throw url https://example.com --at 600,500 --speed 0.9
node fling-test.ts throw image C:\path\to\photo.png --at -700,800
node fling-test.ts throw file C:\path\to\report.pdf
node fling-test.ts pull
node fling-test.ts grab 1280,720 --hold 1.5
node fling-test.ts grab 600,400 --box 300,200,640,360
node fling-test.ts hover 400,300 900,300 1400,300
node fling-test.ts calibrate
node fling-test.ts aim 1280,720 --for 5
```

`--at` is in desktop pixels as PROTOCOL.md defines them. On the PC this was
written on, the landscape monitor runs from 0,0 to 2560,1440 and a portrait
one to its left from -1440,-449 to 0,2111.

`grab` holds the Grab button at a point for `--hold` seconds and prints what
the PC outlined and what came back; screenshots and files are written to
`testclient\pulled`. `hover` only holds it over each point in turn and prints
what was outlined, which is the quick way to see what an app offers.

`node fling-test.ts test` runs 37 checks and exits non-zero if any fails:
discovery, the handshake, refused and accepted pairing, every item type at
aimed coordinates on both monitors, a 24 MB file in 96 chunks, damaged,
short, long and cancelled transfers, file names that try to leave the folder,
pulling text, a link, a bitmap, copied files and an empty clipboard, and
grabbing a drawn box, whatever is under a point, and nothing at all. It
sets the computer's clipboard while it runs and puts back the text that was
there. It deletes the files it creates.

`test` has to type a pairing code. A debug build of the PC app accepts these
environment variables, which a release build ignores:

| Variable | Effect |
| --- | --- |
| `FLING_TEST_PAIR_CODE` | Use this 6-digit code instead of a random one |
| `FLING_DRY_OPEN` | Log links instead of opening the browser |
| `FLING_DATA_DIR` | Keep paired phones in this folder instead of `%APPDATA%` |
| `FLING_SAVE_DIR` | Save files here instead of `Downloads\Fling`. The checks expect the folder to be called `Fling` |
| `FLING_PORT` | Listen on this port |

```powershell
$env:FLING_TEST_PAIR_CODE = "246810"; $env:FLING_DRY_OPEN = "1"; npm run tauri dev --prefix pc
```

```powershell
node testclient\fling-test.ts test --code 246810
```

Other tests:

- `cargo test --manifest-path pc\src-tauri\Cargo.toml` runs 35 unit tests of
  the PC backend on Windows and 34 on a Mac. The Mac's grab code is compiled
  into the Windows test run as well, so a slip in it shows up on either
  machine.
- `.\gradlew test` in `android/` runs 63 unit tests: flick and pull detection
  on made-up sensor traces and on two real recordings (25 flicks, 5 yanks),
  the calibration maths, the compass anchor (surviving a sensor restart,
  cancelling drift, ignoring a bent or untrusted compass), choosing between
  two computers by pointing (a PC's monitors and a laptop below them), the
  grab marker (pointing, drawing a box, steering by thumb), and the phone's
  protocol messages.
- `node testclient\fake-computer.ts` is a pretend second computer for trying
  the phone app's several-computers side with one real computer in the room.
  It prints what is thrown at it and answers a pull with a line of text. Add
  it on the phone with "Add a computer" and this PC's address with port
  47810; its pairing code is 246810.
- `npm run dev` in `pc/`, then `http://localhost:1420/overlay.html` in a
  browser, is the flight animation with no app behind it. Click to throw.
  Add `?slow=4` to watch it at quarter speed.

## When something does not work

| Problem | Likely cause |
| --- | --- |
| Phone says "Looking for your computer" | Wi-Fi is off on the phone (mobile data alone cannot reach the PC), Windows Firewall blocked Fling, the two are on different networks, or the router isolates Wi-Fi clients from each other. Typing the PC's address gets round the last one only if the router allows the connection at all |
| Phone says "Found" but never links | The PC forgot the phone. Tap "Pair with" again |
| A second computer never shows up as a chip | The network search missed it. Tap "Add a computer" and type the address its window shows. The phone remembers it after that |
| Things go to the wrong computer | Look at which chip is outlined. Tap the right one, or calibrate both so that pointing chooses. If pointing picks the wrong one, recalibrate the one it should have picked |
| It lands on the wrong monitor or off target | Recalibrate, pointing with the top edge of the phone and holding still before you tap. If it goes off again without you having moved, copy out the aim diary |
| Nothing lands, the phone says the PC refused it | Look at the message: a damaged transfer is worth one retry; "could not save" means `Downloads\Fling` is not writable |
| Grab only ever outlines the whole window | That app does not describe its contents to Windows. Draw a box with your thumb instead |
| Grab outlines nothing and the marker does not show | Not calibrated and motion is on: the marker starts mid-screen on the main monitor; slide your thumb to move it |
| A yank brings old clipboard text, not what is selected | Something was copied since the last pull, so that came first. Yank again |
| A picture opens as a toast, not a preview | The format is one WebView2 cannot decode, such as HEIC. The file is saved all the same |
| `gradlew` stops at "Fetching distribution" | Java could not reach the Gradle download. Fetch `gradle-9.8.2-bin.zip` from services.gradle.org with a browser or curl and put it in `%USERPROFILE%\.gradle\wrapper\dists\gradle-9.8.2-bin\<the folder already there>\` |
| The build says a library needs compileSdk 37 | A dependency was updated past Android 16. Either keep the versions in `android/app/build.gradle.kts`, or install the Android 17 platform and raise `compileSdk` |

## What has and has not been tried on a real phone

Checked on this PC: all 31 test-client checks against the PC app, the overlay
on the real desktop (see-through, on top, takes clicks only on a toast, lands
at the aimed pixel on the right monitor), a real link opening in the default
browser, and the picture preview.

Checked in an Android 16 foldable emulator against the real PC app: launch,
sharing text and a link into the app, connecting, a refused and an accepted
pairing code, throwing a link by swipe, pulling text and a picture, throwing
that picture back to `Downloads\Fling`, reconnecting after the screen locks,
and the layout on the cover and inner screens.

Checked on the Galaxy Z Fold 7 itself (Android 16):

- The APK installs over adb and the phone has the three sensors the app uses.
- With the phone on the same Wi-Fi it found the PC over mDNS and connected to
  the release build without an address being typed, and it paired.
- Flicks and yanks. Detection was rebuilt twice from recordings made on this
  phone (25 flicks and 5 yanks in all, now replayed in the unit tests), and
  its owner then tried it in the hand and found it consistent.

Grab, buttons and the picker, checked on 29 Nov 2026:

- On this PC with the test client: a link in Edge and in Zen comes back as its
  address, a picture as a screenshot of just the picture, a file in Explorer
  as the file (with extensions hidden), a folder and plain window as a
  screenshot of the window, bare desktop as the monitor, a drawn box as a
  picture of exactly that size. No marker or outline is in any screenshot.
  Selected text comes on the second of two pulls.
- In an Android 16 emulator against the PC app: the Grab button steered by
  thumb (marker and outline on the PC, the line of text on the phone, the
  screenshot arriving as a card), buttons mode, a spot chosen on the map,
  Send, PC clipboard, Paste and the file picker opening.

The lasting calibration, checked on 29 Nov 2026 in the emulator only: a
stored calibration comes back after the app is restarted and after it has
been to the background, the PC's marker then sits where the stored
calibration puts it, and the aim settles within about three degrees a second
after the app opens even though the emulator's gyroscope loses its bearings
by 89 degrees every time. Whether the Fold's gyroscope does the same, and how
steady its compass is at this desk, is not known: the aim diary will show it.

Several computers and the Mac app, checked on 29 and 30 Nov 2026:

- In an Android 16 emulator, with the PC app and `fake-computer.ts` as a
  second computer: pairing with the second one from its chip, both linked at
  once, a tap on a chip moving the target, text pulled from the PC and sent
  to the second computer and the other way round, both computers coming back
  by themselves after the app is restarted, and, with a calibration planted
  for each, the target and the aim marker moving to the other computer when
  the emulated phone is turned to point at it, and back.
- On the MacBook Pro, by an agent working on the Mac itself: the app builds
  and all 37 test-client checks pass against it; the overlay is see-through,
  lets clicks through, takes a click on a toast, shows over a full-screen
  app and above the Dock, and never takes the keyboard; a throw lands on the
  aimed pixel of the Retina screen; a drawn box comes back with exactly its
  pixels; text, a file, a picture and a pull work in the installed app; the
  PC's test client finds the Mac on the network by its name. Grabs of a
  window, a link, a picture and selected text work in a debug run that
  borrowed another app's permissions.
- Not checked: the real phone linked with both, in particular choosing
  between them by pointing (the emulator can only turn its phone in quarter
  turns); a grab in the installed Mac app, which needs two permissions
  granted by hand first; a Mac with two displays.

Not checked by me. These need the phone in a hand and nobody has reported on them yet:

- That a calibration made on the Fold really does last across app switches,
  and that the compass at this desk does not make the dot wander.
- Grab by pointing: whether the marker is steady enough to rest on a link,
  whether letting go keeps the thing that was outlined, and the box drawn
  with the thumb. The numbers behind all three are first guesses.
- Whether a grabbed link opens in the browser you expect on the Fold.

- Flicks and yanks by anyone else, or in the other hand, or on the inner
  screen. The thresholds are fitted to one person's recordings from one
  evening.
- How accurately the aim lands, and how quickly it drifts.
- That the top edge is the natural thing to point with on both screens.
- The haptic taps.
- "Save" and "Share" on a pulled card, and the share sheet entry as Samsung
  shows it.
- How the card's lean and the throw feel at the phone's real frame rate.
