"""Package only the training and development data with a portable copy of the training code."""
import ast
import base64
import gzip
import hashlib
import json
import textwrap
import nbformat as nb
from prepare import HERE, ROOT, read_csv
from expanded import CLASSES, FIELDS, data_hash

DEST = ROOT/"share/Mochi-V4/Mochi_Multitask_Colab.ipynb"


def portable_source():
    # Retain exactly the executed definitions, without desktop imports or evaluation code.
    base = (HERE/"context_model.py").read_text(encoding="utf8").split("def objective(")[0]
    multi = (HERE/"train_multi.py").read_text(encoding="utf8").split('if __name__')[0]
    multi = "\n".join(line for line in multi.splitlines()
                      if not line.startswith(("from context_model ", "from expanded ", "from prepare ")))
    return base + "\n" + multi


def make():
    data = {s:read_csv("mochi-multitask/"+s+".csv") for s in ("train","dev")}
    hashes = {s:data_hash(v) for s,v in data.items()}
    raw = gzip.compress(json.dumps(data,ensure_ascii=False).encode(),mtime=0)
    blob = "\n".join(textwrap.wrap(base64.b64encode(raw).decode(),100))
    md,code = nb.v4.new_markdown_cell,nb.v4.new_code_cell
    cells = [
        md("# Mochi · Multilingual conversation training\n\n## Goal\nLearn seven related tasks from fictional chats. The model predicts conversation mood, distress target, feeling, tension, repair state, movement and speech style. These labels are mostly synthetic. No real chats are needed."),
        md("## Setup\nUse a fresh GPU runtime and Run all. Colab supplies PyTorch. Internet access is for installing packages and downloading the [base model](https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2). The notebook needs no Drive mount, chat export or credentials."),
        code("""import os, sys, subprocess
os.environ.update(USE_TF='0', USE_FLAX='0', TOKENIZERS_PARALLELISM='false')
if 'google.colab' in sys.modules:
    subprocess.check_call([sys.executable,'-m','pip','install','-q','transformers==4.57.6','tokenizers==0.22.2','safetensors>=0.5'])"""),
        md("## Steps\n### 1. Check the fictional dataset\nAll versions of a scenario stay in the same split. The independent evaluation files remain on the desktop. Only the original reviewed fields carry submitted labels."),
        code(f'''import json, gzip, base64, hashlib
from collections import Counter
FIELDS = {FIELDS!r}
CLASSES = {CLASSES!r}
def data_hash(rows):
    return hashlib.sha256(json.dumps(rows,sort_keys=True).encode()).hexdigest()
data = json.loads(gzip.decompress(base64.b64decode("""{blob}""")))
assert {{s:data_hash(v) for s,v in data.items()}} == {hashes!r}
for split, rows in data.items():
    assert all(r["split"]==split for r in rows)
    print(split,len(rows),dict(Counter(r["language"] for r in rows)))'''),
        md("### 2. Define the two classifiers\nThe first eight MiniLM layers are frozen. The other four learn from the whole chat and preceding turns. A character classifier supplies an additional estimate for each task. Labels with missing targets are masked."),
        code(portable_source()),
        md("### 3. Fit and choose a model\nSix epochs use the same 1,270 training rows. The 300 development rows determine the checkpoint and shared mixing weight. A weight of zero selects the character model alone. CPU runs can take several minutes."),
        code("fit(data['train'],data['dev'],Path('weights'),Path('multi_run'))"),
        md("## Checks\nVerify the selected checkpoint and both exported components. The scores here are for selection only."),
        code("""archive = Path('multi_run/Mochi-Multitask.zip')
with zipfile.ZipFile(archive) as z:
    assert z.testzip() is None
    run = json.loads(z.read('run.json'))
    for name, expected in run['sha256'].items():
        assert hashlib.sha256(z.read(name)).hexdigest() == expected
assert run['train']==data_hash(data['train']) and run['dev']==data_hash(data['dev'])
print('Selected epoch',run['chosen_epoch'],'MiniLM weight',run['neural_weight'])
print('Development score',round(run['dev_score'],4))"""),
        md("## Next steps\nDownload the research archive. The trained layers require the pinned base model. Use the desktop evaluation script to compare raw classifications and movement decisions. Leave the phone model unchanged. If the browser blocks the download, use Files → multi_run → Mochi-Multitask.zip."),
        code("print(archive.resolve())\nif 'google.colab' in sys.modules:\n    from google.colab import files\n    files.download(str(archive))"),
    ]
    for i,c in enumerate(cells):
        c.id = "multi-"+str(i)
        if c.cell_type=="code":
            compile(c.source,c.id,"exec")
    doc=nb.v4.new_notebook(cells=cells,metadata=dict(accelerator="GPU",kernelspec=dict(name="python3",display_name="Python 3",language="python")))
    nb.validate(doc)
    nb.write(doc,DEST)
    scope={}
    for c in nb.read(DEST,as_version=4).cells:
        if c.id in ("multi-2","multi-4"):
            exec(c.source,scope)
    assert scope["data"]==data
    print(DEST)


if __name__=="__main__":
    make()
