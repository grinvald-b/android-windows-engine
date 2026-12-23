# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs the real apps of apps.txt on Windows, several at a time, and compares
# their pictures with those of apps_on_linux.sh.
# With -Card the windows are drawn by the graphics card, and then pictures may differ a little:
# in a few edges of letters, not in large areas.  A picture that is another one is a failure,
# and both are kept (-expected).  except=x,y,width,height in the list: what is there is
# not compared, for a clock that shows the time of day.  An app that is not there is a failure too: NOT TESTED.
#   apps.ps1 <android-run.exe> <Android folder> <folder with APKs> <pictures of Linux> <where to put pictures> [-Card]
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Expected, [string]$Out, [int]$Limit = 40, [switch]$Card)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $Expected = Resolve-Path $Expected
New-Item -ItemType Directory -Force $Out, "$Root/data/apps" | Out-Null
$Out = Resolve-Path $Out
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
. "$PSScriptRoot/pictures.ps1"

$lines = Get-Content "$PSScriptRoot/apps.txt" -Encoding utf8 | Where-Object { $_.Trim() }
$results = $lines | ForEach-Object -ThrottleLimit 4 -Parallel {
  $app, $steps = $_.Trim() -split '\s+'
  $Root = $using:Root; $Limit = $using:Limit; $Card = $using:Card
  if (-not (Test-Path "$using:Apks/$app.apk")) { return [pscustomobject]@{ App = $app; Missing = $true } }
  Copy-Item "$using:Apks/$app.apk" "$Root/data/apps/"
  # As on Linux it is opened for the first time: what it remembers from a run before would
  # show another screen.
  foreach ($place in 'user/0', 'user_de/0', 'app', 'app-lib') { Remove-Item -Recurse -Force "$Root/data/$place/$app" -ErrorAction Ignore }
  $steps = @($steps); $except = @($steps -like 'except=*' -replace '^except=')[0]; $steps = @($steps -notlike 'except=*')
  $n = 0
  Remove-Item "$Root/data/apps/$app-*.png" -ErrorAction Ignore
  $steps = @($steps | ForEach-Object { if ($_ -eq 'shot') { $n++; "shot=/data/apps/$app-$n.png" } else { $_ } }) + 'quit'
  $info = [Diagnostics.ProcessStartInfo]::new($using:Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$using:boot",
    "-Xbootclasspath-locations:$using:boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', 'engine.Main',
    '--verbose', $(if ($Card) { '--card' } else { '--software' }), "/data/apps/$app.apk") + $steps | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $info.Environment['ANDROID_RUN_TIMEZONE'] = 'Asia/Jerusalem'  # as on Linux
  $watch = [Diagnostics.Stopwatch]::StartNew(); $from = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
  $process = [Diagnostics.Process]::Start($info)
  $stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
  $ended = $process.WaitForExit($Limit * 1000)
  if (-not $ended) { $process.Kill(); $process.WaitForExit() }
  [pscustomobject]@{ From = $from; To = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds(); Said = $stdout.Result; Clock = $steps -contains 'texts'
                     App = $app; Shots = $n; Except = $(if ($except) { [int[]]($except -split ',') }); Code = if ($ended) { $process.ExitCode } else { 'too long' }
                     Seconds = $watch.Elapsed.TotalSeconds; Err = $stderr.Result + $stdout.Result }
}
# What a clock shows (step texts) must be the time of Windows, in the zone that it was given.
function Test-Time([string]$Said, [long]$From, [long]$To) {
  if ($Said -notmatch '(?m)^texts at (\d+): (.*)$') { return 'no text of the clock' }
  $at = [long]$Matches[1]; $text = $Matches[2] -replace '[\u200e\u200f\u2066-\u2069]'
  if ($at -lt $From -or $at -gt $To) { return "its clock says $at, but it ran from $From to $To" }
  $zone = [TimeZoneInfo]::FindSystemTimeZoneById('Asia/Jerusalem')
  foreach ($late in 0, 1000, 2000) {  # (the text changes once in a second)
    $time = [TimeZoneInfo]::ConvertTime([DateTimeOffset]::FromUnixTimeMilliseconds($at - $late), $zone)
    foreach ($form in 'H:mm:ss', 'h:mm:ss') { if ($text -match ('(?<!\d)0?' + $time.ToString($form, [cultureinfo]::InvariantCulture) + '(?!\d)')) { return } }
  }
  "it does not show $($time.ToString('HH:mm:ss')): $text"
}
$bad = 0; $most = if ($Card) { 3 } else { 1 }  # percent of the pixels
foreach ($r in $results | Sort-Object App) {
  if ($r.Missing) { "NOT TESTED  $($r.App): there is no APK"; $bad++; continue }
  $notes = @(); $ok = $r.Code -eq 0
  for ($i = 1; $i -le $r.Shots; $i++) {
    $name = "$($r.App)-$i.png"; $here = "$Root/data/apps/$name"; $there = "$Expected/$name"
    if (-not (Test-Path $here)) { $notes += "picture $i missing"; $ok = $false; continue }
    Copy-Item $here $Out
    if (-not (Test-Path $there)) { $notes += "picture $i has nothing to be compared with"; continue }
    $n = [Pictures]::Different($here, $there); $far = [Pictures]::Far($here, $there, $r.Except)
    $notes += "picture $i differs in $n pixels, clearly in $('{0:n1}' -f $far)%"
    if ($n -lt 0 -or $far -gt $most) { $ok = $false; $notes += "THAT IS ANOTHER PICTURE"; Copy-Item $there "$Out/$($r.App)-$i-expected.png"
      foreach ($p in "$($r.App)-$i", "$($r.App)-$i-expected") { "PNG $p.png " + [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Out/$p.png")) } }
  }
  if ($r.Clock) {
    $wrong = Test-Time $r.Said $r.From $r.To
    $notes += if ($wrong) { $ok = $false; $wrong } else { 'it shows the time of Windows' }
    # (The check itself: an hour later it must not pass.)
    if (-not $wrong -and -not (Test-Time ($r.Said -replace '(?<=texts at )\d+', { [string]([long]$_.Value - 3600000) }) 0 ([long]::MaxValue))) { $ok = $false; $notes += 'THE CHECK OF THE TIME PASSES A WRONG TIME' }
  }
  '{0}  {1,-36} {2,5:n1} s  exit {3}  {4}' -f $(if ($ok) { 'PASS' } else { 'FAIL' }), $r.App, $r.Seconds, $r.Code, ($notes -join ', ')
  if ($ok) { continue }
  $bad++
  ($r.Err -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VD]/|hiddenapi|setting boot class path|not done|RippleDrawable|Aconfig|PackageParser: Unknown' } |
    Select-Object -First 60) -join "`n"
}
"$(@($lines).Count) apps in the list, $(@($results | Where-Object { -not $_.Missing }).Count) tested, $bad failed or not tested"
if ($bad) { exit 1 }
exit 0
