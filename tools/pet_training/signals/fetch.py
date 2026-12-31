"""Download only public data files, fixed revisions. Never transmits training inputs."""
from pathlib import Path
import hashlib
import json
import shutil
from concurrent.futures import ThreadPoolExecutor
from urllib.request import urlopen

ROOT=Path(__file__).resolve().parent.parent.parent.parent
DATA=ROOT/'build/mochi-external'
OUT=ROOT/'reports/mochi-signals'
HF="https://huggingface.co/datasets/"
GH="https://raw.githubusercontent.com/"
FILES={
    'xed.tsv':GH+'Helsinki-NLP/XED/76666d251f147cf518071bef4f8415dab6b96115/AnnotatedData/en-annotated.tsv',
    'dravidian.zip':GH+'DravidianNLP/DravidianCodeMix/3a5d0894e1fd0bd758e99f61581bc62d29f72d20/DravidianCodeMix-2020.zip',
}
for lang in ('en','hi','ta'):
    for split in ('train','test'):
        for level in range(1,4):
            name=f'{split}_{lang}_l{level}.csv'
            FILES[name]=GH+f'tattle-made/uli_dataset/4031ff80e4a0852ba6c982b4833b28909be01f52/{split}ing/'+name
for split in ('train','dev','test'):
    for lang in ('eng','hin'):
        FILES[f'{lang}_{split}.parquet']=HF+f'brighter-dataset/BRIGHTER-emotion-categories/resolve/419566ac8f46f951b51584be36c13e5363008144/{lang}/{split}-00000-of-00001.parquet'
    name='hinemo_'+('val' if split=='dev' else split)+'.csv'
    FILES[name]=HF+'sosang11/hinemo/resolve/6620108e65e11ed6357de9642d99a4104a4f89bc/'+name
for split in ('train-00000-of-00002','train-00001-of-00002','validation-00000-of-00001','test-00000-of-00001'):
    FILES[split+'.parquet']=HF+'google/civil_comments/resolve/f2970eb3a55777454c94069077cc8d9b5866312d/data/'+split+'.parquet'


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()


def fetch(name):
    url=FILES[name]
    dest=DATA/name
    temp=dest.with_suffix('.tmp')
    if not dest.exists():
        for i in range(3):
            try:
                with urlopen(url, timeout=80) as r,temp.open('wb') as f:
                    shutil.copyfileobj(r,f)
                    if r.headers.get('Content-Length'):
                        assert f.tell()==int(r.headers['Content-Length'])
                temp.replace(dest)
                break
            except Exception as e:
                if i==2:
                    print(name, str(e)[:120],flush=True)
                    return
    print(name,dest.stat().st_size,flush=True)


if __name__=='__main__':
    DATA.mkdir(exist_ok=True,parents=True)
    OUT.mkdir(exist_ok=True,parents=True)
    with ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(fetch,FILES))
    missing=[k for k in FILES if not (DATA/k).is_file()]
    if missing:
        raise ValueError(missing)
    (OUT/'sources.json').write_text(json.dumps({k:dict(url=v,sha256=sha(DATA/k)) for k,v in FILES.items()},indent=2))
