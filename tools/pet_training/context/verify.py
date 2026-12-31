"""Independent checks for the local export and test report. No new training."""
import csv
import json
import zipfile
from collections import Counter
from pathlib import Path
import numpy as np
from safetensors import safe_open
from prepare import OUT, WEIGHTS, inputs


def verify():
    folder = WEIGHTS.parent / "run"
    with zipfile.ZipFile(folder / "Mochi-Context.zip") as z:
        assert z.testzip() is None
        info = json.loads(z.read("metrics.json"))
        assert all(z.read(name) == (folder / name).read_bytes() for name in z.namelist())
    rows = inputs()
    gold = [info["labels"].index(r["mood"]) for r in rows if r["fold"] == 3]
    probs = np.asarray(info["dev_mood_probabilities"])
    np.testing.assert_allclose(probs.sum(1), 1, atol=1e-6)
    assert info["selected_epoch"] == 1 + np.argmax([r["macro_f1"] for r in info["development"]])
    assert (probs.argmax(1) == gold).sum() == info["development"][info["selected_epoch"] - 1]["correct"]
    with safe_open(folder / "context.safetensors", framework="numpy") as head, \
            safe_open(WEIGHTS / "model.safetensors", framework="numpy") as base:
        for k in head.keys():
            assert np.isfinite(head.get_tensor(k)).all()
        for i in range(4):
            suffix = ".attention.self.query.weight"
            learned = head.get_tensor(f"layers.{i}" + suffix)
            original = base.get_tensor(f"encoder.layer.{i+8}" + suffix)
            assert np.all(learned.shape == original.shape) and not np.array_equal(learned, original)
    print("Archive, checkpoint selection, probabilities, upper layer updates verified")
    report = json.loads((OUT / "metrics.json").read_text())
    assert report["checkpoint"] == info["weights_sha256"]
    with (OUT / "predictions.csv").open(encoding="utf-8-sig", newline="") as f:
        predictions = list(csv.DictReader(f))
    for group, models in report["groups"].items():
        subset = [r for r in predictions if r["group"] == group]
        for model, result in models.items():
            counts = Counter((r["expected"], r[model]) for r in subset)
            assert result["n"] == len(subset)
            assert result["confusion"] == [[counts[a, b] for b in info["labels"]] for a in info["labels"]]
            assert result["correct"] == sum(a == b and n or 0 for (a,b),n in counts.items())
            if "both_correct" in result:
                pairs = list(zip(subset[::2], subset[1::2]))
                for a, b in pairs:
                    assert a["family"] == b["family"] and a["language"] == b["language"]
                    ta, tb = [r["text"].rsplit(" b: ", 1) for r in (a, b)]
                    assert a["expected"] != b["expected"]
                    if group == "same_reply":
                        assert ta[1] == tb[1] and ta[0] != tb[0]
                    else:
                        assert ta[1] != tb[1] and ta[0] == tb[0]
                assert result["both_correct"] == sum(all(r["expected"] == r[model] for r in p) for p in pairs)
    print(len(predictions), "predictions, confusion matrices and paired outcomes verified")


if __name__ == "__main__":
    verify()
