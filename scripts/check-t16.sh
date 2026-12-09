#!/usr/bin/env bash
# T16 on HK1 Max: the locked box. Run after scripts/lockdown.sh. Parts (default: status combo front keys):
#   status          device owner, lock task LOCKED, HOME = player, no other launchable app enabled, kiosk guards,
#                   key-mouse mode off, panel (HTTP 8080) and ADB Wi-Fi reachable
#   boot            graceful reboot (svc power reboot), then: player alone, locked, time to its first image
#                   (logcat -v monotonic = seconds since kernel start), no other app displayed
#   front           am force-stop of the player (alive > 65 s first, P6456): back in front in less than 2 s
#   combo           0000 opens the menu, BACK closes it
#   keys [A-B]      input keyevent A..B (default 0-300, every key of the remote is inside, see TESTS.md T16):
#                   after each key, nothing changed (focus, resumed activity, lock task, screen awake, key-mouse
#                   mode, volume, brightness, screen layers, screenshots, player pid, menu closed). Sleep keys
#                   (Power...) must see the screen back on within 3 s. Chunks keep each run under 10 min.
#   longpress       long press of Power, Home, Back, Menu, OK: same checks
# No install, no launcher change (except the boot part: a reboot). Report: logs/check-t16/run-*/report.txt
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh
RUN="$(date +%Y%m%d-%H%M%S)-$$"
OUT="logs/check-t16/run-$RUN"
mkdir -p "$OUT"
PASS=0 FAIL=0
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/report.txt"; }
result() { if (( $1 == 0 )); then PASS=$((PASS+1)); log "PASS $2: $3"; else FAIL=$((FAIL+1)); log "FAIL $2: $3"; fi; }
S() { A shell "$@" </dev/null | tr -d '\r'; }
admin() { S am broadcast -a com.pocaille.mediaplayer.ADMIN -p "$PKG" --es cmd status | sed -nE 's/.*data="(.*)".*/\1/p'; }
resumed() { S dumpsys activity activities | grep -m1 mResumedActivity; }

# On-box probe: one line of state, fields separated by |. Pushed once, run by `sh`.
PROBE=/data/local/tmp/t16-probe.sh
probe_push() {
  cat > "$OUT/t16-probe.sh" <<'EOF'
snap() {
  f=$(dumpsys window | grep -m1 mCurrentFocus | sed 's/.* \([^ ]*\)}.*/\1/')
  r=$(dumpsys activity activities | grep -m1 mResumedActivity | sed 's/.* \([^ ]*\) t[0-9]*}.*/\1/')
  l=$(dumpsys activity activities | grep -m1 -o 'mLockTaskModeState=[A-Z]*')
  w=$(dumpsys power | grep -m1 -o 'mWakefulness=[A-Za-z]*')
  m=$(getprop sys.KeyMouse.mKeyMouseState)
  v=$(settings get system volume_music_hdmi)
  b=$(settings get system screen_brightness)
  p=$(pidof com.pocaille.mediaplayer)
  s=$(dumpsys SurfaceFlinger --list | grep -v -E '^(Display|$)' | sort | md5sum | cut -c1-8)
  c=$(ls /sdcard/Pictures/Screenshots 2>/dev/null | wc -l)
  am broadcast -a com.pocaille.mediaplayer.DEBUG -p com.pocaille.mediaplayer --es cmd menu-status >/dev/null 2>&1
  sleep 0.2
  o=$(logcat -d -t 400 -v brief MediaPlayer.RemoteMenu:I '*:S' | grep 'menu status:' | tail -1 | grep -o '"open": *[a-z]*' | tr -d ' "')
  echo "focus=$f|resumed=$r|$l|$w|mouse=$m|volume=$v|brightness=$b|pid=$p|layers=$s|screenshots=$c|$o"
}
awake_in() {   # ms until the screen is awake again (max 4000), after a key that may sleep
  t=0
  while [ $t -lt 4000 ]; do
    dumpsys power | grep -q 'mWakefulness=Awake' && { echo $t; return; }
    sleep 0.2; t=$((t+200))
  done
  echo none
}
mode=$1; shift
case $mode in
  base) snap ;;
  keys)
    for k in "$@"; do
      case $k in long:*) input keyevent --longpress ${k#long:} ;; *) input keyevent $k ;; esac
      sleep 0.7
      echo "key=$k|wake=$(awake_in)|$(snap)"
    done ;;
esac
EOF
  A push "$OUT/t16-probe.sh" "$PROBE" >/dev/null
}

compare() {   # $1 = keys output file: every field equal to the base line, the screen awake again within 3 s
  python3 -I - "$OUT/base.txt" "$1" <<'PY'
import sys
base = open(sys.argv[1]).read().strip().split('|')
bad = 0; n = 0
for line in open(sys.argv[2]):
    f = line.strip().split('|')
    if len(f) < 3 or not f[0].startswith('key='): continue
    n += 1
    key, wake, state = f[0][4:], f[1][5:], f[2:]
    diffs = [f'{a} -> {b}' for a, b in zip(base, state) if a != b]
    if wake == 'none' or (wake.isdigit() and int(wake) > 3000): diffs.append(f'screen not back on (wake={wake})')
    if diffs: bad += 1; print(f'key {key}: ' + '; '.join(diffs))
    elif wake.isdigit() and int(wake) > 0: print(f'key {key}: screen off, back on after {wake} ms (no other change)')
print(f'{n} keys, {bad} with a change')
sys.exit(1 if bad or n == 0 else 0)
PY
}

part_status() {
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  local st home others
  st=$(admin); log "app: $st"
  [[ "$st" == *"owner=true"* && "$st" == *"lockTask=locked"* && "$st" == *"kiosk=true"* ]]; result $? device-owner-lock-task "$st"
  home=$(S cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1)
  [[ "$home" == "$PKG/"* ]]; result $? home "$home"
  others=$( { S cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER
              S cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER; } \
            | grep -oE '^[[:space:]]*[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+/' | tr -d ' /\t' | sort -u | grep -vxE "$PKG|com\.android\.settings|com\.android\.tv\.settings" | tr '\n' ' ')
  [[ -z "$others" ]]; result $? other-apps "enabled launchable apps besides the player (Settings and TV Settings stay on: FallbackHome at boot): ${others:-none}"
  local wl; wl=$(S dumpsys power | grep -c 'mp:kiosk-cpu')
  (( wl > 0 )); result $? cpu-wake-lock "kiosk partial wake lock held: $wl"
  local m; m=$(S getprop sys.KeyMouse.mKeyMouseState)
  [[ "$m" != on ]]; result $? key-mouse-off "sys.KeyMouse.mKeyMouseState=$m"
  local code; code=$(curl -s -o /dev/null -m 5 -w '%{http_code}' "http://$BOX:8080/")
  [[ "$code" == 200 ]]; result $? panel "http://$BOX:8080/ -> $code"
  local r; r=$(resumed); [[ "$r" == *"$PKG"* ]]; result $? resumed "$r"
  local ping; ping=$(ping -c 20 -i 0.5 "$BOX" | tail -1)
  log "ping (Wi-Fi power save kept off by traffic, before T16: avg 73 ms, max 281 ms): $ping"
}

part_boot() {
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  log "graceful reboot (svc power reboot)"
  S svc power reboot || true
  sleep 15
  local t0=$SECONDS ok=1
  while (( SECONDS - t0 < 150 )); do
    "$ADB" connect "$SER" >/dev/null 2>&1
    [[ "$(A get-state 2>/dev/null)" == device ]] && [[ "$(resumed)" == *"$PKG"* ]] && { ok=0; break; }
    sleep 3
  done
  result $ok boot-reachable "player resumed and ADB back $((SECONDS - t0 + 15)) s after the reboot command"
  (( ok == 0 )) || return 1
  sleep 5
  A logcat -d -v monotonic </dev/null > "$OUT/boot.logcat.txt"
  local disp; disp=$(grep -E 'ActivityManager: Displayed ' "$OUT/boot.logcat.txt" | sed -E 's/^ *([0-9.]+) .*Displayed ([^ ]+).*/\1 s \2/' | tr '\n' ';')
  log "displayed since kernel start: ${disp:-none in the log}"
  [[ -n "$disp" && "$(grep -E 'Displayed ' "$OUT/boot.logcat.txt" | grep -vc "$PKG")" == 0 ]]; result $? boot-only-player "$disp"
  local st; st=$(admin)
  [[ "$st" == *"lockTask=locked"* ]]; result $? boot-locked "$st"
  A exec-out screencap -p </dev/null > "$OUT/boot.png" && log "capture: $OUT/boot.png"
}

part_front() {
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  local age
  age=$(S sh -c 'p=$(pidof com.pocaille.mediaplayer); [ -n "$p" ] && awk -v s=$(cut -d" " -f22 /proc/$p/stat) "{print int(\$1 - s/100)}" /proc/uptime')
  if [[ -n "$age" ]] && (( age < 66 )); then log "player alive for $age s: waiting $((66 - age)) s (P6456)"; sleep $((66 - age)); fi
  local ms
  cat > "$OUT/front.sh" <<'FRONT'
am force-stop com.pocaille.mediaplayer
t=0
while [ $t -lt 5000 ]; do
  dumpsys activity activities | grep -m1 mResumedActivity | grep -q com.pocaille.mediaplayer && { echo $t; exit; }
  sleep 0.1; t=$((t+100))
done
echo none
FRONT
  A push "$OUT/front.sh" /data/local/tmp/t16-front.sh >/dev/null
  ms=$(S sh /data/local/tmp/t16-front.sh)
  [[ "$ms" =~ ^[0-9]+$ ]] && (( ms < 2000 )); result $? back-in-front "resumed again ${ms} ms after am force-stop (polling every 100 ms)"
  sleep 3; local st; st=$(admin); [[ "$st" == *"lockTask=locked"* ]]; result $? front-locked "$st"
}

part_combo() {
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  probe_push
  S input keyevent 8 8 10 14 >/dev/null; sleep 1
  S sh $PROBE base > "$OUT/combo-open.txt"
  grep -q 'open:true' "$OUT/combo-open.txt"; result $? combo-0000-opens "$(cat "$OUT/combo-open.txt")"
  S input keyevent 4 >/dev/null; sleep 1
  S sh $PROBE base > "$OUT/combo-close.txt"
  grep -q 'open:false' "$OUT/combo-close.txt"; result $? back-closes "$(cat "$OUT/combo-close.txt")"
}

part_keys() {   # $1 = list of keys for the probe
  box_connect || { result 1 connect "unreachable=$SER"; return 1; }
  probe_push
  if [[ "$(S dumpsys power | grep -c 'mp:kiosk-cpu')" == 0 ]]; then
    result 1 keys "kiosk wake lock missing: a Power key would suspend the box (P6537); not sending any key"; return 1
  fi
  S sh $PROBE base > "$OUT/base.txt"
  log "base: $(cat "$OUT/base.txt")"
  grep -q 'open:false' "$OUT/base.txt" || { result 1 keys "menu not closed at start"; return 1; }
  local tag=$2
  S sh $PROBE keys $1 > "$OUT/keys-$tag.txt"
  local res; res=$(compare "$OUT/keys-$tag.txt"); local code=$?
  echo "$res" > "$OUT/keys-$tag.diff.txt"
  result $code "keys-$tag" "$(echo "$res" | tail -1); details: $OUT/keys-$tag.diff.txt"
}

PARTS=("$@"); (( ${#PARTS[@]} )) || PARTS=(status combo front keys)
for ((i=0; i<${#PARTS[@]}; i++)); do
  case "${PARTS[$i]}" in
    status) part_status ;;
    boot) part_boot ;;
    front) part_front ;;
    combo) part_combo ;;
    longpress) part_keys "long:26 long:3 long:4 long:82 long:23" longpress ;;
    keys)
      range=0-300
      [[ "${PARTS[$((i+1))]:-}" =~ ^[0-9]+-[0-9]+$ ]] && { i=$((i+1)); range=${PARTS[$i]}; }
      part_keys "$(seq -s ' ' "${range%-*}" "${range#*-}")" "$range" ;;
    *) log "unknown part ${PARTS[$i]}"; FAIL=$((FAIL+1)) ;;
  esac
done
log "T16: $PASS PASS, $FAIL FAIL (report: $OUT/report.txt)"
(( FAIL == 0 ))
