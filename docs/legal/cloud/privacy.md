# Privacy of PromptBackup Cloud

*Last updated: 30 December 2026*

This adds to the [privacy policy of the app and website](https://promptbackups.com/privacy). It covers PromptBackup
Cloud (https://app.promptbackups.com) and what is sent to it from your computer. Where that policy says your chats stay
on your computer, or go only to it, this page says what changes when you choose to use the cloud. Who we are and how to
reach us: [Contact](/legal/contact).

## The short version

- We store the chats, notes and files you save or sync to the cloud, in Mumbai, India, to show them to you and to the AI
  tools you connect. We don't sell them, advertise with them or train models on them.
- We run the server, so we are technically able to read them. We don't, unless you ask us to help or the law requires
  it.
- You can download everything, and delete your account, on your account page at any time.
- We back up the cloud database once a day, but a failure can still lose recent changes: keep your own copy.

## When the app on your computer contacts the cloud

This is about versions of the app that have **Sync to cloud**; a version without it sends nothing to the cloud. The app
sends nothing until you choose **Sign in**. After that:

- **Signing in** opens the cloud in your browser, where you sign in and see your computer's name. When you choose
  Allow, the name is sent to us and your browser gets a one-time code. The app trades the code for a token of its own
  and learns your account's email address. It keeps both on your computer. Signing in does not upload your chats or
  notes.
- **With Sync to cloud on** (it is off until you confirm the account) your chats and notes are sent, and then what you
  add or edit, every few minutes and when you choose **Sync now**. With a chat go its workspace, conversation (its
  identifier and name), tags, AI model and tool, and date; with a note its workspace, notebook, title, tags, AI model
  and tool, and date. Pictures and other files, stars and highlights are not sent. Keys and passwords we recognise in
  the text, titles and conversation names are blanked on your computer first.
- **Hidden from AI tools:** a chat you hid (by its conversation or its workspace) is not sent, nor is a note in a
  hidden workspace. A note you made from a hidden chat is sent unless the note's workspace is hidden.
- **Deleting and hiding:** while sync is on, when you delete or hide a chat or note on your computer, the copy sync
  sent is removed from the cloud at the next run: a chat waits there in Recently deleted, a note is deleted at once.
  Sync does not change or delete what was saved straight to the cloud. Changes made in the cloud don't come back to
  your computer.
- While sync is on, the app also asks the cloud whether your account has room for new chats and whether a payment
  failed, about once an hour even when there is nothing to send.
- **Signing out** tells the cloud to revoke the token, even if sync is off. What was already sent stays in your cloud
  account. If the cloud cannot be reached, the app forgets the token and asks you to revoke the computer on your
  account page. Signing in again revokes the earlier sign-in too.
- **Removing the cloud copy** deletes from the cloud everything sync sent there, from this computer and from your
  others, including what you changed in the cloud since (chats go to Recently deleted, notes are deleted at once), then
  signs all your computers out of the cloud. What you saved straight to the cloud stays.

## Your AI tools and the browser extension

These send to the cloud directly, without sync, once you give them a token from your account page:

- **AI tools** you connect save your chats and notes there, and can search and read them. What a tool reads goes to the
  company that runs it, under its own privacy policy. The tools PromptBackup offers them leave out what you hid from AI
  tools, but the token itself opens all your chats and notes: treat it like a password.
- **The browser extension**, when you set its server to the cloud and paste a token: what you choose to save (an answer
  with the question before it and the links and media in it, or the text you selected) is sent to the cloud, and
  Insert prompt reads your prompt library from there. The extension keeps the token in the browser's storage on your
  computer.

## What we store

| What | Why | Kept until | When you delete your account |
|---|---|---|---|
| Email address and account identifier from the sign-in service, an account number, and when the account was made | To know it is you | You delete your account | Removed from our database at once |
| Mobile number, only if you verify one | To confirm your number | You delete your account | Removed at once |
| Chats, notes, files and everything you add to them | The service itself | You delete them (a deleted chat waits 30 days in Recently deleted, and counts toward your plan's limits meanwhile) or your account. A file is removed by an hourly clean-up once nothing uses it and it is at least a day old | Removed at once |
| A list of what your AI tools read: the tool, what it asked, and which chats and notes it was given | So you can see it | 30 days, or until you clear it | Removed at once |
| Tokens and signed-in computers: the name (for a computer, its name), a fingerprint, what it may reach, when made, last used and revoked | So your tools and computers can connect, and you can stop them | You delete your account, also after revoking | Removed at once |
| One-time sign-in codes: a fingerprint of the code, your account number, a check value from your computer, its name | To sign a computer in | Used once; lasts 5 minutes. An unused one is cleared when anyone next approves a computer | Removed at once |
| Sign-in sessions in the browser: a fingerprint and an end date | To keep you signed in | 7 days, or when you sign out; an ended one is cleared at a later sign-in | Removed at once |
| Your subscription: Razorpay's subscription number, whether it is monthly or yearly, its state, how many payments it has had, when paid time ends, the next charge and start dates, whether it is cancelled, Razorpay's link for fixing a payment, when made and changed | To give you Pro and let you cancel | You delete your account | Removed from our database at once. Razorpay keeps its own records |
| Payment notices from Razorpay: their identifier and time | To act on each only once | 30 days | Not linked to you |
| Your sign-in record at Google Firebase: email, sign-in method, mobile number if verified, and with Google sign-in your name and picture link (we don't use them) | To sign you in; the same sign-in serves promptbackups.com | You ask us to remove it, or you delete your account on promptbackups.com while you have no cloud account | **Not removed** with your cloud account. Ask us and we remove it |
| Blocked addresses, and the addresses invited before the beta opened to everyone on 30 December 2026, in the settings of the service at Google Cloud | To keep out accounts that broke the terms; before, to let only invited people in | We unblock you | **Not removed automatically.** The invitation list is no longer used. The settings of earlier releases keep it until we delete those releases, and Google Cloud's own record of each release keeps it for 400 days, which we cannot delete |
| Server logs: time, internet address, browser or app, the address of each page or request (which includes what you type in a search and the names of files you open) and the result. Error messages can add account, subscription, chat or note numbers, technical details and a little of what was being saved | To keep the service working and secure | 30 days | Expire after 30 days |

**We back up the cloud database once a day and keep the last seven backups**, in Google's Mumbai region. We use them only
to bring the service back after a failure. What you delete, including your account, stays in these backups for about a
week, until newer ones replace them. A failure can still lose up to a day of changes, so keep your own copy.

Five copies of the database made on 22 and 23 December 2026, before daily backups began, still exist, in Google's
"asia" location. If your account existed then, they can hold your data, and deleting your account does not remove it
from them. Three of them do not expire. We will delete them when we no longer need them, and say so here.

What you save is stored on our server so you can reach it from any computer. We run that server, so we are technically
able to read it. We don't, unless you ask us to help with a problem or the law requires it.

## In your browser

Signing in sets one cookie that keeps you signed in for up to 7 days, and Google Firebase keeps a sign-in token in your
browser's storage. The pages also keep your display settings there. We use no advertising or analytics cookies. Google
and Razorpay may store their own data when their parts are used (sign-in, the SMS check, payment).

## Payments
Pro, the paid plan, is not on sale yet. Nothing about you is sent to Razorpay until you choose to pay. Payments are processed by **Razorpay**, which handles
them under its own privacy policy (https://razorpay.com/privacy/). You give your card, UPI or bank details to Razorpay
on its own screen. **We never see or store them.** We send Razorpay our account number for you, so a subscription can
be matched to it, and your email address is filled in on its payment screen. Razorpay's script is loaded on your
account page only when you choose to pay; Razorpay then sees your internet address and browser and may store data in
your browser. Your receipts are read from Razorpay when you open your account page; we keep no copy.

## Keys and passwords
API keys, tokens and passwords we recognise in text you save are replaced before it is stored. The check can miss some:
don't rely on it for secrets. Files are not checked. Neither is what you type in search, which is also in our server
logs.

## Who else handles it, and where
- Google Cloud, Mumbai region (India): the server and database. Server logs are in Google's "global" log storage, which
  may be outside India.
- Google Firebase: sign-in, text messages, and Firebase Hosting, through whose worldwide network every request and
  answer, your chats included, passes on its way to and from our server. Google keeps sign-in records in the United
  States.
- Google's scripts for sign-in and, when you verify a mobile number, its reCAPTCHA check: Google sees your internet
  address and browser.
- Razorpay: payments.

We don't sell your data, use it for advertising or train models on it.

## Your choices and rights
- **Download** your chats, notes and files from your account page. What is in Recently deleted is not in the download:
  restore it first. Neither is the list of what AI tools read.
- **Delete your account** there. Deleting removes your chats at once and cancels a subscription first. What stays is
  in the table above (the sign-in record, the block list and old invitation list, logs, Razorpay's records), in the daily
  backups for about a week and, for now, in the old copies of the database.
- **Deleting your account on promptbackups.com is not the same.** While you have a cloud account, it keeps the sign-in
  the cloud shares, and does not remove your cloud account, its chats or a subscription. To remove the sign-in too,
  delete the cloud account first, then the one on promptbackups.com. If you can't sign in to your cloud account, ask
  us.
- You can ask us for a copy of what we hold about you, or to correct or delete it, under India's Digital Personal Data
  Protection Act, 2023, and, in the European Union or the United Kingdom, under the GDPR.
- Questions and complaints: [Contact](/legal/contact).

## Changes
If we change this text, we change its date and say what changed.
