# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Android programs on the internet through Windows: its names, its hosts file
# and its root certificates.  The last two are how internet filters work, so a
# small "filter" is made here.  Changes this computer: only for a test machine.
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$ErrorActionPreference = 'Stop'
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim()
$failed = 0
function Get-Pages([string[]]$Pages) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    '-Ximage:/none', '-cp', '/data/check.jar', 'Network') + $Pages | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_STUCK'] = '30'  # where its threads are, if it takes so long
  $p = [Diagnostics.Process]::Start($info)
  $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
  $ended = $p.WaitForExit(40000 + 15000 * $Pages.Count)
  if (-not $ended) { $p.Kill($true) }
  $lines = $out.Result -split "`r?`n"
  $lines | Out-Host
  if (-not $ended -or $p.ExitCode -ne 0) {
    $script:failed++
    "FAIL: ended $ended, exit code $($p.ExitCode)" | Out-Host
    $text = $err.Result; $text.Substring(0, [Math]::Min(9000, $text.Length)) | Out-Host
  }
  @($lines | Where-Object { $_ -match '^PAGE .* 200 true$' }).Count
}
$key = @{ CertStoreLocation = 'Cert:\LocalMachine\My'; NotAfter = (Get-Date).AddDays(2) }
$ca = New-SelfSignedCertificate @key -Subject 'CN=Test filter' -KeyUsage CertSign, CRLSign -Type Custom `
  -TextExtension '2.5.29.19={critical}{text}ca=1'
$site = New-SelfSignedCertificate @key -Subject 'CN=filter.test' -DnsName filter.test -Signer $ca
Add-Content "$env:SystemRoot\System32\drivers\etc\hosts" "`n127.0.0.1 filter.test"
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0); $listener.Start()
$port = $listener.LocalEndpoint.Port
$server = Start-ThreadJob -ArgumentList $listener, $site {
  param($listener, $site)
  while ($true) {
    $client = $listener.AcceptTcpClient()
    try {
      $s = [Net.Security.SslStream]::new($client.GetStream())
      $s.AuthenticateAsServer($site)
      $n = $s.Read([byte[]]::new(8000), 0, 8000)
      $s.Write([Text.Encoding]::ASCII.GetBytes("HTTP/1.1 200 OK`r`nContent-Length: 5`r`nConnection: close`r`n`r`nhello"))
      $s.Dispose()
    } catch { "server: $_" }
    $client.Dispose()
  }
}
'--- a filter that Windows does not trust'
if ((Get-Pages "https://filter.test:$port/") -ne 0) { $failed++; 'FAIL: the page was trusted' } else { 'PASS' }
$file = New-TemporaryFile
Export-Certificate $ca -FilePath $file | Out-Null
Import-Certificate $file -CertStoreLocation Cert:\LocalMachine\Root | Out-Null
'--- the same filter, after Windows trusts it, and the internet'
$pages = "https://filter.test:$port/", 'https://f-droid.org/robots.txt', 'https://github.com/robots.txt', 'http://example.com/'
if ((Get-Pages $pages) -ne 4) { $failed++; 'FAIL' } else { 'PASS' }
$ca, $site | ForEach-Object { Remove-Item "Cert:\LocalMachine\Root\$($_.Thumbprint)" -ErrorAction Ignore }
'--- and when Windows no longer does'
if ((Get-Pages "https://filter.test:$port/") -ne 0) { $failed++; 'FAIL: the page was trusted' } else { 'PASS' }
'--- the end'
# PowerShell waits for its other threads before it ends, and this one waits for a next visitor.
$listener.Stop(); Remove-Job $server -Force
exit $failed
