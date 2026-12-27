[CmdletBinding()]
param(
    [string]$LicenseRepo = (Join-Path (Split-Path -Parent $PSScriptRoot) 'zpbLicense'),
    [string]$PublicKeyDir = (Join-Path $HOME '.zpb\issuer'),
    [switch]$SkipInstall,
    [switch]$Offline,
    [switch]$WithInstaller,
    [string]$InstallerVersion = '1.1.4',
    [switch]$PreviewOnly,
    [switch]$ReleaseOnly
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
. "$LicenseRepo\scripts\Tools.ps1"
$wrapper = Join-Path $LicenseRepo 'mvnw.cmd'
$mavenArgs = @('-q')
if ($Offline) { $mavenArgs += '-o' }
if (!$SkipInstall) {
    & $wrapper @mavenArgs -f "$LicenseRepo\pom.xml" -pl license-client-java -am install
    if ($LASTEXITCODE) { throw 'License SDK build failed.' }
    npm.cmd ci --prefix web --no-fund --no-audit
    if ($LASTEXITCODE) { throw 'Web dependencies failed.' }
}
npm.cmd --prefix web run lint
if ($LASTEXITCODE) { throw 'Web lint or formatting failed.' }
& "$PSScriptRoot\scripts\Format-CSharp.ps1" -IfAvailable
& "$PSScriptRoot\desktop\Build.ps1"
if (!(Test-Path .tools/runtime/bin/java.exe)) {
    New-Item -ItemType Directory -Path .tools -Force | Out-Null
    $modules = 'java.se,jdk.accessibility,jdk.charsets,jdk.crypto.ec,jdk.crypto.mscapi,jdk.jfr,jdk.localedata,jdk.management,jdk.naming.dns,jdk.net,jdk.security.auth,jdk.unsupported,jdk.unsupported.desktop,jdk.zipfs'
    & "$env:JAVA_HOME\bin\jlink.exe" --add-modules $modules --output .tools/runtime --strip-debug --compress=zip-6 --no-header-files --no-man-pages
    if ($LASTEXITCODE) { throw 'Creating Java runtime failed.' }
}
if (!$ReleaseOnly) {
    if (Get-ChildItem .demo -Filter 'preview-*.pid' -File -ErrorAction SilentlyContinue) {
        throw 'Stop the preview via Demo.ps1 -Stop before updating.'
    }
    node demo/prepare.mjs
    if ($LASTEXITCODE) { throw 'Preview key generation failed.' }
    npm.cmd --prefix web run build -- --mode demo
    if ($LASTEXITCODE) { throw 'Preview UI build failed.' }
    & $wrapper @mavenArgs -f server/pom.xml clean package '-DskipTests' '-Dhouse.mode=demo' "-Dhouse.keys=$PSScriptRoot\.demo\keys"
    if ($LASTEXITCODE) { throw 'Preview server build failed.' }
    Copy-Item server/target/server.jar .demo/demo.jar -Force
}
if (!$PreviewOnly) {
    $public = Join-Path $PublicKeyDir 'main.pub.pem'
    if (!(Test-Path -LiteralPath $public -PathType Leaf)) { throw 'Missing main.pub.pem. Set -PublicKeyDir.' }
    if ((Test-Path .demo/keys/main.pub.pem) -and (Get-FileHash $public).Hash -eq (Get-FileHash .demo/keys/main.pub.pem).Hash) {
        throw 'Preview keys are not allowed in production.'
    }
    npm.cmd --prefix web run build
    if ($LASTEXITCODE) { throw 'Web UI build failed.' }
    if (Select-String -Path web/dist/assets/*.js -SimpleMatch 'House2027' -Quiet) { throw 'Preview login included in production.' }
    & $wrapper @mavenArgs -f server/pom.xml clean verify '-Dhouse.mode=prod' "-Dhouse.keys=$PublicKeyDir"
    if ($LASTEXITCODE) { throw 'Production server build or tests failed.' }
    & "$PSScriptRoot\Package.ps1" -PublicKey $public -InstallerBuild:$WithInstaller
    if ($WithInstaller) {
        & "$PSScriptRoot\installer\Build.ps1" -PublicKey $public -Version $InstallerVersion -Offline:$Offline -ValidationZip "$PSScriptRoot\.tools\msi-build\HouseServer-Windows-x64.zip"
    }
}
