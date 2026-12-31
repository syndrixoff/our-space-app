"""Small experimental baseline. The notebook supplies SEED, CASES and OUT."""
import json
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score, confusion_matrix
from sklearn.model_selection import GroupKFold
from sklearn.pipeline import make_pipeline


def window(turns):
    return " ".join("ab"[i % 2] + ": " + text for i, text in enumerate(turns))


def train(samples):
    model = make_pipeline(TfidfVectorizer(analyzer="char", ngram_range=(2, 5), sublinear_tf=True),
                          LogisticRegression(C=5, max_iter=500, class_weight="balanced"))
    return model.fit([x for x, _, _ in samples], [y for _, y, _ in samples])


rows = []
for line in SEED.splitlines():
    label, family, *turns = line.split("|")
    assert len(turns) == 6 and all(turns)
    for i in range(0, 6, 2):
        rows.append((window(turns[i:i + 2]), label, family))

tests = []
for line in CASES.splitlines():
    key, label, *turns = line.split("|")
    tests.append((window(turns), label, key))
assert not {x for x, _, _ in rows} & {x for x, _, _ in tests}
groups = [group for _, _, group in rows]
labels = sorted({y for _, y, _ in rows})
assert set(labels) == {"neutral", "tense", "loving", "cheerful", "low"}
print(len(rows), "training examples across", len(set(groups)), "fictional families")
truth, guesses = [], []
for fit, val in GroupKFold(4).split(rows, groups=groups):
    model = train([rows[i] for i in fit])
    truth.extend(rows[i][1] for i in val)
    guesses.extend(model.predict([rows[i][0] for i in val]))
print("Family-held-out macro F1", round(f1_score(truth, guesses, average="macro"), 3))
model = train(rows)
pred = model.predict([x for x, _, _ in tests])
gold = [y for _, y, _ in tests]
print(labels, "rows = expected, columns = predicted")
print(confusion_matrix(gold, pred, labels=labels))
report = {}
for lang in ["en", "ta", "tx", "all"]:
    pairs = [(y, p) for (_, y, key), p in zip(tests, pred) if lang == "all" or key.startswith(lang + ".")]
    y, p = zip(*pairs)
    report[lang] = dict(n=len(y), correct=sum(int(a == b) for a, b in pairs),
                        macro_f1=round(f1_score(y, p, labels=labels, average="macro", zero_division=0), 3),
                        false_tension=sum(int(a != "tense" and b == "tense") for a, b in pairs),
                        missed_tension=sum(int(a == "tense" and b != "tense") for a, b in pairs))
print(report)
OUT.mkdir(exist_ok=True, parents=True)
(OUT / "metrics.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
vec, clf = model.steps[0][1], model.steps[1][1]
weights = dict(classes=clf.classes_.tolist(), features=vec.get_feature_names_out().tolist(),
               idf=vec.idf_.tolist(), coefficients=clf.coef_.tolist(), intercept=clf.intercept_.tolist(),
               preprocessing="alternating a/b speaker tags, lowercase char 2-5, sublinear TF, smooth IDF, L2")
(OUT / "experimental.json").write_text(json.dumps(weights, ensure_ascii=False), encoding="utf-8")
