#!/usr/bin/env bash
# T1 checks on the box over ADB Wi-Fi (see TESTS.md). Installs the debug APK already built, then:
#   nosettings  no settings.json            -> default shader, settings.json written with the defaults
#   truncated   settings.json cut in half    -> starts anyway (settings.bak used: plasma.frag)
#   handedit    one field changed by hand    -> taken at the next launch (crt-noise.frag)
#   video       background.mode = video      -> ExoPlayer plays videos/loop.mp4 (made by make-test-video.sh)
#   crash       3 forced crashes (debug)     -> safe mode (default shader), visible in logs/crash.log
#   restore     default settings, crash count cleared, player left on screen
# Usage: scripts/check-t1.sh [case ...]   (default: all, in that order)
# Results: logs/check-t1/ (logcat, crash.log), captures: hwtest/captures/t1/*.jpeg (960 px wide).
# Never changes the launcher, never reboots, never uninstalls.
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh

R=/sdcard/MediaPlayer
OUT=logs/check-t1
CAP=hwtest/captures/t1
APK=app/build/outputs/apk/debug/app-debug.apk
mkdir -p "$OUT" "$CAP"
PASS=0 FAIL=0
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/check.log"; }
ok() { if eval "$2"; then log "PASS $1"; PASS=$((PASS + 1)); else log "FAIL $1"; FAIL=$((FAIL + 1)); fi; }
launch() { A shell am force-stop "$PKG"; A logcat -c; A shell am start -n "$ACT" "$@" >/dev/null; }
applog() { A logcat -d -v time | grep -E 'MediaPlayer\.|AndroidRuntime|GrantPermissions|Start proc .*mediaplayer/' > "$OUT/$1.logcat.txt"; cat "$OUT/$1.logcat.txt"; }
focus() { A shell dumpsys window windows | grep -m1 mCurrentFocus | tr -d '\r'; }
cap() {
  A exec-out screencap -p > "$OUT/$1.png" && sips -s format jpeg -s formatOptions 70 --resampleWidth 960 \
    "$OUT/$1.png" --out "$CAP/$1.jpeg" >/dev/null && log "capture $CAP/$1.jpeg"
}
settings_with_shader() { # file -> settings.json content with that shader, from the box's current file
  A shell cat "$R/settings.json" | tr -d '\r' | sed "s/\"default\.frag\"/\"$1\"/"
}

case_nosettings() {
  log "== nosettings"
  A shell rm -f "$R/settings.json" "$R/settings.bak" "$R/settings.json.tmp" "$R/settings.bak.tmp"
  launch --ez debug_clear_crashes true; sleep 7
  local l; l="$(applog nosettings)"
  ok "nosettings: loaded defaults" '[[ "$l" == *"settings: DEFAULTS"* ]]'
  ok "nosettings: default shader shown" '[[ "$l" == *"show shader default.frag (BUILTIN)"* ]]'
  ok "nosettings: settings.json written" '[[ "$(A shell cat $R/settings.json | tr -d "\r")" == *"\"schema\": 2"* ]]'
  ok "nosettings: no permission dialog, player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
  cap 1-nosettings
}

case_truncated() {
  log "== truncated"
  settings_with_shader plasma.frag > "$OUT/bak.json"
  A push "$OUT/bak.json" "$R/settings.bak" >/dev/null
  A shell "head -c 150 $R/settings.json > $R/cut.tmp && mv $R/cut.tmp $R/settings.json"
  launch; sleep 7
  local l; l="$(applog truncated)"
  ok "truncated: settings.json rejected" '[[ "$l" == *"settings.json rejected"* ]]'
  ok "truncated: backup used" '[[ "$l" == *"settings: FROM_BACKUP"* ]]'
  ok "truncated: app shows a shader (plasma.frag from the backup)" '[[ "$l" == *"show shader plasma.frag"* ]]'
  ok "truncated: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
  cap 2-truncated
  # same without any backup: defaults
  A shell rm -f "$R/settings.bak"
  launch; sleep 7
  l="$(applog truncated-nobak)"
  ok "truncated, no backup: defaults, default shader" '[[ "$l" == *"settings: DEFAULTS"* && "$l" == *"show shader default.frag"* ]]'
}

case_handedit() {
  log "== handedit"
  # a clean file first (the app rewrites nothing at start when settings.json is broken)
  A shell rm -f "$R/settings.json" "$R/settings.bak"; launch; sleep 6
  settings_with_shader crt-noise.frag > "$OUT/handedit.json"
  grep -q '"crt-noise.frag"' "$OUT/handedit.json" || log "handedit: could not prepare the file"
  A push "$OUT/handedit.json" "$R/settings.json" >/dev/null
  launch; sleep 7
  local l; l="$(applog handedit)"
  ok "handedit: file read" '[[ "$l" == *"settings: OK"* ]]'
  ok "handedit: crt-noise.frag shown" '[[ "$l" == *"show shader crt-noise.frag (BUILTIN)"* ]]'
  cap 3-handedit
}

case_video() {
  log "== video"
  [[ -f media/videos/loop.mp4 ]] || ./scripts/make-test-video.sh
  A push media/videos/loop.mp4 "$R/videos/loop.mp4" >/dev/null
  A shell rm -f "$R/settings.json" "$R/settings.bak"; launch; sleep 6
  A shell cat "$R/settings.json" | tr -d '\r' | sed 's/"mode": "shader"/"mode": "video"/' > "$OUT/video.json"
  A push "$OUT/video.json" "$R/settings.json" >/dev/null
  launch; sleep 8
  local l; l="$(applog video)"
  ok "video: loop.mp4 shown" '[[ "$l" == *"show video loop.mp4"* && "$l" != *"video error"* ]]'
  cap 5-video
  A shell rm -f "$R/videos/loop.mp4"   # test file only; mode video without the file -> default shader
  launch; sleep 7
  l="$(applog video-missing)"
  ok "video missing: default shader" '[[ "$l" == *"nothing playable for mode video"* && "$l" == *"show shader default.frag"* ]]'
}

case_crash() {
  log "== crash"
  A shell rm -f "$R/logs/crash.log"
  # settings that ask for crt-noise.frag: the safe mode must ignore them
  [[ -f "$OUT/handedit.json" ]] || { A shell rm -f "$R/settings.json"; launch; sleep 6; settings_with_shader crt-noise.frag > "$OUT/handedit.json"; }
  A push "$OUT/handedit.json" "$R/settings.json" >/dev/null
  launch --ez debug_clear_crashes true; sleep 6
  A shell am force-stop "$PKG"; A logcat -c
  local i
  for i in 1 2 3; do
    A shell am start -n "$ACT" --ez debug_crash true >/dev/null
    sleep 9   # crash, then AlarmManager restart: asked at 1.5 s, Android may defer it to ~5 s (10 s after the 3rd)
    log "crash $i: app process after the restart: [$(A shell ps -A | tr -d '\r' | grep -c " $PKG\$")]"
  done
  sleep 8
  local l; l="$(applog crash)"
  A shell cat "$R/logs/crash.log" > "$OUT/crash.log"
  local c; c="$(cat "$OUT/crash.log")"
  ok "crash: 3 early crashes journaled" '[[ "$(grep -c "early crash" "$OUT/crash.log")" -ge 3 ]]'
  ok "crash: safe mode announced" '[[ "$c" == *"next launch in SAFE MODE"* && "$c" == *"SAFE MODE launch"* ]]'
  ok "crash: safe mode shows the default shader, not crt-noise" '[[ "$l" == *"safeMode=true"* && "$l" == *"show shader default.frag (BUILTIN)"* ]]'
  ok "crash: no crash dialog, player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
  cap 4-safemode
}

case_restore() {
  log "== restore"
  A shell rm -f "$R/settings.json" "$R/settings.bak" "$R/settings.json.tmp" "$R/settings.bak.tmp"
  launch --ez debug_clear_crashes true; sleep 4   # the count is cleared for the next launch
  launch; sleep 7
  local l; l="$(applog restore)"
  ok "restore: normal mode, default shader" '[[ "$l" == *"safeMode=false"* && "$l" == *"show shader default.frag"* ]]'
  ok "restore: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
  ok "restore: launcher unchanged (not our app)" '[[ "$(A shell cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN | tr -d "\r" | tail -1)" != *"$PKG"* ]]'
  ok "restore: storage permissions granted" '[[ "$(A shell dumpsys package $PKG | grep -c "STORAGE: granted=true")" -ge 2 ]]'
  ok "restore: test app still installed" '[[ "$(A shell pm list packages $PKG.hwtest | tr -d "\r")" == *hwtest* ]]'
}

box_connect || exit 1
[[ -f "$APK" ]] || { echo "build first: scripts/build.sh app"; exit 1; }
log "install $APK"
A install -r -g "$APK" | tail -1
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(nosettings truncated handedit video crash restore)
for c in "${CASES[@]}"; do "case_$c"; done
log "RESULT: $PASS passed, $FAIL failed"
(( FAIL == 0 ))
