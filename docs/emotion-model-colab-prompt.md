# Prompt for a web assistant: train the on-device emotion model

Paste everything below the line into a new web assistant chat. It replaces the app's current word-list
mood insights (`together/Insights.kt`) with a small trained model later. The word list keeps working
until then.

---

I'm building a private couples app (Android, Kotlin). I need a **small on-device emotion classifier**
for short chat messages, trained in **Google Colab**. Please give me a complete, runnable Colab
notebook, step by step, and explain each step briefly.

**What it classifies:** one chat message → probabilities for 7 feelings:
`joy, love, calm, tired, stress, sad, angry` (plus `none` when a message carries no feeling,
e.g. "reached office").

**Languages:** English, Tamil script, and Tanglish (Tamil written in English letters, e.g.
"romba kovama iruku", "semma happy da", "miss u chellam"), mixed freely in one message, with emoji.

**Hard requirements**
1. Runs fully on the phone. Final model file **under 10 MB** (int8 quantized), inference **under
   20 ms** per message on a mid-range phone.
2. Export as **TensorFlow Lite** (`emotion.tflite`) with: the tokenizer file (e.g. SentencePiece
   `spm.model`), `labels.json`, and an exact written spec of preprocessing (lowercasing, emoji handling,
   Unicode normalization) so I can reproduce it in Kotlin.
3. Print the **SHA-256** of every exported file.
4. No personal data anywhere: train only on public datasets and synthetic data you generate.

**Suggested approach (improve it if you know better)**
- Teacher: fine-tune a multilingual transformer (e.g. XLM-R base or MuRIL) on the combined data.
- Student: distil into a tiny model (SentencePiece ~8k vocab + embedding + 1–2 layer BiLSTM or
  small CNN) that meets the size limit.
- Data:
  - GoEmotions (English): map its 27 labels to my 7 + none, and show the mapping table.
  - Tamil emotion / sentiment data from the DravidianLangTech shared tasks (Tamil and Tamil-English
    code-mixed), mapped to my labels.
  - Synthetic Tanglish: transliterate Tamil examples to Latin script with common chat spellings,
    and generate short couple-chat messages for each label (with negations like "happy illa",
    "not angry").
  - Emoji: add examples where emoji alone carry the feeling.
- Balance classes; hold out a test set per language.

**Evaluation I want to see**
- Macro-F1 per language (English / Tamil / Tanglish) for teacher and student.
- Confusion matrix for the student.
- 30 hand-written tricky test messages (sarcasm, negation, mixed language), with predictions.

**Finally**, give me a short Kotlin snippet showing how to load `emotion.tflite` with the TensorFlow
Lite Interpreter and run one message through the same preprocessing.
