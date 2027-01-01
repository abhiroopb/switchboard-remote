#!/usr/bin/env python3
"""Walks the bottom row, the cards and their swipes, Errors, Later, Handled by day, Drafts and More in the preview build, dark and
light, with its invented data only.

    python3 scripts/emulator_pages.py --apk app/build/outputs/apk/debug/app-debug.apk --out shots [--serial emulator-5554] [--short]

Each step reads the screen as Android describes it, and fails on what isn't there. It refuses anything but an emulator, so it
can never install over or tap on a real phone. --short only proves that the app can be seen and that three cards open. Screenshots and results.json go to --out. Standard library only.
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
# Google's own apps that start with the emulator and that no step uses. Chrome is only stopped: a page view may come from it.
NOT_USED = ["googlequicksearchbox", "apps.messaging", "as", "apps.photos", "apps.maps", "youtube", "apps.wellbeing", "gm", "calendar"]


def adb(*args: str, timeout: int = 120, binary: bool = False):
    r = subprocess.run(["adb", *SERIAL, *args], capture_output=True, timeout=timeout)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")


class Screen:
    def __init__(self) -> None:
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = adb("shell", "cat", "/sdcard/ui.xml")
        every = list(ElementTree.fromstring(xml[xml.index("<"):]).iter("node")) \
            if "<hierarchy" in xml and "<!" not in xml else []     # a real dump declares no document type: one that does is not read
        self.nodes = [n for n in every if n.get("package") == PKG]
        self.box_buttons = [n for n in every if n.get("resource-id") in ("android:id/aerr_wait", "android:id/aerr_close")]

    def find(self, words: str):
        """The last thing on screen whose text or description starts with these words."""
        rx = re.compile(re.escape(words) + r"(\W|$)")
        hits = [n for n in self.nodes if rx.match(n.get("text") or "") or rx.match(n.get("content-desc") or "")]
        return hits[-1] if hits else None

    def bar(self) -> list[str]:
        """The places in the bottom row, from left to right."""
        foot = max((box(n)[3] for n in self.nodes), default=0)
        seen = {}
        for name in [*ROW, "Workers", "Nudges"]:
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


def drag_on(words: str) -> bool:
    """A finger put down on these words and moved up, as he scrolls: words that keep the touch for themselves hold the page still."""
    n = Screen().find(words)
    if n is None:
        return False
    x1, y1, x2, y2 = box(n)
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    adb("shell", "input", "swipe", str(x), str(y), str(x), str(max(150, y - 700)), "500")
    time.sleep(0.8)
    now = Screen().find(words)
    return now is None or box(now)[1] < y1 - 60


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
    check("Got it takes the day off", got_it(shot, check))

    check("More has no Working on and no Nudges", tap("More") and (s := wait("Workers")) is not None and s.find("Drafts") is not None
          and s.find("Working on") is None and s.find("Nudges") is None)
    shot("more")
    check("Drafts opens with what is written", tap("Drafts") and wait("Reply to Pat about the shed") is not None)
    shot("drafts")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    restart("")
    check("Nudges is one line on Today, and it opens", scroll_to("Nudges handled 6 emails") and shot("nudges-line") is None and tap("Nudges handled 6 emails"))
    time.sleep(2)
    shot("nudges")
    cards(shot, check)
    unsent(shot, check)
    briefing(shot, check)


def restart(variant: str) -> Screen | None:
    """The app again from the start, with this set of invented cards."""
    adb("shell", "am", "force-stop", PKG)
    adb("shell", f"run-as {PKG} sh -c 'mkdir -p files; echo {variant} > files/today-variant'")
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    return wait("Today", 40)


def side(y: int, left: bool, ms: int = 260, mid=None, still: float = 0.7) -> None:
    """A sideways drag at this height. `mid` takes a picture while the finger is still down."""
    a, b = (940, 140) if left else (140, 940)
    if mid is None:
        adb("shell", "input", "swipe", str(a), str(y), str(b), str(y), str(ms))
    else:
        run = subprocess.Popen(["adb", *SERIAL, "shell", "input", "swipe", str(a), str(y), str(b), str(y), "4000"])
        time.sleep(2.2)
        mid()
        run.wait(timeout=30)
    time.sleep(still)


def row_y(words: str) -> int | None:
    n = Screen().find(words)
    return None if n is None else (box(n)[1] + box(n)[3]) // 2


def gone(words: str, seconds: float = 8) -> bool:
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        s = Screen()
        if s.nodes and s.find(words) is None:
            return True
    return False


def says(s: Screen | None, words: str) -> bool:
    return s is not None and any(words in ((n.get("text") or "") + " " + (n.get("content-desc") or "")) for n in s.nodes)


def press(s: Screen, words: str) -> bool:
    """A tap from a screen already read, with no second look first."""
    n = s.find(words)
    if n is None:
        return False
    x1, y1, x2, y2 = box(n)
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    return True


def back() -> None:
    """Back, and the app again if that left it: the steps after it are about the app."""
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(1)
    if not Screen().nodes:
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        wait("Later", 20)


def cards(shot, check) -> None:
    """Build 40: Errors, both swipes on a row, both on an open card, what a tap says, the messy card, and a card with no laptop."""
    lock, plan = "Lock the shed door controls", "Pick the watering plan for the north beds"
    s = restart("forty")
    check("Errors is at the top of To do", s is not None and (s := wait("Errors, 2")) is not None)
    shot("errors-line")
    check("it opens to its cards", tap("Errors, 2") and wait("The shed report didn't reach CoS") is not None)
    shot("errors")
    check("Try again takes one off", tap("Try again: The shed report didn't reach CoS") and gone("Try again: The shed report didn't reach CoS"))
    back()

    check("the row is there to swipe", scroll_to(lock))
    y = row_y(lock)
    if y is not None:
        side(y, left=True, mid=lambda: shot("swipe-drop"), still=0)
        s = wait("Undo", 5)
        undone = s is not None and press(s, "Undo")         # it stands for 4 seconds, so nothing comes before this tap
        check("left drops it, with Undo", s is not None and s.find(lock) is None)
        ok = undone and wait(lock) is not None
        check("Undo brings it back", ok)
        if not ok:
            restart("forty")        # one missed Undo costs one step, never the ones after it
            scroll_to(lock)
    y = row_y(lock)
    if y is not None:
        side(y, left=False, mid=lambda: shot("swipe-later"), still=0)
        s = wait("Change", 5)
        check("right saves it for later, with Change and Undo", s is not None and s.find("Undo") is not None and s.find(lock) is None)
        ok = s is not None and press(s, "Undo") and wait(lock) is not None
        check("Undo brings that back too", ok)
        if not ok:
            restart("forty")

    check("one by one opens the first card", tap("One by one") and (s := wait("Close")) is not None)
    s = Screen()
    place = next((n.get("text") for n in s.nodes if re.fullmatch(r"\d+ of \d+", n.get("text") or "")), None)
    check("it shows its place", place is not None and place.startswith("1 of"), str(place))
    shot("card-one")
    check("no Back to inbox, and nobody waits for an answer", not says(s, "Back to inbox") and not says(s, "Back to the Inbox") and not says(s, "waiting for your answer"))
    total = place.split(" of ")[1] if place else "0"
    side(1100, left=True, mid=lambda: shot("card-between"))
    check("left goes to the next card, and none was finished", wait(f"2 of {total}", 5) is not None)
    shot("card-two")
    side(1100, left=False)
    check("right goes back", wait(f"1 of {total}", 5) is not None)
    back()

    check("the step at the home computer opens", scroll_to(lock) and tap(lock) and (s := wait("Do it for me when I approve")) is not None)
    shot("home-computer")
    check("both ways are there, and its steps are a list", says(s, "Do it when I'm at my computer") and says(s, "2. "))
    back()
    check("the long card opens", scroll_to(plan) and tap(plan) and (s := wait("Close")) is not None)
    time.sleep(1.5)
    shot("messy-top")
    s = Screen()
    check("its table is a table", says(s, "Water a week") and not says(s, "--- |") and not says(s, "| Best for"))
    check("a drag that starts on its words scrolls it", drag_on("Water a week"))
    shot("messy-middle")
    check("its main choice is the main button", scroll_to("Pick Soak twice a week") or scroll_to("Soak twice a week"))
    shot("messy-end")
    back()

    label = "Print the return label for the garden chair"
    check("the return label opens", scroll_to(label) and tap(label) and (s := wait("Try again")) is not None)
    check("it has Later and Drop", scroll_to("Drop: take it off your list"))
    shot("return-label")
    if tap("Try again"):
        check("Try again closes the card at once, with Undo", (s := wait("Undo", 5)) is not None and s.find("Drop: take it off your list") is None)
        shot("after-a-tap")
        check("and it leaves To do", gone(label, 10))

    restart("offline")
    time.sleep(3)
    shot("offline-list")
    check("with no laptop a card opens whole", scroll_to(plan) and tap(plan) and wait("Close") is not None and says(Screen(), "Water a week"))
    shot("offline-card")

    order = "Your order from Fern and Kettle"
    restart("shown")
    check("an email with a sign-in code opens", scroll_to(order) and tap(order) and wait("Close") is not None)
    time.sleep(3)
    s = Screen()
    check("its words are all there", says(s, "QWJK-PLMN") and not says(s, "may hold a sign-in code"))
    shot("email-with-a-code")          # a picture at all: the page no longer blocks one


def unsent(shot, check) -> None:
    """Build 40: CoS messages that didn't send, as the last build left them."""
    restart("unsent")
    tap("CoS")
    check("the header counts them", wait("2 not sent", 15) is not None)
    first = "I left the shed key with Pat this morning"
    check("a tap goes to the first", tap("2 not sent") and (s := wait(first)) is not None)
    time.sleep(1)
    s = Screen()
    shot("not-sent")
    check("Send again and Delete are under it", s.find("Send again") is not None and s.find("Delete") is not None)
    if tap("Message CoS"):
        time.sleep(1.5)
        shot("not-sent-keyboard")
    check("Send again works with the keyboard open", tap("Send again") and wait("1 not sent", 10) is not None)
    back()
    if Screen().find("Delete") is None:              # no keyboard was up, so Back left the chat
        tap("CoS")
    check("Delete takes the other off", tap("Delete") and gone("Delete"))
    shot("not-sent-done")
    channels = adb("shell", "dumpsys", "notification")
    mine = next((x for x in channels.splitlines() if "prompts1" in x), "")
    check("Permission prompts has its own channel and sound", "android.resource://" in mine, mine.strip()[:160])


def briefing(shot, check, light: bool = False) -> None:
    """Build 40: the briefing's own page."""
    pre = "light-" if light else ""
    restart("briefing")
    line = "Evening briefing · 3 highlights"
    check(pre + "its line is under the title", wait(line, 15) is not None)
    shot(pre + "briefing-line")
    check(pre + "the line opens the page", tap(line) and wait("Was this Fern and Kettle sign-in yours?") is not None)
    time.sleep(1)
    s = Screen()
    shot(pre + "briefing")
    check(pre + "six places, and the app's own bar is away", s.find("CoS") is None and s.find("More") is None and all(s.find(w) is not None for w in ("Highlights", "Tomorrow", "Work completed today", "Handled", "Queued for later", "Everything else")))
    check(pre + "a tile opens its category", tap("Handled, 4") and wait("3 newsletters archived") is not None)
    tap("3 newsletters archived")
    time.sleep(1)
    shot(pre + "briefing-handled")
    if light:
        return
    y = row_y("Your parking details for tomorrow")
    if y is not None:
        side(y, left=True)
        check("left drops a card, with Undo", (s := wait("Undo", 6)) is not None and s.find("Your parking details for tomorrow") is None)
        shot("briefing-dropped")
        check("Undo brings it back", tap("Undo") and wait("Your parking details for tomorrow", 10) is not None)
    check("a card opens with its place", tap("Your parking details for tomorrow") and (s := wait("Handled · 1 of 4")) is not None)
    shot("briefing-card")
    back()
    check("Back goes to Today", (adb("shell", "input", "keyevent", "KEYCODE_BACK") or True) and wait("Later") is not None and Screen().bar() == ROW)
    check("More has Briefings", tap("More") and tap("Briefings") and wait("Evening briefing") is not None)
    check("Earlier lists the older ones", tap("Earlier") and wait("Earlier briefings") is not None)
    shot("briefing-earlier")


def look(shot, check) -> None:
    """The changed pages once more in the light look."""
    briefing(shot, check, light=True)
    s = restart("forty")
    check("light: Today", s is not None and wait("Errors, 2") is not None)
    shot("light-today")
    if tap("Errors, 2") and wait("Try again") is not None:
        shot("light-errors")
    back()
    for words, name in (("Lock the shed door controls", "home-computer"), ("Pick the watering plan for the north beds", "messy"), ("Print the return label for the garden chair", "return-label")):
        check("light: " + name, scroll_to(words) and tap(words) and wait("Close") is not None)
        time.sleep(1.5)
        shot("light-" + name)
        back()
    y = row_y("Print the return label for the garden chair")
    if y is not None:
        side(y, left=False, mid=lambda: shot("light-swipe-later"))
        tap("Undo", 5)
    tap("Later")
    time.sleep(2)
    shot("light-later")
    tap("More")
    if tap("Drafts") and wait("Reply to Pat about the shed") is not None:
        shot("light-drafts")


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
    for n in range(4):                               # a slow machine can still be loading them
        time.sleep(2)
        if scroll_to("Close", 14 if n == 0 else 3):
            s = Screen()
            if s.find("Close") is not None and s.find("Show 10 more") is None and s.find("Loading…") is None:
                return True
    return False


def back_leaves() -> bool:
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(1.5)
    left = not Screen().nodes
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    return left and wait("Later", 20) is not None


def got_it(shot, check) -> bool:
    for _ in range(12):
        swipe(up=False)
    time.sleep(3)                                    # the last pull down reads the page again
    if not tap("Got it, all 29"):
        return False
    check("the tap on Got it is taken, with Undo", wait("Undo", 3) is not None)     # apart from the save, so a lost tap has its own line
    shot("got-it-tapped")
    end = time.monotonic() + 15                      # four seconds of Undo, then the page is read again
    while time.monotonic() < end:
        s = Screen()
        if s.nodes and s.find("Got it, all 29") is None and s.find("Search handled") is not None:
            return True
    return False


def calm() -> None:
    """Their start-up is most of the load on a small machine, and it made every app stop responding."""
    for cmd in [["pm", "disable-user", "--user", "0", "com.google.android." + name] for name in NOT_USED] + [["am", "force-stop", "com.android.chrome"]]:
        try:
            adb("shell", *cmd, timeout=20)
        except subprocess.TimeoutExpired:
            print("no answer in time:", cmd[-1], flush=True)


def hangs() -> int | None:
    """How often Android ended this app because it stopped responding. None when Android gives no record."""
    told = adb("shell", "dumpsys", "activity", "exit-info", PKG)
    return len(re.findall(r"reason=6\b", told)) if PKG in told else None


def settled(most: int = 200) -> None:
    """Waits until Android has finished starting. Before that a tap can be lost and any app can stop responding."""
    end = time.monotonic() + most
    while time.monotonic() < end:
        load = adb("shell", "cat", "/proc/loadavg").split()
        if load and float(load[0]) < 3:
            break
        time.sleep(10)
    print("load", adb("shell", "cat", "/proc/loadavg").strip(), flush=True)


def boxes() -> list[str]:
    """The apps that Android has an "isn't responding" or "keeps stopping" box up about."""
    return sorted(set(re.findall(r"Application (?:Not Responding|Error): ([\w.:]+)", adb("shell", "dumpsys", "window", "windows"))))


def hide_boxes() -> None:
    """One of those boxes covered a whole run. Android reads the setting only when its look changes, so the look changes after it."""
    adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
    for night in ("no", "yes"):
        adb("shell", "cmd", "uimode", "night", night)


def close_boxes() -> None:
    """Closes a box that was up before they were hidden, with its own button: Back does nothing on one."""
    for _ in range(4):
        if not boxes():
            return
        for n in Screen().box_buttons[:1]:
            x1, y1, x2, y2 = box(n)
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
        time.sleep(2)


def in_front(shot) -> bool:
    """The app can be read."""
    for _ in range(3):
        try:
            close_boxes()
            adb("shell", "am", "start", "-n", ACTIVITY, timeout=30)
            if wait("Today", 60) is not None:
                return True
        except subprocess.TimeoutExpired:
            print("a slow start, tried again", flush=True)
        shot("not-in-front")
    return False


def short(shot, check) -> None:
    """Three cards on To do, each opened by one tap right after the one before it closed."""
    check("Today is there", restart("forty") is not None)
    for k, words in enumerate(("Lock the shed door controls", "Pick the watering plan for the north beds", "Print the return label for the garden chair"), 1):
        check(f"tap {k} opens its card", scroll_to(words) and tap(words) and wait("Close") is not None)
        shot(f"tap-{k}")
        back()
    check("no box from Android is up", not boxes(), ", ".join(boxes()))


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--apk", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--serial", default="")
    ap.add_argument("--short", action="store_true")
    ap.add_argument("--minutes", type=float, default=0, help="stop by itself after this long, with its results written")
    a = ap.parse_args()
    serial = a.serial or adb("get-serialno").strip()
    if not re.fullmatch(r"emulator-\d+", serial):
        raise SystemExit("no single emulator is attached: refusing to touch anything else")
    SERIAL.extend(["-s", serial])        # every later step goes to this one, even when it dies and a phone is plugged in
    if adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        raise SystemExit("not an emulator: refusing to touch a real device")
    a.out.mkdir(parents=True, exist_ok=True)
    began = time.monotonic()
    before = 0
    results: list[dict[str, object]] = []

    def shot(name: str) -> None:
        try:
            png = adb("exec-out", "screencap", "-p", binary=True, timeout=30)
        except subprocess.TimeoutExpired:
            return print("no picture of", name, flush=True)
        (a.out / f"{len(list(a.out.glob('*.png'))) + 1:02d}-{name}.png").write_bytes(png)

    def check(name: str, ok: bool, note: str = "") -> None:
        results.append({"step": name, "ok": bool(ok), "note": note})
        (a.out / "results.json").write_text(json.dumps(results, indent=1), encoding="utf-8")     # now, so a run that is cut off keeps what it saw
        print("ok    " if ok else "FAILED", name, note, flush=True)
        if not ok:
            shot("failed")

    def step(name: str, ok: bool, note: str = "") -> None:
        check(name, ok, note)
        if not ok and (up := boxes()):
            raise ValueError("Android's own box is over the app, about " + ", ".join(up))
        if a.minutes and time.monotonic() - began > a.minutes * 60:
            raise ValueError(f"stopped after {a.minutes:g} minutes, before the job's own limit")

    try:
        hide_boxes()
        calm()
        adb("uninstall", PKG)
        adb("install", "-r", "-g", str(a.apk), timeout=300)
        adb("logcat", "-c")
        settled()
        if not in_front(shot):
            raise ValueError("the app isn't what the screen shows, so nothing after this would be about the app")
        before = hangs() or 0
        if before:
            print("the app hung", before, "times while Android was still starting", flush=True)
        if a.short:
            short(shot, step)
        else:
            walk(shot, step)
            adb("shell", "cmd", "uimode", "night", "no")
            look(shot, step)
    except (subprocess.TimeoutExpired, ElementTree.ParseError, ValueError) as e:
        check("the walk finished", False, str(e)[:200])
    try:
        check("no crash", PKG not in adb("logcat", "-d", "-b", "crash"))
        after = hangs()      # with its boxes hidden, Android ends an app that hangs and says nothing
        check("it never stopped responding", after is not None and after <= before, "Android gave no record" if after is None else f"{after - before} times")
    except subprocess.TimeoutExpired:
        check("the crash record was read", False)
    return 0 if all(r["ok"] for r in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
