# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What an app tells comes as a message of Windows (runtime/message.cc): whose it is, its buttons, and an answer that
# the person writes right there.  Nothing of it stays when the app ends.
#   message.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
Add-Type 'using System.Runtime.InteropServices; public static class Quiet { [DllImport("shell32")] static extern int SHQueryUserNotificationState(out int s); public static int Now() { int s; SHQueryUserNotificationState(out s); return s; } }'
$Exe = (Resolve-Path $Exe).Path; $Root = (Resolve-Path $Root).Path
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = (Resolve-Path $Out).Path
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$may = "$Root/data/system/permissions/org.example.checks"; $before = if (Test-Path $may) { [IO.File]::ReadAllText($may) }
New-Item -ItemType Directory -Force (Split-Path $may) | Out-Null
'notifications=true' | Out-File $may -Encoding ascii
function Start-Notices {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so',
    '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window',
    '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=notices;end', '/data/checks.apk') | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $info.RedirectStandardOutput = $true
  $info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  [pscustomobject]@{ Process = $p; Said = $p.StandardOutput.ReadToEndAsync(); Log = $p.StandardError.ReadToEndAsync() }
}
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { $it = & $What; if ($it) { return $it }; Start-Sleep -Milliseconds 100 }
}
function Get-Window { foreach ($one in Get-Engines) { $w = [W]::Own('AndroidEngineWindow', $one.Id); if ($w -ne [IntPtr]::Zero) { return $w } } }
function Save-Screen([string]$Name) {
  $size = [Windows.Forms.Screen]::PrimaryScreen.Bounds.Size; $screen = [Drawing.Bitmap]::new($size.Width, $size.Height)
  [Drawing.Graphics]::FromImage($screen).CopyFromScreen(0, 0, 0, 0, $size); Save $screen $Name; Show $Name
}
$every = [Windows.Automation.Condition]::TrueCondition
function Get-Parts($Of) { @($Of.FindAll('Descendants', $every)) }
# The message that is at the edge of the screen now, if it has this text.  (Its window is above all others, and not among
# those that UI Automation lists.)
function Get-Message([string]$Text) {
  for ($w = [IntPtr]::Zero; ($w = [W]::FindWindowEx([IntPtr]::Zero, $w, 'Windows.UI.Core.CoreWindow', [NullString]::Value)) -ne [IntPtr]::Zero;) {
    if (-not [W]::IsWindowVisible($w)) { continue }
    try { $one = [Windows.Automation.AutomationElement]::FromHandle($w); $says = @(Get-Parts $one | ForEach-Object { $_.Current.Name }) } catch [Windows.Automation.ElementNotAvailableException] { continue }
    if ($says -match [regex]::Escape($Text)) { return $one }
  }
}
# The same once it is on the screen and stands still.  Before that, and after it went, Windows has its window and its
# words, but no place for them: the rectangle is empty, which is told as an infinite one.
function Get-ShownMessage([string]$Text) {
  $one = Get-Message $Text; if (-not $one) { $script:place = $null; return }
  try { $at = $one.Current.BoundingRectangle } catch [Windows.Automation.ElementNotAvailableException] { $script:place = $null; return }
  $size = [Windows.Forms.Screen]::PrimaryScreen.Bounds.Size; $was = $script:place; $script:place = $at
  if (-not $at.IsEmpty -and $at.Width -gt 0 -and $at.Height -gt 0 -and $at.IntersectsWith([Windows.Rect]::new(0, 0, $size.Width, $size.Height)) -and $at -eq $was) { $one }
}
function Invoke-Part($Part) { $Part.GetCurrentPattern([Windows.Automation.InvokePattern]::Pattern).Invoke() }
# What the person does with the message of grandma; it says what the app heard.
function Use-Message([string]$Name, [scriptblock]$What) {
  $app = Start-Notices
  $script:place = $null; $message = Wait-For { Get-ShownMessage 'סבתא' } 60; $at = $script:place
  $listed = @(Get-Messages)
  Save-Screen $Name | Write-Host
  if (-not $message) { Write-Host "   for '$Name' no message came to stand on the screen; its last place: $at" }
  if ($message) {  # (ChecksActivity draws it in one color, 0xFFE58A3C)
    $screen = [Drawing.Bitmap]::FromFile("$Out/$Name.png"); $script:face = 0
    for ($y = [Math]::Max(0, [int]$at.Top); $y -lt [Math]::Min($screen.Height, $at.Bottom); $y++) {
      for ($x = [Math]::Max(0, [int]$at.Left); $x -lt [Math]::Min($screen.Width, $at.Right); $x++) {
        $c = $screen.GetPixel($x, $y); if ([Math]::Abs($c.R - 0xE5) + [Math]::Abs($c.G - 0x8A) + [Math]::Abs($c.B - 0x3C) -lt 12) { $script:face++ }
      }
    }
    $screen.Dispose()
  }
  if ($message) {
    $parts = Get-Parts $message
    Write-Host "   $(($parts | ForEach-Object { "$($_.Current.ClassName) '$($_.Current.Name)' $($_.Current.AutomationId)" }) -join '; ')"
    & $What $parts
    Start-Sleep 3
  }
  $after = @(Get-Messages)
  $w = Get-Window; $front = $w -and [W]::GetForegroundWindow() -eq $w
  if ($w) { [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  $ended = $app.Process.WaitForExit(25000); if (-not $ended) { $app.Process.Kill($true) }
  $script:logs += $app
  [pscustomobject]@{ Listed = @($listed); Message = $message; After = $after; Front = $front; Ended = $ended; Said = [string]$app.Said.Result }
}
$logs = @()
$names = 'HKCU:\Software\Classes\AppUserModelId'
try {
  # A new person of Windows is not disturbed for the first hour, and that is what a machine of GitHub has.  It is switched off
  # in the list of messages, as a person does.  Never on a computer of somebody.
  if ($env:GITHUB_ACTIONS) {
    $bell = Get-Parts ([Windows.Automation.AutomationElement]::RootElement) | Where-Object { $_.Current.Name -match '^Notifications .*disturb' } | Select-Object -First 1
    if ($bell) { Invoke-Part $bell; Start-Sleep 3; Save-Screen 'list'; [W]::Key(0x20); Start-Sleep 1; Save-Screen 'list2'; [W]::Key(0x1B); Start-Sleep 1 }
    else { '   the bell does not say that nobody is disturbed' }
  }
  $one = Use-Message 'answer' {
    param($parts)
    $field = $parts | Where-Object { $_.Current.ControlType -eq [Windows.Automation.ControlType]::Edit } | Select-Object -First 1
    $send = $parts | Where-Object { $_.Current.Name -eq 'לענות' -and $_.Current.ControlType -eq [Windows.Automation.ControlType]::Button } | Select-Object -First 1
    if ($field -and $send) { $field.GetCurrentPattern([Windows.Automation.ValuePattern]::Pattern).SetValue('עוד שעה, "אמן" & <3'); Start-Sleep -Milliseconds 500; Save-Screen 'written' | Write-Host; Invoke-Part $send }
  }
  $grandma = @($one.Listed) -match 'סבתא'
  Check 'Windows has the three messages, and not the work that goes on' ($one.Listed.Count -eq 3 -and $grandma.Count -eq 1 -and -not (@($one.Listed) -match 'הורדה')) "$($one.Listed)"
  Check 'with the name of the app' (@($one.Listed -match '^Checks: ').Count -eq 3)
  Check 'a place to answer, and its buttons' ("$grandma" -match '<input id="answer" type="text".*content="לענות".*hint-inputId="answer".*content="נקרא"') "$grandma"
  $key = Get-ChildItem $names -ErrorAction Ignore | Where-Object PSChildName -like 'androidEngine.*' | Where-Object { $_.GetValue('DisplayName') -eq 'Checks' }
  $picture = "$($key.GetValue('IconUri'))"
  $size = if ($picture -and (Test-Path $picture)) { $image = [Drawing.Image]::FromFile($picture); "$($image.Width)x$($image.Height)"; $image.Dispose() }
  Check 'and its picture' ([bool]$size) "$picture, $size"
  Check 'nothing of it stays when the app ends' ($one.Ended -and @(Get-Messages).Count -eq 0) "$(Get-Messages)"
  if (-not $env:GITHUB_ACTIONS -and [Quiet]::Now() -eq 6) {  # (there it says 6 also when all of it is switched off)
    '   Windows does not disturb now, so nothing comes up: the rest is not looked at'
  } else {
    Check 'the message comes up on the screen' ([bool]$one.Message)
    Check 'with the face of who writes' ($face -gt 200) "$face points of its color"
    Check 'the app gets what the person wrote in it' ($one.Said -match 'NOTICE answered: עוד שעה, "אמן" & <3') (@($one.Said -split "`n" -match '^NOTICE') -join ' ')
    $two = Use-Message 'button' { param($parts) $parts | Where-Object { $_.Current.Name -eq 'נקרא' -and $_.Current.ControlType -eq [Windows.Automation.ControlType]::Button } | Select-Object -First 1 | ForEach-Object { Invoke-Part $_ } }
    Check 'the app hears of a button' ($two.Said -match 'NOTICE read') (@($two.Said -split "`n" -match '^NOTICE') -join ' ')
    $three = Use-Message 'open' { param($parts) $parts | Where-Object { $_.Current.ClassName -eq 'FlexibleToastView' -or $_.Current.AutomationId -eq 'NormalToastView' } | Select-Object -First 1 | ForEach-Object { Invoke-Part $_ } }
    Check 'the message opens what the app wants' ($three.Said -match 'NOTICE opened') (@($three.Said -split "`n" -match '^NOTICE') -join ' ')
    Check 'and goes away in Windows too' ($three.Message -and -not ($three.After -match 'סבתא') -and @($three.After).Count -eq 2) "$($three.After)"
  }
  # The app is removed, and Windows forgets its name.
  $info = [Diagnostics.ProcessStartInfo]::new($Exe); $Root, '--forget-boxes' | ForEach-Object { $info.ArgumentList.Add($_) }
  $p = [Diagnostics.Process]::Start($info); [void]$p.WaitForExit(30000)
  $left = @(Get-ChildItem $names -ErrorAction Ignore | Where-Object PSChildName -like 'androidEngine.*')
  Check 'nothing of the apps stays in Windows after they are removed' ($p.ExitCode -eq 0 -and $left.Count -eq 0 -and -not (Test-Path $picture)) "exit code $($p.ExitCode), $($left.PSChildName)"
} finally {
  Get-Engines | Stop-Process -Force
  if ($null -eq $before) { Remove-Item $may -ErrorAction Ignore } else { [IO.File]::WriteAllText($may, $before) }
  if ($failed) { foreach ($one in $logs) { '--- log'; [string]$one.Log.Result -split "`n" | Where-Object { $_ -match 'message|notif|engine: |Exception' } | Select-Object -Last 25 } }
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
