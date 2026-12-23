#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds an app that has native code for ARM64 only:  build.sh <output.apk>
# and with BOTH=1 another one, org.example.both, that has the same for x86-64 too.
set -euo pipefail
here=$(dirname "$(realpath "$0")"); out=$(realpath -m "$1"); tmp=$(mktemp -d)
ndk=${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}
cxx=(-O2 -Wall -std=c++17 -fPIC -static-libstdc++ -Wl,-z,max-page-size=16384)
for kind in arm64-v8a:aarch64 ${BOTH:+x86_64:x86_64}; do
  to=$tmp/lib/${kind%:*}; compiler=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/${kind#*:}-linux-android26-clang++
  mkdir -p "$to"
  "$compiler" "${cxx[@]}" -shared -o "$to/libbase_arm.so" "$here/native/base.cc"
  "$compiler" "${cxx[@]}" -shared -o "$to/libcalc.so" "$here/native/calc.cc" -L"$to" -lbase_arm
  "$compiler" "${cxx[@]}" -o "$to/libprogram.so" "$here/native/program.cc" -L"$to" -lbase_arm
done
PACKAGE=${BOTH:+org.example.both} ADD=$tmp bash "$here/../app/build.sh" "$out" "$here"
unzip -l "$out" | grep '\.so'; rm -rf "$tmp"
