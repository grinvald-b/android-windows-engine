# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs a list of apps on Windows, two at a time, and shows what each said and
# its pictures as base64 (for a log).  Lines are as in more_apps.txt; "known=<pattern>"
# is an end that is not the engine's fault, or a gap that the README tells about.
#   more.ps1 <android-run.exe> <Android folder> <list> <folder with APKs> <where to put pictures> [-Part 2/4] [-Limit s]
# differ=1,2: pictures 1 and 2 must be different ones (a page was turned); changes=1,2: at least a
# little (a line was drawn); same=2,4: these not.
# said=<pattern>: must be in what the step "texts" told, so on the screen.
# -Twice: each app is opened a second time, with what it kept from the first.
# again=--pick=/data/sent/a.pdf: an option for that second time (here, what is chosen when it asks for a file).
#   Without "--" it is a step before its picture (again=wait=45000); its own pictures are <app>-x-again<n>.png.
# kept=2,3: what came into the first opening between pictures 2 and 3 (a line was drawn) is in the last
#   picture of the second one too, at the same place: it was saved.
# An app whose pictures all are empty fails, whatever its exit code; one that hardly changes when
# it is touched is told apart from those that were really used.
# -Together 1 is for a list with the same app more than once, which on a phone too is open once.
param([string]$Exe, [string]$Root, [string]$List, [string]$Apks, [string]$Out, [string]$Part = '1/1', [int]$Limit = 150, [int]$Lines = 45, [int]$Together = 2, [switch]$Twice)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out, $Apks, "$Root/data/apps", "$Root/data/system" | Out-Null
New-Item -ItemType File -Force "$Root/data/system/gl_debug" | Out-Null  # (complaints of OpenGL go to the log)
. "$PSScriptRoot/pictures.ps1"
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }  # (aot.ps1 -Make)
$which, $of = $Part -split '/' | ForEach-Object { [int]$_ }
$at = 0
$mine = Get-Content $List -Encoding utf8 | Where-Object { $_.Trim() } | Where-Object { $at++; ($at - $which) % $of -eq 0 }
$results = $mine | ForEach-Object -ThrottleLimit $Together -Parallel {
  $app, $steps = $_.Trim() -split '\s+'
  $known = @($steps | Where-Object { $_ -like 'known=*' }) -replace '^known='
  $later = @(@($steps) -like 'again=*' -replace '^again=')
  $first = @($later | Where-Object { $_ -notlike '--*' }); $later = @($later | Where-Object { $_ -like '--*' })
  $pairs = @(@($steps) -match '^(differ|changes|same|kept)='); $must = @(@($steps) -match '^said=') -replace '^said='
  $steps = @($steps | Where-Object { $_ -notmatch '^(known|differ|changes|same|kept|again|said)=' })
  $Root = $using:Root; $word = "/data/apps/$app.apk"
  if ($app -like 'engine.*' -or $app -like '*:*') {  # (installed before; what comes after ":" is only for the names of the pictures)
    $word = $app -replace ':.*'; $app = $app -replace ':', '-'
  } elseif (Test-Path "$using:Apks/$app.apk") {
    Copy-Item "$using:Apks/$app.apk" "$Root/data/apps/"
  } else {  # never a success: nobody has seen it run
    return [pscustomobject]@{ App = $app; Known = ''; Shots = 0; Explores = $false; Code = 'NOT TESTED'; Seconds = 0; Said = 'its APK was not downloaded'; Log = '' }
  }
  $m = 0
  $first = @($first | ForEach-Object { if ($_ -eq 'shot') { $m++; "shot=/data/apps/$app-x-again$m.png" } else { $_ } })
  $options = @($steps | Where-Object { $_ -like 'intent=*' } | ForEach-Object { "--$_" })
  $steps = @($steps | Where-Object { $_ -notlike 'intent=*' })
  $n = 0
  $steps = @($steps | ForEach-Object { if ($_ -eq 'shot') { $n++; "shot=/data/apps/$app-$n.png" } elseif ($_ -like "explore=*") { "${_}:/data/apps/$app-x" } else { $_ } }) + 'quit'
  $Exe = $using:Exe; $boot = $using:boot; $image = $using:image; $Together = $using:Together
  $open = { param($options, $steps, $most)
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot",
    "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', 'engine.Main',
    '--verbose') + $options + $word + $steps | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $info.Environment['ANDROID_RUN_TIMEZONE'] = 'Asia/Jerusalem'
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $process = [Diagnostics.Process]::Start($info)
  $stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
  $ended = $process.WaitForExit($most * 1000)
  $memory = if ($ended) { 0 } else { [int]($process.PeakWorkingSet64 / 1MB) }
  if (-not $ended) { $process.Kill(); $process.WaitForExit() }
  if ($Together -eq 1) { Get-Process android-run -ErrorAction Ignore | Stop-Process -Force }  # (what it opened beside itself)
  [pscustomobject]@{ Code = if ($ended) { $process.ExitCode } else { "too long, $memory MB" }
                     Seconds = $watch.Elapsed.TotalSeconds; Said = $stdout.Result; Log = $stderr.Result }
  }
  $one = & $open $options $steps $using:Limit
  # An app that starts itself again after its first screens is seen in full only now.
  $two = if ($using:Twice) { & $open $later ($first + @("shot=/data/apps/$app-again.png", "explore=$(if ("$known" -match 'open.again') { 25 } else { 5 }):/data/apps/$app-again-x", 'quit')) 150 }
  [pscustomobject]@{ App = $app; Known = "$known"; Pairs = $pairs; Must = $must; Shots = $n; Explores = [bool]($steps -like 'explore=*'); Code = $one.Code; Seconds = $one.Seconds; Said = $one.Said; Log = $one.Log; Two = $two }
}
$bad = 0
# What pictures and touches say about an app that did not stop by itself: nothing, or what is wrong.
function Get-Doubt([string[]]$Pictures, [string]$Said) {
  $there = @($Pictures | Where-Object { Test-Path $_ })
  if ($there.Count -and -not @($there | Where-Object { -not [Pictures]::Empty($_) }).Count) { return 'EMPTY' }
  if ($Said -match '(?m)^explored: (\d+) touches, \d+ things, (\d+) screens' -and [int]$Matches[1] -ge 40 -and [int]$Matches[2] -le 2) { return 'STILL' }
}
# How one opening of an app went, the first as the second: all that has to be true is here.
#   $Files: pictures that must be there; $Touched: those that were taken while it was touched
function Get-Verdict($Run, [string[]]$Files, [string[]]$Touched, [bool]$Explores, [string]$Known) {
  $missing = @($Files | Where-Object { -not (Test-Path $_) }).Count
  # Games end their own process when "back" leaves their last screen, as System.exit does in others.  That is
  # an end like others only if they were used until then: before each "back" it is told what was done (Explore.java).
  $acts = @($Run.Log -split "`n" | Where-Object { $_ -match 'engine: \S+ explore: ' }); $backs = @($acts -match 'explore: back').Count
  $told = @($Run.Said -split "`n" | Where-Object { $_ -match '^explored so far: [1-9]\d* touches, [1-9]\d* things, .*; back\s*$' }).Count
  $left = $Run.Code -eq 137 -and $Run.Log -match 'the app ended itself' -and $acts[-1] -match 'explore: back' -and $told -eq $backs
  $doubt = Get-Doubt @(@($Files) + @($Touched) | Where-Object { $_ }) $Run.Said
  $ok = ($Run.Code -eq 0 -or $left) -and -not $missing -and $Run.Said -notmatch '(?m)^FAIL ' -and $Run.Log -notmatch 'shows nothing to touch' -and
    (-not $Explores -or $left -or $Run.Said -match '(?m)^explored: ') -and $doubt -ne 'EMPTY'
  $wrong = @(if ($doubt -eq 'EMPTY') { 'ITS PICTURES ARE EMPTY' } elseif ($ok -and $doubt -eq 'STILL') { 'BUT IT HARDLY CHANGES: LOOK AT IT' })
  [pscustomobject]@{ Ok = $ok; Missing = $missing; Left = $left; Wrong = $wrong; Known = -not $ok -and $Known -and $Run.Log -match $Known; Pattern = $Known
    Error = $Run.Said -match '(?m)^shows an error: ' }
}
function Get-Words($v) {
  (@(if ($v.Ok -and $v.Error) { 'PASS, BUT IT SHOWS AN ERROR' } elseif ($v.Ok) { 'PASS' } elseif ($v.Known) { "KNOWN, $($v.Pattern)" } else { "FAIL, $($v.Missing) pictures missing" }) +
    @(if ($v.Ok -and $v.Left) { 'back ended it' }) + $v.Wrong) -join ', '
}
function Get-Pictures([string]$Name) { @(Get-ChildItem "$Root/data/apps/$Name*.png" -ErrorAction Ignore | ForEach-Object FullName) }
# The test itself: what says FAIL, or has no picture, passes in no opening.
$right = [pscustomobject]@{ Code = 0; Said = "explored: 9 touches, 9 things, 9 screens"; Log = '' }
$itself = @((Get-Verdict $right @() @() $true '').Ok, -not (Get-Verdict $right @("$Root/none.png") @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = "FAIL x`n$($right.Said)"; Log = '' }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = $right.Said; Log = 'the app shows nothing to touch' }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $right.Said; Log = 'the app ended itself' }) @() @() $true '').Ok)
# An app that ended itself: used until then; too early, untouched, and after something else.
$end = "engine: 1 explore: place1`nengine: 2 explore: back`nthe app ended itself"; $far = 'explored so far: 9 touches, 9 things, 2 screens, nothing new here; back'
$itself += (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $far; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = ''; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $far -replace '9 touches, 9', '0 touches, 0'; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $far; Log = "$end`nengine: 3 explore: place2" }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 139; Said = $far; Log = $end }) @() @() $true '').Ok
# A line that was kept, and one that was lost.
$some = foreach ($line in 0, 1) {
  $b = [Drawing.Bitmap]::new(40, 40); $g = [Drawing.Graphics]::FromImage($b); $g.Clear([Drawing.Color]::White)
  if ($line) { $g.FillRectangle([Drawing.Brushes]::Black, 5, 5, 20, 3) }
  $g.Dispose(); $b.Save("$Out/itself-$line.png"); $b.Dispose(); "$Out/itself-$line.png"
}
$itself += ([Pictures]::Kept($some[0], $some[1], $some[1]) -eq 100), ([Pictures]::Kept($some[0], $some[1], $some[0]) -eq 0), ([Pictures]::Kept($some[0], $some[0], $some[0]) -eq 0)
Remove-Item $some
if ($itself -contains $false) { $bad++; "FAIL  the judgement itself: $itself" }
foreach ($r in $results | Sort-Object App) {
  $files = @(for ($i = 1; $i -le $r.Shots; $i++) { "$Root/data/apps/$($r.App)-$i.png" })
  $v = Get-Verdict $r $files (Get-Pictures "$($r.App)-x") $r.Explores $r.Known
  if (-not $v.Missing) { foreach ($pair in $r.Pairs) {
    $what, $one, $two = $pair -split '[=,]'
    if ($what -eq 'kept') {
      $last = "$Root/data/apps/$($r.App)-again.png"
      $kept = if (Test-Path $last) { [Pictures]::Kept($files[$one - 1], $files[$two - 1], $last) } else { 0 }
      $v.Wrong += "$('{0:n0}' -f $kept)% of what was made is there after opening it again"
      if ($kept -lt 80) { $v.Ok = $false; $v.Wrong += 'WHICH IS WRONG' }
      continue
    }
    $far = [Pictures]::Far($files[$one - 1], $files[$two - 1], $null)
    $v.Wrong += "pictures $one and $two differ in $('{0:n1}' -f $far)%"
    $so = switch ($what) { 'differ' { $far -gt 10 } 'changes' { $far -gt 0.1 } 'same' { $far -le 10 } }
    if (-not $so) { $v.Ok = $false; $v.Wrong += 'WHICH IS WRONG' }
  } }
  foreach ($one in $r.Must) { if ($r.Said -notmatch $one) { $v.Ok = $false; $v.Wrong += "IT DOES NOT SAY $one" } }
  $ok = $v.Ok; $known = $v.Known
  if (-not $ok -and -not $known) { $bad++ }
  '######## {0}: exit {1}  {2:n1} s  {3}' -f $r.App, $r.Code, $r.Seconds, (Get-Words $v)
  ($r.Said -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch 'not done' } | ForEach-Object { $_.Substring(0, [Math]::Min(300, $_.Length)) } | Select-Object -First $Lines) -join "`n"
  '==== log'
  # A crash is told at the end, and the reason before it.
  $log = @($r.Log -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI][/ ]|hiddenapi|engine: \S+ explore|setting boot class path|not done|RippleDrawable|Aconfig|PackageParser: Unknown|FeatureFlagsImplExport|OverlayConfig|ServiceSingleton|registerForNotif' } |
    ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) })
  ($log | Select-Object -First $Lines) -join "`n"
  if ($r.Log -match 'shows nothing to touch') { '==== all it said'; (@($r.Log -split "`n" | Where-Object { $_ -notmatch 'hiddenapi|not done|^\s+at |explore ' }) | Select-Object -First 400) -join "`n" }
  $walk = @($r.Log -split "`n" | Where-Object { $_ -match "engine: \S+ explore" })
  $all = $r.Log -split "`n"; $hang = [Array]::FindIndex([string[]]$all, [Predicate[string]] { $args[0] -match 'the app does not answer|shows nothing to touch' })
  if ($hang -ge 0) { '==== where it stands'; ($all | Select-Object -Skip $hang -First 900) -join "`n" }
  if (-not $ok -and $walk.Count) { "==== the last touches"; ($walk | Select-Object -Last 12) -join "`n" }
  if (-not $ok -and $log.Count -gt $Lines) {
    $rest = @($log | Select-Object -Skip $Lines)
    if ($rest.Count -gt 100) {
      '... only errors'
      ($rest[0..($rest.Count - 101)] | Where-Object { $_ -match '^[EF]/|Exception|Caused by|error|JNI|Abort' } | Select-Object -Last 60) -join "`n"
    }
    '...'; ($rest | Select-Object -Last 100) -join "`n"
  }

  if ($r.Two) {
    $w = Get-Verdict $r.Two @("$Root/data/apps/$($r.App)-again.png") (Get-Pictures "$($r.App)-again-x") $true $r.Known
    "######## $($r.App), the second time: exit $($r.Two.Code)  $('{0:n1}' -f $r.Two.Seconds) s  $(Get-Words $w)"
    $r.Two.Said -split "`n" | Where-Object { $_ -match '^((explored|shows an error): |FAIL )' }
    if (-not $w.Ok -and -not $w.Known) {
      if ($ok -or $known) { $bad++ }
      @($r.Two.Log -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI][/ ]|hiddenapi|not done|setting boot class path' } | ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) }) | Select-Object -Last 90
    }
    $files += "$Root/data/apps/$($r.App)-again.png"
  }
  $files += @(Get-ChildItem "$Root/data/apps/$($r.App)-x*.png", "$Root/data/apps/$($r.App)-again-x*.png" -ErrorAction Ignore | ForEach-Object FullName)
  foreach ($file in $files | Where-Object { Test-Path $_ }) {
    Copy-Item $file $Out
    "PNG pictures/$(Split-Path $file -Leaf) " + [Convert]::ToBase64String([IO.File]::ReadAllBytes($file))
  }
}
$absent = @($results | Where-Object Code -eq 'NOT TESTED').Count
"$(@($mine).Count) apps in the list, $(@($results).Count - $absent) tested, $absent not tested, $bad failed or not tested"
if (@($results).Count -ne @($mine).Count) { 'some apps have no result'; exit 1 }
if ($bad) { exit 1 }
exit 0
