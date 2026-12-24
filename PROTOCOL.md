# Fling wire protocol, version 1

This file is the single definition of what the phone and the PC say to each
other. "The PC" is any computer running the desktop app, Windows or macOS. The PC app (`pc/src-tauri/src/protocol.rs`), the test client
(`testclient/fling-test.ts`) and the Android app (`android/.../net/Protocol.kt`)
all follow it. Change this file first, then the three implementations.

## 1. Transport

| Layer | Choice |
| --- | --- |
| Discovery | DNS-SD over mDNS, service type `_fling._tcp.local.` |
| Connection | WebSocket (RFC 6455), unencrypted: `ws://<pc-ip>:<port>/` |
| Default port | `47800`. If it is taken the PC binds a free port; mDNS always carries the real one |
| Addresses | IPv4. The PC listens on every IPv4 interface and announces only IPv4 addresses; a phone ignores any IPv6 address it is given |
| Control messages | Text frames. Each frame is one UTF-8 JSON object with a string `type` |
| File bytes | Binary frames. They belong to the blob that is currently open (section 6) |

The phone always opens the connection. One phone connection is one session.

A phone may have sessions with several computers at the same time, one
connection each. They know nothing of each other: carrying an item from one
computer to another is a `pull` or a `grab` in one session followed by a
`throw` in the other, with the phone holding the item in between. A computer
may likewise serve several phones.

The mDNS instance name is the PC's name followed by its id in brackets, for
example `ALEN-PC (9f2c41aa)`. It only has to be unique; a phone shows the
`name` from the TXT record:

| Key | Value |
| --- | --- |
| `v` | Protocol version, `1` |
| `id` | The PC's `server_id` (stable across restarts) |
| `name` | The PC's display name, for the phone's UI |

Rules that apply to every message:

- A receiver ignores JSON fields it does not know.
- A receiver ignores message types it does not know.
- A text frame is at most 2 MiB. A binary frame is at most 1 MiB; senders use
  256 KiB chunks.
- The phone sends a WebSocket ping at least every 15 seconds. The PC closes a
  connection that has been silent for 45 seconds.

### Security model

Fling is for a home network. Traffic is not encrypted. Pairing stops an
unknown device from throwing things at the PC, reading its clipboard or taking
pictures of its screen, and the token never crosses the network after pairing
(section 3 uses a proof instead). Someone who can capture the pairing exchange
itself can read the token.

A paired phone can see whatever is on the PC's screen (`grab`, section 4).
Pair only phones you would hand your unlocked PC to.

## 2. Coordinates and displays

Positions are in **desktop pixels**: on Windows, virtual-desktop coordinates
in physical pixels; on macOS, the desktop's points multiplied by the scale
factor of the sharpest display, so a Retina screen 1512 points wide is 3024
pixels wide, and so is a plain one of 1512 points beside it. The origin is the
top-left corner of the primary monitor, x grows to the right and y grows
downward. Monitors left of or above the primary one have negative coordinates.

The PC describes its monitors with a `displays` array, sorted left to right,
then top to bottom:

```json
[
  { "id": 0, "x": 0,    "y": 0, "width": 2560, "height": 1440, "scale": 1.0, "primary": true },
  { "id": 1, "x": 2560, "y": 0, "width": 2560, "height": 1440, "scale": 1.0, "primary": false }
]
```

`id` is the index in that order. `scale` is the display's scale factor. On a
Mac it is the same for all of them, 2.0 with a Retina screen. While
a Mac's display sleeps the array says what was there before, and it is empty
if Fling has seen none since it started. A `throw`, a `calibrate`, the first
`grab_aim` and a `set_landing` that asks to see it wake the display. The PC
looks at its monitors again at every `calibrate`, `throw`, `pull` and `grab`,
and sends `displays` if they have changed.
The phone uses the rectangles for calibration and sends every aim as a desktop
pixel position. The PC clamps an aim that falls outside every monitor to the
nearest monitor.

## 3. Handshake

The PC speaks first:

```json
{ "type": "hello", "protocol": 1, "server_id": "9f2c41aa", "server_name": "ALEN-PC",
  "nonce": "5b1e0c7a9d3f48e2a6c4b8d07f1e2a39" }
```

`nonce` is 32 random hex characters, new for each connection.

The phone answers with `auth` if it holds a token for this `server_id`, or
with `pair_request` if it does not. Until one of them succeeds the PC answers
anything else with `error` (`code: "unauthenticated"`) and closes.

If `protocol` differs, the side that notices sends
`{ "type": "error", "code": "protocol" }` and closes.

### 3.1 Returning phone: `auth`

```json
{ "type": "auth", "protocol": 1, "device_id": "c0ffee1234abcd", "proof": "<64 hex chars>" }
```

`proof` is `HMAC-SHA256(key, message)` written as lowercase hex, where

- `key` is the token string's ASCII bytes (the 64 hex characters as text), and
- `message` is the `nonce` string's ASCII bytes.

Success:

```json
{ "type": "auth_ok", "displays": [ ... ], "features": ["folder", "landing"], "landing": "silk" }
```

`features` lists what this PC understands beyond the first version of this
protocol. A phone does not send a message that belongs to a feature the PC did
not list; a missing `features` means none.

| Feature | Means |
| --- | --- |
| `folder` | It takes whole folders (section 4, "A folder") |
| `landing` | Things can arrive in more than one way, and `landing` is the way they do now (section 4, `set_landing`) |

Failure, after which the connection stays open so the phone can pair again:

```json
{ "type": "auth_failed", "reason": "unknown_device" }
```

`reason` is `unknown_device` (the PC has no token for that `device_id`, for
example after "Forget") or `bad_proof`. The PC closes the connection after
three failed `auth` messages.

### 3.2 New phone: pairing

```json
{ "type": "pair_request", "protocol": 1, "device_id": "c0ffee1234abcd", "device_name": "Galaxy Z Fold7" }
```

`device_id` is a random string the phone creates once and keeps.

The PC creates a 6-digit code, shows it on screen and replies:

```json
{ "type": "pair_pending", "expires_in": 120 }
```

The person types the code on the phone:

```json
{ "type": "pair_confirm", "code": "483920" }
```

Correct code:

```json
{ "type": "pair_ok", "token": "<64 hex chars>", "displays": [ ... ],
  "features": ["folder", "landing"], "landing": "silk" }
```

The session is now authenticated. The phone stores the token under
`server_id`; the PC stores it under `device_id`.

Wrong code or dead request:

```json
{ "type": "pair_failed", "reason": "wrong_code", "attempts_left": 3 }
```

| `reason` | Meaning | Connection |
| --- | --- | --- |
| `wrong_code` | Code did not match. `attempts_left` is how many tries remain (5 in total) | Stays open |
| `too_many_attempts` | Fifth wrong code, which destroys the code. Or the eleventh `pair_request` from one address within a minute | PC closes |
| `expired` | 120 seconds passed | PC closes |
| `cancelled` | The person dismissed the code on the PC | PC closes |
| `io` | The code was right, and the PC could not save the pairing | PC closes |

Only one pairing request is active on the PC at a time. A second one replaces
the first, whose phone gets `pair_failed` with `cancelled`.

## 4. Phone to PC, after authentication

### `aim`

Sent about 30 times a second while an item is held and the phone is
calibrated. The PC draws a small marker at that position.

```json
{ "type": "aim", "x": 3410.5, "y": 688.0 }
```

`{ "type": "aim_off" }` removes the marker. The PC also removes it after one
second without an `aim`.

### `calibrate`

Shows a target at the centre of one display so the person knows where to
point. `display` is a display `id`, or `null` to remove the target.

```json
{ "type": "calibrate", "display": 1 }
```

### `throw`

```json
{ "type": "throw", "id": "t7", "aim": { "x": 3410.5, "y": 688.0 }, "speed": 0.62,
  "item": { "kind": "url", "url": "https://example.com/" } }
```

| Field | Meaning |
| --- | --- |
| `id` | Chosen by the phone, unique within the connection |
| `aim` | Where it should land, in desktop pixels. `null` means the phone is not calibrated; the PC uses the centre of the primary display |
| `speed` | How hard the flick was, `0.0` (just over the threshold) to `1.0`. The PC only uses it to pace the animation |
| `item` | One of the five shapes below |

| `kind` | Fields | Bytes follow | What the PC does on landing |
| --- | --- | --- | --- |
| `text` | `text` | no | Puts it on the PC clipboard, shows a toast |
| `url` | `url` (http or https) | no | Opens it in the default browser |
| `image` | `name`, `mime`, `size`, `thumb`? | yes | Saves to `Downloads/Fling`, opens a preview window at the landing spot |
| `file` | `name`, `mime`, `size`, `thumb`? | yes | Saves to `Downloads/Fling`, shows a toast at the landing spot |
| `folder` | `name`, `count`, `size`, `peek`? | yes, file by file | Saves the folder with everything in it to `Downloads/Fling`, shows a toast at the landing spot |

`size` is the exact byte count. `name` is a file name with no path; the PC
strips anything unsafe and adds ` (2)`, ` (3)` when the name is taken.

`image` and `file` may also carry `thumb`: a small JPEG of the picture (or of
a frame of the video) as a `data:image/jpeg;base64,` address, at most 320
pixels on its longer side and 64 KB long. The PC shows it on the card while
the real bytes are still on their way, and never saves it. The PC ignores one
that is longer or of another type, so the throw works the same without it.

For `image` and `file` the phone then sends the bytes as binary frames, in
order, and finishes with:

```json
{ "type": "throw_end", "id": "t7", "sha256": "<64 hex chars>" }
```

`sha256` is over all the bytes of the blob. To give up part-way the phone
sends `{ "type": "throw_cancel", "id": "t7" }` and the PC deletes the partial
file.

The phone may throw several items one after another. It must not start a
second `image`, `file` or `folder` before the first one's `throw_end`.

#### A folder

Only for a PC that lists the `folder` feature. A folder on the phone and an
album of photos are the same thing here: a name and the files in it.

```json
{ "type": "throw", "id": "t8", "aim": null, "speed": 0.7,
  "item": { "kind": "folder", "name": "Lisbon", "count": 214, "size": 1812390213,
            "peek": ["data:image/jpeg;base64,...", "..."] } }
```

`count` is how many files the phone means to send and `size` is their bytes
together. The PC shows them and measures progress by them; it does not hold
the phone to them. `peek` is up to three small pictures of what is inside,
under the same rules as `thumb`, for the card. `name` is one folder name.

Then, for each file, the phone sends

```json
{ "type": "folder_file", "id": "t8", "path": "Day 2/IMG_2041.jpg", "size": 3120443 }
```

its bytes as binary frames, and

```json
{ "type": "folder_file_end", "id": "t8", "sha256": "<64 hex chars>" }
```

`path` is relative to the folder and uses `/`. It has at most 32 parts and
1024 characters. The PC makes every part a safe name and refuses the throw with
`bad_request` when a part is empty, `.` or `..`. When all files are sent:

```json
{ "type": "throw_end", "id": "t8", "files": 213 }
```

`files` is how many the phone did send. It can be lower than `count`: a file
that disappeared or cannot be read is left out, before its `folder_file` or
not at all. The PC compares `files` with what it received, and refuses a folder
that ends without it.

The PC writes into a hidden folder and only gives it its place and its name
at the end, so a folder in `Downloads/Fling` is always whole. A wrong hash, size
or `files` fails the whole folder, and so does `throw_cancel`; nothing is left
behind. There is one `landed` and one `throw_result` for the folder, with
`action` `saved`, the folder's `path` and no `sha256`.

### `set_landing`

Only for a PC that lists the `landing` feature. How a throw arrives on the
PC's screen is a setting of the PC, and a phone may change it:

```json
{ "type": "set_landing", "landing": "flock" }
```

`landing` is `silk`, `flock`, `glass`, `slam` or `surface`. The PC stores it
and tells every connected phone, this one too, with `landing` (section 5). It
ignores a value it does not know.

With `"try": true` the PC also plays that landing once, with a sample that is
not saved, copied or opened. `aim` and `speed` then mean the same as in
`throw` and may be left out. Nothing is sent back for it.

```json
{ "type": "set_landing", "landing": "flock", "try": true, "aim": null, "speed": 0.6 }
```

### `pull`

Asks for the PC clipboard, or for the text selected on the PC (section 5,
`clip`, says which). `aim` is optional and only places the PC's lift-off
animation.

```json
{ "type": "pull", "id": "p3", "aim": { "x": 1280.0, "y": 720.0 } }
```

### `grab_aim`, `grab_off`, `grab`

A grab takes something off the PC's screen without it being copied first. It
has three steps: the phone shows where it is aiming, the PC shows what that
would take, the phone takes it.

While the phone's Grab button is held it sends, 30 to 60 times a second:

```json
{ "type": "grab_aim", "x": 812.0, "y": 440.5, "box": null }
```

The PC draws a marker at `x`, `y` and an outline around what a grab there
would take. Every time that changes it tells the phone (`grab_target`,
section 5). The PC looks under the marker about 16 times a second, not on
every message.

A hand in the air cannot rest on a line of text, so the PC is generous. When
the marker has slowed down, a link or a file up to 22 points away counts as
being under it, the nearest one if there are several, and what is outlined is
kept until the marker is clearly somewhere else. While the marker is swept
across the screen only windows are outlined.

`box` is `null` while the phone points at one thing. When the person draws a
box instead it is a rectangle in desktop pixels, and the PC draws that
rectangle and nothing else:

```json
{ "type": "grab_aim", "x": 1340.0, "y": 660.0,
  "box": { "x": 700.0, "y": 300.0, "width": 640.0, "height": 360.0 } }
```

`width` and `height` may be negative (a box drawn up or to the left). A box
under 12 pixels on either side is treated as no box.

`{ "type": "grab_off" }` removes the marks without taking anything. The PC
also removes them after one second without a `grab_aim`.

Letting go takes it:

```json
{ "type": "grab", "id": "g4", "aim": { "x": 812.0, "y": 440.5 }, "box": null }
```

`id` must start with `g`, so the phone can tell the answer from a pull's. The
PC answers exactly as it answers `pull`: `clip`, each blob, `clip_end`
(section 5). A `grab` does not need a `grab_aim` before it; the PC then looks
under `aim` once. What was outlined within the last 0.7 seconds is taken in
preference to what is under `aim` at that instant, as long as `aim` is still
on it or near it, because letting go of a button moves the phone. A
missing `aim` means the centre of the primary display.

## 5. PC to phone, after authentication

### `landed`

The item's card has touched down on the PC screen. It carries no result; the
phone uses it to time a haptic tap.

```json
{ "type": "landed", "id": "t7" }
```

### `throw_result`

The final word on a throw. Sent once per `throw`.

```json
{ "type": "throw_result", "id": "t7", "ok": true, "action": "saved",
  "path": "C:\\Users\\alen\\Downloads\\Fling\\report.pdf", "sha256": "<64 hex chars>" }
```

`action` is `copied` (text), `opened` (url), `previewed` (image) or `saved`
(file, folder). `path` and `sha256` are present for `image` and `file`; `sha256` is
what the PC computed from the bytes it wrote.

```json
{ "type": "throw_result", "id": "t7", "ok": false, "error": "hash_mismatch", "message": "..." }
```

| `error` | Meaning |
| --- | --- |
| `bad_request` | Missing or invalid fields, or a URL that is not http or https |
| `busy` | A blob was already open on this connection |
| `hash_mismatch` | `sha256` in `throw_end` did not match the bytes received |
| `size_mismatch` | More or fewer bytes than `size` arrived |
| `io` | The PC could not write the file |
| `no_display` | The PC has no monitor for it to land on, and a Mac's could not be woken |
| `cancelled` | The phone sent `throw_cancel`, or disconnected mid-transfer |

### `grab_target`

Sent while the phone holds its Grab button, each time what a grab would take
changes. `label` is a few words for the person and may be empty.

```json
{ "type": "grab_target", "kind": "link", "label": "example.com" }
```

| `kind` | What is outlined | What `grab` then sends |
| --- | --- | --- |
| `link` | A link in a browser or a document | One `url` |
| `file` | A file in an Explorer window or on the desktop | That file (`image` when it is a picture). A folder, or an item that is not a file on disk, sends a screenshot of the window instead |
| `image` | A picture inside an app, at least 64 pixels on each side | A screenshot of just the picture |
| `window` | Nothing more specific than the window itself | A screenshot of the window as it shows on screen |
| `screen` | No window: bare desktop | A screenshot of that monitor |
| `region` | The box the phone is drawing | A screenshot of the box |

Screenshots are one `image` item named `screenshot.png`, in physical pixels,
without Fling's own marker or outline in them. A link wins over a picture it
is wrapped around. The PC learns what is under the marker from Windows UI
Automation, so an app that does not describe its contents only ever offers
`window`.

A Mac asks the same things of macOS's Accessibility interface. It offers
`link`, `image`, `window` and `screen`, never `file` (a file in Finder gives
the Finder window), and without the Accessibility permission only `window`
and `screen`.

### `clip`

The answer to `pull` and to `grab`. `items` is empty when there is nothing
Fling can send: an empty clipboard, a box that lies off every monitor, an
app or a disk that did not answer in time, or a screen that gave no picture.

```json
{ "type": "clip", "id": "p3", "items": [ { "kind": "text", "text": "hello" } ] }
```

```json
{ "type": "clip", "id": "p3", "items": [
    { "kind": "file", "name": "a.pdf",  "mime": "application/pdf", "size": 48213 },
    { "kind": "file", "name": "b.jpeg", "mime": "image/jpeg",      "size": 990112 } ] }
```

The item shapes are the same as in `throw`.

A `pull` brings the clipboard when its content has changed since this PC last
answered a pull. When it has not, the phone already has it, so the PC sends
the text selected in the app that has the keyboard, if any, as one `text` or
`url` item. With nothing selected it sends the clipboard again. This is what
makes "select, then pull" work without copying. The selection is read through
UI Automation; nothing is typed into the app.

What the PC sends for each clipboard content:

| Clipboard holds | `items` |
| --- | --- |
| Copied files | One `file` per file (`image` when the mime type starts with `image/`). Folders are skipped |
| Text that is a single http(s) URL | One `url` |
| Any other text | One `text` |
| A bitmap | One `image`, named `clipboard.png`, encoded as PNG |

When the clipboard holds several of these at once, copied files win, then
text, then a bitmap. Text beats a bitmap because apps like Excel put a picture
of the cells next to their text, while a screenshot or "Copy image" in a
browser puts no plain text at all.

After `clip`, for each `image` or `file` item in order, the PC sends its bytes
as binary frames and then:

```json
{ "type": "clip_item_end", "id": "p3", "index": 0, "sha256": "<64 hex chars>" }
```

When everything is sent:

```json
{ "type": "clip_end", "id": "p3" }
```

A `clip` with only `text` or `url` items is still followed by `clip_end`.

### `displays`

Sent when the monitor layout changes while a phone is connected. Same array
as in `auth_ok`. The phone should ask for a new calibration.

```json
{ "type": "displays", "displays": [ ... ] }
```

### `landing`

Sent to every phone when the PC's landing changes, whoever changed it.

```json
{ "type": "landing", "landing": "flock" }
```

### `error`

```json
{ "type": "error", "code": "unauthenticated", "message": "pair or authenticate first" }
```

`code` is `unauthenticated`, `protocol`, `bad_json` or `too_large`. After
`unauthenticated` and `protocol` the PC closes the connection.

## 6. Blobs

A blob is the byte content of one `image` or `file` item, or of one file in a
folder. Rules for both directions:

- At most one blob is open per direction on a connection. Binary frames always
  belong to the open blob of the side that sent them.
- Frames arrive in order and are appended. There is no per-frame header.
- JSON messages may be mixed in between binary frames (for example `aim`).
- The blob closes with `throw_end` or `folder_file_end` (phone to PC) or
  `clip_item_end` (PC to phone). A blob of size 0 has no binary frames.
- The receiver hashes what it wrote and compares it with the sender's `sha256`.

## 7. A full session

```
phone                                   PC
  |  ---- TCP + WebSocket upgrade ---->  |
  |  <--- hello {nonce} ---------------  |
  |  ---- pair_request --------------->  |   shows 483920
  |  <--- pair_pending ----------------  |
  |  ---- pair_confirm {483920} ------>  |
  |  <--- pair_ok {token, displays} ---  |
  |  ---- calibrate {display:0} ------>  |   target on the left monitor
  |  ---- calibrate {display:1} ------>  |   target on the right monitor
  |  ---- calibrate {display:null} --->  |
  |  ---- aim {x,y} (30 per second) -->  |   marker follows
  |  ---- throw {id:t1, file, 3 MB} -->  |   card flies in
  |  ---- [binary] x 12 -------------->  |
  |  <--- landed {t1} -----------------  |   card touches down
  |  ---- throw_end {t1, sha256} ----->  |
  |  <--- throw_result {t1, saved} ----  |
  |  ---- pull {id:p1} --------------->  |
  |  <--- clip {p1, [image 48 kB]} ----  |
  |  <--- [binary] --------------------  |
  |  <--- clip_item_end {p1, 0} -------  |
  |  <--- clip_end {p1} ---------------  |
  |  ---- grab_aim {x,y} (60 per s) -->  |   marker, and an outline round a link
  |  <--- grab_target {link} ----------  |
  |  ---- grab {id:g2, aim} ---------->  |
  |  <--- clip {g2, [url]} ------------  |
  |  <--- clip_end {g2} ---------------  |
```
