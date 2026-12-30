# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What it gives to compile the apps themselves (Faster.java): each app is opened as it is after
# the installation, is compiled, and is opened again.  Its picture must stay the same.
#   speed.ps1 <android-run.exe> <Android folder> <folder with APKs> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out, "$Root/data/apps" | Out-Null; $Out = Resolve-Path $Out
. "$PSScriptRoot/pictures.ps1"
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
Copy-Item "$Root/data/speed.apk" "$Apks/org.example.speed.apk"
function Open-App([string]$App, [string[]]$Steps) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--software',
    "/data/apps/$App.apk") + $Steps + 'quit' | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'; $info.Environment['ANDROID_RUN_TIMEZONE'] = 'Asia/Jerusalem'
  $process = [Diagnostics.Process]::Start($info)
  $a = $process.StandardOutput.ReadToEndAsync(); $b = $process.StandardError.ReadToEndAsync()
  $watch = [Diagnostics.Stopwatch]::StartNew(); $peak = $work = 0
  while (-not $process.WaitForExit(100) -and $watch.Elapsed.TotalSeconds -lt 400) {
    try { $process.Refresh(); $peak = [Math]::Max($peak, $process.PrivateMemorySize64); $work = $process.TotalProcessorTime.TotalSeconds } catch { }
  }
  if ($process.HasExited) { $code = $process.ExitCode } else { $process.Kill(); $process.WaitForExit(); $code = 'too long' }
  $log = $b.Result
  $at = { param($what) if ($log -match "(?m)^engine: (\d+) $what") { [long]$Matches[1] } }
  $start = & $at 'start'; $open = & $at 'open '; $shot = & $at 'shot'
  [pscustomobject]@{ Code = $code; Said = $a.Result; Log = $log; Memory = [int]($peak / 1MB); Work = $work
    Open = $(if ($open) { $open - $start }); Shown = $(if ($shot) { $shot - $start })
    State = $(if ($log -match 'its classes: (.*)') { $Matches[1].Trim() }) }
}
$bad = 0; $table = @()
function Fail([string]$Why, $Run) {
  $script:bad++; "FAIL  $Why"
  $Run.Log -split "`n" | Where-Object { $_ -match '^engine|dex2oat|^[EF]/|odex|oat file|Exception|Error' -and $_ -notmatch 'cutils|not done' } | Select-Object -Last 40
}
# How far two pictures are from each other in %; one that is not there is as far as can be.
function Get-Far([string[]]$Two, [int[]]$Except) {
  if (@($Two | Where-Object { Test-Path $_ }).Count -eq 2) { [Pictures]::Far($Two[0], $Two[1], $Except) } else { 100 }
}
$wanted = @("org.example.speed") + @(Get-Apps | ForEach-Object { ($_.Trim() -split "\s+")[0] })
foreach ($app in $wanted | Where-Object { -not (Test-Path "$Apks/$_.apk") }) {
  $bad++; "FAIL  $app is NOT TESTED: its APK was not downloaded"
  $table += [pscustomobject]@{ App = $app; Ok = "NOT TESTED" }
}
foreach ($file in $wanted | Where-Object { Test-Path "$Apks/$_.apk" } | ForEach-Object { Get-Item "$Apks/$_.apk" } | Sort-Object Length) {
  $app = $file.BaseName
  Copy-Item $file "$Root/data/apps/"
  foreach ($place in 'user/0', 'user_de/0', 'app', 'app-lib') { Remove-Item -Recurse -Force "$Root/data/$place/$app" -ErrorAction Ignore }
  $except = if (Get-Content "$PSScriptRoot/apps.txt" | Where-Object { $_ -match "^$([regex]::Escape($app)) .*except=([\d,]+)" }) { [int[]]($Matches[1] -split ',') }
  $own = $app -eq 'org.example.speed'
  $shots = 0..2 | ForEach-Object { "$app-s$_.png" }; $shots | ForEach-Object { Remove-Item "$Root/data/apps/$_", "$Out/$_" -ErrorAction Ignore }
  $look = { param($number) "shot=/data/apps/$($shots[$number])"; if ($own) { 'wait=60000' } }
  [void](Open-App $app @("shot=/data/apps/$($shots[0])"))  # (it also installs it, and what an app does only the first time)
  $before = Open-App $app @(& $look 1)
  $make = Open-App $app @('compile')
  $made = if ($make.Log -match 'engine: \d+ (compiled \S+: (\d+) ms, (\d+) KB)') { $Matches } else { $null }
  if (-not $made) {
    Fail "$app is not compiled" $make
    if ($make.Log -match '(?m)^engine: dex2oat was: (.*)$') {  # the same without the app around it, which says more
      '==== dex2oat alone'
      $env:ANDROID_RUN_LOG = '1'
      & $Exe $Root @($Matches[1].Trim() -split "`t") 2>&1 | Select-Object -Last 60; "exit $LASTEXITCODE"
      Remove-Item Env:ANDROID_RUN_LOG
    }
    continue
  }
  $after = Open-App $app @(& $look 2)
  $shots[1, 2] | ForEach-Object { Copy-Item "$Root/data/apps/$_" $Out -ErrorAction Ignore }
  $far = Get-Far "$Out/$($shots[1])", "$Out/$($shots[2])" $except
  $good = $before.Code -eq 0 -and $after.Code -eq 0 -and $after.State -eq 'speed' -and $far -le 1
  if (-not $good) { Fail "$app, compiled: exit $($before.Code) and $($after.Code), its classes: $($after.State), its pictures differ in $('{0:n1}' -f $far)%" $after }
  $table += [pscustomobject]@{ App = $app; Ok = $good; Differ = "$('{0:n1}' -f $far)%"; APK = "$([int]($file.Length / 1KB)) KB"; Compiling = "$($made[2]) ms"; Size = "$($made[3]) KB"
    Shown = "$($before.Shown) > $($after.Shown) ms"; Work = '{0:n1} > {1:n1} s' -f $before.Work, $after.Work; Memory = "$($before.Memory) > $($after.Memory) MB" }
  if ($own) {
    $words = @($before.Said -split "`n" -match '^(SPEED|FAIL)'), @($after.Said -split "`n" -match '^(SPEED|FAIL)')
    if ($after.Said -notmatch 'SPEED end' -or $words[1] -match '^FAIL') { $bad++; 'FAIL  the measured work' }
    for ($i = 0; $i -lt [Math]::Max($words[0].Count, $words[1].Count); $i++) { "  interpreted: $("$($words[0][$i])".Trim())   compiled: $("$($words[1][$i])".Trim())" }
  }
}
# The test itself: a picture of something else, and one that is missing, must not pass.
$some = @(Get-ChildItem "$Out/*-s1.png" | Select-Object -First 2 | ForEach-Object { $_.FullName })
if ($some.Count -ne 2 -or (Get-Far $some) -le 1 -or (Get-Far $some[0], "$Out/none.png") -le 1 -or (Get-Far $some[0], $some[0]) -ne 0) { $bad++; 'FAIL  the comparison of pictures' } else { 'PASS  the comparison of pictures' }
"$($wanted.Count) apps, $(@($table | Where-Object { $_.Ok -eq $true }).Count) as they should be, $(@($table | Where-Object { "$($_.Ok)" -eq "NOT TESTED" }).Count) not tested"
$table | Sort-Object { "$($_.Ok)" -eq "NOT TESTED" } | Format-Table App, Ok, Differ, APK, Compiling, Size, Shown, Work, Memory -AutoSize | Out-String -Width 200
foreach ($file in Get-ChildItem "$Out/*-s[12].png") { "PNG pictures/speed/$($file.Name) " + [Convert]::ToBase64String([IO.File]::ReadAllBytes($file)) }
if ($bad) { "$bad failed"; exit 1 }
exit 0
