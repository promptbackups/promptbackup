# PromptBackup

[![Checks](https://github.com/promptbackups/promptbackup/actions/workflows/checks.yml/badge.svg)](https://github.com/promptbackups/promptbackup/actions/workflows/checks.yml)

Keeps every prompt and answer from your AI tools, word for word, and makes them searchable.
Works with Claude Code, GitHub Copilot, Claude Desktop, Codex CLI, Gemini CLI, ChatGPT, Gemini, Claude, Copilot and
Perplexity.

## Start in three steps

Your chats are saved on your PC and are sent nowhere unless you turn on Sync to cloud. Free, no account needed. For
Windows 10 and 11:

1. Download the setup from https://promptbackups.com.
2. Run it, then restart your AI tool.
3. Open http://localhost:18080 and search.

On macOS or Linux, [run it in Docker](docker/README.md) or [from source](QUICKSTART.md).

### In the cloud (beta)

Your chats are stored on our server, so you can reach them from any computer:

1. Sign in at https://app.promptbackups.com with Google or your email address.
2. On your account page, create a token, pick your AI tool, and copy its settings and saving instruction.
3. Use your AI tool as usual, then search at https://app.promptbackups.com.

The app on your PC can also copy its chats and notes there: Backup & restore, Sync to cloud.
More: [PromptBackup Cloud](docs/cloud.md).

## What you can do

- **Find** any old answer: full-text, typo-tolerant, exact or regex search, with filters.
- **Keep the best**: notes, notebooks, highlights, decisions and checklists.
- **Carry on** a long conversation in a new chat, without repeating yourself.
- **Reuse** your prompts from the Prompt library, and every code block your AI tools wrote.
- **Stay safe**: nightly backups, and pasted keys and passwords found and blanked out on request.

All of it, feature by feature: [docs/features.md](docs/features.md).

## Documentation

| You want to | Read |
|---|---|
| Run it from source in three steps | [QUICKSTART.md](QUICKSTART.md) |
| Connect your AI tool: MCP settings for each one | [docs/connect-ai-tools.md](docs/connect-ai-tools.md) |
| Settings, Windows service, backups | [docs/running.md](docs/running.md) |
| Add the browser extension | [chrome-extension/README.md](chrome-extension/README.md) |
| Call the REST API | [docs/rest-api.md](docs/rest-api.md) |
| See how it is built | [docs/architecture.md](docs/architecture.md), [decisions](docs/adr/) |
| See what changed | [release notes](docs/release-notes/) |
| Release, roll back and watch the live website and cloud | [delivery](docs/delivery.md), [monitoring](docs/monitoring.md) |
| Build the Windows setup, or run containers | [installer](installer/README.md), [Docker](docker/README.md), [Kubernetes](k8s/kubernetes.yaml) |
| Ready-made files for the MCP connection | [MCP](mcp/README.md), [Claude Code](integrations/claude-code/README.md), [Copilot](integrations/copilot/README.md) |
| Work on the website or legal texts | [website](website/README.md), [legal](docs/legal/README.md), [Microsoft Store](docs/store/microsoft-store.md) |

## Develop and verify

```bash
powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1   # everything below in one go, with a summary
mvn test                                   # Testcontainers postgres:17-alpine — Docker must be running
node scripts/test-markdown.js              # UI rendering helpers (snippet markers are HTML-safe)
python scripts/test-roundtrip.py           # against a running instance (default http://localhost:18080)
python scripts/test-workspace-notes.py
python scripts/mcp-smoke-test.py           # /mcp and /sse handshakes, 18 tools, origin guard
```

The scripts create their own workspaces and delete them afterwards. Layout: `workspace`, `prompt`, `notebook`, `note`,
`search` (query parser, SQL builder, snippets), `mcp` (tools + SSE server), `web` (errors, origin guard); schema in
`src/main/resources/db/migration` and, for the numbers the desktop and cloud editions gave different changes,
`src/main/resources/db/edition`; UI in `src/main/resources/static`.

## Contributing and license

Contributions are welcome ([CONTRIBUTING.md](CONTRIBUTING.md), [code of conduct](CODE_OF_CONDUCT.md)); report security
problems privately ([SECURITY.md](SECURITY.md)).

Copyright (C) 2026 The PromptBackup authors

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

You should have received a copy of the GNU General Public License along with this program ([LICENSE](LICENSE)). If
not, see <https://www.gnu.org/licenses/>. The parts PromptBackup bundles keep their own licenses:
[installer/THIRD-PARTY-NOTICES.txt](installer/THIRD-PARTY-NOTICES.txt).
