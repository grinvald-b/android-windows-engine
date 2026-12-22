#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Prints what Android programs write to their log:  logd.py <root>/dev/socket/logdw"""
import os
import socket
import sys

path = sys.argv[1]
os.makedirs(os.path.dirname(path), exist_ok=True)
if os.path.exists(path):
    os.unlink(path)
s = socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM)
s.bind(path)
os.chmod(path, 0o666)
while True:
    data = s.recv(70000)
    if data[0] in (2, 5):  # events and statistics are not text
        continue
    tag, _, text = data[12:].partition(b"\0")
    print(f"{'??VDIWEF'[min(data[11], 7)]} {tag.decode(errors='replace')}: {text.rstrip(bytes(1)).decode(errors='replace')}", flush=True)
