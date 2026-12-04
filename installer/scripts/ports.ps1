<#
.SYNOPSIS
    Port decisions for PromptBackup-Setup.exe (it runs this before anything is installed) - tested by
    installer\test\installer-scripts.tests.ps1.

    -Resolve -AppPort a -DbPort d [-ExplicitApp] [-ExplicitDb] [-AppDir dir] -Out file
        The ports to start the wizard with. A port is usable when nothing listens on it and Windows does not reserve
        it, or when the program listening on it lives in -AppDir (PromptBackup's own services during an update).
        A busy port that was not asked for explicitly is replaced by the next usable one and the user is asked (ask=1);
        an explicit one (/APPPORT, /DBPORT) that is busy, outside 1024-65535 or equal to the other is an error.
        Writes app=, db=, ask=0|1, note= (what was busy), error= to -Out. Exit 0.
    -Validate -AppPort a -DbPort d [-AppDir dir] -Out file
        Checks the ports typed on the Ports page; error= says why not. Exit 0 = fine, 1 = not.
    -Check <port>   exit 0 when the port is usable, 1 when not.
    -Next <port>    exit code = the first usable port from <port> to <port>+200, 0 when there is none.
#>
param(
    [int]$Check = 0,
    [int]$Next = 0,
    [switch]$Resolve,
    [switch]$Validate,
    [int]$AppPort = 0,
    [int]$DbPort = 0,
    [switch]$ExplicitApp,
    [switch]$ExplicitDb,
    [string]$AppDir = '',
    [string]$Out = ''
)

$listening = @{}
foreach ($endpoint in [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()) {
    $listening[$endpoint.Port] = $true
}
$reserved = @()
foreach ($family in 'ipv4', 'ipv6') {
    foreach ($line in (netsh interface $family show excludedportrange protocol=tcp 2>$null)) {
        if ($line -match '^\s*(\d+)\s+(\d+)') { $reserved += , @([int]$Matches[1], [int]$Matches[2]) }
    }
}
$appRoot = if ($AppDir) { [IO.Path]::GetFullPath($AppDir).TrimEnd('\') + '\' } else { '' }

function Test-InRange([int]$Port) {
    return $Port -ge 1024 -and $Port -le 65535
}

function Test-Reserved([int]$Port) {
    foreach ($range in $reserved) {
        if ($Port -ge $range[0] -and $Port -le $range[1]) { return $true }
    }
    return $false
}

<# Who uses the port: $null when nobody (usable), else a description ("used by java.exe (PID 1234)"). #>
function Get-PortUser([int]$Port) {
    if (Test-Reserved $Port) { return 'reserved by Windows' }
    if (-not $listening.ContainsKey($Port)) { return $null }
    $owners = @(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty OwningProcess -Unique)
    $names = @()
    foreach ($owner in $owners) {
        $process = Get-CimInstance Win32_Process -Filter "ProcessId=$owner" -ErrorAction SilentlyContinue
        $path = if ($process) { $process.ExecutablePath } else { $null }
        if ($appRoot -and $path -and $path.StartsWith($appRoot, [StringComparison]::OrdinalIgnoreCase)) {
            continue # PromptBackup's own program (an update): its port stays PromptBackup's
        }
        $names += if ($process) { "$($process.Name) (PID $owner)" } else { "PID $owner" }
    }
    if ($owners.Count -gt 0 -and $names.Count -eq 0) { return $null }
    if ($names.Count -eq 0) { return 'used by another program' }
    return "used by $($names -join ', ')"
}

function Get-NextUsable([int]$From, [int]$Avoid) {
    for ($port = [Math]::Max($From, 1024); $port -le [Math]::Min($From + 200, 65535); $port++) {
        if ($port -ne $Avoid -and -not (Get-PortUser $port)) { return $port }
    }
    return 0
}

function Write-Result([hashtable]$Values) {
    if (-not $Out) { return }
    $lines = foreach ($key in 'app', 'db', 'ask', 'note', 'error') { "$key=$($Values[$key])" }
    [IO.File]::WriteAllLines($Out, [string[]]$lines, (New-Object Text.UTF8Encoding $false))
}

if ($Resolve) {
    $r = @{ app = $AppPort; db = $DbPort; ask = 0; note = ''; error = '' }
    $errors = @()
    $notes = @()
    foreach ($part in @(
            @{ key = 'app'; other = 'db'; explicit = [bool]$ExplicitApp; label = 'PromptBackup'; param = '/APPPORT' },
            @{ key = 'db'; other = 'app'; explicit = [bool]$ExplicitDb; label = 'database'; param = '/DBPORT' })) {
        $port = $r[$part.key]
        if (-not (Test-InRange $port)) {
            if ($part.explicit) { $errors += "$($part.param)=$port is not a port from 1024 to 65535." }
            else { $r[$part.key] = Get-NextUsable 1024 $r[$part.other] }
            continue
        }
        $user = Get-PortUser $port
        if ($user) {
            if ($part.explicit) {
                $errors += "Port $port ($($part.label)) is $user."
            } else {
                $notes += "Port $port ($($part.label)) is $user."
                $r[$part.key] = Get-NextUsable ($port + 1) $r[$part.other]
                $r.ask = 1
            }
        }
    }
    if ($r.app -eq $r.db) {
        if (-not $ExplicitDb) { $r.db = Get-NextUsable ($r.db + 1) $r.app }
        elseif (-not $ExplicitApp) { $r.app = Get-NextUsable ($r.app + 1) $r.db }
        else { $errors += "/APPPORT and /DBPORT must be different (both are $($r.app))." }
    }
    if ($r.app -eq 0 -or $r.db -eq 0) { $errors += 'No free port found near the requested ones.' }
    $r.note = $notes -join ' '
    $r.error = $errors -join ' '
    if ($r.error) { $r.ask = 1 }
    Write-Result $r
    exit 0
}

if ($Validate) {
    $problem = ''
    if (-not (Test-InRange $AppPort) -or -not (Test-InRange $DbPort)) {
        $problem = 'Ports are numbers from 1024 to 65535.'
    } elseif ($AppPort -eq $DbPort) {
        $problem = 'PromptBackup and its database need two different ports.'
    } else {
        foreach ($pair in @(@($AppPort, $DbPort), @($DbPort, $AppPort))) {
            $user = Get-PortUser $pair[0]
            if ($user) {
                $suggest = Get-NextUsable ($pair[0] + 1) $pair[1]
                $problem = "Port $($pair[0]) is $user." + $(if ($suggest) { " Try $suggest." } else { '' })
                break
            }
        }
    }
    Write-Result @{ app = $AppPort; db = $DbPort; ask = 0; note = ''; error = $problem }
    if ($problem) { exit 1 } else { exit 0 }
}

if ($Check) {
    if ((Test-InRange $Check) -and -not (Get-PortUser $Check)) { exit 0 } else { exit 1 }
}
if ($Next) {
    exit (Get-NextUsable $Next 0)
}
Write-Error 'Use -Resolve, -Validate, -Check <port> or -Next <port>'
exit 2
