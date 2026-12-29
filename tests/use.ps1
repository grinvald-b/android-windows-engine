# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What a person does with real apps, step by step, and whether it is there the next time: use_apps.txt.
#   use.ps1 <android-run.exe> <root> <pictures> [-Part 1/3]
param([string]$Exe, [string]$Root, [string]$Out, [string]$Part = '1/1')
$ErrorActionPreference = 'Stop'
$one, $all = [int[]]($Part -split '/')
$n = 0
$apps = @(Get-Content "$PSScriptRoot/use_apps.txt" | Where-Object { $_.Trim() } | ForEach-Object { ($_ -split '[ :]')[0] } | Select-Object -Unique | Where-Object { ($n++ % $all) -eq $one - 1 })
$apps | Out-File names.txt
Get-Content "$PSScriptRoot/use_apps.txt" | Where-Object { ($_ -split '[ :]')[0] -in $apps } | Out-File mine.txt
# What is on the phone of a person: folders, a folder of Windows that was chosen (/storage/picked), and music in it.
$folders = 'Documents', 'Recordings', 'Music', 'Podcasts' | ForEach-Object { "$Root/storage/emulated/0/$_" }
New-Item -ItemType Directory -Force ($folders + "$Root/storage/picked/1/Documents" + "$Root/storage/picked/1/Music") | Out-Null
python "$PSScriptRoot/fake_net.py" --music "$Root/storage/picked/1/Music"
if ($LASTEXITCODE) { 'FAIL  no music was made'; exit 1 }
$env:FETCH_ABI = 'x86_64,arm64-v8a'
if (-not (Test-Path more)) { python "$PSScriptRoot/fetch_apps.py" names.txt more }
$net = Start-Process python -ArgumentList "`"$PSScriptRoot/fake_net.py`"", 'net.txt' -PassThru -NoNewWindow
try {
  & "$PSScriptRoot/more.ps1" $Exe $Root mine.txt more $Out -Together 1 -Lines 60 -Twice -Limit 240
  $bad = $LASTEXITCODE
} finally {
  $net.Kill()
}
'What was asked of the podcast that there is not:'; Get-Content net.txt
exit $bad
