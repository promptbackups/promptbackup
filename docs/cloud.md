# PromptBackup Cloud: start in three steps

A beta, open to everyone while there is room for new accounts. To keep everything on your own computer instead, use
the Windows setup at https://promptbackups.com.

1. **Sign in** at https://app.promptbackups.com with Google, or create an account with your email
   address.
2. **Connect your AI tool.** On your account page:
   1. Name a token and choose **Create token**. It is shown only now: once you reload or leave the page it is gone.
   2. Pick your AI tool. You get its settings with the token and the address, and where to paste them. **Copy**
      copies each block exactly.
   3. Copy the saving instruction into the file the page names, then check the connection as it says.

   For Claude Code the first block is one command:
   `claude mcp add --scope user --transport http prompt-backup-cloud https://app.promptbackups.com/mcp --header "Authorization: Bearer <token>"`
3. **Work as usual.** Answers your AI tool saves appear at https://app.promptbackups.com.

The server is named `prompt-backup-cloud`, so it stands beside the desktop app's `prompt-backup`. Where a tool can read
the token from the variable `PROMPTBACKUP_PAT`, or ask for it, the page shows that form too, so the token need not be
in a settings file. It says when a tool cannot be sent a token: Visual Studio for now. ChatGPT cannot connect, as its
connectors offer no token.

For the Chrome extension, set Server to `https://app.promptbackups.com` and paste a token, then **Save settings**.

Treat a token like a password, and never commit or share a file that holds it. Your terminal and clipboard history may
keep it too. If one leaks, revoke it on your account page, make another, and remove the old one from any variable or file
that holds it.
