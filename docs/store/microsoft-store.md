# PromptBackup in the Microsoft Store

PromptBackup goes into the Microsoft Store as an **EXE app**: the Store installs our own Inno Setup setup, silently,
from a fixed link on promptbackups.com. The rules are Microsoft Store policies 10.2.4 and 10.2.9 and the
[package requirements for MSI/EXE apps](https://learn.microsoft.com/windows/apps/publish/publish-your-app/msi/app-package-requirements).
(The other format, MSIX, gets free signing from Microsoft, but installing Windows services needs the `packagedServices`
permission, which Microsoft says it won't approve in most cases.)

## What the Store needs, and where it stands

| The Store needs | Where it stands |
| --- | --- |
| A Partner Center account (free for individuals) | The maintainer creates it: https://storedeveloper.microsoft.com (a Microsoft account, then an ID and selfie check) |
| The name "PromptBackup" | Reserved in Partner Center right after the account: Apps and games > New product > MSI or EXE app |
| The setup **and every program file in it** signed by a certificate authority in the Microsoft Trusted Root Program | Needs a code-signing certificate (individuals outside the US and Canada can't use Microsoft's Artifact Signing). `installer\build.ps1 -Release -CertThumbprint <thumbprint>` signs ours (the setup, its uninstaller, the service host) and stops if any `.exe`/`.dll` in the payload has no valid signature of its own (`installer\signatures.ps1`); the JRE, PostgreSQL and the runtime DLLs come signed by their makers |
| The license texts without `[PLACEHOLDERS]` | The setup shows the GNU GPL v3 (`LICENSE`). `THIRD-PARTY-NOTICES.txt` and the website link the source code, https://github.com/promptbackups/promptbackup |
| A fixed HTTPS link per version, whose file never changes | `STORE_RELEASES` in `website/build.mjs` (version → SHA-256): the build copies those setups to `https://promptbackups.com/releases/PromptBackup-Setup-<version>.exe` and stops if a file differs from its pinned SHA-256 (`website/releases.mjs`). No download limit there (the Store downloads on every install); robots.txt keeps it out of search |
| A silent install (no window except UAC), offline | `/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /TASKS=""` |
| A way to connect the AI tools, as a silent install skips the setup's "Connect Claude Code..." box | Start menu > **PromptBackup - Connect AI tools** (`installer/scripts/connect-ai-tools.ps1`; it says what it did). The app's first screen points to it |
| A clean uninstall | Settings > Apps > PromptBackup > Uninstall: removes both services and its AI-tool connections, and asks before deleting the saved chats |

## Publishing a Store version

1. Build it signed, as a **new** version (a file the Store was given never changes):
   `powershell -ExecutionPolicy Bypass -File installer\build.ps1 -Release -CertThumbprint <thumbprint>`.
2. On a test PC, check the silent install the way the Store runs it:
   `PromptBackup-Setup-<version>.exe /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /TASKS=""` shows nothing but UAC and
   exits 0; the Start menu has PromptBackup and PromptBackup - Connect AI tools; http://localhost:18080 opens; the
   uninstall from Settings > Apps removes it.
3. Ship it like any release (CLAUDE.md, "The daily release"). Upload with `gcloud storage cp --no-clobber`.
4. Add `'<version>': '<SHA-256>'` to `STORE_RELEASES`; `node website/build.mjs` prints the Store link; deploy. Check:
   `curl -I` on the link answers 200 with the setup's size, and a full download has the same SHA-256.
5. Partner Center > PromptBackup > Update (or the first submission): Packages (below) with the new link, then Submit.
   Certification takes up to 3 business days.
6. When the new version is certified, remove the older one from `STORE_RELEASES` and deploy.

The Store never updates an EXE app that is already installed: people update by running the newer setup (from the Store
page or the website), which keeps their data, settings and AI-tool connections.

## Partner Center: package

| Field | Value |
| --- | --- |
| Package URL | `https://promptbackups.com/releases/PromptBackup-Setup-<version>.exe` |
| Architecture | x64 |
| Languages | English (en-us) |
| App type | EXE |
| Installer parameters | `/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /TASKS=""` |

Return codes (Inno Setup's [setup exit codes](https://jrsoftware.org/ishelp/index.php?topic=setupexitcodes), and ours):

| Scenario | Codes |
| --- | --- |
| Installation successful | 0 |
| Installation cancelled by user | 2, 5 |
| Reboot required | 8 |
| Miscellaneous: Setup could not start | 1 |
| Miscellaneous: Setup failed while installing | 3, 4 |
| Miscellaneous: Setup can't install here (a different PromptBackup service is installed, or a port given with /APPPORT or /DBPORT is taken) | 7 |
| Miscellaneous: installed, but its services did not start (details in `%ProgramData%\PromptBackup\logs\setup.log`) | 10 |

For the miscellaneous codes, the documentation link is https://promptbackups.com/contact.

## Partner Center: properties

- **Category:** Developer tools; secondary category: Productivity.
- **Privacy policy:** https://promptbackups.com/privacy. **Website:** https://promptbackups.com.
  **Support contact:** https://promptbackups.com/contact.
- **Product declarations:** tick "This app depends on non-Microsoft drivers or NT services" and explain it in the notes
  below. Leave the others unticked: the accessibility claim needs an end-to-end check with Narrator, High Contrast and
  Magnifier first; PromptBackup has no pen input and generates nothing with AI (it keeps what AI tools wrote).
- **System requirements:** memory: 4 GB minimum, 8 GB recommended. Everything else: not required.
- **Pricing and availability:** free; all markets; public and discoverable.

## Age ratings (IARC questionnaire)

Type: a utility / productivity app. It has no violence, fear, sexual content, gambling, bad language or drugs; users
can't talk to or share content with other users; it doesn't share the location; there are no purchases; it is not a
web browser or search engine. Expected rating: 3+ / Everyone.

## Notes for certification (at most 2,000 characters; add the date)

```text
PromptBackup keeps a copy of the user's AI chats (prompts and answers from Claude Code, GitHub Copilot and the browser)
on their own PC and makes them searchable. No account is needed. Nothing is sent over the internet unless the user
turns on Sync to cloud (off by default) and signs in to their cloud account.

NT services (declared): the setup installs two Windows services that are part of this product and are removed by its
uninstaller:
1. PromptBackup (our own service host, service\PromptBackup.exe, running the bundled Java app as LocalService): the app's local web page and MCP server on
   http://localhost:18080 (loopback only). AI tools save each answer to it in the background, also when no browser is
   open.
2. PromptBackupDB (the bundled PostgreSQL 17 as LocalService, 127.0.0.1:18432 only): the database with the chats.
They are services so that AI tools can save answers whenever they run, without the user starting anything first.
Nothing listens beyond this PC.

How to test:
1. Install, then open PromptBackup from the Start menu: the browser shows http://localhost:18080 ("Nothing backed up
   yet").
2. Click "Add prompt & response", type a question and an answer, Save: it appears in the list. Search for a word in it.
3. Optional, with Claude Code, VS Code with GitHub Copilot, Codex CLI or Gemini CLI installed: open
   "PromptBackup - Connect AI tools" from the Start menu; it says what it connected.
4. Uninstall from Settings > Apps: both services go, and it asks before deleting the saved chats.

The silent install (/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /TASKS="") leaves the user's AI-tool settings alone; the
Start-menu item connects them when the user asks.
```

## Store listing (English)

**Product name:** PromptBackup

**Short description:**
Never lose an AI answer again. PromptBackup saves every prompt and answer from Claude Code, GitHub Copilot, ChatGPT
and more on your own PC, and makes them searchable. Free, no account needed, nothing uploaded unless you turn on sync.

**Description** (no links or HTML in this field):

```text
PromptBackup saves every prompt and answer from your AI tools on your own PC and makes them searchable. Find the fix Claude Code gave you last month, the script Copilot wrote or the explanation ChatGPT gave you, in seconds.

How it saves your chats
After installing, open "PromptBackup - Connect AI tools" from the Start menu: Claude Code, GitHub Copilot (VS Code and IntelliJ), Claude Desktop, Codex CLI and Gemini CLI then save each answer on their own (a tool may first ask you to allow it). The included Chrome extension saves chats from ChatGPT, Gemini, Claude, Microsoft Copilot, Perplexity or any web page with one click, and your whole ChatGPT and Claude history comes in from their download files.

Find it again
Search by words, exact phrases, close matches and patterns across every project, and filter by project, AI tool, model, tag and date. Every code block from your answers is in one code library, ready to copy.

Private by design
Your chats are saved in a database on your own computer. PromptBackup needs no account, has no ads or analytics, and doesn't connect to the internet unless you turn on Sync to cloud. Export everything at any time; if you uninstall, it asks before deleting anything.

PromptBackup runs in the background as two Windows services, the app and its database, and opens in your browser at a local address on this PC.
```

**Product features** (one per line; the Store adds the bullets):

```text
Saves every prompt and answer from Claude Code, GitHub Copilot, Claude Desktop, Codex CLI and Gemini CLI on its own
Saves chats from ChatGPT, Gemini, Claude, Microsoft Copilot and Perplexity with the included Chrome extension
Brings in your whole ChatGPT and Claude history from their download files
Search by words, exact phrases, close matches and patterns across every project at once
Filters by project, AI tool, model, tag and date, and saved searches in the sidebar
A code library with every code block from your answers, ready to copy
A prompt library, with its prompts also as slash commands in Claude Code
Continue an earlier conversation in a new chat, in any AI tool
Finds API keys, tokens and passwords pasted into your chats and blanks them out when you say so
Stars, related answers and the follow-up questions of a conversation in order
Notebooks for the answers you want to keep
Export any answer or note as a PDF, or everything at once
Backups every night, kept until you delete them
Everything stays on your PC unless you turn on sync: no account needed, no ads or analytics
```

**Additional system requirements:**

```text
Windows 10 or 11, 64-bit
About 300 MB of disk space
A web browser: PromptBackup opens in it
```

**What's new in this version:** leave empty for the first submission.

## Images

`docs/store/images/` (`node docs/store/images/make-art.mjs` draws the logos):

| File | Size | Use |
| --- | --- | --- |
| `box-art-1x1.png` | 2160 × 2160 | Store logo (1:1 box art), required |
| `poster-art-2x3.png` | 1440 × 2160 | 2:3 poster art, recommended |
| `screenshot-1-answers.png` … `screenshot-5-search.png` | 1920 × 1080 | Screenshots in this order: a project's answers, an answer opened, the code library, keys and passwords, a search. Made from made-up chats (the key in screenshot 4 is not real) in a throwaway copy of the app |
