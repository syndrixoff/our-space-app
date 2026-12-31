"""Run the locked models on the reserved scenarios and old replay, with raw and gated outcomes."""
import csv
import gzip
import io
import json
import sys
import zipfile
from collections import Counter,defaultdict
from pathlib import Path

import numpy as np
from safetensors.torch import load_file
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.metrics import f1_score
from scipy.special import softmax

from context_model import setup, cache, predict as old_predict, metrics, digest, REV
from expanded import OUT, LANGS, CLASSES, FIELDS, build, data_hash
from prepare import WEIGHTS, ROOT, HERE, read_csv
from train_multi import Multi, predict, decode, blend

UP = ("hop","hearts","nuzzle")


def decision(label, probability, *, consent=True, sos=False):
    """Desktop decision prototype. In production, check consent before inference."""
    if sos:
        return "still","silent"
    if not consent:
        return "off","silent"
    if (label["target"]=="partner" or label["tension"]!="calm"
            or label["repair"]=="pending" or label["mood"]=="tense"):
        return "still","silent"
    move, speech = label["movement"], label["speech"]
    if move in UP:
        compatible = {"hop":"cheerful","nuzzle":"loving","hearts":"loving"}
        if (label["mood"]!=compatible[move] or label["target"]!="none" or
                probability < .50 or (move=="nuzzle" and label["repair"]!="mutual")):
            return "still","silent"
    if move in ("idle","still") or (speech=="playful" and move!="hop"):
        speech = "silent"
    return move,speech


def char_infer(saved, rows):
    vocabulary = {v:i for i,v in enumerate(saved["features"].tolist())}
    vec = TfidfVectorizer(analyzer="char",ngram_range=(2,5),sublinear_tf=True,vocabulary=vocabulary)
    vec.idf_ = saved["idf"]
    x = vec.transform([r["text"] for r in rows])
    return {k:softmax(x@saved[k+"_coef"].T+saved[k+"_bias"],axis=1) for k in FIELDS}


def summary(rows):
    adapted = [dict(mood=r["expected_mood"]) for r in rows]
    report = {}
    for k in ("round3","context","new_char","new_neural","mood"):
        report[k] = metrics(adapted,[r[k] for r in rows])
    for k in ("movement","gated"):
        report[k] = dict(positive_on_tense=sum(r[k] in UP and r["expected_mood"]=="tense" for r in rows),
                         positive_on_warm=sum(r[k] in UP and r["expected_mood"] in ("cheerful","loving") for r in rows))
    if rows[0]["group"] in ("same_reply","different_ending","reserved"):
        groups = defaultdict(list)
        for r in rows:
            groups[r["family"],r["language"]].append(r)
        for k in ("round3","context","new_char","new_neural","mood"):
            report[k]["groups_correct"] = sum(all(r[k]==r["expected_mood"] for r in g) for g in groups.values())
            report[k]["groups_total"] = len(groups)
    if rows[0]["group"]=="reserved":
        report["task_scores"] = {}
        for k in [*FIELDS,"gated","gated_speech"]:
            true = [r["expected_"+dict(gated="movement",gated_speech="speech").get(k,k)] for r in rows]
            guess = [r[k] for r in rows]
            report["task_scores"][k] = dict(correct=sum(a==b for a,b in zip(true,guess)),
                                              macro_f1=float(f1_score(true,guess,average="macro",zero_division=0)))
        report["langs"] = {l:{k:sum(r[k]==r["expected_mood"] for r in rows if r["language"]==l)
                             for k in ("round3","context","new_char","new_neural","mood")} for l in LANGS}
    if rows[0]["group"]=="replay":
        for k in ("round3","context","new_char","new_neural","mood"):
            report[k]["nonconflict_false_tense"] = sum(r["conflict"]=="False" and r[k]=="tense" for r in rows)
            report[k]["external_false_tense"] = sum(r["family"] in ("external_anger","work_upset_one_partner","exam_stress")
                                                     and r[k]=="tense" for r in rows)
        report["movement_by_family"] = {f:dict(Counter(r["gated"] for r in rows if r["family"]==f))
                                          for f in sorted({r["family"] for r in rows})}
    return report


def evaluate():
    meta = json.loads((OUT/"run.json").read_text())
    assert meta["revision"]==REV and meta["classes"]==CLASSES
    for name,h in meta["sha256"].items():
        assert digest(OUT/name)==h
    rows = build()
    for split in ("train","dev"):
        assert meta[split]==data_hash([r for r in rows if r["split"]==split])
    reserved = [dict(**r,group="reserved",expected=r["mood"]) for r in rows if r["split"]=="test"]
    old = [r for r in read_csv("mochi-context/predictions.csv") if r["group"]!="development"]
    replay = read_csv("mochi-v4-round3/regression.csv")
    for r,s in zip((r for r in old if r["group"]=="replay"),replay,strict=True):
        assert (r["text"],r["expected"]) == (s["text"],s["mood"])
        r["conflict"]=s["conflict"]
    sys.path.insert(0,str(HERE.parent/"v4"))
    from check_round3 import infer
    path = ROOT/"reports/mochi-v4-round3/Mochi-V4-Round3.zip"
    with zipfile.ZipFile(path) as z:
        prev = json.loads(gzip.decompress(z.read("round3-research.json.gz")))
    # Verify the local Round 3 export against the prior Colab predictions.
    baseline = [prev["classes"][i] for i in infer(prev,reserved+old).argmax(1)]
    assert baseline[len(reserved):]==[r["round3"] for r in old]
    tok,base,initial = setup(WEIGHTS)
    frozen = cache(tok,base,reserved)
    previous = WEIGHTS.parent/"run/context.safetensors"
    assert digest(previous)==json.loads((ROOT/"reports/mochi-context/metrics.json").read_text())["checkpoint"]
    initial.load_state_dict(load_file(str(previous)))
    former = old_predict(initial,frozen)[0]
    for r,b,p in zip(reserved,baseline[:len(reserved)],former,strict=True):
        r.update(round3=b,context=CLASSES["mood"][p.argmax()])
    net = Multi(initial.layers)
    net.load_state_dict(load_file(str(OUT/"multi.safetensors")))
    net.to(next(base.parameters()).device)
    char = np.load(OUT/"character.npz",allow_pickle=False)
    w = meta["neural_weight"]
    results = []
    groups = defaultdict(list)
    for r in reserved+old:
        groups[r["group"]].append(r)
    for name, part in groups.items():
        valid = [r for r in part if r["text"]]
        features = frozen if name=="reserved" else cache(tok,base,valid)
        a = predict(net,features)
        b = char_infer(char,valid)
        combined = blend(a,b,w)
        labels = {k:decode(combined,k) for k in FIELDS}
        neural,character = decode(a,"mood"),decode(b,"mood")
        j = 0
        for r in part:
            gold = {"expected_"+k:r.get(k,"") for k in FIELDS}
            gold["expected_mood"] = r["expected"]
            if r["text"]:
                raw = {k:labels[k][j] for k in FIELDS}
                movement, speech = decision(raw,combined["movement"][j].max())
                nc,nn = character[j],neural[j]
                j += 1
            else:
                raw = dict(zip(FIELDS,"neutral none neutral calm none idle silent".split()))
                nc=nn="neutral"
                movement,speech="idle","silent"
            results.append(dict(group=name,language=r["language"],family=r["family"],text=r["text"],
                    conflict=r.get("conflict",""),**gold,round3=r["round3"],context=r["context"],
                    new_char=nc,new_neural=nn,**raw,gated=movement,gated_speech=speech))
        print("Evaluated",name,len(part),flush=True)
    char.close()
    with (OUT/"predictions.csv").open("w",encoding="utf-8-sig",newline="") as f:
        wr=csv.DictWriter(f,fieldnames=list(results[0]))
        wr.writeheader()
        wr.writerows(results)
    metrics_by_group = {key:summary([r for r in results if r["group"]==key]) for key in groups}
    (OUT/"evaluation.json").write_text(json.dumps(metrics_by_group,indent=2),encoding="utf8")


if __name__=="__main__":
    evaluate()
