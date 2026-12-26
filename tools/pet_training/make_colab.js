// Builds mochi_brain_colab.ipynb: a Google Colab notebook that trains Mochi's brain (Qwen2.5-1.5B-Instruct + LoRA)
// on train.jsonl and turns it into the phone's GGUF file. The training data and the reply grammar are packed inside,
// so the notebook is the only file to upload. Run after the training set changes:
//   node tools/pet_training/make_colab.js
const fs = require("fs");
const path = require("path");
const zlib = require("zlib");

const here = __dirname;
const train = fs.readFileSync(path.join(here, "train.jsonl"));
const prompt = JSON.parse(fs.readFileSync(path.join(here, "../../app/src/main/assets/pet/pet_prompt.json"), "utf8"));
const rows = train.toString("utf8").trim().split("\n").length;
const data64 = zlib.gzipSync(train, { level: 9 }).toString("base64");
const grammar64 = Buffer.from(prompt.grammar_gbnf, "utf8").toString("base64");

const md = (text) => ({ cell_type: "markdown", metadata: {}, source: lines(text) });
const code = (text) => ({ cell_type: "code", execution_count: null, metadata: {}, outputs: [], source: lines(text) });
function lines(text) {
  const all = text.replace(/^\n/, "").replace(/\n$/, "").split("\n");
  return all.map((l, i) => (i < all.length - 1 ? l + "\n" : l));
}

const cells = [
  md(`
# Mochi's brain: training

Trains Mochi's AI brain for the Pocket Calc app: **Qwen2.5-1.5B-Instruct** taught with **${rows} example moments**
(her own lines for every event, plus the chat's mood), then made into the file the phone runs:
\`pet-brain-1.5b-q4_k_m.gguf\` (about 1 GB).

**How to run**
1. *Runtime → Change runtime type → T4 GPU* (it should already be selected), then *Runtime → Run all*.
2. Near the end it asks to connect your Google Drive: allow it. The finished file goes to *My Drive → mochi_brain*.
3. Takes about 40-60 minutes on the free T4. Keep this tab open.

Nothing personal is in here: every name in the examples is made up.
`),
  md(`## 1. Check the GPU`),
  code(`
import torch, subprocess
assert torch.cuda.is_available(), "No GPU: Runtime > Change runtime type > T4 GPU, then run again."
print(torch.cuda.get_device_name(0), "|", round(torch.cuda.get_device_properties(0).total_memory / 2**30, 1), "GB")
print(subprocess.run(["nvidia-smi", "--query-gpu=name,memory.used,memory.total", "--format=csv"], capture_output=True, text=True).stdout)
`),
  md(`## 2. Install`),
  code(`
!pip install -q peft accelerate
import transformers, peft
print("transformers", transformers.__version__, "| peft", peft.__version__, "| torch", torch.__version__)
`),
  md(`## 3. The examples (packed inside this notebook)`),
  code(`
import base64, gzip, json
DATA_B64 = "${data64}"
GRAMMAR = base64.b64decode("${grammar64}").decode("utf-8")
rows = [json.loads(l) for l in gzip.decompress(base64.b64decode(DATA_B64)).decode("utf-8").splitlines() if l.strip()]
held_out = rows[::25]                      # kept aside to check her on moments she never saw
train_rows = [r for i, r in enumerate(rows) if i % 25 != 0]
print(len(rows), "moments:", len(train_rows), "to learn from,", len(held_out), "kept aside")
print("Example reply:", rows[0]["messages"][2]["content"])
`),
  md(`## 4. Load the base model and add LoRA`),
  code(`
from transformers import AutoTokenizer, AutoModelForCausalLM
from peft import LoraConfig, get_peft_model

MODEL_ID = "Qwen/Qwen2.5-1.5B-Instruct"
tok = AutoTokenizer.from_pretrained(MODEL_ID)
IM_END = tok.convert_tokens_to_ids("<|im_end|>")

def prompt_of(row):
    # Exactly the app's format (PetBrain.prompt): system, user, then the assistant turn left open.
    system, user = row["messages"][0]["content"], row["messages"][1]["content"]
    return f"<|im_start|>system\\n{system}<|im_end|>\\n<|im_start|>user\\n{user}<|im_end|>\\n<|im_start|>assistant\\n"

def encode(row):
    p = tok(prompt_of(row), add_special_tokens=False)["input_ids"]
    a = tok(row["messages"][2]["content"] + "<|im_end|>", add_special_tokens=False)["input_ids"]
    return {"input_ids": p + a, "labels": [-100] * len(p) + a}   # she only learns her reply, not the input

train_set = [encode(r) for r in train_rows]
eval_set = [encode(r) for r in held_out]
print("Longest example:", max(len(e["input_ids"]) for e in train_set + eval_set), "tokens")

model = AutoModelForCausalLM.from_pretrained(MODEL_ID, torch_dtype=torch.float32, device_map={"": 0})
model.config.use_cache = False
model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
model.enable_input_require_grads()
model = get_peft_model(model, LoraConfig(
    r=16, lora_alpha=32, lora_dropout=0.05, task_type="CAUSAL_LM",
    target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
))
model.print_trainable_parameters()
`),
  md(`## 5. Train (about 15-25 minutes)`),
  code(`
import math
from transformers import Trainer, TrainingArguments

def collate(batch):
    n = max(len(b["input_ids"]) for b in batch)
    return {
        "input_ids": torch.tensor([b["input_ids"] + [tok.pad_token_id] * (n - len(b["input_ids"])) for b in batch]),
        "labels": torch.tensor([b["labels"] + [-100] * (n - len(b["labels"])) for b in batch]),
        "attention_mask": torch.tensor([[1] * len(b["input_ids"]) + [0] * (n - len(b["input_ids"])) for b in batch]),
    }

steps = math.ceil(len(train_set) / 16) * 3   # batches of 8 x 2, three times through
args = TrainingArguments(                     # only settings every recent transformers version accepts
    output_dir="out", num_train_epochs=3, per_device_train_batch_size=8, gradient_accumulation_steps=2,
    per_device_eval_batch_size=8, learning_rate=2e-4, lr_scheduler_type="cosine", warmup_steps=max(1, steps // 20),
    weight_decay=0.0, fp16=True, logging_steps=10, eval_strategy="epoch", save_strategy="no",
    report_to="none", remove_unused_columns=False, seed=42,
)
trainer = Trainer(model=model, args=args, train_dataset=train_set, eval_dataset=eval_set, data_collator=collate)
trainer.train()
print("Loss on the moments she never saw:", round(trainer.evaluate()["eval_loss"], 3))
`),
  md(`## 6. Try her on moments she never saw`),
  code(`
model.eval()
model.config.use_cache = True
for row in held_out[:12]:
    user = json.loads(row["messages"][1]["content"])
    ids = tok(prompt_of(row), return_tensors="pt", add_special_tokens=False).to("cuda")
    with torch.no_grad():
        out = model.generate(**ids, max_new_tokens=80, do_sample=True, temperature=0.8, top_p=0.9,
                             eos_token_id=IM_END, pad_token_id=tok.pad_token_id)
    said = tok.decode(out[0][ids["input_ids"].shape[1]:], skip_special_tokens=True)
    ev = user["event"]
    print(f'{ev["type"]} by {ev["by"]}, {user["time"]}' + (f', chat {user["chat"]}' if "chat" in user else ""), "| names:", user.get("names"))
    print("   her brain:", said)
    print("   example:  ", row["messages"][2]["content"], "\\n")
`),
  md(`## 7. Make the phone file (GGUF, Q4_K_M)

Uses llama.cpp **b13605**, the same version the app runs, so the file is sure to load. Building it takes about 5-10 minutes.`),
  code(`
merged = model.merge_and_unload()
merged.save_pretrained("merged")   # safetensors by default
tok.save_pretrained("merged")
del merged, model, trainer
torch.cuda.empty_cache()
print("Merged model saved.")
`),
  code(`
!git clone -q --depth 1 --branch b13605 https://github.com/ggml-org/llama.cpp
!pip install -q ./llama.cpp/gguf-py sentencepiece
!cmake -S llama.cpp -B llama.cpp/build -DLLAMA_CURL=OFF -DGGML_NATIVE=ON > /dev/null
!cmake --build llama.cpp/build --target llama-quantize llama-completion -j 4 > build.log 2>&1 && echo "llama.cpp built" || tail -n 30 build.log
!python llama.cpp/convert_hf_to_gguf.py merged --outtype f16 --outfile pet-brain-1.5b-f16.gguf
!llama.cpp/build/bin/llama-quantize pet-brain-1.5b-f16.gguf pet-brain-1.5b-q4_k_m.gguf Q4_K_M > quantize.log 2>&1 && echo "Quantized" || tail -n 30 quantize.log
!ls -lh pet-brain-1.5b-q4_k_m.gguf
`),
  md(`## 8. Check the phone file itself, with the app's reply grammar`),
  code(`
open("pet.gbnf", "w", encoding="utf-8").write(GRAMMAR)
for row in held_out[12:18]:
    open("p.txt", "w", encoding="utf-8").write(prompt_of(row))
    r = subprocess.run(["llama.cpp/build/bin/llama-completion", "-m", "pet-brain-1.5b-q4_k_m.gguf", "-f", "p.txt",
                        "-n", "90", "--temp", "0.8", "--top-p", "0.9", "--grammar-file", "pet.gbnf",
                        "-no-cnv", "--no-display-prompt", "-s", "7", "--log-disable"],
                       capture_output=True, text=True, timeout=600)
    said = r.stdout.strip()
    try:
        json.loads(said)
        ok = "valid JSON"
    except Exception:
        ok = "NOT valid JSON"
    print(json.loads(row["messages"][1]["content"])["event"], "|", ok)
    print("   ", said, "\\n")
`),
  md(`## 9. Save to Google Drive

Allow the Drive connection when asked. The file lands in **My Drive → mochi_brain**. Send the SHA-256 line below along with it:
the app checks the file against it before using it.`),
  code(`
import hashlib, os, shutil
from google.colab import drive
drive.mount("/content/drive")
dest = "/content/drive/MyDrive/mochi_brain"
os.makedirs(dest, exist_ok=True)
shutil.copy("pet-brain-1.5b-q4_k_m.gguf", dest)
h = hashlib.sha256()
with open("pet-brain-1.5b-q4_k_m.gguf", "rb") as f:
    for block in iter(lambda: f.read(1 << 20), b""):
        h.update(block)
print("Saved to", dest + "/pet-brain-1.5b-q4_k_m.gguf")
print("Size:", round(os.path.getsize("pet-brain-1.5b-q4_k_m.gguf") / 2**20), "MB")
print("SHA-256:", h.hexdigest())
`),
];

const notebook = {
  nbformat: 4,
  nbformat_minor: 0,
  metadata: {
    accelerator: "GPU",
    colab: { gpuType: "T4", provenance: [], name: "mochi_brain_colab.ipynb" },
    kernelspec: { name: "python3", display_name: "Python 3" },
    language_info: { name: "python" },
  },
  cells,
};
const out = path.join(here, "mochi_brain_colab.ipynb");
fs.writeFileSync(out, JSON.stringify(notebook, null, 1));
console.log(`Wrote ${out}: ${rows} moments, ${Math.round(fs.statSync(out).size / 1024)} KB`);
