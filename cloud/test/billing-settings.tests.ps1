# What deploy.ps1 passes to Cloud Run for billing. Run: powershell -File cloud\test\billing-settings.tests.ps1
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\billing-settings.ps1')
$failed = 0
function Test-Case([string]$name, [scriptblock]$check) {
  try { if (& $check) { "ok - $name" } else { "not ok - $name"; $script:failed++ } }
  catch { "not ok - $name : $_"; $script:failed++ }
}
$live = @{ RAZORPAY_KEY_ID = 'rzp_live_a'; RAZORPAY_PLAN_ID = 'plan_a'; PROMPTSTORE_BILLING_ALLOW_LIVE = 'true' }

Test-Case 'nothing given, nothing there: no billing' {
  $s = Get-BillingSettings -Existing @{}
  $s.Env -eq '' -and $s.Secrets -eq ''
}
Test-Case 'nothing given: what the service has is carried forward' {
  $s = Get-BillingSettings -Existing $live
  $s.Env -eq ';RAZORPAY_KEY_ID=rzp_live_a;RAZORPAY_PLAN_ID=plan_a;PROMPTSTORE_BILLING_ALLOW_LIVE=true' -and
    $s.Secrets -like ',RAZORPAY_KEY_SECRET=*,RAZORPAY_WEBHOOK_SECRET=*'
}
Test-Case 'a new plan replaces the old and keeps the rest' {
  (Get-BillingSettings -Existing $live -PlanId 'plan_b').Env -like '*=rzp_live_a;RAZORPAY_PLAN_ID=plan_b;*ALLOW_LIVE=true'
}
Test-Case '-AllowLive is passed on' {
  (Get-BillingSettings -Existing @{} -KeyId 'rzp_live_a' -PlanId 'plan_a' -AllowLive).Env -like '*ALLOW_LIVE=true'
}
Test-Case '-NoBilling stops selling but keeps the keys, so subscribers can still cancel' {
  $s = Get-BillingSettings -Existing $live -NoBilling
  $s.Env -eq ';RAZORPAY_KEY_ID=rzp_live_a' -and $s.Secrets -like '*RAZORPAY_KEY_SECRET=*'
}
Test-Case 'a key without a plan the first time is refused' {
  try { Get-BillingSettings -Existing @{} -KeyId 'rzp_test_a' | Out-Null; $false } catch { $true }
}
Test-Case 'legal pages stay off unless published, and once published stay so' {
  $off = Get-BillingSettings -Existing @{}
  $on = Get-BillingSettings -Existing @{} -PublishLegal
  $kept = Get-BillingSettings -Existing @{ PROMPTSTORE_LEGAL_PUBLISHED = 'true' }
  $back = Get-BillingSettings -Existing @{ PROMPTSTORE_LEGAL_PUBLISHED = 'true' } -UnpublishLegal
  $off.Env -eq '' -and $on.Env -eq ';PROMPTSTORE_LEGAL_PUBLISHED=true' -and $kept.Env -eq $on.Env -and $back.Env -eq ''
}
Test-Case 'a draft with a gap left in it cannot be published' {
  $dir = Join-Path $env:TEMP "pb-legal-$(Get-Random)"; New-Item -ItemType Directory $dir | Out-Null
  Set-Content "$dir\cloud-terms.md" 'Operator: [OWNER: address]'
  $refused = try { Assert-LegalComplete $dir; $false } catch { $true }
  Set-Content "$dir\cloud-terms.md" 'Operator: someone'
  Assert-LegalComplete $dir
  Remove-Item -Recurse -Force $dir
  $refused
}
if ($failed) { throw "$failed failed" }
