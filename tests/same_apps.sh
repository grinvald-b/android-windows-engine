#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Opens apps in Google's emulator, on a screen like the engine's window: twice each, with a picture of
# both, and tells what crashed.
#   same_apps.sh <list> <folder with APKs>
set -euo pipefail
pkg="system-images;android-37.0;default;x86_64"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" emulator platform-tools "$pkg" < /dev/null > sdk.log 2>&1 || { tail -5 sdk.log; exit 1; }
PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules > /dev/null
sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm; sleep 1
export ANDROID_AVD_HOME="$PWD/avd"; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n same -k "$pkg" > /dev/null
avd="$ANDROID_AVD_HOME/same.avd/config.ini"
sed -i '/^hw.lcd\|^hw.ramSize\|^disk.dataPartition/d' "$avd"
printf 'hw.lcd.width=400\nhw.lcd.height=720\nhw.lcd.density=160\nhw.ramSize=4096\ndisk.dataPartition.size=6G\n' >> "$avd"
emulator -avd same -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -feature -ReadColorBufferDma > emulator.log 2>&1 &
timeout 600 adb wait-for-device
for _ in $(seq 120); do [ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ] && break; sleep 5; done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { tail -20 emulator.log; echo "it did not start"; exit 1; }
# (With "ReadColorBufferDma" the system of this image stops as soon as it keeps a picture of an app that leaves the front.)
adb shell 'getprop ro.product.cpu.abilist; settings put global window_animation_scale 0; input keyevent 82'
mkdir -p shots
while read -r app _ <&3; do
  echo "######## $app"
  [ -f "$2/$app.apk" ] || { echo "not downloaded"; continue; }
  said=$(adb install -g "$2/$app.apk" 2>&1 < /dev/null) || { echo "not installed: $(grep -oE "INSTALL_[A-Z_]+" <<< "$said" | head -1)"; continue; }
  adb logcat -b all -c < /dev/null || true
  for n in 1 2; do
    adb shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$app" < /dev/null | tail -1 | tr -d '\r' > what
    grep -q / what || { echo "no screen of its own: $(cat what)"; break; }
    adb shell am start -W -n "$(cat what)" < /dev/null 2>&1 | grep -E 'Status|TotalTime|Error' | tr -d '\r' | paste -sd' ' || true
    sleep 9; # (its own "screencap" stops with an assertion about this kind of picture; the emulator itself takes it)
    rm -rf one; mkdir one; adb emu screenrecord screenshot "$PWD/one" < /dev/null > /dev/null || true; sleep 1; mv one/*.png "shots/$app-$n.png" 2> /dev/null || echo "no picture"
    echo "in front: $(adb shell dumpsys activity activities < /dev/null | grep -m1 -oE 'topResumedActivity=.*' | grep -oE '[a-zA-Z0-9_.]+/[a-zA-Z0-9_.$]+' | head -1 || true)"
    adb shell am force-stop "$app" < /dev/null
  done
  adb logcat -b crash -d < /dev/null | grep -vE '^-+ beginning' | cut -c1-260 | sed -n 1,14p || true
  python3 - "$app" <<'PY' || true
import base64, io, os, sys
from PIL import Image
found = [Image.open(f).convert("RGB") for f in (f"shots/{sys.argv[1]}-{n}.png" for n in (1, 2)) if os.path.exists(f) and os.path.getsize(f)]
if found:
    all = Image.new("RGB", (sum(i.width // 2 for i in found), max(i.height // 2 for i in found)))
    x = 0
    for i in found:
        all.paste(i.resize((i.width // 2, i.height // 2)), (x, 0)); x += i.width // 2
    out = io.BytesIO(); all.convert("P", palette=Image.ADAPTIVE, colors=64).save(out, "PNG", optimize=True)
    print(f"PNG {sys.argv[1]}.png " + base64.b64encode(out.getvalue()).decode())
PY
  adb uninstall "$app" > /dev/null 2>&1 < /dev/null || true
done 3< "$1"
