# Mochi 3D and communication: progress

Branch `pet3d` (local only: never push or merge). One commit per phase. If a session restarts, read this first.

Rules: test only on `app.pocketcalc.debug` (never touch `app.pocketcalc`); pet memory, notes and nicknames stay in the
vault; nothing private in logs; never commit the .gguf; SOS never uses the AI and she stays calm; no Filament
upgrade, no custom materials, no physics engine, no fur.

## How it fits together

- `pet3d/MochiStage.kt`: Filament + gltfio. Loads `assets/pet/mochi.glb`, plays clips, exposes bones and face shapes.
- `pet/BunnyMotion.kt` (existing 2D engine): planned moves, moods, touches, idle life, breathing, blinks, gaze.
  The 3D Mochi takes her acting from its pose, so 2D and 3D behave alike.
- 3D pipeline each frame: clip (gltfio) -> live movement (BunnyMotion pose on bones) -> physics (own springs,
  fixed 60 Hz) -> update bones.
- `ui/Mochi3D.kt`: transparent TextureView, paced 60 fps busy / 30 idle, stopped and freed when hidden.
- Bunny lab (debug only): every mood, move, touch and physics action, sliders, measurements.

## Phases

| Phase | State | Commit |
|---|---|---|
| Step 1: Filament shows mochi.glb | done | 4513487 |
| 1 Solid base | done (emulator) | see git log |
| 2 Alive | done (emulator) | see git log |
| 3 Physics | done (emulator) | see git log |
| 4 Faces | done (emulator) | see git log |
| 5 Reactions | done (emulator) | see git log |
| 6 Her voice | done (emulator) | see git log |
| 7 Final check | done on the emulator; phone checks pending | see git log |
| Ball (only if all works) | not started: the phone checks are still pending | |

## Numbers (vivo V2422, Snapdragon 695)

Step 1, 60 s runs, cap 60 fps:

| Run | avg fps | lowest second | frames > 34 ms | worst gap | PSS |
|---|---|---|---|---|---|
| no brain | 57.6 | 54 | 39 | 67 ms | 232 MB |
| brain loaded | 57.4 | 54 | 47 | 67 ms | 859 MB |
| brain talking | 55.3 | 49 | 57 | 101 ms | 901 MB |

Load to first frame 0.3-0.5 s. 3D adds ~100 MB PSS.

## Problems and decisions

- Filament 1.75.1: 1.76+ needs compileSdk 37 (no upgrade allowed anyway).
- gltfio's ubershaders can't do sheen together with clearcoat: the fur/scarf sheen is dropped. No custom materials.
- This Adreno driver has GPU timer queries disabled in Filament: GPU ms is not trustworthy.
- Source files are in `neat _model/` (not pet_3d); only mochi.glb ships. Left untracked.

## Phase 1 notes

- 60 fps cap while busy (touch, move, clip, fall), 30 idle; stopped and Filament destroyed on ON_STOP, rebuilt on ON_START.
- Menu on Mochi's screen: "Show her in 3D / 2D", saved in the vault (PetKeeper.in3d), 2D default.
- 3D failure or < 18 fps for two 4 s windows -> back to 2D for that visit (Bunny lab ignores slowness).
- PetModelHost: brain loads on open, unloads 60 s after the last close, at once on low memory (checked on the
  emulator with am send-trim-memory: PSS 644 -> 180 MB). Brain threads run at background priority (fix for the 101 ms
  pause: needs the phone to confirm).
- Emulator (not representative): 29.7 fps idle-capped with the brain talking, first frame 1.9 s.
- Native heap doesn't shrink right after hiding (allocator keeps freed pages); check it doesn't grow over 20 reopens.
- The old hand-made GLES 3D bunny is removed (Pet3D, BunnyRenderer, tools/bunny3d).

## Phase 2 notes

- MochiActor.live puts BunnyMotion's pose on her bones: lift/shift/lean/spin/flip on root, squash with the same
  volume (max 20%) plus breath, chest breathing, head yaw/pitch/roll from gaze (eyes can't move: she turns her head,
  limits yaw 40, pitch -25..30, roll 30), arms out/up/behind, ear base angles (mood droop), tail, scarf.
- Clips for jump, wave, eat, sleep, dance (0.9-1.1x speed, sleep slower), 0.2 s crossfades; the 2D acting gives way
  while a clip plays; any touch stops a clip (blend back to Idle).
- BunnyMotion: blinks every 2-6 s, 1 in 4 doubled; head drifts back 1 s after the finger leaves; fidgets (weight
  shift, ear twitch, head tilt, look round) every 2.5-6 s, never the same twice; move blend 0.2 s.
- Face shapes ease over ~0.2 s (MochiFaces table, tuned in phase 4).

## Phase 3 notes

- pet3d/MochiPhysics.kt, plain Kotlin, fixed 60 Hz steps (max 8 per frame; gaps > 0.25 s skipped), speeds clamped,
  NaN resets. SoftBone springs on ear1-3.R, ear1-4.L (tips floppier, whip from the segment above), tail, scarf1-2;
  limits per bone in her body's axes (turn with her). Ears 3 Hz/0.35, scarf 2 Hz/0.3, tail 5 Hz/0.4, squash 4 Hz/0.3.
- Driven by each bone root's acceleration (inertia) and the phone's tilt (accelerometer, only while shown).
  3 jolts > 14 m/s² within 1 s = dizzy 3 s (head circles).
- Body: squash/stretch (same volume, max 20%; clip jumps squash on landing, no extra gravity on the Jump clip),
  picked up (hold 0.3 s then move, a fast flick, or move after a hug) she hangs and swings (max 63°), legs and
  arms dangle, surprised face; let go she flies, bounces off floor/edges/ceiling, lands upright, shakes it off
  (wiggle), hops home. Springs sleep after 0.5 s of stillness.
- Touches shared by Mochi's screen and Bunny lab: ui/PetTouch.kt (tap, stroke, belly tickle, hold-to-hug, carry,
  throw). Bunny lab: drop/throw/shake/tilt/poke buttons, sliders for Hz, damping, gravity.
- 220 unit tests pass (MochiPhysicsTest: settle, overshoot, limits, 15 fps = 60 fps, stiffest settings stable at
  15 fps, NaN, pauses, throw ends upright at home, hanging, sleep, dizzy, rig maths).
- Emulator: drag/throw/land/hop home seen. Tilt and dizzy only unit-tested (the emulator's sensor doesn't move).

## Phase 4 notes

- 10 moods = face shapes (MochiFaces) + posture (MochiMoods: head down/tilt, ears out/back, paws up, arms out)
  eased in over ~0.5 s. All 10 checked by eye on the emulator (screenshots in the session).
- Mood moves her: BunnyMotion.feel() (shared by Mochi's screen and Bunny lab): excited/playful energy 1.5,
  sleepy 0.55 + droop, sad droop 1 + 0.7; 3D springs bounce 1.35 excited, 0.7 sleepy, 0.75 sad.
- Effects over her face (ui/Mochi3DEffects.kt), placed from her head bone each frame: deeper blush (shy, loving,
  holding), beating heart eyes (loving), falling tears (sad), circling stars (dizzy).

## Phase 5 notes

- All 15 AI animation names work in 3D: clips for jump, wave, eat, sleep, dance (speed varied 0.9-1.1, sleep 0.6-0.8);
  the other 10 built live from BunnyMotion's moves + physics + face shapes + effects. Spin is a real 3D turn.
  A contact sheet of all 15 was checked on the emulator. Fixed: a live move now takes over from a running clip.
- Touch (ui/PetTouch.kt, same code on Mochi's screen and in Bunny lab): head tap (pat), stroke, belly tickle (3 quick
  back-and-forths), poke (belly/feet tap), ear touch (3D ear flick), hold to hug, pick up and drag, throw. Each touch
  stops any clip and reacts on the next frame: touch to frame 22 ms, slowest 31 ms over 10 taps (emulator).
- Every reaction varies: BunnyMotion's pace/size/mirror, clip speed, ear flick and jiggle strength (0.8-1.2).
- Touch never waits for the AI (it's not connected to touches at all; phase 6 keeps it that way).
- Bunny lab: slow motion (quarter speed) to look at moves closely.

## Phase 6 notes

- Mochi's screen now talks with the AI brain (pet/PetTalk.kt -> PetSpeaker -> PetModelHost), with PetRules,
  PetMemory (from the vault, PetKeeper) and the built-in backup lines. Her body reacts at once (built-in move for
  the event), the words follow; the brain's own move plays too if she's free. No words within 4 s, or no brain, or a
  failure: a built-in line. The words type out (35 ms a character) while her mouth moves (BunnyMotion.talk).
- The brain is opened while her screen is shown and let go when it hides (unloaded a minute later).
- SOS (pet/SosCalm): raised where an SOS arrives (Session.onSos) and where one is sent (MapScreen). For 30 min she
  is calm (mood CALM), no rare moments, no idle whims, no hearts/floaters, no pick-up, only look-around/nuzzle moves;
  words only from the SOS lines (PetSpeaker never sends SOS to the model).
- Found and fixed a crash: PetLines.fill used Regex("\{P}"), which Android's ICU regex rejects (JVM tests passed):
  any backup line would have crashed the screen on a phone.
- Emulator, 10 replies in Bunny lab: 9 from the brain, 1 backup (the first, at 4.0 s); first words 2.6-4.0 s,
  average 3.1 s; total 53.6 s including typing. (Emulator timings, not the phone's.)

## Phase 7 (emulator: Android 16 x86_64, 2.5 GB; its fps says nothing about a phone)

| Check | Result |
|---|---|
| 10 min of scripted play (taps, ears, strokes, tickles, hugs, throws, move buttons), brain loaded | no crash; 57.5 fps average, 60 frames > 34 ms of 34,435; minutes 2-10 worst 33-83 ms; minute 1 one 5.4 s stall (brain loading on a 2.5 GB emulator, to check on the phone) |
| Touch to her next frame | 3-10 ms each minute, slowest 41 ms |
| Memory over 10 min (brain loaded) | 622-631 MB PSS, flat |
| Leave and reopen 20 times (waiting for Android to really stop the app) | 3D freed and rebuilt 20/20, same process (no crash), drawn every time (no black screen), PSS 615-640 MB, no growth |
| 10 AI replies (Bunny lab) | 9 from the brain, 1 backup line at 4.0 s; first words 2.6-4.0 s (avg 3.1 s); 53.6 s total incl. typing |
| Unit tests | 222 pass |
| Battery (2D vs 3D idle, mA) | not measured: needs the phone unplugged (emulator has no real battery) |
| V2152 | not connected |

Bunny lab extras for this: `--ei soak 600` logs fps/pauses/memory each minute (MochiSoak), `--ez voice true` runs the
10-reply test (MochiVoice); "3D freed/started" logged by the 3D view. Logs hold numbers only, never her words.

## Phase 7 on the vivo V2422 (phone back, 2026-12-23 night)

| Check | Result |
|---|---|
| 3D + brain talking nonstop, 60 s (same as Step 1) | 57.0 fps, lowest second 50, 52 slow frames, worst gap 100.7 ms (Step 1: 101 ms: background priority for the brain did NOT remove it), 12 replies |
| 10 min of scripted play, brain loaded | no crash; 56.3 fps average, 449 of 33,803 frames > 34 ms (1.3%); worst 318 ms in minute 1 (brain loading), 50-84 ms after |
| Touch to her next frame | 4-11 ms per minute, slowest 74 ms |
| Memory over 10 min | 887 -> 830 MB PSS (falling, not growing) |
| Leave and reopen 20 times | 3D freed and rebuilt 20/20, same process, drawn every time, PSS 903-912 MB, no growth |
| 10 AI replies, 4 s limit | all 10 were backup lines at 4.02-4.09 s: on this phone a reply takes ~5 s, so the brain never makes it in time |
| Battery, 2D vs 3D idle | not measured: the lab was reopened during the run and the test restarted each time (fixed: it now runs once per app run); needs one more 8-minute run unplugged |
| V2152 | not connected |

Problems found on the phone:
- The 4 s word limit is shorter than this phone's ~5 s replies: every line is a backup line. Options: allow ~6-7 s, shorter replies
  (fewer max tokens), 4 threads, or show the backup at 4 s and swap in the brain's line if it lands soon after.
- The ~100 ms worst pause while the brain writes is still there (the brain's threads at background priority didn't fix it).
- Her left ear (the floppy one) doesn't look right: the user saw it and said leave it for now.
- Fixed on the phone: the 3D test screen didn't frame her (huge, seen from below); unplaced 3D views now frame themselves.

## Still needs testing on the phone

- Battery, 2D vs 3D idle: Bunny lab -> "battery test" (or adb: --ez battery true), unplug, leave it 7 min, plug back in,
  then: adb shell run-as app.pocketcalc.debug cat files/mochi_battery.txt
- The V2152 (not connected).
- On the vivo the stall while the brain loads is 318 ms (5.4 s on the emulator).

- Phase 3: real tilt and shake; does hold-then-move feel right for picking her up.

- Phase 1: worst pause with the brain talking (was 101 ms); 60/30 pacing feel; memory freed when hidden.

## Communication, security and the shareable build (branch tor-unix, 2026-12-23 night)

Done and committed:
- c335fab Tor's SOCKS and control ports and the onion inbox are Unix sockets in the app's private folder: no other
  app can find them (the old installed build had 3 loopback listeners; the new one has none, seen on the vivo and in
  the release build on the emulator). Map tiles keep working over TLS (TlsStreams).
- a06e218 Link to the partner kept warm always (ping every 75 s), warm link gets 10 s, idle timeout 15 min; SOS
  first in the queue and by SMS if not delivered in 15 s (number set on the map, in the vault); chat header says when
  their phone isn't reachable; heart button pops hearts on every tap, touches buzz up to 10 min late.
- f5d976b Direct calls: voice straight between the phones (UDP, set up inside the Tor call, sealed with the call key),
  Tor as the fallback; call screen shows "direct" or "via Tor"; accepting waits 60 s.
- 6fc90cc 0.2.0: Pair screen "Send it to them" + Copy keep the app unlocked 2 min (remote pairing works); chat
  formatting *bold* _italic_ ~strike~ `mono`; Tor KeepalivePeriod 60 and CircuitsAvailableTimeout 86400; README;
  docs/sharing-guide.md.

Shareable build: share/PocketCalc-0.2.0.apk (app.pocketcalc, versionCode 2, signed with
D:/android/keys/pocketcalc-release.jks, cert SHA-256 9e9dac42...6482: installs over 0.1.0 keeping chats) and
share/HOW-TO-INSTALL-AND-PAIR.md. Smoke-tested as app.pocketcalc.rtest on the emulator: setup, vault, unlock, Tor,
no listeners, pairing code. Not tested between two phones: messaging after the changes, direct calls, SMS backup.

Open:
- AI replies on the vivo take ~5 s, the limit is 4 s, so it says backup lines; user hasn't chosen (longer limit, or
  backup first then swap).
- Mochi's left ear looks wrong (user: leave it for now). Battery 2D vs 3D not measured. ~100 ms pause with the brain.
- Latency floor over Tor: 1-2 s per message on a warm link; first contact up to a minute.
