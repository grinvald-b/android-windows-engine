# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Secrets of an app with the libraries that most apps have for it (EncryptedSharedPreferences and Tink): they are there after
# the app was closed, no file shows them, and without the key of the phone they stay closed.
#   vault.ps1 <android-run.exe> <Android folder> <folder with app.example.signin.apk>
param([string]$Exe, [string]$Root, [string]$Apks)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'app.example.signin'
. "$PSScriptRoot/sites.ps1"
$data = "$Root/data/user/0/$app"; $file = "$data/files/vault.txt"; $keys = "$Root/data/system/keys/$app"
$kinds = 'preferences', 'file', 'tink'

function Open-Vault([string]$Do) {
  Remove-Item $file -ErrorAction Ignore
  $p = Start-App '--window', "--intent=intent:#Intent;component=$app/org.example.signin.VaultActivity;S.do=$Do;end", $app
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while (-not ("$(Get-Content $file -ErrorAction Ignore)" -match 'all says done') -and -not $p.HasExited -and $timer.Elapsed.TotalSeconds -lt 90) { Start-Sleep -Milliseconds 200 }
  $script:lines = @(Get-Content $file -ErrorAction Ignore); $lines | ForEach-Object { "      $_" } | Out-Host
  $w = [W]::Started('AndroidEngineWindow', $p.Id); [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  if (-not $p.WaitForExit(60000)) { $p.Kill($true) }
  if ($lines.Count -lt 4) { $log.Result -split "`n" | Select-String 'Vault|Tink|Keystore|engine: \d|Exception' | Select-Object -Last 50 | Out-Host }
  Close-All
}
function Test-Vault([string]$When) { foreach ($one in $kinds) { Check "${When}: $one" ($lines -contains "$one says good") "$(($lines -match "^$one ")[0])" } }

New-Item -ItemType Directory -Force "$Root/data/push" | Out-Null
Copy-Item "$Apks/$app.apk" "$Root/data/push/"
Check 'the app is installed' ((Install "/data/push/$app.apk") -eq 0)
Open-Vault 'write'; Test-Vault 'written'
foreach ($time in 1..3) { Open-Vault 'read'; Test-Vault "start $time after that" }
# (The names, and all they could be written as.)
$secret = 'a secret that no file may show'
$shown = @(Get-ChildItem $data, $keys -Recurse -File | Where-Object {
  $bytes = [IO.File]::ReadAllBytes($_.FullName)
  [Text.Encoding]::Latin1.GetString($bytes).Contains($secret) -or [Text.Encoding]::Unicode.GetString($bytes).Contains($secret) -or [Text.Encoding]::Latin1.GetString($bytes).Contains([Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes($secret)).Substring(0, 36)) })
Check 'no file shows them' ((Test-Path "$data/files/vault.bin") -and -not $shown) "$($shown.Name)"
# The files of the app alone, as somebody would copy them to another computer.
$aside = "$keys.aside"; Move-Item $keys $aside
Open-Vault 'read'
foreach ($one in $kinds) { Check "without the keys of the phone: $one stays closed" ("$(($lines -match "^$one ")[0])" -match "^$one fails") "$(($lines -match "^$one ")[0])" }
if (Test-Path $keys) { Remove-Item $keys -Recurse }; Move-Item $aside $keys
Open-Vault 'read'; Test-Vault 'the keys are back'
if ($failed) { "$failed failed"; exit 1 }
exit 0
