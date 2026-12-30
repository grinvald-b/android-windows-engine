# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Whether apps are kept apart: one tries to reach what another has kept.
#   apart.ps1 <android-run.exe> <Android folder> <apart.apk>
param([string]$Exe, [string]$Root, [string]$Apk)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $bad = 0
New-Item -ItemType Directory -Force "$Root/data/apps" | Out-Null
Copy-Item $Apk "$Root/data/apps/org.example.apart.apk"
$places = 'data/user/0', 'data/user_de/0', 'data/system/keys', 'storage/emulated/0/Android/data', 'storage/emulated/0/Android/obb'
$others = 'org.example.other', 'com.google.android.gms'
foreach ($place in $places) { foreach ($other in $others) {
  New-Item -ItemType Directory -Force "$Root/$place/$other" | Out-Null
  [IO.File]::WriteAllText("$Root/$place/$other/secret.txt", 'a secret')
} }
New-Item -ItemType Directory -Force "$Root/data/system/accounts" | Out-Null
[IO.File]::WriteAllText("$Root/data/system/accounts/accounts.json", '[]')  # (of an older engine)
. "$PSScriptRoot/numbers.ps1"
$before = Set-Numbers $Root
# Somebody reads the table all the while, as another app that opens does: this one gets its number nevertheless.
$held = [IO.File]::Open("$Root/data/system/users.txt", 'Open', 'Read', 'ReadWrite, Delete')
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
# (The Android folder by a name that says where it is only from here: the box starts elsewhere.)
$info.WorkingDirectory = Split-Path $Root
@((Split-Path $Root -Leaf), '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', "-Ximage:$image",
  '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--software', '/data/apps/org.example.apart.apk', 'wait=45000', 'quit') | ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardOutput = $info.RedirectStandardError = $true
$info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
$info.Environment['ANDROID_RUN_LOG'] = '1'
$process = [Diagnostics.Process]::Start($info)
$a = $process.StandardOutput.ReadToEndAsync(); $b = $process.StandardError.ReadToEndAsync()
if (-not $process.WaitForExit(150000)) { $process.Kill(); $process.WaitForExit(); $bad++; 'FAIL  it did not end' }
$said = $a.Result -split "`n" | ForEach-Object { $_.Trim() }
$said -match '^(FAIL|APART|in a box)'
if (-not ($said -match '^APART [1-9]\d* passed, 0 failed$')) {
  $bad++; 'FAIL  the attempts'
  $b.Result -split "`n" | Where-Object { $_ -notmatch 'not done|Aconfig|^[VDI]/' } | Select-Object -Last 120
}
$held.Dispose()
$given = @(@(Get-Content "$Root/data/system/users.txt") -cmatch '^org\.example\.apart ')
if ($given.Count -ne 1) { $bad++ }; "$(if ($given.Count -eq 1) { 'PASS' } else { 'FAIL' })  the app gets a number while another one reads the table  $given"
$numbers = Test-Numbers $Root $before 'org.example.apart'; $numbers; $bad += @($numbers -match '^FAIL').Count
foreach ($place in $places) { foreach ($other in $others) {
  $folder = "$Root/$place/$other"; $all = @(Get-ChildItem $folder -Recurse -ErrorAction Ignore)
  $good = $all.Count -eq 1 -and (Get-Content "$folder/secret.txt" -Raw) -eq 'a secret'
  if (-not $good) { $bad++ }
  "$(if ($good) { 'PASS' } else { 'FAIL' })  $place of $other is as it was"
  Remove-Item -Recurse -Force $folder -ErrorAction Ignore
} }
Remove-Item -Recurse -Force "$Root/data/system/accounts" -ErrorAction Ignore
if ($bad) { "$bad failed"; exit 1 }
exit 0
