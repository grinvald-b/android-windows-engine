# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/judge.ps1"
function Check-Restart($Name, $One, $Two, $Used, $Again, $Visible, $Expected) {
  $row = [ordered]@{ used = $Used; again = $Again }
  $result = @{ App = 'example.test'; One = $One; Two = $Two }
  $review = Update-TableRestart $row $result $true { $Visible }
  $actual = "$($row.used) $($row.again) $review"
  if ($actual -ne $Expected) { throw "$Name got $actual, expected $Expected" }
  "PASS $Name"
}
$start = 'engine: 23 open again example.test activity'
$restart = @{ Crash = $false; Code = 0; Log = $start }
$crash = @{ Crash = $true; Code = 1; Log = $start }
$timeout = @{ Crash = $false; Code = 'too long'; Log = $start }
$plain = @{ Crash = $false; Code = 0; Log = '' }
Check-Restart 'first crash' $crash $restart $false $false $true 'False True True'
Check-Restart 'first timeout' $timeout $restart $false $false $true 'False True True'
Check-Restart 'first unexplained failure' $plain $restart $false $false $true 'False True True'
Check-Restart 'second timeout' $restart $timeout $false $false $true 'False False True'
Check-Restart 'missing picture' $plain $restart $true $false $false 'True False False'
Check-Restart 'first restart' $restart $plain $false $true $true 'True True True'
Check-Restart 'both restart' $restart $restart $false $false $true 'True True True'
Check-Restart 'normal launches' $plain $plain $true $true $true 'True True False'
$native = @{ Crash = $false; Code = -1073741819; Log = $start }
$fatal = @{ Crash = $false; Code = 0; Log = "$start`nE/AndroidRuntime: FATAL EXCEPTION: main" }
$assertion = @{ Crash = $false; Code = 0; Log = $start; Said = 'FAIL expected response' }
$voluntary = @{ Crash = $false; Code = 137; Log = "$start`n[engine 1] the app ended itself" }
Check-Restart 'native exception without dialog' $native $plain $false $true $true 'False True False'
Check-Restart 'fatal after restart request' $plain $fatal $true $false $true 'True False False'
Check-Restart 'explicit failure' $assertion $plain $false $true $true 'False True False'
Check-Restart 'documented self exit' $voluntary $plain $false $true $true 'True True True'
foreach ($bad in $timeout, $native, $fatal, $assertion, @{ Crash = $false; Code = 137; Log = '' }) {
  if (Test-TableCleanExit $bad) { throw 'failure eligible for voluntary close' }
}
'PASS voluntary close exclusions'
