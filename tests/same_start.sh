#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Every place that starts ART with the way to the translator must also tell it to keep that way open:
# without -Xforce-nb-testing ART closes it at once, and no app with code for ARM64 finds its libraries.
set -euo pipefail
cd "$(dirname "$0")/.."
failed=0
for f in $(git grep -l 'NativeBridge=libengine_bridge' -- runtime setup tests tools ':!tests/same_start.sh'); do
  a=$(grep -o 'NativeBridge=libengine_bridge' "$f" | wc -l); b=$(grep -o -- '-Xforce-nb-testing' "$f" | wc -l)
  echo "$f: $a times, $b of them open"
  [ "$a" = "$b" ] || { echo "::error file=$f::ART starts without -Xforce-nb-testing"; failed=1; }
done
exit $failed
