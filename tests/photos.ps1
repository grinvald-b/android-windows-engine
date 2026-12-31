# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An app asks the camera app of the phone for photos and a film, and this script is the person who takes them.
#   photos.ps1 <android-run.exe> <Android folder> <where to put pictures>     (after tests/camera_apps.txt, which installs the app)
param([string]$Exe, [string]$Root, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = "$(Resolve-Path $Exe)"; $Root = "$(Resolve-Path $Root)"; New-Item -ItemType Directory -Force $Out | Out-Null
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
function Start-Asking([string]$App) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none',
    '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=photos;end', $App) | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $info.RedirectStandardOutput = $true
  $info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info); $script:errors = $p.StandardError.ReadToEndAsync(); $script:words = $p.StandardOutput.ReadToEndAsync()
  $p
}
function Wait-For([int]$Seconds, [scriptblock]$What) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
    $it = & $What
    if ($it) { return $it }
    Start-Sleep -Milliseconds 300
  }
}
function Get-Camera {
  Get-Process android-run -ErrorAction Ignore | ForEach-Object { [W]::Own('AndroidEngineWindow', $_.Id) } |
    Where-Object { $_ -ne [IntPtr]::Zero -and [W]::IsWindowVisible($_) -and [W]::Title($_) -match 'מצלמה' } | Select-Object -First 1
}
$may = "$Root/data/system/permissions/org.example.checks"; $could = [IO.File]::ReadAllText($may)
$app = Start-Asking 'org.example.checks'
foreach ($which in 'small', 'own', 'media', 'film', 'none') {
  $camera = Wait-For 40 { Get-Camera }
  Check "the camera comes when an app asks: $which" ($null -ne $camera)
  if (-not $camera) { break }
  Start-Sleep -Seconds 5; [void](Set-Front $camera)
  $r = [W]::Client($camera); $x = [int](($r.R - $r.L) / 2); $y = $r.B - $r.T - 62  # (the round button; "use it" is left of the middle in Hebrew)
  if ($which -eq 'small') { Save (Get-Picture $camera) 'photo-asked' }
  if ($which -eq 'none') {
    [void][W]::PostMessage($camera, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  } else {
    Click $camera $x $y; Start-Sleep -Seconds $(if ($which -eq 'film') { 8 } else { 4 })
    if ($which -in 'small', 'film') { Save (Get-Picture $camera) "photo-$which" }
    Click $camera ($x - 65) $y
  }
  if (-not (Wait-For 15 { -not [W]::IsWindowVisible($camera) })) { Save (Get-Picture $camera) "photo-stays-$which"; Check "the camera goes after it: $which" $false }
  Start-Sleep -Seconds 2
}
Start-Sleep -Seconds 3
$window = [W]::Own('AndroidEngineWindow', $app.Id)
if ($window -ne [IntPtr]::Zero) { [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
if (-not $app.WaitForExit(20000)) { $app.Kill($true) }
$photos = @([string]$words.Result -split "`n" -match '^PHOTO' | ForEach-Object Trim); $photos
Check 'the app finds the camera app beforehand' (($photos -join "`n") -match 'is there: .*engine\.camera')
Check 'a small photo without a place for it' (($photos -join "`n") -match '(?m)^PHOTO 1: -1 240x\d+ with something')
Check 'a whole one in a file of the app' (($photos -join "`n") -match '(?m)^PHOTO 2: -1 1280x720 with something')
Check 'and one in MediaStore' (($photos -join "`n") -match '(?m)^PHOTO 3: -1 1280x720 with something')
Check 'a film, which ends by itself after the time that was asked for' (($photos -join "`n") -match '(?m)^PHOTO 4: -1 1280x720 with something, as long as asked')
Check 'an app hears that the person took none' (($photos -join "`n") -match '(?m)^PHOTO 5: 0$')
if ($script:failed) { @([string]$errors.Result -split "`n" | Where-Object { $_ -match 'camera|Camera|photo|xception|^\s+at engine' -and $_ -notmatch 'aconfig|not done' }) | Select-Object -Last 60 }

# An app that uses the camera itself, and was refused, does not get to it this way either.
[IO.File]::WriteAllText($may, ($could -replace '(?m)^camera=true', 'camera=false'))
$app = Start-Asking 'org.example.checks'
if (-not $app.WaitForExit(20000)) { $app.Kill($true) }
Check 'an app that was refused the camera is refused here too' ([string]$errors.Result -match 'SecurityException: Permission Denial: starting Intent .*IMAGE_CAPTURE.*android\.permission\.CAMERA')
[IO.File]::WriteAllText($may, $could)
Get-ChildItem $Out -Filter 'photo-*.png' | ForEach-Object { Show $_.BaseName }
exit $script:failed
