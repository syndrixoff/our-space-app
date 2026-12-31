"""CPU research comparison. Only fictional training examples enter fit()."""
import csv
import gzip
import hashlib
import io
import json
import platform
from collections import Counter
from pathlib import Path
import zipfile

import numpy as np
import sklearn
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from threadpoolctl import threadpool_limits

LABELS = ['cheerful', 'loving', 'low', 'neutral', 'tense']
SEED = 374
# Only movement is gated. No changes to the predicted mood or spoken alerts.
POLICY = dict(min_positive=0.50, max_tense=0.18, min_margin=0.18)


def validate(rows):
    assert len(rows) == 1000 and len({r['text'].casefold() for r in rows}) == len(rows)
    assert all(r['mood'] in LABELS and r['text'].strip() for r in rows)
    assert len({r['family'] for r in rows}) == 173
    assert len({(r['family'], r['fold']) for r in rows}) == 173
    assert {r['fold'] for r in rows} == set(range(4))
    assert all(r['family'].startswith('r3.') == (i >= 700) for i,r in enumerate(rows))
    assert sum(r['status']=='reviewed' for r in rows)==52
    print('Language counts', dict(Counter(r['language'] for r in rows)))
    print('Origins', dict(Counter(r['status'] for r in rows)))


def train(train_rows):
    # Character features stay compatible with the existing local prediction math.
    vec = TfidfVectorizer(analyzer='char', ngram_range=(2,5), sublinear_tf=True)
    matrix = vec.fit_transform([r['text'] for r in train_rows])
    head = LogisticRegression(C=10, max_iter=800, class_weight='balanced', random_state=SEED)
    head.fit(matrix, [r['mood'] for r in train_rows])
    assert list(head.classes_) == LABELS
    return vec, head


def run(rows):
    scores = {k: np.full((len(rows),5), np.nan) for k in ['round2','round3']}
    with threadpool_limits(limits=1):
        for fold in range(4):
            test = [i for i,r in enumerate(rows) if r['fold']==fold]
            seen = {rows[i]['family'] for i in test}
            for name,limit in [('round2',700), ('round3',1000)]:
                subset = [r for r in rows[:limit] if r['fold']!=fold]
                assert not seen.intersection(r['family'] for r in subset)
                vec,head = train(subset)
                scores[name][test] = head.predict_proba(vec.transform([rows[i]['text'] for i in test]))
            print('Completed fold',fold+1,flush=True)
        candidate = train(rows)
    assert all(np.isfinite(p).all() and np.allclose(p.sum(axis=1),1) for p in scores.values())
    return candidate,scores


def decisions(probs):
    labels = np.array(LABELS)[probs.argmax(axis=1)]
    positive = np.isin(labels, ['cheerful','loving'])
    peaks = np.sort(probs,axis=1)
    allowed = (positive & (peaks[:,-1] >= POLICY['min_positive']) &
               (peaks[:,-1]-peaks[:,-2] >= POLICY['min_margin']) &
               (probs[:,LABELS.index('tense')] <= POLICY['max_tense']))
    return labels,positive,allowed


def evaluate(rows, probs):
    gold = np.array([r['mood'] for r in rows])
    tense = gold=='tense'
    nonconflict = np.array([not r.get('conflict',r['mood']=='tense') for r in rows])
    warm = np.isin(gold, ['cheerful','loving'])
    labels,positive,allowed = decisions(probs)
    count = lambda condition: int(condition.sum())
    return dict(n=len(rows),correct=count(labels==gold),
                macro_f1=round(f1_score(gold,labels,labels=LABELS,average='macro',zero_division=0),4),
                conflicts=count(tense),caught=count(tense & (labels=='tense')),
                nonconflict=count(nonconflict),false_tense=count(nonconflict & (labels=='tense')),
                positive_cases=count(warm),positive_detected=count(warm & positive),
                positive_allowed=count(warm & allowed),positive_in_conflict=count(tense & positive),
                allowed_in_conflict=count(tense & allowed),allowed_outside_positive=count(~warm & allowed))


def summarize(rows, scores):
    subsets = {'all':list(range(len(rows))), 'round2_rows':list(range(700)),
               'reviewed':[i for i,r in enumerate(rows) if r['status']=='reviewed'],
               'new_drafts':list(range(700,len(rows)))}
    for language in sorted({r['language'] for r in rows}):
        subsets[language]=[i for i,r in enumerate(rows) if r['language']==language]
    results = {}
    print('Correct mood guesses on grouped development folds')
    print(f"{'Set':<16} {'Rows':>6} {'Round 2':>9} {'Round 3':>9}")
    for group,ids in subsets.items():
        results[group]={name:evaluate([rows[i] for i in ids],p[ids]) for name,p in scores.items()}
        print(f"{group:<16} {len(ids):>6} "+' '.join(f"{m['correct']:>9}" for m in results[group].values()))
    for name,m in results['all'].items():
        print(name, 'positive during conflict',m['positive_in_conflict'],'after filtering',m['allowed_in_conflict'],
              'positive on warm chats',m['positive_detected'],'after filtering',m['positive_allowed'])
    return results


def expression_thresholds(rows, probs):
    # For a separate Kotlin trial, select thresholds from development folds only.
    # Candidate label counts here are correlated across translations.
    truth=np.array([r['mood'] for r in rows])
    guesses=np.array(LABELS)[probs.argmax(axis=1)]
    thresholds={}
    for label in ('cheerful','loving','low','tense'):
        thresholds[label]=1.0
        for step in range(30,100):
            chosen=(guesses==label) & (probs.max(axis=1)>=step/100)
            if chosen.sum()<20:
                break
            if label in ('cheerful','loving') and np.any(chosen & (truth=='tense')):
                continue
            if (truth[chosen]==label).mean()>=(0.95 if label=='tense' else 0.90):
                thresholds[label]=step/100
                break
    return thresholds


def model_bytes(candidate, thresholds=None):
    vec,head = candidate
    data = dict(classes=LABELS, features=vec.get_feature_names_out().tolist(),
                idf=vec.idf_.tolist(), intercept=head.intercept_.tolist(),
                coefficients=head.coef_.tolist(), research_only=True)
    if thresholds is not None:
        data['expression_thresholds']=thresholds
    return gzip.compress(json.dumps(data,ensure_ascii=False,separators=(',',':')).encode(),mtime=0)


def export(path, rows, scores, results, candidate):
    records=[r.copy() for r in rows]
    for name,probs in scores.items():
        labels,_,allowed = decisions(probs)
        for r,label,yes in zip(records,labels,allowed):
            r[name]=label
            r[name+'_positive_allowed']=int(yes)
    table=io.StringIO()
    writer=csv.DictWriter(table,fieldnames=list(records[0]))
    writer.writeheader()
    writer.writerows(records)
    cuts=expression_thresholds(rows,scores['round3'])
    print('Trial Kotlin thresholds',cuts)
    report=dict(results=results,policy=POLICY,expression_thresholds=cuts,python=platform.python_version(),
                sklearn=sklearn.__version__,numpy=np.__version__,seed=SEED,
                scope='Four grouped development folds. Movement is simulated separately from mood.')
    files={'metrics.json':json.dumps(report,indent=2).encode(),
           'predictions.csv':table.getvalue().encode('utf-8-sig'),
           'round3-research.json.gz':model_bytes(candidate,cuts)}
    files['sha256.json']=json.dumps({k:hashlib.sha256(v).hexdigest() for k,v in files.items()},indent=2).encode()
    with zipfile.ZipFile(path,'w',zipfile.ZIP_DEFLATED) as z:
        for name,blob in files.items():
            z.writestr(name,blob)
    with zipfile.ZipFile(path) as z:
        assert z.testzip() is None
    print('Saved',path.resolve())
