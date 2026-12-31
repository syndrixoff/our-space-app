"""Build the Colab notebook from the same sources and fictional rows used locally."""
import base64
import csv
import gzip
import hashlib
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
WEIGHTS = ROOT / "build/mochi-v4-run/weights"
OUT = ROOT / "reports/mochi-context"
TRAIN = ROOT / "build/mochi-context-training"
NOTEBOOK = ROOT / "share/Mochi-V4/Mochi_Context_Colab.ipynb"


def read_csv(name):
    with (ROOT / "reports" / name).open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def inputs():
    data = read_csv("mochi-v4-round3/dataset.csv")
    prev = read_csv("mochi-v4-round2/dataset.csv")
    assert len(data) == 1000 and len(prev) == 700
    for i, r in enumerate(data):
        r["fold"] = int(r["fold"])
        if i < len(prev):
            assert all(prev[i][k] == r[k] for k in ("family", "text", "language", "mood", "status"))
            if r["status"] == "reviewed":
                r["target"] = prev[i]["target"]
    assert sum(bool(r.get("target")) for r in data) == 52
    assert len({r["family"] for r in data}) == len({(r["fold"], r["family"]) for r in data}) == 173
    return data


def notebook():
    import nbformat as nb
    data = inputs()
    payload = gzip.compress(json.dumps(data, ensure_ascii=False).encode(), mtime=0)
    source = (HERE / "context_model.py").read_text(encoding="utf-8")
    md, code = nb.v4.new_markdown_cell, nb.v4.new_code_cell
    cells = [
        md("# Mochi · Does conversation context help?\n\n## Goal\nLearn five moods from ordered speaker turns. Compare related scenes with different moods. The auxiliary task uses only the 52 reviewed target annotations, split between training and development. All examples are fictional. Never paste private chats here."),
        md("## Setup\nUse a fresh Colab GPU runtime and Run all. Internet access downloads the public [MiniLM weights](https://huggingface.co/" + "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2" + ") and packages. No Drive mount or login token is required by the code. Keep the Colab PyTorch installation."),
        code("import os, sys, subprocess\nos.environ['USE_TF'] = '0'\nos.environ['USE_FLAX'] = '0'\nif 'google.colab' in sys.modules:\n    subprocess.check_call([sys.executable, '-m', 'pip', 'install', '-q', 'transformers==4.57.6', 'tokenizers==0.22.2', 'safetensors>=0.5'])"),
        md("## Steps\n### 1. Check the embedded data\nAll 173 scenario families stay within a single fold. Fold 3 is used only for checkpoint selection and development reporting. The separate test cases stay on the desktop."),
        code(f"""import base64, gzip, hashlib, json
packed = base64.b64decode('{base64.b64encode(payload).decode()}')
assert hashlib.sha256(packed).hexdigest() == '{hashlib.sha256(payload).hexdigest()}'
rows = json.loads(gzip.decompress(packed))
assert len(rows) == 1000 and len(set((r['family'], r['fold']) for r in rows)) == len(set(r['family'] for r in rows)) == 173
print(len(rows), 'fictional chats,', sum(bool(r.get('target')) for r in rows), 'reviewed targets')"""),
        md("### 2. Define the model\nThe first eight layers are frozen. The last four learn from the conversation and the final message. Training includes a loss for distinguishing related examples. The auxiliary output is experimental."),
        code(source),
        md("### 3. Train and select a checkpoint\nCompare seven epochs using development macro F1, which gives equal weight to each mood. One seed is a feasibility test."),
        code("archive = fit(rows, Path('weights'), Path('run'))"),
        md("## Checks\nThe training cell reloads the saved weights and checks its predictions. Review conflict misses, false alarms and joyful predictions during conflict separately."),
        code("result = json.loads((archive.parent / 'metrics.json').read_text())\nassert result['weights_sha256'] == digest(archive.parent / 'context.safetensors')\nprint(result['development'][result['selected_epoch'] - 1])"),
        md("## Next steps\nDownload **Mochi-Context.zip** and return it for local testing. If automatic download is blocked, use the Files panel and open the run folder. The archive contains the trained upper layers, heads and metadata. It requires the pinned base model and is for research only. No phone model is replaced."),
        code("print(archive.resolve())\nif 'google.colab' in sys.modules:\n    from google.colab import files\n    files.download(str(archive))"),
    ]
    for i, c in enumerate(cells):
        c.id = "mochi-context-" + str(i)
    doc = nb.v4.new_notebook(cells=cells, metadata=dict(accelerator="GPU", kernelspec=dict(name="python3", language="python", display_name="Python 3")))
    nb.validate(doc)
    for c in cells:
        if c.cell_type == "code":
            compile(c.source, "notebook", "exec")
    nb.write(doc, NOTEBOOK)
    print(NOTEBOOK)


if __name__ == "__main__":
    notebook()
