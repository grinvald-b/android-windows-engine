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
python3 "$here/read_image.py" "$image" "$work/img" system product
sudo mount -o loop,ro "$work/img/system.img" "$work/sys"
s="$work/sys/system"
mkdir -p "$out"/{system/bin,apex,data,dev,linkerconfig,tmp}
sudo cp -a "$s"/{lib64,etc,fonts,framework,usr,build.prop} "$out/system/"
sudo cp -a "$s"/bin/{linker64,sh,toybox,toolbox} "$out/system/bin/"
for one in ping ping6; do  # (a new version of Android may have them in toybox)
  if sudo test -f "$s/bin/$one"; then sudo cp -a "$s/bin/$one" "$out/system/bin/"; fi
done
# ls, cat, getprop and the like are links to these two.
# (Only root may look into that folder.)
sudo find "$s/bin" -maxdepth 1 -type l \( -lname "*toybox" -o -lname "*toolbox" \) -exec cp -a -t "$out/system/bin/" {} +
[ -L "$out/system/bin/cat" ]
sudo rm -rf "$out/system/lib64/bootstrap" "$out"/system/framework/{x86_64,x86,oat}
apexes=()
for file in "$s"/apex/*.apex "$s"/apex/*.capex; do
  [ -f "$file" ] || continue
  if [[ $file == *.capex ]]; then
    sudo unzip -qo "$file" original_apex -d "$work"; file=$work/original_apex
  fi
  rm -rf "$work/a"; mkdir -p "$work/a" "$work/m"
  sudo unzip -qo "$file" apex_payload.img apex_manifest.pb -d "$work/a"
  # The first field of the manifest is the name.
  name=$(sudo python3 -c 'import sys; d = open(sys.argv[1], "rb").read(); print(d[2:2 + d[1]].decode())' "$work/a/apex_manifest.pb")
  sudo mount -o ro,loop "$work/a/apex_payload.img" "$work/m"
  sudo mkdir -p "$out/apex/$name"
  sudo rsync -a --exclude=lost+found --exclude=/priv-app --exclude=/app --exclude=/lib \
    --exclude='*.odex' --exclude='*.vdex' --exclude='*.art' --exclude='*.oat' "$work/m/" "$out/apex/$name/"
  sudo umount "$work/m"; apexes+=("$name")
  sudo rm -f "$work/original_apex"
done
# Android's own keepers of the people and of the appointments that all apps share (framework/java/engine/Guests.java).
sudo ls "$s/priv-app" "$s/app" "$work/sys/product/app" "$work/sys/product/priv-app" 2> /dev/null | tr '\n' ' ' || true; echo
for one in ContactsProvider:com.android.providers.contacts CalendarProvider:com.android.providers.calendar; do
  sudo mkdir -p "$out/system/app/${one#*:}"
  sudo cp "$s/priv-app/${one%:*}/${one%:*}.apk" "$out/system/app/${one#*:}/base.apk"
done
sudo umount "$work/sys"
# The app that shows web pages inside other apps.
sudo mount -o loop,ro "$work/img/product.img" "$work/sys"
sudo mkdir -p "$out/system/app/com.android.webview"
sudo cp "$work/sys/app/webview/webview.apk" "$out/system/app/com.android.webview/base.apk"
# Its sounds: for alarms, messages, calls and the camera.  (Two names that differ only in capitals are one in Windows: the first.)
for folder in alarms notifications ringtones ui; do
  sudo mkdir -p "$out/product/media/audio/$folder"
  while read -r one; do sudo cp "$work/sys/media/audio/$folder/$one" "$out/product/media/audio/$folder/"; done \
    < <(sudo ls "$work/sys/media/audio/$folder" | LC_ALL=C sort | awk '!seen[tolower($0)]++')
done
sudo umount "$work/sys"
sudo chown -R "$(id -u):$(id -g)" "$out"; chmod -R u+rwX "$out"; rm -rf "$out"/apex/*/lost+found
sudo rm -rf "$work"
cp "$here/android.env" "$out/android.env"
# Every apex is a place to find libraries, and a namespace that code asks for.
{
  cat "$here/ld.config.txt"
  for name in "${apexes[@]}"; do
    [ -d "$out/apex/$name/lib64" ] || continue
    space=${name//./_}
    [[ $space =~ ^com_android_(art|i18n|conscrypt|os_statsd)$ ]] && continue
    echo "additional.namespaces += $space"
    echo "namespace.default.search.paths += /apex/$name/\${LIB}"
    echo "namespace.$space.isolated = false"
    echo "namespace.$space.visible = true"
    echo "namespace.$space.links = default"
    echo "namespace.$space.link.default.allow_all_shared_libs = true"
  done
} > "$out/linkerconfig/ld.config.txt"
# All jars that apps see as a part of Android, in the order Android has them.
python3 - "$out" <<'PY'
import glob, re, sys
root = sys.argv[1]
jars = []
art = root + "/apex/com.android.art/etc/classpaths/bootclasspath.pb"
rest = sorted(set(glob.glob(root + "/apex/*/etc/classpaths/bootclasspath.pb")) - {art})
for f in [art, root + "/system/etc/classpaths/bootclasspath.pb"] + rest:
    data = open(f, "rb").read()
    # Entries of the list, each beginning with the path: tag, length, path.
    for jar in re.finditer(rb"\x0a(.)(?=(/[ -~]+\.jar))", data, re.S):
        name = data[jar.end(1):jar.end(1) + jar[1][0]].decode()
        if name.endswith(".jar") and name not in jars:
            jars.append(name)
open(root + "/system/etc/boot_class_path.txt", "w").write(":".join(jars) + "\n")
print(len(jars), "boot jars")
PY
python3 "$here/make_properties.py" "$out/dev/__properties__" "$out/system/build.prop" "$here/engine.prop"
# The system libraries that programs may load, as in Android's own list.  Only
# the small ones are loaded before a program asks.
cp "$here/public.libraries.txt" "$out/system/etc/public.libraries.txt"
cp "$here/media_profiles.xml" "$out/system/etc/media_profiles_V1_0.xml"; cp "$here/microg.xml" "$out/system/etc/"
ln -s /system/bin "$out/bin"; ln -s /system/etc "$out/etc"
(cd "$out"; find . -type l -printf '/%P\t%l\n' | sort > links.txt)
du -sh "$out"
