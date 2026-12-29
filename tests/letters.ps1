# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A letter comes while the window of the app of mail is closed, and the person is told, without a window.
# As on a phone there are two ways: the app stays, with a notification that says so, and the server tells it; or it
# ends, and Windows opens it when it wants to look again.  After use.ps1, with the account and the server of it.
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
function Get-Task { Get-ScheduledTask 'Android Engine *' -ErrorAction Ignore }
# What the notifications of the app say now.
function Get-Notices {
  $file = "$Root/data/system/boxes/$app/notices.json"
  if (-not (Test-Path $file)) { return @() }
  try { @([IO.File]::ReadAllText($file, [Text.Encoding]::UTF8) | ConvertFrom-Json | ForEach-Object { $_ } | ForEach-Object { "$($_.title) - $($_.text)" }) } catch { @() }  # (it is written at this moment)
}
function Get-Told { [bool](Get-Notices | Where-Object { $_ -match 'מכתב שני' }) }
function Get-Opened { "$(Get-Content "$Root/data/system/wake.txt" -ErrorAction Ignore | Where-Object { $_ -like "$app *" })" }
$env:ANDROID_RUN_LOG = '1'
# The hour until it looks again goes by at once: the clock of this computer is moved, and set right at the end.
$began = Get-Date; $real = [Diagnostics.Stopwatch]::StartNew()
$clocks = @(Get-Service w32time, vmictimesync -ErrorAction Ignore | Where-Object Status -eq 'Running')
try {
  $allowed = "$Root/data/system/permissions/$app"
  New-Item -ItemType Directory -Force (Split-Path $allowed) | Out-Null
  @(Get-Content $allowed -ErrorAction Ignore | Where-Object { $_ -notlike 'notifications=*' }) + 'notifications=true' | Out-File $allowed -Encoding ascii
  $p = Start-Process $Exe -PassThru -NoNewWindow -RedirectStandardError "$Out/letters.txt" -ArgumentList (@("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot",
    "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', 'engine.Main', '--verbose', '--window', $app, 'wait=5000', 'quit') | ForEach-Object { "`"$_`"" })
  [void](Wait-For { Get-Shown } 60)
  Check 'its window is closed' (Wait-For { -not (Get-Shown) } 60)
  $ended = $p.WaitForExit(15000); $stays = Get-Notices
  "it $(if ($ended) { 'ended' } else { 'stays' }); its notifications: $($stays -join '; ')"
  Check 'it stays only if the person can see that it does' ($ended -or $stays.Count -gt 0)
  if ($ended) { Check 'Windows has a task for it' ([bool](Get-Task)) "$((Get-Task).Triggers.StartBoundary); $(Get-Content "$Root/data/system/boxes/$app/due.txt" -ErrorAction Ignore)" }

  $letter = [Net.Mail.MailMessage]::new('ron@mail.test', 'dana@mail.test', 'מכתב שני', 'נתראה מחר בבוקר')
  $letter.SubjectEncoding = $letter.BodyEncoding = [Text.Encoding]::UTF8
  [Net.Mail.SmtpClient]::new('127.0.0.1', 3025).Send($letter)
  $before = Get-Opened; $script:shown = $false; $sent = [Diagnostics.Stopwatch]::StartNew()
  if (-not $ended) {
    [void](Wait-For { if (Get-Shown) { $script:shown = $true }; Get-Told } 120)
    "the server told it, or not, in $([int]$sent.Elapsed.TotalSeconds) s"
  } else {
  $clocks | Stop-Service -Force -ErrorAction Ignore
  foreach ($round in 1..8) {  # (other apps have times too)
    if (-not (Get-Task)) { break }
    $next = ([datetimeoffset](Get-Task).Triggers.StartBoundary).LocalDateTime
    if ($next -gt (Get-Date).AddSeconds(20)) { Set-Date $next.AddSeconds(-10) | Out-Null }
    "round $round`: it is $((Get-Date).ToString('HH:mm:ss')), the task is for $($next.ToString('HH:mm:ss'))"
    $old = "$(Get-Content "$Root/data/system/wake.txt" -Raw -ErrorAction Ignore)"
    [void](Wait-For { if (Get-Shown) { $script:shown = $true }; (Get-Opened) -ne $before -or "$(Get-Content "$Root/data/system/wake.txt" -Raw -ErrorAction Ignore)" -ne $old } 90)
    if ((Get-Opened) -ne $before) { break }
    Start-Sleep 15
  }
  Check 'Windows opens the app of mail when it wants to look' ((Get-Opened) -ne $before) (Get-Opened)
  }
  $told = Wait-For { if (Get-Shown) { $script:shown = $true }; $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $w -ne [IntPtr]::Zero -and [W]::Tray($w, 1) -and (Get-Told) } 90
  Check 'the person is told of the letter, without a window' ($told -and -not $shown) "told $told, window $shown; $((Get-Notices) -join '; ')"
  if ($told) {
    $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
    [void][W]::PostMessage($w, 0x8003, [IntPtr]::Zero, [IntPtr]0x10405)
    Check 'pressing it opens the mail' (Wait-For { Get-Shown } 20)
    Start-Sleep 5; Save (Wait-Quiet $w) 'letter'; Show 'letter'
  }
} finally {
  if ($failed) {
    Get-Content "$Root/data/system/boxes/$app/due.txt", "$Root/data/system/wake.txt" -ErrorAction Ignore
    Get-Content "$Root/data/system/boxes/$app/jobs.txt" -ErrorAction Ignore | ForEach-Object { $_.Substring(0, [Math]::Min(300, $_.Length)) }
    '==== what the app did'; Get-Content "$Out/letters.txt" -ErrorAction Ignore | Where-Object { $_ -match '^engine: \d|Exception|^\s+at com.fsck' -and $_ -notmatch 'not done' } | Select-Object -Last 60
    '==== what the server did'; Get-Content mail.txt -Tail 60 -ErrorAction Ignore | ForEach-Object { $_.Substring(0, [Math]::Min(200, $_.Length)) }
  }
  Get-Process android-run -ErrorAction Ignore | Stop-Process -Force
  Get-Task | Unregister-ScheduledTask -Confirm:$false
  Set-Date ($began + $real.Elapsed) | Out-Null
  $clocks | Start-Service -ErrorAction Ignore
  if ($made) { Remove-Item $opener -ErrorAction Ignore }
}
"$failed failed"
exit $failed
