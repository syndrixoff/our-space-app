"""Generate blank, shuffled review sheets. Training and evaluation stay separate."""
import csv
from collections import Counter
import hashlib
from pathlib import Path
import random
import sys

from prepare import ROOT, OUT, inputs

OPTIONS = {
    "distress_target": ("none", "partner", "outside", "both", "unclear"),
    "relationship": ("ordinary", "playful", "affectionate", "active_conflict", "repair_attempt",
                     "mutual_repair", "needs_space", "unclear"),
    "feeling": ("neutral", "happy", "loving", "hurt", "angry", "worried", "mixed", "unclear"),
    "movement": ("idle", "stay_still", "quiet_company", "gentle_nuzzle", "hearts", "happy_hop", "unclear"),
    "speech": ("silent", "gentle", "playful", "unclear"),
    "natural": ("yes", "no", "unsure"),
}
FIELDS = ["id", "language", "fictional_chat", *OPTIONS]
FOLDER = ROOT / "share/Mochi-V4/Context-review"


def make(phase):
    if phase == "training":
        rows = [r for r in inputs() if r["fold"] != 3]
    else:
        assert phase == "evaluation"
        with (OUT / "predictions.csv").open(encoding="utf-8-sig", newline="") as f:
            rows = [r for r in csv.DictReader(f) if r["group"] in ("different_ending", "same_reply")]
    random.Random(374).shuffle(rows)
    result = []
    for row in rows:
        key = hashlib.sha256((phase + row["text"]).encode()).hexdigest()[:14]
        result.append(dict(id="case-" + key, language=row["language"], fictional_chat=row["text"]))
    assert len(set(r["id"] for r in result)) == len(result)
    return result


def check(phase, path):
    expected = {r["id"]: r for r in make(phase)}
    counts = Counter()
    with path.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        if reader.fieldnames != FIELDS:
            raise ValueError("The review header changed")
        for row in reader:
            original = expected.pop(row["id"])
            if any(row[k] != v for k, v in original.items()) or None in row:
                raise ValueError("Modified source fields or unexpected columns")
            for k, options in OPTIONS.items():
                if row[k] and row[k] not in options:
                    raise ValueError(f"Invalid {k} for {row['id']}")
            counts["complete" if all(row[k] for k in OPTIONS) else "incomplete"] += 1
    if expected:
        raise ValueError("Missing rows")
    return dict(counts)


if __name__ == "__main__":
    if len(sys.argv) == 3:
        print(check(sys.argv[1], Path(sys.argv[2])))
    else:
        FOLDER.mkdir(parents=True, exist_ok=True)
        sheets = {p: make(p) for p in ("training", "evaluation")}
        assert not {r["fictional_chat"] for r in sheets["training"]} & {r["fictional_chat"] for r in sheets["evaluation"]}
        for phase, rows in sheets.items():
            path = FOLDER / (phase + ".csv")
            if not path.exists():
                with path.open("x", encoding="utf-8-sig", newline="") as f:
                    writer = csv.DictWriter(f, fieldnames=FIELDS)
                    writer.writeheader()
                    writer.writerows(rows)
            print(phase, check(phase, path))
