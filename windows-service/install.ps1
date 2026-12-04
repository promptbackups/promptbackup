<#
.SYNOPSIS
    Installs (or updates) PromptBackup as the Windows service "PromptBackup", using WinSW.

.DESCRIPTION
    Run from anywhere; asks for administrator rights (UAC) when needed. Re-running it updates an existing install:
    the service is stopped, the current war/.env are copied again and the service is re-registered and started.

    Layout (default %ProgramData%\PromptBackup):
      PromptBackup.exe / PromptBackup.xml   WinSW wrapper + its config
      prompt-store.war, .env                app + DB password (readable only by Administrators, SYSTEM, LocalService)
      logs\                                 rolling logs (readable by every user)
      backups\                              nightly exports (the installing user may read them)
    The service runs as NT AUTHORITY\LocalService, starts automatically (delayed) and restarts on failure.
    The installing user may start/stop the service and replace prompt-store.war, so later updates need no admin
    rights: windows-service\update.ps1.
    The install log goes to %TEMP%\PromptBackup-install.log (readable without admin rights).

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File windows-service\install.ps1
#>
[CmdletBinding()]
param(
    [string]$InstallDir = (Join-Path $env:ProgramData 'PromptBackup'),
    [int]$Port = 18080,
    [string]$Java = '',
    [string]$LogFile = (Join-Path $env:TEMP 'PromptBackup-install.log'),
    # The user who may update the service later without admin rights (default: whoever runs this script).
    [string]$GrantSid = '',
    [switch]$Elevated
)

$ErrorActionPreference = 'Stop'
$ServiceId = 'PromptBackup'
$WinSwUrl = 'https://github.com/winsw/winsw/releases/download/v2.12.0/WinSW.NET461.exe'
# GitHub publishes no checksum for this release; this is the SHA-256 of the copy downloaded on 2026-11-22.
$WinSwSha256 = 'B5066B7BBDFBA1293E5D15CDA3CAAEA88FBEAB35BD5B38C41C913D492AADFC4F'

$scriptDir = $PSScriptRoot
$project = Split-Path $scriptDir -Parent
# the newest build, whatever its version
$war = Get-ChildItem (Join-Path $project 'target') -Filter 'prompt-store-*.war' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName
if (-not $war) { $war = Join-Path $project 'target\prompt-store-<version>.war' }
$envFile = Join-Path $project '.env'

# Windows PowerShell 5.1 turns anything a native program writes to stderr (java -version always does) into a
# terminating error while $ErrorActionPreference = 'Stop'; run native commands through this helper instead.
function Invoke-Native([scriptblock]$Command) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = @(& $Command 2>&1 | ForEach-Object { "$_" })
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    return [pscustomobject]@{ Output = $output; ExitCode = $code }
}

function Test-Admin {
    $principal = [Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

if (-not (Test-Admin)) {
    Write-Host 'Administrator rights are needed to install a service - approve the UAC prompt...'
    $argList = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$PSCommandPath`"",
        '-InstallDir', "`"$InstallDir`"", '-Port', $Port, '-LogFile', "`"$LogFile`"", '-Elevated',
        '-GrantSid', [Security.Principal.WindowsIdentity]::GetCurrent().User.Value)
    if ($Java) { $argList += @('-Java', "`"$Java`"") }
    $proc = Start-Process -FilePath 'powershell.exe' -Verb RunAs -ArgumentList $argList -Wait -PassThru
    if (Test-Path $LogFile -ErrorAction SilentlyContinue) { Get-Content $LogFile -Tail 40 }
    exit $proc.ExitCode
}

if (-not $GrantSid) { $GrantSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value }
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
Start-Transcript -Path $LogFile -Force | Out-Null
$exitCode = 0
try {
    # ---------------------------------------------------------------- prerequisites
    if (-not (Test-Path $war)) { throw "Build the app first (mvn package): $war not found" }
    if (-not (Test-Path $envFile)) { throw ".env with DB_URL and DB_PASSWORD not found: $envFile" }
    # without DB_URL the app looks for the installer's own database on 127.0.0.1:18432, which a dev PC doesn't have
    if (-not (Select-String -Path $envFile -Pattern '^\s*DB_URL\s*=\s*\S' -Quiet)) {
        throw ".env has no DB_URL. Add the database address, like DB_URL=jdbc:postgresql://<host>:<port>/promptstore, then run install.ps1 again: $envFile"
    }
    if (-not $Java) { $Java = (Get-Command java -ErrorAction Stop).Source }
    $javaVersion = (Invoke-Native { & $Java -version }).Output | Select-Object -First 1
    if ($javaVersion -notmatch '"(2[1-9]|[3-9]\d)') { throw "Java 21+ required, found: $javaVersion ($Java)" }
    Write-Host "Java: $Java ($javaVersion)"

    $exe = Join-Path $InstallDir "$ServiceId.exe"
    $existing = Get-Service -Name $ServiceId -ErrorAction SilentlyContinue
    if ($existing) {
        Write-Host "Updating existing service ($($existing.Status))"
        if ($existing.Status -ne 'Stopped') { Stop-Service -Name $ServiceId -Force; (Get-Service $ServiceId).WaitForStatus('Stopped', '00:00:30') }
        (Invoke-Native { & $exe uninstall }).Output | Out-Host
        Start-Sleep -Seconds 2
    }

    $listener = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) {
        $owner = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)"
        throw "Port $Port is already in use by PID $($listener.OwningProcess) ($($owner.Name)). Stop it first (e.g. a 'java -jar' started by hand)."
    }

    # Files from an earlier run may be locked down (or left unwritable by an older version of this script):
    # let Administrators take them back and reset them to inherited permissions before overwriting.
    $owned = Invoke-Native { takeown /F $InstallDir /A /R /D Y }
    Write-Host "takeown exit $($owned.ExitCode): $(($owned.Output | Select-Object -Last 3) -join ' | ')"
    if ($owned.ExitCode -ne 0) { throw "takeown failed: $($owned.Output -join ' ')" }
    $reset = Invoke-Native { icacls $InstallDir /reset /T /C }
    Write-Host "icacls /reset exit $($reset.ExitCode): $(($reset.Output | Select-Object -Last 2) -join ' | ')"
    if ($reset.ExitCode -ne 0) { throw "icacls /reset failed: $($reset.Output -join ' ')" }

    # ---------------------------------------------------------------- WinSW wrapper (hash-pinned)
    $winsw = Join-Path $scriptDir 'WinSW.NET461.exe'
    if (-not (Test-Path $winsw)) {
        Write-Host "Downloading WinSW from $WinSwUrl"
        Invoke-WebRequest -Uri $WinSwUrl -OutFile $winsw -UseBasicParsing
    }
    $hash = (Get-FileHash $winsw -Algorithm SHA256).Hash
    if ($hash -ne $WinSwSha256) { throw "WinSW checksum mismatch: $hash (expected $WinSwSha256) - not installing" }
    if (Test-Path $exe) {
        Write-Host "existing wrapper: $((Get-Item $exe -Force).Attributes) | $(((Invoke-Native { icacls $exe }).Output | Select-Object -First 4) -join ' ')"
    }
    try {
        Copy-Item $winsw $exe -Force
    } catch {
        Write-Warning "Overwrite failed ($($_.Exception.Message)); removing the old wrapper and copying again"
        Remove-Item $exe -Force
        Copy-Item $winsw $exe -Force
    }

    # ---------------------------------------------------------------- app files
    Copy-Item $war (Join-Path $InstallDir 'prompt-store.war') -Force
    Copy-Item $envFile (Join-Path $InstallDir '.env') -Force
    $logs = Join-Path $InstallDir 'logs'
    New-Item -ItemType Directory -Force -Path $logs | Out-Null
    $backups = Join-Path $InstallDir 'backups'
    New-Item -ItemType Directory -Force -Path $backups | Out-Null

    $xml = @"
<service>
  <id>$ServiceId</id>
  <name>PromptBackup</name>
  <description>PromptBackup: verbatim backup and search of AI chat prompts/responses. UI http://localhost:$Port, MCP /mcp and /sse.</description>
  <executable>$([Security.SecurityElement]::Escape($Java))</executable>
  <arguments>-Xms64m -Xmx512m -jar "%BASE%\prompt-store.war"</arguments>
  <workingdirectory>%BASE%</workingdirectory>
  <env name="PORT" value="$Port"/>
  <startmode>Automatic</startmode>
  <delayedAutoStart/>
  <onfailure action="restart" delay="10 sec"/>
  <onfailure action="restart" delay="30 sec"/>
  <onfailure action="restart" delay="60 sec"/>
  <resetfailure>1 hour</resetfailure>
  <stoptimeout>15 sec</stoptimeout>
  <logpath>%BASE%\logs</logpath>
  <log mode="roll-by-size">
    <sizeThreshold>10240</sizeThreshold>
    <keepFiles>8</keepFiles>
  </log>
</service>
"@
    Set-Content -Path (Join-Path $InstallDir "$ServiceId.xml") -Value $xml -Encoding UTF8

    # ---------------------------------------------------------------- permissions (SIDs, so it works on any locale)
    # Administrators + SYSTEM full control, LocalService read/execute; LocalService may write logs only.
    # Set the ACL on the folder only, then make everything inside inherit it (applying folder ACEs to each file
    # with /T leaves the files unwritable).
    $acl = Invoke-Native { icacls $InstallDir /inheritance:r /grant:r '*S-1-5-32-544:(OI)(CI)F' '*S-1-5-18:(OI)(CI)F' '*S-1-5-19:(OI)(CI)RX' /Q }
    if ($acl.ExitCode -ne 0) { throw "icacls failed: $($acl.Output -join ' ')" }
    $acl = Invoke-Native { icacls "$InstallDir\*" /reset /T /C /Q }
    if ($acl.ExitCode -ne 0) { throw "icacls (inherit) failed: $($acl.Output -join ' ')" }
    # LocalService writes the logs; ordinary users may read them (they contain no secrets).
    $acl = Invoke-Native { icacls $logs /grant '*S-1-5-19:(OI)(CI)M' '*S-1-5-32-545:(OI)(CI)RX' /Q }
    if ($acl.ExitCode -ne 0) { throw "icacls (logs) failed: $($acl.Output -join ' ')" }
    # LocalService writes the nightly backups; they hold every prompt, so only the installing user may read them.
    $acl = Invoke-Native { icacls $backups /grant '*S-1-5-19:(OI)(CI)M' "*${GrantSid}:(OI)(CI)RX" /Q }
    if ($acl.ExitCode -ne 0) { throw "icacls (backups) failed: $($acl.Output -join ' ')" }
    # The installing user may replace the war (it runs as LocalService, which has fewer rights than that user).
    $acl = Invoke-Native { icacls (Join-Path $InstallDir 'prompt-store.war') /grant "*${GrantSid}:M" /Q }
    if ($acl.ExitCode -ne 0) { throw "icacls (war) failed: $($acl.Output -join ' ')" }

    # ---------------------------------------------------------------- register + start
    $installed = Invoke-Native { & $exe install }
    $installed.Output | Out-Host
    if ($installed.ExitCode -ne 0) { throw "WinSW install failed (exit $($installed.ExitCode))" }
    # Run as LocalService (least privilege). sc.exe handles the built-in, password-less account reliably.
    # --% passes the rest literally: Windows PowerShell 5.1 would otherwise drop the empty password argument.
    $account = Invoke-Native {
        sc.exe --% config PromptBackup obj= "NT AUTHORITY\LocalService" password= ""
    }
    $account.Output | Out-Host
    if ($account.ExitCode -ne 0) { throw "Could not set the service account (sc.exe exit $($account.ExitCode))" }
    # Let the installing user query, start and stop the service (no "change config" right, so it cannot be pointed
    # at another program or account): windows-service\update.ps1 then works without UAC.
    $sd = (Invoke-Native { sc.exe sdshow $ServiceId }).Output | Where-Object { $_ -match '^D:' } | Select-Object -First 1
    if (-not $sd) { throw 'Could not read the service security descriptor' }
    $ace = "(A;;RPWPLCCCLOSWRC;;;$GrantSid)"
    if ($sd -notlike "*$ace*") {
        $sd = if ($sd -match 'S:') { $sd -replace 'S:', "${ace}S:" } else { "$sd$ace" }
        $set = Invoke-Native { sc.exe sdset $ServiceId $sd }
        if ($set.ExitCode -ne 0) { throw "sc.exe sdset failed: $($set.Output -join ' ')" }
        Write-Host "Service rights granted to $GrantSid (start/stop/query)"
    }
    Start-Service -Name $ServiceId
    Write-Host "Waiting for http://127.0.0.1:$Port/actuator/health ..."
    $healthy = $false
    for ($i = 0; $i -lt 45; $i++) {
        Start-Sleep -Seconds 2
        try {
            $health = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/actuator/health" -TimeoutSec 3
            if ($health.status -eq 'UP') { $healthy = $true; break }
        } catch { }
    }
    if ($healthy) {
        Write-Host "PromptBackup service is running: http://localhost:$Port" -ForegroundColor Green
    } else {
        $exitCode = 1
        Write-Warning "Service did not become healthy. Service: $((Get-Service $ServiceId -ErrorAction SilentlyContinue).Status)"
        foreach ($pattern in '*.wrapper.log', '*.err.log', '*.out.log') {
            Get-ChildItem $logs -Filter $pattern -ErrorAction SilentlyContinue | Sort-Object LastWriteTime |
                Select-Object -Last 1 | ForEach-Object { "---- $($_.Name)"; Get-Content $_.FullName -Tail 30 }
        }
    }
} catch {
    $exitCode = 1
    Write-Error $_ -ErrorAction Continue
} finally {
    Stop-Transcript | Out-Null
}
if ($Elevated) { Start-Sleep -Seconds 3 }
exit $exitCode
