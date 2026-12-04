# Signature check of a build's program files, dot-sourced by build.ps1 (and installer\test\installer-scripts.tests.ps1).
# The Microsoft Store (policy 10.2.9) accepts a setup only when it and every program file in it carry a valid signature
# from a certificate authority in the Microsoft Trusted Root Program: a signature of their own (Authenticode), not one
# that only Windows' catalog of its own files vouches for.

$script:ProgramFileTypes = '.exe', '.dll', '.sys', '.ocx', '.cpl', '.scr', '.drv'

# The program files under $Dir without a valid signature of their own: objects with Path (relative to $Dir) and Status.
function Find-UnsignedFiles([string]$Dir, [scriptblock]$GetSignature = { param($Path) Get-AuthenticodeSignature -LiteralPath $Path }) {
    $root = (Resolve-Path -LiteralPath $Dir).Path.TrimEnd('\')
    Get-ChildItem -LiteralPath $root -Recurse -File | Where-Object { $_.Extension -in $script:ProgramFileTypes } | ForEach-Object {
        $signature = & $GetSignature $_.FullName
        $status = "$($signature.Status)"
        if ($status -ne 'Valid' -or "$($signature.SignatureType)" -ne 'Authenticode') {
            if ($status -eq 'Valid') { $status = "Valid ($($signature.SignatureType))" }
            [pscustomobject]@{ Path = $_.FullName.Substring($root.Length + 1); Status = $status }
        }
    }
}
