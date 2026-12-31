import csv
import gzip
import hashlib
import io
import json
import platform
import zipfile
from collections import Counter
from importlib.metadata import version
from encoder import REPO, REV, ARTIFACTS

import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from threadpoolctl import threadpool_limits

LABELS = ['cheerful','loving','low','neutral','tense']
VARIANTS = ['pilot','character','minilm','average']


def validate(rows):
    assert len(rows)==700
    assert len({r['text'].casefold() for r in rows})==700
    assert len({r['family'] for r in rows})==len({(r['family'],r['fold']) for r in rows})==161
    assert {r['fold'] for r in rows}==set(range(4))
    assert sum(r['status']=='reviewed' for r in rows)==52
    assert all(r['mood'] in LABELS for r in rows)
    assert all(r['status']=='new draft' for r in rows[370:])
    assert all(r['status']!='new draft' for r in rows[:370])
    print('Examples by language',dict(Counter(r['language'] for r in rows)))
    print('Rows by source',dict(Counter(r['status'] for r in rows)))


def fit(rows, indices, variant, vectors):
    old = variant=='pilot'
    labels = [rows[i]['draft' if old else 'mood'] for i in indices]
    vec = None
    if variant=='minilm':
        features = vectors[indices]
    else:
        vec = TfidfVectorizer(analyzer='char',ngram_range=(2,5),sublinear_tf=True)
        features = vec.fit_transform([rows[i]['original' if old else 'text'] for i in indices])
    classifier = LogisticRegression(C=10,max_iter=800,class_weight='balanced',random_state=374)
    classifier.fit(features,labels)
    assert list(classifier.classes_)==LABELS
    return vec,classifier


def compare(rows, vectors):
    scores = {name:np.full((len(rows),5),np.nan) for name in VARIANTS}
    with threadpool_limits(limits=1):
        for fold in range(4):
            train = [i for i,r in enumerate(rows) if r['fold']!=fold]
            test = [i for i,r in enumerate(rows) if r['fold']==fold]
            assert not {rows[i]['family'] for i in test}.intersection(rows[i]['family'] for i in train)
            for name in VARIANTS[:3]:
                ids = [i for i in train if i<370] if name=='pilot' else train
                vec,head = fit(rows,ids,name,vectors)
                features = vectors[test] if vec is None else vec.transform([rows[i]['text'] for i in test])
                scores[name][test] = head.predict_proba(features)
            print('Finished fold',fold+1,flush=True)
        scores['average'] = (scores['character']+scores['minilm'])/2
        models = {name:fit(rows,list(range(len(rows))),name,vectors) for name in ('character','minilm')}
    assert all(np.isfinite(p).all() and np.allclose(p.sum(axis=1),1) for p in scores.values())
    return scores,models


def measure(rows, indices, probabilities):
    actual = [rows[i]['mood'] for i in indices]
    predicted = [LABELS[i] for i in probabilities[indices].argmax(axis=1)]
    count = lambda fn:sum(fn(a,p) for a,p in zip(actual,predicted))
    return dict(n=len(actual),correct=count(lambda a,p:a==p),
                macro_f1=round(f1_score(actual,predicted,labels=LABELS,average='macro',zero_division=0),4),
                conflicts=actual.count('tense'), caught=count(lambda a,p:a==p=='tense'),
                false_tension=count(lambda a,p:a!='tense' and p=='tense'),
                festive_during_conflict=count(lambda a,p:a=='tense' and p in ('loving','cheerful')))


def summarize(rows, scores):
    scopes = {'all':list(range(len(rows))), 'prior_370':list(range(370)),
              'reviewed_52':[i for i,r in enumerate(rows) if r['status']=='reviewed'],
              'draft_330':list(range(370,len(rows)))}
    for lang in sorted({r['language'] for r in rows}):
        scopes[lang] = [i for i,r in enumerate(rows) if r['language']==lang]
        if lang in ('Hindi','Hinglish'):
            scopes[lang+'_reviewed']=[i for i in scopes[lang] if rows[i]['status']=='reviewed']
    results={scope:{name:measure(rows,indices,probs) for name,probs in scores.items()}
             for scope,indices in scopes.items()}
    print('Correct top mood guesses on fixed development folds')
    print(f"{'Set':<19} {'Size':>5} "+' '.join(f'{name:>10}' for name in VARIANTS))
    for scope,result in results.items():
        print(f"{scope:<19} {len(scopes[scope]):>5} "+' '.join(f"{r['correct']:>10}" for r in result.values()))
    print('52 reviewed cases · 20 conflicts and 32 non-conflicts')
    for name,m in results['reviewed_52'].items():
        print(name,'caught',m['caught'],'false tension',m['false_tension'],
              'loving or cheerful during conflict',m['festive_during_conflict'])
    return results


def pack_model(pair):
    vec,head=pair
    weights=dict(classes=LABELS,coefficients=head.coef_.tolist(),intercept=head.intercept_.tolist(),
                 research_only=True)
    if vec is not None:
        weights.update(features=vec.get_feature_names_out().tolist(),idf=vec.idf_.tolist())
    else:
        weights.update(repo=REPO,revision=REV,artifacts=ARTIFACTS,pooling='mean then L2',max_length=128)
    return gzip.compress(json.dumps(weights,ensure_ascii=False).encode(),mtime=0)


def export(rows, models, results, scores, destination):
    output=io.StringIO()
    fields=list(rows[0])+VARIANTS
    writer=csv.DictWriter(output,fieldnames=fields)
    writer.writeheader()
    for i,r in enumerate(rows):
        writer.writerow(dict(r,**{k:LABELS[v[i].argmax()] for k,v in scores.items()}))
    meta=dict(results=results,python=platform.python_version(),
              packages={p:version(p) for p in ['numpy','scikit-learn','onnxruntime','tokenizers']},
              purpose='Research only. Raw mood scores. No confidence cutoff or app testing.',
              average='Equal mean of character and MiniLM probabilities. Both classifiers required.')
    files={'metrics.json':json.dumps(meta,indent=2).encode(),
           'predictions.csv':output.getvalue().encode('utf-8-sig'),
           'character.json.gz':pack_model(models['character']),
           'minilm-head.json.gz':pack_model(models['minilm'])}
    files['sha256.json']=json.dumps({k:hashlib.sha256(v).hexdigest() for k,v in files.items()},indent=2).encode()
    with zipfile.ZipFile(destination,'w',zipfile.ZIP_DEFLATED) as z:
        for name,blob in files.items():
            z.writestr(name,blob)
    with zipfile.ZipFile(destination) as z:
        assert z.testzip() is None
    print('Saved',destination.resolve())
