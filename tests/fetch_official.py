# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Downloads chat apps, or Google services as microG makes them, from the sites of
their authors:  fetch_official.py <folder> [google]

They are only for a test run and never published.  The installer of the engine
checks their signatures.
"""
import hashlib
import html
import http.client
import json
import os
import re
import sys
import time
import urllib.request
import zipfile


def get(url):
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (Linux; Android 14)"})
    for attempt in range(5):
        try:
            return urllib.request.urlopen(request, timeout=300).read()
        except (OSError, http.client.HTTPException) as error:  # it was cut off
            if attempt == 4 or getattr(error, "code", 500) < 500:
                raise
            time.sleep(3)


def telegram():
    return get("https://telegram.org/dl/android/apk")


def signal():
    latest = json.loads(get("https://updates.signal.org/android/latest.json"))
    data = get(latest["url"])
    if hashlib.sha256(data).hexdigest() != latest["sha256sum"]:
        raise ValueError("the file is damaged")
    return data


def whatsapp():
    page = get("https://www.whatsapp.com/android/").decode()
    return get(html.unescape(re.search(r'https:[^"]*\.apk[^"]*', page)[0]))


def microg(name):
    repo = "https://microg.org/fdroid/repo"
    versions = json.loads(get(repo + "/index-v2.json"))["packages"][name]["versions"].values()
    best = max((v for v in versions if not v.get("releaseChannels")), key=lambda v: v["manifest"]["versionCode"])
    data = get(repo + best["file"]["name"])
    if hashlib.sha256(data).hexdigest() != best["file"]["sha256"]:
        raise ValueError("the file is damaged")
    return data


CHATS = (("org.telegram.messenger.web", telegram), ("org.thoughtcrime.securesms", signal), ("com.whatsapp", whatsapp))
GOOGLE = [(name, lambda name=name: microg(name)) for name in ("com.google.android.gms", "com.android.vending")]
os.makedirs(sys.argv[1], exist_ok=True)
# (Telegram is there to see whether an app gets its messages through them.)
for name, source in GOOGLE + [CHATS[0]] if sys.argv[2:] == ["google"] else CHATS:
    try:
        data = source()
    except Exception as error:  # the others are still worth a try
        print(name, "was not downloaded:", error)
        continue
    path = os.path.join(sys.argv[1], name + ".apk")
    open(path, "wb").write(data)
    kinds = {n.split("/")[1] for n in zipfile.ZipFile(path).namelist() if n.startswith("lib/")}
    print(name, len(data) // 1024, "KB, processors:", ", ".join(sorted(kinds)) or "any")
