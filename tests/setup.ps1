# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Installs the engine as a person gets it, from an image of Google that is here
# already, compares the Android folder with the one made on Linux, opens the
# phone, installs an APK file with it, and removes everything.
#   setup.ps1 <Setup.exe> <system.img> <root.tar.gz of Linux> <an app.apk> <where to put pictures> <an app for ARM64.apk>
param([string]$Setup, [string]$Image, [string]$Packed, [string]$Apk, [string]$Out, [string]$Arm)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
New-Item -ItemType Directory -Force $Out | Out-Null
$Setup, $Image, $Packed, $Apk, $Out = $Setup, $Image, $Packed, $Apk, $Out | ForEach-Object { (Resolve-Path $_).Path }
$folder = Join-Path $env:RUNNER_TEMP 'טלפון של דנה'
function Run-Setup([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Setup)
  $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $true; $info.UseShellExecute = $false
  $p = [Diagnostics.Process]::Start($info); $said = $p.StandardOutput.ReadToEnd(); $p.WaitForExit()
  $script:said = $said; $p.ExitCode
}

# What a person sees.
$p = Start-Process $Setup -PassThru; $watch = [Diagnostics.Stopwatch]::StartNew()
# (Windows looks through a program that it sees for the first time, and a machine that is busy takes longer for that.)
while (-not $p.HasExited -and $p.MainWindowHandle -eq 0 -and $watch.Elapsed.TotalSeconds -lt 30) { Start-Sleep -Milliseconds 200; $p.Refresh() }
$after = [Math]::Round($watch.Elapsed.TotalSeconds, 1); Start-Sleep 1  # (it paints itself)
Check 'the setup opens' ($p.MainWindowHandle -ne 0) "$($p.MainWindowTitle) after $after s$(if ($p.HasExited) { ", it ended with $($p.ExitCode)" })"
if ($p.MainWindowHandle -ne 0) { Save (Get-Picture $p.MainWindowHandle) 'welcome'; Show 'welcome' }
if (-not $p.HasExited) { $p.Kill() }

$code = Run-Setup '/quiet', "/folder:$folder"
Check 'without an image it does not accept a licence itself' ($code -eq 2) "exit $code"
# A server that is busy for a moment is asked again; one that says no is not.  (The third answer is a file, but not the right one.)
$asks = powershell.exe -NoProfile -File "$PSScriptRoot/fetch.ps1" $Setup
"$asks"
Check 'a server that is busy for a moment is asked again' ("$asks" -match 'busy: 3 asks, InvalidDataException') "$asks"
Check 'and one that says no is asked once' ("$asks" -match 'no: 1 asks, WebException') "$asks"
$size = [regex]::Match([IO.File]::ReadAllText("$PSScriptRoot/../setup/Work.cs"), 'PagesSize = (\d+)').Groups[1].Value
Check 'the browser engine comes from a server that was busy twice' ($size -and "$asks" -match "good: 3 asks, nothing, $size bytes") "$asks"

$watch = [Diagnostics.Stopwatch]::StartNew()
$code = Run-Setup '/quiet', "/image:$Image", "/folder:$folder"
$said
Check 'it installs' ($code -eq 0) ('exit {0}, {1:n0} s' -f $code, $watch.Elapsed.TotalSeconds)
if ($code) { exit 1 }

# The same Android as on Linux.
$want = Join-Path $env:RUNNER_TEMP 'want'; New-Item -ItemType Directory $want | Out-Null
tar -C $want -xzf $Packed 2> $null
function Get-Files([string]$Base) {
  $all = @{}
  $Base = (Resolve-Path $Base).Path
  # (Links are lines of links.txt here.)
  Get-ChildItem $Base -Recurse -File -Force | Where-Object { -not $_.LinkType } | ForEach-Object { $all[$_.FullName.Substring($Base.Length + 1).Replace('\', '/')] = $_ }
  $all
}
$a = Get-Files $want; $b = Get-Files "$folder/root"
$less = @($a.Keys | Where-Object { -not $b.ContainsKey($_) } | Sort-Object)
$more = @($b.Keys | Where-Object { -not $a.ContainsKey($_) } | Sort-Object)
$other = @($a.Keys | Where-Object { $b.ContainsKey($_) -and ($a[$_].Length -ne $b[$_].Length -or
  (Get-FileHash $a[$_].FullName -Algorithm MD5).Hash -ne (Get-FileHash $b[$_].FullName -Algorithm MD5).Hash) } | Sort-Object)
"$($a.Count) files on Linux, $($b.Count) here"
'missing: ' + (($less | Select-Object -First 30) -join ' ')
'more: ' + (($more | Select-Object -First 30) -join ' ')
'other: ' + (($other | Select-Object -First 30) -join ' ')
# (The engine's own files are over those of Android; the list of properties is made here.)
Check 'it is made for this PC' (Test-Path "$folder/root/data/boot/made.txt") ('{0:n0} MB' -f ((Get-ChildItem "$folder/root/data/boot" -Recurse -File -ErrorAction Ignore | Measure-Object Length -Sum).Sum / 1MB))
$pages = @(Get-ChildItem "$folder/root/system/webview/*/base.apk" -ErrorAction Ignore); $sha = [regex]::Match((Get-Content "$PSScriptRoot/../tools/fetch_webview.sh" -Raw), '(?m)^sha=([0-9a-f]{64})').Groups[1].Value
Check 'the newer browser engine is there, whole' ($pages.Count -eq 1 -and (Get-FileHash $pages[0].FullName).Hash -eq $sha) "$($pages.FullName)"
Check 'and nothing of its way here' (-not (Test-Path "$folder/pages"))
Check 'nothing of Android is missing' ($less.Count -eq 0) $less.Count
Check 'nothing of Android is different' (@($other | Where-Object { $_ -notmatch '__properties__|build.prop|links.txt' }).Count -eq 0) $other.Count
Remove-Item -Recurse -Force "\\?\$want"

# The registry and the shortcut.
$command = (Get-ItemProperty 'HKCU:\Software\Classes\AndroidEngine.App\shell\open\command').'(default)'
Check 'APK files open with it' ($command -like "*$folder\Android.exe*%1*") $command
# (Not WScript.Shell, which knows no names in Hebrew.)
$shell = New-Object -ComObject Shell.Application
$sign = Get-ChildItem ([Environment]::GetFolderPath('Programs')), ([Environment]::GetFolderPath('DesktopDirectory')) -Filter *.lnk |
  Where-Object { $shell.Namespace($_.DirectoryName).ParseName($_.Name).GetLink.Path -eq "$folder\Android.exe" }
Check 'in the start menu and on the desktop' (@($sign).Count -eq 2) ($sign.Name -join ', ')
"mounts: $(Get-Content "$folder/root/mounts.txt" -Encoding utf8)"

# The phone.
$watch.Restart()
Start-Process "$folder\Android.exe"
$w = Wait-Window 'AndroidEngineWindow' 30
while ([W]::Title($w) -eq '' -and $watch.Elapsed.TotalSeconds -lt 40) { Start-Sleep -Milliseconds 50 }
Check 'the phone opens' ([W]::Title($w) -ne '') ('{0}, {1:n1} s' -f [W]::Title($w), $watch.Elapsed.TotalSeconds)
Save (Wait-Quiet $w) 'phone'; Show 'phone'
# What Windows does not allow is said once: "not now".
Click $w 148 400; Start-Sleep 2

# A double click on an APK file, with the phone open and then without it.
$file = Join-Path $env:RUNNER_TEMP 'אפליקציה & (1).apk'; Copy-Item $Apk $file
Start-Process $file
Start-Sleep 5
Check 'the phone that is open gets the file' (@(Get-Process android-run).Count -eq 1) "$(@(Get-Process android-run).Count) processes"
$first = Wait-Quiet $w; Save $first 'file'; Show 'file'
[void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); Start-Sleep 1
Check 'closing takes the window away' (-not [W]::IsWindowVisible($w))
$watch = [Diagnostics.Stopwatch]::StartNew()  # (it may still save something: at most 10 seconds)
while (@(Get-Process android-run -ErrorAction Ignore).Count -and $watch.Elapsed.TotalSeconds -lt 15) { Start-Sleep -Milliseconds 200 }
Check 'and then it ends' (@(Get-Process android-run -ErrorAction Ignore).Count -eq 0) ('{0:n1} s' -f $watch.Elapsed.TotalSeconds)
Start-Process $file
$w = Wait-Window 'AndroidEngineWindow' 30; Start-Sleep 6
$now = Wait-Quiet $w; Save $now 'again'
Check 'and without a phone that is open' (-not $first -or (Get-Far $first $now) -lt 20) ('{0:n1}' -f (Get-Far $first $now))
# The button "install" is under the name of the app.
Click $w 300 205; Start-Sleep 6
Save (Wait-Quiet $w) 'installed'; Show 'installed'
$apps = @(Get-ChildItem "$folder/root/data/app" -Directory -ErrorAction Ignore | ForEach-Object Name)
Check 'the app is installed' ($apps.Count -gt 0) "$apps"
Get-Process android-run -ErrorAction Ignore | ForEach-Object { [void]$_.CloseMainWindow() }; Start-Sleep 5

# An app that has code only for ARM64.
$boot = (Get-Content "$folder/root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
Copy-Item $Arm "$folder/root/data/arm.apk"
$said = & "$folder/android-run.exe" "$folder/root" /apex/com.android.art/bin/dalvikvm64 "-Xbootclasspath:$boot" "-Xbootclasspath-locations:$boot" '-Xusejit:false' `
  '-XX:NativeBridge=libengine_bridge.so' '-Xforce-nb-testing' '-Ximage:/data/boot/boot.art' '-Xmx512m' '-XX:HeapGrowthLimit=256m' '-XX:LargeObjectSpace=map' engine.Main --software --verbose /data/arm.apk written=/data/user/0/org.example.arm/files/done.txt quit 2>&1 | Out-String
$code = $LASTEXITCODE
$right = [regex]::Match($said, '(?m)^ARM64 \d+ passed, 0 failed')
$last = "$($said -split '\r?\n' -match '^(PASS|FAIL|ARM64|SPEED|ABILITIES) ' | Select-Object -Last 1)"
Check 'an app for ARM64 runs' ($right.Success -and $code -eq 0) "exit $code, the last line: $last"
$said -split '\r?\n' -match '^(ABILITIES|SPEED) '
if (-not $right.Success -or $code) { $said }
Remove-Item "$folder/root/data/arm.apk"

# Again over it: what apps keep stays.
$code = Run-Setup '/quiet', "/folder:$folder"; $said
Check 'an update keeps the apps' ($code -eq 0 -and (Test-Path "$folder/root/data/app/$($apps[0])")) "exit $code"
$code = Run-Setup '/quiet', '/uninstall', "/folder:$folder"; $said
Check 'removing keeps the data' ($code -eq 0 -and (Test-Path "$folder/root/data/app/$($apps[0])") -and -not (Test-Path "$folder/root/system")) "exit $code"
Check 'nor among the tasks of Windows' (-not (Get-ScheduledTask 'Android Engine *' -ErrorAction Ignore))
Check 'nothing of it is in the registry' (-not (Test-Path 'HKCU:\Software\Classes\AndroidEngine.App') -and -not (Test-Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\AndroidEngine'))
"$failed failed"
if ($failed) { exit 1 }
exit 0
