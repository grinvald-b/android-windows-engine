# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Sites that ask who somebody is by a certificate, as those do that take smart cards.  The person chooses one in the window
# of Windows; the app and the browser, both in boxes, say with it who the person is, and never have the key.  Who chooses
# none is nobody.  The certificates are made here, and a real card is not tested.
#   certificates.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
$Exe = Resolve-Path $Exe; $Root = "$(Resolve-Path $Root)"; $app = 'org.example.checks'
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out
$work = New-Item -ItemType Directory -Force "$(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP })/certificates"
. "$PSScriptRoot/sites.ps1"
Add-Type -TypeDefinition @'
using System; using System.Collections.Concurrent; using System.IO; using System.Net; using System.Net.Security; using System.Net.Sockets; using System.Security.Authentication; using System.Security.Cryptography.X509Certificates; using System.Text; using System.Threading;
public class Door {
  public readonly ConcurrentQueue<string> Seen = new(); public volatile SslProtocols Kind = SslProtocols.Tls13;
  public Door(X509Certificate2 own) { var l = new TcpListener(IPAddress.Loopback, 443); l.Start(); new Thread(() => { while (true) { var one = l.AcceptTcpClient(); new Thread(() => Serve(one, own)) { IsBackground = true }.Start(); } }) { IsBackground = true }.Start(); }
  void Serve(TcpClient from, X509Certificate2 own) {
    try { using (from) using (var s = new SslStream(from.GetStream())) {
      s.AuthenticateAsServer(new SslServerAuthenticationOptions { ServerCertificate = own, ClientCertificateRequired = true, EnabledSslProtocols = Kind, CertificateRevocationCheckMode = X509RevocationMode.NoCheck, RemoteCertificateValidationCallback = (a, b, c, d) => true });
      var head = new StringBuilder(); int n; while (!head.ToString().EndsWith("\r\n\r\n") && (n = s.ReadByte()) >= 0) head.Append((char)n);
      if (head.Length == 0) return;
      var who = s.RemoteCertificate == null ? "nobody" : s.RemoteCertificate.Subject.Replace("CN=", "");
      if (head.ToString().StartsWith("GET / ")) Seen.Enqueue(who + " " + s.SslProtocol);
      var text = "<title>hello " + who + "</title>hello " + who;
      s.Write(Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: " + text.Length + "\r\nConnection: close\r\n\r\n" + text)); s.Flush();
    } } catch (Exception e) when (e is IOException or AuthenticationException or SocketException or ObjectDisposedException) { Console.WriteLine("site: " + e.Message); }
  }
}
'@
New-Sites $work 'who.test'
$own = [Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile("$work/site.pem", "$work/key.pem")
$door = [Door]::new([Security.Cryptography.X509Certificates.X509Certificate2]::new($own.Export('Pfx', 'x'), 'x'))
function New-Person([string]$Name, [hashtable]$Kind) {
  New-SelfSignedCertificate -CertStoreLocation Cert:\CurrentUser\My -Subject "CN=$Name" -NotAfter (Get-Date).AddDays(2) -KeyExportPolicy NonExportable -Type Custom -KeyUsage DigitalSignature `
    -TextExtension '2.5.29.37={text}1.3.6.1.5.5.7.3.2' @Kind
}
# The window of Windows, when it comes: it has another class in each Windows, and is not one of ours.
function Wait-Asked([int]$Seconds) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($timer.Elapsed.TotalSeconds -lt $Seconds) {
    $w = [W]::GetForegroundWindow()
    if ([W]::Title($w) -match 'בחירת תעודה|Choose a certificate|Windows Security|Select a Certificate') { Start-Sleep 2; return $w }
    Start-Sleep -Milliseconds 100
  }
  [IntPtr]::Zero
}
# Presses the button of that window that says OK, or none of these: what it has is told then.
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
function Press-Ok([IntPtr]$Window) {
  $a = [Windows.Automation.AutomationElement]; $all = @([Windows.Automation.AutomationElement]::FromHandle($Window).FindAll('Descendants', [Windows.Automation.Condition]::TrueCondition))
  $ok = $all | Where-Object { $_.Current.ControlType -eq [Windows.Automation.ControlType]::Button -and ($_.Current.Name -eq 'OK' -or $_.Current.AutomationId -match '^Ok') } | Select-Object -First 1
  if ($ok -and $ok.Current.IsEnabled) { $ok.GetCurrentPattern([Windows.Automation.InvokePattern]::Pattern).Invoke(); return }
  "FAIL  the window has no OK that can be pressed: $(($all | ForEach-Object { "$($_.Current.ControlType.ProgrammaticName) '$($_.Current.Name)' $($_.Current.AutomationId) $($_.Current.IsEnabled)" }) -join '; ')" | Out-Host; $script:failed++
}
function Test-App([string]$What, [string]$Expect, [byte]$Key, [string]$Kind) {
  $door.Kind = $Kind; $one = ''; while ($door.Seen.TryDequeue([ref]$one)) { }
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose',
    '--window', "--intent=intent:#Intent;component=$app/.ChecksActivity;S.certificate=https%3A%2F%2Fwho.test%2F;end", $app) | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true; $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info); $log = $p.StandardError.ReadToEndAsync(); $lines = @(); $timer = [Diagnostics.Stopwatch]::StartNew()
  if ($Key) {
    $w = Wait-Asked 60; Check "$What`: Windows asks" ($w -ne [IntPtr]::Zero) "$([W]::Title($w))"
    if ($w -ne [IntPtr]::Zero) { (Get-Picture $w).Save("$Out/$($What -replace '\W', '-').png"); if ($Key -eq 0x0D) { Press-Ok $w } else { [W]::Key($Key) } }
  }
  while (-not ($lines -match '^OTHER')) {
    $next = $p.StandardOutput.ReadLineAsync()
    if (-not $next.Wait([Math]::Max(0, 100000 - [int]$timer.ElapsedMilliseconds)) -or $null -eq $next.Result) { break }
    $lines += $next.Result
  }
  Close-All; if (-not $p.HasExited) { $p.Kill($true) }
  $said = @($lines -match '^CERTIFICATE')
  # (The site says it in the title as well.  Another name would not be the same.)
  $body = { param($of) "<title>$(($of -split ', ')[0])</title>$of" }
  $same = { param($of) $said.Count -eq 2 -and $said[0] -ceq "CERTIFICATE $(& $body $of)" -and $said[1] -ceq "CERTIFICATE again $(& $body $of)" }
  Check "$What`: the site knows who it is" ((& $same $Expect) -and -not (& $same 'hello Somebody')) ($said -join ' | ')
  Check "$What`: by the right kind" ("$($door.Seen.ToArray() | Select-Object -Last 1)" -match "$Kind`$") "$($door.Seen.ToArray() -join ', ')"
  Check "$What`: and no other certificate can be had" ($lines -contains 'OTHER false false')
  if ($failed) { $log.Result -split "`n" | Select-String 'ertificate|key error|KeyChain|Exception|\[engine' | Select-Object -Last 40 }
}
try {
  $p = Start-App '--install', '/data/checks.apk'; [void]$p.WaitForExit(120000); Check 'the app is installed' ($p.ExitCode -eq 0)
  foreach ($one in $app, 'engine.browser') { $p = Start-App '--window', $one; [void](Wait-Window 'AndroidEngineWindow' 60); Start-Sleep 2; Close-All }
  Set-Free
  Test-App 'nobody has one' 'hello nobody' 0 'Tls13'
  $rsa = New-Person 'Dana' @{ KeyAlgorithm = 'RSA'; KeyLength = 2048 }
  Test-App 'the person does not want to' 'hello nobody' 0x1B 'Tls13'
  Test-App 'RSA' 'hello Dana, the key stays' 0x0D 'Tls13'
  Test-App 'RSA in an older way' 'hello Dana, the key stays' 0x0D 'Tls12'
  # In the browser, whose page asks.
  $door.Kind = 'Tls13'; $one = ''; while ($door.Seen.TryDequeue([ref]$one)) { }
  $p = Start-App '--window', '--intent=intent://who.test/#Intent;scheme=https;action=android.intent.action.VIEW;end', 'engine.browser'
  $w = Wait-Asked 60; Check 'the browser: Windows asks' ($w -ne [IntPtr]::Zero)
  if ($w -ne [IntPtr]::Zero) { Press-Ok $w }
  $timer = [Diagnostics.Stopwatch]::StartNew(); while (-not ("$($door.Seen.ToArray())" -match 'Dana') -and $timer.Elapsed.TotalSeconds -lt 30) { Start-Sleep -Milliseconds 100 }
  Check 'the browser: the site knows who it is' ("$($door.Seen.ToArray())" -match 'Dana') "$($door.Seen.ToArray() -join ', ')"
  $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value); if ($w -ne [IntPtr]::Zero) { Save (Wait-Quiet $w) 'browser' }
  Close-All; if ($failed) { $log.Result -split "`n" | Select-String 'ertificate|key error|KeyChain|Exception|\[engine|chromium' | Select-Object -Last 40 }
  Remove-Item "Cert:\CurrentUser\My\$($rsa.Thumbprint)"
  $ec = New-Person 'Noa' @{ KeyAlgorithm = 'ECDSA_nistP256'; CurveExport = 'CurveName' }
  Test-App 'EC' 'hello Noa, the key stays' 0x0D 'Tls13'
  Remove-Item "Cert:\CurrentUser\My\$($ec.Thumbprint)"
  Test-App 'after it is gone from Windows' 'hello nobody' 0 'Tls13'
} finally { Close-All; $rsa, $ec | Where-Object { $_ } | ForEach-Object { Remove-Item "Cert:\CurrentUser\My\$($_.Thumbprint)" -ErrorAction Ignore } }
if ($failed) { "$failed failed"; exit 1 }
exit 0
