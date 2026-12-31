# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# How far each app of a list comes, as a person uses it: its file is installed; it is opened in a
# window, so in its box; it is used by itself (Explore.java); and it is opened once more.  Who sits
# there says yes to every question.  A line of JSON for each app goes to the report, from which
# make_table.py makes COMPATIBILITY.md.  What was not downloaded or not reached is told as that.
#   table.ps1 <android-run.exe> <Android folder> <list> <folder with APKs> <report> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$List, [string]$Apks, [string]$Report, [string]$Out, [int]$Together = 2,
      [int]$Seconds = $(if ($env:TABLE_SECONDS) { $env:TABLE_SECONDS } else { 20 }))  # how long each is used
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"
New-Item -ItemType Directory -Force $Out, "$Root/data/apps", "$Root/data/sent/table" | Out-Null
. "$PSScriptRoot/windows.ps1"
. "$PSScriptRoot/pictures.ps1"
. "$PSScriptRoot/judge.ps1"
. "$PSScriptRoot/job.ps1"
# (Every phone has a camera, and the machines of the test have none.)
. "$PSScriptRoot/camera_film.ps1"; $env:ANDROID_RUN_CAMERA = "$env:USERPROFILE\camera.raw"; New-CameraFilm $env:ANDROID_RUN_CAMERA
Add-Type -AssemblyName System.IO.Compression.FileSystem
# Reads what an app says while it runs, and knows when a certain line came.  One that says more than a test can keep
# fails with its first words, which show what it is.
Add-Type @'
using System.IO;
using System.Text;
using System.Threading.Tasks;
public sealed class Follower {
  public readonly Task<string> Whole;
  const long Most = 64 << 20;
  volatile bool came;
  public bool Came { get { return came; } }
  public Follower(StreamReader from, string what) {
    Whole = Task.Run(() => {
      var all = new StringBuilder();
      long length = 0;
      for (string line; (line = from.ReadLine()) != null;) {
        length += line.Length + 1;
        if (length < Most) all.Append(line).Append('\n');
        if (line.Contains(what)) came = true;
      }
      if (length >= Most) all.Append("FAIL it said " + (length >> 20) + " million letters\n");
      return all.ToString();
    });
  }
}
'@
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
$names = @(Get-Content $List -Encoding utf8 | Where-Object { $_.Trim() } | ForEach-Object { ($_.Trim() -split '\s+')[0] })
# In a closer look at a few apps ART tells of every native library, and what its JNI_OnLoad answers.
$wordy = @(if (Test-Path "$PSScriptRoot/table_only.txt") { '-verbose:jni' })
$kinds = "${function:Get-Kind}"; $unlike = "${function:Get-Unlike}"
$results = $names | ForEach-Object -ThrottleLimit $Together -Parallel {
  $app = $_; $Seconds = $using:Seconds; $Root = $using:Root; $Exe = $using:Exe; $boot = $using:boot; $image = $using:image; $wordy = $using:wordy; $text = [scriptblock]::Create($using:reads)
  ${function:Get-Kind} = $using:kinds; ${function:Get-Unlike} = $using:unlike
  if (-not (Test-Path "$using:Apks/$app.apk")) { return [pscustomobject]@{ App = $app; There = $false } }
  $open = { param([string[]]$words, [int]$most)
    $info = [Diagnostics.ProcessStartInfo]::new($Exe)
    @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
      '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map') + $wordy + @('engine.Main', '--verbose') + $words | ForEach-Object { $info.ArgumentList.Add($_) }
    $info.RedirectStandardOutput = $info.RedirectStandardError = $true
    $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
    $info.Environment['ANDROID_RUN_LOG'] = '1'; $info.Environment['ANDROID_RUN_STUCK'] = "$($Seconds + 80)"  # (then every thread tells where it is)
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $process = [Diagnostics.Process]::Start($info); $all = [Together]::new($process)
    $said = [Follower]::new($process.StandardOutput, "`n"); $log = [Follower]::new($process.StandardError, ' goes on without a window')
    $asked = 0; $away = $null; $files = 0; $crash = $false; $box = $false; $memory = [Collections.Generic.List[int]]::new(); $next = 60
    while (-not $process.WaitForExit(400) -and $watch.Elapsed.TotalSeconds -lt $most) {
      if (-not $box) { $inside = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($process.Id) AND Name='android-run.exe'" | Select-Object -First 1; $box = [bool]$inside }
      if ($box -and $watch.Elapsed.TotalSeconds -gt $next) {  # (what it has of the memory, in MB, once in half a minute)
        $next += 30; $its = Get-Process -Id $inside.ProcessId -ErrorAction Ignore
        if ($its) { $memory.Add([int]($its.PrivateMemorySize64 / 1MB)) }
      }
      $dialog = [W]::Dialog($process.Id)
      if ($dialog -eq [IntPtr]::Zero) {
        # Its window was closed, and it plays or waits for something: that is an end too, as on a phone.  (A crash of
        # that moment still has some seconds to be seen.)
        if ($log.Came) { if (-not $away) { $away = $watch.Elapsed.TotalSeconds } elseif ($watch.Elapsed.TotalSeconds - $away -gt 5) { break } }
        continue
      }
      # Windows shows its files, and nobody chooses one; a question, which gets a yes; or that the app
      # has stopped, and nobody opens it again.
      if ([W]::ForFiles($dialog)) { $files++; [void][W]::PostMessage($dialog, 0x111, [IntPtr]2, [IntPtr]::Zero); continue }
      if ([W]::Title($dialog) -in 'Permission', 'הרשאה') { $asked++; [void][W]::PostMessage($dialog, 0x466, [IntPtr]6, [IntPtr]::Zero) }
      else { $crash = $true; [void][W]::PostMessage($dialog, 0x466, [IntPtr]7, [IntPtr]::Zero) }
    }
    $ended = $process.HasExited; $goes = -not $ended -and $away -and -not $crash
    if (-not $ended) { $all.End(); $process.WaitForExit() }  # (all at once: an app that outlives the process outside tells of errors)
    $all.Dispose()
    [pscustomobject]@{ Code = if ($ended) { $process.ExitCode } elseif ($goes) { 0 } else { "too long" }; Goes = $goes; Asked = $asked; Files = $files; Crash = $crash; Box = $box; Memory = $memory
                       Seconds = $watch.Elapsed.TotalSeconds; Said = & $text $said.Whole; Log = & $text $log.Whole }
  }
  Copy-Item "$using:Apks/$app.apk" "$Root/data/apps/"
  $zip = [IO.Compression.ZipFile]::OpenRead("$using:Apks/$app.apk")
  $kinds = @($zip.Entries | ForEach-Object { if ($_.FullName -match '^lib/([^/]+)/') { $Matches[1] } } | Select-Object -Unique)
  $zip.Dispose()
  $code = if (-not $kinds.Count) { '' } elseif ('x86_64' -in $kinds) { 'x86-64' } elseif ('arm64-v8a' -in $kinds) { 'ARM64' } else { $kinds -join ' ' }
  # (It is only installed, as from the store: apps remember what happened when they were open for the first time.)
  $install = & $open @('--install', "/data/apps/$app.apk") 120
  $there = Test-Path "$Root/data/app/$app/current"
  $broken = @(if ($there) { Get-Unlike $Root $app })  # (now: the app may write them again when it is opened)
  $one = $two = $null
  # Another app of the test may have opened this one, to share something with it.  An app is open once, so the
  # test would only bring that window to the front.  That one ends, and then it is the turn of the test.
  $openIt = { param([string[]]$words, [int]$most)
    for ($i = 0; $i -lt 3; $i++) {
      $run = & $open $words $most
      if ($run.Code -ne 0 -or $run.Log -match "(?m)^engine: \d+ package " -or $run.Log -notmatch '(?m)^engine: \d+ native framework') { return $run }
      Get-CimInstance Win32_Process -Filter "Name='android-run.exe'" | Where-Object { $_.CommandLine -match "engine\.Main\b.*--window\b.*\b$([regex]::Escape($app))\x22?\s*$" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction Ignore }
      Start-Sleep 1
    }
    $run
  }
  if ($there) {
    $at = "/data/sent/table/$app"
    $one = & $openIt @('--window', $app, "shot=$at-1.png", "explore=${Seconds}:$at-x", 'quit') ($Seconds + 130)
    $two = & $openIt @('--window', $app, "shot=$at-again.png", "explore=5:$at-again-x", 'quit') 120
  }
  Remove-Item "$Root/data/apps/$app.apk"
  [pscustomobject]@{ App = $app; There = $true; Code = $code; Install = $install; Installed = $there; Broken = $broken; One = $one; Two = $two }
}
# Why it did not come further, in the words of the log.
function Get-Why($Run) {
  $all = @($Run.Log -split "`n" | ForEach-Object { $_.TrimEnd() } | Where-Object { $_.Trim() })
  $words = ''
  # What nobody caught, and there the cause of it.  (Others that the log tells were caught, by Android or the app.)
  $at = [Array]::FindIndex([string[]]$all, [Predicate[string]] { param($l) $l -match '^(engine: the app stopped, thread |E/AndroidRuntime: FATAL EXCEPTION)' })
  if ($at -ge 0) {
    $trace = @(for ($i = $at + 1; $i -lt $all.Count -and $all[$i] -notmatch '^(engine: |\[engine )'; $i++) { if ($all[$i] -notmatch '^(\s|Process: |PID: |E/AndroidRuntime: )') { $all[$i] } })
    $cause = @($trace -match '^Caused by: ')
    $words = if ($cause.Count) { $cause[-1] -replace '^Caused by: ' } elseif ($trace.Count) { $trace[0] } else { 'it stopped' }
  }
  foreach ($pattern in '(signal \d+.*)', '(FATAL.*|Fatal signal.*|FORTIFY: .*)', '(shows nothing to touch)', '(no picture came.*)') {
    if ($words) { break }
    $line = $all | Where-Object { $_ -match $pattern } | Select-Object -First 1
    if ($line -and $line -match $pattern) { $words = $Matches[1] }
  }
  if ($words) { return $words.Substring(0, [Math]::Min(160, $words.Length)) }
  if ("$($Run.Said)`n$($Run.Log)" -match '\nFAIL (it said \d+ million letters)') { return $Matches[1] }
  if ($Run.Code -eq 'too long') { return 'it did not come to an end in time' }
  "exit code $($Run.Code)"
}
$missing = @{}  # what of Android was asked for in vain, and by whom
$rows = foreach ($r in $results | Sort-Object App) {
  $row = [ordered]@{ app = $r.App; downloaded = $r.There; code = $r.Code; installed = [bool]$r.Installed; screen = $true; opened = $false; used = $false; again = $false; boxed = $false; asked = 0; first = $null; look = $false; why = ''; note = '' }
  if (-not $r.There) {
    $row.why = 'not downloaded'
  } elseif (-not $r.Installed) {
    $row.why = Get-Why $r.Install
  } elseif ($r.One.Log -match 'the app has no screen of its own') {
    $row.screen = $false; $row.why = 'a service, a tile or a keyboard for other apps'
  } elseif ($r.One.Code -eq 0 -and $r.One.Log -notmatch 'the first picture came' -and $r.One.Log -match '(?m)^engine: \d+ open app (\S+) .*\n(?:.*\n)*?engine: \d+ finish ') {
    $row.screen = $false; $row.why = "it only opens another app: $($Matches[1])"  # (and it did: that is all of it)
  } else {
    $at = "$Root/data/sent/table/$($r.App)"
    $touched = @(Get-ChildItem "$at-x*.png" -ErrorAction Ignore | ForEach-Object FullName)
    $v = Get-Verdict $r.One @("$at-1.png") $touched $true ''
    $w = Get-Verdict $r.Two @("$at-again.png") @(Get-ChildItem "$at-again-x*.png" -ErrorAction Ignore | ForEach-Object FullName) $true ''
    $shown = @(@("$at-1.png") + $touched | Where-Object { (Test-Picture $_) -and -not [Pictures]::Empty($_) }).Count -gt 0
    $row.opened = $shown; $row.used = [bool]($v.Ok -and -not $r.One.Crash); $row.again = [bool]($w.Ok -and -not $r.Two.Crash)
    # (Games end with Process.killProcess of themselves: on a phone that is no crash either.)
    $left = { param($Run) -not $Run.Crash -and ($Run.Code -eq 0 -or $Run.Log -match '\] the app ended itself') -and $Run.Said -notmatch '(?m)^explored: ' }
    $closed = -not $row.used -and $shown -and (& $left $r.One)
    # Some apps start themselves again once they are set up.  That is no fault, but the test does not see
    # what becomes of it: the second opening shows whether it works, and a person has to look.
    $starts = "(?m)^engine: \d+ open again $([regex]::Escape($r.App)) "
    $restarted = -not $row.used -and $shown -and -not $r.One.Crash -and $r.One.Log -match $starts
    if (-not $row.again -and -not $r.Two.Crash -and $r.Two.Log -match $starts -and (Test-Picture "$at-again.png") -and -not [Pictures]::Empty("$at-again.png")) {
      $row.again = $restarted = $true
    }
    if ($restarted) { $row.used = $row.again }
    # The test touches whatever is there, and so the "quit" of an app too.  What is behind it was not seen: a person has to look.
    # (Or it asked for a file and got none, and has nothing else to show.)  The same for each of the two openings.
    $told = { param($Run) (& $left $Run) -and ($Run.Files -gt 0 -or $Run.Log -match '(?m)^engine: \d+ explore: (?!back|scroll)') }
    $quit = $closed -and -not $restarted -and (& $told $r.One)
    if (-not $row.again -and ($quit -or $row.used) -and (& $told $r.Two) -and
        ($r.Two.Files -gt 0 -and $r.Two.Log -match 'the first picture came after' -or ((Test-Picture "$at-again.png") -and -not [Pictures]::Empty("$at-again.png")))) {
      $row.again = $quit = $true
    }
    if ($quit -and -not $row.used) { $row.used = $row.again }
    if ($Seconds -gt 60) { $row.seconds = $Seconds; $row.memory = @($r.One.Memory) }
    $row.boxed = $r.One.Box -and $r.Two.Box; $row.asked = $r.One.Asked
    $row.look = [bool]($v.Error -or $w.Error -or $v.Wrong)  # (it told an error, or hardly changed: a person has to look)
    if ($row.look) {
      $error1 = @("$($r.One.Said)`n$($r.Two.Said)" -split "`n" | ForEach-Object { if ($_ -match '^shows an error: (.*)') { $Matches[1].Trim() } }) | Select-Object -First 1
      $row.note = if ($error1) { "it says: $($error1.Substring(0, [Math]::Min(120, $error1.Length)))" } else { 'few different screens were seen' }
    }
    if ($restarted) { $row.look = $true; $row.note = 'it started itself again while it was used' }
    if ($quit) { $row.look = $true; $row.note = 'it closed itself after a touch or without a file, without an error' }
    if ($r.One.Log -match 'the first picture came after (\d+) ms') { $row.first = [int]$Matches[1] }
    $row.why = if ($closed -and -not $restarted -and -not $row.used) { 'closed itself while it was used, without an error' } elseif ($restarted -and -not $row.again) { "the second time: $(Get-Why $r.Two)" } elseif (-not $row.used) { if ($v.Wrong) { "$($v.Wrong)".ToLower() } else { Get-Why $r.One } } elseif (-not $row.again) { "the second time: $(Get-Why $r.Two)" } elseif (-not $row.boxed) { 'it ran outside of a box' } else { '' }
    $last = $touched | Sort-Object { [int][regex]::Match($_, '(\d+)\.png$').Groups[1].Value } | Select-Object -Last 1  # (at the end of its use)
    foreach ($file in "$at-1.png", $last, "$at-again.png") {
      if (-not $file -or -not (Test-Path $file)) { continue }
      Copy-Item $file $Out
      if ($row.look) { Write-Host ("PNG pictures/$(Split-Path $file -Leaf) " + [Convert]::ToBase64String([IO.File]::ReadAllBytes($file))) }  # (for who looks at it)
    }
  }
  foreach ($what in @("$($r.One.Log)`n$($r.Two.Log)" -split "`n" | ForEach-Object { if ($_ -match 'engine: not done: ([\w.$]+)') { $Matches[1] } } | Select-Object -Unique)) {
    if (-not $missing.ContainsKey($what)) { $missing[$what] = [Collections.Generic.List[string]]::new() }
    $missing[$what].Add($r.App)
  }
  [pscustomobject]$row
  if ($r.Broken) { Write-Host "######## $($r.App): its installation is not whole: $($r.Broken -join '; ')"; Write-Host (("$($r.Install.Log)" -split "`n" -match '^engine: ' | Select-Object -Last 20) -join "`n") }
  # An app that goes on but told an error: all that it said, and what the log has about exceptions.
  if ($row.note -like 'it says: *') {
    Write-Host "######## $($r.App) told an error"
    foreach ($run in $r.One, $r.Two) {
      "$($run.Said)" -split "`n" -match '^shows an error: ' | Select-Object -First 3 | Write-Host
      "$($run.Log)" -split "`n" -notmatch '^[IDV]/' | Select-String -Pattern '(Exception|Error)\b.*' -Context 1, 12 | Select-Object -First 6 |
        ForEach-Object { @($_.Context.PreContext) + $_.Line + $_.Context.PostContext | ForEach-Object { $_.Substring(0, [Math]::Min(240, $_.Length)) }; '...' } | Write-Host
    }
  }
  if ($row.why -and $r.Installed) {
    $bad = if ($row.why -like 'the second time: *') { $r.Two } else { $r.One }
    Write-Host "######## $($r.App): $($row.why)"
    # (An installation that ended well can still have left something undone.)
    "$($r.Install.Log)" -split "`n" -match "^engine: (?!\d+ )|is not deleted" | Select-Object -First 8 | ForEach-Object { "its installation: $($_.Trim())" } | Write-Host
    # (What was touched last: an app that ends itself may have been told to.)
    "$($bad.Log)" -split "`n" -match 'engine: \S+ explore: |the app ended itself' | Select-Object -Last 6 | Write-Host
    $told = @($bad.Log -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI][/ ]|hiddenapi|not done|setting boot class path' } | ForEach-Object { $_.Substring(0, [Math]::Min(240, $_.Length)) })
    # The exception that ended it, with where it came from: a long log is cut before that.
    $from = [Array]::FindIndex([string[]]$told, [Predicate[string]] { param($l) $l -match '^(engine: the app stopped, thread |E/AndroidRuntime: FATAL EXCEPTION)' })
    if ($from -ge 0) { Write-Host (($told[$from..($from + 24)] -join "`n") + "`n...") }
    # Where native code stopped is told first, and its last calls and its stack after that.
    $at = [Array]::FindIndex([string[]]$told, [Predicate[string]] { param($l) $l -match '\] thread \d+ \(.*\), signal \d+' })
    if ($at -ge 0 -and $at -lt $told.Count - 40) { Write-Host (($told[([Math]::Max(0, $at - 8))..($at + 14)] -join "`n") + "`n...") }
    # Programs in Go tell first why they stop, and then hundreds of lines about where they are.
    $go = @($bad.Log -split "`n" -match '^\w/(Go|GoLog)\s*: ')
    if ($go.Count) { Write-Host (($go | Select-Object -First 40 | ForEach-Object { $_.Substring(0, [Math]::Min(200, $_.Length)) }) -join "`n") }
    $jni = @($bad.Log -split "`n" -match 'JNI_ERR|nativeloader|UnsatisfiedLink|dlopen\(".*failed')
    if ($jni.Count) { Write-Host (($jni | Select-Object -Last 25 | ForEach-Object { $_.Substring(0, [Math]::Min(400, $_.Length)) }) -join "`n") }
    if ($bad.Code -eq 'too long') {  # what the threads of the app wait for, the first time that it was told
      $first = [Array]::FindIndex([string[]]$told, [Predicate[string]] { param($l) $l -match '^\[engine \d+\] thread \d+ \(.*\), at ' })
      if ($first -ge 0) { Write-Host (($told[$first..($first + 220)] | Where-Object { $_ -match '^\[engine ' }) -join "`n") }
      $told = @($told | Where-Object { $_ -notmatch '^\[engine ' })
    }
    if ("$($bad.Said)$($bad.Log)" -match '\nFAIL it said \d+ million') { Write-Host ((($bad.Log -split "`n") | Select-Object -First 400 | ForEach-Object { $_.Substring(0, [Math]::Min(240, $_.Length)) }) -join "`n") }
    Write-Host (($told | Select-Object -Last $(if ($wordy.Count) { 400 } else { 40 })) -join "`n")
  }
}
@($rows | ForEach-Object { $_ | ConvertTo-Json -Compress }) | Out-File $Report -Encoding utf8
$rows | Format-Table app, code, installed, opened, used, again, boxed, asked, first -AutoSize | Out-String -Width 200
if ($Seconds -gt 60) { 'Memory in MB, every 30 seconds from the first minute on:'; $rows | Where-Object { $_.memory } | ForEach-Object { "MEMORY $($_.app) $($_.memory -join ' ')" } }
'What these apps asked of Android and nobody does here yet:'; $missing.GetEnumerator() | Sort-Object { -$_.Value.Count } | ForEach-Object { "MISSING $($_.Value.Count) $($_.Key) $(@($_.Value | Select-Object -First 4) -join ' ')" }
"$($names.Count) apps in the list, $(@($rows).Count) in the report"
# An app that fails is a result and not a mistake of this test; a missing line is.
if (@($rows).Count -ne $names.Count) { exit 1 }
if (-not @($rows | Where-Object used).Count) { 'no app at all could be used'; exit 1 }
exit 0
