#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds a test app as any app is built, with Google's SDK:  build.sh <output.apk> [folder]
# VERSION=2: that version; KEY=file: signed with it (made if it is not there);
# PACKAGE=name: with another name; TARGET=37: made for that version of Android; UNSIGNED=1: not signed; NORMAL_HEAP=1: without android:largeHeap; WITHOUT=pattern: without the permissions that have it in their name; ADD=folder: with those files.
set -euo pipefail
here=$(realpath "${2:-$(dirname "$0")}"); out=$(realpath -m "$1"); tmp=$(mktemp -d)
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
lib=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
"$bt/aapt2" compile --dir "$here/res" -o "$tmp/res.zip"
sed ${TARGET:+-e "s/targetSdkVersion=\"[0-9]*\"/targetSdkVersion=\"$TARGET\"/"} ${NORMAL_HEAP:+-e 's/ android:largeHeap="true"//'} ${WITHOUT:+-E -e "/uses-permission.*($WITHOUT)/d"} -e "" "$here/AndroidManifest.xml" > "$tmp/AndroidManifest.xml"
"$bt/aapt2" link -I "$lib" --manifest "$tmp/AndroidManifest.xml" --java "$tmp/gen" ${VERSION:+--version-code $VERSION --version-name $VERSION.0 --replace-version} ${PACKAGE:+--rename-manifest-package $PACKAGE} -o "$tmp/app.apk" "$tmp/res.zip"
mkdir "$tmp/classes"
javac -nowarn -encoding UTF-8 --release 11 -classpath "$lib" -d "$tmp/classes" $(find "$here/java" "$tmp/gen" -name '*.java')
"$bt/d8" --release --min-api 26 --lib "$lib" --output "$tmp" $(find "$tmp/classes" -name '*.class')
(cd "$tmp" && zip -q app.apk classes.dex)
if compgen -G "$here/native/*.c" > /dev/null; then
  ndk=$(ls -d "$ANDROID_HOME"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin | sort -V | tail -1); mkdir -p "$tmp/lib/x86_64"
  "$ndk/x86_64-linux-android26-clang" -shared -fPIC -O2 -Wall -Werror -o "$tmp/lib/x86_64/libown.so" "$here"/native/*.c -landroid -lEGL -lGLESv3
  (cd "$tmp" && zip -q app.apk lib/x86_64/libown.so)
fi
[ -z "${ADD:-}" ] || (cd "$ADD" && zip -qr "$tmp/app.apk" .)
"$bt/zipalign" -f 4 "$tmp/app.apk" "$tmp/aligned.apk"
if [ -n "${UNSIGNED:-}" ]; then
  cp "$tmp/aligned.apk" "$out"
else
  key=${KEY:-$tmp/key}
  [ -f "$key" ] || keytool -genkeypair -keystore "$key" -storepass testing -keypass testing -alias test -keyalg RSA -validity 9999 -dname CN=Test 2> /dev/null
  "$bt/apksigner" sign --ks "$key" --ks-pass pass:testing --out "$out" "$tmp/aligned.apk"
fi
rm -rf "$tmp"
