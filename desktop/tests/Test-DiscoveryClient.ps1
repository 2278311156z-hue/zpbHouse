[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root ('.cache\discovery-test-' + [Guid]::NewGuid().ToString('N'))
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$null = New-Item -ItemType Directory -Path $work
$core = 'Microsoft.Web.WebView2.Core.dll'
$forms = 'Microsoft.Web.WebView2.WinForms.dll'
Copy-Item -LiteralPath "$root\dist\HouseClient\$core","$root\dist\HouseClient\$forms" -Destination $work
$build = @('/nologo','/platform:x64','/target:winexe','/codepage:65001','/warnaserror+','/main:Qiju.DiscoveryClient',
    '/reference:System.Web.Extensions.dll',"/reference:$work\$core","/reference:$work\$forms",
    "/out:$work\DiscoveryClient.exe","$root\Common.cs",'/reference:System.IO.Compression.dll','/reference:System.Security.dll',"$root\Shortcut.cs","$root\SavedLogin.cs","$root\ClientFleet.cs","$root\ClientInstance.cs","$root\ClientUpdate.cs","$root\Client.cs","$root\Discovery.cs",
    "$root\ServerChoice.cs","$PSScriptRoot\DiscoveryClient.cs")
& $compiler @build
if ($LASTEXITCODE -ne 0) { throw 'Cannot build isolated discovery tests.' }
$test = Start-Process -FilePath "$work\DiscoveryClient.exe" -WorkingDirectory $work -PassThru -WindowStyle Hidden
try {
    if (!$test.WaitForExit(60000)) {
        $test.Kill()
        throw 'Isolated discovery tests timed out.'
    }
    $result = Get-Content -LiteralPath "$work\result.txt" -Encoding UTF8 -Raw
    Write-Output $result
    if ($test.ExitCode -ne 0) { throw 'Client discovery tests failed.' }
} finally {
    $test.Dispose()
}
