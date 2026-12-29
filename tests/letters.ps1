# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A letter comes while the app of mail is closed: when the app wants to look again, Windows opens it
# without a window, and the person is told.  After use.ps1, with the account and the server of it.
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
  $ended = $p.WaitForExit(90000)
  Check 'the app of mail is closed' $ended
  Check 'Windows has a task for it' ([bool](Get-Task)) "$((Get-Task).Triggers.StartBoundary); $(Get-Content "$Root/data/system/boxes/$app/due.txt" -ErrorAction Ignore)"

  $letter = [Net.Mail.MailMessage]::new('ron@mail.test', 'dana@mail.test', 'מכתב שני', 'נתראה מחר בבוקר')
  $letter.SubjectEncoding = $letter.BodyEncoding = [Text.Encoding]::UTF8
  [Net.Mail.SmtpClient]::new('127.0.0.1', 3025).Send($letter)
  $clocks | Stop-Service -Force -ErrorAction Ignore
  $before = Get-Opened; $script:shown = $false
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
  $told = Wait-For { if (Get-Shown) { $script:shown = $true }; $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $w -ne [IntPtr]::Zero -and [W]::Tray($w, 1) } 90
  Check 'the person is told of the letter, without a window' ($told -and -not $shown) "told $told, window $shown"
  if ($told) {
    $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
    [void][W]::PostMessage($w, 0x8003, [IntPtr]::Zero, [IntPtr]0x10400)
    Check 'pressing it opens the mail' (Wait-For { Get-Shown } 20)
    Start-Sleep 5; Save (Wait-Quiet $w) 'letter'; Show 'letter'
  }
} finally {
  if ($failed) {
    Get-Content "$Root/data/system/boxes/$app/due.txt", "$Root/data/system/wake.txt" -ErrorAction Ignore
    Get-Content "$Root/data/system/boxes/$app/jobs.txt" -ErrorAction Ignore | ForEach-Object { $_.Substring(0, [Math]::Min(300, $_.Length)) }
    Get-Content "$Out/letters.txt" -Tail 30 -ErrorAction Ignore
  }
  Get-Process android-run -ErrorAction Ignore | Stop-Process -Force
  Get-Task | Unregister-ScheduledTask -Confirm:$false
  Set-Date ($began + $real.Elapsed) | Out-Null
  $clocks | Start-Service -ErrorAction Ignore
  if ($made) { Remove-Item $opener -ErrorAction Ignore }
}
"$failed failed"
exit $failed
