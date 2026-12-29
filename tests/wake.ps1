# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An alarm, an alarm clock and a job of an app that is closed: Windows opens it at the time,
# without a window, and nothing stays afterwards (runtime/wake.cc).
#   wake.ps1 <android-run.exe> <Android folder> <where to put pictures> [<a real alarm clock: org.fossify.clock.apk>]
param([string]$Exe, [string]$Root, [string]$Out, [string]$Clock)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = (Resolve-Path $Exe).Path; $Root = (Resolve-Path $Root).Path
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = (Resolve-Path $Out).Path
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$folder = Split-Path $Exe
$opener = "$folder/Android.exe"; $made = -not (Test-Path $opener)
if ($made) { Copy-Item "$PSScriptRoot/../Android.exe" $opener }
$files = "$Root/data/user/0/org.example.checks/files"
$words = @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
  '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', 'engine.Main')
$logs = @()
function Start-Engine([string[]]$More) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  $words + $More | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  $one = [pscustomobject]@{ Process = $p; Said = $p.StandardError.ReadToEndAsync() }
  $script:logs += $one
  $one
}
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 100 }
  $false
}
# (An empty name would be that of a window without a title.)
function Get-Shown { $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $w -ne [IntPtr]::Zero -and [W]::IsWindowVisible($w) }
# An engine in another folder of this computer has a task too.
$other = 'Android Engine of another folder'
Register-ScheduledTask $other -Action (New-ScheduledTaskAction "$env:TEMP\another\Android.exe" '--wake') -Trigger (New-ScheduledTaskTrigger -Once -At (Get-Date).AddDays(2)) | Out-Null
function Read-Number([string]$Name) { [long]("$(Get-Content "$files/$Name" -ErrorAction Ignore)" -split ' ')[-1] }
# The app says what it wants later, and the person closes it.
function Set-Later([string]$What, [int]$Seconds) {
  Remove-Item "$files/set.txt", "$files/$What.txt" -ErrorAction Ignore
  $app = Start-Engine '--verbose', '--window', "--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=later;S.what=$What;S.seconds=$Seconds;end", 'org.example.checks'
  $set = Wait-For { Test-Path "$files/set.txt" } 40
  Start-Sleep -Seconds 1
  $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $ended = $app.Process.WaitForExit(25000)
  Check "$What`: the app is closed, and there is no process of it" ($set -and $ended -and (Get-Engines).Count -eq 0) "exit code $(if ($ended) { $app.Process.ExitCode }), $((Get-Engines).Count) processes"
}
New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
'notifications=true' | Out-File "$Root/data/system/permissions/org.example.checks" -Encoding ascii
if (-not (Test-Path "$Root/data/app/org.example.checks")) {  # (Windows opens apps by their name, so it has to be installed)
  $app = Start-Engine '--verbose', '--install', '/data/checks.apk'
  Check 'the app is installed' ($app.Process.WaitForExit(120000) -and (Test-Path "$Root/data/app/org.example.checks")) "exit code $($app.Process.ExitCode)"
}
# What a message of Windows says that has this text: it comes up at the edge of the screen, whatever program is in use.
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
function Get-Message([string]$Text, [double]$Seconds) {
  $walker = [Windows.Automation.TreeWalker]::ControlViewWalker; $every = [Windows.Automation.Condition]::TrueCondition
  $watch = [Diagnostics.Stopwatch]::StartNew()
  do {
    for ($one = $walker.GetFirstChild([Windows.Automation.AutomationElement]::RootElement); $one; $one = $walker.GetNextSibling($one)) {
      if ($one.Current.ClassName -ne 'Windows.UI.Core.CoreWindow') { continue }
      $says = @($one.FindAll('Descendants', $every) | ForEach-Object { $_.Current.Name } | Where-Object { $_ })
      if ($says -match [regex]::Escape($Text)) { return ($one.Current.Name, $says | ForEach-Object { $_ }) -join ' | ' }
    }
    Start-Sleep -Milliseconds 200
  } while ($watch.Elapsed.TotalSeconds -lt $Seconds)
}
try {
  # A reminder at a time.
  Set-Later 'alarm' 60
  $when = Read-Number 'set.txt'
  $task = Get-Task
  Check 'Windows has one task for it' (@($task).Count -eq 1) "$($task.TaskName): $($task.Triggers.StartBoundary), $($task.Actions.Execute) $($task.Actions.Arguments)"
  $script:shown = $false
  $rang = Wait-For { if (Get-Shown) { $script:shown = $true }; Test-Path "$files/alarm.txt" } 100
  $late = ((Read-Number 'alarm.txt') - $when) / 1000
  Check 'the alarm comes while the app is closed' ($rang -and $late -ge 0 -and $late -lt 3) ('{0:n2} s late' -f $late)
  Check 'no window comes with it' (-not $shown -and -not (Get-Shown))
  $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
  Check 'its notification is next to the clock' (Wait-For { [W]::Tray($w, 1) } 10) ([W]::Tray($w, 1))
  $message = Get-Message 'alarm.txt' 6
  $screen = [Drawing.Bitmap]::new([Windows.Forms.Screen]::PrimaryScreen.Bounds.Width, [Windows.Forms.Screen]::PrimaryScreen.Bounds.Height)
  [Drawing.Graphics]::FromImage($screen).CopyFromScreen(0, 0, 0, 0, $screen.Size); Save $screen 'message'; Show 'message'
  Check 'and Windows shows it as a message of its own' ([bool]$message) "$message"
  Start-Sleep 12
  Check 'and waits for the person' ([bool][W]::Tray($w, 1))
  Check "and its processes are found by their folder" ((Get-Engines).Count -gt 0) "$((Get-Engines).Count)"
  $before = (Get-Engines | Measure-Object CPU -Sum).Sum; Start-Sleep 5
  $work = (Get-Engines | Measure-Object CPU -Sum).Sum - $before
  Check 'without work for the processor' ($work -lt 0.15) ('{0:n2} s in 5 s' -f $work)
  Remove-Item "$files/seen.txt" -ErrorAction Ignore
  [void][W]::PostMessage($w, 0x8003, [IntPtr]::Zero, [IntPtr]0x10400)
  Check 'pressing it opens its screen' ((Wait-For { Test-Path "$files/seen.txt" } 10) -and (Get-Shown))
  Save (Wait-Quiet $w) 'opened'; Show 'opened'
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'and closed, it ends' (Wait-For { (Get-Engines).Count -eq 0 } 25)
  Check 'there is no task any more' (Wait-For { -not (Get-Task) } 5) "$((Get-Task).TaskName)"

  # An alarm clock that another process of the app takes back, and one that rings.
  Set-Later 'clock' 3600
  Check 'the computer wakes up for an alarm clock' ((Get-Task).Settings.WakeToRun)
  $page = '--verbose', '--window', '--intent=intent:package:org.example.checks#Intent;action=android.settings.APPLICATION_DETAILS_SETTINGS;component=engine.home/.SettingsActivity;end', 'engine.home', 'wait=4000', 'swipe=200,600,200,150', 'wait=1500', 'shot=/data/closed.png', 'until=פעילות_כשהיא_סגורה', 'press=פעילות_כשהיא_סגורה', 'wait=1500'
  $phone = Start-Engine ($page + 'shot=/data/closed.png' + 'wait=15000' + 'quit')
  Check 'the person switches it off in the settings, at once' (Wait-For { -not (Get-Task) } 40)
  [void]$phone.Process.WaitForExit(40000)
  $phone = Start-Engine ($page + 'quit'); [void]$phone.Process.WaitForExit(60000)
  Check 'and on again' ([bool](Get-Task))
  if (Test-Path "$Root/data/closed.png") { Copy-Item "$Root/data/closed.png" "$Out/closed.png"; Show 'closed' }
  Set-Later 'cancelled' 1
  Check 'an alarm of the last time can be cancelled' (-not (Get-Task))
  Remove-Item "$files/rings.txt" -ErrorAction Ignore
  Set-Later 'clock' 45
  Check 'the screen of an alarm clock comes by itself' ((Wait-For { Test-Path "$files/rings.txt" } 80) -and (Wait-For { Get-Shown } 5))
  $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
  Save (Wait-Quiet $w) 'rings'; Show 'rings'
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  [void](Wait-For { (Get-Engines).Count -eq 0 } 25)

  # A job: not at once, and not again and again.
  Remove-Item "$Root/data/system/wake.txt" -ErrorAction Ignore
  Set-Later 'job' 30
  $done = Wait-For { if (Get-Shown) { $script:shown = $true }; Test-Path "$files/job.txt" } 400
  Check 'a job is done while the app is closed' ($done -and -not $shown) ('{0:n0} s after its time' -f (((Read-Number 'job.txt') - (Read-Number 'set.txt')) / 1000))
  Check 'and the app ends by itself' (Wait-For { (Get-Engines).Count -eq 0 } 40)
  Set-Later 'job' 1000
  $next = Get-Next
  Check 'the next one waits for an hour' (($next - [datetimeoffset]::Now).TotalMinutes -gt 45) $next

  # A real alarm clock, set as another app or an assistant sets it.
  if ($Clock) {
    Copy-Item $Clock "$Root/data/clock.apk"
    $app = Start-Engine '--install', '/data/clock.apk'; [void]$app.Process.WaitForExit(120000)
    'notifications=true' | Out-File "$Root/data/system/permissions/org.fossify.clock" -Encoding ascii
    $at = (Get-Date).AddSeconds(100); $at = $at.AddSeconds(-$at.Second)  # (it knows only minutes)
    $app = Start-Engine '--verbose', '--window', "--intent=intent:#Intent;action=android.intent.action.SET_ALARM;component=org.fossify.clock/.activities.IntentHandlerActivity;i.android.intent.extra.alarm.HOUR=$($at.Hour);i.android.intent.extra.alarm.MINUTES=$($at.Minute);B.android.intent.extra.alarm.SKIP_UI=true;end", 'org.fossify.clock'
    $ended = $app.Process.WaitForExit(30000)
    Check 'the alarm clock is set, and the app has ended' ($ended -and (Get-Engines).Count -eq 0) "for $($at.ToString('HH:mm')), it is $((Get-Date).ToString('HH:mm:ss'))"
    $rang = Wait-For { Get-Shown } 120
    Check 'a real alarm clock rings while it is closed' ($rang -and [Math]::Abs(((Get-Date) - $at).TotalSeconds) -lt 6) "at $((Get-Date).ToString('HH:mm:ss'))"
    Start-Sleep 2; $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
    Save (Get-Picture $w) 'clock'; Show 'clock'
    Get-Engines | Stop-Process -Force; Start-Sleep 1
  }

  # What Setup does when it removes everything.
  & $Exe $Root --forget-boxes
  Check 'nothing stays in Windows' (-not (Get-Task))
  Check 'and what another folder has there stays' ([bool](Get-ScheduledTask $other -ErrorAction Ignore))
} finally {
  if ($failed) {  # what the way of Windows does not show
    "due: $(Get-Content "$Root/data/system/boxes/org.example.checks/due.txt" -ErrorAction Ignore)"; "wake: $(Get-Content "$Root/data/system/wake.txt" -ErrorAction Ignore)"
    Get-Task | Get-ScheduledTaskInfo | Format-List LastRunTime, LastTaskResult, NextRunTime | Out-String
    (Get-Task).Triggers | Format-List StartBoundary | Out-String
  }
  Get-Engines | Stop-Process -Force
  Get-Task | Unregister-ScheduledTask -Confirm:$false
  Unregister-ScheduledTask $other -Confirm:$false -ErrorAction Ignore
  if ($made) { Remove-Item $opener -ErrorAction Ignore }
  foreach ($one in $logs) {
    '--- log'
    $one.Said.Result -split "`n" | Where-Object { $_ -match '^\s*\[|engine|Exception|^\s+at ' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 25
  }
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
