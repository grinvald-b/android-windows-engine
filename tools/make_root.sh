#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Makes the Android root folder that the engine runs, from the open source
# (AOSP) Android 17 system image in Google's SDK.  Linux only, needs sudo.
#
#   make_root.sh <output folder>
#
# Symbolic links are not put in the folder, since Windows folders and zip files
# lose them: they are listed in <output folder>/links.txt, "path<TAB>target".
set -euo pipefail
out=$(realpath -m "$1"); here=$(dirname "$(realpath "$0")"); work=$(mktemp -d)
pkg="system-images;android-37.0;default;x86_64"
image="$ANDROID_HOME/system-images/android-37.0/default/x86_64/system.img"
if [ ! -f "$image" ]; then
  # Never answers a licence question: this works only where it was accepted.
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "$pkg" < /dev/null > "$work/log" 2>&1 || true
  [ -f "$image" ] || { tail -20 "$work/log"; echo "could not get $pkg"; exit 1; }
fi
grep Pkg.Revision "$(dirname "$image")/source.properties"
mkdir -p "$work/img" "$work/sys" "$out"
python3 "$here/read_image.py" "$image" "$work/img"
sudo mount -o loop,ro "$work/img/system.img" "$work/sys"
s="$work/sys/system"
mkdir -p "$out"/{system/bin,apex,data,dev,linkerconfig,tmp}
sudo cp -a "$s/lib64" "$s/etc" "$s/build.prop" "$out/system/"
sudo cp -a "$s"/bin/{linker64,sh,toybox} "$out/system/bin/"
sudo rm -rf "$out/system/lib64/bootstrap"
for name in art runtime i18n tzdata os.statsd conscrypt; do
  a="com.android.$name"
  mkdir -p "$work/$a" "$work/$a.m"
  sudo unzip -qo "$s/apex/$a.apex" -d "$work/$a"
  sudo mount -o loop,ro "$work/$a/apex_payload.img" "$work/$a.m"
  sudo mkdir -p "$out/apex/$a"; sudo cp -a "$work/$a.m/." "$out/apex/$a/"
  sudo umount "$work/$a.m"
done
sudo umount "$work/sys"
sudo chown -R "$(id -u):$(id -g)" "$out"; chmod -R u+rwX "$out"; rm -rf "$out"/apex/*/lost+found
sudo rm -rf "$work"
cp "$here/android.env" "$out/android.env"
cp "$here/ld.config.txt" "$out/linkerconfig/ld.config.txt"
# The system libraries that programs may load.  The rest (graphics, media and so
# on) need parts of Android that the engine does not have yet.
cp "$here/public.libraries.txt" "$out/system/etc/public.libraries.txt"
ln -s /system/bin "$out/bin"; ln -s /system/etc "$out/etc"
(cd "$out"; find . -type l -printf '/%P\t%l\n' | sort > links.txt)
du -sh "$out"
