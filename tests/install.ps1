# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Installs what make_installs.sh made: updates, files that must be refused, many
# at once, and installations that are cut off in the middle.
#   install.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
. "$PSScriptRoot/judge.ps1"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$name = 'org.example.hello'; $home1 = "$Root/data/app/$name"
function Start-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--software') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Said = $p.StandardError.ReadToEndAsync() }
}
function Wait-App($App) {
  if (-not $App.Process.WaitForExit(30000)) { $App.Process.Kill(); $App.Process.WaitForExit(); $script:said = $App.Said.Result; return 'too long' }
  $script:said = $App.Said.Result; $App.Process.ExitCode
}
function Get-Current { if (Test-Path "$home1/current") { (Get-Content "$home1/current" -Raw).Trim() } else { 'nothing' } }
function Get-Reason { ($said -split "`n" | Where-Object { $_ -match 'Exception|Refused' } | Select-Object -First 1) -replace '^\s+' }

$code = Wait-App (Start-App '/data/installs/1.apk', 'shot=/data/installs/1.png', 'quit')
Check 'an app is installed and opens' ($code -eq 0 -and (Test-Path "$Root/data/installs/1.png")) "exit $code $(if ($code) { $said })"
$one = Get-Current
Check 'its libraries are what its file has' ((Get-ChildItem "$home1/$one/lib/x86_64" -Filter *.so).Count -ge 6 -and -not (Get-Unlike $Root $name)) "$(Get-Unlike $Root $name)"
$kept = "$Root/data/user/0/$name/files"; New-Item -ItemType Directory -Force $kept | Out-Null; 'mine' | Out-File "$kept/note.txt"
$code = Wait-App (Start-App '/data/installs/2.apk', 'shot=/data/installs/2.png', 'quit')
$two = Get-Current
Check 'a newer version replaces it' ($code -eq 0 -and $two -ne $one -and $two -ne 'nothing') "exit $code, $one -> $two"
Check 'and what it kept is still there' ((Get-Content "$kept/note.txt" -ErrorAction Ignore) -eq 'mine')
$code = Wait-App (Start-App '/data/installs/1.apk', 'shot=/data/installs/3.png', 'quit')
Check 'opening the old file opens the newer app' ($code -eq 0 -and (Get-Current) -eq $two) "exit $code"
foreach ($case in @('other', 'another author'), @('unsigned', ''), @('changed', ''), @('half', ''), @('library', 'libmany4.so is damaged'), @('arm', 'armeabi-v7a'), @('text', ''), @('empty', ''), @('none', '')) {
  $code = Wait-App (Start-App "/data/installs/$($case[0]).apk", 'quit')
  Check "refused: $($case[0])" ($code -eq 1 -and (Get-Current) -eq $two -and $said -match $case[1]) "exit $code, $(Get-Reason)"
}
$code = Wait-App (Start-App $name, 'quit')
Check 'after all that the app opens by its name' ($code -eq 0) "exit $code"

# A person removes it in the settings: "Cancel" leaves all, and "Remove" leaves nothing.
$page = '--locale=en', "--intent=intent:$name#Intent;scheme=package;component=engine.home/.SettingsActivity;end", 'engine.home', 'until=Remove', 'press=Remove', 'until=Cancel'
$code = Wait-App (Start-App ($page + 'press=Cancel', 'wait=1500', 'quit'))
Check 'who presses "Cancel" keeps the app' ($code -eq 0 -and (Get-Current) -eq $two -and (Test-Path "$kept/note.txt")) "exit $code"
# (It is open meanwhile, and ends then, as on a phone.)
$open = Start-App '--window', $name
for ($i = 0; $i -lt 60 -and -not (Get-Process android-run -ErrorAction Ignore | Where-Object { [W]::Own('AndroidEngineWindow', $_.Id) -ne [IntPtr]::Zero }); $i++) { Start-Sleep -Milliseconds 500 }
Check 'it is open while it is removed' ($i -lt 60 -and -not $open.Process.HasExited)
$code = Wait-App (Start-App ($page + 'press=Remove', 'wait=6000', 'quit'))
Check 'and ends by that' ($open.Process.WaitForExit(5000) -and $open.Process.ExitCode -eq 0) "$(if ($open.Process.HasExited) { "exit $($open.Process.ExitCode)" } else { $open.Process.Kill($true); 'it went on' })"
$left = @("$home1", "$Root/data/user/0/$name", "$Root/data/user_de/0/$name", "$Root/data/app-lib/$name" | Where-Object { Test-Path $_ })
Check 'who presses "Remove" removes it and what it kept' ($code -eq 0 -and -not $left) "exit $code $left"
if (-not (Test-Path $home1)) { New-Item -ItemType Directory $home1 | Out-Null }  # (the next ones begin by removing it)

Copy-Item "$Root/data/installs/1.apk" "$Root/data/installs/אפליקציה & (1) %20.apk"
Remove-Item -Recurse -Force $home1
$code = Wait-App (Start-App '/data/installs/אפליקציה & (1) %20.apk', 'quit')
Check 'a file with a Hebrew name' ($code -eq 0) "exit $code"

Remove-Item -Recurse -Force $home1
$all = 1..4 | ForEach-Object { Start-App '/data/installs/1.apk', 'quit' }
$codes = $all | ForEach-Object { Wait-App $_ }
Check 'four at the same moment' (@($codes | Where-Object { $_ -ne 0 }).Count -eq 0) "exit $codes"

# The computer is switched off in the middle.
$bad = 0; $cut = 0
foreach ($n in 1..12) {
  Remove-Item -Recurse -Force $home1 -ErrorAction Ignore
  $app = Start-App '/data/installs/1.apk', 'quit'
  Start-Sleep -Milliseconds (350 + 45 * $n)
  if (-not $app.Process.HasExited) { $app.Process.Kill(); $app.Process.WaitForExit(); $cut++ }
  $now = Get-Current
  # (What is in use is complete, at whatever moment the computer went off.)
  if ($now -ne 'nothing' -and ($unlike = @(Get-Unlike $Root $name))) { $bad++; "cut off after $(350 + 45 * $n) ms: $unlike" }
  $code = Wait-App (Start-App '/data/installs/1.apk', 'quit')
  if ($code -ne 0) { $bad++; "cut off after $(350 + 45 * $n) ms ($now): exit $code $(Get-Reason)" }
}
Check 'installations that were cut off do no harm' ($bad -eq 0) "$cut of 12 were cut off"
"$failed failed"
if ($failed) { exit 1 }
exit 0
