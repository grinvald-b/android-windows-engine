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
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
Copy-Item "$Root/data/speed.apk" "$Apks/org.example.speed.apk"
function Open-App([string]$App, [string[]]$Steps) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', 'engine.Main', '--verbose', '--software',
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
  $Run.Log -split "`n" | Where-Object { $_ -match '^engine|dex2oat|^[EF]/|odex|oat file' -and $_ -notmatch 'cutils' } | Select-Object -Last 40
}
foreach ($file in Get-ChildItem "$Apks/*.apk" | Sort-Object Length) {
  $app = $file.BaseName
  Copy-Item $file "$Root/data/apps/"
  foreach ($place in 'user/0', 'user_de/0', 'app', 'app-lib') { Remove-Item -Recurse -Force "$Root/data/$place/$app" -ErrorAction Ignore }
  $own = $app -eq 'org.example.speed'
  $show = "shot=/data/apps/$app-s.png"; $look = if ($own) { @($show, 'wait=60000') } else { @($show) }
  [void](Open-App $app @($show))  # (it also installs it, and what an app does only the first time)
  $before = Open-App $app $look; Copy-Item "$Root/data/apps/$app-s.png" "$Out/$app-1.png" -ErrorAction Ignore
  $make = Open-App $app @('compile')
  $made = if ($make.Log -match 'engine: \d+ (compiled \S+: (\d+) ms, (\d+) KB)') { $Matches } else { $null }
  if (-not $made) { Fail "$app is not compiled" $make; continue }
  $after = Open-App $app $look; Copy-Item "$Root/data/apps/$app-s.png" "$Out/$app-2.png" -ErrorAction Ignore
  $good = $before.Code -eq 0 -and $after.Code -eq 0 -and $after.State -eq 'speed'
  if (-not $good) { Fail "$app, compiled: exit $($before.Code) and $($after.Code), its classes: $($after.State)" $after }
  $table += [pscustomobject]@{ App = $app; Ok = $good; APK = "$([int]($file.Length / 1KB)) KB"; Compiling = "$($made[2]) ms"; Size = "$($made[3]) KB"
    Shown = "$($before.Shown) > $($after.Shown) ms"; Work = '{0:n1} > {1:n1} s' -f $before.Work, $after.Work; Memory = "$($before.Memory) > $($after.Memory) MB" }
  if ($own) {
    $words = @($before.Said -split "`n" -match '^(SPEED|FAIL)'), @($after.Said -split "`n" -match '^(SPEED|FAIL)')
    if ($after.Said -notmatch 'SPEED end' -or $words[1] -match '^FAIL') { $bad++; 'FAIL  the measured work' }
    for ($i = 0; $i -lt [Math]::Max($words[0].Count, $words[1].Count); $i++) { "  interpreted: $("$($words[0][$i])".Trim())   compiled: $("$($words[1][$i])".Trim())" }
  }
}
$table | Format-Table -AutoSize | Out-String -Width 200
foreach ($file in Get-ChildItem "$Out/*-2.png") { "PNG pictures/speed/$($file.Name) " + [Convert]::ToBase64String([IO.File]::ReadAllBytes($file)) }
if ($bad) { "$bad failed"; exit 1 }
exit 0
