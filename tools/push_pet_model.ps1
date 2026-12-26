# Puts the pet's model on a phone (or emulator) connected over adb. The app moves it into its private storage and
# checks its SHA-256 the first time the pet screen opens (or the on-phone test runs); this copy is deleted then.
#
#   .\tools\push_pet_model.ps1                                  # for the installed app (app.pocketcalc)
#   .\tools\push_pet_model.ps1 -Debug                           # for the debug build (app.pocketcalc.debug)
#   .\tools\push_pet_model.ps1 -Debug -Serial emulator-5554     # one device, when more than one is connected
param(
    [switch]$Debug,
    [string]$Serial,
    [string]$Model = "$PSScriptRoot\..\test_model\pet-brain-1.5b-q4_k_m.gguf"
)
$ErrorActionPreference = "Stop"
$package = if ($Debug) { "app.pocketcalc.debug" } else { "app.pocketcalc" }
$adb = if ($env:ANDROID_HOME) { Join-Path $env:ANDROID_HOME "platform-tools\adb.exe" } else { "adb" }
$device = if ($Serial) { @("-s", $Serial) } else { @() }
$dir = "/sdcard/Android/data/$package/files"

if (-not (Test-Path $Model)) { throw "No model at $Model" }
& $adb @device shell mkdir -p $dir
if ($LASTEXITCODE -ne 0) { throw "adb couldn't reach the device" }
& $adb @device push $Model "$dir/pet-brain-q4_k_m.gguf"
if ($LASTEXITCODE -ne 0) { throw "push failed" }
Write-Host "Pushed to $dir. Open the pet screen in $package to finish."
