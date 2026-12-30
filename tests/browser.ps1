# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Uses the built-in browser as a person does, on a small site of its own: pages,
# a file that is chosen in the window of Windows, a download, a new tab, an
# address that is typed, and the tabs after a new start.
#   browser.ps1 <android-run.exe> <Android folder> <where to put pictures>
param([string]$Exe, [string]$Root, [string]$Out)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
. "$PSScriptRoot/windows.ps1"
Add-Type -AssemblyName System.Windows.Forms
$Exe = Resolve-Path $Exe; $Root = Resolve-Path $Root
New-Item -ItemType Directory -Force $Out | Out-Null; $Out = Resolve-Path $Out

# The site says what happened in the page: /said?...
$said = [Collections.Concurrent.ConcurrentQueue[string]]::new()
$listener = [Net.HttpListener]::new(); $listener.Prefixes.Add('http://localhost:8123/'); $listener.Start()
$server = Start-ThreadJob {
  $listener = $using:listener; $said = $using:said
  $style = '<meta name=viewport content="width=device-width"><meta charset=utf-8><style>body{margin:0;font:20px sans-serif}.b{height:20vh;display:flex;align-items:center;justify-content:center;color:#fff;text-decoration:none;box-sizing:border-box}</style>'
  $tell = '<script>const say=w=>fetch("/said?"+encodeURIComponent(w));</script>'
  $first = "<!doctype html><html dir=rtl lang=he><title>דף לבדיקה</title>$style$tell" + @'
<label class=b style="background:#2f74e8">בחירת קובץ<input id=f type=file hidden></label>
<a class=b style="background:#0f9d77" href="/a file.txt" download>הורדה</a>
<a class=b style="background:#8e4ec6" href="/two" target=_blank>כרטיסייה חדשה</a>
<div class=b style="background:#e2683c" onclick="document.documentElement.requestFullscreen().then(()=>say('full '+innerHeight),e=>say('no '+e))">מסך מלא</div>
<div class=b style="background:#55607a" onclick="alert('שלום')">הודעה</div>
<script>
say('open '+Math.round(innerWidth*devicePixelRatio)+' '+Math.round(innerHeight*devicePixelRatio)+' '+navigator.userAgent);
f.onchange=async()=>say('file '+f.files[0].name+' '+await f.files[0].text());
localStorage.n=(+localStorage.n||0)+1; say('times '+localStorage.n);
</script>
'@
  $second = "<!doctype html><title>Second page</title>$style$tell<div class=b style='background:#d6457a'>2</div><script>say('two')</script>"
  while ($listener.IsListening) {
    try { $c = $listener.GetContext() } catch { break }
    $path = $c.Request.Url.AbsolutePath; $type = 'text/html; charset=utf-8'
    $text = switch -Regex ($path) {
      '^/$' { $first }
      '^/two$' { $second }
      '^/said$' { $said.Enqueue([Uri]::UnescapeDataString($c.Request.Url.Query.Substring(1))); 'ok' }
      '^/a%20file' { $type = 'application/octet-stream'; $c.Response.AddHeader('Content-Disposition', "attachment; filename*=UTF-8''%D7%A7%D7%95%D7%91%D7%A5%20one.txt"); 'x' * 200000 }
      default { $c.Response.StatusCode = 404; 'no' }
    }
    $bytes = [Text.Encoding]::UTF8.GetBytes($text)
    $c.Response.ContentType = $type; $c.Response.ContentLength64 = $bytes.Length
    try { $c.Response.OutputStream.Write($bytes, 0, $bytes.Length); $c.Response.Close() } catch {}
  }
}
$all = [Collections.Generic.List[string]]::new()
function Wait-Said([string]$Pattern, [int]$Seconds = 15) {
  $watch = [Diagnostics.Stopwatch]::StartNew(); $one = ''
  while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
    while ($said.TryDequeue([ref]$one)) { $all.Add($one); if ($one -match $Pattern) { return $one } }
    Start-Sleep -Milliseconds 50
  }
  ''
}
$image = if (Test-Path "$Root/data/boot/x86_64/boot.art") { '/data/boot/boot.art' } else { '/none' }  # (aot.ps1 -Make)
function Start-App([string[]]$Words) {
  $boot = (Get-Content "$Root/system/etc/boot_class_path.txt" -Raw).Trim() + ':/system/framework/engine.jar'
  $info = [Diagnostics.ProcessStartInfo]::new($Exe)
  @($Root, '/apex/com.android.art/bin/dalvikvm64', "-Xbootclasspath:$boot", "-Xbootclasspath-locations:$boot",
    '-Xusejit:false', '-XX:NativeBridge=libengine_bridge.so', '-Xforce-nb-testing', "-Ximage:$image", '-Xmx512m', '-XX:HeapGrowthLimit=256m', '-XX:LargeObjectSpace=map', 'engine.Main', '--verbose', '--window') + $Words | ForEach-Object { $info.ArgumentList.Add($_) }
  $info.RedirectStandardError = $true; $info.StandardErrorEncoding = [Text.UTF8Encoding]::new($false)
  $info.Environment['ANDROID_RUN_LOG'] = '1'
  $p = [Diagnostics.Process]::Start($info)
  $script:errors = $p.StandardError.ReadToEndAsync()
  $p
}
function Get-Boxes { Get-ChildItem "$env:LOCALAPPDATA\Packages\androidEngine.*" -ErrorAction Ignore | ForEach-Object Name }
function Wait-For-Box { foreach ($i in 1..50) { if (Get-Boxes) { return $true }; Start-Sleep -Milliseconds 100 }; $false }
function Send([string]$Keys) { [Windows.Forms.SendKeys]::SendWait($Keys); Start-Sleep -Milliseconds 150 }

$logs = @()
# Windows keeps what runs in a box from the servers of its own computer, which is good: a phone does
# not reach them as localhost either.  But this site is on this computer, so the browser gets leave.
$process = Start-App 'engine.browser'
$w = Wait-Window 'AndroidEngineWindow' 30
Check 'the browser has a box' (Wait-For-Box) "$(Get-Boxes)"
foreach ($one in Get-Boxes) { CheckNetIsolation.exe LoopbackExempt -a "-n=$one" | Out-Null; if ($LASTEXITCODE) { "CheckNetIsolation: $LASTEXITCODE" } }
[void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
if (-not $process.WaitForExit(20000)) { $process.Kill($true) }
$process = Start-App @('--intent=intent://localhost:8123/#Intent;scheme=http;action=android.intent.action.VIEW;end', 'engine.browser')
try {
  $w = Wait-Window 'AndroidEngineWindow' 15
  Check 'the browser opens' ($w -ne [IntPtr]::Zero)
  $open = Wait-Said '^open' 40
  Check 'it shows the page' ($open -ne '') $open
  Check 'the page takes it for Chrome' ($open -match 'Chrome/\d+' -and $open -notmatch '; wv')
  [void](Wait-Said '^times')
  [void][W]::SetForegroundWindow($w)
  $picture = Wait-Quiet $w; Save $picture 'b1'
  Check 'its name is the title' ([W]::Title($w) -match 'דף לבדיקה') ([W]::Title($w))
  $height = [int]($open -split ' ')[2]; $top = $picture.Height - $height; $middle = [int]($picture.Width / 2)
  "the page is $height of $($picture.Height) high"
  function Press([int]$n) { Click $w $middle ($top + [int]($height * (0.2 * $n + 0.1))) }

  $folder = New-Item -ItemType Directory -Force "$(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { $env:TEMP })/תיקייה של קבצים"
  [IO.File]::WriteAllText("$folder/קובץ שלי.txt", 'תוכן מ־Windows')
  Press 0
  $dialog = [IntPtr]::Zero
  foreach ($i in 1..150) { if ($dialog -ne [IntPtr]::Zero) { break }; Start-Sleep -Milliseconds 100; $dialog = [W]::Own('#32770', $process.Id) }
  Check 'the window of Windows for files opens' ($dialog -ne [IntPtr]::Zero)
  if ($dialog -ne [IntPtr]::Zero) {
    Start-Sleep -Milliseconds 1200; [void][W]::SetForegroundWindow($dialog)
    $screen = [Drawing.Bitmap]::new([W]::Work().R, [W]::Work().B)
    [Drawing.Graphics]::FromImage($screen).CopyFromScreen(0, 0, 0, 0, $screen.Size); Save $screen 'b2'
    # (Some signs mean keys to SendKeys, as in RUNNER~1.)
    Send ("$folder\קובץ שלי.txt" -replace '[+^%~(){}\[\]]', '{$&}'); Send '{ENTER}'
    $file = Wait-Said '^file'
    if ([W]::Own('#32770', $process.Id) -ne [IntPtr]::Zero) { Send '{ESC}'; Send '{ESC}' }
    Check 'the page has the file' ($file -eq 'file קובץ שלי.txt תוכן מ־Windows') $file
  }

  [void][W]::SetForegroundWindow($w); Start-Sleep -Milliseconds 300
  $saved = $null
  Press 1
  # The button "save" is on the left, as in every Hebrew phone.
  $picture = Wait-Quiet $w; Save $picture 'b3'
  Click $w 72 ([int]($picture.Height / 2) + 42)
  foreach ($i in 1..20) {
    Start-Sleep -Milliseconds 300
    $saved = Get-ChildItem $Root -Recurse -Filter '*one*.txt' -ErrorAction SilentlyContinue | Where-Object Length -eq 200000 | Select-Object -First 1
    if ($saved) { break }
  }
  Check 'a download is saved' ($null -ne $saved) $saved
  Save (Wait-Quiet $w) 'b4'

  Press 3
  $full = Wait-Said '^(full|no)'
  Start-Sleep -Milliseconds 700; Save (Wait-Quiet $w) 'b5'
  Check 'the whole window for a film' ($full -like 'full*') $full
  Send '{ESC}'; Start-Sleep -Milliseconds 800
  Press 4; Start-Sleep -Milliseconds 700; Save (Wait-Quiet $w) 'b6'; Send '{TAB}{ENTER}'; Start-Sleep -Milliseconds 500

  Press 2
  Check 'a link opens a new tab' ((Wait-Said '^two') -ne '')
  Save (Wait-Quiet $w) 'b7'

  Send '^l'; Send 'localhost:8123/two?typed'; Save (Wait-Quiet $w) 'b8'; Send '{ENTER}'
  Check 'an address that is typed opens' ((Wait-Said '^two') -ne '')
  [void][W]::SetWindowPos($w, [IntPtr]::Zero, 60, 40, 1100, 700, 0x14)
  Save (Wait-Quiet $w) 'b9'
  Send '^t'; Start-Sleep -Milliseconds 500; Save (Wait-Quiet $w) 'b10'
  Check 'it still runs' (-not $process.HasExited)
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
  Check 'closing ends it' ($process.WaitForExit(15000)) "exit code $(if ($process.HasExited) { $process.ExitCode })"
  $logs += $errors.Result

  $process = Start-App @('engine.browser')
  $again = Wait-Said '^(two|open)' 40
  $w = Wait-Window 'AndroidEngineWindow' 5
  Save (Wait-Quiet $w) 'b11'
  Check 'the tabs are there after a new start' ($again -ne '') $again
  [void][W]::PostMessage($w, 0x10, [IntPtr]::Zero, [IntPtr]::Zero); [void]$process.WaitForExit(15000)
} catch {
  $_; $script:failed++
} finally {
  if (-not $process.HasExited) { $process.Kill() }
  $logs += $errors.Result
  $listener.Stop(); $listener.Close(); $server | Stop-Job
}
"the site heard: $($all -join ' | ')"
foreach ($log in $logs) {
  '==== log'
  $lines = @($log -split "`n" | Where-Object { $_.Trim() -and $_ -notmatch '^[VDI][/ ]|hiddenapi|setting boot class path|RippleDrawable|Aconfig|PackageParser: Unknown|FeatureFlagsImplExport|OverlayConfig|ServiceSingleton|registerForNotif' } |
    ForEach-Object { $_.Substring(0, [Math]::Min(260, $_.Length)) })
  ($lines | Select-Object -First 70) -join "`n"
  if ($lines.Count -gt 70) { '...'; ($lines | Select-Object -Skip 70 | Select-Object -Last 70) -join "`n" }
}
Get-ChildItem $Out -Filter 'b*.png' | ForEach-Object { Show $_.BaseName }
if ($script:failed) { "$script:failed failed"; exit 1 }
exit 0
