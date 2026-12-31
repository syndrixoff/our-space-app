"""Turns a tuned model into the .litertlm file the app loads. Made for a Kaggle CPU machine (4 cores, 30 GB of memory).

    python convert.py vl450|vl16|vl2|lfm17|omni OUT_DIR [folder that holds <kind>/model.safetensors from train.py]

The files are for a phone's GPU and processor. NPU files need the chip makers' compilers, which come with terms the owner has to accept first.
Without tuned weights it converts the original ones, to try the steps: vl450 then gives the published file, byte for byte.
The recipes are those of the published files (github.com/john-rocky/hf-to-litertlm, at one commit); only what was tuned is
made again. What sees, hears and speaks is copied from the published file.
"""
import os, shutil, subprocess, sys, time
from pathlib import Path

KIND, OUT = sys.argv[1], Path(sys.argv[2])
TUNED = next((p for p in Path(sys.argv[3]).rglob("model.safetensors") if p.parent.name == KIND), None) if len(sys.argv) > 3 else None
RECIPES, COMMIT = "https://github.com/john-rocky/hf-to-litertlm", "16e048eef467d41b85b63224b52a93385ec0816a"
LITERT_TORCH, OMNI_TORCH = "https://github.com/google-ai-edge/litert-torch", "f61d0b792013300ae7a1ca215d8c2f9de5ef4adf"
WORK = Path("/tmp/convert") / KIND; WORK.mkdir(parents=True, exist_ok=True); OUT.mkdir(parents=True, exist_ok=True)
R = WORK / "recipes"
END = "_tuned" if TUNED else "_untuned"


def run(*command, cwd=None, **environment):
    command = [str(c) for c in command]
    print(time.strftime("[%H:%M:%S]"), " ".join(command)[:300], flush=True)
    subprocess.run(command, check=True, cwd=cwd, env=os.environ | {k: str(v) for k, v in environment.items()})


def checkout(url, commit, to):
    run("git", "init", "-q", to); run("git", "-C", to, "fetch", "-q", "--depth", "1", url, commit); run("git", "-C", to, "checkout", "-q", "FETCH_HEAD")


def download(repo, file=None, revision="main", to=None):
    to = to or WORK / "hub" / repo.split("/")[1]
    run("uvx", "--from", "huggingface_hub", "hf", "download", repo, *([file] if file else []), "--revision", revision, "--local-dir", to)
    return to / file if file else to


def tuned_into(path):
    if TUNED:
        path.unlink(missing_ok=True); shutil.copyfile(TUNED, path); print("tuned weights from", TUNED, flush=True)


run(sys.executable, "-m", "pip", "install", "-q", "uv")
print("tuned:", TUNED, "| free:", shutil.disk_usage("/tmp").free // 10**9, "GB on /tmp", flush=True)
subprocess.run("free -g; nproc", shell=True)
checkout(RECIPES, COMMIT, R)

if KIND in ("vl450", "vl16"):
    size = {"vl450": "450M", "vl16": "1.6B"}[KIND]
    sys.path.insert(0, str(R / "lfm_work"))
    import json, rebuild_v0200 as recipe
    row = next(r for r in json.loads((R / "lfm_work/v0200.json").read_text()) if r["file"] == f"LFM2.5-VL-{size}_int4_fixB_v0200")
    folder = WORK / "v0200"; folder.mkdir()
    step = recipe.run
    def with_tuned(words, *a, **k):
        try: step(words, *a, **k)
        except recipe.Broken: print(Path(a[0]).read_text()[-4000:]); raise
        if words == f"fetching {row['model']}": tuned_into(folder / f"weights/LFM2.5-VL-{size}/model.safetensors")
    recipe.run = with_tuned
    recipe.prepare(folder)
    _, made = recipe.rebuild(row, folder)
    print("THE SAME FILE" if recipe.sha256(made) == row["sha256"] else "another file than the published one", flush=True)

elif KIND == "lfm17":
    py = WORK / "env/bin/python"
    run("uv", "venv", "-q", "-p", "3.12", WORK / "env")
    run("uv", "pip", "install", "-q", "--no-cache", "--no-deps", "-p", py, "-r", R / "lfm3_work/gpu_composite/freeze.txt")
    source = download("LiquidAI/LFM3-1.7B", revision="40ebe0aa6662c9d40389c2f5d565b6a2c6aebacd")
    tuned_into(source / "model.safetensors")
    published = download("litert-community/LFM3-1.7B-LiteRT", "LFM3-1.7B_mixed_int4_ekv2048.litertlm")
    at = WORK / "lfm17"; at.mkdir()
    run("bash", R / "tools/externalize/fetch_tools.sh", at / "externalizer", XR_PY=py)
    more = dict(cwd=at, OMP_NUM_THREADS=4, OPENBLAS_NUM_THREADS=1, PYTHONHASHSEED=0, MALLOC_ARENA_MAX=2, HF_HUB_OFFLINE=1, TOKENIZERS_PARALLELISM="false")
    made = at / "LFM3-1.7B_mixed_int4_gpu_ekv2048.litertlm"
    for step in (["float", source, published], ["quant"], ["pack", published, made.name]):
        run(py, "-B", R / "lfm3_work/gpu_composite/decoder.py", *step, **more)

elif KIND == "vl2":
    # The decoder with LiteRT's own GPU operators, laid into the published file. For LiteRT-LM 0.21.
    py, recipe = WORK / "env/bin/python", R / "lfm3vl_work/gpu_composite"
    run("uv", "venv", "-q", "-p", "3.12", WORK / "env")
    run("uv", "pip", "install", "-q", "--no-cache", "--no-deps", "-p", py, "-r", recipe / "freeze.txt")
    at = WORK / "vl2"
    steps = lambda *names: run("bash", recipe / "convert.sh", at, *names, PY=py, OPENBLAS_NUM_THREADS=1, MALLOC_ARENA_MAX=2)
    steps("fetch")
    (source,) = (at / "hf_cache/models--LiquidAI--LFM3-VL-2B/snapshots").iterdir()
    tuned_into(source / "model.safetensors")
    steps("text", "float", "quant", "pack")
    made = at / "LFM3-VL-2B_int4_gpu_composite_v0210.litertlm"

else:
    py = WORK / "env/bin/python"
    checkout(LITERT_TORCH, OMNI_TORCH, WORK / "litert-torch")
    run("uv", "venv", "-q", "-p", "3.12", WORK / "env")
    run("uv", "pip", "install", "-q", "--no-cache", "-p", py, "--torch-backend", "cpu", "--prerelease", "allow", "-e", WORK / "litert-torch", "torch==2.14.0",
        "transformers==5.20.2", "ai-edge-quantizer-nightly==0.10.0.dev20261023", "ai-edge-litert-nightly==2.4.0.dev20261022", "litert-converter==0.6.0.dev20261022",
        "litert-lm-builder==0.18.1", "numpy==2.5.4", "safetensors==0.8.0", "tokenizers==0.23.3")
    at, recipe = WORK / "omni", R / "lfm3omni_work"
    steps = lambda *names: run("bash", recipe / "convert_lfm3_omni.sh", at, *names, PY=py)
    try:
        steps("fetch", "template")
        tuned_into(at / "hf_small/model.safetensors")
        steps("rewrite", "lm", "quant")
        published = download("litert-community/LFM3-Omni-2B-LiteRT", "LFM3-Omni-2B_int8.litertlm")
        run("uvx", "--from", "litert-lm==0.20.0", "litert-lm", "unpack", published, "--output-dir", WORK / "parts")
        parts = {p.name: p for p in (WORK / "parts").iterdir()}; print(*parts, sep="\n", flush=True)
        part = lambda *words: next(p for n, p in parts.items() if n.endswith(".tflite") and all(w in n.lower() for w in words))
        made = at / "LFM3-Omni-2B_int8.litertlm"
        run(py, recipe / "build_bundle.py", "--hf", at / "hf_small", "--lm", at / "lm_int8_c4096", "--audio", part("audio"), "--vision-encoder", part("vision", "encoder"),
            "--vision-adapter", part("vision", "adapter"), "--template", at / "lfm3omni_bundle.jinja", "--out", made, PYTHONPATH=R / "lfm3_work", PYTHONHASHSEED=0)
    except (subprocess.CalledProcessError, StopIteration):
        for log in (at / "logs").glob("*.log"): print("==", log.name); print(log.read_text(errors="replace")[-3000:], flush=True)
        raise

end = OUT / (made.stem + END + ".litertlm")
shutil.move(made, end)
run("sha256sum", end); print("done", end.stat().st_size, flush=True)
