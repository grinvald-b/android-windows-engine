param([string]$Bin, [string]$Inputs)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$exe = (Resolve-Path "$Bin/dexdump.exe").Path
$in = (Resolve-Path $Inputs).Path
$script:failed = 0

function Test-Case([string]$Name, [scriptblock]$Body) {
    try { & $Body; Write-Host "PASS  $Name" }
    catch { $script:failed++; Write-Host "FAIL  $Name`n      $_"; Write-Host "::error::$Name" }
}
function Get-Dump([string]$Program, [string]$File) {
    $text = & $Program -d $File 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE -ne 0) { throw "exit code $LASTEXITCODE`n$($text -join "`n")" }
    # Skip the header lines, which hold the file's own path.
    $text | Where-Object { $_ -notmatch '^(Processing|Opened) ' }
}
$expected = Get-Content "$in/expected.txt" -Encoding utf8 |
    Where-Object { $_ -notmatch '^(Processing|Opened) ' }
function Assert-Same($Actual) {
    if (-not $Actual) { throw 'no output' }
    $diff = Compare-Object @($expected) @($Actual) -SyncWindow 50
    if ($diff) { throw "differs from Google's dexdump:`n$($diff | Select-Object -First 20 | Out-String)" }
}

$work = Join-Path ([IO.Path]::GetTempPath()) "engine-test-$PID"
$hebrew = Join-Path $work 'תיקייה בעברית'
$long = Join-Path $work ((1..6 | ForEach-Object { 'a' * 50 }) -join '\')
[void](New-Item -ItemType Directory -Force $hebrew, $long)

Test-Case 'reference output is not empty' { if (@($expected).Count -lt 20) { throw 'too short' } }
Test-Case 'dex, same output as Google dexdump' { Assert-Same (Get-Dump $exe "$in/hello.dex") }
Test-Case 'apk, same output as Google dexdump' { Assert-Same (Get-Dump $exe "$in/hello.apk") }
Test-Case 'apk with an uncompressed dex, same output as Google dexdump' {
    Assert-Same (Get-Dump $exe "$in/stored.apk")
}
Test-Case 'memory mapping' {
    $out = & "$in/mem_map_test.exe" "$hebrew\זיכרון.tmp" 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE -ne 0) { throw "exit code $LASTEXITCODE`n$($out -join "`n")" }
}
Test-Case 'dex in a folder with a Hebrew name' {
    Copy-Item "$in/hello.dex" "$hebrew/שלום.dex"
    Assert-Same (Get-Dump $exe "$hebrew\שלום.dex")
}
Test-Case 'apk in a folder with a Hebrew name' {
    Copy-Item "$in/hello.apk" "$hebrew/שלום.apk"
    Assert-Same (Get-Dump $exe "$hebrew\שלום.apk")
}
Test-Case 'the program itself in a folder with a Hebrew name' {
    Copy-Item $exe "$hebrew/dexdump.exe"
    Assert-Same (Get-Dump "$hebrew\dexdump.exe" "$in/hello.dex")
}
Test-Case 'path longer than 260 characters' {
    Copy-Item "$in/hello.dex" "$long/hello.dex"
    Assert-Same (Get-Dump $exe "$long\hello.dex")
}
Test-Case 'unusual file names' {
    foreach ($name in 'שָׁלוֹם עוֹלָם', "רש`u{200F}י", 'א & ב (1) %TEMP% ^!', "it's", 'אמוג׳י 🎉', '日本語', ' רווח בהתחלה') {
        Copy-Item -LiteralPath "$in/hello.apk" "$hebrew\$name.apk"
        try { Assert-Same (Get-Dump $exe "$hebrew\$name.apk") } catch { throw "${name}: $_" }
    }
}
Test-Case 'real program, every line the same as Google dexdump' {
    Push-Location $in
    try {
        cmd /c "`"$exe`" -d real.apk > `"$work\real.txt`" 2> `"$work\real.err`""
        if ($LASTEXITCODE -ne 0) { throw "exit code $LASTEXITCODE`n$(Get-Content "$work\real.err" -Raw)" }
    } finally { Pop-Location }
    $gzip = [IO.Compression.GZipStream]::new([IO.File]::OpenRead("$in/real.txt.gz"), [IO.Compression.CompressionMode]::Decompress)
    $want = [IO.StreamReader]::new($gzip); $got = [IO.StreamReader]::new("$work\real.txt")
    try {
        $line = 0
        do {
            $line++; $a = $want.ReadLine(); $b = $got.ReadLine()
            if ($a -cne $b) { throw "line $line`n  want: $a`n  got:  $b" }
        } while ($null -ne $a)
        if ($line -lt 10000) { throw "only $line lines" }
        Write-Host "      $line lines"
    } finally { $want.Dispose(); $got.Dispose() }
}
Test-Case 'apk with a 200 MB file inside' {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::Open("$work\big.apk", 'Create')
    try {
        $stream = $zip.CreateEntry('assets/big.bin', 'NoCompression').Open()
        $block = [byte[]]::new(1MB); [Random]::new(1).NextBytes($block)
        1..200 | ForEach-Object { $stream.Write($block, 0, $block.Length) }
        $stream.Dispose()
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$in/hello.dex", 'classes.dex')
    } finally { $zip.Dispose() }
    Assert-Same (Get-Dump $exe "$work\big.apk")
}
Test-Case 'damaged files never crash or hang it' {
    $files = @(Get-ChildItem "$in/broken" -File)
    if ($files.Count -lt 600) { throw "only $($files.Count) files" }
    $bad = $files | ForEach-Object -ThrottleLimit 4 -Parallel {
        $info = [Diagnostics.ProcessStartInfo]::new($using:exe)
        $info.ArgumentList.Add('-d'); $info.ArgumentList.Add($_.FullName)
        $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
        $process = [Diagnostics.Process]::Start($info)
        $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(20000)) { $process.Kill(); "$($_.Name): hangs" }
        elseif ($process.ExitCode -notin 0, 1) {
            '{0}: 0x{1:X8} {2}' -f $_.Name, $process.ExitCode, ($err.Result -split "`n" | Select-Object -Last 3 | Out-String).Trim()
        }
    }
    if ($bad) { throw "$(@($bad).Count) of $($files.Count):`n$(@($bad) | Select-Object -First 15 | Out-String)" }
    Write-Host "      $($files.Count) files"
}
Test-Case 'truncated dex is refused without a crash' {
    & $exe -d "$in/truncated.dex" *> $null
    if ($LASTEXITCODE -eq 0) { throw 'was accepted' }
    if ($LASTEXITCODE -lt 0 -or $LASTEXITCODE -gt 255) { throw ('crashed: 0x{0:X8}' -f $LASTEXITCODE) }
}
Test-Case 'missing file is refused without a crash' {
    & $exe -d "$work\none.dex" *> $null
    if ($LASTEXITCODE -eq 0) { throw 'was accepted' }
    if ($LASTEXITCODE -lt 0 -or $LASTEXITCODE -gt 255) { throw ('crashed: 0x{0:X8}' -f $LASTEXITCODE) }
}
Remove-Item -Recurse -Force "\\?\$work" -ErrorAction SilentlyContinue
if ($failed) { Write-Host "$failed failed"; exit 1 }
Write-Host 'all passed'
exit 0
