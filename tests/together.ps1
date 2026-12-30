# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Apps of all kinds next to each other (QA-005): one without native code stays open and is
# written in while the translator works for another, and one that has code for both
# processors runs its own code for this one.  What was written is there the next time too.
#   together.ps1 <android-run.exe> <Android folder> <folder with APKs> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out, "$Root/data/apps" | Out-Null; $Out = Resolve-Path $Out
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
$all = [Collections.Generic.List[object]]::new()

function Open-App([string]$Name) {
  Copy-Item "$Apks/$Name.apk" "$Root/data/apps/" -Force
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window',
    "/data/apps/$Name.apk") | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $process = [Diagnostics.Process]::Start($info)
  $app = [pscustomobject]@{ Name = $Name; Process = $process; Err = $process.StandardError.ReadToEndAsync(); Line = $null; Said = [Collections.Generic.List[string]]::new(); Window = [IntPtr]::Zero }
  $all.Add($app)
  $app
}
# Reads what the app says until something matches; that line, or nothing.
function Wait-Said($App, [string]$Pattern, [int]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
    if ($null -eq $App.Line) { $App.Line = $App.Process.StandardOutput.ReadLineAsync() }
    if (-not $App.Line.Wait(200)) { continue }
    $line = $App.Line.Result; $App.Line = $null
    if ($null -eq $line) { return }
    $App.Said.Add($line)
    if ($line -match $Pattern) { return $line }
  }
}
function Find-Window($App) {
  foreach ($i in 1..100) {
    $App.Window = [W]::Own('AndroidEngineWindow', $App.Process.Id)
    if ($App.Window -ne [IntPtr]::Zero) { break }
    Start-Sleep -Milliseconds 100
  }
  $App.Window -ne [IntPtr]::Zero
}
function Write-Into($App, [string]$Keys) {
  [void][W]::SetForegroundWindow($App.Window); Click $App.Window 200 80; [W]::Hebrew($App.Window); Start-Sleep -Milliseconds 300
  foreach ($k in $Keys.ToCharArray()) { [W]::Key([byte]$k) }
}
function Close-App($App) {
  [void][W]::PostMessage($App.Window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $ended = $App.Process.WaitForExit(8000)
  Check "$($App.Name) closes" ($ended -and $App.Process.ExitCode -eq 0) $(if ($ended) { "exit code $($App.Process.ExitCode)" })
}

try {
  Remove-Item -Recurse -Force "$Root/data/user/0/org.example.note" -ErrorAction Ignore
  $note = Open-App 'org.example.note'
  Check 'an app without native code starts empty' ((Wait-Said $note '^NOTE kept' 30) -eq 'NOTE kept []')
  Check 'it has a window' (Find-Window $note); [void](Wait-Quiet $note.Window)
  Write-Into $note 'AKUO'
  Check 'Hebrew is written in it' ([bool](Wait-Said $note '^NOTE now \[שלום\]$' 10)) $note.Said[-1]

  $arm = Open-App 'org.example.arm'
  $end = Wait-Said $arm '^ARM64 \d+ passed' 60
  Check 'ARM64 is translated next to it' ($end -match ' passed, 0 failed') $end
  Check 'it was code for ARM64' ([bool]($arm.Said -match '^PASS machine: ARM64 code, aarch64'))
  [void](Find-Window $arm)

  $both = Open-App 'org.example.both'
  $end = Wait-Said $both '^ARM64 \d+ passed' 60
  Check 'an app with both works' ($end -match ' passed, 0 failed') $end
  Check 'with its code for this processor' ([bool]($both.Said -match '^PASS machine: x86-64 code, x86_64')) $(@($both.Said -match 'machine')[0])
  [void](Find-Window $both)

  Check 'all three are open' (-not ($note.Process.HasExited -or $arm.Process.HasExited -or $both.Process.HasExited))
  Write-Into $note '123'
  Check 'the first one still listens' ([bool](Wait-Said $note '^NOTE now \[שלום123\]$' 10)) $note.Said[-1]
  Save (Get-Picture $note.Window) 'note'; Save (Get-Picture $arm.Window) 'arm'; Save (Get-Picture $both.Window) 'both'
  $screen = [Drawing.Bitmap]::new([W]::Work().R, [W]::Work().B)
  $g = [Drawing.Graphics]::FromImage($screen); $g.CopyFromScreen(0, 0, 0, 0, $screen.Size); Save $screen 'screen'; Show 'screen'
  Close-App $arm; Close-App $note; Close-App $both

  $note = Open-App 'org.example.note'
  $kept = Wait-Said $note '^NOTE kept' 30
  Check 'what was written is still there' ($kept -eq 'NOTE kept [שלום123]') $kept
  [void](Find-Window $note); [void](Wait-Quiet $note.Window); Close-App $note
} finally {
  foreach ($app in $all) { if (-not $app.Process.HasExited) { $app.Process.Kill() } }
  if ($failed) {
    foreach ($app in $all) {
      "--- $($app.Name)"; $app.Said | Select-Object -Last 30
      $app.Err.Result -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VDI]/|hiddenapi|setting boot class path|not done' } | Select-Object -First 50
    }
  }
}
if ($failed) { "$failed failed"; exit 1 }
'all passed'
exit 0
