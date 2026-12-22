# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Downloads the apps of apps.txt from F-Droid:  fetch_apps.py <apps.txt> <folder>

Each is checked against the SHA-256 in F-Droid's index.
"""
import hashlib
import json
import os
import sys
import time
import urllib.request

REPO = "https://f-droid.org/repo/"


def get(name):
    for wait in (3, 10, 30, 0):
        try:
            return urllib.request.urlopen(REPO + name, timeout=120).read()
        except OSError as error:
            if not wait:
                raise
            print(name, error, "- again")
            time.sleep(wait)


names = [line.split()[0] for line in open(sys.argv[1], encoding="utf-8") if line.strip()]
os.makedirs(sys.argv[2], exist_ok=True)
packages = json.loads(get("index-v1.json"))["packages"]
for name in names:
    builds = [b for b in packages.get(name, []) if not b.get("nativecode") or "x86_64" in b["nativecode"]]
    if not builds:
        print(name, "has no build for x86-64")
        continue
    build = max(builds, key=lambda b: b["versionCode"])
    data = get(build["apkName"])
    if hashlib.sha256(data).hexdigest() != build["hash"]:
        sys.exit(name + ": the file is damaged")
    open(os.path.join(sys.argv[2], name + ".apk"), "wb").write(data)
    print(name, build["versionName"], len(data) // 1024, "KB, target", build.get("targetSdkVersion"))
