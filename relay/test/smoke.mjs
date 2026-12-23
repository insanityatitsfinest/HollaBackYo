// End-to-end check against `wrangler dev` (default http://127.0.0.1:8787).
// Two fake phones: A rings B. B answers like the app does.
import WebSocket from "ws";
import { randomBytes } from "node:crypto";

const BASE = process.env.RELAY || "http://127.0.0.1:8787";
const hex = (n) => randomBytes(n).toString("hex");
const A = { id: hex(16), secret: hex(32) };
const B = { id: hex(16), secret: hex(32) };
const C = { id: hex(16), secret: hex(32) }; // far away
let failures = 0;

async function post(path, body) {
  const r = await fetch(BASE + path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json() };
}
function check(name, cond, extra) {
  console.log(`${cond ? "PASS" : "FAIL"}  ${name}${cond ? "" : "  " + JSON.stringify(extra)}`);
  if (!cond) failures++;
}

// Phone B: correct PIN 4321, locks after 5 wrong tries.
let wrong = 0;
let lockedUntil = 0;
const ws = new WebSocket(BASE.replace(/^http/, "ws") + `/v1/connect?id=${B.id}`, { headers: { "X-Device-Secret": B.secret } });
await new Promise((res, rej) => { ws.on("open", res); ws.on("error", rej); });
ws.on("message", (data) => {
  const m = JSON.parse(String(data));
  if (m.type !== "ring") return;
  let result;
  // Trusted rings skip the PIN lock; B trusts only A.
  if (m.mode === "trusted") result = m.from === A.id ? "OK" : "NOTTRUSTED";
  else if (Date.now() < lockedUntil) result = `LOCKED:${Math.floor(lockedUntil / 1000)}`;
  else if (m.mode === "open") result = "CLOSED";
  else if (m.pin === "4321") { wrong = 0; result = "OK"; }
  else if (++wrong >= 5) { wrong = 0; lockedUntil = Date.now() + 1800e3; result = `LOCKED:${Math.floor(lockedUntil / 1000)}`; }
  else result = `WRONG:${5 - wrong}`;
  ws.send(JSON.stringify({ type: "ringResult", reqId: m.reqId, result }));
});

check("health", (await (await fetch(BASE + "/v1/health")).json()).healthy === true);

let r = await post("/v1/nearby", A);
check("nearby before presence -> NOLOCATION", r.body.error === "NOLOCATION", r);

r = await post("/v1/presence", { ...A, lat: 51.5007, lon: -0.1246, nick: "Borrowed phone", open: false, visible: true });
check("presence A", r.body.ok === true, r);
r = await post("/v1/presence", { ...B, lat: 51.5011, lon: -0.1251, nick: "Sam's Pixel", open: false, visible: true });
check("presence B", r.body.ok === true, r);
r = await post("/v1/presence", { ...C, lat: 51.8, lon: 0.2, nick: "Far phone", open: true, visible: true });
check("presence C", r.body.ok === true, r);

r = await post("/v1/nearby", A);
const ids = (r.body.phones || []).map((p) => p.id);
check("A sees B nearby", ids.includes(B.id), r);
check("A doesn't see far C", !ids.includes(C.id), r);
check("A doesn't see itself", !ids.includes(A.id), r);

r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("ring with right PIN -> OK", r.body.result === "OK", r);

r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "0000" });
check("wrong PIN -> WRONG:4", r.body.result === "WRONG:4", r);

r = await post("/v1/ring", { ...A, to: B.id, mode: "open" });
check("open ring on closed phone -> CLOSED", r.body.result === "CLOSED", r);

r = await post("/v1/ring", { ...A, to: C.id, mode: "open" });
check("far phone -> TOOFAR", r.body.result === "TOOFAR", r);

r = await post("/v1/ring", { ...A, secret: hex(32), to: B.id, mode: "pin", pin: "4321" });
check("wrong device secret -> 401", r.status === 401, r);

r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "12" });
check("malformed PIN rejected", r.status === 400, r);

for (let i = 0; i < 4; i++) r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "1111" });
check("5th wrong PIN -> LOCKED", String(r.body.result).startsWith("LOCKED:"), r);
r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("right PIN while locked -> still LOCKED", String(r.body.result).startsWith("LOCKED:"), r);

// --- trusted people ---
r = await post("/v1/trust", { ...B, nick: "Sam's Pixel", trusted: [A.id] });
check("B trusts A", r.body.ok === true, r);
r = await post("/v1/trusted-by", A);
check("A sees B in trusted-by", (r.body.phones || []).some((p) => p.id === B.id && p.nick === "Sam's Pixel"), r);
r = await post("/v1/trusted-by", C);
check("C sees nobody trusts it", (r.body.phones || []).length === 0, r);
r = await post("/v1/presence", { ...A, lat: 51.0, lon: 0.1, nick: "Borrowed phone" }); // A moves ~60 km away
r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("far away, PIN ring -> TOOFAR", r.body.result === "TOOFAR" || r.body.result === "LIMIT", r);
await new Promise((res) => setTimeout(res, 61000)); // let the per-target ring limit reset
r = await post("/v1/ring", { ...A, to: B.id, mode: "trusted" });
check("far away, trusted ring -> OK (even while PIN-locked)", r.body.result === "OK", r);
r = await post("/v1/ring", { ...C, to: B.id, mode: "trusted" });
check("untrusted phone, trusted ring -> NOTTRUSTED", r.body.result === "NOTTRUSTED", r);
r = await post("/v1/trust", { ...B, nick: "Sam's Pixel", trusted: [A.id], pausedUntil: -1 });
r = await post("/v1/ring", { ...A, to: B.id, mode: "trusted" });
check("B paused until turned back on -> PAUSED:0", r.body.result === "PAUSED:0", r);
r = await post("/v1/trusted-by", A);
check("trusted-by shows the pause", (r.body.phones || []).some((p) => p.id === B.id && p.pausedUntil === -1), r);
const later = Math.floor(Date.now() / 1000) + 3600;
r = await post("/v1/trust", { ...B, nick: "Sam's Pixel", trusted: [A.id], pausedUntil: later });
r = await post("/v1/ring", { ...A, to: B.id, mode: "trusted" });
check("B paused for an hour -> PAUSED:<time>", r.body.result === `PAUSED:${later}`, r);
r = await post("/v1/trust", { ...B, nick: "Sam's Pixel", trusted: [A.id], pausedUntil: Math.floor(Date.now() / 1000) - 5 });
r = await post("/v1/ring", { ...A, to: B.id, mode: "trusted" });
check("pause that already ended -> rings (OK)", r.body.result === "OK", r);
r = await post("/v1/trusted-by", A);
check("ended pause shows as not paused", (r.body.phones || []).some((p) => p.id === B.id && p.pausedUntil === 0), r);
r = await post("/v1/trust", { ...B, nick: "Sam's Pixel", trusted: [] });
r = await post("/v1/ring", { ...A, to: B.id, mode: "trusted" });
check("after B removes A -> NOTTRUSTED", r.body.result === "NOTTRUSTED", r);
r = await post("/v1/trust", { ...B, nick: "x", trusted: [B.id] });
check("can't trust yourself", r.status === 400, r);
r = await post("/v1/presence", { ...A, lat: 51.5007, lon: -0.1246, nick: "Borrowed phone" }); // A back home

ws.close();
await new Promise((res) => setTimeout(res, 500));
r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("B disconnected -> OFFLINE or LIMIT", r.body.result === "OFFLINE" || r.body.result === "LIMIT", r);

console.log(failures ? `\n${failures} check(s) failed` : "\nAll relay checks passed");
process.exit(failures ? 1 : 0);
