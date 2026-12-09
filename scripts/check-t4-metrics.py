#!/usr/bin/env python3
"""T4 hardware evidence checks; standard library only (ffmpeg reads PNG pixels).
Every invocation prints the measured values and fails closed on absent/unrecognized evidence.
"""
import json
import math
from pathlib import Path
import re
import struct
import subprocess
import sys
from fractions import Fraction


def require(condition, message):
    if not condition:
        raise ValueError(message)


def text_record(log):
    records = re.findall(
        r"text drawn: viewport=(\d+)x(\d+) block=([\d.,-]+) anchor=([\w-]+) "
        r"sizePct=([\d.]+) opacity=([\d.]+) nativePx=([\d.]+) lines=(\d+) "
        r"uptimeMs=(\d+) latencyMs=(\d+) hardware=(\w+) draws=(\d+) phrase=(.*)", log)
    require(records, "text draw records=0")
    r = records[-1]
    return dict(w=int(r[0]), h=int(r[1]), box=list(map(float, r[2].split(','))), anchor=r[3],
                size=float(r[4]), opacity=float(r[5]), px=float(r[6]), lines=int(r[7]),
                uptime=int(r[8]), latency=int(r[9]), hardware=r[10], draws=int(r[11]), phrase=r[12])


def pixels(path):
    header = Path(path).read_bytes()[:24]
    require(header[:8] == b"\x89PNG\r\n\x1a\n", "invalid screenshot PNG")
    w, h = struct.unpack(">II", header[16:24])
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-i", path, "-frames:v", "1",
                                   "-f", "rawvideo", "-pix_fmt", "rgb24", "-"])
    require(len(raw) == w * h * 3, f"pixel bytes={len(raw)}, expected={w*h*3}")
    def sample(x, y):
        require(0 <= x < w and 0 <= y < h, f"sample outside screenshot: {x},{y}")
        i = (int(y) * w + int(x)) * 3
        return tuple(raw[i:i+3])
    return w, h, sample


def fps_periods(log, label):
    periods = re.findall(
        r"frames pixel-tunnel.frag at 320x180: (\d+) frames .*?mean ([\d.]+) ms "
        r"\(([\d.]+) fps\).*?missed (\d+) \(([\d.]+)%\)", log)
    require(len(periods) >= 2, f"{label} complete 5-second periods={len(periods)}, need >=2")
    last = periods[-2:]
    print(f"{label} periods={len(periods)} last={last}")
    require(all(int(frames) > 0 and 16 <= float(ms) <= 17.2 and float(fps) >= 59.5
                and 0 <= int(missed) * 100 <= int(frames) + int(missed)
                for frames, ms, fps, missed, pct in last),
            f"{label} background did not hold 60 fps / missed vsyncs exceed 1%")
    require("transition to" not in log and "show shader" not in log,
            f"{label} background restarted during overlay change")
    return last


def run(mode, args):
    log = Path(args[0]).read_text(errors="replace") if args else ""
    if mode in ("fps", "fps-overlay"):
        last = fps_periods(log, "overlay" if mode == "fps-overlay" else "baseline")
        if mode == "fps-overlay":
            baseline = fps_periods(Path(args[1]).read_text(errors="replace"), "baseline")
            # Like FrameStats.missedPct, count expected vsyncs (rendered + missed), not rounded %.
            added = [300 * (Fraction(int(current[3]), int(current[0]) + int(current[3])) -
                            Fraction(int(before[3]), int(before[0]) + int(before[3])))
                     for current, before in zip(last, baseline)]
            print("addedMissesPer300=" + str([float(n) for n in added]))
            require(all(n <= 1 for n in added), "overlay added more than one missed vsync per 300 frames")
    elif mode == "geometry":
        r = text_record(log)
        anchor, mx, my = args[1], float(args[2]), float(args[3])
        x, y, w, h = r["box"]
        left, top = r["w"] * mx / 100, r["h"] * my / 100
        right, bottom = r["w"] - left, r["h"] - top
        ex = left if anchor.endswith("left") else right-w if anchor.endswith("right") else (r["w"]-w)/2
        ey = top if anchor.startswith("top") else bottom-h if anchor.startswith("bottom") else (r["h"]-h)/2
        print(f"anchor={r['anchor']} viewport={r['w']}x{r['h']} block={r['box']} safe={left},{top},{right},{bottom} nativePx={r['px']} lines={r['lines']}")
        require(r["anchor"] == anchor and abs(x-ex) <= 1 and abs(y-ey) <= 1, "anchor position differs")
        require(x >= left-1 and y >= top-1 and x+w <= right+1 and y+h <= bottom+1, "block breaches safe margins")
        require(abs(r["px"] - r["h"]*r["size"]/100) <= 0.1, "text size is not native output pixels")
    elif mode == "native":
        r = text_record(log)
        print(f"viewport={r['w']}x{r['h']} nativePx={r['px']} lines={r['lines']} hardware={r['hardware']} phrase={r['phrase']}")
        require((r["w"], r["h"]) == (1920, 1080) and r["hardware"] == "true", "not a native 1080p hardware canvas")
        require("Été" in r["phrase"] and "Montréal" in r["phrase"], "accent test phrase absent")
        require("at 320x180" in log, "320x180 background not observed")
    elif mode == "image-geometry":
        records = re.findall(r"image placed: viewport=(\d+)x(\d+) bitmap=\d+x\d+ block=(\d+),(\d+),(\d+),(\d+) anchor=([\w-]+)", log)
        require(records, "image placement records=0")
        r = records[-1]
        sw, sh, x, y, w, h = map(int, r[:6])
        anchor, mx, my = args[1], float(args[2]), float(args[3])
        left, top = sw*mx/100, sh*my/100
        right, bottom = sw-left, sh-top
        ex = left if anchor.endswith("left") else right-w if anchor.endswith("right") else (sw-w)/2
        ey = top if anchor.startswith("top") else bottom-h if anchor.startswith("bottom") else (sh-h)/2
        print(f"image anchor={r[6]} viewport={sw}x{sh} block={x},{y},{w},{h} safe={left},{top},{right},{bottom}")
        require(r[6] == anchor and abs(x-ex) <= 1 and abs(y-ey) <= 1, "image anchor differs")
        require(x >= left-1 and y >= top-1 and x+w <= right+1 and y+h <= bottom+1, "image breaches safe margins")
    elif mode == "crop":
        r = text_record(log)
        x, y, w, h = r["box"]
        crop = f"crop={max(1, math.ceil(w))}:{max(1, math.ceil(h))}:{max(0, int(x))}:{max(0, int(y))}"
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", args[1], "-vf", crop,
                        "-frames:v", "1", args[2]], check=True)
        print(f"native crop={crop} output={args[2]} (no scaling)")
    elif mode == "latency":
        r = text_record(log)
        requests = re.findall(r"overlay request: uptimeMs=(\d+)", log)
        require(requests, "request timestamps=0")
        request = int(requests[-1])
        draw_ms = r["uptime"] - request
        rows = [list(map(int, line.split())) for line in Path(args[1]).read_text().splitlines()
                if re.fullmatch(r"\d+\s+\d+\s+\d+", line.strip())]
        presents = [row[1] for row in rows if r["uptime"]*1_000_000 <= row[1] < (1 << 62)]
        require(presents, f"drawMs={draw_ms}, valid SurfaceFlinger presents=0")
        present_ms = min(presents)/1_000_000 - request
        print(f"requestMs={request} drawMs={draw_ms} presentMs={present_ms:.2f} samples={len(presents)}")
        require(0 <= draw_ms < 100 and 0 <= present_ms < 100, "visible update >=100 ms")
    elif mode == "hardware":
        # HK1 Android 9 also prints a (possibly truncated) name, then a rel/abs composition row.
        # Associate only the immediately following row; never borrow another layer's Device type.
        # Full "dumpsys SurfaceFlinger" also names the player in its fps, layer-tree and buffer tables
        # (no composition there): read only the "Display N HWC layers:" tables when the dump has them.
        lines = log.splitlines()
        if any(re.search(r"\bHWC layers:", line) for line in lines):
            kept, inside = [], False
            for line in lines:
                if re.search(r"\bHWC layers:", line):
                    inside = True
                elif inside and (not line.strip() or line.startswith("h/w composer")):
                    inside = False
                elif inside:
                    kept.append(line)
            lines = kept
        rows = []
        for i, line in enumerate(lines):
            if not re.search(r"\bcom\.pocaille\.mediaplay", line) or re.search(r"hwtest", line, re.I):
                continue
            # SurfaceFlinger cuts long names in the middle ("mediaplay[...].MainActivity#0"); a cut that
            # also hides the activity is still the player once the hwtest package is excluded.
            if "MainActivity" not in line and "[...]" not in line:
                continue
            if re.match(r"\s*(?:rel|abs)\s+-?\d+\s*\|", line):
                continue
            composition = re.search(r"\|\s*(Device|Client|GLES|HWC)\s*\|", line, re.I)
            if composition is None and i + 1 < len(lines):
                composition = re.match(r"\s*(?:rel|abs)\s+-?\d+\s*\|\s*(Device|Client|GLES|HWC)\s*\|",
                                       lines[i + 1], re.I)
            rows.append((line.strip(), composition[1].upper() if composition else "UNKNOWN"))
        window = [row for row in rows if "SurfaceView" not in row[0]]
        surface = [row for row in rows if "SurfaceView" in row[0]]
        print(f"windowRows={len(window)} surfaceRows={len(surface)} rows={rows}")
        require(window and surface, "unrecognized HWC dump: need player window and SurfaceView rows")
        require(all(kind in ("DEVICE", "HWC") for name, kind in window + surface),
                "player layers use client/GPU composition or an unknown composition type")
    elif mode == "alpha":
        records = re.findall(r"image placed: viewport=(\d+)x(\d+) bitmap=(\d+)x(\d+) block=(\d+),(\d+),(\d+),(\d+).*?alpha=(\w+)", log)
        require(records, "image placement records=0")
        r = records[-1]
        sw, sh, sample = pixels(args[1])
        x, y, w, h = map(int, r[4:8])
        actual = [sample(x+w//2, y+int(h*part)) for part in (1/6, 1/2, 5/6)]
        print(f"screenshot={sw}x{sh} bitmap={r[2]}x{r[3]} alpha={r[8]} opaque/half/clear={actual}")
        require(r[8] == "true", "bitmap lost alpha")
        require(int(r[2]) <= sw and int(r[3]) <= sh, "decoded bitmap larger than the output")
        expected = [(240, 32, 160), (136, 48, 128), (32, 64, 96)]
        require(all(abs(a-b) <= 3 for got, want in zip(actual, expected) for a, b in zip(got, want)), "PNG alpha blend differs from fixture")
    elif mode == "review":
        review = json.loads(log)
        for key in ("sharp-native-text", "french-accents", "alpha-on-shader", "alpha-on-video", "nine-anchors-and-margins"):
            print(f"{key}={review.get(key, 'NOT_REVIEWED')}")
            require(review.get(key) is True, f"visual review missing or failed: {key}")
    else:
        raise ValueError(f"unknown metric: {mode}")


if __name__ == "__main__":
    try:
        run(sys.argv[1], sys.argv[2:])
    except (ValueError, OSError, IndexError, subprocess.SubprocessError) as exc:
        print(f"evidence check failed: {exc}")
        sys.exit(1)
