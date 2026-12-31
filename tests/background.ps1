# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An app that plays music goes on when its window is closed, comes back when it
# is opened again, and ends when there is nothing more to do.
#   background.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
function Start-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Said = $p.StandardError.ReadToEndAsync() }
}
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 50 }
  $false
}
New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
'notifications=true' | Out-File "$Root/data/system/permissions/org.example.checks" -Encoding ascii
$app = Start-App '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=background;end', '/data/checks.apk'
$process = $app.Process; $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  Check 'the app opens' (Wait-For { [W]::Title($w) -eq 'Checks' } 25) ([W]::Title($w))
  Check 'its notification is next to the clock' (Wait-For { $script:at = [W]::Tray($w, 1); $script:at } 10) $at
  Start-Sleep -Seconds 3
  $since = [Diagnostics.Stopwatch]::StartNew()
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closing takes the window away' (Wait-For { -not [W]::IsWindowVisible($w) } 3)
  Start-Sleep -Seconds 6
  Check 'and the music goes on' (-not $process.HasExited)
  Check 'and its notification stays' ([bool][W]::Tray($w, 1)) ([W]::Tray($w, 1))
  # (What Windows sends to the window when a person presses the picture next to the clock: NIN_SELECT.)
  [void][W]::PostMessage($w, 0x8003, [IntPtr]::Zero, [IntPtr]0x10400)
  Check 'pressing it brings the window back' (Wait-For { [W]::IsWindowVisible($w) } 5)
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'and it can be closed again' (Wait-For { -not [W]::IsWindowVisible($w) } 3)
  Start-Sleep -Milliseconds 500
  Check 'opening an auto-cancel foreground notification keeps it in the tray' ([bool][W]::Tray($w, 1)) ([W]::Tray($w, 1))
  $again = Start-App 'org.example.checks'
  Check 'opening the app again brings the window back' (Wait-For { [W]::IsWindowVisible($w) } 10)
  Check 'and there is only one app' ($again.Process.WaitForExit(10000) -and -not $process.HasExited)
  Start-Sleep -Seconds 1
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closed once more' (Wait-For { -not [W]::IsWindowVisible($w) } 3)
  $ended = $process.WaitForExit(45000)
  Check 'the app ends when the music has ended' ($ended -and $process.ExitCode -eq 0) ('{0:n1} s, exit code {1}' -f $since.Elapsed.TotalSeconds, $(if ($ended) { $process.ExitCode }))
  Check 'and nothing of it stays next to the clock' (-not [W]::Tray($w, 1))
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  '--- log'
  $app.Said.Result -split "`n" | Where-Object { $_ -match '^\s*\[|engine|Exception|^\s+at ' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 60
}

# What an app writes after its window went is there, and who opens it again in that time finds the same window.
$late = "$Root/data/user/0/org.example.checks/files/late.txt"; Remove-Item $late -ErrorAction Ignore
$app = Start-App '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=saves%20late;end', 'org.example.checks'
$process = $app.Process; $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  [void](Wait-For { [W]::Title($w) -eq 'Checks' } 25); Start-Sleep -Seconds 2
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'an app that saves late: the window goes at once' (Wait-For { -not [W]::IsWindowVisible($w) } 1)
  $again = Start-App 'org.example.checks'
  Check 'opened again in that time, the same window comes' ((Wait-For { [W]::IsWindowVisible($w) } 10) -and $again.Process.WaitForExit(10000) -and -not $process.HasExited)
  Start-Sleep -Seconds 12
  Check 'and it stays' (-not $process.HasExited -and [W]::IsWindowVisible($w))
  $first = @(Get-Content $late -ErrorAction Ignore).Count
  $since = [Diagnostics.Stopwatch]::StartNew()
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $ended = $process.WaitForExit(15000)
  Check 'closed, it ends by itself' ($ended -and $process.ExitCode -eq 0) ('{0:n1} s' -f $since.Elapsed.TotalSeconds)
  Check 'and all is saved' ($first -eq 1 -and @(Get-Content $late -ErrorAction Ignore).Count -eq 2) "$first, $(@(Get-Content $late -ErrorAction Ignore).Count)"
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $app.Said.Result -split "`n" | Where-Object { $_ -match 'engine|Exception|close|rest' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 30
}
# One whose onStop() itself takes longer than the shortest rest, and which begins to save only at its end.
$before = @(Get-Content $late -ErrorAction Ignore).Count
$app = Start-App '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=stops%20slowly;end', 'org.example.checks'
$process = $app.Process; $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  [void](Wait-For { [W]::Title($w) -eq 'Checks' } 25); Start-Sleep -Seconds 2
  $since = [Diagnostics.Stopwatch]::StartNew()
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $ended = $process.WaitForExit(20000)
  $after = @(Get-Content $late -ErrorAction Ignore).Count
  Check 'an app that stops slowly and saves then: all is saved' ($ended -and $process.ExitCode -eq 0 -and $after -eq $before + 1) ('{0:n1} s, {1} then {2}' -f $since.Elapsed.TotalSeconds, $before, $after)
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $app.Said.Result -split "`n" | Where-Object { $_ -match 'engine|Exception|close|rest' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 30
}
# One that works when it is closed is not one that hangs: it may finish, and what it saves is there.  One that hangs is ended.
foreach ($one in @{ only = 'works long'; least = 14; most = 40; code = 0; saved = 1 }, @{ only = 'is busy'; least = 6; most = 30; code = 0; saved = 1 },
                 @{ only = 'hangs'; least = 9; most = 20; code = 1; saved = 0 }) {
  $before = @(Get-Content $late -ErrorAction Ignore).Count; $busy = "$Root/data/user/0/org.example.checks/files/busy.txt"; Remove-Item $busy -ErrorAction Ignore
  $app = Start-App "--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=$($one.only -replace ' ', '%20');end", 'org.example.checks'
  $process = $app.Process; $script:w = [IntPtr]::Zero
  try {
    [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
    [void](Wait-For { [W]::Title($w) -eq 'Checks' } 25)
    if ($one.only -eq 'is busy') { [void](Wait-For { Test-Path $busy } 15) } else { Start-Sleep -Seconds 2 }
    $since = [Diagnostics.Stopwatch]::StartNew()
    [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
    $gone = Wait-For { -not [W]::IsWindowVisible($w) } 6
    $ended = $process.WaitForExit(80000); $took = $since.Elapsed.TotalSeconds; $after = @(Get-Content $late -ErrorAction Ignore).Count
    Check "an app that $($one.only) when it is closed" ($gone -and $ended -and $process.ExitCode -eq $one.code -and $took -ge $one.least -and $took -le $one.most -and $after -eq $before + $one.saved) `
      ('window gone {0}, {1:n1} s, exit code {2}, saved {3} then {4}' -f $gone, $took, $(if ($ended) { $process.ExitCode }), $before, $after)
  } finally {
    if (-not $process.HasExited) { $process.Kill() }
    $app.Said.Result -split "`n" | Where-Object { $_ -match 'engine|Exception|close|rest' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 12
  }
}
# One that ends its last screen by itself is closed like the others, and not after ten seconds and by force.
$app = Start-App '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=finishes;end', 'org.example.checks'
$process = $app.Process; $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  [void](Wait-For { [W]::Title($w) -eq 'Checks' } 25)
  $gone = Wait-For { -not [W]::IsWindowVisible($w) } 15
  $since = [Diagnostics.Stopwatch]::StartNew()
  $ended = $process.WaitForExit(20000)
  Check 'an app that finishes by itself ends in order' ($gone -and $ended -and $process.ExitCode -eq 0 -and $since.Elapsed.TotalSeconds -lt 9) ('{0:n1} s after its window, exit code {1}' -f $since.Elapsed.TotalSeconds, $(if ($ended) { $process.ExitCode }))
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $app.Said.Result -split "`n" | Where-Object { $_ -match 'engine|Exception|close|rest' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 30
}
# One that calls itself every few seconds, and tells the person nothing of it, does not go on for ever.
$app = Start-App '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=again;end', 'org.example.checks'
$process = $app.Process; $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  [void](Wait-For { [W]::Title($w) -eq 'Checks' } 25); Start-Sleep -Seconds 2
  $since = [Diagnostics.Stopwatch]::StartNew()
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $ended = $process.WaitForExit(120000); $took = $since.Elapsed.TotalSeconds
  Check 'an app that calls itself again and again ends too' ($ended -and $process.ExitCode -eq 0 -and $took -gt 60) ('{0:n1} s after its window, exit code {1}' -f $took, $(if ($ended) { $process.ExitCode }))
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $app.Said.Result -split "`n" | Where-Object { $_ -match 'engine|Exception|close|rest' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 20
  Remove-Item "$Root/data/system/boxes/org.example.checks/alarms.txt", "$Root/data/system/boxes/org.example.checks/due.txt" -ErrorAction Ignore
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
