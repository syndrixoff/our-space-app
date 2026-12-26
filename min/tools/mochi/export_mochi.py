#!/usr/bin/env python3
"""Writes the trained Mochi as one ONNX file with 4-bit weights that Sol's Rust engine (rten) and onnxruntime both run.

    python export_mochi.py --model mochi_out/model --out mochi_onnx

In:  input_ids [1, n], past_key_values.{i}.key/value [1, 1, past, 256]
Out: logits [1, 262144] of the last place, present.{i}.key/value
The word table is stored once and used at both ends, so the file is a quarter of the usual size.
"""
import argparse, json, os, re, struct, sys

import numpy as np
import onnx
import torch
from onnx import TensorProto as T, helper as h, numpy_helper as nh
from safetensors.torch import load_file

BLOCK = 32
LONGEST = 4096


def four_bits(w, tries=24):
    """Rows of w in blocks of 32 as 4-bit steps around 8. Of several step sizes the one with the least error is taken."""
    rows, n = w.shape
    assert n % BLOCK == 0
    parts, scales = [], []
    for some in w.split(16384):
        b = some.reshape(len(some), n // BLOCK, BLOCK)
        top = torch.gather(b, 2, b.abs().argmax(2, keepdim=True))
        best = torch.full_like(top, float("inf"))
        scale = torch.ones_like(top)
        for k in range(tries):
            s = top / -8 * (1.0 - k * .022)
            s = torch.where(s == 0, torch.ones_like(s), s)
            err = ((torch.round(b / s).clamp(-8, 7) * s - b) ** 2).sum(2, keepdim=True)
            scale, best = torch.where(err < best, s, scale), torch.minimum(err, best)
        q = (torch.round(b / scale).clamp(-8, 7) + 8).to(torch.uint8)
        parts.append((q[..., ::2] | (q[..., 1::2] << 4)).cpu().numpy())
        scales.append(scale[..., 0].cpu().numpy().astype(np.float32))
    return np.concatenate(parts), np.concatenate(scales)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--device", default="cpu")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    c = json.load(open(os.path.join(args.model, "config.json")))
    dim, heads, kv, size, layers = c["hidden_size"], c["num_attention_heads"], c["num_key_value_heads"], c["head_dim"], c["num_hidden_layers"]
    assert c["query_pre_attn_scalar"] == size and not c["use_bidirectional_attention"]
    dev = args.device
    w = {k: v.float().to(dev) for k, v in load_file(os.path.join(args.model, "model.safetensors")).items()}
    nodes, init = [], []

    def const(name, a):
        init.append(nh.from_array(np.asarray(a), name))
        return name

    def op(kind, inputs, out, domain="", outputs=None, **attrs):
        nodes.append(h.make_node(kind, inputs, outputs or [out], name=out, domain=domain, **attrs))
        return out

    MS = "com.microsoft"

    def linear(x, name, out):
        m = w[name + ".weight"]
        q, s = four_bits(m, 1)  # one try, as in the training: the model has learnt with exactly these steps
        return op("MatMulNBits", [x, const(name + ".steps", q), const(name + ".scale", s)], out, MS, K=m.shape[1], N=m.shape[0], bits=4, block_size=BLOCK, accuracy_level=4)

    def norm(x, name, out):
        return op("SimplifiedLayerNormalization", [x, const(name, (1 + w[name + ".weight"]).cpu().numpy())], out, axis=-1, epsilon=c["rms_norm_eps"])

    # The table: packed rows are fetched and unpacked here, and multiplied as they are at the end.
    table = w["model.embed_tokens.weight"]
    q, s = four_bits(table)
    const("table.q4", q), const("table.scale", s)
    op("Gather", ["table.q4", "input_ids"], "rows.packed", axis=0)
    op("Cast", ["rows.packed"], "rows.both", to=T.FLOAT)
    op("Mul", ["rows.both", const("sixteenth", np.float32(1 / 16))], "rows.shifted")
    op("Floor", ["rows.shifted"], "rows.high")
    op("Mul", ["rows.high", const("sixteen", np.float32(16))], "rows.high16")
    op("Sub", ["rows.both", "rows.high16"], "rows.low")
    op("Unsqueeze", ["rows.low", const("last", np.array([-1], np.int64))], "rows.low1")
    op("Unsqueeze", ["rows.high", "last"], "rows.high1")
    op("Concat", ["rows.low1", "rows.high1"], "rows.pairs", axis=-1)
    op("Reshape", ["rows.pairs", const("blocks", np.array([1, -1, dim // BLOCK, BLOCK], np.int64))], "rows.blocks")
    op("Sub", ["rows.blocks", const("eight", np.float32(8))], "rows.signed")
    op("Gather", ["table.scale", "input_ids"], "rows.scale", axis=0)
    op("Unsqueeze", ["rows.scale", "last"], "rows.scale1")
    op("Mul", ["rows.signed", "rows.scale1"], "rows.values")
    op("Reshape", ["rows.values", const("flat", np.array([1, -1, dim], np.int64))], "rows.flat")
    x = op("Mul", ["rows.flat", const("root", np.float32(dim ** .5))], "embedded")

    # How long everything is, for the attention.
    op("Shape", ["input_ids"], "now.shape", start=1, end=2)
    op("Shape", ["past_key_values.0.key"], "past.shape", start=2, end=3)
    op("Add", ["now.shape", "past.shape"], "whole64")
    op("Cast", ["whole64"], "whole1", to=T.INT32)
    op("Squeeze", ["whole1", const("first", np.array([0], np.int64))], "whole")
    op("Sub", ["whole1", const("one32", np.array([1], np.int32))], "seqlens")
    ropes = c.get("rope_parameters") or {"full_attention": {"rope_theta": c["rope_theta"]}, "sliding_attention": {"rope_theta": c["rope_local_base_freq"]}}
    for kind, rope in ropes.items():
        assert rope.get("rope_type", "default") == "default"
        turn = np.outer(np.arange(LONGEST), 1 / rope["rope_theta"] ** (np.arange(0, size, 2) / size))
        const(kind + ".cos", np.cos(turn).astype(np.float32)), const(kind + ".sin", np.sin(turn).astype(np.float32))
    const("by.head", np.array([1, -1, heads, size], np.int64)), const("q.flat", np.array([1, -1, heads * size], np.int64))

    ins, outs = [h.make_tensor_value_info("input_ids", T.INT64, [1, "n"])], [h.make_tensor_value_info("logits", T.FLOAT, [1, c["vocab_size"]])]
    for i, kind in enumerate(c["layer_types"]):
        m, o = f"model.layers.{i}.", f"l{i}."
        y = norm(x, m + "input_layernorm", o + "in")
        q = op("Reshape", [linear(y, m + "self_attn.q_proj", o + "q"), "by.head"], o + "q4")
        q = op("Reshape", [norm(q, m + "self_attn.q_norm", o + "qn"), "q.flat"], o + "qf")
        k = norm(linear(y, m + "self_attn.k_proj", o + "k"), m + "self_attn.k_norm", o + "kn")
        assert kv == 1
        v = linear(y, m + "self_attn.v_proj", o + "v")
        extra = {} if kind == "full_attention" else {"local_window_size": c["sliding_window"]}
        op("GroupQueryAttention", [q, k, v, f"past_key_values.{i}.key", f"past_key_values.{i}.value", "seqlens", "whole", kind + ".cos", kind + ".sin"], o + "att", MS,
           outputs=[o + "att", f"present.{i}.key", f"present.{i}.value"], num_heads=heads, kv_num_heads=kv, do_rotary=1, rotary_interleaved=0, **extra)
        x = op("Add", [x, norm(linear(o + "att", m + "self_attn.o_proj", o + "o"), m + "post_attention_layernorm", o + "pa")], o + "mid")
        y = norm(x, m + "pre_feedforward_layernorm", o + "pf")
        g = op("FastGelu", [linear(y, m + "mlp.gate_proj", o + "gate")], o + "gelu", MS)
        y = op("Mul", [g, linear(y, m + "mlp.up_proj", o + "up")], o + "gated")
        x = op("Add", [x, norm(linear(y, m + "mlp.down_proj", o + "down"), m + "post_feedforward_layernorm", o + "po")], o + "out")
        for part in ("key", "value"):
            ins.append(h.make_tensor_value_info(f"past_key_values.{i}.{part}", T.FLOAT, [1, kv, "past", size]))
            outs.append(h.make_tensor_value_info(f"present.{i}.{part}", T.FLOAT, [1, kv, "whole", size]))
    # Only the last place is asked for: the others would cost a second on a phone.
    x = op("Gather", [x, const("end", np.int64(-1))], "at.end", axis=1)
    x = norm(x, "model.norm", "final")
    op("MatMulNBits", [x, "table.q4", "table.scale"], "logits", MS, K=dim, N=c["vocab_size"], bits=4, block_size=BLOCK, accuracy_level=4)

    g = h.make_graph(nodes, "mochi", ins, outs, init)
    model = h.make_model(g, opset_imports=[h.make_opsetid("", 18), h.make_opsetid(MS, 1)], producer_name="sol", ir_version=10)
    path = os.path.join(args.out, "mochi.onnx")
    onnx.save(model, path)
    print(f"{path} {os.path.getsize(path) / 1e6:.0f} MB")
    words(args.model, args.out)


def words(model, out):
    """The word list for Sol in one small file: for each number whether it is a mark such as <end_of_turn>, when it is
    put together from two parts (the lowest first), and its bytes."""
    t = json.load(open(os.path.join(model, "tokenizer.json"), encoding="utf-8"))
    vocab = t["model"]["vocab"]
    by_id = {i: s for s, i in vocab.items()}
    by_id.update({a["id"]: a["content"] for a in t["added_tokens"]})
    rank = {}
    for i, m in enumerate(t["model"]["merges"]):
        rank.setdefault(vocab["".join(m if isinstance(m, list) else m.split(" "))], i)
    marks = {a["id"] for a in t["added_tokens"] if a["content"][0] in "<["}
    n = max(by_id) + 1
    with open(os.path.join(out, "mochi-words.bin"), "wb") as f:
        f.write(struct.pack("<I", n))
        for i in range(n):
            b = by_id.get(i, "").encode()
            f.write(struct.pack("<BIH", int(i in marks), rank.get(i, 0xFFFFFFFF), len(b)) + b)
    print(f"{n} words, {len(marks)} marks")


if __name__ == "__main__":
    main()
