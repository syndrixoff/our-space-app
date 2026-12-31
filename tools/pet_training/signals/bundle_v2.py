"""Build the offline scoring kit, verify all archive members and smoke-test outside the repo."""
import hashlib
import importlib.metadata
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile
from fetch import ROOT,sha

SRC=Path(__file__).resolve().parent
OUT=ROOT/"reports/mochi-v2-signals"
DEST=ROOT/"share/Mochi-V4/Mochi-Signals-V2.zip"
PACKAGES=("numpy","scipy","scikit-learn","onnxruntime","tokenizers","pyarrow")


def main():
    DEST.parent.mkdir(parents=True,exist_ok=True)
    files=[SRC/f for f in ("vectors_v2.py","probe_v2.py","threat_v2.py","sources.py","learn.py","fetch.py","direct.psv")]
    files+=[SRC.parent/"v4/encoder.py",ROOT/"reports/mochi-signals/SOURCES.md"]
    files+=[ROOT/"build/mochi-v4-run/weights"/f for f in ("tokenizer.json","model_qint8_arm64.onnx")]
    files+=[OUT/f for f in ("emotion.npz","direct.npz","threat.npz","extra.json","direct.json","emotion.json",
              "threat.json","calibration.json","guard.json","android.json","chat.json","decisions.json","RESULTS.md")]
    files+=[ROOT/"app/src/main/assets/pet/play-guard.bin"]
    apache=next(f.locate() for f in importlib.metadata.files("huggingface-hub") if str(f).endswith(".dist-info/licenses/LICENSE"))
    docs={"README.md":(OUT/"RESULTS.md").read_bytes(),"LICENSE-Apache-2.0.txt":apache.read_bytes(),
          "requirements.txt":"".join(k+"=="+importlib.metadata.version(k)+"\n" for k in PACKAGES).encode()}
    assert b"Apache License" in docs["LICENSE-Apache-2.0.txt"]
    manifest={f.relative_to(ROOT).as_posix():sha(f) for f in files}
    manifest.update({name:hashlib.sha256(data).hexdigest() for name,data in docs.items()})
    with zipfile.ZipFile(DEST,"w",zipfile.ZIP_DEFLATED,compresslevel=2) as z:
        for f in files:
            z.write(f,f.relative_to(ROOT).as_posix())
        for k,v in docs.items():
            z.writestr(k,v)
        z.writestr("manifest.json",json.dumps(manifest,indent=2))
    with tempfile.TemporaryDirectory() as folder, zipfile.ZipFile(DEST) as z:
        z.extractall(folder)
        for name,h in manifest.items():
            assert sha(Path(folder)/name)==h
        proc=subprocess.run([sys.executable,"-E","tools/pet_training/signals/probe_v2.py"],cwd=folder,
                             input="I'm so happy about my exam result!\n",text=True,capture_output=True)
        if proc.returncode:
            raise RuntimeError(proc.stderr)
        assert "emotions" in json.loads(proc.stdout)
        print(proc.stdout.strip())
    print(DEST,DEST.stat().st_size,sha(DEST))


if __name__=="__main__":
    main()
