#!/usr/bin/env bash
# One command from a blank HK1 Max (Android, ADB Wi-Fi on) to the locked MELESUL3.TV player (task T15).
# Usage: scripts/setup-box.sh [--yes] [--no-build] [--no-media] [--no-reboot] [--dry-run]
#   --yes        do not ask for the confirmation (unattended run)
#   --no-build   install the APK already built (app/build/outputs/apk/debug/app-debug.apk)
#   --no-media   do not push media/ (shaders, videos, texts, fonts) to the box
#   --no-reboot  stop after the lock-down: no reboot, final check on the running box
#   --dry-run    connect, check, list what the lock-down would disable (scripts/lockdown.sh --dry-run), change nothing
# Steps: 1 tools and box reachable, 2 warning + confirmation, 3 build + install + AOT + permissions + folders + media,
#        4 lock-down (scripts/lockdown.sh: device owner, apps disabled, HOME, kiosk), 5 graceful reboot,
#        6 final check (device owner, HOME, process, screen, HTTP API), report.
# Stops at the first error with the reason and what to do. Safe to run again (lockdown.sh keeps the first "before" state).
# Needs scripts/lockdown.sh and scripts/unlock.sh (task T16). Env: BOX=192.168.1.50 ADB=... MP_TOOLS=... (see scripts/lib-adb.sh)
# Documentation (French): MANUEL.md.
set -euo pipefail
cd "$(dirname "$0")/.."

YES=0 BUILD=1 MEDIA=1 REBOOT=1 DRY=0
for a in "$@"; do
  case "$a" in
    --yes) YES=1 ;;
    --no-build) BUILD=0 ;;
    --no-media) MEDIA=0 ;;
    --no-reboot) REBOOT=0 ;;
    --dry-run) DRY=1 ;;
    -h|--help) sed -n '2,13p' "$0"; exit 0 ;;
    *) echo "unknown option: $a (see --help)"; exit 2 ;;
  esac
done

STEP="start"
fail() {   # fail "what happened" "what to do"
  echo
  echo "!! STOPPED at step: $STEP"
  echo "!! $1"
  [[ -n "${2:-}" ]] && echo "   -> $2"
  echo "   Nothing is rolled back by this script. To put the box back as before: scripts/unlock.sh --reboot"
  exit 1
}

# ---------------------------------------------------------------- 1. tools and box
STEP="1/6 tools and box"
echo "== 1/6 Tools and box =="
for f in scripts/lib-adb.sh scripts/deploy.sh scripts/lockdown.sh scripts/unlock.sh; do
  [[ -f "$f" ]] || fail "missing $f" "the lock-down scripts come from task T16: update the repository (git pull) first"
done
source scripts/lib-adb.sh   # finds adb (exits with a message if absent); defines A, box_connect, BOX, SER, PKG
box_connect || fail "box $SER is not reachable over adb" \
  "check power and Wi-Fi (same network as the Mac), the IP (BOX=<ip>), and that ADB over network is on (MANUEL.md, Mise en route)"
S() { A shell "$@" </dev/null | tr -d '\r'; }
MODEL=$(S getprop ro.product.model)
ANDROID=$(S getprop ro.build.version.release)
echo "box: $SER  model=${MODEL:-?}  android=${ANDROID:-?}"
[[ "$ANDROID" == 9* ]] || echo "!! warning: Android ${ANDROID:-?}; the player was made and tested for Android 9 (HK1 Max, RK3318)"
if S dumpsys device_policy | grep -A3 -i 'Device Owner' | grep -q "$PKG"; then
  echo "note: the player is already device owner: this box is already locked, the script will refresh it."
fi

if (( DRY )); then
  STEP="dry run"
  echo "== Dry run: what the lock-down would disable =="
  scripts/lockdown.sh --dry-run || fail "lockdown.sh --dry-run failed" "read the messages above"
  echo "Dry run done: nothing changed."
  exit 0
fi

# ---------------------------------------------------------------- 2. warning
STEP="2/6 confirmation"
cat <<MSG

== 2/6 READ THIS BEFORE GOING ON ==
This turns the box $SER into a single-purpose MELESUL3.TV player.
  - Installs the app (com.pocaille.mediaplayer) and makes it DEVICE OWNER. Android cannot remove a device owner
    by itself: only scripts/unlock.sh (or a factory reset) gives it up. IRREVERSIBLE without that script.
  - Disables (does not uninstall) every other launchable app: old launcher, store, Settings, Plex... The box then
    shows nothing but the player; the Android Settings screen is gone. Reversible with scripts/unlock.sh.
  - Makes the player the permanent home screen. Home, Back, Menu, Power... do nothing; the menu opens with 1 1 3 7.
  - Keeps the screen always on, no screensaver, no animations. Reboots the box once at the end (graceful).
  - ADB Wi-Fi stays on: it is the way back (scripts/unlock.sh) and the way to update the app.
  - Accounts (Google...) stay on the box; no account is removed.
Before going on: be on the same Wi-Fi as the box, have its remote at hand, and a way to unplug the box.
MSG
if (( ! YES )); then
  [[ -t 0 ]] || fail "no terminal to ask the confirmation" "add --yes to run unattended"
  read -r -p "Type LOCK to continue, anything else stops here: " ANS || ANS=""
  [[ "$ANS" == LOCK ]] || { echo "Cancelled: nothing was changed."; exit 0; }
fi

# ---------------------------------------------------------------- 3. build, install, permissions, folders, media
STEP="3/6 build and install"
echo "== 3/6 Build + install + AOT compile =="
if (( BUILD )); then
  scripts/deploy.sh || fail "build or install failed" "build log: logs/build-app.log (tail -n 40); JDK 17 and Android SDK: see scripts/build.sh"
else
  scripts/deploy.sh --no-build || fail "install failed" "is app/build/outputs/apk/debug/app-debug.apk there? Run without --no-build"
fi

STEP="3/6 permissions and folders"
echo "== Permissions and folders =="
for p in android.permission.READ_EXTERNAL_STORAGE android.permission.WRITE_EXTERNAL_STORAGE android.permission.ACCESS_FINE_LOCATION; do
  S pm grant "$PKG" "$p" >/dev/null 2>&1 || echo "note: no grant needed or possible for $p (install -g already did it, or not declared)"
done
for d in shaders videos images texts fonts logs; do S mkdir -p "/sdcard/MediaPlayer/$d"; done
echo "folders on the box: $(S ls /sdcard/MediaPlayer | tr '\n' ' ')"
if (( MEDIA )) && [[ -d media ]]; then
  STEP="3/6 media"
  echo "== Media (media/ -> /sdcard/MediaPlayer/) =="
  A push media/. /sdcard/MediaPlayer/ || fail "media push failed" "free space on the box? Retry with scripts/push-media.sh, or use --no-media"
fi

# ---------------------------------------------------------------- 4. lock-down
STEP="4/6 lock-down"
echo "== 4/6 Lock-down (scripts/lockdown.sh) =="
scripts/lockdown.sh --no-build || fail "lockdown.sh failed" \
  "read its last lines; the player is installed and the box still answers on adb. Try scripts/lockdown.sh --dry-run, fix, run this script again. Undo: scripts/unlock.sh"
grep -q '^locked=yes' LOCKDOWN-STATE.md || fail "LOCKDOWN-STATE.md does not say locked=yes after lockdown.sh" \
  "do not reboot; check the box with scripts/check-t16.sh status"

# ---------------------------------------------------------------- 5. reboot
if (( REBOOT )); then
  STEP="5/6 reboot"
  echo "== 5/6 Graceful reboot (svc power reboot) =="
  A shell svc power reboot </dev/null || true
  sleep 25
  box_connect || { sleep 30; box_connect; } || fail "the box does not come back on adb after the reboot" \
    "wait 2 minutes; if still silent, unplug and replug it (MANUEL.md, Dépannage)"
  echo "waiting 40 s for the player to start..."
  sleep 40
else
  echo "== 5/6 Reboot skipped (--no-reboot): the final check runs on the running box =="
fi

# ---------------------------------------------------------------- 6. final check
STEP="6/6 final check"
echo "== 6/6 Final check =="
OK=0 BAD=0
chk() { if [[ "$1" == ok ]]; then echo "  OK   $2"; OK=$((OK+1)); else echo "  FAIL $2"; BAD=$((BAD+1)); fi; }
if S dumpsys device_policy | grep -A3 -i 'Device Owner' | grep -q "$PKG"; then chk ok "player is device owner"; else chk no "player is NOT device owner"; fi
if S cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1 | grep -q "^$PKG/"; then
  chk ok "HOME is the player"; else chk no "HOME is not the player"; fi
if [[ -n "$(S pidof "$PKG")" ]]; then chk ok "player process running"; else chk no "player process not running"; fi
if S dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | grep -q "$PKG"; then chk ok "player has the screen"; else chk no "player does not have the screen"; fi
IP=$(S ip -4 addr show wlan0 | sed -nE 's/.*inet ([0-9.]+)\/.*/\1/p' | head -1)
[[ -n "$IP" ]] || IP="$BOX"
if command -v curl >/dev/null 2>&1; then
  TOKEN=$(curl -fsS -m 8 "http://$IP:8080/api/login" -H 'Content-Type: application/json' --data '{"pin":"0000"}' 2>/dev/null \
    | python3 -c 'import json,sys;print(json.load(sys.stdin).get("token",""))' 2>/dev/null || true)
  if [[ -n "$TOKEN" ]] && curl -fsS -m 8 -H "Authorization: Bearer $TOKEN" "http://$IP:8080/api/state" >/dev/null 2>&1; then
    chk ok "HTTP API answers at http://$IP:8080 (code 0000)"
  else chk no "HTTP API does not answer at http://$IP:8080"; fi
else echo "  --   curl not found: HTTP API not checked"; fi
if [[ "$(S settings get system screen_off_timeout)" == 2147483647 ]]; then chk ok "screen never times out"; else chk no "screen timeout not set"; fi
echo "($OK ok, $BAD failed). More: scripts/check-t16.sh status"
(( BAD == 0 )) || fail "$BAD check(s) failed" "wait a minute and run scripts/check-t16.sh status; logs: scripts/logs.sh; undo: scripts/unlock.sh --reboot"

STEP="start"
cat <<MSG

DONE. The box $SER is a locked MELESUL3.TV player.
  Menu: on the remote, press 1 1 3 7.   Panel: http://$IP:8080 (code 0000).   Undo: scripts/unlock.sh --reboot.
  Manual (French): MANUEL.md.
MSG
