#!/usr/bin/env python3
"""Teaches google/functiongemma-270m-it to be Mochi, on an 8 GB graphics card (made for an RTX 4060 Mobile).

Grown out of train_mochi_4060m.py. What is different, and why:
- No example is cut. The old limit of 384 tokens is shorter than the fixed first part of every prompt.
- The word scores are worked out only where the model learns something. Over all places they need more memory than the card has.
- The old data holds one reply per language. It still teaches which animation fits, but its reply lines are left out of
  the lesson, except for languages that have no varied ones. Varied replies come from the v3 file, without its lines about penguins and couples.
- Half of the varied examples get earlier turns in front, and a memory with friends, as Sol sends them.
- Half of all examples come without the measured feeling: then the model has to find it from the words.
- The test uses messages that are not in the training part (985 of the old 1000 were).
- The weights are rounded to 4 bits while it learns, as in the file for Sol. Rounded only afterwards, much was lost.
- All layers learn, not a LoRA: the model is small enough. The word table stays as it is, so that rare languages keep theirs.

    python train_mochi.py --dataset mochi_brain_v2_dataset.jsonl.gz --varied mochi_brain_v3_varied.jsonl.gz --out mochi_out --minutes 60
"""
import argparse, gzip, json, math, os, random, re, time, zlib

import torch
from export_mochi import four_bits
from torch.utils.checkpoint import checkpoint
from transformers import AutoModelForCausalLM, AutoTokenizer

BASE = "google/functiongemma-270m-it"
MOST = 1400
FIRST = "<start_of_turn>user\n"
CALL_END = "<end_function_call>\n"
CALL = re.compile(r"<start_function_call>call:play_anim\{anim:<escape>([^<]+)<escape>,arousal:([-\d.]+),emotion_score:([-\d.]+),valence:([-\d.]+)\}<end_function_call>\n(.+)\n(.+?)<end_of_turn>", re.S)


class Rounded(torch.autograd.Function):
    """A weight as it will be in the file, 4 bits in blocks of 32; it learns as if it were not rounded."""
    @staticmethod
    def forward(ctx, w):
        b = w.view(w.shape[0], -1, 32)
        s = torch.gather(b, 2, b.abs().argmax(2, keepdim=True)) / -8
        s = torch.where(s == 0, torch.ones_like(s), s)
        return ((b / s).round_().clamp_(-8, 7) * s).view_as(w)

    @staticmethod
    def backward(ctx, g):
        return g


def rounded(model):
    """All layers work with rounded weights from the start, and the word table is the rounded one."""
    for name, m in model.named_modules():
        if isinstance(m, torch.nn.Linear) and name != "lm_head":
            m.forward = lambda x, m=m: torch.nn.functional.linear(x, Rounded.apply(m.weight), m.bias)
    table = model.get_input_embeddings().weight
    q, s = four_bits(table.data)
    q = torch.from_numpy(q)
    steps = torch.stack([q & 15, q >> 4], -1).view(table.shape[0], -1, 32).float() - 8
    table.data = (steps * torch.from_numpy(s)[..., None]).view(table.shape).to(table.device)


# Sol's pet is a rabbit and nobody in Sol is a couple: lines about penguins and pairs are left out.
UNFIT = re.compile(r"quack|waddle|penguin|feather|flipper|\bbeak|anniversar|couple|girlfriend|boyfriend|\bbabe\b|partner|husband|\bwife|lover|lovebird", re.I)
NAMES = "Asha Ravi Meera Kavin Priya Arjun Divya Rahul Sneha Karthik Ananya Vikram Lakshmi Imran Fatima Joseph Nila Dev Zoya Tara".split()
TIES = "friend,best friend,sister,brother,mother,father,cousin,colleague,classmate,flatmate,teacher".split(",")
EARLIER = ("had a long week at work", "is learning the guitar", "has an exam soon", "slept badly", "cooked dinner with the family", "went for a run", "moved to a new flat", "finished a big project", "watched a film", "is planning a trip")


def last_message(prompt):
    return prompt.rsplit("<start_of_turn>user\n", 1)[1].split("]\n")[-1].removesuffix("<end_of_turn>\n")


def plain(message):
    """Without the greeting in front, so that the same phrase counts as the same in every language."""
    return re.sub(r"^\S+( \S+)?[,،、] ?", "", message).strip().lower()


def usable(r):
    return not UNFIT.search(r["prompt"].split(FIRST, 1)[1] + r["target"])


def memory(rng):
    """The memory as Sol writes it: everybody the person knows, then what was talked about."""
    known = ", ".join(f"{n} ({rng.choice(TIES)})" for n in rng.sample(NAMES, rng.randint(1, 5)))
    return f"[MEMORY_CONSOLIDATED] Friends: {known}. Earlier: User {rng.choice(EARLIER)}; {rng.choice(EARLIER)}.\n"


def longer(row, by_lang, head, rng):
    """Puts up to four earlier turns in front, each with its own animation call, as a live chat has them."""
    turns = [row] if rng.random() < .5 else rng.sample(by_lang[row["lang"]], rng.randint(1, 4)) + [row]
    said = []
    for r in turns:
        user = r["prompt"].split(FIRST, 1)[1]
        said.append(FIRST + (user if len(turns) == 1 else user[user.index("[EMOTION_STATE"):]))
    if rng.random() < (.7 if len(turns) > 1 else .3):
        said[-1 if len(turns) == 1 else 0] = FIRST + memory(rng) + said[0][said[0].index("[EMOTION_STATE"):]
    prompt = head + "".join(u + r["target"].strip() + "\n" for u, r in zip(said, turns[:-1])) + said[-1]
    return {**row, "prompt": prompt}


def unmeasured(row, rng):
    """Without the numbers of the feeling, and at times without the language: Sol knows only the words that were
    written, so Mochi has to work the feeling out and say it in its call."""
    if rng.random() < .5:
        return row
    p = re.sub(r"(\[EMOTION_STATE lang=\S+) score=\S+ valence=\S+ arousal=[^\s\]]+", r"\1", row["prompt"])
    if rng.random() < .5:
        p = re.sub(r"\[EMOTION_STATE lang=\S+ ", "[EMOTION_STATE ", p)
    return {**row, "prompt": p}


def load(args, rng):
    old = [json.loads(l) for l in (gzip.open if args.dataset.endswith(".gz") else open)(args.dataset, "rt", encoding="utf-8")]
    head = old[0]["prompt"].split("<start_of_turn>user\n")[0]
    assert all(r["prompt"].startswith(head) for r in old), "one developer turn for all"
    every = [json.loads(l) for l in gzip.open(args.varied, "rt", encoding="utf-8")]
    new = [{**r, "say": True} for r in every if usable(r)]
    assert all(r["prompt"].startswith(head) for r in new), "the same developer turn in both files"
    print(f"{len(every) - len(new)} of {len(every)} varied examples do not fit Sol and are left out")
    written = {r["lang"] for r in new}
    test, train, test_new, train_new = [], [], [], []
    for r in new:
        (test_new if zlib.crc32((r["lang"] + plain(last_message(r["prompt"]))).encode()) % 100 < 6 else train_new).append(r)
    for r in old:
        r["lang"] = re.search(r"lang=(\S+)", r["prompt"].rsplit("[EMOTION_STATE", 1)[1]).group(1)
        r["say"] = r["lang"] not in written
        # Two phrases of a hundred are only for the test, in all languages.
        (test if zlib.crc32(plain(last_message(r["prompt"])).encode()) % 100 < 2 else train).append(r)
    rng.shuffle(test)
    rng.shuffle(test_new)
    by_lang = {}
    for r in train_new:
        by_lang.setdefault(r["lang"], []).append(r)
    return head, train, train_new, test[:400], [unmeasured(longer(r, by_lang, head, rng), rng) for r in test_new[:400]], by_lang


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dataset", required=True)
    ap.add_argument("--varied", required=True, help="mochi_brain_v3_varied.jsonl.gz")
    ap.add_argument("--out", default="mochi_out")
    ap.add_argument("--base-model", default=BASE)
    ap.add_argument("--minutes", type=float, default=60, help="learning time, without the tests")
    ap.add_argument("--batch-tokens", type=int, default=4000, help="most tokens at once; smaller when the memory runs out")
    ap.add_argument("--accum", type=int, default=6)
    ap.add_argument("--lr", type=float, default=1e-4)
    ap.add_argument("--new-share", type=float, default=.6, help="share of the examples that come from --varied")
    ap.add_argument("--tests", type=int, default=3)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    torch.manual_seed(7)
    rng = random.Random(7)
    torch.backends.cuda.matmul.allow_tf32 = True

    tok = AutoTokenizer.from_pretrained(args.base_model)
    head, old, new, test_old, test_new, by_lang = load(args, rng)
    head_ids = tok(head, add_special_tokens=False).input_ids
    print(f"fixed part {len(head_ids)} tokens | old {len(old)} | varied {len(new)} | tests {len(test_old)} + {len(test_new)}", flush=True)

    model = AutoModelForCausalLM.from_pretrained(args.base_model, dtype=torch.float32, attn_implementation="sdpa").cuda()
    model.config.use_cache = False
    table = model.get_input_embeddings().weight
    table.requires_grad_(False)
    rounded(model)
    learn = [p for p in model.parameters() if p.requires_grad]
    print(f"{sum(p.numel() for p in learn) / 1e6:.0f} of {sum(p.numel() for p in model.parameters()) / 1e6:.0f} million numbers learn", flush=True)
    opt = torch.optim.AdamW(learn, lr=args.lr, weight_decay=.01, betas=(.9, .98), fused=True)

    def wrong(h, want):
        return torch.nn.functional.cross_entropy((h @ table.T.to(h.dtype)).float(), want, reduction="sum")

    def ids(row):
        p = head_ids + tok(row["prompt"][len(head):], add_special_tokens=False).input_ids
        call_part, words = row["target"].strip().split(CALL_END)
        a = tok(call_part + CALL_END, add_special_tokens=False).input_ids
        b = tok(words, add_special_tokens=False).input_ids
        # "<start_of_turn>model\n" is given to the model later, so it is not learnt.
        given = len(tok("<start_of_turn>model\n", add_special_tokens=False).input_ids)
        lesson = [-100] * (len(p) + given) + a[given:] + (b if row["say"] else [-100] * len(b))
        return p + a + b, lesson

    def batches():
        """Examples of like length together, for ever."""
        while True:
            some = [ids(unmeasured(longer(rng.choice(new), by_lang, head, rng) if rng.random() < args.new_share else rng.choice(old), rng)) for _ in range(512)]
            some = sorted((s for s in some if len(s[0]) <= MOST), key=lambda s: len(s[0]))
            groups, group = [], []
            for s in some:
                if group and len(s[0]) * (len(group) + 1) > args.batch_tokens:
                    groups.append(group)
                    group = []
                group.append(s)
            groups.append(group)
            rng.shuffle(groups)
            yield from groups

    def test(rows, name):
        model.eval()
        model.config.use_cache = True
        fine = anim = exact = lines = 0
        said, shown = {}, []
        tok.padding_side = "left"
        for i in range(0, len(rows), 40):
            part = rows[i:i + 40]
            q = tok([r["prompt"] + "<start_of_turn>model\n" for r in part], return_tensors="pt", padding=True, add_special_tokens=False).to("cuda")
            with torch.no_grad(), torch.autocast("cuda", torch.bfloat16):
                g = model.generate(**q, max_new_tokens=130, do_sample=False, pad_token_id=tok.pad_token_id, eos_token_id=tok.convert_tokens_to_ids("<end_of_turn>"))
            for r, text in zip(part, tok.batch_decode(g[:, q.input_ids.shape[1]:], skip_special_tokens=False)):
                m, want = CALL.match(text), CALL.search(r["target"])
                shown.append((r, text.replace("<pad>", "")))
                if m:
                    fine += 1
                    anim += m[1] == want[1]
                    exact += m.groups()[1:4] == want.groups()[1:4]
                    said.setdefault(r["lang"], []).append((m[5], m[6]))
                    lines += max(len(m[5]), len(m[6])) <= 120
        n = len(rows)
        every = [s for v in said.values() for s in v]
        out = {"test": name, "right form": fine / n, "right animation": anim / n, "numbers copied": exact / n, "different replies": len(set(every)) / max(1, len(every)), "short lines": lines / n}
        print("TEST " + " | ".join(f"{k} {v:.1%}" if isinstance(v, float) else str(v) for k, v in out.items()), flush=True)
        model.config.use_cache = False
        model.train()
        return out, shown

    model.train()
    history, spent, step, loss_sum, words, last = [], 0.0, 0, 0.0, 0, time.time()
    source, tests_at = batches(), [args.minutes * (i + 1) / args.tests for i in range(args.tests)]
    # Every few minutes everything is kept, and running the same command again goes on from there.
    state_file, saved = os.path.join(args.out, "state.pt"), time.time()
    if os.path.exists(state_file):
        k = torch.load(state_file, map_location="cpu", weights_only=True)
        with torch.no_grad():
            for p, kept in zip(learn, k["learn"]):
                p.copy_(kept)
        opt.load_state_dict(k["opt"])
        step, spent, tests_at, history = k["step"], k["spent"], k["tests_at"], k["history"]
        rng.seed(step)
        del k
        print(f"goes on from step {step}, {spent / 60:.1f} min", flush=True)
        last = time.time()
    while tests_at:
        part = min(1.0, spent / 60 / args.minutes)
        lr = args.lr * min(1.0, (step + 1) / 100) * (.05 + .95 * .5 * (1 + math.cos(math.pi * part)))
        for g in opt.param_groups:
            g["lr"] = lr
        picked = [next(source) for _ in range(args.accum)]
        total = sum(sum(t != -100 for t in s[1]) for b in picked for s in b)
        for b in picked:
            long = max(len(s[0]) for s in b)
            x = torch.tensor([s[0] + [tok.pad_token_id] * (long - len(s[0])) for s in b], device="cuda")
            y = torch.tensor([s[1] + [-100] * (long - len(s[1])) for s in b], device="cuda")
            seen = torch.tensor([[1] * len(s[0]) + [0] * (long - len(s[0])) for s in b], device="cuda")
            with torch.autocast("cuda", torch.bfloat16):
                hidden = model.model(input_ids=x, attention_mask=seen).last_hidden_state
                at = y[:, 1:] != -100
                # Scores for 262,144 words at each place are large: a few places at a time, worked out again on the way back.
                loss = sum(checkpoint(wrong, h, w, use_reentrant=False) for h, w in zip(hidden[:, :-1][at].split(96), y[:, 1:][at].split(96))) / total
            loss.backward()
            loss_sum += loss.item()
        torch.nn.utils.clip_grad_norm_(learn, 1.0)
        opt.step()
        opt.zero_grad(set_to_none=True)
        step += 1
        words += 1
        spent, last = spent + time.time() - last, time.time()
        if step % 25 == 0 or step == 5:
            print(f"step {step} | {spent / 60:.1f} of {args.minutes:g} min | loss {loss_sum / words:.4f} | lr {lr:.1e} | {torch.cuda.max_memory_allocated() / 1e9:.1f} GB", flush=True)
            loss_sum = words = 0
        if time.time() - saved > 240:
            torch.save({"learn": [p.detach() for p in learn], "opt": opt.state_dict(), "step": step, "spent": spent, "tests_at": tests_at, "history": history}, state_file + ".new")
            os.replace(state_file + ".new", state_file)
            saved = last = time.time()
        if spent / 60 >= tests_at[0]:
            tests_at.pop(0)
            a, shown_a = test(test_old[:160], "phrases it never saw")
            b, shown_b = test(test_new[:200], "varied replies, new messages")
            history.append({"step": step, "minutes": round(spent / 60, 1), "old": a, "new": b})
            model.save_pretrained(os.path.join(args.out, "model"), safe_serialization=True)
            tok.save_pretrained(os.path.join(args.out, "model"))
            json.dump({"base": args.base_model, "history": history}, open(os.path.join(args.out, "report.json"), "w"), indent=2)
            with open(os.path.join(args.out, "answers.txt"), "w", encoding="utf-8") as f:
                for r, text in shown_b[:200] + shown_a[:60]:
                    f.write(f"--- {r['lang']} wanted {r['anim']}\n{r['prompt'][len(head):]}=> {text}\n")
            last = time.time()


if __name__ == "__main__":
    main()
