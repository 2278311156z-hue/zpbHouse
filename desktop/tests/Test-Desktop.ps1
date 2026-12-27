[CmdletBinding()]
param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Runtime = $JavaHome,
    [string]$ServerJar = (Join-Path $PSScriptRoot '..\..\server\target\server.jar')
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$Work = Join-Path $Root ('.cache\smoke-' + [guid]::NewGuid().ToString('N'))
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains 9280) {
    throw 'Port 9280 is in use. Skipping this test to protect an existing server.'
}
$null = New-Item -ItemType Directory -Path "$Work\app","$Work\BOOT-INF\classes\static"
$null = New-Item -ItemType Junction -Path "$Work\runtime" -Target (Resolve-Path -LiteralPath $Runtime).Path
Copy-Item -LiteralPath "$Root\dist\HouseServer\栖居房屋管理服务端.exe" -Destination $Work
Copy-Item -LiteralPath "$Root\dist\HouseClient" -Destination "$Work\client" -Recurse
Copy-Item -LiteralPath $ServerJar -Destination "$Work\app\server.jar"
Set-Content -Path "$Work\BOOT-INF\classes\static\index.html" -Value '<title>Local smoke test</title>' -Encoding Ascii
& "$JavaHome\bin\jar.exe" --update --file "$Work\app\server.jar" -C $Work BOOT-INF/classes/static/index.html
if ($LASTEXITCODE -ne 0) { throw "Could not prepare test jar." }
& $Compiler /nologo /platform:x64 /target:winexe /codepage:65001 "/out:$Work\Smoke.exe" "/win32icon:$Root\.cache\Qiju.ico" "$PSScriptRoot\Smoke.cs"
if ($LASTEXITCODE -ne 0) { throw "Could not build test." }
Write-Output $Work
$Test = Start-Process -FilePath "$Work\Smoke.exe" -WorkingDirectory $Work -PassThru -WindowStyle Hidden
if (!$Test.WaitForExit(80000)) {
    $Test.Kill()
    throw 'Desktop test timed out.'
}
Get-Content -LiteralPath "$Work\result.txt" -Encoding UTF8
if ($Test.ExitCode -ne 0) { throw 'Desktop test failed.' }
