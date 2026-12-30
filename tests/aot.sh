#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# How long Android's compiler needs for the framework, and what it gives:  aot.sh <root>
set -uo pipefail
root=$1
sudo cp -r /dev/null /dev/zero /dev/urandom "$root/dev/" 2> /dev/null
python3 tools/make_properties.py properties "$root/system/build.prop" tools/engine.prop
sudo cp properties "$root/dev/__properties__"
bash framework/build.sh "$root" > build.txt 2>&1 || tail -20 build.txt
bash tests/app/build.sh hello.apk; sudo cp hello.apk "$root/data/"
ls -la "$root"/system/etc/*.prof "$root"/system/etc/preloaded-classes "$root"/system/etc/dirty-image-objects "$root"/apex/com.android.art/etc/*.prof "$root"/apex/com.android.art/bin
bcp=$(cat "$root/system/etc/boot_class_path.txt"):/system/framework/engine.jar
sudo mkdir -p "$root/data/boot/x86_64"
sudo python3 tools/logd.py "$root/dev/socket/logdw" > log.txt 2>&1 &
args=(--instruction-set=x86_64 --instruction-set-variant=x86_64 --instruction-set-features=default
  --runtime-arg "-Xbootclasspath:$bcp" --runtime-arg "-Xbootclasspath-locations:$bcp" --runtime-arg -Xms64m --runtime-arg -Xmx1024m
  --base=0x70000000 --image=/data/boot/x86_64/boot.art --oat-file=/data/boot/x86_64/boot.oat --image-format=uncompressed
  --android-root=/system --avoid-storing-invocation --abort-on-hard-verifier-error)
IFS=: read -ra jars <<< "$bcp"; for j in "${jars[@]}"; do args+=("--dex-file=$j" "--dex-location=$j"); done
for p in /apex/com.android.art/etc/boot-image.prof /system/etc/boot-image.prof; do [ -f "$root$p" ] && args+=("--profile-file=$p"); done
[ -f "$root/system/etc/preloaded-classes" ] && args+=(--preloaded-classes=/system/etc/preloaded-classes)
[ -f "$root/system/etc/dirty-image-objects" ] && args+=(--dirty-image-objects=/system/etc/dirty-image-objects)
run() { LIMIT=600 bash tools/run_on_linux.sh "$root" "$@"; }
for filter in speed-profile speed; do
  echo "==== $filter"; sudo rm -f "$root"/data/boot/x86_64/*
  time run /apex/com.android.art/bin/dex2oat64 "${args[@]}" "--compiler-filter=$filter" 2>&1 | cut -c1-300 | tail -30
  sudo du -sh "$root/data/boot/x86_64"; ls -la "$root/data/boot/x86_64" | head -12
  for image in /none /data/boot/boot.art; do
    echo "==== run with $image"
    time run /apex/com.android.art/bin/dalvikvm64 "-Xbootclasspath:$bcp" "-Xbootclasspath-locations:$bcp" -Xusejit:false "-Ximage:$image" -Xmx512m -XX:HeapGrowthLimit=256m -XX:LargeObjectSpace=map engine.Main --verbose /data/hello.apk shot=/data/1.png quit 2>&1 | grep -v 'not done\|hiddenapi' | cut -c1-300 | tail -25
  done
done
echo ==== log; grep -i 'image\|oat\|dex2oat' log.txt | cut -c1-400 | sort | uniq -c | sort -rn | head -60
exit 0
