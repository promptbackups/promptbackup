# PromptBackup in Docker

For Linux and macOS, or anyone who prefers containers. The image is `connctedkart/promptbackup` on Docker Hub; the user guide is https://promptbackups.com/docker. On Windows the setup from https://promptbackups.com is
simpler: it also connects Claude Code, GitHub Copilot, Claude Desktop, Codex CLI and Gemini CLI for you, those you
have.

The image holds the app only; `compose.yml` runs it with its own PostgreSQL 17. Both stay on this computer: the app's
port is published on 127.0.0.1 only, and the database isn't published at all.

## Run it

```bash
docker compose -f docker/compose.yml up -d     # then open http://localhost:18080
```

- Another port: `PROMPTBACKUP_PORT=18081 docker compose -f docker/compose.yml up -d`
- Your own database password: set `PROMPTBACKUP_DB_PASSWORD` the first time you start it.
- Your data: the volumes `promptbackup_db` (the database) and `promptbackup_backups` (nightly backups, also listed on
  the app's Backup page).
- Update: `docker compose -f docker/compose.yml pull && docker compose -f docker/compose.yml up -d`
- Stop: `docker compose -f docker/compose.yml down` (keeps the data; `down -v` deletes it).

## Connect your AI tools

The MCP server is at `http://localhost:18080/mcp` (streamable HTTP).

- Claude Code: `claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp`, then copy
  `integrations/claude-code/CLAUDE.md` into `~/.claude/CLAUDE.md`.
- Other tools: see `mcp/README.md`.
- The Chrome extension talks to `http://localhost:18080` as it does on Windows.

## Build the image

From the repository root:

```bash
mvn -Prelease package -DskipTests              # the release build leaves out the developer's database settings
docker build --pull --platform linux/amd64,linux/arm64 -f docker/Dockerfile --build-arg VERSION=1.16.0 \
  -t connctedkart/promptbackup:1.16.0 -t connctedkart/promptbackup:latest .
docker push --all-tags connctedkart/promptbackup
```

The multi-platform build needs Docker Desktop's containerd image store (Settings > General).

The Docker Hub page (short description, overview, categories) is edited on hub.docker.com; the overview text is
`docker/DOCKERHUB.md`, so change it there first and paste it into the repository's overview.
