# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Two apps at once on a computer that can promise only 4 GB more, as one with 8 GB may be: an ordinary one, and one
# that asks for a large heap and fills it with more than an ordinary app may have.  They come to the front in turn,
# and each time every byte that they keep is looked at.  An ordinary app that wants as much is refused, as on a phone.
#   heaps.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
. "$PSScriptRoot/hog.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 100 }
  $false
}
function Get-Told([string]$Package) {
  $file = "$Root/data/user/0/$Package/files/heap.txt"
  if (Test-Path $file) { @(Get-Content $file) } else { @() }
}
function Start-Heap([string]$Package, [string]$Apk, [int]$Hold) {
  Remove-Item "$Root/data/user/0/$Package/files/heap.txt" -ErrorAction Ignore
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map',
    'engine.Main', '--verbose', '--window', "--intent=intent:#Intent;component=$Package/org.example.heap.HeapActivity;S.hold=$Hold;end", $Apk) | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false); $info.Environment['ANDROID_RUN_LOG'] = '1'
  $process = [Diagnostics.Process]::Start($info)
  @{ Package = $Package; Process = $process; Said = $process.StandardError.ReadToEndAsync(); Window = [IntPtr]::Zero }
}
$apps = @()
try {
  Check 'Windows can promise only 4 GB more' ([Hog]::Take(4096)) ([Hog]::Left())
  $large = Start-Heap 'org.example.heap' '/data/heap.apk' 340
  $small = Start-Heap 'org.example.heap2' '/data/heap2.apk' 150
  $apps = $large, $small
  foreach ($app in $apps) {
    Check "$($app.Package) opens" (Wait-For { $app.Window = [W]::Started('AndroidEngineWindow', $app.Process.Id); $app.Window -ne [IntPtr]::Zero -and (Get-Told $app.Package) -match '^SHOWN 1 ' } 60)
  }
  Check 'the one with a large heap may have 512 MB, and has 340 of them' ((Get-Told 'org.example.heap') -join ' ' -match 'MOST 512 class 256 large 512 HOLDS 340 REFUSED SHOWN 1 holds 340 wrong 0') ((Get-Told 'org.example.heap') -join '; ')
  Check 'the ordinary one may have 256 MB, and has 150 of them' ((Get-Told 'org.example.heap2') -join ' ' -match 'MOST 256 class 256 large 512 HOLDS 150 REFUSED SHOWN 1 holds 150 wrong 0') ((Get-Told 'org.example.heap2') -join '; ')
  foreach ($app in $apps) { $app.Process.Refresh() }
  Check 'both together take less than 3 GB of what Windows can promise' (($apps | ForEach-Object { $_.Process.PrivateMemorySize64 } | Measure-Object -Sum).Sum -lt 3GB) "$(($apps | ForEach-Object { [int]($_.Process.PrivateMemorySize64 / 1MB) }) -join ' + ') MB; $([Hog]::Left()) are left"
  foreach ($time in 2, 3, 4) {
    foreach ($app in $apps) {
      $other = if ($app -eq $large) { $small } else { $large }
      [void][W]::ShowWindow($other.Window, 6); [void][W]::ShowWindow($app.Window, 6)
      $hidden = Wait-For { (Get-Told $app.Package) -contains "HIDDEN $($time - 1)" } 20
      [void][W]::ShowWindow($app.Window, 9); [void][W]::SetForegroundWindow($app.Window)
      $shown = Wait-For { (Get-Told $app.Package) -match "^SHOWN $time " } 30
      $last = @(Get-Told $app.Package)[-1]
      Check "$($app.Package) comes back, time $($time - 1)" ($hidden -and $shown -and $last -match "^SHOWN $time holds [1-9]\d* wrong 0$") $last
    }
  }
  $greedy = Start-Heap 'org.example.heap2b' '/data/heap2b.apk' 340; $apps += $greedy
  Check 'an ordinary app that wants 340 MB is told that there is no more' (Wait-For { (Get-Told $greedy.Package) -match '^FULL at (1\d\d|2[0-4]\d|25[0-6])$' } 90) ((Get-Told $greedy.Package) -join '; ')
  foreach ($app in $large, $small) {
    Check "$($app.Package) still runs and was opened once" (-not $app.Process.HasExited -and @((Get-Told $app.Package) -match '^MOST').Count -eq 1)
    [void][W]::PostMessage($app.Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
    Check "$($app.Package) ends when it is closed" ($app.Process.WaitForExit(30000) -and $app.Process.ExitCode -eq 0) $(if ($app.Process.HasExited) { "exit code $($app.Process.ExitCode)" })
  }
} finally {
  [Hog]::Give()
  foreach ($app in $apps) {
    if (-not $app.Process.HasExited) { $app.Process.Kill() }
    $app.Said.Result -split "`n" | Where-Object { $_ -match 'engine|Exception|Error' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 8
  }
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
