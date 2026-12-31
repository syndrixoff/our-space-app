$ErrorActionPreference = 'Stop'
$project = (Resolve-Path "$PSScriptRoot/../../..").Path
$work = "$project/build/mochi-v4-run/round4"
$report = "$project/reports/mochi-v4-round4"
$runtime = "$project/build/mochi-v4-run/venv/Scripts/python.exe"
$cache = 'D:/android/gradle/caches/modules-2/files-2.1'
$jars = @('org.jetbrains.kotlin/kotlin-stdlib/2.2.20','org.json/json/20240303') | ForEach-Object {
    Get-ChildItem "$cache/$_" -Filter '*.jar' -Recurse | ForEach-Object FullName
}
$classpath = @("$project/app/build/tmp/kotlin-classes/debug", $work) + $jars -join ';'
& $runtime "$PSScriptRoot/round4.py" prepare
if ($LASTEXITCODE) {throw 'Could not verify the inputs'}
javac -encoding UTF-8 -cp $classpath -d $work "$PSScriptRoot/Round4Policy.java" "$PSScriptRoot/Round4Replay.java"
if ($LASTEXITCODE) {throw 'Could not compile the harness'}
java -Xmx240m -cp $classpath Round4Replay $work $report
if ($LASTEXITCODE) {throw 'Decision replay failed'}
& $runtime "$PSScriptRoot/round4.py" score
if ($LASTEXITCODE) {throw 'Scoring failed'}
