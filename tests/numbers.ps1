# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The table of the numbers of apps, looked at from outside: apart.ps1 and box.ps1 use it before and after an app has tried to change it.

function Set-Numbers([string]$Root) {
  # What is in the table, with one of an app that was here before.
  $table = "$Root/data/system/users.txt"
  New-Item -ItemType Directory -Force "$Root/data/system" | Out-Null
  $text = if (Test-Path $table) { [IO.File]::ReadAllText($table) } else { '' }
  if ($text -cnotmatch '(?m)^org\.example\.other ') { $text += "org.example.other 15000`n"; [IO.File]::WriteAllText($table, $text) }
  $text.TrimEnd("`n") -split "`n"
}

function Test-Numbers([string]$Root, [string[]]$Before, [string]$App) {
  $lines = [IO.File]::ReadAllText("$Root/data/system/users.txt").TrimEnd("`n") -split "`n"
  $lost = @($Before | Where-Object { $lines -cnotcontains $_ })
  "$(if ($lost.Count) { 'FAIL' } else { 'PASS' })  every number that an app had is still its own  $($lost -join ', ')"
  $strange = @($lines | Where-Object { $Before -cnotcontains $_ } | Where-Object {
    $name, $number = $_ -split ' ', 2
    $number -notmatch '^1\d{4}$' -or ($name -cne $App -and -not (Test-Path "$Root/data/app/$name") -and -not (Test-Path "$Root/system/app/$name"))
  })
  "$(if ($strange.Count) { 'FAIL' } else { 'PASS' })  new ones are only of apps that are here  $($strange -join ', ')"
  $twice = @($lines | Group-Object { ($_ -split ' ')[1] } | Where-Object Count -gt 1)
  "$(if ($twice.Count) { 'FAIL' } else { 'PASS' })  no two apps have one number  $($twice.Name -join ', ')"
}
