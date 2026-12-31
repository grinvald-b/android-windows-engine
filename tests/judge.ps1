# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# How an opening of an app went, for more.ps1 and table.ps1.  (It needs pictures.ps1.)
# Whether a picture is there as a whole: it is not if the app ended while it was written.  Every PNG ends with IEND.
# (And one that has its end but cannot be read is as bad: it counts as broken, and the log says which one it is.)
function Test-Picture([string]$File) {
  if (-not (Test-Path $File)) { return $false }
  $place = (Resolve-Path $File).ProviderPath
  $bytes = [IO.File]::ReadAllBytes($place)
  if ($bytes.Count -le 20 -or [Text.Encoding]::ASCII.GetString($bytes, $bytes.Count - 8, 4) -cne 'IEND') { return $false }
  $wrong = [Pictures]::Broken($place)
  if ($wrong) { Write-Host "a picture that cannot be read: $File, $($bytes.Count) bytes, $wrong" }
  -not $wrong
}
# What pictures and touches say about an app that did not stop by itself: nothing, or what is wrong.
function Get-Doubt([string[]]$Pictures, [string]$Said) {
  $there = @($Pictures | Where-Object { Test-Picture $_ })
  if ($there.Count -and -not @($there | Where-Object { -not [Pictures]::Empty($_) }).Count) { return 'EMPTY' }
  # (By the time that it had, not by the touches: how many those are depends on the pace of Explore.java.)
  if ($Said -match '(?m)^explored: \d+ touches, \d+ things, (\d+) screens in (\d+) seconds' -and [int]$Matches[2] -ge 15 -and [int]$Matches[1] -le 2) { return 'STILL' }
}
# What a program said, once it ended.  PowerShell gives nothing when the reading failed (a text can be too long for
# it), as if the program had been silent: then this says it, and no app passes with it.
function Get-Text($Reading) {
  while (-not $Reading.IsCompleted) { Start-Sleep -Milliseconds 20 }
  if ($Reading.IsCompletedSuccessfully) { return $Reading.Result }
  "FAIL what it said could not be read: $(if ($Reading.Exception) { $Reading.Exception.InnerException.Message } else { $Reading.Status })"
}
$reads = "${function:Get-Text}"  # (a ForEach-Object -Parallel takes texts, not functions)
# Whether a file has what it should.  (PowerShell reads an empty file as nothing at all, and nothing is neither
# like a pattern nor unlike it.)
function Test-Text([string]$Text, [string]$Pattern) { $Text -match $Pattern }
# Whether what is known of an app explains what happened: its log says so, and it ended as it then does ($Ends: with
# which codes).  An app that also crashed, or a step that also failed, is something else.
function Test-Known($Run, [string]$Known, [string]$Ends) {
  [bool]$Known -and $Run.Log -match $Known -and "$($Run.Code)" -match "^($Ends)$" -and "$($Run.Said)`n$($Run.Log)" -notmatch '(?m)^FAIL '
}
# How one opening of an app went, the first as the second: all that has to be true is here.
#   $Files: pictures that must be there; $Touched: those that were taken while it was touched
function Get-Verdict($Run, [string[]]$Files, [string[]]$Touched, [bool]$Explores, [string]$Known, [string]$Ends = '0') {
  $missing = @($Files | Where-Object { -not (Test-Picture $_) }).Count
  $broken = @(@($Files) + @($Touched) | Where-Object { $_ -and (Test-Path $_) -and -not (Test-Picture $_) }).Count
  # Games end their own process when "back" leaves their last screen, as System.exit does in others.  That is
  # an end like others only if they were used until then: before each "back" it is told what was done (Explore.java).
  $acts = @($Run.Log -split "`n" | Where-Object { $_ -match 'engine: \S+ explore: ' }); $backs = @($acts -match 'explore: back').Count
  $told = @($Run.Said -split "`n" | Where-Object { $_ -match '^explored so far: [1-9]\d* touches, [1-9]\d* things, .*; back\s*$' }).Count
  # Others close their last screen then, and the process ends by itself with 0.
  $leaves = ($Run.Code -eq 137 -and $Run.Log -match 'the app ended itself') -or
    ($Run.Code -eq 0 -and $Run.Said -notmatch '(?m)^explored: ' -and $Run.Log -match '(?s)explore: back\s*\n(?!.*explore: ).*engine: \S+ finish ')
  $left = $leaves -and $acts[-1] -match 'explore: back' -and $told -eq $backs
  $doubt = Get-Doubt @(@($Files) + @($Touched) | Where-Object { $_ }) $Run.Said
  $ok = ($Run.Code -eq 0 -or $left) -and -not $missing -and "$($Run.Said)`n$($Run.Log)" -notmatch '(?m)^FAIL ' -and $Run.Log -notmatch 'shows nothing to touch' -and
    (-not $Explores -or $left -or $Run.Said -match '(?m)^explored: ') -and $doubt -ne 'EMPTY'
  $wrong = @(if ($doubt -eq 'EMPTY') { 'ITS PICTURES ARE EMPTY' } elseif ($ok -and $doubt -eq 'STILL') { 'BUT IT HARDLY CHANGES: LOOK AT IT' }
    if ($broken) { "$broken PICTURES ARE NOT WHOLE" })
  [pscustomobject]@{ Ok = $ok; Missing = $missing; Left = $left; Wrong = $wrong; Known = -not $ok -and (Test-Known $Run $Known $Ends); Pattern = $Known
    Error = $Run.Said -match '(?m)^shows an error: ' }
}
# The kind of processor that an app has to run with here ('' if it has no code for one), as Processor.java decides,
# from the files that are installed.
function Get-Kind([string]$Root, [string]$Name) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $place = "$Root/data/app/$Name"
  if (-not (Test-Path "$place/current")) { return '' }
  $kinds = foreach ($apk in Get-ChildItem "$place/$((Get-Content "$place/current" -Raw).Trim())" -Filter *.apk) {
    $zip = [IO.Compression.ZipFile]::OpenRead($apk.FullName)
    $zip.Entries | ForEach-Object { if ($_.FullName -match '^lib/([^/]+)/[^/]+\.so$') { $Matches[1] } }
    $zip.Dispose()
  }
  if ('arm64-v8a' -in $kinds -and ('x86_64' -notin $kinds -or (Test-Path "$Root/data/system/arm64_first"))) { 'arm64-v8a' }
  elseif ('x86_64' -in $kinds) { 'x86_64' } else { '' }
}
# Native libraries that an installation did not leave as they are in the APK (Packages.unpackLibraries): each by its
# name, and what is wrong with it.
function Get-Unlike([string]$Root, [string]$Name) {
  $kind = Get-Kind $Root $Name
  if (-not $kind) { return }
  $version = "$Root/data/app/$Name/$((Get-Content "$Root/data/app/$Name/current" -Raw).Trim())"
  $folder = "$version/lib/$(if ($kind -eq 'arm64-v8a') { 'arm64' } else { 'x86_64' })"
  foreach ($apk in Get-ChildItem $version -Filter *.apk) {
    $zip = [IO.Compression.ZipFile]::OpenRead($apk.FullName)
    try {
      foreach ($entry in $zip.Entries) {
        # (Those of this kind of processor that are not packed are used from inside the APK.)
        if ($entry.FullName -notmatch "^lib/$kind/[^/]+\.so$" -or ($kind -ne 'arm64-v8a' -and $entry.CompressedLength -eq $entry.Length)) { continue }
        $file = Get-Item "$folder/$($entry.Name)" -ErrorAction Ignore
        if (-not $file) { "$($entry.Name) is not there"; continue }
        if ($file.Length -ne $entry.Length) { "$($entry.Name) has $($file.Length) bytes, not $($entry.Length)"; continue }
        $stream = $entry.Open()
        try { $hash = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
        if ((Get-FileHash $file.FullName).Hash -ne $hash) { "$($entry.Name) has other bytes" }
      }
    } finally { $zip.Dispose() }
  }
}
# The kinds of the app's own libraries that Android says it loaded.
function Get-Loaded([string]$Name, [string]$Log) {
  $own = [regex]::Escape($Name)
  @([regex]::Matches($Log, "(?m)nativeloader: Load (/data/app(?:-lib)?/$own/\S+\.so) using .*: ok\s*$") | ForEach-Object {
    if ($_.Groups[1].Value -match '/(arm64|arm64-v8a)/[^/]+$') { 'arm64-v8a' } else { 'x86_64' }
  } | Select-Object -Unique)
}

# Restart and voluntary close are review cases only when the process ended cleanly.
function Test-TableCleanExit($Run) {
  if ($Run.Crash -or $Run.Code -eq 'too long') { return $false }
  if ($Run.Code -ne 0 -and -not ($Run.Code -eq 137 -and $Run.Log -match '\] the app ended itself')) { return $false }
  if ($Run.Said -match '(?m)^FAIL ') { return $false }
  $Run.Log -notmatch '(?m)^(FAIL |engine: the app stopped, thread |E/AndroidRuntime: FATAL EXCEPTION)'
}

# A restart on the second launch cannot explain a failure on the first.
function Test-TableRestart($Run, $App) {
  if (-not (Test-TableCleanExit $Run)) { return $false }
  $Run.Log -match "(?m)^engine: \d+ open again $([regex]::Escape($App)) "
}
function Update-TableRestart($Row, $Result, [bool]$Shown, [scriptblock]$SecondVisible) {
  $first = -not $Row.used -and $Shown -and (Test-TableRestart $Result.One $Result.App)
  $second = -not $Row.again -and (Test-TableRestart $Result.Two $Result.App) -and (& $SecondVisible)
  if ($second) { $Row.again = $true }
  if ($first) { $Row.used = $Row.again }
  return ($first -or $second)
}
