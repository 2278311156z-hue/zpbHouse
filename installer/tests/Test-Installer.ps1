[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Msi,
    [string]$Zip,
    [string]$Wix,
    [string]$ExpectedVersion
)
# Only inspect a locally built package. Do not install it, run custom actions or start a service.
$ErrorActionPreference = 'Stop'
if (!$Zip) {
    $Zip = Join-Path $PSScriptRoot '..\..\.tools\msi-build\HouseServer-Windows-x64.zip'
    if (!(Test-Path -LiteralPath $Zip)) { $Zip = Join-Path $PSScriptRoot '..\..\release\HouseServer-Windows-x64.zip' }
}
if (!$Wix) { $Wix = Join-Path $PSScriptRoot '..\..\.tools\wix314' }
$Msi = (Resolve-Path -LiteralPath $Msi).Path
$Zip = (Resolve-Path -LiteralPath $Zip).Path
$Wix = (Resolve-Path -LiteralPath $Wix).Path
Add-Type -Path (Join-Path $Wix 'Microsoft.Deployment.WindowsInstaller.dll')
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Read-MsiTable([string]$Table) {
    if (!$db.Tables.Contains($Table)) { return }
    $view = $db.OpenView("SELECT * FROM $Table")
    try {
        $view.Execute()
        $columns = $view.Columns
        while ($row = $view.Fetch()) {
            try {
                $result = @{}
                for ($i=0; $i -lt $columns.Count; $i++) {
                    $result[$columns[$i].Name] = $row[$i+1]
                }
                [pscustomobject]$result
            } finally { $row.Dispose() }
        }
    } finally { $view.Dispose() }
}

function Get-LongName([string]$Name) { ($Name.Split(':')[0]).Split('|')[-1] }

$db = [Microsoft.Deployment.WindowsInstaller.Database]::new($Msi,
    [Microsoft.Deployment.WindowsInstaller.DatabaseOpenMode]::ReadOnly)
try {
    $props = @{}
    foreach ($row in Read-MsiTable Property) { $props[$row.Property] = $row.Value }
    if ($ExpectedVersion -and $props.ProductVersion -ne $ExpectedVersion) {
        throw "Expected internal version $ExpectedVersion, found $($props.ProductVersion)."
    }
    $controls = @{}
    foreach ($row in Read-MsiTable Control) { $controls[$row.Dialog_ + '/' + $row.Control] = $row }
    if ($props.ProductLanguage -ne '2052' -or $props.ProductName -notlike '*栖居*' -or
        $props.ALLUSERS -ne '1' -or $controls['WelcomeDlg/Title'].Text -notmatch '安装栖居') {
        throw 'Expected a Chinese, machine-wide installer.'
    }
    foreach ($row in Read-MsiTable ControlEvent) {
        $key = $row.Dialog_ + '/' + $row.Control_
        if (!$controls.ContainsKey($key)) { throw "Missing wizard control: $key" }
    }

    $messages = @{}
    foreach ($row in Read-MsiTable ActionText) { $messages[$row.Action] = $row }
    foreach ($action in 'StopServices','DeleteServices','InstallServices','ConfigureRecovery','RecoverOnError','StartServices') {
        $message = $messages[$action]
        if ($message.Description -notmatch '栖居服务' -or $message.Description -match '\[|服务.*服务' -or $message.Template) {
            throw "Expected a single localized service progress message for $action."
        }
    }
    $label = $controls['ProgressDlg/StatusLabel']
    $text = $controls['ProgressDlg/ActionText']
    $bar = $controls['ProgressDlg/ProgressBar']
    if ($label.Height -lt 16 -or $text.Height -lt 16 -or $label.X + $label.Width -gt $text.X -or
        $label.Y + $label.Height -ge $bar.Y -or $text.Y + $text.Height -ge $bar.Y) {
        throw 'Progress text needs room for Chinese characters above the progress bar.'
    }

    $service = @(Read-MsiTable ServiceInstall)
    $control = @(Read-MsiTable ServiceControl)
    if ($service.Count -ne 1 -or $service[0].Name -ne 'QijuHouseServer' -or
        $service[0].StartType -ne 2 -or $service[0].StartName -ne 'NT AUTHORITY\LocalService' -or
        $service[0].ServiceType -ne 16 -or $control.Count -ne 1 -or $control[0].Name -ne $service[0].Name -or
        ($control[0].Event -band 0xA3) -ne 0xA3 -or $control[0].Wait -ne 1) {
        throw 'Expected automatic LocalService startup, stop on upgrade, stop and delete on uninstall.'
    }

    $sequence = @{}
    $conditions = @{}
    foreach ($row in Read-MsiTable InstallExecuteSequence) {
        $sequence[$row.Action] = $row.Sequence
        $conditions[$row.Action] = $row.Condition
    }
    $custom = @{}
    foreach ($row in Read-MsiTable CustomAction) { $custom[$row.Action] = $row }
    $recovery = [ordered]@{
        ConfigureRecovery = '"[System64Folder]sc.exe" failure QijuHouseServer reset= 86400 actions= restart/5000/restart/15000/restart/60000'
        RecoverOnError    = '"[System64Folder]sc.exe" failureflag QijuHouseServer 1'
    }
    $previous = $sequence.InstallServices
    foreach ($action in $recovery.Keys) {
        # Type 51 supplies CustomActionData. 0xC01 is a checked, deferred DLL action with no impersonation.
        $setter = $custom["Set$action"]
        $run = $custom[$action]
        if ($setter.Type -ne 51 -or $setter.Source -cne $action -or $setter.Target -cne $recovery[$action] -or
            $run.Type -ne 0xC01 -or $run.Source -cne 'WixCA' -or $run.Target -cne 'WixQuietExec64' -or
            $conditions[$action] -cne ('$' + $service[0].Component_ + '=3') -or
            !($previous -lt $sequence["Set$action"] -and $sequence["Set$action"] -lt $sequence[$action] -and
              $sequence[$action] -lt $sequence.StartServices)) {
            throw "Invalid Windows service recovery command, execution mode or timing: $action."
        }
        $previous = $sequence[$action]
    }
    $upgrade = @(Read-MsiTable Upgrade | Where-Object UpgradeCode -eq $props.UpgradeCode)
    if ($props.UpgradeCode -ne '{14FE9063-B857-47BD-948E-A42CD7EC7D6C}' -or
        !($upgrade | Where-Object { $_.ActionProperty -eq 'WIX_UPGRADE_DETECTED' -and $_.VersionMax -eq $props.ProductVersion }) -or
        !($upgrade | Where-Object { $_.ActionProperty -eq 'WIX_DOWNGRADE_DETECTED' -and $_.VersionMin -eq $props.ProductVersion }) -or
        !($sequence.InstallInitialize -lt $sequence.RemoveExistingProducts -and
          $sequence.RemoveExistingProducts -lt $sequence.InstallFiles -and $sequence.StartServices -gt $sequence.InstallFiles)) {
        throw 'Missing upgrade detection or transactional replacement.'
    }

    $components = @{}
    foreach ($row in Read-MsiTable Component) { $components[$row.Component] = $row }
    $directories = @{}
    foreach ($row in Read-MsiTable Directory) { $directories[$row.Directory] = $row }
    $acl = Read-MsiTable MsiLockPermissionsEx | Where-Object {
        $_.Table -eq 'CreateFolder' -and $_.LockObject -eq 'HouseData' -and $_.SDDLText -like '*;;;LS)*'
    }
    if (!$acl -or $components[$service[0].Component_].KeyPath -ne 'HostExe' -or
        $directories.HouseData.Directory_Parent -ne 'CommonAppDataFolder' -or
        (Get-LongName $directories.HouseData.DefaultDir) -ne 'QijuHouse' -or
        $components.PersistentStorage.Directory_ -ne 'HouseData' -or
        !($components.PersistentStorage.Attributes -band 16) -or
        (Read-MsiTable RemoveFile | Where-Object { $_.FileName -or $_.DirProperty -ne 'HouseMenu' })) {
        throw 'Check service executable, permanent data directory and uninstall cleanup rules.'
    }
    $links = @(Read-MsiTable Shortcut)
    foreach ($dir in 'DesktopFolder','HouseMenu') {
        # An advertised shortcut targets a feature; the executable comes from its component key path.
        $items = $links | Where-Object { $_.Directory_ -eq $dir -and $_.Target -eq 'Complete' }
        if (!($items | Where-Object { $components[$_.Component_].KeyPath -eq 'ConsoleExe' -and
                                      (Get-LongName $_.Name) -eq '栖居管理服务端' }) -or
            !($items | Where-Object { $components[$_.Component_].KeyPath -eq 'ClientExe' -and
                                      (Get-LongName $_.Name) -eq '栖居管理系统' -and
                                      $_.Arguments -eq 'http://127.0.0.1:9280/' })) {
            throw "Incomplete shortcuts in $dir."
        }
    }

    # Resolve the real destination of each cabinet file, including the JRE subfolders.
    $files = @{}
    foreach ($row in Read-MsiTable File) {
        $dir = $components[$row.Component_].Directory_
        $path = Get-LongName $row.FileName
        $depth = 0
        while ($dir -ne 'HouseRoot') {
            if (!$dir -or ++$depth -gt $directories.Count) { throw "File outside HouseRoot: $path" }
            $path = (Get-LongName $directories[$dir].DefaultDir) + '/' + $path
            $dir = $directories[$dir].Directory_Parent
        }
        if ($files.ContainsKey($path)) { throw "Duplicate destination: $path" }
        $files[$path] = $row.File
    }
    if ($files['Qiju.Service.exe'] -ne 'HostExe' -or $files['栖居管理服务端.exe'] -ne 'ConsoleExe' -or
        $files['client/栖居管理系统.exe'] -ne 'ClientExe') { throw 'Unexpected launcher target.' }
} finally { $db.Dispose() }

# Windows Installer's read-only session skips registration and never runs the execute sequence.
$ui = [Microsoft.Deployment.WindowsInstaller.Installer]::SetInternalUI([Microsoft.Deployment.WindowsInstaller.InstallUIOptions]::Silent)
try {
    $session = [Microsoft.Deployment.WindowsInstaller.Installer]::OpenPackage($Msi, $true)
    try {
        $session.DoAction('AppSearch')
        $session['PORTABLEDB'] = ''
        $session['MACHINEDB'] = ''
        $session['FRAMEWORK'] = '#528040'
        $conditions = $session.Database.ExecuteStringQuery('SELECT `Condition` FROM `LaunchCondition`')
        foreach ($condition in $conditions) {
            if (!$session.EvaluateCondition($condition)) { throw "Fresh setup blocked: $condition" }
        }
        $guard = $conditions | Where-Object { $_ -match 'PORTABLEDB' }
        $session['PORTABLEDB'] = 'old'
        if (!$guard -or $session.EvaluateCondition($guard)) { throw 'Portable data was not detected.' }
        $session['MACHINEDB'] = 'migrated'
        if (!$session.EvaluateCondition($guard)) { throw 'Migrated data should allow setup.' }
        $session.DoAction('CostInitialize')
        $session.DoAction('FileCost')
        $session.DoAction('CostFinalize')
        if ($session['HouseRoot'] -ne (Join-Path $session['INSTALLDIR'] 'HouseServer\') -or
            $session['HouseData'] -ne (Join-Path $session['CommonAppDataFolder'] 'QijuHouse\')) {
            throw 'Unexpected program or data path.'
        }
    } finally { $session.Dispose() }
} finally { [Microsoft.Deployment.WindowsInstaller.Installer]::SetInternalUI($ui) | Out-Null }

$tools = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\.tools')).Path
$stage = Join-Path $tools ('msi-check-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $stage
try {
    # Read UI tables directly above. Only use dark for cabinet extraction.
    & (Join-Path $Wix 'dark.exe') -nologo -sui -x $stage -o "$stage\product.wxs" $Msi
    if ($LASTEXITCODE) { throw 'Cannot extract MSI cabinets.' }
    $app = Join-Path $stage 'File'
    $archive = [IO.Compression.ZipFile]::OpenRead($Zip)
    $checked = 0
    try {
        foreach ($entry in $archive.Entries) {
            if (!$entry.Name) { continue }
            $path = $entry.FullName -replace '^HouseServer/', ''
            if (!$files.ContainsKey($path)) { throw "Missing MSI file: $path" }
            $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $app $files[$path])).Hash
            $stream = $entry.Open()
            try { $expected = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash }
            finally { $stream.Dispose() }
            if ($path -eq '栖居管理服务端.exe') {
                if ($actual -eq $expected) { throw 'MSI contains the portable console.' }
            } elseif ($actual -ne $expected) { throw "Payload mismatch: $path" }
            $files.Remove($path)
            $checked++
        }
    } finally { $archive.Dispose() }
    if ($files.Count -ne 1 -or !(Test-Path -LiteralPath (Join-Path $app 'HostExe') -PathType Leaf)) {
        throw "Unexpected MSI-only payload: $($files.Keys -join ', ')"
    }
    Write-Output "MSI $($props.ProductVersion) passed: $checked ZIP paths + service host, startup, recovery, shortcuts, upgrade and retention."
} finally {
    $resolved = (Resolve-Path -LiteralPath $stage).Path
    if ((Split-Path -Parent $resolved) -eq $tools -and $resolved -eq $stage) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
