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
  if [ "$name" = binder ]; then
    sudo modprobe binder_linux 2> /dev/null || { sudo apt-get -qq update; sudo apt-get -qq install -y "linux-modules-extra-$(uname -r)"; sudo modprobe binder_linux; } > /dev/null
    sudo mkdir -p "$root/dev/binderfs"; sudo mount -t binder binder "$root/dev/binderfs"
    [ -e "$root/dev/binderfs/binder" ] || sudo python3 - "$root/dev/binderfs/binder-control" <<< 'if 1:
      import fcntl, sys  # BINDER_CTL_ADD
      fcntl.ioctl(open(sys.argv[1]), 0xC1086201, bytearray(b"binder".ljust(264, b"\0")))'
    sudo ln -sf binderfs/binder "$root/dev/binder"
  fi
  # (Linux lets only the groups of this list ping, and Android all of them)
  [ "$name" != ping ] || sudo sysctl -qw net.ipv4.ping_group_range="0 2147483647"
  set -f; bash "$here/../tools/run_on_linux.sh" "$root" $command > "$out/$name.txt" 2> err.txt < /dev/null || { echo "$name failed"; tail -c 3000 "$out/$name.txt" err.txt; failed=1; }
  [ "$name" != binder ] || { sudo rm "$root/dev/binder"; sudo umount "$root/dev/binderfs"; }
  echo "== $name"; head -c 1200 "$out/$name.txt"; echo
done < "$here/programs.txt"
exit $failed
