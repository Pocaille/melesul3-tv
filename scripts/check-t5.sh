#!/usr/bin/env bash
# T5: HTTP API on HK1 Max. Foreground only; every child is waited for. No reboot/HOME/system change.
# Usage: scripts/check-t5.sh [routes uploads latency transfer wifi actions session]
# Default upload: 50 MiB. BIG=1: 500 MiB. T5_VIDEO overrides the local test-1080p30.mp4 / loop.mp4 seed.
# Backups/JSON/evidence: logs/check-t5/run-*/. Captures: hwtest/captures/t5/<run>/.
# No secrets are printed. The run directory and curl session file are private to the checking account.
# Large OWN test artifacts are retained losslessly in <=8 MiB trash parts after checksum verification.
set -uo pipefail
cd "$(dirname "$0")/.."
# Prefer the measured 1080p30 local fixture without overriding an explicit caller choice.
if [[ -z "${T5_VIDEO:-}" ]]; then
  if [[ -f media/videos/test-1080p30.mp4 ]]; then T5_VIDEO=media/videos/test-1080p30.mp4
  elif [[ -f media/videos/loop.mp4 ]]; then T5_VIDEO=media/videos/loop.mp4; fi
fi
source scripts/lib-adb.sh
R=/sdcard/MediaPlayer
RUN="$(date +%Y%m%d-%H%M%S)-$$"
OUT="logs/check-t5/run-$RUN"
CAP="hwtest/captures/t5/$RUN"
BASE="http://$BOX:8080"
PREFIX="t5-$RUN"
APK=app/build/outputs/apk/debug/app-debug.apk
ARCHIVE="$R/_to_delete/check-t5-$RUN"
PASS=0 FAIL=0 RESTORE=0 WIFI_ID= UPLOADED=0
FILES=(settings.json settings.bak settings.json.tmp settings.bak.tmp perf.json perf.json.tmp)
mkdir -p "$OUT/backup" "$CAP"
chmod 700 "$OUT"
S() { A shell "$@" </dev/null; }
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$OUT/report.txt"; }
result() {
  local code=$1 name=$2 evidence=$3
  evidence="${evidence//$'\r'/}"
  evidence="${evidence//$'\n'/; }"
  if (( code == 0 )); then PASS=$((PASS+1)); log "PASS $name: $evidence"
  else FAIL=$((FAIL+1)); log "FAIL $name: $evidence"; fi
}
metric() {
  local name=$1 measured code; shift
  measured="$(python3 scripts/check-t5-metrics.py "$@" 2>&1)"; code=$?
  result "$code" "$name" "$measured"
}
json_value() { python3 - "$1" "$2" <<'PY'
import json,sys
v=json.load(open(sys.argv[1]))
for k in sys.argv[2].split('.'):
    v=v[int(k)] if isinstance(v,list) else v[k]
print(v if not isinstance(v,(dict,list)) else json.dumps(v))
PY
}
json_check() {
  local name=$1 file=$2 predicate=$3 evidence=$4 measured code
  measured="$(python3 - "$file" "$predicate" "$evidence" <<'PY'
import json,sys
try:
 d=json.load(open(sys.argv[1])); scope={'d':d}
 passed=bool(eval(sys.argv[2],scope)); evidence=eval(sys.argv[3],scope)
 print(json.dumps(evidence,ensure_ascii=False,sort_keys=True))
 sys.exit(0 if passed else 1)
except Exception as exc:
 print('Evidence unavailable: '+str(exc).replace('\n',' '));sys.exit(1)
PY
)"; code=$?; result "$code" "$name" "$measured"
}
# Extra curl args are supplied as an array by the caller; never eval a request or credentials.
request() {
  local expected=$1 method=$2 path=$3 label=$4 code measured; shift 4
  measured="$(curl --silent --show-error --connect-timeout 3 --max-time 20 --config "$OUT/auth.curl" \
    -X "$method" -D "$OUT/$label.headers" -o "$OUT/$label.json" -w '%{http_code}' "$@" "$BASE$path" 2> "$OUT/$label.stderr.txt")"; code=$?
  [[ "$measured" == "$expected" && "$code" == 0 ]]; code=$?
  result "$code" "$label" "HTTP=$measured expected=$expected method=$method path=$path"
  return "$code"
}
patch() { request 200 PATCH /api/settings "$1" -H 'Content-Type: application/json' --data-binary "$2"; }
action() { request 202 POST /api/action "$1" -H 'Content-Type: application/json' --data-binary "{\"action\":\"$1\"${2:-}}"; }
wait_ready() {
  local n
  for n in $(seq 1 40); do
    if curl --silent --show-error --fail --connect-timeout 1 --max-time 2 --config "$OUT/auth.curl" "$BASE/api/state" > "$OUT/ready.json" 2> "$OUT/ready.stderr.txt"; then
      if python3 - "$OUT/ready.json" <<'PY'
import json,sys
s=json.load(open(sys.argv[1]))['state'];sys.exit(0 if s.get('ready') and not s.get('transitioning') and not s.get('benching') else 1)
PY
      then return 0; fi
    fi
    sleep .25
  done
  return 1
}
wait_background() {
  local expected=$1 n
  for n in $(seq 1 40); do
    curl --silent --show-error --fail --max-time 2 --config "$OUT/auth.curl" "$BASE/api/state" > "$OUT/background.json" 2>/dev/null || true
    if python3 - "$OUT/background.json" "$expected" <<'PY'
import json,sys
try:
 s=json.load(open(sys.argv[1]))['state'];sys.exit(0 if s.get('background')==sys.argv[2] and not s.get('transitioning') else 1)
except Exception:sys.exit(1)
PY
    then return 0; fi
    sleep .25
  done
  return 1
}
backup() {
  local f
  for f in "${FILES[@]}"; do
    if S test -f "$R/$f"; then
      A pull "$R/$f" "$OUT/backup/$f" </dev/null > "$OUT/backup-pull.txt" 2>&1 || return 1
      echo "$f" >> "$OUT/present.txt"
    else echo "$f" >> "$OUT/absent.txt"; fi
  done
}
# Re-encode only this run's large trash fixture as exact byte parts, preserving every byte on the box.
# The original becomes an empty marker only AFTER the concatenated parts have the original SHA-256.
# No deletion command is used; user media and all pre-existing trash are untouched.
retain_large_parts() {
  local path=$1
  [[ "$path" == _to_delete/*"$PREFIX"* && "$path" != *..* && "$path" != *"'"* ]] || return 1
  S "f='$R/$path'; size=\$(wc -c < \"\$f\"); if [ \"\$size\" -le 10485760 ]; then exit 0; fi; \
    original=\$(sha256sum \"\$f\" | cut -d ' ' -f 1); skip=0; index=0; \
    while [ \$((skip * 1048576)) -lt \"\$size\" ]; do \
      part=\$(printf '%04d' \"\$index\"); dd if=\"\$f\" of=\"\$f.part-\$part\" bs=1048576 skip=\"\$skip\" count=8 2>/dev/null || exit 1; \
      skip=\$((skip + 8)); index=\$((index + 1)); done; \
    copied=\$(cat \"\$f\".part-* | sha256sum | cut -d ' ' -f 1); \
    [ \"\$original\" = \"\$copied\" ] || exit 1; \
    printf '%s %s bytes=%s parts=%s\n' \"\$original\" \"\$f\" \"\$size\" \"\$index\" > \"\$f.parts.sha256\" || exit 1; \
    : > \"\$f\"" > "$OUT/large-parts.txt" 2>&1
}
restore() {
  (( RESTORE == 1 )) || return 0
  RESTORE=0
  local code=0 f kind name status path size measured
  # Reuse the persisted session; never log in again during cleanup (rate limiting may be under test).
  if [[ -f "$OUT/auth.curl" ]]; then wait_ready || true; fi
  if [[ -n "$WIFI_ID" ]]; then
    request 200 DELETE /api/wifi cleanup-wifi -H 'Content-Type: application/json' --data-binary "{\"networkId\":$WIFI_ID}" || code=1
  fi
  if [[ -f "$OUT/owned.txt" ]]; then
    while IFS=' ' read -r kind name; do
      status="$(curl --silent --show-error --connect-timeout 2 --max-time 15 --config "$OUT/auth.curl" -X DELETE "$BASE/api/files/$kind/$name" -o "$OUT/cleanup-file.json" -w '%{http_code}' 2>/dev/null)"
      if [[ "$status" == 200 ]]; then
        path="$(json_value "$OUT/cleanup-file.json" path)" || code=1
        if [[ "$kind" == videos ]]; then retain_large_parts "$path" || code=1; fi
      elif [[ "$status" != 404 ]]; then code=1; fi
    done < "$OUT/owned.txt"
  fi
  # A failed interrupted upload is also retained as parts if it exceeded 10 MiB.
  S "find '$R/_to_delete/incomplete' -type f -name '*$PREFIX*' -size +10485760c 2>/dev/null" > "$OUT/partial-paths.txt" || true
  while IFS= read -r path; do
    [[ -n "$path" ]] && retain_large_parts "${path#"$R/"}" || code=1
  done < "$OUT/partial-paths.txt"
  S am force-stop "$PKG" || code=1
  S mkdir -p "$ARCHIVE" || code=1
  for f in "${FILES[@]}"; do
    if [[ -f "$OUT/backup/$f" ]]; then A push "$OUT/backup/$f" "$R/$f" </dev/null > "$OUT/restore-push.txt" 2>&1 || code=1
    elif grep -Fxq "$f" "$OUT/absent.txt"; then
      if S test -f "$R/$f"; then S mv "$R/$f" "$ARCHIVE/$f" || code=1; fi
    fi
  done
  S am start -n "$ACT" > "$OUT/restore-start.txt" || code=1
  sleep 4
  measured="$("$ADB" connect "$SER" </dev/null 2>&1)"
  [[ "$(A get-state </dev/null 2>/dev/null)" == device ]] || code=1
  S dumpsys window windows > "$OUT/final-window.txt"
  grep -q "$PKG.MainActivity" "$OUT/final-window.txt" || code=1
  result "$code" restore "adb=$measured backup=$OUT/backup archive=$ARCHIVE player=$PKG"
  check_no_large_files
}
check_no_large_files() {
  # Toybox find on the box rejects "-size +Nc" ("find: not integer", exit 1): list exact byte sizes
  # with stat and compare on the Mac against the same 10 MiB limit (10485760 bytes).
  S "find '$R' -type f -name '*$PREFIX*' -exec stat -c '%s %n' {} +" > "$OUT/owned-sizes.txt"
  local scan=$? remaining code=1
  # Some adb/firmware combinations leave CR/blank lines even when find returns no paths.
  # Count actual paths (including an unterminated last line), not output bytes or newline characters.
  remaining="$(python3 - "$OUT/owned-sizes.txt" "$OUT/residual-large.txt" <<'PY'
from pathlib import Path
import sys
large = []
for line in Path(sys.argv[1]).read_text().splitlines():
    line = line.strip()
    if not line:
        continue
    size, _, name = line.partition(' ')
    if not size.isdigit() or not name:
        raise SystemExit('unparsed stat line: ' + line)
    if int(size) > 10485760:
        large.append(name)
Path(sys.argv[2]).write_text(''.join(n + '\n' for n in large))
print(len(large))
PY
)" || { result 1 no-large-test-files 'Could not count residual paths'; return 1; }
  if (( scan == 0 && remaining == 0 )); then code=0; fi
  result "$code" no-large-test-files "owned files >10 MiB=$remaining scanExit=$scan"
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
  command -v curl >/dev/null && command -v python3 >/dev/null || { result 1 tools 'curl and python3 are required'; return 1; }
  box_connect || { result 1 connect "device=$SER unreachable"; return 1; }
  [[ -f "$APK" ]] || { result 1 apk "missing=$APK; run scripts/build.sh app"; return 1; }
  backup || { result 1 backup "incomplete=$OUT/backup; no box files changed"; return 1; }
  RESTORE=1
  measured="$(A install -r -g "$APK" </dev/null 2>&1)"; code=$?; result "$code" install "$measured"
  box_aot
  (( code == 0 )) || return 1
  S am force-stop "$PKG"
  S am start -n "$ACT" > "$OUT/start.txt" || return 1
  # Use the original validated menu code, including a previously customized one. Never print it.
  python3 - "$OUT" <<'PY'
import json,re,sys,os
from pathlib import Path
out=Path(sys.argv[1]);pin='0000'
for name in ('settings.json','settings.bak'):
 try:
  d=json.loads((out/'backup'/name).read_text())
  if not isinstance(d,dict):continue
  value=d.get('menuCode','0000');pin=value if isinstance(value,str) and re.fullmatch('[0-9]{4}',value) else '0000';break
 except Exception:pass
(out/'login-request.json').write_text(json.dumps({'pin':pin}));os.chmod(out/'login-request.json',0o600)
PY
  local n http=000
  for n in $(seq 1 30); do
    http="$(curl --silent --show-error --connect-timeout 1 --max-time 2 -H 'Content-Type: application/json' --data-binary "@$OUT/login-request.json" "$BASE/api/login" -o "$OUT/login.json" -w '%{http_code}' 2>/dev/null)"
    [[ "$http" == 200 ]] && break
    sleep .5
  done
  [[ "$http" == 200 ]]; result "$?" login "HTTP=$http; PIN read from saved settings; credentials not printed"
  [[ "$http" == 200 ]] || return 1
  python3 - "$OUT" <<'PY'
import json,sys,os
from pathlib import Path
out=Path(sys.argv[1]);token=json.loads((out/'login.json').read_text())['token']
assert len(token)==64 and all(c in '0123456789abcdef' for c in token)
(out/'auth.curl').write_text('header = "Authorization: Bearer '+token+'"\n')
os.chmod(out/'auth.curl',0o600);os.chmod(out/'login.json',0o600)
# A tiny fixture PNG is data, not generated artwork. Font bytes only exercise upload/download storage.
import base64
(out/'pixel.png').write_bytes(base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX2sAAAAASUVORK5CYII='))
(out/'text.txt').write_text('Été à Montréal\nMELESUL3.TV T5\n')
(out/'solid.frag').write_text('void mainImage(out vec4 o,in vec2 p){o=vec4(0.125,0.25,0.375,1.0);}\n')
(out/'broken.frag').write_text('void mainImage(out vec4 o,in vec2 p){o=vec4(unknownT5Variable);}\n')
(out/'sheet.json').write_text('{"title":"T5 solid fixture","maxStep":"320x180"}')
(out/'font.ttf').write_bytes(b'T5 storage fixture; not a display font')
PY
  patch baseline '{"background":{"mode":"shader","shader":{"file":"pixel-tunnel.frag"},"playlist":{"fadeMs":0}},"render":{"adaptive":false,"maxStep":"320x180"},"text":{"enabled":false},"image":{"enabled":false},"debug":{"showStats":false}}' || return 1
  wait_background pixel-tunnel.frag; code=$?; result "$code" ready 'shader=pixel-tunnel.frag step=320x180 adaptive=false fadeMs=0'
  return "$code"
}

case_routes() {
  local path http
  for path in state settings library upload/texts files/texts/no.txt action stats screenshot logs wifi; do
    http="$(curl --silent --show-error --connect-timeout 2 --max-time 5 "$BASE/api/$path" -o "$OUT/unauthorized.json" -w '%{http_code}' 2>/dev/null)"
    [[ "$http" == 401 ]]; result "$?" "unauthorized-$path" "HTTP=$http expected=401"
  done
  http="$(curl --silent --show-error --max-time 5 -H 'Content-Type: application/json' --data '{"pin":"not-the-code"}' "$BASE/api/login" -o "$OUT/wrong-pin.json" -w '%{http_code}' 2>/dev/null)"
  [[ "$http" == 401 ]]; result "$?" wrong-code "HTTP=$http expected=401"
  request 200 GET /api/state state
  json_check state-shape "$OUT/state.json" "all(k in d for k in ('settings','library','state')) and all(k in d['state'] for k in ('background','fps','step','class','ip','wifi','safeMode','version'))" "d['state']"
  request 200 GET /api/library library
  json_check library-kinds "$OUT/library.json" "set(d)=={'shaders','images','videos','texts','fonts'}" "{k:len(v) for k,v in d.items()}"
  request 200 GET /api/stats stats
  request 200 GET '/api/logs?tail=200' logs
  json_check log-tail "$OUT/logs.json" "d['tail']==200 and all(len(x['lines'])<=200 for x in d['logs'])" "{x['source']:len(x['lines']) for x in d['logs']}"
  request 405 POST /api/state method-refused -H 'Content-Type: application/json' --data '{}'
  request 404 GET /api/not-a-route missing-route
  request 403 DELETE /api/files/shaders/default.frag builtin-delete
  request 200 GET /api/files/shaders/default.frag builtin-download
  request 200 GET / root
  request 200 GET /app.js static-js
  request 200 GET /app.css static-css
  patch partial '{"text":{"sizePct":17,"fixed":"Keep this text"},"output":{"safeMarginPct":{"x":9}}}'
  patch invalid-leaf '{"text":{"sizePct":"wrong","enabled":true,"fixed":"Été T5"},"output":{"safeMarginPct":{"y":7}}}'
  json_check partial-merge "$OUT/invalid-leaf.json" "d['settings']['text']['sizePct']==17 and d['settings']['text']['fixed']=='Été T5' and d['settings']['text']['enabled'] and d['settings']['output']['safeMarginPct']=={'x':9,'y':7} and len(d['problems'])>0" "{'sizePct':d['settings']['text']['sizePct'],'fixed':d['settings']['text']['fixed'],'margins':d['settings']['output']['safeMarginPct'],'problems':d['problems']}"
}
upload() {
  local kind=$1 source=$2 name=$3
  # Register ownership before sending: cleanup also handles a publish followed by response loss.
  echo "$kind $name" >> "$OUT/owned.txt"
  request 201 POST "/api/upload/$kind" "upload-$kind-$name" -F "file=@$source;filename=$name"
}
case_uploads() {
  local kind source name
  upload shaders "$OUT/solid.frag" "$PREFIX-solid.frag"
  upload shaders "$OUT/sheet.json" "$PREFIX-solid.json"
  upload shaders "$OUT/broken.frag" "$PREFIX-broken.frag"
  upload texts "$OUT/text.txt" "$PREFIX-text.txt"
  upload images "$OUT/pixel.png" "$PREFIX-image.png"
  upload fonts "$OUT/font.ttf" "$PREFIX-font.ttf"
  request 415 POST /api/upload/texts extension-refused -F "file=@$OUT/text.txt;filename=$PREFIX-bad.exe"
  request 400 POST /api/upload/texts traversal-refused -F "file=@$OUT/text.txt;filename=../$PREFIX-bad.txt"
  request 409 POST /api/upload/texts overwrite-refused -F "file=@$OUT/text.txt;filename=$PREFIX-text.txt"
  request 200 GET "/api/files/texts/$PREFIX-text.txt" text-download
  cmp -s "$OUT/text.txt" "$OUT/text-download.json"; result "$?" download-bytes "sourceBytes=$(wc -c < "$OUT/text.txt" | tr -d ' ') downloadedBytes=$(wc -c < "$OUT/text-download.json" | tr -d ' ')"
  patch broken-select "{\"background\":{\"mode\":\"shader\",\"shader\":{\"file\":\"$PREFIX-broken.frag\"}}}"
  sleep 1
  request 200 GET /api/library broken-library
  json_check broken-shader-error "$OUT/broken-library.json" "any(x['name']=='$PREFIX-broken.frag' and x.get('error') for x in d['shaders'])" "[{k:x.get(k) for k in ('name','error','class')} for x in d['shaders'] if x['name']=='$PREFIX-broken.frag']"
  request 200 DELETE "/api/files/texts/$PREFIX-text.txt" trash
  local path
  path="$(json_value "$OUT/trash.json" path)"
  S test -f "$R/$path"; result "$?" trash-retained "path=$R/$path"
  request 404 GET "/api/files/texts/$PREFIX-text.txt" trash-source-gone
  UPLOADED=1
}
case_latency() {
  (( UPLOADED == 1 )) || { upload shaders "$OUT/solid.frag" "$PREFIX-solid.frag"; upload shaders "$OUT/sheet.json" "$PREFIX-solid.json"; UPLOADED=1; }
  patch latency-before '{"background":{"mode":"shader","shader":{"file":"pixel-tunnel.frag"},"playlist":{"fadeMs":0}},"text":{"enabled":false},"image":{"enabled":false}}'
  wait_background pixel-tunnel.frag || return 1
  A logcat -c </dev/null
  local layer
  layer="$(S dumpsys SurfaceFlinger --list | tr -d '\r' | grep "$PKG" | grep MainActivity | grep -v SurfaceView | tail -1)"
  [[ -n "$layer" ]] && S dumpsys SurfaceFlinger --latency-clear "$layer" > "$OUT/latency-clear.txt"
  patch latency-change "{\"background\":{\"shader\":{\"file\":\"$PREFIX-solid.frag\"}},\"text\":{\"enabled\":true,\"source\":\"fixed\",\"fixed\":\"Été T5 — HTTP\",\"font\":\"builtin:mono\",\"anchor\":\"center\",\"sizePct\":6}}"
  # Start a real screen capture immediately after PATCH; the API fallback capture is checked separately.
  A exec-out screencap -p </dev/null > "$CAP/latency-screen.png"
  wait_background "$PREFIX-solid.frag"; result "$?" patched-shader-visible "expected background=$PREFIX-solid.frag"
  A logcat -d -v time </dev/null > "$OUT/latency.logcat.txt"
  S dumpsys SurfaceFlinger --latency "$layer" > "$OUT/latency-window.txt"
  metric settings-visible-under-500ms latency "$OUT/latency.logcat.txt" "$OUT/latency-window.txt"
  metric latency-capture-valid png "$CAP/latency-screen.png"
  request 200 GET /api/screenshot screenshot
  mv "$OUT/screenshot.json" "$CAP/api-screenshot.png"
  metric screenshot-valid png "$CAP/api-screenshot.png"
  grep -qi 'X-Capture-Mode: app-composite' "$OUT/screenshot.headers"; result "$?" capture-mode "$(tr -d '\r' < "$OUT/screenshot.headers" | grep -i '^X-')"
}
case_transfer() {
  local seed="$OUT/seed-source.mp4" video="$OUT/transfer.mp4" code measured size
  if [[ -n "${T5_VIDEO:-}" ]]; then seed="$T5_VIDEO"
  else A pull "$R/videos/loop.mp4" "$seed" </dev/null > "$OUT/seed-pull.txt" 2>&1 || { result 1 transfer-seed 'No existing loop.mp4; set T5_VIDEO=/path/to/existing.mp4'; return; }; fi
  command -v ffmpeg >/dev/null || { result 1 transfer-seed 'ffmpeg is required for a CPU-only stream-copy seed'; return; }
  ffmpeg -v error -nostdin -y -i "$seed" -map 0:v:0 -an -t 1 -c copy -movflags +faststart "$OUT/seed-faststart.mp4" > "$OUT/seed-ffmpeg.txt" 2>&1 || { result 1 transfer-seed "remux failed; see $OUT/seed-ffmpeg.txt"; return; }
  size=50; [[ "${BIG:-0}" == 1 ]] && size=500
  python3 - "$OUT/seed-faststart.mp4" "$video" "$size" <<'PY'
from pathlib import Path
import sys
source=Path(sys.argv[1]);left=int(sys.argv[3])*1024*1024
assert 0<source.stat().st_size<=left
with source.open('rb') as src,open(sys.argv[2],'wb') as out:
 while left:
  b=src.read(min(65536,left))
  if not b:src.seek(0);continue
  out.write(b);left-=len(b)
PY
  code=$?; result "$code" transfer-fixture "bytes=$(wc -c < "$video" | tr -d ' ') stream copy only, no Mac GPU"
  (( code == 0 )) || return
  patch transfer-baseline '{"background":{"mode":"shader","shader":{"file":"pixel-tunnel.frag"}},"text":{"enabled":false},"image":{"enabled":false}}'
  wait_background pixel-tunnel.frag || return
  # "dumpsys meminfo" walks the player's memory maps and costs it about 7 vsyncs (measured T8b): take it
  # first, then wait 3 s so the frame windows read during the upload no longer contain that probe.
  S dumpsys meminfo "$PKG" > "$OUT/memory-before.txt"
  S pidof "$PKG" > "$OUT/pid-before.txt"
  sleep 3
  echo "videos $PREFIX-video.mp4" >> "$OUT/owned.txt"
  measured="$(python3 scripts/check-t5-transfer.py --base "$BASE" --auth "$OUT/auth.curl" --out "$OUT" --video "$video" --name "$PREFIX-video.mp4" 2>&1)"; code=$?
  result "$code" upload-with-state-polling-and-60fps "$measured"
  S dumpsys meminfo "$PKG" > "$OUT/memory-after.txt"
  S pidof "$PKG" > "$OUT/pid-after.txt"
  cmp -s "$OUT/pid-before.txt" "$OUT/pid-after.txt"; result "$?" transfer-process-survived "before=$(cat "$OUT/pid-before.txt") after=$(cat "$OUT/pid-after.txt")"
  measured="$(python3 - "$OUT/memory-before.txt" "$OUT/memory-after.txt" <<'PY'
import re,sys,json
v=[]
for p in sys.argv[1:]:
 text=open(p).read();m=re.search(r'^\s*TOTAL\s+(\d+)',text,re.M) or re.search(r'TOTAL PSS:\s*(\d+)',text)
 if not m:raise ValueError('PSS not found')
 v.append(int(m.group(1)))
print(json.dumps({'pssBeforeKiB':v[0],'pssAfterKiB':v[1],'deltaKiB':v[1]-v[0]}))
# Recorded as a measurement, not an invented device-specific memory threshold.
PY
)"; code=$?; result "$code" transfer-memory "$measured"
  request 200 GET /api/library transfer-library
  json_check video-metadata "$OUT/transfer-library.json" "any(x['name']=='$PREFIX-video.mp4' and x['size']==$size*1024*1024 and all(x.get('video',{}).get(k) is not None for k in ('codec','width','height','fps')) for x in d['videos'])" "[x for x in d['videos'] if x['name']=='$PREFIX-video.mp4']"
}
case_wifi() {
  request 200 GET /api/wifi wifi-before || return
  local before ssid
  before="$(json_value "$OUT/wifi-before.json" current.networkId)" || return
  [[ "$before" =~ ^[0-9]+$ ]] || { result 1 wifi-current "No current Wi-Fi networkId: $before"; return; }
  ssid="MP-T5-$(date +%H%M%S)-$$"
  # Request body goes straight to curl's stdin, never a journal/settings file.
  printf '{"ssid":"%s","password":"T5-Only-Do-Not-Log","security":"WPA2","connect":false}' "$ssid" | \
    request 201 POST /api/wifi wifi-add -H 'Content-Type: application/json' --data-binary @- || return
  WIFI_ID="$(json_value "$OUT/wifi-add.json" networkId)" || return
  json_check wifi-saved-flags "$OUT/wifi-add.json" "d['saved'] is True and d['enabled'] is True and d['connectRequested'] is False" "{k:d[k] for k in ('networkId','saved','enabled','connectRequested')}"
  request 200 GET /api/wifi wifi-added
  json_check wifi-saved-without-password "$OUT/wifi-added.json" "any(x['networkId']==$WIFI_ID for x in d['saved']) and all('password' not in x and 'preSharedKey' not in x for x in d['saved']) and d['current']['networkId']==$before" "{'current':d['current'],'savedIds':[x['networkId'] for x in d['saved']],'scanStatus':d['scanStatus']}"
  request 200 DELETE /api/wifi wifi-forget -H 'Content-Type: application/json' --data-binary "{\"networkId\":$WIFI_ID}" || return
  WIFI_ID=
  request 200 GET /api/wifi wifi-after
  json_check wifi-current-intact "$OUT/wifi-after.json" "d['current']['networkId']==$before and all(x['ssid']!='$ssid' for x in d['saved'])" "d['current']"
  request 409 DELETE /api/wifi wifi-current-protected -H 'Content-Type: application/json' --data-binary "{\"networkId\":$before}"
  request 200 GET '/api/logs?tail=2000' wifi-secret-logs
  ! grep -q 'T5-Only-Do-Not-Log' "$OUT/wifi-secret-logs.json"; result "$?" wifi-secret-not-logged 'test password absent from app journals'
}
case_actions() {
  patch playlist-actions '{"background":{"mode":"playlist","playlist":{"items":[{"file":"pixel-tunnel.frag"},{"file":"default.frag"}],"shuffle":false,"intervalSec":3600,"fadeMs":0}}}'
  wait_background pixel-tunnel.frag || true
  action next; wait_background default.frag; result "$?" next-visible 'expected background=default.frag'
  action previous; wait_background pixel-tunnel.frag; result "$?" previous-visible 'expected background=pixel-tunnel.frag'
  action reload; wait_background pixel-tunnel.frag; result "$?" reload-visible 'expected background=pixel-tunnel.frag'
  action identify
  sleep .5
  request 200 GET /api/state identify-state
  json_check identify-on "$OUT/identify-state.json" "d['state'].get('identifyVisible') is True" "{'identifyVisible':d['state'].get('identifyVisible'),'ip':d['state']['ip']}"
  request 200 GET /api/screenshot identify-screenshot
  mv "$OUT/identify-screenshot.json" "$CAP/identify.png"
  metric identify-png png "$CAP/identify.png"
  sleep 2
  request 200 GET /api/state identify-stays
  json_check identify-stays "$OUT/identify-stays.json" "d['state'].get('identifyVisible') is True" "{'identifyVisible':d['state'].get('identifyVisible')}"
  S input keyevent 23 >/dev/null; sleep .5   # stays until OK
  request 200 GET /api/state identify-ended
  json_check identify-off "$OUT/identify-ended.json" "d['state'].get('identifyVisible') is False" "{'identifyVisible':d['state'].get('identifyVisible')}"
  action bench ',"shaders":["pixel-tunnel.frag"]'
  sleep 1
  wait_ready; result "$?" bench-returned 'one shader bench completed, playback ready'
  request 200 GET '/api/logs?tail=200' bench-logs
  json_check bench-journal "$OUT/bench-logs.json" "any('bench done:' in line for log in d['logs'] for line in log['lines'])" "{'benchLines':[line for log in d['logs'] for line in log['lines'] if 'bench done:' in line]}"
}
case_session() {
  local name before after
  for name in restart safe-mode-off; do
    before="$(S pidof "$PKG" | tr -d '\r\n ')"
    action "$name" || continue
    sleep 2
    wait_ready; result "$?" "$name-session-survived" 'original bearer token accepted after app-only restart'
    after="$(S pidof "$PKG" | tr -d '\r\n ')"
    [[ -n "$before" && -n "$after" && "$before" != "$after" ]]; result "$?" "$name-process-changed" "before=$before after=$after"
    request 200 GET /api/state "$name-state"
    json_check "$name-normal-mode" "$OUT/$name-state.json" "d['state']['safeMode'] is False" "{'safeMode':d['state']['safeMode'],'version':d['state']['version']}"
  done
}
CASES=("$@"); (( ${#CASES[@]} )) || CASES=(routes uploads latency transfer wifi actions session)
for c in "${CASES[@]}"; do
  case "$c" in routes|uploads|latency|transfer|wifi|actions|session) ;; *) result 1 arguments "unknown case=$c"; exit 2 ;; esac
done
prepare || { result 1 preparation "cannot continue; see $OUT/report.txt"; exit 1; }
for c in "${CASES[@]}"; do "case_$c"; done
exit 0
