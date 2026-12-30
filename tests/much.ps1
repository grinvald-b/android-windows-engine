# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What one app gives another comes whole, whether the other one is closed or open: a text that is longer than a command
# line of Windows, things that are no words, and a file.  What is more than Android lets through is refused, and the app
# hears of it.  (org.example.checks.Much)
#   much.ps1 <android-run.exe> <Android folder> <output folder>
param([string]$Exe, [string]$Root, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
Remove-Item $Out -Recurse -ErrorAction Ignore; New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
$env:ANDROID_RUN_NOTES = "$Out"  # what the app says that another one opens
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
$early = @(Get-Process android-run -ErrorAction Ignore | ForEach-Object Id)
function Start-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $info.RedirectStandardOutput = $true
  $info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Said = $p.StandardOutput.ReadToEndAsync(); Log = $p.StandardError.ReadToEndAsync() }
}
function Stop-Apps { Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $early } | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Milliseconds 700 }
function Get-Told([int]$Letters) { @(Get-ChildItem $Out -Filter *.txt | Get-Content -Encoding utf8 -ErrorAction Ignore) -match "^MUCH got $Letters " | Select-Object -First 1 }
$all = @()
foreach ($apk in 'checks', 'checks37') {
  $one = Start-App '--install', "/data/$apk.apk"; [void]$one.Process.WaitForExit(90000)
  Check "$apk is installed" ($one.Process.HasExited -and $one.Process.ExitCode -eq 0)
}
$plain = 'keys \[android\.intent\.extra\.TEXT, letters, only\]$'
$things = 'who ComponentInfo\{org\.example\.checks/org\.example\.checks\.Much\} list \[א, b\] keys \[android\.intent\.extra\.TEXT, letters, list, only, who\]$'
$file = 'file תוכן של שלום\.txt keys \[android\.intent\.extra\.STREAM, android\.intent\.extra\.TEXT, letters, only\]$'
foreach ($case in @{ Letters = 6000; What = $plain }, @{ Letters = 6001; What = $things; More = 'S.things=1;'; Open = $true },
                  @{ Letters = 4200; What = $things; More = 'S.things=1;' }, @{ Letters = 300001; What = $plain; Open = $true },
                  @{ Letters = 300000; What = $things; More = 'S.things=1;' }, @{ Letters = 21; What = $file; More = "S.file=$([uri]::EscapeDataString('שלום.txt'));"; Open = $true },
                  @{ Letters = 20; What = $file; More = "S.file=$([uri]::EscapeDataString('שלום.txt'));" }) {
  if (-not $case.Open) { Stop-Apps }
  $from = Start-App '--window', "--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=gives%20much;S.letters=$($case.Letters);$($case.More)end", 'org.example.checks', 'wait=6000', 'quit'
  $all += $from; $told = ''
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while (-not $told -and $watch.Elapsed.TotalSeconds -lt 45) { Start-Sleep -Milliseconds 200; $told = Get-Told $case.Letters }
  Check "$($case.Letters) letters come to an app that is $(if ($case.Open) { 'open' } else { 'closed' })" ("$told" -match "^MUCH got $($case.Letters) whole true " -and "$told" -match $case.What) $told
  if (-not $from.Process.WaitForExit(20000)) { $from.Process.Kill() }
}
Stop-Apps
$from = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=gives%20much;S.letters=1000000;end', 'org.example.checks', 'wait=5000', 'quit'
$all += $from; if (-not $from.Process.WaitForExit(45000)) { $from.Process.Kill() }
$said = @($from.Said.Result -split '\r?\n' -match '^MUCH') -join '; '
Check 'a million letters are refused, as on a phone' ($said -match '^MUCH refused 1000000 android\.os\.TransactionTooLargeException') $said
# An app goes on while Windows opens what it asked for, also if Windows first asks the person which program to use.
$known = @(Get-Process | ForEach-Object Id)
foreach ($link in 'mailto:someone@example.org', 'https://localhost:9/', 'mailto:other@example.org') {
  $from = Start-App '--window', "--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=a%20link;S.link=$([uri]::EscapeDataString($link));end", 'org.example.checks', 'wait=8000', 'quit'
  $all += $from; $ended = $from.Process.WaitForExit(45000); if (-not $ended) { $from.Process.Kill() }
  $said = @($from.Said.Result -split '\r?\n' -match '^LINK') -join '; '
  Check "an app does not wait for Windows: $link" ($ended -and $said -match '^LINK (\d+) ms' -and [int]$Matches[1] -lt 3000) $said
}
Get-Process | Where-Object { $_.Id -notin $known -and $_.Name -match '^(OpenWith|msedge|chrome|firefox)$' } | Stop-Process -Force -ErrorAction Ignore
Check 'nothing is left waiting' (@(Get-ChildItem "$Root.waiting" -Force -ErrorAction Ignore).Count -eq 0)
Stop-Apps; $env:ANDROID_RUN_NOTES = $null
if ($failed) {
  foreach ($one in $all) { '--- from'; "$($one.Said.Result)`n$($one.Log.Result)" -split "`n" | Where-Object { $_ -match 'engine: |MUCH|Exception|^\s+at ' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 25 | ForEach-Object { $_.Substring(0, [Math]::Min(220, $_.Length)) } }
  foreach ($one in Get-ChildItem $Out -Filter *.txt) { "--- to $($one.Name)"; Get-Content $one -Encoding utf8 | Where-Object { $_ -match 'engine: |MUCH|Exception|^\s+at ' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 25 | ForEach-Object { $_.Substring(0, [Math]::Min(220, $_.Length)) } }
}
"$failed failed"
exit [int]($failed -ne 0)
