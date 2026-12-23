# 10. Signing in from the desktop

- Status: accepted (PBACKUP-38)
- Date: 2026-12-23

## Context

To sync, people made a token on the website and pasted it, with the cloud address, into the desktop app. One sign-in
should do. The desktop must send nothing before the person chooses Sign in and nothing of their chats before they
confirm, and each computer must be revocable on its own.

## Decision

The authorization-code flow for native apps (RFC 8252) with PKCE (RFC 7636), back to the desktop's loopback address.

| Option | For | Against |
| --- | --- | --- |
| **Loopback + PKCE (chosen)** | The code only ever goes to the computer the browser runs on, so a link sent to someone else gets the sender nothing; no polling | The browser and the app must be on the same computer |
| Device code (RFC 8628) | Works when they aren't | An attacker can start a sign-in and talk a person into typing its code |
| Keep pasting tokens | Nothing to build | Several steps; the token passes through the clipboard |

1. **Sign in** (desktop): makes a `state` and a PKCE verifier, kept in memory for 10 minutes, and opens
   `<cloud>/connect.html#challenge=...&state=...&host=...&port=...&name=<computer>`.
2. The person signs in to the cloud as usual and chooses **Allow** on a page naming the computer. The browser session
   (SameSite=Strict cookie) gets a code: 5 minutes, one use, stored as a hash.
3. The browser goes to `http://127.0.0.1|localhost:<port>/api/sync/callback`. The page only ever builds a loopback
   address. The app checks `state` and trades code and verifier at `/api/desktop/token` for a token.
4. The app shows the account and what would be uploaded. Sync starts on confirm; another account than last time is
   named first.

The token is named `Computer: <name>`, listed and revocable on the account page, and scoped to sync: it reaches
`/api/sync/**` and its own revocation, not `/mcp` or the rest of the API (`api_token.scope`). The desktop
stores it where it stored a pasted one (`sync_setting`) and never shows it. Sign out revokes it. Before sending
anything, sync asks the cloud whether the token still stands; if not, it forgets it and turns sync off.

The cloud address is `promptstore.sync.cloud-url` (default `https://app.promptbackups.com`), or the one already saved.

## Consequences

- A program on the same computer could start its own sign-in; the person would have to choose Allow on a page they did
  not open. Loopback native-app sign-in has this limit everywhere.
- Sign out while the cloud is unreachable forgets the token here and says to revoke the computer on the account page.
- Confirm carries the account shown, and sync can't be switched on for an unconfirmed sign-in, so an out-of-date tab
  can't upload to another account.
- The paste-a-token fields are gone from the desktop. A token pasted earlier keeps working; AI tools still use tokens.
