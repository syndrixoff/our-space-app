# Invented couples, for teaching and testing Mochi

Twelve invented adult couples, each texting over 20 to 35 months. Two language-model agents wrote each chat, one playing each
partner, following a timeline of 25 scenes. No real person's messages are in here. English only, nothing explicit.

| File | What it holds |
|---|---|
| `couples.jsonl` | One couple a line: type, outcome, how they met, and 25 dated scenes with their messages and mood |
| `messages.jsonl` | The same messages, one a line, for a database |
| `mochi_talks.jsonl` | Short talks between one partner and Mochi, each placed just after a scene |
| `finetune_train.jsonl`, `finetune_validation.jsonl`, `finetune_test.jsonl` | Those talks as system, user and assistant turns, with exactly the prompt the app sends |
| `fact_checks.jsonl` | 42 questions about the two test couples, with patterns for a right and a wrong answer. Never for training |
| `finetune_facts.jsonl` | The same questions with the app's prompt |
| `talk_cases.jsonl` | 32 talks used to test a model on a phone (`LfmTalkDeviceTest`) |

- **Train on the `finetune_*` files, not on the couples' own messages**: those would teach Mochi to talk like a partner.
- **Learn only from the answers after the first `fixed` messages** of each line. Those before are the prompt and its example
  turns, the same in every line.
- Whole couples are held out: c04 and c10 for testing, c12 for validation. The 32 phone talks also use training couples, so
  after tuning count only c04, c10 and c12.
- The `finetune_*` files must be made again whenever the prompt in `LfmTalk.kt` changes:
  `MOCHI_TALK_DATA=<this folder> ./gradlew :app:testDebugUnitTest --tests '*TalkTrainingSet*' --rerun`
- A talk marked `memories` shows the older half of its chat as memories, the way memory search hands them over.
- Her answers were rewritten on 31 December 2026: about 200 that would fit any message were dropped and 400 new ones written. A good
  answer replies to what was said, gets facts and who did what from the chat, says when she doesn't know, never approves of harm (see below),
  and never passes on what a partner told her. The test talks are unchanged, so results can be compared; their written answers are in the old style.
- **Kind white lies are fine (owner's decision, 31 December 2026):** she may comfort and encourage, tell a partner who failed that they're doing well and it isn't their
  fault, and back someone who softens the truth to lift the other up. Don't mark that as a mistake. What stays wrong is covering up cheating, money or danger, and
  approving of control or pestering. 53 answers show this difference; the last 6 fact questions check it.
- Read a sample by hand before training. Machine-written couples are tidier and kinder than real ones.
- Couple c08 is a controlling relationship. It is there so Mochi supports the person being controlled and never helps the other.
