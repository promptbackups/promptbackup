# Delivery: release, check, roll back

How the three things PromptBackup ships get out, and how to take them back. What to watch afterwards:
[monitoring](monitoring.md).

The maintainers keep a record of each release outside this repository (agents: plane state `delivery/RELEASES.md`):
commit, revisions, setup SHA-256 and how to roll that release back. Read its newest entries first.

Commands are for Windows PowerShell, from the repository root unless they `cd`. Every deploy needs the owner's
approval.

| What | Where it runs | Released with |
|---|---|---|
| Windows setup | People's PCs; the file is in `gs://promptbackups.firebasestorage.app/releases/` | Upload, then a website deploy |
| Website, https://promptbackups.com | Firebase Hosting, Cloud Function `api` (us-central1), Firestore and Storage rules | `npm run deploy` in `website` |
| Cloud app, https://app.promptbackups.com (invite-only) | Cloud Run `promptbackup-cloud` (asia-south1), Cloud SQL `promptbackup-db` | `cloud/deploy.ps1` |

All of it is in the Google Cloud project `promptbackups`.

## Scripts

Two scripts do the steps below. Both need a clean tree in which `pom.xml` and `installer/PromptBackup.iss` name the
same version, stop at the first failure, and take `-DryRun` (print every command, change nothing) and `-Source <tree>`
(default: the repository they are in), e.g. a release worktree. A dry run does not ask anything outside this PC, so it
checks only what the PC can tell.

```powershell
# build: tests, Windows setup, Docker image for amd64 and arm64 (not pushed), website
powershell -ExecutionPolicy Bypass -File scripts\release-build.ps1
# publish: one step or several, always in this order
powershell -ExecutionPolicy Bypass -File scripts\release-deploy.ps1 -Step Cloud,Docker,Installer,Website,Main -DryRun
```

- Before publishing, push the commit and wait for GitHub's Checks to pass ([Before any release](#before-any-release)).
  `-Step Main` only warns when it knows of no successful run.
- `release-build.ps1` can leave parts out: `-SkipTests`, `-SkipSetup` (keep the setup that was tested), `-SkipDocker`,
  `-SkipWebsite`.
- With a new Docker image: `-Step Docker` first, then set `DOCKER_VERSION` in `website/build.mjs`, commit and push,
  wait for the Checks, and only then `-Step Website`. The scripts commit nothing.
- The setup and the image are published only when they can be traced to the release's code: `release-build.ps1`
  records the setup's commit and SHA-256 next to it, and labels the image with the commit. For one without, or one that
  differs, pass the hash that was tested: `-TestedSetupSha256 <SHA-256>` or `-TestedImageDigest sha256:<digest>`.
- `-Step Cloud` keeps the invited list the service has, without printing it (to change the list, use
  `cloud\deploy.ps1`, [below](#cloud-app)). It does not deploy code that already serves. It stops when it can't tell
  what is live; `-AllowUnknownLive` overrides that once you have found out.
- `-Step Website` publishes only over a cloud that serves this release's code (`src`, `pom.xml`, `cloud/Dockerfile`) to
  everybody.
- Each step prints its rollback commands. Run them one line at a time and replace the words in capitals
  (`PREVIOUS_...`) from the release record. The notes on rolling back below still apply.
- The scripts keep `gcloud` from writing log files, which would hold the invited addresses.
- Not in the scripts: trying the Docker image (also over the previous version) before it is pushed, the signed-in
  checks, the browser download, and the release record.
- Their own checks, with stand-ins for every release tool, so that nothing is built or published:
  `powershell -ExecutionPolicy Bypass -File scripts\test\release-scripts.tests.ps1`

## Order

- **Upload a setup before deploying the website.** The site hands out the file its build saw. If that file is not in
  the bucket, the download answers 503.
- **Deploy the cloud before releasing a desktop feature that talks to it**, such as Sync to cloud. 1.29.0's **Remove
  the cloud copy** needs `POST /api/sync/remove-made`.
- **Deploy the cloud before the website.** Before the website deletes an account it asks the cloud
  `GET /api/cloud-account` ([ADR 0012](adr/0012-website-account-deletion.md)).
- **While that website is live, don't roll the cloud back past the first build that answers it** (the first with
  PBACKUP-45): the website would refuse every account deletion. Roll the website back first.
- **After a cloud deploy**, this answers 401 (asked without a token):

  ```powershell
  curl.exe -s -o NUL -w "%{http_code}" https://app.promptbackups.com/api/cloud-account
  ```

- **A website deploy publishes every page and legal text of its commit.** Don't deploy a commit that describes
  something that is not live yet.
- **Push a Docker image before raising `DOCKER_VERSION`** in `website/build.mjs`: the site's Kubernetes file names it.

## Before any release

1. Work in a clean worktree of the commit to ship. The builds take the files on disk, and the cloud image is tagged with
   `HEAD`.
2. Write down what is live now ([before and after](monitoring.md#before-and-after-a-release)). That is what you roll
   back to.
3. Run the tests. Docker must be running.

   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1 -Url http://localhost:18081
   ```

   It runs the Java, page, extension, installer-script and service-host checks. It also runs smoke tests against
   whatever answers at `-Url`: give it a throwaway instance, never one with real chats. With nothing there they are
   skipped. The default, port 18080, is where an installed PromptBackup listens.

   For the website (needs a setup file in `installer\dist`, firebase-tools 15 and Java 21, as CI has them):

   ```powershell
   cd website
   npm ci
   npm ci --prefix functions
   node build.mjs --emulators
   npm test
   cd ..
   ```

   For the cloud: `powershell -ExecutionPolicy Bypass -File cloud\test\billing-settings.tests.ps1`
4. Push the commit and wait for GitHub's Checks to pass: `gh run list --workflow checks.yml --limit 5`. Checks also
   builds the setup, installs it, and updates 1.9.0 to it. Don't run `installer\test\setup-e2e.ps1` on your own PC: it
   installs PromptBackup for real.
5. Ask the owner first about new website data, a changed legal text, or anything that touches the
   [promises](legal/README.md).

## Windows setup

1. Raise the version in `pom.xml` (project version) and `installer/PromptBackup.iss` (`AppVersion`). Write
   `docs/release-notes/<version>.md`. Commit.
2. Build (needs Maven and Inno Setup 6). The build runs no tests.

   ```powershell
   powershell -ExecutionPolicy Bypass -File installer\build.ps1
   ```

   The result is `installer\dist\PromptBackup-Setup-<version>.exe`, unsigned. `-Release -CertThumbprint` signs it; it is
   not used until there is a code-signing certificate.
3. Upload. A released file never changes: for a fix, raise the version.

   ```powershell
   gcloud storage cp --no-clobber installer\dist\PromptBackup-Setup-<version>.exe gs://promptbackups.firebasestorage.app/releases/
   ```

4. Check that the upload is the file you built: size and MD5 must match.

   ```powershell
   gcloud storage objects describe gs://promptbackups.firebasestorage.app/releases/PromptBackup-Setup-<version>.exe --format="value(size,md5_hash)"
   (Get-Item installer\dist\PromptBackup-Setup-<version>.exe).Length
   gcloud storage hash installer\dist\PromptBackup-Setup-<version>.exe --skip-crc32c --format="value(md5_hash)"
   ```

5. Deploy the website (below). From then on people get the new file.

Installed PCs do not update themselves: people run the newer setup, which keeps their data. The Microsoft Store is a
separate step, only on the owner's word ([Store guide](store/microsoft-store.md)). The Docker image is separate too
([Docker](../docker/README.md)).

## Website

For a new setup, or a change of pages or legal text. Setting it up: [website/README.md](../website/README.md).

1. `installer\dist` must hold the setup the site should offer: the build takes the newest file there. For a change of
   pages only, fetch the live one:

   ```powershell
   New-Item -ItemType Directory -Force installer\dist
   gcloud storage cp gs://promptbackups.firebasestorage.app/releases/PromptBackup-Setup-<version>.exe installer\dist\
   ```

2. See what else would go live, against the commit that is live now (release record):

   ```powershell
   git diff <live commit> HEAD --stat -- website docs/legal docker k8s integrations installer/THIRD-PARTY-NOTICES.txt src/main/resources/static/markdown.js
   ```

3. Deploy:

   ```powershell
   cd website
   npm ci
   npm ci --prefix functions
   npm run deploy
   ```

   It builds the pages and `functions/release.json`, then deploys Hosting, the function, and the Firestore and Storage
   rules. Sign-in settings are kept in the Firebase console and are left alone. Two build warnings are expected: no
   `--chrome` address, and (when the setup is newer than the Docker image) `DOCKER_VERSION`.

### Check live

- `/` and `/download` show the new version, size and SHA-256.
- `/privacy` shows the new "Last updated" date, if the text changed.
- Every address in [monitoring](monitoring.md#website) answers as listed.
- Download from https://promptbackups.com/download in a browser. `Get-FileHash <file>` must give the SHA-256 on the
  page. Delete the file. This uses one of the day's downloads. (curl without an account is treated as a bot.)
- After a new setup, the function `api` has a new revision. Its logs show no errors for 3 to 5 minutes.

### Roll back

Deploy the previous release again.

```powershell
git worktree add .claude\worktrees\rollback <previous release commit>
New-Item -ItemType Directory -Force .claude\worktrees\rollback\installer\dist
gcloud storage cp gs://promptbackups.firebasestorage.app/releases/PromptBackup-Setup-<previous>.exe .claude\worktrees\rollback\installer\dist\
Get-FileHash .claude\worktrees\rollback\installer\dist\PromptBackup-Setup-<previous>.exe
cd .claude\worktrees\rollback\website
npm ci
npm ci --prefix functions
npm run deploy
```

The hash must be the one in the release record; check it before the deploy. Then check live, for the previous version.

A rollback does not undo:

- PCs already updated stay on the new version, and their database changes stay. Fix them with a new, higher version.
- Legal text goes back with the site, while updated PCs keep the new behaviour. Tell the owner.

## Cloud app

Needs `gcloud` signed in to the project, Maven, Java 21, Docker (the script runs the tests) and the full list of
invited addresses. `cloud/setup.ps1` made the database and secret once; don't run it again.

### Before

- The commit you deploy must hold what is live. To find the live commit, take the serving revision, then its image
  digest, then the tag with that digest:

  ```powershell
  gcloud run services describe promptbackup-cloud --region=asia-south1 --project=promptbackups --format="value(status.traffic[].revisionName,status.traffic[].percent)"
  gcloud run revisions describe <revision> --region=asia-south1 --project=promptbackups --format="value(spec.containers[0].image)"
  gcloud artifacts docker images list asia-south1-docker.pkg.dev/promptbackups/promptbackup/cloud --include-tags --project=promptbackups
  git merge-base --is-ancestor <live commit> HEAD; $LASTEXITCODE
  ```

  `0` means the live commit is in yours.
- Migrations only add, and one that has run is never edited. Numbering:
  [ADR 0009](adr/0009-migrations-per-edition.md). They run at start-up; each account's schema is brought up to date on
  its first request.

### Deploy

```powershell
powershell -ExecutionPolicy Bypass -File cloud\deploy.ps1 -Invited "<address>,<address>"
```

- **Keep the quotes.** Calling `.\cloud\deploy.ps1 -Invited a,b` without them joins the addresses with a space, and
  nobody can sign in.
- **Give the whole list every time.** An address left off can no longer sign in, and its tokens stop working.
- The script sets every setting again: one added by hand on the service is lost. Billing settings are carried over
  ([cloud billing](cloud-billing.md)).
- It builds and tests, builds the image with Cloud Build (tagged with the commit), deploys, and updates the hourly job.
- It does not deploy Firebase Hosting (`cloud/firebase.json`, which forwards the public address to the service). That
  is only needed when that file changes. The command for it is not recorded.

### Check live

- Health is `UP` and signed-out requests answer as listed in [monitoring](monitoring.md#cloud-app).
- The new revision has all the traffic. After an earlier rollback it does not, until you run:

  ```powershell
  gcloud run services update-traffic promptbackup-cloud --to-latest --region=asia-south1 --project=promptbackups
  ```

- The setting names are the same as before. This prints names only; never print the values, they include addresses:

  ```powershell
  gcloud run revisions describe <revision> --region=asia-south1 --project=promptbackups --format="value(spec.containers[0].env[].name)"
  ```

- No new 5xx or `ERROR` lines, and a clean start-up ([logs](monitoring.md#logs-1)).
- At the next full hour the [hourly job](monitoring.md#hourly-job) answers 204 on the new revision, with no failure
  lines.
- These checks do not sign in. Try saving, search, Download everything and desktop sign-in with an invited account.

### Roll back

```powershell
gcloud run revisions list --service=promptbackup-cloud --region=asia-south1 --project=promptbackups
gcloud run services update-traffic promptbackup-cloud --to-revisions=<previous>=100 --region=asia-south1 --project=promptbackups
```

Then health must be `UP`. The list prints who deployed: don't paste it anywhere.

- Read the release record's rollback note first: what comes back, and what else to do.
- A revision keeps the settings it was deployed with, the invited list included.
- A build without `POST /api/sync/remove-made` (before 1.29.0) makes **Remove the cloud copy** fail on updated PCs, and
  does not mark what sync sends while it serves: a later removal leaves those chats and notes there.
- Database changes stay. There are no new database backups ([cloud/README.md](../cloud/README.md#no-database-backups)),
  so don't plan on restoring.
- Going back past the image tagged `88f557d`, the first one deployed with desktop sign-in: an older build ignores what
  a token is limited to, so sync-only tokens get full access. Revoke them at once:
  `update cloud.api_token set revoked_at = now() where scope = 'sync' and revoked_at is null;`
  The database has a private address only; how to run SQL on it is not recorded.
- Traffic now stays on that revision until you run `--to-latest` or `--to-revisions` again.

## After

Add to the release record: version, commit, revisions, time, test results, setup size, SHA-256 and MD5, what was
checked, and how to roll back. Then mark the shipped stories as deployed.
