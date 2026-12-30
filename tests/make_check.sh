#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Compiles Hello.java, Check.java and Network.java into one jar with dex code,
# and the small programs in C and in Go next to it.
set -euo pipefail
here=$(dirname "$(realpath "$0")"); out=$(realpath -m "$1"); tmp=$(mktemp -d)
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
lib=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
javac -nowarn -encoding UTF-8 --release 11 -d "$tmp" "$here"/java/{Hello,Check,Network}.java
"$bt/d8" --release --min-api 26 --lib "$lib" --output "$tmp" "$tmp"/*.class
cp "$here/fork.sh" "$(dirname "$out")/"
ndk=$(ls -d "$ANDROID_HOME"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin | sort -V | tail -1)
for one in sync fork forks busy made remap links left tty names rename watch again users ping binder work code mapped; do "$ndk/x86_64-linux-android34-clang" -O2 -Wall -Werror -o "$(dirname "$out")/$one" "$here/$one.c"; done
# (as the libraries in Go of apps: with the C library, and position-independent)
(cd "$here/go" && CGO_ENABLED=1 GOOS=android GOARCH=amd64 CC="$ndk/x86_64-linux-android34-clang" \
  go build -trimpath -o "$(dirname "$out")/gocheck" main.go)
rm -f "$out"; (cd "$tmp" && zip -q "$out" classes.dex); rm -rf "$tmp"
