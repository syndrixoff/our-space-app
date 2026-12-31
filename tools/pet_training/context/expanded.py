"""Rebuild fictional multitask data, preserving prior reviews and family boundaries."""
import csv
import hashlib
import json
import re
import unicodedata
from collections import Counter, defaultdict
from prepare import HERE, ROOT, inputs, read_csv

OUT = ROOT / "reports/mochi-multitask"
LANGS = ["English", "Hindi", "Hinglish", "Tamil", "Tanglish"]
FIELDS = "mood target feeling tension repair movement speech".split()
# Explicit synthetic targets. Legacy mood means overall interaction, not personal feeling.
SCENES = {
    "fight":    "tense partner upset active none still silent",
    "vent":     "neutral external upset calm none still silent",
    "ordinary": "neutral none neutral calm none idle silent",
    "space":    "neutral none neutral calm none still silent",
    "sad":      "low external sad calm none company gentle",
    "love":     "loving none affectionate calm none hearts gentle",
    "play":     "cheerful none happy calm none hop playful",
    "pending":  "neutral partner upset unresolved pending still silent",
    "repair":   "loving none affectionate calm mutual nuzzle gentle",
    "hurt":     "tense partner upset unresolved pending still silent",
}
CLASSES = {k: sorted({s.split()[i] for s in SCENES.values()}) for i,k in enumerate(FIELDS)}
MOVE = {"stay still":"still", "show hearts":"hearts", "gentle nuzzle":"nuzzle",
        "happy hop":"hop", "quiet company":"company"}


def record(family, split, language, text, scene, source, version):
    row = dict(family=family, split=split, language=language, text=text, scene=scene,
               source=source, version=version)
    row.update(zip(FIELDS, SCENES[scene].split(), strict=True))
    return row


def legacy():
    old = read_csv("mochi-v4-round2/dataset.csv")
    for i, r in enumerate(inputs()):
        family, mood = r["family"], r["mood"]
        scene = dict(neutral="ordinary", loving="love", tense="fight", low="sad", cheerful="play")[mood]
        if mood == "neutral":
            if family in """seed.shared_stress extra.rain extra.traffic extra.work extra.game v3.transit
                    v3.denial v3.sports contrast.anger contrast.anger2 contrast.delay contrast.judge
                    r3.perfect r3.meeting r3.trust2""".split():
                scene = "vent"
            elif family in "seed.space extra.notnow v3.pause contrast.quiet contrast.bound".split():
                scene = "space"
            elif family == "extra.pause":
                scene = "pending"
        if mood == "loving" and family in """extra.repair v3.reconnect contrast.apology contrast.repair
                r3.peace1 r3.trust2 r3.sorry2""".split():
            scene = "repair"
        if mood == "tense" and family in "v3.unresolved contrast.apology r3.peace1 r3.sorry2".split():
            scene = "hurt"
        row = record(family, "dev" if r["fold"] == 3 else "train", r["language"], r["text"],
                     scene, "legacy_"+r["status"].replace(" ","_"), "original")
        # Where the source of sadness is unknown, leave target unsupervised.
        if mood == "low" and family in """seed.rough_day extra.quiet extra.tears extra.tired extra.mask
                extra.rough extra.lonely contrast.silence contrast.lost contrast.okay contrast.sleep
                contrast.late r3.sorry2""".split():
            row["target"] = ""
        if family in ("extra.quiet", "contrast.silence") and mood == "low":
            row["speech"] = "silent"
        if r["status"] == "reviewed":
            assert old[i]["text"] == row["text"]
            row.update(target=r["target"], movement=MOVE[old[i]["reaction"]])
        assert row["mood"] == r["mood"]
        yield row


def additions():
    for name in ("branches", "endings", "dev", "holdout"):
        for line in (HERE / (name+".psv")).read_text(encoding="utf8").splitlines():
            if not line.strip() or line.startswith("#"):
                continue
            key, profiles, *chats = line.split("|")
            split = "dev" if name == "dev" else "test" if key.startswith("!") else "train"
            scenes = profiles.split()
            assert len(scenes) == len(set(scenes)) == 3
            for lang, chat in zip(LANGS, chats, strict=True):
                turns = chat.split("/")
                assert len(turns) == 6 and all(t.strip() == t and t for t in turns), (key,lang)
                if lang == "Tamil":
                    assert re.search("[஀-௿]",chat)
                elif lang == "Hindi":
                    assert re.search("[ऀ-ॿ]",chat)
                else:
                    assert not re.search("[஀-௿ऀ-ॿ]",chat)
                for j, scene in enumerate(scenes):
                    if scene == "fight" and "pending" in scenes:
                        scene = "hurt"  # a rejected apology is still unresolved
                    if name in ("endings", "dev"):
                        full = turns[:3] + [turns[3+j]]
                        versions = {"final":full}
                    else:
                        full = turns[:2] + [turns[2+j], turns[-1]]
                        versions = {"same_reply":full}
                        if split == "train":
                            versions["prefix"] = full[:3]
                    for version, messages in versions.items():
                        text = " ".join(f"{s}: {m}" for s,m in zip("abab", messages))
                        yield record("new."+key.lstrip("!"),split,lang,text,scene,"synthetic",version)


def norm(text):
    return " ".join(unicodedata.normalize("NFC",text).casefold().split())


def build():
    rows = list(legacy()) + list(additions())
    assert len({norm(r["text"]) for r in rows}) == len(rows)
    assert len({r["family"] for r in rows}) == len({(r["family"], r["split"]) for r in rows})
    prior = read_csv("mochi-context/predictions.csv")
    seen = {norm(r["text"]) for r in prior if r["group"] != "development"}
    assert not seen.intersection(norm(r["text"]) for r in rows)
    counts = Counter(r["split"] for r in rows)
    assert counts == {"train":1270,"dev":300,"test":90}, counts
    for k in FIELDS:
        assert set(CLASSES[k]) <= {r[k] for r in rows if r["split"]=="dev"}
    for r in rows:
        assert all(r[k] in CLASSES[k] or (k=="target" and not r[k]) for k in FIELDS)
        if r["tension"] != "calm":
            assert r["movement"] == "still" and r["speech"] == "silent"
    assert sum(r["source"] == "legacy_reviewed" for r in rows) == 52
    return rows


def data_hash(rows):
    return hashlib.sha256(json.dumps(rows,sort_keys=True).encode()).hexdigest()


def save(rows):
    OUT.mkdir(parents=True,exist_ok=True)
    stats = {}
    for split in ("train","dev","test"):
        part = [r for r in rows if r["split"] == split]
        with (OUT/(split+".csv")).open("w",encoding="utf-8-sig", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0]))
            w.writeheader()
            w.writerows(part)
        stats[split] = {"rows":len(part),"families":len({r["family"] for r in part}),
                        "sha256":data_hash(part), **{k:Counter(r[k] for r in part) for k in
                        ["source","version","language",*FIELDS]}}
    (OUT/"audit.json").write_text(json.dumps(stats,indent=2),encoding="utf8")


if __name__ == "__main__":
    save(build())
