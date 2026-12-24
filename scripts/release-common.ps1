# What release-build.ps1 and release-deploy.ps1 share. Dot-sourced after their param block: the functions read the
# caller's $Source (the tree being released) and $DryRun (print every command, run nothing that changes anything).
# ASCII only: Windows PowerShell 5.1 reads a script without a byte order mark in the ANSI code page.

$DockerImage = 'connctedkart/promptbackup'
$DockerPlatforms = 'linux/amd64', 'linux/arm64'
# what goes into each build: a build made from another commit still counts when these are the same
$SetupInputs = 'src', 'pom.xml', 'installer', 'chrome-extension', 'LICENSE'
$ImageInputs = 'src', 'pom.xml', 'docker', 'LICENSE', 'installer/THIRD-PARTY-NOTICES.txt'
# the cloud app's code, and with it how it is deployed (its settings)
$CloudInputs = 'src', 'pom.xml', 'cloud/Dockerfile'
$CloudDeployInputs = $CloudInputs + 'cloud/deploy.ps1', 'cloud/billing-settings.ps1'

$script:FailedPreconditions = 0
$script:Rollbacks = New-Object System.Collections.Generic.List[string]

# ------------------------------------------------------------------------------------------------ running programs
function Format-CommandLine([string]$Tool, [string[]]$Arguments) {
    # quoted so that a printed command can be pasted: PowerShell would split an unquoted a,b into two arguments
    $shown = @($Arguments | ForEach-Object { if ($_ -match '[\s,{}();|&<>^]') { '"' + $_ + '"' } else { $_ } })
    return (@($Tool) + $shown) -join ' '
}

function Write-CommandLine([string]$Text, [string]$WorkingDirectory = '') {
    if ($WorkingDirectory) { $Text = "$Text   (in $WorkingDirectory)" }
    if ($DryRun) { Write-Host "  [dry run] $Text" } else { Write-Host "  > $Text" -ForegroundColor DarkGray }
}

function Assert-Found([string]$Tool) {
    # without this a missing program leaves the exit code at 0, which reads as success
    if (-not (Get-Command $Tool -ErrorAction SilentlyContinue)) { throw "$Tool is not on PATH" }
}

# Runs a program showing its output, and stops on a non-zero exit code. A dry run only prints it.
function Invoke-Tool([string]$Tool, [string[]]$Arguments = @(), [string]$WorkingDirectory = '') {
    Write-CommandLine (Format-CommandLine $Tool $Arguments) $WorkingDirectory
    if ($DryRun) { return }
    Assert-Found $Tool
    if ($WorkingDirectory) { Push-Location -LiteralPath $WorkingDirectory }
    # "Stop" would end the script at the first line a program writes to stderr (progress, warnings)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $global:LASTEXITCODE = 0
        & $Tool @Arguments | Out-Host
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
        if ($WorkingDirectory) { Pop-Location }
    }
    if ($code) { throw "$Tool failed (exit $code)" }
}

# Runs a program and returns @{ Code; Text (stdout); Errors (stderr) }, printing none of it. $null in a dry run.
function Get-ToolResult([string]$Tool, [string[]]$Arguments = @(), [string]$WorkingDirectory = '') {
    Write-CommandLine (Format-CommandLine $Tool $Arguments) $WorkingDirectory
    if ($DryRun) { return $null }
    Assert-Found $Tool
    if ($WorkingDirectory) { Push-Location -LiteralPath $WorkingDirectory }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $global:LASTEXITCODE = 0
        $all = @(& $Tool @Arguments 2>&1)
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
        if ($WorkingDirectory) { Pop-Location }
    }
    $isError = [System.Management.Automation.ErrorRecord]
    return @{
        Code = $code
        Text = @($all | Where-Object { $_ -isnot $isError }) -join "`n"
        Errors = @($all | Where-Object { $_ -is $isError } | ForEach-Object { "$_" }) -join "`n"
    }
}

# The standard output of a program that must succeed. $null in a dry run.
function Get-ToolOutput([string]$Tool, [string[]]$Arguments = @()) {
    $result = Get-ToolResult $Tool $Arguments
    if ($null -eq $result) { return $null }
    if ($result.Code) { throw "$Tool failed (exit $($result.Code)): $($result.Errors)" }
    return $result.Text
}

# git in the tree being released, for questions only: it runs in a dry run too. @{ Code; Text }
function Get-Git([string[]]$Arguments) {
    if ($DryRun) { Write-Host "  [read] $(Format-CommandLine 'git' (@('-C', $Source) + $Arguments))" }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        # no optional locks: "status" would rewrite the index, and a question should change nothing
        $out = @(& git --no-optional-locks -C $Source @Arguments 2>$null)
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    return @{ Code = $code; Text = ($out -join "`n").Trim() }
}

# ------------------------------------------------------------------------------------------------ checks and notes
# Something this PC can tell. A dry run reports it and goes on, so that it shows every command.
function Assert-Precondition([bool]$Met, [string]$Message) {
    if ($Met) { return }
    if (-not $DryRun) { throw $Message }
    $script:FailedPreconditions++
    Write-Host "  PRECONDITION NOT MET: $Message" -ForegroundColor Yellow
}

function Assert-Tool([string[]]$Names) {
    foreach ($name in $Names) {
        Assert-Precondition ([bool](Get-Command $name -ErrorAction SilentlyContinue)) "$name is not on PATH"
    }
}

function Write-Caution([string]$Text) { Write-Host "  WARNING: $Text" -ForegroundColor Yellow }

# A block to paste into PowerShell: every line is one command or a "#" note, no inline notes and no ";" chains.
function Add-Rollback([string[]]$Lines) {
    $script:Rollbacks.Add($Lines -join "`n")
    foreach ($line in $Lines) { Write-Host "  $line" }
}

# ------------------------------------------------------------------------------------------------ the tree
function Resolve-Source([string]$Path) {
    if (-not $Path) { return Split-Path $PSScriptRoot }
    if (-not (Test-Path -LiteralPath (Join-Path $Path 'pom.xml'))) { throw "-Source ${Path}: no pom.xml there" }
    return (Resolve-Path -LiteralPath $Path).ProviderPath
}

function Get-SourceVersions {
    $pom = [xml](Get-Content -LiteralPath (Join-Path $Source 'pom.xml') -Raw -Encoding UTF8)
    $iss = Get-Content -LiteralPath (Join-Path $Source 'installer\PromptBackup.iss') -Raw -Encoding UTF8
    return @{
        Pom = [string]$pom.project.version
        Setup = [regex]::Match($iss, '(?m)^\s*#define\s+AppVersion\s+"([^"]+)"').Groups[1].Value
    }
}

# the image version the website offers
function Get-DockerVersion {
    $build = Get-Content -LiteralPath (Join-Path $Source 'website\build.mjs') -Raw -Encoding UTF8
    return [regex]::Match($build, "(?m)^const DOCKER_VERSION = '([^']+)';").Groups[1].Value
}

function Get-Release {
    return @{
        Version = (Get-SourceVersions).Pom
        Commit = (Get-Git @('rev-parse', 'HEAD')).Text
        Branch = (Get-Git @('rev-parse', '--abbrev-ref', 'HEAD')).Text
    }
}

# Only committed work ships, under one version, and the commit does not move under the script's feet.
function Assert-ReleaseTree($Release) {
    # .claude and tmp hold agents' worktrees and scratch files, which no build reads
    $status = Get-Git @('status', '--porcelain', '--', '.', ':(exclude).claude', ':(exclude)tmp')
    Assert-Precondition ($status.Code -eq 0 -and -not $status.Text) `
        "uncommitted or untracked files in ${Source}: commit or remove them`n$($status.Text)"
    Assert-Precondition ((Get-Git @('rev-parse', 'HEAD')).Text -eq $Release.Commit) 'HEAD moved while the script ran'
    $versions = Get-SourceVersions
    Assert-Precondition ($versions.Pom -eq $versions.Setup) `
        "versions disagree: pom.xml has $($versions.Pom), installer\PromptBackup.iss has $($versions.Setup)"
    Assert-Precondition ($versions.Pom -match '^\d+\.\d+\.\d+$') "not a release version: $($versions.Pom)"
}

# Whether the given files are the same in $Commit as in HEAD.
function Test-SameInputs([string]$Commit, [string[]]$Paths) {
    return (Get-Git (@('diff', '--quiet', $Commit, 'HEAD', '--') + $Paths)).Code -eq 0
}

function Get-SetupPath([string]$Version) {
    return Join-Path $Source "installer\dist\PromptBackup-Setup-$Version.exe"
}

# the setup website\build.mjs would offer: the newest in installer\dist
function Get-NewestSetupName {
    $newest = Get-ChildItem -LiteralPath (Join-Path $Source 'installer\dist') -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '^PromptBackup-Setup-.+\.exe$' } | Sort-Object LastWriteTime | Select-Object -Last 1
    if ($newest) { return $newest.Name }
    return ''
}

# What release-build.ps1 built a setup from: the commit and the file's SHA-256, kept next to it (installer\dist).
function Write-SetupRecord([string]$Setup, [string]$Commit) {
    [IO.File]::WriteAllText("$Setup.record", "$Commit $((Get-FileHash -LiteralPath $Setup -Algorithm SHA256).Hash)`n")
}

# @{ Commit; Sha256 }, or $null when there is no record
function Read-SetupRecord([string]$Setup) {
    if (-not (Test-Path -LiteralPath "$Setup.record")) { return $null }
    $parts = @("$(Get-Content -LiteralPath "$Setup.record" -Raw)".Trim() -split '\s+')
    if ($parts.Count -ne 2) { return $null }
    return @{ Commit = $parts[0]; Sha256 = $parts[1] }
}

function Get-FileDigests([string]$Path) {
    $stream = [IO.File]::OpenRead($Path)
    try {
        $md5 = [Security.Cryptography.MD5]::Create().ComputeHash($stream)
    } finally {
        $stream.Dispose()
    }
    return @{
        Size = (Get-Item -LiteralPath $Path).Length
        Sha256 = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
        Md5 = -join ($md5 | ForEach-Object { $_.ToString('x2') })
        Md5Base64 = [Convert]::ToBase64String($md5) # as Cloud Storage shows it
    }
}

# ------------------------------------------------------------------------------------------------ answers of the tools
# From "gcloud run services describe --format=json". The settings stay in memory: they hold the invited addresses.
function ConvertFrom-CloudService([string]$Json) {
    # a parse error would quote the text, addresses included
    try { $service = $Json | ConvertFrom-Json } catch { throw 'could not read the running service (unexpected answer)' }
    $settings = @{}
    $invited = $null
    $containers = $service.spec.template.spec.containers # absent when only the traffic was asked for
    if ($containers) {
        foreach ($v in $containers[0].env) {
            $settings[$v.name] = "$($v.value)|$($v.valueFrom | ConvertTo-Json -Compress -Depth 6)"
            if ($v.name -eq 'PROMPTSTORE_INVITED') { $invited = $v.value }
        }
    }
    $serving = @($service.status.traffic | Where-Object { $_.percent -gt 0 } | Sort-Object percent -Descending)
    return @{
        Invited = $invited
        Settings = $settings
        Revision = if ($serving.Count) { [string]$serving[0].revisionName } else { '' }
        Percent = if ($serving.Count) { [int]$serving[0].percent } else { 0 }
    }
}

# the names only of the settings that differ
function Get-DifferingSettings([hashtable]$Before, [hashtable]$After) {
    return @(@($Before.Keys) + @($After.Keys) | Sort-Object -Unique | Where-Object { $Before[$_] -cne $After[$_] })
}

# The tags of the image a revision runs: in its reference, or those of its digest in the artifact list.
function Get-ImageTags([string]$Image, [string]$ListJson) {
    if ($Image -match '@(sha256:[0-9a-f]+)\s*$') {
        $digest = $Matches[1]
        $entries = $ListJson | ConvertFrom-Json
        foreach ($entry in $entries) {
            if ($entry.version -eq $digest) {
                return @((@($entry.tags) -join ',') -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
            }
        }
        return @()
    }
    if ($Image -match ':([^:/@\s]+)\s*$') { return @($Matches[1]) }
    return @()
}

# from "gcloud storage objects list --format=json(name,size,md5_hash)"
function Find-BucketObject([string]$Json, [string]$Name) {
    $objects = $Json | ConvertFrom-Json
    foreach ($object in $objects) {
        if ($object.name -eq $Name) { return @{ Size = [long]$object.size; Md5Base64 = [string]$object.md5_hash } }
    }
    return $null
}

# from "docker buildx imagetools inspect --format {{json .Manifest}}"
function ConvertFrom-HubManifest([string]$Json) {
    $manifest = $Json | ConvertFrom-Json
    return @{
        Digest = [string]$manifest.digest
        # unknown/unknown are the build's attestations, not images
        Platforms = @($manifest.manifests | ForEach-Object { "$($_.platform.os)/$($_.platform.architecture)" } |
            Where-Object { $_ -ne 'unknown/unknown' })
    }
}

# the version label, from "docker buildx imagetools inspect --format {{json .Image}}"
function Get-HubImageVersion([string]$Json) {
    $image = $Json | ConvertFrom-Json
    if ($image.'linux/amd64') { $image = $image.'linux/amd64' }
    return [string]$image.config.Labels.'org.opencontainers.image.version'
}
