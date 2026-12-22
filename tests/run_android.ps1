# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs programs.txt with android-run.exe and compares with the output on Linux.
param([string]$Exe, [string]$Root, [string]$Expected, [int]$Limit = 90)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $Expected = Resolve-Path $Expected
$boot = (Get-Content "$Expected/boot_class_path.txt" -Raw).Trim()
$failed = 0

function Start-Android([string[]]$Words, [hashtable]$Environment = @{}) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  $info.ArgumentList.Add($Root)
  $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardInput = $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $Environment.GetEnumerator() | ForEach-Object { $info.Environment[$_.Key] = $_.Value }
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $process = [Diagnostics.Process]::Start($info)
  $process.StandardInput.Close()
  $stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
  $ended = $process.WaitForExit($Limit * 1000)
  if (-not $ended) { $process.Kill() }
  [pscustomobject]@{ Out = $stdout.Result; Err = $stderr.Result; Ended = $ended
                     Code = $process.ExitCode; Seconds = $watch.Elapsed.TotalSeconds }
}

foreach ($line in Get-Content "$Expected/programs.txt" -Encoding utf8) {
  $name, $command = $line -split "`t"
  $words = $command -split ' ' | ForEach-Object {
    if ($_ -eq '@boot') { "-Xbootclasspath:$boot"; "-Xbootclasspath-locations:$boot" } else { $_ }
  }
  $r = Start-Android $words
  $want = [IO.File]::ReadAllText("$Expected/$name.txt")
  if ($r.Ended -and $r.Code -eq 0 -and $r.Out -ceq $want) {
    '{0,-8} PASS  {1:n1} s' -f $name, $r.Seconds
    continue
  }
  $failed++
  '{0,-8} FAIL  {1:n1} s, exit code {2}, ended {3}' -f $name, $r.Seconds, $r.Code, $r.Ended
  '--- output'; $r.Out.Substring(0, [Math]::Min(1500, $r.Out.Length))
  '--- errors'; $r.Err.Substring(0, [Math]::Min(6000, $r.Err.Length))
  $r = Start-Android $words @{ ANDROID_RUN_VERBOSE = '2'; ANDROID_RUN_LOG = '1' }
  $lines = $r.Err -split "`n"
  "--- all calls: $($lines.Count) lines, the last"; $lines | Select-Object -Last 120
}
if ($failed) { "$failed failed"; exit 1 }
'all passed'
