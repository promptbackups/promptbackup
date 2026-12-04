<#
.SYNOPSIS
    Builds installer\dist\PromptBackup-Setup-<version>.exe: the app plus everything it needs on a PC that has nothing.

.DESCRIPTION
    1. mvn package (skip with -SkipBuild) -> target\prompt-store-*.war
    2. Collects the pinned third-party parts (components.json; downloads cached in installer\.cache, every file
       checked against its SHA-256): Temurin JRE 21, PostgreSQL 17 server binaries (from Maven Central). The service
       host, service\PromptBackup.exe, is compiled from installer\service with the C# compiler that comes with Windows.
    3. Assembles installer\build\payload: jre\, pgsql\ (plus the C++ runtime DLLs it needs, taken from the JRE),
       prompt-store.war, service\PromptBackup.exe, scripts\, chrome-extension\, icon, LICENSE.txt, notices, licenses\
       (the build stops when a bundled library's license text or copyright notice is missing).
    4. Compiles PromptBackup.iss with Inno Setup 6 (ISCC.exe). Without Inno Setup it stops after step 3
       (-PayloadOnly does that on purpose).
    With -CertThumbprint every file of ours that Windows runs is signed (signtool, SHA-256, RFC 3161 timestamp):
    service\PromptBackup.exe (the service host) before step 4, the setup and the uninstaller by ISCC. Everything else in the
    payload is already signed by its maker (Eclipse Adoptium, EnterpriseDB, Microsoft); PowerShell scripts need no
    signature for Smart App Control.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File installer\build.ps1
    powershell -ExecutionPolicy Bypass -File installer\build.ps1 -SkipBuild -PayloadOnly
    # a release: the certificate's SHA-1 thumbprint (certmgr.msc > Personal > Certificates, or the token's tool)
    powershell -ExecutionPolicy Bypass -File installer\build.ps1 -Release -CertThumbprint 0123...ABCD
#>
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [switch]$PayloadOnly,
    [string]$Version = '',
    # shown as the publisher in Settings > Apps; default: the code-signing certificate's name, else PromptBackup
    [string]$Publisher = '',
    # a release build: stops unless the notices have no [PLACEHOLDERS] left and the files are signed
    [switch]$Release,
    # code signing: SHA-1 thumbprint of a code-signing certificate in CurrentUser\My or LocalMachine\My (a USB token's
    # or a CA cloud signer's certificate appears there once its software is installed)
    [string]$CertThumbprint = '',
    [string]$TimestampUrl = 'http://timestamp.digicert.com',
    # signtool.exe; by default the newest one from the Windows SDK
    [string]$SignTool = ''
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue' # Invoke-WebRequest is very slow with the progress bar
$here = $PSScriptRoot
$root = Split-Path $here -Parent
$cache = Join-Path $here '.cache'
$build = Join-Path $here 'build'
$payload = Join-Path $build 'payload'
$components = Get-Content (Join-Path $here 'components.json') -Raw | ConvertFrom-Json
# Windows' own bsdtar (reads zip and .txz); a GNU tar from Git on the PATH would read "C:" as a remote host
$tar = Join-Path $env:SystemRoot 'System32\tar.exe'

function Invoke-Checked([string]$What, [scriptblock]$Command) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $Command 2>&1 | ForEach-Object { "$_" } | Out-Host
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    if ($code -ne 0) { throw "$What failed (exit $code)" }
}

function Get-Verified([string]$Url, [string]$Sha256, [string]$FileName) {
    New-Item -ItemType Directory -Force -Path $cache | Out-Null
    $file = Join-Path $cache $FileName
    if (-not (Test-Path $file)) {
        Write-Host "Downloading $Url"
        Invoke-WebRequest -Uri $Url -OutFile "$file.part" -UseBasicParsing
        Move-Item "$file.part" $file -Force
    }
    $hash = (Get-FileHash $file -Algorithm SHA256).Hash
    if ($hash -ne $Sha256.ToUpper()) {
        Remove-Item $file -Force
        throw "Checksum mismatch for $FileName ($hash, expected $Sha256) - deleted, not used"
    }
    return $file
}

# ---------------------------------------------------------------------------------------------- 0. signing
$signing = [bool]$CertThumbprint
if ($Release -and -not $signing) { throw '-Release needs -CertThumbprint: a build to sell must be signed' }
if ($signing) {
    $CertThumbprint = ($CertThumbprint -replace '[^0-9A-Fa-f]', '').ToUpper()
    $cert = Get-ChildItem Cert:\CurrentUser\My, Cert:\LocalMachine\My |
        Where-Object Thumbprint -eq $CertThumbprint | Select-Object -First 1
    if (-not $cert) { throw "No certificate with thumbprint $CertThumbprint in CurrentUser\My or LocalMachine\My" }
    if (@($cert.EnhancedKeyUsageList | Where-Object ObjectId -eq '1.3.6.1.5.5.7.3.3').Count -eq 0) {
        throw "Certificate $CertThumbprint ($($cert.Subject)) is not a code-signing certificate"
    }
    if ($cert.NotAfter -lt (Get-Date)) { throw "Certificate $CertThumbprint expired on $($cert.NotAfter)" }
    # signtool looks in the current user's store unless told /sm (machine store)
    $storeArgs = @(if ($cert.PSParentPath -like '*LocalMachine*') { '/sm' })
    if (-not $Publisher) { $Publisher = $cert.GetNameInfo([Security.Cryptography.X509Certificates.X509NameType]::SimpleName, $false) }
    if ($SignTool) {
        if (-not (Test-Path $SignTool)) { throw "No signtool at $SignTool" }
        $signtoolPath = (Resolve-Path $SignTool).Path
    } else {
        $signtoolPath = @(
            (Get-Command signtool.exe -ErrorAction SilentlyContinue).Source
            Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
                Sort-Object FullName -Descending | Select-Object -ExpandProperty FullName
            "${env:ProgramFiles(x86)}\Windows Kits\10\App Certification Kit\signtool.exe"
        ) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
        if (-not $signtoolPath) {
            throw 'signtool.exe not found: install the Windows SDK with "Signing Tools for Desktop Apps", or pass -SignTool <path>'
        }
    }
    Write-Host "== Signing with $($cert.Subject) ($CertThumbprint), timestamps from $TimestampUrl"
}
if (-not $Publisher) { $Publisher = 'PromptBackup' }

function Assert-Signed([string]$File) {
    $signature = Get-AuthenticodeSignature $File
    if (-not $signature.SignerCertificate -or $signature.SignerCertificate.Thumbprint -ne $CertThumbprint) {
        throw "$File is not signed with $CertThumbprint ($($signature.Status))"
    }
    if (-not $signature.TimeStamperCertificate) { throw "$File is signed but has no timestamp" }
}

function Invoke-Sign([string]$File) {
    $signArgs = @('sign', '/sha1', $CertThumbprint) + $storeArgs +
        @('/fd', 'sha256', '/tr', $TimestampUrl, '/td', 'sha256', '/d', 'PromptBackup', $File)
    Invoke-Checked "signtool $([IO.Path]::GetFileName($File))" { & $signtoolPath @signArgs }
    Assert-Signed $File
}

# ---------------------------------------------------------------------------------------------- 1. the app
Push-Location $root
try {
    if (-not $SkipBuild) {
        Write-Host '== mvn package (release profile)'
        # clean: no class compiled with full debug info by an earlier dev build may end up in the war
        Invoke-Checked 'mvn package' { mvn -q -Prelease clean package -DskipTests }
    }
    $war = Get-ChildItem (Join-Path $root 'target') -Filter 'prompt-store-*.war' | Sort-Object LastWriteTime | Select-Object -Last 1
    if (-not $war) { throw 'No target\prompt-store-*.war - build the app first (mvn package)' }
    if (-not $Version) {
        $Version = ([xml](Get-Content (Join-Path $root 'pom.xml') -Raw)).project.version -replace '-SNAPSHOT$', ''
    }
} finally {
    Pop-Location
}
Write-Host "== PromptBackup $Version from $($war.Name)"

# ---------------------------------------------------------------------------------------------- 2-3. payload
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force -Path $payload, (Join-Path $payload 'service') | Out-Null

Write-Host "== Java runtime: $($components.jre.name) $($components.jre.version)"
$jreZip = Get-Verified $components.jre.url $components.jre.sha256 "jre-$($components.jre.version).zip"
$unpack = Join-Path $build 'unpack'
Expand-Archive -Path $jreZip -DestinationPath $unpack -Force
$jreRoot = Get-ChildItem $unpack -Directory | Select-Object -First 1
Move-Item $jreRoot.FullName (Join-Path $payload 'jre')

Write-Host "== PostgreSQL: $($components.postgresql.maven)"
$pgJar = Join-Path $cache "postgresql-$($components.postgresql.version).jar"
if (-not (Test-Path $pgJar)) {
    # Maven checks Maven Central's checksums on download; the SHA-256 below pins the exact file
    Invoke-Checked 'mvn dependency:copy' { mvn -q dependency:copy "-Dartifact=$($components.postgresql.maven)" "-DoutputDirectory=$cache" '-Dmdep.stripVersion=false' }
    $copied = Get-ChildItem $cache -Filter 'embedded-postgres-binaries-windows-amd64-*.jar' | Select-Object -First 1
    Move-Item $copied.FullName $pgJar -Force
}
if ((Get-FileHash $pgJar -Algorithm SHA256).Hash -ne $components.postgresql.sha256.ToUpper()) {
    Remove-Item $pgJar -Force
    throw 'Checksum mismatch for the PostgreSQL binaries - deleted, not used'
}
$pgUnpack = Join-Path $build 'pg'
New-Item -ItemType Directory -Force -Path $pgUnpack, (Join-Path $payload 'pgsql') | Out-Null
Invoke-Checked 'unzip PostgreSQL jar' { & $tar -xf $pgJar -C $pgUnpack }
$txz = Get-ChildItem $pgUnpack -Filter '*.txz' | Select-Object -First 1
Invoke-Checked 'untar PostgreSQL' { & $tar -xJf $txz.FullName -C (Join-Path $payload 'pgsql') }
$pgBin = Join-Path $payload 'pgsql\bin'
# pgAdmin's GUI libraries and a test plug-in come along in the EDB build; the server needs neither
Get-ChildItem $pgBin -Filter 'wx*.dll' | Remove-Item -Force
Remove-Item (Join-Path $pgBin 'testplug.dll') -Force -ErrorAction SilentlyContinue
# PostgreSQL needs the Visual C++ runtime, which a fresh Windows may lack: use the JRE's app-local copies
foreach ($dll in 'vcruntime140.dll', 'vcruntime140_1.dll', 'msvcp140.dll') {
    $source = Join-Path $payload "jre\bin\$dll"
    if (-not (Test-Path $source)) { throw "The JRE has no $dll to give PostgreSQL" }
    Copy-Item $source $pgBin
}

Write-Host '== Service host: service\PromptBackup.exe from installer\service\PromptBackupService.cs'
# the .NET Framework 4.8 that comes with Windows 10 and 11 brings its C# compiler (C# 5): no SDK to install
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path $csc)) { throw "The C# compiler that comes with Windows is missing ($csc): install the .NET Framework 4.8" }
$numeric = if ($Version -match '^(\d+)\.(\d+)\.(\d+)') { "$($Matches[1]).$($Matches[2]).$($Matches[3]).0" } else { '0.0.0.0' }
$hostVersion = Join-Path $build 'ServiceHostVersion.cs'
[IO.File]::WriteAllLines($hostVersion, [string[]]@(
    "[assembly: System.Reflection.AssemblyVersion(`"$numeric`")]",
    "[assembly: System.Reflection.AssemblyFileVersion(`"$numeric`")]",
    "[assembly: System.Reflection.AssemblyInformationalVersion(`"$Version`")]"))
$serviceHost = Join-Path $payload 'service\PromptBackup.exe'
Invoke-Checked 'csc (service host)' {
    & $csc /nologo /target:exe /optimize+ /warnaserror+ "/out:$serviceHost" /reference:System.ServiceProcess.dll `
        /reference:System.Xml.Linq.dll (Join-Path $here 'service\PromptBackupService.cs') $hostVersion
}
# ours, so it is signed with the project's certificate like the setup (the Microsoft Store wants every program signed)
if ($signing) { Invoke-Sign $serviceHost }

Write-Host '== app, scripts, Chrome extension, icon, notices'
Copy-Item $war.FullName (Join-Path $payload 'prompt-store.war')
Copy-Item (Join-Path $here 'scripts') (Join-Path $payload 'scripts') -Recurse
$extension = Join-Path $payload 'chrome-extension'
Copy-Item (Join-Path $root 'chrome-extension') $extension -Recurse
# only what Chrome runs: no tests, developer notes or key file
Remove-Item -Recurse -Force (Join-Path $extension 'test'), (Join-Path $extension '.extension-key.json'),
    (Join-Path $extension 'README.md') -ErrorAction SilentlyContinue
Copy-Item (Join-Path $here 'THIRD-PARTY-NOTICES.txt') $payload
Copy-Item (Join-Path $root 'LICENSE') (Join-Path $payload 'LICENSE.txt') # the GNU GPL v3, also the setup's license page
# Details still to fill in are [PLACEHOLDERS]: a warning while developing, an error for -Release.
$placeholders = foreach ($doc in 'THIRD-PARTY-NOTICES.txt') {
    [regex]::Matches([IO.File]::ReadAllText((Join-Path $here $doc)), '\[[A-Z][A-Z ]{2,}\]') |
        ForEach-Object { "$doc $($_.Value)" }
}
$placeholders = @($placeholders | Select-Object -Unique)
if ($placeholders.Count) {
    $text = "Fill in before a release: $($placeholders -join ', ')"
    if ($Release) { throw $text }
    Write-Warning $text
}

Write-Host '== licenses'
# Every library in the war with its license; fails on a license that is not allowed (pom.xml, license-maven-plugin).
Push-Location $root
try {
    Invoke-Checked 'mvn license:add-third-party' { mvn -q license:add-third-party }
} finally {
    Pop-Location
}
$licenses = Join-Path $payload 'licenses'
Copy-Item (Join-Path $here 'licenses') $licenses -Recurse
$javaLicenses = Join-Path $licenses 'java'
New-Item -ItemType Directory -Force -Path $javaLicenses | Out-Null
$thirdParty = Join-Path $root 'target\licenses\THIRD-PARTY.txt'
Copy-Item $thirdParty $javaLicenses
# "artifactId-version" -> its licenses, from lines like "  (Apache-2.0) Name (group:artifact:version - url)"
$licensesOf = @{}
foreach ($line in [IO.File]::ReadAllLines($thirdParty)) {
    if ($line -match '^\s*((?:\([^)]+\)\s)+).*\(([^\s():]+):([^\s():]+):([^\s()]+) - [^)]*\)\s*$') {
        $licensesOf["$($Matches[3])-$($Matches[4])"] = @([regex]::Matches($Matches[1], '\(([^)]+)\)') | ForEach-Object { $_.Groups[1].Value })
    }
}
# Libraries that ship no license file in their jar, under a license that needs their copyright notice: the notice is
# kept in installer\licenses\components (file name prefix per artifact).
$componentNotices = @{
    'antlr-runtime' = 'ANTLR3-'; 'antlr4-runtime' = 'ANTLR4-'; 'ST4' = 'StringTemplate4-'; 'jtokkit' = 'JTokkit-'
    'mcp' = 'MCP-Java-SDK-'; 'mcp-core' = 'MCP-Java-SDK-'; 'mcp-json-jackson3' = 'MCP-Java-SDK-'
    'webjars-locator-lite' = 'webjars-locator-lite-'
}
# licenses whose standard text (installer\licenses\texts) is all a binary redistribution needs
$textOnly = 'Apache-2.0', 'EPL-2.0', 'MIT-0', 'OFL-1.1', 'CC0-1.0'
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$problems = New-Object System.Collections.Generic.List[string]
$warZip = [IO.Compression.ZipFile]::OpenRead($war.FullName)
try {
    foreach ($entry in @($warZip.Entries | Where-Object { $_.FullName -match '^WEB-INF/lib(-provided)?/[^/]+\.jar$' })) {
        $name = [IO.Path]::GetFileNameWithoutExtension($entry.Name)
        $buffer = New-Object IO.MemoryStream
        $stream = $entry.Open()
        try { $stream.CopyTo($buffer) } finally { $stream.Dispose() }
        $buffer.Position = 0
        $jar = New-Object IO.Compression.ZipArchive($buffer)
        $shipped = 0
        try {
            foreach ($file in @($jar.Entries | Where-Object { $_.Name -and $_.FullName -match '(?i)(^|/)(licen[cs]e|notice|copying)([._-][^/]*)?$' -and $_.Name -notmatch '\.(class|java)$' })) {
                $dir = Join-Path $javaLicenses $name
                New-Item -ItemType Directory -Force -Path $dir | Out-Null
                [IO.Compression.ZipFileExtensions]::ExtractToFile($file, (Join-Path $dir ($file.FullName -replace '/', '_')), $true)
                $shipped++
            }
        } finally {
            $jar.Dispose()
        }
        if ($shipped) { continue }
        $known = $licensesOf[$name]
        if (-not $known) {
            $problems.Add("$($entry.Name): not in THIRD-PARTY.txt and ships no license file")
        } elseif (-not @($known | Where-Object { $textOnly -contains $_ })) {
            $artifact = $name -replace '-\d[^-]*$', ''
            $prefix = $componentNotices[$artifact]
            if (-not $prefix -or -not (Get-ChildItem (Join-Path $here 'licenses\components') -Filter "$prefix*")) {
                $problems.Add("$($entry.Name) ($($known -join ' / ')): add its LICENSE (with the copyright line) to installer\licenses\components and map it in build.ps1")
            }
        }
    }
} finally {
    $warZip.Dispose()
}
if ($problems.Count) { throw "Third-party notices incomplete:`n  " + ($problems -join "`n  ") }
Write-Host ("  {0} library folders with their own LICENSE/NOTICE files" -f @(Get-ChildItem $javaLicenses -Directory).Count)

# Windows icon from the extension's PNGs (an .ico may hold PNG images directly)
$sizes = @(16, 32, 48, 128)
$images = New-Object 'System.Collections.Generic.List[byte[]]'
foreach ($s in $sizes) { $images.Add([IO.File]::ReadAllBytes((Join-Path $root "chrome-extension\icons\icon$s.png"))) }
$ico = New-Object IO.MemoryStream
$writer = New-Object IO.BinaryWriter $ico
$writer.Write([uint16]0); $writer.Write([uint16]1); $writer.Write([uint16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $writer.Write([byte]$sizes[$i]); $writer.Write([byte]$sizes[$i]); $writer.Write([byte]0); $writer.Write([byte]0)
    $writer.Write([uint16]1); $writer.Write([uint16]32); $writer.Write([uint32]$images[$i].Length); $writer.Write([uint32]$offset)
    $offset += $images[$i].Length
}
foreach ($image in $images) { $writer.Write($image) }
$writer.Flush()
[IO.File]::WriteAllBytes((Join-Path $payload 'PromptBackup.ico'), $ico.ToArray())

Remove-Item -Recurse -Force $unpack, $pgUnpack
# No project source in what ships: the app as compiled classes, nothing from the repository but what runs. (The
# PowerShell scripts and the database migrations run as text; the Chrome extension is JavaScript.)
$leaks = New-Object System.Collections.Generic.List[string]
$ours = 'chrome-extension', 'scripts', 'service' | ForEach-Object { Join-Path $payload $_ }
foreach ($file in Get-ChildItem $ours -Recurse -File) {
    $relative = $file.FullName.Substring($payload.Length + 1)
    if ($file.Name -match '(?i)\.(java|kt|ts|map|mjs|md|xml|py|bak|orig)$|^\.|^readme|^pom\.' -or $relative -match '(?i)\\tests?\\') {
        $leaks.Add($relative)
    }
}
foreach ($file in Get-ChildItem $payload -File) {
    if ($file.Name -notin 'prompt-store.war', 'PromptBackup.ico', 'LICENSE.txt', 'THIRD-PARTY-NOTICES.txt') { $leaks.Add($file.Name) }
}
$warZip = [IO.Compression.ZipFile]::OpenRead((Join-Path $payload 'prompt-store.war'))
try {
    foreach ($entry in $warZip.Entries) {
        # application-k8s.properties: the developer's cluster database (pom.xml release profile leaves it out)
        if ($entry.FullName -match '(?i)^META-INF/maven/|\.(java|kt|ts|map)$|(^|/)(pom\.xml|\.env|readme[^/]*|application-k8s\.properties)$') {
            $leaks.Add("prompt-store.war!$($entry.FullName)")
        }
    }
} finally {
    $warZip.Dispose()
}
if ($leaks.Count) {
    throw "Source or build files would ship (remove them, or build without -SkipBuild):`n  " + ($leaks -join "`n  ")
}

# The Microsoft Store takes a setup only when every program file in it has a valid signature of its own (policy
# 10.2.9): ours are signed above, the JRE's, PostgreSQL's and the runtime DLLs by their makers.
. (Join-Path $here 'signatures.ps1')
if ($Release) {
    $unsigned = @(Find-UnsignedFiles $payload)
    if ($unsigned.Count) {
        throw "Program files without a valid signature of their own (the Microsoft Store would refuse the setup):`n  " +
            (($unsigned | ForEach-Object { "$($_.Path) ($($_.Status))" }) -join "`n  ")
    }
    Write-Host '== Every program file in the payload is signed'
}

$size = (Get-ChildItem $payload -Recurse -File | Measure-Object Length -Sum).Sum
Write-Host ("Payload ready: {0} ({1:N0} MB)" -f $payload, ($size / 1MB))
if ($PayloadOnly) { exit 0 }

# ---------------------------------------------------------------------------------------------- 4. setup.exe
$iscc = @(
    (Get-Command ISCC.exe -ErrorAction SilentlyContinue).Source,
    "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
    "$env:ProgramFiles\Inno Setup 6\ISCC.exe",
    "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe"
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $iscc) {
    throw 'Inno Setup 6 (ISCC.exe) not found. Install it (https://jrsoftware.org/isinfo.php, or: winget install JRSoftware.InnoSetup) and run this again with -SkipBuild.'
}
Write-Host "== Inno Setup: $iscc"
$isccArgs = @('/Q', "/DAppVersion=$Version", "/DAppPublisher=$Publisher", "/DPayload=$payload")
if ($signing) {
    # ISCC signs the uninstaller while compiling and the setup at the end ($q = a quote, $f = the quoted file name)
    $isccArgs += "/Ssigntool=`$q$signtoolPath`$q sign /sha1 $CertThumbprint $($storeArgs -join ' ') /fd sha256 /tr $TimestampUrl /td sha256 /d PromptBackup `$f"
    $isccArgs += '/DSign'
}
Invoke-Checked 'ISCC' { & $iscc @isccArgs (Join-Path $here 'PromptBackup.iss') }
$setup = Join-Path $here "dist\PromptBackup-Setup-$Version.exe"
if ($signing) { Assert-Signed $setup }
Write-Host ("Built {0} ({1:N0} MB)" -f $setup, ((Get-Item $setup).Length / 1MB)) -ForegroundColor Green
