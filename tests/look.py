#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Shows the machine code around places where a program stopped.

  look.py <Android folder> <list>

Each line of the list: a library, the bytes at the place (hex, as the engine
writes them after a crash) or its address (@5e287), and how many bytes to show before and after.
"""
import os
import re
import struct
import subprocess
import sys

root, places = sys.argv[1:]


def segments(data):
    at, size, count = struct.unpack_from('<Q', data, 32)[0], *struct.unpack_from('<HH', data, 54)
    for i in range(count):
        kind, _, offset, address, _, length = struct.unpack_from('<IIQQQQ', data, at + i * size)
        if kind == 1:
            yield offset, address, length


for line in open(places, encoding='utf-8'):
    words = line.split()
    if not words or line.startswith('#'):
        continue
    path, before, after = root + words[0], int(words[2]), int(words[3])
    if not os.path.exists(path):  # (its name is enough)
        path = [os.path.join(d, f) for d, _, all in os.walk(root) for f in all if f == words[0].split('/')[-1] and os.path.exists(os.path.join(d, f))][0]  # (no link into Android's own folders)
    data = open(path, 'rb').read()
    if words[1].startswith('@'):
        found = [o + int(words[1][1:], 16) - a for o, a, n in segments(data) if a <= int(words[1][1:], 16) < a + n]
    else:
        found = [m.start() for m in re.finditer(re.escape(bytes.fromhex(words[1])), data)]
    print('########', words[0], 'found', [hex(f) for f in found])
    subprocess.run(f'objcopy --dump-section .gnu_debugdata=d.xz {path} /dev/null; xz -df d.xz', shell=True)
    names = subprocess.run('nm -nC d; nm -DnC ' + path, shell=True, capture_output=True, text=True).stdout
    table = sorted((int(p[0], 16), p[2]) for p in (l.split(' ', 2) for l in names.splitlines()) if len(p) == 3 and p[0])
    for place in found[:2]:
        address = next(a + place - o for o, a, n in segments(data) if o <= place < o + n)
        print('==', hex(address), [n for a, n in table if a <= address][-1])
        text = subprocess.run(['objdump', '-d', '--no-show-raw-insn', f'--start-address={address - before}',
                               f'--stop-address={address + after}', path], capture_output=True, text=True).stdout

        def name(m):
            to = int(m[1], 16)
            best = [n for a, n in table if a == to]
            return m[0] + (' = ' + best[0] if best else '')
        print(re.sub(r'(?:call|jmp)\s+([0-9a-f]+).*', name, text))
