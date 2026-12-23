# Holla Back Yo! relay (Cloudflare Worker)

Lets phones ring each other when they're out of Bluetooth range. Live at
`https://holla-relay.insanityatitsfinest.workers.dev`, with push wake-up turned on
(`FCM_SERVICE_ACCOUNT` secret set).

- `GET /v1/connect?id=<id>` with header `X-Device-Secret` opens the WebSocket a phone keeps open
  to receive ring requests (hibernating Durable Object, so idle phones cost nothing).
- `POST /v1/presence` stores a phone's rough location (rounded to ~110 m), name and flags.
- `POST /v1/nearby` lists phones within 2 km of where the *asking* phone last reported.
- `POST /v1/ring` passes a ring request to the target phone and returns its answer
  (`mode`: `pin`, `open`, or `trusted`).
- `POST /v1/fetch` / `POST /v1/reply`: a phone woken by push collects the request and answers it.
- `POST /v1/trust` stores who may ring a phone from anywhere, and any pause;
  `POST /v1/trusted-by` lists phones that trust the caller.

Push wake-up: the relay sends a Firebase high-priority push that only says "request <id> is
waiting". The phone fetches the request over HTTPS and replies, so Google never sees PINs.
Phones without a push token fall back to the WebSocket, if one is open.

The relay never stores PINs. The target phone checks the PIN and enforces its own 5-try lockout.
The relay adds rate limits (per IP, per sender and per target) and only passes a ring along if
both phones reported locations within 2 km of each other in the last 2 hours.

Each phone enrolls itself on first contact with a random id and secret (max 20 new phones per IP
per hour). Runs inside the Workers Free plan.

## Deploy

```
npm install
npx wrangler deploy
```

The app's default relay is `https://holla-relay.insanityatitsfinest.workers.dev`. A different
address can be set in the app under **Settings > Relay server**.

## Local testing

```
npx wrangler dev
npm test        # runs test/smoke.mjs against the local relay

# Push path, with fake Google servers:
node test/push.mjs setup   # writes .dev.vars with a throwaway service account
npx wrangler dev
node test/push.mjs
```
