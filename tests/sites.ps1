# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What the tests share that have sites of their own, all on this computer.  They change its hosts file and its certificates,
# so they are only for a test machine.  $Exe and $Root are the engine and the Android folder; $told is where the sites write.

# Names that lead to this computer, with certificates that Windows trusts: $Work/site.pem and $Work/key.pem.
function New-Sites([string]$Work, [string[]]$Names) {
  $key = @{ CertStoreLocation = 'Cert:\LocalMachine\My'; NotAfter = (Get-Date).AddDays(2); KeyExportPolicy = 'Exportable' }
  $ca = New-SelfSignedCertificate @key -Subject 'CN=Test sites' -KeyUsage CertSign, CRLSign -Type Custom -TextExtension '2.5.29.19={critical}{text}ca=1'
  $site = New-SelfSignedCertificate @key -Subject "CN=$($Names[0])" -DnsName $Names -Signer $ca
  Export-Certificate -Cert $ca -FilePath "$Work/ca.cer" | Out-Null
  Import-Certificate -FilePath "$Work/ca.cer" -CertStoreLocation Cert:\LocalMachine\Root | Out-Null
  $both = [Security.Cryptography.X509Certificates.X509Certificate2]::new($site.Export('Pfx', 'x'), 'x', 'Exportable')
  $secret = [Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($both)
  # (Windows gives such a key only when it is closed with a password.)
  $open = [Security.Cryptography.RSA]::Create()
  $open.ImportEncryptedPkcs8PrivateKey('x', $secret.ExportEncryptedPkcs8PrivateKey('x', [Security.Cryptography.PbeParameters]::new('Aes256Cbc', 'SHA256', 1000)), [ref]0)
  [IO.File]::WriteAllText("$Work/site.pem", $site.ExportCertificatePem()); [IO.File]::WriteAllText("$Work/key.pem", $open.ExportPkcs8PrivateKeyPem())
  Add-Content "$env:SystemRoot\System32\drivers\etc\hosts" ("`n" + (($Names | ForEach-Object { "127.0.0.1 $_" }) -join "`n"))
}
function Wait-Sites {
  $timer = [Diagnostics.Stopwatch]::StartNew(); $up = $false
  while (-not $up -and $timer.Elapsed.TotalSeconds -lt 60) {
    $try = [Net.Sockets.TcpClient]::new()
    try { $try.Connect('127.0.0.1', 443); $up = $true } catch [Net.Sockets.SocketException] { Start-Sleep -Milliseconds 200 } finally { $try.Dispose() }
  }
  Check 'the sites are there' $up "after $([int]$timer.Elapsed.TotalSeconds) s"
}
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }
function Start-App([string[]]$Words) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    "-Ximage:$image", '-Xmx512m', 'engine.Main', '--verbose') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false); $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info); $script:log = $p.StandardError.ReadToEndAsync(); $p
}
# The first line that pages say after so many others.
function Wait-Told([string]$Pattern, [int]$After, [int]$Seconds = 30) {
  $timer = [Diagnostics.Stopwatch]::StartNew()
  while ($timer.Elapsed.TotalSeconds -lt $Seconds) {
    $found = @(Get-Content $told -ErrorAction Ignore | Select-Object -Skip $After) -match $Pattern | Select-Object -First 1
    if ($found) { return $found }
    Start-Sleep -Milliseconds 50
  }
  ''
}
function Get-Told { @(Get-Content $told -ErrorAction Ignore).Count }
function Install([string]$File) { $p = Start-App '--install', $File; [void]$p.WaitForExit(120000); $p.ExitCode }
function Close-All {
  foreach ($i in 1..60) {
    $w = [W]::FindWindow('AndroidEngineWindow', [NullString]::Value)
    if ($w -ne [IntPtr]::Zero) { [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero) }
    elseif (-not (Get-Process android-run -ErrorAction Ignore)) { return }
    Start-Sleep -Milliseconds 500
  }
  Get-Process android-run -ErrorAction Ignore | Stop-Process -Force
}
# Windows keeps a box from the servers of its own computer, and these sites are there.
function Set-Free {
  foreach ($one in Get-ChildItem "$env:LOCALAPPDATA\Packages\androidEngine.*") { CheckNetIsolation.exe LoopbackExempt -a "-n=$($one.Name)" | Out-Null }
}
