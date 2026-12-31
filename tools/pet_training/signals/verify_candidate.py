"""Verify a local release candidate without installing or publishing it."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZipFile, ZIP_STORED
from fetch import ROOT, sha

OUT = ROOT / "reports/mochi-release-candidate"
TOOLS = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0"
VOICE = "25799e4a5e0c24e6ff5e5ad59838598dff982aab6e134f715ef565b4b1ab6701"


def run(*args):
    return subprocess.check_output(args, text=True, encoding="utf-8", errors="replace")


def signer(apk):
    log = run("java", "-Xmx192m", "-jar", TOOLS / "lib/apksigner.jar",
              "verify", "--print-certs", apk)
    hashes = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([a-f0-9]{64})", log)
    if len(hashes) != 1:
        raise ValueError("Expected a single verified signer")
    return hashes[0]


def results(variant):
    tests = ROOT / f"app/build/test-results/test{variant}UnitTest"
    suites = [ET.parse(path).getroot() for path in tests.glob("TEST-*.xml")]
    counts = {k: sum(int(s.get(k, "0")) for s in suites)
              for k in ("tests", "skipped", "failures", "errors")}
    counts["skippedCases"] = [s.get("name")+"."+t.get("name") for s in suites
                              for t in s.findall("testcase") if t.find("skipped") is not None]
    assert counts["tests"] > 0 and counts["failures"] == counts["errors"] == 0
    assert any(s.get("name").endswith(".LocalToneTest") and int(s.get("tests")) >= 12 for s in suites)
    return counts


def verify(apk, previous):
    badge = run(TOOLS / "aapt.exe", "dump", "badging", apk)
    assert "application-debuggable" not in badge
    assert "package: name='app.pocketcalc'" in badge
    run(TOOLS / "zipalign.exe", "-c", "-P", "16", "4", apk)
    cert = signer(apk)
    assert cert == signer(previous), "Signing identity changed"
    local = ROOT / "app/src/main/assets/pet"
    digests = {"assets/pet/" + name: sha(local / name) for name in
               ("emotion-v2.bin", "play-guard.bin", "pet_prompt.json", "mochi.glb")}
    assert digests["assets/pet/play-guard.bin"] == json.loads((OUT / "guard.json").read_text())["sha256"]
    voice = "assets/mochi-v23.gguf"
    digests[voice] = VOICE
    with ZipFile(apk) as z:
        names = z.namelist()
        assert len(names) == len(set(names))
        assert [n for n in names if n.endswith(".gguf")] == [voice]
        assert z.getinfo(voice).compress_type == ZIP_STORED
        assert "lib/arm64-v8a/libpetllm.so" in names
        assert not any(n.endswith((".npz",".onnx",".psv",".jsonl")) for n in names)
        for name, digest in digests.items():
            with z.open(name) as src:
                assert hashlib.file_digest(src,"sha256").hexdigest() == digest, name
    return dict(apk=apk.name, bytes=apk.stat().st_size, sha256=sha(apk),
                package=badge.splitlines()[0], sameSigner=True, verifiedAssets=digests,
                debugUnitTests=results("Debug"), releaseUnitTests=results("Release"))


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("apk",type=Path)
    parser.add_argument("previous",type=Path)
    args = parser.parse_args()
    report = verify(args.apk,args.previous)
    (OUT/"package.json").write_text(json.dumps(report,indent=2))
    print("Verified signed build",report["sha256"])
