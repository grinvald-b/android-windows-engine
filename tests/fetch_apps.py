# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Downloads the apps of apps.txt from F-Droid:  fetch_apps.py <apps.txt> <folder>

Each is checked against the SHA-256 in F-Droid's index.  With FETCH_ABI=arm64-v8a it takes the
builds that have code for that processor, and tells which apps have code for no other of 64 bits.
FETCH_ABI=x86_64,arm64-v8a takes the second where there is nothing for the first.
"""
import hashlib
import json
import os
import sys
import time
import urllib.request

REPO = "https://f-droid.org/repo/"
# Mirrors that F-Droid itself names in its index.  Only for the apps: the hashes always come from f-droid.org.
MIRRORS = [REPO, "https://ftp.fau.de/fdroid/repo/", "https://mirror.cyberbits.eu/fdroid/repo/"]
SLOWEST = 200 * 1024  # bytes a second, over 20 seconds: a server slower than this is left for the next one


def read(url):
    """The whole file, or an error if it comes too slowly (a timeout of urlopen is only for each piece)."""
    with urllib.request.urlopen(url, timeout=30) as answer:
        length = answer.headers.get("Content-Length")
        parts, size, since, before = [], 0, time.monotonic(), 0
        while part := answer.read1(1 << 20):
            parts.append(part)
            size += len(part)
            passed = time.monotonic() - since
            if passed >= 20:
                if size - before < SLOWEST * passed:
                    raise TimeoutError(f"only {(size - before) / passed / 1024:.0f} KB a second")
                since, before = time.monotonic(), size
        if length and size != int(length):
            raise ConnectionError(f"{size} bytes of {length}")
        return b"".join(parts)


def get(name, servers=(REPO,)):
    for wait in (3, 10, 30, 0):
        for server in servers:
            try:
                return read(server + name)
            except OSError as error:
                last = error
                print(server + name, error, "- again", flush=True)
        time.sleep(wait)
    raise last


KINDS = os.environ.get("FETCH_ABI", "x86_64").split(",")
ABI = KINDS[0]
names = [line.split()[0] for line in open(sys.argv[1], encoding="utf-8") if line.strip()]
os.makedirs(sys.argv[2], exist_ok=True)
packages = json.loads(get("index-v1.json"))["packages"]
if ABI != "x86_64":
    only = [name for name, all_builds in packages.items()
            if any(ABI in (b.get("nativecode") or []) for b in all_builds[:4])
            and not any("x86_64" in b["nativecode"] if b.get("nativecode") else True for b in all_builds)]
    print(len(only), "apps only for", ABI + ":", " ".join(sorted(only)))
for name in names:
    builds = []
    for kind in KINDS:
        builds = builds or [b for b in packages.get(name, []) if
                            (not b.get("nativecode") and kind == "x86_64") or kind in (b.get("nativecode") or [])]
    if not builds and not any(b.get("nativecode") for b in packages.get(name, [])[:4]):
        builds = packages.get(name, [])[:4]  # without native code: it runs everywhere
    if not builds:
        print(name, "has no build for", " or ".join(KINDS))
        continue
    build = max(builds, key=lambda b: b["versionCode"])
    data = get(build["apkName"], MIRRORS)
    if hashlib.sha256(data).hexdigest() != build["hash"]:
        sys.exit(name + ": the file is damaged")
    open(os.path.join(sys.argv[2], name + ".apk"), "wb").write(data)
    print(name, build["versionName"], len(data) // 1024, "KB, target", build.get("targetSdkVersion"),
          " ".join(build.get("nativecode") or []))
