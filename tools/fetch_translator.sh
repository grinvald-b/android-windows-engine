#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The translator of ARM64 code: Digitalis, which adds ARM64 to Berberis of the
# Android Open Source Project (Apache License 2.0).  A pinned build for Android 17.
#   fetch_translator.sh <root>
set -euo pipefail
name=android17-2026-11-23-5d66dd11
sha=682125b347789f65559669d3cfccb6ce84b59900c9923b89d3c092a19b8e7725
root=${1:?folder}
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
curl -fsSL --retry 3 -o "$tmp/t.tar.gz" "https://github.com/DigitalisX64/digitalis_prebuilts/releases/download/$name/digitalis-prebuilts-$name.tar.gz"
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
