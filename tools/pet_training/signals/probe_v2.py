"""Research only. No chat storage, downloads, alerts or automation."""
import argparse
import json
import sys
import numpy as np
from scipy.sparse import hstack
from sources import normalize
from vectors_v2 import OUT, vec, lexical, direct, indic, LANGS
from threat_v2 import margins


def predict(texts):
    if not texts or any(not normalize(t) or len(t)>2048 for t in texts):
        raise ValueError("Expected nonempty examples of at most 2048 characters.")
    x=vec(texts)
    with np.load(OUT/"direct.npz",allow_pickle=False) as d:
        z=hstack([x,lexical(texts)*float(d["scale"])],format="csr")
        flags=(z@d["w"].T+d["b"]).ravel()>=d["cut"]
    with np.load(OUT/"emotion.npz",allow_pickle=False) as e:
        guesses=x@e["coef"].T+e["bias"]>=0
        labels=e["labels"]
    with np.load(OUT/"threat.npz",allow_pickle=False) as m:
        s=margins([normalize(t) for t in texts],m["w"],m["b"],{"w":m["old_w"],"b":m["old_b"]})
        english=s@m["weights"]>=m["cut"]
    return [dict(emotions=list(labels[g]),fictional_direct_threat=bool(d),english_public_comment=bool(c))
            for g,d,c in zip(guesses,flags,english,strict=True)]


def verify():
    from sklearn.metrics import f1_score
    from fetch import sha
    assert sha(OUT/"threat.npz")==json.loads((OUT/"threat.json").read_text())["sha256"]
    test=[r for r in direct() if r["split"]=="test"]
    y=np.array([r["threat"] for r in test],bool)
    answers=predict([r["text"] for r in test])
    flags=np.array([r["fictional_direct_threat"] for r in answers])
    expected=json.loads((OUT/"direct.json").read_text())
    for lang in LANGS:
        ix=np.array([r["language"]==lang for r in test])
        assert (sum(flags&y&ix),sum(flags&~y&ix))==tuple(expected[lang]["candidate"][k] for k in ("tp","fp"))
    print("Verified all 80 fictional threat contrasts across five language varieties.")
    rows=indic()
    expected=json.loads((OUT/"emotion.json").read_text())["benchmark"]
    answers=predict([r["text"] for r in rows])
    with np.load(OUT/"emotion.npz",allow_pickle=False) as e:
        labels=e["labels"]
    for lang in LANGS:
        ix=[i for i,r in enumerate(rows) if r["language"]==lang]
        y=np.array([[k in rows[i]["labels"] for k in labels] for i in ix])
        pred=np.array([[k in answers[i]["emotions"] for k in labels] for i in ix])
        for metric in ["macro","micro"]:
            assert abs(f1_score(y,pred,average=metric,zero_division=0)-expected[lang]["candidate"][metric])<1e-8
    print("Verified six emotion scores on all 720 synthetic examples.")


if __name__=="__main__":
    parser=argparse.ArgumentParser(description="Score one fictional message from stdin. No safety decisions.")
    parser.add_argument("--verify",action="store_true",help="Requires the benchmark data in the training workspace")
    if parser.parse_args().verify:
        verify()
    else:
        line=sys.stdin.readline(2049)
        if not normalize(line) or len(line)>2048:
            parser.error("Use one nonblank fictional message, maximum 2048 characters.")
        print(json.dumps(predict([line.strip()])[0]))
