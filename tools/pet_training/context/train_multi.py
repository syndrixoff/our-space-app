"""Fit all heads and choose a shared blend on development only. No tests are loaded."""
import json
import os
from pathlib import Path
import random
import zipfile

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
from safetensors.torch import save_file, load_file
from sklearn.metrics import f1_score
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from threadpoolctl import threadpool_limits

from context_model import setup, batch, batches, cache, digest, DEVICE, SEED, REV, REPO
from expanded import FIELDS, CLASSES, OUT, data_hash
from prepare import WEIGHTS, read_csv

# Overall mood, distress target, feeling, tension, repair, movement and speech.
LOSS = dict(zip(FIELDS, (1, .28, .23, .30, .28, .40, .16), strict=True))


class Multi(nn.Module):
    def __init__(self, layers):
        super().__init__()
        self.layers = layers
        self.norm = nn.LayerNorm(768)
        self.dropout = nn.Dropout(.18)
        self.heads = nn.ModuleDict({k:nn.Linear(768,len(v)) for k,v in CLASSES.items()})

    def forward(self, x, mask, final):
        bias = (~mask[:,None,None,:]).to(x.dtype) * -10000
        for layer in self.layers:
            x = layer(x,attention_mask=bias)[0]

        def pool(m):
            return (x*m.unsqueeze(-1)).sum(1)/m.sum(1,keepdim=True).clamp_min(1)

        # Pool history separately to preserve cues before an uninformative final turn.
        h = self.dropout(self.norm(torch.cat([pool(mask), pool(mask & ~final)], dim=-1)))
        return {k:head(h) for k,head in self.heads.items()}


class Character:
    def __init__(self, rows):
        self.vec = TfidfVectorizer(analyzer="char", ngram_range=(2,5), sublinear_tf=True)
        x = self.vec.fit_transform([r["text"] for r in rows])
        self.heads = {}
        with threadpool_limits(limits=1):
            for k in FIELDS:
                keep = [i for i,r in enumerate(rows) if r[k]]
                head = LogisticRegression(C=10,max_iter=800,class_weight="balanced",random_state=SEED)
                head.fit(x[keep], [rows[i][k] for i in keep])
                assert list(head.classes_) == CLASSES[k]
                self.heads[k] = head

    def predict(self, rows):
        x = self.vec.transform([r["text"] for r in rows])
        return {k:h.predict_proba(x) for k,h in self.heads.items()}

    def save(self,path):
        # Store only numeric weights and token features. Never unpickle model files.
        names = self.vec.get_feature_names_out()
        payload = dict(features=np.asarray(names,dtype=str), idf=self.vec.idf_)
        for k,h in self.heads.items():
            payload[k+"_coef"] = h.coef_
            payload[k+"_bias"] = h.intercept_
        np.savez_compressed(path,**payload)


def objective(out, rows):
    loss = 0
    idx = {}
    for k, logits in out.items():
        y = torch.tensor([CLASSES[k].index(r[k]) if r[k] else -100 for r in rows],device=DEVICE)
        idx[k] = y
        if any(r[k] for r in rows):
            loss = loss + LOSS[k]*F.cross_entropy(logits,y,label_smoothing=.025,ignore_index=-100)
    pairs = [(i,j) for i,a in enumerate(rows) for j,b in enumerate(rows) if i<j
             and (a["family"],a["language"],a["version"]) == (b["family"],b["language"],b["version"])
             and a["mood"] != b["mood"]]
    if pairs:
        a,b = [torch.tensor(p,device=DEVICE) for p in zip(*pairs)]
        y = idx["mood"]
        delta = out["mood"][a] - out["mood"][b]
        r = torch.arange(len(a),device=DEVICE)
        loss = loss + .22*F.softplus(1-delta[r,y[a]]+delta[r,y[b]]).mean()
    return loss


@torch.no_grad()
def predict(net, states):
    net.eval()
    parts = [net(*batch(states, range(i,min(i+16,len(states))))) for i in range(0,len(states),16)]
    return {k:torch.cat([p[k] for p in parts]).softmax(-1).cpu().numpy() for k in FIELDS}


def blend(a,b,w):
    return {k:w*a[k]+(1-w)*b[k] for k in FIELDS}


def decode(probs,k):
    return [CLASSES[k][i] for i in probs[k].argmax(1)]


def score(dev, probs):
    scores = {}
    for k in FIELDS:
        pairs = [(r[k],p) for r,p in zip(dev,decode(probs,k),strict=True) if r[k]]
        y,p = zip(*pairs)
        scores[k] = float(f1_score(y,p,labels=CLASSES[k],average="macro",zero_division=0))
    return sum(scores[k]*LOSS[k] for k in FIELDS)/sum(LOSS.values()), scores


def fit(train, dev, folder, out, epochs=6):
    assert all(r["split"] == "train" for r in train) and all(r["split"]=="dev" for r in dev)
    assert not {r["family"] for r in train} & {r["family"] for r in dev}
    out.mkdir(parents=True,exist_ok=True)
    print("Training",len(train),"development",len(dev),DEVICE,flush=True)
    char = Character(train)
    cp = char.predict(dev)
    char.save(out/"character.npz")
    print("Development character",score(dev,cp)[0],flush=True)
    tok, base, initial = setup(folder)
    net = Multi(initial.layers).to(DEVICE)
    del initial
    tr = cache(tok,base,train)
    dv = cache(tok,base,dev)
    del base
    print("Cached frozen layers",sum(p.numel() for p in net.parameters()),"trainable",flush=True)
    opt = torch.optim.AdamW([dict(params=net.layers.parameters(),lr=2.5e-5),
                             dict(params=[*net.norm.parameters(),*net.heads.parameters()],lr=7e-4)])
    history = []
    best = -1
    path = out/"multi.safetensors"
    for epoch in range(epochs):
        net.train()
        for ids in batches(train,epoch):
            opt.zero_grad(set_to_none=True)
            loss = objective(net(*batch(tr,ids)), [train[i] for i in ids])
            loss.backward()
            nn.utils.clip_grad_norm_(net.parameters(),1,error_if_nonfinite=True)
            opt.step()
        p = predict(net,dv)
        quality, heads = score(dev,p)
        history.append(dict(epoch=epoch+1,quality=quality,macro_f1=heads))
        print(epoch+1,round(quality,4),"mood",round(heads["mood"],4),flush=True)
        if quality > best:
            best = quality
            chosen = epoch+1
            save_file(net.state_dict(),str(path))
            reference = p
    net.load_state_dict(load_file(str(path)))
    p = predict(net,dv)
    for k in FIELDS:
        np.testing.assert_allclose(p[k],reference[k],atol=1e-5)
    candidates = [(score(dev,blend(p,cp,w))[0],w) for w in (0,.25,.5,.75,1)]
    quality,w = max(candidates)
    weights = [path,out/"character.npz"]
    meta = dict(encoder=REPO,revision=REV,seed=SEED,device=DEVICE,classes=CLASSES,loss=LOSS,
                train=data_hash(train),dev=data_hash(dev),history=history,chosen_epoch=chosen,
                neural_weight=w,candidates=candidates,dev_score=quality,
                sha256={f.name:digest(f) for f in weights})
    info = out/"run.json"
    info.write_text(json.dumps(meta,indent=2),encoding="utf8")
    with zipfile.ZipFile(out/"Mochi-Multitask.zip","w",zipfile.ZIP_DEFLATED) as z:
        for f in [info,*weights]:
            z.write(f,f.name)
    print("Selected epoch",chosen,"neural weight",w,"development score",quality,flush=True)


if __name__=="__main__":
    fit(read_csv("mochi-multitask/train.csv"),read_csv("mochi-multitask/dev.csv"),WEIGHTS,OUT)
