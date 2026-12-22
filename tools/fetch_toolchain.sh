#!/usr/bin/env bash
# Downloads the pinned llvm-mingw release and checks its SHA-256.
set -euo pipefail
version=20261215
sha=7f4e94c4c3a22644d55d161c15c3c0cb4aae2373a83af87e460bb8c0af7058be
name="llvm-mingw-$version-ucrt-ubuntu-22.04-x86_64"
dest="${1:?destination directory}"
[ -x "$dest/bin/x86_64-w64-mingw32-clang++" ] && exit 0
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
curl -fsSL --retry 3 -o "$tmp/t.tar.xz" \
  "https://github.com/mstorsjo/llvm-mingw/releases/download/$version/$name.tar.xz"
echo "$sha  $tmp/t.tar.xz" | sha256sum -c -
mkdir -p "$dest"; tar -xJf "$tmp/t.tar.xz" -C "$dest" --strip-components=1
