"""Check split integrity, saved components, desktop decision invariants and reports."""
import unicodedata
from collections import defaultdict
import hashlib
from itertools import product
import json
import re
import zipfile

import numpy as np
from safetensors import safe_open
from tokenizers import Tokenizer

from expanded import build, OUT, CLASSES, LANGS, FIELDS, MOVE, data_hash
from prepare import WEIGHTS, read_csv


def validate_data():
    rows = build()
    def simple(s):
        # Keep emoji and combining marks, including Indic vowels.
        return "".join(c for c in unicodedata.normalize("NFC",s.casefold())
                       if not c.isspace() and not unicodedata.category(c).startswith("P"))
    splits = {}
    for split in ["train","dev","test"]:
        s = read_csv("mochi-multitask/"+split+".csv")
        assert s == [r for r in rows if r["split"]==split]
        splits[split]={simple(r["text"]) for r in s}
        assert all(r["text"].startswith("a: ") and " b: " in r["text"] for r in s)
        assert set(r["language"] for r in s if r["source"]=="synthetic")==set(LANGS)
    for a,b in (("train","test"),("train","dev"),("dev","test")):
        assert not splits[a].intersection(splits[b])
    reviewed = {r["text"]:r for r in read_csv("mochi-v4-round2/dataset.csv") if r["status"]=="reviewed"}
    for r in rows:
        if r["text"] in reviewed:
            ref=reviewed[r["text"]]
            assert (r["mood"],r["target"],r["movement"])==(ref["mood"],ref["target"],MOVE[ref["reaction"]])
    groups=defaultdict(list)
    for r in rows:
        if r["source"]=="synthetic":
            groups[r["family"],r["language"],r["version"]].append(r)
    for (family,lang,version), group in groups.items():
        assert len(group)==len(set(r["scene"] for r in group))==3
        turns=[re.split(' [ab]: ',r["text"]) for r in group]
        changed=[i for i,word in enumerate(zip(*turns)) if len(set(word))==3]
        assert changed==([3] if version=="final" else [2])
    tok=Tokenizer.from_file(str(WEIGHTS/"tokenizer.json"))
    tok.no_truncation()
    tok.no_padding()
    lengths=[1+sum(len(tok.encode(t[0].upper()+t[1:],add_special_tokens=False).ids)+1
                   for t in re.split(" (?=[ab]: )",r["text"])) for r in rows]
    assert max(lengths)<=128
    print("Validated", len(rows),"rows,",len(reviewed),"reviews,",len(groups),"triplets, max tokens",max(lengths))


def validate_model():
    with zipfile.ZipFile(OUT/"Mochi-Multitask.zip") as z:
        assert z.testzip() is None
        meta=json.loads(z.read("run.json"))
        for k,v in meta["sha256"].items():
            assert hashlib.sha256(z.read(k)).hexdigest()==v
            assert z.read(k)==(OUT/k).read_bytes()
    for split in ("train","dev"):
        assert data_hash(read_csv("mochi-multitask/"+split+".csv"))==meta[split]
    assert max(meta["history"],key=lambda e:e["quality"])["epoch"]==meta["chosen_epoch"]
    assert max(meta["candidates"])==[meta["dev_score"],meta["neural_weight"]]
    with safe_open(OUT/"multi.safetensors",framework="numpy") as head, \
            safe_open(WEIGHTS/"model.safetensors",framework="numpy") as base:
        for k in head.keys():
            assert np.isfinite(head.get_tensor(k)).all()
        for k in FIELDS:
            assert head.get_tensor("heads."+k+".weight").shape==(len(CLASSES[k]),768)
        for i in range(4):
            suffix=".attention.self.query.weight"
            a=head.get_tensor(f"layers.{i}"+suffix)
            b=base.get_tensor(f"encoder.layer.{8+i}"+suffix)
            assert a.shape==b.shape and not np.array_equal(a,b)
    print("Checkpoint, archive, seven heads and four updated layers verified")


def validate_report():
    from evaluate_multi import decision, UP
    count=0
    for case in product(*(CLASSES[k] for k in FIELDS)):
        raw=dict(zip(FIELDS,case))
        assert decision(raw,1,consent=False)==("off","silent")
        assert decision(raw,1,sos=True)==("still","silent")
        assert decision(raw,1,consent=False,sos=True)==("still","silent")
        assert decision(raw,.49)[0] not in UP
        if raw["tension"]!="calm" or raw["target"]=="partner" or raw["repair"]=="pending" or raw["mood"]=="tense":
            assert decision(raw,1)==("still","silent")
        count+=1
    data = read_csv("mochi-multitask/predictions.csv")
    scores = json.loads((OUT/"evaluation.json").read_text())
    assert len(data)==2086
    for g,report in scores.items():
        part = [r for r in data if r["group"]==g]
        for k in ["round3","context","new_char","new_neural","mood"]:
            m=report[k]
            assert len(part)==m["n"] and sum(r[k]==r["expected_mood"] for r in part)==m["correct"]
            assert sum(r[k]==r["expected_mood"]=="tense" for r in part)==m["detected"]
        for k in ["movement","gated"]:
            assert report[k]["positive_on_tense"]==sum(r[k] in UP and r["expected_mood"]=="tense" for r in part)
    print("Verified",len(data),"predictions and",count,"combinations of decision inputs")


if __name__=="__main__":
    validate_data()
    validate_model()
    validate_report()
