# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Lets Android's own compiler make machine code of the framework on Windows, and
# shows what it takes and what it gives.
#   aot.ps1 <android-run.exe> <Android folder> <where to put pictures> [-Make]
# -Make: only makes it, as the setup does, for the tests that come after it.
param([string]$Exe, [string]$Root, [string]$Out, [switch]$Make)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out, "$Root/data/boot/x86_64", "$Root/data/shown" | Out-Null
$frame = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim(); $boot = "${frame}:/system/framework/engine.jar"
function Run([int]$Limit, [string[]]$Words, [string]$Verbose) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root") + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'; $info.Environment['ANDROID_RUN_STUCK'] = "$([Math]::Min(40, $Limit - 10))"
  if ($Verbose) { $info.Environment['ANDROID_RUN_VERBOSE'] = $Verbose }
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $process = [Diagnostics.Process]::Start($info)
  $a = $process.StandardOutput.ReadToEndAsync(); $b = $process.StandardError.ReadToEndAsync()
  $peak = 0; while (-not $process.WaitForExit(200) -and $watch.Elapsed.TotalSeconds -lt $Limit) { $process.Refresh(); $peak = [Math]::Max($peak, $process.PeakWorkingSet64) }
  if (-not $process.HasExited) { $process.Kill(); $process.WaitForExit(); $code = 'too long' } else { $code = $process.ExitCode }
  [pscustomobject]@{ Code = $code; Seconds = $watch.Elapsed.TotalSeconds; Memory = [int]($peak / 1MB); Said = $a.Result + $b.Result }
}
function Show($r, [string]$Name, [int]$Lines) {
  "######## ${Name}: exit $($r.Code)  $('{0:n1}' -f $r.Seconds) s  $($r.Memory) MB"
  $log = @($r.Said -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch 'hiddenapi|not done|Failed to find field|^[VDI]/|setting boot class' } | ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) })
  if ($log.Count -gt $Lines) { $log = $log[0..($Lines / 2)] + '...' + $log[(-$Lines / 2)..-1] }
  $log -join "`n"
}
$bad = 0
New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
'microphone=true', 'notifications=true', 'camera=true', 'location=true' | Out-File "$Root/data/system/permissions/org.example.checks"  # as show.ps1
. "$PSScriptRoot/place.ps1"; $env:ANDROID_RUN_PLACE = "$(Resolve-Path $Out)/place"; New-Place $env:ANDROID_RUN_PLACE
if (-not $Make) {  # (the tests after "-Make" have cameras of their own, or none)
  . "$PSScriptRoot/camera_film.ps1"; $env:ANDROID_RUN_CAMERA = "$(Resolve-Path $Out)/camera.raw"; New-CameraFilm $env:ANDROID_RUN_CAMERA
}
foreach ($filter in @('speed-profile')) {  # ("speed", all of it, takes 325 MB and is slower to start)
  Remove-Item "$Root/data/boot/x86_64/*"
  $words = @('/apex/com.android.art/bin/dex2oat64', '--instruction-set=x86_64', '--instruction-set-variant=x86_64', '--instruction-set-features=default',
    '--runtime-arg', "-Xbootclasspath:$frame", '--runtime-arg', "-Xbootclasspath-locations:$frame", '--runtime-arg', '-Xms64m', '--runtime-arg', '-Xmx512m',
    '--base=0x70000000', '--image=/data/boot/x86_64/boot.art', '--oat-file=/data/boot/x86_64/boot.oat', '--image-format=uncompressed',
    '--android-root=/system', '--avoid-storing-invocation', '--generate-debug-info', "--compiler-filter=$filter",
    '--profile-file=/apex/com.android.art/etc/boot-image.prof', '--profile-file=/system/etc/boot-image.prof',
    '--preloaded-classes=/system/etc/preloaded-classes', '--dirty-image-objects=/system/etc/dirty-image-objects')
  foreach ($jar in $frame -split ':') { $words += "--dex-file=$jar", "--dex-location=$jar" }
  $made = Run 170 $words
  Show $made "dex2oat $filter" 300
  if ($made.Code -ne 0) { $bad++; continue }
  if ($Make) { continue }
  $files = Get-ChildItem "$Root/data/boot/x86_64"
  "$($files.Count) files, $([int](($files | Measure-Object Length -Sum).Sum / 1MB)) MB"; $files | Sort-Object Length -Descending | Select-Object -First 6 | ForEach-Object { "  $($_.Name) $($_.Length)" }
  $start = '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map'
  foreach ($image in '/none', '/data/boot/boot.art') {
    foreach ($app in '/data/hello.apk', 'engine.home', '/data/checks.apk') {
      $name = "$filter-$(($image -split '/')[-1])-$(($app -split '/')[-1])"
      $steps = if ($app -like '*checks*') { @('wait=140000') } else { @() }
      $r = Run 200 (@('/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map',
        'engine.Main', '--verbose', $app) + $steps + "shot=/data/shown/$name.png" + 'quit')
      if ($r.Code -ne 0 -or $r.Said -match '(?m)^FAIL (?!microphone|voice message)') { $bad++ }  # (these two need what show.ps1 prepares)
      if ($app -like '*checks*' -and $r.Said -notmatch '(?m)^CHECKS \d+ passed') { $bad++; 'FAIL  the checks did not come to their end' }
      if ($app -like '*checks*') { "######## ${name}: exit $($r.Code)  $($r.Seconds) s  $($r.Memory) MB"; $r.Said -split "`n" | Where-Object { $_ -match '^(PASS|FAIL|CHECKS) |^F/|stopped|image' } }
      else { Show $r $name 50 }
      if (Test-Path "$Root/data/shown/$name.png") { "PNG $Out/$name.png " + [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Root/data/shown/$name.png")) } else { $bad++; 'no picture' }
    }
  }
  # And all of them once more with the code of the app compiled too, as from the second time on that an app is open.
  $r = Run 150 ($start + '-Ximage:/data/boot/boot.art', 'engine.Main', '--verbose', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=files;end', '/data/checks.apk', 'wait=60000', 'compile', 'quit')  # (all its checks would end in the middle of one)
  if ($r.Code -ne 0 -or $r.Said -notmatch 'engine: \d+ (compiled \S+base\.apk: \d+ ms, \d+ KB)') { $bad++; 'FAIL  the app with the checks is not compiled'; Show $r 'compile' 60 } else { $Matches[1] }
  $r = Run 200 ($start + '-Ximage:/data/boot/boot.art', 'engine.Main', '--verbose', '/data/checks.apk', 'wait=140000', 'quit')
  if ($r.Code -ne 0 -or $r.Said -match '(?m)^FAIL (?!microphone|voice message)' -or $r.Said -notmatch '(?m)^PASS compiled numbers: compiled' -or $r.Said -notmatch '(?m)^CHECKS \d+ passed') { $bad++; 'FAIL  the checks with compiled code' }
  "######## ${filter}-boot.art-checks.apk, compiled: exit $($r.Code)  $($r.Seconds) s  $($r.Memory) MB"; $r.Said -split "`n" | Where-Object { $_ -match '^(PASS|FAIL|CHECKS) |^F/|stopped|image' }
}
exit $bad
