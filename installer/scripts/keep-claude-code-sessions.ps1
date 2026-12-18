<#
.SYNOPSIS
    Claude Code's SessionEnd hook: keeps every Claude Code session in PromptBackup before Claude Code deletes it.

.DESCRIPTION
    "PromptBackup - Connect AI tools" (and the setup's "Connect Claude Code..." box) put it into ~/.claude/settings.json.
    Claude Code gives SessionEnd hooks 1.5 seconds, so this returns at once: it starts itself again, hidden, with
    -Background, and that run hands PromptBackup every session that changed since its last good run (all of them the
    first time), oldest first. PromptBackup imports each like Backup & restore > Import from Claude Code, so only what is
    new is added and nothing saved over MCP is added twice.

    Only Claude Code's own transcripts are read: the .jsonl files in its projects folder (CLAUDE_CONFIG_DIR's when that
    is set), not those of subagents. They go only to PromptBackup on this computer (127.0.0.1), never through a proxy.
    When PromptBackup isn't running nothing is shown, and the next run catches up. When keeping was turned off in
    PromptBackup, the hook takes itself out of Claude Code's settings. Each run's result is a line in
    %LOCALAPPDATA%\PromptBackup\claude-code-sessions.log.
    The installer checks dot-source this file for its functions (installer\test\installer-scripts.tests.ps1).

    powershell -File keep-claude-code-sessions.ps1 -Server http://localhost:18080 [-TurnOn]
#>
param(
    # PromptBackup's address; anything but this computer is refused
    [string]$Server = 'http://localhost:18080',
    # the hand-over itself, which the hook starts hidden
    [switch]$Background,
    # the session that just ended (the hook's input names it): handed over even if its file time looks older
    [string]$Transcript = '',
    # started by Connect AI tools: keeping is turned on, and PromptBackup may still be starting
    [switch]$TurnOn,
    # a sandbox home instead of the person's (setup integrations --home): its sessions, its state and its settings
    [string]$HomeDir = '',
    # the installation folder (this script lives in its scripts folder)
    [string]$AppDir = (Split-Path $PSScriptRoot -Parent),
    # the Java that runs the app's setup; by default the one bundled with it
    [string]$Java = ''
)

# PromptBackup's address with 127.0.0.1 for its host; $null when it names another computer or isn't plain http.
function Get-LoopbackServer([string]$Server) {
    try { $uri = [Uri]$Server.Trim() } catch { return $null }
    if (-not $uri.IsAbsoluteUri -or $uri.Scheme -ne 'http') { return $null }
    $ip = $null
    if ($uri.DnsSafeHost -ne 'localhost' -and -not ([Net.IPAddress]::TryParse($uri.DnsSafeHost, [ref]$ip) -and
            [Net.IPAddress]::IsLoopback($ip))) { return $null }
    return "http://127.0.0.1:$($uri.Port)"
}

# Where Claude Code keeps its sessions: the sandbox's, CLAUDE_CONFIG_DIR's projects folder, or ~/.claude/projects.
function Get-ClaudeProjectsDir([string]$HomeDir) {
    # IO.Path, not Join-Path: that refuses a drive that isn't there
    if ($HomeDir) { return [IO.Path]::Combine($HomeDir, '.claude\projects') }
    if ($env:CLAUDE_CONFIG_DIR) { return [IO.Path]::Combine($env:CLAUDE_CONFIG_DIR, 'projects') }
    return [IO.Path]::Combine([Environment]::GetFolderPath('UserProfile'), '.claude\projects')
}

# This script's folder for its state and log: %LOCALAPPDATA%\PromptBackup (the sandbox's with -HomeDir).
function Get-KeepDir([string]$HomeDir) {
    $local = if ($HomeDir) { [IO.Path]::Combine($HomeDir, 'AppData\Local') } else {
        [Environment]::GetFolderPath('LocalApplicationData') }
    return [IO.Path]::Combine($local, 'PromptBackup')
}

# True for one of Claude Code's session files: an existing .jsonl in its projects folder, not a subagent's.
function Test-SessionFile([string]$Path, [string]$ProjectsDir) {
    if (-not $Path -or -not $ProjectsDir) { return $false }
    try {
        $full = [IO.Path]::GetFullPath($Path)
        $root = [IO.Path]::GetFullPath($ProjectsDir).TrimEnd('\', '/') + '\'
    } catch { return $false }
    if (-not $full.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) { return $false }
    if ([IO.Path]::GetExtension($full) -ne '.jsonl') { return $false }
    if ($full.Substring($root.Length).Split('\') -contains 'subagents') { return $false }
    return [IO.File]::Exists($full)
}

# The transcript_path of Claude Code's hook input (JSON); '' when it has none.
function Get-HookTranscript([string]$HookInput) {
    if (-not $HookInput -or -not $HookInput.Trim()) { return '' }
    try { $value = ($HookInput | ConvertFrom-Json).transcript_path } catch { return '' }
    if ($value -is [string]) { return $value }
    return ''
}

# The sessions to hand over, oldest first: every one changed after $Since (all of them when it is $null), and $Transcript.
function Get-SessionsToKeep([string]$ProjectsDir, $Since, [string]$Transcript = '') {
    $files = @()
    if ($ProjectsDir -and (Test-Path -LiteralPath $ProjectsDir -PathType Container)) {
        $files = @(Get-ChildItem -LiteralPath $ProjectsDir -Recurse -File -Filter '*.jsonl' -ErrorAction SilentlyContinue |
            Where-Object { $_.Length -gt 0 -and ($null -eq $Since -or $_.LastWriteTimeUtc -gt $Since) -and
                (Test-SessionFile $_.FullName $ProjectsDir) })
    }
    if ($Transcript -and (Test-SessionFile $Transcript $ProjectsDir)) {
        $full = [IO.Path]::GetFullPath($Transcript)
        if (-not ($files | Where-Object { $_.FullName -eq $full })) { $files += Get-Item -LiteralPath $full }
    }
    return @($files | Sort-Object LastWriteTimeUtc, FullName | ForEach-Object { $_.FullName })
}

# When the last good run started (UTC), or $null before the first one.
function Read-KeepStamp([string]$File) {
    if (-not (Test-Path -LiteralPath $File)) { return $null }
    try {
        return [DateTime]::Parse((Get-Content -LiteralPath $File -TotalCount 1), [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::RoundtripKind).ToUniversalTime()
    } catch { return $null }
}

function Write-KeepStamp([string]$File, [DateTime]$At) {
    New-Item -ItemType Directory -Force -Path (Split-Path $File) | Out-Null
    [IO.File]::WriteAllText($File, $At.ToUniversalTime().ToString('o'))
}

# One request to PromptBackup on this computer, never through a proxy: @{ Status; Text }, Status 0 when it can't be reached.
function Invoke-KeepRequest([string]$Method, [string]$Url, [byte[]]$Body = $null, [string]$ContentType = 'application/json',
        [int]$TimeoutSeconds = 600) {
    $request = [Net.HttpWebRequest]::Create($Url)
    $request.Method = $Method
    $request.Proxy = $null
    $request.KeepAlive = $false
    $request.ServicePoint.Expect100Continue = $false # send the session at once, without asking first
    $request.Timeout = $TimeoutSeconds * 1000
    $request.ReadWriteTimeout = $TimeoutSeconds * 1000
    $request.ContentType = $ContentType
    $response = $null
    try {
        if ($Method -ne 'GET') {
            $request.ContentLength = if ($Body) { $Body.Length } else { 0 }
            $out = $request.GetRequestStream()
            try { if ($Body) { $out.Write($Body, 0, $Body.Length) } } finally { $out.Dispose() }
        }
        $response = $request.GetResponse()
    } catch {
        $e = $_.Exception
        while ($e -and -not ($e -is [Net.WebException])) { $e = $e.InnerException }
        if ($e -and $e.Response) { $response = $e.Response } else { return @{ Status = 0; Text = $_.Exception.Message } }
    }
    try {
        $reader = New-Object IO.StreamReader($response.GetResponseStream(), [Text.Encoding]::UTF8)
        return @{ Status = [int]$response.StatusCode; Text = $reader.ReadToEnd() }
    } finally { $response.Close() }
}

# Hands one session file to PromptBackup, read while Claude Code may still have it open.
function Send-Session([string]$Server, [string]$Path, [string]$Round) {
    $stream = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]'ReadWrite, Delete')
    try {
        $bytes = New-Object byte[] $stream.Length
        $read = 0
        while ($read -lt $bytes.Length) {
            $n = $stream.Read($bytes, $read, $bytes.Length - $read)
            if ($n -le 0) { break }
            $read += $n
        }
    } finally { $stream.Dispose() }
    if ($read -lt $bytes.Length) { [Array]::Resize([ref]$bytes, $read) } # it got shorter while being read
    return Invoke-KeepRequest 'POST' "$Server/api/claude-code/sessions?round=$Round" $bytes 'application/x-ndjson'
}

# The app's setup that takes this hook (and only it) out of Claude Code's settings.
function Get-RemoveHookArguments([string]$AppDir, [string]$HomeDir) {
    $arguments = @('-jar', (Join-Path $AppDir 'prompt-store.war'), 'setup', 'integrations', '--remove', '--only',
        'CLAUDE_SESSION_HOOK', '--installer', '--log')
    if ($HomeDir) { $arguments += @('--home', $HomeDir) }
    return $arguments
}

# Keeping was turned off in PromptBackup: take the hook out (as Connect AI tools put it in) and tell PromptBackup.
function Remove-KeepHook([string]$Server, [string]$AppDir, [string]$HomeDir, [string]$Java) {
    if (-not $Java) { $Java = Join-Path $AppDir 'jre\bin\java.exe' }
    $output = @(& $Java @(Get-RemoveHookArguments -AppDir $AppDir -HomeDir $HomeDir) 2>&1 | ForEach-Object { "$_" })
    if ($LASTEXITCODE -ne 0) { return "the hook could not be taken out of Claude Code: $($output -join ' ')" }
    [void](Invoke-KeepRequest 'POST' "$Server/api/claude-code/keeping/hook-removed" -TimeoutSeconds 30)
    return 'keeping is turned off in PromptBackup: the hook took itself out of Claude Code'
}

# The arguments that start this script hidden for the hand-over (Start-Process joins them with spaces, unquoted).
function Get-BackgroundArguments([string]$Script, [string]$Server, [string]$Transcript, [bool]$TurnOn, [string]$HomeDir,
        [string]$AppDir, [string]$Java) {
    $quote = { param($v) '"' + ($v -replace '(\\+)$', '$1$1') + '"' }
    $arguments = @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File',
        (& $quote $Script), '-Server', $Server, '-Background', '-AppDir', (& $quote $AppDir))
    if ($Transcript) { $arguments += @('-Transcript', (& $quote $Transcript)) }
    if ($TurnOn) { $arguments += '-TurnOn' }
    if ($HomeDir) { $arguments += @('-HomeDir', (& $quote $HomeDir)) }
    if ($Java) { $arguments += @('-Java', (& $quote $Java)) }
    return $arguments
}

# The hand-over: every session changed since the last good run, one run at a time; its result in a few words.
function Invoke-KeepSessions([string]$Server, [string]$Transcript, [bool]$TurnOn, [string]$HomeDir, [string]$AppDir,
        [string]$Java, [int]$StartupTries = 36) {
    $stampFile = Join-Path (Get-KeepDir $HomeDir) 'claude-code-sessions.txt'
    $mutex = New-Object Threading.Mutex($false, 'Local\PromptBackupKeepClaudeCodeSessions')
    $owned = $false
    try {
        try { $owned = $mutex.WaitOne([TimeSpan]::FromMinutes(30)) } catch [Threading.AbandonedMutexException] { $owned = $true }
        if ($TurnOn) {
            # Connect AI tools: PromptBackup may still be starting (its first start takes a minute)
            for ($try = 1; $try -le $StartupTries; $try++) {
                $on = Invoke-KeepRequest 'POST' "$Server/api/claude-code/keeping/connected" -TimeoutSeconds 30
                if ($on.Status -ne 0) { break }
                if ($try -lt $StartupTries) { Start-Sleep -Seconds 5 }
            }
            if ($on.Status -eq 0) { return 'PromptBackup is not running: nothing handed over yet' }
        }
        $started = [DateTime]::UtcNow
        $sessions = @(Get-SessionsToKeep (Get-ClaudeProjectsDir $HomeDir) (Read-KeepStamp $stampFile) $Transcript)
        $round = [guid]::NewGuid().ToString('N')
        $sent = 0
        $added = 0
        $skipped = 0
        foreach ($session in $sessions) {
            $answer = Send-Session $Server $session $round
            if ($answer.Status -eq 200) {
                $sent++
                try { $added += [int](($answer.Text | ConvertFrom-Json).added) } catch { }
            } elseif ($answer.Status -eq 409) {
                return Remove-KeepHook -Server $Server -AppDir $AppDir -HomeDir $HomeDir -Java $Java
            } elseif ($answer.Status -eq 0 -or $answer.Status -ge 500) {
                return "PromptBackup could not take the sessions ($(if ($answer.Status) { "HTTP $($answer.Status)" } else { 'not running' })): " +
                    "$sent of $($sessions.Count) handed over, the next run catches up"
            } else {
                $skipped++ # not a session after all, or one it can't read: the others go on
            }
        }
        Write-KeepStamp $stampFile $started
        $line = "$sent of $($sessions.Count) session$(if ($sessions.Count -ne 1) { 's' }) handed over, " +
            "$added new chat$(if ($added -ne 1) { 's' })"
        if ($skipped) { $line += ", $skipped refused" }
        return $line
    } finally {
        if ($owned) { $mutex.ReleaseMutex() }
        $mutex.Dispose()
    }
}

# One line in claude-code-sessions.log, which is cut to its newer half past 256 KB.
function Write-KeepLog([string]$HomeDir, [string]$Text) {
    $dir = Get-KeepDir $HomeDir
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $log = Join-Path $dir 'claude-code-sessions.log'
    if ((Test-Path -LiteralPath $log) -and (Get-Item -LiteralPath $log).Length -gt 256KB) {
        $lines = [IO.File]::ReadAllLines($log)
        [IO.File]::WriteAllLines($log, $lines[[int]($lines.Count / 2)..($lines.Count - 1)])
    }
    [IO.File]::AppendAllText($log, "$((Get-Date).ToString('yyyy-MM-dd HH:mm:ss')) $Text`r`n")
}

if ($MyInvocation.InvocationName -eq '.') { return } # dot-sourced by the installer checks: the functions only

$Server = Get-LoopbackServer $Server
if (-not $Server) { exit 0 } # sessions go to this computer only

if (-not $Background) {
    # Claude Code waits for its SessionEnd hooks: read which session ended, start the hand-over hidden, return at once
    $hookInput = ''
    try { if ([Console]::IsInputRedirected) { $hookInput = [Console]::In.ReadToEnd() } } catch { }
    try {
        $arguments = Get-BackgroundArguments -Script $PSCommandPath -Server $Server -Transcript (Get-HookTranscript $hookInput) `
            -TurnOn $TurnOn.IsPresent -HomeDir $HomeDir -AppDir $AppDir -Java $Java
        Start-Process -FilePath (Join-Path $PSHOME 'powershell.exe') -ArgumentList ($arguments -join ' ') -WindowStyle Hidden
    } catch { }
    exit 0
}

try {
    $result = Invoke-KeepSessions -Server $Server -Transcript $Transcript -TurnOn $TurnOn.IsPresent -HomeDir $HomeDir `
        -AppDir $AppDir -Java $Java
} catch {
    $result = "stopped: $($_.Exception.Message)"
}
try { Write-KeepLog -HomeDir $HomeDir -Text $result } catch { }
exit 0
