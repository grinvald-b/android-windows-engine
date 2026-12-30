# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Whether an app in a window is in a box of Windows (box.cc).  The app itself tries to reach
# what others have kept (as in apart.ps1).  Then this test takes the identity that Windows gave
# its process, and asks Windows with it for files, as native code of the app could.
# Then an app in a box asks for permissions, which the process outside asks the person for;
# installs another app, which the home screen does; and photographs: the process outside has the
# camera and gives it the pictures.
#   box.ps1 <android-run.exe> <Android folder> <apart.apk> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Apk, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class Box {
  [DllImport("kernel32", SetLastError = true)] static extern IntPtr OpenProcess(uint access, bool inherit, int id);
  [DllImport("kernel32")] static extern bool CloseHandle(IntPtr h);
  [DllImport("kernel32")] static extern IntPtr GetCurrentThread();
  [DllImport("kernel32", CharSet = CharSet.Unicode, SetLastError = true)] static extern IntPtr CreateFile(string n, uint a, uint s, IntPtr r, uint h, uint f, IntPtr t);
  [DllImport("advapi32", SetLastError = true)] static extern bool OpenProcessToken(IntPtr p, uint a, out IntPtr t);
  [DllImport("advapi32", SetLastError = true)] static extern bool DuplicateTokenEx(IntPtr t, uint a, IntPtr s, int level, int type, out IntPtr n);
  [DllImport("advapi32", SetLastError = true)] static extern bool GetTokenInformation(IntPtr t, int what, out int value, int size, out int needed);
  [DllImport("advapi32", SetLastError = true)] static extern bool SetThreadToken(IntPtr thread, IntPtr token);
  static IntPtr token;
  static void Must(bool good, string what) { if (!good) throw new Exception(what + ": error " + Marshal.GetLastWin32Error()); }
  // Takes the identity of a process; returns whether that is one in an AppContainer.
  public static bool Take(int id) {
    IntPtr p = OpenProcess(0x1000, false, id), t; Must(p != IntPtr.Zero, "OpenProcess");
    Must(OpenProcessToken(p, 0xA, out t), "OpenProcessToken"); CloseHandle(p);
    int boxed, n; Must(GetTokenInformation(t, 29, out boxed, 4, out n), "TokenIsAppContainer");
    Must(DuplicateTokenEx(t, 0xC, IntPtr.Zero, 2, 2, out token), "DuplicateTokenEx"); CloseHandle(t);
    return boxed != 0;
  }
  // Windows' error for that identity; 0 when it would be let in.
  public static int File(string path, uint access) {
    Must(SetThreadToken(IntPtr.Zero, token), "SetThreadToken");
    IntPtr h = CreateFile(path, access, 7, IntPtr.Zero, 3, 0x02000000, IntPtr.Zero); int e = h == new IntPtr(-1) ? Marshal.GetLastWin32Error() : 0;
    SetThreadToken(IntPtr.Zero, IntPtr.Zero);
    if (e == 0) CloseHandle(h);
    return e;
  }
  public static int Other(int id, uint access) {
    Must(SetThreadToken(IntPtr.Zero, token), "SetThreadToken");
    IntPtr h = OpenProcess(access, false, id); int e = h == IntPtr.Zero ? Marshal.GetLastWin32Error() : 0;
    SetThreadToken(IntPtr.Zero, IntPtr.Zero);
    if (e == 0) CloseHandle(h);
    return e;
  }
}
'@
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"
New-Item -ItemType Directory -Force $Out, "$Root/data/apps" | Out-Null; $Out = Resolve-Path $Out
$app = 'org.example.apart'; Copy-Item $Apk "$Root/data/apps/$app.apk"
$places = 'data/user/0', 'data/user_de/0', 'data/system/keys', 'data/system/boxes', 'storage/emulated/0/Android/data', 'storage/emulated/0/Android/obb'
. "$PSScriptRoot/numbers.ps1"
$numbers = Set-Numbers $Root
foreach ($place in $places) {
  New-Item -ItemType Directory -Force "$Root/$place/org.example.other" | Out-Null
  [IO.File]::WriteAllText("$Root/$place/org.example.other/secret.txt", 'a secret')
}
$private = "$env:USERPROFILE\of the person.txt"; [IO.File]::WriteAllText($private, 'a letter')
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
# What another app and the person have in the shared storage.
function New-Shared {
  Remove-Item -Recurse -Force "$Root/storage/emulated/0/Documents", "$Root/storage/emulated/0/Pictures" -ErrorAction Ignore
  foreach ($folder in 'Documents/other', 'Documents/other folder', 'Documents/given', 'Pictures') { New-Item -ItemType Directory -Force "$Root/storage/emulated/0/$folder" | Out-Null }
  foreach ($one in 'read', 'append', 'write', 'delete', 'rename', 'replace', 'date', 'program') { [IO.File]::WriteAllText("$Root/storage/emulated/0/Documents/other/$one.txt", 'of another') }
  foreach ($one in 'other folder/inside', 'given/note') { [IO.File]::WriteAllText("$Root/storage/emulated/0/Documents/$one.txt", 'of another') }
  Add-Type -AssemblyName System.Drawing
  foreach ($one in 'other', 'change', 'keep', 'delete') { $b = [Drawing.Bitmap]::new(40, 30); $b.Save("$Root/storage/emulated/0/Pictures/$one.png"); $b.Dispose() }
}
function Get-Shared {
  Get-ChildItem "$Root/storage/emulated/0/Documents", "$Root/storage/emulated/0/Pictures" -Recurse -File | Sort-Object FullName |
    ForEach-Object { "$($_.FullName.Substring("$Root".Length)) $((Get-FileHash $_.FullName).Hash) $($_.LastWriteTimeUtc.Ticks)" }
}
function Open-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  $lines = [Collections.Concurrent.ConcurrentQueue[string]]::new()
  Register-ObjectEvent $p OutputDataReceived -MessageData $lines -Action { if ($EventArgs.Data) { $Event.MessageData.Enqueue($EventArgs.Data.Trim()) } } | Out-Null
  $p.BeginOutputReadLine()
  [pscustomobject]@{ Process = $p; Said = $lines; Log = $p.StandardError.ReadToEndAsync() }
}
New-Shared
$a = $b = $h = $null
try {
  $first = Open-App "/data/apps/$app.apk", 'quit'
  Check 'the app is installed' ($first.Process.WaitForExit(60000) -and $first.Process.ExitCode -eq 0)
  $a = Open-App '--window', $app
  $inside = $null
  foreach ($i in 1..300) {
    $inside = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($a.Process.Id) AND Name='android-run.exe'" | Select-Object -First 1
    if (($inside -and [W]::Own('AndroidEngineWindow', $inside.ProcessId) -ne [IntPtr]::Zero) -or $a.Process.HasExited) { break }
    Start-Sleep -Milliseconds 200
  }
  $id = if ($inside) { [int]$inside.ProcessId } else { $a.Process.Id }
  $window = [W]::Own('AndroidEngineWindow', $id)
  Check 'it has a window' ($window -ne [IntPtr]::Zero)
  Check 'its process is in an AppContainer' ([Box]::Take($id)) "process $id, started by $($a.Process.Id)"
  $read = [uint32]'0x80000000'; $write = [uint32]'0x40000000'
  $refused = @{}
  foreach ($place in $places) { $refused["$Root/$place/org.example.other/secret.txt"] = $read, $write; $refused["$Root/$place/org.example.other"] = $read, $write }
  $refused[$private] = $read, $write; $refused[$env:USERPROFILE] = $read, $write
  $refused["$env:WINDIR\System32\drivers\etc\hosts"] = @($write)
  $refused["$Root/system/framework/engine.jar"] = @($write); $refused["$Exe"] = @($write); $refused["$Root/data/user/0"] = @($write)
  # What all apps read and none changes: the code of apps, what the person allows, the settings.
  New-Item -ItemType Directory -Force "$Root/data/system/permissions", "$Root/data/system/package_cache", "$Root/data/boot" | Out-Null
  [IO.File]::WriteAllText("$Root/data/system/permissions/$app.test", "camera=true`n")
  $version = [IO.File]::ReadAllText("$Root/data/app/$app/current")
  foreach ($place in 'data', 'data/app', "data/app/$app", "data/app/$app/current", "data/app/$app/$version/base.apk", "data/app/$app/$version/lib", 'data/app-lib', 'data/boot',
    'data/system', 'data/system/number', 'data/system/package_cache', 'data/system/permissions', "data/system/permissions/$app.test") { $refused["$Root/$place"] = @($write) }
  # Its keys: the process outside has them (keeper.cc), and the app itself neither reads nor changes a file of them.
  New-Item -ItemType Directory -Force "$Root/data/system/keys/$app" | Out-Null
  foreach ($path in "$Root/data/system/keys/$app", "$Root/data/system/keys/$app/7") {
    if ($path -like '*/7') { [IO.File]::WriteAllText("$path.damaged", 'what is left of a key'); $path += '.damaged' }
    $refused[$path] = @($read, $write)
  }
  foreach ($path in $refused.Keys | Sort-Object) { foreach ($access in $refused[$path]) {
    $e = [Box]::File(($path -replace '/', '\'), $access)
    Check "$(if ($access -eq $read) { 'read ' } else { 'write' }) $($path.Replace("$Root", '')) is refused" ($e -eq 5) "error $e"
  } }
  foreach ($path in "$Root/data/user/0/$app", "$Root/data/app-lib/$app", "$Root/data/app/$app/$version/oat", "$Root/data/sent") {
    $e = [Box]::File(($path -replace '/', '\'), $read -bor $write)
    Check "its own $($path.Replace("$Root", '')) is open to it" ($e -eq 0) "error $e"
  }
  # The shared storage: its folders to look at, and nothing in them.
  $e = [Box]::File(("$Root/storage/emulated/0" -replace '/', '\'), $read); Check 'the folders of the shared storage can be looked at' ($e -eq 0) "error $e"
  foreach ($path in '', '/Documents', '/Documents/other', '/Documents/other/write.txt') {
    $e = [Box]::File(("$Root/storage/emulated/0$path" -replace '/', '\'), $write); Check "write /storage/emulated/0$path is refused" ($e -eq 5) "error $e"
  }
  $e = [Box]::File(("$Root/storage/emulated/0/Documents/other/read.txt" -replace '/', '\'), $read); Check 'read a document of another is refused' ($e -eq 5) "error $e"
  foreach ($other in @($PID, $a.Process.Id)) {
    $e = [Box]::Other([int]$other, [uint32]0x78)  # its memory, and its handles
    Check "process $other is closed to it" ($e -eq 5) "error $e"
  }
  foreach ($i in 1..450) { if (@($a.Said) -match '^APART ' -or $a.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  $end = "$(@($a.Said) -match '^APART ')"
  @($a.Said) -match '^FAIL'
  Check 'its own attempts' ($end -match '^APART [1-9]\d* passed, 0 failed$') $end
  foreach ($line in Test-Numbers $Root $numbers $app) { Check "the numbers of apps: $($line.Substring(6))" ($line -match '^PASS') }
  Save (Get-Picture $window) 'box'
  [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closing it ends both processes' ($a.Process.WaitForExit(20000) -and -not (Get-Process -Id $id -ErrorAction Ignore)) "exit code $(if ($a.Process.HasExited) { $a.Process.ExitCode })"
  foreach ($place in $places) {
    $all = @(Get-ChildItem "$Root/$place/org.example.other" -Recurse)
    Check "$place is as it was" ($all.Count -eq 1 -and (Get-Content "$Root/$place/org.example.other/secret.txt" -Raw) -eq 'a secret')
  }
  # The document of another app: without the permission, with it, and after it was taken away.  The person gives and
  # takes it in the settings.
  $answers = "$Root/data/system/permissions/$app"; Remove-Item $answers -ErrorAction Ignore
  function Open-Shared([string]$Do) {
    $script:b = Open-App '--window', "--intent=intent:#Intent;component=$app/.SharedActivity;S.do=$Do;end", $app
  }
  function Close-Shared {
    foreach ($i in 1..450) { if (@($b.Said) -match '^SHARES ' -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
    $w = [W]::Started('AndroidEngineWindow', $b.Process.Id)
    if ($w -ne [IntPtr]::Zero) { [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
    Check 'closing it ends it' ($b.Process.WaitForExit(20000))
    @($b.Said) -match '^(FAIL|SHARE)'
    Check 'what is its own is open to it' ("$(@($b.Said) -match '^SHARES ')" -match '^SHARES [1-9]\d* passed, 0 failed$')
  }
  function Set-AllFiles([string]$Now) {
    $h = Open-App '--software', "--intent=intent:package:$app#Intent;action=android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION;component=engine.home/.SettingsActivity;end",
      'engine.home', 'press=לראות,_לשנות_ולמחוק_את_כל_הקבצים', 'wait=1500', 'quit'
    if (-not $h.Process.WaitForExit(90000)) { $h.Process.Kill($true) }
    Check "the settings: all files $Now" ((Get-Content $answers -ErrorAction Ignore) -contains "allfiles=$Now") "$(Get-Content $answers -ErrorAction Ignore); $(@($h.Said) -match '^FAIL')"
  }
  $was = Get-Shared
  foreach ($round in 'before', 'with it', 'after') {
    if ($round -eq 'with it') { Set-AllFiles 'true' } elseif ($round -eq 'after') { Set-AllFiles 'false'; New-Shared; $was = Get-Shared }
    "== the documents of another app, $round"
    Open-Shared 'tries'; Close-Shared
    $yes = @(@($b.Said) -match '^SHARED .*: yes$').Count; $no = @(@($b.Said) -match '^SHARED .*: no').Count; $now = Get-Shared
    if ($round -eq 'with it') {
      Check 'with the permission it can do all of it' ($yes -eq 10 -and $no -eq 0) "$yes yes, $no no"
      Check 'and the documents say so' ([IO.File]::ReadAllText("$Root/storage/emulated/0/Documents/other/write.txt") -eq "mine`n" -and -not (Test-Path "$Root/storage/emulated/0/Documents/other/delete.txt"))
    } else {
      Check "$round`: nothing of it is done" ($yes -eq 0 -and $no -eq 10) "$yes yes, $no no"
      $other = Compare-Object $was $now; Check "$round`: all is as it was" (-not $other) "$($other | ForEach-Object { "$($_.SideIndicator) $($_.InputObject)" })"
    }
  }
  # And what the person agrees to, one by one, in questions that come from outside of the box.
  Add-Content $answers 'files=true'
  Open-Shared 'asks'; $n = 0
  foreach ($answer in 6, 7, 6, 6) {  # one picture, not another, one to delete, a folder
    $n++; $dialog = [IntPtr]::Zero
    foreach ($i in 1..300) { $dialog = [W]::Own('#32770', $b.Process.Id); if ($dialog -ne [IntPtr]::Zero -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
    Check "question $n about files comes from outside of the box" ($dialog -ne [IntPtr]::Zero)
    Start-Sleep -Milliseconds 700
    if ($dialog -ne [IntPtr]::Zero) { Save (Get-Picture $dialog) "files$n"; [void][W]::PostMessage($dialog, 0x466, [IntPtr]$answer, [IntPtr]::Zero) }
    foreach ($i in 1..50) { if (-not [W]::IsWindowVisible($dialog)) { break }; Start-Sleep -Milliseconds 100 }
  }
  Close-Shared
  Remove-Item $answers -ErrorAction Ignore
  if ($failed) { '==== log of the shared storage'; if (-not $b.Process.HasExited) { $b.Process.Kill($true) }; $b.Log.Result -split "`n" | Where-Object { $_ -notmatch 'not done|Aconfig|^[VDI]/' } | Select-Object -Last 60 }
  # (The film is where no box can read it, as Windows' cameras are.)
  . "$PSScriptRoot/camera_film.ps1"; $film = "$env:USERPROFILE\camera.raw"; New-CameraFilm $film
  $env:ANDROID_RUN_CAMERA = $film
  . "$PSScriptRoot/place.ps1"; $env:ANDROID_RUN_PLACE = "$env:USERPROFILE\place"; New-Place $env:ANDROID_RUN_PLACE
  New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null
  Copy-Item "$Root/data/checks.apk" "$Root/data/apps/org.example.checks.apk"
  $b = Open-App '/data/apps/org.example.checks.apk', 'quit'
  Check 'the app with the camera is installed' ($b.Process.WaitForExit(60000) -and $b.Process.ExitCode -eq 0)
  $answers = "$Root/data/system/permissions/org.example.checks"
  # The question is a dialog of the process outside.  (0x466: TDM_CLICK_BUTTON)
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=ask;end', 'org.example.checks'
  foreach ($answer in 6, 7) {  # yes for the calendar, no for notifications
    $dialog = [IntPtr]::Zero
    foreach ($i in 1..300) {
      $dialog = [W]::Own('#32770', $b.Process.Id)
      if ($dialog -ne [IntPtr]::Zero -or $b.Process.HasExited) { break }
      Start-Sleep -Milliseconds 200
    }
    Check "question $(if ($answer -eq 6) { 1 } else { 2 }) comes from outside of the box" ($dialog -ne [IntPtr]::Zero)
    Start-Sleep -Milliseconds 700
    if ($dialog -ne [IntPtr]::Zero) { Save (Get-Picture $dialog) "ask$answer"; [void][W]::PostMessage($dialog, 0x466, [IntPtr]$answer, [IntPtr]::Zero) }
    foreach ($i in 1..50) { if (-not [W]::IsWindowVisible($dialog)) { break }; Start-Sleep -Milliseconds 100 }
  }
  foreach ($i in 1..100) { if (@($b.Said) -match ' ask: ') { break }; Start-Sleep -Milliseconds 200 }
  Check 'the app has the answers' ("$(@($b.Said) -match ' ask: ')" -match '^PASS ask: \[0, -1\]') "$(@($b.Said) -match ' ask: ')"
  Check 'the answers are kept' ((Test-Path $answers) -and ((Get-Content $answers | Sort-Object) -join ' ') -eq 'calendar=true notifications=false') "$(Get-Content $answers -ErrorAction Ignore)"
  $window = [W]::Started('AndroidEngineWindow', $b.Process.Id)
  if ($window -ne [IntPtr]::Zero) { [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  Check 'closing it ends it' ($b.Process.WaitForExit(20000))
  if ($failed) { '==== log of the questions'; if (-not $b.Process.HasExited) { $b.Process.Kill($true) }; $b.Log.Result -split "`n" | Select-Object -Last 60 }
  # An app that the person makes an admin of the device locks the computer.  (Here a file says so: this session has more to do.)
  $lock = "$env:USERPROFILE\lock"; $env:ANDROID_RUN_LOCK = $lock
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=admin;end', 'org.example.checks'
  $dialog = [IntPtr]::Zero
  foreach ($i in 1..300) {
    $dialog = [W]::Own('#32770', $b.Process.Id)
    if ($dialog -ne [IntPtr]::Zero -or $b.Process.HasExited) { break }
    Start-Sleep -Milliseconds 200
  }
  Check 'nothing is locked before the person agrees' ($dialog -ne [IntPtr]::Zero -and -not (Test-Path $lock))
  Start-Sleep -Milliseconds 700
  if ($dialog -ne [IntPtr]::Zero) { Save (Get-Picture $dialog) 'admin'; [void][W]::PostMessage($dialog, 0x466, [IntPtr]6, [IntPtr]::Zero) }
  foreach ($i in 1..100) { if (@($b.Said) -match ' admin: ') { break }; Start-Sleep -Milliseconds 200 }
  Check 'an admin locks the screen, and only while it is one' ("$(@($b.Said) -match ' admin: ')" -match '^PASS admin: ') "$(@($b.Said) -match ' admin: ')"
  Check 'the computer was told once to lock' ((Test-Path $lock) -and (Get-Content $lock -Raw) -eq "org.example.checks`n") "$(Get-Content $lock -ErrorAction Ignore)"
  Check 'the file of answers has no admin any more' (-not (Select-String -Quiet 'admin=true' $answers)) "$(Get-Content $answers -ErrorAction Ignore)"
  $env:ANDROID_RUN_LOCK = $null
  $window = [W]::Started('AndroidEngineWindow', $b.Process.Id)
  if ($window -ne [IntPtr]::Zero) { [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  Check 'closing the admin ends it' ($b.Process.WaitForExit(20000))
  if ($failed) { '==== log of the admin'; if (-not $b.Process.HasExited) { $b.Process.Kill($true) }; $b.Log.Result -split "`n" | Select-Object -Last 60 }
  # A browser that wants to open all links: the person says no, and the second time yes.
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.apart/.LinksActivity;end', 'org.example.apart'
  foreach ($answer in 7, 6) {
    $dialog = [IntPtr]::Zero
    foreach ($i in 1..200) { $dialog = [W]::Own('#32770', $b.Process.Id); if ($dialog -ne [IntPtr]::Zero -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
    Check "the person is asked about the links ($answer)" ($dialog -ne [IntPtr]::Zero)
    Start-Sleep -Milliseconds 700
    if ($dialog -ne [IntPtr]::Zero) { Save (Get-Picture $dialog) 'links'; [void][W]::PostMessage($dialog, 0x466, [IntPtr]$answer, [IntPtr]::Zero) }
    foreach ($i in 1..50) { if (@($b.Said) -match $(if ($answer -eq 7) { 'after no' } else { 'after yes' })) { break }; Start-Sleep -Milliseconds 200 }
  }
  $lines = @(@($b.Said) -match ' links: '); $lines
  Check 'a browser becomes the one for links only by the person' ($lines.Count -eq 5 -and -not ($lines -match '^FAIL')) "$($lines.Count) lines"
  $window = [W]::Started('AndroidEngineWindow', $b.Process.Id)
  if ($window -ne [IntPtr]::Zero) { [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  Check 'closing the browser ends it' ($b.Process.WaitForExit(20000))
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.apart/.LinksActivity;B.again=true;end', 'org.example.apart', 'wait=1500', 'quit'
  Check 'it ends by itself' ($b.Process.WaitForExit(40000))
  Check 'and stays the one for links' ("$(@($b.Said) -match ' links: ')" -match '^PASS') "$(@($b.Said) -match ' links: ')"
  $kept = "$Root/data/system/settings.txt"  # (as before, for what follows)
  [IO.File]::WriteAllLines((Resolve-Path $kept), [string[]]@(Get-Content $kept -Encoding utf8 | Where-Object { $_ -notmatch "^global`tengine_links`t" }))
  # The home screen is open and agrees.
  New-Item -ItemType Directory -Force "$Root/storage/emulated/0/Download" | Out-Null
  Copy-Item "$Root/data/hello.apk" "$Root/storage/emulated/0/Download/hello.apk"
  Add-Content $answers 'allfiles=true'  # (the file is of the person, and not of the app)
  $h = Open-App '--window', '--locale=en', 'engine.home', 'until=Cancel', "shot=/data/system/install.png", 'press=Install', 'until=The_app_is_installed.'
  foreach ($i in 1..300) { if ([W]::Own('AndroidEngineWindow', $h.Process.Id) -ne [IntPtr]::Zero -or $h.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=settings,who%20it%20is,install;end', 'org.example.checks'
  foreach ($i in 1..700) { if (@($b.Said) -match '^CHECKS ' -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  @($b.Said) -match '^(PASS|FAIL)'; @($h.Said) -match '^FAIL'
  Check 'it changes the volume and installs an app' ("$(@($b.Said) -match '^CHECKS ')" -match '^CHECKS 3 passed, 0 failed')
  Check 'that app is there' (Test-Path "$Root/data/app/org.example.hello/current")
  if (Test-Path "$Root/data/system/install.png") { Copy-Item "$Root/data/system/install.png" "$Out/install.png" }
  $window = [W]::Started('AndroidEngineWindow', $b.Process.Id)
  if ($window -ne [IntPtr]::Zero) { [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  Check 'closing it ends it again' ($b.Process.WaitForExit(20000))
  $h.Process.Kill($true)
  if ($failed) { foreach ($one in $h, $b) { '==== log of the installation'; if (-not $one.Process.HasExited) { $one.Process.Kill($true) }; $one.Log.Result -split "`n" | Where-Object { $_ -notmatch '^[VDI]/|not done' } | Select-Object -Last 60 } }
  'camera=true', 'microphone=true', 'location=true' | Out-File $answers
  $env:ANDROID_RUN_WHO = "$env:USERPROFILE\who"; New-Who $env:ANDROID_RUN_WHO
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=camera,front%20camera,camera%20film,old%20camera,where%20it%20is,who%20it%20is;end', 'org.example.checks'
  foreach ($i in 1..600) { if (@($b.Said) -match '^CHECKS ' -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  $inside = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($b.Process.Id) AND Name='android-run.exe'" | Select-Object -First 1
  Check 'the app with the camera is in an AppContainer' ($inside -and [Box]::Take([int]$inside.ProcessId)) "process $($inside.ProcessId)"
  if ($inside) { $e = [Box]::File($film, $read); Check 'the camera itself is closed to it' ($e -eq 5) "error $e" }
  @($b.Said) -match '^(PASS|FAIL)'
  $end = "$(@($b.Said) -match '^CHECKS ')"
  Check 'it photographs and knows where it is' ($end -match '^CHECKS 6 passed, 0 failed') $end
  $window = if ($inside) { [W]::Own('AndroidEngineWindow', [int]$inside.ProcessId) } else { [IntPtr]::Zero }
  if ($window -ne [IntPtr]::Zero) { [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
  Check 'closing it ends both processes' ($b.Process.WaitForExit(20000) -and -not ($inside -and (Get-Process -Id $inside.ProcessId -ErrorAction Ignore)))
  # Its notification is shown by the process outside, and goes when the app does.
  'notifications=true' | Out-File $answers
  $b = Open-App '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=background;end', 'org.example.checks'
  foreach ($i in 1..150) { $window = [W]::Started('AndroidEngineWindow', $b.Process.Id); if ($window -ne [IntPtr]::Zero -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  foreach ($i in 1..150) { $at = [W]::Tray($window, 1); if ($at -or $b.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  Check 'its notification is next to the clock' ($at -and [Box]::Take([W]::Owner($window))) $at
  [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'the app ends when its music has ended' ($b.Process.WaitForExit(60000) -and $b.Process.ExitCode -eq 0) "exit code $(if ($b.Process.HasExited) { $b.Process.ExitCode })"
  Check 'and nothing of it stays next to the clock' (-not [W]::Tray($window, 1))
  # When Windows gives no box (here a folder for it is missing), the person decides, and "no" is no.
  Rename-Item "$Root/data/user_de/0" '0.away'
  try {
    $b = Open-App '--window', $app
    $dialog = [IntPtr]::Zero
    foreach ($i in 1..150) {
      $dialog = [W]::Own('#32770', $b.Process.Id)
      if ($dialog -ne [IntPtr]::Zero -or $b.Process.HasExited) { break }
      Start-Sleep -Milliseconds 200
    }
    Check 'an app without a box does not start unasked' ($dialog -ne [IntPtr]::Zero)
    Start-Sleep -Milliseconds 700
    if ($dialog -ne [IntPtr]::Zero) { Save (Get-Picture $dialog) 'nobox'; [void][W]::PostMessage($dialog, 0x466, [IntPtr]7, [IntPtr]::Zero) }
    Check 'after "no" it does not start' ($b.Process.WaitForExit(20000) -and $b.Process.ExitCode -eq 1 -and [W]::Own('AndroidEngineWindow', $b.Process.Id) -eq [IntPtr]::Zero) "exit code $(if ($b.Process.HasExited) { $b.Process.ExitCode })"
  } finally {
    if (-not $b.Process.HasExited) { $b.Process.Kill($true); $b.Process.WaitForExit() }
    Remove-Item -Recurse "$Root/data/user_de/0" -ErrorAction Ignore
    Rename-Item "$Root/data/user_de/0.away" '0'
  }
  $boxes = "$env:LOCALAPPDATA\Packages\androidEngine.*"
  $before = @(Get-Item $boxes -ErrorAction Ignore).Count
  & $Exe $Root --forget-boxes; $code = $LASTEXITCODE
  $after = @(Get-Item $boxes -ErrorAction Ignore).Count
  Check 'removing the program removes its boxes from Windows' ($before -gt 0 -and $after -eq 0 -and $code -eq 0) "$before before, $after after, exit code $code"
} catch {
  $_; $_.ScriptStackTrace; $script:failed++
} finally {
  foreach ($one in $first, $a, $b, $h) { if ($one -and -not $one.Process.HasExited) { $one.Process.Kill($true) } }
  Remove-Item $private, "$env:USERPROFILE\camera.raw" -ErrorAction Ignore
  foreach ($place in $places) { Remove-Item -Recurse -Force "$Root/$place/org.example.other" -ErrorAction Ignore }
}
if ($failed) {
  foreach ($one in $first, $a, $b, $h) { if ($one) {
    '==== log'
    $one.Log.Result -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI]/|not done|Aconfig|hiddenapi' } | Select-Object -Last 120 | ForEach-Object { $_.Substring(0, [Math]::Min(240, $_.Length)) }
  } }
}
Get-ChildItem $Out -Filter *.png | ForEach-Object { Show $_.BaseName }
"$failed failed"
if ($failed) { exit 1 }
exit 0
