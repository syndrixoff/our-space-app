# Mochi V4 · Google Colab training plan

**Draft for review.** Train a multilingual mood classifier on fictional conversations in Colab. Run all analysis of couples' messages, personalization and reaction selection on the phone. Keep the V2.3 voice and V2.4 debug configuration available for comparison and rollback.

## 1. Start with one decision

Can Mochi tell when someone is upset **with their partner** versus upset **about something else**? The [V2.4 audit](../../reports/mochi-v2.4-audit/MASTER_AUDIT.md) found 43 of 308 fictional conflicts with one false tension label. The V3 experiment found 123 with 24 false tension labels. Neither run established Hindi or Hinglish performance.

Begin with **700 fictional windows**, 100 per category below. Include the following contrasts in multi-turn exchanges with both speakers identified. These examples are drafts for native-speaker review.

| Key turn | Context | Expected behavior |
|---|---|---|
| “मैं तुमसे नाराज़ हूँ।” | Both partners describe an unresolved disagreement | Quiet, concerned pose. No hearts or blame. |
| “मैं तुमसे नाराज़ नहीं हूँ, ऑफिस की वजह से परेशान हूँ।” | One partner reassures the other | Gentle company. No fight cue. |
| “Tumne phir meri baat ignore ki.” | The partner says sorry, but the first speaker still feels hurt | Stay quiet. No celebration. |
| “Haan, ab sab theek hai ❤️” | Both partners acknowledge a repair | Gradually return to warmth. |
| “Haan haan, sab theek hai 🙃” | Tone unclear | Neutral idle. No claim that they made up. |

Have two fluent reviewers independently label the pilot. Resolve disagreements or mark the window ambiguous. Check confusion by language and revise the labeling guide before scaling. Count the pilot toward training and validation only. The first deliverable is a reviewed pilot, a label guide and a baseline error report.

## 2. Build and protect the dataset

| Primary category | Proposed training and validation windows |
|---|---:|
| English | 5,000 |
| Hindi in Devanagari | 4,000 |
| Hinglish including Roman Hindi | 4,000 |
| Tamil | 4,000 |
| Tanglish | 4,000 |
| Mixed languages and scripts | 3,000 |
| Emoji-heavy and ambiguous | 2,000 |
| **Total** | **26,000** |

- Assign each window one primary category for counting. Tag all languages, scripts and phenomena separately. Include short replies, spelling variants, teasing, quoted arguments, affection, low mood, grief, boundaries and changing emotions.
- Store fictional speaker IDs, ordered turns, time gaps, family ID, language tags, mood, target of distress, repair status, acceptable reactions, forbidden reactions and reviewer status. Preserve the app's five moods. Record uncertainty separately so the app can abstain.
- Split approximately 90% for training and 10% for validation by family. Keep translations, paraphrases and overlapping turns together. Check normalized duplicates and near matches across splits. Track distinct families alongside row counts.
- Commission a separate blind evaluation set from independent writers. Initially aim for at least 300 non-conflict and 100 conflict cases per category, plus multi-step timelines. Report uncertainty and expand where evidence is weak. Keep it local until model and thresholds are frozen. Use the existing audit bank for regression checks.

## 3. Run the experiment in Colab

Plan a new notebook called `Mochi_Emotion_V4_Colab.ipynb`. The existing [V3 emotion notebook](../../share/Mochi-V2.4/Mochi-Emotion-V3.ipynb) can reproduce the small CPU baseline. The existing [Colab voice notebook](mochi_brain_colab.ipynb) trains a different component.

| Cell group | Action and output |
|---|---|
| Environment | Record Python, package versions, RAM, GPU availability, random seeds and run ID. Run a tiny smoke test before a long job. |
| Data checks | Load only reviewed fictional training and validation files. Verify schema, checksums, label balance, family separation and language counts. Stop on leakage. |
| CPU baseline | Refit the [V3 character classifier](v3/train.py) on the new split after adapting its input reader. Save per-language scores and confusion matrices. |
| GPU experiment | Compare a compact multilingual encoder with the CPU baseline on identical examples. Check phone runtime support, tokenizer compatibility and model license first. Compare four-turn and longer context on validation. |
| Resume | Save model, tokenizer, optimizer, scheduler, step, seeds, split manifest and best validation scores after each epoch and periodically during long runs. Download checkpoints or use a dedicated optional Drive folder. Test resume after a runtime restart. |
| Calibration | Use validation only to set separate thresholds for quiet movement and spoken cues. Aim for strong conflict recall at a fixed false-alert budget. Keep uncertain guesses silent. |
| Export | Check the quantized candidate against the original. Export model, tokenizer if needed, label order, thresholds, preprocessing rules, metrics, checksums and fictional parity examples in one ZIP. |

Never upload real chats, vault backups, nicknames, personal memory or account credentials. Keep Colab out of the installed app. If a GPU is unavailable, complete the CPU baseline and data checks first.

## 4. Connect decisions to the pet

1. Add the candidate behind a debug switch in `LocalTone`. Compare Python and Android labels, confidence and final decisions on the same examples. A transformer needs a compatible mobile runtime and tokenizer before it can replace the existing classifier.
2. In `ChatWatch` and `PetScreen`, recheck the latest mood before speech and movement. Prioritize opt-out, SOS and reduced motion. Stop stale celebrations when a new disagreement arrives. Allow a quiet expression without announcing a fight.
3. Map affection to warmth, mutual joy to playful motion, low mood to gentle company and uncertainty to an idle pose. Test time of day, energy, rapid changes, cooldowns, app restarts and messages arriving during generation.
4. Personalize using encrypted local care patterns, explicitly taught words and preferred reactions. Verify deletion, isolation between couples and opt-out. Do not store inferred arguments or use pet sadness to pressure either partner.
5. Evaluate Hindi and Hinglish **understanding** separately from spoken language. Review localized built-in lines before enabling them. The current voice's text checks need separate testing for Devanagari output.

## 5. Decide whether to ship

Proposed targets apply to the frozen, on-device pipeline. Report each language separately, with denominators, confidence intervals, neutral rates and missed examples. Count abstentions on clear cases as misses. Review ambiguous cases against their allowed reactions.

| Check | Proposed decision rule |
|---|---|
| Understanding | Aim for at least 90% exact mood accuracy and 90% conflict recall on clear examples. Report macro F1 and compare at the same false-alert budget. |
| Wrong reactions | Aim for under 1% false spoken tension cues among non-conflicts and under 1% forbidden reactions overall. Report silent false tension separately. Investigate any regression against V2.4. |
| Animation and speech | Replay the existing matrix and timelines, add Hindi and Hinglish transitions, then inspect rendered 2D and 3D recordings. Check first attempts, retries, fallback lines and streaming separately. |
| Privacy | Verify no chat reads for pet analysis while disabled, no chat-derived network payloads or logs, and offline operation in airplane mode. Test opt-out during generation. |
| Device performance | Compare against V2.4 on available 4, 6, 8 and 12 GB phones. Measure latency, peak RAM, frame times, battery and thermal status with voice on and off. Require graceful fallback under memory or heat pressure. |

Keep the candidate experimental if a language fails, evidence is insufficient or the app regresses. Record the failing examples, revise on development data and use a fresh blind set for the next release decision. Preserve the previous build and model hashes.
