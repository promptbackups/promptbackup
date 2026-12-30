// The header is firm: one header for every page (src/header.html, which the build puts on each page), with the same
// entries in the same order at every width, signed in or not. Narrower screens move the plain links to rows of their
// own, which wrap so that every link is on screen without swiping, and the account entry keeps its room while the sign-in state arrives, so nothing in the
// header appears, disappears or moves after the page loads. It also says PromptBackup is open source and takes a
// visitor to its code on GitHub in one click.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';

const path = name => new URL(`../src/${name}`, import.meta.url);
const read = name => readFileSync(path(name), 'utf8');
const SOURCE = 'https://github.com/promptbackups/promptbackup';
const CLOUD = 'https://app.promptbackups.com';
const HEADER = existsSync(path('header.html')) ? read('header.html') : '';
const CSS = read('styles.css');

/** What a screen reader reads for a link: its label, or its text without the decorative icon. */
function nameOf(attributes, inner) {
    const label = /aria-label="([^"]*)"/.exec(attributes);
    if (label) return label[1];
    return inner.replace(/<svg[\s\S]*?<\/svg>/g, '').replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
}

/** The links of the header row in order, as [address, name]; the account menu's own links are not in the row. */
const row = html => [...html.replace(/<div class="profile-menu"[\s\S]*?<\/div>/, '')
    .matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a>/g)]
    .map(([, attributes, inner]) => [/href="([^"]*)"/.exec(attributes)[1], nameOf(attributes, inner)]);

/** Every style rule as [selector, declarations], those inside @media blocks included. */
const rules = css => [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .map(([, selector, body]) => [selector.trim(), body]);

describe('one header for every page', () => {
    for (const template of ['index.html', 'page.html']) {
        it(`${template} takes the shared header and has none of its own`, () => {
            const html = read(template);
            assert.equal(html.match(/\{\{HEADER\}\}/g)?.length, 1, 'one {{HEADER}}');
            assert.doesNotMatch(html, /<header\b/, 'no header markup of its own');
        });
    }

    it('the same entries in the same order: the site, its pages, then Open source, Download and the account', () => {
        assert.deepEqual(row(HEADER), [
            ['/', 'PromptBackup home'],
            ['/#chrome', 'Chrome extension'],
            ['/#install', 'Install'],
            ['/#how', 'How it works'],
            ['/#specs', 'Features'],
            ['/#faq', 'Questions'],
            ['/ideas', 'Ideas'],
            [CLOUD, 'Cloud (beta)'],
            [SOURCE, 'Open source on GitHub'],
            ['/download', 'Download'],
            ['/signin', 'Sign in'],
        ]);
    });

    it('no Admin link in the row: admins find it in the account menu, so the row does not change for them', () => {
        assert.ok(!row(HEADER).some(([href]) => href === '/admin'), 'no Admin in the row');
        const menu = /<div class="profile-menu"[\s\S]*?<\/div>/.exec(HEADER)?.[0] ?? '';
        assert.match(menu, /<a href="\/admin" id="profile-admin" hidden>Admin<\/a>/);
    });

    it('the GitHub mark is decoration: the words name the link', () => {
        const link = /<a class="nav-source" href="([^"]*)">([\s\S]*?)<\/a>/.exec(HEADER);
        assert.ok(link, 'the Open source link');
        assert.equal(link[1], SOURCE);
        assert.match(link[2], /<svg[^>]*aria-hidden="true"/);
    });

    for (const template of ['index.html', 'page.html']) {
        it(`${template} loads the font early, so the header's words keep their width after the first paint`, () => {
            assert.match(read(template),
                /<link rel="preload" href="\/assets\/inter-latin-wght\.woff2" as="font" type="font\/woff2" crossorigin>/);
        });
    }
});

describe('nothing in the header moves after the page loads', () => {
    it('"Sign in" and the profile icon both start hidden, so nobody sees the wrong one first', () => {
        assert.match(HEADER, /<a class="nav-account" id="nav-account" href="\/signin" hidden>Sign in<\/a>/);
        assert.match(HEADER, /<div class="profile" id="profile" hidden>/);
    });

    it('the account entry keeps its room, shown or not, whichever of the two it shows', () => {
        const css = rules(CSS);
        assert.ok(css.some(([selector, body]) => selector === '.account > *' && /grid-area: 1 \/ 1;/.test(body)),
            '"Sign in" and the profile icon share one place');
        assert.ok(css.some(([selector, body]) => selector === '.account > [hidden]'
                && /display: block !important;/.test(body) && /visibility: hidden;/.test(body)),
            'the hidden one still takes its room');
    });
});

describe('the same entries at every width', () => {
    it('no rule hides an entry of the header', () => {
        const hiding = rules(CSS).filter(([selector, body]) =>
            /\.top\b|\.brand|\.nav-|\.account|\.profile\b|\.avatar/.test(selector)
            && selector !== '.account > [hidden]'
            && /display: none|visibility: hidden/.test(body));
        assert.deepEqual(hiding.map(([selector]) => selector), []);
    });

    it('one row on wide screens; narrower, the plain links take rows of their own, which wrap', () => {
        const css = rules(CSS);
        const has = (selector, pattern) => css.some(([s, body]) => s === selector && pattern.test(body));
        assert.ok(has('.top-row', /grid-template-areas: "brand links actions";/), 'one row');
        assert.ok(has('.top-row', /grid-template-areas: "brand actions" "links links";/), 'rows of their own');
        assert.ok(has('.top-links', /flex-wrap: wrap;/), 'a link that does not fit goes to the next row');
    });

    it('no link waits off screen: the menu neither scrolls sideways nor fades out at its end', () => {
        const scrolling = rules(CSS).filter(([selector, body]) =>
            selector === '.top-links' && /overflow|mask-image/.test(body));
        assert.deepEqual(scrolling, []);
    });
});
