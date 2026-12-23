#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds an app that has native code for ARM64 only:  build.sh <output.apk>
set -euo pipefail
here=$(dirname "$(realpath "$0")"); out=$(realpath -m "$1"); tmp=$(mktemp -d)
ndk=${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}
cxx=("$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang++" -O2 -Wall -std=c++17 -shared -fPIC -static-libstdc++ -Wl,-z,max-page-size=16384)
mkdir -p "$tmp/lib/arm64-v8a"
"${cxx[@]}" -o "$tmp/lib/arm64-v8a/libbase_arm.so" "$here/native/base.cc"
"${cxx[@]}" -o "$tmp/lib/arm64-v8a/libcalc.so" "$here/native/calc.cc" -L"$tmp/lib/arm64-v8a" -lbase_arm
ADD=$tmp bash "$here/../app/build.sh" "$out" "$here"
unzip -l "$out" | grep '\.so'; rm -rf "$tmp"
