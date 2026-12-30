# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Who hears of a reminder of the calendar while closed: an app that may read the calendar, once.  An app whose right
# was taken back after the reminder was set hears nothing, not even that there is one.
#   reminded.ps1 <android-run.exe> <Android folder>     (after tests/people.txt, which installs the apps)
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$rights = "$Root/data/system/permissions"
function Get-Heard([string]$App) {
  @(Get-Content "$Root/data/user/0/$App/files/reminded.txt" -ErrorAction Ignore | Where-Object { [long]$_ -gt $since })
}
foreach ($app in 'checks', 'reads', 'lost', 'writes') {
  Check "$app is installed" (Test-Path "$Root/data/user/0/org.example.$app")
  'calendar=true' | Out-File "$rights/org.example.$app" -Encoding ascii
}
$written = "$Root/data/user/0/org.example.checks/files/written.txt"; Remove-Item $written -ErrorAction Ignore
$since = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so',
  '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose',
  '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=reminds;end', 'org.example.checks', 'wait=130000', 'quit') | ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
$p = [Diagnostics.Process]::Start($info); $said = $p.StandardError.ReadToEndAsync()
$watch = [Diagnostics.Stopwatch]::StartNew()
while (-not (Test-Path $written) -and $watch.Elapsed.TotalSeconds -lt 50) { Start-Sleep -Milliseconds 200 }
Check 'a reminder is set' (Test-Path $written) "after $([int]$watch.Elapsed.TotalSeconds) s"
Check 'and nobody has heard of it yet' (-not (Get-Heard 'org.example.lost') -and -not (Get-Heard 'org.example.reads'))
'calendar=false' | Out-File "$rights/org.example.lost" -Encoding ascii
if (-not $p.WaitForExit(170000)) { $p.Kill($true); Check 'it ends' $false }
$log = @("$($said.Result)" -split "`r?`n" | Where-Object { $_ -match 'PEOPLE|remind|REMINDER' } | Select-Object -Last 12) -join "`n"
foreach ($app in 'checks', 'reads') { $n = (Get-Heard "org.example.$app").Count; Check "$app may read the calendar and hears of it once" ($n -eq 1) "$n times`n$log" }
$n = (Get-Heard 'org.example.lost').Count; Check 'who lost the right hears nothing' ($n -eq 0) "$n times"
$n = (Get-Heard 'org.example.writes').Count; Check 'nor who may only write' ($n -eq 0) "$n times"
exit $script:failed
