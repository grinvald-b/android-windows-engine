# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An app sets a timer and alarms in the clock app of the phone, and closes.  The clock, which is not open, rings in time,
# with a window that a person can stop it in.
#   alarm.ps1 <android-run.exe> <Android folder> <where to put pictures>     (after tests/people.txt, which installs the app)
param([string]$Exe, [string]$Root, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = "$(Resolve-Path $Exe)"; $Root = "$(Resolve-Path $Root)"; New-Item -ItemType Directory -Force $Out | Out-Null
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
'notifications=true' | Out-File "$Root/data/system/permissions/engine.clock" -Encoding ascii
$kept = "$Root/data/user/0/engine.clock/shared_prefs/clock.xml"
Remove-Item $kept -ErrorAction Ignore  # (a timer that an earlier test left would ring first)
function Get-Kept { if (Test-Path $kept) { [Net.WebUtility]::HtmlDecode([IO.File]::ReadAllText($kept)) } else { '' } }
function Get-Clock {
  Get-Process android-run -ErrorAction Ignore | ForEach-Object { [W]::Own('AndroidEngineWindow', $_.Id) } |
    Where-Object { $_ -ne [IntPtr]::Zero -and [W]::IsWindowVisible($_) -and [W]::Title($_) -match 'שעון' } | Select-Object -First 1
}
function Wait-For([int]$Seconds, [scriptblock]$What) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
    $it = & $What
    if ($it) { return $it }
    Start-Sleep -Milliseconds 300
  }
}
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none',
  '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=alarms;end',
  'org.example.checks', 'wait=8000', 'quit') | ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardError = $info.RedirectStandardOutput = $true
$info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
$asked = [Diagnostics.Stopwatch]::StartNew()
$p = [Diagnostics.Process]::Start($info); $errors = $p.StandardError.ReadToEndAsync(); $words = $p.StandardOutput.ReadToEndAsync()
Check 'the clock hears what the app wants' ([bool](Wait-For 40 { (Get-Kept) -match 'ביצים' -and (Get-Kept) -match 'לקום' })) "$(Get-Kept)"
Check 'and opens no window for it' ($null -eq (Get-Clock))
if (-not $p.WaitForExit(60000)) { $p.Kill($true) }
"$($words.Result)" -split "`n" -match '^ALARM'
Check 'the app finds the clock beforehand' ("$($words.Result)" -match 'is there: .*engine\.clock')
$known = Get-Kept
Check 'an alarm for two days of the week is one for these' ($known -match '"hour":7,"minute":15,"days":72')  # (Thursday 8, Sunday 64)

# The timer, then the alarm: each has a window, which goes when the person stops it.
foreach ($which in 'timer', 'alarm') {
  $clock = Wait-For 170 { Get-Clock }
  Check "the clock comes by itself: $which" ($null -ne $clock) "$([int]$asked.Elapsed.TotalSeconds) s after the app was opened"
  if (-not $clock) { break }
  Start-Sleep -Seconds 4; [void](Set-Front $clock)
  Save (Get-Picture $clock) "clock-$which"
  # (Hour, name, "snooze" and "stop" stand in the middle, one below the other; the last one ends it.)
  $r = [W]::Client($clock); $x = [int](($r.R - $r.L) / 2); $y = [int](($r.B - $r.T) / 2)
  Click $clock $x ($y + 110)
  if (-not (Wait-For 15 { -not [W]::IsWindowVisible($clock) })) { Save (Get-Picture $clock) "clock-stays-$which"; Check "its window goes when it is stopped: $which" $false; break }
}
$known = Get-Kept
Check 'the timer of the app is gone' ($known -notmatch 'ביצים')
Check 'the alarm rang once and is off' ($known -match '"on":false,"name":"לקום"') $known
if ($script:failed) {
  "$($errors.Result)" -split "`n" | Where-Object { $_ -match 'clock|larm|xception|^\s+at engine' -and $_ -notmatch 'aconfig|not done' } | Select-Object -Last 40
  if ($env:ANDROID_RUN_NOTES) {
    foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES | Where-Object { $_.LastWriteTime -gt (Get-Date).AddMinutes(-6) }) {
      $lines = @(Get-Content $n)
      if ($lines -match 'package engine\.clock') { "==== note $($n.Name)"; $lines | Where-Object { $_ -match 'engine: |clock|xception|^\s+at ' } | Select-Object -Last 45 }
    }
  }
}
Get-ChildItem $Out -Filter 'clock-*.png' | ForEach-Object { Show $_.BaseName }
exit $script:failed
