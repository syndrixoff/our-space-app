#!/usr/bin/env python3
"""Writes the speech network of inworld/voice-isolator-v1.5 as one ONNX file for src/ai/isolate.rs (rten).

    python -I tools/voice/export_isolator.py --head head.bin --speech speech.bin --out isolator.onnx

head.bin: the first 150344 bytes of denoiser.safetensors; speech.bin: its bytes 57092952 to 313285495.

rten has no Scan, and a recurrence unrolled into nodes keeps every step: that made the older export slow and
large. So the file holds the steps between the recurrences, each with inputs and outputs of its own, and Rust
does the recurrences and decides how much goes through at a time:

  enc   enc.spec [n, 1025, 2], who [1]              -> enc.out [n, 46, 512]
  for I = 0 2 4 6, attention along time (P = t) or across the bands (P = f):
        bI.P.in [rows, long, 512], for t also cos, sin [long, 32]   -> bI.P.q, .k, .v
        bI.P.some_q, .all_k, .all_v, for t also .some_v             -> bI.P.heard [rows * some, 512], to be added
        bI.P.mid [n, 512]                                           -> bI.P.out
  for I = 1 3 5, Mamba, D = f or b (forwards, backwards):
        bI.P.D.in [n, 512] -> .wide [n, 2048];  .u [n, 1024] -> .delta [n, 1024], .bc [n, 32];  .y [n, 1024] -> .out [n, 512]
        bI.P.D.own [22, 1024] from nothing: 16 rows of the recurrence, 4 of the convolution, its bias, and what goes past
        bI.P.both [n, 1024], bI.P.mid [n, 512]                      -> bI.P.out
  dec   dec.in [n, 46, 512], dec.spec               -> dec.out [n, 1025, 2]

The large weights are 8-bit numbers (of which 7 bits are used), one step size for each output; the numbers going in are rounded while running.
"""
import argparse, hashlib, json, re, struct

import numpy as np
import onnx
from onnx import TensorProto as T, helper as h, numpy_helper as nh

SPEECH = ("band_embedding", "blocks.", "denoise_decoder.", "encoders.", "policy_embedding.")


def read(head, speech):
    b = open(head, "rb").read()
    size = struct.unpack("<Q", b[:8])[0]
    listed = {k: v for k, v in json.loads(b[8:8 + size]).items() if k.startswith(SPEECH)}
    first = min(v["data_offsets"][0] for v in listed.values())
    data = np.memmap(speech, np.uint8, "r")
    out = {}
    for k, v in listed.items():
        assert v["dtype"] == "F32"
        a, z = v["data_offsets"]
        out[k] = np.frombuffer(data[a - first:z - first].tobytes(), "<f4").reshape(v["shape"])
    return out


class Maker:
    def __init__(self, w, bits, plain):
        self.w, self.top, self.plain = w, 2 ** (bits - 1) - 1, plain
        self.nodes, self.init, self.ins, self.outs, self.n = [], {}, [], [], 0

    def const(self, name, a):
        self.init.setdefault(name, nh.from_array(np.ascontiguousarray(a) if np.ndim(a) else np.asarray(a), name))
        return name

    def op(self, kind, *inputs, out=None, outs=1, **attrs):
        self.n += 1
        names = [out] if out else [f"n{self.n}.{i}" for i in range(outs)]
        self.nodes.append(h.make_node(kind, list(inputs), names, name=f"{kind}.{self.n}", **attrs))
        return names[0] if outs == 1 else names

    def input(self, name, shape, kind=T.FLOAT):
        self.ins.append(h.make_tensor_value_info(name, kind, shape))
        return name

    def output(self, name, value, shape):
        self.outs.append(h.make_tensor_value_info(name, T.FLOAT, shape))
        return self.op("Identity", value, out=name)

    def ints(self, *v):
        return self.const("i." + ".".join(map(str, v)), np.array(v, np.int64))

    def num(self, v):
        return self.const(f"f.{v}", np.float32(v))

    def linear(self, x, name, weight=None, bias=None):
        weight = weight or name + ".weight"
        w = self.w[weight].T
        if any(re.search(p, name) for p in self.plain):
            y = self.op("MatMul", x, self.const(weight, w))
        else:
            step = np.maximum(np.abs(w).max(0), 1e-9).astype("f4") / self.top
            q, qs, qz = self.op("DynamicQuantizeLinear", x, outs=3)
            i = self.op("MatMulInteger", q, self.const(weight + ".q", np.round(w / step).astype("i1")), qz)
            y = self.op("Mul", self.op("Cast", i, to=T.FLOAT), self.op("Mul", qs, self.const(weight + ".step", step)))
        bias = bias or name + ".bias"
        return self.op("Add", y, self.const(bias, self.w[bias])) if bias in self.w else y

    def norm(self, x, name):
        return self.op("LayerNormalization", x, self.const(name + ".weight", self.w[name + ".weight"]), self.const(name + ".bias", self.w[name + ".bias"]), axis=-1, epsilon=1e-5)

    def attention(self, stage, name, time):
        x = self.input(stage + ".in", ["n", "long", 512])
        x = self.norm(x, name + ".norm1")
        if time:
            qkv = self.linear(x, name + ".attn.qkv")
        else:
            qkv = self.linear(x, name + ".self_attn", name + ".self_attn.in_proj_weight", name + ".self_attn.in_proj_bias")
        parts = [self.op("Transpose", self.op("Reshape", p, self.ints(0, 0, 8, 64)), perm=[0, 2, 1, 3]) for p in self.op("Split", qkv, self.ints(512, 512, 512), outs=3, axis=-1)]
        if time:
            for i in (0, 1):
                a, b = self.op("Split", parts[i], self.ints(32, 32), outs=2, axis=-1)
                mul = lambda p, q: self.op("Mul", p, q)
                parts[i] = self.op("Concat", self.op("Sub", mul(a, "cos"), mul(b, "sin")), self.op("Add", mul(a, "sin"), mul(b, "cos")), axis=-1)
        q, k, v = parts
        self.output(stage + ".q", self.op("Mul", q, self.num(0.125)), ["n", 8, "long", 64])
        self.output(stage + ".k", self.op("Transpose", k, perm=[0, 1, 3, 2]), ["n", 8, 64, "long"])
        self.output(stage + ".v", v, ["n", 8, "long", 64])
        q, k, v = self.input(stage + ".some_q", ["n", 8, "some", 64]), self.input(stage + ".all_k", ["n", 8, 64, "long"]), self.input(stage + ".all_v", ["n", 8, "long", 64])
        y = self.op("MatMul", self.op("Softmax", self.op("MatMul", q, k), axis=-1), v)
        if time:  # what a frame says to itself is taken out
            v = self.input(stage + ".some_v", ["n", 8, "some", 64])
            own = self.op("ReduceSum", self.op("Mul", y, v), self.ints(-1), keepdims=1)
            size = self.op("Max", self.op("ReduceSum", self.op("Mul", v, v), self.ints(-1), keepdims=1), self.num(1e-6))
            y = self.op("Sub", y, self.op("Mul", self.op("Div", own, size), v))
        y = self.op("Reshape", self.op("Transpose", y, perm=[0, 2, 1, 3]), self.ints(-1, 512))
        self.output(stage + ".heard", self.linear(y, name + (".attn.proj" if time else ".self_attn.out_proj")), ["n", 512])

    def transformer(self, stage, name, time):
        self.attention(stage, name, time)
        x = self.input(stage + ".mid", ["n", 512])
        up, down = (".ffn.0", ".ffn.3") if time else (".linear1", ".linear2")
        y = self.linear(self.op("Gelu", self.linear(self.norm(x, name + ".norm2"), name + up)), name + down)
        self.output(stage + ".out", self.op("Add", x, y), ["n", 512])

    def mamba(self, stage, name):
        for d, side in (("f", "forward_blocks"), ("b", "backward_blocks")):
            p, at = f"{name}.{side}", f"{stage}.{d}"
            self.output(at + ".wide", self.linear(self.input(at + ".in", ["n", 512]), p + ".in_proj"), ["n", 2048])
            dt, bc = self.op("Split", self.linear(self.input(at + ".u", ["n", 1024]), p + ".x_proj"), self.ints(32, 32), outs=2, axis=-1)
            self.output(at + ".delta", self.op("Softplus", self.linear(dt, p + ".dt_proj")), ["n", 1024])
            self.output(at + ".bc", bc, ["n", 32])
            self.output(at + ".out", self.linear(self.input(at + ".y", ["n", 1024]), p + ".out_proj"), ["n", 512])
            own = [-np.exp(self.w[p + ".A_log"].T), self.w[p + ".conv1d.weight"][:, 0].T, self.w[p + ".conv1d.bias"][None], self.w[p + ".D"][None]]
            self.output(at + ".own", self.const(p + ".own", np.concatenate(own).astype("f4")), [22, 1024])
        both, x = self.input(stage + ".both", ["n", 1024]), self.input(stage + ".mid", ["n", 512])
        self.output(stage + ".out", self.op("Add", x, self.norm(self.linear(both, name + ".output_proj"), name + ".norm")), ["n", 512])


def build(w, path, bits, plain):
    m = Maker(w, bits, plain)
    sizes = [w[f"encoders.{i}.0.weight"].size // 2 for i in range(46)]
    ends = np.cumsum([0] + sizes)
    assert ends[-1] == 1025
    who = m.input("who", [1], T.INT32)
    m.input("cos", ["long", 32]), m.input("sin", ["long", 32])

    spec = m.input("enc.spec", ["n", 1025, 2])
    pieces = m.op("Split", m.op("Reshape", spec, m.ints(0, 2050)), m.ints(*[2 * s for s in sizes]), outs=46, axis=1)
    tokens = [m.op("Unsqueeze", m.linear(m.norm(p, f"encoders.{i}.0"), f"encoders.{i}.1"), m.ints(1)) for i, p in enumerate(pieces)]
    policy = m.op("Gather", m.const("policy", w["policy_embedding.weight"]), who, axis=0)
    x = m.op("Add", m.op("Concat", *tokens, axis=1), m.const("bands", w["band_embedding"]))
    m.output("enc.out", m.op("Add", x, policy), ["n", 46, 512])

    for i in range(7):
        kind = "mamba" if i % 2 else "transformer"
        for part, name in (("t", "time"), ("f", "freq" if i % 2 else "band")):
            where = (f"b{i}.{part}", f"blocks.{i}.{name}_{kind}")
            m.mamba(*where) if i % 2 else m.transformer(*where, part == "t")

    x, spec = m.input("dec.in", ["n", 46, 512]), m.input("dec.spec", ["n", 1025, 2])
    # The decoder is told "speech" the same way for both choices of who.
    grow = (w["denoise_decoder.condition.weight"][:, 0] + w["denoise_decoder.condition.bias"]).astype("f4")
    scale, shift = m.const("grow", grow[:512]), m.const("shift", grow[512:])
    x = m.op("Add", m.op("Mul", x, m.op("Add", scale, m.num(1.0))), shift)
    raw = []
    for i, part in enumerate(m.op("Split", x, m.ints(*[1] * 46), outs=46, axis=1)):
        head = f"denoise_decoder.heads.{i}"
        y = m.op("Gelu", m.linear(m.norm(m.op("Squeeze", part, m.ints(1)), head + ".0"), head + ".1"))
        raw.append(m.op("Reshape", m.linear(y, head + ".3"), m.ints(0, sizes[i], 4)))
    mask, rest = m.op("Split", m.op("Tanh", m.op("Concat", *raw, axis=1)), m.ints(2, 2), outs=2, axis=-1)
    a, b = m.op("Split", m.op("Mul", mask, m.num(2.0)), m.ints(1, 1), outs=2, axis=-1)
    re, im = m.op("Split", spec, m.ints(1, 1), outs=2, axis=-1)
    mul = lambda p, q: m.op("Mul", p, q)
    turned = m.op("Concat", m.op("Sub", mul(re, a), mul(im, b)), m.op("Add", mul(re, b), mul(im, a)), axis=-1)
    length = lambda v: m.op("Sqrt", m.op("ReduceSum", mul(v, v), m.ints(-1), keepdims=1))
    rest = mul(m.op("Div", rest, m.op("Max", length(rest), m.num(1.0))), mul(length(spec), m.num(0.5)))
    m.output("dec.out", m.op("Add", spec, m.op("Add", turned, rest)), ["n", 1025, 2])

    used = {i for n in m.nodes for i in n.input}
    g = h.make_graph(m.nodes, "isolator", m.ins, m.outs, [v for k, v in m.init.items() if k in used])
    model = h.make_model(g, opset_imports=[h.make_opsetid("", 20)], producer_name="sol", ir_version=10)
    onnx.checker.check_model(model)
    onnx.save(model, path)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--head", required=True)
    ap.add_argument("--speech", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--bits", type=int, default=7, help="8 is a little closer, but goes wrong on PCs without 8-bit dot products")
    ap.add_argument("--plain", default=r"encoders,heads\..*\.3$", help="patterns of the layers that keep full numbers; 'blocks,encoders,heads' for all")
    a = ap.parse_args()
    build(read(a.head, a.speech), a.out, a.bits, a.plain.split(","))
    b = open(a.out, "rb").read()
    print(a.out, len(b), hashlib.sha256(b).hexdigest())
