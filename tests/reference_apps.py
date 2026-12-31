# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""What apps do in Google's own emulator, touched as Explore.java touches them:  reference_apps.py <folder with APKs> [seconds]

For each: how many different screens there were, what was written on them, and with what it failed.  An app that shows one
screen there too, or fails with the same error, says nothing about the engine.
"""
import base64
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*words, limit=60):
    try:
        done = subprocess.run(["adb", *words], capture_output=True, timeout=limit)
        return (done.stdout + done.stderr).decode("utf-8", "replace")
    except subprocess.TimeoutExpired:
        return "(no answer)"


def look(app):
    """The things of the app on the screen: (what it says, where it is, whether it can be touched), or None: it is not there."""
    adb("shell", "rm", "-f", "/sdcard/look.xml")
    adb("shell", "uiautomator", "dump", "/sdcard/look.xml", limit=30)
    text = adb("exec-out", "cat", "/sdcard/look.xml")
    try:
        nodes = list(ET.fromstring(text[text.index("<?xml"):]).iter("node"))
    except (ValueError, ET.ParseError):
        return []
    things = []
    for node in nodes:
        a = [int(n) for n in re.findall(r"-?\d+", node.get("bounds", ""))]
        if len(a) == 4:
            things.append((node.get("package"), node.get("text") or node.get("content-desc") or "", node.get("class", ""),
                           ((a[0] + a[2]) // 2, (a[1] + a[3]) // 2), node.get("clickable") == "true"))
    return things


def picture(app, which):
    """What a person sees, for a look at both side by side."""
    done = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    if done.stdout.startswith(b"\x89PNG"):
        print(f"PNG pictures/{app}-{which}.png {base64.b64encode(done.stdout).decode()}")


def use(app, seconds):
    adb("logcat", "-c")
    adb("shell", "monkey", "-p", app, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(8)
    picture(app, "1")
    screens, touched, said, away, end = set(), set(), [], 0, time.monotonic() + seconds
    while time.monotonic() < end:
        things = look(app)
        mine = [t for t in things if t[0] in (app, "com.android.permissioncontroller")]
        if not mine:
            away += 1
            if away > 4:
                break
            adb("shell", "monkey", "-p", app, "-c", "android.intent.category.LAUNCHER", "1")
            time.sleep(3)
            continue
        shape = tuple((t[2], t[3]) for t in mine)
        screens.add(shape)
        for t in mine:
            if t[1] and t[1] not in said:
                said.append(t[1])
        rest = [t for t in mine if t[4] and (shape, t[3]) not in touched]
        if rest:
            touched.add((shape, rest[0][3]))
            adb("shell", "input", "tap", str(rest[0][3][0]), str(rest[0][3][1]))
        else:
            adb("shell", "input", "keyevent", "4")
        time.sleep(1.2)
    picture(app, "x")
    # (The lines of one crash have the number of its process in common; those of other programs are not the app's.)
    log = adb("logcat", "-d", "-s", "AndroidRuntime:E", "DEBUG:F")
    mine = {m.group(1) for m in re.finditer(r"\s(\d+)\s+\d+ E AndroidRuntime: Process: " + re.escape(app) + r"\b", log)}
    native = f">>> {app}" in log
    log = "\n".join(line for line in log.splitlines() if re.search(r"\s(\d+)\s+\d+ E AndroidRuntime", line)
                    and re.search(r"\s(\d+)\s+\d+ E AndroidRuntime", line).group(1) in mine)
    errors = [m.group(1) for m in re.finditer(r"AndroidRuntime: ((?:Caused by: )?[\w.$]+(?:Exception|Error)\b.*)", log)]
    fatal = "FATAL EXCEPTION" in log or native
    adb("shell", "am", "force-stop", app)
    return len(screens), len(touched), said, fatal, errors


def main():
    seconds = int(sys.argv[2]) if len(sys.argv) > 2 else 45
    for file in sorted(pathlib.Path(sys.argv[1]).glob("*.apk")):
        app = file.stem
        for turn in range(3):  # (the system of the emulator ends at times and starts again)
            for _ in range(40):
                if "package:" in adb("shell", "pm", "path", "android") and "found" in adb("shell", "service", "check", "activity").replace("not found", ""):
                    break
                time.sleep(3)
            told = adb("push", str(file), "/data/local/tmp/one.apk", limit=180) + adb("shell", "pm", "install", "-g", "/data/local/tmp/one.apk", limit=240)
            if "Success" in told:
                break
            time.sleep(5)
        else:
            print(f"######## {app}: not installed: {told.strip()[-200:]}", flush=True)
            continue
        for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            adb("shell", "settings", "put", "global", name, "0")
        count, touches, said, fatal, errors = use(app, seconds)
        print(f"######## {app}: {count} screens, {touches} touches{', FAILS' if fatal else ''} {' // '.join(dict.fromkeys(errors))[:400]}")
        print("   " + " | ".join(" ".join(s.split())[:60] for s in said)[:600], flush=True)
        adb("uninstall", app)


main()
