# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The machines of the tests do not know where they are.  This file says that they are at the Western Wall, for
# ANDROID_RUN_PLACE (runtime/place.cc).
function New-Place([string]$Path) {
  [IO.File]::WriteAllText([IO.Path]::GetFullPath($Path, (Get-Location).Path), "31.7767 35.2345 12.5 735 3 - -")
}
