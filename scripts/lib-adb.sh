# Sourced by deploy.sh, check-t1.sh, logs.sh, push-media.sh: finds adb like scripts/hwtest.sh and connects
# to the box over Wi-Fi. Env: BOX=192.168.1.50  ADB=/path/to/adb  MP_TOOLS=~/Claude/tools
#      ADB_SERVER_PORT=5038 (own adb server: the shared one on 5037 once got stuck, see HWTEST.md)
TOOLS="${MP_TOOLS:-$HOME/Claude/tools}"
BOX="${BOX:-192.168.1.50}"
SER="$BOX:5555"
PKG=com.pocaille.mediaplayer
ACT="$PKG/.MainActivity"
if [[ -z "${ADB:-}" ]]; then
  for c in "$(command -v adb || true)" "$TOOLS/platform-tools/adb" "$TOOLS/android-sdk/platform-tools/adb"; do
    [[ -n "$c" && -x "$c" ]] && { ADB="$c"; break; }
  done
fi
[[ -n "${ADB:-}" ]] || { echo "adb not found (set ADB, or install platform-tools in $TOOLS)"; exit 1; }
export ANDROID_ADB_SERVER_PORT="${ADB_SERVER_PORT:-5038}"
A() { "$ADB" -s "$SER" "$@"; }
box_connect() {
  "$ADB" connect "$SER" >/dev/null 2>&1
  local i
  for i in 1 2 3 4 5; do
    [[ "$(A get-state 2>/dev/null)" == device ]] && return 0
    sleep 2; "$ADB" connect "$SER" >/dev/null 2>&1
  done
  echo "box $SER not reachable over adb"; return 1
}
# A debug APK is installed "run-from-apk" (interpreted, then JIT): measured on the box, the first image then
# comes 1.3 s later at each app start (TESTS.md, reactivity). Compile it on the box after every install
# (about 30 s, kept across reboots); a failure only leaves the app slower.
box_aot() {
  A shell cmd package compile -m speed -f "$PKG" </dev/null >/dev/null 2>&1 || echo "!! AOT compile failed: the app runs, only slower"
}
