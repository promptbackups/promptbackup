# What deploy.ps1 passes to Cloud Run for billing. Cloud Run is given the whole environment on every release, so what
# the service already has is carried forward unless said otherwise.
function Get-BillingSettings {
  param([hashtable]$Existing = @{}, [string]$KeyId = '', [string]$PlanId = '', [string]$YearlyPlanId = '',
    [switch]$AllowLive, [switch]$NoBilling)
  $given = [bool]($KeyId -or $PlanId -or $YearlyPlanId)
  $key = if ($KeyId) { $KeyId } else { [string]$Existing['RAZORPAY_KEY_ID'] }
  $plan = if ($PlanId) { $PlanId } else { [string]$Existing['RAZORPAY_PLAN_ID'] }
  $yearly = if ($YearlyPlanId) { $YearlyPlanId } else { [string]$Existing['RAZORPAY_YEARLY_PLAN_ID'] }
  $live = [bool]$AllowLive -or $Existing['PROMPTSTORE_BILLING_ALLOW_LIVE'] -eq 'true'
  # -NoBilling stops selling. The keys stay, so whoever already subscribes can still cancel and delete their account.
  if ($NoBilling) { $plan = ''; $yearly = ''; $live = $false }
  elseif ($given -and -not ($key -and $plan)) { throw 'give -RazorpayKeyId and -RazorpayPlanId together' }
  if (-not $key) { return @{ Env = ''; Secrets = '' } }
  $env = ";RAZORPAY_KEY_ID=$key"
  if ($plan) { $env += ";RAZORPAY_PLAN_ID=$plan" }
  if ($yearly) { $env += ";RAZORPAY_YEARLY_PLAN_ID=$yearly" }
  if ($live) { $env += ';PROMPTSTORE_BILLING_ALLOW_LIVE=true' }
  @{ Env = $env; Secrets = ',RAZORPAY_KEY_SECRET=promptbackup-razorpay-key-secret:latest' +
      ',RAZORPAY_WEBHOOK_SECRET=promptbackup-razorpay-webhook-secret:latest' }
}
