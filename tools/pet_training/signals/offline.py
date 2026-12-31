"""Offline research probe. Read one fictional utterance from stdin, emit labels only."""
import argparse
import hashlib
import json
from pathlib import Path
import sys
import numpy as np
from sources import TASKS, MULTI, normalize
from learn import features

def load_task(folder,task):
    if task not in TASKS:
        raise ValueError("Unsupported task")
    path=folder/(task+".npz")
    meta=json.loads((folder/(task+".json")).read_text())
    assert hashlib.sha256(path.read_bytes()).hexdigest()==meta["sha256"]
    with np.load(path,allow_pickle=False) as a:
        assert list(a["labels"])==TASKS[task]
        return a["w"],a["b"],a["cut"]


def probe(folder,task,utterances):
    w,b,cut=load_task(folder,task)
    normalized=[normalize(t) for t in utterances]
    logits=features(normalized)@w.T+b
    out=[]
    for text,scores in zip(normalized,logits):
        if not text:
            out.append([])
        elif task in MULTI:
            out.append([name for name,y,t in zip(TASKS[task],scores,cut) if y>=t])
        else:
            out.append([TASKS[task][scores.argmax()]])
    return out


if __name__=="__main__":
    ap=argparse.ArgumentParser(description="Offline research only. Use fictional examples.")
    ap.add_argument("task",choices=list(TASKS))
    ap.add_argument("--folder",type=Path,default=Path(__file__).resolve().parent)
    args=ap.parse_args()
    message=sys.stdin.readline(8193)
    if len(message)>8192:
        ap.error("Input too long")
    print(json.dumps(dict(task=args.task,research_only=True,
                          candidate_labels=probe(args.folder,args.task,[message])[0])))
