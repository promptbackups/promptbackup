# The app's settings file, %ProgramData%\PromptBackup\.env: the setup owns its three database lines and rewrites only
# those on every run, so settings a person added there (for example PROMPTSTORE_BACKUP_CRON) survive updates.
# Dot-sourced by setup-services.ps1; tested by installer\test\installer-scripts.tests.ps1.

<#
    The .env text with $Values (an ordered DB_URL, DB_USERNAME, DB_PASSWORD) first and every other line of $Text after
    them, as it was and in its order. Older lines for the same keys go; a byte order mark and Windows line endings are
    dropped. A first install ($Text empty) gets just the database lines.
#>
function Get-AppEnv([string]$Text, [Collections.Specialized.OrderedDictionary]$Values) {
    $lines = [Collections.Generic.List[string]]::new()
    foreach ($key in $Values.Keys) { $lines.Add("$key=$($Values[$key])") }
    $kept = [Collections.Generic.List[string]]::new()
    if ($Text) {
        foreach ($line in ($Text.TrimStart([char]0xFEFF) -replace "`r`n", "`n") -split "`n") {
            $key = ($line -split '=', 2)[0].Trim()
            if (-not $Values.Contains($key)) { $kept.Add($line) }
        }
        while ($kept.Count -gt 0 -and $kept[$kept.Count - 1] -eq '') { $kept.RemoveAt($kept.Count - 1) }
    }
    $lines.AddRange($kept)
    return ($lines -join "`n") + "`n"
}
