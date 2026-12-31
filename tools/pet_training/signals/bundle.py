"""Assemble separate research archives. No social media posts, training rows or phone chats."""
import hashlib
import json
from pathlib import Path
import zipfile
from fetch import ROOT, OUT, sha
from sources import TASKS
from offline import probe

AFFECT=["go","xed","brighter_eng","brighter_hin","hinemo","tamil_sentiment","social"]
SAFETY=["civil","uli_hi","uli_ta","uli_en","tamil_offensive"]
HERE=Path(__file__).resolve().parent


def verify():
    assert set(AFFECT).isdisjoint(SAFETY) and set(AFFECT+SAFETY)==set(TASKS)
    counts=0
    for k in TASKS:
        meta=json.loads((OUT/(k+".json")).read_text())
        counts+=meta["counts"]["train"]
        for label,stats in meta["test"]["labels"].items():
            assert stats["positive"]>=stats["tp"] and stats["flagged"]>=stats["tp"]
            denom=stats["flagged"]+stats["positive"]
            assert abs(stats["f1"]-2*stats["tp"]/max(1,denom))<1e-6
        out=probe(OUT,k,["", "This is a fictional example.", "நன்றி", "शुक्रिया"])
        assert out[0]==[] and all(set(v)<=set(TASKS[k]) for v in out)
    print("Verified",len(TASKS),"models on",counts,"training instances across tasks")


def package(name,tasks):
    path=ROOT/"share/Mochi-V4"/name
    files=[OUT/'RESULTS.md',OUT/'SOURCES.md']
    files+=[HERE/f for f in ("offline.py","sources.py","learn.py","fetch.py")]
    files+=[OUT/(k+ext) for k in tasks for ext in (".npz",".json")]
    if tasks==AFFECT:
        files+=[OUT/f for f in ["mochi_affect.npz","fusion.json","decisions.json"]]
        files+=[HERE/f for f in ["research.py","fusion.py","movement_v2.py"]]
        files+=[ROOT/'reports/mochi-multitask'/f for f in ("character.npz","multi.safetensors","run.json")]
        files+=[HERE.parent/"context"/f for f in ("train_multi.py","context_model.py","evaluate_multi.py","prepare.py","expanded.py")]
    with zipfile.ZipFile(path,"w",zipfile.ZIP_DEFLATED) as z:
        for f in files:
            z.write(f,f.relative_to(ROOT).as_posix())
        z.writestr("manifest.json",json.dumps({f.relative_to(ROOT).as_posix():sha(f) for f in files},indent=2))
    with zipfile.ZipFile(path) as z:
        assert z.testzip() is None
        for n,h in json.loads(z.read("manifest.json")).items():
            assert hashlib.sha256(z.read(n)).hexdigest()==h
    print(name,path.stat().st_size,sha(path))


if __name__=="__main__":
    verify()
    package("Mochi-Affect-Research.zip",AFFECT)
    package("Mochi-Safety-Research.zip",SAFETY)
