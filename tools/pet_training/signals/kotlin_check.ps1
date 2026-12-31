param([switch]$ReleaseAudit)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$homeGradle = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { 'D:/android/gradle' }
$cache = "$homeGradle/caches/modules-2/files-2.1"
$work = "$root/build/mochi-guard-test"
New-Item -ItemType Directory -Force -Path $work | Out-Null
function Find-MochiDependency([string] $rel) {
    $a = Get-ChildItem -LiteralPath "$cache/$rel" -Filter '*.jar' -Recurse | Where-Object { $_.Name -notmatch 'sources|javadoc' } | Select-Object -First 1
    if (!$a) { throw "Missing $rel" }
    $a.FullName
}
$lib = Find-MochiDependency 'org.jetbrains.kotlin/kotlin-stdlib/2.2.20'
$comp = @($lib) + (@('org.jetbrains.kotlin/kotlin-compiler-embeddable/2.2.20','org.jetbrains.kotlin/kotlin-script-runtime/2.2.20','org.jetbrains.kotlin/kotlin-reflect','org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.8.0','org.jetbrains/annotations') | ForEach-Object {Find-MochiDependency $_})
$variant = if ($ReleaseAudit) { 'release' } else { 'debug' }
$classes = "$root/app/build/tmp/kotlin-classes/$variant"
$deps = @($lib,$classes) + (@('org.json/json/20240303','junit/junit/4.13.2','org.hamcrest/hamcrest-core') | ForEach-Object {Find-MochiDependency $_})
$src = "$root/app/src/main/kotlin/app/pocketcalc/pet"
$tests = "$root/app/src/test/kotlin/app/pocketcalc/pet"
$inputs = @("$tests/LocalToneTest.kt","$PSScriptRoot/AnimationCheck.kt","$PSScriptRoot/ClaudePairs.kt")
if ($ReleaseAudit) {
    $inputs += "$tests/MochiAnimationAudit.kt"
    $work = "$root/build/mochi-guard-release-test"
    New-Item -ItemType Directory -Force -Path $work | Out-Null
} else {
    $inputs += @("$src/LocalTone.kt","$src/ChatMood.kt","$src/ChatReaction.kt")
}
& java -Xmx384m -XX:ActiveProcessorCount=2 -cp ($comp -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -jvm-target 17 -no-stdlib -no-reflect "-Xfriend-paths=$classes" -cp ($deps -join ';') -d $work @inputs
if ($LASTEXITCODE) { throw 'Compilation failed' }
Push-Location "$root/app"
try {
    & java -Xmx192m -cp ((@($work)+$deps) -join ';') org.junit.runner.JUnitCore app.pocketcalc.pet.LocalToneTest
    if ($LASTEXITCODE) { throw 'Test failure' }
    & "$root/build/mochi-context-env/Scripts/python.exe" "$PSScriptRoot/make_replay.py"
    if ($LASTEXITCODE) { throw 'Fixture preparation failed' }
    $candidate = "$root/reports/mochi-release-candidate"
    New-Item -ItemType Directory -Force -Path $candidate | Out-Null
    & java -Xmx192m -cp ((@($work)+$deps) -join ';') app.pocketcalc.pet.AnimationCheckKt "$root/build/mochi-guard-test/replay.jsonl" "$candidate/android.json"
    if ($LASTEXITCODE) { throw 'Replay failed' }
    $reports = "$root/reports/mochi-v2-signals"
    if (Test-Path "$reports/claude-pairs.json") {
        & java -Xmx192m -cp ((@($work)+$deps) -join ';') app.pocketcalc.pet.ClaudePairsKt "$reports/claude-pairs.json" "$candidate/claude-replay.json"
        if ($LASTEXITCODE) { throw 'Fictional contrast replay failed' }
    }
    if (Test-Path "$candidate/contrast.json") {
        & java -Xmx192m -cp ((@($work)+$deps) -join ';') app.pocketcalc.pet.ClaudePairsKt "$candidate/contrast.json" "$candidate/contrast-after.json"
        if ($LASTEXITCODE) { throw 'Release contrast replay failed' }
    }
    & java -Xmx192m -cp ((@($work)+$deps) -join ';') app.pocketcalc.pet.ClaudePairsKt "$root/build/mochi-guard-test/shift.json" "$candidate/shift.json"
    if ($LASTEXITCODE) { throw 'Abrupt shift regression' }
    if ($ReleaseAudit) {
        $priorAudit = $env:MOCHI_AUDIT_DIR
        try {
            $env:MOCHI_AUDIT_DIR = "$candidate/release-motion"
            New-Item -ItemType Directory -Force -Path "$env:MOCHI_AUDIT_DIR/data" | Out-Null
            & java -XX:ActiveProcessorCount=1 -Xmx192m -cp ((@($work)+$deps) -join ';') org.junit.runner.JUnitCore app.pocketcalc.pet.MochiAnimationAudit
            if ($LASTEXITCODE) { throw 'Motion audit failed' }
            $audit = Get-Content -Raw "$env:MOCHI_AUDIT_DIR/data/anim_decisions.json" | ConvertFrom-Json
            if ($audit.violations.psobject.Properties.Name) { throw 'Motion violation recorded' }
        } finally { $env:MOCHI_AUDIT_DIR = $priorAudit }
    }
} finally { Pop-Location }
