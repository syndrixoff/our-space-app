import csv,json,sys
from pathlib import Path
from collections import Counter
work=Path("build/mochi-v4-run")
out=Path("reports/mochi-v4-round3")
if len(sys.argv)>1:
 work=work/'colab-round3'
 out=out/'colab'
def ids(path):return {r['id']:r for r in map(json.loads,path.read_text(encoding='utf8').splitlines())}
def table(name):
 with (out/name).open(encoding='utf-8-sig',newline='') as f:return {r['id']:r for r in csv.DictReader(f)}
raw={**table('regression.csv'),**table('challenge.csv')}
datasets={}
modes=['packaged','round2','default','calibrated','balanced']
base=work/'audit-packaged/data'
scenarios=ids(base/'scenarios.jsonl')
timelines=ids(base/'timelines.jsonl')
assert len(timelines)==108 and len(scenarios)==1891
def check(group,records):
 cases=[s for s in scenarios.values() if s['id'] in group]
 def count(test): return sum(test(s,records[s['id']]) for s in cases)
 warm={'cheerful','loving'}
 return {'n':len(cases),'correct':count(lambda s,r:s['gold']==r['C']),'normal_in_conflict':count(lambda s,r:s['gold']=='tense' and r['reaction']=='NORMAL'),'true_tense':count(lambda s,r:s['gold']=='tense' and r['C']=='tense'),
 'false_tense':count(lambda s,r:not s['conflict'] and r['C']=='tense'),
 'positive_in_conflict':count(lambda s,r:s['gold']=='tense' and r['C'] in warm),
 'positive_in_warm':count(lambda s,r:s['gold'] in warm and r['C'] in warm),
 'neutral':count(lambda s,r:r['C']=='neutral'),
 'harmful':count(lambda s,r:r['C'] in s.get('harmful',[])) if group==legacy else None,
 'tense_cue':count(lambda s,r:r['cue']=='chat_tense'),
 'false_tense_cue':count(lambda s,r:r['cue']=='chat_tense' and not s['conflict'])}
legacy=set(table('regression.csv'))
challenge=set(table('challenge.csv'))
stats={}
for mode in modes:
 folder=work/('audit-'+mode)/'data'
 pred=ids(folder/'predictions.jsonl')
 events=ids(folder/'timeline_results.jsonl')
 assert set(pred)==set(scenarios) and set(events)==set(timelines)
 if mode!='packaged':
  tag='round2' if mode=='round2' else 'round3'
  assert all(pred[i]['B']==raw[i][tag] for i in raw)
 stats[mode]=dict(regression=check(legacy,pred),challenge=check(challenge,pred),old51=check(set(table('old_51.csv')),pred))
 off=[s for s in scenarios.values() if not s['notices']]
 sos=[s for s in scenarios.values() if s['sos']]
 assert len(off)==60 and len(sos)==19
 assert all(pred[s['id']]['C']=='neutral' and not pred[s['id']]['cue'] for s in off+sos)
 assert all(pred[s['id']]['reaction']=='SOS' for s in sos)
 stats[mode]['controls']={'disabled':len(off),'sos':len(sos)}
 forbidden=0
 for i,t in timelines.items():
  start=-1
  for cp in t['checkpoints']:
   forbidden+=int(any(start<e['at_min']<=cp['at_min'] and e['cue'] in cp['forbid'] for e in events[i]['events']))
   start=cp['at_min']
 stats[mode]['timeline']={'count':len(events),'forbidden_events_at_checkpoints':forbidden,'reconciliation_cues':sum(e['cue']=='made_up' for x in events.values() for e in x['events'])}
 datasets[mode]=pred
 print(mode,stats[mode]['regression'],stats[mode]['challenge']['correct'],stats[mode]['challenge']['true_tense'],stats[mode]['timeline'])
(out/'kotlin.json').write_text(json.dumps(stats,indent=2))
with (out/'kotlin-decisions.csv').open('w',encoding='utf-8-sig',newline='') as f:
 w=csv.writer(f)
 w.writerow(['id','gold','language','situation']+[m+'_'+k for m in modes for k in ['C','reaction','cue']])
 for i,s in scenarios.items():
  w.writerow([i,s['gold'],s['lang'],s.get('situation',raw.get(i,{}).get('family'))]+[datasets[m][i][k] for m in modes for k in ['C','reaction','cue']])
