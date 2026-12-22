// node --test chrome-extension/test
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
    authHeaders, DEFAULTS, buildAnswerNote, buildSelectionNote, loadDefaults, normalizeServerUrl, parseTags, savedMessage, serverPermission,
    settingsToSave, siteForHost,
    withInstallConfig,
} from '../lib/common.js';

const settings = { ...DEFAULTS, workspace: 'research', notebook: 'AI answers', tags: 'web, AI' };

test('siteForHost recognises the supported AI sites', () => {
    assert.equal(siteForHost('chatgpt.com').id, 'chatgpt');
    assert.equal(siteForHost('chat.openai.com').id, 'chatgpt');
    assert.equal(siteForHost('gemini.google.com').id, 'gemini');
    assert.equal(siteForHost('claude.ai').id, 'claude');
    assert.equal(siteForHost('copilot.microsoft.com').id, 'copilot');
    assert.equal(siteForHost('www.perplexity.ai').id, 'perplexity');
    assert.equal(siteForHost('example.com'), null);
    assert.equal(siteForHost(''), null);
});

test('normalizeServerUrl accepts servers on this computer or the local network, nothing on the internet', () => {
    // this computer
    assert.equal(normalizeServerUrl(' http://localhost:18080/ '), 'http://localhost:18080');
    assert.equal(normalizeServerUrl('http://127.0.0.1:9000//'), 'http://127.0.0.1:9000');
    assert.equal(normalizeServerUrl('http://[::1]:18080'), 'http://[::1]:18080');
    // the local network: private IPv4 ranges and names that only exist on a local network
    assert.equal(normalizeServerUrl('http://192.168.1.43:31880/'), 'http://192.168.1.43:31880');
    assert.equal(normalizeServerUrl('http://10.0.0.5:18080'), 'http://10.0.0.5:18080');
    assert.equal(normalizeServerUrl('http://172.16.0.1:18080'), 'http://172.16.0.1:18080');
    assert.equal(normalizeServerUrl('http://172.31.255.254:18080'), 'http://172.31.255.254:18080');
    assert.equal(normalizeServerUrl('https://NAS.local:8443'), 'https://nas.local:8443');
    assert.equal(normalizeServerUrl('http://promptbackup.lan'), 'http://promptbackup.lan');
    assert.equal(normalizeServerUrl('http://box.home.arpa:31880'), 'http://box.home.arpa:31880');
    // the internet stays out: notes never leave the user's own network
    for (const url of ['https://evil.example', 'http://8.8.8.8:18080', 'http://172.32.0.1', 'http://172.15.0.1',
        'http://192.169.1.1', 'http://11.0.0.1', 'http://192.168.1.43.evil.example', 'http://local',
        'http://lan.evil.example', 'http://100.64.0.1']) {
        assert.throws(() => normalizeServerUrl(url), /this computer or your local network/, url);
    }
    assert.throws(() => normalizeServerUrl('not a url'), /URL/);
    assert.throws(() => normalizeServerUrl('file:///c:/x'), /http/);
});

test('serverPermission: nothing to ask for this computer; the server\'s own site on the local network', () => {
    assert.equal(serverPermission('http://localhost:18080'), null);
    assert.equal(serverPermission('http://127.0.0.1:9000'), null);
    assert.equal(serverPermission('http://[::1]:18080'), null);
    assert.deepEqual(serverPermission('http://192.168.1.43:31880'), { origins: ['http://192.168.1.43/*'] });
    assert.deepEqual(serverPermission('https://nas.local:8443'), { origins: ['https://nas.local/*'] });
});

test('a local setup points to this computer; only a configured Kubernetes / network setup points elsewhere', () => {
    // built in, and what the Windows setup writes into install-config.json: this computer, no extra permission
    assert.equal(DEFAULTS.serverUrl, 'http://localhost:18080');
    assert.equal(serverPermission(DEFAULTS.serverUrl), null);
    assert.equal(withInstallConfig({ serverUrl: 'http://localhost:18095' }).serverUrl, 'http://localhost:18095');
    // the Kubernetes setup's copy of the extension names the cluster's address in its install-config.json
    assert.equal(withInstallConfig({ serverUrl: 'http://192.168.1.43:31880' }).serverUrl, 'http://192.168.1.43:31880');
    assert.deepEqual(serverPermission('http://192.168.1.43:31880'), { origins: ['http://192.168.1.43/*'] });
});

test('the manifest lets Chrome ask for any server the popup accepts', () => {
    const manifest = JSON.parse(readFileSync(new URL('../manifest.json', import.meta.url), 'utf8'));
    for (const local of ['http://localhost/*', 'http://127.0.0.1/*', 'http://[::1]/*']) {
        assert.ok(manifest.host_permissions.includes(local), local); // granted at install, no question
    }
    // a network server is asked for when the user saves it: its origin must fall under an optional pattern
    for (const pattern of ['http://*/*', 'https://*/*']) {
        assert.ok(manifest.optional_host_permissions.includes(pattern), pattern);
    }
    assert.ok(!manifest.host_permissions.includes('http://*/*'), 'no access to every site at install');
});

test('parseTags trims, lowercases, drops blanks and duplicates', () => {
    assert.deepEqual(parseTags(' Kafka, retry,,KAFKA , '), ['kafka', 'retry']);
    assert.deepEqual(parseTags(''), []);
    assert.deepEqual(parseTags(undefined), []);
});

test('answer note: verbatim answer, question as source prompt, site source and tags', () => {
    const note = buildAnswerNote({
        siteId: 'chatgpt', answer: '## Use a DLT\r\n\n```java\nint x;\n```', question: 'How do I retry?\n',
        settings, form: {},
    });
    assert.deepEqual(note, {
        workspace: 'research', notebook: 'AI answers', title: '', content: '## Use a DLT\r\n\n```java\nint x;\n```',
        tags: ['chatgpt', 'web', 'ai'], source: 'chatgpt-web', sourcePrompt: 'How do I retry?\n',
    });
});

test('answer note: panel values override defaults; question can be left out', () => {
    const note = buildAnswerNote({
        siteId: 'gemini', answer: 'answer', question: 'q', settings,
        form: { workspace: ' PandIProject ', notebook: 'Design', title: ' My title ', tags: 'pins', includeQuestion: false },
    });
    assert.equal(note.workspace, 'PandIProject');
    assert.equal(note.notebook, 'Design');
    assert.equal(note.title, 'My title');
    assert.deepEqual(note.tags, ['pins']);
    assert.equal(note.sourcePrompt, null);
    assert.equal(note.source, 'gemini-web');
});

test('answer note: an empty answer is refused', () => {
    assert.throws(() => buildAnswerNote({ siteId: 'claude', answer: '  \n', question: 'q', settings, form: {} }),
        /empty/);
});

test('selection note: text plus a source link, site or web tag', () => {
    const note = buildSelectionNote({
        text: 'Selected **text**', pageUrl: 'https://example.com/a?b=1', pageTitle: 'Example [page]', siteId: null,
        settings,
    });
    assert.equal(note.content, 'Selected **text**\n\n---\nSource: [Example \\[page\\]](https://example.com/a?b=1)');
    assert.deepEqual(note.tags, ['web', 'ai']);
    assert.equal(note.source, 'web-selection');
    assert.equal(note.workspace, 'research');
    assert.equal(note.sourcePrompt, null);
    const fromChatGpt = buildSelectionNote({ text: 'x', pageUrl: 'https://chatgpt.com/c/1', pageTitle: 'ChatGPT',
        siteId: 'chatgpt', settings: DEFAULTS });
    assert.deepEqual(fromChatGpt.tags, ['chatgpt']);
    assert.equal(fromChatGpt.source, 'chatgpt-selection');
    assert.equal(fromChatGpt.workspace, DEFAULTS.workspace);
});

test('selection note: empty selection is refused', () => {
    assert.throws(() => buildSelectionNote({ text: ' ', pageUrl: 'https://a', pageTitle: '', siteId: null, settings }),
        /empty/);
});

test('savedMessage names notebook and workspace', () => {
    assert.equal(savedMessage({ notebook: 'General', workspace: 'research', title: 'T' }),
        'Saved "T" to My Notes › General (research)');
});

test('the installer\'s install-config.json sets the default server URL (local servers only)', () => {
    const installed = withInstallConfig({ serverUrl: 'http://localhost:18095/' });
    assert.equal(installed.serverUrl, 'http://localhost:18095');
    assert.deepEqual({ ...installed, serverUrl: DEFAULTS.serverUrl }, { ...DEFAULTS });
    for (const config of [{ serverUrl: 'https://evil.example' }, null, {}, { serverUrl: 42 }, 'text']) {
        assert.equal(withInstallConfig(config).serverUrl, DEFAULTS.serverUrl, JSON.stringify(config));
    }
});

test('loadDefaults reads install-config.json and falls back to the built-in defaults', async () => {
    const respond = value => async () => value;
    const fromFile = await loadDefaults(respond({ ok: true, json: async () => ({ serverUrl: 'http://127.0.0.1:18100' }) }),
        'chrome-extension://id/install-config.json');
    assert.equal(fromFile.serverUrl, 'http://127.0.0.1:18100');
    assert.deepEqual(await loadDefaults(async () => { throw new TypeError('Failed to fetch'); }, 'x'), DEFAULTS);
    assert.deepEqual(await loadDefaults(respond({ ok: false }), 'x'), DEFAULTS);
    assert.deepEqual(await loadDefaults(respond({ ok: true, json: async () => { throw new SyntaxError('bad'); } }), 'x'),
        DEFAULTS);
});

test('saving the popup does not pin the default server URL (so a port chosen by the installer keeps applying)', () => {
    const defaults = { ...DEFAULTS, serverUrl: 'http://localhost:18095' };
    const same = settingsToSave({ serverUrl: 'http://localhost:18095', workspace: 'w', notebook: 'n', tags: '' }, defaults);
    assert.deepEqual(same, { set: { workspace: 'w', notebook: 'n', tags: '' }, remove: ['serverUrl'] });
    const own = settingsToSave({ serverUrl: 'http://127.0.0.1:19000', workspace: 'w', notebook: 'n', tags: 'x' }, defaults);
    assert.deepEqual(own, { set: { serverUrl: 'http://127.0.0.1:19000', workspace: 'w', notebook: 'n', tags: 'x' }, remove: [] });
});

test('access to every https site is optional: requested from the popup, never at install', async () => {
    const { readFile } = await import('node:fs/promises');
    const manifest = JSON.parse(await readFile(new URL('../manifest.json', import.meta.url), 'utf8'));
    const { OTHER_SITE_ORIGINS, otherSitesPermission } = await import('../lib/common.js');
    // optional, beside http://*/* for a server on the local network (see the manifest test above)
    assert.ok(OTHER_SITE_ORIGINS.every(o => manifest.optional_host_permissions.includes(o)), `${manifest.optional_host_permissions}`);
    assert.ok(!manifest.host_permissions.some(p => p.startsWith('https://')), `install-time https access: ${manifest.host_permissions}`);
    const request = otherSitesPermission();
    request.origins.push('changed');
    assert.deepEqual(otherSitesPermission(), { origins: ['https://*/*'] }); // a fresh object every time
});

test('PromptBackup Cloud is the one server on the internet, over https only, and Chrome asks first', () => {
    assert.equal(normalizeServerUrl('https://app.promptbackups.com/'), 'https://app.promptbackups.com');
    assert.throws(() => normalizeServerUrl('http://app.promptbackups.com'), /local network/);
    assert.throws(() => normalizeServerUrl('https://app.promptbackups.com.evil.example'), /local network/);
    assert.throws(() => normalizeServerUrl('https://app.promptbackups.com:444'), /local network/);
    assert.deepEqual(serverPermission('https://app.promptbackups.com'),
        { origins: ['https://app.promptbackups.com/*'] });
});

test('the token is sent to PromptBackup Cloud and nowhere else', () => {
    assert.deepEqual(authHeaders('https://app.promptbackups.com', ' pbk_abc '), { Authorization: 'Bearer pbk_abc' });
    assert.deepEqual(authHeaders('http://localhost:18080', 'pbk_abc'), {});
    assert.deepEqual(authHeaders('http://192.168.1.43:31880', 'pbk_abc'), {});
    assert.deepEqual(authHeaders('https://app.promptbackups.com', ''), {});
});
