"""Does auxiliary affect supervision improve Mochi? Never feed safety outputs into the pet."""
import csv
import json
import re
import sys
import numpy as np
from scipy.special import softmax,expit
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from fetch import ROOT,OUT,DATA,sha
from learn import features
from sources import normalize,TASKS,MULTI
sys.path.insert(0,str(ROOT/"tools/pet_training/context"))
from expanded import CLASSES,FIELDS,data_hash
from prepare import read_csv

AFFECT=["go","xed","brighter_eng","brighter_hin","hinemo","tamil_sentiment","social"]
WEIGHTS=[1,.28,.23,.30,.28,.40,.16]


def transform(rows):
    turns=[]
    for r in rows:
        messages=re.split(r"(?:^| )[ab]: ",r["text"])[1:] or [""]
        turns.append([normalize(s) for s in messages])
    flattened=[m for window in turns for m in window]
    unique=list(dict.fromkeys(flattened))
    ix={s:i for i,s in enumerate(unique)}
    x=features(unique)
    signals=[]
    for task in AFFECT:
        with np.load(OUT/(task+".npz"),allow_pickle=False) as model:
            assert list(model["labels"])==TASKS[task]
            margins=x@model["w"].T+model["b"]
            # Feature values only, not calibrated confidence estimates.
            signals.append(expit(margins-model["cut"]) if task in MULTI else softmax(margins,axis=1))
    scores=np.hstack(signals)
    result=[]
    for window in turns:
        a=scores[[ix[m] for m in window]]
        result.append(np.concatenate([a.mean(0),a.max(0),a[-1],a[-1]-a[0]]))
    return np.stack(result)


def fit(train):
    x=transform(train)
    params={}
    for k in FIELDS:
        idx=[i for i,r in enumerate(train) if r[k]]
        clf=LogisticRegression(C=.3,max_iter=700,class_weight="balanced")
        clf.fit(x[idx],[train[i][k] for i in idx])
        assert list(clf.classes_)==CLASSES[k]
        params[k+"_coef"]=clf.coef_
        params[k+"_bias"]=clf.intercept_
    np.savez_compressed(OUT/"mochi_affect.npz",**params)


def scores(split,rows):
    with np.load(DATA/(split+"-reference.npz"),allow_pickle=False) as base:
        assert base["rows"].item()==data_hash(rows)
        ref={k:base[k] for k in FIELDS}
    x=transform(rows)
    with np.load(OUT/"mochi_affect.npz",allow_pickle=False) as m:
        new={k:softmax(x@m[k+"_coef"].T+m[k+"_bias"],axis=1) for k in FIELDS}
    for i,r in enumerate(rows):
        if not r["text"]:
            for k in FIELDS:
                new[k][i]=ref[k][i]
    return ref,new


def decode(probs,k):
    return np.array(CLASSES[k])[probs[k].argmax(1)]


def mix(ref,new,w):
    return {k:ref[k]*(1-w)+new[k]*w for k in FIELDS}


def selection(rows,p):
    fs=[]
    for k in FIELDS:
        pairs=[(r[k],s) for r,s in zip(rows,decode(p,k)) if r[k]]
        y,t=zip(*pairs)
        fs.append(f1_score(y,t,labels=CLASSES[k],average="macro",zero_division=0))
    return float(np.average(fs,weights=WEIGHTS))


def explain(rows,p):
    y=np.array([r["expected_mood"] for r in rows])
    pred=decode(p,"mood")
    t=y=="tense"
    warm=np.isin(y,["cheerful","loving"])
    positive=np.isin(pred,["cheerful","loving"])
    i_non=np.array([r["conflict"]=="False" for r in rows]) if rows[0]["group"]=="replay" else ~t
    result=dict(rows=len(y),correct=int((pred==y).sum()),recognized=int(((pred=="tense")&t).sum()),
                false_tense=int(((pred=="tense")&i_non).sum()),positive_on_tense=int((positive&t).sum()),
                warm=int((warm&positive).sum()))
    if rows[0]["group"]=="reserved":
        result["each_head"]={k:int(sum(r["expected_"+k]==v for r,v in zip(rows,decode(p,k)))) for k in FIELDS}
    return result


def main():
    train,dev=[read_csv("mochi-multitask/"+s+".csv") for s in ("train","dev")]
    fit(train)
    ref,proposed=scores("dev",dev)
    curves=[(w,selection(dev,mix(ref,proposed,w))) for w in (0,.10,.20,.30,.40,.50,1)]
    best=max(curves,key=lambda v:v[1])[0]
    print("Development",curves,"selected",best,flush=True)
    meta=dict(dev_weights_scores=curves,chosen_weight=best,labels=CLASSES,affect=AFFECT,
              training_hash=data_hash(train),baseline=sha(ROOT/"reports/mochi-multitask/Mochi-Multitask.zip"))
    rows=read_csv("mochi-multitask/predictions.csv")
    ref,candidates=scores("predictions",rows)
    for k in FIELDS:
        assert list(decode(ref,k))==[r[k] for r in rows]
    selected=mix(ref,candidates,best)
    # Report a fixed low-weight alternative even when development prefers the original.
    evals={}
    for group in dict.fromkeys(r["group"] for r in rows):
        take=[i for i,r in enumerate(rows) if r["group"]==group]
        evals[group]={n:explain([rows[i] for i in take],{k:part[k][take] for k in FIELDS})
                      for n,part in (("prior",ref),("selected",selected),("diagnostic_20pct",mix(ref,candidates,.20)))}
    meta["evaluation"]=evals
    print("Replay",evals["replay"])
    (OUT/"fusion.json").write_text(json.dumps(meta,indent=2),encoding="utf8")


if __name__=="__main__":
    main()
