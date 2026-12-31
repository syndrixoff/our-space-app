"""Offline candidate inference and regression tests using only preinstalled weights."""
import argparse
import json
import sys
from pathlib import Path
from collections import Counter

from fetch import ROOT, OUT, DATA, sha
from fusion import mix,decode,transform,AFFECT,CLASSES,FIELDS,scores
import numpy as np
from scipy.special import softmax
from evaluate_multi import decision,UP
from movement_v2 import movement
from prepare import WEIGHTS,read_csv
from context_model import setup,FILES,cache
from train_multi import Multi,predict,blend
from safetensors.torch import load_file
from evaluate_multi import char_infer

BASE=ROOT/"reports/mochi-multitask"


def run(rows):
    # This path has no network fallback. All base files must match the pinned revision.
    for name,h in FILES.items():
        if not (WEIGHTS/name).is_file() or sha(WEIGHTS/name)!=h:
            raise ValueError("Offline base missing or corrupt: "+name)
    meta=json.loads((BASE/"run.json").read_text())
    recipe=json.loads((OUT/"fusion.json").read_text())
    for name,h in meta["sha256"].items():
        assert sha(BASE/name)==h
    for task in AFFECT:
        assert sha(OUT/(task+".npz"))==json.loads((OUT/(task+".json")).read_text())["sha256"]
    tok,base,init=setup(WEIGHTS)
    net=Multi(init.layers)
    net.load_state_dict(load_file(str(BASE/"multi.safetensors")))
    net.to(next(base.parameters()).device)
    with np.load(BASE/"character.npz",allow_pickle=False) as c:
        p=blend(predict(net,cache(tok,base,rows)),char_infer(c,rows),meta["neural_weight"])
    x=transform(rows)
    with np.load(OUT/"mochi_affect.npz",allow_pickle=False) as m:
        n={k:softmax(x@m[k+"_coef"].T+m[k+"_bias"],axis=1) for k in FIELDS}
    return mix(p,n,recipe["chosen_weight"])


def decisions(p, *, legacy=False):
    answer=[]
    for i in range(len(p["mood"])):
        labels={k:CLASSES[k][p[k][i].argmax()] for k in FIELDS}
        move,speech=decision(labels,p["movement"][i].max()) if legacy else movement(p,i)
        answer.append({**labels,"gated":move,"gated_speech":speech})
    return answer


def verify():
    rows=read_csv("mochi-multitask/predictions.csv")
    meta=json.loads((OUT/"fusion.json").read_text())
    prior,external=scores("predictions",rows)
    p=mix(prior,external,meta["chosen_weight"])
    for k,v in p.items():
        np.testing.assert_allclose(v.sum(1),1,atol=1e-6)
    probes=[0,10,21,42,67,89]
    direct=run([rows[i] for i in probes])
    for k in FIELDS:
        np.testing.assert_allclose(p[k][probes],direct[k],atol=1e-5)
    result=decisions(p)
    old=decisions(prior,legacy=True)
    assert all(r["gated"]==o["gated"] and r["gated_speech"]==o["gated_speech"] for r,o in zip(rows,old))
    report={}
    for key in meta["evaluation"]:
        ix=[i for i,r in enumerate(rows) if r["group"]==key]
        assert sum(result[i]["mood"]==rows[i]["expected_mood"] for i in ix)==meta["evaluation"][key]["selected"]["correct"]
        fight=[i for i in ix if rows[i]["expected_mood"]=="tense"]
        warm=[i for i in ix if rows[i]["expected_mood"] in ("cheerful","loving")]
        outcomes={}
        for name,dec in [("before",old),("prior_policy_with_affect",decisions(p,legacy=True)),("after",result)]:
            outcomes[name]=dict(tense_moves=dict(Counter(dec[i]["gated"] for i in fight)),
               tense_positive=sum(dec[i]["gated"] in UP for i in fight),
               warm_positive=sum(dec[i]["gated"] in UP for i in warm))
            if key=="reserved":
                outcomes[name]["matched"]=sum(rows[i]["expected_movement"]==dec[i]["gated"] for i in ix)
                outcomes[name]["mutual"]=dict(Counter(dec[i]["gated"] for i in ix if rows[i]["expected_repair"]=="mutual"))
                outcomes[name]["languages"]={lang:sum(rows[i]["expected_mood"]==dec[i]["mood"] and rows[i]["language"]==lang for i in ix)
                                          for lang in sorted({rows[i]["language"] for i in ix})}
        report[key]=outcomes
    print("Reloaded model and checked",len(rows),"desktop decisions",flush=True)
    print(report["reserved"],report["replay"],flush=True)
    output=ROOT/"reports/mochi-v2-signals"
    output.mkdir(exist_ok=True)
    (output/"decisions.json").write_text(json.dumps(report,indent=2),encoding="utf8")


if __name__=="__main__":
    parser=argparse.ArgumentParser(description="Local research only. Input one fictional dialogue with a: and b: markers.")
    parser.add_argument("--verify",action="store_true")
    args=parser.parse_args()
    if args.verify:
        verify()
    else:
        line=sys.stdin.readline(8193).strip()
        if len(line)>8192 or not line.startswith("a: ") or " b: " not in line:
            parser.error("Use speaker markers a: and b: in a single fictional conversation.")
        print(json.dumps(decisions(run([dict(text=line)]))[0]))
