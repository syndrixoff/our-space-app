"""Build a portable notebook. The new challenge and old audit stay outside it."""
import base64
import csv
import gzip
import hashlib
import json
import unicodedata
from pathlib import Path
import nbformat as nb

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
OUT = ROOT/'reports/mochi-v4-round3'
DIST = ROOT/'share/Mochi-V4/Mochi_V4_Round3_Colab.ipynb'


def examples(challenge=False):
    source = 'round3_challenge.psv' if challenge else 'round3_train.psv'
    languages = ['Hindi','Hinglish'] if challenge else ['English','Hindi','Hinglish','Tamil','Tanglish']
    groups = {}
    for line in (HERE/source).read_text(encoding='utf8').splitlines():
        family,label,order,*dialogs=line.split('|')
        assert len(dialogs)==len(languages) and len(order)==4 and set(order)==set('ab')
        group=('hold.' if challenge else 'r3.')+family
        fold=groups.setdefault(group,len(groups)%4)
        for lang,dialog in zip(languages,dialogs):
            turns=dialog.split('/')
            assert len(turns)==len(order) and all(t.strip() for t in turns)
            text=' '.join(s+': '+unicodedata.normalize('NFC',t.strip()) for s,t in zip(order,turns))
            yield dict(family=group,fold=-1 if challenge else fold,language=lang,text=text,mood=label,
                       status='challenge' if challenge else 'round3 draft')


def inputs():
    rows=[]
    with (ROOT/'reports/mochi-v4-round2/dataset.csv').open(encoding='utf-8-sig',newline='') as f:
        for r in csv.DictReader(f):
            rows.append(dict(family=r['family'],fold=int(r['fold']),language=r['language'],
                             text=r['text'],mood=r['mood'],status=r['status']))
    assert len(rows)==700
    rows.extend(examples())
    assert len(rows)==1000
    return rows


def generate():
    OUT.mkdir(parents=True,exist_ok=True)
    rows=inputs()
    with (OUT/'dataset.csv').open('w',newline='',encoding='utf-8-sig') as f:
        w=csv.DictWriter(f,fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)
    source=(HERE/'round3.py').read_text(encoding='utf8')
    payload=json.dumps(rows,ensure_ascii=False,separators=(',',':')).encode()
    blob=base64.b64encode(gzip.compress(payload,mtime=0)).decode()
    md,code=nb.v4.new_markdown_cell,nb.v4.new_code_cell
    cells=[
      md("""# Mochi V4 · Round 3
## Goal
Check whether extra context helps a lightweight mood classifier distinguish teasing, sarcastic praise, disagreement, apologies and repair. Run all cells on CPU. The last cell writes a research ZIP and starts its download in Colab.

## Setup
Use Python with scikit-learn, NumPy and threadpoolctl. No private chats, tokens, Drive connection, GPU or external model downloads are needed. A full rerun replaces the local Round 3 ZIP."""),
      code(source[:source.index('def train')].strip()+"\n\nprint('scikit-learn',sklearn.__version__,'NumPy',np.__version__)"),
      md("""## Steps
### 1. Verify the embedded fictional data
The first 700 rows are the previous development dataset. The next 300 are unreviewed four-turn examples in five languages and writing styles from round3_train.psv. Each new family has five situations and each situation has five versions. Keep all versions in the same validation fold. The separate Hindi and Hinglish challenge and older regression bank remain local."""),
      code(f"""import base64
encoded = '{blob}'
payload = gzip.decompress(base64.b64decode(encoded))
assert hashlib.sha256(payload).hexdigest() == '{hashlib.sha256(payload).hexdigest()}'
rows = json.loads(payload)
validate(rows)"""),
      md("""### 2. Compare fixed folds
Fit the same character classifier on the old and expanded training subsets. Score both on the same held-out families. The export fits all 1,000 rows after the fold comparison."""),
      code(source[source.index('def train'):source.index('def decisions')].strip()+"\n\ncandidate,scores = run(rows)"),
      md("""## Checks
The simulated filter allows hearts or a happy hop only when confidence in a positive label is at least 50%, its lead over second place is at least 18 percentage points and tension scores at most 18%. These are trial settings. A blocked movement leaves the mood prediction unchanged. Check how many genuinely positive moments are also suppressed."""),
      code(source[source.index('def decisions'):source.index('def expression_thresholds')].strip()+"\n\nresults = summarize(rows,scores)"),
      md("""## Next Steps
Inspect the development predictions and compare the exported weights on separate conversations. Only 52 original examples have submitted review labels. The animation filter is a simulation. The model export does not enable it on a phone. Keep the research file separate from the app."""),
      md("""### Separate Kotlin trial
The app can read one confidence threshold per mood. For that trial use the lowest threshold with 20 or more development predictions and at least 95% precision for tension or 90% for other labels. Also require zero positive guesses on tense examples among accepted positive predictions. If no cutoff qualifies, use 1.0. This experiment uses the same grouped development outputs to select the cutoffs, so only separate tests can assess them. The thresholds differ from the movement simulation above."""),
      code(source[source.index('def expression_thresholds'):].strip()),
      code("""destination=Path('Mochi-V4-Round3.zip')
export(destination,rows,scores,results,candidate)
try:
    from google.colab import files
except ImportError:
    pass
else:
    files.download(str(destination))""")]
    for i,cell in enumerate(cells):
        cell.id=f'round3-{i}'
        if cell.cell_type=='code':
            compile(cell.source,cell.id,'exec')
    cells[3].metadata['collapsed']=True
    doc=nb.v4.new_notebook(cells=cells,metadata=dict(kernelspec=dict(name='python3',display_name='Python 3',language='python')))
    nb.validate(doc)
    nb.write(doc,DIST)
    print(DIST)


if __name__=='__main__':
    generate()
