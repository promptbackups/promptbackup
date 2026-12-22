# Once: the database, the secret and the private network for PromptBackup Cloud. This starts a monthly bill.
$ErrorActionPreference = 'Continue'  # gcloud reports success on stderr; exit codes are checked
$p = 'promptbackups'; $r = 'asia-south1'
function Invoke-Gcloud { gcloud @args --project $p; if ($LASTEXITCODE) { throw "gcloud failed: $args" } }

Invoke-Gcloud services enable run.googleapis.com sqladmin.googleapis.com secretmanager.googleapis.com `
  servicenetworking.googleapis.com compute.googleapis.com artifactregistry.googleapis.com cloudbuild.googleapis.com
# Cloud SQL has a private address only; Cloud Run reaches it over the project's network
if (-not (gcloud compute addresses list --global --project $p --format="value(name)" `
    --filter="name=google-managed-services-default")) {
  Invoke-Gcloud compute addresses create google-managed-services-default --global --purpose=VPC_PEERING `
    --prefix-length=20 --network=default
}
if (-not (gcloud services vpc-peerings list --network=default --project $p --format="value(peering)")) {
  Invoke-Gcloud services vpc-peerings connect --service=servicenetworking.googleapis.com `
    --ranges=google-managed-services-default --network=default
}
Invoke-Gcloud sql instances create promptbackup-db --database-version=POSTGRES_17 --edition=enterprise `
  --tier=db-f1-micro --region=$r --network=default --no-assign-ip --storage-size=10 --storage-auto-increase `
  --backup-start-time=20:00 --enable-point-in-time-recovery --deletion-protection
Invoke-Gcloud sql databases create promptbackup --instance=promptbackup-db
$bytes = New-Object byte[] 24; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$password = [Convert]::ToBase64String($bytes) -replace '[+/=]', 'x'
Invoke-Gcloud sql users create promptbackup --instance=promptbackup-db --password=$password
$file = New-TemporaryFile
try {
  [IO.File]::WriteAllText($file, $password)
  Invoke-Gcloud secrets create promptbackup-db-password --data-file=$file
} finally { Remove-Item $file }
Invoke-Gcloud iam service-accounts create promptbackup-cloud --display-name="PromptBackup Cloud"
Invoke-Gcloud secrets add-iam-policy-binding promptbackup-db-password --role=roles/secretmanager.secretAccessor `
  --member="serviceAccount:promptbackup-cloud@$p.iam.gserviceaccount.com"
