// A pretend computer for testing the phone app.
//
// The phone can be linked with several computers at once. To try that with
// only one real computer in the room, run this next to the real Fling: it
// speaks enough of PROTOCOL.md for a phone to pair with it, aim at it,
// throw at it and pull from it. Everything it receives is printed; nothing
// is saved, opened or copied.
//
//   node fake-computer.ts [--name "Fake Mac"] [--port 47810] [--code 246810]
//                         [--size 3024x1964]
//
// It does not announce itself on the network, so on the phone use
// "Add a computer" and type this PC's address with the port, for example
// 192.168.1.24:47810 (from the Android emulator: 10.0.2.2:47810).

import { createHash, randomBytes } from "node:crypto";
import { createServer } from "node:http";
import type { Duplex } from "node:stream";

function option(name: string, fallback: string): string {
  const at = process.argv.indexOf(`--${name}`);
  return at >= 0 && process.argv[at + 1] ? process.argv[at + 1] : fallback;
}

const NAME = option("name", "Fake Mac");
const PORT = Number(option("port", "47810"));
const CODE = option("code", "246810");
const [WIDTH, HEIGHT] = option("size", "3024x1964").split("x").map(Number);
// Made from the name, so the same pretend computer keeps its id (and the
// phone its calibration) from one run to the next.
const SERVER_ID = createHash("sha256").update(NAME).digest("hex").slice(0, 8);
const DISPLAYS = [{ id: 0, x: 0, y: 0, width: WIDTH, height: HEIGHT, scale: 2.0, primary: true }];

const say = (text: string) => console.log(`[${NAME}] ${text}`);

/** One WebSocket frame, unmasked, as a server sends it. */
function frame(opcode: number, payload: Buffer): Buffer {
  const n = payload.length;
  let head: Buffer;
  if (n < 126) {
    head = Buffer.from([0x80 | opcode, n]);
  } else if (n < 65536) {
    head = Buffer.alloc(4);
    head[0] = 0x80 | opcode;
    head[1] = 126;
    head.writeUInt16BE(n, 2);
  } else {
    head = Buffer.alloc(10);
    head[0] = 0x80 | opcode;
    head[1] = 127;
    head.writeBigUInt64BE(BigInt(n), 2);
  }
  return Buffer.concat([head, payload]);
}

function serve(socket: Duplex) {
  let authed = false;
  let pending = Buffer.alloc(0);
  let blobBytes = 0;
  let aims = 0;
  let lastAim = "";

  const send = (msg: object) => socket.write(frame(1, Buffer.from(JSON.stringify(msg))));

  send({ type: "hello", protocol: 1, server_id: SERVER_ID, server_name: NAME, nonce: randomBytes(16).toString("hex") });

  function onText(text: string) {
    let msg: any;
    try {
      msg = JSON.parse(text);
    } catch {
      return;
    }
    switch (msg.type) {
      case "auth":
        // A pretend computer lets anyone back in.
        authed = true;
        send({ type: "auth_ok", displays: DISPLAYS });
        say(`a phone came back (${msg.device_id})`);
        break;
      case "pair_request":
        say(`${msg.device_name} asks to pair. The code is ${CODE}.`);
        send({ type: "pair_pending", expires_in: 120 });
        break;
      case "pair_confirm":
        if (msg.code === CODE) {
          authed = true;
          send({ type: "pair_ok", token: randomBytes(32).toString("hex"), displays: DISPLAYS });
          say("paired");
        } else {
          send({ type: "pair_failed", reason: "wrong_code", attempts_left: 4 });
        }
        break;
      case "aim":
      case "grab_aim": {
        // Thirty of these arrive every second: print one in thirty.
        lastAim = `${msg.type} at ${Math.round(msg.x)},${Math.round(msg.y)}`;
        if (aims++ % 30 === 0) say(lastAim);
        break;
      }
      case "aim_off":
      case "grab_off":
        say(msg.type);
        aims = 0;
        break;
      case "calibrate":
        say(msg.display === null ? "calibration target removed" : `calibration target on display ${msg.display}`);
        break;
      case "throw": {
        if (!authed) return;
        const item = msg.item ?? {};
        const what = item.kind === "text" ? JSON.stringify(item.text) : item.kind === "url" ? item.url : `${item.name} (${item.size} bytes)`;
        const where = msg.aim ? `${Math.round(msg.aim.x)},${Math.round(msg.aim.y)}` : "the middle";
        say(`THROWN ${item.kind}: ${what}, landing at ${where}`);
        if (item.kind === "text" || item.kind === "url") {
          send({ type: "landed", id: msg.id });
          send({ type: "throw_result", id: msg.id, ok: true, action: item.kind === "text" ? "copied" : "opened" });
        } else {
          blobBytes = 0;
          send({ type: "landed", id: msg.id });
        }
        break;
      }
      case "throw_end":
        say(`the file is complete: ${blobBytes} bytes`);
        send({ type: "throw_result", id: msg.id, ok: true, action: "saved", path: "(nowhere)", sha256: msg.sha256 });
        break;
      case "pull": {
        if (!authed) return;
        const text = `From ${NAME}'s clipboard at ${new Date().toLocaleTimeString()}`;
        say(`PULLED: sending ${JSON.stringify(text)}`);
        send({ type: "clip", id: msg.id, items: [{ kind: "text", text }] });
        send({ type: "clip_end", id: msg.id });
        break;
      }
      case "grab": {
        if (!authed) return;
        say("GRABBED: sending some text");
        send({ type: "clip", id: msg.id, items: [{ kind: "text", text: `Grabbed from ${NAME}'s screen` }] });
        send({ type: "clip_end", id: msg.id });
        break;
      }
    }
  }

  socket.on("data", (chunk: Buffer) => {
    pending = Buffer.concat([pending, chunk]);
    // Take whole frames off the front for as long as there are any.
    while (pending.length >= 2) {
      const opcode = pending[0] & 0x0f;
      const masked = (pending[1] & 0x80) !== 0;
      let length = pending[1] & 0x7f;
      let at = 2;
      if (length === 126) {
        if (pending.length < 4) return;
        length = pending.readUInt16BE(2);
        at = 4;
      } else if (length === 127) {
        if (pending.length < 10) return;
        length = Number(pending.readBigUInt64BE(2));
        at = 10;
      }
      const maskAt = at;
      if (masked) at += 4;
      if (pending.length < at + length) return;
      const payload = Buffer.from(pending.subarray(at, at + length));
      if (masked) for (let i = 0; i < length; i++) payload[i] ^= pending[maskAt + (i % 4)];
      pending = pending.subarray(at + length);

      if (opcode === 1) onText(payload.toString("utf8"));
      else if (opcode === 2 || opcode === 0) blobBytes += length;
      else if (opcode === 9) socket.write(frame(10, payload)); // ping: answer with pong
      else if (opcode === 8) {
        socket.end(frame(8, Buffer.alloc(0)));
        return;
      }
    }
  });
  socket.on("close", () => say("the phone left"));
  socket.on("error", () => {});
}

const server = createServer((_, res) => res.writeHead(426).end("This is a WebSocket."));
server.on("upgrade", (req, socket) => {
  const key = req.headers["sec-websocket-key"];
  if (typeof key !== "string") return socket.destroy();
  const accept = createHash("sha1").update(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest("base64");
  socket.write(
    "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
      `Sec-WebSocket-Accept: ${accept}\r\n\r\n`,
  );
  say("a phone connected");
  serve(socket);
});
server.listen(PORT, "0.0.0.0", () => say(`pretending on port ${PORT}, id ${SERVER_ID}, pairing code ${CODE}, screen ${WIDTH}x${HEIGHT}`));
