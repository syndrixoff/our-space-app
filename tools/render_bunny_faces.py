"""Draws the bunny's 12 faces on one labelled sheet, straight from the art files, as pet/bunny_12_faces.png.

    python tools/render_bunny_faces.py [--chrome PATH]

Base: pet/bunny_happy.svg. Face parts: pet/bunny_loving.svg and pet/bunny_sleepy.svg for those two moods, the app's
assets/pet/bunny_faces.svg for the other nine. Which parts each face uses and how its cheeks glow come from the
BunnyFace table in Bunny.kt, drawn the way Bunny.draw() does at rest: a stronger glow grows the cheeks, clipped to
the head's outline (its largest shape). Rendered by headless Chrome, so no emulator or phone is needed.
"""
import argparse
import copy
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
NS = "http://www.w3.org/2000/svg"
ET.register_namespace("", NS)
G = f"{{{NS}}}g"
CHROMES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    "/usr/bin/google-chrome", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
]


def load(path):
    root = ET.parse(path).getroot()
    return root, {e.get("id"): e for e in root if e.tag == G and e.get("id")}, root.find(f"{{{NS}}}defs")


def box_area(e):
    """Area of a shape's box, from its control points: enough to tell the head's outline from its details."""
    if e.tag.endswith("ellipse"):
        return 4 * float(e.get("rx")) * float(e.get("ry"))
    if e.tag.endswith("circle"):
        return 4 * float(e.get("r")) ** 2
    nums = [float(n) for n in re.findall(r"-?\d*\.?\d+", e.get("d", ""))]
    xs, ys = nums[0::2], nums[1::2]
    return (max(xs) - min(xs)) * (max(ys) - min(ys)) if xs and ys else 0


def faces_from(bunny_kt):
    table = re.search(r"enum class BunnyFace\(.*?\{(.*?);", bunny_kt, re.S).group(1)
    for m in re.finditer(r'([A-Z]+)\(listOf\(([^)]*)\),\s*(null|"[^"]+"),\s*"([^"]+)"([^)]*)\)', table):
        name, eyes, brows, mouth, rest = m.groups()
        blush = re.search(r"blush\s*=\s*([\d.]+)f", rest)
        yield (name.lower(), re.findall(r'"([^"]+)"', eyes), None if brows == "null" else brows.strip('"'), mouth,
               float(blush.group(1)) if blush else 1.0)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--chrome", default=next((c for c in CHROMES if Path(c).exists()), None))
    args = ap.parse_args()
    if not args.chrome:
        raise SystemExit("No Chrome or Edge found: pass --chrome PATH")

    base_root, base, base_defs = load(REPO / "pet/bunny_happy.svg")
    _, loving, _ = load(REPO / "pet/bunny_loving.svg")
    _, sleepy, _ = load(REPO / "pet/bunny_sleepy.svg")
    _, extra, extra_defs = load(REPO / "app/src/main/assets/pet/bunny_faces.svg")
    parts = dict(extra)
    parts["eyes"], parts["brows"], parts["mouth"] = base["eyes"], base["brows"], base["mouth"]
    parts["eyes_loving"] = loving["eyes"]
    parts["eyes_sleepy"], parts["mouth_sleepy"] = sleepy["eyes"], sleepy["mouth"]
    faces = list(faces_from((REPO / "app/src/main/kotlin/app/pocketcalc/pet/Bunny.kt").read_text(encoding="utf-8")))
    assert len(faces) == 12, faces
    outline = max(base["head"], key=box_area)

    work = Path(tempfile.mkdtemp(prefix="bunny-faces-"))
    for name, eyes, brows, mouth, blush in faces:
        svg = ET.Element(f"{{{NS}}}svg", {"viewBox": base_root.get("viewBox")})
        defs = copy.deepcopy(base_defs)
        for d in extra_defs:
            if d.get("id") not in {x.get("id") for x in defs}:
                defs.append(copy.deepcopy(d))
        clip = ET.SubElement(defs, f"{{{NS}}}clipPath", {"id": "head-outline"})
        clip.append(copy.deepcopy(outline))
        svg.append(defs)
        for gid, group in base.items():
            if gid == "eyes":
                for e in eyes:
                    svg.append(copy.deepcopy(parts[e]))
            elif gid == "brows":
                if brows:
                    svg.append(copy.deepcopy(parts[brows]))
            elif gid == "mouth":
                svg.append(copy.deepcopy(parts[mouth]))
            elif gid == "cheeks":
                grow = 1 + max(blush - 1, 0) * 0.25
                clipped = ET.SubElement(svg, G, {"clip-path": "url(#head-outline)"})
                glow = ET.SubElement(clipped, G, {
                    "opacity": f"{min(blush, 1.0):g}",
                    "transform": f"translate(400 506) scale({grow:g}) translate(-400 -506)",
                })
                glow.append(copy.deepcopy(group))
            else:
                svg.append(copy.deepcopy(group))
        ET.ElementTree(svg).write(work / f"{name}.svg", encoding="utf-8", xml_declaration=True)

    font = (REPO / "app/src/main/res/font/nunito.ttf").as_uri()
    cells = "\n".join(f'<figure><img src="{n}.svg" width="320" height="360"><figcaption>{n}</figcaption></figure>' for n, *_ in faces)
    (work / "sheet.html").write_text(f"""<!doctype html><meta charset="utf-8">
<style>
@font-face {{ font-family: Nunito; src: url("{font}"); }}
html, body {{ margin: 0; background: #1A1426; }}
body {{ font-family: Nunito, sans-serif; color: #F7F0FB; width: 1400px; padding: 28px 0 8px; }}
h1 {{ margin: 0 0 4px; text-align: center; font-size: 30px; font-weight: 800; }}
p {{ margin: 0 0 14px; text-align: center; color: #BBADCC; font-size: 16px; }}
main {{ display: grid; grid-template-columns: repeat(4, 320px); gap: 8px 24px; justify-content: center; }}
figure {{ margin: 0; text-align: center; background: #241B33; border-radius: 22px; padding: 10px 0 12px; }}
img {{ display: block; margin: 0 auto; }}
figcaption {{ font-size: 24px; font-weight: 800; margin-top: 2px; }}
</style>
<h1>Mochi's 12 faces</h1>
<p>From pet\\bunny_happy.svg, bunny_loving.svg and bunny_sleepy.svg, plus the app's bunny_faces.svg. Cheeks as the app draws them at rest.</p>
<main>{cells}</main>
""", encoding="utf-8")

    png = REPO / "pet/bunny_12_faces.png"
    subprocess.run([
        args.chrome, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
        "--allow-file-access-from-files", "--no-first-run", f"--user-data-dir={work / 'profile'}",
        "--virtual-time-budget=3000", f"--screenshot={png}", "--window-size=1400,1400", (work / "sheet.html").as_uri(),
    ], check=True, capture_output=True)
    print(f"wrote {png.relative_to(REPO)}")


if __name__ == "__main__":
    main()
