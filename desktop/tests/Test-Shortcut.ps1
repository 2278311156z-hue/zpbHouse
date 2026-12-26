[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$desktop = Split-Path -Parent $PSScriptRoot
$work = Join-Path $desktop ('.cache\shortcut-test-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -Path $work -ItemType Directory
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$binary = Join-Path $work 'ShortcutTest.exe'
& $compiler /nologo /platform:x64 /target:exe /codepage:65001 /warnaserror+ "/out:$binary" "$desktop\Shortcut.cs" "$PSScriptRoot\ShortcutTest.cs"
if ($LASTEXITCODE -ne 0) { throw 'Failed to compile shortcut checks.' }
& $binary
if ($LASTEXITCODE -ne 0) { throw 'Shortcut checks failed.' }
