#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs real apps on Linux and keeps their pictures as <app>-1.png and so on.
#   apps_on_linux.sh <root> <folder with APKs> <where to put pictures> [part]
# TRACED: an app whose failing system calls are listed.
# part: "2/8" takes the second eighth of the apps.  APPS: another list than apps.txt.
root=$1; apks=$2; out=$3; part=${4:-1/1}
sudo mkdir -p "$root/data/apps" "$root/dev/binderfs"; sudo chmod 777 "$root/data" "$root/data/apps"; mkdir -p "$out"
mountpoint -q "$root/dev/binderfs" || sudo mount --bind /dev/binderfs "$root/dev/binderfs"
sudo chmod 666 /dev/binderfs/{,hw}binder; sudo touch "$root/dev/ion"; for b in binder hwbinder; do sudo ln -sfn binderfs/$b "$root/dev/$b"; done
boot=$(cat "$root/system/etc/boot_class_path.txt"):/system/framework/engine.jar
sudo python3 "$(dirname "$0")/dns_on_linux.py" "$root/dev/socket/dnsproxyd" > /dev/null 2>&1 &
sed -n "${part/\//\~}p" "${APPS:-$(dirname "$0")/apps.txt}" | while read -r app steps; do
  # "engine.home:store": a part of the system, and a name for the pictures.
  word=/data/apps/$app.apk
  if [[ $app == engine.* ]]; then
    word=${app%%:*}; app=${app/:/-}
  else
    [ -f "$apks/$app.apk" ] || continue
    cp "$apks/$app.apk" "$root/data/apps/"
  fi
  n=0; list=(); options=()
  for step in $steps; do
    [ "$step" != shot ] || { n=$((n + 1)); step=shot=/data/apps/$app-$n.png; }
    [[ $step != except=* ]] || continue  # (for the comparison on Windows)
    if [[ $step == intent=* ]]; then options+=("--$step"); else list+=("$step"); fi
  done
  sudo rm -f "$root/dev/socket/logdw"
  sudo python3 "$(dirname "$0")/../tools/logd.py" "$root/dev/socket/logdw" > log.txt 2>&1 & sleep 0.7
  sudo mkdir -p "$root/data/system"; heard=$root/data/system/sound.raw; sudo rm -f "$heard"; sudo touch "$heard"; sudo chmod 666 "$heard"
  sudo mkdir -p "$root/data/system/permissions"; echo microphone=true | sudo tee "$root/data/system/permissions/org.example.checks" > /dev/null
  python3 -c 'import array, math, sys; array.array("f", (0.3 * math.sin(i * math.pi / 8) for i in range(16000))).tofile(sys.stdout.buffer)' |
    sudo tee "$root/data/system/microphone.raw" > /dev/null
  code=0; unset TRACE
  [ "$app" != "${TRACED:-}" ] || export TRACE=trace.txt TRACE_HOW="-e trace=!futex,read,write,ioctl,madvise,mprotect,epoll_pwait"
  LIMIT_SIGNAL=SEGV LIMIT=${LIMIT:-20} bash "$(dirname "$0")/../tools/run_on_linux.sh" "$root" \
    /apex/com.android.art/bin/dalvikvm64 "-Xbootclasspath:$boot" "-Xbootclasspath-locations:$boot" \
    -Xusejit:false -XX:NativeBridge=libengine_bridge.so -Xforce-nb-testing -Ximage:/none -Xmx512m -XX:HeapGrowthLimit=256m -XX:LargeObjectSpace=map engine.Main --verbose "${options[@]}" "$word" "${list[@]}" quit \
    > out.txt 2>&1 < /dev/null || code=$?
  echo "######## $app: exit $code"
  grep -v '^$\|not done' out.txt | cut -c1-300 | head -${LINES_SHOWN:-45}
  [ -z "${TRACE:-}" ] || { echo "==== calls that Linux does not know"; sudo grep ENOSYS trace.txt | cut -c1-200 | sort | uniq -c | head -20; sudo grep -i "seccomp\|NO_NEW_PRIVS" trace.txt | cut -c1-200 | head -5; }
  [ ! -s "$heard" ] || python3 "$(dirname "$0")/hear.py" "$heard"; sudo rm -f "$heard"
  echo "==== not done"; grep -o 'not done: .*' out.txt | cut -c11- | sort -u | tr '\n' ' '
  echo; echo "==== log"
  grep '^[EFW]\|^D.*\(CCodec\|Codec2\|MediaCodec\|NuPlayer\)' log.txt | grep -v 'runtime.cc:\|hiddenapi: \|setting boot class path\|RippleDrawable\|GraphicsEnv\|/none\|cutils-trace\|Core settings\|OverlayConfig\|oat file name\|Aconfig\|PackageParser: Unknown\|FeatureFlagsImplExport\|registerForNotif\|ServiceSingleton\|OnBackInvokedCallback is' | cut -c1-260 | uniq | head -${LINES_SHOWN:-45}
  cp "$root"/data/apps/"$app"-*.png "$out/" 2> /dev/null
done
sudo pkill -f dns_on_linux.py
exit 0
