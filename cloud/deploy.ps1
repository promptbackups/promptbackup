# Each release: build, then deploy. -Invited is who may sign up (comma-separated addresses).
param([Parameter(Mandatory)][string]$Invited, [string]$Service = 'promptbackup-cloud',
      [string]$HostName = 'app.promptbackups.com',
      # billing (docs/cloud-billing.md): given once, later releases keep it; -NoBilling stops selling
      [string]$RazorpayKeyId = '', [string]$RazorpayPlanId = '', [switch]$AllowLive, [switch]$NoBilling,
      # legal pages (docs/legal/drafts): off until the owner approves the wording; kept by later releases
      [switch]$PublishLegal, [switch]$UnpublishLegal)
$ErrorActionPreference = 'Continue'  # gcloud reports success on stderr; exit codes are checked
$p = 'promptbackups'; $r = 'asia-south1'
Set-Location (Split-Path $PSScriptRoot)
. .\cloud\billing-settings.ps1
# what billing the service has now, read before anything is built: a release must not drop it unnoticed
$listed = gcloud run services list --region=$r --project=$p --filter="metadata.name=$Service" --format=json
if ($LASTEXITCODE) { throw 'could not read the running service: nothing deployed' }
$existing = @{}
$running = $listed | Out-String | ConvertFrom-Json
if ($running) { foreach ($v in $running.spec.template.spec.containers[0].env) { $existing[$v.name] = $v.value } }
$billing = Get-BillingSettings -Existing $existing -KeyId $RazorpayKeyId -PlanId $RazorpayPlanId `
  -AllowLive:$AllowLive -NoBilling:$NoBilling -PublishLegal:$PublishLegal -UnpublishLegal:$UnpublishLegal
if ($billing.Env -like '*PROMPTSTORE_LEGAL_PUBLISHED*') { Assert-LegalComplete .\docs\legal\drafts }
$secrets = 'DB_PASSWORD=promptbackup-db-password:latest' + $billing.Secrets
mvn -q -Prelease package
if ($LASTEXITCODE) { throw 'build or tests failed: nothing deployed' }
$image = "$r-docker.pkg.dev/$p/promptbackup/cloud:$(git rev-parse --short HEAD)"
gcloud artifacts repositories describe promptbackup --location=$r --project=$p 2>$null | Out-Null
if ($LASTEXITCODE) { gcloud artifacts repositories create promptbackup --repository-format=docker --location=$r --project=$p }
$stage = Join-Path $env:TEMP "pb-cloud-$(Get-Random)"
New-Item -ItemType Directory -Force "$stage\target", "$stage\installer" | Out-Null
Copy-Item cloud\Dockerfile, LICENSE $stage
Copy-Item installer\THIRD-PARTY-NOTICES.txt "$stage\installer"
Copy-Item target\prompt-store-*.war "$stage\target"
gcloud builds submit $stage --tag $image --project=$p
if ($LASTEXITCODE) { throw 'image build failed' }
$ip = gcloud sql instances describe promptbackup-db --project=$p --format='value(ipAddresses[0].ipAddress)'
$number = gcloud projects describe $p --format='value(projectNumber)'
# Firebase Hosting (cloud/firebase.json) serves the public address and calls the service by its other run.app name
$other = "$(gcloud run services describe $Service --region=$r --project=$p --format='value(status.url)')" -replace '^https://', ''
$hosts = (@($HostName, 'promptbackup-app.web.app', "$Service-$number.$r.run.app", $other,
  '127.0.0.1') | Where-Object { $_ }) -join ','  # 127.0.0.1: Cloud Run's startup check
$jobsUrl = "https://$Service-$number.$r.run.app/internal/jobs"
$jobs = "promptbackup-jobs@$p.iam.gserviceaccount.com"
gcloud services enable cloudscheduler.googleapis.com --project=$p
if (-not (gcloud iam service-accounts list --project=$p --filter="email=$jobs" --format='value(email)')) {
  gcloud iam service-accounts create promptbackup-jobs --display-name="PromptBackup hourly jobs" --project=$p
}
# sleeps when idle, billed per request; at most one instance, which also caps the bill
gcloud run deploy $Service --image=$image --region=$r --project=$p --allow-unauthenticated `
  --service-account="promptbackup-cloud@$p.iam.gserviceaccount.com" --network=default --subnet=default `
  --vpc-egress=private-ranges-only --startup-probe='httpGet.path=/actuator/health,periodSeconds=5,timeoutSeconds=4,failureThreshold=48' --min-instances=0 --max-instances=1 --cpu-throttling --cpu-boost --memory=2Gi `
  --set-secrets=$secrets `
  --set-env-vars="^;^DB_URL=jdbc:postgresql://${ip}:5432/promptbackup?sslmode=require;DB_USERNAME=promptbackup;PROMPTSTORE_ALLOWED_HOSTS=$hosts;PROMPTSTORE_INVITED=$Invited;PROMPTSTORE_JOBS_AUDIENCE=$jobsUrl;PROMPTSTORE_JOBS_CALLER=$jobs$($billing.Env)"
if ($LASTEXITCODE) { throw 'deploy failed' }
$verb = if (gcloud scheduler jobs list --location=$r --project=$p --filter="name~promptbackup-hourly" --format='value(name)') { 'update' } else { 'create' }
gcloud scheduler jobs $verb http promptbackup-hourly --location=$r --project=$p --schedule='0 * * * *' `
  --uri=$jobsUrl --http-method=POST --attempt-deadline=300s `
  --oidc-service-account-email=$jobs --oidc-token-audience=$jobsUrl
if ($LASTEXITCODE) { throw 'the hourly jobs were not scheduled' }
Write-Host "Roll back with: gcloud run services update-traffic $Service --to-revisions=<previous>=100 --region=$r --project=$p"
