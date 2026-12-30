# Privacy policy

*Last updated: 30 December 2026*

This policy explains what information PromptBackup handles and what PromptBackup, Hyderabad, India ("we", "us"),
does with it. Contact: the form at https://promptbackups.com/contact.

## The short version

- **Your prompts, answers, notes and saved files stay on your computer,** in a database on your own PC. PromptBackup
  sends them nowhere unless you turn on Sync to cloud, which copies your chats and notes to your PromptBackup Cloud
  account.
- **No tracking:** the software has no analytics, tracking or advertising, and it doesn't report how you use it.
- **What we keep about you:** nothing when you download PromptBackup without an account. If you make an account on
  our website: your email address and your downloads, your rating of PromptBackup if you give one, and the ideas you
  suggest and your votes on them. If you use PromptBackup Cloud: what you save or sync there
  ([its own privacy page](https://app.promptbackups.com/legal/privacy) has the details). Also the messages you
  send us, and the standard logs any website keeps.

## The PromptBackup app

PromptBackup runs on your computer and saves AI conversations and notes sent to it by:

- your AI tools, such as Claude Code or GitHub Copilot
- the PromptBackup Chrome extension

It keeps them, with any images, videos and audio you save, in a PostgreSQL database on that computer. Nightly backups
go to a folder on the same computer.

- **Who can connect:** only programs on the same computer. The app itself has no user accounts.
- **What we can access:** nothing, unless you turn on Sync to cloud. Without it your data is never sent to us, so we
  can't see it or recover it for you.
- **When it goes online:** never, unless you sign in to use Sync to cloud. You download updates yourself.
- **Sync to cloud (off until you turn it on):** PromptBackup Cloud is a beta. If you have an account
  there, you can sign in from Backup & restore. None of your chats or notes are sent until you have seen the account
  and how much will be uploaded, and confirmed.
  - **Signing in** opens your browser on app.promptbackups.com and sends your computer's name, so that you can tell
    your computers apart and revoke one.
  - **What is sent:** your chats and notes, with their workspace, notebook, title, tags, model, AI tool,
    conversation and date. Keys and passwords that PromptBackup recognises are blanked before sending; the check can
    miss some. Chats hidden from AI tools are not sent, nor are notes in workspaces hidden from AI tools, and neither
    are images, videos, audio, stars or highlights. A note you made from a hidden chat is still sent, unless its
    workspace is hidden.
  - **When:** once you confirm, every few minutes and when you choose Sync now. While sync is on, what you add,
    change or delete on your computer follows in the cloud. A chat you hide from AI tools after it was sent is then
    deleted there, and so are the notes of a workspace you hide later; a deleted chat waits 30 days in the cloud's
    Recently deleted. Nothing comes back to your computer.
  - **Where it is kept:** on our server, on Google Cloud in Mumbai, India, until you delete it there or delete your
    cloud account. We run that server, so we are technically able to read what is on it. We don't, unless you ask us
    to help with a problem or the law requires it. We don't sell it, use it for advertising or train models on it.
  - **Stopping:** **Turn off** stops sending. **Sign out** also takes away this computer's access; what was sent
    stays in your cloud account. **Remove the cloud copy** deletes there everything sync sent, where chats wait 30
    days in Recently deleted.
- **Your AI tools:** the setup can connect Claude Code and GitHub Copilot to PromptBackup by changing their settings
  files on your computer. Those tools are run by other companies and send your conversations to their own services
  under their own privacy policies. PromptBackup doesn't change that.
- **A second copy of your backups (if you choose one):** in Backup & restore you can have each backup copied to a
  folder you choose, such as a USB drive or a folder OneDrive or Google Drive syncs. PromptBackup only writes the file
  there. If an app such as OneDrive or Google Drive syncs that folder, that app uploads the copy, with every chat and
  note in it, to its own service under its own privacy policy.

## The PromptBackup Chrome extension

The extension adds a **Save note** button to supported AI chat websites (ChatGPT, Gemini, Claude, Copilot,
Perplexity). It also adds a **Save selection to PromptBackup** item to the right-click menu.

Insert prompt gets your prompts from the PromptBackup you set as its server (on your computer, unless you change it)
and puts the one you pick into the chat box, unsent.

- **What it reads:** an answer, the question before it, and the links and media in it, only when you click
  **Save note**; or the selected text when you use the right-click menu.
- **Where that goes:** only to the PromptBackup you set as its server: on your own computer (`localhost`, unless you
  change it), on your local network, or your PromptBackup Cloud account (`https://app.promptbackups.com`), with the
  token you paste in.
- **Images and videos:** when a saved answer shows them, the extension downloads them so your note keeps copies.
  - **By default:** only files the website shares openly, without your cookies.
  - **With "Copy files from other sites" switched on:** with your own access to those sites. Chrome asks for this
    permission first, and you can switch it off at any time.
- **What it stores in your browser:** your settings (server address, default workspace, notebook and tags) and, for
  PromptBackup Cloud, your token, in Chrome's extension storage.
- **What it never does:** collect your browsing history, track you, show ads, or send data anywhere but the
  PromptBackup you set. If that is PromptBackup Cloud, we run that server.

The use of information received by the extension adheres to the
[Chrome Web Store User Data Policy](https://developer.chrome.com/docs/webstore/program-policies/user-data-faq),
including the Limited Use requirements.

## Downloading PromptBackup

PromptBackup is free, and you can download it from https://promptbackups.com without an account. We then keep only
the download itself (date, version and file name), not who downloaded it, and a count of that day's downloads
without an account. To protect the site against abuse, there is a limit to those downloads per day; past it, the
download needs an account (see below). We delete each day's count the next day.

## Your account on promptbackups.com

You don't need an account to download PromptBackup. With one, you can ask for an email when a new version is out,
rate PromptBackup and suggest features. You sign in with Google, or with an email address and a password.

- **What we keep:** your email address; how you sign in; when you created the account and last signed in; each
  download you make while signed in (date, version and file name); whether you asked for emails about new versions,
  with the date you chose; and, if you rate PromptBackup on https://promptbackups.com/feedback, your rating (1 to 5
  stars), your comment and when you gave them. Only the site admin sees ratings and comments; they are never shown on the website.
- **Passwords:** Google Firebase Authentication stores them in hashed form. We never see them.
- **Google sign-in:** Google confirms your email address to us, and Firebase keeps the name and profile picture link
  from your Google account with your sign-in. We don't use them. The sign-in page loads Google's sign-in script, so
  Google knows you opened that page and, if you're signed in to Google, can offer a one-click "Continue as …" prompt.
  Our other pages don't load Google's script; while you're signed in, they use Firebase to show your account in the
  page header.
- **Why:** to let you download PromptBackup when the site asks for an account, to limit downloads to 10 a day per
  account (this protects the site against abuse), and, only if you ask for it, to email you when a new version is
  out.
- **Emails:** Firebase sends you account emails, such as the one that confirms your address or resets your
  password. We email you about new versions only if you tick that box on your account page, and you can untick it
  at any time.
- **Where:** Google keeps this data for us on Firebase (Google Cloud), in the United States.
- **How long:** until you delete your account. You can do that at any time on your account page
  (https://promptbackups.com/account). We then delete your account, your email address and your rating straight
  away and keep only an anonymous count of past downloads. Your votes and the ideas that weren't approved yet are
  deleted too; approved ideas stay on the ideas board, no longer linked to you. If you also have a PromptBackup Cloud
  account, we keep your sign-in and email address, because that account signs in with them; delete the cloud account
  first to remove them too.
- **In your browser:** to keep you signed in, Firebase saves a sign-in token in your browser's storage for
  promptbackups.com. It isn't used for tracking.

## The ideas board

On https://promptbackups.com/ideas you can suggest features and vote for them, after signing in.

- **What everyone sees:** an idea's title and details once the site admin has approved it, its status, its number
  of votes and the day it was suggested. We never show who suggested an idea or who voted for it.
- **What we keep:** each idea with the account that suggested it, and which accounts voted for which ideas. Only the
  site admin sees who suggested an idea. Please don't put personal details in an idea: the admin may edit an idea
  before approving it, for example to remove them.
- **How long:** until the idea is deleted, or until you delete your account (see above).

## Our website

https://promptbackups.com has no advertising, no tracking cookies and no third-party analytics.

- **Page views:** we count how many times each page is viewed per day, and which website linked to it (only the
  site's name, such as news.ycombinator.com). This uses no cookies and stores nothing in your browser, and we don't
  keep your IP address or anything else that identifies you. If your browser sends Global Privacy Control or Do Not
  Track, your visits aren't counted.

To deliver its pages and the download, Google Firebase Hosting and Cloud Storage handle your IP address and browser
details. They keep standard access logs for a short time to protect the site against abuse. We don't combine these
logs with anything else.

## Support

You can write to us through the contact form (https://promptbackups.com/contact), with or without an account. We
keep your message, the email address you give us, the topic you chose and, if you were signed in, which account sent
it, so that we can answer you by email; we use them for nothing else. Please don't send us your prompts or notes
unless they are needed to fix a problem. We delete messages, and our emails about them, within 2 years after the
conversation ends.

To stop floods of messages, the form takes at most 5 messages a day from one email address. To count them, we keep
that day's count under a scrambled form of the address (a hash), not the address itself. We don't record IP
addresses.

## Your rights

You can delete your account yourself on your account page. You can also ask us for a copy of the information we hold
about you, or ask us to correct or delete it. These rights apply
under India's Digital Personal Data Protection Act, 2023, and, if you live in the European Union or the United
Kingdom, under the GDPR.

Write to us through the contact form (https://promptbackups.com/contact); we answer within 30 days. If you're not satisfied with our answer, you may complain to your
data protection authority.

## Changes

If we change this policy, we update the date at the top and say what changed on the website.

- **24 December 2026:** what deleting your website account keeps if you also have a PromptBackup Cloud account (under
  "Your account on promptbackups.com").
- **24 December 2026:** Sync to cloud (under "The PromptBackup app"), and PromptBackup Cloud as a server for the
  Chrome extension.
- **24 December 2026:** Insert prompt (under "The PromptBackup Chrome extension").
- **23 December 2026:** a second copy of your backups, if you choose one (under "The PromptBackup app").
- **2 December 2026:** you can download PromptBackup without an account; "Downloading PromptBackup" says what we
  keep then.
