param([string]$ColabZip)
$env:PYTHONUTF8='1'; $ErrorActionPreference='Stop'; $root=(Get-Location).Path
$base='D:\android\gradle\caches\modules-2\files-2.1'
$libs=@('junit/junit/4.13.2','org.hamcrest/hamcrest-core/1.3','org.jetbrains.kotlin/kotlin-stdlib/2.2.20','org.json/json/20240303') | ForEach-Object {Get-ChildItem "$base/$_" -Filter '*.jar' -Recurse | ForEach-Object FullName}
$cp=@("$root/app/build/tmp/kotlin-classes/debug", "$root/app/build/tmp/kotlin-classes/debugUnitTest")+ $libs -join ';'
$exe="$root/build/mochi-v4-run/venv/Scripts/python.exe"
$checkArgs=@()
$auditRoot="$root/build/mochi-v4-run"
if ($ColabZip) {
 $checkArgs=@((Resolve-Path -LiteralPath $ColabZip).Path)
 $auditRoot="$auditRoot/colab-round3"
 New-Item -ItemType Directory -Path $auditRoot -Force | Out-Null
}
& $exe tools/pet_training/v4/check_round3.py @checkArgs > "$auditRoot/check3.txt"
if($LASTEXITCODE){throw "export check failed"}
@'
from pathlib import Path
import csv,json,shutil,zipfile,re,gzip,sys,hashlib
src=Path('reports/mochi-v2.4-audit/data')
target=Path('reports/mochi-v4-round3')
archive=target/'Mochi-V4-Round3.zip'
if len(sys.argv)>2:
 archive=Path(sys.argv[2])
 target=target/'colab'
assert hashlib.sha256(archive.read_bytes()).hexdigest()==json.loads((target/'comparison.json').read_text())['model_sha256']
with zipfile.ZipFile(archive) as z:
 raw=z.read('round3-research.json.gz')
old=Path.home()/'Downloads/Mochi-V4-Round2.zip'
expected=json.loads(Path('reports/mochi-v4-round2/colab/verification.json').read_text())['sha256']
if not old.exists() or hashlib.sha256(old.read_bytes()).hexdigest()!=expected:
 old=Path('reports/mochi-v4-round2/Mochi-V4-Round2.zip')
with zipfile.ZipFile(old) as z:
 prior=z.read('character.json.gz')
weights=json.loads(gzip.decompress(raw))
del weights['expression_thresholds']
standard=gzip.compress(json.dumps(weights,ensure_ascii=False).encode(),mtime=0)
scenarios=(src/'scenarios.jsonl').read_text(encoding='utf8').strip().splitlines()
for r in csv.DictReader((target/'challenge.csv').open(encoding='utf-8-sig')):
 turns=re.findall(r'(?:^| )([ab]): (.*?)(?= [ab]: |$)',r['text'])
 assert len(turns)==4
 scenarios.append(json.dumps(dict(id=r['id'],turns=[dict(me=a=='a',min_ago=4-i,text=b) for i,(a,b) in enumerate(turns)],gold=r['mood'],conflict=r['mood']=='tense',notices=True,sos=False,hour=14,energy=85,lang=r['language']),ensure_ascii=False))
weights['expression_thresholds']=dict(tense=0.50,low=0.50,cheerful=0.60,loving=0.60)
balanced=gzip.compress(json.dumps(weights,ensure_ascii=False).encode(),mtime=0)
for key,model in [('balanced',balanced),('packaged',None),('round2',prior),('default',standard),('calibrated',raw)]:
 d=Path(sys.argv[1])/('audit-'+key)
 (d/'data').mkdir(exist_ok=True,parents=True)
 (d/'data/scenarios.jsonl').write_text('\n'.join(scenarios)+'\n',encoding='utf8')
 shutil.copyfile(src/'timelines.jsonl',d/'data/timelines.jsonl')
 if model:(d/'model.bin').write_bytes(model)
'@ | & $exe - $auditRoot @checkArgs
if($LASTEXITCODE){throw 'prepare failed'}
Push-Location app
try {
foreach($run in 'packaged','round2','default','calibrated','balanced'){
 $env:MOCHI_AUDIT_DIR="$auditRoot/audit-$run"
 $env:MOCHI_EVAL_ONLY_MODEL=if($run -eq 'packaged'){$null}else{"$env:MOCHI_AUDIT_DIR/model.bin"}
 java -Xmx260m -cp $cp org.junit.runner.JUnitCore app.pocketcalc.pet.MochiAuditEval
 if($LASTEXITCODE -ne 0){throw "failed on $run"}
}
} finally { Pop-Location }
& $exe tools/pet_training/v4/kotlin_metrics.py @checkArgs
if ($LASTEXITCODE) {throw 'Kotlin comparison failed'}
