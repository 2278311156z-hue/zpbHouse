[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$desktop = Split-Path -Parent $PSScriptRoot
$binary = Join-Path ([IO.Path]::GetTempPath()) ("Qiju-Protocol-" + [Guid]::NewGuid().ToString("N") + ".exe")
try {
    & $compiler /nologo /target:exe /platform:x64 /warnaserror+ /codepage:65001 "/out:$binary" "$desktop\Discovery.cs" "$PSScriptRoot\DiscoveryProtocol.cs"
    if ($LASTEXITCODE -ne 0) { throw 'Failed to compile discovery tests.' }
    & $binary
    if ($LASTEXITCODE -ne 0) { throw 'Discovery protocol test failure.' }
} finally {
    if (Test-Path -LiteralPath $binary -PathType Leaf) { Remove-Item -LiteralPath $binary }
}
