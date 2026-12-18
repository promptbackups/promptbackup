# Checks of the installer's PowerShell helpers, no administrator rights needed:
#   powershell -ExecutionPolicy Bypass -File installer\test\installer-scripts.tests.ps1
# Exit code 0 only when every check passed.
$ErrorActionPreference = 'Stop'
$scripts = Join-Path (Split-Path $PSScriptRoot -Parent) 'scripts'
. (Join-Path $scripts 'postgresql-conf.ps1')
. (Join-Path $scripts 'app-env.ps1')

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

$tmp = Join-Path ([IO.Path]::GetTempPath()) "pb-installer-tests-$([guid]::NewGuid())"
New-Item -ItemType Directory -Path $tmp | Out-Null
try {
    # ------------------------------------------------------------------ postgresql.conf
    # initdb writes the Windows locale names in the ANSI code page: "Turkish_Türkiye.1254" has the byte 0xFC (ü)
    $initdbConf = [byte[]](@([Text.Encoding]::ASCII.GetBytes("# initdb`nlc_monetary = 'Turkish_T")) + 0xFC +
        @([Text.Encoding]::ASCII.GetBytes("rkiye.1254'`nlog_timezone = 'Asia/Calcutta'`n")))

    Check 'postgresql.conf keeps every byte initdb wrote (non-ASCII locale names)' {
        $file = Join-Path $tmp 'locale.conf'
        [IO.File]::WriteAllBytes($file, $initdbConf)
        Write-PostgresConf $file (Get-PromptBackupConf (Read-PostgresConf $file) 18432).Text
        $bytes = [IO.File]::ReadAllBytes($file)
        $prefix = $bytes[0..($initdbConf.Length - 1)]
        Assert (-not (Compare-Object $prefix $initdbConf -SyncWindow 0)) 'the bytes before our block changed'
        Assert ($bytes -contains 0xFC) 'the 0xFC byte (ü) was lost'
    }

    Check 'the same port twice changes nothing; another port leaves exactly one port line' {
        $first = Get-PromptBackupConf "# initdb`nport = 5432`n" 18432
        Assert $first.Changed 'first run should add the block'
        Assert ($null -eq $first.PreviousPort) 'no earlier block'
        $again = Get-PromptBackupConf $first.Text 18432
        Assert (-not $again.Changed) 'same port must not change the file'
        $moved = Get-PromptBackupConf $first.Text 18436
        Assert ($moved.PreviousPort -eq 18432) "previous port $($moved.PreviousPort)"
        $ours = @([regex]::Matches($moved.Text, '(?m)^port = \d+') | ForEach-Object { $_.Value })
        Assert ($ours.Count -eq 2 -and $ours[1] -eq 'port = 18436') "port lines: $($ours -join ', ')"
        Assert (([regex]::Matches($moved.Text, 'PromptBackup begin')).Count -eq 1) 'one block only'
    }

    Check 'an unmarked block from an early build is replaced' {
        $old = "# initdb`n`n# ---- PromptBackup: private instance for the PromptBackup app on this computer only`n" +
            "listen_addresses = '127.0.0.1'`nport = 18432`nmax_connections = 30`n"
        $new = Get-PromptBackupConf $old 18440
        Assert ($new.PreviousPort -eq 18432) "previous port $($new.PreviousPort)"
        Assert ($new.Text -notmatch 'PromptBackup: private') 'the old block is still there'
        Assert (([regex]::Matches($new.Text, '(?m)^port = ')).Count -eq 1) 'exactly one port line'
    }
    # ------------------------------------------------------------------ installer sources
    # A shell once turned "\v" into a vertical tab and dropped the other backslashes in PromptBackup.iss, so the port
    # check called "{sys}WindowsPowerShell<VT>1.0powershell.exe" and never ran. Inno compiles such paths happily.
    $installer = Split-Path $PSScriptRoot -Parent
    $sources = @(Get-Item (Join-Path $installer 'PromptBackup.iss')) + @(Get-ChildItem $scripts -Filter '*.ps1')
    Check 'installer sources contain no control characters (a lost backslash escape)' {
        $bad = foreach ($file in $sources) {
            $text = [IO.File]::ReadAllText($file.FullName)
            if ($text -match '[\x00-\x08\x0B\x0C\x0E-\x1F]') { $file.Name }
        }
        Assert (-not $bad) "control characters in: $($bad -join ', ')"
    }
    Check 'PromptBackup.iss: every Inno folder constant is followed by a backslash, not glued to a name' {
        $text = [IO.File]::ReadAllText((Join-Path $installer 'PromptBackup.iss'))
        $glued = @([regex]::Matches($text, '\{(tmp|sys|app|src|commonappdata|autopf|autoprograms|localappdata|userappdata|pf|win)\}[A-Za-z0-9_-]') |
            ForEach-Object { $_.Value })
        Assert ($glued.Count -eq 0) "glued: $($glued -join ', ')"
    }

    # ------------------------------------------------------------------ ports.ps1 -Resolve / -Validate
    $ports = Join-Path $scripts 'ports.ps1'
    function Invoke-Ports([string[]]$Arguments) {
        $out = Join-Path $tmp "ports-$([guid]::NewGuid()).txt"
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ports @Arguments -Out $out | Out-Null
        $code = $LASTEXITCODE
        $result = @{ exit = $code }
        if (Test-Path $out) {
            foreach ($line in (Get-Content $out)) {
                $i = $line.IndexOf('=')
                if ($i -gt 0) { $result[$line.Substring(0, $i)] = $line.Substring($i + 1) }
            }
        }
        return $result
    }
    function Get-FreePort {
        $l = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0)
        $l.Start(); $p = $l.LocalEndpoint.Port; $l.Stop()
        return $p
    }
    # a real listener held by this PowerShell process: "another program" unless -AppDir is PowerShell's folder
    $listener = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    $busy = $listener.LocalEndpoint.Port
    $ownerDir = Split-Path (Get-Process -Id $PID).Path -Parent
    $free = Get-FreePort
    $free2 = Get-FreePort
    while ($free2 -eq $free) { $free2 = Get-FreePort }
    try {
        Check 'resolve: free default ports stay, nothing to ask' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', $free, '-DbPort', $free2)
            Assert ($r.app -eq "$free" -and $r.db -eq "$free2") "got $($r.app)/$($r.db)"
            Assert ($r.ask -eq '0' -and -not $r.error) "ask=$($r.ask) error=$($r.error)"
        }
        Check 'resolve: a default port used by another program is replaced and the user is asked' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', $busy, '-DbPort', $free)
            Assert ($r.app -ne "$busy" -and [int]$r.app -ge 1024 -and $r.app -ne "$free") "app=$($r.app)"
            Assert ($r.ask -eq '1' -and $r.note -match "$busy" -and $r.note -match 'powershell') "note=$($r.note)"
        }
        Check 'resolve: a port held by a program in the install folder counts as free (an update)' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', $busy, '-DbPort', $free, '-AppDir', $ownerDir)
            Assert ($r.app -eq "$busy" -and $r.ask -eq '0' -and -not $r.error) "app=$($r.app) ask=$($r.ask) error=$($r.error)"
        }
        Check 'resolve: an explicit (/APPPORT) busy port is an error naming the program, not replaced' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', $busy, '-DbPort', $free, '-ExplicitApp')
            Assert ($r.app -eq "$busy") "app=$($r.app)"
            Assert ($r.error -match "$busy" -and $r.error -match 'powershell') "error=$($r.error)"
        }
        Check 'resolve: an explicit port outside 1024-65535 is an error' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', '80', '-DbPort', $free, '-ExplicitApp')
            Assert ($r.error -match '1024' -and $r.error -match '65535') "error=$($r.error)"
        }
        Check 'resolve: an explicit app port equal to the default database port moves the database port' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', $free, '-DbPort', $free, '-ExplicitApp')
            Assert ($r.app -eq "$free" -and $r.db -ne "$free" -and [int]$r.db -ge 1024 -and -not $r.error) "app=$($r.app) db=$($r.db) error=$($r.error)"
        }
        Check 'resolve: two equal explicit ports are an error' {
            $r = Invoke-Ports @('-Resolve', '-AppPort', $free, '-DbPort', $free, '-ExplicitApp', '-ExplicitDb')
            Assert ($r.error -match 'different') "error=$($r.error)"
        }
        Check 'validate: free distinct ports pass; busy, equal or out-of-range ones fail with a reason' {
            $ok = Invoke-Ports @('-Validate', '-AppPort', $free, '-DbPort', $free2)
            Assert ($ok.exit -eq 0 -and -not $ok.error) "exit=$($ok.exit) error=$($ok.error)"
            $taken = Invoke-Ports @('-Validate', '-AppPort', $busy, '-DbPort', $free2)
            Assert ($taken.exit -eq 1 -and $taken.error -match "$busy" -and $taken.error -match 'powershell') "error=$($taken.error)"
            $ours = Invoke-Ports @('-Validate', '-AppPort', $busy, '-DbPort', $free2, '-AppDir', $ownerDir)
            Assert ($ours.exit -eq 0) "own port: exit=$($ours.exit) error=$($ours.error)"
            Assert ((Invoke-Ports @('-Validate', '-AppPort', $free, '-DbPort', $free)).exit -eq 1) 'equal ports passed'
            Assert ((Invoke-Ports @('-Validate', '-AppPort', '80', '-DbPort', $free)).exit -eq 1) 'port 80 passed'
        }
    } finally {
        $listener.Stop()
    }

    # ------------------------------------------------------------------ the app's settings file (.env)
    $db = [ordered]@{ DB_URL = 'jdbc:postgresql://127.0.0.1:18432/promptbackup'; DB_USERNAME = 'promptbackup'; DB_PASSWORD = 'new-secret' }

    Check '.env: a first install writes just the database login' {
        $text = Get-AppEnv '' $db
        Assert ($text -eq "DB_URL=jdbc:postgresql://127.0.0.1:18432/promptbackup`nDB_USERNAME=promptbackup`nDB_PASSWORD=new-secret`n") "text=$text"
    }
    Check '.env: an update keeps the settings a person added, in their order' {
        $before = "DB_URL=jdbc:postgresql://127.0.0.1:18440/promptbackup`nDB_USERNAME=promptbackup`nDB_PASSWORD=old-secret`n" +
            "# my settings`nPROMPTSTORE_BACKUP_CRON=0 0 23 * * *`n`npromptstore.backup.dir=D:/PromptBackup backups`n"
        $text = Get-AppEnv $before $db
        $lines = $text -split "`n"
        Assert ($lines[0] -eq 'DB_URL=jdbc:postgresql://127.0.0.1:18432/promptbackup' -and $lines[2] -eq 'DB_PASSWORD=new-secret') "text=$text"
        Assert ($text -notmatch 'old-secret' -and $text -notmatch '18440') "old database values left: $text"
        Assert ($text.EndsWith("# my settings`nPROMPTSTORE_BACKUP_CRON=0 0 23 * * *`n`npromptstore.backup.dir=D:/PromptBackup backups`n")) "text=$text"
    }
    Check '.env: Windows line endings, a byte order mark and repeated database lines' {
        $before = [string][char]0xFEFF + "DB_PASSWORD=a`r`nKEEP_ME=1`r`nDB_PASSWORD=b`r`nDB_URL=x`r`n"
        $text = Get-AppEnv $before $db
        Assert (([regex]::Matches($text, '(?m)^DB_PASSWORD=')).Count -eq 1) "text=$text"
        Assert ($text -match "(?m)^KEEP_ME=1`$" -and $text -notmatch "`r" -and $text[0] -ne [char]0xFEFF) "text=$text"
    }
    Check '.env: a file with only a person''s settings gets the database login on top' {
        $text = Get-AppEnv "PROMPTSTORE_BACKUP_CRON=-" $db
        Assert ($text -eq "DB_URL=jdbc:postgresql://127.0.0.1:18432/promptbackup`nDB_USERNAME=promptbackup`nDB_PASSWORD=new-secret`nPROMPTSTORE_BACKUP_CRON=-`n") "text=$text"
    }

    # ------------------------------------------------------------------ Start menu: "PromptBackup - Connect AI tools"
    # A Microsoft Store install is silent: nobody sees the setup's "Connect Claude Code..." box. This Start-menu item
    # connects the AI tools later (also ones installed after PromptBackup), as the person who clicks it.
    . (Join-Path $scripts 'connect-ai-tools.ps1')
    Check 'connect: runs the app''s "setup integrations" for this person, with the installation''s address' {
        $a = @(Get-ConnectArguments -AppDir 'C:\Program Files\PromptBackup' -Server 'http://localhost:18093')
        $expected = @('-jar', 'C:\Program Files\PromptBackup\prompt-store.war', 'setup', 'integrations', '--server',
            'http://localhost:18093', '--installer', '--log')
        Assert (($a -join '|') -eq ($expected -join '|')) "arguments: $($a -join ' ')"
    }
    Check 'connect: what was connected and what is left, in plain words' {
        $r = Format-ConnectResult -ExitCode 0 -Lines @('done: Claude Code: MCP server prompt-backup (user scope)',
            'to do: Claude Desktop: quit it first', 'Next: restart Claude Code and Claude Desktop.')
        $expected = "Connected:`n- Claude Code: MCP server prompt-backup (user scope)`n`nStill to do:`n" +
            "- Claude Desktop: quit it first`n`nNext: restart Claude Code and Claude Desktop."
        Assert ($r.Text -eq $expected) "text: $($r.Text)"
        Assert ($r.Icon -eq 'Warning') "icon: $($r.Icon)"
        $ok = Format-ConnectResult -ExitCode 0 -Lines @('done: VS Code: Copilot MCP server', 'Next: reload VS Code.')
        Assert ($ok.Icon -eq 'Information') "icon: $($ok.Icon)"
    }
    Check 'connect: no AI tool found is said plainly, without command-line options' {
        $r = Format-ConnectResult -ExitCode 0 -Lines @('No Claude Code, VS Code, IntelliJ Copilot or Claude Desktop settings ' +
            'found for C:\Users\a - nothing to connect (run this again after installing one; --all sets them up anyway).')
        Assert ($r.Text -notmatch '--all') "text: $($r.Text)"
        Assert ($r.Text -match 'then open PromptBackup - Connect AI tools again') "text: $($r.Text)"
        Assert ($r.Icon -eq 'Information') "icon: $($r.Icon)"
    }
    Check 'connect: a run that fails says so, with the app''s words and where the log is' {
        $r = Format-ConnectResult -ExitCode 1 -Lines @('Setup integrations failed: access denied')
        Assert ($r.Icon -eq 'Error') "icon: $($r.Icon)"
        Assert ($r.Text -like 'PromptBackup could not connect your AI tools.*Setup integrations failed: access denied*setup-integrations.log*') "text: $($r.Text)"
        $silent = Format-ConnectResult -ExitCode 1 -Lines @()
        Assert ($silent.Text -like 'PromptBackup could not connect your AI tools.*') "text: $($silent.Text)"
    }
    Check 'connect: the Start-menu run hands the address to the app and shows its answer (java stand-in)' {
        $fake = Join-Path $tmp 'fake-java.cmd'
        [IO.File]::WriteAllText($fake, "@echo off`r`necho done: Claude Code: got %*`r`nexit /b 0`r`n")
        $out = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $scripts 'connect-ai-tools.ps1') `
            -Server 'http://localhost:18093' -AppDir $tmp -Java $fake -NoDialog
        $code = $LASTEXITCODE
        $text = $out -join "`n"
        Assert ($code -eq 0) "exit $code, output: $text"
        Assert ($text -match '(?m)^Connected:$') "output: $text"
        Assert ($text -match 'setup integrations --server http://localhost:18093 --installer --log') "output: $text"
    }
    # Claude Code sessions kept automatically (PBACKUP-10): Claude Code's SessionEnd hook hands them to PromptBackup.
    $keepScript = Join-Path $scripts 'keep-claude-code-sessions.ps1'
    . $keepScript
    $sandbox = Join-Path $tmp 'keep'
    $projects = Join-Path $sandbox '.claude\projects'
    function New-Session([string]$Relative, [DateTime]$At, [string]$Text = '{"type":"user"}') {
        $file = Join-Path $projects $Relative
        New-Item -ItemType Directory -Force -Path (Split-Path $file) | Out-Null
        [IO.File]::WriteAllText($file, $Text)
        (Get-Item -LiteralPath $file).LastWriteTimeUtc = $At
        return $file
    }
    function Get-FreePort {
        $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, 0)
        $listener.Start()
        $port = $listener.LocalEndpoint.Port
        $listener.Stop()
        return $port
    }
    # a stand-in for PromptBackup on 127.0.0.1: answers each request with the next status and notes what it got
    function Start-FakePromptBackup([int[]]$Statuses, [string]$Notes) {
        $port = Get-FreePort
        $job = Start-Job -ArgumentList $port, $Statuses, $Notes -ScriptBlock {
            param($port, $statuses, $notes)
            $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, $port)
            $listener.Start()
            Add-Content -LiteralPath $notes -Value 'ready'
            try {
                foreach ($status in $statuses) {
                    $client = $listener.AcceptTcpClient()
                    try {
                        $stream = $client.GetStream()
                        $buffer = New-Object byte[] 65536
                        $data = New-Object IO.MemoryStream
                        $end = -1
                        while ($end -lt 0) {
                            $n = $stream.Read($buffer, 0, $buffer.Length)
                            if ($n -le 0) { break }
                            $data.Write($buffer, 0, $n)
                            $end = [Text.Encoding]::ASCII.GetString($data.ToArray()).IndexOf("`r`n`r`n")
                        }
                        $head = [Text.Encoding]::ASCII.GetString($data.ToArray(), 0, $end)
                        $length = 0
                        if ($head -match '(?im)^Content-Length:\s*(\d+)') { $length = [int]$Matches[1] }
                        while ($data.Length -lt $end + 4 + $length) {
                            $n = $stream.Read($buffer, 0, $buffer.Length)
                            if ($n -le 0) { break }
                            $data.Write($buffer, 0, $n)
                        }
                        Add-Content -LiteralPath $notes -Value "$(($head -split "`r`n")[0]) $length"
                        $body = if ($status -eq 200) { '{"added":2}' } else { '{"detail":"no"}' }
                        $reply = [Text.Encoding]::ASCII.GetBytes("HTTP/1.1 $status X`r`nContent-Type: application/json`r`n" +
                            "Content-Length: $($body.Length)`r`nConnection: close`r`n`r`n$body")
                        $stream.Write($reply, 0, $reply.Length)
                        $stream.Flush()
                    } finally { $client.Close() }
                }
            } finally { $listener.Stop() }
        }
        $deadline = (Get-Date).AddSeconds(30)
        while (-not ((Test-Path $Notes) -and (Get-Content $Notes) -contains 'ready') -and (Get-Date) -lt $deadline) {
            Start-Sleep -Milliseconds 100
        }
        return @{ Job = $job; Server = "http://127.0.0.1:$port" }
    }
    function Get-Requests([string]$Notes) { return @(Get-Content $Notes | Where-Object { $_ -ne 'ready' }) }

    $t0 = [DateTime]::UtcNow.AddDays(-3)
    $old = New-Session 'C--work-shop\old.jsonl' $t0
    $new = New-Session 'C--work-blog\new.jsonl' $t0.AddDays(2)
    $mid = New-Session 'C--work-shop\mid.jsonl' $t0.AddDays(1)
    $sub = New-Session 'C--work-shop\mid\subagents\agent-1.jsonl' $t0.AddDays(1)
    $empty = New-Session 'C--work-shop\empty.jsonl' $t0.AddDays(1) ''
    $other = New-Session 'C--work-shop\notes.json' $t0.AddDays(1)
    $outside = Join-Path $tmp 'outside.jsonl'
    [IO.File]::WriteAllText($outside, 'x')
    $stamp = Join-Path $sandbox 'AppData\Local\PromptBackup\claude-code-sessions.txt'
    $fakeJava = Join-Path $tmp 'fake-java-keep.cmd'
    $javaArgs = Join-Path $tmp 'fake-java-keep.args'
    [IO.File]::WriteAllText($fakeJava, "@echo off`r`necho %* > `"$javaArgs`"`r`nexit /b 0`r`n")

    Check 'keep: sessions go only to PromptBackup on this computer, at 127.0.0.1' {
        Assert ((Get-LoopbackServer 'http://localhost:18093') -eq 'http://127.0.0.1:18093') 'localhost'
        Assert ((Get-LoopbackServer 'http://127.0.0.1:18080/') -eq 'http://127.0.0.1:18080') '127.0.0.1'
        Assert ((Get-LoopbackServer 'http://[::1]:18080') -eq 'http://127.0.0.1:18080') '::1'
        foreach ($elsewhere in 'http://192.168.1.43:18080', 'https://localhost:18080', 'http://promptbackups.com', 'no url', '') {
            Assert ($null -eq (Get-LoopbackServer $elsewhere)) "accepted '$elsewhere'"
        }
    }
    Check 'keep: Claude Code''s projects folder, or CLAUDE_CONFIG_DIR''s when that is set' {
        $before = $env:CLAUDE_CONFIG_DIR
        try {
            $env:CLAUDE_CONFIG_DIR = ''
            $default = Get-ClaudeProjectsDir ''
            Assert ($default -eq (Join-Path $env:USERPROFILE '.claude\projects')) "default: $default"
            $env:CLAUDE_CONFIG_DIR = 'D:\claude-config'
            Assert ((Get-ClaudeProjectsDir '') -eq 'D:\claude-config\projects') "config dir: $(Get-ClaudeProjectsDir '')"
            Assert ((Get-ClaudeProjectsDir 'C:\sandbox') -eq 'C:\sandbox\.claude\projects') 'a sandbox home'
        } finally { $env:CLAUDE_CONFIG_DIR = $before }
    }
    Check 'keep: only Claude Code''s session files are read: a .jsonl in its projects folder, not a subagent''s' {
        Assert (Test-SessionFile $old $projects) 'a session'
        Assert (Test-SessionFile ($old -replace '\\', '/') $projects) 'a session written with forward slashes'
        Assert (-not (Test-SessionFile $sub $projects)) 'a subagent''s'
        Assert (-not (Test-SessionFile $other $projects)) 'a .json file'
        Assert (-not (Test-SessionFile $outside $projects)) 'outside the projects folder'
        Assert (-not (Test-SessionFile (Join-Path $projects '..\..\..\outside.jsonl') $projects)) 'out of it through ..'
        Assert (-not (Test-SessionFile (Join-Path $projects 'C--x\gone.jsonl') $projects)) 'a missing file'
    }
    Check 'keep: every session the first time, oldest first; then those changed since, and the one that ended' {
        $all = @(Get-SessionsToKeep $projects $null)
        Assert (($all -join '|') -eq (@($old, $mid, $new) -join '|')) "the first time: $($all -join ', ')"
        $since = @(Get-SessionsToKeep $projects $t0.AddHours(36))
        Assert (($since -join '|') -eq $new) "since: $($since -join ', ')"
        $ended = @(Get-SessionsToKeep $projects $t0.AddDays(5) ($old -replace '\\', '/'))
        Assert (($ended -join '|') -eq $old) "the session that ended: $($ended -join ', ')"
        Assert (@(Get-SessionsToKeep $projects $t0.AddDays(5) $outside).Count -eq 0) 'a transcript outside the projects folder'
        Assert (@(Get-SessionsToKeep (Join-Path $tmp 'no-claude') $null).Count -eq 0) 'no Claude Code at all'
    }
    Check 'keep: the hook''s input names the session that ended' {
        $hookJson = '{"session_id":"a","transcript_path":"C:\\x\\a.jsonl","hook_event_name":"SessionEnd","reason":"other"}'
        Assert ((Get-HookTranscript $hookJson) -eq 'C:\x\a.jsonl') 'transcript_path'
        Assert ((Get-HookTranscript '') -eq '') 'no input'
        Assert ((Get-HookTranscript 'not json') -eq '') 'not JSON'
        Assert ((Get-HookTranscript '{"transcript_path":5}') -eq '') 'not a path'
    }
    Check 'keep: the hand-over is started hidden, every path quoted' {
        $a = Get-BackgroundArguments -Script 'C:\Program Files\PromptBackup\scripts\keep-claude-code-sessions.ps1' `
            -Server 'http://127.0.0.1:18080' -Transcript 'C:\Users\a b\.claude\projects\x\s.jsonl' -TurnOn $true `
            -HomeDir 'C:\sand box\' -AppDir 'C:\Program Files\PromptBackup' -Java ''
        $expected = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File ' +
            '"C:\Program Files\PromptBackup\scripts\keep-claude-code-sessions.ps1" -Server http://127.0.0.1:18080 ' +
            '-Background -AppDir "C:\Program Files\PromptBackup" -Transcript "C:\Users\a b\.claude\projects\x\s.jsonl" ' +
            '-TurnOn -HomeDir "C:\sand box\\"'
        Assert (($a -join ' ') -eq $expected) "arguments: $($a -join ' ')"
    }
    Check 'keep: turned off, the hook runs the app''s setup for itself alone' {
        $a = @(Get-RemoveHookArguments -AppDir 'C:\Program Files\PromptBackup' -HomeDir '')
        $expected = @('-jar', 'C:\Program Files\PromptBackup\prompt-store.war', 'setup', 'integrations', '--remove',
            '--only', 'CLAUDE_SESSION_HOOK', '--installer', '--log')
        Assert (($a -join '|') -eq ($expected -join '|')) "arguments: $($a -join ' ')"
    }
    Check 'keep: a run hands over every session, then only what changed; turned off, the hook takes itself out' {
        $notes = Join-Path $tmp 'keep-1.txt'
        $fake = Start-FakePromptBackup @(200, 200, 200) $notes
        try {
            $first = Invoke-KeepSessions -Server $fake.Server -Transcript '' -TurnOn $false -HomeDir $sandbox -AppDir $tmp -Java $fakeJava
        } finally { $fake.Job | Wait-Job -Timeout 30 | Out-Null; $fake.Job | Remove-Job -Force }
        Assert ($first -eq '3 of 3 sessions handed over, 6 new chats') "first run: $first"
        $requests = Get-Requests $notes
        Assert ($requests.Count -eq 3) "requests: $($requests -join '; ')"
        Assert ($requests[0] -match '^POST /api/claude-code/sessions\?round=([0-9a-f]{32}) HTTP/1\.1 15$') "request: $($requests[0])"
        $round = $Matches[1]
        Assert (@($requests | Where-Object { $_ -like "*round=$round *" }).Count -eq 3) 'one round for the whole run'
        Assert (Test-Path $stamp) 'no stamp after a good run'
        $again = Invoke-KeepSessions -Server 'http://127.0.0.1:9' -Transcript '' -TurnOn $false -HomeDir $sandbox -AppDir $tmp -Java $fakeJava
        Assert ($again -eq '0 of 0 sessions handed over, 0 new chats') "nothing changed: $again"

        (Get-Item -LiteralPath $mid).LastWriteTimeUtc = [DateTime]::UtcNow.AddMinutes(1)
        $before = [IO.File]::ReadAllText($stamp)
        $stopped = Invoke-KeepSessions -Server "http://127.0.0.1:$(Get-FreePort)" -Transcript '' -TurnOn $false -HomeDir $sandbox -AppDir $tmp -Java $fakeJava
        Assert ($stopped -like '*not running*the next run catches up') "PromptBackup stopped: $stopped"
        Assert ([IO.File]::ReadAllText($stamp) -eq $before) 'the stamp moved though nothing was handed over'

        $notes = Join-Path $tmp 'keep-2.txt'
        $fake = Start-FakePromptBackup @(409, 200) $notes
        try {
            $off = Invoke-KeepSessions -Server $fake.Server -Transcript '' -TurnOn $false -HomeDir $sandbox -AppDir $tmp -Java $fakeJava
        } finally { $fake.Job | Wait-Job -Timeout 30 | Out-Null; $fake.Job | Remove-Job -Force }
        Assert ($off -like 'keeping is turned off*took itself out*') "turned off: $off"
        $requests = Get-Requests $notes
        Assert ($requests[1] -like 'POST /api/claude-code/keeping/hook-removed *') "requests: $($requests -join '; ')"
        $removal = [IO.File]::ReadAllText($javaArgs)
        Assert ($removal -like "*setup integrations --remove --only CLAUDE_SESSION_HOOK --installer --log --home $sandbox*") "setup: $removal"
        Assert ([IO.File]::ReadAllText($stamp) -eq $before) 'the stamp moved though keeping is off'
    }
    Check 'keep: the hook returns in under 1.5 s with PromptBackup stopped, and the hand-over leaves Claude Code''s output alone' {
        $log = Join-Path $sandbox 'AppData\Local\PromptBackup\claude-code-sessions.log'
        $logged = if (Test-Path $log) { @(Get-Content $log).Count } else { 0 }
        $start = New-Object Diagnostics.ProcessStartInfo (Join-Path $PSHOME 'powershell.exe')
        $start.Arguments = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$keepScript`" " +
            "-Server http://localhost:$(Get-FreePort) -HomeDir `"$sandbox`""
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $start.RedirectStandardInput = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $hook = [Diagnostics.Process]::Start($start)
        $hook.StandardInput.Write('{"session_id":"s","transcript_path":' + (ConvertTo-Json $mid) + ',"hook_event_name":"SessionEnd","reason":"other"}')
        $hook.StandardInput.Close()
        $out = $hook.StandardOutput.ReadToEnd() # like Claude Code: until no process holds the output open any more
        $err = $hook.StandardError.ReadToEnd()
        $hook.WaitForExit()
        $watch.Stop()
        Assert ($hook.ExitCode -eq 0) "exit $($hook.ExitCode): $out $err"
        Assert ($watch.ElapsedMilliseconds -lt 1500) "the hook took $($watch.ElapsedMilliseconds) ms"
        $deadline = (Get-Date).AddSeconds(30)
        while (-not ((Test-Path $log) -and @(Get-Content $log).Count -gt $logged) -and (Get-Date) -lt $deadline) {
            Start-Sleep -Milliseconds 200
        }
        $line = if (Test-Path $log) { @(Get-Content $log)[-1] } else { '' }
        Assert ($line -like '*not running*the next run catches up') "the hand-over's log: $line"
    }
    Check 'PromptBackup.iss: the Start menu offers "PromptBackup - Connect AI tools" with the app''s port, no console' {
        $lines = [IO.File]::ReadAllLines((Join-Path $installer 'PromptBackup.iss'))
        $line = @($lines | Where-Object { $_ -like 'Name: "{autoprograms}\PromptBackup - Connect AI tools";*' })
        Assert ($line.Count -eq 1) 'no Start-menu item "PromptBackup - Connect AI tools"'
        Assert ($line[0] -match 'connect-ai-tools\.ps1') 'it does not run connect-ai-tools.ps1'
        Assert ($line[0] -match '-Server http://localhost:\{code:AppPortText\}') 'it does not pass the app''s port'
        Assert ($line[0] -match '-WindowStyle Hidden') 'it would show a console window'
        $text = $lines -join "`n"
        Assert ($text -match 'connect Claude Code, GitHub Copilot and Claude Desktop later, open PromptBackup - Connect AI tools from the Start menu') `
            'the finished page does not point to the Start-menu item when the box was left unticked'
    }
    Check 'PromptBackup.iss: an install whose services did not start ends with exit code 10, not 0 (silent Store installs)' {
        $text = [IO.File]::ReadAllText((Join-Path $installer 'PromptBackup.iss'))
        Assert ($text -match '(?s)function GetCustomSetupExitCode: Integer;.*?if ServicesFailed then\s+Result := 10;') `
            'no exit code 10 when the services did not start'
    }

    # ------------------------------------------------------------------ signatures (Microsoft Store policy 10.2.9)
    # The Store takes a setup only when it and every program file in it carry a valid signature of their own.
    . (Join-Path $installer 'signatures.ps1')
    Check 'signatures: every program file needs a valid signature of its own; other files are not checked' {
        $dir = Join-Path $tmp 'payload'
        New-Item -ItemType Directory -Path (Join-Path $dir 'bin') -Force | Out-Null
        foreach ($name in 'bin\signed.dll', 'bin\catalog.exe', 'unsigned.EXE', 'expired.sys', 'readme.txt', 'app.war') {
            [IO.File]::WriteAllText((Join-Path $dir $name), 'x')
        }
        $fake = {
            param($Path)
            switch (Split-Path $Path -Leaf) {
                'signed.dll' { [pscustomobject]@{ Status = 'Valid'; SignatureType = 'Authenticode' } }
                'catalog.exe' { [pscustomobject]@{ Status = 'Valid'; SignatureType = 'Catalog' } }
                'expired.sys' { [pscustomobject]@{ Status = 'HashMismatch'; SignatureType = 'Authenticode' } }
                default { [pscustomobject]@{ Status = 'NotSigned'; SignatureType = 'None' } }
            }
        }
        $found = @(Find-UnsignedFiles -Dir $dir -GetSignature $fake | ForEach-Object { "$($_.Path)=$($_.Status)" } | Sort-Object)
        $expected = @('bin\catalog.exe=Valid (Catalog)', 'expired.sys=HashMismatch', 'unsigned.EXE=NotSigned')
        Assert (($found -join ',') -eq ($expected -join ',')) "found: $($found -join ', ')"
    }
    Check 'signatures: a file Windows itself finds unsigned is reported (real check, no certificate needed)' {
        $dir = Join-Path $tmp 'payload-real'
        New-Item -ItemType Directory -Path $dir -Force | Out-Null
        [IO.File]::WriteAllBytes((Join-Path $dir 'plain.dll'), [byte[]](0x4D, 0x5A, 0, 0))
        $found = @(Find-UnsignedFiles -Dir $dir)
        Assert ($found.Count -eq 1 -and $found[0].Path -eq 'plain.dll') "found: $($found | ForEach-Object Path)"
    }
    Check 'build.ps1: a -Release build stops when a program file in the setup is unsigned' {
        $text = [IO.File]::ReadAllText((Join-Path $installer 'build.ps1'))
        Assert ($text -match "\. \(Join-Path \`$here 'signatures\.ps1'\)") 'build.ps1 does not load signatures.ps1'
        Assert ($text -match 'Find-UnsignedFiles \$payload') 'build.ps1 does not check the payload'
    }

    # ------------------------------------------------------------------ the service host (it replaced WinSW)
    # Its behaviour: installer\test\service-host.tests.ps1; as a real Windows service: installer\test\setup-e2e.ps1.
    Check 'build.ps1: service\PromptBackup.exe is compiled from installer\service, nothing is downloaded for it' {
        $text = [IO.File]::ReadAllText((Join-Path $installer 'build.ps1'))
        Assert ($text -match "Join-Path \`$here 'service\\PromptBackupService\.cs'") 'the host is not compiled from installer\service'
        Assert ($text -notmatch '(?i)winsw') 'build.ps1 still mentions WinSW'
        $components = Get-Content (Join-Path $installer 'components.json') -Raw | ConvertFrom-Json
        Assert (-not $components.PSObject.Properties['winsw']) 'components.json still pins WinSW'
    }
    Check 'setup-services.ps1: the app service starts with Windows after the database and restarts after a failure' {
        $text = [IO.File]::ReadAllText((Join-Path $scripts 'setup-services.ps1'))
        Assert ($text -notmatch '(?i)winsw') 'setup-services.ps1 still uses WinSW'
        Assert ($text -match 'New-Service [^\r\n]*-StartupType Automatic -DependsOn \$DbService') 'not registered to start automatically after the database'
        Assert ($text -match 'start= auto depend= %PB_DEP%') 'an update does not set the start mode and the dependency again'
        Assert ($text -match 'sc\.exe failure \$AppService reset= 3600 actions= restart/10000/restart/30000/restart/60000') 'no restarts after a failure'
        Assert ($text -match 'sc\.exe failureflag \$AppService 1') 'a stop with an error would not count as a failure'
    }
    Check 'WinSW is gone: no license file for it, the notices do not list it' {
        Assert (-not (Test-Path (Join-Path $installer 'licenses\components\WinSW-2.12.0-LICENSE.txt'))) 'WinSW license file'
        Assert ([IO.File]::ReadAllText((Join-Path $installer 'THIRD-PARTY-NOTICES.txt')) -notmatch '(?i)winsw') 'the notices list WinSW'
    }
} finally {
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}

Write-Host ''
Write-Host "$script:passed passed, $script:failed failed"
if ($script:failed) { exit 1 }
exit 0
