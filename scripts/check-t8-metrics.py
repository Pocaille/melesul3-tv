#!/usr/bin/env python3
"""Offline evidence for T8 (video background). Standard library + existing ffmpeg only.
Modes: loop <state.json> <minSeconds> | audio <audio_flinger.txt> <pid> <volume> | moving <a.png> <b.png>
       | visible <logcat.txt> | switch <switch-times.txt> | rows <state.json> <id>"""
import json
import math
from pathlib import Path
import re
import subprocess
import sys


def require(condition, message):
    if not condition:
        raise ValueError(message)


def loop(state, min_seconds):
    v = state["background"].get("video")
    require(v, "no video counters: the shown background is not a video")
    frames, lost, seams, seam_lost = v["frames"], v["lost"], v["seams"], v["seamLost"]
    period = v["periodMs"] or 0
    require(frames * period / 1000 >= min_seconds, f"only {frames} frames counted ({frames * period / 1000:.1f} s < {min_seconds} s)")
    require(seams >= 2, f"seams={seams}, need >=2")
    require(seam_lost == 0, f"frames lost at the seams={seam_lost} (must be 0)")
    require(lost <= frames // 100, f"frames lost outside the seams={lost} of {frames} (must be <=1%)")
    require((v["decoderDropped"] or 0) == 0, f"decoder dropped={v['decoderDropped']}")
    return (f"file={v['file']} frames={frames} ({frames * period / 1000:.1f} s) fps={v['fps']:.2f} seams={seams} lostAtSeams={seam_lost} "
            f"lostElsewhere={lost} maxGap={v['maxGapMs']:.1f} ms decoderDropped={v['decoderDropped']} skipped={v['decoderSkipped']}")


def audio(text, pid, volume):
    """Track of our process in AudioFlinger: output device of its thread and left/right gain in dB."""
    device, found = None, []
    for line in text.splitlines():
        if line.startswith("Output thread"):
            device = None
        m = re.search(r"Output device: (\S+) \(([^)]*)\)", line)
        if m:
            device = m.group(2)
        cols = line.split()
        if len(cols) > 12 and cols[2] == str(pid) and cols[1] in ("yes", "no"):
            found.append((device, cols[1], cols[10], cols[11]))
    require(found, f"no AudioFlinger track for pid {pid}")
    active = [f for f in found if f[1] == "yes"] or found
    dev, act, left, right = active[0]
    require(dev and "HDMI" in dev, f"output device={dev}, expected HDMI")
    want = "-inf" if volume == 0 else f"{20 * math.log10(volume):.1f}"
    def ok(x): return x == "-inf" if want == "-inf" else (x != "-inf" and abs(float(x) - float(want)) <= 0.3)
    require(ok(left) and ok(right), f"track gain L={left} R={right} dB, expected {want} dB")
    return f"device={dev} active={act} gain L={left} R={right} dB (expected {want} dB for volume {volume})"


def thumb(path):
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-i", str(path), "-vf", "scale=480:270", "-f", "rawvideo", "-pix_fmt", "gray", "-"], timeout=30)
    require(len(raw) == 480 * 270, f"{path}: not decoded")
    return raw


def moving(a, b):
    x, y = thumb(a), thumb(b)
    changed = sum(1 for i in range(len(x)) if abs(x[i] - y[i]) > 8)
    require(changed > 500, f"screen frozen: {changed} of {len(x)} thumbnail pixels changed")
    return f"{changed} of {len(x)} thumbnail pixels changed (screen moving)"


def visible(text):
    shown = re.findall(r"HTTP background visible: uptimeMs=\d+ file=(\S+)", text)
    return shown


def switch(text):
    """UI thread blocked by the end of a video (surface + stop + view, then deferred release): < 100 ms, the
    T7 key threshold, so a menu key is never delayed past it by a switch."""
    stops = [int(a) + int(b) for a, b in re.findall(r"stopped: surface (\d+) ms, stop \+ view (\d+) ms", text)]
    rel = [int(x) for x in re.findall(r"released in (\d+) ms", text)]
    ready = [int(x) for x in re.findall(r"\.mp4: ready in (\d+) ms", text)]
    require(stops and rel and ready, "no stop/release/ready records")
    worst = max(stops + rel)
    require(worst < 100, f"UI thread blocked {worst} ms by a video end (must be <100 ms)")
    return f"{len(stops)} videos ended; UI blocked max {worst} ms (stop {max(stops)}, deferred release {max(rel)}); video ready {min(ready)}-{max(ready)} ms"


def run(mode, args):
    if mode == "loop":
        return loop(json.loads(Path(args[0]).read_text()), float(args[1]))
    if mode == "audio":
        return audio(Path(args[0]).read_text(errors="replace"), int(args[1]), float(args[2]))
    if mode == "moving":
        return moving(args[0], args[1])
    if mode == "switch":
        return switch(Path(args[0]).read_text(errors="replace"))
    if mode == "visible":
        return " ".join(visible(Path(args[0]).read_text(errors="replace")))
    if mode == "rows":
        d = json.loads(Path(args[0]).read_text())
        return next(r["value"] for r in d["rows"] if r["id"] == args[1])
    raise ValueError(f"unknown mode {mode}")


if __name__ == "__main__":
    try:
        print(run(sys.argv[1], sys.argv[2:]))
    except (ValueError, KeyError, IndexError, TypeError, StopIteration, OSError, subprocess.SubprocessError) as e:
        print(e)
        sys.exit(1)
