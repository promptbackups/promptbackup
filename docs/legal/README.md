# Legal documents

PromptBackup is free software under the GNU General Public License, version 3 or later ([`LICENSE`](../../LICENSE)).
These texts are not legal advice.

| Document | Where it appears |
|----------|------------------|
| [`LICENSE`](../../LICENSE) | the setup's license page; installed next to the app as `LICENSE.txt`; in the Docker image |
| [`license.md`](license.md) | the website's `license.html` (made by `website/build.mjs`): what the license allows, in plain words |
| [`privacy-policy.md`](privacy-policy.md) | the website's `privacy.html` (made by `website/build.mjs`); also the privacy-policy link in store listings |
| [`cloud/`](cloud) | PromptBackup Cloud: `https://app.promptbackups.com/legal/<terms, privacy, contact or about>`, linked from its sign-in and account pages. [`drafts/`](drafts) holds pricing, refunds and delivery, not published until Pro goes on sale |
| [`installer/THIRD-PARTY-NOTICES.txt`](../../installer/THIRD-PARTY-NOTICES.txt) | installed next to the app; published on the website. The parts PromptBackup bundles, their licenses, and the LGPL source offer |

The source code is at https://github.com/promptbackups/promptbackup: `license.md`, the website's pages and `THIRD-PARTY-NOTICES.txt` link it.
The website FAQ says the setup isn't signed yet: change it when signed releases start.

## Promises these documents make

The code currently keeps every one of these. If the code changes, change the documents too:

- **The app sends nothing over the internet unless you turn on Sync to cloud** (off until you sign in and confirm).
  Then it sends your chats and notes to your PromptBackup Cloud account, and your computer's name when you sign in. No
  telemetry, no update check, and the UI loads no outside resources. If anything more is ever sent, such as an update
  check or crash reports, the privacy policy must say so first.
- **The extension sends what it reads only to `localhost`**, to a PromptBackup on the local network that the user
  chose, or to PromptBackup Cloud (`https://app.promptbackups.com`) with a token the user pasted. It reads an answer or
  a selection only when the user clicks Save. **Insert prompt** asks for the library only when the user opens it, and
  looks at the chat box only to add the picked prompt and check that it arrived (`chrome-extension/content/insert.js`).
  The extension copies other sites' files with cookies only after the optional permission is granted.
- **The website has no tracking cookies or third-party analytics.** It counts page views per page and day, plus the
  referring site's host name (`website/src/app/hit.js`, `/api/hit`): no cookies, no IP addresses, skipped under Global
  Privacy Control / Do Not Track. Anything more must be described in the privacy policy first.
- **Website accounts keep only what the privacy policy lists:** email address, sign-in method, sign-up and sign-in
  times, downloads (date, version, file) and the update-email choice (`website/functions/api.js`). Deleting an account
  removes the person at once, except that with a PromptBackup Cloud account the sign-in and email address are kept,
  because that account signs in with them ([ADR 0012](../adr/0012-website-account-deletion.md)). A new field, or a new
  use such as marketing emails, needs the policy changed first.
