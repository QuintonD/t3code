#!/usr/bin/env bash
# check.sh <debug.apk> <new work folder> <part...>: the pairing screen by touch on a running emulator, with server.mjs beside it (small enough for Parasite).
# "setup" installs and must come first. Parts: setup kept link wrongfield moved reader long large. 15 to 60 s each; exits 1 on a failure. Pictures in <folder>/shots.
set -u
here() { (cd "$1" && { pwd -W 2>/dev/null || pwd; }); } # Windows: D:/... , which adb and node take without conversion
A=$(here "$(dirname "$1")")/$(basename "$1"); mkdir -p "$2/shots"; O=$(here "$2"); shift 2; H=$(here "$(dirname "$0")")
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL="*" # Git Bash rewrites /dev/tty and /data/... for adb
python3() { command "${PYTHON:-python3}" "$@" | tr -d '\r'; return "${PIPESTATUS[0]}"; } # "command", or it calls itself for ever. Python on Windows prints CRLF
N=${NODE26:-$(type -P node)}; P=io.github.quintond.wristline; X=$O/ui.xml; failed=0; C=ABCD2345EFGH; B=http://localhost; : > "$O/tokens"; echo none > "$O/fault"
adb() { timeout 40 "${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb" -s emulator-5580 "$@"; }
"$N" "$H/server.mjs" "$O" > "$O/server.log" 2>&1 & server=$!; trap 'kill $server 2>/dev/null; adb shell settings put system font_scale 1.0' EXIT
ok() { echo "ok   $1"; }; bad() { echo "FAIL $1: $2"; failed=1; }
is() { [ "$2" = "$3" ] && ok "$1" || bad "$1" "want '$3', got '$2'"; }
dump() { adb exec-out uiautomator dump /dev/tty 2>/dev/null | sed 's/UI hier.*//' > "$X"; }
# node <text or label> <xy|text>: the middle or the text of the first node that shows more than 24 px (12 dp) of itself
node() { python3 -I - "$X" "$1" "$2" <<'Y'
import sys, re, xml.etree.ElementTree as E
try: root = E.parse(sys.argv[1]).getroot()
except Exception: sys.exit(1)
want = sys.argv[2]
for n in root.iter("node"):
    t = n.get("text") or ""
    if want in (t, n.get("content-desc")) or (want[-1] == "*" and t.startswith(want[:-1])):
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
        if d - b > 24: print(t if sys.argv[3] == "text" else f"{(a + c) // 2} {(b + d) // 2}"); sys.exit(0)
sys.exit(1)
Y
}
see() { local i; for i in 1 2 3 4 5 6; do dump; node "$2" xy >/dev/null && { ok "$1"; return 0; }; done; bad "$1" "no '$2': $(grep -oE 'text="[^"]+"' "$X" | tr '\n' ' ')"; return 1; }
tap() { local i xy; for i in 1 2 3 4 5 6; do dump; xy=$(node "$1" xy) && { adb shell input tap $xy; sleep 0.7; return 0; }; adb shell input swipe 192 280 192 150 250; sleep 0.4; done; bad "tap" "no '$1'"; exit 1; }
# adb cannot type while Gboard is open; with it closed by Back the text goes straight into the field.
keyboard() { local i; for i in $(seq 40); do adb shell dumpsys input_method | grep -q "mInputShown=$1" && return; sleep 0.25; done; bad "keyboard" "never $1"; exit 1; }
type() { tap "$1"; keyboard true; sleep 0.5; adb shell input keyevent BACK; keyboard false; sleep 0.4; adb shell "input text '$2'"; sleep 0.7; }
holds() { local i; for i in 1 2 3 4 5 6; do dump; node "$2" xy >/dev/null && break; adb shell input swipe 192 280 192 200 250; done
  node "$2" xy >/dev/null && is "$1" "$(node "$2" text)" "$3" || bad "$1" "no field '$2' on screen"; }
shot() { adb exec-out screencap -p > "$O/shots/$1.png"; }
calm() { [ -r "/sys/fs/cgroup/user.slice/user-$(id -u).slice/user@$(id -u).service/memory.pressure" ] || return 0; local i; for i in $(seq 40); do [ "$(awk '/^full/ { sub("avg10=", "", $2); print int($2) }' "/sys/fs/cgroup/user.slice/user-$(id -u).slice/user@$(id -u).service/memory.pressure")" -lt 4 ] && return; sleep 1; done; }
# As the launcher starts it. Another intent the second time would put a new home over the form that Android restored.
launch() { adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $P/.MainActivity >/dev/null; }
form() { adb shell am force-stop $P; launch; tap "Pair a computer"; }
# Android ends the app behind the watch face, then the user opens it again from the launcher.
ended() { local pid i; pid=$(adb shell pidof $P | tr -d '\r'); [ -n "$pid" ] || { bad "end" "never ran"; return; }; adb shell input keyevent HOME
  for i in $(seq 20); do sleep 2; adb shell am kill $P; [ -z "$(adb shell pidof $P | tr -d '\r')" ] && break; done # am kill does nothing until some seconds after the app is covered
  [ -z "$(adb shell pidof $P | tr -d '\r')" ] && ok "Android ended the app" || bad "end" "still runs"; launch; sleep 1; }
address() { adb shell run-as $P cat no_backup/pairings.json 2>/dev/null | python3 -I -c 'import sys,json; print(" ".join(v["address"] for v in json.load(sys.stdin).values()))' 2>/dev/null; }
setup_part() { calm; echo "     apps/wear is $(git -C "$H" rev-parse HEAD:apps/wear 2>/dev/null)"; adb shell "settings put system screen_off_timeout 1800000; svc power stayon true; input keyevent WAKEUP"; adb push "$A" /data/local/tmp/app.apk >/dev/null; adb shell pm uninstall $P >/dev/null; calm; adb shell pm install -r -g /data/local/tmp/app.apk; calm; is "the build under test" "$(adb shell "md5sum \$(pm path $P | cut -d: -f2)" | cut -d' ' -f1)" "$(md5sum < "$A" | cut -d' ' -f1)"
  adb reverse tcp:13901 tcp:13901 >/dev/null; adb reverse tcp:13902 tcp:13902 >/dev/null; }
kept_part() { form; type "Link or address" "studio.example"; type "Code" "$C"; holds "typed" "Code" "$C"; ended; holds "the address is kept" "Link or address" "studio.example"; shot kept; holds "the code is not" "Code" ""; }
link_part() { form; type "Link or address" "https://studio.example/pair#token=$C"; ended; holds "a link leaves its address" "Link or address" "studio.example"; holds "and an empty code" "Code" ""; }
wrongfield_part() { local text; for text in "$C" "studio.example$C" "${C}studio.example"; do form; type "Link or address" "$text"; holds "typed" "Link or address" "$text"; ended; holds "$text is not kept" "Link or address" ""; done; }
moved_part() { adb shell am broadcast --include-stopped-packages -n $P/.PairReceiver -e address "$B:13901" -e code CODE | grep -o 'Paired with[^"]*'; is "known at" "$(address)" "$B:13901/"; : > "$O/tokens"
  form; type "Link or address" "$B:13902/#token=$C"; tap "Pair"; see "asks" "Use a new address?"; shot moved; see "names both" "$B:13902 instead of $B:13901*"; see "the button shows without scrolling" "Use new address"; is "no code sent before the answer" "$(cat "$O/tokens")" ""
  tap "Cancel"; see "cancel returns to the form" "Link or address"; is "and keeps the address" "$(address)" "$B:13901/"; tap "Pair"; see "asks again" "Use a new address?"; tap "Use new address"; see "takes it when told" "Paired with $B:13902"; is "and saves it" "$(address)" "$B:13902/"; }
reader_part() { adb shell pm clear $P >/dev/null; echo reader > "$O/fault"; form; type "Link or address" "$B:13901/#token=$C"; tap "Pair"; see "a code that can only read" "That code cannot start work*"; shot reader; see "the field shows without scrolling" "Link or address"; is "nothing saved" "$(address)" ""; echo none > "$O/fault"; }
# A known address as long as a tunnel's. Only a picture and an answer: how much of the button shows is judged by hand.
long_part() { adb shell pm clear $P >/dev/null; adb shell am broadcast --include-stopped-packages -n $P/.PairReceiver -e address "$B:13901" -e code CODE >/dev/null; adb shell run-as $P sed -i "s/localhost:13901/f3a9c17e5b2d8046.tunnels.example-computers.com/" no_backup/pairings.json
  is "known at a long address" "$(address)" "http://f3a9c17e5b2d8046.tunnels.example-computers.com/"; form; type "Link or address" "$B:13902/#token=$C"; tap "Pair"; see "asks" "Use a new address?"; shot moved-long; tap "Use new address"; see "and can be answered" "Paired with $B:13902"; }
# Last: the largest text of Wear OS, whose pictures are looked at by hand.
large_part() { adb shell pm clear $P >/dev/null; adb shell am broadcast --include-stopped-packages -n $P/.PairReceiver -e address "$B:13901" -e code CODE >/dev/null; adb shell settings put system font_scale 1.24; sleep 2
  form; type "Link or address" "$B:13902/#token=$C"; tap "Pair"; see "asks with the largest text" "Use a new address?"; shot moved-large; tap "Use new address"; see "and can be answered" "Paired with $B:13902"; adb shell settings put system font_scale 1.0; }
sleep 1; adb logcat -G 4M; adb logcat -c
for part in "$@"; do [ "$(adb shell echo up | tr -d '\r')" = up ] || { echo "FAIL the emulator is gone"; exit 1; }; from=$SECONDS; ("${part}_part"; exit $failed) || failed=1; echo "ok   part $part took $((SECONDS - from)) s"; done
adb logcat -d > "$O/logcat.txt"; is "no code in $(wc -l < "$O/logcat.txt") log lines" "$(grep -c "$C" "$O/logcat.txt")" 0; is "no crash" "$(grep -c "FATAL EXCEPTION" "$O/logcat.txt")" 0
[ $failed = 0 ] && echo "ALL OK $*" || echo "SOME FAILED $*"; exit $failed
