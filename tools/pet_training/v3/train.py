"""Train the isolated V3 candidate. No chats, evaluation files, downloads or notebook execution."""
import ast, gzip, hashlib, json, sys, unicodedata
from pathlib import Path
from collections import Counter
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score
from sklearn.model_selection import StratifiedGroupKFold
from sklearn.pipeline import make_pipeline

def training_rows(nb, more):
    source = ''.join(json.loads(nb.read_text(encoding='utf8'))['cells'][1]['source'])
    text = {n.targets[0].id:ast.literal_eval(n.value) for n in ast.parse(source).body
            if isinstance(n,ast.Assign) and n.targets[0].id in ('seed','extra')}
    for kind, lines in list(text.items()) + [('v3',more.read_text(encoding='utf8'))]:
        for line in lines.strip().splitlines():
            label,group,*fields=line.split('|')
            if kind=='seed':
                order,turns='ab',[fields[i:i+2] for i in range(0,6,2)]
            else:
                order=fields.pop(0) if kind=='extra' else 'abab'
                turns=[s.split('/') for s in fields]
            assert len(turns)==3 and set(order)==set('ab')
            for turn in turns:
                assert len(turn)==len(order) and all(t.strip() for t in turn)
                yield (kind+'.'+group,label,' '.join(sp+': '+unicodedata.normalize('NFC',s.strip()) for sp,s in zip(order,turn)))

def fit(rows):
    return make_pipeline(TfidfVectorizer(analyzer='char',ngram_range=(2,5),sublinear_tf=True),
        LogisticRegression(C=10,max_iter=800,class_weight='balanced')).fit([x[2] for x in rows],[x[1] for x in rows])

def main(nb, out):
    out.mkdir(parents=True,exist_ok=True)
    rows=list(training_rows(nb,Path(__file__).with_name('extra.psv')))
    groups,y,x=zip(*rows)
    assert len(set(t.casefold() for t in x))==len(rows)==3*len(set(groups))
    preds=['']*len(rows)
    confidence=[0.0]*len(rows)
    for tr,ev in StratifiedGroupKFold(4,shuffle=True,random_state=374).split(x,y,groups):
        assert not {groups[i] for i in tr}.intersection(groups[i] for i in ev)
        fold=fit([rows[i] for i in tr])
        for i,prob in zip(ev,fold.predict_proba([x[i] for i in ev])):
            preds[i]=str(fold.classes_[prob.argmax()])
            confidence[i]=float(max(prob))
    # Decide when to abstain using only out-of-fold predictions. This is a training heuristic,
    # not a promise of precision on new conversations. Fail closed with too few examples.
    cutoffs={}
    for label in sorted(set(y)-{'neutral'}):
        target=0.95 if label=='tense' else 0.90
        cutoffs[label]=1.0
        for step in range(35,100):
            accepted=[i for i,p in enumerate(preds) if p==label and confidence[i]>=step/100]
            if len(accepted)>=15 and sum(y[i]==label for i in accepted)/len(accepted)>=target:
                cutoffs[label]=step/100
                break
    vec,clf=fit(rows)
    weights=dict(expression_thresholds=cutoffs,classes=clf.classes_.tolist(),features=vec.get_feature_names_out().tolist(),
        idf=vec.idf_.tolist(),coefficients=clf.coef_.tolist(),intercept=clf.intercept_.tolist())
    blob=gzip.compress(json.dumps(weights,ensure_ascii=False,separators=(',',':')).encode(),mtime=0)
    (out/'emotion-v3.bin').write_bytes(blob)
    meta=dict(expression_thresholds=cutoffs,labels=Counter(y),n=len(y),families=len(set(groups)),grouped_cv_macro_f1=f1_score(y,preds,average='macro'),
        grouped_cv_correct=sum(a==b for a,b in zip(preds,y)),sha256=hashlib.sha256(blob).hexdigest())
    (out/'training.json').write_text(json.dumps(meta,indent=2))
    print(meta)

if __name__=='__main__':
    main(*map(Path,sys.argv[1:]))
