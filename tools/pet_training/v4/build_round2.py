"""Build a fixed-split experiment without editing the original pilot or its review."""
import csv
from collections import Counter
import hashlib
import json
from pathlib import Path
import gzip
import base64
import unicodedata

here = Path(__file__).resolve().parent
root = here.parents[2]
share = root / 'share/Mochi-V4'
prior = root / 'reports/mochi-v4-colab-pilot'
out = root / 'reports/mochi-v4-round2'
out.mkdir(exist_ok=True)
languages = dict(en='English', ta='Tamil', tx='Tanglish', hi='Hindi', hx='Hinglish',
                 mixed='Mixed', emoji='Emoji')


def csv_rows(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        return list(csv.DictReader(f))


def normalize(text):
    return ' '.join(unicodedata.normalize('NFC', text).casefold().split())


def build():
    nb = json.loads((share/'Mochi_Emotion_V4_Colab_Pilot.ipynb').read_text(encoding='utf8'))
    # Only parse embedded examples, never run an input notebook.
    source = next(''.join(c['source']) for c in nb['cells'] if ''.join(c['source']).startswith('rows = '))
    pilot = json.loads(source.split('=', 1)[1])
    folds = json.loads((prior/'verification.json').read_text(encoding='utf8'))['colab_folds']
    original = csv_rows(prior/'review-hindi-hinglish.csv')
    reviewed = csv_rows(share/'Mochi-V4-review.csv')
    assert len(original) == len(reviewed) == 52 and len(pilot) == 370
    key = lambda r: (r['id'], r['language'], r['fictional_chat'])
    assert Counter(map(key, original)) == Counter(map(key, reviewed))
    decisions = {r['fictional_chat']: r for r in reviewed}
    assert len(decisions) == 52
    by_family = {}
    for family, label, lang, text in pilot:
        if lang not in ('hi','hx'):
            continue
        r = decisions[text]
        assert r['language'] == languages[lang]
        assert r['distress_target'] in ('partner','none','external','unclear')
        assert r['allowed_pet_reaction'] in ('stay still','gentle nuzzle','quiet company','show hearts','happy hop','unsure')
        assert by_family.setdefault(family,r['mood']) == r['mood']
    assert len(by_family) == 26
    edits = {
        'v3.team': ('एक साथी','एक सहकर्मी'),
        'v3.transit': ('चालक','ड्राइवर'),
        'v3.denial': ('हमारे बीच सब ठीक है','हमारे बीच सब ठीक है न?'),
        'v3.unwell': ('थोड़ा आराम किया','आराम किया क्या?'),
        'v3.sports': ('उस फ़ैसले','उस पेनल्टी के फ़ैसले'),
    }
    rows = []
    for family, label, lang, text in pilot:
        r = decisions.get(text,{})
        mood = by_family.get(family,label)
        status = 'reviewed' if r else ('inferred' if mood!=label else 'prior')
        edited = text
        if lang=='hi' and family in edits:
            before,after = edits[family]
            assert before in text
            edited = text.replace(before,after)
        rows.append(dict(family=family, fold=folds[family], language=languages[lang],
                         text=edited, original=text, mood=mood, draft=label, status=status,
                         review_id=r.get('id',''),target=r.get('distress_target',''),
                         reaction=r.get('allowed_pet_reaction','')))
    groups = {}
    for line in (here/'contrasts.psv').read_text(encoding='utf8').splitlines():
        group,label,order,third,*texts = line.split('|')
        family = 'contrast.'+group
        fold = groups.setdefault(family,len(groups)%4)
        assert len(texts)==3 and order.startswith('a') and set(order)=={'a','b'}
        for lang,dialogue in zip(('hi','hx',third),texts):
            turns=dialogue.split('/')
            assert len(turns)==len(order) and all(t.strip() for t in turns)
            text=' '.join(a+': '+unicodedata.normalize('NFC',t.strip()) for a,t in zip(order,turns))
            rows.append(dict(family=family,fold=fold,language=languages[lang],text=text,original=text,
                             draft=label,mood=label,status='new draft',review_id='',target='',reaction=''))
    assert len(rows)==700 and len(groups)==55
    assert len({normalize(r['text']) for r in rows})==len(rows)
    assert Counter(r['status'] for r in rows)=={'prior':312,'reviewed':52,'inferred':6,'new draft':330}
    for group in groups:
        assert sorted(Counter(r['mood'] for r in rows if r['family']==group).values()) == [3,3]
    with (out/'dataset.csv').open('w',encoding='utf-8-sig',newline='') as dest:
        writer=csv.DictWriter(dest,fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    print(Counter(r['language'] for r in rows), Counter(r['status'] for r in rows))
    return rows


def notebook(rows):
    import nbformat as nb
    md,code = nb.v4.new_markdown_cell,nb.v4.new_code_cell
    enc = (here/'encoder.py').read_text(encoding='utf8')
    calc = (here/'round2.py').read_text(encoding='utf8').replace('from encoder import REPO, REV, ARTIFACTS','')
    payload = json.dumps(rows,separators=(',',':'),ensure_ascii=False).encode()
    text = base64.b64encode(gzip.compress(payload,mtime=0)).decode()
    cells=[
        md("""# Mochi V4 · Round 2
## Goal
Compare four ways to estimate mood from the same 700 fictional windows. Use **Run all** on CPU with internet for the public model download. No Drive mount, GPU or user chats are needed. The final cell offers a ZIP of predictions and research weights.

## Setup
The notebook uses preinstalled NumPy and scikit-learn. It installs ONNX Runtime and Tokenizers only if missing. The frozen [multilingual MiniLM model](https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2/tree/e8f8c211226b894fcb81acc59f3b34ba3efd5f42) and tokenizer total about 127 MB. Files are verified before inference."""),
        code("""import importlib.util, subprocess, sys, gzip, json, hashlib, base64
missing=[pin for name,pin in [('onnxruntime','onnxruntime==1.23.2'),('tokenizers','tokenizers==0.22.2')]
         if importlib.util.find_spec(name) is None]
if missing:
    subprocess.check_call([sys.executable,'-m','pip','install','-q',*missing])
print('Ready for local inference in this runtime.')"""),
        md("""## Steps
### 1. Load the fixed groups
Embedded sources include the 370-row pilot, the 52 submitted mood and reaction choices, and 330 fictional drafts from contrasts.psv. Free-text reviewer notes are excluded. Six linked translations inherit mood corrections, marked inferred. The original 106 families keep their Colab folds. Each new contrast pair and its translations share one of 55 new family IDs."""),
        code(f"""packed = '{text}'
payload = gzip.decompress(base64.b64decode(packed))
assert hashlib.sha256(payload).hexdigest() == '{hashlib.sha256(payload).hexdigest()}'
rows = json.loads(payload)"""),
        code(calc[:calc.index('def fit')].strip()+'\n\nvalidate(rows)'),
        md("""### 2. Encode each example
The network request fetches public artifacts only. Model inputs stay within this runtime. Mean pooling and length normalization produce 384 numbers per window. No training changes the encoder. The quantized graph targets ARM and runs here on CPU."""),
        code(enc.strip()),
        code("vectors = embeddings([row['text'] for row in rows], Path('weights'))\nprint(vectors.shape)"),
        md("""### 3. Fit on three folds and evaluate on the fourth
The pilot uses its original training labels and wording. The new character model uses the updated corpus. MiniLM uses a logistic classifier on fixed embeddings. Average combines the two new probability vectors equally. All four see the same evaluation inputs. Only the mood is trained. The reviewer’s chosen reactions and distress targets are kept for separate app checks."""),
        code(calc[calc.index('def fit'):calc.index('def measure')].strip()+'\n\nscores, models = compare(rows, vectors)'),
        md("""## Checks
Compare counts on the 52 reviewed examples first. False tension counts non-conflict windows labeled tense. The larger dataset contains unreviewed examples. Scores describe these development folds and do not establish real-world accuracy."""),
        code(calc[calc.index('def measure'):calc.index('def pack_model')].strip()+'\n\nresults = summarize(rows, scores)'),
        md("""## Next Steps
Inspect disagreements before changing the Android app. The ZIP contains the two classifiers, metrics and a CSV with fold assignments. The MiniLM classifier needs the exact encoder and tokenizer identified in its metadata. The research weights have no calibrated speech or animation thresholds. Rerunning replaces the Round 2 ZIP."""),
        code(calc[calc.index('def pack_model'):].strip()),
        code("""destination = Path('Mochi-V4-Round2.zip')
export(rows, models, results, scores, destination)
try:
    from google.colab import files
except ImportError:
    pass
else:
    files.download(str(destination))""")]
    for i,cell in enumerate(cells):
        cell.id=f'round2-{i}'
        if cell.cell_type=='code':
            compile(cell.source,cell.id,'exec')
    cells[3].metadata['collapsed']=True
    doc=nb.v4.new_notebook(cells=cells,metadata=dict(kernelspec=dict(name='python3',display_name='Python 3',language='python')))
    nb.validate(doc)
    nb.write(doc,share/'Mochi_V4_Round2_Colab.ipynb')


if __name__=='__main__':
    notebook(build())
