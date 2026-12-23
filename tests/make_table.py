# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Makes the compatibility table from what table.ps1 told:

  make_table.py <apps from pick_apps.py> <folder with reports> <version> <output folder>

An app without a report was not tested, and is in the table as that.
"""
import collections
import datetime
import glob
import json
import os
import sys

picked, reports, version, out = sys.argv[1:]
told = {}
for name in glob.glob(os.path.join(reports, "**", "*.jsonl"), recursive=True):
    for line in open(name, encoding="utf-8-sig"):
        if line.strip():
            row = json.loads(line)
            told[row["app"]] = row
rows = []
for line in open(picked, encoding="utf-8"):
    package, title, kind, number = line.rstrip("\n").split("\t")
    row = told.get(package) or {"app": package, "downloaded": False, "why": "no report: the test did not reach it"}
    row.update(title=title, kind=kind, version=number)
    rows.append(row)


def level(row):
    if not row["downloaded"]:
        return "not tested"
    if not row["installed"]:
        return "not installed"
    if not row.get("screen", True):
        return "no screen of its own"
    if not row["opened"]:
        return "does not open"
    if not row["used"]:
        return "look at it" if row["why"].startswith("closed itself") else "opens, then fails"
    if not row["again"]:
        return "fails the second time"
    return "look at it" if row["look"] or not row["boxed"] else "works"


for row in rows:
    row["level"] = level(row)
order = ["works", "look at it", "no screen of its own", "fails the second time", "opens, then fails", "does not open", "not installed", "not tested"]
count = collections.Counter(row["level"] for row in rows)
tested = len(rows) - count["not tested"]


def cell(text):
    return str(text).replace("\\", "\\\\").replace("|", "\\|").replace("<", "&lt;").replace("`", "'")


words = ["# Compatibility", "",
         f"{datetime.date.today()}, version `{version[:7]}`: {len(rows)} apps, {tested} of them tested.", "",
         "Each was installed from its file, opened in a window of its own (in its box), used for 20 seconds by a program "
         "that touches what can be touched, and opened once more. The apps are those that the store shows first, and then from "
         "every category by the hash of the name, so not chosen because they work.", "",
         "**\"works\" means only that**: it was installed, opened, used and opened again without a crash or an empty screen. "
         "It does not mean that every function of it was tried. No account was used, so what comes after a sign-in is not tested.", "",
         "| | Apps | Of those tested |", "|---|---:|---:|"]
for one in order:
    share = "" if one == "not tested" or not tested else f"{100 * count[one] / tested:.0f}%"
    words.append(f"| {one} | {count[one]} | {share} |")
first = sorted(row["first"] for row in rows if row.get("first"))
if first:
    words += ["", f"The first picture came after {first[len(first) // 2] / 1000:.1f} seconds in the middle, "
                  f"and after {first[len(first) * 9 // 10] / 1000:.1f} in the slowest tenth (two apps at once, on a machine without a graphics card)."]
arm = [row for row in rows if row.get("code") == "ARM64"]
if arm:
    words += ["", f"{len(arm)} of the apps have native code for ARM64 only, which is translated: "
                  f"{sum(row['level'] in ('works', 'look at it') for row in arm)} of these came through all of it."]
words += ["", "| App | Category | Version | Code | Result | Why |", "|---|---|---|---|---|---|"]
for row in sorted(rows, key=lambda r: (order.index(r["level"]), r["title"].lower())):
    words.append(f"| {cell(row['title'])} `{row['app']}` | {cell(row['kind'])} | {cell(row['version'])} | {row.get('code') or ''} | {row['level']} | {cell(row.get('why') or row.get('note') or '')} |")
os.makedirs(out, exist_ok=True)
with open(os.path.join(out, "COMPATIBILITY.md"), "w", encoding="utf-8", newline="\n") as file:
    file.write("\n".join(words) + "\n")
with open(os.path.join(out, "compatibility.json"), "w", encoding="utf-8", newline="\n") as file:
    json.dump({"version": version, "apps": rows}, file, ensure_ascii=False, indent=1)
print("\n".join(words[:20]))
for why, n in collections.Counter(row.get("why", "")[:90] for row in rows if row["level"] not in order[:3]).most_common(40):
    print(n, why)
