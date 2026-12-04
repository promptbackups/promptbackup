<#
.SYNOPSIS
    Stops and removes the "PromptBackup" Windows service. Files stay unless -RemoveFiles is given.
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File windows-service\uninstall.ps1 -RemoveFiles
#>
[CmdletBinding()]
param(
    [string]$InstallDir = (Join-Path $env:ProgramData 'PromptBackup'),
    [switch]$RemoveFiles
)
$ErrorActionPreference = 'Stop'
$ServiceId = 'PromptBackup'

$principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$PSCommandPath`"", '-InstallDir', "`"$InstallDir`"")
    if ($RemoveFiles) { $argList += '-RemoveFiles' }
    $proc = Start-Process -FilePath 'powershell.exe' -Verb RunAs -ArgumentList $argList -Wait -PassThru
    exit $proc.ExitCode
}

$service = Get-Service -Name $ServiceId -ErrorAction SilentlyContinue
if ($service) {
    if ($service.Status -ne 'Stopped') {
        Stop-Service -Name $ServiceId -Force
        (Get-Service $ServiceId).WaitForStatus('Stopped', '00:00:30')
    }
    $ErrorActionPreference = 'Continue'   # WinSW may write to stderr; don't let PowerShell 5.1 abort on it
    & (Join-Path $InstallDir "$ServiceId.exe") uninstall 2>&1 | ForEach-Object { "$_" } | Out-Host
    $ErrorActionPreference = 'Stop'
    Write-Host 'Service removed.'
} else {
    Write-Host 'Service is not installed.'
}
if ($RemoveFiles -and (Test-Path $InstallDir)) {
    Remove-Item -Recurse -Force $InstallDir
    Write-Host "Removed $InstallDir"
}
