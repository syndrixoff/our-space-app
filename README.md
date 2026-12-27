<p align="center">
  <img src="docs/media/banner.webp" alt="Our Space: a private app for two people. To everyone else, it is a calculator." width="100%">
</p>

<p align="center">
  <a href="https://www.syndrix.tech/couplesapp/test"><b>Download</b></a> &nbsp;·&nbsp;
  <a href="share/HOW-TO-INSTALL-AND-PAIR.md"><b>Install and pair</b></a> &nbsp;·&nbsp;
  <a href="#build-it-yourself"><b>Build it yourself</b></a> &nbsp;·&nbsp;
  <a href="docs/GUIDE.md"><b>Technical guide</b></a> &nbsp;·&nbsp;
  <a href="https://github.com/syndrixoff/our-space-app/releases"><b>Releases</b></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/version-0.1%20alpha-ff9db0?style=flat-square&labelColor=2a1b30" alt="Version 0.1 alpha">
  <img src="https://img.shields.io/badge/Android-8.0%2B-7fd6ce?style=flat-square&labelColor=2a1b30" alt="Android 8.0 or newer">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-dcc6d6?style=flat-square&labelColor=2a1b30" alt="Kotlin and Jetpack Compose">
  <a href="LICENSE"><img src="https://img.shields.io/badge/licence-AGPL--3.0-fff3ea?style=flat-square&labelColor=2a1b30" alt="Licence: AGPL-3.0"></a>
</p>

Our Space looks and works like an ordinary calculator. Type your secret code and it opens a private place for the two of you: messages, calls, letters, shared moods, your location when you choose to share it, and a bunny to raise together.

There is no message server. Two phones pair once, then talk to each other over Tor with Signal-protocol encryption.

> [!WARNING]
> This is an early test version and nobody outside has checked its security yet. Do not trust it with anything that must stay secret. In an emergency, call 112 first.

## See it in 40 seconds

<p align="center">
  <a href="docs/media/launch.mp4"><img src="docs/media/launch-preview.webp" alt="Launch film: a calculator, the code that opens it, and the space behind it" width="300"></a>
  <br>
  <sub><a href="docs/media/launch.mp4">Watch it with sound</a></sub>
</p>

## What is inside

<table>
  <tr>
    <td width="25%"><img src="docs/media/chat.webp" alt="Chat screen with messages, a voice note and a seen time"></td>
    <td width="25%"><img src="docs/media/us.webp" alt="The Us screen with days together, a daily question and moods"></td>
    <td width="25%"><img src="docs/media/mochi.webp" alt="Mochi, a white bunny with a teal scarf, in her room"></td>
    <td width="25%"><img src="docs/media/map.webp" alt="Map screen with both people and a one hour sharing timer"></td>
  </tr>
  <tr valign="top">
    <td><b>Talk, only you two</b><br>Messages, photos, voice notes and voice calls, encrypted from phone to phone.</td>
    <td><b>A place for both of you</b><br>A question a day, moods, notes, and letters that open on the day you choose.</td>
    <td><b>Raise Mochi together</b><br>Feed her, play with her, and hide a note with her for the other to find.</td>
    <td><b>Share your location</b><br>You start it, you choose how long, and it stops by itself.</td>
  </tr>
</table>

<sub>The pictures are the app's own design screens, with made-up names and messages.</sub>

## Get the app

Download it from **[syndrix.tech/couplesapp/test](https://www.syndrix.tech/couplesapp/test)** with a free account. You need Android 8.0 or newer on a 64-bit phone. Each copy from there has its own code and works on one phone, so your partner downloads their own.

The APK under [Releases](https://github.com/syndrixoff/our-space-app/releases) is the same build without a code. It cannot be activated: it is there to compare with its source.

SHA-256 of the signing certificate:

```
7eba4c7d8d3120aba14a7feed796a44231d5b342783768f2973124d46007b374
```

A build signed with another key cannot update this one.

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

## How it protects

- **No server in the middle.** Partners pair with a signed code, then connect through Tor onion services. Messages use the Signal protocol.
- **Nothing listens on the network.** Tor's own ports and the app's inbox are Unix sockets in the app's private folder.
- **Encrypted storage.** The SQLCipher database is locked by your passphrase (Argon2id) together with a key held in the phone's Keystore.
- **Calls** go straight between the phones when the networks allow, and your partner's phone then learns your IP address. Otherwise they go over Tor.
- **SOS** also goes by SMS to a number you set, if Tor cannot deliver it in 15 seconds.

The cryptographic design is carried over from [Crypto Pigeon](https://github.com/Mithunjagan/Crypto-pigeon) and rewritten in Kotlin.

## One download, one phone

Copies from syndrix.tech carry a random code in the APK Signing Block. The first time the space is opened, the app sends that code and the public half of a Keystore key to `www.syndrix.tech/api/apps/our-space/activate` over Tor, and keeps the signed receipt in the vault. This happens behind the secret code, never on the calculator. From then on the receipt is checked on the phone.

When pairing, both phones show their receipt and sign their invite for the other phone. Phones that are already paired are never held up, and nothing about messages goes to the website.

This keeps ordinary sharing of one file in check. It cannot stop someone who changes the source, and the licence allows them to.

## Build it yourself

You need JDK 17 and the Android SDK (platform 36, build-tools 35). Set `JAVA_HOME` and `ANDROID_HOME`.

```bash
./gradlew :app:testDebugUnitTest   # unit tests
./gradlew :app:assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

On Windows, use `.\gradlew.bat`. The debug build installs as `app.pocketcalc.debug`, next to any release build. A build from source needs no activation and pairs with other such builds.

<details>
<summary><b>The release build with activation</b></summary>

<br>

Activation is on only in builds made with the website's public key:

```bash
./gradlew :app:assembleRelease -PactivationKey=VWh243tIPCHb3SsvE2+XGbKXjmgfdmskUGuoQJbcWDk=
```

</details>

<details>
<summary><b>How the code is laid out</b></summary>

<br>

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

</details>

<details>
<summary><b>The welcome animation</b></summary>

<br>

The first unlock after the app starts plays a full-screen ASCII animation once, the app's name (`space_name` in `strings.xml`) forms over it, and the chat opens by itself. A tap skips ahead.

- **Default:** a pair of eyes in a calm `%` field that open, look around, blink and settle on you, generated on the phone for its exact screen (`intro/DefaultWelcome.kt`). No real person's video is bundled.
- **Your own video:** picked during setup or later in Settings through the system photo picker (no storage permission). The first 4 seconds are decoded on the phone, shown whole and unzoomed with the rest of the page filled by the video's own background, previewed with a rotate option, and saved. Only the ASCII frames are kept, sealed with a non-exportable Keystore key; the video itself is never copied.

To preview the default on a laptop: `.\gradlew.bat :app:testDebugUnitTest --tests '*DefaultWelcomeTest*'`, then `python tools/render_preview.py app/build/welcome-preview` (needs `pygame`).

</details>

## Roadmap

| Part | Today | Next |
| --- | --- | --- |
| Vault | SQLCipher database, Quick Lock (code) and Full Lock (passphrase) | Key fragments with a recovery file, several vaults, duress decoy |
| Transport | Tor onion service, signed requests, durable outbox, warm link | |
| Pairing | One partner only, QR code, safety-number check | |
| Shared space | Moods, letters, notes, streaks, the shared pet | Calendar and dates |
| Location | Started by the owner, always ends, visible indicator, SOS | |
| Calls | Voice, direct or over Tor | Video |
| Mochi | 2D and 3D, physics, moods, on-device AI voice with fallback lines | Battery and daily use checks on more phones |
| Insights | Word lists | A small Tamil, English and Tanglish model on the phone, only if both agree |
| Security | | An audit from outside, before calling any of it secure |

## Credits

| | |
| --- | --- |
| **Author** | [Mithun Kumar](https://github.com/Mithunjagan) |
| **Contributor** | [Haripriyan R](https://github.com/haripriyanr) |
| **Publisher** | [SYNDRIX](https://www.syndrix.tech) |

## Licence

[GNU AGPL v3](LICENSE), as inherited from Crypto Pigeon. You may read, change and share the code under the same licence.
