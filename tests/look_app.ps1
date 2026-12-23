# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The code of a method where an app stopped, with the lines of the report:
#   look_app.ps1 <folder with APKs>
# A line number of a method without lines is the place in its code (0x42f for 1071).
# look_app.txt has an app in a line, its class (as in the report, C3.c), its method and the line.
param([string]$Apks)
$dump = Get-ChildItem "$env:ANDROID_HOME/build-tools/*/dexdump.exe" | Sort-Object FullName | Select-Object -Last 1
foreach ($line in Get-Content "$PSScriptRoot/look_app.txt" | Where-Object { $_.Trim() -and $_ -notlike '#*' }) {
  $app, $class, $method, $number = $line -split ' '
  $place = '\|{0:x4}: ' -f [int]$number
  if (-not (Test-Path "$Apks/$app.apk")) { continue }
  "######## look: $line"
  $folder = Join-Path $env:RUNNER_TEMP "look-$app"; $all = "$folder.txt"
  New-Item -ItemType Directory -Force $folder | Out-Null
  tar -C $folder -xf (Resolve-Path "$Apks/$app.apk") 'classes*.dex'
  foreach ($dex in Get-ChildItem "$folder/*.dex") {
    cmd /c "`"$($dump.FullName)`" -d `"$($dex.FullName)`" > `"$all`" 2>nul"
    $in = $false; $here = @(); $out = @()
    foreach ($l in [IO.File]::ReadLines($all)) {
      if ($l -match "^\s+#\d+\s+: \(in L$([regex]::Escape($class.Replace('.', '/')));\)") { $in = $true; $here = @() }
      elseif ($in -and $l -match '^\s+#\d+\s+: \(in L|^\s+source_file_idx|^Class #') {
        if ($here -cmatch "name\s+: '$([regex]::Escape($method))'") {
          $lines = $here -match '^\s+0x[0-9a-f]+ line='
          if ($(if ($lines) { $lines -match "line=$number$" } else { $here -match $place })) { $out += $here } else { "  another $method, $($here.Count) lines" }
        }
        $in = $l -match "\(in L$([regex]::Escape($class.Replace('.', '/')));\)"; $here = @()
      }
      if ($in) { $here += $l }
    }
    if ($out) { "$($dex.Name), $($out.Count) lines"; $out | Select-Object -First 1500 | ForEach-Object { $_ -replace '^([0-9a-f]+:)[ 0-9a-f]*\|', '|' } }
  }
}
