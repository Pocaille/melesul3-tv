#!/usr/bin/env python3
"""Offline evidence and remote keyboard paths for T7. Standard library + existing ffmpeg only."""
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
import zlib


def require(condition, message):
    if not condition:
        raise ValueError(message)


def menu_state(log):
    current = None
    complete = None
    for line in log.splitlines():
        if "menu status: " in line:
            current = json.loads(line.split("menu status: ", 1)[1])
            current["rows"] = []
        elif "menu row: " in line and current is not None:
            current["rows"].append(json.loads(line.split("menu row: ", 1)[1]))
        elif "menu status end" in line and current is not None:
            complete = current
            current = None
    require(complete is not None and current is None, "no complete menu status block")
    return complete


def latency(log, minimum):
    records = re.findall(r"menu drawn: uptimeMs=(\d+) latencyMs=(\d+) keys=(\d+).*?hardware=true viewport=(\d+)x(\d+)", log)
    require(records, "menu draw records=0")
    require(log.count("menu drawn:") == len(records), "malformed/truncated menu draw record")
    delays = [int(r[1]) for r in records]
    keys = sum(int(r[2]) for r in records)
    require(keys >= minimum, f"drawn keys={keys}, need >={minimum}")
    require(all((int(r[3]), int(r[4])) == (1920, 1080) for r in records), "menu is not native 1080p")
    require(max(delays) < 100, f"key-to-draw max={max(delays)} ms (must be <100 ms)")
    return f"keys={keys} batches={len(records)} max={max(delays)} ms native=1920x1080; eventTime to hardware Canvas submission"


def png(path):
    data = Path(path).read_bytes()
    require(data[:8] == b"\x89PNG\r\n\x1a\n", "not a PNG")
    at, chunks, size = 8, [], None
    while at < len(data):
        require(at + 12 <= len(data), "truncated PNG chunk")
        length = struct.unpack_from(">I", data, at)[0]
        end = at + 12 + length
        require(end <= len(data), "truncated PNG payload")
        kind = data[at+4:at+8]
        body = data[at+8:at+8+length]
        require(zlib.crc32(kind + body) & 0xffffffff == struct.unpack_from(">I", data, at+8+length)[0], "PNG CRC mismatch")
        if kind == b"IHDR":
            size = struct.unpack(">II", body[:8])
        chunks.append(kind)
        at = end
    require(chunks and chunks[0] == b"IHDR" and b"IDAT" in chunks and chunks[-1] == b"IEND", "incomplete PNG")
    require(size == (1920, 1080), f"PNG size={size}; expected native 1920x1080")
    pixels = subprocess.check_output(["ffmpeg", "-v", "error", "-i", str(path), "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], timeout=30)
    require(len(pixels) == size[0]*size[1]*3, "PNG did not decode completely")
    return pixels


def compare(before, after, mode):
    require(mode in ("open", "background", "changed", "closed"), "unknown comparison mode")
    a, b = png(before), png(after)
    w, h = 1920, 1080
    left = sum(a[i:i+3] != b[i:i+3] for y in range(h) for x in range(920) for i in [(y*w+x)*3])
    right = sum(a[i:i+3] != b[i:i+3] for y in range(h) for x in range(1000, w) for i in [(y*w+x)*3])
    if mode == "open":
        require(left > 900_000 and right == 0, f"left changed={left}, right changed={right}; menu must cover only left column")
    elif mode == "background":
        require(right == 0, f"background did not return exactly; right changed={right}")
    elif mode == "changed":
        require(right > 10_000, f"shader change is not visible; right changed={right}")
    else:
        require(a == b, f"unexpected visible effect; left changed={left}, right changed={right}")
    return f"native=1920x1080 changedLeft={left} changedRight={right} exact={'yes' if a == b else 'no'}"


def keyboard_path(text, submit=None, row=0, column=0):
    """Matches OnScreenKeyboard's fixed geometry; digits deliberately use direct remote keys."""
    rows = ["abcdefghij", "klmnopqrst", "uvwxyz0123", "456789!@#$", "%^&*()-_=+", "[]{};:'\",.", "/?\\|`~<>"]
    keys = []
    for char in text:
        if char.isdigit() and char in "0123456789":
            keys.append("KEYCODE_"+char)
            continue
        require(char in "".join(rows), "test keyboard path supports lower-case ASCII only")
        tr = next(r for r, line in enumerate(rows) if char in line)
        tc = rows[tr].index(char)
        while row != tr:
            keys.append("KEYCODE_DPAD_DOWN")
            row = (row + 1) % 8
            column = min(column, (len(rows[row]) if row < 7 else (4 if submit == "done" else 5)) - 1)
        while column != tc:
            keys.append("KEYCODE_DPAD_RIGHT")
            column = (column + 1) % len(rows[row])
        keys.append("KEYCODE_DPAD_CENTER")
    if submit is not None:
        while row != 7:
            keys.append("KEYCODE_DPAD_DOWN")
            row = (row + 1) % 8
            column = min(column, (len(rows[row]) if row < 7 else (4 if submit == "done" else 5)) - 1)
        target = 4 if submit == "save" else 3
        while column != target:
            keys.append("KEYCODE_DPAD_RIGHT")
            column = (column + 1) % (4 if submit == "done" else 5)
        keys.append("KEYCODE_DPAD_CENTER")
    return keys, row, column


def run(mode, args):
    if mode == "state":
        return json.dumps(menu_state(Path(args[0]).read_text()), ensure_ascii=False)
    if mode == "latency":
        return latency(Path(args[0]).read_text(), int(args[1]))
    if mode == "png":
        pixels = png(args[0]); return f"native=1920x1080 decodedRGBBytes={len(pixels)} CRC=valid"
    if mode == "compare":
        return compare(args[0], args[1], args[2])
    if mode == "type":
        return "\n".join(keyboard_path(args[0], args[1] if len(args) > 1 else None)[0])
    if mode == "idle":
        state = json.loads(Path(args[0]).read_text())
        log = Path(args[1]).read_text()
        closes = re.findall(r"menu closed: reason=idle uptimeMs=(\d+)", log)
        require(closes, "no inactivity close record")
        delta = int(closes[-1]) - int(state["lastKeyMs"])
        require(30_000 <= delta < 30_100, f"idle close after {delta} ms; expected 30000 ms with <100 ms dispatch delay")
        return f"lastKey={state['lastKeyMs']} close={closes[-1]} elapsed={delta} ms"
    if mode == "review":
        review = json.loads(Path(args[0]).read_text())
        required = ["menu-readable-background-visible", "closed-wrong-code-identical", "shader-change-visible", "wifi-current-network", "password-large-and-clear", "forget-confirmation"]
        require(all(review.get(key) is True for key in required), "missing/false visual review key")
        return f"visual review={len(required)}/{len(required)}"
    raise ValueError("unknown mode: "+mode)


if __name__ == "__main__":
    try:
        print(run(sys.argv[1], sys.argv[2:]))
    except (ValueError, KeyError, IndexError, OSError, subprocess.SubprocessError) as error:
        print("Evidence unavailable or failed: "+str(error).replace("\n", " "))
        sys.exit(1)
