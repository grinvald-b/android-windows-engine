# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Opens the test app in a real window and uses it as a person does: the mouse,
# the keyboard in Hebrew, dragging, another size, closing.
#   window.ps1 <android-run.exe> <Android folder> <pictures of the steps run> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Steps, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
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
  [DllImport("dwmapi")] static extern int DwmGetWindowAttribute(IntPtr w, int a, out Rect r, int n);
  // How many pixels in a thousand are clearly different.  The card draws edges in another way than memory.
  public static double Far(byte[] a, byte[] b) { if (a.Length != b.Length) return 1000; long n = 0; for (int i = 0; i + 2 < a.Length; i += 3) if (Math.Abs(a[i] - b[i]) > 40 || Math.Abs(a[i + 1] - b[i + 1]) > 40 || Math.Abs(a[i + 2] - b[i + 2]) > 40) n++; return n * 3000.0 / a.Length; }
  public static Rect Work() { Rect r; SystemParametersInfo(0x30, 0, out r, 0); return r; }
  public static Rect Seen(IntPtr w) { Rect r; if (DwmGetWindowAttribute(w, 9, out r, 16) != 0) GetWindowRect(w, out r); return r; }
  public static Rect Client(IntPtr w) { Rect r; GetClientRect(w, out r); var p = new Point(); ClientToScreen(w, ref p); return new Rect { L = p.X, T = p.Y, R = p.X + r.R, B = p.Y + r.B }; }
  public static string Title(IntPtr w) { var s = new StringBuilder(200); GetWindowText(w, s, 200); return s.ToString(); }
  public static void Move(int x, int y) { SetCursorPos(x, y); mouse_event(1, 0, 0, 0, IntPtr.Zero); }
  public static void Button(bool down) { mouse_event(down ? 2u : 4u, 0, 0, 0, IntPtr.Zero); }
  public static void Key(byte k) { keybd_event(k, 0, 0, IntPtr.Zero); System.Threading.Thread.Sleep(30); keybd_event(k, 0, 2, IntPtr.Zero); System.Threading.Thread.Sleep(30); }
  public static void Hebrew(IntPtr w) { IntPtr r; SendMessageTimeout(w, 0x50, IntPtr.Zero, LoadKeyboardLayout("0000040D", 0), 2, 2000, out r); }
}
'@
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $Steps = Resolve-Path $Steps
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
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
function Test-Inside([IntPtr]$Window) {
  $r = [W]::Seen($Window); $w = [W]::Work()
  $r.L -ge $w.L -and $r.T -ge $w.T -and $r.R -le $w.R -and $r.B -le $w.B
}
function Save($Picture, [string]$Name) { $Picture.Save("$Out/$Name.png") }

$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$info = [Diagnostics.ProcessStartInfo]::new($Exe)
@($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
  '-Xusejit:false', '-Ximage:/none', '-Xmx512m', 'engine.Main', '--verbose', '--window', '/data/hello.apk') |
  ForEach-Object { $info.ArgumentList.Add($_) }
$info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
$info.Environment['ANDROID_RUN_LOG'] = '1'
$watch = [Diagnostics.Stopwatch]::StartNew()
$process = [Diagnostics.Process]::Start($info)
$errors = $process.StandardError.ReadToEndAsync()
try {
  $w = [IntPtr]::Zero
  while ($w -eq [IntPtr]::Zero -and $watch.Elapsed.TotalSeconds -lt 10) {
    Start-Sleep -Milliseconds 20; $w = [W]::FindWindow('AndroidEngineWindow', $null)
  }
  Check 'the window opens' ($w -ne [IntPtr]::Zero) ('{0:n2} s' -f $watch.Elapsed.TotalSeconds)
  while ([W]::Title($w) -eq '' -and $watch.Elapsed.TotalSeconds -lt 20) { Start-Sleep -Milliseconds 20 }
  Check 'the app shows itself' ([W]::Title($w) -ne '') ('{0:n2} s' -f $watch.Elapsed.TotalSeconds)
  $picture = Wait-Quiet $w; Save $picture 'w1'
  Check 'its name is the title' ([W]::Title($w) -eq 'שלום אנדרואיד') ([W]::Title($w))
  "screen $([W]::Work()), window $([W]::Seen($w)), inside $([W]::Client($w))"
  Check 'the window is on the screen' (Test-Inside $w)
  $want = [Drawing.Bitmap]::new("$Steps/1.png")
  if ($picture.Width -eq $want.Width -and $picture.Height -eq $want.Height) {
    $far = Get-Far $picture $want; Check 'the picture is right' ($far -lt 8) ('{0:n1} of 1000 pixels are others' -f $far)
  }

  [void][W]::SetForegroundWindow($w)
  Click $w 200 177; $picture = Wait-Quiet $w; Save $picture 'w2'
  $want = [Drawing.Bitmap]::new("$Steps/2.png")
  if ($picture.Height -eq $want.Height) { $far = Get-Far $picture $want; Check 'a click counts' ($far -lt 8) ('{0:n1} of 1000 pixels are others' -f $far) }

  Click $w 200 245; [W]::Hebrew($w); $before = Wait-Quiet $w
  foreach ($k in 'AKUO123'.ToCharArray()) { [W]::Key([byte]$k) }  # "shalom" in Hebrew, and numbers
  $picture = Wait-Quiet $w; Save $picture 'w3'
  Check 'the keyboard types' (-not (Test-Same $picture $before))
  $want = [Drawing.Bitmap]::new("$Steps/3.png")
  if ($picture.Height -eq $want.Height) { $far = Get-Far $picture $want; Check 'and in Hebrew' ($far -lt 8) ('{0:n1} of 1000 pixels are others' -f $far) }
  $typed = $picture
  [W]::Key(65); [W]::Key(8)
  $picture = Wait-Quiet $w
  Check 'a letter and backspace change nothing' (Test-Same $picture $typed)

  $screen = [Drawing.Bitmap]::new([W]::Work().R, [W]::Work().B)
  $g = [Drawing.Graphics]::FromImage($screen); $g.CopyFromScreen(0, 0, 0, 0, $screen.Size); Save $screen 'screen'

  # It does not get lost.
  foreach ($place in @(-900, -900), @(5000, 5000), @(-200, 400)) {
    [void][W]::SetWindowPos($w, [IntPtr]::Zero, $place[0], $place[1], 0, 0, 0x15); Start-Sleep -Milliseconds 100
    Check "moved to $place it stays on the screen" (Test-Inside $w) ([W]::Seen($w))
  }
  $r = [W]::Seen($w); $work = [W]::Work()
  [W]::Move($r.L + 120, $r.T + 12); Start-Sleep -Milliseconds 50; [W]::Button($true); Start-Sleep -Milliseconds 100
  foreach ($i in 1..10) { [W]::Move($r.L + 120 + 20 * $i, $r.T + 12 + [int](($work.B - $r.T - 30) * $i / 10)); Start-Sleep -Milliseconds 20 }
  [W]::Button($false); Start-Sleep -Milliseconds 300
  Check 'dragged to the bottom it comes back' ((Test-Inside $w) -and [W]::Seen($w).L -ne $r.L) ([W]::Seen($w))
  [void][W]::SetWindowPos($w, [IntPtr]::Zero, 0, 0, 9000, 9000, 0x14); Start-Sleep -Milliseconds 100
  Check 'larger than the screen it is made to fit' (Test-Inside $w) ([W]::Seen($w))

  [void][W]::SetWindowPos($w, [IntPtr]::Zero, 100, 60, 700, 500, 0x14)
  $picture = Wait-Quiet $w; Save $picture 'w4'
  $c = [W]::Client($w)
  # The app has drawn itself again if the bottom left corner is its background and nothing is stretched.
  Check 'another size' ($picture.Width -eq $c.R - $c.L -and $picture.Width -gt $picture.Height) "$($picture.Width)x$($picture.Height)"

  [W]::Key(27); Start-Sleep -Milliseconds 600
  Check 'back on the first screen minimizes' ([W]::IsIconic($w))
  [void][W]::ShowWindow($w, 9); Start-Sleep -Milliseconds 300
  $picture = Wait-Quiet $w; Save $picture 'w5'
  Check 'and it is still there' (-not $process.HasExited -and (Test-Inside $w))

  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  $watch.Restart(); $ended = $process.WaitForExit(6000)
  Check 'closing ends the app' ($ended -and $process.ExitCode -eq 0) ('{0:n2} s, exit code {1}' -f $watch.Elapsed.TotalSeconds, $process.ExitCode)
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $text = $errors.Result -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VD]/|hiddenapi|setting boot class path|not done|RippleDrawable' }
  '--- log'; ($text | Select-Object -First 90) -join "`n"
}
if ($failed) { "$failed failed"; exit 1 }
'all passed'
exit 0
