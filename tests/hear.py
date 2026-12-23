#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Listens to what the mixer wrote (/data/system/sound.raw: floats, two channels, 48000 Hz).

  hear.py <file> [tone in Hz that must be there]

Prints each piece of a steady tone: when it was, for how long, how loud, how high.
"""
import array
import sys

RATE, BLOCK = 48000, 2400
data = array.array('f')
with open(sys.argv[1], 'rb') as f:
    raw = f.read()
data.frombytes(raw[:len(raw) // 8 * 8])
left = data[0::2]
pieces = []
for at in range(0, len(left) - BLOCK, BLOCK):
    part = left[at:at + BLOCK]
    loud = max(abs(v) for v in part)
    turns = [i - part[i - 1] / (part[i] - part[i - 1]) for i in range(1, BLOCK) if part[i - 1] < 0 <= part[i]]
    high = round((len(turns) - 1) * RATE / (turns[-1] - turns[0])) if len(turns) > 1 else 0
    if loud < 0.001:
        high = 0
    if pieces and abs(pieces[-1][2] - high) <= max(3, high // 100):
        pieces[-1][1] += BLOCK
        pieces[-1][3] = max(pieces[-1][3], loud)
    else:
        pieces.append([at, BLOCK, high, loud])
print(f'heard {len(left) / RATE:.2f} s')
for at, length, high, loud in pieces[:40]:
    print(f'  {at / RATE:6.2f} s: {length / RATE:5.2f} s of {high} Hz, {loud:.3f} loud')
if len(sys.argv) > 2:
    wanted = int(sys.argv[2])
    good = sum(p[1] for p in pieces if abs(p[2] - wanted) <= wanted // 100)
    print(f'{"PASS" if good >= RATE // 5 else "FAIL"} hearing: {good / RATE:.2f} s of {wanted} Hz')
    sys.exit(good < RATE // 5)
