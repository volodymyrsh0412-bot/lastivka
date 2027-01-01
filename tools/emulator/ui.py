#!/usr/bin/env python3
"""Керування віртуальним телефоном через adb і uiautomator.

Використання (з check.sh):
  ui.py tap "Текст або назва для диктора"      — знайти елемент і натиснути
  ui.py wait "Текст" [секунд]                   — чекати, поки з'явиться на екрані
  ui.py has "Текст"                             — код виходу 0, якщо є
  ui.py type "ascii text"                       — набрати текст у поле, де стоїть курсор
  ui.py focus "Підказка поля"                   — натиснути на поле вводу
  ui.py crash                                   — код 1, якщо програма впала (журнал або екран звіту)
Пошук іде за text і content-desc, без урахування регістру, за частиною рядка.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "ua.lastivka.app"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], capture_output=True, text=True, check=check, timeout=60).stdout


def dump():
    for _ in range(5):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
        xml = adb("shell", "cat", "/sdcard/ui.xml", check=False)
        if "<hierarchy" in xml:
            return ET.fromstring(xml[xml.index("<hierarchy"):])
        time.sleep(1)
    return ET.fromstring("<hierarchy/>")


def nodes(root, needle):
    n = needle.lower()
    for e in root.iter("node"):
        t = (e.get("text") or "") + " | " + (e.get("content-desc") or "")
        if n in t.lower():
            yield e


def center(e):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", e.get("bounds")))
    return (x1 + x2) // 2, (y1 + y2) // 2


def find(needle, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        root = dump()
        found = list(nodes(root, needle))
        # Спершу те, на що можна натиснути.
        found.sort(key=lambda e: e.get("clickable") != "true")
        if found:
            return found[0]
        time.sleep(1)
    return None


def crashed():
    log = adb("logcat", "-d", "-b", "crash", check=False) + adb("logcat", "-d", "-s", "AndroidRuntime:E", check=False)
    if "FATAL EXCEPTION" in log and PKG in log:
        return True
    root = dump()
    # Екран звіту про падіння (Crash.kt): «Ластівка закрилася через помилку».
    return any(True for _ in nodes(root, "закрилася через помилку")) or any(True for _ in nodes(root, "Програма впала"))


def swipe(up=True):
    # Гортаємо список: палець знизу вгору (далі) або згори вниз (назад).
    size = adb("shell", "wm", "size", check=False)
    m = re.search(r"(\d+)x(\d+)", size)
    w, h = (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)
    y1, y2 = (int(h * 0.75), int(h * 0.3)) if up else (int(h * 0.3), int(h * 0.75))
    adb("shell", "input", "swipe", str(w // 2), str(y1), str(w // 2), str(y2), "300", check=False)
    time.sleep(0.8)


def find_scroll(needle, timeout=20):
    """Шукає на екрані; якщо немає — гортає вниз до 6 разів, потім угору до 6 разів."""
    e = find(needle, min(timeout, 4))
    if e is not None:
        return e
    for up in (True, False):
        for _ in range(6):
            swipe(up)
            found = list(nodes(dump(), needle))
            if found:
                found.sort(key=lambda x: x.get("clickable") != "true")
                return found[0]
    return find(needle, max(1, timeout - 4))


def main():
    cmd = sys.argv[1]
    arg = sys.argv[2] if len(sys.argv) > 2 else ""
    if cmd == "tap":
        e = find_scroll(arg, int(sys.argv[3]) if len(sys.argv) > 3 else 20)
        if e is None:
            print(f"немає на екрані: {arg}")
            sys.exit(1)
        x, y = center(e)
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(1.2)
    elif cmd == "focus":
        e = find(arg)
        if e is None:
            print(f"немає поля: {arg}")
            sys.exit(1)
        x, y = center(e)
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(0.6)
    elif cmd == "field":
        # N-те поле вводу на екрані (рахуючи з 1).
        fields = [e for e in dump().iter("node") if e.get("class") == "android.widget.EditText"]
        i = int(arg or "1") - 1
        if i >= len(fields):
            print("немає поля вводу", arg)
            sys.exit(1)
        x, y = center(fields[i])
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(0.6)
    elif cmd == "wait":
        t = int(sys.argv[3]) if len(sys.argv) > 3 else 30
        if find(arg, t) is None:
            print(f"не з'явилося за {t} с: {arg}")
            sys.exit(1)
    elif cmd == "has":
        sys.exit(0 if any(True for _ in nodes(dump(), arg)) or find_scroll(arg, 2) is not None else 1)
    elif cmd == "type":
        adb("shell", "input", "text", arg.replace(" ", "%s"))
        time.sleep(0.5)
    elif cmd == "crash":
        sys.exit(1 if crashed() else 0)
    elif cmd == "texts":
        for e in dump().iter("node"):
            t = e.get("text") or e.get("content-desc")
            if t:
                print(t)
    else:
        print("невідома команда", cmd)
        sys.exit(2)


if __name__ == "__main__":
    main()
