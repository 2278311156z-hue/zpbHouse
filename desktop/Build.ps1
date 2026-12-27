[CmdletBinding()]
param(
    [string]$SdkZip = (Join-Path $PSScriptRoot '.cache\WebView2.zip'),
    [switch]$IconsOnly,
    [switch]$UpgradeSample
)
$ErrorActionPreference = 'Stop'
$Compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$Cache = Join-Path $PSScriptRoot '.cache'
$Version = '1.0.4402.50'
$Digest = 'CE932A5FC2E49A050839434EEC3D31F8FF0B7CB8E2FFCC79CB541B256F4B1F2B'
$Sdk = Join-Path $Cache "WebView2-$Version"
$ServerDir = Join-Path $PSScriptRoot 'dist\HouseServer'
$ClientDir = Join-Path $PSScriptRoot 'dist\HouseClient'
$ClientIcon = Join-Path $Cache 'Qiju.ico'
$ServerIcon = Join-Path $Cache 'QijuServer.ico'
$null = New-Item -ItemType Directory -Path $Cache -Force
Add-Type -AssemblyName System.Drawing

# Multi-resolution PNG ICO for the taskbar, tray and desktop shortcuts.
function New-HouseIcon {
    param([string]$Destination, [switch]$Server)
    $sizes = @(16, 20, 24, 32, 40, 48, 64, 96, 128, 256)
    $entries = [Collections.Generic.List[byte[]]]::new()
    if ($Server) {
        $start = [Drawing.Color]::FromArgb(12,181,158)
        $end = [Drawing.Color]::FromArgb(0,103,99)
    } else {
        $start = [Drawing.Color]::FromArgb(51,152,255)
        $end = [Drawing.Color]::FromArgb(18,80,210)
    }
    foreach ($size in $sizes) {
        $bmp = [Drawing.Bitmap]::new($size,$size)
        $g = [Drawing.Graphics]::FromImage($bmp)
        $path = [Drawing.Drawing2D.GraphicsPath]::new()
        $fill = [Drawing.Drawing2D.LinearGradientBrush]::new([Drawing.Rectangle]::new(0,0,32,32), $start, $end, [single]70)
        $pen = [Drawing.Pen]::new([Drawing.Color]::White, [single]2.4)
        $ms = [IO.MemoryStream]::new()
        try {
            $g.SmoothingMode = 'AntiAlias'
            if ($Server) { $g.PixelOffsetMode = 'Half' }
            $g.ScaleTransform($size / 32.0, $size / 32.0)
            $path.AddArc(0,0,14,14,180,90)
            $path.AddArc(18,0,14,14,270,90)
            $path.AddArc(18,18,14,14,0,90)
            $path.AddArc(0,18,14,14,90,90)
            $path.CloseFigure()
            $g.FillPath($fill, $path)
            $path.Reset()
            if ($Server) {
                # Two white rack units. The cut-outs reveal the same gradient as the backing tile.
                foreach ($top in 6,18) {
                    $path.Reset()
                    $path.AddArc(4, $top, 4, 4, 180, 90)
                    $path.AddArc(24, $top, 4, 4, 270, 90)
                    $path.AddArc(24, ($top + 4), 4, 4, 0, 90)
                    $path.AddArc(4, ($top + 4), 4, 4, 90, 90)
                    $path.CloseFigure()
                    $g.FillPath([Drawing.Brushes]::White, $path)
                    $g.FillEllipse($fill, 7, ($top + 2), 4, 4)
                    $g.FillRectangle($fill, 15, ($top + 3), 10, 2)
                }
            } else {
                $path.AddLine(6,14,16,6)
                $path.AddLine(16,6,26,14)
                $path.AddLine(26,14,26,25)
                $path.AddLine(26,25,19,25)
                $path.AddLine(19,25,19,17)
                $path.AddLine(19,17,13,17)
                $path.AddLine(13,17,13,25)
                $path.AddLine(13,25,6,25)
                $path.CloseFigure()
                $pen.LineJoin = 'Round'
                $g.DrawPath($pen, $path)
            }
            $bmp.Save($ms, [Drawing.Imaging.ImageFormat]::Png)
            $entries.Add($ms.ToArray())
            if ($size -eq 128) {
                [IO.File]::WriteAllBytes([IO.Path]::ChangeExtension($Destination, 'png'), $ms.ToArray())
            }
        } finally {
            $ms.Dispose(); $pen.Dispose(); $path.Dispose(); $fill.Dispose(); $g.Dispose(); $bmp.Dispose()
        }
    }
    $writer = [IO.BinaryWriter]::new([IO.File]::Create($Destination))
    try {
        $writer.Write([uint16]0)
        $writer.Write([uint16]1)
        $writer.Write([uint16]$sizes.Count)
        $offset = 6 + 16 * $sizes.Count
        for ($i=0; $i -lt $sizes.Count; $i++) {
            $edge = [byte]($sizes[$i] % 256)
            $writer.Write($edge); $writer.Write($edge)
            $writer.Write([uint16]0); $writer.Write([uint16]1); $writer.Write([uint16]32)
            $writer.Write([uint32]$entries[$i].Length)
            $writer.Write([uint32]$offset)
            $offset += $entries[$i].Length
        }
        foreach ($entry in $entries) { $writer.Write($entry) }
    } finally { $writer.Dispose() }
}

if ($UpgradeSample) {
    # Keep the real package and its version unchanged when producing a later test release.
    $stage = Join-Path $Cache ('upgrade-' + [Guid]::NewGuid().ToString('N'))
    $ClientDir = Join-Path $stage 'client'
    $ServerDir = Join-Path $stage 'server'
}
New-HouseIcon -Destination $ClientIcon
New-HouseIcon -Destination $ServerIcon -Server
if ($IconsOnly) { return }

$null = New-Item -ItemType Directory -Path $ServerDir -Force
if (-not (Test-Path -LiteralPath $SdkZip)) {
    $url = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$Version/microsoft.web.webview2.$Version.nupkg"
    Invoke-WebRequest -Uri $url -UseBasicParsing -OutFile $SdkZip
}
if ((Get-FileHash -LiteralPath $SdkZip -Algorithm SHA256).Hash -ne $Digest) {
    throw 'WebView2 SDK hash mismatch.'
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
if (-not (Test-Path -LiteralPath $Sdk)) {
    [IO.Compression.ZipFile]::ExtractToDirectory((Resolve-Path -LiteralPath $SdkZip).ProviderPath, $Sdk)
}
$Common = @('/nologo','/target:winexe','/codepage:65001','/optimize+','/warnaserror+',
    "/win32manifest:$PSScriptRoot\Desktop.manifest",'/reference:System.Web.Extensions.dll','/reference:System.Security.dll')
& $Compiler @Common '/platform:anycpu' "/win32icon:$ServerIcon" "/resource:$Cache\QijuServer.png,Qiju.Header.png" "/out:$ServerDir\栖居房屋管理服务端.exe" "$PSScriptRoot\Shortcut.cs" "$PSScriptRoot\Common.cs" "$PSScriptRoot\Server.cs" "$PSScriptRoot\Server.Portable.cs"
if ($LASTEXITCODE -ne 0) { throw 'Could not compile 栖居房屋管理服务端.exe.' }
. "$PSScriptRoot\ClientBundle.ps1"
$signer = Get-HousePublisher
$signer.Dispose()
$buildNumber = [DateTime]::UtcNow.ToString('yyyyMMddHHmmss',[Globalization.CultureInfo]::InvariantCulture)
$destination = Join-Path $PSScriptRoot 'dist\HouseClient.zip'
if ($UpgradeSample) {
    $baseline = [IO.File]::ReadAllText($BuildFile)
    if ([long]$buildNumber -le [long]$baseline) { throw 'Build the test package at least one second after the base package.' }
    $BuildFile = Join-Path $stage 'sample-build.txt'
    $Common += '/define:TEST_UPDATE'
    $sampleDir = Join-Path $PSScriptRoot '..\测试升级包'
    $null = New-Item -ItemType Directory -Path $sampleDir -Force
    $destination = Join-Path $sampleDir '栖居房屋管理系统-测试升级包.zip'
    Write-Output "Base $baseline -> test $buildNumber"
}
[IO.File]::WriteAllText($BuildFile,$buildNumber)
$Lib = Join-Path $Sdk 'lib\net462'
$Core = Join-Path $Lib 'Microsoft.Web.WebView2.Core.dll'
$Forms = Join-Path $Lib 'Microsoft.Web.WebView2.WinForms.dll'
$ClientSources = & "$PSScriptRoot\ClientSources.ps1"

function New-HouseDesktopClient {
    param(
        [ValidateSet('anycpu','x86')][string]$Platform,
        [string]$OutputDirectory,
        [string]$Bundle
    )
    $null = New-Item -ItemType Directory -Path $OutputDirectory -Force
    $loader = if ($Platform -eq 'x86') { 'win-x86' } else { 'win-x64' }
    $options = @(
        "/platform:$Platform", '/reference:System.IO.Compression.dll',
        "/resource:$Sdk\runtimes\win-x86\native\WebView2Loader.dll,Qiju.Loader.x86",
        "/resource:$PublicFile,Qiju.Publisher", "/resource:$BuildFile,Qiju.Build",
        "/win32icon:$ClientIcon", "/resource:$Cache\Qiju.png,Qiju.Header.png",
        "/reference:$Core", "/reference:$Forms", "/out:$OutputDirectory\栖居房屋管理系统.exe"
    )
    & $Compiler @Common @options @ClientSources
    if ($LASTEXITCODE -ne 0) { throw "Could not compile $Platform 栖居房屋管理系统.exe." }
    Copy-Item -LiteralPath $Core,$Forms,"$Sdk\runtimes\$loader\native\WebView2Loader.dll" -Destination $OutputDirectory -Force
    Copy-Item -LiteralPath "$Sdk\LICENSE.txt" -Destination "$OutputDirectory\WebView2-LICENSE.txt" -Force
    Copy-Item -LiteralPath "$Sdk\NOTICE.txt" -Destination "$OutputDirectory\WebView2-NOTICE.txt" -Force
    New-HouseClientBundle -ClientDirectory $OutputDirectory -Destination $Bundle
}

# 两种客户端共享构建号和更新协议。升级测试包保持通用，不能覆盖任一正式包。
New-HouseDesktopClient -Platform anycpu -OutputDirectory $ClientDir -Bundle $destination
if ($UpgradeSample) { Get-Item -LiteralPath $destination | Select-Object FullName,Length; return }
$x86Client = Join-Path $PSScriptRoot 'dist\HouseClient-x86'
New-HouseDesktopClient -Platform x86 -OutputDirectory $x86Client -Bundle "$x86Client.zip"
Get-Item -LiteralPath "$ServerDir\栖居房屋管理服务端.exe","$ClientDir\栖居房屋管理系统.exe","$x86Client\栖居房屋管理系统.exe" | Select-Object FullName,Length
