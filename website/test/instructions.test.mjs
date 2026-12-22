// The instructions the /docker and /kubernetes pages send GitHub Copilot users to (/copilot-instructions.md) are the ones
// the Windows setup writes for Copilot: they ask backup_prompt for Copilot's source, copilot-mcp, so Import from VS Code
// knows Copilot's chats from other AI tools'. Reads the build: run `node build.mjs` (or `--emulators`) first.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(path, import.meta.url), 'utf8').replace(/\r\n/g, '\n');
/** Instructions without their heading (the first line that isn't blank). */
const body = text => text.trim().slice(text.trim().indexOf('\n') + 1).trim();

describe('the instructions for GitHub Copilot', () => {
    const served = read('../dist/copilot-instructions.md');

    it('ask backup_prompt for the source copilot-mcp', () => {
        assert.match(served, /^- `source`: `copilot-mcp`/m);
    });

    it('are the Copilot copy in the repository, the text the setup writes, under the heading the setup gives it', () => {
        assert.match(served, /^\n# Prompt Backup \(MCP server `prompt-backup`\)\n/);
        assert.equal(body(served), body(read('../../integrations/copilot/.github/copilot-instructions.md')));
    });
});
