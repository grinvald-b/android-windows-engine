# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# [Pictures]: how much two pictures differ.
Add-Type -AssemblyName System.Drawing
$source = @'
using System; using System.Drawing; using System.Drawing.Imaging; using System.Runtime.InteropServices;
public static class Pictures {
  static int[] Read(string file, out Size size) {
    using (var b = new Bitmap(file)) {
      size = b.Size; var all = new int[size.Width * size.Height];
      var d = b.LockBits(new Rectangle(Point.Empty, size), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
      Marshal.Copy(d.Scan0, all, 0, all.Length); b.UnlockBits(d); return all;
    }
  }
  /** What is wrong with a picture, or null. */
  public static string Broken(string file) {
    try { Size s; Read(file, out s); return null; } catch (Exception e) { return e.GetType().Name + ": " + e.Message; }
  }
  /** How many pixels differ; -1 if the sizes do. */
  public static int Different(string one, string two) {
    Size s, t; var a = Read(one, out s); var b = Read(two, out t); if (s != t) return -1;
    int n = 0; for (int i = 0; i < a.Length; i++) if (a[i] != b[i]) n++; return n;
  }
  /** Whether it shows nothing at all: one colour, except for a few pixels in ten thousand. */
  public static bool Empty(string file) {
    Size s; var all = Read(file, out s); int one = 0, votes = 0, other = 0;
    foreach (int p in all) { if (votes == 0) one = p; votes += p == one ? 1 : -1; }  // (what is more than half of it)
    foreach (int p in all) if (p != one) other++;
    return other <= all.Length / 5000;
  }
  static bool Near(int a, int b) { for (int c = 0; c < 24; c += 8) if (Math.Abs((a >> c & 255) - (b >> c & 255)) > 24) return false; return true; }
  /** Percent of the pixels that differ between before and after which are in the later picture as in after; 0 if none differ.
      Only those in the area x, y, width, height, if there is one. */
  public static double Kept(string before, string after, string later, int[] area) {
    Size s, t, u; var a = Read(before, out s); var b = Read(after, out t); var c = Read(later, out u); if (s != t || t != u) return 0;
    int all = 0, kept = 0;
    for (int i = 0; i < a.Length; i++) {
      int x = i % s.Width, y = i / s.Width;
      if (area != null && (x < area[0] || x >= area[0] + area[2] || y < area[1] || y >= area[1] + area[3])) continue;
      if (!Near(a[i], b[i])) { all++; if (Near(b[i], c[i])) kept++; }
    }
    return all == 0 ? 0 : 100.0 * kept / all;
  }
  /** Percent of the pixels that anybody would see differ: by more than 24 of 255 in a colour. */
  public static double Far(string one, string two, int[] except) {
    Size s, t; var a = Read(one, out s); var b = Read(two, out t); if (s != t) return 100;
    int n = 0;
    for (int i = 0; i < a.Length; i++) {
      int x = i % s.Width, y = i / s.Width;
      if (except != null && x >= except[0] && x < except[0] + except[2] && y >= except[1] && y < except[1] + except[3]) continue;
      for (int c = 0; c < 24; c += 8) if (Math.Abs((a[i] >> c & 255) - (b[i] >> c & 255)) > 24) { n++; break; }
    }
    return 100.0 * n / a.Length;
  }
}
'@
Add-Type -TypeDefinition $source -ReferencedAssemblies System.Drawing.Common, System.Drawing.Primitives, System.Runtime.InteropServices, System.Private.Windows.GdiPlus, System.Private.Windows.Core -ErrorAction Stop

# The apps of apps.txt: every line has to come to a result, also when its APK is not there.
function Get-Apps { Get-Content "$PSScriptRoot/apps.txt" -Encoding utf8 | Where-Object { $_.Trim() } }
