#!/usr/bin/env bash
# ui.sh <debug|release> <folder with plain.apk and probe-release.apk> <repo with server deps> <new work folder> <part...>
# paste comes before refused and moved, and moved last: it leaves the pairing at another address.
# Drives the pairing screen by touch and keyboard on a running emulator, against a dev server (Replay, no logins).
# SERVER=no leaves the server out, which fits on Parasite: only keys, bad, offline, font and large work then. Parts: keys bad paste moved refused offline font large. Release has no run-as, so there only the screen is compared; it runs the probe,
# since the real release refuses plain HTTP. Prints its pictures as base64 lines "IMG <name> <data>": shots.sh turns a log back into files.
set -u
kind=$1; K=$(cd "$2" && pwd); D=$(cd "$3" && pwd); mkdir -p "$4"; O=$(cd "$4" && pwd); shift 4
H=$(cd "$(dirname "$0")" && pwd); N=${NODE26:-$(node -p process.execPath)}
P=io.github.quintond.wristline; S=emulator-5580; failed=0; mkdir -p "$O/shots"; echo ABCD2345EFGH > "$O/codes"; X=$O/ui.xml
adb() { timeout 40 "${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb" -s $S "$@"; }
ok() { echo "ok   $1"; }; bad() { echo "FAIL $1: $2"; failed=1; }
dump() { adb exec-out uiautomator dump /dev/tty 2>/dev/null | sed 's/UI hier.*//' > "$X"; }
# at <text or label>: the middle of the first node that has it
at() { python3 -I - "$X" "$1" <<'Y'
import sys, re, xml.etree.ElementTree as E
try: root = E.parse(sys.argv[1]).getroot()
except Exception: sys.exit(1)
for n in root.iter("node"):
    if sys.argv[2] in (n.get("text"), n.get("content-desc")) or (sys.argv[2] == "[sS]ad" and (n.get("text") or "").strip().lower() == "sad") or (sys.argv[2][-1] == "*" and (n.get("text") or "").startswith(sys.argv[2][:-1])):
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
        if d - b > 8: print((a + c) // 2, (b + d) // 2); sys.exit(0)
sys.exit(1)
Y
}
see() { # see <check> <text>: waits for it
  local i; for i in 1 2 3 4 5 6; do dump; at "$2" >/dev/null && { ok "$1"; return 0; }; done; bad "$1" "no '$2' on screen: $(grep -oE 'text="[^"]+"' "$X" | tr '\n' ' ')"; return 1; }
tap() { local i xy; for i in 1 2 3 4 5 6; do dump; xy=$(at "$1") && { adb shell input tap $xy; sleep 0.7; return 0; }; adb shell input swipe 192 300 192 130 300; sleep 0.4; done; bad "tap" "no '$1'"; return 1; }
# adb's typing never leaves Gboard while its keyboard is open (seen 2026-12-23). With the keyboard closed by Back it goes straight into the field.
type() { tap "$1" && sleep 1.5 && adb shell input keyevent BACK && sleep 0.8 && adb shell "input text '$2'" && sleep 0.7; }
# The tick of Gboard on Wear OS 6, for the part that types on its keys.
tick() { adb shell dumpsys input_method | grep -q "mInputShown=true" || { bad "keyboard" "not shown"; return; }; local w; w=$(adb shell wm size | tail -1 | grep -oE "[0-9]+x" | tr -d x); adb shell input tap $((w * 83 / 100)) $((w * 285 / 1000)); sleep 1; }
shot() { adb exec-out screencap -p > "$O/shots/$1.png"; }
code() { new "$@" | tee -a "$O/codes"; }
new() { "$N" "$H/oracle.mjs" code "$O/state.json" "$@"; }
saved() { adb shell run-as $P cat no_backup/pairings.json 2>/dev/null; }
address() { saved | python3 -I -c 'import sys,json; print(" ".join(v["address"] for v in json.load(sys.stdin).values()))' 2>/dev/null; }
form() { adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; tap "Pair a computer"; }
is() { [ $kind = release ] && return; [ "$2" = "$3" ] && ok "$1" || bad "$1" "want '$3', got '$2'"; }
R=orchestration:read; W=orchestration:operate; B=http://localhost
mkdir -p "$O/home" "$O/project" "$O/state"; unset T3CODE_HOME T3CODE_LAN T3CODE_THREAD_ID
if [ "${SERVER:-yes}" = yes ]; then
(cd "$D" && HOME="$O/home" exec "$N" apps/server/src/bin.ts serve --mode web --host 127.0.0.1 --port 13872 --base-dir "$O/state" --dev-url http://127.0.0.1:5832 --no-browser) > "$O/server.log" 2>&1 & server=$!
trap 'kill $server 2>/dev/null; wait $server 2>/dev/null' EXIT
for _ in $(seq 90); do curl -sf -o /dev/null http://127.0.0.1:13872/.well-known/t3/environment && break; sleep 1; done
owner=$(cd "$D" && "$N" apps/server/src/bin.ts auth pairing create --base-dir "$O/state" --dev-url http://127.0.0.1:5832 --ttl 5m --json 2>"$O/pair.err" | "$N" -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>process.stdout.write(JSON.parse(s).credential))')
"$N" "$H/oracle.mjs" setup http://127.0.0.1:13872 "$owner" "$O/project" "$O/state.json" || { tail -20 "$O/server.log" "$O/pair.err"; exit 1; }
fi
adb uninstall $P >/dev/null 2>&1; adb logcat -c; [ $kind = debug ] && apk=plain || apk=probe-release; adb push "$K/$apk.apk" /data/local/tmp/app.apk >/dev/null; adb shell pm install -r -g /data/local/tmp/app.apk
adb reverse tcp:13872 tcp:13872 >/dev/null; adb reverse tcp:13873 tcp:13872 >/dev/null
bad_part() { form; shot form; tap "Pair"; see "nothing typed is refused" "That is not an address*"
  type "Link or address" "http://10.0.2.2:13872";  type "Code" "ABCD2345EFGH"; tap "Pair"; see "plain HTTP is refused" "That address is not encrypted*"; is "nothing saved" "$(saved)" ""; }
paste_part() { local c; c=$(code $R $W); form; type "Link or address" "$B:13872/pair#token=$c"; see "the link is in" "$B:13872/pair*"; at "Code" >/dev/null && bad "the code field goes away" "still there" || ok "the code field goes away"
  shot link; tap "Pair"; see "paired with a link" "Paired with http://localhost:13872"; shot paired; is "saved without the code" "$(address)" "$B:13872/"; tap "Done"; see "Done goes home" "Dictate"; see "home names the computer" "Paired with http://localhost:13872"; shot home; }
moved_part() { local c; [ $kind = release ] || [ "$(address)" = "$B:13872/" ] || { bad "moved" "run paste first"; return; }
  c=$(code $R $W); form; type "Link or address" "$B:13873"; type "Code" "$c"; tap "Pair"; see "a known computer elsewhere asks" "This watch knows*"; shot moved
  tap "Cancel"; see "cancel returns to the form" "Link or address"; is "and keeps the old address" "$(address)" "$B:13872/"
  # The same code again: it still works only if the first try never sent it.
  form; type "Link or address" "$B:13873/#token=$c"; tap "Pair"; see "asks again" "This watch knows*"; tap "Use new address"; see "takes the new one when told" "Paired with http://localhost:13873"; is "and saves it" "$(address)" "$B:13873/"; }
refused_part() { local c before; before=$(saved); form; type "Link or address" "$B:13872/#token=ABCD2345EFGH"; tap "Pair"; see "a wrong code" "That code is wrong*"; shot refused
  c=$(code $R); form; type "Link or address" "$B:13872/#token=$c"; tap "Pair"; see "a code that can only read" "The computer does not let*"; shot reader
  c=$(grep -oE 'pair#token=[0-9A-Z]+' "$O/server.log" | head -1 | cut -d= -f2); echo "$c" >> "$O/codes"; form; type "Link or address" "$B:13872/#token=$c"; tap "Pair"; see "the code a server starts with" "That code signs in for one hour*"; shot hour; is "pairings untouched" "$(saved)" "$before"; }
# Real taps on the keys of Gboard (s, a, d on a 384 px screen), then the tick or Back: the form must still hold the text.
keys_part() { local way end want; for way in taps; do for end in tick back; do form; tap "Link or address"; sleep 1.5; want=sad
  if [ $way = taps ]; then for xy in "76 224" "38 224" "114 224"; do adb shell input tap $xy; sleep 0.5; done; else adb shell "input text sad"; fi; sleep 0.7; shot keys-$way-$end
  echo "info $way, keyboard open: $(adb shell 'uiautomator dump --windows /sdcard/w.xml >/dev/null; cat /sdcard/w.xml' | grep -oE '(<window |text="[^"]+"|type="[^"]+"|focused="true"|title="[^"]*")' | tr -d '\r' | tr '\n' ' ' | cut -c1-700)"
  [ $end = tick ] && tick || adb shell input keyevent BACK; sleep 1.2; see "text by $way stays after $end" "[sS]ad"; shot keys-$way-$end-after; done; done; }
offline_part() { form; type "Link or address" "$B:13899/#token=ABCD2345EFGH"; tap "Pair"; see "no server there" "T3 Code did not answer*"; shot offline; }
font_part() { form; type "Link or address" "studio.example"; adb shell settings put system font_scale 1.24; sleep 2; see "a new font size keeps what was typed" "studio.example"; shot font; adb shell settings put system font_scale 1.0; }
large_part() { adb shell "settings put system font_scale 1.24"; sleep 2; form; shot large-text; tap "Pair"; see "Pair is reached with the largest text" "That is not an address*"; shot large-text-end; adb shell settings put system font_scale 1.0; sleep 2
  adb shell wm size 454x454; sleep 2; form; shot size-454; adb shell wm size reset; }
for part in "$@"; do at=$SECONDS; "${part}_part"; echo "ok   part $part took $((SECONDS - at)) s"; done
adb logcat -d > "$O/logcat.txt"; leaks=$(grep -cE "$(paste -sd'|' "$O/codes")" "$O/logcat.txt"); [ "$leaks" = 0 ] && [ "$(wc -l < "$O/logcat.txt")" -gt 100 ] && ok "no code in $(wc -l < "$O/logcat.txt") log lines" || bad "log" "$leaks lines hold a code"
crash=$(grep -c "FATAL EXCEPTION" "$O/logcat.txt"); [ "$crash" = 0 ] && ok "no crash" || bad "crash" "$(grep -A8 "FATAL EXCEPTION" "$O/logcat.txt" | head -9)"
for f in "$O"/shots/*.png; do base64 -w 900 "$f" | sed "s/^/IMG $(basename "$f" .png) /"; done
[ $failed = 0 ] && echo "ALL OK $*" || echo "SOME FAILED $*"; exit $failed
