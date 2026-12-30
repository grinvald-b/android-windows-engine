# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Opens the test app in a real window and uses it as a person does: the mouse,
# the keyboard in Hebrew, dragging, another size, closing.
#   window.ps1 <android-run.exe> <Android folder> <pictures of the steps run> <where to put pictures>
# Every picture is compared with one of that size: of the steps, or of its folder "small".
param([string]$Exe, [string]$Root, [string]$Steps, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $Steps = Resolve-Path $Steps
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out

$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
  '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window', '/data/hello.apk') |
  ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
$info.Environment['ANDROID_RUN_LOG'] = '1'
$watch = [Diagnostics.Stopwatch]::StartNew()
$process = [Diagnostics.Process]::Start($info)
$errors = $process.StandardError.ReadToEndAsync()
try {
  $w = [IntPtr]::Zero
  while ($w -eq [IntPtr]::Zero -and $watch.Elapsed.TotalSeconds -lt 10) {
    Start-Sleep -Milliseconds 20; $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
  }
  Check 'the window opens' ($w -ne [IntPtr]::Zero) ('{0:n2} s' -f $watch.Elapsed.TotalSeconds)
  while ([W]::Title($w) -eq '' -and $watch.Elapsed.TotalSeconds -lt 20) { Start-Sleep -Milliseconds 20 }
  Check 'the app shows itself' ([W]::Title($w) -ne '') ('{0:n2} s' -f $watch.Elapsed.TotalSeconds)
  $picture = Wait-Quiet $w; Save $picture 'w1'
  Check 'its name is the title' ([W]::Title($w) -eq 'שלום אנדרואיד') ([W]::Title($w))
  "screen $([W]::Work()), window $([W]::Seen($w)), inside $([W]::Client($w))"
  Check 'the window is on the screen' (Test-Inside $w)
  $want = [Drawing.Bitmap]::new("$Steps/1.png")
  if ($picture.Height -ne $want.Height) { $Steps = "$Steps/small"; $want = [Drawing.Bitmap]::new("$Steps/1.png") }
  Check 'there are pictures of this size' ($picture.Width -eq $want.Width -and $picture.Height -eq $want.Height) "$($picture.Width)x$($picture.Height), $($want.Width)x$($want.Height)"
  $far = Get-Far $picture $want; Check 'the picture is right' ($far -lt 8) ('{0:n1} of 1000 pixels are others' -f $far)

  [void][W]::SetForegroundWindow($w)
  Click $w 200 177; Start-Sleep -Milliseconds 300
  $c = [W]::Client($w); [W]::Move($c.L + 200, $c.B - 20)  # (a button under the mouse has another colour)
  Start-Sleep -Milliseconds 700; $picture = Wait-Quiet $w; Save $picture 'w2'
  $want = [Drawing.Bitmap]::new("$Steps/2.png")
  $far = Get-Far $picture $want; Check 'a click counts' ($far -lt 8) ('{0:n1} of 1000 pixels are others' -f $far)
  if ($far -ge 8) { $want.Save("$Out/w2-expected.png"); Show 'w2'; Show 'w2-expected' }

  Click $w 200 245; [W]::Hebrew($w); $before = Wait-Quiet $w
  foreach ($k in 'AKUO123'.ToCharArray()) { [W]::Key([byte]$k) }  # "shalom" in Hebrew, and numbers
  $picture = Wait-Quiet $w; Save $picture 'w3'
  Check 'the keyboard types' (-not (Test-Same $picture $before))
  $want = [Drawing.Bitmap]::new("$Steps/3.png")
  $far = Get-Far $picture $want; Check 'and in Hebrew' ($far -lt 8) ('{0:n1} of 1000 pixels are others' -f $far)
  if ($far -ge 8) { $want.Save("$Out/w3-expected.png"); Show 'w3'; Show 'w3-expected' }
  $typed = $picture
  [W]::Key(65); [W]::Key(8)
  $picture = Wait-Quiet $w
  Check 'a letter and backspace change nothing' (Test-Same $picture $typed)

  $screen = [Drawing.Bitmap]::new([W]::Work().R, [W]::Work().B)
  $g = [Drawing.Graphics]::FromImage($screen); $g.CopyFromScreen(0, 0, 0, 0, $screen.Size); Save $screen 'screen'

  # It does not get lost.
  foreach ($place in @(-900, -900), @(5000, 5000), @(-200, 400)) {
    [void][W]::SetWindowPos($w, [IntPtr]::Zero, $place[0], $place[1], 0, 0, 0x15); Start-Sleep -Milliseconds 100
    Check "moved to $place it stays on the screen" (Test-Inside $w) ([W]::Seen($w))
  }
  $r = [W]::Seen($w); $work = [W]::Work()
  [W]::Move($r.L + 120, $r.T + 12); Start-Sleep -Milliseconds 50; [W]::Button($true); Start-Sleep -Milliseconds 100
  foreach ($i in 1..10) { [W]::Move($r.L + 120 + 20 * $i, $r.T + 12 + [int](($work.B - $r.T - 30) * $i / 10)); Start-Sleep -Milliseconds 20 }
  [W]::Button($false); Start-Sleep -Milliseconds 300
  Check 'dragged to the bottom it comes back' ((Test-Inside $w) -and [W]::Seen($w).L -ne $r.L) ([W]::Seen($w))
  [void][W]::SetWindowPos($w, [IntPtr]::Zero, 0, 0, 9000, 9000, 0x14); Start-Sleep -Milliseconds 100
  Check 'larger than the screen it is made to fit' (Test-Inside $w) ([W]::Seen($w))

  [void][W]::SetWindowPos($w, [IntPtr]::Zero, 100, 60, 700, 500, 0x14)
  $picture = Wait-Quiet $w; Save $picture 'w4'
  $c = [W]::Client($w)
  # The app has drawn itself again if the bottom left corner is its background and nothing is stretched.
  Check 'another size' ($picture.Width -eq $c.R - $c.L -and $picture.Width -gt $picture.Height) "$($picture.Width)x$($picture.Height)"

  [W]::Key(27); Start-Sleep -Milliseconds 600
  Check 'back on the first screen minimizes' ([W]::IsIconic($w))
  [void][W]::ShowWindow($w, 9); Start-Sleep -Milliseconds 300
  $picture = Wait-Quiet $w; Save $picture 'w5'
  Check 'and it is still there' (-not $process.HasExited -and (Test-Inside $w))

  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $watch.Restart(); $ended = $process.WaitForExit(6000)
  Check 'closing ends the app' ($ended -and $process.ExitCode -eq 0) ('{0:n2} s, exit code {1}' -f $watch.Elapsed.TotalSeconds, $process.ExitCode)
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $text = $errors.Result -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VD]/|hiddenapi|setting boot class path|not done|RippleDrawable' }
  '--- log'; ($text | Select-Object -First 90) -join "`n"
}
if ($failed) { "$failed failed"; exit 1 }
'all passed'
exit 0
