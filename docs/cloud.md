# PromptBackup Cloud: start in three steps

A beta, open to everyone while there is room for new accounts. To keep everything on your own computer instead, use
the Windows setup at https://promptbackups.com.

1. **Sign in** at https://app.promptbackups.com with Google, or create an account with your email
   address.
2. **Connect your AI tool.** On your account page, create a token and run the command it shows, for example for
   Claude Code:
   `claude mcp add --transport http --scope user prompt-backup-cloud https://app.promptbackups.com/mcp --header "Authorization: Bearer <token>"`
3. **Work as usual.** Answers your AI tool saves appear at https://app.promptbackups.com.

For the Chrome extension, set Server to `https://app.promptbackups.com` and paste a token, then **Save settings**.

Treat a token like a password. If one leaks, revoke it on your account page and make another.
