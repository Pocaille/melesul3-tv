#!/usr/bin/env bash
# Undoes scripts/lockdown.sh (task T16): the box is back as before, over ADB Wi-Fi only.
# Usage: scripts/unlock.sh [--reboot]
#   1. the app leaves lock task, drops the persistent HOME, keyguard / status bar back, gives up device owner
#      (am broadcast ... unlock: dpm cannot remove a device owner that is not test-only);
#   2. the apps listed in LOCKDOWN-STATE.md (disabled_by_lockdown) are enabled again;
#   3. the old launcher is HOME again, the HOME alias of the player is disabled, settings put back;
#   4. 20 s wait (Android writes HOME late), then --reboot: graceful reboot (svc power reboot).
# The player stays installed (a normal app again). LOCKDOWN-STATE.md is marked unlocked.
# Env: BOX=192.168.1.50 ADB=... (see scripts/lib-adb.sh)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh

REBOOT=0
for a in "$@"; do
  case "$a" in
    --reboot) REBOOT=1 ;;
    *) echo "unknown option: $a"; exit 2 ;;
  esac
done
STATE=LOCKDOWN-STATE.md
S() { A shell "$@" </dev/null | tr -d '\r'; }
state_get() { [[ -f "$STATE" ]] && sed -n '/^```state$/,/^```$/p' "$STATE" | sed -nE "s/^$1=(.*)$/\1/p" | head -1 || true; }
admin_cmd() { S am broadcast -a com.pocaille.mediaplayer.ADMIN -p "$PKG" --es cmd "$1" | sed -nE 's/.*data="(.*)".*/\1/p'; }

box_connect
if [[ ! -f "$STATE" ]]; then
  # The Mac copy is missing: use the one lockdown.sh left on the box.
  A pull /sdcard/MediaPlayer/logs/lockdown-state.md "$STATE" >/dev/null 2>&1 || { echo "!! no $STATE (Mac or box): nothing to restore"; exit 1; }
fi
HOME_BEFORE=$(state_get home_before)
DISABLED_BY_US=$(state_get disabled_by_lockdown)
SETTINGS_BEFORE=$(state_get settings_before)

echo "== Device owner and lock task off =="
echo "app: $(admin_cmd unlock)"
if S dumpsys device_policy | grep -A3 -i "Device Owner" | grep -q "$PKG"; then
  echo "!! the player is still device owner (app not answering?). Install a working APK (scripts/deploy.sh) and run unlock.sh again."
  exit 1
fi

echo "== Apps back =="
for p in $DISABLED_BY_US; do
  S pm enable "$p" | grep -q "new state: enabled" && echo "enabled: $p" || echo "!! could not enable $p"
done

echo "== Launcher and settings =="
S pm disable "$PKG/.Home" >/dev/null || true
if [[ -n "$HOME_BEFORE" ]]; then
  S cmd package set-home-activity "$HOME_BEFORE" || echo "!! set-home-activity $HOME_BEFORE failed: press Home once and choose it + Always"
fi
for kv in $SETTINGS_BEFORE; do
  k=${kv%%=*} v=${kv#*=}
  ns=${k%%:*} key=${k#*:}
  if [[ "$v" == null || -z "$v" ]]; then S settings delete "$ns" "$key" >/dev/null || true
  else S settings put "$ns" "$key" "$v" || true; fi
done

python3 -I - "$STATE" <<'EOF'
import sys, re, datetime
p = sys.argv[1]; s = open(p).read()
s = re.sub(r'^locked=.*$', 'locked=no', s, count=1, flags=re.M)
stamp = datetime.datetime.now().strftime('%Y-%m-%d %H:%M')
s = re.sub(r'^(Last lock-down: .*)$', r'\1\nUnlocked: ' + stamp + ' (scripts/unlock.sh).', s, count=1, flags=re.M)
open(p, 'w').write(s)
EOF
echo "waiting 20 s: Android writes the HOME choice and component states late (HWTEST.md test 8)"
sleep 20
echo "home now: $(S cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1)"
echo "app: $(admin_cmd status)"
if (( REBOOT )); then echo "== Graceful reboot (svc power reboot) =="; S svc power reboot || true; fi
echo "OK."
