# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Whether this version is as fast as the stable one: both are installed side by side on one computer, and open the same apps
# in turn, so that what else the computer does is the same for both.
#   faster.ps1 <Setup.exe of the stable version> <Setup.exe> <system.img> <speed.apk> <folder with APKs> [-Times <how often>]
param([string]$Before, [string]$Setup, [string]$Image, [string]$Speed, [string]$Apks, [int]$Times = 12)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Before, $Setup, $Image, $Speed, $Apks = $Before, $Setup, $Image, $Speed, $Apks | ForEach-Object { (Resolve-Path $_).Path }
$versions = @{ stable = $Before; new = $Setup }; $apps = 'com.darkempire78.opencalculator', 'org.secuso.privacyfriendlynotes', 'org.fossify.clock', 'net.gsantner.markor'
$values = @{}
function Add-Value([string]$What, [string]$Version, [double]$Value) {
  if (-not $values[$What]) { $values[$What] = @{ stable = [Collections.Generic.List[double]]::new(); new = [Collections.Generic.List[double]]::new() } }
  $values[$What][$Version].Add($Value)
}
function Get-Middle($All) { $sorted = @($All | Sort-Object); if ($sorted.Count) { $sorted[[int][Math]::Floor($sorted.Count / 2)] } else { 0 } }
function Start-Engine([string]$Version, [string[]]$Words) {
  $folder = Join-Path $env:RUNNER_TEMP $Version; $root = "$folder/root"
  $boot = (Get-Content "$root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
  $info = [Diagnostics.ProcessStartInfo]::new("$folder\android-run.exe")
  @($root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-Ximage:/data/boot/boot.art',
    '-Xmx512m') + $(if ($Version -eq 'new') { '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map' }) + 'engine.Main' + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $p = [Diagnostics.Process]::Start($info); $script:said = $p.StandardOutput.ReadToEndAsync(); $script:log = $p.StandardError.ReadToEndAsync(); $p
}
foreach ($version in 'stable', 'new') {
  $folder = Join-Path $env:RUNNER_TEMP $version; $root = "$folder/root"
  $p = Start-Process $versions[$version] -ArgumentList '/quiet', "/image:$Image", "/folder:$folder" -PassThru -Wait
  Check "${version}: installed" ($p.ExitCode -eq 0) "exit $($p.ExitCode)"
  if ($p.ExitCode) { exit 1 }
  if (-not (Test-Path "$root/data/boot/x86_64/boot.art")) { & "$PSScriptRoot/aot.ps1" "$folder/android-run.exe" $root "$env:RUNNER_TEMP/aot-$version" -Make | Select-Object -Last 3 }
  Check "${version}: the framework is compiled" (Test-Path "$root/data/boot/x86_64/boot.art")
  New-Item -ItemType Directory -Force "$root/data/push" | Out-Null; Copy-Item $Speed "$root/data/push/org.example.speed.apk"
  foreach ($app in $apps) {
    Copy-Item "$Apks/$app.apk" "$root/data/push/"
    $p = Start-Engine $version '--install', "/data/push/$app.apk"
    Check "${version}: $app is installed" ($p.WaitForExit(120000) -and $p.ExitCode -eq 0)
  }
}
# From the start of the program until the app has shown itself, as somebody waits for it who opened it.  (The first round
# is not counted: an app does some things only once.)
foreach ($time in 0..$Times) {
  foreach ($app in $apps) {
    foreach ($version in $(if ($time % 2) { 'stable', 'new' } else { 'new', 'stable' })) {
      $watch = [Diagnostics.Stopwatch]::StartNew(); $p = Start-Engine $version '--window', $app; $w = [IntPtr]::Zero
      while ($watch.Elapsed.TotalSeconds -lt 60 -and ($w -eq [IntPtr]::Zero -or [W]::Title($w) -eq '')) { Start-Sleep -Milliseconds 5; if ($w -eq [IntPtr]::Zero) { $w = [W]::Started('AndroidEngineWindow', $p.Id) } }
      $took = $watch.Elapsed.TotalMilliseconds
      if ($w -eq [IntPtr]::Zero) { Check "${version}: $app opens" $false; ($log.Result -split "`n") | Select-Object -Last 20 }
      elseif ($time) { Add-Value "$app opens" $version $took }
      Start-Sleep -Milliseconds 700
      [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
      if (-not $p.WaitForExit(30000)) { $p.Kill($true); Check "${version}: $app ends" $false }
    }
  }
}
foreach ($time in 1..[Math]::Max(3, [int]($Times / 2))) {
  foreach ($version in $(if ($time % 2) { 'stable', 'new' } else { 'new', 'stable' })) {
    $p = Start-Engine $version '--software', '/data/push/org.example.speed.apk', 'wait=60000', 'quit'
    if (-not $p.WaitForExit(120000)) { $p.Kill($true) }
    foreach ($m in [regex]::Matches($said.Result, 'SPEED ([\w ]+): (\d+) ms')) { Add-Value "work: $($m.Groups[1].Value)" $version ([double]$m.Groups[2].Value) }
  }
}
$sums = @{ opens = @(0, 0); work = @(0, 0) }
$values.Keys | Sort-Object | ForEach-Object {
  $a = Get-Middle $values[$_].stable; $b = Get-Middle $values[$_].new; $kind = if ($_ -match '^work') { 'work' } else { 'opens' }
  $sums[$kind][0] += $a; $sums[$kind][1] += $b
  '      {0,-48} {1,7:n0} ms   {2,7:n0} ms   {3:p0}   ({4} and {5} times)' -f $_, $a, $b, ($b / [Math]::Max(1, $a) - 1), $values[$_].stable.Count, $values[$_].new.Count
}
foreach ($kind in 'opens', 'work') {
  $a, $b = $sums[$kind]
  Check "$kind`: no more than a tenth slower than the stable version" ($a -gt 0 -and $b -gt 0 -and $b -le 1.1 * $a) ('{0:n0} ms, then {1:n0} ms: {2:p1}' -f $a, $b, ($b / [Math]::Max(1, $a) - 1))
}
if ($failed) { "$failed failed"; exit 1 }
exit 0
