# Checks of the service host that runs the app as a Windows service (installer\service\PromptBackupService.cs, built
# into service\PromptBackup.exe; it replaced WinSW). No administrator rights needed: the host's C# source is compiled
# in memory and runs a stand-in Java app (ServiceChild.java) the way it runs the real one. Running it as a real
# Windows service is checked on GitHub by installer\test\setup-e2e.ps1 (administrator, clean machine).
#   powershell -ExecutionPolicy Bypass -File installer\test\service-host.tests.ps1
# Exit code 0 only when every check passed. Needs Java 21 (JAVA_HOME or java on the PATH).
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$source = Join-Path (Split-Path $here -Parent) 'service\PromptBackupService.cs'
$harness = Join-Path $here 'service-host-harness.ps1'
$child = Join-Path $here 'ServiceChild.java'
$java = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    Join-Path $env:JAVA_HOME 'bin\java.exe'
} else {
    (Get-Command java.exe -ErrorAction Stop).Source
}

$script:failed = 0
$script:passed = 0
function Check([string]$Name, [scriptblock]$Body) {
    try {
        & $Body
        $script:passed++
        Write-Host "ok - $Name"
    } catch {
        $script:failed++
        Write-Host "FAIL - $Name : $($_.Exception.Message)" -ForegroundColor Red
    }
}
function Assert([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) "pb-service-host-tests-$([guid]::NewGuid())"
New-Item -ItemType Directory -Path $tmp | Out-Null

# The -XX options the setup gives the app's service (setup-services.ps1), for the stand-in app too
$setupText = [IO.File]::ReadAllText((Join-Path (Split-Path $here -Parent) 'scripts\setup-services.ps1'))
$serviceArguments = [regex]::Match($setupText, '<arguments>([^<]*?) -jar ').Groups[1].Value
$serviceOptions = @([regex]::Matches($serviceArguments, '-XX:\S+') | ForEach-Object { $_.Value }) -join ' '

# One scenario in a hidden PowerShell of its own (see service-host-harness.ps1); returns its JSON outcome.
function Start-Scenario([string]$Scenario, [string]$JavaOptions = '') {
    $work = Join-Path $tmp $Scenario
    New-Item -ItemType Directory -Path $work | Out-Null
    $result = Join-Path $work 'result.json'
    $arguments = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$harness`"", '-Source', "`"$source`"",
        '-Work', "`"$work`"", '-Java', "`"$java`"", '-Child', "`"$child`"", '-Scenario', $Scenario, '-Result', "`"$result`"")
    if ($JavaOptions) { $arguments += @('-JavaOptions', "`"$JavaOptions`"") }
    $process = Start-Process powershell.exe -PassThru -WindowStyle Hidden -ArgumentList $arguments
    return @{ Process = $process; Result = $result; Work = $work }
}
function Get-Outcome($Run, [int]$Seconds = 150) {
    if (-not $Run.Process.WaitForExit($Seconds * 1000)) {
        Stop-Process -Id $Run.Process.Id -Force -ErrorAction SilentlyContinue
        throw "the scenario did not finish within $Seconds s"
    }
    if (-not (Test-Path $Run.Result)) { throw 'the scenario wrote no result' }
    $outcome = Get-Content $Run.Result -Raw | ConvertFrom-Json
    if (-not $outcome.ok) { throw "the scenario failed: $($outcome.error)" }
    return $outcome
}

try {
    # ------------------------------------------------------------------ settings (compiled in this process)
    Add-Type -TypeDefinition ([IO.File]::ReadAllText($source)) -ReferencedAssemblies System.ServiceProcess, System.Xml, System.Xml.Linq
    $hostConfig = [PromptBackup.ServiceHost.HostConfig]
    Check 'settings: durations as WinSW writes them; a bare number is milliseconds' {
        Assert ($hostConfig::ParseDuration('15 sec').TotalMilliseconds -eq 15000) '15 sec'
        Assert ($hostConfig::ParseDuration('1 hour').TotalMinutes -eq 60) '1 hour'
        Assert ($hostConfig::ParseDuration('2 min').TotalSeconds -eq 120) '2 min'
        Assert ($hostConfig::ParseDuration('500 ms').TotalMilliseconds -eq 500) '500 ms'
        Assert ($hostConfig::ParseDuration('250').TotalMilliseconds -eq 250) '250'
        $refused = $false
        try { $hostConfig::ParseDuration('soon') } catch { $refused = $true }
        Assert $refused '"soon" was accepted'
    }
    Check 'settings: %BASE% is the settings file''s folder, other %VARIABLES% come from the environment' {
        $dir = Join-Path $tmp 'settings'
        New-Item -ItemType Directory -Path $dir | Out-Null
        $file = Join-Path $dir 'PromptBackup.xml'
        [IO.File]::WriteAllText($file, @'
<service>
  <id>PromptBackup</id>
  <name>PromptBackup</name>
  <executable>%ProgramData%\java.exe</executable>
  <arguments>-Xmx512m -jar "%BASE%\app.war"</arguments>
  <env name="PORT" value="18080"/>
  <env name="UI_DIR" value="classpath:/static/"/>
  <depend>PromptBackupDB</depend>
  <onfailure action="restart" delay="10 sec"/>
  <log mode="roll-by-size"><sizeThreshold>2048</sizeThreshold><keepFiles>5</keepFiles></log>
</service>
'@)
        $c = $hostConfig::Load($file)
        Assert ($c.Id -eq 'PromptBackup') "id $($c.Id)"
        Assert ($c.Executable -eq (Join-Path $env:ProgramData 'java.exe')) "executable $($c.Executable)"
        Assert ($c.Arguments -eq "-Xmx512m -jar `"$dir\app.war`"") "arguments $($c.Arguments)"
        Assert ($c.WorkingDirectory -eq $dir) "working directory $($c.WorkingDirectory) (default: the settings' folder)"
        Assert ($c.LogPath -eq $dir) "log path $($c.LogPath) (default: the settings' folder)"
        Assert ($c.Environment['PORT'] -eq '18080' -and $c.Environment['UI_DIR'] -eq 'classpath:/static/') 'environment'
        Assert ($c.StopTimeout.TotalSeconds -eq 15) "stop timeout $($c.StopTimeout) (default 15 s)"
        Assert ($c.LogSizeBytes -eq 2048 * 1024 -and $c.KeepFiles -eq 5) "log $($c.LogSizeBytes) / $($c.KeepFiles)"
    }
    Check 'settings: a file without <executable> is refused, naming what is missing' {
        $file = Join-Path $tmp 'settings\broken.xml'
        [IO.File]::WriteAllText($file, '<service><id>PromptBackup</id></service>')
        $message = ''
        try { $hostConfig::Load($file) } catch { $message = $_.Exception.InnerException.Message }
        Assert ($message -match '<executable> is missing') "message: $message"
    }

    # ------------------------------------------------------------------ the app under the host (stand-in Java app)
    $runs = @{}
    foreach ($scenario in 'graceful', 'crash', 'stubborn', 'rolling', 'bytes', 'orphan') { $runs[$scenario] = Start-Scenario $scenario }
    # a small heap, so it runs out soon; and the service's own -XX options
    $runs['oom'] = Start-Scenario 'oom' "-Xmx64m $serviceOptions"

    Check 'run: the app gets its arguments, working folder and environment; stdout and stderr go to their logs' {
        $o = Get-Outcome $runs['graceful']
        Assert ($o.out -match [regex]::Escape("child started: mode=run port=18555 dir=$($runs['graceful'].Work)")) "out: $($o.out)"
        Assert ($o.err -match 'child stderr line') "err: $($o.err)"
        Assert ($o.wrapper -match 'Started the app, process \d+') "wrapper: $($o.wrapper)"
    }
    Check 'stop: Ctrl+C lets Java shut down cleanly, well within the stop timeout, and nothing is left running' {
        $o = Get-Outcome $runs['graceful']
        Assert ($o.out -match 'child stopping gracefully') "the shutdown hook did not run; out: $($o.out)"
        Assert ($o.stopMs -lt 15000) "stop took $($o.stopMs) ms"
        Assert (-not $o.childAlive) 'the app is still running'
        Assert ($o.wrapper -match 'The app has stopped \(exit code') "wrapper: $($o.wrapper)"
        Assert ($o.wrapper -notmatch 'did not stop in time') 'it had to be ended'
    }
    Check 'crash: an app that exits on its own is reported with its exit code' {
        $o = Get-Outcome $runs['crash']
        Assert ($o.exitedOnItsOwn) 'no unexpected exit was signalled'
        Assert ($o.exitCode -eq 7) "exit code $($o.exitCode)"
        Assert ($o.wrapper -match 'The app stopped on its own \(exit code 7\)') "wrapper: $($o.wrapper)"
    }
    Check 'out of memory: with the service''s Java options the app ends at once and is reported like a crash, so Windows starts it again' {
        Assert ($serviceArguments -match '(^| )-Xmx\d+m( |$)') "the service's arguments weren't found in setup-services.ps1: $serviceArguments"
        $o = Get-Outcome $runs['oom']
        Assert ($o.exitedOnItsOwn) "the app kept running after it ran out of memory (options: $serviceOptions); out: $($o.out) err: $($o.err)"
        Assert ($o.exitCode -eq 3) "exit code $($o.exitCode)"
        Assert ($o.wrapper -match 'The app stopped on its own \(exit code 3\)') "wrapper: $($o.wrapper)"
        Assert (($o.out + $o.err) -match 'Terminating due to java\.lang\.OutOfMemoryError') "out: $($o.out) err: $($o.err)"
    }
    Check 'stop: an app that ignores Ctrl+C is ended after the stop timeout' {
        $o = Get-Outcome $runs['stubborn']
        Assert ($o.stopMs -ge 1900 -and $o.stopMs -lt 15000) "stop took $($o.stopMs) ms (timeout 2 s)"
        Assert ($o.wrapper -match 'did not stop in time') "wrapper: $($o.wrapper)"
        Assert (-not $o.childAlive) 'the app is still running'
    }
    Check 'logs: rolled by size, the newest part last written, at most keepFiles older parts' {
        $o = Get-Outcome $runs['rolling']
        $names = @($o.files | ForEach-Object { $_.name })
        foreach ($name in 'TestHost.out.log', 'TestHost.out.1.log', 'TestHost.out.2.log', 'TestHost.out.3.log') {
            Assert ($names -contains $name) "missing $name; files: $($names -join ', ')"
        }
        Assert ($names -notcontains 'TestHost.out.4.log') "kept too many: $($names -join ', ')"
        foreach ($file in $o.files | Where-Object { $_.name -like 'TestHost.out*' }) {
            Assert ($file.size -le 64KB + 8KB) "$($file.name) is $($file.size) bytes (limit 64 KB plus one write)"
        }
        Assert ($o.out -match 'line 2999 x+' -and $o.out -match 'child ready') 'the newest lines are not in TestHost.out.log'
    }
    Check 'logs: the app''s output is kept byte for byte (UTF-8, CR LF)' {
        $o = Get-Outcome $runs['bytes']
        Assert ($o.outHex -match '68 C3 A9 6C 6C 6F 20 E2 9C 93 0D 0A') "bytes: $($o.outHex)"
    }
    Check 'job object: when the host itself dies, the app does not outlive it' {
        $run = $runs['orphan']
        $deadline = (Get-Date).AddSeconds(90)
        while (-not (Test-Path $run.Result) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }
        Assert (Test-Path $run.Result) 'the app did not start'
        Start-Sleep -Milliseconds 300
        $o = Get-Content $run.Result -Raw | ConvertFrom-Json
        Assert ($o.ready) 'the app did not get ready'
        Assert ([bool](Get-Process -Id $o.childPid -ErrorAction SilentlyContinue)) 'the app was not running'
        Stop-Process -Id $run.Process.Id -Force
        $gone = $false
        for ($i = 0; $i -lt 50 -and -not $gone; $i++) {
            Start-Sleep -Milliseconds 200
            $gone = -not (Get-Process -Id $o.childPid -ErrorAction SilentlyContinue)
        }
        Assert $gone "the app (process $($o.childPid)) outlived the host"
    }
} finally {
    foreach ($run in $runs.Values) { Stop-Process -Id $run.Process.Id -Force -ErrorAction SilentlyContinue }
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}

Write-Host ''
Write-Host "$script:passed passed, $script:failed failed"
if ($script:failed) { exit 1 }
exit 0
