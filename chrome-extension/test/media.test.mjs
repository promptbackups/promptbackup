// node --test chrome-extension/test
import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { MAX_MEDIA_BYTES, base64ToBytes } from '../lib/common.js';

const require = createRequire(import.meta.url);
const Media = require('../content/media.js');

const SHA = '0123456789abcdef'.repeat(4);

test('placeholders become stored copies; failed items keep their link or say they were not saved', () => {
    const c = Media.createCollector('n1');
    const img = c.add({ kind: 'image', src: 'https://cdn.test/chart.png', alt: 'A [chart]\nof sales' });
    const vid = c.add({ kind: 'video', src: 'blob:https://chatgpt.com/1234', alt: '' });
    const lost = c.add({ kind: 'image', src: 'https://cdn.test/gone.png', alt: '' });
    const blob = c.add({ kind: 'audio', src: 'blob:https://chatgpt.com/5678', alt: 'voice' });
    assert.match(img, /^[A-Za-z0-9]+$/, 'letters and digits only: Turndown and Markdown leave it alone');
    const md = `Intro ${img}\n\n${vid}\n\n[${lost}](https://source.test)\n\n${blob}`;
    const out = c.finish(md, [{ url: `/api/attachments/${SHA}/chart.png` }, { url: `/api/attachments/${SHA}/video.mp4` }, null, null]);
    assert.equal(out, `Intro ![A \\[chart\\] of sales](/api/attachments/${SHA}/chart.png)\n\n`
        + `![video](/api/attachments/${SHA}/video.mp4)\n\n[![image](https://cdn.test/gone.png)](https://source.test)\n\n`
        + '_(audio not saved: voice)_');
});

test('a collector stops at MAX_ITEMS and only replaces its own placeholders', () => {
    const c = Media.createCollector('n2');
    for (let i = 0; i < Media.MAX_ITEMS; i++) assert.ok(c.add({ kind: 'image', src: `https://x.test/${i}.png` }));
    assert.equal(c.add({ kind: 'image', src: 'https://x.test/extra.png' }), '');
    assert.equal(c.items.length, Media.MAX_ITEMS);
    const foreign = Media.createCollector('zz').add({ kind: 'image', src: 'https://y.test/a.png' });
    assert.equal(c.finish(`${foreign} PBMEDIAn2X999X`, []), `${foreign} PBMEDIAn2X999X`);
});

test('embedded players link to their page', () => {
    assert.equal(Media.embedPageUrl('https://www.youtube.com/embed/dQw4w9WgXcQ?si=x'), 'https://www.youtube.com/watch?v=dQw4w9WgXcQ');
    assert.equal(Media.embedPageUrl('https://www.youtube-nocookie.com/embed/abcdefg'), 'https://www.youtube.com/watch?v=abcdefg');
    assert.equal(Media.embedPageUrl('https://player.vimeo.com/video/123456?h=1'), 'https://vimeo.com/123456');
    assert.equal(Media.embedPageUrl('https://maps.example/embed?q=1'), 'https://maps.example/embed?q=1');
    assert.equal(Media.embedPageUrl('not a url'), null);
});

test('icons are told apart from content images', () => {
    assert.equal(Media.isIcon({ width: 16, height: 16 }), true, 'favicon');
    assert.equal(Media.isIcon({ width: 32, height: 24 }), true);
    assert.equal(Media.isIcon({ width: 400, height: 16 }), false, 'a wide banner is content');
    assert.equal(Media.isIcon({ naturalWidth: 24, naturalHeight: 24 }), true, 'not rendered: natural size decides');
    assert.equal(Media.isIcon({}), false, 'unknown size (not loaded yet): keep');
});

test('sources list only links that are not in the Markdown yet, deduplicated, labelled', () => {
    const md = 'See [docs](https://docs.test/a).';
    const section = Media.sourcesSection(md, [
        { url: 'https://docs.test/a', text: 'docs' },
        { url: 'https://www.news.test/story?id=1', text: '  ' },
        { url: 'https://www.news.test/story?id=1', text: 'dup' },
        { url: 'https://wiki.test/Kafka', text: 'Kafka [streams]\n wiki' },
        { url: 'javascript:alert(1)', text: 'bad' },
        { url: 'https://chip.test/', text: 'https://chip.test/' },
    ]);
    assert.equal(section, '\n\n**Sources**\n\n1. [news.test](https://www.news.test/story?id=1)\n'
        + '2. [Kafka \\[streams\\] wiki](https://wiki.test/Kafka)\n3. [chip.test](https://chip.test/)');
    assert.equal(Media.sourcesSection(md, [{ url: 'https://docs.test/a', text: 'docs' }]), '');
});

test('file name hints and the media summary', () => {
    assert.equal(Media.filenameHint('https://cdn.test/a/Chart%201.png?x=1', 'image'), 'Chart 1.png');
    assert.equal(Media.filenameHint('blob:https://chatgpt.com/123', 'video'), 'video');
    assert.equal(Media.filenameHint('https://cdn.test/', 'image'), 'image');
    assert.equal(Media.summary([{ kind: 'image' }, { kind: 'image' }, { kind: 'video' }]), '2 images, 1 video');
    assert.equal(Media.summary([{ kind: 'audio' }]), '1 audio file');
    assert.equal(Media.summary([]), '');
});

test('base64 chunks decode to the original bytes; the size limit matches the server default', () => {
    const bytes = Uint8Array.from([0, 1, 2, 250, 255, 137, 80, 78, 71]);
    assert.deepEqual(base64ToBytes(Buffer.from(bytes).toString('base64')), bytes);
    assert.deepEqual(base64ToBytes(''), new Uint8Array());
    assert.equal(MAX_MEDIA_BYTES, 104857600);
    assert.equal(Media.MAX_BYTES, MAX_MEDIA_BYTES);
});

test('the save message tells how to keep copies of other sites\' files only when that access is off', () => {
    assert.equal(Media.missedText(0, 3, false), '');
    assert.equal(Media.missedText(1, 1, true), ' — 1 of 1 media file could not be copied and stay links');
    const off = Media.missedText(2, 3, false);
    assert.match(off, /^ — 2 of 3 media files stay links\./);
    assert.match(off, /"Copy files from other sites"/);
});
