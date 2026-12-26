#!/usr/bin/env python3
"""Writes the text part of EmbeddingGemma 2 as one ONNX file that Sol's Rust engine (rten) and onnxruntime both run.

    python -I tools/memory/export_memory.py --model target/work/mochi/gemma2 --out target/work/mochi/memory_onnx [--check]

In:  input_ids int64 [1, n], n from 1 to 256, no padding. Text: <bos> words <eos>, as the tokenizer does it.
Out: sentence_embedding float32 [1, 768], length 1
Text to keep: "title: none | text: ...". Text to search with: "task: search result | query: ...".

rten has no zero points for 4-bit weights, so w = (q - zp) * s is taken apart per block of 32:
x·w = x·(q - 8)s + (sum of x over the block)·(8 - zp)s. That is exact. The pictures, video, sound and the mask are left out.
"""
import argparse, hashlib, importlib.util, os

import numpy as np
import onnx
from onnx import TensorProto as T, helper as h, numpy_helper as nh

BLOCK, LONGEST = 32, 512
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
    nodes, init, same = [], {}, {}

    def const(name, a):
        init[name] = nh.from_array(np.ascontiguousarray(a) if np.ndim(a) else np.asarray(a), name)
        return name

    def op(kind, inputs, out, domain="", outputs=None, **attrs):
        nodes.append(h.make_node(kind, inputs, outputs or [out], name=out, domain=domain, **attrs))
        return out

    # The table of words: packed rows are fetched and unpacked with a small list of all 256 bytes.
    look = next(n for n in g.node if n.op_type == "GatherBlockQuantized")
    table, scale, zero = get(look.input[0]), get(look.input[2]), get(look.input[3])
    dim = scale.shape[1] * BLOCK
    assert table.shape[1] == dim // 2 and zero.shape[1] == scale.shape[1] // 2
    const("byte.halves", halves(np.arange(256, dtype=np.uint8)[:, None]).astype(np.float32))
    for name, a, shape in (("steps", table, [1, -1, dim // BLOCK, BLOCK]), ("zero", zero, [1, -1, dim // BLOCK, 1])):
        op("Gather", [const(f"table.{name}", a), "input_ids"], f"rows.{name}.packed", axis=0)
        op("Cast", [f"rows.{name}.packed"], f"rows.{name}.index", to=T.INT32)
        op("Gather", ["byte.halves", f"rows.{name}.index"], f"rows.{name}.pairs", axis=0)
        op("Reshape", [f"rows.{name}.pairs", const(f"shape.{name}", np.array(shape, np.int64))], f"rows.{name}")
    op("Gather", [const("table.scale", scale), "input_ids"], "rows.scale", axis=0)
    op("Unsqueeze", ["rows.scale", const("last", np.array([-1], np.int64))], "rows.scale1")
    op("Sub", ["rows.steps", "rows.zero"], "rows.signed")
    op("Mul", ["rows.signed", "rows.scale1"], "rows.values")
    op("Reshape", ["rows.values", const("shape.flat", np.array([1, -1, dim], np.int64))], "embedded")
    same["/model/multimodal_merge/Reshape_embeds/output_0"] = "embedded"

    # Where a word stands, worked out once.
    for kind in ("full_attention", "sliding_attention"):
        turn = np.arange(LONGEST, dtype=np.float32)[:, None] * get(f"model.rotary_emb.{kind}_inv_freq")
        same[f"/model/rotary_emb/{kind}/Cos/output_0"] = const(kind + ".cos", np.cos(turn))
        same[f"/model/rotary_emb/{kind}/Sin/output_0"] = const(kind + ".sin", np.sin(turn))

    now = lambda name: same.get(name, name)
    start = next(i for i, n in enumerate(g.node) if n.name.startswith("/model/ple/"))
    zeros = []
    for n in g.node[start:]:
        out = n.output[0]
        if n.op_type in ("Shape", "Gather", "Unsqueeze", "Concat"):
            assert "attention_mask" in out or "attention_bias" in out or "/pooling/" in out, out
            continue
        # Without padding, and shorter than the window of 512, nothing is masked: the sum and the two shapes around it go.
        if n.op_type == "Add" and out.endswith("/attn/Add_bias/output_0"):
            assert "attention_bias" in n.input[1]
            scores = made_by[n.input[0]]
            assert scores.op_type == "Reshape" and nodes[-1].output[0] == scores.output[0]
            nodes.pop()
            same[out] = now(scores.input[0])
            continue
        if n.op_type == "Reshape" and out.endswith("/attn/probs/Reshape/output_0"):
            same[out] = now(n.input[0])
            continue
        if out.startswith("/model/pooling/"):
            continue
        if out == "sentence_embedding":
            break
        if n.op_type == "MatMulNBits":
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
                op("Reshape", [x, const(f"shape.blocks.{a['K']}", np.array([1, -1, a["K"] // BLOCK, BLOCK], np.int64))], out + ".blocks")
                op("ReduceSum", [out + ".blocks", "last"], out + ".sums", keepdims=0)
                op("MatMul", [out + ".sums", const(name + ".more", more)], out + ".more")
                op("Add", [out + ".even", out + ".more"], out)
            continue
        for i in n.input:
            if i in held and i not in init:
                init[i] = held[i]
        n = onnx.NodeProto.FromString(n.SerializeToString())
        n.input[:] = [now(i) for i in n.input]
        nodes.append(n)
    op("ReduceMean", ["last_hidden_state", const("words", np.array([1], np.int64))], "mean", keepdims=0)
    op("ReduceL2", ["mean", "last"], "length", keepdims=1)
    op("Div", ["mean", "length"], "sentence_embedding")

    # Drop what nobody uses.
    needed, kept = {"sentence_embedding"}, []
    for n in reversed(nodes):
        if needed & set(n.output):
            kept.append(n), needed.update(n.input)
    init = [i for name, i in init.items() if name in needed]
    known = {i.name for i in init} | {"input_ids", ""} | {o for n in kept for o in n.output}
    assert not needed - known, needed - known
    new = h.make_graph(kept[::-1], "memory", [h.make_tensor_value_info("input_ids", T.INT64, [1, "n"])],
                       [h.make_tensor_value_info("sentence_embedding", T.FLOAT, [1, 768])], init)
    new = h.make_model(new, opset_imports=[h.make_opsetid("", 21), h.make_opsetid(MS, 1)], producer_name="sol", ir_version=10)
    onnx.save(new, path)
    print(f"zero points that are not 8: {np.mean(zeros):.1%}, nodes: {len(kept)}")


def words(model, out):
    """The word list, written by the same function as Mochi's."""
    here = os.path.dirname(os.path.abspath(__file__))
    spec = importlib.util.spec_from_file_location("export_mochi", os.path.join(here, "..", "mochi", "export_mochi.py"))
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    m.words(model, out)
    os.replace(os.path.join(out, "mochi-words.bin"), os.path.join(out, "memory-words.bin"))


TALKS = """Today I failed my maths exam and cried in the bus.|My sister Anu had a baby girl this morning.|We planted tomatoes and chillies on the balcony.|My boss shouted at me in front of everybody.|I cooked fish curry for the first time and it was tasty.
The doctor said my blood sugar is too high.|Our dog Bruno ran away and came back after two hours.|I bought a second-hand bicycle to ride to work.|Grandfather died last night. I miss him so much.|I got the job in Bengaluru! I start in June.
The rain flooded our street and the power was out all night.|I had a fight with Ravi about money.|We watched the cricket final and India won.|I cannot sleep, I lie awake until three.|My flight to Delhi was cancelled because of fog.
I started learning the guitar, my fingers hurt.|My phone was stolen at the railway station.|Mum's birthday is on 4 March, she likes yellow roses.|I am afraid of the dentist appointment on Friday.|I finished reading a thick novel about the sea.
The neighbours play loud music every night.|I ran five kilometres without a stop.|The washing machine broke and there was water everywhere.|My friend Meera is moving to Canada.|I am allergic to peanuts, my face swelled up.
We painted the bedroom light blue.|I lost my wallet with all my cards.|The baby took her first steps today.|I gave a talk before two hundred people and my voice shook.|We walked up to the temple on the hill at sunrise.
My laptop crashed and my thesis is gone.|I stopped smoking a week ago.|The landlord raises the rent from next month.|I found a small kitten under the car.|My knee hurts since I fell from the stairs.
I voted for the first time.|We ate ice cream at the beach until midnight.|My brother will marry in December.|I feel lonely in this new city.|The car did not start, the battery was dead.""".replace("\n", "|").split("|")
ASKS = [("I did badly in a test", 0), ("a newborn in the family", 1), ("what do I grow at home?", 2), ("trouble with my manager", 3), ("am I diabetic?", 5), ("the pet went missing", 6), ("someone in the family passed away", 8), ("new work in another city", 9),
        ("insomnia", 13), ("travel plans fell through", 14), ("learning a musical instrument", 15), ("a thief took my mobile", 16), ("what gift for my mother?", 17), ("which food is dangerous for me?", 24), ("quit cigarettes", 31), ("wedding", 37), ("public speaking nerves", 28),
        ("मेरा फ़ोन चोरी हो गया था", 16), ("मुझे रात को नींद नहीं आती", 13), ("दादाजी की मौत", 8), ("மாடியில் என்ன செடி வைத்தேன்?", 2), ("என் அண்ணன் திருமணம் எப்போது?", 37), ("எனக்கு எந்த உணவு ஒவ்வாமை?", 24),
        ("mera phone chori ho gaya", 16), ("mujhe neend nahi aati", 13), ("enakku thookam varala", 13), ("naan exam la fail aayitten", 0), ("maths paper kharab gaya", 0)]
OTHERS = ["आज मौसम बहुत अच्छा है और हम पार्क गए।", "मेरी बहन कल दिल्ली से आ रही है।", "मुझे अपने दोस्त की बहुत याद आती है।", "माँ ने आज खीर बनाई।", "இன்று மழை பெய்தது, பள்ளிக்கு விடுமுறை.", "என் தம்பி கிரிக்கெட் விளையாடப் போனான்.", "அம்மா இன்று தோசை செய்தார்.", "நான் சென்னைக்கு ரயிலில் போகிறேன்.",
          "aaj office mein bahut kaam tha yaar", "naalaikku amma veetukku porom", "kal match dekhne chalein kya?", "romba tired ah iruku, thoongaporen"]


def check(model, source, path):
    import onnxruntime as ort
    from tokenizers import Tokenizer
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 4
    t = Tokenizer.from_file(os.path.join(model, "tokenizer.json"))
    ask, keep = "task: search result | query: ", "title: none | text: "
    texts = [keep + x for x in TALKS] + [ask + a for a, _ in ASKS] + [keep + x for x in OTHERS]
    texts.append(keep + " ".join(TALKS))  # a long one
    ids = [np.array([t.encode(x).ids[:256]], np.int64) for x in texts]
    print(f"{len(ids)} texts, {min(i.size for i in ids)} to {max(i.size for i in ids)} words; first numbers {ids[0][0, :5]}, last {ids[0][0, -1]}")
    none = np.zeros((0, 512), np.float32)
    s = ort.InferenceSession(source, opts, providers=["CPUExecutionProvider"])
    old = np.concatenate([s.run(["sentence_embedding"], dict(input_ids=i, attention_mask=np.ones_like(i), image_features=none, video_features=none, audio_features=none))[0] for i in ids])
    del s
    s = ort.InferenceSession(path, opts, providers=["CPUExecutionProvider"])
    new = np.concatenate([s.run(None, dict(input_ids=i))[0] for i in ids])
    one = s.run(None, dict(input_ids=ids[0][:, :1]))[0]
    cos = (old * new).sum(1) / np.linalg.norm(old, axis=1) / np.linalg.norm(new, axis=1)
    print(f"cosine to the untouched graph: least {cos.min():.6f}, mean {cos.mean():.6f}; length {np.linalg.norm(new, axis=1).min():.6f} to {np.linalg.norm(new, axis=1).max():.6f}; one word: {one.shape}")
    n = len(TALKS)
    for name, v in (("untouched", old), ("ours", new)):
        close = v[n:n + len(ASKS)] @ v[:n].T
        right = np.array([a for _, a in ASKS])
        order = (-close).argsort(1)
        rest = close.copy()
        rest[np.arange(len(right)), right] = -1
        print(f"{name}: right one first {(order[:, 0] == right).sum()} of {len(ASKS)}, in the first three {(order[:, :3] == right[:, None]).any(1).sum()}; right one {close[np.arange(len(right)), right].min():.3f} to {close[np.arange(len(right)), right].max():.3f}, best wrong one {rest.max(1).mean():.3f} on average, {rest.max():.3f} at most")
        for k in np.flatnonzero(order[:, 0] != right):
            print("   missed:", ASKS[k][0], "->", TALKS[order[k, 0]])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--level", type=int, default=0, help="4: numbers of 8 bits while multiplying, faster and a little less exact")
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    source, path = os.path.join(args.model, "onnx", "model_q4.onnx"), os.path.join(args.out, "memory.onnx")
    export(source, path, args.level)
    words(args.model, args.out)
    if args.check:
        check(args.model, source, path)
    for f in ("memory.onnx", "memory-words.bin"):
        b = open(os.path.join(args.out, f), "rb").read()
        print(f, len(b), hashlib.sha256(b).hexdigest())


if __name__ == "__main__":
    main()
