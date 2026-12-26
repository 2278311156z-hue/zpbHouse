# Run explicitly from the Windows server on its trusted LAN. This sends a discovery request.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$binary = Join-Path $root '.cache\LanDiscovery.exe'
$null = New-Item -ItemType Directory -Path (Split-Path -Parent $binary) -Force
& $compiler /nologo /target:exe /platform:x64 /warnaserror+ /codepage:65001 /reference:System.Web.Extensions.dll "/out:$binary" "$root\Common.cs" "$root\Discovery.cs" "$root\ServerChoice.cs" "$PSScriptRoot\LanDiscovery.cs"
if ($LASTEXITCODE) { throw 'Cannot compile the discovery check.' }
& $binary
if ($LASTEXITCODE) { throw 'LAN discovery check failed.' }
