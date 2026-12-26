#!/usr/bin/env python3
"""Writes the picture part of EmbeddingGemma 2 as one ONNX file that Sol's Rust engine (rten) and onnxruntime both run.

    python -I tools/memory/export_see.py --source target/work/mochi/see_src/vision_encoder_q4.onnx --out target/work/mochi/all_onnx_parts/see.onnx [--check]

In:  pixel_values float32 [1, n, 768], one row per patch of 16 x 16 pixels, red green blue for each pixel, 0 to 1
     pixel_position_ids int64 [1, n, 2], column and row of the patch, below 512
Out: image_features float32 [n / 9, 512], to be put in the place of the picture's tokens in the text part
One picture at a time, no padding, and the patches in another order than the model's own: nine by nine, the squares of
3 x 3 patches one after the other (src/ai/see.rs does it). So the average over a square is a plain one.

rten has no zero points for 4-bit weights: they are taken apart as in export_memory.py. The places' tables are unpacked
and cut to 512 of 10240 rows. Masks, and the empty columns that carried them, are left out: nothing is masked.
"""
import argparse, hashlib

import numpy as np
import onnx
from onnx import TensorProto as T, helper as h, numpy_helper as nh

BLOCK, SIDE, HEADS, HEAD = 32, 512, 12, 64
MS = "com.microsoft"


def halves(a):
    """Packed 4-bit numbers, the low half first."""
    return np.stack([a & 15, a >> 4], -1).reshape(*a.shape[:-1], -1)


def export(source, path, level):
    model = onnx.load(source)
    g = model.graph
    held = {i.name: i for i in g.initializer}
    get = lambda name: nh.to_array(held[name])
    made_by = {o: n for n in g.node for o in n.output if o}
    nodes, init, same, zeros = [], {}, {}, []
    now = lambda name: same.get(name, name)

    def const(name, a):
        init[name] = nh.from_array(np.ascontiguousarray(a) if np.ndim(a) else np.asarray(a), name)
        return name

    def op(kind, inputs, out, domain="", **attrs):
        nodes.append(h.make_node(kind, inputs, [out], name=out, domain=domain, **attrs))
        return out

    ints = lambda *a: np.array(a, np.int64)
    const("last", ints(-1))
    const("shape.heads", ints(1, -1, HEADS, HEAD))
    const("shape.flat", ints(1, -1, HEADS * HEAD))

    # Where a patch stands: a row of the table of columns and one of the table of rows, added.
    tables = [n for n in g.node if n.op_type == "GatherBlockQuantized"]
    assert len(tables) == 2
    for axis, n in enumerate(tables):
        assert made_by[n.input[1]].op_type == "Gather" and get(made_by[n.input[1]].input[1]) == axis
        q, s, z = (get(n.input[k])[:SIDE] for k in (0, 2, 3))
        q = halves(q).reshape(SIDE, -1, BLOCK).astype(np.float32)
        z = halves(z)[:, :s.shape[1]].astype(np.float32)
        op("Gather", ["pixel_position_ids", const(f"axis.{axis}", np.array(axis, np.int64))], f"at.{axis}", axis=2)
        op("Gather", [const(f"places.{axis}", ((q - z[..., None]) * s[..., None]).reshape(SIDE, -1)), f"at.{axis}"], f"place.{axis}", axis=0)
    op("Add", ["place.0", "place.1"], "place")
    masks = ("where_1", "masked_fill")
    assert all(made_by[m].op_type == "Where" for m in masks)
    same["where_1"] = "place"

    for n in g.node:
        out, kind = n.output[0], n.op_type
        if out in masks:
            if out == "masked_fill":
                # The average over each square of patches.
                op("Reshape", [now(n.input[2]), const("shape.squares", ints(-1, 9, HEADS * HEAD))], "squares")
                op("ReduceMean", ["squares", const("one", ints(1))], "square", keepdims=0)
                pooled = made_by["div"], made_by["mul_5136"], made_by["index"]
                assert [p.op_type for p in pooled] == ["Div", "Mul", "GatherND"] and get(pooled[0].input[1]) == 9
                op("Mul", ["square", const("size", get(pooled[1].input[1]))], "sized")
                same["index"] = "sized"
            continue
        if kind in ("GatherBlockQuantized", "GatherND"):
            continue
        # Empty columns at the end of each head, only there for the mask.
        if kind == "Pad" or (kind == "Concat" and n.input[-1] == "expand"):
            same[out] = now(n.input[0])
            continue
        if kind == "MultiHeadAttention":
            q, k, v = (now(i) for i in n.input)
            assert {a.name: h.get_attribute_value(a) for a in n.attribute} == dict(scale=1.0, num_heads=HEADS)
            op("Transpose", [q], out + ".q", perm=[0, 2, 1, 3])
            op("Transpose", [k], out + ".k", perm=[0, 2, 3, 1])
            op("Transpose", [v], out + ".v", perm=[0, 2, 1, 3])
            op("MatMul", [out + ".q", out + ".k"], out + ".scores")
            op("Softmax", [out + ".scores"], out + ".shares", axis=-1)
            op("MatMul", [out + ".shares", out + ".v"], out + ".heads")
            op("Transpose", [out + ".heads"], out + ".rows", perm=[0, 2, 1, 3])
            op("Reshape", [out + ".rows", "shape.flat"], out)
            continue
        if kind == "Reshape" and n.input[1] == "val_225":
            op("Reshape", [now(n.input[0]), "shape.heads"], out)
            continue
        if (kind == "Reshape" and n.input[1] in ("val_271", "val_287", "val_18")) or (kind == "Slice" and made_by[n.input[0]].op_type == "Reshape"):
            same[out] = now(n.input[0])
            continue
        if kind == "MatMulNBits":
            a = {x.name: x.i for x in n.attribute}
            assert a["bits"] == 4 and a["block_size"] == BLOCK
            x, name = now(n.input[0]), n.input[1].removesuffix("_quant")
            q, s, z = get(n.input[1]), get(n.input[2]), halves(get(n.input[3]))
            s = s.reshape(a["N"], -1)
            z = z.reshape(a["N"], -1)[:, :s.shape[1]]
            zeros.append((z != 8).mean())
            more = ((8 - z.astype(np.float32)) * s).T
            exact = more.any()
            op("MatMulNBits", [x, const(name + ".steps", q), const(name + ".scale", s)], out + ".even" if exact else out, MS, K=a["K"], N=a["N"], bits=4, block_size=BLOCK, accuracy_level=level)
            if exact:
                op("Reshape", [x, const(f"shape.blocks.{a['K']}", ints(1, -1, a["K"] // BLOCK, BLOCK))], out + ".blocks")
                op("ReduceSum", [out + ".blocks", "last"], out + ".sums", keepdims=0)
                op("MatMul", [out + ".sums", const(name + ".more", more)], out + ".more")
                op("Add", [out + ".even", out + ".more"], out)
            continue
        for i in n.input:
            if i in held and i not in init:
                init[i] = nh.from_array(get(i), i)
        n = onnx.NodeProto.FromString(n.SerializeToString())
        n.input[:] = [now(i) for i in n.input]
        nodes.append(n)

    # Drop what nobody uses.
    needed, kept = {"image_features"}, []
    for n in reversed(nodes):
        if needed & set(n.output):
            kept.append(n), needed.update(n.input)
    init = [i for name, i in init.items() if name in needed]
    known = {i.name for i in init} | {"pixel_values", "pixel_position_ids", ""} | {o for n in kept for o in n.output}
    assert not needed - known, needed - known
    new = h.make_graph(kept[::-1], "see", [h.make_tensor_value_info("pixel_values", T.FLOAT, [1, "n", 768]), h.make_tensor_value_info("pixel_position_ids", T.INT64, [1, "n", 2])],
                       [h.make_tensor_value_info("image_features", T.FLOAT, ["tokens", 512])], init)
    new = h.make_model(new, opset_imports=[h.make_opsetid("", 21), h.make_opsetid(MS, 1)], producer_name="sol", ir_version=10)
    onnx.save(new, path)
    print(f"zero points that are not 8: {np.mean(zeros):.1%}, nodes: {len(kept)}, kinds: {sorted({n.op_type for n in kept})}")


def squares(across, down):
    """The model's own order of the patches (row by row), told in ours."""
    return np.array([(y * 3 + j) * across * 3 + x * 3 + i for y in range(down) for x in range(across) for j in range(3) for i in range(3)])


def check(source, path):
    import onnxruntime as ort
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 3
    rng = np.random.default_rng(1)
    given = []
    for across, down in ((10, 7), (7, 10), (8, 8), (11, 6), (70, 1), (1, 1)):
        y, x = np.mgrid[0:down * 48, 0:across * 48] / 48
        parts = [np.sin(x * rng.uniform(.2, 3) + y * rng.uniform(.2, 3) + rng.uniform(0, 6)) for _ in range(3)]
        image = np.clip(np.stack(parts, -1) * .4 + .5 + rng.normal(0, .03, (down * 48, across * 48, 3)), 0, 1).astype(np.float32)
        patches = image.reshape(down * 3, 16, across * 3, 16, 3).transpose(0, 2, 1, 3, 4).reshape(1, -1, 768)
        row, column = np.mgrid[0:down * 3, 0:across * 3]
        given.append((patches, np.stack([column, row], -1).reshape(1, -1, 2).astype(np.int64), squares(across, down)))
    names = ("pixel_values", "pixel_position_ids")
    s = ort.InferenceSession(source, opts, providers=["CPUExecutionProvider"])
    old = [s.run(None, dict(zip(names, (p, at))))[0] for p, at, _ in given]
    # The way of the model's own preparation: filled up to 630 patches.
    p, at, _ = given[2]
    filled = s.run(None, dict(zip(names, (np.pad(p, ((0, 0), (0, 630 - p.shape[1]), (0, 0))), np.pad(at, ((0, 0), (0, 630 - at.shape[1]), (0, 0)), constant_values=-1)))))[0]
    del s
    s = ort.InferenceSession(path, opts, providers=["CPUExecutionProvider"])
    new = [s.run(None, dict(zip(names, (p[:, o], at[:, o]))))[0] for p, at, o in given]
    cos = lambda a, b: (a * b).sum(1) / np.linalg.norm(a, axis=1) / np.linalg.norm(b, axis=1)
    for a, b in zip(old, new):
        assert a.shape == b.shape, (a.shape, b.shape)
        c = cos(a, b)
        print(f"{a.shape}: cosine to the untouched graph, least {c.min():.6f}, mean {c.mean():.6f}")
    print(f"filled up to 630 patches or not: {filled.shape}, least {cos(filled, old[2]).min():.6f}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--level", type=int, default=0, help="4: numbers of 8 bits while multiplying, faster and a little less exact")
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    export(args.source, args.out, args.level)
    if args.check:
        check(args.source, args.out)
    b = open(args.out, "rb").read()
    print(args.out, len(b), hashlib.sha256(b).hexdigest())


if __name__ == "__main__":
    main()
