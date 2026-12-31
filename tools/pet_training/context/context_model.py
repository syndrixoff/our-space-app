"""Fine-tune the top of multilingual MiniLM on ordered, fictional dialogues."""
import hashlib
import json
import random
import re
import shutil
import urllib.request
import zipfile
from collections import defaultdict
from pathlib import Path

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
from safetensors.torch import load_file, save_file
from sklearn.metrics import f1_score, confusion_matrix
from tokenizers import Tokenizer
from transformers import BertModel

REPO = "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2"
REV = "e8f8c211226b894fcb81acc59f3b34ba3efd5f42"
FILES = {
    "config.json": "6300193cb75e01cf80c96decef7187dfb33094d97cc1490b7ead6ff134476e4e",
    "model.safetensors": "eaa086f0ffee582aeb45b36e34cdd1fe2d6de2bef61f8a559a1bbc9bd955917b",
    "tokenizer.json": "2c3387be76557bd40970cec13153b3bbf80407865484b209e655e5e4729076b8",
}
MOODS = ["cheerful", "loving", "low", "neutral", "tense"]
TARGETS = ["none", "external", "partner"]
SEED = 374
DEVICE = "cuda" if torch.cuda.is_available() else "cpu"


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def weights(folder):
    folder.mkdir(exist_ok=True, parents=True)
    for name, expected in FILES.items():
        path = folder / name
        if path.exists() and digest(path) == expected:
            continue
        tmp = path.with_suffix(".partial")
        for attempt in range(3):
            try:
                with urllib.request.urlopen(f"https://huggingface.co/{REPO}/resolve/{REV}/{name}", timeout=150) as src:
                    with tmp.open("wb") as dest:
                        shutil.copyfileobj(src, dest)
                if digest(tmp) != expected:
                    raise ValueError("Checksum mismatch for " + name)
                tmp.replace(path)
                break
            except OSError:
                if attempt == 2:
                    raise


def encode(tok, text):
    # Canonical roles depend on first appearance, never the couple's identities.
    turns = re.findall(r"(?:^| )([ab]): (.*?)(?= [ab]: |$)", text)
    if not turns:
        raise ValueError("Missing speaker boundary")
    ids, last = [], []
    for speaker, body in turns:
        role = "A" if speaker == turns[0][0] else "B"
        turn = tok.encode(role + ": " + body, add_special_tokens=False).ids
        ids.extend(turn + [tok.token_to_id("</s>")])
        last = [0] * (len(ids) - len(turn) - 1) + [1] * len(turn) + [0]
    return [tok.token_to_id("<s>")] + ids[-127:], [0] + last[-127:]


class Context(nn.Module):
    def __init__(self, layers):
        super().__init__()
        self.layers = layers
        self.norm = nn.LayerNorm(768)
        self.dropout = nn.Dropout(0.18)
        self.mood = nn.Linear(768, len(MOODS))
        self.target = nn.Linear(768, len(TARGETS))

    def forward(self, x, mask, final):
        bias = (~mask[:, None, None, :]).to(x.dtype) * -10000
        for layer in self.layers:
            x = layer(x, attention_mask=bias)[0]

        def pool(m):
            return (x * m.unsqueeze(-1)).sum(1) / m.sum(1, keepdim=True).clamp_min(1)

        h = self.dropout(self.norm(torch.cat([pool(mask), pool(final)], dim=-1)))
        return self.mood(h), self.target(h)


def setup(folder):
    torch.manual_seed(SEED)
    if DEVICE == "cpu":
        torch.set_num_threads(3)
    weights(folder)
    tokenizer = Tokenizer.from_file(str(folder / "tokenizer.json"))
    tokenizer.no_truncation()
    tokenizer.no_padding()
    bert = BertModel.from_pretrained(str(folder), local_files_only=True, add_pooling_layer=False,
                                     attn_implementation="eager")
    upper = Context(bert.encoder.layer[8:]).to(DEVICE)
    bert.encoder.layer = bert.encoder.layer[:8]
    bert.config.num_hidden_layers = 8
    return tokenizer, bert.requires_grad_(False).eval().to(DEVICE), upper


@torch.no_grad()
def cache(tok, base, rows):
    # Frozen token states only for this run's fictional examples.
    tokens = [encode(tok, row["text"]) for row in rows]
    order = sorted(range(len(rows)), key=lambda i: len(tokens[i][0]))
    states = [None] * len(rows)
    for start in range(0, len(order), 16):
        part = order[start:start + 16]
        width = max(len(tokens[i][0]) for i in part)
        ids = torch.full((len(part), width), tok.token_to_id("<pad>"), dtype=torch.long)
        mask = torch.zeros_like(ids)
        for k, i in enumerate(part):
            seq = tokens[i][0]
            ids[k, :len(seq)] = torch.tensor(seq)
            mask[k, :len(seq)] = 1
        x = base(input_ids=ids.to(DEVICE), attention_mask=mask.to(DEVICE)).last_hidden_state.cpu()
        for k, i in enumerate(part):
            states[i] = x[k, :len(tokens[i][0])].clone(), torch.tensor(tokens[i][1], dtype=torch.bool)
    return states


def batch(states, idx):
    pad = nn.utils.rnn.pad_sequence
    x, final = zip(*(states[i] for i in idx))
    mask = [torch.ones_like(f) for f in final]
    return tuple(pad(seq, batch_first=True).to(DEVICE) for seq in (x, mask, final))


def batches(rows, epoch):
    groups = defaultdict(list)
    for i, r in enumerate(rows):
        groups[r["family"], r["language"]].append(i)
    groups = list(groups.values())
    random.Random(SEED + epoch).shuffle(groups)
    buf = []
    for group in groups:
        if buf and len(buf) + len(group) > 24:
            yield buf
            buf = []
        buf.extend(group)
    if buf:
        yield buf


def objective(pred, examples):
    mood, target = pred
    y = torch.tensor([MOODS.index(r["mood"]) for r in examples], device=DEVICE)
    loss = F.cross_entropy(mood, y, label_smoothing=0.03)
    # Only supervised target annotations count. Low mood alone does not imply external stress.
    known = [i for i, r in enumerate(examples) if r.get("target")]
    if known:
        t = torch.tensor([TARGETS.index(examples[i]["target"]) for i in known], device=DEVICE)
        loss = loss + 0.25 * F.cross_entropy(target[known], t)
    # Distinguish both sides of a matched contrast even with many shared words.
    pairs = [(i, j) for i, a in enumerate(examples) for j, b in enumerate(examples)
             if i < j and a["family"] == b["family"] and a["language"] == b["language"]
             and a["mood"] != b["mood"]]
    if pairs:
        a, b = (torch.tensor(v, device=DEVICE) for v in zip(*pairs))
        delta = mood[a] - mood[b]
        ar = torch.arange(len(a), device=DEVICE)
        loss = loss + 0.2 * F.softplus(1 - delta[ar, y[a]] + delta[ar, y[b]]).mean()
    return loss


@torch.no_grad()
def predict(net, states):
    net.eval()
    outputs = [net(*batch(states, range(k, min(k + 16, len(states))))) for k in range(0, len(states), 16)]
    return tuple(torch.cat(part).softmax(-1).cpu().numpy() for part in zip(*outputs))


def metrics(rows, guesses):
    gold = np.array([r["mood"] for r in rows])
    pred = np.asarray(guesses)
    assert pred.shape == gold.shape
    fight = gold == "tense"
    warm = np.isin(gold, MOODS[:2])
    happy = np.isin(pred, MOODS[:2])
    return dict(n=len(rows), correct=int(sum(pred == gold)),
                macro_f1=round(float(f1_score(gold, pred, labels=MOODS, average="macro", zero_division=0)), 5),
                conflicts=int(sum(fight)), detected=int(sum(fight & (pred == "tense"))),
                false_tense=int(sum(~fight & (pred == "tense"))), positive_on_conflict=int(sum(fight & happy)),
                warm=int(sum(warm)), warm_recognized=int(sum(warm & happy)),
                confusion=confusion_matrix(gold, pred, labels=MOODS).tolist())


def fit(rows, folder, out, epochs=7):
    out.mkdir(parents=True, exist_ok=True)
    train = [r for r in rows if r["fold"] != 3]
    dev = [r for r in rows if r["fold"] == 3]
    assert not {r["family"] for r in train} & {r["family"] for r in dev}
    assert not {r["text"].casefold() for r in train} & {r["text"].casefold() for r in dev}
    print(DEVICE, len(train), "training,", len(dev), "development", flush=True)
    tok, base, net = setup(folder)
    print(sum(p.numel() for p in net.parameters()), "trainable parameters", flush=True)
    tr = cache(tok, base, train)
    dv = cache(tok, base, dev)
    del base
    top = [p for name, p in net.named_parameters() if not name.startswith("layers.")]
    opt = torch.optim.AdamW([dict(params=net.layers.parameters(), lr=3e-5), dict(params=top, lr=8e-4)])
    best, history = -1, []
    path = out / "context.safetensors"
    for epoch in range(epochs):
        net.train()
        for ids in batches(train, epoch):
            opt.zero_grad(set_to_none=True)
            loss = objective(net(*batch(tr, ids)), [train[i] for i in ids])
            loss.backward()
            torch.nn.utils.clip_grad_norm_(net.parameters(), 1, error_if_nonfinite=True)
            opt.step()
        probs, _ = predict(net, dv)
        report = metrics(dev, [MOODS[i] for i in probs.argmax(1)])
        history.append(report)
        print("Epoch", epoch + 1, "development macro F1", report["macro_f1"], flush=True)
        if report["macro_f1"] > best:
            best = report["macro_f1"]
            best_epoch = epoch + 1
            save_file(net.state_dict(), str(path))
            best_probs = probs
    net.load_state_dict(load_file(str(path)))
    p, t = predict(net, dv)
    np.testing.assert_allclose(p, best_probs, atol=1e-5)
    info = dict(base=REPO, revision=REV, hashes=FILES, trainable_layers=[8, 9, 10, 11], labels=MOODS,
                targets=TARGETS, seed=SEED, selected_epoch=best_epoch, development=history,
                training_rows=len(train), dev_rows=len(dev), torch=torch.__version__, device=DEVICE,
                data_sha256=hashlib.sha256(json.dumps(rows, sort_keys=True).encode()).hexdigest(),
                weights_sha256=digest(path), dev_mood_probabilities=p.tolist(), dev_target_probabilities=t.tolist())
    summary = out / "metrics.json"
    summary.write_text(json.dumps(info, indent=2), encoding="utf-8")
    dest = out / "Mochi-Context.zip"
    with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED) as z:
        for file in (summary, path):
            z.write(file, file.name)
    print("Selected epoch", best_epoch, "using development macro F1 only")
    return dest
