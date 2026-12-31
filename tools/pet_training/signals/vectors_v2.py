"""Cache embeddings for public and fictional examples only, never for live inputs."""
import hashlib
import sys
import csv
import re
import json
import numpy as np
from pathlib import Path
from fetch import DATA,ROOT
from sources import normalize
sys.path.insert(0,str(ROOT/"tools/pet_training/v4"))
from encoder import embeddings

HERE=Path(__file__).parent
OUT=ROOT/"reports/mochi-v2-signals"
WEIGHTS=ROOT/"build/mochi-v4-run/weights"
LANGS=["English","Hindi","Hinglish","Tamil","Tanglish"]


def vec(texts,cache_name=None):
    def calculate():
        unique=list(dict.fromkeys(texts))
        ids={t:i for i,t in enumerate(unique)}
        v=embeddings(unique,WEIGHTS,offline=True)
        return v[[ids[t] for t in texts]]
    if not cache_name:
        return calculate()
    p=DATA/(cache_name+".npz")
    digest=hashlib.sha256(json.dumps(texts).encode()).hexdigest()
    if p.exists():
        with np.load(p,allow_pickle=False) as f:
            if f["digest"].item()==digest:
                return f["x"]
    x=calculate()
    np.savez(p,x=x,digest=digest)
    return x


def lines(name):
    for row in (HERE/name).read_text(encoding="utf-8").splitlines():
        if row and not row.startswith("#"):
            yield row.split("|")


def lexical(text):
    from sklearn.feature_extraction.text import HashingVectorizer
    return HashingVectorizer(n_features=65536,analyzer="char_wb",ngram_range=(2,5)).transform(text)


def direct():
    rows=[]
    for i,(split,*parts) in enumerate(lines("direct.psv")):
        for lang,pair in zip(LANGS,parts,strict=True):
            pos,neg=pair.split("/")
            for text,y in [(pos,1),(neg,0)]:
                rows.append(dict(text=text,threat=y,split=split,language=lang,family=str(i)))
    assert len(set(normalize(r["text"]) for r in rows))==len(rows)
    return rows


def added():
    for topic,moods,*texts in lines("contextual.psv"):
        for lang,s in zip(LANGS,texts,strict=True):
            question,*answers=s.split("/")
            for mood,answer in zip(moods.split(),answers,strict=True):
                yield dict(text=f"a: {question} b: {answer}",language=lang,mood=mood,family=topic)


def read(name):
    with (ROOT/"reports/mochi-multitask"/(name+".csv")).open(encoding="utf-8-sig",newline="") as f:
        return list(csv.DictReader(f))


def messages(row):
    return re.split(r"(?:^| )[ab]: ",row['text'])[1:] or [""]


def chats():
    train=read("train")+list(added())
    dev=read("dev")
    test=read("predictions")
    assert not set(normalize(r["text"]) for r in train) & set(normalize(r["text"]) for r in dev+test)
    return train,dev,test


def chat_features(rows):
    return [" ".join(messages(r)) for r in rows]+[messages(r)[-1] for r in rows]


def indic(split="test"):
    rows=[]
    for r in map(json.loads,(DATA/f"indic-{split}.jsonl").read_text(encoding="utf8").splitlines()):
        if r["language"] in ("hi","ta","en"):
            lang={"en":"English","hi":"Hindi","ta":"Tamil"}[r["language"]]
            if r["style"]!="native":
                lang={"hi":"Hinglish","ta":"Tanglish"}[r["language"]]
            rows.append(dict(text=r["text"],language=lang,labels=r["labels"]))
    return rows


if __name__=="__main__":
    vec([r["text"] for r in direct()],"direct")
    rows=sum(chats(),[])
    vec(chat_features(rows),"chat2")
    vec([r["text"] for r in indic()],"indic2")
