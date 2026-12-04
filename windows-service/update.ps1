<#
.SYNOPSIS
    Updates the installed PromptBackup service to the freshly built war, without administrator rights.

.DESCRIPTION
    Build first (mvn package). Stops the service, replaces prompt-store.war, starts it and waits for /actuator/health.
    install.ps1 grants the installing user these rights; if they are missing (an install from before this script
    existed), run install.ps1 once more. Only the war is replaced: after changing .env (DB_URL, DB_USERNAME,
    DB_PASSWORD), run install.ps1 again, which copies it.

.EXAMPLE
    mvn -q package -DskipTests
    powershell -ExecutionPolicy Bypass -File windows-service\update.ps1
#>
[CmdletBinding()]
param(
    [string]$InstallDir = (Join-Path $env:ProgramData 'PromptBackup'),
    [int]$Port = 18080,
    # default: the newest target\prompt-store-*.war
    [string]$War = ''
)
if (-not $War) {
    $War = Get-ChildItem (Join-Path (Split-Path $PSScriptRoot -Parent) 'target') -Filter 'prompt-store-*.war' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName
    if (-not $War) { $War = Join-Path (Split-Path $PSScriptRoot -Parent) 'target\prompt-store-<version>.war' }
}

$ErrorActionPreference = 'Stop'
$ServiceId = 'PromptBackup'
$target = Join-Path $InstallDir 'prompt-store.war'

if (-not (Test-Path $War)) { throw "No war at $War - build it first: mvn -q package -DskipTests" }
if (-not (Get-Service $ServiceId -ErrorAction SilentlyContinue)) { throw "Service $ServiceId is not installed - run install.ps1" }

try {
    Write-Host 'Stopping PromptBackup...'
    Stop-Service -Name $ServiceId
    (Get-Service $ServiceId).WaitForStatus('Stopped', [TimeSpan]::FromSeconds(60))
    Copy-Item $War $target -Force
} catch {
    Write-Error ("Update failed: $($_.Exception.Message)`n" +
        'If access was denied, run install.ps1 once (it grants your account the right to update the service).')
    try { Start-Service -Name $ServiceId } catch { }
    exit 1
}

Write-Host 'Starting PromptBackup...'
Start-Service -Name $ServiceId
for ($i = 0; $i -lt 45; $i++) {
    Start-Sleep -Seconds 2
    try {
        $health = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/actuator/health" -TimeoutSec 3
        if ($health.status -eq 'UP') {
            Write-Host "Updated: http://localhost:$Port is up" -ForegroundColor Green
            exit 0
        }
    } catch { }
}
Write-Warning "Started, but /actuator/health is not UP yet (the database may be unreachable - the UI shows a banner)."
Get-ChildItem (Join-Path $InstallDir 'logs') -Filter '*.out.log' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime | Select-Object -Last 1 | ForEach-Object { Get-Content $_.FullName -Tail 20 }
exit 1
