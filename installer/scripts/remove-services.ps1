<#
.SYNOPSIS
    Stops the PromptBackup services of this installation and (unless -StopOnly) unregisters them. Run elevated: the
    uninstaller runs it, and the setup runs it with -StopOnly before replacing program files during an update. Data
    in %ProgramData%\PromptBackup stays. Services of another installation (same name, other folder) are left alone.
#>
[CmdletBinding()]
param(
    [string]$AppDir = (Split-Path $PSScriptRoot -Parent),
    [switch]$StopOnly,
    [string]$AppService = 'PromptBackup',
    [string]$DbService = 'PromptBackupDB'
)
$ErrorActionPreference = 'Continue'
$AppDir = $AppDir.TrimEnd('\')
foreach ($name in $AppService, $DbService) { # the app first: it needs the database
    $info = Get-CimInstance Win32_Service -Filter "Name='$name'" -ErrorAction SilentlyContinue
    if (-not $info) { continue }
    if ($info.PathName -notlike "*$AppDir\*") {
        Write-Warning "$name belongs to another installation ($($info.PathName)) - left alone"
        continue
    }
    if ($info.State -ne 'Stopped') {
        Write-Host "Stopping $name"
        Stop-Service -Name $name -Force -ErrorAction SilentlyContinue
        try { (Get-Service $name).WaitForStatus('Stopped', '00:01:00') } catch { Write-Warning "$name did not stop: $_" }
    }
    if (-not $StopOnly) {
        & sc.exe delete $name 2>&1 | ForEach-Object { Write-Host "  $_" }
    }
}
exit 0
