# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# How the setup asks a server for the newer browser engine: with its own code,
# from a server that is here.  (In Windows PowerShell, which has the .NET of the setup.)
#   fetch.ps1 <Setup.exe>
param([string]$Setup)
$ErrorActionPreference = 'Stop'
$work = [Reflection.Assembly]::LoadFile($Setup).GetType('Engine.Setup.Work')
$fetch = $work.GetMethod('Fetch', [Reflection.BindingFlags]'NonPublic,Static')
$quiet = { param($what, $part) } -as $work.GetNestedType('Progress')
$real = $work.GetField('PagesArchive', [Reflection.BindingFlags]'NonPublic,Static').GetValue($null)
foreach ($way in @{ name = 'busy'; codes = 503, 503, 200 }, @{ name = 'no'; codes = , 403 }, @{ name = 'good'; codes = 503, 503, 302 }) {
  $port = Get-Random -Minimum 20000 -Maximum 40000
  $server = [PowerShell]::Create().AddScript({
    param($port, $codes, $real)
    $listener = New-Object Net.HttpListener; $listener.Prefixes.Add("http://127.0.0.1:$port/"); $listener.Start()
    $asks = 0
    while ($true) {
      $next = $listener.BeginGetContext($null, $null)
      if (-not $next.AsyncWaitHandle.WaitOne(15000)) { break }
      $answer = $listener.EndGetContext($next).Response
      $answer.StatusCode = $codes[[Math]::Min($asks, $codes.Count - 1)]; $asks++
      if ($answer.StatusCode -eq 302) { $answer.RedirectLocation = $real }  # (from where it is for everybody)
      if ($answer.StatusCode -eq 200) {  # an archive with nothing in it
        $zip = New-Object IO.Compression.GZipStream($answer.OutputStream, [IO.Compression.CompressionMode]::Compress)
        $zip.Write((New-Object byte[] 1024), 0, 1024); $zip.Close()
      }
      $answer.Close()
    }
    $listener.Close(); $asks
  }).AddArgument($port).AddArgument($way.codes).AddArgument($real)
  $run = $server.BeginInvoke(); Start-Sleep 2
  $end = 'nothing'
  [string]$to = Join-Path $env:TEMP "fetch-$port"
  try { [void]$fetch.Invoke($null, [object[]]("http://127.0.0.1:$port/", $to, $quiet.PSObject.BaseObject, [Threading.CancellationToken]::None)) }
  catch { $e = $_.Exception; while ($e.InnerException) { $e = $e.InnerException }; $end = $e.GetType().Name }
  "$($way.name): $($server.EndInvoke($run)) asks, $end, $(if (Test-Path $to) { (Get-Item $to).Length } else { 0 }) bytes;"
  Remove-Item $to -ErrorAction Ignore
}
