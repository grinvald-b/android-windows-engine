# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Finds the addresses of names for Android programs that run on Linux:  dns_on_linux.py <socket>

It answers "getaddrinfo" as Android's netd does (see FindName in runtime/net.cc).
"""
import os
import socket
import socketserver
import struct
import sys


class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        words = b""
        while not words.endswith(b"\0"):
            part = self.request.recv(1024)
            if not part:
                return
            words += part
        words = words[:-1].decode().split(" ")
        out = b"401\0\0\0\0\0"
        if words[0] == "getaddrinfo":
            name, service, flags, family, kind = words[1:6]
            try:
                found = socket.getaddrinfo(
                    None if name == "^" else name, None if service == "^" else service,
                    {"10": socket.AF_INET6}.get(family, socket.AF_INET), max(0, int(kind)))
                out = b"222\0"
                for a_family, a_kind, a_protocol, _, address in found:
                    if a_family == socket.AF_INET6:
                        data = struct.pack("<H", 10) + struct.pack("!HI", address[1], 0) \
                            + socket.inet_pton(a_family, address[0]) + struct.pack("<I", address[3])
                    else:
                        data = struct.pack("<H", 2) + struct.pack("!H", address[1]) \
                            + socket.inet_aton(address[0]) + bytes(8)
                    out += struct.pack("!IIIIII", 1, max(0, int(flags)), a_family, a_kind, a_protocol, len(data))
                    out += data + bytes(4)
                out += bytes(4)
            except OSError as error:
                print(name, error)
        self.request.sendall(out)


path = sys.argv[1]
if os.path.exists(path):
    os.remove(path)
os.makedirs(os.path.dirname(path), exist_ok=True)
server = socketserver.ThreadingUnixStreamServer(path, Handler)
server.daemon_threads = True
os.chmod(path, 0o666)
server.serve_forever()
