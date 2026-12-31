"""Replay exported research classifiers against the earlier fictional development bank."""
import gzip
import hashlib
import json
import math
import re
import sys
import unicodedata
import zipfile
from collections import Counter
from pathlib import Path

from build_round2 import out, root, normalize
from build_round2 import csv_rows
from encoder import embeddings, ARTIFACTS, REPO, REV
import numpy as np

bank = root / 'reports/mochi-v2.4-audit'
sys.path.insert(0, str(bank / 'scripts'))
from emotion_metrics import score, load

if len(sys.argv)==2:
    archive=Path(sys.argv[1])
    out=out/'colab'
    out.mkdir(exist_ok=True)
elif len(sys.argv)==1:
    archive=out/'Mochi-V4-Round2.zip'
else:
    raise SystemExit('Usage: check_round2.py [colab-zip]')
with zipfile.ZipFile(archive) as z:
    expected={'character.json.gz','minilm-head.json.gz','predictions.csv','metrics.json'}
    assert set(z.namelist())==expected|{'sha256.json'} and len(z.namelist())==5
    assert sum(x.file_size for x in z.infolist())<5_000_000
    assert z.testzip() is None
    manifest=json.loads(z.read('sha256.json'))
    assert set(manifest)==expected
    for name,sha in manifest.items():
        assert hashlib.sha256(z.read(name)).hexdigest()==sha
    def load_weights(name):
        with z.open(name) as raw, gzip.GzipFile(fileobj=raw) as stream:
            data=stream.read(16_000_001)
            assert len(data)<=16_000_000
            return json.loads(data)
    weights,head=map(load_weights,('character.json.gz','minilm-head.json.gz'))
    assert head['repo']==REPO and head['revision']==REV
    assert head['artifacts']==ARTIFACTS and head['classes']==weights['classes']
    (out/'predictions.csv').write_bytes(z.read('predictions.csv'))
    (out/'metrics.json').write_bytes(z.read('metrics.json'))
vocab={s:i for i,s in enumerate(weights['features'])}
records=csv_rows(out/'predictions.csv')
training={normalize(r[k]) for r in records for k in ('text','original')}


def character_logits(window):
    s=re.sub(r'\s\s+', ' ',window.lower())
    counts=Counter(s[i:i+n] for n in range(2,6) for i in range(len(s)-n+1))
    f={vocab[t]:(1+math.log(c))*weights['idf'][vocab[t]] for t,c in counts.items() if t in vocab}
    length=math.sqrt(sum(v*v for v in f.values())) or 1
    return [b+sum(row[i]*v/length for i,v in f.items()) for row,b in zip(weights['coefficients'],weights['intercept'])]


def probabilities(values):
    p=np.exp(values-values.max(axis=1,keepdims=True))
    return p/p.sum(axis=1,keepdims=True)


rows=[]
excluded=[]
for row in load(bank/'data/scenarios.jsonl'):
    if row['sos'] or not row['notices']:
        continue
    turns=[t for t in row['turns'] if 0<=t['min_ago']<=60 and t['text'].strip()][-4:]
    window=' '.join(('a' if t['me']==turns[0]['me'] else 'b')+': '+unicodedata.normalize('NFC',t['text'].strip()) for t in turns)
    if normalize(window) in training:
        excluded.append(row['id'])
        continue
    row['window']=window
    rows.append(row)
windows=list(dict.fromkeys(r['window'] for r in rows if r['window']))
index={s:i for i,s in enumerate(windows)}
vectors=embeddings(windows,root/'build/mochi-v4-run/weights')
char=probabilities(np.asarray([character_logits(t) for t in windows]))
mini=probabilities(vectors@np.asarray(head['coefficients']).T+head['intercept'])
variants={'character':char,'minilm':mini,'average':(char+mini)/2}
for name,p in variants.items():
    labels=[head['classes'][i] for i in p.argmax(axis=1)]
    for r in rows:
        r[name]=labels[index[r['window']]] if r['window'] else 'neutral'
report={'excluded_exact':excluded,'unique_nonempty':len(windows),'empty':sum(not r['window'] for r in rows)}
for lang in ['all']+sorted(set(r['lang'] for r in rows)):
    subset=[r for r in rows if lang=='all' or r['lang']==lang]
    report[lang]={name:{k:v for k,v in score(subset,name).items() if k in
        ('n','accuracy','macro_f1','harmful_rate','missed_conflict','false_tension')} for name in variants}
print(report['all'])
(out/'regression.json').write_text(json.dumps(report,indent=2),encoding='utf8')
if len(sys.argv)==2:
    with (out/'bank-predictions.jsonl').open('w',encoding='utf8') as stream:
        for r in rows:
            print(json.dumps({k:r[k] for k in ['id','lang','gold',*variants]}),file=stream)
