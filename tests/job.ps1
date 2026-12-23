# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# A program of a test with all that it starts: only these end with it, whatever else runs on the PC.
Add-Type @'
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
public sealed class Together : IDisposable {
  [DllImport("kernel32", SetLastError = true, CharSet = CharSet.Unicode)] static extern IntPtr CreateJobObject(IntPtr security, string name);
  [DllImport("kernel32", SetLastError = true)] static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
  [DllImport("kernel32", SetLastError = true)] static extern bool TerminateJobObject(IntPtr job, uint code);
  [DllImport("kernel32", SetLastError = true)] static extern bool CloseHandle(IntPtr handle);
  static void Must(bool good) { if (!good) throw new Win32Exception(); }
  IntPtr job;
  public Together(Process first) {
    job = CreateJobObject(IntPtr.Zero, null);
    Must(job != IntPtr.Zero);
    // (It may have ended by now, and then it is in none.)
    if (!AssignProcessToJobObject(job, first.Handle) && !first.WaitForExit(1000)) throw new Win32Exception();
  }
  public void End() { Must(TerminateJobObject(job, 1)); }
  public void Dispose() { if (job != IntPtr.Zero) { CloseHandle(job); job = IntPtr.Zero; } }
}
'@
# The test itself: what a program started ends with it, and one of the same name that somebody else started does not.
function Test-Together {
  $other = Start-Process ping -ArgumentList '-n', '60', '127.0.0.1' -PassThru -WindowStyle Hidden
  $first = Start-Process cmd -ArgumentList '/c', 'ping -n 60 127.0.0.1 & ping -n 60 127.0.0.1' -PassThru -WindowStyle Hidden
  $all = [Together]::new($first)
  $child = $null
  for ($i = 0; $i -lt 50 -and -not $child; $i++) {
    Start-Sleep -Milliseconds 100
    $child = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($first.Id) AND Name='ping.exe'" | Select-Object -First 1
  }
  $all.End(); $all.Dispose(); Start-Sleep -Milliseconds 500
  $good = $child -and -not (Get-Process -Id $child.ProcessId -ErrorAction Ignore) -and $first.HasExited -and -not $other.HasExited
  $other.Kill()
  [bool]$good
}
