# Mochi 3D: progress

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
| 2 Alive | in progress | |
| 3 Physics | | |
| 4 Faces | | |
| 5 Reactions | | |
| 6 Her voice | | |
| 7 Final check | | |
| Ball (only if all works) | | |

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

## Still needs testing on the phone

- Phase 1: worst pause with the brain talking (was 101 ms); 60/30 pacing feel; memory freed when hidden.
