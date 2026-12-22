<#
.SYNOPSIS
    "PromptBackup - Allow backup copies" in the Start menu: lets the PromptBackup service write its backup copies to
    the folder chosen in Backup & restore > Also keep a copy in..., and to no other folder.

.DESCRIPTION
    The service runs as NT AUTHORITY\LocalService, which can't write to a person's own folders (such as a folder that
    OneDrive syncs). This asks PromptBackup on this computer which folder was chosen and checks it:
      - a folder of its own on a drive of this PC (no network drive, no drive letter that stands for another folder),
        not a whole drive, not where Windows or programs keep their files (on any drive: Program Files*, Recovery,
        inetpub, $Recycle.Bin, Config.Msi, ...), not a user folder as a whole, nor a known folder as a whole (Documents,
        Desktop, OneDrive, ...), not in AppData, a dot-folder (.ssh) or the Public and Default users' folders, not on the
        PATH, no link anywhere on the way, and no characters in its name that can't be seen;
      - what is in it: nothing, or only PromptBackup's own files (its backups, and the temp and write-test files it
        makes), none of them a link or a hard link, no folders.
    Then it asks the person and starts itself again with administrator rights (Windows asks for permission) with
    -Grant (and the person's own known folders and PATH, so that run checks against them, not only its own). That run
    checks everything again while it holds every folder on the way open (so none can be renamed or swapped for a
    link), compares the folder's final path, and gives PromptBackup's own service SID (NT SERVICE\PromptBackup,
    S-1-5-80-...; setup-services.ps1 turns it on) "Modify" on that folder and what is in it: one entry added to the
    permissions of the folder and of each file in it, each written on its own handle, so Windows doesn't work out again
    what they inherit (icacls would: a folder moved from elsewhere would take on its new parent's entries). Other
    services that run as LocalService get nothing, and nobody else may do more or less than before: that is checked,
    with the rest, once the entries are in. Anything that changed meanwhile, or went wrong, puts every permission back
    as it was (and says so only when it is). Then PromptBackup is asked to copy the newest backup at once, and a
    message box says how it went.
    The installer checks dot-source this file for its functions (installer\test\installer-scripts.tests.ps1).

    powershell -ExecutionPolicy Bypass -File allow-backup-copies.ps1 [-Server http://localhost:18080]
#>
param(
    # PromptBackup's address; anything but this computer is refused
    [string]$Server = 'http://localhost:18080',
    # the run with administrator rights that gives the access (started by this script, never by the Start menu)
    [switch]$Grant,
    # with -Grant: the folder, as UTF-16 in base64, so no quoting can change it on the way
    [string]$FolderBase64 = '',
    # with -Grant: the pipe the Start-menu run reads why nothing was given from (Open-ReasonPipe)
    [string]$ReasonPipe = '',
    # with -Grant: the person's known folders and PATH folders (Get-KnownFolderPaths, Get-PathFolders), as
    # ConvertTo-FolderListArgument makes them: the run with administrator rights may be another user's
    [string]$KnownFoldersBase64 = '',
    [string]$PathFoldersBase64 = ''
)

# The app's service (setup-services.ps1): Windows gives it a SID of its own, and only that SID is allowed in the folder.
$script:AppService = 'PromptBackup'

# PromptBackup's own files in the folder of the copies: its backups (BackupFiles.NAME), the copy being written
# (BackupCopier.TEMP) and the check that it may write there (BackupCopies.probe). Nothing else may be in the folder, but
# the two files File Explorer puts in folders by itself ($script:ExplorerFiles).
$script:OwnFiles = '^promptbackup-(\d{8}-\d{6}(-\d{1,6})?\.json\.gz|(copy|write-test)-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\.tmp)$'
$script:ExplorerFiles = @('desktop.ini', 'Thumbs.db')

# Folders at the top of any drive that Windows and programs keep their files in.
$script:DriveFolders = @('Program Files*', 'ProgramData', 'Windows', 'Recovery', 'inetpub', '$Recycle.Bin', 'Config.Msi',
    'System Volume Information', '$WinREAgent')

# Folders at the top of a user's folder that may be chosen only as a whole folder's subfolder (Documents\PromptBackup).
$script:KnownFolders = @('Desktop', 'Documents', 'Downloads', 'Music', 'Pictures', 'Videos', 'Favorites', 'Links',
    'Contacts', 'Searches', 'Saved Games', '3D Objects', 'OneDrive', 'OneDrive - *', 'Dropbox', 'Google Drive', 'iCloudDrive')

# Exit codes of the run with administrator rights. NotUndone: something went wrong after the access was given, and it
# couldn't be taken away again (the only case in which something stays changed without the access being given).
$script:Given = 0; $script:NotGiven = 1; $script:Refused = 2; $script:Busy = 3; $script:NoService = 4; $script:NotUndone = 5

# What the service's SID may do: Modify (icacls' M: read, write, delete, no change of permissions or owner).
$script:ModifyMask = 0x1301BF

# An entry's flags (AceFlags, as numbers: PowerShell can't -band that enum): for files made in the folder, for folders
# made in it, for one level only, not for the folder itself, passed on from the folder above.
$script:ForFiles = 0x1; $script:ForFolders = 0x2; $script:OneLevel = 0x4; $script:NotItself = 0x8; $script:PassedOn = 0x10

# Why a folder on a drive that keeps no permissions isn't allowed: there is nothing to allow.
$script:NoPermissions = 'its drive keeps no permissions (FAT32 or exFAT, as on many USB drives), so PromptBackup may ' +
    'already write there: nothing needs to be allowed'


if (-not ('PromptBackupAllow.Native' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace PromptBackupAllow {
    public static class Native {
        const uint FILE_LIST_DIRECTORY = 0x1, FILE_READ_ATTRIBUTES = 0x80;
        const uint FILE_SHARE_READ = 0x1, FILE_SHARE_ALL = 0x7, OPEN_EXISTING = 3;
        const uint FILE_FLAG_BACKUP_SEMANTICS = 0x02000000, FILE_FLAG_OPEN_REPARSE_POINT = 0x00200000;
        const uint FILE_ATTRIBUTE_DIRECTORY = 0x10, FILE_ATTRIBUTE_REPARSE_POINT = 0x400;
        const uint NAME_SURROGATE = 0x20000000;
        const uint READ_CONTROL = 0x20000, WRITE_DAC = 0x40000, DACL_SECURITY_INFORMATION = 0x4;
        const uint FILE_PERSISTENT_ACLS = 0x8;

        [StructLayout(LayoutKind.Sequential)]
        struct TagInfo { public uint Attributes; public uint ReparseTag; }

        [StructLayout(LayoutKind.Sequential)]
        struct ByHandleInfo {
            public uint Attributes; public System.Runtime.InteropServices.ComTypes.FILETIME Created, Accessed, Written;
            public uint VolumeSerial, SizeHigh, SizeLow, Links, IndexHigh, IndexLow;
        }

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern SafeFileHandle CreateFileW(string name, uint access, uint share, IntPtr security,
            uint disposition, uint flags, IntPtr template);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool GetFileInformationByHandleEx(SafeFileHandle handle, int infoClass, out TagInfo info, uint size);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool GetFileInformationByHandle(SafeFileHandle handle, out ByHandleInfo info);
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern uint GetFinalPathNameByHandleW(SafeFileHandle handle, StringBuilder path, uint size, uint flags);
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern uint QueryDosDeviceW(string device, StringBuilder target, uint size);
        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool GetKernelObjectSecurity(SafeFileHandle handle, uint info, byte[] sd, uint length, out uint needed);
        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool SetKernelObjectSecurity(SafeFileHandle handle, uint info, byte[] sd);
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern bool GetVolumeInformationByHandleW(SafeFileHandle handle, StringBuilder name, uint nameSize,
            out uint serial, out uint maxComponent, out uint flags, StringBuilder system, uint systemSize);

        static SafeFileHandle Open(string path, uint access, uint share) {
            SafeFileHandle handle = CreateFileW(@"\\?\" + path, access, share, IntPtr.Zero, OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, IntPtr.Zero);
            if (handle.IsInvalid) throw new Win32Exception(Marshal.GetLastWin32Error());
            return handle;
        }

        // A folder on the way, held open: not shared for writing or deleting, so it can't be renamed, moved or
        // replaced while the handle is open. FILE_LIST_DIRECTORY is what makes Windows hold others to that share mode:
        // a handle with FILE_READ_ATTRIBUTES alone takes no part in it. A drive's root can't be renamed: it is opened
        // with FILE_READ_ATTRIBUTES only. A link is opened itself, never followed.
        public static SafeFileHandle Hold(string path, bool root) {
            return Open(path, root ? FILE_READ_ATTRIBUTES : FILE_LIST_DIRECTORY | FILE_READ_ATTRIBUTES, FILE_SHARE_READ);
        }

        // Anything, to look at it: shared with everyone, a link opened itself.
        public static SafeFileHandle Look(string path) {
            return Open(path, FILE_READ_ATTRIBUTES, FILE_SHARE_ALL);
        }

        // A file or folder, to change who may use it (its permissions, nothing else): shared with everyone, a link
        // opened itself.
        public static SafeFileHandle OpenPermissions(string path) {
            return Open(path, READ_CONTROL | WRITE_DAC | FILE_READ_ATTRIBUTES, FILE_SHARE_ALL);
        }

        // Its permissions (the DACL), as a self-relative security descriptor.
        public static byte[] ReadPermissions(SafeFileHandle handle) {
            uint needed;
            GetKernelObjectSecurity(handle, DACL_SECURITY_INFORMATION, null, 0, out needed);
            if (needed == 0) throw new Win32Exception(Marshal.GetLastWin32Error());
            byte[] sd = new byte[needed];
            if (!GetKernelObjectSecurity(handle, DACL_SECURITY_INFORMATION, sd, needed, out needed)) {
                throw new Win32Exception(Marshal.GetLastWin32Error());
            }
            return sd;
        }

        // Writes the permissions exactly as given, to this file or folder only. Unlike icacls (SetNamedSecurityInfo),
        // Windows doesn't work out again what it inherits from its parent (a folder moved from elsewhere keeps the
        // entries it has), nor pass anything on to what is in it.
        public static void WritePermissions(SafeFileHandle handle, byte[] sd) {
            if (!SetKernelObjectSecurity(handle, DACL_SECURITY_INFORMATION, sd)) {
                throw new Win32Exception(Marshal.GetLastWin32Error());
            }
        }

        // Which file or folder the handle is, on which volume: two handles of the same one say the same.
        public static string FileId(SafeFileHandle handle) {
            ByHandleInfo info;
            if (!GetFileInformationByHandle(handle, out info)) throw new Win32Exception(Marshal.GetLastWin32Error());
            return info.VolumeSerial.ToString("X8") + "-" + info.IndexHigh.ToString("X8") + info.IndexLow.ToString("X8");
        }

        // Whether its drive keeps permissions at all (NTFS, ReFS); FAT32 and exFAT don't: everyone may write there.
        public static bool KeepsPermissions(SafeFileHandle handle) {
            uint serial, maxComponent, flags;
            if (!GetVolumeInformationByHandleW(handle, null, 0, out serial, out maxComponent, out flags, null, 0)) {
                throw new Win32Exception(Marshal.GetLastWin32Error());
            }
            return (flags & FILE_PERSISTENT_ACLS) != 0;
        }

        static TagInfo Tag(SafeFileHandle handle) {
            TagInfo info;
            if (!GetFileInformationByHandleEx(handle, 9 /* FileAttributeTagInfo */, out info, (uint) Marshal.SizeOf(typeof(TagInfo)))) {
                throw new Win32Exception(Marshal.GetLastWin32Error());
            }
            return info;
        }

        // A junction, a symbolic link, a mount point: anything that names another place. (A OneDrive placeholder is a
        // reparse point too, but not one that leads elsewhere.)
        public static bool IsLink(SafeFileHandle handle) {
            TagInfo info = Tag(handle);
            return (info.Attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0 && (info.ReparseTag & NAME_SURROGATE) != 0;
        }

        // The file's reparse tag, 0 when it is no reparse point.
        public static uint ReparseTag(SafeFileHandle handle) {
            TagInfo info = Tag(handle);
            return (info.Attributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0 ? info.ReparseTag : 0;
        }

        // A file a sync app keeps in the cloud (OneDrive's Files On-Demand: IO_REPARSE_TAG_CLOUD, CLOUD_1 to CLOUD_F,
        // 0x9000001A to 0x9000F01A): its data may be only online, but it leads nowhere else.
        public static bool IsCloudTag(uint tag) {
            return (tag & 0xFFFF0FFF) == 0x9000001A;
        }

        // A tag that names another place (a junction, a symbolic link): the name-surrogate bit.
        public static bool IsNameSurrogate(uint tag) {
            return (tag & NAME_SURROGATE) != 0;
        }

        public static bool IsFolder(SafeFileHandle handle) {
            return (Tag(handle).Attributes & FILE_ATTRIBUTE_DIRECTORY) != 0;
        }

        // How many names the file has (more than one: a hard link).
        public static uint Links(SafeFileHandle handle) {
            ByHandleInfo info;
            if (!GetFileInformationByHandle(handle, out info)) throw new Win32Exception(Marshal.GetLastWin32Error());
            return info.Links;
        }

        // Where the handle really is, with its drive letter: \\?\C:\... (\\?\UNC\... for a network folder).
        public static string FinalPath(SafeFileHandle handle) {
            StringBuilder path = new StringBuilder(32768);
            uint length = GetFinalPathNameByHandleW(handle, path, (uint) path.Capacity, 0);
            if (length == 0 || length >= path.Capacity) throw new Win32Exception(Marshal.GetLastWin32Error());
            return path.ToString();
        }

        // What a drive letter stands for: \Device\HarddiskVolume3 for a drive, \??\C:\folder for subst, ... for others.
        public static string DosDevice(string drive) {
            StringBuilder target = new StringBuilder(4096);
            if (QueryDosDeviceW(drive, target, (uint) target.Capacity) == 0) return "";
            return target.ToString();
        }
    }
}
'@
}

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

# The SID of a service's own account (NT SERVICE\<name>, S-1-5-80-...); $null when there is no such service here.
function Get-ServiceSid([string]$Name = $script:AppService) {
    try {
        return (New-Object Security.Principal.NTAccount('NT SERVICE', $Name)).Translate([Security.Principal.SecurityIdentifier]).Value
    } catch { return $null }
}

# Folders (with everything in them) where Windows and installed programs keep their files: never given away.
function Get-ProtectedFolders {
    $folders = @([Environment]::GetFolderPath('Windows'), [Environment]::GetFolderPath('ProgramFiles'),
        [Environment]::GetFolderPath('ProgramFilesX86'), $env:ProgramW6432,
        [Environment]::GetFolderPath('CommonApplicationData'))
    return @($folders | Where-Object { $_ } | ForEach-Object { $_.TrimEnd('\') } | Select-Object -Unique)
}

# This person's known folders wherever they are (Documents moved to D:\Docs, Desktop or Pictures that OneDrive backs
# up, OneDrive itself, Downloads): never given away as a whole, only a folder inside one.
function Get-KnownFolderPaths {
    $paths = @('Desktop', 'MyDocuments', 'MyMusic', 'MyPictures', 'MyVideos', 'Favorites' | ForEach-Object {
            [Environment]::GetFolderPath($_) })
    $paths += $env:OneDrive, $env:OneDriveConsumer, $env:OneDriveCommercial
    try { # Downloads has no name in .NET's list: Explorer keeps it here
        $shell = Get-ItemProperty -LiteralPath 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders' -ErrorAction Stop
        $paths += [Environment]::ExpandEnvironmentVariables($shell.'{374DE290-123F-4565-9164-39C4925E467B}')
    } catch { }
    return @($paths | Where-Object { $_ -and $_ -match '^[A-Za-z]:\\' } | ForEach-Object { $_.TrimEnd('\') } | Select-Object -Unique)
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

# True when the text has characters that can't be seen (Unicode "format" characters: a right-to-left override, a
# zero-width space, ...): such a name can show as another.
function Test-HiddenCharacters([string]$Text) {
    for ($i = 0; $i -lt $Text.Length; $i++) {
        if ([Globalization.CharUnicodeInfo]::GetUnicodeCategory($Text, $i) -eq [Globalization.UnicodeCategory]::Format) {
            return $true
        }
    }
    return $false
}

# True when $Name is one of the names or wildcard patterns, case ignored.
function Test-NameIn([string]$Name, [string[]]$Names) {
    foreach ($n in $Names) { if ($Name -like $n) { return $true } }
    return $false
}

# Why nothing may be given away in this folder (a full path with its drive letter, no trailing backslash); '' when it may.
function Get-ProtectedReason([string]$Folder, [string[]]$Protected, [string]$ProfilesDir, [string[]]$PathFolders,
        [string[]]$KnownFolders = @()) {
    foreach ($p in $Protected) {
        if ($p -and (Test-Within $Folder $p)) { return 'Windows and installed programs keep their files there' }
    }
    foreach ($k in $KnownFolders) {
        if ($k -and $Folder.Equals($k.TrimEnd('\'), [StringComparison]::OrdinalIgnoreCase)) {
            return "it is your whole $(Split-Path $k -Leaf) folder: choose a folder inside it, for example $Folder\PromptBackup"
        }
    }
    $top = @($Folder.Substring([Math]::Min(3, $Folder.Length)).Split('\') | Where-Object { $_ })
    if ($top.Count -and (Test-NameIn $top[0] $script:DriveFolders)) { return 'Windows and installed programs keep their files there' }
    if ($ProfilesDir -and (Test-Within $Folder $ProfilesDir)) {
        $inside = @($Folder.Substring($ProfilesDir.TrimEnd('\').Length).Split('\') | Where-Object { $_ })
        if ($inside.Count -and $inside[0] -eq 'Public') { return 'every user of this PC shares that folder (Public)' }
        if ($inside.Count -and (Test-NameIn $inside[0] @('Default', 'Default User', 'All Users'))) {
            return 'Windows makes the folders of new users from it'
        }
        if ($inside.Count -lt 2) { return 'it is a whole user folder: choose a folder inside it' }
        if ($inside[1] -eq 'AppData') { return 'programs keep their settings there (AppData)' }
        if ($inside[1].StartsWith('.')) { return "programs keep their settings there ($($inside[1]))" }
        if ($inside.Count -eq 2 -and (Test-NameIn $inside[1] $script:KnownFolders)) {
            return "it is your whole $($inside[1]) folder: choose a folder inside it, for example $Folder\PromptBackup"
        }
    }
    foreach ($p in $PathFolders) {
        if ($p -and ((Test-Within $Folder $p) -or (Test-Within $p $Folder))) {
            return 'programs are started from there (it is on the PATH)'
        }
    }
    return ''
}

# True when a file's reparse tag (0: none) is fine in the folder of the copies: none, or a sync app's cloud file (a
# copy OneDrive keeps only online); never a link or any other kind.
function Test-FileTag([uint32]$Tag) {
    return $Tag -eq 0 -or ([PromptBackupAllow.Native]::IsCloudTag($Tag) -and -not [PromptBackupAllow.Native]::IsNameSurrogate($Tag))
}

# Why what is in the folder can't be given away: '' when it holds nothing, or only PromptBackup's own files (and File
# Explorer's desktop.ini and Thumbs.db), each with one name (no hard link), none of them a link or a folder. A copy a
# sync app keeps only online is fine: its data isn't read.
function Get-ContentsReason([string]$Folder) {
    $only = 'make a new, empty folder for the copies'
    try { $entries = @((New-Object IO.DirectoryInfo $Folder).GetFileSystemInfos()) } catch {
        return "what is in it can't be read ($($_.Exception.Message))"
    }
    foreach ($entry in $entries) {
        if ($entry.Attributes -band [IO.FileAttributes]::Directory) { return "it has a folder in it ($($entry.Name)): $only" }
        if ($entry.Name -cnotmatch $script:OwnFiles -and $script:ExplorerFiles -notcontains $entry.Name) {
            return "it has another file in it ($($entry.Name)): $only"
        }
        try {
            $handle = [PromptBackupAllow.Native]::Look($entry.FullName)
            try {
                if (-not (Test-FileTag ([PromptBackupAllow.Native]::ReparseTag($handle)))) {
                    return "a file in it is a link ($($entry.Name)): $only"
                }
                if ([PromptBackupAllow.Native]::Links($handle) -ne 1) {
                    return "a file in it is also somewhere else, a hard link ($($entry.Name)): $only"
                }
            } finally { $handle.Dispose() }
        } catch { return "a file in it can't be checked ($($entry.Name))" }
    }
    return ''
}

# The first folders of the drive Google Drive makes for the person signed in ("Stream files", G: by default).
$script:GoogleDriveTop = @('My Drive', 'Shared drives', 'Other computers')

<#
    Why a drive can't hold the copies, '' when it can: it must be there, be a drive of this PC or a USB drive, and its
    letter must stand for a disk volume (QueryDosDevice: \Device\HarddiskVolume<n>). Google Drive's own drive (a
    volume of its own labelled Google Drive, or one whose folders start with My Drive, Shared drives or Other computers)
    is said by its name: the service never sees it, as it is there only for the person signed in.
#>
function Get-DriveReason([string]$Root, [string]$DriveType, [string]$Label, [string]$Device, [string[]]$Segments,
        [string]$MyDrive = (Join-Path ([Environment]::GetFolderPath('UserProfile')) 'My Drive')) {
    $letter = $Root.Substring(0, 2).ToUpperInvariant()
    if ($DriveType -eq 'NoRootDirectory') { return "there is no drive $letter on this PC right now" }
    $volume = $Device -match '^\\Device\\HarddiskVolume\d+$'
    if (-not $volume -and ($Label -eq 'Google Drive' -or ($Segments.Count -and $script:GoogleDriveTop -contains $Segments[0]))) {
        return "it is on Google Drive's $letter drive, which can't be used for copies. In Google Drive's settings, " +
            "choose Mirror files, then pick a folder inside My Drive ($MyDrive)"
    }
    if ($DriveType -eq 'Network') {
        return 'it is on a network drive, and network drives can''t be used: choose a folder on this PC''s own drives or on a USB drive'
    }
    if ($DriveType -ne 'Fixed' -and $DriveType -ne 'Removable') {
        return 'only folders on this PC''s own drives or on a USB drive can be allowed'
    }
    if (-not $volume) {
        if ($Device.StartsWith('\??\')) {
            return "the drive letter $letter stands for another folder or place (subst): type the folder's own path"
        }
        return "the drive letter $letter isn't one of this PC's own drives: choose a folder on this PC's own drives or on a USB drive"
    }
    return ''
}

<#
    Checks the folder the service would be allowed to write to: @{ Ok; Folder (its real, full path); Reason; Missing }.
    It must be a folder of its own on a drive of this PC (written with its drive letter, which stands for a drive: no
    network drive, no subst), exist, not be a whole drive, contain no link to another place (a junction or symbolic
    link), not be (or hold, or be in) a folder that Windows, programs or another user needs, and have no characters in
    its name that can't be seen. Short names (PROGRA~1) are checked by their full names. What is in it is checked
    separately (Get-ContentsReason).
#>
function Test-CopyFolder([string]$Folder, [string[]]$Protected = (Get-ProtectedFolders),
        [string]$ProfilesDir = (Get-ProfilesFolder), [string[]]$PathFolders = (Get-PathFolders),
        [string[]]$KnownFolders = (Get-KnownFolderPaths)) {
    $refuse = { param($reason, $missing = $false) @{ Ok = $false; Folder = $Folder; Reason = $reason; Missing = $missing } }
    if (-not $Folder -or -not $Folder.Trim()) { return & $refuse 'no folder was given' }
    $text = $Folder.Trim() -replace '/', '\'
    if (Test-HiddenCharacters $text) { return & $refuse 'its name has characters in it that can''t be seen: type it again' }
    if ($text -match '[\x00-\x1F"*?<>|]' -or $text.IndexOf(':', 2) -ge 0) {
        return & $refuse 'its name has characters Windows doesn''t allow in folder names'
    }
    if ($text -notmatch '^[A-Za-z]:\\') { return & $refuse 'type it with its drive letter, for example E:\PromptBackup' }
    $segments = @($text.Substring(3).Split('\') | Where-Object { $_ })
    if ($segments -contains '.' -or $segments -contains '..') { return & $refuse 'type it without . or .. in it' }
    if (-not $segments.Count) { return & $refuse 'it is a whole drive: choose a folder on it, for example E:\PromptBackup' }
    $root = $text.Substring(0, 3).ToUpperInvariant()
    $full = $root + ($segments -join '\')
    $reason = Get-ProtectedReason $full $Protected $ProfilesDir $PathFolders $KnownFolders
    if ($reason) { return & $refuse $reason }

    $drive = New-Object IO.DriveInfo $root
    $label = try { $drive.VolumeLabel } catch { '' } # a drive that isn't ready has none
    $reason = Get-DriveReason $root ([string]$drive.DriveType) $label ([PromptBackupAllow.Native]::DosDevice($root.Substring(0, 2))) $segments
    if ($reason) { return & $refuse $reason }
    # the real path, part by part: a short name becomes its full name, and no part may lead somewhere else
    $dir = New-Object IO.DirectoryInfo $root
    foreach ($segment in $segments) {
        try { $found = @($dir.GetDirectories($segment)) } catch { $found = @() }
        if ($found.Count -ne 1) { return & $refuse 'there is no such folder on this PC right now' $true }
        $dir = $found[0]
        if ($dir.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            $kind = (Get-Item -LiteralPath $dir.FullName -Force).LinkType
            if ($kind -eq 'Junction' -or $kind -eq 'SymbolicLink') {
                return & $refuse 'it is a link to another folder: choose the folder it points to'
            }
        }
    }
    $real = $dir.FullName.TrimEnd('\')
    # typed plainly (a short name such as COPIES~1), its real name may still hide characters: the question would show it
    if (Test-HiddenCharacters $real) {
        return & $refuse 'its real name has characters in it that can''t be seen: make a new folder for the copies, with a plain name, and choose it'
    }
    $reason = Get-ProtectedReason $real $Protected $ProfilesDir $PathFolders $KnownFolders
    if ($reason) { return & $refuse $reason }
    return @{ Ok = $true; Folder = $real; Reason = ''; Missing = $false }
}

<#
    What everyone but $ExceptSid may do, as a DACL ($Acl, a RawAcl; $null: none, so everyone may do anything) says it:
    per person or group, allowed or denied, on the folder or file itself, on folders made in it and on files made in
    it, generic rights spelled out; an entry of another kind as it is. Two DACLs that read the same give everyone but
    $ExceptSid the same access, whatever the order or shape of their entries. Sorted text, one line each.
#>
function Get-AccessMap($Acl, [string]$ExceptSid) {
    if ($null -eq $Acl) { return @('everyone may do anything (it has no permissions)') }
    $generic = @{ 0x10000000L = 0x1F01FFL; 0x80000000L = 0x120089L; 0x40000000L = 0x120116L; 0x20000000L = 0x1200A0L }
    $map = @{}
    foreach ($ace in $Acl) {
        if ($ace -isnot [Security.AccessControl.CommonAce]) {
            $bytes = New-Object byte[] $ace.BinaryLength
            $ace.GetBinaryForm($bytes, 0)
            $map["entry of another kind: $([Convert]::ToBase64String($bytes))"] = 0L
            continue
        }
        $sid = $ace.SecurityIdentifier.Value
        if ($sid -eq $ExceptSid) { continue }
        $rights = [long]$ace.AccessMask -band 0xFFFFFFFFL
        foreach ($bit in $generic.Keys) {
            if ($rights -band $bit) { $rights = ($rights -band -bnot $bit) -bor $generic[$bit] }
        }
        $type = "$($ace.AceQualifier)" + $(if ($ace.IsCallback) { ' (with a condition)' } else { '' })
        $aceFlags = [int]$ace.AceFlags
        $once = if ($aceFlags -band $script:OneLevel) { ' (one level)' } else { '' }
        $where = @()
        if (-not ($aceFlags -band $script:NotItself)) { $where += 'itself' }
        if ($aceFlags -band $script:ForFolders) { $where += "folders made in it$once" }
        if ($aceFlags -band $script:ForFiles) { $where += "files made in it$once" }
        foreach ($place in $where) {
            $key = "$sid $type on $place"
            $map[$key] = [long]$map[$key] -bor $rights
        }
    }
    return @($map.Keys | Sort-Object | ForEach-Object { '{0}: 0x{1:X}' -f $_, $map[$_] })
}

# True when the DACL ($Acl, a RawAcl) lets $Sid change the folder (and what is made in it) or the file.
function Test-ServiceAllowed($Acl, [string]$Sid, [bool]$Folder) {
    if ($null -eq $Acl) { return $false }
    foreach ($ace in $Acl) {
        if ($ace -is [Security.AccessControl.CommonAce] -and $ace.SecurityIdentifier.Value -eq $Sid -and
                $ace.AceQualifier -eq 'AccessAllowed' -and -not $ace.IsCallback -and
                (([long]$ace.AccessMask -band $script:ModifyMask) -eq $script:ModifyMask) -and
                -not ([int]$ace.AceFlags -band $script:NotItself) -and
                (-not $Folder -or (([int]$ace.AceFlags -band $script:ForFolders) -and ([int]$ace.AceFlags -band $script:ForFiles)))) {
            return $true
        }
    }
    return $false
}

<#
    The permissions ($Sd, a self-relative security descriptor) with one entry more: the service's SID may change the
    folder ($Folder: and what is made in it, (OI)(CI)) or the file in it (an entry as the folder passes it on:
    inherited). It goes where Windows puts it: in the folder after its own entries; in a file after the entries the
    folder's own entries passed on ($FromFolder of them). Nothing else changes. $null when the entry is there already.
#>
function Add-ServiceEntry([byte[]]$Sd, [string]$Sid, [bool]$Folder, [int]$FromFolder = 0) {
    $descriptor = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $Sd, 0
    $acl = $descriptor.DiscretionaryAcl
    if (Test-ServiceAllowed $acl $Sid $Folder) { return $null }
    $own = 0
    while ($own -lt $acl.Count -and -not ([int]$acl[$own].AceFlags -band $script:PassedOn)) { $own++ }
    $at = if ($Folder) { $own } else { $own + [Math]::Min($FromFolder, $acl.Count - $own) }
    $aceFlags = [Security.AccessControl.AceFlags]$(if ($Folder) { $script:ForFiles -bor $script:ForFolders } else { $script:PassedOn })
    $acl.InsertAce($at, (New-Object Security.AccessControl.CommonAce($aceFlags, 'AccessAllowed', $script:ModifyMask,
        (New-Object Security.Principal.SecurityIdentifier $Sid), $false, $null)))
    $bytes = New-Object byte[] $descriptor.BinaryLength
    $descriptor.GetBinaryForm($bytes, 0)
    return ,$bytes
}

# How many of the folder's own entries a file in it takes on (those for files made in it).
function Get-PassedOnCount([byte[]]$Sd) {
    $count = 0
    foreach ($ace in (New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $Sd, 0).DiscretionaryAcl) {
        if ([int]$ace.AceFlags -band $script:PassedOn) { break }
        if ([int]$ace.AceFlags -band $script:ForFiles) { $count++ }
    }
    return $count
}

# The DACL of a self-relative security descriptor (a RawAcl; $null when there is none).
function Get-Dacl([byte[]]$Sd) {
    return (New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $Sd, 0).DiscretionaryAcl
}

<#
    Writes the permissions ($Sd) to the handle exactly as given, also their "inherited automatically" mark
    (SE_DACL_AUTO_INHERITED, Windows' sign that the entries marked inherited follow the folder above): Windows keeps
    that mark only on a write that asks for it, and such a write keeps the inherited entries already there. So the
    entries are written first, then the mark, with the same entries.
#>
function Write-PermissionsExactly($Handle, [byte[]]$Sd) {
    [PromptBackupAllow.Native]::WritePermissions($Handle, $Sd)
    $descriptor = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $Sd, 0
    if ([int]$descriptor.ControlFlags -band 0x400) { # DiscretionaryAclAutoInherited
        $descriptor.SetFlags([Security.AccessControl.ControlFlags]([int]$descriptor.ControlFlags -bor 0x100)) # ...InheritRequired
        $bytes = New-Object byte[] $descriptor.BinaryLength
        $descriptor.GetBinaryForm($bytes, 0)
        [PromptBackupAllow.Native]::WritePermissions($Handle, $bytes)
    }
}

# How the permissions are written (the installer checks put a failing one in).
$script:WritePermissions = { param($Handle, [byte[]]$Sd) Write-PermissionsExactly $Handle $Sd }

<#
    Whether an entry is the service's entry as a folder or file made in the folder took it on: the SID, Modify, and for
    a folder passed on again to what is made in it. Whether Windows marked it "inherited" doesn't count: it does so
    only where the folder's permissions are marked "inherited automatically", which permissions set by older tools
    aren't (there such an entry looks like one of the folder's own).
#>
function Test-TakenOnEntry($Ace, [string]$Sid, [bool]$Folder) {
    $passedOn = if ($Folder) { $script:ForFiles -bor $script:ForFolders } else { 0 }
    return $Ace -is [Security.AccessControl.CommonAce] -and $Ace.AceQualifier -eq 'AccessAllowed' -and
        $Ace.SecurityIdentifier.Value -eq $Sid -and $Ace.AccessMask -eq $script:ModifyMask -and
        ([int]$Ace.AceFlags -band ($script:ForFiles -bor $script:ForFolders -bor $script:OneLevel -bor $script:NotItself)) -eq $passedOn
}

<#
    Puts the permissions of what Grant-CopyFolder changed back exactly as they were, and checks they are. What came
    into the folder meanwhile (files, folders and what is in them, hard links too) loses the entry it took on from the
    folder, and is read again to check it did. A link loses it too, but isn't followed: what it leads to is left alone.
    What was there before is recognised by its file ID, never by its name (something else may have been put under a
    name that was there). A folder whose contents can't be read is said, as are things that couldn't be changed.
    Only that one kind of entry is taken away, which nothing but this step gives the service. @{ Ok; Text }.
#>
function Restore-Permissions($Targets, [string]$Folder, [string]$Sid) {
    $left = @()
    foreach ($t in $Targets) {
        if (-not $t.Written) { continue }
        try {
            & $script:WritePermissions $t.Handle $t.Saved
            $now = [PromptBackupAllow.Native]::ReadPermissions($t.Handle)
            if ([Convert]::ToBase64String($now) -ne [Convert]::ToBase64String($t.Saved)) { $left += $t.Name }
        } catch { $left += "$($t.Name) ($($_.Exception.Message))" }
    }
    # what was there before, put back above, by file ID: still held, so no other file can have the same ID meanwhile
    $known = @{}
    foreach ($t in $Targets) {
        try { $known[[PromptBackupAllow.Native]::FileId($t.Handle)] = $true } catch { }
    }
    $todo = New-Object 'Collections.Generic.Queue[string]'
    $todo.Enqueue($Folder)
    while ($todo.Count) {
      $dir = $todo.Dequeue()
      try { $entries = @((New-Object IO.DirectoryInfo $dir).GetFileSystemInfos()) } catch {
        $where = if ($dir -eq $Folder) { $Folder } else { $dir.Substring($Folder.Length + 1) }
        $left += "$where (what is in it couldn't be read)"
        continue
      }
      foreach ($file in $entries) {
        $name = $file.FullName.Substring($Folder.Length + 1)
        try {
            $handle = [PromptBackupAllow.Native]::OpenPermissions($file.FullName)
            try {
                if ($known.ContainsKey([PromptBackupAllow.Native]::FileId($handle))) { continue }
                $isFolder = [PromptBackupAllow.Native]::IsFolder($handle)
                if ($isFolder -and -not [PromptBackupAllow.Native]::IsLink($handle)) { $todo.Enqueue($file.FullName) }
                $taken = {
                    param([byte[]]$Sd)
                    $d = New-Object Security.AccessControl.RawSecurityDescriptor -ArgumentList $Sd, 0
                    $at = @()
                    for ($i = 0; $d.DiscretionaryAcl -and $i -lt $d.DiscretionaryAcl.Count; $i++) {
                        if (Test-TakenOnEntry $d.DiscretionaryAcl[$i] $Sid $isFolder) { $at += $i }
                    }
                    return @{ Descriptor = $d; At = $at }
                }
                $found = & $taken ([PromptBackupAllow.Native]::ReadPermissions($handle))
                if ($found.At.Count) {
                    for ($j = $found.At.Count - 1; $j -ge 0; $j--) { $found.Descriptor.DiscretionaryAcl.RemoveAce($found.At[$j]) }
                    $bytes = New-Object byte[] $found.Descriptor.BinaryLength
                    $found.Descriptor.GetBinaryForm($bytes, 0)
                    & $script:WritePermissions $handle $bytes
                    if ((& $taken ([PromptBackupAllow.Native]::ReadPermissions($handle))).At.Count) { $left += $name }
                }
            } finally { $handle.Dispose() }
        } catch { $left += "$name ($($_.Exception.Message))" }
      }
    }
    if ($left.Count) {
        return @{ Ok = $false; Text = "the access couldn't be taken away again from $($left -join ', '): open the " +
            'folder''s Properties, then Security, and remove NT SERVICE\PromptBackup there' }
    }
    return @{ Ok = $true; Text = 'the access was taken away again' }
}

# True when the folder itself gives the SID "Modify" for itself and everything in it.
function Test-ServiceMayWrite([string]$Folder, [string]$Sid) {
    $modify = [Security.AccessControl.FileSystemRights]::Modify
    $acl = Get-Acl -LiteralPath $Folder
    foreach ($rule in $acl.GetAccessRules($true, $false, [Security.Principal.SecurityIdentifier])) {
        if ($rule.IdentityReference.Value -eq $Sid -and $rule.AccessControlType -eq 'Allow' -and
                ($rule.FileSystemRights -band $modify) -eq $modify -and
                ($rule.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ContainerInherit) -and
                ($rule.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ObjectInherit)) {
            return $true
        }
    }
    return $false
}

# Whether the folder's drive keeps permissions (NTFS, ReFS); FAT32 and exFAT don't. True when it can't be told.
function Test-KeepsPermissions([string]$Folder) {
    try {
        $handle = [PromptBackupAllow.Native]::Look($Folder)
        try { return [PromptBackupAllow.Native]::KeepsPermissions($handle) } finally { $handle.Dispose() }
    } catch { return $true }
}

# The Win32 error of an exception from the native helper (32: the folder is in use), 0 for any other exception.
function Get-NativeError($Exception) {
    $e = $Exception
    while ($e -and -not ($e -is [ComponentModel.Win32Exception])) { $e = $e.InnerException }
    if ($e) { return $e.NativeErrorCode }
    return 0
}

# The folder a held handle really is (no \\?\), or '' for a network folder.
function Get-HeldPath($Handle) {
    $final = [PromptBackupAllow.Native]::FinalPath($Handle)
    if ($final.StartsWith('\\?\UNC\', [StringComparison]::OrdinalIgnoreCase)) { return '' }
    if ($final.StartsWith('\\?\')) { $final = $final.Substring(4) }
    return $final.TrimEnd('\')
}

<#
    The run with administrator rights: checks the folder again, holds every folder on its way open from the drive root
    down (none can be renamed or swapped for a link until the end), checks that the folder it holds is the folder that
    was checked and what is in it, and opens the folder and each file in it to change their permissions. It adds one
    entry to each, the service's SID with "Modify" (to the folder for itself and what is made in it, to each file as
    passed on from the folder), and writes each one's permissions itself: unlike icacls, Windows then doesn't work out
    again what they inherit, so nothing else changes, also in a folder moved there from elsewhere. Then it checks it
    all again: the folder and what is in it, that the service has the entry on each, and that nobody else may do more
    or less than before (Get-AccessMap). Anything that changed meanwhile, or goes wrong once a permission was written,
    puts every permission back as it was, and checks it is.
    $BeforeGrant and $AfterGrant: the installer checks try to change the folder, or break the run, there.
    @{ Code (0: given, 1: not given, 2: refused, 3: a program is using the folder, 4: no service, 5: given and couldn't
    be taken away again); Text }.
#>
function Grant-CopyFolder([string]$Folder, [string]$ServiceSid, [string[]]$Protected = (Get-ProtectedFolders),
        [string]$ProfilesDir = (Get-ProfilesFolder), [string[]]$PathFolders = (Get-PathFolders),
        [string[]]$KnownFolders = (Get-KnownFolderPaths), [scriptblock]$BeforeGrant, [scriptblock]$AfterGrant) {
    $check = Test-CopyFolder -Folder $Folder -Protected $Protected -ProfilesDir $ProfilesDir -PathFolders $PathFolders `
        -KnownFolders $KnownFolders
    if (-not $check.Ok) { return @{ Code = $script:Refused; Text = $check.Reason } }
    if (-not $ServiceSid) { return @{ Code = $script:NoService; Text = 'PromptBackup''s service isn''t set up on this PC' } }
    $held = New-Object 'Collections.Generic.List[Microsoft.Win32.SafeHandles.SafeFileHandle]'
    $targets = New-Object 'Collections.Generic.List[hashtable]'
    try {
        $path = $check.Folder.Substring(0, 3)
        try {
            $held.Add([PromptBackupAllow.Native]::Hold($path, $true))
            foreach ($part in $check.Folder.Substring(3).Split('\')) {
                $path = if ($path.EndsWith('\')) { $path + $part } else { "$path\$part" }
                $handle = [PromptBackupAllow.Native]::Hold($path, $false)
                $held.Add($handle)
                if ([PromptBackupAllow.Native]::IsLink($handle)) {
                    return @{ Code = $script:Refused; Text = 'it is a link to another folder: choose the folder it points to' }
                }
                if (-not [PromptBackupAllow.Native]::IsFolder($handle)) { return @{ Code = $script:Refused; Text = 'it is not a folder' } }
            }
        } catch {
            if ((Get-NativeError $_.Exception) -eq 32) {
                return @{ Code = $script:Busy; Text = 'a program is using the folder right now' }
            }
            return @{ Code = $script:Refused; Text = "it can't be opened ($($_.Exception.Message))" }
        }
        if (-not $check.Folder.Equals((Get-HeldPath $held[$held.Count - 1]), [StringComparison]::OrdinalIgnoreCase)) {
            return @{ Code = $script:Refused; Text = 'the folder changed while it was checked' }
        }
        $contents = Get-ContentsReason $check.Folder
        if ($contents) { return @{ Code = $script:Refused; Text = $contents } }

        if ($BeforeGrant) { & $BeforeGrant $check.Folder }
        # the folder and each file in it, opened to change their permissions; each checked again on its own handle
        try {
            $handle = [PromptBackupAllow.Native]::OpenPermissions($check.Folder)
            $targets.Add(@{ Name = $check.Folder; Handle = $handle; Folder = $true })
            if ([PromptBackupAllow.Native]::FileId($handle) -ne [PromptBackupAllow.Native]::FileId($held[$held.Count - 1])) {
                return @{ Code = $script:Refused; Text = 'the folder changed while it was checked' }
            }
            if (-not [PromptBackupAllow.Native]::KeepsPermissions($handle)) {
                return @{ Code = $script:Refused; Text = $script:NoPermissions }
            }
            foreach ($entry in (New-Object IO.DirectoryInfo $check.Folder).GetFileSystemInfos()) {
                $handle = [PromptBackupAllow.Native]::OpenPermissions($entry.FullName)
                $targets.Add(@{ Name = $entry.Name; Handle = $handle; Folder = $false })
                if ([PromptBackupAllow.Native]::IsFolder($handle) -or
                        -not (Test-FileTag ([PromptBackupAllow.Native]::ReparseTag($handle))) -or
                        [PromptBackupAllow.Native]::Links($handle) -ne 1) {
                    return @{ Code = $script:Refused; Text = "something was put in it meanwhile ($($entry.Name)): make a new, empty folder for the copies" }
                }
            }
            foreach ($t in $targets) {
                $t.Saved = [PromptBackupAllow.Native]::ReadPermissions($t.Handle)
                $acl = Get-Dacl $t.Saved
                if ($null -eq $acl) {
                    return @{ Code = $script:Refused; Text = "it has no permissions set ($($t.Name)), so everyone may use it already" }
                }
                $t.Others = (Get-AccessMap $acl $ServiceSid) -join "`n"
            }
        } catch {
            if ((Get-NativeError $_.Exception) -eq 32) {
                return @{ Code = $script:Busy; Text = 'a program is using the folder right now' }
            }
            return @{ Code = $script:Refused; Text = "it can't be opened to allow it ($($_.Exception.Message))" }
        }
        # from here on, whatever goes wrong (a refusal, an error) puts every permission back as it was
        $fail = {
            param([int]$Code, [string]$Why)
            $undone = Restore-Permissions $targets $check.Folder $ServiceSid
            @{ Code = $(if ($undone.Ok) { $Code } else { $script:NotUndone }); Text = "$Why; $($undone.Text)" }
        }
        try {
            $fromFolder = Get-PassedOnCount $targets[0].Saved
            foreach ($t in $targets) {
                $new = Add-ServiceEntry $t.Saved $ServiceSid $t.Folder $fromFolder
                $t.Expected = [Convert]::ToBase64String($(if ($null -ne $new) { $new } else { $t.Saved }))
                if ($null -ne $new) {
                    $t.Written = $true
                    & $script:WritePermissions $t.Handle $new
                }
            }
            if ($AfterGrant) { & $AfterGrant $check.Folder }
            # the same checks with the access in place: what changed meanwhile (a hard link put in) gets no access
            $after = ''
            if (-not $check.Folder.Equals((Get-HeldPath $held[$held.Count - 1]), [StringComparison]::OrdinalIgnoreCase)) {
                $after = 'the folder changed while it was allowed'
            } else {
                $after = Get-ContentsReason $check.Folder
            }
            if ($after) { return & $fail $script:Refused $after }
            foreach ($t in $targets) {
                $now = [PromptBackupAllow.Native]::ReadPermissions($t.Handle)
                if ([Convert]::ToBase64String($now) -ne $t.Expected) {
                    return & $fail $script:NotGiven "the permissions of $($t.Name) aren't as they were written"
                }
                $acl = Get-Dacl $now
                if (((Get-AccessMap $acl $ServiceSid) -join "`n") -ne $t.Others) {
                    return & $fail $script:NotGiven "Windows would have changed what others may do with $($t.Name)"
                }
                if (-not (Test-ServiceAllowed $acl $ServiceSid $t.Folder)) {
                    return & $fail $script:NotGiven "the access isn't there after it was given ($($t.Name))"
                }
            }
        } catch {
            return & $fail $script:Refused "something went wrong while it was allowed ($($_.Exception.Message))"
        }
        return @{ Code = $script:Given; Text = "PromptBackup's service may now change $($check.Folder) and what is in it" }
    } finally {
        foreach ($t in $targets) { $t.Handle.Dispose() }
        foreach ($h in $held) { $h.Dispose() }
    }
}

function ConvertTo-FolderArgument([string]$Folder) {
    return [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($Folder))
}

function ConvertFrom-FolderArgument([string]$Value) {
    return [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($Value))
}

# A list of folders as one argument ('none' for none: an empty argument would be dropped on the way).
function ConvertTo-FolderListArgument([string[]]$Folders) {
    $list = @($Folders | Where-Object { $_ })
    if (-not $list.Count) { return 'none' }
    return ConvertTo-FolderArgument ($list -join "`n")
}

# The folders of such an argument: only full paths with a drive letter; none when it is damaged.
function ConvertFrom-FolderListArgument([string]$Value) {
    if (-not $Value -or $Value -eq 'none') { return @() }
    try { $text = ConvertFrom-FolderArgument $Value } catch { return @() }
    return @($text.Split("`n") | Where-Object { $_ -match '^[A-Za-z]:\\' } | ForEach-Object { $_.TrimEnd('\') })
}

# The arguments of the run with administrator rights (Start-Process joins them with spaces). $KnownFolders and
# $PathFolders: the person's own, which that run (maybe another user, an administrator) adds to its own.
function Get-ElevatedArguments([string]$Script, [string]$Folder, [string]$ReasonPipe = '',
        [string[]]$KnownFolders = @(), [string[]]$PathFolders = @()) {
    $arguments = @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File',
        ('"' + $Script + '"'), '-Grant', '-FolderBase64', (ConvertTo-FolderArgument $Folder),
        '-KnownFoldersBase64', (ConvertTo-FolderListArgument $KnownFolders),
        '-PathFoldersBase64', (ConvertTo-FolderListArgument $PathFolders))
    if ($ReasonPipe) { $arguments += '-ReasonPipe', $ReasonPipe }
    return $arguments
}

<#
    Why the run with administrator rights gave nothing comes back through a named pipe the Start-menu run opens (its
    exit code alone can't say which file was in the way). Only text goes through it, and the run with administrator
    rights connects for identification only, so whatever holds the pipe can't act as it. @{ Name; Pipe; Waiting }.
#>
function Open-ReasonPipe {
    $name = "PromptBackupAllow-$([guid]::NewGuid().ToString('N'))"
    # room for the whole reason (1000 characters, at most 3000 bytes): the run writes it and ends without waiting for
    # it to be read, as it is read only once the run has ended
    $pipe = New-Object IO.Pipes.NamedPipeServerStream($name, [IO.Pipes.PipeDirection]::In, 1,
        [IO.Pipes.PipeTransmissionMode]::Byte, [IO.Pipes.PipeOptions]::Asynchronous, 4096, 0)
    return @{ Name = $name; Pipe = $pipe; Waiting = $pipe.BeginWaitForConnection($null, $null) }
}

# What came through the pipe once the run ended ('' when nothing did), at most 1000 characters; then it is closed.
function Read-ReasonPipe([hashtable]$Open) {
    try {
        if (-not $Open.Waiting.AsyncWaitHandle.WaitOne(2000)) { return '' }
        $Open.Pipe.EndWaitForConnection($Open.Waiting)
        $reader = New-Object IO.StreamReader($Open.Pipe, [Text.Encoding]::UTF8)
        $text = $reader.ReadToEnd()
        return $text.Substring(0, [Math]::Min(1000, $text.Length))
    } catch { return '' } finally { $Open.Pipe.Dispose() }
}

# The run with administrator rights: says why through the pipe, if the Start-menu run opened one; never fails for it.
function Send-GrantReason([string]$Pipe, [string]$Text) {
    if ($Pipe -notmatch '^PromptBackupAllow-[0-9a-f]{32}$' -or -not $Text) { return }
    try {
        $client = New-Object IO.Pipes.NamedPipeClientStream('.', $Pipe, [IO.Pipes.PipeDirection]::Out,
            [IO.Pipes.PipeOptions]::Asynchronous, [Security.Principal.TokenImpersonationLevel]::Identification)
        try {
            $client.Connect(2000)
            $bytes = [Text.Encoding]::UTF8.GetBytes($Text.Substring(0, [Math]::Min(1000, $Text.Length)))
            [void]$client.WriteAsync($bytes, 0, $bytes.Length).Wait(2000) # never stuck on a pipe nobody reads
        } finally { $client.Dispose() }
    } catch { }
}

function Get-AllowQuestion([string]$Folder) {
    return "Let PromptBackup write its backup copies to this folder?`n`n$Folder`n`nWindows then asks whether Windows " +
        'PowerShell may make changes: that is this step. PromptBackup gets access to this folder and what is in it, ' +
        'nothing else.'
}

# What the copy did once the folder was allowed (PromptBackup's answer to POST /api/backup/copies/sync).
function Format-CopyAfterAllow([hashtable]$Answer) {
    if ($Answer.Status -ne 200) { return 'PromptBackup makes the copy within a few minutes.' }
    try { $copies = $Answer.Text | ConvertFrom-Json } catch { return 'PromptBackup makes the copy within a few minutes.' }
    if ($copies.copying) { return 'PromptBackup is copying the newest backup there now.' }
    switch ($copies.problem) {
        'denied' {
            return 'But PromptBackup still can''t write there: something else blocks it, such as Controlled folder ' +
                'access in Windows Security.'
        }
        'unplugged' { return 'The folder isn''t there right now: the copy is made when it is back.' }
        'missing' { return 'The folder isn''t there right now: the copy is made when it is back.' }
        'failed' { return "The copy didn't work yet ($($copies.problemDetail)). It is tried again in a few minutes." }
    }
    if ($copies.lastCopyAt) { return 'The newest backup was copied there and checked.' }
    return 'The first copy is made after the next backup.'
}

# Why the run with administrator rights gave nothing: in its own words when it sent them ($Reason), else by its exit code.
function Format-GrantRefusal([string]$Folder, [int]$Code, [string]$Reason = '') {
    if ($Reason -and ($Code -eq $script:Refused -or $Code -eq $script:NotGiven -or $Code -eq $script:NotUndone)) {
        return "PromptBackup can't be allowed to write to $Folder`: $Reason. Check the folder, then open PromptBackup - " +
            'Allow backup copies again.'
    }
    if ($Code -eq $script:NotUndone) {
        return "Something went wrong while PromptBackup was being allowed to write to $Folder, and the access couldn't " +
            'be taken away again: open the folder''s Properties, then Security, and remove NT SERVICE\PromptBackup there.'
    }
    if ($Code -eq $script:Busy) {
        return "A program is using $Folder right now (such as OneDrive syncing it). Nothing was changed: try again in " +
            'a moment.'
    }
    if ($Code -eq $script:NoService) {
        return 'PromptBackup''s service isn''t set up on this PC. Nothing was changed: run the PromptBackup setup ' +
            'again, then open PromptBackup - Allow backup copies again.'
    }
    if ($Code -eq $script:Refused) {
        return "$Folder changed while it was being allowed, or something was put in it. Nothing was changed: check " +
            'the folder, then open PromptBackup - Allow backup copies again.'
    }
    return "Windows didn't give PromptBackup access to $Folder (code $Code). Nothing was changed."
}

<#
    The Start-menu run: which folder, checked (and what is in it), the person's yes, the run with administrator rights
    ($Elevate: the folder in, its exit code out, $null when the person said no to Windows), then the copy.
    @{ Text; Icon } for the message box.
#>
function Invoke-AllowCopies([string]$Server, [scriptblock]$Confirm, [scriptblock]$Elevate, [hashtable]$Rules = @{},
        [string]$ServiceSid = (Get-ServiceSid)) {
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
    if (-not $ServiceSid) { return @{ Text = (Format-GrantRefusal $folder $script:NoService); Icon = 'Warning' } }
    $check = Test-CopyFolder -Folder $folder @Rules
    if (-not $check.Ok -and $check.Missing) {
        return @{ Text = "$folder isn't there yet. Make the folder (in File Explorer, for example), then open " +
            'PromptBackup - Allow backup copies again.'; Icon = 'Information' }
    }
    if ($check.Ok -and -not (Test-KeepsPermissions $check.Folder)) {
        return @{ Text = "$($check.Folder) is on a drive that keeps no permissions (FAT32 or exFAT, as on many USB " +
            'drives), so PromptBackup may already write there: nothing needs to be allowed.'; Icon = 'Information' }
    }
    if ($check.Ok) {
        $contents = Get-ContentsReason $check.Folder
        if ($contents) { $check = @{ Ok = $false; Reason = $contents } }
    }
    if (-not $check.Ok) {
        return @{ Text = "PromptBackup can't be allowed to write to $folder`: $($check.Reason). Choose another folder " +
            'in PromptBackup > Backup & restore.'; Icon = 'Warning' }
    }
    if (-not (& $Confirm (Get-AllowQuestion $check.Folder))) { return @{ Text = 'Nothing was changed.'; Icon = 'Information' } }
    $code = & $Elevate $check.Folder # its exit code, or @{ Code; Reason } with the run's own words
    if ($null -eq $code) {
        return @{ Text = 'Nothing was changed: Windows didn''t get your permission.'; Icon = 'Information' }
    }
    $reason = ''
    if ($code -is [hashtable]) { $reason = $code.Reason; $code = $code.Code }
    if ($code -ne 0) { return @{ Text = (Format-GrantRefusal $check.Folder $code $reason); Icon = 'Error' } }
    $copy = Format-CopyAfterAllow (Invoke-AppRequest 'POST' "$app/api/backup/copies/sync")
    return @{ Text = "Done: PromptBackup may now write to $($check.Folder), and only there.`n`n$copy"; Icon = 'Information' }
}

# Starts this script again with administrator rights (Windows asks): @{ Code (its exit code); Reason (its own words
# when it gave nothing) }, $null when the person said no.
function Start-ElevatedGrant([string]$Script, [string]$Folder) {
    $powershell = Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\v1.0\powershell.exe'
    $open = Open-ReasonPipe
    $arguments = Get-ElevatedArguments $Script $Folder $open.Name (Get-KnownFolderPaths) (Get-PathFolders)
    try {
        $process = Start-Process -FilePath $powershell -ArgumentList $arguments `
            -Verb RunAs -WindowStyle Hidden -Wait -PassThru -ErrorAction Stop
    } catch {
        $open.Pipe.Dispose()
        return $null
    }
    $reason = if ($process.ExitCode -ne 0) { Read-ReasonPipe $open } else { $open.Pipe.Dispose(); '' }
    return @{ Code = $process.ExitCode; Reason = $reason }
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
    try { $folder = ConvertFrom-FolderArgument $FolderBase64 } catch {
        Send-GrantReason $ReasonPipe 'the folder didn''t reach the run with administrator rights intact'
        exit $script:Refused
    }
    # this run's own folders, and the person's: the run with administrator rights may be another user
    $known = @(@(Get-KnownFolderPaths) + @(ConvertFrom-FolderListArgument $KnownFoldersBase64) | Select-Object -Unique)
    $path = @(@(Get-PathFolders) + @(ConvertFrom-FolderListArgument $PathFoldersBase64) | Select-Object -Unique)
    $granted = Grant-CopyFolder -Folder $folder -ServiceSid (Get-ServiceSid) -KnownFolders $known -PathFolders $path
    if ($granted.Code -ne $script:Given) { Send-GrantReason $ReasonPipe $granted.Text }
    exit $granted.Code
}

$self = $PSCommandPath
$result = Invoke-AllowCopies -Server $Server `
    -Confirm { param($question) (Show-AllowMessage $question 'Question' 'YesNo') -eq 'Yes' } `
    -Elevate { param($folder) Start-ElevatedGrant $self $folder }
[void](Show-AllowMessage $result.Text $result.Icon)
if ($result.Icon -eq 'Error') { exit 1 }
exit 0
