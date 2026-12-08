# Android TV Remote — Design

## Intent
A phone app that controls an Android TV / Google TV over the home Wi‑Fi,
replacing the physical remote. Pair once, then it just works.

## Goals (v1)
- Find TVs on the local network automatically, with manual IP entry as a fallback.
- Pair with the 6‑character code the TV shows on screen; remember the pairing.
- Remote screen: D‑pad + OK, Back, Home, Volume up/down, Mute, Power,
  Play/Pause, Rewind/Fast‑forward, Channel up/down.
- Long‑press on a D‑pad key repeats it, like a real remote.
- Reconnect by itself when the app comes back to the foreground or the connection drops.
- Remember several TVs and let you switch between them.
- Type on the TV (added 2026-12-08): a keyboard sheet mirrors typed text into the TV's focused text field
  (RemoteImeBatchEdit inserts, KEYCODE_DEL for deletions, Enter to submit). It opens automatically when
  the TV requests a keyboard (RemoteImeShowRequest).

## Non-goals (v1)
- Voice search, touchpad/mouse mode, casting.
- iOS, a Play Store release, home‑screen widgets.

## Anti-goals
- Requiring anything to be turned on on the TV (Developer options, ADB).
- Laggy key presses. A press should reach the TV in well under 100 ms on local Wi‑Fi.

## Approaches considered
1. **Google TV remote protocol (v2): chosen by the user.** It's the same protocol
   the official Google TV app uses. It needs no TV setup, responds fast, and pairs with a code.
2. ADB over network: rejected. It needs Developer options on every TV and is slow.
3. A companion app installed on the TV: rejected. Installing an extra app on the TV
   is more friction than either alternative.

## How it works
**Discovery:** Android `NsdManager` browses for `_androidtvremote2._tcp`.

**Identity:** on first launch the app generates an RSA‑2048 key and a self‑signed
X.509 certificate (BouncyCastle) and stores it in app‑private storage. The TV
recognizes the phone by this certificate.

**Pairing (TLS, port 6467):** messages are protobuf with a varint length prefix:
PairingRequest → Options (hex encoding, 6 symbols, role INPUT) → Configuration
→ the TV shows the code → Secret. The secret is SHA‑256 of the client modulus,
client exponent, server modulus, server exponent and the last 4 hex digits of the code.
The first byte of the hash must match the first 2 hex digits, which lets the app
reject a mistyped code before sending it.

**Remote (TLS, port 6466):** after the TV sends RemoteConfigure, the app replies
with its own RemoteConfigure and a RemoteSetActive. The app answers every
RemotePingRequest, or the TV drops the connection. Key presses are sent as
RemoteKeyInject (Android keycode, with direction SHORT or START_LONG/END_LONG),
and the TV's volume and power state are read from the messages it sends.
A TLS failure on 6466 means the pairing is gone, and the app sends you back to pairing.

## Stack (my call)
- Kotlin, Jetpack Compose, Material 3, single activity. minSdk 26, target the latest SDK.
- Protobuf‑lite with the Gradle protobuf plugin, and the `.proto` files written in the repo.
- Coroutines and a plain socket layer, with no networking library.
- DataStore for saved TVs. Gradle wrapper and version catalog.
- Package `dev.amit.tvremote` (rename freely).

## Screens
1. **TV list:** discovered and saved TVs, plus "Add by IP".
2. **Pairing:** "Enter the code shown on your TV" with a 6‑character hex field.
3. **Remote:** the layout below, with haptic feedback on every press.

```
 [Power]                 [Mute]
          [  ▲  ]
   [ ◀ ]  [ OK ]  [ ▶ ]
          [  ▼  ]
 [Back]   [Home]   [Menu]
 [Vol -] [Vol +]   [Ch -] [Ch +]
 [⏪]     [⏯]      [⏩]
```

## Testing
- Unit tests: the framing and varint codec, the pairing‑secret calculation
  (against known vectors), and message building.
- Manual test against a real TV, which is the only real check of the protocol.

## Left to the builder
Visual styling, error‑message wording and reconnect backoff timings.
