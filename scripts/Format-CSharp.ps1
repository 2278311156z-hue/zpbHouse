[CmdletBinding()]
param([switch]$Fix, [switch]$IfAvailable)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$dotnet = Join-Path $root '.tools\dotnet\dotnet.exe'
if (!(Test-Path -LiteralPath $dotnet)) {
    $system = Get-Command dotnet.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    $dotnet = $system.Source
}
if (!$dotnet -or !(& $dotnet --list-sdks | Where-Object { $_ -match '^(?:[89]|[1-9]\d+)\.' })) {
    if ($IfAvailable) {
        Write-Warning 'C# formatting check skipped. Install .NET SDK 8+ to enable it.'
        return
    }
    throw 'Install .NET SDK 8+ or extract it to .tools\dotnet.'
}

$options = @('--folder', '--include')
Push-Location $root
try {
    foreach ($folder in @('desktop', 'installer')) {
        # 仅检查源码和测试，避免改写缓存基线和打包目录。
        $files = Get-ChildItem -Path "$folder\*.cs", "$folder\tests\*.cs" -File
        $arguments = $options + $files.FullName
        if (!$Fix) { $arguments += '--verify-no-changes' }
        & $dotnet format whitespace $folder @arguments
        if ($LASTEXITCODE) { throw "C# format check failed in $folder. Run .\scripts\Format-CSharp.ps1 -Fix." }
    }
} finally {
    Pop-Location
}
