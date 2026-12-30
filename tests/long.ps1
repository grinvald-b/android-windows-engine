# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A working day in short: the home screen stays open, two real apps are used all the time, and others are
# opened and closed beside them.  At the end nothing may be slower, larger or left over.
#   long.ps1 <android-run.exe> <Android folder> <folder with APKs> [<minutes>]
param([string]$Exe, [string]$Root, [string]$Apks, [int]$Minutes = 60)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
New-Item -ItemType Directory -Force "$Root/data/apps" | Out-Null
$logs = New-Item -ItemType Directory -Force "$env:RUNNER_TEMP/long"
$count = 0
# (What it says goes to a file: an hour of it is much, and a pipe that nobody reads stops who writes.)
function Start-App([string]$Name, [string[]]$Words, [switch]$Window) {
  $script:count++
  $all = @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main') + @(if ($Window) { '--window' }) + $Words
  $said = "$logs/$count-$Name"
  $p = Start-Process $Exe -ArgumentList ($all | ForEach-Object { "`"$_`"" }) -PassThru -NoNewWindow -RedirectStandardOutput "$said.out" -RedirectStandardError "$said.err"
  [void]$p.Handle  # (without it there is no exit code later)
  [pscustomobject]@{ Name = $Name; Process = $p; Said = $said; Watch = [Diagnostics.Stopwatch]::StartNew(); Window = [IntPtr]::Zero; Early = $null }
}
function Wait-Shown($App) {
  while ($App.Watch.Elapsed.TotalSeconds -lt 60) {
    $App.Window = [W]::Started('AndroidEngineWindow', $App.Process.Id)
    if ($App.Window -ne [IntPtr]::Zero -and [W]::Title($App.Window) -ne '') { return $true }
    if ($App.Process.HasExited) { return $false }
    Start-Sleep -Milliseconds 40
  }
  $false
}
function Get-Size($App) {
  $App.Process.Refresh()
  [pscustomobject]@{ Memory = [int]($App.Process.PrivateMemorySize64 / 1MB); Handles = $App.Process.HandleCount; Threads = $App.Process.Threads.Count }
}
function Get-Disk { [int](((Get-ChildItem "$Root/data", "$env:TEMP" -Recurse -File -Force -ErrorAction Ignore | Where-Object FullName -notlike "$logs*" | Measure-Object Length -Sum).Sum) / 1MB) }
function Get-Middle($All) { $sorted = @($All | Sort-Object); $sorted[[int][Math]::Floor($sorted.Count / 2)] }

$seconds = $Minutes * 60
$home_ = Start-App 'home' 'engine.home' -Window
Check 'the home screen opens' (Wait-Shown $home_)
$used = foreach ($apk in Get-ChildItem $Apks -Filter *.apk) {
  Copy-Item $apk "$Root/data/apps/"
  Start-App $apk.BaseName "/data/apps/$($apk.Name)", "explore=$($seconds + 60)", 'quit'
}
$stay = @($home_) + $used
$watch = [Diagnostics.Stopwatch]::StartNew(); $times = @{}; $bad = 0; $half = $null; $rounds = 0; $told = 0; $disk = 0
$checks = '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=files,database,threads,film%20sound;end'
while ($watch.Elapsed.TotalSeconds -lt $seconds) {
  foreach ($one in @{ Name = 'hello'; Words = @('/data/hello.apk') }, @{ Name = 'browser'; Words = @('engine.browser') }, @{ Name = 'checks'; Words = @($checks, '/data/checks.apk') }) {
    $app = Start-App $one.Name $one.Words -Window
    $shown = Wait-Shown $app
    if ($shown) { $times[$one.Name] = @($times[$one.Name] | Where-Object { $_ }) + $app.Watch.Elapsed.TotalSeconds; Start-Sleep -Seconds 4; [void][W]::PostMessage($app.Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
    $ended = $app.Process.WaitForExit(20000); if (-not $ended) { $app.Process.Kill($true) }
    if (-not $shown -or -not $ended -or $app.Process.ExitCode) { $bad++; "$($one.Name) in round ${rounds}: shown $shown, ended $ended, exit code $($app.Process.ExitCode)"; Get-Content "$($app.Said).err" -Tail 25 }
    else { Remove-Item "$($app.Said).*" -ErrorAction Ignore }
  }
  $rounds++
  # (What is there after a sixth of the time is what they need; what is more at the end was not given back.
  # The memory is asked again at half of the time: caches are full by then, and what still grows would grow for ever.)
  if ($null -eq $half -and $watch.Elapsed.TotalSeconds -gt $seconds / 2) { $half = @{}; foreach ($app in $stay) { if (-not $app.Process.HasExited) { $half[$app.Name] = (Get-Size $app).Memory } } }
  if (-not $home_.Early -and $watch.Elapsed.TotalSeconds -gt $seconds / 6) { foreach ($app in $stay) { if (-not $app.Process.HasExited) { $app.Early = Get-Size $app } }; $disk = Get-Disk }
  if ($watch.Elapsed.TotalMinutes -ge $told) {
    $told += 5
    '{0,3:n0} min, round {1}: {2}' -f $watch.Elapsed.TotalMinutes, $rounds, (($stay | ForEach-Object { if ($_.Process.HasExited) { "$($_.Name) ENDED" } else { $s = Get-Size $_; "$($_.Name) $($s.Memory) MB, $($s.Handles) handles, $($s.Threads) threads" } }) -join '; ')
  }
}
Check 'every app opened and closed' ($bad -eq 0) "$($count - $stay.Count) times, $bad failed"
foreach ($name in $times.Keys | Sort-Object) {
  $all = $times[$name]; $part = [int][Math]::Max(1, [Math]::Floor($all.Count / 4))
  $first = Get-Middle $all[0..($part - 1)]; $last = Get-Middle $all[(-$part)..-1]
  Check "$name opens as fast as at the beginning" ($last -lt $first * 1.4 + 0.3) ('{0:n1} s, then {1:n1} s' -f $first, $last)
}
$larger = 0
foreach ($app in $stay) {
  $alive = -not $app.Process.HasExited
  Check "$($app.Name) runs until the end" $alive "$(if (-not $alive) { "exit code $($app.Process.ExitCode)" })"
  if (-not $alive -or -not $app.Early) { $larger++; Get-Content "$($app.Said).err" -Tail 60 -ErrorAction Ignore; continue }
  $now = Get-Size $app; $was = $app.Early
  $good = $now.Memory -lt $was.Memory * 1.25 + 60 -and $now.Handles -lt $was.Handles * 1.25 + 60 -and $now.Threads -lt $was.Threads * 1.25 + 10
  if (-not $good) { $larger++ }
  $grown = $now.Memory - $half[$app.Name]
  Check "$($app.Name) does not go on growing" ($null -ne $half[$app.Name] -and $grown -lt 60) "$grown MB in the second half"
  if ($grown -ge 60) { $larger++ }
  Check "$($app.Name) is not larger than it was" $good "memory $($was.Memory), then $($now.Memory) MB; handles $($was.Handles), then $($now.Handles); threads $($was.Threads), then $($now.Threads)"
}
$more = (Get-Disk) - $disk
Check 'nothing gathers on the disk' ($more -lt 150) "$more MB more"
foreach ($app in $used) { if (-not $app.Process.WaitForExit(120000)) { $app.Process.Kill($true) }; "$($app.Name): $((Get-Content "$($app.Said).out" -ErrorAction Ignore | Where-Object { $_ -match '^(explored|FAIL)' }) -join ' ')" }
[void][W]::PostMessage($home_.Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); [void]$home_.Process.WaitForExit(20000)
Start-Sleep -Seconds 3
$left = @(Get-Process android-run -ErrorAction Ignore)
Check 'no process is left' (-not $left.Count) $left.Count
Check 'after all that the memory is as it was' ($larger -eq 0 -and -not $left.Count) "$rounds rounds in $Minutes minutes"
"$failed failed"
if ($failed) { exit 1 }
exit 0
