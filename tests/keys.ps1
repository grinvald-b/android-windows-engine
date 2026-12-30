# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The keys that apps keep in AndroidKeyStore: what is in their files, who can open them, and what is left of them
# when a file is not whole or the app is ended while it writes.  The app runs in a box, as a person opens it.
#   keys.ps1 <android-run.exe> <Android folder> [-Times <how often the app is ended while it makes keys; 0: only the rest>] [-Only]
param([string]$Exe, [string]$Root, [int]$Times = 60, [switch]$Only)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Security.Cryptography.ProtectedData
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'org.example.checks'; $failed = 0
$folder = "$Root/data/system/keys/$app"; $latin = [Text.Encoding]::Latin1
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
function Check([string]$What, [bool]$Good, [string]$More) { if (-not $Good) { $script:failed++ }; "$(if ($Good) { 'PASS' } else { 'FAIL' })  $What$(if ($More) { ": $More" })" }
# Opens the app for one check, until it says a line like this.  The process is ended then, with those that it started.
function Run-Check([string]$Name, [string]$Until = '^(PASS|FAIL) ', [int]$More = 0) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map',
    'engine.Main', '--verbose', '--window', "--intent=intent:#Intent;component=$app/.ChecksActivity;S.only=$([uri]::EscapeDataString($Name));end", $app) |
    ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true; $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info); $log = $p.StandardError.ReadToEndAsync(); $script:said = @(); $found = ''
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($timer.Elapsed.TotalSeconds -lt 90) {
    $next = $p.StandardOutput.ReadLineAsync()
    if (-not $next.Wait(90000) -or $null -eq $next.Result) { break }
    $script:said += $next.Result
    if ($next.Result -match $Until) { $found = $next.Result; break }
  }
  if ($More) { Start-Sleep -Milliseconds $More }
  $p.Kill($true); $p.WaitForExit()
  if (-not $found -or $found -match '^FAIL') { $script:said | Select-Object -Last 40 | Out-Host; ($log.Result -split "`n" | Select-Object -Last 60) | Out-Host }
  $found
}
# Every file, as letters of one byte each.
function Get-Files { Get-ChildItem $folder -File | ForEach-Object { [pscustomobject]@{ Name = $_.Name; Path = $_.FullName; Bytes = [IO.File]::ReadAllBytes($_.FullName) } } }

Remove-Item -Recurse -Force $folder -ErrorAction Ignore
$info = Start-Process $Exe -PassThru -Wait -NoNewWindow -ArgumentList "`"$Root`"", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
  "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '/data/checks.apk', 'quit'
Check 'the app is installed' ($info.ExitCode -eq 0) "exit $($info.ExitCode)"
if (-not $Only) {
$line = Run-Check 'keys made'; Check 'keys are made' ($line -match '^PASS') $line
$files = @(Get-Files); Check 'each has a file' ($files.Count -ge 4) "$($files.Count) files"
# As if the app had been ended each time after a key was made anew, and before the one it replaces was away.
$number = 0; foreach ($file in $files) { $number++; Copy-Item $file.Path ("$folder/{0:x}" -f $number) }
$line = Run-Check 'keys there'; Check 'two of one name are one key' ($line -match '^PASS') $line
$line = Run-Check 'keys made'; Check 'they can be deleted and made again' ($line -match '^PASS') $line
$count = $files.Count; $files = @(Get-Files); Check 'and nothing is left of the older ones' ($files.Count -eq $count) "$count files, then $($files.Count)"
# One process makes a key anew 3000 times while another one reads it.  (What goes wrong between two is rare.)
$bad = @(1..10 | ForEach-Object { $line = Run-Check 'keys of two processes'; if ($line -notmatch '^PASS') { $line } })
Check 'ten times a key was always there while another process made it anew' (-not $bad.Count) "$($bad.Count) failed: $($bad[0])"
$known = 'these 32 bytes are in no file!!!'
Check 'the secret of a key is not in its file' (-not @($files | Where-Object { $latin.GetString($_.Bytes).Contains($known) }).Count)
# (What keys.cc of a phone calls PKCS8: the beginning of a private key that is open.)
Check 'nor is that of a pair' (-not @($files | Where-Object { $latin.GetString($_.Bytes) -match "\x02\x01\x00\x30[\x0D\x13]\x06[\x07\x09]\x2A\x86\x48" }).Count)

# Windows opens it for this account, and for the name of this app only.
$opened = 0; $others = 0
$head = $latin.GetString([byte[]](1, 0, 0, 0, 0xD0, 0x8C, 0x9D, 0xDF, 1, 0x15, 0xD1, 0x11, 0x8C, 0x7A, 0, 0xC0, 0x4F, 0xC2, 0x97, 0xEB))
foreach ($file in $files) {
  $at = $latin.GetString($file.Bytes).IndexOf($head, [StringComparison]::Ordinal)
  if ($at -lt 4) { continue }
  $closed = $file.Bytes[$at..($at + [BitConverter]::ToInt32($file.Bytes, $at - 4) - 1)]
  $open = [Security.Cryptography.ProtectedData]::Unprotect($closed, [Text.Encoding]::UTF8.GetBytes("android-windows-engine: kept for $app"), 'CurrentUser')
  if ($latin.GetString($open).EndsWith($known, [StringComparison]::Ordinal)) { $opened++ }
  foreach ($name in 'android-windows-engine: kept for org.example.other', "android-windows-engine: a key of $app", '') {
    try { [Security.Cryptography.ProtectedData]::Unprotect($closed, [Text.Encoding]::UTF8.GetBytes($name), 'CurrentUser') | Out-Null; $others++ } catch [Security.Cryptography.CryptographicException] { }
  }
}
Check 'Windows opens it with the name of the app' ($opened -eq 1) "$opened of 1"
Check 'and with no other name' ($others -eq 0) "$others times"
$line = Run-Check 'keys there'; Check 'the next time they work' ($line -match '^PASS') $line

# Somebody writes other rules into a file, and a new sum of it all.  (Sums of 88 bits instead of 96: every use here is allowed by both.)
$letters = "`u{5}`0`0`0known"
$file = Get-Files | Where-Object { $latin.GetString($_.Bytes).Contains($letters) } | Select-Object -First 1
$whole = $file.Bytes.Clone(); $bytes = $file.Bytes
$at = $latin.GetString($bytes).IndexOf($latin.GetString([byte[]](8, 0, 0, 0x30, 8, 0, 0, 0, 96)), [StringComparison]::Ordinal)
Check 'the rules are in the file' ($at -gt 0) "at $at"
if ($at -gt 0) {
  $bytes[$at + 8] = 88
  [Security.Cryptography.SHA256]::HashData([byte[]]$bytes[0..($bytes.Length - 33)]).CopyTo($bytes, $bytes.Length - 32)
  [IO.File]::WriteAllBytes($file.Path, $bytes)
  $line = Run-Check 'keys there'; Check 'a key with other rules does not work' ($line -match '^FAIL') $line
  [IO.File]::WriteAllBytes($file.Path, $whole)
  $line = Run-Check 'keys there'; Check 'and with its own it does' ($line -match '^PASS') $line
}

# How often a key may be used, however the app is ended and whichever process of it asks.
$line = Run-Check 'keys counted'; Check 'a key for five uses' ($line -match '^PASS') $line
$line = Run-Check 'keys counted again'; Check 'four are left for the next start' ($line -match '^PASS') $line

# The person has another finger, and then another lock.
$who = "$env:TEMP/keys-who.txt"; $env:ANDROID_RUN_WHO = $who
try {
  [IO.File]::WriteAllText($who, '0 8 0 1'); $line = Run-Check 'keys for the person'; Check 'keys that the person opens' ($line -match '^PASS') $line
  [IO.File]::WriteAllText($who, '0 8 0 1 2'); $line = Run-Check 'keys after another finger'; Check 'another finger' ($line -match '^PASS') $line
  [IO.File]::WriteAllText($who, '2 0 0'); $line = Run-Check 'keys after another lock'; Check 'no lock' ($line -match '^PASS') $line
  [IO.File]::WriteAllText($who, '0 8 0 1 2'); $line = Run-Check 'keys after another lock'; Check 'another lock' ($line -match '^PASS') $line
} finally { $env:ANDROID_RUN_WHO = $null; Remove-Item $who -ErrorAction Ignore }

# A file of which a part is missing, or changed.
foreach ($how in 'half of it', 'one byte', 'the end') {
  $line = Run-Check 'keys made'
  $file = Get-Files | Where-Object { $_.Name -notlike "*.damaged" -and $latin.GetString($_.Bytes).Contains($letters) } | Select-Object -First 1
  $bytes = $file.Bytes
  if ($how -eq 'half of it') { $bytes = $bytes[0..[int]($bytes.Length / 2)] }
  if ($how -eq 'the end') { $bytes = $bytes[0..($bytes.Length - 5)] }
  if ($how -eq 'one byte') { $bytes[120] = $bytes[120] -bxor 1 }
  [IO.File]::WriteAllBytes($file.Path, $bytes)
  $line = Run-Check 'a damaged key'; Check "damaged, $how" ($line -match '^PASS') $line
  $aside = "$($file.Path).damaged"
  Check "and what is left of it is kept, $how" ((Test-Path $aside) -and (Get-Item $aside).Length -eq $bytes.Length) "$((Get-ChildItem $folder).Name)"
}

}

# The app is ended at any moment while it makes keys.
if ($Times) {
Run-Check 'keys made' | Out-Null
$random = [Random]::new(5); $most = 0; $lost = 0; $each = @()
foreach ($time in 1..$Times) {
  $line = Run-Check 'many keys' '^(FAIL |MANY begins)' $random.Next(0, 400)
  $there = "$($said -match '^MANY \d+ are there')"
  if ($line -notmatch '^MANY begins') { $lost++; "FAIL  time ${time}: $line" }
  elseif ($there -match '(\d+) are there, (\d+)') { $most = [int]$Matches[1]; if ($most -ge 300) { $each += $Matches[2] / $most }; if ($time % 10 -eq 0) { "      time ${time}: $there" } }
}
Check "ended $Times times, and every key that was ready is there" ($lost -eq 0 -and $most -ge $Times) "$most keys at the end"
if ($Times -ge 60) {
  # To find a key and use it twice takes the same time whether there are hundreds or thousands.  (The middle ones: a test
  # machine has other work, too.)
  $part = [int][Math]::Floor($each.Count / 4)
  $few = @($each | Select-Object -First $part | Sort-Object)[[int][Math]::Floor($part / 2)]; $many = @($each | Select-Object -Last $part | Sort-Object)[[int][Math]::Floor($part / 2)]
  Check 'a key takes no longer when there are more of them' ($part -ge 5 -and $many -le 1.4 * $few) "$('{0:n1}' -f $few) ms, then $('{0:n1}' -f $many)"
}
$line = Run-Check 'keys there'; Check 'the first ones work still' ($line -match '^PASS') $line
$left = @(Get-ChildItem $folder -File | Where-Object { $_.Name -notmatch '^[0-9a-f]+(\.damaged)?$' })
Check 'no more than one file is left half written each time' ($left.Count -le $Times) "$($left.Count) files"
}
if ($failed) { "$failed failed"; exit 1 }
exit 0
