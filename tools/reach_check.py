#!/usr/bin/env python3
"""Reachability check for the Android app on a phone connected with adb.

Reads the view tree with `uiautomator dump` and answers one question: can every
control on the open screen be reached and operated? A control is reachable when,
at some scroll position, it lies completely inside the visible window and not
under the status bar or the navigation bar.

Usage:
  python tools/reach_check.py check [--expect TEXT ...]    check the screen that is open now
  python tools/reach_check.py drive [--cases NAME ...] [--screens NAME ...] [--out FILE]
                                                            run the matrix over tools/reach_screens.json
  python tools/reach_check.py dump                          print the clickable nodes of the open screen

Safety: the driver only taps navigation labels listed in reach_screens.json, refuses
labels on the deny list (send, delete, backup, account ...), never sends a message,
never uninstalls anything and ALWAYS restores wm size, wm density and font_scale
(1.1, the phone's normal value) in a finally block.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

sys.stdout.reconfigure(encoding="utf-8")

SERIAL = os.environ.get("MAARSE_PHONE", "192.168.20.124:5555")
PACKAGE = "com.nullkit.dk.maarse"
ACTIVITY = PACKAGE + "/dk.maarse.app.MainActivity"
NORMAL_FONT = "1.1"
HERE = os.path.dirname(os.path.abspath(__file__))
DENY = re.compile(r"send|delete|remove|erase|wipe|backup|account|profil|slet|fjern|sikkerhedskopi|reset|forget|leave|give up|log out|uninstall", re.I)

# The test matrix of docs/design/responsive-plan.md: (name, width dp, height dp, font scale).
CASES = [
    ("small-320x568-f1.0", 320, 568, "1.0"),
    ("compact-360x640-f1.3", 360, 640, "1.3"),
    ("s25-360x780-f1.0", 360, 780, "1.0"),
    ("s25-360x780-f1.15", 360, 780, "1.15"),
    ("tall-412x915-f1.0", 412, 915, "1.0"),
    ("tall-412x915-f2.0", 412, 915, "2.0"),
    ("landscape-780x360-f1.0", 780, 360, "1.0"),
    ("split-360x400-f1.0", 360, 400, "1.0"),
]


def adb(*args, check=True, timeout=60):
    r = subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError("adb %s failed: %s" % (" ".join(args), r.stderr.decode(errors="replace")))
    return r.stdout.decode("utf-8", errors="replace")


def shell(cmd, **kw):
    return adb("shell", cmd, **kw)


def foreground():
    out = shell("dumpsys window | grep mCurrentFocus")
    return out.strip()


def require_app_foreground():
    f = foreground()
    if PACKAGE not in f:
        raise RuntimeError("the app is not in the foreground: " + f)


class Node:
    def __init__(self, e):
        self.cls = e.get("class", "")
        self.text = e.get("text", "")
        self.desc = e.get("content-desc", "")
        self.clickable = e.get("clickable") == "true"
        self.focusable = e.get("focusable") == "true"
        self.scrollable = e.get("scrollable") == "true"
        self.enabled = e.get("enabled") == "true"
        self.pkg = e.get("package", "")
        m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", e.get("bounds", "[0,0][0,0]"))
        self.l, self.t, self.r, self.b = (int(x) for x in m.groups())

    @property
    def label(self):
        return self.text or self.desc or self.cls.split(".")[-1]

    @property
    def key(self):
        return (self.cls, self.text, self.desc, self.r - self.l, self.b - self.t)


def dump():
    shell("uiautomator dump /sdcard/reach.xml", check=False)
    xml = adb("exec-out", "cat", "/sdcard/reach.xml")
    root = ET.fromstring(xml[xml.index("<"):])
    nodes = []
    for e in root.iter("node"):
        n = Node(e)
        if not (n.text or n.desc):
            # A clickable container is named by the first text or description inside it.
            for c in e.iter("node"):
                t = c.get("text") or c.get("content-desc")
                if t:
                    n.desc = t
                    break
        nodes.append(n)
    return nodes


def display_size():
    out = shell("wm size")
    m = re.findall(r"(\d+)x(\d+)", out)
    w, h = (int(x) for x in m[-1])
    return w, h


def bar_heights(nodes, dpi_scale):
    """Height of the status bar and the navigation bar in px, from the system UI nodes of the dump or estimates."""
    status, nav = 0, 0
    w, h = display_size()
    for n in nodes:
        if n.pkg == "com.android.systemui":
            if n.t <= 0 and n.b < h * 0.2 and n.b > status:
                status = n.b
            if n.b >= h and n.t > h * 0.8:
                nav = max(nav, n.b - n.t)
    if status == 0:
        status = int(24 * dpi_scale)
    if nav == 0:
        nav = int(16 * dpi_scale)
    return status, nav


def density_scale():
    out = shell("wm density")
    d = [int(x) for x in re.findall(r"(\d+)", out)]
    return d[-1] / 160.0


def ime_top(nodes, h):
    """Top edge of the keyboard if one is open: windows of other packages (not the system UI) that reach the bottom of the screen."""
    tops = [n.t for n in nodes if n.pkg not in (PACKAGE, "com.android.systemui", "") and n.t > h * 0.25 and n.b >= h * 0.9 and (n.r - n.l) > 0]
    return min(tops) if tops else h


def app_nodes(nodes):
    return [n for n in nodes if n.pkg == PACKAGE]


def controls(nodes):
    return [n for n in app_nodes(nodes) if (n.clickable or n.focusable and n.cls.endswith(("EditText", "Button", "CheckBox", "Switch"))) and n.enabled and (n.r - n.l) > 0 and (n.b - n.t) > 0]


SIDE_SWIPES = False  # retry mode: swipe in the free side margin of a narrow board
EDGE_SWIPES = False  # set per screen: swipe from the very top or bottom of the page, where a board does not catch the finger


def swipe(w, h, up, x=0.5, region=None):
    """Swipe vertically. [region] is (l, t, r, b) of the scrollable area to swipe in; default the middle of the screen."""
    if region:
        l, t, r, bt = region
        x0 = (l + r) // 2 if x == 0.5 else int(l + (r - l) * x)
        y_hi, y_lo = int(t + (bt - t) * 0.70), int(t + (bt - t) * 0.30)
        if EDGE_SWIPES and (w > h or SIDE_SWIPES):
            x0 = int(l + (r - l) * 0.08)  # lying down, the board is in the middle: swipe in the free side margin
        elif EDGE_SWIPES:
            # A drag that starts on a game board pans or moves a piece: start the finger in the margins above or below it.
            bt = bt - 150 if bt >= h - 5 else bt  # stay above the navigation bar
            y1, y2 = (int(t + (bt - t) * 0.97), int(t + (bt - t) * 0.57)) if up else (int(t + (bt - t) * 0.03), int(t + (bt - t) * 0.43))
            shell("input swipe %d %d %d %d 250" % (x0, y1, x0, y2))
            time.sleep(0.45)
            return
    else:
        x0 = int(w * x)
        y_hi, y_lo = int(h * 0.70), int(h * 0.30)
    y1, y2 = (y_hi, y_lo) if up else (y_lo, y_hi)
    shell("input swipe %d %d %d %d 250" % (x0, y1, x0, y2))
    time.sleep(0.45)


def scroll_regions(nodes, w, h):
    """Scrollable areas of the app window that are big enough to be a page or a pane (a list next to a detail pane gives two)."""
    regs = []
    for n in app_nodes(nodes):
        if n.scrollable and (n.r - n.l) >= 0.25 * w and (n.b - n.t) >= 0.25 * h:
            regs.append((n.l, max(n.t, 0), min(n.r, w), min(n.b, h)))
    out = []
    for r in sorted(set(regs)):
        if not any(o[0] <= r[0] and o[1] <= r[1] and o[2] >= r[2] and o[3] >= r[3] and o != r for o in regs):
            out.append(r)  # innermost duplicates of a container are not separate regions
    top = ime_top(nodes, h)
    if top < h:  # the keyboard is open: a swipe across it would type letters
        out = [(l, t, r, min(b, top - 5)) for (l, t, r, b) in out] or [(0, 0, w, top - 5)]
    return out or [None]


def signature(nodes):
    return tuple(sorted((n.key, n.t) for n in app_nodes(nodes) if n.clickable))


def check_open_screen(expect=(), swipe_x=0.5, max_swipes=14):
    """Sweep the open screen from the top to the end and report. Returns a dict."""
    require_app_foreground()
    w, h = display_size()
    scale = density_scale()
    seen = {}      # key -> best (fully reachable?) bool
    seen_label = {}
    scrolled = False
    first = dump()
    status, nav = bar_heights(first, scale)
    top_ok, bot_ok = status, h - nav

    def record(nodes):
        bot_ok = min(h - nav, ime_top(nodes, h))  # the keyboard, when open, is a bar too
        for n in controls(nodes):
            if (n.r - n.l) * (n.b - n.t) >= 0.9 * w * h:
                continue  # a scrim or the whole screen as one touch target (a sheet's "close" area) is not a control
            inside = n.l >= 0 and n.r <= w and n.t >= top_ok - 2 and n.b <= bot_ok + 2
            seen[n.key] = seen.get(n.key, False) or inside
            seen_label[n.key] = n.label
        for n in app_nodes(nodes):
            if n.text:
                seen_label.setdefault(("text", n.text), n.text)

    seen_all_text = set()
    kb = keyboard_shown()
    regions = [] if kb else scroll_regions(first, w, h)  # never swipe with the keyboard open: it types letters
    if kb:
        record(first)
        seen_all_text |= {n.text for n in app_nodes(first) if n.text} | {n.desc for n in app_nodes(first) if n.desc}
    for region in regions:
        # Back to the top first (a screen that was left half scrolled).
        prev = signature(first)
        for _ in range(max_swipes):
            swipe(w, h, up=False, x=swipe_x, region=region)
            cur = dump()
            if signature(cur) == prev:
                break
            prev = signature(cur)
        nodes = dump()
        record(nodes)
        seen_all_text |= {n.text for n in app_nodes(nodes) if n.text} | {n.desc for n in app_nodes(nodes) if n.desc}
        for _ in range(max_swipes):
            before = signature(nodes)
            swipe(w, h, up=True, x=swipe_x, region=region)
            nodes = dump()
            if signature(nodes) == before:
                break
            scrolled = True
            record(nodes)
            seen_all_text |= {n.text for n in app_nodes(nodes) if n.text} | {n.desc for n in app_nodes(nodes) if n.desc}
        first = nodes
    unreachable = sorted({seen_label[k] for k, ok in seen.items() if not ok})
    missing = [e for e in expect if not any(e.lower() in t.lower() for t in seen_all_text)]
    # A screen the app is no longer on is no result.
    require_app_foreground()
    global SIDE_SWIPES
    if EDGE_SWIPES and not scrolled and not SIDE_SWIPES and (unreachable or missing):
        SIDE_SWIPES = True
        try:
            return check_open_screen(expect, swipe_x, max_swipes)
        finally:
            SIDE_SWIPES = False
    verdict = "unreachable" if (unreachable or missing) else ("scrolls" if scrolled else "fits")
    return {"verdict": verdict, "unreachable": unreachable, "missing_expected": missing, "controls": len(seen), "scrolled": scrolled,
            "window": [w, h], "bars_px": [status, nav]}


TABS = ["Chats", "Kort", "Udforsk", "Dig"]


def find_node(nodes, label):
    c = [n for n in app_nodes(nodes) if (n.text == label or n.desc == label) and n.r > n.l and n.b > n.t]
    c.sort(key=lambda n: (not n.clickable, -n.t))
    return c[0] if c else None


def keyboard_shown():
    return "mInputShown=true" in shell("dumpsys input_method | grep mInputShown", check=False)


def tap_text(label):
    """Tap a navigation label. If it is not on screen, scroll to the top and then down (swipes only) until it shows."""
    if DENY.search(label):
        raise RuntimeError("refusing to tap a label on the deny list: " + label)
    w, h = display_size()

    def find(nodes):
        found = [n for n in app_nodes(nodes) if n.text == label or n.desc == label]
        found.sort(key=lambda n: (not n.clickable, -n.t))  # clickable first, the lowest one (the tab bar) before a heading
        found = [n for n in found if n.r > n.l and n.b > n.t and n.t >= 0 and n.b <= h - 40 and n.r <= w]  # fully on screen, and really placed (some nodes report 0,0,0,0)
        return found[0] if found else None

    def press(n):
        shell("input tap %d %d" % ((n.l + n.r) // 2, (n.t + n.b) // 2))
        time.sleep(1.0)

    nodes = dump()
    n = find(nodes)
    if n:
        return press(n)
    if label in TABS:
        # The navigation rail of a wide or short window may report no bounds for one item; extrapolate from the others.
        pos = {t: find_node(nodes, t) for t in TABS}
        known = [(TABS.index(t), x) for t, x in pos.items() if x is not None and x.clickable]
        if len(known) >= 2:
            (i0, a), (i1, b) = known[0], known[1]
            step_y = ((b.t + b.b) - (a.t + a.b)) / 2 / (i1 - i0)
            y = (a.t + a.b) / 2 + step_y * (TABS.index(label) - i0)
            x = (a.l + a.r) // 2
            if 0 < y < h - 40:
                shell("input tap %d %d" % (x, int(y)))
                time.sleep(1.0)
                return
    for region in scroll_regions(nodes, w, h):
        for up in (False, True):  # first to the top (finger down), then down through the page
            last = signature(nodes)
            for _ in range(10):
                swipe(w, h, up=up, region=region)
                nodes = dump()
                n = find(nodes)
                if n:
                    return press(n)
                sig = signature(nodes)
                if sig == last:
                    break
                last = sig
    raise RuntimeError("label not found on screen: " + label)


def go_home():
    shell("am start -n " + ACTIVITY)
    time.sleep(1.2)
    for _ in range(6):
        shell("input keyevent KEYCODE_BACK")
        time.sleep(0.5)
        if PACKAGE not in foreground():
            shell("am start -n " + ACTIVITY)
            time.sleep(1.2)
            break


def run_steps(steps):
    for s in steps:
        require_app_foreground()
        if "tap" in s:
            tap_text(s["tap"])
        elif "back" in s:
            shell("input keyevent KEYCODE_BACK")
            time.sleep(0.8)
        elif "wait" in s:
            time.sleep(float(s["wait"]))
        else:
            raise RuntimeError("unknown step: %r" % (s,))


def set_case(w_dp, h_dp, font, base_dpi=420):
    # Window size in dp is wanted: pick a density, then a pixel size that gives that many dp.
    dpi = base_dpi
    shell("wm density %d" % dpi)
    shell("wm size %dx%d" % (int(w_dp * dpi / 160), int(h_dp * dpi / 160)))
    shell("settings put system font_scale %s" % font)
    time.sleep(2.5)


def restore():
    shell("wm size reset", check=False)
    shell("wm density reset", check=False)
    shell("settings put system font_scale " + NORMAL_FONT, check=False)


def screenshot(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    r = subprocess.run(["adb", "-s", SERIAL, "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    with open(path, "wb") as f:
        f.write(r.stdout)


def drive(case_names, screen_names, out, shots=""):
    with open(os.path.join(HERE, "reach_screens.json"), encoding="utf-8-sig") as f:
        screens = json.load(f)["screens"]
    cases = [c for c in CASES if not case_names or c[0] in case_names]
    screens = [s for s in screens if not screen_names or s["name"] in screen_names]
    results = []
    try:
        for (cname, w, h, font) in cases:
            set_case(w, h, font)
            for s in screens:
                row = {"case": cname, "screen": s["name"]}
                try:
                    go_home()
                    run_steps(s.get("steps", []))
                    global EDGE_SWIPES
                    EDGE_SWIPES = bool(s.get("edge_swipes"))
                    r = check_open_screen(s.get("expect", []), s.get("swipe_x", 0.5))
                    row.update(r)
                    if shots:
                        screenshot(os.path.join(shots, re.sub(r"[^A-Za-z0-9.-]+", "_", cname + "__" + s["name"]) + ".png"))
                except Exception as ex:  # report and carry on with the next screen
                    row.update({"verdict": "error", "error": str(ex)})
                print("%-26s %-28s %s %s" % (cname, s["name"], row["verdict"], row.get("unreachable", "") or row.get("error", "") or row.get("missing_expected", "")), flush=True)
                results.append(row)
                if out:
                    with open(out, "w", encoding="utf-8") as f:
                        json.dump(results, f, indent=1, ensure_ascii=False)
    finally:
        restore()
        try:
            go_home()
        except Exception:
            pass
    return results


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("check"); c.add_argument("--expect", nargs="*", default=[]); c.add_argument("--swipe-x", type=float, default=0.5)
    sub.add_parser("dump")
    d = sub.add_parser("drive"); d.add_argument("--cases", nargs="*", default=[]); d.add_argument("--screens", nargs="*", default=[]); d.add_argument("--out", default=""); d.add_argument("--shots", default="", help="folder for a screenshot of each screen (end of the sweep)")
    a = ap.parse_args()
    adb("connect", SERIAL, check=False)
    if a.cmd == "dump":
        for n in controls(dump()):
            print(n.l, n.t, n.r, n.b, n.label)
    elif a.cmd == "check":
        r = check_open_screen(a.expect, a.swipe_x)
        print(json.dumps(r, indent=1, ensure_ascii=False))
        sys.exit(1 if r["verdict"] == "unreachable" else 0)
    else:
        res = drive(a.cases, a.screens, a.out, a.shots)
        bad = [r for r in res if r["verdict"] in ("unreachable", "error")]
        print("done: %d checks, %d unreachable or failed" % (len(res), len(bad)))
        sys.exit(1 if any(r["verdict"] == "unreachable" for r in res) else 0)


if __name__ == "__main__":
    main()
