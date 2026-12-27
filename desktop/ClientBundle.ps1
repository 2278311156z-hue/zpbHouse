# The publisher key is protected for the Windows build account, outside the source and installation.
# Use separate keys for desktop updates and offline software licenses.
Add-Type -AssemblyName System.Security
Add-Type -AssemblyName System.IO.Compression
$Publisher = Join-Path $HOME '.zpb\house-publisher'
$PublicFile = Join-Path $PSScriptRoot '..\server\src\main\resources\client-key.txt'
$BuildFile = Join-Path $Cache 'client-build.txt'

function Get-HousePublisher {
    $settings = [Security.Cryptography.CspParameters]::new(24)
    $settings.Flags = [Security.Cryptography.CspProviderFlags]::CreateEphemeralKey
    $rsa = [Security.Cryptography.RSACryptoServiceProvider]::new(3072, $settings)
    $key = Join-Path $Publisher 'publisher.dpapi'
    $scope = [Security.Cryptography.DataProtectionScope]::CurrentUser
    if (Test-Path -LiteralPath $key) {
        $rsa.ImportCspBlob([Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($key), $null, $scope))
    } else {
        if (Test-Path -LiteralPath $PublicFile) { throw 'Missing the original desktop publisher key. Use the original build account.' }
        $null = New-Item -ItemType Directory -Path $Publisher -Force
        $sealed = [Security.Cryptography.ProtectedData]::Protect($rsa.ExportCspBlob($true), $null, $scope)
        $out = [IO.File]::Open($key, [IO.FileMode]::CreateNew)
        try { $out.Write($sealed, 0, $sealed.Length) } finally { $out.Dispose() }
    }
    $public = [Convert]::ToBase64String($rsa.ExportParameters($false).Modulus)
    if (!(Test-Path -LiteralPath $PublicFile)) { [IO.File]::WriteAllText($PublicFile, $public) }
    if ([IO.File]::ReadAllText($PublicFile).Trim() -cne $public) { throw 'Desktop publisher mismatch.' }
    return $rsa
}

function New-HouseClientBundle {
    param([string]$ClientDirectory, [string]$Destination)
    # Retain the stable ASCII transport ID for the signed update protocol used by older desktops.
    $files = 'HouseClient.exe','Microsoft.Web.WebView2.Core.dll','Microsoft.Web.WebView2.WinForms.dll','WebView2Loader.dll','WebView2-LICENSE.txt','WebView2-NOTICE.txt'
    $build = [IO.File]::ReadAllText($BuildFile)
    $manifest = "QIJU-HOUSE-CLIENT-1`n$build`n"
    $zip = [IO.Compression.ZipFile]::Open($destination + '.tmp-' + $build, 'Create')
    $hash = [Security.Cryptography.SHA256]::Create()
    try {
        foreach ($name in $files) {
            $actual = if ($name -eq 'HouseClient.exe') { '栖居房屋管理系统.exe' } else { $name }
            $bytes = [IO.File]::ReadAllBytes((Join-Path $ClientDirectory $actual))
            $digest = [BitConverter]::ToString($hash.ComputeHash($bytes)).Replace('-','')
            $manifest += "$name $digest`n"
            $stream = $zip.CreateEntry($name).Open()
            try { $stream.Write($bytes,0,$bytes.Length) } finally { $stream.Dispose() }
        }
        $bytes = [Text.Encoding]::ASCII.GetBytes($manifest)
        $signer = Get-HousePublisher
        try { $signature = $signer.SignData($bytes, 'SHA256') } finally { $signer.Dispose() }
        $stream = $zip.CreateEntry('manifest.txt').Open()
        try { $stream.Write($bytes,0,$bytes.Length) } finally { $stream.Dispose() }
        $stream = $zip.CreateEntry('manifest.sig').Open()
        try { $stream.Write($signature,0,$signature.Length) } finally { $stream.Dispose() }
    } finally { $zip.Dispose(); $hash.Dispose() }
    Move-Item -LiteralPath ($destination + '.tmp-' + $build) -Destination $destination -Force
}
