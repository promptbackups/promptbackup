<#
.SYNOPSIS
    Runs every PromptBackup check and prints one summary.
.DESCRIPTION
    1. Java tests (mvn verify; Testcontainers, so Docker must be running)
    2. UI checks (node scripts/test-markdown.js)
    3. Chrome extension tests (node --test chrome-extension/test/*.test.mjs)
    4. Installer script checks (installer\test\installer-scripts.tests.ps1: port decisions, postgresql.conf rewrite)
       and service host checks (installer\test\service-host.tests.ps1: the program that runs the app as a service)
    5. Smoke tests against a running server (skipped when -Url does not answer /actuator/health).
       They create and delete their own uniquely named test data.
    Exit code 0 only when every check that ran passed.
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1
    powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1 -SkipJava -Url http://localhost:18081
#>
param(
    [string]$Url = 'http://localhost:18080',
    [switch]$SkipJava
)

$root = Split-Path -Parent $PSScriptRoot
$results = New-Object System.Collections.Generic.List[object]

function Invoke-Check([string]$Name, [scriptblock]$Command) {
    Write-Host ''
    Write-Host "=== $Name" -ForegroundColor Cyan
    $started = Get-Date
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'   # native tools write progress to stderr; only the exit code decides
    try {
        & $Command
        $code = $LASTEXITCODE
    } catch {
        Write-Host $_ -ForegroundColor Red
        $code = 1
    } finally {
        $ErrorActionPreference = $previous
    }
    $seconds = [int]((Get-Date) - $started).TotalSeconds
    $results.Add([pscustomobject]@{ Check = $Name; Result = $(if ($code -eq 0) { 'PASS' } else { "FAIL ($code)" }); Seconds = $seconds })
}

Push-Location $root
try {
    if ($SkipJava) {
        $results.Add([pscustomobject]@{ Check = 'Java tests'; Result = 'skipped (-SkipJava)'; Seconds = 0 })
    } else {
        Invoke-Check 'Java tests (mvn verify)' { mvn -q verify }
    }
    Invoke-Check 'UI checks' { node scripts/test-markdown.js }
    Invoke-Check 'Chrome extension tests' { node --test chrome-extension/test/common.test.mjs chrome-extension/test/media.test.mjs chrome-extension/test/prompts.test.mjs chrome-extension/test/insert.test.mjs }
    Invoke-Check 'Installer script checks' { powershell -NoProfile -ExecutionPolicy Bypass -File installer/test/installer-scripts.tests.ps1 }
    Invoke-Check 'Service host checks' { powershell -NoProfile -ExecutionPolicy Bypass -File installer/test/service-host.tests.ps1 }

    $up = $false
    try {
        $up = (Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 "$Url/actuator/health").StatusCode -eq 200
    } catch {
        $up = $false
    }
    # A real Python, not the Microsoft Store stub in WindowsApps that some PATHs list first
    $python = Get-Command python, python3 -All -ErrorAction SilentlyContinue |
        Where-Object { $_.Source -notlike '*\WindowsApps\*' } | Select-Object -First 1 -ExpandProperty Source
    if ($up -and -not $python) {
        $results.Add([pscustomobject]@{ Check = 'Smoke tests'; Result = 'FAIL (no Python found)'; Seconds = 0 })
    } elseif ($up) {
        foreach ($smoke in 'test-roundtrip.py', 'test-workspace-notes.py', 'mcp-smoke-test.py') {
            Invoke-Check "Smoke: $smoke" { & $python "scripts/$smoke" $Url }
        }
    } else {
        $results.Add([pscustomobject]@{ Check = "Smoke tests ($Url)"; Result = 'skipped (server not healthy)'; Seconds = 0 })
    }
} finally {
    Pop-Location
}

Write-Host ''
Write-Host '=== Summary' -ForegroundColor Cyan
$results | Format-Table -AutoSize | Out-String | Write-Host
$failed = @($results | Where-Object { $_.Result -like 'FAIL*' }).Count
if ($failed -gt 0) {
    Write-Host "$failed check(s) failed" -ForegroundColor Red
    exit 1
}
Write-Host 'All checks that ran passed' -ForegroundColor Green
exit 0
