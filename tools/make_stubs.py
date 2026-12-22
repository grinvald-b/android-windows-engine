#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Makes a jar that javac can compile against from the dex files of Android's
framework: the names and types of all classes and members, and no code.

  make_stubs.py <output.jar> <jar with dex files>..."""
import struct
import sys
import zipfile


class Dex:
    def __init__(self, data, start):
        self.d, self.base = data, start
        u = lambda at: struct.unpack_from("<II", data, start + at)
        self.nstr, self.strings = u(56)
        self.ntype, self.types = u(64)
        self.nproto, self.protos = u(72)
        self.nfield, self.fields = u(80)
        self.nmethod, self.methods = u(88)
        self.nclass, self.classes = u(96)
        self.size = struct.unpack_from("<I", data, start + 32)[0]
        # From version 41 on, several dex files share one block of data.
        self.shift = 0 if data[start + 4:start + 7] >= b"041" else start
        self.cache = {}

    def u16(self, at):
        return struct.unpack_from("<H", self.d, self.shift + at)[0]

    def u32(self, at):
        return struct.unpack_from("<I", self.d, self.shift + at)[0]

    def leb(self, at):
        value = shift = 0
        while True:
            b = self.d[self.shift + at]
            at += 1
            value |= (b & 127) << shift
            shift += 7
            if b < 128:
                return value, at

    def string(self, i):
        if i not in self.cache:
            _, at = self.leb(self.u32(self.strings + 4 * i))
            at += self.shift
            self.cache[i] = self.d[at:self.d.index(b"\0", at)]
        return self.cache[i]

    def type(self, i):
        return self.string(self.u32(self.types + 4 * i))

    def proto(self, i):
        at = self.protos + 12 * i
        result, args = self.type(self.u32(at + 4)), self.u32(at + 8)
        names = [self.type(self.u16(args + 4 + 2 * k)) for k in range(self.u32(args))] if args else []
        return b"(" + b"".join(names) + b")" + result

    def all(self):
        for i in range(self.nclass):
            name, flags, parent, interfaces, _, _, data, _ = struct.unpack_from(
                "<8I", self.d, self.shift + self.classes + 32 * i)
            result = {
                "name": self.type(name), "flags": flags,
                "super": None if parent == 0xFFFFFFFF else self.type(parent),
                "interfaces": [self.type(self.u16(interfaces + 4 + 2 * k))
                               for k in range(self.u32(interfaces))] if interfaces else [],
                "fields": [], "methods": []}
            if data:
                counts, at = [], data
                for _ in range(4):
                    n, at = self.leb(at)
                    counts.append(n)
                for kind, count in enumerate(counts):
                    index = 0
                    for _ in range(count):
                        step, at = self.leb(at)
                        access, at = self.leb(at)
                        index += step
                        if kind < 2:
                            f = self.fields + 8 * index
                            result["fields"].append((access, self.string(self.u32(f + 4)), self.type(self.u16(f + 2))))
                        else:
                            _, at = self.leb(at)
                            m = self.methods + 8 * index
                            result["methods"].append((access, self.string(self.u32(m + 4)), self.proto(self.u16(m + 2))))
            yield result


def class_file(c, inner):
    pool, items = {}, []

    def add(key, raw):
        if key not in pool:
            items.append(raw)
            pool[key] = len(items)
        return pool[key]

    def utf(s):
        return add(s, b"\1" + struct.pack(">H", len(s)) + s)

    def cls(descriptor):
        name = descriptor[1:-1] if descriptor[:1] == b"L" else descriptor
        return add((7, name), b"\7" + struct.pack(">H", utf(name)))

    is_interface = c["flags"] & 0x200
    body = struct.pack(">HHH", c["flags"] & 0x7610 | 1 | (0 if is_interface else 0x20), cls(c["name"]),
                       cls(c["super"] or b"Ljava/lang/Object;"))
    body += struct.pack(">H", len(c["interfaces"])) + b"".join(struct.pack(">H", cls(i)) for i in c["interfaces"])
    for members in ("fields", "methods"):
        good = [m for m in c[members] if m[1] != b"<clinit>"]
        body += struct.pack(">H", len(good))
        for access, name, kind in good:
            body += struct.pack(">HHHH", access & 0xFFFF, utf(name), utf(kind), 0)
    if inner:
        entries = b"".join(struct.pack(">HHHH", cls(n), cls(o), utf(s), f) for n, o, s, f in inner)
        body += struct.pack(">HHIH", 1, utf(b"InnerClasses"), 2 + len(entries), len(inner)) + entries
    else:
        body += struct.pack(">H", 0)
    return b"\xca\xfe\xba\xbe" + struct.pack(">HHH", 0, 52, len(items) + 1) + b"".join(items) + body


def main():
    out, *jars = sys.argv[1:]
    classes = {}
    for jar in jars:
        with zipfile.ZipFile(jar) as z:
            for name in sorted(n for n in z.namelist() if n.endswith(".dex")):
                data, at = z.read(name), 0
                while at < len(data) and data[at:at + 4] == b"dex\n":
                    dex = Dex(data, at)
                    for c in dex.all():
                        classes.setdefault(c["name"], c)
                    at += dex.size
    children = {}
    for name in classes:
        outer, _, simple = name[1:-1].rpartition(b"$")
        if outer and simple and not simple[:1].isdigit() and b"L" + outer + b";" in classes:
            flags = classes[name]["flags"] & 0x7600 | 9
            children[name] = (name, b"L" + outer + b";", simple, flags)
    inner = {}
    for name, entry in children.items():
        inner.setdefault(entry[1], []).append(entry)
        while name in children:  # a class names itself and those around it
            inner.setdefault(entry[0], []).append(children[name])
            name = children[name][1]
    with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as z:
        for name, c in classes.items():
            if not name.startswith((b"Ljava/", b"Ljavax/")):
                z.writestr(name[1:-1].decode() + ".class", class_file(c, inner.get(name)))
    print(len(classes), "classes")


main()
