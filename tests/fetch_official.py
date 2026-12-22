# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Downloads chat apps from the sites of their authors:  fetch_official.py <folder>

They are only for a test run and never published.  The installer of the engine
checks their signatures.
"""
import hashlib
import html
import json
import os
import re
import sys
import urllib.request
import zipfile


def get(url):
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (Linux; Android 14)"})
    return urllib.request.urlopen(request, timeout=300).read()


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


os.makedirs(sys.argv[1], exist_ok=True)
for name, source in (("org.telegram.messenger.web", telegram), ("org.thoughtcrime.securesms", signal),
                     ("com.whatsapp", whatsapp)):
    try:
        data = source()
    except Exception as error:  # the others are still worth a try
        print(name, "was not downloaded:", error)
        continue
    path = os.path.join(sys.argv[1], name + ".apk")
    open(path, "wb").write(data)
    kinds = {n.split("/")[1] for n in zipfile.ZipFile(path).namelist() if n.startswith("lib/")}
    print(name, len(data) // 1024, "KB, processors:", ", ".join(sorted(kinds)) or "any")
