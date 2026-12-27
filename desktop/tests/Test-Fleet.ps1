[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root ('.cache\fleet-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
Copy-Item -Path "$root\dist\HouseClient\*.dll" -Destination $work
$build = @('/nologo','/platform:x64','/target:winexe','/codepage:65001','/warnaserror+','/main:Qiju.FleetTest',
    '/reference:System.Web.Extensions.dll',"/reference:$work\Microsoft.Web.WebView2.Core.dll",
    "/reference:$work\Microsoft.Web.WebView2.WinForms.dll","/resource:$root\.cache\client-build.txt,Qiju.Build","/resource:$root\..\server\src\main\resources\client-key.txt,Qiju.Publisher","/out:$work\FleetTest.exe",
    '/reference:System.IO.Compression.dll','/reference:System.Security.dll',
    "$PSScriptRoot\FleetTest.cs")
$clientSources = & "$root\ClientSources.ps1"
& $compiler @build @clientSources
if ($LASTEXITCODE -ne 0) { throw 'Cannot build test.' }
Write-Output $work
$test = Start-Process -FilePath "$work\FleetTest.exe" -WorkingDirectory $work -PassThru -WindowStyle Hidden
if (!$test.WaitForExit(95000)) {
    $test.Kill()
    throw 'Client fleet test timed out.'
}
Get-Content -LiteralPath "$work\result.txt" -Encoding UTF8
if ($test.ExitCode -ne 0) { throw 'Client fleet test failed.' }
