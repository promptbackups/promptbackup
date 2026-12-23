<#
.SYNOPSIS
    Sets up (or updates) the two PromptBackup services from an installed copy: its own PostgreSQL ("PromptBackupDB")
    and the app ("PromptBackup"). Run elevated; PromptBackup-Setup.exe runs it after copying the files.

.DESCRIPTION
    Program files (AppDir, e.g. C:\Program Files\PromptBackup): jre\, pgsql\, prompt-store.war, service\PromptBackup.exe;
    only Administrators and SYSTEM may change them (set on every run, wherever the folder is), everyone may run them.
    Data (DataDir, %ProgramData%\PromptBackup), kept when the program is updated or uninstalled:
      pgdata\    the database (created on first install: UTF-8, password logins only, listens on 127.0.0.1 only)
      secrets\   the PostgreSQL superuser password (Administrators and SYSTEM only)
      .env       the app's settings: the database login (readable by the service account), rewritten on every run,
                 plus any settings a person adds below it, which updates keep (app-env.ps1)
      logs\      setup.log, the app's and the database's logs
      backups\   nightly exports
    Both services run as NT AUTHORITY\LocalService and start automatically: the database through PostgreSQL's own
    pg_ctl, the app through the service host service\PromptBackup.exe (built from installer\service), which Windows
    restarts after a failure. The app's service has a SID of its own (sc sidtype unrestricted: NT SERVICE\PromptBackup),
    which "PromptBackup - Allow backup copies" gives access to the one folder chosen for backup copies. Re-running is
    safe: an existing database is kept (its app password is re-applied from .env), the services are set up again.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File setup-services.ps1 -AppDir "C:\Program Files\PromptBackup"
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$AppDir,
    [string]$DataDir = (Join-Path $env:ProgramData 'PromptBackup'),
    [int]$Port = 18080,
    [int]$DbPort = 18432,
    # other names only to try an installation next to an existing one
    [string]$AppService = 'PromptBackup',
    [string]$DbService = 'PromptBackupDB'
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'postgresql-conf.ps1')
. (Join-Path $PSScriptRoot 'app-env.ps1')
$DbName = 'promptbackup'
$DbUser = 'promptbackup'
$LocalService = '*S-1-5-19'
$Admins = '*S-1-5-32-544'
$System = '*S-1-5-18'
$Users = '*S-1-5-32-545'
$AppPackages = '*S-1-15-2-1' # ALL APPLICATION PACKAGES
$RestrictedAppPackages = '*S-1-15-2-2' # ALL RESTRICTED APPLICATION PACKAGES

$java = Join-Path $AppDir 'jre\bin\java.exe'
$war = Join-Path $AppDir 'prompt-store.war'
$pgBin = Join-Path $AppDir 'pgsql\bin'
$serviceHost = Join-Path $AppDir 'service\PromptBackup.exe' # runs the app as a service (installer\service)
$pgData = Join-Path $DataDir 'pgdata'
$secrets = Join-Path $DataDir 'secrets'
$logs = Join-Path $DataDir 'logs'
$backups = Join-Path $DataDir 'backups'
$envFile = Join-Path $DataDir '.env'
$superFile = Join-Path $secrets 'postgres-superuser.txt'

# Windows PowerShell 5.1 turns stderr output of native programs into errors while ErrorActionPreference is Stop.
function Invoke-Native([string]$What, [scriptblock]$Command, [switch]$AllowFailure) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = @(& $Command 2>&1 | ForEach-Object { "$_" })
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    $output | ForEach-Object { Write-Host "  $_" }
    if ($code -ne 0 -and -not $AllowFailure) { throw "$What failed (exit $code)" }
    return $code
}

<#
    Whether the file or folder is a link: a reparse point whose tag is a "name surrogate" (junction, symbolic link,
    mount point; Windows' own test for "this stands for another name"). Compressed, deduplicated and cloud files
    (OneDrive's placeholders) are reparse points too, but no links.
#>
function Test-Link([IO.FileSystemInfo]$Item) {
    if (-not ($Item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { return $false }
    if (-not ('PromptBackupSetup.Reparse' -as [type])) {
        Add-Type -Namespace PromptBackupSetup -Name Reparse -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode, SetLastError = true)]
static extern Microsoft.Win32.SafeHandles.SafeFileHandle CreateFileW(string name, uint access, uint share, System.IntPtr security, uint disposition, uint flags, System.IntPtr template);
[System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
struct TagInfo { public uint Attributes; public uint ReparseTag; }
[System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
static extern bool GetFileInformationByHandleEx(Microsoft.Win32.SafeHandles.SafeFileHandle handle, int infoClass, out TagInfo info, uint size);
// the reparse tag of the file or folder itself (never followed), 0 when it is none
public static uint Tag(string path) {
    // FILE_READ_ATTRIBUTES, shared, existing, FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_BACKUP_SEMANTICS (folders)
    using (var handle = CreateFileW(path, 0x80, 7, System.IntPtr.Zero, 3, 0x00200000 | 0x02000000, System.IntPtr.Zero)) {
        if (handle.IsInvalid) throw new System.ComponentModel.Win32Exception(System.Runtime.InteropServices.Marshal.GetLastWin32Error(), path);
        TagInfo info;
        if (!GetFileInformationByHandleEx(handle, 9 /* FileAttributeTagInfo */, out info, 8)) {
            throw new System.ComponentModel.Win32Exception(System.Runtime.InteropServices.Marshal.GetLastWin32Error(), path);
        }
        return (info.Attributes & 0x400) != 0 ? info.ReparseTag : 0;
    }
}
'@
    }
    return ([PromptBackupSetup.Reparse]::Tag($Item.FullName) -band 0x20000000) -ne 0
}

# The first link (junction, symbolic link, mount point) in the folder or anywhere in it, $null when there is none; links
# are never followed.
function Find-Link([string]$Folder) {
    $todo = New-Object Collections.Generic.Queue[IO.DirectoryInfo]
    $todo.Enqueue((New-Object IO.DirectoryInfo $Folder))
    while ($todo.Count) {
        $dir = $todo.Dequeue()
        if (Test-Link $dir) { return $dir.FullName }
        foreach ($item in $dir.EnumerateFileSystemInfos()) {
            if (Test-Link $item) { return $item.FullName }
            if ($item -is [IO.DirectoryInfo]) { $todo.Enqueue($item) }
        }
    }
    return $null
}

<#
    What is wrong with the program folder's permissions after Set-ProgramFolderAccess, $null when nothing is: read back,
    not taken from what icacls printed (which is in the PC's language, and says "0 failed" in some cases that failed).
    Every file and folder is owned by $Owner; the folder itself takes nothing from above and has exactly our entries,
    for itself and passed on to everything in it; everything in it has no entries of its own and takes exactly those.
    $Expected: SID (without the *) to rights (FileSystemRights as a number).
#>
function Get-ProgramFolderProblem([string]$AppDir, [string]$Owner, [hashtable]$Expected) {
    $sections = [Security.AccessControl.AccessControlSections]::Access -bor [Security.AccessControl.AccessControlSections]::Owner
    $sidType = [Security.Principal.SecurityIdentifier]
    $want = @($Expected.Keys | Sort-Object | ForEach-Object { '{0} 0x{1:X}' -f $_, $Expected[$_] }) -join '; '
    $both = [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit'
    $check = {
        param([IO.FileSystemInfo]$Item, [bool]$IsRoot)
        try { $acl = $Item.GetAccessControl($sections) } catch {
            return "$($Item.FullName): its permissions can't be read ($($_.Exception.Message))"
        }
        $ownedBy = $acl.GetOwner($sidType)
        if ($null -eq $ownedBy -or "*$($ownedBy.Value)" -ne $Owner) { return "$($Item.FullName) is owned by $ownedBy, not $Owner" }
        $own = @($acl.GetAccessRules($true, $false, $sidType))
        $inherited = @($acl.GetAccessRules($false, $true, $sidType))
        if ($IsRoot -and (-not $acl.AreAccessRulesProtected -or $inherited.Count)) {
            return "$($Item.FullName) still takes permissions from the folder above"
        }
        if (-not $IsRoot -and ($acl.AreAccessRulesProtected -or $own.Count)) { return "$($Item.FullName) has permissions of its own" }
        $rules = if ($IsRoot) { $own } else { $inherited }
        $bad = @($rules | Where-Object { $_.AccessControlType -ne 'Allow' -or
                ($IsRoot -and ($_.InheritanceFlags -ne $both -or $_.PropagationFlags -ne 'None')) })
        $have = @($rules | Sort-Object { $_.IdentityReference.Value } |
                ForEach-Object { '{0} 0x{1:X}' -f $_.IdentityReference.Value, ([long]$_.FileSystemRights -band 0xFFFFFFFFL) }) -join '; '
        if ($bad.Count -or $have -ne $want) { return "$($Item.FullName) has the entries $have, not $want" }
        return $null
    }
    $root = New-Object IO.DirectoryInfo $AppDir
    $problem = & $check $root $true
    if ($problem) { return $problem }
    $todo = New-Object Collections.Generic.Queue[IO.DirectoryInfo]
    $todo.Enqueue($root)
    while ($todo.Count) {
        foreach ($item in $todo.Dequeue().EnumerateFileSystemInfos()) {
            $problem = & $check $item $false
            if ($problem) { return $problem }
            if ($item -is [IO.DirectoryInfo]) { $todo.Enqueue($item) }
        }
    }
    return $null
}

<#
    Only Administrators and SYSTEM may change the program folder; users, the services' account and apps (app packages)
    may read and run it. Program Files gives that anyway, but a program folder chosen elsewhere (C:\PromptBackup) may
    already let users change it: an entry for Everyone, a file owned by someone else, or a link that would make the
    steps below change another folder. So: no links anywhere in it (else nothing is changed); Administrators own all of
    it; the folder's own entries are replaced by ours; everything in it takes only those. $Owner: only for the tests,
    which run without administrator rights.
#>
function Set-ProgramFolderAccess([string]$AppDir, [string]$Owner = $Admins) {
    $link = Find-Link $AppDir
    if ($link) {
        throw "The program folder has a link in it ($link), so its permissions can't be set safely. Remove the link, " +
            'or install PromptBackup in another folder (such as C:\Program Files\PromptBackup), then run the setup again.'
    }
    Invoke-Native 'icacls (program, owner)' { icacls $AppDir /setowner $Owner /T /C /L /Q } | Out-Null
    Invoke-Native 'icacls (program, reset)' { icacls $AppDir /reset /L /Q } | Out-Null
    Invoke-Native 'icacls (program)' { icacls $AppDir /inheritance:r /grant:r "${Admins}:(OI)(CI)F" "${System}:(OI)(CI)F" "${Users}:(OI)(CI)RX" "${LocalService}:(OI)(CI)RX" "${AppPackages}:(OI)(CI)RX" "${RestrictedAppPackages}:(OI)(CI)RX" /L /Q } | Out-Null
    Invoke-Native 'icacls (program, inherit)' { icacls "$AppDir\*" /reset /T /C /L /Q } | Out-Null
    $link = Find-Link $AppDir # one put in meanwhile: say so, the setup stops
    if ($link) { throw "A link was put in the program folder while its permissions were set ($link). Remove it, then run the setup again." }
    $full = 0x1F01FF; $readRun = 0x1200A9
    $expected = @{ $Admins.TrimStart('*') = $full; $System.TrimStart('*') = $full; $Users.TrimStart('*') = $readRun
        $LocalService.TrimStart('*') = $readRun; $AppPackages.TrimStart('*') = $readRun; $RestrictedAppPackages.TrimStart('*') = $readRun }
    $problem = Get-ProgramFolderProblem $AppDir $Owner $expected
    if ($problem) {
        throw "The program folder's permissions couldn't be set ($problem). Run the setup again; if this comes back, " +
            'install PromptBackup in another folder (such as C:\Program Files\PromptBackup).'
    }
}

function New-Secret {
    # 160 random bits as 40 hex characters: always the same length, nothing to escape anywhere
    $bytes = New-Object byte[] 20
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return -join ($bytes | ForEach-Object { $_.ToString('x2') })
}

function Write-Utf8([string]$Path, [string]$Text) {
    [IO.File]::WriteAllText($Path, $Text, (New-Object Text.UTF8Encoding $false))
}

function Test-Port([int]$Number) {
    $client = New-Object Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect('127.0.0.1', $Number, $null, $null)
        return $async.AsyncWaitHandle.WaitOne(500) -and $client.Connected
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

function Assert-PortFree([int]$Number, [string]$What) {
    $listener = Get-NetTCPConnection -LocalPort $Number -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) {
        $owner = (Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)" -ErrorAction SilentlyContinue).Name
        throw "Port $Number (needed for $What) is already used by $owner (PID $($listener.OwningProcess)). Stop that program and run the setup again."
    }
}

function Stop-IfRunning([string]$Name) {
    $service = Get-Service -Name $Name -ErrorAction SilentlyContinue
    if ($service -and $service.Status -ne 'Stopped') {
        Write-Host "Stopping $Name"
        Stop-Service -Name $Name -Force
        (Get-Service $Name).WaitForStatus('Stopped', '00:01:00')
    }
}

function Set-ServiceAccount([string]$Name, [string]$DisplayName, [string]$Description) {
    # sc.exe handles the built-in, password-less account reliably. --% passes the rest literally (Windows PowerShell
    # 5.1 would drop the empty password argument), so the values travel in environment variables.
    $env:PB_SVC = $Name
    $env:PB_SVC_NAME = $DisplayName
    Invoke-Native "sc config $Name" {
        sc.exe --% config %PB_SVC% obj= "NT AUTHORITY\LocalService" password= "" DisplayName= "%PB_SVC_NAME%"
    } | Out-Null
    Invoke-Native "sc description $Name" { sc.exe description $Name $Description } | Out-Null
}

New-Item -ItemType Directory -Force -Path $DataDir, $logs, $backups, $secrets | Out-Null
Start-Transcript -Path (Join-Path $logs 'setup.log') -Append -Force | Out-Null
$exitCode = 0
try {
    Write-Host "PromptBackup setup $(Get-Date -Format s): program $AppDir, data $DataDir, ports $Port / $DbPort"
    foreach ($required in $java, $war, (Join-Path $pgBin 'initdb.exe'), (Join-Path $pgBin 'pg_ctl.exe'), $serviceHost) {
        if (-not (Test-Path $required)) { throw "Missing $required - the installation is incomplete" }
    }

    # A PromptBackup service of another installation (e.g. one run from a source folder) cannot be taken over.
    $existing = Get-CimInstance Win32_Service -Filter "Name='$AppService'" -ErrorAction SilentlyContinue
    if ($existing -and $existing.PathName -notlike "*$serviceHost*") {
        throw "A different PromptBackup service is already installed ($($existing.PathName)). Remove it first (as administrator: sc.exe delete $AppService), then run this setup again."
    }

    Stop-IfRunning $AppService

    # ------------------------------------------------------------------ program folder permissions
    # Nothing writes to the program folder while PromptBackup runs: logs, data and settings live in DataDir, and the
    # two files written there (service\PromptBackup.xml and the Chrome extension's install-config.json) are written by
    # this setup, as administrator.
    Set-ProgramFolderAccess $AppDir

    # ------------------------------------------------------------------ data folder permissions
    # Administrators + SYSTEM full control, the service account may change everything but secrets\, users may read logs.
    Invoke-Native 'icacls (data)' { icacls $DataDir /inheritance:r /grant:r "${Admins}:(OI)(CI)F" "${System}:(OI)(CI)F" "${LocalService}:(OI)(CI)M" /Q } | Out-Null
    Invoke-Native 'icacls (data, inherit)' { icacls "$DataDir\*" /reset /T /C /Q } | Out-Null
    Invoke-Native 'icacls (secrets)' { icacls $secrets /inheritance:r /grant:r "${Admins}:(OI)(CI)F" "${System}:(OI)(CI)F" /Q } | Out-Null
    Invoke-Native 'icacls (logs)' { icacls $logs /grant "${Users}:(OI)(CI)RX" /Q } | Out-Null

    # ------------------------------------------------------------------ database: create once
    if (-not (Test-Path (Join-Path $pgData 'PG_VERSION'))) {
        if (Test-Path $pgData) { Remove-Item -Recurse -Force $pgData } # leftovers of a failed first attempt
        Assert-PortFree $DbPort 'the PromptBackup database'
        Write-Host 'Creating the database cluster'
        $superPassword = New-Secret
        Write-Utf8 $superFile $superPassword
        # initdb drops administrator rights (restricted token), so it can neither write a folder that only
        # Administrators may change nor read secrets\: give this account the (empty) data folder and a temporary copy
        # of the password in its own temp folder.
        New-Item -ItemType Directory -Force -Path $pgData | Out-Null
        $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
        Invoke-Native 'icacls (pgdata, setup account)' { icacls $pgData /grant "*${me}:(OI)(CI)F" /Q } | Out-Null
        $pwFile = Join-Path ([IO.Path]::GetTempPath()) "pb-initdb-$([guid]::NewGuid()).txt"
        Write-Utf8 $pwFile $superPassword
        try {
            Invoke-Native 'initdb' { & (Join-Path $pgBin 'initdb.exe') -D $pgData -U postgres "--pwfile=$pwFile" -E UTF8 -A scram-sha-256 } | Out-Null
        } finally {
            Remove-Item $pwFile -Force -ErrorAction SilentlyContinue
        }
    }
    if (-not (Test-Path $superFile)) { throw "The database exists but $superFile is missing - cannot manage it" }

    # Our settings live in a marked block at the end of postgresql.conf (postgresql-conf.ps1), rewritten on every run.
    $confFile = Join-Path $pgData 'postgresql.conf'
    $conf = Get-PromptBackupConf (Read-PostgresConf $confFile) $DbPort
    $confChanged = $conf.Changed
    if ($confChanged) {
        if ($null -ne $conf.PreviousPort -and $conf.PreviousPort -ne $DbPort) {
            Assert-PortFree $DbPort 'the PromptBackup database'
            Write-Host "Database port: $($conf.PreviousPort) -> $DbPort"
        }
        Write-PostgresConf $confFile $conf.Text
    }
    Invoke-Native 'icacls (pgdata)' { icacls $pgData /grant "${LocalService}:(OI)(CI)F" /T /C /Q } | Out-Null

    $dbServiceInfo = Get-CimInstance Win32_Service -Filter "Name='$DbService'" -ErrorAction SilentlyContinue
    if ($dbServiceInfo -and $dbServiceInfo.PathName -notlike "*$pgBin*") {
        Stop-IfRunning $DbService
        Invoke-Native 'pg_ctl unregister' { & (Join-Path $pgBin 'pg_ctl.exe') unregister -N $DbService } -AllowFailure | Out-Null
        $dbServiceInfo = $null
    }
    if (-not $dbServiceInfo) {
        Write-Host "Registering service $DbService"
        Invoke-Native 'pg_ctl register' { & (Join-Path $pgBin 'pg_ctl.exe') register -N $DbService -D $pgData -S auto -w } | Out-Null
        Set-ServiceAccount $DbService "$AppService database" 'PostgreSQL for PromptBackup (127.0.0.1 only).'
    }
    if ((Get-Service $DbService).Status -ne 'Running') {
        Write-Host "Starting $DbService"
        Start-Service -Name $DbService
    } elseif ($confChanged) {
        Write-Host "Restarting $DbService (settings changed)"
        Restart-Service -Name $DbService -Force
    }
    $ready = $false
    for ($i = 0; $i -lt 60 -and -not $ready; $i++) { $ready = Test-Port $DbPort; if (-not $ready) { Start-Sleep -Seconds 1 } }
    if (-not $ready) { throw "The database did not start on port $DbPort - see $pgData\log" }

    # ------------------------------------------------------------------ the app's role and database (idempotent)
    $appPassword = $null
    if (Test-Path $envFile) {
        $line = Get-Content $envFile | Where-Object { $_ -match '^DB_PASSWORD=' } | Select-Object -First 1
        if ($line) { $appPassword = $line.Substring('DB_PASSWORD='.Length) }
    }
    if (-not $appPassword) { $appPassword = New-Secret }
    $appFile = Join-Path $secrets 'app.tmp'
    Write-Utf8 $appFile $appPassword
    try {
        Invoke-Native 'setup database' { & $java -jar $war setup database --port $DbPort --superuser postgres --superuser-password-file $superFile --user $DbUser --password-file $appFile --database $DbName } | Out-Null
    } finally {
        Remove-Item $appFile -Force -ErrorAction SilentlyContinue
    }
    # only the database login is the setup's: settings a person added to .env stay through updates
    $currentEnv = if (Test-Path $envFile) { [IO.File]::ReadAllText($envFile, [Text.Encoding]::UTF8) } else { '' }
    Write-Utf8 $envFile (Get-AppEnv $currentEnv ([ordered]@{
        DB_URL = "jdbc:postgresql://127.0.0.1:$DbPort/$DbName"; DB_USERNAME = $DbUser; DB_PASSWORD = $appPassword }))

    # ------------------------------------------------------------------ the app service (service\PromptBackup.exe)
    # The service host reads what to run and where to log from the XML file next to it (installer\service). How
    # Windows runs it is set here: it starts with Windows after the database service, and when it stops with an error
    # (the app exited on its own) Windows starts it again after 10 s, 30 s, then 60 s, counting afresh after an hour.
    # An app that runs out of memory ends at once (-XX:+ExitOnOutOfMemoryError), so that is how it gets restarted
    # instead of running on half broken.
    Assert-PortFree $Port 'PromptBackup'
    $xml = @"
<service>
  <id>$AppService</id>
  <executable>$([Security.SecurityElement]::Escape($java))</executable>
  <arguments>-Xms64m -Xmx512m -XX:+ExitOnOutOfMemoryError -jar "$([Security.SecurityElement]::Escape($war))"</arguments>
  <workingdirectory>$([Security.SecurityElement]::Escape($DataDir))</workingdirectory>
  <env name="PORT" value="$Port"/>
  <env name="UI_DIR" value="classpath:/static/"/>
  <stoptimeout>15 sec</stoptimeout>
  <logpath>$([Security.SecurityElement]::Escape($logs))</logpath>
  <log mode="roll-by-size">
    <sizeThreshold>10240</sizeThreshold>
    <keepFiles>8</keepFiles>
  </log>
</service>
"@
    Write-Utf8 ([IO.Path]::ChangeExtension($serviceHost, '.xml')) $xml
    $description = "PromptBackup app: http://localhost:$Port (needs $DbService)."
    if (Get-Service -Name $AppService -ErrorAction SilentlyContinue) {
        # an update (also of an older version, whose service ran another host): the program, start mode and dependency
        $env:PB_SVC = $AppService
        $env:PB_EXE = $serviceHost
        $env:PB_DEP = $DbService
        Invoke-Native "sc config $AppService" {
            sc.exe --% config %PB_SVC% binPath= "\"%PB_EXE%\"" start= auto depend= %PB_DEP%
        } | Out-Null
    } else {
        Write-Host "Registering service $AppService"
        New-Service -Name $AppService -BinaryPathName "`"$serviceHost`"" -DisplayName $AppService -StartupType Automatic -DependsOn $DbService -Description $description | Out-Null
    }
    Invoke-Native "sc failure $AppService" {
        sc.exe failure $AppService reset= 3600 actions= restart/10000/restart/30000/restart/60000
    } | Out-Null
    # a stop with an error code counts as a failure, not only a crash: that is how the host reports the app's exit
    Invoke-Native "sc failureflag $AppService" { sc.exe failureflag $AppService 1 } | Out-Null
    Set-ServiceAccount $AppService $AppService $description
    # Windows puts a SID of the service's own (NT SERVICE\PromptBackup) in its token: "PromptBackup - Allow backup
    # copies" gives that SID access to the folder of the copies, so no other service that runs as LocalService gets it.
    # Set on every install and update, before the service starts (it takes effect when the service starts).
    Invoke-Native "sc sidtype $AppService" { sc.exe sidtype $AppService unrestricted } | Out-Null
    Start-Service -Name $AppService

    Write-Host "Waiting for http://127.0.0.1:$Port/actuator/health (the first start creates the tables)"
    $healthy = $false
    for ($i = 0; $i -lt 90 -and -not $healthy; $i++) {
        Start-Sleep -Seconds 2
        try {
            $healthy = (Invoke-RestMethod -Uri "http://127.0.0.1:$Port/actuator/health" -TimeoutSec 3).status -eq 'UP'
        } catch { }
    }
    if (-not $healthy) {
        Get-ChildItem $logs -Filter "$AppService*.log" -ErrorAction SilentlyContinue | Sort-Object LastWriteTime |
            Select-Object -Last 2 | ForEach-Object { "---- $($_.Name)"; Get-Content $_.FullName -Tail 25 }
        throw "PromptBackup did not become healthy within 3 minutes - see $logs"
    }
    Write-Host "PromptBackup is running: http://localhost:$Port" -ForegroundColor Green
    # the Chrome extension (loaded from this folder) takes its default server URL from here
    $extension = Join-Path $AppDir 'chrome-extension'
    if (Test-Path $extension) {
        Write-Utf8 (Join-Path $extension 'install-config.json') "{`"serverUrl`": `"http://localhost:$Port`"}`n"
    }
} catch {
    $exitCode = 1
    Write-Host "SETUP FAILED: $($_.Exception.Message)" -ForegroundColor Red
} finally {
    Stop-Transcript | Out-Null
}
exit $exitCode
