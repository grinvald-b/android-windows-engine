# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The machines of the tests do not know where they are.  This file says that they are at the Western Wall, for
# ANDROID_RUN_PLACE (runtime/place.cc).
# In the same way ANDROID_RUN_WHO (runtime/who.cc) says that Windows Hello works, knows a finger, and that the person says yes.
function New-Who([string]$Path) { [IO.File]::WriteAllText([IO.Path]::GetFullPath($Path, (Get-Location).Path), '0 8 0') }
function New-Place([string]$Path) {
  [IO.File]::WriteAllText([IO.Path]::GetFullPath($Path, (Get-Location).Path), "31.7767 35.2345 12.5 735 3 - -")
}
