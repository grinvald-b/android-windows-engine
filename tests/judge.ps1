# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# How an opening of an app went, for more.ps1 and table.ps1.  (It needs pictures.ps1.)
# What pictures and touches say about an app that did not stop by itself: nothing, or what is wrong.
function Get-Doubt([string[]]$Pictures, [string]$Said) {
  $there = @($Pictures | Where-Object { Test-Path $_ })
  if ($there.Count -and -not @($there | Where-Object { -not [Pictures]::Empty($_) }).Count) { return 'EMPTY' }
  if ($Said -match '(?m)^explored: (\d+) touches, \d+ things, (\d+) screens' -and [int]$Matches[1] -ge 40 -and [int]$Matches[2] -le 2) { return 'STILL' }
}
# How one opening of an app went, the first as the second: all that has to be true is here.
#   $Files: pictures that must be there; $Touched: those that were taken while it was touched
function Get-Verdict($Run, [string[]]$Files, [string[]]$Touched, [bool]$Explores, [string]$Known) {
  $missing = @($Files | Where-Object { -not (Test-Path $_) }).Count
  # Games end their own process when "back" leaves their last screen, as System.exit does in others.  That is
  # an end like others only if they were used until then: before each "back" it is told what was done (Explore.java).
  $acts = @($Run.Log -split "`n" | Where-Object { $_ -match 'engine: \S+ explore: ' }); $backs = @($acts -match 'explore: back').Count
  $told = @($Run.Said -split "`n" | Where-Object { $_ -match '^explored so far: [1-9]\d* touches, [1-9]\d* things, .*; back\s*$' }).Count
  # Others close their last screen then, and the process ends by itself with 0.
  $leaves = ($Run.Code -eq 137 -and $Run.Log -match 'the app ended itself') -or
    ($Run.Code -eq 0 -and $Run.Said -notmatch '(?m)^explored: ' -and $Run.Log -match '(?s)explore: back\s*\n(?!.*explore: ).*engine: \S+ finish ')
  $left = $leaves -and $acts[-1] -match 'explore: back' -and $told -eq $backs
  $doubt = Get-Doubt @(@($Files) + @($Touched) | Where-Object { $_ }) $Run.Said
  $ok = ($Run.Code -eq 0 -or $left) -and -not $missing -and $Run.Said -notmatch '(?m)^FAIL ' -and $Run.Log -notmatch 'shows nothing to touch' -and
    (-not $Explores -or $left -or $Run.Said -match '(?m)^explored: ') -and $doubt -ne 'EMPTY'
  $wrong = @(if ($doubt -eq 'EMPTY') { 'ITS PICTURES ARE EMPTY' } elseif ($ok -and $doubt -eq 'STILL') { 'BUT IT HARDLY CHANGES: LOOK AT IT' })
  [pscustomobject]@{ Ok = $ok; Missing = $missing; Left = $left; Wrong = $wrong; Known = -not $ok -and $Known -and $Run.Log -match $Known; Pattern = $Known
    Error = $Run.Said -match '(?m)^shows an error: ' }
}
