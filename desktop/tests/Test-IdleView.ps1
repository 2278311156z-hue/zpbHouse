[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root ('.cache\idle-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
Copy-Item -Path "$root\dist\HouseClient\*.dll" -Destination $work
$build = @('/nologo','/platform:x64','/target:winexe','/codepage:65001','/warnaserror+','/main:Qiju.IdleView',
    "/win32manifest:$root\Desktop.manifest",'/reference:System.Web.Extensions.dll',
    "/reference:$work\Microsoft.Web.WebView2.Core.dll","/reference:$work\Microsoft.Web.WebView2.WinForms.dll",
    "/out:$work\IdleView.exe","$root\Common.cs","$root\Discovery.cs","$root\ServerChoice.cs",
    '/reference:System.IO.Compression.dll','/reference:System.Security.dll',"$root\Shortcut.cs","$root\SavedLogin.cs","$root\ClientFleet.cs","$root\ClientInstance.cs","$root\ClientUpdate.cs","$root\Client.cs","$PSScriptRoot\IdleView.cs")
& $compiler @build
if ($LASTEXITCODE -ne 0) { throw 'Cannot build idle viewer.' }
$test = Start-Process -FilePath "$work\IdleView.exe" -WorkingDirectory $work -PassThru -WindowStyle Hidden
if (!$test.WaitForExit(85000)) {
    $test.Kill()
    throw 'Idle viewer timed out.'
}
Get-Content -LiteralPath "$work\result.txt" -Encoding UTF8
if ($test.ExitCode -ne 0) { throw 'Idle viewer reported a failure or unexpected change.' }
