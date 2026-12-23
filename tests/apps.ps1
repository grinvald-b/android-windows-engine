# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs the real apps of apps.txt on Windows, several at a time, and compares
# their pictures with those of apps_on_linux.sh.
# With -Card the windows are drawn by the graphics card, and then pictures may differ a little:
# in a few edges of letters, not in large areas.  A picture that is another one is a failure,
# and both are kept (-expected).  except=x,y,width,height in the list: what is there is
# not compared, for a clock that shows the time of day.  An app that is not there is a failure too: NOT TESTED.
#   apps.ps1 <android-run.exe> <Android folder> <folder with APKs> <pictures of Linux> <where to put pictures> [-Card]
param([string]$Exe, [string]$Root, [string]$Apks, [string]$Expected, [string]$Out, [int]$Limit = 40, [switch]$Card)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root; $Expected = Resolve-Path $Expected
New-Item -ItemType Directory -Force $Out, "$Root/data/apps" | Out-Null
$Out = Resolve-Path $Out
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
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
  /** How many pixels differ; -1 if the sizes do. */
  public static int Different(string one, string two) {
    Size s, t; var a = Read(one, out s); var b = Read(two, out t); if (s != t) return -1;
    int n = 0; for (int i = 0; i < a.Length; i++) if (a[i] != b[i]) n++; return n;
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

$lines = Get-Content "$PSScriptRoot/apps.txt" -Encoding utf8 | Where-Object { $_.Trim() }
$results = $lines | ForEach-Object -ThrottleLimit 4 -Parallel {
  $app, $steps = $_.Trim() -split '\s+'
  $Root = $using:Root; $Limit = $using:Limit; $Card = $using:Card
  if (-not (Test-Path "$using:Apks/$app.apk")) { return [pscustomobject]@{ App = $app; Missing = $true } }
  Copy-Item "$using:Apks/$app.apk" "$Root/data/apps/"
  # As on Linux it is opened for the first time: what it remembers from a run before would
  # show another screen.
  foreach ($place in 'user/0', 'user_de/0', 'app', 'app-lib') { Remove-Item -Recurse -Force "$Root/data/$place/$app" -ErrorAction Ignore }
  $steps = @($steps); $except = @($steps -like 'except=*' -replace '^except=')[0]; $steps = @($steps -notlike 'except=*')
  $n = 0
  Remove-Item "$Root/data/apps/$app-*.png" -ErrorAction Ignore
  $steps = @($steps | ForEach-Object { if ($_ -eq 'shot') { $n++; "shot=/data/apps/$app-$n.png" } else { $_ } }) + 'quit'
  $info = [Diagnostics.ProcessStartInfo]::new($using:Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$using:boot",
    "-Xbootclasspath-locations:$using:boot", '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/none', '-Xmx512m', 'engine.Main',
    '--verbose', $(if ($Card) { '--card' } else { '--software' }), "/data/apps/$app.apk") + $steps | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $info.Environment['ANDROID_RUN_TIMEZONE'] = 'Asia/Jerusalem'  # as on Linux
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $process = [Diagnostics.Process]::Start($info)
  $stdout = $process.StandardOutput.ReadToEndAsync(); $stderr = $process.StandardError.ReadToEndAsync()
  $ended = $process.WaitForExit($Limit * 1000)
  if (-not $ended) { $process.Kill(); $process.WaitForExit() }
  [pscustomobject]@{ App = $app; Shots = $n; Except = $(if ($except) { [int[]]($except -split ',') }); Code = if ($ended) { $process.ExitCode } else { 'too long' }
                     Seconds = $watch.Elapsed.TotalSeconds; Err = $stderr.Result + $stdout.Result }
}
$bad = 0; $most = if ($Card) { 3 } else { 1 }  # percent of the pixels
foreach ($r in $results | Sort-Object App) {
  if ($r.Missing) { "NOT TESTED  $($r.App): there is no APK"; $bad++; continue }
  $notes = @(); $ok = $r.Code -eq 0
  for ($i = 1; $i -le $r.Shots; $i++) {
    $name = "$($r.App)-$i.png"; $here = "$Root/data/apps/$name"; $there = "$Expected/$name"
    if (-not (Test-Path $here)) { $notes += "picture $i missing"; $ok = $false; continue }
    Copy-Item $here $Out
    if (-not (Test-Path $there)) { $notes += "picture $i has nothing to be compared with"; continue }
    $n = [Pictures]::Different($here, $there); $far = [Pictures]::Far($here, $there, $r.Except)
    $notes += "picture $i differs in $n pixels, clearly in $('{0:n1}' -f $far)%"
    if ($n -lt 0 -or $far -gt $most) { $ok = $false; $notes += "THAT IS ANOTHER PICTURE"; Copy-Item $there "$Out/$($r.App)-$i-expected.png"
      foreach ($p in "$($r.App)-$i", "$($r.App)-$i-expected") { "PNG $p.png " + [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Out/$p.png")) } }
  }
  '{0}  {1,-36} {2,5:n1} s  exit {3}  {4}' -f $(if ($ok) { 'PASS' } else { 'FAIL' }), $r.App, $r.Seconds, $r.Code, ($notes -join ', ')
  if ($ok) { continue }
  $bad++
  ($r.Err -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VD]/|hiddenapi|setting boot class path|not done|RippleDrawable|Aconfig|PackageParser: Unknown' } |
    Select-Object -First 60) -join "`n"
}
"$(@($lines).Count) apps in the list, $(@($results | Where-Object { -not $_.Missing }).Count) tested, $bad failed or not tested"
if ($bad) { exit 1 }
exit 0
