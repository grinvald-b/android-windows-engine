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
echo com.xrcbapp > mine.txt; PYTHONUTF8=1 FETCH_ABI=x86_64 python3 tests/fetch_apps.py mine.txt apps
adb install -g apps/com.xrcbapp.apk
adb logcat -G 16M; set +e
# The app loads its stream from more than one place at once.  A slow phone gives those calls time to meet.
for load in 0 6 12; do
  for one in $(seq "$load"); do adb shell 'while true; do :; done' > /dev/null 2>&1 & done
  sleep 2
  for round in $(seq 10); do
    [ $((round % 2)) = 1 ] && adb shell pm clear com.xrcbapp > /dev/null
    adb logcat -c
    adb shell am start -n "$(adb shell cmd package resolve-activity --brief com.xrcbapp | tail -1 | tr -d '\r')" > /dev/null 2>&1; sleep 15
    echo "load $load, round $round: process $(adb shell pidof com.xrcbapp || true)"
    adb logcat -d | grep -A7 "FATAL EXCEPTION" | cut -c1-220 | head -9
    adb shell am force-stop com.xrcbapp
  done
done
exit 0
