#!/usr/bin/env bash
# The quick on-phone run, for when the phone is free for only a few minutes. Debug build only (app.pocketcalc.debug);
# it never touches app.pocketcalc. Builds nothing: build first with
#   .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
# then
#   bash tools/pet_phone_quick.sh [adb serial]
#
# 1. installs both APKs (adb install -r), pushes the model only if it's missing or the wrong size, checks its SHA-256
# 2. timing: a warm-up reply, then 3 replies each at 2 and 4 threads, resting 15 s in between
# 3. 20 sample replies at whichever was faster
# Stops at 10 minutes, or as soon as the phone disconnects. Every result is written to app/build/pet-phone-quick/
# the moment it arrives; progress.txt says what finished.
set -u
START=$(date +%s)
LIMIT=600
P=${1:-10BEAN0MX8001J4}
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ADB="$ANDROID_HOME/platform-tools/adb"; [ -f "$ADB.exe" ] && ADB="$ADB.exe"
AAPT=$(ls -d "$ANDROID_HOME"/build-tools/*/ | tail -1)aapt2; [ -f "$AAPT.exe" ] && AAPT="$AAPT.exe"
APK="$ROOT/app/build/outputs/apk"
OUT="$ROOT/app/build/pet-phone-quick"
MODEL="$ROOT/test_model/pet-brain-1.5b-q4_k_m.gguf"
SIZE=397813184
PIN=3a99a8d53ee20257ec95363a1c066286d25a828ae5ebbb9a4167911970779269
RUNNER=app.pocketcalc.debug.test/androidx.test.runner.AndroidJUnitRunner
PUSHED=/sdcard/Android/data/app.pocketcalc.debug/files/pet-brain-q4_k_m.gguf
PRIVATE=no_backup/pet/pet-brain-q4_k_m.gguf
mkdir -p "$OUT"
: > "$OUT/progress.txt"
: > "$OUT/results.txt"

log() { echo "$(date +%H:%M:%S) $*" | tee -a "$OUT/progress.txt"; }
left() { echo $(( LIMIT - ($(date +%s) - START) )); }
on() { [ "$("$ADB" -s "$P" get-state 2>/dev/null)" = "device" ]; }
finished() { grep -h " DONE " "$OUT/progress.txt" | sed 's/^.* DONE //' | tr '\n' ';'; }
stop() { log "STOPPED: $1"; log "finished: $(finished)"; exit "${2:-2}"; }
rest() { log "resting $1 s"; sleep "$1"; on || stop "the phone disconnected while resting"; }

# One test, output streamed straight into its file; cut off at the 10-minute mark.
run() {
  local name=$1; shift
  local secs; secs=$(left)
  [ "$secs" -gt 20 ] || stop "out of time before $name" 0
  timeout "$secs" "$ADB" -s "$P" shell am instrument -w -r "$@" "$RUNNER" > "$OUT/$name.txt" 2>&1
  local rc=$?
  if [ $rc -eq 124 ]; then
    "$ADB" -s "$P" shell am force-stop app.pocketcalc.debug 2>/dev/null
    log "$name cut off at the 10-minute mark"
  fi
  on || stop "the phone disconnected during $name"
  if grep -q "OK (1 test)" "$OUT/$name.txt"; then log "DONE $name"; else log "$name did not pass: see $OUT/$name.txt"; fi
}

# Only ever the debug build and its test.
app=$("$AAPT" dump badging "$APK/debug/app-debug.apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
target=$("$AAPT" dump xmltree --file AndroidManifest.xml "$APK/androidTest/debug/app-debug-androidTest.apk" | sed -n 's/.*targetPackage.*="\([^"]*\)".*/\1/p' | head -1)
[ "$app" = "app.pocketcalc.debug" ] && [ "$target" = "app.pocketcalc.debug" ] || stop "wrong package (app=$app, test target=$target)" 3
on || stop "no phone on adb ($P)" 2
log "phone connected; app=$app, test targets $target"

"$ADB" -s "$P" install -r "$APK/debug/app-debug.apk" | tail -1 | tee -a "$OUT/progress.txt"
"$ADB" -s "$P" install -r "$APK/androidTest/debug/app-debug-androidTest.apk" | tail -1 | tee -a "$OUT/progress.txt"
on || stop "the phone disconnected while installing"
log "DONE install"

# The model: waiting in the pushed folder, or already moved into private storage. Push only if neither is whole.
pushed=$("$ADB" -s "$P" shell "stat -c %s $PUSHED 2>/dev/null" | tr -d '\r')
private=$("$ADB" -s "$P" shell "run-as app.pocketcalc.debug stat -c %s $PRIVATE 2>/dev/null" | tr -d '\r')
if [ "$pushed" != "$SIZE" ] && [ "$private" != "$SIZE" ]; then
  log "model missing or wrong size (pushed=${pushed:-none}, private=${private:-none}): pushing"
  "$ADB" -s "$P" shell mkdir -p "$(dirname $PUSHED)"
  "$ADB" -s "$P" push "$MODEL" "$PUSHED" > "$OUT/push.txt" 2>&1 || stop "the phone disconnected while pushing the model"
fi
if [ "$("$ADB" -s "$P" shell "stat -c %s $PUSHED 2>/dev/null" | tr -d '\r')" = "$SIZE" ]; then
  sum=$("$ADB" -s "$P" shell "sha256sum $PUSHED" | cut -d' ' -f1)
else
  sum=$("$ADB" -s "$P" shell "run-as app.pocketcalc.debug sha256sum $PRIVATE" | cut -d' ' -f1)
fi
on || stop "the phone disconnected while checking the model"
[ "$sum" = "$PIN" ] || stop "model SHA-256 is $sum, expected $PIN" 4
log "DONE model sha256 matches the pin"
echo "model sha256 $sum (matches the pin)" >> "$OUT/results.txt"

# Timing: 3 replies at 2 threads, rest, 3 at 4.
best=2
best_avg=999999
for t in 2 4; do
  [ "$t" = 4 ] && rest 15
  echo "battery before $t threads: $("$ADB" -s "$P" shell dumpsys battery | grep -E ' level:| temperature:' | tr -s ' ' | tr -d '\r' | tr '\n' ' ')" >> "$OUT/results.txt"
  run "timing_$t" -e class app.pocketcalc.pet.PetModelDeviceTest#timing -e threads "$t" -e replies 3
  grep -E "INSTRUMENTATION_STATUS: (verify_ms|load_ms|ram_|warmup|reply_|summary)=" "$OUT/timing_$t.txt" | sed "s/INSTRUMENTATION_STATUS: /[$t threads] /" >> "$OUT/results.txt"
  avg=$(sed -n 's/.*summary=threads=[0-9]* avg=\([0-9]*\) ms.*/\1/p' "$OUT/timing_$t.txt" | head -1)
  [ -n "$avg" ] && [ "$avg" -lt "$best_avg" ] && { best=$t; best_avg=$avg; }
done
log "faster: $best threads (avg ${best_avg} ms)"
echo "faster: $best threads" >> "$OUT/results.txt"

# Twenty replies at the faster setting, each saved as it arrives.
rest 15
run "replies" -e class app.pocketcalc.pet.PetSpeakerDeviceTest#twentyReplies -e threads "$best"
grep -E "INSTRUMENTATION_STATUS: r[0-9]+=" "$OUT/replies.txt" | sed 's/INSTRUMENTATION_STATUS: //' >> "$OUT/results.txt"
log "replies saved: $(grep -c 'INSTRUMENTATION_STATUS: r[0-9]*=' "$OUT/replies.txt")/20"
log "ALL DONE in $(( $(date +%s) - START )) s. Results: $OUT/results.txt"
