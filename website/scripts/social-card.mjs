// Draws the link-preview image src/assets/social-card.png (1200x630) from scripts/social-card.html with headless
// Chrome. Run it after changing the card: node website/scripts/social-card.mjs (set CHROME if Chrome is elsewhere).
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, '..', 'src', 'assets', 'social-card.png');
const chrome = process.env.CHROME ?? 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const profile = mkdtempSync(join(tmpdir(), 'pb-card-'));
try {
    execFileSync(chrome, [
        '--headless=new', `--user-data-dir=${profile}`, '--hide-scrollbars', '--force-device-scale-factor=1',
        '--window-size=1200,630', '--virtual-time-budget=2000', '--allow-file-access-from-files',
        `--screenshot=${out}`, pathToFileURL(join(here, 'social-card.html')).href,
    ], { stdio: 'ignore' });
    console.log(`wrote ${out}`);
} finally {
    rmSync(profile, { recursive: true, force: true });
}
