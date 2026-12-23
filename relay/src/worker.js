// Holla Back Yo! relay: lets phones ring each other when they're out of Bluetooth range.
//
// Endpoints (all JSON):
//   GET  /                 -> "running" text, for checking it's up
//   GET  /v1/connect?id=   -> WebSocket a phone keeps open to receive ring requests.
//                             Header X-Device-Secret: <the phone's secret>
//   POST /v1/presence      {id, secret, lat, lon, nick, open, locked, visible}
//   POST /v1/nearby        {id, secret} -> phones near where *this* phone last reported
//   POST /v1/ring          {id, secret, to, mode: "pin"|"open", pin}
//   POST /v1/fetch         {id, secret, reqId}          -> the woken phone collects the request
//   POST /v1/reply         {id, secret, reqId, result}  -> and answers it
//   POST /v1/trust         {id, secret, nick, trusted: [ids], pausedUntil} -> phones allowed to ring me
//                             from anywhere; pausedUntil: 0 = on, -1 = paused until turned back on,
//                             otherwise paused until that unix time
//   POST /v1/trusted-by    {id, secret}                  -> phones that let me ring them from anywhere
//   POST /v1/pause         {id, secret, pausedUntil}     -> pause rings from anywhere (unix time, 0 = on)
//
// Friends (people anywhere, added by friend code):
//   POST /v1/me            {id, secret, nick}            -> {code}: this phone's friend code
//   POST /v1/friends       {id, secret}                  -> code, friends, incoming and outgoing requests
//   POST /v1/friend-request {id, secret, code}           -> ask the phone with that code to be friends
//   POST /v1/friend-respond {id, secret, from, accept, mutual, ring}
//                             accept: let them message me; ring: also let them ring me loudly;
//                             mutual: also let me message them (they agreed by sending the request)
//   POST /v1/friend-set    {id, secret, friend, ring, msg} -> what this friend may do to my phone
//   POST /v1/friend-remove {id, secret, friend}          -> unfriend, both directions
//   POST /v1/friend-cancel {id, secret, to}              -> withdraw a request I sent
//   POST /v1/send          {id, secret, to, style, text} -> style: ring | full | fullvibe | notify
//   POST /v1/messages      {id, secret}                  -> messages waiting for me (kept 24 h)
//   POST /v1/messages-ack  {id, secret, ids}             -> I've shown these, drop them
//
// Who may contact whom lives in one table, `trust` (owner = the phone being contacted,
// trusted = the sender, with can_ring / can_msg). Only the owner grants permissions.
//
// Trusted people: a phone's owner picks phones that may ring it with no PIN and no distance
// limit (mode "trusted"). The relay only passes such a ring along if the target listed the
// sender, and the target checks its own list again before ringing. While the owner has paused
// rings from anywhere (say, in a meeting) the relay answers PAUSED without waking the phone.
//
// Waking phones ("wake on LAN" style): when FCM_SERVICE_ACCOUNT is set, the relay sends a
// Firebase high-priority push that only says "request <reqId> is waiting". The phone wakes,
// fetches the request (PIN included) from here over HTTPS, checks it and replies. Google never
// sees the PIN. Phones without a push token fall back to the WebSocket, if one is open.
//
// The PIN is never stored here. The target phone checks the PIN, keeps its own 5-try lockout,
// and answers. The relay only adds rate limits and checks that both phones are near each other.
//
// Device: one SQLite-backed Durable Object per phone (identity, push token, optional WebSocket).
// Directory: one Durable Object holding coarse locations (rounded to ~110 m) and rate limits.
//
// Fake locations: the relay can't verify where a phone is, so it limits what a fake one gets.
// A phone must be an hour old before it can list or ring strangers, its stored position only
// moves every 10 minutes and at a believable speed, and strangers only see "within 2 km" in
// name order (friends who can message or ring you still see how close you are).

import { DurableObject } from "cloudflare:workers";

const ID_RE = /^[0-9a-f]{32}$/;
const SECRET_RE = /^[0-9a-f]{32,128}$/;
const PIN_RE = /^[0-9]{4,8}$/;
const REQ_RE = /^[0-9a-f]{24}$/;
const NEARBY_RADIUS_M = 2000;
// Phones report rarely to save battery, and a lost phone usually isn't moving, so a
// location stays good for 3 days.
const PRESENCE_FRESH_SEC = 3 * 86400;
const PRESENCE_KEEP_SEC = 14 * 86400;
const RING_TIMEOUT_MS = 20000;
const GOOGLE_TOKEN_AUD = "https://oauth2.googleapis.com/token";
const MAX_NEARBY = 50;
const MSG_MAX = 280;
const MSG_KEEP_SEC = 86400;
const INBOX_MAX = 50;
const STYLES = ["ring", "full", "fullvibe", "notify"];
const CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"; // no 0/O, 1/I/L
const REQUEST_KEEP_SEC = 30 * 86400;
// Location-spoofing limits. The relay can't check where a phone really is, so it makes faking
// a location slow and unrewarding: a new phone waits before it can see or ring strangers, a
// phone's position may only move every few minutes and at a believable speed, and strangers
// only learn that a phone is "within 2 km", never how close.
const NEW_PHONE_WAIT_SEC = 3600;
const LOC_MOVE_MIN_SEC = 600;
const LOC_MAX_SPEED_MPS = 84; // ~300 km/h
const LOC_SAME_SPOT_M = 150;
const REG_PER_IP_PER_HOUR = 5;
const STRANGER_DISTANCE = "within 2 km";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";
    const ip = request.headers.get("CF-Connecting-IP") || "local";
    try {
      if (path === "/") return text("Holla Back Yo! relay is running.\n");
      if (path === "/v1/health") return json({ healthy: true });
      if (path === "/v1/connect") return await connect(request, env, url, ip);
      if (request.method !== "POST") return json({ error: "not found" }, 404);

      const body = await readJson(request);
      if (!body) return json({ error: "bad request" }, 400);
      if (path === "/v1/presence") return await presence(body, env, ip);
      if (path === "/v1/nearby") return await nearby(body, env, ip);
      if (path === "/v1/ring") return await ring(body, env, ip);
      if (path === "/v1/fetch") return await fetchRequest(body, env, ip);
      if (path === "/v1/reply") return await reply(body, env, ip);
      if (path === "/v1/trust") return await trust(body, env, ip);
      if (path === "/v1/trusted-by") return await trustedBy(body, env, ip);
      const handler = ROUTES[path];
      if (handler) return await handler(body, env, ip);
      return json({ error: "not found" }, 404);
    } catch (e) {
      console.error(e);
      return json({ error: "server error" }, 500);
    }
  },
};

// --- endpoints ---------------------------------------------------------------

async function connect(request, env, url, ip) {
  if (request.headers.get("Upgrade") !== "websocket") return json({ error: "expected websocket" }, 426);
  const id = url.searchParams.get("id") || "";
  const secret = request.headers.get("X-Device-Secret") || "";
  if (!(await dir(env).hit(`conn:ip:${ip}`, 60, 600))) return json({ error: "rate limited" }, 429);
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  return device(env, id).fetch(request);
}

async function presence(b, env, ip) {
  const { id, secret } = b;
  // Location is optional: a phone that can't get a fix still refreshes its flags and push token.
  const hasLoc = b.lat !== undefined && b.lat !== null && b.lon !== undefined && b.lon !== null;
  const lat = Number(b.lat);
  const lon = Number(b.lon);
  if (hasLoc && (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180)) {
    return json({ error: "bad location" }, 400);
  }
  const fcm = typeof b.fcm === "string" ? b.fcm : null;
  if (fcm !== null && (fcm.length > 4096 || /[^A-Za-z0-9_:\-.]/.test(fcm))) return json({ error: "bad token" }, 400);
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  const d = dir(env);
  if (!(await d.hit(`pres:${id}`, 10, 60))) return json({ error: "rate limited" }, 429);
  if (fcm !== null) await device(env, id).setToken(fcm);
  await d.upsert({
    id,
    nick: cleanNick(b.nick),
    open: b.open === true,
    locked: b.locked === true,
    visible: b.visible !== false,
    lat: hasLoc ? lat : null,
    lon: hasLoc ? lon : null,
  });
  return json({ ok: true, push: !!env.FCM_SERVICE_ACCOUNT });
}

async function nearby(b, env, ip) {
  const { id, secret } = b;
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  const d = dir(env);
  if (!(await d.hit(`near:${id}`, 30, 60))) return json({ error: "rate limited" }, 429);
  return json(await d.nearbyFor(id));
}

async function ring(b, env, ip) {
  const { id, secret, to, mode } = b;
  const pin = typeof b.pin === "string" ? b.pin : "";
  if (!ID_RE.test(to || "") || to === id) return json({ result: "BAD" }, 400);
  if (mode !== "pin" && mode !== "open" && mode !== "trusted") return json({ result: "BAD" }, 400);
  if (mode === "pin" && !PIN_RE.test(pin)) return json({ result: "BAD" }, 400);
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);

  const d = dir(env);
  const allowed =
    (await d.hit(`ring:ip:${ip}`, 30, 600)) &&
    (await d.hit(`ring:from:${id}`, 20, 600)) &&
    (await d.hit(`ring:to:${to}`, 12, 60));
  if (!allowed) return json({ result: "LIMIT" });

  const check = await d.ringCheck(id, to, mode);
  if (!check.ok) return json({ result: check.result });

  const r = await device(env, to).ring({
    from: id,
    fromNick: check.nick || (mode === "trusted" ? "Someone you trust" : "Someone nearby"),
    mode,
    pin: mode === "pin" ? pin : "",
  });
  return json(r);
}

async function fetchRequest(b, env, ip) {
  const { id, secret, reqId } = b;
  if (!REQ_RE.test(reqId || "")) return json({ error: "bad request" }, 400);
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  const r = await device(env, id).fetchRequest(reqId);
  if (!r) return json({ error: "gone" }, 404);
  return json(r);
}

async function reply(b, env, ip) {
  const { id, secret, reqId } = b;
  if (!REQ_RE.test(reqId || "")) return json({ error: "bad request" }, 400);
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  const ok = await device(env, id).reply(reqId, String(b.result || "BAD").slice(0, 40));
  return json({ ok });
}

async function trust(b, env, ip) {
  const { id, secret } = b;
  const list = Array.isArray(b.trusted) ? b.trusted : null;
  if (!list || list.length > 20 || !list.every((t) => typeof t === "string" && ID_RE.test(t) && t !== id)) {
    return json({ error: "bad request" }, 400);
  }
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  const d = dir(env);
  const pausedUntil = b.pausedUntil === undefined ? 0 : b.pausedUntil;
  if (!Number.isInteger(pausedUntil) || pausedUntil < -1) return json({ error: "bad request" }, 400);
  if (!(await d.hit(`trust:${id}`, 10, 60))) return json({ error: "rate limited" }, 429);
  await d.setTrust(id, cleanNick(b.nick), [...new Set(list)], pausedUntil);
  return json({ ok: true });
}

async function trustedBy(b, env, ip) {
  const { id, secret } = b;
  if (!(await verify(env, id, secret, ip))) return json({ error: "unauthorized" }, 401);
  const d = dir(env);
  if (!(await d.hit(`tby:${id}`, 30, 60))) return json({ error: "rate limited" }, 429);
  return json({ phones: await d.trustedBy(id) });
}

// --- friends & messages -------------------------------------------------------

const unauthorized = () => json({ error: "unauthorized" }, 401);
const limited = () => json({ error: "rate limited" }, 429);
const bad = () => json({ error: "bad request" }, 400);

async function authed(b, env, ip) {
  return (await verify(env, b.id, b.secret, ip)) ? b.id : null;
}

function normCode(c) {
  return String(c || "").toUpperCase().replace(/[^0-9A-Z]/g, "");
}

function formatCode(c) {
  return c ? `${c.slice(0, 4)}-${c.slice(4)}` : null;
}

async function pause(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const until = b.pausedUntil === undefined ? 0 : b.pausedUntil;
  if (!Number.isInteger(until) || until < -1) return bad();
  const d = dir(env);
  if (!(await d.hit(`pause:${id}`, 20, 60))) return limited();
  await d.setPause(id, until);
  return json({ ok: true });
}

async function me(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const d = dir(env);
  if (!(await d.hit(`me:${id}`, 20, 60))) return limited();
  return json({ code: formatCode(await d.ensureCode(id, b.nick ? cleanNick(b.nick) : null)) });
}

async function friends(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const d = dir(env);
  if (!(await d.hit(`friends:${id}`, 60, 60))) return limited();
  const r = await d.friendsOf(id);
  r.code = formatCode(r.code);
  return json(r);
}

async function friendRequest(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const code = normCode(b.code);
  if (code.length !== 8) return json({ error: "NOCODE" });
  const d = dir(env);
  if (!(await d.hit(`freq:${id}`, 20, 3600))) return limited();
  const to = await d.idByCode(code);
  if (!to) return json({ error: "NOCODE" });
  if (to === id) return json({ error: "SELF" });
  const perm = await d.permission(to, id);
  if (perm && perm.msg) return json({ error: "ALREADY", nick: await d.nickOf(to) });
  await d.addRequest(id, to);
  await device(env, to).notify("friend");
  return json({ ok: true, nick: await d.nickOf(to) });
}

async function friendRespond(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const from = b.from;
  if (!ID_RE.test(from || "")) return bad();
  const d = dir(env);
  if (!(await d.hit(`fresp:${id}`, 30, 60))) return limited();
  if (!(await d.hasRequest(from, id))) return json({ error: "NOREQUEST" });
  await d.dropRequest(from, id);
  if (b.accept === true) {
    await d.allow(id, from, b.ring === true, true);
    if (b.mutual === true) {
      const existing = await d.permission(from, id);
      // The sender asked to be friends, so they agreed to hear back. Keep any rights they already gave.
      if (!existing) await d.allow(from, id, false, true);
    }
  }
  await device(env, from).notify("friend");
  return json({ ok: true });
}

async function friendSet(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const friend = b.friend;
  if (!ID_RE.test(friend || "") || friend === id) return bad();
  const d = dir(env);
  if (!(await d.hit(`fset:${id}`, 30, 60))) return limited();
  await d.allow(id, friend, b.ring === true, b.msg === true);
  await d.dropRequest(friend, id);
  return json({ ok: true });
}

async function friendRemove(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const friend = b.friend;
  if (!ID_RE.test(friend || "")) return bad();
  const d = dir(env);
  if (!(await d.hit(`frem:${id}`, 30, 60))) return limited();
  await d.removeFriend(id, friend);
  await device(env, friend).notify("friend");
  return json({ ok: true });
}

async function friendCancel(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  if (!ID_RE.test(b.to || "")) return bad();
  await dir(env).dropRequest(id, b.to);
  return json({ ok: true });
}

async function send(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const { to, style } = b;
  const text = typeof b.text === "string" ? b.text.replace(/[\u0000-\u0008\u000b-\u001f\u007f]/g, "").trim().slice(0, MSG_MAX) : "";
  if (!ID_RE.test(to || "") || to === id || !STYLES.includes(style)) return bad();
  if (!text && style !== "ring") return bad();
  const d = dir(env);
  const allowed =
    (await d.hit(`send:ip:${ip}`, 60, 600)) &&
    (await d.hit(`send:from:${id}`, 30, 600)) &&
    (await d.hit(`send:to:${to}`, 30, 600));
  if (!allowed) return json({ result: "LIMIT" });
  const perm = await d.permission(to, id);
  if (!perm) return json({ result: "NOTFRIEND" });
  const fromNick = await d.nickOf(id);
  if (style === "ring") {
    if (!perm.ring) return json({ result: "NORING" });
    if (perm.paused) return json({ result: `PAUSED:${perm.until === -1 ? 0 : perm.until}` });
    return json(await device(env, to).ring({ from: id, fromNick, mode: "trusted", pin: "", text }));
  }
  if (!perm.msg) return json({ result: "NOTFRIEND" });
  const result = await device(env, to).queueMessage({ msgId: randomId(), from: id, fromNick, style, text, at: nowSec() });
  return json({ result });
}

async function messages(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const d = dir(env);
  if (!(await d.hit(`msgs:${id}`, 60, 60))) return limited();
  return json({ messages: await device(env, id).pendingMessages() });
}

async function messagesAck(b, env, ip) {
  const id = await authed(b, env, ip);
  if (!id) return unauthorized();
  const ids = Array.isArray(b.ids) ? b.ids.filter((x) => typeof x === "string" && REQ_RE.test(x)).slice(0, 100) : [];
  await device(env, id).ack(ids);
  return json({ ok: true });
}

const ROUTES = {
  "/v1/pause": pause,
  "/v1/me": me,
  "/v1/friends": friends,
  "/v1/friend-request": friendRequest,
  "/v1/friend-respond": friendRespond,
  "/v1/friend-set": friendSet,
  "/v1/friend-remove": friendRemove,
  "/v1/friend-cancel": friendCancel,
  "/v1/send": send,
  "/v1/messages": messages,
  "/v1/messages-ack": messagesAck,
};

// --- Durable Objects -----------------------------------------------------------

export class Device extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.pending = new Map(); // reqId -> resolve(answer)
    this.requests = new Map(); // reqId -> request the woken phone collects
    // Answered by the runtime without waking this object.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  /** "ok" | "bad" | "unknown". With register=true an unknown phone is enrolled with this secret. */
  async auth(secret, register) {
    const h = await sha256hex(secret);
    const stored = await this.ctx.storage.get("secretHash");
    if (!stored) {
      if (!register) return "unknown";
      await this.ctx.storage.put("secretHash", h);
      return "ok";
    }
    return safeEqual(stored, h) ? "ok" : "bad";
  }

  async setToken(token) {
    if (token) await this.ctx.storage.put("fcm", token);
    else await this.ctx.storage.delete("fcm");
  }

  async fetch(request) {
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    // One live connection per phone: drop older ones.
    for (const old of this.ctx.getWebSockets()) {
      try { old.close(4000, "replaced"); } catch {}
    }
    this.ctx.acceptWebSocket(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  async ring(msg) {
    const reqId = randomId();
    const answer = new Promise((resolve) => {
      const timer = setTimeout(() => done({ result: "NOREPLY" }), RING_TIMEOUT_MS);
      const done = (r) => {
        clearTimeout(timer);
        this.pending.delete(reqId);
        this.requests.delete(reqId);
        resolve(r);
      };
      this.pending.set(reqId, done);
    });
    this.requests.set(reqId, { mode: msg.mode, pin: msg.pin, fromNick: msg.fromNick, from: msg.from, text: msg.text || "" });

    let delivered = false;
    const token = await this.ctx.storage.get("fcm");
    if (token && this.env.FCM_SERVICE_ACCOUNT) {
      const r = await sendPush(this.env, token, { type: "ring", reqId });
      if (r === "ok") delivered = true;
      else if (r === "unregistered") await this.ctx.storage.delete("fcm");
    }
    if (!delivered) {
      const payload = JSON.stringify({ type: "ring", reqId, ...msg });
      for (const ws of this.ctx.getWebSockets()) {
        try { ws.send(payload); delivered = true; } catch {}
      }
    }
    if (!delivered) this.pending.get(reqId)?.({ result: "OFFLINE" });
    return answer;
  }

  fetchRequest(reqId) {
    return this.requests.get(reqId) || null;
  }

  /** Wake the phone with a push that only names an event type ("msg", "friend"). */
  async notify(type) {
    let ok = false;
    const token = await this.ctx.storage.get("fcm");
    if (token && this.env.FCM_SERVICE_ACCOUNT) {
      const r = await sendPush(this.env, token, { type });
      if (r === "ok") ok = true;
      else if (r === "unregistered") await this.ctx.storage.delete("fcm");
    }
    if (!ok) {
      for (const ws of this.ctx.getWebSockets()) {
        try { ws.send(JSON.stringify({ type })); ok = true; } catch {}
      }
    }
    return ok;
  }

  /** Keeps a message for up to 24 h until the phone collects it. "SENT" if the phone was woken now. */
  async queueMessage(m) {
    const now = nowSec();
    let inbox = ((await this.ctx.storage.get("inbox")) || []).filter((x) => x.at > now - MSG_KEEP_SEC);
    inbox.push(m);
    if (inbox.length > INBOX_MAX) inbox = inbox.slice(-INBOX_MAX);
    await this.ctx.storage.put("inbox", inbox);
    return (await this.notify("msg")) ? "SENT" : "HELD";
  }

  async pendingMessages() {
    const now = nowSec();
    return ((await this.ctx.storage.get("inbox")) || []).filter((x) => x.at > now - MSG_KEEP_SEC);
  }

  async ack(ids) {
    const done = new Set(ids);
    const inbox = ((await this.ctx.storage.get("inbox")) || []).filter((x) => !done.has(x.msgId));
    await this.ctx.storage.put("inbox", inbox);
    return true;
  }

  reply(reqId, result) {
    const done = this.pending.get(reqId);
    if (!done) return false;
    done({ result });
    return true;
  }

  async webSocketMessage(ws, message) {
    if (typeof message !== "string") return;
    let m;
    try { m = JSON.parse(message); } catch { return; }
    if (m && m.type === "ringResult" && typeof m.reqId === "string") {
      this.reply(m.reqId, String(m.result || "BAD").slice(0, 40));
    }
  }

  async webSocketClose(ws, code, reason) {
    try { ws.close(code, reason); } catch {}
  }

  async webSocketError() {}
}

export class Directory extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`CREATE TABLE IF NOT EXISTS presence (
      id TEXT PRIMARY KEY,
      nick TEXT NOT NULL,
      open INTEGER NOT NULL,
      locked INTEGER NOT NULL,
      visible INTEGER NOT NULL,
      lat REAL NOT NULL,
      lon REAL NOT NULL,
      updated INTEGER NOT NULL
    )`);
    this.sql.exec("CREATE INDEX IF NOT EXISTS presence_lat ON presence(lat)");
    // first_seen: when this phone first reported (0 = before these limits existed).
    // loc_time: when its stored position last moved.
    for (const col of ["first_seen", "loc_time"]) {
      try { this.sql.exec(`ALTER TABLE presence ADD COLUMN ${col} INTEGER NOT NULL DEFAULT 0`); } catch {}
    }
    this.sql.exec(`CREATE TABLE IF NOT EXISTS trust (
      owner TEXT NOT NULL,
      trusted TEXT NOT NULL,
      owner_nick TEXT NOT NULL,
      PRIMARY KEY (owner, trusted)
    )`);
    this.sql.exec("CREATE INDEX IF NOT EXISTS trust_trusted ON trust(trusted)");
    this.sql.exec("CREATE TABLE IF NOT EXISTS trust_pause (owner TEXT PRIMARY KEY, until INTEGER NOT NULL)");
    // Per-friend permissions (older rows: trusted phones may ring and message).
    for (const col of ["can_ring", "can_msg"]) {
      try { this.sql.exec(`ALTER TABLE trust ADD COLUMN ${col} INTEGER NOT NULL DEFAULT 1`); } catch {}
    }
    this.sql.exec(`CREATE TABLE IF NOT EXISTS people (
      id TEXT PRIMARY KEY,
      nick TEXT NOT NULL,
      code TEXT UNIQUE,
      updated INTEGER NOT NULL
    )`);
    this.sql.exec(`CREATE TABLE IF NOT EXISTS friend_requests (
      from_id TEXT NOT NULL,
      to_id TEXT NOT NULL,
      created INTEGER NOT NULL,
      PRIMARY KEY (from_id, to_id)
    )`);
    this.sql.exec("CREATE INDEX IF NOT EXISTS friend_requests_to ON friend_requests(to_id)");
    this.sql.exec(`CREATE TABLE IF NOT EXISTS limits (
      k TEXT PRIMARY KEY,
      win INTEGER NOT NULL,
      n INTEGER NOT NULL,
      exp INTEGER NOT NULL
    )`);
  }

  /** Fixed-window rate limit. True if this hit is allowed. */
  hit(key, max, windowSec) {
    const now = nowSec();
    const win = Math.floor(now / windowSec);
    const row = this.sql.exec("SELECT win, n FROM limits WHERE k = ?", key).toArray()[0];
    const n = row && row.win === win ? row.n + 1 : 1;
    this.sql.exec(
      "INSERT INTO limits (k, win, n, exp) VALUES (?, ?, ?, ?) ON CONFLICT(k) DO UPDATE SET win = excluded.win, n = excluded.n, exp = excluded.exp",
      key, win, n, (win + 1) * windowSec,
    );
    if (Math.random() < 0.02) this.sql.exec("DELETE FROM limits WHERE exp < ?", now);
    return n <= max;
  }

  upsert(p) {
    const now = nowSec();
    this.setNick(p.id, p.nick);
    if (p.lat === null || p.lon === null) {
      // No new location: refresh everything else on the existing row, if there is one.
      this.sql.exec(
        "UPDATE presence SET nick = ?, open = ?, locked = ?, visible = ?, updated = ? WHERE id = ?",
        p.nick, p.open ? 1 : 0, p.locked ? 1 : 0, p.visible ? 1 : 0, now, p.id,
      );
      return;
    }
    // Rounded to 3 decimals (~110 m) so the relay never holds a precise location.
    const lat = round3(p.lat);
    const lon = round3(p.lon);
    const prev = this.sql
      .exec("SELECT lat, lon, updated, first_seen, loc_time FROM presence WHERE id = ?", p.id)
      .toArray()[0];
    let newLat = lat;
    let newLon = lon;
    let locTime = now;
    let firstSeen = now;
    if (prev) {
      firstSeen = prev.first_seen;
      const stale = prev.updated < now - PRESENCE_FRESH_SEC;
      const since = now - (prev.loc_time || prev.updated);
      const moved = meters(prev.lat, prev.lon, lat, lon);
      const believable = since >= LOC_MOVE_MIN_SEC && moved / Math.max(since, 1) <= LOC_MAX_SPEED_MPS;
      if (!stale && (moved <= LOC_SAME_SPOT_M || !believable)) {
        // Same spot, too soon, or too fast: keep the stored position.
        newLat = prev.lat;
        newLon = prev.lon;
        locTime = prev.loc_time || prev.updated;
      }
    }
    this.sql.exec(
      "INSERT OR REPLACE INTO presence (id, nick, open, locked, visible, lat, lon, updated, first_seen, loc_time) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
      p.id, p.nick, p.open ? 1 : 0, p.locked ? 1 : 0, p.visible ? 1 : 0,
      newLat, newLon, now, firstSeen, locTime,
    );
    if (Math.random() < 0.02) this.sql.exec("DELETE FROM presence WHERE updated < ?", now - PRESENCE_KEEP_SEC);
  }

  /** True while a phone is too new to see or ring strangers. Phones from before the limits count as old. */
  isNew(id) {
    const r = this.sql.exec("SELECT first_seen FROM presence WHERE id = ?", id).toArray()[0];
    const first = r ? r.first_seen : nowSec();
    return first > 0 && nowSec() - first < NEW_PHONE_WAIT_SEC;
  }

  /** True if owner lets sender message or ring them, so sender may see how close owner is. */
  isFriendOf(owner, sender) {
    return this.sql
      .exec("SELECT 1 FROM trust WHERE owner = ? AND trusted = ? AND (can_ring = 1 OR can_msg = 1)", owner, sender)
      .toArray().length > 0;
  }

  nearbyFor(id) {
    const me = this.fresh(id);
    if (!me) return { error: "NOLOCATION", phones: [] };
    if (this.isNew(id)) return { error: "NEWPHONE", phones: [] };
    const dLat = NEARBY_RADIUS_M / 111320;
    const dLon = NEARBY_RADIUS_M / (111320 * Math.max(Math.cos((me.lat * Math.PI) / 180), 0.01));
    const rows = this.sql.exec(
      `SELECT id, nick, open, locked, lat, lon, updated FROM presence
       WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
         AND updated >= ? AND visible = 1 AND id != ?
       LIMIT 300`,
      me.lat - dLat, me.lat + dLat, me.lon - dLon, me.lon + dLon,
      nowSec() - PRESENCE_FRESH_SEC, id,
    ).toArray();
    const now = nowSec();
    const phones = rows
      .map((r) => ({ r, d: meters(me.lat, me.lon, r.lat, r.lon), friend: this.isFriendOf(r.id, id) }))
      .filter((x) => x.d <= NEARBY_RADIUS_M)
      // Friends first, closest first. Strangers by name, so the order says nothing about distance.
      .sort((a, b) =>
        a.friend !== b.friend ? (a.friend ? -1 : 1)
          : a.friend ? a.d - b.d
          : a.r.nick.localeCompare(b.r.nick) || a.r.id.localeCompare(b.r.id))
      .slice(0, MAX_NEARBY)
      .map(({ r, d, friend }) => {
        const mins = Math.max(0, Math.round((now - r.updated) / 60));
        return {
          id: r.id,
          nick: r.nick,
          open: r.open === 1,
          locked: r.locked === 1,
          distance: friend ? bucket(d) : STRANGER_DISTANCE,
          seenMin: friend ? mins : Math.ceil(mins / 15) * 15,
        };
      });
    return { phones };
  }

  /** Older apps upload their whole "may ring me" list; friends who may only message are kept. */
  setTrust(owner, nick, list, pausedUntil) {
    this.sql.exec("DELETE FROM trust WHERE owner = ? AND can_ring = 1", owner);
    for (const t of list) {
      this.sql.exec(
        "INSERT OR REPLACE INTO trust (owner, trusted, owner_nick, can_ring, can_msg) VALUES (?, ?, ?, 1, 1)",
        owner, t, nick,
      );
    }
    this.sql.exec("INSERT OR REPLACE INTO trust_pause (owner, until) VALUES (?, ?)", owner, pausedUntil);
  }

  setPause(owner, until) {
    this.sql.exec("INSERT OR REPLACE INTO trust_pause (owner, until) VALUES (?, ?)", owner, until);
  }

  trustedBy(id) {
    return this.sql
      .exec(
        `SELECT t.owner, t.owner_nick, COALESCE(p.until, 0) AS until
         FROM trust t LEFT JOIN trust_pause p ON p.owner = t.owner
         WHERE t.trusted = ? AND t.can_ring = 1 LIMIT 50`,
        id,
      )
      .toArray()
      .map((r) => ({ id: r.owner, nick: r.owner_nick, pausedUntil: isPaused(r.until) ? r.until : 0 }));
  }

  ringCheck(fromId, toId, mode) {
    if (mode === "trusted") {
      // No distance limit, but only if the target listed this sender.
      const ok = this.sql
        .exec("SELECT 1 FROM trust WHERE owner = ? AND trusted = ? AND can_ring = 1", toId, fromId)
        .toArray().length > 0;
      if (!ok) return { ok: false, result: "NOTTRUSTED" };
      const pause = this.sql.exec("SELECT until FROM trust_pause WHERE owner = ?", toId).toArray()[0];
      if (pause && isPaused(pause.until)) return { ok: false, result: `PAUSED:${pause.until === -1 ? 0 : pause.until}` };
      const me = this.sql.exec("SELECT nick FROM presence WHERE id = ?", fromId).toArray()[0];
      return { ok: true, nick: me ? me.nick : null };
    }
    const a = this.fresh(fromId);
    if (!a) return { ok: false, result: "NOLOCATION" };
    if (this.isNew(fromId)) return { ok: false, result: "NEWPHONE" };
    const b = this.fresh(toId);
    if (!b) return { ok: false, result: "OFFLINE" };
    if (meters(a.lat, a.lon, b.lat, b.lon) > NEARBY_RADIUS_M) return { ok: false, result: "TOOFAR" };
    return { ok: true, nick: a.nick };
  }

  // --- friends ---

  setNick(id, nick) {
    if (!nick) return;
    this.sql.exec(
      "INSERT INTO people (id, nick, code, updated) VALUES (?, ?, NULL, ?) ON CONFLICT(id) DO UPDATE SET nick = excluded.nick, updated = excluded.updated",
      id, nick, nowSec(),
    );
  }

  nickOf(id) {
    const p = this.sql.exec("SELECT nick FROM people WHERE id = ?", id).toArray()[0];
    if (p) return p.nick;
    const q = this.sql.exec("SELECT nick FROM presence WHERE id = ?", id).toArray()[0];
    return q ? q.nick : "Phone";
  }

  /** This phone's friend code, created on first use. */
  ensureCode(id, nick) {
    this.setNick(id, nick || this.nickOf(id));
    const row = this.sql.exec("SELECT code FROM people WHERE id = ?", id).toArray()[0];
    if (row && row.code) return row.code;
    for (let i = 0; i < 10; i++) {
      const bytes = crypto.getRandomValues(new Uint8Array(8));
      const code = [...bytes].map((b) => CODE_ALPHABET[b % CODE_ALPHABET.length]).join("");
      if (this.sql.exec("SELECT 1 FROM people WHERE code = ?", code).toArray().length) continue;
      this.sql.exec("UPDATE people SET code = ? WHERE id = ?", code, id);
      return code;
    }
    throw new Error("couldn't make a friend code");
  }

  codeOf(id) {
    const row = this.sql.exec("SELECT code FROM people WHERE id = ?", id).toArray()[0];
    return row ? row.code : null;
  }

  idByCode(code) {
    const row = this.sql.exec("SELECT id FROM people WHERE code = ?", code).toArray()[0];
    return row ? row.id : null;
  }

  /** What [sender] may do to [owner]'s phone, or null if they aren't friends. */
  permission(owner, sender) {
    const r = this.sql.exec("SELECT can_ring, can_msg FROM trust WHERE owner = ? AND trusted = ?", owner, sender).toArray()[0];
    if (!r) return null;
    const p = this.sql.exec("SELECT until FROM trust_pause WHERE owner = ?", owner).toArray()[0];
    return { ring: r.can_ring === 1, msg: r.can_msg === 1, paused: !!p && isPaused(p.until), until: p ? p.until : 0 };
  }

  /** Owner grants (or with both false, withdraws) what sender may do. */
  allow(owner, sender, ring, msg) {
    if (!ring && !msg) {
      this.sql.exec("DELETE FROM trust WHERE owner = ? AND trusted = ?", owner, sender);
      return;
    }
    this.sql.exec(
      "INSERT OR REPLACE INTO trust (owner, trusted, owner_nick, can_ring, can_msg) VALUES (?, ?, ?, ?, ?)",
      owner, sender, this.nickOf(owner), ring ? 1 : 0, msg ? 1 : 0,
    );
  }

  addRequest(from, to) {
    this.sql.exec("INSERT OR REPLACE INTO friend_requests (from_id, to_id, created) VALUES (?, ?, ?)", from, to, nowSec());
  }

  hasRequest(from, to) {
    return this.sql
      .exec("SELECT 1 FROM friend_requests WHERE from_id = ? AND to_id = ? AND created > ?", from, to, nowSec() - REQUEST_KEEP_SEC)
      .toArray().length > 0;
  }

  dropRequest(from, to) {
    this.sql.exec("DELETE FROM friend_requests WHERE from_id = ? AND to_id = ?", from, to);
  }

  removeFriend(a, b) {
    this.sql.exec("DELETE FROM trust WHERE (owner = ? AND trusted = ?) OR (owner = ? AND trusted = ?)", a, b, b, a);
    this.dropRequest(a, b);
    this.dropRequest(b, a);
  }

  friendsOf(me) {
    const people = new Map();
    const get = (id) => {
      if (!people.has(id)) people.set(id, { id, nick: this.nickOf(id), iAllow: null, theyAllow: null });
      return people.get(id);
    };
    for (const r of this.sql.exec("SELECT trusted, can_ring, can_msg FROM trust WHERE owner = ?", me).toArray()) {
      get(r.trusted).iAllow = { ring: r.can_ring === 1, msg: r.can_msg === 1 };
    }
    const rows = this.sql.exec(
      `SELECT t.owner, t.can_ring, t.can_msg, COALESCE(p.until, 0) AS until
       FROM trust t LEFT JOIN trust_pause p ON p.owner = t.owner WHERE t.trusted = ?`,
      me,
    ).toArray();
    for (const r of rows) {
      get(r.owner).theyAllow = {
        ring: r.can_ring === 1,
        msg: r.can_msg === 1,
        pausedUntil: isPaused(r.until) ? r.until : 0,
      };
    }
    const cutoff = nowSec() - REQUEST_KEEP_SEC;
    const requestsIn = this.sql
      .exec("SELECT from_id, created FROM friend_requests WHERE to_id = ? AND created > ?", me, cutoff)
      .toArray()
      .map((r) => ({ id: r.from_id, nick: this.nickOf(r.from_id), created: r.created }));
    const requestsOut = this.sql
      .exec("SELECT to_id, created FROM friend_requests WHERE from_id = ? AND created > ?", me, cutoff)
      .toArray()
      .map((r) => ({ id: r.to_id, nick: this.nickOf(r.to_id), created: r.created }));
    return { code: this.codeOf(me), friends: [...people.values()], requestsIn, requestsOut };
  }

  fresh(id) {
    const row = this.sql.exec("SELECT nick, lat, lon, updated FROM presence WHERE id = ?", id).toArray()[0];
    if (!row || row.updated < nowSec() - PRESENCE_FRESH_SEC) return null;
    return row;
  }
}

// --- helpers -------------------------------------------------------------------

const device = (env, id) => env.DEVICES.get(env.DEVICES.idFromName(id));
const dir = (env) => env.DIRECTORY.get(env.DIRECTORY.idFromName("global"));

/** Checks a phone's secret; enrolls a new phone (rate limited per IP). */
async function verify(env, id, secret, ip) {
  if (!ID_RE.test(id || "") || !SECRET_RE.test(secret || "")) return false;
  const stub = device(env, id);
  const r = await stub.auth(secret, false);
  if (r === "ok") return true;
  if (r !== "unknown") return false;
  if (!(await dir(env).hit(`reg:ip:${ip}`, REG_PER_IP_PER_HOUR, 3600))) return false;
  return (await stub.auth(secret, true)) === "ok";
}

function cleanNick(v) {
  const s = String(v ?? "").replace(/[\u0000-\u001f\u007f]/g, "").trim().slice(0, 24);
  return s || "Phone";
}

function bucket(d) {
  if (d < 250) return "under 250 m";
  if (d < 500) return "under 500 m";
  if (d < 1000) return "under 1 km";
  return "under 2 km";
}

function meters(lat1, lon1, lat2, lon2) {
  const R = 6371000;
  const toRad = (x) => (x * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(a)));
}

const round3 = (x) => Math.round(x * 1000) / 1000;
const isPaused = (until) => until === -1 || until > nowSec();
const nowSec = () => Math.floor(Date.now() / 1000);

async function readJson(request) {
  const t = await request.text();
  if (t.length === 0 || t.length > 4096) return null;
  try {
    const o = JSON.parse(t);
    return o && typeof o === "object" ? o : null;
  } catch {
    return null;
  }
}

async function sha256hex(s) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function safeEqual(a, b) {
  const x = new TextEncoder().encode(a);
  const y = new TextEncoder().encode(b);
  if (x.byteLength !== y.byteLength) return false;
  return crypto.subtle.timingSafeEqual(x, y);
}

function randomId() {
  const bytes = crypto.getRandomValues(new Uint8Array(12));
  return [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");
}

// --- Firebase push (HTTP v1, service-account OAuth) -------------------------------

let googleToken = null; // { token, exp, email } cached per isolate

async function accessToken(env, sa) {
  const now = nowSec();
  if (googleToken && googleToken.email === sa.client_email && googleToken.exp > now + 60) return googleToken.token;
  const enc = (o) => b64url(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = `${enc({ alg: "RS256", typ: "JWT" })}.${enc({
    iss: sa.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: GOOGLE_TOKEN_AUD,
    iat: now,
    exp: now + 3600,
  })}`;
  const key = await crypto.subtle.importKey(
    "pkcs8", pemToDer(sa.private_key), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"],
  );
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned));
  const r = await fetch(env.GOOGLE_TOKEN_URL || GOOGLE_TOKEN_AUD, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: `${unsigned}.${b64url(new Uint8Array(sig))}`,
    }),
  });
  if (!r.ok) throw new Error(`google token ${r.status}: ${(await r.text()).slice(0, 200)}`);
  const j = await r.json();
  googleToken = { token: j.access_token, exp: now + (Number(j.expires_in) || 3600), email: sa.client_email };
  return googleToken.token;
}

/** "ok" | "unregistered" (token is dead) | "error" */
async function sendPush(env, token, data) {
  try {
    const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT);
    const url = env.FCM_SEND_URL || `https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`;
    const r = await fetch(url, {
      method: "POST",
      headers: { Authorization: `Bearer ${await accessToken(env, sa)}`, "Content-Type": "application/json" },
      body: JSON.stringify({ message: { token, data, android: { priority: "HIGH", ttl: "20s" } } }),
    });
    if (r.ok) return "ok";
    const t = await r.text();
    if (r.status === 401) googleToken = null;
    if (r.status === 404 || /UNREGISTERED|not a valid FCM registration token/i.test(t)) return "unregistered";
    console.error("push failed", r.status, t.slice(0, 300));
    return "error";
  } catch (e) {
    console.error("push error", e);
    return "error";
  }
}

function pemToDer(pem) {
  const b64 = pem.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out.buffer;
}

function b64url(bytes) {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj) + "\n", {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
  });
}

function text(s, status = 200) {
  return new Response(s, { status, headers: { "Content-Type": "text/plain; charset=utf-8" } });
}
