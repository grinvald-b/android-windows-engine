# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Downloads the apps of apps.txt from F-Droid:  fetch_apps.py <apps.txt> <folder>

Each is checked against the SHA-256 in F-Droid's index.
"""
import hashlib
import json
import os
import sys
import urllib.request

REPO = "https://f-droid.org/repo/"
names = [line.split()[0] for line in open(sys.argv[1], encoding="utf-8") if line.strip()]
os.makedirs(sys.argv[2], exist_ok=True)
packages = json.load(urllib.request.urlopen(REPO + "index-v1.json", timeout=120))["packages"]
for name in names:
    builds = [b for b in packages.get(name, []) if not b.get("nativecode") or "x86_64" in b["nativecode"]]
    if not builds:
        print(name, "has no build for x86-64")
        continue
    build = max(builds, key=lambda b: b["versionCode"])
    data = urllib.request.urlopen(REPO + build["apkName"], timeout=120).read()
    if hashlib.sha256(data).hexdigest() != build["hash"]:
        sys.exit(name + ": the file is damaged")
    open(os.path.join(sys.argv[2], name + ".apk"), "wb").write(data)
    print(name, build["versionName"], len(data) // 1024, "KB, target", build.get("targetSdkVersion"))
