// The header of every page says PromptBackup is open source and takes a visitor to its code on GitHub in one click,
// also on a phone, where the header hides the other plain links.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = name => readFileSync(new URL(`../src/${name}`, import.meta.url), 'utf8');
const SOURCE = 'https://github.com/promptbackups/promptbackup';

function header(html) {
    const match = /<header class="top">([\s\S]*?)<\/header>/.exec(html);
    assert.ok(match, 'no <header class="top">');
    return match[1];
}

/** What a screen reader reads for a link: its text, without the decorative icon. */
const accessibleText = html => html.replace(/<svg[\s\S]*?<\/svg>/g, '').replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();

describe('the header links the open source code on GitHub', () => {
    for (const template of ['index.html', 'page.html']) {
        it(`${template}: one "Open source" link to the repository, read out as "Open source on GitHub"`, () => {
            const links = [...header(read(template)).matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a>/g)]
                .filter(([, attributes]) => attributes.includes(`href="${SOURCE}"`));
            assert.equal(links.length, 1, 'one link to the repository in the header');
            const [, attributes, inner] = links[0];
            assert.match(attributes, /class="nav-source"/);
            assert.equal(accessibleText(inner), 'Open source on GitHub');
            assert.match(inner, /<svg[^>]*aria-hidden="true"/, 'the GitHub mark is decoration: the words name the link');
        });
    }

    it('stays in the header on a phone, as the GitHub mark, while the other plain links are hidden', () => {
        const blocks = [...read('styles.css').matchAll(/@media \(max-width: (\d+)px\) \{([\s\S]*?)\n\}/g)]
            .map(([, width, rules]) => ({ width: Number(width), rules }));
        const phone = blocks.find(block => block.width === 620);
        assert.ok(phone, 'the rules for phones');
        const hiding = /\.top nav > a([^{]*)\{ display: none; \}/.exec(phone.rules);
        assert.ok(hiding, 'the phone rule that hides plain links');
        assert.match(hiding[1], /:not\(\.nav-source\)/);
        assert.ok(blocks.some(block => block.width >= 620
                && /\.nav-source \.nav-source-words \{[^}]*clip-path: inset\(50%\)/.test(block.rules)),
            'on a phone the words are hidden from sight only, so screen readers still read them');
    });
});
