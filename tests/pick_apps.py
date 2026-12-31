# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Chooses the apps of the compatibility table from the list of the store:

  pick_apps.py <how many> <file>

First those that the store shows first; then from every category in turn, in each by the hash of the
name.  So nobody chooses apps because they work, and the same ones are tested again the next time.
With tests/table_after.txt there it leaves out as many as that says, and takes those that come next: apps
that nobody has looked at while the engine was written say more of all the others.
With tests/table_only.txt there it takes the apps named in it instead: for a closer look, not for a table.
"""
import gzip
import hashlib
import os
import sys
import urllib.request

LIST = "https://raw.githubusercontent.com/grinvald-b/android-windows-engine/catalog/catalog_arm64.txt.gz"
MOST = 80 << 20  # bytes of an APK: larger ones would take the time of many others

lines = gzip.decompress(urllib.request.urlopen(LIST, timeout=120).read()).decode("utf-8").splitlines()
fields = lines[0].split("\t")[2:]
apps = [dict(zip(fields, line.split("\t"))) for line in lines[1:]]
# (What is not from F-Droid has an address of its own, and a test of its own.)
apps = [a for a in apps if a["apk"].startswith("/") and int(a["size"]) <= MOST]
only = os.path.join(os.path.dirname(__file__), "table_only.txt")
if os.path.exists(only):
    names = open(only, encoding="utf-8").read().split()
    apps = [a for a in apps if a["package"] in names]
chosen = sorted((a for a in apps if a["popular"] not in ("", "0")), key=lambda a: int(a["popular"]))
kinds = {}
for app in sorted(apps, key=lambda a: hashlib.sha256(a["package"].encode()).hexdigest()):
    if app not in chosen:
        kinds.setdefault(app["categories"].split(",")[0], []).append(app)
after = os.path.join(os.path.dirname(__file__), "table_after.txt")
skip = int(open(after).read()) if os.path.exists(after) else 0
many = int(sys.argv[1]) + skip
while len(chosen) < many and any(kinds.values()):
    for kind in sorted(kinds):
        if kinds[kind] and len(chosen) < many:
            chosen.append(kinds[kind].pop(0))
chosen = chosen[skip:]
with open(sys.argv[2], "w", encoding="utf-8", newline="\n") as out:
    for app in chosen:
        out.write("\t".join((app["package"], app["name_en"], app["categories"].split(",")[0], app["version"])) + "\n")
print(len(chosen), "apps of", len(kinds), "categories")
