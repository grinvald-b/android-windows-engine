#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds the engine's part of Android into a make_root.sh folder: engine.jar and
# libengine.so.  Needs the Android SDK and NDK.
#
#   build.sh <root>
set -euo pipefail
here=$(dirname "$(realpath "$0")"); root=$(realpath "$1"); tmp=$(mktemp -d)
stubs=$root/../stubs.jar
IFS=: read -ra jars < "$root/system/etc/boot_class_path.txt"
[ -f "$stubs" ] || python3 "$here/../tools/make_stubs.py" "$stubs" "${jars[@]/#/$root}"
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
javac -nowarn -Xlint:none -Xmaxerrs 200 -encoding UTF-8 --release 17 -classpath "$stubs" -d "$tmp" "$here"/java/engine/*.java
"$bt/d8" --release --min-api 35 --lib "$stubs" --output "$tmp" $(find "$tmp" -name '*.class') 2>&1 | grep -v '^Warning\|^Missing\|^$' || true
sudo rm -f "$root/system/framework/engine.jar"
(cd "$tmp" && zip -q "$root/system/framework/engine.jar" classes.dex)
ndk=${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}
clang=("$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android35-clang" -O2 -Wall -shared -fPIC -fvisibility=hidden)
"${clang[@]}" -o "$root/system/lib64/libengine.so" "$here/native/engine.c" "$here/native/sound.c" "$here/native/effects.c" "$here/native/dynamics.c" "$here/native/camera.c" "$here/native/player.c" -llog -ldl -lm
"${clang[@]}" -o "$root/system/lib64/libengine_bridge.so" "$here/native/bridge.c" -llog -ldl
"${clang[@]}" -fvisibility=default -o "$root/system/lib64/mapper.engine.so" "$here/native/mapper.c" -llog
sudo mkdir -p "$root/vendor/lib64/egl"; sudo chmod 777 "$root/vendor/lib64/egl"
python3 "$here/../tools/make_gl.py" "$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include" > "$tmp/gl_all.h"
"${clang[@]}" -I "$tmp" -I "$here/native" -o "$root/vendor/lib64/egl/libGLES_engine.so" "$here/native/gl.c" -llog -ldl -lm
rm -rf "$tmp"
