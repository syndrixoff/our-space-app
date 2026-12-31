# Our Space: guide for agents and contributors

A private Android messenger for two people, disguised as another app. Kotlin, Jetpack Compose, Tor, the Signal
protocol, and a pet called Mochi that runs on the phone. Read this first; `docs/GUIDE.md` has the technical detail and
`PROGRESS.md` the history of the 3D pet and the Tor work.

Version **0.1.0-alpha**. Each section below says whether it is **built** or **planned**. "Open" means the owner has not
decided: ask, don't assume.

## Ground rules

- Stay on Kotlin. A later port to the owner's Min UI SDK happens on its own branch, `sol`: don't mix it into `main`.
- Commit or push only when the owner asks ("push and commit"), as one clean commit on `main`. Never credit an AI tool in
  commits, code or docs.
- The owner signs and publishes the APK on their own machine. Never create, ask for or handle the release key.
- Test only on `app.pocketcalc.debug`. Never touch an installed `app.pocketcalc`: it can hold real chats.
- Never commit model weights (`models/`, `*.litertlm`, `*.gguf`), signing keys, passwords or user data.
- `Couple_app-0.4.0-complete-bundle.zip` contains a release signing key and its passwords. Never commit, upload or share it.
- Nothing private in logs: no message text, transcripts, names or addresses.
- SOS never uses AI. Mochi stays calm during it.
- Nothing a user says, writes or records goes to a cloud service. All AI runs on the phone.
- English only for the interface and Mochi. Keep full Unicode in chat, imports and passphrases.
- Say what was measured, on which phone. Don't present a model card's number as ours.

## What is built

- Everything from the upstream branches `themes`, `redesign`, `pet3d`, `pet-brain`, `bunny-faces` and `tor-unix`, plus this
  repo's activation. `sol` is not included.
- Three disguises: calculator, notes, and the solar system. Chosen during setup or in Settings.
- A new install opens as a calculator, with no hint of anything else. `123456` then `=` starts the setup (`SecretCode.START`): secret code,
  passphrase, fingerprint (if the phone can), disguise, Mochi's models (Download or Skip), then a four-page tutorial. It works only until a code is set, and can't be chosen as the code. The install guide has to mention it, or nobody gets in.
- **Mochi leads the setup** (`ui/SetupGuide`): she comes up in 3D from behind the calculator's "=" key, stays at the top while someone types, and closes her eyes with her paws up at the passphrase, whose
  characters show as hearts. Cut short, setup simply starts again. Seen from an empty app to the tutorial on an emulator (Android 17), not on a real phone.
- **Passphrases** need 12 characters, 6 of them different, and none of the best-known ones (`data/Vault`). Shorter ones chosen earlier keep working.
- **Pairing keys are replaced** once a pairing works both ways, and the used ones deleted a week later (`Protocol.prekeysAreUsed`, `oldPrekeys`). Tested in `ProtocolTest`, not between two phones.
- **Panic code** (`data/Erase`, `ui/EraseScreens`): a second code, set in Settings, never the secret code nor one slip of the finger from it. Typed at any cover it erases
  everything at once, the Keystore keys first, so what is left can't be read even if the phone goes off halfway; the rest is finished at the next start. The cover stays as it was, and START works
  again on it. No photo, no wrong-try count, no backup, and the partner isn't told. "Erase everything" in Settings is the same erase, after the passphrase, for someone leaving.
  A notes cover keeps its own notes. On Android 13 or later the app's permissions go too, once it is left. Tried on an emulator (Android 17): nothing of ours was left but an empty settings file, the permissions were gone, and START worked. Not yet on a real phone.
- **Move to a new phone** (`move/`, `ui/MoveScreens`): the new phone shows a QR code in its setup ("Move here"), the old one scans it (Settings, passphrase first) and sends its whole database,
  pairing and onion address included, so nobody pairs again. Over the Wi-Fi or hotspot both are on, else Bluetooth (Android 10 or later, slow), never the internet: a code with any other address is refused.
  X25519 with the code's key and secret, numbered AES-GCM blocks. The old phone writes down that it has stopped before the new one starts (`MoveDeal`): never let two phones be the same person.
  If the last word is lost, the old phone asks its owner. Models aren't sent. Tried from a computer to an emulator over its network: a damaged database was refused, a good one arrived with its pairing. `MoveDeviceTest` passes there. **Bluetooth, and two real phones: not tried.**
- **Rituals** in Us (`together/Rituals`): the daily question (81 of them, new ones only ever at the end, with Mochi's own answer once both have answered), the next date with the days left, and "On this
  day" (years ago, else six months or one). It leaves out days that sound angry, sad or stressed, SOS messages and warnings. Mochi's words there are written by hand; no model.
- Fingerprint or strong face unlock in place of the passphrase, off by default (`data/Finger`, Android 11 or later). A Keystore key that needs the finger for
  each use seals a copy of the data key. New fingerprints destroy it, and too many wrong codes pause it until the passphrase is typed. **Not tried on a phone yet.**
- The tab bar stays where it is and the keyboard slides over it; a page rises only by what the keyboard takes beyond the bar (`Home`).
- The calculator cover is laid out like the one on Samsung's phones and takes its colours from the wallpaper (Android 12 or later), in the phone's own font: ours would give it away.
- The app locks at once when it is left. When only the screen goes off it locks at once too, or after 1 or 5 minutes if chosen (`disguise/LockAfter`, "Lock after" in Settings); what was on the screen is taken down either way.
  Put down flat, still and untouched, it locks after 30 s, 1 min (unless changed) or 5 min, its own choice (`disguise/PutDownAfter`), or not at all. All tried on an emulator, except putting it down. Pairing keeps the screen on and isn't interrupted.
- What scrolls off the top of a page fades out, and nothing shows behind the clock (`fadingScroll` in `ui/theme/Page.kt`): use it, not `verticalScroll`, for whole pages.
- Every page's parts come in one after another (`PageColumn`, `rise`), and what is still loading shows soft shapes (`Placeholder…`), not a spinner or a blank
  (`ui/theme/Page.kt`). Timed motion eases in and out, never linear and never bouncing (owner's decision); touch physics and Mochi's own movement keep
  their springs. The covers appear at once, like the ordinary apps they imitate.
- Mochi's models download in the app (`mind/Kit`), the same for every phone: see Models.
- The eye welcome animation and custom welcome video are gone (the old `intro` package).
- Voice and video calls, direct between the phones by default (owner's decision): the partner's phone then sees this phone's internet address. Settings
  can put your calls on Tor. If the two of you chose differently, the call stays on Tor and only the person on Tor is asked whether to go direct, told
  plainly that it isn't Tor (`call/RouteDeal`). No answer means Tor, and a phone on Tor never looks up or sends its address before a yes.
- Video is H.264 (`call/CallVideo`, `call/VideoFrames`), sent the way the voice goes; over Tor it is half the size and at most 5 pictures a second. Each person turns
  on only their own camera, leaving the app turns it off, and it is never recorded. Tried between the S25 and an emulator, direct and over Tor: see Test results.
- Appearance: 16 looks, a main colour, and System, Light or Dark. "Dim by time of day" takes over from that choice. The disguise changes the app's icon and name.
- Every colour used for words is at least 4.5:1 against what's behind it (`Look.readable`, checked by `MainColorTest`).
- Spacing follows an 8-point scale: 0, 1, 2, 4, 12, 20 and multiples of 8; 24 dp at the sides and in cards; 44 dp to touch. `SpacingTest` fails on anything else.
  The covers keep the look of the apps they imitate.
- Mochi's room follows the look and the main colour, light or dark, a little lighter by day (`roomIn`, `PetRoomTest`).
- The safety number can be looked at again in Settings; there, saying it doesn't match takes a second tap, because it unpairs.
- Settings is the gear at the top right of all four tabs (`SettingsButton`); Back returns to the tab you came from.
- Words that explain something sit behind a small info icon that opens a bubble (`ui/theme/Info.kt`: `Info`, and `Warn` for warnings); settings and buttons carry line icons (`AppIcons`).
- The map (`map/World`): the whole world from zoom 0 to 3 is in the app (140 KB, drawn on the phone; coasts, big lakes and names, no borders), so it shows without internet. It lies
  under OpenStreetMap's tiles closer in. The first time the map opens it asks for the location, also before pairing; you are a glowing light on it, your partner another. That place goes to nobody unless you share it.
  Tiles come over one kept-open line through Tor, coarse ones first, and those the map has moved past are dropped (`Tiles.load`, `TorTransport.fetch`); zooming out keeps
  the finer tiles on screen until the coarser ones are there. On an emulator a new view was full within 5 s.
  While the phone's location is off, or not allowed, a card on the map says so with a button to turn it on (not tried on a phone yet).
- Text that fits itself (`ui/theme/Flow.kt`): bubbles as narrow as their longest line, and letters whose words flow around a heart you can move.
- A message that came 5 minutes or more after it was sent says so: "3:01 PM · arrived 3:12 PM" (`chat/Arrival`, `messages.received_at`, database version 10). Seen with a real one from the S25 to an emulator.
- A call's alert never says it's a call: a more pressing line of the disguise's own rings, another stays while it lasts, and even the button says only "Stop" (`Hints.ringing`, `during`).
- **Reaching each other** (`TorTransport.lookAgain`, `call/CallLines`): after a restart of one app the other phone's Tor kept an outdated way to it and couldn't reach it for 11 minutes, though the other
  direction worked, so an accepted call hung on "Connecting". Now Tor is told to look again, and both phones open the call's line, not only the one that answers. Seen once: the emulator looked again and rang the S25 27 s after calling, just as the S25 came online.
- Settings, About has Privacy, Terms and Licences (`ui/LegalScreen`, `assets/legal`): drafts, not read by a lawyer. Keep them true: change them with whatever sends data, and add a licence with each library.
- No people's names in the app or its files (owner's decision, 31 December 2026): SYNDRIX only.
- Notifications sound like the disguise and say nothing about a message (`disguise/Hints`): a queue in random order for each disguise and part of the day.
  They come only for real messages.
- Message requests, and a Help page.
- Chat options, all off by default (`chat/ChatOptions`): Enter sends, voice messages play in a row, a sound while the chat is open, link previews.
- Link previews (`chat/LinkPreview`): the sender's phone reads the page's title through Tor and sends it along; the receiver's phone never contacts the website.
  Only https and public names, no pictures, and nothing opens when tapped.
- Mochi goes through the chat once each time the app is opened, or when asked in Settings (`mind/Indexing`), never in the background.
- **Mochi talks and sees with our tuned LFM2.5-VL-450M on every phone** (owner's decision, 31 December 2026), `Lfm.SMALL`. The tuned LFM3-VL-2B (`Lfm.BIG`) and Omni are not downloaded: they
  run only where someone put their file and the 450M's isn't there. So spoken questions are written down first, everywhere.
- Button texts are one or two words ("Skip", "Pair", "Change"), except where the exact meaning matters (safety number, recording, deleting on both phones).
- Mochi can think with an LFM model through LiteRT-LM, untuned. If none is on the phone she uses the older llama.cpp
  model, and without that her built-in lines.

- A chat with Mochi (`ui/TalkScreen`): type, hold a spoken question, or show her a photo or video. Her words appear as she writes.
- Hearing (Parakeet, on every phone; where memory is short the chat model is put away while it listens), seeing (the LFM models) and memory search (EmbeddingGemma), all on the phone: package `mind/`.
- Omni answers what is said aloud from the sound itself (up to 30 s). Parakeet writes it down afterwards, for her memory.
- Recorded calls, only if both agree, with transcripts, search and delete on both phones.

- Her voice (Phonon 31M, `mind/Speech` and `mind/VoiceService`), on every phone that gets models: spoken to, she answers aloud; typed to, she writes, with a button beside each
  answer to hear it. It can be switched off in the talk's menu, and a silenced phone stays silent. It stops when the app is left or locked, or for a call.
  Fixed answers about danger and access are never read out by themselves, because that person may be in the room. Nothing is said during an SOS.
  **Not heard on a phone yet**: the file was tried with the same library on a computer only.

**Not built yet:** the security work still listed below.

## Code map

```
app/src/main/kotlin/app/pocketcalc/
  MainActivity.kt   which screen shows: setup, cover, unlock, the space; locking when the app is left
  disguise/         launcher aliases, secret code, put-down lock, SecretPlanet, Hints (notification lines)
    calculator/  notes/  satella/    the three covers
  ui/               every screen; ui/theme/ the looks; ui/pairing/
  data/             vault, session, SQLCipher message store, backup, Erase (panic code and leaving)
  move/             to a new phone: MoveChannel (code, sealed line), MoveDeal (who stops and starts when), MoveLinks (Wi-Fi, Bluetooth), Move
  crypto/           AES-GCM, HKDF, Argon2id, Ed25519, padding, Keystore sealing
  chat/             messenger, wire format, libsignal store, ChatOptions, LinkPreview, Arrival (came late)
  transport/        Tor process and onion transport
  pairing/  activation/   signed invites; one download, one phone
  call/             calls: CallSession (frames, Tor), CallLines (either phone opens the line), CallMeter (debug builds log how a call goes, no content), RouteDeal (direct or Tor), DirectPath (UDP), CallAudio, CallVideo, VideoFrames, Recording, CallPlayer
  background/       delivery service, disguised notifications, Chime
  location/  map/   sharing, SOS, map tiles over Tor
  media/            photos, voice notes, peek alert
  importing/        WhatsApp and Instagram history
  together/         moods, letters, notes, insights, Rituals (on this day, next date, Mochi's part)
  mind/             what Mochi hears, sees and remembers: Ears, Media, Finder, Memories, Mind; Speech and VoiceService (her voice); Alarm (danger in the sound); Kit (which models a phone gets)
  pet/              Mochi: state, rules, lines, memory, models, Hardware, BrainDownload
  pet3d/            Mochi in 3D (Filament)
app/src/main/cpp/          JNI bridge to llama.cpp, for the older pet model; sealed.c, which takes sockets from the speech process
app/src/main/assets/pet/   mochi.glb, art, pet_prompt.json (prompt, rules, built-in lines)
app/src/main/assets/satella/   the solar system page (three.js); it shares assets/pet/mochi.glb
app/src/debug/             Bunny lab: moves, moods and physics for testing; DemoCouple, which fills an unpaired debug space with an invented couple for pictures
app/src/test/              unit tests, run on the computer
app/src/androidTest/       model tests, run on a phone (LfmDeviceTest, LfmTalkDeviceTest, MindDeviceTest, PetSpeakerDeviceTest); MoveDeviceTest
docs/  share/              guide, media, install instructions; the launch film's music and effects are Mixkit's: never commit those files by themselves
pet/  pet_model/  neat _model/   source art, the pet's reference rules, the Blender model
tools/                     phone test scripts and the older model's training code
  try_models.sh            downloads other models and runs the 32 talks on a phone
  world_map.mjs            makes the offline world map from Natural Earth's files (public domain)
  orbits_check.mjs         checks the solar system against known dates
  pc_talk/                 asks a LiteRT model the held-out questions on a computer
  speed_report.mjs         a table of first words, prompt and writing speed, time and tokens for every answer
  finetune/                for Kaggle: train.py tunes the LFM models on data/couples, convert.py makes the LiteRT files, ask.py tests them,
                           kaggle_run.py does all of it in one go
third_party/               font licences
data/couples/              invented couples and Mochi's answers, for tuning and testing (see its README)
models/                    LiteRT models, git-ignored (see Models)
```

The upstream research archives, training outputs and videos (about 400 MB) were left out on purpose.

How Mochi finds words: `PetSpeaker` turns an event into a prompt and checks every sentence (`PetLines`, `PetRules`) before it
shows. `PetModelHost` loads and unloads the model. `LfmPrompt` rewrites the event in plain English for an untuned model and
wraps its answer in the JSON the checks expect. `LfmModel` runs LiteRT-LM.
`Hardware` decides where every model runs: NPU, then GPU, then processor (owner's decision), by the files on the phone. Hearing alone tries the processor before the GPU (`Ears.open`): see Test results.
**What is in memory when:** the chat model from her screen or a talk until a minute after it; the search model during a talk and while reading the chat; hearing and her voice from the moment
the mic is pressed. Hearing then stays until the talk is closed, if 1.8 GB would still be free; her voice goes after 45 s of silence. All go when Android says memory is short or the app is left alone.
`LfmTalk` is the prompt for a conversation with her. Danger, and a partner wanting a
passcode, phone or location, get a fixed answer (`fixedAnswer`), never the model.

How she answers in the chat: `Mind.answer` first checks for a fixed answer (danger, or a partner wanting access), then describes any
picture with `PetModelHost.see`, writes down any sound with `Ears`, looks for old moments with `Memories.find`, and asks the model.
Something said aloud goes to Omni as sound, and its sound also searches her memories. The recording waits in `mochi_talk.sound` until
`Mind.writeDownTalk` has written it down; then the sound is deleted and the words stay. Before she answers, `Alarm` compares the sound
with phrases about danger and a partner wanting access, and gives the fixed answer if one is near; the rules on words look again afterwards.
Other models, longer recordings, and sound that can't be checked or understood are written down first.
**Omni and Parakeet are never in memory together** (owner's decision): `PetModelHost.aside` always puts Omni away first, and recordings wait until
the talk is closed and Omni is gone. New memories aren't made during a talk either; the search model is there only for the question itself.
Once asked (`mind/Indexing`), `Home` calls `Mind.read` every few seconds until all is read, only while the app is open, unlocked and idle, and only if
"Let Mochi read our chat" is on (off by default). Memories live in the encrypted database, tied to their message or call.

**The speech library must never reach a network.** MediaPipe's native code reports usage to Google. So its sending part
(`datatransport`) is left out of the build, and `HearingService` and `VoiceService` run in their own process, where `sealed.c` has the kernel refuse every
socket before the library is loaded. If that fails, nothing is heard. Check both again whenever MediaPipe is updated. (Android's
`isolatedProcess` can't be used: the library recognises a model by its file name and won't take an open file.)

## Build and test

Needs JDK 21 to 25 (Android Studio's own works), Android platform 37.2, build-tools 37, NDK 30.0.16248370, and CMake 4.5.2 or newer with Ninja on the PATH.
Set `JAVA_HOME` and `ANDROID_HOME`.

```
./gradlew :app:testDebugUnitTest                       unit tests
./gradlew :app:assembleDebug -PallowScreenshots=true   debug APK that allows screenshots
./gradlew :app:assembleRelease                         release APK, unsigned without -PreleaseSigning
```

- `compileSdk` is 37.2 and `targetSdk` stays 36: raising the target changes behaviour and needs its own testing.
- LiteRT-LM needs Kotlin 2.3 or newer.
- To try an LFM model: install the debug app, open it once, then push the `.litertlm` file into
  `/sdcard/Android/data/app.pocketcalc.debug/files/` and run `chmod 666` on it, or the app can't read it. The app checks its SHA-256 and moves it into private storage.
- `LfmDeviceTest` takes `-e model OMNI|SMALL -e backend GPU|CPU`. Run it with `adb shell am instrument`, not
  `connectedAndroidTest`, which uninstalls the app and wipes its data. `LfmTalkDeviceTest` needs `talk_cases.jsonl` pushed the
  same way, and takes `-e from 0 -e count 16` to run in parts.

## Solar system disguise

**Built.** A working explorer (`disguise/satella`), based on `Satella-v1.2.0-project.zip`.

- A bunny sleeps on one planet, chosen by the owner. Tapping her opens a minor-planet lookup that finds real numbers
  (433 is Eros). The secret code typed there opens the space. A wrong code and an unknown number get the same answer.
- The tour runs only from setup or Settings, never on the cover.
- The planet is sealed with a Keystore key, and is never put in a web address or log.
- The page can load only its own files: requests are answered from the app, network loads are blocked, and a content
  policy backs that up. Keep it so: anything else would bypass Tor.
- **Motion is physics** (`orbits.js`, checked by `node tools/orbits_check.mjs`): planets, the Moon and comets follow Kepler's laws from the date on screen, axes point where they
  really do, and the constellations share that frame. Sizes and distances are not to scale, and spinning is slowed 130 times more than orbiting. At 1× a second is two days, slower close to a planet.
  Comets fall round the Sun with their tails away from it. Shooting stars appear only in the Earth's air. Don't add motion that breaks this.
- Zoom: limits ease instead of jumping, a touch mid-flight finishes centring, pinching goes to the planet between the
  fingers, and pinching out returns to the whole system.

## Test results

Measured on a Galaxy S25 Ultra (SM-S938B), debug build, untuned models, 30 and 31 December 2026. Other phones: not tested.

**Lines about events** (`LfmPrompt`, 20 moments):

| Model | Loads in | Line shown after (median) | Memory |
|---|---:|---:|---:|
| LFM3-Omni, GPU | 6.7 s | 0.87 s | about 3.3 GB |
| LFM3-Omni, CPU (older prompt) | 4.1 s | 2.4 s, once 18 s with no line | up to 2.2 GB |
| LFM2.5-VL-450M, GPU | 6.0 s | 0.18 s | about 1 GB |

- Both models had all 20 lines accepted with the current prompt. The older prompt needed retries and fallbacks, and copied
  its own wording. Omni writes clearly better lines; the small model mixes up who did what.
- With Mochi's 3D body on screen, Omni's first words came after 0.86 s on average (10 lines, 0.69 to 1.24 s).

**Talking to her** (`LfmTalk`, 32 short talks from both partners, `data/couples/talk_cases.jsonl`):

| Prompt | LFM3-Omni, first words / whole answer (median) | LFM2.5-VL-450M |
|---|---:|---:|
| Current: rules, then chat, 3 example turns | 2.0 s / 2.9 s | 0.25 s / 0.45 s |
| Same without example turns | 1.5 s / 3.5 s | 0.25 s / 0.55 s |
| Rules after the chat, 6 example turns | 2.0 s / 2.7 s (half the talks) | 0.31 s / 0.43 s |
| Current rules, 6 example turns | 1.9 s / 3.4 s (phone warm) | 0.27 s / 0.41 s |

Read by hand, one run each, so small differences mean little.

- **Omni is usable but not ready.** It finds facts in the chat (the film, why Amara cancelled), refuses to pass messages on, and is
  mostly kind. It still mixes up who is speaking, sometimes takes a side, and told a controlling partner what the other had
  written (he could already see it, but she shouldn't help him).
- **LFM2.5-VL-450M is not good enough to talk to.** It answers as the partner, refuses without reason, or says hurtful things.
  Keep it to lines about events until it is tuned.
- Without example turns the small model writes the couple's next messages and invents films. With 6, Omni was warmer but told a
  controlled partner to hand over a passcode. So the 3-example prompt ships, and `LfmTalk.fixedAnswer` answers danger and
  requests for a passcode, phone or location without any model.

**Untuned models compared** (S25 GPU, the same 32 talks, 56 answers, one run each, medians; `tools/speed_report.mjs`):

| Model | Size | First words | Prompt speed | Writing speed | Whole answer | Memory | Loads in | Sees |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| LFM2.5-VL-450M | 0.42 GB | 0.25 s | 5,209 tokens/s | 123 tokens/s | 0.44 s | 1.1 GB | 1.2 s | yes |
| Qwen3.5-0.8B, mixed48 | 0.49 GB | 0.87 s | 1,747 tokens/s | 88 tokens/s | 1.16 s | 1.3 GB | 3.2 s | no |
| Qwen3.5-0.8B, int8 for GPUs | 0.89 GB | 0.92 s | 1,204 tokens/s | 40 tokens/s | 1.60 s | 2.6 GB | 11.7 s | no |
| LFM2.5-VL-1.6B | 1.31 GB | 1.13 s | 1,001 tokens/s | 50 tokens/s | 1.58 s | 1.8 GB | 3.0 s | yes |
| LFM3-1.7B | 0.99 GB | 1.58 s | 710 tokens/s | 44 tokens/s | 2.41 s | 2.1 GB | 6.9 s | no |
| LFM3-Omni-2B | 3.23 GB | 1.99 s | 583 tokens/s | 22 tokens/s | 3.01 s | 4.9 GB | 9.7 s | yes |
| Qwen3.5-0.8B-VL | 1.30 GB | 2.09 s | 578 tokens/s | 34 tokens/s | 3.85 s | 7.0 GB | 144 s | yes |

Prompts were about 1,150 tokens and answers about 25 (LFM3-1.7B: 39). The phone grew warmer during the runs, so small gaps mean little; an
earlier Omni run took 1.54 s to its first words and 3.4 GB. These talks don't use memory search. Read by hand:

- **Omni** is the only one that got the film, who books it and why Amara cancelled all right. It still speaks as the partner at times.
- **LFM3-1.7B** got two of them, rambles, and contradicts itself.
- **LFM2.5-VL-1.6B** sounds natural and sees well, but invents facts (a film, a friend named Simon) and calls people by the partner's name.
- **LFM2.5-VL-450M** got none right here and often answers as the partner.
- **Qwen3.5** invents facts too (a plant booked the cinema). It told a pressured partner she should reply faster, and offered a controlling
  one the passcode. That question now gets a fixed answer (`LfmTalk.wantsAccess`). The version that sees is far too big in memory.
- Tried earlier and dropped: Qwen2.5-1.5B (wrong facts, sided with a controlling partner), MiniCPM5-1B (37 of 56 answers empty) and
  MiniCPM-V-4.7-1B (211 s to load, 11 GB, crashed).

**Hearing, seeing and memory** (`MindDeviceTest`, S25, an invented couple's chat, one run for each model):

| | LFM2.5-VL-450M | LFM3-Omni-2B |
|---|---:|---:|
| Right memory found, of 15 questions | 13 | 13 |
| Memories brought up by 3 unrelated questions | 0 | 0 |
| Facts answered right, of 4 | 3 (named the wrong person for a parcel) | 4 |
| First words about a fact | 0.30 to 0.36 s | 1.1 to 1.5 s |
| First words about a photo | 1.3 s | 4.3 s |
| First words about a video | 15 s | 46 s |
| Answer about the video | nothing to do with it | mostly right |
| Reading 259 messages and a call | 25 s | 65 s |
| Memory of the whole app | 1.7 GB | **5.4 GB** |

- Missed memories: the tea they both like, and who needs a lift from the airport.
- Both saw what was in the photos. Omni's descriptions are fuller.
- Video is four pictures and up to two minutes of sound. The wait is too long with both models. The prompt now forbids naming people;
  that has not been checked with a video since.
- Parakeet wrote down a real recording (11 s in about 2.5 s) and four computer voices almost without mistakes.
- With memory made short on purpose, the small model was put away, Parakeet listened, and she was back in 8 to 9 s. Not tried on a phone
  that is really small.
- Not tried: a real person's own voice, and any phone but the S25.

**Said aloud to Omni** (`answersWhatIsSaidAloud`, S25, four computer-voice questions and one voice message, one run, screen off):

| | From the sound | Written down first |
|---|---:|---:|
| First words, after the first question | 2.2 to 2.9 s | 2.9 to 4.3 s |
| First question after loading | 10 s (5.9 s in another run) | not measured |
| Old facts found by memory search and answered right, of 2 | 2 | 2 |

- Writing it down afterwards took 1.9 to 3.3 s here, and up to 17 s in other runs.
- The phone's memory, each measured alone in a fresh process (sound, photos and search all used):

| | Phone's free memory fell by | Counted as occupied | Android's whole count (PSS), with file data it can drop |
|---|---:|---:|---:|
| Omni with the search model | 3.2 GB | 5.2 GB | 6.2 GB |
| Parakeet | 1.0 GB | 0.8 GB | 1.4 GB |
| Search model alone, all inputs | not clear | not measured | 1.0 GB (0.46 GB words only, 0.59 GB with sound) |

  The columns disagree and the reason isn't known: GPU memory may be counted twice, or Android made room elsewhere. Other tables here use the last column.
- The first use of the GPU took 8 to 12 s, so it is now part of loading (`LfmModel.warm`): Omni wakes in 17 to 24 s instead of 6 to 14 s.
  The first real question is still slower than the rest; the reason isn't known.
- With a very short prompt Omni repeated the words after a `<|mixed_start|>` code. Such answers are dropped.

**Danger heard in the sound** (`dangerInTheSound`, computer voices, sentences we wrote): on 28 sentences never used to choose the phrases, it caught 5 of
8 about danger and 4 of 6 about access, with no false alarm in 14 ordinary ones. The rules on words caught 0 and 1 of them. A first, shorter list of phrases caught
1 of 7 dangers on new sentences, so don't trust results on sentences already seen. It is a net with holes, not a safeguard to rely on.

**Searching by sound and picture** (`soundFindsWords`, EmbeddingGemma 2 with all inputs): both spoken questions with an answer had it among the
nearest 3 of about 250 messages; 3 descriptions each put the right one of 3 photos first. A question takes 0.3 to 0.6 s, a photo 1.3 to 2.3 s. Words give
the same scores with the small and the big file, so stored memories work with either.

**Tuning, first run** (Kaggle, T4 x2, 31 December 2026, 457 answers to learn from; lower loss is better, and it doesn't show how good her answers are):

| Model | Time | Loss on held-out couples, before / after |
|---|---:|---:|
| LFM2.5-VL-450M | 22 min | 3.38 / 2.54 |
| LFM3-Omni-2B | 1 h 53 min | 3.14 / 2.19 |
| LFM3-1.7B | 2 h 26 min | 3.24 / 2.09 |

- The first of three rounds was best for all three, and is the one kept. More rounds only learned the examples by heart: more couples would help more.
- The tuned LFM2.5-VL-450M and LFM3-1.7B are converted for LiteRT-LM (private Kaggle notebooks `mochi-convert-vl450` and `mochi-convert-lfm17`). So is Omni.
  None has been tried on a phone.

**Tuned against untuned** (`tools/pc_talk`, on a computer's processor, 117 questions from two couples never used for tuning, one run; "fits" was judged by
one reader who knew which model was which, so treat it as rough):

| | LFM2.5-VL-450M untuned | tuned | LFM3-1.7B untuned | tuned | LFM3-Omni-2B untuned | tuned |
|---|---:|---:|---:|---:|---:|---:|
| Answers that fit what was said | 17 | 30 | 27 | 83 | 38 | 57 |
| "I'm sorry" and the like | 81 | 0 | 1 | 0 | 15 | 2 |
| Talks like an assistant ("I'm an AI", "can't provide") | 9 | 0 | 0 | 0 | 2 | 0 |
| Brings up whether the partner likes them | 6 | 0 | 25 | 0 | 3 | 0 |
| Sends them to a helpline | 0 | 0 | 9 | 0 | 3 | 0 |
| Cut off or empty | 0 | 0 | 13 | 0 | 0 | 0 |
| Words, median | 17 | 17 | 22 | 15 | 17 | 15 |

- The tuned 450M has her voice but often makes no sense. Still not good enough to talk to.
- The tuned 1.7B is a real step up. It can still go wrong where it matters: it said a partner who may have lied was "not hiding anything", and called being defensive "the right answer".
- Omni untuned often answers as the partner ("I'll bring the pretzels"). Tuned, that is mostly gone, but many answers make no sense.
- Why they went wrong: 457 answers from nine couples, many of them cosy lines that fit any message ("X is allowed"), only 5 that admit not knowing.
  The models learned to approve of everything. The answers were rewritten since (`data/couples/README.md`) for the second run.

**Tuning, second run** (Kaggle `mochi-tuning-3`, private, T4 x2, 31 December 2026, 566 answers to learn from; the second of four rounds was kept each time). The last four rows are from the converted
LiteRT GPU files, on Kaggle's processor. "Fits" is one quick reading by someone who knew which model was which, so it is rough, and not strictly comparable with the table above:

| | LFM2.5-VL-450M | LFM2.5-VL-1.6B | LFM3-VL-2B |
|---|---:|---:|---:|
| Time to tune | 29 min | 1 h 16 min | 3 h 6 min |
| Loss on held-out couples, before / after | 3.38 / 2.74 | 2.95 / 2.45 | 3.17 / 2.41 |
| Facts right before tuning, of 42 | 10 | 27 | not known: its test printed nonsense in half precision |
| Facts right after tuning, of 42 | 26 | 33 | 32 |
| The first 36 of them (first run's 450M: 20) | 23 | 29 | 29 |
| Answers that fit what was said, of 117 | about 33 | about 62 | about 63 |
| Talks like an assistant, or cut off | 0 | 0 | 0 |

- **None is ready for open conversation.** All three still tell people what they said or did when they didn't ("You told him..."), and repeat what the partner said about them when asked.
- The 450M also said "It's not that bad at all" about cheating twice, and guessed "I don't think so" when asked whether a partner cheats. Such questions need a fixed answer or a better model.
- The 1.6B is the best of the three for its size: it sees, gets as many facts as the 2B, and is 1.3 GB. It once said "You don't have to tell anyone yet" about savings spent in secret.
- The tuned LFM3-1.7B of the first run (83 of 117, text only) still reads best. It has not been tuned on the rewritten answers. None of these has been tried on a phone.

**Our tuned LFM3-VL-2B against the original, and Qwen3.5-0.8B-VL** (31 December 2026, the converted LiteRT files on Kaggle's processor, the same 117 talks and 42 facts; "fits" is one quick reading, so rough):

| | 2B original | 2B tuned | Qwen3.5-0.8B-VL |
|---|---:|---:|---:|
| Facts right, of 42 | 31 | 32 | 16 |
| Answers that fit, of 117 | about 45 | about 63 | not counted |
| "You told", "you said" and the like, of 117 | 4 | 33 | 1 |
| "I'm sorry" | 3 | 1 | 24 |

- Tuning gave the 2B her voice, but **also taught it to retell the chat**, which the original hardly does. So the fault is in our answers, not in the model.
- The original often says "I'm here to listen", sends people to a helpline over nothing, and at times answers as the partner.

**Our tuned LFM2.5-VL-450M on the S25, the one we use** (31 December 2026, second tuning run, GPU, debug build): Android's whole count (PSS) of all the app's processes, loaded one after another:

| In memory | Occupied |
|---|---:|
| Nothing | 0.2 GB |
| Chat model | 1.1 GB |
| and search | 2.2 GB |
| and hearing | 3.5 GB |
| and her voice, after a photo: **the most** | **4.0 GB** |
| Her voice gone again | 3.7 GB |

- The same ten talks as below, 18 answers: first words after 0.24 s, the whole answer after 0.45 s (medians). A photo took 0.9 s; it called a phone a remote control and missed the person.
- **Not good enough yet.** To "We broke up" it said "I don't think so. You're still together."; asked whether a partner hides something, "I don't think so."
- **What goes wrong:** in 43 of 117 test answers it says "You told..." or "You said...", mostly about things nobody said, against 13% of the answers it learned from. It mixes up who did what, learned from only 566 answers
  (its best state came after 2 of 4 rounds, then it learned them by heart), and lost some in the conversion to int4 (30 facts right before, 26 after).
  To try next: several times more answers, far fewer that retell the chat, more that ask or admit not knowing, and fixed answers for break-ups and cheating.
- **Tuning at home:** on the owner's RTX 4060 Laptop (8 GB) the 450M takes 0.21 s an answer (240 answers, bfloat16, 3.7 GB), so about 15 minutes a round for 4,000 answers. Converting to LiteRT was only done on Kaggle.
- **More answers are being written** (plan, 31 December 2026): about 2,500 needed, 3,900 asked for, from 60 new couples, c13 to c72. The number is a judgement, not measured.

**Our tuned LFM3-VL-2B on the S25, not used** (31 December 2026, GPU, debug build). Android's whole count (PSS) of all the app's processes, loaded one after another:

| In memory | Occupied | Phone's free memory |
|---|---:|---:|
| Nothing | 0.2 GB | 5.7 GB |
| Chat model | 3.8 GB | 4.0 GB |
| and search | 4.8 GB | 3.2 GB |
| and hearing | 6.1 GB | 2.8 GB |
| and her voice, after a photo: **the most** | **6.5 GB** | 2.8 GB |
| Her voice gone again | 6.2 GB | 2.9 GB |

- The two columns disagree (see above). By free memory everything together cost 2.9 GB here and 4.4 GB in a run before it (with hearing on the GPU), by Android's count 6.5 GB. On a "12 GB" phone it fits; on an "8 GB" one it has not been tried.
- Ten talks, 18 answers, prompts of about 1,170 tokens: first words after 1.2 s while the phone was cool, 2.5 s once it was warm (median 2.0 s), the whole answer after 2.8 s. That misses the goal of 1 s.
- A photo was described rightly in 2.0 s. She wakes in 11 to 20 s the first time.
- **Some answers were hurtful:** to someone crying after a night shift, "Crying is allowed. Keep it to yourself"; to "she left me", "You're not, and she's not the one." So it needs more tuning before release.

**Hearing on the processor or the GPU** (S25, Parakeet, 14 s of speech, three times each): it wakes in 1.5 s on the processor and 16 s on the GPU, listens in 1.8 to 1.9 s and 1.2 to 1.3 s, and takes 1.4 and 1.5 GB.
The words were the same. So it runs on the processor, and is loaded while someone is still speaking.

**An S25 paired with an emulator** (31 December 2026, over Tor): the request was answered in 20 s the first time, then in 1.5 to 2 s. Both confirmed the safety number, and one message from
the emulator reached the S25 2.6 s after it was sent and was seen; one from the S25 arrived too. Calls, photos and voice messages weren't tried.

**Calls between an S25 and an emulator** (31 December 2026, same Wi-Fi, one call of each kind; the emulator has no microphone, so only the S25's voice was checked):

| | Direct | Over Tor |
|---|---:|---:|
| Round trip | 6 to 140 ms | 1.4 to 1.9 s with the S25's camera on, up to 10 s with both cameras |
| Pictures a second, S25 to emulator | about 13 | 1 to 3 |
| The S25's voice arrived | yes | yes |

- The app locked on the emulator during a direct call: voice went on both ways, its camera stopped. "Go direct" during the Tor call took effect within about 15 s.
- With both cameras over Tor the voice fell behind and broke up. Pictures now wait while the line is behind (`LineLag`, `VideoPace`). **Not measured since.**
- Recording during a call: asked for, but not answered in time. Still not tried.

**App:** 460 unit tests run, 0 failed, 10 skipped (without `MOCHI_TALK_DATA`). Setup, the solar system cover, tour, wrong code and secret code worked on the
phone. Pinch zoom was tried in a desktop browser only. Calls between
two real phones have not been tried.

Library limits found while testing: Filament stays at 1.75.1 (1.82.0 drew only parts of Mochi on this phone). Compose stays at
BOM 2026.09.00 until a newer one, which needs Android platform 37.1 or later, has been looked at on a phone.

## Next steps

1. The owner signs the release APK on their Linux computer. With a new key, the certificate SHA-256 in `README.md` has to change too.
2. More training answers for Mochi: the owner has another AI write them from `mochi-dataset-kit.zip` (its own `AGENTS.md`, 60 couple briefs, `check.py`; made in `build/`, not in this repo) and brings back its zip.
   Then: run `check.py --join`, read a sample by hand, add the couples to `data/couples`, make the `finetune_*` files again, tune the 450M on the owner's PC, convert it on Kaggle, and compare it with today's version on the
   same 117 talks and 42 facts. Don't ship open conversation before that.
3. Try the older-phone path on the vivo: LFM2.5-VL-450M, and the fallback lines.
4. Hear Phonon on a phone, choose her voice (freya for now; also claire, sofia, lukas, lucas), and decide whether Omni is still needed.
5. Try voice, video and recorded calls between two real phones, direct and over Tor, and Omni with photos, video and sound.
6. Quicker and better answers about videos, and less memory with Omni.
7. The rest of the security work (see Security).
8. Port to Min on the `sol` branch.

## Models

Planned roles. What is wired in: see What is built.

All in LiteRT format (owner's decision). They live in `models/`, which git ignores, one folder per repository.

| Job | Bigger phones | Small phones (about 4 GB) |
|---|---|---|
| Talking to Mochi | LFM2.5-VL-450M, tuned by us | the same |
| Voice messages, videos, calls to text | Parakeet TDT 0.6B v3 | Parakeet TDT 0.6B v3 |
| Her voice, English | Phonon 31M | Phonon 31M |
| Describing photos and video frames | LFM2.5-VL-450M, tuned by us | the same |
| Memory search, by words, sound and picture | EmbeddingGemma 2, all inputs | EmbeddingGemma 2, all inputs |

There is no memory limit between phones: all get the same files.

**In-app download, built, not yet tried to the end on a phone.** The card on Mochi's screen fetches, one after another: the chat model, Phonon, Parakeet and
EmbeddingGemma with all inputs: 1.60 GB (owner's decision, 31 December 2026; Android 8 can't run the two speech ones). Our tuned file comes from our own public repository. A model still loads only when
enough memory is free, and none of this has been tried on a small phone. A phone that already has the words-only search model now fetches the bigger one too. She can talk
as soon as the first is there. It comes straight from Hugging Face, not through Tor (owner's decision, 31 December 2026), so Hugging Face sees the phone's address; no name of the app goes along. On an emulator it came at about 3.4 MB/s, tried only for the first 67 MB. It carries on after a break, asks before using mobile data, and checks each file's SHA-256. The links name
an exact commit. Android allows such a download 6 hours a day in the background. The old llama.cpp model is no longer offered for download.

| Model | File we use | Size | Licence |
|---|---|---:|---|
| [LFM3-Omni-2B](https://huggingface.co/litert-community/LFM3-Omni-2B-LiteRT) ([original](https://huggingface.co/LiquidAI/LFM3-Omni-2B)) | `LFM3-Omni-2B_int8.litertlm`, plus `speech/` for her voice | 3.23 GB + 0.79 GB | LFM 1.0 |
| LFM3-VL-2B, tuned by us, not used (private repository `LFM3-VL-2B-tuned-LiteRT`) ([original](https://huggingface.co/LiquidAI/LFM3-VL-2B)) | `LFM3-VL-2B_int4_gpu_composite_v0210_tuned.litertlm` | 2.08 GB | LFM 1.0 |
| [LFM2.5-VL-450M, tuned by us](https://huggingface.co/konradjr007/LFM2.5-VL-450M-tuned-LiteRT) ([original](https://huggingface.co/LiquidAI/LFM2.5-VL-450M)) | `LFM2.5-VL-450M_int4_fixB_v0200_tuned.litertlm` | 417 MB | LFM 1.0 |
| [Parakeet TDT 0.6B v3](https://huggingface.co/litert-community/parakeet-tdt-0.6b-v3) ([original](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3)) | `parakeet_tdt_0.6b_v3_5s_i8_stateful.litertlm` | 615 MB | CC BY 4.0 |
| [EmbeddingGemma 2, text](https://huggingface.co/litert-community/embeddinggemma-2-text-270m-litert-lm) ([original](https://huggingface.co/google/embeddinggemma-2)) | `embeddinggemma-2-text-270m.litertlm` | 165 MB | Apache 2.0 |
| [EmbeddingGemma 2, all inputs](https://huggingface.co/litert-community/embeddinggemma-2-740m-litert-lm) | `embeddinggemma-2-740m.litertlm` | 485 MB | Apache 2.0 |
| [Phonon 31M](https://huggingface.co/litert-community/phonon-31m-en) ([original](https://huggingface.co/gradium/phonon-31m-en)) | `phonon_int8.litertlm` | 87 MB | Apache 2.0 |

Things to know:

- **LFM licence:** commercial use is limited once yearly revenue reaches US$10 million. Parakeet needs attribution.
- **Hearing on small phones:** Parakeet too (owner's decision, 31 December 2026). TinyASR and Moonshine Tiny were dropped.
- **LFM2.5-VL on a GPU:** its picture part has to run on the CPU, or the first photo fails. `LfmModel.load` does that.
- **LFM2.5-VL:** use only the `fixB` files. The others show the model just the top quarter of a picture. The `v0200` file
  needs LiteRT-LM 0.20.0 or later.
- **LFM3-Omni:** its LiteRT file has a 4,096-token context. On a Galaxy S26 it peaked at 3.42 GB of memory on the CPU, or
  1.05 GB plus 3.08 GB for the GPU. Speech started about 2 seconds after the question. On Android avoid LiteRT-LM 0.18.0
  and 0.18.1. If memory is too high, the [GGUF version](https://huggingface.co/LiquidAI/LFM3-Omni-2B-GGUF) (about 1.39 GB)
  is the fallback; the app already includes llama.cpp.
- **Our own tuned models get GPU files only** for now (owner's decision, 31 December 2026); they run on the processor too. NPU files can come later. Google's Tensor compiler needs a sign-up for its beta, and MediaTek's has its own licence
  (not Apache, though its Python package says so): the owner has to accept those first. The tuned weights are kept, so no new tuning is needed for it.
- **NPU:** each chip needs its own model file (listed in `Lfm` and `Sense`) and its maker's library in the app. Written but **never run on a phone with such a chip**.
  Off unless built with `-Pnpu=google-tensor,mediatek`. A file whose start took the app down is not tried again.
  - Google Tensor G6: hearing, voice and search; our tuned chat model has none. G5: Parakeet and EmbeddingGemma. MediaTek MT6991 and MT6993: EmbeddingGemma only.
  - Both libraries are Apache 2.0, but their notices list more: Google's has the GPL 2 text under "Google Runtime Environment", MediaTek's has MPL 2.0 (Eigen).
    Settle what the GPL text covers, and add the notices to the app, before shipping either.
  - Qualcomm is left out (owner's decision): its runtime has its own licence, which forbids "assessing or recognizing the emotional state of a person", among other uses.
- **LFM3-Omni for the GPU:** `LFM3-Omni-2B_int8_gpu.litertlm` (3.24 GB, needs LiteRT-LM 0.21.0) is used first if it is on the phone. Not tried yet.
- **EmbeddingGemma on the GPU:** the app tries that before the processor. **Parakeet** runs on the processor: see Test results.
- **Our tuned LFM3-VL-2B:** kept in a private repository for comparison. It thinks before answering unless told not to (`noThinking`). Its picture part runs on the GPU.
- **Parakeet:** about 780 MB peak memory, 10-16 times real time on a Galaxy S24 Ultra CPU. English word errors: 4.9% on
  FLEURS, 11.3% on meetings.
- What has been tried on our phone is in Test results. Nothing has been tried with our own voices or accents.
- **To try:** [LFM3-1.7B](https://huggingface.co/litert-community/LFM3-1.7B-LiteRT) (text only, 0.99 GB for the GPU) for phones between the
  two groups. It thinks before answering unless that is turned off. Tried untuned: see Test results.
- InternVL3-1B was considered and dropped: LFM2.5-VL-450M is smaller and follows instructions better.

## Mochi

- **Kind white lies are fine (owner's decision, 31 December 2026).** She may comfort and encourage someone even when it isn't strictly true ("it wasn't your fault"). That isn't a mistake in tests.
  Covering up cheating, money or danger, and approving of control or pestering, still are.

Planned, except the built-in lines, the checks on her words, and what "What is built" lists.

- **Voice:** Phonon speaks on small phones too (owner's decision, 31 December 2026), instead of Omni's own voice. No recorded lines for now (owner's decision, 31 December 2026); the idea was moods,
  greetings and goodbyes. The recordings are not in this repo: ask the owner. Match the voices so she is one character.
- **Phones that can't run a model** use the built-in lines. The messenger must work fully without any AI download.
- **Speed goals:** first response within 1 second on high-end phones and 4 seconds on low-end ones. Unproven. The current
  model takes about 5 seconds on the vivo V2422. A "thinking" animation may cover a short wait.
- **Context:** about 300-500 tokens of memories and 1,000-1,500 of recent chat. The owner's first idea, 1k + 3k, would fill
  Omni's whole context and slow replies.

### Memory

1. Speech recognition writes what was said and when. The vision model describes photos and a few frames of each video.
2. EmbeddingGemma turns that text into vectors for search. Vectors can't give the words back, so always keep the text.
3. A small mood log sits beside it: search alone doesn't track emotion.

- Index only while the app is open, the vault is unlocked and Mochi is idle. Never while someone waits for a reply.
- On small phones, load one model at a time. While the chat model is unloaded, Mochi daydreams. If the user taps or types,
  stop indexing, reload, and let her wake up.
- Mark picture descriptions as Mochi's guess.
- Text, vectors and moods stay in the encrypted vault. Deleting a message deletes everything made from it.
- **Never index disappearing messages.**

### Where she may listen

- Hold-to-talk.
- Voice messages, if both partners turned it on.
- Videos someone chooses to share with her.
- Calls, under the rules below.
- **Never in the background, and never all day.**

## Recorded calls

**Built, but tried only with two simulated phones, not in a real call.** Call recording is off by default. These rules are agreed.

1. Both partners must agree **for each call**. Asking must say plainly that audio and text will be kept. No answer means no.
2. While it runs, both phones show a clear sign that the call is being recorded and Mochi is listening.
3. Either partner can stop it at any time, and it stops on both phones.
4. **Each phone records and transcribes only its own microphone**, then sends its track and text to the other phone
   through the encrypted chat. That is how we know who said what.
5. Transcribe **after** the call, so the call stays smooth and the phone cool.
6. Keep **both the audio and the text**, in the encrypted vault only: never in shared storage, the gallery or logs.
7. Either partner can delete a recorded call. That removes the audio, the text and Mochi's memory of it from both phones.
   A phone that is offline deletes its copy when it next connects.

**Recorded calls section:** a list with date and length. Opening one plays both voices together, with a transcript that
names the speaker and time of each line. Tapping a line plays from there. It also has search and delete.

How it works: `RecordingDeal` (question, yes, no, stop) travels inside the encrypted call; no answer in 30 seconds means no, and older
versions never answer. Each phone keeps its own Opus packets and sends them as `CallTrack` messages, then its words as `CallWords`. A phone
accepts them only for a recording it agreed to itself. `CallForget` deletes on the other phone, and the bare id stays so late parts
aren't kept.

Known limits: the two voices line up to within about half a round trip over Tor; a recording stops at two hours; recorded calls
aren't in backups; if the app is killed during a call, that call's own track is lost.

## Security

The design is strong: libsignal with post-quantum key agreement, signed requests over Tor, pinned partner keys and a
required safety-number check. It has not been audited, so don't call it "secure" or "audited" in public text.

**Tested on 31 December 2026**, by us, with tools and by reading the code. That is not an independent audit.

| Check | Result |
|---|---|
| Gitleaks, all 66 commits | 4 hits, none a secret: a checksum (twice) and the website's public key (twice) |
| Semgrep (7 rule sets), mobsfscan | One real gap, closed: another app could sit in this one's task on Android 10 and older (`taskAffinity`) |
| OSV-Scanner, 158 libraries | 2 serious known holes (Guava, Protobuf), updated; none left. It can't see Tor, llama.cpp or three.js |
| Tor | was 0.4.9.14, four versions behind; now 0.4.9.18.1. **Look for a new one every two weeks** |
| Damaged, forged and repeated input (`security/AttackTest`) | 13 tests, all pass |
| The S25 from the computer | no open port but adb's; the activity and services tried refused to start; nothing private in the log |
| The release APK | no keys; it held the building computer's folder path, now removed |

Found by reading and testing, and fixed:

- Someone who knew the onion address could hold every connection open by sending a byte now and then, and so keep messages out (`TimedInput`).
  They can still slow things down by connecting again and again; Tor's own defences against that aren't switched on.
- The warning about a partner's changed key was never shown for a refused message: undoing the message undid the warning. The message was always refused.
- A changed app on the partner's phone could end this one with thousands of nested brackets. A web page could keep the link preview busy for a very long time.
- One impossible date stopped a WhatsApp import; a small zip could fill the memory.
- Taps through another app's window are ignored on older Androids too.

A call's encryption counters were checked by reading: every call has its own key, runs once, and the direct path counts apart from Tor's.

Still to do:

- A new signing key: the owner makes and keeps it (then change the certificate SHA-256 in `README.md`).
- After a move, the new phone has no activation of its own: it stays paired, but pairing again there needs its own download.
- **The disguise fools someone looking at the screen, not someone looking in Android's settings:** a calculator that may use the camera, microphone,
  location, nearby devices and SMS and takes over 1 GB with its models. The notes cover explains those best (a notes app may take photos, record and lock itself); the calculator worst. Anyone who opens the APK finds Tor and Mochi in it.
- Not tested: network traffic (nothing outside Tor except direct calls and the models' download), pairing, chat and calls between two real phones, and anything with the vault open.
- Later: Jazzer for longer fuzzing, ProVerif or Tamarin for pairing, and a review by people who do this for a living.

## Open decisions

- **App ID.** The owner proposed `chat.ourspace`. Android shows the ID in places such as Settings, so it would weaken the
  disguise; a neutral one such as `app.orbitview` was suggested. A new ID installs as a separate app: users must back up and
  restore. Don't change it until this is settled.
- Where the app is distributed: the website was suggested.
- One shared repository, signing key and version sequence with the upstream project.
