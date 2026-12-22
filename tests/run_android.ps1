# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs programs.txt with android-run.exe and compares with the output on Linux.
param([string]$Exe, [string]$Root, [string]$Expected, [int]$Limit = 40, [int]$Repeat = 10)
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

function Get-Words([string]$Command) {
  $Command -split ' ' | ForEach-Object {
    if ($_ -eq '@boot') { "-Xbootclasspath:$boot"; "-Xbootclasspath-locations:$boot" } else { $_ }
  }
}

# Each program alone, and then all of them again and again, several at a time:
# mistakes between threads show up only sometimes.
$programs = Get-Content "$Expected/programs.txt" -Encoding utf8 | ForEach-Object {
  $name, $command = $_ -split "`t"
  [pscustomobject]@{ Name = $name; Words = @(Get-Words $command)
                     Want = [IO.File]::ReadAllText("$Expected/$name.txt") }
}
$bad = @()
foreach ($p in $programs) {
  $r = Start-Android $p.Words
  if ($r.Ended -and $r.Code -eq 0 -and $r.Out -ceq $p.Want) {
    '{0,-13} PASS  {1:n1} s' -f $p.Name, $r.Seconds
    continue
  }
  $failed++; $bad += $p.Name
  '{0,-13} FAIL  {1:n1} s, exit code {2}, ended {3}' -f $p.Name, $r.Seconds, $r.Code, $r.Ended
  if ($failed -gt 4) { continue }
  '--- output'; $r.Out.Substring([Math]::Max(0, $r.Out.Length - 900))
  '--- errors'; $r.Err.Substring(0, [Math]::Min(3500, $r.Err.Length))
}
$good = $programs | Where-Object { $_.Name -notin $bad -and $_.Name -notlike '*files' }
$start = ${function:Start-Android}.ToString()
# The two that depend most on the moment run five times as often.
$again = @(1..$Repeat | ForEach-Object { $good }) +
         @(1..(4 * $Repeat) | ForEach-Object { $good | Where-Object Name -in 'nterp-errors', 'nterp-threads' })
$results = $again | ForEach-Object -ThrottleLimit 4 -Parallel {
  $Exe = $using:Exe; $Root = $using:Root; $Limit = $using:Limit
  ${function:Start-Android} = $using:start
  $r = Start-Android $_.Words
  [pscustomobject]@{ Name = $_.Name; Ok = $r.Ended -and $r.Code -eq 0 -and $r.Out -ceq $_.Want; R = $r }
}
'--- repeated, 4 at a time'
$results | Group-Object Name | ForEach-Object {
  '{0,-13} {1} of {2}' -f $_.Name, @($_.Group | Where-Object Ok).Count, $_.Count
}
$wrong = @($results | Where-Object { -not $_.Ok })
$failed += $wrong.Count
$wrong | Select-Object -First 3 | ForEach-Object {
  "--- $($_.Name): exit code $($_.R.Code), ended $($_.R.Ended)"
  $_.R.Out.Substring([Math]::Max(0, $_.R.Out.Length - 500)); $_.R.Err.Substring(0, [Math]::Min(2500, $_.R.Err.Length))
}
if ($failed) { "$failed failed"; exit 1 }
'all passed'
