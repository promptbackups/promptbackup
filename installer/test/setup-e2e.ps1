<#
    End-to-end check of the Windows setup on a clean machine, run by GitHub Actions (.github/workflows/checks.yml: it
    has administrator rights and no Smart App Control). Not for a developer's PC: it installs PromptBackup for real, the
    way the Microsoft Store does, and uninstalls it again.
      0. with -Previous (an older setup): that version is installed first, and a chat and a setting of a person's own
         are saved in it; step 1 then installs this setup over it, an update as people get one
      1. silent install (/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /TASKS="") ends with exit code 0
      2. both services run as LocalService and start with Windows; the app's service runs service\PromptBackup.exe,
         depends on the database, has restart-after-failure actions that also count a stop with an error, and a SID
         of its own (NT SERVICE\PromptBackup, which "Allow backup copies" grants); only Administrators and SYSTEM may
         change the program folder
      3. the app answers on http://127.0.0.1:18080 and /actuator/info says windowsSetup, which the page needs to name
         "PromptBackup - Connect AI tools"; after an update the chat (byte for byte) and the setting are still there,
         and the app's service runs this version's service host (1.9.0 and older ran WinSW)
      4. stopping the service lets the app shut down cleanly (no forced end); it starts again
      5. when the app dies, Windows restarts the service and the app answers again
      6. silent uninstall removes both services and the program files; the data stays
    powershell -ExecutionPolicy Bypass -File installer\test\setup-e2e.ps1 [-Setup <PromptBackup-Setup-x.exe>]
        [-Previous <an older PromptBackup-Setup-x.exe>]
#>
param([string]$Setup = '', [string]$Previous = '')
$ErrorActionPreference = 'Stop'
$installer = Split-Path $PSScriptRoot -Parent
if (-not $Setup) {
    $Setup = (Get-ChildItem (Join-Path $installer 'dist') -Filter 'PromptBackup-Setup-*.exe' |
        Sort-Object LastWriteTime | Select-Object -Last 1).FullName
}
$appDir = Join-Path $env:ProgramFiles 'PromptBackup'
$dataDir = Join-Path $env:ProgramData 'PromptBackup'
$logs = Join-Path $dataDir 'logs'
$envFile = Join-Path $dataDir '.env'
$setupLog = Join-Path $env:TEMP 'PromptBackup-e2e-setup.log'
$previousLog = Join-Path $env:TEMP 'PromptBackup-e2e-previous-setup.log'
$base = 'http://127.0.0.1:18080'
$health = "$base/actuator/health"

function Pass([string]$What) { Write-Host "ok - $What" }
function Show-Logs {
    foreach ($file in @($previousLog, $setupLog) + @(Get-ChildItem $logs -File -ErrorAction SilentlyContinue | ForEach-Object FullName)) {
        if (Test-Path $file) {
            Write-Host "---- $file"
            Get-Content $file -Tail 40 | ForEach-Object { Write-Host "  $_" }
        }
    }
    & sc.exe query PromptBackup | ForEach-Object { Write-Host "  $_" }
}
function Assert([bool]$Condition, [string]$Message) {
    if (-not $Condition) {
        Write-Host "FAIL - $Message" -ForegroundColor Red
        Show-Logs
        exit 1
    }
}
function Wait-Healthy([int]$Seconds) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        try {
            if ((Invoke-RestMethod -Uri $health -TimeoutSec 5).status -eq 'UP') { return $true }
        } catch { }
        Start-Sleep -Seconds 2
    }
    return $false
}
function Get-AppService { Get-CimInstance Win32_Service -Filter "Name='PromptBackup'" }
# JSON in and out as UTF-8 bytes (Windows PowerShell 5.1 would read an answer without a charset as Latin-1)
function Invoke-Api([string]$Method, [string]$Path, $Body = $null) {
    $request = @{ Uri = "$base$Path"; Method = $Method; UseBasicParsing = $true; TimeoutSec = 30 }
    if ($null -ne $Body) {
        $request.ContentType = 'application/json; charset=utf-8'
        $request.Body = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Compress))
    }
    $answer = Invoke-WebRequest @request
    return [Text.Encoding]::UTF8.GetString($answer.RawContentStream.ToArray()) | ConvertFrom-Json
}
function Read-Log([string]$Name) {
    $file = Join-Path $logs $Name
    if (-not (Test-Path $file)) { return '' }
    $stream = [IO.File]::Open($file, 'Open', 'Read', 'ReadWrite, Delete')
    try { return (New-Object IO.StreamReader($stream)).ReadToEnd() } finally { $stream.Dispose() }
}

Assert ([bool]$Setup -and (Test-Path $Setup)) "no setup to check ($Setup)"
Write-Host "Checking $Setup"

# ---------------------------------------------------------------------- 0. an older version first (-Previous)
$keptSetting = 'E2E_KEPT=a setting of my own'
if ($Previous) {
    Assert (Test-Path $Previous) "no older setup to update from ($Previous)"
    Write-Host "Updating from $Previous"
    $older = Start-Process -FilePath $Previous -Wait -PassThru -ArgumentList @(
        '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/TASKS=""', "/LOG=`"$previousLog`"")
    Assert ($older.ExitCode -eq 0) "the older version's silent install ended with exit code $($older.ExitCode)"
    Assert (Wait-Healthy 180) 'the older version did not answer within 3 minutes'
    $keptText = "caf$([char]0xE9) $([char]::ConvertFromUtf32(0x1F600)) kept through an update"
    $kept = Invoke-Api Post '/api/prompts' @{ workspace = 'e2e-update'; prompt = $keptText; response = "answer: $keptText" }
    Assert ([bool]$kept.id) 'the older version did not save the chat'
    [IO.File]::AppendAllText($envFile, "`r`n$keptSetting`r`n")
    Pass "the older version ($((Get-Item $Previous).Name)) runs; a chat and a setting of a person's own saved in it"
}

# ---------------------------------------------------------------------- 1. silent install
$install = Start-Process -FilePath $Setup -Wait -PassThru -ArgumentList @(
    '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/TASKS=""', "/LOG=`"$setupLog`"")
Assert ($install.ExitCode -eq 0) "the silent install ended with exit code $($install.ExitCode)"
Pass $(if ($Previous) { 'silent update over the older version, exit code 0' } else { 'silent install, exit code 0' })

# ---------------------------------------------------------------------- 2. the services
$app = Get-AppService
$db = Get-CimInstance Win32_Service -Filter "Name='PromptBackupDB'"
Assert ($app -and $db) 'a service is missing'
Assert ($app.PathName -like "*$appDir\service\PromptBackup.exe*") "the app service runs $($app.PathName)"
foreach ($service in $app, $db) {
    Assert ($service.State -eq 'Running') "$($service.Name) is $($service.State)"
    Assert ($service.StartMode -eq 'Auto') "$($service.Name) starts $($service.StartMode)"
    Assert ($service.StartName -eq 'NT AUTHORITY\LocalService') "$($service.Name) runs as $($service.StartName)"
}
Assert (@((Get-Service PromptBackup).ServicesDependedOn | ForEach-Object Name) -contains 'PromptBackupDB') 'the app does not wait for the database'
$failure = (& sc.exe qfailure PromptBackup) -join "`n"
Assert ($failure -match 'RESTART\s+--\s+Delay\s+=\s+10000') "no restart after a failure: $failure"
$flag = (& sc.exe qfailureflag PromptBackup) -join "`n"
# sc.exe prints "FAILURE_ACTIONS_ON_NONCRASH_FAILURES:  TRUE" (two spaces)
Assert ($flag -match 'FAILURE_ACTIONS_ON_NONCRASH_FAILURES:\s*TRUE') "a stop with an error is not a failure: $flag"
# sc.exe prints "SERVICE_SID_TYPE:  UNRESTRICTED"; the SID itself must map (the allow step grants it by name)
$sidType = (& sc.exe qsidtype PromptBackup) -join "`n"
Assert ($sidType -match 'SERVICE_SID_TYPE:\s*UNRESTRICTED') "the app's service has no SID of its own: $sidType"
$serviceSid = (New-Object Security.Principal.NTAccount('NT SERVICE', 'PromptBackup')).Translate([Security.Principal.SecurityIdentifier]).Value
Assert ($serviceSid -match '^S-1-5-80(-\d+){5}$') "NT SERVICE\PromptBackup is $serviceSid"
# only Administrators and SYSTEM may change the program the services run (the folder, and a file deep in it)
$change = [Security.AccessControl.FileSystemRights]'WriteData, AppendData, WriteExtendedAttributes, WriteAttributes, Delete, DeleteSubdirectoriesAndFiles, ChangePermissions, TakeOwnership'
foreach ($path in $appDir, (Join-Path $appDir 'jre\bin\java.exe')) {
    $acl = Get-Acl -LiteralPath $path
    $writers = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) | Where-Object {
            $_.AccessControlType -eq 'Allow' -and ($_.FileSystemRights -band $change) -and
            @('S-1-5-32-544', 'S-1-5-18') -notcontains $_.IdentityReference.Value } |
        ForEach-Object { "$($_.IdentityReference.Value) $($_.FileSystemRights)" })
    Assert ($writers.Count -eq 0) "others may change $path`: $($writers -join '; ')"
    $owner = $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value
    Assert ($owner -eq 'S-1-5-32-544') "$path is owned by $owner, not Administrators"
}
Assert (Get-Acl -LiteralPath $appDir).AreAccessRulesProtected "the program folder still takes its permissions from $(Split-Path $appDir -Parent)"
Pass 'both services run as LocalService and start with Windows; the app runs the service host, after the database, restarts after a failure, has a SID of its own; only administrators may change the program, and own it'

# ---------------------------------------------------------------------- 3. the app answers
Assert (Wait-Healthy 180) 'the app did not answer within 3 minutes'
$page = Invoke-WebRequest -Uri 'http://127.0.0.1:18080/' -UseBasicParsing -TimeoutSec 10
Assert ($page.StatusCode -eq 200 -and $page.Content -match 'Prompt') "the start page answered $($page.StatusCode)"
Pass 'the app answers: health UP, start page 200'
$info = Invoke-Api Get '/actuator/info'
Assert ($info.windowsSetup -eq $true) "the installed app does not say the Windows setup installed it: $($info | ConvertTo-Json -Compress)"
Pass 'the installed app says the Windows setup installed it (/actuator/info windowsSetup)'
if ($Previous) {
    $again = Invoke-Api Get "/api/prompts/$($kept.id)"
    Assert ($again.prompt -ceq $keptText -and $again.response -ceq "answer: $keptText") "the chat saved before the update came back as: $($again.prompt)"
    Assert (@(Get-Content $envFile) -contains $keptSetting) 'the update dropped a setting of a person''s own from .env'
    $hostInfo = (Get-Item (Join-Path $appDir 'service\PromptBackup.exe')).VersionInfo
    Assert ($hostInfo.ProductName -eq 'PromptBackup') "the app's service still runs $($hostInfo.ProductName) $($hostInfo.FileVersion)"
    Pass "the update kept the chat (byte for byte) and the setting; the service runs PromptBackup's own host $($hostInfo.FileVersion)"
}

# ---------------------------------------------------------------------- 4. a clean stop, and a start
$watch = [Diagnostics.Stopwatch]::StartNew()
Stop-Service -Name PromptBackup
$watch.Stop()
Assert ((Get-Service PromptBackup).Status -eq 'Stopped') 'the service did not stop'
$wrapper = Read-Log 'PromptBackup.wrapper.log'
Assert ($wrapper -match 'The app has stopped \(exit code') "the host did not report the stop: $wrapper"
Assert ($wrapper -notmatch 'did not stop in time') 'the app had to be ended by force'
Assert ($watch.Elapsed.TotalSeconds -lt 15) "stopping took $([int]$watch.Elapsed.TotalSeconds) s"
$shutdown = @((Read-Log 'PromptBackup.out.log') -split "`r?`n" | Where-Object { $_ -match '(?i)shutdown' })
Write-Host "  the app's shutdown lines: $($shutdown.Count)"
$shutdown | Select-Object -Last 4 | ForEach-Object { Write-Host "    $_" }
Pass "stopping the service lets the app shut down cleanly ($([int]$watch.Elapsed.TotalSeconds) s)"
Start-Service -Name PromptBackup
Assert (Wait-Healthy 180) 'the app did not answer again after a start'
Pass 'it starts again'

# ---------------------------------------------------------------------- 5. the app dies: Windows restarts it
$hostPid = (Get-AppService).ProcessId
$java = Get-CimInstance Win32_Process -Filter "ParentProcessId=$hostPid AND Name='java.exe'"
Assert ([bool]$java) "no java.exe under the service host (process $hostPid)"
Stop-Process -Id $java.ProcessId -Force
$restarted = $false
$deadline = (Get-Date).AddSeconds(150)
while (-not $restarted -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    $current = Get-AppService
    $restarted = $current.State -eq 'Running' -and $current.ProcessId -ne $hostPid -and $current.ProcessId -ne 0
}
Assert $restarted 'Windows did not restart the service after the app died'
Assert ((Read-Log 'PromptBackup.wrapper.log') -match 'The app stopped on its own') 'the host did not report the app''s exit'
Assert (Wait-Healthy 180) 'the app did not answer after the restart'
Pass 'when the app dies, Windows restarts the service and the app answers again'

# ---------------------------------------------------------------------- 6. silent uninstall
$uninstaller = Join-Path $appDir 'unins000.exe'
Assert (Test-Path $uninstaller) "no uninstaller at $uninstaller"
$uninstall = Start-Process -FilePath $uninstaller -Wait -PassThru -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART'
Assert ($uninstall.ExitCode -eq 0) "the silent uninstall ended with exit code $($uninstall.ExitCode)"
$gone = $false
for ($i = 0; $i -lt 30 -and -not $gone; $i++) {
    Start-Sleep -Seconds 1
    $gone = -not (Get-Service PromptBackup, PromptBackupDB -ErrorAction SilentlyContinue) -and
        -not (Test-Path (Join-Path $appDir 'service\PromptBackup.exe'))
}
Assert $gone 'the services or the program files are still there'
Assert (Test-Path (Join-Path $dataDir 'pgdata')) 'the data was deleted (a silent uninstall keeps it)'
Pass 'silent uninstall: services and program files gone, data kept'
exit 0
