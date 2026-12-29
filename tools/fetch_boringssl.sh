#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# BoringSSL, the library with which Android itself does all of its cryptography, built for Windows: runtime/keeper.cc
# works with the keys of apps.  The commit is pinned, and git knows its contents by it.
#   LLVM_MINGW=<tool chain> fetch_boringssl.sh <folder>    gives <folder>/include and <folder>/libcrypto.a
set -euo pipefail
commit=fe3680cc59ef7c79d85ecb53c60b7b4b75aea028  # 0.20260526.0
here=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "${1:?folder}"; dest=$(cd "$1" && pwd)
[ -f "$dest/libcrypto.a" ] && exit 0
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
git init -q "$tmp/src"; cd "$tmp/src"
git fetch -q --depth 1 https://github.com/google/boringssl "$commit"; git checkout -q FETCH_HEAD
[ "$(git rev-parse HEAD)" = "$commit" ]
# (Without assembly: that needs another assembler.  The way of the parts in C does not depend on the secret either.)
cmake -S . -B "$tmp/build" -G Ninja -DCMAKE_TOOLCHAIN_FILE="$here/cmake/llvm-mingw.cmake" -DCMAKE_BUILD_TYPE=Release -DOPENSSL_NO_ASM=1 \
  -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF -DCMAKE_C_FLAGS="-D_WIN32_WINNT=0x0A00" -DCMAKE_CXX_FLAGS="-D_WIN32_WINNT=0x0A00 -Wno-error" > "$tmp/told.txt" || { cat "$tmp/told.txt"; exit 1; }
cmake --build "$tmp/build" --target crypto > "$tmp/told.txt" || { grep -A12 'error:\|FAILED' "$tmp/told.txt" | head -80; exit 1; }
cp -r include "$dest/"; cp LICENSE "$dest/"; cp "$(find "$tmp/build" -name libcrypto.a)" "$dest/"
ls -l "$dest"
