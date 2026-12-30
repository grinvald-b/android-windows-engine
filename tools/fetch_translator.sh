#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The translator of ARM64 code: Digitalis, which adds ARM64 to Berberis of the
# Android Open Source Project (Apache License 2.0).  A pinned build for Android 17, which the branch "translator2"
# made of sources newer than the last official build (2026-11-23): that one writes wrong numbers in code that runs often.
#   fetch_translator.sh <root>
set -euo pipefail
name=translator-android17-2026-12-24-29380704
sha=3c69b2e553992e6484f2803b5ef603a65c93855cd6a268b8fa945ec4a38ea80c
root=${1:?folder}
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
curl -fsSL --retry 3 -o "$tmp/t.tar.gz" "https://github.com/grinvald-b/android-windows-engine/releases/download/$name/$name.tar.gz"
echo "$sha  $tmp/t.tar.gz" | sha256sum -c -
tar -C "$tmp" -xzf "$tmp/t.tar.gz"
from=$tmp/digitalis-prebuilts/system
as=(sudo); [ -w "$root" ] && [ -w "$root/system" ] && as=()
"${as[@]}" mkdir -p "$root/system/lib64/arm64" "$root/system/bin/arm64" "$root/system/etc"
"${as[@]}" cp "$from"/lib64/*.so "$root/system/lib64/"
"${as[@]}" cp "$from"/lib64/arm64/*.so "$root/system/lib64/arm64/"
"${as[@]}" cp "$from"/bin/arm64/{app_process64,linker64} "$root/system/bin/arm64/"
"${as[@]}" cp "$from"/bin/berberis_program_runner{,_binfmt_misc}_arm64 "$root/system/bin/"
"${as[@]}" cp "$from/etc/ld.config.arm64.txt" "$root/system/etc/"
"${as[@]}" chmod -R a+rX "$root"/system/bin/berberis_program_runner{,_binfmt_misc}_arm64 "$root/system/lib64/arm64" "$root/system/bin/arm64"
du -sh "$from"; find "$from" -name '*.so' | wc -l
