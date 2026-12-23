// node --test chrome-extension/test/prompts.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const Prompts = require('../content/prompts.js');
const manifest = JSON.parse(readFileSync(new URL('../manifest.json', import.meta.url)));
// the app's own rules for {{fields}}: the extension must fill a prompt exactly as the library does
const app = await import(new URL('../../src/main/resources/static/app.js', import.meta.url));

const BODIES = [
    'Review {{file}} for {{ Risk Level }} issues, then fix {{file}}.',
    '{{Target language}}, {{target-language}} and {{TARGET_LANGUAGE}}',
    'Traduis {{язык}} et {{日本語}} {{भाषा चुनें}}',
    'CI: ${{ secrets.x }} {{{x}}} {{user.name}} {{\n}}',
    '{{constructor}} and {{__proto__}}',
    'No fields.\r\n  Kept as typed  ',
];

test('fields are found and filled as the app does it', () => {
    for (const body of BODIES) {
        const fields = Prompts.fields(body);
        assert.deepEqual(fields, app.templateFields(body), body);
        const values = Object.fromEntries(fields.map((f, i) => [f.id, i % 2 ? '' : `$& ${f.label} $1`]));
        assert.equal(Prompts.fill(body, values), app.fillTemplate(body, values), body);
    }
});

const LIBRARY = [
    { id: 1, name: 'zeta', command: 'zeta', body: 'z', tags: [], starredAt: '2026-12-01T00:00:00Z' },
    { id: 2, name: 'Alpha', command: 'alpha', body: 'Explain {{topic}}', description: 'For newcomers', tags: ['Java'] },
    { id: 3, name: 'Résumé tips', command: 'resume-tips', body: 'b' },
    { id: 4, name: 'beta', command: 'beta', body: 'b', starredAt: '2026-12-02T00:00:00Z' },
];
const names = q => Prompts.search(LIBRARY, q).map(t => t.name);

test('starred prompts come first, then by name', () => {
    assert.deepEqual(names(''), ['beta', 'zeta', 'Alpha', 'Résumé tips']);
});

test('search finds every word in the name, description, text or tags, whatever case or accents', () => {
    assert.deepEqual(names('resume'), ['Résumé tips']);
    assert.deepEqual(names('java newcomers'), ['Alpha']);
    assert.deepEqual(names('EXPLAIN topic'), ['Alpha']);
    assert.deepEqual(names('nothing'), []);
});

test('the button\'s tooltip and the README name the shortcut of the manifest', () => {
    const key = manifest.commands['insert-prompt'].suggested_key.default;
    for (const file of ['../content/insert.js', '../README.md']) {
        const named = readFileSync(new URL(file, import.meta.url), 'utf8').match(/Alt\+Shift\+\w/g);
        assert.ok(named, file);
        assert.deepEqual([...new Set(named)], [key], file);
    }
});

// Which key Chrome really gives cannot be seen from here: Chrome 159, in an empty profile, assigned Alt+Shift+L and
// left the first choice, P in place of L, without a key.
test('the shortcut is a command of the manifest, and the story needs no new permission', () => {
    assert.equal(manifest.commands['insert-prompt'].suggested_key.default, 'Alt+Shift+L');
    assert.deepEqual(manifest.permissions, ['activeTab', 'contextMenus', 'storage', 'notifications']);
    assert.deepEqual(manifest.host_permissions, ['http://localhost/*', 'http://127.0.0.1/*', 'http://[::1]/*']);
    const scripts = manifest.content_scripts[0].js;
    assert.ok(scripts.indexOf('content/prompts.js') < scripts.indexOf('content/insert.js'));
});
