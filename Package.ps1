[CmdletBinding()]
param(
    [string]$PublicKey = (Join-Path $HOME '.zpb\issuer\main.pub.pem'),
    [switch]$CheckOnly,
    [switch]$InstallerBuild,
    [switch]$GetInventory
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Runtime = Join-Path $PSScriptRoot '.tools\runtime'
$Desktop = Join-Path $PSScriptRoot 'desktop\dist'
$ServerJar = Join-Path $PSScriptRoot 'server\target\server.jar'
$Release = Join-Path $PSScriptRoot 'release'
$Seed = Join-Path $PSScriptRoot 'server\src\main\resources\xian.tsv'

function Read-JarText($Archive, [string]$Name) {
    $entry = $Archive.GetEntry("BOOT-INF/classes/$Name")
    if (!$entry -or !$entry.Length) { throw "Missing $Name. Build the production server with the web UI first." }
    $reader = [IO.StreamReader]::new($entry.Open(), [Text.Encoding]::UTF8)
    try { return $reader.ReadToEnd().Trim() } finally { $reader.Dispose() }
}

function Assert-HouseProductionJar([string]$Path) {
    $archive = [IO.Compression.ZipFile]::OpenRead($Path)
    try {
        if ((Read-JarText $archive 'edition.txt') -cne 'prod') { throw 'Demo builds cannot be packaged for production.' }
        $publisher = Join-Path $PSScriptRoot 'server\src\main\resources\client-key.txt'
        if ((Read-JarText $archive 'client-key.txt') -cne (Get-Content -LiteralPath $publisher -Raw -Encoding UTF8).Trim()) {
            throw 'Rebuild with the current desktop publisher public key.'
        }
        $tsv = Read-JarText $archive 'xian.tsv'
        if ($tsv -cne (Get-Content -LiteralPath $Seed -Raw -Encoding UTF8).Trim()) {
            throw 'Rebuild with the current Xian directory before publishing.'
        }
        $probe = Join-Path $PSScriptRoot 'server\src\main\resources\windows\BackupDiskProbe.cs'
        if ((Read-JarText $archive 'windows/BackupDiskProbe.cs') -cne (Get-Content -LiteralPath $probe -Raw -Encoding UTF8).Trim()) {
            throw 'Rebuild with the current physical disk probe before publishing.'
        }
        $actual = Read-JarText $archive 'license-keys/main.pub.pem'
        $expected = Get-Content -LiteralPath $PublicKey -Raw -Encoding UTF8
        if ($actual -notmatch 'BEGIN PUBLIC KEY' -or ($actual -replace '\s','') -cne ($expected -replace '\s','')) {
            throw 'The embedded public key does not match the selected production public key.'
        }
        $forbidden = @($archive.Entries | Where-Object {
            $_.FullName -match '(^|/)(issuer-server[^/]*\.jar|[^/]+\.(p12|pfx|jks|key|db|sqlite|pem)|license-state\.json|installation\.id)$' -and
            $_.FullName -cne 'BOOT-INF/classes/license-keys/main.pub.pem'
        })
        if ($forbidden.Count) { throw "Unexpected issuer files, keys, or customer data in $Path." }
        $index = Read-JarText $archive 'static/index.html'
        $refs = [Regex]::Matches($index, '(?:src|href)=["'']/?(assets/[a-zA-Z0-9._-]+\.(?:js|css))["'']')
        if (!$refs.Count -or $index -notmatch '<script[^>]+src=["'']/?assets/[^"'']+\.js["'']') {
            throw 'Missing compiled web UI. Build web and package the server first.'
        }
        foreach ($ref in $refs) {
            $asset = $ref.Groups[1].Value
            $entry = $archive.GetEntry("BOOT-INF/classes/static/$asset")
            if (!$entry -or !$entry.Length) { throw "Missing compiled UI asset: $asset" }
        }
    } finally { $archive.Dispose() }
}

# Distribute only known program files. Existing logs and customer data are never added to either ZIP.
Assert-HouseProductionJar $ServerJar
$client = [ordered]@{}
foreach ($name in '栖居管理系统.exe','Microsoft.Web.WebView2.WinForms.dll','Microsoft.Web.WebView2.Core.dll',
        'WebView2Loader.dll','WebView2-LICENSE.txt','WebView2-NOTICE.txt') {
    $client[$name] = Join-Path $Desktop "HouseClient\$name"
}
$server = [ordered]@{
    '栖居管理服务端.exe' = (Join-Path $Desktop 'HouseServer\栖居管理服务端.exe')
    'app\server.jar' = $ServerJar
    'app\HouseClient.zip' = (Join-Path $Desktop 'HouseClient.zip')
    'address-data\xian.tsv' = $Seed
    'address-data\xian-sources.tsv' = (Join-Path $PSScriptRoot 'docs\xian-sources.tsv')
    'address-data\README.txt' = (Join-Path $PSScriptRoot 'docs\address-data.txt')
    'address-data\pinyin-pro-LICENSE.txt' = (Join-Path $PSScriptRoot 'web\node_modules\pinyin-pro\LICENSE')
}
foreach ($name in $client.Keys) { $server["client\$name"] = $client[$name] }
foreach ($item in Get-ChildItem -LiteralPath $Runtime -Recurse -File) {
    $relative = $item.FullName.Substring($Runtime.Length + 1)
    if ($relative -notmatch '^(release|(bin|conf|legal|lib)\\.+)$' -or $relative -match '\.(db|p12|pfx|jks|key|log|pem|sqlite)$') {
        throw "Unexpected file in runtime: $relative"
    }
    $server["runtime\$relative"] = $item.FullName
}
if (!$server['runtime\bin\java.exe'] -or !$server['runtime\lib\modules']) { throw 'Incomplete .tools/runtime.' }
foreach ($entry in $server.GetEnumerator()) {
    if (!(Test-Path -LiteralPath $entry.Value -PathType Leaf)) { throw "Build artifacts missing: $($entry.Value)" }
}
$bundle = [IO.Compression.ZipFile]::OpenRead($server['app\HouseClient.zip'])
$sha = [Security.Cryptography.SHA256]::Create()
try {
    if ($bundle.Entries.Count -ne $client.Count+2 -or !$bundle.GetEntry('manifest.txt') -or !$bundle.GetEntry('manifest.sig')) {
        throw 'Incomplete signed client bundle.'
    }
    foreach ($name in $client.Keys) {
        $wireName = if ($name -eq '栖居管理系统.exe') { 'HouseClient.exe' } else { $name }
        $stream = $bundle.GetEntry($wireName).Open()
        try { $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-','') } finally { $stream.Dispose() }
        if ($hash -ne (Get-FileHash -LiteralPath $client[$name]).Hash) { throw "Client bundle differs from desktop files: $name" }
    }
} finally { $sha.Dispose(); $bundle.Dispose() }
if ($GetInventory) { return $server }
if ($CheckOnly) { Write-Output 'Production package inputs are ready.'; return }

# For MSI builds the ZIP is only an internal reference for the installer tests.
$archiveDir = $Release
if ($InstallerBuild) {
    $archiveDir = Join-Path $PSScriptRoot '.tools\msi-build'
    $null = New-Item -ItemType Directory -Path $archiveDir -Force
}
$running = @(Get-Process -Name '栖居管理系统','栖居管理服务端',HouseClient,HouseServer,java -ErrorAction SilentlyContinue | Where-Object {
    $_.Path -and $_.Path.StartsWith($Release + '\', [StringComparison]::OrdinalIgnoreCase)
})
if ($running.Count) { throw 'Exit the clients and stop the server in release before updating this installation.' }

function Publish-HouseBundle([string]$Name, $Inventory) {
    $folder = Join-Path $Release $Name
    $archivePath = Join-Path $archiveDir "$Name-Windows-x64.zip"
    foreach ($file in $Inventory.GetEnumerator()) {
        $destination = Join-Path $folder $file.Key
        $null = New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force
        Copy-Item -LiteralPath $file.Value -Destination $destination -Force
    }
    if ($Name -eq 'HouseClient') { return }
    Assert-HouseProductionJar (Join-Path $folder 'app\server.jar')
    $stream = [IO.File]::Create($archivePath)
    try {
        $zip = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create)
        try {
            foreach ($relative in $Inventory.Keys) {
                $source = Join-Path $folder $relative
                $entry = "$Name/" + $relative.Replace('\','/')
                $null = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $source, $entry,
                    [IO.Compression.CompressionLevel]::Fastest)
            }
        } finally { $zip.Dispose() }
    } finally { $stream.Dispose() }
    Get-FileHash -LiteralPath $archivePath -Algorithm SHA256 | Format-List Path,Hash
}

Publish-HouseBundle 'HouseClient' $client
Publish-HouseBundle 'HouseServer' $server
