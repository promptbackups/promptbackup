# 0008. Billing for PromptBackup Cloud (PBACKUP-39 to 42)

Written as 0006; renumbered when the cloud branch met the release's 0006 (prompt files).

## Decisions

**Plans.** Free: 1,000 chats and 200 MB. Pro: Rs 499 a month, tax included, any number of chats, 2 GB. All are
server settings. A chat counts whether it is in the list or in Recently deleted (notes don't): otherwise deleting,
saving and restoring would pass the limit. Over a limit only new saves stop: nothing is deleted or locked, and
restoring is never refused. Room is made by deleting and emptying Recently deleted.

**Paying by the year** (2026-12-30, the owner's choice). The same Pro for Rs 3,999 a year: a second Razorpay plan,
offered only when its id is set. Each subscription stores its period. An unused checkout is offered again only for the
same period. Moving between monthly and yearly is cancelling and subscribing again: the new one's first charge comes
when the paid time ends, so nobody pays twice and nothing is worked out pro rata. A yearly subscription runs 10 times,
as long as 120 months.

**Going back to Free with more than 200 MB.** A lapsed Pro account keeps everything and can read, search, download and
delete, but the storage rule, as before billing, refuses every other write (new chats and notes, edits, stars, tags)
until it is under 200 MB or back on Pro. Recently deleted counts, so it must be emptied to make room.

**Selling and reaching Razorpay are separate.** Selling (checkout, the chat limit) needs all four Razorpay settings,
and a key that isn't a test key (`rzp_test_`) needs `promptstore.billing.allow-live=true` too: real charges wait for
the owner, and nobody is capped without a way to upgrade. Cancel, account deletion, receipts, the webhook and the
hourly pass need only the keys (the webhook its secret), so subscribers are never stranded when selling stops.

**Where the plan comes from.** Only from Razorpay, asked by our server.

| Option | Out-of-order and replays | Cost |
|---|---|---|
| Apply the state inside each webhook, skip older `created_at` | Ties and same-second events are ambiguous; a leaked webhook secret grants Pro | none |
| **Chosen:** a webhook or checkout only says "something changed"; we fetch the subscription and store that | Safe: whatever arrives, in any order, any number of times, the stored state is Razorpay's current one | one API call a notice |
| Fetch on every page view and save, no webhooks | Always right | slow, and saving stops when Razorpay is down |

No transaction or lock is held while Razorpay is asked. Each question takes a number first, and an answer is written
only over an older question's. A person's own billing requests take turns by a short lease on their account, and are
limited to 30 a minute.
Event ids are recorded so a repeat costs nothing. An hourly pass refreshes open subscriptions, for lost notices.

**Pro** means: paid time that hasn't run out (except `halted`), a paid subscription that is `active` or `pending`
(Razorpay still retrying) and not cancelled, or one taken out again while paid time was left, until five days after
its first charge was due. `paid_until` only moves when `paid_count` grows.

**Unused checkouts** expire at Razorpay after a day (`expire_by`). If Razorpay refuses to cancel one, the account can
still be deleted.

**Cancel** ends at the period's end for an active subscription, at once otherwise. Subscribing again while paid time
is left starts the first charge when it runs out. Subscriptions are never changed in place (UPI ones can't be).

**Data kept:** subscription id, status, dates, payment count and Razorpay's payment-page link. No card or UPI
details, no payment rows: receipts are read from Razorpay when the account page asks. Deleting an account cancels
billing first and removes these rows.

**Not done: deleting the Firebase sign-in record with the account.** The cloud and the download website share one
Firebase project, so that record is also the person's website account. Needs the owner's decision.
