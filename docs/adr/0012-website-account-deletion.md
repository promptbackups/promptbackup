# 12. Deleting a website account when the cloud uses the same sign-in

- Status: accepted (PBACKUP-45)
- Date: 2026-12-24

## Context

promptbackups.com and PromptBackup Cloud use one Firebase sign-in. A cloud account is keyed on its user id, so
`DELETE /api/account` on the website, which deleted the sign-in, left the cloud account, its chats and any subscription
with no way in. A new sign-in with the same address gets a new user id and does not find them.

## Decision

The website asks the cloud before it deletes a sign-in.

| Option | For | Against |
| --- | --- | --- |
| **Ask the cloud app with the person's own ID token (chosen)** | No new secret, setting or data; the token already proves who is asking; asking makes nothing | The cloud must be reachable; it must be released before the website |
| The cloud marks its people in Firebase (a custom claim or a Firestore document) | The website needs no call | The cloud needs write access to the shared project; existing accounts need backfilling; a mark can drift |
| The website never deletes the sign-in | Website only | Changes what deleting does for everyone without a cloud account |

1. `GET /api/cloud-account` (cloud) takes a Firebase ID token and answers `{"account": …, "paying": …}`. It creates
   nothing, ignores the invitation list (an account taken off it is still there) and is never cached. `paying` is a
   subscription that can still charge, read from our database, so it needs no Razorpay keys.
2. The website function forwards the caller's token (`functions/cloud.js`). Only a whole 200 answer counts: an error,
   a timeout, a redirect or any other body means nothing is deleted (503, "try again").
3. With a cloud account the website's data is deleted and the sign-in stays. The request says `?keepSignIn=true`,
   which the account page sends after telling the person. When the request and the cloud disagree, either way round,
   the answer is 409, nothing is deleted and the page asks again. With a subscription the page also says that this
   does not cancel it.
4. With no cloud account the person sees the same question as before and everything goes. The cloud is asked a second
   time, after the website's data is deleted and just before the sign-in: an account made in the meantime keeps the
   sign-in, and so does no answer (503, saying the rest is deleted; choosing Delete again finishes).
5. The cloud counts these questions per person, once their token checked out, because the website's one function asks
   for everyone. Only refused tokens are counted per address.

## Consequences

- Release the cloud first. Against a cloud without the address, the website deletes nothing for anyone.
- While the cloud is down or slow to wake (it sleeps when idle; the check waits 25 seconds), website accounts can't be
  deleted until a later try.
- Removing the sign-in after a cloud account takes two steps: delete the cloud account, then the website account.
- The check covers the website's own button. Deleting a user by hand in the Firebase console still strands a cloud
  account (website/README.md).
- A cloud account made between the second answer and the sign-in's removal, a fraction of a second, would still be
  stranded; it takes the person signing in to the cloud while deleting. Closing that needs both apps to agree on a lock,
  which is not worth it.
- Someone taken off the invitation list keeps the sign-in but cannot sign in to the cloud, so to cancel or delete there
  they have to write to us. The page says so.
