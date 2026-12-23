#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""make_icon.py <picture.svg> <icon.ico> <icon.png>: a Windows icon in all sizes.  Needs rsvg-convert."""
import struct
import subprocess
import sys

svg, ico, png = sys.argv[1:]
sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
pictures = [subprocess.run(['rsvg-convert', '-w', str(n), '-h', str(n), svg], check=True, capture_output=True).stdout for n in sizes]
at = 6 + 16 * len(sizes)
with open(ico, 'wb') as f:
    f.write(struct.pack('<HHH', 0, 1, len(sizes)))
    for n, picture in zip(sizes, pictures):
        f.write(struct.pack('<BBBBHHII', n % 256, n % 256, 0, 0, 1, 32, len(picture), at))
        at += len(picture)
    for picture in pictures:
        f.write(picture)
open(png, 'wb').write(pictures[-2])
