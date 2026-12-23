# couple-app

A private space for two people, disguised as an ordinary calculator.

Everything stays on the two phones. There is no server: partners pair once in person with a signed QR code, then talk directly over Tor onion services with Signal-protocol encryption. To anyone else, the app is a working calculator (or notes app) until the secret code is typed.

> **Status: early development.** Built and tested on a real phone: the disguise (calculator/notes covers, secret code, icon switch), the welcome animation, the passphrase vault with Quick/Full Lock, SQLCipher message storage, and WhatsApp/Instagram history import. Still to come: pairing, the Tor transport and the couples features (see [Roadmap](#roadmap)). Unaudited.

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
  pairing/                 signed QR invite format
  ui/                      setup, private space, no-learning text field
app/src/test/kotlin/       JVM unit tests (RFC test vectors, calculator, code, invite, intro)
tools/render_preview.py    draws welcome-animation frames as phone-sized PNGs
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

## Roadmap

1. **Vault** — ✅ SQLCipher database; data key wrapped by the passphrase (Argon2id + HKDF) and a hardware Keystore key; Quick Lock (code) and Full Lock (passphrase). Still to port from Crypto Pigeon: 7-of-7 key fragments with an optional external recovery file, multiple vaults, duress decoy.
2. **Transport** — embedded Tor onion service, signed peer requests, durable outbox (port of Crypto Pigeon's proven Tor + Signal code).
3. **Pairing** — exactly one partner; QR exchange and mandatory in-person safety-number check.
4. **Shared space sync** — memories, calendar and dates, love notes and moods, streaks.
5. **Location sharing** — owner-started, always-expiring, visible indicator, offline map.
6. **On-device emotion insights** — small Tamil/English/Tanglish model, both partners opt in, trends only.
7. **Calls** — voice over Tor; video only as an opt-in direct mode.
8. **External security audit** before calling any of it secure.

## License

GNU AGPL v3, as inherited from Crypto Pigeon. See [LICENSE](LICENSE).
