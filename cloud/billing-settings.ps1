# What deploy.ps1 passes to Cloud Run for billing and the legal pages. Cloud Run is given the whole environment on every release, so what
# the service already has is carried forward unless said otherwise.
function Get-BillingSettings {
  param([hashtable]$Existing = @{}, [string]$KeyId = '', [string]$PlanId = '', [switch]$AllowLive, [switch]$NoBilling,
        [switch]$PublishLegal, [switch]$UnpublishLegal)
  $legal = if (-not $UnpublishLegal -and ($PublishLegal -or $Existing['PROMPTSTORE_LEGAL_PUBLISHED'] -eq 'true')) {
    ';PROMPTSTORE_LEGAL_PUBLISHED=true' } else { '' }
  $given = [bool]($KeyId -or $PlanId)
  $key = if ($KeyId) { $KeyId } else { [string]$Existing['RAZORPAY_KEY_ID'] }
  $plan = if ($PlanId) { $PlanId } else { [string]$Existing['RAZORPAY_PLAN_ID'] }
  $live = [bool]$AllowLive -or $Existing['PROMPTSTORE_BILLING_ALLOW_LIVE'] -eq 'true'
  # -NoBilling stops selling. The keys stay, so whoever already subscribes can still cancel and delete their account.
  if ($NoBilling) { $plan = ''; $live = $false }
  elseif ($given -and -not ($key -and $plan)) { throw 'give -RazorpayKeyId and -RazorpayPlanId together' }
  if (-not $key) { return @{ Env = $legal; Secrets = '' } }
  $env = ";RAZORPAY_KEY_ID=$key"
  if ($plan) { $env += ";RAZORPAY_PLAN_ID=$plan" }
  if ($live) { $env += ';PROMPTSTORE_BILLING_ALLOW_LIVE=true' }
  @{ Env = $env + $legal; Secrets = ',RAZORPAY_KEY_SECRET=promptbackup-razorpay-key-secret:latest' +
      ',RAZORPAY_WEBHOOK_SECRET=promptbackup-razorpay-webhook-secret:latest' }
}

# Publishing with a gap the owner still has to fill would put "[OWNER: ...]" on a public page.
function Assert-LegalComplete([string]$Drafts) {
  $gaps = Select-String -Path (Join-Path $Drafts 'cloud-*.md') -Pattern '\[OWNER|DRAFT, not published' -List
  if ($gaps) { throw "not ready to publish, gaps or the DRAFT note left in: $($gaps.Filename -join ', ')" }
}
