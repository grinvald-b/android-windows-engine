# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What the tests with real windows share.  $Out is where pictures go.
Add-Type -AssemblyName System.Drawing
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class W {
  [StructLayout(LayoutKind.Sequential)] public struct Rect { public int L, T, R, B; public override string ToString() { return L + "," + T + " " + (R - L) + "x" + (B - T); } }
  [StructLayout(LayoutKind.Sequential)] public struct Point { public int X, Y; }
  [StructLayout(LayoutKind.Sequential)] struct Input { public int type; int pad; public long a, b, c, d; }
  [DllImport("user32", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindow(string c, string t);
  [DllImport("user32", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr w, StringBuilder s, int n);
  [DllImport("user32")] public static extern bool GetWindowRect(IntPtr w, out Rect r);
  [DllImport("user32")] public static extern bool GetClientRect(IntPtr w, out Rect r);
  [DllImport("user32")] static extern bool ClientToScreen(IntPtr w, ref Point p);
  [DllImport("user32")] public static extern bool SetWindowPos(IntPtr w, IntPtr after, int x, int y, int cx, int cy, uint f);
  [DllImport("user32")] public static extern bool PostMessage(IntPtr w, uint m, IntPtr a, IntPtr b);
  [DllImport("user32")] public static extern bool SetForegroundWindow(IntPtr w);
  [DllImport("user32")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32")] public static extern bool PrintWindow(IntPtr w, IntPtr dc, uint f);
  [DllImport("user32")] static extern bool SetCursorPos(int x, int y);
  [DllImport("user32")] static extern void mouse_event(uint f, int x, int y, int d, IntPtr e);
  [DllImport("user32")] static extern void keybd_event(byte k, byte s, uint f, IntPtr e);
  [DllImport("user32")] static extern bool SystemParametersInfo(uint a, uint b, out Rect r, uint f);
  [DllImport("user32", CharSet = CharSet.Unicode)] static extern IntPtr LoadKeyboardLayout(string n, uint f);
  [DllImport("user32")] static extern IntPtr SendMessageTimeout(IntPtr w, uint m, IntPtr a, IntPtr b, uint f, uint t, out IntPtr r);
  [DllImport("user32")] public static extern bool ShowWindow(IntPtr w, int c);
  [DllImport("user32")] public static extern bool IsIconic(IntPtr w);
  [DllImport("user32")] public static extern IntPtr GetWindow(IntPtr w, uint which);
  [DllImport("user32")] public static extern bool IsWindowVisible(IntPtr w);
  [DllImport("user32", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindowEx(IntPtr p, IntPtr after, string c, string t);
  [DllImport("user32")] static extern uint GetWindowThreadProcessId(IntPtr w, out int p);
  // A window of that process; other dialogs are asked to close: Windows has messages of its own on a new machine.
  [StructLayout(LayoutKind.Sequential)] struct About { public IntPtr Exit, Peb, Affinity, Priority, Id, Parent; }
  [DllImport("ntdll")] static extern int NtQueryInformationProcess(IntPtr p, int c, out About a, int n, IntPtr r);
  [DllImport("kernel32")] static extern IntPtr OpenProcess(uint a, bool i, int p);
  [DllImport("kernel32")] static extern bool CloseHandle(IntPtr h);
  static int Parent(int process) { IntPtr h = OpenProcess(0x1000, false, process); if (h == IntPtr.Zero) return 0; About a; int e = NtQueryInformationProcess(h, 0, out a, Marshal.SizeOf(typeof(About)), IntPtr.Zero); CloseHandle(h); return e == 0 ? (int)a.Parent : 0; }
  // The window of an app that was started: in a box it belongs to a child of that process.
  public static IntPtr Started(string c, int process) { return Own(c, process, true); }
  // The picture of that window next to the clock, as Windows itself tells: where it is, or nothing.
  [StructLayout(LayoutKind.Sequential)] struct Icon { public int Size; public IntPtr Window; public int Id; public Guid Guid; }
  [DllImport("shell32")] static extern int Shell_NotifyIconGetRect(ref Icon i, out Rect r);
  public static string Tray(IntPtr w, int id) { var i = new Icon { Size = Marshal.SizeOf(typeof(Icon)), Window = w, Id = id }; Rect r; int e = Shell_NotifyIconGetRect(ref i, out r); return e < 0 ? "" : r.ToString(); }
  [DllImport("user32")] static extern int GetWindowLong(IntPtr w, int what);
  public static bool Topmost(IntPtr w) { return (GetWindowLong(w, -20) & 8) != 0; }
  public static int Owner(IntPtr w) { int p; GetWindowThreadProcessId(w, out p); return p; }
  public static IntPtr Own(string c, int process) { return Own(c, process, false); }
  static IntPtr Own(string c, int process, bool started) { IntPtr w = IntPtr.Zero; while ((w = FindWindowEx(IntPtr.Zero, w, c, null)) != IntPtr.Zero) { int p; GetWindowThreadProcessId(w, out p); if (IsWindowVisible(w) && (p == process || started && Parent(p) == process)) return w; if (c[0] == '#' && IsWindowVisible(w)) PostMessage(w, 0x10, IntPtr.Zero, IntPtr.Zero); } return w; }
  // The dialog of that process and no other; nothing is closed.
  public static IntPtr Dialog(int process) { IntPtr w = IntPtr.Zero; while ((w = FindWindowEx(IntPtr.Zero, w, "#32770", null)) != IntPtr.Zero) { int p; GetWindowThreadProcessId(w, out p); if (p == process && IsWindowVisible(w)) return w; } return w; }
  // The question that is open over a window; nothing is closed.  (That of an app in a box is of the process outside.)
  public static IntPtr Question(IntPtr over) { IntPtr w = IntPtr.Zero; while ((w = FindWindowEx(IntPtr.Zero, w, "#32770", null)) != IntPtr.Zero) if (GetWindow(w, 4) == over && IsWindowVisible(w)) return w; return w; }
  // Whether it is the window of Windows in which files are chosen.
  public static bool ForFiles(IntPtr dialog) { return FindWindowEx(dialog, IntPtr.Zero, "DUIViewWndClassName", null) != IntPtr.Zero; }
  [DllImport("dwmapi")] static extern int DwmGetWindowAttribute(IntPtr w, int a, out Rect r, int n);
  // How many pixels in a thousand are clearly different.  The card draws edges in another way than memory.
  public static double Far(byte[] a, byte[] b) { if (a.Length != b.Length) return 1000; long n = 0; for (int i = 0; i + 2 < a.Length; i += 3) if (Math.Abs(a[i] - b[i]) > 40 || Math.Abs(a[i + 1] - b[i + 1]) > 40 || Math.Abs(a[i + 2] - b[i + 2]) > 40) n++; return n * 3000.0 / a.Length; }
  public static Rect Work() { Rect r; SystemParametersInfo(0x30, 0, out r, 0); return r; }
  public static Rect Seen(IntPtr w) { Rect r; if (DwmGetWindowAttribute(w, 9, out r, 16) != 0) GetWindowRect(w, out r); return r; }
  public static Rect Client(IntPtr w) { Rect r; GetClientRect(w, out r); var p = new Point(); ClientToScreen(w, ref p); return new Rect { L = p.X, T = p.Y, R = p.X + r.R, B = p.Y + r.B }; }
  public static string Title(IntPtr w) { var s = new StringBuilder(200); GetWindowText(w, s, 200); return s.ToString(); }
  public static void Move(int x, int y) { SetCursorPos(x, y); mouse_event(1, 0, 0, 0, IntPtr.Zero); }
  public static void Button(bool down) { mouse_event(down ? 2u : 4u, 0, 0, 0, IntPtr.Zero); }
  public static void Right(bool down) { mouse_event(down ? 8u : 16u, 0, 0, 0, IntPtr.Zero); }
  public static void Wheel(int by) { mouse_event(0x800, 0, 0, by, IntPtr.Zero); }
  public static void Hold(byte k, bool down) { keybd_event(k, 0, down ? 0u : 2u, IntPtr.Zero); }
  public static void Key(byte k) { keybd_event(k, 0, 0, IntPtr.Zero); System.Threading.Thread.Sleep(30); keybd_event(k, 0, 2, IntPtr.Zero); System.Threading.Thread.Sleep(30); }
  public static void Hebrew(IntPtr w) { IntPtr r; SendMessageTimeout(w, 0x50, IntPtr.Zero, LoadKeyboardLayout("0000040D", 0), 2, 2000, out r); }
}
'@
$script:failed = 0
function Check([string]$What, [bool]$Good, $Detail = '') {
  if (-not $Good) { $script:failed++ }
  '{0}  {1}  {2}' -f ($(if ($Good) { 'PASS' } else { 'FAIL' })), $What, $Detail
}
function Get-Picture([IntPtr]$Window) {
  $c = [W]::Client($Window)
  $b = [Drawing.Bitmap]::new([Math]::Max(1, $c.R - $c.L), [Math]::Max(1, $c.B - $c.T))
  $g = [Drawing.Graphics]::FromImage($b); $dc = $g.GetHdc()
  [void][W]::PrintWindow($Window, $dc, 3)
  $g.ReleaseHdc($dc); $g.Dispose()
  $b
}
function Get-Bytes([Drawing.Bitmap]$b) {
  $d = $b.LockBits([Drawing.Rectangle]::new(0, 0, $b.Width, $b.Height), 'ReadOnly', 'Format24bppRgb')
  $a = [byte[]]::new($d.Stride * $b.Height)
  [Runtime.InteropServices.Marshal]::Copy($d.Scan0, $a, 0, $a.Length); $b.UnlockBits($d)
  , $a
}
function Test-Same($a, $b) {
  $a.Width -eq $b.Width -and $a.Height -eq $b.Height -and
    [Linq.Enumerable]::SequenceEqual([byte[]](Get-Bytes $a), [byte[]](Get-Bytes $b))
}
function Get-Far($a, $b) { [W]::Far((Get-Bytes $a), (Get-Bytes $b)) }
# The picture once it no longer changes.
function Wait-Quiet([IntPtr]$Window) {
  $last = Get-Picture $Window; $same = 0
  foreach ($i in 1..60) {
    Start-Sleep -Milliseconds 120
    $now = Get-Picture $Window
    if (Test-Same $last $now) { $same++ } else { $same = 0 }
    $last = $now
    if ($same -ge 5) { break }
  }
  $last
}
function Click([IntPtr]$Window, [int]$X, [int]$Y) {
  $c = [W]::Client($Window)
  [W]::Move($c.L + $X, $c.T + $Y); Start-Sleep -Milliseconds 60
  [W]::Button($true); Start-Sleep -Milliseconds 80; [W]::Button($false)
}
# Brings a window to the front.  (Windows may refuse it to a program that the person does not work with, and then a click
# goes to what is above.)
function Set-Front([IntPtr]$Window) {
  foreach ($i in 1..20) {
    if ([W]::GetForegroundWindow() -eq $Window) { return $true }
    [void][W]::SetForegroundWindow($Window); Start-Sleep -Milliseconds 250
  }
  [W]::GetForegroundWindow() -eq $Window
}
# What the engine of this test ($opener, $Exe) left in Windows, and its processes: that of another folder is another phone.
function Get-Task {
  $path = [IO.Path]::GetFullPath($opener)
  Get-ScheduledTask 'Android Engine *' -ErrorAction Ignore | Where-Object { "$($_.Actions[0].Execute)".Trim('"') -eq $path }
}
# When Windows opens the engine next.  (The new task is there before the old one goes.  A process that is ended just between
# the two leaves both: the old one finds nothing to do, and the next plan takes it away.)
function Get-Next { @(Get-Task) | ForEach-Object { [datetimeoffset]$_.Triggers[0].StartBoundary } | Sort-Object | Select-Object -First 1 }
function Get-Engines { @(Get-Process android-run -ErrorAction Ignore | Where-Object Path -eq $Exe) }
# Their windows that are seen.
function Get-Windows {
  $ours = @(Get-Engines | ForEach-Object Id); $w = [IntPtr]::Zero
  while (($w = [W]::FindWindowEx([IntPtr]::Zero, $w, 'AndroidEngineWindow', [NullString]::Value)) -ne [IntPtr]::Zero) { if ([W]::Owner($w) -in $ours -and [W]::IsWindowVisible($w)) { $w } }
}
$beginsKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
function Get-Begins {
  $path = [IO.Path]::GetFullPath($opener); $key = Get-Item $beginsKey
  $key.Property | Where-Object { $_ -like 'Android Engine *' -and $key.GetValue($_) -eq "`"$path`" --wake" }
}
function Test-Inside([IntPtr]$Window) {
  $r = [W]::Seen($Window); $w = [W]::Work()
  $r.L -ge $w.L -and $r.T -ge $w.T -and $r.R -le $w.R -and $r.B -le $w.B
}
function Save($Picture, [string]$Name) { $Picture.Save("$Out/$Name.png") }
# As base64, for a log.
function Show([string]$Name) { "PNG $(Split-Path $Out -Leaf)/$Name.png " + [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Out/$Name.png")) }
# What Windows has in its list of messages from apps of the engine: whose it is, and all that it says.  (Only the PowerShell
# of Windows itself can ask that.)
function Get-Messages {
  $ask = @'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
[void][Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime]
foreach ($key in Get-ChildItem HKCU:\Software\Classes\AppUserModelId -ErrorAction Ignore | Where-Object PSChildName -like 'androidEngine.*') {
  foreach ($one in [Windows.UI.Notifications.ToastNotificationManager]::History.GetHistory($key.PSChildName)) { "$($key.GetValue('DisplayName')): $($one.Content.GetXml())" }
}
'@
  powershell.exe -NoProfile -EncodedCommand ([Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($ask))) 2>$null
}
function Wait-Window([string]$Class, [int]$Seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
    $w = [W]::FindWindow($Class, [NullString]::Value)
    if ($w -ne [IntPtr]::Zero) { return $w }
    Start-Sleep -Milliseconds 100
  }
  [IntPtr]::Zero
}
