#!/usr/bin/env bash
# T13 on HK1 Max: plug and play. The LOCKED box (scripts/lockdown.sh, check-t16.sh status) must come back to an
# image on its own in every case, nobody touching it. Parts (default: all, in this order; one part per run keeps
# each run under 10 min):
#   reboots      5 graceful reboots in a row (svc power reboot; REBOOTS=n): time to the player's first image
#                (s since kernel start, logcat -v monotonic) and to ADB back (s since the reboot command)
#   savekill     kill -9 of the player (run-as) 0.35 to 0.8 s after a settings change, i.e. around the save
#                (500 ms later, temp file + fsync + rename): back to an image, settings.json valid each time
#   settings     settings.json empty, truncated, garbage bytes, wrong types, empty without settings.bak
#   files        shader missing / not GLSL, video missing / not a video, overlay font missing / not a font
#   nonet        Wi-Fi off, player restarted without network: image anyway; Wi-Fi back: ADB, panel, IP, mDNS
#   safemode     3 early crashes (debug_crash) -> safe mode (default shader), then out of it (API safe-mode-off)
#   bootvideo    svc power reboot while a 1080p video plays: back on the video
#   bootupload   svc power reboot during a 400 MiB upload from the panel route: back to an image, leftovers listed
# A real power cut cannot be simulated over ADB: TESTS.md T13 (to do with Jérome, unplug / plug back).
# Graceful reboots only, Wi-Fi always switched back on by an on-box script. No install. Settings files backed up
# and restored at the end, own fixtures moved to $R/_to_delete/ (never deleted), even after a failure.
# Needs the debug APK (debug_crash, DEBUG broadcast, run-as). SOAK_PIN (default 0000) = menu code of the box.
# Usage: scripts/soak.sh [reboots savekill settings files nonet safemode bootvideo bootupload]
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh
R=/sdcard/MediaPlayer
VIDEO_SRC="${T8_VIDEO:-media/videos/test-1080p30.mp4}"
[[ -f "$VIDEO_SRC" ]] || VIDEO_SRC="$HOME/Claude/ShaderPusher/MediaPlayer/media/videos/test-1080p30.mp4"
RUN="$(date +%Y%m%d-%H%M%S)-$$"
OUT="logs/soak/run-$RUN"
ARCHIVE="$R/_to_delete/soak-$RUN"
TAG="soak-$RUN"
FILES=(settings.json settings.bak settings.json.tmp settings.bak.tmp)
PASS=0 FAIL=0 RESTORE=0 TOKEN=
BASE="http://$BOX:8080"
PIN="${SOAK_PIN:-0000}"
mkdir -p "$OUT/backup"
chmod 700 "$OUT"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/report.txt"; }
result() {
  local code=$1 name=$2 evidence=$3
  evidence="${evidence//$'\r'/}"; evidence="${evidence//$'\n'/; }"
  if (( code == 0 )); then PASS=$((PASS+1)); log "PASS $name: $evidence"
  else FAIL=$((FAIL+1)); log "FAIL $name: $evidence"; fi
}
M() { python3 scripts/soak-metrics.py "$@" 2>&1; }
metric() { local name=$1 value code; shift; value="$(M "$@")"; code=$?; result "$code" "$name" "$value"; return "$code"; }
rq() { printf "'%s'" "$(printf %s "$1" | sed "s/'/'\\\\''/g")"; }
S() { local a cmd=; for a in "$@"; do cmd="$cmd $(rq "$a")"; done; A shell "$cmd" </dev/null | tr -d '\r'; }
admin() { S am broadcast -a com.pocaille.mediaplayer.ADMIN -p "$PKG" --es cmd status | sed -nE 's/.*data="(.*)".*/\1/p'; }
resumed() { S dumpsys activity activities | grep -m1 mResumedActivity; }
pid() { S pidof "$PKG"; }
mark() { S log -t SoakMark "$1"; }
logcat_to() { A logcat -d -v monotonic </dev/null > "$OUT/$1.logcat.txt"; }
capture() { A exec-out screencap -p </dev/null > "$OUT/$1.png" && M luma "$OUT/$1.png"; }
app_age() {   # seconds since the player process started (measure-reactivity.py app_age_s)
  local p; p="$(pid)"; [[ -n "$p" ]] || { echo 0; return; }
  S sh -c 'read up idle < /proc/uptime; s=$(cut -d")" -f2 /proc/$1/stat | cut -d" " -f21); echo "$up $s"' sh "${p%% *}" \
    | awk '{ printf "%d\n", $1 - $2 / 100 }'
}
# A kill less than 60 s after a launch counts as a silent death for the crash guard (P6456): wait 65 s.
settle() { local a; a="$(app_age)"; (( a >= 65 )) || { log "waiting $((65 - a)) s (player age $a s, P6456)"; sleep $((65 - a)); }; }

login() {
  local n body
  for n in $(seq 1 40); do
    body="$(curl -s -m 3 -X POST -H 'Content-Type: application/json' --data-binary "{\"pin\":\"$PIN\"}" "$BASE/api/login" 2>/dev/null)"
    TOKEN="$(printf %s "$body" | python3 -c 'import json,sys
try: print(json.load(sys.stdin).get("token",""))
except ValueError: print("")' 2>/dev/null)"
    [[ -n "$TOKEN" ]] && { printf 'header = "Authorization: Bearer %s"\n' "$TOKEN" > "$OUT/auth.curl"; return 0; }
    sleep 0.5
  done
  return 1
}
api() {   # api METHOD PATH [JSON] -> body in $OUT/api.json, true on 2xx
  local http
  http="$(curl -s -m 10 --config "$OUT/auth.curl" -X "$1" -H 'Content-Type: application/json' \
    ${3:+--data-binary "$3"} "$BASE$2" -o "$OUT/api.json" -w '%{http_code}' 2>/dev/null)"
  [[ "$http" == 2* ]]
}
state() { api GET /api/state || { login && api GET /api/state; } && cp "$OUT/api.json" "$OUT/state.json"; }
jcheck() { M json "$OUT/state.json" "$1" >/dev/null; }
# Wait until the API shows EXPR (default: any background, not in a fade), max $2 s.
wait_state() {
  local expr="${1:-d['ready'] and d['background'] and not d['transitioning']}" t0=$SECONDS
  while (( SECONDS - t0 < ${2:-40} )); do
    state && jcheck "$expr" && return 0
    sleep 1
  done
  return 1
}
# Wait for the first fully visible background after the SoakMark $1, max $2 s; metrics of that start.
wait_image_after() {
  local t0=$SECONDS
  while (( SECONDS - t0 < ${2:-40} )); do
    logcat_to "$1"
    M after "$OUT/$1.logcat.txt" "$1" >/dev/null && break
    sleep 1
  done
  metric "$1-image" after "$OUT/$1.logcat.txt" "$1"
}
patch() { api PATCH /api/settings "$1" || { login && api PATCH /api/settings "$1"; }; }
api_restart() { api POST /api/action '{"action":"restart"}' || { login && api POST /api/action '{"action":"restart"}'; }; }
box_lost() { log "STOP: box $SER not reachable any more; nothing else is tried (unplug / plug back with Jerome)"; exit 3; }

# Graceful reboot, then the box must show the player alone, locked, with an image. $1 = case name.
reboot_case() {
  local name=$1 t0 ok=1 back
  log "$name: svc power reboot"
  t0=$SECONDS
  S svc power reboot || true
  sleep 15
  while (( SECONDS - t0 < 165 )); do
    "$ADB" connect "$SER" >/dev/null 2>&1
    [[ "$(A get-state 2>/dev/null)" == device ]] && [[ "$(resumed)" == *"$PKG"* ]] && { ok=0; break; }
    sleep 3
  done
  back=$((SECONDS - t0))
  result $ok "$name-back" "player resumed and ADB back ${back} s after the reboot command"
  (( ok == 0 )) || box_lost
  local n
  for n in $(seq 1 30); do logcat_to "$name"; M boot "$OUT/$name.logcat.txt" "$PKG" >/dev/null && break; sleep 1; done
  metric "$name-first-image" boot "$OUT/$name.logcat.txt" "$PKG"
  local others; others=$(grep -E 'ActivityManager: Displayed ' "$OUT/$name.logcat.txt" | grep -v "$PKG" | sed -E 's/.*Displayed ([^ ]+).*/\1/' | tr '\n' ' ')
  [[ -z "$others" ]]; result $? "$name-only-player" "other activities displayed: ${others:-none}"
  local st; st=$(admin)
  [[ "$st" == *"lockTask=locked"* ]]; result $? "$name-locked" "$st"
  local l; l="$(capture "$name")"; result $? "$name-capture" "$l ($OUT/$name.png)"
}

backup() {
  local f st
  for f in "${FILES[@]}"; do
    st="$(S sh -c 'if test -f "$1"; then echo present; elif test -d "$2"; then echo absent; else exit 2; fi' sh "$R/$f" "$R")" || return 1
    case "$st" in
      present) A pull "$R/$f" "$OUT/backup/$f" </dev/null > "$OUT/pull.txt" 2>&1 || return 1 ;;
      absent) echo "$f" >> "$OUT/absent.txt" ;;
      *) return 1 ;;
    esac
  done
  touch "$OUT/absent.txt"
}
archive() { S sh -c 'mkdir -p "$2"; for f in $1; do test -e "$f" && mv "$f" "$2/"; done; true' sh "$1" "$ARCHIVE"; }
restore() {
  (( RESTORE == 1 )) || return 0
  RESTORE=0
  box_connect >/dev/null || { log "restore impossible: box unreachable; backups in $OUT/backup"; return; }
  S svc wifi enable >/dev/null
  local code=0 f
  archive "$R/shaders/$TAG-* $R/videos/$TAG-* $R/videos/.upload-*$TAG-* $R/fonts/$TAG-*"
  for f in "${FILES[@]}"; do
    if [[ -f "$OUT/backup/$f" ]]; then
      A push "$OUT/backup/$f" "$R/$f" </dev/null > "$OUT/restore-push.txt" 2>&1 || code=1
    elif grep -Fxq "$f" "$OUT/absent.txt"; then
      archive "$R/$f"
    fi
  done
  settle
  mark restore
  if login && api_restart; then :; else S am force-stop "$PKG" >/dev/null; fi
  wait_image_after restore 40 || code=1
  wait_state "" 20 || code=1
  local st; st=$(admin)
  result "$code" restore "settings restored from $OUT/backup, own files in $ARCHIVE; shown=$(M json "$OUT/state.json" "d['background']" | cut -c1-80); $st"
  local l; l="$(capture final)"; result $? final-capture "$l ($OUT/final.png)"
}
finish() {
  local code=$?
  trap - EXIT
  restore
  log "RESULT: $PASS passed, $FAIL failed; logs=$OUT; visual review of the captures required (TESTS.md T13)"
  (( code == 0 && FAIL == 0 )) && exit 0
  (( code >= 2 )) && exit "$code"   # 2 = precondition, 3 = box unreachable
  exit 1
}
trap finish EXIT

prepare() {
  box_connect || { result 1 connect "box $SER unreachable (ping, ADB): nothing tested"; exit 3; }
  local st; st=$(admin)
  log "app: $st"
  [[ "$st" == *"owner=true"* && "$st" == *"lockTask=locked"* ]] || {
    result 1 locked "the player must be locked (scripts/lockdown.sh --reboot, check-t16.sh status): $st"; exit 2; }
  [[ "$(S dumpsys package "$PKG" | grep -m1 -o 'DEBUGGABLE')" == DEBUGGABLE ]] || {
    result 1 debug-apk "debug APK needed (debug_crash, run-as)"; exit 2; }
  backup || { result 1 backup "settings files not saved: nothing changed"; exit 2; }
  RESTORE=1
  login || { result 1 login "POST /api/login with SOAK_PIN refused"; exit 2; }
  wait_state "" 20; cp "$OUT/state.json" "$OUT/state-before.json"
  log "before: $(cut -c1-300 "$OUT/state.json")"
}

case_reboots() {
  local i
  for i in $(seq 1 "${REBOOTS:-5}"); do reboot_case "reboot$i"; done
  grep -hE 'PASS reboot[0-9]+-(back|first-image)' "$OUT/report.txt" | sed -E 's/.*PASS //' > "$OUT/reboots.txt"
}

case_savekill() {
  local i d p left
  i=0
  for d in 0.35 0.45 0.50 0.55 0.60 0.80; do
    i=$((i+1)); settle
    p="$(pid)"
    # on the box: change (playlist interval), wait d, kill -9; the temp files left say the write was cut
    left="$(S sh -c 'log -t SoakMark "savekill$1"
      am broadcast -a com.pocaille.mediaplayer.DEBUG -p com.pocaille.mediaplayer --ei interval "$2" >/dev/null
      sleep "$3"; run-as com.pocaille.mediaplayer kill -9 "$4"
      ls "$5"/settings.json.tmp "$5"/settings.bak.tmp 2>/dev/null' sh "$i" "$((40 + i))" "$d" "$p" "$R")"
    log "savekill$i: kill -9 $p ${d} s after the change; temp files left: ${left:-none}"
    wait_image_after "savekill$i" 40
    A pull "$R/settings.json" "$OUT/savekill$i.json" </dev/null >/dev/null 2>&1
    metric "savekill$i-settings-valid" valid-settings "$OUT/savekill$i.json"
    local np; np="$(pid)"; [[ -n "$np" && "$np" != "$p" ]]; result $? "savekill$i-restarted" "pid $p -> ${np:-none}, intervalSec in the file: $(M json "$OUT/savekill$i.json" "d['background']['playlist']['intervalSec']" | sed 's/ -> true//')"
  done
}

case_settings() {
  A pull "$R/settings.json" "$OUT/good.json" </dev/null >/dev/null 2>&1
  python3 - "$OUT/good.json" "$OUT" <<'PY' || { result 1 settings-fixtures "no readable settings.json to start from"; return; }
import json, os, sys
d = json.load(open(sys.argv[1])); out = sys.argv[2]
d["background"]["mode"] = "shader"; d["background"]["shader"] = {"file": "plasma.frag"}
json.dump(d, open(out + "/bak.json", "w"), indent=2)
s = json.dumps(d, indent=2)
open(out + "/empty.json", "w").write("")
open(out + "/truncated.json", "w").write(s[:150])
open(out + "/garbage.json", "wb").write(os.urandom(2048))
json.dump({"schema": 2, "background": {"mode": 42, "shader": {"file": True}, "playlist": "x", "manualFadeMs": "slow"},
           "render": [1, 2], "text": {"enabled": "yes", "sizePct": "big", "font": 7}, "menuCode": None, "output": False},
          open(out + "/types.json", "w"))
PY
  local v want
  for v in empty truncated garbage types nobak; do
    settle >/dev/null
    if [[ $v == nobak ]]; then archive "$R/settings.bak"; A push "$OUT/empty.json" "$R/settings.json" </dev/null >/dev/null
    else A push "$OUT/bak.json" "$R/settings.bak" </dev/null >/dev/null; A push "$OUT/$v.json" "$R/settings.json" </dev/null >/dev/null; fi
    mark "settings-$v"
    api_restart || { result 1 "settings-$v" "API restart refused"; continue; }
    wait_image_after "settings-$v" 40
    case $v in
      empty|truncated|garbage) want="FROM_BACKUP plasma.frag" ;;
      types) want="OK default.frag" ;;
      nobak) want="DEFAULTS default.frag" ;;
    esac
    local got; got="$(M after "$OUT/settings-$v.logcat.txt" "settings-$v")"
    [[ "$got" == *"settings=${want% *}"* && "$got" == *"shown=${want#* }"* ]]; result $? "settings-$v-fallback" "want $want; $got"
    login >/dev/null
  done
}

case_files() {
  printf 'this is not GLSL {{{\n' > "$OUT/bad.frag"
  head -c 1048576 /dev/urandom > "$OUT/bad.mp4"
  head -c 65536 /dev/urandom > "$OUT/bad.ttf"
  A push "$OUT/bad.frag" "$R/shaders/$TAG-bad.frag" </dev/null >/dev/null
  A push "$OUT/bad.mp4" "$R/videos/$TAG-bad.mp4" </dev/null >/dev/null
  A push "$OUT/bad.ttf" "$R/fonts/$TAG-bad.ttf" </dev/null >/dev/null
  local text='"text":{"enabled":true,"source":"fixed","fixed":"SOAK T13"'
  local c body want p
  for c in shader-missing shader-bad video-missing video-bad font-missing font-bad; do
    case $c in
      shader-missing) body="{\"background\":{\"mode\":\"shader\",\"shader\":{\"file\":\"$TAG-gone.frag\"}}}"; want="d['background']=='default.frag'" ;;
      shader-bad) body="{\"background\":{\"mode\":\"shader\",\"shader\":{\"file\":\"$TAG-bad.frag\"}}}"; want="d['background'] in ('$TAG-bad.frag','default.frag')" ;;
      video-missing) body="{\"background\":{\"mode\":\"video\",\"video\":{\"file\":\"$TAG-gone.mp4\"}}}"; want="d['background']=='default.frag'" ;;
      video-bad) body="{\"background\":{\"mode\":\"video\",\"video\":{\"file\":\"$TAG-bad.mp4\"}}}"; want="d['background']=='default.frag'" ;;
      font-missing) body="{\"background\":{\"mode\":\"shader\",\"shader\":{\"file\":\"default.frag\"}},$text,\"font\":\"$TAG-gone.ttf\"}}"; want="d['background']=='default.frag'" ;;
      font-bad) body="{\"background\":{\"mode\":\"shader\",\"shader\":{\"file\":\"default.frag\"}},$text,\"font\":\"$TAG-bad.ttf\"}}"; want="d['background']=='default.frag'" ;;
    esac
    p="$(pid)"
    patch "$body" || { result 1 "file-$c" "PATCH refused: $(cut -c1-200 "$OUT/api.json")"; continue; }
    sleep 2
    wait_state "$want and not d['transitioning']" 30; local w=$?
    result $w "file-$c-fallback" "want $want; state $(M json "$OUT/state.json" "(d['mode'],d['background'],d['safeMode'])" | sed 's/ -> true//')"
    local np; np="$(pid)"; [[ "$np" == "$p" ]]; result $? "file-$c-no-crash" "pid $p -> ${np:-none}"
    local l; l="$(capture "file-$c")"; result $? "file-$c-capture" "$l ($OUT/file-$c.png)"
    # the same file at the next start (cold read)
    if [[ $c == *-missing ]]; then
      mark "file-$c-cold"; api_restart && wait_image_after "file-$c-cold" 40
      wait_state "$want and not d['transitioning']" 20; result $? "file-$c-cold-fallback" "$(M json "$OUT/state.json" "d['background']" | sed 's/ -> true//')"
      login >/dev/null
    fi
  done
  S tail -n 20 "$R/logs/overlay.log" > "$OUT/overlay.log.txt"; S tail -n 40 "$R/logs/shaders.log" > "$OUT/shaders.log.txt"
  log "overlay.log (font): $(grep -c "$TAG" "$OUT/overlay.log.txt") lines name the soak fonts; shaders.log: $(grep -c "$TAG" "$OUT/shaders.log.txt") lines"
}

case_nonet() {
  settle
  # On-box script, detached: ADB over Wi-Fi drops while it runs. Wi-Fi is switched back on whatever happens.
  cat > "$OUT/nonet.sh" <<EOF
log -t SoakMark nonet-off
svc wifi disable
sleep 4
log -t SoakMark nonet-start
am force-stop $PKG
sleep 25
dumpsys wifi | grep -m1 'Wi-Fi is' > /data/local/tmp/soak-nonet-wifi.txt
pidof $PKG > /data/local/tmp/soak-nonet-pid.txt
screencap -p /data/local/tmp/soak-nonet.png
log -t SoakMark nonet-on
svc wifi enable
sleep 20
svc wifi enable
EOF
  A push "$OUT/nonet.sh" /data/local/tmp/soak-nonet.sh </dev/null >/dev/null || { result 1 nonet "script not pushed"; return; }
  A shell 'if command -v setsid >/dev/null; then setsid nohup sh /data/local/tmp/soak-nonet.sh </dev/null >/data/local/tmp/soak-nonet.out 2>&1 &
           else nohup sh /data/local/tmp/soak-nonet.sh </dev/null >/data/local/tmp/soak-nonet.out 2>&1 & fi' </dev/null
  log "nonet: Wi-Fi off for about 30 s, player restarted without network"
  sleep 40
  local t0=$SECONDS ok=1
  while (( SECONDS - t0 < 150 )); do
    "$ADB" connect "$SER" >/dev/null 2>&1
    [[ "$(A get-state 2>/dev/null)" == device ]] && { ok=0; break; }
    sleep 3
  done
  result $ok nonet-adb-back "ADB back about $((SECONDS - t0 + 10)) s after Wi-Fi on"
  (( ok == 0 )) || box_lost
  logcat_to nonet-start
  A pull /data/local/tmp/soak-nonet.png "$OUT/nonet.png" </dev/null >/dev/null 2>&1
  local wifi; wifi="$(S cat /data/local/tmp/soak-nonet-wifi.txt) pid=$(S cat /data/local/tmp/soak-nonet-pid.txt)"
  metric nonet-image-without-network after "$OUT/nonet-start.logcat.txt" nonet-start
  local on img; on=$(grep -m1 'SoakMark: nonet-on' "$OUT/nonet-start.logcat.txt" | awk '{print $1}')
  img=$(awk -v s="$(grep -m1 'SoakMark: nonet-start' "$OUT/nonet-start.logcat.txt" | awk '{print $1}')" \
    '$1 >= s && /HTTP background visible/ {print $1; exit}' "$OUT/nonet-start.logcat.txt")
  [[ -n "$img" && -n "$on" ]] && python3 -c "import sys; sys.exit(0 if float('$img') < float('$on') else 1)"
  result $? nonet-image-before-wifi "visible at ${img:-none} s, Wi-Fi back on at ${on:-none} s; $wifi"
  local l; l="$(M luma "$OUT/nonet.png")"; result $? nonet-capture "$l ($OUT/nonet.png, taken with Wi-Fi off)"
  local code; code=$(curl -s -o /dev/null -m 5 -w '%{http_code}' "$BASE/")
  [[ "$code" == 200 ]]; result $? nonet-panel-back "$BASE/ -> $code"
  wait_state "d['ip']=='$BOX'" 30; result $? nonet-ip-back "$(M json "$OUT/state.json" "(d['ip'],d['wifi'])" | sed 's/ -> true//')"
  local mdns; mdns="$(ping -c 1 -t 5 melesul3.local 2>&1 | head -1)"
  [[ "$mdns" == *"$BOX"* ]]; result $? nonet-mdns "melesul3.local: ${mdns:-no answer}"
}

case_safemode() {
  settle
  mark safemode
  S am start -n "$ACT" --ez debug_clear_crashes true >/dev/null; sleep 4
  S am force-stop "$PKG" >/dev/null; sleep 3   # relaunched by the lock task / HOME; young from here
  local i
  for i in 1 2 3; do
    S am start -n "$ACT" --ez debug_crash true >/dev/null
    sleep 9   # crash, AlarmManager restart (1.5 s, Android may defer to ~5 s)
    log "crash $i: player pid after the restart: [$(pid)]"
  done
  sleep 8
  wait_state "d['safeMode']" 40; result $? safemode-on "$(M json "$OUT/state.json" "(d['safeMode'],d['background'])" | sed 's/ -> true//')"
  jcheck "d['background']=='default.frag'"; result $? safemode-default-shader "$(M json "$OUT/state.json" "d['background']")"
  local l; l="$(capture safemode)"; result $? safemode-capture "$l ($OUT/safemode.png)"
  S cat "$R/logs/crash.log" > "$OUT/crash.log.txt"
  log "crash.log: $(grep -c 'early crash' "$OUT/crash.log.txt") early crashes, $(grep -c 'SAFE MODE launch' "$OUT/crash.log.txt") safe-mode launches"
  mark safemode-off
  { api POST /api/action '{"action":"safe-mode-off"}' || { login && api POST /api/action '{"action":"safe-mode-off"}'; }; }
  result $? safemode-off-request "$(cut -c1-120 "$OUT/api.json")"
  sleep 3
  wait_image_after safemode-off 40
  wait_state "not d['safeMode']" 30; result $? safemode-off "$(M json "$OUT/state.json" "(d['safeMode'],d['background'])" | sed 's/ -> true//')"
}

case_bootvideo() {
  [[ -f "$VIDEO_SRC" ]] || { result 1 bootvideo "no test video ($VIDEO_SRC)"; return; }
  A push "$VIDEO_SRC" "$R/videos/$TAG-video.mp4" </dev/null >/dev/null
  patch "{\"background\":{\"mode\":\"video\",\"video\":{\"file\":\"$TAG-video.mp4\"}}}" || { result 1 bootvideo "PATCH refused"; return; }
  wait_state "d['background']=='$TAG-video.mp4' and not d['transitioning']" 30; result $? bootvideo-playing "$(M json "$OUT/state.json" "(d['mode'],d['background'],d['fps'])" | sed 's/ -> true//')"
  sleep 5
  reboot_case bootvideo
  wait_state "d['background']=='$TAG-video.mp4' and not d['transitioning']" 30; result $? bootvideo-same-video "$(M json "$OUT/state.json" "(d['mode'],d['background'],d['fps'])" | sed 's/ -> true//')"
}

case_bootupload() {
  mkfile -n 400m "$OUT/upload.bin" 2>/dev/null || dd if=/dev/zero of="$OUT/upload.bin" bs=1048576 count=400 2>/dev/null
  login || { result 1 bootupload "login refused"; return; }
  curl -s -m 300 --speed-limit 1 --speed-time 20 --config "$OUT/auth.curl" -F "file=@$OUT/upload.bin;filename=$TAG-up.mp4" "$BASE/api/upload/videos" \
    -o "$OUT/upload.json" -w '%{http_code}' > "$OUT/upload.code" 2>"$OUT/upload.err" &
  local cpid=$!
  sleep 6
  kill -0 "$cpid" 2>/dev/null; result $? bootupload-in-flight "upload of 400 MiB still running 6 s after its start"
  reboot_case bootupload
  wait "$cpid"; log "upload curl: http $(cat "$OUT/upload.code" 2>/dev/null) $(tail -c 120 "$OUT/upload.err")"
  rm -f "$OUT/upload.bin"
  local left; left="$(S sh -c 'ls -la "$1"/videos | grep -e "$2" -e ".upload-" ; true' sh "$R" "$TAG-up")"
  log "bootupload: files left in videos/ after the cut: ${left:-none}"
  wait_state "" 20; result $? bootupload-shown "$(M json "$OUT/state.json" "(d['mode'],d['background'])" | sed 's/ -> true//')"
}

prepare
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(reboots savekill settings files nonet safemode bootvideo bootupload)
for c in "${CASES[@]}"; do
  declare -F "case_$c" >/dev/null || { log "unknown part $c"; exit 2; }
  log "== $c"
  "case_$c" || true
done
