<#
.SYNOPSIS
    "PromptBackup - Connect AI tools" in the Start menu: connects Claude Code, GitHub Copilot (VS Code, with it the
    Copilot CLI, and IntelliJ), Claude Desktop, Codex CLI and Gemini CLI of the person who clicks it to this
    PromptBackup, then says what it did in a message box.

.DESCRIPTION
    The setup does this too when its "Connect Claude Code..." box is ticked, but a Microsoft Store install is silent
    and leaves it out, and AI tools installed after PromptBackup are not connected by it. Runs without administrator
    rights. What it adds is recorded like the setup's own connections, so uninstalling PromptBackup removes it again.
    The installer checks dot-source this file for its functions (installer\test\installer-scripts.tests.ps1).

    powershell -ExecutionPolicy Bypass -File connect-ai-tools.ps1 [-Server http://localhost:18080] [-NoDialog]
#>
param(
    # the address of this PromptBackup; the Start-menu item passes the installation's port
    [string]$Server = 'http://localhost:18080',
    # the installation folder (this script lives in its scripts folder)
    [string]$AppDir = (Split-Path $PSScriptRoot -Parent),
    # the Java that runs the app; by default the one bundled with it
    [string]$Java = '',
    # print the result instead of showing it in a message box
    [switch]$NoDialog
)

function Get-ConnectArguments([string]$AppDir, [string]$Server) {
    return @('-jar', (Join-Path $AppDir 'prompt-store.war'), 'setup', 'integrations', '--server', $Server, '--installer',
        '--log')
}

# The app's answer ("done: ...", "to do: ..." and a closing line) as the message box text and icon.
function Format-ConnectResult([string[]]$Lines, [int]$ExitCode) {
    $Lines = @($Lines | Where-Object { $_ -and $_.Trim() })
    $log = Join-Path $env:LOCALAPPDATA 'PromptBackup\setup-integrations.log'
    if ($ExitCode -ne 0) {
        $text = 'PromptBackup could not connect your AI tools.'
        if ($Lines.Count) { $text += "`n`n" + ($Lines -join "`n") }
        $text += "`n`nTry again, or see $log for the details."
        return @{ Text = $text; Icon = 'Error' }
    }
    $done = @($Lines | Where-Object { $_ -like 'done: *' } | ForEach-Object { '- ' + $_.Substring(6) })
    $todo = @($Lines | Where-Object { $_ -like 'to do: *' } | ForEach-Object { '- ' + $_.Substring(7) })
    $rest = @($Lines | Where-Object { $_ -notlike 'done: *' -and $_ -notlike 'to do: *' } | ForEach-Object {
            if ($_ -like 'No * settings found *') {
                'No Claude Code, GitHub Copilot, Claude Desktop, Codex CLI or Gemini CLI was found for your account ' +
                'on this PC. Install one, then open PromptBackup - Connect AI tools again.'
            } else { $_ }
        })
    $parts = @()
    if ($done.Count) { $parts += "Connected:`n" + ($done -join "`n") }
    if ($todo.Count) { $parts += "Still to do:`n" + ($todo -join "`n") }
    $parts += $rest
    $icon = if ($todo.Count) { 'Warning' } else { 'Information' }
    return @{ Text = ($parts -join "`n`n"); Icon = $icon }
}

if ($MyInvocation.InvocationName -eq '.') { return } # dot-sourced by the installer checks: the functions only

if (-not $Java) { $Java = Join-Path $AppDir 'jre\bin\java.exe' }
$lines = @()
$code = 1
try {
    $lines = @(& $Java @(Get-ConnectArguments -AppDir $AppDir -Server $Server) 2>&1 | ForEach-Object { "$_" })
    $code = $LASTEXITCODE
} catch {
    $lines = @($_.Exception.Message)
}
$result = Format-ConnectResult -Lines $lines -ExitCode $code
if ($NoDialog) {
    $result.Text
} else {
    Add-Type -AssemblyName System.Windows.Forms
    # an owner that stays on top: a message box from a hidden PowerShell could otherwise open behind other windows
    $owner = New-Object System.Windows.Forms.Form -Property @{ TopMost = $true; ShowInTaskbar = $false }
    [void][System.Windows.Forms.MessageBox]::Show($owner, $result.Text, 'PromptBackup - Connect AI tools', 'OK', $result.Icon)
    $owner.Dispose()
}
exit $code
