# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An engine of another folder of this computer, with the work of somebody in it: a test closes and ends only what is its own.
# It is a process of the same name with a window of the same class.  For the tests that dot-source windows.ps1.
function Start-Stranger([string]$Folder) {
  $place = New-Item -ItemType Directory -Force "$Folder/stranger"
  Copy-Item "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" "$place/android-run.exe" -Force
  $script = @'
Add-Type -TypeDefinition @"
using System; using System.Runtime.InteropServices;
public static class Stranger {
  [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)] struct Class { public int Size, Style; public IntPtr Proc; public int A, B; public IntPtr Instance, Icon, Cursor, Brush; public string Menu, Name; public IntPtr Small; }
  [StructLayout(LayoutKind.Sequential)] struct Message { public IntPtr Window; public uint What; public IntPtr W, L; public uint Time; public int X, Y; }
  [DllImport("user32", CharSet = CharSet.Unicode)] static extern ushort RegisterClassExW(ref Class c);
  [DllImport("user32", CharSet = CharSet.Unicode)] static extern IntPtr CreateWindowExW(int e, string c, string t, int s, int x, int y, int w, int h, IntPtr p, IntPtr m, IntPtr i, IntPtr d);
  [DllImport("user32")] static extern int GetMessageW(out Message m, IntPtr w, uint a, uint b);
  [DllImport("user32")] static extern IntPtr DispatchMessageW(ref Message m);
  [DllImport("kernel32", CharSet = CharSet.Unicode)] static extern IntPtr GetModuleHandleW(string n);
  [DllImport("kernel32", CharSet = CharSet.Ansi)] static extern IntPtr GetProcAddress(IntPtr m, string n);
  public static void Live() {
    var c = new Class { Size = Marshal.SizeOf(typeof(Class)), Proc = GetProcAddress(GetModuleHandleW("user32"), "DefWindowProcW"), Name = "AndroidEngineWindow", Instance = GetModuleHandleW(null) };
    if (RegisterClassExW(ref c) == 0) throw new Exception("class " + Marshal.GetLastWin32Error());
    // At the edge, small, and never in front of what is tested.
    if (CreateWindowExW(0x08000000, "AndroidEngineWindow", "Stranger", 0x10000000, 0, 0, 120, 60, IntPtr.Zero, IntPtr.Zero, c.Instance, IntPtr.Zero) == IntPtr.Zero) throw new Exception("window");
    Message m; while (GetMessageW(out m, IntPtr.Zero, 0, 0) > 0) DispatchMessageW(ref m);
  }
}
"@
[Stranger]::Live()
'@
  # Without a console, but not "hidden": Windows would hide its first window too.
  $start = [Diagnostics.ProcessStartInfo]::new("$(Resolve-Path "$place/android-run.exe")", "-NoProfile -EncodedCommand $([Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($script)))")
  $start.UseShellExecute = $false; $start.CreateNoWindow = $true
  $p = [Diagnostics.Process]::Start($start)
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt 30 -and -not $p.HasExited -and [W]::Own('AndroidEngineWindow', $p.Id) -eq [IntPtr]::Zero) { Start-Sleep -Milliseconds 100 }
  Check 'an engine of another folder has a window' ([W]::Own('AndroidEngineWindow', $p.Id) -ne [IntPtr]::Zero) "after $([int]$watch.Elapsed.TotalSeconds) s, ended: $($p.HasExited)" | Write-Host
  $p
}
# At the end of a test, also of one that failed.
function Stop-Stranger($Process) {
  $there = -not $Process.HasExited; $window = $there -and [W]::Own('AndroidEngineWindow', $Process.Id) -ne [IntPtr]::Zero
  Check 'an engine of another folder goes on, with its window' ($there -and $window) "process $there, window $window"
  if ($there) { Stop-Process -Id $Process.Id -Force }
}
