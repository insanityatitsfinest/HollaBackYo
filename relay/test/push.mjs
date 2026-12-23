// Checks the push wake-up path end to end without Google:
//  - a fake Google token server verifies the relay's signed JWT with the service account's public key
//  - a fake FCM endpoint receives the push and plays the phone: it fetches the request from the
//    relay and replies, like the app does after being woken.
//
// Usage: node test/push.mjs setup   (writes .dev.vars with a throwaway service account)
//        npx wrangler dev            (in another shell)
//        node test/push.mjs          (runs the checks)
import http from "node:http";
import fs from "node:fs";
import { generateKeyPairSync, createVerify, randomBytes } from "node:crypto";

const RELAY = process.env.RELAY || "http://127.0.0.1:8787";
const MOCK_PORT = 9911;

if (process.argv[2] === "setup") {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const sa = {
    type: "service_account",
    project_id: "holla-test",
    client_email: "relay@holla-test.iam.gserviceaccount.com",
    private_key: privateKey.export({ type: "pkcs8", format: "pem" }),
  };
  fs.writeFileSync("test/.mock-public.pem", publicKey.export({ type: "spki", format: "pem" }));
  fs.writeFileSync(
    ".dev.vars",
    `FCM_SERVICE_ACCOUNT='${JSON.stringify(sa)}'\n` +
      `GOOGLE_TOKEN_URL=http://127.0.0.1:${MOCK_PORT}/token\n` +
      `FCM_SEND_URL=http://127.0.0.1:${MOCK_PORT}/send\n`,
  );
  console.log("wrote .dev.vars");
  process.exit(0);
}

const publicPem = fs.readFileSync("test/.mock-public.pem", "utf8");
const hex = (n) => randomBytes(n).toString("hex");
const A = { id: hex(16), secret: hex(32) };
const B = { id: hex(16), secret: hex(32), token: "fake-token-B_" + hex(8) };
let failures = 0;
const pushes = [];
let jwtOk = null;
let phoneMode = "answer"; // "answer" | "silent"

function check(name, cond, extra) {
  console.log(`${cond ? "PASS" : "FAIL"}  ${name}${cond ? "" : "  " + JSON.stringify(extra)}`);
  if (!cond) failures++;
}
async function post(path, body) {
  const r = await fetch(RELAY + path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json() };
}

const server = http.createServer(async (req, res) => {
  let body = "";
  for await (const c of req) body += c;
  if (req.url === "/token") {
    const assertion = new URLSearchParams(body).get("assertion") || "";
    const [h, c, s] = assertion.split(".");
    const v = createVerify("RSA-SHA256");
    v.update(`${h}.${c}`);
    const claims = JSON.parse(Buffer.from(c, "base64url").toString());
    jwtOk = v.verify(publicPem, Buffer.from(s, "base64url")) &&
      claims.scope === "https://www.googleapis.com/auth/firebase.messaging" &&
      claims.aud === "https://oauth2.googleapis.com/token";
    res.writeHead(jwtOk ? 200 : 401, { "Content-Type": "application/json" });
    res.end(JSON.stringify(jwtOk ? { access_token: "mock-access", expires_in: 3600 } : { error: "bad jwt" }));
    return;
  }
  if (req.url === "/send") {
    const auth = req.headers.authorization;
    const msg = JSON.parse(body).message;
    pushes.push(msg);
    if (auth !== "Bearer mock-access") { res.writeHead(401); res.end("{}"); return; }
    if (msg.token === "dead-token") {
      res.writeHead(404, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] } }));
      return;
    }
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ name: "projects/holla-test/messages/1" }));
    // Act like phone B waking up a moment later.
    if (phoneMode === "answer") {
      setTimeout(async () => {
        const reqId = msg.data.reqId;
        const got = await post("/v1/fetch", { ...B, reqId });
        const result = got.body.mode === "pin" && got.body.pin === "4321" ? "OK" : "WRONG:4";
        await post("/v1/reply", { ...B, reqId, result });
      }, 300);
    }
    return;
  }
  res.writeHead(404);
  res.end();
});
await new Promise((r) => server.listen(MOCK_PORT, "127.0.0.1", r));

let r = await post("/v1/presence", { ...A, lat: 51.5007, lon: -0.1246, nick: "Borrowed phone" });
check("presence A", r.body.ok === true, r);
r = await post("/v1/presence", { ...B, lat: 51.5010, lon: -0.1249, nick: "Lost phone", fcm: B.token });
check("presence B with push token", r.body.ok === true && r.body.push === true, r);

r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("ring by push, right PIN -> OK", r.body.result === "OK", r);
check("relay signed a valid Google JWT", jwtOk === true, { jwtOk });
const last = pushes[pushes.length - 1] || {};
check("push is high priority", last.android?.priority === "HIGH", last);
check("push carries no PIN", !JSON.stringify(last).includes("4321"), last);
check("push goes to B's token", last.token === B.token, last);

r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "9999" });
check("ring by push, wrong PIN -> WRONG:4", r.body.result === "WRONG:4", r);

r = await post("/v1/fetch", { ...A, reqId: hex(12) });
check("fetching someone else's request is refused", r.status === 404, r);

r = await post("/v1/presence", { ...B, nick: "Lost phone (no fix)" });
check("presence without location still accepted", r.body.ok === true, r);
r = await post("/v1/nearby", A);
const b = (r.body.phones || []).find((p) => p.id === B.id);
check("B still listed, renamed, with seenMin", b && b.nick === "Lost phone (no fix)" && typeof b.seenMin === "number", r);

phoneMode = "silent";
const t0 = Date.now();
r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("phone never answers -> NOREPLY after timeout", r.body.result === "NOREPLY", r);
check("timeout is about 20 s", Date.now() - t0 > 18000 && Date.now() - t0 < 26000, { ms: Date.now() - t0 });

phoneMode = "answer";
r = await post("/v1/presence", { ...B, fcm: "dead-token" });
r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
check("dead push token -> OFFLINE", r.body.result === "OFFLINE", r);
r = await post("/v1/ring", { ...A, to: B.id, mode: "pin", pin: "4321" });
const deadPushes = pushes.filter((p) => p.token === "dead-token").length;
check("dead token is forgotten (not retried)", deadPushes === 1 && r.body.result === "OFFLINE", { deadPushes, r });

server.close();
console.log(failures ? `\n${failures} check(s) failed` : "\nAll push checks passed");
process.exit(failures ? 1 : 0);
