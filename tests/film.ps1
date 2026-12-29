# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Whether the sound of a film comes together with its picture.  The film is black and still, and every two seconds it is
# white and beeps for a tenth of a second.  This looks at the screen and listens to what Windows plays, both by the one
# clock of Windows, and compares.  With a virtual cable (VB-CABLE) as the loudspeaker it also listens at the far end of
# it, where the sound comes out as late as it does for a person.
# People begin to notice sound that is 45 ms early or 125 ms late (ITU-R BT.1359).
#   film.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'org.example.checks'
. "$PSScriptRoot/sites.ps1"
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
Add-Type -TypeDefinition @'
using System; using System.Collections.Generic; using System.Diagnostics; using System.Runtime.InteropServices; using System.Threading;
[ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)] interface IDevices {
  [PreserveSig] int EnumAudioEndpoints(int flow, int states, out IDeviceList all); [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out IDevice one); }
[ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)] interface IDeviceList {
  [PreserveSig] int GetCount(out int n); [PreserveSig] int Item(int i, out IDevice one); }
[ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)] interface IDevice {
  [PreserveSig] int Activate(ref Guid id, int context, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); [PreserveSig] int OpenPropertyStore(int how, out IFacts facts); }
[StructLayout(LayoutKind.Sequential)] struct Key { public Guid Id; public int N; }
[StructLayout(LayoutKind.Sequential)] struct Fact { public long Kind; public IntPtr Value, More; }
[ComImport, Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)] interface IFacts {
  [PreserveSig] int GetCount(out int n); [PreserveSig] int GetAt(int i, out Key k); [PreserveSig] int GetValue(ref Key k, out Fact v); }
[ComImport, Guid("1CB9AD4C-DBFA-4C32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)] interface IClient {
  [PreserveSig] int Initialize(int mode, int flags, long length, long period, ref Wave format, IntPtr session); [PreserveSig] int GetBufferSize(out int n); [PreserveSig] int GetStreamLatency(out long n);
  [PreserveSig] int GetCurrentPadding(out int n); [PreserveSig] int IsFormatSupported(int mode, IntPtr f, out IntPtr other); [PreserveSig] int GetMixFormat(out IntPtr f); [PreserveSig] int GetDevicePeriod(out long a, out long b);
  [PreserveSig] int Start(); [PreserveSig] int Stop(); [PreserveSig] int Reset(); [PreserveSig] int SetEventHandle(IntPtr h); [PreserveSig] int GetService(ref Guid id, [MarshalAs(UnmanagedType.IUnknown)] out object o); }
[ComImport, Guid("C8ADBD64-E71E-48A0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)] interface ICapture {
  [PreserveSig] int GetBuffer(out IntPtr data, out int frames, out int flags, out long at, out long when); [PreserveSig] int ReleaseBuffer(int frames); [PreserveSig] int GetNextPacketSize(out int n); }
[StructLayout(LayoutKind.Sequential, Pack = 2)] struct Wave { public short Kind, Channels; public int Rate, Bytes; public short Frame, Bits, More; }
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class Devices { }
// Times are in units of 100 ns, of the clock of Windows (QueryPerformanceCounter).
public class Senses {
  [DllImport("user32")] static extern IntPtr GetDC(IntPtr w); [DllImport("gdi32")] static extern int GetPixel(IntPtr dc, int x, int y);
  public readonly List<long> Flashes = new List<long>(), Beeps = new List<long>(); public string Error = ""; public string Name = ""; public int Looks; public long Heard; volatile bool stop; readonly List<Thread> all = new List<Thread>();
  static long Now() { return (long)(Stopwatch.GetTimestamp() * (1e7 / Stopwatch.Frequency)); }
  void Go(Action what) { var t = new Thread(() => { try { what(); } catch (Exception e) { Error += e.Message + "; "; } }); t.IsBackground = true; t.Start(); all.Add(t); }
  public void Look(int x, int y) { Go(() => {
    var dc = GetDC(IntPtr.Zero); long dark = 0, before = Now();
    while (!stop) { int c = GetPixel(dc, x, y); long now = Now(); Looks++; bool light = c != -1 && ((c >> 8) & 255) > 128;
      if (!light) { if (dark == 0) dark = now; } else { if (dark != 0 && now - dark > 5000000) lock (Flashes) Flashes.Add((before + now) / 2); dark = 0; }
      before = now; Thread.Sleep(1); }
  }); }
  static string NameOf(IDevice d) { IFacts f; Fact v; var k = new Key { Id = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0"), N = 14 }; return d.OpenPropertyStore(0, out f) == 0 && f.GetValue(ref k, out v) == 0 ? Marshal.PtrToStringUni(v.Value) : ""; }
  static void Must(int e, string what) { if (e < 0) throw new Exception(what + ": " + e.ToString("x")); }
  // What Windows gives to the loudspeaker (loopback), or what comes in at the input of that name.
  public void Listen(string input) { Go(() => {
    var devices = (IDevices)new Devices(); IDevice one = null;
    if (input == null) Must(devices.GetDefaultAudioEndpoint(0, 0, out one), "no loudspeaker");
    else { IDeviceList list; int n; Must(devices.EnumAudioEndpoints(1, 1, out list), "inputs"); list.GetCount(out n); for (int i = 0; i < n; i++) { IDevice d; list.Item(i, out d); if (NameOf(d).Contains(input)) one = d; } if (one == null) throw new Exception("no input " + input); }
    Name = NameOf(one); object o; var id = typeof(IClient).GUID; Must(one.Activate(ref id, 23, IntPtr.Zero, out o), "activate"); var client = (IClient)o;
    var wave = new Wave { Kind = 3, Channels = 2, Rate = 48000, Bytes = 384000, Frame = 8, Bits = 32 };
    Must(client.Initialize(0, unchecked((int)0x88000000) | (input == null ? 0x20000 : 0), 10000000, 0, ref wave, IntPtr.Zero), "initialize");
    id = typeof(ICapture).GUID; Must(client.GetService(ref id, out o), "capture"); var capture = (ICapture)o; Must(client.Start(), "start");
    long quiet = 0; var part = new float[2];
    while (!stop) { int next; Must(capture.GetNextPacketSize(out next), "packet"); if (next == 0) { Thread.Sleep(2); continue; }
      IntPtr data; int frames, flags; long at, when; Must(capture.GetBuffer(out data, out frames, out flags, out at, out when), "buffer");
      var all = new float[frames * 2]; if ((flags & 2) == 0) Marshal.Copy(data, all, 0, all.Length); capture.ReleaseBuffer(frames);
      for (int i = 0; i < frames; i++) { long t = when + (long)(i * (1e7 / 48000)); bool loud = Math.Abs(all[2 * i]) > 0.1f;
        if (quiet == 0) quiet = t; if (loud) { if (t - quiet > 5000000) lock (Beeps) Beeps.Add(t); quiet = t; } }
      Heard += frames; }
    client.Stop();
  }); }
  public void Stop() { stop = true; foreach (var t in all) t.Join(5000); }
}
'@
$cable = [bool](Get-CimInstance Win32_SoundDevice | Where-Object Name -match 'VB-Audio')
"loudspeakers: $((Get-CimInstance Win32_SoundDevice).Name -join ', ')"
# How much later than its flash each beep is, in ms: the one in the middle, and the two at the ends.
function Get-Late($Flashes, $Beeps) {
  $all = @(foreach ($f in $Flashes) { $near = $Beeps | Sort-Object { [Math]::Abs($_ - $f) } | Select-Object -First 1; if ($near -and [Math]::Abs($near - $f) -lt 9000000) { ($near - $f) / 10000 } }) | Sort-Object
  if ($all.Count) { [pscustomobject]@{ Count = $all.Count; Middle = [Math]::Round($all[[int][Math]::Floor($all.Count / 2)]); First = [Math]::Round($all[0]); Last = [Math]::Round($all[-1]) } }
}
Check 'the app is installed' ((Install '/data/checks.apk') -eq 0)
# The person has allowed it to read files.
New-Item -ItemType Directory -Force "$Root/data/system/permissions" | Out-Null; 'allfiles=true' | Out-File "$Root/data/system/permissions/$app" -Encoding ascii
foreach ($texture in $false, $true) {
  $name = if ($texture) { 'in a view' } else { 'on a surface' }
  $p = Start-App '--window', "--intent=intent:#Intent;component=$app/.Film;S.film=$([uri]::EscapeDataString('/storage/emulated/0/Movies/sync.mp4'));B.texture=$("$texture".ToLower());end", $app
  $w = Wait-Window 'AndroidEngineWindow' 60; [void](Set-Front $w); $r = [W]::Client($w); $x = [int](($r.L + $r.R) / 2); $y = [int](($r.T + $r.B) / 2)
  $here = [Senses]::new(); $here.Look($x, $y); $here.Listen([NullString]::Value)
  $there = [Senses]::new(); if ($cable) { $there.Listen('CABLE Output') }
  Start-Sleep 28
  $seen = Get-Picture $w; Save $seen $(if ($texture) { 'view' } else { 'surface' })
  $here.Stop(); $there.Stop(); Close-All
  "$name, at $x,${y}: $($here.Looks) looks, $($here.Flashes.Count) flashes; $($here.Name): $($here.Heard) frames, $($here.Beeps.Count) beeps; $($there.Name): $($there.Heard) frames, $($there.Beeps.Count) beeps $($here.Error)$($there.Error)"
  foreach ($end in @{ Name = 'what Windows plays'; Late = Get-Late $here.Flashes $here.Beeps }, @{ Name = 'what comes out of the cable'; Late = Get-Late $here.Flashes $there.Beeps }) {
    if ($end.Name -match 'cable' -and -not $cable) { continue }
    $l = $end.Late
    Check "a film ${name}: $($end.Name) comes with the picture" ($l -and $l.Count -ge 8 -and $l.Middle -ge -45 -and $l.Middle -le 125) $(if ($l) { "$($l.Middle) ms after it, from $($l.First) to $($l.Last), $($l.Count) times" } else { 'nothing was seen or heard' })
  }
  if ($here.Flashes.Count -lt 8 -or $here.Beeps.Count -lt 8) { ($log.Result -split "`n" | Where-Object { $_ -notmatch 'the window goes|: close|stack\+|^\[engine|not supported yet|^\s*$' } | Select-Object -First 90) -join "`n" }
}
exit [int]($failed -ne 0)
