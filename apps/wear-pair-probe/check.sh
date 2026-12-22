#!/usr/bin/env bash
# check.sh <debug|release|link> <folder with plain.apk probe-debug.apk probe-release.apk> <repo with server deps> <new work folder>
# Pairs the app on a running emulator with a dev server (Replay, no logins) and starts threads. Exits 1 on a failure.
# "debug" pairs with the real debug build, then puts the probe over it. "release" does all of it in the shrunk build. "link" only uploads over a link that dies.
set -u
kind=$1; A=$(cd "$2" && pwd); D=$(cd "$3" && pwd); mkdir -p "$4"; O=$(cd "$4" && pwd); H=$(cd "$(dirname "$0")" && pwd)
N=${NODE26:-$(node -p process.execPath)}; P=io.github.quintond.wristline; port=13872; B=http://127.0.0.1:$port; failed=0; ids=()
adb() { timeout 60 "${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb" -s "${SERIAL:-emulator-5580}" "$@"; }
ok() { echo "ok   $1: $2"; }; bad() { echo "FAIL $1: $2"; failed=1; }
has() { case $2 in *"$3"*) ok "$1" "$2";; *) bad "$1" "wanted '$3', got '$2'";; esac; }
send() { adb shell "am broadcast --include-stopped-packages -n $P/.$1" | tr -d '\r' | tr '\n' ' ' | sed -n 's/.*data="\(.*\)" *$/\1/p'; } # Keystore errors span lines
start() { # start <check name> <text>: a start that must work
  local out; out=$(send "StartReceiver -e op start -e project $project -e text '$2'"); has "$1" "$out" "Started "; note "${out#Started }" "$2"; }
note() { ids+=("$1"); "$N" -e 'const f=require("fs"),[,p,i,t]=process.argv;const s=f.existsSync(p)?JSON.parse(f.readFileSync(p)):{};s[i]=t;f.writeFileSync(p,JSON.stringify(s))' "$O/sent.json" "$1" "$2"; }

fetch() { curl -sSfL --retry 4 -m 90 -o "$O/$1" "$2" && echo "$3  $O/$1" | sha256sum -c - || { echo "STOPPED: could not download $1, which says nothing about the app. Rerun this job."; exit 2; }; }
jfk=https://github.com/ggml-org/whisper.cpp/raw/master/samples/jfk.wav; jfksum=59dfb9a4acb36fe2a2affc14bacbee2920ff435cb13cc314a08c13f66ba7860e
if [ "$kind" = link ]; then # HTTPS to a stand-in server over a link that dies during the upload: the upload must end, not hang.
  "$N" "$H/slow.mjs" "$A/key.pem" "$A/cert.pem" 13890 & slow=$!
  python3 -I "$H/slow-link.py" 13894 13891 50000 100000 & link=$!
  trap 'kill $slow $link 2>/dev/null; wait 2>/dev/null' EXIT
  adb uninstall $P >/dev/null 2>&1; adb install -r -g "$A/probe-debug.apk" | tail -1
  fetch jfk.wav "$jfk" "$jfksum"; tail -c 352000 "$O/jfk.wav" > "$O/said.pcm"; adb push "$O/said.pcm" /data/local/tmp/said.pcm >/dev/null; adb shell chmod 644 /data/local/tmp/said.pcm
  adb shell am start -n $P/.MainActivity >/dev/null # in front, so that Android does not freeze the app
  # Not through adb reverse, whose buffers can swallow the whole upload.
  has "started" "$(send "StartReceiver -e op dead -e address https://10.0.2.2:13894")" "Going"
  for _ in $(seq 18); do sleep 5; end=$(send "StartReceiver -e op end"); case $end in ended*) break;; esac; done
  has "a dead link ends the upload" "$end" "ended after"
  has "other timeouts still work" "$(send "StartReceiver -e op watchdog")" "timed out"
  [ $failed = 0 ] && echo "ALL OK link" || echo "SOME FAILED link"; exit $failed
fi

mkdir -p "$O/home" "$O/project" "$O/state"; unset T3CODE_HOME T3CODE_LAN T3CODE_THREAD_ID
# The real home has no part in this: an empty HOME hides provider logins, so no real model is called.
(cd "$D" && HOME="$O/home" exec "$N" apps/server/src/bin.ts serve --mode web --host 127.0.0.1 --port $port --base-dir "$O/state" --dev-url http://127.0.0.1:5832 --no-browser) > "$O/server.log" 2>&1 & server=$!
trap 'kill $server 2>/dev/null; wait $server 2>/dev/null' EXIT
for _ in $(seq 90); do curl -sf -o /dev/null $B/.well-known/t3/environment && break; sleep 1; done
owner=$(cd "$D" && "$N" apps/server/src/bin.ts auth pairing create --base-dir "$O/state" --dev-url http://127.0.0.1:5832 --ttl 5m --json 2>"$O/pair.err" | "$N" -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>process.stdout.write(JSON.parse(s).credential))')
project=$("$N" "$H/oracle.mjs" setup $B "$owner" "$O/project" "$O/state.json") || { tail -20 "$O/server.log" "$O/pair.err"; exit 1; }
new() { "$N" "$H/oracle.mjs" code "$O/state.json" "$@"; }
R=orchestration:read; W=orchestration:operate; code=$(new $R $W); reader=$(new $R)

adb uninstall $P >/dev/null 2>&1; adb logcat -c
[ "$kind" = debug ] && first=plain || first=probe-release
adb install -r -g "$A/$first.apk" | tail -1
adb reverse tcp:$port tcp:$port >/dev/null
pair() { send "PairReceiver -e address $1 -e code $2"; }
has "plain HTTP to another address is blocked" "$(pair http://10.0.2.2:$port $code)" "CLEARTEXT"
has "a code that can only read" "$(pair http://localhost:$port $reader)" "Refused"
has "pair, with the code that the blocked try kept" "$(pair http://localhost:$port $code)" "Paired with"
has "the code works once" "$(pair http://localhost:$port $code)" "Refused"
[ "$kind" = debug ] && adb install -r -g "$A/probe-debug.apk" | tail -1
adb shell am force-stop $P
has "an address is needed" "$(send "PairReceiver -e code x")" "Needs an address"
info=$(send "StartReceiver -e op info"); has "key and pairing outlive the process" "$info" "encoded=false pairings=1 waiting=false"
start "start a thread" "Fix the flaky login test, please"
adb shell am force-stop $P; start "start another after a stop" "Schrijf een café-menu"
has "the terminal stays closed" "$(send "StartReceiver -e op terminal")" "missing required scope"

say() { send "StartReceiver -e op say -e project $project"; }
fetch jfk.wav "$jfk" "$jfksum"
tail -c 352000 "$O/jfk.wav" > "$O/said.pcm"; adb push "$O/said.pcm" /data/local/tmp/said.pcm >/dev/null; adb shell chmod 644 /data/local/tmp/said.pcm
has "no speech model yet" "$(say)" "no speech model"
store=$(dirname "$(find "$O/state" -name statev2.sqlite | head -1)")/speech/models; mkdir -p "$store"
h=https://huggingface.co/handy-computer
fetch m.gguf $h/moonshine-tiny-gguf/resolve/f5c11906eba3f44cf305eed30feb9cbfb0b4b9d0/moonshine-tiny-Q8_0.gguf 2fd348d7b38f97d309cc3ec6848f3f57f537b80244950f07d2637e463f95a3a1 && mv "$O/m.gguf" "$store/moonshine-tiny-Q8_0.gguf"
fetch v.gguf $h/silero-vad-v6.2-gguf/resolve/97bbd75179f535e4708bccdf61e9278b8b60dfc7/silero-vad-v6.2-F32.gguf 0d871a800c420fdd5d1b17a3aea4296d1c39608f0ff4a9295eb76457eb1c88e6 && mv "$O/v.gguf" "$store/silero-vad-v6.2-F32.gguf"
"$N" "$H/oracle.mjs" model "$O/state.json" handy-computer/moonshine-tiny-gguf | tail -c 200
# Android logs what a broadcast returns, so the words are not in it: the count at the end compares them on the server.
out=$(say); has "a recording becomes a thread" "$out" "heard="; out=${out#Started }
note "${out%% *}" "And so my fellow Americans ask not what your country can do for you as what you can do for your country."

adb reverse --remove tcp:$port
has "no route to the server" "$(send "StartReceiver -e op start -e project $project -e text 'Sent later'")" "Failed"
adb shell am force-stop $P; adb reverse tcp:$port tcp:$port >/dev/null
has "kept while it waits" "$(send "StartReceiver -e op info")" "waiting=true"
out=$(send "StartReceiver -e op send"); has "sent once the server is back" "$out" "Started "; note "${out#Started }" "Sent later"

locked() { adb shell dumpsys trust | tr -d '\r' | grep -oE 'deviceLocked=[01]' | head -1; }
adb shell "locksettings set-pin 1234; input keyevent SLEEP; sleep 8"
has "the watch is locked" "$(locked)" "deviceLocked=1"
out=$(send "StartReceiver -e op start -e project $project -e text 'From a locked watch'"); has "a locked watch cannot sign" "$out" "key of this watch"
adb shell "locksettings clear --old 1234; input keyevent WAKEUP; wm dismiss-keyguard; sleep 2"
has "the watch is unlocked, and has no PIN" "$(locked)" "deviceLocked=0"
out=$(send "StartReceiver -e op send"); has "the same start works after that" "$out" "Started "; note "${out#Started }" "From a locked watch"

adb logcat -d > "$O/logcat.txt"; lines=$(wc -l < "$O/logcat.txt")
leaks=$(grep -cE "$code|$reader|Sent later|From a locked watch|flaky login|café-menu|your country" "$O/logcat.txt"); [ "$lines" -gt 100 ] && [ "$leaks" = 0 ] && ok "nothing said or secret in the log" "$lines lines" || { bad "log" "$leaks of $lines lines"; grep -E "$code|$reader|Sent later|From a locked watch|flaky login|café-menu|your country" "$O/logcat.txt" | cut -c1-300 | head -5; }
SENT="$O/sent.json" "$N" "$H/oracle.mjs" count "$O/state.json" "${ids[@]}" || failed=1
[ $failed = 0 ] && echo "ALL OK $kind" || echo "SOME FAILED $kind"; exit $failed
