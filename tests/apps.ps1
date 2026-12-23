# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Runs the real apps of apps.txt on Windows, several at a time, and compares
# their pictures with those of apps_on_linux.sh.
# With -Card the windows are drawn by the graphics card, and then pictures may differ a little.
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
}
'@
Add-Type -TypeDefinition $source -ReferencedAssemblies System.Drawing.Common, System.Drawing.Primitives, System.Runtime.InteropServices, System.Private.Windows.GdiPlus, System.Private.Windows.Core -ErrorAction Stop

$lines = Get-Content "$PSScriptRoot/apps.txt" -Encoding utf8 | Where-Object { $_.Trim() }
$results = $lines | ForEach-Object -ThrottleLimit 4 -Parallel {
  $app, $steps = $_.Trim() -split '\s+'
  $Root = $using:Root; $Limit = $using:Limit; $Card = $using:Card
  if (-not (Test-Path "$using:Apks/$app.apk")) { return }
  Copy-Item "$using:Apks/$app.apk" "$Root/data/apps/"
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
  [pscustomobject]@{ App = $app; Shots = $n; Code = if ($ended) { $process.ExitCode } else { 'too long' }
                     Seconds = $watch.Elapsed.TotalSeconds; Err = $stderr.Result + $stdout.Result }
}
$bad = 0
foreach ($r in $results | Sort-Object App) {
  $notes = @(); $ok = $r.Code -eq 0
  for ($i = 1; $i -le $r.Shots; $i++) {
    $name = "$($r.App)-$i.png"; $here = "$Root/data/apps/$name"; $there = "$Expected/$name"
    if (-not (Test-Path $here)) { $notes += "picture $i missing"; $ok = $false; continue }
    Copy-Item $here $Out
    if (Test-Path $there) { $notes += "picture $i differs in $([Pictures]::Different($here, $there)) pixels" }
  }
  '{0}  {1,-36} {2,5:n1} s  exit {3}  {4}' -f $(if ($ok) { 'PASS' } else { 'FAIL' }), $r.App, $r.Seconds, $r.Code, ($notes -join ', ')
  if ($ok) { continue }
  $bad++
  ($r.Err -split "`n" | Where-Object { $_ -and $_ -notmatch '^[VD]/|hiddenapi|setting boot class path|not done|RippleDrawable|Aconfig|PackageParser: Unknown' } |
    Select-Object -First 60) -join "`n"
}
"$bad failed"
if ($bad) { exit 1 }
exit 0
