#!/usr/bin/env bash
# T2 checks on the box over ADB Wi-Fi (see TESTS.md): shader background engine.
#   start       install the APK built, launch, save the box settings (logs/check-t2/settings.orig.json)
#   playlist    4 shaders at 10 s: two transitions captured before / in the black / after
#   broken      broken .frag pushed to shaders/: test pattern + error in logs/shaders.log; in a playlist it
#               is tried once, skipped, and the playlist goes on
#   debug       broadcast actions (file, next, previous, reload, status); change visible in < 1 s (fade 0)
#   fps         each built-in shader at its step: interval between frames (logs/check-t2/fps.txt)
#   soak-start  shuffled playlist of every built-in shader at 10 s, app memory noted
#   soak-end    waits until 10 min after soak-start, then: same process, no crash, memory compared
#   restore     settings of the box put back, app relaunched, player in front
# Usage: scripts/check-t2.sh [case ...]   (default: start playlist broken debug fps soak-start soak-end restore)
# Results: logs/check-t2/ (logcat per case, report.txt), captures: hwtest/captures/t2/*.jpeg (960 px wide).
# Never changes the launcher, never reboots, never uninstalls. Every `adb shell` reads </dev/null.
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh

R=/sdcard/MediaPlayer
OUT=logs/check-t2
CAP=hwtest/captures/t2
APK=app/build/outputs/apk/debug/app-debug.apk
BUILTIN=(crt-noise.frag default.frag noise-clouds.frag pixel-tunnel.frag plasma.frag soft-rings.frag)
mkdir -p "$OUT" "$CAP"
PASS=0 FAIL=0
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/check.log"; }
report() { echo "$*" >> "$OUT/report.txt"; log "$*"; }
ok() { if eval "$2"; then log "PASS $1"; PASS=$((PASS + 1)); else log "FAIL $1"; FAIL=$((FAIL + 1)); fi; }
S() { A shell "$@" </dev/null; }
bc() { S am broadcast -a com.pocaille.mediaplayer.DEBUG -p "$PKG" "$@" >/dev/null; }
launch() { S am force-stop "$PKG"; A logcat -c </dev/null; S am start -n "$ACT" "$@" >/dev/null; }
alllog() { A logcat -d -v time </dev/null | grep -E 'MediaPlayer\.|AndroidRuntime|FATAL' ; }
applog() { alllog > "$OUT/$1.logcat.txt"; cat "$OUT/$1.logcat.txt"; }
focus() { S dumpsys window windows | grep -m1 mCurrentFocus | tr -d '\r'; }
# waitfor <grep -E pattern> <seconds> [min count]: polls the logcat (since the last clear)
waitfor() {
  local n=0 max=$(( $2 * 4 )) want=${3:-1}
  while (( n < max )); do
    (( $(alllog | grep -cE "$1") >= want )) && return 0
    sleep 0.25; n=$((n + 1))
  done
  log "timeout ($2 s) waiting for: $1"; return 1
}
cap() {
  A exec-out screencap -p > "$OUT/$1.png" </dev/null && sips -s format jpeg -s formatOptions 70 --resampleWidth 960 \
    "$OUT/$1.png" --out "$CAP/$1.jpeg" >/dev/null && log "capture $CAP/$1.jpeg (luma $(luma "$1"))"
}
# mean luma 0..255 of a capture
luma() { ffmpeg -v error -i "$OUT/$1.png" -vf scale=1:1,format=gray -f rawvideo - 2>/dev/null | od -An -tu1 | tr -d ' \n'; }
# box clock (logcat -v time) of the last line matching a pattern, in ms of the day
tms() { alllog | grep -E "$1" | tail -1 | awk '{split($2,a,/[:.]/); print ((a[1]*60+a[2])*60+a[3])*1000+a[4]}'; }
pss() { S dumpsys meminfo "$PKG" | tr -d '\r' | awk '/TOTAL/ && !d {print $2; d=1}'; }
pid() { S pidof "$PKG" | tr -d '\r'; }

case_start() {
  log "== start"
  [[ -f "$APK" ]] || { echo "build first: scripts/build.sh app"; exit 1; }
  log "install $APK"
  A install -r -g "$APK" </dev/null | tail -1
  [[ -f "$OUT/settings.orig.json" ]] || S cat "$R/settings.json" | tr -d '\r' > "$OUT/settings.orig.json"
  : > "$OUT/report.txt"
  launch; waitfor 'switch to .*ready in' 15
  local l; l="$(applog start)"
  ok "start: library scanned with the 3 new shaders" '[[ "$l" == *"noise-clouds.frag"* && "$l" == *"pixel-tunnel.frag"* && "$l" == *"soft-rings.frag"* ]]'
  ok "start: a background shown" '[[ "$l" == *"switch to "* ]]'
  ok "start: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
}

# Captures of the playlist transitions, taken by the box itself: a PNG pulled over Wi-Fi takes ~4 s and a PNG
# encoded on the box ~2 s, longer than the black. Raw screencap (< 0.5 s), converted on the Mac. The box waits
# for the k-th "transition to ... (timer)" in its logcat, then captures 1.4 s later (fade 1500 ms).
DEVCAP='d=$1; mkdir -p $d; for k in 1 2; do
  sleep 2; screencap $d/t$k-before.raw; echo "t$k before $(date +%T)"
  while [ $(logcat -d | grep -c "transition to .*timer") -lt $k ]; do sleep 0.1; done
  echo "t$k transition seen $(date +%T)"
  sleep 1.4; screencap $d/t$k-black.raw; echo "t$k black $(date +%T)"
  sleep 3.6; screencap $d/t$k-after.raw; echo "t$k after $(date +%T)"
done'
# raw screencap (16-byte header on this Android 9 box, RGBA 1920x1080) -> $OUT/<name>.png + 960 px JPEG
rawcap() {
  A pull "$1" "$OUT/$2.raw" </dev/null >/dev/null
  ffmpeg -v error -y -f rawvideo -pixel_format rgba -video_size 1920x1080 -skip_initial_bytes 16 -i "$OUT/$2.raw" \
    -frames:v 1 "$OUT/$2.png" && rm -f "$OUT/$2.raw"
  sips -s format jpeg -s formatOptions 70 --resampleWidth 960 "$OUT/$2.png" --out "$CAP/$2.jpeg" >/dev/null
}

case_playlist() {
  log "== playlist"
  bc --es file default.frag --ei fade 0; sleep 2
  A logcat -c </dev/null
  bc --es playlist default.frag,plasma.frag,noise-clouds.frag,soft-rings.frag --ei interval 10 --ei fade 1500 --ez shuffle false
  waitfor 'playlist: 4 items' 5
  rm -f "$OUT"/1-playlist-t*.png
  printf '%s\n' "$DEVCAP" > "$OUT/devcap.sh"
  A push "$OUT/devcap.sh" "$R/logs/devcap.sh" </dev/null >/dev/null
  S sh "$R/logs/devcap.sh" "$R/logs/t2cap" | tr -d '\r' | tee -a "$OUT/check.log"
  local k w b m a
  for k in 1 2; do
    for w in before black after; do rawcap "$R/logs/t2cap/t$k-$w.raw" "1-playlist-t$k-$w"; done
    b=$(luma "1-playlist-t$k-before"); m=$(luma "1-playlist-t$k-black"); a=$(luma "1-playlist-t$k-after")
    report "playlist transition $k: luma before $b, in the black $m, after $a"
    ok "playlist: transition $k goes through the black (luma $m < 30% of $b and of $a)" '[[ -n "$m" ]] && (( m * 10 < b * 3 && m * 10 < a * 3 ))'
  done
  S rm -rf "$R/logs/t2cap" "$R/logs/devcap.sh"   # files of this script only
  local l; l="$(applog playlist)"
  ok "playlist: plasma then noise-clouds by the timer, in order" '[[ "$(grep -oE "switch to [a-z-]+\.frag" <<<"$l" | tr "\n" " ")" == *"plasma.frag switch to noise-clouds.frag"* ]]'
  ok "playlist: about 10 s between two changes" '(( $(tms "transition to noise-clouds") - $(tms "switch to plasma") > 9500 ))'
}

case_broken() {
  log "== broken"
  printf '%s\n' '// deliberately broken shader of check-t2.sh' 'void mainImage(out vec4 o, in vec2 p){' \
    '    o = vec4(undeclaredThing, 0.0, 0.0, 1.0)' '}' > "$OUT/broken-test.frag"
  A push "$OUT/broken-test.frag" "$R/shaders/broken-test.frag" </dev/null >/dev/null
  S rm -f "$R/logs/shaders.log"
  A logcat -c </dev/null
  bc --es file broken-test.frag --ei fade 300
  waitfor 'test pattern shown instead of broken-test.frag' 8 && sleep 1.5
  cap 2-broken-pattern
  local l; l="$(applog broken)"
  S cat "$R/logs/shaders.log" | tr -d '\r' > "$OUT/shaders.log"
  report "broken shader journal: $(head -3 "$OUT/shaders.log" | tr '\n' ' ')"
  ok "broken: compile error logged" '[[ "$l" == *"shader broken-test.frag failed:"* ]]'
  ok "broken: error written in logs/shaders.log with a line number" 'grep -qE "broken-test.frag: .*0:3" "$OUT/shaders.log"'
  ok "broken: test pattern shown, player in front" '[[ "$l" == *"switch to broken-test.frag"* && "$(focus)" == *"$PKG.MainActivity"* ]]'
  ok "broken: test pattern is not black" '(( $(luma 2-broken-pattern) > 40 ))'

  A logcat -c </dev/null
  bc --es playlist plasma.frag,broken-test.frag,soft-rings.frag --ei interval 5 --ei fade 300 --ez shuffle false
  waitfor 'switch to plasma.frag' 20 2
  l="$(applog broken-playlist)"
  ok "broken in playlist: skipped after one try" '[[ "$l" == *"playlist: broken-test.frag skipped (does not compile)"* && $(grep -c "show shader broken-test.frag" <<<"$l") -eq 1 ]]'
  ok "broken in playlist: playlist goes on (soft-rings, plasma again)" '[[ $(grep -c "switch to soft-rings.frag" <<<"$l") -ge 1 && $(grep -c "switch to plasma.frag" <<<"$l") -ge 2 ]]'
  ok "broken in playlist: never shown" '[[ "$l" != *"switch to broken-test.frag"* ]]'
  cap 2-broken-playlist-goes-on
  S rm -f "$R/shaders/broken-test.frag"   # test file of this script only
}

case_debug() {
  log "== debug"
  bc --es file plasma.frag --ei fade 0; waitfor 'switch to plasma.frag' 8
  A logcat -c </dev/null
  bc --es file soft-rings.frag
  sleep 1; cap 3-debug-file-after-1s
  waitfor 'switch to soft-rings.frag' 5
  local t0 t1; t0=$(tms 'debug settings: file=soft-rings'); t1=$(tms 'switch to soft-rings.frag')
  report "debug file change: $((t1 - t0)) ms from the broadcast to the first frames on screen (fade 0)"
  ok "debug: file change visible in < 1 s ($((t1 - t0)) ms)" '[[ -n "$t0" && -n "$t1" ]] && (( t1 - t0 < 1000 ))'
  A logcat -c </dev/null
  bc --es playlist default.frag,plasma.frag,soft-rings.frag --ei interval 60 --ei fade 0 --ez shuffle false
  waitfor 'switch to default.frag' 5
  bc --es cmd next;     waitfor 'switch to plasma.frag' 5
  bc --es cmd next;     waitfor 'switch to soft-rings.frag' 5
  bc --es cmd previous; waitfor 'switch to plasma.frag' 5 2
  bc --es cmd reload;   waitfor 'transition to plasma.frag \(reload\)' 5
  bc --es cmd status;   sleep 1
  local l; l="$(applog debug)"
  ok "debug: next / previous / reload" '[[ "$l" == *"(next)"* && "$l" == *"(previous)"* && "$l" == *"(reload)"* ]]'
  ok "debug: status lists the library" '[[ "$l" == *"status: mode=playlist"* && "$l" == *"pixel-tunnel.frag \"Pixel Tunnel\" BUILTIN loop=20.0s nearest max=320x180"* ]]'
}

case_fps() {
  log "== fps"
  : > "$OUT/fps.txt"
  local s line
  for s in "${BUILTIN[@]}"; do
    A logcat -c </dev/null
    bc --es file "$s" --ei fade 0
    waitfor "switch to $s" 8; waitfor "frames $s at" 14 2
    line="$(alllog | grep "frames $s at" | tail -1 | sed 's/.*ShaderRenderer([0-9]*): //')"
    echo "$line" | tee -a "$OUT/fps.txt"
    local mean pct
    mean=$(sed -nE 's/.*mean ([0-9.]+) ms.*/\1/p' <<<"$line"); pct=$(sed -nE 's/.*missed [0-9]+ \(([0-9.]+)%\).*/\1/p' <<<"$line")
    report "fps $s: $line"
    ok "fps: $s holds 60 fps (mean $mean ms <= 17.2, missed $pct% <= 1)" '[[ -n "$mean" ]] && awk -v m="$mean" -v p="$pct" "BEGIN{exit !(m <= 17.2 && p <= 1.0)}"'
  done
  for s in pixel-tunnel noise-clouds soft-rings; do
    A logcat -c </dev/null; bc --es file "$s.frag" --ei fade 0; waitfor "switch to $s.frag" 8; sleep 1; cap "4-$s"
  done
}

case_soak-start() {
  log "== soak-start"
  A logcat -c </dev/null
  local list; list=$(IFS=,; echo "${BUILTIN[*]}")
  bc --es playlist "$list" --ei interval 10 --ei fade 600 --ez shuffle true
  waitfor 'switch to .*ready in' 8
  sleep 5
  echo "$(date +%s) $(pid) $(pss)" > "$OUT/soak.start"
  report "soak start: $(date +%H:%M:%S) pid $(pid), app PSS $(pss) kB"
}

case_soak-end() {
  log "== soak-end"
  [[ -f "$OUT/soak.start" ]] || { log "FAIL soak-end: run soak-start first"; FAIL=$((FAIL + 1)); return; }
  local t0 p0 m0 left; read -r t0 p0 m0 < "$OUT/soak.start"
  left=$(( t0 + 600 - $(date +%s) ))
  (( left > 0 )) && { log "waiting $left s (10 min after soak-start)"; sleep "$left"; }
  local p1 m1 l; p1=$(pid); m1=$(pss)
  l="$(applog soak)"
  local n; n=$(grep -c 'switch to .*ready in' <<<"$l")
  report "soak end: $(date +%H:%M:%S), $(( $(date +%s) - t0 )) s, $n shader changes, pid $p0 -> $p1, app PSS $m0 -> $m1 kB"
  ok "soak: same process after 10 min (no crash)" '[[ -n "$p1" && "$p0" == "$p1" ]]'
  ok "soak: no fatal error in the logcat" '[[ "$l" != *"FATAL"* && "$l" != *"uncaught exception"* ]]'
  ok "soak: about one change per 10 s ($n)" '(( n >= 45 ))'
  ok "soak: memory stable ($m0 -> $m1 kB, < +20 MB)" '[[ -n "$m0" && -n "$m1" ]] && (( m1 - m0 < 20480 ))'
  cap 5-soak-end
  ok "soak: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
}

case_restore() {
  log "== restore"
  [[ -s "$OUT/settings.orig.json" ]] && A push "$OUT/settings.orig.json" "$R/settings.json" </dev/null >/dev/null
  launch; waitfor 'switch to .*ready in' 15
  local l; l="$(applog restore)"
  ok "restore: settings of the box read, background shown" '[[ "$l" == *"settings: OK"* && "$l" == *"switch to "* ]]'
  ok "restore: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
  ok "restore: launcher unchanged (not our app)" '[[ "$(S cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN | tr -d "\r" | tail -1)" != *"$PKG"* ]]'
  ok "restore: no broken test shader left" '[[ "$(S ls $R/shaders/ | tr -d "\r")" != *broken-test* ]]'
}

box_connect || exit 1
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(start playlist broken debug fps soak-start soak-end restore)
for c in "${CASES[@]}"; do "case_$c"; done
log "RESULT: $PASS passed, $FAIL failed"
(( FAIL == 0 ))
