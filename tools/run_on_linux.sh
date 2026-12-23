#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs an Android program from a make_root.sh folder on Linux itself, as the
# reference for what the engine must do.  TRACE=<file> records system calls
# (TRACE_HOW: options of strace).  MORE_ENV: one more variable.
#
#   run_on_linux.sh <root> <program> [arguments]
root=$1; shift
for d in null zero urandom random tty; do [ -e "$root/dev/$d" ] || sudo cp -a "/dev/$d" "$root/dev/"; done
# Terminals of its own.
if ! mountpoint -q "$root/dev/pts"; then
  sudo mkdir -p "$root/dev/pts"; sudo mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "$root/dev/pts"
  sudo ln -sf pts/ptmx "$root/dev/ptmx"
fi
[ ! -f "$root/dev/__properties__" ] || sudo chown 0:0 "$root/dev/__properties__"
mkdir -p "$root/proc"; mountpoint -q "$root/proc" || sudo mount -t proc proc "$root/proc"
mapfile -t env < <(grep -v '^#' "$(dirname "$0")/android.env")
trace=(); [ -z "${TRACE:-}" ] || trace=(strace -f ${TRACE_HOW:--s 400} -o "$TRACE")
# (An app may give some of its threads more of the processor, as on a phone.)
sudo prlimit --nice=40:40 env -i PATH="$PATH" "${env[@]}" ${MORE_ENV:+"$MORE_ENV"} timeout -k 10 -s "${LIMIT_SIGNAL:-TERM}" "${LIMIT:-60}" "${trace[@]}" chroot "$root" "$@"
