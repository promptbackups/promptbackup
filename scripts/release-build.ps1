<#
.SYNOPSIS
    Builds what a PromptBackup release ships. Publishes nothing: that is release-deploy.ps1.

.DESCRIPTION
    Stops at the first failure. Needs a clean tree in which pom.xml and installer\PromptBackup.iss name the same
    version. Then:
    1. All test suites (Docker must be running): scripts\check-all.ps1 (Java, page, extension, installer scripts,
       service host; no smoke tests, which would write to a running app), the cloud's billing settings and these
       release scripts. The website's API tests run in part 4, which has the setup they need.
    2. The Windows setup (installer\build.ps1, unsigned), with its SHA-256, size and MD5.
    3. The Docker image connctedkart/promptbackup:<version> and :latest for amd64 and arm64, kept on this PC.
    4. The website: its API tests on the Firebase emulators, then the real build.

.PARAMETER Source
    The tree to build. Default: the repository this script is in.

.PARAMETER SkipSetup
    Keep the setup already in installer\dist (an upload must be the file that was tested).

.PARAMETER DryRun
    Print every command; run nothing that changes anything.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\release-build.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\release-build.ps1 -Source .claude\worktrees\release-1.29.0 -SkipSetup
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$Source = '',
    [switch]$SkipTests,
    [switch]$SkipSetup,
    [switch]$SkipDocker,
    [switch]$SkipWebsite,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'release-common.ps1')

# another script, as its own process: its "exit" then ends only itself
function Invoke-Script([string]$Path, [string[]]$Arguments = @()) {
    Invoke-Tool 'powershell.exe' (@('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $Source $Path)) + $Arguments)
}

function Write-SetupDigests([string]$File) {
    $digests = Get-FileDigests $File
    Write-Host "  Setup:   $File"
    Write-Host "  Size:    $($digests.Size) bytes"
    Write-Host "  SHA-256: $($digests.Sha256)"
    Write-Host "  MD5:     $($digests.Md5) (Cloud Storage shows $($digests.Md5Base64))"
}

try {
    $Source = Resolve-Source $Source
    if ($DryRun) { Write-Host 'DRY RUN: nothing is built or changed.' }
    $release = Get-Release
    $version = $release.Version
    $setup = Get-SetupPath $version
    Write-Host "PromptBackup $version, commit $($release.Commit) ($($release.Branch)), from $Source"
    Assert-ReleaseTree $release

    if (-not $SkipTests) { Assert-Tool 'mvn', 'java', 'node', 'docker' }
    if (-not $SkipSetup) { Assert-Tool 'mvn' }
    if (-not $SkipDocker) { Assert-Tool 'docker', 'mvn' }
    if (-not $SkipWebsite) {
        Assert-Tool 'node', 'npm.cmd'
        if (-not $SkipTests) { Assert-Tool 'firebase', 'java' }
    }
    if ($SkipSetup -and -not $SkipWebsite) {
        Assert-Precondition (Test-Path -LiteralPath $setup) "-SkipSetup, but there is no $setup for the website"
        Assert-Precondition ((Get-NewestSetupName) -eq (Split-Path $setup -Leaf)) `
            "the website takes the newest setup in installer\dist, which is not $version"
    }
    # asked now, not after the long parts: the image store that keeps a two-platform image, and a running Docker
    if (-not $SkipTests -or -not $SkipDocker) {
        $store = Get-ToolOutput 'docker' @('info', '--format', '{{.DriverStatus}}')
        if (-not $DryRun -and -not $SkipDocker -and $store -notmatch 'io\.containerd\.snapshotter') {
            throw 'turn on "Use containerd for pulling and storing images" (Docker Desktop, Settings > General)'
        }
    }

    if (-not $SkipTests) {
        Write-Host '== Tests'
        # port 9: nothing answers there, so check-all skips the smoke tests instead of writing to a running app
        Invoke-Script 'scripts\check-all.ps1' @('-Url', 'http://127.0.0.1:9')
        Invoke-Script 'cloud\test\billing-settings.tests.ps1'
        if (Test-Path -LiteralPath (Join-Path $Source 'scripts\test\release-scripts.tests.ps1')) {
            Invoke-Script 'scripts\test\release-scripts.tests.ps1'
        }
    }

    Write-Host '== Windows setup'
    if ($SkipSetup) {
        Write-Host '  not built (-SkipSetup)'
    } else {
        Invoke-Script 'installer\build.ps1'
        if (-not $DryRun) {
            Assert-ReleaseTree $release # the build takes minutes: the record must name what was built
            Write-SetupRecord $setup $release.Commit # release-deploy.ps1 refuses another file or other code
        }
    }
    if (Test-Path -LiteralPath $setup) { Write-SetupDigests $setup }

    Write-Host '== Docker image (not pushed)'
    if ($SkipDocker) {
        Write-Host '  not built (-SkipDocker)'
    } else {
        # installer\build.ps1 just made the release war; any other war in target\ may come from a development build
        if ($SkipSetup) { Invoke-Tool 'mvn' @('-q', '-Prelease', 'clean', 'package', '-DskipTests') $Source }
        Invoke-Tool 'docker' @('build', '--pull', '--platform', ($DockerPlatforms -join ','), '-f', 'docker/Dockerfile',
            '--build-arg', "VERSION=$version", '--label', "org.opencontainers.image.revision=$($release.Commit)",
            '-t', "${DockerImage}:$version", '-t', "${DockerImage}:latest", '.') $Source
        if (-not $DryRun) {
            try {
                Assert-ReleaseTree $release
            } catch {
                # the label names a commit that this image may not hold: it must not stay under the release's tags
                Invoke-Tool 'docker' @('image', 'rm', "${DockerImage}:$version", "${DockerImage}:latest")
                throw
            }
        }
    }

    Write-Host '== Website'
    if ($SkipWebsite) {
        Write-Host '  not built (-SkipWebsite)'
    } else {
        $website = Join-Path $Source 'website'
        Invoke-Tool 'npm.cmd' @('ci') $website
        Invoke-Tool 'npm.cmd' @('ci', '--prefix', 'functions') $website
        if (-not $SkipTests) {
            Invoke-Tool 'node' @('build.mjs', '--emulators') $website
            Invoke-Tool 'npm.cmd' @('test') $website
        }
        # last, so that website\dist is never left as the emulator build
        Invoke-Tool 'node' @('build.mjs') $website
    }
} catch {
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}

if ($DryRun) {
    Write-Host "DRY RUN finished: nothing was changed. Preconditions not met: $script:FailedPreconditions"
    if ($script:FailedPreconditions) { exit 1 }
    exit 0
}
Write-Host "Built $version. Nothing was published: see scripts\release-deploy.ps1 (try -DryRun first)." -ForegroundColor Green
exit 0
