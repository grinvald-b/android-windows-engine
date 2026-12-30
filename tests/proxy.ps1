# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The proxy that Windows is set to: an app goes through it, in a box and without one, with a server and with a script, for
# what it reads itself and for web pages, and also when the setting changes while it is open.  The proxy is made here, on
# this computer, as those of internet filters are.  It alone knows the names under proxy.test, so a page of them can come
# in no other way.  Changes the settings of this account and puts them back: only for a test machine.
#   proxy.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'org.example.checks'; $failed = 0
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
function Check([string]$What, [bool]$Good, [string]$More) { if (-not $Good) { $script:failed++ }; "$(if ($Good) { 'PASS' } else { 'FAIL' })  $What$(if ($More) { ": $More" })" }
Add-Type -TypeDefinition @'
using System; using System.Collections.Concurrent; using System.IO; using System.Net; using System.Net.Sockets; using System.Runtime.InteropServices; using System.Text; using System.Threading;
public class Way {
  public readonly ConcurrentQueue<string> Asked = new(); public readonly int Port; readonly TcpListener listener;
  public Way() { listener = new TcpListener(IPAddress.Loopback, 0); listener.Start(); Port = ((IPEndPoint)listener.LocalEndpoint).Port; new Thread(Listen) { IsBackground = true }.Start(); }
  void Listen() { try { while (true) { var one = listener.AcceptTcpClient(); new Thread(() => Serve(one)) { IsBackground = true }.Start(); } } catch (SocketException) { } }
  void Serve(TcpClient from) {
    try { using (from) {
      var s = from.GetStream(); var head = new StringBuilder(); int c;
      while (!head.ToString().EndsWith("\r\n\r\n") && (c = s.ReadByte()) >= 0) head.Append((char)c);
      var first = head.ToString().Split("\r\n")[0].Split(' '); if (first.Length < 3) return;
      if (first[1] == "/proxy.pac") {
        Asked.Enqueue("script");
        Say(s, "application/x-ns-proxy-autoconfig", "function FindProxyForURL(url, host) { return dnsDomainIs(host, '.proxy.test') || host == 'f-droid.org' ? 'PROXY 127.0.0.1:" + Port + "' : 'DIRECT'; }"); return;
      }
      Asked.Enqueue(first[0] + " " + first[1]);
      if (first[0] == "CONNECT") {
        var to = first[1].Split(':'); using var on = new TcpClient(to[0], int.Parse(to[1])); var o = on.GetStream();
        s.Write(Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\n\r\n")); var back = new Thread(() => { try { o.CopyTo(s); } catch (IOException) { } from.Close(); }) { IsBackground = true }; back.Start(); s.CopyTo(o); back.Join(5000); return;
      }
      Say(s, "text/html", "<title>through the proxy</title>hello");
    } } catch (Exception e) when (e is IOException or SocketException or ObjectDisposedException) { }
  }
  static void Say(Stream s, string kind, string text) { s.Write(Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: " + kind + "\r\nContent-Length: " + text.Length + "\r\nConnection: close\r\n\r\n" + text)); s.Flush(); }
  // As the settings of Windows do it (INTERNET_PER_CONN_OPTION_LIST): 1 direct, 2 a server, 4 a script, 8 what the network says.
  [StructLayout(LayoutKind.Sequential)] struct Option { public int What; public long Value; }
  [StructLayout(LayoutKind.Sequential)] struct List { public int Size; public IntPtr Connection; public int Count, Error; public IntPtr Options; }
  [DllImport("wininet", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "InternetSetOptionW")] static extern bool Set(IntPtr h, int what, IntPtr value, int size);
  public static void Windows(int kind, string server, string without, string script) {
    var options = new[] { new Option { What = 1, Value = kind }, new Option { What = 2, Value = (long)Marshal.StringToHGlobalUni(server) }, new Option { What = 3, Value = (long)Marshal.StringToHGlobalUni(without) }, new Option { What = 4, Value = (long)Marshal.StringToHGlobalUni(script) } };
    int size = Marshal.SizeOf<Option>(); var all = Marshal.AllocHGlobal(size * 4); for (int i = 0; i < 4; i++) Marshal.StructureToPtr(options[i], all + i * size, false);
    var list = new List { Size = Marshal.SizeOf<List>(), Count = 4, Options = all }; var p = Marshal.AllocHGlobal(list.Size); Marshal.StructureToPtr(list, p, false);
    if (!Set(IntPtr.Zero, 75, p, list.Size)) throw new Exception("the proxy is not set: error " + Marshal.GetLastWin32Error());
    Set(IntPtr.Zero, 39, IntPtr.Zero, 0); Set(IntPtr.Zero, 37, IntPtr.Zero, 0);
  }
}
'@
$way = [Way]::new(); $server = "127.0.0.1:$($way.Port)"
function Get-Asked { $all = @(); $one = ''; while ($way.Asked.TryDequeue([ref]$one)) { $all += $one }; $all }
# What the app says of these pages.  $Change is done when it has read them once.
function Read-Pages([bool]$Box, [string[]]$Pages, [scriptblock]$Change, [string]$More = 'B.web=true;') {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  $intent = "--intent=intent:#Intent;component=$app/.ChecksActivity;S.pages=$([Uri]::EscapeDataString($Pages -join ','));$More$(if ($Change) { 'i.times=2;' })end"
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose') +
    $(if ($Box) { '--window', $intent, $app } else { $intent, '/data/checks.apk', 'wait=100000', 'quit' }) | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true; $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info); $log = $p.StandardError.ReadToEndAsync(); $lines = @(); $ended = $false; $timer = [Diagnostics.Stopwatch]::StartNew()
  while (-not $ended) {
    $next = $p.StandardOutput.ReadLineAsync()
    if (-not $next.Wait([Math]::Max(0, 120000 - [int]$timer.ElapsedMilliseconds)) -or $null -eq $next.Result) { break }
    $lines += $next.Result; $ended = $next.Result -eq 'PAGES end'
    if ($next.Result -eq 'PAGES wait') { $lines += 'ASKED ' + ((Get-Asked) -join ', '); & $Change }
  }
  if (-not $p.HasExited) { $p.Kill($true) }; $p.WaitForExit()
  $lines += 'ASKED ' + ((Get-Asked) -join ', ')
  $lines -match '^(PAGE|WEB|PROXY|CHANGE|ASKED)' | Out-Host
  if (-not $ended) { $script:failed++; 'FAIL  it did not come to the end of the pages' | Out-Host }
  if (-not $ended -or $failed) { ($log.Result -split "`n" | Where-Object { $_ -match 'engine: |proxy|Proxy|FATAL|Exception' } | Select-Object -Last 40) -join "`n" | Out-Host }
  $lines
}
$own = 'http://only.proxy.test/'; $secure = 'https://f-droid.org/robots.txt'; $without = 'http://not.direct.test/'
$through = @('200 True', 'title through the proxy')
function Check-Through([string]$Name, [string[]]$Said) {
  Check "${Name}: what the app reads comes through the proxy" ([bool]($Said -match "^PAGE $own 200 True"))
  Check "${Name}: so does a secure page" ([bool]($Said -match "^PAGE $secure 200 True") -and [bool]($Said -match '^ASKED .*CONNECT f-droid.org:443'))
  Check "${Name}: and a web page" ([bool]($Said -match "^WEB $own title through the proxy"))
  Check "${Name}: what goes without it is not asked there" (-not ($Said -match '^ASKED .*direct.test') -and [bool]($Said -match "^PAGE $without .*UnknownHost"))
}
try {
  [Way]::Windows(1, '', '', '')
  $info = Start-Process $Exe -PassThru -Wait -NoNewWindow -ArgumentList "`"$Root`"", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '/data/checks.apk', 'quit'
  Check 'the app is installed' ($info.ExitCode -eq 0) "exit $($info.ExitCode)"
  '--- no proxy, and then a server while the app is open'
  $said = Read-Pages $true @($own, $secure, $without) { [Way]::Windows(3, $server, '*.direct.test;<local>', '') }
  $at = [array]::IndexOf($said, 'PAGES wait'); $first = $said[0..$at]
  Check 'without a proxy nobody asks it' ([bool]($said[$at + 1] -eq 'ASKED ') -and [bool]($first -match "^PAGE $own .*UnknownHost") -and [bool]($first -match "^PAGE $secure 200 True"))
  Check 'the app hears of the new one' ([bool]($said -match '^CHANGE .*127\.0\.0\.1.*' + $way.Port))
  Check-Through 'changed' $said[($at + 1)..($said.Count - 1)]
  '--- a server, in a box'; Check-Through 'in a box' (Read-Pages $true @($own, $secure, $without))
  '--- a server, without a box'; Check-Through 'without a box' (Read-Pages $false @($own, $secure, $without))
  '--- a script'
  [Way]::Windows(5, '', '', "http://$server/proxy.pac")
  Check-Through 'a script, in a box' (Read-Pages $true @($own, $secure, $without))
  '--- a script that is not there: straight on, as browsers do'
  [Way]::Windows(5, '', '', 'http://127.0.0.1:9/proxy.pac')
  $said = Read-Pages $true @($secure) $null ''
  Check 'a script that is not there' ([bool]($said -match "^PAGE $secure 200 True") -and -not ($said -match 'CONNECT'))
} finally { [Way]::Windows(1, '', '', '') }
if ($failed) { "$failed failed"; exit 1 }
exit 0
