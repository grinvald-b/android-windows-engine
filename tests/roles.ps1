# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Real apps that do something for the whole phone: a wallpaper that moves (wall), a keyboard on the screen (keys),
# widgets (card), and those that read notifications (hear).  Each is installed, chosen by the person in the settings or
# on the home screen, looked at, and removed before the next one.  The apps: roles_apps.txt.
#   roles.ps1 <android-run.exe> <Android folder> <folder with APKs> <where to put pictures> [-Part 1/2]
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Out, [string]$Part = '1/1')
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
. "$PSScriptRoot/pictures.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $Apks = Resolve-Path $Apks
New-Item -ItemType Directory -Force $Out, "$Root/data/apps", "$Root/data/sent" | Out-Null; $Out = Resolve-Path $Out
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
$notes = "$Out/notes"; New-Item -ItemType Directory -Force $notes | Out-Null; $env:ANDROID_RUN_NOTES = "$(Resolve-Path $notes)"
$settings = "$Root/data/system/settings.txt"
$before = @(Get-Process android-run -ErrorAction Ignore | ForEach-Object Id)
function Start-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $info.RedirectStandardOutput = $true
  $info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Log = $p.StandardError.ReadToEndAsync(); Said = $p.StandardOutput.ReadToEndAsync() }
}
function Wait-App($App, [int]$Seconds) {
  if (-not $App.Process.WaitForExit($Seconds * 1000)) { $App.Process.Kill($true); $App.Process.WaitForExit() }
  $script:log += "$($App.Log.Result)"; "$($App.Said.Result)"
}
function Wait-For([int]$Seconds, [scriptblock]$What) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { $it = & $What; if ($it) { return $it }; Start-Sleep -Milliseconds 200 }
}
function Get-Window([int]$Id) { $w = [W]::Own('AndroidEngineWindow', $Id); if ($w -ne [IntPtr]::Zero) { $w } }
function Get-All { @(Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $before } | ForEach-Object { Get-Window $_.Id }) }
# (A new phone has no such file yet.)
function Get-Kept { if (Test-Path $settings) { [IO.File]::ReadAllText($settings) } else { "" } }
function Stop-All { Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $before } | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1 }
# What is written in a window, each time that a step asked for it.
function Get-Lines([string]$Said) { foreach ($line in $Said -split "`n" -match '^texts at \d+: ') { , @(($line -replace '^texts at \d+: ').Trim() -split ' ?\|(?: |$)' | ForEach-Object Trim | Where-Object { $_ }) } }
function ConvertTo-Step([string]$Words) { $Words -replace ' ', '_' }
# How much of two pictures of the same size is not the same, in percent.
function Get-Change([string]$One, [string]$Two) {
  if (-not (Test-Path $One) -or -not (Test-Path $Two)) { return -1 }
  $a = [Drawing.Bitmap]::new($One); $b = [Drawing.Bitmap]::new($Two); $n = $other = 0
  try {
    if ($a.Width -ne $b.Width -or $a.Height -ne $b.Height) { return -1 }
    for ($x = 0; $x -lt $a.Width; $x += 5) { for ($y = 0; $y -lt $a.Height; $y += 5) { $n++; if ($a.GetPixel($x, $y) -ne $b.GetPixel($x, $y)) { $other++ } } }
  } finally { $a.Dispose(); $b.Dispose() }
  [Math]::Round(100 * $other / $n, 1)
}
# (An app in its box may write in /data/sent.)
function Get-Shots([string]$Name) { Get-ChildItem "$Root/data", "$Root/data/sent" -Filter "$Name*.png" | ForEach-Object { Move-Item -Force $_.FullName $Out } }
function Open-Settings([string]$Action, [string[]]$Steps, [int]$Seconds) {
  $run = Start-App (@('--window', "--intent=intent:#Intent;action=$Action;component=engine.home/.SettingsActivity;end", 'engine.home', 'wait=4000') + $Steps + 'quit')
  Wait-App $run $Seconds
}
# ---- a wallpaper
function Test-Wall([string]$App, [string]$Name) {
  $list = '--window', '--intent=intent:#Intent;component=engine.home/.LiveActivity;end', 'engine.home', 'wait=4000'
  $lines = @(Get-Lines (Wait-App (Start-App ($list + 'texts', 'quit')) 40))[0]
  # (The way back, the name of the page, and then two lines for each: what it is called, and its app.)
  $labels = @(for ($i = 2; $i + 1 -lt $lines.Count; $i += 2) { if ($lines[$i + 1] -ne 'Checks') { $lines[$i] } })
  "  wallpapers: $($lines -join ' | ')"
  if (-not $labels) { 'FAIL no wallpaper in the list'; return }
  $label = $labels[0]
  $run = Start-App ($list + "press=$(ConvertTo-Step $label)", 'wait=20000', "shot=/data/$Name-look.png", 'press=קביעה_כטפט', 'wait=2500', 'quit')
  $w = Wait-For 30 { Get-Window $run.Process.Id }; if ($w) { [void](Set-Front $w) }
  [void](Wait-App $run 70); Get-Shots $Name
  if ((Get-Kept) -notmatch "engine_wall\tl\S*$([regex]::Escape($App))") { 'FAIL it is not chosen' }
  Stop-All
  $run = Start-App '--window', 'engine.home', 'wait=30000', 'quit'; $w = Wait-For 30 { Get-Window $run.Process.Id }
  if ($w) { [void](Set-Front $w); Start-Sleep -Seconds 20; Save (Get-Picture $w) "$Name-home1"; Start-Sleep -Seconds 2; Save (Get-Picture $w) "$Name-home2" }
  [void](Wait-App $run 60)
  "  it changes by $(Get-Change "$Out/$Name-home1.png" "$Out/$Name-home2.png") % in two seconds, and is $(Get-Change "$Out/$Name-home1.png" "$Out/plain.png") % other than the plain home screen"
  if ((Get-Change "$Out/$Name-home1.png" "$Out/plain.png") -lt 5) { 'FAIL the home screen does not have it' }
}
# ---- a keyboard
function Test-Keys([string]$App, [string]$Name) {
  $lines = @(Get-Lines (Open-Settings 'android.settings.INPUT_METHOD_SETTINGS' 'texts' 40))[0]
  "  keyboards: $($lines -join ' | ')"
  $label = $lines | Select-Object -Skip 5 | Where-Object { $_ -notin 'Three keys', 'Checks' } | Select-Object -First 1  # (after that of the computer)
  if (-not $label) { 'FAIL no keyboard in the list'; return }
  [void](Open-Settings 'android.settings.INPUT_METHOD_SETTINGS' "press=$(ConvertTo-Step $label)", 'wait=1500', 'press=להשתמש_בה', 'wait=2000' 40)
  if ((Get-Kept) -notmatch 'default_input_method') { 'FAIL it is not chosen'; return }
  $run = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=field;end', 'org.example.checks', 'wait=45000', 'quit'
  $w = Wait-For 30 { Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $before } | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }  # (that of an app in its box)
  if ($w) {
    [void](Set-Front $w); Start-Sleep -Seconds 5; $c = [W]::Client($w); $width = $c.R - $c.L; $height = $c.B - $c.T
    Click $w ([int]($width / 2)) ([int]($height * 0.1)); Start-Sleep -Seconds 18; Save (Get-Picture $w) "$Name-1"
    foreach ($x in 0.15, 0.35, 0.55, 0.75) { Click $w ([int]($width * $x)) ([int]($height * 0.82)); Start-Sleep -Milliseconds 1200 }
    Start-Sleep -Seconds 1; Save (Get-Picture $w) "$Name-2"
  }
  $told = @((Wait-App $run 60) -split "`n" -match '^(FIELD|KEYBOARD)' | ForEach-Object Trim); "  $($told -join ' // ')"
  if ("$told" -notmatch 'FIELD keyboard [1-9]') { 'FAIL no keyboard came up' } elseif ("$told" -notmatch 'FIELD text \[[^\]]') { 'FAIL nothing was typed' }
}
# ---- a widget: each that the app has, at most three of them
# Some ask first what they shall show, in a window of the app: $Yes is where their button for that is, in percent of the window.
function Test-Card([string]$App, [string]$Name, [string]$Yes) {
  $first = @(Get-Lines (Wait-App (Start-App '--window', 'engine.home', 'wait=6000', 'texts', 'quit') 40))[0]
  $label = @($first | Where-Object { $_ -notin $script:plain -and $_ -notmatch '^(\[|\d+:\d\d$)' })[0]
  if (-not $label) { "FAIL the home screen has no app that was not there before: $($first -join ' | ')"; return }
  $open = '--window', 'engine.home', 'wait=5000', "long=$(ConvertTo-Step $label)", 'wait=2000', "press=ווידג'טים", 'wait=3000'
  $lines = @(Get-Lines (Wait-App (Start-App ($open + "shot=/data/$Name-list.png", 'texts', 'quit')) 50))[0]
  "  $label has: $($lines -join ' | ')"
  # (What is over the line with the size is the name of a widget, and its button says that too.)
  $adds = @(for ($i = 1; $i -lt $lines.Count; $i++) { if ($lines[$i] -match '^\u2066?\d+ × \d+') { "הוספה: $($lines[$i - 1])" } }) | Select-Object -First 3; $n = 0
  if (-not $adds) { Get-Shots $Name; 'FAIL no widget in the list'; return }
  foreach ($add in $adds) {
    $n++
    $run = Start-App ($open + "press=$(ConvertTo-Step $add)", 'wait=30000', "shot=/data/$Name-$n.png", 'texts', 'quit')
    $own = Wait-For 20 { Get-All | Select-Object -First 1 }; if ($own) { [void](Set-Front $own) }
    $asks = Wait-For 25 { Get-All | Where-Object { $_ -ne $own } | Select-Object -First 1 }
    if ($asks) {
      [void](Set-Front $asks); Start-Sleep -Seconds 4; Save (Get-Picture $asks) "$Name-$n-asks"
      if (-not $Yes) { "FAIL $add asks first, and the test does not know its button" }
      else { $c = [W]::Client($asks); $x, $y = [int[]]($Yes -split ','); Click $asks ([int](($c.R - $c.L) * $x / 100)) ([int](($c.B - $c.T) * $y / 100)) }
    }
    $lines = @(Get-Lines (Wait-App $run 80)); "  $add`: $(if ($lines) { $lines[-1] -join ' | ' })"
    Stop-All
  }
  Get-Shots $Name
  $has = @(@(Get-Content "$Root/data/system/widgets.txt" -ErrorAction Ignore) -match [regex]::Escape($App)).Count
  $looks = @(Get-ChildItem "$Root/data/system/boxes/$App/widgets" -Filter *.look -ErrorAction Ignore).Count
  if ($has -ne $n -or $looks -ne $n) { "FAIL of $n widgets $has are on the home screen, and $looks have a look" }
}
# ---- one that sends the person to the settings to let it have all files: they leave them without a word, and the next time they allow it
function Test-File([string]$App, [string]$Name) {
  $may = "$Root/data/system/permissions/$App"
  New-Item -ItemType Directory -Force "$Root/data/media/0/Download" | Out-Null; 'words' | Out-File "$Root/data/media/0/Download/found.txt"
  $first = @(Get-Lines (Wait-App (Start-App '--window', $App, 'wait=8000', "shot=/data/sent/$Name-asks.png", 'texts', 'quit') 40))[0]
  "  it asks: $($first -join ' | ')"; Get-Shots $Name
  $yes = $first | Where-Object { $_ -match '^(אישור|בסדר|המשך|OK)$' } | Select-Object -First 1
  if (-not $yes) { 'FAIL it does not ask for the files'; return }
  foreach ($time in 'no', 'yes') {
    Stop-All
    $run = Start-App '--window', $App, 'wait=8000', "press=$yes", 'wait=22000', "shot=/data/sent/$Name-$time.png", 'texts', 'quit'
    $own = Wait-For 20 { Get-All | Select-Object -First 1 }; if ($own) { [void](Set-Front $own) }
    $page = Wait-For 20 { Get-All | Where-Object { $_ -ne $own } | Select-Object -First 1 }
    if (-not $page) { "FAIL the settings do not open, $time"; [void](Wait-App $run 60); Get-Shots $Name; continue }
    [void](Set-Front $page); Start-Sleep -Seconds 4; $c = [W]::Client($page)
    if ($time -eq 'yes') { Click $page ([int](($c.R - $c.L) / 2)) ([int](($c.B - $c.T) * 0.15)); Start-Sleep -Seconds 2 }
    Save (Get-Picture $page) "$Name-page-$time"
    $given = [string](Get-Content $may -Raw -ErrorAction Ignore) -match '(?m)^allfiles=true'
    if ($given -ne ($time -eq 'yes')) { "FAIL the settings say it may: $given, $time" }
    [void][W]::PostMessage($page, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); Start-Sleep -Seconds 4
    $again = @(Get-All | Where-Object { $_ -ne $own -and $_ -ne $page }).Count
    if ($again) { "FAIL the settings open again by themselves, $time" }
    $lines = @(Get-Lines (Wait-App $run 60)); "  after '$time': $(if ($lines) { $lines[-1] -join ' | ' })"; Get-Shots $Name
    if ("$(if ($lines) { $lines[-1] -join ' | ' })" -match 'Download' -ne ($time -eq 'yes')) { "FAIL it shows the files, or not, against the word of the person: $time" }
  }
}
# ---- one that reads notifications
function Test-Hear([string]$App, [string]$Name) {
  $lines = @(Get-Lines (Open-Settings 'android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS' 'texts' 40))[0]
  "  readers: $($lines -join ' | ')"
  $label = $lines | Select-Object -Skip 3 | Where-Object { $_ -notin 'Reader of notices', 'Checks' } | Select-Object -First 1
  if (-not $label) { 'FAIL no reader in the list'; return }
  [void](Open-Settings 'android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS' "press=$(ConvertTo-Step $label)", 'wait=1500', 'press=לאפשר', 'wait=2000' 40)
  if ((Get-Kept) -notmatch "enabled_notification_listeners\t$([regex]::Escape($App))") { 'FAIL it is not allowed'; return }
  'notifications=true' | Out-File "$Root/data/system/permissions/org.example.checks" -Encoding ascii
  [void](Wait-App (Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=notices;end', 'org.example.checks', 'wait=20000', 'quit') 50)
  $heard = @(Get-ChildItem $notes | ForEach-Object { Get-Content $_ } | Where-Object { $_ -match "listens to notifications: $([regex]::Escape($App))/|hears of a notification" })
  "  in its app: $(@($heard -match 'listens to').Count) time(s) opened as a reader, $(@($heard -match 'hears of').Count) notifications"
  if (-not ($heard -match 'listens to') -or -not ($heard -match 'hears of')) { 'FAIL it hears of no notification' }
  Stop-All  # (it may still be there as a reader: then only its window comes, and nobody does these steps)
  $shows = @(Get-Lines (Wait-App (Start-App '--window', $App, 'wait=8000', "shot=/data/sent/$Name-1.png", 'texts', 'quit') 50))[0]
  "  it shows: $($shows -join ' | ')"; Get-Shots $Name
  if (-not $shows) { 'FAIL it does not open' }
}

$bad = 0; $one, $all = [int[]]($Part -split '/'); $n = 0
$list = @(Get-Content "$PSScriptRoot/roles_apps.txt" | Where-Object { $_.Trim() } | Where-Object { ($script:n++ % $all) -eq $one - 1 })
$script:log = ''
[void](Wait-App (Start-App '--window', 'engine.home', 'wait=5000', 'quit') 40)  # (the first time it says what Windows blocks)
$run = Start-App '--window', 'engine.home', 'wait=8000', 'texts', 'quit'
$w = Wait-For 30 { Get-Window $run.Process.Id }; if ($w) { [void](Set-Front $w); Start-Sleep -Seconds 5; Save (Get-Picture $w) 'plain' }
$script:plain = @(@(Get-Lines (Wait-App $run 40))[0]); $kept = (Get-Kept)
[void](Wait-App (Start-App '--install', '/data/checks.apk') 60); $script:plain += 'Checks'
foreach ($line in $list) {
  $kind, $app, $yes = $line.Trim() -split '\s+'; $script:log = ''
  "######## $kind $app"
  if (-not (Test-Path "$Apks/$app.apk")) { $bad++; 'FAIL NOT TESTED: its APK was not downloaded'; continue }
  Copy-Item "$Apks/$app.apk" "$Root/data/apps/"
  [void](Wait-App (Start-App '--install', "/data/apps/$app.apk") 120); Remove-Item "$Root/data/apps/$app.apk"
  $name = $app -replace '.*\.'
  $said = @(try { switch ($kind) { 'wall' { Test-Wall $app $name } 'keys' { Test-Keys $app $name } 'card' { Test-Card $app $name $yes } 'hear' { Test-Hear $app $name } 'file' { Test-File $app $name } } } catch { "FAIL the test itself: $_ $($_.ScriptStackTrace)" })
  Stop-All; $said
  if (-not (Test-Path "$Root/data/app/$app/current")) { 'FAIL it is not installed' ; $said += 'FAIL' }
  if ($said -match '^FAIL') {
    $bad++
    $script:log -split "`n" -match 'engine: (?!\d+ (press|quit))|Exception|^\s+at |^  thread |FATAL' -notmatch 'UnknownHost' | Select-Object -Last 120 | ForEach-Object { $_.Substring(0, [Math]::Min(230, $_.Length)) }
    foreach ($note in Get-ChildItem $notes | Sort-Object LastWriteTime | Select-Object -Last 3) {
      "==== note $($note.Name)"; Get-Content $note | Where-Object { $_ -match 'engine: |Exception|^\s+at |FATAL|signal \d' } | Select-Object -Last 40 | ForEach-Object { $_.Substring(0, [Math]::Min(230, $_.Length)) }
    }
  } else { "PASS $kind $app" }
  foreach ($file in Get-ChildItem $Out -Filter "$name-*.png") { "PNG pictures/$($file.Name) " + [Convert]::ToBase64String([IO.File]::ReadAllBytes($file)) }
  Get-ChildItem $notes | Remove-Item -ErrorAction Ignore
  foreach ($place in 'app', 'user/0', 'user_de/0', 'app-lib', 'system/boxes', 'system/permissions') { Remove-Item -Recurse -Force "$Root/data/$place/$app" -ErrorAction Ignore }
  Remove-Item "$Root/data/system/widgets.txt" -ErrorAction Ignore; [IO.File]::WriteAllText($settings, $kept)
}
"PNG pictures/plain.png " + [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Out/plain.png"))
"$bad of $($list.Count) failed"
exit $bad
