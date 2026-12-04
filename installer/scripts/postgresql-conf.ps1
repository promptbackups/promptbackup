# PromptBackup's settings for its PostgreSQL: a marked block at the end of postgresql.conf, rewritten on every setup run
# (the last "port =" line wins, so a port chosen in a later setup takes effect). Dot-sourced by setup-services.ps1;
# tested by installer\test\installer-scripts.tests.ps1.

# initdb writes Windows locale names in the ANSI code page (e.g. 'Turkish_Türkiye.1254'): read and write the file as
# Latin-1, which maps every byte to one character and back, so nothing outside our (ASCII) block ever changes.
$PostgresConfEncoding = [Text.Encoding]::GetEncoding(28591)

function Read-PostgresConf([string]$Path) {
    return [IO.File]::ReadAllText($Path, $PostgresConfEncoding)
}

function Write-PostgresConf([string]$Path, [string]$Text) {
    [IO.File]::WriteAllText($Path, $Text, $PostgresConfEncoding)
}

<#
    The conf text with our block for $Port: {Text, PreviousPort (the port of our earlier block, or $null), Changed}.
    An earlier block is replaced: marked (begin..end) or from an early build (unmarked, always at the end of the file).
#>
function Get-PromptBackupConf([string]$Text, [int]$Port) {
    $previousPort = $null
    $ourBlock = [regex]::Match($Text, '(?s)# ---- PromptBackup.*')
    if ($ourBlock.Success) {
        $portLine = [regex]::Match($ourBlock.Value, '(?m)^port = (\d+)')
        if ($portLine.Success) { $previousPort = [int]$portLine.Groups[1].Value }
    }
    $block = "# ---- PromptBackup begin: private instance for the PromptBackup app on this computer only`n" +
        "listen_addresses = '127.0.0.1'`nport = $Port`nmax_connections = 30`nlogging_collector = on`n" +
        "log_directory = 'log'`nlog_filename = 'postgresql-%a.log'`nlog_truncate_on_rotation = on`n" +
        "log_rotation_age = 1d`n# ---- PromptBackup end"
    $rest = [regex]::Replace($Text, '(?s)# ---- PromptBackup begin.*?# ---- PromptBackup end\r?\n?', '')
    $rest = [regex]::Replace($rest, '(?s)# ---- PromptBackup: private instance.*$', '')
    $new = $rest.TrimEnd() + "`n`n" + $block + "`n"
    return [pscustomobject]@{ Text = $new; PreviousPort = $previousPort; Changed = ($new -ne $Text) }
}
