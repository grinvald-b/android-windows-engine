# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Whether an app in a window is in a box of Windows (box.cc).  The app itself tries to reach
# what others have kept (as in apart.ps1).  Then this test takes the identity that Windows gave
# its process, and asks Windows with it for files, as native code of the app could.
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
  public static int Process(int id, uint access) {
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
$places = 'data/user/0', 'data/user_de/0', 'data/system/keys', 'storage/emulated/0/Android/data', 'storage/emulated/0/Android/obb'
foreach ($place in $places) {
  New-Item -ItemType Directory -Force "$Root/$place/org.example.other" | Out-Null
  [IO.File]::WriteAllText("$Root/$place/org.example.other/secret.txt", 'a secret')
}
$private = "$env:USERPROFILE\of the person.txt"; [IO.File]::WriteAllText($private, 'a letter')
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
function Open-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    "-Ximage:$image", '-Xmx512m', 'engine.Main', '--verbose', '--software') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  $lines = [Collections.Concurrent.ConcurrentQueue[string]]::new()
  Register-ObjectEvent $p OutputDataReceived -MessageData $lines -Action { if ($EventArgs.Data) { $Event.MessageData.Enqueue($EventArgs.Data.Trim()) } } | Out-Null
  $p.BeginOutputReadLine()
  [pscustomobject]@{ Process = $p; Said = $lines; Log = $p.StandardError.ReadToEndAsync() }
}
$a = $null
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
  foreach ($path in $refused.Keys | Sort-Object) { foreach ($access in $refused[$path]) {
    $e = [Box]::File(($path -replace '/', '\'), $access)
    Check "$(if ($access -eq $read) { 'read ' } else { 'write' }) $($path.Replace("$Root", '')) is refused" ($e -eq 5) "error $e"
  } }
  foreach ($path in "$Root/data/user/0/$app", "$Root/data/system/keys/$app", "$Root/storage/emulated/0") {
    $e = [Box]::File(($path -replace '/', '\'), $read -bor $write)
    Check "its own $($path.Replace("$Root", '')) is open to it" ($e -eq 0) "error $e"
  }
  foreach ($other in @($PID, $a.Process.Id)) {
    $e = [Box]::Process($other, 0x10 -bor 0x20 -bor 0x8 -bor 0x40)  # its memory, and its handles
    Check "process $other is closed to it" ($e -eq 5) "error $e"
  }
  foreach ($i in 1..450) { if (@($a.Said) -match '^APART ' -or $a.Process.HasExited) { break }; Start-Sleep -Milliseconds 200 }
  $end = "$(@($a.Said) -match '^APART ')"
  @($a.Said) -match '^FAIL'
  Check 'its own attempts' ($end -match '^APART [1-9]\d* passed, 0 failed$') $end
  Save (Get-Picture $window) 'box'
  [void][W]::PostMessage($window, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closing it ends both processes' ($a.Process.WaitForExit(20000) -and -not (Get-Process -Id $id -ErrorAction Ignore)) "exit code $(if ($a.Process.HasExited) { $a.Process.ExitCode })"
  foreach ($place in $places) {
    $all = @(Get-ChildItem "$Root/$place/org.example.other" -Recurse)
    Check "$place is as it was" ($all.Count -eq 1 -and (Get-Content "$Root/$place/org.example.other/secret.txt" -Raw) -eq 'a secret')
  }
  $boxes = "$env:LOCALAPPDATA\Packages\androidEngine.*"
  $before = @(Get-Item $boxes -ErrorAction Ignore).Count
  & $Exe $Root --forget-boxes; $code = $LASTEXITCODE
  $after = @(Get-Item $boxes -ErrorAction Ignore).Count
  Check 'removing the program removes its boxes from Windows' ($before -gt 0 -and $after -eq 0 -and $code -eq 0) "$before before, $after after, exit code $code"
} catch {
  $_; $_.ScriptStackTrace; $script:failed++
} finally {
  foreach ($one in $first, $a) { if ($one -and -not $one.Process.HasExited) { $one.Process.Kill($true) } }
  Remove-Item $private -ErrorAction Ignore
  foreach ($place in $places) { Remove-Item -Recurse -Force "$Root/$place/org.example.other" -ErrorAction Ignore }
}
if ($failed) {
  foreach ($one in $first, $a) { if ($one) {
    '==== log'
    $one.Log.Result -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI]/|not done|Aconfig|hiddenapi' } | Select-Object -Last 120 | ForEach-Object { $_.Substring(0, [Math]::Min(240, $_.Length)) }
  } }
}
Get-ChildItem $Out -Filter *.png | ForEach-Object { Show $_.BaseName }
"$failed failed"
if ($failed) { exit 1 }
exit 0
