# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
# Windows smoke test for app selection, without downloading or starting any APK.
$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
New-Item -ItemType Directory "$root/system/etc" -Force | Out-Null
'fixture' | Set-Content "$root/system/etc/boot_class_path.txt"
$list = "$root/list.txt"
@('sample.first nofile=fixture', '', 'sample.second nofile=fixture') | Set-Content $list
function Invoke-Partition([string]$Part, [int]$Code, [string]$Pattern) {
  $lines = & pwsh -NoProfile -File "$PSScriptRoot/more.ps1" (Get-Process -Id $PID).Path $root $list "$root/apks" "$root/out" -Part $Part 2>&1
  if ($LASTEXITCODE -ne $Code -or "$lines" -notmatch $Pattern) { throw "Unexpected result for $Part $lines" }
  if ($Part -eq '2/2' -and ("$lines" -match 'sample.first' -or "$lines" -notmatch '1 apps in the list, 0 tested, 1 not tested')) { throw "Wrong partition $lines" }
  "PASS $Part $Pattern"
}
Invoke-Partition '0/2' 1 'Invalid app partition'
Invoke-Partition '3/2' 1 'Invalid app partition'
Invoke-Partition '1/0' 1 'Invalid app partition'
Invoke-Partition '3/3' 1 'Empty app partition'
Invoke-Partition '2/2' 0 'sample.second: NOT TESTED, fixture'
Clear-Content $list
Invoke-Partition '1/1' 1 'Empty app partition'
