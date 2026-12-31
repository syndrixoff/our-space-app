#!/usr/bin/env bash
# Tries LiteRT-LM models as Mochi: downloads each one, checks it, has both partners of the invented couples talk to it on a
# phone with the app's own prompt, and writes the answers and speeds side by side.
#
#   tools/try_models.sh download          only fetch and check the files (models/, which git ignores)
#   tools/try_models.sh test [name...]    test them on the phone (needs the debug app and its test APK installed)
#   tools/try_models.sh report            write build/try_models/report.md again
#
# Needs bash, curl, sha256sum, node and adb. With several devices set ANDROID_SERIAL. Tests app.pocketcalc.debug only.
set -u
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1
ADB=${ADB:-adb}
OUT=build/try_models
APP=app.pocketcalc.debug
FILES=/sdcard/Android/data/$APP/files
mkdir -p "$OUT"
# name | Hugging Face repository | file
MODELS="
LFM3-1.7B|litert-community/LFM3-1.7B-LiteRT|LFM3-1.7B_int4_gpu_ekv2048.litertlm
MiniCPM5-1B|litert-community/MiniCPM5-1B|minicpm_wi4b32_wi8_afp32_gpu_opt.litertlm
MiniCPM-V-4.7-1B|litert-community/MiniCPM-V-4.7-1B|MiniCPM-V-4.7-1B_int8.litertlm
Qwen3.5-0.8B|litert-community/Qwen3.5-0.8B|Qwen3.5-0.8B_int8_fast_prefill_gpu_composite_v0200.litertlm
Qwen3.5-0.8B-small|litert-community/Qwen3.5-0.8B|Qwen3.5-0.8B_mixed48_h1024.litertlm
Qwen2.5-1.5B|litert-community/Qwen2.5-1.5B-Instruct|Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm
"

fetch() { # repository file
  local to=models/${1#*/}/$2 want
  want=$(curl -sfL -m 30 "https://huggingface.co/api/models/$1/tree/main?recursive=true" |
    node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const f=JSON.parse(s).find(f=>f.path===process.argv[1]);console.log(f.lfs.oid)})' "$2") || return 1
  mkdir -p "${to%/*}"
  if [ ! -f "$to" ]; then
    local again # a stalled connection is dropped after 20 s and picked up where it was
    for again in 1 2 3 4 5 6 7 8 9 10; do
      curl -sfL -C - --speed-limit 50000 --speed-time 20 "https://huggingface.co/$1/resolve/main/$2" -o "$to.part" && break
      [ $again = 10 ] && return 1
      sleep 2
    done
    mv "$to.part" "$to"
  fi
  if [ "$(sha256sum "$to" | cut -d' ' -f1)" = "$want" ]; then echo "ok $2"; else echo "WRONG CHECKSUM $2"; return 1; fi
}

try() { # name file
  "$ADB" push "$2" "$FILES/try.litertlm" >/dev/null && "$ADB" shell chmod 666 "$FILES/try.litertlm" || return 1
  local from
  for from in 0 11 22; do # in three parts, so a crash loses little
    "$ADB" shell am instrument -w -r -e class app.pocketcalc.pet.LfmTalkDeviceTest -e path try.litertlm -e name "$1" \
      -e from $from -e count 11 $APP.test/androidx.test.runner.AndroidJUnitRunner > "$OUT/$1.$from.log"
    grep -E '^OK|FAILURES|Process crashed|AssertionError' "$OUT/$1.$from.log" | head -2 | sed "s/^/$1 from $from: /"
  done
  "$ADB" exec-out cat "$FILES/talk_$1.jsonl" > "$OUT/$1.jsonl"
  "$ADB" shell rm "$FILES/try.litertlm" "$FILES/talk_$1.jsonl"
}

each() { echo "$MODELS" | grep '|' | while IFS='|' read -r name repo file; do "$1" "$name" "$repo" "$file" "${@:2}" < /dev/null; done; }
one_try() {
  local name=$1 file=models/${2#*/}/$3; shift 3
  if [ $# -gt 0 ] && [[ " $* " != *" $name "* ]]; then return; fi
  try "$name" "$file"
}

case ${1:-all} in
  download) echo "$MODELS" | grep '|' | { while IFS='|' read -r _ repo file; do fetch "$repo" "$file" < /dev/null & done; wait; } ;;
  test) shift; "$ADB" push data/couples/talk_cases.jsonl $FILES/ >/dev/null; "$ADB" shell chmod 666 $FILES/talk_cases.jsonl
    each one_try "$@"; node tools/try_models_report.mjs "$OUT" ;;
  report) node tools/try_models_report.mjs "$OUT" ;;
  all) "$0" download && "$0" test ;;
  *) sed -n '2,10p' "$0" ;;
esac
