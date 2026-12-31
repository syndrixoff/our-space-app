# Measuring chat understanding and pet personality

Keep these fictional diagnostics out of training. The app's existing Qwen examples supply the chat mood. They teach an appropriate reaction and cannot teach how to infer mood from a conversation.

## Run the current mood baseline

From the repository root in PowerShell with JDK 17, build debug classes first if needed with `./gradlew.bat :app:compileDebugKotlin`. Point GRADLE_USER_HOME at the Gradle cache used by the build.

```powershell
$stdlib = (Get-ChildItem "$env:GRADLE_USER_HOME/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.2.20" -Recurse -Filter kotlin-stdlib-2.2.20.jar | Select-Object -First 1).FullName
$dir = 'tools/pet_training/context_eval'
java -cp "app/build/tmp/kotlin-classes/debug;$stdlib" "$dir/ContextEval.java" "$dir/cases.psv"
```

Each line holds an ID, expected pet cue and four alternating turns A/B/A/B. Neutral means stay quiet. External stress can deserve comfort without implying conflict. The language variants share scenarios, so these 30 cases represent only ten scenario families. Review labels with fluent speakers. This suite diagnoses errors and cannot estimate real-world accuracy.

## Prepare conversation training

Use fictional or appropriately licensed conversations. Preserve speaker turns, negation, repeated letters, code switching and emoji. Vary turn counts, consecutive messages from one speaker, gaps and speaker order. Annotate affect, target (partner, external, self or unclear), interaction (play, tension, repair attempt, mutual recovery or ordinary), and whether a reaction is welcome separately. Let reviewers mark ambiguity. Include a refusal of an apology and requests for space. An apology alone cannot establish reconciliation.

Assign conversation families to train, validation and blind test before paraphrasing or translation. Keep all windows, translations and spelling variants of a family together. Compare a last-message baseline with multi-turn predictions. Tune the threshold for speaking up on validation only. Report false tension alerts, missed tension, abstentions and per-language macro F1 on unseen families. Repeat after mobile quantization and measure latency and memory on the phone.

## Test personality separately

Run `python tools/pet_training/context_eval/personality.py` to emit JSONL. For each pair, pass only messages to the voice model using the same seed, grammar and empty generation history. Repeat across seeds. Keep pair and variant outside the prompt. Record checked replies, retries and fallbacks separately. Compare with a memory-free control.

Blind reviewers to variant order. Ask which response fits which profile and allow ties. Track forced references, repetitions and invented memories. A hug can stay a hug without mentioning mangoes. Test cross-profile isolation by switching profiles on the same loaded model and after a memory wipe.

For a future opt-in profile, learn harmless preferences such as playful versus quiet responses from explicit feedback. Keep conversation mood temporary. Never learn a permanent personality trait from conflict, reuse private quotes or treat silence as rejection. Clear the profile on reset and exclude it from network sync. The current probes use the existing memory schema only.
