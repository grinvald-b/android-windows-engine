#!/usr/bin/env python3
"""Lists or extracts the logical partitions of an Android emulator image."""
import struct
import sys


def gpt(f):
    f.seek(512)
    header = f.read(92)
    if header[:8] != b"EFI PART":
        return {}
    table, count, size = struct.unpack_from("<QII", header, 72)
    parts = {}
    for i in range(count):
        f.seek(table * 512 + i * size)
        entry = f.read(size)
        first, last = struct.unpack_from("<QQ", entry, 32)
        if first:
            parts[entry[56:128].decode("utf-16-le").rstrip("\0")] = (first * 512, (last - first + 1) * 512)
    return parts


def logical(f, start):
    f.seek(start + 12288)
    raw = f.read(1 << 20)
    assert raw[:4] == b"0PLA", raw[:16]
    header_size = struct.unpack_from("<I", raw, 8)[0]
    tables = [struct.unpack_from("<III", raw, 80 + 12 * i) for i in range(4)]
    extents = []
    offset, count, size = tables[1]
    for i in range(count):
        extents.append(struct.unpack_from("<QIQI", raw, header_size + offset + i * size))
    offset, count, size = tables[0]
    for i in range(count):
        at = header_size + offset + i * size
        name = raw[at:at + 36].rstrip(b"\0").decode()
        _, first, number, _ = struct.unpack_from("<IIII", raw, at + 36)
        yield name, extents[first:first + number]


def main():
    path, out, *wanted = sys.argv[1:]  # partitions; if none are named, those of the system
    with open(path, "rb") as f:
        parts = gpt(f)
        print("partitions:", parts)
        start = parts["super"][0] if "super" in parts else 0
        for name, extents in logical(f, start):
            size = sum(e[0] for e in extents) * 512
            print("logical:", name, size)
            if not size or not (name in wanted if wanted else name.startswith("system")):
                continue
            with open(f"{out}/{name}.img", "wb") as o:
                for sectors, kind, data, _ in extents:
                    assert kind == 0
                    f.seek(start + data * 512)
                    left = sectors * 512
                    while left:
                        block = f.read(min(left, 1 << 22))
                        o.write(block)
                        left -= len(block)


main()
