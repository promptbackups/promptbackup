// npm test: runs test/*.test.mjs inside the Auth and Firestore emulators.
// On Windows, `firebase emulators:exec` leaves the Firestore emulator's Java process running after it says it has
// stopped, and the next run then fails with "port taken"; this stops that process afterwards.
import { execFileSync, spawnSync } from 'node:child_process';

const result = spawnSync('firebase', [
    'emulators:exec', '--only', 'auth,firestore', '--project', 'demo-promptbackups',
    '"node --test test/*.test.mjs"', // one argument: quoted, because the shell joins them
], { stdio: 'inherit', shell: true });

if (process.platform === 'win32') {
    const script = "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | "
        + "Where-Object { $_.CommandLine -like '*cloud-firestore-emulator*' -and $_.CommandLine -like '*demo-promptbackups*' } | "
        + 'ForEach-Object { Stop-Process -Id $_.ProcessId -Force }';
    try {
        execFileSync('powershell.exe', ['-NoProfile', '-Command', script], { stdio: 'ignore' });
    } catch { /* nothing left to stop */ }
}
process.exit(result.status ?? 1);
