[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root ('.cache\bridge-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
Copy-Item -Path "$root\dist\HouseClient\*.dll" -Destination $work
$build = @('/nologo','/platform:x64','/target:winexe','/codepage:65001','/warnaserror+','/main:Qiju.ClientBridge',
    '/reference:System.Web.Extensions.dll',"/reference:$work\Microsoft.Web.WebView2.Core.dll",
    "/reference:$work\Microsoft.Web.WebView2.WinForms.dll","/out:$work\Bridge.exe",
    "$root\Common.cs","$root\Discovery.cs","$root\ServerChoice.cs",'/reference:System.IO.Compression.dll','/reference:System.Security.dll',"$root\Shortcut.cs","$root\SavedLogin.cs","$root\ClientFleet.cs","$root\ClientInstance.cs","$root\ClientUpdate.cs","$root\Client.cs","$PSScriptRoot\ClientBridge.cs")
& $compiler @build
if ($LASTEXITCODE -ne 0) { throw 'Cannot build test.' }
Write-Output $work
$test = Start-Process -FilePath "$work\Bridge.exe" -WorkingDirectory $work -PassThru -WindowStyle Hidden
if (!$test.WaitForExit(60000)) {
    $test.Kill()
    throw 'Client bridge test timed out.'
}
Get-Content -LiteralPath "$work\result.txt" -Encoding UTF8
if ($test.ExitCode -ne 0) { throw 'Client bridge test failed.' }
