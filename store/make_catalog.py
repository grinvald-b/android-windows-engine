# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Makes the list that the store shows, from the index of F-Droid and that of microG:

  make_catalog.py <output folder>

Only apps that can run here are in it: those without native code, or with code
for x86-64.  catalog_arm64.txt.gz has also those with code for ARM64, for engines
that translate it; older ones read only the first.  The list is small and simple to
read, so that the store opens at once: catalog.txt.gz has one app in a line, with tabs between the fields that
FIELDS names.  Every APK has its SHA-256, which the store checks.

Known apps that are in neither come from the sites of those who make them (OFFICIAL).
There the file changes at any hour, so the store checks who signed it instead: "signer" is the
SHA-256 of the certificate, or of one before it that has handed over to it.  This program downloads each to look at it, and keeps none.
"""
import gzip
import hashlib
import html
import http.client
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.request

REPO = "https://f-droid.org/repo"
# Free software in place of Google's own services, by those who make it.  F-Droid does not have it.
MICROG = "https://microg.org/fdroid/repo"
MICROG_APPS = {
    "com.google.android.gms": {
        "name_en": "Google services (microG)", "name_he": "שירותי Google (microG)",
        "summary_en": "A Google account, notifications and maps for apps that need Google Play services",
        "summary_he": "חשבון Google, התראות ומפות לאפליקציות שצריכות את שירותי Google Play"},
    "com.android.vending": {
        "name_en": "microG Companion", "name_he": "microG Companion – השלמה לשירותי Google",
        "summary_en": "For apps that look for Google's store before they open",
        "summary_he": "לאפליקציות שמחפשות את החנות של Google לפני שהן נפתחות"},
}
# What F-Droid has only in English, or what a person here should know before.
TEXTS = {
    "com.aurora.store": {
        "name_he": "Aurora Store",
        "summary_he": "אפליקציות מ-Google Play, גם בלי חשבון Google: בוחרים בכניסה אנונימית",
        "summary_en": "Apps from Google Play, also without a Google account: choose the anonymous sign-in"},
}
FIELDS = ["package", "name_en", "name_he", "summary_en", "summary_he", "icon", "categories", "version",
          "version_code", "apk", "size", "sha256", "min_sdk", "updated", "license", "author", "screenshots",
          "popular", "anti", "signer", "find"]
# "apk" is the file, or with "find" a page where this expression finds its address.
# "signer" was written here by hand: another one is never taken from what was downloaded.
OFFICIAL = {
    "org.telegram.messenger.web": {
        "apk": "https://telegram.org/dl/android/apk", "find": "",
        "signer": "49c1522548ebacd46ce322b6fd47f6092bb745d0f88082145caf35e14dcc38e1",
        "name_en": "Telegram", "name_he": "טלגרם",
        "summary_en": "Messages, groups and channels", "summary_he": "הודעות, קבוצות וערוצים",
        "icon": "https://telegram.org/img/t_logo.png", "author": "Telegram"},
    "org.thoughtcrime.securesms": {
        "apk": "https://updates.signal.org/android/latest.json", "find": r'"url"\s*:\s*"(https:[^"]+\.apk)"',
        "signer": "29f34e5f27f211b424bc5bf9d67162c0eafba2da35af35c16416fc446276ba26",
        "name_en": "Signal", "name_he": "סיגנל",
        "summary_en": "Private messages and calls", "summary_he": "הודעות ושיחות פרטיות",
        "icon": "https://signal.org/assets/images/favicon/apple-touch-icon.png", "author": "Signal"},
    "com.whatsapp": {
        "apk": "https://www.whatsapp.com/android/", "find": r'"(https:[^"]+\.apk[^"]*)"',
        "signer": "3987d043d10aefaf5a8710b3671418fe57e0e19b653c9df82558feb5ffce5d44",
        "name_en": "WhatsApp", "name_he": "וואטסאפ",
        "summary_en": "Messages and calls. It needs a phone number",
        "summary_he": "הודעות ושיחות. נדרש מספר טלפון",
        "icon": "https://www.whatsapp.com/apple-touch-icon.png", "author": "WhatsApp"},
}
# Shown first in the store: well-known apps of many kinds.
POPULAR = """com.aurora.store org.videolan.vlc org.schabi.newpipe com.fsck.k9
org.wikipedia app.organicmaps net.osmand.plus de.danoeh.antennapod com.nextcloud.client org.breezyweather
com.beemdevelopment.aegis com.kunzisoft.keepass.libre org.fossify.gallery org.fossify.filemanager
org.fossify.calendar org.fossify.notes org.fossify.clock com.darkempire78.opencalculator net.gsantner.markor
org.oxycblt.auxio com.ichi2.anki org.tasks org.joinmastodon.android com.duckduckgo.mobile.android
org.andstatus.game2048 org.secuso.privacyfriendlysudoku com.artifex.mupdf.viewer.app de.salomax.currencies
name.boyle.chris.sgtpuzzles com.dozingcatsoftware.dodge im.vector.app eu.siacs.conversations""".split()


def get(url):
    for wait in (5, 20, 60, 0):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (Linux; Android 14)"})
            return urllib.request.urlopen(request, timeout=300).read()
        except (OSError, http.client.HTTPException) as error:
            if not wait:
                raise
            print(url, error, "- again")
            time.sleep(wait)


def words(value, *languages):
    """A text of the index in the first of these languages that it has."""
    if not value:
        return ""
    for language in languages:
        for key in value:
            if key == language or key.startswith(language + "-"):
                return value[key]
    return ""


def clean(text):
    return re.sub(r"\s+", " ", str(text)).strip()


def files(value, language):
    found = words(value, language, "en") if value else ""
    return found or (next(iter(value.values())) if value else "")


def read(repo):
    entry = json.loads(get(repo + "/entry.json"))
    data = get(repo + entry["index"]["name"])
    if hashlib.sha256(data).hexdigest() != entry["index"]["sha256"]:
        sys.exit("the index is damaged: " + repo)
    return json.loads(data)


def make_rows(out, repo, index, own, arm=False):
    """The lines of one repository.  own: only these, with these texts and whole addresses."""
    rows, prefix = [], repo if own else ""
    for name, package in index["packages"].items():
        if own and name not in own:
            continue
        meta = package["metadata"]
        best = other = None  # one that runs as it is, and one that is translated
        for version in package["versions"].values():
            manifest = version["manifest"]
            native = manifest.get("nativecode")
            if version.get("releaseChannels"):
                continue
            if not native or "x86_64" in native:
                if best is None or manifest["versionCode"] > best["manifest"]["versionCode"]:
                    best = version
            elif arm and "arm64-v8a" in native:
                if other is None or manifest["versionCode"] > other["manifest"]["versionCode"]:
                    other = version
        # (Some have stopped making it for x86-64: half a year later the new one is better.)
        if other and (best is None or other.get("added", 0) - best.get("added", 0) > 180 * 86400 * 1000):
            best = other
        if best is None:
            continue
        manifest, file = best["manifest"], best["file"]
        icon = files(meta.get("icon"), "en")
        shots = files((meta.get("screenshots") or {}).get("phone"), "he") or []
        anti = best.get("antiFeatures") or {}
        row = {
            "package": name,
            "name_en": words(meta.get("name"), "en") or next(iter((meta.get("name") or {name: name}).values())),
            "name_he": words(meta.get("name"), "he", "iw"),
            "summary_en": words(meta.get("summary"), "en"),
            "summary_he": words(meta.get("summary"), "he", "iw"),
            "icon": prefix + icon["name"] if icon else "",
            "categories": ",".join(meta.get("categories", [])),
            "version": manifest.get("versionName", ""),
            "version_code": manifest["versionCode"],
            "apk": prefix + file["name"],
            "size": file["size"],
            "sha256": file["sha256"],
            "min_sdk": manifest.get("usesSdk", {}).get("minSdkVersion", 1),
            "updated": meta.get("lastUpdated", 0) // 1000,
            "license": meta.get("license", ""),
            "author": meta.get("authorName", ""),
            "screenshots": ",".join(prefix + s["name"] for s in shots[:5]),
            "popular": POPULAR.index(name) + 1 if name in POPULAR else 0,
            "anti": ",".join(anti),
            "signer": "",
            "find": "",
        }
        row.update(own.get(name) or TEXTS.get(name, {}))
        rows.append("\t".join(clean(row[f]) for f in FIELDS))
        folder = os.path.join(out, "about", name[:2])
        text = words(meta.get("description"), "he", "iw") or words(meta.get("description"), "en")
        if text:
            os.makedirs(folder, exist_ok=True)
            open(os.path.join(folder, name + ".html"), "w", encoding="utf-8").write(text)
    return rows


def tool(name, *words):
    tools = os.path.join(os.environ["ANDROID_HOME"], "build-tools")
    newest = max(os.listdir(tools), key=lambda v: [int(n) for n in re.findall(r"\d+", v)])
    return subprocess.run([os.path.join(tools, newest, name), *words], check=True, capture_output=True, text=True).stdout


def official():
    """The lines of OFFICIAL.  One that cannot be read now, or is signed by others, is left out."""
    rows, wrong = [], []
    for name, app in OFFICIAL.items():
        try:
            address = app["apk"]
            if app["find"]:
                address = html.unescape(re.search(app["find"], get(address).decode())[1])
            data = get(address)
        except (OSError, http.client.HTTPException, TypeError) as error:
            print("::warning::" + name, "was not downloaded:", error)
            continue
        with tempfile.NamedTemporaryFile(suffix=".apk") as file:
            file.write(data)
            file.flush()
            # (One line for each certificate; a file that has changed keys has them for other versions of Android.)
            signers = re.findall(r"(?m)^(Signer.*?) certificate SHA-256 digest: (\w+)", tool("apksigner", "verify", "--print-certs", file.name))
            facts = tool("aapt", "dump", "badging", file.name)
        package, code, version = re.search(r"package: name='(.*?)' versionCode='(.*?)' versionName='(.*?)'", facts).groups()
        native = re.search(r"(?m)^native-code:.*", facts)
        print(package, version, code, len(data) // 1024, "KB, signed by", signers, native and native[0])
        if package != name or app["signer"] not in [s for _, s in signers] or any(who.startswith("Signer #2") for who, _ in signers):
            wrong.append(name)
            continue
        rows.append("\t".join(clean(v) for v in [{
            **dict.fromkeys(FIELDS, ""), "package": name, "categories": "Messaging", "version": version,
            "version_code": code, "size": len(data), "popular": 0, "updated": 0,
            "min_sdk": re.search(r"(?:minSdk|sdk)Version:'(\d+)'", facts)[1], **app}[f] for f in FIELDS]))
    return rows, wrong


def main(out):
    index, google = read(REPO), read(MICROG)
    sites, wrong = official()
    count = write(out, "catalog.txt.gz", index, google, False, [])
    # (Stores that read only the other list know nothing of "signer".)
    if write(out, "catalog_arm64.txt.gz", index, google, True, sites) <= count + len(sites):
        sys.exit("no apps for ARM64: something is wrong")
    if wrong:
        print("::error::not what they should be, and left out:", *wrong)


def write(out, file, index, microg, arm, sites):
    rows = make_rows(out, REPO, index, {}, arm)
    if len(rows) < 1000:
        sys.exit(f"only {len(rows)} apps: something is wrong")
    google = make_rows(out, MICROG, microg, MICROG_APPS, arm)
    if len(google) != len(MICROG_APPS):
        sys.exit("microG has other names now")
    # (Theirs take the place of others with these names.)
    rows = sorted([r for r in rows if r.split("\t")[0] not in {**MICROG_APPS, **OFFICIAL}] + google + sites)
    text = "\t".join(["#" + REPO, str(index["repo"]["timestamp"] // 1000)] + FIELDS) + "\n" + "\n".join(rows) + "\n"
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, file), "wb") as f:
        f.write(gzip.compress(text.encode(), 9, mtime=0))
    print(file, len(rows), "apps,", os.path.getsize(os.path.join(out, file)) // 1024, "KB")
    return len(rows)


main(sys.argv[1])
