"""Desktop-only tests. Never use the replay or contrast cases for checkpoint selection."""
import csv
import gzip
import hashlib
import json
import re
import sys
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

from prepare import HERE, ROOT, OUT, WEIGHTS, inputs, read_csv
from context_model import MOODS, TARGETS, metrics, setup, cache, predict, digest
from safetensors.torch import load

sys.path.insert(0, str(HERE.parent / "v4"))
from round3 import train
from check_round3 import infer

LANGS = ["English", "Hindi", "Hinglish", "Tamil", "Tanglish"]


def pairs(path, index):
    with (HERE / path).open(encoding="utf-8", newline="") as f:
        for r in csv.DictReader(f, delimiter="|"):
            for lang in LANGS:
                turns = r[lang].split("/")
                assert len(turns) == 5 and all(turns)
                for k in (0, 1):
                    body = turns[:index] + [turns[index + k]] + turns[index + 2:]
                    text = " ".join(f"{s}: {t}" for s, t in zip("abab", body))
                    yield dict(id=f"{r['key']}-{lang}-{k}", family=r["key"], language=lang,
                               text=text, mood=r[("first", "second")[k]])


def previous():
    for name, langs in (("round4_pairs.psv", LANGS[1:3]), ("round4_fresh.psv", LANGS[:3])):
        for i, line in enumerate((HERE.parent / "v4" / name).read_text(encoding="utf-8").splitlines()):
            family, label, order, *values = line.split("|")
            assert len(langs) == len(values)
            for lang, val in zip(langs, values):
                assert len(order) == len(val.split("/"))
                text = " ".join(f"{s}: {t}" for s, t in zip(order, val.split("/")))
                yield dict(id=f"{name}-{i}-{lang}", family=family, language=lang, text=text, mood=label)


def evaluate(archive):
    OUT.mkdir(exist_ok=True, parents=True)
    data = inputs()
    with zipfile.ZipFile(archive) as z:
        assert sorted(z.namelist()) == ["context.safetensors", "metrics.json"]
        assert sum(i.file_size for i in z.infolist()) < 32_000_000
        meta = json.loads(z.read("metrics.json"))
        weights = z.read("context.safetensors")
    assert hashlib.sha256(weights).hexdigest() == meta["weights_sha256"]
    assert hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest() == meta["data_sha256"]
    assert meta["labels"] == MOODS and meta["targets"] == TARGETS
    tok, base, model = setup(WEIGHTS)
    model.load_state_dict(load(weights))
    del weights
    tr, dev = [r for r in data if r["fold"] != 3], [r for r in data if r["fold"] == 3]
    vec, char = train(tr)
    old = ROOT / "reports/mochi-v4-round3"
    zpath = Path.home() / "Downloads/Mochi-V4-Round3.zip"
    if not zpath.exists():
        zpath = old / "Mochi-V4-Round3.zip"
    with zipfile.ZipFile(zpath) as z:
        compressed = z.read("round3-research.json.gz")
        assert hashlib.sha256(compressed).hexdigest() == json.loads(z.read("sha256.json"))["round3-research.json.gz"]
        export = json.loads(gzip.decompress(compressed))
    assert export["classes"] == MOODS
    prev = list(previous())
    groups = {
        "development": dev, "different_ending": list(pairs("unseen.psv", 3)),
        "same_reply": list(pairs("same_reply.psv", 2)), "prior_hindi": read_csv("mochi-v4-round3/challenge.csv"),
        "prior_pairs": prev[:48], "prior_fresh": prev[48:],
        "replay": read_csv("mochi-v4-round3/regression.csv"),
    }
    assert list(map(len, groups.values())) == [240, 60, 40, 48, 48, 36, 1764]
    fresh = groups["different_ending"] + groups["same_reply"]
    texts = {r["text"].casefold() for r in fresh}
    assert len(texts) == 100 and not texts.intersection(r["text"].casefold() for r in data + prev + groups["replay"] + groups["prior_hindi"])
    result = dict(checkpoint=meta["weights_sha256"], epoch=meta["selected_epoch"], archive=digest(archive),
                  train_targets=dict(Counter(r["target"] for r in tr if r.get("target"))), groups={})
    records = []
    for name, rows in groups.items():
        preds = {"matched_char": char.predict(vec.transform([r["text"] for r in rows])).tolist()}
        if name != "development":
            preds["round3"] = [MOODS[i] for i in infer(export, rows).argmax(1)]
            assert all(r.get("round3", p) == p for r, p in zip(rows, preds["round3"]))
        valid = [i for i, r in enumerate(rows) if r["text"]]
        probs, targets = predict(model, cache(tok, base, [rows[i] for i in valid]))
        if name == "development":
            np.testing.assert_allclose(probs, meta["dev_mood_probabilities"], atol=2e-4)
            ti = [i for i, r in enumerate(rows) if r.get("target")]
            result["development_target"] = dict(n=len(ti), correct=sum(TARGETS[targets[i].argmax()] == rows[i]["target"] for i in ti))
        preds["context"] = ["neutral"] * len(rows)
        for i, p in zip(valid, probs):
            preds["context"][i] = MOODS[p.argmax()]
        # Match the existing empty-chat convention for all models.
        for i, r in enumerate(rows):
            if not r["text"]:
                preds["matched_char"][i] = "neutral"
        if name in ("different_ending", "same_reply"):
            last = [dict(text="a: " + r["text"].rsplit(" b: ", 1)[1]) for r in rows]
            if name == "same_reply":
                assert last[::2] == last[1::2]
            scores = predict(model, cache(tok, base, last))[0]
            preds["last_alone"] = [MOODS[p.argmax()] for p in scores]
        summary = {}
        for key, pred in preds.items():
            report = metrics(rows, pred)
            if "last_alone" in preds:
                good = [r["mood"] == p for r, p in zip(rows, pred)]
                report["both_correct"] = sum(x and y for x, y in zip(good[::2], good[1::2]))
            if name == "replay":
                other = [i for i, r in enumerate(rows) if r["family"] in ("external_anger", "exam_stress", "work_upset_one_partner")]
                report["outside_stress"] = dict(n=len(other), false_tense=sum(pred[i] == "tense" for i in other))
                report["nonconflict_false_tense"] = sum(r["conflict"] == "False" and p == "tense" for r, p in zip(rows, pred))
                report["all_conflict_positive"] = sum(r["conflict"] == "True" and p in MOODS[:2] for r, p in zip(rows, pred))
            summary[key] = report
        for i, r in enumerate(rows):
            records.append(dict(group=name, language=r["language"], family=r["family"], expected=r["mood"],
                                **{key: values[i] for key, values in preds.items()}, text=r["text"]))
        result["groups"][name] = summary
        print(name, {k: s["correct"] for k, s in summary.items()}, flush=True)
    with (OUT / "predictions.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=["group","language","family","expected","context","matched_char","round3","last_alone","text"])
        writer.writeheader()
        writer.writerows(records)
    (OUT / "metrics.json").write_text(json.dumps(result, indent=2), encoding="utf-8")


if __name__ == "__main__":
    evaluate(Path(sys.argv[1]) if len(sys.argv) > 1 else WEIGHTS.parent / "run/Mochi-Context.zip")
