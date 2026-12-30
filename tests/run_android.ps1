# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs programs.txt with android-run.exe and compares with the output on Linux.
param([string]$Exe, [string]$Root, [string]$Expected, [int]$Limit = 40, [int]$Repeat = 6)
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
  $info.Environment['ANDROID_RUN_STUCK'] = "$($Limit - 5)"  # (one that hangs tells where, before its end)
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

# The first line that is not as with Linux, and what the program said besides its output.
function Show-Difference([string]$Want, $R) {
  $a = $Want -split "`n"; $b = $R.Out -split "`n"
  $at = 0
  while ($at -lt $a.Count -and $at -lt $b.Count -and $a[$at] -ceq $b[$at]) { $at++ }
  if ($R.Out -ceq $Want) { '--- the output is as it should be' }
  else {
    "--- the output differs from line $($at + 1), of $($a.Count) lines ($($b.Count) came)"
    $a | Select-Object -Skip $at -First 4 | ForEach-Object { "want  $_" }
    $b | Select-Object -Skip $at -First 4 | ForEach-Object { "got   $_" }
    '--- the end of the output'; $R.Out.Substring([Math]::Max(0, $R.Out.Length - 500))
  }
  '--- errors'; $R.Err.Substring(0, [Math]::Min(3000, $R.Err.Length))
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
  Show-Difference $p.Want $r
}
# Code of Go may not fault: what Windows then writes under its small stacks breaks their neighbours (QA-168).  Windows
# clears the base of fs now and then; here that happens after every call, and every access that the engine did not
# replace misses it.
foreach ($p in $programs | Where-Object Name -eq 'go') {
  foreach ($round in 1..4) {
    $r = Start-Android $p.Words @{ ANDROID_RUN_SHAKE = '1'; ANDROID_RUN_VERBOSE = '1' }
    $says = @($r.Err -split "`n" | Where-Object { $_ -match 'can still fault|fs was cleared' } | ForEach-Object { $_.TrimEnd() })
    if ($r.Ended -and $r.Code -eq 0 -and $r.Out -ceq $p.Want -and -not $says) { 'go, shaken   PASS  {0:n1} s' -f $r.Seconds; continue }
    $failed++
    'go, shaken   FAIL  {0:n1} s, exit code {1}, ended {2}' -f $r.Seconds, $r.Code, $r.Ended
    $says | Select-Object -First 6
    Show-Difference $p.Want $r
  }
}
$good = $programs | Where-Object { $_.Name -notin $bad -and $_.Name -notlike '*files' }
$start = ${function:Start-Android}.ToString()
# Those that depend most on the moment run five times as often.
$again = @(1..$Repeat | ForEach-Object { $good }) +
         @(1..(4 * $Repeat) | ForEach-Object { $good | Where-Object Name -in 'nterp-errors', 'nterp-threads', 'forks' })
$results = $again | ForEach-Object -ThrottleLimit 4 -Parallel {
  $Exe = $using:Exe; $Root = $using:Root; $Limit = $using:Limit
  ${function:Start-Android} = $using:start
  $r = Start-Android $_.Words
  [pscustomobject]@{ Name = $_.Name; Ok = $r.Ended -and $r.Code -eq 0 -and $r.Out -ceq $_.Want; R = $r; Want = $_.Want }
}
'--- repeated, 4 at a time'
$results | Group-Object Name | ForEach-Object {
  '{0,-13} {1} of {2}' -f $_.Name, @($_.Group | Where-Object Ok).Count, $_.Count
}
$wrong = @($results | Where-Object { -not $_.Ok })
$failed += $wrong.Count
$wrong | Select-Object -First 3 | ForEach-Object {
  "--- $($_.Name): exit code $($_.R.Code), ended $($_.R.Ended)"
  Show-Difference $_.Want $_.R
}
if ($failed) { "$failed failed"; exit 1 }
'all passed'
