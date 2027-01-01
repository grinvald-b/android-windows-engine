# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs a list of apps on Windows, two at a time, and shows what each said and
# its pictures as base64 (for a log).  Lines are as in more_apps.txt; "known=<pattern>"
# is an end that is not the engine's fault, or a gap that the README tells about.
# It explains nothing if the app ended with another exit code than in "ends=<code|code>" (without that: 0).
#   more.ps1 <android-run.exe> <Android folder> <list> <folder with APKs> <where to put pictures> [-Part 2/4] [-Limit s]
# differ=1,2: pictures 1 and 2 must be different ones (a page was turned); changes=1,2: at least a
# little (a line was drawn); same=2,4: these not.  changes=1,2,0,400,120,220: outside of this area (x, y, width, height).
# said=<pattern>: must be in what the step "texts" told, so on the screen.
# logged=<pattern>: must be in the log; the lines that have it are shown.
# unlogged=<pattern>: must not be in the log of either opening.
# pick=<path in Android>: what the person chooses when the app asks for a file.
# file=<path in Android>:<pattern>: the app must have written that file, with this in it.  (A terminal says what
#   its programs gave to nobody but the eye; there they write it down too.)
#   {machine} in the pattern is what "uname -m" has to say: that of the code of this app.
# written=<path in Android> (a step): goes on when that file has something in it, so when a command has ended.
# -Twice: each app is opened a second time, with what it kept from the first.
# again=--pick=/data/sent/a.pdf: an option for that second time (here, what is chosen when it asks for a file).
#   Without "--" it is a step before its picture (again=wait=45000); its own pictures are <app>-x-again<n>.png,
#   and again=differ=1,2 is about those, and again=said=<pattern> about what it then tells to be on the screen.
# kept=2,3: what came into the first opening between pictures 2 and 3 (a line was drawn) is in the last
#   picture of the second one too, at the same place: it was saved.  kept=2,3,40,170,320,250: only what is in
#   this area (x, y, width, height) is what the person made; buttons beside it show other things then.
# An app whose pictures all are empty fails, whatever its exit code; one that hardly changes when
# it is touched is told apart from those that were really used.
# granted=<name>: the person has allowed this in the settings before (allfiles, notifications, ...).
# refused=<name>: the person has said no to it before, whatever an earlier line of the same app was given.
# nofile=<reason>: nobody may give us its APK; it is told as not tested, and is neither a success nor a failure.
# -Together 1 is for a list with the same app more than once, which on a phone too is open once.
param([string]$Exe, [string]$Root, [string]$List, [string]$Apks, [string]$Out, [string]$Part = '1/1', [int]$Limit = 150, [int]$Lines = 45, [int]$Together = 2, [switch]$Twice)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
# Modulo alone aliases invalid selections such as 0/2 to a real partition.
if (-not ($Part -match '^([1-9][0-9]*)/([1-9][0-9]*)$')) { throw "Invalid app partition $Part" }
$which = [int]$Matches[1]; $of = [int]$Matches[2]
if ($which -gt $of) { throw "Invalid app partition $Part" }
$at = 0
$mine = @(Get-Content -LiteralPath $List -Encoding utf8 -ErrorAction Stop | Where-Object { $_.Trim() } | Where-Object { $at++; ($at - $which) % $of -eq 0 })
if (-not $mine.Count) { throw "Empty app partition $Part" }
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out, $Apks, "$Root/data/apps", "$Root/data/system" | Out-Null
New-Item -ItemType File -Force "$Root/data/system/gl_debug" | Out-Null  # (complaints of OpenGL go to the log)
. "$PSScriptRoot/pictures.ps1"
. "$PSScriptRoot/judge.ps1"
. "$PSScriptRoot/job.ps1"
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }  # (aot.ps1 -Make)
$results = @($mine | ForEach-Object -ThrottleLimit $Together -Parallel {
  $app, $steps = $_.Trim() -split '\s+'
  $known = @($steps | Where-Object { $_ -like 'known=*' }) -replace '^known='
  $ends = @($steps | Where-Object { $_ -like 'ends=*' }) -replace '^ends='
  $absent = "$(@($steps) -like 'nofile=*' -replace '^nofile=')"
  $later = @(@($steps) -like 'again=*' -replace '^again=')
  $laterPairs = @($later -match '^(differ|changes|same)='); $laterMust = @($later -match '^said=') -replace '^said='; $later = @($later -notmatch '^(differ|changes|same|said)=')
  $first = @($later | Where-Object { $_ -notlike '--*' }); $later = @($later | Where-Object { $_ -like '--*' })
  $pairs = @(@($steps) -match '^(differ|changes|same|kept)='); $must = @(@($steps) -match '^said=') -replace '^said='; $logged = @(@($steps) -match '^logged=') -replace '^logged='; $never = @(@($steps) -match '^unlogged=') -replace '^unlogged='; $wrote = @(@($steps) -match '^file=') -replace '^file='
  $granted = @(@($steps) -match '^granted=') -replace '^granted='
  $refused = @(@($steps) -match '^refused=') -replace '^refused='
  $steps = @($steps | Where-Object { $_ -notmatch '^(known|ends|differ|changes|same|kept|again|said|logged|unlogged|file|granted|refused)=' })
  $Root = $using:Root; $word = "/data/apps/$app.apk"
  if ($app -like 'engine.*' -or $app -like '*:*') {  # (installed before; what comes after ":" is only for the names of the pictures)
    $word = $app -replace ':.*'; $app = $app -replace ':', '-'
    if (-not (Get-ChildItem "$Root/data/app/$word", "$Root/system/app/$word" -Recurse -Filter *.apk -ErrorAction Ignore)) {
      return [pscustomobject]@{ App = $app; Known = ''; Shots = 0; Explores = $false; Code = 'NOT TESTED'; Seconds = 0; Said = "$word is not installed"; Log = '' }
    }
  } elseif (Test-Path "$using:Apks/$app.apk") {
    Copy-Item "$using:Apks/$app.apk" "$Root/data/apps/"
  } elseif ($absent) {
    return [pscustomobject]@{ App = $app; Known = ''; Shots = 0; Explores = $false; Code = 'NOT TESTED'; Seconds = 0; Said = $absent -replace '\.', ' '; Log = ''; Absent = $true }
  } else {  # never a success: nobody has seen it run
    return [pscustomobject]@{ App = $app; Known = ''; Shots = 0; Explores = $false; Code = 'NOT TESTED'; Seconds = 0; Said = 'its APK was not downloaded'; Log = '' }
  }
  if ($granted -or $refused) {
    New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
    @($granted | ForEach-Object { "$_=true" }) + @($refused | ForEach-Object { "$_=false" }) | Out-File "$Root/data/system/permissions/$($app -replace '-.*')" -Encoding ascii
  }
  $first = @($first | ForEach-Object { if ($_ -like 'type=*') { $_ -replace '%', ' ' } else { $_ } })  # ("%" is a space there)
  $m = 0
  $first = @($first | ForEach-Object { if ($_ -eq 'shot') { $m++; "shot=/data/apps/$app-x-again$m.png" } else { $_ } })
  $options = @($steps | Where-Object { $_ -match '^(intent|pick)=' } | ForEach-Object { "--$_" })
  $steps = @($steps | Where-Object { $_ -notmatch '^(intent|pick)=' })
  $n = 0
  $steps = @($steps | ForEach-Object { if ($_ -eq 'shot') { $n++; "shot=/data/apps/$app-$n.png" } elseif ($_ -like "explore=*") { "${_}:/data/apps/$app-x" } elseif ($_ -like 'type=*') { $_ -replace '%', ' ' } else { $_ } }) + 'quit'
  $Exe = $using:Exe; $boot = $using:boot; $image = $using:image; $text = [scriptblock]::Create($using:reads)
  $open = { param($options, $steps, $most)
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot",
    "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main',
    '--verbose') + $options + $word + $steps | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $info.Environment['ANDROID_RUN_TIMEZONE'] = 'Asia/Jerusalem'
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $process = [Diagnostics.Process]::Start($info); $all = [Together]::new($process)
  $stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
  $ended = $process.WaitForExit($most * 1000)
  $memory = if ($ended) { 0 } else { [int]($process.PeakWorkingSet64 / 1MB) }
  $code = if ($ended) { $process.ExitCode }
  $all.End(); $process.WaitForExit(); $all.Dispose()  # (also what it opened beside itself)
  [pscustomobject]@{ Code = if ($ended) { $code } else { "too long, $memory MB" }
                     Seconds = $watch.Elapsed.TotalSeconds; Said = & $text $stdout; Log = & $text $stderr }
  }
  $one = & $open $options $steps $using:Limit
  # (At once: a later test may remove the app with all that it wrote.)
  $wrote = @($wrote | ForEach-Object {
    $path, $what = $_ -split ':', 2
    [pscustomobject]@{ Path = $path; What = $what; There = Test-Path "$Root$path"; Text = "$(if (Test-Path "$Root$path") { Get-Content "$Root$path" -Raw -Encoding utf8 })" }
  })
  # An app that starts itself again after its first screens is seen in full only now.
  $two = if ($using:Twice) { & $open $later ($first + @("shot=/data/apps/$app-again.png", "explore=$(if ("$known" -match 'open.again') { 25 } else { 5 }):/data/apps/$app-again-x", 'quit')) $using:Limit }
  [pscustomobject]@{ App = $app; Known = "$known"; Ends = if ($ends) { "$ends" } else { '0' }; Pairs = $pairs; LaterPairs = $laterPairs; LaterMust = $laterMust; Must = $must; Logged = $logged; Never = $never; Wrote = $wrote; Shots = $n; Explores = [bool]($steps -like 'explore=*'); Code = $one.Code; Seconds = $one.Seconds; Said = $one.Said; Log = $one.Log; Two = $two }
})
$bad = 0
function Get-Words($v) {
  (@(if ($v.Ok -and $v.Error) { 'PASS, BUT IT SHOWS AN ERROR' } elseif ($v.Ok) { 'PASS' } elseif ($v.Known) { "KNOWN, $($v.Pattern)" } else { "FAIL, $($v.Missing) pictures missing" }) +
    @(if ($v.Ok -and $v.Left) { 'back ended it' }) + $v.Wrong) -join ', '
}
# Whether two pictures are as different as they should be.
function Test-Pair($v, [string]$What, [string]$Names, [string]$One, [string]$Two, [int[]]$Except) {
  $far = [Pictures]::Far($One, $Two, $(if ($Except) { $Except }))
  $v.Wrong += "$Names differ in $('{0:n1}' -f $far)%"
  $so = switch ($What) { 'differ' { $far -gt 10 } 'changes' { $far -gt 0.1 } 'same' { $far -le 10 } }
  if (-not $so) { $v.Ok = $false; $v.Wrong += 'WHICH IS WRONG' }
}
# Whether one opening ran the code that it should, by the log of that opening alone.
function Test-Code($v, [string]$Kind, [string]$Name, [string]$Log) {
  $loaded = @(Get-Loaded $Name $Log)
  if (-not $loaded.Count) { $v.Wrong += "its $Kind code NOT TESTED: it loaded none" }
  elseif ("$loaded" -eq $Kind) { $v.Wrong += "ran its $Kind code" }
  else { $v.Ok = $false; $v.Wrong += "IT RAN $loaded CODE, NOT $Kind" }
}
function Get-Pictures([string]$Name) { @(Get-ChildItem "$Root/data/apps/$Name*.png" -ErrorAction Ignore | ForEach-Object FullName) }
# The test itself: what says FAIL, or has no picture, passes in no opening.
$right = [pscustomobject]@{ Code = 0; Said = "explored: 9 touches, 9 things, 9 screens"; Log = '' }
$unread = [Threading.Tasks.TaskCompletionSource[string]]::new(); $unread.SetException([OutOfMemoryException]::new('too long'))
$unread = & ([scriptblock]::Create($reads)) $unread.Task
$itself = @((Get-Verdict $right @() @() $true '').Ok, -not (Get-Verdict $right @("$Root/none.png") @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = "FAIL x`n$($right.Said)"; Log = '' }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = $right.Said; Log = 'the app shows nothing to touch' }) @() @() $true '').Ok,
  ($unread -match 'too long$' -and -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = $right.Said; Log = $unread }) @() @() $true '').Ok),
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $right.Said; Log = 'the app ended itself' }) @() @() $true '').Ok)
# An app that ended itself: used until then; too early, untouched, and after something else.
$end = "engine: 1 explore: place1`nengine: 2 explore: back`nthe app ended itself"; $far = 'explored so far: 9 touches, 9 things, 2 screens, nothing new here; back'
$itself += (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $far; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = ''; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $far -replace '9 touches, 9', '0 touches, 0'; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 137; Said = $far; Log = "$end`nengine: 3 explore: place2" }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 139; Said = $far; Log = $end }) @() @() $true '').Ok
# One that closed its last screen: after "back"; after "back" somewhere else and then without it; by itself.
$end = "engine: 1 explore: place1`nengine: 2 explore: back`nengine: 3 finish a.Main"
$itself += (Get-Verdict ([pscustomobject]@{ Code = 0; Said = $far; Log = $end }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = $far; Log = "$end`nengine: 4 explore: place2`nengine: 5 finish a.Main" }) @() @() $true '').Ok,
  -not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = ''; Log = "engine: 1 explore: place1`nengine: 3 finish a.Main" }) @() @() $true '').Ok
# What is known explains an end as it always is, and neither a crash, nor a step that failed, nor another log.
$some = foreach ($one in @(0, '', '0'), @(1, '', '1'), @(139, '', '0'), @(1, '', '0'), @('too long, 9 MB', '', '0'), @(0, 'FAIL x', '0')) {
  (Get-Verdict ([pscustomobject]@{ Code = $one[0]; Said = $one[1]; Log = 'E/x: Failed to y' }) @("$Root/none.png") @() $false 'Failed.to.y' $one[2]).Known
}
$itself += ("$some" -eq 'True True False False False False'), (-not (Get-Verdict ([pscustomobject]@{ Code = 0; Said = ''; Log = '' }) @("$Root/none.png") @() $false 'Failed.to.y').Known)
# A line that was kept, and one that was lost.
$some = foreach ($line in 0, 1, 2) {
  $b = [Drawing.Bitmap]::new(40, 40); $g = [Drawing.Graphics]::FromImage($b); $g.Clear([Drawing.Color]::White)
  if ($line) { $g.FillRectangle([Drawing.Brushes]::Black, 5, 5, 20, 3) }
  if ($line -eq 2) { $g.FillRectangle([Drawing.Brushes]::Black, 30, 30, 8, 8) }
  $g.Dispose(); $b.Save("$Out/itself-$line.png"); $b.Dispose(); "$Out/itself-$line.png"
}
$itself += ([Pictures]::Kept($some[0], $some[1], $some[1], $null) -eq 100), ([Pictures]::Kept($some[0], $some[1], $some[0], $null) -eq 0), ([Pictures]::Kept($some[0], $some[0], $some[0], $null) -eq 0)
# (The line is at 5 to 24, 5 to 7; the third one also has a button at 30, 30.)
$itself += ([Pictures]::Kept($some[0], $some[2], $some[1], $null) -lt 60), ([Pictures]::Kept($some[0], $some[2], $some[1], @(0, 0, 28, 28)) -eq 100),
  ([Pictures]::Kept($some[0], $some[2], $some[0], @(0, 0, 28, 28)) -eq 0), ([Pictures]::Kept($some[0], $some[2], $some[1], @(0, 10, 28, 18)) -eq 0)
# A picture that is there, one that ends in the middle, one that is not there.
[IO.File]::WriteAllBytes("$Out/itself-half.png", [IO.File]::ReadAllBytes($some[0])[0..60])
$itself += (Test-Picture $some[0]), (-not (Test-Picture "$Out/itself-half.png")), (-not (Test-Picture "$Out/itself-none.png"))
$half = Get-Verdict ([pscustomobject]@{ Code = 0; Said = ''; Log = '' }) @("$Out/itself-half.png") @() $false ''
$itself += (-not $half.Ok), ($half.Missing -eq 1), ("$($half.Wrong)" -match '1 PICTURES ARE NOT WHOLE')
Remove-Item ($some + "$Out/itself-half.png")
# One that hardly changes, whatever the number of touches; too short to tell; one that changes.
$itself += ((Get-Doubt @() 'explored: 32 touches, 4 things, 2 screens in 20 seconds') -eq 'STILL'), (-not (Get-Doubt @() 'explored: 9 touches, 4 things, 1 screens in 5 seconds')),
  (-not (Get-Doubt @() 'explored: 50 touches, 40 things, 3 screens in 20 seconds'))
$itself += (Test-Text 'fr' '^fr$'), (-not (Test-Text $null 'fr')), (Test-Text $null '^$')
if ($itself -contains $false) { $bad++; "FAIL  the judgement itself: $itself" }
$itself = Test-Together
if (-not $itself) { $bad++; 'FAIL  the end of a program with all that it started' }
# Which code an app loaded: translated, its own kind, that of another app, and what did not load.
$some = "D/nativeloader: Load /data/app/a.b/1/lib/arm64/libx.so using class loader ns clns-1 (caller=/data/app/a.b/my1/base.apk): ok`n"
$itself = @(
  ("$(Get-Loaded 'a.b' $some)" -eq 'arm64-v8a')
  ("$(Get-Loaded 'a.b' ($some -replace 'lib/arm64/'))" -eq 'x86_64')
  ("$(Get-Loaded 'a.b' ($some -replace 'app/a.b/1/lib/arm64', 'app/a.b/my1/base.apk!/lib/arm64-v8a'))" -eq 'arm64-v8a')
  (@(Get-Loaded 'a.b' ($some + ($some -replace 'lib/arm64/'))).Count -eq 2)
  -not (Get-Loaded 'b' $some)
  -not (Get-Loaded 'a.b' ($some -replace ': ok', ': dlopen failed')))
# Two openings of which only one loaded it, in both orders, and one that ran other code.
foreach ($logs in @($some, ''), @('', $some)) {
  $each = @(foreach ($log in $logs) { $v = [pscustomobject]@{ Ok = $true; Wrong = @() }; Test-Code $v 'arm64-v8a' 'a.b' $log; $v })
  $itself += $each[0].Ok -and $each[1].Ok
  foreach ($i in 0, 1) { $itself += $each[$i].Wrong[0] -match $(if ($logs[$i]) { '^ran its arm64' } else { 'NOT TESTED' }) }
}
$v = [pscustomobject]@{ Ok = $true; Wrong = @() }; Test-Code $v 'x86_64' 'a.b' $some
$itself += -not $v.Ok -and $v.Wrong[0] -match '^IT RAN arm64-v8a CODE, NOT x86_64$'
if ($itself -contains $false) { $bad++; "FAIL  the judgement of the code that was loaded: $itself" }
# Libraries of an installation: whole ones, and one that is cut short, one with another byte and one that is missing.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$some = Join-Path $Out itself-root; New-Item -ItemType Directory -Force "$some/data/app/a.b/1", "$some/data/app/a.b/1/lib/arm64" | Out-Null
'1' | Out-File "$some/data/app/a.b/current"
$zip = [IO.Compression.ZipFile]::Open("$some/data/app/a.b/1/base.apk", 'Create')
$w = $zip.CreateEntry('classes.dex').Open(); $w.Write([byte[]]::new(5000), 0, 5000); $w.Dispose()  # (no library, so nobody misses it)
foreach ($n in 1..4) { $w = $zip.CreateEntry("lib/arm64-v8a/lib$n.so").Open(); $w.Write([byte[]]::new(5000), 0, 5000); $w.Dispose(); [IO.File]::WriteAllBytes("$some/data/app/a.b/1/lib/arm64/lib$n.so", [byte[]]::new(5000)) }
$zip.Dispose()
$itself = @(-not (Get-Unlike $some 'a.b'))
[IO.File]::WriteAllBytes("$some/data/app/a.b/1/lib/arm64/lib2.so", [byte[]]::new(100))
$other = [byte[]]::new(5000); $other[4000] = 1; [IO.File]::WriteAllBytes("$some/data/app/a.b/1/lib/arm64/lib3.so", $other)
Remove-Item "$some/data/app/a.b/1/lib/arm64/lib4.so"
$itself += (@(Get-Unlike $some 'a.b') -join '; ') -eq 'lib2.so has 100 bytes, not 5000; lib3.so has other bytes; lib4.so is not there'
if ($itself -contains $false) { $bad++; "FAIL  the judgement of the libraries of an installation: $itself $(Get-Unlike $some 'a.b')" }
Remove-Item -Recurse $some
foreach ($r in $results | Sort-Object App) {
  if ($r.PSObject.Properties['Absent']) { "######## $($r.App): NOT TESTED, $($r.Said)"; continue }
  $files = @(for ($i = 1; $i -le $r.Shots; $i++) { "$Root/data/apps/$($r.App)-$i.png" })
  $v = Get-Verdict $r $files (Get-Pictures "$($r.App)-x") $r.Explores $r.Known $r.Ends
  if (-not $v.Missing) { foreach ($pair in $r.Pairs) {
    $what, $one, $two, $area = $pair -split '[=,]', 4
    if ($what -eq 'kept') {
      $last = "$Root/data/apps/$($r.App)-again.png"
      $kept = if (Test-Picture $last) { [Pictures]::Kept($files[$one - 1], $files[$two - 1], $last, $(if ($area) { [int[]]($area -split ',') })) } else { 0 }
      $v.Wrong += "$('{0:n0}' -f $kept)% of what was made is there after opening it again"
      if ($kept -lt 80) { $v.Ok = $false; $v.Wrong += 'WHICH IS WRONG' }
      continue
    }
    Test-Pair $v $what "pictures $one and $two" $files[$one - 1] $files[$two - 1] $(if ($area) { [int[]]($area -split ',') })
  } }
  # Whether the code that ran is what this test is about.
  $word = $r.App -replace "-.*"
  $kind = if ($r.Code -eq 'NOT TESTED') { '' } else { Get-Kind $Root $word }
  if ($kind) {
    Test-Code $v $kind $word $r.Log
  }
  $machine = if ($kind -eq 'arm64-v8a') { 'aarch64' } else { 'x86_64' }
  $other = $false  # something that what is known does not explain
  foreach ($one in $r.Must) { if ($r.Said -notmatch $one) { $v.Ok = $false; $v.Wrong += "IT DOES NOT SAY $one" } }
  foreach ($one in $r.Wrote) {
    $what = $one.What.Replace('{machine}', $machine)
    $v.Wrong += if (-not $one.There) { "THERE IS NO $($one.Path)" } elseif ($one.Text.Trim()) { "$($one.Path) has " + ($one.Text.Trim() -replace '\s+', ' ') } else { "$($one.Path) is empty" }
    if (-not $one.There) { $v.Ok = $false; $other = $true } elseif (-not (Test-Text $one.Text $what)) { $v.Ok = $false; $other = $true; $v.Wrong += "WHICH IS NOT $what" }
  }
  $shown = @(foreach ($one in $r.Logged) {
    $told = @($r.Log -split "`n" | Where-Object { $_ -match $one })
    if (-not $told.Count) { $v.Ok = $false; $other = $true; $v.Wrong += "ITS LOG HAS NO $one" }
    $told | Select-Object -First 25 | ForEach-Object { '  ' + $_.Substring(0, [Math]::Min(200, $_.Length)) }
  })
  foreach ($one in $r.Never) {
    $told = @("$($r.Log)`n$(if ($r.Two) { $r.Two.Log })" -split "`n" | Where-Object { $_ -match $one })
    if ($told.Count) { $v.Ok = $false; $other = $true; $v.Wrong += "ITS LOG HAS $one"; $told | Select-Object -First 5 | ForEach-Object { $shown += '  ' + $_.Substring(0, [Math]::Min(200, $_.Length)) } }
  }
  # What the step "web" found.
  $shown += @($r.Log -split "`n" | Where-Object { $_ -match '^engine: \d+ web page: ' } | ForEach-Object { '  ' + $_.Substring(0, [Math]::Min(3000, $_.Length)) })
  $v.Known = -not $v.Ok -and -not $other -and (Test-Known $r $r.Known $r.Ends)  # (also when it is the pictures that say so)
  $ok = $v.Ok; $known = $v.Known
  if (-not $ok -and -not $known) { $bad++ }
  '######## {0}: exit {1}  {2:n1} s  {3}' -f $r.App, $r.Code, $r.Seconds, (Get-Words $v)
  $shown
  ($r.Said -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch 'not done' } | ForEach-Object { $_.Substring(0, [Math]::Min($(if ($_ -match '^(texts at|memory |before|  (animator|queue|draws|largest:)) ') { 700 } else { 300 }), $_.Length)) } | Select-Object -First $Lines) -join "`n"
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
  if (-not $ok) {  # what the app and Android say to nobody in particular
    '==== the last it said, all of it'
    (@($r.Log -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch 'hiddenapi|not done|mediametrics' }) | Select-Object -Last $(if ($r.Log -match "engine: \d+ thread ") { 900 } else { 160 }) |
      ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) }) -join "`n"
  }
  if (-not $ok -and $log.Count -gt $Lines) {
    $rest = @($log | Select-Object -Skip $Lines)
    if ($rest.Count -gt 100) {
      '... only errors'
      ($rest[0..($rest.Count - 101)] | Where-Object { $_ -match '^[EF]/|Exception|Caused by|error|JNI|Abort' } | Select-Object -Last 60) -join "`n"
    }
    '...'; ($rest | Select-Object -Last 100) -join "`n"
  }

  if ($r.Two) {
    $w = Get-Verdict $r.Two @("$Root/data/apps/$($r.App)-again.png") (Get-Pictures "$($r.App)-again-x") $true $r.Known $r.Ends
    foreach ($pair in $r.LaterPairs) {
      $what, $one, $two = $pair -split '[=,]'
      $both = @($one, $two | ForEach-Object { "$Root/data/apps/$($r.App)-x-again$_.png" })
      if ((Test-Path $both[0]) -and (Test-Path $both[1])) { Test-Pair $w $what "its pictures $one and $two" $both[0] $both[1] }
      else { $w.Ok = $false; $w.Wrong += "ITS PICTURES $one AND $two ARE MISSING" }
    }
    foreach ($one in $r.LaterMust) { if ($r.Two.Said -notmatch $one) { $w.Ok = $false; $w.Wrong += "IT DOES NOT SAY $one" } else { $w.Wrong += "it says $one" } }
    if ($kind) { Test-Code $w $kind $word $r.Two.Log }
    "######## $($r.App), the second time: exit $($r.Two.Code)  $('{0:n1}' -f $r.Two.Seconds) s  $(Get-Words $w)"
    $r.Two.Said -split "`n" | Where-Object { $_ -match '^((explored|shows an error): |FAIL |the film plays |texts at |memory |before |moves: |  (animator|queue|draws|is placed) )' } | ForEach-Object { $_.Substring(0, [Math]::Min(700, $_.Length)) }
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
# What the engine leaves out, by how many of these apps ask for it: this says what to make next.
$left = @{}
foreach ($r in $results) {
  "$($r.Log)`n$(if ($r.Two) { $r.Two.Log })" -split "`n" | ForEach-Object { if ($_ -match '^engine: not done: (\S+)') { $Matches[1] } } | Sort-Object -Unique | ForEach-Object { $left[$_] += @($r.App) }
}
$left.GetEnumerator() | Sort-Object { -$_.Value.Count }, Name | ForEach-Object { "NOTDONE $($_.Value.Count) $($_.Name) $(($_.Value | Select-Object -First 3) -join ' ')" }
$absent = @($results | Where-Object Code -eq 'NOT TESTED').Count
"$(@($mine).Count) apps in the list, $(@($results).Count - $absent) tested, $absent not tested, $bad failed or not tested"
if (@($results).Count -ne @($mine).Count) { 'some apps have no result'; exit 1 }
if ($bad) { exit 1 }
exit 0
