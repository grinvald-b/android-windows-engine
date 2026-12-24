# Opens one app, whose code is compiled, again and again.  Where every thread is when it takes too long is shown.
param([string]$Exe, [string]$Root, [string]$App, [int]$Minutes, [string]$Beside)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
$boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
function Open-Once([string]$Name, [string[]]$Steps) {
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @("$Root", '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot", '-Xusejit:false',
    '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', '-Ximage:/data/boot/boot.art', '-Xmx512m', 'engine.Main', '--verbose', '--window', $Name) + $Steps | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardOutput = $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'; $info.Environment['ANDROID_RUN_STUCK'] = '6'
  $watch = [Diagnostics.Stopwatch]::StartNew(); $process = [Diagnostics.Process]::Start($info)
  $a = $process.StandardOutput.ReadToEndAsync(); $b = $process.StandardError.ReadToEndAsync()
  if (-not $process.WaitForExit(90000)) { $process.Kill($true); $process.WaitForExit() }
  [pscustomobject]@{ Code = $process.ExitCode; Seconds = [Math]::Round($watch.Elapsed.TotalSeconds, 1); Log = $a.Result + $b.Result }
}
# Another app is opened again and again beside it, as in the table.
if ($Beside) {
  Start-Process pwsh -ArgumentList '-NoProfile', '-File', "`"$PSCommandPath`"", "`"$Exe`"", "`"$Root`"", $Beside, $Minutes -RedirectStandardOutput beside.txt | Out-Null
}
$all = [Diagnostics.Stopwatch]::StartNew(); $times = @(); $bad = 0
while ($all.Elapsed.TotalMinutes -lt $Minutes) {
  $r = Open-Once $App @('wait=1200', 'quit'); $times += $r.Seconds
  if ($r.Code -eq 0 -and $r.Seconds -lt 9) { continue }
  $bad++; "######## opening $($times.Count): exit $($r.Code) after $($r.Seconds) s"
  if ($bad -le 3) { $r.Log -split "`n" | ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) } | Select-Object -First 1500 }
}
$sorted = $times | Sort-Object
"$($times.Count) openings, $bad bad; half of them within $($sorted[[int]($sorted.Count / 2)]) s, the slowest $($sorted[-1]) s"
exit [Math]::Min($bad, 100)
