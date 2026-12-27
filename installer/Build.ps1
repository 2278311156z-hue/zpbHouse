[CmdletBinding()]
param(
    [string]$PublicKey = (Join-Path $HOME '.zpb\issuer\main.pub.pem'),
    [ValidatePattern('^\d{1,3}\.\d{1,3}\.\d{1,5}$')]
    [string]$Version = '1.1.4',
    [string]$ValidationZip,
    [switch]$Offline,
    [ValidateSet('x64','x86')]
    [string]$Architecture = 'x64'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$tools = Join-Path $root '.tools'
$wix = Join-Path $tools 'wix314'
$Architecture = $Architecture.ToLowerInvariant()
$isX86 = $Architecture -eq 'x86'
$win64 = if ($isX86) { 'no' } else { 'yes' }
$work = if ($isX86) { Join-Path $tools 'msi-build-x86' } else { Join-Path $tools 'msi-build' }
$desktop = Join-Path $root 'desktop'
$icons = Join-Path $desktop '.cache'
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$null = New-Item -ItemType Directory -Force -Path $work,(Join-Path $root 'release')
$zip = Join-Path $tools 'wix314-binaries.zip'
if (!(Test-Path -LiteralPath $zip)) {
    if ($Offline) { throw 'Run the installer build once online to cache WiX 3.14.1.' }
    $ProgressPreference = 'SilentlyContinue'
    Invoke-WebRequest -UseBasicParsing -Uri 'https://github.com/wixtoolset/wix3/releases/download/wix3141rtm/wix314-binaries.zip' -OutFile "$zip.download"
    Move-Item -LiteralPath "$zip.download" -Destination $zip
}
if ((Get-FileHash -LiteralPath $zip).Hash -ne '6AC824E1642D6F7277D0ED7EA09411A508F6116BA6FAE0AA5F2C7DAA2FF43D31') {
    throw "Wrong WiX 3.14.1 archive: $zip"
}
if (!(Test-Path -LiteralPath "$wix\light.exe")) { Expand-Archive -LiteralPath $zip -DestinationPath $wix -Force }

# The public filename stays fixed. Windows Installer compares ProductVersion, not the filename.
$label = if ($isX86) { 'x32' } else { 'x64' }
$output = Join-Path $root "release\栖居房屋管理系统-服务端安装包-1.1.1-$label.msi"
Add-Type -Path (Join-Path $wix 'Microsoft.Deployment.WindowsInstaller.dll')
function Get-QijuBuildVersion([version]$Minimum, [string[]]$Packages) {
    # The last release before the fixed filename was 1.1.3. Never reuse its ProductCode.
    $last = [version]'1.1.3'
    foreach ($path in $Packages) {
        if (!(Test-Path -LiteralPath $path -PathType Leaf)) { continue }
        $db = [Microsoft.Deployment.WindowsInstaller.Database]::new($path,
            [Microsoft.Deployment.WindowsInstaller.DatabaseOpenMode]::ReadOnly)
        try {
            if ($db.ExecutePropertyQuery('UpgradeCode') -ne '{14FE9063-B857-47BD-948E-A42CD7EC7D6C}') {
                throw "Unexpected MSI product at $path"
            }
            $previous = [version]$db.ExecutePropertyQuery('ProductVersion')
            if ($previous -gt $last) { $last = $previous }
        } finally { $db.Dispose() }
    }
    if ($Minimum -le $last) {
        $Minimum = [version]::new($last.Major, $last.Minor, ($last.Build + 1))
    }
    if ($Minimum.Major -gt 255 -or $Minimum.Minor -gt 255 -or $Minimum.Build -gt 65535) {
        throw 'Specify a higher major or minor version within the MSI version limits.'
    }
    return $Minimum.ToString(3)
}
# 品牌改名后首次升级也要读取旧安装包，两个架构独立递增。
$previousPackages = @($output, "$work\Qiju.msi")
if ($isX86) {
    $previousPackages += Join-Path $root 'release\栖居房屋管理系统-服务端安装包-1.1.1-x86.msi'
} else {
    $previousPackages += Join-Path $root 'release\栖居管理系统-服务端安装包-1.1.1-x64.msi'
}
$Version = Get-QijuBuildVersion -Minimum $Version -Packages $previousPackages
Write-Output "Building $Architecture MSI ProductVersion $Version"

# Consume the production allowlist, never a live installation or an entire release folder.
$archive = "HouseServer-Windows-$label.zip"
$prepareZip = $isX86 -and !$ValidationZip
$inventory = & "$root\Package.ps1" -PublicKey $PublicKey -GetInventory -Architecture $Architecture -Offline:$Offline -InstallerBuild:$prepareZip
if ($prepareZip) {
    $ValidationZip = Join-Path $work $archive
}
if ($ValidationZip) {
    $ValidationZip = (Resolve-Path -LiteralPath $ValidationZip).Path
}
# Check compatibility with the Framework compiler used by Windows PowerShell without reading any drives.
& $compiler /nologo /target:library /warnaserror+ /codepage:65001 "/out:$work\BackupDiskProbe.check.dll" "$root\server\src\main\resources\windows\BackupDiskProbe.cs"
if ($LASTEXITCODE) { throw 'Physical disk probe compilation failed.' }
& "$PSScriptRoot\Artwork.ps1" -OutputDirectory $work
$options = @('/nologo','/target:winexe','/optimize+','/warnaserror+',"/platform:$Architecture",'/codepage:65001',
    '/reference:System.ServiceProcess.dll','/reference:System.Web.Extensions.dll',"/win32icon:$icons\QijuServer.ico")
& $compiler @options "/out:$work\Qiju.Service.exe" "$PSScriptRoot\ServiceHost.cs" "$PSScriptRoot\ServicePower.cs"
if ($LASTEXITCODE) { throw 'Service host build failed.' }
$console = Join-Path $work '栖居房屋管理服务端.exe'
& $compiler @options "/out:$console" "/win32manifest:$desktop\Desktop.manifest" "/resource:$icons\QijuServer.png,Qiju.Header.png" "$desktop\Common.cs" "$desktop\Server.cs" "$PSScriptRoot\ServiceConsole.cs" "$PSScriptRoot\ServiceStatus.cs" "$PSScriptRoot\ServicePower.cs"
if ($LASTEXITCODE) { throw 'Console build failed.' }
$client = $inventory['client\栖居房屋管理系统.exe']
$inventory.Remove('栖居房屋管理服务端.exe')
$inventory.Remove('client\栖居房屋管理系统.exe')

# Stable payload IDs for maintenance, even when the runtime file order changes.
function Get-PayloadId([string]$name) {
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($name))).Replace('-','').Substring(0,32) }
    finally { $sha.Dispose() }
}
$productName = if ($isX86) { 'QijuHouseServer-x86' } else { 'QijuHouseServer' }
$productId = [Guid]::Parse((Get-PayloadId "$productName-$Version")).ToString()
$folders = @{''='HouseRoot'}
$writer = [Text.StringBuilder]::new()
$null = $writer.AppendLine('<Wix xmlns="http://schemas.microsoft.com/wix/2006/wi"><Fragment>')
foreach ($path in $inventory.Keys) {
    $parent = ''
    $parts = $path.Split('\')
    for ($i=0; $i -lt $parts.Length - 1; $i++) {
        $sub = ($parts[0..$i] -join '\')
        if (!$folders.ContainsKey($sub)) {
            $folders[$sub] = if ($sub -eq 'client') { 'ClientDir' } else { 'D' + (Get-PayloadId $sub) }
            $null = $writer.AppendLine(('<DirectoryRef Id="{0}"><Directory Id="{1}" Name="{2}"/></DirectoryRef>' -f
                $folders[$parent],$folders[$sub],[Security.SecurityElement]::Escape($parts[$i])))
        }
        $parent = $sub
    }
}
$null = $writer.AppendLine('<ComponentGroup Id="HouseFiles">')
foreach ($path in $inventory.Keys) {
    $id = Get-PayloadId $path
    $name = [Security.SecurityElement]::Escape([IO.Path]::GetFileName($path))
    $null = $writer.AppendLine(('<Component Id="C{0}" Directory="{1}" Guid="*" Win64="$(var.Win64)"><File Id="F{0}" Name="{2}" Source="{3}" KeyPath="yes"/></Component>' -f
        $id,$folders[[IO.Path]::GetDirectoryName($path)],$name,[Security.SecurityElement]::Escape($inventory[$path])))
}
$null = $writer.AppendLine('</ComponentGroup></Fragment></Wix>')
[IO.File]::WriteAllText("$work\Payload.wxs",$writer.ToString(),[Text.UTF8Encoding]::new($true))

Push-Location -LiteralPath $work
try {
    & "$wix\candle.exe" -nologo -arch $Architecture "-dWin64=$win64" "-dWork=$work" "-dIcons=$icons" "-dClient=$client" "-dProductId=$productId" "-dVersion=$Version" "$PSScriptRoot\Product.wxs" "$PSScriptRoot\Wizard.wxs" Payload.wxs
    if ($LASTEXITCODE) { throw 'MSI source compilation failed.' }
    & "$wix\light.exe" -nologo -ext WixUIExtension -ext WixUtilExtension -cultures:zh-cn -loc "$PSScriptRoot\zh-cn.wxl" -cc "$work\cab" -reusecab -out Qiju.msi Product.wixobj Wizard.wixobj Payload.wixobj
    if ($LASTEXITCODE) { throw 'MSI link failed.' }
    $portable = if ($ValidationZip) { $ValidationZip } else { Join-Path $root "release\$archive" }
    if (!$ValidationZip -and !(Test-Path -LiteralPath $portable)) {
        $portable = Join-Path $work $archive
    }
    if (Test-Path -LiteralPath $portable) {
        & "$PSScriptRoot\tests\Test-Installer.ps1" -Msi "$work\Qiju.msi" -Zip $portable -Wix $wix -ExpectedVersion $Version -Architecture $Architecture
    }
    Copy-Item -LiteralPath "$work\Qiju.msi" -Destination $output -Force
    Copy-Item -LiteralPath "$PSScriptRoot\安装版使用说明.txt" -Destination (Join-Path $root 'release\栖居房屋管理系统-安装版使用说明.txt') -Force
    Get-Item -LiteralPath $output | Select-Object FullName,Length
} finally { Pop-Location }
