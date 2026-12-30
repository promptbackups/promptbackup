# What deploy.ps1 passes to Cloud Run about who can sign up. Run: powershell -File cloud\test\signup-settings.tests.ps1
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\signup-settings.ps1')
$failed = 0
function Test-Case([string]$name, [scriptblock]$check) {
  try { if (& $check) { "ok - $name" } else { "not ok - $name"; $script:failed++ } }
  catch { "not ok - $name : $_"; $script:failed++ }
}
$live = @{ PROMPTSTORE_MAX_ACCOUNTS = '250'; PROMPTSTORE_BLOCKED = 'a@b.test'; PROMPTSTORE_INVITED = 'old@b.test' }

Test-Case 'nothing given, nothing there: 100 accounts, nobody blocked' {
  (Get-SignUpSettings -Existing @{}) -eq ';PROMPTSTORE_MAX_ACCOUNTS=100'
}
Test-Case 'nothing given: the limit and block list are kept, the old invitation list is not' {
  (Get-SignUpSettings -Existing $live) -eq ';PROMPTSTORE_MAX_ACCOUNTS=250;PROMPTSTORE_BLOCKED=a@b.test'
}
Test-Case 'given values replace the old' {
  (Get-SignUpSettings -Existing $live -MaxAccounts 300 -Blocked 'c@b.test,d@b.test') -eq
    ';PROMPTSTORE_MAX_ACCOUNTS=300;PROMPTSTORE_BLOCKED=c@b.test,d@b.test'
}
Test-Case '-Blocked none empties the list' {
  (Get-SignUpSettings -Existing $live -Blocked 'none') -eq ';PROMPTSTORE_MAX_ACCOUNTS=250'
}
Test-Case 'addresses joined with a space are refused' {
  try { Get-SignUpSettings -Existing @{} -Blocked 'a@b.test c@b.test' | Out-Null; $false } catch { $true }
}
if ($failed) { throw "$failed failed" }
