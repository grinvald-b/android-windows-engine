#!/usr/bin/env python3
"""Writes damaged copies of a dex and an apk. Same seed, same files."""
import pathlib
import random
import struct
import sys
import zlib


def damage(data, rng, start):
    data = bytearray(data)
    for _ in range(rng.choice((1, 1, 2, 4, 16))):
        kind = rng.randrange(4)
        at = rng.randrange(start, len(data) - 4)
        if kind == 0:
            data[at] ^= 1 << rng.randrange(8)
        elif kind == 1:
            data[at] = rng.choice((0, 1, 0x7F, 0x80, 0xFF))
        elif kind == 2:
            at &= ~3
            value = rng.choice((0, 1, 0x7FFFFFFF, 0x80000000, 0xFFFFFFFF, len(data)))
            struct.pack_into("<I", data, at, value)
        elif len(data) > 200:
            size = rng.randrange(1, 64)
            data[at:at + size] = bytes(len(data[at:at + size]))
    return data


def main():
    source_dex, source_apk, out, seed, count = sys.argv[1:]
    dex = pathlib.Path(source_dex).read_bytes()
    apk = pathlib.Path(source_apk).read_bytes()
    out = pathlib.Path(out)
    out.mkdir(parents=True, exist_ok=True)
    rng = random.Random(int(seed))
    for i in range(int(count)):
        # The checksum is made right again, so the damage gets past it and
        # reaches the code that reads the file.
        bad = damage(dex, rng, 32)
        struct.pack_into("<I", bad, 8, zlib.adler32(bytes(bad[12:])))
        (out / f"{seed}-{i:03}.dex").write_bytes(bad)
        if i % 3 == 0:
            (out / f"{seed}-{i:03}.apk").write_bytes(damage(apk, rng, 0))


main()
