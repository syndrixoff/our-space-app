"""The whole run on Kaggle (2 x T4, private): tune, test, convert, test the converted file. Each step that fails leaves the others going.

One card tunes LFM3-VL-2B, the other LFM2.5-VL-450M and then LFM2.5-VL-1.6B. Converting needs the memory, so it waits for both.
"""
import os, shutil, subprocess, sys
from pathlib import Path

HERE, OUT = Path(__file__).parent, Path("/kaggle/working")
ENV = dict(os.environ, HF_HOME="/kaggle/tmp/hf", PYTHONUNBUFFERED="1", TOKENIZERS_PARALLELISM="false")
CARDS = {"0": ["vl2"], "1": ["vl450", "vl16"]}
sh = lambda command, **more: subprocess.run(["bash", "-c", "set -o pipefail; " + command], env=dict(ENV, **more)).returncode
QUIET = "tee -a {log} | grep --line-buffered -vE 'it/s|%\\||B/s'"

# Kaggle's own torchao is too old for peft, which refuses to run beside it. Nothing here needs it.
sh("pip uninstall -y -q torchao torchtune; pip install -q transformers==5.24.1 peft==0.21.2 accelerate==1.15.0 huggingface-hub==2.3.0 tokenizers==0.23.3 safetensors==0.8.0")
sh("nvidia-smi -L; free -g; df -h /kaggle/working /tmp /kaggle/tmp")
tune = lambda kind: f"{sys.executable} {HERE}/train.py {kind} {HERE} {OUT}/{kind} 2>&1 | " + QUIET.format(log=f"{OUT}/{kind}.log")
running = [subprocess.Popen(["bash", "-c", " ; ".join(map(tune, kinds))], env=dict(ENV, CUDA_VISIBLE_DEVICES=card)) for card, kinds in CARDS.items()]
for job in running: job.wait()
shutil.rmtree("/kaggle/tmp/hf", ignore_errors=True)

# Its own Python, so that nothing above gets in its way.
sh("pip install -q uv && uv venv -q -p 3.12 /tmp/ask && uv pip install -q -p /tmp/ask/bin/python litert-lm==0.21.0")
bad = []
for kind in ("vl450", "vl16", "vl2"):
    if not (OUT / kind / "model.safetensors").exists(): bad.append(f"{kind}: tuning"); continue
    log = OUT / f"{kind}.log"
    if sh(f"{sys.executable} {HERE}/convert.py {kind} {OUT}/{kind} {OUT} 2>&1 | " + QUIET.format(log=log), CUDA_VISIBLE_DEVICES=""): bad.append(f"{kind}: converting")
    shutil.rmtree(f"/tmp/convert/{kind}", ignore_errors=True)
    for made in (OUT / kind).glob("*.litertlm"):
        if sh(f"/tmp/ask/bin/python {HERE}/ask.py {made} {HERE} {OUT}/{kind}/answers_litert.jsonl 2>&1 | " + QUIET.format(log=log)): bad.append(f"{kind}: asking")
sh(f"ls -la {OUT}/*")
print("ALL DONE" if not bad else f"DID NOT WORK: {bad}", flush=True)
