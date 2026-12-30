# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The mouse of a computer and the fingers on its screen, in an app that knows only the gestures of a phone: the right button
# is a long press, the wheel with Ctrl is two fingers that make larger or smaller, and real fingers are as many as there are.
#   hands.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class Hand {
  [StructLayout(LayoutKind.Sequential)] public struct P { public int X, Y; }
  [StructLayout(LayoutKind.Sequential)] public struct R { public int L, T, R_, B; }
  [StructLayout(LayoutKind.Sequential)] public struct Finger {
    public int Type; public uint Id, Frame, Flags; public IntPtr Device, Window; public P At, Himetric, Raw, RawHimetric;
    public uint Time, History; public int Data; public uint Keys; public ulong Counter; public int Button, None;  // (there the inner part of the structure ends, at a multiple of 8)
    public uint TouchFlags, Mask; public R Contact, RawContact; public uint Orientation, Pressure;
  }
  [DllImport("user32", SetLastError = true)] static extern bool InitializeTouchInjection(uint most, uint seen);
  [DllImport("user32", SetLastError = true)] static extern bool InjectTouchInput(uint count, [In] Finger[] all);
  static void Must(bool good, string what) { if (!good) throw new Exception(what + ": error " + Marshal.GetLastWin32Error()); }
  public static void Begin() { Must(InitializeTouchInjection(4, 3), "InitializeTouchInjection"); }
  // at: x, y of each finger.  flags: what it does.
  public static void Touch(int[] at, uint[] flags) {
    var all = new Finger[flags.Length];
    for (int i = 0; i < all.Length; i++) {
      int x = at[2 * i], y = at[2 * i + 1];
      all[i] = new Finger { Type = 2, Id = (uint)i, Flags = flags[i], At = new P { X = x, Y = y }, Mask = 7, Orientation = 90, Pressure = 1000,
        Contact = new R { L = x - 2, T = y - 2, R_ = x + 2, B = y + 2 } };
    }
    Must(InjectTouchInput((uint)all.Length, all), "InjectTouchInput");
  }
}
'@
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; New-Item -ItemType Directory -Force $Out | Out-Null
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
$lines = [Collections.Concurrent.ConcurrentQueue[string]]::new()
function Open-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info)
  Register-ObjectEvent $p OutputDataReceived -MessageData $lines -Action { if ($EventArgs.Data) { $Event.MessageData.Enqueue($EventArgs.Data.Trim()) } } | Out-Null
  $p.BeginOutputReadLine()
  [pscustomobject]@{ Process = $p; Log = $p.StandardError.ReadToEndAsync() }
}
# What the app says of the next gesture.
function Read-Hands([scriptblock]$Do, [string]$Until = '^HANDS (up|cancel)') {
  $before = $lines.Count
  & $Do
  foreach ($i in 1..50) { $new = @($lines | Select-Object -Skip $before) -match '^HANDS'; if ($new -match $Until) { break }; Start-Sleep -Milliseconds 100 }
  @($lines | Select-Object -Skip $before) -match '^HANDS' -join '; '
}
# How much larger the app was told to be, as a number.
function Get-Scale([string]$Said) { if ($Said -match 'fingers 2, scale ([\d.]+)') { [double]::Parse($Matches[1], [cultureinfo]::InvariantCulture) } else { 0 } }
$a = $null
try {
  $first = Open-App '/data/checks.apk', 'quit'
  Check 'the app is installed' ($first.Process.WaitForExit(60000) -and $first.Process.ExitCode -eq 0)
  $a = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=hands;end', 'org.example.checks'
  $w = [IntPtr]::Zero
  foreach ($i in 1..200) { $w = [W]::Started('AndroidEngineWindow', $a.Process.Id); if ($w -ne [IntPtr]::Zero -or $a.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  Check 'the app has a window' ($w -ne [IntPtr]::Zero)
  Start-Sleep -Seconds 5
  Check 'it is in front' (Set-Front $w)
  $c = [W]::Client($w); $x = [int](($c.L + $c.R) / 2); $y = [int](($c.T + $c.B) / 2)
  [W]::Move($x, $y)
  $said = Read-Hands { [W]::Button($true); Start-Sleep -Milliseconds 60; [W]::Button($false) }
  Check 'the left button taps' ($said -match 'HANDS tap.*fingers 1' -and $said -notmatch 'long') $said
  $said = Read-Hands { [W]::Right($true); Start-Sleep -Milliseconds 60; [W]::Right($false) }
  Check 'a short click with the right button is a long press' ($said -match 'HANDS long at .*fingers 1' -and $said -notmatch 'tap') $said
  $said = Read-Hands { [W]::Right($true); Start-Sleep -Milliseconds 40; [W]::Right($false); Start-Sleep -Milliseconds 40; [W]::Button($true); Start-Sleep -Milliseconds 60; [W]::Button($false) } '^HANDS up.*'
  Start-Sleep -Milliseconds 800
  Check 'and the next click does not wait for it' ([bool](@($lines | Select-Object -Last 3) -match 'HANDS tap')) (@($lines | Select-Object -Last 4) -join '; ')
  $said = Read-Hands { [W]::Wheel(120) } '^HANDS wheel'
  Check 'the wheel goes up' ($said -match 'wheel 0\.0 1\.0') $said
  $said = Read-Hands { [W]::Hold(0x10, $true); Start-Sleep -Milliseconds 50; [W]::Wheel(-120); Start-Sleep -Milliseconds 50; [W]::Hold(0x10, $false) } '^HANDS wheel'
  Check 'with Shift it goes to the side' ($said -match 'wheel 1\.0 0\.0') $said
  foreach ($way in 1, -1) {
    $said = Read-Hands { [W]::Hold(0x11, $true); Start-Sleep -Milliseconds 50; foreach ($i in 1..3) { [W]::Wheel(120 * $way); Start-Sleep -Milliseconds 50 }; [W]::Hold(0x11, $false) }
    $scale = Get-Scale $said
    # (Three steps of 1.25; what the app does not count is the way that shows it that this is a pinch.)
    Check "with Ctrl it makes $(if ($way -gt 0) { 'larger' } else { 'smaller' })" ($(if ($way -gt 0) { $scale -gt 1.6 -and $scale -lt 2.4 } else { $scale -gt 0.4 -and $scale -lt 0.65 }) -and $said -match 'wrong:$') $said
    Check 'around the mouse' ($said -match 'around (\d+),(\d+)' -and [Math]::Abs([int]$Matches[1] - ($x - $c.L)) -le 3 -and [Math]::Abs([int]$Matches[2] - ($y - $c.T)) -le 60) "$said; the mouse at $($x - $c.L),$($y - $c.T)"
  }
  # A picture that is copied in Windows, as of the screen, and back.  (Red at its first corner and blue at the last.)
  Add-Type -AssemblyName System.Windows.Forms, System.Drawing
  $picture = [Drawing.Bitmap]::new(300, 200); $g = [Drawing.Graphics]::FromImage($picture); $g.Clear([Drawing.Color]::Red); $g.FillRectangle([Drawing.Brushes]::Blue, 150, 100, 150, 100); $g.Dispose()
  $control = { param([byte]$Key) [W]::Hold(0x11, $true); Start-Sleep -Milliseconds 50; [W]::Key($Key); [W]::Hold(0x11, $false) }
  [Windows.Forms.Clipboard]::SetImage($picture); Start-Sleep -Milliseconds 500
  $said = Read-Hands { & $control 0x56 } '^HANDS pasted'
  Check 'a picture of Windows is pasted into the app' ($said -match 'pasted image/png 300x200 ffff0000 ff0000ff, its type image/png') $said
  [Windows.Forms.Clipboard]::SetText('something else'); Start-Sleep -Milliseconds 500
  $said = Read-Hands { & $control 0x43 } '^HANDS copied'
  $back = $null
  foreach ($i in 1..50) { $back = try { [Windows.Forms.Clipboard]::GetImage() } catch { }; if ($back) { break }; Start-Sleep -Milliseconds 100 }
  Check 'a picture of the app is pasted into Windows' ($back -and $back.Width -eq 300 -and $back.Height -eq 200 -and $back.GetPixel(10, 10).ToArgb() -eq -65536 -and
    $back.GetPixel(290, 190).ToArgb() -eq -16776961) "$said; $($back.Width)x$($back.Height) $(if ($back) { $back.GetPixel(10, 10) }) $(if ($back) { $back.GetPixel(290, 190) }) $([Windows.Forms.Clipboard]::GetDataObject().GetFormats() -join ',')"
  # Words, also from an old program that copies them without Unicode.
  foreach ($way in 'UnicodeText', 'Text') {
    $words = if ($way -eq 'Text') { 'plain words' } else { "שלום`r`nworld" }
    [Windows.Forms.Clipboard]::SetText($words, $way); Start-Sleep -Milliseconds 500
    $said = Read-Hands { & $control 0x56 } '^HANDS pasted'
    Check "words of Windows are pasted into the app ($way)" ($said -match "words $($words.Length - ($words -split "`r").Count + 1) $([regex]::Escape(($words -replace "`r`n", '|')))$") $said
  }
  $said = Read-Hands { & $control 0x58 } '^HANDS copied'; $back = $null
  foreach ($i in 1..50) { $back = [Windows.Forms.Clipboard]::GetText(); if ($back -match 'of the app') { break }; Start-Sleep -Milliseconds 100 }
  Check 'words of the app are pasted into Windows' ($back -eq "מילים`r`nof the app") "$said; $back"
  # An app that wants a wide screen, as a film does, and then no more.
  function Get-Shape { $c = [W]::Client($w); "$($c.R - $c.L)x$($c.B - $c.T)" }
  $narrow = Get-Shape
  $said = Read-Hands { [W]::Key(0x4C) } '^HANDS size'; Start-Sleep -Milliseconds 700; $wide = Get-Shape
  Check 'the window turns for an app that wants to be wide' ($said -match "size $wide, wants 6" -and $wide -eq (($narrow -split 'x')[1, 0] -join 'x')) "$narrow, then $wide; $said"
  $said = Read-Hands { [W]::Key(0x4C) } '^HANDS size'; Start-Sleep -Milliseconds 700; $again = Get-Shape
  Check 'and back' ($said -match "size $again, wants -1" -and $again -eq $narrow) "$again; $said"
  $c = [W]::Client($w); $x = [int](($c.L + $c.R) / 2); $y = [int](($c.T + $c.B) / 2)
  [Hand]::Begin()
  $down = [uint32]0x10006; $move = [uint32]0x20006; $up = [uint32]0x40000
  $said = Read-Hands { [Hand]::Touch(($x, $y), ([uint32[]]$down)); Start-Sleep -Milliseconds 60; [Hand]::Touch(($x, $y), ([uint32[]]$up)) }
  Check 'a finger taps, once' (([regex]::Matches($said, 'HANDS tap')).Count -eq 1 -and $said -match 'fingers 1') $said
  Start-Sleep -Milliseconds 800  # (a second touch right after a tap is a double tap, and then Android measures up and down)
  $said = Read-Hands {
    [Hand]::Touch((($x - 30), $y, ($x + 30), $y), ([uint32[]]($down, $down)))
    # (Android counts only from 27 mm between the fingers on, 170 points of this window.)
    foreach ($i in 1..15) { Start-Sleep -Milliseconds 20; [Hand]::Touch((($x - 30 - 10 * $i), $y, ($x + 30 + 10 * $i), $y), ([uint32[]]($move, $move))) }
    Start-Sleep -Milliseconds 20
    [Hand]::Touch((($x - 180), $y, ($x + 180), $y), ([uint32[]]($up, $up)))
  }
  $scale = Get-Scale $said
  Check 'two fingers make larger' ($scale -gt 1.6 -and $scale -lt 3.5 -and $said -match 'wrong:$') $said
  # What plays is in the controls of Windows, and their buttons and the keys of a keyboard reach the app, also when it is not in front.
  # (An app that is open gets it in the same process, and here it has to be the one that ends.)
  $a.Process.Kill($true); $a.Process.WaitForExit(10000) | Out-Null; $w = [IntPtr]::Zero
  $player = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=plays;end', 'org.example.checks'
  $lines.Clear(); $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt 30 -and -not (@($lines) -match '^PLAYS ready')) { Start-Sleep -Milliseconds 200 }
  Start-Sleep -Seconds 2
  $ask = @'
[void][Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$as = [WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' } | Select-Object -First 1
function Wait($What, $Type) { $t = $as.MakeGenericMethod($Type).Invoke($null, @($What)); [void]$t.Wait(8000); $t.Result }
$all = Wait ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
foreach ($one in $all.GetSessions()) {
  $song = Wait ($one.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
  "SESSION $($one.GetPlaybackInfo().PlaybackStatus) $($song.Title) / $($song.Artist), picture $($null -ne $song.Thumbnail)"
  if ($args -and $song.Title -match 'song') { "PRESSED $(Wait ($one."$($args[0])"()) ([bool]))" }
}
'@
  $file = "$(Resolve-Path $Out)/ask.ps1"; $ask | Out-File $file -Encoding utf8
  function Get-Playing([string]$Press) { (& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $file @(if ($Press) { $Press }) 2>&1 | Out-String).Trim() }
  $now = Get-Playing
  Check 'the controls of Windows have what plays' ($now -match 'SESSION Playing a song / somebody, picture True') $now
  $asks = (powercfg.exe /requests | Out-String) -replace '\s+', ' '  # (what keeps this computer awake, and why)
  Check 'the screen stays on for it' ($asks -match 'DISPLAY: \[PROCESS\][^:]*android-run.*SYSTEM:') $asks
  $lines.Clear(); $pressed = Get-Playing 'TryPauseAsync'; Start-Sleep -Seconds 2; $now = Get-Playing
  Check 'their button reaches the app' ([bool](@($lines) -match '^PLAYS pause')) "$pressed; $(@($lines) -join '; ')"
  Check 'and they show that it stands' ($now -match 'SESSION Paused a song') $now
  $lines.Clear(); [W]::Key(0xB3); Start-Sleep -Seconds 2
  Check 'a key of the keyboard reaches it, once' ((@($lines) -match '^PLAYS play').Count -eq 1 -and -not (@($lines) -match '^PLAYS pause')) (@($lines) -join '; ')
  $lines.Clear(); [W]::Key(0xB0); Start-Sleep -Seconds 2
  $player.Process.Kill($true); $player.Process.WaitForExit(10000) | Out-Null; Start-Sleep -Milliseconds 500
  $asks = (powercfg.exe /requests | Out-String) -replace '\s+', ' '
  Check 'and no longer than that' ($asks -notmatch 'android-run') $asks
  Check 'and the one for the next song' ((@($lines) -match '^PLAYS next').Count -eq 1) (@($lines) -join '; ')
} catch {
  $_; $_.ScriptStackTrace; $script:failed++
} finally {
  if ($a) {
    $b = if ($w -ne [IntPtr]::Zero) { Get-Picture $w }; if ($b) { $b.Save("$(Resolve-Path $Out)/hands.png"); $b.Dispose() }
    if (-not $a.Process.HasExited) { $a.Process.Kill($true) }
    if ($player -and -not $player.Process.HasExited) { $player.Process.Kill($true) }
    if ($failed -and $player) { '==== log of what plays'; $player.Log.Result -split "`n" | Where-Object { $_ -match 'play|media|awake|xception' } | Select-Object -Last 40 }
    if ($failed) { '==== log'; $lines | Select-Object -Last 40; $a.Log.Result -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI]/|not done|Aconfig|hiddenapi' } | Select-Object -Last 60 }
  }
}
"$failed failed"
if ($failed) { exit 1 }
exit 0
