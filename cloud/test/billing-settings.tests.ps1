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
$both = $live + @{ RAZORPAY_YEARLY_PLAN_ID = 'plan_y' }
Test-Case 'the yearly plan is added to what is there' {
  (Get-BillingSettings -Existing $live -YearlyPlanId 'plan_y').Env -like '*;RAZORPAY_PLAN_ID=plan_a;RAZORPAY_YEARLY_PLAN_ID=plan_y;*'
}
Test-Case 'a later release keeps the yearly plan' {
  (Get-BillingSettings -Existing $both).Env -like '*;RAZORPAY_YEARLY_PLAN_ID=plan_y;*'
}
Test-Case '-NoBilling stops selling the year too' {
  (Get-BillingSettings -Existing $both -NoBilling).Env -eq ';RAZORPAY_KEY_ID=rzp_live_a'
}
Test-Case 'a yearly plan alone, with no billing there, is refused' {
  try { Get-BillingSettings -Existing @{} -YearlyPlanId 'plan_y' | Out-Null; $false } catch { $true }
}
if ($failed) { throw "$failed failed" }
