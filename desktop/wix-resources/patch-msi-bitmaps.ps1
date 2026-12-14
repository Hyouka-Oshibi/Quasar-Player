param(
    [Parameter(Mandatory=$true)][string]$MsiPath,
    [Parameter(Mandatory=$true)][string]$DialogBmp,
    [Parameter(Mandatory=$true)][string]$BannerBmp
)

$ErrorActionPreference = "Stop"
$msiFull = (Resolve-Path $MsiPath).Path
$dialogFull = (Resolve-Path $DialogBmp).Path
$bannerFull = (Resolve-Path $BannerBmp).Path

$installer = New-Object -ComObject WindowsInstaller.Installer
$db = $installer.GetType().InvokeMember("OpenDatabase", "InvokeMethod", $null, $installer, ([object[]]@($msiFull, 1)))

function Invoke-MsiNonQuery([string]$sql) {
    $view = $db.GetType().InvokeMember("OpenView", "InvokeMethod", $null, $db, ([object[]]@($sql)))
    try {
        $view.GetType().InvokeMember("Execute", "InvokeMethod", $null, $view, $null) | Out-Null
    } finally {
        $view.GetType().InvokeMember("Close", "InvokeMethod", $null, $view, $null) | Out-Null
    }
}

function Get-MsiRows([string]$sql, [int]$colCount) {
    $rows = New-Object System.Collections.ArrayList
    $view = $db.GetType().InvokeMember("OpenView", "InvokeMethod", $null, $db, ([object[]]@($sql)))
    try {
        $view.GetType().InvokeMember("Execute", "InvokeMethod", $null, $view, $null) | Out-Null
        while ($true) {
            $rec = $view.GetType().InvokeMember("Fetch", "InvokeMethod", $null, $view, $null)
            if ($null -eq $rec) { break }
            $vals = New-Object string[] $colCount
            for ($i = 1; $i -le $colCount; $i++) {
                $vals[$i - 1] = [string]$rec.GetType().InvokeMember("StringData", "GetProperty", $null, $rec, ([object[]]@($i)))
            }
            [void]$rows.Add($vals)
        }
    } finally {
        $view.GetType().InvokeMember("Close", "InvokeMethod", $null, $view, $null) | Out-Null
    }
    return ,$rows
}

function Update-MsiBinary([string]$name, [string]$filePath) {
    $rec = $installer.GetType().InvokeMember("CreateRecord", "InvokeMethod", $null, $installer, ([object[]]@(2)))
    $rec.GetType().InvokeMember("SetStream", "InvokeMethod", $null, $rec, ([object[]]@(1, $filePath)))
    $rec.GetType().InvokeMember("StringData", "SetProperty", $null, $rec, ([object[]]@(2, $name)))

    $view = $db.GetType().InvokeMember("OpenView", "InvokeMethod", $null, $db, ([object[]]@("UPDATE Binary SET Data = ? WHERE Name = ?")))
    try {
        $view.GetType().InvokeMember("Execute", "InvokeMethod", $null, $view, ([object[]]@($rec))) | Out-Null
    } finally {
        $view.GetType().InvokeMember("Close", "InvokeMethod", $null, $view, $null) | Out-Null
    }
}

# 1. Patch Quasar cosmic installer bitmaps
Update-MsiBinary "WixUI_Bmp_Dialog" $dialogFull
Update-MsiBinary "WixUI_Bmp_Banner" $bannerFull

# 2. Ensure custom upgrade properties are listed in SecureCustomProperties
$secRows = Get-MsiRows "SELECT Value FROM Property WHERE Property = 'SecureCustomProperties'" 1
if ($secRows.Count -gt 0) {
    $props = @(([string]$secRows[0][0] -split ';') | Where-Object { $_ -ne '' })
    foreach ($p in @('QUASAR_PREV_INSTALLDIR', 'QUASAR_APP_UPDATE')) {
        if ($props -notcontains $p) { $props += $p }
    }
    $merged = ($props -join ';')
    Invoke-MsiNonQuery "UPDATE Property SET Value = '$merged' WHERE Property = 'SecureCustomProperties'"
}

# 3. Persist INSTALLDIR in a version-independent HKCU registry key and restore it on upgrade
$installDirComps = Get-MsiRows "SELECT Component FROM Component WHERE Directory_ = 'INSTALLDIR'" 1
$targetComp = $null
foreach ($row in $installDirComps) {
    if ($row[0] -like 'crm_rf*') { $targetComp = $row[0]; break }
}
if (-not $targetComp -and $installDirComps.Count -gt 0) {
    $targetComp = $installDirComps[0][0]
}

if ($targetComp) {
    Invoke-MsiNonQuery "DELETE FROM Registry WHERE Registry = 'regQuasarInstallDir'"
    Invoke-MsiNonQuery ('INSERT INTO `Registry` (`Registry`, `Root`, `Key`, `Name`, `Value`, `Component_`) VALUES (''regQuasarInstallDir'', 1, ''Software\Hyouka-Oshibi\Quasar Player'', ''InstallDir'', ''[INSTALLDIR]'', ''' + $targetComp + ''')')

    Invoke-MsiNonQuery "DELETE FROM RegLocator WHERE Signature_ = 'QuasarPrevInstallDirReg'"
    Invoke-MsiNonQuery 'INSERT INTO `RegLocator` (`Signature_`, `Root`, `Key`, `Name`, `Type`) VALUES (''QuasarPrevInstallDirReg'', 1, ''Software\Hyouka-Oshibi\Quasar Player'', ''InstallDir'', 18)'

    Invoke-MsiNonQuery "DELETE FROM AppSearch WHERE Property = 'QUASAR_PREV_INSTALLDIR'"
    Invoke-MsiNonQuery "INSERT INTO AppSearch (Property, Signature_) VALUES ('QUASAR_PREV_INSTALLDIR', 'QuasarPrevInstallDirReg')"

    Invoke-MsiNonQuery "DELETE FROM CustomAction WHERE Action = 'QuasarSetPrevInstallDir'"
    Invoke-MsiNonQuery "INSERT INTO CustomAction (Action, Type, Source, Target) VALUES ('QuasarSetPrevInstallDir', 51, 'INSTALLDIR', '[QUASAR_PREV_INSTALLDIR]')"

    $restoreCond = 'JP_UPGRADABLE_FOUND AND QUASAR_PREV_INSTALLDIR AND NOT INSTALLDIR'
    Invoke-MsiNonQuery "DELETE FROM InstallUISequence WHERE Action = 'QuasarSetPrevInstallDir'"
    Invoke-MsiNonQuery "INSERT INTO InstallUISequence (Action, Condition, Sequence) VALUES ('QuasarSetPrevInstallDir', '$restoreCond', 750)"

    Invoke-MsiNonQuery "DELETE FROM InstallExecuteSequence WHERE Action = 'QuasarSetPrevInstallDir'"
    Invoke-MsiNonQuery "INSERT INTO InstallExecuteSequence (Action, Condition, Sequence) VALUES ('QuasarSetPrevInstallDir', '$restoreCond', 750)"
}

# 4. Upgrade-aware interactive wizard: when JP_UPGRADABLE_FOUND is set (existing Quasar Player detected),
#    switch WelcomeDlg & VerifyReadyDlg into Update mode and skip the fresh-install folder chooser.
Invoke-MsiNonQuery "DELETE FROM ControlCondition WHERE Dialog_ = 'WelcomeDlg' AND (Control_ = 'Description' OR Control_ = 'PatchDescription')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('WelcomeDlg', 'Description', 'Show', '(NOT Installed OR NOT PATCH) AND NOT JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('WelcomeDlg', 'Description', 'Hide', '(Installed AND PATCH) OR JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('WelcomeDlg', 'PatchDescription', 'Show', '(Installed AND PATCH) OR JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('WelcomeDlg', 'PatchDescription', 'Hide', '(NOT Installed OR NOT PATCH) AND NOT JP_UPGRADABLE_FOUND')"

Invoke-MsiNonQuery "DELETE FROM ControlEvent WHERE Dialog_ = 'WelcomeDlg' AND Control_ = 'Next'"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('WelcomeDlg', 'Next', 'NewDialog', 'LicenseAgreementDlg', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND', 1)"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('WelcomeDlg', 'Next', '[WixUI_InstallMode]', 'Update', '(Installed AND PATCH) OR JP_UPGRADABLE_FOUND', 1)"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('WelcomeDlg', 'Next', 'NewDialog', 'InstallDirDlg', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND', 6)"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('WelcomeDlg', 'Next', 'NewDialog', 'VerifyReadyDlg', '(Installed AND PATCH) OR JP_UPGRADABLE_FOUND', 7)"

Invoke-MsiNonQuery "DELETE FROM ControlCondition WHERE Dialog_ = 'VerifyReadyDlg' AND (Control_ = 'Install' OR Control_ = 'InstallNoShield' OR Control_ = 'InstallTitle' OR Control_ = 'InstallText')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'Install', 'Show', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND AND ALLUSERS')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'Install', 'Enable', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'Install', 'Default', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'InstallNoShield', 'Show', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND AND NOT ALLUSERS')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'InstallNoShield', 'Enable', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'InstallNoShield', 'Default', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'InstallTitle', 'Show', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'InstallText', 'Show', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND')"

Invoke-MsiNonQuery "DELETE FROM ControlCondition WHERE Dialog_ = 'VerifyReadyDlg' AND Action = 'Default' AND (Control_ = 'Update' OR Control_ = 'UpdateNoShield')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'Update', 'Default', 'WixUI_InstallMode = ""Update"" AND ALLUSERS')"
Invoke-MsiNonQuery "INSERT INTO ControlCondition (Dialog_, Control_, Action, Condition) VALUES ('VerifyReadyDlg', 'UpdateNoShield', 'Default', 'WixUI_InstallMode = ""Update"" AND NOT ALLUSERS')"

Invoke-MsiNonQuery "DELETE FROM ControlEvent WHERE Dialog_ = 'VerifyReadyDlg' AND Control_ = 'Back'"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('VerifyReadyDlg', 'Back', 'NewDialog', 'InstallDirDlg', 'NOT Installed AND NOT JP_UPGRADABLE_FOUND', 1)"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('VerifyReadyDlg', 'Back', 'NewDialog', 'WelcomeDlg', '(Installed AND PATCH) OR JP_UPGRADABLE_FOUND', 2)"
Invoke-MsiNonQuery "INSERT INTO ControlEvent (Dialog_, Control_, Event, Argument, Condition, Ordering) VALUES ('VerifyReadyDlg', 'Back', 'NewDialog', 'MaintenanceTypeDlg', 'Installed AND NOT PATCH', 2)"

Invoke-MsiNonQuery "UPDATE Control SET Text = 'Click Update to update [ProductName] to version [ProductVersion] in [INSTALLDIR]. Click Cancel to exit the wizard.' WHERE Dialog_ = 'VerifyReadyDlg' AND Control = 'UpdateText'"

$db.GetType().InvokeMember("Commit", "InvokeMethod", $null, $db, $null)
Write-Output "Patched MSI bitmaps and upgrade detection in $msiFull"
