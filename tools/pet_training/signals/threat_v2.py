"""Train on sampled Civil Comments and Jigsaw Wikipedia. Select using Civil validation only."""
import csv
import json
import sys
from collections import Counter
import numpy as np
from sklearn.metrics import precision_recall_curve, average_precision_score
from sklearn.feature_extraction.text import HashingVectorizer
from sklearn.linear_model import SGDClassifier
from sklearn.preprocessing import normalize as unit
import pyarrow.parquet as pq
from fetch import ROOT,DATA,sha
from sources import mochi, normalize, key, civil_source
from learn import features
from scipy.sparse import hstack

OUT=ROOT/"reports/mochi-v2-signals"
OUT.mkdir(parents=True,exist_ok=True)
D=2**19

def samples():
    seen=mochi()
    hold={}
    for part in ["test","dev"]:
        rows=[]
        for text,y in civil_source(part):
            s=normalize(text)
            h=key(s)
            if len(s)<2 or h in seen:
                continue
            seen.add(h)
            rows.append((s,y[0]))
        hold[part]=rows
    assert len(hold["test"])==96629 and sum(y for _,y in hold["test"])==219
    training=[]
    for path in sorted(DATA.glob("train-*-of-*.parquet")):
        for batch in pq.ParquetFile(path).iter_batches(columns=["text","threat"],batch_size=8192,use_threads=False):
            for t,y in zip(*(c.to_pylist() for c in batch.columns)):
                if y is None or (y==0 and key(t)[0]>=9):
                    continue
                s=normalize(t)
                h=key(s)
                if len(s)<2 or h in seen:
                    continue
                seen.add(h)
                training.append((s,float(y),0))
    print("Civil training",len(training),flush=True)
    with (DATA/"wiki.csv").open(encoding="utf-8-sig",newline="") as f:
        for r in csv.DictReader(f):
            t=r["comment_text"]
            if r["threat"]=="0" and (r["toxic"]=="0" or key(t)[0]>=128):
                continue
            s=normalize(t)
            h=key(s)
            if len(s)<2 or h in seen:
                continue
            seen.add(h)
            training.append((s,float(r["threat"]),1))
    return training,hold


def matrix(texts):
    blocks=[]
    for typ,rng in [("word",(1,2)),("char_wb",(3,5))]:
        vec=HashingVectorizer(analyzer=typ,ngram_range=rng,alternate_sign=False,
                            n_features=D,dtype=np.float32,lowercase=False,binary=True,
                            token_pattern=r"(?u)\b\w+\b" if typ=="word" else None)
        blocks.append(vec.transform(texts))
    return unit(hstack(blocks,format="csr"),copy=False)


def train(rows):
    # Hard and soft annotation targets expose weakly marked threats without
    # relabeling low-agreement examples as confirmed threats.
    rng=np.random.default_rng(955)
    rng.shuffle(rows)
    models=[SGDClassifier(loss="log_loss",alpha=alpha,average=True,random_state=374)
            for alpha in (3e-6,1e-6,3e-6)]
    from scipy.sparse import save_npz,load_npz
    paths=[]
    cache=DATA/"sparse-threat"
    cache.mkdir(exist_ok=True)
    try:
        for start in range(0,len(rows),2048):
            batch=rows[start:start+2048]
            x=matrix([s for s,v,o in batch])
            path=cache/f"{start}.npz"
            paths.append((path,start))
            save_npz(path,x,compressed=False)
        for epoch in range(5):
            for j in rng.permutation(len(paths)):
                path,start=paths[j]
                x=load_npz(path)
                batch=rows[start:start+x.shape[0]]
                v=np.asarray([r[1] for r in batch])
                wiki=np.asarray([r[2] for r in batch],dtype=bool)
                for m,(clf,threshold,scale) in enumerate(zip(models,(.5,.17,.5),(5,2.5,3))):
                    y=(v>=threshold).astype(np.int32)
                    weights=np.where(y,scale,1.)
                    weights[(v>0)&(v<threshold)] *= (.4 if m!=2 else 1.2)
                    weights[wiki] *= .6
                    clf.partial_fit(x,y,classes=[0,1],sample_weight=weights.astype(np.float32))
            print("Epoch",epoch+1,flush=True)
    finally:
        for path,_ in paths:
            path.unlink(missing_ok=True)
    return np.vstack([m.coef_ for m in models]),np.array([m.intercept_[0] for m in models])


def margins(texts,w,b,old):
    x=matrix(texts)
    return np.column_stack([x@w.T+b,(features(texts)@old["w"].T+old["b"]).ravel()])


def predict(rows,w,b,old):
    scores=[]
    for i in range(0,len(rows),1024):
        part=rows[i:i+1024]
        scores.append(margins([s for s,_ in part],w,b,old))
    return np.vstack(scores),np.asarray([y for _,y in rows])


def measures(y,z,cut):
    pos=(z>=cut)
    tp=int(y[pos].sum())
    fp=int(pos.sum())-tp
    fn=int(y.sum())-tp
    return dict(n=len(y),tp=tp,fp=fp,fn=fn,precision=tp/max(tp+fp,1),recall=tp/max(tp+fn,1),
                f1=2*tp/max(2*tp+fp+fn,1),average_precision=float(average_precision_score(y,z)))


def main():
    training,hold=samples()
    counts=Counter(("wiki" if source else "civil")+("_positive" if val>=.5 else "_other")
                   for _,val,source in training)
    print(counts,flush=True)
    w,b=train(training)
    del training
    with np.load(ROOT/"reports/mochi-signals/civil.npz",allow_pickle=False) as saved:
        old={k:saved[k] for k in ("w","b","cut")}
    x,y=predict(hold.pop("dev"),w,b,old)
    baseline=measures(y,x[:,3],old["cut"][0])
    std=x.std(0)
    assert min(std)>0
    candidates=[]
    for mix in ([1,0,0,0],[0,1,0,0],[0,0,1,0],[1,1,1,0],[1,1,1,1],[2,1,2,1],[1,2,1,1]):
        z=x/std@mix
        p,r,t=precision_recall_curve(y,z)
        # Improve recall while keeping at least the baseline validation precision.
        objective=np.where(p[:-1]>=baseline["precision"],5*p[:-1]*r[:-1]/(4*p[:-1]+r[:-1]+1e-9),0.)
        i=objective.argmax()
        candidates.append((float(objective[i]),mix,float(t[i])))
    _,mix,cut=max(candidates)
    dev=measures(y,x/std@mix,cut)
    print("Dev",dev,mix,flush=True)
    np.savez_compressed(OUT/"threat.npz",w=w,b=b,old_w=old["w"],old_b=old["b"],
                        old_cut=old["cut"],weights=np.array(mix)/std,cut=cut)
    x,y=predict(hold["test"],w,b,old)
    ref=measures(y,x[:,3],old["cut"][0])
    assert (ref["tp"],ref["fp"],ref["fn"])==(77,259,142)
    report=dict(training=counts,dev_prior=baseline,dev=dev,test_prior=ref,test=measures(y,x/std@mix,cut),
                mix=mix,sha256=sha(OUT/"threat.npz"))
    (OUT/"threat.json").write_text(json.dumps(report,indent=2))
    print(report,flush=True)

if __name__=="__main__":
    main()
