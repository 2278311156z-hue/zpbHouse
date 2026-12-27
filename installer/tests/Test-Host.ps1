[CmdletBinding()]
param([string]$ProgramDirectory)
$ErrorActionPreference = 'Stop'
if (!$ProgramDirectory) { $ProgramDirectory = Join-Path $PSScriptRoot '..\..\release\HouseServer' }
$project = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..").Path
$compiler = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$test = Join-Path $project ('.tools\service-test-' + [guid]::NewGuid().ToString('N'))
$root = Join-Path $test 'Qiju House'
$data = Join-Path $test 'Program Data'
$null = New-Item -ItemType Directory -Path "$root\app",$data
Copy-Item -LiteralPath "$ProgramDirectory\app\server.jar","$ProgramDirectory\app\HouseClient.zip" -Destination "$root\app"
Copy-Item -LiteralPath "$ProgramDirectory\runtime" -Recurse -Destination $root
$argsCsc = @('/nologo','/platform:x64','/codepage:65001','/optimize+','/warnaserror+',
    '/reference:System.ServiceProcess.dll','/reference:System.Web.Extensions.dll',"$project\installer\ServiceHost.cs",
    "$project\installer\ServicePower.cs")
& $compiler /target:winexe "/out:$root\Qiju.Service.exe" @argsCsc
if ($LASTEXITCODE) { throw 'Could not compile Windows service.' }
& $compiler /target:exe /main:Qiju.HostTest "/out:$root\Test.exe" @argsCsc "$PSScriptRoot\HostTest.cs"
if ($LASTEXITCODE) { throw 'Could not compile service test.' }
& "$root\Test.exe" $data
if ($LASTEXITCODE) {
    Get-Content -LiteralPath "$data\server.log" -Tail 35 -Encoding UTF8 -ErrorAction SilentlyContinue
    throw "Windows service worker test failed. See $test"
}
