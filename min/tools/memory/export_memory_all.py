#!/usr/bin/env python3
"""Writes memory.onnx again, now with room for pictures, videos and sounds between the words.

    python -I tools/memory/export_memory_all.py --model target/work/mochi/gemma2 --out target/work/mochi/all_onnx [--check]

In:  input_ids int64 [1, n], no padding
     features float32 [m, 512]: one row for each token <|image|> 258880, <|video|> 258884 or <|audio|> 258881,
     in the order of those tokens in input_ids, whatever their kind. m = 0 for words alone.
Out: sentence_embedding float32 [1, 768], length 1

export_memory.py makes the text graph, this one opens it up at three places: the features take the places of their
tokens, the turns are worked out for any length, and past 513 tokens the layers with a window look only 512 far.
"""
import argparse, hashlib, importlib.util, os

import numpy as np
import onnx
from onnx import TensorProto as T, helper as h, numpy_helper as nh

STANDS = (258880, 258884, 258881)  # picture, video, sound
WINDOW, WIDE, FULL = 512, 512, (5, 11, 17, 23)
LOWEST = float(np.finfo(np.float32).min)


def text_part():
    here = os.path.dirname(os.path.abspath(__file__))
    spec = importlib.util.spec_from_file_location("export_memory", os.path.join(here, "export_memory.py"))
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def open_up(source, path):
    model = onnx.load(path)
    g = model.graph
    old = onnx.load(source, load_external_data=False).graph
    data = {i.name: i for i in old.initializer if "inv_freq" in i.name}
    for i in data.values():
        onnx.external_data_helper.load_external_data_for_tensor(i, os.path.dirname(source)) if i.data_location == T.EXTERNAL else None
    nodes, init = [], []

    def const(name, a, kind):
        init.append(nh.from_array(np.asarray(a, kind), "all." + name))
        return "all." + name

    def op(kind, inputs, out, **attrs):
        nodes.append(h.make_node(kind, inputs, ["all." + out], name="all." + out, **attrs))
        return "all." + out

    i64, f32 = np.int64, np.float32
    none, one, flat = const("0", 0, i64), const("1", 1, i64), const("flat", [-1], i64)
    side, down = const("side", [1], i64), const("down", [0], i64)

    # The features behind the words in one list, then a number for each place.
    ids = op("Reshape", ["input_ids", flat], "ids")
    count = op("Size", ["input_ids"], "count")
    places = op("Range", [none, count, one], "places")
    marks = [op("Equal", [ids, const(f"token.{t}", t, i64)], f"is.{t}") for t in STANDS]
    mark = op("Or", [op("Or", marks[:2], "seen"), marks[2]], "mark")
    nth = op("CumSum", [op("Where", [mark, one, none], "ones"), none], "nth", exclusive=1)
    pick = op("Where", [mark, op("Add", [nth, count], "behind"), places], "pick")
    words = op("Reshape", ["embedded", const("rows", [-1, WIDE], i64)], "words")
    joined = op("Gather", [op("Concat", [words, "features"], "both", axis=0), pick], "picked", axis=0)
    joined = op("Unsqueeze", [joined, down], "joined")

    # Where a token stands.
    at = op("Cast", [places], "at", to=T.FLOAT)
    column = op("Unsqueeze", [at, side], "column")
    turns = {}
    for kind in ("full_attention", "sliding_attention"):
        turn = op("Mul", [column, const(kind, nh.to_array(data[f"model.rotary_emb.{kind}_inv_freq"]), f32)], kind + ".turn")
        turns[kind + ".cos"], turns[kind + ".sin"] = op("Cos", [turn], kind + ".cos"), op("Sin", [turn], kind + ".sin")

    # The window, twice below itself: these layers ask with two groups for each key.
    far = op("Abs", [op("Sub", [column, op("Unsqueeze", [at, down], "row")], "apart")], "far")
    near = op("LessOrEqual", [far, const("window", WINDOW, f32)], "near")
    window = op("Where", [near, const("open", 0, f32), const("shut", LOWEST, f32)], "mask")
    window = op("Concat", [window, window], "masks", axis=0)

    first = next(i for i, n in enumerate(g.node) if "embedded" in n.input)
    head, rest = list(g.node[:first]), []
    assert "embedded" in head[-1].output
    swap, windows = {"embedded": joined, **turns}, 0
    for n in g.node[first:]:
        n.input[:] = [swap.get(i, i) for i in n.input]
        rest.append(n)
        if n.op_type == "MatMul" and n.output[0].endswith("/attn/MatMul_qk/output_0"):
            layer = int(n.output[0].split("layers.")[1].split("/")[0])
            if layer not in FULL:
                out = f"all.scores.{layer}"
                rest.append(h.make_node("Add", [n.output[0], window], [out], name=out))
                swap[n.output[0]] = out
                windows += 1
    assert windows == 20, windows
    keep = [i for i in g.initializer if i.name not in turns]
    new = h.make_graph(head + nodes + rest, "memory", [g.input[0], h.make_tensor_value_info("features", T.FLOAT, ["m", WIDE])], list(g.output), keep + init)
    new = h.make_model(new, opset_imports=model.opset_import, producer_name="sol", ir_version=10)
    onnx.save(new, path)
    print("nodes:", len(new.graph.node))


def check(model, source, path, before, real):
    """Compares with the untouched graph, and writes what went in and came out for the check in rten."""
    import onnxruntime as ort
    from tokenizers import Tokenizer
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 3
    opts.enable_cpu_mem_arena = False
    t = Tokenizer.from_file(os.path.join(model, "tokenizer.json"))
    pic, vid, snd = [255999], 258882, [256000]
    say = lambda x: t.encode(x, add_special_tokens=False).ids
    picture = lambda k: pic + [STANDS[0]] * k + [vid]
    sound = lambda k: snd + [STANDS[2]] * k + [258883]
    film = lambda frames, k: sum((pic + [STANDS[1]] * k + [vid] for _ in range(frames)), [])
    keep = say("title: none | text: ")
    cases = [("words", keep + say("We watched the cricket final and India won.")), ("words, question", say("task: search result | query: mera phone chori ho gaya")),
             ("words, Tamil", keep + say("இன்று மழை பெய்தது, பள்ளிக்கு விடுமுறை.")), ("words, long", (keep + say("We walked up to the temple on the hill at sunrise. ") * 40)[:254]),
             ("picture", picture(256)), ("picture and words", keep + picture(120) + say("our dog on the beach")), ("sound", sound(125)), ("video, 3 pictures", film(3, 130)),
             ("sound, video, picture, mixed", sound(20) + film(2, 30) + say("and") + picture(40) + sound(7)), ("video, 6 pictures, past the window", film(6, 140)), ("video, 1100 long", film(8, 135))]
    rng = np.random.default_rng(5)
    ids = [np.array([[2] + c + [1]], np.int64) for _, c in cases]
    feats = [(rng.standard_normal((int(np.isin(i, STANDS).sum()), WIDE)) * 0.6).astype(np.float32) for i in ids]
    for f in real or []:
        x = np.load(f).astype(np.float32).reshape(-1, WIDE)
        cases.append(("real, " + os.path.basename(f), None)), feats.append(x)
        ids.append(np.array([[2] + (sound if "aud" in f or "hear" in f else picture)(len(x)) + [1]], np.int64))
    def split(i, f):
        kind = i[0][np.isin(i[0], STANDS)]
        return {n: f[kind == k] for n, k in zip(("image_features", "video_features", "audio_features"), STANDS)}
    def run(p, feed):
        s = ort.InferenceSession(p, opts, providers=["CPUExecutionProvider"])
        return [s.run(["sentence_embedding"], feed(i, f))[0][0] for i, f in zip(ids, feats)]
    was = run(source, lambda i, f: dict(input_ids=i, attention_mask=np.ones_like(i), **split(i, f)))
    now = run(path, lambda i, f: dict(input_ids=i, features=f))
    cos = lambda a, b: float(a @ b / np.linalg.norm(a) / np.linalg.norm(b))
    for (name, _), i, f, a, b in zip(cases, ids, feats, was, now):
        print(f"{name}: {i.size} tokens, {len(f)} features, cosine to the untouched graph {cos(a, b):.7f}, largest difference {np.abs(a - b).max():.2e}")
    if before:
        s = ort.InferenceSession(before, opts, providers=["CPUExecutionProvider"])
        for k in range(4):
            a = s.run(None, dict(input_ids=ids[k]))[0][0]
            print(f"{cases[k][0]}: to the text graph {cos(a, now[k]):.7f}, largest difference {np.abs(a - now[k]).max():.2e}")
    with open(os.path.join(os.path.dirname(path), "check.bin"), "wb") as o:
        for i, f, a in zip(ids, feats, was):
            o.write(np.array([i.size, len(f)], np.int64).tobytes() + i.tobytes() + f.tobytes() + a.astype(np.float32).tobytes())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--level", type=int, default=0, help="as in export_memory.py")
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--only-check", action="store_true")
    ap.add_argument("--before", help="the text graph to compare with")
    ap.add_argument("--real", nargs="*", help=".npy files with features of the other two graphs")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    source, path = os.path.join(args.model, "onnx", "model_q4.onnx"), os.path.join(args.out, "memory.onnx")
    if not args.only_check:
        text_part().export(source, path, args.level)
        open_up(source, path)
        b = open(path, "rb").read()
        print("memory.onnx", len(b), hashlib.sha256(b).hexdigest())
    if args.check or args.only_check:
        check(args.model, source, path, args.before, args.real)


if __name__ == "__main__":
    main()
