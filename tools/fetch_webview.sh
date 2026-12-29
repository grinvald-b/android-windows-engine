#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A newer browser engine (WebView) than the one in Google's image, from Android's own repository of what is built
# from the open source of Chromium.  setup/Work.cs has the same numbers and does the same on the PC of a person.
#   fetch_webview.sh <folder>    makes <folder>/<number of the version>/base.apk
set -euo pipefail
number=782700507 version=149.0.7827.5 commit=d623e7b66d22b878a13763e88c9b154bab22438f
sha=df92842338a5c225feace2fb506381747992643aea8306c27728b055f7d4bf64
dest=${1:?folder}
[ -f "$dest/$number/base.apk" ] && exit 0
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
curl -fsSL --retry 3 -o "$tmp/w.tar.gz" "https://android.googlesource.com/platform/external/chromium-webview/+archive/$commit/$version/x86_64.tar.gz"
tar -xzf "$tmp/w.tar.gz" -C "$tmp" webview.apk
# (Its signature says nothing: that key is a public one, for tests.)
echo "$sha  $tmp/webview.apk" | sha256sum -c -
mkdir -p "$dest/$number"; mv "$tmp/webview.apk" "$dest/$number/base.apk"
ls -l "$dest/$number"
