// What /account says and sends when someone deletes their account: the page's own script, bundled with its sign-in and
// API stood in for, on a stand-in page made from the ids in account.html.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { before, describe, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

const html = readFileSync(new URL('../src/pages/account.html', import.meta.url), 'utf8');

const STUBS = {
    './firebase.js': `
        const page = () => globalThis.accountPage;
        export const $ = id => page().element(id);
        export const show = (id, visible = true) => { page().element(id).hidden = !visible; };
        export const api = (method, path) => page().api(method, path);
        export const auth = {};
        export const currentUser = async () => ({});
        export const authMessage = e => e.message;`,
    '@firebase/auth': `
        export const signOut = async () => { globalThis.accountPage.signedOut = true; };
        export const sendEmailVerification = async () => {};`,
};

let script;
before(async () => {
    const out = await build({
        entryPoints: [fileURLToPath(new URL('../src/app/account.js', import.meta.url))],
        bundle: true, write: false, format: 'esm', logLevel: 'silent',
        plugins: [{
            name: 'stubs',
            setup(b) {
                b.onResolve({ filter: /^(\.\/firebase\.js|@firebase\/auth)$/ }, a => ({ path: a.path, namespace: 'stub' }));
                b.onLoad({ filter: /./, namespace: 'stub' }, a => ({ contents: STUBS[a.path] }));
            },
        }],
    });
    script = out.outputFiles[0].text;
});

const ME = { email: 'me@example.com', emailVerified: true, createdAt: '2026-12-01T00:00:00Z', downloadCount: 0, role: 'user' };

/** Opens the page. `answers` is what the API says to "METHOD path"; an Error is a refusal. */
async function openPage(answers) {
    const elements = new Map();
    for (const [, attributes, id] of html.matchAll(/<\w+\s([^>]*\bid="([\w-]+)"[^>]*)>/g)) {
        const listeners = {};
        elements.set(id, {
            hidden: /(^|\s)hidden(\s|$)/.test(attributes), textContent: '', className: '', disabled: false,
            addEventListener: (type, listener) => { listeners[type] = listener; },
            click: () => listeners.click(),
            focus() {},
        });
    }
    const page = {
        calls: [],
        element(id) {
            assert.ok(elements.has(id), `account.html has no element "${id}"`);
            return elements.get(id);
        },
        shown: id => !page.element(id).hidden,
        async api(method, path) {
            page.calls.push(`${method} ${path}`);
            const answer = { 'GET /account': ME, ...answers }[`${method} ${path}`];
            assert.ok(answer, `unexpected request: ${method} ${path}`);
            if (answer instanceof Error) throw answer;
            return answer;
        },
    };
    globalThis.accountPage = page;
    globalThis.location = { replace() {}, assign() {}, href: '' };
    // a different address each time, so that the script runs again
    openPage.count = (openPage.count ?? 0) + 1;
    await import(`data:text/javascript,${encodeURIComponent(`${script}\n// ${openPage.count}`)}`);
    page.calls.length = 0;
    return page;
}

/** The words of one element of account.html, tags and line breaks taken out. */
function words(id) {
    const [, tag] = new RegExp(`<(\\w+)\\s[^>]*\\bid="${id}"`).exec(html) ?? [];
    assert.ok(tag, `account.html has no element "${id}"`);
    const from = html.indexOf(`id="${id}"`);
    const rest = html.slice(html.indexOf('>', from) + 1);
    let depth = 1, end = 0;
    for (const m of rest.matchAll(new RegExp(`<(/?)${tag}\\b`, 'g'))) {
        depth += m[1] ? -1 : 1;
        end = m.index;
        if (!depth) break;
    }
    return rest.slice(0, end).replace(/<[^>]*>/g, '').replace(/\s+/g, ' ').trim();
}

describe('deleting an account on /account', () => {
    test('without a cloud account: the same question as before, then everything goes', async () => {
        const page = await openPage({
            'GET /account/deletion': { cloud: false, paying: false },
            'DELETE /account': { deleted: true, signInKept: false },
        });
        await page.element('delete').click();
        assert.deepEqual(page.calls, ['GET /account/deletion']);
        assert.equal(page.shown('confirm-delete'), true);
        assert.equal(page.shown('delete-plain'), true);
        assert.equal(page.shown('delete-cloud'), false);

        await page.element('delete-yes').click();
        assert.deepEqual(page.calls, ['GET /account/deletion', 'DELETE /account']);
        assert.equal(page.signedOut, true);
        assert.equal(page.shown('deleted'), true);
        assert.equal(page.shown('deleted-all'), true);
        assert.equal(page.shown('deleted-kept'), false);
    });

    test('with a cloud account: told first that the sign-in stays, then only the website account goes', async () => {
        const page = await openPage({
            'GET /account/deletion': { cloud: true, paying: false },
            'DELETE /account?keepSignIn=true': { deleted: true, signInKept: true },
        });
        await page.element('delete').click();
        assert.deepEqual(page.calls, ['GET /account/deletion']);
        assert.equal(page.shown('delete-cloud'), true);
        assert.equal(page.shown('delete-plain'), false);
        assert.equal(page.shown('delete-paying'), false);
        assert.equal(page.element('delete-yes').textContent, 'Delete my website account');

        await page.element('delete-yes').click();
        assert.deepEqual(page.calls.at(-1), 'DELETE /account?keepSignIn=true');
        assert.equal(page.shown('deleted-kept'), true);
        assert.equal(page.shown('deleted-all'), false);
        assert.equal(page.element('title').textContent, 'Your website account is deleted');
    });

    test('with a subscription that still charges: told it is not cancelled by this', async () => {
        const page = await openPage({ 'GET /account/deletion': { cloud: true, paying: true } });
        await page.element('delete').click();
        assert.equal(page.shown('delete-paying'), true);
    });

    test('when nobody can say, no question is asked and nothing is deleted', async () => {
        const page = await openPage({ 'GET /account/deletion': new Error('We couldn\'t check.') });
        await page.element('delete').click();
        assert.equal(page.shown('confirm-delete'), false);
        assert.equal(page.element('delete-check').textContent, 'We couldn\'t check.');
        assert.equal(page.element('delete').disabled, false, 'they can try again');
    });

    test('the words say what stays, and where to cancel or delete the rest', () => {
        const link = 'href="https://app.promptbackups.com/profile.html"';
        assert.ok(html.includes(link), 'a link to the cloud account page');
        assert.match(words('delete-cloud'), /PromptBackup Cloud account, which uses the same sign-in/);
        assert.match(words('delete-cloud'), /sign-in, with your email address, is kept/);
        assert.match(words('delete-paying'), /doesn't cancel your Pro subscription.*cancel it on your cloud account page/);
        assert.match(words('deleted-kept'), /sign-in, with your email address, is kept/);
    });
});
