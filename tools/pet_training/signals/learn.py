"""Fit local hashed linear baselines per annotation scheme. No message text in outputs."""
from collections import Counter
import gc
import json
import sys
import numpy as np
from scipy.sparse import hstack
from sklearn.feature_extraction.text import HashingVectorizer
from sklearn.linear_model import SGDClassifier
from sklearn.metrics import precision_recall_curve,average_precision_score,f1_score,precision_recall_fscore_support
from sklearn.preprocessing import normalize as unit
from sources import TASKS, MULTI, mochi, prepare, key, normalize, civil_source
from fetch import OUT, DATA, sha

# Fixed namespace per feature type. No vocabulary or text saved.
DIM=65536
def features(texts):
    mats=[]
    for analyzer,ngram in (("word",(1,2)),("char",(3,4))):
        vec=HashingVectorizer(analyzer=analyzer,ngram_range=ngram,alternate_sign=False,
                              n_features=DIM,dtype=np.float32,lowercase=False,binary=True)
        mats.append(vec.transform(texts))
    return unit(hstack(mats,format="csr"),copy=False)


def civil(block):
    parts={}
    seen=set(block)
    removed=Counter()
    for sp in ("test","dev","train"):
        rows=[]
        for t,y in civil_source(sp):
            s=normalize(t)
            h=key(s)
            if len(s)<2 or h in seen:
                removed["empty_or_overlap"]+=1
                continue
            seen.add(h)
            rows.append((s,y))
        parts[sp]=rows
    return parts,removed


def vectorize(rows):
    for j in range(0,len(rows),1024):
        batch=rows[j:j+1024]
        yield features([x for x,y in batch]),np.array([y for x,y in batch],dtype=np.int8)


def fit(rows,task):
    # Use sparse blocks to keep long comments from exhausting RAM.
    y=np.array([y for x,y in rows],dtype=np.int8)
    w=np.zeros((len(TASKS[task]),2*DIM),dtype=np.float32)
    b=np.zeros(len(w),dtype=np.float32)
    positive=(y==1).sum(axis=0)
    negative=(y==0).sum(axis=0)
    assert min(positive)>0 and min(negative)>0
    blocks=list(vectorize(rows))
    for i in range(len(w)):
        mult=min(12,(negative[i]/positive[i])**.5)
        clf=SGDClassifier(loss="log_loss",alpha=1e-5,random_state=374,average=True,learning_rate="optimal")
        rng=np.random.default_rng(374)
        for _ in range(5):
            for j in rng.permutation(len(blocks)):
                x,yb=blocks[j]
                known=yb[:,i]>=0
                if not known.any():
                    continue
                labels=yb[known,i]
                weights=np.where(labels==1,mult,1).astype(np.float32)
                clf.partial_fit(x if known.all() else x[known],labels,classes=np.array([0,1]),
                                sample_weight=weights)
        w[i]=clf.coef_[0]
        b[i]=clf.intercept_[0]
    assert np.isfinite(w).all() and np.isfinite(b).all()
    return w,b


def infer(rows,w,b):
    logits,targets=[],[]
    for x,y in vectorize(rows):
        logits.append(x@w.T+b)
        targets.append(y)
    return np.vstack(logits),np.vstack(targets)


def threshold(scores,labels):
    mask=labels>=0
    y,s=labels[mask],scores[mask]
    if y.sum()<3:
        return 0.0
    p,r,t=precision_recall_curve(y,s)
    return float(t[np.argmax((2*p*r/(p+r+1e-9))[:-1])])


def evaluate(task,out,y,cut):
    multilabel=task in MULTI
    pred=(out>=cut) if multilabel else np.eye(y.shape[1],dtype=bool)[out.argmax(1)]
    detail={}
    for i,name in enumerate(TASKS[task]):
        valid=y[:,i]>=0
        gold=y[valid,i]
        guess=pred[valid,i]
        p,r,f,_=precision_recall_fscore_support(gold,guess,average="binary",zero_division=0)
        detail[name]=dict(n=len(gold),positive=int(gold.sum()),flagged=int(guess.sum()),tp=int(gold@guess.astype(np.int64)),
                          precision=float(p),recall=float(r),f1=float(f),
                          average_precision=float(average_precision_score(gold,out[valid,i])))
    valid=y>=0
    return dict(macro_f1=float(np.mean([s["f1"] for s in detail.values()])),
                micro_f1=float(f1_score(y[valid],pred[valid],zero_division=0)),labels=detail)


def run(task,blocked):
    print("Start",task,flush=True)
    parts,skipped=civil(blocked) if task=="civil" else prepare(task,blocked)
    sizes={k:len(v) for k,v in parts.items()}
    print("Clean",sizes,flush=True)
    w,b=fit(parts.pop("train"),task)
    gc.collect()
    scores,y=infer(parts.pop("dev"),w,b)
    cut=np.array([threshold(scores[:,i],y[:,i]) for i in range(y.shape[1])],dtype=np.float32)
    report=dict(task=task,counts=sizes,removed=dict(skipped),dev=evaluate(task,scores,y,cut))
    path=OUT/(task+".npz")
    np.savez_compressed(path,w=w,b=b,cut=cut,labels=np.array(TASKS[task]))
    with np.load(path,allow_pickle=False) as model:
        scores,y=infer(parts.pop("test"),model["w"],model["b"])
        report["test"]=evaluate(task,scores,y,model["cut"])
    report["sha256"]=sha(path)
    (OUT/(task+".json")).write_text(json.dumps(report,indent=2),encoding="utf8")
    print("Test",task,report["test"]["macro_f1"],report["test"]["micro_f1"],flush=True)


if __name__=="__main__":
    OUT.mkdir(exist_ok=True,parents=True)
    manifest=json.loads((OUT/"sources.json").read_text())
    assert all(meta["sha256"]==sha(DATA/k) for k,meta in manifest.items())
    blocked=mochi()
    for task in sys.argv[1:] or TASKS:
        run(task,blocked)
        gc.collect()
