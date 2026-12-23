# PromptBackup Cloud: privacy (DRAFT, not published, waiting for the owner's approval)

This adds to the privacy policy of the app and website. It covers only PromptBackup Cloud
(https://app.promptbackups.com), an invite-only beta. The app on your own computer still sends us nothing.

## What we store

| What | Why | Kept until | When you delete your account |
|---|---|---|---|
| Email address and an account number from the sign-in service | To know it is you, and that you are invited | You delete your account | Removed from our database at once |
| Mobile number, only if you verify one | To confirm your number | You delete your account | Removed from our database at once |
| Chats, notes, files and everything you add to them | The service itself | You delete them (a deleted chat waits 30 days in Recently deleted) or your account | Removed at once |
| Tokens: your name for it, a fingerprint, when made, last used and revoked | So your AI tools can connect, and you can stop them | You delete your account | Removed at once |
| Sign-in sessions: a fingerprint and an end date | To keep you signed in | 7 days, or when you sign out | Removed at once |
| Your sign-in record at Google Firebase: email, sign-in method, mobile number if verified | To sign you in; the same sign-in serves promptbackups.com | You ask us to remove it | **Not removed automatically.** Ask us and we remove it |
| Server logs: time, internet address, page and result | To keep the service working and secure | 30 days | Expire after 30 days |
| Database backups: a copy of all of the above that is in our database | To recover from a failure | 7 days | Expire after 7 days |

What you save is stored on our server so you can reach it from any computer. **We run that server, so we are
technically able to read it.** We don't, unless you ask us to help with a problem or the law requires it.

## Keys and passwords
API keys, tokens and passwords we recognise are replaced before your text is saved. The check can miss some: don't
rely on it for secrets.

## Where it is
Google Cloud, Mumbai region (India). Sign-in and text messages are handled by Google Firebase. We don't sell your
data, use it for advertising or train models on it.

## Your choices
- **Download everything** and **delete your account** from your account page. Deleting removes your chats at once.
- Questions: https://promptbackups.com/contact

## Sync from your computer

If you turn on Sync to cloud in the desktop app (it is off by default), your chats and notes are copied to your cloud account and kept like anything else there, until you delete them or your account. Keys and passwords are blanked on your computer before sending. Chats hidden from AI tools are not sent. Deleting one on your computer moves the cloud copy to Recently deleted for 30 days.
