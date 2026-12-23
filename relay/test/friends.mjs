// Friends, requests, permissions and messages, against `wrangler dev` (no push key set,
// so phones are reached over the fallback WebSocket, or not at all).
import WebSocket from "ws";
import { randomBytes } from "node:crypto";

const BASE = process.env.RELAY || "http://127.0.0.1:8787";
const hex = (n) => randomBytes(n).toString("hex");
const mk = (nick) => ({ id: hex(16), secret: hex(32), nick });
const Sam = mk("Sam");
const Joe = mk("Joe (Australia)");
const Stranger = mk("Stranger");
const Offline = mk("Offline phone");
let failures = 0;

async function post(path, body) {
  const r = await fetch(BASE + path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json() };
}
function check(name, cond, extra) {
  console.log(`${cond ? "PASS" : "FAIL"}  ${name}${cond ? "" : "  " + JSON.stringify(extra)}`);
  if (!cond) failures++;
}
const auth = (p) => ({ id: p.id, secret: p.secret });

// Joe's phone: WebSocket open, answers trusted rings, records events.
const joeEvents = [];
let lastRing = null;
const ws = new WebSocket(BASE.replace(/^http/, "ws") + `/v1/connect?id=${Joe.id}`, { headers: { "X-Device-Secret": Joe.secret } });
await new Promise((res, rej) => { ws.on("open", res); ws.on("error", rej); });
ws.on("message", (data) => {
  const m = JSON.parse(String(data));
  joeEvents.push(m.type);
  if (m.type === "ring") {
    lastRing = m;
    ws.send(JSON.stringify({ type: "ringResult", reqId: m.reqId, result: m.mode === "trusted" && m.from === Sam.id ? "OK" : "NOTTRUSTED" }));
  }
});
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// Codes
let r = await post("/v1/me", { ...auth(Joe), nick: Joe.nick });
const joeCode = r.body.code;
check("Joe gets a friend code like ABCD-EFGH", /^[2-9A-Z]{4}-[2-9A-Z]{4}$/.test(joeCode || ""), r);
r = await post("/v1/me", { ...auth(Joe), nick: Joe.nick });
check("code stays the same", r.body.code === joeCode, r);
r = await post("/v1/me", { ...auth(Sam), nick: Sam.nick });
const samCode = r.body.code;
check("Sam gets a different code", samCode && samCode !== joeCode, r);

// Requests
r = await post("/v1/friend-request", { ...auth(Sam), code: "ZZZZ-ZZZZ" });
check("unknown code -> NOCODE", r.body.error === "NOCODE", r);
r = await post("/v1/friend-request", { ...auth(Sam), code: samCode });
check("own code -> SELF", r.body.error === "SELF", r);
r = await post("/v1/friend-request", { ...auth(Sam), code: joeCode.toLowerCase().replace("-", " ") });
check("request with sloppy code works, names Joe", r.body.ok === true && r.body.nick === Joe.nick, r);
await sleep(300);
check("Joe's phone was woken with a 'friend' event", joeEvents.includes("friend"), joeEvents);
r = await post("/v1/friends", auth(Joe));
check("Joe sees Sam's request", (r.body.requestsIn || []).some((q) => q.id === Sam.id && q.nick === "Sam"), r);
r = await post("/v1/friends", auth(Sam));
check("Sam sees it as outgoing", (r.body.requestsOut || []).some((q) => q.id === Joe.id), r);

// Before accepting, Sam can't message Joe
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "full", text: "g'day" });
check("not friends yet -> NOTFRIEND", r.body.result === "NOTFRIEND", r);

// Joe accepts both ways, messages only (no loud rings)
r = await post("/v1/friend-respond", { ...auth(Joe), from: Sam.id, accept: true, mutual: true, ring: false });
check("Joe accepts, mutual", r.body.ok === true, r);
r = await post("/v1/friends", auth(Sam));
let joe = (r.body.friends || []).find((f) => f.id === Joe.id);
check("Sam: Joe lets him message, not ring", joe && joe.theyAllow?.msg === true && joe.theyAllow?.ring === false, r);
check("Sam: mutual, so Sam lets Joe message", joe && joe.iAllow?.msg === true && joe.iAllow?.ring === false, r);
check("request is gone", (r.body.requestsOut || []).length === 0, r);

// Messages, each style
for (const style of ["full", "fullvibe", "notify"]) {
  r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style, text: `hello in ${style} 🎉` });
  check(`send ${style} -> SENT (phone woken)`, r.body.result === "SENT", r);
}
r = await post("/v1/messages", auth(Joe));
const msgs = r.body.messages || [];
check("Joe collects 3 messages with style, text and sender", msgs.length === 3 && msgs.every((m) => m.from === Sam.id && m.fromNick === "Sam") && msgs[1].style === "fullvibe" && msgs[2].text === "hello in notify 🎉", r);
r = await post("/v1/messages-ack", { ...auth(Joe), ids: msgs.map((m) => m.msgId) });
r = await post("/v1/messages", auth(Joe));
check("acked messages are gone", (r.body.messages || []).length === 0, r);

r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "ring", text: "pick up!" });
check("ring + message without ring permission -> NORING", r.body.result === "NORING", r);
r = await post("/v1/send", { ...auth(Joe), to: Sam.id, style: "notify", text: "hey back" });
check("mutual: Joe can message Sam (HELD, Sam's phone is offline)", r.body.result === "HELD", r);
r = await post("/v1/send", { ...auth(Stranger), to: Joe.id, style: "full", text: "spam" });
check("stranger -> NOTFRIEND", r.body.result === "NOTFRIEND", r);
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "full", text: "" });
check("empty message rejected", r.status === 400, r);
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "notify", text: "x".repeat(400) });
let m2 = (await post("/v1/messages", auth(Joe))).body.messages || [];
check("long message cut to 280 chars", m2.length === 1 && m2[0].text.length === 280, m2.map((m) => m.text.length));
await post("/v1/messages-ack", { ...auth(Joe), ids: m2.map((m) => m.msgId) });

// Joe lets Sam ring him loudly
r = await post("/v1/friend-set", { ...auth(Joe), friend: Sam.id, ring: true, msg: true });
check("Joe allows loud rings", r.body.ok === true, r);
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "ring", text: "pick up!" });
check("ring + message -> OK", r.body.result === "OK", r);
check("the ring carried the message", lastRing && lastRing.text === "pick up!" && lastRing.mode === "trusted", lastRing);
r = await post("/v1/ring", { ...auth(Sam), to: Joe.id, mode: "trusted" });
check("plain trusted ring still works from anywhere", r.body.result === "OK", r);

// Pause blocks rings, not messages
const later = Math.floor(Date.now() / 1000) + 3600;
r = await post("/v1/pause", { ...auth(Joe), pausedUntil: later });
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "ring", text: "now?" });
check("ring while paused -> PAUSED", r.body.result === `PAUSED:${later}`, r);
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "full", text: "no rush" });
check("message while paused still sent", r.body.result === "SENT", r);
r = await post("/v1/friends", auth(Sam));
joe = (r.body.friends || []).find((f) => f.id === Joe.id);
check("Sam sees Joe's pause", joe && joe.theyAllow?.pausedUntil === later, joe);
await post("/v1/pause", { ...auth(Joe), pausedUntil: 0 });

// One-way acceptance: Offline accepts "just receive"
r = await post("/v1/me", { ...auth(Offline), nick: Offline.nick });
const offCode = r.body.code;
await post("/v1/friend-request", { ...auth(Sam), code: offCode });
r = await post("/v1/friend-respond", { ...auth(Offline), from: Sam.id, accept: true, mutual: false, ring: false });
r = await post("/v1/friends", auth(Sam));
let off = (r.body.friends || []).find((f) => f.id === Offline.id);
check("one-way: Sam can message Offline", off && off.theyAllow?.msg === true, off);
check("one-way: Offline can't message Sam", off && off.iAllow === null, off);
r = await post("/v1/send", { ...auth(Offline), to: Sam.id, style: "notify", text: "hi" });
check("one-way: Offline's message -> NOTFRIEND", r.body.result === "NOTFRIEND", r);
r = await post("/v1/send", { ...auth(Sam), to: Offline.id, style: "full", text: "you there?" });
check("phone with no push or socket -> HELD for later", r.body.result === "HELD", r);
r = await post("/v1/messages", auth(Offline));
check("held message waits for it", (r.body.messages || []).some((m) => m.text === "you there?"), r);

// Declining
await post("/v1/friend-request", { ...auth(Stranger), code: joeCode });
r = await post("/v1/friend-respond", { ...auth(Joe), from: Stranger.id, accept: false });
r = await post("/v1/send", { ...auth(Stranger), to: Joe.id, style: "notify", text: "hi" });
check("declined request -> still NOTFRIEND", r.body.result === "NOTFRIEND", r);
r = await post("/v1/friend-respond", { ...auth(Joe), from: Stranger.id, accept: true });
check("can't accept a request that's gone", r.body.error === "NOREQUEST", r);

// Unfriend
r = await post("/v1/friend-remove", { ...auth(Joe), friend: Sam.id });
r = await post("/v1/friends", auth(Sam));
check("after unfriend, Joe is gone from Sam's list", !(r.body.friends || []).some((f) => f.id === Joe.id), r);
r = await post("/v1/send", { ...auth(Sam), to: Joe.id, style: "notify", text: "?" });
check("after unfriend -> NOTFRIEND", r.body.result === "NOTFRIEND", r);

// Old app uploading its trusted list doesn't wipe message-only friends
await post("/v1/friend-set", { ...auth(Offline), friend: Joe.id, ring: false, msg: true });
await post("/v1/trust", { ...auth(Offline), nick: Offline.nick, trusted: [Stranger.id] });
r = await post("/v1/friends", auth(Offline));
const ids = (r.body.friends || []).filter((f) => f.iAllow).map((f) => f.id);
check("legacy trust upload keeps message-only friends", ids.includes(Joe.id) && ids.includes(Stranger.id), r);

ws.close();
console.log(failures ? `\n${failures} check(s) failed` : "\nAll friends checks passed");
process.exit(failures ? 1 : 0);
