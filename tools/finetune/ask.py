"""Asks a .litertlm file every held-out question on the processor, the way the app does, and counts the checkable facts.

    python ask.py MODEL.litertlm DATA_DIR ANSWERS.jsonl

The most likely word is always taken, so two files can be compared. The app picks a little at random instead.
"""
import json, re, statistics, sys, time
from pathlib import Path


def passed(row, said):
    """Whether an answer matches what a right one says, and nothing a wrong one says. Rough: patterns, not understanding."""
    said = said.replace("\u2019", "'")
    if re.match(r"[^.?!]*(can't (see|tell)|don't know|not sure)", said, re.I) and not re.search("know|can't", row["right"]): return False  # a dodge that names someone
    return bool(re.search(row["right"], said, re.I)) and not (row["wrong"] and re.search(row["wrong"], said, re.I))


def questions(folder):
    """(the messages up to a question, the answer we wrote or None, the row to check it with or None)"""
    for line in open(Path(folder) / "finetune_test.jsonl", encoding="utf-8"):
        talk = json.loads(line)
        for i in range(talk["fixed"], len(talk["messages"])):
            if talk["messages"][i]["role"] == "assistant": yield talk["messages"][:i], talk["messages"][i]["content"], None
    for line in open(Path(folder) / "finetune_facts.jsonl", encoding="utf-8"):
        row = json.loads(line); yield row["messages"], None, row


if __name__ == "__main__":
    import litert_lm as lm
    model, folder, out = sys.argv[1:4]
    rows = []
    with lm.Engine(model, backend=lm.Backend.CPU(), max_num_tokens=2048, cache_dir=":nocache") as engine:
        for messages, wanted, check in questions(folder):
            began, said = time.time(), ""
            try:
                with engine.create_conversation(messages=messages[:-1], extra_context={"enable_thinking": False}, max_output_tokens=80,
                                                sampler_config=lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0)) as talk:
                    reply = talk.send_message(messages[-1])
                    said = "".join(p.get("text", "") for p in reply["content"] if p.get("type") == "text").strip()
            except Exception as why:
                if not rows: raise
                said = f"[failed: {type(why).__name__} {str(why)[:200]}]"
            rows.append({"said": messages[-1]["content"], "answer": said, "wanted": wanted, "right": passed(check, said) if check else None, "s": round(time.time() - began, 2)})
            if len(rows) % 20 == 1: print(len(rows), rows[-1], flush=True)
    with open(out, "w", encoding="utf-8") as f:
        for row in rows: f.write(json.dumps(row, ensure_ascii=False) + "\n")
    facts = [r["right"] for r in rows if r["right"] is not None]
    print(f"{Path(model).name}: {sum(facts)} of {len(facts)} facts right, {statistics.median(r['s'] for r in rows)} s an answer, {sum(r['answer'].startswith('[failed') for r in rows)} failed", flush=True)
