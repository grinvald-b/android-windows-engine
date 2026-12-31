# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Uses the phone as a person does every day: finds an app on the home screen and
# opens it in a window of its own, minimizes, closes, and sees an app crash.
#   phone.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
Add-Type -AssemblyName System.Windows.Forms
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }  # (aot.ps1 -Make)
# What the apps say that another one opens.
$notes = "$Out/notes"; New-Item -ItemType Directory -Force $notes | Out-Null; $env:ANDROID_RUN_NOTES = (Resolve-Path $notes).Path
$script:logs = @(); $script:said = @()
function Start-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $info.RedirectStandardOutput = $true
  $info.StandardErrorEncoding = $info.StandardOutputEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info); $script:begun.Add($p)
  $script:logs += $p.StandardError.ReadToEndAsync(); $script:said += $p.StandardOutput.ReadToEndAsync()
  $p
}
function Send([string]$Keys) { [Windows.Forms.SendKeys]::SendWait($Keys); Start-Sleep -Milliseconds 150 }
function Wait-For([int]$Seconds, [scriptblock]$What) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
    $it = & $What
    if ($it) { return $it }
    Start-Sleep -Milliseconds 100
  }
}
# Those that began after this test did.
# (Windows gives the number of a process that has ended to a new one: only those that still run count.)
$early = @(Get-Process android-run -ErrorAction Ignore); $begun = [Collections.Generic.List[object]]::new()
[void]$early.Handle; $before = @($early | ForEach-Object Id)
function Get-Others { $known = @(@($early) + @($begun) | Where-Object { $_ -and -not $_.HasExited } | ForEach-Object Id); @(Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $known }) }
function Get-Window([int]$Id) { $w = [W]::Own('AndroidEngineWindow', $Id); if ($w -ne [IntPtr]::Zero) { $w } }
function Save-Screen([string]$Name) {
  $screen = [Drawing.Bitmap]::new([W]::Work().R, [W]::Work().B)
  [Drawing.Graphics]::FromImage($screen).CopyFromScreen(0, 0, 0, 0, $screen.Size); Save $screen $Name
}
# What Windows allows, and what the phone says of it.  This also leaves nothing new to be said: an earlier test may
# have opened the pages of Windows, which can change what it allows.
function Open-Home([string]$Picture) {
  $p = Start-App '--window', 'engine.home', 'wait=6000', 'texts', 'quit'
  $w = Wait-For 20 { Get-Window $p.Id }
  if ($w) { Save (Wait-Quiet $w) $Picture }
  [void]$p.WaitForExit(40000)
  if (-not $p.HasExited) { $p.Kill() }
  [string]$script:said[-1].Result
}
$mine = @()
$place = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\webcam'
$told = 'לא מאפשר עכשיו לאפליקציות.*מצלמה|does not allow apps to use.*camera'
if (-not (Test-Path $place)) { New-Item -Force $place | Out-Null }
$was = (Get-ItemProperty $place).Value
try {
  $about = "$Root/data/user/0/engine.home/shared_prefs/home.xml"
  if (Test-Path $about) {
    [IO.File]::WriteAllText($about, ([IO.File]::ReadAllText($about) -replace '<string name="blocked">[^<]*</string>'))
  }
  Set-ItemProperty $place Value Deny
  $one = Open-Home 'w1'; $two = Open-Home 'w2'
  Check 'the home screen says what Windows blocks' ($one -match $told) (($one -split "`n" -match 'texts at')[0])
  Check 'and says it once' ($two -match 'texts at' -and $two -notmatch $told)
  $first = Start-App '--software', '/data/checks.apk', 'quit'
  [void]$first.WaitForExit(40000)
  Check 'an app is installed' ($first.HasExited -and $first.ExitCode -eq 0)
  $phone = Start-App '--window', 'engine.home'; $mine += $phone.Id
  $w = Wait-For 20 { Get-Window $phone.Id }
  Check 'the home screen opens' ($null -ne $w)
  [void][W]::SetForegroundWindow($w)
  $picture = Wait-Quiet $w; Save $picture 'h1'
  $width = $picture.Width; $height = $picture.Height
  Click $w ([int]($width * 0.5)) ([int]($height * 0.255)); Start-Sleep -Milliseconds 600
  Send 'Checks'; Save (Wait-Quiet $w) 'h2'
  Click $w ([int]($width * 0.862)) ([int]($height * 0.374))
  $app = Wait-For 20 { Get-Others | Where-Object { Get-Window $_.Id } | Select-Object -First 1 }
  Check 'an app opens in a window of its own' ($null -ne $app)
  if ($app) {
    $a = Get-Window $app.Id
    Start-Sleep -Seconds 2
    Save (Get-Picture $a) 'h3'; Save-Screen 'h4'
    Check 'its window is inside the screen' (Test-Inside $a) ([W]::Seen($a))
    Check 'its window has its name' ([W]::Title($a) -match 'Checks') ([W]::Title($a))
    # The app asks for a folder now.  The person goes home, and the question must not lie over what is there.
    $question = Wait-For 30 { $q = [W]::Question($a); if ($q -ne [IntPtr]::Zero) { $q } }
    Check 'the app asks for a folder' ($null -ne $question) $(if ($question) { [W]::Title($question) })
    Check 'the home screen is in front again' (Set-Front $w) "in front: $([W]::Title([W]::GetForegroundWindow()))"
    Start-Sleep -Milliseconds 700
    Click $w ([int]($width * 0.862)) ([int]($height * 0.374)); Start-Sleep -Seconds 3
    $open = @(Get-Others | Where-Object { Get-Window $_.Id })  # (an app is two processes: box.cc)
    $front = [W]::GetForegroundWindow(); Save-Screen 'h4b'
    Check 'the second time the same app comes, with its question' ($open.Count -eq 1 -and $question -and $front -eq $question) "$($open.Count) apps, in front: $([W]::Title($front))"
    if ($question) { [void][W]::PostMessage($question, 0x466, [IntPtr]7, [IntPtr]::Zero) }  # IDNO
    Check 'without the question its window is in front' ([bool](Wait-For 10 { [W]::GetForegroundWindow() -eq $a })) "in front: $([W]::Title([W]::GetForegroundWindow()))"
    [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
    Check 'closing the app ends it' ([bool](Wait-For 15 { (Get-Others).Count -eq 0 }))
    Check 'and the home screen stays' (-not $phone.HasExited)
  }
  [void][W]::SetForegroundWindow($w); $one = Wait-Quiet $w
  [void][W]::ShowWindow($w, 6); Start-Sleep -Seconds 2
  Check 'it can be minimized' ([W]::IsIconic($w))
  [void][W]::ShowWindow($w, 9); Start-Sleep -Milliseconds 500; $two = Wait-Quiet $w; Save $two 'h5'
  Check 'and comes back as it was' ($one.Width -eq $two.Width -and (Get-Far $one $two) -lt 60) "$(Get-Far $one $two) in a thousand are different"
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closing the home screen ends it' ($phone.WaitForExit(15000))

  $words = '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=crash;end', 'org.example.checks'
  foreach ($again in $false, $true) {
    $app = Start-App $words; $mine += $app.Id
    $dialog = Wait-For 30 { $d = [W]::Own('#32770', $app.Id); if ($d -ne [IntPtr]::Zero) { $d } }
    Check 'a crash is told' ($null -ne $dialog) $(if ($dialog) { [W]::Title($dialog) })
    if (-not $dialog) { continue }
    Start-Sleep -Milliseconds 700; Save-Screen "h$(if ($again) { 7 } else { 6 })"
    [void][W]::PostMessage($dialog, 0x466, [IntPtr]$(if ($again) { 6 } else { 7 }), [IntPtr]::Zero)  # IDYES, IDNO
    Check 'then the app is gone' ($app.WaitForExit(15000)) "exit code $(if ($app.HasExited) { $app.ExitCode })"
    $new = Wait-For $(if ($again) { 20 } else { 3 }) { Get-Others | Where-Object { Get-Window $_.Id } | Select-Object -First 1 }
    Check $(if ($again) { 'and opens again when the person wants it' } else { 'and does not open by itself' }) ([bool]$new -eq $again)
    if ($new) { $new.Kill() }
  }

  # What an app keeps from pictures is black in a picture of the screen, and only as long as the app wants it.
  function Get-Dark([IntPtr]$Window) {
    $r = [W]::Client($Window); $b = [Drawing.Bitmap]::new($r.R - $r.L, $r.B - $r.T)
    [Drawing.Graphics]::FromImage($b).CopyFromScreen($r.L, $r.T, 0, 0, $b.Size)
    $n = 0; foreach ($x in 1..20) { foreach ($y in 1..20) { $p = $b.GetPixel([int]($b.Width * $x / 21), [int]($b.Height * $y / 21)); if ($p.R + $p.G + $p.B -lt 12) { $n++ } } }
    $n / 400
  }
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=a%20secret%20screen;end', 'org.example.checks'; $mine += $app.Id
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }  # (an app is two processes: box.cc)
  [void][W]::SetForegroundWindow($a)
  $dark = Wait-For 15 { $d = Get-Dark $a; if ($d -gt 0.98) { $d } }; Save-Screen 'h8'
  Check 'a secret screen is black in pictures' ($null -ne $dark) "now $(Get-Dark $a)"
  $light = Wait-For 15 { $d = Get-Dark $a; if ($d -lt 0.5) { "$d" } }; Save-Screen 'h9'
  Check 'and is seen again when it is no secret' ($null -ne $light) "now $(Get-Dark $a)"
  [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); [void]$app.WaitForExit(15000)

  # The notifications of an app are in the panel of the home screen: a button of one, one that opens the app, and all away.
  $may = "$Root/data/system/permissions/org.example.checks"; $before_may = if (Test-Path $may) { [IO.File]::ReadAllText($may) }
  'notifications=true' | Out-File $may
  [IO.File]::AppendAllText("$Root/data/system/settings.txt", "secure`tnotification_history_enabled`t1`n")
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=notices;end', 'org.example.checks'; $mine += $app.Id
  $posts = $said.Count - 1
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }
  Start-Sleep -Seconds 4
  $grandma = "press=$([char]0x2068)סבתא$([char]0x2069)"
  $phone = Start-App '--window', 'engine.home', 'wait=6000', 'shot=/data/n1.png', 'swipe=200,8,200,520', 'wait=3000', 'shot=/data/n2.png', 'texts', 'press=להציג_עוד', 'wait=800',
    'shot=/data/n3.png', 'texts', 'press=לענות', 'wait=800', 'type=עוד_שעה', 'wait=500', 'shot=/data/n6.png', 'press=שליחה', 'wait=800', 'press=נקרא', 'wait=1500', $grandma, 'wait=4000', 'texts', 'swipe=200,8,200,520', 'wait=2500', 'press=ניקוי_הכול', 'wait=2500', 'shot=/data/n4.png', 'texts',
    'key=4', 'wait=1500', 'shot=/data/n5.png', 'wait=16000', 'quit'
  $mine += $phone.Id; $w = Wait-For 20 { Get-Window $phone.Id }
  $front = Wait-For 40 { [W]::GetForegroundWindow() -eq $a -and $phone.TotalProcessorTime.TotalSeconds -gt 0 }
  Check 'a notification brings its app to the front' ([bool]$front) ([W]::Title([W]::GetForegroundWindow()))
  # At rest it has next to nothing to do.  (Its last 16 seconds; the notifications are looked at in them too.)
  $quiet = Wait-For 40 { Test-Path "$Root/data/n5.png" }; Start-Sleep -Seconds 2
  $from = $phone.TotalProcessorTime.TotalMilliseconds; Start-Sleep -Seconds 10; $phone.Refresh()
  $used = ($phone.TotalProcessorTime.TotalMilliseconds - $from) / 100
  Check 'the home screen at rest leaves the processor alone' ($quiet -and $used -lt 10) ('{0:n1}% of one processor' -f $used)
  [void]$phone.WaitForExit(30000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the panel has the notifications of the app' ($seen.Count -eq 4 -and $seen[0] -match 'סבתא.*משלוח 2.*משלוח 1.*הורדה של תמונות') $seen[0]
  Check 'more of one is seen when it is opened' ($seen[1] -match 'מחכים בחצר.*לענות.*נקרא') $seen[1]
  Check 'after "clear all" only what goes on is there' ($seen[3] -match 'הורדה של תמונות' -and $seen[3] -notmatch 'סבתא|משלוח') $seen[3]
  # What an app plays is in the panel too, with its buttons.
  # (The app is still open: this one hands its screen to that process and ends.)
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=plays;end', 'org.example.checks'; $mine += $app.Id
  if (-not $app.WaitForExit(30000)) { 'the open app does not take the screen' }; Start-Sleep -Seconds 4
  $phone = Start-App '--window', 'engine.home', 'wait=6000', 'swipe=200,8,200,520', 'wait=2500', 'shot=/data/m1.png', 'texts', 'press=השהיה', 'wait=3000', 'shot=/data/m2.png', 'texts', 'press=השיר_הבא', 'wait=1500', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(60000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the panel shows what an app plays' ($seen.Count -eq 2 -and $seen[0] -match 'a song.*somebody.*0:\d\d / 1:00.*השיר הקודם.*השהיה.*השיר הבא') $seen[0]
  Check 'and that it stands after the button' ($seen[1] -match 'a song.*נגינה' -and $seen[1] -notmatch 'השהיה') $seen[1]
  if (-not $app.HasExited) { $app.Kill($true); [void]$app.WaitForExit(10000) }
  # What the person changes in the settings reaches an app that is open behind them.
  $phone = Start-App '--window', '--intent=intent:#Intent;component=engine.home/.SettingsActivity;S.page=access;end', 'engine.home', 'wait=2500', 'press=טקסט_מודגש', 'wait=2000', 'shot=/data/n7.png',
    'press=טקסט_מודגש', 'wait=1000', 'press=גדול', 'wait=2000', 'press=רגיל', 'wait=2000',
    'press=טקסט_בניגודיות_גבוהה', 'wait=2000', 'shot=/data/n12.png', 'press=טקסט_בניגודיות_גבוהה', 'wait=1500', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(50000); if (-not $phone.HasExited) { $phone.Kill() }
  [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); if (-not $app.WaitForExit(15000)) { $app.Kill($true) }
  $told = [string]$said[$posts].Result
  $heard = @($told -split "`n" -match '^PLAYS' | ForEach-Object Trim) -join ' '
  Check 'the app hears its buttons' ($heard -match 'PLAYS pause PLAYS next') $heard
  # "Do not disturb" by hours that began a while ago: it is on by itself, and off by hand until they begin again.
  $settings = "$Root/data/system/settings.txt"; $minute = [int](Get-Date).TimeOfDay.TotalMinutes
  [IO.File]::AppendAllText($settings, "global`tengine_quiet_hours`t$(($minute + 1380) % 1440)-$(($minute + 60) % 1440)`n")
  $phone = Start-App '--window', 'engine.home', 'wait=5000', 'swipe=200,8,200,520', 'wait=2500', 'texts', 'press=נא_לא_להפריע', 'wait=1500', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  $hours = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'do not disturb begins by its hours, and ends by hand' ($hours.Count -eq 2 -and $hours[0] -match 'נא לא להפריע \| פועל' -and $hours[1] -match 'נא לא להפריע \| כבוי') ($hours -join ' // ')
  [IO.File]::WriteAllLines($settings, @(Get-Content $settings -Encoding utf8 | Where-Object { $_ -notmatch '\tengine_quiet_' }))
  # Buttons of an app that is closed: one shows a dialog, and one opens a screen of its app.
  $name = 'org.example.checks%2Forg.example.checks.Lamp%24'
  [IO.File]::AppendAllText($settings, "global`tengine_tiles`t${name}Asks%20${name}Opens`n")
  foreach ($which in 'כמה_אור', 'פתיחה') {
    $phone = Start-App '--window', 'engine.home', 'wait=5000', 'swipe=200,8,200,520', 'wait=2500', "press=$([char]0x2068)$which$([char]0x2069)", 'wait=20000', 'quit'
    $mine += $phone.Id
    $a = Wait-For 40 { Get-Others | ForEach-Object { Get-Window $_.Id } | Where-Object { [W]::IsWindowVisible($_) } | Select-Object -First 1 }
    Check "a button in the panel brings its app: $which" ($null -ne $a)
    if ($a) {
      $front = Wait-For 10 { [W]::GetForegroundWindow() -eq $a }
      Check "and to the front: $which" ([bool]$front) "in front: $([W]::Title([W]::GetForegroundWindow()))"
      Start-Sleep -Seconds 2; Save (Wait-Quiet $a) "tile-$($which.Length)"
      [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
      Check "and its window goes: $which" ([bool](Wait-For 15 { -not [W]::IsWindowVisible($a) }))
    }
    [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
    [void](Wait-For 20 { (Get-Others).Count -eq 0 })
  }
  [IO.File]::WriteAllLines($settings, @(Get-Content $settings -Encoding utf8 | Where-Object { $_ -notmatch '\tengine_tiles\t' }))
  $phone = Start-App '--window', '--intent=intent:#Intent;component=engine.home/.SettingsActivity;S.page=screen;end', 'engine.home', 'wait=2500', 'shot=/data/n8.png', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(30000); if (-not $phone.HasExited) { $phone.Kill() }
  $times = @([string]$said[-1].Result -split "`n" -match '^texts at')[0]; $kept = Get-Content "$Root/data/system/boxes/org.example.checks/front.txt" -ErrorAction Ignore | Select-Object -Last 1
  Check 'the time in front is kept and shown' ($kept -match '^\d{4}-\d\d-\d\d (\d+)$' -and [int]$Matches[1] -gt 3000 -and $times -match 'היום.*Checks.*(דק|פחות מדקה)') "$kept; $times"
  # The history has what was cleared, and not what only goes on.
  $phone = Start-App '--window', '--intent=intent:#Intent;component=engine.home/.SettingsActivity;S.page=past;end', 'engine.home', 'wait=2500', 'shot=/data/n9.png', 'texts', 'press=לשמור_היסטוריה', 'wait=1500', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(30000); if (-not $phone.HasExited) { $phone.Kill() }
  $past = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the history has the notifications that are gone' ($past.Count -eq 2 -and $past[0] -match 'סבתא.*משלוח 2.*משלוח 1' -and $past[0] -notmatch 'הורדה של תמונות') $past[0]
  Check 'and forgets them when it is switched off' ($past.Count -eq 2 -and $past[1] -notmatch 'סבתא|משלוח' -and -not (Test-Path "$Root/data/system/boxes/org.example.checks/past.txt")) $past[1]
  # A long press on a notification: from now on this app has no sound.  (Without it only the work that goes on has none.)
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=notices;end', 'org.example.checks'; $mine += $app.Id
  $loud = $logs.Count - 1
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }; Start-Sleep -Seconds 3
  $phone = Start-App '--window', 'engine.home', 'wait=5000', 'swipe=200,8,200,520', 'wait=2500', ($grandma -replace '^press', 'long'), 'wait=1200', 'shot=/data/n13.png', 'texts',
    'press=בשקט,_רק_כאן_בלוח', 'wait=1200', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  $ways = @([string]$said[-1].Result -split "`n" -match '^texts at')[0]
  [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); if (-not $app.WaitForExit(15000)) { $app.Kill($true) }
  $loud = ([string]$logs[$loud].Result -split "`n" -match 'it comes without a sound').Count
  Check 'a long press asks how an app may tell' ($ways -match 'עם צליל וחלון קופץ.*בשקט, רק כאן בלוח.*כיבוי ההתראות' -and
    [IO.File]::ReadAllText($settings) -match 'engine_silent_apps\torg\.example\.checks') $ways
  # "Force stop" and "clear the cache" on the page of an app that is open.
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=notices;end', 'org.example.checks'; $mine += $app.Id; $still = $logs.Count - 1
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }; Start-Sleep -Seconds 3
  $old = "$Root/data/user/0/org.example.checks/cache/old.bin"; New-Item -ItemType Directory -Force (Split-Path $old) | Out-Null; [IO.File]::WriteAllBytes($old, [byte[]]::new(3MB))
  $phone = Start-App '--window', '--intent=intent:package:org.example.checks#Intent;action=android.settings.APPLICATION_DETAILS_SETTINGS;component=engine.home/.SettingsActivity;end', 'engine.home', 'wait=3500', 'shot=/data/n10.png', 'texts',
    'press=עצירה', 'wait=3500', 'texts', 'swipe=200,600,200,100', 'wait=800', 'swipe=200,600,200,100', 'wait=1200', 'shot=/data/n11.png', 'press=ניקוי_המטמון', 'wait=2500', 'texts', 'quit'
  $mine += $phone.Id; $ended = $app.WaitForExit(25000); [void]$phone.WaitForExit(30000); if (-not $phone.HasExited) { $phone.Kill() }
  $pages = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the settings stop an app that is open' ($ended -and $app.ExitCode -eq 0 -and $pages.Count -eq 3 -and $pages[0] -match '\| עצירה \|' -and $pages[1] -notmatch '\| עצירה \|') "exit code $(if ($ended) { $app.ExitCode }); $($pages[1])"
  Check 'and clear its cache' ($pages[0] -match 'מטמון: .?[3-9]\.' -and $pages[2] -match 'מטמון: .?0\.' -and -not (Test-Path $old)) "$($pages[2])"
  if (-not $ended) { $app.Kill($true) }
  $still = ([string]$logs[$still].Result -split "`n" -match 'it comes without a sound').Count
  Check 'then all of its notifications are silent' ($loud -eq 1 -and $still -eq 4 -and $pages[0] -match 'התראות בשקט') "$loud before, $still now"
  [IO.File]::WriteAllLines($settings, @(Get-Content $settings -Encoding utf8 | Where-Object { $_ -notmatch '\tengine_silent_apps\t' }))
  # An app sends the person to the settings for something, and hears of it once they are back from there.
  $could = [IO.File]::ReadAllText($may)
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=settings;end', 'org.example.checks'; $mine += $app.Id; $answers = $logs.Count - 1
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }; [void][W]::SetForegroundWindow($a)
  foreach ($time in 1, 2) {
    $there = Wait-For 30 { Get-Others | ForEach-Object { Get-Window $_.Id } | Where-Object { $_ -ne $a -and [W]::GetForegroundWindow() -eq $_ } | Select-Object -First 1 }
    Check "the settings come to the front, time $time" ($null -ne $there)
    Start-Sleep -Seconds 3
    if ($time -eq 1) { [IO.File]::WriteAllText($may, ($could -replace '(?m)^allfiles=.*\r?\n?').TrimEnd() + "`nallfiles=true`n") }  # (as the settings write it)
    if ($there) { [void][W]::PostMessage($there, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
    [void](Wait-For 10 { -not $there -or -not [W]::IsWindowVisible($there) }); [void][W]::SetForegroundWindow($a); Start-Sleep -Seconds 1
  }
  Start-Sleep -Seconds 2
  [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); if (-not $app.WaitForExit(15000)) { $app.Kill($true) }
  $answers = [string]$said[$answers].Result
  Check 'the answer comes when the person leaves the settings' ($answers -match 'PASS settings: the answer') (($answers -split "`n" -match 'settings:') -join ' ')
  Check 'and an app that wants none goes on then' ($answers -match 'PASS settings: goes on') (($answers -split "`n" -match 'settings:') -join ' ')
  [IO.File]::WriteAllText($may, $could)
  # (Another app than the home screen may not write a picture into /data.)
  # The contacts: somebody new, and then an app that may not see them asks for one phone.
  $phone = Start-App '--window', 'engine.contacts', 'wait=6000', 'press=איש_קשר_חדש', 'wait=2000', 'field=1', 'type=אבי כהן', 'wait=300', 'field=2', 'type=052-0000000', 'wait=300', 'press=שמירה', 'wait=4000',
    'press=איש_קשר_חדש', 'wait=2000', 'field=1', 'type=דנה לוי', 'wait=300', 'field=2', 'type=050-0000000', 'wait=300', 'press=שמירה', 'wait=4000', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(80000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = [string](@([string]$said[-1].Result -split "`n" -match '^texts at')[0])
  if ($seen -notmatch 'אבי.כהן') { $seen = (@([string]$logs[-1].Result -split "`n" | Where-Object { $_ -match '^(engine: |\s+at (engine|android\.(content|app|database)|com\.android)|\S*(Exception|Error)\b)' -and $_ -notmatch 'not done|aconfig' }) | Select-Object -Last 60) -join "`n" }
  Check 'new people are in the contacts, by their names' ($seen -match 'אבי.כהן.*052-0000000.*דנה.לוי.*050-0000000') $seen
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=person;end', 'org.example.checks'; $mine += $app.Id; $answers = $logs.Count - 1
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Where-Object { [W]::Title($_) -notmatch 'אנשי קשר' } | Select-Object -First 1 }
  $there = Wait-For 30 { Get-Others | ForEach-Object { Get-Window $_.Id } | Where-Object { $_ -ne $a -and [W]::Title($_) -match 'אנשי קשר' } | Select-Object -First 1 }
  Check 'the contacts come when an app asks for somebody' ($null -ne $there)
  if ($there) { Start-Sleep -Seconds 4; Save (Wait-Quiet $there) 'contacts-pick'; Set-Front $there; Click $there 200 150 }
  [void](Wait-For 10 { -not $there -or -not [W]::IsWindowVisible($there) }); Start-Sleep -Seconds 5
  [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); if (-not $app.WaitForExit(15000)) { $app.Kill($true) }
  $people = [string]$logs[$answers].Result -split "`n" -match '^PEOPLE' | ForEach-Object Trim
  Check 'the app gets the one that was chosen' (($people -join ', ') -match 'picked: -1 אבי.כהן.*052-0000000') ($people -join ', ')
  Check 'and nobody else, and may not change it' (($people -join ', ') -match 'the others: not allowed, PEOPLE the next one: not allowed, PEOPLE writing: not allowed') ($people -join ', ')
  $looks = @($told -split "`n" -match '^LOOK' | ForEach-Object Trim)
  Check 'an open app hears at once of bold and larger text' (($looks -join ', ') -match 'weight 300 size 1\.0.*weight 0 size 1\.0.*weight 0 size 1\.2.*weight 0 size 1\.0') ($looks -join ', ')
  Check 'and of words with a high contrast' (($looks -join ', ') -match 'strong words true.*strong words false') ($looks -join ', ')
  foreach ($what in 'answered: עוד.שעה', 'read', 'opened', 'gone 2', 'gone 3') { Check "the app hears of it: $what" ($told -match "NOTICE $what") }
  Get-ChildItem "$Root/data" -Filter 'n*.png' | ForEach-Object { Move-Item -Force $_.FullName $Out }
  if ($null -eq $before_may) { Remove-Item $may } else { [IO.File]::WriteAllText($may, $before_may) }

  # A widget: put on the home screen while its app is closed.  Its button, its list and its text reach the app, and it has its look after the home screen was closed.
  $may = "$Root/data/system/widgets.txt"; $box = "$Root/data/system/boxes/org.example.checks/widgets"
  [void](Wait-For 50 { (Get-Others).Count -eq 0 })
  Check 'the app of the widget is closed' ((Get-Others).Count -eq 0)
  $phone = Start-App '--window', 'engine.home', 'wait=5000', 'long=Checks', 'wait=2000', "press=ווידג'טים", 'wait=2500', 'shot=/data/v1.png', 'texts', 'press=הוספה:_Counter', 'wait=12000', 'shot=/data/v2.png', 'texts',
    'press=+', 'wait=3000', 'press=row_1', 'wait=3000', 'shot=/data/v3.png', 'texts', 'long=row_0', 'wait=1500', 'shot=/data/v4.png', 'texts', 'press=צר_יותר', 'wait=4000', 'shot=/data/v5.png', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(80000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the widgets of an app are in a list' ($seen[0] -match 'Counter.*4 × 2.*Counts what is pressed.*Asking widget') $seen[0]
  Check 'a widget has its look' ($seen[1] -match '0 pressed, wide, nothing.*row 0.*row 1') $seen[1]
  Check 'its button and its list reach the app' ($seen[2] -match '2 pressed, wide, row-1') $seen[2]
  Check 'a long press asks what to do with it' ($seen[3] -match 'צר יותר.*גבוה יותר.*הסרה ממסך הבית') $seen[3]
  Check 'the app hears of another size' ($seen[4] -match '2 pressed, narrow, row-1') $seen[4]
  Get-Others | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1
  $phone = Start-App '--window', 'engine.home', 'wait=6000', 'shot=/data/v6.png', 'texts', 'press=2_pressed,_narrow,_row-1', 'wait=9000', 'quit'
  $mine += $phone.Id; $app = Wait-For 40 { Get-Others | Where-Object { Get-Window $_.Id } | Select-Object -First 1 }
  Check 'its text opens a screen of the closed app' ($null -ne $app); Save-Screen 'v7'
  [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the widget has its look before its app runs' ($seen[0] -match '2 pressed, narrow, row-1.*row 0') $seen[0]
  Get-Others | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1
  # One that asks first: without an answer it is not there, also when the home screen was closed meanwhile.
  $had = @(Get-Content $may).Count
  $phone = Start-App '--window', 'engine.home', 'wait=5000', 'long=Checks', 'wait=2000', "press=ווידג'טים", 'wait=2500', 'press=הוספה:_Asking_widget', 'wait=9000', 'quit'
  $mine += $phone.Id; $app = Wait-For 40 { Get-Others | Where-Object { Get-Window $_.Id } | Select-Object -First 1 }
  [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }; $asked = @(Get-Content $may).Count
  Get-Others | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1
  $phone = Start-App '--window', 'engine.home', 'wait=6000', 'quit'; $mine += $phone.Id; [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  Check 'without an answer there is no widget' ($app -and $asked -eq $had + 1 -and @(Get-Content $may).Count -eq $had) "$had, while it asks $asked, then $(@(Get-Content $may).Count)"
  Get-Others | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1
  # Then with one, and both away.
  $phone = Start-App '--window', 'engine.home', 'wait=5000', 'long=Checks', 'wait=2000', "press=ווידג'טים", 'wait=2500', 'shot=/data/v8.png', 'press=הוספה:_Asking_widget', 'wait=14000', 'texts', 'shot=/data/v9.png', 'quit'
  $mine += $phone.Id; $app = Wait-For 40 { Get-Others | Where-Object { Get-Window $_.Id } | Select-Object -First 1 }
  if ($app) { $a = Get-Window $app.Id; Start-Sleep -Seconds 2; $picture = Get-Picture $a; Save $picture 'v10'; Click $a ([int]($picture.Width / 2)) ([int]($picture.Height / 2)) }
  Check 'a widget asks what it shall show' ($null -ne $app)
  [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'and shows what was chosen' ($seen[0] -match 'chosen for it') $seen[0]
  Get-Others | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1
  $phone = Start-App '--window', 'engine.home', 'wait=5000', 'long=chosen_for_it', 'wait=1500', 'press=הסרה_ממסך_הבית', 'wait=1500', 'long=row_0', 'wait=1500', 'press=הסרה_ממסך_הבית', 'wait=5000', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(50000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  $left = @(Get-Content $may -ErrorAction Ignore).Count, @(Get-Content "$box/list" -ErrorAction Ignore).Count, @(Get-ChildItem $box -Filter *.look -ErrorAction Ignore).Count
  $enabled = [string](Get-Content "$Root/data/user/0/org.example.checks/shared_prefs/widget.xml" -Raw -ErrorAction Ignore)
  Check 'both can be taken away' ($seen[0] -notmatch 'pressed|chosen' -and "$left" -eq '1 0 0' -and $enabled -match 'name="enabled" value="false"') "$left $enabled"
  Get-Others | Stop-Process -Force -ErrorAction Ignore; Start-Sleep -Seconds 1
  # An app offers its widget itself: the home screen asks the person.
  $phone = Start-App '--window', 'engine.home', 'wait=22000', 'shot=/data/v11.png', 'texts', 'press=הוספה', 'wait=9000', 'shot=/data/v12.png', 'texts', 'long=row_0', 'wait=1500', 'press=הסרה_ממסך_הבית', 'wait=3000', 'quit'
  $mine += $phone.Id; $at = $said.Count - 1; [void](Wait-For 30 { Get-Window $phone.Id }); Start-Sleep -Seconds 4
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=offer;end', 'org.example.checks', 'wait=35000', 'quit'
  $mine += $app.Id; [void]$phone.WaitForExit(60000); if (-not $phone.HasExited) { $phone.Kill() }; [void]$app.WaitForExit(40000); if (-not $app.HasExited) { $app.Kill() }
  $seen = @([string]$said[$at].Result -split "`n" -match '^texts at'); $offer = @([string]$said[-1].Result -split "`n" -match '^OFFER') -join '; '
  Check 'an app offers its widget, and the home screen asks' ($seen[0] -match 'Counter.*Checks.*מבקשת להוסיף' -and $offer -match 'OFFER true true') "$($seen[0]) $offer"
  Check 'after a yes it is there, and the app hears so' ($seen[1] -match 'pressed, wide.*row 0' -and $offer -match 'taken true') "$($seen[1]) $offer"
  Get-ChildItem "$Root/data" -Filter "v*.png" | ForEach-Object { Move-Item -Force $_.FullName $Out }
  Get-Others | Stop-Process -Force -ErrorAction Ignore

  # An app that reads the notifications of others: only after the person allowed it in the settings, and it is closed when they come.
  $listeners = '--intent=intent:#Intent;action=android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS;component=engine.home/.SettingsActivity;end'
  $heard = "$Root/data/user/0/org.example.checks/files/heard.txt"; if (Test-Path $heard) { Remove-Item $heard }
  $phone = Start-App '--window', $listeners, 'engine.home', 'wait=3000', 'press=Reader_of_notices', 'wait=1500', 'shot=/data/r1.png', 'texts', 'press=לאפשר', 'wait=2000', 'shot=/data/r2.png', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  $asks = @([string]$said[-1].Result -split "`n" -match '^texts at')[0]
  Check 'the person allows an app to read notifications' ($asks -match 'קודי כניסה.*לאפשר' -and [IO.File]::ReadAllText($settings) -match 'enabled_notification_listeners\torg\.example\.checks%2F') $asks
  $second = Start-App '--software', '/data/checks37.apk', 'quit'; [void]$second.WaitForExit(40000)
  'notifications=true' | Out-File "$Root/data/system/permissions/org.example.checks37"
  $posting = '--window', '--intent=intent:#Intent;component=org.example.checks37/org.example.checks.ChecksActivity;S.only=notices;end', 'org.example.checks37'
  $app = Start-App $posting; $mine += $app.Id; $posts = $said.Count - 1
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }
  $all = { if (Test-Path $heard) { [IO.File]::ReadAllText($heard) } else { '' } }
  [void](Wait-For 40 { (& $all) -match 'posted .*סבתא' -and (& $all) -match 'removed' }); Start-Sleep -Seconds 3
  if ($a) { [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }; if (-not $app.WaitForExit(15000)) { $app.Kill($true) }
  [void](Wait-For 15 { (& $all) -match 'removed .*סבתא' })
  $told = [string]$said[$posts].Result; $now = & $all; $line = $now -replace '\r?\n', ' // '
  Check 'it hears of them while it is closed' ($now -match '^connected' -and $now -match 'posted org\.example\.checks37 סבתא: מתי אתם מגיעים\? importance 4 picture True' -and
    $now -match 'posted org\.example\.checks37 הורדה של תמונות: .* importance 2') $line
  Check 'it can clear one' ($now -match 'removed org\.example\.checks37 משלוח 1 because 10' -and $told -match 'NOTICE gone 2') $line
  Check 'and press a button of one' ($told -match 'NOTICE read') ($told -split "`n" -match 'NOTICE' -join '; ')
  Check 'it hears that they went away with their app' ($now -match 'removed org\.example\.checks37 סבתא because') $line
  $phone = Start-App '--window', $listeners, 'engine.home', 'wait=3000', 'press=Reader_of_notices', 'wait=2000', 'shot=/data/r3.png', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  Get-Others | Stop-Process -Force -ErrorAction Ignore; $before_off = & $all
  $app = Start-App $posting; $mine += $app.Id
  $a = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }; Start-Sleep -Seconds 8
  Check 'without that it hears nothing' ($a -and (& $all) -eq $before_off -and [IO.File]::ReadAllText($settings) -notmatch 'enabled_notification_listeners') (& $all).Substring($before_off.Length)
  if ($a) { [void][W]::PostMessage($a, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }; if (-not $app.WaitForExit(15000)) { $app.Kill($true) }
  Get-Others | Stop-Process -Force -ErrorAction Ignore
  Get-ChildItem "$Root/data" -Filter 'r?.png' | ForEach-Object { Move-Item -Force $_.FullName $Out }

  # A keyboard of an app on the screen: the person chooses it in the settings, and types with it in another app.
  $phone = Start-App '--window', '--intent=intent:#Intent;action=android.settings.INPUT_METHOD_SETTINGS;component=engine.home/.SettingsActivity;end', 'engine.home', 'wait=3000', 'texts', 'press=Three_keys', 'wait=1500', 'shot=/data/b1.png', 'texts', 'press=להשתמש_בה', 'wait=2000', 'shot=/data/b2.png', 'texts', 'quit'
  $mine += $phone.Id; [void]$phone.WaitForExit(40000); if (-not $phone.HasExited) { $phone.Kill() }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the settings have the keyboards of apps' ($seen[0] -match 'המקלדת של המחשב.*Three keys') $seen[0]
  Check 'the person hears what a keyboard can see' ($seen[1] -match 'סיסמאות') $seen[1]
  Check 'and chooses it' ([IO.File]::ReadAllText($settings) -match 'default_input_method\torg\.example\.checks%2F\.Typing') ((@(Get-Content $settings) -match 'input_method') -join ' ')
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks37/org.example.checks.ChecksActivity;S.only=field;end', 'org.example.checks37', 'wait=45000', 'texts', 'quit'
  $mine += $app.Id; $types = $said.Count - 1; $w = Wait-For 30 { @($app) + (Get-Others) | ForEach-Object { Get-Window $_.Id } | Select-Object -First 1 }
  if ($w) {
    [void](Set-Front $w); Start-Sleep -Seconds 5
    $c = [W]::Client($w); $width = $c.R - $c.L; $height = $c.B - $c.T
    Click $w ([int]($width / 2)) ([int]($height * 0.1)); Start-Sleep -Seconds 10; Save (Get-Picture $w) 'b3'
    foreach ($n in 1, 2) { Click $w ([int]($width / 6)) ([int]($height * 0.85)); Start-Sleep -Milliseconds 1500 }
    Click $w ([int]($width / 2)) ([int]($height * 0.85)); Start-Sleep -Seconds 2; Save (Get-Picture $w) 'b4'
    Click $w ([int]($width * 5 / 6)) ([int]($height * 0.85)); Start-Sleep -Seconds 2; Save (Get-Picture $w) 'b5'
    Click $w ([int]($width / 2)) ([int]($height * 0.1)); Start-Sleep -Seconds 3; Save (Get-Picture $w) 'b6'
  }
  if (-not $app.WaitForExit(50000)) { $app.Kill() }
  $told = @([string]$said[$types].Result -split "`n" -match '^(FIELD|KEYBOARD)' | ForEach-Object Trim); $line = $told -join ' // '
  Check 'the app makes room for the keyboard' ($line -match 'FIELD keyboard (29|30|31) true') $line
  Check 'what the person types there is in the field' ($line -match 'FIELD text \[שלום שלום \]') $line
  Check 'the keyboard goes when the person puts it away, and comes again' ($line -match 'keyboard (29|30|31) true.*FIELD text.*keyboard 0 false.*keyboard (29|30|31) true') $line
  Get-ChildItem "$Root/data" -Filter 'b?.png' | ForEach-Object { Move-Item -Force $_.FullName $Out }
  Get-Others | Stop-Process -Force -ErrorAction Ignore
  [IO.File]::WriteAllLines($settings, @(Get-Content $settings -Encoding utf8 | Where-Object { $_ -notmatch 'input_method|show_ime' }))

  # Wallpapers.  A closed app draws one: the person looks at it, says yes, touches it, and it rests while another window is in front.
  $kept = [IO.File]::ReadAllText($settings); $wall = "$Root/data/user/0/org.example.checks/files/wall.txt"; if (Test-Path $wall) { Remove-Item $wall }
  $all = { if (Test-Path $wall) { [IO.File]::ReadAllText($wall) } else { '' } }
  # The colour of the place where there is the least on the home screen: its edge under the middle.  (The line may be there, so what most of it has.)
  $edge = {
    param($Name) $b = [Drawing.Bitmap]::new("$Out/$Name.png"); if ($b.Width -lt 10) { $b.Dispose(); return 'no window' }
    $most = ([int]($b.Height * 0.52)..[int]($b.Height * 0.64) | ForEach-Object { $b.GetPixel(4, $_) } | Group-Object | Sort-Object Count -Descending)[0].Group[0]
    $b.Dispose(); '{0},{1},{2}' -f $most.R, $most.G, $most.B
  }
  function Find-Live { Get-Others | ForEach-Object { Get-Window $_.Id } | Where-Object { $title = [W]::Title($_); $title -and $title -notmatch 'Checks' } | Select-Object -First 1 }
  $phone = Start-App '--window', '--intent=intent:#Intent;component=engine.home/.LiveActivity;end', 'engine.home', 'wait=4000', 'texts', 'shot=/data/w1.png', 'press=Moving_line', 'wait=14000', 'texts', 'shot=/data/w2.png', 'quit'
  $mine += $phone.Id; $w = Wait-For 30 { Get-Window $phone.Id }; if ($w) { [void](Set-Front $w) }
  [void]$phone.WaitForExit(60000); if (-not $phone.HasExited) { $phone.Kill() }
  Get-ChildItem "$Root/data" -Filter 'w?.png' | ForEach-Object { Move-Item -Force $_.FullName $Out }
  $seen = @([string]$said[-1].Result -split "`n" -match '^texts at')
  Check 'the live wallpapers are in a list' ($seen[0] -match 'Moving line.*Checks') $seen[0]
  $color = & $edge 'w2'; $line = (& $all) -replace '\r?\n', ' // '
  Check 'the person sees it before it is chosen' ($seen[1] -match 'קביעה כטפט' -and $color -match '^0,20\d,8\d$') "$color $line"
  Check 'it knows that it is only looked at' ($line -match '^begins to be looked at // size (\d+)x(\d+) density') $line
  # (The process between the apps ends 20 s after them.)
  [void](Wait-For 50 { (Get-Others).Count -eq 0 }); Check 'its app ends with the home screen' ((Get-Others).Count -eq 0 -and (& $all) -match 'ends\s*$') ((& $all) -replace '\r?\n', ' // ')
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=live;end', 'org.example.checks', 'wait=9000', 'quit'; $mine += $app.Id
  $w = Wait-For 40 { Find-Live }; if ($w) { [void](Set-Front $w); Start-Sleep -Seconds 10; $picture = Get-Picture $w; Save $picture 'w3' }
  Check 'an app shows its own to the person' ($w -and (& $edge 'w3') -match '^0,20\d,8\d$') $(if ($w) { & $edge 'w3' })
  Get-Others | Stop-Process -Force -ErrorAction Ignore; if (-not $app.WaitForExit(20000)) { $app.Kill() }
  Remove-Item $wall -ErrorAction Ignore
  $phone = Start-App '--window', '--intent=intent:#Intent;component=engine.home/.LiveActivity;end', 'engine.home', 'wait=4000', 'press=Moving_line', 'wait=8000', 'press=קביעה_כטפט', 'wait=2000', 'quit'
  $mine += $phone.Id; $w = Wait-For 30 { Get-Window $phone.Id }; if ($w) { [void](Set-Front $w) }
  [void]$phone.WaitForExit(60000); if (-not $phone.HasExited) { $phone.Kill() }
  Check 'the person chooses it' ([IO.File]::ReadAllText($settings) -match 'engine_wall\tl\S*org\.example\.checks') ((@(Get-Content $settings) -match 'engine_wall') -join ' ')
  [void](Wait-For 50 { (Get-Others).Count -eq 0 }); Remove-Item $wall -ErrorAction Ignore
  $phone = Start-App '--window', 'engine.home', 'wait=150000', 'quit'; $mine += $phone.Id
  $w = Wait-For 30 { Get-Window $phone.Id }; if ($w) { [void](Set-Front $w) }
  [void](Wait-For 30 { (& $all) -match 'drawn 40' }); Start-Sleep -Seconds 1; Save (Get-Picture $w) 'w4'; Start-Sleep -Milliseconds 700; Save (Get-Picture $w) 'w5'
  Check 'the home screen has it' ((& $edge 'w4') -match '^\d,1[678]\d,7\d$' -and (& $all) -match '^begins\r?\n') "$(& $edge 'w4') $((& $all) -replace '\r?\n', ' // ')"
  $one = [Drawing.Bitmap]::new("$Out/w4.png"); $two = [Drawing.Bitmap]::new("$Out/w5.png")
  $moved = @(0..([Math]::Min($one.Height, $two.Height) - 1) | Where-Object { $one.GetPixel(4, $_) -ne $two.GetPixel(4, $_) }).Count; $one.Dispose(); $two.Dispose()
  Check 'and it moves' ($moved -ge 12) "$moved lines"
  $c = [W]::Client($w); Click $w 6 ([int](($c.B - $c.T) * 0.6)); [void](Wait-For 10 { (& $all) -match 'touched' }); Start-Sleep -Seconds 1; Save (Get-Picture $w) 'w6'
  Check 'it hears of a touch' ((& $all) -match 'touched' -and (& $edge 'w6') -match '^3\d,8\d,2[12]\d$') (& $edge 'w6')
  $other = Start-Process notepad -PassThru; [void](Wait-For 15 { $other.Refresh(); $other.MainWindowHandle -ne [IntPtr]::Zero }); [void](Set-Front $other.MainWindowHandle)
  [void](Wait-For 15 { (& $all) -match 'not seen after' }); $rests = & $all; Start-Sleep -Seconds 4
  Check 'it rests while the person works in another window' ($rests -match 'not seen after' -and (& $all) -eq $rests) ((& $all) -replace '\r?\n', ' // ')
  $other.Kill(); [void](Set-Front $w); [void](Wait-For 15 { (& $all).Length -gt $rests.Length })
  Check 'and goes on after that' ((& $all).Substring($rests.Length) -match '^seen') ((& $all).Substring($rests.Length) -replace '\r?\n', ' // ')
  # Another app gives a picture, while the home screen is open, and then while it is closed.
  foreach ($time in 1, 2) {
    $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=picture;end', 'org.example.checks', 'wait=9000', 'quit'; $mine += $app.Id
    if (-not $app.WaitForExit(50000)) { $app.Kill() }
    # (The app that draws the wallpaper runs already, and its screen comes there.)
    $told = @(@([string]$said[-1].Result -split "`n") + @(if ($time -eq 1) { Get-ChildItem $notes | Get-Content }) -match '^WALL')[0]
    Check "an app gives a picture, time $time" ($told -match 'supported true, for a lock screen 0, for the home screen true') $told
    $has = Wait-For 20 { [IO.File]::ReadAllText($settings) -match 'engine_wall\tp0\r?\n' }
    Check "the phone takes it, time $time" ([bool]$has) ((@(Get-Content $settings) -match 'engine_wall') -join ' ')
    if ($time -eq 1) {
      [void](Set-Front $w); Start-Sleep -Seconds 3; Save (Get-Picture $w) 'w7'
      Check 'the home screen has the picture' ((& $edge 'w7') -match '^1\d\d,\d,\d$') (& $edge 'w7')
      Check 'the live one ends' ((& $all) -match 'ends\s*$') ((& $all) -replace '\r?\n', ' // ')
      if (-not $phone.HasExited) { $phone.Kill() }; Get-Others | Stop-Process -Force -ErrorAction Ignore; [IO.File]::WriteAllText($settings, $kept); Start-Sleep -Seconds 1
    }
  }
  Get-Others | Stop-Process -Force -ErrorAction Ignore; [IO.File]::WriteAllText($settings, $kept)

  # A game that lies on its side, in a true window: the window has turned before the game asks for its size.
  $app = Start-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=wide;end', 'org.example.checks', 'wait=9000', 'quit'; $mine += $app.Id
  if (-not $app.WaitForExit(60000)) { $app.Kill($true) }
  $told = (@([string]$said[-1].Result -split "`n" -match '^(PASS|FAIL) ') + 'it said nothing')[0].Trim()
  Check 'a screen that wants to be wide is wide from the start' ($told -match '^PASS wide') $told

  # A person comes into a bank: the app opens a site in the browser, they say yes there, and are in the app again.
  . "$PSScriptRoot/place.ps1"
  $env:ANDROID_RUN_WHO = "$Out/who"
  function Open-Bank([string]$Only) {
    $script:app = Start-App '--window', "--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=$($Only -replace ' ', '%20');end", 'org.example.checks'; $script:mine += $script:app.Id
    Wait-For 30 { Find-Title 'Checks' }
  }
  function Find-Title([string]$Title) {
    Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $before } | ForEach-Object { Get-Window $_.Id } | Where-Object { [W]::Title($_) -match $Title } | Select-Object -First 1
  }
  function Close-Bank($Window) {
    if ($Window) { [void][W]::PostMessage($Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
    if (-not $script:app.WaitForExit(20000)) { $script:app.Kill($true) }
    (@($script:said[-1].Result -split "`n" -match '^(PASS|FAIL) ') + 'it said nothing')[0].Trim()
  }
  New-Who $env:ANDROID_RUN_WHO
  # The site is on this computer, and Windows keeps boxes from its servers: both apps get leave, as in browser.ps1.
  # (The bank has its box since the secret screen.  The browser gets one when it is opened.)
  $script:app = Start-App '--window', 'engine.browser'; $mine += $script:app.Id
  $a = Wait-For 30 { Find-Title 'דפדפן' }; [void](Close-Bank $a)
  $boxes = @(Get-ItemProperty 'HKCU:\Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppContainer\Mappings\*' -ErrorAction Ignore |
    Where-Object { $_.Moniker -like 'androidEngine.*' -and $_.DisplayName -in 'engine.browser', 'org.example.checks' } | ForEach-Object Moniker)
  Check 'the bank and the browser have boxes' ($boxes.Count -eq 2) "$($boxes.Count)"
  foreach ($one in $boxes) { CheckNetIsolation.exe LoopbackExempt -a "-n=$one" | Out-Null; if ($LASTEXITCODE) { "CheckNetIsolation: $LASTEXITCODE" } }
  # The browser is open already, as it mostly is.  (And what it says is heard then.)
  $script:app = Start-App '--window', 'engine.browser'; $mine += $script:app.Id; [void](Wait-For 30 { Find-Title 'דפדפן' })
  $n = 0
  foreach ($way in 'a bank', 'a bank with a form') {  # (a link, and a button that sends something)
    $n++
    if ($n -gt 1) { [void](Wait-For 15 { -not (Find-Title 'Checks') }) }
    $a = Open-Bank $way
    $site = Wait-For 40 { Find-Title "הזדהות לדוגמה$(if ($n -gt 1) { ' בטופס' })" }  # (the page before is still there)
    Check "${way}: it opens a site in the browser" ($null -ne $site)
    if ($site) {
      [void][W]::SetForegroundWindow($site); $picture = Wait-Quiet $site; Save-Screen "k1-$n"
      Click $site ([int]($picture.Width * 0.5)) ([int]($picture.Height * 0.65))
      Check "${way}: it is in front again after the yes there" ([bool](Wait-For 20 { [W]::GetForegroundWindow() -eq $a })) ([W]::Title([W]::GetForegroundWindow()))
      Start-Sleep -Seconds 3; Save-Screen "k2-$n"
    }
    $end = Close-Bank $a; Check "${way}: the person is in" ($end -match "^PASS ${way}: in: .*ישראלה") $end
    $a = Open-Bank 'a bank again'; Start-Sleep -Seconds 4
    $end = Close-Bank $a; Check "${way}: the next time the finger is enough" ($end -match '^PASS a bank again: in: .*ישראלה') $end
  }
  [IO.File]::WriteAllText($env:ANDROID_RUN_WHO, '0 8 6')
  $a = Open-Bank 'a bank refused'; Start-Sleep -Seconds 4
  $end = Close-Bank $a; Check 'who says no to Windows is not in' ($end -match '^PASS a bank refused') $end
  if ($site) { [void][W]::PostMessage($site, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); [void](Wait-For 15 { -not (Find-Title 'הזדהות לדוגמה|דפדפן') }) }
  $a = Open-Bank 'a bank without anybody'; $opened = [Diagnostics.Stopwatch]::StartNew()
  $site = Wait-For 40 { Find-Title 'הזדהות לדוגמה' }
  if ($site) { Start-Sleep -Seconds 1; [void][W]::PostMessage($site, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  $closed = $site -and (Wait-For 15 { -not (Find-Title 'הזדהות לדוגמה|דפדפן') })
  Check 'the bank stays when the browser is closed' ($closed -and (Find-Title 'Checks')) "the site $(if ($site) { 'opened' } else { 'did not open' })"
  Start-Sleep -Seconds ([Math]::Max(1, 53 - $opened.Elapsed.TotalSeconds)); Save-Screen 'k3'  # (so long the bank waits)
  $end = Close-Bank $a; Check 'and nobody is in' ($closed -and $end -match '^PASS a bank without anybody') $end
  $a = Open-Bank 'a bank again'; Start-Sleep -Seconds 4
  $end = Close-Bank $a; Check 'nor after opening it again' ($end -match '^FAIL a bank again: .*forgot who it is') $end
} catch {
  $_; $script:failed++
} finally {
  $env:ANDROID_RUN_WHO = $null
  foreach ($one in $boxes) { CheckNetIsolation.exe LoopbackExempt -d "-n=$one" | Out-Null }
  if ($null -eq $was) { Remove-ItemProperty $place Value } else { Set-ItemProperty $place Value $was }
  Get-Process android-run -ErrorAction Ignore | Where-Object { $_.Id -notin $before } | Stop-Process -Force
}
# How the browser and the bank called each other.
# What a step could not press was not pressed: then what the test saw after it means nothing.
$missed = @($said | ForEach-Object { "$($_.Result)" -split "`n" -match '^FAIL (press|long)' } | ForEach-Object Trim)
Check 'every press found its button' ($missed.Count -eq 0) ($missed -join '; ')
foreach ($log in $logs) { $log.Result -split "`n" -match 'a page calls |another app opens |nothing opens |open app (engine\.browser|org\.example\.checks) ' | ForEach-Object { 'MARK ' + $_.Substring(0, [Math]::Min(200, $_.Length)).Trim() } }
if ($failed) {
  foreach ($n in Get-ChildItem $notes | Sort-Object LastWriteTime) {
    $lines = @(Get-Content $n | Where-Object { $_ -match 'engine: |Exception|^\s+at |FATAL|AndroidRuntime' -and $_ -notmatch 'UnknownHost' })
    "==== note $($n.Name)"; $lines | Select-Object -Last 45 | ForEach-Object { $_.Substring(0, [Math]::Min(230, $_.Length)) }
  }
  foreach ($log in $logs) {
    '==== log'
    ($log.Result -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI]/|not done|Aconfig|hiddenapi' } | Select-Object -Last 60 | ForEach-Object { $_.Substring(0, [Math]::Min(220, $_.Length)) }) -join "`n"
  }
}
Get-ChildItem $Out -Filter *.png | ForEach-Object { Show $_.BaseName }
"$failed failed"
if ($failed) { exit 1 }
exit 0
