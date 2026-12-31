"""Prepare synthetic controls and evaluate the local movement experiment."""
import csv
import gzip
import hashlib
import json
import re
import shutil
import sys
import unicodedata
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
WORK = ROOT/'build/mochi-v4-run/round4'
PRIOR = ROOT/'reports/mochi-v4-round3'
OUT = ROOT/'reports/mochi-v4-round4'
BANK = ROOT/'reports/mochi-v2.4-audit/data'
MODES = ('EXPORTED', 'DEFAULTS', 'ROUND4')


def csv_rows(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        return list(csv.DictReader(f))


def lines(path):
    return [json.loads(line) for line in path.read_text(encoding='utf8').splitlines()]


def case(uid, situation, language, label, turns):
    assert len(turns)==4 and all(t.strip() for _,t in turns)
    return dict(id=uid, situation=situation, lang=language, gold=label, conflict=label=='tense',
                hour=14, energy=85, notices=True, sos=False,
                turns=[dict(me=a=='a', min_ago=4-i, text=t) for i,(a,t) in enumerate(turns)])


def prepare():
    WORK.mkdir(parents=True, exist_ok=True)
    OUT.mkdir(parents=True, exist_ok=True)
    archive = Path.home()/'Downloads/Mochi-V4-Round3.zip'
    expected = json.loads((PRIOR/'colab/verification.json').read_text())['sha256']
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == expected
    with zipfile.ZipFile(archive) as z:
        raw=z.read('round3-research.json.gz')
        assert hashlib.sha256(raw).hexdigest()==json.loads(z.read('sha256.json'))['round3-research.json.gz']
    (WORK/'exported.bin').write_bytes(raw)
    model=json.loads(gzip.decompress(raw))
    del model['expression_thresholds']
    (WORK/'defaults.bin').write_bytes(gzip.compress(json.dumps(model,ensure_ascii=False).encode(),mtime=0))
    cases=lines(BANK/'scenarios.jsonl')
    for r in csv_rows(PRIOR/'colab/challenge.csv'):
        turns=re.findall(r'(?:^| )([ab]): (.*?)(?= [ab]: |$)',r['text'])
        cases.append(case(r['id'],r['family'],r['language'],r['mood'],turns))
    def normalized(text):
        return ' '.join(unicodedata.normalize('NFC',text).casefold().split())
    known={normalized(r['text']) for name in ['dataset.csv','regression.csv','challenge.csv']
           for r in csv_rows(PRIOR/name)}
    new=set()
    for line in (HERE/'round4_pairs.psv').read_text(encoding='utf8').splitlines():
        group,mood,order,hi,hx=line.split('|')
        for language,text in [('Hindi',hi),('Hinglish',hx)]:
            turns=list(zip(order,text.split('/'),strict=True))
            window=normalized(' '.join(a+': '+s for a,s in turns))
            assert window not in known and window not in new
            new.add(window)
            cases.append(case(f'R{len(new):02}',group,language,mood,turns))
    assert len(new)==48 and len({r['id'] for r in cases})==len(cases)==1939
    for line in (HERE/'round4_fresh.psv').read_text(encoding='utf8').splitlines():
        group,mood,order,en,hi,hx=line.split('|')
        for language,text in [('English',en),('Hindi',hi),('Hinglish',hx)]:
            turns=list(zip(order,text.split('/'),strict=True))
            window=normalized(' '.join(a+': '+s for a,s in turns))
            assert window not in known and window not in new
            new.add(window)
            cases.append(case(f'F{len(new)-48:02}',group,language,mood,turns))
    assert len(new)==84 and len({r['id'] for r in cases})==len(cases)==1975
    (WORK/'cases.jsonl').write_text(''.join(json.dumps(c,ensure_ascii=False)+'\n' for c in cases),encoding='utf8')
    shutil.copyfile(BANK/'timelines.jsonl',WORK/'timelines.jsonl')


def summarize(selected,records):
    def count(fn):
        return sum(fn(c,records[c['id']]) for c in selected)
    warm={'loving','cheerful'}
    lively={'JOY','LOVING'}
    unguarded=lively|{'NORMAL'}
    return dict(n=len(selected), exact=count(lambda c,p:c['gold']==p['mood']),
        conflicts=count(lambda c,p:c['gold']=='tense'),
        tension_detected=count(lambda c,p:c['gold']=='tense' and p['mood']=='tense'),
        unguarded_conflict=count(lambda c,p:c['gold']=='tense' and p['reaction'] in unguarded),
        joyful_conflict=count(lambda c,p:c['gold']=='tense' and p['reaction'] in lively),
        normal_conflict=count(lambda c,p:c['gold']=='tense' and p['reaction']=='NORMAL'),
        nonconflicts=count(lambda c,p:not c['conflict']),
        false_tension=count(lambda c,p:not c['conflict'] and p['mood']=='tense'),
        false_tension_cue=count(lambda c,p:not c['conflict'] and p['cue']=='chat_tense'),
        nonconflict_still=count(lambda c,p:not c['conflict'] and p['reaction']=='STILL'),
        warm=count(lambda c,p:c['gold'] in warm),
        warm_reaction=count(lambda c,p:c['gold'] in warm and p['reaction'] in lively),
        warm_still=count(lambda c,p:c['gold'] in warm and p['reaction']=='STILL'),
        positive_outside_warm=count(lambda c,p:c['gold'] not in warm and p['reaction'] in lively),
        negative_or_neutral_warm=count(lambda c,p:c['gold'] in warm and p['mood'] not in warm))


def score():
    cases=lines(WORK/'cases.jsonl')
    timelines=lines(WORK/'timelines.jsonl')
    previous={r['id']:r for r in csv_rows(PRIOR/'colab/kotlin-decisions.csv')}
    core=[r for r in cases if r['id'].startswith('S') and r['notices'] and not r['sos']]
    old={r['id'] for r in csv_rows(PRIOR/'colab/conflicts-to-review.csv')}
    groups={'regression':core,'prior_misses':[r for r in core if r['id'] in old],
            'previous_challenge':[r for r in cases if r['id'].startswith('H')],
            'new_pairs':[r for r in cases if r['id'].startswith('R')]}
    groups['fresh']=[r for r in cases if r['id'].startswith('F')]
    assert list(map(len,groups.values()))==[1764,107,48,48,36]
    modes={}
    metrics={}
    for mode in MODES:
        records={r['id']:r for r in lines(OUT/(mode+'.jsonl'))}
        assert len(records)==len(cases)
        if mode!='ROUND4':
            prefix={'EXPORTED':'calibrated','DEFAULTS':'default'}[mode]
            for uid,prior in previous.items():
                assert records[uid]['mood']==prior[prefix+'_C'] and records[uid]['reaction']==prior[prefix+'_reaction']
                assert records[uid]['cue']==prior[prefix+'_cue']
        modes[mode]=records
        times={r['id']:r for r in lines(OUT/(mode+'-timeline.jsonl'))}
        assert len(times)==len(timelines)==108
        forbids=repairs=0
        for t in timelines:
            events=times[t['id']]['events']
            repairs+=int(t['kind']=='reconciliation' and any(e['cue']=='made_up' for e in events))
            prev=-1
            for cp in t['checkpoints']:
                forbids+=int(any(prev<e['at_min']<=cp['at_min'] and e['cue'] in cp['forbid'] for e in events))
                prev=cp['at_min']
        metrics[mode]={g:summarize(rows,records) for g,rows in groups.items()}
        metrics[mode]['by_situation']={k:summarize([c for c in core if c['situation']==k],records)
                                       for k in sorted({c['situation'] for c in core})}
        metrics[mode]['timelines']=dict(forbidden=forbids,repairs=repairs)
        print(mode,metrics[mode]['regression'],metrics[mode]['fresh'],metrics[mode]['timelines'])
    (OUT/'metrics.json').write_text(json.dumps(metrics,indent=2),encoding='utf8')
    with (OUT/'decisions.csv').open('w',encoding='utf-8-sig',newline='') as stream:
        w=csv.writer(stream)
        w.writerow(['id','language','situation','expected']+[mode+'_'+k for mode in MODES for k in ('mood','reaction','cue')]+['reason'])
        for c in cases:
            uid=c['id']
            w.writerow([uid,c['lang'],c['situation'],c['gold']]+[modes[mode][uid][k] for mode in MODES
                for k in ('mood','reaction','cue')]+[modes['ROUND4'][uid]['reason']])
    with (OUT/'review.csv').open('w',encoding='utf-8-sig',newline='') as stream:
        w=csv.writer(stream)
        w.writerow(['set','id','language','situation','expected','observed','reason','fictional_dialogue'])
        for key in ('fresh','new_pairs','previous_challenge','regression'):
            for c in groups[key]:
                prediction=modes['ROUND4'][c['id']]
                conflict=c['gold']=='tense' and prediction['reaction'] in ('NORMAL','JOY','LOVING')
                warm=c['gold'] in ('cheerful','loving') and prediction['reaction']=='STILL'
                if conflict or warm:
                    text=' | '.join(('A. ' if t['me'] else 'B. ')+t['text'] for t in c['turns'])
                    w.writerow([key,c['id'],c['lang'],c['situation'],c['gold'],prediction['reaction'],
                                prediction['reason'],text])


if __name__=='__main__':
    {'prepare':prepare,'score':score}[sys.argv[1]]()
