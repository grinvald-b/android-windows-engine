# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""What the camera of a test sees:  make_camera.py <file> <text>

1280x720: a sheet of paper with the text as a QR code (made by segno), and a red ball that goes
from left to right below it.  Both stay in the middle, where the apps that read codes look (a square
of 320 in a window of 400).  The file is as runtime/camera.cc wants it for ANDROID_RUN_CAMERA.
"""
import sys

import segno

WIDTH, HEIGHT, DOT, FRAMES = 1280, 720, 9, 47
GREY, WHITE, BLACK, RED = (110, 128, 128), (235, 128, 128), (25, 128, 128), (90, 100, 215)

code = [list(row) for row in segno.make(sys.argv[2], error="m", micro=False).matrix]
side = len(code)
left, top = (WIDTH - side * DOT) // 2 & ~1, (HEIGHT - side * DOT) // 2 & ~1


def dot(x, y, ball):
    if (x - ball) ** 2 + (y - 680) ** 2 < 28 ** 2:
        return RED
    at_x, at_y = (x - left) // DOT, (y - top) // DOT
    if 0 <= at_x < side and 0 <= at_y < side:
        return BLACK if code[at_y][at_x] else WHITE
    return WHITE if -4 <= at_x < side + 4 and -4 <= at_y < side + 4 else GREY


with open(sys.argv[1], "wb") as out:
    out.write(b"NV12 %d %d\n" % (WIDTH, HEIGHT))
    still = [[dot(x, y, -100) for x in range(WIDTH)] for y in range(HEIGHT)]
    for frame in range(FRAMES):
        ball = 470 + 340 * frame // FRAMES
        rows = still[:640] + [[dot(x, y, ball) for x in range(WIDTH)] for y in range(640, HEIGHT)]
        for row in rows:
            out.write(bytes(c[0] for c in row))
        for row in rows[::2]:
            out.write(bytes(v for c in row[::2] for v in c[1:]))
