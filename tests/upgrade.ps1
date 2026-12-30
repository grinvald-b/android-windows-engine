# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A person has the stable version, with an app that keeps things, and installs this one over it: also with a new
# version of Android, while something is open, and when the computer goes off in the middle.  Each time the
# files are compared one by one, and the app itself says whether all that it kept is there.
#   upgrade.ps1 <Setup.exe of the stable version> <Setup.exe> <system.img> <checks.apk>
param([string]$Before, [string]$Setup, [string]$Image, [string]$Apk)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Before, $Setup, $Image, $Apk = $Before, $Setup, $Image, $Apk | ForEach-Object { (Resolve-Path $_).Path }
$folder = Join-Path $env:RUNNER_TEMP 'טלפון של דנה'; $root = "$folder/root"
function Run-Setup([string]$Which, [string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Which)
  $Words + "/folder:$folder" | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $true; $info.UseShellExecute = $false
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $p = [Diagnostics.Process]::Start($info); $script:said = $p.StandardOutput.ReadToEnd(); $p.WaitForExit()
  $script:took = '{0:n0} s' -f $watch.Elapsed.TotalSeconds
  $p.ExitCode
}
# What belongs to the person: everything but what the engine makes again by itself.
function Get-Kept {
  $all = @{}
  foreach ($one in 'data', 'storage') {
    if (-not (Test-Path "$root/$one")) { continue }
    $base = (Resolve-Path "$root/$one").Path
    Get-ChildItem $base -Recurse -File -Force | Where-Object { $_.FullName -notmatch '\\data\\(boot|cache|dalvik-cache)\\' } |
      ForEach-Object { $all["$one$($_.FullName.Substring($base.Length))"] = (Get-FileHash $_.FullName).Hash }
  }
  $all
}
function Check-Kept([string]$What) {
  $now = Get-Kept
  $lost = @($script:kept.Keys | Where-Object { -not $now.ContainsKey($_) }); $other = @($script:kept.Keys | Where-Object { $now.ContainsKey($_) -and $now[$_] -ne $script:kept[$_] })
  Check "${What}: every file is there as it was" ($script:kept.Count -ge 10 -and -not $lost.Count -and -not $other.Count) "$($script:kept.Count) files, $($lost.Count) lost, $($other.Count) changed $(@($lost + $other) | Select-Object -First 5)"
  Check "${What}: nothing of the update is left" (-not (Test-Path "$folder/root.old") -and -not (Test-Path "$folder/root.new"))
}
function Open-App([string]$What, [string]$Says) {
  $boot = (Get-Content "$root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
  $image = if (Test-Path "$root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
  $said = & "$folder/android-run.exe" $root /apex/com.android.art/bin/dalvikvm64 "-Xbootclasspath:$boot" "-Xbootclasspath-locations:$boot" '-Xusejit:false' `
    '-XX:NativeBridge=libengine_bridge.so' '-Xforce-nb-testing' "-Ximage:$image" '-Xmx512m' '-XX:HeapGrowthLimit=256m' '-XX:LargeObjectSpace=map' engine.Main --software `
    '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=what%20it%20keeps;end' $script:word wait=20000 quit 2>&1 | Out-String
  $line = [regex]::Match($said, '(?m)^.*what it keeps.*$').Value.Trim()
  $good = $line -match $Says -and $line -match '^PASS'
  Check "${What}: the app has all of it" $good $line
  if (-not $good) { $said.Substring([Math]::Max(0, $said.Length - 6000)) }
  $script:word = 'org.example.checks'  # (the first time it is installed from its file)
  $script:kept = Get-Kept
}

$code = Run-Setup $Before '/quiet', "/image:$Image"; $said
Check 'the stable version installs' ($code -eq 0) "exit $code, $took"
if ($code) { exit 1 }
Copy-Item $Apk "$root/data/checks.apk"; $word = '/data/checks.apk'
New-Item -ItemType Directory -Force "$root/storage/emulated/0/Documents" | Out-Null
'המסמך שלי' | Out-File "$root/storage/emulated/0/Documents/מסמך.txt" -Encoding utf8
$old = (Get-FileHash "$root/system/framework/engine.jar").Hash
Open-App 'the stable version' 'first time'
Open-App 'the stable version, once more' 'all of it is there, time 2'

# (The stable version made its Android folder without the sounds, so it is made again.)
$code = Run-Setup $Setup '/quiet', "/image:$Image"; $said
Check 'this version installs over it' ($code -eq 0) "exit $code, $took"
$sounds = @('alarms/Alarm_Classic', 'notifications/pixiedust', 'ringtones/Ring_Synth_04', 'ui/camera_click' | Where-Object { Test-Path "$root/product/media/audio/$_.ogg" })
Check 'and brings the sounds of Android' ($sounds.Count -eq 4) "$sounds"
Check 'and its keepers of contacts and calendars' (@('contacts', 'calendar' | Where-Object { Test-Path "$root/system/app/com.android.providers.$_/base.apk" }).Count -eq 2)
$code = Run-Setup $Setup '/quiet'; $said
Check 'once more, and nothing has to be downloaded' ($code -eq 0) "exit $code, $took"
Check 'and its own files are new' ((Get-FileHash "$root/system/framework/engine.jar").Hash -ne $old -or (Get-FileHash $Before).Hash -eq (Get-FileHash $Setup).Hash)
Check-Kept 'over the stable version'
# The stable version kept keys as they are.  Now Windows closes them, and what the computer left half written is no harm.
$keys = "$root/data/system/keys/org.example.checks"; $theirs = @(Get-ChildItem $keys -File)
Check 'the stable version has a key' ($theirs.Count -ge 1) "$($theirs.Name)"
[IO.File]::WriteAllBytes("$keys/7abc", [IO.File]::ReadAllBytes($theirs[0].FullName)[0..39]); [IO.File]::WriteAllBytes("$keys/7abd", [byte[]]::new(300))
Open-App 'over the stable version' 'all of it is there, time 3'
$forms = $theirs | ForEach-Object { [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($_.FullName), 0, 4) }
Check 'its keys are closed now' (-not ($forms -ne 'KEYS')) "$forms"
Check 'and files that were not whole are kept' ((Test-Path "$keys/7abc*") -and (Test-Path "$keys/7abd.damaged")) "$((Get-ChildItem $keys).Name)"

# A new version of Android: all of it is made again.  First while another program holds a file of the old one.
Set-Content "$root/google.txt" 'older'
$held = [IO.File]::Open("$root/system/build.prop", 'Open', 'Read', 'Read')
$code = Run-Setup $Setup '/quiet', "/image:$Image"
$held.Close()
Check 'while a file is held it says that it cannot' ($code -eq 1) "exit $code, $took $(($said -split "`n" | Where-Object { $_ -match 'Exception' } | Select-Object -First 1))"
$now = Get-Kept
Check 'and nothing has changed' (-not @($kept.Keys | Where-Object { $now[$_] -ne $kept[$_] }).Count -and (Test-Path "$root/system/build.prop") -and -not (Test-Path "$folder/root.old"))
$code = Run-Setup $Setup '/quiet', "/image:$Image"; $said
Check 'a new version of Android installs' ($code -eq 0 -and (Get-Content "$root/google.txt") -ne 'older') "exit $code, $took"
Check-Kept 'a new version of Android'
Open-App 'a new version of Android' 'all of it is there, time 4'

# The computer went off between two steps of that.
function Break-Off([string]$What, [scriptblock]$How) {
  & $How
  $code = Run-Setup $Setup '/quiet', "/image:$Image"
  Check "${What}: the next setup goes on" ($code -eq 0) "exit $code, $took"
  if ($code) { $said }
  Check-Kept $What
}
Break-Off 'the old one was away, the new one not there yet' { Set-Content "$root/google.txt" 'older'; Move-Item $root "$folder/root.old"; New-Item -ItemType Directory "$folder/root.new/data/app" | Out-Null }
Break-Off 'the new one was there, and nothing was taken over' {
  New-Item -ItemType Directory "$folder/root.old" | Out-Null
  foreach ($one in 'data', 'storage') { Move-Item "$root/$one" "$folder/root.old/$one"; New-Item -ItemType Directory "$root/$one" | Out-Null }
  'of the new one' | Out-File "$root/data/blank.txt"
  Remove-Item "$root/google.txt"  # (written last)
}
Break-Off 'one of two was taken over' {
  New-Item -ItemType Directory "$folder/root.old" | Out-Null; Move-Item "$root/storage" "$folder/root.old/storage"
}
Break-Off 'as the stable version left it' {
  New-Item -ItemType Directory "$folder/root.new" | Out-Null
  foreach ($one in 'data', 'storage') { Move-Item "$root/$one" "$folder/root.new/$one" }
}
Break-Off 'as the stable version left it, between the two' {
  New-Item -ItemType Directory "$folder/root.new" | Out-Null; Move-Item "$root/data" "$folder/root.new/data"
}
Break-Off 'as it left it, and the phone was opened since' {
  New-Item -ItemType Directory "$folder/root.new" | Out-Null; Move-Item "$root/data" "$folder/root.new/data"
  New-Item -ItemType Directory "$root/data/system" | Out-Null; 'x' | Out-File "$root/data/system/number"
}
Break-Off 'as the stable version left it, and the old one was deleted' {
  New-Item -ItemType Directory "$folder/root.new" | Out-Null
  foreach ($one in 'data', 'storage') { Move-Item "$root/$one" "$folder/root.new/$one" }
  Remove-Item -Recurse -Force -LiteralPath "\\?\$((Resolve-Path $root).Path)"
}
Check 'nothing had to be put beside until now' (-not (Get-ChildItem $folder -Filter 'saved *'))
Break-Off 'the phone was opened since, and got another app' {
  New-Item -ItemType Directory "$folder/root.old" | Out-Null; Move-Item "$root/data" "$folder/root.old/data"
  New-Item -ItemType Directory "$root/data/app/org.example.other" | Out-Null; 'mine' | Out-File "$root/data/app/org.example.other/base.txt"
}
Check 'and that one is put beside' ((Get-Content "$folder/saved */data/app/org.example.other/base.txt") -eq 'mine')
Open-App 'after all that' 'all of it is there, time 5'
# The same, and then the person removes the engine but keeps what the apps have.
New-Item -ItemType Directory "$folder/root.old" | Out-Null; Move-Item "$root/data" "$folder/root.old/data"
$code = Run-Setup $Setup '/quiet', '/uninstall'
Check 'removing it then' ($code -eq 0 -and -not (Test-Path "$root/system")) "exit $code"
Check-Kept 'removing it then'
$code = Run-Setup $Setup '/quiet', "/image:$Image"
Check 'installing it after that' ($code -eq 0) "exit $code, $took"
Open-App 'installing it after that' 'all of it is there, time 6'
# Somebody who never installed an app, but has files, and wrote something in our own.
Remove-Item -Recurse -Force -LiteralPath "\\?\$((Resolve-Path "$root/data").Path)"
$home_ = "$root/data/user/0/engine.home/files"; New-Item -ItemType Directory $home_ | Out-Null
1..10 | ForEach-Object { "$_" | Out-File "$home_/$_.txt" }; $kept = Get-Kept
foreach ($removes in $true, $false) {
  $what = "without any app, $(if ($removes) { 'removed' } else { 'installed again' }) after the old one was deleted"
  New-Item -ItemType Directory "$folder/root.new" | Out-Null
  foreach ($one in 'data', 'storage') { Move-Item "$root/$one" "$folder/root.new/$one" }
  Remove-Item -Recurse -Force -LiteralPath "\\?\$((Resolve-Path $root).Path)"
  $code = Run-Setup $Setup $(if ($removes) { '/quiet', '/uninstall' } else { '/quiet', "/image:$Image" })
  Check $what ($code -eq 0) "exit $code, $took"
  Check-Kept $what
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
