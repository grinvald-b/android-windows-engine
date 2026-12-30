# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Takes what Windows can still promise of its memory, for tests of a computer with little of it.  The memory is only
# asked for and never used, so that nothing else on the computer has to make room.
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
  /** All that Windows can promise, in MB. */
  public static long All() { return (long)(Now().promised >> 20); }
  /** Asks for memory until Windows can promise only so many MB more; false if there is no end of it. */
  public static bool Take(long leave) {
    for (int i = 0; i < 4000; i++) {
      if ((long)(Now().promises >> 20) < leave) return true;
      var one = VirtualAlloc(IntPtr.Zero, (UIntPtr)(64u << 20), 0x3000, 4);
      if (one == IntPtr.Zero) return true;
      pieces.Add(one);
    }
    return false;
  }
  public static void Give() { foreach (var one in pieces) VirtualFree(one, UIntPtr.Zero, 0x8000); pieces.Clear(); }
}
'@
