# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A letter comes while the window of the app of mail is closed, and the person is told, without a window.
# As on a phone there are two ways, and both are tested: the app stays, with a notification that says so, and the
# server tells it; or its process has ended, and Windows opens it when it wants to look again.  After use.ps1, with
# the account and the server of it.
#   letters.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = (Resolve-Path $Exe).Path; $Root = (Resolve-Path $Root).Path
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = (Resolve-Path $Out).Path
$app = 'com.fsck.k9'
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$opener = "$(Split-Path $Exe)/Android.exe"; $made = -not (Test-Path $opener)
if ($made) { Copy-Item "$PSScriptRoot/../Android.exe" $opener }
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 200 }
  $false
}
function Get-Shown { $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $w -ne [IntPtr]::Zero -and [W]::IsWindowVisible($w) }
# What the notifications of the app say now.
function Get-Notices {
  $file = "$Root/data/system/boxes/$app/notices.json"
  if (-not (Test-Path $file)) { return @() }
  try { @([IO.File]::ReadAllText($file, [Text.Encoding]::UTF8) | ConvertFrom-Json | ForEach-Object { $_ } | ForEach-Object { "$($_.title) - $($_.text)" }) } catch { @() }  # (it is written at this moment)
}
# How often an app told the server that it waits for letters.
function Get-Waits { @(Get-Content mail.txt -ErrorAction Ignore | Where-Object { $_ -match '\| C: \S+ IDLE\b' }).Count }
function Get-Told { [bool](Get-Notices | Where-Object { $_ -match $script:subject }) }
# What the app asked since then, in its order: "<connection> open", "<connection> idle", and "letter" (mail_between.py).
function Get-Asked([int]$Since) { @(Get-Content between_log.txt -ErrorAction Ignore | Select-Object -Skip $Since) }
# Which of the openings is the one of the connection that waits then: this many come until it.
function Get-Opening([string[]]$Asked) {
  $idle = @($Asked | Where-Object { $_ -match ' idle$' })[0] -replace ' .*'
  $opens = @($Asked[0..[Array]::IndexOf($Asked, "$idle idle")] | Where-Object { $_ -match ' open$' })
  [Array]::LastIndexOf($opens, "$idle open") + 1
}
function Send-Letter([string]$Subject) {
  $script:subject = $Subject; $script:shown = $false
  $letter = [Net.Mail.MailMessage]::new('ron@mail.test', 'dana@mail.test', $Subject, 'נתראה מחר בבוקר')
  $letter.SubjectEncoding = $letter.BodyEncoding = [Text.Encoding]::UTF8
  [Net.Mail.SmtpClient]::new('127.0.0.1', 3025).Send($letter)
}
function Open-Mail([string[]]$Steps = @()) {
  Start-Process $Exe -PassThru -NoNewWindow -RedirectStandardError "$Out/letters.txt" -ArgumentList (@("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot",
    "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window', $app) + $Steps | ForEach-Object { "`"$_`"" })
}
# Where the picture next to the clock is, and pressing its message.
function Test-Told([double]$Seconds) {
  Wait-For { if (Get-Shown) { $script:shown = $true }; $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $w -ne [IntPtr]::Zero -and [W]::Tray($w, 1) -and (Get-Told) } $Seconds
}
function Test-Press([string]$Name) {
  $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
  [void][W]::PostMessage($w, 0x8003, [IntPtr]::Zero, [IntPtr]0x10405)
  Check 'pressing it opens the mail' (Wait-For { Get-Shown } 20)
  Start-Sleep 5; Save (Wait-Quiet $w) $Name; Show $Name
}
function Get-Opened { "$(Get-Content "$Root/data/system/wake.txt" -ErrorAction Ignore | Where-Object { $_ -like "$app *" })" }
$env:ANDROID_RUN_LOG = '1'
# The hour until it looks again goes by at once: the clock of this computer is moved, and set right at the end.
$began = Get-Date; $real = [Diagnostics.Stopwatch]::StartNew()
$clocks = @(Get-Service w32time, vmictimesync -ErrorAction Ignore | Where-Object Status -eq 'Running')
try {
  $allowed = "$Root/data/system/permissions/$app"
  New-Item -ItemType Directory -Force (Split-Path $allowed) | Out-Null
  @(Get-Content $allowed -ErrorAction Ignore | Where-Object { $_ -notlike 'notifications=*' }) + 'notifications=true' | Out-File $allowed -Encoding ascii
  # The server is on this computer, and Windows keeps boxes from it (as in browser.ps1): the app gets leave.  Its box
  # is made at the first opening.
  $p = Open-Mail
  [void](Wait-For { Get-Shown } 60)
  $boxes = @(Get-ItemProperty 'HKCU:\Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppContainer\Mappings\*' -ErrorAction Ignore |
    Where-Object { $_.Moniker -like 'androidEngine.*' -and $_.DisplayName -eq $app } | ForEach-Object Moniker)
  Check 'the app of mail has a box' ($boxes.Count -eq 1) "$($boxes.Count)"
  foreach ($one in $boxes) { CheckNetIsolation.exe LoopbackExempt -a "-n=$one" | Out-Null; if ($LASTEXITCODE) { "CheckNetIsolation: $LASTEXITCODE" } }
  Get-Engines | Stop-Process -Force; [void]$p.WaitForExit(20000)

  $p = Open-Mail 'wait=5000', 'quit'
  [void](Wait-For { Get-Shown } 60)
  Check 'its window is closed' (Wait-For { -not (Get-Shown) } 60)
  $ended = $p.WaitForExit(15000); $stays = Get-Notices
  "it $(if ($ended) { 'ended' } else { 'stays' }); its notifications: $($stays -join '; ')"
  Check 'it stays only if the person can see that it does' ($ended -or $stays.Count -gt 0)

  if ($ended) { 'NOT TESTED  the server tells an app that stays' } else {
    Send-Letter 'מכתב שני'; $sent = [Diagnostics.Stopwatch]::StartNew()
    $told = Test-Told 120
    Check 'the server tells an app that stays, and it the person, without a window' ($told -and -not $shown) "told $told in $([int]$sent.Elapsed.TotalSeconds) s, window $shown; $((Get-Notices) -join '; ')"
    if ($told) { Test-Press 'letter' }
    # Its process ends, as when a phone needs the memory.  The one outside stays until it has asked Windows for a task.
    Get-CimInstance Win32_Process -Filter "ParentProcessId=$($p.Id) AND Name='android-run.exe'" | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
    $ended = $p.WaitForExit(20000)
    Check 'its process has ended' $ended

    # The computer is turned off and on: Windows forgets a key of this person, and starts what begins with the computer.
    $begins = Get-Begins
    $line = if ($begins) { Get-ItemPropertyValue $beginsKey $begins }
    Check 'it begins with the computer, as it waits for mail' ([bool]($line -match '^"(.+\\Android\.exe)" --wake$')) "$line; $(Get-Content "$Root/data/system/boxes/$app/due.txt" -ErrorAction Ignore)"
    if ($line -match '^"(.+)" (--wake)$') {
      Remove-Item "HKCU:\Volatile Environment\$begins" -ErrorAction Ignore
      Remove-Item "$Root/data/system/boxes/$app/notices.json" -ErrorAction Ignore
      $waits = Get-Waits; $since = (Get-Asked 0).Count; $start = $Matches[1], $Matches[2]
      Start-Process $start[0] $start[1]
      Check 'it waits for mail again, without a window' ((Wait-For { @(Get-Notices).Count -gt 0 } 60) -and -not (Get-Shown)) "$((Get-Notices) -join '; ')"
      # Its notification is there before it has told the server that it waits.  K-9 looks for letters first and begins to wait
      # after that, and does not see one that comes in between (ImapFolderPusher.runPushLoop), on a phone as here.
      $watch = [Diagnostics.Stopwatch]::StartNew()
      Check 'and the server knows that it waits' (Wait-For { (Get-Waits) -gt $waits } 60) ('{0:n1} s after that' -f $watch.Elapsed.TotalSeconds)
      $asked = Get-Asked $since
      Send-Letter 'מכתב אחרי הדלקה'
      $told = Test-Told 120
      Check 'and the person is told of a letter' ($told -and -not $shown) "told $told, window $shown; $((Get-Notices) -join '; ')"
      Get-Engines | Stop-Process -Force
      Check 'it ends again' (Wait-For { -not (Get-Engines) } 20)

      # And a letter that comes exactly between the two, as in Google's own emulator (tests/mail_reference.py): the server has it
      # before the app opens the folder to wait there, and after it has looked.
      # Which opening that is can only be known from the start before, and K-9 opens the folder once more or less by what else
      # it has to do then.  A start in which the letter did not come between the two says nothing, so there is another.
      foreach ($try in 1..4) {
        $at = Get-Opening $asked; $between = "מכתב באמצע $try"
        "it opens the folder and waits: $($asked -join ', '); the opening that waits is number $at"
        Remove-Item "HKCU:\Volatile Environment\$begins", "$Root/data/system/boxes/$app/notices.json", between.txt -ErrorAction Ignore
        $since = (Get-Asked 0).Count
        [IO.File]::WriteAllText("$(Get-Location)/between.txt", "$at $between")
        Start-Process $start[0] $start[1]
        [void](Wait-For { (Get-Asked $since) -match ' idle$' } 60)
        $asked = Get-Asked $since; $idle = "$($asked -match ' idle$')" -replace ' .*'
        $came = "$($asked -join ',')," -match "$idle letter,$idle open,.*$idle idle,"
        if ($came -or $try -eq 4) { break }
        Get-Engines | Stop-Process -Force; [void](Wait-For { -not (Get-Engines) } 20)
        $asked = @($asked -ne 'letter')
      }
      Check 'the letter came between the two' $came "$($asked -join ', '), start $try"
      $script:subject = $between; $script:shown = $false
      $told = Test-Told 120
      "the person is told of it before another one comes: $told"
      Send-Letter 'מכתב אחרי האמצע'
      $told = Test-Told 120; $script:subject = $between
      Check 'the person is told of both' ($told -and (Get-Told) -and -not $shown) "$((Get-Notices) -join '; ')"
      Remove-Item between.txt -ErrorAction Ignore
      Get-Engines | Stop-Process -Force
      Check 'it ends once more' (Wait-For { -not (Get-Engines) } 20)
    }
  }

  Check 'Windows has a task for it' ([bool](Get-Task)) "$((Get-Task).Triggers.StartBoundary); $(Get-Content "$Root/data/system/boxes/$app/due.txt" -ErrorAction Ignore)"
  $before = Get-Opened
  Send-Letter 'מכתב שלישי'
  $clocks | Stop-Service -Force -ErrorAction Ignore
  # K-9 does not ask again for a folder that it has seen within the interval, also when the push was what saw it
  # (MessagingController.synchronizeFolderInBackground): then the letter is told of the next time.
  $told = $false; $looks = 0
  foreach ($round in 1..12) {  # (other apps have times too)
    if (-not (Get-Task)) { break }
    $next = (Get-Next).LocalDateTime
    if ($next -gt (Get-Date).AddSeconds(20)) { Set-Date $next.AddSeconds(-10) | Out-Null }
    "round $round`: it is $((Get-Date).ToString('HH:mm:ss')), the task is for $($next.ToString('HH:mm:ss'))"
    $old = "$(Get-Content "$Root/data/system/wake.txt" -Raw -ErrorAction Ignore)"
    [void](Wait-For { if (Get-Shown) { $script:shown = $true }; (Get-Opened) -ne $before -or "$(Get-Content "$Root/data/system/wake.txt" -Raw -ErrorAction Ignore)" -ne $old } 90)
    if ((Get-Opened) -ne $before) {
      $before = Get-Opened; $looks++
      if ($told = Test-Told 60) { break }
      if ($looks -ge 2) { break }
      Check 'after looking its process ends again' (Wait-For { -not (Get-Engines) } 90)
    }
    Start-Sleep 15
  }
  Check 'Windows opens the app of mail when it wants to look' ($looks -gt 0) "$looks times; $(Get-Opened)"
  Check 'the person is told of the letter by an app that was closed, without a window' ($told -and -not $shown) "told $told, window $shown; $((Get-Notices) -join '; ')"
  if ($told) { Test-Press 'letter2' }
} finally {
  if ($failed) {
    Get-Content "$Root/data/system/boxes/$app/due.txt", "$Root/data/system/wake.txt" -ErrorAction Ignore
    Get-Content "$Root/data/system/boxes/$app/jobs.txt" -ErrorAction Ignore | ForEach-Object { $_.Substring(0, [Math]::Min(300, $_.Length)) }
    '==== what the app did'; Get-Content "$Out/letters.txt" -ErrorAction Ignore | Where-Object { $_ -match '^engine: \d|Exception|^\s+at com.fsck' -and $_ -notmatch 'not done' } | Select-Object -Last 60
    '==== what the server did'; Get-Content mail.txt -Tail 60 -ErrorAction Ignore | ForEach-Object { $_.Substring(0, [Math]::Min(200, $_.Length)) }
  }
  Get-Engines | Stop-Process -Force
  Get-Task | Unregister-ScheduledTask -Confirm:$false
  Get-Begins | ForEach-Object { Remove-ItemProperty $beginsKey $_ }
  foreach ($one in $boxes) { CheckNetIsolation.exe LoopbackExempt -d "-n=$one" | Out-Null }
  Set-Date ($began + $real.Elapsed) | Out-Null
  $clocks | Start-Service -ErrorAction Ignore
  if ($made) { Remove-Item $opener -ErrorAction Ignore }
}
"$failed failed"
exit $failed
