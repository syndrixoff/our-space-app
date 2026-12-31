<a name="readme-top"></a>

<div align="center">

<img src="banner.svg" alt="Pocket Calc · Our Space: a private space for two, disguised as a calculator" width="100%">

<br>

![Platform](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Version](https://img.shields.io/badge/version-0.1%20alpha-FF9DB0?style=for-the-badge)
![License](https://img.shields.io/badge/license-AGPL--3.0-C6A2E8?style=for-the-badge)
![Audit](https://img.shields.io/badge/security%20audit-not%20yet-F29457?style=for-the-badge)

![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)
![Tor](https://img.shields.io/badge/Tor-v3%20onion%20services-7D4698?style=flat-square&logo=torproject&logoColor=white)
![Signal Protocol](https://img.shields.io/badge/Signal-PQXDH%20%2B%20Double%20Ratchet-3A76F0?style=flat-square&logo=signal&logoColor=white)
![SQLCipher](https://img.shields.io/badge/SQLCipher-4.20-0F766E?style=flat-square)
![llama.cpp](https://img.shields.io/badge/llama.cpp-b13605-black?style=flat-square)
![Filament](https://img.shields.io/badge/Filament-3D-FF6F00?style=flat-square)
![Tests](https://img.shields.io/badge/tests-279%20JVM%20%2B%208%20device-2EA44F?style=flat-square)

**[Features](#-features)** · **[Threat model](#-threat-model)** · **[Architecture](#-architecture)** ·
**[Security](#-security-in-depth)** · **[Mochi](#-mochi-the-shared-pet)** · **[Build](#-getting-started)** ·
**[Roadmap](#-roadmap)** · **[FAQ](#-faq)**

</div>

> The short version, the download and the launch film are in the [README](../README.md).

> [!WARNING]
> **Early development and not audited.** Don't rely on it yet for anything that truly has to stay secret. **In an
> emergency, call 112 directly:** the SOS button helps, but it isn't guaranteed to get through.

<details>
<summary><b>Table of contents</b></summary>

- [At a glance](#-at-a-glance)
- [Why it's different](#-why-its-different)
- [Screens](#-screens)
- [Features](#-features)
- [How it hides](#-how-it-hides)
- [Threat model](#-threat-model)
- [Architecture](#-architecture)
  - [Module map](#module-map)
  - [Two phones, no server](#two-phones-no-server)
  - [Pairing](#pairing)
  - [A message's journey](#a-messages-journey)
  - [A voice call](#a-voice-call)
  - [Unlocking](#unlocking)
  - [Wire protocol](#wire-protocol)
- [Security in depth](#-security-in-depth)
  - [Cryptography at a glance](#cryptography-at-a-glance)
  - [Where your data lives](#where-your-data-lives)
  - [Permissions](#permissions)
  - [Layers in detail](#layers-in-detail)
- [Mochi, the shared pet](#-mochi-the-shared-pet)
- [Performance](#-performance)
- [Tech stack](#-tech-stack)
- [Project layout](#-project-layout)
- [Getting started](#-getting-started)
- [Testing](#-testing)
- [Developer tools](#-developer-tools)
- [Status and known limitations](#-status-and-known-limitations)
- [Release history](#-release-history)
- [Roadmap](#-roadmap)
- [FAQ](#-faq)
- [Reporting a security problem](#-reporting-a-security-problem)
- [Credits and license](#-credits-and-license)

</details>

---

## 🧭 At a glance

To anyone else, Pocket Calc is a working calculator, or a notes app or a solar system explorer if you choose that disguise. Type the secret code,
press `=`, and it opens **Our Space**: a chat, a shared corner for the two of you, a live map, voice calls and a
virtual pet you raise together.

<table>
<tr>
<td align="center" width="25%"><h2>0</h2><sub>servers, accounts or phone numbers</sub></td>
<td align="center" width="25%"><h2>2</h2><sub>phones, paired once, nobody else</sub></td>
<td align="center" width="25%"><h2>2×</h2><sub>end-to-end encryption: Signal inside Tor</sub></td>
<td align="center" width="25%"><h2>2</h2><sub>factors on the vault: passphrase + hardware key</sub></td>
</tr>
<tr>
<td align="center"><h2>1.5B</h2><sub>parameter AI pet brain, on the phone</sub></td>
<td align="center"><h2>~1–2 s</h2><sub>per message on a warm Tor link</sub></td>
<td align="center"><h2>~27k</h2><sub>lines of Kotlin in 136 files</sub></td>
<td align="center"><h2>287</h2><sub>tests: 279 on the JVM, 8 on the phone</sub></td>
</tr>
</table>

- **No server.** Each phone runs its own Tor onion service and the phones talk to each other directly. No relay holds
  messages, and there's no push service or user directory.
- **Pair once.** Each app pairs with exactly one partner, by QR code in person or a pasted code from afar, and you
  confirm a 60-digit safety number.
- **Encrypted twice over.** Signal's Double Ratchet with post-quantum PQXDH, inside Tor's own end-to-end encryption.
  Everything on disk is in SQLCipher, behind a passphrase *and* a hardware-bound key.
- **AI on the phone.** Mochi the pet speaks through a fine-tuned 1.5B language model that runs on the phone
  (llama.cpp). It never needs a network connection and never logs anything.

## 🤔 Why it's different

| | Usual chat app | **Pocket Calc** |
| --- | :---: | :---: |
| Needs a phone number or account | Yes | **No** |
| Messages pass through a company's servers | Yes | **No**: phone to phone over Tor |
| Shows up as a chat app on the home screen | Yes | **No**: a calculator, or notes |
| Your network sees who you talk to | The server's address | **Only that Tor is in use** |
| Notifications show names and text | Usually | **Never**: a line the disguise could send |
| Built for | Everyone | **Exactly two people** |
| A pet you raise together, with an AI that never leaves the phone | No | **Yes** |

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 📱 Screens

<p align="center">
  <img src="ui_now.png" alt="Every screen of the app, drawn from its own code with made-up names" width="760">
</p>

<p align="center"><sub>Drawn from the app's own code (real texts, colours, fonts and artwork). These are not screenshots,
and every name and message in them is made up.</sub></p>

## 💬 Features

<table>
<tr><td valign="top" width="50%">

### 💬 Chat
- Text, photos, voice messages (Opus), replies, double-tap hearts
- `*bold*` `_italic_` `~strike~` `` `mono` `` formatting
- Online, typing and seen, shared both ways or not at all
- **Disappearing mode** 👻: kept in memory only, never on disk, and gone a set time after it's read
- **Word magic**: "love you", "good night", a hug… start a small animation, worked out on the phone
- "Thinking of you" heartbeat: two soft buzzes in their pocket
- Import old history from **WhatsApp** (`.txt`/`.zip`) or **Instagram** (`.zip`/`.json`)

### 📞 Calls
- Voice calls set up end-to-end encrypted, Opus at 20 ms
- **Direct mode** (off unless turned on in Settings): UDP straight between the phones when the networks allow it (about 0.1 s each way)
- **Tor fallback**: over the onion link when they don't (0.5 to 2 s each way)
- The call screen shows which one is in use

</td><td valign="top" width="50%">

### 💞 Us
- Days together, counted in big brush numbers
- A question a day: your answer stays hidden until your partner answers too
- How you feel today, and a 30-day mood strip for each of you
- Dates that matter, a shared photo album, a bucket list, This or That
- **"Open when" letters**: sealed until a day you choose
- **Mood insights** (opt-in, both partners): one gentle daily summary, worked out on the phone, in English,
  Tanglish, Tamil script and emoji

### 📍 Map and SOS
- Live location for a set time only, with a Stop button the whole time
- A world map in the app itself (zoom 0 to 3), so it never comes up empty offline; you show on it as a glowing light, also before pairing
- OpenStreetMap tiles fetched **only through Tor** and cached in the encrypted database
- **SOS**: hold the button; goes to the front of the queue, sounds an alarm on the partner's phone, and sends a **plain
  SMS backup** if Tor hasn't delivered it within 15 s

</td></tr>
<tr><td valign="top">

### 🐰 Mochi
- Adopted together, cared for together, and growing as you both look after her
- Hand-animated 2D or real-time 3D (Filament), with spring physics
- Pat, stroke, tickle, hug, pick up and throw her
- Talks with an **on-device AI brain**, with checked built-in lines as backup
- Notices the chat's mood (never your words) and never takes sides
- Hide notes with her for your partner to find

</td><td valign="top">

### 🛡️ Protection
- Calculator, Notes or solar system disguise, switched from Settings
- Quick Lock (code) and Full Lock (passphrase)
- **Lock after**: at once, or 1 or 5 minutes after the screen goes off. Leaving the app always locks it at once
- **Lock when put down**: lay the phone flat and still and it's a calculator again
- **Catch who's peeking** (opt-in): 3 wrong tries take a front-camera photo for your partner
- **Panic code**: a second code that erases everything at once and leaves only the disguise
- **Move to a new phone** beside this one by QR code, over shared Wi-Fi or Bluetooth, without pairing again
- **Encrypted backup** file that opens only with this app, your passphrase and your code
- In-app camera: photos never reach the gallery

</td></tr>
</table>

## 🎭 How it hides

| Layer | What an outsider sees |
| --- | --- |
| Launcher | A calculator icon named "Calculator". The owner can switch to a Notes or solar system disguise (`<activity-alias>`, no reinstall). |
| Opening it | A fully working calculator. The secret code (6 to 12 digits) then `=` opens the private space. In Notes, saving a note titled with the code does the same. |
| Wrong codes | Nothing visible: it carries on as a calculator. After 5 wrong codes in a row it does a Full Lock in the background. |
| Recents and screenshots | A blank thumbnail named after the disguise (`FLAG_SECURE`). Screenshots and screen recording are blocked. |
| Notifications | Worded as the disguise, with no name and no message text: a short line such as a calculator might send, different for morning, afternoon and evening. Tapping one opens the cover. |
| Keyboard | Fields ask for no personalised learning (`IME_FLAG_NO_PERSONALIZED_LEARNING`) and have no autofill type, so no keyboard or password manager learns or saves them. |
| Backups | Android cloud backup and device-to-device transfer are disabled for all app data. |
| Leaving the app | Always drops back to the cover screen. Putting the phone down flat does too. |
| Photos | Never written to the gallery or to any plain file. EXIF data is dropped: every photo is re-encoded. |

The secret code is a door, not a lock. Only an HMAC-SHA256 of it is stored, keyed by a non-exportable Android Keystore
key. The real protection is the vault passphrase behind it.

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 🎯 Threat model

What the app is built to stand up to, and what it can't. Read both columns before trusting it with anything.

<table>
<tr><th width="50%">✅ Designed to protect against</th><th width="50%">❌ Does not protect against</th></tr>
<tr><td valign="top">

- **Someone picking up or borrowing your phone**: they find a calculator, blank recents, notifications that say
  nothing, and the app locks itself when the phone is put down.
- **Someone guessing the code**: wrong codes do nothing visible; 5 in a row lock the vault fully. With the opt-in peek
  alert, your partner gets their photo.
- **A copy of the app's files** (a backup tool, a forensic copy of a locked phone): the vault is sealed with a key that
  never leaves the phone's Keystore, and the database needs the passphrase too.
- **Your Wi-Fi, ISP or carrier reading or linking your messages**: they see Tor traffic, not who you talk to or what
  you say.
- **A hacked or subpoenaed server**: there isn't one.
- **Recorded traffic being broken later by a quantum computer**: session setup uses PQXDH with Kyber-1024.
- **A stranger sending to your onion address**: every request must be signed by your partner's pinned device key, or
  it's turned away before anything is decrypted.

</td><td valign="top">

- **Malware, a rooted phone or a compromised Android**: anything that can read the app's memory while it's open can
  read your messages.
- **Being forced to unlock**: there's no decoy vault yet (it's on the [roadmap](#-roadmap)).
- **Your partner**: they see what you send. Screenshots are blocked, but a second camera isn't.
- **Seeing that you use Tor**: the app doesn't use bridges yet, so your network can tell Tor is running (not why).
- **The SOS SMS backup**: plain SMS, readable by the carrier. It says only "SOS" and the location, never the app.
- **Your IP address in calls**: calls are direct unless you choose Tor in Settings, and your partner's phone learns it. Calls over Tor don't reveal it.
- **Forgetting the passphrase**: there's no recovery. Nothing can open the vault without it.
- **Bugs**: it hasn't been audited.

</td></tr>
</table>

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 🏗️ Architecture

### Module map

```mermaid
flowchart TB
    subgraph UI["UI · Jetpack Compose"]
        cover["disguise/<br/>calculator · notes · solar system cover"]
        screens["ui/<br/>chat · us · map · calls · settings"]
        pet["pet/ + pet3d/<br/>Mochi 2D and 3D"]
    end
    subgraph Core["Features"]
        messenger["chat/Messenger<br/>outbox · receipts · live status"]
        together["together/<br/>questions · letters · moods"]
        calls["call/<br/>CallSession · DirectPath · Opus"]
        loc["location/ + map/<br/>sharing · SOS · OSM tiles"]
    end
    subgraph Keys["Keys and storage"]
        signal["chat/Protocol + SignalStore<br/>libsignal: PQXDH + Double Ratchet"]
        vault[("data/Vault + Session<br/>SQLCipher · Argon2id · Keystore")]
        crypto["crypto/<br/>AES-GCM · HKDF · Ed25519 · padding"]
    end
    subgraph Net["Transport"]
        tor["transport/TorTransport<br/>libtor · v3 onion · Unix sockets"]
        auth["transport/PeerAuth + NonceJournal<br/>signed requests · replay guard"]
    end
    brain["cpp/pet_llm.cpp<br/>llama.cpp over JNI"]

    cover -->|"code + ="| screens
    screens --> messenger & together & calls & loc & pet
    together --> messenger
    pet --> messenger
    pet --> brain
    messenger --> signal --> vault
    signal --> crypto
    messenger --> tor
    calls --> tor
    loc --> tor
    tor --> auth
```

### Two phones, no server

```mermaid
flowchart LR
    subgraph A["Phone A"]
        A_UI["Our Space UI"] --> A_M["Messenger<br/>Signal ratchet + outbox"]
        A_M --> A_T["Tor (libtor process)<br/>v3 onion service"]
        A_DB[("SQLCipher vault")] --- A_M
    end
    subgraph B["Phone B"]
        B_T["Tor (libtor process)<br/>v3 onion service"] --> B_M["Messenger<br/>Signal ratchet + outbox"]
        B_M --> B_UI["Our Space UI"]
        B_DB[("SQLCipher vault")] --- B_M
    end
    A_T <-->|"Tor network<br/>signed requests, Signal envelopes"| B_T
    A_M -.-|"calls: direct UDP<br/>(when possible)"| B_M
    A_M -.->|"SOS backup: plain SMS"| SMS(["Partner's SIM"])
```

### Pairing

One scan is enough. The code in the QR is small (about 100 bytes); the full keys travel over Tor and must match the
fingerprint the code carries.

```mermaid
sequenceDiagram
    autonumber
    actor Alex
    participant PA as Alex's phone
    participant PB as Sam's phone
    actor Sam
    PA->>PA: Pair screen open: shows a QR with the PairCode (onion address, device id, invite fingerprint)
    Sam->>PB: scans Alex's QR, or pastes the code
    PB->>PA: POST /p2p/v1/pair over Tor: PairRequest naming Alex's device id, with Sam's signed Invite and name
    PA->>PA: Pair screen open? No partner yet? Signed by the key inside Sam's invite?
    PA-->>PB: waiting, with Alex's full signed Invite
    PB->>PB: invite matches the QR fingerprint? Pin Alex and build the Signal session
    PA->>Alex: Sam wants to pair
    Alex->>PA: accept
    PA->>PA: pin Sam and build the Signal session
    PA->>PB: POST /p2p/v1/pair: accepted, with Alex's name
    Note over Alex,Sam: Both compare the 60-digit safety number. Nothing can be sent until it's confirmed.
```

### A message's journey

```mermaid
sequenceDiagram
    autonumber
    participant UA as Our Space (A)
    participant MA as Messenger A
    participant VA as Vault A
    participant T as Tor network
    participant MB as Messenger B
    participant VB as Vault B
    UA->>MA: send "good night"
    MA->>MA: pad to a multiple of 256 bytes
    MA->>VA: one transaction: ratchet step + ciphertext into the outbox
    loop until acknowledged, the same bytes every time
        MA->>T: POST /p2p/v1/envelopes, Ed25519-signed (sender, time, nonce, method, path, body)
        T->>MB: through B's onion service, into a Unix socket
        MB->>MB: known path? pinned sender? signature? within ±10 min? new nonce? under the rate limit?
        MB->>VB: one transaction: decrypt, store, mark the envelope seen
        MB-->>MA: accepted
    end
    MA->>VA: drop from the outbox, mark sent
    Note over MA,MB: Only an SOS may jump the queue. A resent envelope is acknowledged again but never shown twice.
```

### A voice call

```mermaid
sequenceDiagram
    autonumber
    participant A as Caller
    participant B as Callee
    A->>B: CallOffer inside Signal, with a fresh call key
    B->>A: opens a Tor stream to the caller's onion: POST /p2p/v1/call (signed)
    Note over A,B: Opus frames every 20 ms, each sealed with AES-GCM under the call key (nonce = direction + counter)
    A-)B: its own addresses, inside the encrypted stream
    B-)A: its own addresses
    par both at once
        A-)B: sealed UDP probes
    and
        B-)A: sealed UDP probes
    end
    alt the probes get through
        A->>B: audio moves to direct UDP (about 0.1 s each way)
    else carrier NAT blocks them
        A->>B: audio stays on Tor (0.5 to 2 s each way)
    end
    A->>B: CallEnd inside Signal
```

### Unlocking

```mermaid
flowchart TD
    Cover["Calculator / Notes cover"] -->|"code + ="| Check{"HMAC matches?<br/>(Keystore key)"}
    Check -->|no| Cover
    Check -->|"yes, vault key in memory<br/>(Quick Lock)"| Space["Our Space"]
    Check -->|"yes, after restart or<br/>Full Lock"| Pass["Passphrase"]
    Pass --> Seal["Vault file unsealed with a<br/>non-exportable Keystore key"]
    Seal --> Argon["Argon2id 64 MiB × 3<br/>→ HKDF → unwrap data key"]
    Argon --> Space
    Space -->|"leave app / put phone down"| Cover
```

### Wire protocol

Each phone serves exactly four paths on its onion address. Anything else gets `404`, and a request that isn't signed by
the pinned partner gets `403` before anything is decrypted.

| Path | Carries | Accepted from |
| --- | --- | --- |
| `POST /p2p/v1/envelopes` | Signal envelopes: every message type below | the pinned partner |
| `POST /p2p/v1/ping` | the warm-link keep-alive and live status | the pinned partner |
| `POST /p2p/v1/call` | opens a live, sealed audio stream | the pinned partner |
| `POST /p2p/v1/pair` | pairing requests and answers | anyone holding the QR code, only while the Pair screen is open and the app is unpaired |

Every request carries `x-pc-sender`, `x-pc-time`, `x-pc-nonce` and `x-pc-signature`: an Ed25519 signature over the
sender, time, nonce, method, path and exact body. Bodies are capped at 768 KiB.

<details>
<summary><b>Message types inside the Signal envelope</b> (<code>chat/Wire.kt</code>)</summary>

| Type | What it is |
| --- | --- |
| `Text` | a chat message, with an optional reply |
| `Media` | a photo or voice message (size, duration, waveform) |
| `Delivered` | a delivery receipt |
| `Location` / `LocationStop` | a live position until a set time / stop and forget it |
| `Sos` | an SOS, with the position if there is one |
| `Pet` | a care event for Mochi (both phones replay the same events) |
| `Shared` | an "Us" item: answers, moods, dates, letters, the bucket list, This or That, hearts, heartbeats, insights |
| `Vanish` / `VanishRead` | a disappearing message / it was read, start the timer |
| `CallOffer` / `CallEnd` | call setup with a fresh key / hang up |

Unknown types are acknowledged and ignored, so an older app doesn't choke on a newer one.

</details>

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 🔐 Security in depth

### Cryptography at a glance

| Job | Primitive | Parameters | Where |
| --- | --- | --- | --- |
| Session setup | PQXDH (X25519 + **Kyber-1024**) | signed EC prekey + post-quantum prekey | `chat/Protocol.kt` |
| Messages | Signal Double Ratchet (libsignal 0.110.0) | padded to a multiple of 256 bytes | `chat/`, `crypto/EnvelopePadding.kt` |
| Request authentication | Ed25519 | ±10 min clock window, nonces journaled for 20 min | `transport/PeerAuth.kt`, `NonceJournal.kt` |
| Passphrase | Argon2id → HKDF | 64 MiB, 3 passes, 16-byte salt | `data/Vault.kt` |
| Vault file seal | AES-GCM | non-exportable Android Keystore key | `data/Vault.kt` |
| Database | SQLCipher 4 | 256-bit random data key | `data/MessageStore.kt` |
| Secret code | HMAC-SHA256 | non-exportable Keystore key | `disguise/SecretCode.kt` |
| Backups | Argon2id → SQLCipher | 64 MiB, 6 passes, over passphrase + code | `data/Backup.kt` |
| Call audio | AES-GCM per frame | nonce = direction + counter | `call/` |
| Identity check | Signal safety number | 60 digits | `chat/Protocol.kt` |
| Supply chain | SHA-256 pins | llama.cpp source, the model file | `cpp/CMakeLists.txt`, `PetModelFile` |

### Where your data lives

| Data | Where | Protected by |
| --- | --- | --- |
| Messages, photos, voice, "Us", Mochi's events and memory, Signal sessions, the outbox, the onion key, map tiles | one SQLCipher database | the data key, wrapped by the passphrase *and* sealed by the Keystore |
| The data key | memory, while Quick Locked | wiped on Full Lock, restart, or 5 wrong codes |
| Disappearing messages | memory only | gone after the timer, 24 h unread, a Full Lock or a restart |
| The secret code | only an HMAC of it | a non-exportable Keystore key |
| Mochi's model (`.gguf`) | app-private storage | checked against its SHA-256; it holds nothing personal |
| A backup | the file you choose | Argon2id over passphrase + code; no header, no keys inside |
| Anything in Android cloud backup | nothing | backup and device transfer are switched off |

### Permissions

| Permission | Used for |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Tor, and noticing when the network changes |
| `CAMERA` | scanning the pairing QR, the in-app camera, the opt-in peek photo |
| `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS` | voice messages and calls |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | live location you start yourself, and SOS |
| `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE` | moving to a new phone when the two share no Wi-Fi; asked for only then |
| `SEND_SMS` | the SOS backup SMS, nothing else |
| `POST_NOTIFICATIONS`, `VIBRATE` | disguised notifications, the heartbeat buzz, the SOS alarm |
| `FOREGROUND_SERVICE` (`remoteMessaging`, `location`, `microphone`), `WAKE_LOCK` | delivery while unlocked, location sharing, calls |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | asking Android not to cut the Tor link |

**Never asked for:** contacts, call log, photos or storage, background location, accounts, Google Play services.

### Layers in detail

<details>
<summary><b>At rest: the vault</b></summary>

- **Data key**: 256 bits. It encrypts one SQLCipher database holding messages, media, Signal state, the pet's memory,
  the outbox and cached map tiles.
- **Two factors**: the passphrase (Argon2id, 64 MiB and 3 passes, then HKDF) wraps the data key, *and* the whole vault
  file is sealed again with an AES-GCM key that never leaves the Android Keystore (secure hardware where the phone has
  it). A copy of the file is useless off the phone, and the phone is useless without the passphrase.
- **Quick Lock**: leaving the app keeps the key in memory, so the code is enough. **Full Lock** (from Settings, a
  restart, or too many wrong codes) wipes it.
- **At least 12 characters**, 6 of them different, and none of the best-known passwords. Older, shorter passphrases keep working.
- **Throttled guessing**: after 3 wrong passphrases, each try waits twice as long as the one before, up to 5 minutes.
  The wait is measured on uptime, so changing the clock or restarting the phone doesn't skip it.
- **Backups** (`data/Backup.kt`): a 16-byte salt and an SQLCipher database keyed by Argon2id (64 MiB, 6 passes) over
  the passphrase and the code. There is no header and nothing that says what the file is. It holds history only, no
  keys: on a new phone you pair again, then restore. With both phones at hand, a move (`move/`) takes everything instead.

</details>

<details>
<summary><b>Pairing</b></summary>

- The QR code holds a ~100-byte **PairCode**: the onion address, the device id, and a SHA-256 fingerprint of the full
  signed **Invite**.
- The scanning phone sends a **PairRequest** over Tor. The other phone accepts it only while its Pair screen is open
  and it has no partner, and only if the request names its device id and is signed by the key inside the invite it
  carries. One request at a time: a second phone can't slip in over the first.
- The invite carries the onion address, an Ed25519 device key, the Signal identity and two prekeys: a signed EC
  prekey and a **Kyber-1024** post-quantum prekey. The device key signs the whole invite, and the identity signs
  each prekey. Once used for pairing, both prekeys are replaced; the old ones are deleted a week later, so a late first
  message can still be read.
- Both people compare a **60-digit safety number**. Nothing can be sent until it's confirmed. If the partner's identity
  key ever changes, sending stops again until the number is checked again.

</details>

<details>
<summary><b>Transport: Tor without a single listening port</b></summary>

- The app runs and controls its own `libtor` process, taken from the Tor Project's Android package (binary only)
  through a cookie-authenticated control port.
- It keeps a persistent v3 onion service for receiving; its key lives in the vault, so the address never changes.
  Sending goes over SOCKS, with the onion name sent as a domain and never through system DNS.
- **Nothing listens on the network, not even loopback.** Tor's SOCKS port, its control port and the onion inbox are
  Unix sockets in the app's private folder, so other apps can't find them, connect to them or tell that Tor is
  running. Map tiles go over TLS driven by hand (`TlsStreams.kt`), because no `SSLSocket` can wrap a Unix socket.
- **Every request is authenticated** (`PeerAuth.kt`): an Ed25519 signature over the sender id, time, a random nonce,
  the method, the path and the exact body. Requests outside a ±10-minute clock window are refused. Nonces are
  journaled across restarts so a request can't be replayed (`NonceJournal.kt`), and token-bucket rate limits apply.
  Anything else is turned away before anything is decrypted.
- **Warm link**: a ping every 75 s keeps a circuit open, so a message takes about 1 to 2 s. The first contact after
  starting can take up to a minute.
- **Background delivery** runs as a foreground service while the vault is unlocked. There is no push server: after
  a Full Lock or a restart, the partner's phone queues and retries.

</details>

<details>
<summary><b>Messages</b></summary>

- **libsignal**: PQXDH session setup, then the Double Ratchet. Its records are kept opaque inside the vault.
- **Length hiding**: every payload is padded to a multiple of 256 bytes before encryption (`EnvelopePadding.kt`).
- **Durable outbox**: the ratchet step and the ciphertext are committed in one database transaction, then the
  ciphertext is retried byte for byte until the partner acknowledges it. Order is first in, first out, and only an SOS
  jumps the queue (`OutboxOrder.kt`).
- **Exactly once**: each envelope is decrypted, stored and marked seen in one transaction before it's acknowledged.
  A resent envelope is acknowledged again but never shown twice.
- **Disappearing messages** (`VanishRoom.kt`) live in memory only. They have no database, no files and no log, and
  nothing that reads the chat ever sees them (the pet, moods, word magic, the album, backups). They go a set time after
  being read, after 24 hours if never read, and at once on a Full Lock, a restart, or when Android closes the app.

</details>

<details>
<summary><b>Calls</b></summary>

- The offer, with a fresh call key, travels inside Signal. The callee opens a Tor stream to the caller's onion
  service.
- Each audio frame is also sealed with AES-GCM under the call key. The nonce is the direction plus a counter, so
  frames can't be replayed, reordered or reflected, even if the Tor layer failed.
- **DirectPath** (`call/DirectPath.kt`): the phones swap their addresses inside the call's encrypted stream, then send
  sealed probes to each other at the same time to open their firewalls (this works on mobile IPv6; two IPv4 phones
  behind carrier NAT usually stay on Tor). Datagrams use their own nonce space and are dropped unless they
  authenticate and are newer than the newest seen.
- **Direct or Tor** (`call/RouteDeal.kt`): each phone says what its owner chose. The call goes direct if both chose that. If
  only one did, it stays on Tor and the person on Tor is asked. Their phone's address isn't looked up or sent before a yes.
- **Video** (`call/CallVideo.kt`): H.264 in pieces of about 1,100 bytes, sealed like the voice. Over Tor the pictures are
  smaller and fewer, and only a few are on their way at a time so the voice isn't held up.
- **Trade-off:** in direct mode your partner's phone learns your IP address.

</details>

<details>
<summary><b>Location, SOS and peeking</b></summary>

- Location sharing is started only by the owner and always ends at a set time, with a notification and a Stop button
  the whole time. When it stops, the partner's phone is told to forget the position. It uses Android's location
  service only, with no Google Play services.
- If an SOS isn't delivered over Tor within 15 s, an **SMS** goes too, with only "SOS" and the location. The carrier
  can read SMS, so it never names the app.
- **Catch who's peeking** (`media/PeekAlert.kt`, off by default): 3 wrong codes or passphrases within 10 minutes
  take one front-camera photo. It's sealed with the device key at once and goes to the partner straight away if the
  vault is open in memory, otherwise at the next unlock. After that it stays quiet for 10 minutes. Android's green
  camera dot still shows, and no app can hide that.
- **Put-down lock** (`data/PutDown.kt`): the accelerometer only, no permission. The phone must have been held, then
  lie flat and stiller than a hand can hold it for 30 s, 1 min or 5 min, as chosen (at least 60 s with the keyboard open), with the screen untouched for
  that long. When in doubt, it doesn't lock.

</details>

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 🐰 Mochi, the shared pet

Mochi is a bunny the two of you adopt together. Her state is **never stored**: both phones replay the same shared,
end-to-end encrypted events in the same order and arrive at the same pet. She grows as you care for her, with daily
goals, streaks and love points.

```mermaid
flowchart LR
    Baby["🐣 Baby<br/>level 1"] --> Kid["🐰 Kid<br/>level 4"] --> Teen["✨ Teen<br/>level 9"] --> Adult["💞 Adult<br/>level 18"]
```

### Body: 2D and 3D

- **2D engine** (`pet/BunnyMotion.kt`, `BunnyActs.kt`): planned moves with wind-up and settle, springs for squash, ears
  and tail, blinks, gaze, breathing, fidgets, 15 animations, rare moments (about 1 in 30), and idle activities that
  suit the hour, her energy and her mood.
- **3D** (`pet3d/`): `mochi.glb` from Blender, drawn by **Filament** with gltfio clips for jump, wave, eat, sleep and
  dance. The 2D engine's pose drives her bones, so 2D and 3D act alike. Custom spring physics at a fixed 60 Hz move the
  ears, tail and scarf, driven by her own motion and the phone's tilt. Shake the phone hard and she gets dizzy.
- **Touch** (`ui/PetTouch.kt`): pat, stroke, belly tickle, poke, ear flick, hold to hug, pick up and drag, throw. She
  bounces off the edges, lands upright, shakes it off and hops home. Touch never waits for the AI.
- **SOS calm**: for 30 minutes around an SOS she stays calm, does no tricks, and says only SOS lines. An SOS never
  reaches the model.

### Voice: an on-device language model

```mermaid
flowchart LR
    E["Event<br/>(fed, hugged, a message…)"] --> M["Move plays at once"]
    E --> P["Prompt JSON<br/>pet, state, time, names,<br/>chat mood, memory"]
    P --> L["llama.cpp (JNI)<br/>Qwen2.5-1.5B fine-tune<br/>Q4_K_M + GBNF grammar"]
    L -->|"streamed tokens"| R{"PetRules<br/>grounded? fits state?<br/>not a repeat? no blame?"}
    R -->|pass| S["Words typed out,<br/>a sentence at a time"]
    R -->|"fail, 7 s or no brain"| F["Built-in line"]
    F --> S
```

- **Model**: Qwen2.5-1.5B-Instruct, LoRA fine-tuned on 1,560 written moments (`tools/pet_training/`), quantized to
  Q4_K_M (~940 MB). It replies only in JSON (`say`, `mood`, `anim`, `emote`), and a GBNF grammar makes any other
  output impossible.
- **Runtime** (`cpp/pet_llm.cpp`): llama.cpp **b13605**, pinned by SHA-256. It's built as a library only, with one
  CPU backend per Android CPU generation chosen at runtime. The system prompt stays in the KV cache between replies,
  and its threads run at background priority so drawing always comes first. Logging is switched off in llama.cpp and
  ggml, and the couple's words are wiped from freed memory (best effort).
- **Guard rails** (`PetRules`, `PetLines`): every reply is checked against the input. She may not claim facts the
  prompt doesn't hold, be "sleepy" when she isn't, repeat a recent or disliked line, claim to know you're okay, or
  call anything a fight or blame anyone. Anything that fails is replaced with a built-in line.
- **Chat mood** (`pet/ChatMood.kt`): one word (tense, low, loving or cheerful), worked out on the phone from the
  *feelings* in the last hour's messages. **No message text ever reaches the model.** She notices when things turn
  tense and when you make up, and she never takes sides. It can be switched off.
- **Memory** (`PetMemory`, `PetKeeper`): what she has learned about you two, your nicknames and how you rated her
  lines, all inside the vault. "Forget everything" wipes it.
- **Lifecycle** (`PetModelHost`): the model loads when her screen opens, only on a phone with at least 6 GB of RAM
  and only if there's room right then (awake, she takes about 2 GB). It unloads a minute after the screen closes, or
  at once when memory runs low. Without it she uses her built-in lines.

> [!NOTE]
> The `.gguf` model is **not in this repository** (it's far over GitHub's 100 MB file limit, and `*.gguf` is
> gitignored). The app checks the file against `PetModelFile.SHA256` before using it. Build a complete APK with
> `-PwithBrain`, or push the file to a phone with `tools/push_pet_model.ps1` (see [Getting started](#-getting-started)).

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## ⚡ Performance

Measured on a **vivo V2422** (Snapdragon 695), unless noted.

| What | Result |
| --- | --- |
| A message, warm Tor link | about 1 to 2 s |
| First contact after starting | up to about a minute |
| Voice, direct mode | about 0.1 s each way |
| Voice, over Tor | 0.5 to 2 s each way |
| Mochi in 3D while the brain talks | about 57 fps |
| Touch to next frame | about 11 ms (slowest 74 ms) |
| Leaving and reopening 20 times | no memory growth |
| Brain awake | about 2 GB of RAM; the model file is about 940 MB |
| APK | about 34 MB (update), about 1 GB (complete, with the brain) |

## 🧰 Tech stack

| Area | Library / tool | Version |
| --- | --- | --- |
| Language, UI | Kotlin, Jetpack Compose (Material 3) | 2.5.0, BOM 2026.09.00 |
| Build | Android Gradle Plugin, NDK, CMake | 9.5.3, 30.0.16248370, 4.5.2 |
| End-to-end encryption | libsignal (`libsignal-android`) | 0.110.0 |
| Database | SQLCipher for Android | 4.22.0 |
| Primitives | BouncyCastle (Argon2id, Ed25519); AES-GCM and HMAC from the platform | 1.87 |
| Transport | Tor (`tor-android`, native binary only) | 0.4.9.18.1 |
| 3D | Filament + gltfio | 1.75.1 |
| On-device AI | LiteRT-LM (LFM models); llama.cpp (built from source, hash-pinned) | 0.21.0; b13605 |
| Camera, QR | CameraX, ZXing core | 1.7.0, 3.6.0 |
| Fonts | Nunito, Caveat Brush (SIL OFL, `third_party/`) | |

SDK: `minSdk 26`, `targetSdk 36`, `compileSdk 37.2`. ABIs: `arm64-v8a` (phones) and `x86_64` (emulator only).

## 🗂️ Project layout

```
app/src/main/kotlin/app/pocketcalc/
  MainActivity.kt          setup → cover → private space; the app gate
  crypto/                  AES-GCM, HKDF, Argon2id, Ed25519, Keystore device key, envelope padding
  disguise/                launcher aliases, secret code, put-down lock
    calculator/  notes/    the two cover screens (the calculator really works)
  data/                    vault, session (Quick/Full Lock), message store, backup, guards, peek watch, put-down
  pairing/                 PairCode, signed Invite, PairRequest
  transport/               Tor process and onion service, peer auth, nonce journal, TLS over Unix sockets
  chat/                    messenger, Signal protocol and store, wire format, outbox order, disappearing messages
  call/                    call signalling, Tor call session, direct UDP path, Opus audio
  location/  map/          live location, SOS SMS, OSM tiles over Tor, map rendering
  media/                   photos, voice messages, peek alert
  together/                "Us": questions, letters, dates, moods, insights, word magic, touches
  importing/               WhatsApp and Instagram history parsers
  background/              delivery service, disguised notifications
  pet/                     Mochi: state, 2D art and motion, brain bridge, rules, memory, lines, chat mood
  pet3d/                   Mochi in 3D: Filament stage, actor, rig, spring physics
  ui/                      every screen, theme, motion and physics helpers
app/src/main/cpp/          pet_llm.cpp (JNI bridge to llama.cpp) and its CMakeLists
app/src/main/assets/pet/   mochi.glb, SVG art, pet_prompt.json (prompt, grammar, sampling, built-in lines)
app/src/debug/             Bunny lab, speed test, 3D/battery/voice tests, Tor self-test (debug builds only)
app/src/test/              JVM unit tests (plus the pet's training-set generator)
app/src/androidTest/       on-device tests: pet model, speaker, backup, queues, what's stored
tools/                     model push, phone test scripts, preview renderers, pet training pipeline
docs/                      banner, screen overviews, guides, design files
```

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 🚀 Getting started

### Just want to use it?

Follow [`share/HOW-TO-INSTALL-AND-PAIR.md`](../share/HOW-TO-INSTALL-AND-PAIR.md), the guide given to testers. It covers
which APK to use, battery settings, pairing in person or from afar, and the safety number.

> [!IMPORTANT]
> Update by installing the new APK **over** the old one. Uninstalling first deletes every chat. There is no copy
> anywhere else unless you made a backup.

### Building from source

**Requirements:** a JDK (21 to 25), Android SDK (platform 37.2, build-tools 37) and NDK `30.0.16248370` (both
installable from the SDK Manager), and CMake `4.5.2` or newer with Ninja on your PATH. Set `JAVA_HOME` and `ANDROID_HOME`. The first build downloads llama.cpp and
checks its hash, and needs internet.

```powershell
.\gradlew.bat :app:assembleDebug        # app\build\outputs\apk\debug\app-debug.apk  (app.pocketcalc.debug)
.\gradlew.bat :app:assembleRelease      # minified release; unsigned unless -PreleaseSigning is given
```

On macOS or Linux, use `./gradlew` instead.

The debug build installs as **`app.pocketcalc.debug`**, next to any release build, with its own data. It adds a
separate **Bunny lab** launcher icon.

### Build properties

| Property | What it does |
| --- | --- |
| `-PreleaseSigning=<file.properties>` | Signs the release with `storeFile`, `storePassword`, `keyAlias`, `keyPassword` from that file. The key never lives in the repo. |
| `-PwithBrain=<folder>` | Bundles the `.gguf` model in that folder: the **complete** APK (about 1 GB) for a first install. Without it you get the small **update** APK (about 34 MB), and a phone that already unpacked the brain keeps it. |
| `-PreleaseTest=true` | Builds the release as `app.pocketcalc.rtest`, to try it on a phone next to the real app. |
| `-PallowScreenshots=true` | Debug only: allows screenshots, for checking the UI on a device. Never on by default, and never in release. |

```powershell
# A signed, complete release with the brain inside
.\gradlew.bat :app:assembleRelease -PreleaseSigning=D:\keys\release.properties -PwithBrain=D:\couple-app\test_model
```

### Putting the brain on a phone without rebuilding

```powershell
.\tools\push_pet_model.ps1 -Debug                         # for app.pocketcalc.debug
.\tools\push_pet_model.ps1 -Debug -Serial emulator-5554   # when more than one device is connected
```

The app moves the file into private storage, checks its SHA-256, and deletes the pushed copy.

## 🧪 Testing

```powershell
.\gradlew.bat :app:testDebugUnitTest                                  # all JVM unit tests
.\gradlew.bat :app:testDebugUnitTest --tests '*PetSpeakerTest*'       # one class
```

On-device tests run against the **debug** app. Install over the existing app and run the tests with `am instrument`,
so the app's data is kept (Gradle's `connectedDebugAndroidTest` uninstalls the app afterwards, which wipes it):

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb shell am instrument -w -e class app.pocketcalc.pet.PetSpeakerDeviceTest app.pocketcalc.debug.test/androidx.test.runner.AndroidJUnitRunner
```

The logic is kept free of Android where it can be (*"No Android here"* in the KDoc), so most of it runs as plain JVM
tests: crypto, vault, pairing, peer auth, the protocol, the outbox and vanish rooms, importers, the calculator, the
put-down and peek detectors, the pet's rules, speaker, memory and physics, and the UI physics.

| Suite | Files | Tests |
| --- | ---: | ---: |
| JVM unit tests (`app/src/test`) | 41 | 279 |
| On-device tests (`app/src/androidTest`) | 5 | 8 |

Two test classes run only when asked to: `PetTrainingSet` (with `PET_TRAIN_DIR` set) and `BigBrainTrial` (with
`PET_SERVER` set).

## 🛠️ Developer tools

<details>
<summary><b>Bunny lab</b> (debug builds only)</summary>

A separate launcher entry with Mochi on her own: a button for every move, mood and rare moment, sliders for every
spring, slow motion, a fake tilt for the emulator, and the same touches as her real screen. It never touches the vault
or the network. It can be driven from `adb`:

| Extra | Runs |
| --- | --- |
| `--ez voice true` | 10 AI replies, timed (logcat `MochiVoice`, numbers only) |
| `--ei soak 600` | fps, pauses and memory once a minute for 600 s (`MochiSoak`) |
| `--ez battery true` | battery current, 2D vs 3D idle, after you unplug (`files/mochi_battery.txt`) |
| `--ez tortest true` | the Tor transport end to end on this phone (`TorSelfTest.kt`) |

It also has a speed test for the model (threads × mmap/RAM, stalls detected) and a 3D framing test.

</details>

<details>
<summary><b>Scripts in <code>tools/</code></b></summary>

| Script | Purpose |
| --- | --- |
| `push_pet_model.ps1` | Push the `.gguf` to a device over adb |
| `pet_phone_quick.sh` | 10-minute on-phone run: install, model check, thread timing, 20 sample replies |
| `pet_phone_tests.sh` | Longer on-phone timing (2/4/6 threads) and 20 checked replies |
| `render_bunny_faces.py` | Draw all of Mochi's faces on one sheet, straight from the SVG art (headless Chrome) |
| `pet_training/` | The pet brain's training pipeline (below) |

All phone scripts work on the **debug** app only.

</details>

<details>
<summary><b>Training Mochi's brain</b></summary>

```mermaid
flowchart LR
    G["PetTrainingSet.kt<br/>fixed seed → inputs.jsonl"] --> W["Written replies<br/>replies_*.txt"]
    W --> C{"PetLines + PetRules<br/>same checks as the app"}
    C -->|pass| T["train.jsonl"]
    T --> N["mochi_brain_colab.ipynb<br/>LoRA r16 · 3 epochs"]
    N --> Q["merge → GGUF → Q4_K_M<br/>llama.cpp b13605"]
    Q --> H["SHA-256 →<br/>PetModelFile.SHA256"]
```

1. `PetTrainingSet.kt` (a unit test, run with `PET_TRAIN_DIR`) generates moments from a fixed seed. It covers every
   event, who did it, chat mood, time and memory, and writes `inputs.jsonl` and a brief.
2. Replies are written for each moment (`replies_*.txt`). The same class checks them with the app's own `PetLines` and
   `PetRules`: right moods and animations, grounded facts, no copies of built-in lines, no blame. It then writes
   `train.jsonl`.
3. `make_colab.js` packs the data and the grammar into `mochi_brain_colab.ipynb`. That notebook LoRA-tunes (r16, 3
   epochs) Qwen2.5-1.5B-Instruct, merges the adapter, converts to GGUF with llama.cpp b13605, quantizes to Q4_K_M,
   tests with the grammar, and prints the SHA-256.
4. Put the new hash in `PetModelFile.SHA256`.

</details>

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## 📊 Status and known limitations

| Area | State |
| --- | --- |
| Disguise, vault, locks, backup | ✅ Built |
| Pairing (in person and from afar), safety number | ✅ Built |
| Tor transport on Unix sockets, warm link, background delivery | ✅ Built |
| Chat, media, disappearing mode, formatting, import | ✅ Built |
| Voice calls (direct and Tor) | ✅ Built. Direct mode hasn't been tried on many networks yet. |
| Live location, SOS with SMS backup | ✅ Built |
| Us: questions, letters, dates, album, insights | ✅ Built |
| Mochi 2D/3D, physics, AI voice | ✅ Built. Battery use and long daily use still to measure. |
| Testing between two real phones | 🟡 Limited |
| External security audit | ❌ Not done |

**Known limitations**

- **Latency**: Tor costs 1 to 2 s per message on a warm link, and up to a minute for the first contact after
  starting.
- **Delivery needs an unlocked vault**: after a restart or a Full Lock, nothing arrives until the passphrase is
  entered. The partner's phone keeps the messages queued.
- **Direct calls (the default) reveal your IP address** to your partner, and often don't work between two IPv4 phones behind
  carrier NAT (they fall back to Tor).
- **SMS backup for SOS** is plain SMS: the carrier can read it.
- **Mochi's brain** is a 1.6 GB download, the same for every phone. It comes straight from Hugging Face, not through Tor, so Hugging Face sees your internet address. Phones with little memory may be slow, or fall back on her built-in lines.
  Without it she uses built-in lines. There's a ~100 ms frame hitch while she writes.
- **Battery**: background Tor and the 3D pet haven't been measured on battery yet.

## 📜 Release history

| Version | What came in |
| --- | --- |
| *next, not released yet* | Mochi's brain downloads inside the app; fixes for calls, shared items and disappearing messages |
| **0.1 alpha** (newer than 0.3.0: the count starts again) | One download works on one phone |
| **0.3.0** | Disappearing mode, encrypted backups, catch who's peeking, lock when put down, word magic, more work on Mochi's brain |
| **0.2.0** | Pairing from afar, chat formatting, faster Tor on mobile, the sharing guide |
| *before 0.2.0* | Tor on Unix sockets; the warm link and SOS by SMS; direct-mode calls; Mochi in 3D (Filament, physics, faces, voice); the ink redesign; Mochi's brain steps 1 to 3 |

## 🗺️ Roadmap

- [x] Disguise, vault, Quick and Full Lock
- [x] Pairing in person and from afar, with a safety number
- [x] Tor with no listening port, warm link, background delivery
- [x] Chat, calls (direct and Tor), live location, SOS
- [x] Mochi in 2D and 3D with an on-device brain
- [x] Disappearing mode, backups, peek alert, put-down lock
- [ ] **Vault**: 7-of-7 key fragments with an optional external recovery file, multiple vaults, a duress decoy (from
  Crypto Pigeon)
- [ ] **Us**: a shared calendar
- [ ] **Emotion insights**: a small on-device Tamil/English/Tanglish classifier to replace the word lists
  ([`docs/emotion-model-colab-prompt.md`](emotion-model-colab-prompt.md))
- [ ] **Calls**: video
- [ ] **Mochi**: measure and tune battery use, fix her left ear in 3D, a ball to play with
- [ ] **External security audit** before calling any of it secure


<p align="right">(<a href="#readme-top">back to top</a>)</p>

## ❓ FAQ

<details>
<summary><b>Is it secure?</b></summary>

It's built on well-studied parts (the Signal protocol, Tor, SQLCipher, the Android Keystore), but the app itself
hasn't been audited and is in early development. Read the [threat model](#-threat-model), and don't bet anything
serious on it yet.

</details>

<details>
<summary><b>Why not just use Signal?</b></summary>

Signal is excellent at keeping messages private. This app has a different job: hiding that the conversation exists at
all. There's no phone number, no account, no server that knows the two of you talk, and on the phone it looks like a
calculator. It's also made for exactly two people, with things only a couple needs.

</details>

<details>
<summary><b>What if I forget my passphrase?</b></summary>

Nothing can open the vault without it, not even the developer. A backup needs the passphrase and the code too. An
optional recovery file is on the [roadmap](#-roadmap).

</details>

<details>
<summary><b>What if one phone is off, or locked?</b></summary>

Messages wait in the sender's encrypted outbox and are retried until the other phone takes them. A phone receives only
while its vault is unlocked, so after a restart, enter the passphrase once.

</details>

<details>
<summary><b>Can my partner see where I am all the time?</b></summary>

No. Location is shared only when you start it, only until a time you choose, with a Stop button showing the whole
time. When it stops, their phone is told to forget the position. The one exception is an SOS, which sends your
position when you press it.

</details>

<details>
<summary><b>Does Mochi read our messages?</b></summary>

No. The model only ever gets one mood word (tense, low, loving or cheerful), worked out on the phone, and you can switch
even that off. Disappearing messages are never looked at. The model runs on the phone and never uses the network.

</details>

<details>
<summary><b>Can my carrier or Wi-Fi tell I'm using it?</b></summary>

They can see that the phone uses Tor, but not who you talk to or what you say. The SOS backup SMS is the exception: it's
plain SMS and the carrier can read it.

</details>

<details>
<summary><b>Why is the complete APK about 1 GB?</b></summary>

Mochi's brain is inside it. Install it once; after that, the update APK (about 34 MB) keeps the brain that's already
on the phone.

</details>

<details>
<summary><b>iPhone?</b></summary>

No. It's Android only (8.0 and up).

</details>

## 🔒 Reporting a security problem

Please **don't open a public issue** for a security problem. Contact the maintainer privately through GitHub
([SYNDRIX](https://github.com/syndrixoff)) with what you found and how to reproduce it.

## 🙏 Credits and license

The cryptographic design comes from Crypto Pigeon, rewritten in Kotlin
for a two-person app. Its relay server, desktop app and WebView/loopback-HTTP architecture were deliberately left
behind.

Built on [libsignal](https://github.com/signalapp/libsignal), [SQLCipher](https://www.zetetic.net/sqlcipher/),
[Tor](https://www.torproject.org/) ([tor-android](https://github.com/guardianproject/tor-android)),
[llama.cpp](https://github.com/ggml-org/llama.cpp), [Filament](https://github.com/google/filament),
[Qwen2.5](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct), [BouncyCastle](https://www.bouncycastle.org/),
[ZXing](https://github.com/zxing/zxing) and [OpenStreetMap](https://www.openstreetmap.org/copyright) (map data
© OpenStreetMap contributors). The offline world map is made with [Natural Earth](https://www.naturalearthdata.com). Fonts: Nunito and Caveat Brush (SIL Open Font License).

**License:** [GNU AGPL v3](../LICENSE), inherited from Crypto Pigeon and required by libsignal. If you give someone the
app, they're entitled to its source code.

<div align="center">

<br>

<sub>Made for two. 💞</sub>

<p align="right">(<a href="#readme-top">back to top</a>)</p>

</div>
