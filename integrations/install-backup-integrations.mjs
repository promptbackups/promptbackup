#!/usr/bin/env node
/**
 * One-time setup so every prompt is backed up automatically and "save this as a note" works everywhere, for the
 * current user and all projects: Claude Code (CLI, IntelliJ plugin, VS Code), GitHub Copilot in VS Code and IntelliJ,
 * Claude Desktop (the server only: its instruction is typed into the app), Codex CLI and Gemini CLI.
 *
 *   node integrations/install-backup-integrations.mjs [--server http://localhost:18080] [--remove]
 *                                                     [--home <sandbox dir>] [--no-claude-mcp]
 *
 * The work is done by the app itself (com.kvn.promptstore.setup.Integrations, which the Windows installer runs with
 * its bundled Java): this runs `java -jar target/prompt-store-*.war setup integrations --all …` from a source checkout,
 * so build first (mvn -q package -DskipTests). --all sets up every one of them even where it looks absent.
 * Idempotent; every changed file is first copied to *.bak; --remove undoes it.
 */
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const target = path.join(root, 'target');
const wars = fs.existsSync(target)
    ? fs.readdirSync(target).filter(f => /^prompt-store-.*\.war$/.test(f))
        .map(f => path.join(target, f)).sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs)
    : [];
if (!wars.length) {
    console.error('No target/prompt-store-*.war — build it first: mvn -q package -DskipTests');
    process.exit(2);
}
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', 'java') : 'java';
const result = spawnSync(java, ['-jar', wars[0], 'setup', 'integrations', '--all', ...process.argv.slice(2)],
    { stdio: 'inherit' });
if (result.error) {
    console.error(`Could not run ${java}: ${result.error.message} (Java 21 is needed)`);
    process.exit(2);
}
process.exit(result.status ?? 1);
