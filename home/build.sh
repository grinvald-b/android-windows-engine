#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds the home screen (with the store and the settings) and the browser into
# a make_root.sh folder, after framework/build.sh.  Needs the Android SDK.
#
#   build.sh <root>
set -euo pipefail
all=$(dirname "$(dirname "$(realpath "$0")")"); root=$(realpath "$1"); tmp=$(mktemp -d)
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
lib=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
keytool -genkeypair -keystore "$tmp/key" -storepass android -keypass android -alias home -keyalg RSA -validity 9999 -dname CN=Home 2> /dev/null

# app <package> <folder with the manifest> <folder of Java or file>...
# All apps have the look and the words of the home screen, and the Java package engine.home.
app() {
  local name=$1 here=$all/$2 out=$tmp/$1; shift 2
  mkdir -p "$out/classes"
  local res=("$tmp/home.zip")
  if [ "$here" != "$all/home" ]; then
    "$bt/aapt2" compile --dir "$here/res" -o "$out/res.zip"
    res+=("$out/res.zip")
  fi
  "$bt/aapt2" link -I "$lib" --manifest "$here/AndroidManifest.xml" --custom-package engine.home --java "$out/gen" -o "$out/app.apk" "${res[@]}"
  javac -nowarn -Xlint:none -encoding UTF-8 --release 17 -classpath "$lib" -d "$out/classes" $(find "$@" "$out/gen" -name '*.java')
  "$bt/d8" --release --min-api 35 --lib "$lib" --output "$out" $(find "$out/classes" -name '*.class') 2>&1 | grep -v '^Warning\|^Missing\|^$' || true
  (cd "$out" && zip -q app.apk classes.dex)
  "$bt/zipalign" -f 4 "$out/app.apk" "$out/aligned.apk"
  "$bt/apksigner" sign --ks "$tmp/key" --ks-pass pass:android --out "$out/base.apk" "$out/aligned.apk"
  sudo mkdir -p "$root/system/app/$name"
  sudo cp "$out/base.apk" "$root/system/app/$name/base.apk"
}

"$bt/aapt2" compile --dir "$all/home/res" -o "$tmp/home.zip"
app engine.home home "$all/home/java"
app engine.browser browser "$all/browser/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
app engine.devices devices "$all/devices/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
app engine.files files "$all/files/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
app engine.contacts contacts "$all/contacts/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
app engine.calendar calendar "$all/calendar/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
app engine.camera camera "$all/camera/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
app engine.clock clock "$all/clock/java" "$all/home/java/engine/home/Ui.java" "$all/home/java/engine/home/Tones.java"
rm -rf "$tmp"
