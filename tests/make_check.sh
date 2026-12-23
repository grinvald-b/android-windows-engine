#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Compiles Hello.java, Check.java and Network.java into one jar with dex code.
set -euo pipefail
here=$(dirname "$(realpath "$0")"); out=$(realpath -m "$1"); tmp=$(mktemp -d)
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
lib=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
javac -nowarn -encoding UTF-8 --release 11 -d "$tmp" "$here"/java/{Hello,Check,Network}.java
"$bt/d8" --release --min-api 26 --lib "$lib" --output "$tmp" "$tmp"/*.class
cp "$here/fork.sh" "$(dirname "$out")/"
ndk=$(ls -d "$ANDROID_HOME"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin | sort -V | tail -1)
"$ndk/x86_64-linux-android34-clang" -O2 -Wall -Werror -o "$(dirname "$out")/fork" "$here/fork.c"
rm -f "$out"; (cd "$tmp" && zip -q "$out" classes.dex); rm -rf "$tmp"
