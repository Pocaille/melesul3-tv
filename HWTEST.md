# HWTEST — T0 hardware test on the HK1 Max (2026-11-09)

Box: HK1 Max, RK3328 (rk3318 build), Android 9 (SDK 28), Mali-450 MP, HDMI 1920x1080@60, Wi-Fi only (192.168.1.50).
Run by Claude Opus 5.5 (`claude-opus-5-5`), unattended job `20261109-2218-mediaplayer-t0-hwtest`, over ADB Wi-Fi from the Mac.
Raw results: `logs/hwtest/` (git-ignored; re-create with `scripts/hwtest.sh`). Light captures: `hwtest/captures/`.

## How to re-run

```
scripts/build.sh hwtest                      # APK: hwtest/build/outputs/apk/debug/hwtest-debug.apk
scripts/hwtest.sh                            # install info net bench band scale overlay video wifi endurance restore keys
scripts/hwtest.sh bench overlay              # selected steps
ENDURANCE_MIN=5 scripts/hwtest.sh endurance
scripts/hwtest.sh adbpersist                 # opt-in: one reboot (test 1, 2)
scripts/hwtest.sh home                       # opt-in: our app as HOME, one reboot, original launcher put back (test 8)
```

The test app (`hwtest/`, package `com.pocaille.mediaplayer.hwtest`) is a separate package: installing it never touches the v1 app.
Its HOME activity is disabled by default, so installing it does not change what the Home key does.
`hwtest.sh` uses its own adb server (port 5038): the shared one (5037) got stuck once in "No route to host" while the box answered on 5555.

## Results (the 11 points of PLAN.md section 6)

| # | Check | Measured value | Verdict |
|---|---|---|---|
| 1 | ADB Wi-Fi survives a reboot | Yes, 3 reboots out of 3. Two independent mechanisms: the firmware (`/init.rk3328.rc`: `on property:init.svc.bootanim=stopped` → `setprop service.adb.tcp.port 5555`, `restart adbd`) and `persist.adb.tcp.port=5555` (set by this job with `setprop`, allowed without root, still 5555 after reboot). `ro.adb.secure=0`: no key prompt. ADB answers about 35 s after kernel start. | OK |
| 2 | IP address stable | 192.168.1.50 before and after the 3 reboots. DHCP from 192.168.1.50, lease 86400 s, MAC `e0:76:d0:08:59:86`. Long-term stability (lease renewal over days, other routers) and `mediaplayer.local`: NOT MEASURED (needs days / mDNS not set up). | OK here, reserve it on the router |
| 3 | Remote keys 0-9, arrows, OK, Back, Menu, Home | Page left on screen, journal works (adb test: 10/10 injected keys logged, see below). Single input device: IR receiver `ff1b0030.pwm`, layout `/vendor/usr/keylayout/ff1b0030_pwm.kl` maps `1..9 0`, `DPAD_UP/DOWN/LEFT/RIGHT/CENTER`, `ENTER`, `BACK`, `MENU`, `HOME`, `SEARCH`, colour keys, media keys, and `TV_KEYMOUSE_MODE_SWITCH`. No mouse device present at test time. Real remote: NOT MEASURED yet (needs Jérôme's hand, page waiting). | Layout OK, remote pending |
| 4 | GL extensions, real precision, max texture | GLES 2.0, GLSL ES 1.00. Fragment: lowp = mediump = **fp16** (range 2^±15, 10-bit mantissa); highp declared absent (0/0), yet `precision highp float` **compiles and silently runs at 10 bits** (measured in the shader). Vertex: fp32 (23 bits). Fragment int range 2^11. `MAX_TEXTURE_SIZE` 4096, viewport 4096, 8 texture units, **0 vertex texture units**, 256 uniform vec4 per stage, 12 varyings. Notable extensions: `OES_standard_derivatives`, `OES_texture_npot`, `EXT_shader_texture_lod`, `ARM_shader_framebuffer_fetch`, `EXT_discard_framebuffer`, `OES_EGL_image_external`, `OES_rgb8_rgba8`, `OES_depth24`. **No float or half-float textures** (render targets are RGBA8 only). Full list: `logs/hwtest/glinfo.json`. | fp16 confirmed |
| 5 | GPU bench, path A vs B, 1080p copy, mediump hash | Pure GPU time (offscreen FBO, glFinish, no vsync), median ms per frame, table below. **1080p copy alone: 5.4 to 7.7 ms** over two runs (a bare 1080p clear: 6.9 ms). Path B = A + 4.4 to 5.6 ms on every frame. Classic hash `fract(sin(x) * 43758.5453)`: **pure black** in mediump (not bands: every product is above 1024, so `fract` returns 0), sparse dots with small inputs, real noise with small constants (capture `band-hash-mediump.png`). | Path A |
| 6 | Text + PNG view over the GL surface | `dumpsys SurfaceFlinger`: both layers (SurfaceView and app window) composed as **Device** (hardware overlay planes), also with a 640x360 SurfaceView scaled to 1080p and with video. Medium shader 640x360, no glFinish, 10 s: path A 60.0 fps without / 59.9 fps with overlay; path B 59.9 / 60.0. | Free |
| 7 | 1080p H.264 video loop with text view, sound | Hardware decoder `OMX.rk.video_decoder.avc`. 1080p30, 60 s, overlay on: 1749 frames rendered, **0 dropped**, 3 loop transitions. 1080p60, two runs of 60 s: 3395 then 3505 rendered (56.6 and 58.4 fps average including start-up), **9 then 0 dropped** (max 6 in a row), 2 then 0 skipped. Audio AAC 48 kHz stereo → AudioFlinger output device `AUDIO_DEVICE_OUT_HDMI`, track active, 0 underruns. Whether the TV actually plays the sound: NOT MEASURED (nobody listening). | OK (60: rare drops) |
| 8 | HOME launcher, boot time | `cmd package set-home-activity` works (component must be enabled; wait ~20 s, then reboot with `svc power reboot`: a plain `adb reboot` lost the setting once). Boot with our app as HOME: boot animation done 25.0 s after kernel start, HOME activity created at 27.4 s, **first frame drawn 27.7 s** after kernel start. Bootloader time before the kernel: NOT MEASURED (needs a stopwatch at power-on). Original launcher put back and checked. | OK, ~30 s |
| 9 | Write to `/sdcard/MediaPlayer` after `adb install -g` | READ and WRITE_EXTERNAL_STORAGE granted by `-g`, no dialog. 16 MB written with fsync in 411 ms (~39 MB/s), read in 45 ms, deleted. `keys.log` written in `/sdcard/MediaPlayer/`. | OK |
| 10 | Android Wi-Fi screen from the app and back; `addNetwork` | `Settings.ACTION_WIFI_SETTINGS` opens `com.android.settings/.Settings$WifiSettingsActivity` (phone-style screen, works with the D-pad); BACK returns to our activity with pause → resume only (no restart). `WifiManager.addNetwork` (fake WPA2 `HWTEST-FAKE`): id 3, listed, `removeNetwork` OK, connection to the current network untouched. Automatic reconnection to the phone hotspot after reboot: NOT MEASURED (needs the phone). | OK, hotspot pending |
| 11 | 30 min endurance, temperature, fps | Heavy shader, 480x270, path A, GPU fully busy, 30 min (60 windows of 30 s): **15.2 to 15.4 fps from start to end**, GPU time 63.8 to 64.2 ms, worst frame interval 98 ms. SoC 76.5 °C → 80.4 °C (max), GPU clock 400 MHz (its max) the whole time, CPU 0.8 to 1.1 GHz. Passive trip points 85 °C and 90 °C, critical 115 °C: never reached. Room temperature unknown (home, November). Files: `logs/hwtest/endurance-30min/`. | No throttling, 5 °C margin |

### Test 5 detail: GPU time per frame (ms, median, offscreen, glFinish)

Shaders: trivial (gradient), medium (plasma + 3-step domain warp, about 14 sin/cos per pixel: EarthBound-style 2D), heavy (raymarched corridor, 48 steps + normal + AO: crypt-hall / doom64 family). Source: `hwtest/src/main/java/.../Shaders.kt`.

| Shader | 960x540 A / B | 640x360 A / B | 480x270 A / B | 320x180 A / B | 1920x1080 native |
|---|---|---|---|---|---|
| trivial | 5.2 / 10.8 | 3.1 / 7.9 | 2.4 / 7.3 | 1.4 / 6.4 | 16.9 |
| medium | 23.3 / 28.9 | 11.0 / 15.8 | 6.7 / 11.0 | 3.6 / 7.6 | 89.7 |
| heavy | 229 / 238 | 106 / 111 | 61 / 65 | 29.3 / 33.3 | — |

1080p copy alone: 7.7 / 5.4 ms (from 320x180, nearest; run 1 / run 2), 5.8 / 6.6 ms (from 960x540, linear). 1080p clear alone: 6.9 ms both runs. Run 2 (full `hwtest.sh`) is within 0.5 ms of run 1 for every shader cell.
On screen the GPU was at 400 MHz (max of `simple_ondemand`: 200/300/400 MHz) under load.
The on-screen bench (`logs/hwtest/bench.json`, glFinish every frame) is pessimistic: glFinish also waits for a free window buffer
(vsync), so even a 1080p clear shows 15.5 ms. Use the offscreen table for budgets and the overlay test for real fps.

### Test 3: adb proof and the page left for Jérôme

`scripts/hwtest.sh keys` injects `0 5 9 UP DOWN LEFT RIGHT CENTER BACK MENU` with `adb shell input keyevent`: all 10 appear in
`/sdcard/MediaPlayer/keys.log` (device `"Virtual"`, scan 0), and BACK / MENU do not leave the page (capture `keys-page.png`).
Each line: time, `DOWN KEYCODE_x code= scan= repeat= source= device="…"`; mouse moves are logged as `MOUSE …`, leaving the page as `LEAVE …`.
The page is left on screen at the end of the job (screen kept on). Real remote presses will show `device="ff1b0030.pwm"` and a non-zero scan code:
read the lines after the last `# … keys page started` header (`adb shell cat /sdcard/MediaPlayer/keys.log`).

### Upscale filter of path A

`screencap` of a 320x180 surface shows sharp pixels for both path A and path B nearest (`scale-A-320x180-crop.png`),
but `screencap` re-composes the layers in software: it does not show what the display hardware scaler sends to HDMI.
The real filter on the TV is NOT MEASURED: look at the TV after `scripts/hwtest.sh scale` (path A then path B nearest, 5 s each).

## Changes made on the box (and how to undo them)

| Change | State now | Undo |
|---|---|---|
| `setprop persist.adb.tcp.port 5555` (was empty) | kept on purpose | `adb shell setprop persist.adb.tcp.port ""` |
| Test app `com.pocaille.mediaplayer.hwtest` installed with `-g` | installed, HOME activity disabled | `adb uninstall com.pocaille.mediaplayer.hwtest` |
| HOME set to `com.pocaille.mediaplayer.hwtest/.BootActivity` for test 8 | **put back** to `org.cosinus.launchertv/.Launcher`, checked with `resolve-activity` | `adb shell cmd package set-home-activity org.cosinus.launchertv/.Launcher` |
| Fake Wi-Fi network `HWTEST-FAKE` added | removed by the app (`removeNetwork`), absent from the saved list | — |
| Files in `/sdcard/MediaPlayer/hwtest/` (results, two 25 MB test videos) and `/sdcard/MediaPlayer/keys.log` | present | `adb shell rm -r /sdcard/MediaPlayer/hwtest /sdcard/MediaPlayer/keys.log` |
| 3 reboots (2 with `adb reboot`, 1 with `svc power reboot`) | box up, ADB OK | — |

No root, no flash, no reset, nothing uninstalled, nothing written to Resolume.

## Build tools installed on the Mac (no sudo)

All under `/Users/pocaille/Claude/tools/` (archives kept in `tools/dl/`):
- `jdk17/` — Temurin 17.0.21+9, macOS aarch64 (`jdk17/Contents/Home`).
- `android-sdk/` — command-line tools 12.0 (`cmdline-tools/latest`), `platforms;android-34`, `build-tools;34.0.0`, `platform-tools` (licences accepted by `sdkmanager`).
- `gradle-8.5/` — only used once to create the Gradle wrapper (`gradlew`, `gradle/wrapper/`, committed); builds use `./gradlew`.

`scripts/build.sh` finds them by itself (`JAVA_HOME` / `ANDROID_HOME` if set, else `$MP_TOOLS`, default `~/Claude/tools`, else the system JDK 17 / Android Studio SDK).
`scripts/hwtest.sh` finds adb the same way (`$ADB`, PATH, `~/Claude/tools/platform-tools`, `~/Claude/tools/android-sdk/platform-tools`).
The shared adb server of the Mac (port 5037, started at 20:34) stayed stuck in "No route to host" from 22:29; it was restarted
(`adb kill-server`) at the end of the job, and `adb connect 192.168.1.50:5555` works again with the default server.

## Decisions for PLAN.md

1. **Path A (hardware scaler).** Rule of 4.2: B only if the 1080p copy alone is under 4 ms; measured 5.4 to 7.7 ms. Moreover the scaling is done by the display hardware (SurfaceFlinger composition type `Device`), so path A costs no GPU time at all. Keep `RenderTarget` so B stays possible, but B would eat a third to a half of the 60 fps budget. Open point: the real HDMI filter of the scaler (sharp or bilinear) must be checked by eye; if it is bilinear and pixel art must be sharp, a 2x nearest pre-upscale in GL (for example 320x180 → 640x360) is cheaper than a full 1080p copy.
2. **Realistic resolution ladder** (60 fps needs about 12 ms of GPU, 30 fps about 28 ms):
   - 2D simple (copper bars, tunnel, Mode 7 with few trig calls): 960x540 at 60 fps (trivial 5.2 ms).
   - 2D medium (EarthBound-style plasma + warp, ~14 trig per pixel): **640x360 at 60 fps** (11 ms); 960x540 only at 30 fps (23 ms). 480x270 (6.7 ms) leaves room for heavier variants.
   - Raymarched 3D (48 steps): **320x180 at 30 fps at best** (29 ms); 480x270 gives 15 fps. The plan's "30 fps at 320x180 or 480x270" holds only for 320x180, and only for shaders lighter than this test. Prefer geometry (real triangles/lines) for 3D scenes.
   - Never shade at native 1080p (even the trivial shader takes 16.9 ms).
3. **Porting rules to add to 5.1** (all measured): fragment precision is fp16 whatever the qualifier (highp compiles but is ignored); no big-constant hash (it gives black, not noise): use a small-constant hash or a noise texture; no exact float equality (`mod(x, 3.0) == 1.0` never true: green and blue stripes missing in the scale test); keep time inside the shader small: with 10 bits, `iTime` near 60 s has a step of 0.03 s (2 frames), so pass phases computed on the CPU in fp32 (values in [0, 1) or angles) instead of raw seconds; no float render targets (feedback/trails in RGBA8 only); no texture fetch in the vertex shader.
4. **Video**: 1080p30 is safe (0 drop); 1080p60 dropped 9 frames in one run of 60 s and 0 in the other: 60 fps clips are usable, 30 fps clips are the safe default.
5. **Overlay layers (4.1) confirmed**: text and PNG at native resolution over the shader or the video cost nothing (hardware composition).
6. **Boot**: about 28 s from kernel start to our first frame. HOME setting must be written with a graceful reboot afterwards (`svc power reboot`, not `adb reboot`), deploy.sh should wait ~20 s after `set-home-activity` before any reboot.

### Risks to add

- **Remote key-mouse mode**: the layout has `TV_KEYMOUSE_MODE_SWITCH`; if the remote has a mouse button, a stray press turns arrows into a pointer. Plan B of 9 still applies (menu from the web panel).
- **Other apps taking the screen**: Plex (`com.plexapp.android`) started `MyPlexActivity` on its own 3 times just after the test app was force-stopped (once, 22:38). As HOME, the app should come back to front (`onUserLeaveHint` / watchdog) or Plex should be disabled (`pm disable-user`, Jérôme's call).
- **No real-time clock**: at boot the clock says 2018-01-01 until NTP sync; logs and `perf.json` timestamps must not rely on the wall clock (use `elapsedRealtime`), and offline gigs keep a wrong date.
- **Settings lost by `adb reboot`**: Android writes HOME and component state ~10 s later; reboot gracefully.
- **Hot SoC**: 80 °C under full GPU load at home, first passive trip at 85 °C; just after the boots the SoC read 85.8 °C. In a hot venue, or with video decode + GPU together (not tested), throttling is likely: keep the box ventilated and the perf watchdog of 4.3 on.
- **Shared adb server on the Mac** can get stuck ("No route to host" while the box answers): scripts use their own server port.

### Risks to lower or remove

- "Android layers composed by the GPU": **remove** (measured `Device` composition, 60 fps with and without overlay).
- "ADB Wi-Fi lost after a reboot": **lower to low** (firmware re-enables it at every boot, plus `persist.adb.tcp.port`). A network change still needs the new IP (DHCP reservation).
- "Mali-450 slower than planned": **keep, confirmed for 3D** (raymarching), 2D is in line with the plan.
- "mediump precision": **keep, now measured** (fp16 everywhere, highp ignored).

## Waiting for a human (prepared, not blocking)

1. Remote: the keys page is on screen. Press 0-9, the arrows, OK, Back, Menu (and Home last). The chat then reads `adb shell cat /sdcard/MediaPlayer/keys.log`.
2. Router: reserve 192.168.1.50 for MAC `e0:76:d0:08:59:86`.
3. TV: look at the upscale filter (`scripts/hwtest.sh scale`) and listen to the sound during `scripts/hwtest.sh video`.
4. Phone hotspot: add it on the box, reboot, check the box reconnects (point 10, second half).
5. Stopwatch: power-on to first image, with the app as HOME (bootloader time is not in the 27.7 s).
