"""Re-evaluate direct-threat ranking at explicit operating points. Never trigger app behavior."""
import json
import re
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import precision_recall_curve
from sklearn.model_selection import StratifiedKFold
from sources import civil_source,mochi,normalize,key
from threat_v2 import predict,measures,OUT,DATA
from fetch import sha

# Predeclared text properties. Detect potential threats in a public-comment corpus,
# not partner intent, and keep reported speech or third-person discussion separate.
PATTERNS=[
    r"\b(you|your|youre|yourself|u)\b", r"\b(i|i'm|i'll|we|we'll|i will|i am|im)\b",
    r"\b(will|gonna|going to|better|if|or else|unless|tomorrow)\b",
    r"\b(kill|shoot|hang|die|burn|beat|punch|attack|bomb|murder|stab|hurt|destroy|rape|slap|break)\w*\b",
    r"\b(death|dead|blood|bullet|gun|knife|rifle|weapons?)\b",
    r"\b(should|need to|deserve|ought to|must|time to|hope|wish|want to)\b",
    r"\b(said|says|reported|asked|accused|article|news|movie|police|charges|killed|murdered|died)\b",
    r"\b(never|not|don't|do not|cannot|won't|isn't)\b",
    r"\b(kill|shoot|hang|beat|punch|attack|murder|stab|hurt|slap|break|destroy)\s+(you|your|him|her|them|all|every)\b",
    r"\b(will|would|gonna|should|want to|going to|let's)\s+(\w+ ){0,2}(kill|hurt|shoot|hang|beat|punch|attack|murder|stab|slap|break|destroy)\b",
    r"[?!]",r"""["“”]"""]
RX=[re.compile(p) for p in PATTERNS]


def joined(x,comments):
    extra=np.array([[float(bool(p.search(s))) for p in RX]+[np.log1p(len(s))] for s in comments])
    return np.column_stack([x,extra])


def model(x,y,train):
    center=x[train].mean(0)
    scale=x[train].std(0).clip(.01)
    clf=LogisticRegression(C=.02,max_iter=500)
    clf.fit((x[train]-center)/scale,y[train])
    w=clf.coef_[0]/scale
    b=clf.intercept_[0]-w@center
    return w,b


def table():
    path=DATA/"validation_margins.npz"
    if path.exists():
        with np.load(path) as z:
            assert z["digest"].item()==sha(OUT/"threat.npz")
            return {k:z[k] for k in z.files}
    with np.load(OUT/"threat.npz",allow_pickle=False) as z:
        old={"w":z["old_w"],"b":z["old_b"]}
        w,b=z["w"],z["b"]
    seen=mochi()
    result=dict(digest=sha(OUT/"threat.npz"))
    for sp in ["test","dev"]:
        rows=[]
        for t,y in civil_source(sp):
            s=normalize(t)
            h=key(s)
            if len(s)<2 or h in seen:
                continue
            seen.add(h)
            rows.append((s,y[0]))
        x,y=predict(rows,w,b,old)
        result[sp+"_x"]=joined(x,[t for t,_ in rows])
        result[sp+"_y"]=y
        print(sp,len(y),flush=True)
    np.savez_compressed(path,**result)
    return result


def main():
    a=table()
    x,y=a["dev_x"],a["dev_y"]
    logits=np.zeros(len(y))
    for tr,va in StratifiedKFold(5,shuffle=True,random_state=374).split(x,y):
        w,b=model(x,y,tr)
        logits[va]=x[va]@w+b
    w,b=model(x,y,np.arange(len(y)))
    p,r,t=precision_recall_curve(y,logits)
    tx,ty=a["test_x"],a["test_y"]
    with np.load(OUT/"threat.npz") as m:
        check=measures(ty,tx[:,:4]@m["weights"],float(m["cut"]))
        assert check["tp"]==90 and check["fp"]==281
    reports={}
    for name,floor in [("primary",.25),("sensitivity",.15),("precision",.40)]:
        valid=np.flatnonzero((p[:-1]>=floor)&(r[:-1]>0))
        if not valid.size:
            continue
        cut=float(t[valid[0]])
        reports[name]=dict(cut=cut,dev=measures(y,logits,cut),test=measures(ty,tx@w+b,cut))
    (OUT/"calibration.json").write_text(json.dumps(reports,indent=2))
    np.savez_compressed(OUT/"calibration.npz",w=w,b=b,cut=reports["primary"]["cut"])
    print(reports,flush=True)


if __name__=="__main__":
    main()
