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
        Assert ($r.Text -match 'Codex CLI' -and $r.Text -match 'Gemini CLI') "it doesn't name Codex and Gemini: $($r.Text)"
        Assert ($r.Icon -eq 'Information') "icon: $($r.Icon)"
    }
    Check 'connect: the answer of this version, which also looks for Codex CLI and Gemini CLI, reads the same' {
        $r = Format-ConnectResult -ExitCode 0 -Lines @('No Claude Code, VS Code, IntelliJ Copilot, Claude Desktop, ' +
            'Codex CLI or Gemini CLI settings found for C:\Users\a - nothing to connect (run this again after installing ' +
            'one; --all sets them up anyway).')
        Assert ($r.Text -notmatch '--all' -and $r.Text -match 'then open PromptBackup - Connect AI tools again') "text: $($r.Text)"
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
        Assert ($text -match 'connect Claude Code, GitHub Copilot, Claude Desktop, Codex CLI or Gemini CLI later, open PromptBackup - Connect AI tools from the Start menu') `
            'the finished page does not point to the Start-menu item when the box was left unticked'
    }
    # PBACKUP-50: the setup connects Codex CLI and Gemini CLI too, and says so wherever it names what it connects
    Check 'PromptBackup.iss: the setup says it connects Codex CLI and Gemini CLI too' {
        $lines = [IO.File]::ReadAllLines((Join-Path $installer 'PromptBackup.iss'))
        foreach ($start in 'Name: "integrations"; Description:*', 'Name: "{autoprograms}\PromptBackup - Connect AI tools";*',
                '*are connected where installed: restart them*') {
            $line = @($lines | Where-Object { $_ -like $start })
            Assert ($line.Count -eq 1 -and $line[0] -match 'Codex CLI' -and $line[0] -match 'Gemini CLI') "$start : $line"
        }
    }
    # PBACKUP-44: VS Code's Copilot and the Copilot CLI share one settings file, so connecting one connects the other
    Check 'PromptBackup.iss: the setup says that connecting Copilot in VS Code connects the Copilot CLI too' {
        $lines = [IO.File]::ReadAllLines((Join-Path $installer 'PromptBackup.iss'))
        $task = @($lines | Where-Object { $_ -like 'Name: "integrations"; Description:*' })
        Assert ($task.Count -eq 1 -and $task[0] -match 'Copilot CLI') "the task: $task"
        $finished = @($lines | Where-Object { $_ -match 'are connected where installed: restart them' })
        # the finish page can't tell whether VS Code is there, and without it the Copilot CLI is not connected
        Assert ($finished.Count -eq 1 -and $finished[0] -match '\(with VS Code, the Copilot CLI too\)') "the finished page: $finished"
    }
    Check 'PromptBackup.iss: an install whose services did not start ends with exit code 10, not 0 (silent Store installs)' {
        $text = [IO.File]::ReadAllText((Join-Path $installer 'PromptBackup.iss'))
        Assert ($text -match '(?s)function GetCustomSetupExitCode: Integer;.*?if ServicesFailed then\s+Result := 10;') `
            'no exit code 10 when the services did not start'
    }

    # ------------------------------------------------------------------ Start menu: "PromptBackup - Allow backup copies"
    # Backup copies (PBACKUP-14): the service runs as LocalService, which can't write to a person's own folders. This
    # Start-menu item gives the service's own SID (NT SERVICE\PromptBackup) "Modify" on the one folder chosen in Backup
    # & restore, after Windows asks (UAC). Here a service that is on every Windows PC stands in for PromptBackup's (its
    # SID is one Windows knows, as icacls and Get-Acl need); everything happens in throwaway folders.
    . (Join-Path $scripts 'allow-backup-copies.ps1')
    $allow = Join-Path $tmp 'allow'
    $noRules = @{ Protected = @(); ProfilesDir = 'Q:\NoProfiles'; PathFolders = @() }
    $serviceSid = Get-ServiceSid 'EventLog'
    $copiesDir = Join-Path $allow 'drive\PromptBackup copies'
    New-Item -ItemType Directory -Force -Path $copiesDir | Out-Null
    # the full name of every part (a runner's TEMP can be C:\Users\RUNNER~1\...), and a program that keeps a folder open
    Add-Type -Namespace PbInstallerTests -Name LongPath -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
public static extern uint GetLongPathName(string shortPath, System.Text.StringBuilder longPath, uint size);
[System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode, SetLastError = true)]
public static extern Microsoft.Win32.SafeHandles.SafeFileHandle CreateFileW(string name, uint access, uint share, System.IntPtr security, uint disposition, uint flags, System.IntPtr template);
'@
    function Get-LongPath([string]$Path) {
        $buffer = New-Object Text.StringBuilder 32768
        if ([PbInstallerTests.LongPath]::GetLongPathName($Path, $buffer, 32768) -eq 0) { throw "no long name for $Path" }
        return $buffer.ToString().TrimEnd('\')
    }
    $realCopies = Get-LongPath $copiesDir
    function Get-SidRules([string]$Path, [string]$Sid, [bool]$Inherited) {
        $acl = Get-Acl -LiteralPath $Path
        return @($acl.GetAccessRules((-not $Inherited), $Inherited, [Security.Principal.SecurityIdentifier]) |
                Where-Object { $_.IdentityReference.Value -eq $Sid })
    }
    function Get-AnySidRules([string]$Path, [string]$Sid) {
        return @(Get-SidRules $Path $Sid $false) + @(Get-SidRules $Path $Sid $true)
    }
    function Get-OtherRules([string]$Path) {
        $acl = Get-Acl -LiteralPath $Path
        return @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) |
                Where-Object { $_.IdentityReference.Value -ne $serviceSid } |
                ForEach-Object { "$($_.IdentityReference.Value) $($_.AccessControlType) $($_.FileSystemRights) $($_.InheritanceFlags) $($_.PropagationFlags) $($_.IsInherited)" })
    }
    <#
        What everyone but the service may do, as Windows reads the entries: per person or group, allowed or denied, the
        rights on the folder itself, on folders made in it and on files in it (generic rights spelled out). Unlike the
        entries themselves, this doesn't change when Windows writes the same access in another order or shape (one
        entry split in two, two merged), as it may when icacls writes the folder's entries back.
    #>
    function Get-OtherAccess([string]$Path) {
        $generic = @{ 0x10000000L = 0x1F01FFL; 0x80000000L = 0x120089L; 0x40000000L = 0x120116L; 0x20000000L = 0x1200A0L }
        $access = @{}
        foreach ($rule in (Get-Acl -LiteralPath $Path).GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
            $sid = $rule.IdentityReference.Value
            if ($sid -eq $serviceSid) { continue }
            $rights = [long]$rule.FileSystemRights -band 0xFFFFFFFFL
            foreach ($bit in $generic.Keys) {
                if ($rights -band $bit) { $rights = ($rights -band -bnot $bit) -bor $generic[$bit] }
            }
            $applies = @()
            if (-not ($rule.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly)) { $applies += 'folder' }
            if ($rule.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ContainerInherit) { $applies += 'folders in it' }
            if ($rule.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ObjectInherit) { $applies += 'files in it' }
            foreach ($where in $applies) {
                $key = "$sid $($rule.AccessControlType) on $where"
                $access[$key] = [long]$access[$key] -bor $rights
            }
        }
        return @($access.Keys | Sort-Object | ForEach-Object { '{0}: 0x{1:X}' -f $_, $access[$_] })
    }
    function New-AllowFolder([string]$Name) {
        $folder = Join-Path $allow $Name
        New-Item -ItemType Directory -Force -Path $folder | Out-Null
        return (Get-LongPath $folder)
    }
    # the permissions of the thing itself (a link's own, not those of what it leads to), their flags and its owner
    function Get-OwnSddl([string]$Path) {
        $h = [PromptBackupAllow.Native]::OpenPermissions($Path)
        try {
            $d = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList ([PromptBackupAllow.Native]::ReadPermissions($h)), 0
            return "$($d.ControlFlags) $($d.GetSddlForm('Access')) (owner $((Get-Acl -LiteralPath $Path).GetOwner([Security.Principal.SecurityIdentifier]).Value))"
        } finally { $h.Dispose() }
    }
    # the folder's entries as they are, marked "inherited automatically" or not (permissions set by older tools aren't)
    function Set-FolderMark([string]$Folder, [bool]$Marked) {
        $mark = [Security.AccessControl.ControlFlags]::DiscretionaryAclAutoInherited
        $handle = [PromptBackupAllow.Native]::OpenPermissions($Folder)
        try {
            $d = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList ([PromptBackupAllow.Native]::ReadPermissions($handle)), 0
            $d.SetFlags($(if ($Marked) { $d.ControlFlags -bor $mark } else { $d.ControlFlags -band -bnot $mark }))
            $bytes = New-Object byte[] $d.BinaryLength
            $d.GetBinaryForm($bytes, 0)
            Write-PermissionsExactly $handle $bytes
            $now = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList ([PromptBackupAllow.Native]::ReadPermissions($handle)), 0
        } finally { $handle.Dispose() }
        Assert ((($now.ControlFlags -band $mark) -eq $mark) -eq $Marked) "the folder's mark couldn't be set to ${Marked}: $($now.ControlFlags)"
    }
    # a stand-in for PromptBackup on 127.0.0.1: answers each request with the next "status body" and notes what it got
    function Start-FakeApp([string[]]$Replies, [string]$Notes) {
        $port = Get-FreePort
        $job = Start-Job -ArgumentList $port, $Replies, $Notes -ScriptBlock {
            param($port, $replies, $notes)
            $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, $port)
            $listener.Start()
            Add-Content -LiteralPath $notes -Value 'ready'
            try {
                foreach ($reply in $replies) {
                    $client = $listener.AcceptTcpClient()
                    try {
                        $stream = $client.GetStream()
                        $reader = New-Object IO.StreamReader($stream, [Text.Encoding]::ASCII)
                        $first = $reader.ReadLine()
                        while ($reader.ReadLine()) { } # the headers, up to the empty line (no bodies are sent)
                        Add-Content -LiteralPath $notes -Value $first
                        $status, $body = $reply -split ' ', 2
                        $bytes = [Text.Encoding]::UTF8.GetBytes($body)
                        $head = [Text.Encoding]::ASCII.GetBytes("HTTP/1.1 $status X`r`nContent-Type: application/json`r`n" +
                            "Content-Length: $($bytes.Length)`r`nConnection: close`r`n`r`n")
                        $stream.Write($head, 0, $head.Length)
                        $stream.Write($bytes, 0, $bytes.Length)
                        $stream.Flush()
                    } finally { $client.Close() }
                }
            } finally { $listener.Stop() }
        }
        $deadline = (Get-Date).AddSeconds(30)
        while (-not ((Test-Path $Notes) -and (Get-Content $Notes) -contains 'ready') -and (Get-Date) -lt $deadline) {
            Start-Sleep -Milliseconds 100
        }
        return @{ Job = $job; Server = "http://localhost:$port" }
    }

    Check 'allow: the service''s own SID: NT SERVICE\<name> as sc showsid says, none for a service that isn''t there' {
        Assert ($serviceSid -match '^S-1-5-80(-\d+){5}$') "EventLog's SID: $serviceSid"
        $shown = ((& sc.exe showsid EventLog) -join "`n")
        Assert ($shown -match "SERVICE SID:\s*$([regex]::Escape($serviceSid))") "sc showsid says: $shown"
        Assert ($null -eq (Get-ServiceSid "PromptBackupNotThere$([guid]::NewGuid().ToString('N'))")) 'a SID for a service that isn''t there'
    }
    Check 'allow: a folder of its own on a drive of this PC passes, by its real full name' {
        $first = Test-CopyFolder -Folder $copiesDir @noRules
        Assert ($first.Ok -and $first.Folder -eq $realCopies) "'$copiesDir': $($first.Reason) $($first.Folder)"
        Assert ($first.Folder.EndsWith('\drive\PromptBackup copies', [StringComparison]::Ordinal)) "case: $($first.Folder)"
        foreach ($typed in "$copiesDir\", ($copiesDir -replace '\\', '/'), $copiesDir.ToUpperInvariant(), $realCopies) {
            $r = Test-CopyFolder -Folder $typed @noRules
            Assert $r.Ok "refused '$typed': $($r.Reason)"
            Assert ($r.Folder -ceq $first.Folder) "'$typed' became '$($r.Folder)', not '$($first.Folder)'"
        }
    }
    Check 'allow: refused: no folder, no drive letter, network folders, odd characters, a whole drive, . and ..' {
        $cases = [ordered]@{
            '' = 'no folder was given'; 'PromptBackup' = 'drive letter'; '\\server\share\PromptBackup' = 'drive letter'
            '\\?\C:\PromptBackup' = 'characters'; 'C:PromptBackup' = 'drive letter'; 'E:\a|b' = 'characters'
            'E:\a*' = 'characters'; 'E:\a"b' = 'characters'; "E:\a`tb" = 'characters'; 'E:\folder:stream' = 'characters'
            'C:\' = 'whole drive'; 'D:' = 'drive letter'; "$copiesDir\..\x" = '. or ..'; "$allow\nope" = 'no such folder'
        }
        foreach ($case in $cases.GetEnumerator()) {
            $r = Test-CopyFolder -Folder $case.Key @noRules
            Assert (-not $r.Ok -and $r.Reason -like "*$($case.Value)*") "'$($case.Key)': ok=$($r.Ok) reason=$($r.Reason)"
        }
        Assert (Test-CopyFolder -Folder "$allow\nope" @noRules).Missing 'a folder that isn''t there is said to be missing'
        $missing = [char[]](90..68) | Where-Object { -not (Test-Path "$($_):\") } | Select-Object -First 1
        if ($missing) {
            $r = Test-CopyFolder -Folder "$($missing):\PromptBackup" @noRules
            Assert ($r.Reason -eq "there is no drive $($missing): on this PC right now") "reason: $($r.Reason)"
        }
    }
    Check 'allow: refused: names with characters that can''t be seen (right-to-left override, zero-width space)' {
        foreach ($odd in [char]0x202E, [char]0x200B, [char]0xFEFF) {
            $r = Test-CopyFolder -Folder "$copiesDir$odd" @noRules
            Assert (-not $r.Ok -and $r.Reason -eq 'its name has characters in it that can''t be seen: type it again') `
                ('U+{0:X4}: ok={1} reason={2}' -f [int]$odd, $r.Ok, $r.Reason)
        }
        # typed plainly, by its short name, the real name still hides a right-to-left override
        $hidden = Join-Path $allow ("Copies" + [char]0x202E + "txt.exe")
        New-Item -ItemType Directory -Force -Path $hidden | Out-Null
        $short = (& cmd.exe /c "for %I in (`"$hidden`") do @echo %~sI" | Select-Object -Last 1).Trim()
        if ($short -eq $hidden -or (Test-HiddenCharacters $short)) {
            Write-Host '  (no short names on this drive: the real name is checked by Test-HiddenCharacters only)'
            Assert (Test-HiddenCharacters ("Copies" + [char]0x202E + "txt.exe")) 'a right-to-left override in a real name'
            return
        }
        $r = Test-CopyFolder -Folder $short @noRules
        Assert (-not $r.Ok -and $r.Reason -eq 'its real name has characters in it that can''t be seen: make a new ' +
            'folder for the copies, with a plain name, and choose it') "'$short': ok=$($r.Ok) reason=$($r.Reason)"
    }
    Check 'allow: refused: a drive letter that stands for a folder (subst); a drive stands for a disk volume' {
        Assert ([PromptBackupAllow.Native]::DosDevice($env:SystemDrive) -match '^\\Device\\HarddiskVolume\d+$') `
            "$env:SystemDrive is $([PromptBackupAllow.Native]::DosDevice($env:SystemDrive))"
        $letter = [char[]](90..68) | Where-Object { -not (Test-Path "$($_):\") } | Select-Object -First 1
        if (-not $letter) { Write-Host '  (no free drive letter: nothing to check)'; return }
        & subst.exe "$($letter):" $allow | Out-Null
        try {
            $r = Test-CopyFolder -Folder "$($letter):\drive\PromptBackup copies" @noRules
            Assert (-not $r.Ok -and $r.Reason -like "the drive letter $($letter): stands for another folder*") "subst: ok=$($r.Ok) reason=$($r.Reason)"
        } finally { & subst.exe "$($letter):" /D | Out-Null }
    }
    Check 'allow: Google Drive''s own drive is said by its name, not taken for subst; disk volumes pass' {
        $my = 'C:\Users\ana\My Drive'
        $google = "it is on Google Drive's G: drive, which can't be used for copies. In Google Drive's settings, choose " +
            "Mirror files, then pick a folder inside My Drive ($my)"
        $volume = '\Device\HarddiskVolume3'
        $stream = '\Device\Volume{2a0e4b6c-1d3f-4e5a-9b7c-8d6e5f4a3b2c}'
        $cases = @(
            @(@('G:\', 'Fixed', 'Google Drive', $stream, @('My Drive', 'PromptBackup')), $google),
            @(@('g:\', 'Fixed', 'Google Drive', $stream, @('Backups')), $google),
            @(@('G:\', 'Fixed', '', $stream, @('Shared drives', 'Team')), $google),
            @(@('G:\', 'Fixed', 'Google Drive', $volume, @('Backups')), ''),
            @(@('D:\', 'Fixed', 'Data', $volume, @('My Drive', 'PromptBackup')), ''),
            @(@('E:\', 'Removable', 'USB', $volume, @('PromptBackup')), ''),
            @(@('S:\', 'Fixed', '', '\??\C:\Users\ana', @('PromptBackup')),
                "the drive letter S: stands for another folder or place (subst): type the folder's own path"),
            @(@('V:\', 'Fixed', 'Vault', $stream, @('PromptBackup')),
                "the drive letter V: isn't one of this PC's own drives: choose a folder on this PC's own drives or on a USB drive"),
            @(@('N:\', 'Network', '', '\Device\LanmanRedirector\;N:0\nas\share', @('PromptBackup')),
                'it is on a network drive, and network drives can''t be used: choose a folder on this PC''s own drives or on a USB drive'),
            @(@('Q:\', 'NoRootDirectory', '', '', @('PromptBackup')), 'there is no drive Q: on this PC right now'))
        foreach ($case in $cases) {
            $a = $case[0]
            $reason = Get-DriveReason $a[0] $a[1] $a[2] $a[3] $a[4] -MyDrive $my
            Assert ($reason -ceq $case[1]) "$($a -join ' | '): $reason"
        }
    }
    Check 'allow: refused: where Windows and programs keep their files, whole user folders, AppData (this PC''s rules)' {
        $me = [Environment]::GetFolderPath('UserProfile')
        $cases = [ordered]@{
            (Join-Path ([Environment]::GetFolderPath('Windows')) 'Temp') = 'Windows and installed programs'
            (Join-Path ([Environment]::GetFolderPath('ProgramFiles')) 'PromptBackup') = 'Windows and installed programs'
            (Join-Path $env:ProgramData 'PromptBackup\backups') = 'Windows and installed programs'
            $me = 'whole user folder'
            (Split-Path $me -Parent) = 'whole user folder'
            (Join-Path $env:LOCALAPPDATA 'PromptBackup') = 'AppData'
            $env:APPDATA = 'AppData'
        }
        foreach ($case in $cases.GetEnumerator()) {
            $r = Test-CopyFolder -Folder $case.Key
            Assert (-not $r.Ok -and $r.Reason -like "*$($case.Value)*") "'$($case.Key)': ok=$($r.Ok) reason=$($r.Reason)"
        }
    }
    Check 'allow: refused on any drive: Program Files*, Recovery, inetpub, $Recycle.Bin, Config.Msi and the like' {
        foreach ($folder in 'D:\Program Files\PromptBackup', 'E:\Program Files (x86)\x', 'C:\Program Files (Arm)\x',
                'C:\Recovery', 'C:\inetpub\wwwroot\copies', 'D:\$Recycle.Bin\x', 'C:\Config.Msi', 'E:\ProgramData\x',
                'F:\System Volume Information\x', 'E:\Windows\Temp') {
            $r = Test-CopyFolder -Folder $folder @noRules
            Assert (-not $r.Ok -and $r.Reason -eq 'Windows and installed programs keep their files there') "'$folder': ok=$($r.Ok) reason=$($r.Reason)"
        }
    }
    Check 'allow: refused in users'' folders: Public, Default, dot-folders, a whole Documents or OneDrive; inside one passes' {
        $users = New-AllowFolder 'Users'
        $rules = @{ Protected = @(); ProfilesDir = $users; PathFolders = @() }
        $cases = [ordered]@{
            "$users\Public\Documents\PromptBackup" = 'every user of this PC shares that folder (Public)'
            "$users\Default\PromptBackup" = 'Windows makes the folders of new users from it'
            "$users\ana\.ssh" = 'programs keep their settings there (.ssh)'
            "$users\ana\.config\copies" = 'programs keep their settings there (.config)'
            "$users\ana\Documents" = "it is your whole Documents folder: choose a folder inside it, for example $users\ana\Documents\PromptBackup"
            "$users\ana\OneDrive - Contoso" = 'it is your whole OneDrive - Contoso folder*'
            "$users\ana\Desktop" = 'it is your whole Desktop folder*'
        }
        foreach ($case in $cases.GetEnumerator()) {
            New-Item -ItemType Directory -Force -Path $case.Key | Out-Null
            $r = Test-CopyFolder -Folder $case.Key @rules
            Assert (-not $r.Ok -and $r.Reason -like $case.Value) "'$($case.Key)': ok=$($r.Ok) reason=$($r.Reason)"
        }
        foreach ($folder in "$users\ana\OneDrive\PromptBackup", "$users\ana\OneDrive - Contoso\PromptBackup",
                "$users\ana\Documents\PromptBackup", "$users\ana\PromptBackup copies") {
            New-Item -ItemType Directory -Force -Path $folder | Out-Null
            $r = Test-CopyFolder -Folder $folder @rules
            Assert $r.Ok "'$folder': $($r.Reason)"
        }
        # a known folder moved elsewhere (Documents on D:\Docs, Pictures that OneDrive backs up): refused wherever it is
        $moved = New-AllowFolder 'elsewhere\Docs'
        $r = Test-CopyFolder -Folder $moved @noRules -KnownFolders @($moved)
        Assert (-not $r.Ok -and $r.Reason -eq "it is your whole Docs folder: choose a folder inside it, for example $moved\PromptBackup") `
            "moved Documents: ok=$($r.Ok) reason=$($r.Reason)"
        $inside = New-AllowFolder 'elsewhere\Docs\PromptBackup'
        Assert (Test-CopyFolder -Folder $inside @noRules -KnownFolders @($moved)).Ok 'a folder inside a moved known folder'
        $known = @(Get-KnownFolderPaths)
        $documents = [Environment]::GetFolderPath('MyDocuments').TrimEnd('\')
        Assert ($known -contains $documents) "this person's Documents ($documents) among: $($known -join '; ')"
        Assert (@($known | Where-Object { $_ -notmatch '^[A-Za-z]:\\' }).Count -eq 0) "only full paths: $($known -join '; ')"
    }
    Check 'allow: refused: a folder programs start from (PATH), one in it, and one that holds it' {
        $bin = Join-Path $allow 'tools\bin'
        New-Item -ItemType Directory -Force -Path (Join-Path $bin 'sub') | Out-Null
        $rules = @{ Protected = @(); ProfilesDir = 'Q:\NoProfiles'; PathFolders = @($bin) }
        foreach ($folder in $bin, (Join-Path $bin 'sub'), (Join-Path $allow 'tools')) {
            $r = Test-CopyFolder -Folder $folder @rules
            Assert (-not $r.Ok -and $r.Reason -like '*PATH*') "'$folder': ok=$($r.Ok) reason=$($r.Reason)"
        }
        Assert (Test-CopyFolder -Folder $copiesDir @rules).Ok 'a folder beside it'
    }
    Check 'allow: a link to another folder is refused, also as a part of the path' {
        $target = Join-Path $allow 'real'
        New-Item -ItemType Directory -Force -Path (Join-Path $target 'inside') | Out-Null
        $link = Join-Path $allow 'link'
        New-Item -ItemType Junction -Path $link -Target $target | Out-Null
        foreach ($folder in $link, (Join-Path $link 'inside')) {
            $r = Test-CopyFolder -Folder $folder @noRules
            Assert (-not $r.Ok -and $r.Reason -like '*link to another folder*') "'$folder': ok=$($r.Ok) reason=$($r.Reason)"
        }
        Assert (Test-CopyFolder -Folder (Join-Path $target 'inside') @noRules).Ok 'the folder itself'
    }
    Check 'allow: a short name (PROGRA~1) is checked by its full name' {
        $long = Join-Path $allow 'Protected Long Name'
        New-Item -ItemType Directory -Force -Path (Join-Path $long 'copies') | Out-Null
        $long = Get-LongPath $long
        $short = (& cmd.exe /c "for %I in (`"$long\copies`") do @echo %~sI" | Select-Object -Last 1).Trim()
        if ($short -notmatch '(?i)\\PROTEC~\d') {
            Write-Host '  (no short names on this drive: nothing to check)'
            return
        }
        $rules = @{ Protected = @($long); ProfilesDir = 'Q:\NoProfiles'; PathFolders = @() }
        $r = Test-CopyFolder -Folder $short @rules
        Assert (-not $r.Ok -and $r.Reason -like '*Windows and installed programs*') "'$short': ok=$($r.Ok) reason=$($r.Reason)"
    }
    Check 'allow: what is in it: nothing, or only PromptBackup''s own files; never other files, folders, links or hard links' {
        $folder = New-AllowFolder 'contents'
        Assert ((Get-ContentsReason $folder) -eq '') 'an empty folder'
        foreach ($name in 'promptbackup-20261219-023000.json.gz', 'promptbackup-20261219-023000-999999.json.gz',
                'promptbackup-copy-0f8fad5b-d9cb-469f-a165-70867728950e.tmp',
                'promptbackup-write-test-7c9e6679-7425-40de-944b-e07fc1f90ae7.tmp') {
            [IO.File]::WriteAllText((Join-Path $folder $name), 'x')
        }
        Assert ((Get-ContentsReason $folder) -eq '') "PromptBackup's own files: $(Get-ContentsReason $folder)"
        foreach ($name in 'desktop.ini', 'Thumbs.db', 'DESKTOP.INI') {
            $p = Join-Path $folder $name
            [IO.File]::WriteAllText($p, 'x')
            Assert ((Get-ContentsReason $folder) -eq '') "File Explorer's own $($name): $(Get-ContentsReason $folder)"
            Remove-Item -LiteralPath $p -Force
        }
        $only = 'make a new, empty folder for the copies'
        $outside = Join-Path (New-AllowFolder 'outside') 'secret.txt'
        [IO.File]::WriteAllText($outside, 'not PromptBackup''s')
        $cases = [ordered]@{
            'notes.txt' = { param($p) [IO.File]::WriteAllText($p, 'x') }
            'promptbackup-20261219-023000-1000000.json.gz' = { param($p) [IO.File]::WriteAllText($p, 'x') }
            'PROMPTBACKUP-20261219-040000.JSON.GZ' = { param($p) [IO.File]::WriteAllText($p, 'x') }
            'promptbackup-20261219-030000.json.gz' = { param($p) & cmd.exe /c mklink /H "$p" "$outside" | Out-Null }
            'sub' = { param($p) New-Item -ItemType Directory -Path $p | Out-Null }
        }
        $expected = @("it has another file in it (notes.txt): $only",
            "it has another file in it (promptbackup-20261219-023000-1000000.json.gz): $only",
            "it has another file in it (PROMPTBACKUP-20261219-040000.JSON.GZ): $only",
            "a file in it is also somewhere else, a hard link (promptbackup-20261219-030000.json.gz): $only",
            "it has a folder in it (sub): $only")
        $i = 0
        foreach ($case in $cases.GetEnumerator()) {
            $path = Join-Path $folder $case.Key
            & $case.Value $path
            $reason = Get-ContentsReason $folder
            Assert ($reason -ceq $expected[$i]) "$($case.Key): $reason"
            if (Test-Path -LiteralPath $path -PathType Container) { Remove-Item -LiteralPath $path } else { Remove-Item -LiteralPath $path -Force }
            $i++
        }
        Assert ((Get-ContentsReason $folder) -eq '') 'each taken out again'
        # a symbolic link to a file (needs the right to make one: Developer Mode or administrator rights)
        $link = Join-Path $folder 'promptbackup-20261219-050000.json.gz'
        & cmd.exe /c "mklink `"$link`" `"$outside`" >nul 2>nul"
        if (Test-Path -LiteralPath $link) {
            $reason = Get-ContentsReason $folder
            Remove-Item -LiteralPath $link -Force
            Assert ($reason -ceq "a file in it is a link (promptbackup-20261219-050000.json.gz): $only") "symbolic link: $reason"
        } else { Write-Host '  (no right to make a symbolic link here: the tags are checked below)' }
    }
    Check 'allow: a copy OneDrive keeps only online is fine in the folder; a link, or any other special file, is not' {
        $hex = { param($t) [Convert]::ToUInt32($t, 16) }
        Assert (Test-FileTag 0) 'a plain file'
        foreach ($cloud in '9000001A', '9000101A', '9000601A', '9000F01A') {
            Assert (Test-FileTag (& $hex $cloud)) "cloud file 0x$cloud (OneDrive's Files On-Demand)"
        }
        foreach ($other in 'A000000C', 'A0000003', '80000013', '80000017', '8000001B', '9000001B', 'B000001A') {
            Assert (-not (Test-FileTag (& $hex $other))) "0x${other}: a link (symbolic link, junction) or another special file"
        }
    }
    Check 'allow: one entry is added, where Windows puts it, and nothing else; none when it is there already' {
        $sid = 'S-1-5-80-1-2-3-4-5'
        $bytes = {
            param([string]$Sddl)
            $d = New-Object Security.AccessControl.RawSecurityDescriptor $Sddl
            $b = New-Object byte[] $d.BinaryLength
            $d.GetBinaryForm($b, 0)
            ,$b
        }
        $sddl = { param([byte[]]$Sd) (New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $Sd, 0).GetSddlForm('Access') }
        # the folder: after its own entries (a deny, then an allow passed on to files), before what it inherits
        $folder = & $bytes 'D:(D;;0x2;;;WD)(A;OICI;0x1200a9;;;BU)(A;OICIID;FA;;;SY)'
        $added = Add-ServiceEntry $folder $sid $true
        Assert ((& $sddl $added) -eq "D:(D;;DC;;;WD)(A;OICI;0x1200a9;;;BU)(A;OICI;0x1301bf;;;$sid)(A;OICIID;FA;;;SY)") "folder: $(& $sddl $added)"
        Assert ($null -eq (Add-ServiceEntry $added $sid $true)) 'added twice'
        Assert (((Get-AccessMap (Get-Dacl $added) $sid) -join '|') -eq ((Get-AccessMap (Get-Dacl $folder) $sid) -join '|')) 'others changed'
        Assert (Test-ServiceAllowed (Get-Dacl $added) $sid $true) 'not allowed after'
        # a file: as passed on from the folder, after the entries the folder's own entries passed on (one: Users)
        Assert ((Get-PassedOnCount $added) -eq 2) "passed on: $(Get-PassedOnCount $added)"
        $file = & $bytes 'D:(A;ID;0x1200a9;;;BU)(A;ID;FA;;;SY)'
        $added = Add-ServiceEntry $file $sid $false (Get-PassedOnCount $folder)
        Assert ((& $sddl $added) -eq "D:(A;ID;0x1200a9;;;BU)(A;ID;0x1301bf;;;$sid)(A;ID;FA;;;SY)") "file: $(& $sddl $added)"
        Assert ($null -eq (Add-ServiceEntry $added $sid $false 1)) 'added twice to the file'
        # the access map reads entries, not their shape: one entry split in two reads the same; other rights don't
        $one = Get-AccessMap (Get-Dacl (& $bytes 'D:(A;OICI;GA;;;AU)')) $sid
        $two = Get-AccessMap (Get-Dacl (& $bytes 'D:(A;;FA;;;AU)(A;OICIIO;GA;;;AU)')) $sid
        Assert (($one -join '|') -eq ($two -join '|')) "split: $($one -join '; ') / $($two -join '; ')"
        $more = Get-AccessMap (Get-Dacl (& $bytes 'D:(A;OICI;GA;;;AU)(A;OI;0x1;;;WD)')) $sid
        Assert (($more -join '|') -ne ($one -join '|')) 'a new entry for Everyone was not seen'
        Assert ((Get-AccessMap $null $sid) -eq 'everyone may do anything (it has no permissions)') 'no DACL'
    }
    Check 'allow: the service''s SID may change that one folder and what is in it; LocalService and others get nothing' {
        $parent = Join-Path $allow 'grant'
        $folder = Join-Path $parent 'PromptBackup'
        $sibling = Join-Path $parent 'Other'
        New-Item -ItemType Directory -Force -Path $folder, $sibling | Out-Null
        [IO.File]::WriteAllText((Join-Path $folder 'promptbackup-20261219-023000.json.gz'), 'an earlier copy')
        $others = Get-OtherAccess $folder
        $entries = Get-OtherRules $folder
        Assert (-not (Test-ServiceMayWrite $folder $serviceSid)) 'the service could write there before'

        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules

        Assert ($r.Code -eq 0) "code $($r.Code): $($r.Text)"
        Assert (Test-ServiceMayWrite $folder $serviceSid) 'no Modify for the service on the folder'
        $rules = Get-SidRules $folder $serviceSid $false
        Assert ($rules.Count -eq 1 -and $rules[0].FileSystemRights -eq 'Modify, Synchronize') "rules: $($rules | Out-String)"
        # nobody else may do more or less than before (the entries themselves are shown when that fails)
        Assert (((Get-OtherAccess $folder) -join '|') -eq ($others -join '|')) ("what others may do there changed:`n  before: " +
            ($others -join '; ') + "`n  after: " + ((Get-OtherAccess $folder) -join '; ') + "`n  entries before: " +
            ($entries -join '; ') + "`n  entries after: " + ((Get-OtherRules $folder) -join '; '))
        Assert ((Get-AnySidRules $folder 'S-1-5-19').Count -eq 0) 'LocalService (every service that runs as it) got access'
        Assert (-not (Test-ServiceMayWrite $folder 'S-1-5-19')) 'LocalService may write there'
        foreach ($place in $parent, $sibling) {
            Assert ((Get-AnySidRules $place $serviceSid).Count -eq 0) "the service got access to $place too"
        }
        # the comparison sees a real change: Everyone may read files made in the folder next to it
        $siblingAccess = Get-OtherAccess $sibling
        & icacls.exe $sibling /grant '*S-1-1-0:(OI)(IO)R' /Q | Out-Null
        $changed = @(Get-OtherAccess $sibling | Where-Object { $siblingAccess -notcontains $_ })
        Assert ($changed.Count -eq 1 -and $changed[0] -like 'S-1-1-0 Allow on files in it: 0x*') "seen as: $($changed -join '; ')"
        $file = Join-Path $folder 'promptbackup-20261219-023000.json.gz'
        Assert ((Get-SidRules $file $serviceSid $true).Count -eq 1) 'the copy already there does not take it on'
        $later = New-Item -ItemType Directory -Path (Join-Path $folder 'later')
        Assert ((Get-SidRules $later.FullName $serviceSid $true).Count -eq 1) 'a folder made later does not take it on'
    }
    Check 'allow: the run with administrator rights holds the folder: its parent can''t be swapped for a junction meanwhile' {
        # the review's repro: checked, then the parent is renamed and a junction to a protected place put in its stead
        $base = New-AllowFolder 'swap'
        New-Item -ItemType Directory -Force -Path "$base\anc\Vendor", "$base\protectedplace\Vendor" | Out-Null
        $rules = @{ Protected = @("$base\protectedplace"); ProfilesDir = 'Q:\NoProfiles'; PathFolders = @() }
        $script:swapped = $null
        $r = Grant-CopyFolder -Folder "$base\anc\Vendor" -ServiceSid $serviceSid @rules -BeforeGrant {
            param($checked)
            try {
                Rename-Item -LiteralPath "$base\anc" 'anc-away' -ErrorAction Stop
                & cmd.exe /c mklink /J "$base\anc" "$base\protectedplace" | Out-Null
                $script:swapped = 'renamed and swapped'
            } catch { $script:swapped = "refused: $($_.Exception.Message)" }
            try { Rename-Item -LiteralPath $checked 'Vendor-away' -ErrorAction Stop; $script:swapped += '; leaf renamed' } catch { }
        }
        if (Test-Path "$base\anc-away") { & cmd.exe /c rmdir "$base\anc" | Out-Null; Rename-Item "$base\anc-away" 'anc' }
        Assert ($script:swapped -like 'refused:*' -and $script:swapped -notlike '*leaf renamed*') "the folders on the way could change: $script:swapped"
        Assert ($r.Code -eq 0) "code $($r.Code): $($r.Text)"
        Assert (Test-ServiceMayWrite "$base\anc\Vendor" $serviceSid) 'the folder that was checked got nothing'
        Assert ((Get-AnySidRules "$base\protectedplace\Vendor" $serviceSid).Count -eq 0) 'the protected place got access'
    }
    Check 'allow: no hard link can be put in while the folder is held; one put in a folder made meanwhile loses the access again' {
        $folder = New-AllowFolder 'late-link'
        $outside = Join-Path (New-AllowFolder 'late-link-outside') 'private.txt'
        [IO.File]::WriteAllText($outside, 'not PromptBackup''s')
        $script:linked = $null
        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules -BeforeGrant {
            param($checked)
            # (cmd.exe drops its own error message: in this script an error line would stop the check)
            & cmd.exe /c "mklink /H `"$checked\promptbackup-20261219-023000.json.gz`" `"$outside`" >nul 2>nul"
            $script:linked = $LASTEXITCODE
        }
        Assert ($script:linked -ne 0) 'a hard link could be put in the held folder'
        Assert ($r.Code -eq 0 -and -not (Test-Path (Join-Path $folder 'promptbackup-20261219-023000.json.gz'))) "code $($r.Code): $($r.Text)"
        Assert ((Get-AnySidRules $outside $serviceSid).Count -eq 0) 'the file outside got access'

        # a folder can still be made in it meanwhile, with a folder, a file, hard links and a link in it: before the
        # entries are written, nothing is given; after, the check that follows takes it all back, from a file made there
        # and also linked elsewhere too, and from the link itself, not from what it leads to or what has its own entry.
        # Also from a folder whose permissions aren't marked "inherited automatically" (set by older tools; GitHub's
        # runner has such folders): what is made in it takes the entry on unmarked, like one of its own.
        $theirs = Join-Path (New-AllowFolder 'late-link-theirs') 'theirs.txt'
        [IO.File]::WriteAllText($theirs, 'a file the service may read already, elsewhere')
        & icacls.exe $theirs /grant "*${serviceSid}:(R)" /Q | Out-Null
        $elsewhere = New-AllowFolder 'late-link-elsewhere'
        $behindDoor = Split-Path $outside
        $sddl = { param($p) Get-OwnSddl $p }
        foreach ($marked in $true, $false) {
            foreach ($when in 'BeforeGrant', 'AfterGrant') {
                $folder = New-AllowFolder "late-folder-$when-$marked"
                Set-FolderMark $folder $marked # (whatever this PC's temporary folder has)
                $script:events = @("folder: $(& $sddl $folder)")
                $hook = @{ $when = {
                        param($checked)
                        New-Item -ItemType Directory -Path "$checked\sub\deeper" | Out-Null
                        [IO.File]::WriteAllText("$checked\sub\new.txt", 'made meanwhile')
                        & cmd.exe /c mklink /H "$elsewhere\new-$when-$marked.txt" "$checked\sub\new.txt" | Out-Null
                        & cmd.exe /c mklink /H "$checked\sub\private.txt" "$outside" | Out-Null
                        & cmd.exe /c mklink /H "$checked\sub\theirs.txt" "$theirs" | Out-Null
                        & cmd.exe /c mklink /J "$checked\sub\door" "$behindDoor" | Out-Null
                        $script:events += "${when}: made sub: $(& $sddl "$checked\sub")"
                    } }
                $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules @hook
                $script:events += "after: folder $(& $sddl $folder); sub $(& $sddl "$folder\sub")"
                $story = "marked $marked, $when; " + ($script:events -join ' / ')
                foreach ($made in 'sub\private.txt', 'sub\theirs.txt', 'sub\door') {
                    Assert (Test-Path -LiteralPath (Join-Path $folder $made)) "the stand-in could not make $made ($story)"
                }
                Assert (Test-Path -LiteralPath "$elsewhere\new-$when-$marked.txt") "the stand-in could not link new.txt elsewhere ($story)"
                $said = if ($when -eq 'BeforeGrant') { 'something was put in it meanwhile (sub): make a new, empty folder for the copies' } else {
                    'it has a folder in it (sub): make a new, empty folder for the copies; the access was taken away again' }
                Assert ($r.Code -eq 2 -and $r.Text -eq $said) "code $($r.Code): $($r.Text) ($story)"
                foreach ($place in $folder, "$folder\sub", "$folder\sub\deeper", "$folder\sub\new.txt", "$folder\sub\door",
                        $outside, $behindDoor) {
                    Assert (-not (& $sddl $place).Contains($serviceSid)) "$place kept the access: $(& $sddl $place) ($story)"
                }
                Assert ((Get-SidRules $theirs $serviceSid $false).Count -eq 1) "a file with its own entry for the service lost it: $(& $sddl $theirs) ($story)"
            }
        }
    }
    Check 'allow: something put meanwhile under the name of a file that was there loses the access again (known by file ID, not name)' {
        foreach ($marked in $true, $false) {
            $folder = New-AllowFolder "same-name-$marked"
            $earlier = Join-Path $folder 'promptbackup-20261219-023000.json.gz'
            [IO.File]::WriteAllText($earlier, 'an earlier copy')
            Set-FolderMark $folder $marked
            $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules -AfterGrant {
                param($checked)
                $n = "$checked\promptbackup-20261219-023000.json.gz"
                Remove-Item -LiteralPath $n -Force
                New-Item -ItemType Directory -Path "$n\deeper" | Out-Null
                [IO.File]::WriteAllText("$n\inside.txt", 'made meanwhile')
            }
            $story = "marked ${marked}: code $($r.Code): $($r.Text)"
            Assert ($r.Code -eq 2 -and $r.Text -eq ('it has a folder in it (promptbackup-20261219-023000.json.gz): make a new, ' +
                'empty folder for the copies; the access was taken away again')) $story
            foreach ($place in $folder, $earlier, "$earlier\deeper", "$earlier\inside.txt") {
                Assert (-not (Get-OwnSddl $place).Contains($serviceSid)) "$place kept the access: $(Get-OwnSddl $place) ($story)"
            }
        }
    }
    Check 'allow: a folder made meanwhile whose contents can''t be read is said, not passed over (code 5)' {
        $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
        foreach ($marked in $true, $false) {
            $folder = New-AllowFolder "closed-$marked"
            Set-FolderMark $folder $marked
            $closed = "$folder\sub\closed"
            # its maker takes away the listing of its contents (and keeps everything else)
            $listing = { param([bool]$Deny)
                $h = [PromptBackupAllow.Native]::OpenPermissions($closed)
                try {
                    $d = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList ([PromptBackupAllow.Native]::ReadPermissions($h)), 0
                    if ($Deny) {
                        $d.DiscretionaryAcl.InsertAce(0, (New-Object Security.AccessControl.CommonAce(0, 'AccessDenied', 0x1,
                            (New-Object Security.Principal.SecurityIdentifier $me), $false, $null)))
                    } else { $d.DiscretionaryAcl.RemoveAce(0) }
                    $b = New-Object byte[] $d.BinaryLength
                    $d.GetBinaryForm($b, 0)
                    [PromptBackupAllow.Native]::WritePermissions($h, $b)
                } finally { $h.Dispose() }
            }
            try {
                $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules -AfterGrant {
                    param($checked)
                    New-Item -ItemType Directory -Path $closed | Out-Null
                    [IO.File]::WriteAllText("$closed\inside.txt", 'made meanwhile')
                    & $listing $true
                }.GetNewClosure()
                $story = "marked ${marked}: code $($r.Code): $($r.Text)"
                Assert ($r.Code -eq 5 -and $r.Text -eq ('it has a folder in it (sub): make a new, empty folder for the copies; ' +
                    "the access couldn't be taken away again from sub\closed (what is in it couldn't be read): open the " +
                    "folder's Properties, then Security, and remove NT SERVICE\PromptBackup there")) $story
                foreach ($place in $folder, "$folder\sub", $closed) {
                    Assert (-not (Get-OwnSddl $place).Contains($serviceSid)) "$place kept the access: $(Get-OwnSddl $place) ($story)"
                }
                $told = Format-GrantRefusal $folder 5 $r.Text
                Assert ($told -like "*couldn't be taken away again from sub\closed (what is in it couldn't be read)*") "the message: $told"
            } finally {
                if (Test-Path -LiteralPath $closed) { & $listing $false }
                & icacls.exe $folder /remove:g "*$serviceSid" /T /Q | Out-Null
            }
        }
    }
    Check 'allow: an error once the entries are in puts every permission back exactly; one that can''t be put back is said (code 5)' {
        $folder = New-AllowFolder 'breaks-after'
        $file = Join-Path $folder 'promptbackup-20261219-023000.json.gz'
        [IO.File]::WriteAllText($file, 'an earlier copy')
        $sddl = @((Get-Acl -LiteralPath $folder).Sddl, (Get-Acl -LiteralPath $file).Sddl)
        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules -AfterGrant { param($f) throw 'the disk went away' }
        Assert ($r.Code -eq 2 -and $r.Text -eq 'something went wrong while it was allowed (the disk went away); the access was taken away again') `
            "code $($r.Code): $($r.Text)"
        Assert ((Get-Acl -LiteralPath $folder).Sddl -eq $sddl[0] -and (Get-Acl -LiteralPath $file).Sddl -eq $sddl[1]) 'the permissions are not as they were'
        Assert ((Format-GrantRefusal $folder $r.Code) -like '*Nothing was changed*') 'the message without a reason'

        # the permissions can't be written back: the person is told the access is still there, and where
        $real = $script:WritePermissions
        $script:writes = 0
        $script:WritePermissions = {
            param($Handle, [byte[]]$Sd)
            $script:writes++
            if ($script:writes -gt 2) { throw 'the drive went away' }
            Write-PermissionsExactly $Handle $Sd
        }
        try {
            $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules -AfterGrant { param($f) throw 'the disk went away' }
        } finally { $script:WritePermissions = $real }
        Assert ($r.Code -eq 5) "code $($r.Code): $($r.Text)"
        Assert ($r.Text -like ('something went wrong while it was allowed (the disk went away); the access couldn''t be taken away ' +
            "again from $folder (*), promptbackup-20261219-023000.json.gz (*): open the folder's Properties, then Security, " +
            'and remove NT SERVICE\PromptBackup there')) "text: $($r.Text)"
        Assert (Test-ServiceMayWrite $folder $serviceSid) 'the stand-in did not leave the access in place'
        $told = Format-GrantRefusal $folder 5
        Assert ($told -like 'Something went wrong while PromptBackup was being allowed to write to*couldn''t be taken away again*' -and
            $told -notlike '*Nothing was changed*') "the message without a reason: $told"
        Assert ((Format-GrantRefusal $folder 5 'the reason') -like '*: the reason. Check the folder*') 'the message with the reason'
        & icacls.exe $folder /remove:g "*$serviceSid" /T /Q | Out-Null
    }
    Check 'allow: a folder moved in from elsewhere: the grant and its undo leave what everyone else may do there as it was' {
        # the review's repro: made under a private parent, moved on the same drive under one that gives Authenticated
        # Users Modify; Windows keeps the folder's entries on a move, and icacls would work them out again
        $base = New-AllowFolder 'moved'
        New-Item -ItemType Directory -Force -Path "$base\private", "$base\shared" | Out-Null
        $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
        & icacls.exe "$base\private" /inheritance:r /grant:r "*${me}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' /Q | Out-Null
        & icacls.exe "$base\shared" /grant '*S-1-5-11:(OI)(CI)M' /Q | Out-Null
        foreach ($name in 'granted', 'undone', 'icacls') {
            New-Item -ItemType Directory -Path "$base\private\$name" | Out-Null
            [IO.File]::WriteAllText("$base\private\$name\promptbackup-20261219-023000.json.gz", 'an earlier copy')
            Move-Item -LiteralPath "$base\private\$name" -Destination "$base\shared\$name"
        }
        $copy = 'promptbackup-20261219-023000.json.gz'
        # what icacls does to such a folder, here: so this check would see it
        & icacls.exe "$base\shared\icacls" /grant "*${serviceSid}:(OI)(CI)M" /L /Q | Out-Null
        Assert (@(@(Get-OtherAccess "$base\shared\icacls\$copy") -match '^S-1-5-11 ').Count -gt 0) 'icacls left the moved folder as it was here: the check proves nothing'

        $folder = "$base\shared\granted"
        $before = @((Get-OtherAccess $folder) -join '; ', (Get-OtherAccess "$folder\$copy") -join '; ')
        Assert (-not ($before[0] -match 'S-1-5-11 ')) "the moved folder had its new parent's entries already: $($before[0])"
        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules
        Assert ($r.Code -eq 0) "code $($r.Code): $($r.Text)"
        $after = @((Get-OtherAccess $folder) -join '; ', (Get-OtherAccess "$folder\$copy") -join '; ')
        Assert ($after[0] -eq $before[0]) "the folder: before $($before[0]) / after $($after[0]) / entries $((Get-OtherRules $folder) -join '; ')"
        Assert ($after[1] -eq $before[1]) "the copy: before $($before[1]) / after $($after[1]) / entries $((Get-OtherRules "$folder\$copy") -join '; ')"
        Assert (Test-ServiceMayWrite $folder $serviceSid) 'no Modify for the service on the folder'
        Assert ((Get-SidRules "$folder\$copy" $serviceSid $true).Count -eq 1) 'the copy did not get the entry'

        $folder = "$base\shared\undone"
        $sddl = @((Get-Acl -LiteralPath $folder).Sddl, (Get-Acl -LiteralPath "$folder\$copy").Sddl)
        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules -AfterGrant { param($f) throw 'the disk went away' }
        Assert ($r.Code -eq 2 -and $r.Text -like '*; the access was taken away again') "code $($r.Code): $($r.Text)"
        Assert ((Get-Acl -LiteralPath $folder).Sddl -eq $sddl[0]) "the folder: $((Get-Acl -LiteralPath $folder).Sddl), was $($sddl[0])"
        Assert ((Get-Acl -LiteralPath "$folder\$copy").Sddl -eq $sddl[1]) "the copy: $((Get-Acl -LiteralPath "$folder\$copy").Sddl), was $($sddl[1])"
        Assert ((Format-GrantRefusal $folder $r.Code) -like '*Nothing was changed*') 'the message without a reason'
    }
    Check 'allow: a folder without permissions (everyone may use it) gets nothing' {
        $folder = New-AllowFolder 'no-dacl'
        $handle = [PromptBackupAllow.Native]::OpenPermissions($folder)
        try {
            $flags = [Security.AccessControl.ControlFlags]::DiscretionaryAclPresent -bor [Security.AccessControl.ControlFlags]::SelfRelative
            $none = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $flags, $null, $null, $null, $null
            $b = New-Object byte[] $none.BinaryLength
            $none.GetBinaryForm($b, 0)
            [PromptBackupAllow.Native]::WritePermissions($handle, $b)
        } finally { $handle.Dispose() }
        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules
        Assert ($r.Code -eq 2 -and $r.Text -like 'it has no permissions set (*), so everyone may use it already') "code $($r.Code): $($r.Text)"
        $handle = [PromptBackupAllow.Native]::OpenPermissions($folder)
        try { Assert ($null -eq (Get-Dacl ([PromptBackupAllow.Native]::ReadPermissions($handle)))) 'it got permissions' } finally { $handle.Dispose() }
    }
    Check 'allow: a folder a program is using right now gets nothing (code 3); one with other files in it neither (code 2)' {
        $folder = New-AllowFolder 'busy'
        # a program that has the folder open to delete or rename it
        $other = [PbInstallerTests.LongPath]::CreateFileW("\\?\$folder", 0x10000, 7, [IntPtr]::Zero, 3, 0x02000000, [IntPtr]::Zero)
        Assert (-not $other.IsInvalid) 'the folder could not be opened by the stand-in program'
        try {
            $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules
        } finally { $other.Dispose() }
        Assert ($r.Code -eq 3 -and $r.Text -eq 'a program is using the folder right now') "code $($r.Code): $($r.Text)"
        Assert ((Get-AnySidRules $folder $serviceSid).Count -eq 0) 'a busy folder got access'
        [IO.File]::WriteAllText((Join-Path $folder 'holiday.jpg'), 'x')
        $r = Grant-CopyFolder -Folder $folder -ServiceSid $serviceSid @noRules
        Assert ($r.Code -eq 2 -and $r.Text -like 'it has another file in it (holiday.jpg)*') "code $($r.Code): $($r.Text)"
        Assert ((Get-AnySidRules $folder $serviceSid).Count -eq 0) 'a folder with other files got access'
    }
    Check 'allow: the folder reaches the run with administrator rights unchanged, nothing in it to quote' {
        $odd = 'C:\Users\Zo' + [char]0xEB + ' O''Neil\One Drive $x; & `(a)\' # the folder of a person named Zoe (with a diaeresis)
        Assert ((ConvertFrom-FolderArgument (ConvertTo-FolderArgument $odd)) -ceq $odd) 'not the same folder after the trip'
        $a = @(Get-ElevatedArguments -Script 'C:\Program Files\PromptBackup\scripts\allow-backup-copies.ps1' -Folder $odd)
        $expected = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File ' +
            '"C:\Program Files\PromptBackup\scripts\allow-backup-copies.ps1" -Grant -FolderBase64 '
        Assert (($a -join ' ').StartsWith($expected)) "arguments: $($a -join ' ')"
        $at = [Array]::IndexOf($a, '-FolderBase64')
        Assert ($a[$at + 1] -match '^[A-Za-z0-9+/]+={0,2}$') "the folder argument: $($a[$at + 1])"
        Assert ((ConvertFrom-FolderArgument $a[$at + 1]) -ceq $odd) 'not the same folder'
        # the person's known folders and PATH go with it (the run with administrator rights may be another user's)
        $known = @('D:\Docs', $odd.TrimEnd('\'))
        $a = @(Get-ElevatedArguments -Script 'C:\x.ps1' -Folder 'E:\PromptBackup' -KnownFolders $known -PathFolders @())
        $at = [Array]::IndexOf($a, '-KnownFoldersBase64')
        Assert ($at -gt 0 -and (@(ConvertFrom-FolderListArgument $a[$at + 1]) -join '|') -ceq ($known -join '|')) "known: $($a -join ' ')"
        $at = [Array]::IndexOf($a, '-PathFoldersBase64')
        Assert ($at -gt 0 -and $a[$at + 1] -eq 'none' -and @(ConvertFrom-FolderListArgument $a[$at + 1]).Count -eq 0) "PATH: $($a -join ' ')"
        $odds = ConvertTo-FolderArgument "E:\ok`n\\server\share`nrelative\x`nF:\also\"
        Assert ((@(ConvertFrom-FolderListArgument $odds) -join '|') -eq 'E:\ok|F:\also') 'only full paths with a drive letter'
        Assert (@(ConvertFrom-FolderListArgument 'not base64!').Count -eq 0) 'a damaged list'
    }
    Check 'allow: the run with administrator rights checks the folder again: one that fails gets nothing' {
        # a throwaway folder the rules protect: icacls would work there without administrator rights, only the check stops it
        $kept = Join-Path $allow 'protected\PromptBackup'
        New-Item -ItemType Directory -Force -Path $kept | Out-Null
        $before = (Get-Acl -LiteralPath $kept).Sddl
        $r = Grant-CopyFolder -Folder $kept -ServiceSid $serviceSid -Protected @((Join-Path $allow 'protected')) -ProfilesDir 'Q:\NoProfiles' -PathFolders @()
        Assert ($r.Code -eq 2 -and $r.Text -like '*Windows and installed programs*') "code $($r.Code): $($r.Text)"
        Assert ((Get-Acl -LiteralPath $kept).Sddl -eq $before) 'the protected folder changed'
        $r = Grant-CopyFolder -Folder $copiesDir -ServiceSid $null @noRules
        Assert ($r.Code -eq 4) "no service: code $($r.Code): $($r.Text)"
        # the script's own -Grant run: a whole drive, a folder that isn't there and a damaged argument end with exit 2,
        # and say why through the pipe the Start-menu run opened
        $why = @{ (ConvertTo-FolderArgument 'C:\') = 'it is a whole drive: choose a folder on it, for example E:\PromptBackup'
            # under %TEMP%, so this PC's own rules (AppData) speak first: the run's reason is the one Test-CopyFolder gives
            (ConvertTo-FolderArgument "$allow\not-there") = (Test-CopyFolder -Folder "$allow\not-there").Reason
            'not base64!' = 'the folder didn''t reach the run with administrator rights intact' }
        foreach ($argument in $why.Keys) {
            $open = Open-ReasonPipe
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $scripts 'allow-backup-copies.ps1') `
                -Grant -FolderBase64 $argument -ReasonPipe $open.Name | Out-Null
            $code = $LASTEXITCODE
            $reason = Read-ReasonPipe $open
            Assert ($code -eq 2) "exit $code for $argument"
            Assert ($reason -ceq $why[$argument]) "the run's own reason for ${argument}: $reason"
        }
        # the person's own known folder, which the run with administrator rights doesn't have, is refused there too
        $theirs = New-AllowFolder 'Their Documents'
        $open = Open-ReasonPipe
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $scripts 'allow-backup-copies.ps1') `
            -Grant -FolderBase64 (ConvertTo-FolderArgument $theirs) -KnownFoldersBase64 (ConvertTo-FolderListArgument @($theirs)) `
            -PathFoldersBase64 'none' -ReasonPipe $open.Name | Out-Null
        $code = $LASTEXITCODE
        $reason = Read-ReasonPipe $open
        Assert ($code -eq 2 -and $reason -ceq "it is your whole Their Documents folder: choose a folder inside it, for example $theirs\PromptBackup") `
            "exit ${code}: $reason"
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $scripts 'allow-backup-copies.ps1') `
            -Grant -FolderBase64 (ConvertTo-FolderArgument 'C:\') -ReasonPipe '\\evil\pipe\x' | Out-Null
        Assert ($LASTEXITCODE -eq 2) 'a pipe that isn''t this step''s own is not used, and the run still ends'
        $a = @(Get-ElevatedArguments -Script 'C:\x.ps1' -Folder 'E:\PromptBackup' -ReasonPipe 'PromptBackupAllow-0123456789abcdef0123456789abcdef')
        Assert (($a[-2..-1] -join ' ') -eq '-ReasonPipe PromptBackupAllow-0123456789abcdef0123456789abcdef') "arguments: $($a -join ' ')"
    }
    Check 'allow: the Start-menu run asks PromptBackup for the folder, the person, then Windows, then copies' {
        $no = { param($q) $false }
        $yes = { param($q) $script:asked = $q; $true }
        $neverElevate = { param($f) throw 'asked for administrator rights' }
        $stopped = Invoke-AllowCopies -Server "http://localhost:$(Get-FreePort)" -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
        Assert ($stopped.Text -like 'PromptBackup isn''t running*' -and $stopped.Icon -eq 'Warning') "stopped: $($stopped.Text)"
        $elsewhere = Invoke-AllowCopies -Server 'http://192.168.1.43:18080' -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
        Assert ($elsewhere.Icon -eq 'Error') "another computer: $($elsewhere.Text)"

        $json = ConvertTo-Json @{ folder = $copiesDir } -Compress
        $notThere = ConvertTo-Json @{ folder = "$allow\make me" } -Compress
        $crowded = New-AllowFolder 'crowded'
        [IO.File]::WriteAllText((Join-Path $crowded 'taxes.pdf'), 'x')
        $crowdedJson = ConvertTo-Json @{ folder = $crowded } -Compress
        $notes = Join-Path $tmp 'allow-1.txt'
        $fake = Start-FakeApp @('200 {"folder":null}', '200 {"folder":"C:\\"}', "200 $notThere", "200 $crowdedJson",
            "200 $json", "200 $json", "200 $json", '200 {"problem":null,"lastCopyAt":"2026-12-19T09:00:00Z"}',
            "200 $json", "200 $json", "200 $json", "200 $json") $notes
        try {
            $none = Invoke-AllowCopies -Server $fake.Server -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
            Assert ($none.Text -like 'Choose a folder first*Backup & restore*') "no folder: $($none.Text)"
            $drive = Invoke-AllowCopies -Server $fake.Server -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
            Assert ($drive.Text -like "PromptBackup can't be allowed to write to C:\: it is a whole drive*") "a drive: $($drive.Text)"
            $make = Invoke-AllowCopies -Server $fake.Server -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
            Assert ($make.Text -eq "$allow\make me isn't there yet. Make the folder (in File Explorer, for example), then open PromptBackup - Allow backup copies again.") "not there: $($make.Text)"
            $full = Invoke-AllowCopies -Server $fake.Server -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
            Assert ($full.Text -eq "PromptBackup can't be allowed to write to $crowded`: it has another file in it (taxes.pdf): make a new, empty folder for the copies. Choose another folder in PromptBackup > Backup & restore.") "other files: $($full.Text)"
            $declined = Invoke-AllowCopies -Server $fake.Server -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid $serviceSid
            Assert ($declined.Text -eq 'Nothing was changed.') "declined: $($declined.Text)"
            $uac = Invoke-AllowCopies -Server $fake.Server -Confirm $yes -Elevate { param($f) $null } -Rules $noRules -ServiceSid $serviceSid
            Assert ($uac.Text -like 'Nothing was changed: Windows didn''t get your permission*') "UAC: $($uac.Text)"
            Assert ($script:asked -ceq "Let PromptBackup write its backup copies to this folder?`n`n$realCopies`n`nWindows then " +
                'asks whether Windows PowerShell may make changes: that is this step. PromptBackup gets access to this ' +
                'folder and what is in it, nothing else.') "asked: $script:asked"
            $script:elevated = $null
            $done = Invoke-AllowCopies -Server $fake.Server -Confirm $yes -Elevate { param($f) $script:elevated = $f; 0 } -Rules $noRules -ServiceSid $serviceSid
            Assert ($script:elevated -ceq $realCopies) "elevated with: $script:elevated"
            Assert ($done.Text -eq "Done: PromptBackup may now write to $realCopies, and only there.`n`nThe newest backup was copied there and checked.") "done: $($done.Text)"
            $failed = Invoke-AllowCopies -Server $fake.Server -Confirm $yes -Elevate { param($f) 1 } -Rules $noRules -ServiceSid $serviceSid
            Assert ($failed.Icon -eq 'Error' -and $failed.Text -like "Windows didn't give PromptBackup access to*(code 1)*") "failed: $($failed.Text)"
            $said = Invoke-AllowCopies -Server $fake.Server -Confirm $yes -Rules $noRules -ServiceSid $serviceSid `
                -Elevate { param($f) @{ Code = 2; Reason = 'it has another file in it (taxes.pdf): make a new, empty folder for the copies' } }
            Assert ($said.Icon -eq 'Error' -and $said.Text -ceq "PromptBackup can't be allowed to write to $realCopies`: it has " +
                'another file in it (taxes.pdf): make a new, empty folder for the copies. Check the folder, then open ' +
                'PromptBackup - Allow backup copies again.') "the run's own reason: $($said.Text)"
            $busy = Invoke-AllowCopies -Server $fake.Server -Confirm $yes -Elevate { param($f) 3 } -Rules $noRules -ServiceSid $serviceSid
            Assert ($busy.Text -like "A program is using $realCopies right now (such as OneDrive syncing it)*try again in a moment.") "busy: $($busy.Text)"
            $noService = Invoke-AllowCopies -Server $fake.Server -Confirm $no -Elevate $neverElevate -Rules $noRules -ServiceSid ''
            Assert ($noService.Text -like 'PromptBackup''s service isn''t set up on this PC*run the PromptBackup setup again*') "no service: $($noService.Text)"
        } finally { $fake.Job | Wait-Job -Timeout 30 | Out-Null; $fake.Job | Remove-Job -Force }
        $requests = @(Get-Content $notes | Where-Object { $_ -ne 'ready' })
        $expected = @('GET /api/backup/copies HTTP/1.1') * 7 + @('POST /api/backup/copies/sync HTTP/1.1') +
            @('GET /api/backup/copies HTTP/1.1') * 4
        Assert (($requests -join '|') -eq ($expected -join '|')) "requests: $($requests -join '; ')"
    }
    Check 'allow: what the copy did once the folder is allowed, in plain words' {
        $say = { param($json) Format-CopyAfterAllow @{ Status = 200; Text = $json } }
        Assert ((& $say '{"problem":null,"lastCopyAt":null}') -eq 'The first copy is made after the next backup.') 'nothing yet'
        Assert ((& $say '{"problem":"missing"}') -like 'The folder isn''t there right now*') 'missing'
        Assert ((& $say '{"problem":"unplugged"}') -like 'The folder isn''t there right now*') 'unplugged'
        Assert ((& $say '{"problem":null,"copying":true}') -eq 'PromptBackup is copying the newest backup there now.') 'copying'
        Assert ((& $say '{"problem":"denied"}') -like '*still can''t write there*Controlled folder access*') 'denied'
        Assert ((& $say '{"problem":"failed","problemDetail":"There is not enough space on the disk."}') -eq
            'The copy didn''t work yet (There is not enough space on the disk.). It is tried again in a few minutes.') 'failed'
        Assert ((Format-CopyAfterAllow @{ Status = 0; Text = '' }) -eq 'PromptBackup makes the copy within a few minutes.') 'no answer'
    }
    Check 'PromptBackup.iss: the Start menu offers "PromptBackup - Allow backup copies" with the app''s port, no console' {
        $lines = [IO.File]::ReadAllLines((Join-Path $installer 'PromptBackup.iss'))
        $line = @($lines | Where-Object { $_ -like 'Name: "{autoprograms}\PromptBackup - Allow backup copies";*' })
        Assert ($line.Count -eq 1) 'no Start-menu item "PromptBackup - Allow backup copies"'
        Assert ($line[0] -match '-File ""\{app\}\\scripts\\allow-backup-copies\.ps1""') 'it does not run allow-backup-copies.ps1'
        Assert ($line[0] -match '-Server http://localhost:\{code:AppPortText\}') 'it does not pass the app''s port'
        Assert ($line[0] -match '-WindowStyle Hidden') 'it would show a console window'
        Assert ($line[0] -notmatch '-Grant') 'the Start menu must never start the run with administrator rights itself'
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
    Check 'setup-services.ps1: the app service starts with Windows after the database, restarts after a failure, has its own SID' {
        $text = [IO.File]::ReadAllText((Join-Path $scripts 'setup-services.ps1'))
        Assert ($text -notmatch '(?i)winsw') 'setup-services.ps1 still uses WinSW'
        Assert ($text -match 'New-Service [^\r\n]*-StartupType Automatic -DependsOn \$DbService') 'not registered to start automatically after the database'
        Assert ($text -match 'start= auto depend= %PB_DEP%') 'an update does not set the start mode and the dependency again'
        Assert ($text -match 'sc\.exe failure \$AppService reset= 3600 actions= restart/10000/restart/30000/restart/60000') 'no restarts after a failure'
        Assert ($text -match 'sc\.exe failureflag \$AppService 1') 'a stop with an error would not count as a failure'
        Assert ($text -match '<arguments>-Xms64m -Xmx512m -XX:\+ExitOnOutOfMemoryError -jar ') 'an app that ran out of memory would keep running half broken instead of being started again'
        $sid = $text.IndexOf('sc.exe sidtype $AppService unrestricted')
        Assert ($sid -ge 0) 'the app''s service gets no SID of its own (Allow backup copies grants NT SERVICE\PromptBackup)'
        Assert ($sid -lt $text.IndexOf('Start-Service -Name $AppService')) 'the SID type is set after the service started'
    }
    Check 'setup-services.ps1: only Administrators and SYSTEM may change the program folder; users may read and run it' {
        $file = Join-Path $scripts 'setup-services.ps1'
        $text = [IO.File]::ReadAllText($file)
        Assert ($text.IndexOf('Set-ProgramFolderAccess $AppDir') -gt 0 -and
            $text.IndexOf('Set-ProgramFolderAccess $AppDir') -lt $text.IndexOf('Start-Service -Name $DbService')) 'not set, or set after a service started'
        # the script's own functions and names, without running the setup
        $ast = [Management.Automation.Language.Parser]::ParseFile($file, [ref]$null, [ref]$null)
        foreach ($f in $ast.FindAll({ param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst] -and
                    @('Invoke-Native', 'Test-Link', 'Find-Link', 'Get-ProgramFolderProblem', 'Set-ProgramFolderAccess') -contains $n.Name }, $true)) {
            . ([scriptblock]::Create($f.Extent.Text))
        }
        foreach ($line in $text -split "`r?`n" | Where-Object { $_ -match '^\$(Admins|System|Users|LocalService|AppPackages|RestrictedAppPackages) = ' }) {
            . ([scriptblock]::Create($line))
        }
        Assert ($text -notmatch 'Failed processing') 'icacls'' words are read (they are in the PC''s language): read the permissions back'

        # links are reparse points that stand for another name; a cloud, deduplicated or compressed file is no link
        Add-Type -Namespace PbInstallerTests -Name Tag -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode, SetLastError = true)]
static extern Microsoft.Win32.SafeHandles.SafeFileHandle CreateFileW(string name, uint access, uint share, System.IntPtr security, uint disposition, uint flags, System.IntPtr template);
[System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
static extern bool DeviceIoControl(Microsoft.Win32.SafeHandles.SafeFileHandle h, uint code, byte[] inBuffer, int inSize, System.IntPtr outBuffer, int outSize, out int returned, System.IntPtr overlapped);
// marks a file with a reparse point of another vendor (as cloud and backup programs do; no driver here: only marked)
public static void Mark(string path, uint tag) {
    using (var h = CreateFileW(path, 0x40000000 | 0x80, 7, System.IntPtr.Zero, 3, 0x00200000, System.IntPtr.Zero)) {
        if (h.IsInvalid) throw new System.ComponentModel.Win32Exception();
        byte[] buffer = new byte[28]; // REPARSE_GUID_DATA_BUFFER: tag, length 4, reserved, a GUID, 4 bytes
        System.BitConverter.GetBytes(tag).CopyTo(buffer, 0);
        System.BitConverter.GetBytes((ushort) 4).CopyTo(buffer, 4);
        System.Guid.NewGuid().ToByteArray().CopyTo(buffer, 8);
        int returned;
        if (!DeviceIoControl(h, 0x900A4 /* FSCTL_SET_REPARSE_POINT */, buffer, buffer.Length, System.IntPtr.Zero, 0, out returned, System.IntPtr.Zero)) {
            throw new System.ComponentModel.Win32Exception();
        }
    }
}
'@
        $marked = Join-Path $tmp 'program-marked'
        New-Item -ItemType Directory -Force -Path "$marked\sub" | Out-Null
        [IO.File]::WriteAllText("$marked\sub\placeholder.txt", 'x')
        [PbInstallerTests.Tag]::Mark("$marked\sub\placeholder.txt", 0x00000123)
        Assert ((Get-Item -LiteralPath "$marked\sub\placeholder.txt").Attributes -band [IO.FileAttributes]::ReparsePoint) 'the file was not marked'
        Assert ($null -eq (Find-Link $marked)) "a marked file is taken for a link: $(Find-Link $marked)"
        & cmd.exe /c mklink /J "$marked\sub\away" "$tmp" | Out-Null
        Assert ((Find-Link $marked) -eq "$marked\sub\away") "a junction: $(Find-Link $marked)"
        & cmd.exe /c rmdir "$marked\sub\away" | Out-Null

        # a program folder made beforehand, open to Everyone, with a junction in it: nothing is changed
        $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
        $elevated = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole('Administrators')
        $owner = if ($elevated) { $Admins } else { "*$me" } # only administrators may give Administrators a folder
        $app = Join-Path $tmp 'program'
        $outside = Join-Path $tmp 'program-outside'
        New-Item -ItemType Directory -Force -Path (Join-Path $app 'jre\bin'), $outside | Out-Null
        Set-Content -LiteralPath (Join-Path $app 'jre\bin\java.exe') -Value 'x'
        & icacls.exe $app /grant '*S-1-1-0:(OI)(CI)F' /Q | Out-Null
        & icacls.exe $outside /grant '*S-1-1-0:(OI)(CI)M' /Q | Out-Null
        & cmd.exe /c mklink /J "$app\jre\elsewhere" "$outside" | Out-Null
        $refused = ''
        try { Set-ProgramFolderAccess $app -Owner $owner } catch { $refused = $_.Exception.Message }
        Assert ($refused -ceq "The program folder has a link in it ($app\jre\elsewhere), so its permissions can't be set safely. " +
            'Remove the link, or install PromptBackup in another folder (such as C:\Program Files\PromptBackup), then run the setup again.') "refused: $refused"
        $everyone = { param($p) @((Get-Acl -LiteralPath $p).GetAccessRules($true, $false, [Security.Principal.SecurityIdentifier]) |
                Where-Object { $_.IdentityReference.Value -eq 'S-1-1-0' }).Count }
        Assert ((& $everyone $app) -eq 1 -and (& $everyone $outside) -eq 1) 'something was changed although the folder has a link'

        # without the link: Everyone's entry is gone, the owner is set everywhere, and everything in it takes our entries
        & cmd.exe /c rmdir "$app\jre\elsewhere" | Out-Null
        try {
            Set-ProgramFolderAccess $app -Owner $owner
            $expected = @('S-1-5-32-544 FullControl', 'S-1-5-18 FullControl', 'S-1-5-32-545 ReadAndExecute, Synchronize',
                'S-1-5-19 ReadAndExecute, Synchronize', 'S-1-15-2-1 ReadAndExecute, Synchronize', 'S-1-15-2-2 ReadAndExecute, Synchronize') |
                Sort-Object
            $acl = Get-Acl -LiteralPath $app
            $entries = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) |
                ForEach-Object { "$($_.IdentityReference.Value) $($_.FileSystemRights)" } | Sort-Object)
            Assert ($acl.AreAccessRulesProtected) 'the program folder still takes its permissions from the folder above'
            Assert (($entries -join '; ') -eq ($expected -join '; ')) "entries: $($entries -join '; ')"
            $deep = Get-Acl -LiteralPath (Join-Path $app 'jre\bin\java.exe')
            $own = @($deep.GetAccessRules($true, $false, [Security.Principal.SecurityIdentifier])).Count
            $inherited = @($deep.GetAccessRules($false, $true, [Security.Principal.SecurityIdentifier]) |
                ForEach-Object { "$($_.IdentityReference.Value) $($_.FileSystemRights)" } | Sort-Object)
            Assert ($own -eq 0 -and ($inherited -join '; ') -eq ($expected -join '; ')) "a file deep in it: own $own, inherited $($inherited -join '; ')"
            foreach ($p in $app, (Join-Path $app 'jre\bin\java.exe')) {
                $o = (Get-Acl -LiteralPath $p).GetOwner([Security.Principal.SecurityIdentifier]).Value
                Assert ("*$o" -eq $owner) "$p is owned by $o"
            }
            Assert ((& $everyone $outside) -eq 1) 'the folder outside was changed'

            # what icacls left is read back, not taken from its words: a file it couldn't change stops the setup
            $expectedSids = @{ 'S-1-5-32-544' = 0x1F01FF; 'S-1-5-18' = 0x1F01FF; 'S-1-5-32-545' = 0x1200A9; 'S-1-5-19' = 0x1200A9
                'S-1-15-2-1' = 0x1200A9; 'S-1-15-2-2' = 0x1200A9 }
            Assert ($null -eq (Get-ProgramFolderProblem $app $owner $expectedSids)) "a problem: $(Get-ProgramFolderProblem $app $owner $expectedSids)"
            $file = Join-Path $app 'jre\bin\java.exe'
            & icacls.exe $file /grant '*S-1-1-0:R' /Q | Out-Null
            $problem = Get-ProgramFolderProblem $app $owner $expectedSids
            Assert ($problem -ceq "$file has permissions of its own") "an entry of its own: $problem"
            & icacls.exe $file /reset /Q | Out-Null
            & icacls.exe (Join-Path $app 'jre') /grant '*S-1-1-0:(OI)(CI)R' /Q | Out-Null
            $problem = Get-ProgramFolderProblem $app $owner $expectedSids
            Assert ($problem -ceq "$(Join-Path $app 'jre') has permissions of its own") "a folder's own entry: $problem"
            & icacls.exe (Join-Path $app 'jre') /reset /T /Q | Out-Null
            $problem = Get-ProgramFolderProblem $app '*S-1-5-18' $expectedSids
            Assert ($problem -ceq "$app is owned by $($owner.TrimStart('*')), not *S-1-5-18") "another owner: $problem"
            $problem = Get-ProgramFolderProblem $app $owner @{ 'S-1-5-32-544' = 0x1F01FF }
            Assert ($problem -like "$app has the entries S-1-15-2-1 0x1200A9; *, not S-1-5-32-544 0x1F01FF") "other entries: $problem"
        } finally {
            if (-not $elevated) { & icacls.exe $app /grant "*${me}:(OI)(CI)F" /T /C /Q | Out-Null } # so the test folder can go
        }
    }
    Check 'install.ps1 adds the Start-menu entry "Allow backup copies" as the setup does; uninstall.ps1 removes it' {
        $install = [IO.File]::ReadAllText((Join-Path $scripts 'install.ps1'))
        $iss = [IO.File]::ReadAllText((Join-Path $installer 'PromptBackup.iss'))
        $setupArguments = [regex]::Match($iss, 'Name: "\{autoprograms\}\\PromptBackup - Allow backup copies";[^\r\n]*Parameters: "([^\r\n]*?)"; IconFilename').Groups[1].Value
        $setupArguments = $setupArguments.Replace('""', '"').Replace('{app}', '$AppDir').Replace('{code:AppPortText}', '$appPort')
        Assert ($setupArguments -like '*allow-backup-copies.ps1*') "the setup's entry: $setupArguments"
        $scriptArguments = [regex]::Match($install, '\$allow\.Arguments = "([^\r\n]*)"').Groups[1].Value.Replace('`"', '"')
        Assert ($scriptArguments -ceq $setupArguments) "install.ps1: $scriptArguments; the setup: $setupArguments"
        Assert ($install -match '\$AppService - Allow backup copies\.lnk') 'install.ps1 names it as the setup does'
        $uninstall = [IO.File]::ReadAllText((Join-Path $scripts 'uninstall.ps1'))
        Assert ($uninstall -match 'Remove-Item -LiteralPath [^\r\n]*\$AppService - Allow backup copies\.lnk') 'uninstall.ps1 leaves it behind'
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
