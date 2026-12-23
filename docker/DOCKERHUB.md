# PromptBackup

**Never lose an AI answer again.** PromptBackup keeps every prompt and answer from Claude Code, GitHub Copilot and
Claude Desktop in a database on your own computer, and makes them searchable across all your projects.

- **Saved automatically, word for word.** Your AI tools send each answer to PromptBackup's MCP server at
  `http://localhost:18080/mcp`.
- **Easy to find again.** Search for exact phrases, close matches or regular expressions, and filter by project,
  model, tag and date.
- **Keep the best.** Put the answers you want to keep in notebooks, export them as PDF, and get a backup every night.
- **Private.** Your answers stay on your computer unless you turn on Sync to cloud (off by default). PromptBackup has
  no analytics, and it only answers requests addressed to `localhost`.

Website: [promptbackups.com](https://promptbackups.com). The same guide, step by step:
[promptbackups.com/docker](https://promptbackups.com/docker).

## Quick start

You need Docker with the Compose plugin (Docker Desktop includes it). In an empty folder:

```bash
curl -fsSLO https://promptbackups.com/docker-compose.yml
docker compose up -d
```

Then open <http://localhost:18080>. Port 18080 already taken? Start it with
`PROMPTBACKUP_PORT=18081 docker compose up -d`, and use that port in the steps below.

The Compose file runs this image with its own PostgreSQL 17. Only your computer can reach the app, and the database
isn't published at all:

```yaml
name: promptbackup

services:
  db:
    image: postgres:17-alpine
    environment:
      POSTGRES_DB: promptbackup
      POSTGRES_USER: promptbackup
      POSTGRES_PASSWORD: ${PROMPTBACKUP_DB_PASSWORD:-promptbackup}
    volumes:
      - db:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U promptbackup -d promptbackup"]
      interval: 5s
      timeout: 5s
      retries: 12
    restart: unless-stopped

  app:
    image: ${PROMPTBACKUP_IMAGE:-connctedkart/promptbackup:latest}
    depends_on:
      db:
        condition: service_healthy
    environment:
      DB_URL: jdbc:postgresql://db:5432/promptbackup
      DB_USERNAME: promptbackup
      DB_PASSWORD: ${PROMPTBACKUP_DB_PASSWORD:-promptbackup}
    ports:
      - "127.0.0.1:${PROMPTBACKUP_PORT:-18080}:18080"
    volumes:
      - backups:/data/backups
    restart: unless-stopped

volumes:
  db:
  backups:
```

## Run it without Compose

```bash
docker network create promptbackup
docker run -d --name promptbackup-db --network promptbackup \
  -e POSTGRES_DB=promptbackup -e POSTGRES_USER=promptbackup -e POSTGRES_PASSWORD=change-me \
  -v promptbackup_db:/var/lib/postgresql/data --restart unless-stopped postgres:17-alpine
docker run -d --name promptbackup-app --network promptbackup -p 127.0.0.1:18080:18080 \
  -e DB_URL=jdbc:postgresql://promptbackup-db:5432/promptbackup \
  -e DB_USERNAME=promptbackup -e DB_PASSWORD=change-me \
  -v promptbackup_backups:/data/backups --restart unless-stopped connctedkart/promptbackup:latest
```

Choose your own password instead of `change-me`. Keep `127.0.0.1:` in the port, so that only your computer can reach
PromptBackup.

## Connect your AI tools

The commands below are for a macOS or Linux terminal, or Git Bash on Windows.

### Claude Code

```bash
claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp
curl -fsSL https://promptbackups.com/claude-instructions.md >> ~/.claude/CLAUDE.md
```

The first line connects PromptBackup for all your projects. The second adds the instructions to back up every answer;
run it once. Then restart Claude Code.

### GitHub Copilot in VS Code

Run **MCP: Open User Configuration** from the command palette and make your `mcp.json` contain PromptBackup:

```json
{
  "servers": {
    "prompt-backup": { "type": "http", "url": "http://localhost:18080/mcp" }
  }
}
```

If the file already lists other servers, add only the `"prompt-backup"` line inside `"servers"`. Then add the
instructions that ask Copilot to back up every answer, and reload VS Code (**Developer: Reload Window**):

```bash
mkdir -p ~/.copilot
curl -fsSL https://promptbackups.com/copilot-instructions.md >> ~/.copilot/copilot-instructions.md
```

Use Copilot Chat in **Agent** mode, where it can use PromptBackup's tools.

### GitHub Copilot in IntelliJ and other JetBrains IDEs

Click the GitHub Copilot icon in the status bar, choose **Edit settings**, and under **MCP** click
**Edit in mcp.json**. Add the same `"prompt-backup"` entry inside `"servers"`, as for VS Code. Then paste
[the instructions](https://promptbackups.com/copilot-instructions.md) under
**Settings › Tools › GitHub Copilot › Customizations › Global**, and use Copilot Chat in **Agent** mode.

### GitHub Copilot CLI

Run `/mcp add`, name the server `prompt-backup`, choose **HTTP** and enter `http://localhost:18080/mcp`. It reads the
same `~/.copilot/copilot-instructions.md` as VS Code, so add the instructions as shown above if you haven't yet.

### Claude Desktop

Open **Settings › Developer › Edit Config** and add PromptBackup to `mcpServers`:

```json
"prompt-backup": {
  "command": "docker",
  "args": ["exec", "-i", "promptbackup-app-1",
           "java", "-jar", "/app/prompt-store.war", "mcp-stdio"]
}
```

If you started PromptBackup without Compose, the container is called `promptbackup-app` instead of
`promptbackup-app-1`. Quit Claude Desktop and open it again; the first time Claude uses a PromptBackup tool, choose
**Always allow**. On macOS, if Claude can't find `docker`, write its full path instead, such as
`/usr/local/bin/docker`.

## Settings

| Environment variable | Default | What it does |
|---|---|---|
| `DB_URL` | none: set it | Your PostgreSQL 17 database, such as `jdbc:postgresql://db:5432/promptbackup` |
| `DB_USERNAME` | `promptbackup` | The database user |
| `DB_PASSWORD` | empty | The database password |
| `PROMPTSTORE_BACKUP_CRON` | `0 30 2 * * *` | When the nightly backup runs (second, minute, hour, day, month, weekday) |
| `PROMPTSTORE_ATTACHMENTS_MAX_BYTES` | `104857600` | The largest image, video or audio file kept with a note or an imported chat (100 MB; at most 1 GiB, `1073741824`) |
| `PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES` | `17179869184` | The most bytes of pictures and voice clips one import of a ChatGPT download keeps (16 GB; it also stops at about twice the size of the file chosen) |
| `PROMPTSTORE_IMPORT_MAX_MEDIA_FILES` | `50000` | The most picture and voice clip files one import of a ChatGPT download keeps |
| `PROMPTSTORE_ALLOWED_HOSTS` | `localhost,127.0.0.1,[::1],::1` | The host names PromptBackup answers to |

The Compose file also reads `PROMPTBACKUP_PORT` (default `18080`) and `PROMPTBACKUP_DB_PASSWORD` (default
`promptbackup`; only the app can reach the database, but you can choose your own the first time you start it).

A size setting out of range stops PromptBackup at start, with a message in the container's log that names it.

**Memory.** Java's heap is at most 75% of the memory the container may use (`-XX:MaxRAMPercentage=75`). Backups,
restores and pictures are read a piece at a time, so large ones don't need more memory. If PromptBackup still runs
out of memory, it says so, then stops at once (`-XX:+ExitOnOutOfMemoryError`) instead of running on half broken, and
Docker starts it again, as the Compose file (`restart: unless-stopped`) and the `docker run` lines above
(`--restart unless-stopped`) ask. If it stops 3 times in a row, each less than 10 minutes after it started, it
starts with its background work paused (the code library, the keys and passwords check, checklists, automatic tags)
and says so at the top of the page, until it starts again after a normal stop.

## Your data

- Your saved answers are in the volume `promptbackup_db`. The nightly backups are in `promptbackup_backups` (the
  container's `/data/backups`), and the app's **Backup** page lists them.
- Update: `docker compose pull && docker compose up -d`. Your data stays.
- Stop: `docker compose down`. Adding `-v` also deletes your data.

## Tags

- `latest`: the newest release.
- `1.16.0`: PromptBackup 1.16.0, with everything added since 1.4.0, such as conversation titles and chapters,
  checklists, highlights, pins, the code library, the prompt library, saved searches, a dark theme and the check for
  keys and passwords.
- `1.4.0`: PromptBackup 1.4.0, which adds stars: star the answers you'll want again and find them in one click.
- `1.3.0`: PromptBackup 1.3.0, whose Chrome extension can save to a PromptBackup on your network.
- `1.2.0`: PromptBackup 1.2.0, which adds the Claude Desktop connection.
- `1.1.1`: PromptBackup 1.1.1.

Every tag is built for `linux/amd64` and `linux/arm64`, so it runs on Intel and AMD computers, ARM servers and Macs
with Apple silicon.

## Security

- PromptBackup runs as an unprivileged user inside the container.
- It only answers requests addressed to `localhost`, and refuses requests from other websites' pages. Publish its port
  on `127.0.0.1`, as above.
- It sends nothing over the internet unless you turn on Sync to cloud in Backup & restore.

## License

PromptBackup is free and open source: use it at home and at work, and read, change or share its
[source code](https://github.com/promptbackups/promptbackup) under the
[GNU General Public License](https://promptbackups.com/license), version 3 or later (`/app/LICENSE` in the image).
The image also contains Eclipse Temurin (GPLv2 with the Classpath Exception) and other open-source parts: see
`/app/THIRD-PARTY-NOTICES.txt` in the image.

A question or a problem? [Contact us](https://promptbackups.com/contact). Missing something?
[Suggest a feature](https://promptbackups.com/ideas).
