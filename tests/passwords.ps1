# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An app that keeps passwords, by the choice of the person: it is asked by another app, keeps what is written there
# when the person agrees, fills it in the next time, and gives nothing of one app to another.
#   passwords.ps1 <android-run.exe> <Android folder> <where to put pictures>     (after tests/people.txt, which installs the apps)
param([string]$Exe, [string]$Root, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; New-Item -ItemType Directory -Force $Out | Out-Null
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$settings = "$Root/data/system/settings.txt"
function Start-Steps([string]$Name, [string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so',
    '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--software') + $Words + 'quit' | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $info.RedirectStandardOutput = $true
  $info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info); $a = $p.StandardError.ReadToEndAsync(); $b = $p.StandardOutput.ReadToEndAsync()
  if (-not $p.WaitForExit(120000)) { $p.Kill($true); $p.WaitForExit(); Check "$Name ends" $false }
  $all = "$($b.Result)`n$($a.Result)"
  $script:last = @($all -split "`r?`n" | Where-Object { $_ -match '^(texts|before|FAIL)|VAULT|SIGNED|FILLING|passwords|AutofillService|\.Vault|fields|xception|^\s+at engine|not done: .*[Ff]ill' -and $_ -notmatch 'aconfig' } | Select-Object -Last 40) -join "`n"
  Get-ChildItem "$Root/data", "$Root/data/sent" -Filter 'fill-*.png' -ErrorAction Ignore | ForEach-Object { Move-Item -Force $_.FullName "$Out/$($_.Name)" }
  $all
}
function Get-Sign([string]$App) { "--intent=intent:#Intent;component=org.example.$App/org.example.checks.ChecksActivity;S.only=sign;end", "org.example.$App", 'wait=6000' }
Remove-Item -Force "$Root/data/user/0/org.example.checks/shared_prefs/vault.xml" -ErrorAction Ignore

$said = Start-Steps 'before' ((Get-Sign 'reads') + 'field=1', 'wait=2000')
Check 'nobody fills anything before the person chooses' ($said -match 'FILLING is off' -and $said -notmatch 'VAULT') $last

$said = Start-Steps 'the choice' ('--intent=intent:package:org.example.checks#Intent;action=android.settings.REQUEST_SET_AUTOFILL_SERVICE;component=engine.home/.SettingsActivity;end',
  'engine.home', 'wait=5000', 'texts', 'shot=/data/fill-ask.png', 'press=להשתמש_בה', 'wait=2000', 'shot=/data/fill-chosen.png')
Check 'the settings ask the person' ([bool]($said -match 'texts at .*Vault')) $last
Check 'and keep the choice' ([bool]([IO.File]::ReadAllText($settings) -match 'autofill_service\torg\.example\.checks%2F')) $last

$said = Start-Steps 'the first time' ((Get-Sign 'reads') + 'field=1', 'wait=9000', 'type=dana', 'field=2', 'wait=1500', 'type=open-sesame', 'wait=1000', 'press=Sign_in', 'wait=4000',
  'texts', 'shot=/data/sent/fill-save.png', 'press=שמירה', 'wait=6000')
Check 'the app that keeps passwords is asked, and says which app asks' ([bool]($said -match 'knows something for these fields')) $last
Check 'the person is asked whether to keep it' ([bool]($said -match 'texts at .*לשמור את הסיסמה')) $last
$file = "$Root/data/user/0/org.example.checks/shared_prefs/vault.xml"
$kept = if (Test-Path $file) { [IO.File]::ReadAllText($file) } else { '' }
Check 'and it is kept for that app' ($kept -match 'org\.example\.reads name">dana<' -and $kept -match 'org\.example\.reads secret">open-sesame<') "$kept`n$last"

$said = Start-Steps 'the second time' ((Get-Sign 'reads') + 'field=1', 'wait=9000', 'texts', 'shot=/data/sent/fill-list.png', 'press=Vault:_dana', 'wait=2000', 'press=Sign_in', 'wait=3000', 'texts')
"==== whole log"; ($said -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch 'aconfig|hiddenapi' } | Select-Object -Last 330 | ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) }) -join "`n"
Check 'the next time it is offered' ([bool]($said -match 'texts at .*Vault: dana')) $last
Check 'and fills both fields' ([bool]($said -match 'SIGNED with dana and open-sesame')) $last
Check 'and what is known already is not asked for again' ($said -notmatch 'texts at .*לשמור את הסיסמה') $last

$said = Start-Steps 'another app' ((Get-Sign 'writes') + 'field=1', 'wait=9000', 'texts')
Check 'another app is offered nothing of it' ($said -match 'knows something for these fields' -and $said -notmatch 'Vault: dana') $last

# (As a phone after the person has turned it off: nobody is asked any more.)
[IO.File]::WriteAllLines($settings, @([IO.File]::ReadAllLines($settings) -notmatch '\tautofill_service'))
$said = Start-Steps 'after' ((Get-Sign 'reads') + 'field=1', 'wait=3000', 'texts')
Check 'and nobody is asked after the person has turned it off' ($said -match 'FILLING is off' -and $said -notmatch 'Vault: dana') $last
foreach ($one in 'fill-save', 'fill-list') { if (Test-Path "$Out/$one.png") { Show $one } }
exit $script:failed
