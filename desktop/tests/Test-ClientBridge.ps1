[CmdletBinding()]
param([ValidateSet('x64','x86')][string]$Architecture = 'x64')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root ('.cache\bridge-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
Copy-Item -Path "$root\dist\HouseClient\*.dll" -Destination $work
$build = @('/nologo',"/platform:$Architecture",'/target:winexe','/codepage:65001','/warnaserror+','/main:Qiju.ClientBridge',
    '/reference:System.Web.Extensions.dll',"/reference:$work\Microsoft.Web.WebView2.Core.dll",
    "/reference:$work\Microsoft.Web.WebView2.WinForms.dll","/out:$work\Bridge.exe",
    '/reference:System.IO.Compression.dll','/reference:System.Security.dll',
    "$PSScriptRoot\ClientBridge.cs")
$assembly = [Reflection.Assembly]::Load([IO.File]::ReadAllBytes("$root\dist\HouseClient\栖居房屋管理系统.exe"))
if ($assembly.GetName().ProcessorArchitecture -ne 'MSIL') { throw 'The client must be AnyCPU.' }
$loader = $assembly.GetManifestResourceStream('Qiju.Loader.x86')
if (!$loader) { throw 'No x86 WebView2 loader in the shipped client.' }
try {
    $target = [IO.File]::Create("$work\x86.bin")
    try { $loader.CopyTo($target) } finally { $target.Dispose() }
} finally { $loader.Dispose() }
$build += "/resource:$work\x86.bin,Qiju.Loader.x86"
$clientSources = & "$root\ClientSources.ps1"
& $compiler @build @clientSources
if ($LASTEXITCODE -ne 0) { throw 'Cannot build test.' }
Write-Output $work
$test = Start-Process -FilePath "$work\Bridge.exe" -WorkingDirectory $work -PassThru -WindowStyle Hidden
if (!$test.WaitForExit(60000)) {
    $test.Kill()
    throw 'Client bridge test timed out.'
}
Get-Content -LiteralPath "$work\result.txt" -Encoding UTF8
if ($test.ExitCode -ne 0) { throw 'Client bridge test failed.' }
