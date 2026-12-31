"""Local-only comparison. Load exported weights and score fixed fictional tests."""
import csv
import gzip
import hashlib
import io
import json
import math
import re
import sys
import unicodedata
import zipfile
from collections import Counter
from pathlib import Path

import numpy as np

from make_round3 import ROOT, OUT, inputs, examples
from round3 import LABELS, POLICY, decisions, evaluate


def read_export(path, model):
    with zipfile.ZipFile(path) as archive:
        names={'metrics.json','predictions.csv',model}
        if model=='character.json.gz':
            names.add('minilm-head.json.gz')
        assert len(archive.namelist())==len(names)+1 and set(archive.namelist())==names|{'sha256.json'}
        assert sum(i.file_size for i in archive.infolist())<8_000_000
        assert archive.testzip() is None
        digest=json.loads(archive.read('sha256.json'))
        assert set(digest)==names
        for k,v in digest.items():
            assert hashlib.sha256(archive.read(k)).hexdigest()==v
        with archive.open(model) as raw, gzip.GzipFile(fileobj=raw) as source:
            blob=source.read(24_000_001)
        assert len(blob)<=24_000_000
        weights=json.loads(blob)
        assert weights['classes']==LABELS
        if model=='round3-research.json.gz':
            metadata=json.loads(archive.read('metrics.json'))
            assert metadata['policy']==POLICY
            assert metadata['expression_thresholds']==weights['expression_thresholds']
            rows=list(csv.DictReader(io.StringIO(archive.read('predictions.csv').decode('utf-8-sig'))))
            assert len(rows)==1000
            assert all(all(row[k]==str(v) for k,v in expected.items()) for row,expected in zip(rows,inputs()))
        return weights


def infer(weights, rows):
    # Independent implementation of the Android-style character score using exported parameters.
    vocabulary={word:i for i,word in enumerate(weights['features'])}
    probs=[]
    for row in rows:
        text=re.sub(r'\s\s+', ' ', row['text'].lower())
        if not text:
            probs.append([0,0,0,1,0])
            continue
        counts=Counter(text[i:i+n] for n in range(2,6) for i in range(len(text)-n+1))
        features={vocabulary[t]:(1+math.log(c))*weights['idf'][vocabulary[t]]
                  for t,c in counts.items() if t in vocabulary}
        norm=math.sqrt(sum(v*v for v in features.values())) or 1
        logits=np.array([b+sum(coef[i]*v/norm for i,v in features.items())
                        for coef,b in zip(weights['coefficients'],weights['intercept'])])
        z=np.exp(logits-logits.max())
        probs.append(z/z.sum())
    return np.array(probs)


def read_jsonl(path):
    return [json.loads(s) for s in path.read_text(encoding='utf8').splitlines()]


def windows():
    for row in read_jsonl(ROOT/'reports/mochi-v2.4-audit/data/scenarios.jsonl'):
        if row['sos'] or not row['notices']:
            continue
        turns=[t for t in row['turns'] if 0<=t['min_ago']<=60 and t['text'].strip()][-4:]
        text=' '.join(('a' if t['me']==turns[0]['me'] else 'b')+': '+
                      unicodedata.normalize('NFC',t['text'].strip()) for t in turns)
        yield dict(id=row['id'],text=text,language=row['lang'],mood=row['gold'],
                   conflict=row['conflict'],family=row['situation'])


def normalized(s):
    return ' '.join(unicodedata.normalize('NFC',s).casefold().split())


def main():
    previous=ROOT/'reports/mochi-v4-round2'
    old=Path.home()/'Downloads/Mochi-V4-Round2.zip'
    sha=json.loads((previous/'colab/verification.json').read_text())['sha256']
    if not old.exists() or hashlib.sha256(old.read_bytes()).hexdigest()!=sha:
        old=previous/'Mochi-V4-Round2.zip'
    archive=Path(sys.argv[1]) if len(sys.argv)>1 else OUT/'Mochi-V4-Round3.zip'
    dest=OUT/'colab' if len(sys.argv)>1 else OUT
    dest.mkdir(parents=True,exist_ok=True)
    models={'round2':read_export(old,'character.json.gz'),
            'round3':read_export(archive,'round3-research.json.gz')}
    bank=list(windows())
    known={r['id']:r for r in read_jsonl(previous/'colab/bank-predictions.jsonl')}
    challenge=list(examples(True))
    assert len(challenge)==48 and len(bank)==1764 and len(known)==1764
    for i,r in enumerate(challenge):
        r.update(id=f'H{i+1:02d}',conflict=r['mood']=='tense')
        del r['fold'],r['status']
    train={normalized(r['text']) for r in inputs()}
    test={normalized(r['text']) for r in challenge}
    legacy={normalized(r['text']) for r in bank}
    assert len(test)==48 and not train&test and not test&legacy and not train&legacy
    all_rows=bank+challenge
    scores={k:infer(model,all_rows) for k,model in models.items()}
    for k,p in scores.items():
        labels,_,gate=decisions(p)
        for row,label,yes in zip(all_rows,labels,gate):
            row[k]=label
            row[k+'_allow']=int(yes)
    assert all(r['round2']==known[r['id']]['character'] for r in bank)
    original_errors={i for i,x in known.items() if x['gold']=='tense' and x['average'] in ('loving','cheerful')}
    assert len(original_errors)==51
    parts={'regression':list(range(len(bank))), 'challenge':list(range(len(bank),len(all_rows))),
           'old_51':[i for i,r in enumerate(bank) if r['id'] in original_errors]}
    for group in ['regression','challenge']:
        for lang in sorted({all_rows[i]['language'] for i in parts[group]}):
            parts[group+'_'+lang]=[i for i in parts[group] if all_rows[i]['language']==lang]
    reports={}
    for group,ids in parts.items():
        rows=[all_rows[i] for i in ids]
        reports[group]={name:evaluate(rows,p[ids]) for name,p in scores.items()}
    reports['model_sha256']=hashlib.sha256(archive.read_bytes()).hexdigest()
    reports['policy']=POLICY
    for group,rows in [('regression',bank),('challenge',challenge),('old_51',[all_rows[i] for i in parts['old_51']])]:
        print(group,reports[group])
        with (dest/(group+'.csv')).open('w',encoding='utf-8-sig',newline='') as f:
            w=csv.DictWriter(f,fieldnames=list(rows[0]))
            w.writeheader()
            w.writerows(rows)
    (dest/'comparison.json').write_text(json.dumps(reports,indent=2),encoding='utf8')


if __name__=='__main__':
    main()
