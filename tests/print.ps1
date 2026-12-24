# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Apps print on a printer of Windows that makes a PDF, and the pages of that are looked at.
#   print.ps1 <android-run.exe> <Android folder> <checks.apk> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Apk, [string]$Out)
$ErrorActionPreference = 'Stop'; $bad = 0
$printer = 'Microsoft Print to PDF'
Start-Service Spooler
if (-not (Get-Printer -Name $printer -ErrorAction Ignore)) {
  'the printer is not there yet'; Enable-WindowsOptionalFeature -Online -NoRestart -FeatureName Printing-PrintToPDFServices-Features | Out-Null
}
Get-Printer | ForEach-Object { "printer: $($_.Name), $($_.DriverName)" }
New-Item -ItemType Directory -Force more, "$Root/data/sent" | Out-Null; Copy-Item $Apk more/org.example.checks.apk
$paper = "$(Resolve-Path "$Root/data/sent")\printed.pdf"
$env:ANDROID_RUN_PRINTER = "$printer|$paper"
$checks = 'intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only='
$fake = Start-Process python -ArgumentList '-u', 'tests/fake_devices.py', 'fake.txt' -PassThru -NoNewWindow
try {
  "org.example.checks ${checks}documents,printing;end wait=20000 shot logged=printing:.STATE_COMPLETED" | Out-File print.txt -Encoding utf8
  & "$PSScriptRoot/more.ps1" $Exe $Root print.txt more $Out -Lines 60; $bad += $LASTEXITCODE
  Remove-Item $paper -ErrorAction Ignore
  # A site that prints by itself when it opens, as those of banks do.
  @('engine.browser:print intent=intent://localhost:8135/print#Intent;action=android.intent.action.VIEW;scheme=http;component=engine.browser/engine.home.BrowserActivity;end wait=15000 shot logged=printed.1.pages logged=printing:.STATE_COMPLETED',
    "org.example.checks:printed ${checks}what%20was%20printed;end wait=6000 shot") | Out-File print.txt -Encoding utf8
  & "$PSScriptRoot/more.ps1" $Exe $Root print.txt more $Out -Lines 60 -Together 1; $bad += $LASTEXITCODE
  # No printer: the app hears of it, and goes on.
  $env:ANDROID_RUN_PRINTER = "no such printer|$paper"
  'engine.browser:noprinter intent=intent://localhost:8135/print#Intent;action=android.intent.action.VIEW;scheme=http;component=engine.browser/engine.home.BrowserActivity;end wait=8000 shot logged=printing:.STATE_FAILED logged=no.printer.no.such.printer' |
    Out-File print.txt -Encoding utf8
  & "$PSScriptRoot/more.ps1" $Exe $Root print.txt more $Out -Lines 60; $bad += $LASTEXITCODE
} finally { $env:ANDROID_RUN_PRINTER = $null; $fake.Kill() }
exit $bad
