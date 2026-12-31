"""Build the standalone CPU pilot from the local fictional examples."""
from pathlib import Path
import json, sys, unicodedata
here = Path(__file__).resolve().parent
root = here.parents[2]
sys.path.insert(0, str(here.parent / "v3"))
from train import training_rows

old = list(training_rows(root/"share/Mochi-Training-v2/01_Mochi_Emotion.ipynb",here.parent/"v3/extra.psv"))
rows = [[group, label, ("en","ta","tx")[i%3], text] for i,(group,label,text) in enumerate(old)]
labels = {group:label for group,label,_ in old if group.startswith("v3.")}
for line in (here/"hindi_pilot.psv").read_text(encoding="utf8").splitlines():
    key, hi, hx = line.split("|")
    group = "v3."+key
    for lang, dialogue in (("hi",hi),("hx",hx)):
        turns = dialogue.split("/")
        assert len(turns)==4 and all(t.strip() for t in turns)
        text = " ".join(a+": "+unicodedata.normalize("NFC",t.strip()) for a,t in zip("abab",turns))
        rows.append([group,labels[group],lang,text])
assert len(old)==318 and len(labels)==26 and len(rows)==370
assert len(set((g,l) for g,_,l,_ in rows))==len(rows)
steps = [
("markdown", """# Mochi V4 · Hindi and Hinglish CPU pilot
Run all cells. Everything needed is embedded. No GPU, Drive connection or personal messages required.

The 318 previous examples and 52 new fictional Hindi and Hinglish drafts cover 106 families in total. Each new translation stays with its original family. This trial measures the raw classifier on small development folds. There is no independent language review yet. Keep the exported research weights outside the app.

The last cell creates **Mochi-V4-pilot.zip** with a scorecard, a review sheet, a model and checksums. Rerunning replaces that ZIP."""),
("code", """import csv, gzip, hashlib, io, json, platform, zipfile
from collections import Counter
from pathlib import Path
import sklearn
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, f1_score
from sklearn.model_selection import StratifiedGroupKFold
from sklearn.pipeline import make_pipeline
from threadpoolctl import threadpool_limits
print('Python', platform.python_version(), 'scikit-learn', sklearn.__version__)"""),
("code","rows = "+json.dumps(rows, ensure_ascii=False,indent=1)),
("code", """groups,y,language,x = map(list,zip(*rows))
langs = {'en':'English','ta':'Tamil','tx':'Tanglish','hi':'Hindi','hx':'Hinglish'}
assert Counter(language)=={'en':106,'ta':106,'tx':106,'hi':26,'hx':26}
assert len(set(groups))==106 and len({t.casefold() for t in x})==370
assert all(len({label for g,label,_,_ in rows if g==family})==1 for family in set(groups))
print('Fictional examples',len(x),'Families',len(set(groups)),Counter(language))

def fit(ids):
    return make_pipeline(TfidfVectorizer(analyzer='char',ngram_range=(2,5),sublinear_tf=True),
        LogisticRegression(C=10,max_iter=800,class_weight='balanced',random_state=374)).fit(
        [x[i] for i in ids],[y[i] for i in ids])

folds = [-1]*len(rows)
pred = {k:[None]*len(rows) for k in ['baseline','pilot']}
with threadpool_limits(limits=1):
    for fold,(tr,ev) in enumerate(StratifiedGroupKFold(4,shuffle=True,random_state=374).split(x,y,groups)):
        assert not set(groups[i] for i in tr).intersection(groups[i] for i in ev)
        for i in ev: folds[i]=fold
        for name in pred:
            ids = [i for i in tr if name=='pilot' or language[i] not in ('hi','hx')]
            model = fit(ids)
            for i,label in zip(ev,model.predict([x[i] for i in ev])): pred[name][i]=str(label)
        print('Finished fold',fold+1,'of 4')
    vec,clf = fit(range(len(x)))
assert -1 not in folds and all(all(p) for p in pred.values())"""),
("code", """def score(indices, guesses):
    a,b = [y[i] for i in indices],[guesses[i] for i in indices]
    return dict(n=len(a),correct=sum(u==v for u,v in zip(a,b)),accuracy=round(accuracy_score(a,b),4),
        macro_f1=round(f1_score(a,b,average='macro',zero_division=0),4),
        conflicts=a.count('tense'),caught=sum(u==v=='tense' for u,v in zip(a,b)),
        false_tension=sum(u!='tense' and v=='tense' for u,v in zip(a,b)))
scores={}
for code,lang in langs.items():
    ids=[i for i,l in enumerate(language) if l==code]
    scores[lang]={k:score(ids,p) for k,p in pred.items()}
    before,after=scores[lang].values()
    print(lang, 'baseline',before['correct'],'/',len(ids),'pilot',after['correct'],'/',len(ids),
          'pilot false tension',after['false_tension'])
print('Development results only. Review the Hindi and Hinglish labels before expanding training.')"""),
("code", """report=dict(scores=scores,examples=len(rows),families=len(set(groups)),seed=374,
            sklearn=sklearn.__version__,python=platform.python_version(),review_status='draft',
            evaluation='Four grouped development folds. Raw predictions only. No app gates or animation tests.')
review=io.StringIO()
w=csv.writer(review)
w.writerow(['family','fold','language','fictional_chat','draft_label','baseline','pilot','reviewed_label','notes'])
for i,(g,label,lang,text) in enumerate(rows):
    w.writerow([g,folds[i],langs[lang],text,label,pred['baseline'][i],pred['pilot'][i],'',''])
model=dict(research_only=True,classes=clf.classes_.tolist(),features=vec.get_feature_names_out().tolist(),
           idf=vec.idf_.tolist(),coefficients=clf.coef_.tolist(),intercept=clf.intercept_.tolist())
files={'metrics.json':json.dumps(report,indent=2).encode(),
       'review.csv':review.getvalue().encode('utf-8-sig'),
       'research-only.json.gz':gzip.compress(json.dumps(model,ensure_ascii=False).encode(),mtime=0)}
files['sha256.json']=json.dumps({k:hashlib.sha256(v).hexdigest() for k,v in files.items()},indent=2).encode()
out=Path('Mochi-V4-pilot.zip')
with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED) as z:
    for name,data in files.items(): z.writestr(name,data)
with zipfile.ZipFile(out) as z: assert z.testzip() is None
print('Ready',out.resolve())
try:
    from google.colab import files as colab_files
except ImportError:
    pass
else:
    colab_files.download(str(out))""")]
cells=[]
for i,(kind,src) in enumerate(steps):
    cell=dict(id=f"mochi-v4-{i}",cell_type=kind,source=src.splitlines(True),metadata={})
    if kind=="code":
        compile(src,f"cell{i}","exec")
        cell.update(execution_count=None,outputs=[])
    cells.append(cell)
dest=root/"share/Mochi-V4/Mochi_Emotion_V4_Colab_Pilot.ipynb"
dest.parent.mkdir(exist_ok=True,parents=True)
dest.write_text(json.dumps(dict(nbformat=4,nbformat_minor=5,cells=cells,
    metadata=dict(kernelspec=dict(display_name="Python 3",language="python",name="python3"))),
    ensure_ascii=False,indent=1),encoding="utf8")
print(dest)
