# Running PromptBackup Cloud

`setup.ps1` creates the database once; `deploy.ps1` releases a new version. The public address is
Firebase Hosting (`firebase.json`), which forwards to Cloud Run.

## Who can sign up

Anyone with a verified address, until there are 100 accounts; people who have one can always sign in. Both settings
are kept by later releases until given again:

- `deploy.ps1 -MaxAccounts 200` changes the limit. Each free account can hold 200 MB, so 100 can fill about 20 GB.
- `deploy.ps1 -Blocked "a@example.com,b@example.com"` locks those addresses out, their sessions and tokens included.
  Give the whole list each time; `-Blocked none` empties it.

## Roll back a release

1. List the versions: `gcloud run revisions list --service=promptbackup-cloud --region=asia-south1 --project=promptbackups`
2. Send all requests to the previous one:
   `gcloud run services update-traffic promptbackup-cloud --to-revisions=<previous>=100 --region=asia-south1 --project=promptbackups`
3. Check https://app.promptbackups.com/actuator/health says `UP`.

A rollback doesn't undo database changes. Migrations only add, so the previous version still works.

## No database backups

Since 2026-12-23 the owner keeps no Cloud SQL backups, for cost: automated backups and point-in-time recovery are off.
Don't turn them on, or make on-demand ones, without the owner's word. A lost or damaged database can only be restored
to one of the backups made before that day, so what changed since would be lost. Never restore over the live database:

1. Create an empty instance (PostgreSQL 17, private IP on the `default` network).
2. `gcloud sql backups list --instance=promptbackup-db --project=promptbackups`, then
   `gcloud sql backups restore <id> --backup-instance=promptbackup-db --restore-instance=<new> --project=promptbackups`
3. Check the accounts and their `acct_<id>` schemas in the new instance.
4. Point the service at it (`DB_URL` in `deploy.ps1`), deploy, and delete the old instance only when sure.
