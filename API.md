# MELESUL3.TV local HTTP API — T5 / APK 0.6-t5

This is the contract for the T6 panel. The app listens on **HTTP port 8080**, on all local interfaces,
for the lifetime of its process. It starts without the activity and retries a failed listener every
second. Android may kill the whole app process; its existing crash guard handles process crashes.
No API endpoint installs an APK, changes the launcher, reboots Android, or controls another app.

The examples use:

```sh
BASE=http://192.168.1.50:8080
TOKEN=$(curl -fsS "$BASE/api/login" -H 'Content-Type: application/json' \
  --data '{"pin":"0000"}' | python3 -c 'import json,sys;print(json.load(sys.stdin)["token"])')
# Do not echo TOKEN or credentials into logs. These examples use a shell variable for readability.
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/state"
```

All `/api/*` endpoints except `/api/login` require authentication, including unknown routes and
file downloads. Supply `Authorization: Bearer <token>`, `X-Auth-Token: <token>`, or the `mp_token`
cookie. There is no query-string token. JSON responses are UTF-8. JSON request bodies must be objects
with `Content-Type: application/json`; use `Content-Length` (curl supplies it). Chunked **requests**
are unsupported (501); multipart uploads also require Content-Length. Every response has a known
Content-Length and closes the connection. Request bodies have a five-minute deadline and a 15-second
read-idle timeout. JSON bodies are limited to 256 KiB. The server has four low-priority workers and
a bounded queue; overload can close a connection before an HTTP status is sent. Clients should limit
polling concurrency and retry idempotent reads with a delay.

An `Origin` header on a mutation must match the request's HTTP Host authority. No cross-origin CORS
access is granted. All responses use `Cache-Control: no-store` and `X-Content-Type-Options: nosniff`.

## Errors

Error responses have **exactly this JSON shape** (the message varies):

```json
{"error":"Authentication required"}
```

| Status | Meaning |
|---|---|
| 400 | Invalid JSON/object/parameter, unsafe name/path, malformed or incomplete multipart |
| 401 | Missing/invalid session or incorrect code; session-required responses include `WWW-Authenticate: Bearer` |
| 403 | Protected APK asset, cross-origin mutation, path escape, or missing Wi-Fi permission |
| 404 | Unknown route/kind/file/network/static asset |
| 405 | Wrong HTTP method; `Allow` lists supported methods |
| 408 | Read-idle timeout |
| 409 | Existing upload target, another file operation/capture/bench/restart in progress, already saved Wi-Fi, or attempt to forget the current Wi-Fi |
| 411 | POST/PATCH without Content-Length |
| 413 | JSON/body/type size limit exceeded |
| 415 | Wrong request media type or forbidden file extension |
| 417 | Unsupported Expect header |
| 429 | Login backoff; `Retry-After` is a whole number of seconds |
| 431 | Request headers exceed 16 KiB |
| 500 | Unexpected backend/storage failure, without exception details or credentials |
| 501 | Transfer-Encoding/chunked request unsupported |
| 503 | Player/capture/Android Wi-Fi service unavailable |
| 507 | Insufficient storage, unavailable destination, failed rename or session persistence |

No route accepts a filesystem path. Path segments must be URL encoded, for example
`/api/files/texts/Party%20phrases.txt`. Responses described below show representative values;
nulls are meaningful and must be handled by the panel. Clients must not infer support or success
from a nonempty response body without checking its HTTP status.

## POST /api/login

```sh
curl -i "$BASE/api/login" -H 'Content-Type: application/json' --data '{"pin":"0000"}'
```

The code is the **current `settings.menuCode`**, initially `0000`. A number is not a code string.
Success **200**:

```json
{"token":"<64 lowercase hexadecimal characters>","tokenType":"Bearer"}
```

The same token is set as:

```text
Set-Cookie: mp_token=<token>; Path=/; HttpOnly; SameSite=Strict; Max-Age=31536000
```

A same-origin browser can use `fetch(..., {credentials:'same-origin'})`; JavaScript need not read or
store the token. Tokens survive process/activity restarts in the app's private `http-tokens.txt`.
At most 64 sessions are retained; a successful login evicts the oldest when necessary. There is no
automatic server-side expiration/logout endpoint in T5. Changing the PIN does not revoke sessions.
Five incorrect attempts return 401 and start a one-second backoff. Further failed attempts after
the wait increase it to 2, 4, 8, 16, 32, then at most 60 seconds. During the wait even the correct
code returns 429. A successful login clears failures. This simple limiter is process-wide and
resets when the process restarts; it does not sleep or occupy a worker while waiting.

## GET /api/state

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/state"
```

Success **200**, with exactly three top-level keys:

```json
{
  "settings": {"schema":2,"menuCode":"0000","output":{},"background":{},"render":{},"text":{},"image":{},"debug":{}},
  "library": {"shaders":[],"images":[],"videos":[],"texts":[],"fonts":[]},
  "state": {
    "ready":true,"background":"pixel-tunnel.frag","mode":"shader",
    "transitioning":false,"benching":false,"fps":60.0,"step":"320x180","class":"light",
    "identifyVisible":false,"ip":"192.168.1.50","wifi":"Example Wi-Fi","safeMode":false,
    "version":"0.6-t5","versionCode":6,"httpPort":8080,
    "mdnsService":"melesul3._http._tcp.local."
  }
}
```

The empty settings objects above are abbreviated **only in this example**; the actual response always
contains all settings listed below. `library` has exactly the same shape as GET /api/library.
While a client talks to the server, and for 10 s after its last request, the app sends that client one
1-byte UDP datagram every 100 ms (discard port 9): it keeps the Wi-Fi chip of the box out of power save, so
a poll every 2 s answers in about 40 ms instead of 130 to 380 ms. Any request slower than 100 ms is logged as
`slow request: <method> <route family> queued / read / handled / written` (no file name, no query).
Player snapshots are published from memory every 250 ms; network details are cached for at most
about five seconds. Polling performs no file I/O, UI calls, GL calls, or scan. `background`, `fps`,
`step`, and `class` can be null before first frames; fps/step/class are null for a video background
(video frame statistics are outside T5). `step` may end in `@30`. `class` is `light`, `medium`, or
`heavy`; the library's class is specifically the matching content's perf.json result.
During startup/absent activity, `state` instead starts with `ready:false`; some player keys may be
absent. The network/version/safeMode/httpPort/mdnsService keys remain present. Check `ready` first.
`background` remains the last shown filename during a transition. `mode` is the selected settings
mode; fallback/safe mode may show the default shader instead. `safeMode` is the crash guard decision.

## PATCH /api/settings

```sh
curl -fsS -X PATCH -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  "$BASE/api/settings" --data '{"text":{"enabled":true,"source":"fixed","fixed":"Été à Montréal"}}'
curl -fsS -X PATCH -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  "$BASE/api/settings" --data '{"background":{"mode":"shader","shader":{"file":"plasma.frag"},"playlist":{"fadeMs":0}}}'
```

Success **200**:

```json
{"settings": {"schema":2,"menuCode":"0000","output":{},"background":{},"render":{},"text":{},"image":{},"debug":{}},"problems":[]}
```

Again, the actual `settings` is complete. Supplied object leaves merge recursively with the current
settings; absent siblings are preserved, arrays replace the whole array. Unknown fields are ignored.
An invalid field keeps its previous value independently; numbers are clamped and corrections are
listed in `problems` (strings). Null never deletes a setting. Malformed JSON rejects the whole request.
A syntactically valid patch returns 200 even when some fields were corrected. Use the returned values,
not the submitted ones, as the panel's source of truth. All changes use `SettingsStore.update`:
listeners apply immediately, then settings are saved atomically after 500 ms. This acknowledgement
does not wait for presentation. Shader fades, source loading and compilation affect visible latency;
set fadeMs to zero when testing the 500 ms shader/text switch requirement. Text changes do not restart
the background. In safe mode regular background/overlay changes are retained but the safe display
continues until safe-mode-off/restart.

Full default settings (also the exact settings field/type schema):

```json
{
  "schema":2,"menuCode":"0000",
  "output":{"profile":"auto","safeMarginPct":{"x":5,"y":5}},
  "background":{
    "mode":"shader","shader":{"file":"default.frag"},"video":{"file":"loop.mp4","volume":0.8},
    "playlist":{"items":[],"intervalSec":60,"shuffle":false,"fadeMs":600},
    "manualFadeMs":150
  },
  "render":{"adaptive":true,"maxStep":"960x540","minStep":"320x180","filter":"auto"},
  "text":{
    "enabled":false,"source":"fixed","fixed":"MELESUL3.TV","listFiles":["phrases.txt"],
    "intervalSec":8,"shuffle":true,"font":"builtin:pixel","sizePct":8,"color":"#FFFFFF",
    "opacity":1,"anchor":"bottom-center","offsetPct":{"x":0,"y":0},"outline":true
  },
  "image":{"enabled":false,"file":"logo.png","scalePct":30,"opacity":1,"anchor":"center","offsetPct":{"x":0,"y":0}},
  "debug":{"showStats":false}
}
```

| Field | Validation |
|---|---|
| schema | Always 2; a submitted value is ignored |
| menuCode | Four digits, string |
| output.profile | auto / hdmi / crt-ntsc / crt-pal (output switching itself is a later task) |
| output.safeMarginPct.x/y | 0–20, percent of output |
| background.mode | shader / video / playlist |
| background.shader.file, background.video.file, image.file | Plain filename, at most 128 characters; missing media falls back in the relevant player module |
| background.video.volume, text.opacity, image.opacity | 0–1 |
| background.playlist.items | At most 200 objects: `{"file":"name.frag"}` or `{"file":"clip.mp4"}`; `{"scene":"id"}` is representable but scenes are not implemented and are skipped |
| background.playlist.intervalSec, shuffle, fadeMs | Integer 5–86400, boolean, integer 0–5000 |
| background.manualFadeMs | Integer 0–5000 (default 150): fade each way for a look/video chosen by menu, panel or API (`settings`, `next`, `previous`); playlist timer and loops keep `playlist.fadeMs`, which also caps it (0 = no fade); missing or wrong → 150 |
| render.adaptive | Boolean |
| render.maxStep/minStep | 960x540 / 640x360 / 480x270 / 320x180; floor cannot exceed ceiling |
| render.filter | auto / nearest / linear; path A retains the HDMI hardware scaler's filter |
| text.enabled, text.shuffle, text.outline, image.enabled, debug.showStats | Booleans |
| text.source, fixed | fixed / list; UTF-8 string at most 500 characters |
| text.listFiles | At most 50 plain filenames |
| text.intervalSec, sizePct | Integer 1–3600; number 1–50 percent of output height |
| text.font | builtin:pixel / builtin:mono / builtin:bold / builtin:default / builtin:serif, or a .ttf/.otf filename; system aliases, not bundled pixel font artwork |
| text.color | #RRGGBB or #AARRGGBB |
| text.anchor, image.anchor | top-left / top-center / top-right / center-left / center / center-right / bottom-left / bottom-center / bottom-right |
| text.offsetPct.x/y, image.offsetPct.x/y | -50–50 percent of full output; placement stays inside safe margins |
| image.scalePct | 1–100, after aspect-ratio fitting into the safe rectangle |

## GET /api/library

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/library"
```

Success **200**: a JSON object with five arrays, **shaders, images, videos, texts, fonts**.
Real files share these exact base fields:

```json
{"name":"logo.png","title":"logo","origin":"user","size":12345,"deletable":true,"downloadable":true}
```

`origin` is `user` or `builtin`. `size` is bytes. A box file shadows an APK asset with the same name;
deleting that user file reveals the APK asset. Shaders includes `.frag` and `.json` files. A `.frag`
row adds `maxStep`, `filter`, `loopSeconds`, `class`, `error`, for example:

```json
{"name":"default.frag","title":"Default","origin":"builtin","size":1579,"deletable":false,"downloadable":true,"maxStep":"960x540","filter":"linear","loopSeconds":60,"class":"light","error":null}
```

The title/loop/filter/cap come from the optional same-basename `.json` shader sheet. `class` is null
until perf.json has a measurement for this exact source signature. `error` is the latest compile error
seen in this app process, or null. Null does **not** assert that an unselected shader has compiled.
Upload/delete clears a prior compile error for that name. An uploaded `.frag` is compiled on the next
selection/passage by the existing GL player; failures show its test pattern (or skip a playlist item)
and are returned here and journaled. Uploading does not bench it or interrupt the current shader.
`.json` shader-sheet rows have the base fields plus `class:null,error:null`, without render metadata.

A video row adds:

```json
{"video":{"codec":"video/avc","width":1920,"height":1080,"fps":30.0,"warning":null}}
```

Codec is the Android MIME type. Unavailable fields are null. Frame rate comes from container metadata
or up to 120 sample timestamps (no decoding). Unreadable metadata returns a warning, not a rejected
upload. H.264 at up to 1920×1080 and 30 fps is measured safe on this box. Above 30 through 60 fps a
warning notes rare drops. Other codecs, unknown dimensions/rate, >1080p or >60 fps are unverified.

System font aliases have `name:"builtin:mono"` etc., `title:"System mono"`, `origin:"builtin"`,
`size:null`, `deletable:false`, `downloadable:false`. Never construct a download link for these aliases.
Inventory is cached. Upload/delete/reload refresh it; edits made outside the app require **reload**.
Compile errors and perf classes are joined from memory without rescanning files on every GET.

## POST /api/upload/{kind}

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/upload/videos" -F 'file=@/path/to/clip.mp4'
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/upload/shaders" -F 'file=@/path/to/look.frag'
```

Exactly **one** `multipart/form-data` field, named **file**, with a filename. No additional fields or
files. Browser FormData must send a real File/Blob with a filename; do not set its Content-Type header
by hand. curl/browser must send a known Content-Length. `Expect: 100-continue` is supported after auth.

| kind | Extensions | Maximum actual file bytes |
|---|---|---:|
| shaders | .frag .json | 65,536 |
| images | .png | 33,554,432 |
| videos | .mp4 .mkv .mov .webm | 2,147,483,648 |
| texts | .txt | 1,048,576 |
| fonts | .ttf .otf | 16,777,216 |

Names use the basename only, replace non-ASCII/forbidden characters with `_`, normalize the extension
to lowercase, and prefix `file-` if needed so the first character is alphanumeric. `..`, control
characters and names longer than 128 characters are rejected. The returned name is authoritative.
No path traversal or symlink escape is allowed. Extensions are checked by type; MIME headers are
not trusted. T5 does not pre-decode every PNG/font or validate every container payload. Existing
files return 409 and are never overwritten. To replace one, DELETE it into trash, then upload anew.

The upload streams into a temporary file in its final folder, keeps only bounded buffers in RAM,
checks size/free space before and during writing, syncs and renames once. A 64 MiB free-space reserve
is required, in addition to the declared request length (multipart overhead included). At most one
upload/delete runs at a time; a concurrent file mutation returns 409. Unfinished/rejected temporary
files are retained under `_to_delete/incomplete/`, never published as library files.

Depuis T5b, les fils HTTP, y compris celui qui reçoit le fichier, utilisent explicitement la priorité
Android d'arrière-plan. Un tampon disque réutilisé de **64 Kio** regroupe les lectures courtes ; il est
vidé avant l'unique synchronisation finale du fichier. `/api/state` et `/api/stats` lisent des
instantanés en mémoire ; l'inventaire joint aussi le cache de performances sans prendre le verrou du
rendu. Aucun plafond de débit serveur n'est imposé à ce stade. Le contrôle T5 conserve zéro vsync perdu
pendant l'envoi et le polling ; le retour à ce résultat doit être confirmé sur la HK1 Max.

Success **201**:

```json
{"file":{"name":"clip.mp4","title":"clip","origin":"user","size":52428800,"deletable":true,"downloadable":true,"video":{"codec":"video/avc","width":1920,"height":1080,"fps":30.0,"warning":null}},"size":52428800}
```

`file` is the complete corresponding library row. When uploading a shader sheet separately, upload
the `.frag` and its matching `.json`, then use returned names in settings. A completed upload refreshes
the catalog but does not automatically reload media already displayed under that filename; request reload.

## GET /api/files/{kind}/{name}

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/files/images/logo.png" -o logo.png
```

Success **200**, raw bytes with Content-Length and the relevant Content-Type: image/png, video/mp4,
video/x-matroska, video/quicktime, video/webm, text/plain; charset=utf-8, application/json; charset=utf-8,
font/ttf, or font/otf. APK files are readable too. Files stream from disk/assets; large videos are
never collected into a byte array. Range requests are not implemented (a full 200 body is returned).
Treat this as a download/preview endpoint rather than a seekable remote video server.

## DELETE /api/files/{kind}/{name}

```sh
curl -fsS -X DELETE -H "Authorization: Bearer $TOKEN" "$BASE/api/files/texts/phrases.txt"
```

Success **200**:

```json
{"moved":true,"path":"_to_delete/texts/<uuid>-phrases.txt"}
```

The path is relative to `/sdcard/MediaPlayer/` and is a diagnostic, **not another public download URL**.
The operation is a rename; bytes remain in trash. APK-only files return 403. No purge endpoint exists.
A deleted currently playing file can remain in use until reload or the next switch; settings are not
rewritten by DELETE. Refresh settings/media selection as appropriate in the panel.

## POST /api/action

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  "$BASE/api/action" --data '{"action":"identify"}'
curl -fsS -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  "$BASE/api/action" --data '{"action":"bench","shaders":["pixel-tunnel.frag"]}'
```

Success **202**, `{"accepted":true,"action":"identify"}`. Unknown actions return 400. An unavailable
player returns 503, a busy bench/restart returns 409. 202 means accepted, not finished; poll state/logs.

| action | Behavior |
|---|---|
| next / previous | Advance/go back in the active playlist; no-op outside playlist mode |
| reload | Rescan inventory, reload current background and native overlay lists/fonts/PNG; retry failed playlist entries |
| identify | Show a large `MELESUL3.TV` and `http://<ip>:8080` for 10 seconds in the native overlay, including safe mode; saved text/image settings are untouched |
| bench | Existing offscreen box GPU bench; background pauses in black and returns afterward. Optional `shaders` is an array of 1–200 plain .frag names; omit for the entire library. Results in logs/bench.json and bench.md; a busy transition/bench returns 409 |
| restart | Flush settings and restart **only this app process**, preserving sessions and media; never reboot Android |
| safe-mode-off | Clear crash-guard count, flush settings and restart this app so normal display settings apply |

For the last two, the exact response additionally contains `"restart":"app-only"`. The process exits
shortly after acknowledgement; allow several seconds and reconnect using the same bearer/cookie.

## GET /api/stats

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/stats"
```

Success **200**, exact keys while a shader is active:

```json
{"background":"pixel-tunnel.frag","sampledAtUptimeMs":50000,"step":"320x180","targetFps":60,"fps":60.0,"meanMs":16.6667,"maxMs":17.1,"frames":1200,"missed":0,"missedPct":0.0,"ignored":0,"window":{"frames":60,"seconds":1.0,"missed":0,"missedPct":0.0}}
```

Numbers are illustrative. This is the existing FrameStats, published from RAM every 250 ms. Windows
contain 60 measured frame intervals; fades are ignored. Totals restart on shader reload/change.
Missed is missed vsyncs, not simply intervals over 25 ms. targetFps is 30 or 60. Before a full window,
window/fps/meanMs/maxMs can be null. For video, these shader statistics are null; before a ready activity
this response is `{}`. Do not count repeated `frames` values as new measurements.

## GET /api/screenshot

```sh
curl -fsS -D capture.headers -H "Authorization: Bearer $TOKEN" "$BASE/api/screenshot" -o capture.png
```

Success **200**, **image/png**, at native app output dimensions. This is an explicit **fallback app
composition**, not a privileged system screencap: the currently rendered shader is read with
`glReadPixels` at the current render step and scaled under the native-resolution overlay, fade,
stats, and identify card. A video uses its current SurfaceView with PixelCopy (Android 7/API 24+).
It excludes Android system UI and cannot reproduce the HDMI hardware scaler exactly. It never
renders a different shader/frame offscreen for the screenshot.

Exact diagnostic headers, for example:

```text
X-Capture-Mode: app-composite; background=glReadPixels; overlay=native; system-ui=excluded
X-Background-Size: 320x180
X-Capture-Note: Background scaled from render pixels; hardware scaler and system UI are not captured
```

For video, background is `PixelCopy` and Background-Size is that captured surface's size.
Only one capture runs at a time (409 otherwise). Paused/missing surface, copy failure or five-second
capture timeout returns 503 JSON instead of a PNG. PNG compression and color conversion run on an
HTTP worker (own fast PNG writer since the reactivity job: 8-bit RGB, about 1.4 s and 1.4 MB for 1920x1080,
same pixels); only the explicit pixel read touches GL. A capture can cost a frame; the no-frame-loss
checks target concurrent video uploads and repeated state/stats requests, not screenshots or bench.

## GET /api/logs?tail=200

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/logs?tail=200"
```

Success **200**:

```json
{"tail":200,"logs":[{"source":"app.log","lines":["50000 I/Http listening on port 8080"]},{"source":"shaders.log","lines":[]},{"source":"overlay.log","lines":[]},{"source":"crash.log","lines":[]}]}
```

`tail` defaults to 200, is clamped to 1–2000, and applies **per source**. A noninteger query is 400.
Each source is read from at most the last 256 KiB; a long source can therefore return fewer lines.
Empty/missing sources have empty arrays. A read failure produces `lines:["Journal unavailable"]`.
app.log is bounded/rotated and written asynchronously; the latest line may not have reached disk yet.
Shader compilation errors are also in shaders.log. This endpoint does not expose arbitrary log paths,
logcat, request bodies, headers, session tokens, or Wi-Fi passwords.

## GET /api/wifi

```sh
curl -fsS -H "Authorization: Bearer $TOKEN" "$BASE/api/wifi"
```

Success **200**:

```json
{
  "current":{"networkId":4,"ssid":"Example Wi-Fi","ip":"192.168.1.50"},
  "saved":[{"networkId":4,"ssid":"Example Wi-Fi","security":"WPA2"}],
  "savedStatus":"available",
  "visible":[{"ssid":"Example Wi-Fi","bssid":"00:11:22:33:44:55","levelDbm":-48,"frequencyMhz":2412,"capabilities":"[WPA2-PSK-CCMP][ESS]","timestampUs":123456789}],
  "scanStatus":"requested","scanRequested":true,"visibleIsCached":true
}
```

`current` has nullable fields (`networkId` may also be -1). Saved rows never include credentials;
security is open/WPA2/WEP/enterprise. `savedStatus` is available/permission-denied. A GET requests a
scan but returns the **latest cached** visible list immediately; timestampUs is Android scan-result
uptime in microseconds, not wall clock. scanStatus is requested/not-started/permission-denied.
Visible results can be empty when scan/location permission is unavailable, without failing the API.
Required manifest permissions are present; `adb install -r -g` grants runtime location permission
on the HK1 Max. State polling does not request scans.

## POST /api/wifi

```sh
# Keep real passwords out of command history/logs; example placeholder only.
printf '%s' '{"ssid":"My hotspot","password":"example-only","security":"WPA2","connect":false}' | \
  curl -fsS -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  "$BASE/api/wifi" --data-binary @-
```

Request fields: required ssid (1–32 UTF-8 bytes), security (WPA2, default; or open), password (WPA2:
8–63 printable ASCII characters or 64 hexadecimal digits), and connect (boolean, default false).
For open networks omit password. This uses WifiManager.addNetwork/saveConfiguration; Android owns
credential storage. Passwords never go to settings.json, API responses or app journals. Existing
SSIDs return 409 rather than modifying a saved/current network. Unsupported security is 400.
Success **201**:

```json
{"networkId":7,"ssid":"My hotspot","security":"WPA2","saved":true,"enabled":true,"connectRequested":false,"reconnectAccepted":false}
```

Always check saved/enabled flags: these are Android's actual results. Adding a network enables it
without disabling the others. Only explicit connect:true asks Android to prefer it and reconnect;
reconnectAccepted is acceptance of that request, not proof of association. Poll current afterward.
A rejected add is 503; missing permission is 403. Do not use connect:true in tests on the current box.

## DELETE /api/wifi

```sh
curl -fsS -X DELETE -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  "$BASE/api/wifi" --data '{"networkId":7}'
```

Success **200**, `{"forgotten":true,"networkId":7,"saved":true}`. networkId must be a nonnegative
integer from GET. The current network is **always protected (409)**. An unknown id is 404;
Android refusing removal is 503. The saved flag reports saveConfiguration's result.

## GET / and static assets; discovery

```sh
curl -fsS "$BASE/"
curl -fsS "$BASE/app.js"
curl -fsS "$BASE/app.css"
```

No login is required to download `assets/web/` static files. The T5 placeholder page is English:
MELESUL3.TV title, access-code form, authenticated pretty JSON state and Refresh state button.
It uses the private cookie, textContent and no framework. T6 replaces these assets.
Unknown assets return JSON 404; no directory listing or access to assets outside web is provided.

NsdManager announces DNS-SD instance **melesul3**, service **_http._tcp**, port 8080. Registration
failure/collision never prevents HTTP playback/control. Android chooses the underlying host name;
standard NsdManager cannot guarantee the literal host alias **melesul3.local** on this firmware.
Use service discovery or the numeric URL from identify/state; check any `.local` alias on the real
network before offering it as a reliable link. No Android hostname/system setting is modified.

## Validation boundary

The JVM suite exercises the real routing, auth, settings merge, file/trash operations and streamed
multipart parser entirely in memory/temp files, with no listening port. `scripts/check-t5.sh` is the
hardware check: 50 MiB default, 500 MiB with BIG=1; every case prints PASS/FAIL with measured values.
API availability, Wi-Fi firmware behavior, screenshot composition, sub-500 ms presentation and
60 fps under transfer/polling still require that script on the HK1 Max. See TESTS.md for exact steps,
restore/retention behavior, regression commands, and the mandatory visual review.
