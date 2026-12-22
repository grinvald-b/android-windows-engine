#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs programs.txt on Linux: its output is what Windows must give too.
set -euo pipefail
here=$(dirname "$(realpath "$0")"); root=$1; out=$2; mkdir -p "$out"
boot=$(cat "$here/boot_class_path.txt")
cp "$here/programs.txt" "$here/boot_class_path.txt" "$out/"
failed=0
while IFS=$'\t' read -r name command; do
  command=${command/@boot/-Xbootclasspath:$boot -Xbootclasspath-locations:$boot}
  set -f; bash "$here/../tools/run_on_linux.sh" "$root" $command > "$out/$name.txt" 2> err.txt < /dev/null || { echo "$name failed"; tail -c 3000 "$out/$name.txt" err.txt; failed=1; }
  echo "== $name"; head -c 1200 "$out/$name.txt"; echo
done < "$here/programs.txt"
exit $failed
