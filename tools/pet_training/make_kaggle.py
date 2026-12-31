"""Build two independent notebooks from local synthetic assets. Python standard library only."""
import ast
import base64
import gzip
import json
from pathlib import Path

root = Path(__file__).resolve().parent
context = root / "context_eval"


def cell(text, kind="code"):
    value = dict(cell_type=kind, metadata={}, source=text.splitlines(keepends=True))
    if kind == "code":
        value.update(outputs=[], execution_count=None)
    return value


def save(name, cells):
    for item in cells:
        if item["cell_type"] == "code":
            ast.parse("".join(item["source"]))
    notebook = dict(nbformat=4, nbformat_minor=4, cells=cells,
                    metadata=dict(kernelspec=dict(display_name="Python 3", language="python", name="python3")))
    (root / name).write_text(json.dumps(notebook, ensure_ascii=False, indent=1), encoding="utf-8")


seed, cases = [(context / f).read_text(encoding="utf-8") for f in ("seed.psv", "cases.psv")]
save("mochi_emotion_kaggle.ipynb", [
    cell("""# Mochi conversation diagnostic
Use CPU with internet off. Run all cells. Only fictional examples are embedded.
This is a small character n-gram baseline for testing the workflow. Its exported weights are experimental.
Keep translations in the same fold. The diagnostic cases are for development only.
Do not upload private conversations. No model is automatically deployed to Android.""", "markdown"),
    cell(f"from pathlib import Path\nOUT = Path.cwd() / 'emotion'\nSEED = {seed!r}\nCASES = {cases!r}\n"),
    cell((context / "classifier.py").read_text(encoding="utf-8")),
])

source = json.loads((root / "mochi_brain_colab.ipynb").read_text(encoding="utf-8"))["cells"]
assert len(source) == 20
text = ["".join(c["source"]) for c in source]
packed = base64.b64decode(text[6].split('DATA_B64 = "')[1].split('"')[0])
assert gzip.decompress(packed).splitlines() == (root / "train.jsonl").read_bytes().splitlines(), "Regenerate Colab first"
text[0] = """# Mochi voice training on Kaggle
Select a GPU, enable internet for the public base model, packages and llama.cpp, and start in a fresh session.
Run all cells. Only fictional voice examples are embedded. This model consumes a mood tag and never reads chats.
Download the GGUF and manifest from the notebook output. Benchmark on device before changing the app pin."""
text[2] = """import os, sys, subprocess
from pathlib import Path
os.environ["CUDA_VISIBLE_DEVICES"] = "0"
os.environ["TOKENIZERS_PARALLELISM"] = "false"
os.environ["WANDB_DISABLED"] = "true"
output = Path("/kaggle/working")
output.mkdir(exist_ok=True)
import tempfile
scratch = tempfile.mkdtemp(prefix="mochi-")
os.chdir(scratch)
def run(*cmd):
    subprocess.run(cmd, check=True)
""" + text[2].replace("Runtime > Change runtime type > T4 GPU", "enable a Kaggle GPU accelerator")
text[4] = text[4].replace("!pip install -q peft accelerate",
    'run(sys.executable, "-m", "pip", "install", "-q", "transformers>=4.48,<5", "peft>=0.14,<0.19", "accelerate>=1,<2")')
text[9] = "## 5. Train the voice adapter"
text[10] = text[10].replace("batch_size=8", "batch_size=2").replace("accumulation_steps=2", "accumulation_steps=8").replace("8 x 2", "2 x 8")
text[13] = "## 7. Merge the adapter and build the phone file with llama.cpp b13605"
text[14] = text[14].replace("merged.save_pretrained", "merged.half()\nmerged.save_pretrained")
text[15] = """run("git", "clone", "--depth", "1", "--branch", "b13605", "https://github.com/ggml-org/llama.cpp")
run(sys.executable, "-m", "pip", "install", "-q", "./llama.cpp/gguf-py", "sentencepiece")
run("cmake", "-S", "llama.cpp", "-B", "llama.cpp/build", "-DLLAMA_CURL=OFF", "-DGGML_NATIVE=ON")
run("cmake", "--build", "llama.cpp/build", "--target", "llama-quantize", "llama-completion", "-j", "2")
name = "pet-brain-1.5b-q4_k_m.gguf"
run(sys.executable, "llama.cpp/convert_hf_to_gguf.py", "merged", "--outtype", "f16", "--outfile", "merged.gguf")
run("llama.cpp/build/bin/llama-quantize", "merged.gguf", name, "Q4_K_M")
"""
text[17] = text[17].replace("said = r.stdout.strip()", "r.check_returncode()\n    said = r.stdout.strip()").replace(
    'ok = "NOT valid JSON"', 'raise ValueError("GGUF output did not parse as JSON")')
text[18] = "## 9. Save the candidate and checksum to Kaggle output"
text[19] = """import hashlib, shutil
path = output / name
shutil.copyfile(name, path)
h = hashlib.sha256()
with path.open("rb") as f:
    for block in iter(lambda: f.read(1 << 20), b""):
        h.update(block)
manifest = dict(file=name, size=path.stat().st_size, sha256=h.hexdigest(), base=MODEL_ID,
                training=len(train_rows), evaluation=len(held_out))
(output / "manifest.json").write_text(json.dumps(manifest, indent=2))
print(manifest)
"""
assert "google.colab" not in "".join(text)
save("mochi_voice_kaggle.ipynb", [cell(t, c["cell_type"]) for t, c in zip(text, source)])
