# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Messages that sites send to apps (FCM), the whole way: the library of Google in an app, Google's services as microG makes
# them, and servers like Google's on this computer (fake_push.py).  An app that is closed is opened for its message, without
# a window; no message is lost when all of it is ended by force; and to wait for messages costs the computer nothing.
#   push.ps1 <android-run.exe> <Android folder> <folder with com.google.android.gms.apk, com.android.vending.apk and app.example.signin.apk> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'app.example.signin'; $google = 'com.google.android.gms'
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
$work = New-Item -ItemType Directory -Force "$(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP })/push"
$told = "$work/told.txt"; $sends = "$work/sends.txt"; Remove-Item $told, $sends -ErrorAction Ignore
. "$PSScriptRoot/sites.ps1"
. "$PSScriptRoot/stranger.ps1"
New-Sites $work 'android.clients.google.com', 'mtalk.google.com', 'firebaseinstallations.googleapis.com'
$server = Start-Process python -ArgumentList '-u', "`"$PSScriptRoot/fake_push.py`"", "`"$work/site.pem`"", "`"$work/key.pem`"", "`"$sends`"", "`"$told`"" -PassThru -NoNewWindow -RedirectStandardError "$work/server.txt"

$heard = "$Root/data/user/0/$app/files/messages.txt"; $kept = "$Root/data/system/boxes/$google/messages"; $settings = "$Root/data/system/settings.txt"
function Send([string]$Line) { Add-Content $sends $Line }
function Get-Heard { @(Get-Content $heard -ErrorAction Ignore) }
function Wait-For([scriptblock]$What, [int]$Seconds) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while (-not (& $What)) { if ($timer.Elapsed.TotalSeconds -gt $Seconds) { return $false }; Start-Sleep -Milliseconds 100 }
  $script:took = '{0:n1} s' -f $timer.Elapsed.TotalSeconds; $true
}
# The processes of an app, in its box and outside.  (Its name is the last word, in quotes if another app opened it.)
function Get-Running([string]$Name) { @(Get-CimInstance Win32_Process -Filter "Name='android-run.exe'" | Where-Object { $_.CommandLine -match "[\s`"]$([regex]::Escape($Name))`"?\s*$" }) }
function Get-Seen { [bool]@(Get-Windows).Count }
function Show-App { Start-App '--window', "--intent=intent:#Intent;component=$app/org.example.signin.PushActivity;end", $app }
function Close-App($Process) {
  $w = [W]::Started('AndroidEngineWindow', $Process.Id); [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  if (-not $Process.WaitForExit(60000)) { Check 'the app ends when it is closed' $false; $Process.Kill($true) }
}

$stranger = Start-Stranger $work
try {
  Wait-Sites
  New-Item -ItemType Directory -Force "$Root/data/push" | Out-Null
  foreach ($one in $google, 'com.android.vending', $app) {
    Copy-Item "$Apks/$one.apk" "$Root/data/push/"
    Check "$one is installed" ((Install "/data/push/$one.apk") -eq 0)
  }
  # (Their boxes have to be there before Windows lets them reach this computer.)
  foreach ($one in $google, $app) { $p = Start-App '--window', $one; [void](Wait-Window 'AndroidEngineWindow' 60); Start-Sleep 2; Close-All }
  Set-Free; $at = Get-Told

  $p = Show-App
  Check 'the app has an address for messages' ((Wait-Told "^register $app " 0 120) -ne '')
  Check 'and the phone is connected' ((Wait-Told '^login' 0 60) -ne '') "$((@(Get-Content $told) -match '^login')[-1])"
  Send "1 $app 3600 -"
  Check 'an open app gets a message' (Wait-For { (Get-Heard) -contains 'message 1' } 60) $took
  Check 'the test sees its process' ((Get-Running $app).Count -gt 0)
  Close-App $p; $first = $log.Result
  Check 'the app is closed' (Wait-For { -not (Get-Running $app) } 30)
  Check "Google's services stay" ((Get-Running $google).Count -gt 0) "$((Get-Running $google).Count) processes"
  Check 'without a window' (-not (Get-Seen))
  Check 'and begin with the computer' ("$(Get-Content "$Root/data/system/boxes/$google/due.txt" -ErrorAction Ignore)" -match 'boots 1' -or (Wait-For { "$(Get-Content "$Root/data/system/boxes/$google/due.txt" -ErrorAction Ignore)" -match 'boots 1' } 90))

  Send "2 $app 3600 -"
  Check 'a closed app is opened for its message' (Wait-For { (Get-Heard) -contains 'message 2' } 60) $took
  Check 'the test sees that it was opened' ((Get-Running $app).Count -gt 0)
  Check 'without a window' (-not (Get-Seen))
  Check 'and ends again' (Wait-For { -not (Get-Running $app) } 90) $took
  Check 'nothing is left on the disk' (Wait-For { -not (Get-ChildItem $kept -ErrorAction Ignore) } 10)

  # The person wants it to do nothing while it is closed.
  $before = if (Test-Path $settings) { [IO.File]::ReadAllText($settings) } else { '' }
  [IO.File]::WriteAllText($settings, $before.TrimEnd("`n") + "`nglobal`tengine_asleep_apps`t$app`n")
  Send "3 $app 3600 -"; Send "4 $app 3600 news"; Send "5 $app 3600 news"; Send "6 $app 1 -"
  Check 'messages for an app that sleeps have come' ((Wait-Told '^sent 6' 0 30) -ne '')
  # What it costs to wait, meanwhile.
  $ids = @((Get-Running $google).ProcessId); if (-not $ids) { throw "Google's services do not run" }; Start-Sleep 5
  $sum = { $all = 0.0; foreach ($one in Get-Process -Id $ids -ErrorAction Ignore) { $all += $one.TotalProcessorTime.TotalMilliseconds }; $all }
  $a = & $sum; Start-Sleep 60; $b = & $sum
  $memory = Get-Process -Id $ids -ErrorAction Ignore | Measure-Object PrivateMemorySize64, WorkingSet64 -Sum | ForEach-Object { $_.Sum / 1MB }
  Check 'to wait costs less than a hundredth of a processor' ((Get-Running $google).Count -gt 0 -and $b - $a -lt 600) ('{0:n0} ms in a minute, {1:n0} MB asked of Windows, {2:n0} MB in use' -f ($b - $a), $memory[0], $memory[1])
  Check 'the app sleeps' (-not (Get-Running $app) -and -not ((Get-Heard) -match 'message [3-6]'))
  Check 'they are on the disk, and a newer one has taken the place of an older' (@(Get-ChildItem $kept -ErrorAction Ignore).Count -eq 3) "$(@(Get-ChildItem $kept -ErrorAction Ignore).Count) files"

  # All of it ends as when the power goes off.
  Get-Engines | Stop-Process -Force; Start-Sleep 1
  [IO.File]::WriteAllText($settings, $before)
  $restart = Get-Told
  $p = Show-App
  Check 'after that no message is lost' (Wait-For { (Get-Heard) -contains 'message 3' -and (Get-Heard) -contains 'message 5' } 120) $took
  Start-Sleep 3
  Check 'each came once, in order, and none that was too old' ((Get-Heard) -join ', ' -eq 'message 1, message 2, message 3, message 5') ((Get-Heard) -join ', ')
  # Local replay can finish before the new connection exists. A fresh message proves
  # the server processed the old queue and can still reach the app after restart.
  $login = Wait-Told '^login had ' $restart 90
  Check 'the phone reconnects after restart' ($login -ne '') $login
  Send "7 $app 3600 -"
  Check 'a new message arrives after restart' (Wait-For { (Get-Heard) -contains 'message 7' } 60) $took
  $sent = @(Get-Content $told) -match '^sent [0-9]+
  Close-App $p
} finally {
  Get-Engines | Stop-Process -Force
  Stop-Stranger $stranger
  if ($failed) {
    '==== what the servers heard'; Get-Content $told -Tail 60 -ErrorAction Ignore; '==== the server'; Get-Content "$work/server.txt" -Tail 20 -ErrorAction Ignore
    '==== the app'; $first -split "`n" | Select-String 'push|Firebase|FirebaseM|engine: |Exception|Rpc' | Select-Object -Last 60
    if ($env:ANDROID_RUN_NOTES) { foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES) { "==== note $($n.Name)"; Get-Content $n | Select-String 'engine: |Gcm|Checkin|Push|Exception|phone:' | Select-Object -Last 60 } }
  }
  Stop-Process -Id $server.Id -ErrorAction Ignore; [void]$server.WaitForExit(5000)
}
if ($failed) { "$failed failed"; exit 1 }
exit 0

  Check 'the server had no need to send them again' (($sent -join ', ') -eq 'sent 1, sent 2, sent 3, sent 4, sent 5, sent 6, sent 7') ($sent -join ', ')
  Check 'only the new message followed the saved ones' ((Get-Heard) -join ', ' -eq 'message 1, message 2, message 3, message 5, message 7') ((Get-Heard) -join ', ')
  Close-App $p
} finally {
  Get-Engines | Stop-Process -Force
  Stop-Stranger $stranger
  if ($failed) {
    '==== what the servers heard'; Get-Content $told -Tail 60 -ErrorAction Ignore; '==== the server'; Get-Content "$work/server.txt" -Tail 20 -ErrorAction Ignore
    '==== the app'; $first -split "`n" | Select-String 'push|Firebase|FirebaseM|engine: |Exception|Rpc' | Select-Object -Last 60
    if ($env:ANDROID_RUN_NOTES) { foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES) { "==== note $($n.Name)"; Get-Content $n | Select-String 'engine: |Gcm|Checkin|Push|Exception|phone:' | Select-Object -Last 60 } }
  }
  Stop-Process -Id $server.Id -ErrorAction Ignore; [void]$server.WaitForExit(5000)
}
if ($failed) { "$failed failed"; exit 1 }
exit 0
