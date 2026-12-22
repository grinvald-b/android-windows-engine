#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Makes /dev/__properties__, the system properties that a phone's init process
publishes to all programs, as one file (the older form, which Android's C
library still reads).

  make_properties.py <output> <file with name=value lines>...
Later files win."""
import struct
import sys

HEADER, NODE, INFO, LONGEST = 128, 20, 96, 92


def main():
    out, *inputs = sys.argv[1:]
    values = {}
    for path in inputs:
        for line in open(path, encoding="utf-8"):
            line = line.strip()
            if line and not line.startswith("#") and "=" in line and not line.startswith("import "):
                name, value = line.split("=", 1)
                values[name.removesuffix("?")] = value
    # The root node, and the space that is kept for changing a value.
    data = bytearray(NODE + LONGEST)

    def allocate(raw):
        offset = len(data)
        data.extend(raw + bytes(-len(raw) % 4))
        return offset

    def link(place, target):
        struct.pack_into("<I", data, place, target)

    # A node: name length, property, left, right, children, name.
    def add(place, names):
        """Puts a balanced tree of `names` where the offset at `place` points."""
        if not names:
            return
        middle = len(names) // 2
        name, (value, children) = names[middle]
        node = allocate(struct.pack("<5I", len(name), 0, 0, 0, 0) + name + b"\0")
        link(place, node)
        if value is not None:
            full, text = value
            serial = len(text) << 24
            if len(text) < LONGEST:
                info = struct.pack("<I92s", serial, text)
                link(node + 4, allocate(info + full + b"\0"))
            else:
                error = b"Must use __system_property_read_callback() to read"
                serial = (len(error) << 24) | (1 << 16)
                offset = allocate(bytes(INFO) + full + b"\0")
                distance = allocate(text + b"\0") - offset
                struct.pack_into("<I56sI", data, offset, serial, error, distance)
                link(node + 4, offset)
        add(node + 8, names[:middle])
        add(node + 12, names[middle + 1:])
        add(node + 16, ordered(children))

    def ordered(tree):  # shorter names first, as the C library compares them
        return sorted(tree.items(), key=lambda item: (len(item[0]), item[0]))

    tree = {}
    for name, value in values.items():
        level, parts = tree, name.encode().split(b".")
        for i, part in enumerate(parts):
            entry = level.setdefault(part, [None, {}])
            if i == len(parts) - 1:
                entry[0] = (name.encode(), value.encode())
            level = entry[1]
    add(16, ordered(tree))
    header = struct.pack("<4I", len(data), 0, 0x504F5250, 0xFC6ED0AB).ljust(HEADER, b"\0")
    with open(out, "wb") as f:
        f.write((header + data).ljust(1 << 17, b"\0"))
    print(len(values), "properties")


main()
