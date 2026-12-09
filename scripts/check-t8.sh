#!/usr/bin/env bash
# T8 on HK1 Max: video background. Loop seam (frames lost), text over the video, volume by /api/settings and
# by the 0000 menu (AudioFlinger track gain on the HDMI output), menu latency over the video, 5 switches
# video <-> shader through the black, playlist mixing a video with shaders, missing / damaged / removed file.
# Build/deploy T8 first. No install, no launcher change, no reboot. Backups restored, own fixtures archived
# in _to_delete/ (never deleted), even after a failure.
# Usage: scripts/check-t8.sh [loop volume latency switch playlist missing]   T8_VIDEO=path/to/1080p.mp4
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh
R=/sdcard/MediaPlayer
VIDEO_SRC="${T8_VIDEO:-media/videos/test-1080p30.mp4}"
[[ -f "$VIDEO_SRC" ]] || VIDEO_SRC="$HOME/Claude/ShaderPusher/MediaPlayer/media/videos/test-1080p30.mp4"
RUN="$(date +%Y%m%d-%H%M%S)-$$"
OUT="logs/check-t8/run-$RUN"
CAP="hwtest/captures/t8/$RUN"
ARCHIVE="$R/_to_delete/check-t8-$RUN"
VID="t8-$RUN.mp4"; BAD="t8-$RUN-bad.mp4"; GONE="t8-$RUN-gone.mp4"; MISSING="t8-$RUN-missing.mp4"
SHADER=plasma.frag
FILES=(settings.json settings.bak settings.json.tmp settings.bak.tmp perf.json perf.json.tmp "videos/$VID" "videos/$BAD" "videos/$GONE")
PASS=0 FAIL=0 RESTORE=0 PID=
BASE="http://$BOX:8080"
mkdir -p "$OUT/backup" "$CAP"
chmod 700 "$OUT"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/report.txt"; }
result() {
  local code=$1 name=$2 evidence=$3
  evidence="${evidence//$'\r'/}"; evidence="${evidence//$'\n'/; }"
  if (( code == 0 )); then PASS=$((PASS+1)); log "PASS $name: $evidence"
  else FAIL=$((FAIL+1)); log "FAIL $name: $evidence"; fi
}
metric() { local name=$1 value code; shift; value="$(python3 scripts/check-t8-metrics.py "$@" 2>&1)"; code=$?; result "$code" "$name" "$value"; return "$code"; }
rq() { printf "'%s'" "$(printf %s "$1" | sed "s/'/'\\\\''/g")"; }
S() { local a cmd=; for a in "$@"; do cmd="$cmd $(rq "$a")"; done; A shell "$cmd" </dev/null; }
bc() { S am broadcast -a com.pocaille.mediaplayer.DEBUG -p "$PKG" "$@" > "$OUT/broadcast.txt"; }
keys() { S input keyevent "$@" > "$OUT/input.txt"; }
save_log() { A logcat -d -v time </dev/null > "$OUT/$1.logcat.txt"; }
capture() { A exec-out screencap -p </dev/null > "$CAP/$1.png"; }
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
  local predicate=$1 tries=${2:-20} n
  for ((n=0;n<tries;n++)); do if menu && check "$predicate"; then return 0; fi; sleep 0.5; done
  return 1
}
shown() { wait_menu "d['background']['background']=='$1' and not d['background']['transitioning']" "${2:-30}"; }
field() { python3 -c 'import json,sys
d=json.load(open(sys.argv[1]))
for k in sys.argv[2].split("."): d=d[k]
print(d if d is not None else "")' "$OUT/menu.json" "$1"; }
pid() { S pidof "$PKG" | tr -d '\r'; }
same_pid() { local p; p="$(pid)"; [[ -n "$p" && "$p" == "$PID" ]]; }
patch() {
  local http
  http="$(curl --silent --show-error --connect-timeout 2 --max-time 10 --config "$OUT/auth.curl" -X PATCH \
    -H 'Content-Type: application/json' --data-binary "$1" "$BASE/api/settings" -o "$OUT/patch.json" -w '%{http_code}' 2>"$OUT/patch.err")"
  [[ "$http" == 200 ]]
}
open_menu() { keys KEYCODE_1 KEYCODE_1 KEYCODE_3 KEYCODE_7 && wait_menu "d['open'] and d['screen']=='MAIN'"; }
close_menu() { local n; for n in 1 2 3; do keys KEYCODE_BACK || return 1; done; wait_menu "d['open'] is False"; }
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
restore() {
  (( RESTORE == 1 )) || return 0
  RESTORE=0
  local code=0 f focus
  S am force-stop "$PKG" || code=1
  S mkdir -p "$ARCHIVE/videos" || code=1
  for f in "${FILES[@]}"; do
    if [[ -f "$OUT/backup/$f" ]]; then
      A push "$OUT/backup/$f" "$R/$f" </dev/null > "$OUT/restore-push.txt" 2>&1 || code=1
    elif grep -Fxq "$f" "$OUT/absent.txt"; then
      S sh -c 'if test -f "$1"; then mv "$1" "$2"; fi' sh "$R/$f" "$ARCHIVE/$f" || code=1
    fi
  done
  S am start -n "$ACT" > "$OUT/restore-start.txt" || code=1
  sleep 3
  focus="$(S dumpsys window windows | grep mCurrentFocus | tr -d '\r')"
  [[ "$focus" == *"$PKG.MainActivity"* ]] || code=1
  result "$code" restore "settings/perf restored; own videos archived in $ARCHIVE; focus=$focus"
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
  command -v curl >/dev/null && command -v ffmpeg >/dev/null || { result 1 tools "curl and ffmpeg are required"; return 1; }
  [[ -f "$VIDEO_SRC" ]] || { result 1 video "test video missing: $VIDEO_SRC (scripts/make-test-video.sh or T8_VIDEO=…)"; return 1; }
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  S dumpsys package "$PKG" > "$OUT/package.txt" || return 1
  grep -Eq 'versionName=0\.(8-t8|9-t16)' "$OUT/package.txt" || { result 1 installed-version "T8 APK required; build then scripts/deploy.sh --no-build first"; return 1; }
  backup || { result 1 backup "incomplete; no box files changed"; return 1; }
  RESTORE=1
  python3 - "$OUT" "$VID" <<'PY'
import json,os,sys
from pathlib import Path
out=Path(sys.argv[1]); s={}
for name in ['settings.json','settings.bak']:
 try:
  s=json.loads((out/'backup'/name).read_text()); break
 except (OSError,ValueError): pass
pin=str(s.get('menuCode','0000'))
s.update(menuCode=pin, background={'mode':'video','video':{'file':sys.argv[2],'volume':0.8},'shader':{'file':'plasma.frag'},'playlist':{'fadeMs':600,'intervalSec':60,'shuffle':False}},
         render={'adaptive':False,'maxStep':'960x540','minStep':'320x180'},
         text={'enabled':True,'source':'fixed','fixed':'MELESUL3.TV Été 0000','sizePct':8,'anchor':'bottom-center','outline':True},
         image={'enabled':False},debug={'showStats':False})
(out/'settings.json').write_text(json.dumps(s, ensure_ascii=False))
(out/'login-request.json').write_text(json.dumps({'pin':pin})); os.chmod(out/'login-request.json',0o600)
(out/'bad.mp4').write_bytes(b'\x00\x00\x00\x18ftypmp42' + os.urandom(65536))
PY
  S am force-stop "$PKG" || return 1
  S mkdir -p "$R/videos" || return 1
  A push "$OUT/settings.json" "$R/settings.json" </dev/null > "$OUT/push-settings.txt" || return 1
  A push "$VIDEO_SRC" "$R/videos/$VID" </dev/null > "$OUT/push-video.txt" || return 1
  A push "$OUT/bad.mp4" "$R/videos/$BAD" </dev/null > "$OUT/push-bad.txt" || return 1
  A logcat -c </dev/null || return 1
  S am start -n "$ACT" > "$OUT/start.txt" || return 1
  shown "$VID" 40 || { result 1 first-video "not shown: $(field background.background)"; return 1; }
  PID="$(pid)"
  local http n
  for n in {1..10}; do
    http="$(curl --silent --connect-timeout 1 --max-time 3 -H 'Content-Type: application/json' --data-binary "@$OUT/login-request.json" "$BASE/api/login" -o "$OUT/login.json" -w '%{http_code}' 2>/dev/null)"
    [[ "$http" == 200 ]] && break; sleep 1
  done
  [[ "$http" == 200 ]] || { result 1 login "HTTP=$http"; return 1; }
  python3 - "$OUT" <<'PY'
import json,os,sys
from pathlib import Path
out=Path(sys.argv[1]);t=json.loads((out/'login.json').read_text())['token']
(out/'auth.curl').write_text('header = "Authorization: Bearer '+t+'"\n');os.chmod(out/'auth.curl',0o600);os.chmod(out/'login.json',0o600)
PY
  result 0 ready "T8 foreground pid=$PID; video $VID shown with text; HTTP session open (credentials not printed)"
}
case_loop() {
  shown "$VID" || return 1
  sleep 63
  menu || return 1; cp "$OUT/menu.json" "$OUT/loop.json"
  metric loop-seam "loop" "$OUT/loop.json" 60 || true
  capture text-over-video-a; sleep 0.5; capture text-over-video-b
  metric video-moving moving "$CAP/text-over-video-a.png" "$CAP/text-over-video-b.png"
  ffmpeg -v error -y -i "$CAP/text-over-video-a.png" -vf crop=900:220:510:820 -q:v 3 "$CAP/text-crop.jpeg"
  save_log loop
  grep -E 'video seam|video gap' "$OUT/loop.logcat.txt" | sed 's/^.*VideoBackground([ 0-9]*): //' > "$OUT/seams.txt"
  result 0 loop-log "$(tr '\n' ';' < "$OUT/seams.txt")"
}
af_check() {
  local name=$1 volume=$2 n
  for n in 1 2 3 4 5 6; do
    sleep 0.5
    S dumpsys media.audio_flinger > "$OUT/af-$name.txt" || continue
    python3 scripts/check-t8-metrics.py audio "$OUT/af-$name.txt" "$PID" "$volume" > /dev/null 2>&1 && break
  done
  metric "$name" audio "$OUT/af-$name.txt" "$PID" "$volume"
}
case_volume() {
  shown "$VID" || return 1
  patch '{"background":{"video":{"volume":0}}}' || { result 1 api-volume-0 "PATCH failed: $(cat "$OUT/patch.err")"; return 1; }
  af_check api-volume-0 0
  patch '{"background":{"video":{"volume":0.8}}}' || return 1
  af_check api-volume-80 0.8
  open_menu && select_row volume || return 1
  keys KEYCODE_DPAD_LEFT || return 1
  wait_menu "[r for r in d['rows'] if r['id']=='volume'][0]['value']=='70%'" || return 1
  capture menu-volume
  af_check menu-volume-70 0.7
  keys KEYCODE_DPAD_RIGHT || return 1
  wait_menu "[r for r in d['rows'] if r['id']=='volume'][0]['value']=='80%'" || return 1
  af_check menu-volume-80 0.8
  close_menu
}
case_latency() {
  shown "$VID" || return 1
  A logcat -c </dev/null || return 1
  open_menu || return 1
  sleep 0.4
  local n; for n in {1..12}; do keys KEYCODE_DPAD_DOWN || return 1; sleep 0.08; keys KEYCODE_DPAD_UP || return 1; sleep 0.08; done
  sleep 0.2; save_log latency
  local v code
  v="$(python3 scripts/check-t7-metrics.py latency "$OUT/latency.logcat.txt" 25 2>&1)"; code=$?
  result "$code" menu-latency-over-video "$v; T7 threshold unchanged (<100 ms)"
  capture menu-over-video
  close_menu
}
case_switch() {
  local i code=0 t0 t1 evidence=
  patch '{"background":{"shader":{"file":"'"$SHADER"'"}}}' || return 1
  for i in 1 2 3 4 5; do
    t0=$(date +%s)
    patch '{"background":{"mode":"shader"}}' && shown "$SHADER" || { code=1; evidence="$evidence $i:shader-not-shown"; break; }
    t1=$(date +%s); capture "switch-$i-shader-a"; sleep 0.5; capture "switch-$i-shader-b"
    python3 scripts/check-t8-metrics.py moving "$CAP/switch-$i-shader-a.png" "$CAP/switch-$i-shader-b.png" > "$OUT/moving.txt" 2>&1 || { code=1; evidence="$evidence $i:shader-frozen($(cat "$OUT/moving.txt"))"; }
    patch '{"background":{"mode":"video"}}' && shown "$VID" || { code=1; evidence="$evidence $i:video-not-shown"; break; }
    capture "switch-$i-video-a"; sleep 0.5; capture "switch-$i-video-b"
    python3 scripts/check-t8-metrics.py moving "$CAP/switch-$i-video-a.png" "$CAP/switch-$i-video-b.png" > "$OUT/moving.txt" 2>&1 || { code=1; evidence="$evidence $i:video-frozen($(cat "$OUT/moving.txt"))"; }
    same_pid || { code=1; evidence="$evidence $i:process-changed($(pid))"; break; }
    evidence="$evidence $i:ok(shader $((t1-t0)) s, back $(( $(date +%s)-t1 )) s)"
  done
  save_log switch
  grep -cE 'FATAL|ANR in' "$OUT/switch.logcat.txt" > "$OUT/fatal.txt"
  [[ "$(cat "$OUT/fatal.txt")" == 0 ]] || { code=1; evidence="$evidence crash-in-log"; }
  grep -E 'stopped:|released in|ready in' "$OUT/switch.logcat.txt" | sed 's/^.*): //' > "$OUT/switch-times.txt"
  result "$code" switch-5x "pid=$PID kept;$evidence"
  metric switch-ui-block switch "$OUT/switch-times.txt"
}
case_playlist() {
  A logcat -c </dev/null || return 1
  patch '{"background":{"mode":"playlist","playlist":{"items":[{"file":"'"$SHADER"'"},{"file":"'"$VID"'"},{"file":"soft-rings.frag"}],"intervalSec":8,"shuffle":false,"fadeMs":600}}}' || return 1
  sleep 40
  save_log playlist
  local seq code
  seq="$(python3 scripts/check-t8-metrics.py visible "$OUT/playlist.logcat.txt")"
  python3 - "$seq" "$VID" "$SHADER" <<'PY'; code=$?
import sys
seq=sys.argv[1].split(); vid=sys.argv[2]; sh=sys.argv[3]
ok = vid in seq and sh in seq and 'soft-rings.frag' in seq and len(seq) >= 4
ok = ok and all(a != b for a, b in zip(seq, seq[1:]))
sys.exit(0 if ok else 1)
PY
  grep -q 'skipped' "$OUT/playlist.logcat.txt" && code=1
  same_pid || code=1
  result "$code" playlist-video-and-shaders "shown in order: $seq; pid kept"
  patch '{"background":{"mode":"video","playlist":{"intervalSec":60}}}' && shown "$VID"
}
case_missing() {
  A logcat -c </dev/null || return 1
  patch '{"background":{"mode":"video","video":{"file":"'"$MISSING"'"}}}' || return 1
  shown default.frag; result "$?" missing-file "shown=$(field background.background) for $MISSING (absent)"
  patch '{"background":{"video":{"file":"'"$BAD"'"}}}' || return 1
  shown default.frag; result "$?" damaged-file "shown=$(field background.background) for $BAD (random bytes)"
  capture damaged-default-shader
  # Removed while playing: moved into _to_delete (never deleted); the player must not freeze on its last frame.
  S cp "$R/videos/$VID" "$R/videos/$GONE" || return 1
  patch '{"background":{"video":{"file":"'"$GONE"'"}}}' && shown "$GONE" || { result 1 removed-file "$GONE not shown"; return 1; }
  local t0=$SECONDS
  S mkdir -p "$ARCHIVE/videos" && S mv "$R/videos/$GONE" "$ARCHIVE/videos/$GONE" || return 1
  shown default.frag 150; result "$?" removed-while-playing "shown=$(field background.background) $((SECONDS-t0)) s after the file was moved away"
  save_log missing
  same_pid; result "$?" no-crash "pid=$(pid) (start $PID); $(grep -cE 'FATAL|ANR in' "$OUT/missing.logcat.txt") FATAL/ANR lines"
  patch '{"background":{"video":{"file":"'"$VID"'"}}}' && shown "$VID"; result "$?" video-back "shown=$(field background.background)"
}
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(loop volume latency switch playlist missing)
for c in "${CASES[@]}"; do case "$c" in loop|volume|latency|switch|playlist|missing) ;; *) result 1 arguments "unknown case=$c"; exit 2 ;; esac; done
prepare || { result 1 preparation "see $OUT; remaining cases cannot run"; exit 1; }
for c in "${CASES[@]}"; do "case_$c" || result 1 "$c-complete" "case interrupted; inspect $OUT/menu.json and logcat; restoration still runs"; done
exit 0
