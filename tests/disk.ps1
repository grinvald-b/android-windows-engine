# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Whether what an app wants on the disk (fsync, msync) is there: this reads the places of its files on the disk
# itself, where Windows' cache is not in the way.  That is what is left after a power cut.
#   disk.ps1 <android-run.exe> <Android folder> [how often]
param([string]$Exe, [string]$Root, [int]$Times = 8)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;
public static class Disk {
  [DllImport("kernel32", CharSet = CharSet.Unicode, SetLastError = true)] static extern SafeFileHandle CreateFile(string n, uint a, uint s, IntPtr r, uint h, uint f, IntPtr t);
  [DllImport("kernel32", SetLastError = true)] static extern bool DeviceIoControl(SafeFileHandle h, uint c, byte[] i, int n, byte[] o, int m, out int got, IntPtr v);
  [DllImport("kernel32", SetLastError = true)] static extern bool SetFilePointerEx(SafeFileHandle h, long to, out long now, uint how);
  [DllImport("kernel32", SetLastError = true)] static extern bool ReadFile(SafeFileHandle h, IntPtr to, int n, out int got, IntPtr v);
  static void Must(bool good, string what) { if (!good) throw new Exception(what + ": error " + Marshal.GetLastWin32Error()); }
  static SafeFileHandle volume;
  // Before anything is written: Windows writes all that waits when somebody opens the disk.
  public static void Open(string path) {
    volume = CreateFile(@"\\.\" + Path.GetPathRoot(path).TrimEnd('\\'), 0x80000000, 3, IntPtr.Zero, 3, 0x20000000, IntPtr.Zero);  // no buffering
    Must(!volume.IsInvalid, "the disk");
  }
  // How many of the first `size` bytes of the file are `c` on the disk.
  public static int Count(string path, char c, int size, int cluster) {
    byte[] map = new byte[65536]; int got;
    using (var file = CreateFile(path, 0x80, 7, IntPtr.Zero, 3, 0, IntPtr.Zero)) {  // to read its attributes
      Must(!file.IsInvalid, path);
      Must(DeviceIoControl(file, 0x90073, new byte[8], 8, map, map.Length, out got, IntPtr.Zero), "FSCTL_GET_RETRIEVAL_POINTERS");
    }
    int count = 0; long at = BitConverter.ToInt64(map, 8);
    {
      IntPtr raw = Marshal.AllocHGlobal(cluster * 2), room = new IntPtr((raw.ToInt64() + cluster - 1) / cluster * cluster);
      byte[] part = new byte[cluster];
      for (int i = 0; i < BitConverter.ToInt32(map, 0); i++) {
        long next = BitConverter.ToInt64(map, 16 + 16 * i), place = BitConverter.ToInt64(map, 24 + 16 * i);
        for (; at < next && at * cluster < size; at++, place++) {
          long now; Must(SetFilePointerEx(volume, place * cluster, out now, 0), "SetFilePointerEx");
          Must(ReadFile(volume, room, cluster, out got, IntPtr.Zero), "ReadFile");
          Marshal.Copy(room, part, 0, cluster);
          foreach (byte b in part) if (b == c) count++;
        }
      }
      Marshal.FreeHGlobal(raw);
    }
    return count;
  }
}
'@
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $bad = 0; $size = 1MB; $told = 0
$letter = [IO.Path]::GetPathRoot($Root).Substring(0, 1)
$cluster = [int](Get-CimInstance Win32_Volume -Filter "DriveLetter='${letter}:'").BlockSize
[Disk]::Open($Root)
foreach ($time in 1..$Times) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe); $info.ArgumentList.Add($Root); $info.ArgumentList.Add('/data/sync'); $info.ArgumentList.Add('hold')
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $p = [Diagnostics.Process]::Start($info); $log = $p.StandardError.ReadToEndAsync(); $said = @()
  while ($null -ne ($line = $p.StandardOutput.ReadLine())) { $said += $line; if ($line -eq 'ready') { break } }
  $left = [Disk]::Count("$Root\data\disk\left".Replace('/', '\'), 'L', $size, $cluster)
  $asked = [Disk]::Count("$Root\data\disk\asked".Replace('/', '\'), 'A', $size, $cluster)
  $mapped = [Disk]::Count("$Root\data\disk\mapped".Replace('/', '\'), 'M', $size, $cluster)
  $p.Kill(); $p.WaitForExit()
  $good = $asked -eq $size -and $mapped -eq $size -and "$said" -eq 'msync: 0  fsync: 0  ready'
  if (-not $good) { $bad++; $said; $log.Result }
  if ($left -lt $size) { $told++ }
  "$(if ($good) { 'PASS' } else { 'FAIL' })  on the disk: $asked bytes after fsync, $mapped after msync; $left of a file that nobody asked for"
}
# (Windows writes the others when it likes.  If that were always at once, this test would tell nothing.)
if (-not $told) { $bad++; 'FAIL  the test cannot tell whether anything waits for the disk' }
Remove-Item -Recurse -Force "$Root/data/disk"
if ($bad) { "$bad failed"; exit 1 }
exit 0
