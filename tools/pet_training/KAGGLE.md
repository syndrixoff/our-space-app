# Mochi training and animation checks

Import one notebook at a time into a private Kaggle notebook. Both files include their fictional examples. Never attach chat exports, vaults, app backups, private nicknames, signing material or device logs. Kaggle runs in the cloud. Android inference stays on the phone.

| Notebook | Settings | Output |
|---|---|---|
| `mochi_emotion_kaggle.ipynb` | CPU, internet off | `emotion/metrics.json` and experimental JSON weights |
| `mochi_voice_kaggle.ipynb` | GPU, internet on for packages, public Qwen weights and llama.cpp | GGUF and SHA-256 manifest in the working directory after the checks pass |

Run all cells in a fresh session. Keep the notebooks separate. Training the voice teaches a response to a mood tag. It cannot improve the logic that derives the tag. The classifier is a small reproducible baseline. Its JSON weights have no Android loader. Neither notebook changes the installed app.

To rebuild both notebooks, run `python tools/pet_training/make_kaggle.py`. If the voice data changed, first run `node tools/pet_training/make_colab.js` to refresh the source notebook. The generator checks the embedded training rows and parses each code cell.

## Local diagnostic results

The CPU notebook trained on 60 fictional exchanges from 20 families. Four-fold evaluation kept each family's three language variants together. Macro F1 was 0.579. This is too little data for a release decision.

| Development challenge | Existing keyword analyzer | Experimental classifier |
|---|---:|---:|
| English | 8/10 | 8/10 |
| Tamil | 8/10 | 7/10 |
| Tanglish | 8/10 | 8/10 |
| Tense cases detected | 2/6 | 4/6 |
| False tension flags | 2/24 | 2/24 |

Keep the deployed analyzer until a candidate improves on independent, fluent-speaker-reviewed conversations. Include speaker reversals, external stress, teasing, unresolved apologies, short acknowledgments and requests for space. See [the evaluation guide](context_eval/README.md). Never infer that an apology alone resolved a disagreement.

## Animation checks

Run `python tools/check_mochi_clips.py` and `./gradlew.bat :app:testDebugUnitTest --tests "app.pocketcalc.pet*.*"` from the repository root. The first reads actual GLB channels. The second exercises the decision rules, motion engine, clip scheduler and existing physics tests.

| Situation | Intended presentation |
|---|---|
| Active SOS | Calm expression, no celebration or emitted hearts |
| Tense | Worried expression, look around, gentle movements |
| Low | Sad expression, quiet nuzzle |
| Low energy or midnight through 05:59 | Rest, suppress active celebrations |
| Loving while awake | Loving expression and heart eyes |
| Cheerful while awake | Happy expression and dance |
| Neutral or chat sensing off | Ordinary care and time-of-day behavior |
| Reduced motion | Face feedback without starting a reaction clip |

The chat state is temporary. Care scores remain unchanged. The existing screen checks chat when opened, when speaking and about every 30 seconds while present. The simulations exercise declared states and transitions, not every possible message or device. Review actual renders in both 2D and 3D on phones, including interruption during a dance, changing accessibility settings, a slow generated reply, a new SOS, and switching mood sensing off mid-reaction. Check facial overlays, clipping, timing, frame pacing and whether the words match the gesture.
