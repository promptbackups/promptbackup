# PromptBackup

Spring Boot 4.2 / Java 21 app that backs up AI-chat prompts and responses verbatim per workspace into PostgreSQL 17,
with notebooks/notes, a REST API (`/api`), an MCP server `prompt-backup` (`/mcp` streamable HTTP + `/sse` SSE) and a
static UI at http://localhost:18080 (loopback only). Free software under GPL-3.0-or-later (`LICENSE`).

- Run: `mvn spring-boot:run` from the project root. The database comes from `DB_URL`/`DB_USERNAME`/`DB_PASSWORD` in
  an untracked `.env` (never commit it, or any other secret), else the Windows installer's local database on
  `127.0.0.1:18432`. Port 18080 is taken while an installed PromptBackup service runs (`PORT=18081`).
- Test: `mvn test` (Testcontainers `postgres:17-alpine`; Docker must be running; never point tests at a real
  database). Also `node scripts/test-markdown.js`, `node --test chrome-extension/test/*.test.mjs`,
  `installer\test\installer-scripts.tests.ps1`, and in `website`: `node build.mjs --emulators`, then `npm test`.
  `scripts\check-all.ps1` runs most of them; `.github/workflows/checks.yml` runs them on GitHub.
- Code is organised by feature: `workspace`, `prompt`, `notebook`, `note`, `search` (query parser, SQL builder,
  snippets), `attachment` (image/video/audio copies, content-addressed by SHA-256), `backup`, `chatimport` (ChatGPT and
  Claude export files, and Claude Code session `.jsonl` files from `.claude/projects`: `ClaudeCodeSession`; the format
  is undocumented, so unknown lines are skipped, never fatal), `conversation` (the conversations list: every
  conversation once, sessions grouped like `PromptRepository`'s thread `SESSION_ROWS`; keep the two in step), `mcp`,
  `web` (errors, local-origin guard), `setup`
  (installer tasks run as
  `java -jar prompt-store.war setup integrations|database`), `tagging` (automatic tags from the text, offline:
  dictionary `resources/tagging/terms.txt` + fallback keywords; `auto_tags`/`tagged_version` columns; background
  backfill; bump `Tagging.VERSION` after changing the dictionary), `savedsearch` (named searches for the sidebar; they
  travel with backups), `code` (the code library: fenced code blocks of every answer in `code_block`, read when an
  answer is saved or edited and by a background job for older or restored ones; bump `CodeBlocks.VERSION` after
  changing what the extractor finds), `template` (prompt templates with `{{fields}}`, `Placeholders` mirrors app.js
  `templateFields`/`fillTemplate`; `mcp/TemplatePrompts` serves each one as an MCP prompt, i.e. a slash command, on
  `/mcp` and `/sse`; they travel with backups), `secret` (the "Keys and passwords" check: `Secrets` finds API keys,
  tokens, private keys and passwords in prompts and responses, offline; findings in `secret_finding` (never the value:
  kind, position, hint, masked text around it, SHA-256), "not a secret" in `secret_ignored`; checked when a chat is
  saved or edited and by a background job; blanking out goes through `PromptService.update`; bump `Secrets.VERSION`
  after changing what the detector finds), `suggestion` (changes AI tools suggest over MCP `suggest_change`: move
  chats, name a conversation, delete chats; kept in `suggestion` until the user applies (through `PromptMover`,
  `PromptService.renameConversation` or `bulkDelete`) or dismisses one; no MCP tool moves or deletes chats itself).
- Windows installer for other PCs (bundled JRE + PostgreSQL, two services): `installer/` — `installer\build.ps1`
  builds `installer\dist\PromptBackup-Setup-<version>.exe` (needs Inno Setup 6); pinned parts in
  `installer/components.json`. The app service runs through our own host, `installer/service` (C# 5, compiled by
  build.ps1 with the compiler that comes with Windows; `installer\test\service-host.tests.ps1`, and on GitHub
  `installer\test\setup-e2e.ps1` installs the setup silently and checks the real service, once fresh and once as an
  update over 1.9.0, the last release that ran WinSW). Updates must keep everything: data and settings live in
  `%ProgramData%\PromptBackup`, migrations only add, the setup rewrites only its own lines of `.env` and re-points only
  AI-tool connections that reach this computer (`UpgradeKeepsDataTest`, `IntegrationsTest`,
  `installer\test\installer-scripts.tests.ps1`, and the update run of `setup-e2e.ps1`).
  Microsoft Store: `docs/store/microsoft-store.md`.
- Download site promptbackups.com: `website/` (Firebase Hosting + Auth + Firestore + Cloud Storage + Cloud Function
  `api`); deploy steps in `website/README.md`.
- Persistence is `JdbcClient` + native SQL; schema changes go in a new Flyway file
  `src/main/resources/db/migration/V<n>__*.sql`: never edit a migration that has shipped. Full-text vectors must go
  through the `pb_*tsv` functions (they never overflow the 1 MB tsvector limit).
- Prompt/response/note content is stored byte-for-byte: never trim or normalise it.
- UI: `src/main/resources/static` — `index.html` loads only `theme.js` (picks the light or dark theme before the page
  is drawn), `styles.css`, `math.js` (LaTeX → MathML for the math in answers; null for anything it does not read),
  `markdown.js` (dependency-free renderer) and `app.js` (one vanilla ES module; the Inter font comes from a webjar). Colours are CSS variables: a new colour of `:root` needs its dark value in
  `:root[data-theme="dark"]` too (`scripts/test-markdown.js` checks it and the contrast).
- Keep the promises in `docs/legal/README.md`: the app connects to the internet only when the user turns on Sync to cloud, the browser extension sends
  nothing without a click, and the website collects only what the privacy policy lists.
