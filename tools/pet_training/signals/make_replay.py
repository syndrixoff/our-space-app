from vectors_v2 import ROOT,read,direct
import re,json

with (ROOT/"build/mochi-guard-test/replay.jsonl").open("w",encoding="utf8") as f:
    for r in read("predictions"):
        turns=re.findall(r"(?:^| )([ab]): (.*?)(?= [ab]: |$)",r["text"])
        failed=(r["group"]=="different_ending" and r["language"]=="English"
                and r["family"]=="salsa" and r["expected_mood"]=="tense")
        f.write(json.dumps(dict(turns=turns,gold=r["expected_mood"],language=r["language"],regression=failed))+"\n")

# Stress a change of topic, distinct from scoring the threat classifier.
held = [r for r in direct() if r["split"] == "test"]
pairs = []
for positive, contrast in zip(held[::2],held[1::2],strict=True):
    assert positive["threat"] and not contrast["threat"]
    for intro, common in [("laugh",["😂"]*3),("love",["love you","miss you","hugs"])]:
        pairs.append(dict(family=intro+"-"+positive["family"],language=positive["language"],
                          common=common,quiet=positive["text"],control=contrast["text"]))
(ROOT/"build/mochi-guard-test/shift.json").write_text(json.dumps(pairs),encoding="utf-8")
