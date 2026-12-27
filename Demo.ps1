param([switch]$Stop,[switch]$NoClient)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$node = Join-Path (Split-Path -Parent $PSScriptRoot) 'zpbLicense\.tools\node\node.exe'
$base = 'http://127.0.0.1:19280'
$runner = Join-Path $PSScriptRoot 'demo\host.mjs'
if ($Stop) {
    foreach ($state in Get-ChildItem '.demo' -Filter 'preview-*.pid' -File) {
        if ($state.Name -notmatch '^preview-(\d+)\.pid$') { continue }
        $num=[int]$Matches[1]
        $app = Get-Process -Id $num -ErrorAction SilentlyContinue
        if (!$app -or $app.ProcessName -ne 'node') { continue }
        New-Item -ItemType File -Path ".demo\stop-$num" -Force | Out-Null
        if (!$app.WaitForExit(20000)) { throw 'The preview has not stopped yet.' }
    }
    return
}
function Get-HousePreview {
    try { Invoke-RestMethod -Uri "$base/api/session" -TimeoutSec 2 -ErrorAction Stop }
    catch { return $null }
}
$state = Get-HousePreview
if (!$state) {
    $proc = Start-Process -FilePath $node -ArgumentList ('"'+$runner+'"') -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru
    for ($i=0; $i -lt 50; $i++) {
        Start-Sleep -Milliseconds 450
        if ($proc.HasExited) {throw 'Cannot start demo service. See .demo/service.log.'}
        $state = Get-HousePreview
        if ($state) {break}
    }
}
if (!$state.demo -or !$state.local) { throw 'Cannot find a local demo service at 127.0.0.1:19280.' }
if (!(Test-Path .demo\initialized)) {
    & $node demo/initialize.mjs $base
    if ($LASTEXITCODE -ne 0) { throw 'Demo setup failed.' }
    & $node demo/seed.mjs $base
    if ($LASTEXITCODE -ne 0) { throw 'Demo data setup failed.' }
    New-Item .demo\initialized -ItemType File | Out-Null
}
if (!$NoClient) {
    Start-Process -FilePath "$PSScriptRoot\desktop\dist\HouseClient\栖居房屋管理系统.exe" -ArgumentList "$base/"
}
Write-Host $base
