#!/usr/bin/env bash
# T7 on HK1 Max: real key dispatch, captures, latency, safe Wi-Fi fixture, idle and closed-menu fps.
# Build/deploy T7 first. This checker does not install, change HOME, reboot, or open Android settings.
# Usage: scripts/check-t7.sh [gate shader latency wifi idle fps]
# Foreground only. Backups and all OWN fixtures are restored/archived even after failure.
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh
R=/sdcard/MediaPlayer
RUN="$(date +%Y%m%d-%H%M%S)-$$"
OUT="logs/check-t7/run-$RUN"
CAP="hwtest/captures/t7/$RUN"
ARCHIVE="$R/_to_delete/check-t7-$RUN"
SOLID="t7-$RUN-solid.frag"
HEAVY="t7-$RUN-heavy.frag"
SSID="t7-$(date +%m%d%H%M%S)-$$"
PASSWORD=73829164 # Public, fictitious fixture only; never send to a real access point.
FILES=(settings.json settings.bak settings.json.tmp settings.bak.tmp perf.json perf.json.tmp "shaders/$SOLID" "shaders/$HEAVY")
PASS=0 FAIL=0 RESTORE=0 WIFI_CREATED=0 INITIAL_NETWORK=
mkdir -p "$OUT/backup" "$CAP"
chmod 700 "$OUT"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/report.txt"; }
result() {
  local code=$1 name=$2 evidence=$3
  evidence="${evidence//$'\r'/}"; evidence="${evidence//$'\n'/; }"
  if (( code == 0 )); then PASS=$((PASS+1)); log "PASS $name: $evidence"
  else FAIL=$((FAIL+1)); log "FAIL $name: $evidence"; fi
}
metric() { local name=$1 value code; shift; value="$(python3 scripts/check-t7-metrics.py "$@" 2>&1)"; code=$?; result "$code" "$name" "$value"; return "$code"; }
# adb shell rejoins arguments; protect every argument for the second (Android) shell, including bc.
rq() { printf "'%s'" "$(printf %s "$1" | sed "s/'/'\\\\''/g")"; }
S() { local a cmd=; for a in "$@"; do cmd="$cmd $(rq "$a")"; done; A shell "$cmd" </dev/null; }
bc() { S am broadcast -a com.pocaille.mediaplayer.DEBUG -p "$PKG" "$@" > "$OUT/broadcast.txt"; }
keys() { S input keyevent "$@" > "$OUT/input.txt"; }
save_log() { A logcat -d -v time </dev/null > "$OUT/$1.logcat.txt"; }
menu() {
  bc --es cmd menu-status || return 1
  A logcat -d -v brief MediaPlayer.RemoteMenu:I '*:S' </dev/null > "$OUT/menu.logcat.txt" || return 1
  python3 scripts/check-t7-metrics.py state "$OUT/menu.logcat.txt" > "$OUT/menu.json"
}
check() {
  python3 - "$OUT/menu.json" "$1" <<'PY'
import json,sys
try:
 d=json.load(open(sys.argv[1]));sys.exit(0 if eval(sys.argv[2],{'d':d}) else 1)
except (ValueError,KeyError,TypeError): sys.exit(1)
PY
}
wait_menu() {
  local predicate=$1 n
  for n in {1..20}; do if menu && check "$predicate"; then return 0; fi; sleep 0.25; done
  return 1
}
field() { python3 - "$OUT/menu.json" "$1" <<'PY'
import json,sys
d=json.load(open(sys.argv[1]))
for k in sys.argv[2].split('.'): d=d[k]
print(d if d is not None else '')
PY
}
select_row() {
  menu || return 1
  local count
  count="$(python3 - "$OUT/menu.json" "$1" <<'PY'
import json,sys
d=json.load(open(sys.argv[1])); ids=[r['id'] for r in d['rows']]
if sys.argv[2] not in ids: sys.exit(1)
print((ids.index(sys.argv[2])-d['selected'])%len(ids))
PY
)" || return 1
  local n; for ((n=0;n<count;n++)); do keys KEYCODE_DPAD_DOWN || return 1; done
  menu && check "d['row'] == '$1'"
}
close_menu() { local n; for n in {1..5}; do keys KEYCODE_BACK || return 1; done; wait_menu "d['open'] is False"; }
open_menu() { keys KEYCODE_1 KEYCODE_1 KEYCODE_3 KEYCODE_7 && wait_menu "d['open'] and d['screen']=='MAIN'"; }
open_wifi() {
  menu || return 1
  local revision; revision="$(field scanRevision)"
  select_row wifi && keys KEYCODE_DPAD_CENTER && wait_menu "d['screen']=='WIFI' and d['scanRevision']>$revision"
}
capture() { A exec-out screencap -p </dev/null > "$CAP/$1.png" && metric "capture-$1" png "$CAP/$1.png"; }
type_keys() {
  local path="$OUT/keyboard-keys.txt" key
  python3 scripts/check-t7-metrics.py type "$@" > "$path" || return 1
  while IFS= read -r key; do [[ -z "$key" ]] || keys "$key" || return 1; done < "$path"
}
solid() {
  close_menu || return 1
  bc --es file "$SOLID" --ei fade 0 --ez adaptive false --es step 960x540 --es minstep 320x180 --ez textEnabled false --ez imageEnabled false --ez stats false || return 1
  wait_menu "d['background']['background']=='$SOLID' and not d['background']['transitioning']"
}
backup() {
  local f state
  for f in "${FILES[@]}"; do
    mkdir -p "$OUT/backup/$(dirname "$f")"
    state="$(S sh -c 'if test -f "$1"; then echo present; elif test -d "$2"; then echo absent; else exit 2; fi' sh "$R/$f" "$R")" || return 1
    state="${state//$'\r'/}"
    case "$state" in
      present) A pull "$R/$f" "$OUT/backup/$f" </dev/null > "$OUT/pull.txt" 2>&1 || return 1 ;;
      absent) echo "$f" >> "$OUT/absent.txt" ;;
      *) return 1 ;;
    esac
  done
}
cleanup_wifi() {
  (( WIFI_CREATED == 1 )) || return 0
  close_menu && open_menu && open_wifi || return 1
  local id
  id="$(python3 - "$OUT/menu.json" "$SSID" <<'PY'
import json,sys
d=json.load(open(sys.argv[1])); rows=[r for r in d['rows'] if r['label']==sys.argv[2] and r['id'].startswith('saved:')]
if not rows: print(''); sys.exit(0)
ident=int(rows[0]['id'].split(':')[1])
if ident == d['currentNetworkId']: sys.exit(1)
print(ident)
PY
)" || return 1
  [[ -n "$id" ]] || { WIFI_CREATED=0; return 0; }
  select_row "forget:$id" && keys KEYCODE_DPAD_CENTER && wait_menu "d['screen']=='FORGET'" || return 1
  select_row confirm && keys KEYCODE_DPAD_CENTER || return 1
  wait_menu "d['screen']=='WIFI' and not any(r['label']=='$SSID' and r['id'].startswith('saved:') for r in d['rows'])" || return 1
  WIFI_CREATED=0
}
restore() {
  (( RESTORE == 1 )) || return 0
  RESTORE=0
  local code=0 f focus
  cleanup_wifi || { result 1 cleanup-wifi "own fixture=$SSID remains; current network was never forgotten or changed by this test"; code=1; }
  S am force-stop "$PKG" || code=1
  S mkdir -p "$ARCHIVE" || code=1
  for f in "${FILES[@]}"; do
    if [[ -f "$OUT/backup/$f" ]]; then
      A push "$OUT/backup/$f" "$R/$f" </dev/null > "$OUT/restore-push.txt" 2>&1 || code=1
    elif grep -Fxq "$f" "$OUT/absent.txt"; then
      S mkdir -p "$ARCHIVE/$(dirname "$f")" || code=1
      S sh -c 'if test -f "$1"; then mv "$1" "$2"; fi' sh "$R/$f" "$ARCHIVE/$f" || code=1
    fi
  done
  S am start -n "$ACT" > "$OUT/restore-start.txt" || code=1
  sleep 3
  focus="$(S dumpsys window windows | grep mCurrentFocus | tr -d '\r')"
  [[ "$focus" == *"$PKG.MainActivity"* ]] || code=1
  result "$code" restore "settings/perf restored; focus=$focus; backups=$OUT/backup archive=$ARCHIVE"
}
finish() {
  local code=$?
  trap - EXIT
  restore
  log "RESULT: $PASS passed, $FAIL failed; logs=$OUT captures=$CAP; visual review required (TESTS.md)"
  (( code == 0 && FAIL == 0 )) && exit 0
  exit 1
}
trap finish EXIT
trap 'exit 130' INT TERM
prepare() {
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  S dumpsys package "$PKG" > "$OUT/package.txt" || return 1
  grep -Eq 'versionName=0\.(7-t7|8-t8|9-t16)' "$OUT/package.txt" || { result 1 installed-version "T7 APK required; build then scripts/deploy.sh --no-build first"; return 1; }
  backup || { result 1 backup "incomplete; no box files changed"; return 1; }
  RESTORE=1
  python3 - "$OUT" "$SOLID" <<'PY'
import json,sys
from pathlib import Path
out=Path(sys.argv[1]); s={}
for name in ['settings.json','settings.bak']:
 try:
  s=json.loads((out/'backup'/name).read_text()); break
 except (OSError,ValueError): pass
s.update(menuCode='0000', background={'mode':'shader','shader':{'file':sys.argv[2]},'playlist':{'fadeMs':0}},
         render={'adaptive':False,'maxStep':'960x540','minStep':'320x180'},text={'enabled':False},image={'enabled':False},debug={'showStats':False})
(out/'settings.json').write_text(json.dumps(s))
(out/'solid.frag').write_text('void mainImage(out vec4 o,in vec2 p){o=vec4(0.12549,0.25098,0.37647,1.0);}\n')
PY
  S am force-stop "$PKG" || return 1
  S mkdir -p "$R/shaders" || return 1
  A push "$OUT/settings.json" "$R/settings.json" </dev/null > "$OUT/push-settings.txt" || return 1
  A push "$OUT/solid.frag" "$R/shaders/$SOLID" </dev/null > "$OUT/push-solid.txt" || return 1
  A push test-shaders/test-heavy.frag "$R/shaders/$HEAVY" </dev/null > "$OUT/push-heavy.txt" || return 1
  A logcat -c </dev/null || return 1
  S am start -n "$ACT" > "$OUT/start.txt" || return 1
  wait_menu "d['background']['background']=='$SOLID' and not d['background']['transitioning']" || return 1
  open_menu || return 1
  sleep 1.2; menu || return 1
  INITIAL_NETWORK="$(field currentNetworkId)"
  close_menu || return 1
  result 0 ready "T7 foreground; code=0000; constant background; initialNetworkId=${INITIAL_NETWORK:-none}"
}
case_gate() {
  solid || return 1
  capture closed || return 1
  keys KEYCODE_1 KEYCODE_1 KEYCODE_3 KEYCODE_8 KEYCODE_MENU KEYCODE_DPAD_CENTER KEYCODE_ENTER KEYCODE_DPAD_UP KEYCODE_DPAD_DOWN KEYCODE_DPAD_LEFT KEYCODE_DPAD_RIGHT KEYCODE_BACK KEYCODE_0 KEYCODE_9 || return 1
  capture wrong-code || return 1
  metric closed-keys-invisible compare "$CAP/closed.png" "$CAP/wrong-code.png" closed || return 1
  menu && check "not d['open']"; result "$?" wrong-code-state "menuOpen=$(field open)"
  sleep 3.1 # Clear the deliberately wrong suffix before entering the valid code.
  open_menu || return 1
  capture open || return 1
  metric code-opens-left-column compare "$CAP/closed.png" "$CAP/open.png" open || return 1
  keys KEYCODE_BACK && wait_menu "not d['open']" || return 1
  capture back || return 1
  metric back-closes compare "$CAP/closed.png" "$CAP/back.png" closed
}
case_shader() {
  solid && open_menu && select_row shader || return 1
  capture shader-before || return 1
  keys KEYCODE_DPAD_RIGHT || return 1
  wait_menu "d['background']['background']!='$SOLID' and not d['background']['transitioning']" || return 1
  capture shader-right || return 1
  metric shader-right-visible compare "$CAP/shader-before.png" "$CAP/shader-right.png" changed || return 1
  result 0 shader-right "shown=$(field background.background); inspect shader-before/right PNGs"
  keys KEYCODE_DPAD_LEFT || return 1
  wait_menu "d['background']['background']=='$SOLID' and not d['background']['transitioning']" || return 1
  capture shader-left || return 1
  metric shader-left-restores compare "$CAP/shader-before.png" "$CAP/shader-left.png" background
}
case_latency() {
  close_menu || return 1
  bc --es file "$HEAVY" --ei fade 0 --ez adaptive false --es step 960x540 --es minstep 320x180 || return 1
  wait_menu "d['background']['background']=='$HEAVY' and not d['background']['transitioning']" || return 1
  sleep 3
  menu || return 1; cp "$OUT/menu.json" "$OUT/heavy-closed.json"
  A logcat -c </dev/null || return 1
  open_menu || return 1
  sleep 0.4
  menu || return 1; cp "$OUT/menu.json" "$OUT/heavy-open.json"
  local n; for n in {1..12}; do keys KEYCODE_DPAD_DOWN || return 1; sleep 0.08; keys KEYCODE_DPAD_UP || return 1; sleep 0.08; done
  sleep 0.2; save_log latency
  metric key-to-draw-heavy latency "$OUT/latency.logcat.txt" 25 || return 1
  capture heavy-menu || return 1
  close_menu && menu || return 1
  cp "$OUT/menu.json" "$OUT/heavy-restored.json"
  local measured code
  measured="$(python3 - "$OUT" <<'PY'
import json,sys
from pathlib import Path
p=Path(sys.argv[1]); a,b,c=[json.loads((p/f'heavy-{n}.json').read_text())['background'] for n in ['closed','open','restored']]
ladder=['960x540','640x360','480x270','320x180']
ok=ladder.index(b['step'])==ladder.index(a['step'])+1 and c['step']==a['step']==c['normalStep']
print(f"before={a['step']} open={b['step']} after={c['step']} normal={c['normalStep']}; temporary only")
sys.exit(0 if ok else 1)
PY
)"; code=$?; result "$code" temporary-rung-restored "$measured"
  solid
}
case_wifi() {
  solid && open_menu && open_wifi || return 1
  wait_menu "d['screen']=='WIFI' and d['currentNetworkId'] is not None" || return 1
  [[ "$(field currentNetworkId)" == "$INITIAL_NETWORK" ]] || return 1
  capture wifi || return 1
  result 0 wifi-current "currentNetworkId=$(field currentNetworkId); current SSID and signal strengths require PNG review"
  # Never select a saved Connect row. A unique, non-visible SSID is added with Save only.
  check "not any(r['label']=='$SSID' for r in d['rows'])" || return 1
  select_row add && keys KEYCODE_DPAD_CENTER && wait_menu "d['screen']=='KEYBOARD'" || return 1
  type_keys "$SSID" done || return 1
  wait_menu "d['screen']=='KEYBOARD' and d['textLength']==0" || return 1
  type_keys "$PASSWORD" || return 1
  capture password-clear || return 1
  menu && check "d['textLength']==8" || return 1
  WIFI_CREATED=1
  type_keys '' save || return 1
  wait_menu "d['screen']=='NETWORK' and d['status']=='Saved (not connected)'" || return 1
  [[ "$(field currentNetworkId)" == "$INITIAL_NETWORK" ]] || return 1
  keys KEYCODE_BACK && wait_menu "d['screen']=='WIFI'" || return 1
  local id
  id="$(python3 - "$OUT/menu.json" "$SSID" <<'PY'
import json,sys
d=json.load(open(sys.argv[1])); print(next(r['id'].split(':')[1] for r in d['rows'] if r['label']==sys.argv[2] and r['id'].startswith('saved:')))
PY
)" || return 1
  result 0 wifi-save-only "ownNetworkId=$id currentNetworkId=$(field currentNetworkId) unchanged"
  select_row "forget:$id" && keys KEYCODE_DPAD_CENTER && wait_menu "d['screen']=='FORGET'" || return 1
  capture forget-confirmation || return 1
  select_row confirm && keys KEYCODE_DPAD_CENTER || return 1
  wait_menu "d['screen']=='WIFI' and not any(r['id']=='saved:$id' for r in d['rows'])" || return 1
  WIFI_CREATED=0
  [[ "$(field currentNetworkId)" == "$INITIAL_NETWORK" ]]; result "$?" wifi-forget "ownNetworkId=$id removed; currentNetworkId=$(field currentNetworkId) initial=$INITIAL_NETWORK"
  save_log wifi
  if grep -Fq "$PASSWORD" "$OUT/wifi.logcat.txt"; then result 1 wifi-no-password-in-log "fixture password found in logcat"; else result 0 wifi-no-password-in-log "fixture password absent from logcat"; fi
  S cat "$R/settings.json" > "$OUT/settings-after-wifi.json" || return 1
  if grep -Fq "$PASSWORD" "$OUT/settings-after-wifi.json"; then result 1 wifi-no-password-in-settings "fixture password found"; else result 0 wifi-no-password-in-settings "fixture password absent from settings.json"; fi
}
case_idle() {
  solid && open_menu || return 1
  menu || return 1; cp "$OUT/menu.json" "$OUT/idle-start.json"
  sleep 31
  menu && check "not d['open']" || return 1
  save_log idle
  metric auto-close idle "$OUT/idle-start.json" "$OUT/idle.logcat.txt"
}
case_fps() {
  solid || return 1
  bc --es file pixel-tunnel.frag --ez adaptive false --es step 960x540 --ei fade 0 || return 1
  wait_menu "d['background']['background']=='pixel-tunnel.frag' and not d['background']['transitioning']" || return 1
  sleep 2; A logcat -c </dev/null || return 1
  sleep 12; save_log fps
  local measured code
  measured="$(python3 scripts/check-t4-metrics.py fps "$OUT/fps.logcat.txt" 2>&1)"; code=$?
  result "$code" closed-menu-60fps "$measured; unchanged T4 thresholds"
}
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(gate shader latency wifi idle fps)
for c in "${CASES[@]}"; do case "$c" in gate|shader|latency|wifi|idle|fps) ;; *) result 1 arguments "unknown case=$c"; exit 2 ;; esac; done
prepare || { result 1 preparation "see $OUT; remaining cases cannot run"; exit 1; }
for c in "${CASES[@]}"; do "case_$c" || result 1 "$c-complete" "case interrupted; inspect $OUT/menu.json and logcat; restoration still runs"; done
exit 0
