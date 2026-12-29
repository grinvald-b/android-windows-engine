# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What an app hears about Google's services: that they are missing when nobody installed them, that they are there when
# somebody did, and an honest error, soon, for what is not here: Google does not vouch for this device, and nothing says it does.
#   services.ps1 <android-run.exe> <Android folder> <folder with com.google.android.gms.apk, com.android.vending.apk and app.example.signin.apk>
param([string]$Exe, [string]$Root, [string]$Apks)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'app.example.signin'
. "$PSScriptRoot/sites.ps1"
$file = "$Root/data/user/0/$app/files/services.txt"

function Add-App([string]$Name) {
  Copy-Item "$Apks/$Name.apk" "$Root/data/push/"
  Check "$Name is installed" ((Install "/data/push/$Name.apk") -eq 0)
}
function Test-Services([string]$When, [int]$Expected) {
  Remove-Item $file -ErrorAction Ignore
  $began = Get-Date; $p = Start-App '--window', "--intent=intent:#Intent;component=$app/org.example.signin.ServicesActivity;end", $app
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while (-not ("$(Get-Content $file -ErrorAction Ignore)" -match 'all says done') -and -not $p.HasExited -and $timer.Elapsed.TotalSeconds -lt 90) { Start-Sleep -Milliseconds 200 }
  $lines = @(Get-Content $file -ErrorAction Ignore)
  $lines | ForEach-Object { "      $_" }
  $said = "$(($lines -match '^available ')[0])"
  Check "${When}: the app hears whether Google's services are there" ($said -match "^available says $Expected ") $said
  foreach ($one in 'integrity', 'safetynet', 'unknown') {
    $said = "$(($lines -match "^$one ")[0])"
    # (An answer would be one that somebody made up: nobody is signed in, and Google does not know this device.)
    Check "${When}: $one has a proper error" ($said -match "^$one fails" -and $said -notmatch 'without a number') $said.Substring(0, [Math]::Min(200, $said.Length))
    Check "${When}: and it comes soon" ($said -match ' after (\d+)$' -and [int]$Matches[1] -lt 30000)
  }
  Check "${When}: the app goes on" (-not $p.HasExited)
  $w = [W]::Started('AndroidEngineWindow', $p.Id); [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check "${When}: and ends when it is closed" ($p.WaitForExit(60000))
  if (-not $p.HasExited) { $p.Kill($true) }
  if ($failed) {
    '==== the app'; $log.Result -split "`n" | Select-String 'services|Integrity|SafetyNet|engine: \d|Exception' | Select-Object -Last 50
    foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES | Where-Object LastWriteTime -gt $began) { "==== $($n.Name)"; Get-Content $n | Select-String 'engine: \d|phone:|Exception|ntegrity|SafetyNet|DroidGuard' | Select-Object -Last 50 }
  }
  Close-All
}

New-Item -ItemType Directory -Force "$Root/data/push" | Out-Null
Add-App $app
# (9: Google's own library looks for its store first, and says this wherever there is none.)
Test-Services 'without them' 9
'com.google.android.gms', 'com.android.vending' | ForEach-Object { Add-App $_ }
Test-Services 'with them' 0
if ($failed) { "$failed failed"; exit 1 }
exit 0
