# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""The app of mail in Google's own emulator, with the server and the steps of use.ps1 and letters.ps1: what a phone does with a letter
that comes after the app has looked for letters and before it waits for them.  mail_reference.py <k9.apk>, with the emulator started."""
import os
import re
import smtplib
import subprocess
import sys
import time
import xml.etree.ElementTree as tree

APP = "com.fsck.k9"


def adb(*words, check=True):
    return subprocess.run(["adb", *words], check=check, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120).stdout


def screen():
    for _ in range(10):
        adb("shell", "rm", "-f", "/data/local/tmp/ui.xml", check=False)
        said = adb("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml", "2>&1", check=False)
        text = adb("shell", "cat", "/data/local/tmp/ui.xml", check=False)
        if text.startswith("<?xml"):
            return list(tree.fromstring(text.encode()).iter("node"))
        time.sleep(1)
    print("no screen:", said.strip()[-300:], flush=True)
    return []


def words(node):
    return node.get("text") or node.get("content-desc") or ""


def tap(node):
    a, b, c, d = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2))
    time.sleep(1.5)


def press(*names, seconds=40, must=True):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        for name in names:
            for node in screen():
                if re.fullmatch(name, words(node), re.I):
                    tap(node)
                    return True
        time.sleep(1)
    if must:
        raise SystemExit(f"FAIL  nothing to press: {names}; there is: {[words(n) for n in screen() if words(n)]}")
    return False


def fields():
    return [n for n in screen() if n.get("class") == "android.widget.EditText"]


def fill(at, text):
    tap(fields()[at])
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "keyevent", *["KEYCODE_DEL"] * 40)
    adb("shell", "input", "text", text)
    time.sleep(1)


def show(name):
    print(f"-- {name}:", [f"{n.get('class', '').split('.')[-1]} {words(n)}" for n in screen() if words(n) or n.get("class") == "android.widget.EditText"], flush=True)


def told(subject):
    return subject in adb("shell", "dumpsys", "notification", "--noredact", check=False)


def wait(what, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if what():
            return True
        time.sleep(1)
    return False


def log():
    if not os.path.exists("between_log.txt"):
        return []
    with open("between_log.txt", encoding="utf-8") as file:
        return file.read().split("\n")[:-1]


def again(order=None):
    """The phone is turned off and on, and the app waits for letters: what it asked of the server until then."""
    before = len(log())
    if os.path.exists("between.txt"):
        os.remove("between.txt")
    adb("reboot")
    time.sleep(5)
    if order:
        with open("between.txt", "w", encoding="utf-8") as file:
            file.write(order)
    adb("wait-for-device")
    if not wait(lambda: adb("shell", "getprop", "sys.boot_completed", check=False).strip() == "1", 300):
        raise SystemExit("FAIL  the emulator does not start again")
    if not wait(lambda: any(line.endswith(" idle") for line in log()[before:]), 300):
        raise SystemExit(f"FAIL  after the start it does not wait for letters: {log()[before:]}")
    return log()[before:]


def named(label):
    """The field with this name: its name comes after it."""
    last = None
    for node in screen():
        if node.get("class") == "android.widget.EditText":
            last = node
        elif last is not None and words(node).rstrip("*") == label:
            return last
    return None


def set_field(label, text=None, choose=None):
    for _ in range(6):
        node = named(label)
        if node is not None:
            break
        adb("shell", "input", "swipe", "150", "450", "150", "250", "400")
        time.sleep(1)
    else:
        raise SystemExit(f"FAIL  no field {label}; there is: {[words(n) for n in screen() if words(n)]}")
    tap(node)
    if choose:
        press(choose)
    else:
        adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
        adb("shell", "input", "keyevent", *["KEYCODE_DEL"] * 40)
        adb("shell", "input", "text", text)
    time.sleep(1)


wait(lambda: "RUNNING_UNLOCKED" in adb("shell", "am", "get-started-user-state", "0", check=False), 120)
adb("install", "-g", sys.argv[1])
adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "0", check=False)
# (Since Android 14 a person has to allow this one in the settings, and without it K-9 does not wait for letters.)
adb("shell", "appops", "set", APP, "SCHEDULE_EXACT_ALARM", "allow")
adb("shell", "cmd", "locale", "set-app-locales", APP, "--locales", "en-US", check=False)
name = adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", APP).split()[-1]


def opened():
    """The app is in front; if the emulator has ended it, it is opened again, and it is told why it had ended."""
    for _ in range(6):
        if any(n.get("package") == APP for n in screen()):
            return
        print("ENDED", re.findall(r"reason=.*", adb("shell", "dumpsys", "activity", "exit-info", APP, check=False))[:3], flush=True)
        adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", name, check=False)
        time.sleep(8)
    raise SystemExit("FAIL  the app does not stay open")


opened()
time.sleep(5)
opened()
show("first")
press("Get started", "Start")
press("Add an email account", "Sign in", "Add account", seconds=20, must=False)
wait(fields, 30)
fill(0, "dana@mail.test")
press("Next")
time.sleep(6)
show("found")
press("Edit configuration", "Configure manually", "Manual configuration", "Manual setup")
time.sleep(2)
set_field("Server", "10.0.2.2")
set_field("Security", choose="None")
set_field("Port", "3143")
set_field("Password", "made-up-1")
show("incoming")
press("Next")
time.sleep(8)
show("after incoming")
set_field("Server", "10.0.2.2")
set_field("Security", choose="None")
set_field("Port", "3025")
show("outgoing")
for step in range(9):
    if not press("Next", "Done", "Finish", "Skip", "Continue", "Allow", seconds=15, must=False):
        break
    time.sleep(6)
    show(f"step {step}")
    if named("Your name") is not None and words(named("Your name")) != "Dana":
        set_field("Your name", "Dana")
opened()
print("LOG after the account:", log(), flush=True)
if not wait(lambda: any(line.endswith(" idle") for line in log()), 120):
    show("no idle")
    raise SystemExit("FAIL  it does not wait for letters")
first = again()
print("ROUND nothing comes between:", first, flush=True)
idle = next(line for line in first if line.endswith(" idle")).split()[0]
opens = [line for line in first[:first.index(f"{idle} idle")] if line.endswith(" open")]
at = max(i for i, line in enumerate(opens, 1) if line == f"{idle} open")
print("the opening of the connection that waits is number", at, flush=True)
second = again(f"{at} comes-between")
print("ROUND a letter comes between:", second, flush=True)
print("RESULT told of the letter between, within 120 s:", wait(lambda: told("comes-between"), 120), flush=True)
sender = smtplib.SMTP("127.0.0.1", 3025, timeout=30)
sender.sendmail("ron@mail.test", "dana@mail.test", "From: ron@mail.test\r\nTo: dana@mail.test\r\nSubject: comes-after\r\n\r\nx\r\n")
sender.quit()
print("RESULT told of the letter after:", wait(lambda: told("comes-after"), 120), "and now of the one between:", told("comes-between"), flush=True)
print("LOG:", log()[-12:])
