# Mochi dataset recheck

**Decision** — Keep the current model and rules in place. The two notebooks contain the expected data and are usable for experiments. The datasets still need changes before a production training run.

This audit covers the local Kaggle notebooks, the app's compiled debug rules and the voice dataset with SHA-256 `6d101315033e05c86501c49b46bd2f693df748631c7e5808e892127e14bf11fe`. The [row review](dataset_review.csv) uses zero-based source IDs from `replies.txt` and one-based line numbers from `train.jsonl`. It lists 998 rows with at least one review flag, including cases that simply depend on the time of day or target future features. Do not delete those rows wholesale. Counts overlap.

## Conversation understanding

The notebook matches [seed.psv](context_eval/seed.psv), [cases.psv](context_eval/cases.psv) and the classifier source. Each training label has **four distinct situations**, each expressed in English, Tamil and Tanglish. All 60 training conversations have two alternating turns. The 30 development conversations have four alternating turns and cover ten situations. No complete training pair recurs in a development conversation after Unicode normalization, case folding and whitespace cleanup. Two short Tamil utterances occur in both.

| Local check | Correct | False tension alerts | Missed tense cases |
|---|---:|---:|---:|
| Current Kotlin rules | 24/30 | 2/24 | 4/6 |
| Experimental classifier | 23/30 | 2/24 | 2/6 |
| Classifier with emoji removed from development inputs | 21/30 | 2/24 | 2/6 |

The classifier's four-fold macro F1 with scenario families kept together was 0.579. The separate development set gave macro F1 of 0.782. These are small, synthetic checks with different splits. Neither estimates real-world performance. All 12 loving training examples contain emoji, as do all nine loving or cheerful development cases. Add affectionate text without emoji and neutral or uneasy exchanges with emoji before trusting the distinction.

The classifier marked English frustration with the bus company and “I'm not angry” as tense. It missed explicit tension in Tamil and Tanglish, misread two ordinary pickups as low, and called Tamil teasing loving. The current labels cannot distinguish a repair attempt from mutual recovery. A warm message alone is weak evidence that a disagreement has ended.

## Voice and movement

Running Android's `PetTrainingSet` on isolated copies of the source inputs and replies accepted all 1,560 rows and reproduced the file byte for byte. The notebook's embedded rows and grammar match the local sources. There are 1,560 distinct inputs and 1,560 distinct response texts. All six species and four growth stages appear. This dataset supplies a mood tag to the voice model. It contains no conversational windows and no Tamil-script dialogue targets.

| Check | Finding |
|---|---|
| Memory consistency | 99 rows merit review. Of 209 marked first, 40 also list that event in recent activity, favorites or yesterday. Source ID 203 says the first tickle happened yesterday as well. Other flags check early usual or rare events and day-one history. Delayed events or a memory reset can explain some flags. |
| Animation agreement | 111 requested moves change for every hour compatible with the input time, including 58 tense and 24 low rows. An additional 336 depend on the exact hour because the time buckets cross the sleep boundary. |
| Screen coverage | 365 rows target six events absent from the current PetCue enum. Another check finds 473 rows with online status partner or none, while PetScreen supplies you or both. The union is 730 rows. Keep future features separate when measuring current-screen quality. |
| Voice evaluation | The notebook trains on 1,497 rows and holds out every 25th row, 63 total. These include only one cheerful and two low examples. Three held-out lines exceed the app's 0.60 character-trigram similarity threshold against training replies. The CSV links each to its closest matching training line. |
| Personality | 843 inputs include taught likes. Only 51 replies contain a whole-word match to at least one listed like. Literal mention is a weak proxy for personalization. Use paired profile tests to check whether preferences actually affect behavior. |

The movement check passed each stored animation through the Kotlin `ChatReaction.resolve` function for every hour matching `PetBrain.timeOfDay`, using the supplied energy and chat tag with SOS off. The results describe requested moves if played. Live scheduling, touch interruptions, fallback speech and rendered frames were outside this audit. The screen intentionally replaces some moves. The risk is that the words and emoji can still describe the original gesture. For instance, source ID 1209 says the pet is hiding while the screen selects a nuzzle. ID 1337 pairs a tense chat with a jump and party emoji.

## Priorities before retraining

1. Repair contradictory memories at the generator and regenerate affected examples. Keep input, reply, emoji and visible move consistent. Review pressure to comfort the pet and unsupported reconciliation claims, particularly IDs 1200, 1209 and 1272.
2. Expand the conversation families using fictional or appropriately licensed examples. Include consecutive messages from one speaker, pauses, negation, external stress, teasing, ambiguous silence, incomplete apologies, explicit recovery and code switching. Have fluent reviewers check labels and allow uncertainty. Keep private chats on the device.
3. Reserve a new blind test by scenario family before writing translations or paraphrases. Balance evaluation across moods and compare false alarms, missed tension and abstentions by language. Keep the current challenge set for development. Rerun paired personality checks and visual playback checks separately.
