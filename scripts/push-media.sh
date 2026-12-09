#!/usr/bin/env bash
# Updates the content only (shaders/, videos/, images/ ... and settings.json), then restarts the app. No build.
# Usage: scripts/push-media.sh [source-folder]   (default: ./media, same layout as /sdcard/MediaPlayer)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib-adb.sh
SRC="${1:-media}"
box_connect
A push "$SRC"/. /sdcard/MediaPlayer/
A shell am force-stop "$PKG"
A shell am start -n "$ACT"
