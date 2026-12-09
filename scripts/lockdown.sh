#!/usr/bin/env bash
# Locks the HK1 Max down as a single-app player (task T16, PLAN.md 13.2), over ADB Wi-Fi only.
# Usage: scripts/lockdown.sh [--no-build] [--dry-run] [--reboot]
#   default    build, install + AOT compile (deploy.sh), then:
#              1. device owner (dpm set-device-owner). Android refuses it while an account exists: the
#                 authenticator apps of the accounts (Google: com.google.android.gms) are disabled for the
#                 call only, then enabled again. The accounts stay on the box (not removed).
#              2. every launchable app except the player is disabled (pm disable-user: reversible, never
#                 uninstalled), the old launcher, the store and Settings included (KEEP="pkg ..." to spare some);
#              3. the app applies lock task, persistent HOME, no keyguard / status bar (am broadcast ... lock);
#              4. kiosk settings (screen always on, no screensaver, no animations), then 20 s wait.
#   --dry-run  print what would be disabled, change nothing
#   --reboot   graceful reboot at the end (svc power reboot, never adb reboot alone)
# The state before the lock-down is written to LOCKDOWN-STATE.md (read back by scripts/unlock.sh).
# Running it again keeps the first "before" state. ADB Wi-Fi is never touched.
# Env: BOX=192.168.1.50 ADB=... KEEP="pkg ..." (see scripts/lib-adb.sh)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh

BUILD=1 DRY=0 REBOOT=0
for a in "$@"; do
  case "$a" in
    --no-build) BUILD=0 ;;
    --dry-run) DRY=1 ;;
    --reboot) REBOOT=1 ;;
    *) echo "unknown option: $a"; exit 2 ;;
  esac
done
STATE=LOCKDOWN-STATE.md
ADMIN="$PKG/.admin.AdminReceiver"
S() { A shell "$@" </dev/null | tr -d '\r'; }
state_get() { [[ -f "$STATE" ]] && sed -n '/^```state$/,/^```$/p' "$STATE" | sed -nE "s/^$1=(.*)$/\1/p" | head -1 || true; }
admin_cmd() { S am broadcast -a com.pocaille.mediaplayer.ADMIN -p "$PKG" --es cmd "$1" | sed -nE 's/.*data="(.*)".*/\1/p'; }
launchables() {
  { S cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER
    S cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER
    S cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME
  } | grep -oE '^[[:space:]]*[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+/' | tr -d ' /\t' | sort -u
}

box_connect
if (( ! DRY )); then
  if (( BUILD )); then scripts/deploy.sh; else scripts/deploy.sh --no-build; fi   # install -g + AOT (P6452)
fi

echo "== State before the lock-down =="
LOCKED_BEFORE=$(state_get locked)
HOME_BEFORE=$(state_get home_before)
SETTINGS_BEFORE=$(state_get settings_before)
DISABLED_BY_US=$(state_get disabled_by_lockdown)
if [[ "$LOCKED_BEFORE" != yes ]]; then
  HOME_BEFORE=$(S cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1)
  [[ "$HOME_BEFORE" == "$PKG"/* ]] && HOME_BEFORE=""   # never restore ourselves as "the old launcher"
  SETTINGS_BEFORE=""
  for k in global:stay_on_while_plugged_in system:screen_off_timeout secure:screensaver_enabled \
           global:window_animation_scale global:transition_animation_scale global:animator_duration_scale; do
    SETTINGS_BEFORE+="$k=$(S settings get "${k%%:*}" "${k#*:}") "
  done
  DISABLED_BY_US=""
fi
DISABLED_NOW=$(S pm list packages -d | sed 's/^package://' | sort -u)
echo "home before: ${HOME_BEFORE:-?}"
echo "already disabled: $(echo $DISABLED_NOW)"

TO_DISABLE=""
for p in $(launchables); do
  [[ "$p" == "$PKG" ]] && continue
  [[ " ${KEEP:-} " == *" $p "* ]] && continue
  # Never: they hold FallbackHome, the only HOME Android accepts before the user is unlocked. Disabled, the box
  # stays on the boot logo for good (2026-11-11). Lock task keeps them out of sight anyway.
  [[ "$p" == com.android.settings || "$p" == com.android.tv.settings ]] && continue
  grep -qx "$p" <<<"$DISABLED_NOW" && continue
  TO_DISABLE+="$p "
done
echo "to disable: ${TO_DISABLE:-none}"
if (( DRY )); then echo "dry run: nothing changed"; exit 0; fi

echo "== Device owner =="
OWNERS=$(S dumpsys device_policy | grep -A3 -i 'Device Owner' || true)
if grep -q "$PKG" <<<"$OWNERS"; then
  echo "already device owner"
else
  # Android refuses dpm set-device-owner while an account exists: authenticators off for this call only.
  AUTH_OFF=""
  for t in $(S dumpsys account | sed -nE 's/.*Account \{name=[^,]*, type=([^}]*)\}.*/\1/p' | sort -u); do
    ap=$(S dumpsys account | grep -F "AuthenticatorDescription {type=$t}" | sed -nE 's/.*ComponentInfo\{([^/]*)\/.*/\1/p' | head -1 || true)
    [[ -n "$ap" ]] && ! grep -qx "$ap" <<<"$DISABLED_NOW" && [[ " $AUTH_OFF " != *" $ap "* ]] && AUTH_OFF+="$ap "
  done
  for ap in $AUTH_OFF; do echo "authenticator off for the call: $ap"; S pm disable-user --user 0 "$ap" >/dev/null; done
  (( ${#AUTH_OFF} )) && sleep 3
  OUT=$(S dpm set-device-owner "$ADMIN" 2>&1 || true)
  for ap in $AUTH_OFF; do S pm enable "$ap" >/dev/null; echo "authenticator back on: $ap"; done
  echo "$OUT"
  grep -q "Success" <<<"$OUT" || { echo "!! dpm set-device-owner failed: nothing else changed (see output above)"; exit 1; }
fi

echo "== Apps out of sight (pm disable-user, reversible) =="
for p in $TO_DISABLE; do
  if S pm disable-user --user 0 "$p" | grep -q "disabled-user"; then DISABLED_BY_US+=" $p"; echo "disabled: $p"
  else echo "!! could not disable $p"; fi
done
# Never disable the system keyboards: still the default input method, every window focus then throws
# IllegalArgumentException and the HOME app crash-loops at boot (box stuck on the logo, 2026-11-11).
DISABLED_BY_US=$(echo $DISABLED_BY_US | tr ' ' '\n' | sort -u | tr '\n' ' ')

echo "== Lock task, persistent HOME, kiosk settings =="
S pm enable "$PKG/.Home" >/dev/null 2>&1 || true   # the device owner package is protected: the component is already enabled by the install
echo "app: $(admin_cmd lock)"
S svc power stayon true || true
S settings put system screen_off_timeout 2147483647 || true
S settings put secure screensaver_enabled 0 || true
S settings put global window_animation_scale 0 || true
S settings put global transition_animation_scale 0 || true
S settings put global animator_duration_scale 0 || true
S setprop sys.KeyMouse.mKeyMouseState off || true

DATE=$(date '+%Y-%m-%d %H:%M')
cat > "$STATE" <<EOF
# Lock-down state of the box (written by scripts/lockdown.sh, read by scripts/unlock.sh)

Last lock-down: $DATE, box $SER, player $(S dumpsys package "$PKG" | sed -nE 's/.*versionName=([^ ]+).*/\1/p' | head -1).
To undo everything: \`scripts/unlock.sh\` (add \`--reboot\` for a graceful reboot afterwards).

| What | Value |
|---|---|
| Launcher before the lock-down | \`${HOME_BEFORE:-unknown}\` |
| Apps disabled by the lock-down (\`pm disable-user\`, not uninstalled) | $(for p in $DISABLED_BY_US; do printf '`%s` ' "$p"; done) |
| Apps already disabled before (left as they are) | $(for p in $DISABLED_NOW; do grep -qw "$p" <<<"$DISABLED_BY_US" || printf '`%s` ' "$p"; done) |
| Settings before | \`$SETTINGS_BEFORE\` |
| Accounts | kept on the box (authenticators disabled for the \`dpm\` call only) |

Do not edit the block below by hand: \`unlock.sh\` reads it.

\`\`\`state
locked=yes
home_before=$HOME_BEFORE
disabled_by_lockdown=$DISABLED_BY_US
settings_before=$SETTINGS_BEFORE
\`\`\`
EOF
S mkdir -p /sdcard/MediaPlayer/logs
A push "$STATE" /sdcard/MediaPlayer/logs/lockdown-state.md >/dev/null || true
echo "state written: $STATE (copy on the box: /sdcard/MediaPlayer/logs/lockdown-state.md)"
echo "waiting 20 s: Android writes the HOME choice and component states late (HWTEST.md test 8)"
sleep 20
A shell am start -n "$ACT" </dev/null >/dev/null
echo "app: $(admin_cmd status)"
if (( REBOOT )); then echo "== Graceful reboot (svc power reboot) =="; S svc power reboot || true; fi
echo "OK."
