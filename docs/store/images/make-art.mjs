// Draws the Microsoft Store logos from art.html with headless Chrome (like website/scripts/social-card.mjs):
//   node docs/store/images/make-art.mjs      (set CHROME if Chrome is elsewhere)
// box-art-1x1.png 2160x2160 (the required 1:1 box art) and poster-art-2x3.png 1440x2160 (2:3 poster art).
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const chrome = process.env.CHROME ?? 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const page = pathToFileURL(join(here, 'art.html')).href;

for (const [file, width, height, kind] of [['box-art-1x1.png', 2160, 2160, 'box'], ['poster-art-2x3.png', 1440, 2160, 'poster']]) {
    const profile = mkdtempSync(join(tmpdir(), 'pb-store-art-'));
    try {
        execFileSync(chrome, [
            '--headless=new', `--user-data-dir=${profile}`, '--hide-scrollbars', '--force-device-scale-factor=1',
            `--window-size=${width},${height}`, '--virtual-time-budget=2000', '--allow-file-access-from-files',
            `--screenshot=${join(here, file)}`, `${page}#${kind}`,
        ], { stdio: 'ignore' });
        console.log(`wrote ${join(here, file)}`);
    } finally {
        rmSync(profile, { recursive: true, force: true });
    }
}
