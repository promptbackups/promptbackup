#!/usr/bin/env node
/**
 * Writes the ready-made files under integrations/<tool>/ from the app's one source of per-tool settings
 * (src/main/resources/static/connect-tools.js). Run it after changing a tool there; node scripts/test-markdown.js fails
 * until the files match.
 *
 *   node integrations/write-ready-made.mjs
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { CONNECT_TOOLS, connectGuide } from '../src/main/resources/static/connect-tools.js';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
for (const { id } of CONNECT_TOOLS) {
    for (const file of connectGuide(id, { server: 'http://localhost:18080' }).files) {
        const path = resolve(root, file.path);
        // a file that differs only in its line endings (a Windows checkout) is left alone
        if (existsSync(path) && readFileSync(path, 'utf8').replaceAll('\r\n', '\n') === file.text) continue;
        mkdirSync(dirname(path), { recursive: true });
        writeFileSync(path, file.text);
        console.log(file.path);
    }
}
