// The home page's Questions answer the error people get when Smart App Control blocks the unsigned setup, in the
// words Windows uses, so a search for the message finds it; the answer goes into the page's FAQ data too.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { faqData } from '../seo.mjs';

const home = readFileSync(new URL('../src/index.html', import.meta.url), 'utf8');
const faq = home.slice(home.indexOf('id="faq"'));
const MESSAGE = 'An Application Control policy has blocked this file';

/** The question whose summary holds Windows' message, as [summary, answer html]. */
function question() {
    const found = [...faq.matchAll(/<details>\s*<summary>([\s\S]*?)<\/summary>([\s\S]*?)<\/details>/g)]
        .find(([, summary]) => summary.includes(MESSAGE));
    return found ? [found[1], found[2]] : null;
}

describe('the setup blocked by Smart App Control', () => {
    it('a question quotes the message Windows shows', () => {
        assert.ok(question(), `no question with "${MESSAGE}"`);
    });

    it('the answer names Smart App Control, how to turn it off, and what to do on a work computer', () => {
        const answer = (question()?.[1] ?? '').replace(/\s+/g, ' '); // as a browser shows it: line breaks are spaces
        assert.match(answer, /Smart App Control/);
        assert.match(answer, /Unable to execute file in the temporary directory/, 'the first words of the full message');
        assert.match(answer, /Windows Security → App &amp; browser control → Smart App Control settings/);
        assert.match(answer, /IT department/);
    });

    it('is in the FAQ data search engines read', () => {
        const names = faqData(faq).mainEntity.map(entry => entry.name);
        assert.ok(names.some(name => name.includes(MESSAGE)), names.join(' | '));
    });
});
