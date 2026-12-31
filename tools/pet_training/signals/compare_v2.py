"""Conservative movement policy and local multilingual detectors. No network or alert actions."""
import json
from collections import Counter
import numpy as np
from scipy.special import softmax
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from scipy.sparse import hstack
from vectors_v2 import DATA,ROOT,OUT,LANGS,direct,chats,chat_features,vec,messages,lexical
from threat_v2 import margins
from fusion import scores,mix,CLASSES,FIELDS
from sources import normalize

from movement_v2 import POS,movement

def counts(y,g):
    tp=int(sum(y&g))
    fp=int(sum(~y&g))
    fn=int(sum(y&~g))
    return dict(tp=tp,fp=fp,fn=fn,tn=int(sum(~y&~g)),precision=tp/max(1,tp+fp),
                recall=tp/max(1,tp+fn),f1=2*tp/max(1,2*tp+fp+fn))


def threats():
    rows=direct()
    text=[r["text"] for r in rows]
    x=vec(text,"direct")
    train,dev,test=[np.array([r['split']==s for r in rows]) for s in ("train","dev","test")]
    y=np.array([bool(r["threat"]) for r in rows])
    with np.load(OUT/"threat.npz",allow_pickle=False) as saved:
        old=margins([normalize(t) for t in text],saved["w"],saved["b"],
                    {"w":saved["old_w"],"b":saved["old_b"]})
        baseline=old[:,3]>=saved["old_cut"][0]
    z=lexical(text)
    options=[]
    for scale in (0,1,2,3,5):
        a=hstack([x,z*scale],format="csr")
        clf=LogisticRegression(C=16,max_iter=500).fit(a[train],y[train])
        scores=clf.decision_function(a)
        options.append((float(f1_score(y[dev],scores[dev]>=0)),scale,clf,scores))
    _,scale,clf,scores=max(options,key=lambda r:r[0])
    cut=0
    pred=scores>=cut
    np.savez_compressed(OUT/"direct.npz",w=clf.coef_,b=clf.intercept_,cut=cut,scale=scale)
    result={}
    for lang in LANGS+["total"]:
        ix=test & np.array([lang=="total" or r["language"]==lang for r in rows])
        result[lang]=dict(previous_english_only=counts(y[ix],baseline[ix]),candidate=counts(y[ix],pred[ix]))
    result["threshold"]=cut
    result["dev_f1_and_scale"]=[a[:2] for a in options]
    result["training"]=int(train.sum())
    result["dev"]=int(dev.sum())
    (OUT/"direct.json").write_text(json.dumps(result,indent=2),encoding="utf-8")
    print("Fictional threats",result["total"])


def mood_input(z):
    a,b=np.split(z,2)
    return np.hstack([a,.55*b])




def chats_check():
    train,dev,test=chats()
    features=mood_input(vec(chat_features(train+dev+test),"chat2"))
    clf=LogisticRegression(C=12,class_weight="balanced",max_iter=1000)
    clf.fit(features[:len(train)],[r["mood"] for r in train])
    assert list(clf.classes_)==CLASSES["mood"]
    p_new=clf.predict_proba(features[len(train):])
    old=json.loads((ROOT/"reports/mochi-signals/fusion.json").read_text())
    def previous(split,rows):
        return mix(*scores(split,rows),old["chosen_weight"])
    dv=previous("dev",dev)
    def quality(w):
        p=dv["mood"]*(1-w)+p_new[:len(dev)]*w
        return float(f1_score([r["mood"] for r in dev],clf.classes_[p.argmax(1)],average="macro"))
    curve=[(w,quality(w)) for w in [0,.1,.2,.3,.4,.5,.6]]
    # Retain the previous mood predictor when an experimental change barely
    # changes validation F1. The raw experiment stays in the report.
    proposal=max(curve,key=lambda t:t[1])[0]
    best=proposal if quality(proposal)>quality(0)+.005 else 0
    np.savez_compressed(OUT/"context.npz",coef=clf.coef_,bias=clf.intercept_,weight=best,classes=clf.classes_)
    p=previous("predictions",test)
    before=clf.classes_[p["mood"].argmax(1)]
    experimental=clf.classes_[((1-proposal)*p["mood"]+proposal*p_new[len(dev):]).argmax(1)]
    p["mood"]=(1-best)*p["mood"]+best*p_new[len(dev):]
    after=clf.classes_[p["mood"].argmax(1)]
    moves=[movement(p,i) for i in range(len(test))]
    for i in range(len(test)):
        assert movement(p,i,sos=True)==("still","silent")
        assert movement(p,i,consent=False)==("off","silent")
        assert movement(p,i,consent=False,sos=True)==("still","silent")
        assert moves[i][1]!="playful" or moves[i][0]=="hop"
    for i,r in enumerate(test):
        if not r["text"]:
            after[i]=before[i]
            moves[i]=("idle","silent")
    results=dict(dev=curve,chosen=best,experimental_weight=proposal,groups={})
    for group in dict.fromkeys(r["group"] for r in test):
        ix=[i for i,r in enumerate(test) if r["group"]==group]
        def subset(m):
            return [i for i in ix if test[i]["expected_mood"] in m]
        fight=subset(["tense"])
        warm=subset(["loving","cheerful"])
        stats={"n":len(ix),"arguments":len(fight),"warm":len(warm)}
        for n,g in (("before",before),("experimental",experimental),("after",after)):
            stats[n]=dict(correct=int(sum(test[i]["expected_mood"]==g[i] for i in ix)),
                detected=int(sum(g[i]=="tense" for i in fight)),
                positive_on_tense=sum(g[i] in ("loving","cheerful") for i in fight),
                false_tense=int(sum(g[i]=="tense" and (test[i]["conflict"]=="False" if group=="replay"
                             else test[i]["expected_mood"]!="tense") for i in ix)))
        assert stats["before"]["correct"]==old["evaluation"][group]["selected"]["correct"]
        stats["positive_move_on_tense"]=sum(moves[i][0] in POS for i in fight)
        stats["positive_move_on_warm"]=sum(moves[i][0] in POS for i in warm)
        stats["tense_movements"]=Counter(moves[i][0] for i in fight)
        if group=="reserved":
            stats["exact_move"]=sum(moves[i][0]==test[i]["expected_movement"] for i in ix)
            stats["mutual"]=Counter(moves[i][0] for i in ix if test[i]["expected_repair"]=="mutual")
        results["groups"][group]=stats
    for lang in LANGS:
        ix=[i for i,r in enumerate(test) if r["language"]==lang and r["group"]!="replay"]
        results[lang]=dict(n=len(ix),before=int(sum(test[i]['expected_mood']==before[i] for i in ix)),
                           after=int(sum(test[i]['expected_mood']==after[i] for i in ix)))
    (OUT/"chat.json").write_text(json.dumps(results,indent=2),encoding="utf8")
    print("Mood",curve,results["groups"]["replay"])
    print("Animation",sum(g["positive_move_on_tense"] for g in results["groups"].values()))


if __name__=="__main__":
    threats()
    chats_check()
