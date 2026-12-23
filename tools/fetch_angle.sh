#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# ANGLE: OpenGL ES on top of the graphics of Windows (BSD licence).  Taken from a
# pinned release of Electron, the last one that has it as files of its own.
#   fetch_angle.sh <folder>
set -euo pipefail
version=43.10.1
sha=ff9986831bf094c492caa2cfc34c0a8a769841f0973866f23f24388b8041c15a
dest=${1:?folder}
[ -f "$dest/libGLESv2.dll" ] && exit 0
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
curl -fsSL --retry 3 -o "$tmp/e.zip" "https://github.com/electron/electron/releases/download/v$version/electron-v$version-win32-x64.zip"
echo "$sha  $tmp/e.zip" | sha256sum -c -
mkdir -p "$dest"
unzip -qoj "$tmp/e.zip" libEGL.dll libGLESv2.dll d3dcompiler_47.dll LICENSES.chromium.html -d "$dest"
ls -l "$dest"
