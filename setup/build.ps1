# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Makes Setup.exe:  build.ps1 <folder with exe, overlay and setup> <where to put it>
param([string]$From, [string]$To)
$From = (Resolve-Path $From).Path; $pack = Join-Path $From 'pack'
New-Item -ItemType Directory "$pack/root" | Out-Null
Copy-Item "$From/exe/android-run.exe", "$From/exe/Android.exe", "$From/LICENSE", "$From/NOTICE" $pack
Copy-Item -Recurse "$From/exe/angle" "$pack/angle"
Copy-Item -Recurse "$From/overlay/system", "$From/overlay/vendor" "$pack/root"
Copy-Item "$From/exe/icon/*" "$From/setup"
[IO.Compression.ZipFile]::CreateFromDirectory($pack, "$From/setup/engine.zip", 'SmallestSize', $false)
dotnet build "$From/setup/Setup.csproj" -c Release -o $To --nologo -v q
if ($LASTEXITCODE) { exit 1 }
Get-ChildItem $To, $pack | Format-Table Name, Length
exit 0
