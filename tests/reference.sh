#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# tests/checks in Google's emulator, on a screen like the engine's window.
set -euo pipefail
pkg="system-images;android-37.0;default;x86_64"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" emulator platform-tools "$pkg" < /dev/null > sdk.log 2>&1 || { tail -5 sdk.log; exit 1; }
PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules > /dev/null
sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm; sleep 1; ls -l /dev/kvm
export ANDROID_AVD_HOME="$PWD/avd"; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n reference -k "$pkg" > /dev/null
avd="$ANDROID_AVD_HOME/reference.avd/config.ini"
sed -i '/^hw.lcd\|^hw.ramSize\|^disk.dataPartition/d' "$avd"
printf 'hw.lcd.width=400\nhw.lcd.height=720\nhw.lcd.density=160\nhw.ramSize=4096\ndisk.dataPartition.size=4G\n' >> "$avd"
emulator -avd reference -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect > emulator.log 2>&1 &
timeout 600 adb wait-for-device
for _ in $(seq 120); do [ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ] && break; sleep 5; done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { tail -20 emulator.log; echo "it did not start"; exit 1; }
adb shell 'getprop ro.build.fingerprint; wm size; wm density; dumpsys webviewupdate | grep -m1 "Current WebView"'
bash tests/app/build.sh hello.apk; bash tests/app/build.sh checks.apk tests/checks
adb push hello.apk /sdcard/Download/hello.apk > /dev/null
adb install -g checks.apk
run() {  # <seconds> [names]
  adb logcat -c; adb shell am force-stop org.example.checks
  adb shell "am start -n org.example.checks/.ChecksActivity ${2:+--es only '$2'}" > /dev/null
  for _ in $(seq $(($1 / 3))); do sleep 3; adb logcat -d -s System.out | grep -q "CHECKS " && break; done
  adb logcat -d -s System.out:I AndroidRuntime:E chromium:E | sed 's/^.*\(System.out\|AndroidRuntime\|chromium\): //' | cut -c1-600
  adb logcat -d -s System.out | grep -q "CHECKS " || echo "UNFINISHED: what comes after the last of these was not checked"
}
echo "######## pages"; run 180 "what it keeps,what a key is not for,web page,web layers,web drawings,android itself,shared libraries"
echo "######## without a lock"; run 120 "who it is,for the eye only,performance hints,where it is,what a phone says"
# The system of the emulator itself ends at times and starts again; until it is there again it knows no lock, and until
# the person of the phone is let in, which comes later, no app.
there() {
  for i in $(seq 60); do
    if [[ "$(adb shell service check lock_settings 2>&1 || true)" == *': found'* &&
          "$(adb shell am get-started-user-state 0 2>&1 || true)" == *RUNNING_UNLOCKED* &&
          "$(adb shell pm path org.example.checks 2>&1 || true)" == *package:* ]]; then
      [ $i = 1 ] || echo "the emulator's own system started again; it was there after $((i * 3)) s"; return 0
    fi
    sleep 3
  done
  echo "the emulator's own system did not come back"; return 1
}
there; adb shell input keyevent KEYCODE_HOME; sleep 5; adb logcat -d -s System.out | grep -o "stopped: running.*" || echo "FAIL it did not stop"
there; adb shell locksettings set-pin 2580
echo "######## with a code"; run 60 "who it is"
there; adb shell locksettings clear --old 2580
echo "######## all"; run 600
# (what comes after "images", where the emulator's own drawing ends the app)
echo "######## the rest"; run 240 "documents,camera,front camera,camera film,old camera,compiled numbers,newer manifest,own language"
# (some of these are only about the engine: what matters is what differs without a reason)
