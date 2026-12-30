#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The files that tests/install.ps1 tries to install:  make_installs.sh <folder>
set -euo pipefail
here=$(dirname "$(realpath "$0")"); mkdir -p "$1"; out=$(realpath "$1"); tmp=$(mktemp -d)
build() { bash "$here/app/build.sh" "$out/$1.apk"; }
# Libraries that are packed, so that an installation has to write them.
mkdir -p "$tmp/many/lib/x86_64"; for n in 1 2 3 4 5 6; do head -c 1500000 /dev/urandom | base64 -w0 > "$tmp/many/lib/x86_64/libmany$n.so"; done
KEY=$tmp/one ADD=$tmp/many build 1
VERSION=2 KEY=$tmp/one ADD=$tmp/many build 2
# One of them is damaged, and who made the app signed it like that.
VERSION=3 UNSIGNED=1 ADD=$tmp/many build library
python3 - "$out/library.apk" <<'END'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z: one = z.getinfo('lib/x86_64/libmany4.so')
assert one.compress_type == zipfile.ZIP_DEFLATED
with open(sys.argv[1], 'r+b') as f:
    f.seek(one.header_offset + 1000 + one.compress_size // 2)
    f.write(b'\xff' * 64)
END
"$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/apksigner" sign --ks "$tmp/one" --ks-pass pass:testing --v1-signing-enabled false "$out/library.apk"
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
