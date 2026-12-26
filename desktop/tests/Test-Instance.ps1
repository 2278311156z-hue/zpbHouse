[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path $root ('.cache\instance-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
& $compiler /nologo /platform:x64 /target:exe /codepage:65001 /warnaserror+ "/out:$work\InstanceTest.exe" "$root\ClientInstance.cs" "$PSScriptRoot\InstanceTest.cs"
if ($LASTEXITCODE -ne 0) { throw 'Cannot build instance test.' }
$test = Start-Process -FilePath "$work\InstanceTest.exe" -WorkingDirectory $work -PassThru -WindowStyle Hidden -RedirectStandardOutput "$work\result.txt" -RedirectStandardError "$work\error.txt"
try {
    if (!$test.WaitForExit(60000)) {
        $test.Kill()
        throw 'Instance test timed out.'
    }
    if ($test.ExitCode -ne 0) { throw "Instance test failed. $(Get-Content -LiteralPath "$work\error.txt" -Raw)" }
    Get-Content -LiteralPath "$work\result.txt"
} finally {
    $test.Dispose()
}
