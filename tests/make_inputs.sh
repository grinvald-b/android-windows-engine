#!/usr/bin/env bash
# Builds the test dex/apk with the runner's Android SDK, and the reference
# output with Google's own Linux dexdump.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="${1:?output directory}"; mkdir -p "$out"
sdk="${ANDROID_HOME:?ANDROID_HOME is not set}"
bt="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
echo "build-tools: $bt"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
javac -encoding UTF-8 --release 11 -d "$tmp" "$here/java/Hello.java"
"$bt/d8" --release --min-api 26 --output "$tmp" "$tmp/Hello.class"
cp "$tmp/classes.dex" "$out/hello.dex"
(cd "$tmp" && zip -q hello.apk classes.dex); cp "$tmp/hello.apk" "$out/"
# An uncompressed dex past the first 64 KiB, which is mapped straight from the apk.
head -c 100000 /dev/urandom > "$tmp/filler.bin"
(cd "$tmp" && zip -q -0 stored.apk filler.bin classes.dex)
"$bt/zipalign" -f 4 "$tmp/stored.apk" "$out/stored.apk"
head -c 200 "$out/hello.dex" > "$out/truncated.dex"
"$bt/dexdump" -d "$out/hello.dex" > "$out/expected.txt"

# A real program with thousands of methods: Google's own apksigner.
mkdir "$tmp/real"
"$bt/d8" --release --min-api 26 --output "$tmp/real" "$bt/lib/apksigner.jar"
(cd "$tmp/real" && zip -q real.apk ./*.dex); cp "$tmp/real/real.apk" "$out/"
(cd "$out" && "$bt/dexdump" -d real.apk > "$tmp/real.txt")
wc -lc "$tmp/real.txt"; gzip -9c "$tmp/real.txt" > "$out/real.txt.gz"

# The same damaged files every time, and new ones on each run.
python3 "$here/make_broken.py" "$out/hello.dex" "$out/hello.apk" "$out/broken" 1 300
python3 "$here/make_broken.py" "$out/hello.dex" "$out/hello.apk" "$out/broken" "${GITHUB_RUN_NUMBER:-2}" 300
# Those that once ended it, in every run.
for file in 9-127 13-262 14-117 17-012 17-065 22-273 27-254 51-137 53-084 54-284 57-047 58-016 58-064; do
  python3 "$here/make_broken.py" "$out/hello.dex" "$out/hello.apk" "$tmp/broken" "${file%-*}" 300
  cp "$tmp/broken/$file.dex" "$out/broken/"
done
