#!/usr/bin/env bash
# T0 hardware test on the HK1 Max, over ADB Wi-Fi. Results: logs/hwtest/ (git-ignored).
# Usage: scripts/hwtest.sh                 -> all automatic steps (no reboot), keys page left on screen
#        scripts/hwtest.sh bench video ...  -> selected steps
# Steps: install info net bench band scale overlay video wifi endurance keys restore
#        adbpersist home   (reboot the box: opt-in only, never part of the default run)
# Env:   BOX=192.168.1.50  ENDURANCE_MIN=30  ADB=/path/to/adb  MP_TOOLS=~/Claude/tools
#        ADB_SERVER_PORT=5038 (own adb server: the shared one on 5037 once got stuck in
#        "No route to host" on this Mac while the box answered on 5555)
set -uo pipefail
cd "$(dirname "$0")/.."

TOOLS="${MP_TOOLS:-$HOME/Claude/tools}"
BOX="${BOX:-192.168.1.50}"
SER="$BOX:5555"
PKG=com.pocaille.mediaplayer.hwtest
ACT="$PKG/.HwTestActivity"
R=/sdcard/MediaPlayer/hwtest
OUT=logs/hwtest
APK=hwtest/build/outputs/apk/debug/hwtest-debug.apk
ORIG_HOME_FILE="$OUT/home-original.txt"
mkdir -p "$OUT/captures"

if [[ -z "${ADB:-}" ]]; then
  for c in "$(command -v adb || true)" "$TOOLS/platform-tools/adb" "$TOOLS/android-sdk/platform-tools/adb"; do
    [[ -n "$c" && -x "$c" ]] && { ADB="$c"; break; }
  done
fi
[[ -n "${ADB:-}" ]] || { echo "adb not found"; exit 1; }

export ANDROID_ADB_SERVER_PORT="${ADB_SERVER_PORT:-5038}"
A() { "$ADB" -s "$SER" "$@"; }
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/hwtest.log"; }
start() { A shell am start -S -n "$ACT" "$@" >/dev/null 2>&1; }
waitfile() { # name timeout_s
  local i=0
  while (( i < $2 )); do
    [[ "$(A shell "[ -f $R/$1 ] && echo yes" 2>/dev/null | tr -d '\r')" == yes ]] && { A pull "$R/$1" "$OUT/$1" >/dev/null; return 0; }
    sleep 2; i=$((i + 2))
  done
  log "TIMEOUT waiting for $1"; return 1
}
cap() { A exec-out screencap -p > "$OUT/captures/$1.png"; }
temps() { A shell 'for z in /sys/class/thermal/thermal_zone*; do printf "%s=%s " $(cat $z/type) $(cat $z/temp); done; printf "gpu_hz=%s cpu0_khz=%s" $(cat /sys/class/devfreq/ff300000.gpu/cur_freq) $(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq)' 2>/dev/null | tr -d '\r'; }
home_now() { A shell cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN 2>/dev/null | tr -d '\r' | tail -1; }
waitboot() { # timeout_s ; prints seconds until adb answers and boot is completed
  local t0=$SECONDS
  while (( SECONDS - t0 < $1 )); do
    "$ADB" connect "$SER" >/dev/null 2>&1
    [[ "$(A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && { echo $((SECONDS - t0)); return 0; }
    sleep 3
    # our own adb server only (port above): restart it if it got stuck
    (( (SECONDS - t0) % 60 < 3 && SECONDS - t0 > 50 )) && "$ADB" kill-server >/dev/null 2>&1
  done
  return 1
}

reboot_box() { # adb reboot, else PowerManager; proves the box really went down (uptime)
  local up0; up0="$(A shell cut -d. -f1 /proc/uptime | tr -d '\r')"
  # Graceful framework shutdown first: plain "adb reboot" skips it, and settings written
  # lazily by Android (preferred HOME, component state: ~10 s delay) are then lost.
  A shell svc power reboot >/dev/null 2>&1 || A reboot >/dev/null 2>&1 || true
  sleep 15
  local up1; up1="$(A shell cut -d. -f1 /proc/uptime 2>/dev/null | tr -d '\r')"
  if [[ -n "$up1" && "$up1" -ge "$up0" ]]; then log "reboot did not happen (uptime $up0 -> $up1)"; return 1; fi
  log "reboot started (uptime was $up0 s)"
}

connect() {
  "$ADB" connect "$SER" >/dev/null 2>&1
  A get-state >/dev/null 2>&1 || { log "box $SER not reachable"; exit 1; }
  [[ -f "$ORIG_HOME_FILE" ]] || home_now > "$ORIG_HOME_FILE"
}

step_install() { log "install"; A install -r -g "$APK" | tail -1; A shell mkdir -p "$R"; }

step_info() { # tests 4 and 9
  log "info (GL + storage)"
  A shell rm -f "$R/glinfo.json" "$R/storage.json"
  start --es mode info
  waitfile glinfo.json 40 && waitfile storage.json 40
  A shell getprop > "$OUT/getprop.txt"
}

step_net() { # tests 1 and 2 (read-only part)
  log "net"
  {
    echo "date: $(date)"
    echo "persist.adb.tcp.port=[$(A shell getprop persist.adb.tcp.port | tr -d '\r')]"
    echo "service.adb.tcp.port=[$(A shell getprop service.adb.tcp.port | tr -d '\r')]"
    echo "ro.adb.secure=[$(A shell getprop ro.adb.secure | tr -d '\r')]"
    A shell grep -n -A2 'bootanim=stopped' /init.rk3328.rc
    A shell ip addr show wlan0 | grep -E 'inet |link/ether'
    A shell dumpsys wifi | grep -E 'mDhcpResults|mWifiInfo' | head -3
    A shell uptime
  } > "$OUT/net.txt" 2>&1
  cat "$OUT/net.txt"
}

step_bench() { # test 5: pure GPU cost offscreen, then on-screen fps (vsync + glFinish)
  log "bench offscreen  temps: $(temps)"
  A shell rm -f "$R/bench-offscreen.json"
  start --es mode benchoff
  waitfile bench-offscreen.json 600
  log "bench on screen (27 configs, about 2 min)  temps: $(temps)"
  A shell rm -f "$R/bench.json"
  start --es mode bench
  waitfile bench.json 900
  log "bench done  temps: $(temps)"
}

step_band() { # test 5, precision capture
  log "band"
  start --es mode band; sleep 5; cap band-1080p
}

step_scale() { # test 5, filter of path A (hardware scaler) vs B
  log "scale"
  start --es mode scale --ei w 320 --ei h 180 --es path A; sleep 5; cap scale-A-320x180
  A shell dumpsys SurfaceFlinger > "$OUT/sf-scale-A.txt"
  start --es mode scale --ei w 320 --ei h 180 --es path B --es filter nearest; sleep 5; cap scale-B-320x180-nearest
}

step_overlay() { # test 6
  log "overlay"
  for p in A B; do for ov in off on; do
    A shell rm -f "$R/overlay-$p-$ov.json"
    start --es mode overlay --es tag "$p-$ov" --es overlay $ov --es shader medium --ei w 640 --ei h 360 --es path $p --ei secs 10
    sleep 7; A shell dumpsys SurfaceFlinger > "$OUT/sf-overlay-$p-$ov.txt"
    waitfile "overlay-$p-$ov.json" 60
    [[ $ov == on ]] && cap "overlay-$p-640x360"
  done; done
}

step_video() { # test 7
  log "video"
  for r in 30 60; do
    [[ "$(A shell "[ -f $R/v1080p$r.mp4 ] && echo yes" | tr -d '\r')" == yes ]] || A push "$OUT/media/v1080p$r.mp4" "$R/" >/dev/null
    A shell rm -f "$R/video-$r.json"
    start --es mode video --es tag $r --es file "$R/v1080p$r.mp4" --es overlay on --ei secs 60
    sleep 20
    A shell dumpsys SurfaceFlinger > "$OUT/sf-video-$r.txt"
    A shell dumpsys media.audio_flinger > "$OUT/audio-video-$r.txt"
    [[ $r == 60 ]] && cap video-1080p60-overlay
    waitfile "video-$r.json" 90
  done
}

step_wifi() { # test 10 (without the phone hotspot part)
  log "wifi"
  A shell rm -f "$R/wifi-open.json" "$R/wifi-add.json"
  start --es mode wifiopen
  sleep 7
  { echo "--- while settings open"; A shell dumpsys activity activities | grep -E 'mResumedActivity|mFocusedActivity'; } > "$OUT/wifi-open.txt"
  A shell input keyevent KEYCODE_BACK; sleep 4
  { echo "--- after BACK"; A shell dumpsys activity activities | grep -E 'mResumedActivity|mFocusedActivity'; } >> "$OUT/wifi-open.txt"
  A pull "$R/wifi-open.json" "$OUT/" >/dev/null
  start --es mode wifiadd
  waitfile wifi-add.json 30
  echo "HWTEST-FAKE entries left in dumpsys wifi: $(A shell dumpsys wifi | grep -c HWTEST-FAKE)" >> "$OUT/wifi-open.txt"
}

step_endurance() { # test 11
  local min="${ENDURANCE_MIN:-30}"
  log "endurance $min min (heavy, 480x270, path A)"
  A shell rm -f "$R/endurance.json" "$R/endurance.csv"
  echo "time,temps" > "$OUT/endurance-temps.csv"
  start --es mode endurance --ei secs $((min * 60)) --ei w 480 --ei h 270 --es path A
  local t0=$SECONDS
  while (( SECONDS - t0 < min * 60 + 90 )); do
    echo "$(date +%H:%M:%S),$(temps)" >> "$OUT/endurance-temps.csv"
    [[ "$(A shell "[ -f $R/endurance.json ] && echo yes" 2>/dev/null | tr -d '\r')" == yes ]] && break
    sleep 30
  done
  A pull "$R/endurance.json" "$OUT/" >/dev/null; A pull "$R/endurance.csv" "$OUT/" >/dev/null
  log "endurance done"
}

step_keys() { # test 3: page left on screen for Jérôme, proven with adb key events first
  log "keys"
  A shell getevent -lp > "$OUT/getevent-lp.txt" 2>&1
  A shell dumpsys input > "$OUT/dumpsys-input.txt" 2>&1
  start --es mode keys; sleep 3
  for k in KEYCODE_0 KEYCODE_5 KEYCODE_9 KEYCODE_DPAD_UP KEYCODE_DPAD_DOWN KEYCODE_DPAD_LEFT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER KEYCODE_BACK KEYCODE_MENU; do
    A shell input keyevent $k; sleep 0.3
  done
  sleep 1
  A shell cat /sdcard/MediaPlayer/keys.log > "$OUT/keys-adbtest.log"
  cap keys-page
  cat "$OUT/keys-adbtest.log" | tail -12
}

step_restore() { # launcher back, HOME alias off
  log "restore"
  start --es mode alias --es state off; sleep 2
  local orig; orig="$(cat "$ORIG_HOME_FILE")"
  [[ "$(home_now)" == "$orig" ]] || A shell cmd package set-home-activity "$orig"
  log "HOME now: $(home_now) (original: $orig)"
}

step_adbpersist() { # test 1 + 2: one reboot, launcher untouched
  log "adbpersist: reboot"
  local ip0; ip0="$(A shell ip -4 addr show wlan0 | grep -o 'inet [0-9.]*' | tr -d '\r')"
  A shell setprop persist.adb.tcp.port 5555
  reboot_box || return 1
  local s; s="$(waitboot 300)" || { log "adbpersist: box NOT back after 300 s"; return 1; }
  local ip1; ip1="$(A shell ip -4 addr show wlan0 | grep -o 'inet [0-9.]*' | tr -d '\r')"
  { echo "reboot -> adb + boot_completed after $((s + 15)) s"; echo "ip before: $ip0  after: $ip1";
    echo "persist.adb.tcp.port after reboot: [$(A shell getprop persist.adb.tcp.port | tr -d '\r')]";
    echo "box uptime when adb answered again: $(A shell "awk '{print \$1}' /proc/uptime" | tr -d '\r') s";
    echo "boot events (ms since kernel start):"; A shell logcat -b events -d | grep -E 'boot_progress_(start|enable_screen)|wm_boot_animation_done'; } | tee "$OUT/adbpersist.txt"
}

step_home() { # test 8: our app as HOME, one reboot, then the original launcher is put back
  log "home: set-home-activity + reboot"
  A shell rm -f "$R/boot.json"
  start --es mode alias --es state on; sleep 2
  A shell cmd package set-home-activity "$PKG/.BootActivity" | tee "$OUT/home-set.txt"
  echo "HOME during test: $(home_now)" | tee -a "$OUT/home-set.txt"
  sleep 20 # let Android write package-restrictions.xml before the reboot
  reboot_box || { step_restore; return 1; }
  local s; s="$(waitboot 300)" || { log "home: box NOT back after 300 s"; return 1; }
  waitfile boot.json 60
  { echo "box uptime when adb answered again: $(A shell "awk '{print \$1}' /proc/uptime" | tr -d '\r') s";
    echo "boot events (ms since kernel start):"; A shell logcat -b events -d | grep -E 'boot_progress_(start|enable_screen)|wm_boot_animation_done';
    echo "top activity: $(A shell dumpsys activity activities | grep mResumedActivity | tr -d '\r')"; } | tee -a "$OUT/home-set.txt"
  cap home-boot
  step_restore
}

connect
STEPS=("$@")
[[ ${#STEPS[@]} -gt 0 ]] || STEPS=(install info net bench band scale overlay video wifi endurance restore keys)
for s in "${STEPS[@]}"; do "step_$s"; done
log "finished: ${STEPS[*]}"
