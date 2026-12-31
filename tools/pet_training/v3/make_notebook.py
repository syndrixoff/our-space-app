"""Bundle only the fictional training examples and trainer, with no downloaded assets or outputs."""
import ast
import json
from pathlib import Path

here = Path(__file__).resolve().parent
root = here.parents[2]
original = root / "share/Mochi-Training-v2/01_Mochi_Emotion.ipynb"
source = "".join(json.loads(original.read_text(encoding="utf8"))["cells"][1]["source"])
examples = {n.targets[0].id: ast.literal_eval(n.value) for n in ast.parse(source).body
            if isinstance(n, ast.Assign) and n.targets[0].id in ("seed", "extra")}
assert set(examples) == {"seed", "extra"}
examples["v3"] = (here / "extra.psv").read_text(encoding="utf8")
trainer = (here / "train.py").read_text(encoding="utf8")
trainer = trainer[:trainer.index("def training_rows")] + """def training_rows():
    for kind, lines in examples.items():
""" + trainer[trainer.index("        for line in lines.strip()"):trainer.index("if __name__")]
trainer = trainer.replace("def main(nb, out):", "def main(out):").replace(
    "training_rows(nb,Path(__file__).with_name('extra.psv'))", "training_rows()")
assert "__file__" not in trainer
steps = [
    ("markdown", """# Mochi emotion V3 · research candidate
Run all cells in a CPU Python environment with scikit-learn. Internet and GPU can stay off.
The 318 fictional examples are embedded. No account tokens, private chats or additional data are needed.
This trains the mood classifier only. The V2.3 voice is separate.

The final cell writes `emotion-v3.bin` and `training.json` under `mochi-v3-experiment` in the working directory.
Rerunning replaces those two files. Cross-validation holds translations together. Its scores do not
measure real-world accuracy. This candidate produced more false tension labels in the app audit.
Keep it separate from the app assets."""),
    ("code", "examples = " + json.dumps(examples, ensure_ascii=False, indent=2)),
    ("code", trainer),
    ("code", "main(Path.cwd() / 'mochi-v3-experiment')"),
]
cells = []
for index, (kind, contents) in enumerate(steps):
    cell = dict(id=f"mochi-{index}", cell_type=kind, metadata={}, source=contents.splitlines(True))
    if kind == "code":
        compile(contents, f"cell-{index}", "exec")
        cell.update(execution_count=None, outputs=[])
    cells.append(cell)
out = root / "share/Mochi-V2.4/Mochi-Emotion-V3.ipynb"
out.parent.mkdir(exist_ok=True, parents=True)
out.write_text(json.dumps(dict(nbformat=4, nbformat_minor=5, cells=cells,
    metadata=dict(kernelspec=dict(display_name="Python 3", language="python", name="python3"))),
    ensure_ascii=False, indent=1), encoding="utf8")
print(out)
