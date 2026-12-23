#!/usr/bin/env bash
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What we change in the sources of the translator, in frameworks/libs/binary_translation.
set -euo pipefail

# It writes hundreds of lines to the log of every app, about each piece that it
# translates.  With property berberis.tracing they can still be had.
file=base/include/berberis/base/tracing.h
grep -q '^  ALOGD(__VA_ARGS__)$' "$file"
sed -i 's/^  ALOGD(__VA_ARGS__)$/  do { if (false) ALOGD(__VA_ARGS__); } while (0)/' "$file"

git diff --stat 2> /dev/null || true
