#!/usr/bin/env bash
# Times the pet's model on the real phone: 5 replies each at 2, 4 and 6 threads, system prompt cached, resting the
# phone between runs. Debug build only; it never touches app.pocketcalc. Build first:
#   .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
#   bash tools/time_pet_model.sh [adb serial]
# The model must be on the phone: tools/push_pet_model.ps1 -Debug. Results land in app/build/pet-timing/.
set -u
P=${1:-10BEAN0MX8001J4}
ADB="$ANDROID_HOME/platform-tools/adb"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="$ROOT/app/build/outputs/apk"
OUT="$ROOT/app/build/pet-timing"
AAPT=$(ls -d "$ANDROID_HOME"/build-tools/*/ | tail -1)aapt2
PIN=3a99a8d53ee20257ec95363a1c066286d25a828ae5ebbb9a4167911970779269
mkdir -p "$OUT"
on() { [ "$("$ADB" -s "$P" get-state 2>/dev/null)" = "device" ]; }
dropped() { echo "PHONE DROPPED OFF ADB: $1"; exit 2; }

# Only ever the debug build and its test.
app=$("$AAPT" dump badging "$APK/debug/app-debug.apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
target=$("$AAPT" dump xmltree --file AndroidManifest.xml "$APK/androidTest/debug/app-debug-androidTest.apk" | sed -n 's/.*targetPackage.*="\([^"]*\)".*/\1/p' | head -1)
[ "$app" = "app.pocketcalc.debug" ] && [ "$target" = "app.pocketcalc.debug" ] || { echo "WRONG PACKAGE: app=$app target=$target"; exit 3; }
echo "packages: app=$app, test targets $target"

on || dropped "before install"
"$ADB" -s "$P" install -r "$APK/debug/app-debug.apk" | tail -1
"$ADB" -s "$P" install -r "$APK/androidTest/debug/app-debug-androidTest.apk" | tail -1

# The model: still waiting in the pushed folder, or already moved into private storage.
pushed=/sdcard/Android/data/app.pocketcalc.debug/files/pet-brain-q4_k_m.gguf
sum=$("$ADB" -s "$P" shell "sha256sum $pushed 2>/dev/null || run-as app.pocketcalc.debug sha256sum no_backup/pet/pet-brain-q4_k_m.gguf" | cut -d' ' -f1)
echo "sha256 on phone: $sum"
[ "$sum" = "$PIN" ] && echo "sha256 matches the pin" || { echo "SHA-256 MISMATCH or missing"; exit 4; }

for t in 2 4 6; do
  echo "resting 90 s before $t threads"
  sleep 90
  on || dropped "before $t threads"
  echo "battery before $t threads: $("$ADB" -s "$P" shell dumpsys battery | grep -E ' level:| temperature:' | tr -s ' ' | tr '\n' ' ')"
  "$ADB" -s "$P" shell am instrument -w -r -e class app.pocketcalc.pet.PetModelDeviceTest#timing -e threads $t \
    app.pocketcalc.debug.test/androidx.test.runner.AndroidJUnitRunner > "$OUT/threads_$t.txt" 2>&1
  on || dropped "during $t threads"
  grep -E "INSTRUMENTATION_STATUS: (verify_ms|load_ms|ram_|warmup|summary)|OK \(|FAILURES|shortMsg|Exception" "$OUT/threads_$t.txt" | sed 's/INSTRUMENTATION_STATUS: //'
done
echo "ALL RUNS DONE"
