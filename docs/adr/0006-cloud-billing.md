# 0006. Billing for PromptBackup Cloud (PBACKUP-39 to 42)

## Decisions

**Plans.** Free: 1,000 chats and 200 MB. Pro: Rs 499 a month, tax included, any number of chats, 2 GB. All are
server settings. A chat is a row of `prompt_entry`; notes and Recently deleted don't count. Over a limit only new
saves stop: nothing is deleted or locked. Restoring from Recently deleted is never refused (the chat would be purged
after 30 days otherwise), but restored chats count again.

**Billing off.** Without all four Razorpay settings nothing changes: no checkout, no webhook, no chat limit (nobody is
capped without a way to upgrade). A key that isn't a test key (`rzp_test_`) also leaves billing off unless
`promptstore.billing.allow-live=true`: real charges wait for the owner.

**Where the plan comes from.** Only from Razorpay, asked by our server.

| Option | Out-of-order and replays | Cost |
|---|---|---|
| Apply the state inside each webhook, skip older `created_at` | Ties and same-second events are ambiguous; a leaked webhook secret grants Pro | none |
| **Chosen:** a webhook or checkout only says "something changed"; we fetch the subscription and store that | Safe: whatever arrives, in any order, any number of times, the stored state is Razorpay's current one | one API call a notice |
| Fetch on every page view and save, no webhooks | Always right | slow, and saving stops when Razorpay is down |

The subscription's row is locked while it is fetched and written, so two refreshes can't apply in the wrong order.
Event ids are recorded so a repeat costs nothing. An hourly pass refreshes open subscriptions, for lost notices.

**Pro** means: paid time that hasn't run out (except `halted`), or a paid subscription that is `active` or
`pending` (Razorpay still retrying) and not cancelled. `paid_until` only moves when `paid_count` grows.

**Cancel** ends at the period's end for an active subscription, at once otherwise. Subscribing again while paid time
is left starts the first charge when it runs out. Subscriptions are never changed in place (UPI ones can't be).

**Data kept:** subscription id, status, dates, payment count and Razorpay's payment-page link. No card or UPI
details, no payment rows: receipts are read from Razorpay when the account page asks. Deleting an account cancels
billing first and removes these rows.

**Not done: deleting the Firebase sign-in record with the account.** The cloud and the download website share one
Firebase project, so that record is also the person's website account. Needs the owner's decision.
