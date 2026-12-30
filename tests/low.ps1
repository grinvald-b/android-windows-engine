# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# When the computer has hardly any memory left, an app hears of it as on a phone (onLowMemory), and goes on.
# The memory is only asked for and never used, so that nothing else on the computer has to make room; and it is
# given back at once.
#   low.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
Add-Type -TypeDefinition @'
using System; using System.Collections.Generic; using System.Runtime.InteropServices;
public static class Hog {
  [StructLayout(LayoutKind.Sequential)] struct Status { public uint size, load; public ulong all, left, promised, promises, space, places, more; }
  [DllImport("kernel32.dll")] static extern bool GlobalMemoryStatusEx(ref Status s);
  [DllImport("kernel32.dll")] static extern IntPtr VirtualAlloc(IntPtr at, UIntPtr size, uint how, uint may);
  [DllImport("kernel32.dll")] static extern bool VirtualFree(IntPtr at, UIntPtr size, uint how);
  static readonly List<IntPtr> pieces = new List<IntPtr>();
  static Status Now() { var s = new Status(); s.size = (uint)Marshal.SizeOf(typeof(Status)); GlobalMemoryStatusEx(ref s); return s; }
  public static string Left() { var s = Now(); return (s.promises >> 20) + " of " + (s.promised >> 20) + " MB"; }
  /** Asks for memory until Windows can promise only a twenty-fifth of all; false if there is no end of it. */
  public static bool Take() {
    for (int i = 0; i < 4000; i++) {
      var s = Now();
      if (s.promises < s.promised / 25) return true;
      var one = VirtualAlloc(IntPtr.Zero, (UIntPtr)(64u << 20), 0x3000, 4);
      if (one == IntPtr.Zero) return true;
      pieces.Add(one);
    }
    return false;
  }
  public static void Give() { foreach (var one in pieces) VirtualFree(one, UIntPtr.Zero, 0x8000); pieces.Clear(); }
}
'@
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
function Wait-For([scriptblock]$What, [double]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) { if (& $What) { return $true }; Start-Sleep -Milliseconds 50 }
  $false
}
$told = "$Root/data/user/0/org.example.checks/files/low.txt"; Remove-Item $told -ErrorAction Ignore
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', '-Ximage:/none', '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map',
  'engine.Main', '--verbose', '--window', '--intent=intent:#Intent;component=org.example.checks/.ChecksActivity;S.only=low;end', '/data/checks.apk') | ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false); $info.Environment['ANDROID_RUN_LOG'] = '1'
$process = [Diagnostics.Process]::Start($info); $said = $process.StandardError.ReadToEndAsync(); $script:w = [IntPtr]::Zero
try {
  [void](Wait-For { $script:w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); $script:w -ne [IntPtr]::Zero } 15)
  Check 'the app opens' (Wait-For { [W]::Title($w) -eq 'Checks' } 25) ([W]::Title($w))
  Start-Sleep -Seconds 7
  Check 'nothing is said while there is memory' (-not (Test-Path $told)) ([Hog]::Left())
  try {
    $taken = [Hog]::Take()
    Check 'hardly any memory is left' $taken ([Hog]::Left())
    $since = [Diagnostics.Stopwatch]::StartNew()
    Check 'the app hears of it' (Wait-For { Test-Path $told } 15) ('after {0:n1} s' -f $since.Elapsed.TotalSeconds)
  } finally { [Hog]::Give() }
  Start-Sleep -Seconds 7
  Check 'and it goes on' (-not $process.HasExited -and [W]::Title($w) -eq 'Checks') ([Hog]::Left())
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'it ends when it is closed' ($process.WaitForExit(30000) -and $process.ExitCode -eq 0) $(if ($process.HasExited) { "exit code $($process.ExitCode)" })
} finally {
  [Hog]::Give()
  if (-not $process.HasExited) { $process.Kill() }
  $lines = $said.Result -split "`n"
  $lines | Where-Object { $_ -match 'engine|Exception' -and $_ -notmatch 'not done|hiddenapi' } | Select-Object -Last 15
}
Check 'the engine says when there is memory again' ([bool]($lines -match 'the computer has memory again'))
"$failed failed"
if ($failed) { exit 1 }
exit 0
