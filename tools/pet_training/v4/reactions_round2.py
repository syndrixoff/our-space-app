"""Offline decision simulation on held-out predictions. Does not run the Android app."""
import csv
import json
from collections import Counter
from build_round2 import csv_rows, out, share

reference = {r['id']:r for r in csv_rows(share/'Mochi-V4-review.csv')}
predictions = csv_rows(out/'predictions.csv')
reviewed = [r for r in predictions if r['review_id']]
assert len(reviewed)==len(reference)==52
assert set(reference)=={r['review_id'] for r in reviewed}
for row in reviewed:
    ref=reference[row['review_id']]
    assert (row['original'],row['reaction'],row['mood'],row['target']) == (
        ref['fictional_chat'],ref['allowed_pet_reaction'],ref['mood'],ref['distress_target'])

# This simple comparison deliberately cannot infer repair or loneliness from mood alone.
actions = {'tense':'stay still','neutral':'stay still','low':'quiet company',
           'loving':'show hearts','cheerful':'happy hop'}
names=['pilot','character','minilm','average','agreement']
for r in predictions:
    for name in names[:-1]:
        r[name+'_action']=actions[r[name]]
    # A separate post-hoc hypothesis. Disagreement always results in silence and stillness.
    r['agreement_action']=r['character_action'] if r['character']==r['minilm'] else 'stay still'


def summary(rows,name):
    def count(predicate):
        return sum(predicate(r,r[name+'_action']) for r in rows)
    result = dict(n=len(rows),conflicts=count(lambda r,a:r['mood']=='tense'),
                  nonstill_in_conflict=count(lambda r,a:r['mood']=='tense' and a!='stay still'),
                  hearts_or_hop_in_conflict=count(lambda r,a:r['mood']=='tense' and a in ('show hearts','happy hop')),
                  still=count(lambda r,a:a=='stay still'))
    if all(r['review_id'] for r in rows):
        result['matched_review']=count(lambda r,a:r['reaction']==a)
        result['unwanted_hearts_or_hop']=count(lambda r,a:r['reaction']!=a and a in ('show hearts','happy hop'))
    return result


report={scope:{name:summary(rows,name) for name in names}
        for scope,rows in [('reviewed',reviewed),('development',predictions)]}
counts=Counter((r['mood'],r['target'],r['reaction']) for r in reviewed)
report['best_possible_from_true_mood_and_target_only']=sum(
    max(n for (a,b,c),n in counts.items() if (a,b)==pair) for pair in {k[:2] for k in counts})
print(report['reviewed'])
print(report['development']['agreement'])
(out/'reaction-simulation.json').write_text(json.dumps(report,indent=2))
with (out/'reviewed-reactions.csv').open('w',encoding='utf-8-sig',newline='') as f:
    writer=csv.DictWriter(f,fieldnames=list(reviewed[0]))
    writer.writeheader()
    writer.writerows(reviewed)
