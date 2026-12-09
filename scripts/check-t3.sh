#!/usr/bin/env bash
# T3 checks on the box over ADB Wi-Fi (see TESTS.md): adaptive resolution, perf.json, bench, debug stats.
#   start     install the APK built, settings and perf.json of the box saved (logs/check-t3/), perf.json
#             removed (every shader starts unknown), test-heavy.frag pushed to shaders/, app launched
#   heavy     test-heavy.frag starts at 960x540, goes down by itself and settles (60 s)
#   light     plasma.frag forced to start at 320x180 (debug level), climbs back to 960x540 by itself
#   relaunch  perf.json written, app relaunched: plasma and test-heavy start at their remembered level
#   halfrate  render.minStep set to 640x360: test-heavy is late on that floor and goes to 30 fps (one frame
#             out of two), class heavy; minStep put back to 320x180
#   stats     debug.showStats on: capture of the corner view, then off
#   playlist  5 min of a mixed playlist (light, medium, heavy, pixel art) at 30 s: journal of the step
#             changes, no oscillation (two changes of one shader < 60 s apart, a failed trial excepted)
#   cleanup   test-heavy.frag removed from the box
#   bench     scripts/bench.sh: every shader of the library -> bench/report.md
#   restore   settings of the box put back, app relaunched, player in front (perf.json kept: it is the
#             real memory of the box now)
# Usage: scripts/check-t3.sh [case ...]   (default: all, in that order, ~10 min)
# Results: logs/check-t3/ (logcat per case, report.txt, steps.txt), captures: hwtest/captures/t3/*.jpeg.
# Never changes the launcher, never reboots, never uninstalls. Every `adb shell` reads </dev/null.
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh

R=/sdcard/MediaPlayer
OUT=logs/check-t3
CAP=hwtest/captures/t3
APK=app/build/outputs/apk/debug/app-debug.apk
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
waitfor() {
  local n=0 max=$(( $2 * 2 )) want=${3:-1}
  while (( n < max )); do
    (( $(alllog | grep -cE "$1") >= want )) && return 0
    sleep 0.5; n=$((n + 1))
  done
  log "timeout ($2 s) waiting for: $1"; return 1
}
cap() {
  A exec-out screencap -p > "$OUT/$1.png" </dev/null && sips -s format jpeg -s formatOptions 70 --resampleWidth 960 \
    "$OUT/$1.png" --out "$CAP/$1.jpeg" >/dev/null && log "capture $CAP/$1.jpeg"
}
# step changes of the log: "hh:mm:ss shader from -> to (reason)"
steps() { grep -E 'Background\([0-9]+\): adaptive ' | sed -E 's/^[0-9-]+ ([0-9:]+)\.[0-9]+ .*adaptive ([^:]+): /\1 \2 /'; }
hitches() { grep -E 'resize .* frames lost' | grep -v 'during a transition' | sed -E 's/^[0-9-]+ ([0-9:]+)\.[0-9]+ .*resize /\1 /'; }
lastframes() { grep "frames $1 at" | tail -1 | sed 's/.*ShaderRenderer([0-9]*): //'; }

case_start() {
  log "== start"
  [[ -f "$APK" ]] || { echo "build first: scripts/build.sh app"; exit 1; }
  log "install $APK"
  A install -r -g "$APK" </dev/null | tail -1
  box_aot
  [[ -f "$OUT/settings.orig.json" ]] || S cat "$R/settings.json" | tr -d '\r' > "$OUT/settings.orig.json"
  [[ -f "$OUT/perf.orig.json" ]] || S cat "$R/perf.json" 2>/dev/null | tr -d '\r' > "$OUT/perf.orig.json"
  : > "$OUT/report.txt"; : > "$OUT/steps.txt"
  S am force-stop "$PKG"
  S rm -f "$R/perf.json" "$R/perf.json.tmp" "$R/shaders/test-heavy.frag"   # perf.json: written by the app, saved above
  launch; waitfor 'switch to .*ready in' 15
  bc --es file plasma.frag --ei fade 0; waitfor 'switch to plasma.frag' 10
  local l; l="$(applog start)"
  # pushed only now: test-heavy is never shown before the heavy case, whatever the saved settings ask
  A push test-shaders/test-heavy.frag "$R/shaders/test-heavy.frag" </dev/null >/dev/null
  ok "start: perf.json absent, started empty" '[[ "$l" == *"perf.json absent, starting empty"* ]]'
  ok "start: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
}

case_heavy() {
  log "== heavy"
  A logcat -c </dev/null
  bc --es file test-heavy.frag --ei fade 600
  waitfor 'switch to test-heavy.frag' 10
  sleep 60
  local l s; l="$(applog heavy)"; s="$(steps <<<"$l")"
  echo "$s" | sed 's/^/heavy: /' >> "$OUT/steps.txt"
  report "heavy: step changes: $(tr '\n' ';' <<<"$s")"
  report "heavy: last period: $(lastframes test-heavy.frag <<<"$l")"
  report "heavy: hitches: $(hitches <<<"$l" | tr '\n' ';')"
  ok "heavy: starts at 960x540 (top, unknown shader)" '[[ "$l" == *"show shader test-heavy.frag (USER) at 960x540 (top)"* ]]'
  ok "heavy: goes down by itself (960x540 -> 640x360 -> 480x270)" '[[ "$s" == *"960x540 -> 640x360 ("*"late windows"* && "$s" == *"640x360 -> 480x270 ("*"late windows"* ]]'
  ok "heavy: settles (no step below 480x270, last 30 s at 480x270 or a failed trial back to it)" \
    '[[ "$s" != *"-> 320x180"* ]] && [[ "$(lastframes test-heavy.frag <<<"$l")" == *"at 480x270"* || "$(tail -1 <<<"$s")" == *"(20 s stable, trial)"* ]]'
  local mean; mean=$(sed -nE 's/.*at 480x270: .*mean ([0-9.]+) ms.*/\1/p' <<<"$(grep 'frames test-heavy.frag at 480x270' <<<"$l" | tail -1)")
  ok "heavy: 60 fps at 480x270 (mean $mean ms <= 17.2)" '[[ -n "$mean" ]] && awk -v m="$mean" "BEGIN{exit !(m <= 17.2)}"'
  ok "heavy: every step change done in a dip through black" '(( $(grep -c "in a dip through black" <<<"$l") == $(grep -c . <<<"$s") ))'
  ok "heavy: hitch of each step change measured" '(( $(hitches <<<"$l" | grep -c .) >= 2 ))'
  cap 1-heavy-480
}

case_light() {
  log "== light"
  bc --es file plasma.frag --ei fade 0; waitfor 'switch to plasma.frag' 10
  A logcat -c </dev/null
  bc --es level 320x180
  waitfor 'show shader plasma.frag .* at 320x180 \(forced' 10
  waitfor 'adaptive plasma.frag: [0-9x]+ -> 960x540' 150
  sleep 14
  local l s; l="$(applog light)"; s="$(steps <<<"$l")"
  echo "$s" | sed 's/^/light: /' >> "$OUT/steps.txt"
  report "light: step changes: $(tr '\n' ';' <<<"$s")"
  report "light: last period: $(lastframes plasma.frag <<<"$l")"
  ok "light: plasma started at 320x180 (forced)" '[[ "$l" == *"show shader plasma.frag (BUILTIN) at 320x180 (forced"* ]]'
  ok "light: climbs 320 -> 480 -> 640 -> 960 by itself" '[[ "$s" == *"320x180 -> 480x270"* && "$s" == *"480x270 -> 640x360"* && "$s" == *"640x360 -> 960x540"* ]]'
  ok "light: no failed trial" '[[ "$s" != *"trial failed"* ]]'
  local mean; mean=$(sed -nE 's/.*at 960x540: .*mean ([0-9.]+) ms.*/\1/p' <<<"$(lastframes plasma.frag <<<"$l")")
  ok "light: holds 960x540 at 60 fps (mean $mean ms <= 17.2)" '[[ -n "$mean" ]] && awk -v m="$mean" "BEGIN{exit !(m <= 17.2)}"'
}

case_relaunch() {
  log "== relaunch"
  local n0; n0=$(alllog | grep -c 'perf.json saved')
  waitfor 'perf.json saved' 75 $((n0 + 1))
  S cat "$R/perf.json" | tr -d '\r' > "$OUT/perf.json"
  report "relaunch: perf.json $(tr -d ' \n' < "$OUT/perf.json")"
  ok "relaunch: perf.json has plasma at 960x540 and test-heavy at 480x270" \
    'grep -A3 "\"plasma.frag\"" "$OUT/perf.json" | grep -q 960x540 && grep -A3 "\"test-heavy.frag\"" "$OUT/perf.json" | grep -q 480x270'
  launch; waitfor 'switch to plasma.frag' 15
  bc --es file test-heavy.frag --ei fade 0; waitfor 'switch to test-heavy.frag' 10
  sleep 12
  local l; l="$(applog relaunch)"
  report "relaunch: $(grep -oE 'show shader [a-z-]+\.frag .* at [0-9x@]+ \([^)]*\)' <<<"$l" | tr '\n' ';')"
  ok "relaunch: plasma starts at its remembered 960x540" '[[ "$l" == *"show shader plasma.frag (BUILTIN) at 960x540 (remembered, light)"* ]]'
  ok "relaunch: test-heavy starts at its remembered 480x270" '[[ "$l" == *"show shader test-heavy.frag (USER) at 480x270 (remembered, heavy)"* ]]'
  ok "relaunch: no step change in the first 12 s" '[[ -z "$(steps <<<"$l")" ]]'
}

case_halfrate() {
  log "== halfrate"
  bc --es file plasma.frag --ei fade 0; waitfor 'switch to plasma.frag' 10
  A logcat -c </dev/null
  bc --es minstep 640x360; sleep 2
  bc --es file test-heavy.frag --ei fade 0
  waitfor 'adaptive test-heavy.frag: 640x360 -> 640x360@30' 30
  sleep 12
  local l s; l="$(applog halfrate)"; s="$(steps <<<"$l")"
  echo "$s" | sed 's/^/halfrate: /' >> "$OUT/steps.txt"
  local last; last="$(grep 'frames test-heavy.frag at 640x360 (30 fps)' <<<"$l" | tail -1 | sed 's/.*ShaderRenderer([0-9]*): //')"
  report "halfrate: step changes: $(tr '\n' ';' <<<"$s")"
  report "halfrate: last period: $last"
  ok "halfrate: render.minStep 640x360, test-heavy late on that floor: 30 fps" '[[ "$s" == *"640x360 -> 640x360@30 ("*"class heavy"* ]]'
  local mean pct; mean=$(sed -nE 's/.*mean ([0-9.]+) ms.*/\1/p' <<<"$last"); pct=$(sed -nE 's/.*missed [0-9]+ \(([0-9.]+)%\).*/\1/p' <<<"$last")
  ok "halfrate: 30 fps stable (mean $mean ms in 33.0..33.8, missed $pct% <= 2)" '[[ -n "$mean" ]] && awk -v m="$mean" -v p="$pct" "BEGIN{exit !(m >= 33.0 && m <= 33.8 && p <= 2.0)}"'
  ok "halfrate: no surface rebuilt for the frame rate change" '[[ "$(hitches <<<"$l")" != *"640x360 -> 640x360"* ]]'
  cap 2-halfrate
  bc --es minstep 320x180; sleep 2
}

case_stats() {
  log "== stats"
  bc --ez stats true; sleep 3
  cap 2-debug-stats
  bc --ez stats false; sleep 1
  local l; l="$(applog stats)"
  ok "stats: setting debug.showStats applied (on, then off)" '[[ "$l" == *"stats=true"* && "$l" == *"stats=false"* ]]'
}

PLAYLIST=test-heavy.frag,plasma.frag,eb-giygas.frag,pixel-tunnel.frag,lava-cavern.frag,soft-rings.frag,mode7-drive.frag,eb-kraken.frag
case_playlist() {
  log "== playlist (5 min)"
  bc --es file soft-rings.frag --ei fade 0; waitfor 'switch to soft-rings.frag' 10
  A logcat -c </dev/null
  bc --es playlist "$PLAYLIST" --ei interval 30 --ei fade 600 --ez shuffle false
  waitfor 'switch to test-heavy.frag' 10
  sleep 300
  local l s; l="$(applog playlist)"; s="$(steps <<<"$l")"
  echo "$s" | sed 's/^/playlist: /' >> "$OUT/steps.txt"
  report "playlist: $(grep -c 'switch to .*ready in' <<<"$l") shader changes, $(grep -c . <<<"$s") step changes"
  grep -oE 'show shader [a-z0-9-]+\.frag .* at [0-9x@]+ \([^)]*\)' <<<"$l" | sed 's/ (\(USER\|BUILTIN\))//' > "$OUT/playlist-starts.txt"
  report "playlist starts: $(sort "$OUT/playlist-starts.txt" | uniq -c | tr -s ' ' | tr '\n' ';')"
  # two changes of one shader less than 60 s apart, except a trial and its failure
  local osc
  osc=$(awk '{ split($1, t, ":"); sec = t[1] * 3600 + t[2] * 60 + t[3]; sh = $2
              trial = ($0 ~ /stable, trial\)/); failed = ($0 ~ /trial failed/)
              if (sh in last && sec - last[sh] < 60 && !(failed && lastTrial[sh])) print $0 " (" sec - last[sh] " s after the previous one)"
              last[sh] = sec; lastTrial[sh] = trial }' <<<"$s")
  report "playlist oscillations: ${osc:-none}"
  ok "playlist: 5 min without oscillation" '[[ -z "$osc" ]]'
  ok "playlist: no fatal error" '[[ "$l" != *"FATAL"* && "$l" != *"uncaught exception"* ]]'
  ok "playlist: every shader shown" '(( $(grep -c "switch to .*ready in" <<<"$l") >= 9 ))'
  cap 3-playlist-end
}

case_cleanup() {
  log "== cleanup"
  bc --es file plasma.frag --ei fade 0; sleep 2
  S rm -f "$R/shaders/test-heavy.frag"   # test file of this script only
  ok "cleanup: test-heavy.frag removed" '[[ "$(S ls $R/shaders/ | tr -d "\r")" != *test-heavy* ]]'
}

case_bench() {
  log "== bench"
  scripts/bench.sh 2>&1 | tee "$OUT/bench.txt" | tail -3
  ok "bench: bench/report.md written for every shader of the library" \
    '[[ -f bench/report.md ]] && (( $(grep -cE "^\| [a-z0-9-]+\.frag" bench/report.md) >= $(S ls $R/shaders/ | tr -d "\r" | grep -c "\.frag$") ))'
}

case_restore() {
  log "== restore"
  [[ -s "$OUT/settings.orig.json" ]] && A push "$OUT/settings.orig.json" "$R/settings.json" </dev/null >/dev/null
  launch; waitfor 'switch to .*ready in' 15
  local l; l="$(applog restore)"
  ok "restore: settings of the box read, background shown" '[[ "$l" == *"settings: OK"* && "$l" == *"switch to "* ]]'
  ok "restore: player in front" '[[ "$(focus)" == *"$PKG.MainActivity"* ]]'
  ok "restore: launcher unchanged (not our app)" '[[ "$(S cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN | tr -d "\r" | tail -1)" != *"$PKG"* ]]'
  ok "restore: no test shader left" '[[ "$(S ls $R/shaders/ | tr -d "\r")" != *test-heavy* ]]'
}

box_connect || exit 1
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(start heavy light relaunch halfrate stats playlist cleanup bench restore)
for c in "${CASES[@]}"; do "case_$c"; done
log "RESULT: $PASS passed, $FAIL failed"
(( FAIL == 0 ))
