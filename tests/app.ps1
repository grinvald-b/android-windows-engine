# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs the test app without a window, again and again and several at a time, and
# compares its pictures with those that Android draws on Linux.
#   app.ps1 <android-run.exe> <Android folder> <folder: steps.txt, 1.png...> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Expected, [string]$Out, [int]$Repeat = 24, [int]$Limit = 60)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $Expected = Resolve-Path $Expected
New-Item -ItemType Directory -Force $Out | Out-Null
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$steps = (Get-Content "$Expected/steps.txt" -Raw -Encoding utf8).Trim()
$want = @(Get-ChildItem "$Expected/*.png" | Sort-Object Name)
if (-not $want) { 'no pictures from Linux'; exit 1 }

$results = 1..$Repeat | ForEach-Object -ThrottleLimit 4 -Parallel {
  $n = $_; $Root = $using:Root; $dir = "$Root/data/run$n"
  New-Item -ItemType Directory -Force $dir | Out-Null
  $info = [Diagnostics.ProcessStartInfo]::new($using:Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$using:boot",
    "-Xbootclasspath-locations:$using:boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--software') +
    ($using:steps -replace '=/data/', "=/data/run$n/" -split ' ') | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $process = [Diagnostics.Process]::Start($info)
  $stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
  $ended = $process.WaitForExit($using:Limit * 1000)
  if (-not $ended) { $process.Kill() }
  $different = @($using:want | Where-Object {
      -not (Test-Path "$dir/$($_.Name)") -or
      (Get-FileHash $_).Hash -ne (Get-FileHash "$dir/$($_.Name)").Hash } | ForEach-Object Name)
  [pscustomobject]@{ N = $n; Dir = $dir; Ended = $ended; Code = $process.ExitCode; Different = $different
                     Seconds = $watch.Elapsed.TotalSeconds; Err = $stderr.Result + $stdout.Result
                     Ok = $ended -and $process.ExitCode -eq 0 -and -not $different }
}
$bad = @($results | Where-Object { -not $_.Ok })
'{0} of {1} runs give the pictures of Linux, {2:n1} s on average' -f ($Repeat - $bad.Count), $Repeat,
  ($results | Measure-Object Seconds -Average).Average
foreach ($r in $bad | Select-Object -First 3) {
  "--- run $($r.N): ended $($r.Ended), exit code $($r.Code), different: $($r.Different)"
  ($r.Err -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VD]/|hiddenapi|setting boot class path|not done|RippleDrawable' } |
    Select-Object -First 60) -join "`n"
  foreach ($name in $r.Different) { Copy-Item "$($r.Dir)/$name" "$Out/run$($r.N)-$name" -ErrorAction Ignore }
}
New-Item -ItemType Directory -Force "$Root/data" | Out-Null
$first = $results | Where-Object Ok | Select-Object -First 1
if ($first) { Copy-Item "$($first.Dir)/*.png" "$Root/data/" }
if ($bad) { exit 1 }
exit 0
