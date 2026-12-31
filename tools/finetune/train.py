"""Tunes one model on Mochi's talks with LoRA and writes the whole model back in its own file layout.

    CUDA_VISIBLE_DEVICES=0 python train.py omni|vl450|vl16|vl2|lfm17 DATA_DIR OUT_DIR

DATA_DIR holds finetune_{train,validation,test,facts}.jsonl (data/couples), made with the prompt the app sends. Every answer after
the first `fixed` messages is one example: the prompt up to it as the phone sends it, and the answer to learn. Only the
language layers change; what sees and hears stays as it was. The loss on the validation couple is taken twice a round, and the best
state is kept. Before and after tuning the model answers every held-out question, and the checkable ones are counted (ask.py).
"""
import json, math, random, sys, time
from pathlib import Path

import torch
import transformers
from huggingface_hub import snapshot_download
from peft import LoraConfig, get_peft_model
from peft.utils import get_peft_model_state_dict, set_peft_model_state_dict
from safetensors import safe_open
from safetensors.torch import save_file

sys.path.insert(0, str(Path(__file__).parent))
from ask import passed

KIND, DATA, OUT = sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3])
# Where convert.py's recipe pins a revision, this is the same one.
REPO, LOADER, REVISION = {
    "omni": ("LiquidAI/LFM3-Omni-2B", "AutoModelForMultimodalLM", None),
    "vl450": ("LiquidAI/LFM2.5-VL-450M", "AutoModelForImageTextToText", "fc6221ca597f3315e4f82fc2df606783267b34ba"),
    "vl16": ("LiquidAI/LFM2.5-VL-1.6B", "AutoModelForImageTextToText", "919fde3d022e3f90a4716006f993938ee8c2eb97"),
    "vl2": ("LiquidAI/LFM3-VL-2B", "AutoModelForImageTextToText", "f83d2b0a2296aaa277f394990a9b8b949ddf9691"),
    "lfm17": ("LiquidAI/LFM3-1.7B", "AutoModelForCausalLM", "40ebe0aa6662c9d40389c2f5d565b6a2c6aebacd"),
}[KIND]
RANK, ALPHA, RATE, ROUNDS, GROUP = 16, 32, {"vl450": 2e-4}.get(KIND, 1e-4), 4, 8
LEAVES = {"q_proj", "k_proj", "v_proj", "o_proj", "in_proj", "out_proj", "w1", "w2", "w3"}
NOT_LANGUAGE = ("vision", "audio", "depth", "codec", "projector", "lm_head", "embed")
random.seed(7); torch.manual_seed(7)
OUT.mkdir(parents=True, exist_ok=True)
say = lambda *a: print(f"[{KIND} {time.strftime('%H:%M:%S')}]", *a, flush=True)

folder = Path(snapshot_download(REPO, revision=REVISION))
tok = transformers.AutoTokenizer.from_pretrained(folder, trust_remote_code=True)


def load(dtype):
    model = getattr(transformers, LOADER).from_pretrained(folder, dtype=dtype, trust_remote_code=True).to("cuda")
    names = [n for n, m in model.named_modules() if isinstance(m, torch.nn.Linear) and n.split(".")[-1] in LEAVES and not any(w in n for w in NOT_LANGUAGE)]
    assert names, "no language layers found"
    model.requires_grad_(False)
    model = get_peft_model(model, LoraConfig(r=RANK, lora_alpha=ALPHA, lora_dropout=0.05, bias="none", target_modules=names))
    for p in model.parameters():
        if p.requires_grad: p.data = p.data.float()
    return model, names


def prompt(messages):
    return tok.apply_chat_template(messages, tokenize=False, add_generation_prompt=True, enable_thinking=False)


def examples(split):
    out = []
    for line in open(DATA / f"finetune_{split}.jsonl", encoding="utf-8"):
        talk = json.loads(line)
        for i in range(talk["fixed"], len(talk["messages"])):
            if talk["messages"][i]["role"] != "assistant": continue
            asked = tok(prompt(talk["messages"][:i]), add_special_tokens=False)["input_ids"]
            answer = tok(talk["messages"][i]["content"] + "<|im_end|>", add_special_tokens=False)["input_ids"]
            out.append((asked, answer, talk["messages"][:i], talk["messages"][i]["content"]))
    return out


def loss_of(model, asked, answer):
    ids = torch.tensor([asked + answer], device="cuda")
    with torch.autocast("cuda", dtype=DTYPE, enabled=DTYPE != torch.float32):
        logits = model(input_ids=ids, attention_mask=torch.ones_like(ids)).logits
    return torch.nn.functional.cross_entropy(logits[0, len(asked) - 1:-1].float(), ids[0, len(asked):])


def check(model, rows):
    model.eval()
    with torch.inference_mode():
        n = sum(len(r[1]) for r in rows)
        return sum(loss_of(model, r[0], r[1]).item() * len(r[1]) for r in rows) / n


def answers(model, rows):
    model.eval()
    end = tok.convert_tokens_to_ids("<|im_end|>")
    more = {"generation_mode": "text"} if KIND == "omni" else {}
    said = []
    for asked, _, _, _ in rows:
        ids = torch.tensor([asked], device="cuda")
        with torch.inference_mode(), torch.autocast("cuda", dtype=DTYPE, enabled=DTYPE != torch.float32):
            out = model.generate(input_ids=ids, attention_mask=torch.ones_like(ids), max_new_tokens=80, do_sample=False, eos_token_id=end, pad_token_id=end, **more)
        said.append(tok.decode((out if torch.is_tensor(out) else out.sequences)[0, len(asked):], skip_special_tokens=True).strip())
    return said


train, validation, test = examples("train"), examples("validation"), examples("test")
checks = [json.loads(line) for line in open(DATA / "finetune_facts.jsonl", encoding="utf-8")]
facts = [(tok(prompt(c["messages"]), add_special_tokens=False)["input_ids"], None, c["messages"], None) for c in checks]
say(f"{len(train)} answers to learn, {len(validation)} to check, {len(test)} held out; longest {max(len(a) + len(b) for a, b, *_ in train)} tokens")
say("end of a prompt:", repr(prompt(train[0][2])[-120:]))

# The quickest number type that works on this card: T4 has no native bfloat16.
best_type = None
for DTYPE in (torch.bfloat16, torch.float32):
    try:
        model, names = load(DTYPE)
        for go in range(3):
            if go == 1: began = time.time()
            loss = loss_of(model, *max(train, key=lambda r: len(r[0]) + len(r[1]))[:2]); loss.backward()
        took = (time.time() - began) / 2
        model.zero_grad()
        say(f"{DTYPE}: loss {loss.item():.3f}, {took:.2f} s a step, {torch.cuda.max_memory_allocated() / 1e9:.1f} GB")
        if math.isfinite(loss.item()) and (best_type is None or took < best_type[1]): best_type = (DTYPE, took)
    except Exception as why:
        say(f"{DTYPE} does not work: {type(why).__name__} {str(why)[:300]}")
    model = None; loss = None
    torch.cuda.empty_cache(); torch.cuda.reset_peak_memory_stats()
DTYPE = best_type[0]
model, names = load(DTYPE)
say(f"using {DTYPE}, {len(names)} layers, e.g. {names[0]}")

report = {"model": REPO, "before": {"validation": check(model, validation), "test": check(model, test)}, "rounds": []}
before, knew = answers(model, test), answers(model, facts)
report["before"]["facts"] = sum(map(passed, checks, knew))
say("before", report["before"], f"facts of {len(checks)}")
params = [p for p in model.parameters() if p.requires_grad]
opt = torch.optim.AdamW(params, lr=RATE, weight_decay=0.01)
steps = ROUNDS * math.ceil(len(train) / GROUP)
plan = torch.optim.lr_scheduler.LambdaLR(opt, lambda s: min(1, (s + 1) / 15) * (0.5 + 0.5 * math.cos(math.pi * min(1, s / steps))))
best, since = (report["before"]["validation"], None), 0
for half in range(2 * ROUNDS):
    if half % 2 == 0: random.shuffle(train)
    middle = len(train) // GROUP // 2 * GROUP
    part = train[middle:] if half % 2 else train[:middle]
    model.train(); total = 0
    for i in range(0, len(part), GROUP):
        group = part[i:i + GROUP]
        for asked, answer, *_ in group:
            loss = loss_of(model, asked, answer) / len(group); loss.backward(); total += loss.item() * len(group)
        torch.nn.utils.clip_grad_norm_(params, 1.0); opt.step(); plan.step(); opt.zero_grad()
    now = check(model, validation)
    report["rounds"].append({"round": (half + 1) / 2, "train": total / len(part), "validation": now})
    say(f"round {(half + 1) / 2}: train {total / len(part):.3f}, validation {now:.3f}")
    since += 1
    if now < best[0]: best, since = (now, {k: v.detach().cpu().clone() for k, v in get_peft_model_state_dict(model).items()}), 0
    elif since >= 3: break
assert best[1] is not None, "tuning never helped"
set_peft_model_state_dict(model, best[1])
report["after"] = {"validation": check(model, validation), "test": check(model, test)}
after, knows = answers(model, test), answers(model, facts)
report["after"]["facts"] = sum(map(passed, checks, knows))
say("after", report["after"], f"facts of {len(checks)}")
(OUT / "report.json").write_text(json.dumps(report, indent=1))
with open(OUT / "answers.jsonl", "w", encoding="utf-8") as f:
    for (_, _, messages, wanted), a, b in zip(test, before, after):
        f.write(json.dumps({"system": messages[0]["content"][-500:], "said": messages[-1]["content"], "written": wanted, "before": a, "after": b}, ensure_ascii=False) + "\n")
with open(OUT / "facts.jsonl", "w", encoding="utf-8") as f:
    for c, a, b in zip(checks, knew, knows):
        f.write(json.dumps({"said": c["messages"][-1]["content"], "before": a, "right_before": passed(c, a), "after": b, "right_after": passed(c, b)}, ensure_ascii=False) + "\n")

# Into the original file, name by name, so the converters find what they expect.
state = {k: v.float() for k, v in best[1].items()}
source = next(folder.glob("model.safetensors"))
tensors, changed = {}, 0
with safe_open(source, "pt") as f:
    keys, meta = set(f.keys()), f.metadata()
    tied = {}
    for name in names:
        a, b = (next(v for k, v in state.items() if k.endswith(f"{name}.lora_{x}.weight")) for x in "AB")
        found = [k for k in keys if k == f"{name}.weight"] or [k for k in keys if name.endswith(k.removesuffix(".weight").split("language_model.")[-1]) or k.endswith(name.split("language_model.")[-1] + ".weight")]
        found = [k for k in found if not any(w in k for w in NOT_LANGUAGE)]
        assert len(found) == 1, (name, found)
        tied[found[0]] = (b @ a) * (ALPHA / RANK)
    for key in f.keys():
        t = f.get_tensor(key)
        if key in tied:
            assert tied[key].shape == t.shape, key
            t = (t.float() + tied[key]).to(t.dtype); changed += 1
        tensors[key] = t
assert changed == len(names), (changed, len(names))
save_file(tensors, OUT / "model.safetensors", metadata=meta)
say(f"wrote {OUT}/model.safetensors, {changed} layers changed")
