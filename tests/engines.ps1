# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Which browser engine apps get: the newest that can be read, the one before it for an app in which the newest does
# not start, and the one of the image when there is no other.
#   engines.ps1 <android-run.exe> <Android folder> <an engine that takes apps down.apk> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Bad, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Root = "$(Resolve-Path $Root)"; $failed = 0; $app = 'org.example.checks'; $newer = "$Root/system/webview"
$marks = "$Root/data/user/0/$app/code_cache/engine.webview"
function Check([string]$What, [bool]$Good, $Seen) { "$(if ($Good) { 'PASS' } else { 'FAIL'; $script:failed++ })  $What$(if ("$Seen") { ": $Seen" })" }
# An app shows a page.  What it said, and the version of Chromium that the page saw, or nothing.
function Show-Page {
  $script:said = (& "$PSScriptRoot/show.ps1" $Exe $Root $Out 90 '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=web%20page;end' /data/checks.apk wait=40000) -join "`n"
  $script:chrome = if ($said -match 'PASS web page: .*Chrome/(\d+)') { [int]$Matches[1] } else { 0 }
}
function Get-Marks { @(Get-ChildItem $marks -File -ErrorAction Ignore) }
# As if the starts until now had been a while ago.
function Set-Old { Get-Marks | ForEach-Object { $_.LastWriteTime = (Get-Date).AddMinutes(-5) } }

$good = @(Get-ChildItem $newer -Directory).Name
Check 'there is one newer engine' ($good.Count -eq 1) "$good"
Rename-Item $newer 'webview.away'; Show-Page; $first = $chrome; Rename-Item "$Root/system/webview.away" 'webview'
Check 'without it apps have the one of the image' ($first -gt 0) $first; if (-not $first) { $said }
Show-Page; $second = $chrome
Check 'with it they have the newer one' ($second -gt $first) $second; if ($second -le $first) { $said }
Check 'it started, and nothing is counted against it' ((Get-Marks).Count -eq 0) "$((Get-Marks).Name)"

New-Item -ItemType Directory "$newer/999999999" | Out-Null; Copy-Item $Bad "$newer/999999999/base.apk"
foreach ($n in 1..3) {
  Show-Page
  Check "an engine that takes the app down, time $n" ($chrome -eq 0 -and $said -match 'exit 77' -and (Get-Marks).Count -eq $n) "Chrome $chrome, $((Get-Marks).Count) marks, $([regex]::Match($said, 'exit [^\r\n]*').Value)"
  Set-Old
}
Show-Page
Check 'then the app goes back to the one before' ($chrome -eq $second) $chrome
Check 'and says why' ($said -match 'the browser engine 999999999 did not start') ([regex]::Match($said, '[^\n]*did not start[^\n]*').Value); if ($chrome -ne $second) { $said }
Show-Page; Check 'also the next time' ($chrome -eq $second) $chrome

# A file that broke off.
$whole = [IO.File]::OpenRead("$newer/$good/base.apk"); $part = [byte[]]::new(3MB); [void]$whole.Read($part, 0, $part.Length); $whole.Close()
[IO.File]::WriteAllBytes("$newer/999999999/base.apk", $part); Remove-Item $marks -Recurse
Show-Page
Check 'an engine that cannot be read is left out' ($chrome -eq $second) $chrome; if ($chrome -ne $second) { $said }
Check 'and that is said once' ([regex]::Matches($said, 'webview.999999999[^\n]*Exception').Count -eq 1) ([regex]::Matches($said, 'webview.999999999[^\n]*Exception').Count)
Remove-Item "$newer/999999999" -Recurse
"$failed failed"; if ($failed) { exit 1 }
exit 0
