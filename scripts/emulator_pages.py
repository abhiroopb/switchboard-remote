#!/usr/bin/env python3
"""Walks the bottom row, Later, Handled by day and Working on in the preview build, with its invented data only.

    python3 scripts/emulator_pages.py --apk app/build/outputs/apk/debug/app-debug.apk --out shots [--serial emulator-5554]

Each step reads the screen as Android describes it, and fails on what isn't there. It refuses anything but an emulator, so it
can never install over or tap on a real phone. Screenshots and results.json go to --out. Standard library only.
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import time
from pathlib import Path
from xml.etree import ElementTree

PKG = "app.pmosinbox.preview"
ACTIVITY = PKG + "/app.pmosinbox.MainActivity"
ROW = ["Today", "Later", "Handled", "CoS", "More"]
SERIAL: list[str] = []


def adb(*args: str, timeout: int = 120, binary: bool = False):
    r = subprocess.run(["adb", *SERIAL, *args], capture_output=True, timeout=timeout)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")


class Screen:
    def __init__(self) -> None:
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = adb("shell", "cat", "/sdcard/ui.xml")
        self.nodes = [n for n in ElementTree.fromstring(xml[xml.index("<"):]).iter("node") if n.get("package") == PKG] \
            if "<hierarchy" in xml and "<!" not in xml else []     # a real dump declares no document type: one that does is not read

    def find(self, words: str):
        """The last thing on screen whose text or description starts with these words."""
        rx = re.compile(re.escape(words) + r"(\W|$)")
        hits = [n for n in self.nodes if rx.match(n.get("text") or "") or rx.match(n.get("content-desc") or "")]
        return hits[-1] if hits else None

    def bar(self) -> list[str]:
        """The places in the bottom row, from left to right."""
        foot = max((box(n)[3] for n in self.nodes), default=0)
        seen = {}
        for name in [*ROW, "Working on", "Workers", "Nudges"]:
            n = next((n for n in self.nodes if re.match(re.escape(name) + r"(\W|$)", n.get("content-desc") or "")
                      and "true" in (n.get("clickable"), n.get("selected")) and box(n)[3] > foot * 0.9), None)
            if n is not None:
                seen[name] = box(n)[0]
        return sorted(seen, key=seen.get)


def box(n) -> tuple[int, int, int, int]:
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds") or "[0,0][0,0]"))
    return x1, y1, x2, y2


def wait(words: str, seconds: float = 12) -> Screen | None:
    end = time.monotonic() + seconds
    while True:
        s = Screen()
        if s.find(words) is not None:
            return s
        if time.monotonic() > end:
            return None


def tap(words: str, seconds: float = 12) -> bool:
    s = wait(words, seconds)
    if s is None:
        return False
    x1, y1, x2, y2 = box(s.find(words))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    return True


def swipe(up: bool = True) -> None:
    adb("shell", "input", "swipe", "540", *(("1700", "540", "700") if up else ("700", "540", "1700")), "500")
    time.sleep(0.6)


def scroll_to(words: str, most: int = 14) -> bool:
    for _ in range(most):
        n = Screen().find(words)
        if n is not None and box(n)[3] - box(n)[1] > 20:
            return True
        swipe()
    return False


def walk(shot, check) -> None:
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    s = wait("Today", 40)
    check("the row is Today, Later, Handled, CoS, More", s is not None and s.bar() == ROW, str(s and s.bar()))

    at = time.monotonic()
    check("Later opens", tap("Later") and (s := wait("No date")) is not None, f"{time.monotonic() - at:.1f}s")
    shot("later")
    check("a dated row says its day", s is not None and any(re.search(r"\bDue |see this again", (n.get("text") or n.get("content-desc") or "")) for n in s.nodes))
    check("Back on Later leaves the app, as on every place in the row", back_leaves())
    tap("Later")

    check("Handled opens by day", tap("Handled") and wait("Got it, all 29") is not None)
    shot("handled")
    check("a folded row opens in place", scroll_to("20 PM OS items closed") and tap("20 PM OS items closed") and wait("Showing the newest 10 of 20") is not None)
    shot("handled-open")
    sheet = tap("CoS question") and wait("Something else") is not None
    shot("handled-sheet")
    check("a row opens, and Back leaves the fold open", back_to("Showing the newest 10 of 20") and sheet)
    check("ten more, then all of them", scroll_to("Show 10 more") and tap("Show 10 more") and all_here())
    shot("handled-end")
    check("Close goes back to its heading", tap("Close") and (s := wait("20 PM OS items closed")) is not None)
    shot("handled-closed")
    check("Got it takes the day off", got_it())

    check("Working on is in More", tap("More") and wait("Working on") is not None)
    shot("more")
    check("Working on opens", tap("Working on") and wait("Jobs running") is not None)
    shot("working")
    check("what waits to start is there", scroll_to("Waiting to start") and tap("Waiting to start") and scroll_to("Show 8 more"))
    shot("working-queue")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    check("Back from Working on goes to Today", on_today())


def on_today() -> bool:
    end = time.monotonic() + 10
    while time.monotonic() < end:
        if any(re.match(r"Today(\W|$)", n.get("content-desc") or "") and n.get("selected") == "true" for n in Screen().nodes):
            return True
    return False


def back_to(words: str) -> bool:
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(1)
    s = wait(words)
    return s is not None and s.find("Something else") is None


def all_here() -> bool:
    """The last ten came: Close is at the end, with nothing more to show beside it."""
    time.sleep(2)
    if not scroll_to("Close"):
        return False
    s = Screen()
    return s.find("Close") is not None and s.find("Show 10 more") is None and s.find("Loading…") is None


def back_leaves() -> bool:
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(1.5)
    left = not Screen().nodes
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    return left and wait("Later", 20) is not None


def got_it() -> bool:
    for _ in range(12):
        swipe(up=False)
    time.sleep(3)                                    # the last pull down reads the page again
    if not tap("Got it, all 29"):
        return False
    end = time.monotonic() + 15                      # four seconds of Undo, then the page is read again
    while time.monotonic() < end:
        s = Screen()
        if s.nodes and s.find("Got it, all 29") is None:
            return True
    return False


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--apk", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--serial", default="")
    a = ap.parse_args()
    serial = a.serial or adb("get-serialno").strip()
    if not re.fullmatch(r"emulator-\d+", serial):
        raise SystemExit("no single emulator is attached: refusing to touch anything else")
    SERIAL.extend(["-s", serial])        # every later step goes to this one, even when it dies and a phone is plugged in
    if adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        raise SystemExit("not an emulator: refusing to touch a real device")
    a.out.mkdir(parents=True, exist_ok=True)
    results: list[dict[str, object]] = []

    def shot(name: str) -> None:
        (a.out / f"{len(list(a.out.glob('*.png'))) + 1:02d}-{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))

    def check(name: str, ok: bool, note: str = "") -> None:
        results.append({"step": name, "ok": bool(ok), "note": note})
        print("ok    " if ok else "FAILED", name, note, flush=True)
        if not ok:
            shot("failed")

    adb("uninstall", PKG)
    adb("install", "-r", "-g", str(a.apk), timeout=300)
    adb("logcat", "-c")
    adb("shell", "cmd", "uimode", "night", "yes")
    try:
        walk(shot, check)
    except (subprocess.TimeoutExpired, ElementTree.ParseError, ValueError) as e:
        check("the walk finished", False, str(e)[:200])
    check("no crash", PKG not in adb("logcat", "-d", "-b", "crash"))
    (a.out / "results.json").write_text(json.dumps(results, indent=1), encoding="utf-8")
    return 0 if all(r["ok"] for r in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
