# promptbackups.com

The PromptBackup download site, on Google Cloud through Firebase. PromptBackup
is free, and downloading needs no account: anyone gets 100 downloads a day for the whole site
(`ANONYMOUS_DOWNLOADS_PER_DAY` in `functions/api.js`), and past that the download page asks people to sign in, which
has its own 10 a day per account. An account (**Continue with Google**, or an email address and password, confirmed
by email) is for update emails, ratings and ideas.

| Part | Firebase / Google Cloud | In this folder |
|------|-------------------------|----------------|
| Pages: product page, sign-in, download, account, license, privacy | Firebase Hosting | `src/`, built into `dist/` by `build.mjs` |
| Sign-in: Google, email and password, confirmation and password-reset emails | Firebase Authentication | `src/app/*.js` (bundled with esbuild) |
| `/api/download`, `/api/account` | Cloud Function `api` (2nd gen, us-central1), behind Hosting's `/api/**` rewrite | `functions/` |
| Accounts (`users`) and download records (`downloads`) | Firestore; browsers have no direct access (`firestore.rules`) | |
| The setup, `releases/PromptBackup-Setup-<version>.exe` | Cloud Storage (the project's default bucket); downloaded only through 5-minute signed links | `storage.rules` denies everything else |

Product pages have no scripts. The sign-in, download and account pages load only our own bundle, and Google's popup
helper for Google sign-in. No analytics.

## Work on it locally

```powershell
cd website
npm install
npm --prefix functions install
npm test               # API tests against the Auth and Firestore emulators
npm run emulators      # the whole site at http://127.0.0.1:5000, emulator UI at http://127.0.0.1:4000
```

With the emulators running, put a setup into the Storage emulator so `/download` has something to hand out:

```powershell
curl.exe -X POST -H "Authorization: Bearer owner" -H "Content-Type: application/octet-stream" `
  --data-binary "@..\installer\dist\PromptBackup-Setup-1.0.0.exe" `
  "http://127.0.0.1:9199/upload/storage/v1/b/demo-promptbackups.appspot.com/o?uploadType=media&name=releases/PromptBackup-Setup-1.0.0.exe"
```

The emulator sends no real email: confirmation links show up in the emulator UI (Authentication) and at
`http://127.0.0.1:9099/emulator/v1/projects/demo-promptbackups/oobCodes`.

## Set it up on Google Cloud (once)

Firebase project **`promptbackups`** (number 335334825987), created 2026-11-25. Steps marked *done* are done.

1. **Project and billing** (*done*): the Blaze plan (pay as you go), with a monthly budget that alerts the billing
   account's admins at 50%, 90% and 100%.
2. **Firestore** (*done*): the database is in `us-central1`, with `firestore.rules` deployed.
3. **Storage** (*done*): default bucket `gs://promptbackups.firebasestorage.app` in `us-central1` (the free tier's
   region), public access prevention enforced, `storage.rules` deployed.
4. **Authentication.**
   - **Sign-in methods** (*done*, in the Firebase console, so `npm run deploy` leaves them alone): email and
     password, and Google. Google's support address (shown on its sign-in screen) must be a Google account or a
     Google group the site's maintainer manages. The OAuth client accepts the handlers on
     `promptbackups.firebaseapp.com` and `promptbackups.com`.
   - **Authorized domains** (*done*): `promptbackups.com` was added through the Identity Toolkit admin API.
   - **Templates:** set the sender name to PromptBackup, and the action URL to
     `https://promptbackups.com/__/auth/action`.
5. **Web app config** (*done*): the web app "PromptBackup website" is in `website/firebase-config.json`. These values
   are public. `authDomain` is `promptbackups.com` (step 9), so the Google sign-in window shows our own domain.
6. **The function** (*done*): `api` runs as `335334825987-compute@developer.gserviceaccount.com`, at
   https://us-central1-promptbackups.cloudfunctions.net/api. It signs download links with that account, which has
   Token Creator on itself:

   ```powershell
   gcloud services enable iamcredentials.googleapis.com --project promptbackups
   gcloud iam service-accounts add-iam-policy-binding 335334825987-compute@developer.gserviceaccount.com `
     --member serviceAccount:335334825987-compute@developer.gserviceaccount.com `
     --role roles/iam.serviceAccountTokenCreator --project promptbackups
   ```

   IAM changes take a few minutes to reach the function; until then signing fails with
   `iam.serviceAccounts.signBlob denied`. Old build images are deleted after 1 day
   (`firebase functions:artifacts:setpolicy`).

7. **Google sign-in screen.** App name and support address are set by `firebase deploy --only auth`. In Google
   Cloud **APIs & Services → OAuth consent screen**, add the authorized domain `promptbackups.com` and the links to
   `/privacy` and `/license`.
8. **First deploy** (*done*): live at https://promptbackups.web.app. Later deploys: `npm run deploy`.
9. **The domain** (*done*, through the Firebase Hosting API): custom domains `promptbackups.com` and
   `www.promptbackups.com` (redirects to `promptbackups.com`). GoDaddy DNS: `A @ 199.36.158.100`,
   `TXT @ hosting-site=promptbackups`, `CNAME www promptbackups.web.app` (it used to be the parked page:
   `A @ Parked`, `CNAME www @`). HTTPS certificates were issued within 20 minutes; `authDomain` is now
   `promptbackups.com`, so Google's sign-in window says "continue to promptbackups.com".

## Roles and the admin page

Two roles. Every signed-in account is a **user**: it can download and manage its own account. A confirmed account
whose email address is on the admin list is the **admin**: it can also open https://promptbackups.com/admin (traffic,
downloads, the visit-to-download funnel and every account). The API checks the role on every request; the admin page
itself shows nothing without it. The account page shows each person's role.

The admin list is the Firestore document **`config/roles`**, field **`admins`** (email addresses). Manage it with:

```powershell
node website/scripts/roles.mjs list
node website/scripts/roles.mjs add-admin <email>
node website/scripts/roles.mjs remove-admin <email>
```

(or edit the document in the Firebase console). Changes apply at once, with no deploy. Browsers can't read or write
it (`firestore.rules` denies everything); only the `api` function reads it.

## Deleting an account

The sign-in is shared with PromptBackup Cloud (https://app.promptbackups.com). Before the account page deletes one, the
function asks the cloud whether it has an account for that person (`functions/cloud.js`,
`docs/adr/0012-website-account-deletion.md`). With a cloud account, only the website's data is deleted and the sign-in
stays. When the cloud can't say, nothing is deleted. So release the cloud app before a website that asks it.

A local run with the Auth emulator never asks the live cloud: nobody there has a cloud account. To try the other case,
put the address of a stand-in in `website/functions/.env.local` (git-ignored, read only by the emulators):

```
CLOUD_ACCOUNT_URL=http://127.0.0.1:8765/api/cloud-account
```

Without the Auth emulator the setting is ignored and the function asks the live cloud.

**Don't delete a user in the Firebase console** without checking first that they have no cloud account: they could never
open it again, or cancel a subscription.

## The ideas board

https://promptbackups.com/ideas: anyone can read it; signed-in, confirmed accounts suggest features (5 a day) and vote,
one vote per idea. A new idea waits for the admin's approval and only its author sees it until then; the admin's
own ideas go up at once. The admin approves, edits, sets the status (Open, Planned, Done, Not planned) or deletes ideas
in the **Ideas** section of the admin page. The board never shows who suggested an idea. Firestore: `ideas` and
`idea_votes` (see `functions/api.js`).

## Each release

1. Build and sign the setup: `installer\build.ps1 -Release -CertThumbprint <thumbprint>`.
2. Upload it, keeping the earlier files so people can go back to one:
   `gcloud storage cp installer\dist\PromptBackup-Setup-<version>.exe gs://promptbackups.firebasestorage.app/releases/`
3. `cd website; npm run deploy`. The build records the new file in `functions/release.json`, so the function hands
   out the new version from then on.
4. Download from the live site, and compare `Get-FileHash` with the SHA-256 shown on the download page.

## What it costs

Within the free tier at first: Hosting (10 GB a month), Functions (2 million calls a month) and Firestore cover a
small site. The setup is about 82 MB, and Cloud Storage includes 100 GB of downloads a month from North America
(roughly 1,200 downloads). After that, each download costs about one US cent. Each account can download 10 times a
day. The budget alert from step 1 warns you about anything unusual.
