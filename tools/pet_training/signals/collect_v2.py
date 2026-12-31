from fetch import HF,DATA,FILES,fetch,sha,ROOT
import json
from concurrent.futures import ThreadPoolExecutor

EXTRA={"wiki.csv":HF+"thesofakillers/jigsaw-toxic-comment-classification-challenge/resolve/50f3c926ec8c07b440cb17b55d8cd80e8484497e/train.csv"}
EXTRA["go35.parquet"]=HF+"Horizon-Labs/go-emotions-multilingual/resolve/cc727546c7745d874677b0f1f303f78f68536a2b/train.parquet"
OUT=ROOT/"reports/mochi-v2-signals"
for part in ["dev","test"]:
    EXTRA["indic-"+part+".jsonl"]=HF+"CobuildX-AI/IndicEmotionDetX/resolve/b732ae891ba869c2587637744abd151064fd280c/data/"+part+".jsonl"
if __name__=="__main__":
    FILES.update(EXTRA)
    DATA.mkdir(exist_ok=True,parents=True)
    OUT.mkdir(exist_ok=True,parents=True)
    with ThreadPoolExecutor(3) as p:
        list(p.map(fetch,EXTRA))
    (OUT/"extra.json").write_text(json.dumps({k:dict(url=v,sha256=sha(DATA/k)) for k,v in EXTRA.items()},indent=2))
