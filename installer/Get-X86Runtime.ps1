[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Destination,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$tools = Join-Path (Split-Path -Parent $PSScriptRoot) '.tools'
$null = New-Item -ItemType Directory -Path $tools -Force
$archive = Join-Path $tools 'bellsoft-jre21.0.13.1+5-windows-i586.zip'
# 固定 BellSoft 官方版本和发布页的 SHA-256，离线构建也要重新校验缓存。
$url = 'https://github.com/bell-sw/Liberica/releases/download/21.0.13.1%2B5/bellsoft-jre21.0.13.1%2B5-windows-i586.zip'
$digest = '190F3195C3BCDF7ED5B6226815FB70C3114E48FA6D9A6F1BAC280156FB240419'
if (!(Test-Path -LiteralPath $archive -PathType Leaf)) {
    if ($Offline) {
        throw "Missing Windows x86 Java runtime. Run the x86 build once online to cache $archive."
    }
    $ProgressPreference = 'SilentlyContinue'
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile "$archive.download"
    if ((Get-FileHash -LiteralPath "$archive.download" -Algorithm SHA256).Hash -ne $digest) {
        throw 'Downloaded Windows x86 Java runtime hash mismatch.'
    }
    Move-Item -LiteralPath "$archive.download" -Destination $archive
}
if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $digest) {
    throw "Windows x86 Java runtime hash mismatch: $archive"
}

# 每次从已校验的压缩包恢复文件，返回本次条目路径，避免带入旧文件或额外的本机资料。
$zip = [IO.Compression.ZipFile]::OpenRead($archive)
try {
    foreach ($entry in $zip.Entries) {
        if (!$entry.Name) { continue }
        $relative = $entry.FullName -replace '^[^/]+/',''
        $path = Join-Path $Destination $relative
        $null = [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path))
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $path, $true)
        $path
    }
} finally { $zip.Dispose() }
