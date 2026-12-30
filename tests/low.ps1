# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# When the computer has hardly any memory left, an app hears of it as on a phone (onLowMemory), and goes on.
#   low.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
. "$PSScriptRoot/hog.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 50 }
  $false
}
$told = "$Root/data/user/0/org.example.checks/files/low.txt"; Remove-Item $told -ErrorAction Ignore
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map',
  'engine.Main', '--verbose', '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=low;end', '/data/checks.apk') | ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false); $info.Environment['ANDROID_RUN_LOG'] = '1'
$process = [Diagnostics.Process]::Start($info); $said = $process.StandardError.ReadToEndAsync(); $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  Check 'the app opens' (Wait-For { [W]::Title($w) -eq 'Checks' } 25) ([W]::Title($w))
  Start-Sleep -Seconds 7
  Check 'nothing is said while there is memory' (-not (Test-Path $told)) ([Hog]::Left())
  try {
    $taken = [Hog]::Take([Hog]::All() / 25)
    Check 'hardly any memory is left' $taken ([Hog]::Left())
    $since = [Diagnostics.Stopwatch]::StartNew()
    Check 'the app hears of it' (Wait-For { Test-Path $told } 15) ('after {0:n1} s' -f $since.Elapsed.TotalSeconds)
  } finally { [Hog]::Give() }
  Start-Sleep -Seconds 7
  Check 'and it goes on' (-not $process.HasExited -and [W]::Title($w) -eq 'Checks') ([Hog]::Left())
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'it ends when it is closed' ($process.WaitForExit(30000) -and $process.ExitCode -eq 0) $(if ($process.HasExited) { "exit code $($process.ExitCode)" })
} finally {
  [Hog]::Give()
  if (-not $process.HasExited) { $process.Kill() }
  $lines = $said.Result -split "`n"
  $lines | Where-Object { $_ -match 'engine|Exception' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 15
}
Check 'the engine says when there is memory again' ([bool]($lines -match 'the computer has memory again'))
"$failed failed"
if ($failed) { exit 1 }
exit 0
