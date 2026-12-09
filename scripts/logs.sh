#!/usr/bin/env bash
# Live log of the player (settings, storage, crash guard, shader errors) and the crash journal.
# Usage: scripts/logs.sh          -> logcat of the app
#        scripts/logs.sh crash    -> /sdcard/MediaPlayer/logs/crash.log
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh
box_connect
if [[ "${1:-}" == crash ]]; then A shell cat /sdcard/MediaPlayer/logs/crash.log; exit; fi
A logcat -v time | grep --line-buffered -E 'MediaPlayer\.|AndroidRuntime'
