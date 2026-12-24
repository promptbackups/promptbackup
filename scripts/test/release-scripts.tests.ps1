# The release scripts, without releasing anything. Every run gets a PATH that holds only stand-ins for the release
# tools, git (working on a made-up repository whose "origin" is a folder next to it) and Windows PowerShell, so no run
# can reach a real service; a check stops the tests if that is not so. Dry runs, real runs with every refusal, and the
# functions that read the tools' answers. Takes about two minutes.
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
    foreach ($fragment in $Fragments) { Assert-True $Text.Contains($fragment) "not there: $fragment`n$Text" }
}
function Assert-Lacks([string]$Text, [string[]]$Fragments) {
    foreach ($fragment in $Fragments) { Assert-True (-not $Text.Contains($fragment)) "there: $fragment`n$Text" }
}
function Assert-Throws([scriptblock]$Body, [string]$Like) {
    try { & $Body } catch { Assert-True ($_.Exception.Message -like $Like) "threw: $($_.Exception.Message)"; return }
    throw 'did not throw'
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) "pb-release-tests-$([guid]::NewGuid())"
$tree = Join-Path $tmp 'tree'
$origin = Join-Path $tmp 'origin.git'
$tools = Join-Path $tmp 'tools'
$calls = Join-Path $tools 'calls.log'
$breakFlag = Join-Path $tmp 'break-the-tree'

# ------------------------------------------------------------------------------------------------ the stand-ins
# One small program under each tool's name: it logs the call and answers from answers.txt (first line whose text the
# call holds: times, text, exit code, stdout, stderr, file to create). A call nothing answers fails.
$standIn = @'
using System;
using System.IO;
public static class StandIn {
    public static int Main(string[] args) {
        string self = System.Reflection.Assembly.GetEntryAssembly().Location;
        string dir = Path.GetDirectoryName(self);
        string line = Path.GetFileNameWithoutExtension(self).ToLowerInvariant() + " " + string.Join(" ", args);
        string logged = line;
        if (line.StartsWith("gcloud ") && Environment.GetEnvironmentVariable("CLOUDSDK_CORE_DISABLE_FILE_LOGGING") != "1")
            logged += " !FILE-LOG";
        File.AppendAllText(Path.Combine(dir, "calls.log"), logged + "\r\n");
        string rules = Path.Combine(dir, "answers.txt");
        if (File.Exists(rules)) {
            string[] all = File.ReadAllLines(rules);
            for (int i = 0; i < all.Length; i++) {
                string[] f = all[i].Split('\t');
                int times = int.Parse(f[0]);
                if (times == 0 || line.IndexOf(f[1], StringComparison.Ordinal) < 0) continue;
                if (times > 0) { f[0] = (times - 1).ToString(); all[i] = string.Join("\t", f); File.WriteAllLines(rules, all); }
                if (f[5].Length > 0) File.WriteAllText(f[5], "made by a stand-in");
                Console.Out.Write(f[3].Replace("\\n", "\n"));
                Console.Error.Write(f[4]);
                return int.Parse(f[2]);
            }
        }
        Console.Error.Write("no stand-in answer for: " + line);
        return 9;
    }
}
'@

function New-Answer([string]$Match, [string]$Out = '', [int]$Exit = 0, [string]$Err = '', [int]$Times = -1, [string]$Touch = '') {
    return @($Times, $Match, $Exit, $Out.Replace("`r", '').Replace("`n", '\n'), $Err, $Touch) -join "`t"
}

# ------------------------------------------------------------------------------------------------ the made-up tree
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

function New-Commit([string]$Message, [string]$Parent = '') {
    Invoke-Fixture @('add', '-A') | Out-Null
    $arguments = @('-c', 'user.name=test', '-c', 'user.email=test@example.invalid', 'commit-tree',
        (Invoke-Fixture @('write-tree')), '-m', $Message)
    if ($Parent) { $arguments += '-p', $Parent }
    return Invoke-Fixture $arguments
}

# ------------------------------------------------------------------------------------------------ running a script
function Invoke-WithStandIns([scriptblock]$Body) {
    $path = $env:PATH
    $env:PATH = $script:standInPath
    try { & $Body } finally { $env:PATH = $path }
}

# runs a release script as its own process: @{ Code; Text }
function Invoke-Release([string]$Name, [string[]]$Arguments) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        Invoke-WithStandIns {
            $out = & powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File (Join-Path $scripts $Name) `
                -Source $tree @Arguments 2>&1 | ForEach-Object { "$_" }
            return @{ Code = $LASTEXITCODE; Text = @($out) -join "`n" }
        }
    } finally {
        $ErrorActionPreference = $previous
    }
}

function Get-Calls {
    if (Test-Path -LiteralPath $calls) { return Get-Content -LiteralPath $calls -Raw }
    return ''
}

function Assert-NothingRan { Assert-True (-not (Get-Calls)) "a tool was run:`n$(Get-Calls)" }

# a real run against the stand-ins: @{ Code; Text; Calls }. The invited list must never be shown, and gcloud must
# never run with its log files on.
function Invoke-Real([string[]]$Answers, [string[]]$Arguments, [string]$Script = 'release-deploy.ps1') {
    [IO.File]::WriteAllLines((Join-Path $tools 'answers.txt'), $Answers)
    Remove-Item -LiteralPath $calls -ErrorAction SilentlyContinue
    $run = Invoke-Release $Script $Arguments
    $run.Calls = Get-Calls
    Assert-Lacks $run.Text 'secret-a@'
    Assert-Lacks $run.Calls '!FILE-LOG'
    return $run
}

function Assert-Refused($Run, [string]$Why, [string[]]$NeverCalled) {
    Assert-True ($Run.Code -ne 0) "exit 0, expected a refusal: $Why`n$($Run.Text)"
    Assert-Holds $Run.Text $Why
    Assert-Lacks $Run.Calls $NeverCalled
}

function Assert-Passed($Run) { Assert-True ($Run.Code -eq 0) "exit $($Run.Code)`n$($Run.Text)`ncalls:`n$($Run.Calls)" }

# the printed rollback commands can be pasted: each line is a comment or one command, and PowerShell reads all of them
function Assert-Pasteable([string]$Text) {
    $from = $Text.IndexOf('# == Rollback commands')
    $to = $Text.IndexOf('# == end of the rollback commands ==')
    Assert-True ($from -ge 0 -and $to -gt $from) "no rollback section`n$Text"
    $block = $Text.Substring($from, $to - $from)
    $tokens = $null; $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseInput($block, [ref]$tokens, [ref]$errors)
    Assert-True (-not $errors.Count) "PowerShell can't read it: $($errors -join '; ')`n$block"
    foreach ($line in $block -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ }) {
        Assert-True ($line -match '^(#|gcloud |docker |git |npm\.cmd |New-Item |Get-FileHash )') "not a command or a note: $line"
        if ($line -notmatch '^#') { Assert-True (-not $line.Contains(';')) "two commands on a line: $line" }
    }
}

try {
    New-Item -ItemType Directory -Force -Path $tree, $tools | Out-Null
    Add-Type -TypeDefinition $standIn -OutputAssembly (Join-Path $tools 'standin.exe') -OutputType ConsoleApplication
    $names = 'gcloud', 'docker', 'curl', 'mvn', 'java', 'node', 'npm', 'firebase', 'gh'
    foreach ($name in $names) { Copy-Item (Join-Path $tools 'standin.exe') (Join-Path $tools "$name.exe") }
    Remove-Item (Join-Path $tools 'standin.exe')
    [IO.File]::WriteAllText((Join-Path $tools 'npm.cmd'), "@`"%~dp0npm.exe`" %*`r`n")
    # Git's "cmd" folder holds Git alone; its mingw64\bin also holds a real curl.exe
    $gitRoot = Split-Path (Split-Path (Split-Path (& git --exec-path)))
    $standInPath = "$tools;$(Join-Path $gitRoot 'cmd');$env:SystemRoot\System32\WindowsPowerShell\v1.0"

    # the gate: with that PATH every release tool is a stand-in, or nothing below runs
    $reachable = Invoke-WithStandIns {
        & powershell.exe -NoProfile -Command ('Get-Command gcloud, docker, curl.exe, mvn, java, node, npm.cmd, firebase, gh ' +
            '-All -ErrorAction SilentlyContinue | ForEach-Object { $_.Source }')
    }
    $real = @($reachable | Where-Object { -not $_.StartsWith($tools, [StringComparison]::OrdinalIgnoreCase) })
    if ($real.Count -or @($reachable).Count -ne 9) {
        throw "the tests stop here: a real tool is in reach, or a stand-in is missing:`n$($reachable -join "`n")"
    }

    $deployStandIn = @'
param([string]$Invited)
Add-Content -LiteralPath 'CALLS' -Value "deploy.ps1 nolog=$env:CLOUDSDK_CORE_DISABLE_FILE_LOGGING invited=$Invited"
gcloud run deploy promptbackup-cloud
if ($LASTEXITCODE) { throw 'deploy failed' }
'@
    $buildStandIn = @'
Add-Content -LiteralPath 'CALLS' -Value 'installer\build.ps1'
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'dist\PromptBackup-Setup-9.9.9.exe'), 'abc')
if (Test-Path -LiteralPath 'BREAK') { Add-Content -LiteralPath (Join-Path $PSScriptRoot '..\src\App.java') -Value 'changed' }
'@
    Write-Fixture '.gitignore' "installer/dist/`n"
    Write-Fixture 'pom.xml' '<project><artifactId>prompt-store</artifactId><version>9.9.9</version></project>'
    Write-Fixture 'installer\PromptBackup.iss' "  #define AppVersion `"9.9.9`"`n"
    Write-Fixture 'installer\dist\PromptBackup-Setup-9.9.9.exe' 'abc'
    Write-Fixture 'website\build.mjs' "const DOCKER_VERSION = '1.0.0';`n"
    Write-Fixture 'cloud\Dockerfile' "FROM scratch`n"
    Write-Fixture 'cloud\deploy.ps1' $deployStandIn.Replace('CALLS', $calls)
    Write-Fixture 'installer\build.ps1' $buildStandIn.Replace('CALLS', $calls).Replace('BREAK', $breakFlag)
    foreach ($script in 'scripts\check-all.ps1', 'cloud\test\billing-settings.tests.ps1') {
        Write-Fixture $script "Add-Content -LiteralPath '$calls' -Value '$script'`n"
    }
    Invoke-Fixture @('init', '-q') | Out-Null
    Invoke-Fixture @('config', 'core.autocrlf', 'false') | Out-Null
    # A: released before. X: other work that A's successor lacks. B: the release, with newer cloud code than A.
    Write-Fixture 'src\App.java' "v1`n"
    $a = New-Commit 'released before'
    Write-Fixture 'src\App.java' "v3`n"
    $x = New-Commit 'other work' $a
    Write-Fixture 'src\App.java' "v2`n"
    $b = New-Commit 'to release' $a
    Invoke-Fixture @('update-ref', 'HEAD', $b) | Out-Null
    Invoke-Fixture @('init', '-q', '--bare', $origin) | Out-Null
    Invoke-Fixture @('remote', 'add', 'origin', $origin) | Out-Null
    Invoke-Fixture @('push', '-q', 'origin', "${a}:refs/heads/main") | Out-Null

    $Source = $tree
    $DryRun = $false
    . (Join-Path $scripts 'release-common.ps1')
    $setupFile = Join-Path $tree 'installer\dist\PromptBackup-Setup-9.9.9.exe'
    $sha = 'BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD' # of "abc"
    $md5 = 'kAFQmDzST7DWlj99KOF/cg=='
    function Set-Record([string]$Commit = $b, [string]$Sha256 = $sha) {
        [IO.File]::WriteAllText("$setupFile.record", "$Commit $Sha256`n")
    }
    Set-Record

    # ---------------------------------------------------------------------------------------- what the tools answer
    function Get-ServiceJson([string]$Revision, [int]$Percent = 100, [string]$Invited = 'secret-a@example.invalid') {
        $settings = @(@{ name = 'PROMPTSTORE_INVITED'; value = $Invited }, @{ name = 'DB_URL'; value = 'one' })
        return @{
            spec = @{ template = @{ spec = @{ containers = @(@{ env = $settings }) } } }
            status = @{ traffic = @(@{ revisionName = $Revision; percent = $Percent }) }
        } | ConvertTo-Json -Depth 8 -Compress
    }
    function Get-ServiceAnswers([string]$Before, [string]$After = 'rev-b', [int]$Percent = 100,
            [string]$Invited = 'secret-a@example.invalid', [string]$InvitedAfter = 'secret-a@example.invalid') {
        $traffic = @{ status = @{ traffic = @(@{ revisionName = $After; percent = $Percent }) } } | ConvertTo-Json -Depth 5 -Compress
        New-Answer 'format=json(status.traffic)' $traffic
        New-Answer 'services describe' (Get-ServiceJson $Before $Percent $Invited) -Times 1
        New-Answer 'services describe' (Get-ServiceJson $After 100 $InvitedAfter)
    }
    $bucketHolds = '[{"name":"releases/PromptBackup-Setup-9.9.9.exe","size":3,"md5_hash":"' + $md5 + '"}]'
    $manifest = '{"digest":"sha256:1","manifests":[{"platform":{"os":"linux","architecture":"amd64"}},{"platform":{"os":"linux","architecture":"arm64"}}]}'
    $olderManifest = $manifest.Replace('sha256:1', 'sha256:0')
    function Get-LabelJson([string]$Revision = $b, [string]$Version = '9.9.9') {
        $labels = @{ 'org.opencontainers.image.version' = $Version }
        if ($Revision) { $labels['org.opencontainers.image.revision'] = $Revision }
        return $labels | ConvertTo-Json -Compress
    }
    $latestIs = 'imagetools inspect connctedkart/promptbackup:latest --format {{json'
    $versionIs = 'imagetools inspect connctedkart/promptbackup:9.9.9 '
    function Get-HubVersionJson([string]$Version) {
        return '{"linux/amd64":{"config":{"Labels":{"org.opencontainers.image.version":"' + $Version + '"}}}}'
    }
    # not on Docker Hub yet, latest an older release
    $notPushed = @(
        (New-Answer $versionIs -Exit 1 -Err 'ERROR: docker.io/connctedkart/promptbackup:9.9.9: not found' -Times 1),
        (New-Answer "$latestIs .Manifest}}" $olderManifest -Times 1)
    )
    $base = @(
        (New-Answer 'docker info --format {{.DriverStatus}}' '[[driver-type io.containerd.snapshotter.v1]]'),
        (New-Answer 'docker info' '29.0'),
        (New-Answer 'mvn '),
        (New-Answer 'npm '),
        (New-Answer 'revisions describe rev-a ' "host/repo/cloud:$($a.Substring(0, 7))"),
        (New-Answer 'revisions describe rev-b ' "host/repo/cloud:$($b.Substring(0, 7))"),
        (New-Answer 'revisions describe rev-x ' "host/repo/cloud:$($x.Substring(0, 7))"),
        (New-Answer 'revisions describe rev-u ' 'host/repo/cloud:by-hand'),
        (New-Answer 'artifacts docker images list' '[]'),
        (New-Answer 'gcloud run deploy'),
        (New-Answer 'actuator/health' "{`"status`":`"UP`"}`n200"),
        (New-Answer 'api/cloud-account' "`n401"),
        (New-Answer 'https://promptbackups.com/' "PromptBackup 9.9.9 for Windows $sha`n200"),
        (New-Answer 'storage objects list' $bucketHolds),
        (New-Answer 'gcloud storage cp'),
        (New-Answer 'image inspect --format {{.Id}}' 'sha256:1'),
        (New-Answer 'image inspect --platform' (Get-LabelJson)),
        (New-Answer 'docker push'),
        (New-Answer 'docker build'),
        (New-Answer 'docker image rm'),
        (New-Answer 'imagetools inspect connctedkart/promptbackup:1.0.0 ' $manifest),
        (New-Answer "$latestIs .Image}}" (Get-HubVersionJson '1.0.0')),
        (New-Answer "$latestIs .Manifest}}" $manifest),
        (New-Answer $versionIs $manifest),
        (New-Answer 'gh run list' '[{"conclusion":"success"}]')
    )

    # ---------------------------------------------------------------------------------------- the scripts themselves
    Test-Case 'the scripts parse and are ASCII' {
        foreach ($file in Get-ChildItem $scripts, $PSScriptRoot -Filter 'release-*.ps1') {
            $tokens = $null; $errors = $null
            [void][System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors)
            Assert-True (-not $errors.Count) "$($file.Name): $($errors -join '; ')"
            Assert-True (-not ([IO.File]::ReadAllBytes($file.FullName) | Where-Object { $_ -gt 127 })) "$($file.Name) is not ASCII"
        }
    }

    Test-Case 'the stand-ins record a call (so that "nothing ran" means something)' {
        [IO.File]::WriteAllLines((Join-Path $tools 'answers.txt'), @(New-Answer 'probe'))
        Invoke-WithStandIns {
            & powershell.exe -NoProfile -Command 'gcloud probe; docker probe; mvn probe; npm.cmd probe; curl.exe probe; node probe; gh probe'
        }
        $seen = Get-Calls
        Remove-Item -LiteralPath $calls
        Assert-Holds $seen 'gcloud probe', 'docker probe', 'mvn probe', 'npm probe', 'curl probe', 'node probe', 'gh probe'
    }

    # ---------------------------------------------------------------------------------------- dry runs
    # every file of the tree with its content, and every git ref here and in origin
    function Get-TreeState {
        $files = Get-ChildItem -LiteralPath $tree -Recurse -File -Force |
            Where-Object { $_.FullName -notmatch '\\\.git\\' } |
            ForEach-Object { "$($_.FullName) $((Get-FileHash -LiteralPath $_.FullName).Hash)" }
        return (@($files) + (Invoke-Fixture @('for-each-ref')) + (Invoke-Fixture @('rev-parse', 'HEAD')) +
            (Invoke-Fixture @('ls-remote', 'origin'))) -join "`n"
    }
    $state = Get-TreeState

    Test-Case 'build: a dry run shows each command and runs none' {
        $run = Invoke-Release 'release-build.ps1' @('-DryRun')
        Assert-True ($run.Code -eq 0) "exit $($run.Code)`n$($run.Text)"
        Assert-Holds $run.Text 'check-all.ps1 -Url http://127.0.0.1:9', 'billing-settings.tests.ps1', 'installer\build.ps1',
            'docker build --pull --platform "linux/amd64,linux/arm64"', "org.opencontainers.image.revision=$b",
            '-t connctedkart/promptbackup:9.9.9 -t connctedkart/promptbackup:latest',
            'node build.mjs --emulators', 'npm.cmd test', $sha, '900150983cd24fb0d6963f7d28e17f72'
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

    Test-Case 'deploy: a dry run of every step, in the fixed order, changes nothing and prints pasteable rollbacks' {
        $run = Invoke-Release 'release-deploy.ps1' @('-DryRun', '-Step', 'Main,Website,installer,Docker,Cloud')
        Assert-True ($run.Code -eq 0) "exit $($run.Code)`n$($run.Text)"
        $at = foreach ($step in 'Cloud', 'Docker', 'Installer', 'Website', 'Main') { $run.Text.IndexOf("`n== $step`n") }
        Assert-True ($at[0] -ge 0 -and $at[0] -lt $at[1] -and $at[1] -lt $at[2] -and $at[2] -lt $at[3] -and $at[3] -lt $at[4]) `
            "step order: $($at -join ', ')`n$($run.Text)"
        Assert-Holds $run.Text 'gcloud run services describe promptbackup-cloud', 'cloud\deploy.ps1 -Invited <',
            '--format=json(status.traffic)', 'https://app.promptbackups.com/api/cloud-account',
            'docker push connctedkart/promptbackup:9.9.9', 'docker push connctedkart/promptbackup:latest',
            'gcloud storage cp --no-clobber', 'gcloud storage objects list', 'npm.cmd run deploy -- --non-interactive',
            'https://promptbackups.com/download', 'push origin HEAD:main', '--to-revisions=PREVIOUS_REVISION=100',
            'connctedkart/promptbackup@PREVIOUS_DIGEST', 'gcloud storage rm', 'PREVIOUS_COMMIT', 'PREVIOUS_VERSION',
            'still offers image 1.0.0', 'wait for GitHub'
        Assert-Pasteable $run.Text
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

    Test-Case 'the dry runs left the tree and origin as they were' {
        Assert-True ((Get-TreeState) -eq $state) 'files or refs changed'
    }

    Test-Case 'a dry run reports uncommitted files and disagreeing versions; scratch folders are not counted' {
        Write-Fixture 'tmp\note.txt' 'x'
        Write-Fixture '.claude\note.txt' 'x'
        $run = Invoke-Release 'release-deploy.ps1' @('-DryRun', '-Step', 'Main')
        Assert-True ($run.Code -eq 0) "scratch folders count: $($run.Text)"
        Write-Fixture 'src\new.txt' 'x'
        $run = Invoke-Release 'release-build.ps1' @('-DryRun')
        Assert-True ($run.Code -ne 0) 'exit 0 with a dirty tree'
        Assert-Holds $run.Text 'PRECONDITION NOT MET: uncommitted or untracked files', 'src/'
        Remove-Item -Recurse -Force (Join-Path $tree 'src\new.txt'), (Join-Path $tree 'tmp'), (Join-Path $tree '.claude')
        $iss = Join-Path $tree 'installer\PromptBackup.iss'
        $original = [IO.File]::ReadAllText($iss)
        [IO.File]::WriteAllText($iss, "  #define AppVersion `"9.9.8`"`n")
        try {
            $run = Invoke-Release 'release-build.ps1' @('-DryRun')
            Assert-True ($run.Code -ne 0) 'exit 0 with two versions'
            Assert-Holds $run.Text 'versions disagree: pom.xml has 9.9.9, installer\PromptBackup.iss has 9.9.8'
        } finally {
            [IO.File]::WriteAllText($iss, $original)
        }
        Assert-NothingRan
    }

    # ---------------------------------------------------------------------------------------- real runs: Cloud
    Test-Case 'cloud: older code is live, so it is deployed, with the invited list it had and no gcloud log files' {
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-a') + $base) @('-Step', 'Cloud')
        Assert-Passed $run
        Assert-Holds $run.Calls 'mvn -q clean', 'deploy.ps1 nolog=1 invited=secret-a@example.invalid', 'gcloud run deploy'
        Assert-Holds $run.Text 'ok: rev-b serves all traffic', '--to-revisions=rev-a=100', 'names only): none'
        Assert-Pasteable $run.Text
    }

    Test-Case 'cloud: a later commit to the website alone does not deploy again' {
        Write-Fixture 'website\build.mjs' "const DOCKER_VERSION = '9.9.9';`n"
        $c = New-Commit 'DOCKER_VERSION' $b
        Invoke-Fixture @('update-ref', 'HEAD', $c) | Out-Null
        try {
            $run = Invoke-Real ((Get-ServiceAnswers 'rev-b') + $base) @('-Step', 'Cloud')
            Assert-Passed $run
            Assert-Lacks $run.Calls 'deploy.ps1', 'gcloud run deploy', 'mvn '
            Assert-Holds $run.Text 'not deployed again', '--to-revisions=PREVIOUS_REVISION=100'
        } finally {
            Write-Fixture 'website\build.mjs' "const DOCKER_VERSION = '1.0.0';`n"
            Invoke-Fixture @('add', '-A') | Out-Null
            Invoke-Fixture @('update-ref', 'HEAD', $b) | Out-Null
        }
    }

    Test-Case 'cloud: refused when it cannot be told what is live, unless -AllowUnknownLive' {
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-u') + $base) @('-Step', 'Cloud')
        Assert-Refused $run "which commit rev-u runs can't be told" 'deploy.ps1', 'gcloud run deploy'
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-a' -Percent 50) + $base) @('-Step', 'Cloud')
        Assert-Refused $run 'rev-a serves 50% of the traffic' 'deploy.ps1'
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-u') + $base) @('-Step', 'Cloud', '-AllowUnknownLive')
        Assert-Passed $run
        Assert-Holds $run.Calls 'deploy.ps1'
    }

    Test-Case 'cloud: refused over work the release does not hold, even with -AllowUnknownLive' {
        foreach ($given in @(), @('-AllowUnknownLive')) {
            $run = Invoke-Real ((Get-ServiceAnswers 'rev-x') + $base) (@('-Step', 'Cloud') + $given)
            Assert-Refused $run 'which this release does not hold' 'deploy.ps1'
        }
    }

    Test-Case 'cloud: refused without an invited list; fails if the list changed or the new code does not serve' {
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-a' -Invited '') + $base) @('-Step', 'Cloud')
        Assert-Refused $run 'no invited list' 'deploy.ps1'
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-a' -InvitedAfter 'secret-b@example.invalid') + $base) @('-Step', 'Cloud')
        Assert-Refused $run 'the invited list changed' 'actuator/health'
        Assert-Lacks $run.Text 'secret-b@'
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-a' -After 'rev-a') + $base) @('-Step', 'Cloud')
        Assert-Refused $run '--to-latest' 'actuator/health'
    }

    Test-Case 'a failed step stops the run: nothing after it is started' {
        $before = Invoke-Fixture @('ls-remote', 'origin', 'refs/heads/main')
        $answers = @(New-Answer 'gcloud run deploy' -Exit 1 -Err 'boom') + (Get-ServiceAnswers 'rev-a') + $base
        $run = Invoke-Real $answers @('-Step', 'Cloud,Docker,Installer,Website,Main')
        Assert-Refused $run 'FAILED at Cloud: deploy failed' 'docker push', 'storage', 'npm ', 'gh '
        Assert-Holds $run.Text 'Not run: Docker, Installer, Website, Main'
        Assert-True ((Invoke-Fixture @('ls-remote', 'origin', 'refs/heads/main')) -eq $before) 'main moved'
    }

    # ---------------------------------------------------------------------------------------- real runs: Docker
    Test-Case 'docker: pushes both tags, checks them, and prints the way back' {
        $run = Invoke-Real ($notPushed + $base) @('-Step', 'Docker')
        Assert-Passed $run
        Assert-Holds $run.Calls 'docker push connctedkart/promptbackup:9.9.9', 'docker push connctedkart/promptbackup:latest'
        Assert-Holds $run.Text 'connctedkart/promptbackup@sha256:0', 'ok: connctedkart/promptbackup:latest is sha256:1'
        Assert-Pasteable $run.Text
    }

    Test-Case 'docker: refused when the version is taken, or Docker Hub cannot be asked' {
        $answers = @(New-Answer $versionIs $olderManifest) + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Docker')) 'a pushed version never changes' 'docker push'
        $helper = 'error getting credentials - err: exec: "docker-credential-desktop": executable file not found'
        $answers = @(New-Answer $versionIs -Exit 1 -Err $helper) + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Docker')) 'could not ask Docker Hub' 'docker push'
        $answers = @(New-Answer "$latestIs .Image}}" -Exit 1 -Err 'timeout') + $notPushed + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Docker')) 'could not ask Docker Hub what latest holds' 'docker push'
    }

    Test-Case 'docker: a newer latest stays' {
        $answers = @(New-Answer "$latestIs .Image}}" (Get-HubVersionJson '10.0.0')) + $notPushed +
            @(New-Answer "$latestIs .Manifest}}" $olderManifest) + $base
        $run = Invoke-Real $answers @('-Step', 'Docker')
        Assert-Passed $run
        Assert-Holds $run.Calls 'docker push connctedkart/promptbackup:9.9.9'
        Assert-Lacks $run.Calls 'docker push connctedkart/promptbackup:latest'
    }

    Test-Case 'docker: an image without a commit label, or from other code, needs the tested digest' {
        foreach ($labels in (Get-LabelJson ''), (Get-LabelJson $a)) {
            $answers = @(New-Answer 'image inspect --platform' $labels) + $notPushed + $base
            $run = Invoke-Real $answers @('-Step', 'Docker')
            Assert-True ($run.Code -ne 0) "accepted $labels"
            Assert-Lacks $run.Calls 'docker push'
            $run = Invoke-Real $answers @('-Step', 'Docker', '-TestedImageDigest', 'sha256:2')
            Assert-Refused $run 'is not the tested image' 'docker push'
            Assert-Passed (Invoke-Real $answers @('-Step', 'Docker', '-TestedImageDigest', 'sha256:1'))
        }
    }

    Test-Case 'docker: refused without the image, a platform or the right version' {
        $answers = @(New-Answer 'image inspect --format {{.Id}}' -Exit 1 -Err 'No such image') + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Docker')) 'no local image' 'docker push'
        $answers = @(New-Answer 'image inspect --platform linux/arm64' -Exit 1 -Err 'no match') + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Docker')) 'no local linux/arm64 image' 'docker push'
        $answers = @(New-Answer 'image inspect --platform' (Get-LabelJson $b '9.9.8')) + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Docker')) 'is not version 9.9.9' 'docker push'
    }

    # ---------------------------------------------------------------------------------------- real runs: Installer
    $notUploaded = @(New-Answer 'storage objects list' '[]' -Times 1)

    Test-Case 'installer: a recorded setup is uploaded without overwriting, and checked' {
        $run = Invoke-Real ($notUploaded + $base) @('-Step', 'Installer')
        Assert-Passed $run
        Assert-Holds $run.Calls 'gcloud storage cp --no-clobber'
        Assert-Holds $run.Text 'ok: the bucket has the same size and MD5', 'gcloud storage rm gs://'
        Assert-Pasteable $run.Text
    }

    Test-Case 'installer: without a matching record only the tested hash gets a setup out' {
        try {
            Remove-Item -LiteralPath "$setupFile.record"
            Assert-Refused (Invoke-Real ($notUploaded + $base) @('-Step', 'Installer')) 'no record of what' 'storage cp'
            $run = Invoke-Real ($notUploaded + $base) @('-Step', 'Installer', '-TestedSetupSha256', ('0' * 64))
            Assert-Refused $run 'is not the tested file' 'storage cp'
            Assert-Passed (Invoke-Real ($notUploaded + $base) @('-Step', 'Installer', '-TestedSetupSha256', $sha))
            Set-Record $b ('0' * 64)
            Assert-Refused (Invoke-Real ($notUploaded + $base) @('-Step', 'Installer')) 'is not the file release-build.ps1 recorded' 'storage cp'
            Set-Record $a
            Assert-Refused (Invoke-Real ($notUploaded + $base) @('-Step', 'Installer')) 'differs from this release' 'storage cp'
        } finally {
            Set-Record
        }
    }

    Test-Case 'installer: never over another file, and a bad upload fails' {
        $other = $bucketHolds.Replace('"size":3', '"size":4')
        $answers = @(New-Answer 'storage objects list' $other) + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Installer')) 'a released file never changes' 'storage cp'
        $answers = $notUploaded + @(New-Answer 'storage objects list' $other) + $base
        $run = Invoke-Real $answers @('-Step', 'Installer')
        Assert-True ($run.Code -ne 0) 'exit 0'
        Assert-Holds $run.Text 'differs from the built file'
    }

    # ---------------------------------------------------------------------------------------- real runs: Website
    $oldPage = @(New-Answer 'https://promptbackups.com/' "PromptBackup 9.9.8 for Windows`n200" -Times 1)

    Test-Case 'website: published over a cloud that serves this release, with the way back to the version before' {
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-b') + $oldPage + $base) @('-Step', 'Website')
        Assert-Passed $run
        Assert-Holds $run.Calls 'npm run deploy -- --non-interactive', 'format=json(status.traffic)'
        Assert-Lacks $run.Calls '--format=json '
        Assert-Holds $run.Text 'PromptBackup-Setup-9.9.8.exe', 'PREVIOUS_COMMIT'
        Assert-Lacks $run.Text 'PREVIOUS_VERSION'
        Assert-Pasteable $run.Text
        $run = Invoke-Real ((Get-ServiceAnswers 'rev-b') + $base) @('-Step', 'Website')
        Assert-Passed $run
        Assert-Holds $run.Text 'PromptBackup-Setup-PREVIOUS_VERSION.exe'
    }

    Test-Case 'website: refused over an older, unknown or partly serving cloud, although it answers 401' {
        foreach ($case in @('rev-a', 100, 'whose app differs from this release'), @('rev-u', 100, "can't be told"),
                @('rev-b', 90, 'serves 90% of the traffic')) {
            $run = Invoke-Real ((Get-ServiceAnswers 'rev-b' -After $case[0] -Percent $case[1]) + $base) @('-Step', 'Website')
            Assert-Refused $run $case[2] 'npm '
        }
    }

    Test-Case 'website: refused without the cloud answer, the upload, the Docker image or with another newest setup' {
        $cloud = @(Get-ServiceAnswers 'rev-b')
        $answers = $cloud + @(New-Answer 'api/cloud-account' "`n404") + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Website')) 'expected 401' 'npm '
        $answers = $cloud + @(New-Answer 'storage objects list' '[]') + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Website')) 'Run -Step Installer first' 'npm '
        $answers = $cloud + @(New-Answer 'imagetools inspect connctedkart/promptbackup:1.0.0 ' -Exit 1 `
            -Err 'ERROR: docker.io/connctedkart/promptbackup:1.0.0: not found') + $base
        Assert-Refused (Invoke-Real $answers @('-Step', 'Website')) 'is not on Docker Hub' 'npm '
        $newer = Join-Path $tree 'installer\dist\PromptBackup-Setup-10.0.0.exe'
        [IO.File]::WriteAllText($newer, 'newer')
        try {
            (Get-Item $newer).LastWriteTime = (Get-Date).AddMinutes(5)
            Assert-Refused (Invoke-Real ($cloud + $base) @('-Step', 'Website')) 'move it away' 'npm '
        } finally {
            Remove-Item -LiteralPath $newer
        }
    }

    Test-Case 'website: a site that does not show the release fails the step, and Main is not run (takes a minute)' {
        $answers = (Get-ServiceAnswers 'rev-b') + @(New-Answer 'https://promptbackups.com/' "PromptBackup 9.9.8 for Windows`n200") + $base
        $run = Invoke-Real $answers @('-Step', 'Website,Main')
        Assert-Refused $run 'FAILED at Website' 'gh '
        Assert-Holds $run.Text 'Not run: Main'
    }

    # ---------------------------------------------------------------------------------------- real runs: Main
    Test-Case 'main: fast-forwards origin, and refuses over commits the release lacks or with a dirty tree' {
        try {
            $run = Invoke-Real $base @('-Step', 'Main')
            Assert-Passed $run
            Assert-Holds (Invoke-Fixture @('ls-remote', 'origin', 'refs/heads/main')) $b
            Assert-Pasteable $run.Text
            Invoke-Fixture @('push', '-q', '-f', 'origin', "${x}:refs/heads/main") | Out-Null
            Assert-Refused (Invoke-Real $base @('-Step', 'Main')) 'nothing pushed' 'gh '
            Assert-Holds (Invoke-Fixture @('ls-remote', 'origin', 'refs/heads/main')) $x
            Invoke-Fixture @('push', '-q', '-f', 'origin', "${a}:refs/heads/main") | Out-Null
            Write-Fixture 'src\new.txt' 'x'
            Assert-Refused (Invoke-Real $base @('-Step', 'Main')) 'uncommitted or untracked files' 'gh '
            Assert-Holds (Invoke-Fixture @('ls-remote', 'origin', 'refs/heads/main')) $a
        } finally {
            Remove-Item -LiteralPath (Join-Path $tree 'src\new.txt') -ErrorAction SilentlyContinue
            Invoke-Fixture @('push', '-q', '-f', 'origin', "${a}:refs/heads/main") | Out-Null
        }
    }

    Test-Case 'all five steps in one real run' {
        $answers = $notPushed + $notUploaded + $oldPage + (Get-ServiceAnswers 'rev-a') + $base
        $run = Invoke-Real $answers @('-Step', 'Cloud,Docker,Installer,Website,Main')
        Assert-Passed $run
        Assert-Holds $run.Text 'Done: Cloud, Docker, Installer, Website, Main'
        Assert-Holds (Invoke-Fixture @('ls-remote', 'origin', 'refs/heads/main')) $b
        Assert-Pasteable $run.Text
        Invoke-Fixture @('push', '-q', '-f', 'origin', "${a}:refs/heads/main") | Out-Null
    }

    # ---------------------------------------------------------------------------------------- real runs: build
    $java = Join-Path $tree 'src\App.java'

    Test-Case 'build: records the commit and SHA-256 of the setup and labels the image' {
        Remove-Item -LiteralPath "$setupFile.record"
        $run = Invoke-Real $base @('-SkipTests', '-SkipWebsite') 'release-build.ps1'
        Assert-Passed $run
        Assert-Holds $run.Calls 'installer\build.ps1', "org.opencontainers.image.revision=$b"
        $record = Read-SetupRecord $setupFile
        Assert-True ($record.Commit -eq $b -and $record.Sha256 -eq $sha) "record: $($record.Commit) $($record.Sha256)"
    }

    Test-Case 'build: a tree that changes under it gets no record, and its image loses the release tags' {
        $original = [IO.File]::ReadAllText($java)
        try {
            Remove-Item -LiteralPath "$setupFile.record"
            [IO.File]::WriteAllText($breakFlag, '')
            $run = Invoke-Real $base @('-SkipTests', '-SkipWebsite') 'release-build.ps1'
            Assert-Refused $run 'uncommitted or untracked files' 'docker build'
            Assert-True (-not (Test-Path -LiteralPath "$setupFile.record")) 'a record was written'
            Remove-Item -LiteralPath $breakFlag
            [IO.File]::WriteAllText($java, $original)
            $answers = @(New-Answer 'docker build' -Touch (Join-Path $tree 'src\late.txt')) + $base
            $run = Invoke-Real $answers @('-SkipTests', '-SkipSetup', '-SkipWebsite') 'release-build.ps1'
            Assert-True ($run.Code -ne 0) 'exit 0'
            Assert-Holds $run.Calls 'docker image rm connctedkart/promptbackup:9.9.9 connctedkart/promptbackup:latest'
        } finally {
            Remove-Item -LiteralPath $breakFlag, (Join-Path $tree 'src\late.txt') -ErrorAction SilentlyContinue
            [IO.File]::WriteAllText($java, $original)
            Set-Record
        }
    }

    Test-Case 'build: refused before anything is built without the containerd image store' {
        $answers = @(New-Answer 'docker info --format {{.DriverStatus}}' '[[Backing Filesystem extfs]]') + $base
        $run = Invoke-Real $answers @('-SkipTests', '-SkipWebsite') 'release-build.ps1'
        Assert-Refused $run 'containerd' 'installer\build.ps1', 'docker build', 'mvn '
    }

    # ---------------------------------------------------------------------------------------- the functions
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
        $only = ConvertFrom-CloudService '{"status":{"traffic":[{"revisionName":"r","percent":40},{"revisionName":"s","percent":60}]}}'
        Assert-True ($only.Revision -eq 's' -and $only.Percent -eq 60 -and -not $only.Invited) 'traffic only'
        Assert-Throws { ConvertFrom-CloudService 'a@example.invalid is not JSON' } 'could not read the running service*'
    }

    Test-Case 'the image tag of a revision, from its reference or from its digest' {
        $list = '[{"tags":["aaaaaaa"],"version":"sha256:11"},{"tags":"bbbbbbb, ccccccc","version":"sha256:22"}]'
        Assert-True ((@(Get-ImageTags 'host/repo/cloud@sha256:11' $list) -join ',') -eq 'aaaaaaa') 'digest'
        Assert-True ((@(Get-ImageTags 'host/repo/cloud@sha256:22' $list) -join ',') -eq 'bbbbbbb,ccccccc') 'two tags'
        Assert-True (-not @(Get-ImageTags 'host/repo/cloud@sha256:33' $list).Count) 'unknown digest'
        Assert-True ((@(Get-ImageTags 'host/repo/cloud:ddddddd' '[]') -join ',') -eq 'ddddddd') 'tag'
    }

    Test-Case 'bucket and Docker Hub answers, sizes and checksums' {
        $list = '[{"md5_hash":"one","name":"releases/a.exe","size":1},{"md5_hash":"two","name":"releases/b.exe","size":2}]'
        $object = Find-BucketObject $list 'releases/b.exe'
        Assert-True ($object.Size -eq 2 -and $object.Md5Base64 -eq 'two') 'object'
        Assert-True ($null -eq (Find-BucketObject $list 'releases/c.exe')) 'absent'
        Assert-True ($null -eq (Find-BucketObject '[]' 'releases/c.exe')) 'empty'
        $read = ConvertFrom-HubManifest $manifest.Replace(']}', ',{"platform":{"os":"unknown","architecture":"unknown"}}]}')
        Assert-True ($read.Digest -eq 'sha256:1' -and ($read.Platforms -join ',') -eq 'linux/amd64,linux/arm64') 'manifest'
        $config = '{"config":{"Labels":{"org.opencontainers.image.version":"1.2.3"}}}'
        Assert-True ((Get-HubImageVersion "{`"linux/amd64`":$config,`"linux/arm64`":$config}") -eq '1.2.3') 'two platforms'
        Assert-True ((Get-HubImageVersion $config) -eq '1.2.3') 'one platform'
        $digests = Get-FileDigests $setupFile
        Assert-True ($digests.Size -eq 3 -and $digests.Sha256 -eq $sha -and $digests.Md5Base64 -eq $md5) 'digests'
    }
} finally {
    Remove-Item -Recurse -Force -LiteralPath $tmp -ErrorAction SilentlyContinue
}

"$passed passed, $failed failed"
if ($failed) { exit 1 }
exit 0
