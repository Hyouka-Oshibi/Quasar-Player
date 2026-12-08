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
$db = $installer.GetType().InvokeMember("OpenDatabase", "InvokeMethod", $null, $installer, @($msiFull, 1))

function Update-MsiBinary([string]$name, [string]$filePath) {
    $rec = $installer.GetType().InvokeMember("CreateRecord", "InvokeMethod", $null, $installer, @(2))
    $rec.GetType().InvokeMember("SetStream", "InvokeMethod", $null, $rec, @(1, $filePath))
    $rec.GetType().InvokeMember("StringData", "SetProperty", $null, $rec, @(2, $name))

    $view = $db.GetType().InvokeMember("OpenView", "InvokeMethod", $null, $db, @("UPDATE Binary SET Data = ? WHERE Name = ?"))
    $view.GetType().InvokeMember("Execute", "InvokeMethod", $null, $view, @($rec))
    $view.GetType().InvokeMember("Close", "InvokeMethod", $null, $view, $null)
}

Update-MsiBinary "WixUI_Bmp_Dialog" $dialogFull
Update-MsiBinary "WixUI_Bmp_Banner" $bannerFull

$db.GetType().InvokeMember("Commit", "InvokeMethod", $null, $db, $null)
Write-Output "Patched MSI bitmaps in $msiFull"
