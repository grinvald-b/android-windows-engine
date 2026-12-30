# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# An Android app on the internet through Windows: its names, its hosts file
# and its root certificates.  The last two are how internet filters work, so a
# small "filter" is made here.  Changes this computer: only for a test machine.
#   internet.ps1 <android-run.exe> <Android folder>
param([string]$Exe, [string]$Root)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$ErrorActionPreference = 'Stop'
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }  # (aot.ps1 -Make)
$failed = 0
# What an app gets of each page.
function Get-Pages([string[]]$Pages, [string]$App = 'checks') {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose',
    "--intent=intent:#Intent;component=org.example.$App/org.example.checks.ChecksActivity;S.pages=$([Uri]::EscapeDataString($Pages -join ','));end",
    "/data/$App.apk", 'wait=100000', 'quit') | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $p = [Diagnostics.Process]::Start($info)
  $err = $p.StandardError.ReadToEndAsync()
  $until = [DateTime]::Now.AddSeconds(90); $lines = @(); $ended = $false
  while (-not $ended) {
    $next = $p.StandardOutput.ReadLineAsync()
    if (-not $next.Wait([Math]::Max(0, [int]($until - [DateTime]::Now).TotalMilliseconds)) -or $null -eq $next.Result) { break }
    $lines += $next.Result; $ended = $next.Result -eq 'PAGES end'
  }
  if (-not $p.HasExited) { $p.Kill($true) }
  $lines -like 'PAGE*' | Out-Host
  if (-not $ended) {
    $script:failed++
    'FAIL: it did not come to the end of the pages' | Out-Host
    $text = $err.Result; $text.Substring([Math]::Max(0, $text.Length - 9000)) | Out-Host
  }
  @($lines -like 'PAGE *')
}
# Only the certificate may be what stops it: another error would say nothing about trust.
function Test-Refused([string]$Page, [string]$App = 'checks') {
  $said = @(Get-Pages $Page $App)
  if ($said.Count -eq 1 -and $said[0] -match 'SSLHandshakeException.*(CertPathValidatorException|Trust anchor)') { 'PASS' } else { $script:failed++; 'FAIL: it had to be refused for its certificate' }
}
# Apps that are open read the certificates while an app that opens brings the list up to date.  One that was trusted before
# and still is may not be missing for a moment.
Add-Type -TypeDefinition @'
using System.Collections.Generic; using System.IO; using System.Threading;
public class Eye {
  public long Rounds; public readonly SortedSet<string> Missed = new(); volatile bool ends; readonly Thread thread;
  public Eye(string[] files) { thread = new Thread(() => { while (!ends) { foreach (var f in files) if (!File.Exists(f)) Missed.Add(Path.GetFileName(f)); Rounds++; } }) { IsBackground = true }; thread.Start(); }
  public void End() { ends = true; thread.Join(); }
}
'@
$folder = "$Root/apex/com.android.conscrypt/cacerts"
function Watch-Roots([scriptblock]$What) {
  $names = @(Get-Content "$folder/../windows-roots" | Select-Object -Skip 1 | Where-Object { $_ -and $_ -notin $script:leaves })
  $eye = [Eye]::new([string[]]@($names | ForEach-Object { "$folder/$_" }))
  try { & $What } finally { $eye.End() }
  $good = $names.Count -gt 0 -and $eye.Rounds -gt 100 -and $eye.Missed.Count -eq 0
  if (-not $good) { $script:failed++ }
  "$(if ($good) { 'PASS' } else { 'FAIL' })  no certificate was missing meanwhile: $($names.Count) seen $($eye.Rounds) times, missing: $($eye.Missed.Count)"
}
$leaves = @()
$key = @{ CertStoreLocation = 'Cert:\LocalMachine\My'; NotAfter = (Get-Date).AddDays(2) }
$ca = New-SelfSignedCertificate @key -Subject 'CN=Test filter' -KeyUsage CertSign, CRLSign -Type Custom `
  -TextExtension '2.5.29.19={critical}{text}ca=1'
$site = New-SelfSignedCertificate @key -Subject 'CN=filter.test' -DnsName filter.test, pinned.filter.test -Signer $ca
Add-Content "$env:SystemRoot\System32\drivers\etc\hosts" "`n127.0.0.1 filter.test`n127.0.0.1 pinned.filter.test"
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
try {
  '--- a filter that Windows does not trust'
  Test-Refused "https://filter.test:$port/"
  Test-Refused "https://filter.test:$port/" 'checks37'  # (made for Android 17, which wants Certificate Transparency by itself)
  $file = "$(New-TemporaryFile).cer"
  Export-Certificate -Cert $ca -FilePath $file | Out-Null
  Import-Certificate -FilePath $file -CertStoreLocation Cert:\LocalMachine\Root | Out-Null
  '--- the same filter, after Windows trusts it, and the internet'
  $pages = "https://filter.test:$port/", 'https://f-droid.org/robots.txt', 'https://github.com/robots.txt', 'https://example.com/'
  $before = @(Get-Content "$folder/../windows-roots" | Select-Object -Skip 1)
  Watch-Roots { if (@(@(Get-Pages $pages) -match ' 200 True$').Count -ne 4) { $script:failed++; 'FAIL' } else { 'PASS' } }
  '--- also for an app that is made for Android 17'
  if (@(@(Get-Pages "https://filter.test:$port/", 'https://github.com/robots.txt' 'checks37') -match ' 200 True$').Count -ne 2) { $script:failed++; 'FAIL' } else { 'PASS' }
  '--- an app that says which keys a site may have: the site itself, and a filter, which a phone refuses there too'
  if (@(@(Get-Pages 'https://letsencrypt.org/robots.txt') -match ' 200 True$').Count -ne 1) { $script:failed++; 'FAIL  the site itself' } else { 'PASS  the site itself' }
  $said = @(Get-Pages "https://pinned.filter.test:$port/")
  if ($said.Count -eq 1 -and $said[0] -match 'SSLHandshakeException.*Pin verification failed') { 'PASS  another key' } else { $script:failed++; 'FAIL  another key had to be refused for its pin' }
  $leaves = @(Get-Content "$folder/../windows-roots" | Select-Object -Skip 1 | Where-Object { $_ -notin $before })
  $ca, $site | ForEach-Object { Remove-Item "Cert:\LocalMachine\Root\$($_.Thumbprint)" -ErrorAction Ignore }
  '--- and when Windows no longer does'
  Watch-Roots { Test-Refused "https://filter.test:$port/" }
  Test-Refused "https://filter.test:$port/" 'checks37'
  $left = @(Get-Content "$folder/../windows-roots" | Select-Object -Skip 1)
  if ((Compare-Object $before $left) -or ($leaves | Where-Object { Test-Path "$folder/$_" })) { $failed++; 'FAIL  the list is not as it was' } else { "PASS  the list is as it was: $($left.Count) certificates" }
  # An app that was ended in the middle: some files were only planned, and the list says that it is not complete.
  $names = @($left | Where-Object { $_ }); $gone = @($names | Select-Object -Last 5)
  $sums = { param($of) @($of | Where-Object { $_ } | ForEach-Object { (Get-FileHash "$folder/$_").Hash } | Sort-Object) }
  $was = & $sums $names
  $gone | ForEach-Object { Remove-Item "$folder/$_" }
  [IO.File]::WriteAllText("$folder/../windows-roots", "-`n" + ($names -join "`n") + "`n")
  if (@(@(Get-Pages 'https://github.com/robots.txt') -match ' 200 True$').Count -ne 1) { $failed++; 'FAIL  a page after that' }
  $now = @(Get-Content "$folder/../windows-roots")
  $same = $now[0] -ne '-' -and -not (Compare-Object $was (& $sums ($now | Select-Object -Skip 1)))
  if (-not $same) { $failed++ }
  "$(if ($same) { 'PASS' } else { 'FAIL' })  the next app completes what another one began: $($now.Count - 1) certificates"
} finally {
  # PowerShell waits for its other threads before it ends, also after an error, and this one waits for a next visitor.
  $listener.Stop(); Remove-Job $server -Force
}
exit $failed
