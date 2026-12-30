# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A real alarm clock is set again and again, its app is closed, and it has to ring each time at its minute.
#   clock.ps1 <android-run.exe> <Android folder> <where to put pictures> <org.fossify.clock.apk> [<how many times>]
param([string]$Exe, [string]$Root, [string]$Out, [string]$Clock, [int]$Times = 10)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = (Resolve-Path $Exe).Path; $Root = (Resolve-Path $Root).Path
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = (Resolve-Path $Out).Path
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$opener = "$(Split-Path $Exe)/Android.exe"; $made = -not (Test-Path $opener)
if ($made) { Copy-Item "$PSScriptRoot/../Android.exe" $opener }
$words = @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
  '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main')
$app = 'org.fossify.clock'; $box = "$Root/data/system/boxes/$app"
function Start-Engine([string[]]$More) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  $words + $More | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $info.Environment['ANDROID_RUN_STUCK'] = '26'  # (one that should have ended by then tells where it is)
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Said = $p.StandardError.ReadToEndAsync() }
}
# All windows of apps, also those that nobody sees.
function Get-Windows {
  for ($w = [IntPtr]::Zero; ($w = [W]::FindWindowEx([IntPtr]::Zero, $w, 'AndroidEngineWindow', [NullString]::Value)) -ne [IntPtr]::Zero;) {
    [pscustomobject]@{ Window = $w; Process = [W]::Owner($w); Shown = [W]::IsWindowVisible($w); Title = [W]::Title($w) }
  }
}
# What there is on the way from the task of Windows to the app.
function Get-State {
  $task = Get-Task
  "$((Get-Date).ToString('HH:mm:ss.f')) task: $($task.State) $($task.Triggers.StartBoundary), last $(($task | Get-ScheduledTaskInfo -ErrorAction Ignore | ForEach-Object { "$($_.LastRunTime.ToString('HH:mm:ss')) result $($_.LastTaskResult)" }))"
  "  due: $(Get-Content "$box/due.txt" -ErrorAction Ignore); wake: $(Get-Content "$Root/data/system/wake.txt" -ErrorAction Ignore)"
  Get-CimInstance Win32_Process -Filter "Name='android-run.exe' OR Name='Android.exe'" | ForEach-Object { "  $($_.ProcessId) of $($_.ParentProcessId), since $($_.CreationDate.ToString('HH:mm:ss.f')): ...$("$($_.CommandLine)" -replace '^.*engine\.Main"?', '')" }
  Get-Windows | ForEach-Object { "  window $($_.Window) of $($_.Process), seen: $($_.Shown), $($_.Title)" }
}
wevtutil set-log Microsoft-Windows-TaskScheduler/Operational /enabled:true
New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
try {
  Copy-Item $Clock "$Root/data/clock.apk"
  $one = Start-Engine '--install', '/data/clock.apk'
  Check 'the alarm clock is installed' ($one.Process.WaitForExit(120000) -and (Test-Path "$Root/data/app/$app"))
  'notifications=true' | Out-File "$Root/data/system/permissions/$app" -Encoding ascii
  $rings = 0
  foreach ($i in 1..($Times + 1)) {
    # An app whose alarm is less than 20 s away stays and rings itself (SOON in Alarms.java); any other ends, and Windows
    # opens it again.  The last round is of the first kind, and all others have time enough to be of the second.
    $near = $i -gt $Times
    if ($near) { while ((Get-Date).Second -ne 35) { Start-Sleep -Milliseconds 100 } }
    # Each time as the first time.
    Remove-Item "$Root/data/user/0/$app", $box -Recurse -Force -ErrorAction Ignore
    $began = Get-Date; $at = $began.AddSeconds($(if ($near) { 60 } else { 105 })); $at = $at.AddSeconds(-$at.Second).AddMilliseconds(-$at.Millisecond)
    $one = Start-Engine '--verbose', '--window', "--intent=intent:#Intent;action=android.intent.action.SET_ALARM;component=$app/.activities.IntentHandlerActivity;i.android.intent.extra.alarm.HOUR=$($at.Hour);i.android.intent.extra.alarm.MINUTES=$($at.Minute);B.android.intent.extra.alarm.SKIP_UI=true;end", $app
    $ended = $one.Process.WaitForExit($(if ($near) { 18000 } else { 30000 }))
    $states = @(Get-State); $rang = $null; $stays = -not $ended -and -not $near
    if ($stays) { Get-Engines | Stop-Process -Force; [void]$one.Process.WaitForExit(5000) }  # (its window is not that of the ring)
    $next = [Diagnostics.Stopwatch]::StartNew()
    while (-not $rang -and (Get-Date) -lt $at.AddSeconds(60)) {
      $rang = Get-Windows | Where-Object Shown | Select-Object -First 1
      if ($rang) { $when = Get-Date } elseif ($next.Elapsed.TotalSeconds -gt 5) { $states += Get-State; $next.Restart() }
      Start-Sleep -Milliseconds 100
    }
    $late = if ($rang) { ($when - $at).TotalSeconds } else { -1 }
    # (Whose window it is: that of the process which set the alarm, or of one that Windows opened for it.)
    $own = $rang -and -not $one.Process.HasExited -and $one.Process.Id -in $rang.Process, (Get-CimInstance Win32_Process -Filter "ProcessId=$($rang.Process)").ParentProcessId
    $good = $ended -ne $near -and [bool]$own -eq $near -and $rang -and [Math]::Abs($late) -lt 6
    Check "$i`: it rings at its minute$(if ($near) { ', by the app that set it' })" $good ('for {0:HH:mm}, set at {1:HH:mm:ss}, {2}' -f $at, $began, $(if ($rang) { '{0:n1} s late' -f $late } else { 'not at all' }))
    if (-not $good) {
      "ended before it was waited for: $ended, the ring is of the process that set it: $([bool]$own)"
      # (What it said is whole only when nobody can write to it any more.)
      Get-Engines | Stop-Process -Force
      if (-not $one.Said.Wait(10000)) { 'what it said does not come to an end'; $one = [pscustomobject]@{ Said = [pscustomobject]@{ Result = '' } } }
      if ($stays) { 'the app that set it did not end:'; $one.Said.Result -split "`n" | Select-Object -Last 400 | ForEach-Object { '  ' + $_.Substring(0, [Math]::Min(230, $_.Length)) } }
      $states
      'what the app said when it was set'; $one.Said.Result -split "`n" | Where-Object { $_ -match '^engine: \d|^\[engine|the app ' -and $_ -notmatch 'not done' } | Select-Object -Last 15
      'what Windows did'; Get-WinEvent -FilterHashtable @{ LogName = 'Microsoft-Windows-TaskScheduler/Operational'; StartTime = $began } -ErrorAction Ignore | Where-Object Message -match 'Android Engine' | Sort-Object TimeCreated | ForEach-Object { "$($_.TimeCreated.ToString('HH:mm:ss.f')) $($_.Id) $(($_.Message -split "`n")[0])" }
      Get-WinEvent -FilterHashtable @{ LogName = 'Application'; Level = 1, 2; StartTime = $began } -ErrorAction Ignore | ForEach-Object { "$($_.TimeCreated.ToString('HH:mm:ss.f')) $($_.ProviderName) $(($_.Message -split "`n")[0..3] -join ' ')" }
      "notices: $(Get-Content "$box/notices.json" -ErrorAction Ignore)"
    }
    if ($good) { $rings++ }
    Get-Engines | Stop-Process -Force; Start-Sleep 1
  }
  Check 'it rang each time' ($rings -eq $Times + 1) "$rings of $($Times + 1)"
} finally {
  Get-Engines | Stop-Process -Force
  & $Exe $Root --forget-boxes
  if ($made) { Remove-Item $opener -ErrorAction Ignore }
}
"$failed failed"
exit $failed
