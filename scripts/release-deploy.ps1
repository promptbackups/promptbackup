<#
.SYNOPSIS
    Publishes a built PromptBackup release, one step or several. Run it only with the owner's go-ahead.

.DESCRIPTION
    -Step takes one or several of these, always run in this order:
      Cloud      cloud\deploy.ps1, keeping the service's invited list (never printed). Migrations run at start-up.
      Docker     push connctedkart/promptbackup:<version> and :latest (built by release-build.ps1).
      Installer  upload the setup to the releases bucket, never over an existing file.
      Website    npm run deploy in website. Needs the upload, the new cloud and the image DOCKER_VERSION names.
      Main       fast-forward origin/main to the release commit.
    Each step checks what it needs, prints how to roll it back, and checks the result. The first failure stops the
    script. It asks no questions and commits nothing. More: docs\delivery.md.

.PARAMETER Source
    The tree to release, e.g. a release worktree. Default: the repository this script is in.

.PARAMETER DryRun
    Print every command; run nothing that changes anything. It asks nothing outside this PC either.

.PARAMETER AllowUnknownLive
    Cloud only: deploy although it can't be told what the cloud runs now. Find that out first.

.PARAMETER TestedSetupSha256
    Accept the setup with this SHA-256, the one that was tested, when release-build.ps1's record of it is missing or
    says otherwise.

.PARAMETER TestedImageDigest
    Accept the local image with this digest (sha256:...), the one that was tested, when its commit label is missing or
    says otherwise.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\release-deploy.ps1 -Step Cloud -DryRun

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\release-deploy.ps1 -Source .claude\worktrees\release-1.29.0 -Step Installer,Website
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [string[]]$Step = @(),
    [string]$Source = '',
    [switch]$DryRun,
    [switch]$AllowUnknownLive,
    [string]$TestedSetupSha256 = '',
    [string]$TestedImageDigest = ''
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'release-common.ps1')

$CloudService = 'promptbackup-cloud'
$CloudFlags = '--region=asia-south1', '--project=promptbackups'
$CloudUrl = 'https://app.promptbackups.com'
$CloudImages = 'asia-south1-docker.pkg.dev/promptbackups/promptbackup/cloud'
$Bucket = 'gs://promptbackups.firebasestorage.app'
$SiteUrl = 'https://promptbackups.com'

# ------------------------------------------------------------------------------------------------ checking answers
# GET without signing in: @{ Status; Body }. curl.exe, as "curl" is an alias in Windows PowerShell.
function Get-HttpAnswer([string]$Url) {
    $result = Get-ToolResult 'curl.exe' @('-s', '--max-time', '120', '-w', '\n%{http_code}', $Url)
    if ($null -eq $result) { return $null }
    $lines = @($result.Text -split "`n")
    $body = ''
    if ($lines.Count -gt 1) { $body = $lines[0..($lines.Count - 2)] -join "`n" }
    return @{ Status = $lines[-1].Trim(); Body = $body }
}

# the address answers with this status and holds these texts, tried a few times
function Assert-Answer([string]$Url, [string]$Status, [string[]]$Contains = @(), [int]$Tries = 6, [string]$Hint = '') {
    for ($try = 1; $try -le $Tries; $try++) {
        $answer = Get-HttpAnswer $Url
        if ($DryRun) { return }
        $missing = @($Contains | Where-Object { -not $answer.Body.Contains($_) })
        if ($answer.Status -eq $Status -and -not $missing.Count) {
            Write-Host "  ok: $Url answers $Status"
            return
        }
        if ($try -lt $Tries) { Start-Sleep -Seconds 10 }
    }
    $what = "$Url answers $($answer.Status), expected $Status"
    if ($missing.Count) { $what += "; not on the page: $($missing -join ', ')" }
    if ($Hint) { $what += ". $Hint" }
    throw $what
}

# ------------------------------------------------------------------------------------------------ Cloud
function Get-CloudService([switch]$TrafficOnly) {
    # the whole service holds the settings, the invited addresses among them: asked for only where they are needed
    $format = if ($TrafficOnly) { '--format=json(status.traffic)' } else { '--format=json' }
    $json = Get-ToolOutput 'gcloud' (@('run', 'services', 'describe', $CloudService) + $CloudFlags + $format)
    if ($null -eq $json) { return $null }
    return ConvertFrom-CloudService $json
}

# The commit a revision was built from: cloud\deploy.ps1 tags the image with it. '' when it can't be told.
function Get-CloudCommit([string]$Revision) {
    # value() of the image only: the whole revision would hold the settings
    $image = Get-ToolOutput 'gcloud' (@('run', 'revisions', 'describe', $Revision) + $CloudFlags +
        '--format=value(spec.containers[0].image)')
    $list = Get-ToolOutput 'gcloud' @('artifacts', 'docker', 'images', 'list', $CloudImages, '--include-tags',
        '--project=promptbackups', '--format=json(version,tags)')
    if ($DryRun) { return '' }
    foreach ($tag in @(Get-ImageTags $image $list)) {
        $commit = Get-Git @('rev-parse', '--verify', '--quiet', "$tag^{commit}")
        if ($commit.Code -eq 0) { return $commit.Text }
    }
    return ''
}


# What the cloud runs: @{ Commit; Unknown }. Unknown says why that can't be told, '' when it can.
function Get-LiveCloud($Service) {
    $revision = 'SERVING_REVISION'
    if (-not $DryRun) {
        $revision = $Service.Revision
        if (-not $revision) { return @{ Commit = ''; Unknown = 'no revision serves traffic' } }
    }
    $commit = Get-CloudCommit $revision
    $why = ''
    if (-not $DryRun) {
        if ($Service.Percent -ne 100) { $why = "$revision serves $($Service.Percent)% of the traffic, not all of it" }
        elseif (-not $commit) { $why = "which commit $revision runs can't be told" }
    }
    return @{ Commit = $commit; Unknown = $why }
}

function Publish-Cloud($Release) {
    $deploy = Join-Path $Source 'cloud\deploy.ps1'
    Assert-Precondition (Test-Path -LiteralPath $deploy) "no $deploy"
    Assert-Tool 'gcloud', 'mvn', 'docker', 'curl.exe'
    [void](Get-ToolOutput 'docker' @('info', '--format', '{{.ServerVersion}}')) # the deploy's build runs the tests

    $before = Get-CloudService
    if (-not $DryRun) {
        if (-not $before.Invited) { throw 'the running service has no invited list: nothing deployed' }
        if (-not $before.Revision) { throw 'no revision serves traffic: nothing deployed' }
    }
    $live = Get-LiveCloud $before
    $account = Get-HttpAnswer "$CloudUrl/api/cloud-account"
    $alreadyLive = $false
    if (-not $DryRun) {
        # the same code, not the same commit: a later commit to the website must not deploy the cloud again
        $alreadyLive = -not $live.Unknown -and (Test-SameInputs $live.Commit $CloudDeployInputs)
        if (-not $alreadyLive) {
            if ($live.Unknown) {
                if (-not $AllowUnknownLive) {
                    throw "$($live.Unknown): nothing deployed. Find out what is live (docs\delivery.md); if this release holds it, run again with -AllowUnknownLive"
                }
                Write-Caution "$($live.Unknown); deploying all the same (-AllowUnknownLive)"
            }
            if ($live.Commit -and (Get-Git @('merge-base', '--is-ancestor', $live.Commit, 'HEAD')).Code) {
                throw "the live cloud runs commit $($live.Commit), which this release does not hold: nothing deployed"
            }
        }
    }

    $back = 'PREVIOUS_REVISION'
    $lines = @('# Rollback (Cloud): traffic back to the revision before. Database changes stay; there are no new backups.')
    # once this release serves, the revision to go back to is no longer the serving one
    if ($DryRun -or $alreadyLive) { $lines += '# PREVIOUS_REVISION: the revision before this release, see the release record' }
    else { $back = $before.Revision }
    if ($account -and $account.Status -eq '404') {
        $lines += '# That revision has no /api/cloud-account: if the new website is live, roll the website back first.'
    }
    $lines += "gcloud run services update-traffic $CloudService --to-revisions=$back=100 $($CloudFlags -join ' ')"
    Add-Rollback $lines

    if ($alreadyLive) {
        Write-Host "  $($before.Revision) already runs this release's cloud code: not deployed again, only checked."
    } else {
        Invoke-Tool 'mvn' @('-q', 'clean') $Source # cloud\deploy.ps1 packages what is in target\
        Write-CommandLine "& $deploy -Invited <the service's invited list, kept and never printed>"
        if (-not $DryRun) {
            Push-Location # deploy.ps1 changes the location
            try { & $deploy -Invited $before.Invited | Out-Host } finally { Pop-Location }
        }
    }

    $after = Get-CloudService
    $serving = Get-LiveCloud $after
    if (-not $DryRun) {
        $differ = @(Get-DifferingSettings $before.Settings $after.Settings)
        $names = if ($differ.Count) { $differ -join ', ' } else { 'none' }
        Write-Host "  settings that differ from before (names only): $names"
        if ($after.Invited -cne $before.Invited) { throw 'the invited list changed: put it back with cloud\deploy.ps1' }
        if ($serving.Unknown -or -not (Test-SameInputs $serving.Commit $CloudDeployInputs)) {
            throw ("$($after.Revision) serves $($after.Percent)% of the traffic and is not this release. After a " +
                "rollback traffic stays pinned: gcloud run services update-traffic $CloudService --to-latest " +
                ($CloudFlags -join ' '))
        }
        Write-Host "  ok: $($after.Revision) serves all traffic"
    }
    Assert-Answer "$CloudUrl/actuator/health" '200' @('"status":"UP"')
    Assert-Answer 'https://promptbackup-app.web.app/actuator/health' '200' @('"status":"UP"')
    Assert-Answer "$CloudUrl/api/cloud-account" '401'
    Write-Host '  After the next full hour check that the hourly job answered 204 (docs\monitoring.md, Hourly job).'
}

# ------------------------------------------------------------------------------------------------ Docker
# @{ Digest; Platforms } of a tag on Docker Hub; $null when there is none (and in a dry run)
function Get-HubImage([string]$Reference) {
    $result = Get-ToolResult 'docker' @('buildx', 'imagetools', 'inspect', $Reference, '--format', '{{json .Manifest}}')
    if ($null -eq $result) { return $null }
    if ($result.Code) {
        # only "<this tag>: not found": a looser match would take a broken credential helper for a free tag
        if ($result.Errors -match ([regex]::Escape($Reference) + ': not found')) { return $null }
        throw "could not ask Docker Hub about ${Reference}: $($result.Errors)"
    }
    return ConvertFrom-HubManifest $result.Text
}

function Assert-LocalImage([string]$Tag, [string]$Version) {
    foreach ($platform in $DockerPlatforms) {
        $result = Get-ToolResult 'docker' @('image', 'inspect', '--platform', $platform, '--format', '{{json .Config.Labels}}', $Tag)
        if ($DryRun) { continue }
        if ($result.Code) { throw "no local $platform image ${Tag}: build it with release-build.ps1" }
        $labels = $result.Text | ConvertFrom-Json
        if ($labels.'org.opencontainers.image.version' -ne $Version) { throw "$Tag ($platform) is not version $Version" }
        if ($TestedImageDigest) { continue } # the caller compared the digest
        $built = $labels.'org.opencontainers.image.revision'
        if (-not $built) {
            throw "$Tag ($platform) does not say which commit it was built from. If it is the tested image, pass -TestedImageDigest with its digest"
        }
        if (-not (Test-SameInputs $built $ImageInputs)) {
            throw "$Tag was built from commit $built, whose app differs from this release: build it again"
        }
    }
}

function Publish-DockerImage($Release) {
    $version = $Release.Version
    $tag = "${DockerImage}:$version"
    $latest = "${DockerImage}:latest"
    Assert-Tool 'docker'
    $local = Get-ToolResult 'docker' @('image', 'inspect', '--format', '{{.Id}}', $tag)
    $localLatest = Get-ToolResult 'docker' @('image', 'inspect', '--format', '{{.Id}}', $latest)
    $id = '<the local digest>'
    if (-not $DryRun) {
        if ($local.Code) { throw "no local image ${tag}: build it with release-build.ps1" }
        $id = $local.Text.Trim()
        if ($localLatest.Text.Trim() -ne $id) { throw "$latest is not the same image as ${tag}: build them together" }
        if ($TestedImageDigest -and $id -ne $TestedImageDigest) {
            throw "$tag is not the tested image: its digest is $id, -TestedImageDigest gives $TestedImageDigest"
        }
    }
    Assert-LocalImage $tag $version
    Write-Host '  This script does not start the image: try it, and an update from the previous version, before pushing.'

    $hubTag = Get-HubImage $tag
    $hubLatest = Get-HubImage $latest
    if ($hubTag -and $hubTag.Digest -ne $id) {
        throw "$tag on Docker Hub is another image ($($hubTag.Digest)): a pushed version never changes; raise the version"
    }
    # whether latest may move, asked before anything is pushed
    $moveLatest = $DryRun -or -not $hubLatest -or $hubLatest.Digest -ne $id
    if ($DryRun -or ($hubLatest -and $hubLatest.Digest -ne $id)) {
        $current = Get-ToolResult 'docker' @('buildx', 'imagetools', 'inspect', $latest, '--format', '{{json .Image}}')
        if (-not $DryRun) {
            if ($current.Code) { throw "could not ask Docker Hub what latest holds, nothing pushed: $($current.Errors)" }
            $held = Get-HubImageVersion $current.Text
            if (-not $held) { throw "can't tell which version latest holds on Docker Hub: nothing pushed" }
            if ([version]$held -gt [version]$version) {
                Write-Caution "latest on Docker Hub holds the newer $held and stays"
                $moveLatest = $false
            }
        }
    }
    $rollback = '# Rollback (Docker): point latest back. The version tag stays; delete it on hub.docker.com if nobody should pull it.'
    if ($DryRun) {
        Add-Rollback $rollback, '# PREVIOUS_DIGEST: the digest latest had before the push',
            "docker buildx imagetools create -t $latest ${DockerImage}@PREVIOUS_DIGEST"
    } elseif ($hubLatest -and $hubLatest.Digest -ne $id -and $moveLatest) {
        Add-Rollback $rollback, "docker buildx imagetools create -t $latest ${DockerImage}@$($hubLatest.Digest)"
    }

    if ($hubTag) { Write-Host "  $tag is already on Docker Hub" } else { Invoke-Tool 'docker' @('push', $tag) }
    if ($moveLatest) { Invoke-Tool 'docker' @('push', $latest) }
    $newer = $hubLatest -and $hubLatest.Digest -ne $id -and -not $moveLatest

    $references = @($tag)
    if (-not $newer) { $references += $latest }
    foreach ($reference in $references) {
        $pushed = Get-HubImage $reference
        if ($DryRun) { continue }
        if (-not $pushed) { throw "$reference is not on Docker Hub after the push" }
        if ($pushed.Digest -ne $id) { throw "$reference on Docker Hub has digest $($pushed.Digest), not $id" }
        $missing = @($DockerPlatforms | Where-Object { $pushed.Platforms -notcontains $_ })
        if ($missing.Count) { throw "$reference on Docker Hub lacks $($missing -join ', ')" }
        Write-Host "  ok: $reference is $($pushed.Digest) for $($pushed.Platforms -join ', ')"
    }

    $offered = Get-DockerVersion
    if ($offered -ne $version) {
        Write-Caution ("website\build.mjs still offers image $offered. Once $version is pushed, set DOCKER_VERSION = " +
            "'$version' there, commit and push it, wait for GitHub's Checks, and only then run -Step Website. This " +
            "script commits nothing.")
    }
}

# ------------------------------------------------------------------------------------------------ Installer
# the setup built in the source, checked as far as this PC can
function Get-BuiltSetup($Release) {
    $file = Get-SetupPath $Release.Version
    $setup = @{ File = $file; Name = Split-Path $file -Leaf; Size = 0; Sha256 = '<sha-256>'; Md5Base64 = '<md5>' }
    Assert-Precondition (Test-Path -LiteralPath $file) "no ${file}: build it with release-build.ps1"
    if (-not (Test-Path -LiteralPath $file)) { return $setup }
    $digests = Get-FileDigests $file
    foreach ($key in 'Size', 'Sha256', 'Md5Base64') { $setup[$key] = $digests[$key] }
    $name = $setup.Name
    Write-Host "  ${name}: $($setup.Size) bytes, SHA-256 $($setup.Sha256), MD5 $($setup.Md5Base64)"
    if ($TestedSetupSha256) {
        Assert-Precondition ($setup.Sha256 -eq $TestedSetupSha256) `
            "$name is not the tested file: its SHA-256 is $($setup.Sha256), -TestedSetupSha256 gives $TestedSetupSha256"
        return $setup
    }
    $record = Read-SetupRecord $file
    Assert-Precondition ($null -ne $record) `
        "no record of what $name was built from. If it is the tested file, pass -TestedSetupSha256 with the SHA-256 that was tested"
    if ($record) {
        Assert-Precondition ($record.Sha256 -eq $setup.Sha256) "$name is not the file release-build.ps1 recorded"
        Assert-Precondition (Test-SameInputs $record.Commit $SetupInputs) `
            "$name was built from commit $($record.Commit), which differs from this release: build it again"
    }
    return $setup
}

function Get-BucketObject([string]$Name) {
    $json = Get-ToolOutput 'gcloud' @('storage', 'objects', 'list', "$Bucket/releases/**", '--project=promptbackups',
        '--format=json(name,size,md5_hash)')
    if ($null -eq $json) { return $null }
    return Find-BucketObject $json $Name
}

function Test-SameFile($Object, $Setup) {
    return $Object.Size -eq $Setup.Size -and $Object.Md5Base64 -ceq $Setup.Md5Base64
}

function Publish-Setup($Release) {
    $setup = Get-BuiltSetup $Release
    Assert-Tool 'gcloud'
    $name = "releases/$($setup.Name)"
    $there = Get-BucketObject $name
    if ($there) {
        if (-not (Test-SameFile $there $setup)) {
            throw "$name in the bucket is another file (size $($there.Size), MD5 $($there.Md5Base64)): a released file never changes; raise the version"
        }
        Write-Host "  $name is already in the bucket, the same file"
        return
    }
    Add-Rollback '# Rollback (Installer): remove the upload, only while no website release offers this file',
        "gcloud storage rm $Bucket/$name"
    Invoke-Tool 'gcloud' @('storage', 'cp', '--no-clobber', $setup.File, "$Bucket/releases/")
    $there = Get-BucketObject $name
    if ($DryRun) { return }
    if (-not $there) { throw "$name is not in the bucket after the upload" }
    if (-not (Test-SameFile $there $setup)) { throw "$name in the bucket differs from the built file (size or MD5)" }
    Write-Host "  ok: the bucket has the same size and MD5"
}

# ------------------------------------------------------------------------------------------------ Website
function Add-WebsiteRollback($Release, $LivePage) {
    # Only what can be proved is filled in: the version the live page offers, when it is not this release's. The commit
    # the site was deployed from is written nowhere on it.
    $version = 'PREVIOUS_VERSION'
    if ($LivePage -and $LivePage.Body -match 'PromptBackup (\d+\.\d+\.\d+) for Windows' -and $Matches[1] -ne $Release.Version) {
        $version = $Matches[1]
    }
    # a new folder every time: the commands can then never deploy an older rollback's tree
    $folder = ".claude\worktrees\rollback-$(Get-Date -Format 'yyyyMMdd-HHmmss')"
    $lines = @('# Rollback (Website): deploy the release that was live before again.',
        '# PREVIOUS_COMMIT: its commit, see the release record')
    if ($version -eq 'PREVIOUS_VERSION') { $lines += '# PREVIOUS_VERSION: its version, see the release record' }
    Add-Rollback ($lines + @(
        "git worktree add $folder PREVIOUS_COMMIT",
        "New-Item -ItemType Directory -Force $folder\installer\dist",
        "gcloud storage cp $Bucket/releases/PromptBackup-Setup-$version.exe $folder\installer\dist\",
        '# the next line must show the SHA-256 the release record has',
        "Get-FileHash $folder\installer\dist\PromptBackup-Setup-$version.exe",
        "npm.cmd --prefix $folder\website ci",
        "npm.cmd --prefix $folder\website\functions ci",
        "npm.cmd --prefix $folder\website run deploy"
    ))
}

function Publish-Website($Release) {
    $version = $Release.Version
    $setup = Get-BuiltSetup $Release
    $newest = Get-NewestSetupName
    Assert-Precondition (-not $newest -or $newest -eq $setup.Name) `
        "the website takes the newest setup in installer\dist, which is ${newest}: move it away"
    $offered = Get-DockerVersion
    if ($offered -ne $version) {
        Write-Caution "the setup is $version but website\build.mjs offers Docker image $offered (raise DOCKER_VERSION after -Step Docker)"
    }
    Assert-Tool 'gcloud', 'docker', 'node', 'npm.cmd', 'firebase', 'curl.exe'

    $there = Get-BucketObject "releases/$($setup.Name)"
    if (-not $DryRun -and (-not $there -or -not (Test-SameFile $there $setup))) {
        throw "the bucket does not hold this $($setup.Name): the download would fail. Run -Step Installer first"
    }
    # the cloud before the website (the site asks it before it deletes an account): this release's cloud code must be
    # what serves everybody, which an answer from /api/cloud-account alone does not show
    $live = Get-LiveCloud (Get-CloudService -TrafficOnly)
    if (-not $DryRun) {
        if ($live.Unknown) { throw "$($live.Unknown): nothing published. Deploy the cloud first (-Step Cloud)" }
        if (-not (Test-SameInputs $live.Commit $CloudInputs)) {
            throw "the cloud runs commit $($live.Commit), whose app differs from this release: nothing published. Deploy the cloud first (-Step Cloud)"
        }
    }
    Assert-Answer "$CloudUrl/api/cloud-account" '401' -Tries 1 -Hint 'Deploy the cloud first (-Step Cloud)'
    $image = Get-HubImage "${DockerImage}:$offered"
    if (-not $DryRun -and -not $image) {
        throw "${DockerImage}:$offered is not on Docker Hub, and the site's Kubernetes file would name it. Run -Step Docker first"
    }
    Add-WebsiteRollback $Release (Get-HttpAnswer "$SiteUrl/")

    $website = Join-Path $Source 'website'
    Invoke-Tool 'npm.cmd' @('ci') $website
    Invoke-Tool 'npm.cmd' @('ci', '--prefix', 'functions') $website
    Invoke-Tool 'npm.cmd' @('run', 'deploy', '--', '--non-interactive') $website
    foreach ($page in '/', '/download') {
        Assert-Answer "$SiteUrl$page" '200' @("PromptBackup $version for Windows", $setup.Sha256)
    }
    Write-Host '  Now download once from https://promptbackups.com/download in a browser and compare its SHA-256.'
}

# ------------------------------------------------------------------------------------------------ Main
function Publish-Main($Release) {
    Assert-Tool 'git'
    Invoke-Tool 'git' @('-C', $Source, 'fetch', 'origin', 'main')
    $main = Get-Git @('rev-parse', '--verify', '--quiet', 'origin/main')
    Assert-Precondition ($main.Code -eq 0) 'there is no origin/main'
    if ($main.Text -eq $Release.Commit) {
        Write-Host '  origin/main is already at this commit'
    } else {
        Assert-Precondition ((Get-Git @('merge-base', '--is-ancestor', 'origin/main', 'HEAD')).Code -eq 0) `
            'origin/main has commits this release does not hold: nothing pushed'
        if (Get-Command gh -ErrorAction SilentlyContinue) {
            $checks = Get-ToolResult 'gh' @('run', 'list', '--workflow', 'checks.yml', '--commit', $Release.Commit,
                '--json', 'conclusion') $Source
            if (-not $DryRun -and ($checks.Code -or $checks.Text -notmatch '"success"')) {
                Write-Caution "no successful GitHub Checks run is known for $($Release.Commit)"
            }
        }
        Add-Rollback '# Rollback (Main): main keeps its history, so put the old files back in a new commit and push that.',
            "git -C `"$Source`" restore --source=$($main.Text) --staged --worktree .",
            "git -C `"$Source`" commit -m `"Undo $($Release.Version)`"",
            "git -C `"$Source`" push origin HEAD:main"
        Invoke-Tool 'git' @('-C', $Source, 'push', 'origin', 'HEAD:main')
    }
    $remote = Get-ToolOutput 'git' @('-C', $Source, 'ls-remote', 'origin', 'refs/heads/main')
    if ($DryRun) { return }
    if (-not "$remote".StartsWith($Release.Commit)) { throw 'origin/main is not at the release commit after the push' }
    Write-Host "  ok: origin/main is $($Release.Commit)"
}

# ------------------------------------------------------------------------------------------------ run
$order = 'Cloud', 'Docker', 'Installer', 'Website', 'Main'
# "powershell -File ... -Step Cloud,Docker" passes one text with a comma in it
$wanted = @($Step | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$unknown = @($wanted | Where-Object { $order -notcontains $_ })
if (-not $wanted.Count -or $unknown.Count) {
    if ($unknown.Count) { Write-Host "Unknown step: $($unknown -join ', ')" }
    Write-Host "Give -Step with one or several of: $($order -join ',') (add -DryRun to see the commands first)"
    exit 1
}
$steps = @($order | Where-Object { $wanted -contains $_ })

# For every tool this run starts, cloud\deploy.ps1's included: none stops to ask (it fails instead), and gcloud keeps
# no log file, where it would write the service's settings and with them the invited addresses.
$toolSettings = @{
    CLOUDSDK_CORE_DISABLE_PROMPTS = '1'
    CLOUDSDK_CORE_DISABLE_FILE_LOGGING = '1'
    GIT_TERMINAL_PROMPT = '0'
    GCM_INTERACTIVE = 'never'
}
$saved = @{}
foreach ($name in $toolSettings.Keys) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
    [Environment]::SetEnvironmentVariable($name, $toolSettings[$name])
}
$exitCode = 0
$current = 'preparing'
try {
    $Source = Resolve-Source $Source
    if ($DryRun) { Write-Host 'DRY RUN: nothing is changed, and nothing outside this PC is asked.' }
    $release = Get-Release
    Write-Host "PromptBackup $($release.Version), commit $($release.Commit) ($($release.Branch)), from $Source"
    Write-Host "Steps: $($steps -join ', ')"
    foreach ($name in $steps) {
        $current = $name
        Write-Host ''
        Write-Host "== $name" -ForegroundColor Cyan
        Assert-ReleaseTree $release
        switch ($name) {
            'Cloud' { Publish-Cloud $release }
            'Docker' { Publish-DockerImage $release }
            'Installer' { Publish-Setup $release }
            'Website' { Publish-Website $release }
            'Main' { Publish-Main $release }
        }
    }
} catch {
    $exitCode = 1
    Write-Host ''
    Write-Host "FAILED at ${current}: $($_.Exception.Message)" -ForegroundColor Red
    $rest = @($steps | Select-Object -Skip ([array]::IndexOf($steps, $current) + 1))
    if ($current -ne 'preparing' -and $rest.Count) { Write-Host "Not run: $($rest -join ', ')" }
} finally {
    foreach ($name in $toolSettings.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}

if ($script:Rollbacks.Count) {
    Write-Host ''
    Write-Host '# == Rollback commands, from the repository root: one line at a time, stop at the first that fails =='
    foreach ($rollback in $script:Rollbacks) {
        Write-Host ''
        Write-Host $rollback
    }
    Write-Host ''
    Write-Host '# == end of the rollback commands =='
}
if ($DryRun) {
    Write-Host "DRY RUN finished: nothing was changed. Preconditions not met: $script:FailedPreconditions"
    if ($script:FailedPreconditions) { $exitCode = 1 }
} elseif (-not $exitCode) {
    Write-Host "Done: $($steps -join ', ')" -ForegroundColor Green
}
exit $exitCode
