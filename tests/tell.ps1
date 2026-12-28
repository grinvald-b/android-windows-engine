# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Tells on the page of a run what failed in it, with the last that was said before: GitHub shows a log only to who is
# signed in, and these notes to everybody.  (It takes ten of each kind from a step, of 4096 letters.)
#   tell.ps1 <what the tests said>
param([string]$Said)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
if (-not (Test-Path $Said)) { '::error::the tests said nothing'; exit 0 }
$lines = @(Get-Content $Said -Encoding utf8 | Where-Object { $_.Trim() -and $_ -notmatch '^PNG ' })
function Send-Notes([string]$Kind, [string]$Title, [string[]]$Words, [int]$Most) {
  $note = ''; $sent = 0
  foreach ($line in $Words) {
    $line = $line.Substring(0, [Math]::Min(400, $line.Length)).Replace('%', '%25').Replace("`r", '') + '%0A'
    if ($note.Length + $line.Length -gt 3900) { "::$Kind title=$Title $($sent + 1)::$note"; $note = ''; if (++$sent -ge $Most) { return } }
    $note += $line
  }
  if ($note) { "::$Kind title=$Title $($sent + 1)::$note" }
}
$wrong = @(for ($i = 0; $i -lt $lines.Count; $i++) { if ($lines[$i] -cmatch '^FAIL|^######## .*(FAIL|NOT TESTED|KNOWN|WRONG|LOOK AT IT)|^\w*Exception|^Line \|') { $i } })
Send-Notes 'notice' 'Results' @($lines -cmatch '^######## |^\d+ failed|^CHECKS |^MARK ') 5
if ($wrong.Count) {
  Send-Notes 'error' 'Failed' @($wrong | ForEach-Object { $lines[$_] }) 3
  # What came after the first failures: their logs.
  Send-Notes 'warning' 'Log' @($lines | Select-Object -Skip $wrong[0] -First 700) 9
}
exit 0
