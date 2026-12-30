# Cloud billing: setting it up

Free holds 1,000 chats and 200 MB; Pro is Rs 499 a month or Rs 3,999 a year,
tax included, with unlimited chats and 2 GB. Design:
[`adr/0008-cloud-billing.md`](adr/0008-cloud-billing.md). Billing is off until all four Razorpay values are set:
then nothing can be bought and nobody is held to a number of chats.

## Test mode (no real money)

1. In the Razorpay dashboard, in **Test mode**: create API keys, and a plan (monthly, every 1 month, Rs 499, INR).
   For paying by the year, a second plan (yearly, every 1 year, Rs 3,999, INR).
   Upgrading is refused while a plan's amount or period differs from the settings.
2. Add a webhook (Account & Settings, Webhooks) in the same mode as the keys:
   - URL: `https://app.promptbackups.com/internal/razorpay`
   - Secret: a new long random one, the same as in Secret Manager (step 3)
   - Events: `subscription.authenticated`, `.activated`, `.charged`, `.pending`, `.halted`, `.paused`, `.resumed`,
     `.cancelled`, `.completed` and `.updated`

   Until the keys are deployed it answers 404 "Billing isn't set up on this server".
3. Put the two secrets in Secret Manager, never in a file or a command line you keep:
   `promptbackup-razorpay-key-secret` and `promptbackup-razorpay-webhook-secret`. Give the service account
   `promptbackup-cloud@promptbackups.iam.gserviceaccount.com` the role `roles/secretmanager.secretAccessor` on both.
4. Deploy with `cloud/deploy.ps1 -RazorpayKeyId rzp_test_... -RazorpayPlanId plan_... -RazorpayYearlyPlanId plan_...`.
   Without the yearly plan, only monthly is offered.
   Later releases keep these from the running service; give a parameter only to change it.

## Check in test mode before relying on it

Automated tests use a stand-in for Razorpay. With real test keys, check:

- Upgrade, pay, and see Pro, the next charge date and a receipt; once monthly and once yearly.
- UPI and card mandates accept the yearly amount.
- A webhook arrives and is accepted (Razorpay dashboard shows 200) through the public address.
- A failed renewal shows the warning; the link on it fixes the payment.
- Cancel, then subscribe again while still paid: the first charge is dated when the paid time ends.
- Delete an account that has only opened checkout and closed it: Razorpay must accept cancelling a subscription in
  the `created` state, or that account can't be deleted.
- Delete an account that has cancelled: deletion succeeds.

## Receipts

**Receipt** on the account page opens our own `/receipt.html`, not Razorpay's invoice: Razorpay puts one brand name on
every invoice of an account, and that account is shared with other websites. Razorpay's own emails still carry it; only a
Razorpay account of PromptBackup's own changes that. The page reads the payment from Razorpay each time and keeps nothing.
It is a receipt, not a GST tax invoice.

## Links Razorpay asks for

| For | Link |
|---|---|
| Website | https://app.promptbackups.com |
| Terms | https://app.promptbackups.com/legal/terms |
| Privacy | https://app.promptbackups.com/legal/privacy |
| Contact | https://app.promptbackups.com/legal/contact |
| Pricing | https://app.promptbackups.com/legal/pricing |
| Cancellation and refunds | https://app.promptbackups.com/legal/refunds |
| Shipping | https://app.promptbackups.com/legal/shipping |

One Razorpay account can hold more websites: Account & Settings, Business website detail, Add additional website/app
details. It asks for the links above, a sample invoice and a reason of at least 50 words, and is reviewed by hand.

## Before real payments (the owner's decisions)

- Razorpay has approved https://app.promptbackups.com for the account whose keys are used.
- Remove the test subscriptions, or live keys can't read them and test accounts stay Pro:
  `delete from cloud.subscription;`
- Then set live secrets, webhook and plan, and deploy once with `-AllowLive` and the live key and plan ids.

## Stop selling

`cloud/deploy.ps1 -NoBilling` removes the plan: nothing new can be bought and the chat limit is off.
The keys stay, so subscribers can still cancel and delete their accounts, webhooks still arrive and the hourly pass
still runs. Don't remove the keys while anyone subscribes: their account page can't cancel and their account can't be
deleted.

## Settings

| Environment variable | Default | What |
|---|---|---|
| `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`, `RAZORPAY_PLAN_ID` | empty | billing |
| `PROMPTSTORE_PRO_PRICE_PAISE` | 49900 | price shown; the plan must match |
| `RAZORPAY_YEARLY_PLAN_ID` | empty | the yearly plan; empty: only monthly is sold |
| `PROMPTSTORE_PRO_YEARLY_PRICE_PAISE` | 399900 | yearly price shown; the plan must match |
| `PROMPTSTORE_FREE_CHATS` | 1000 | free plan's chats |
| `PROMPTSTORE_STORAGE_MAX_BYTES` | 209715200 | free plan's storage |
| `PROMPTSTORE_PRO_STORAGE_BYTES` | 2147483648 | Pro's storage |
| `PROMPTSTORE_BILLING_ALLOW_LIVE` | false | allow a key that takes real money |

## Refunds and support

Refunds are made in the Razorpay dashboard. Cancelling there is picked up by the webhook or within an hour; paid time
already recorded stays until it runs out.
