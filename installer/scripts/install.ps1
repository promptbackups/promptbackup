<#
.SYNOPSIS
    Installs (or updates) PromptBackup from this unpacked payload, without PromptBackup-Setup.exe: for PCs where the
    setup cannot run (an unsigned build with Smart App Control on) and for testing. Does what the setup does.

.DESCRIPTION
    Run it from the payload: installer\build\payload\scripts\install.ps1 (installer\build.ps1 -PayloadOnly makes it),
    or any copy of that folder. Asks for administrator rights (one UAC prompt). Steps:
      1. refuses a PromptBackup installed with the setup (update that with a newer setup) and a service of another
         installation - before anything is changed
      2. ports: -Port / -DbPort, else the ones this installation used before, else 18080 / 18432; a busy port that
         was not given is replaced by the next free one (scripts\ports.ps1, as in the setup)
      3. an update: stops this installation's services; copies the files to -AppDir
      4. Start-menu entry, and a Settings > Apps entry whose Uninstall runs scripts\uninstall.ps1
      5. scripts\setup-services.ps1: the database (first install), both services, waits until the app is healthy
      6. connects Claude Code and GitHub Copilot of the user who started this script (unless -NoIntegrations); the
         uninstaller removes only what this added (settings that were there before stay)
    Logs: %TEMP%\PromptBackup-install.log (this script, of the administrator account that ran it),
    %ProgramData%\PromptBackup\logs\setup.log (the services), %LOCALAPPDATA%\PromptBackup\setup-integrations.log.
    Run from an installed copy (<AppDir>\scripts\install.ps1) it copies nothing and only sets the services up again.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File installer\build\payload\scripts\install.ps1
    powershell -ExecutionPolicy Bypass -File installer\build\payload\scripts\install.ps1 -Port 18090 -NoIntegrations
#>
[CmdletBinding()]
param(
    [string]$AppDir = (Join-Path $env:ProgramFiles 'PromptBackup'),
    # 0 = the earlier installation's port, else the default (18080 / 18432)
    [int]$Port = 0,
    [int]$DbPort = 0,
    [switch]$NoIntegrations,
    # other names, folders and ports only to try an installation next to an existing one
    [string]$AppService = 'PromptBackup',
    [string]$DbService = 'PromptBackupDB',
    [string]$DataDir = (Join-Path $env:ProgramData 'PromptBackup'),
    # set by this script for its elevated copy: where to report the chosen app port
    [string]$ResultFile = ''
)

$ErrorActionPreference = 'Stop'
$SetupAppId = '{D38A3938-AEE1-430C-A84B-822E81BAC45A}_is1' # PromptBackup.iss AppId: an installation made by the setup
$UninstallRoot = 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall'
$payload = Split-Path $PSScriptRoot -Parent
$AppDir = [IO.Path]::GetFullPath($AppDir).TrimEnd('\')
$DataDir = [IO.Path]::GetFullPath($DataDir).TrimEnd('\')
$log = Join-Path $env:TEMP 'PromptBackup-install.log'

function Test-Admin {
    return ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
        [Security.Principal.WindowsBuiltInRole]::Administrator)
}

# Windows PowerShell 5.1 turns stderr output of native programs into errors while ErrorActionPreference is Stop.
function Invoke-Script([string]$File, [string[]]$Arguments) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -File $File @Arguments 2>&1 |
            ForEach-Object { Write-Host "  $_" }
        return $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
}

function Get-AppVersion([string]$War) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($War)
    try {
        $entry = $zip.GetEntry('WEB-INF/classes/application.properties')
        if (-not $entry) { return '' }
        $reader = New-Object IO.StreamReader($entry.Open())
        try { $text = $reader.ReadToEnd() } finally { $reader.Dispose() }
        if ($text -match '(?m)^info\.app\.version=(.+?)\s*$') { return $Matches[1] }
        return ''
    } finally {
        $zip.Dispose()
    }
}

# ---------------------------------------------------------------------------------------- the administrator part
function Install-Elevated {
    $sameFolder = $payload.TrimEnd('\') -eq $AppDir
    foreach ($required in 'prompt-store.war', 'jre\bin\java.exe', 'pgsql\bin\initdb.exe', 'service\PromptBackup.exe',
            'scripts\setup-services.ps1', 'scripts\ports.ps1', 'scripts\uninstall.ps1') {
        if (-not (Test-Path (Join-Path $payload $required))) {
            throw "$payload is not a complete PromptBackup payload ($required is missing) - build it with installer\build.ps1"
        }
    }
    Write-Host "PromptBackup install $(Get-Date -Format s): from $payload to $AppDir, data $DataDir"

    # 1. installations this script must not take over
    if ($AppService -eq 'PromptBackup' -and (Test-Path (Join-Path $UninstallRoot $SetupAppId))) {
        $where = (Get-ItemProperty (Join-Path $UninstallRoot $SetupAppId)).InstallLocation
        throw "PromptBackup was installed with PromptBackup-Setup.exe ($where). Update it with a newer setup, or uninstall it (Settings > Apps) before using this script."
    }
    $existing = Get-CimInstance Win32_Service -Filter "Name='$AppService'" -ErrorAction SilentlyContinue
    if ($existing -and $existing.PathName -notlike "*$AppDir\service\PromptBackup.exe*") {
        throw "A different PromptBackup service is already installed ($($existing.PathName)). Remove it first (as administrator: sc.exe delete $AppService), then run this again. Nothing was changed."
    }

    # 2. ports: given, else this installation's earlier ones, else the defaults
    $appPort = $Port
    $dbPort = $DbPort
    $serviceXml = Join-Path $AppDir 'service\PromptBackup.xml'
    if ($appPort -eq 0 -and (Test-Path $serviceXml)) {
        if ((Get-Content $serviceXml -Raw) -match '<env name="PORT" value="(\d+)"') { $appPort = [int]$Matches[1] }
    }
    $conf = Join-Path $DataDir 'pgdata\postgresql.conf'
    if ($dbPort -eq 0 -and (Test-Path $conf)) {
        . (Join-Path $payload 'scripts\postgresql-conf.ps1')
        $previous = (Get-PromptBackupConf (Read-PostgresConf $conf) 0).PreviousPort
        if ($previous) { $dbPort = $previous }
    }
    if ($appPort -eq 0) { $appPort = 18080 }
    if ($dbPort -eq 0) { $dbPort = 18432 }
    $portsOut = Join-Path $env:TEMP "pb-ports-$([guid]::NewGuid()).txt"
    $portArgs = @('-Resolve', '-AppPort', $appPort, '-DbPort', $dbPort, '-AppDir', $AppDir, '-Out', $portsOut)
    if ($Port) { $portArgs += '-ExplicitApp' }
    if ($DbPort) { $portArgs += '-ExplicitDb' }
    Invoke-Script (Join-Path $payload 'scripts\ports.ps1') $portArgs | Out-Null
    $decision = @{}
    if (Test-Path $portsOut) {
        foreach ($line in Get-Content $portsOut) { if ($line -match '^(\w+)=(.*)$') { $decision[$Matches[1]] = $Matches[2] } }
        Remove-Item $portsOut -Force
    }
    if ($decision['error']) { throw $decision['error'] }
    if ($decision['app']) { $appPort = [int]$decision['app'] }
    if ($decision['db']) { $dbPort = [int]$decision['db'] }
    if ($decision['note']) { Write-Host "Ports: $($decision['note'])" }
    Write-Host "Ports: app $appPort, database $dbPort"

    # 3. an update: stop this installation's services, then copy the files
    if ($existing) {
        Write-Host '== Stopping the running services (update)'
        Invoke-Script (Join-Path $payload 'scripts\remove-services.ps1') @('-AppDir', $AppDir, '-StopOnly',
            '-AppService', $AppService, '-DbService', $DbService) | Out-Null
    }
    if ($sameFolder) {
        Write-Host '== Running from the installed copy: no files to copy'
    } else {
        Write-Host "== Copying the files to $AppDir"
        & robocopy.exe $payload $AppDir /E /NFL /NDL /NJH /NJS /NP /R:2 /W:2 | Out-Null
        if ($LASTEXITCODE -ge 8) { throw "Copying the files failed (robocopy exit $LASTEXITCODE)" }
    }

    # 4. Start-menu entry (opens the app in the browser) and the Settings > Apps entry
    Set-Content -Path (Join-Path $AppDir 'PromptBackup.url') -Value "[InternetShortcut]`r`nURL=http://localhost:$appPort/" -Encoding ASCII
    $shortcut = (New-Object -ComObject WScript.Shell).CreateShortcut(
        (Join-Path $env:ProgramData "Microsoft\Windows\Start Menu\Programs\$AppService.lnk"))
    $shortcut.TargetPath = Join-Path $AppDir 'PromptBackup.url'
    $shortcut.IconLocation = Join-Path $AppDir 'PromptBackup.ico'
    $shortcut.Description = 'Open PromptBackup in your browser'
    $shortcut.Save()
    # the page's Backup copies says to open it when the service may not write to the folder chosen (as the setup's)
    $allow = (New-Object -ComObject WScript.Shell).CreateShortcut(
        (Join-Path $env:ProgramData "Microsoft\Windows\Start Menu\Programs\$AppService - Allow backup copies.lnk"))
    $allow.TargetPath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe"
    $allow.Arguments = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$AppDir\scripts\allow-backup-copies.ps1`" -Server http://localhost:$appPort"
    $allow.IconLocation = Join-Path $AppDir 'PromptBackup.ico'
    $allow.Description = 'Let PromptBackup write its backup copies to the folder you chose in Backup & restore'
    $allow.Save()
    $uninstall = "`"$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe`" -NoProfile -ExecutionPolicy Bypass " +
        "-File `"$AppDir\scripts\uninstall.ps1`" -AppDir `"$AppDir`" -DataDir `"$DataDir`" -AppService $AppService -DbService $DbService"
    $key = Join-Path $UninstallRoot "$AppService-script"
    New-Item -Path $key -Force | Out-Null
    $sizeKb = [int]((Get-ChildItem $AppDir -Recurse -File | Measure-Object Length -Sum).Sum / 1KB)
    $values = @{
        DisplayName = $AppService; DisplayVersion = (Get-AppVersion (Join-Path $AppDir 'prompt-store.war'))
        Publisher = 'PromptBackup'; InstallLocation = $AppDir; DisplayIcon = (Join-Path $AppDir 'PromptBackup.ico')
        UninstallString = $uninstall; QuietUninstallString = $uninstall; InstallDate = (Get-Date -Format yyyyMMdd)
        Comments = "Installed by scripts\install.ps1. http://localhost:$appPort"
    }
    foreach ($name in $values.Keys) { New-ItemProperty -Path $key -Name $name -Value $values[$name] -PropertyType String -Force | Out-Null }
    foreach ($name in 'NoModify', 'NoRepair') { New-ItemProperty -Path $key -Name $name -Value 1 -PropertyType DWord -Force | Out-Null }
    New-ItemProperty -Path $key -Name 'EstimatedSize' -Value $sizeKb -PropertyType DWord -Force | Out-Null

    # 5. database, services, health check (logs\setup.log in the data folder)
    Write-Host '== Setting up the database and the services'
    $code = Invoke-Script (Join-Path $AppDir 'scripts\setup-services.ps1') @('-AppDir', $AppDir, '-DataDir', $DataDir,
        '-Port', $appPort, '-DbPort', $dbPort, '-AppService', $AppService, '-DbService', $DbService)
    if ($code -ne 0) { throw "The services could not be set up - see $DataDir\logs\setup.log" }
    return $appPort
}

# ---------------------------------------------------------------------------------------- the user part
function Connect-Integrations([int]$AppPort) {
    if ($NoIntegrations) { return }
    Write-Host '== Connecting Claude Code and GitHub Copilot'
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & (Join-Path $AppDir 'jre\bin\java.exe') -jar (Join-Path $AppDir 'prompt-store.war') setup integrations `
            --server "http://localhost:$AppPort" --installer --log 2>&1 | ForEach-Object { Write-Host "  $_" }
        if ($LASTEXITCODE -ne 0) { Write-Warning "setup integrations failed (exit $LASTEXITCODE)" }
    } finally {
        $ErrorActionPreference = $previous
    }
}

if ($ResultFile) {
    # the elevated copy: administrator part only, the port goes back to the user's copy
    Start-Transcript -Path $log -Force | Out-Null
    $exitCode = 0
    try {
        $appPort = [int]@(Install-Elevated)[-1]
        Set-Content -Path $ResultFile -Value "app=$appPort" -Encoding ASCII
    } catch {
        $exitCode = 1
        Write-Host "INSTALL FAILED: $($_.Exception.Message)" -ForegroundColor Red
    } finally {
        Stop-Transcript | Out-Null
    }
    exit $exitCode
}

if (Test-Admin) {
    # started as administrator: do everything here (the integrations are for this account)
    Start-Transcript -Path $log -Force | Out-Null
    $exitCode = 0
    try {
        $appPort = [int]@(Install-Elevated)[-1]
        Connect-Integrations $appPort
        Write-Host "PromptBackup is installed: http://localhost:$appPort (uninstall: Settings > Apps > $AppService)" -ForegroundColor Green
    } catch {
        $exitCode = 1
        Write-Host "INSTALL FAILED: $($_.Exception.Message)" -ForegroundColor Red
    } finally {
        Stop-Transcript | Out-Null
    }
    exit $exitCode
}

Write-Host 'Administrator rights are needed to install the services - approve the UAC prompt...'
$resultFile = Join-Path $env:TEMP "pb-install-$([guid]::NewGuid()).txt"
$argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$PSCommandPath`"", '-AppDir', "`"$AppDir`"",
    '-DataDir', "`"$DataDir`"", '-Port', $Port, '-DbPort', $DbPort, '-AppService', $AppService, '-DbService', $DbService,
    '-ResultFile', "`"$resultFile`"")
if ($NoIntegrations) { $argList += '-NoIntegrations' }
try {
    $proc = Start-Process -FilePath "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Verb RunAs `
        -ArgumentList $argList -Wait -PassThru
} catch {
    Write-Host "Not installed: administrator rights were not granted ($($_.Exception.Message))" -ForegroundColor Red
    exit 1
}
if (Test-Path $log) { Get-Content $log | Where-Object { $_ -notmatch '^\*+$|^(Start|End) time|^Username|^RunAs User|^Configuration Name|^Machine|^Host Application|^Process ID|^PS\w+:|^BuildVersion|^CLRVersion|^WSManStackVersion|^SerializationVersion|^Windows PowerShell transcript' } }
$appPort = 0
if (Test-Path $resultFile) {
    if ((Get-Content $resultFile -Raw) -match 'app=(\d+)') { $appPort = [int]$Matches[1] }
    Remove-Item $resultFile -Force
}
if ($proc.ExitCode -ne 0 -or -not $appPort) {
    Write-Host "Not installed - see $log" -ForegroundColor Red
    exit 1
}
Connect-Integrations $appPort
Write-Host "PromptBackup is installed: http://localhost:$appPort (uninstall: Settings > Apps > $AppService)" -ForegroundColor Green
exit 0
