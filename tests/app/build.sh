#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds a test app as any app is built, with Google's SDK:  build.sh <output.apk> [folder]
set -euo pipefail
here=$(realpath "${2:-$(dirname "$0")}"); out=$(realpath -m "$1"); tmp=$(mktemp -d)
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
lib=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
"$bt/aapt2" compile --dir "$here/res" -o "$tmp/res.zip"
"$bt/aapt2" link -I "$lib" --manifest "$here/AndroidManifest.xml" --java "$tmp/gen" -o "$tmp/app.apk" "$tmp/res.zip"
mkdir "$tmp/classes"
javac -nowarn -encoding UTF-8 --release 11 -classpath "$lib" -d "$tmp/classes" $(find "$here/java" "$tmp/gen" -name '*.java')
"$bt/d8" --release --min-api 26 --lib "$lib" --output "$tmp" $(find "$tmp/classes" -name '*.class')
(cd "$tmp" && zip -q app.apk classes.dex)
"$bt/zipalign" -f 4 "$tmp/app.apk" "$tmp/aligned.apk"
keytool -genkeypair -keystore "$tmp/key" -storepass testing -keypass testing -alias test -keyalg RSA -validity 9999 -dname CN=Test 2> /dev/null
"$bt/apksigner" sign --ks "$tmp/key" --ks-pass pass:testing --out "$out" "$tmp/aligned.apk"
rm -rf "$tmp"
