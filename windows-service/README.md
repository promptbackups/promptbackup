# PromptBackup as a Windows service

Runs PromptBackup in the background from boot (no terminal or Claude session needed), restarts it if it crashes.

## Install / update

```powershell
mvn -q package -DskipTests                                   # in the project root: builds target\*.war
powershell -ExecutionPolicy Bypass -File windows-service\install.ps1
```

Approve the UAC prompt. The script:

- refuses to continue if something already listens on port 18080 (stop a hand-started `java -jar` first);
- downloads WinSW v2.12.0 if `WinSW.NET461.exe` is missing and checks its pinned SHA-256;
- copies the war and `.env` to `%ProgramData%\PromptBackup` (the `.env` is readable only by Administrators, SYSTEM
  and the service account);
- registers service **PromptBackup** (automatic, delayed start; runs as `NT AUTHORITY\LocalService`; restarts after
  10 s / 30 s / 60 s on failure) and waits until `http://127.0.0.1:18080/actuator/health` is `UP`.

It also lets the installing user start/stop the service and replace its war, so updates need no admin rights:

```powershell
mvn -q package -DskipTests
powershell -ExecutionPolicy Bypass -File windows-service\update.ps1     # no UAC: stop, copy the war, start, health check
```

Re-run `install.ps1` to change the Java, port or install folder, or after changing `.env`. Options: `-Port 18090`, `-InstallDir D:\PromptBackup`,
`-Java "C:\Program Files\Java\jdk-21\bin\java.exe"`.

## Operate

| What | How |
|------|-----|
| Status / start / stop | `services.msc` → PromptBackup, or `Get-Service PromptBackup`, `Restart-Service PromptBackup` (admin) |
| Logs | `%ProgramData%\PromptBackup\logs\PromptBackup.out.log` (rolling, 8 × 10 MB) and `install.log` |
| Backups | `%ProgramData%\PromptBackup\backups` — nightly at 02:30, kept until you delete them (Backup & restore); readable by the installing user only. Restore from the UI: sidebar → **Backup & restore** |
| Database down | the service keeps running and retries every 15 s; the UI shows a banner until the database is back |
| Change DB password | edit `.env` in the project, re-run `install.ps1` |
| Remove | `powershell -ExecutionPolicy Bypass -File windows-service\uninstall.ps1 [-RemoveFiles]` |
