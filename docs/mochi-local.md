# Mochi on the device

Chat awareness starts off. The setting in the current vault must explicitly enable it before the pet screen reads either side's recent messages. During SOS, Mochi uses the emergency behavior. The classifiers are independent of the optional voice download.

## Emotion model

`app/src/main/assets/pet/emotion-v2.bin` is the compressed JSON export of the v2 emotion notebook. Training used 240 fictional examples from 80 conversation families in English, Tamil and Tanglish. Grouped cross-validation got 191/240 correct, with 11 false tension flags and 6 missed tense examples. These are synthetic evaluation results for the classifier alone.

The existing analyzer has priority. When it has no answer, Mochi can score the last four nonblank text messages from the last hour. Both speakers must be present. A turn longer than 512 UTF-16 units skips this extra step. The label must be non-neutral with a softmax score of at least 0.60, or 0.70 for tension. These are conservative heuristics. The scores have no real-world calibration.

The analyzer gives the voice a single mood label. Raw turns stay in memory during analysis. A classifier-only prediction cannot trigger a spoken fight or reconciliation event. When weights are unavailable, the app keeps using its original rules.

## Movement and expression

`play-guard.bin` uses the same 18,000 character features for a pause decision and an optional three-class expression model. Both run in memory. An expression needs support from the context and latest message. Reciprocal phrases can distinguish shared joy from an unpleasant topic. A recent direct request for space suppresses play. The pause also suppresses regular voice lines and cannot generate a chat event, change care statistics or contact anyone. The spoken chat events remain subject to the original rule evidence. A pause is not a threat assessment.

Rebuild the candidate with `tools/pet_training/signals/export_guard.py` in the training environment. It writes to `reports/mochi-release-candidate`. Verify the digest in `guard.json` against the copy in `app/src/main/assets/pet`. After release compilation, run `tools/pet_training/signals/kotlin_check.ps1 -ReleaseAudit` for the replay and motion checks. The separate multilingual research weights stay outside the APK. The full research baseline is documented in `reports/mochi-v2-signals/RESULTS.md`.

## Optional voice build

A standard build keeps the release model and download settings. To include a verified experimental voice, supply its absolute path and the lowercase SHA-256 recorded by the trusted training run. The build copies only this file, verifies the copy, and packages it as `mochi-v23.gguf`. Keep model files, adapters and notebook logs outside Git.

```powershell
$gguf = (Resolve-Path '.\share\Mochi-Training-v2\voice-recovered\pet-brain-1.5b-q4_k_m.gguf').Path
$sha256 = '25799e4a5e0c24e6ff5e5ad59838598dff982aab6e134f715ef565b4b1ab6701'
.\gradlew.bat :app:assembleDebug "-PmochiVoice=$gguf" "-PmochiVoiceSha256=$sha256"
```

For a smaller follow-up build that can reuse the installed candidate, supply the same digest alone. Omitting both options switches back to the original model. The two voices have separate private files. A failed verification or load falls back to the release path.

The example pin identifies the private V2.3 export of Qwen2.5-1.5B-Instruct, quantized to Q4_K_M (986,054,688 bytes). The run used 933 fictional training examples and 141 evaluation examples. Validation loss over the three epochs was 0.802, 0.627 and 0.631. The export uses the last epoch. On Android 10 and newer the voice host checks for severe or higher thermal status before starting generation and while streaming. Loading is skipped when already too hot. A device test is needed to measure heat and frame rate under sustained use.

All six general format checks passed both on Kaggle and with local CPU inference. Two tense prompts returned the same sentence. Under the app's event-specific grammar, nine of ten first responses passed the Kotlin checks with seed 7. The rejected greeting claimed hunger at a hunger value of 32. Replaying that case with seed 8 passed. This is a small offline diagnostic. The app chooses its own retry seed, and its behavior on a phone still needs verification.

## Checks

```powershell
.\gradlew.bat :app:testDebugUnitTest
python tools/check_mochi_clips.py
```

The tests cover example probabilities, input boundaries, fallback behavior, model installation, animation rules, motion and clip transitions. Check the rendered results and memory use on a phone before distributing an experimental build.
