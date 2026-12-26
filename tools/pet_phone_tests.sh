#!/usr/bin/env bash
# The pet's model on the real phone, debug build only (app.pocketcalc.debug); it never touches app.pocketcalc.
#   1. timing: 5 replies each at 2, 4 and 6 threads, system prompt cached, resting the phone between runs
#   2. twenty sample replies through every check, with made-up names
#
#   bash tools/pet_phone_tests.sh [adb serial]
#
# Before: phone plugged in, unlocked, Stay awake on, battery saver off, charged to 50% or more, other apps closed.
# Takes about 10 minutes; don't touch the phone. Stops if the phone drops off adb. Results: app/build/pet-phone/.
set -u
P=${1:-10BEAN0MX8001J4}
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ADB="$ANDROID_HOME/platform-tools/adb"; [ -f "$ADB.exe" ] && ADB="$ADB.exe"
AAPT=$(ls -d "$ANDROID_HOME"/build-tools/*/ | tail -1)aapt2; [ -f "$AAPT.exe" ] && AAPT="$AAPT.exe"
APK="$ROOT/app/build/outputs/apk"
OUT="$ROOT/app/build/pet-phone"
MODEL="$ROOT/test_model/pet-brain-1.5b-q4_k_m.gguf"
PIN=3a99a8d53ee20257ec95363a1c066286d25a828ae5ebbb9a4167911970779269
RUNNER=app.pocketcalc.debug.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
on() { [ "$("$ADB" -s "$P" get-state 2>/dev/null)" = "device" ]; }
dropped() { echo "STOPPED: the phone dropped off adb $1. Replug it and run this again."; exit 2; }
rest() { echo "resting $1 s"; sleep "$1"; on || dropped "while resting"; }

echo "== build"
(cd "$ROOT" && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain -q) || { echo "STOPPED: build failed"; exit 1; }

# Only ever the debug build and its test.
app=$("$AAPT" dump badging "$APK/debug/app-debug.apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
target=$("$AAPT" dump xmltree --file AndroidManifest.xml "$APK/androidTest/debug/app-debug-androidTest.apk" | sed -n 's/.*targetPackage.*="\([^"]*\)".*/\1/p' | head -1)
[ "$app" = "app.pocketcalc.debug" ] && [ "$target" = "app.pocketcalc.debug" ] || { echo "STOPPED: wrong package (app=$app, test target=$target)"; exit 3; }
echo "packages: app=$app, test targets $target"

echo "== install"
on || dropped "before install (is it plugged in, unlocked and allowed?)"
"$ADB" -s "$P" install -r "$APK/debug/app-debug.apk" | tail -1
"$ADB" -s "$P" install -r "$APK/androidTest/debug/app-debug-androidTest.apk" | tail -1

echo "== model"
pushed=/sdcard/Android/data/app.pocketcalc.debug/files/pet-brain-q4_k_m.gguf
where() { "$ADB" -s "$P" shell "ls $pushed 2>/dev/null || run-as app.pocketcalc.debug ls no_backup/pet/pet-brain-q4_k_m.gguf 2>/dev/null"; }
if [ -z "$(where)" ]; then
  echo "not on the phone yet: pushing it"
  "$ADB" -s "$P" shell mkdir -p "$(dirname $pushed)"
  "$ADB" -s "$P" push "$MODEL" "$pushed" || dropped "while pushing the model"
fi
sum=$("$ADB" -s "$P" shell "sha256sum $pushed 2>/dev/null || run-as app.pocketcalc.debug sha256sum no_backup/pet/pet-brain-q4_k_m.gguf" | cut -d' ' -f1)
[ "$sum" = "$PIN" ] && echo "sha256 matches the pin" || { echo "STOPPED: model SHA-256 is $sum, expected $PIN"; exit 4; }

echo "== 1. timing"
for t in 2 4 6; do
  rest 90
  echo "battery before $t threads: $("$ADB" -s "$P" shell dumpsys battery | grep -E ' level:| temperature:' | tr -s ' ' | tr '\n' ' ')"
  "$ADB" -s "$P" shell am instrument -w -r -e class app.pocketcalc.pet.PetModelDeviceTest#timing -e threads $t "$RUNNER" > "$OUT/timing_$t.txt" 2>&1
  on || dropped "during the $t-thread run"
  grep -E "INSTRUMENTATION_STATUS: (verify_ms|load_ms|ram_|warmup|reply_|summary)|OK \(|FAILURES|shortMsg" "$OUT/timing_$t.txt" | sed 's/INSTRUMENTATION_STATUS: //'
done

echo "== 2. twenty replies"
rest 60
"$ADB" -s "$P" shell am instrument -w -r -e class app.pocketcalc.pet.PetSpeakerDeviceTest#twentyReplies "$RUNNER" > "$OUT/replies.txt" 2>&1
on || dropped "during the twenty replies"
grep -E "INSTRUMENTATION_STATUS: r[0-9]+=|OK \(|FAILURES|shortMsg" "$OUT/replies.txt" | sed 's/INSTRUMENTATION_STATUS: //'

echo "== summary"
grep -h "summary=" "$OUT"/timing_*.txt | sed 's/INSTRUMENTATION_STATUS: summary=//'
echo "DONE. Full output in $OUT"
