#!/usr/bin/env python3
"""Compares the small ONNX file with the trained model, on answers the training never saw.

    python check_mochi.py --model mochi_out/model --onnx mochi_onnx --varied mochi_brain_v3_varied.jsonl.gz

Also writes tokens.json, with which Sol tests its own word cutting (MOCHI=folder cargo test like_the_original -- --ignored).
"""
import argparse, gzip, json, os, random, re, time, zlib

import numpy as np
import onnxruntime as ort
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

ap = argparse.ArgumentParser()
ap.add_argument("--model", required=True)
ap.add_argument("--onnx", required=True)
ap.add_argument("--varied", required=True)
ap.add_argument("--count", type=int, default=20)
args = ap.parse_args()
tok = AutoTokenizer.from_pretrained(args.model)
rows = [json.loads(l) for l in gzip.open(args.varied, "rt", encoding="utf-8")]
random.Random(3).shuffle(rows)
texts = [r["prompt"] + r["target"] for r in rows[:150]] + ["a  b   c", "x\n\n\ny", "😀😃 émigré ﷺ 𝕏", "<b>no mark</b> <end_of_turn>", "tab\there"]
json.dump([[t, tok(t, add_special_tokens=False).input_ids] for t in texts], open(os.path.join(args.onnx, "tokens.json"), "w"))
o = ort.SessionOptions()
o.intra_op_num_threads = 4
s = ort.InferenceSession(os.path.join(args.onnx, "mochi.onnx"), o, providers=["CPUExecutionProvider"])
names = [i.name for i in s.get_inputs()[1:]]
model = AutoModelForCausalLM.from_pretrained(args.model, dtype=torch.bfloat16).eval()


def small(ids, most=90):
    past, out = {n: np.zeros((1, 1, 0, 256), np.float32) for n in names}, []
    first = None
    while len(out) < most:
        r = s.run(None, {"input_ids": np.array([ids], np.int64), **past})
        first = r[0][0] if first is None else first
        past = dict(zip(names, r[1:]))
        ids = [int(r[0][0].argmax())]
        out += ids
        if ids[0] == tok.convert_tokens_to_ids("<end_of_turn>"):
            break
    return tok.decode(out), first


same = near = 0
begin = time.time()
for n, r in enumerate(rows[:args.count]):
    ids = tok(r["prompt"] + "<start_of_turn>model\n", add_special_tokens=False).input_ids
    text, first = small(ids)
    with torch.no_grad():
        full = model(torch.tensor([ids])).logits[0, -1].float().numpy()
    near += float(np.corrcoef(full, first)[0, 1])
    want, got = (re.search(r"anim:<escape>([^<]+)", t) for t in (r["target"], text))
    same += bool(got) and got[1] == want[1]
    if n < 4:
        print(len(ids), "tokens |", want[1], "=>", repr(text))
print(f"like the full model {near / args.count:.4f} | right animation {same}/{args.count} | {time.time() - begin:.0f} s")
