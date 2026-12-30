# Fling design

Read this before changing anything a person can see, on either device. The
colours live in `pc/src/tokens.css` and
`android/app/src/main/java/dev/fling/app/ui/Theme.kt`. The two files hold the
same values; change them together.

## Brief

- **Subject.** Tossing something from your hand onto a screen across the desk,
  the way you would flick a sticky note at a monitor and have it stay where it
  hit.
- **Audience.** One person at a desk with two monitors and a phone in their
  hand. They use it many times a day, for two seconds at a time.
- **Job.** Phone: find the thing, aim, let go. Computer: get out of the way
  until something lands.
- **Concept.** The whole app is **one pocket**. What you can throw stands in it
  and peeks out over the lip. What there is to read is printed on its front.
  The phone and the computer's window are the same pocket, with your things in
  one and what landed in the other.

The pocket is also the way around the app. When something is to be read, the
lip goes up and the page is on the front. When everything on the phone is to be
seen, the lip goes down and lets it all out. There is no second kind of screen,
no card, no sheet from the bottom, no menu.

It is loud, and it is quick. Every big movement is the consequence of
something the person just did, at the speed they did it. Nothing makes them
wait, and a new flick always wins over a movement that is still running.

It is also quiet, in what it says and shows:

- **One thing to do on a screen**, and one strong button for it.
- **Words before signs.** A sign is only there where it is the usual one (Close,
  Back, the check on something picked, the half disc for dark, three dots) or
  where it is the subject: the five landings on the phone's own page for them. A button says
  what it does and has no picture next to the word.
- **When it feels tight, something goes**, before anything gets smaller.
- No emoji, no stars, no sparkle.

How a throw arrives on the computer is a choice between five **landings**. They
are very different from each other, so the rest of the app has to be the same
whichever one is chosen: yellow, one pocket, cloth. That is what makes it Fling.

## Colour

One yellow, one ink. In the dark they change places. Fling is yellow for
everybody, whatever the system is set to, and dark for somebody who says so in
Fling.

| Token | Yellow | Dark | Role |
| --- | --- | --- | --- |
| `field` | `#FFD21F` | `#15110C` | The page |
| `front` | the field | `#1D1811` | The front of the pocket |
| `ink` | `#1A1209` | `#FFD21F` | Words, the filled button |
| `soft` | `#604909` | `#D5BD85` | Small words (5.9:1 and 10:1) |
| `hem`, `stitch` | `#B98911`, `#886810` | `#896825`, `#AE8837` | The edge of the lip and the seam along it |
| `yellow`, `black`, `cream` | `#FFD21F`, `#1A1209`, `#FFF6E2` | the same | What lies over somebody else's windows |

The colour of a page comes from what stands in the pocket. A photo is a print
with a cream border. Files have no pictures, so they are dyed, by what they are:

| Dye | Cloth | Print | Files |
| --- | --- | --- | --- |
| tomato | `#CC3516` | `#FFF3DC` | Fixed pages: pdf, slides, artwork |
| cobalt | `#2C46C8` | `#FFF3DC` | Writing: doc, txt, md, epub |
| moss | `#12684A` | `#FFE9A8` | Tables and data: xls, csv, json |
| pink | `#FF5C93` | `#1A1209` | Sound and film |
| ink | `#1A1209` | `#FFD21F` | Archives and programs. Also links and folders |
| cream | `#FFF6E2` | `#1A1209` | Everything unknown. Also words and digits |

- Print on its cloth is 4.6:1 or better, because names on it get small.
- On the black page ink cloth would vanish. Files are brown there, `#3D2D18`,
  and a folder is yellow with ink print.
- No gradients, glows, outlines or glass on the page. The only shading is the
  light on the cloth, its two shadows, and the dark right behind the lip.
- **Dark comes up like water**: from the bottom edge to the top, its edge
  hanging back in the middle, dyeing what it passes. Nothing moves meanwhile and
  no word is there twice.

## Type

One family: **Gabarito** (OFL), weights 400 to 800. It is bundled in both
apps, so nothing is fetched at run time.

- The name of what is in front is 800, 26 on the phone and 22 in the window. A
  page's heading is 36 and 24. Everything else is 14 to 21, weight 500 to 800.
- A name that is too long is cut in its middle, because the end of a file's name
  says what it is.
- On a file the ending is the picture: `PDF`, as large as fits the sheet. The
  name is under it, up to four lines, then cut with an ellipsis.
- **What stands beside another has no letters.** Half a large word is noise.
  They come up in the cloth as the thing comes to the front.
- Words change when the thing they are about gets to the middle, not before.

## The pocket and the cloth

`pc/src/cloth/cloth.ts` and the phone's `ui/line/` are the same model with the
same numbers.

- **The lip** is a string held at both ends. It sags in its middle, and further
  under something heavy: 2 GB pull it down a little more than 2 MB. It swings
  when something lands or leaves, and follows a finger that drags it.
- **A sheet** is a grid of points, moved by gravity, air and whatever holds
  them, and kept at their distances from each other. In the pocket it stands on
  its foot, below the lip, as stiff as paper. In the hand and in the air it is
  cloth. It is stepped 360 times a second whatever the screen does, so it moves
  the same at 30 and at 120 frames.
- **Leafing** moves the front one aside until the next is clear of it, and then
  that one comes forward. They never pass through each other.
- **Light** comes from the upper left. Each sheet throws a close, sharper
  shadow and a wide, soft one, and both move away from it as it lifts.
- **At rest nothing is drawn.** Once everything stands still, no frames are
  drawn at all.

What a thing is shows in its outline, never in an icon:

| Kind | Sheet |
| --- | --- |
| Picture | A print with a cream border, not wider or taller than leaves room for its neighbours |
| File | Upright, dyed, its ending across it |
| Words | Cream, the words as large as fit |
| Link | Ink, wide, the site's name large and the rest of the address small |
| Folder or album | A pocket with a stitched mouth, and up to three things from inside peeking out of it |
| Digit of a code | A narrow cream slip |

## The phone

```
+---------------------------+
| Desk PC          Silk   ◑ |   where to, and how it arrives
| Ready                     |
|                           |
|        _________          |
|       |         |         |
|   __  |  what   |  __     |   leaf sideways, flick up to throw
|  /  | | is next | |  \    |
| /   | |         | |   \   |
|~~~~~|_|_________|_|~~~~~~~|   the lip
|       IMG_2041.jpg        |
|          4.2 MB           |   the front of the pocket
|                           |
| Library  [ Fling ] Receive|
+---------------------------+
```

- **Leaf** sideways. The front one steps aside, the next comes forward.
- **Flick a print up** and it is gone through the top edge, at the speed and in
  the direction of the finger. The lip whips back, the others sway, the next one
  rises out of the pocket. A slow drag never sends anything by accident.
- **Tap** prints to pick several. They stand up out of the pocket with their
  numbers, however far it is leafed, and one flick throws them all, dealt one
  after the other. "Fling 5" says how many it is.
- **Pull the pocket down** for the computer's clipboard, or tap **Receive**.
  What was caught falls in from above and stands in front. It stays there, or a
  leaf further, for three days, until it is thrown or put down.
- **Hold Receive** and point: see "Grab" below.
- **It landed** is said where "Ready" was, under the computer's name, for a
  moment. No message pops up anywhere.
- **Refused.** It falls back into the pocket, and the front says why and what
  to do.
- **Long things** show how much is there in one thick bar with **Stop** under
  it. Leaving Fling does not stop them.

The flick of the phone itself throws what is in front, exactly as the flick of
a finger does. Every gesture has a word that does the same.

### The front

Computer and landing at the top open their pages. The lip goes up under the
header, swallows the prints, and what was asked for is printed on the front.
Closing, or dragging the lip down, lets the prints pop up again.

- **Computers**: who is there, each with its monitors drawn as they stand on the
  desk and a dot where things will land. Under them "Buttons only" and the theme.
- **Landing**: a monitor that plays what is pressed, the five, and one button
  that plays it for real on the computer.
- **Pairing, aiming, permission, what went wrong**: a heading, one or two lines
  and one button. No picture in the middle.

### The library

Library lets the lip down to the bottom and what is in the pocket out into a
grid: everything on the phone.

- **Recent, Photos, Files, Text.** Photos starts with the albums, Files with the
  folders. Both go as deep as they go.
- **An album or a folder is one thing** and can be taken whole, with or without
  looking inside. It arrives as a real folder with everything in it. Taking one
  photo out of it leaves that one behind and it stays one folder.
- **Hold and paint** over tiles to pick a run.
- **Done** brings the lip up again, and what was picked stands in the pocket.
- It asks for as little as it can. "Only selected photos" is a normal answer.
  Without access to files a whole folder can still be chosen in Android's own
  chooser.

### A newer Fling

It is news about Fling and not about anybody's things, so it waits for a moment
when nothing else is going on. The third line of the front, which otherwise
counts "3 of 40", says "Fling 0.3.0 is out" with stitches under it, and only
while nothing is in the hand, picked, caught or on its way. It opens a page with
one line, **Later** and **Download**. After "Later" it is quiet about that
version, and stands under the theme on the Computers page for whoever looks.

## The computer

### The window

Tray click, or a phone asks to pair: 340 x 420, no title bar.

- **What landed last stands in front**, up to eight older ones behind it. Its
  name and when it came are on the pocket, with **Open** and **Show in folder**.
  That is all there is.
- Drag sideways, scroll, use the arrow keys or click one that peeks out, and the
  pocket is leafed through. Pull the front one up and it is a file in your hand,
  for any window or folder.
- Something new falls past the header into the pocket while the window is open.
- The header has three words: the phone, the landing and three dots. Each lifts
  the lip and prints its page on the front. **Done** or Escape lets it down.
  - **Phones**: who is paired and here, **Forget** (asks once, in place), and
    the address for a phone that cannot find this computer.
  - **Landing**: a monitor that plays what is pressed, and the five as words.
    **Try it** plays it for real, with a sample.
  - **Options**: Yellow or Dark, the folder things land in, which Fling this is,
    Quit. On a Mac also what is still to be allowed.
- **Pairing**: the digits stand in the pocket, one to a slip. They go down when
  the phone has typed them, and its name comes up.
- **A newer Fling** is a card in ink that stands in front when the window opens,
  with **Download** and **Later**. What lands meanwhile falls in front of it. The
  window never opens by itself for this. After "Later" only Options has it.
- It goes away when something else is clicked, and opens on what landed.

### Asking for permission on a Mac

Screen Recording and Accessibility are lists in System Settings, and an app has
to get onto them. Fling opens the right list and puts a small pocket next to it
with its own icon in it. Dragging the icon onto the list is all there is to do,
which is what the rest of the app is about as well. The pocket follows the
window of System Settings, notices when it is allowed and says so.

### Landings

What a phone throws arrives on the desktop in one of five ways. The chosen one
is stored on the computer and can be changed on either device
(`pc/src/landings/`).

| | What happens | Without a picture of the screen |
| --- | --- | --- |
| **Silk** | It comes up from below as a sheet of heavy silk with the thing printed on it, blooms, turns and lays itself flat where it was aimed | The same |
| **Flock** | It arrives as a flock of a hundred thousand grains with its own colours, which turns once over the desk and settles into the thing | The same |
| **Glass** | It breaks through the screen from behind. The cracks grow the way plate glass breaks, the pieces fall, and the glass heals | A clear pane over the live desktop breaks: lines with a light and a dark side, see-through pieces with bright edges, a shaded hole |
| **Slam** | The windows are lying on a table. It slams down among them and they all jump | The windows stay put and the ground gives way: a dent, cracks and tipped plates around it, chips and dust, and the thing rocks until it lies flat |
| **Surface** | The desktop is a skin of liquid. Something swims up under it, the skin domes, breaks and drains off | The water is clear: rings, glints and a moving net of light over the live desktop, and a wet edge around the thing |

Rules for all of them:

- **It ends where it was aimed**, to the pixel, and from that moment the thing
  is a plain element: it can be read, clicked and dragged while the rest of the
  movement dies down.
- **The desktop is only borrowed.** Whatever a landing does to the windows is
  undone within two seconds and nothing really moves. Clicks go through to the
  real windows all the time.
- **A landing somebody chose looks like itself, always.** The last three are
  better with a picture of the screen, because then the windows themselves can
  break, jump and bend. Without one they are drawn over the live desktop with
  light and shade alone, and nothing on it moves. Every mark has a light side
  and a dark one, so it shows on a white window and on a black one. A picture
  that comes too late is for the next throw. Nothing changes over halfway.
- **A still, never a recording.** That picture is a single one, taken as the
  throw arrives or as the thing leaves, kept in the memory of the graphics card
  for as long as the landing runs and then dropped. It is never written to disk
  or sent anywhere. macOS asks for permission for it.
- **Several at once** share the stage. In a crowd each gets less work, and
  nothing waits for the one before.
- **How hard it was thrown** shows in the movement, not in decoration.
- What arrives stays for about five seconds, longer under the pointer, then
  leaves the way it came. A picture stays as its own window. Something dragged
  stays where it was put.
- With reduced motion the thing fades in where it was aimed.

### Grab

Pointing at something small from an arm's length away is the hardest thing Fling
asks of anybody. The hand does the rough part and both devices do the fine one.

- **It is a pointer and nothing else.** It begins in the middle of the main
  screen and goes as far as the phone turns, always at the same rate, so turning
  back brings it back. The thumb only holds and lets go.
- **It waits for the hand.** While the phone is still being lowered or turned the
  marker stays in the middle. Trembling is taken out at rest and not on the way,
  where it would be felt as lag.
- **Near is enough.** A link or a file within 22 points is taken for meant, and is
  held on to until the marker is clearly somewhere else.
- **Marker.** A yellow dot in a black ring, so it reads on a white page and in
  a dark editor. Near a small thing it shrinks and leans into it, but not all the
  way: it always answers the hand.
- **Frame.** A yellow frame between two dark hairlines around exactly what would
  be taken. It closes around the first thing and glides on to the next, and is
  there in a tenth of a second. Everything outside it is dimmed.
- **What is framed is what comes**, even if letting go jolted the phone.
- **Label.** A yellow strip on the frame: "Link: example.com", "Window: Notes",
  "File: report.pdf". Inside the frame's top edge when there is no room above.
- **Taken.** Every mark comes off the screen before the picture is made. Then
  the very pixels that were taken come off the screen as cloth and go down,
  toward the phone, where they drop into its pocket.

## Motion rules

- What the person threw, dragged or pulled is simulated and keeps its speed
  when something interrupts it. Words and buttons use an ease-out and stay under
  400ms.
- Input is never held back by an animation.
- **Every single frame has to be right.** Nothing pops in, nothing is there
  twice, nothing shows its old colour or an empty face first. What comes into
  sight is finished before it does.
- What is on the front of the pocket moves with the lip, to the pixel.
- Animation frames run only while something moves.
- Pressed controls scale to 0.97. Hover styles sit behind
  `(hover: hover) and (pointer: fine)`.
- With reduced motion (Windows "Animation effects" off, macOS "Reduce motion",
  or Android's animation scale at 0) everything is where it belongs at once.

## Without motion

"Buttons only", under the computers, turns the phone's own gestures off:
**Fling** throws, **Receive** offers the clipboard and the computer's windows as
a list, and touching the monitors takes the place of pointing. How much moves on
the screen is a separate matter and follows the system's setting.

A screen reader gets every print as an item at its place with its name, whether
it is picked, and what can be done with it.

## Words

Short, sentence case, no full stop after a label. A button names what it does
and keeps that name: what "Fling" throws has been flung, not sent or uploaded.

| Moment | What it says |
| --- | --- |
| Something in front | Its name, its kind and size, "3 of 40" |
| Several picked | "5 selected", "Fling 5", "Clear" |
| The computer | "Ready", "Asleep", "Looking", "Landed". Asleep, the button is "Try again" |
| On its way | "Sending", the bar, "Stop" |
| It came back | "Couldn't send", "Desk PC is asleep", "Try again" |
| Pocket pulled down | "Pull for clipboard", then "Release for clipboard" |
| Caught | "From Desk PC", with "Put down", "Open" or "Copy" or "Save", and "Share" |
| Holding Receive | What is under the marker, "Let go to take it." |
| Nothing there | "Nothing here yet", and the button is "Library" |
| Pairing, phone | "Enter the six digits on your computer." |
| Pairing, computer | "Type this on your phone" |
| Aiming, once at each of several computers | "Aim at Desk PC", "Point the top of your phone at the ring. Tap when you're lined up." |
| No access yet | "Allow photos", "Only selected photos" |
| An old Fling on the computer | "Get the new Fling on Desk PC to choose" |
| Window, nothing yet | "Nothing has landed yet", "Flick something up" |
| Asking a Mac | "Throw me onto that list" |
| A newer Fling | "Fling 0.3.0 is out", "You have 0.2.1.", "Later", "Download" |

Errors say what happened and what to do next. No exclamation marks.
