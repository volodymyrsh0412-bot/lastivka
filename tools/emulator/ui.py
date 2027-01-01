#!/usr/bin/env python3
"""Керування віртуальним телефоном через adb і uiautomator.

Використання (з check.sh):
  ui.py tap "Текст або назва для диктора"      — знайти елемент і натиснути
  ui.py wait "Текст" [секунд]                   — чекати, поки з'явиться на екрані
  ui.py has "Текст"                             — код виходу 0, якщо є
  ui.py type "ascii text"                       — набрати текст у поле, де стоїть курсор
  ui.py focus "Підказка поля"                   — натиснути на поле вводу
  ui.py crash                                   — код 1, якщо програма впала (журнал або екран звіту)
  ui.py reach "Назва екрана"                    — догорнути до кінця; код 1, якщо якусь кнопку не видно
Коди виходу tap і wait: 1 — немає на екрані, 3 — програма впала.
Пошук іде за text і content-desc, без урахування регістру, за частиною рядка.
"""
import os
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
        # Зб. 10, 12Б: падіння записуємо один раз і чистимо журнал, щоб наступні кроки не вважали, що програма впала знову.
        path = os.environ.get("CRASH_LOG")
        if path:
            with open(path, "a", encoding="utf-8") as f:
                f.write("==== падіння " + time.strftime("%H:%M:%S") + "\n" + log + "\n")
        adb("logcat", "-c", "-b", "crash", check=False)
        adb("logcat", "-c", check=False)
        return True
    root = dump()
    # Екран звіту про падіння (Crash.kt): «Ластівка закрилася через помилку».
    return any(True for _ in nodes(root, "закрилася через помилку")) or any(True for _ in nodes(root, "Програма впала"))


def in_app():
    out = adb("shell", "dumpsys", "window", check=False)
    return any("ua.lastivka.app" in line for line in out.splitlines() if "mCurrentFocus" in line or "mFocusedApp" in line)


def keyboard_shown():
    # Зб. 10, 12Б: точніше — вікно клавіатури справді видно на екрані, а не лише «служба думає, що показала».
    imm = adb("shell", "dumpsys", "input_method", check=False)
    if "mInputShown=true" not in imm and "mIsInputViewShown=true" not in imm:
        return False
    win = adb("shell", "dumpsys", "window", "InputMethod", check=False)
    return "isVisible=true" in win or "mViewVisibility=0x0" in win or "isOnScreen=true" in win


def hide_keyboard():
    # Клавіатура закриває низ екрана: ховаємо її кнопкою «Назад» лише тоді, коли вона справді відкрита,
    # а після цього перевіряємо, що Ластівка лишилася на екрані.
    if keyboard_shown():
        adb("shell", "input", "keyevent", "KEYCODE_BACK", check=False)
        time.sleep(0.8)
        if not in_app():
            adb("shell", "am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", PKG + "/.WelcomeActivity", check=False)
            time.sleep(1.5)


def screen_size():
    size = adb("shell", "wm", "size", check=False)
    found = re.findall(r"(\d+)x(\d+)", size)
    return (int(found[-1][0]), int(found[-1][1])) if found else (1080, 2400)


def signature(root):
    return "|".join((e.get("text") or "") + (e.get("content-desc") or "") + (e.get("bounds") or "") for e in root.iter("node"))


def swipe(up=True):
    # Гортаємо список: палець знизу вгору (далі) або згори вниз (назад).
    w, h = screen_size()
    y1, y2 = (int(h * 0.75), int(h * 0.3)) if up else (int(h * 0.3), int(h * 0.75))
    adb("shell", "input", "swipe", str(w // 2), str(y1), str(w // 2), str(y2), "300", check=False)
    time.sleep(0.8)


class Crashed(Exception):
    pass


def find_scroll(needle, timeout=20):
    """Шукає на екрані; якщо немає — ховає клавіатуру і гортає вниз, доки екран змінюється, потім угору.
    Повторює, доки не вийде час. Якщо програма впала — Crashed."""
    end = time.time() + timeout
    first = True
    while True:
        e = find(needle, 3 if first else 1)
        first = False
        if e is not None:
            return e
        if crashed():
            raise Crashed()
        hide_keyboard()
        for up in (True, False):
            last = None
            for _ in range(8):
                swipe(up)
                root = dump()
                found = list(nodes(root, needle))
                if found:
                    found.sort(key=lambda x: x.get("clickable") != "true")
                    return found[0]
                sig = signature(root)
                if sig == last:
                    break  # далі не гортається
                last = sig
        if time.time() >= end:
            return None
        time.sleep(2)


def reach(name):
    """Догортає екран до кінця і перевіряє, що кожну кнопку можна побачити повністю."""
    hide_keyboard()
    w, h = screen_size()
    seen, problems, last = [], [], None
    for _ in range(25):
        root = dump()
        for e in root.iter("node"):
            if e.get("clickable") != "true" or e.get("package") != PKG:
                continue
            label = e.get("text") or e.get("content-desc") or e.get("resource-id") or e.get("class")
            if label not in seen:
                seen.append(label)
        sig = signature(root)
        if sig == last:
            break
        last = sig
        swipe(True)
    # На самому низу: кнопка, що виходить за край екрана, недосяжна.
    for e in dump().iter("node"):
        if e.get("clickable") != "true" or e.get("package") != PKG:
            continue
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", e.get("bounds")))
        if y2 > h + 2 or (y2 - y1) < 8:
            problems.append(e.get("text") or e.get("content-desc") or e.get("class"))
    for _ in range(25):
        before = signature(dump())
        swipe(False)
        if signature(dump()) == before:
            break
    print(f"{name}: кнопок {len(seen)}" + (", не догорнути: " + "; ".join(problems) if problems else ", усі досяжні"))
    return not problems


def main():
    cmd = sys.argv[1]
    arg = sys.argv[2] if len(sys.argv) > 2 else ""
    try:
        run(cmd, arg)
    except Crashed:
        print("програма впала")
        sys.exit(3)


def run(cmd, arg):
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
        if find_scroll(arg, t) is None:
            print(f"не з'явилося за {t} с: {arg}")
            sys.exit(1)
    elif cmd == "has":
        sys.exit(0 if any(True for _ in nodes(dump(), arg)) or find_scroll(arg, 2) is not None else 1)
    elif cmd == "type":
        adb("shell", "input", "text", arg.replace(" ", "%s"))
        time.sleep(0.5)
    elif cmd == "ringtone":
        # Вікно вибору мелодії Android: беремо справжню мелодію (не «Без звуку» і не «Стандартну»), тиснемо OK, друкуємо назву.
        skip = ("none", "default", "silent", "без звуку", "за замовч", "стандарт")
        for _ in range(10):
            items = [e for e in dump().iter("node") if e.get("class") in ("android.widget.CheckedTextView", "android.widget.RadioButton") and e.get("text")]
            real = [e for e in items if not any(k in e.get("text").lower() for k in skip)]
            if real:
                e = real[min(1, len(real) - 1)]
                x, y = center(e); adb("shell", "input", "tap", str(x), str(y)); time.sleep(1)
                ok = find("OK", 3)
                if ok is not None:
                    x, y = center(ok); adb("shell", "input", "tap", str(x), str(y)); time.sleep(1)
                print(e.get("text"))
                return
            time.sleep(1)
        print("немає вікна вибору мелодії")
        sys.exit(1)
    elif cmd == "hold":
        # Утримати палець на кнопці: ui.py hold "Назва" секунди (звичайне натискання з утриманням, без диктора).
        e = find_scroll(arg, 10)
        if e is None:
            print(f"немає на екрані: {arg}")
            sys.exit(1)
        x, y = center(e)
        ms = int(float(sys.argv[3]) * 1000) if len(sys.argv) > 3 else 5000
        adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), str(ms))
        time.sleep(1)
    elif cmd == "desc":
        # Напис або опис першого елемента, що містить текст.
        e = find(arg, 5)
        if e is None:
            sys.exit(1)
        print(e.get("content-desc") or e.get("text"))
        print("bounds=" + (e.get("bounds") or ""))
    elif cmd == "reach":
        sys.exit(0 if reach(arg) else 1)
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
