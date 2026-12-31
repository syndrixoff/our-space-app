"""Compact on-device movement veto. Trained only on fictional dialogue families."""
import gzip,json
import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from vectors_v2 import chats,ROOT,messages
from fetch import sha

ASSET=ROOT/"app/src/main/assets/pet/play-guard.bin"
OUT=ROOT/"reports/mochi-release-candidate"


def main():
    tr,dev,_=chats()
    def pause(r):
        return r["mood"] in ("low","tense") or r.get("scene") in ("pending","space","vent")
    v=TfidfVectorizer(analyzer="char",ngram_range=(2,5),sublinear_tf=True,min_df=2,max_features=18000)
    m=LogisticRegression(C=12,random_state=374,max_iter=600,class_weight="balanced")
    m.fit(v.fit_transform([r["text"] for r in tr]),[pause(r) for r in tr])
    p=m.predict_proba(v.transform([r["text"] for r in dev]))[:,1]
    y=np.array([pause(r) for r in dev])
    warm=np.array([r["mood"] in ("loving","cheerful") for r in dev])
    options=[]
    for cutoff in np.arange(.25,.81,.01):
        allow=p>=cutoff
        options.append(dict(cut=round(float(cutoff),2),tp=int(sum(y&allow)),fp=int(sum(~y&allow)),
                            warm_block=int(sum(warm&allow))))
    chosen=max((r for r in options if r["warm_block"]<=.03*sum(warm) and r["fp"]<=.1*sum(~y)),
               key=lambda r:(r["tp"],-r["fp"],r["cut"]))
    # Learn joyful and affectionate expressions separately from the pause decision.
    # Repairs need their own evidence, never treat an apology as affection.
    def label(r):
        if r.get("scene")!="repair" and r["mood"] in ("cheerful","loving"):
            return r["mood"]
        return "other"
    expression=LogisticRegression(C=15,random_state=375,max_iter=500)
    expression.fit(v.transform([r["text"] for r in tr]),[label(r) for r in tr])
    assert expression.classes_.tolist()==["cheerful","loving","other"]
    context=expression.predict_proba(v.transform([r["text"] for r in dev]))
    latest=expression.predict_proba(v.transform([messages(r)[-1] for r in dev]))
    winner=context.argmax(1)
    correct=expression.classes_[winner]==np.array([label(r) for r in dev])
    for threshold in (.70,.75,.80,.85,.90,.95):
        accept=(winner<2)&(context.max(1)>=threshold)&(p<chosen["cut"])&(latest[np.arange(len(dev)),winner]>=.33)
        if accept.any() and correct[accept].all():
            break
    else:
        raise RuntimeError("No acceptable development setting, keeping previous weights")
    asset=dict(version=2,features=list(v.get_feature_names_out()),idf=v.idf_.round(7).tolist(),
               expression=dict(cut=threshold,last=.33,coefficients=expression.coef_.round(7).tolist(),
                               bias=expression.intercept_.tolist(),classes=expression.classes_.tolist()),
               coefficients=m.coef_[0].round(7).tolist(),intercept=float(m.intercept_[0]),cut=chosen["cut"])
    OUT.mkdir(exist_ok=True,parents=True)
    temp=OUT/"play-guard.bin"
    temp.write_bytes(gzip.compress(json.dumps(asset,separators=(",",":"),ensure_ascii=False).encode(),mtime=0))
    summary=dict(training=len(tr),dev=len(y),dev_pause=int(y.sum()),dev_warm=int(warm.sum()),
                 expression_cut=threshold,dev_expression=int(accept.sum()),dev_errors=int((accept&~correct).sum()),
                 chosen=chosen,sha256=sha(temp),features=len(asset['features']))
    (OUT/"guard.json").write_text(json.dumps(summary,indent=2))
    print(summary)


if __name__=="__main__":
    main()
