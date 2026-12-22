#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds the home screen, store and settings into a make_root.sh folder, after
# framework/build.sh.  Needs the Android SDK.
#
#   build.sh <root>
set -euo pipefail
here=$(dirname "$(realpath "$0")"); root=$(realpath "$1"); tmp=$(mktemp -d)
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
lib=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
"$bt/aapt2" compile --dir "$here/res" -o "$tmp/res.zip"
"$bt/aapt2" link -I "$lib" --manifest "$here/AndroidManifest.xml" --java "$tmp/gen" -o "$tmp/app.apk" "$tmp/res.zip"
mkdir "$tmp/classes"
javac -nowarn -Xlint:none -encoding UTF-8 --release 17 -classpath "$lib" -d "$tmp/classes" $(find "$here/java" "$tmp/gen" -name '*.java')
"$bt/d8" --release --min-api 35 --lib "$lib" --output "$tmp" $(find "$tmp/classes" -name '*.class') 2>&1 | grep -v '^Warning\|^Missing\|^$' || true
(cd "$tmp" && zip -q app.apk classes.dex)
"$bt/zipalign" -f 4 "$tmp/app.apk" "$tmp/aligned.apk"
keytool -genkeypair -keystore "$tmp/key" -storepass android -keypass android -alias home -keyalg RSA -validity 9999 -dname CN=Home 2> /dev/null
sudo mkdir -p "$root/system/app/engine.home"
"$bt/apksigner" sign --ks "$tmp/key" --ks-pass pass:android --out "$tmp/base.apk" "$tmp/aligned.apk"
sudo cp "$tmp/base.apk" "$root/system/app/engine.home/base.apk"
rm -rf "$tmp"
