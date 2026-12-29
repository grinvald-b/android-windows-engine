# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# "Sign in with Google" in an app: Google's services are another app in another box, and their screen comes over the window
# of this one, as on a phone.  Nobody signs in here: the person closes it, and the app hears that.
#   signin.ps1 <android-run.exe> <Android folder> <folder with com.google.android.gms.apk, com.android.vending.apk and app.example.signin.apk> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'app.example.signin'
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
. "$PSScriptRoot/sites.ps1"
function Wait-For([scriptblock]$What, [int]$Seconds) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while (-not (& $What)) { if ($timer.Elapsed.TotalSeconds -gt $Seconds) { return $false }; Start-Sleep -Milliseconds 100 }
  $script:took = '{0:n1} s' -f $timer.Elapsed.TotalSeconds; $true
}
function Get-Windows {
  $w = [IntPtr]::Zero
  while (($w = [W]::FindWindowEx([IntPtr]::Zero, $w, 'AndroidEngineWindow', $null)) -ne [IntPtr]::Zero) { if ([W]::IsWindowVisible($w)) { $w } }
}
function Close-Window($Window) { [void][W]::PostMessage($Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }

New-Item -ItemType Directory -Force "$Root/data/push" | Out-Null
foreach ($one in 'com.google.android.gms', 'com.android.vending', $app) {
  Copy-Item "$Apks/$one.apk" "$Root/data/push/"
  Check "$one is installed" ((Install "/data/push/$one.apk") -eq 0)
}
foreach ($way in 'button', 'accounts') {
  $began = Get-Date; $p = Start-App '--window', $app, "press=Google_$way", 'wait=60000'
  $own = [IntPtr]::Zero
  $good = Wait-For { $script:own = [W]::Started('AndroidEngineWindow', $p.Id); $own -ne [IntPtr]::Zero } 60
  Check "${way}: the app has a window" $good
  $good = Wait-For { $script:theirs = @(Get-Windows | Where-Object { $_ -ne $own }); $theirs.Count -gt 0 } 60
  Check "${way}: the screen of Google comes" $good $took
  if ($good) {
    Start-Sleep 5
    $theirs = @(Get-Windows | Where-Object { $_ -ne $own })
    Check "${way}: it stays until the person closes it" ($theirs.Count -gt 0)
    if ($theirs.Count) {
      Check "${way}: it is of another process" ([W]::Owner($theirs[0]) -ne [W]::Owner($own))
      $a = [W]::Seen($own); $b = [W]::Seen($theirs[0])
      Check "${way}: and where the app is" ([Math]::Abs($a.L - $b.L) -lt 40 -and [Math]::Abs($a.T - $b.T) -lt 40) "$a and $b"
      (Get-Picture $theirs[0]).Save("$Out/signin-$way.png")
    }
    $notes = @(Get-ChildItem $env:ANDROID_RUN_NOTES | Where-Object LastWriteTime -gt $began | Get-Content)
    $open = "$(($notes -match 'open (org\.microg|com\.google)[\w.]+Activity')[-1])"
    Check "${way}: it asks for an account" ($open -match 'signin|SignIn|login|Login') $open
    # The person does not want to.
    $good = Wait-For { $w = @(Get-Windows | Where-Object { $_ -ne $own }); if ($w.Count) { Close-Window $w[0]; Start-Sleep 1 }; $w.Count -eq 0 } 30
    Check "${way}: it can be closed" $good
    Start-Sleep 3
    Check "${way}: and the app is still there" ([W]::IsWindowVisible($own) -and -not $p.HasExited)
  }
  Close-Window $own
  Check "${way}: the app ends" ($p.WaitForExit(60000))
  if (-not $p.HasExited) { $p.Kill($true) }
  $said = $log.Result -split "`n"
  $heard = "$(($said -match 'I/signin: ')[-1])"
  Check "${way}: it heard that the person did not want to" ($heard -match 'ancel') $heard
  Check "${way}: and nothing else went wrong" (-not ($said -match 'intent sender failure|is not there|cannot ask this one')) "$(($said -match 'intent sender failure|is not there|cannot ask this one')[0])"
  if ($failed) {
    '==== the app'; $said | Select-String 'signin|engine: |phone:|Credential' | Select-Object -Last 50
    foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES | Where-Object LastWriteTime -gt $began) { "==== $($n.Name)"; Get-Content $n | Select-String 'engine: |phone:|Exception|signin' | Select-Object -Last 50 }
  }
  Close-All
}
if ($failed) { "$failed failed"; exit 1 }
exit 0
