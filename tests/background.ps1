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
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', 'engine.Main', '--verbose', '--window') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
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
$app = Start-App '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=background;end', '/data/checks.apk'
$process = $app.Process; $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', $null); $script:w -ne [IntPtr]::Zero } 15)
  Check 'the app opens' (Wait-For { [W]::Title($w) -eq 'Checks' } 25) ([W]::Title($w))
  Start-Sleep -Seconds 3
  $since = [Diagnostics.Stopwatch]::StartNew()
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closing takes the window away' (Wait-For { -not [W]::IsWindowVisible($w) } 3)
  Start-Sleep -Seconds 6
  Check 'and the music goes on' (-not $process.HasExited)
  $again = Start-App 'org.example.checks'
  Check 'opening the app again brings the window back' (Wait-For { [W]::IsWindowVisible($w) } 10)
  Check 'and there is only one app' ($again.Process.WaitForExit(10000) -and -not $process.HasExited)
  Start-Sleep -Seconds 1
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closed once more' (Wait-For { -not [W]::IsWindowVisible($w) } 3)
  $ended = $process.WaitForExit(45000)
  Check 'the app ends when the music has ended' ($ended -and $process.ExitCode -eq 0) ('{0:n1} s, exit code {1}' -f $since.Elapsed.TotalSeconds, $(if ($ended) { $process.ExitCode }))
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  '--- log'
  $app.Said.Result -split "`n" | Where-Object { $_ -match '^\s*\[|engine|Exception|^\s+at ' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 60
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
