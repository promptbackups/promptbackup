<#
.SYNOPSIS
    Uninstalls PromptBackup that scripts\install.ps1 installed: Settings > Apps > PromptBackup > Uninstall runs this.
    An installation made by PromptBackup-Setup.exe is handed to its own uninstaller (unins000.exe).

.DESCRIPTION
    1. removes the Claude Code / Copilot settings that install.ps1 added for the user who runs it - only those: settings
       that were there before stay (-KeepIntegrations keeps all)
    2. asks for administrator rights (one UAC prompt), then stops and removes both services, the Start-menu and
       Settings > Apps entries and the program folder
    The data (database, backups, logs in %ProgramData%\PromptBackup) stays, so installing again picks it up; -RemoveData
    deletes it too. Log: %TEMP%\PromptBackup-uninstall.log (of the administrator account).

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File "C:\Program Files\PromptBackup\scripts\uninstall.ps1"
    powershell -ExecutionPolicy Bypass -File "C:\Program Files\PromptBackup\scripts\uninstall.ps1" -RemoveData
#>
[CmdletBinding()]
param(
    [string]$AppDir = (Split-Path $PSScriptRoot -Parent),
    [switch]$RemoveData,
    [switch]$KeepIntegrations,
    [string]$AppService = 'PromptBackup',
    [string]$DbService = 'PromptBackupDB',
    [string]$DataDir = (Join-Path $env:ProgramData 'PromptBackup'),
    # set by this script for its elevated copy
    [switch]$Elevated
)

$ErrorActionPreference = 'Stop'
$AppDir = [IO.Path]::GetFullPath($AppDir).TrimEnd('\')
$DataDir = [IO.Path]::GetFullPath($DataDir).TrimEnd('\')
$log = Join-Path $env:TEMP 'PromptBackup-uninstall.log'

function Test-Admin {
    return ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator)
}

# Installed with the setup: its uninstaller also removes its own records.
$innoUninstaller = Join-Path $AppDir 'unins000.exe'
if (-not $Elevated -and (Test-Path $innoUninstaller)) {
    Write-Host "Installed with PromptBackup-Setup.exe: running its uninstaller ($innoUninstaller)"
    $proc = Start-Process -FilePath $innoUninstaller -Wait -PassThru
    exit $proc.ExitCode
}
# Everything in this folder gets deleted: make sure it is a PromptBackup installation.
if (-not ((Test-Path (Join-Path $AppDir 'prompt-store.war')) -or (Test-Path (Join-Path $AppDir 'service\PromptBackup.exe')))) {
    Write-Host "$AppDir is not a PromptBackup installation - nothing removed" -ForegroundColor Red
    exit 1
}

# ---------------------------------------------------------------------------------------- the user part
if (-not $Elevated -and -not $KeepIntegrations) {
    $java = Join-Path $AppDir 'jre\bin\java.exe'
    $war = Join-Path $AppDir 'prompt-store.war'
    if ((Test-Path $java) -and (Test-Path $war)) {
        Write-Host '== Claude Code and GitHub Copilot (only what the install added is removed)'
        $previous = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            & $java -jar $war setup integrations --remove --installer --log 2>&1 | ForEach-Object { Write-Host "  $_" }
        } finally {
            $ErrorActionPreference = $previous
        }
    }
}

if (-not (Test-Admin)) {
    Write-Host 'Administrator rights are needed to remove the services - approve the UAC prompt...'
    $argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$PSCommandPath`"", '-AppDir', "`"$AppDir`"",
        '-DataDir', "`"$DataDir`"", '-AppService', $AppService, '-DbService', $DbService, '-KeepIntegrations', '-Elevated')
    if ($RemoveData) { $argList += '-RemoveData' }
    try {
        $proc = Start-Process -FilePath "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Verb RunAs `
            -ArgumentList $argList -Wait -PassThru
    } catch {
        Write-Host "Not uninstalled: administrator rights were not granted ($($_.Exception.Message))" -ForegroundColor Red
        exit 1
    }
    if (Test-Path $log) { Get-Content $log | Where-Object { $_ -match '^(==|  |Removed|Kept|Uninstalled|UNINSTALL|Warning|WARNING)' } }
    exit $proc.ExitCode
}

# ---------------------------------------------------------------------------------------- the administrator part
Set-Location $env:SystemRoot # not inside the folder that is deleted
Start-Transcript -Path $log -Force | Out-Null
$exitCode = 0
try {
    Write-Host "PromptBackup uninstall $(Get-Date -Format s): $AppDir"
    $removeServices = Join-Path $AppDir 'scripts\remove-services.ps1'
    if (Test-Path $removeServices) {
        Write-Host '== Removing the services'
        $previous = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            & "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -File $removeServices `
                -AppDir $AppDir -AppService $AppService -DbService $DbService 2>&1 | ForEach-Object { Write-Host "  $_" }
        } finally {
            $ErrorActionPreference = $previous
        }
    }
    foreach ($name in $AppService, $DbService) {
        $info = Get-CimInstance Win32_Service -Filter "Name='$name'" -ErrorAction SilentlyContinue
        if ($info -and $info.PathName -like "*$AppDir\*") {
            for ($i = 0; $i -lt 30 -and (Get-Service $name -ErrorAction SilentlyContinue); $i++) { Start-Sleep -Seconds 1 }
            if (Get-Service $name -ErrorAction SilentlyContinue) { throw "Service $name is still registered - restart Windows and run this again" }
        }
    }
    # whatever still runs from the program folder (nothing, once the services stopped)
    Get-CimInstance Win32_Process | Where-Object { $_.ExecutablePath -like "$AppDir\*" } |
        ForEach-Object { Write-Host "  stopping $($_.Name) ($($_.ProcessId))"; Stop-Process -Id $_.ProcessId -Force }

    Write-Host '== Removing the Start-menu and Settings > Apps entries'
    Remove-Item (Join-Path $env:ProgramData "Microsoft\Windows\Start Menu\Programs\$AppService.lnk") -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath (Join-Path $env:ProgramData "Microsoft\Windows\Start Menu\Programs\$AppService - Allow backup copies.lnk") -Force -ErrorAction SilentlyContinue
    Remove-Item "HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\$AppService-script" -Recurse -Force -ErrorAction SilentlyContinue

    Write-Host "== Removing $AppDir"
    $removed = $false
    for ($i = 0; $i -lt 5 -and -not $removed; $i++) {
        try { Remove-Item -Recurse -Force $AppDir; $removed = $true } catch { Start-Sleep -Seconds 2 }
    }
    if (-not $removed) {
        # a file is still open (e.g. this script in an editor): delete what is left once this window has closed
        Start-Process -FilePath "$env:SystemRoot\System32\cmd.exe" -WindowStyle Hidden `
            -ArgumentList "/c ping -n 6 127.0.0.1 >nul & rmdir /s /q `"$AppDir`""
        Write-Host "  some files were in use; the rest of $AppDir is removed in a few seconds"
    }

    if ($RemoveData) {
        if ((Test-Path (Join-Path $DataDir 'pgdata')) -or (Test-Path (Join-Path $DataDir 'logs\setup.log'))) {
            Remove-Item -Recurse -Force $DataDir
            Write-Host "Removed the data: $DataDir"
        } elseif (Test-Path $DataDir) {
            Write-Warning "$DataDir does not look like PromptBackup data - kept"
        }
    } elseif (Test-Path $DataDir) {
        Write-Host "Kept the data (database, backups): $DataDir - installing again picks it up; -RemoveData deletes it"
    }
    Write-Host 'Uninstalled PromptBackup.'
} catch {
    $exitCode = 1
    Write-Host "UNINSTALL FAILED: $($_.Exception.Message)" -ForegroundColor Red
} finally {
    Stop-Transcript | Out-Null
}
exit $exitCode
