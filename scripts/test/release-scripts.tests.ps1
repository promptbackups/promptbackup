# The release scripts, without releasing anything: dry runs against a made-up tree, with stand-ins for the release
# tools that record every call, and the functions that read the tools' answers.
# Run: powershell -ExecutionPolicy Bypass -File scripts\test\release-scripts.tests.ps1
$ErrorActionPreference = 'Stop'
$scripts = Split-Path $PSScriptRoot
$failed = 0
$passed = 0
function Test-Case([string]$Name, [scriptblock]$Check) {
    try {
        & $Check
        "ok - $Name"
        $script:passed++
    } catch {
        "not ok - $Name : $($_.Exception.Message)"
        $script:failed++
    }
}
function Assert-True($Met, [string]$Message) { if (-not $Met) { throw $Message } }
function Assert-Holds([string]$Text, [string[]]$Fragments) {
    foreach ($fragment in $Fragments) { Assert-True $Text.Contains($fragment) "not in the output: $fragment`n$Text" }
}
function Assert-Lacks([string]$Text, [string[]]$Fragments) {
    foreach ($fragment in $Fragments) { Assert-True (-not $Text.Contains($fragment)) "in the output: $fragment`n$Text" }
}
function Assert-Throws([scriptblock]$Body, [string]$Like) {
    try { & $Body } catch { Assert-True ($_.Exception.Message -like $Like) "threw: $($_.Exception.Message)"; return }
    throw 'did not throw'
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) "pb-release-tests-$([guid]::NewGuid())"
$tree = Join-Path $tmp 'tree'
$tools = Join-Path $tmp 'tools'
$calls = Join-Path $tmp 'calls.log'

function Write-Fixture([string]$Path, [string]$Content) {
    $file = Join-Path $tree $Path
    New-Item -ItemType Directory -Force -Path (Split-Path $file) | Out-Null
    [IO.File]::WriteAllText($file, $Content)
}

function Invoke-Fixture([string[]]$Arguments) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & git -C $tree @Arguments 2>$null
        if ($LASTEXITCODE) { throw "git $($Arguments -join ' ') failed" }
    } finally {
        $ErrorActionPreference = $previous
    }
    return "$out".Trim()
}

# runs a release script as its own process, the stand-ins first on PATH: @{ Code; Text }
function Invoke-Release([string]$Name, [string[]]$Arguments) {
    $path = $env:PATH
    $previous = $ErrorActionPreference
    $env:PATH = "$tools;$env:PATH"
    $ErrorActionPreference = 'Continue'
    try {
        $out = & powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File (Join-Path $scripts $Name) `
            -Source $tree @Arguments 2>&1 | ForEach-Object { "$_" }
        return @{ Code = $LASTEXITCODE; Text = @($out) -join "`n" }
    } finally {
        $env:PATH = $path
        $ErrorActionPreference = $previous
    }
}

# every file of the tree with its content, and every git ref
function Get-TreeState {
    $files = Get-ChildItem -LiteralPath $tree -Recurse -File -Force |
        Where-Object { $_.FullName -notmatch '\\\.git\\' } |
        ForEach-Object { "$($_.FullName) $((Get-FileHash -LiteralPath $_.FullName).Hash)" }
    return (@($files) + (Invoke-Fixture @('for-each-ref')) + (Invoke-Fixture @('rev-parse', 'HEAD'))) -join "`n"
}

function Assert-NothingRan {
    if (Test-Path -LiteralPath $calls) { throw "a tool was run:`n$(Get-Content -LiteralPath $calls -Raw)" }
}

try {
    New-Item -ItemType Directory -Force -Path $tree, $tools | Out-Null
    foreach ($tool in 'gcloud', 'docker', 'mvn', 'java', 'node', 'npm', 'firebase', 'gh') {
        [IO.File]::WriteAllText((Join-Path $tools "$tool.cmd"), "@echo off`r`necho $tool %*>>`"$calls`"`r`n")
    }
    Write-Fixture '.gitignore' "installer/dist/`n"
    Write-Fixture 'pom.xml' '<project><artifactId>prompt-store</artifactId><version>9.9.9</version></project>'
    Write-Fixture 'installer\PromptBackup.iss' "  #define AppVersion `"9.9.9`"`n"
    Write-Fixture 'installer\dist\PromptBackup-Setup-9.9.9.exe' 'abc'
    Write-Fixture 'website\build.mjs' "const DOCKER_VERSION = '1.0.0';`n"
    foreach ($script in 'cloud\deploy.ps1', 'installer\build.ps1', 'scripts\check-all.ps1', 'cloud\test\billing-settings.tests.ps1') {
        Write-Fixture $script "Add-Content -LiteralPath '$calls' -Value '$script'`n"
    }
    Invoke-Fixture @('init', '-q') | Out-Null
    Invoke-Fixture @('config', 'core.autocrlf', 'false') | Out-Null
    Invoke-Fixture @('add', '-A') | Out-Null
    $written = Invoke-Fixture @('write-tree')
    $who = '-c', 'user.name=test', '-c', 'user.email=test@example.invalid'
    $main = Invoke-Fixture ($who + @('commit-tree', $written, '-m', 'released before'))
    $commit = Invoke-Fixture ($who + @('commit-tree', $written, '-p', $main, '-m', 'to release'))
    Invoke-Fixture @('update-ref', 'HEAD', $commit) | Out-Null
    Invoke-Fixture @('update-ref', 'refs/remotes/origin/main', $main) | Out-Null

    Test-Case 'the scripts parse and are ASCII' {
        foreach ($file in Get-ChildItem $scripts, $PSScriptRoot -Filter 'release-*.ps1') {
            $tokens = $null; $errors = $null
            [void][System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors)
            Assert-True (-not $errors.Count) "$($file.Name): $($errors -join '; ')"
            Assert-True (-not ([IO.File]::ReadAllBytes($file.FullName) | Where-Object { $_ -gt 127 })) "$($file.Name) is not ASCII"
        }
    }

    Test-Case 'the stand-ins would record a call (so that "nothing ran" means something)' {
        $path = $env:PATH
        $env:PATH = "$tools;$env:PATH"
        try {
            & powershell.exe -NoProfile -Command 'gcloud probe; docker probe; mvn probe; npm.cmd probe; node probe; gh probe'
        } finally {
            $env:PATH = $path
        }
        $seen = Get-Content -LiteralPath $calls -Raw
        Remove-Item -LiteralPath $calls
        Assert-Holds $seen 'gcloud probe', 'docker probe', 'mvn probe', 'npm probe', 'node probe', 'gh probe'
    }

    $state = Get-TreeState

    Test-Case 'build: a dry run shows each command and runs none' {
        $run = Invoke-Release 'release-build.ps1' @('-DryRun')
        Assert-True ($run.Code -eq 0) "exit $($run.Code)`n$($run.Text)"
        Assert-Holds $run.Text 'check-all.ps1 -Url http://127.0.0.1:9', 'billing-settings.tests.ps1', 'installer\build.ps1',
            'docker build --pull --platform "linux/amd64,linux/arm64"', "org.opencontainers.image.revision=$commit",
            '-t connctedkart/promptbackup:9.9.9 -t connctedkart/promptbackup:latest',
            'node build.mjs --emulators', 'npm.cmd test',
            # the SHA-256 and MD5 of "abc"
            'BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD', '900150983cd24fb0d6963f7d28e17f72'
        Assert-Lacks $run.Text 'docker push'
        Assert-NothingRan
    }

    Test-Case 'build: -SkipTests leaves the tests out, -SkipSetup builds the war for the image itself' {
        $run = Invoke-Release 'release-build.ps1' @('-DryRun', '-SkipTests', '-SkipSetup')
        Assert-True ($run.Code -eq 0) "exit $($run.Code)`n$($run.Text)"
        Assert-Lacks $run.Text 'check-all.ps1', 'npm.cmd test', '--emulators', 'installer\build.ps1'
        Assert-Holds $run.Text 'mvn -q -Prelease clean package -DskipTests', 'docker build', 'node build.mjs'
        Assert-NothingRan
    }

    Test-Case 'deploy: a dry run of every step, given in any order, runs them in the fixed order and changes nothing' {
        $run = Invoke-Release 'release-deploy.ps1' @('-DryRun', '-Step', 'Main,Website,installer,Docker,Cloud')
        Assert-True ($run.Code -eq 0) "exit $($run.Code)`n$($run.Text)"
        $at = foreach ($step in 'Cloud', 'Docker', 'Installer', 'Website', 'Main') { $run.Text.IndexOf("`n== $step`n") }
        Assert-True ($at[0] -ge 0 -and $at[0] -lt $at[1] -and $at[1] -lt $at[2] -and $at[2] -lt $at[3] -and $at[3] -lt $at[4]) `
            "step order: $($at -join ', ')`n$($run.Text)"
        Assert-Holds $run.Text 'gcloud run services describe promptbackup-cloud', 'cloud\deploy.ps1 -Invited <',
            'https://app.promptbackups.com/api/cloud-account', 'docker push connctedkart/promptbackup:9.9.9',
            'docker push connctedkart/promptbackup:latest', 'gcloud storage cp --no-clobber',
            'gcloud storage objects list', 'npm.cmd run deploy -- --non-interactive', 'https://promptbackups.com/download',
            'push origin HEAD:main', 'gcloud run services update-traffic promptbackup-cloud --to-revisions=',
            'docker buildx imagetools create', 'gcloud storage rm', 'npm run deploy', 'still offers image 1.0.0'
        Assert-NothingRan
    }

    Test-Case 'deploy: one step runs only that step' {
        $run = Invoke-Release 'release-deploy.ps1' @('-DryRun', '-Step', 'Installer')
        Assert-True ($run.Code -eq 0) "exit $($run.Code)`n$($run.Text)"
        Assert-Holds $run.Text 'gcloud storage cp --no-clobber'
        Assert-Lacks $run.Text '== Cloud', '== Docker', '== Website', '== Main', 'docker push', 'push origin'
        Assert-NothingRan
    }

    Test-Case 'deploy: no step, an unknown step or two steps without a comma do nothing' {
        foreach ($given in @(), @('-Step', 'Cloud,Everything'), @('-Step', 'Cloud', 'Docker')) {
            $run = Invoke-Release 'release-deploy.ps1' (@('-DryRun') + $given)
            Assert-True ($run.Code -ne 0) "accepted: $given`n$($run.Text)"
            Assert-Lacks $run.Text '== Cloud'
        }
        Assert-NothingRan
    }

    Test-Case 'the dry runs left the tree as it was' {
        Assert-True ((Get-TreeState) -eq $state) 'files or refs changed'
    }

    Test-Case 'uncommitted files are reported and fail the dry run; scratch folders are not' {
        Write-Fixture 'tmp\note.txt' 'x'
        Write-Fixture '.claude\note.txt' 'x'
        $run = Invoke-Release 'release-deploy.ps1' @('-DryRun', '-Step', 'Main')
        Assert-True ($run.Code -eq 0) "scratch folders count: $($run.Text)"
        Write-Fixture 'src\new.txt' 'x'
        foreach ($script in 'release-deploy.ps1', 'release-build.ps1') {
            $arguments = @('-DryRun')
            if ($script -eq 'release-deploy.ps1') { $arguments += '-Step', 'Main' }
            $run = Invoke-Release $script $arguments
            Assert-True ($run.Code -ne 0) "${script}: exit 0 with a dirty tree"
            Assert-Holds $run.Text 'PRECONDITION NOT MET: uncommitted or untracked files', 'src/'
        }
        Remove-Item -Recurse -Force (Join-Path $tree 'src'), (Join-Path $tree 'tmp'), (Join-Path $tree '.claude')
        Assert-NothingRan
    }

    Test-Case 'versions that disagree fail the dry run' {
        $iss = Join-Path $tree 'installer\PromptBackup.iss'
        $original = [IO.File]::ReadAllText($iss)
        [IO.File]::WriteAllText($iss, "  #define AppVersion `"9.9.8`"`n")
        try {
            $run = Invoke-Release 'release-build.ps1' @('-DryRun')
            Assert-True ($run.Code -ne 0) 'exit 0'
            Assert-Holds $run.Text 'versions disagree: pom.xml has 9.9.9, installer\PromptBackup.iss has 9.9.8'
        } finally {
            [IO.File]::WriteAllText($iss, $original)
        }
        Assert-NothingRan
    }

    Test-Case 'a setup recorded as built from other code is refused' {
        $record = Join-Path $tree 'installer\dist\PromptBackup-Setup-9.9.9.exe.commit'
        [IO.File]::WriteAllText($record, ('0' * 40))
        try {
            $run = Invoke-Release 'release-deploy.ps1' @('-DryRun', '-Step', 'Installer')
            Assert-True ($run.Code -ne 0) 'exit 0'
            Assert-Holds $run.Text 'differs from this release'
        } finally {
            Remove-Item -LiteralPath $record
        }
        Assert-NothingRan
    }

    # ------------------------------------------------------------------ the functions behind the real runs
    $Source = $tree
    $DryRun = $false
    . (Join-Path $scripts 'release-common.ps1')

    Test-Case 'a failing program, a missing one and an unmet precondition stop the script' {
        Assert-Throws { Invoke-Tool 'cmd.exe' @('/c', 'exit 3') } '*exit 3*'
        Assert-Throws { Get-ToolOutput 'cmd.exe' @('/c', 'exit 4') } '*exit 4*'
        Assert-Throws { Invoke-Tool 'pb-no-such-program' } '*not on PATH*'
        Assert-Throws { Assert-Precondition $false 'no' } 'no'
        $answer = Get-ToolResult 'cmd.exe' @('/c', 'echo out& echo err 1>&2')
        Assert-True ($answer.Code -eq 0 -and $answer.Text.Trim() -eq 'out' -and $answer.Errors.Trim() -eq 'err') `
            "text '$($answer.Text)', errors '$($answer.Errors)'"
    }

    Test-Case 'arguments reach a .cmd (npm) and a .ps1 (gcloud) as written, with their streams and exit code' {
        $echo = Join-Path $tmp 'echo'
        New-Item -ItemType Directory -Force -Path $echo | Out-Null
        $cmd = Join-Path $echo 'pb-args.cmd'
        [IO.File]::WriteAllText($cmd, "@echo off`r`necho %*`r`n")
        $passedOn = (Get-ToolResult $cmd @('run', 'deploy', '--', '--non-interactive')).Text.Trim()
        Assert-True ($passedOn -eq 'run deploy -- --non-interactive') ".cmd got: $passedOn"
        # as gcloud.ps1 does: $args on to a native program, then exit with its code
        $ps1 = Join-Path $echo 'pb-args.ps1'
        [IO.File]::WriteAllText($ps1, "`$args -join '|'`r`n& cmd.exe /c 'echo progress 1>&2'`r`nexit 5`r`n")
        $given = 'storage', 'gs://b/releases/**', '--format=value(spec.containers[0].image)', '--format=json(name,size,md5_hash)'
        $answer = Get-ToolResult $ps1 $given
        Assert-True ($answer.Code -eq 5) "exit $($answer.Code)"
        Assert-True ($answer.Text.Trim() -eq ($given -join '|')) "stdout: $($answer.Text)"
        Assert-True ($answer.Errors.Trim() -eq 'progress') "stderr: $($answer.Errors)"
        Assert-True ((Format-CommandLine 'docker' @('--platform', 'linux/amd64,linux/arm64')) -eq `
            'docker --platform "linux/amd64,linux/arm64"') 'a printed list would be split when pasted'
    }

    Test-Case 'the cloud service: invited list, serving revision, and only the names of changed settings' {
        $json = '{"spec":{"template":{"spec":{"containers":[{"env":[
            {"name":"PROMPTSTORE_INVITED","value":"a@example.invalid,b@example.invalid"},
            {"name":"DB_PASSWORD","valueFrom":{"secretKeyRef":{"name":"p","key":"latest"}}},
            {"name":"DB_URL","value":"one"}]}]}}},
            "status":{"traffic":[{"revisionName":"old","tag":"x"},{"revisionName":"new","percent":100}]}}'
        $before = ConvertFrom-CloudService $json
        Assert-True ($before.Invited -eq 'a@example.invalid,b@example.invalid') 'invited'
        Assert-True ($before.Revision -eq 'new' -and $before.Percent -eq 100) "$($before.Revision) $($before.Percent)"
        $after = ConvertFrom-CloudService ($json.Replace('"one"', '"two"').Replace('"name":"p"', '"name":"q"'))
        $differ = (Get-DifferingSettings $before.Settings $after.Settings) -join ','
        Assert-True ($differ -eq 'DB_PASSWORD,DB_URL') $differ
        Assert-Throws { ConvertFrom-CloudService 'a@example.invalid is not JSON' } 'could not read the running service*'
    }

    Test-Case 'the image tag of a revision, from its reference or from its digest' {
        $list = '[{"tags":["aaaaaaa"],"version":"sha256:11"},{"tags":"bbbbbbb, ccccccc","version":"sha256:22"}]'
        Assert-True ((@(Get-ImageTags 'host/repo/cloud@sha256:11' $list) -join ',') -eq 'aaaaaaa') 'digest'
        Assert-True ((@(Get-ImageTags 'host/repo/cloud@sha256:22' $list) -join ',') -eq 'bbbbbbb,ccccccc') 'two tags'
        Assert-True (-not @(Get-ImageTags 'host/repo/cloud@sha256:33' $list).Count) 'unknown digest'
        Assert-True ((@(Get-ImageTags 'host/repo/cloud:ddddddd' '[]') -join ',') -eq 'ddddddd') 'tag'
    }

    Test-Case 'bucket and Docker Hub answers' {
        $list = '[{"md5_hash":"one","name":"releases/a.exe","size":1},{"md5_hash":"two","name":"releases/b.exe","size":2}]'
        $object = Find-BucketObject $list 'releases/b.exe'
        Assert-True ($object.Size -eq 2 -and $object.Md5Base64 -eq 'two') 'object'
        Assert-True ($null -eq (Find-BucketObject $list 'releases/c.exe')) 'absent'
        Assert-True ($null -eq (Find-BucketObject '[]' 'releases/c.exe')) 'empty'
        $manifest = ConvertFrom-HubManifest ('{"digest":"sha256:1","manifests":[{"platform":{"os":"linux","architecture":"amd64"}},' +
            '{"platform":{"os":"linux","architecture":"arm64"}},{"platform":{"os":"unknown","architecture":"unknown"}}]}')
        Assert-True ($manifest.Digest -eq 'sha256:1' -and ($manifest.Platforms -join ',') -eq 'linux/amd64,linux/arm64') 'manifest'
        $config = '{"config":{"Labels":{"org.opencontainers.image.version":"1.2.3"}}}'
        Assert-True ((Get-HubImageVersion "{`"linux/amd64`":$config,`"linux/arm64`":$config}") -eq '1.2.3') 'two platforms'
        Assert-True ((Get-HubImageVersion $config) -eq '1.2.3') 'one platform'
    }

    Test-Case 'size and checksums as the build and the bucket show them' {
        $digests = Get-FileDigests (Join-Path $tree 'installer\dist\PromptBackup-Setup-9.9.9.exe')
        Assert-True ($digests.Size -eq 3) 'size'
        Assert-True ($digests.Sha256 -eq 'BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD') 'sha-256'
        Assert-True ($digests.Md5 -eq '900150983cd24fb0d6963f7d28e17f72' -and $digests.Md5Base64 -eq 'kAFQmDzST7DWlj99KOF/cg==') 'md5'
    }
} finally {
    Remove-Item -Recurse -Force -LiteralPath $tmp -ErrorAction SilentlyContinue
}

"$passed passed, $failed failed"
if ($failed) { exit 1 }
exit 0
