"""Adapters for auxiliary tasks only. Never infer threats from sentiment or abuse."""
from fetch import ROOT, DATA, sha, OUT
import csv
import hashlib
import io
import json
import re
import unicodedata
import zipfile
from collections import Counter
from pathlib import Path

GO="admiration amusement anger annoyance approval caring confusion curiosity desire disappointment disapproval disgust embarrassment excitement fear gratitude grief joy love nervousness optimism pride realization relief remorse sadness surprise neutral".split()
XED="anger anticipation disgust fear joy sadness surprise trust".split()
BRIGHT="anger disgust fear joy sadness surprise".split()
SOCIAL="love happiness sadness hate anger fun surprise worry".split()
HINEMO="anger joy sadness disgust".split()
TAMIL="Positive Negative Mixed_feelings unknown_state".split()
SPLITS=("train","dev","test")
ULI=["gendered_abuse","directed_context","aggressive_language"]
TASKS={"go":GO,"xed":XED,"brighter_eng":[s for s in BRIGHT if s!="disgust"],"brighter_hin":BRIGHT,
       "hinemo":HINEMO,"tamil_sentiment":TAMIL,"tamil_offensive":["offensive"],
       "uli_en":ULI,"uli_ta":ULI,"uli_hi":ULI,"social":SOCIAL,"civil":["threat"]}
MULTI={"go","xed","brighter_eng","brighter_hin","uli_en","uli_ta","uli_hi","civil","tamil_offensive"}

def normalize(s):
    v=unicodedata.normalize("NFC",s).casefold()
    v=re.sub(r"https?://\S+|www\.\S+|[\w.+-]+@[\w.-]+\.\w+|(?<!\w)@\w+|\b\d{6,}\b", " ",v)
    return " ".join(v.split())

def key(s):
    return hashlib.sha256(s.encode()).digest()[:16]

def split(s):
    p=int.from_bytes(key(s)[:4],"big")%10
    return "test" if p==9 else "dev" if p==8 else "train"

def mochi():
    blocked=set()
    for name in ["mochi-multitask/dev","mochi-multitask/test","mochi-multitask/predictions"]:
        with (ROOT/"reports"/(name+".csv")).open(encoding="utf-8-sig",newline="") as f:
            for r in csv.DictReader(f):
                turns = re.split(r"(?:^| )[ab]: ",r["text"])[1:]
                blocked.update(key(normalize(v)) for v in [*turns," ".join(turns),r["text"]])
    return blocked

def examples(task):
    if task=="go":
        for sp in SPLITS:
            path=ROOT/"build/mochi-goemotions-reference"/(sp+".tsv")
            audit=json.loads((ROOT/'reports/mochi-external-audit/counts.json').read_text())
            assert sha(path)==audit["goemotions_sha256"][sp]
            for line in path.read_text(encoding="utf8").splitlines():
                t,ids,_=line.split("\t")
                yield sp,t,tuple(int(i in ids.split(",")) for i in map(str,range(len(GO))))
    elif task=="xed":
        for line in (DATA/"xed.tsv").read_text(encoding="utf-8-sig").splitlines():
            t,ids=line.rsplit("\t",1)
            ids={int(i) for i in ids.split(",")}
            if ids and ids<=set(range(1,9)):
                yield split(normalize(t)),t,tuple(int(i+1 in ids) for i in range(8))
    elif task.startswith("brighter"):
        import pyarrow.parquet as pq
        lang=task.split("_")[1]
        for sp in SPLITS:
            table=pq.read_table(DATA/f"{lang}_{sp}.parquet",use_threads=False)
            for r in table.to_pylist():
                yield sp,r["text"],tuple(r[l] if r[l] is not None else -1 for l in TASKS[task])
    elif task=="hinemo":
        for sp in SPLITS:
            suffix="val" if sp=="dev" else sp
            with (DATA/f"hinemo_{suffix}.csv").open(encoding="utf-8-sig",newline="") as f:
                for r in csv.DictReader(f):
                    if r["gpt_emotion"] in HINEMO:
                        yield sp,r["text"],tuple(int(r["gpt_emotion"]==k) for k in HINEMO)
    elif task.startswith("tamil"):
        with zipfile.ZipFile(DATA/"dravidian.zip") as z:
            for sp in SPLITS:
                lines=z.read(f"DravidianCodeMix/{task}_full_{sp}.csv").decode('utf-8-sig').splitlines()
                for line in lines:
                    sep=";" if task=="tamil_sentiment" and sp!="train" else "\t"
                    fields=line.rstrip().rstrip(sep).rsplit(sep,1)
                    if len(fields)!=2:
                        continue
                    t,lab=fields
                    lab=lab.strip()
                    if task=="tamil_sentiment" and lab in TAMIL:
                        yield sp,t,tuple(int(lab==k) for k in TAMIL)
                    elif task=="tamil_offensive" and (lab=="Not_offensive" or lab.startswith("Offensive_")):
                        yield sp,t,(int(lab!="Not_offensive"),)
    elif task.startswith("uli"):
        lang=task.split("_")[1]
        for sp in ("train","test"):
            annotations={}
            for i in range(3):
                with (DATA/f"{sp}_{lang}_l{i+1}.csv").open(encoding="utf-8-sig",newline="") as f:
                    reader=csv.reader(f)
                    size=len(next(reader))
                    for row in reader:
                        if len(row)!=size:
                            continue
                        t,uid,*votes=row
                        if not t or not t.strip():
                            continue
                        vs=[float(v) for v in votes if v not in ("","NL")]
                        scores=annotations.setdefault(t,[-1]*3)
                        if vs and 2*sum(vs)!=len(vs):
                            scores[i]=int(2*sum(vs)>len(vs))
            for t,y in annotations.items():
                if max(y)>=0:
                    yield ("dev" if sp=="train" and key(normalize(t))[0]<32 else sp),t,tuple(y)
    elif task=="social":
        path=Path.home()/"Downloads/Sentiment, Emotion analysis for mental health base.zip"
        with zipfile.ZipFile(path) as z:
            raw=z.read(next(n for n in z.namelist() if n.endswith(".csv")))
        assert hashlib.sha256(raw).hexdigest()==json.loads((ROOT/'reports/mochi-external-audit/counts.json').read_text())["social"]["sha256"]
        for _,t,label in csv.reader(io.StringIO(raw.decode("utf-8-sig"))):
            if label in SOCIAL:
                yield split(normalize(t)),t,tuple(int(label==k) for k in SOCIAL)
    else:
        raise ValueError(task)


def civil_source(sp):
    import pyarrow.parquet as pq
    prefix="validation" if sp=="dev" else sp
    paths=sorted(DATA.glob(prefix+"-*-of-*.parquet"))
    assert len(paths)==(2 if sp=="train" else 1)
    for path in paths:
        f=pq.ParquetFile(path)
        for batch in f.iter_batches(columns=["text","threat"],batch_size=4096,use_threads=False):
            for t,v in zip(*[a.to_pylist() for a in batch.columns]):
                if v is None:
                    continue
                if sp=="train" and v<.5:
                    # Keep all positives, a sample of hard negatives and an unbiased negative sample.
                    if key(t)[0] >= (32 if v>0 else 5):
                        continue
                yield t,(int(v>=.5),)


def prepare(task,block):
    groups={}
    skipped=Counter()
    for sp,t,y in examples(task):
        text=normalize(t)
        h=key(text)
        if len(text)<2 or h in block:
            skipped["empty_short_or_reserved"]+=1
            continue
        if h in groups:
            old=groups[h]
            if old and (old[0]!=sp or old[2]!=y):
                skipped["conflict_or_cross_split"]+=1
                groups[h]=None
            else:
                skipped["repeat"]+=1
        else:
            groups[h]=(sp,text,y)
    parts={s:[] for s in SPLITS}
    for r in groups.values():
        if r:
            sp,text,y=r
            parts[sp].append((text,y))
    return parts,skipped
