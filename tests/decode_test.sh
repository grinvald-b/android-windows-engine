#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Our decoder must see the same instructions as llvm-objdump.
set -euo pipefail
here=$(dirname "$(realpath "$0")"); root=$(realpath "$1"); work=$(mktemp -d); cd "$work"
g++ -O2 -o decode_test "$here/decode_test.cc" "$here/../runtime/x86.cc"
g++ -O2 -Wall -Wextra -Wno-unused-function -o made_test "$here/made_test.cc" "$here/../runtime/made.cc" "$here/../runtime/x86.cc"
failed=0
./made_test 300 || failed=1
objdump=$(ls -d "$ANDROID_HOME"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objdump | tail -1)
for f in art/lib64/lib{art,c++,openjdk}.so runtime/lib64/bionic/lib{c,m}.so runtime/bin/linker64 \
         conscrypt/lib64/libcrypto.so i18n/lib64/libicui18n.so; do
  ./decode_test "$root/apex/com.android.$f" | sort > ours
  # (objdump prints some prefixes as instructions of their own)
  "$objdump" -d --no-show-raw-insn "$root/apex/com.android.$f" | grep -P '^ *[0-9a-f]+:' |
    awk -F'\t' '!skip{print} {skip = ($2 ~ /^(lock|rep|repne|data16|notrack|wait) *$/)}' |
    grep -v '<unknown>' > theirs
  # Zero padding before a function makes objdump lose the function's first
  # instructions ("addb %al, (%rax)" and then nonsense), so those do not count.
  python3 - > missed <<'PY'
ours = {int(line.split()[0], 16) for line in open("ours")}
skip = 0
for line in open("theirs"):
    at = int(line.split(":")[0], 16)
    if "addb\t%al, (%rax)" in line or ("addb\t" in line and at % 16 == 15):
        skip = max(skip, at + 64)
    if at >= skip and at not in ours:
        print(f"{at:x}")
PY
  missed=$(wc -l < missed)
  a="$(grep -c ' syscall$' ours || true) $(grep -c ' gs$' ours || true)"
  b="$(grep -cP '\tsyscall' theirs || true) $(grep -c '%gs:' theirs || true)"
  echo "$f: $(wc -l < theirs) instructions, $missed missed; syscall and gs: $a, objdump $b"
  for m in $(head -8 missed); do grep -m1 -B1 -P "^ *$m:" theirs; done
  [ "$missed" -le 20 ] || failed=1
done
exit $failed
