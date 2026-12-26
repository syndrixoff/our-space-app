#!/usr/bin/env python3
"""Writes the sound part of EmbeddingGemma 2 as one ONNX file that Sol's Rust engine (rten) and onnxruntime both run.

    python -I tools/memory/export_hear.py --source target/work/mochi/hear_src/audio_encoder_q4.onnx --out target/work/mochi/all_onnx_parts [--check]

In:  input_features float32 [1, n, 128], one row every 10 ms, no padding (see src/ai/hear.rs).
Out: audio_features float32 [t, 512], one row every 40 ms: t = ceil(ceil(n / 2) / 2)

The mask of the original only marks padding. One sound at a time has none, so it is all ones here.
rten has no zero points for 4-bit weights: see export_memory.py for the way around, which is exact.
"""
import argparse, hashlib, os

import numpy as np
import onnx
from onnx import TensorProto as T, helper as h, numpy_helper as nh

BLOCK, MS = 32, "com.microsoft"


def halves(a):
    """Packed 4-bit numbers, the low half first."""
    return np.stack([a & 15, a >> 4], -1).reshape(*a.shape[:-1], -1)


def export(source, path, level):
    model = onnx.load(source)
    g = model.graph
    held = {i.name: i for i in g.initializer}
    get = lambda name: nh.to_array(held[name])
    made_by = {o: n for n in g.node for o in n.output}
    nodes, init, zeros = [], {}, []
    # Multiplying with a mask of ones changes nothing.
    same = {"mul_83": "unsqueeze", "mul_130": "relu", "val_1": "one"}
    for out, mask in (("mul_83", "convert_element_type_default"), ("mul_130", "convert_element_type_default_1")):
        assert list(made_by[out].input) == [same[out], mask]

    def const(name, a):
        init[name] = nh.from_array(np.ascontiguousarray(a) if np.ndim(a) else np.asarray(a), name)
        return name

    def op(kind, inputs, out, domain="", **attrs):
        nodes.append(h.make_node(kind, inputs, [out], name=out, domain=domain, **attrs))

    const("one", np.array([1], np.int64))
    const("last", np.array([-1], np.int64))
    now = lambda name: same.get(name, name)
    for n in g.node:
        out = n.output[0]
        if out in same or out in ("val_2806", "val_2807", "slice_8"):
            continue
        if out == "_to_copy":
            continue
        if out == "pad":  # val_111 is the number of rows after both halvings
            op("Concat", ["one", "val_111"], "ones.shape", axis=0)
            op("ConstantOfShape", ["ones.shape"], "_to_copy", value=h.make_tensor("v", T.FLOAT, [1], [1.0]))
        if n.op_type == "GatherND":
            if out == "audio_features":
                op("Squeeze", [now(n.input[0]), const("zero", np.array([0], np.int64))], out)
            else:  # rows picked along the first axis
                assert n.input[1] == "val_149"
                op("Gather", [now(n.input[0]), "add_282"], out, axis=0)
            continue
        if n.op_type == "Clip" and all(np.isinf(get(i)) for i in n.input[1:]):
            same[out] = now(n.input[0])
            continue
        if n.op_type == "MatMulNBits":
            a = {x.name: x.i for x in n.attribute}
            assert a["bits"] == 4 and a["block_size"] == BLOCK
            x, name = now(n.input[0]), n.input[1].removesuffix("_quant")
            q, s, z = get(n.input[1]), get(n.input[2]), halves(get(n.input[3]))
            s = s.reshape(a["N"], -1)
            z = z.reshape(a["N"], -1)[:, :s.shape[1]]
            zeros.append((z != 8).mean())
            more = ((8 - z.astype(np.float32)) * s).T
            uneven = more.any()
            op("MatMulNBits", [x, const(name + ".steps", q), const(name + ".scale", s)], out + ".even" if uneven else out, MS, K=a["K"], N=a["N"], bits=4, block_size=BLOCK, accuracy_level=level)
            if uneven:
                op("Reshape", [x, const(f"shape.blocks.{a['K']}", np.array([1, -1, a["K"] // BLOCK, BLOCK], np.int64))], out + ".blocks")
                op("ReduceSum", [out + ".blocks", "last"], out + ".sums", keepdims=0)
                op("MatMul", [out + ".sums", const(name + ".more", more)], out + ".more")
                op("Add", [out + ".even", out + ".more"], out)
            continue
        n = onnx.NodeProto.FromString(n.SerializeToString())
        n.input[:] = [now(i) for i in n.input]
        if n.op_type == "Reshape":  # no shape here has a zero
            del n.attribute[:]
        for i in n.input:
            if i in held and i not in init:
                init[i] = nh.from_array(get(i), i)
        nodes.append(n)

    # Drop what nobody uses.
    needed, kept = {"audio_features"}, []
    for n in reversed(nodes):
        if needed & set(n.output):
            kept.append(n), needed.update(n.input)
    kept.reverse()
    # A node of the original may stand before what it now needs.
    known, order = set(i for i in init) | {"input_features", ""}, []
    while kept:
        ready = [n for n in kept if set(n.input) <= known]
        assert ready, [set(n.input) - known for n in kept[:3]]
        rest = []
        for n in kept:
            if set(n.input) <= known:
                order.append(n), known.update(n.output)
            else:
                rest.append(n)
        kept = rest
    init = [i for name, i in init.items() if name in needed]
    new = h.make_graph(order, "hear", [h.make_tensor_value_info("input_features", T.FLOAT, [1, "n", 128])],
                       [h.make_tensor_value_info("audio_features", T.FLOAT, ["t", 512])], init)
    onnx.save(h.make_model(new, opset_imports=[h.make_opsetid("", 20), h.make_opsetid(MS, 1)], producer_name="sol", ir_version=10), path)
    print(f"zero points that are not 8: {np.mean(zeros):.1%}, nodes: {len(order)}")


def sounds():
    """Made sounds at 16 kHz: a voice-like one, a tone that climbs, noise, near silence, and short ones."""
    r, t = np.random.default_rng(7), np.arange(160000) / 16000
    pitch = 2 * np.pi * np.cumsum(130 + 25 * np.sin(2 * np.pi * 0.7 * t)) / 16000
    voice = sum(np.sin(k * pitch) / k * (1 + np.sin(2 * np.pi * (0.3 * k) * t)) for k in range(1, 25)) * np.clip(np.sin(2 * np.pi * 3 * t), 0, 1) * 0.1
    climb = 0.3 * np.sin(2 * np.pi * (100 * t + 300 * t * t))
    out = dict(voice=voice, climb=climb, noise=r.normal(0, 0.1, 160000), quiet=r.normal(0, 1e-4, 48000), short=voice[:16000], odd=voice[:23457], tiny=climb[:3000])
    return {k: v.astype(np.float32) for k, v in out.items()}


def features(folder, sound):
    """What transformers' own extractor makes, without the rows that are padding."""
    from transformers import Gemma4AudioFeatureExtractor
    e = Gemma4AudioFeatureExtractor.from_pretrained(folder)
    f = e([sound], return_tensors="np")  # a list: a lone sound it turns the wrong way round
    x, m = np.asarray(f["input_features"]), np.asarray(f["input_features_mask"])
    n = int(m.sum())
    assert m[0, :n].all()
    return x, m, n


def check(source, path, config, keep):
    """The original with its padding against ours without, in onnxruntime."""
    import onnxruntime as ort
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 3
    made = {k: (v, *features(config, v)) for k, v in sounds().items()}
    s = ort.InferenceSession(source, opts, providers=["CPUExecutionProvider"])
    old = {k: s.run(None, dict(input_features=x, input_features_mask=m))[0] for k, (_, x, m, _) in made.items()}
    del s
    s = ort.InferenceSession(path, opts, providers=["CPUExecutionProvider"])
    for k, (v, x, m, n) in made.items():
        new = s.run(None, dict(input_features=x[:, :n]))[0]
        assert new.shape == old[k].shape, (k, new.shape, old[k].shape)
        cos = (old[k] * new).sum(1) / np.linalg.norm(old[k], axis=1) / np.linalg.norm(new, axis=1)
        print(f"{k}: {v.size} samples, {x.shape[1]} rows, {n} heard, {new.shape[0]} out; cosine least {cos.min():.6f} mean {cos.mean():.6f}")
        if keep:
            for name, a in (("sound", v), ("rows", x[0, :n]), ("out", old[k])):
                a.astype("<f4").tofile(os.path.join(keep, f"{k}.{name}.f32"))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--level", type=int, default=0, help="4: numbers of 8 bits while multiplying, faster and a little less exact")
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--config", default="target/work/mochi/embed", help="the folder with preprocessor_config.json")
    ap.add_argument("--keep", help="a folder for the checked sounds, rows and answers, for the test in Rust")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    path = os.path.join(args.out, "hear.onnx")
    export(args.source, path, args.level)
    if args.check:
        if args.keep:
            os.makedirs(args.keep, exist_ok=True)
        check(args.source, path, args.config, args.keep)
    b = open(path, "rb").read()
    print("hear.onnx", len(b), hashlib.sha256(b).hexdigest())


if __name__ == "__main__":
    main()
