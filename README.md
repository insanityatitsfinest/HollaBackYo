# Holla Back Yo!

Ring a lost Android phone at full volume, even when it's on silent. Send friends anywhere in the
world a quick message, as a notification, a full-screen pop-up, or a loud ring.

**[Download the latest APK](https://github.com/insanityatitsfinest/HollaBackYo/releases/latest)**: open it on your
phone to install. Each new version installs over the last one.
Versions 1.20 and older used a different signing key, so uninstall those first.

## What it does

- **Find your own phone.** On any phone with Holla Back Yo!, pick yours from the nearby list and type
  your PIN. It rings at full volume, vibrates and flashes its flashlight for 90 seconds, or until
  someone taps Stop.
- **Friends, anywhere.** Share your 8-character friend code and add friends anywhere in the
  world. Each friend request is accepted either **one way** (you only receive from them, and the app
  shows that) or **both ways**. For each friend you choose whether they may message you, ring your
  phone loudly, or both.
- **Fun messages.** Send a friend a message (up to 280 characters) in one of four styles: **Ring +
  message**, **Full screen** (silent), **Full screen + vibrate**, or a **normal notification**. If
  their phone is off, the relay holds the message for up to 24 hours. A ring only goes through if
  they let you ring them.
- **Trusted people.** Friends you let ring your phone can do it from anywhere, with no PIN and no
  distance limit. Add them from the nearby list or the Friends tab, and remove them anytime.
- **Pause for meetings.** Turn off rings from anywhere for 15 min, 30 min, 1 h, 2 h, 4 h, or until a
  time you pick, in the app or with the **Anywhere rings** Quick Settings tile. A pause always ends
  by itself, and PIN rings still work while paused. Messages still arrive while paused, but quietly.
- **Open mode (optional).** Let anyone nearby ring your phone without a PIN, at most 4 times per
  10 minutes. Handy if a stranger finds it.

## How it works

- **Bluetooth first.** Phones with the app broadcast their name. Phones within about 30 m find each
  other and ring directly, with no internet needed.
- **Relay for farther away.** A small Cloudflare Worker (`relay/`) lists app users within 2 km and
  passes ring requests along. Trusted rings skip the distance limit.
- **Wakes like Wake-on-LAN.** The relay wakes a sleeping phone with a Firebase high-priority push,
  over the connection every Android phone already keeps open to Google. The push only says
  "a request is waiting". The phone then fetches the request from the relay itself.
- **Rings through silent.** The sound plays on the alarm audio stream at full volume, which silent
  and vibrate don't mute. With Do Not Disturb access, it also rings through Do Not Disturb.

## Privacy and safety

- **The PIN never leaves the phone being rung.** That phone checks it itself. After 5 wrong PINs from
  anyone, PIN rings are locked for 30 minutes; the owner can unlock early in Settings.
- **Google never sees PINs.** The push carries no request details.
- **Only a rough location is shared:** rounded to about 100 m, and only with the relay.
- **Trusted rings are checked twice.** The relay only passes them along for phones on the owner's
  list, and the phone checks its own list again before ringing.
- **Nobody can message you until you accept their friend request**, and you can turn off messages
  or rings from one friend, or remove them, at any time.

## Battery

- No timers wake the phone. The Bluetooth chip sends the broadcast and wakes the app only when a
  phone connects to ring it. Rings from farther away arrive by push.
- Location is "passive": the app only reuses fixes the phone already got for other apps, and
  reports after moving 250 m or once every 6 hours.
- **Battery saver** (Settings): turns off the Bluetooth service entirely. The phone can then only be
  rung through the relay, which needs internet on both phones.

## Setup (done for this repo)

- **Push:** Firebase project `hollabackyo-1641a`. The app's public client IDs are in
  `app/firebase.properties`; the server key is the relay's `FCM_SERVICE_ACCOUNT` secret in Cloudflare.
- **Relay:** deployed at `https://holla-relay.insanityatitsfinest.workers.dev`. See `relay/README.md`.
- **Builds:** every push to `main` builds the APK with GitHub Actions and publishes it under
  **Releases** as `HollaBackYo-1.N.apk`.

Without `app/firebase.properties` the app still builds, and falls back to an always-open relay
connection that costs more battery.
