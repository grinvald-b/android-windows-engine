#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The files that tests/install.ps1 tries to install:  make_installs.sh <folder>
set -euo pipefail
here=$(dirname "$(realpath "$0")"); mkdir -p "$1"; out=$(realpath "$1"); tmp=$(mktemp -d)
build() { bash "$here/app/build.sh" "$out/$1.apk"; }
KEY=$tmp/one build 1
VERSION=2 KEY=$tmp/one build 2
VERSION=3 KEY=$tmp/two build other
VERSION=3 UNSIGNED=1 build unsigned
mkdir -p "$tmp/add/lib/armeabi-v7a"; head -c 5000 /dev/urandom > "$tmp/add/lib/armeabi-v7a/libphone.so"
VERSION=3 KEY=$tmp/one ADD=$tmp/add build arm
VERSION=3 KEY=$tmp/one build 3
size=$(stat -c %s "$out/3.apk")
head -c $((size / 2)) "$out/3.apk" > "$out/half.apk"
# One changed byte, where the pictures and the code are.
cp "$out/3.apk" "$out/changed.apk"
at=$((size / 3)); byte=$(od -An -tu1 -j $at -N 1 "$out/changed.apk")
printf "\\x$(printf %x $(((byte + 1) % 256)))" | dd of="$out/changed.apk" bs=1 seek=$at conv=notrunc 2> /dev/null
rm "$out/3.apk"; echo 'I am not an app' > "$out/text.apk"; : > "$out/empty.apk"
rm -rf "$tmp"; ls -la "$out"
