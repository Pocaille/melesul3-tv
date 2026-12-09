#!/usr/bin/env python3
"""Helpers of scripts/soak.sh (T13). Exit 0 = criterion met, 1 = not met; one line of evidence on stdout.

  boot LOGCAT PKG             logcat -v monotonic of a boot: s since kernel start of the player's Displayed,
                              first background ready ("switch to"), first background fully visible
  after LOGCAT MARK           same, counted from the last `log -t SoakMark MARK` line of the log
  json FILE EXPR              EXPR (python, d = the JSON) is true
  valid-settings FILE         FILE is a JSON object with "schema" (what SettingsStore accepts as valid)
  luma PNG                    the capture is not black: max luma > 40 and mean > 4 (ffmpeg signalstats)
"""
import json
import re
import subprocess
import sys

LINE = re.compile(r"^\s*(\d+\.\d+)\s+\d+\s+\d+\s+\w\s+(.*)$")
READY = "MediaPlayer.Background: switch to "
VISIBLE = "MediaPlayer.Background: HTTP background visible"


def lines(path):
    out = []
    with open(path, errors="replace") as f:
        for raw in f:
            m = LINE.match(raw)
            if m:
                out.append((float(m.group(1)), m.group(2)))
    return out


def first(ls, needle, since):
    for t, msg in ls:
        if t >= since and needle in msg:
            return t, msg
    return None, None


def times(ls, since, pkg=None):
    res = {}
    if pkg:
        t, _ = first(ls, "ActivityManager: Displayed " + pkg, since)
        res["displayed"] = t
    t, msg = first(ls, READY, since)
    res["ready"] = t
    res["shown"] = msg.split(READY, 1)[1].split(":", 1)[0] if msg else None
    t, _ = first(ls, VISIBLE, since)
    res["visible"] = t
    safe = [m for tt, m in ls if tt >= since and "MediaPlayer.App: ready: safeMode=" in m]
    res["safeMode"] = safe[0].split("safeMode=", 1)[1].split()[0] if safe else None
    loads = [m.split("settings: ", 1)[1].split()[0] for tt, m in ls if tt >= since and "MediaPlayer.Settings: settings: " in m]
    res["settings"] = loads[0] if loads else None
    return res


def fmt(res, base=0.0):
    parts = []
    for k in ("displayed", "ready", "visible"):
        if k in res:
            parts.append("%s=%s" % (k, "none" if res[k] is None else "%.2f s" % (res[k] - base)))
    parts.append("shown=%s settings=%s safeMode=%s" % (res["shown"], res["settings"], res["safeMode"]))
    return " ".join(parts)


def main(a):
    cmd = a[0]
    if cmd == "boot":
        res = times(lines(a[1]), 0.0, a[2])
        print("since kernel start: " + fmt(res))
        return 0 if res["ready"] is not None and res["visible"] is not None else 1
    if cmd == "after":
        ls = lines(a[1])
        marks = [t for t, m in ls if m.startswith("SoakMark") and m.rstrip().endswith(a[2])]
        if not marks:
            print("mark %s not in the log" % a[2])
            return 1
        res = times(ls, marks[-1])
        print("after %s: %s" % (a[2], fmt(res, marks[-1])))
        return 0 if res["ready"] is not None and res["visible"] is not None else 1
    if cmd == "json":
        try:
            d = json.load(open(a[1]))
            ok = bool(eval(a[2], {"d": d}))
        except (OSError, ValueError, KeyError, TypeError, IndexError) as e:
            print("json: %s" % e)
            return 1
        print(a[2] + (" -> true" if ok else " -> false"))
        return 0 if ok else 1
    if cmd == "valid-settings":
        try:
            d = json.load(open(a[1]))
        except (OSError, ValueError) as e:
            print("not valid JSON: %s" % e)
            return 1
        ok = isinstance(d, dict) and "schema" in d
        print("valid JSON object, schema=%s" % (d.get("schema") if isinstance(d, dict) else None))
        return 0 if ok else 1
    if cmd == "luma":
        p = subprocess.run(["ffmpeg", "-v", "error", "-i", a[1], "-vf",
                            "signalstats,metadata=print:file=-", "-f", "null", "-"],
                           capture_output=True, text=True)
        st = dict(re.findall(r"lavfi\.signalstats\.(YAVG|YMAX)=([\d.]+)", p.stdout))
        if not st:
            print("no luma (capture unreadable): " + (p.stderr.strip()[-120:] or "empty"))
            return 1
        avg, mx = float(st["YAVG"]), float(st["YMAX"])
        print("luma mean %.1f max %.0f" % (avg, mx))
        return 0 if mx > 40 and avg > 4 else 1
    print("unknown command " + cmd)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
