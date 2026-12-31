"""Recompute frozen reference probabilities on fictional development and evaluation rows."""
import sys
import json
import csv
import numpy as np
from fetch import ROOT, DATA

sys.path.insert(0,str(ROOT/"tools/pet_training/context"))
from prepare import WEIGHTS,read_csv
from expanded import OUT,FIELDS,CLASSES,data_hash
from context_model import cache,setup,digest
from train_multi import Multi, predict, blend, decode
from evaluate_multi import char_infer
from safetensors.torch import load_file

def main():
    meta=json.loads((OUT/"run.json").read_text())
    assert all(digest(OUT/f)==h for f,h in meta["sha256"].items())
    tok,base,init=setup(WEIGHTS)
    net=Multi(init.layers)
    net.load_state_dict(load_file(str(OUT/"multi.safetensors")))
    net.to(next(base.parameters()).device)
    char=np.load(OUT/"character.npz",allow_pickle=False)
    for split in ("dev","predictions"):
        rows=read_csv("mochi-multitask/"+split+".csv")
        if split=="dev":
            assert data_hash(rows)==meta["dev"]
        ids=[j for j,r in enumerate(rows) if r["text"]]
        probs={k:np.zeros((len(rows),len(v)),dtype=np.float32) for k,v in CLASSES.items()}
        for start in range(0,len(ids),384):
            chosen=ids[start:start+384]
            part=[rows[i] for i in chosen]
            preds=blend(predict(net,cache(tok,base,part)),char_infer(char,part),meta["neural_weight"])
            for k in FIELDS:
                probs[k][chosen]=preds[k]
        for j,r in enumerate(rows):
            if not r["text"]:
                for k in FIELDS:
                    probs[k][j,CLASSES[k].index(r[k])]=1
        if split=="predictions":
            for k in FIELDS:
                assert decode(probs,k)==[r[k] for r in rows],k
        np.savez_compressed(DATA/(split+"-reference.npz"),**probs,rows=data_hash(rows))
        print("Verified",split,len(rows),flush=True)

if __name__=="__main__":
    main()
