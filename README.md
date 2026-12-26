# Our Space (couple-app)

By Mithun Kumar, with Haripriyan R and SYNDRIX: see [AUTHORS](AUTHORS). This repository, `syndrixoff/our-space-app`, is the public home of the code and the releases; earlier copies are out of date. Current version: **v0.1 alpha** (`0.1.0-alpha`).

A private space for two people, disguised as an ordinary calculator.

## Get the app

Download it from [syndrix.tech/couplesapp/test](https://www.syndrix.tech/couplesapp/test) with a free account. Each copy from there has its own code and works on one phone. The APK under [Releases](https://github.com/syndrixoff/our-space-app/releases) is the same build without a code, so it cannot be activated: it is there to compare and to read next to its source.

Android 8.0 or newer, 64-bit. SHA-256 of the signing certificate: `7eba4c7d8d3120aba14a7feed796a44231d5b342783768f2973124d46007b374`. A build signed with another key cannot update this one.

Everything stays on the two phones. There is no message server: partners pair once in person with a signed QR code, then talk directly over Tor onion services with Signal-protocol encryption. To anyone else, the app is a working calculator (or notes app) until the secret code is typed.

> **Status: early development, unaudited.** Built: the disguise (calculator/notes covers, secret code, icon switch), the welcome animation, the passphrase vault with Quick/Full Lock, SQLCipher storage, WhatsApp/Instagram history import, pairing, chat over Tor onion services with Signal-protocol encryption, voice calls, SOS and live location on an offline-style map, the couples space (Us: moods, letters, notes), and Mochi the pet: a 2D or 3D bunny (Filament) with an on-device AI voice (llama.cpp) and built-in fallback lines. Not everything has been seen on a phone yet. Nothing listens on the network, not even loopback: Tor's SOCKS and control ports and the app's inbox are Unix sockets in its private folder. Calls go straight between the phones when the networks allow (the partner learns your IP address), else over Tor; an SOS that Tor can't deliver in 15 s also goes by SMS to a number you set. See [Roadmap](#roadmap).

## How it hides

| Layer | What an outsider sees |
| --- | --- |
| Launcher | A calculator icon named "Calculator". The owner can switch to a Notes disguise. |
| Opening it | A fully working calculator. The secret code followed by `=` opens the private space. In the Notes disguise, saving a note titled with the code does the same. |
| Recents / screenshots | A blank thumbnail titled after the disguise (`FLAG_SECURE`). Screenshots and screen recording are blocked. |
| Keyboard | Text fields ask the keyboard not to learn (`IME_FLAG_NO_PERSONALIZED_LEARNING`), so private words don't show up as suggestions elsewhere. |
| Backups | Android cloud backup and device transfer are disabled for all app data. |
| Leaving the app | Always drops back to the cover screen. |

The secret code is a door, not a lock. It is stored only as an HMAC keyed by a non-exportable Android Keystore key, but the real protection will be the vault passphrase behind it.

## Layout

```
app/src/main/kotlin/app/pocketcalc/
  MainActivity.kt          setup → cover → private space
  crypto/                  AES-GCM, HKDF, Argon2id, Ed25519, length padding
  disguise/                launcher aliases, secret code, Keystore wiring
    calculator/            calculator engine + cover screen
    notes/                 notes cover screen
  intro/                   ASCII "eyes" welcome animation shown after unlock
  activation/              one download, one phone: the code in the APK, the receipt, the proof when pairing
  pairing/                 signed QR invite format, pair codes and requests
  data/                    vault, session, encrypted message store, unlock throttle
  chat/  transport/        messenger, wire format, Tor onion transport, peer auth
  call/  location/  map/   voice calls, location sharing, map tiles
  together/                moods, letters, shared notes, insights
  pet/                     Mochi: state, 2D art and motion engine, AI brain bridge (llama.cpp), lines, memory
  pet3d/                   Mochi in 3D: Filament stage, actor (clips + live acting), spring physics
  ui/                      every screen; Mochi's screen, 3D view and touch handling
app/src/debug/             Bunny lab: every pet move, mood, touch and physics setting, plus timing tests
app/src/test/kotlin/       JVM unit tests
tools/                     preview renders, phone test scripts, pushing the pet's model
```

### Welcome animation

The first unlock after the app starts plays a full-screen ASCII animation once, the app's name (`space_name` in `strings.xml`) forms over it, and the chat opens by itself. A tap skips ahead.

- **Default:** a pair of eyes in a calm `%` field that open, look around, blink and settle on you, generated on the phone for its exact screen (`intro/DefaultWelcome.kt`). No real person's video is bundled.
- **Your own video:** picked during setup or later in Settings through the system photo picker (no storage permission). The first 4 seconds are decoded on the phone, shown whole and unzoomed with the rest of the page filled by the video's own background, previewed with a rotate option, and saved. Only the ASCII frames are kept, sealed with a non-exportable Keystore key; the video itself is never copied.

To preview the default on a laptop: `.\gradlew.bat :app:testDebugUnitTest --tests '*DefaultWelcomeTest*'`, then `python tools/render_preview.py app/build/welcome-preview` (needs `pygame`).

The cryptographic design is carried over from [Crypto Pigeon](https://github.com/Mithunjagan/Crypto-pigeon) and rewritten in Kotlin; its relay server, desktop app and WebView/loopback-HTTP architecture are intentionally left behind.

## Build

Requires JDK 17 and the Android SDK (platform 36, build-tools 35). Set `JAVA_HOME` and `ANDROID_HOME`.

```powershell
.\gradlew.bat :app:testDebugUnitTest   # unit tests
.\gradlew.bat :app:assembleDebug       # app\build\outputs\apk\debug\app-debug.apk
```

The debug build installs as `app.pocketcalc.debug` alongside any release build.

## Activation: one download, one phone

Copies from syndrix.tech carry a random code in the APK Signing Block. The first time the space is opened (behind the secret code, never on the cover), the app sends that code and the public half of a Keystore key to `www.syndrix.tech/api/apps/our-space/activate` over Tor, and keeps the signed receipt in the vault. It is checked on the phone from then on. When pairing, both phones show their receipt and sign their invite for the other phone with that key. Phones that were already paired are never held up, and nothing about messages goes to the website.

It is on only in builds made with the website's public key:

```
./gradlew :app:assembleRelease -PactivationKey=VWh243tIPCHb3SsvE2+XGbKXjmgfdmskUGuoQJbcWDk=
```

Without it, as in any build from source, the app needs no activation and pairs with other such builds. This keeps ordinary sharing of one file in check; it cannot stop someone who changes the source, and the licence allows them to.

## Roadmap

1. **Vault** — ✅ SQLCipher database; data key wrapped by the passphrase (Argon2id + HKDF) and a hardware Keystore key; Quick Lock (code) and Full Lock (passphrase). Still to port from Crypto Pigeon: 7-of-7 key fragments with an optional external recovery file, multiple vaults, duress decoy.
2. **Transport** — ✅ embedded Tor onion service, signed peer requests, durable outbox, the link to the partner kept warm (a message takes 1-2 s), nothing listening on the network (Unix sockets in the app's private folder).
3. **Pairing** — ✅ exactly one partner; QR exchange and in-person safety-number check.
4. **Shared space sync** — ✅ moods, letters, notes, streaks, the shared pet. Still to come: calendar and dates.
5. **Location sharing** — ✅ owner-started, always-expiring, visible indicator, SOS.
6. **On-device emotion insights** — small Tamil/English/Tanglish model, both partners opt in, trends only (word lists for now).
7. **Calls** — ✅ voice set up over Tor, then straight between the phones when the networks allow (about 0.1 s), Tor as the fallback; video not started.
8. **Mochi** — ✅ 2D and 3D pet, physics, moods, AI voice with fallback lines. Still to check on phones: battery and daily use.
9. **External security audit** before calling any of it secure.

## License

GNU AGPL v3, as inherited from Crypto Pigeon. See [LICENSE](LICENSE).
