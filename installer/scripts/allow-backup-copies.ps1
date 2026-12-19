<#
.SYNOPSIS
    "PromptBackup - Allow backup copies" in the Start menu: lets the PromptBackup service write its backup copies to
    the folder chosen in Backup & restore > Also keep a copy in..., and to no other folder.

.DESCRIPTION
    The service runs as NT AUTHORITY\LocalService, which can't write to a person's own folders (such as a folder that
    OneDrive syncs). This asks PromptBackup on this computer which folder was chosen, checks it (a folder of its own on
    a drive of this PC: not a whole drive, not where Windows or programs keep their files, not a user folder as a whole,
    not a link to somewhere else), asks the person, then starts itself again with administrator rights (Windows asks for
    permission) with -Grant, which checks the folder again and gives LocalService "Modify" on that folder and what is in
    it: icacls <folder> /grant *S-1-5-19:(OI)(CI)M. Nothing else changes. Then PromptBackup is asked to copy the newest
    backup at once, and a message box says how it went.
    The installer checks dot-source this file for its functions (installer\test\installer-scripts.tests.ps1).

    powershell -ExecutionPolicy Bypass -File allow-backup-copies.ps1 [-Server http://localhost:18080]
#>
param(
    # PromptBackup's address; anything but this computer is refused
    [string]$Server = 'http://localhost:18080',
    # the run with administrator rights that gives the access (started by this script, never by the Start menu)
    [switch]$Grant,
    # with -Grant: the folder, as UTF-16 in base64, so no quoting can change it on the way
    [string]$FolderBase64 = ''
)

# The well-known SID of NT AUTHORITY\LocalService, the account both PromptBackup services run as (setup-services.ps1).
$script:LocalServiceSid = 'S-1-5-19'

# PromptBackup's address with 127.0.0.1 for its host; $null when it names another computer or isn't plain http.
function Get-LoopbackServer([string]$Server) {
    try { $uri = [Uri]$Server.Trim() } catch { return $null }
    if (-not $uri.IsAbsoluteUri -or $uri.Scheme -ne 'http') { return $null }
    $ip = $null
    if ($uri.DnsSafeHost -ne 'localhost' -and -not ([Net.IPAddress]::TryParse($uri.DnsSafeHost, [ref]$ip) -and
            [Net.IPAddress]::IsLoopback($ip))) { return $null }
    return "http://127.0.0.1:$($uri.Port)"
}

# One request to PromptBackup on this computer, never through a proxy: @{ Status; Text }, Status 0 when it can't be reached.
function Invoke-AppRequest([string]$Method, [string]$Url, [int]$TimeoutSeconds = 600) {
    $request = [Net.HttpWebRequest]::Create($Url)
    $request.Method = $Method
    $request.Proxy = $null
    $request.KeepAlive = $false
    $request.Timeout = $TimeoutSeconds * 1000
    $request.ReadWriteTimeout = $TimeoutSeconds * 1000
    $response = $null
    try {
        if ($Method -ne 'GET') {
            $request.ContentLength = 0
            $request.GetRequestStream().Dispose()
        }
        $response = $request.GetResponse()
    } catch {
        $e = $_.Exception
        while ($e -and -not ($e -is [Net.WebException])) { $e = $e.InnerException }
        if ($e -and $e.Response) { $response = $e.Response } else { return @{ Status = 0; Text = $_.Exception.Message } }
    }
    try {
        $reader = New-Object IO.StreamReader($response.GetResponseStream(), [Text.Encoding]::UTF8)
        return @{ Status = [int]$response.StatusCode; Text = $reader.ReadToEnd() }
    } finally { $response.Close() }
}

# Folders (with everything in them) where Windows and installed programs keep their files: never given away.
function Get-ProtectedFolders {
    $folders = @([Environment]::GetFolderPath('Windows'), [Environment]::GetFolderPath('ProgramFiles'),
        [Environment]::GetFolderPath('ProgramFilesX86'), $env:ProgramW6432,
        [Environment]::GetFolderPath('CommonApplicationData'))
    return @($folders | Where-Object { $_ } | ForEach-Object { $_.TrimEnd('\') } | Select-Object -Unique)
}

# The folder that holds every user's folder (C:\Users).
function Get-ProfilesFolder {
    try {
        $list = Get-ItemProperty -LiteralPath 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList' -ErrorAction Stop
        if ($list.ProfilesDirectory) { return [Environment]::ExpandEnvironmentVariables($list.ProfilesDirectory).TrimEnd('\') }
    } catch { }
    return (Split-Path ([Environment]::GetFolderPath('UserProfile')) -Parent).TrimEnd('\')
}

# The folders programs are started from (PATH, the computer's and this user's): never given away, nor what holds them.
function Get-PathFolders {
    $entries = @([Environment]::GetEnvironmentVariable('Path', 'Machine'), [Environment]::GetEnvironmentVariable('Path', 'User')) -join ';'
    return @($entries.Split(';') | ForEach-Object { [Environment]::ExpandEnvironmentVariables($_.Trim().Trim('"')) } |
            Where-Object { $_ -match '^[A-Za-z]:\\' } | ForEach-Object {
                try { [IO.Path]::GetFullPath($_).TrimEnd('\') } catch { }
            } | Select-Object -Unique)
}

# True when $Path is $Folder or inside it (case does not matter, as on Windows).
function Test-Within([string]$Path, [string]$Folder) {
    return ($Path.TrimEnd('\') + '\').StartsWith($Folder.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)
}

# Why nothing may be given away in this folder (a full path, no trailing backslash); '' when it may.
function Get-ProtectedReason([string]$Folder, [string[]]$Protected, [string]$ProfilesDir, [string[]]$PathFolders) {
    foreach ($p in $Protected) {
        if ($p -and (Test-Within $Folder $p)) { return 'Windows and installed programs keep their files there' }
    }
    if ($ProfilesDir -and (Test-Within $Folder $ProfilesDir)) {
        $inside = @($Folder.Substring($ProfilesDir.TrimEnd('\').Length).Split('\') | Where-Object { $_ })
        if ($inside.Count -lt 2) { return 'it is a whole user folder: choose a folder inside it' }
        if ($inside[1] -eq 'AppData') { return 'programs keep their settings there (AppData)' }
    }
    foreach ($p in $PathFolders) {
        if ($p -and ((Test-Within $Folder $p) -or (Test-Within $p $Folder))) {
            return 'programs are started from there (it is on the PATH)'
        }
    }
    return ''
}

<#
    Checks the folder the service would be allowed to write to: @{ Ok; Folder (its real, full path); Reason }.
    It must be a folder of its own on a drive of this PC (written with its drive letter: no network folder), exist,
    not be a whole drive, contain no link to another place (a junction or symbolic link), and not be (or hold, or be in)
    a folder that Windows, programs or another user needs. Short names (PROGRA~1) are checked by their full names.
#>
function Test-CopyFolder([string]$Folder, [string[]]$Protected = (Get-ProtectedFolders),
        [string]$ProfilesDir = (Get-ProfilesFolder), [string[]]$PathFolders = (Get-PathFolders)) {
    $refuse = { param($reason) @{ Ok = $false; Folder = $Folder; Reason = $reason } }
    if (-not $Folder -or -not $Folder.Trim()) { return & $refuse 'no folder was given' }
    $text = $Folder.Trim() -replace '/', '\'
    if ($text -match '[\x00-\x1F"*?<>|]' -or $text.IndexOf(':', 2) -ge 0) {
        return & $refuse 'its name has characters Windows doesn''t allow in folder names'
    }
    if ($text -notmatch '^[A-Za-z]:\\') { return & $refuse 'type it with its drive letter, for example E:\PromptBackup' }
    $segments = @($text.Substring(3).Split('\') | Where-Object { $_ })
    if ($segments -contains '.' -or $segments -contains '..') { return & $refuse 'type it without . or .. in it' }
    if (-not $segments.Count) { return & $refuse 'it is a whole drive: choose a folder on it, for example E:\PromptBackup' }
    $root = $text.Substring(0, 3).ToUpperInvariant()
    $full = $root + ($segments -join '\')
    $reason = Get-ProtectedReason $full $Protected $ProfilesDir $PathFolders
    if ($reason) { return & $refuse $reason }

    $drive = New-Object IO.DriveInfo $root
    if ($drive.DriveType -eq 'NoRootDirectory') { return & $refuse "there is no drive $($root.Substring(0, 2)) on this PC right now" }
    if ($drive.DriveType -ne 'Fixed' -and $drive.DriveType -ne 'Removable') {
        return & $refuse 'only folders on this PC''s own drives or on a USB drive can be allowed'
    }
    # the real path, part by part: a short name becomes its full name, and no part may lead somewhere else
    $dir = New-Object IO.DirectoryInfo $root
    foreach ($segment in $segments) {
        try { $found = @($dir.GetDirectories($segment)) } catch { $found = @() }
        if ($found.Count -ne 1) { return & $refuse 'there is no such folder on this PC right now' }
        $dir = $found[0]
        if ($dir.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            $kind = (Get-Item -LiteralPath $dir.FullName -Force).LinkType
            if ($kind -eq 'Junction' -or $kind -eq 'SymbolicLink') {
                return & $refuse 'it is a link to another folder: choose the folder it points to'
            }
        }
    }
    $real = $dir.FullName.TrimEnd('\')
    $reason = Get-ProtectedReason $real $Protected $ProfilesDir $PathFolders
    if ($reason) { return & $refuse $reason }
    return @{ Ok = $true; Folder = $real; Reason = '' }
}

# icacls' arguments: LocalService may change (M) this folder and what is in it, (OI)(CI) for files and folders made later.
function Get-GrantArguments([string]$Folder) {
    return @($Folder, '/grant', "*$($script:LocalServiceSid):(OI)(CI)M")
}

# True when the folder itself gives LocalService "Modify" for itself and everything in it.
function Test-ServiceMayWrite([string]$Folder) {
    $modify = [Security.AccessControl.FileSystemRights]::Modify
    $acl = Get-Acl -LiteralPath $Folder
    foreach ($rule in $acl.GetAccessRules($true, $false, [Security.Principal.SecurityIdentifier])) {
        if ($rule.IdentityReference.Value -eq $script:LocalServiceSid -and $rule.AccessControlType -eq 'Allow' -and
                ($rule.FileSystemRights -band $modify) -eq $modify -and
                ($rule.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ContainerInherit) -and
                ($rule.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ObjectInherit)) {
            return $true
        }
    }
    return $false
}

<#
    The run with administrator rights: checks the folder again and gives LocalService "Modify" on it, nothing else.
    @{ Code (0: given, 1: icacls failed, 2: refused); Text }.
#>
function Grant-CopyFolder([string]$Folder, [string[]]$Protected = (Get-ProtectedFolders),
        [string]$ProfilesDir = (Get-ProfilesFolder), [string[]]$PathFolders = (Get-PathFolders)) {
    $check = Test-CopyFolder -Folder $Folder -Protected $Protected -ProfilesDir $ProfilesDir -PathFolders $PathFolders
    if (-not $check.Ok) { return @{ Code = 2; Text = $check.Reason } }
    # icacls from Windows' own folder, never one found on the PATH
    $icacls = Join-Path ([Environment]::SystemDirectory) 'icacls.exe'
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = @(& $icacls @(Get-GrantArguments $check.Folder) 2>&1 | ForEach-Object { "$_" })
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $previous }
    if ($code -ne 0) { return @{ Code = 1; Text = "icacls failed (exit $code): $($output -join ' ')" } }
    if (-not (Test-ServiceMayWrite $check.Folder)) { return @{ Code = 1; Text = 'the access is not there after icacls' } }
    return @{ Code = 0; Text = "LocalService may now change $($check.Folder) and what is in it" }
}

function ConvertTo-FolderArgument([string]$Folder) {
    return [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($Folder))
}

function ConvertFrom-FolderArgument([string]$Value) {
    return [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($Value))
}

# The arguments of the run with administrator rights (Start-Process joins them with spaces).
function Get-ElevatedArguments([string]$Script, [string]$Folder) {
    return @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File',
        ('"' + $Script + '"'), '-Grant', '-FolderBase64', (ConvertTo-FolderArgument $Folder))
}

function Get-AllowQuestion([string]$Folder) {
    return "Let PromptBackup write its backup copies to this folder?`n`n$Folder`n`nWindows asks for your permission " +
        'next. PromptBackup gets access to this folder and what is in it, nothing else.'
}

# What the copy did once the folder was allowed (PromptBackup's answer to POST /api/backup/copies/sync).
function Format-CopyAfterAllow([hashtable]$Answer) {
    if ($Answer.Status -ne 200) { return 'PromptBackup makes the copy within a few minutes.' }
    try { $copies = $Answer.Text | ConvertFrom-Json } catch { return 'PromptBackup makes the copy within a few minutes.' }
    switch ($copies.problem) {
        'denied' {
            return 'But PromptBackup still can''t write there: something else blocks it, such as Controlled folder ' +
                'access in Windows Security.'
        }
        'missing' { return 'The folder isn''t there right now: the copy is made when it is back.' }
        'failed' { return "The copy didn't work yet ($($copies.problemDetail)). It is tried again in a few minutes." }
    }
    if ($copies.lastCopyAt) { return 'The newest backup was copied there and checked.' }
    return 'The first copy is made after the next backup.'
}

<#
    The Start-menu run: which folder, checked, the person's yes, the run with administrator rights ($Elevate: the folder
    in, its exit code out, $null when the person said no to Windows), then the copy. @{ Text; Icon } for the message box.
#>
function Invoke-AllowCopies([string]$Server, [scriptblock]$Confirm, [scriptblock]$Elevate, [hashtable]$Rules = @{}) {
    $app = Get-LoopbackServer $Server
    if (-not $app) { return @{ Text = 'PromptBackup - Allow backup copies works only with PromptBackup on this computer.'; Icon = 'Error' } }
    $answer = Invoke-AppRequest 'GET' "$app/api/backup/copies" -TimeoutSeconds 30
    if ($answer.Status -ne 200) {
        return @{ Text = 'PromptBackup isn''t running, so this can''t see which folder you chose. Start PromptBackup, ' +
            'then open PromptBackup - Allow backup copies again.'; Icon = 'Warning' }
    }
    try { $folder = ($answer.Text | ConvertFrom-Json).folder } catch { $folder = $null }
    if (-not $folder) {
        return @{ Text = 'Choose a folder first: in PromptBackup, open Backup & restore and type it under Also keep a ' +
            'copy in. Then open PromptBackup - Allow backup copies again.'; Icon = 'Information' }
    }
    $check = Test-CopyFolder -Folder $folder @Rules
    if (-not $check.Ok) {
        return @{ Text = "PromptBackup can't be allowed to write to $folder`: $($check.Reason). Choose another folder " +
            'in PromptBackup > Backup & restore.'; Icon = 'Warning' }
    }
    if (-not (& $Confirm (Get-AllowQuestion $check.Folder))) { return @{ Text = 'Nothing was changed.'; Icon = 'Information' } }
    $code = & $Elevate $check.Folder
    if ($null -eq $code) {
        return @{ Text = 'Nothing was changed: Windows didn''t get your permission.'; Icon = 'Information' }
    }
    if ($code -ne 0) {
        return @{ Text = "Windows didn't give PromptBackup access to $($check.Folder) (code $code). Nothing was changed."; Icon = 'Error' }
    }
    $copy = Format-CopyAfterAllow (Invoke-AppRequest 'POST' "$app/api/backup/copies/sync")
    return @{ Text = "Done: PromptBackup may now write to $($check.Folder), and only there.`n`n$copy"; Icon = 'Information' }
}

# Starts this script again with administrator rights (Windows asks): its exit code, $null when the person said no.
function Start-ElevatedGrant([string]$Script, [string]$Folder) {
    $powershell = Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\v1.0\powershell.exe'
    try {
        $process = Start-Process -FilePath $powershell -ArgumentList (Get-ElevatedArguments $Script $Folder) -Verb RunAs `
            -WindowStyle Hidden -Wait -PassThru -ErrorAction Stop
        return $process.ExitCode
    } catch {
        return $null
    }
}

function Show-AllowMessage([string]$Text, [string]$Icon, [string]$Buttons = 'OK') {
    Add-Type -AssemblyName System.Windows.Forms
    # an owner that stays on top: a message box from a hidden PowerShell could otherwise open behind other windows
    $owner = New-Object System.Windows.Forms.Form -Property @{ TopMost = $true; ShowInTaskbar = $false }
    try {
        return [System.Windows.Forms.MessageBox]::Show($owner, $Text, 'PromptBackup - Allow backup copies', $Buttons, $Icon)
    } finally { $owner.Dispose() }
}

if ($MyInvocation.InvocationName -eq '.') { return } # dot-sourced by the installer checks: the functions only

if ($Grant) {
    try { $folder = ConvertFrom-FolderArgument $FolderBase64 } catch { exit 2 }
    exit (Grant-CopyFolder $folder).Code
}

$self = $PSCommandPath
$result = Invoke-AllowCopies -Server $Server `
    -Confirm { param($question) (Show-AllowMessage $question 'Question' 'YesNo') -eq 'Yes' } `
    -Elevate { param($folder) Start-ElevatedGrant $self $folder }
[void](Show-AllowMessage $result.Text $result.Icon)
if ($result.Icon -eq 'Error') { exit 1 }
exit 0
