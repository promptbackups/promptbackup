# Cloud billing: setting it up

Free holds 1,000 chats and 200 MB; Pro is Rs 499 a month, tax included, with unlimited chats and 2 GB. Design:
[`adr/0006-cloud-billing.md`](adr/0006-cloud-billing.md). Billing is off until all four Razorpay values are set:
then nothing can be bought and nobody is held to a number of chats.

## Test mode (no real money)

1. In the Razorpay dashboard, in **Test mode**: create API keys, and a plan (monthly, every 1 month, Rs 499, INR).
   Upgrading is refused while the plan's amount differs from the price setting.
2. Add a webhook to `https://app.promptbackups.com/internal/razorpay` with a new secret, for every `subscription.*`
   event.
3. Put the two secrets in Secret Manager, never in a file or a command line you keep:
   `promptbackup-razorpay-key-secret` and `promptbackup-razorpay-webhook-secret`. Give the service account
   `promptbackup-cloud@promptbackups.iam.gserviceaccount.com` the role `roles/secretmanager.secretAccessor` on both.
4. Deploy with `cloud/deploy.ps1 -Invited <emails> -RazorpayKeyId rzp_test_... -RazorpayPlanId plan_...`.
   Later releases keep these from the running service; give a parameter only to change it.

## Check in test mode before relying on it

Automated tests use a stand-in for Razorpay. With real test keys, check:

- Upgrade, pay, and see Pro, the next charge date and a receipt.
- A webhook arrives and is accepted (Razorpay dashboard shows 200) through the public address.
- A failed renewal shows the warning; the link on it fixes the payment.
- Cancel, then subscribe again while still paid: the first charge is dated when the paid time ends.
- Delete an account that has only opened checkout and closed it: Razorpay must accept cancelling a subscription in
  the `created` state, or that account can't be deleted.
- Delete an account that has cancelled: deletion succeeds.

## Before real payments (the owner's decisions)

- Approved and published price, terms, refund and privacy pages (PBACKUP-43); Razorpay account verification.
- Remove the test subscriptions, or live keys can't read them and test accounts stay Pro:
  `delete from cloud.subscription;`
- Then set live secrets, webhook and plan, and deploy once with `-AllowLive` and the live key and plan ids.

## Stop selling

`cloud/deploy.ps1 -Invited <emails> -NoBilling` removes the plan: nothing new can be bought and the chat limit is off.
The keys stay, so subscribers can still cancel and delete their accounts, webhooks still arrive and the hourly pass
still runs. Don't remove the keys while anyone subscribes: their account page can't cancel and their account can't be
deleted.

## Settings

| Environment variable | Default | What |
|---|---|---|
| `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`, `RAZORPAY_PLAN_ID` | empty | billing |
| `PROMPTSTORE_PRO_PRICE_PAISE` | 49900 | price shown; the plan must match |
| `PROMPTSTORE_FREE_CHATS` | 1000 | free plan's chats |
| `PROMPTSTORE_STORAGE_MAX_BYTES` | 209715200 | free plan's storage |
| `PROMPTSTORE_PRO_STORAGE_BYTES` | 2147483648 | Pro's storage |
| `PROMPTSTORE_BILLING_ALLOW_LIVE` | false | allow a key that takes real money |

## Refunds and support

Refunds are made in the Razorpay dashboard. Cancelling there is picked up by the webhook or within an hour; paid time
already recorded stays until it runs out.

## Legal pages

Razorpay asks for them before live payments, and live keys sell nothing until they are published. The wording is in
`docs/legal/drafts/cloud-*.md`. Once the owner has approved it: fill every `[OWNER TO FILL IN: ...]`, remove the DRAFT
notes, then deploy once with `-PublishLegal`. They are then at `https://app.promptbackups.com/legal/<pricing|terms|refunds|delivery|
privacy|about|contact>`.
