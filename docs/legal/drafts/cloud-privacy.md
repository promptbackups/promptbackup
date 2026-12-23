# PromptBackup Cloud: privacy

**DRAFT, not published, waiting for the owner's approval.** Not legal advice.

This adds to the [privacy policy of the app and website](https://promptbackups.com/privacy). It covers PromptBackup
Cloud (https://app.promptbackups.com) and what the app on your computer exchanges with it. Who we are and how to reach
us: [Contact](/legal/contact).

## When the app on your computer contacts the cloud

The app sends nothing to the cloud until you choose **Sign in**. After that:

- **Signing in** opens the cloud in your browser. Your computer's name is shown there and, when you choose Allow, is
  sent to us with a one-time code request. The app then trades the code for a token and learns your account's email
  address, which it keeps on your computer. If you had pasted a token before, the app asks the cloud which account it
  belonged to, so that it can name it.
- **With Sync to cloud on** (it is off until you confirm) your chats and notes are sent: new ones, edits and deletions. Keys and
  passwords are blanked on your computer first; chats hidden from AI tools are not sent. The app also asks the cloud
  whether your account has room and whether a payment failed.
- **Signing out** tells the cloud to revoke the token, even if sync is off. Removing the cloud copy also contacts it.

## What we store

| What | Why | Kept until | When you delete your account |
|---|---|---|---|
| Email address and account identifier from the sign-in service, and an account number | To know it is you | You delete your account | Removed from our database at once |
| Mobile number, only if you verify one | To confirm your number | You delete your account | Removed at once |
| Chats, notes, files and everything you add to them | The service itself | You delete them (a deleted chat waits 30 days in Recently deleted, and counts toward the free limit meanwhile) or your account | Removed at once |
| Tokens and signed-in computers: the name (for a computer, its name), a fingerprint, what it may reach, when made, last used and revoked | So your tools and computers can connect, and you can stop them | You delete your account, also after revoking | Removed at once |
| One-time sign-in codes: a fingerprint of the code, your account number, a check value from your computer, its name | To sign a computer in | Used once; lasts 5 minutes. An unused one is cleared at the next sign-in by anyone | Removed at once |
| Sign-in sessions in the browser: a fingerprint and an end date | To keep you signed in | 7 days, or when you sign out; an ended one is cleared at a later sign-in | Removed at once |
| Your subscription: Razorpay's subscription number, its state, how many payments it has had, when paid time ends, the next charge and start dates, whether it is cancelled, Razorpay's link for fixing a payment, when made and changed | To give you Pro and let you cancel | You delete your account | Removed from our database at once. Razorpay keeps its own records |
| Payment notices from Razorpay: their identifier and time | To act on each only once | 30 days | Not linked to you |
| Your sign-in record at Google Firebase: email, sign-in method, mobile number if verified | To sign you in; the same sign-in serves promptbackups.com | You ask us to remove it | **Not removed automatically.** Ask us and we remove it |
| Server logs: time, internet address, browser or app, page and result; in error messages an account number or subscription number | To keep the service working and secure, and because Indian rules (CERT-In) require logs to be kept | 180 days [OWNER: today they are kept 30 days; change the setting before publishing] | Expire after 180 days |
| Database backups: a copy of all of the above that is in our database | To recover from a failure | 7 days | Expire after 7 days |

[OWNER: must invoices or payment records be kept longer for tax or accounting, and for how long? Say it here.]

What you save is stored on our server so you can reach it from any computer. **We run that server, so we are
technically able to read it.** We don't, unless you ask us to help with a problem or the law requires it.

## Payments
Payments are processed by **Razorpay**, which handles them under its own privacy policy (https://razorpay.com/privacy/).
You give your card, UPI or bank details to Razorpay on its own screen. **We never see or store them.** We send Razorpay
our account number for you, so a subscription can be matched to it, and your email address is filled in on its payment
screen. Razorpay's script is loaded on your account page only when you choose to pay; Razorpay then sees your internet
address and browser and may store data in your browser. Your receipts are read from Razorpay when you open your account
page; we keep no copy.

## Keys and passwords
API keys, tokens and passwords we recognise are replaced before your text is saved. The check can miss some: don't
rely on it for secrets.

## Who else handles it, and where
- Google Cloud, Mumbai region (India): the server and database. [OWNER: database backups and logs use Google's default
  locations, which may be outside India; confirm or change.]
- Google Firebase: sign-in, text messages and the delivery of the pages. Google keeps sign-in records in the United
  States.
- Razorpay: payments.

We don't sell your data, use it for advertising or train models on it.

## Your choices and rights
- **Download everything** and **delete your account** from your account page. Deleting removes your chats at once and
  cancels a subscription first.
- You can ask us for a copy of what we hold about you, or to correct or delete it, under India's Digital Personal Data
  Protection Act, 2023, and, in the European Union or the United Kingdom, under the GDPR.
- Questions and complaints: [Contact](/legal/contact).

## Changes
If we change this text, we change its date and say what changed. Last updated: [OWNER: date of publishing].
