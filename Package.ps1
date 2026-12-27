[CmdletBinding()]
param(
    [string]$PublicKey = (Join-Path $HOME '.zpb\issuer\main.pub.pem'),
    [switch]$CheckOnly,
    [switch]$InstallerBuild,
    [switch]$GetInventory,
    [ValidateSet('x64','x86')]
    [string]$Architecture = 'x64',
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Architecture = $Architecture.ToLowerInvariant()
$isX86 = $Architecture -eq 'x86'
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
function Get-HouseClientFiles([string]$Folder) {
    $files = [ordered]@{}
    foreach ($name in '栖居房屋管理系统.exe','Microsoft.Web.WebView2.WinForms.dll','Microsoft.Web.WebView2.Core.dll',
            'WebView2Loader.dll','WebView2-LICENSE.txt','WebView2-NOTICE.txt') {
        $files[$name] = Join-Path $Desktop "$Folder\$name"
    }
    return $files
}

$universalClient = Get-HouseClientFiles 'HouseClient'
$clientName = if ($isX86) { 'HouseClient-x86' } else { 'HouseClient' }
$client = Get-HouseClientFiles $clientName
$server = [ordered]@{
    '栖居房屋管理服务端.exe' = (Join-Path $Desktop 'HouseServer\栖居房屋管理服务端.exe')
    'app\server.jar' = $ServerJar
    'app\HouseClient.zip' = (Join-Path $Desktop "$clientName.zip")
    'address-data\xian.tsv' = $Seed
    'address-data\xian-sources.tsv' = (Join-Path $PSScriptRoot 'docs\xian-sources.tsv')
    'address-data\README.txt' = (Join-Path $PSScriptRoot 'docs\address-data.txt')
    'address-data\pinyin-pro-LICENSE.txt' = (Join-Path $PSScriptRoot 'web\node_modules\pinyin-pro\LICENSE')
}
foreach ($name in $client.Keys) { $server["client\$name"] = $client[$name] }
if ($isX86) {
    $Runtime = Join-Path $PSScriptRoot '.tools\runtime-x86'
    $runtimeFiles = & "$PSScriptRoot\installer\Get-X86Runtime.ps1" -Destination $Runtime -Offline:$Offline
} else {
    $Runtime = Join-Path $PSScriptRoot '.tools\runtime'
    $runtimeFiles = (Get-ChildItem -LiteralPath $Runtime -Recurse -File).FullName
}
foreach ($path in $runtimeFiles) {
    $relative = $path.Substring($Runtime.Length + 1)
    if ($relative -notmatch '^(release|LICENSE|readme\.txt|(bin|conf|legal|lib)\\.+)$' -or $relative -match '\.(db|p12|pfx|jks|key|log|pem|sqlite)$') {
        throw "Unexpected file in runtime: $relative"
    }
    $server["runtime\$relative"] = $path
}
if (!$server['runtime\bin\java.exe'] -or !$server['runtime\lib\modules']) { throw "Incomplete runtime: $Runtime" }
foreach ($entry in $server.GetEnumerator()) {
    if (!(Test-Path -LiteralPath $entry.Value -PathType Leaf)) { throw "Build artifacts missing: $($entry.Value)" }
}
function Assert-HouseClientPlatform($Files, [bool]$X86) {
    $exe = $Files['栖居房屋管理系统.exe']
    # .NET Core 不再提供 ProcessorArchitecture 的有效值，直接读取托管 PE 的 32BITREQUIRED。
    if ($PSEdition -eq 'Core') {
        $pe = [Reflection.PortableExecutable.PEReader]::new([IO.File]::OpenRead($exe))
        try {
            $flags = [int]$pe.PEHeaders.CorHeader.Flags
            $isRequired32 = ($flags -band 2) -ne 0
            if ([int]$pe.PEHeaders.CoffHeader.Machine -ne 0x14c -or !($flags -band 1) -or $isRequired32 -ne $X86) {
                throw "Wrong client architecture: $exe"
            }
        } finally { $pe.Dispose() }
    } else {
        $expected = if ($X86) { 'X86' } else { 'MSIL' }
        if ([Reflection.AssemblyName]::GetAssemblyName($exe).ProcessorArchitecture -ne $expected) {
            throw "Wrong client architecture: $exe"
        }
    }
    $loader = $Files['WebView2Loader.dll']
    $reader = [IO.BinaryReader]::new([IO.File]::OpenRead($loader))
    try {
        $reader.BaseStream.Position = 0x3c
        $reader.BaseStream.Position = $reader.ReadInt32()
        $expectedMachine = if ($X86) { 0x14c } else { 0x8664 }
        if ($reader.ReadUInt32() -ne 0x4550 -or $reader.ReadUInt16() -ne $expectedMachine) {
            throw "Wrong native loader architecture: $loader"
        }
    } finally { $reader.Dispose() }
}

function Assert-HouseClientBundle([string]$Path, $Files, [bool]$X86) {
    Assert-HouseClientPlatform $Files $X86
    $bundle = [IO.Compression.ZipFile]::OpenRead($Path)
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        if ($bundle.Entries.Count -ne $Files.Count+2 -or !$bundle.GetEntry('manifest.txt') -or !$bundle.GetEntry('manifest.sig')) {
            throw "Incomplete signed client bundle: $Path"
        }
        $reader = [IO.StreamReader]::new($bundle.GetEntry('manifest.txt').Open(), [Text.Encoding]::ASCII)
        try {
            if ($reader.ReadLine() -cne 'QIJU-HOUSE-CLIENT-1') { throw "Invalid client manifest: $Path" }
            $number = $reader.ReadLine()
            if ($number -notmatch '^[0-9]{14}$') { throw "Invalid client build number: $Path" }
        } finally { $reader.Dispose() }
        foreach ($name in $Files.Keys) {
            $wireName = if ($name -eq '栖居房屋管理系统.exe') { 'HouseClient.exe' } else { $name }
            $stream = $bundle.GetEntry($wireName).Open()
            try { $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-','') } finally { $stream.Dispose() }
            if ($hash -ne (Get-FileHash -LiteralPath $Files[$name]).Hash) { throw "Client bundle differs from desktop files: $name" }
        }
        return $number
    } finally { $sha.Dispose(); $bundle.Dispose() }
}

$commonBuild = Assert-HouseClientBundle (Join-Path $Desktop 'HouseClient.zip') $universalClient $false
if ($isX86) {
    $x86Build = Assert-HouseClientBundle $server['app\HouseClient.zip'] $client $true
    if ($commonBuild -cne $x86Build) { throw 'The x86 and AnyCPU clients must be built together.' }
}
if ($GetInventory -and !$InstallerBuild) { return $server }
if ($CheckOnly) { Write-Output 'Production package inputs are ready.'; return }

# For MSI builds the ZIP is only an internal reference for the installer tests.
$archiveDir = $Release
if ($InstallerBuild) {
    $work = if ($isX86) { 'msi-build-x86' } else { 'msi-build' }
    $archiveDir = Join-Path $PSScriptRoot ".tools\$work"
    $null = New-Item -ItemType Directory -Path $archiveDir -Force
}
$processNames = '栖居房屋管理系统','栖居房屋管理服务端','栖居管理系统','栖居管理服务端','HouseClient','HouseServer','java'
$running = @(Get-Process -Name $processNames -ErrorAction SilentlyContinue | Where-Object {
    $_.Path -and $_.Path.StartsWith($Release + '\', [StringComparison]::OrdinalIgnoreCase)
})
if ($running.Count) { throw 'Exit the clients and stop the server in release before updating this installation.' }

function Publish-HouseBundle([string]$Name, $Inventory) {
    # 两个服务端分别保留自己的运行时与客户端，压缩包内沿用 HouseServer 根目录。
    $folderName = if ($isX86 -and $Name -eq 'HouseServer') { 'HouseServer-x32' } else { $Name }
    $folder = Join-Path $Release $folderName
    $label = if ($isX86) { 'x32' } else { 'x64' }
    $archivePath = Join-Path $archiveDir "$Name-Windows-$label.zip"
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
    if (!$GetInventory) {
        Get-FileHash -LiteralPath $archivePath -Algorithm SHA256 | Format-List Path,Hash
    }
}

Publish-HouseBundle 'HouseClient' $universalClient
Publish-HouseBundle 'HouseServer' $server
if ($GetInventory) { return $server }
