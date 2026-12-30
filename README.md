<img src="pc/app-icon.svg" width="88" alt="Fling's icon">

# Fling

A pocket on your Android phone, with your photos, your files, whole albums and
folders, or whatever you shared to it peeking out. Point the phone at a
computer's screen and flick. It lands on that screen, and opens there. Yank
the phone back toward you and the computer's clipboard comes to the phone.
Hold Receive, point at a link, a file or a window on the screen, let go, and
that comes to the phone without being copied first.

The phone can be linked with several computers at once, Windows PCs and Macs.
Whichever one you point at is the one a throw lands on and a yank pulls from,
so the phone carries things between them: yank at the PC, turn, flick at the
Mac.

Every one of those also has a button, for when you would rather not move the
phone at all.

It works over your home Wi-Fi. There is no account and no server. The apps ask
the internet one thing: whether GitHub has a newer Fling.

In this file "the PC" means whichever computer runs the desktop app. Where
Windows and macOS differ it says so.

## Get it

The [latest release](https://github.com/AlenVelocity/fling/releases/latest) has
three pieces. Take all of them from the same one: every version so far speaks
version 1 of the protocol, but a mix of them has not been tried.

| File | For | How |
| --- | --- | --- |
| `Fling_x.y.z_x64-setup.exe` | Windows 10 or 11 | Run it. It is not code-signed, so SmartScreen warns: choose **More info**, then **Run anyway**. Allow it through Windows Firewall when asked |
| `Fling_x.y.z_universal.dmg` | macOS 11 or later, Apple silicon and Intel | Quickest: run `curl -fsSL https://fling.alen.is/install.sh \| sh` in Terminal, which installs the latest release without the macOS warning. Or open the disk image and drag Fling to Applications. It is not notarised, so macOS refuses the first time: open System Settings > Privacy & Security, scroll down and choose **Open Anyway**. "On a Mac" below lists the permissions it asks for |
| `Fling_x.y.z.apk` | Android 13 or later | Open it on the phone and allow your browser or file manager to install apps when Android asks. It goes over 0.1.0 and 0.2.1. Uninstall `Fling_0.2.0_test-key.apk` first: that one was signed with another key |

Put the phone and the computers on the same Wi-Fi, open Fling on each, and
follow "Pair the phone with the PC" below.

## When there is a newer one

While you use it, each app asks GitHub which full release is the latest, at most
about once a day. It sends no name, no id and nothing about your things. GitHub
sees what every website sees, your internet address, and that something called
Fling asked. Without a connection, or with an answer that makes no sense, nothing
is said.

If that release is newer than yours, the phone says "Fling 0.3.0 is out" on the
front of the pocket, and on the computer a card with the number stands in the
window. **Download** has your browser fetch the file for that system, and you
install it the way you did the first time. **Later** keeps it quiet about that
version. It can still be found under the computers on the phone, and behind the
three dots on the computer.

Nothing is downloaded or installed by itself. On a Mac the new app has to be
allowed Screen Recording and Accessibility again ("On a Mac" below says why).
Versions before 0.2.1 do not ask, so they have to be replaced by hand once.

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

The small films of the landings, in both apps, show a drawn desktop with
pictures from [MeowScript's site](https://meowscript.vercel.app). The cat is
[Toon Cat FREE](https://sketchfab.com/3d-models/toon-cat-free-b2bd1ee7858444bda366110a2d960386)
by [Omabuarts Studio](https://sketchfab.com/omabuarts), repainted. The clouds
are made from
[Clouds model to blender](https://sketchfab.com/3d-models/clouds-model-to-blender-14b33cd015b048548670c7a696d71f1e)
by [gallanonim](https://sketchfab.com/gallanonim) and
[Stylized clouds](https://sketchfab.com/3d-models/stylized-clouds-e326c36890364526910cba03c1393ebc)
by [lavakongen](https://sketchfab.com/lavakongen), piled up and lit. All three
are under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Whoever
made the rest of what is in those pictures is on
[MeowScript's credits page](https://meowscript.vercel.app/credits).

## The landing page

[site/](site) is one pocket. Flick a print at the page to try the five
landings, or pull the seam up for the downloads. It uses the desktop app’s
rope and landing code directly. Only the site needs its packages installed.

```sh
cd site
npm install
npm run dev
```

`npm run build` leaves static files in `site/dist`. To publish it on Vercel,
import the repository and set the project's Root Directory to `site`;
[site/vercel.json](site/vercel.json) says the rest. The version and the download
links come from [site/src/release.ts](site/src/release.ts). Include files
outside the Root Directory so Vite can read `pc/src/cloth` and
`pc/src/landings`. The site passes the displayed version to the Mac installer.
The command under Get it above still follows the latest full release.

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

- Left click opens a small window: a pocket with the last nine things that
  landed in it. Drag sideways or scroll to leaf through them, pull the front one
  up and drop it into any window, or press **Open** or **Show in folder**. The
  words at the top open the rest: the paired phones (with "Forget", and the
  address to type on a phone that cannot find the PC), how things arrive, and
  behind the three dots the theme, the folder and Quit.
- Right click has "Open Downloads/Fling" and "Quit Fling".

### How things arrive

There are five ways for a throw to land. Choose one in that window or on the
phone; choosing plays it once on your screen with a sample.

| | What you see | Better with a picture of the screen |
| --- | --- | --- |
| **Silk** | It comes up as a sheet of heavy silk and lays itself flat | no |
| **Flock** | It arrives as a cloud of grains that turns over the desk and settles into the thing | no |
| **Glass** | It breaks through the screen from behind, and the glass heals | yes |
| **Slam** | It slams down among your windows, and they all jump | yes |
| **Surface** | Your desktop turns out to be liquid, and it comes up through it | yes |

All five can use one picture of the screen, taken as the throw arrives: the
last three are made of it, and with the first two your windows stir a little.
It stays in memory for the second or two the landing takes and is then
dropped: never saved, never sent. macOS wants the Screen Recording permission
for it and may show its recording dot for a moment. Without the permission they
are drawn over your live desktop instead, and nothing on it moves.

What happens to each thing you throw:

| You throw | The PC |
| --- | --- |
| Text | Puts it on the clipboard. It stays where it landed for a few seconds |
| A link | Opens it in your default browser |
| A picture | Saves it to `Downloads\Fling` and opens a borderless preview where it landed. Drag it to move it, double-click to open it in your picture viewer, Esc to close |
| Any other file | Saves it to `Downloads\Fling` and leaves it where it landed for a few seconds. Click it to show the file in Explorer, or drag it to have it stay on the screen. To drop the file into another app, pull it out of the pocket in the small window |
| A folder or an album | Saves it as a real folder in `Downloads\Fling`, with the folders inside it. It gets its name only when all of it is there, so a folder you can see is always whole |

Paired phones are remembered in `%APPDATA%\dev.fling.desktop\paired.json`,
and the chosen landing next to it in `settings.json`.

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
comes the first time it matters. For the last two Fling opens the right list in
System Settings and puts itself next to it: drag the icon onto the list. For
Screen Recording Fling then starts again by itself, because macOS wants that.
Each can be changed later under System Settings, Privacy & Security:

| macOS asks about | When | Without it |
| --- | --- | --- |
| Local Network | When Fling starts | The phone cannot find or reach the Mac |
| Screen Recording | The first grab that takes a picture, or when you choose Glass, Slam or Surface | Screenshots show the wallpaper and no windows, and nothing on your desktop moves when something lands |
| Accessibility | The first grab, or the first pull with nothing newly copied | A grab finds windows but never a link or a picture inside one, and a pull never brings selected text |

The app is signed "ad hoc", without a developer certificate, so macOS ties
these permissions to the exact build. A new `Fling.app` over the old one has to
be allowed again, and Fling offers that the next time it matters. It removes its
old line from the list first, so that the new one can be dropped onto it.

Keep the app in Applications. macOS guards Documents, Desktop and Downloads, and
an app that runs from there has it ask about the folder.

When the Mac's display has gone to sleep, a throw, a grab or aiming wakes it, as a
key would. It unlocks nothing: behind a locked screen a file is saved all the same.

What a grab finds on a Mac: a link or a picture in Safari and in apps built
on Chromium or Electron, otherwise the window under the marker, and the
whole screen over bare desktop, the Dock or the menu bar. A file in Finder
gives the Finder window, not the file: that is not written yet. Selected
text comes on a pull the same way as on Windows.

The test client works the same way (`node fling-test.ts test --code 246810`
against a debug run), with two things to know. Start Fling while the display is
awake: while it sleeps macOS reports no monitors at all, and until Fling has
seen one, pairing answers with none. And the check that copies files puts files from `testclient/` on
the clipboard, which makes a clipboard manager such as Raycast ask for
access to that folder.

Checked on a 14-inch MacBook Pro (one Retina display, macOS 27). Not
checked: two displays. The arithmetic for two with different scale factors is in
the unit tests, and nobody has seen it on a desk.

## Build and install the phone app

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
cd android
.\gradlew assembleDebug
```

The APK is `android\app\build\outputs\apk\debug\app-debug.apk`.

`.\gradlew assembleRelease` makes the APK a release carries. It is a sixth of the
size, and Android draws a debug build more slowly, so judge how things move on
this one. It is signed with your own key if `~/.gradle/gradle.properties` names
one (the top of [android/app/build.gradle.kts](android/app/build.gradle.kts)
says how), and with the debug key otherwise. Android refuses to install an APK
over one signed with a different key: uninstall the old one first, which also
forgets its pairings.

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
2. Open Fling on the phone. Within a few seconds "Meet Fling" shows a screen
   with the PC's name on it.
3. Press **Pair**. Six digits stand up out of the pocket in the PC's window.
4. Type them on the phone. They send themselves on the sixth.

The phone now holds a token for that PC and reconnects by itself whenever
the app is open. A code lasts two minutes and allows five tries. **Forget** in
the PC's window, under the phone's name, removes a phone; it has to pair again
after that. **Forget computer** on the phone, behind the three dots next to a
computer, does the same from the other side.

If the phone keeps looking, press **Enter address** and type the one the PC's
window shows under the phone's name.

## Several computers

Press the computer's name at the top left of the phone's screen. The pocket goes
up, and every computer Fling knows is on it with its monitors: "Ready", "Asleep"
or "Looking". **Add computer** finds others on this network, or takes an address
for one the search does not find.

The phone stays connected to all of them at once and remembers where each one
was, so the next time the app opens they are simply there. The one with the
check mark, whose name is at the top, is the **target**: where a throw lands, and
where a yank or a grab takes from.

There are two ways to choose it:

- **Tap it** on that page. This always works, with motion on or off.
- **Point at it.** Aim once at each computer (next section). From then on the
  target follows the phone: swing it from the PC's monitors to the Mac and the
  name at the top changes, the phone ticks, and the marker shows on the Mac's
  screen for a moment so you can see it took.

So to move something from the PC to the Mac: point at the PC and yank (or
grab), turn to the Mac, flick. It stands in your pocket in between; it never has
to be saved on the phone. Turning and flicking may be one movement: a throw goes
where the phone pointed as the flick began.

Pointing only changes the target when you swing from one computer's screens to
another's. It never overrides a computer you chose while the phone is held
still, and aiming at the ceiling or your lap changes nothing.

## Aim at your screens

This is only for two computers or more, and it is one tap for each. It tells
Fling how far you turn from one to the next. Fling offers it after pairing the
second one. Later it is on the page behind the computer's name, as **Aim at your
screens** or **Aim again**.

1. A computer draws a ring in the middle of its main monitor, and the phone says
   which computer it is: "Aim at Desk PC".
2. Hold the phone the way you will when throwing, and point its top edge at
   the ring, the way you point a TV remote.
3. Tap anywhere on the phone. Repeat for the next computer.

If both came out in the same direction the phone says so and starts over. The
tap itself knocks the phone a little, so what is measured is where it pointed in
the moment before your finger landed: hold still, then tap.

**It lasts** until you move your chair or one of the computers. What the phone
cannot know is which way it faces when you open the app: its gyroscope tells how
far it has turned, and not where from. So it begins with the computer you used
last, waits a few seconds for it to answer, and otherwise takes the one that did.
The first thing you point at is taken for that one, and its marker shows there
for a moment. If that is the wrong one, tap the right one's name and point at it,
and everything fits again. Leaving the app for half a minute does not lose the
direction.

A gyroscope drifts by a degree or so a minute. Everything you grab takes a
little of that back, since nobody grabs from a screen they do not face. After a
long time without that, the choice may change over a little too early or too
late. A tap on the name puts it right.

The further apart the computers stand, as seen from your chair, the better: 45
degrees at the least, 70 if you can. In the recordings the tests replay, flicks
meant for one screen were up to 33 degrees off it. With a quick turn put in front
of every flick, 11 of 132 went to the wrong computer, most of them with the two
50 degrees apart, and 14 were not taken for a flick at all. A short stop between
the turn and the flick helps, and the name at the top says who gets it.

A throw lands in the middle of the computer's main monitor. The compass used to
be asked where exactly on the desk you point. Next to monitors and laptops it was
wrong by many degrees and by different ones after every turn, so it is not asked
any more, except on a phone that has no other way to tell its direction.

## Throw and pull

What the phone opens on is a pocket with your newest photos and files in it. The
one in front is the one a flick throws. Swipe sideways to leaf through them.

- **Flick** the phone forward, toward the monitor. What is in front leaves
  through the top of the screen. You feel one tap as it goes and a softer one
  when it lands, and "Landed" shows under the computer's name. Or throw the
  thing itself off the top with your finger, or press **Fling**.
- **Several.** Tap things and they stand up out of the pocket with a number on
  them. A flick then throws all of them, in that order.
- **From another app.** Share anything to "Fling to PC", several things at once
  if you like. They stand in the pocket until you throw them or press **Put
  down**.
- With nothing in hand, **yank** the phone toward you, pull the pocket down
  with your finger, or tap **Receive**. The PC's clipboard falls into the pocket:
  text, a link, a picture, or copied files. **Save** keeps it on the phone (files
  go to `Download/Fling`; for text the button says **Copy** and for a link
  **Open**), **Share** passes it to another app, and a flick throws it on.
- Select text on the PC and yank, without copying it. If you have copied
  something new since your last pull, that comes first; yank again for the
  selection.

A movement of the phone throws nothing before you have touched the pocket,
shared something to Fling or caught something, so opening the app in a moving
hand is safe.

Something that cannot be delivered falls back into the pocket, and the phone
says why.

The landing's name at the top right opens the five ways things can arrive, with a
film of each. The half disc next to it turns the app dark, and back to yellow.

The same layout runs on the cover screen and the inner screen of a Fold. What
is in the pocket stays there when you fold or unfold.

### All your photos and files

**Library**, at the lower left, lets everything out of the pocket: "Recent",
"Photos" with your albums first, "Files" with your folders first, and "Text",
where you can also write something.

- Tap a photo or a file to pick it. It gets a check mark.
- **All** on an album or a folder takes the whole of it. Tapping the album
  itself opens it, and there "Take all 214" does the same. Then tap the ones
  you do not want: it stays one album, without those.
- Hold one until the phone ticks and draw over the others to pick a whole run.
- **Done** puts what you picked into the pocket. A flick throws it.

An album or a folder arrives on the PC as a folder, with the folders inside it,
in `Downloads\Fling`. While something large is on its way the front of the pocket
shows how far it is, with **Stop** under it, and it goes on when you leave the
app, with a notification that says the same. A file that cannot be read is
left out, and the phone says so: "Flung 212 of 214".

A PC with an older Fling takes no whole folders, and the phone says so.

### What the phone asks for

Nothing is asked for before it is needed, and Fling works without any of it.

| Android asks about | When | Without it |
| --- | --- | --- |
| Photos and videos | "Allow photos", where your photos would be | "Pick one" opens Android's own chooser. With "Only selected photos" Fling shows those, and "Choose more" changes which |
| All files | "Allow files", where your files would be. Android opens its settings for this one | "Pick one" takes one file, and "Choose a folder" takes a whole folder through Android's chooser |
| Notifications | The first large throw | It is sent all the same, only there is nothing to see it by outside the app |

What Fling reads there stays on the phone until you throw it.

## Grab from the PC's screen

Hold **Receive**, at the lower right, and point the phone at the PC. The marker
appears there, and an outline shows what letting go would take:

| The outline is round | Letting go |
| --- | --- |
| A link | Opens it in the phone's browser |
| A file in Explorer or on the desktop | Brings the file |
| A picture in a browser or an app | Brings a screenshot of just the picture |
| Anything else | Brings a screenshot of that window, or of the whole monitor over bare desktop |

The phone says the same in words, and ticks when the marker catches on a link, a
file or a picture.

- **It goes where you turn the phone.** The marker begins in the middle of the
  main monitor. The same turn always takes it equally far, and turning back
  brings it back. What your thumb does meanwhile makes no difference.
- **Press first or lower the phone first**, either way. The marker waits in the
  middle until the phone has come down, or has finished turning.
- **To the other computer.** Turn on to it while you hold, and the marker goes on
  in the middle of its screen.
- **Cancel.** Swing the phone away from the monitors and let go.
- **Motion off.** Your thumb moves the marker, like a finger on a laptop's
  trackpad.

### Pointing at small things

A line of text on a monitor is half a degree high from where you sit, and no
hand in the air is that steady. So both sides help:

- **Trembling is taken out** when the phone hardly turns, and not on the way,
  where it would only be felt as lag.
- **Near is enough.** The PC takes the nearest link or file within 22 points of
  the marker, outlines it, and holds on to it until the marker is clearly
  somewhere else. What is outlined when you let go is what you get.
- **An edge stops the marker**, and the first turn back takes it along again.

If it is too quick or too slow for your hand, "Tune the flick and the pull" has
the number.

How well the outline finds links and files depends on the app: it works in
browsers (checked in Edge and Zen) and in Explorer. An app that tells Windows
nothing about its contents only ever gives its window.

## Without moving the phone

Press the computer's name at the top of the phone's screen, then turn **Buttons
only** on. That turns flick, yank and pointing off, and the phone can lie on the
desk.

- **Fling** throws what is in front, or everything you picked.
- On the page with the computers its monitors become something to touch: tap one
  to choose where throws land. The dot shows the spot, and the PC shows its
  marker there while you hold something.
- **Receive** opens a page with the PC's monitors. **Pull the clipboard** does
  what a yank does. Or tap a monitor, move the marker with your finger until the
  outline is around what you want, and press **Take it**.

The same place switches back. The choice is remembered.

Separately from that, with Android's animations turned off ("Remove
animations") nothing on the phone swings or flies, and with Windows'
"Animation effects" off, or "Reduce motion" on a Mac, things fade in where they
land.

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
| With two computers, the target flips while you aim near the edge between them | Raise `TARGET_SWITCH_DEGREES` (3) |
| Pointing somewhere else entirely changes the target | Lower `TARGET_REACH_DEGREES` (25) |
| It changes to the wrong side of the line between two computers | Change `SCREEN_SPAN_DEGREES` (40), how much of your view a main monitor is taken to fill |
| The grab marker moves too fast, or takes too much turning | Raise or lower `GRAB_SPAN_DEGREES` (40): that many degrees take it across the main monitor |
| It will not sit still on a link | Lower `GRAB_STEADY_HERTZ` (1.8). It will trail your hand more |
| A grab is called off when you did not mean it, or will not be | Raise or lower `GRAB_AWAY_DEGREES` (18) |
| A grab takes the thing next to the one outlined | Raise `GRAB_RELEASE_LOOKBACK_MS` (70): your thumb jolts the phone more than that allows for |
| With motion off, the marker moves too fast or too slowly | Change `GRAB_PIXELS_PER_DP` (6) |

To see what your own movements measure, set `SHOW_TUNING_READOUT` to true
and reinstall. With the phone on USB, `adb logcat -s Fling` then says for each
movement the top speed toward the screen and toward you, how much of each came
as a burst, and what the detector made of it:

```
movement 12: to screen 2.8 (burst 2.1) · to you 0.9 (burst 0.5) m/s -> Flick: 2.8 m/s, strength 0.88
```

When nothing fired, the end of the line names the threshold that was missed.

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
small diary (`RECORD_AIM_LOG`, on by default): once a second which way the phone
points, and a line for every flick, every grab and every change to another
computer. Copy it out of a debug build with the phone on USB:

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

The numbers for how things move are separate. Each way of landing has its own
file in [pc/src/landings/](pc/src/landings), with its numbers at the top; the
cloth in the window and on the phone is
[pc/src/cloth/cloth.ts](pc/src/cloth/cloth.ts) and
[ui/line/](android/app/src/main/java/dev/fling/app/ui/line), which hold the
same numbers.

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

`grab` holds **Receive** at a point for `--hold` seconds and prints what
the PC outlined and what came back; screenshots and files are written to
`testclient\pulled`. `hover` only holds it over each point in turn and prints
what was outlined, which is the quick way to see what an app offers.

`node fling-test.ts test` runs 48 checks and exits non-zero if any fails:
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
| `FLING_LATEST` | Ask this address for the latest release instead of GitHub |
| `FLING_SETTINGS_APP` | On a Mac: the identifier of an app that stands in for System Settings when permissions are asked for |
| `FLING_ALLOWED` | On a Mac: a file whose existence stands in for the permission |

```powershell
$env:FLING_TEST_PAIR_CODE = "246810"; $env:FLING_DRY_OPEN = "1"; npm run tauri dev --prefix pc
```

```powershell
node testclient\fling-test.ts test --code 246810
```

Other tests:

- `cargo test --manifest-path pc\src-tauri\Cargo.toml` runs 76 unit tests of
  the PC backend on a Mac, and about as many on Windows. The Mac's grab code is
  compiled into the Windows test run as well, so a slip in it shows up on either
  machine.
- `.\gradlew test` in `android/` runs 285 unit tests: flick and pull detection
  on made-up sensor traces and on two real recordings (22 flicks, 4 yanks), also
  with a quick turn added just before each flick, which way the phone points
  (upright, sideways, knocked by a tap, after its sensors were off), choosing
  between two computers by pointing, the grab marker (by hand, by thumb, at the
  edges, pressed in the middle of a turn), the cloth and the line of the pocket,
  picking and taking back out of albums and folders, sending a whole folder,
  when to say that there is a newer Fling, and the phone's protocol messages.
- `node testclient\fake-computer.ts` is a pretend second computer for trying
  the phone app's several-computers side with one real computer in the room.
  It prints what is thrown at it and answers a pull with a line of text. Add
  it on the phone with **Add computer**, **Enter address** and this PC's address
  with port 47810; its pairing code is 246810.
- `npm run dev` in `pc/`, then `http://localhost:1420/overlay.html` in a
  browser, is every landing over a drawn desktop, with no app behind it. Click
  to throw; the line at the top names the keys. `http://localhost:1420/` is the
  small window the same way.

## When something does not work

| Problem | Likely cause |
| --- | --- |
| Phone says "Looking for it" and finds nothing | Wi-Fi is off on the phone (mobile data alone cannot reach the PC), Windows Firewall blocked Fling, the two are on different networks, or the router isolates Wi-Fi clients from each other. Typing the PC's address gets round the last one only if the router allows the connection at all |
| Phone wants to pair with a PC it was paired with | The PC forgot the phone. Press "Pair" again |
| A second computer never shows up under "Add computer" | The network search missed it. Press "Enter address" and type the one its window shows. The phone remembers it after that |
| Things go to the wrong computer | Look at the name at the top. Press it, tap the right one and point at it: from then on pointing fits again. If it keeps going wrong, the computers or your chair have moved: "Aim again" |
| Most files are missing under Files | Android shows an app only its own files until you allow all of them: "Allow files", or "Choose a folder" for one folder |
| "Flung 212 of 214" | Two files could not be read, often because they are only in the cloud or belong to another app. The rest arrived |
| It lands on the wrong monitor | Throws go to the main one. Choose another as the main one in the computer's display settings, or turn **Buttons only** on and tap a place on its monitors |
| Nothing lands, the phone says the PC refused it | Look at the message: a damaged transfer is worth one retry; "could not save" means `Downloads\Fling` is not writable; "has no screen on" means a Mac that is shut |
| Grab only ever outlines the whole window | That app does not describe its contents to Windows. The window is what you get |
| A yank brings old clipboard text, not what is selected | Something was copied since the last pull, so that came first. Yank again |
| A picture lands as a sheet, not a preview | The format is one WebView2 cannot decode, such as HEIC. The file is saved all the same |
| `gradlew` stops at "Fetching distribution" | Java could not reach the Gradle download. Fetch `gradle-9.8.2-bin.zip` from services.gradle.org with a browser or curl and put it in `%USERPROFILE%\.gradle\wrapper\dists\gradle-9.8.2-bin\<the folder already there>\` |
| The build says a library needs compileSdk 37 | A dependency was updated past Android 16. Either keep the versions in `android/app/build.gradle.kts`, or install the Android 17 platform and raise `compileSdk` |

## What has and has not been tried

The aiming and the grab marker described above are new in 0.2.2. They were tried
in the unit tests, and in an Android 16 emulator with two pretend computers 50
degrees apart: grabbing from one, turning and flicking at the other in one
movement, holding Receive with a thumb that wobbles, turning to the other
computer while holding, lowering a phone that was being read, the phone sideways,
buttons only, and coming back to the app. Also what goes wrong around it: a
computer that answers late, one whose monitors change during a grab, a yank while
the app is away, and sensors that stop for a second, during a grab and while
aiming. A release build of it went over one of 0.2.1 and kept the pairings.
Which way the emulator turned was exact, and a hand is not. So Fling's
owner took a debug build of it to a desk with a Windows PC and a MacBook Pro, and
found it good: hold Receive over a picture on the PC, let go, turn, and flick it
onto the Mac. There was no list to go through and nothing was measured.

Version 0.2.0 had a new face on every side, so this list started again there.
What was tried in a hand before it is at the end.

On a MacBook Pro (one Retina display, macOS 27):

- The phone app in an emulator, paired with the app on the Mac and throwing at it
  through a locked screen with the display asleep: photos and a video one after
  another, an album of 22, three files at once with one of 50 MB, words and a
  link, by flicking up and by button; the clipboard back again; choosing a landing;
  the phone app and the Mac app started again in between.
- The test client on the real desktop, against a debug run: all 47 checks it had
  passed, on a build from a few hours before the last changes. What came after,
  such as waking the display, was tried with the phone app as above.
- All five landings on the real desktop, with the picture of the screen and
  without it, and frame by frame in the browser with a picture, a picture that
  has no small copy, and a folder.
- The way to a permission, with a stand-in for System Settings that has a list
  to drop onto: the helper sits next to it, the icon is dragged, Fling starts
  again. In the real System Settings only macOS and the person at the Mac can
  finish it.
- The phone app 0.1.0 against 0.2.1 on the Mac: pairing and throwing a file.

On a Windows 11 PC (two monitors at 100 %, one at 240 Hz and a portrait one at
180 Hz):

- 0.2.1, a debug run of it: the tray icon and its menu, the window in yellow and
  dark with all its pages, pulling a file out of it, pairing, forgetting and
  pairing again, and all 48 checks of the test client.
- All five landings on both monitors with a picture, words, a link and a file. They
  run at about 240 frames a second, with a slow frame or two as Silk and Glass begin.
- The clipboard to the phone, and Receive over a link, a picture, a page, a file, a
  PDF, an Explorer window, the whole screen and a drawn box.

In Android 16 emulators, small, large and unfolded, at normal and at 130 % type,
yellow and dark:

- Pairing, throwing one thing, several, a whole folder and an album, by button
  and by hand, Stop, a throw that is refused and comes back, the computer going
  to sleep, receiving, holding Receive, and every page.

That a newer Fling is said, and stays unsaid when there is none, no connection or
an answer that makes no sense, was tried in all of them against a pretend GitHub.

On a real phone, the versions before 0.2.2 were found good by their owner except
for the aiming, which kept losing its place and mixed up the PC and the Mac.

Not tried by anyone yet, or not known to be:

- The frame rate of the pocket on a real phone, in numbers.
- The new aiming in any other hand, on any other phone, or with more than two
  computers.
- The Windows installer itself. The app inside it is the one that was tried.
- Windows 10, and monitors at any other scale than 100 %.
- The Intel half of the Mac app.
- Two displays of different sharpness on a Mac. The arithmetic is in the unit
  tests.

From the versions before, and unchanged since: flicks, yanks and aiming were
tried on a Galaxy Z Fold 7. Their detection was rebuilt twice from recordings
made on that phone (22 flicks and 4 yanks of them are replayed in the unit tests), and
its owner found it consistent. The thresholds are fitted to one person's hand.
Files, links and pictures were grabbed from Edge, Zen and Explorer on a PC, and
from a browser on a Mac.
