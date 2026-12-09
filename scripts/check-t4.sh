#!/usr/bin/env bash
# T4: native overlays on the HK1 Max. Build first: scripts/build.sh app.
# Usage: scripts/check-t4.sh [native fps phrases image anchors latency missing idle hardware]
# Default: all cases (~4 min). Always saves/restores settings and its fixture files, including on exit.
# T4_VIDEO overrides media/videos/test-1080p30.mp4, then media/videos/loop.mp4 (if present).
# If neither local clip exists, the existing /sdcard/MediaPlayer/videos/loop.mp4 is used.
# No video/font download or generation. Fixtures: two UTF-8 lists, one small alpha test PNG and a solid
# shader written by this script on the checking Mac. No GPU work on the Mac.
# Full-size PNGs and 1:1 text crop: hwtest/captures/t4/. Logs/report/backup: logs/check-t4/run-*/.
# Every check prints PASS/FAIL with measured evidence. Visual review is a separate, mandatory step:
#   python3 scripts/check-t4-metrics.py review <run-directory>/visual-review.json
# See TESTS.md for the review keys and T1/T2 regression commands. Never changes HOME, reboots or uninstalls.
set -uo pipefail
cd "$(dirname "$0")/.."
# Prefer the measured 1080p30 local fixture without overriding an explicit caller choice.
if [[ -z "${T4_VIDEO:-}" ]]; then
  if [[ -f media/videos/test-1080p30.mp4 ]]; then T4_VIDEO=media/videos/test-1080p30.mp4
  elif [[ -f media/videos/loop.mp4 ]]; then T4_VIDEO=media/videos/loop.mp4; fi
fi
source scripts/lib-adb.sh
R=/sdcard/MediaPlayer
RUN="$(date +%Y%m%d-%H%M%S)-$$"
OUT="logs/check-t4/run-$RUN"
CAP=hwtest/captures/t4
ARCHIVE="$R/_to_delete/check-t4-$RUN"
APK=app/build/outputs/apk/debug/app-debug.apk
mkdir -p "$OUT/backup" "$CAP"
PASS=0 FAIL=0 RESTORE=0
FILES=(settings.json settings.bak settings.json.tmp settings.bak.tmp
  texts/t4-overlay-a.txt texts/t4-overlay-b.txt images/t4-overlay-alpha.png shaders/t4-overlay-solid.frag videos/t4-overlay-video.mp4)
S() { A shell "$@" </dev/null; }
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/report.txt"; }
result() {
  local code=$1 name=$2 evidence=$3
  if (( code == 0 )); then PASS=$((PASS+1)); log "PASS $name: $evidence"
  else FAIL=$((FAIL+1)); log "FAIL $name: $evidence"; fi
}
metric() {
  local name=$1 mode=$2 measured code
  shift 2
  measured="$(python3 scripts/check-t4-metrics.py "$mode" "$@" 2>&1)"; code=$?
  result "$code" "$name" "$measured"
}
# adb shell joins its arguments with spaces and the box shell splits them again: quote each one for the remote shell.
rq() { printf "'%s'" "$(printf %s "$1" | sed "s/'/'\\\\''/g")"; }
bc() {
  local a cmd="am broadcast -a com.pocaille.mediaplayer.DEBUG -p $PKG"
  for a in "$@"; do cmd="$cmd $(rq "$a")"; done
  S "$cmd" > "$OUT/broadcast.txt"
}
clearlog() { A logcat -c </dev/null; }
save_log() { A logcat -d -v time </dev/null > "$OUT/$1.logcat.txt"; }
focus() { S dumpsys window windows | grep mCurrentFocus | tr -d '\r'; }
waitfor() {
  local pattern=$1 max=$2 n=0
  while (( n < max * 2 )); do
    # Read the full command output before grep: grep -q on a pipe can SIGPIPE adb under pipefail.
    if A logcat -d -v time </dev/null > "$OUT/wait.logcat.txt" && grep -qE "$pattern" "$OUT/wait.logcat.txt"; then return 0; fi
    sleep 0.5; n=$((n+1))
  done
  return 1
}
capture() {
  A exec-out screencap -p </dev/null > "$CAP/$1.png"
  local code=$? measured
  if (( code == 0 )); then
    measured="$(python3 - "$CAP/$1.png" <<'PY'
from pathlib import Path
import struct,sys
p=Path(sys.argv[1]); data=p.read_bytes()
valid=len(data)>=24 and data[:8]==b'\x89PNG\r\n\x1a\n'
size=struct.unpack('>II',data[16:24]) if valid else None
print('file='+str(p)+' bytes='+str(len(data))+' nativeSize='+str(size)+' (no resampling)')
sys.exit(0 if size==(1920,1080) else 1)
PY
)"; code=$?
  else measured="screencap exit=$code file=$CAP/$1.png"; fi
  result "$code" "capture-$1" "$measured"
}
launch() { S am force-stop "$PKG"; clearlog; S am start -n "$ACT" > "$OUT/launch.txt"; }
backup() {
  local f
  # Complete the entire backup before any install, settings update or fixture push.
  for f in "${FILES[@]}"; do
    mkdir -p "$OUT/backup/$(dirname "$f")"
    if S test -f "$R/$f"; then
      A pull "$R/$f" "$OUT/backup/$f" </dev/null > "$OUT/pull.txt" 2>&1 || return 1
      echo "$f" >> "$OUT/present.txt"
    else
      echo "$f" >> "$OUT/absent.txt"
    fi
  done
}
restore() {
  (( RESTORE == 1 )) || return 0
  RESTORE=0
  local f code=0 reconnect measured
  S am force-stop "$PKG" || code=1
  S mkdir -p "$ARCHIVE" || code=1
  for f in "${FILES[@]}"; do
    if [[ -f "$OUT/backup/$f" ]]; then
      A push "$OUT/backup/$f" "$R/$f" </dev/null > "$OUT/restore-push.txt" 2>&1 || code=1
    elif [[ -f "$OUT/absent.txt" ]] && grep -Fxq "$f" "$OUT/absent.txt"; then
      # Only test-created files are moved away. No permanent deletion, even for fixtures.
      if S test -f "$R/$f"; then
        S mkdir -p "$ARCHIVE/$(dirname "$f")" || code=1
        S mv "$R/$f" "$ARCHIVE/$f" || code=1
      fi
    fi
  done
  S am start -n "$ACT" > "$OUT/restore-start.txt" || code=1
  sleep 4
  reconnect="$("$ADB" connect "$SER" 2>&1)"
  [[ "$(A get-state </dev/null 2>/dev/null)" == device ]] || code=1
  measured="$(focus)"
  [[ "$measured" == *"$PKG.MainActivity"* ]] || code=1
  result "$code" restore "connect=$reconnect focus=$measured backup=$OUT/backup archive=$ARCHIVE"
}
finish() {
  local status=$?
  trap - EXIT
  restore
  log "RESULT: $PASS passed, $FAIL failed; logs=$OUT; captures=$CAP; visual review required (TESTS.md)"
  (( FAIL == 0 && status == 0 )) && exit 0
  exit 1
}
trap finish EXIT
trap 'exit 130' INT TERM

prepare() {
  local measured code
  box_connect || { result 1 connect "device=$SER unreachable"; return 1; }
  [[ -f "$APK" ]] || { result 1 apk "missing=$APK; run scripts/build.sh app"; return 1; }
  backup || { result 1 backup "incomplete backup=$OUT/backup; no box files changed"; return 1; }
  RESTORE=1
  measured="$(A install -r -g "$APK" </dev/null 2>&1)"; code=$?
  box_aot
  result "$code" install "$measured"
  (( code == 0 )) || return 1
  # These are test fixtures only; no generated artwork, dependency or bundled font.
  python3 - "$OUT" <<'PY'
from pathlib import Path
import struct, sys, zlib
d = Path(sys.argv[1])
(d/'a.txt').write_text('Été à Montréal\n\nÇa tourne !\n', encoding='utf-8')
(d/'b.txt').write_text('Noël et façade\nDeuxième fichier\n', encoding='utf-8')
(d/'solid.frag').write_text('void mainImage(out vec4 o, in vec2 p){o=vec4(32.0/255.0,64.0/255.0,96.0/255.0,1.0);}\n')
def chunk(tag, data):
    return struct.pack('>I',len(data))+tag+data+struct.pack('>I',zlib.crc32(tag+data)&0xffffffff)
w,h=4096,2304
compressor=zlib.compressobj()
data=b''.join(compressor.compress(b'\0'+bytes((240,32,160,255 if y<h//3 else 128 if y<2*h//3 else 0))*w) for y in range(h))+compressor.flush()
(d/'alpha.png').write_bytes(b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',w,h,8,6,0,0,0))+chunk(b'IDAT',data)+chunk(b'IEND',b''))
PY
  code=$?; result "$code" fixtures "two UTF-8 lists; 4096x2304 RGBA PNG (alpha 255/128/0); solid #204060 shader"
  (( code == 0 )) || return 1
  S mkdir -p "$R/texts" "$R/images" "$R/shaders" "$R/videos" || return 1
  A push "$OUT/a.txt" "$R/texts/t4-overlay-a.txt" </dev/null > "$OUT/push.txt" || return 1
  A push "$OUT/b.txt" "$R/texts/t4-overlay-b.txt" </dev/null > "$OUT/push.txt" || return 1
  A push "$OUT/alpha.png" "$R/images/t4-overlay-alpha.png" </dev/null > "$OUT/push.txt" || return 1
  A push "$OUT/solid.frag" "$R/shaders/t4-overlay-solid.frag" </dev/null > "$OUT/push.txt" || return 1
  launch
  waitfor 'switch to .*ready in' 15 || { result 1 ready "no background ready after 15 s"; return 1; }
  bc --es file pixel-tunnel.frag --ei fade 0 --ez adaptive false --ez stats false \
    --ez textEnabled false --es textSource fixed --es textFont builtin:mono --ef textSize 5 \
    --ef textOpacity 1 --es textColor '#FFFFFF' --es textAnchor bottom-center --ef textX 0 --ef textY 0 --ez textOutline true \
    --ez imageEnabled false --ef imageOpacity 1 --ef imageX 0 --ef imageY 0 --ef safeX 5 --ef safeY 5
  waitfor 'show shader pixel-tunnel.frag' 12 || return 1
  sleep 3
  result 0 ready "player=$(focus) shader=pixel-tunnel.frag adaptive=false"
}

case_native() {
  clearlog
  bc --es text 'Été à Montréal — Ça tourne ! Noël, façade.' --es textFont builtin:mono \
    --ef textSize 5 --ef textOpacity 1 --es textColor '#FFFFFF' --es textAnchor bottom-center \
    --ef textX 0 --ef textY 0 --ez textOutline true
  sleep 7
  save_log native
  metric native native "$OUT/native.logcat.txt"
  capture 1-native-1080p
  metric native-crop crop "$OUT/native.logcat.txt" "$CAP/1-native-1080p.png" "$CAP/1-native-text-100pct.png"
}
case_fps() {
  bc --ez textEnabled false --ez imageEnabled false
  sleep 2; clearlog; sleep 12; save_log fps-without
  metric fps-without-overlay fps "$OUT/fps-without.logcat.txt"
  bc --es textFiles t4-overlay-a.txt,t4-overlay-b.txt --ei textInterval 1 --ez textShuffle true \
    --es image t4-overlay-alpha.png --ef imageScale 20 --ef imageOpacity 1 --es imageAnchor top-right --ef imageX 0 --ef imageY 0
  sleep 2; clearlog; sleep 12; save_log fps-with
  metric fps-with-overlay-and-phrase-cuts fps-overlay "$OUT/fps-with.logcat.txt" "$OUT/fps-without.logcat.txt"
  local n; n=$(grep -c 'text drawn:' "$OUT/fps-with.logcat.txt")
  (( n >= 8 )); result "$?" phrase-cuts "drawn phrases=$n in 12 s; background restart checked by fps metric"
}
case_phrases() {
  clearlog
  bc --es textFiles t4-overlay-a.txt,t4-overlay-b.txt --ei textInterval 1 --ez textShuffle false
  sleep 7; save_log phrases
  local measured code
  measured="$(python3 - "$OUT/phrases.logcat.txt" <<'PY'
import re,sys
from pathlib import Path
p=re.findall(r'text drawn: .*?phrase=(.*)',Path(sys.argv[1]).read_text())
expected=['Été à Montréal','Ça tourne !','Noël et façade','Deuxième fichier']
print('phrases='+repr(p))
sys.exit(0 if any(p[i:i+4]==expected for i in range(len(p)-3)) else 1)
PY
)"; code=$?
  result "$code" merged-list-order "$measured"
}
case_image() {
  bc --ez textEnabled false --ez imageEnabled false --es file t4-overlay-solid.frag --ei fade 0 --es step 320x180
  waitfor 'switch to t4-overlay-solid.frag' 12 || result 1 shader-alpha-ready "no solid shader ready after 12 s"
  clearlog
  bc --es image t4-overlay-alpha.png --ez imageEnabled true --ef imageScale 40 --ef imageOpacity 1 \
    --es imageAnchor center --ef imageX 0 --ef imageY 0
  sleep 2; save_log alpha-shader; capture 2-alpha-shader
  metric alpha-on-shader alpha "$OUT/alpha-shader.logcat.txt" "$CAP/2-alpha-shader.png"
  bc --ef imageScale 35 --ef imageOpacity 0.5 --es imageAnchor top-right
  sleep 0.5
  bc --ef imageScale 40 --ef imageOpacity 1 --es imageAnchor center
  sleep 0.5; save_log image-reuse
  local decodes; decodes=$(grep -c 'image decoded: t4-overlay-alpha.png' "$OUT/image-reuse.logcat.txt")
  (( decodes == 1 )); result "$?" image-decoded-once "decodes=$decodes across scale, opacity and anchor changes"
  # A supplied clip gets a private test name; an existing box loop is never overwritten.
  local file=loop.mp4 code=0 measured
  if [[ -n "${T4_VIDEO:-}" ]]; then
    [[ -f "$T4_VIDEO" ]] && A push "$T4_VIDEO" "$R/videos/t4-overlay-video.mp4" </dev/null > "$OUT/push-video.txt" || code=1
    file=t4-overlay-video.mp4
  elif ! S test -f "$R/videos/loop.mp4"; then code=1; fi
  if (( code != 0 )); then result 1 alpha-on-video "video missing; supply T4_VIDEO=/absolute/path/to/existing.mp4"; return; fi
  clearlog
  bc --es videoFile "$file" --es mode video
  waitfor "switch to $file" 15; code=$?
  sleep 2; save_log alpha-video; capture 3-alpha-video
  measured="$(grep 'show video\|video error\|switch to' "$OUT/alpha-video.logcat.txt" | tr '\n' ';')"
  grep -q 'video error' "$OUT/alpha-video.logcat.txt" && code=1
  result "$code" video-overlay-capture "file=$file evidence=$measured; inspect $CAP/3-alpha-video.png for alpha"
  S dumpsys SurfaceFlinger > "$OUT/hardware-video.txt"
  metric hardware-video hardware "$OUT/hardware-video.txt"
  bc --es file pixel-tunnel.frag --es step 960x540 --ez imageEnabled false
  waitfor 'switch to pixel-tunnel.frag' 12 || result 1 return-shader "no pixel-tunnel after video"
  sleep 2
}
case_anchors() {
  local anchor
  for anchor in top-left top-center top-right center-left center center-right bottom-left bottom-center bottom-right; do
    clearlog
    bc --es text "Anchor: $anchor" --es textAnchor "$anchor" --ef textSize 5 --ef textX 0 --ef textY 0 --ef safeX 5 --ef safeY 10 \
      --es image t4-overlay-alpha.png --ef imageScale 15 --ef imageOpacity 0.6 --es imageAnchor "$anchor"
    sleep 0.5; save_log "anchor-$anchor"
    metric "anchor-$anchor" geometry "$OUT/anchor-$anchor.logcat.txt" "$anchor" 5 10
    metric "image-anchor-$anchor" image-geometry "$OUT/anchor-$anchor.logcat.txt" "$anchor" 5 10
    capture "4-anchor-$anchor"
  done
  clearlog
  bc --es text 'Automatic wrapping: Été à Montréal, Noël et façade. A longer sentence fills the useful area without reducing native font quality.' --ef textSize 8 --ez imageEnabled false
  sleep 0.5; save_log wrapping; capture 4-wrapping
  local lines; lines=$(sed -nE 's/.* lines=([0-9]+) .*/\1/p' "$OUT/wrapping.logcat.txt" | tail -1)
  [[ -n "$lines" && "$lines" -gt 1 ]]; result "$?" wrapping "lines=${lines:-missing}; native font 8% of output height"
  bc --ef safeX 5 --ef safeY 5
}
case_latency() {
  bc --es text 'Latency probe' --es textAnchor center --ef textSize 5 --ez imageEnabled false
  sleep 1
  local layer
  layer="$(S dumpsys SurfaceFlinger --list | tr -d '\r' | grep "$PKG" | grep MainActivity | grep -v SurfaceView | tail -1)"
  [[ -n "$layer" ]] || { result 1 latency "window layer not found in SurfaceFlinger --list"; return; }
  local size
  for size in 6 7 8; do
    clearlog
    S dumpsys SurfaceFlinger --latency-clear "$layer" > "$OUT/latency-clear.txt"
    bc --ef textSize "$size"
    sleep 0.5; save_log "latency-$size"
    S dumpsys SurfaceFlinger --latency "$layer" > "$OUT/latency-$size.txt"
    metric "visible-setting-latency-size-$size" latency "$OUT/latency-$size.logcat.txt" "$OUT/latency-$size.txt"
  done
}
case_missing() {
  clearlog
  bc --es text 'Fallback é' --es textFiles t4-file-does-not-exist.txt --es textFont t4-font-does-not-exist.ttf \
    --es image t4-image-does-not-exist.png --ef textSize 5
  sleep 2; save_log missing
  local code=0 measured
  grep -q 'text lists contain no readable phrases; fixed text used' "$OUT/missing.logcat.txt" || code=1
  grep -q 'font t4-font-does-not-exist.ttf:.*default font used' "$OUT/missing.logcat.txt" || code=1
  grep -q 'image t4-image-does-not-exist.png:.*no image' "$OUT/missing.logcat.txt" || code=1
  grep -q 'text drawn:.*phrase=Fallback é' "$OUT/missing.logcat.txt" || code=1
  grep -q 'FATAL EXCEPTION' "$OUT/missing.logcat.txt" && code=1
  measured="$(grep 'MediaPlayer.Overlay' "$OUT/missing.logcat.txt" | tail -6 | tr '\n' ';')"
  result "$code" missing-file-fallbacks "$measured"
  S tail -n 15 "$R/logs/overlay.log" > "$OUT/overlay-journal.txt"
  grep -q 't4-file-does-not-exist.txt' "$OUT/overlay-journal.txt"
  result "$?" persistent-overlay-journal "lines=$(wc -l < "$OUT/overlay-journal.txt" | tr -d ' ') path=$R/logs/overlay.log"
}
case_idle() {
  bc --es text 'Static native text' --es textFont builtin:bold --ef textSize 5 --ez imageEnabled false
  sleep 1; clearlog
  bc --es cmd overlay-status
  sleep 6
  bc --es cmd overlay-status
  save_log idle
  local measured code
  measured="$(python3 - "$OUT/idle.logcat.txt" <<'PY'
from pathlib import Path
import re, sys
draws=list(map(int,re.findall(r'overlay status: textDraws=(\d+)',Path(sys.argv[1]).read_text())))
print('onDraw counts='+repr(draws)+' over 6 s with background running')
sys.exit(0 if len(draws)==2 and draws[0]==draws[1] else 1)
PY
)"; code=$?
  result "$code" static-text-not-invalidated "$measured"
}
case_hardware() {
  bc --es text 'Hardware composition' --es image t4-overlay-alpha.png --ef imageScale 25 --ef imageOpacity 1
  sleep 1
  S dumpsys SurfaceFlinger > "$OUT/hardware-shader.txt"
  metric hardware-shader hardware "$OUT/hardware-shader.txt"
}

CASES=("$@"); (( ${#CASES[@]} )) || CASES=(native fps phrases image anchors latency missing idle hardware)
for c in "${CASES[@]}"; do
  case "$c" in native|fps|phrases|image|anchors|latency|missing|idle|hardware) ;; *) result 1 arguments "unknown case=$c"; exit 2 ;; esac
done
prepare || { result 1 preparation "see $OUT/report.txt; remaining cases cannot run"; exit 1; }
for c in "${CASES[@]}"; do "case_$c"; done
exit 0
