<#
    Runs one service host scenario in a process of its own, for installer\test\service-host.tests.ps1. Sending Ctrl+C
    detaches this process from its console, so the outcome goes to -Result as JSON, not to the screen. The host's C#
    source is compiled in memory (Add-Type): Smart App Control lets no freshly built, unsigned .exe run here.
#>
param(
    [Parameter(Mandatory)] [string]$Source,
    [Parameter(Mandatory)] [string]$Work,
    [Parameter(Mandatory)] [string]$Java,
    [Parameter(Mandatory)] [string]$Child,
    [Parameter(Mandatory)] [ValidateSet('graceful', 'crash', 'stubborn', 'rolling', 'bytes', 'orphan', 'oom')] [string]$Scenario,
    [Parameter(Mandatory)] [string]$Result,
    [string]$JavaOptions = '' # put before the program, as the setup puts the service's
)
$ErrorActionPreference = 'Stop'
$outcome = [ordered]@{ scenario = $Scenario; ok = $false; error = $null }

function Read-Shared([string]$Path) {
    # the host keeps its logs open: read them the way another program would, sharing the file
    # (the leading comma keeps PowerShell from unrolling the array: an empty one would arrive as $null)
    if (-not (Test-Path -LiteralPath $Path)) { return , ([byte[]]@()) }
    $stream = [IO.File]::Open($Path, 'Open', 'Read', 'ReadWrite, Delete')
    try {
        $buffer = New-Object byte[] $stream.Length
        $read = 0
        while ($read -lt $buffer.Length) {
            $n = $stream.Read($buffer, $read, $buffer.Length - $read)
            if ($n -le 0) { break }
            $read += $n
        }
        return , $buffer
    } finally {
        $stream.Dispose()
    }
}
function Read-Text([string]$Path) { [Text.Encoding]::UTF8.GetString((Read-Shared $Path)) }
function Wait-ForText([string]$Path, [string]$Text, [int]$Seconds) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        if ((Read-Text $Path).Contains($Text)) { return $true }
        Start-Sleep -Milliseconds 200
    }
    return $false
}

try {
    Add-Type -TypeDefinition ([IO.File]::ReadAllText($Source)) -ReferencedAssemblies System.ServiceProcess, System.Xml, System.Xml.Linq
    $childArgs = switch ($Scenario) {
        'crash' { 'crash 7' } 'stubborn' { 'stubborn' } 'rolling' { 'chatty 3000' } 'bytes' { 'bytes' } 'oom' { 'oom' } default { 'run' }
    }
    $stopTimeout = if ($Scenario -eq 'stubborn') { '2 sec' } else { '20 sec' }
    $sizeKb = if ($Scenario -eq 'rolling') { 64 } else { 10240 }
    $config = Join-Path $Work 'TestHost.xml'
    [IO.File]::WriteAllText($config, @"
<service>
  <id>TestHost</id>
  <description>ignored by the host: the setup registers the service</description>
  <executable>$([Security.SecurityElement]::Escape($Java))</executable>
  <arguments>$([Security.SecurityElement]::Escape($JavaOptions)) "$([Security.SecurityElement]::Escape($Child))" $childArgs</arguments>
  <workingdirectory>%BASE%</workingdirectory>
  <env name="PORT" value="18555"/>
  <onfailure action="restart" delay="10 sec"/>
  <stoptimeout>$stopTimeout</stoptimeout>
  <logpath>%BASE%\logs</logpath>
  <log mode="roll-by-size"><sizeThreshold>$sizeKb</sizeThreshold><keepFiles>3</keepFiles></log>
</service>
"@)
    $logs = Join-Path $Work 'logs'
    $out = Join-Path $logs 'TestHost.out.log'
    $runner = New-Object PromptBackup.ServiceHost.AppRunner ([PromptBackup.ServiceHost.HostConfig]::Load($config))
    $runner.Start()
    $outcome.childPid = $runner.ProcessId

    if ($Scenario -eq 'crash' -or $Scenario -eq 'oom') {
        $outcome.exitedOnItsOwn = $runner.ExitedOnItsOwn.WaitOne(60000)
        $outcome.exitCode = $runner.LastExitCode
    } else {
        $outcome.ready = Wait-ForText $out 'child ready' 60
        if ($Scenario -eq 'orphan') {
            $outcome.ok = $true
            [IO.File]::WriteAllText($Result, ($outcome | ConvertTo-Json -Depth 4))
            Start-Sleep -Seconds 600 # the test ends this process: the app must end with it
        }
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $outcome.exitCode = $runner.Stop()
        $outcome.stopMs = $watch.ElapsedMilliseconds
    }
    $runner.Dispose()
    Start-Sleep -Milliseconds 300
    $outcome.childAlive = [bool](Get-Process -Id $outcome.childPid -ErrorAction SilentlyContinue)
    $outcome.out = Read-Text $out
    if ($outcome.out.Length -gt 6000) { $outcome.out = $outcome.out.Substring($outcome.out.Length - 6000) }
    $outcome.err = Read-Text (Join-Path $logs 'TestHost.err.log')
    $outcome.wrapper = Read-Text (Join-Path $logs 'TestHost.wrapper.log')
    $outcome.outHex = ((Read-Shared $out) | ForEach-Object { $_.ToString('X2') }) -join ' '
    if ($outcome.outHex.Length -gt 3000) { $outcome.outHex = '' }
    $outcome.files = @(Get-ChildItem $logs -File | Sort-Object Name | ForEach-Object { [ordered]@{ name = $_.Name; size = $_.Length } })
    $outcome.ok = $true
} catch {
    $outcome.error = "$($_.Exception.GetType().Name): $($_.Exception.Message)"
}
[IO.File]::WriteAllText($Result, ($outcome | ConvertTo-Json -Depth 4))
