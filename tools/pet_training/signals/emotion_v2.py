"""Cross-language six-emotion probe. The Indic benchmark is evaluation only."""
import json
from collections import Counter
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from vectors_v2 import vec,indic,OUT,DATA,LANGS,added,lines
from sources import examples,mochi,key,normalize,TASKS
from fetch import sha,HF

LABELS="anger disgust fear joy sadness surprise".split()
MAP=dict(love="joy",gratitude="joy",amusement="joy",excitement="joy",nervousness="fear",
         grief="sadness",annoyance="anger",disappointment="sadness",cheerful="joy",loving="joy",
         tense="anger",low="sadness")
TRANSLATION=HF+"Horizon-Labs/go-emotions-multilingual/resolve/cc727546c7745d874677b0f1f303f78f68536a2b/train.parquet"


def source_rows():
    import pyarrow.parquet as pq
    for name in ("brighter_hin","brighter_eng","hinemo"):
        for split,t,y in examples(name):
            if split!="train" or (name=="hinemo" and key(t)[0]>=12):
                continue
            yield name,t,[lab for i,lab in enumerate(TASKS[name]) if y[i]==1]
    for batch in pq.ParquetFile(DATA/"go35.parquet").iter_batches(batch_size=4096):
        for r in batch.to_pylist():
            if r["lang"]=="Hindi" and key(r["text"])[0]<58:
                yield "go_hindi",r["text"],r["labels"]
                yield "go_original",r["source_text"],r["labels"]
    for r in added():
        if r["mood"]!="tense":
            yield "fictional",r["text"].split(" b: ")[-1],[r["mood"]]


def build():
    block=mochi()
    block.update(key(normalize(r["text"])) for r in indic())
    records={}
    for src,t,labs in source_rows():
        s=normalize(t)
        h=key(s)
        if h in block or len(s)<3:
            continue
        emotions={MAP.get(l,l) for l in labs}
        if emotions and not (emotions & set(LABELS)) and "neutral" not in emotions:
            continue
        target=tuple(-1 if l=="disgust" and src=="brighter_eng" else int(l in emotions) for l in LABELS)
        if h not in records:
            records[h]=(src,s,target)
        elif records[h] and records[h][2]!=target:
            records[h]=None
    return [v for v in records.values() if v]


def main():
    rows=build()
    counts=Counter(r[0] for r in rows)
    print(counts,flush=True)
    base=vec([t for _,t,_ in rows],"emotion2")
    excluded={key(normalize(r["text"])) for r in indic()} | mochi()
    anchors=[(normalize(t),lab) for lab,*vs in lines("affect_seeds.psv") for t in vs
             if key(normalize(t)) not in excluded]
    train=np.vstack([base,vec([t for t,l in anchors],"anchors2")])
    y=np.asarray([r[2] for r in rows]+[tuple(int(l==k) for k in LABELS) for _,l in anchors])
    importance=np.r_[np.ones(len(base)),np.full(len(anchors),10.)]
    counts["anchors"]=len(anchors)
    coeffs=[]
    biases=[]
    for i,label in enumerate(LABELS):
        use=y[:,i]>=0
        clf=LogisticRegression(C=8,class_weight="balanced",max_iter=500)
        clf.fit(train[use],y[use,i],sample_weight=importance[use])
        coeffs.append(clf.coef_[0])
        biases.append(clf.intercept_[0])
    np.savez_compressed(OUT/"emotion.npz",coef=coeffs,bias=biases,labels=LABELS)
    test=indic()
    x=vec([r['text'] for r in test],"indic2")
    reference=np.array([[int(k in r["labels"]) for k in LABELS] for r in test])
    scores=x@np.array(coeffs).T+np.array(biases)
    # No validation or fitting on the synthetic benchmark. No active emotion means neutral.
    guesses=scores>=0
    report=dict(source=TRANSLATION,sha256=sha(DATA/"go35.parquet"),counts=counts,benchmark={})
    from offline import probe
    from fetch import OUT as OLD
    for lang in LANGS:
        idx=[i for i,r in enumerate(test) if r["language"]==lang]
        task={"English":"brighter_eng","Hindi":"brighter_hin","Hinglish":"hinemo"}.get(lang)
        def metrics(z):
            v=reference[idx]
            return dict(micro=float(f1_score(v,z,average="micro",zero_division=0)),
                    macro=float(f1_score(v,z,average="macro",zero_division=0)),exact=int((z==v).all(1).sum()))
        item=dict(n=len(idx),candidate=metrics(guesses[idx]))
        if task:
            old=probe(OLD,task,[test[i]["text"] for i in idx])
            item["existing_task"]=task
            item["existing"]=metrics(np.array([[int(k in r) for k in LABELS] for r in old]))
        report["benchmark"][lang]=item
    print(report,flush=True)
    (OUT/"emotion.json").write_text(json.dumps(report,indent=2))


if __name__=="__main__":
    main()
