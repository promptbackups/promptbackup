# What deploy.ps1 passes to Cloud Run about who can sign up. What the service already has is carried forward, so a
# release never lets a blocked address back in unnoticed.
function Get-SignUpSettings {
  param([hashtable]$Existing = @{}, [int]$MaxAccounts = 0, [string]$Blocked = '')
  $most = if ($MaxAccounts -gt 0) { $MaxAccounts } elseif ($Existing['PROMPTSTORE_MAX_ACCOUNTS']) {
    [int]$Existing['PROMPTSTORE_MAX_ACCOUNTS'] } else { 100 }
  $list = if ($Blocked -eq 'none') { '' } elseif ($Blocked) { $Blocked } else { [string]$Existing['PROMPTSTORE_BLOCKED'] }
  # unquoted, PowerShell joins a,b with a space, which would block nobody
  if ($list -and $list -notmatch '^[^\s,;@]+@[^\s,;@]+(,[^\s,;@]+@[^\s,;@]+)*$') {
    throw 'give -Blocked as "a@example.com,b@example.com", in quotes and without spaces, or none'
  }
  $env = ";PROMPTSTORE_MAX_ACCOUNTS=$most"
  if ($list) { $env += ";PROMPTSTORE_BLOCKED=$list" }
  $env
}
