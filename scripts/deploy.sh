#!/usr/bin/env bash
# Deploys MELESUL3.TV (package com.pocaille.mediaplayer) to the HK1 Max over ADB Wi-Fi.
# Usage: scripts/deploy.sh [--no-build] [--media] [--home [--reboot]]
#   default    build, install with -g (storage permissions granted: no dialog on screen), compile on
#              the box (AOT), launch.
#              The launcher (HOME) of the box is NOT changed and the box is NOT rebooted.
#   --no-build install the APK already built
#   --media    push media/ (same folders as /sdcard/MediaPlayer: shaders/ videos/ ...) to the box
#   --home     task T16 only: enable the HOME alias, make it the launcher, kiosk settings
#              (screen always on, no screensaver, no animations), then wait 20 s
#   --reboot   with --home only: graceful reboot (svc power reboot) to check the auto start
# Env: BOX=192.168.1.50 ADB=... (see scripts/lib-adb.sh)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh

BUILD=1 MEDIA=0 HOME_ROLE=0 REBOOT=0
for a in "$@"; do
  case "$a" in
    --no-build) BUILD=0 ;;
    --media) MEDIA=1 ;;
    --home) HOME_ROLE=1 ;;
    --reboot) REBOOT=1 ;;
    *) echo "unknown option: $a"; exit 2 ;;
  esac
done
(( REBOOT == 0 || HOME_ROLE == 1 )) || { echo "--reboot needs --home (task T16)"; exit 2; }

APK=app/build/outputs/apk/debug/app-debug.apk
if (( BUILD )); then
  mkdir -p logs
  echo "== Build (log: logs/build-app.log) =="
  ./scripts/build.sh app > logs/build-app.log 2>&1 || { tail -n 30 logs/build-app.log; exit 1; }
fi
[[ -f "$APK" ]] || { echo "APK missing: $APK"; exit 1; }

box_connect
echo "== Install (-g grants the storage permissions) =="
A install -r -g "$APK"
echo "== Compile on the box (AOT, about 30 s: a debug APK otherwise starts 1.3 s slower) =="
box_aot

if (( MEDIA )) && [[ -d media ]]; then
  echo "== Media =="
  A push media/. /sdcard/MediaPlayer/
fi

if (( HOME_ROLE )); then
  echo "== HOME role and kiosk settings (T16) =="
  A shell pm enable "$PKG/.Home"
  A shell cmd package set-home-activity "$PKG/.Home" || \
    echo "!! set-home-activity failed: press Home once, choose MELESUL3.TV + Always."
  A shell svc power stayon true || true
  A shell settings put global stay_on_while_plugged_in 7 || true
  A shell settings put system screen_off_timeout 2147483647 || true
  A shell settings put secure screensaver_enabled 0 || true
  A shell settings put global window_animation_scale 0 || true
  A shell settings put global transition_animation_scale 0 || true
  A shell settings put global animator_duration_scale 0 || true
  echo "waiting 20 s: Android writes the HOME choice late (HWTEST.md)"
  sleep 20
fi

echo "== Launch =="
A shell am start -n "$ACT" >/dev/null
if (( REBOOT )); then
  echo "== Graceful reboot (svc power reboot) =="
  A shell svc power reboot || true
fi
echo "OK."
