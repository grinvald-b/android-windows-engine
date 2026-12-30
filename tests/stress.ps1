# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What goes on for long: many starts, many apps at once, sizes that change all
# the time, and processes that end in the middle of their work.
#   stress.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
function Start-App([string[]]$Words, [switch]$Hear) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $info.Environment['ANDROID_RUN_STUCK'] = '40'  # (tells every 40 s where the threads are)
  if ($Hear) { $info.RedirectStandardOutput = $true; $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false) }
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Heard = $(if ($Hear) { $p.StandardOutput.ReadToEndAsync() }); Said = $p.StandardError.ReadToEndAsync(); Watch = [Diagnostics.Stopwatch]::StartNew(); Window = [IntPtr]::Zero; Words = "$Words" }
}
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 50 }
  $false
}
function Wait-Shown($App, [double]$Seconds = 40) {
  Wait-For { $App.Window = [W]::Started('AndroidEngineWindow', $App.Process.Id); $App.Process.HasExited -or ($App.Window -ne [IntPtr]::Zero -and [W]::Title($App.Window) -ne '') } $Seconds
}
function Close-App($App, [double]$Seconds = 20) {
  [void][W]::PostMessage($App.Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $ended = $App.Process.WaitForExit([int]($Seconds * 1000))
  if (-not $ended) { $App.Process.Kill() }
  $ended -and $App.Process.ExitCode -eq 0
}
function Show-Log($App) {
  $stuck = -not $App.Process.HasExited
  if ($stuck) { $App.Process.Kill(); $App.Process.WaitForExit() }  # (its log ends with it)
  "--- log of $($App.Words)$(if ($stuck) { ', which did not end' })"; $App.Said.Result -split "`n" | Where-Object { $_ -match '^\s*\[|engine|Exception|^\s+at |^F/' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last $(if ($stuck) { 500 } else { 40 })
}

'==== many starts'
$times = @(); $bad = 0
foreach ($i in 1..15) {
  $app = Start-App '/data/hello.apk'
  if (-not (Wait-Shown $app)) { $bad++ }
  $times += $app.Watch.Elapsed.TotalSeconds
  if (-not (Close-App $app)) { $bad++; Show-Log $app }
}
Check '15 starts and ends' ($bad -eq 0) ('{0:n1} to {1:n1} s' -f ($times | Measure-Object -Minimum).Minimum, ($times | Measure-Object -Maximum).Maximum)

'==== the power goes off'
$bad = 0
foreach ($wait in 300, 900, 1500, 2200, 3000, 4500) {
  $app = Start-App 'engine.home'
  Start-Sleep -Milliseconds $wait; if (-not $app.Process.HasExited) { $app.Process.Kill(); $app.Process.WaitForExit() }
}
$app = Start-App 'engine.home'
Check 'after that the home screen opens' ((Wait-Shown $app) -and -not $app.Process.HasExited)
Start-Sleep -Seconds 3
Check 'and closes' (Close-App $app); if ($app.Process.ExitCode) { Show-Log $app }

'==== many at once'
$apps = @((Start-App 'engine.home'), (Start-App 'engine.browser'), (Start-App 'engine.devices'), (Start-App '/data/hello.apk'),
  (Start-App @('--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=files,database,threads;end', '/data/checks.apk')))
$shown = 0; foreach ($app in $apps) { if ((Wait-Shown $app 90) -and -not $app.Process.HasExited) { $shown++ } else { Show-Log $app } }
Check 'five apps are open' ($shown -eq 5) $shown
Start-Sleep -Seconds 6
$work = [W]::Work(); $inside = 0; $memory = 0; $aside = 0
foreach ($app in $apps) {
  $r = [W]::Seen($app.Window); if ($r.L -ge $work.L -and $r.T -ge $work.T -and $r.R -le $work.R -and $r.B -le $work.B) { $inside++ }
  foreach ($one in @($app.Process.Id, [W]::Owner($app.Window)) | Sort-Object -Unique) {  # (and the process outside of a box)
    $p = Get-Process -Id $one -ErrorAction Ignore; $memory += $p.WorkingSet64; $aside += $p.PrivateMemorySize64
  }
}
Check 'all of them on the screen' ($inside -eq 5) $inside
Check 'their memory' ($memory -lt 4GB) "$([int]($memory / 1MB)) MB together, $([int]($aside / 1MB)) MB set aside"
$closed = 0; foreach ($app in $apps) { if (Close-App $app 30) { $closed++ } else { Show-Log $app } }
Check 'all of them close' ($closed -eq 5) $closed

'==== threads that draw, and others that end'
$app = Start-App @('--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=drawing%20threads;end', '/data/checks.apk', 'wait=45000', 'quit') -Hear
$ended = $app.Process.WaitForExit(120000); if (-not $ended) { $app.Process.Kill(); $app.Process.WaitForExit() }
$told = @($app.Heard.Result -split "`n" -match '(PASS|FAIL) drawing threads')[0]
Check 'none of them waits for another one' ($ended -and "$told" -match 'PASS') "$told"; if (-not $ended -or "$told" -notmatch 'PASS') { Show-Log $app }

'==== nobody looks at it'
$app = Start-App 'engine.browser'; [void](Wait-Shown $app); Start-Sleep -Seconds 6
$inside = Get-Process -Id ([W]::Owner($app.Window))  # (the app itself is in a box, and that is another process)
$before = [int]($inside.WorkingSet64 / 1MB)
[void][W]::ShowWindow($app.Window, 6); Start-Sleep -Seconds 40
$inside.Refresh(); $small = [int]($inside.WorkingSet64 / 1MB); $used = $inside.TotalProcessorTime
Start-Sleep -Seconds 5; $inside.Refresh(); $work = ($inside.TotalProcessorTime - $used).TotalSeconds
Check 'a minimized app gives memory back' ($small -lt $before) "$before MB, then $small MB"
Check 'and does not work' ($work -lt 0.3) ('{0:n2} s in 5 s' -f $work)
[void][W]::ShowWindow($app.Window, 9); Start-Sleep -Seconds 1
Check 'and is back at once' ((Wait-Quiet $app.Window).Width -gt 300 -and -not $app.Process.HasExited)
Check 'and closes' (Close-App $app)

'==== sizes'
$app = Start-App 'engine.home'; [void](Wait-Shown $app); Start-Sleep -Seconds 3
$app.Process.Refresh(); $before = $app.Process.PrivateMemorySize64
$random = [Random]::new(7)
foreach ($i in 1..120) {
  [void][W]::SetWindowPos($app.Window, [IntPtr]::Zero, 40 + $random.Next(200), 20 + $random.Next(100), 320 + $random.Next(900), 400 + $random.Next(500), 0x14)
  if ($i % 20 -eq 0) { [void][W]::ShowWindow($app.Window, 6); Start-Sleep -Milliseconds 150; [void][W]::ShowWindow($app.Window, 9) }
  Start-Sleep -Milliseconds 60
}
[void][W]::SetWindowPos($app.Window, [IntPtr]::Zero, 100, 40, 420, 700, 0x14)
$picture = Wait-Quiet $app.Window; $app.Process.Refresh()
Check 'after 120 sizes it runs' (-not $app.Process.HasExited)
$c = [W]::Client($app.Window); Check 'and has the last one' ($picture.Width -eq $c.R - $c.L -and $picture.Height -eq $c.B - $c.T) "$($picture.Width)x$($picture.Height)"
$grown = ($app.Process.PrivateMemorySize64 - $before) / 1MB
Check 'without much more memory' ($grown -lt 400) ('{0:n0} MB more' -f $grown)
$ended = Close-App $app; Check 'and closes' $ended; if (-not $ended) { Show-Log $app }
"$failed failed"
if ($failed) { exit 1 }
exit 0
