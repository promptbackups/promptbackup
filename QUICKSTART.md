# Quick start: run PromptBackup from source

From a fresh clone to PromptBackup in your browser in three steps, on Windows, macOS or Linux.

## What you need

- **Java 21** (a JDK)
- **Docker** (Docker Desktop on Windows and macOS): runs the database and the tests
- **Git**
- **Node.js 22**: only for the page and extension tests

No Maven to install: the wrapper (`mvnw`, `mvnw.cmd`) downloads it.

## 1. Start the database

PostgreSQL 17 in Docker, on `127.0.0.1:18432`, where the app looks by default. Choose your own password:

```bash
docker run -d --name promptbackup-db --restart unless-stopped -e POSTGRES_DB=promptbackup -e POSTGRES_USER=promptbackup -e POSTGRES_PASSWORD=choose-a-password -p 127.0.0.1:18432:5432 -v promptbackup-db:/var/lib/postgresql/data postgres:17-alpine
```

Keep the `-alpine` image: the standard one refuses old time zone names such as `Asia/Calcutta`, which Java still
uses on some Windows PCs.

## 2. Get the code and give it the password

```bash
git clone https://github.com/promptbackups/promptbackup
cd promptbackup
echo 'DB_PASSWORD=choose-a-password' > .env
```

On Windows PowerShell, write the last line as `Set-Content .env 'DB_PASSWORD=choose-a-password'`. The app reads
`.env` from the folder it starts in, and Git ignores it.

## 3. Run it

```bash
./mvnw spring-boot:run          # Windows: .\mvnw.cmd spring-boot:run
```

Open **http://localhost:18080**. The first run downloads Maven and the libraries (a few minutes); after that it
starts in seconds. The first start also creates the tables. **Ctrl+C** stops it.

To check it is up, open http://localhost:18080/actuator/health: it says `"status":"UP"`.

## Connect your AI tools (optional, once)

With the app stopped (`clean` empties `target`), build it and let it set up the AI tools you have. On Windows: Claude
Code, GitHub Copilot (VS Code, IntelliJ), Claude Desktop, Codex CLI and Gemini CLI. On macOS and Linux: Claude Code,
Codex CLI and Gemini CLI; [connect the others by hand](docs/connect-ai-tools.md). They then back up every answer
through the MCP server at `http://localhost:18080/mcp` (in Claude Desktop, add the
[saving instruction](docs/connect-ai-tools.md#claude-desktop) yourself). Restart them afterwards; add `--remove` at the
end to undo it.

```bash
./mvnw -q clean package -DskipTests
java -jar target/prompt-store-*.war setup integrations
```

On Windows PowerShell: `.\mvnw.cmd -q clean package -DskipTests`, then
`java -jar (Get-Item target\prompt-store-*.war).FullName setup integrations`.

## While you work on it

- **Page** (`src/main/resources/static`): save and refresh the browser. No build or restart needed.
- **Java**: Ctrl+C, then `spring-boot:run` again.
- **Browser extension**: in `chrome://extensions`, turn on Developer mode, **Load unpacked**, pick `chrome-extension`.
- **Tests**:

  ```bash
  ./mvnw test                                    # the server; Docker must be running
  node scripts/test-markdown.js                  # the page
  node --test chrome-extension/test/*.test.mjs   # the browser extension
  ```

  On Windows, `powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1` runs most checks in one go.

## Settings

Put them in `.env` (or the environment):

| Setting | Default | What it is |
|---------|---------|------------|
| `DB_URL` | `jdbc:postgresql://127.0.0.1:18432/promptbackup` | the database |
| `DB_USERNAME` / `DB_PASSWORD` | `promptbackup` / none | its user and password |
| `PORT` | `18080` | the web port |
| `SERVER_ADDRESS` | `127.0.0.1` | keep it: PromptBackup has no login, so it answers only this PC |

## If something goes wrong

- **Port 18080 is taken** (an installed PromptBackup runs there): add `PORT=18081` to `.env`.
- **"Database unavailable" banner**: the database isn't running. Run `docker start promptbackup-db`; the app picks
  it up again by itself, no restart needed.
- **"password authentication failed"**: `.env` has another password than the one the database was first created
  with. The volume keeps the first one: put that one in `.env`.
- **`invalid value for parameter "TimeZone"`**: the database runs the standard image. Use `postgres:17-alpine`.
- **The server tests don't start**: Docker isn't running (the tests start their own PostgreSQL in a container).

More: [Run from source](docs/running.md#run-from-source-spring-boot) (every setting, the Windows service,
MCP) and [CONTRIBUTING.md](CONTRIBUTING.md). To install PromptBackup on a PC without Java or Docker, use the Windows
setup from https://promptbackups.com.
