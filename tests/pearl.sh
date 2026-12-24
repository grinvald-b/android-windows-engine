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
tr ' ' '\n' > mine.txt <<< "com.astrostrike.game com.aurora.store com.duetto xyz.zedler.patrick.grocy org.unifiedpush.distributor.nextpush com.poupa.vinylmusicplayer site.warpnet.warpdroid io.github.digitalvalut.logos com.documentsui.shortcut app.crossword.yourealwaysbe.forkyzscanner rak.pixellwp io.github.sak.read.it.later"
PYTHONUTF8=1 FETCH_ABI=x86_64,arm64-v8a python3 tests/fetch_apps.py mine.txt apps
adb logcat -G 16M; adb shell settings put system screen_off_timeout 1800000; set +e
picture() { adb exec-out screencap -p > one.png; echo "PNG $1 $(base64 -w0 one.png)"; }
for app in $(cat mine.txt); do
  echo "######## $app"
  if [ ! -f "apps/$app.apk" ]; then echo "NOT TESTED: not downloaded"; continue; fi
  said=$(adb install -g "apps/$app.apk" 2>&1 | tail -1); echo "install: $said"
  case "$said" in Success*) ;; *) echo "NOT TESTED: not installed"; continue ;; esac
  main=$(adb shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$app" | tail -1 | tr -d '\r')
  for round in 1 2 3; do
    adb logcat -c
    adb shell am start -W -n "$main" 2>&1 | grep -E "Error|Status|Activity:"; sleep 15
    picture "$app-$round-a.png"
    # (The same presses each time, only in this app; it goes on after a crash, which the log tells.)
    adb shell monkey -p "$app" -s "$round" --pct-touch 85 --pct-nav 15 --throttle 250 --ignore-crashes --ignore-timeouts 120 > monkey.log 2>&1
    grep -E "CRASH|ANR|aborted" monkey.log | head -3
    sleep 2; picture "$app-$round-b.png"
    echo "round $round: process $(adb shell pidof "$app" | tr -d '\r'), in front $(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity" | grep -oE "[a-zA-Z0-9_.]+/[a-zA-Z0-9_.\$]+")"
    adb logcat -d | grep -A9 -E "FATAL EXCEPTION|Fatal signal" | cut -c1-260 | head -24
    adb logcat -d | grep -E "am_proc_died|has died|Killing [0-9]+:$app" | cut -c1-200 | head -3
    adb shell am force-stop "$app"
  done
  adb uninstall "$app" > /dev/null
done
exit 0
