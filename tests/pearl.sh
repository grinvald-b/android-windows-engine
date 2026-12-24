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
echo com.pearlnode > mine.txt; PYTHONUTF8=1 FETCH_ABI=x86_64 python3 tests/fetch_apps.py mine.txt apps
adb install -g apps/com.pearlnode.apk
adb logcat -G 16M; set +e
for round in $(seq 24); do
  adb shell pm clear com.pearlnode > /dev/null
  adb shell cmd package compile -m speed -f com.pearlnode | tail -1
  adb shell monkey -p com.pearlnode -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true; sleep 5
  adb shell monkey -p com.pearlnode --throttle 150 --pct-touch 85 --pct-appswitch 0 --pct-syskeys 0 --pct-nav 5 --pct-majornav 10 -s "$round" 100 2>&1 | grep -i "crash\|aborted" | head -3 || true
  adb shell am force-stop com.pearlnode; adb logcat -c
  adb shell monkey -p com.pearlnode -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true; sleep 14
  echo "round $round: process $(adb shell pidof com.pearlnode || true)"
  adb logcat -d | grep "StackMap not found\|FATAL EXCEPTION\|Fatal signal\|Abort message" | cut -c1-260 | head -6 || true
done
adb shell dumpsys package com.pearlnode | grep -A6 "Dexopt state" || adb shell dumpsys package dexopt | grep -A4 pearlnode || true
