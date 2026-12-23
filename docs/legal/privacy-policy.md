# Privacy policy

*Last updated: 24 December 2026*

This policy explains what information PromptBackup handles and what PromptBackup, Hyderabad, India ("we", "us"),
does with it. Contact: the form at https://promptbackups.com/contact.

## The short version

- **Your prompts, answers, notes and saved files stay on your computer.** PromptBackup stores them in a database on
  your own PC and never sends them to us or anyone else.
- **No tracking:** the software has no analytics, tracking or advertising, and it doesn't report how you use it.
- **What we keep about you:** nothing when you download PromptBackup without an account. If you make an account on
  our website: your email address and your downloads, your rating of PromptBackup if you give one, and the ideas you
  suggest and your votes on them. Also the messages you send us, and the standard logs any website keeps.

## The PromptBackup app

PromptBackup runs on your computer and saves AI conversations and notes sent to it by:

- your AI tools, such as Claude Code or GitHub Copilot
- the PromptBackup Chrome extension

It keeps them, with any images, videos and audio you save, in a PostgreSQL database on that computer. Nightly backups
go to a folder on the same computer.

- **Who can connect:** only programs on the same computer. It has no user accounts.
- **What we can access:** nothing. Your data is never sent to us, so we can't see it or recover it for you.
- **When it goes online:** never on its own. You download updates yourself.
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

Insert prompt gets your prompts from PromptBackup on your computer and puts the one you pick into the chat box, unsent.

- **What it reads:** an answer, the question before it, and the links and media in it, only when you click
  **Save note**; or the selected text when you use the right-click menu.
- **Where that goes:** only to PromptBackup on your own computer (`localhost`).
- **Images and videos:** when a saved answer shows them, the extension downloads them so your note keeps copies.
  - **By default:** only files the website shares openly, without your cookies.
  - **With "Copy files from other sites" switched on:** with your own access to those sites. Chrome asks for this
    permission first, and you can switch it off at any time.
- **What it stores in your browser:** your settings (server address, default workspace, notebook and tags), in
  Chrome's extension storage.
- **What it never does:** collect your browsing history, track you, show ads, or send data to us or anyone else.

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
  deleted too; approved ideas stay on the ideas board, no longer linked to you.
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

- **24 December 2026:** Insert prompt (under "The PromptBackup Chrome extension").
- **23 December 2026:** a second copy of your backups, if you choose one (under "The PromptBackup app").
- **2 December 2026:** you can download PromptBackup without an account; "Downloading PromptBackup" says what we
  keep then.
