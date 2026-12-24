# What an app says that says too much to be read: the beginning, and which lines come most often.
param([string]$Exe, [string]$Root, [string]$App, [int]$Seconds, [string[]]$Steps = @('wait=8000', 'shot=/data/later.png', 'wait=8000', 'quit'))
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$env:ANDROID_RUN_LOG = '1'
foreach ($round in 1, 2) {
  $words = @("`"$Root`"", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m',
    'engine.Main', '--verbose', '--window', $App) + $Steps
  $process = Start-Process $Exe -ArgumentList $words -RedirectStandardOutput out.txt -RedirectStandardError err.txt -PassThru
  [void]$process.Handle
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while (-not $process.WaitForExit(200) -and $watch.Elapsed.TotalSeconds -lt $Seconds -and (Get-Item err.txt).Length + (Get-Item out.txt).Length -lt 300MB) { }
  if (-not $process.HasExited) { $process.Kill($true); $process.WaitForExit(); 'it was ended' }
  "######## round ${round}: exit $($process.ExitCode) after $([int]$watch.Elapsed.TotalSeconds) s, $((Get-Item out.txt).Length) and $((Get-Item err.txt).Length) bytes"
  foreach ($file in 'out.txt', 'err.txt') {
    "==== $file"; Get-Content $file -TotalCount 420 -Encoding utf8 | ForEach-Object { $_.Substring(0, [Math]::Min(240, $_.Length)) }
    '==== most often'; Get-Content $file -TotalCount 60000 -Encoding utf8 | ForEach-Object { $_.Substring(0, [Math]::Min(200, $_.Length)) -replace '\d+|[0-9a-f]{6,}', '#' } | Group-Object | Sort-Object Count -Descending | Select-Object -First 25 | ForEach-Object { "$($_.Count)  $($_.Name)" }
  }
  if (Test-Path "$Root/data/later.png") { 'PNG later.png ' + [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Root/data/later.png")) }
}
