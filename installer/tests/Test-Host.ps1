[CmdletBinding()]
param(
    [string]$ProgramDirectory,
    [ValidateSet('x64','x86')][string]$Architecture = 'x64'
)
$ErrorActionPreference = 'Stop'
if (!$ProgramDirectory) {
    if ($Architecture -ne 'x64') { throw 'Pass the matching x86 server directory with -ProgramDirectory.' }
    $ProgramDirectory = Join-Path $PSScriptRoot '..\..\release\HouseServer'
}
$project = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..").Path
$compiler = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$test = Join-Path $project ('.tools\service-test-' + [guid]::NewGuid().ToString('N'))
$root = Join-Path $test 'Qiju House'
$data = Join-Path $test 'Program Data'
$null = New-Item -ItemType Directory -Path "$root\app",$data
$consoleSources = @("$project\desktop\Common.cs", "$project\desktop\Server.cs", "$project\installer\ServiceConsole.cs",
    "$project\installer\ServiceStatus.cs", "$project\installer\ServicePower.cs", "$PSScriptRoot\ConsoleTest.cs")
& $compiler /nologo "/platform:$Architecture" /codepage:65001 /warnaserror+ /target:exe /main:Qiju.ConsoleTest "/out:$root\ConsoleTest.exe" /reference:System.ServiceProcess.dll /reference:System.Web.Extensions.dll @consoleSources
if ($LASTEXITCODE) { throw 'Could not compile the console regression test.' }
& "$root\ConsoleTest.exe" $test
if ($LASTEXITCODE) { throw 'Service console regression test failed.' }
Copy-Item -LiteralPath "$ProgramDirectory\app\server.jar","$ProgramDirectory\app\HouseClient.zip" -Destination "$root\app"
Copy-Item -LiteralPath "$ProgramDirectory\runtime" -Recurse -Destination $root
$argsCsc = @('/nologo',"/platform:$Architecture",'/codepage:65001','/optimize+','/warnaserror+',
    '/reference:System.ServiceProcess.dll','/reference:System.Web.Extensions.dll',"$project\installer\ServiceHost.cs",
    "$project\installer\ServicePower.cs")
& $compiler /target:winexe "/out:$root\Qiju.Service.exe" @argsCsc
if ($LASTEXITCODE) { throw 'Could not compile Windows service.' }
& $compiler /target:exe /reference:System.IO.Compression.dll /main:Qiju.HostTest "/out:$root\Test.exe" @argsCsc "$PSScriptRoot\HostTest.cs"
if ($LASTEXITCODE) { throw 'Could not compile service test.' }
& "$root\Test.exe" $data
if ($LASTEXITCODE) {
    Get-Content -LiteralPath "$data\server.log" -Tail 35 -Encoding UTF8 -ErrorAction SilentlyContinue
    throw "Windows service worker test failed. See $test"
}
