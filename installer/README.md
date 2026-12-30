# PromptBackup installer for Windows

`PromptBackup-Setup-<version>.exe` installs PromptBackup on a Windows 10/11 (x64) PC that has nothing else: no Java,
no database, no Node.js. The person installing needs administrator rights (one UAC prompt).

## What it installs

| Part | Where | Notes |
|------|-------|-------|
| The app (`prompt-store.war`) and its own Java runtime (Eclipse Temurin 21) | `C:\Program Files\PromptBackup` | service **PromptBackup**, http://localhost:18080, starts with Windows, restarts on failure (running out of memory included) |
| Its own PostgreSQL 17 | `C:\Program Files\PromptBackup\pgsql`, data in `%ProgramData%\PromptBackup\pgdata` | service **PromptBackupDB**, listens on `127.0.0.1:18432` only, password logins only (random passwords made at install) |
| AI tool connections (optional checkbox) | the installing user's settings | MCP server `prompt-backup` and the backup instructions for Claude Code (`~/.claude`), Copilot in VS Code (Copilot's own `~/.copilot/mcp-config.json`, which the Copilot CLI reads too, and VS Code's `mcp.json` for older VS Code; [ADR 7](../docs/adr/0007-copilot-own-mcp-file.md)) and in IntelliJ, Claude Desktop, Codex CLI and Gemini CLI ([ADR 15](../docs/adr/0015-codex-and-gemini-settings.md)) — only for the tools that are installed; result in `%LOCALAPPDATA%\PromptBackup\setup-integrations.log` |
| Chrome extension | `C:\Program Files\PromptBackup\chrome-extension` | Chrome does not let installers add extensions: `chrome://extensions` → Developer mode → **Load unpacked** → that folder (the finish page says so) |
| Start menu entry **PromptBackup** | | opens http://localhost:18080 |
| Start menu entry **PromptBackup - Connect AI tools** | | connects Claude Code, Copilot, Claude Desktop, Codex CLI and Gemini CLI of whoever clicks it (no admin rights) and says what it did: for installs without the checkbox (silent ones, such as the Microsoft Store's) and AI tools installed later; uninstalling removes what it added (`scripts\connect-ai-tools.ps1`) |
| Start menu entry **PromptBackup - Allow backup copies** | | lets the app's service write its backup copies to the folder chosen under **Backup & restore → Also keep a copy in…**, such as a folder OneDrive syncs: it asks the app for the folder, checks it, asks the person, then Windows (UAC), and grants that one folder to the service alone (`scripts\allow-backup-copies.ps1`; why, and what it checks: [ADR 2](../docs/adr/0002-backup-copies-setting-and-allow-step.md)) |

Both services run as `NT AUTHORITY\LocalService`. The app's service also has a SID of its own,
`NT SERVICE\PromptBackup` (`sc.exe sidtype PromptBackup unrestricted`, set on every install and update): the allow
step above grants a backup-copies folder to that SID only, never to LocalService. The program folder can be changed
only by Administrators and SYSTEM, wherever it is installed: the setup refuses a program folder with a link in it,
makes Administrators the owner of all of it, replaces the folder's own permissions (users, LocalService and app packages
read and run it) and resets everything in it to take only those. Everything else lives in `%ProgramData%\PromptBackup`: `.env` (the
app's settings: the setup rewrites only its database login, so settings added below it, such as
`PROMPTSTORE_BACKUP_CRON`, stay), `secrets\` (PostgreSQL superuser password, Administrators only), `logs\`
(`setup.log`, app and database logs), `backups\` (nightly exports, kept until the user deletes them).

Other AI tools are connected by hand: [docs/connect-ai-tools.md](../docs/connect-ai-tools.md).

**Updates keep everything:** run the new setup over the old one. The program files are replaced; the database and
everything else in `%ProgramData%\PromptBackup` stay (the database is migrated, never recreated:
`UpgradeKeepsDataTest`), as do the chosen ports, the integrations choice, and any `prompt-backup` connection that
points at another computer (a PromptBackup on the network or a cluster): only connections to this computer are
re-pointed (`IntegrationsTest`).

**Ports:** PromptBackup uses 18080 and its database 18432. When another program already uses one of them (or Windows
reserves it), the setup shows a **Ports** page with free ports filled in; anything else is refused. The chosen ports
are kept for later updates, and everything follows them: the Start-menu entry, the MCP address given to Claude Code and
Copilot, and the Chrome extension's default server address (`chrome-extension\install-config.json`; an address saved
in the extension's popup still wins). Silent installs: `/APPPORT=18090 /DBPORT=18440` (a busy or invalid one stops the
setup with the reason), or free ports are picked automatically. During an update the ports PromptBackup's own services
hold count as free; if another program took one meanwhile, the Ports page appears again.

**Update:** run a newer setup; it stops the services, replaces the program files and starts them again. The data stays.
**Uninstall:** Settings → Apps → PromptBackup. It removes the services and the Claude Code/Copilot settings it added,
then asks whether to delete the data (default: keep, so a later install picks it up again). Silent installs:
`PromptBackup-Setup-<version>.exe /VERYSILENT /SUPPRESSMSGBOXES [/TASKS=""]` (empty tasks = no Claude/Copilot setup).
Exit codes are Inno Setup's (0 = installed), plus **10** = installed, but the services did not start (see
`logs\setup.log`). The Microsoft Store installs this way: [docs/store/microsoft-store.md](../docs/store/microsoft-store.md).

The setup is not code-signed, so Windows SmartScreen may say "Windows protected your PC": **More info → Run anyway**.
With **Smart App Control** on (Windows 11) there is no "Run anyway": an unsigned setup does not start at all (Code
Integrity blocks its `.tmp` engine; event log `Microsoft-Windows-CodeIntegrity/Operational`, ID 3077). Only a signed
release runs there (see below).

If a PromptBackup service of another installation exists (for example one run from a source folder), remove it first
(as administrator: `sc.exe delete PromptBackup`); the setup refuses to take it over and stops before copying anything.

### Without the setup (.exe)

Where the setup cannot run (an unsigned build on a PC with Smart App Control), or to test, install from the payload with
the same scripts the setup uses (`installer\build.ps1 -PayloadOnly` makes `installer\build\payload`; any copy of that
folder works):

```powershell
powershell -ExecutionPolicy Bypass -File installer\build\payload\scripts\install.ps1     # one UAC prompt
```

It installs exactly what the setup installs (same folders, services, ports page logic: busy defaults move to the next
free port, `-Port` / `-DbPort` must be free) and connects Claude Code / Copilot of the user who ran it (`-NoIntegrations`
skips that). It also adds the Start-menu entries **PromptBackup** and **PromptBackup - Allow backup copies** and
**Settings → Apps → PromptBackup**, whose Uninstall runs
`scripts\uninstall.ps1` (it is installed next to the app):

```powershell
powershell -ExecutionPolicy Bypass -File "C:\Program Files\PromptBackup\scripts\uninstall.ps1"   # -RemoveData deletes the data too
```

Running `install.ps1` from a newer payload updates the installation (ports kept, data kept). It refuses an installation
made by the setup (update that with a newer setup; `uninstall.ps1` hands such one to its `unins000.exe`) and a developer
service. Logs: `%TEMP%\PromptBackup-install.log` / `PromptBackup-uninstall.log`, plus `logs\setup.log` in the data folder.

## Build it

Needs: JDK 21 + Maven (to build the app), Windows PowerShell, internet access once (downloads are cached in
`installer\.cache`), and [Inno Setup 6](https://jrsoftware.org/isinfo.php) for the last step.

```powershell
powershell -ExecutionPolicy Bypass -File installer\build.ps1              # → installer\dist\PromptBackup-Setup-<version>.exe
powershell -ExecutionPolicy Bypass -File installer\build.ps1 -SkipBuild   # reuse target\*.war
powershell -ExecutionPolicy Bypass -File installer\build.ps1 -PayloadOnly # stop before Inno Setup (installer\build\payload)
```

Third-party parts are pinned by version and SHA-256 in [`components.json`](components.json) (the build refuses a file
whose checksum differs): Temurin JRE 21, PostgreSQL 17 server binaries (`io.zonky.test.postgres` repackaging of the
EnterpriseDB build, from Maven Central). PostgreSQL gets the Visual C++ runtime DLLs it needs from the JRE. The app runs
as a service through `service\PromptBackup.exe`, a small host compiled from [`service`](service) by the build (with the
C# compiler that comes with Windows): it starts Java, keeps its output in size-rolled logs, stops it with Ctrl+C so the
app shuts down cleanly, and lets Windows restart the service when the app exits on its own. Java runs with
`-Xms64m -Xmx512m -XX:+ExitOnOutOfMemoryError` (`scripts/setup-services.ps1`): an app that runs out of memory ends at
once (exit code 3) instead of running on half broken, the host writes "The app stopped on its own (exit code 3)" to
`logs\PromptBackup.wrapper.log`, and Windows starts the service again after 10 s, 30 s, then 60 s, counting afresh
after an hour (`sc.exe failure` and `sc.exe failureflag`, set on every install and update). If the app stops 3 times
in a row, each less than 10 minutes after it started, it starts with its background work paused and says so on its
page, so a job that runs it out of memory can't keep it restarting (`RestartLoop`, `promptbackup-starts.txt` in the
backups folder).
Licenses: [`THIRD-PARTY-NOTICES.txt`](THIRD-PARTY-NOTICES.txt) and the `licenses` folder, both installed next to the
app. `licenses\texts` and `licenses\components` come from [`installer/licenses`](licenses) (texts from the SPDX
license list and each project's own license file at the bundled version); `licenses\java` is made by the build: the
license plugin's `THIRD-PARTY.txt` (the build fails on a license `pom.xml` does not allow) and the LICENSE/NOTICE files
inside each jar. A jar that ships no license file under a license needing its copyright line (MIT, BSD) fails the build
until its LICENSE is added to `installer/licenses/components` and mapped in `build.ps1`. When a bundled part changes
version, update its file in `installer/licenses/components` and `THIRD-PARTY-NOTICES.txt`.

### A release to sell

```powershell
powershell -ExecutionPolicy Bypass -File installer\build.ps1 -Release -CertThumbprint <SHA-1 thumbprint>
```

- **Details first:** `-Release` stops while `THIRD-PARTY-NOTICES.txt` still contains `[PLACEHOLDERS]` (an ordinary
  build only warns). The setup's license page is the repository's [`LICENSE`](../LICENSE) (GNU GPL v3), installed
  as `LICENSE.txt`.
- **Code signing:** the certificate must be in the Windows certificate store (`CurrentUser\My` or `LocalMachine\My`).
  A USB token's or a CA cloud signer's certificate appears there once its software is installed. The build needs
  `signtool.exe` from the Windows SDK ("Signing Tools for Desktop Apps"; or `-SignTool <path>`).
- **What gets signed:** `service\PromptBackup.exe` (the service host, built from this repository), the uninstaller
  and the setup, all with SHA-256 and an RFC 3161 timestamp (`-TimestampUrl`, default DigiCert). The build checks each
  signature, and with `-Release` that every `.exe`/`.dll` in the payload has a valid signature of its own, as the
  Microsoft Store requires (`signatures.ps1`).
- **Publisher name:** defaults to the certificate's name (`-Publisher` overrides it).
- **No source code ships.** The build uses the Maven `release` profile: classes keep line numbers but no local
  variable names, and the war carries no `pom.xml`. The build stops if a source, test, README or build file would
  reach the payload. What runs as text still ships as text: the UI and Chrome extension JavaScript, the PowerShell
  install scripts and the SQL migrations.
- **New certificates:** a freshly signed setup can still get a SmartScreen warning until enough people have downloaded
  it.

| File | Role |
|------|------|
| `PromptBackup.iss` | the Inno Setup wizard: files, tasks, shortcuts, uninstall, runs the scripts |
| `scripts/setup-services.ps1` | (elevated) creates the database on first install, registers and starts both services, waits until the app is healthy |
| `scripts/remove-services.ps1` | stops (`-StopOnly`, before an update) or removes the services of this installation |
| `scripts/install.ps1` / `scripts/uninstall.ps1` | install / uninstall without the setup exe (above); they run the scripts below |
| `scripts/connect-ai-tools.ps1` | the Start-menu item "PromptBackup - Connect AI tools": runs `setup integrations --installer` as the person who clicks it, shows the result |
| `scripts/allow-backup-copies.ps1` | the Start-menu item "PromptBackup - Allow backup copies": checks the folder chosen in the app, asks, then runs itself elevated to grant it to `NT SERVICE\PromptBackup` (Modify, that folder only) |
| `signatures.ps1` | (build) finds program files without a valid signature of their own; `build.ps1 -Release` stops on any |
| `scripts/ports.ps1` | `-Check <port>` / `-Next <port>`: whether a port is usable (nothing listens, Windows does not reserve it), the next usable one — the wizard's port checks |
| `java -jar prompt-store.war setup integrations` | AI-tool setup for the current user (`--remove` undoes it) — run by the wizard as the installing user |
| `java -jar prompt-store.war setup database …` | creates the app's role and database in the bundled PostgreSQL (passwords read from files) |
