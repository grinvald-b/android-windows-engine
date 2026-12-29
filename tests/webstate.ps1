# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What is left of the web between two starts of an app, and the way from a site back into its app: cookies and storage
# when the window is closed at once, windows that a page opens, cookies that the app takes, and addresses of a site that
# has an app (App Links).  The sites are on this computer; it changes its hosts file and its certificates, so it is only
# for a test machine.
#   webstate.ps1 <android-run.exe> <Android folder> <where to put pictures> [how often the window is closed]
param([string]$Exe, [string]$Root, [string]$Out, [int]$Times = 20)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'org.example.checks'
. "$PSScriptRoot/sites.ps1"
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
$work = New-Item -ItemType Directory -Force "$(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP })/sites"
$told = "$work/told.txt"; $links = "$work/assetlinks.json"; Remove-Item $told, $links -ErrorAction Ignore

New-Sites $work 'bank.test', 'login.test', 'shady.test'
$server = Start-Process python -ArgumentList '-u', "`"$PSScriptRoot/fake_sites.py`"", "`"$work/site.pem`"", "`"$work/key.pem`"", "`"$links`"", "`"$told`"" -PassThru -NoNewWindow -RedirectStandardError "$work/server.txt"

function Show-Page([string]$Page) { Start-App '--window', "--intent=intent:#Intent;component=$app/.Pages;S.page=$([uri]::EscapeDataString($Page));end", $app }
# The home screen asks the sites again once a week: here the last time was eight days ago.  Whether it asked, and wrote what they said.
function Ask-Again {
  $file = "$Root/data/system/links/$app"; $at = Get-Told; $old = (Get-Date).AddDays(-8); (Get-Item $file).LastWriteTime = $old
  $p = Start-App '--window', 'engine.home'
  $asked = (Wait-Told '^asked bank\.test' $at 60) -ne ''; $timer = [Diagnostics.Stopwatch]::StartNew()
  while ((Get-Item $file).LastWriteTime -lt $old.AddDays(1) -and $timer.Elapsed.TotalSeconds -lt 20) { Start-Sleep -Milliseconds 100 }
  Close-All
  if (-not $asked) { $log.Result -split "`n" | Select-Object -Last 40 | Write-Host }
  $asked -and (Get-Item $file).LastWriteTime -gt $old.AddDays(1)
}

try {
  Wait-Sites
  Check 'the app is installed' ((Install '/data/checks.apk') -eq 0)
  Check 'its sites are asked, and say nothing of it' ((Get-Content "$Root/data/system/links/$app" -ErrorAction Ignore | Select-Object -Skip 1) -join ', ' -eq 'no bank.test, no shady.test') "$(Get-Content "$Root/data/system/links/$app" -ErrorAction Ignore)"
  foreach ($one in $app, 'engine.browser') {
    $p = if ($one -eq $app) { Show-Page 'about:blank' } else { Start-App '--window', $one }; [void](Wait-Window 'AndroidEngineWindow' 30); Start-Sleep 2; Close-All
  }
  Set-Free

  # The window is closed as soon as the page has kept something.
  $lost = @{ cookie = 0; local = 0; database = 0 }; $rounds = 0
  foreach ($n in 1..($Times + 1)) {
    $at = Get-Told; $p = Show-Page "https://bank.test/keep?n=$n"
    $said = Wait-Told '^(kept|no database)' $at 60
    $w = [W]::Started('AndroidEngineWindow', $p.Id); [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
    if (-not $p.WaitForExit(30000)) { Check "it ends, time $n" $false; $p.Kill($true) }
    if ($said -notmatch "^kept $n had (\d+) (\d+) (\d+)$") { Check "the page, time $n" $false $said; ($log.Result -split "`n" | Select-Object -Last 60); break }
    if ($n -eq 1) { continue }
    $rounds++
    if ([int]$Matches[1] -ne $n - 1) { $lost.cookie++ }
    if ([int]$Matches[2] -ne $n - 1) { $lost.local++ }
    if ([int]$Matches[3] -ne $n - 1) { $lost.database++ }
  }
  Check "a cookie is there after each of $Times times" ($rounds -gt 0 -and $rounds -eq $Times -and $lost.cookie -eq 0) "lost $($lost.cookie) of $rounds"
  Check 'and what the page keeps by itself' ($rounds -gt 0 -and $rounds -eq $Times -and $lost.local -eq 0 -and $lost.database -eq 0) "localStorage lost $($lost.local), IndexedDB lost $($lost.database) of $rounds, $Times wanted"

  $at = Get-Told; $p = Show-Page 'https://bank.test/parts'
  $said = Wait-Told '^window' $at; Check 'a page opens a window, and hears from it' ($said -eq 'window other') $said
  $said = Wait-Told '^cookies' $at; Check 'the app has the cookies of its page' ($said -match 'who=dana') $said
  Close-All

  # The app shows a page in the browser as androidx.browser does it (Custom Tabs).
  $at = Get-Told; $p = Start-App '--window', "--intent=intent:#Intent;component=$app/.Pages;S.tab=$([uri]::EscapeDataString('https://login.test/tab'));end", $app
  $said = Wait-Told '^tabs: ' $at 60; Check 'the browser has the service for tabs, and says what it has not' ($said -eq 'tabs: ready 1 session 1 message -1') $said
  Check 'the page is in the browser' ((Wait-Told '^page https://login\.test/tab' $at 60) -ne '')
  $said = Wait-Told '^tab event 5' $at; Check 'the app hears that it is shown' ($said -ne '') $said
  Check 'and not that it is away' (@(Get-Content $told | Select-Object -Skip $at) -notcontains 'tab event 6')
  $w = [W]::Started('AndroidEngineWindow', $p.Id); [void][W]::SetForegroundWindow($w)
  $said = Wait-Told '^tab event 6' $at; Check 'back in the app, it hears that too' ($said -ne '') $said
  Close-All

  # A person says who they are at one site, and that sends them back to another, which has an app.
  $script:number = 100
  function Test-Way([string]$What, [string]$Site, [string]$Page, [string]$Who) {
    $script:number++; $to = "https://$Site/done?code=$number"; $at = Get-Told
    $p = Start-App '--window', "--intent=intent://login.test/${Page}?to=$([uri]::EscapeDataString($to))#Intent;scheme=https;action=android.intent.action.VIEW;end", 'engine.browser'
    if ($Page -eq 'start') {
      Check "$What`: the page is there" ((Wait-Told '^start' $at 60) -ne '')
      $w = [W]::Started('AndroidEngineWindow', $p.Id); [void][W]::SetForegroundWindow($w); $picture = Wait-Quiet $w
      Click $w ([int]($picture.Width / 2)) ([int]($picture.Height * 0.6))
    }
    $said = Wait-Told "^(app|page) .*code=$number" $at 60
    Check $What ($said -eq "$Who $to") $said
    if ($said -ne "$Who $to") {
      $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
      if ($w -ne [IntPtr]::Zero) { Save (Wait-Quiet $w) "way$number" }
    }
    Close-All
    if ($said -ne "$Who $to") { $log.Result -split "`n" | Select-String 'browser|links|open|Exception' | Select-Object -Last 40 }
  }
  Test-Way 'a site that says nothing of the app stays a page' 'bank.test' 'start' 'page'
  Copy-Item -LiteralPath "$Root/data/checks.apk" "$work/checks.apk"  # (Java there does not find a file with Hebrew in its path)
  $signer = & (Get-ChildItem "$env:ANDROID_HOME/build-tools/*/apksigner.bat" | Select-Object -Last 1) verify --print-certs "$work/checks.apk" | Select-String 'SHA-256 digest: ([0-9a-f]{64})' | ForEach-Object { $_.Matches[0].Groups[1].Value }
  $colons = ($signer.ToUpper() -replace '..(?!$)', '$&:')
  $list = { param($name, $by) ConvertTo-Json -Depth 5 @(@{ relation = @('delegate_permission/common.handle_all_urls'); target = @{ namespace = 'android_app'; package_name = $name; sha256_cert_fingerprints = @($by) } }) }
  [IO.File]::WriteAllText($links, (& $list $app ('00:' * 31 + '00')))
  Check 'the sites are asked again after a week' (Ask-Again)
  Check 'an app of another author is not the one of the site' ("$(Get-Content "$Root/data/system/links/$app")" -match 'no bank\.test')
  [IO.File]::WriteAllText($links, (& $list $app $colons))
  Check 'and once more' (Ask-Again)
  Check 'the site says that the app is its own' ("$(Get-Content "$Root/data/system/links/$app")" -match 'yes bank\.test no shady\.test') "$(Get-Content "$Root/data/system/links/$app")"
  Test-Way 'the way back opens the app' 'bank.test' 'start' 'app'
  Test-Way 'also when the site sends on at once' 'bank.test' 'login' 'app'
  Test-Way 'an app that only says so itself does not get the address' 'shady.test' 'start' 'page'
  $settings = "$Root/data/system/settings.txt"; $kept = if (Test-Path $settings) { [IO.File]::ReadAllText($settings) } else { '' }  # (there is none before the first of them)
  [IO.File]::WriteAllText($settings, $kept.TrimEnd("`n") + "`nglobal`tengine_links_off`t$app`n")
  Test-Way 'nor one that the person switched off' 'bank.test' 'start' 'page'
  [IO.File]::WriteAllText($settings, $kept)
} finally {
  Close-All; Stop-Process -Id $server.Id -ErrorAction Ignore; [void]$server.WaitForExit(5000)
  if ($failed) { '==== what the pages said'; Get-Content $told -Tail 60 -ErrorAction Ignore; '==== the server'; Get-Content "$work/server.txt" -Tail 20 -ErrorAction Ignore }
}
if ($failed) { "$failed failed"; exit 1 }
exit 0
