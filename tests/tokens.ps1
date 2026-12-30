# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# One account of Google, and two apps of two makers: each gets a token of its own, made for its name and its signature, also
# when it says that it is the other one, and neither can reach the account itself.  The account is of nobody, and the server
# that gives tokens is on this computer (fake_push.py).
#   tokens.ps1 <android-run.exe> <Android folder> <folder with com.google.android.gms.apk and com.android.vending.apk> <folder with tokens1.apk and tokens2.apk>
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Own)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $google = 'com.google.android.gms'; $apps = 'org.example.tokens', 'org.example.tokens2'
$work = New-Item -ItemType Directory -Force "$(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP })/tokens"
$told = "$work/told.txt"; Remove-Item $told -ErrorAction Ignore
. "$PSScriptRoot/sites.ps1"
New-Sites $work 'android.clients.google.com', 'android.googleapis.com', 'mtalk.google.com', 'firebaseinstallations.googleapis.com'
$server = Start-Process python -ArgumentList '-u', "`"$PSScriptRoot/fake_push.py`"", "`"$work/site.pem`"", "`"$work/key.pem`"", "`"$work/none.txt`"", "`"$told`"" -PassThru -NoNewWindow -RedirectStandardError "$work/server.txt"
$account = "$Root/data/system/boxes/$google/accounts.json"; $before = "$Root/data/system/accounts/accounts.json"
# Opens the app until it has said all, and gives its lines.
function Get-Said([string]$App, [string]$Other) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose',
    '--window', "--intent=intent:#Intent;component=$App/org.example.tokens.TokensActivity;S.other=$Other;end", $App) | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true; $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info); $script:log = $p.StandardError.ReadToEndAsync(); $lines = @(); $timer = [Diagnostics.Stopwatch]::StartNew()
  while (-not ($lines -match '^END')) {
    $next = $p.StandardOutput.ReadLineAsync()
    if (-not $next.Wait([Math]::Max(0, 180000 - [int]$timer.ElapsedMilliseconds)) -or $null -eq $next.Result) { break }
    $lines += $next.Result.Trim()
  }
  Close-All; if (-not $p.HasExited) { $p.Kill($true) }
  $lines
}

try {
  Wait-Sites
  New-Item -ItemType Directory -Force "$Root/data/push" | Out-Null
  foreach ($one in "$Apks/$google.apk", "$Apks/com.android.vending.apk", "$Own/tokens1.apk", "$Own/tokens2.apk") {
    $name = Split-Path $one -Leaf; Copy-Item $one "$Root/data/push/"
    Check "$name is installed" ((Install "/data/push/$name") -eq 0)
  }
  # An account as an older engine kept it, open to all.  The home screen gives it to Google's services.
  Remove-Item $account -ErrorAction Ignore; $began = Get-Date
  New-Item -ItemType Directory -Force (Split-Path $before) | Out-Null
  [IO.File]::WriteAllText($before, '[{"name":"nobody@example.com","type":"com.google","password":"the-word-of-nobody"}]')
  $p = Start-App '--window', 'engine.home'; $timer = [Diagnostics.Stopwatch]::StartNew()
  while ((Test-Path $before) -and $timer.Elapsed.TotalSeconds -lt 90) { Start-Sleep -Milliseconds 200 }
  Check 'the account of an older engine goes to the services of Google' (-not (Test-Path $before) -and (Test-Path $account)) "after $([int]$timer.Elapsed.TotalSeconds) s"
  Close-All
  $text = "$(Get-Content $account -Raw -ErrorAction Ignore)"
  Check 'and is closed there' ($text.StartsWith('sealed:') -and $text -notmatch 'nobody')
  if ($failed) {
    $log.Result -split "`n" | Select-String 'account|Exception' | Select-Object -Last 30
    foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES -ErrorAction Ignore | Where-Object LastWriteTime -gt $began) { "==== $($n.Name)"; Get-Content $n | Select-String 'engine: |phone:|account' | Select-Object -Last 40 }
  }
  # (The boxes have to be there before Windows lets them reach this computer.)
  foreach ($one in $apps) { $p = Start-App '--window', $one; [void](Wait-Window 'AndroidEngineWindow' 60); Start-Sleep 2; Close-All }
  Set-Free

  $tokens = @{}; $signs = @{}
  foreach ($app in $apps) {
    $other = @($apps -ne $app)[0]; $at = Get-Told; $began = Get-Date
    $lines = @(Get-Said $app $other)
    $asked = @(Get-Content $told -ErrorAction Ignore | Select-Object -Skip $at) -match '^auth '
    $tokens[$app] = "$($lines -match '^TOKEN ')" -replace '^TOKEN '; $signs[$app] = "$(($asked[0] -split ' ')[2])"
    Check "$app gets a token" ($tokens[$app] -match '^token-[0-9a-f]{40}$') $tokens[$app]
    Check "$app`: Google was asked for this app and for no other" ($asked.Count -gt 0 -and -not ($asked -notmatch "^auth $([regex]::Escape($app)) [0-9a-f]{40} good$")) ($asked -join ' | ')
    Check "$app`: a lie gives the same token" ($tokens[$app] -match '^token-' -and "$($lines -match '^LIE ')" -ceq "LIE $($tokens[$app])") "$($lines -match '^LIE ')"
    Check "$app`: in the name of another it gets none, and the person is asked" ($lines -ccontains 'OVERRIDE none [intent]') "$($lines -match '^OVERRIDE ')"
    $got = @($lines -match '^CHANGE ')
    Check "$app`: the account cannot be changed" ($got.Count -eq 5 -and -not ($got -notmatch ' refused$')) (($got -notmatch ' refused$') -join ' | ')
    foreach ($kind in 'REACH', 'PROGRAM') {
      $got = @($lines -match "^$kind ")
      Check "$app`: the account cannot be reached ($kind)" ($got.Count -eq 4 -and -not ($got -notmatch ' refused$')) (($got -notmatch ' refused$') -join ' | ')
    }
    Check "$app`: nor the word that opens it" ($lines -ccontains 'PASSWORD refused') "$($lines -match '^PASSWORD')"
    Check "$app`: the account is still closed" ("$(Get-Content $account -Raw -ErrorAction Ignore)".StartsWith('sealed:'))
    if ($failed) {
      $log.Result -split "`n" | Select-String 'account|Auth|engine: \d|Exception' | Select-Object -Last 40
      foreach ($n in Get-ChildItem $env:ANDROID_RUN_NOTES -ErrorAction Ignore | Where-Object LastWriteTime -gt $began) { "==== $($n.Name)"; Get-Content $n | Select-String 'account|Auth|phone:|Exception' | Select-Object -Last 40 }
      '==== the server'; Get-Content $told -ErrorAction Ignore | Select-Object -Last 20
    }
  }
  Check 'the two apps have two signatures' ($signs[$apps[0]] -and $signs[$apps[1]] -and $signs[$apps[0]] -ne $signs[$apps[1]])
  Check 'and two tokens' ($tokens[$apps[0]] -and $tokens[$apps[0]] -ne $tokens[$apps[1]])
  $again = "$(@(Get-Said $apps[0] $apps[1]) -match '^TOKEN ')" -replace '^TOKEN '
  Check 'after all that the first has its token still' ($again -match '^token-' -and $again -ceq $tokens[$apps[0]]) $again
} finally { Close-All; Stop-Process -Id $server.Id -ErrorAction Ignore }
if ($failed) { "$failed failed"; Get-Content "$work/server.txt" -ErrorAction Ignore | Select-Object -Last 20; exit 1 }
exit 0
