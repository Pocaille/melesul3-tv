#!/usr/bin/env python3
"""Reactivity measurements of MELESUL3.TV on the box (HK1 Max), before / after a change.

Usage: scripts/measure-reactivity.py <label> [switch api idle menu start] [runs=3]
  switch  look changes by PATCH /api/settings and by playlist "next": time from the request seen by the
          player ("transition to") to the first image of the new look (fade in starts) and to the end of
          the fade; frames lost in the fade, compile time (log lines of the app).
  api     response time of the routes while a heavy shader runs (new connection per request, like the
          panel), 4 requests at once, and the frames the background missed meanwhile.
  idle    the same routes at the pace of the panel (a poll every 2 s, a click after a pause): the Wi-Fi
          chip of the box sleeps between two requests (power save) unless the app keeps it awake.
  menu    0000 under a heavy shader: key -> draw (app log) and key -> frame completed (gfxinfo), first
          open after an app start if `start` ran before, 24 arrow keys.
  start   am force-stop + am start: time to "ready", to the first image, to the end of the fade.
          Launches are kept 65 s apart (crash guard: a kill before 60 s counts as an early crash).
Results: ../logs/mp-react/<label>.json and a table on stdout. Settings are saved first and restored at
the end. The box is never rebooted. Env: BOX=192.168.1.50 ADB=... MP_TOOLS=~/Claude/tools (scripts/lib-adb.sh).
"""
import http.client, json, os, re, shutil, statistics, subprocess, sys, threading, time

BOX = os.environ.get("BOX", "192.168.1.50")
PKG = "com.pocaille.mediaplayer"
ACT = PKG + "/.MainActivity"
HEAVY = "eb-giygas.frag"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(os.path.dirname(ROOT), "logs", "mp-react")
os.environ["ANDROID_ADB_SERVER_PORT"] = os.environ.get("ADB_SERVER_PORT", "5038")


def find_adb():
    tools = os.environ.get("MP_TOOLS", os.path.expanduser("~/Claude/tools"))
    for c in (os.environ.get("ADB"), shutil.which("adb"), tools + "/platform-tools/adb", tools + "/android-sdk/platform-tools/adb"):
        if c and os.access(c, os.X_OK):
            return c
    sys.exit("adb not found (set ADB)")


ADB = find_adb()


def adb(*args, timeout=60):
    return subprocess.run([ADB, "-s", BOX + ":5555", *args], capture_output=True, text=True, timeout=timeout, stdin=subprocess.DEVNULL).stdout


def sh(cmd, timeout=120):
    return adb("shell", cmd, timeout=timeout)


class Api:
    def __init__(self):
        self.token = None

    def raw(self, method, path, body=None, timeout=10):
        """(seconds, status, bytes): one connection per request (the server closes each one)."""
        headers = {}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        t0 = time.perf_counter()
        c = http.client.HTTPConnection(BOX, 8080, timeout=timeout)
        try:
            c.request(method, path, body=data, headers=headers)
            r = c.getresponse()
            payload = r.read()
            return time.perf_counter() - t0, r.status, payload
        finally:
            c.close()

    def json(self, method, path, body=None):
        _, status, payload = self.raw(method, path, body)
        if status >= 300:
            raise RuntimeError("%s %s -> HTTP %d %s" % (method, path, status, payload[:200]))
        return json.loads(payload)

    def login(self, tries=40):
        for _ in range(tries):
            try:
                self.token = None
                self.token = self.json("POST", "/api/login", {"pin": "0000"})["token"]
                return
            except (OSError, RuntimeError, http.client.HTTPException):
                time.sleep(0.5)
        sys.exit("login failed")

    def state(self):
        return self.json("GET", "/api/state")

    def wait_shown(self, name, timeout=12.0):
        end = time.time() + timeout
        while time.time() < end:
            try:
                s = self.state()["state"]
                if s.get("ready") and s.get("background") == name and not s.get("transitioning"):
                    return True
            except (OSError, RuntimeError, http.client.HTTPException, ValueError):
                pass
            time.sleep(0.15)
        return False


LINE = re.compile(r"^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+([^:]+?)\s*:\s(.*)$")


def logcat():
    """[(seconds since boot, tag, message)] of the whole buffer (logcat -v monotonic = uptime clock)."""
    out = []
    for l in adb("logcat", "-d", "-v", "monotonic", timeout=60).splitlines():
        m = LINE.match(l)
        if m:
            out.append((float(m.group(1)), m.group(3), m.group(4)))
    return out


def summary(values, digits=0):
    v = sorted(values)
    if not v:
        return None
    r = lambda x: round(x, digits) if digits else int(round(x))
    return {"n": len(v), "median": r(statistics.median(v)), "p95": r(v[min(len(v) - 1, int(0.95 * len(v)))]), "max": r(v[-1]), "min": r(v[0])}


def show(title, s, unit="ms"):
    if s:
        print("  %-46s median %6s  p95 %6s  max %6s %s  (n=%d)" % (title, s["median"], s["p95"], s["max"], unit, s["n"]))
    else:
        print("  %-46s no data" % title)


# ---------------------------------------------------------------------------- switch

def parse_switches(lines):
    """One dict per finished transition."""
    res, cur = [], None
    for t, tag, msg in lines:
        if tag.endswith(".Background"):
            m = re.match(r"transition to (\S+) \((.*)\)", msg)
            if m:
                cur = {"to": m.group(1), "reason": m.group(2), "t0": t}
                continue
            m = re.match(r"switch to (\S+): ready in (\d+) ms", msg)
            if m and cur and cur["to"] == m.group(1):
                cur["readyMs"] = int(m.group(2)); cur["firstImageMs"] = round((t - cur["t0"]) * 1000)
                continue
            m = re.match(r"HTTP background visible: uptimeMs=\d+ file=(\S+)", msg)
            if m and cur and cur["to"] == m.group(1) and "firstImageMs" in cur:
                cur["totalMs"] = round((t - cur["t0"]) * 1000)
                res.append(cur)
                continue
        if tag.endswith(".ShaderRenderer"):
            m = re.match(r"fade (\S+): lost (\d+) frames, max gap ([\d.]+) ms, compile ([\d.]+) ms \(([^)]*)\)", msg)
            if m:
                for s in reversed(res):
                    if s["to"] == m.group(1) and "lost" not in s:
                        s.update(lost=int(m.group(2)), maxGapMs=float(m.group(3)), compileMs=float(m.group(4)), how=m.group(5))
                        break
    return res


def case_switch(api, result):
    names = ["default.frag", "castle-night.frag", "eb-giygas.frag", "noise-clouds.frag", "lava-cavern.frag", "mystify.scene",
             "plasma.frag", "eb-kraken.frag", "starfield.scene", "demo-plasma.frag", "eb-master-belch.frag", "default.frag"]
    api.json("PATCH", "/api/settings", {"background": {"mode": "shader", "shader": {"file": "plasma.frag"}}})
    api.wait_shown("plasma.frag"); time.sleep(1.5)
    adb("logcat", "-c")
    patch = []
    for n in names:
        dt, status, _ = api.raw("PATCH", "/api/settings", {"background": {"shader": {"file": n}}})
        patch.append(dt * 1000)
        if not api.wait_shown(n):
            print("  !! %s not shown in time" % n)
        time.sleep(1.2)   # the "fade" line comes with the first counted frame
    by_patch = parse_switches(logcat())
    # Playlist "next" (API action): same path as the remote and the timer.
    pl = result["saved"]["background"]["playlist"]["items"]
    api.json("PATCH", "/api/settings", {"background": {"mode": "playlist", "playlist": {"items": pl, "intervalSec": 600}}})
    time.sleep(4)
    adb("logcat", "-c")
    for _ in range(6):
        before = api.state()["state"].get("background")
        api.raw("POST", "/api/action", {"action": "next"})
        end = time.time() + 10
        while time.time() < end:
            s = api.state()["state"]
            if s.get("background") != before and not s.get("transitioning"):
                break
            time.sleep(0.15)
        time.sleep(1.2)
    by_next = parse_switches(logcat())
    api.json("PATCH", "/api/settings", {"background": {"mode": "shader", "shader": {"file": HEAVY}}})
    r = {"patchMs": summary(patch), "switches": by_patch, "next": by_next}
    for key, rows in (("settings", by_patch), ("next", by_next)):
        r[key + "FirstImageMs"] = summary([s["firstImageMs"] for s in rows])
        r[key + "TotalMs"] = summary([s["totalMs"] for s in rows])
        r[key + "ReadyMs"] = summary([s["readyMs"] for s in rows])
        r[key + "Lost"] = summary([s["lost"] for s in rows if "lost" in s])
        r[key + "CompileMs"] = summary([s["compileMs"] for s in rows if "compileMs" in s], 1)
    result["switch"] = r
    print("== switch (fade %s ms each way) ==" % result["saved"]["background"]["playlist"]["fadeMs"])
    show("PATCH /api/settings response", r["patchMs"])
    for key in ("settings", "next"):
        show(key + ": choice -> first image (fade in starts)", r[key + "FirstImageMs"])
        show(key + ": load + compile + 2 frames (in the black)", r[key + "ReadyMs"])
        show(key + ": choice -> fully visible", r[key + "TotalMs"])
        show(key + ": frames lost per transition", r[key + "Lost"], "frames")
        show(key + ": compile", r[key + "CompileMs"])


# ---------------------------------------------------------------------------- api

def case_api(api, result):
    api.json("PATCH", "/api/settings", {"background": {"mode": "shader", "shader": {"file": HEAVY}}})
    api.wait_shown(HEAVY); time.sleep(6)
    routes = [("GET", "/api/state", None), ("GET", "/api/library", None), ("GET", "/api/stats", None), ("GET", "/", None),
              ("GET", "/app.js", None), ("GET", "/api/logs?tail=200", None), ("PATCH", "/api/settings", {"text": {"opacity": result["saved"]["text"]["opacity"]}})]
    before = api.json("GET", "/api/stats")
    r = {"routes": {}}
    print("== api (heavy shader %s on screen) ==" % HEAVY)
    for method, path, body in routes:
        times, size = [], 0
        for _ in range(25):
            dt, status, payload = api.raw(method, path, body)
            if status < 300:
                times.append(dt * 1000); size = len(payload)
            time.sleep(0.02)
        s = summary(times, 1)
        r["routes"][method + " " + path] = dict(s or {}, bytes=size)
        show("%s %s (%d bytes)" % (method, path, size), s)
    # The panel polls: 4 requests at once (the server has 4 workers).
    times, errors = [], [0]
    def worker():
        for _ in range(10):
            try:
                dt, status, _ = api.raw("GET", "/api/state")
                times.append(dt * 1000)
            except (OSError, http.client.HTTPException):
                errors[0] += 1
    th = [threading.Thread(target=worker) for _ in range(4)]
    [t.start() for t in th]; [t.join() for t in th]
    r["state4"] = summary(times, 1); r["state4Errors"] = errors[0]
    show("GET /api/state, 4 at once (errors %d)" % errors[0], r["state4"])
    dt, status, payload = api.raw("GET", "/api/screenshot", timeout=30)
    r["screenshotMs"] = round(dt * 1000); r["screenshotBytes"] = len(payload); r["screenshotStatus"] = status
    print("  %-46s %d ms (HTTP %d, %d bytes)" % ("GET /api/screenshot", r["screenshotMs"], status, len(payload)))
    after = api.json("GET", "/api/stats")
    if before.get("frames") is not None and after.get("frames") is not None and after["frames"] >= before["frames"]:
        r["framesDuring"] = after["frames"] - before["frames"]; r["missedDuring"] = after["missed"] - before["missed"]
        print("  background meanwhile: %d frames, %d missed (step %s)" % (r["framesDuring"], r["missedDuring"], after.get("step")))
    result["api"] = r


def case_idle(api, result):
    """The panel polls every 2 s and a click comes after a pause: the Wi-Fi chip of the box has gone to sleep."""
    time.sleep(12)   # longer than the keep-awake of the app after the last request
    first = api.raw("GET", "/api/stats")[0] * 1000
    polls, patches = [], []
    for _ in range(12):
        time.sleep(2.0)
        polls.append(api.raw("GET", "/api/state")[0] * 1000)
    for i in range(8):
        time.sleep(1.5)
        patches.append(api.raw("PATCH", "/api/settings", {"text": {"opacity": 0.9 if i % 2 == 0 else result["saved"]["text"]["opacity"]}})[0] * 1000)
    r = {"firstAfterIdleMs": round(first), "pollMs": summary(polls), "patchMs": summary(patches)}
    result["idle"] = r
    print("== idle (requests spaced like the panel: Wi-Fi power save of the box) ==")
    print("  %-46s %d ms" % ("first request after 12 s of silence", r["firstAfterIdleMs"]))
    show("GET /api/state every 2 s", r["pollMs"])
    show("PATCH /api/settings every 1.5 s (a click)", r["patchMs"])


# ---------------------------------------------------------------------------- menu

def gfx_frames():
    """[(intendedVsync, drawStart, frameCompleted)] in ns, every window of the app."""
    rows, cols = [], None
    for l in sh("dumpsys gfxinfo %s framestats" % PKG).splitlines():
        p = l.strip().rstrip(",").split(",")
        if p and p[0] == "Flags":
            cols = {n: i for i, n in enumerate(p)}
        elif cols and len(p) >= len(cols) and p[0].isdigit():
            try:
                rows.append((int(p[cols["IntendedVsync"]]), int(p[cols["DrawStart"]]), int(p[cols["FrameCompleted"]])))
            except ValueError:
                pass
    return rows


def menu_round(keys):
    """Sends the keys one `input` process each (about 0.7 s apart); (draw latencies, key -> frame completed)."""
    adb("logcat", "-c"); sh("dumpsys gfxinfo %s reset" % PKG)
    sh("for k in %s; do input keyevent $k; done" % " ".join(keys), timeout=180)
    time.sleep(0.3)
    frames = gfx_frames()
    draws, done = [], []
    for t, tag, msg in logcat():
        m = re.match(r"menu drawn: uptimeMs=(\d+) latencyMs=(-?\d+) keys=(\d+)", msg) if tag.endswith(".RemoteMenu") else None
        if not m:
            continue
        at, lat = int(m.group(1)) * 1_000_000, int(m.group(2))
        draws.append(lat)
        f = [x for x in frames if x[0] - 2_000_000 <= at <= x[2] + 1_000_000]
        if f:
            done.append(lat + (f[-1][2] - at) / 1e6)
    return draws, done


def case_menu(api, result):
    api.json("PATCH", "/api/settings", {"background": {"mode": "shader", "shader": {"file": HEAVY}}})
    api.wait_shown(HEAVY); time.sleep(3)
    sh("input keyevent 4 4")
    code = ["8", "8", "10", "14"]   # 1 1 3 7
    r = {}
    print("== menu (heavy shader %s on screen) ==" % HEAVY)
    d, f = menu_round(code)
    r["openFirstDrawMs"] = d[-1] if d else None; r["openFirstDoneMs"] = round(f[-1]) if f else None
    print("  %-46s draw %s ms, frame completed %s ms" % ("open (4th digit -> menu), first of this run", r["openFirstDrawMs"], r["openFirstDoneMs"]))
    time.sleep(1.5)   # menu budget: the background may step down right after the open
    d, f = menu_round(["20"] * 12 + ["19"] * 12)
    r["arrowDrawMs"] = summary(d); r["arrowDoneMs"] = summary(f)
    show("arrow key -> draw submitted (app log)", r["arrowDrawMs"])
    show("arrow key -> frame completed (gfxinfo)", r["arrowDoneMs"])
    # Burst: 12 arrows from one process (a held key or a fast thumb).
    adb("logcat", "-c")
    sh("input keyevent " + " ".join(["20"] * 6 + ["19"] * 6))
    time.sleep(0.3)
    burst = [int(m.group(1)) for _, tag, msg in logcat() if tag.endswith(".RemoteMenu") for m in [re.match(r"menu drawn: uptimeMs=\d+ latencyMs=(-?\d+)", msg)] if m]
    r["burstDrawMs"] = summary(burst)
    show("12 arrows in a burst -> draw", r["burstDrawMs"])
    sh("input keyevent 4 4"); time.sleep(1.0)
    opens_d, opens_f = [], []
    for _ in range(4):
        d, f = menu_round(code)
        if d: opens_d.append(d[-1])
        if f: opens_f.append(f[-1])
        sh("input keyevent 4 4"); time.sleep(1.2)
    r["openDrawMs"] = summary(opens_d); r["openDoneMs"] = summary(opens_f)
    show("open again -> draw submitted", r["openDrawMs"])
    show("open again -> frame completed", r["openDoneMs"])
    result["menu"] = r


# ---------------------------------------------------------------------------- start

def app_age_s():
    pid = sh("pidof " + PKG).strip()
    if not pid:
        return 1e9
    out = sh("cat /proc/uptime; cat /proc/%s/stat" % pid.split()[0]).split("\n")
    try:
        up = float(out[0].split()[0]); start = int(out[1].rsplit(")", 1)[1].split()[19]) / 100.0
        return up - start
    except (ValueError, IndexError):
        return 0.0


def case_start(api, result, runs):
    api.json("PATCH", "/api/settings", {"background": {"mode": "shader", "shader": {"file": HEAVY}}})
    api.wait_shown(HEAVY); time.sleep(2)   # settings are saved 500 ms after a change
    rows = []
    for i in range(runs):
        age = app_age_s()
        if age < 65:
            time.sleep(65 - age)
        sh("am force-stop " + PKG); time.sleep(1.0)
        adb("logcat", "-c")
        sh("am start -W -n " + ACT, timeout=60)
        api.login(); api.wait_shown(HEAVY, 20); time.sleep(1.0)
        row, t0 = {}, None
        for t, tag, msg in logcat():
            if t0 is None and tag == "ActivityManager" and msg.startswith("START") and PKG in msg:
                t0 = t
            if t0 is None:
                continue
            ms = round((t - t0) * 1000)
            if tag == "ActivityManager" and msg.startswith("Start proc") and PKG in msg: row.setdefault("procMs", ms)
            elif tag == "ActivityManager" and msg.startswith("Displayed " + PKG):
                row.setdefault("displayedMs", ms)
            elif tag.endswith(".App") and msg.startswith("ready:"): row.setdefault("readyMs", ms)
            elif tag.endswith(".Http") and "listening" in msg: row.setdefault("httpMs", ms)
            elif tag.endswith(".Background") and msg.startswith("show shader"): row.setdefault("showMs", ms)
            elif tag.endswith(".Background") and msg.startswith("switch to"): row.setdefault("firstImageMs", ms)
            elif tag.endswith(".Background") and msg.startswith("HTTP background visible"): row.setdefault("visibleMs", ms)
        rows.append(row)
        print("  run %d: %s" % (i + 1, row))
    r = {"runs": rows}
    for k in ("procMs", "readyMs", "httpMs", "showMs", "firstImageMs", "visibleMs"):
        r[k] = summary([x[k] for x in rows if k in x])
    result["start"] = r
    print("== start (am force-stop, am start; ms after the START of the activity) ==")
    show("process started", r["procMs"]); show("HTTP listening", r["httpMs"])
    show("first image (fade in starts)", r["firstImageMs"]); show("fully visible", r["visibleMs"])


def main():
    args = sys.argv[1:]
    if not args:
        sys.exit(__doc__)
    label = args[0]
    runs = next((int(a.split("=")[1]) for a in args if a.startswith("runs=")), 3)
    cases = [a for a in args[1:] if "=" not in a] or ["switch", "api", "idle", "menu", "start"]
    os.makedirs(OUT, exist_ok=True)
    subprocess.run([ADB, "connect", BOX + ":5555"], capture_output=True, timeout=20)
    api = Api(); api.login()
    st = api.state()
    result = {"label": label, "version": st["state"].get("version"), "date": time.strftime("%Y-%m-%d %H:%M"), "saved": st["settings"]}
    print("measure-reactivity %s: APK %s, cases %s" % (label, result["version"], " ".join(cases)))
    try:
        for c in cases:
            {"switch": case_switch, "api": case_api, "menu": case_menu, "idle": case_idle}.get(c, lambda a, r: case_start(a, r, runs))(api, result)
    finally:
        try:
            sh("input keyevent 4 4")
            api.login(5)
            api.json("PATCH", "/api/settings", {k: st["settings"][k] for k in ("background", "render", "text", "image", "debug")})
            print("settings restored (mode %s)" % st["settings"]["background"]["mode"])
        except Exception as e:   # the report must say it: the box keeps the test settings
            print("!! settings NOT restored: %s" % e)
        path = os.path.join(OUT, label + ".json")
        with open(path, "w") as f:
            json.dump(result, f, indent=1)
        print("written: " + path)


if __name__ == "__main__":
    main()
