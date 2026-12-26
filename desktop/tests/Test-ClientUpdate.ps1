[CmdletBinding()]
param([string]$UpgradeSample)
$ErrorActionPreference = 'Stop'
$desktop = Split-Path -Parent $PSScriptRoot
$package = Join-Path $desktop 'dist\HouseClient.zip'
$publisher = Join-Path $desktop '..\server\src\main\resources\client-key.txt'
$number = Join-Path $desktop '.cache\client-build.txt'
foreach ($item in $package,$publisher,$number) {
    if (!(Test-Path -LiteralPath $item -PathType Leaf)) { throw 'Run desktop\Build.ps1 before testing client updates.' }
}
$work = Join-Path $desktop ('.cache\update-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -Path $work -ItemType Directory
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$binary = Join-Path $work 'ClientUpdateTest.exe'
$build = @('/nologo','/platform:x64','/target:exe','/codepage:65001','/warnaserror+','/main:Qiju.ClientUpdateTest',
    '/reference:System.IO.Compression.dll',"/resource:$publisher,Qiju.Publisher","/resource:$number,Qiju.Build",
    "/out:$binary","$desktop\ClientUpdate.cs","$PSScriptRoot\ClientUpdateTest.cs")
& $compiler @build
if ($LASTEXITCODE -ne 0) { throw 'Failed to compile the client update checks.' }
if ($UpgradeSample) { & $binary $package (Resolve-Path -LiteralPath $UpgradeSample).Path }
else { & $binary $package }
if ($LASTEXITCODE -ne 0) { throw 'Client update checks failed.' }
