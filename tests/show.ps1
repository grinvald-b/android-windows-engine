# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs one app without a window and shows what it said, and its pictures as
# base64 (for a log).
#   show.ps1 <android-run.exe> <Android folder> <where to put pictures> <seconds> <app> [steps]
param([string]$Exe, [string]$Root, [string]$Out, [int]$Limit, [Parameter(ValueFromRemainingArguments)][string[]]$Words)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out, "$Root/data/shown" | Out-Null
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }  # (aot.ps1 -Make)
$name = ($Words[0] -split '/')[-1] -replace '\.apk$'; $n = 0
$Words = @($Words | ForEach-Object { if ($_ -eq 'shot') { $n++; "shot=/data/shown/$name-$n.png" } else { $_ } }) + 'quit'
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
  '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardOutput = $info.RedirectStandardError = $true
$info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
$info.Environment['ANDROID_RUN_LOG'] = '1'
$info.Environment['ANDROID_RUN_TIMEZONE'] = 'Asia/Jerusalem'
New-Item -ItemType Directory -Force "$Root/data/system" | Out-Null
$heard = "$Root/data/system/sound.raw"; [IO.File]::WriteAllBytes($heard, [byte[]]::new(0))
New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
'microphone=true', 'notifications=true', 'camera=true' | Out-File "$Root/data/system/permissions/org.example.checks"
$voice = [IO.MemoryStream]::new(); foreach ($i in 0..15999) { $voice.Write([BitConverter]::GetBytes([float](0.3 * [Math]::Sin($i * [Math]::PI / 8))), 0, 4) }
[IO.File]::WriteAllBytes("$Root/data/system/microphone.raw", $voice.ToArray())
# What the camera sees: red and green above, blue and white below.
$film = [IO.File]::Create("$Root/data/system/camera.raw"); $film.Write([Text.Encoding]::ASCII.GetBytes("NV12 640 480`n"))
foreach ($half in (76, 150), (29, 255)) { $row = [byte[]](@($half[0]) * 320 + @($half[1]) * 320); foreach ($i in 1..240) { $film.Write($row) } }
foreach ($half in ((85, 255), (44, 21)), ((255, 107), (128, 128))) { $row = [byte[]]($half[0] * 160 + $half[1] * 160); foreach ($i in 1..120) { $film.Write($row) } }
$film.Close()
$info.Environment['ANDROID_RUN_CAMERA'] = if ($env:ANDROID_RUN_CAMERA) { $env:ANDROID_RUN_CAMERA } else { "$Root/data/system/camera.raw" }
$process = [Diagnostics.Process]::Start($info)
$stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
$ended = $process.WaitForExit($Limit * 1000)
if (-not $ended) { $process.Kill(); $process.WaitForExit() }
"######## ${name}: exit $(if ($ended) { $process.ExitCode } else { 'too long' })"
$said = $stdout.Result
$said
'==== log'
$all = @($stderr.Result -split "`n" | Where-Object { $_ -and ($_ -notmatch '^[VD]/' -or $_ -match '^D/(C2|CC|Codec|MediaCodec|Buffer|Simple|FMQ|NuPlayer|MPEG)') -and $_ -notmatch 'chromium|XmlParser|InfoBuilder|temporal|Hidl|native code finds|hiddenapi|setting boot class path|not done|RippleDrawable|Aconfig|PackageParser: Unknown|FeatureFlagsImplExport|OverlayConfig' } |
  ForEach-Object { if ($_.Length -gt 260) { $_.Substring(0, 260) } else { $_ } })
($all | Select-Object -First 900) -join "`n"
if ($all.Count -gt 900) { '...'; ($all | Select-Object -Skip 900 | Select-Object -Last 900) -join "`n" }
if ($stderr.Result -match '(?m)^\[engine \d+\] thread \d+ \(') {
  '==== threads that wait'
  $blocks = $stderr.Result -split '(?m)(?=^\[engine \d+\] thread \d+ \()' | Select-Object -Skip 1
  foreach ($b in $blocks) {
    if ($b -notmatch 'media|codec|stagefright|audio|Player|Service|sound|futures') { continue }
    ($b -split "`n" | Where-Object { $_ -match '^\[engine \d+\] (thread \d+|  stack)' } |
      ForEach-Object { ($_ -replace '^\[engine \d+\] ').Substring(0, [Math]::Min(150, ($_ -replace '^\[engine \d+\] ').Trim().Length)) } | Select-Object -First 26) -join "`n"
  }
}
if ((Get-Item $heard).Length) { python "$PSScriptRoot/hear.py" $heard }
Remove-Item $heard, "$Root/data/system/microphone.raw", "$Root/data/system/camera.raw"
foreach ($file in Get-ChildItem "$Root/data/shown/$name-*.png") {
  Copy-Item $file $Out
  "PNG pictures/$($file.Name) " + [Convert]::ToBase64String([IO.File]::ReadAllBytes($file))
}
if (-not $ended -or $process.ExitCode -ne 0 -or $said -match '(?m)^FAIL ') { exit 1 }
exit 0
