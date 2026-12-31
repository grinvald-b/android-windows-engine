# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What a person does with real apps, step by step, and whether it is there the next time: use_apps.txt.
#   use.ps1 <android-run.exe> <root> <pictures> [-Part 1/3]
param([string]$Exe, [string]$Root, [string]$Out, [string]$Part = '1/1')
$ErrorActionPreference = 'Stop'
$one, $all = [int[]]($Part -split '/')
$n = 0
$apps = @(Get-Content "$PSScriptRoot/use_apps.txt" | Where-Object { $_.Trim() } | ForEach-Object { ($_ -split '[ :]')[0] } | Select-Object -Unique | Where-Object { ($n++ % $all) -eq $one - 1 })
$apps | Out-File names.txt
Get-Content "$PSScriptRoot/use_apps.txt" | Where-Object { ($_ -split '[ :]')[0] -in $apps } | Out-File mine.txt
# What is on the phone of a person: folders, a folder of Windows that was chosen (/storage/picked), and music in it.
$folders = 'Documents', 'Recordings', 'Music', 'Podcasts', 'Pictures' | ForEach-Object { "$Root/storage/emulated/0/$_" }
New-Item -ItemType Directory -Force ($folders + "$Root/storage/picked/1/Documents" + "$Root/storage/picked/1/Music") | Out-Null
python "$PSScriptRoot/fake_net.py" --music "$Root/storage/picked/1/Music"
# A picture, a song and a letter where a phone has them.
Add-Type -AssemblyName System.Drawing
$sea = [Drawing.Bitmap]::new(1200, 800); $g = [Drawing.Graphics]::FromImage($sea); $g.Clear([Drawing.Color]::SkyBlue); $g.FillRectangle([Drawing.Brushes]::DarkBlue, 0, 500, 1200, 300); $g.FillEllipse([Drawing.Brushes]::Gold, 850, 120, 160, 160); $g.Dispose()
$sea.Save("$Root/storage/emulated/0/Pictures/ים.png"); $sea.Dispose()
Copy-Item "$Root/storage/picked/1/Music/*" "$Root/storage/emulated/0/Music"
[IO.File]::WriteAllText("$Root/storage/emulated/0/Documents/letter.rtf", '{\rtf1\ansi\deff0 {\fonttbl {\f0 Arial;}}\f0\fs32 A letter to Dana\par\fs24 We meet at five.\par}')
if ($LASTEXITCODE) { 'FAIL  no music was made'; exit 1 }
$env:FETCH_ABI = 'x86_64,arm64-v8a'
if (-not (Test-Path more)) { python "$PSScriptRoot/fetch_apps.py" names.txt more }
# A mail server of this computer alone, with one letter in it, for the app of mail (GreenMail, Apache License 2.0).
$mail = $between = $null
if ($apps -contains 'com.fsck.k9') {
  $jar = Join-Path (Get-Location) 'greenmail.jar'
  Invoke-WebRequest 'https://repo1.maven.org/maven2/com/icegreen/greenmail-standalone/2.1.19/greenmail-standalone-2.1.19.jar' -OutFile $jar
  if ((Get-FileHash $jar -Algorithm SHA256).Hash -ne '0c605452f271d1c4e5a8f063f289b52703440f09fc53f9a835819175c15b5be8') { 'FAIL  the mail server is another one'; exit 1 }
  New-Item -ItemType Directory -Force 'letters/dana@mail.test/INBOX' | Out-Null
  $word = { param($text) [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($text)) }
  $letter = 'From: ron@mail.test', 'To: dana@mail.test', "Subject: =?UTF-8?B?$(& $word 'שלום דנה')?=", "Date: $([DateTime]::UtcNow.AddHours(-1).ToString('r'))",
    'Message-ID: <1@mail.test>', 'MIME-Version: 1.0', 'Content-Type: text/plain; charset=UTF-8', 'Content-Transfer-Encoding: base64', '', (& $word 'נפגשים בחמש'), ''
  [IO.File]::WriteAllText("$(Get-Location)/letters/dana@mail.test/INBOX/1.eml", ($letter -join "`r`n"))
  $mail = Start-Process java -ArgumentList '-Dgreenmail.setup.test.all', '-Dgreenmail.hostname=127.0.0.1', '-Dgreenmail.users=dana:made-up-1@mail.test',
    '-Dgreenmail.users.login=email', '-Dgreenmail.preload.dir=letters', '-Dgreenmail.startup.timeout=60000', '-Dgreenmail.verbose', '-jar', 'greenmail.jar' -PassThru -NoNewWindow -RedirectStandardOutput mail.txt -RedirectStandardError mail-error.txt
  # (It gives up after two seconds if it is not told another time, and a busy computer needs more.)
  $ports = 3025, 3143, 8080; $watch = [Diagnostics.Stopwatch]::StartNew()
  while (($open = @($ports | Where-Object { Get-NetTCPConnection -State Listen -LocalPort $_ -ErrorAction Ignore })).Count -lt 3 -and $watch.Elapsed.TotalSeconds -lt 90 -and -not $mail.HasExited) { Start-Sleep -Milliseconds 500 }
  if ($open.Count -lt 3) { "FAIL  the mail server does not begin: $open"; Get-Content mail.txt, mail-error.txt -Tail 15; if (-not $mail.HasExited) { $mail.Kill() }; exit 1 }
  "the mail server began after $([int]$watch.Elapsed.TotalSeconds) s"
  # The app asks it through this one, which can send a letter at an exact moment (letters.ps1).
  $between = Start-Process python -ArgumentList "`"$PSScriptRoot/mail_between.py`"", 3243, 3143, 3025 -PassThru -NoNewWindow
}
$net = Start-Process python -ArgumentList "`"$PSScriptRoot/fake_net.py`"", 'net.txt' -PassThru -NoNewWindow
try {
  & "$PSScriptRoot/more.ps1" $Exe $Root mine.txt more $Out -Together 1 -Lines 500 -Twice -Limit 360
  $bad = $LASTEXITCODE
  if ($mail) {
    $there = try { @(Invoke-RestMethod 'http://127.0.0.1:8080/api/user/ron@mail.test/messages' -TimeoutSec 10) } catch { "$_" }
    if ("$($there.subject)" -match 'תשובה|שלום') { "PASS  the mail came to the server  $($there.subject)" } else { $bad++; "FAIL  the mail came to the server  $($there | Out-String)"; Get-Content mail.txt -Tail 15 }
    & "$PSScriptRoot/letters.ps1" $Exe $Root $Out; $bad += $LASTEXITCODE
  }
} finally {
  $net.Kill(); if ($mail) { $mail.Kill() }; if ($between) { $between.Kill() }
}
'What was asked of the podcast that there is not:'; Get-Content net.txt
exit $bad
