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
function Get-Pages([string[]]$Pages) {
  $lines = & $Exe $Root /apex/com.android.art/bin/dalvikvm64 "-Xbootclasspath:$boot" "-Xbootclasspath-locations:$boot" `
    -Xusejit:false -Ximage:/none -cp /data/check.jar Network @Pages
  $lines | Out-Host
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
$failed = 0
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
exit $failed
