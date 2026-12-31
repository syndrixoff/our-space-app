"""Local, read-only input audit. Persist counts and file digests only."""
import csv
import hashlib
import io
import json
import re
import unicodedata
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
DOWNLOADS = Path.home() / "Downloads"
REPORT = ROOT / "reports/mochi-external-audit"


def norm(s):
    return " ".join(unicodedata.normalize("NFC", s).casefold().split())


def profile(archive, filename, cols):
    with zipfile.ZipFile(DOWNLOADS / archive) as z:
        info, = [i for i in z.infolist() if Path(i.filename).name == filename]
        assert info.file_size <= 32_000_000
        raw = z.read(info)
    reader = csv.reader(io.StringIO(raw.decode("utf-8-sig"), newline=""), strict=True)
    assert next(reader) == cols
    labels, scripts, flags = Counter(), Counter(), Counter()
    exact, ids = set(), set()
    groups = defaultdict(Counter)
    lengths = []
    for n, row in enumerate(reader, 1):
        assert len(row) == len(cols)
        text, label = row[-2:]
        assert len(label) < 40
        labels[label] += 1
        if len(cols)==3:
            ids.add(row[0])
        key = norm(text)
        exact.add(text)
        if not key or not label.strip():
            flags["empty_text_or_label"] += 1
            continue
        groups[key][label] += 1
        lengths.append(len(key.split()))
        for k, pat in {"Tamil":r"[\u0b80-\u0bff]", "Devanagari":r"[\u0900-\u097f]",
                       "ASCII_Latin":r"[a-z]"}.items():
            if re.search(pat,key):
                scripts[k]+=1
        for k,pat in {"link":r"https?://|www\.", "handle":r"(?<!\w)@\w+",
                      "email_like":r"[\w.+-]+@[\w.-]+\.\w+", "literal_label":r"\b"+re.escape(norm(label))+r"\b"}.items():
            if re.search(pat,key):
                flags[k]+=1
    lengths.sort()
    bad = [v for v in groups.values() if len(v)>1]
    clean = {s for s,v in groups.items() if len(v)==1}
    return dict(sha256=hashlib.sha256(raw).hexdigest(), rows=n, labels=labels,
                exact_unique=len(exact), unique_nonempty=len(groups), unique_indices=len(ids) if ids else None,
                repeated_rows=len(lengths)-len(groups), conflicts=len(bad),
                conflict_rows=sum(sum(c.values()) for c in bad), unambiguous_unique=len(clean),
                largest_repeat=max(map(lambda c:sum(c.values()),groups.values())),
                token_count_median=lengths[len(lengths)//2], token_count_p95=lengths[len(lengths)*95//100],
                script_hits=scripts, flags=flags), groups.keys()


def references():
    sets, hashes = {}, {}
    for name,n in (("train",43410),("dev",5426),("test",5427)):
        raw=(ROOT/"build/mochi-goemotions-reference"/(name+".tsv")).read_bytes()
        rows=list(csv.reader(io.StringIO(raw.decode("utf8")),delimiter="\t"))
        assert len(rows)==n and all(len(r)==3 for r in rows)
        sets["goemotions_"+name]={norm(r[0]) for r in rows}
        hashes[name]=hashlib.sha256(raw).hexdigest()
    sets["goemotions_union"]=set.union(*sets.values())
    for name in ("train","dev","test"):
        turns,windows=set(),set()
        with (ROOT/"reports/mochi-multitask"/(name+".csv")).open(encoding="utf-8-sig", newline="") as f:
            for r in csv.DictReader(f):
                parts=re.split(r"(?:^| )[ab]: ",r["text"])[1:]
                turns.update(norm(s) for s in parts)
                windows.add(norm(" ".join(parts)))
        sets["mochi_"+name+"_turns"]=turns
        sets["mochi_"+name+"_windows"]=windows
    return sets,hashes


if __name__=="__main__":
    sets,hashes=references()
    results={"goemotions_sha256":hashes}
    big,keys=profile("Sentiment, Emotion analysis for mental health base.zip",
                     "Emotion_Sentiment_DataSet.csv",["","Text","Emotion"])
    small,chats=profile("archive.zip","chat_dataset.csv",["message","sentiment"])
    for name,info,texts in [("social",big,keys),("chat",small,chats)]:
        info["unique_matches"]={k:len(texts & ref) for k,ref in sets.items()}
        results[name]=info
        print(name,info)
    results["matches_between_archives"]=len(keys & chats)
    print("Common texts",results["matches_between_archives"])
    REPORT.mkdir(parents=True,exist_ok=True)
    (REPORT/"counts.json").write_text(json.dumps(results,indent=2),encoding="utf8")
