// Node check of the UI's pure rendering helpers (no browser needed):  node scripts/test-markdown.js
// Focus: server snippets ([[HL]] markers) and escaping must never turn stored text into markup.
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { resolve, dirname, relative } from 'node:path';
import { isDeepStrictEqual } from 'node:util';
import { fileURLToPath } from 'node:url';

import { readdirSync, readFileSync } from 'node:fs';
import vm from 'node:vm';

const here = dirname(fileURLToPath(import.meta.url));
const STATIC = resolve(here, '../src/main/resources/static');
// math.js and markdown.js first (they define globalThis.PromptBackupMath and PromptBackupMarkdown; markdown.js draws
// math with math.js), then the single app.js (DOM start-up is skipped in Node)
const mathJs = (await import(pathToFileURL(resolve(STATIC, 'math.js')).href)).default;
const markdownJs = (await import(pathToFileURL(resolve(STATIC, 'markdown.js')).href)).default;
const render = await import(pathToFileURL(resolve(STATIC, 'app.js')).href);
const { escapeHtml, snippetHtml, highlightPattern, plural } = render;

let passed = 0;
function test(name, fn) {
    fn();
    passed++;
    console.log(`ok - ${name}`);
}

test('escapeHtml escapes all five characters', () => {
    assert.equal(escapeHtml(`<a href="x">'&'</a>`), '&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;');
    assert.equal(escapeHtml(null), '');
});

test('snippet markers become <mark>, everything else is text', () => {
    assert.equal(snippetHtml('use [[HL]]kafka[[/HL]] <script>x</script>'),
        'use <mark>kafka</mark> &lt;script&gt;x&lt;/script&gt;');
});

test('markup inside a highlighted region is escaped', () => {
    assert.equal(snippetHtml('[[HL]]<img src=x onerror=alert(1)>[[/HL]]'),
        '<mark>&lt;img src=x onerror=alert(1)&gt;</mark>');
});

test('unbalanced markers stay literal', () => {
    assert.equal(snippetHtml('a [[HL]]b'), 'a [[HL]]b');
    assert.equal(snippetHtml('[[/HL]] c'), '[[/HL]] c');
});

test('multiple highlights and fragment delimiter survive', () => {
    assert.equal(snippetHtml('[[HL]]a[[/HL]] … [[HL]]b[[/HL]]'), '<mark>a</mark> … <mark>b</mark>');
});

test('snippetHtml of null is empty', () => {
    assert.equal(snippetHtml(undefined), '');
});

test('highlightPattern handles phrases, literals and exclusions', () => {
    const re = highlightPattern('kafka "dead letter" -spring ^@Transactional', 'fulltext');
    assert.ok(re.test('dead letter'));
    re.lastIndex = 0;
    assert.ok(re.test('@Transactional'));
    re.lastIndex = 0;
    assert.ok(!re.test('spring'));
});

test('invalid regex in regex mode gives no pattern instead of throwing', () => {
    assert.equal(highlightPattern('(unclosed', 'regex'), null);
});

test('regex mode never compiles the user regex in the browser (catastrophic backtracking would freeze the tab)', () => {
    assert.equal(highlightPattern('(.*foo){3}bar', 'regex'), null);
    assert.equal(highlightPattern('kafka', 'regex'), null);
});

test('edited text keeps CRLF when the original used CRLF consistently', () => {
    const { restoreLineEndings } = render;
    assert.equal(restoreLineEndings('a\r\nb\r\n', 'a\nb changed\n'), 'a\r\nb changed\r\n');
    assert.equal(restoreLineEndings('a\nb\n', 'a\nb changed\n'), 'a\nb changed\n', 'LF original stays LF');
    assert.equal(restoreLineEndings('mixed\r\nand\nlf', 'x\ny'), 'x\ny', 'mixed endings are left alone');
    assert.equal(restoreLineEndings('one line', 'one\nline'), 'one\nline', 'no line breaks in original → LF');
    assert.equal(restoreLineEndings(null, 'x\ny'), 'x\ny');
});

test('backup schedule in words', () => {
    const { describeSchedule, formatBytes } = render;
    assert.equal(describeSchedule('0 30 2 * * *'), 'every night at 02:30');
    assert.equal(describeSchedule('0 5 14 * * *'), 'every day at 14:05');
    assert.equal(describeSchedule('-'), 'off');
    assert.equal(describeSchedule('0 0 */6 * * *'), 'cron 0 0 */6 * * *');
    assert.equal(formatBytes(512), '512 B');
    assert.equal(formatBytes(2048), '2.0 KB');
    assert.equal(formatBytes(3 * 1024 * 1024), '3.0 MB');
    assert.equal(formatBytes(5.5 * 1024 * 1024 * 1024), '5.5 GB', 'backups are never pruned, so the total can pass 1 GB');
});

test('backup folder total: how many backups and how much space they take', () => {
    const { backupTotal } = render;
    assert.equal(backupTotal([{ size: 1024 * 1024 }, { size: 2 * 1024 * 1024 }]), '2 backups, 3.0 MB in total');
    assert.equal(backupTotal([{ size: 2048 }]), '1 backup, 2.0 KB');
});

test('links: only http, https, mailto, /, # and . targets are allowed', () => {
    const { isSafeHref } = markdownJs;
    for (const ok of ['http://x.test', 'https://x.test/a?b', 'mailto:a@b.test', '/api/prompts', '#top', './a.md', '../b',
        '  HTTPS://upper.test  ']) {
        assert.equal(isSafeHref(ok), true, ok);
    }
    for (const bad of ['javascript:alert(1)', ' JavaScript:alert(1)', 'data:text/html,<b>x</b>', 'vbscript:x', 'ftp://x',
        'file:///c:/x', 'foo.html', '', null, undefined]) {
        assert.equal(isSafeHref(bad), false, String(bad));
    }
});

test('plural', () => {
    assert.equal(plural(1, 'result'), '1 result');
    assert.equal(plural(1200, 'result'), '1,200 results');
});

// ---------------------------------------------------------------- markdown.js: the dependency-free renderer
const { renderMarkdown } = markdownJs;
const LINK_ATTRS = 'target="_blank" rel="noopener noreferrer"';

test('md: ATX headings 1-6, closing hashes dropped, 7 hashes is a paragraph', () => {
    assert.equal(renderMarkdown('# One\n###### Six ##'), '<h1>One</h1>\n<h6>Six</h6>');
    assert.equal(renderMarkdown('####### seven'), '<p>####### seven</p>');
});

test('md: bold, italic, strikethrough; no intraword underscore emphasis', () => {
    assert.equal(renderMarkdown('**b** *i* _u_ ~~s~~ __bb__ snake_case_name'),
        '<p><strong>b</strong> <em>i</em> <em>u</em> <del>s</del> <strong>bb</strong> snake_case_name</p>');
});

test('md: inline code is protected from later formatting and escaped', () => {
    assert.equal(renderMarkdown('use `**not bold** <b>` here'), '<p>use <code>**not bold** &lt;b&gt;</code> here</p>');
});

test('md: safe explicit links, bare URLs, relative links; titles kept', () => {
    const html = renderMarkdown('[ok](https://x.test/a?b=1&c=2 "T") see https://bare.test/p. and [rel](./doc.md)');
    assert.ok(html.includes(`<a href="https://x.test/a?b=1&amp;c=2" title="T" ${LINK_ATTRS}>ok</a>`), html);
    assert.ok(html.includes(`<a href="https://bare.test/p" ${LINK_ATTRS}>https://bare.test/p</a>.`), html);
    assert.ok(html.includes(`<a href="./doc.md" ${LINK_ATTRS}>rel</a>`), html);
});

test('md: link text keeps its code spans; an image inside link text shows its alt text', () => {
    assert.equal(renderMarkdown('[`code` label](https://a.test)'),
        `<p><a href="https://a.test" ${LINK_ATTRS}><code>code</code> label</a></p>`);
    assert.equal(renderMarkdown('[![logo](https://img.test/l.png)](https://a.test)'),
        `<p><a href="https://a.test" ${LINK_ATTRS}>logo</a></p>`);
});

const SHA = '0123456789abcdef'.repeat(4);

test('md: stored attachments show inline as image, video or audio; other images stay links', () => {
    const img = `/api/attachments/${SHA}/chart.png`;
    assert.equal(renderMarkdown(`![A "chart" <b>](${img} "T")`),
        `<p><a href="${img}" ${LINK_ATTRS}><img src="${img}" alt="A &quot;chart&quot; &lt;b&gt;" loading="lazy" title="T"></a></p>`);
    assert.equal(renderMarkdown(`![clip](/api/attachments/${SHA}/clip.mp4)`),
        `<p><video controls preload="metadata" src="/api/attachments/${SHA}/clip.mp4" aria-label="clip"></video></p>`);
    assert.equal(renderMarkdown(`![talk](/api/attachments/${SHA.toUpperCase()}/talk.mp3)`),
        `<p><audio controls preload="metadata" src="/api/attachments/${SHA.toUpperCase()}/talk.mp3" aria-label="talk"></audio></p>`);
    assert.equal(renderMarkdown(`[![thumb](${img})](https://source.test)`),
        `<p><a href="https://source.test" ${LINK_ATTRS}><img src="${img}" alt="thumb" loading="lazy"></a></p>`, 'no nested links');
    assert.equal(renderMarkdown('![cat](https://img.test/cat.png)'), `<p><a href="https://img.test/cat.png" ${LINK_ATTRS}>cat</a></p>`);
});

test('md: a ChatGPT import\'s pictures and voice clips show in their place with their text alternative', () => {
    // as ChatImportService writes them: a paragraph each, square brackets in a prompt turned round
    const picture = `/api/attachments/${SHA}/kite.webp`;
    const question = `![A red kite over (green) hills at dusk](${picture})\n\nWhat is this?\n[file not imported: report.pdf]`;
    assert.equal(renderMarkdown(question), `<p><a href="${picture}" ${LINK_ATTRS}><img src="${picture}" `
        + `alt="A red kite over (green) hills at dusk" loading="lazy"></a></p>\n<p>What is this?\n`
        + '[file not imported: report.pdf]</p>');
    // its words as ChatGptMedia.alt writes them: a backslash and a dollar sign full-width, so nothing reads as an
    // escape or a formula and drops them
    // ("price $5 or $x$", "\(x\)" and "\[x\]" as ChatGptMedia.alt writes them)
    for (const alt of ['a \uFF04E=mc^2\uFF04 poster', '\uFF04x^2\uFF04 and \uFF045', 'C:\uFF3CUsers\uFF3C(me\uFF3C)',
        'price \uFF045 or \uFF04x\uFF04', 'inline \uFF3C(x\uFF3C) and display \uFF3C(x\uFF3C)',
        '\uFF04\uFF04 a \uFF04\uFF04', 'x *y* _z_ ~~w~~ \'code\'']) {
        const html = renderMarkdown(`![${alt}](${picture})`);
        assert.ok(html.includes(`alt="${alt.replaceAll("'", '&#39;')}"`), html);
    }
    assert.equal(renderMarkdown(`Draw one\n\n![Your voice message](/api/attachments/${SHA}/voice.wav)`),
        `<p>Draw one</p>\n<p><audio controls preload="metadata" src="/api/attachments/${SHA}/voice.wav" `
        + 'aria-label="Your voice message"></audio></p>');
});

test('md: only exact same-origin attachment URLs become media', () => {
    for (const url of [`https://evil.test/api/attachments/${SHA}/x.png`, `//evil.test/api/attachments/${SHA}/x.png`,
        `/api/attachments/${SHA.slice(1)}/x.png`, `/api/attachments/${SHA}/../../x.png`, `/api/attachments/${SHA}?x=1`,
        `/api/attachments/${SHA}"onerror="alert(1)`, `javascript:/api/attachments/${SHA}`]) {
        const html = renderMarkdown(`![x](${url})`);
        assert.ok(!/<(img|video|audio)\b/.test(html), `${url} -> ${html}`);
    }
    assert.ok(!/<img/.test(renderMarkdown(`\`![x](/api/attachments/${SHA})\``)), 'not inside code');
});

test('md: javascript:, data: and other active schemes never become links', () => {
    for (const bad of ['[x](javascript:alert(1))', '[x]( JavaScript:alert(1))', '[x](data:text/html,<b>x</b>)', '[x](vbscript:x)',
        '<javascript:alert(1)>', '[x](java\tscript:alert(1))']) {
        const html = renderMarkdown(bad);
        assert.ok(!/href="\s*(java|data|vbscript)/i.test(html) && !html.includes('<a'), `${bad} -> ${html}`);
    }
});

test('md: nested lists, ordered start, task checkboxes, continuation lines', () => {
    const html = renderMarkdown('3. three\n4. four\n   - nested\n   - [x] done\n   - [ ] todo\n\n- a\n  continued\n- b');
    assert.ok(html.includes('<ol start="3">'), html);
    assert.ok(html.includes('<li>three</li>'), html);
    assert.ok(html.includes('<li>four\n<ul>\n<li>nested</li>'), html);
    assert.ok(html.includes('<li><input type="checkbox" disabled checked> done</li>'), html);
    assert.ok(html.includes('<li><input type="checkbox" disabled> todo</li>'), html);
    assert.ok(html.includes('<li>a\ncontinued</li>'), html);
    assert.equal(renderMarkdown('1. one\n2. two'), '<ol>\n<li>one</li>\n<li>two</li>\n</ol>');
});

test('md: tables with escaped pipes and left/center/right alignment', () => {
    const html = renderMarkdown('| L | C | R |\n|:--|:-:|--:|\n| a \\| b | **c** | 3 |');
    assert.ok(html.startsWith('<table>\n<thead>\n<tr><th style="text-align:left">L</th>'), html);
    assert.ok(html.includes('<th style="text-align:center">C</th><th style="text-align:right">R</th>'), html);
    assert.ok(html.includes('<td style="text-align:left">a | b</td><td style="text-align:center"><strong>c</strong></td>'), html);
});

test('md: fenced code (backticks or tildes) is escaped; language label sanitised; unterminated fences are safe', () => {
    assert.equal(renderMarkdown('```js\n<script>alert(1)</script>\n  indented\n```'),
        '<pre><code class="language-js">&lt;script&gt;alert(1)&lt;/script&gt;\n  indented\n</code></pre>');
    assert.equal(renderMarkdown('~~~~\nx\n~~~\ny'), '<pre><code>x\n~~~\ny\n</code></pre>');
    const hostile = renderMarkdown('```"><img src=x onerror=alert(1)>\ncode\n```');
    assert.ok(!hostile.includes('<img') && hostile.includes('<pre><code'), hostile);
});

test('md: blockquotes, horizontal rules, paragraphs and hard line breaks', () => {
    assert.equal(renderMarkdown('> quoted **x**\n> more'), '<blockquote>\n<p>quoted <strong>x</strong>\nmore</p>\n</blockquote>');
    assert.equal(renderMarkdown('a\n\n---\n\nb'), '<p>a</p>\n<hr>\n<p>b</p>');
    assert.equal(renderMarkdown('one  \ntwo\\\nthree'), '<p>one<br>\ntwo<br>\nthree</p>');
});

test('md: raw HTML, scripts and event handlers are shown as text', () => {
    const html = renderMarkdown('<script>alert(1)</script> <img src=x onerror=alert(1)> **<b>x</b>**');
    assert.ok(!/<script|<img|<b>/i.test(html), html);
    assert.ok(html.includes('&lt;script&gt;alert(1)&lt;/script&gt;') && html.includes('<strong>&lt;b&gt;x&lt;/b&gt;</strong>'), html);
});

test('md: output only ever uses the fixed tag set', () => {
    const allowed = new Set(['h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'p', 'br', 'hr', 'strong', 'em', 'del', 'code', 'pre', 'ul', 'ol',
        'li', 'input', 'blockquote', 'table', 'thead', 'tbody', 'tr', 'th', 'td', 'a']);
    const doc = '# t\n\n<div><iframe src=x></iframe></div>\n\n![img](https://x.test/a.png)\n\n| a |\n|---|\n| <svg onload=x> |\n\n'
        + '> - [x] **`c`** ~~d~~ https://e.test\n\n```\n</code></pre><script>\n```\n\n 0  [[HL]]';
    const tags = [...renderMarkdown(doc).matchAll(/<\/?([a-zA-Z][a-zA-Z0-9]*)/g)].map(m => m[1].toLowerCase());
    assert.ok(tags.every(t => allowed.has(t)), tags.filter(t => !allowed.has(t)).join(','));
    const media = `![i](/api/attachments/${SHA}/i.png) ![v](/api/attachments/${SHA}/v.webm) ![a](/api/attachments/${SHA}/a.ogg)`;
    const mediaTags = new Set([...renderMarkdown(media).matchAll(/<\/?([a-zA-Z][a-zA-Z0-9]*)/g)].map(m => m[1].toLowerCase()));
    assert.deepEqual([...mediaTags].filter(t => !allowed.has(t)).sort(), ['audio', 'img', 'video'], 'plus media for attachments');
});

test('md: empty and nullish input', () => {
    assert.equal(renderMarkdown(''), '');
    assert.equal(renderMarkdown(null), '');
    assert.equal(renderMarkdown(undefined), '');
});

// ---------------------------------------------------------------- PDF export (print document builder)
const { buildPrintDocument } = render;
const fakeMarkdown = md => `<div class="md-rendered">${escapeHtml(md)}</div>`;
const prompt = (over = {}) => ({
    kind: 'prompt', id: 12, workspace: 'prompt-store', model: 'gpt-5.1', source: 'copilot-mcp', tags: ['kafka'],
    createdAt: '2026-11-21T09:15:00Z', prompt: 'How do I <retry>?\r\n\tsecond line', response: '## Use a **DLT**', ...over,
});

test('export: one exchange — escaped header, verbatim prompt, rendered response', () => {
    const html = buildPrintDocument([prompt()], { renderMarkdown: fakeMarkdown });
    assert.ok(html.startsWith('<!doctype html>'));
    assert.ok(html.includes('<title>PromptBackup – prompt-store – Prompt #12</title>'));
    assert.ok(html.includes('How do I &lt;retry&gt;?\r\n\tsecond line'), 'prompt kept verbatim and escaped');
    assert.ok(html.includes('<div class="md-rendered">## Use a **DLT**</div>'), 'response through the markdown renderer');
    assert.ok(html.includes('gpt-5.1') && html.includes('kafka'));
    assert.ok(html.includes('GitHub Copilot') && !html.includes('copilot-mcp'), 'the AI tool by its name');
});

test('export: hostile metadata is escaped and the document has no scripts', () => {
    const html = buildPrintDocument([prompt({ workspace: '<img src=x onerror=alert(1)>', tags: ['<b>t</b>'],
        model: '"><script>alert(1)</script>' })], { renderMarkdown: fakeMarkdown });
    assert.ok(!/<script/i.test(html), 'no script tag');
    assert.ok(!html.includes('<img src=x'), 'workspace escaped');
    assert.ok(html.includes('&lt;b&gt;t&lt;/b&gt;'), 'tags escaped');
});

test('export: several items — one per page, plural title', () => {
    const html = buildPrintDocument([prompt(), prompt({ id: 13 }), prompt({ id: 14 })],
        { renderMarkdown: fakeMarkdown, now: new Date('2026-11-22T10:00:00Z') });
    assert.ok(html.includes('<title>PromptBackup export – 3 items – 2026-11-22</title>'));
    assert.equal((html.match(/<article class="item/g) || []).length, 3);
    assert.equal((html.match(/class="item page-break"/g) || []).length, 2, 'every item after the first starts a page');
});

test('export: notes show title, notebook, content and the kept source prompt', () => {
    const html = buildPrintDocument([{ kind: 'note', id: 5, workspace: 'PandIProject', notebook: 'General',
        title: 'Code location', content: 'see `/src`', sourcePrompt: 'where is the code?', tags: [],
        updatedAt: '2026-11-21T09:15:00Z' }], { renderMarkdown: fakeMarkdown });
    assert.ok(html.includes('<title>PromptBackup – PandIProject – Code location</title>'));
    assert.ok(html.includes('PandIProject › General'));
    assert.ok(html.includes('<div class="md-rendered">see `/src`</div>'));
    assert.ok(html.includes('where is the code?'));
});

test('export: stored images print (no lazy loading); video and audio become links', () => {
    const html = buildPrintDocument([{ kind: 'note', id: 1, workspace: 'w', notebook: 'General', title: 'Media',
        content: `![chart](/api/attachments/${SHA}/c.png)\n\n![clip](/api/attachments/${SHA}/clip.webm)\n\n`
            + `![](/api/attachments/${SHA}/talk.mp3)`, updatedAt: '2026-11-21T09:15:00Z' }],
    { renderMarkdown });
    assert.ok(html.includes(`<img src="/api/attachments/${SHA}/c.png" alt="chart">`), html);
    assert.ok(html.includes(`<a href="/api/attachments/${SHA}/clip.webm">Video: clip</a>`), html);
    assert.ok(html.includes(`<a href="/api/attachments/${SHA}/talk.mp3">Audio: talk.mp3</a>`), html);
    assert.ok(!/<video|<audio|loading=/.test(html), html);
});

test('import summary names attachments only when some were added', () => {
    const { importSummary } = render;
    assert.equal(importSummary({ promptsImported: 2, notesImported: 1, promptsSkipped: 0, notesSkipped: 0 }),
        '2 prompts and 1 note added');
    assert.equal(importSummary({ promptsImported: 0, notesImported: 3, attachmentsImported: 2, promptsSkipped: 1,
        notesSkipped: 0, attachmentsSkipped: 1 }), '0 prompts, 3 notes and 2 attachments added, 2 already present');
});

test('export: empty list is rejected', () => {
    assert.throws(() => buildPrintDocument([], { renderMarkdown: fakeMarkdown }));
});

// ---------------------------------------------------------------- page structure (spec: our own files, no libraries)
test('index.html loads only styles.css, theme.js (the theme, before the page is drawn), math.js, markdown.js and app.js', () => {
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const scripts = [...html.matchAll(/<script\b[^>]*\bsrc="([^"]+)"/g)].map(m => m[1]);
    const styles = [...html.matchAll(/<link\b[^>]*>/g)].map(m => m[0]).filter(tag => /rel="stylesheet"/.test(tag))
        .map(tag => /href="([^"]+)"/.exec(tag)[1]);
    // math.js before markdown.js: both deferred, so they run in this order and markdown.js finds the math
    assert.deepEqual(scripts, ['/theme.js', '/math.js', '/markdown.js', '/app.js']);
    assert.match(html, /<script src="\/math\.js" defer><\/script>\s*<script src="\/markdown\.js" defer><\/script>/);
    assert.deepEqual(styles, ['/styles.css']);
    assert.ok(!/<style\b|webjars/i.test(html), 'no inline styles or library files');
});

test('the UI renders Markdown with markdown.js (no marked / DOMPurify)', () => {
    const md = '# T\n\n**b** [x](javascript:alert(1)) <script>x</script>';
    assert.equal(render.markdown(md), renderMarkdown(md));
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.ok(!/\bmarked\.|DOMPurify|webjars\/(marked|dompurify)/.test(app), 'app.js uses no library');
    // it imports only our own connect-tools.js, which imports nothing and reaches nowhere
    assert.deepEqual([...app.matchAll(/^import\b[^;]*?from\s+'([^']+)'/gm)].map(m => m[1]), ['./connect-tools.js']);
    const own = readFileSync(resolve(STATIC, 'connect-tools.js'), 'utf8');
    assert.ok(!/^\s*import\b|\bimport\(|\bfetch\(|XMLHttpRequest|sendBeacon/m.test(own), 'connect-tools.js stands alone');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.ok(!/@import|webjars\/[^'")]*\.css/i.test(css), 'styles.css pulls in no other stylesheet');
});

test('sidebar: "All workspaces" shows every answer, so the starred filter goes off', () => {
    assert.deepEqual(render.sidebarTarget({ starred: true }, { view: 'prompts', ws: '' }),
        { view: 'prompts', workspaceId: null, notebookId: null, starred: false });
});

test('sidebar: "Starred" shows the starred answers of every workspace', () => {
    assert.deepEqual(render.sidebarTarget({ starred: false }, { view: 'prompts', ws: '', starred: '1' }),
        { view: 'prompts', workspaceId: null, notebookId: null, starred: true });
});

test('sidebar: a workspace or notebook keeps the starred filter as it was', () => {
    assert.equal(render.sidebarTarget({ starred: true }, { view: 'prompts', ws: '7' }).starred, true);
    assert.equal(render.sidebarTarget({ starred: false }, { view: 'prompts', ws: '7' }).starred, false);
    assert.deepEqual(render.sidebarTarget({ starred: true }, { view: 'notes', ws: '7', notebook: '3' }),
        { view: 'notes', workspaceId: 7, notebookId: 3, starred: true });
});

test('related answers: the question shows as text, never as markup', () => {
    const html = render.relatedItemHtml({ id: 7, workspace: 'a<b', promptPreview: '<img src=x onerror=alert(1)>',
        createdAt: '2026-12-03T03:00:00Z', model: 'gpt"x', starredAt: null });
    assert.ok(!/<img/.test(html), 'no markup from the stored text');
    assert.ok(html.includes('&lt;img src=x onerror=alert(1)&gt;'));
    assert.ok(html.includes('a&lt;b') && html.includes('gpt&quot;x'));
    assert.ok(html.includes('data-related="7"'));
    assert.ok(!html.includes('star-icon'), 'not starred, so no star');
});

test('related answers: a picture in the question shows as its words, not its address', () => {
    const sha = 'c'.repeat(64);
    const html = render.relatedItemHtml({ id: 9, workspace: 'w', createdAt: '2026-12-03T03:00:00Z', starredAt: null,
        promptPreview: `Fix this ![Picture you added](/api/attachments/${sha}/screen.png) <b>` });
    assert.ok(!html.includes('/api/attachments/'), html);
    assert.ok(html.includes('<span class="prompt-media">') && html.includes('Picture you added</span> &lt;b&gt;'), html);
    // the button is named by its text: the icon says nothing to a screen reader
    assert.ok(/<svg[^>]*aria-hidden="true"/.test(html.slice(html.indexOf('prompt-media'))), html);
});

test('related answers: a starred one shows its star', () => {
    const html = render.relatedItemHtml({ id: 8, workspace: 'w', promptPreview: 'q', createdAt: '2026-12-03T03:00:00Z',
        starredAt: '2026-12-03T04:00:00Z' });
    assert.ok(html.includes('star-icon'));
});

test('thread: where this answer sits in its conversation, and its neighbours', () => {
    const thread = { kind: 'conversation', position: 2, total: 3, items: [{ id: 5 }, { id: 9 }, { id: 12 }] };
    assert.deepEqual(render.threadNav(thread, 9), { label: 'Conversation · 2 of 3', prev: 5, next: 12 });
});

test('thread: a session says so, and the first and last answers have one neighbour', () => {
    const thread = { kind: 'session', position: 1, total: 2, items: [{ id: 3 }, { id: 4 }] };
    assert.deepEqual(render.threadNav(thread, 3), { label: 'Same session · 1 of 2', prev: null, next: 4 });
    assert.deepEqual(render.threadNav({ ...thread, position: 2 }, 4), { label: 'Same session · 2 of 2', prev: 3, next: null });
});

test('thread: an answer on its own gets no thread bar', () => {
    assert.equal(render.threadNav({ kind: 'single', position: 1, total: 1, items: [{ id: 3 }] }, 3), null);
});

// ---------------------------------------------------------------- saved searches
const SEARCH = { view: 'prompts', workspaceId: null, notebookId: null, q: '', mode: 'fulltext', scope: 'all',
    sort: 'auto', model: '', source: '', tags: [], from: '', to: '', starred: false, contains: [], page: 0 };

test('saved search: the key ignores the page and the order tags were picked in', () => {
    const search = { ...SEARCH, workspaceId: 3, q: 'kafka', tags: ['retry', 'kafka'], starred: true, page: 4 };
    assert.equal(render.searchKey(search), render.searchKey({ ...search, page: 0, tags: ['kafka', 'retry'] }));
    assert.notEqual(render.searchKey(search), render.searchKey({ ...search, q: 'kafka ' }));
    assert.notEqual(render.searchKey(search), render.searchKey({ ...search, starred: false }));
    assert.notEqual(render.searchKey(search), render.searchKey({ ...search, workspaceId: null }));
    assert.notEqual(render.searchKey(search), render.searchKey({ ...search, mode: 'fuzzy' }));
    const inside = { ...search, contains: ['image', 'code'] };
    assert.equal(render.searchKey(inside), render.searchKey({ ...search, contains: ['code', 'image'] }));
    assert.notEqual(render.searchKey(inside), render.searchKey(search));
    assert.equal(render.searchKey(search), render.searchKey({ ...search, contains: undefined }));
    // the AI tool is part of the search; one saved before the filter existed is for every tool
    assert.notEqual(render.searchKey(search), render.searchKey({ ...search, source: 'copilot-mcp' }));
    assert.equal(render.searchKey(search), render.searchKey({ ...search, source: undefined }));
});

test('saved search: a notes search ignores what only answers have, an answers search the notebook', () => {
    const notes = { ...SEARCH, view: 'notes', workspaceId: 3, notebookId: 8, q: 'dlt', scope: 'response', model: 'gpt',
        source: 'copilot-mcp', starred: true, contains: ['code'] };
    assert.equal(render.searchKey(notes), render.searchKey({ ...notes, scope: 'all', model: '', source: '',
        starred: false, contains: [] }));
    assert.notEqual(render.searchKey(notes), render.searchKey({ ...notes, notebookId: 9 }));
    assert.notEqual(render.searchKey(notes), render.searchKey({ ...notes, view: 'prompts' }));
    const answers = { ...notes, view: 'prompts' };
    assert.equal(render.searchKey(answers), render.searchKey({ ...answers, notebookId: null }));
});

test('saved search: what is saved, applied again, is the same search on page one', () => {
    const search = { ...SEARCH, workspaceId: 3, notebookId: 5, q: 'kafka retry ', mode: 'fuzzy', scope: 'response',
        sort: 'newest', model: 'gpt-5.1', source: 'copilot-mcp', tags: ['kafka'], from: '2026-11-01', starred: true,
        contains: ['image'], page: 2 };
    const request = render.searchRequest(search, 'Kafka');
    assert.deepEqual(request, { name: 'Kafka', view: 'prompts', workspaceId: 3, notebookId: null, q: 'kafka retry ',
        mode: 'fuzzy', scope: 'response', sort: 'newest', model: 'gpt-5.1', source: 'copilot-mcp', tags: ['kafka'],
        from: '2026-11-01', to: null, starred: true, contains: ['image'] });
    const saved = { id: 1, ...request, workspace: 'alpha', notebook: null, createdAt: '2026-12-03T07:00:00Z' };
    const applied = render.savedSearchState(saved);
    assert.equal(applied.page, 0);
    assert.equal(render.searchKey(applied), render.searchKey(search));
    assert.deepEqual(render.savedSearchState({ ...saved, view: 'notes', notebookId: 8, model: null, to: null }),
        { view: 'notes', workspaceId: 3, notebookId: 8, q: 'kafka retry ', mode: 'fuzzy', scope: 'response',
            sort: 'newest', model: '', source: '', tags: ['kafka'], from: '2026-11-01', to: '', starred: false,
            contains: [], page: 0 });
    // a saved search from before "Contains" existed, or a notes search, contains nothing in particular
    assert.deepEqual(render.savedSearchState({ ...saved, contains: undefined }).contains, []);
    assert.deepEqual(render.searchRequest({ ...search, view: 'notes' }, 'n').contains, []);
    // one from before the AI tool filter, or a notes search, is for every tool
    assert.equal(render.savedSearchState({ ...saved, source: undefined }).source, '');
    assert.equal(render.savedSearchState({ ...saved, source: null }).source, '');
    assert.equal(render.searchRequest({ ...search, view: 'notes' }, 'n').source, null);
    assert.equal(render.searchRequest({ ...search, source: '' }, 'n').source, null);
});

test('saved search: the suggested name is the search text, else what the filters pick', () => {
    assert.equal(render.defaultSearchName({ ...SEARCH, q: '  kafka retry ' }), 'kafka retry');
    assert.equal(render.defaultSearchName({ ...SEARCH, q: 'kafka', workspaceId: 3 }, 'prompt-store'),
        'kafka in prompt-store');
    assert.equal(render.defaultSearchName({ ...SEARCH, starred: true, workspaceId: 3 }, 'prompt-store'),
        'Starred in prompt-store');
    assert.equal(render.defaultSearchName({ ...SEARCH, q: 'retry', starred: true, workspaceId: 3 }, 'prompt-store'),
        'retry in prompt-store (starred)');
    assert.equal(render.defaultSearchName({ ...SEARCH, model: 'gpt-5.1', tags: ['kafka', 'retry'] }),
        'gpt-5.1, tagged kafka + retry');
    assert.equal(render.defaultSearchName({ ...SEARCH, from: '2026-11-01', to: '2026-11-30' }), '2026-11-01 to 2026-11-30');
    assert.equal(render.defaultSearchName({ ...SEARCH, to: '2026-11-30' }), 'until 2026-11-30');
    assert.equal(render.defaultSearchName({ ...SEARCH, contains: ['code', 'image'] }), 'With code + images');
    assert.equal(render.defaultSearchName({ ...SEARCH, starred: true, contains: ['video'], workspaceId: 3 }, 'alpha'),
        'Starred, with video in alpha');
    // the AI tool by its name
    assert.equal(render.defaultSearchName({ ...SEARCH, source: 'copilot-mcp' }), 'From GitHub Copilot');
    assert.equal(render.defaultSearchName({ ...SEARCH, starred: true, source: 'claude-code-mcp', model: 'gpt-5.1' }),
        'Starred, from Claude Code, gpt-5.1');
    assert.equal(render.defaultSearchName({ ...SEARCH, view: 'notes', source: 'copilot-mcp' }), 'Notes in notes');
    assert.equal(render.defaultSearchName({ ...SEARCH, view: 'notes', q: 'dlt', workspaceId: 3, notebookId: 8 }, 'alpha',
        'Kafka'), 'dlt in alpha › Kafka');
    assert.equal(render.defaultSearchName({ ...SEARCH, view: 'notes', q: 'dlt', workspaceId: 3 }, 'alpha'),
        'dlt in alpha notes');
    assert.equal(render.defaultSearchName({ ...SEARCH, view: 'notes', q: 'dlt' }), 'dlt in notes');
    const long = render.defaultSearchName({ ...SEARCH, q: 'x'.repeat(120) });
    assert.equal(long.length, 80);
    assert.ok(long.endsWith('…'));
});

test('saved search: the description says in plain words what it finds', () => {
    assert.equal(render.describeSearch({ ...SEARCH, q: 'kafka retry', workspace: 'prompt-store' }),
        'Answers matching “kafka retry” in prompt-store');
    assert.equal(render.describeSearch({ ...SEARCH, mode: 'fuzzy', scope: 'response', sort: 'newest', model: 'gpt-5.1',
        source: 'copilot-mcp', tags: ['kafka', 'retry'], from: '2026-11-01', to: '2026-11-30', starred: true,
        contains: ['code', 'highlight'] }),
        'Answers in every workspace: starred only, containing code + highlights, from GitHub Copilot, model gpt-5.1, '
        + 'tags kafka + retry, 2026-11-01 to 2026-11-30, fuzzy, response only, newest first');
    assert.equal(render.describeSearch({ ...SEARCH, view: 'notes', q: 'dlt', workspace: 'alpha', notebook: 'Kafka',
        mode: 'regex', scope: 'response', model: 'x', source: 'copilot-mcp', starred: true }),
        'Notes matching “dlt” in alpha › Kafka: regular expression');
    assert.equal(render.describeSearch({ ...SEARCH, view: 'notes', from: '2026-11-01' }),
        'Notes in every workspace: from 2026-11-01');
});

// ---------------------------------------------------------------- AI tools
test('AI tool: each tool goes by the name people know it by', () => {
    const { toolName } = render;
    assert.equal(toolName('claude-code-mcp'), 'Claude Code');
    assert.equal(toolName('copilot-mcp'), 'GitHub Copilot');
    assert.equal(toolName('chatgpt-export'), 'ChatGPT (imported)');
    assert.equal(toolName('claude-export'), 'Claude (imported)');
    assert.equal(toolName('gemini-web'), 'Gemini (web)'); // notes from the browser extension
    assert.equal(toolName('perplexity-selection'), 'Perplexity (selection)');
    assert.equal(toolName('manual-ui'), 'Added by hand');
    assert.equal(toolName('manual'), 'Unnamed tool');
    assert.equal(toolName('mcp'), 'Unnamed AI tool (MCP)');
    // any other tool: its id tidied up, with the words written the way their makers write them
    assert.equal(toolName('claude-desktop'), 'Claude Desktop');
    assert.equal(toolName('cursor-mcp'), 'Cursor');
    assert.equal(toolName('gemini_cli'), 'Gemini CLI');
    assert.equal(toolName('openai-codex'), 'OpenAI Codex');
    assert.equal(toolName('vscode-copilot-chat'), 'VS Code Copilot Chat');
    assert.equal(toolName('JetBrains-AI'), 'JetBrains AI');
    assert.equal(toolName('  Windsurf  '), 'Windsurf');
    // an id in capitals is the same tool
    assert.equal(toolName('Copilot-MCP'), 'GitHub Copilot');
    assert.equal(toolName('CHATGPT-WEB'), 'ChatGPT (web)');
    assert.equal(toolName('web'), 'Web'); // nothing but an ending is a name
    assert.equal(toolName('-mcp'), 'MCP');
    assert.equal(toolName(''), '');
    assert.equal(toolName(null), '');
});

test('AI tool: the filter lists every tool with its chats, and the picked one even without any here', () => {
    const { toolChoices } = render;
    const sources = [{ source: 'claude-code-mcp', count: 2100 }, { source: 'copilot-mcp', count: 712 },
        { source: 'claude-code', count: 3 }];
    // two ids with one name: the one with more chats keeps the name, the other says its id
    assert.deepEqual(toolChoices(sources, ''), [
        { value: 'claude-code-mcp', label: 'Claude Code · 2,100' },
        { value: 'copilot-mcp', label: 'GitHub Copilot · 712' },
        { value: 'claude-code', label: 'Claude Code (claude-code) · 3' },
    ]);
    // picked in another workspace, or before its chats were deleted: still there, so the pick shows
    assert.deepEqual(toolChoices(sources.slice(1, 2), 'chatgpt-export'), [
        { value: 'copilot-mcp', label: 'GitHub Copilot · 712' },
        { value: 'chatgpt-export', label: 'ChatGPT (imported)' },
    ]);
    assert.deepEqual(toolChoices(sources.slice(1, 2), 'copilot-mcp'), [
        { value: 'copilot-mcp', label: 'GitHub Copilot · 712' },
    ]);
    assert.deepEqual(toolChoices(undefined, ''), []);
});

test('plural takes the plural form when it is not just an s', () => {
    assert.equal(plural(1, 'saved search', 'saved searches'), '1 saved search');
    assert.equal(plural(2, 'saved search', 'saved searches'), '2 saved searches');
    assert.equal(plural(1200, 'note'), '1,200 notes');
});

test('import summary names saved searches only when some were added', () => {
    assert.equal(render.importSummary({ promptsImported: 0, notesImported: 0, savedSearchesImported: 2, promptsSkipped: 3,
        notesSkipped: 0, savedSearchesSkipped: 1 }), '0 prompts, 0 notes and 2 saved searches added, 4 already present');
    assert.equal(render.importSummary({ promptsImported: 1, notesImported: 0, savedSearchesImported: 0, promptsSkipped: 0,
        notesSkipped: 0, savedSearchesSkipped: 0 }), '1 prompt and 0 notes added');
    assert.equal(render.importSummary({ promptsImported: 0, notesImported: 0, savedSearchesImported: 0, promptsSkipped: 0,
        notesSkipped: 0, savedSearchesSkipped: 0, templatesImported: 3, templatesSkipped: 2 }),
        '0 prompts, 0 notes and 3 library prompts added, 2 already present');
    // prompts of the library left out apart from those already there: the library full, or not a prompt
    assert.equal(render.importSummary({ promptsImported: 4, notesImported: 0, promptsSkipped: 0, notesSkipped: 0,
        templatesImported: 1, templatesSkipped: 2, templatesLibraryFull: 3, templatesInvalid: 1 }),
        '4 prompts, 0 notes and 1 library prompt added, 2 already present; 3 library prompts not added: the prompt '
        + 'library is full (200 prompts); 1 library prompt not added: no name or text, too long, or with a character '
        + 'that can\'t be stored');
    assert.equal(render.importSummary({ promptsImported: 0, notesImported: 0, promptsSkipped: 0, notesSkipped: 0,
        templatesLibraryFull: 1 }), '0 prompts and 0 notes added; 1 library prompt not added: the prompt library is '
        + 'full (200 prompts)');
});

test('sidebar: "Code" shows the code of every workspace', () => {
    assert.deepEqual(render.sidebarTarget({ view: 'prompts', starred: true }, { view: 'code', ws: '' }),
        { view: 'code', workspaceId: null, notebookId: null, starred: false });
});

test('sidebar: a workspace picked in the code view shows its code; elsewhere its answers', () => {
    assert.deepEqual(render.sidebarTarget({ view: 'code', starred: false }, { view: 'prompts', ws: '7' }),
        { view: 'code', workspaceId: 7, notebookId: null, starred: false });
    assert.equal(render.sidebarTarget({ view: 'prompts', starred: false }, { view: 'prompts', ws: '7' }).view, 'prompts');
    // "All workspaces" and "Starred" leave the code view for answers
    assert.equal(render.sidebarTarget({ view: 'code', starred: false }, { view: 'prompts', ws: '' }).view, 'prompts');
    assert.deepEqual(render.sidebarTarget({ view: 'code', starred: false }, { view: 'prompts', ws: '', starred: '1' }),
        { view: 'prompts', workspaceId: null, notebookId: null, starred: true });
});

test('code languages have their usual names', () => {
    const { languageName } = render;
    assert.equal(languageName('javascript'), 'JavaScript');
    assert.equal(languageName('csharp'), 'C#');
    assert.equal(languageName('text'), 'Plain text');
    assert.equal(languageName(''), 'Plain text');
    assert.equal(languageName('mermaid'), 'Mermaid'); // any other label, capitalised
});

test('the code result line says how many blocks, of which language, for which search', () => {
    const { codeStats } = render;
    assert.equal(codeStats({ total: 1, tookMs: 4 }), '1 code block · 4 ms');
    assert.equal(codeStats({ total: 3, language: 'python', q: ' docker ', tookMs: 12 }),
        '3 Python blocks matching “docker” · 12 ms');
    assert.equal(codeStats({ total: 1, language: 'sql', tookMs: 2, pending: 1200 }),
        '1 SQL block · 2 ms · still reading 1,200 older answers');
    assert.equal(codeStats({ total: 0, language: 'shell', workspace: 'shop', q: 'kubectl', tookMs: 1 }),
        '0 Shell blocks in shop matching “kubectl” · 1 ms');
});

test('code search marks each word or phrase as typed, never as a pattern', () => {
    const { codePattern } = render;
    assert.equal(codePattern('  '), null);
    const marks = text => text.match(codePattern('a.b "run -d" (x)')) ?? [];
    assert.deepEqual(marks('docker RUN -D a.b axb (x)'), ['RUN -D', 'a.b', '(x)']);
});

test('template fields: first-use order, one field per name, braces in code are not fields', () => {
    const { templateFields } = render;
    assert.deepEqual(templateFields('Review {{file}} for {{ Risk Level }} issues, then fix {{file}}.'),
        [{ id: 'file', label: 'file' }, { id: 'risk_level', label: 'Risk Level' }]);
    assert.deepEqual(templateFields('{{Target language}}, {{target-language}} and {{TARGET_LANGUAGE}}'),
        [{ id: 'target_language', label: 'Target language' }]);
    assert.deepEqual(templateFields('Traduis {{язык}} et {{日本語}} ({{1st item}}) {{भाषा चुनें}}').map(f => f.id),
        ['язык', '日本語', '1st_item', 'भाषा_चुनें']);
    const code = 'run: echo ${{ secrets.TOKEN }} ${{ matrix }}\n<p>{{{raw}}}</p> {{user.name}} {{ }} {{-}} '
        + `{{\nname\n}} {{${'x'.repeat(41)}}} {{a|upper}}`;
    assert.deepEqual(templateFields(code), []);
    assert.deepEqual(templateFields(null), []);
    assert.equal(templateFields(`{{${'x'.repeat(40)}}}`).length, 1);
});

test('filling a template replaces every spelling, keeps empty fields and inserts values as typed', () => {
    const { fillTemplate } = render;
    assert.equal(fillTemplate('Translate {{Text}} into {{ target language }}. Keep {{text}} short.',
        { text: 'Hola', target_language: 'English' }), 'Translate Hola into English. Keep Hola short.');
    assert.equal(fillTemplate('A {{x}} B {{ y }} C', { x: '' }), 'A {{x}} B {{ y }} C');
    assert.equal(fillTemplate('{{a}} / {{b}}', { a: '{{b}}', b: '$1 \\n $& $' }), '{{b}} / $1 \\n $& $');
    assert.equal(fillTemplate('a\r\n{{x}}  \r\n\t${{ y }}', { x: '1', y: '2' }), 'a\r\n1  \r\n\t${{ y }}');
    // names that objects already have are fields like any other
    assert.equal(fillTemplate('{{constructor}} {{ hasOwnProperty }}', {}), '{{constructor}} {{ hasOwnProperty }}');
});

test('"Save to library" suggests the first line of the prompt, cut at a word', () => {
    const { defaultTemplateName } = render;
    assert.equal(defaultTemplateName('\n\n  Explain   {{topic}}  simply\nmore'), 'Explain {{topic}} simply');
    assert.equal(defaultTemplateName('Review this pull request for security issues and list every one with a fix'),
        'Review this pull request for security issues and…');
    assert.equal(defaultTemplateName('x'.repeat(70)), `${'x'.repeat(49)}…`);
    assert.equal(defaultTemplateName(''), '');
});

// "Continue in a new chat": earlier questions and answers as one message to paste into any AI chat
const SUM_UP = 'First, sum up in a few lines what this covers and where it got to: what was decided and what is still '
    + 'open. Then wait for my next message.';
const localIso = (day, hour, minute = 0) => new Date(2026, 11, day, hour, minute).toISOString();

test('continue in a new chat: a conversation becomes one message, oldest first, each text verbatim', () => {
    const { handoffText } = render;
    const items = [
        { kind: 'prompt', prompt: 'How do I retry in Kafka?', response: 'Use a `DefaultErrorHandler`.\r\n\nDone.',
            model: 'claude-opus-5-5', source: 'claude-code-mcp', workspace: 'shop', createdAt: localIso(3, 14, 2) },
        { kind: 'prompt', prompt: 'And <dead letters>?', response: '```java\nx < y && z\n```',
            model: 'claude-opus-5-5', source: 'claude-code-mcp', workspace: 'shop', createdAt: localIso(3, 14, 10) },
    ];
    assert.equal(handoffText(items, { conversation: true }),
        'Here is an earlier conversation of mine with an AI assistant: my questions and its answers, oldest first. '
        + 'Read it so you have the context.\n\n'
        + '<context workspace="shop" tool="claude-code-mcp">\n'
        + '<question n="1" date="2026-12-03 14:02">\nHow do I retry in Kafka?\n</question>\n'
        + '<answer n="1" model="claude-opus-5-5">\nUse a `DefaultErrorHandler`.\r\n\nDone.\n</answer>\n'
        + '<question n="2" date="2026-12-03 14:10">\nAnd <dead letters>?\n</question>\n'
        + '<answer n="2" model="claude-opus-5-5">\n```java\nx < y && z\n```\n</answer>\n'
        + `</context>\n\n${SUM_UP}`);
});

test('continue in a new chat: the next message, one answer, a mixed selection and notes', () => {
    const { handoffText } = render;
    const one = { kind: 'prompt', prompt: 'Q', response: 'A', model: null, source: 'chatgpt-import', workspace: 'a',
        createdAt: localIso(1, 9) };
    assert.equal(handoffText([one], { next: '  Now add tests\nfor it\n' }),
        'Here is a question I asked an AI assistant earlier, with its answer. Read it so you have the context.\n\n'
        + '<context workspace="a" tool="chatgpt-import">\n<question n="1" date="2026-12-01 09:00">\nQ\n</question>\n'
        + '<answer n="1">\nA\n</answer>\n</context>\n\n'
        + 'With that as context, here is my next message:\n\nNow add tests\nfor it');
    assert.ok(handoffText([one], { next: ' \n ' }).endsWith(`</context>\n\n${SUM_UP}`), 'blank counts as no message');
    // several workspaces and tools: what differs goes on each question; no answer stored, no answer tag
    const other = { kind: 'prompt', prompt: 'Q2', response: '', model: 'gpt-5', source: 'claude-code-mcp',
        workspace: 'b "x" & <y>', createdAt: localIso(2, 9) };
    assert.equal(handoffText([one, other]),
        'Here are questions I asked AI assistants earlier, with their answers, oldest first. '
        + 'Read them so you have the context.\n\n<context>\n'
        + '<question n="1" date="2026-12-01 09:00" workspace="a" tool="chatgpt-import">\nQ\n</question>\n'
        + '<answer n="1">\nA\n</answer>\n'
        + '<question n="2" date="2026-12-02 09:00" workspace="b &quot;x&quot; &amp; &lt;y&gt;" tool="claude-code-mcp">\n'
        + `Q2\n</question>\n</context>\n\n${SUM_UP}`);
    // notes: one kept with its question is a question and an answer; one kept on its own is a note with its title
    const notes = [
        { kind: 'note', title: 'Retry', content: 'Use backoff.', sourcePrompt: 'How to retry?',
            model: 'claude-opus-5-5', source: 'claude-code-mcp', workspace: 'a', createdAt: localIso(1, 9) },
        { kind: 'note', title: 'Links\nand "more"', content: 'https://x', sourcePrompt: null, model: null,
            source: 'chrome-extension', workspace: 'a', createdAt: localIso(1, 10) },
    ];
    assert.equal(handoffText(notes),
        'Here are notes I kept from earlier AI chats, oldest first. Read them so you have the context.\n\n'
        + '<context workspace="a">\n'
        + '<question n="1" date="2026-12-01 09:00" tool="claude-code-mcp">\nHow to retry?\n</question>\n'
        + '<answer n="1" model="claude-opus-5-5" title="Retry">\nUse backoff.\n</answer>\n'
        + '<note n="2" date="2026-12-01 10:00" tool="chrome-extension" title="Links and &quot;more&quot;">\nhttps://x\n'
        + `</note>\n</context>\n\n${SUM_UP}`);
    assert.ok(handoffText([notes[1]]).startsWith('Here is a note I kept from an earlier AI chat. Read it so you have '
        + 'the context.\n\n'));
});

test('continue in a new chat: long answers can be shortened at a line or word, code blocks stay closed', () => {
    const { shortenAnswer, handoffText } = render;
    assert.equal(shortenAnswer('short'), 'short');
    assert.equal(shortenAnswer('x'.repeat(1800)), 'x'.repeat(1800), 'close to the limit: kept whole');
    assert.equal(shortenAnswer(`${'a'.repeat(1000)}\n${'b'.repeat(1000)}`),
        `${'a'.repeat(1000)}\n[… 1,001 more characters left out]`);
    assert.equal(shortenAnswer('word '.repeat(400)), `${'word '.repeat(299)}word\n[… 501 more characters left out]`);
    assert.equal(shortenAnswer('x'.repeat(2000)), `${'x'.repeat(1500)}\n[… 500 more characters left out]`);
    assert.equal(shortenAnswer(`a${'😀'.repeat(1000)}`), `a${'😀'.repeat(749)}\n[… 502 more characters left out]`,
        'never half a character');
    const code = `Intro\n\`\`\`\`js\n${'let a = 1;\n'.repeat(300)}\`\`\`\`\nAfter`;
    assert.ok(shortenAnswer(code).endsWith('let a = 1;\n````\n[… 1,826 more characters left out]'), 'fence closed');
    assert.ok(shortenAnswer(`\`\`\`\n~~~\n${'z '.repeat(1500)}\n\`\`\``)
        .endsWith('z\n```\n[… 1,513 more characters left out]'), '~~~ inside ``` is code, not a fence');
    // answers and notes are shortened, questions never
    const long = 'w '.repeat(2000);
    const text = handoffText([{ kind: 'prompt', prompt: long, response: long, createdAt: localIso(1, 9) }],
        { shorten: true });
    assert.ok(text.includes(`<question n="1" date="2026-12-01 09:00">\n${long}\n</question>`));
    assert.ok(text.includes('more characters left out]\n</answer>'));
    assert.ok(handoffText([{ kind: 'note', title: 't', content: long }], { shorten: true })
        .includes('more characters left out]\n</note>'));
    assert.ok(handoffText([{ kind: 'prompt', prompt: 'q', response: long }]).includes(`${long}\n</answer>`));
});

test('continue in a new chat: a rough token count, and a size line that says when it gets long', () => {
    const { tokenEstimate, handoffSize } = render;
    assert.equal(tokenEstimate(''), 0);
    assert.equal(tokenEstimate(null), 0);
    assert.equal(tokenEstimate('abcd'.repeat(25)), 25, 'English and code: about 4 characters a token');
    assert.equal(tokenEstimate('日本語한국'), 5, 'Chinese, Japanese, Korean: about a token a character');
    assert.equal(tokenEstimate('привет'), 3, 'other scripts: about 2 characters a token');
    assert.deepEqual(handoffSize('x'.repeat(12340), 5),
        { line: '5 questions · 12,340 characters · about 3,100 tokens', long: false });
    assert.deepEqual(handoffSize('x'.repeat(40), 1, 'note'),
        { line: '1 note · 40 characters · about 10 tokens', long: false });
    assert.deepEqual(handoffSize('x'.repeat(2300), 2), { line: '2 questions · 2,300 characters · about 580 tokens',
        long: false });
    assert.equal(handoffSize('x'.repeat(120000), 9).long, false, '30,000 tokens is still fine');
    assert.equal(handoffSize('x'.repeat(120004), 9).long, true);
});

// "Ask about this part": a passage selected in an open chat, asked about in a new chat in any AI tool
const ASK_EXPLAIN = 'Explain this part in more detail.';
const ASK_CHATS = [
    { kind: 'prompt', id: 4, prompt: 'How do I retry in Kafka?', response: 'Use a DefaultErrorHandler.',
        model: 'claude-opus-5-5', source: 'claude-code-mcp', workspace: 'shop', createdAt: localIso(3, 14, 2) },
    { kind: 'prompt', id: 9, prompt: 'And dead letters?',
        response: 'Add a DeadLetterPublishingRecoverer.\n\nIt sends the record on.', model: 'claude-opus-5-5',
        source: 'claude-code-mcp', workspace: 'shop', createdAt: localIso(3, 14, 10) },
    { kind: 'prompt', id: 12, prompt: 'And the order of retries?', response: 'Per partition.', model: 'claude-opus-5-5',
        source: 'claude-code-mcp', workspace: 'shop', createdAt: localIso(3, 14, 20) },
];

test('Ask about this part: the passage comes after the conversation, word for word, then the question', () => {
    const { handoffText } = render;
    const quote = { id: 9, field: 'response', text: 'DeadLetterPublishingRecoverer' };
    assert.equal(handoffText(ASK_CHATS.slice(0, 2), { conversation: true, quote }),
        'Here is an earlier conversation of mine with an AI assistant: my questions and its answers, oldest first. '
        + 'Read it so you have the context.\n\n'
        + '<context workspace="shop" tool="claude-code-mcp">\n'
        + '<question n="1" date="2026-12-03 14:02">\nHow do I retry in Kafka?\n</question>\n'
        + '<answer n="1" model="claude-opus-5-5">\nUse a DefaultErrorHandler.\n</answer>\n'
        + '<question n="2" date="2026-12-03 14:10">\nAnd dead letters?\n</question>\n'
        + '<answer n="2" model="claude-opus-5-5">\nAdd a DeadLetterPublishingRecoverer.\n\nIt sends the record on.\n'
        + '</answer>\n</context>\n\n'
        + 'With that as context, my next message is about this part of answer 2:\n\n'
        + `<quote>\nDeadLetterPublishingRecoverer\n</quote>\n\n${ASK_EXPLAIN}`);
    assert.ok(handoffText(ASK_CHATS.slice(0, 2), { conversation: true, quote, next: ' Where does it send it?\n' })
        .endsWith('</context>\n\nWith that as context, my next message is about this part of answer 2:\n\n'
            + '<quote>\nDeadLetterPublishingRecoverer\n</quote>\n\nWhere does it send it?'), 'the question typed');
    assert.ok(handoffText(ASK_CHATS.slice(0, 2), { conversation: true, quote, next: ' \n ' })
        .endsWith(`</quote>\n\n${ASK_EXPLAIN}`), 'blank counts as no question');
    assert.ok(handoffText(ASK_CHATS.slice(0, 2), { conversation: true,
        quote: { id: 4, field: 'prompt', text: 'retry' } })
        .endsWith(`about this part of question 1:\n\n<quote>\nretry\n</quote>\n\n${ASK_EXPLAIN}`),
        'a part of a question');
});

test('Ask about this part: numbered as in the message, "earlier" when its answer is left out, or on its own', () => {
    const { handoffText } = render;
    const quote = { id: 12, field: 'response', text: 'Per partition.' };
    assert.ok(handoffText([ASK_CHATS[0], ASK_CHATS[2]], { conversation: true, quote })
        .includes('</context>\n\nWith that as context, my next message is about this part of answer 2:\n\n'),
        'the second answer of the message');
    assert.ok(handoffText(ASK_CHATS.slice(0, 2), { conversation: true, quote })
        .includes('</context>\n\nWith that as context, my next message is about this part of an earlier answer:\n\n'
            + '<quote>\nPer partition.\n</quote>'), 'its answer left out of the message');
    assert.equal(handoffText([], { quote }), 'Here is part of an answer an AI assistant gave me earlier:\n\n'
        + `<quote>\nPer partition.\n</quote>\n\n${ASK_EXPLAIN}`);
    assert.equal(handoffText([], { quote: { id: 12, field: 'prompt', text: 'the order' }, next: 'Why ask this?' }),
        'Here is part of a question I asked an AI assistant earlier:\n\n<quote>\nthe order\n</quote>\n\nWhy ask this?');
    // the passage as it reads on screen: no white space around it, the blank lines of a list shrunk to one; long
    // answers can be shortened, the passage never is
    assert.ok(handoffText([], { quote: { id: 1, field: 'response', text: '\n  one\n\n\n\ntwo  \n' } })
        .includes('<quote>\none\n\ntwo\n</quote>'));
    const long = 'w '.repeat(2000).trim();
    const text = handoffText([{ ...ASK_CHATS[0], response: long }], { shorten: true,
        quote: { id: 4, field: 'response', text: long } });
    assert.ok(text.includes('more characters left out]\n</answer>'));
    assert.ok(text.includes(`<quote>\n${long}\n</quote>`));
});

test('Ask about this part: the questions up to the passage start ticked; the size of the passage alone', () => {
    const { handoffChosen, handoffSize } = render;
    const four = [...ASK_CHATS, { ...ASK_CHATS[2], id: 15 }];
    assert.deepEqual(handoffChosen(four, { id: 12 }), [0, 1, 2], 'what came after it is left out');
    assert.deepEqual(handoffChosen(four), [0, 1, 2, 3], 'Continue in a new chat: all of it');
    assert.deepEqual(handoffChosen(four, { id: 99 }), [0, 1, 2, 3], 'not in the conversation: all of it');
    assert.deepEqual(handoffSize('x'.repeat(120), 0),
        { line: 'Only the part you selected · 120 characters · about 30 tokens', long: false });
});

test('Ask about this part: the passage alone can be copied; with nothing to copy, the dialog says what to do', () => {
    const { handoffState, tokenEstimate } = render;
    const quote = { id: 12, field: 'response', text: 'Per partition.' };
    const alone = handoffState([], { quote, conversation: true });
    assert.equal(alone.text, 'Here is part of an answer an AI assistant gave me earlier:\n\n'
        + `<quote>\nPer partition.\n</quote>\n\n${ASK_EXPLAIN}`);
    assert.equal(alone.line, `Only the part you selected · ${alone.text.length} characters · about `
        + `${tokenEstimate(alone.text)} tokens`);
    assert.equal(alone.long, false);
    assert.deepEqual(handoffState([]), { text: '', line: 'Choose at least one question to copy', long: false });
    assert.equal(handoffState([], { noun: 'note' }).line, 'Choose at least one note to copy');
    const two = handoffState(ASK_CHATS.slice(0, 2), { conversation: true, quote, missing: 1 });
    assert.ok(two.text.includes('about this part of an earlier answer:'));
    assert.match(two.line, /^2 questions · [\d,]+ characters · about [\d,]+ tokens/);
    assert.ok(two.line.endsWith(' (1 question could not be loaded)'), two.line);
    const huge = [{ ...ASK_CHATS[0], response: 'x'.repeat(130000) }];
    assert.equal(handoffState(huge).long, true);
    assert.match(handoffState(huge).line, /: long for some AI chats\. Shorten the answers or leave some out\.$/);
    assert.equal(handoffState(huge, { shorten: true }).long, false, 'shortened, it fits');
});

test('Ask about this part: the list ticks only the questions that go in, and marks the answer you opened', () => {
    const { handoffListHtml } = render;
    const html = handoffListHtml(ASK_CHATS, new Set([0, 1]), 9);
    assert.deepEqual([...html.matchAll(/<input type="checkbox"( checked)? data-i="(\d+)">/g)]
        .map(m => [Number(m[2]), Boolean(m[1])]), [[0, true], [1, true], [2, false]], 'what came after: not ticked');
    assert.match(html, /<label class="handoff-item current">\s*<input type="checkbox" checked data-i="1">/);
    assert.equal(html.split('(the answer you opened)').length, 2, 'said once, on the answer you opened');
    assert.ok(html.includes('<span class="thread-q">And the order of retries?</span>'));
    assert.equal(handoffListHtml([{ kind: 'note', id: 9, title: 'A <b>note</b>' }], new Set([0]), 9),
        handoffListHtml([{ kind: 'note', id: 9, title: 'A <b>note</b>' }], new Set([0])), 'notes: none is "opened"');
});

test('Ask about this part: wired up: over the selected words and with A, back to the passage', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(app, /'<button type="button" class="hl-bar-btn" data-ask aria-keyshortcuts="A">Ask about this/);
    assert.match(app, /if \(e\.target\.closest\('\[data-ask\]'\)\) return askAbout\(chat, found\);/);
    assert.match(app, /\/\/ A: ask about the text selected[^\n]*\n\s*if \(e\.key\.toLowerCase\(\) === 'a'/);
    assert.match(app, /=== 'a' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey && el\.modal\.open\s*&& !e\.defaultPrevented\) \{/,
        'A, not while typing or with Ctrl, Alt or Cmd, nor when reading on one page took it (Set aside)');
    assert.match(app, /if \(found\) \{\s*e\.preventDefault\(\);\s*askAbout\(hlUi\.chat, found\);/);
    const keys = render.SHORTCUTS.find(group => group.where === 'In an open chat').keys;
    assert.ok(keys.some(k => k.keys[0] === 'A' && /^Ask about the words you selected/.test(k.what)));
    const start = app.indexOf('async function askAbout(');
    assert.ok(start > 0);
    const ask = app.slice(start, app.indexOf('\n}\n', start));
    assert.match(ask, /quote: \{ id: entry\.id, field: found\.field, text: found\.anchor\.quote \}/);
    assert.match(ask, /back: \(\) => openPrompt\(entry\.id, \{ passage: found \}\)/, 'Back goes to the passage');
    const from = app.indexOf('function openHandoff(');
    const handoff = app.slice(from, app.indexOf('\n}\n', from));
    assert.match(handoff, /title: quote \? 'Ask about this part' : 'Continue in a new chat'/);
    assert.match(handoff, /class="handoff-quote"/);
    assert.match(handoff, /new Set\(handoffChosen\(items, quote\)\)/);
    assert.match(handoff, /list\.innerHTML = handoffListHtml\(items, chosen, currentId\);/, 'ticked as chosen');
    assert.match(handoff, /handoffState\(picked, \{ conversation, shorten: shorten\.checked, next: next\.value, quote/);
    assert.match(handoff, /copyBtn\.disabled = !text;/, 'Copy works whenever there is a message');
    assert.match(handoff, /formRow\(quote \? 'Your question \(optional\)' : 'Your next message \(optional\)', next\)/);
    assert.match(handoff, /quote \? back\(\) : closeModal\(\)/, 'after a copy, back to reading where you were');
    assert.match(app, /if \(passage\) above\.then\(\(\) => revealPassage\(chat, passage\)\);/,
        'once the conversation bar above it is in place');
    assert.match(css, /\.handoff-quote blockquote \{[^}]*max-height: [^}]*overflow: auto;[^}]*white-space: pre-wrap;/,
        'a long passage scrolls, its lines kept');
});

test('keys and passwords: the line above the list says what was found and what is still being checked', () => {
    const { secretsHeadline } = render;
    assert.equal(secretsHeadline({ total: 0, answers: 0, pending: 0 }),
        'Nothing found. PromptBackup checks every chat it saves.');
    assert.equal(secretsHeadline({ total: 1, answers: 1, pending: 0 }), 'Found 1 in 1 chat.');
    assert.equal(secretsHeadline({ total: 3, answers: 2, pending: 0 }), 'Found 3 in 2 chats.');
    assert.equal(secretsHeadline({ total: 3, answers: 2, pending: 1200 }),
        'Found 3 in 2 chats. Still checking 1,200 older chats…');
    assert.equal(secretsHeadline({ total: 0, answers: 0, pending: 1 }), 'Still checking 1 older chat…');
    assert.equal(secretsHeadline({ total: 600, answers: 40, pending: 0 }, 500),
        'Found 600 in 40 chats. The newest 500 are listed: blank those out to see the rest.');
});

test('keys and passwords: blanking out asks first, saying what the text becomes and that backups keep it', () => {
    const { secretConfirm } = render;
    // copiesMasked: whether what was blanked out is remembered, so that Sync to cloud masks its other copies
    const openai = { kind: 'openai-key', label: 'OpenAI API key', replacement: '[OpenAI API key removed]', promptId: 7,
        copiesMasked: true };
    const password = { kind: 'password', label: 'Password', replacement: '[password removed]', promptId: 9,
        copiesMasked: true };
    const short = { ...password, copiesMasked: false };
    const masked = ' Other copies are not changed; Sync to cloud masks exact copies in what it sends.';
    const sent = ' Other copies are not changed, and Sync to cloud can send them.';
    const one = 'Blank out this password? It becomes [password removed] in the chat. This can’t be undone, and backup '
        + 'files saved before now still contain it.';
    const all = 'This can’t be undone, and backup files saved before now still contain them.';
    assert.equal(secretConfirm([openai]), 'Blank out this OpenAI API key? It becomes [OpenAI API key removed] in the '
        + `chat. This can’t be undone, and backup files saved before now still contain it.${masked}`);
    assert.equal(secretConfirm([password]), one + masked);
    assert.equal(secretConfirm([short]), one + sent);
    assert.equal(secretConfirm([openai, password, { ...password, promptId: 7 }]), 'Blank out all 3 in 2 chats? Each '
        + `becomes a note like [OpenAI API key removed]. ${all}${masked}`);
    assert.equal(secretConfirm([short, { ...short, promptId: 7 }]), 'Blank out all 2 in 2 chats? Each becomes a note '
        + `like [password removed]. ${all}${sent}`);
    // some remembered and some not: both are said
    assert.equal(secretConfirm([openai, short, { ...short, promptId: 7 }]), 'Blank out all 3 in 2 chats? Each becomes '
        + `a note like [OpenAI API key removed]. ${all} Other copies are not changed. Sync to cloud masks exact copies `
        + 'of 1 of these, and can send copies of the other 2.');
    assert.equal(secretConfirm([openai, password, short]), 'Blank out all 3 in 2 chats? Each becomes a note like '
        + `[OpenAI API key removed]. ${all} Other copies are not changed. Sync to cloud masks exact copies of 2 of `
        + 'these, and can send copies of the other one.');
    // an item that does not say counts as one Sync can send
    assert.equal(secretConfirm([{ ...short, copiesMasked: undefined }]), one + sent);
    // the cloud edition has no Sync to cloud
    assert.equal(secretConfirm([password], true), one);
    assert.equal(secretConfirm([openai, short], true), 'Blank out all 2 in 2 chats? Each becomes a note like '
        + `[OpenAI API key removed]. ${all}`);
});

test('keys and passwords: what blanking out did, in a sentence', () => {
    const { secretDone } = render;
    assert.equal(secretDone({ removed: 1, answers: 1, skipped: 0 }), 'Blanked out 1 in 1 chat');
    assert.equal(secretDone({ removed: 4, answers: 2, skipped: 0 }), 'Blanked out 4 in 2 chats');
    assert.equal(secretDone({ removed: 4, answers: 2, skipped: 1 }),
        'Blanked out 4 in 2 chats. 1 was skipped: its chat changed since it was checked, so it was checked again');
    assert.equal(secretDone({ removed: 0, answers: 0, skipped: 2 }),
        'Nothing blanked out: 2 were skipped because their chats changed since they were checked. They were '
        + 'checked again');
});

test('nothing backed up yet: says how to connect the AI tools, with the MCP address as text', () => {
    const { nothingBackedUpHtml } = render;
    const html = nothingBackedUpHtml('http://localhost:18080');
    assert.match(html, /<h3>Nothing backed up yet<\/h3>/);
    assert.match(html, /open <strong>PromptBackup - Connect AI tools<\/strong> from the Start menu/);
    assert.match(html, /<code>http:\/\/localhost:18080\/mcp<\/code>/);
    assert.match(html, /data-suggest="add"/);
    assert.match(html, /Used Claude Code on this PC before\? It deletes its sessions after 30 days: import the ones it still keeps\./);
    assert.match(html, /data-suggest="claude-code">Import Claude Code sessions</);
    assert.ok(!html.includes('integrations/'), 'no folder of the source code');
    assert.ok(!nothingBackedUpHtml('http://x"><img src=y>').includes('<img'), 'the address is text');
});

test('nothing backed up yet, in the cloud: points to the account page’s three steps, for any tool', () => {
    const html = render.nothingBackedUpHtml('https://app.promptbackups.com', true).replace(/\s+/g, ' ');
    assert.match(html, /<a href="\/profile\.html">your account page<\/a>: create a token, pick your tool/);
    assert.ok(!/one command/.test(html), 'not every tool is set up with a command');
});

test('calendar: a month in weeks that start on the first day of the week, padded with blanks', () => {
    const { calendarWeeks } = render;
    // December 2026 starts on a Tuesday and has 31 days
    const monday = calendarWeeks('2026-12', 1);
    assert.deepEqual(monday[0], [null, '2026-12-01', '2026-12-02', '2026-12-03', '2026-12-04', '2026-12-05', '2026-12-06']);
    assert.deepEqual(monday.at(-1), ['2026-12-28', '2026-12-29', '2026-12-30', '2026-12-31', null, null, null]);
    assert.equal(monday.length, 5);
    assert.deepEqual(calendarWeeks('2026-12', 7)[0],
        [null, null, '2026-12-01', '2026-12-02', '2026-12-03', '2026-12-04', '2026-12-05']);
    assert.equal(calendarWeeks('2027-02', 1).length, 4, '28 days from a Monday: four full weeks');
    assert.equal(calendarWeeks('2028-02', 1).flat().filter(Boolean).length, 29, 'leap year');
});

test('calendar: the week starts where the language says it does', () => {
    const { firstDayOfWeek } = render;
    assert.equal(firstDayOfWeek('en-GB'), 1);
    assert.equal(firstDayOfWeek('en-US'), 7);
    assert.equal(firstDayOfWeek('not a language'), 1);
});

test('calendar: shading grows with the count, relative to the busiest day, and a few chats stay light', () => {
    const { heatLevel } = render;
    assert.equal(heatLevel(0, 10), 0);
    assert.equal(heatLevel(1, 1), 1, 'a month of single chats is not painted dark');
    assert.equal(heatLevel(1, 40), 1);
    assert.equal(heatLevel(10, 40), 1);
    assert.equal(heatLevel(11, 40), 2);
    assert.equal(heatLevel(40, 40), 4);
    assert.equal(heatLevel(4, 4), 4);
});

test('calendar: a click picks a day, a second click clears it, Shift+click stretches the range', () => {
    const { pickDates } = render;
    const none = { from: '', to: '' };
    const day = d => ({ from: d, to: d });
    assert.deepEqual(pickDates(none, '2026-12-05', false), day('2026-12-05'));
    assert.deepEqual(pickDates(day('2026-12-05'), '2026-12-05', false), none);
    assert.deepEqual(pickDates({ from: '2026-12-01', to: '2026-12-09' }, '2026-12-05', false), day('2026-12-05'));
    assert.deepEqual(pickDates(day('2026-12-05'), '2026-12-09', true), { from: '2026-12-05', to: '2026-12-09' });
    assert.deepEqual(pickDates({ from: '2026-12-05', to: '2026-12-09' }, '2026-12-02', true),
        { from: '2026-12-02', to: '2026-12-09' });
    assert.deepEqual(pickDates(none, '2026-12-05', true), day('2026-12-05'));
    // a date typed in only one of the two fields: Shift+click makes the other end
    assert.deepEqual(pickDates({ from: '2026-12-03', to: '' }, '2026-12-07', true), { from: '2026-12-03', to: '2026-12-07' });
    assert.deepEqual(pickDates({ from: '', to: '2026-12-07' }, '2026-12-03', true), { from: '2026-12-03', to: '2026-12-07' });
});

test('calendar: moving by days and months for the arrow keys and Page Up/Down', () => {
    const { shiftDay, shiftMonth } = render;
    assert.equal(shiftDay('2026-12-31', 1), '2027-01-01');
    assert.equal(shiftDay('2026-03-01', -1), '2026-02-28');
    assert.equal(shiftDay('2028-03-01', -1), '2028-02-29');
    assert.equal(shiftDay('2026-12-05', 7), '2026-12-12');
    assert.equal(shiftMonth('2026-01-31', 1), '2026-02-28', 'the day is kept when the month has it, else the last day');
    assert.equal(shiftMonth('2026-12-15', 1), '2027-01-15');
    assert.equal(shiftMonth('2026-03-31', -1), '2026-02-28');
});

test('calendar: each day and the month say in words how many chats there are', () => {
    const { calendarDayLabel, calendarTotal, monthTitle } = render;
    const date = new Intl.DateTimeFormat('en-GB', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric',
        timeZone: 'UTC' }).format(new Date(Date.UTC(2026, 11, 5)));
    assert.match(date, /Saturday,? 5 December 2026/);
    assert.equal(calendarDayLabel('2026-12-05', 12, 'en-GB'), `${date}: 12 chats`);
    assert.match(calendarDayLabel('2026-12-06', 1, 'en-GB'), /^Sunday,? 6 December 2026: 1 chat$/);
    assert.match(calendarDayLabel('2026-12-07', 0, 'en-GB'), /^Monday,? 7 December 2026: no chats$/);
    assert.equal(monthTitle('2026-12', 'en-GB'), 'December 2026');
    assert.equal(calendarTotal(1234, '2026-12', false, 'en-GB'), '1,234 chats in December');
    assert.equal(calendarTotal(1, '2026-12', true, 'en-GB'), '1 matching chat in December');
    assert.equal(calendarTotal(0, '2026-12', true, 'en-GB'), 'No matching chats in December');
    assert.equal(calendarTotal(0, '2026-12', false, 'en-GB'), 'No chats in December');
});

// a time given in local time, so the expected text holds in any time zone
const localAt = (y, m, d, h, min) => new Date(y, m - 1, d, h, min).toISOString();

test('Markdown export: one chat word for word, with properties that note apps read', () => {
    const { markdownDocument } = render;
    const chat = { kind: 'prompt', id: 7, workspace: 'work', model: 'claude-opus-5-5', source: 'claude-code',
        tags: ['kafka', 'spring'], createdAt: localAt(2026, 12, 4, 10, 0),
        prompt: 'How do I retry in Kafka?\nWith a dead letter topic.  ',
        response: 'Use **@RetryableTopic**.\r\n\r\n```java\nclass A {}\n```\n' };
    const { name, text } = markdownDocument([chat], { now: new Date(2026, 11, 5) });
    assert.equal(name, 'How do I retry in Kafka (2026-12-04).md');
    assert.ok(text.startsWith('---\ntitle: "How do I retry in Kafka?"\ncreated: 2026-12-04T10:00\nexported: 2026-12-05\n'
        + 'source: PromptBackup\nworkspace: "work"\nmodels: ["claude-opus-5-5"]\ntags: ["kafka", "spring"]\n---\n\n'
        + '# How do I retry in Kafka?\n\n2026-12-04 10:00 · claude-opus-5-5 · work · claude-code\n\n'), text);
    assert.ok(text.includes('\n## Prompt\n\nHow do I retry in Kafka?\nWith a dead letter topic.  \n'), 'prompt verbatim');
    assert.ok(text.includes('\n## Response\n\nUse **@RetryableTopic**.\r\n\r\n```java\nclass A {}\n```\n'), 'answer verbatim');
});

test('Markdown export: a conversation in order, numbered, with every model and tag', () => {
    const { markdownDocument } = render;
    const chat = (id, prompt, response, model, tags, h) => ({ kind: 'prompt', id, workspace: 'work', model, source: 'manual',
        tags, createdAt: localAt(2026, 12, 4, h, 0), prompt, response });
    const items = [chat(1, 'First question', 'One', 'gpt-5.1', ['a'], 10), chat(2, 'Second', '', null, ['b', 'a'], 11),
        chat(3, 'Third', 'Three', 'claude-opus-5-5', [], 12)];
    const { name, text } = markdownDocument(items, { conversation: true, now: new Date(2026, 11, 5) });
    assert.equal(name, 'First question (2026-12-04).md');
    assert.match(text, /\nmodels: \["gpt-5\.1", "claude-opus-5-5"\]\ntags: \["a", "b"\]\nchats: 3\n---\n\n# First question\n/);
    const order = ['## 1. First question', '### Prompt\n\nFirst question', '### Response\n\nOne', '## 2. Second',
        '### Response\n\n*No response stored*', '## 3. Third', '### Response\n\nThree'].map(part => text.indexOf(part));
    assert.ok(order.every((at, i) => at > 0 && (i === 0 || at > order[i - 1])), `${order}`);
});

test('Markdown export: an open code block is closed before the next chat, and pictures link to this app', () => {
    const { markdownDocument } = render;
    const chat = (id, response) => ({ kind: 'prompt', id, workspace: 'w', prompt: `Q${id}`, response, tags: [],
        createdAt: localAt(2026, 12, 4, 9, id) });
    const { text } = markdownDocument([chat(1, 'Code:\n```python\nprint(1)'), chat(2, '![chart](/api/attachments/ab12/c.png)')],
        { origin: 'http://localhost:18080' });
    assert.ok(text.includes('print(1)\n```\n\n## 2. Q2'), text);
    assert.ok(text.includes('![chart](http://localhost:18080/api/attachments/ab12/c.png)'));
    assert.ok(markdownDocument([chat(2, '![c](/api/attachments/x/c.png)')]).text.includes('](/api/attachments/x/c.png)'),
        'no address known: the link stays as stored');
});

test('Markdown export: titles are safe as YAML, as a heading and as a file name', () => {
    const { markdownDocument, exportFileName } = render;
    const chat = { kind: 'prompt', id: 1, workspace: 'my *ws*', prompt: '# "quoted" \\ path: [x]_*y*\nmore', response: 'r',
        tags: [], createdAt: localAt(2026, 12, 4, 9, 0) };
    const { text } = markdownDocument([chat]);
    assert.ok(text.includes('title: "# \\"quoted\\" \\\\ path: [x]_*y*"\n'), text);
    assert.ok(text.includes('\n# \\# "quoted" \\\\ path: \\[x\\]\\_\\*y\\*\n'), text);
    assert.ok(text.includes(' · my \\*ws\\*'), 'the meta line is text, not formatting');
    assert.equal(exportFileName('a<b>:c"d/e\\f|g?h*i', '2026-12-04'), 'a b c d e f g h i (2026-12-04).md');
    assert.equal(exportFileName('  ', '2026-12-04'), 'PromptBackup export (2026-12-04).md');
    const long = exportFileName('word '.repeat(40), '2026-12-04');
    assert.ok(long.length <= 95 && /^word( word)+ \(2026-12-04\)\.md$/.test(long), long);
});

test('Markdown export: notes keep their title, notebook, text and source prompt; several items get a plain title', () => {
    const { markdownDocument } = render;
    const note = (id, title) => ({ kind: 'note', id, workspace: 'work', notebook: 'Kafka', title, content: `Body ${id}\n`,
        sourcePrompt: id === 1 ? 'Where did it come from?' : null, tags: ['ops'], createdAt: localAt(2026, 12, 1, 8, 0),
        updatedAt: localAt(2026, 12, 2, 9, 30) });
    const one = markdownDocument([note(1, 'Retry rules')], { now: new Date(2026, 11, 5) }).text;
    assert.ok(one.includes('notebook: "Kafka"\n'), one);
    assert.ok(one.includes('\n# Retry rules\n\nNote · work › Kafka · updated 2026-12-02 09:30\n\nBody 1\n'), one);
    assert.ok(one.includes('\n## Source prompt\n\nWhere did it come from?\n'), one);
    const two = markdownDocument([note(1, 'Retry rules'), note(2, 'Lag')], { now: new Date(2026, 11, 5) });
    assert.equal(two.name, '2 notes from PromptBackup (2026-12-05).md');
    assert.ok(two.text.includes('\nnotes: 2\n---\n\n# 2 notes from PromptBackup\n\n## 1. Retry rules\n'), two.text);
    assert.ok(two.text.includes('\n### Source prompt\n\nWhere did it come from?\n'), two.text);
});

// ---------------------------------------------------------------- web page export (one .html file, pictures inside)
const PNG = new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]); // base64 iVBORw0KGgo=
const pageChat = (over = {}) => ({ kind: 'prompt', id: 7, workspace: 'work', model: 'claude-opus-5-5', source: 'claude-code',
    tags: ['kafka'], createdAt: localAt(2026, 12, 4, 10, 0), prompt: 'Why <did> the refund fail?\nTwice.',
    response: 'Because of **retries**.', ...over });

await testAsync('Web page export: drawn as the PDF, as one file that loads nothing and runs nothing', async () => {
    const { webPageDocument } = render;
    const { name, html, left } = await webPageDocument([pageChat()], { renderMarkdown, origin: 'http://localhost:18080',
        loadPicture: () => assert.fail('no pictures here') });
    assert.equal(name, 'Why did the refund fail (2026-12-04).html');
    assert.equal(left, 0);
    assert.ok(html.startsWith('<!doctype html><html lang="en"><head><meta charset="utf-8">'
        + '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; img-src data: http://localhost:18080; '
        + 'style-src \'unsafe-inline\'"><meta name="viewport" content="width=device-width, initial-scale=1">'
        + '<title>Why &lt;did&gt; the refund fail?</title><style>'), html.slice(0, 400));
    assert.ok(html.includes('Why &lt;did&gt; the refund fail?\nTwice.'), 'the question word for word');
    assert.ok(html.includes('<strong>retries</strong>'), 'the answer drawn');
    assert.ok(html.includes('@media screen {') && html.includes('.item + .item .brand { display: none; }'),
        'laid out for a screen: one column, the name once');
    assert.ok(!/<script|<link|<iframe|<object|<embed/i.test(html), 'nothing to run or fetch');
    const two = await webPageDocument([pageChat(), pageChat({ id: 8, prompt: 'And then?' })],
        { renderMarkdown, conversation: true, loadPicture: () => assert.fail('no pictures here') });
    assert.equal(two.name, 'Why did the refund fail (2026-12-04).html', 'a conversation is named by its first question');
    assert.equal((two.html.match(/<article class="item/g) || []).length, 2);
    assert.ok(two.html.includes('content="default-src \'none\'; img-src data:; style-src'), 'no address: only pictures inside');
    const note = (id, title) => ({ kind: 'note', id, workspace: 'w', notebook: 'General', title, content: title,
        createdAt: localAt(2026, 12, 1, 8, 0), updatedAt: localAt(2026, 12, 1, 8, 0) });
    const notes = await webPageDocument([note(1, 'A'), note(2, 'B')], { renderMarkdown, now: new Date(2026, 11, 5),
        loadPicture: () => assert.fail('no pictures here') });
    assert.equal(notes.name, '2 notes from PromptBackup (2026-12-05).html');
    await assert.rejects(webPageDocument([], { renderMarkdown, loadPicture: () => null }));
});

await testAsync('Web page export: stored pictures go inside the file, each read once; video and links point at the app',
    async () => {
        const { webPageDocument } = render;
        const lost = 'f'.repeat(64);
        const read = [];
        const steps = [];
        const loadPicture = async address => {
            read.push(address);
            if (address.includes(lost)) throw new Error('gone');
            return new Blob([PNG], { type: 'image/png' });
        };
        const response = `![chart](/api/attachments/${SHA}/c.png) again ![chart](/api/attachments/${SHA}/c.png)\n\n`
            + `![lost](/api/attachments/${lost}/l.png)\n\n![clip](/api/attachments/${SHA}/clip.webm)\n\nSee [it](/?chat=3).`
            + `\n\n[![thumb](/api/attachments/${SHA}/c.png)](https://example.com/page)`
            + `\n\n[![small](/api/attachments/${lost}/l.png)](/api/attachments/${SHA}/c.png)`;
        const { html, left } = await webPageDocument([pageChat({ response })], { renderMarkdown,
            origin: 'http://localhost:18080', loadPicture, progress: (done, total) => steps.push(`${done}/${total}`) });
        assert.deepEqual(read, [`/api/attachments/${SHA}/c.png`, `/api/attachments/${lost}/l.png`], 'each read once');
        assert.deepEqual(steps, ['0/2', '1/2', '2/2']);
        assert.equal(html.split('<img src="data:image/png;base64,iVBORw0KGgo=" alt="chart">').length - 1, 2, html);
        assert.ok(!html.includes('rel="noopener noreferrer"><img src="data:image/png;base64,iVBORw0KGgo=" alt="chart">'),
            'a picture inside needs no link to itself');
        assert.ok(html.includes(`<a href="http://localhost:18080/api/attachments/${lost}/l.png" target="_blank" `
            + `rel="noopener noreferrer"><img src="http://localhost:18080/api/attachments/${lost}/l.png" alt="lost"></a>`),
        'one that could not be read shows from the app');
        assert.equal(left, 1);
        assert.ok(html.includes(`<a href="http://localhost:18080/api/attachments/${SHA}/clip.webm">Video: clip</a>`), html);
        assert.ok(html.includes('<a href="http://localhost:18080/?chat=3"'), 'a link into the app works on this computer');
        assert.ok(html.includes('<a href="https://example.com/page" target="_blank" rel="noopener noreferrer">'
            + '<img src="data:image/png;base64,iVBORw0KGgo=" alt="thumb"></a>'), 'a picture linking elsewhere keeps its link');
        assert.ok(html.includes(`<a href="http://localhost:18080/api/attachments/${SHA}/c.png" target="_blank" `
            + `rel="noopener noreferrer"><img src="http://localhost:18080/api/attachments/${lost}/l.png" alt="small"></a>`),
        'and one linking to another stored picture');
    });

await testAsync('Web page export: pictures stop going inside past the limit, and an odd file type is not trusted',
    async () => {
        const { webPageDocument } = render;
        const second = 'e'.repeat(64);
        const loadPicture = async address => new Blob([PNG],
            { type: address.includes(second) ? 'image/png" onload="x' : 'image/png' });
        const response = `![a](/api/attachments/${SHA}/a.png)\n\n![b](/api/attachments/${second}/b.png)`;
        const small = await webPageDocument([pageChat({ response })], { renderMarkdown, loadPicture, most: 12 });
        assert.equal(small.left, 1, 'the second would pass 12 bytes');
        assert.ok(small.html.includes('<img src="data:image/png;base64,iVBORw0KGgo=" alt="a">'), small.html);
        assert.ok(small.html.includes(`<img src="/api/attachments/${second}/b.png" alt="b">`), 'no address: as stored');
        const odd = await webPageDocument([pageChat({ response })], { renderMarkdown, loadPicture });
        assert.equal(odd.left, 0);
        assert.ok(odd.html.includes('<img src="data:application/octet-stream;base64,iVBORw0KGgo=" alt="b">'), odd.html);
        assert.ok(!odd.html.includes('onload'), 'the type cannot add to the tag');
    });

await testAsync('Web page export: pictures in a question are drawn where they were, the rest of it word for word',
    async () => {
        const { webPageDocument } = render;
        const prompt = `Look at this:\n![screen <1>](/api/attachments/${SHA}/s.png)\n  and <this>\n`
            + `![talk](/api/attachments/${SHA}/t.mp3) ![](</api/attachments/${SHA}/clip.webm>)`;
        const { html } = await webPageDocument([pageChat({ prompt })], { renderMarkdown, origin: 'http://localhost:18080',
            loadPicture: async () => new Blob([PNG], { type: 'image/png' }) });
        assert.ok(html.includes('<pre class="prompt">Look at this:\n<img src="data:image/png;base64,iVBORw0KGgo=" '
            + 'alt="screen &lt;1&gt;">\n  and &lt;this&gt;\n'
            + `<a href="http://localhost:18080/api/attachments/${SHA}/t.mp3">Audio: talk</a> `
            + `<a href="http://localhost:18080/api/attachments/${SHA}/clip.webm">Video: clip.webm</a></pre>`), html);
        const { buildPrintDocument } = render;
        const printed = buildPrintDocument([pageChat({ prompt: `![s](/api/attachments/${SHA}/s.png) why?` })],
            { renderMarkdown });
        assert.ok(printed.includes(`<pre class="prompt"><img src="/api/attachments/${SHA}/s.png" alt="s"> why?</pre>`),
            'on paper too');
    });

test('Web page export: the message says what was saved and what was not', () => {
    const { savedFileText } = render;
    assert.equal(savedFileText('a.html', 0), 'Saved a.html');
    assert.equal(savedFileText('a.md', 2), 'Saved a.md without 2 items that could not be loaded');
    assert.equal(savedFileText('a.html', 0, 1),
        'Saved a.html. 1 picture is not inside: it shows only on this computer, from PromptBackup');
    assert.equal(savedFileText('a.html', 1, 3), 'Saved a.html without 1 item that could not be loaded. 3 pictures are '
        + 'not inside: they show only on this computer, from PromptBackup');
});

test('Web page export: the Export dialog offers it, remembers it and saves it as a file', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /const EXPORT_FORMATS = \['md', 'pdf', 'html'\];/);
    assert.match(app, /const chosen = EXPORT_FORMATS\.includes\(remembered\) \? remembered : 'md';/);
    assert.match(app, /<input type="radio" name="as" value="html"\$\{chosen === 'html' \? ' checked' : ''\}>/);
    assert.match(app, /<b>Web page \(\.html\)<\/b><small>One file with the pictures inside:/);
    assert.match(app, /if \(as !== 'md' && count > EXPORT_PAGE_MOST\) \{/);
    assert.match(app, /await webPageDocument\(items, \{ renderMarkdown: markdown, origin: location\.origin,\s+conversation: whole, loadPicture: storedFile,/);
    assert.match(app, /downloadFile\(name, html, 'text\/html;charset=utf-8'\);\s+toast\(savedFileText\(name, missing, left\)\);/);
    assert.match(app, /downloadFile\(name, text\);\s+toast\(savedFileText\(name, missing\)\);/);
    // found in the browser: after Save (or Back) the keys fell to the page, not to the chat or note exported
    assert.match(app, /what: thread \? \{ total: thread\.items\.length \} : null,\s+back: \(\) => openPrompt\(entry\.id, \{ focusTitle: true \}\),/);
    assert.match(app, /openExport\(\{ back: \(\) => openNote\(note\.id, \{ focusTitle: true \}\),/);
    assert.match(app, /title: 'Save this answer or its whole conversation as a Markdown file, a PDF or a web page' \}/);
    assert.match(app, /title: 'Save this note as a Markdown file, a PDF or a web page' \}/);
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(page, /title="Save the selected items as a Markdown file, a PDF or a web page"/);
});

// ---------------------------------------------------------------- highlights
test('Highlights: a selection keeps the passage without the spaces around it, and 32 characters on each side', () => {
    const { highlightAnchor } = render;
    const text = 'Use a retry with backoff for 5 tries.\n\nThen give up and log it.';
    const a = highlightAnchor(text, 5, 25); // " retry with backoff "
    assert.equal(a.quote, 'retry with backoff');
    assert.equal(a.position, 6);
    assert.equal(a.prefix, 'Use a ');
    assert.equal(a.suffix, text.slice(24, 56));
    assert.equal(a.suffix.length, 32);
    assert.equal(highlightAnchor(text, 37, 39), null, 'only white space');
    assert.equal(highlightAnchor(text, 9, 9), null, 'nothing selected');
    // 32 characters from the passage would cut an emoji in two: one less is kept
    const emoji = `${'🙂'.repeat(20)}awordb${'🙂'.repeat(20)}`;
    const b = highlightAnchor(emoji, 41, 45);
    assert.equal(b.quote, 'word');
    assert.equal(b.prefix, `${'🙂'.repeat(15)}a`);
    assert.equal(b.suffix, `b${'🙂'.repeat(15)}`);
});

test('Highlights: a passage is found where it was, or where it moved, by the text around it', () => {
    const { findHighlight } = render;
    const text = 'retry here. Use a retry with backoff. Then retry later.';
    const mark = { quote: 'retry', prefix: 'Use a ', suffix: ' with', position: 18 };
    assert.deepEqual(findHighlight(text, mark), { start: 18, end: 23 });
    // an edit put a line before it: the copy with the same text around it wins over nearer ones
    assert.deepEqual(findHighlight(`New first line. ${text}`, mark), { start: 34, end: 39 });
    // the same text around it twice: the copy nearest to where it was
    const twice = 'Use a retry with care. Use a retry with care.';
    assert.deepEqual(findHighlight(twice, { ...mark, position: 30 }), { start: 29, end: 34 });
    assert.deepEqual(findHighlight(twice, { ...mark, position: 2 }), { start: 6, end: 11 });
    assert.equal(findHighlight('Nothing left here.', mark), null, 'gone after an edit');
    assert.equal(findHighlight(text, { ...mark, quote: '' }), null);
});

test('Highlights: the marks of one text come in order, and passages no longer there are left out', () => {
    const { highlightRanges } = render;
    const ranges = highlightRanges('alpha beta gamma delta', [
        { id: 3, quote: 'gamma', prefix: 'beta ', suffix: ' delta', position: 11, note: 'third' },
        { id: 1, quote: 'alpha', prefix: '', suffix: ' beta', position: 0, note: null },
        { id: 2, quote: 'omega', prefix: '', suffix: '', position: 6, note: null },
    ]);
    assert.deepEqual(ranges, [{ id: 1, start: 0, end: 5, note: null, kind: null, outdated: false },
        { id: 3, start: 11, end: 16, note: 'third', kind: null, outdated: false }]);
});

test('Highlights: a passage over a list and a table reads with one blank line between its parts', () => {
    const { readableQuote } = render;
    assert.equal(readableQuote('five tries.\nLog it.\n\n\n\nTry Wait\n\n\n1 200'), 'five tries.\nLog it.\n\nTry Wait\n\n1 200');
    assert.equal(readableQuote('a\n \n\t\nb'), 'a\n\nb');
    assert.equal(readableQuote('one\n\ntwo\nthree'), 'one\n\ntwo\nthree', 'single and double line breaks stay');
});

test('Highlights: the list says how many, for which words and in which workspace', () => {
    const { highlightStats } = render;
    assert.equal(highlightStats({ total: 1 }), '1 highlight');
    assert.equal(highlightStats({ total: 12, q: 'retry', workspace: 'alpha' }), '12 highlights for “retry” in alpha');
    assert.equal(highlightStats({ total: 0, q: 'x' }), '0 highlights for “x”');
});

test('Highlights: "Highlights" shows every workspace, and a workspace picked there shows its own', () => {
    assert.deepEqual(render.sidebarTarget({ view: 'prompts', starred: true }, { view: 'highlights', ws: '' }),
        { view: 'highlights', workspaceId: null, notebookId: null, starred: false });
    assert.deepEqual(render.sidebarTarget({ view: 'highlights', starred: false }, { view: 'prompts', ws: '7' }),
        { view: 'highlights', workspaceId: 7, notebookId: null, starred: false });
});

test('Highlights: a restore says how many highlights it added', () => {
    assert.equal(render.importSummary({ promptsImported: 1, notesImported: 0, promptsSkipped: 0, notesSkipped: 0,
        highlightsImported: 2, highlightsSkipped: 1 }), '1 prompt, 0 notes and 2 highlights added, 1 already present');
});

test('Recently deleted: each chat says when it was deleted and how long it stays', () => {
    const { deletedLine } = render;
    const now = new Date('2026-12-06T10:00:00Z');
    const item = (deletedAt, keepUntil, more = {}) => ({ deletedAt, keepUntil, starred: false, highlightCount: 0, ...more });
    assert.equal(deletedLine(item('2026-12-06T09:59:40Z', '2027-01-05T09:59:40Z'), now), 'Deleted just now · 30 days left');
    assert.equal(deletedLine(item('2026-12-06T09:15:00Z', '2027-01-05T09:15:00Z'), now),
        'Deleted 45 minutes ago · 30 days left');
    assert.equal(deletedLine(item('2026-12-06T09:00:00Z', '2027-01-05T09:00:00Z', { starred: true, highlightCount: 2 }),
        now), 'Deleted 1 hour ago · 30 days left · starred · 2 highlights');
    assert.equal(deletedLine(item('2026-12-06T07:00:00Z', '2027-01-05T07:00:00Z', { highlightCount: 1 }), now),
        'Deleted 3 hours ago · 30 days left · 1 highlight');
    assert.equal(deletedLine(item('2026-12-05T08:00:00Z', '2027-01-04T08:00:00Z'), now), 'Deleted yesterday · 29 days left');
    assert.equal(deletedLine(item('2026-11-08T10:00:00Z', '2026-12-08T10:00:00Z'), now), 'Deleted 28 days ago · 2 days left');
    assert.equal(deletedLine(item('2026-11-07T11:00:00Z', '2026-12-07T11:00:00Z'), now), 'Deleted 28 days ago · 1 day left');
    assert.equal(deletedLine(item('2026-11-06T12:00:00Z', '2026-12-06T12:00:00Z'), now),
        'Deleted 29 days ago · less than a day left');
});

test('Recently deleted: the list and the messages say what happened in plain words', () => {
    const { trashStats, deletedMessage, restoredMessage } = render;
    assert.equal(trashStats({ total: 1 }), '1 deleted chat');
    assert.equal(trashStats({ total: 12, q: 'retry' }), '12 deleted chats for “retry”');
    assert.equal(deletedMessage(1), 'Moved to Recently deleted');
    assert.equal(deletedMessage(3), 'Moved 3 chats to Recently deleted');
    const back = (merged, workspace = 'alpha') => ({ deletedId: 1, id: merged ? 9 : 1, workspaceId: 2, workspace, merged });
    assert.equal(restoredMessage({ restored: [back(false)], missing: [] }), 'Restored to alpha');
    assert.equal(restoredMessage({ restored: [back(true)], missing: [] }),
        'Restored to alpha: the same chat had been saved again, so they are one now');
    assert.equal(restoredMessage({ restored: [back(false), back(false, 'beta'), back(true)], missing: [] }),
        'Restored 3 chats');
    assert.equal(restoredMessage({ restored: [back(false), back(false)], missing: [7] }),
        'Restored 2 chats; 1 was no longer in Recently deleted');
    assert.equal(restoredMessage({ restored: [back(false)], missing: [7, 8] }),
        'Restored to alpha; 2 were no longer in Recently deleted');
    assert.equal(restoredMessage({ restored: [], missing: [7] }), 'That chat is no longer in Recently deleted');
    assert.equal(restoredMessage({ restored: [], missing: [7, 8] }), 'Those chats are no longer in Recently deleted');
});

test('Recently deleted: its entry shows the deleted chats of every workspace, without the starred filter', () => {
    assert.deepEqual(render.sidebarTarget({ view: 'prompts', starred: true }, { view: 'trash', ws: '' }),
        { view: 'trash', workspaceId: null, notebookId: null, starred: false });
    assert.deepEqual(render.sidebarTarget({ view: 'trash', starred: false }, { view: 'prompts', ws: '7' }),
        { view: 'prompts', workspaceId: 7, notebookId: null, starred: false });
});

test('Move: the message says where the chats went, and which stayed and why', () => {
    const { movedMessage } = render;
    const result = (fields = {}) => ({ workspace: 'beta', workspaceId: 2, moved: [], alreadyThere: [], duplicates: [],
        missing: [], ...fields });
    const went = (...ids) => ids.map(id => ({ id, from: 1 }));
    assert.equal(movedMessage(result({ moved: went(1) })), 'Moved to beta');
    assert.equal(movedMessage(result({ moved: went(1, 2, 3) })), 'Moved 3 chats to beta');
    assert.equal(movedMessage(result({ moved: went(1, 2), duplicates: [3] })),
        'Moved 2 chats to beta; 1 stayed where it was: beta already has the same question and answer');
    assert.equal(movedMessage(result({ moved: went(1), duplicates: [3, 4] })),
        'Moved to beta; 2 stayed where they were: beta already has the same questions and answers');
    assert.equal(movedMessage(result({ moved: went(1), alreadyThere: [2], missing: [3, 4] })),
        'Moved to beta; 1 was already there; 2 were deleted meanwhile');
    assert.equal(movedMessage(result({ alreadyThere: [1, 2] })), 'Already in beta');
    assert.equal(movedMessage(result({ alreadyThere: [1], missing: [2] })), 'Already in beta; 1 was deleted meanwhile');
    assert.equal(movedMessage(result({ duplicates: [1] })), 'Not moved: beta already has the same question and answer');
    assert.equal(movedMessage(result({ duplicates: [1, 2], alreadyThere: [3] })),
        'Not moved: beta already has the same questions and answers; 1 was already there');
    assert.equal(movedMessage(result({ missing: [1] })), 'That chat was deleted meanwhile');
    assert.equal(movedMessage(result({ missing: [1, 2] })), 'Those chats were deleted meanwhile');
});

test('Move: Undo says what went back', () => {
    const { movedBackMessage } = render;
    const result = (fields = {}) => ({ workspace: 'alpha', workspaceId: 1, moved: [], alreadyThere: [], duplicates: [],
        missing: [], ...fields });
    assert.equal(movedBackMessage([result({ moved: [{ id: 1, from: 2 }] })], 'beta'), 'Moved back');
    assert.equal(movedBackMessage([result({ moved: [{ id: 1, from: 2 }] }), result({ alreadyThere: [2] })], 'beta'),
        'Moved 2 chats back');
    assert.equal(movedBackMessage([result({ moved: [{ id: 1, from: 2 }], duplicates: [3], missing: [4] })], 'beta'),
        'Moved back; 1 stayed in beta: where it came from has the same question and answer now; 1 was deleted meanwhile');
    assert.equal(movedBackMessage([result({ duplicates: [3, 4] })], 'beta'),
        'Still in beta: where they came from has the same questions and answers now');
});

test('Move: the workspaces suggested are where the related answers are, not where the chats are now', () => {
    const { moveSuggestions } = render;
    const item = (workspaceId, workspace) => ({ id: workspaceId * 100, workspaceId, workspace });
    const related = [
        [item(1, 'default'), item(3, 'kafka-demo'), item(4, 'notes')],
        [item(4, 'notes'), item(3, 'kafka-demo'), item(1, 'default')],
        [item(5, 'web'), item(3, 'kafka-demo')],
    ];
    assert.deepEqual(moveSuggestions(related, new Set([1])),
        [{ id: 3, name: 'kafka-demo' }, { id: 4, name: 'notes' }, { id: 5, name: 'web' }]);
    assert.deepEqual(moveSuggestions(related, new Set([1, 3]), 1), [{ id: 4, name: 'notes' }]);
    assert.deepEqual(moveSuggestions([[item(1, 'default')], []], new Set([1])), []);
});

test('Move: a conversation goes whole by default; a session (a guess from the times) only when asked', () => {
    const { moveThreadChoice } = render;
    assert.equal(moveThreadChoice(null), null);
    assert.equal(moveThreadChoice({ kind: 'single', total: 1 }), null);
    assert.deepEqual(moveThreadChoice({ kind: 'conversation', total: 500 }),
        { whole: true, label: 'The whole conversation (500 questions)' });
    assert.deepEqual(moveThreadChoice({ kind: 'session', total: 3 }),
        { whole: false, label: 'The same session (3 questions saved less than an hour apart)' });
});

test('Compare: a changed word is marked on each side, a repeated one is not', () => {
    const { compareTexts } = render;
    const same = compareTexts('The cat sat on the mat.', 'The cat sat on the mat.');
    assert.deepEqual([same.a, same.b, same.same, same.complete], [[], [], 1, true]);
    const changed = compareTexts('The cat sat on the mat.', 'The dog sat on the mat.');
    assert.deepEqual([changed.a, changed.b], [[[4, 7]], [[4, 7]]]);
    assert.equal(changed.same, 12 / 14);
    assert.deepEqual(changed.words, { a: 6, b: 6 });
    assert.equal(changed.complete, true);
});

test('Compare: added words are one mark with the spaces between them, never the spaces around them', () => {
    const { compareTexts } = render;
    const added = compareTexts('Use a retry.', 'Use a retry with backoff.');
    assert.deepEqual([added.a, added.b], [[], [[12, 24]]]);
    const runs = compareTexts('one two three four', 'uno dos three cuatro');
    assert.deepEqual([runs.a, runs.b], [[[0, 7], [14, 18]], [[0, 7], [14, 20]]]);
    const removed = compareTexts('Hello, world', 'Hello world');
    assert.deepEqual([removed.a, removed.b], [[[5, 6]], []]);
    const joined = compareTexts('blue blue', 'red blue cat red red green');
    assert.deepEqual([joined.a, joined.b], [[[5, 9]], [[0, 3], [9, 26]]]);
});

test('Compare: white space and line breaks are not differences', () => {
    const { compareTexts } = render;
    const spaced = compareTexts('a  b\nc', 'a b c');
    assert.deepEqual([spaced.a, spaced.b, spaced.same], [[], [], 1]);
    const empty = compareTexts('', '  ');
    assert.deepEqual([empty.a, empty.b, empty.same, empty.complete], [[], [], 1, true]);
    const one = compareTexts('', 'Only here');
    assert.deepEqual([one.a, one.b, one.same], [[], [[0, 9]], 0]);
});

test('Compare: Chinese and Japanese compare letter by letter; an emoji is one mark, never half of one', () => {
    const { compareTexts } = render;
    const cjk = compareTexts('我喜欢猫', '我喜欢狗');
    assert.deepEqual([cjk.a, cjk.b], [[[3, 4]], [[3, 4]]]);
    const emoji = compareTexts('I like 🐱 a lot', 'I like 🐶 a lot');
    assert.deepEqual([emoji.a, emoji.b], [[[7, 9]], [[7, 9]]]);
});

test('Compare: the fewest differences, checked against every pair of a few thousand small texts', () => {
    const { compareTexts } = render;
    let seed = 7;
    const random = () => (seed = (seed * 1103515245 + 12345) % 2147483648) / 2147483648;
    const words = ['a', 'b', 'c', 'd', 'e'];
    const sentence = () => Array.from({ length: Math.floor(random() * 25) }, () => words[Math.floor(random() * 5)]);
    const lcs = (x, y) => {
        const row = new Array(y.length + 1).fill(0);
        for (let i = 1; i <= x.length; i++) {
            let diagonal = 0;
            for (let j = 1; j <= y.length; j++) {
                const up = row[j];
                row[j] = x[i - 1] === y[j - 1] ? diagonal + 1 : Math.max(row[j], row[j - 1]);
                diagonal = up;
            }
        }
        return row[y.length];
    };
    // the words a text keeps outside its marks, in order
    const kept = (text, ranges) => {
        let out = text;
        for (const [start, end] of [...ranges].reverse()) out = out.slice(0, start) + ' ' + out.slice(end);
        return out.split(/\s+/).filter(Boolean);
    };
    for (let i = 0; i < 3000; i++) {
        const x = sentence();
        const y = sentence();
        const result = compareTexts(x.join(' '), y.join(' '));
        assert.equal(result.complete, true);
        const shared = lcs(x, y);
        assert.equal(Math.round(result.same * (x.length + y.length) / 2), x.length + y.length ? shared : 0,
            `${x.join(' ')} | ${y.join(' ')}`);
        assert.deepEqual(kept(x.join(' '), result.a), kept(y.join(' '), result.b), `${x.join(' ')} | ${y.join(' ')}`);
        assert.equal(kept(x.join(' '), result.a).length, shared);
    }
});

test('Compare: texts too long, or with too many differences to finish in time, are not marked at all', () => {
    const { compareTexts, compareView } = render;
    const a = Array.from({ length: 400 }, (_, i) => `alpha${i}`).join(' ');
    const b = Array.from({ length: 400 }, (_, i) => `beta${i}`).join(' ') + ' alpha3';
    const slow = compareTexts(a, b, { budget: 1000 });
    assert.deepEqual([slow.a, slow.b, slow.same, slow.complete, slow.tooLong], [[], [], null, false, false]);
    assert.equal(compareView(slow).summary, 'Too many differences to mark word by word');
    assert.equal(compareTexts(a, b).complete, true);
    const long = compareTexts('a '.repeat(200_001), 'a '.repeat(200_000) + 'b');
    assert.deepEqual([long.a, long.b, long.same, long.complete, long.tooLong], [[], [], null, false, true]);
    assert.equal(compareView(long).summary, 'Too long to mark word by word');
});

test('Compare: the line above the answers, and whether the differences are marked from the start', () => {
    const { compareView } = render;
    assert.deepEqual(compareView({ same: 1, complete: true }),
        { summary: 'Word for word the same', mark: false, canMark: false });
    assert.deepEqual(compareView({ same: 12 / 14, complete: true }),
        { summary: '86% of the words are the same', mark: true, canMark: true });
    assert.deepEqual(compareView({ same: 0.996, complete: true }),
        { summary: '99% of the words are the same', mark: true, canMark: true });
    assert.deepEqual(compareView({ same: 0.1, complete: true }),
        { summary: '10% of the words are the same', mark: false, canMark: true });
    assert.deepEqual(compareView({ same: 0.004, complete: true }),
        { summary: '1% of the words are the same', mark: false, canMark: true });
    assert.deepEqual(compareView({ same: 0, complete: true }),
        { summary: 'No words in common', mark: false, canMark: false });
    assert.deepEqual(compareView({ same: null, complete: false, tooLong: false }),
        { summary: 'Too many differences to mark word by word', mark: false, canMark: false });
    assert.deepEqual(compareView({ same: null, complete: false, tooLong: true }),
        { summary: 'Too long to mark word by word', mark: false, canMark: false });
});

test('Compare: how often a question was asked, and by which models', () => {
    const { askedLine } = render;
    const answer = model => ({ id: 1, model });
    assert.equal(askedLine({ total: 1, answers: [answer('gpt-5')] }), null);
    assert.equal(askedLine(null), null);
    assert.equal(askedLine({ total: 2, answers: [answer('gpt-5'), answer('gpt-5')] }), 'Asked twice');
    assert.equal(askedLine({ total: 3, answers: [answer('gpt-5'), answer(null), answer('claude-opus-5-5')] }),
        'Asked 3 times · gpt-5, claude-opus-5-5');
    assert.equal(askedLine({ total: 1200, answers: ['m1', 'm2', 'm1', 'm3', 'm4', 'm5'].map(answer) }),
        'Asked 1,200 times · m1, m2, m3 and 2 more');
});

// ---------------------------------------------------------------- what's inside
test("What's inside: the card's line names the code, the media and the highlights", () => {
    const { insideItems } = render;
    assert.deepEqual(insideItems({ codeBlocks: 3, languages: ['python', 'sql'], images: 2, videos: 1, audio: 1,
        highlights: 1 }), [
        { kind: 'code', text: '3 code blocks · Python, SQL' },
        { kind: 'image', text: '2 images' },
        { kind: 'video', text: '1 video' },
        { kind: 'audio', text: '1 audio clip' },
        { kind: 'highlight', text: '1 highlight' },
    ]);
    assert.deepEqual(insideItems({ codeBlocks: 1, languages: [], images: 0, videos: 0, audio: 2, highlights: 0 }),
        [{ kind: 'code', text: '1 code block' }, { kind: 'audio', text: '2 audio clips' }]);
    assert.deepEqual(insideItems({ codeBlocks: 0, languages: [], images: 0, videos: 0, audio: 0, highlights: 0 }), []);
    assert.deepEqual(insideItems(null), []);
    assert.deepEqual(insideItems(undefined), []);
    // a language the app has no name for keeps its own, capitalised
    assert.equal(insideItems({ codeBlocks: 2, languages: ['zig', 'csharp'] })[0].text, '2 code blocks · Zig, C#');
    assert.equal(insideItems({ images: 1200 })[0].text, '1,200 images');
});

test("What's inside: the filter offers the kinds the chats hold, and keeps a picked one", () => {
    const { containsChoices } = render;
    const counts = { code: 412, image: 3, video: 0, audio: 0, highlight: 7 };
    assert.deepEqual(containsChoices(counts, []), [
        { kind: 'code', label: 'Code', count: 412, on: false },
        { kind: 'image', label: 'Images', count: 3, on: false },
        { kind: 'highlight', label: 'Highlights', count: 7, on: false },
    ]);
    assert.deepEqual(containsChoices(counts, ['video', 'code']).map(c => [c.kind, c.on]),
        [['code', true], ['image', false], ['video', true], ['highlight', false]]);
    assert.deepEqual(containsChoices(null, []), []);
    assert.deepEqual(containsChoices(null, ['audio']), [{ kind: 'audio', label: 'Audio', count: 0, on: true }]);
});

test("What's inside: picked kinds stay in the filters' order, once each, whatever the address says", () => {
    const { toggleContains, parseContains } = render;
    assert.deepEqual(toggleContains([], 'image'), ['image']);
    assert.deepEqual(toggleContains(['image'], 'code'), ['code', 'image']);
    assert.deepEqual(toggleContains(['code', 'image'], 'code'), ['image']);
    assert.deepEqual(toggleContains(['highlight'], 'video'), ['video', 'highlight']);
    assert.deepEqual(parseContains('image,code,pdf,code'), ['code', 'image']);
    assert.deepEqual(parseContains(''), []);
    assert.deepEqual(parseContains(null), []);
});

test("What's inside: a question shows a stored file as a short mark, not its address", () => {
    const { promptPreviewHtml } = render;
    const sha = 'a'.repeat(64);
    const html = promptPreviewHtml(`Why? ![checkout error](/api/attachments/${sha}/checkout-error.png) <b>`);
    assert.ok(html.startsWith('Why? <span class="prompt-media">'), html);
    assert.ok(html.includes('image-icon'));
    assert.ok(html.endsWith('checkout error</span> &lt;b&gt;'), html);
    assert.ok(!html.includes('/api/attachments/'));
    // without words, what it is; angle brackets, a title and upper-case ids as markdown.js allows them
    assert.ok(promptPreviewHtml(`![](/api/attachments/${sha}/memo.m4a)`).includes('audio-icon'));
    assert.ok(promptPreviewHtml(`![](/api/attachments/${sha}/memo.m4a)`).endsWith('audio clip</span>'));
    assert.ok(promptPreviewHtml(`![ ](</api/attachments/${sha.toUpperCase()}/talk.webm> "Talk")`).endsWith('video</span>'));
    assert.equal((promptPreviewHtml(`![a](/api/attachments/${sha}) and ![b](/api/attachments/${sha}/b.gif)`)
        .match(/prompt-media/g) ?? []).length, 2);
    // a picture on the web, a link to a stored file and an address with more after it stay as typed
    assert.equal(promptPreviewHtml('![logo](https://example.com/a.png)'), '![logo](https://example.com/a.png)');
    assert.equal(promptPreviewHtml(`[clip](/api/attachments/${sha}/c.mp4)`), `[clip](/api/attachments/${sha}/c.mp4)`);
    assert.ok(promptPreviewHtml(`![x](/api/attachments/${sha}/x.png#top)`).includes('/api/attachments/'));
    // cut short by the list's preview
    assert.equal(promptPreviewHtml(`Look ![screen](/api/attachments/${sha.slice(0, 20)}…`).replace(/<svg.*?<\/svg>/, ''),
        'Look <span class="prompt-media">screen</span>…');
    assert.equal(promptPreviewHtml(''), '');
});

async function testAsync(name, fn) {
    await fn();
    passed++;
    console.log(`ok - ${name}`);
}

test('Select all: a whole page selected offers every result of the search', () => {
    const { selectAllLine } = render;
    // nothing to offer: part of the page, a list that fits on one page, nothing found
    assert.equal(selectAllLine({ onPage: 20, total: 3412, selected: 19, all: null }), null);
    assert.equal(selectAllLine({ onPage: 7, total: 7, selected: 7, all: null }), null);
    assert.equal(selectAllLine({ onPage: 0, total: 0, selected: 0, all: null }), null);
    assert.deepEqual(selectAllLine({ onPage: 20, total: 3412, selected: 20, all: null }),
        { text: 'All 20 on this page are selected.', action: 'Select all 3,412 results' });
    assert.deepEqual(selectAllLine({ onPage: 1, total: 21, selected: 1, all: null }),
        { text: 'The one on this page is selected.', action: 'Select all 21 results' });
    // more than one round can take: the first ones, and the line says so
    assert.deepEqual(selectAllLine({ onPage: 20, total: 30412, selected: 20, all: null }),
        { text: 'All 20 on this page are selected.', action: 'Select the first 10,000 results' });
    assert.deepEqual(selectAllLine({ onPage: 20, total: 10000, selected: 20, all: null }),
        { text: 'All 20 on this page are selected.', action: 'Select all 10,000 results' });
});

test('Select all: once taken, the line says how many are selected and offers to clear it', () => {
    const { selectAllLine } = render;
    const all = { total: 3412, found: 3412 };
    assert.deepEqual(selectAllLine({ onPage: 20, total: 3412, selected: 3412, all }),
        { text: 'All 3,412 results are selected.', action: 'Clear selection' });
    // one left out by hand, or a chat saved since
    assert.deepEqual(selectAllLine({ onPage: 20, total: 3412, selected: 3411, all }),
        { text: '3,411 of 3,412 results are selected.', action: 'Clear selection' });
    assert.deepEqual(selectAllLine({ onPage: 20, total: 3413, selected: 3412, all }),
        { text: '3,412 of 3,413 results are selected.', action: 'Clear selection' });
    assert.deepEqual(selectAllLine({ onPage: 20, total: 3412, selected: 1, all }),
        { text: '1 of 3,412 results is selected.', action: 'Clear selection' });
    const first = { total: 30412, found: 10000 };
    assert.deepEqual(selectAllLine({ onPage: 20, total: 30412, selected: 10000, all: first }),
        { text: 'The first 10,000 of 30,412 results are selected.', action: 'Clear selection' });
    assert.deepEqual(selectAllLine({ onPage: 20, total: 30412, selected: 9999, all: first }),
        { text: '9,999 of 30,412 results are selected.', action: 'Clear selection' });
    // whatever the page shows meanwhile (a later page, or one card unticked there)
    assert.deepEqual(selectAllLine({ onPage: 12, total: 3412, selected: 3412, all }),
        { text: 'All 3,412 results are selected.', action: 'Clear selection' });
});

test('Select all: the selection outlives a page change, not a new search', () => {
    const { selectionKey } = render;
    const search = { q: 'kafka', mode: 'fulltext', workspaceId: 3, tags: ['ops'], page: 0, size: 20 };
    assert.equal(selectionKey({ ...search, page: 7 }), selectionKey(search));
    assert.notEqual(selectionKey({ ...search, q: 'kafka retry' }), selectionKey(search));
    assert.notEqual(selectionKey({ ...search, tags: ['ops', 'prod'] }), selectionKey(search));
    assert.notEqual(selectionKey({ ...search, sort: 'oldest' }), selectionKey(search));
    assert.notEqual(selectionKey({ ...search, workspaceId: undefined }), selectionKey(search));
});

test('Select all: deleting them keeps the starred ones unless told otherwise', () => {
    const { deleteAllPlan } = render;
    const ids = [1, 2, 3, 4, 5];
    const starred = new Set([2, 5, 99]);
    assert.deepEqual(deleteAllPlan(ids, starred, true),
        { ids: [1, 3, 4], kept: 2, label: 'Delete 3 chats' });
    assert.deepEqual(deleteAllPlan(ids, starred, false),
        { ids: [1, 2, 3, 4, 5], kept: 0, label: 'Delete 5 chats' });
    assert.deepEqual(deleteAllPlan([7, 2], starred, true), { ids: [7], kept: 1, label: 'Delete 1 chat' });
    assert.deepEqual(deleteAllPlan([2, 5], starred, true), { ids: [], kept: 2, label: 'Delete 0 chats' });
    assert.deepEqual(deleteAllPlan(Array.from({ length: 3400 }, (_, i) => i + 100), starred, true).label,
        'Delete 3,400 chats');
});

await testAsync('Select all: big actions go in rounds, one after another, and stop at the first failure', async () => {
    const { inChunks } = render;
    const calls = [];
    const progress = [];
    const ok = await inChunks([1, 2, 3, 4, 5, 6, 7], 3, async chunk => {
        calls.push(chunk);
        return chunk.length * 10;
    }, (done, total) => progress.push(`${done}/${total}`));
    assert.deepEqual(calls, [[1, 2, 3], [4, 5, 6], [7]]);
    assert.deepEqual(ok, { results: [30, 30, 10], error: null, done: 7 });
    assert.deepEqual(progress, ['3/7', '6/7', '7/7']);

    let running = 0;
    let most = 0;
    const failed = await inChunks([1, 2, 3, 4, 5], 2, async chunk => {
        most = Math.max(most, ++running);
        await new Promise(r => setTimeout(r, 5));
        running--;
        if (chunk[0] === 3) throw new Error('database unavailable');
        return chunk;
    });
    assert.equal(most, 1);
    assert.deepEqual(failed.results, [[1, 2]]);
    assert.equal(failed.error.message, 'database unavailable');
    assert.equal(failed.done, 2);
    assert.deepEqual(await inChunks([], 3, async () => assert.fail('nothing to do')), { results: [], error: null, done: 0 });
});

test('Select all: the answers of several rounds read as one', () => {
    const { mergeResults } = render;
    const moves = [
        { workspaceId: 4, workspace: 'beta', moved: [{ id: 1, from: 2 }], alreadyThere: [5], duplicates: [], missing: [] },
        { workspaceId: 4, workspace: 'beta', moved: [{ id: 7, from: 3 }], alreadyThere: [], duplicates: [8], missing: [9] },
    ];
    assert.deepEqual(mergeResults(moves, ['moved', 'alreadyThere', 'duplicates', 'missing']), {
        workspaceId: 4, workspace: 'beta', moved: [{ id: 1, from: 2 }, { id: 7, from: 3 }], alreadyThere: [5],
        duplicates: [8], missing: [9],
    });
    const restores = [{ restored: [{ id: 1 }], missing: [] }, { restored: [], missing: [4] }];
    assert.deepEqual(mergeResults(restores, ['restored', 'missing']), { restored: [{ id: 1 }], missing: [4] });
    assert.deepEqual(mergeResults([], ['restored', 'missing']), { restored: [], missing: [] });
});

const RECAP = {
    year: 2026, workspaceId: null, total: 4312, previousYearTotal: 1203, previousYear: 2025, nextYear: null,
    activeDays: 211, longestStreak: { days: 23, from: '2026-03-03', to: '2026-03-25' },
    busiestDay: { date: '2026-10-14', count: 87 },
    months: [120, 200, 412, 300, 280, 260, 390, 410, 380, 612, 560, 378],
    weekdays: [600, 820, 700, 650, 600, 500, 442],
    hours: [10, 5, 2, 0, 0, 0, 0, 20, 90, 300, 320, 310, 200, 280, 330, 310, 290, 260, 200, 180, 210, 260, 400, 135],
    tools: [{ name: 'claude-code-mcp', count: 2100 }, { name: 'chrome-extension', count: 1500 },
        { name: 'copilot-mcp', count: 712 }],
    models: [{ name: 'claude-opus-5-5', count: 1900 }, { name: 'gpt-5', count: 1500 }, { name: 'gemini-3-pro', count: 600 },
        { name: 'gpt-5-mini', count: 200 }, { name: 'claude-haiku-5-5', count: 100 }],
    modelCount: 8,
    workspaces: [{ id: 3, name: 'acme-billing', count: 3000 }, { id: 5, name: 'side-project', count: 1312 }],
    workspaceCount: 2,
    topics: [{ name: 'kafka', count: 300 }, { name: 'java', count: 250 }, { name: 'spring', count: 120 },
        { name: 'sql', count: 90 }, { name: 'docker', count: 40 }],
    code: { blocks: 1234, languages: [{ name: 'java', count: 500 }, { name: 'python', count: 300 },
        { name: 'sql', count: 200 }, { name: 'shell', count: 100 }, { name: 'yaml', count: 34 }], languageCount: 18 },
    starred: 45, highlights: 30,
    first: { id: 17, prompt: 'Where do I start with the billing service?', createdAt: '2026-01-02T02:30:00Z' },
    mostAsked: { id: 99, prompt: 'How do I retry a failed Kafka consumer?', times: 7 },
};

test('Your year: January still looks back at the year before', () => {
    const { recapYear } = render;
    assert.equal(recapYear(new Date(2027, 0, 5)), 2026);
    assert.equal(recapYear(new Date(2027, 0, 31, 23, 59)), 2026);
    assert.equal(recapYear(new Date(2027, 1, 1)), 2027);
    assert.equal(recapYear(new Date(2026, 11, 6)), 2026);
});

test('Your year: the change on the year before, in words', () => {
    const { recapChange } = render;
    assert.equal(recapChange(4312, 1203, 2026), '3.6 times as many as in 2025');
    assert.equal(recapChange(2000, 1000, 2026), '2 times as many as in 2025');
    assert.equal(recapChange(1300, 1000, 2026), '30% more than in 2025');
    assert.equal(recapChange(700, 1000, 2026), '30% fewer than in 2025');
    assert.equal(recapChange(1002, 1000, 2026), 'as many as in 2025');
    assert.equal(recapChange(0, 10, 2026), '100% fewer than in 2025');
    assert.equal(recapChange(5, 0, 2026), '');
});

test('Your year: the peak is the first of the highest, bars grow from zero and a small one still shows', () => {
    const { recapPeak, barShare, hourText } = render;
    assert.equal(recapPeak([0, 3, 5, 5, 1]), 2);
    assert.equal(recapPeak([0, 0, 0]), -1);
    assert.equal(recapPeak([]), -1);
    assert.equal(barShare(0, 10), 0);
    assert.equal(barShare(10, 10), 100);
    assert.equal(barShare(5, 10), 50);
    assert.equal(barShare(1, 1000), 2);
    assert.equal(barShare(0, 0), 0);
    assert.deepEqual([0, 9, 12, 22].map(hourText), ['12:00 AM', '9:00 AM', '12:00 PM', '10:00 PM']);
});

test('Your year: the days it has had so far', () => {
    const { daysSoFar } = render;
    const today = new Date(2026, 11, 6, 10, 15);
    assert.deepEqual(daysSoFar(2026, today), { days: 340, soFar: true });
    assert.deepEqual(daysSoFar(2026, new Date(2026, 0, 1)), { days: 1, soFar: true });
    assert.deepEqual(daysSoFar(2025, today), { days: 365, soFar: false });
    assert.deepEqual(daysSoFar(2024, today), { days: 366, soFar: false });
    assert.deepEqual(daysSoFar(2027, today), { days: 365, soFar: false });
});

test('Your year: every number opens the chats behind it', () => {
    const { recapSearch } = render;
    const all = { view: 'prompts', workspaceId: null };
    const year = { from: '2026-01-01', to: '2026-12-31' };
    assert.deepEqual(recapSearch(RECAP, { month: 2 }), { ...all, from: '2026-03-01', to: '2026-03-31' });
    assert.deepEqual(recapSearch({ year: 2028, workspaceId: null }, { month: 1 }),
        { ...all, from: '2028-02-01', to: '2028-02-29' });
    assert.deepEqual(recapSearch(RECAP, { month: 11 }), { ...all, from: '2026-12-01', to: '2026-12-31' });
    assert.deepEqual(recapSearch(RECAP, { day: '2026-10-14' }), { ...all, from: '2026-10-14', to: '2026-10-14' });
    assert.deepEqual(recapSearch(RECAP, { from: '2026-03-03', to: '2026-03-25' }),
        { ...all, from: '2026-03-03', to: '2026-03-25' });
    assert.deepEqual(recapSearch(RECAP, { workspaceId: 5 }), { ...all, ...year, workspaceId: 5 });
    assert.deepEqual(recapSearch(RECAP, { model: 'gpt-5' }), { ...all, ...year, model: 'gpt-5' });
    assert.deepEqual(recapSearch(RECAP, { source: 'copilot-mcp' }), { ...all, ...year, source: 'copilot-mcp' });
    assert.deepEqual(recapSearch(RECAP, { tag: 'kafka' }), { ...all, ...year, tags: ['kafka'] });
    assert.deepEqual(recapSearch(RECAP, { starred: true }), { ...all, ...year, starred: true });
    // one workspace's recap keeps to that workspace
    assert.deepEqual(recapSearch({ ...RECAP, workspaceId: 3 }, { month: 0 }),
        { view: 'prompts', workspaceId: 3, from: '2026-01-01', to: '2026-01-31' });
});

test('Your year: the summary to copy, without the questions or the workspace names', () => {
    const { recapSummary } = render;
    const text = recapSummary(RECAP);
    assert.equal(text, [
        'My 2026 in AI chats',
        '4,312 chats on 211 days, 3.6 times as many as in 2025',
        'Longest run: 23 days in a row, March 3 to March 25',
        'Busiest day: Wednesday, October 14, 2026 (87 chats)',
        'Busiest month: October (612 chats)',
        'Most chats around 10:00 PM, and on Tuesdays',
        'AI tools: Claude Code (2,100), Chrome Extension (1,500), GitHub Copilot (712)',
        'Models: claude-opus-5-5 (1,900), gpt-5 (1,500), gemini-3-pro (600), gpt-5-mini (200), claude-haiku-5-5 (100), and 3 more',
        'Topics: kafka, java, spring, sql, docker',
        'Code: 1,234 code blocks in 18 languages, most in Java, Python and SQL',
        'Starred 45 chats and made 30 highlights',
        'Counted on my PC by PromptBackup',
    ].join('\n'));
    for (const secret of ['billing', 'acme', 'side-project', 'retry']) assert.ok(!text.includes(secret), secret);
    // a quieter year: no run of days, nothing to compare, one tool, no code, stars or highlights
    const quiet = recapSummary({ ...RECAP, total: 1, previousYearTotal: 0, activeDays: 1,
        longestStreak: { days: 1, from: '2026-05-01', to: '2026-05-01' }, busiestDay: { date: '2026-05-01', count: 1 },
        months: [0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0], weekdays: [0, 0, 0, 0, 1, 0, 0],
        hours: Array.from({ length: 24 }, (_, h) => (h === 9 ? 1 : 0)), tools: [{ name: 'manual', count: 1 }],
        models: [], modelCount: 0, topics: [], code: { blocks: 0, languages: [], languageCount: 0 }, starred: 0,
        highlights: 1 });
    assert.equal(quiet, [
        'My 2026 in AI chats',
        '1 chat on 1 day',
        'Busiest day: Friday, May 1, 2026 (1 chat)',
        'Busiest month: May (1 chat)',
        'Most chats around 9:00 AM, and on Fridays',
        'AI tools: Unnamed tool (1)',
        'Made 1 highlight',
        'Counted on my PC by PromptBackup',
    ].join('\n'));
});

test('Your year as a picture: every day of the year in its week, on its weekday, as bright as its chats', () => {
    const { yearCells } = render;
    const days = Array(365).fill(0);
    days[0] = 3; // Thursday 1 January 2026
    days[3] = 87; // Sunday 4 January: the busiest day
    days[4] = 44; // Monday 5 January
    days[364] = 1; // Thursday 31 December
    const year = yearCells(2026, days, 1, '2026-12-08');
    assert.equal(year.columns, 53);
    assert.equal(year.cells.length, 365);
    const at = (cells, date) => cells.find(cell => cell.date === date);
    assert.deepEqual(at(year.cells, '2026-01-01'),
        { date: '2026-01-01', count: 3, col: 0, row: 3, level: 2, future: false });
    assert.deepEqual(at(year.cells, '2026-01-04'),
        { date: '2026-01-04', count: 87, col: 0, row: 6, level: 4, future: false });
    assert.deepEqual(at(year.cells, '2026-01-05'),
        { date: '2026-01-05', count: 44, col: 1, row: 0, level: 3, future: false });
    assert.deepEqual(at(year.cells, '2026-12-31'),
        { date: '2026-12-31', count: 1, col: 52, row: 3, level: 1, future: true });
    // the days still to come this year are not over yet
    assert.equal(at(year.cells, '2026-12-08').future, false);
    assert.equal(at(year.cells, '2026-12-09').future, true);
    assert.ok(yearCells(2025, Array(365).fill(0), 1, '2026-12-08').cells.every(cell => !cell.future));
    // a month's name stands over the first week that starts in it
    assert.deepEqual(year.months, ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
        .map((name, m) => ({ name, col: [1, 5, 9, 14, 18, 22, 27, 31, 36, 40, 44, 49][m] })));
    // where weeks start on Sunday
    const sunday = yearCells(2026, days, 7, null);
    assert.deepEqual(at(sunday.cells, '2026-01-01'),
        { date: '2026-01-01', count: 3, col: 0, row: 4, level: 2, future: false });
    assert.deepEqual(at(sunday.cells, '2026-01-04'),
        { date: '2026-01-04', count: 87, col: 1, row: 0, level: 4, future: false });
    assert.equal(sunday.months[1].col, 5); // Sunday 1 February starts a week
    // a leap year has its 29 February; one that starts on a Sunday needs a 54th week
    const leap = yearCells(2028, Array(366).fill(0), 1, null);
    assert.equal(leap.cells.length, 366);
    assert.deepEqual(at(leap.cells, '2028-02-29'),
        { date: '2028-02-29', count: 0, col: 9, row: 1, level: 0, future: false });
    assert.deepEqual(at(leap.cells, '2028-12-31'),
        { date: '2028-12-31', count: 0, col: 52, row: 6, level: 0, future: false });
    assert.equal(yearCells(2040, Array(366).fill(0), 1, null).columns, 54);
});

test('Your year as a picture: one very busy day does not dim the rest of the year', () => {
    const { yearCells } = render;
    const days = Array(365).fill(0);
    for (let i = 0; i < 100; i++) days[i] = (i % 8) + 1;
    days[150] = 200;
    const cells = yearCells(2026, days).cells;
    const level = count => cells.find(cell => cell.count === count).level;
    // shaded by quarters of the year's days with chats, not by the busiest day alone
    assert.deepEqual([1, 2, 3, 4, 5, 6, 7, 8, 200].map(level), [1, 1, 2, 2, 3, 3, 4, 4, 4]);
    assert.equal(level(0), 0);
    // a year of one chat a day is evenly light, as the calendar paints a month of single chats
    assert.ok(yearCells(2026, Array(365).fill(1)).cells.every(cell => cell.level === 1));
});

test('Your year as a picture: what it says, without the questions or the workspace names', () => {
    const { recapPicture } = render;
    const picture = recapPicture(RECAP);
    assert.deepEqual(picture, {
        year: 2026,
        title: 'My 2026 in AI chats',
        total: '4,312',
        unit: 'chats on 211 days',
        change: '3.6 times as many as in 2025',
        facts: [
            { value: '23 days', label: 'in a row', text: 'Longest run: 23 days in a row' },
            { value: 'October', label: 'busiest month', text: 'Busiest month: October' },
            { value: '10 PM', label: 'busiest hour', text: 'Busiest hour: 10 PM' },
        ],
        tools: [
            { name: 'Claude Code', count: '2,100', share: 100 },
            { name: 'Chrome Extension', count: '1,500', share: 71 },
            { name: 'GitHub Copilot', count: '712', share: 34 },
        ],
        topics: ['kafka', 'java', 'spring', 'sql', 'docker'],
        credit: 'Counted on my PC by PromptBackup',
    });
    const words = JSON.stringify(picture);
    for (const secret of ['billing', 'acme', 'side-project', 'retry', 'Where do I start', 'claude-opus']) {
        assert.ok(!words.includes(secret), secret);
    }
    // the topics stay off the picture when asked
    assert.deepEqual(recapPicture(RECAP, { topics: false }).topics, []);
    // four AI tools at most, five topics at most
    const many = recapPicture({ ...RECAP,
        tools: ['a', 'b', 'c', 'd', 'e', 'f'].map((name, i) => ({ name, count: 60 - i })),
        topics: Array.from({ length: 10 }, (_, i) => ({ name: `topic${i}`, count: 10 - i })) });
    assert.deepEqual(many.tools.map(tool => tool.name), ['A', 'B', 'C', 'D']); // named as the recap names them
    assert.deepEqual(many.topics, ['topic0', 'topic1', 'topic2', 'topic3', 'topic4']);
    // a quieter year: no run of days and nothing to compare: the day of the week takes the run's place
    const quiet = recapPicture({ ...RECAP, total: 1, previousYearTotal: 0, activeDays: 1,
        longestStreak: { days: 1, from: '2026-05-01', to: '2026-05-01' }, busiestDay: { date: '2026-05-01', count: 1 },
        months: [0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0], weekdays: [0, 0, 0, 0, 1, 0, 0],
        hours: Array.from({ length: 24 }, (_, h) => (h === 9 ? 1 : 0)), tools: [{ name: 'manual', count: 1 }],
        topics: [] });
    assert.equal(quiet.unit, 'chat on 1 day');
    assert.equal(quiet.change, '');
    assert.deepEqual(quiet.facts.map(fact => fact.text),
        ['Busiest month: May', 'Busiest hour: 9 AM', 'Busiest day of the week: Friday']);
    assert.deepEqual(quiet.tools, [{ name: 'Unnamed tool', count: '1', share: 100 }]);
    assert.deepEqual(quiet.topics, []);
});

test('Your year as a picture: the words a screen reader hears and a paste without pictures gets', () => {
    const { recapPicture, recapPictureText, recapPictureAlt, recapPictureName } = render;
    const picture = recapPicture(RECAP);
    assert.equal(recapPictureText(picture), [
        'My 2026 in AI chats',
        '4,312 chats on 211 days, 3.6 times as many as in 2025',
        'Longest run: 23 days in a row',
        'Busiest month: October',
        'Busiest hour: 10 PM',
        'AI tools: Claude Code (2,100), Chrome Extension (1,500), GitHub Copilot (712)',
        'Topics: kafka, java, spring, sql, docker',
        'Counted on my PC by PromptBackup',
    ].join('\n'));
    assert.equal(recapPictureAlt(picture), 'My 2026 in AI chats, with a square for every day of the year: '
        + 'the brighter, the more chats. 4,312 chats on 211 days, 3.6 times as many as in 2025. '
        + 'Longest run: 23 days in a row. Busiest month: October. Busiest hour: 10 PM. '
        + 'AI tools: Claude Code (2,100), Chrome Extension (1,500), GitHub Copilot (712). '
        + 'Topics: kafka, java, spring, sql, docker. Counted on my PC by PromptBackup.');
    // what the picture leaves out, its words leave out too
    const without = recapPicture(RECAP, { topics: false });
    assert.ok(!recapPictureText(without).includes('kafka'));
    assert.ok(!recapPictureAlt(without).includes('Topics'));
    assert.equal(recapPictureName(2026), 'my-2026-in-ai-chats.png');
});

test('Your year as a picture: a name too long for its place is cut short, with an ellipsis', () => {
    const { fitText } = render;
    const measure = text => text.length * 10;
    assert.equal(fitText('Claude', 100, measure), 'Claude');
    assert.equal(fitText('Chrome Extension', 100, measure), 'Chrome Ex…');
    assert.equal(fitText('Chrome  Extension', 90, measure), 'Chrome…');
    assert.equal(fitText('Kubernetes', 5, measure), '…');
});

test('Your year as a picture: wired up: shown before it is saved or copied, topics left out on request', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(app, /const picture = button\('Make a picture', 'btn btn-outline', \(\) => openRecapPicture\(\)/);
    assert.match(app, /\.\.\.\(recap\.total \? \[copy, picture\] : \[\]\)/, 'a year without chats has no picture');
    const start = app.indexOf('async function openRecapPicture(');
    assert.ok(start > 0);
    const open = app.slice(start, app.indexOf('\n}\n', start));
    assert.match(open, /recapView\.data/, 'the year and the workspace on screen');
    assert.match(open, /name="recap-topics"/, 'a choice to leave the topics out');
    assert.match(open, /focus: 'picture'/, 'Back goes to the year, on the button that made the picture');
    assert.match(app, /async function openRecap\([\s\S]{0,2400}?if \(focus === 'picture'\) picture\.focus\(\);/,
        'the year puts the keyboard back on Make a picture');
    assert.match(app, /await document\.fonts\.load\(/, 'the picture waits for the app\'s font');
    assert.match(app, /new ClipboardItem\(\{ 'image\/png': blob, 'text\/plain': new Blob\(\[text\], /,
        'a copy carries the picture, and its words for places that take no pictures');
    assert.match(app, /downloadFile\(recapPictureName\([^)]*\), blob, 'image\/png'\)/);
    assert.match(app, /\.alt = recapPictureAlt\(/, 'the preview says what the picture shows');
    assert.match(css, /\.recap-picture-img \{/);
});

test('Claude Code: the folder to choose, written for this system', () => {
    const { claudeCodeFolder } = render;
    assert.equal(claudeCodeFolder('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/142.0'),
        '%USERPROFILE%\\.claude\\projects');
    assert.equal(claudeCodeFolder('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605.1.15'), '~/.claude/projects');
    assert.equal(claudeCodeFolder('Mozilla/5.0 (X11; Linux x86_64) Firefox/145.0'), '~/.claude/projects');
    assert.equal(claudeCodeFolder(undefined), '~/.claude/projects');
});

test('Claude Code: the sessions of a chosen folder, oldest first, without subagents or other files', () => {
    const { claudeCodeSessions } = render;
    const file = (path, lastModified, size = 10) => ({ name: path.split('/').at(-1), webkitRelativePath: path,
        lastModified, size });
    const picked = claudeCodeSessions([
        file('projects/C--work-shop/b.jsonl', 300),
        file('projects/C--work-shop/a.jsonl', 100),
        file('projects/C--work-shop/a/subagents/agent-1.jsonl', 50),
        file('projects/C--work-blog/z.jsonl', 200),
        file('projects/C--work-blog/c.JSONL', 200),
        file('projects/C--work-blog/empty.jsonl', 150, 0),
        file('projects/C--work-blog/memory/MEMORY.md', 10),
        file('projects/C--work-blog/c/tool-results/out.txt', 10),
    ]);
    assert.deepEqual(picked.sessions.map(s => s.name), ['a.jsonl', 'c.JSONL', 'z.jsonl', 'b.jsonl'],
        'oldest first; the same time in the order of their paths');
    assert.equal(picked.subagents, 1);
    assert.equal(picked.other, 3, 'an empty file, a note and a tool result');
    assert.equal(picked.projects, 2);
    const one = claudeCodeSessions([{ name: 'x.jsonl', webkitRelativePath: '', lastModified: 1 }]);
    assert.deepEqual([one.sessions.length, one.projects], [1, 1]);
    assert.deepEqual(claudeCodeSessions([]), { sessions: [], subagents: 0, other: 0, projects: 0 });
});

test('Claude Code: what an import of many sessions did, in one sentence', () => {
    const { claudeCodeTotals, addChatImport, claudeCodeSummary } = render;
    const result = (workspace, counts) => ({ service: 'Claude Code', workspace, chats: 1, exchanges: 0, added: 0,
        alreadyThere: 0, skipped: 0, savedByTool: 0, inProgress: 0, problems: [], ...counts });
    const totals = claudeCodeTotals(3);
    addChatImport(totals, result('shop-api', { exchanges: 4, added: 2, alreadyThere: 1, savedByTool: 1 }));
    addChatImport(totals, result('blog', { exchanges: 3, added: 1, skipped: 1, inProgress: 1,
        problems: ['Chat "x": a NUL character'] }));
    addChatImport(totals, result('shop-api', { exchanges: 1, added: 1 }));
    assert.equal(claudeCodeSummary(totals), 'Imported 3 sessions from Claude Code into shop-api and blog: 4 exchanges '
        + 'added, 1 already there, 1 saved before by Claude Code itself, 1 skipped, 1 still in progress (import again '
        + 'later to add it).');
    assert.deepEqual(totals.problems, ['Chat "x": a NUL character']);

    const many = claudeCodeTotals(5);
    for (const name of ['a', 'b', 'c', 'd']) addChatImport(many, result(name, { exchanges: 2, added: 2 }));
    addChatImport(many, result('e', { exchanges: 4, added: 2, inProgress: 2 }));
    assert.equal(claudeCodeSummary(many), 'Imported 5 sessions from Claude Code into a, b, c and 2 more: 10 exchanges '
        + 'added, 2 still in progress (import again later to add them).');

    const stopped = claudeCodeTotals(28);
    addChatImport(stopped, result('shop-api', { exchanges: 1, added: 1 }));
    stopped.stopped = true;
    stopped.notSessions = 2;
    assert.equal(claudeCodeSummary(stopped), 'Stopped after 1 of 28 sessions. Imported 1 session from Claude Code into '
        + 'shop-api: 1 exchange added. 2 files weren\u2019t Claude Code sessions.');

    const nothing = claudeCodeTotals(1);
    nothing.notSessions = 1;
    assert.equal(claudeCodeSummary(nothing), 'No Claude Code sessions were imported. 1 file wasn\u2019t a Claude Code '
        + 'session.');
});

test('Claude Code: one session chosen as a file says what Claude Code saved itself and what still runs', () => {
    const { chatImportSummary } = render;
    assert.equal(chatImportSummary({ service: 'Claude Code', workspace: 'shop-api', chats: 1, exchanges: 4, added: 2,
        alreadyThere: 0, skipped: 0, savedByTool: 1, inProgress: 1, problems: [] }), 'Imported from Claude Code into '
        + 'shop-api: 2 exchanges added from 1 chat, 1 saved before by Claude Code itself, 1 still in progress (import '
        + 'again later to add it).');
    assert.equal(chatImportSummary({ service: 'ChatGPT', workspace: 'ChatGPT', chats: 2, exchanges: 3, added: 3,
        alreadyThere: 0, skipped: 0, problems: [] }), 'Imported from ChatGPT into ChatGPT: 3 exchanges added from 2 chats.');
});

test('A failed import is read out: its message goes into the live region of the dialog, and an alert', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /<p class="chats-result" role="status" hidden><\/p>/);
    assert.match(app, /chatsResult\.textContent = e\.message;\r?\n\s*toast\(e\.message, 'error'\);/);
    assert.match(app, /node\.setAttribute\('role', type === 'error' \? 'alert' : 'status'\)/);
});

test('ChatGPT parts: several files, or one named as a part, are sent as parts; the parts not chosen are named', async () => {
    const { isSplitDownload, partsBody, pictureSummary } = render;
    const part = name => ({ name, size: 3 });
    assert.equal(isSplitDownload([part('export.zip')]), false);
    assert.equal(isSplitDownload([part('a-part-0001.zip')]), true);
    assert.equal(isSplitDownload([part('a-part-0002 (1).zip')]), true);
    assert.equal(isSplitDownload([part('one.zip'), part('two.zip')]), true);
    const body = partsBody([new File(['abc'], 'a-part-0001.zip'), new File(['de'], 'b.zip')]);
    assert.equal(await body.text(), '{"files":[{"name":"a-part-0001.zip","size":3},{"name":"b.zip","size":2}]}\nabcde');
    assert.equal(pictureSummary({ kept: 0, missing: 0, notChosen: 34, absentParts: ['x-part-0003.zip'] }),
        '34 pictures are in parts of this download that weren\u2019t chosen (x-part-0003.zip, and any after it). '
        + 'Choose all its parts together to add them.');
    // a part can hold nothing but voice clips: it is named all the same
    assert.equal(pictureSummary({ kept: 0, missing: 0, notChosen: 0, voiceClipsNotChosen: 1, absentParts: [] }),
        '1 voice clip is in parts of this download that weren\u2019t chosen. Choose all its parts together to add them.');
    assert.equal(pictureSummary({ kept: 0, missing: 0, notChosen: 1, voiceClipsNotChosen: 2, absentParts: ['x.zip'] }),
        '1 picture and 2 voice clips are in parts of this download that weren\u2019t chosen (x.zip, and any after it). '
        + 'Choose all its parts together to add them.');
});

// ---------------------------------------------------------------- Import from VS Code (GitHub Copilot)

test('VS Code: the folder to choose, written for this system', () => {
    const { copilotFolder } = render;
    assert.equal(copilotFolder('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/142.0'),
        '%APPDATA%\\Code\\User');
    assert.equal(copilotFolder('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605.1.15'),
        '~/Library/Application Support/Code/User');
    assert.equal(copilotFolder('Mozilla/5.0 (X11; Linux x86_64) Firefox/145.0'), '~/.config/Code/User');
    assert.equal(copilotFolder(undefined), '~/.config/Code/User');
});

/** A made-up file as the folder window lists it; reading it is counted, so a test can see what was opened. */
function fakeFile(path, { size = 10, lastModified = 1000, text = '{}', unreadable = false } = {}) {
    const file = { name: path.split('/').at(-1), webkitRelativePath: path, size, lastModified, reads: 0 };
    file.text = async () => {
        file.reads++;
        if (unreadable) throw new Error('NotReadableError');
        return text;
    };
    file.arrayBuffer = async () => {
        file.reads++;
        if (unreadable) throw new Error('NotReadableError');
        return new TextEncoder().encode(text).buffer;
    };
    return file;
}

test('VS Code: only chat sessions, workspace.json and obsolete marks are picked out of the folder, nothing read', () => {
    const { copilotFiles } = render;
    const files = [
        fakeFile('User/workspaceStorage/aaa/chatSessions/s1.jsonl', { lastModified: 300 }),
        fakeFile('User/workspaceStorage/aaa/chatSessions/s1.json', { lastModified: 100 }),
        fakeFile('User/workspaceStorage/aaa/workspace.json'),
        fakeFile('User/workspaceStorage/aaa/state.vscdb'),
        fakeFile('User/workspaceStorage/aaa/chatEditingSessions/s1/state.json'),
        fakeFile('User/workspaceStorage/bbb/chatSessions/s2.json', { lastModified: 200 }),
        fakeFile('User/workspaceStorage/bbb/obsolete'),
        fakeFile('User/workspaceStorage/ccc/workspace.json'),
        fakeFile('User/workspaceStorage/ccc/chatSessions/S1.JSONL', { lastModified: 50 }),
        fakeFile('User/workspaceStorage/no-workspace/chatSessions/s3.json', { lastModified: 400 }),
        fakeFile('User/globalStorage/emptyWindowChatSessions/s4.jsonl', { lastModified: 500 }),
        fakeFile('User/globalStorage/transferredChatSessions/s2.json', { lastModified: 600 }),
        fakeFile('User/globalStorage/state.vscdb'),
        fakeFile('User/settings.json'),
        fakeFile('User/workspaceStorage/ddd/workspace.json'),
    ];
    const picked = copilotFiles(files);
    assert.deepEqual(picked.sessions.map(s => [s.id, s.copies.map(c => [c.file.name, c.folder, c.transferred])]), [
        ['S1', [['S1.JSONL', 'User/workspaceStorage/ccc', false]]],
        ['s1', [['s1.jsonl', 'User/workspaceStorage/aaa', false], ['s1.json', 'User/workspaceStorage/aaa', false]]],
        ['s3', [['s3.json', null, false]]],
        ['s4', [['s4.jsonl', null, false]]],
        ['s2', [['s2.json', 'User/workspaceStorage/bbb', false], ['s2.json', null, true]]],
    ], 'oldest first by its newest copy; a moved chat\'s copy joins its session');
    assert.deepEqual(picked.folders.map(f => [f.key, f.meta?.webkitRelativePath ?? null, f.obsolete]), [
        ['User/workspaceStorage/aaa', 'User/workspaceStorage/aaa/workspace.json', false],
        ['User/workspaceStorage/bbb', null, true],
        ['User/workspaceStorage/ccc', 'User/workspaceStorage/ccc/workspace.json', false],
    ], 'only folders that hold chats; no-workspace is a window without a folder');
    assert.equal(picked.noFolder, 2);
    assert.equal(picked.other, 4, "the workspace.json of a folder without chats is set aside, not counted");
    assert.ok(files.every(f => f.reads === 0), 'choosing the folder reads nothing');

    // the folder can be Code, Code\User, workspaceStorage, or a copy holding workspaceStorage and emptyWindowChatSessions
    for (const root of ['Code/User/', 'Code - Insiders/User/', '', 'Documents/copilot-copy/']) {
        const one = copilotFiles([fakeFile(`${root}workspaceStorage/aaa/chatSessions/x.json`),
            fakeFile(`${root}emptyWindowChatSessions/y.jsonl`)]);
        assert.deepEqual([one.sessions.length, one.folders.map(f => f.key), one.noFolder],
            [2, [`${root}workspaceStorage/aaa`], 1], root);
    }
    assert.deepEqual(copilotFiles([]), { sessions: [], folders: [], noFolder: 0, other: 0 });
});

test('VS Code: of the other files, only each workspace.json is read, and only for folders with chats', async () => {
    const { copilotFiles, copilotFolderList } = render;
    const meta = fakeFile('ws/aaa/workspace.json', { text: '{"folder":"file:///c%3A/work/shop"}', lastModified: 77 });
    const locked = fakeFile('ws/bbb/workspace.json', { unreadable: true });
    const unused = fakeFile('ws/ccc/workspace.json');
    const picked = copilotFiles([fakeFile('ws/aaa/chatSessions/a.json'), meta, fakeFile('ws/bbb/chatSessions/b.json'),
        locked, unused].map(f => Object.assign(f, { webkitRelativePath: `workspaceStorage/${f.webkitRelativePath.slice(3)}` })));
    assert.deepEqual(await copilotFolderList(picked.folders), [
        { key: 'workspaceStorage/aaa', meta: '{"folder":"file:///c%3A/work/shop"}', modified: 77, obsolete: false },
        { key: 'workspaceStorage/bbb', meta: null, modified: 1000, obsolete: false },
    ]);
    assert.equal(unused.reads, 0);
});

test('VS Code: sessions go in parts of a few at a time, a large one alone', () => {
    const { copilotBatches } = render;
    const session = (id, ...sizes) => ({ id, copies: sizes.map(size => ({ file: { name: `${id}.json`, size } })) });
    const parts = copilotBatches([session('a', 3), session('b', 4), session('c', 2), session('d', 9), session('e', 50),
        session('f', 1)], 2, 10);
    assert.deepEqual(parts.map(p => p.map(s => s.id)), [['a', 'b'], ['c'], ['d'], ['e'], ['f']],
        'two at most; about 10 bytes; a larger session alone');
    assert.deepEqual(copilotBatches([]), []);
});

test('VS Code: a part is a line naming its files, then their bytes; an unreadable file is named only', async () => {
    const { copilotPart } = render;
    const a = fakeFile('ws/aaa/chatSessions/a.jsonl', { text: '{"kind":0}\n', lastModified: 5 });
    const b = fakeFile('ws/aaa/chatSessions/a.json', { text: 'x' });
    const c = fakeFile('ws/bbb/chatSessions/c.json', { unreadable: true });
    const d = fakeFile('x/emptyWindowChatSessions/d.json', { text: '{}' });
    const part = [{ id: 'a', copies: [{ file: a, folder: 'ws/aaa', transferred: false },
        { file: b, folder: 'ws/aaa', transferred: false }] },
        { id: 'c', copies: [{ file: c, folder: 'ws/bbb', transferred: false }] },
        { id: 'd', copies: [{ file: d, folder: null, transferred: true }] }];
    const blob = await copilotPart(part, new Map([['ws/aaa', '{"folder":"x"}'], ['ws/bbb', null]]));
    const text = await blob.text();
    const [line, rest] = [text.slice(0, text.indexOf('\n')), text.slice(text.indexOf('\n') + 1)];
    assert.deepEqual(JSON.parse(line), {
        folders: { 'ws/aaa': '{"folder":"x"}', 'ws/bbb': null },
        files: [
            { folder: 'ws/aaa', name: 'a.jsonl', size: 11, modified: 5, transferred: false },
            { folder: 'ws/aaa', name: 'a.json', size: 1, modified: 1000, transferred: false },
            { folder: 'ws/bbb', name: 'c.json', size: 10, modified: 1000, transferred: false, skip: 'unreadable' },
            { folder: null, name: 'd.json', size: 2, modified: 1000, transferred: true },
        ],
    });
    assert.equal(rest, '{"kind":0}\nx{}');
});

test('VS Code: a large session goes as the file itself, never read whole by the page', async () => {
    const { copilotPart, copilotLargeBytes, copilotChanged } = render;
    const big = new File([new Uint8Array(9 * 1024 * 1024)], 'big.jsonl', { lastModified: 7 });
    big.arrayBuffer = big.text = () => { throw new Error('the whole file was read'); };
    const part = [{ id: 'big', copies: [{ file: big, folder: null, transferred: false }] }];
    const blob = await copilotPart(part, new Map());
    const line = (await blob.slice(0, 200).text()).split('\n')[0];
    assert.deepEqual(JSON.parse(line).files, [{ folder: null, name: 'big.jsonl', size: 9 * 1024 * 1024, modified: 7,
        transferred: false }]);
    assert.equal(blob.size, line.length + 1 + 9 * 1024 * 1024);
    assert.equal(copilotLargeBytes(part), 9 * 1024 * 1024);
    assert.equal(copilotLargeBytes([{ id: 's', copies: [{ file: fakeFile('s.json') }] }]), 0);
    assert.equal((await copilotChanged(part)).size, 0, 'still as chosen');

    // VS Code wrote it since it was chosen: the browser can't read it any more, so it goes as unreadable
    big.slice = () => ({ arrayBuffer: async () => { throw new Error('NotReadableError'); } });
    const changed = await copilotChanged(part);
    assert.deepEqual([...changed], [big]);
    const without = await copilotPart(part, new Map(), changed);
    assert.equal(JSON.parse((await without.text()).split('\n')[0]).files[0].skip, 'unreadable');
});

test('VS Code: Stop aborts a large upload still going; one already all sent is left to finish', async () => {
    const { sendCopilotPart, copilotReading } = render;
    const made = [];
    const before = globalThis.XMLHttpRequest;
    globalThis.XMLHttpRequest = class {
        constructor() {
            this.upload = {};
            this.aborted = false;
            made.push(this);
        }
        open() {}
        setRequestHeader() {}
        send() {}
        abort() {
            this.aborted = true;
            this.onabort();
        }
    };
    const sent = async n => {
        while (made.length < n) await new Promise(done => setImmediate(done));
        return made[n - 1];
    };
    const big = new File([new Uint8Array(9 * 1024 * 1024)], 'big.jsonl', { lastModified: 7 });
    const part = [{ id: 'big', copies: [{ file: big, folder: null, transferred: false }] }];
    try {
        const stop = new AbortController();
        const going = sendCopilotPart(part, new Map(), () => {}, stop.signal);
        const first = await sent(1);
        stop.abort();
        await assert.rejects(going, e => e.aborted === true);
        assert.equal(first.aborted, true);
        assert.equal(made.length, 1, 'never sent again after Stop');

        const late = new AbortController();
        const whole = sendCopilotPart(part, new Map(), () => {}, late.signal);
        const second = await sent(2);
        second.upload.onload(); // every byte has gone: PromptBackup reads it whatever the page does now
        late.abort();
        assert.equal(second.aborted, false);
        second.status = 200;
        second.responseText = '{"added":1}';
        second.onload();
        assert.deepEqual(await whole, { added: 1 });

        await assert.rejects(sendCopilotPart(part, new Map(), () => {}, late.signal), e => e.aborted === true);
        assert.equal(made.length, 2, 'nothing goes once stopped');
    } finally {
        globalThis.XMLHttpRequest = before;
    }
    assert.equal(copilotReading(5, 5, true), 'Stopping once this session\u2019s chats are saved\u2026');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const wire = functionSource(app, 'function wireCopilotImport(');
    assert.match(wire, /stop\.addEventListener\('click', \(\) => \{[^}]*abort\.abort\(\);/);
});

test('VS Code: how far a large session has got, on screen and said at most every few seconds', () => {
    const { copilotReading, copilotAnnouncer } = render;
    const MB = 1024 * 1024;
    assert.equal(copilotReading(320 * MB, 640 * MB), 'Reading a large session: 320 of 640 MB');
    assert.equal(copilotReading(641 * MB, 640 * MB), 'Reading a large session: saving its chats\u2026');
    const said = [];
    let now = 100_000;
    const say = copilotAnnouncer(text => said.push(text), () => now);
    say('a');
    now += 4999;
    say('b');
    now += 1;
    say('c');
    now += 100;
    say('c');
    assert.deepEqual(said, ['a', 'c']);
});

test('VS Code: what was found, before importing', () => {
    const { copilotFoundText } = render;
    const picked = (sessions, noFolder) => ({ sessions: Array(sessions).fill({}), noFolder });
    assert.equal(copilotFoundText(picked(1216, 12), { count: 14, notShown: 3 }), 'Found 1,216 chat sessions: 1,204 '
        + 'in 14 folders (VS Code no longer shows 3 of them) and 12 from windows without a folder.');
    assert.equal(copilotFoundText(picked(5, 0), { count: 2, notShown: 0 }), 'Found 5 chat sessions in 2 folders.');
    assert.equal(copilotFoundText(picked(1, 0), { count: 1, notShown: 1 }),
        'Found 1 chat session in 1 folder (VS Code no longer shows it).');
    assert.equal(copilotFoundText(picked(4, 0), { count: 2, notShown: 2 }),
        'Found 4 chat sessions in 2 folders (VS Code no longer shows any of them).');
    assert.equal(copilotFoundText(picked(3, 3), { count: 0, notShown: 0 }),
        'Found 3 chat sessions from windows without a folder.');
    assert.equal(copilotFoundText(picked(0, 0), null), 'No Copilot chats in this folder. Choose the folder named below.');
});

test('VS Code: what an import did, in a few sentences', () => {
    const { copilotTotals, addCopilotImport, copilotSummary } = render;
    const part = counts => ({ sessions: 0, chats: 0, added: 0, alreadyThere: 0, skipped: 0, inProgress: 0,
        workspaces: [], unknownFormat: 0, damaged: 0, tooLarge: 0, empty: 0, unreadable: 0, cutShort: 0,
        truncated: 0, unknownParts: 0, problems: [], ...counts });
    const found = { count: 14, notShown: 3, noFolder: false };
    const totals = copilotTotals(320);
    addCopilotImport(totals, part({ sessions: 300, chats: 200, added: 180, alreadyThere: 20, workspaces: ['shop', 'blog'],
        unknownFormat: 2, damaged: 1, problems: ['Chat "x": a NUL character'] }));
    addCopilotImport(totals, part({ sessions: 20, chats: 112, added: 100, alreadyThere: 12, inProgress: 2,
        workspaces: ['blog', 'notes', 'api'], tooLarge: 1, empty: 3, unreadable: 1,
        problems: ['Chat "x": a NUL character'] }));
    assert.equal(copilotSummary(totals, found), '312 chats from 14 folders (VS Code no longer shows 3 of them): '
        + '280 added, 32 already there, 2 still in progress (import again later to add them). Workspaces: shop, blog, '
        + 'notes and 1 more. Skipped 8 sessions: 2 in a format PromptBackup doesn\u2019t know yet, 1 damaged, 1 with '
        + 'too much text to import, 3 empty, 1 that couldn\u2019t be read (VS Code may have been writing '
        + 'it: import again).');
    assert.deepEqual(totals.problems, ['Chat "x": a NUL character']);

    const loose = copilotTotals(2);
    addCopilotImport(loose, part({ sessions: 2, chats: 2, added: 2, workspaces: ['shop', 'GitHub Copilot (no folder)'] }));
    assert.equal(copilotSummary(loose, { ...found, count: 1, notShown: 0, noFolder: true }), '2 chats from 1 folder and '
        + 'from windows without a folder: 2 added. Workspaces: shop and GitHub Copilot (no folder).');

    const stopped = copilotTotals(1216);
    addCopilotImport(stopped, part({ sessions: 20, chats: 31, added: 31, workspaces: ['shop'] }));
    stopped.stopped = true;
    assert.equal(copilotSummary(stopped, found), 'Stopped after 20 of 1,216 sessions. 31 chats: 31 added. '
        + 'Workspaces: shop.');

    // PromptBackup out of reach after a few parts: said as Stop says it, then why, never "from 14 folders"
    const cut = copilotTotals(1216);
    addCopilotImport(cut, part({ sessions: 20, chats: 1, added: 1, workspaces: ['shop'] }));
    cut.stopped = true;
    cut.failure = 'Can\'t reach PromptBackup. Check that the PromptBackup service is running, then try again.';
    assert.equal(copilotSummary(cut, found), 'Stopped after 20 of 1,216 sessions. Can\'t reach PromptBackup. Check '
        + 'that the PromptBackup service is running, then try again. 1 chat: 1 added. Workspaces: shop.');
    cut.failure = 'PromptBackup\'s database could not complete this request';
    assert.ok(copilotSummary(cut, found).includes('sessions. PromptBackup\'s database could not complete this request. '
        + '1 chat'), 'a full stop after the reason');

    const nothing = copilotTotals(1);
    addCopilotImport(nothing, part({ sessions: 1, empty: 1 }));
    assert.equal(copilotSummary(nothing, found), 'No Copilot chats were imported. Skipped 1 session: 1 empty.');
});

test('VS Code: a half answer an earlier import saved, now complete, is said', () => {
    const { copilotTotals, addCopilotImport, copilotSummary } = render;
    const totals = copilotTotals(1);
    addCopilotImport(totals, { sessions: 1, chats: 2, added: 0, alreadyThere: 2, completed: 1, workspaces: [] });
    assert.equal(copilotSummary(totals, { count: 1, notShown: 0, noFolder: false }), '2 chats from 1 folder: 0 added, '
        + '2 already there. 1 answer saved only in part before is now complete.');
});

test('VS Code: a part PromptBackup turns down is counted, and the parts after it go on', () => {
    const { copilotTotals, addCopilotImport, addCopilotRefusal, copilotSummary } = render;
    const totals = copilotTotals(45);
    addCopilotImport(totals, { sessions: 20, chats: 20, added: 20, workspaces: ['shop'], problems: [] });
    addCopilotRefusal(totals, [{ id: 'a' }, { id: 'b' }, { id: 'c' }], 'A part can hold at most 400 MB of chat files');
    addCopilotImport(totals, { sessions: 22, chats: 30, added: 30, workspaces: ['shop'], problems: [] });
    assert.equal(totals.sessions, 45, 'the progress gets to the end');
    assert.equal(copilotSummary(totals, { count: 1, notShown: 0, noFolder: false }), '50 chats from 1 folder: '
        + '50 added. Workspaces: shop. Skipped 3 sessions: 3 that PromptBackup turned down (why is below).');
    assert.deepEqual(totals.problems, ['A part can hold at most 400 MB of chat files']);
    addCopilotRefusal(totals, [{ id: 'd' }], 'A part can hold at most 400 MB of chat files');
    assert.deepEqual(totals.problems, ['A part can hold at most 400 MB of chat files'], 'said once');
});

test('VS Code: a part turned down (4xx) lets the next go, but the local-origin guard (403) stops the import', () => {
    const { copilotTurnedDown } = render;
    for (const status of [400, 413, 415, 422]) assert.equal(copilotTurnedDown(status), true, String(status));
    // 403: this page may not import at all, so every part after it would be turned down too
    for (const status of [403, 0, 500, 503, 200]) assert.equal(copilotTurnedDown(status), false, String(status));
});

test('VS Code: sessions VS Code was still writing and texts it shortened, listed under the summary', () => {
    const { copilotTotals, addCopilotImport, copilotProblems } = render;
    const totals = copilotTotals(3);
    addCopilotImport(totals, { sessions: 3, chats: 9, added: 9, cutShort: 1, truncated: 2, unknownParts: 4,
        cutShortFiles: ['a.json'],
        problems: ['A chat session wasn\u2019t imported: its data is nested more than 500 levels deep'] });
    assert.deepEqual(copilotProblems(totals), [
        '1 session was cut short (VS Code was still writing it): every complete request and answer was imported. '
            + 'An answer VS Code was still writing may be saved only in part: import again once it has finished to '
            + 'complete it. File: a.json.',
        'VS Code had already shortened a long text in 2 chats (it says \u201cvalue truncated for persistence\u201d): '
            + 'imported as VS Code left them.',
        'A chat session wasn\u2019t imported: its data is nested more than 500 levels deep']);
    addCopilotImport(totals, { sessions: 6, chats: 6, added: 6, cutShort: 6, truncated: 0, problems: [],
        cutShortFiles: ['b.json', 'c.json', 'd.json', 'e.json', 'f.json'] });
    assert.equal(copilotProblems(totals)[0],
        '7 sessions were cut short (VS Code was still writing them): every complete request and answer was imported. '
            + 'An answer VS Code was still writing may be saved only in part: import again once they have finished to '
            + 'complete it. Files: a.json, b.json, c.json, d.json, e.json and 2 more.');
    assert.deepEqual(copilotProblems(copilotTotals(1)), [], 'nothing to say');
    assert.equal(totals.unknownParts, undefined, 'parts of unknown kinds stay in the service\u2019s answer and log');
});

test('VS Code: the import in Backup & restore, after Import from Claude Code, with its folder and plain help', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /copilotFolders: folders => request\('POST', '\/api\/import\/copilot\/folders', \{ folders \}\),/);
    assert.match(app, /importCopilot: \(part, onProgress, signal\) => upload\('\/api\/import\/copilot', part, onProgress, signal\),/);
    const dialog = functionSource(app, 'async function openBackupDialog(');
    assert.ok(dialog.indexOf('Import from VS Code (GitHub Copilot)') > dialog.indexOf('Import from Claude Code'));
    assert.match(dialog, /<input type="file" name="copilot-folder" webkitdirectory multiple hidden tabindex="-1" data-copilot-folder>/);
    assert.match(dialog, /data-choose-copilot>Keep the Copilot chats still on this PC\\u2026<\/button>/);
    assert.match(dialog, /<span class="code-found copilot-found" role="status"><\/span>/);
    assert.match(dialog, /<progress max="1" value="0" aria-label="Copilot chat sessions imported"><\/progress>/);
    // the result is said through its live region; it never takes the focus (heard twice, and a ring on plain text)
    assert.match(dialog, /<p class="chats-result copilot-result" role="status" hidden><\/p>/);
    // two Copy buttons in one dialog: each named for what it copies, its visible word first (label in name)
    assert.match(dialog, /data-copy-copilot-folder\s+aria-label="Copy the VS Code folder path">Copy<\/button>/);
    assert.match(dialog, /data-copy-code-folder\s+aria-label="Copy the Claude Code folder path">Copy<\/button>/);
    assert.match(dialog, /If your browser won't open that folder, copy its <code>workspaceStorage<\/code> folder/);
    // the steps as Chrome and Edge take them: the address box, Upload with nothing selected, a wait, Upload again
    const help = functionSource(app, 'async function openBackupDialog(').replace(/\s+/g, ' ');
    assert.ok(help.includes('In the window that opens, paste it into the address box at the top and press Enter. '
        + 'Then click Upload with no subfolder selected (a selected subfolder would be picked instead).'));
    assert.ok(help.includes('Stay on this tab while the browser lists the files; with many VS Code folders this can '
        + 'take a minute.'));
    assert.ok(help.includes('When it asks to upload the files to this site, click Upload (Enter cancels): they go '
        + 'only to PromptBackup on this PC, and nothing leaves it unless you turn on Sync to cloud.'));
    assert.ok(!help.includes('folder box of the window that opens. Your browser asks before this page may read the '
        + 'folder; only the chat files'), 'the old Copilot steps are gone');
    assert.match(dialog, /wireClaudeCodeImport\(body\);\s*wireCopilotImport\(body\);/);
    const wire = functionSource(app, 'function wireCopilotImport(');
    assert.match(wire, /const box = body\.querySelector\('\.copilot-import'\);/, 'its own part of the dialog');
    assert.equal((wire.match(/\.(text|arrayBuffer)\(\)/g) ?? []).length, 0, 'the page reads files only in the helpers');
    assert.match(wire, /plan = await api\.copilotFolders\(folders\);/);
    assert.match(wire, /addCopilotImport\(totals, await sendCopilotPart\(part, metas, reading, abort\.signal\)\);/);
    // progress of a large session: shown, and said through its own live region, there before anything is written
    assert.match(dialog, /<p class="code-count copilot-reading" aria-hidden="true" hidden><\/p>/);
    assert.match(dialog, /<span class="sr-only copilot-say" role="status"><\/span>/);
    // a part turned down (4xx) is counted and the next goes; PromptBackup unreachable or failing stops it
    assert.match(wire, /if \(copilotTurnedDown\(e\.status\)\) \{\s*addCopilotRefusal\(totals, part, e\.message\);[^\n]*\n\s*continue;/);
    // the keyboard: on Stop while it runs, then back on Import (unless it went on elsewhere); the result is written
    // into a live region already on the page, so it is heard without taking the focus
    assert.ok(wire.indexOf('stop.focus();') > wire.indexOf('progress.hidden = false;'));
    assert.ok(!wire.includes('result.focus('), 'a status is never focused');
    assert.match(wire, /const focusHere = progress\.contains\(document\.activeElement\) \|\| document\.activeElement === document\.body;/);
    assert.ok(wire.indexOf('const focusHere') < wire.indexOf('progress.hidden = true;'), 'before Stop is hidden');
    assert.match(wire, /start\.disabled = choose\.disabled = false;\s*if \(focusHere\) start\.focus\(\{ preventScroll: true \}\);/);
    const run = wire.slice(wire.indexOf("start.addEventListener('click'"));
    assert.ok(run.indexOf('result.replaceChildren();') < run.indexOf('for (const part of copilotBatches('),
        'an empty live region before the parts go');
    assert.ok(run.indexOf('result.hidden = false;') < run.indexOf('for (const part of copilotBatches('));
    assert.match(wire, /for \(const problem of problems\)/);
    // stopped by Stop or by a failure, the summary says how far it got
    assert.match(wire, /totals\.stopped = \(stopping \|\| failure !== null\) && totals\.sessions < totals\.planned;/);
    assert.ok(!wire.includes('It stopped there'), 'the reason comes after "Stopped after", not at the end');
    assert.equal(render.toolName('copilot-import'), 'GitHub Copilot (imported)');
});

test('Import from ChatGPT: what became of the download\'s pictures, and where the missing ones are', () => {
    const { pictureSummary, missingPicturesSearch, savedSearchState } = render;
    const none = { kept: 0, missing: 0, voiceClips: 0, tooLarge: 0, unreadable: 0, filledIn: 0, limitBytes: 104857600,
        tooPacked: 0, overLimit: 0 };
    assert.equal(pictureSummary({ ...none, kept: 1556, missing: 132 }),
        '1,556 pictures kept; 132 are named in the chats but missing from this download.');
    assert.equal(pictureSummary({ ...none, kept: 1, missing: 1 }),
        '1 picture kept; 1 is named in the chats but missing from this download.');
    assert.equal(pictureSummary({ ...none, missing: 3 }), 'No pictures kept; 3 are named in the chats but missing from '
        + 'this download.');
    assert.equal(pictureSummary({ ...none, kept: 2, voiceClips: 1, filledIn: 1 }),
        '2 pictures kept. 1 voice clip kept. Pictures added to 1 chat imported before.');
    assert.equal(pictureSummary({ ...none, kept: 4, tooLarge: 2, unreadable: 1 }), '4 pictures kept. 2 files are over '
        + 'the 100 MB limit for stored files and weren\u2019t kept. 1 file couldn\u2019t be read as a picture or a sound '
        + 'and wasn\u2019t kept.');
    // the limit as ChatGptMedia.size says it: whole gigabytes, not 1,024 MB
    assert.equal(pictureSummary({ ...none, tooLarge: 1, limitBytes: 1073741824 }), '1 file is over the 1 GB limit for '
        + 'stored files and wasn\u2019t kept.');
    assert.equal(pictureSummary({ ...none, tooLarge: 1, limitBytes: 1073741825 }), '1 file is over the 1.1 GB limit '
        + 'for stored files and wasn\u2019t kept.');
    assert.equal(pictureSummary({ ...none, kept: 3, tooPacked: 1, overLimit: 2 }), '3 pictures kept. 1 file unpacks to '
        + 'far more than a picture or a sound does and wasn\u2019t kept. 2 files weren\u2019t kept: they were past the '
        + 'most one import keeps.');
    assert.equal(pictureSummary({ ...none, tooPacked: 2, overLimit: 1 }), '2 files unpack to far more than a picture or '
        + 'a sound does and weren\u2019t kept. 1 file wasn\u2019t kept: it was past the most one import keeps.');
    // an import of a download kept before: what is new, and what was kept already
    assert.equal(pictureSummary({ ...none, kept: 3, keptNew: 1 }), '3 pictures kept, 1 of them new.');
    assert.equal(pictureSummary({ ...none, kept: 4, keptNew: 0, missing: 2 }), 'All 4 pictures were already kept; 2 '
        + 'are named in the chats but missing from this download.');
    assert.equal(pictureSummary({ ...none, kept: 1, keptNew: 0, voiceClips: 2, voiceClipsNew: 0 }),
        'The picture was already kept. All 2 voice clips were already kept.');
    assert.equal(pictureSummary({ ...none, kept: 2, keptNew: 2, voiceClips: 3, voiceClipsNew: 1 }),
        '2 pictures kept. 3 voice clips kept, 1 of them new.');
    // a limit under 1 MB, as the problems say it
    assert.equal(pictureSummary({ ...none, tooLarge: 1, limitBytes: 32 }), '1 file is over the 32 bytes limit for '
        + 'stored files and wasn\u2019t kept.');
    assert.equal(pictureSummary({ ...none, tooLarge: 2, limitBytes: 512 * 1024 }), '2 files are over the 512 KB limit '
        + 'for stored files and weren\u2019t kept.');
    assert.equal(pictureSummary(none), '');
    assert.equal(pictureSummary(undefined), '', 'a Claude download says nothing of pictures');
    // the list it opens: the chats ChatGPT imports left a marker in, as a saved search would show them
    assert.deepEqual(savedSearchState(missingPicturesSearch(7)), { view: 'prompts', workspaceId: 7, notebookId: null,
        q: '[image not imported]', mode: 'exact', scope: 'all', sort: 'auto', model: '', source: 'chatgpt-export',
        tags: [], from: '', to: '', starred: false, contains: [], page: 0 });
    assert.equal(missingPicturesSearch(undefined).workspaceId, null, 'no such workspace: every workspace');
});

// ---------------------------------------------------------------- Quick actions (Ctrl+K) and keyboard shortcuts

test('Quick actions: the start of a word in the name counts most, then extra words, then inside a word', () => {
    const { finderMatch } = render;
    const deleted = { label: 'Recently deleted', words: 'trash bin restore' };
    assert.deepEqual(finderMatch('del', deleted), { score: 4, strong: true, ranges: [[9, 12]] });
    assert.deepEqual(finderMatch('trash', deleted), { score: 3, strong: true, ranges: [] });
    assert.deepEqual(finderMatch('ently', deleted), { score: 2, strong: false, ranges: [[3, 8]] });
    assert.deepEqual(finderMatch('estor', deleted), { score: 1, strong: false, ranges: [] });
    assert.equal(finderMatch('kafka', deleted), null);
    // the start of a later word beats an earlier match inside a word
    assert.deepEqual(finderMatch('star', { label: 'Mustard and stars' }), { score: 4, strong: true, ranges: [[12, 16]] });
    // found at the start of an extra word: nothing in the name is marked, though the word is inside it too
    assert.deepEqual(finderMatch('cent', { label: 'Recently deleted', words: 'center' }),
        { score: 3, strong: true, ranges: [] });
});

test('Quick actions: every word typed must match, in any order, whatever the case and accents', () => {
    const { finderMatch } = render;
    const tool = { label: 'AI tool: Claude', words: 'filter source' };
    assert.deepEqual(finderMatch('claude AI', tool), { score: 8, strong: true, ranges: [[0, 2], [9, 15]] });
    assert.deepEqual(finderMatch('FILTER claude', tool), { score: 7, strong: true, ranges: [[9, 15]] });
    assert.deepEqual(finderMatch('claude lau', tool), { score: 6, strong: false, ranges: [[9, 15]] });
    assert.equal(finderMatch('claude gemini', tool), null);
    assert.deepEqual(finderMatch('resume', { label: 'Notes in R\u00e9sum\u00e9' }), { score: 4, strong: true, ranges: [[9, 15]] });
    assert.deepEqual(finderMatch('r\u00e9s', { label: 'Notes in Resume' }), { score: 4, strong: true, ranges: [[9, 12]] });
    // a letter written as two characters (e and a combining accent) is marked whole
    assert.deepEqual(finderMatch('cafe', { label: 'cafe\u0301 notes' }), { score: 4, strong: true, ranges: [[0, 5]] });
    assert.deepEqual(finderMatch('  ', tool), { score: 0, strong: true, ranges: [] });
});

test('Quick actions: the name with what matched in bold, and nothing in it taken as markup', () => {
    const { finderLabelHtml } = render;
    assert.equal(finderLabelHtml('Recently deleted', [[9, 12]]), 'Recently <mark class="finder-match">del</mark>eted');
    assert.equal(finderLabelHtml('Tag: <b>&', [[5, 8], [8, 9]]),
        'Tag: <mark class="finder-match">&lt;b&gt;</mark><mark class="finder-match">&amp;</mark>');
    assert.equal(finderLabelHtml('a "b"', []), 'a &quot;b&quot;');
});

test('Quick actions: nothing typed shows everything in its place; typed, the best first and the search after them', () => {
    const { finderResults } = render;
    const entries = [
        { id: 'starred', group: 'Go to', label: 'Starred', words: 'favorites' },
        { id: 'deleted', group: 'Go to', label: 'Recently deleted', words: 'trash restore' },
        { id: 'tag', group: 'Filters', label: 'Tag: start', words: 'tag', typedOnly: true },
        { id: 'mustard', group: 'Workspaces', label: 'mustard' },
    ];
    const ids = results => results.map(r => r.entry.id);
    const search = { id: 'search', label: 'Search chats for \u201cstar\u201d' };
    assert.deepEqual(ids(finderResults(entries, '', search)), ['starred', 'deleted', 'mustard']);
    assert.deepEqual(ids(finderResults(entries, 'star', search)), ['starred', 'tag', 'search', 'mustard']);
    assert.deepEqual(finderResults(entries, 'star', search)[0].ranges, [[0, 4]]);
    // the group's name finds its entries too
    assert.deepEqual(ids(finderResults(entries, 'workspaces mus', search)), ['mustard', 'search']);
    assert.deepEqual(ids(finderResults(entries, 'kafka retry', search)), ['search']);
    assert.deepEqual(ids(finderResults(entries, 'kafka', null)), []);
    // found at the start of words first, even when one found inside a word counts as much
    const tie = [{ id: 'inside', label: 'Starred tools' }, { id: 'starts', label: 'Other', words: 'star oolong' }];
    assert.deepEqual(ids(finderResults(tie, 'star ool', search)), ['starts', 'search', 'inside']);
    const many = Array.from({ length: 80 }, (_, i) => ({ id: i, group: 'Workspaces', label: `ws ${i}` }));
    const shown = finderResults(many, 'ws', search);
    assert.equal(shown.length, 51);
    assert.equal(shown.at(-1).entry.id, 'search');
});

test('Quick actions: the date picks, counted from today on this PC', () => {
    const { datePick } = render;
    const today = '2026-12-06';
    assert.deepEqual(datePick('today', today), { from: '2026-12-06', to: '2026-12-06' });
    assert.deepEqual(datePick('yesterday', today), { from: '2026-12-05', to: '2026-12-05' });
    assert.deepEqual(datePick('last-7-days', today), { from: '2026-11-30', to: '2026-12-06' });
    assert.deepEqual(datePick('last-30-days', today), { from: '2026-11-07', to: '2026-12-06' });
    assert.deepEqual(datePick('this-month', today), { from: '2026-12-01', to: '2026-12-06' });
    assert.deepEqual(datePick('last-month', today), { from: '2026-11-01', to: '2026-11-30' });
    assert.deepEqual(datePick('this-year', today), { from: '2026-01-01', to: '2026-12-06' });
    assert.deepEqual(datePick('last-month', '2026-01-15'), { from: '2025-12-01', to: '2025-12-31' });
    assert.deepEqual(datePick('yesterday', '2028-03-01'), { from: '2028-02-29', to: '2028-02-29' });
});

test('Quick actions: the places, filters and actions offered for what is on screen', () => {
    const { finderEntries } = render;
    const screen = {
        view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-06', chats: 1201, secrets: 0,
        trash: 3, workspaces: [{ id: 1, name: 'shop-api', promptCount: 1200, noteCount: 2 },
            { id: 2, name: 'blog', promptCount: 1, noteCount: 0 }],
        savedSearches: [{ id: 7, name: 'Kafka retries' }], templates: [{ id: 3, name: 'Code review' }],
        sources: [{ source: 'chatgpt-web', count: 5 }, { source: 'claude-code-mcp', count: 9 }], models: ['gpt-5'],
        tags: [{ tag: 'kafka', count: 4 }], windowTitle: '', windowActions: [], remindersDue: 2,
    };
    const all = finderEntries(screen);
    const labels = (group, list = all) => list.filter(e => e.group === group).map(e => e.label);
    const entry = (label, list = all) => list.find(e => e.label === label);
    assert.deepEqual(labels('Go to'), ['All workspaces', 'Conversations', 'Starred', 'Reminders', 'Read by AI tools',
        'Code', 'Highlights', 'Prompt library', 'Your 2026', 'Recently deleted', 'All notes']);
    assert.deepEqual(entry('Read by AI tools').action, { go: { view: 'ai-reads', ws: '' } });
    assert.equal(entry('Read by AI tools').hint, '', 'offered before any read too: its empty list says what comes there');
    assert.equal(entry('Read by AI tools', finderEntries({ ...screen, aiReads: 12 })).hint, '12 reads');
    // found in the browser: asked the way people ask it, it wasn't found ("did" and "see" were not its words)
    for (const asked of ['what did claude see', 'what ai tools read', 'mcp log', 'copilot opened', 'privacy audit']) {
        assert.equal(render.finderResults(all, asked)[0]?.entry.label, 'Read by AI tools', asked);
    }
    assert.deepEqual(entry('Reminders').action, { go: { view: 'reminders', ws: '' } });
    assert.equal(entry('Reminders').hint, '2 due');
    assert.equal(entry('Reminders', finderEntries({ ...screen, remindersDue: 0 })).hint, '');
    assert.deepEqual(entry('Conversations').action, { go: { view: 'conversations', ws: '' } });
    assert.equal(entry('Recently deleted').hint, '3 chats');
    assert.deepEqual(entry('Recently deleted').action, { go: { view: 'trash', ws: '' } });
    assert.deepEqual(entry('Starred').action, { go: { view: 'prompts', ws: '', starred: '1' } });
    assert.deepEqual(labels('Workspaces'), ['shop-api', 'blog']);
    assert.deepEqual(entry('shop-api').action, { go: { view: 'prompts', ws: '1' } });
    assert.equal(entry('shop-api').hint, '1,200 chats');
    // the notes of the workspaces that have some, found by typing
    assert.deepEqual(labels('Notes'), ['Notes in shop-api']);
    assert.ok(entry('Notes in shop-api').typedOnly);
    assert.deepEqual(entry('Notes in shop-api').action, { go: { view: 'notes', ws: '1' } });
    assert.deepEqual(labels('Filters'), ['Today', 'Yesterday', 'Last 7 days', 'Last 30 days', 'This month',
        'Last month', 'This year', 'Starred only', 'AI tool: ChatGPT (web)', 'AI tool: Claude Code', 'Model: gpt-5',
        'Tag: kafka']);
    assert.equal(entry('Last month').hint, '2026-11-01 to 2026-11-30');
    assert.equal(entry('Today').hint, '2026-12-06');
    assert.deepEqual(entry('Last month').action, { dates: 'last-month' });
    assert.deepEqual(entry('AI tool: Claude Code').action, { source: 'claude-code-mcp' });
    assert.equal(entry('AI tool: Claude Code').hint, '9 chats');
    assert.deepEqual(entry('Starred only').action, { starred: true });
    assert.ok(entry('Model: gpt-5').typedOnly && entry('Tag: kafka').typedOnly && !entry('AI tool: ChatGPT (web)').typedOnly);
    assert.deepEqual(entry('Tag: kafka').action, { tag: 'kafka' });
    assert.deepEqual(labels('Saved searches'), ['Kafka retries']);
    assert.deepEqual(entry('Kafka retries').action, { saved: 7 });
    assert.deepEqual(labels('Prompt library'), ['Code review']);
    // the old word still finds the saved prompts and the way to add one
    for (const label of ['Code review', 'New prompt in the library']) {
        for (const typed of ['template', 'templates', 'library']) {
            assert.ok(render.finderMatch(typed, entry(label)), `${typed} finds ${label}`);
        }
    }
    assert.deepEqual(entry('Code review').action, { template: 3 });
    assert.deepEqual(labels('Create'), ['Add a prompt and response', 'New note', 'New workspace',
        'New prompt in the library']);
    assert.deepEqual(labels('Backup and import'), ['Backup & restore', 'Import a ChatGPT or Claude export',
        'Import from Claude Code', 'Import from VS Code (GitHub Copilot)']);
    assert.deepEqual(entry('Import from VS Code (GitHub Copilot)').action, { open: 'copilot' });
    assert.deepEqual(labels('Help'), ['Keyboard shortcuts']);
    assert.equal(entry('Keyboard shortcuts').keys, '?');
    assert.ok(!entry('Keys and passwords') && !entry('Clear filters'));
    assert.ok(all.every(e => typeof e.words === 'string' && typeof e.hint === 'string' && typeof e.keys === 'string'));

    // a chat is open: its buttons come first, under its title; filters on: Clear filters; findings: Keys and passwords
    const open = finderEntries({ ...screen, starred: true, filtersOn: true, secrets: 2, windowTitle: 'Prompt #12',
        windowActions: [{ name: 'Remove the star', keys: 'S', index: 1 }, { name: 'Export', keys: '', index: 3 }] });
    assert.deepEqual(open.slice(0, 2).map(e => [e.group, e.label, e.keys, e.action.press]),
        [['Prompt #12', 'Remove the star', 'S', 1], ['Prompt #12', 'Export', '', 3]]);
    assert.ok(labels('Filters', open).includes('Not only starred') && labels('Filters', open).includes('Clear filters'));
    assert.deepEqual(entry('Not only starred', open).action, { starred: false });
    assert.deepEqual(entry('Clear filters', open).action, { clear: true });
    assert.equal(entry('Keys and passwords', open).hint, '2 findings');
    assert.deepEqual(labels('Go to', open).slice(8, 11), ['Your 2026', 'Keys and passwords', 'Recently deleted']);

    // nothing saved yet: no year to look back on; an empty bin has no count
    assert.ok(!labels('Go to', finderEntries({ ...screen, chats: 0, trash: 0 })).includes('Your 2026'));
    assert.equal(entry('Recently deleted', finderEntries({ ...screen, trash: 0 })).hint, '');
    // notes: dates and tags; the code: dates and the star; the highlights and the bin have no filters
    assert.deepEqual(labels('Filters', finderEntries({ ...screen, view: 'notes' })).slice(-2), ['This year', 'Tag: kafka']);
    assert.deepEqual(labels('Filters', finderEntries({ ...screen, view: 'code' })).slice(-2), ['This year', 'Starred only']);
    assert.deepEqual(labels('Filters', finderEntries({ ...screen, view: 'trash', filtersOn: true })), []);
    assert.deepEqual(labels('Filters', finderEntries({ ...screen, view: 'highlights' })), []);
    assert.deepEqual(labels('Filters', finderEntries({ ...screen, view: 'conversations', filtersOn: true })), []);
});

test('Quick actions: the buttons of the open window, by plain names', () => {
    const { actionName } = render;
    assert.equal(actionName({ text: '\u{1F4DD} Save as note' }), 'Save as note');
    assert.equal(actionName({ text: 'Starred', keys: 'S', pressed: true }), 'Remove the star');
    assert.equal(actionName({ text: 'Star', keys: 'S', pressed: false }), 'Star this answer');
    assert.equal(actionName({ text: '\u2039 Previous', keys: 'ArrowLeft' }), 'Previous question in this conversation');
    assert.equal(actionName({ text: 'Next \u203a', keys: 'ArrowRight' }), 'Next question in this conversation');
    assert.equal(actionName({ text: 'Next \u203a', keys: 'N' }), 'Next difference');
    assert.equal(actionName({ text: '\u2039 Previous', keys: 'P' }), 'Previous difference');
    assert.equal(actionName({ text: '', label: 'Exit full screen', keys: 'F', pressed: true }), 'Exit full screen');
    assert.equal(actionName({ text: 'Choose the folder\u2026' }), 'Choose the folder\u2026');
    assert.equal(actionName({ text: '  Continue in\n   new chat ' }), 'Continue in new chat');
    assert.equal(actionName({ text: '\u00d7' }), '');
});

test('Quick actions: the open popup\u2019s buttons in a safe order, the ones that delete last', () => {
    const { windowOrder } = render;
    const buttons = [{ name: 'Full screen', place: 'head' }, { name: 'Compare answers', place: 'body' },
        { name: 'Delete', place: 'foot', danger: true }, { name: 'Star', place: 'foot' }, { name: 'Move', place: 'foot' },
        { name: 'Previous question', place: 'body' }];
    assert.deepEqual(windowOrder(buttons).map(b => b.name),
        ['Star', 'Move', 'Compare answers', 'Previous question', 'Full screen', 'Delete']);
    assert.deepEqual(windowOrder([]), []);
});

test('Quick actions: each entry says what it is and its key, also to a screen reader', () => {
    const { finderOptionHtml } = render;
    const tag = { entry: { group: 'Filters', label: 'Tag: <kafka>', hint: '2 chats', keys: '', icon: '' },
        ranges: [[5, 12]] };
    const typed = finderOptionHtml(tag, 3, true);
    assert.ok(typed.includes('id="finder-3"') && typed.includes('data-index="3"'), typed);
    assert.ok(typed.includes('aria-label="Tag: &lt;kafka&gt;, 2 chats, Filter"'), typed);
    assert.ok(typed.includes('<mark class="finder-match">&lt;kafka&gt;</mark>'), typed);
    assert.ok(typed.includes('>Filter</span>') && !typed.includes('<kafka>'), typed);
    // nothing typed: the group's heading says what it is
    assert.ok(finderOptionHtml(tag, 3, false).includes('aria-label="Tag: &lt;kafka&gt;, 2 chats"'));
    const star = { entry: { group: 'Prompt #1', label: 'Star this answer', hint: '', keys: 'S', icon: '' }, ranges: [] };
    const starred = finderOptionHtml(star, 0, false);
    assert.ok(starred.includes('aria-keyshortcuts="S"') && starred.includes('<kbd>S</kbd>'), starred);
    assert.ok(finderOptionHtml(star, 0, true).includes('aria-label="Star this answer, Prompt #1"'));
    const saved = { entry: { group: 'Saved searches', label: 'Kafka', hint: '', keys: '', icon: 'search' }, ranges: [] };
    assert.ok(finderOptionHtml(saved, 1, true).includes('aria-label="Kafka, Saved search"'));
    assert.ok(finderOptionHtml(saved, 1, true).includes('search-icon'));
    const plain = finderOptionHtml({ entry: { group: 'Create', label: 'New note', hint: '', keys: '', icon: '' },
        ranges: [] }, 2, false);
    assert.ok(plain.includes('<span class="finder-icon"></span>') && !plain.includes('aria-keyshortcuts'), plain);
});

test('Quick actions: the places carry the sidebar\u2019s icons', () => {
    const { finderEntries } = render;
    const all = finderEntries({ view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-06',
        chats: 3, secrets: 1, trash: 1, workspaces: [{ id: 1, name: 'shop-api', promptCount: 3, noteCount: 1 }],
        savedSearches: [{ id: 7, name: 'Kafka retries' }], templates: [{ id: 3, name: 'Code review' }], sources: [],
        models: [], tags: [], windowTitle: '', windowActions: [] });
    const icons = Object.fromEntries(all.filter(e => e.icon).map(e => [e.label, e.icon]));
    assert.deepEqual(icons, { Conversations: 'conversation', Starred: 'star', Reminders: 'bell',
        'Read by AI tools': 'aiShown', Code: 'code', Highlights: 'highlight', 'Prompt library': 'template',
        'Your 2026': 'year', 'Keys and passwords': 'key', 'Recently deleted': 'trash', 'Notes in shop-api': 'folder',
        'Kafka retries': 'search', 'Code review': 'template', 'Dark theme': 'moon', 'Show the sidebar': 'sidebar' });
    assert.ok(all.every(e => typeof e.icon === 'string'));
});

test('Shortcuts: keys as the keyboard shows them, on Windows and on a Mac', () => {
    const { keyCaps, shortcutsHtml } = render;
    assert.deepEqual(keyCaps('Control+K'), ['Ctrl', 'K']);
    assert.deepEqual(keyCaps('Control+K', true), ['\u2318', 'K']);
    assert.deepEqual(keyCaps('ArrowLeft'), ['\u2190']);
    assert.deepEqual(keyCaps('Escape'), ['Esc']);
    assert.deepEqual(keyCaps('PageDown'), ['Page Down']);
    assert.deepEqual(keyCaps('Shift+Enter', true), ['Shift', 'Enter']);
    assert.deepEqual(keyCaps('Control+/'), ['Ctrl', '/']);
    assert.deepEqual(keyCaps('?'), ['?']);
    const sheet = shortcutsHtml();
    assert.ok(sheet.includes('<kbd>Ctrl</kbd>+<kbd>K</kbd>'), sheet);
    assert.ok(sheet.includes('<kbd>?</kbd> or <kbd>Ctrl</kbd>+<kbd>/</kbd>'), sheet);
    assert.ok(sheet.includes('<kbd>N</kbd> <kbd>P</kbd>'), sheet);
    assert.ok(shortcutsHtml(true).includes('<kbd>\u2318</kbd>+<kbd>K</kbd>'));
    assert.ok(!sheet.includes('<script'));
});

test('Shortcuts: every key the app answers to is on the keyboard shortcuts sheet', () => {
    const { SHORTCUTS } = render;
    const listed = new Set(SHORTCUTS.flatMap(group => group.keys.flatMap(k => k.keys)));
    const sources = ['app.js', 'index.html'].map(name => readFileSync(resolve(STATIC, name), 'utf8')).join('\n');
    const used = [...sources.matchAll(/aria-keyshortcuts['"]?\s*[=:]\s*['"]([^'"$]+)['"]/g)]
        .flatMap(m => m[1].split(' '));
    for (const key of ['Control+K', '/', 'Control+Z', 'Control+Enter', 'S', 'M', 'C', 'H', 'F', 'N', 'P']) {
        assert.ok(used.includes(key), `${key} is not declared anywhere`);
    }
    for (const key of used) assert.ok(listed.has(key), `${key} is not on the keyboard shortcuts sheet`);
    for (const key of ['ArrowLeft', 'ArrowRight', '?', 'Control+/', 'Escape']) assert.ok(listed.has(key), key);
});

test('Find in a conversation: the words as one pattern, the longest first, nothing in them special', () => {
    const { findTermsPattern } = render;
    assert.equal(findTermsPattern([]), null);
    assert.equal(findTermsPattern(undefined), null);
    const words = findTermsPattern(['retry', 'retry topic', 'a.b', '100%']);
    assert.deepEqual('A Retry Topic, retry, axb, a.b and 100%'.match(words), ['Retry Topic', 'retry', 'a.b', '100%']);
    assert.deepEqual('(x) [y] {z} a|b'.match(findTermsPattern(['(x)', '[y]', '{z}', 'a|b'])), ['(x)', '[y]', '{z}', 'a|b']);
    assert.deepEqual('\u00c9l dijo \u00c9L'.match(findTermsPattern(['\u00e9l'])), ['\u00c9l', '\u00c9L']);
});

test('Find in a conversation: the words marked in a question, the rest escaped', () => {
    const { markTermsHtml } = render;
    assert.equal(markTermsHtml('Use <b> & Kafka', ['kafka', '<b>']), 'Use <mark>&lt;b&gt;</mark> &amp; <mark>Kafka</mark>');
    assert.equal(markTermsHtml('No words <i>', []), 'No words &lt;i&gt;');
    assert.equal(markTermsHtml('', ['x']), '');
    assert.equal(markTermsHtml(null, ['x']), '');
});

test('Find in a conversation: Enter goes to the next question with the words, Shift+Enter to the one before', () => {
    const { findSteps } = render;
    const items = [{ id: 11, position: 1 }, { id: 12, position: 2 }, { id: 14, position: 4 }];
    assert.deepEqual(findSteps(items, 3), { index: -1, next: 14, prev: 12 });
    assert.deepEqual(findSteps(items, 2), { index: 1, next: 14, prev: 11 });
    assert.deepEqual(findSteps(items, 4), { index: 2, next: 11, prev: 12 }); // after the last: back to the first
    assert.deepEqual(findSteps(items, 1), { index: 0, next: 12, prev: 14 }); // before the first: round to the last
    assert.deepEqual(findSteps(items, 9), { index: -1, next: 11, prev: 14 });
    assert.deepEqual(findSteps([{ id: 5, position: 5 }], 5), { index: 0, next: null, prev: null }); // only this one
    assert.deepEqual(findSteps([{ id: 5, position: 5 }], 3), { index: -1, next: 5, prev: 5 });
    assert.deepEqual(findSteps([], 3), { index: -1, next: null, prev: null });
    assert.deepEqual(findSteps(undefined, 3), { index: -1, next: null, prev: null });
});

test('Find in a conversation: what the count beside the box says', () => {
    const { findSummary, findMoreLine } = render;
    assert.equal(findSummary(null), '');
    assert.equal(findSummary({ matches: 0, index: -1 }), 'Not found');
    assert.equal(findSummary({ matches: 3, index: 1 }), '2 of 3');
    assert.equal(findSummary({ matches: 3, index: -1 }), '3 found');
    assert.equal(findSummary({ matches: 1204, index: 9 }), '10 of 1,204');
    assert.equal(findSummary({ matches: 1204, index: -1 }), '1,204 found');
    assert.equal(findMoreLine({ matches: 640, items: new Array(200) }),
        'The first 200 of 640 are listed: add a word to narrow them down.');
    assert.equal(findMoreLine({ matches: 3, items: new Array(3) }), '');
    assert.equal(findMoreLine(null), '');
});

test('Find in a conversation: the list of the questions that have the words', () => {
    const { findListHtml } = render;
    const result = { terms: ['kafka'], matches: 2, items: [
        { id: 11, position: 1, createdAt: '2026-12-01T10:00:00Z', prompt: 'How do I retry a <Kafka> consumer?',
            snippet: '\u2026use a [[HL]]Kafka[[/HL]] topic & retry\u2026', starredAt: null },
        { id: 14, position: 4, createdAt: '2026-12-01T10:12:00Z', prompt: 'Kafka Streams?', snippet: null,
            starredAt: '2026-12-02T08:00:00Z' },
    ] };
    const html = findListHtml(result, 14);
    const [first, second] = html.split('<li>').slice(1);
    assert.ok(first.includes('data-find-go="11"') && second.includes('data-find-go="14"'), html);
    assert.ok(first.includes('<span class="thread-n">1</span>') && second.includes('<span class="thread-n">4</span>'), html);
    assert.ok(first.includes('How do I retry a &lt;<mark>Kafka</mark>&gt; consumer?'), first);
    assert.ok(first.includes('<span class="find-snippet">\u2026use a <mark>Kafka</mark> topic &amp; retry\u2026</span>'), first);
    assert.ok(!second.includes('find-snippet'), 'only the question has the words: no snippet');
    assert.equal((html.match(/aria-current="true"/g) ?? []).length, 1);
    assert.ok(/data-find-go="14" aria-current="true"/.test(second), second);
    assert.ok(second.includes('star-icon') && !first.includes('star-icon'), 'the starred one shows its star');
    assert.ok(first.includes('class="thread-time"'), first);
    assert.equal(findListHtml({ terms: ['x'], matches: 0, items: [] }, 1), '');
    assert.equal(findListHtml(null, 1), '');
});

test('Find in a conversation: its keys are on the keyboard shortcuts sheet', () => {
    const { SHORTCUTS, shortcutsHtml } = render;
    const chat = SHORTCUTS.find(group => group.where === 'In an open chat');
    assert.ok(chat.keys.some(k => k.keys.includes('/') && /Find in this conversation/.test(k.what)), chat.keys);
    const find = SHORTCUTS.find(group => group.where === 'Finding in a conversation');
    assert.deepEqual(find.keys.map(k => k.keys.join(' ')), ['Enter', 'Shift+Enter', 'Escape']);
    assert.ok(shortcutsHtml().includes('<kbd>Shift</kbd>+<kbd>Enter</kbd>'));
});

test('Conversation titles: a card names its conversation, also to a screen reader', () => {
    const { conversationLineHtml } = render;
    assert.equal(conversationLineHtml(null), '');
    assert.equal(conversationLineHtml(undefined), '');
    assert.equal(conversationLineHtml('   '), '');
    const html = conversationLineHtml('Kafka <retry> & backoff');
    assert.ok(html.startsWith('<p class="card-conv" data-act="open">'), html);
    assert.ok(html.includes('<span class="sr-only">Conversation: </span>'), html);
    assert.ok(html.includes('<span class="card-conv-name">Kafka &lt;retry&gt; &amp; backoff</span>'), html);
    assert.ok(html.includes('aria-hidden="true"'), 'the icon is not read out');
    assert.ok(!html.includes('<retry>'));
});

test('Conversation titles: the thread bar says the name and where the question is in it', () => {
    const { threadPlaceHtml } = render;
    const thread = { kind: 'conversation', position: 5, total: 320 };
    assert.equal(threadPlaceHtml('Conversation \u00b7 5 of 320', thread, 'Kafka & co'),
        '<span class="thread-title">Kafka &amp; co</span> \u00b7 5 of 320');
    assert.equal(threadPlaceHtml('Conversation \u00b7 5 of 320', thread, null), 'Conversation \u00b7 5 of 320');
    assert.equal(threadPlaceHtml('Conversation \u00b7 5 of 320', thread, '  '), 'Conversation \u00b7 5 of 320');
    assert.equal(threadPlaceHtml('Same <session> \u00b7 2 of 3', { kind: 'session', position: 2, total: 3 }, 'A name'),
        'Same &lt;session&gt; \u00b7 2 of 3', 'a session has no name of its own');
});

test('Conversation titles: what the page says after a rename', () => {
    const { renamedMessage } = render;
    assert.equal(renamedMessage('Kafka retries'), 'Named \u201cKafka retries\u201d');
    assert.equal(renamedMessage(null), 'Name removed');
});

test('Conversations: "Conversations" lists every workspace, and a workspace picked there lists its own', () => {
    assert.deepEqual(render.sidebarTarget({ view: 'prompts', starred: true }, { view: 'conversations', ws: '' }),
        { view: 'conversations', workspaceId: null, notebookId: null, starred: false });
    assert.deepEqual(render.sidebarTarget({ view: 'conversations', starred: false }, { view: 'prompts', ws: '7' }),
        { view: 'conversations', workspaceId: 7, notebookId: null, starred: false });
});

test('Conversations: a span of time says the day once, and the times only within one day', () => {
    const { conversationSpan } = render;
    const span = (a, b, zone = 'UTC') => conversationSpan(a, b, zone).replace(/\s/g, ' ');
    assert.equal(span('2026-12-06T10:02:00Z', '2026-12-06T10:02:00Z'), 'Dec 6, 2026, 10:02 AM');
    assert.equal(span('2026-12-06T10:02:00Z', '2026-12-06T13:40:00Z'), 'Dec 6, 2026, 10:02 AM – 1:40 PM');
    assert.equal(span('2026-11-02T10:02:00Z', '2026-12-06T13:40:00Z'), 'Nov 2 – Dec 6, 2026');
    assert.equal(span('2025-12-30T10:02:00Z', '2026-01-02T13:40:00Z'), 'Dec 30, 2025 – Jan 2, 2026');
    // the day is the reader's own: 20:00 and 01:00 UTC are two days in London but one morning in India
    assert.equal(span('2026-12-06T20:00:00Z', '2026-12-07T01:00:00Z', 'Europe/London'), 'Dec 6 – 7, 2026');
    assert.equal(span('2026-12-06T20:00:00Z', '2026-12-07T01:00:00Z', 'Asia/Kolkata'), 'Dec 7, 2026, 1:30 – 6:30 AM');
});

const CONVERSATION = { kind: 'conversation', workspaceId: 1, workspace: 'shop <api>', conversationId: 'c1',
    title: 'Kafka <retry> & backoff', question: 'How do I retry a <Kafka> consumer?', firstId: 12, lastId: 40,
    questions: 3, starred: 1, source: 'chatgpt-export', startedAt: '2026-12-01T10:00:00Z',
    lastAt: '2026-12-01T10:09:00Z' };

test('Conversations: a card names the conversation, says its size, tool and days, and opens it at either end', () => {
    const { conversationCardHtml } = render;
    const html = conversationCardHtml(CONVERSATION, 'UTC').replace(/\s+/g, ' ');
    assert.ok(html.includes('<span class="card-ws">shop &lt;api&gt;</span>'), html);
    assert.ok(html.includes('3 questions · ChatGPT (imported) · Dec 1, 2026, 10:00 – 10:09 AM · 1 starred'), html);
    assert.ok(html.includes('<span class="sr-only">Conversation: </span><span class="conv-name-text">Kafka &lt;retry&gt; '
        + '&amp; backoff</span>'), html);
    assert.ok(html.includes('<span class="sr-only">First question: </span><span class="conv-first-text">How do I retry '
        + 'a &lt;Kafka&gt; consumer?</span>'), html);
    assert.ok(html.includes('id="conv-12"'), html);
    assert.ok(html.includes('data-act="open-first" aria-describedby="conv-12">Open</button>'), html);
    assert.ok(html.includes('data-act="open-last" aria-describedby="conv-12">Last question</button>'), html);
    assert.ok(html.includes('aria-hidden="true"'), 'the icon is not read out');
    assert.ok(!html.includes('<retry>') && !html.includes('<Kafka>') && !html.includes('<api>'), html);
});

test('Conversations: a session goes by its first question, and a question on its own has no last question', () => {
    const { conversationCardHtml } = render;
    const session = conversationCardHtml({ ...CONVERSATION, kind: 'session', conversationId: null, title: null,
        question: 'Set up <the> project', questions: 12, starred: 0, source: 'claude-code-mcp',
        startedAt: '2026-12-06T10:02:00Z', lastAt: '2026-12-06T13:40:00Z' }, 'UTC').replace(/\s+/g, ' ');
    assert.ok(session.includes('Session · 12 questions · Claude Code · Dec 6, 2026, 10:02 AM – 1:40 PM'), session);
    assert.ok(session.includes('<span class="conv-name-text">Set up &lt;the&gt; project</span>'), session);
    assert.ok(!session.includes('First question') && !session.includes('Conversation: '), session);
    assert.ok(!session.includes('starred'), session);
    assert.ok(session.includes('data-act="open-last"'), session);
    const single = conversationCardHtml({ ...CONVERSATION, kind: 'single', conversationId: null, title: '  ',
        question: '', questions: 1, starred: 0, firstId: 7, lastId: 7, startedAt: '2026-12-06T10:02:00Z',
        lastAt: '2026-12-06T10:02:00Z' }, 'UTC').replace(/\s+/g, ' ');
    assert.ok(single.includes('1 question · ChatGPT (imported) · Dec 6, 2026, 10:02 AM'), single);
    assert.ok(single.includes('<span class="conv-name-text">Untitled question</span>'), single);
    assert.ok(!single.includes('open-last') && !single.includes('First question'), single);
});

test('a card button is found again after the list behind a window was drawn anew', () => {
    const { cardButtonSelector } = render;
    assert.equal(cardButtonSelector({ first: '12', last: '40' }, 'open-last'),
        '#results .card[data-first="12"] [data-act="open-last"]');
    assert.equal(cardButtonSelector({ id: '7' }, 'open'), '#results .card[data-id="7"] [data-act="open"]');
    assert.equal(cardButtonSelector({ block: '3' }, 'copy-code'), '#results .card[data-block="3"] [data-act="copy-code"]');
    assert.equal(cardButtonSelector({ first: '12' }, undefined), null, 'not a button of the card');
    assert.equal(cardButtonSelector({}, 'open'), null);
    assert.equal(cardButtonSelector({ id: '7"] *' }, 'open'), null, 'nothing but a number');
    assert.equal(cardButtonSelector({ id: '7' }, 'open"] *'), null);
});

test('Conversations: the count above the list, and what an empty list offers', () => {
    const { conversationStats, conversationsEmptyHtml } = render;
    assert.equal(conversationStats({ total: 1, q: '', workspace: '' }), '1 conversation');
    assert.equal(conversationStats({ total: 1234, q: 'kafka', workspace: 'shop-api' }),
        '1,234 conversations for “kafka” in shop-api');
    const none = conversationsEmptyHtml({ q: '<b>kafka</b>', workspace: 'shop-api' });
    assert.ok(none.includes('No conversation matches “&lt;b&gt;kafka&lt;/b&gt;”'), none);
    assert.ok(none.includes('name or its first question'), none);
    assert.ok(none.includes('data-suggest="search-chats"') && none.includes('data-suggest="all"'), none);
    assert.ok(!none.includes('<b>kafka'), none);
    const fresh = conversationsEmptyHtml({ q: '', workspace: '' });
    assert.ok(fresh.includes('No conversations yet'), fresh);
    assert.ok(!fresh.includes('data-suggest'), fresh);
    const here = conversationsEmptyHtml({ q: '', workspace: 'blog' });
    assert.ok(here.includes('No conversations in this workspace yet') && here.includes('data-suggest="all"'), here);
});

const READ_TURN = { position: 3, id: 42, createdAt: '2026-12-01T10:02:00Z', model: 'gpt-5 <b>',
    starredAt: '2026-12-02T00:00:00Z', prompt: 'How do I **retry**?', response: 'Use a `retry topic`.',
    promptCut: 0, responseCut: 0 };

test('Reading on one page: a question with its answer, numbered, its day, time, model and star', () => {
    const { readerTurnHtml } = render;
    const html = readerTurnHtml(READ_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(html.includes('data-pos="3"') && html.includes('data-id="42"'), html);
    assert.ok(html.includes('data-day="2026-12-01"') && html.includes('aria-labelledby="read-q-3"'), html);
    assert.ok(html.includes('id="read-q-3" tabindex="-1">Question 3</h4>'), html);
    assert.ok(html.includes('<h3 class="read-day">Tuesday, December 1, 2026</h3>'), html);
    assert.ok(html.includes('10:02 AM') && html.includes('gpt-5 &lt;b&gt;') && !html.includes('gpt-5 <b>'), html);
    assert.ok(html.includes('star-icon') && html.includes('<span class="sr-only">Starred</span>'), html);
    assert.ok(html.includes('<strong>retry</strong>') && html.includes('<code>retry topic</code>'), html);
    assert.ok(html.includes('data-read-open="42"') && html.includes('>Open chat</button>'), html);
    assert.ok(!html.includes('read-cut'), html);
    const plain = readerTurnHtml({ ...READ_TURN, starredAt: null, model: null, response: '' }, 'Asia/Kolkata');
    assert.ok(plain.includes('3:32 PM') && !plain.includes('star-icon') && plain.includes('No answer stored'), plain);
});

test('Reading on one page: a question or an answer too long for a part says how much more there is', () => {
    const { readerTurnHtml, readerCutLine } = render;
    assert.equal(readerCutLine(READ_TURN), '');
    assert.equal(readerCutLine({ ...READ_TURN, responseCut: 12345 }),
        'The answer goes on for 12,345 more characters: open the chat to read all of it.');
    assert.equal(readerCutLine({ ...READ_TURN, promptCut: 1, responseCut: 20 }),
        'The question goes on for 1 more character and the answer for 20 more: open the chat to read all of it.');
    assert.equal(readerCutLine({ ...READ_TURN, promptCut: 7 }),
        'The question goes on for 7 more characters: open the chat to read all of it.');
    const cut = readerTurnHtml({ ...READ_TURN, responseCut: 5 }, 'UTC');
    assert.ok(cut.includes('<p class="read-cut">The answer goes on for 5 more characters'), cut);
    assert.equal(cut.match(/data-read-open="42"/g).length, 2, 'Open chat right beside the line too');
});

test('Reading on one page: days, the reading line and what the page holds', () => {
    const { readerDayKey, dayStarts, readerCurrent, readerShown } = render;
    assert.equal(readerDayKey('2026-12-01T23:30:00Z', 'UTC'), '2026-12-01');
    assert.equal(readerDayKey('2026-12-01T23:30:00Z', 'Asia/Kolkata'), '2026-12-02');
    assert.deepEqual(dayStarts(['a', 'a', 'b', 'b', 'a']), [true, false, true, false, true]);
    assert.deepEqual(dayStarts([]), []);
    assert.equal(readerCurrent([0, 100, 250], 120), 1);
    assert.equal(readerCurrent([0, 100, 250], 100), 1, 'a question whose top is on the line is the one being read');
    assert.equal(readerCurrent([0, 100, 250], 99), 0);
    assert.equal(readerCurrent([0, 100, 250], -5), 0);
    assert.equal(readerCurrent([0, 100, 250], 1000), 2);
    assert.equal(readerCurrent([], 50), -1);
    assert.equal(readerShown(3, 7, 12), 'Questions 3–7 of 12');
    assert.equal(readerShown(5, 5, 12), 'Question 5 of 12');
    assert.equal(readerShown(110, 130, 130), 'Questions 110–130 of 130', 'the end of it is not all of it');
    assert.equal(readerShown(1, 1200, 1200), 'All 1,200 questions');
    assert.equal(readerShown(1, 1, 1), 'Question 1 of 1');
});

test('Reading on one page: the outline lists every question by day, the one being read marked', () => {
    const { readerOutlineHtml } = render;
    const items = [{ position: 1, id: 10, createdAt: '2026-12-01T10:00:00Z', prompt: 'First <q>', starredAt: null },
        { position: 2, id: 11, createdAt: '2026-12-01T23:30:00Z', prompt: 'Second', starredAt: '2026-12-03T00:00:00Z' },
        { position: 3, id: 12, createdAt: '2026-12-02T08:00:00Z', prompt: 'Third', starredAt: null }];
    const utc = readerOutlineHtml(items, 2, 'UTC').replace(/\s+/g, ' ');
    assert.equal(utc.match(/class="read-toc-day"/g).length, 2, utc);
    assert.ok(utc.indexOf('Tue, Dec 1, 2026') < utc.indexOf('First'), utc);
    assert.ok(utc.indexOf('Wed, Dec 2, 2026') > utc.indexOf('Second'), utc);
    assert.ok(utc.includes('data-read-go="2" aria-current="true"'), utc);
    assert.ok(!utc.includes('data-read-go="1" aria-current'), utc);
    assert.ok(utc.includes('First &lt;q&gt;') && !utc.includes('<q>'), utc);
    assert.ok(utc.includes('<span class="thread-n">3</span>'), utc);
    assert.equal((utc.match(/star-icon/g) ?? []).length, 1, utc);
    assert.ok(utc.includes('<span class="sr-only">, starred</span>'), utc);
    const india = readerOutlineHtml(items, 1, 'Asia/Kolkata');
    assert.ok(india.indexOf('Wed, Dec 2, 2026') < india.indexOf('Second'), 'asked on the 2nd there');
    assert.equal(readerOutlineHtml([], 1, 'UTC'), '');
});

test('Reading on one page: the outline filter keeps the questions with every word typed, accents aside', () => {
    const { readerFilter } = render;
    const items = [{ position: 1, prompt: 'Café in Berlin' }, { position: 2, prompt: 'Cafe only' },
        { position: 3, prompt: 'Berlin only' }];
    assert.deepEqual(readerFilter(items, 'CAFE  ber').map(i => i.position), [1]);
    assert.deepEqual(readerFilter(items, 'only').map(i => i.position), [2, 3]);
    assert.deepEqual(readerFilter(items, 'tokyo'), []);
    assert.equal(readerFilter(items, '   '), items);
    assert.equal(readerFilter(items, ''), items);
});

test('Reading on one page: the title is the name, else the first question, and the line under it', () => {
    const { readerTitle, readerMeta, conversationSpan, toolName } = render;
    assert.equal(readerTitle({ title: '  Kafka retries  ' }, 'x'), 'Kafka retries');
    assert.equal(readerTitle({ title: null }, 'How do I\n retry   a consumer?'), 'How do I retry a consumer?');
    assert.ok(readerTitle({ title: '' }, 'word '.repeat(60)).length <= 91);
    assert.equal(readerTitle({ title: null }, ''), 'Conversation');
    const part = { kind: 'conversation', questions: 5, source: 'chatgpt-import', startedAt: '2026-12-01T10:00:00Z',
        lastAt: '2026-12-02T09:00:00Z', workspace: 'alpha <x>' };
    assert.equal(readerMeta(part, 'UTC'), ['Conversation', '5 questions', toolName('chatgpt-import'),
        conversationSpan(part.startedAt, part.lastAt, 'UTC'), 'alpha &lt;x&gt;'].join(' · '));
    assert.ok(readerMeta({ ...part, kind: 'session' }, 'UTC').startsWith('Session · 5 questions'));
    assert.ok(readerMeta({ ...part, kind: 'single', questions: 1 }, 'UTC').startsWith('1 question · '));
});

test('Reading on one page: R in an open chat, N and P while reading', () => {
    const { SHORTCUTS, actionName } = render;
    const chat = SHORTCUTS.find(group => group.where === 'In an open chat');
    assert.ok(chat.keys.some(k => k.keys.includes('R') && /one page/.test(k.what)));
    const reading = SHORTCUTS.find(group => group.where === 'Reading a conversation');
    assert.ok(reading.keys.some(k => k.keys.join() === 'N,P'), JSON.stringify(reading));
    assert.ok(reading.keys.some(k => k.keys.includes('/')), JSON.stringify(reading));
    assert.equal(actionName({ text: 'Read on one page', keys: 'R' }), 'Read the whole conversation on one page');
});

// ---------------------------------------------------------------- the dark theme

const STYLES = readFileSync(resolve(STATIC, 'styles.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');

/** The custom properties the first rule with exactly this selector sets: {'--name': 'value'}. */
function cssVars(selector) {
    const at = STYLES.indexOf(`${selector} {`);
    assert.ok(at >= 0, `no rule ${selector}`);
    const body = STYLES.slice(STYLES.indexOf('{', at) + 1, STYLES.indexOf('}', at));
    return Object.fromEntries([...body.matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)].map(m => [m[1], m[2].trim()]));
}

/** A theme's colour of a custom property, var() followed: the light rule's, or the dark rule's over it. */
function themeColours(dark) {
    const vars = { ...cssVars(':root'), ...(dark ? cssVars(':root[data-theme="dark"]') : {}) };
    const colour = (name, seen = []) => {
        assert.ok(vars[name] !== undefined, `${name} is not set`);
        assert.ok(!seen.includes(name), `${name} refers to itself`);
        const ref = /^var\((--[\w-]+)\)$/.exec(vars[name]);
        return ref ? colour(ref[1], [...seen, name]) : vars[name];
    };
    return name => colour(name);
}

/** WCAG 2 contrast of two #rgb or #rrggbb colours. */
function contrast(a, b) {
    const luminance = hex => {
        const h = hex.length === 4 ? hex.slice(1).replace(/./g, c => c + c) : hex.slice(1);
        const [r, g, bl] = [0, 2, 4].map(i => parseInt(h.slice(i, i + 2), 16) / 255)
            .map(c => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
        return 0.2126 * r + 0.7152 * g + 0.0722 * bl;
    };
    const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
    return (hi + 0.05) / (lo + 0.05);
}

test('Dark theme: the computer\'s theme until another is picked, kept only while it differs from the computer\'s', () => {
    const { themeFor, nextThemeChoice, THEME_KEY } = render;
    assert.equal(THEME_KEY, 'promptbackup.theme');
    assert.equal(themeFor(null, false), 'light');
    assert.equal(themeFor(null, true), 'dark');
    assert.equal(themeFor('dark', false), 'dark');
    assert.equal(themeFor('light', true), 'light');
    assert.equal(themeFor('sepia', true), 'dark'); // anything else stored: the computer's
    assert.equal(themeFor('sepia', false), 'light');
    // the switch shows the other theme; it is remembered only when it is not the computer's anyway
    assert.equal(nextThemeChoice('light', false), 'dark');
    assert.equal(nextThemeChoice('dark', false), null);
    assert.equal(nextThemeChoice('dark', true), 'light');
    assert.equal(nextThemeChoice('light', true), null);
});

test('Dark theme: theme.js picks the same theme as the app, before anything is drawn', () => {
    const { themeFor, THEME_KEY } = render;
    const code = readFileSync(resolve(STATIC, 'theme.js'), 'utf8');
    for (const stored of [null, 'dark', 'light', 'sepia', 'storage off']) {
        for (const systemDark of [false, true]) {
            const root = { dataset: {} };
            vm.runInNewContext(code, {
                document: { documentElement: root },
                localStorage: { getItem: key => {
                    if (stored === 'storage off') throw new Error('The storage is switched off');
                    return key === THEME_KEY ? stored : null;
                } },
                matchMedia: query => ({ matches: systemDark && query === '(prefers-color-scheme: dark)' }),
            });
            assert.equal(root.dataset.theme, themeFor(stored === 'storage off' ? null : stored, systemDark),
                `${stored}, computer ${systemDark ? 'dark' : 'light'}`);
        }
    }
});

test('Dark theme: the page runs theme.js before its styles, and the top bar has the switch', () => {
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const head = html.slice(0, html.indexOf('</head>'));
    const script = head.indexOf('<script src="/theme.js"></script>'); // no defer, async or module: it runs at once
    assert.ok(script > 0 && script < head.indexOf('<link rel="stylesheet"'), 'theme.js comes before the stylesheet');
    const button = /<button[^>]*id="theme-btn"[^>]*>/.exec(html)?.[0];
    assert.ok(button, 'the switch in the top bar');
    assert.match(button, /aria-pressed="false"/);
    assert.match(button, /aria-label="Dark theme"/);
    assert.match(button, /title="Dark theme"/); // the same words: a screen reader hears them once
});

test('Dark theme: every colour of the light theme has a dark one, for the screen only', () => {
    const light = cssVars(':root');
    const dark = cssVars(':root[data-theme="dark"]');
    const literal = value => /^#[0-9a-f]{3,8}$/i.test(value) || /^rgba?\(/.test(value) || /^\d+, *\d+, *\d+$/.test(value);
    assert.deepEqual(Object.keys(light).filter(name => literal(light[name]) && !(name in dark)), []);
    // native parts (scroll bars, date pickers, checkboxes) turn dark too; a printed page keeps the light colours
    assert.match(STYLES, /@media screen\s*\{\s*:root\[data-theme="dark"\]\s*\{[^}]*color-scheme:\s*dark;/);
    // the page's colour is never the colour of words: words on a teal fill are --on-fill, white in both themes
    assert.deepEqual(STYLES.match(/(?:^|[\s;{])(?:color|outline)\s*:[^;]*var\(--white\)/g), null);
});

test('Dark theme: words, lines and focus rings stand out as much as WCAG AA asks', () => {
    const BOTH = [
        ['--text', '--white', 4.5], ['--text', '--teal-50', 4.5], ['--text', '--teal-100', 4.5],
        ['--text', '--teal-200', 4.5], ['--teal-700', '--white', 4.5], ['--teal-700', '--teal-50', 4.5],
        ['--teal-700', '--teal-100', 4.5], ['--teal-800', '--white', 4.5], ['--teal-800', '--teal-50', 4.5],
        ['--teal-800', '--teal-100', 4.5], ['--danger', '--white', 4.5], ['--danger', '--danger-soft', 4.5],
        ['--warn-text', '--white', 4.5], ['--warn-text', '--warn-soft', 4.5], ['--banner-text', '--banner', 4.5],
        ['--text', '--hl', 4.5], ['--text', '--hl-soft', 4.5], ['--text', '--diff', 4.5],
        ['--diff-edge', '--white', 3], ['--star-edge', '--white', 3], ['--teal-500', '--white', 3],
        ['--teal-500', '--teal-50', 3], ['--on-fill', '--fill-strong', 4.5], ['--on-fill', '--fill-stronger', 4.5],
        ['--on-fill', '--pop', 4.5], ['--hl-pen', '--pop', 3], ['--heat-text-1', '--heat-1', 4.5],
        ['--heat-text-2', '--heat-2', 4.5], ['--heat-text-3', '--heat-3', 4.5], ['--heat-text-4', '--heat-4', 4.5],
    ];
    // the light theme's original palette is softer here (muted words 3.9:1, white on teal-500/600 3.7-4.3:1, a pale
    // focus ring); the dark theme meets AA from the start
    const DARK_ONLY = [
        ['--muted', '--white', 4.5], ['--muted', '--teal-50', 4.5], ['--on-fill', '--bar', 4.5],
        ['--on-fill', '--fill', 4.5], ['--on-fill', '--fill-hover', 4.5], ['--on-fill', '--fill-active', 4.5],
        ['--ring', '--white', 3], ['--ring', '--teal-50', 3], ['--bar-ring', '--bar', 3],
    ];
    for (const [dark, pairs] of [[false, BOTH], [true, [...BOTH, ...DARK_ONLY]]]) {
        const colour = themeColours(dark);
        const low = pairs.map(([fore, back, least]) => ({ fore, back, least, ratio: contrast(colour(fore), colour(back)) }))
            .filter(p => p.ratio < p.least).map(p => `${p.fore} on ${p.back}: ${p.ratio.toFixed(2)}:1`);
        assert.deepEqual(low, [], dark ? 'the dark theme' : 'the light theme');
    }
});

test('Dark theme: the light theme keeps the colours of its design, now by role', () => {
    const colour = themeColours(false);
    const roles = ['--bar', '--bar-ring', '--fill', '--fill-hover', '--fill-active', '--fill-strong', '--fill-stronger',
        '--pop', '--hl-pen', '--ring', '--on-fill', '--heat-1', '--heat-2', '--heat-3', '--heat-4', '--heat-text-1',
        '--heat-text-3'];
    assert.deepEqual(Object.fromEntries(roles.map(role => [role, colour(role)])), {
        '--bar': '#00897b', '--bar-ring': '#80cbc4', '--fill': '#009688', '--fill-hover': '#00897b',
        '--fill-active': '#00897b', '--fill-strong': '#00796b', '--fill-stronger': '#00695c', '--pop': '#004d40',
        '--hl-pen': '#ffe8a3', '--ring': '#e0f2f1', '--on-fill': '#ffffff', '--heat-1': '#b2dfdb',
        '--heat-2': '#80cbc4', '--heat-3': '#00796b', '--heat-4': '#004d40', '--heat-text-1': '#004d40',
        '--heat-text-3': '#ffffff',
    });
});

test('Dark theme: Quick actions switches to the other theme', () => {
    const { finderEntries } = render;
    const screen = { view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-07', chats: 3,
        secrets: 0, trash: 0, workspaces: [], savedSearches: [], templates: [], sources: [], models: [], tags: [],
        windowTitle: '', windowActions: [], theme: 'light' };
    const look = list => list.filter(e => e.group === 'Appearance');
    const [toDark] = look(finderEntries(screen));
    assert.equal(toDark.label, 'Dark theme');
    assert.deepEqual(toDark.action, { theme: 'switch' });
    assert.match(toDark.words, /dark mode/);
    assert.match(toDark.words, /night/);
    assert.deepEqual(look(finderEntries({ ...screen, theme: 'dark' })).map(e => e.label),
        ['Light theme', 'Show the sidebar']);
});

test('Questions only: a folded answer shows its first line, without Markdown signs, and how long it is', () => {
    const { answerPeek, readerPeekText } = render;
    assert.deepEqual(answerPeek('Use a **retry** topic.\n\nThen a dead-letter topic.'),
        { line: 'Use a retry topic.', words: 9 });
    assert.equal(answerPeek('## The __short__ answer\n\nText').line, 'The short answer');
    assert.equal(answerPeek('- [x] Done: see [the docs](https://x.dev) and ![chart](/a.png)').line,
        'Done: see the docs and chart');
    assert.equal(answerPeek('> > Quoted *words* here').line, 'Quoted words here');
    assert.equal(answerPeek('1. Run `npm test` first').line, 'Run npm test first');
    assert.equal(answerPeek('\n\n---\n\n   Text after a rule').line, 'Text after a rule');
    assert.equal(answerPeek('* * *\nAfter a starred rule').line, 'After a starred rule');
    assert.equal(answerPeek('_Note:_ read this').line, 'Note: read this');
    assert.equal(answerPeek("Don't stop").words, 2, 'a word with an apostrophe is one word');
    assert.equal(answerPeek('| Name | Value |\n|---|:-:|\n| a | b |').line, 'Name Value');
    assert.equal(answerPeek('```js\nconst a = 1;\n```\nThe code sets a.').line, 'The code sets a.',
        'words before code');
    assert.equal(answerPeek('~~~bash\nnpm install\n~~~').line, 'npm install', 'only code: its first line');
    assert.equal(answerPeek('```\n\nx = 1').line, 'x = 1', 'a block left open');
    assert.equal(answerPeek('snake_case_name and 2*3*4 stay').line, 'snake_case_name and 2*3*4 stay');
    assert.equal(answerPeek('x*y* and my_var_ stay').line, 'x*y* and my_var_ stay',
        'signs inside words are no italics');
    const long = answerPeek('word '.repeat(100)).line;
    assert.ok(long.length <= 141 && long.endsWith('…'), long);
    assert.deepEqual(answerPeek(''), { line: '', words: 0 });
    assert.deepEqual(answerPeek(null), { line: '', words: 0 });
    assert.ok(answerPeek('東京は日本の首都です。').words >= 3, 'words without spaces count too');
    assert.equal(readerPeekText('Use a `retry topic`.'), 'Use a retry topic. · 4 words');
    assert.equal(readerPeekText('Yes'), 'Yes · 1 word');
    assert.equal(readerPeekText('word '.repeat(1500), 120).endsWith(' · over 1,500 words'), true,
        'an answer the part holds only the start of');
    assert.equal(readerPeekText(''), '');
});

test('Questions only: each answer folds away under its question, still in the page, named for screen readers', () => {
    const { readerTurnHtml, readerFolded } = render;
    const open = readerTurnHtml(READ_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(open.includes('<details class="read-fold" open>'), open);
    const summary = open.slice(open.indexOf('<summary'), open.indexOf('</summary>'));
    assert.ok(summary.includes('Answer<span class="sr-only"> to question 3</span>'), summary);
    assert.ok(summary.includes('<span class="read-peek">Use a retry topic. · 4 words</span>'), summary);
    assert.ok(/<svg class="icon fold-icon"[^>]*aria-hidden="true"/.test(summary), summary);
    assert.ok(open.indexOf('</summary>') < open.indexOf('<code>retry topic</code>')
        && open.indexOf('<code>retry topic</code>') < open.indexOf('</details>'), 'the answer is inside, under it');
    const folded = readerTurnHtml(READ_TURN, 'UTC', { folded: true }).replace(/\s+/g, ' ');
    assert.ok(folded.includes('<details class="read-fold">'), folded);
    assert.ok(folded.includes('<code>retry topic</code>'), 'kept in the page, so finding words in it opens it');
    assert.ok(readerTurnHtml({ ...READ_TURN, responseCut: 5 }, 'UTC', { folded: true })
        .includes('<span class="read-peek">Use a retry topic. · over 4 words</span>'),
        'the part holds only its start');
    const hostile = readerTurnHtml({ ...READ_TURN, response: '<img src=x onerror=alert(1)> & more' }, 'UTC');
    assert.ok(hostile.includes('read-peek">&lt;img src=x onerror=alert(1)&gt; &amp; more'), hostile);
    assert.ok(!hostile.includes('<img src=x'), hostile);
    const none = readerTurnHtml({ ...READ_TURN, response: '' }, 'UTC', { folded: true });
    assert.ok(!none.includes('<details') && none.includes('No answer stored'), 'nothing to fold');
    assert.equal(readerFolded(false, new Set(), 3), false);
    assert.equal(readerFolded(true, new Set(), 3), true);
    assert.equal(readerFolded(true, new Set([3]), 3), false, 'opened by hand while the page shows questions only');
    assert.equal(readerFolded(false, new Set([3]), 3), true, 'folded by hand');
    assert.equal(readerFolded(true, new Set([4]), 3), true);
});

test('Questions only: the reader\'s switch, pressed while on, with its key Q on the sheet and in Quick actions', () => {
    const { readerShellHtml, foldAllTitle, SHORTCUTS, actionName } = render;
    const part = { kind: 'conversation', questions: 12, source: 'chatgpt-import', startedAt: '2026-12-01T10:00:00Z',
        lastAt: '2026-12-02T09:00:00Z', workspace: 'alpha' };
    const tag = html => html.match(/<button[^>]*read-fold-all[^>]*>/)?.[0] ?? '';
    const off = readerShellHtml(part).replace(/\s+/g, ' ');
    assert.ok(tag(off).includes('aria-pressed="false"') && tag(off).includes('aria-keyshortcuts="Q"'), off);
    assert.ok(/read-fold-all[^>]*>Questions only<\/button>/.test(off), off);
    assert.ok(off.includes('Questions of this conversation') && off.includes('Questions (12)'), off);
    assert.ok(tag(off).includes('title="Fold every answer away and read only the questions (Q)"'), off);
    const on = tag(readerShellHtml(part, { questionsOnly: true }));
    assert.ok(on.includes('aria-pressed="true"') && on.includes('title="Show every answer again (Q)"'), on);
    assert.equal(foldAllTitle(true), 'Show every answer again (Q)', 'the same words once switched on in the page');
    assert.ok(readerShellHtml({ ...part, kind: 'session' }).includes('End of the session.'));
    const reading = SHORTCUTS.find(group => group.where === 'Reading a conversation');
    assert.ok(reading.keys.some(k => k.keys.join() === 'Q' && /answers/.test(k.what)), JSON.stringify(reading));
    assert.equal(actionName({ text: 'Questions only', keys: 'Q', pressed: true }), 'Show the answers');
    assert.equal(actionName({ text: 'Questions only', keys: 'Q', pressed: false }), 'Questions only');
});

test('Questions only: remembered in this browser; storage switched off is no error', () => {
    const { READ_QUESTIONS_ONLY, storedQuestionsOnly, storeQuestionsOnly } = render;
    assert.equal(READ_QUESTIONS_ONLY, 'promptbackup.questionsOnly');
    const kept = new Map();
    const storage = { getItem: k => kept.get(k) ?? null, setItem: (k, v) => kept.set(k, String(v)),
        removeItem: k => kept.delete(k) };
    assert.equal(storedQuestionsOnly(storage), false);
    storeQuestionsOnly(true, storage);
    assert.equal(kept.get(READ_QUESTIONS_ONLY), '1');
    assert.equal(storedQuestionsOnly(storage), true);
    storeQuestionsOnly(false, storage);
    assert.equal(kept.has(READ_QUESTIONS_ONLY), false, 'off is the default: nothing kept');
    const denied = () => { throw new Error('denied'); };
    const off = { getItem: denied, setItem: denied, removeItem: denied };
    assert.equal(storedQuestionsOnly(off), false);
    assert.doesNotThrow(() => storeQuestionsOnly(true, off));
    assert.equal(storedQuestionsOnly(undefined), false);
});

test('Questions only: an open answer hides its first line, a folded one turns its arrow, no marker of its own', () => {
    assert.match(STYLES, /\.read-fold\[open\][^{]*\.read-peek[^{]*\{[^}]*display:\s*none/);
    assert.match(STYLES, /\.read-fold:not\(\[open\]\)[^{]*\.fold-icon[^{]*\{[^}]*transform:\s*rotate\(-90deg\)/);
    assert.match(STYLES, /\.read-fold > summary\s*\{[^}]*list-style:\s*none/);
    assert.match(STYLES, /\.read-fold > summary::-webkit-details-marker\s*\{[^}]*display:\s*none/);
});

// ---------------------------------------------------------------- chapters of a conversation

test('Chapters: the question where one starts shows its name above it, to rename or remove; the others offer one', () => {
    const { readerTurnHtml } = render;
    const named = readerTurnHtml({ ...READ_TURN, chapter: 'Retries <b>' }, 'UTC').replace(/\s+/g, ' ');
    assert.ok(named.includes('<div class="read-chapter-row">'), named);
    assert.ok(named.includes('<h3 class="read-chapter" id="read-c-3">'), named);
    assert.ok(named.includes('<span class="sr-only">Chapter: </span><span class="read-chapter-name">Retries &lt;b&gt;</span>'),
        named);
    assert.ok(!named.includes('<b>'), named);
    assert.ok(named.includes('flag-icon'), named);
    assert.ok(/data-chapter-rename="3" aria-describedby="read-c-3">Rename<\/button>/.test(named), named);
    assert.ok(/data-chapter-remove="3" aria-describedby="read-c-3">Remove<\/button>/.test(named), named);
    assert.ok(named.indexOf('class="read-day"') < named.indexOf('read-chapter-row'), 'under the day');
    assert.ok(named.indexOf('read-chapter-row') < named.indexOf('id="read-q-3"'), 'over the question');
    assert.ok(/class="text-btn read-chapter-new"[^>]*hidden/.test(named), 'no second chapter at the same question');
    const plain = readerTurnHtml(READ_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(!plain.includes('read-chapter-row'), plain);
    const offer = /<button type="button" class="text-btn read-chapter-new"[^>]*>New chapter<\/button>/.exec(plain);
    assert.ok(offer, plain);
    assert.ok(offer[0].includes('data-chapter-new="3"') && offer[0].includes('aria-describedby="read-q-3"'), offer[0]);
    assert.ok(!offer[0].includes('hidden'), offer[0]);
    assert.ok(plain.indexOf('read-chapter-new') < plain.indexOf('>Open chat<'), 'before Open chat');
});

const CHAPTERED = [
    { position: 1, id: 10, createdAt: '2026-12-01T10:00:00Z', prompt: 'How does MRI work?', starredAt: null, chapter: null },
    { position: 2, id: 11, createdAt: '2026-12-01T10:10:00Z', prompt: 'What is T1?', starredAt: null, chapter: 'Physics' },
    { position: 3, id: 12, createdAt: '2026-12-01T10:20:00Z', prompt: 'And T2?', starredAt: null, chapter: null },
    { position: 4, id: 13, createdAt: '2026-12-02T09:00:00Z', prompt: 'Which agent?', starredAt: null,
        chapter: 'Contrast <x>' },
    { position: 5, id: 14, createdAt: '2026-12-02T09:10:00Z', prompt: 'Is it safe?', starredAt: null, chapter: null }];

test('Chapters: where each starts, and the chapter a question is in', () => {
    const { readerChapterStarts, chapterAt } = render;
    const starts = readerChapterStarts(CHAPTERED);
    assert.deepEqual(starts, [{ position: 2, name: 'Physics' }, { position: 4, name: 'Contrast <x>' }]);
    assert.equal(chapterAt(starts, 1), null, 'before the first chapter');
    assert.equal(chapterAt(starts, 2).name, 'Physics');
    assert.equal(chapterAt(starts, 3).name, 'Physics');
    assert.equal(chapterAt(starts, 4).name, 'Contrast <x>');
    assert.equal(chapterAt(starts, 99).name, 'Contrast <x>');
    assert.equal(chapterAt([], 3), null);
    assert.deepEqual(readerChapterStarts([]), []);
});

test('Chapters: the outline shows each chapter over its questions, with how many it has, to jump to', () => {
    const { readerOutlineHtml, readerChapterStarts } = render;
    const starts = readerChapterStarts(CHAPTERED);
    const html = readerOutlineHtml(CHAPTERED, 3, 'UTC', { starts, total: 6 }).replace(/\s+/g, ' ');
    assert.equal(html.match(/class="read-toc-chapter"/g).length, 2, html);
    const physics = /<li class="read-toc-chapter"><button type="button" class="thread-item read-toc-chapter-btn" data-read-go="2">([\s\S]*?)<\/button><\/li>/
        .exec(html);
    assert.ok(physics, html);
    assert.ok(physics[1].includes('flag-icon') && physics[1].includes('<span class="sr-only">Chapter: </span>'), physics[1]);
    assert.ok(physics[1].includes('Physics') && physics[1].includes('2 questions'), physics[1]);
    assert.ok(html.includes('Contrast &lt;x&gt;') && !html.includes('<x>'), html);
    assert.ok(/data-read-go="4">[\s\S]*?3 questions/.test(html), 'the last chapter runs to the end of all of it');
    assert.ok(html.indexOf('read-toc-chapter-btn" data-read-go="2"') < html.indexOf('read-toc-item" data-read-go="2"'));
    assert.ok(html.indexOf('read-toc-item" data-read-go="1"') < html.indexOf('read-toc-chapter-btn'), 'no chapter yet');
    assert.ok(html.indexOf('Wed, Dec 2, 2026') < html.indexOf('read-toc-chapter-btn" data-read-go="4"'),
        'a new day first, then the chapter starting that day');
    assert.ok(html.includes('class="thread-item read-toc-item" data-read-go="3" aria-current="true"'), html);
    assert.equal(html.match(/aria-current/g).length, 1, 'the question read, not its chapter');
    // filtered: a chapter whose first question is not listed still heads the ones that are
    const some = readerOutlineHtml([CHAPTERED[2], CHAPTERED[4]], 3, 'UTC', { starts, total: 5 });
    assert.ok(/read-toc-chapter-btn" data-read-go="2">[\s\S]*?Physics[\s\S]*?read-toc-item" data-read-go="3"/.test(some),
        some);
    assert.ok(/read-toc-chapter-btn" data-read-go="4">[\s\S]*?read-toc-item" data-read-go="5"/.test(some), some);
    assert.equal(readerOutlineHtml(CHAPTERED, 3, 'UTC').includes('read-toc-chapter'), false, 'without chapters');
});

test('Chapters only: the outline lists the chapters alone, the one being read marked', () => {
    const { readerOutlineHtml, readerChapterStarts } = render;
    const starts = readerChapterStarts(CHAPTERED);
    const html = readerOutlineHtml(CHAPTERED, 3, 'UTC', { starts, total: 5, chaptersOnly: true }).replace(/\s+/g, ' ');
    assert.ok(!html.includes('read-toc-item') && !html.includes('read-toc-day'), html);
    assert.equal(html.match(/<li class="read-toc-chapter/g).length, 3, html);
    assert.ok(/<li class="read-toc-chapter read-toc-lead"><button type="button" class="thread-item read-toc-chapter-btn" data-read-go="1">[\s\S]*?Before the first chapter[\s\S]*?1 question</.test(html),
        html);
    assert.ok(html.includes('read-toc-chapter-btn" data-read-go="2" aria-current="true"'), html);
    assert.equal(html.match(/aria-current/g).length, 1, html);
    const first = readerOutlineHtml(CHAPTERED, 1, 'UTC', { starts, total: 5, chaptersOnly: true });
    assert.ok(first.includes('read-toc-chapter-btn" data-read-go="1" aria-current="true"'), first);
    const late = [{ ...CHAPTERED[0] }, { ...CHAPTERED[1], chapter: null }, { ...CHAPTERED[2], chapter: 'Later' }];
    const filtered = readerOutlineHtml(late.slice(1), 3, 'UTC', { starts: readerChapterStarts(late), total: 3,
        chaptersOnly: true });
    assert.ok(/read-toc-lead"><button[^>]*data-read-go="1">[\s\S]*?2 questions/.test(filtered),
        'the lines before the first chapter start at question 1, listed or not');
    const fromStart = [{ ...CHAPTERED[0], chapter: 'Basics' }, CHAPTERED[1]];
    const noLead = readerOutlineHtml(fromStart, 1, 'UTC', { starts: readerChapterStarts(fromStart), total: 2,
        chaptersOnly: true });
    assert.ok(!noLead.includes('read-toc-lead') && noLead.includes('Basics'), noLead);
});

test('Chapters: the outline filter finds the questions of a chapter by its name too', () => {
    const { readerFilter } = render;
    assert.deepEqual(readerFilter(CHAPTERED, 'physics').map(i => i.position), [2, 3]);
    assert.deepEqual(readerFilter(CHAPTERED, 'contrast safe').map(i => i.position), [5], 'words of both count');
    assert.deepEqual(readerFilter(CHAPTERED, 'mri').map(i => i.position), [1]);
    assert.equal(readerFilter(CHAPTERED, ' '), CHAPTERED);
});

test('Chapters: the box to name one, what is said after, and C while reading', () => {
    const { readerChapterFormHtml, chapterMessage, SHORTCUTS } = render;
    const form = readerChapterFormHtml(3).replace(/\s+/g, ' ');
    assert.ok(form.startsWith('<form class="read-chapter-form"'), form);
    assert.ok(form.includes('name="chapter-name"') && form.includes('maxlength="200"') && form.includes('required'),
        form);
    assert.ok(form.includes('aria-label="Name of the chapter that starts at question 3"'), form);
    assert.ok(form.includes('<button type="submit" class="btn btn-primary btn-sm">Save</button>'), form);
    assert.ok(form.includes('data-chapter-cancel>Cancel</button>'), form);
    assert.equal(chapterMessage('Physics', 2), 'Chapter “Physics” starts at question 2');
    assert.equal(chapterMessage('Physics', 2, 'removed'), 'Chapter “Physics” removed');
    const reading = SHORTCUTS.find(group => group.where === 'Reading a conversation');
    assert.ok(reading.keys.some(k => k.keys.join() === 'C' && /chapter/.test(k.what)), JSON.stringify(reading));
});

test('Chapters: scrolled into view, a question of the outline brings its day and chapter with it', () => {
    const { outlineHead } = render;
    const row = (classes, prev = null) => ({ previousElementSibling: prev, classList: { contains: c => classes.includes(c) },
        matches: selector => selector.split(',').some(s => classes.includes(s.trim().slice(1))) });
    const q2 = row([], row([]));
    assert.equal(outlineHead(q2), q2, 'in the middle of a day and a chapter: itself');
    const day = row(['read-toc-day'], q2);
    const chapter = row(['read-toc-chapter'], day);
    const q3 = row([], chapter);
    assert.equal(outlineHead(q3), day, 'its day and chapter over it');
    const firstChapter = row(['read-toc-chapter']);
    assert.equal(outlineHead(row([], firstChapter)), firstChapter);
    const lead = row(['read-toc-chapter', 'read-toc-lead']);
    const second = row(['read-toc-chapter'], lead);
    assert.equal(outlineHead(second), second, 'Chapters only: a chapter is its own line');
    assert.equal(outlineHead(null), null);
});

test('Chapters: a chapter heading stands out over its question, and in the outline', () => {
    assert.match(STYLES, /\.read-chapter-row\s*\{[^}]*border-bottom/);
    assert.match(STYLES, /\.read-toc-chapter-btn\s*\{[^}]*font-weight:\s*600/);
    assert.match(STYLES, /\.read-chapter-form\s*\{[^}]*display:\s*flex/);
});

test('Split into chapters: a button by the outline of a conversation long enough to make two chapters', () => {
    const { readerShellHtml, CHAPTER_SPLIT_MIN } = render;
    const java = readFileSync(resolve(STATIC, '../../java/com/kvn/promptstore/prompt/ChapterSplit.java'), 'utf8');
    assert.match(java, /static final int MIN_CHAPTER = 3;/);
    assert.match(java, /static final int MIN_QUESTIONS = 2 \* MIN_CHAPTER;/);
    assert.equal(CHAPTER_SPLIT_MIN, 6, 'as the server: two chapters of three questions');
    const part = { kind: 'conversation', questions: 6, source: 'chatgpt-import', startedAt: '2026-12-01T10:00:00Z',
        lastAt: '2026-12-02T09:00:00Z', workspace: 'alpha' };
    const tag = html => html.replace(/\s+/g, ' ').match(/<button[^>]*read-split[^>]*>[^<]*<\/button>/)?.[0] ?? '';
    const shown = tag(readerShellHtml(part));
    assert.ok(shown.startsWith('<button type="button" class="btn btn-outline btn-sm read-split"'), shown);
    assert.ok(shown.endsWith('>Split into chapters</button>') && !shown.includes('hidden'), shown);
    assert.ok(shown.includes('aria-controls="read-toc-list"'), shown);
    assert.ok(shown.includes('title="Start a chapter wherever this conversation turns to a new topic, named after '
        + 'it: worked out on this PC from its words"'), shown);
    assert.ok(tag(readerShellHtml({ ...part, kind: 'session' })).includes('wherever this session turns'));
    assert.ok(tag(readerShellHtml({ ...part, questions: 5 })).includes(' hidden>'), 'too short to split');
    const line = readerShellHtml(part).replace(/\s+/g, ' ').match(/<div class="read-toc-line">.*?<\/div>/)[0];
    assert.ok(line.indexOf('read-chapters-only') < line.indexOf('read-split'), 'after Chapters only, in its line');
    assert.ok(STYLES.includes('.reader.toc-closed .read-chapters-only, .reader.toc-closed .read-split '
        + '{ display: none; }'), 'gone with the outline it splits');
    assert.match(STYLES, /\.read-split\[aria-busy="true"\] \{ cursor: progress; \}/);
});

test('Split into chapters: what is said, with the chapters it started, or why it started none', () => {
    const { chapterSplitMessage, chapterSplitUndone } = render;
    const named = (...names) => names.map((name, i) => ({ position: i * 4 + 1, id: 10 + i, name }));
    assert.equal(chapterSplitMessage({ found: 4 }, named('Docker', 'Tables', 'Endpoints', 'Kubernetes')),
        'Started 4 chapters where the topic changes: Docker, Tables, Endpoints and Kubernetes');
    assert.equal(chapterSplitMessage({ found: 3 }, named('Kyoto')),
        'Started 1 chapter where the topic changes: Kyoto');
    assert.equal(chapterSplitMessage({ found: 6 }, named('A', 'B', 'C', 'D', 'E', 'F')),
        'Started 6 chapters where the topic changes: A, B, C, D and 2 more');
    assert.equal(chapterSplitMessage({ found: 5 }, named('A', 'B', 'C', 'D', 'E')),
        'Started 5 chapters where the topic changes: A, B, C, D and E', 'never "and 1 more"');
    assert.equal(chapterSplitMessage({ found: 0 }, []),
        'No clear change of topic found: this conversation seems to keep to one topic');
    assert.equal(chapterSplitMessage({ found: 2 }, []), 'Each change of topic found already has a chapter');
    assert.equal(chapterSplitUndone(4), 'The 4 chapters just started are gone');
    assert.equal(chapterSplitUndone(1), 'The chapter just started is gone');
});

test('Split into chapters: asks where topics change, starts each chapter, and Undo takes them away', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.ok(app.includes("suggestChapters: id => request('GET', "
        + '`/api/prompts/${id}/conversation/chapters/suggested`),'));
    const reader = functionSource(app, 'async function openReader(');
    const split = reader.slice(reader.indexOf('const splitChapters = async () => {'));
    assert.ok(split.length > 40, 'the handler is in the reader');
    const body = split.slice(0, split.indexOf('\n    };'));
    assert.match(body, /if \(reader\.splitting\) return;/, 'one split at a time');
    assert.match(body, /splitButton\.setAttribute\('aria-busy', 'true'\);/);
    assert.match(body, /found = await api\.suggestChapters\(id\);/);
    assert.match(body, /for \(const chapter of found\.chapters\) \{/);
    assert.match(body, /const saved = await api\.nameChapter\(chapter\.id, chapter\.name\);/);
    assert.match(body, /chapterChanged\(chapter\.position, saved\.chapter\);/);
    assert.match(body, /started\.push\(chapter\);/);
    assert.match(body, /if \(!reader\.chaptersOnly\) setChaptersOnly\(true\);/, 'the new chapters at a glance');
    assert.match(body, /undoToast\(chapterSplitMessage\(found, started\), async \(\) => \{/);
    assert.match(body, /await api\.removeChapter\(chapter\.id\);/);
    assert.match(body, /chapterChanged\(chapter\.position, null\);/);
    assert.match(body, /toast\(chapterSplitUndone\(started\.length\)\);/);
    assert.match(body, /\} else if \(!failed\) toast\(chapterSplitMessage\(found, started\)\);/, 'none started: why');
    assert.match(body, /toast\(e\.message, 'error'\);\s+failed = true;\s+break;/, 'a chapter refused: the rest wait');
    assert.match(body, /\} finally \{\s+reader\.splitting = false;\s+splitButton\.removeAttribute\('aria-busy'\);/,
        'ready again, whatever happened');
    assert.match(reader, /splitButton\.addEventListener\('click', splitChapters\);/);
});

test('Toasts: in the popup on top while one is open, so they are seen, heard, and their Undo can be reached', () => {
    // found in the browser: a popup makes the rest of the page inert, so a toast outside it was hidden under it,
    // left out for screen readers, and its Undo could not be clicked (Split into chapters, Remove a chapter, ...)
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const home = functionSource(app, 'function homeToasts(');
    assert.ok(home.includes("[...document.querySelectorAll('dialog[open]')]"
        + ".filter(dialog => dialog.matches(':modal'))"), home);
    assert.match(home, /\.at\(-1\) \?\? document\.body;/, 'the popup opened last, else the page');
    assert.match(home, /if \(el\.toasts\.parentElement !== host\) host\.append\(el\.toasts\);/);
    for (const head of ['function toast(', 'function undoToast(', 'function progressToast(']) {
        const body = functionSource(app, head);
        const at = body.indexOf('homeToasts();');
        assert.ok(at >= 0 && at < body.indexOf('el.toasts.append(node);'), head);
    }
    // found in the browser: Undo clicked (focus in the toast) left the focus on the page's body as the toast went
    const undo = functionSource(app, 'function undoToast(');
    assert.match(undo, /const back = document\.activeElement; \/\/ where the focus goes back to after Undo/);
    assert.match(undo, /const inside = node\.contains\(document\.activeElement\);\s+close\(\);\s+undo\(\);/);
    assert.ok(undo.includes('if (inside && back?.isConnected && back.getClientRects().length) '
        + 'back.focus({ preventScroll: true });'), undo);
    assert.ok(app.includes("const popupsOpening = { subtree: true, attributes: true, attributeFilter: ['open'] };"));
    assert.ok(app.includes('new MutationObserver(homeToasts).observe(document.body, popupsOpening);'),
        'moved as a popup opens or closes');
});

test('Hide a conversation from AI tools: what the button and the toasts say', () => {
    const { conversationHiddenText, aiHideButtonState } = render;
    assert.equal(conversationHiddenText(2, true),
        'This conversation is hidden from AI tools: they can\'t find or read its 2 chats');
    assert.equal(conversationHiddenText(1, true), 'This chat is hidden from AI tools: they can\'t find or read it');
    assert.equal(conversationHiddenText(3, false), 'AI tools can read this conversation again');
    assert.equal(conversationHiddenText(1, false), 'AI tools can read this chat again');
    assert.deepEqual(aiHideButtonState(false), { label: 'Hide from AI tools', title: 'Hide this conversation from AI '
        + 'tools: Claude Code, GitHub Copilot and the others connected to PromptBackup won\'t find or read it. Here '
        + 'you still see it' });
    assert.deepEqual(aiHideButtonState(true), { label: 'Hidden from AI tools', title: 'AI tools can\'t find or read '
        + 'this conversation: press to let them read it again' });
});

test('Hide a conversation from AI tools: in the open chat, in the reader and on the cards, with Undo', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.ok(app.includes("hideChatFromAi: id => request('PUT', `/api/prompts/${id}/ai-hidden`),"));
    assert.ok(app.includes("showChatToAi: id => request('DELETE', `/api/prompts/${id}/ai-hidden`),"));
    const set = functionSource(app, 'async function setConversationAiHidden(');
    assert.match(set, /done = await \(on \? api\.hideChatFromAi\(id\) : api\.showChatToAi\(id\)\);/);
    assert.match(set, /syncAiHideButtons\(id, on\);/);
    assert.match(set, /runSearch\(\{ keepSelection: true \}\);/, 'the cards follow');
    assert.ok(set.includes('if (on) undoToast(conversationHiddenText(done.chats, true), '
        + '() => setConversationAiHidden(id, false));'), 'Undo shows it again');
    assert.match(set, /else toast\(conversationHiddenText\(done\.chats, false\)\);/);
    const make = functionSource(app, 'function aiHideButton(');
    assert.match(make, /`\$\{className\} ai-hide-btn`/, 'every copy found again by its class');
    assert.ok(make.includes("e => setConversationAiHidden(id, e.currentTarget.getAttribute('aria-pressed') "
        + "!== 'true')"), 'pressed: shown again; else hidden');
    assert.match(make, /\{ 'aria-pressed': String\(on\), 'data-id': id, title: words\.title \}, 'aiHidden'\)/);
    const sync = functionSource(app, 'function syncAiHideButtons(');
    assert.match(sync, /document\.querySelectorAll\(`\.ai-hide-btn\[data-id="\$\{id\}"\]`\)/);
    assert.match(sync, /b\.setAttribute\('aria-pressed', String\(on\)\);/);
    assert.match(sync, /b\.title = words\.title;/);
    assert.match(sync, /b\.querySelector\('\.label'\)\.textContent = words\.label;/);
    assert.ok(STYLES.includes('.ai-hide-btn[aria-pressed="true"] { border-color: var(--fill); '
        + 'background: var(--fill);'), 'filled while hidden');
    // found in the browser: one more button in the open chat's footer pushed Close onto a row of its own; the line
    // over the chat (its workspace, day, model) has room, and the button, filled while hidden, is the sign as well
    const open = functionSource(app, 'async function openPrompt(');
    assert.ok(open.includes('const aiHide = aiHideButton(entry.id, Boolean(entry.aiHiddenAt), '
        + "'btn btn-outline btn-sm');"), 'its button');
    assert.ok(open.includes("body.querySelector('.detail-meta').append(pin, aiPin, aiHide);"),
        'on the line over the open chat, after Pin to top and Pin for AI tools');
    assert.ok(!/foot: \[[^\]]*aiHideButton/.test(open), 'not among the footer\'s buttons');
    assert.match(STYLES, /\.detail-meta \.ai-pin-btn \{ margin-left: auto; \}/, 'the pair at the end of the line');
    assert.ok(!/\.detail-meta \.ai-hide-btn \{ margin-left: auto; \}/.test(STYLES), 'no gap between the two');
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /aiHideButton\(id, part\.aiHidden, 'btn btn-outline btn-sm read-ai-hide'\)/, 'in the reader');
    assert.ok(reader.includes("root.querySelector('.read-top-btns').prepend(pin, aiPin, aiHide);"),
        'first of its top buttons, after Pin to top and Pin for AI tools');
    assert.match(functionSource(app, 'function promptCard('), /\$\{p\.aiHiddenAt \? aiHiddenMark\(\) : ''\}/);
    assert.match(STYLES, /\.card-head \.ai-hidden-mark \{ margin-right: 0; \}/);
});

test('Pin for AI tools: what the button and the toasts say', () => {
    const { conversationPinnedText, aiPinButtonState } = render;
    assert.equal(conversationPinnedText(2, true),
        'This conversation is pinned for AI tools: in a new session, type @ in Claude Code and pick it');
    assert.equal(conversationPinnedText(1, true),
        'This chat is pinned for AI tools: in a new session, type @ in Claude Code and pick it');
    assert.equal(conversationPinnedText(2, true, true), 'This conversation is pinned for AI tools, but hidden from '
        + 'them: they list it once you let them read it');
    assert.equal(conversationPinnedText(3, false), 'This conversation is no longer pinned for AI tools');
    assert.equal(conversationPinnedText(1, false), 'This chat is no longer pinned for AI tools');
    assert.deepEqual(aiPinButtonState(false), { label: 'Pin for AI tools', title: 'Pin this conversation for AI '
        + 'tools, to bring it into a new session in one pick: type @ in Claude Code, or use Add Context in VS Code, '
        + 'and choose it' });
    assert.deepEqual(aiPinButtonState(true), { label: 'Pinned for AI tools', title: 'AI tools list this '
        + 'conversation, to bring it into a new session: press to unpin it' });
});

test('Pin for AI tools: in the open chat, in the reader and on the cards, with Undo', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.ok(app.includes("pinChatForAi: id => request('PUT', `/api/prompts/${id}/ai-pinned`),"));
    assert.ok(app.includes("unpinChatForAi: id => request('DELETE', `/api/prompts/${id}/ai-pinned`),"));
    const set = functionSource(app, 'async function setConversationAiPinned(');
    assert.match(set, /done = await \(on \? api\.pinChatForAi\(id\) : api\.unpinChatForAi\(id\)\);/);
    assert.match(set, /syncAiPinButtons\(id, on\);/);
    assert.match(set, /runSearch\(\{ keepSelection: true \}\);/, 'the cards follow');
    assert.ok(set.includes('const hidden = document.querySelector(`.ai-hide-btn[data-id="${id}"]`)'
        + "?.getAttribute('aria-pressed') === 'true';"), 'one hidden from AI tools: said so');
    assert.ok(set.includes('if (on) undoToast(conversationPinnedText(done.chats, true, hidden), '
        + '() => setConversationAiPinned(id, false));'), 'Undo unpins it');
    assert.match(set, /else toast\(conversationPinnedText\(done\.chats, false\)\);/);
    const make = functionSource(app, 'function aiPinButton(');
    assert.match(make, /`\$\{className\} ai-pin-btn`/, 'every copy found again by its class');
    assert.ok(make.includes("e => setConversationAiPinned(id, e.currentTarget.getAttribute('aria-pressed') "
        + "!== 'true')"), 'pressed: unpinned; else pinned');
    assert.match(make, /\{ 'aria-pressed': String\(on\), 'data-id': id, title: words\.title \}, 'pinned'\)/);
    const sync = functionSource(app, 'function syncAiPinButtons(');
    assert.match(sync, /document\.querySelectorAll\(`\.ai-pin-btn\[data-id="\$\{id\}"\]`\)/);
    assert.match(sync, /b\.setAttribute\('aria-pressed', String\(on\)\);/);
    assert.match(sync, /b\.title = words\.title;/);
    assert.match(sync, /b\.querySelector\('\.label'\)\.textContent = words\.label;/);
    assert.ok(STYLES.includes('.ai-pin-btn[aria-pressed="true"] { border-color: var(--fill); '
        + 'background: var(--fill);'), 'filled while pinned');
    const open = functionSource(app, 'async function openPrompt(');
    assert.ok(open.includes('const aiPin = aiPinButton(entry.id, Boolean(entry.aiPinnedAt), '
        + "'btn btn-outline btn-sm');"), 'its button');
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /aiPinButton\(id, part\.aiPinned, 'btn btn-outline btn-sm read-ai-pin'\)/, 'in the reader');
    assert.match(functionSource(app, 'function promptCard('),
        /\$\{p\.aiHiddenAt \? aiHiddenMark\(\) : ''\}\$\{p\.aiPinnedAt \? aiPinnedMark\(\) : ''\}/);
    const mark = functionSource(app, 'function aiPinnedMark(');
    assert.match(mark, /title="Pinned for AI tools">\$\{ICONS\.pinned\}/);
    assert.match(mark, /<span class="sr-only">, pinned for AI tools<\/span>/, 'said to a screen reader too');
    assert.match(app, /^    pinned: '<svg class="icon pinned-icon" viewBox="0 0 24 24"/m, 'its icon: a push pin');
    assert.match(STYLES, /\.ai-pinned-mark \{ display: inline-flex; flex: none; color: var\(--teal-700\); \}/);
});

test('Pin a note for AI tools: what the button and the toasts say', () => {
    const { notePinnedText, aiPinButtonState } = render;
    assert.equal(notePinnedText(true),
        'This note is pinned for AI tools: in a new session, type @ in Claude Code and pick it');
    assert.equal(notePinnedText(true, true), 'This note is pinned for AI tools, but its workspace is hidden from '
        + 'them: they list it once you let them read it');
    assert.equal(notePinnedText(false), 'This note is no longer pinned for AI tools');
    assert.deepEqual(aiPinButtonState(false, 'note'), { label: 'Pin for AI tools', title: 'Pin this note for AI '
        + 'tools, to bring it into a new session in one pick: type @ in Claude Code, or use Add Context in VS Code, '
        + 'and choose it' });
    assert.deepEqual(aiPinButtonState(true, 'note'), { label: 'Pinned for AI tools', title: 'AI tools list this '
        + 'note, to bring it into a new session: press to unpin it' });
});

test('Pin a note for AI tools: on the line over the open note and on its card, with Undo', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.ok(app.includes("pinNoteForAi: id => request('PUT', `/api/notes/${id}/ai-pinned`),"));
    assert.ok(app.includes("unpinNoteForAi: id => request('DELETE', `/api/notes/${id}/ai-pinned`),"));
    const set = functionSource(app, 'async function setNoteAiPinned(');
    assert.match(set, /await \(on \? api\.pinNoteForAi\(id\) : api\.unpinNoteForAi\(id\)\);/);
    assert.match(set, /syncNoteAiPinButtons\(id, on\);/);
    assert.match(set, /runSearch\(\{ keepSelection: true \}\);/, 'the cards follow');
    assert.ok(set.includes('const hidden = Boolean(state.workspaces.find(w => w.id === workspaceId)?.aiHiddenAt);'),
        'one in a workspace hidden from AI tools: said so');
    assert.ok(set.includes('if (on) undoToast(notePinnedText(true, hidden), '
        + '() => setNoteAiPinned(id, workspaceId, false));'), 'Undo unpins it');
    assert.match(set, /else toast\(notePinnedText\(false\)\);/);
    const make = functionSource(app, 'function noteAiPinButton(');
    assert.match(make, /const words = aiPinButtonState\(on, 'note'\);/, 'its words speak of a note');
    assert.ok(make.includes("'btn btn-outline btn-sm ai-pin-btn'"), 'the open chat\'s look, at the end of the line');
    assert.ok(make.includes("e => setNoteAiPinned(id, workspaceId, e.currentTarget.getAttribute('aria-pressed') "
        + "!== 'true')"), 'pressed: unpinned; else pinned');
    assert.match(make, /\{ 'aria-pressed': String\(on\), 'data-note-id': id, title: words\.title \}, 'pinned'\)/,
        'a note\'s own attribute: never taken for the chat with the same number');
    const sync = functionSource(app, 'function syncNoteAiPinButtons(');
    assert.match(sync, /const words = aiPinButtonState\(on, 'note'\);/);
    assert.match(sync, /document\.querySelectorAll\(`\.ai-pin-btn\[data-note-id="\$\{id\}"\]`\)/);
    assert.match(sync, /b\.setAttribute\('aria-pressed', String\(on\)\);/);
    assert.match(sync, /b\.title = words\.title;/);
    assert.match(sync, /b\.querySelector\('\.label'\)\.textContent = words\.label;/);
    const open = functionSource(app, 'async function openNote(');
    assert.ok(open.includes("body.querySelector('.detail-meta').append(noteAiPinButton(note.id, note.workspaceId, "
        + 'Boolean(note.aiPinnedAt)));'), 'on the line over the open note, like the open chat\'s');
    assert.ok(!/foot: \[[^\]]*noteAiPinButton/.test(open), 'not among the footer\'s buttons');
    const card = functionSource(app, 'function noteCard(');
    assert.ok(card.includes("${wsChipHtml(n.workspace, ` › ${escapeHtml(n.notebook)}`)}${n.aiPinnedAt ? aiPinnedMark() "
        + ": ''}"), 'its card: the pin after the workspace');
});

// ---------------------------------------------------------------- reminders: come back to a chat on a day

test('Reminders: the choices say their day, counted on the calendar of this PC', () => {
    const { localDay, remindChoices } = render;
    assert.equal(localDay(new Date(2026, 11, 7, 23, 59)), '2026-12-07');
    assert.equal(localDay(new Date(2027, 0, 5, 0, 1)), '2027-01-05');
    assert.deepEqual(remindChoices('2026-12-07').map(c => [c.label, c.day]),
        [['Tomorrow', '2026-12-08'], ['In a week', '2026-12-14'], ['In a month', '2027-01-07']]);
    assert.deepEqual(remindChoices('2026-01-31').map(c => c.day), ['2026-02-01', '2026-02-07', '2026-02-28'],
        'a month on from the 31st: the last day of a shorter month');
    assert.deepEqual(remindChoices('2026-12-31').map(c => c.day), ['2027-01-01', '2027-01-07', '2027-01-31']);
});

test('Reminders: a day reads as today, tomorrow, since a day gone by, or the day itself', () => {
    const { remindDayText, isDue } = render;
    assert.equal(remindDayText('2026-12-07', '2026-12-07'), 'Today');
    assert.equal(remindDayText('2026-12-08', '2026-12-07'), 'Tomorrow');
    assert.equal(remindDayText('2026-12-01', '2026-12-07'), 'Since Tue, Dec 1');
    assert.equal(remindDayText('2026-12-14', '2026-12-07'), 'Mon, Dec 14');
    assert.equal(remindDayText('2027-01-07', '2026-12-07'), 'Thu, Jan 7, 2027', 'another year says which');
    assert.equal(remindDayText('2025-12-31', '2026-12-07'), 'Since Wed, Dec 31, 2025');
    assert.ok(isDue('2026-12-07', '2026-12-07') && isDue('2026-12-01', '2026-12-07'));
    assert.ok(!isDue('2026-12-08', '2026-12-07') && !isDue(null, '2026-12-07'));
});

test('Reminders: a chat with one shows its day on its card, as a button to change it', () => {
    const { remindChipHtml } = render;
    const later = remindChipHtml(12, '2026-12-14', '2026-12-07').replace(/\s+/g, ' ');
    assert.ok(later.startsWith('<button type="button" class="remind-chip" data-act="remind" data-id="12"'), later);
    assert.ok(later.includes('aria-label="Reminder for #12: Mon, Dec 14"'), later);
    assert.ok(later.includes('title="Reminder: Mon, Dec 14. Click to change or remove it"'), later);
    assert.ok(later.includes('<svg') && later.includes('<span>Mon, Dec 14</span>'), later);
    const due = remindChipHtml(12, '2026-12-01', '2026-12-07');
    assert.ok(due.includes('class="remind-chip due"') && due.includes('Since Tue, Dec 1'), due);
    assert.equal(remindChipHtml(12, null, '2026-12-07'), '', 'none: nothing on the card');
});

test('Reminders: the box to pick the day offers three days and any other, the one set already picked', () => {
    const { remindFormHtml } = render;
    const fresh = remindFormHtml('2026-12-07', null).replace(/\s+/g, ' ');
    const radios = fresh.match(/<input type="radio" name="remind-when"[^>]*>/g);
    assert.equal(radios.length, 4, fresh);
    assert.deepEqual(radios.map(r => /value="([^"]+)"/.exec(r)[1]), ['2026-12-08', '2026-12-14', '2027-01-07', 'pick']);
    assert.deepEqual(radios.map(r => r.includes(' checked')), [true, false, false, false], 'tomorrow, at first');
    assert.ok(/Tomorrow<\/span> <span class="remind-day">Tue, Dec 8<\/span>/.test(fresh), fresh);
    assert.ok(/In a month<\/span> <span class="remind-day">Thu, Jan 7, 2027<\/span>/.test(fresh), fresh);
    const pick = /<input type="date"[^>]*>/.exec(fresh)[0];
    for (const part of ['name="remind-day"', 'min="2026-12-07"', 'max="2036-12-07"', 'aria-label="The day to come back to it"']) {
        assert.ok(pick.includes(part), `${part} in ${pick}`);
    }
    const inAWeek = remindFormHtml('2026-12-07', '2026-12-14');
    assert.ok(/value="2026-12-14" checked/.test(inAWeek), 'the reminder set: its choice');
    const other = remindFormHtml('2026-12-07', '2026-12-20').replace(/\s+/g, ' ');
    assert.ok(/value="pick" checked/.test(other) && /type="date"[^>]*value="2026-12-20"/.test(other), other);
    const gone = remindFormHtml('2026-12-07', '2026-12-01').replace(/\s+/g, ' ');
    assert.ok(/min="2026-12-01"/.test(gone) && /value="2026-12-01"/.test(gone), 'a day gone by still shows: ' + gone);
});

test('Reminders: the sidebar counts the due ones; the list, its button and its messages say it in words', () => {
    const { reminderSideCount, remindersStats, remindMessage, remindButtonLabel } = render;
    assert.equal(reminderSideCount({ count: 5, due: 2 }), '2 due');
    assert.equal(reminderSideCount({ count: 5, due: 0 }), null);
    assert.equal(reminderSideCount(null), null);
    assert.equal(remindersStats({ total: 5, due: 2 }), '2 due · 3 coming up');
    assert.equal(remindersStats({ total: 2, due: 2 }), '2 due');
    assert.equal(remindersStats({ total: 3, due: 0 }), '3 coming up');
    assert.equal(remindersStats({ total: 0, due: 0 }), 'No reminders');
    assert.equal(remindersStats({ total: 1, due: 1 }, 'kafka'), '1 reminder for “kafka”');
    assert.equal(remindMessage('2026-12-14', '2026-12-07'),
        'Reminder set for Mon, Dec 14: the chat comes back under Reminders that day');
    assert.equal(remindMessage('2026-12-08', '2026-12-07'),
        'Reminder set for tomorrow: the chat comes back under Reminders that day');
    assert.equal(remindMessage('2026-12-07', '2026-12-07'), 'Reminder set for today: the chat is under Reminders now');
    assert.equal(remindButtonLabel(null, '2026-12-07'), 'Remind me');
    assert.equal(remindButtonLabel('2026-12-14', '2026-12-07'), 'Reminder: Mon, Dec 14');
});

test('Reminders: L in an open chat, a place in the sidebar and in Quick actions, and their look', () => {
    const open = render.SHORTCUTS.find(group => group.where === 'In an open chat');
    assert.ok(open.keys.some(k => k.keys.join() === 'L' && /Remind me/.test(k.what)), JSON.stringify(open));
    assert.deepEqual(render.sidebarTarget({ view: 'prompts', starred: true }, { view: 'reminders', ws: '' }),
        { view: 'reminders', workspaceId: null, notebookId: null, starred: false });
    assert.match(STYLES, /\.remind-chip\s*\{[^}]*border-radius/);
    assert.match(STYLES, /\.remind-chip\.due\s*\{/);
    assert.match(STYLES, /\.remind-choice\s*\{[^}]*display:\s*flex/);
});

test('Highlights into a note: chat by chat in reading order, each passage quoted with its note and a link to its chat', () => {
    const { highlightsNoteText } = render;
    const item = (id, promptId, field, quote, note, extra) => ({ id, promptId, field, quote, note, workspaceId: 1,
        workspace: 'study', model: 'gpt-5.5', ...extra });
    const power = { promptPreview: 'What is three-phase power?', promptCreatedAt: '2026-11-01T09:00:00Z',
        source: 'chatgpt-export', conversationTitle: null };
    const star = { promptPreview: 'What is a\n  star connection?', promptCreatedAt: '2026-11-02T09:00:00Z',
        source: 'claude-code-mcp', conversationTitle: 'Electrical basics' };
    const items = [item(11, 3, 'response', 'a third of a turn apart', '120 degrees', power),
        item(12, 2, 'prompt', 'star connection', null, star),
        item(13, 2, 'response', '  each winding\njoins a line\n\n\n\nto the neutral  ', 'line one\nline two', star)];
    assert.equal(highlightsNoteText(items, { q: 'kafka', on: new Date('2026-12-07T06:00:00Z'), timeZone: 'UTC' }),
        '3 highlights from 2 chats with the words “kafka”, gathered on Mon, Dec 7, 2026.\n\n'
        + '## What is three-phase power?\n\n'
        + 'ChatGPT (imported) · Sun, Nov 1, 2026 · [Open the chat](/?chat=3&hl=11)\n\n'
        + '> a third of a turn apart\n\n'
        + '**Note:** 120 degrees\n\n'
        + '## What is a star connection?\n\n'
        + 'Claude Code · Mon, Nov 2, 2026 · in “Electrical basics” · [Open the chat](/?chat=2&hl=12)\n\n'
        + 'From the question:\n\n'
        + '> star connection\n\n'
        + '> each winding  \n> joins a line\n>\n> to the neutral\n\n' // its lines stay lines: two spaces end each
        + '**Note:** line one  \nline two\n', 'a note keeps its line breaks (two spaces end a line in Markdown)');
    // Los Angeles: still the day before, where UTC and this PC (India) are on the next day
    const one = highlightsNoteText([item(5, 9, 'response', 'x', null, { promptPreview: '', promptCreatedAt:
        '2026-11-02T05:00:00Z', source: null, conversationTitle: null })], { workspace: 'work',
        on: new Date('2026-12-07T06:00:00Z'), timeZone: 'America/Los_Angeles' });
    assert.equal(one, '1 highlight from 1 chat in work, gathered on Sun, Dec 6, 2026.\n\n'
        + '## Untitled question\n\nSun, Nov 1, 2026 · [Open the chat](/?chat=9&hl=5)\n\n> x\n',
        'the days in the person\'s time zone; a chat without a question or a tool');
});

test('Highlights into a note: its title, the workspace it goes to, the message, and a link that opens a chat', () => {
    const { highlightsNoteTitle, gatherWorkspace, gatheredMessage, linkedPlace, markdownDocument } = render;
    assert.equal(highlightsNoteTitle('kafka retry', 'work'), 'Highlights: kafka retry');
    assert.equal(highlightsNoteTitle('', 'work'), 'Highlights from work');
    assert.equal(highlightsNoteTitle('  ', ''), 'Highlights');
    const at = (workspaceId, promptId) => ({ workspaceId, promptId });
    assert.equal(gatherWorkspace([at(1, 1), at(2, 2), at(2, 3)], 7), 7, 'the list\'s own workspace');
    assert.equal(gatherWorkspace([at(1, 1), at(2, 2), at(2, 3)], null), 2, 'else the one most of them are in');
    assert.equal(gatherWorkspace([at(4, 1), at(2, 2)], null), 4, 'a tie: the first one read');
    assert.equal(gatherWorkspace([], null), null);
    assert.equal(gatheredMessage(12, 'General'), 'Saved 12 highlights as a note in My Notes › General');
    assert.equal(gatheredMessage(1, 'Study'), 'Saved 1 highlight as a note in My Notes › Study');
    assert.equal(render.gatherSummary(7, 5), '7 highlights from 5 chats, chat by chat in the order they were asked: '
        + 'each passage word for word, with its note and a link to its chat. The chats stay as they are, and you can '
        + 'edit the note afterwards.');
    assert.equal(render.gatherSummary(3, 1), '3 highlights from 1 chat: each passage word for word, with its note and '
        + 'a link to its chat. The chat stays as it is, and you can edit the note afterwards.');
    assert.equal(render.gatherSummary(1, 1), '1 highlight from 1 chat: the passage word for word, with its note and '
        + 'a link to its chat. The chat stays as it is, and you can edit the note afterwards.');
    assert.deepEqual(linkedPlace('?chat=17&hl=45'), { kind: 'chat', id: 17, hl: 45 }); // more under Back and Forward
    const note = { kind: 'note', id: 4, workspace: 'study', notebook: 'General', title: 'Highlights', tags: [],
        createdAt: '2026-12-07T06:00:00Z', content: 'Claude Code · [Open the chat](/?chat=2&hl=12)' };
    assert.ok(markdownDocument([note], { origin: 'http://localhost:18080' }).text
        .includes('[Open the chat](http://localhost:18080/?chat=2&hl=12)'), 'an exported note\'s links open this app');
});

test('Suggestions: what each one asks, in words, and what its button does', () => {
    const { suggestionTitleHtml, suggestApplyLabel, suggestionsStats } = render;
    const move = { action: 'move', workspace: 'k8s <ops>', workspaceId: null, count: 14 };
    assert.equal(suggestionTitleHtml(move),
        'Move 14 chats to <b>k8s &lt;ops&gt;</b> <span class="suggest-tag">new workspace</span>');
    assert.equal(suggestionTitleHtml({ ...move, workspaceId: 3, count: 1 }), 'Move 1 chat to <b>k8s &lt;ops&gt;</b>');
    assert.equal(suggestionTitleHtml({ action: 'delete', count: 6 }), 'Delete 6 chats');
    assert.equal(suggestionTitleHtml({ action: 'rename', title: 'CSV & Python', count: 1 }),
        'Name a conversation <b>“CSV &amp; Python”</b>');
    assert.equal(suggestApplyLabel('move', 3), 'Move 3 chats');
    assert.equal(suggestApplyLabel('move', 1), 'Move 1 chat');
    assert.equal(suggestApplyLabel('delete', 2), 'Delete 2 chats');
    assert.equal(suggestApplyLabel('rename', 1), 'Rename');
    assert.equal(suggestionsStats(3, ''), '3 suggestions to review');
    assert.equal(suggestionsStats(1, ''), '1 suggestion to review');
    assert.equal(suggestionsStats(0, ''), 'No suggestions');
    assert.equal(suggestionsStats(1, 'kafka'), '1 suggestion for “kafka”');
});

test('Suggestions: a card lists its chats to untick, leaves starred ones out of a delete, and shows the AI tool\'s words as text', () => {
    const { suggestionCardHtml } = render;
    const now = new Date('2026-12-07T10:00:00Z');
    // 05:00 UTC on Dec 1 is still Nov 30 in Los Angeles: the day is the person's (UTC and India say Dec 1)
    const chat = (id, prompt, extra) => ({ id, workspaceId: 1, workspace: 'default', prompt, source: 'chatgpt-export',
        model: 'gpt-5', createdAt: '2026-12-01T05:00:00Z', starred: false, conversationTitle: null, ...extra });
    const del = { id: 9, action: 'delete', workspace: null, workspaceId: null, title: null, previousTitle: null,
        questions: null, reason: '<img src=x onerror=alert(1)> Test messages', source: 'claude-code-mcp',
        createdAt: '2026-12-07T09:55:00Z', count: 7, missing: 1,
        chats: [chat(1, 'test'), chat(2, 'keep me', { starred: true }), chat(3, 'a\n  second line'), chat(4, 'four'),
            chat(5, 'five'), chat(6, 'six'), chat(7, 'seven')] };
    const html = suggestionCardHtml(del, now, 'America/Los_Angeles');
    assert.ok(!html.includes('<img'), 'the AI tool\'s words are text, never markup');
    assert.ok(html.includes('&lt;img src=x onerror=alert(1)&gt; Test messages'));
    assert.ok(html.includes('Suggested by Claude Code · 5 minutes ago · 1 of its chats was deleted since'), html);
    assert.equal((html.match(/class="suggest-pick"/g) ?? []).length, 7, 'one box per chat');
    assert.ok(html.includes('value="1" checked>'), 'ticked');
    assert.ok(html.includes('value="2">'), 'a starred chat is left out of a delete unless ticked');
    assert.ok(html.includes('They go to Recently deleted, where they wait 30 days. Starred chats are left out unless '
        + 'you tick them.'), 'before pressing it: a delete can be taken back');
    assert.ok(html.includes('>a second line<'), 'the question on one line');
    assert.ok(html.includes('default · ChatGPT (imported) · Mon, Nov 30, 2026 · starred'), html);
    assert.equal((html.match(/<li class="suggest-chat" hidden>/g) ?? []).length, 2, 'five shown, the rest on request');
    assert.ok(html.includes('aria-expanded="false">Show all 7 chats</button>'));
    assert.ok(html.includes('data-act="sg-apply">Delete 6 chats</button>'), 'the button counts the ticked ones');
    assert.ok(html.includes('data-act="sg-dismiss">Dismiss</button>'));
    assert.ok(html.includes('aria-labelledby="sg-9"') && html.includes('id="sg-9"'));

    const move = { ...del, id: 4, action: 'move', workspace: 'k8s', workspaceId: null, reason: null, source: null,
        count: 150, missing: 0, chats: Array.from({ length: 100 }, (_, i) => chat(i + 10, `q${i}`)) };
    const moveHtml = suggestionCardHtml(move, now, 'UTC');
    assert.ok(moveHtml.includes('Suggested by an AI tool · 5 minutes ago<'), moveHtml.slice(0, 600));
    assert.ok(!moveHtml.includes('suggest-why'), 'no reason given: no line for it');
    assert.ok(moveHtml.includes('<p class="suggest-rest">50 more are not listed here: applying takes them too.</p>'));
    assert.ok(moveHtml.includes('data-act="sg-apply">Move 150 chats</button>'));
    assert.ok(!moveHtml.includes('left out unless'), 'starred chats move like the others');
    assert.ok(!moveHtml.includes('Recently deleted'));
    assert.ok(suggestionCardHtml({ ...del, chats: del.chats.map(c => ({ ...c, starred: false })) }, now, 'UTC')
        .includes('<p class="suggest-note">They go to Recently deleted, where they wait 30 days.</p>'));

    const rename = { ...del, id: 5, action: 'rename', title: 'CSV parsing', previousTitle: 'New chat', questions: 12,
        reason: 'Says what it is about.', count: 1, missing: 0, chats: [chat(40, 'How do I parse CSV?')] };
    const renameHtml = suggestionCardHtml(rename, now, 'UTC');
    assert.ok(renameHtml.includes('Now “New chat” · 12 questions · in default'), renameHtml);
    assert.ok(!renameHtml.includes('suggest-pick'), 'a rename names the whole conversation: nothing to untick');
    assert.ok(renameHtml.includes('data-act="sg-read" data-id="40"'));
    assert.ok(renameHtml.includes('data-act="sg-apply">Rename</button>'));
    assert.ok(suggestionCardHtml({ ...rename, previousTitle: null }, now, 'UTC')
        .includes('Now without a name, starting “How do I parse CSV?” · 12 questions · in default'));

    const gone = suggestionCardHtml({ ...del, count: 0, missing: 7, chats: [] }, now, 'UTC');
    assert.ok(gone.includes('Its chats were deleted since: there is nothing left to do.'), gone);
    assert.ok(!gone.includes('sg-apply'), 'only Dismiss is left');
    assert.ok(!gone.includes('of its chats'), 'all gone: said once, under the reason');
    // drawn again (back from another window, after another card was applied): the boxes stay as its user left them
    const kept = suggestionCardHtml(del, now, 'UTC', new Set([1]));
    assert.ok(kept.includes('value="1">') && kept.includes('value="2" checked>'), 'a starred chat ticked by hand stays');
    assert.ok(kept.includes('data-act="sg-apply">Delete 6 chats</button>'));
    const few = suggestionCardHtml({ ...del, count: 3, missing: 0, chats: del.chats.slice(0, 3) }, now, 'UTC');
    assert.ok(!few.includes('sg-more') && !few.includes(' hidden>'), 'three chats: all shown, nothing to open');
});

test('Suggestions: the empty list says how to ask an AI tool for them', () => {
    const { suggestionsEmptyHtml } = render;
    const none = suggestionsEmptyHtml('');
    assert.match(none, /<h3>No suggestions<\/h3>/);
    assert.match(none, /Nothing changes until you apply/);
    assert.match(none, /data-copy="[^"]+"/, 'the example to ask, ready to copy');
    assert.match(suggestionsEmptyHtml('k8s <x>'), /No suggestions match “k8s &lt;x&gt;”/);
});

test('Suggestions: a place in the sidebar and in Quick actions while some wait, and their look', () => {
    assert.deepEqual(render.sidebarTarget({ view: 'prompts', starred: true }, { view: 'suggestions', ws: '' }),
        { view: 'suggestions', workspaceId: null, notebookId: null, starred: false });
    const screen = { view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-07', chats: 3,
        secrets: 0, trash: 0, workspaces: [], savedSearches: [], templates: [], sources: [], models: [], tags: [],
        windowTitle: '', windowActions: [], remindersDue: 0, suggestions: 3 };
    const entry = render.finderEntries(screen).find(e => e.label === 'Suggestions');
    assert.deepEqual(entry.action, { go: { view: 'suggestions', ws: '' } });
    assert.equal(entry.hint, '3 to review');
    assert.ok(!render.finderEntries({ ...screen, suggestions: 0 }).some(e => e.label === 'Suggestions'));
    assert.ok(render.ICONS.idea.includes('aria-hidden="true"'));
    assert.match(STYLES, /\.suggest-card\s*\{[^}]*border/);
    assert.match(STYLES, /\.suggest-chat\s*\{[^}]*display:\s*flex/);
    assert.match(STYLES, /\.suggest-why\s*\{/);
});

test('Highlights into a note: a button over the list, named for what it does', () => {
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(html, /<button[^>]*id="gather-highlights"[^>]*>Save as note<\/button>/);
    assert.match(html, /id="gather-highlights"[^>]*hidden/);
    assert.match(html, /id="gather-highlights"[^>]*title="[^"]*one note[^"]*"/);
});

// ---------------------------------------------------------------- the sidebar: hidden on request, over a narrow window

/** Every rule inside the @media blocks with exactly this query, joined (braces counted, so nested rules stay whole). */
function mediaRules(query) {
    const head = `@media ${query} {`;
    let rules = '';
    for (let at = STYLES.indexOf(head); at >= 0; at = STYLES.indexOf(head, at + 1)) {
        let depth = 1;
        let i = at + head.length;
        for (; i < STYLES.length && depth > 0; i++) {
            if (STYLES[i] === '{') depth++;
            else if (STYLES[i] === '}') depth--;
        }
        rules += `${STYLES.slice(at + head.length, i - 1)}\n`;
    }
    return rules;
}

/** The z-index of the first rule with exactly this selector in these rules. */
function zIndex(rules, selector) {
    const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    return Number(new RegExp(`(?:^|[\\s}])${escaped}\\s*\\{[^}]*z-index:\\s*(\\d+)`).exec(rules)?.[1]);
}

test('Sidebar: a button at the start of the top bar, named once, its title saying what a press does', () => {
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const bar = html.slice(html.indexOf('<header class="topbar">'), html.indexOf('</header>'));
    const button = /<button[^>]*id="side-toggle"[^>]*>/.exec(bar)?.[0];
    assert.ok(button, 'the button in the top bar');
    assert.ok(bar.indexOf('id="side-toggle"') < bar.indexOf('class="brand"'), 'before the name, where people look for it');
    assert.match(button, /type="button"/);
    assert.match(button, /aria-controls="sidebar"/);
    assert.match(button, /aria-expanded="true"/);
    assert.match(button, /aria-label="Sidebar"/); // its state is aria-expanded: the name stays the same
    assert.match(button, /title="Hide the sidebar"/);
    // over a narrow window: Close first in the sidebar, and a shade over the page behind it
    const side = html.slice(html.indexOf('<aside class="sidebar"'), html.indexOf('</aside>'));
    const close = /<button[^>]*id="side-close"[^>]*>([^<]*)<\/button>/.exec(side);
    assert.ok(close, 'Close in the sidebar');
    assert.match(close[0], /type="button"/);
    assert.match(close[0], /aria-label="Close the sidebar"/);
    assert.equal(close[1].trim(), 'Close'); // the word shown is in its name: a voice command finds it
    assert.ok(side.indexOf('id="side-close"') < side.indexOf('id="workspace-list"'), 'first in the sidebar');
    assert.match(html, /<\/aside>\s*<div class="side-scrim" id="side-scrim"><\/div>/);
    assert.ok(render.ICONS.sidebar.includes('aria-hidden="true"'));
    // while the sidebar is out of sight, the top bar names the place on screen, after the app's name
    assert.match(bar, /<\/a>\s*<span class="side-place" id="side-place"><\/span>/);
});

test('Sidebar: the place on screen is named in the top bar only while the sidebar is out of sight', () => {
    assert.match(STYLES, /(?:^|[\s}])\.side-place\s*\{[^}]*display:\s*none/);
    assert.match(mediaRules('(max-width: 900px)'), /(?:^|[\s}])\.side-place\s*\{[^}]*display:\s*block/);
    assert.match(mediaRules('(min-width: 901px)'), /:root\[data-sidebar="hidden"\] \.side-place\s*\{[^}]*display:\s*block/);
    const place = /(?:^|[\s}])\.side-place\s*\{([^}]*)\}/.exec(STYLES)[1];
    assert.match(place, /text-overflow:\s*ellipsis/); // a long workspace name keeps to one line
    assert.match(place, /white-space:\s*nowrap/);
});

test('Sidebar: the button says what a press does, in a wide window and in a narrow one', () => {
    const { sidebarButton } = render;
    assert.deepEqual(sidebarButton({ narrow: false, hidden: false, open: false }),
        { expanded: true, title: 'Hide the sidebar' });
    assert.deepEqual(sidebarButton({ narrow: false, hidden: true, open: false }),
        { expanded: false, title: 'Show the sidebar' });
    // narrow: it waits behind the button until opened, whatever was picked for a wide window
    assert.deepEqual(sidebarButton({ narrow: true, hidden: false, open: false }),
        { expanded: false, title: 'Show the sidebar' });
    assert.deepEqual(sidebarButton({ narrow: true, hidden: true, open: true }),
        { expanded: true, title: 'Hide the sidebar' });
});

test('Sidebar: hidden in a wide window only when picked, kept on this PC, and hidden before the page is drawn', () => {
    const { SIDEBAR_KEY, THEME_KEY, sidebarHiddenFor } = render;
    assert.equal(SIDEBAR_KEY, 'promptbackup.sidebar');
    assert.equal(sidebarHiddenFor('hidden'), true);
    for (const stored of [null, 'shown', '', 'HIDDEN']) assert.equal(sidebarHiddenFor(stored), false, String(stored));
    const code = readFileSync(resolve(STATIC, 'theme.js'), 'utf8');
    for (const stored of [null, 'hidden', 'shown', 'storage off']) {
        const root = { dataset: {} };
        vm.runInNewContext(code, {
            document: { documentElement: root },
            localStorage: { getItem: key => {
                if (stored === 'storage off') throw new Error('The storage is switched off');
                return key === SIDEBAR_KEY ? stored : key === THEME_KEY ? 'dark' : null;
            } },
            matchMedia: () => ({ matches: false }),
        });
        assert.equal(root.dataset.sidebar, sidebarHiddenFor(stored) ? 'hidden' : undefined, String(stored));
        assert.equal(root.dataset.theme, stored === 'storage off' ? 'light' : 'dark', 'the theme as before');
    }
});

test('Sidebar: over a narrow window, picking a place closes it; a popup, a filter or a button beside an entry does not', () => {
    const { closesSidebar } = render;
    assert.equal(closesSidebar({ view: 'prompts', ws: '' }, false), true); // All workspaces
    assert.equal(closesSidebar({ view: 'prompts', ws: '', starred: '1' }, false), true);
    assert.equal(closesSidebar({ view: 'prompts', ws: '4' }, false), true);
    assert.equal(closesSidebar({ view: 'notes', ws: '4', notebook: '9' }, false), true);
    assert.equal(closesSidebar({ saved: '7' }, false), true);
    // a popup opens over it: closing the popup comes back to the sidebar
    assert.equal(closesSidebar({ template: '3' }, false), false);
    assert.equal(closesSidebar({ secrets: '1' }, false), false);
    assert.equal(closesSidebar({ recap: '1' }, false), false);
    // Rename, Delete or New notebook beside an entry
    assert.equal(closesSidebar({ view: 'prompts', ws: '4' }, true), false);
});

test('Sidebar: in a narrow window or a page zoomed in, the list takes the whole width and the sidebar opens over it', () => {
    const { SIDEBAR_NARROW } = render;
    assert.equal(SIDEBAR_NARROW, '(max-width: 900px)'); // the same width in app.js and styles.css
    const narrow = mediaRules(SIDEBAR_NARROW);
    assert.match(narrow, /(?:^|[\s}])\.layout\s*\{[^}]*grid-template-columns:\s*minmax\(0, 1fr\)/);
    assert.match(narrow, /(?:^|[\s}])\.sidebar\s*\{[^}]*display:\s*none/);
    const drawer = /\.side-open \.sidebar\s*\{([^}]*)\}/.exec(narrow)?.[1] ?? '';
    assert.match(drawer, /position:\s*fixed/);
    assert.match(drawer, /display:\s*flex/);
    assert.match(drawer, /overflow-y:\s*auto/);
    assert.match(drawer, /width:\s*min\(/);
    assert.match(drawer, /animation:/); // it slides in
    assert.match(narrow, /\.side-open \.side-head\s*\{[^}]*display:\s*flex/);
    assert.match(narrow, /\.side-open \.side-scrim\s*\{[^}]*display:\s*block/);
    assert.match(narrow, /(?:^|[\s}])\.side-open\s*\{[^}]*overflow:\s*hidden/); // the page behind stays still
    // the shade covers the top bar too (it stays at the top), the sidebar is over the shade
    assert.ok(zIndex(narrow, '.side-open .side-scrim') > zIndex(STYLES, '.topbar'), 'the shade over the top bar');
    assert.ok(zIndex(narrow, '.side-open .sidebar') > zIndex(narrow, '.side-open .side-scrim'), 'the sidebar on top');
    // a wide window: hidden only when picked; Close and the shade belong to the narrow window
    const wide = mediaRules('(min-width: 901px)');
    assert.match(wide, /:root\[data-sidebar="hidden"\] \.layout\s*\{[^}]*grid-template-columns:\s*minmax\(0, 1fr\)/);
    assert.match(wide, /:root\[data-sidebar="hidden"\] \.sidebar\s*\{[^}]*display:\s*none/);
    assert.match(STYLES, /(?:^|[\s}])\.side-head\s*\{[^}]*display:\s*none/);
    assert.match(STYLES, /(?:^|[\s}])\.side-scrim\s*\{[^}]*display:\s*none/);
    // less motion when the computer asks for it; an edge in high contrast, where the shadow is gone
    assert.match(mediaRules('(prefers-reduced-motion: reduce)'), /\.side-open \.sidebar\s*\{[^}]*animation:\s*none/);
    assert.match(mediaRules('(forced-colors: active)'), /\.side-open \.sidebar\s*\{[^}]*border-right:[^;]*CanvasText/);
    // a short window (a page zoomed in): the top bar scrolls away instead of covering half the list
    assert.match(mediaRules('(max-height: 560px)'), /\.topbar\s*\{[^}]*position:\s*static/);
});

test('Sidebar: Quick actions hides or shows it', () => {
    const { finderEntries } = render;
    const screen = { view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-07', chats: 3,
        secrets: 0, trash: 0, workspaces: [], savedSearches: [], templates: [], sources: [], models: [], tags: [],
        windowTitle: '', windowActions: [], theme: 'light', sidebar: true };
    const entry = list => list.find(e => e.action.sidebar);
    const hide = entry(finderEntries(screen));
    assert.equal(hide.label, 'Hide the sidebar');
    assert.equal(hide.group, 'Appearance');
    assert.deepEqual(hide.action, { sidebar: 'switch' });
    assert.equal(hide.icon, 'sidebar');
    assert.match(hide.words, /menu/);
    assert.match(hide.words, /narrow/);
    assert.equal(entry(finderEntries({ ...screen, sidebar: false })).label, 'Show the sidebar');
    // the keyboard shortcuts sheet: Escape closes it too
    const anywhere = render.SHORTCUTS.find(group => group.where === 'Anywhere').keys;
    assert.match(anywhere.find(k => k.keys.includes('Escape')).what, /sidebar/);
});

// ---------------------------------------------------------------- math.js: LaTeX in answers, drawn as MathML
const { toMathML } = mathJs;
const FN = String.fromCharCode(0x2061); // "function application", between sin and its argument
const NBSP = String.fromCharCode(0xa0);
const inner = tex => toMathML(tex)?.replace(/^<math[^>]*>|<\/math>$/g, '');

test('math: letters, numbers, operators and Greek become mi, mn and mo', () => {
    assert.equal(toMathML('x+1'), '<math alttext="x+1"><mi>x</mi><mo>+</mo><mn>1</mn></math>');
    assert.equal(inner('3.14 - y'), '<mn>3.14</mn><mo>−</mo><mi>y</mi>');
    assert.equal(inner(String.raw`\alpha \leq \Gamma`), '<mi>α</mi><mo>≤</mo><mi mathvariant="normal">Γ</mi>');
    assert.equal(inner('a<b'), '<mi>a</mi><mo>&lt;</mo><mi>b</mi>');
    assert.equal(inner('f(x)'), '<mi>f</mi><mo stretchy="false">(</mo><mi>x</mi><mo stretchy="false">)</mo>');
    assert.equal(toMathML('E=mc^2', { display: true }),
        '<math display="block" alttext="E=mc^2"><mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup></math>');
});

test('math: fractions, roots and scripts take one token or a group each, as TeX reads them', () => {
    assert.equal(inner(String.raw`\frac{a+1}{b}`), '<mfrac><mrow><mi>a</mi><mo>+</mo><mn>1</mn></mrow><mi>b</mi></mfrac>');
    assert.equal(inner(String.raw`\frac12`), '<mfrac><mn>1</mn><mn>2</mn></mfrac>');
    assert.equal(inner(String.raw`\sqrt{x}`), '<msqrt><mi>x</mi></msqrt>');
    assert.equal(inner(String.raw`\sqrt[3]{x}`), '<mroot><mi>x</mi><mn>3</mn></mroot>');
    assert.equal(inner('x_i^2'), '<msubsup><mi>x</mi><mi>i</mi><mn>2</mn></msubsup>');
    assert.equal(inner('x^{10}'), '<msup><mi>x</mi><mn>10</mn></msup>');
    assert.equal(inner('x^23'), '<msup><mi>x</mi><mn>2</mn></msup><mn>3</mn>'); // TeX raises only the 2
    assert.ok(inner("f''(x)").startsWith('<msup><mi>f</mi><mo>″</mo></msup>'), inner("f''(x)"));
    assert.equal(inner('90^\\circ'), '<msup><mn>90</mn><mo>∘</mo></msup>');
});

test('math: sums take their limits under and over in display, beside in a line; integrals always beside', () => {
    assert.equal(toMathML(String.raw`\sum_{i=1}^n i`, { display: true }), String.raw`<math display="block" alttext="\sum_{i=1}^n i">`
        + '<munderover><mo>∑</mo><mrow><mi>i</mi><mo>=</mo><mn>1</mn></mrow><mi>n</mi></munderover><mi>i</mi></math>');
    assert.equal(inner(String.raw`\sum_{i=1}^n i`),
        '<msubsup><mo>∑</mo><mrow><mi>i</mi><mo>=</mo><mn>1</mn></mrow><mi>n</mi></msubsup><mi>i</mi>');
    assert.ok(toMathML(String.raw`\int_0^1 f`, { display: true }).includes('<msubsup><mo>∫</mo><mn>0</mn><mn>1</mn></msubsup>'));
    assert.ok(toMathML(String.raw`\lim_{x \to 0} f`, { display: true })
        .includes('<munder><mi>lim</mi><mrow><mi>x</mi><mo>→</mo><mn>0</mn></mrow></munder>'));
    assert.ok(inner(String.raw`\lim_{x \to 0} f`).startsWith('<msub><mi>lim</mi>'));
    // in a fraction of a display formula TeX uses the text style: the limits go beside again
    assert.ok(toMathML(String.raw`\frac{\sum_{i=1}^n i}{2}`, { display: true }).includes('<msubsup><mo>∑</mo>'));
    const THIN = '<mspace width="0.1667em"/>';
    assert.equal(inner(String.raw`\sin x + \log_2 n`), `<mi>sin</mi><mo>${FN}</mo>${THIN}<mi>x</mi><mo>+</mo>`
        + `<msub><mi>log</mi><mn>2</mn></msub><mo>${FN}</mo>${THIN}<mi>n</mi>`);
});

test('math: spaced as TeX spaces it: around function names, no gap after a sign, none inside |x|', () => {
    const THIN = '<mspace width="0.1667em"/>';
    // a thin space between a function name and a letter after it or before it, none before a parenthesis
    assert.equal(inner(String.raw`i\sin\theta`), `<mi>i</mi>${THIN}<mi>sin</mi><mo>${FN}</mo>${THIN}<mi>θ</mi>`);
    assert.equal(inner(String.raw`\sin(x)`), `<mi>sin</mi><mo>${FN}</mo><mo stretchy="false">(</mo><mi>x</mi><mo stretchy="false">)</mo>`);
    // a minus after =, a comma or an opening parenthesis is a sign: drawn close to its number
    assert.equal(inner('a = -1'), '<mi>a</mi><mo>=</mo><mo form="prefix">−</mo><mn>1</mn>');
    assert.equal(inner('f(-x, +y)'), '<mi>f</mi><mo stretchy="false">(</mo><mo form="prefix">−</mo><mi>x</mi><mo>,</mo>'
        + '<mo form="prefix">+</mo><mi>y</mi><mo stretchy="false">)</mo>');
    assert.equal(inner('a - b'), '<mi>a</mi><mo>−</mo><mi>b</mi>');
    // | and / are ordinary characters in TeX: no space around them
    const BAR = '<mo stretchy="false" lspace="0" rspace="0">|</mo>';
    assert.equal(inner('0 < |x|'), `<mn>0</mn><mo>&lt;</mo>${BAR}<mi>x</mi>${BAR}`);
    assert.equal(inner('a/b'), '<mi>a</mi><mo stretchy="false" lspace="0" rspace="0">/</mo><mi>b</mi>');
    // ":=" is one operator, not a colon and an equals sign apart
    assert.equal(inner(String.raw`\theta := 1`), '<mi>θ</mi><mo>:=</mo><mn>1</mn>');
});

test('math: \\text keeps its spaces; fonts map to the math letters of Unicode', () => {
    assert.equal(inner(String.raw`x \text{ if } y`), `<mi>x</mi><mtext>${NBSP}if${NBSP}</mtext><mi>y</mi>`);
    assert.equal(inner(String.raw`\text{50\% off}`), '<mtext>50% off</mtext>');
    assert.equal(inner(String.raw`\mathbb{R}^n`), '<msup><mi>ℝ</mi><mi>n</mi></msup>');
    assert.equal(inner(String.raw`\mathbf{v}`), '<mi>𝐯</mi>');
    assert.equal(inner(String.raw`\mathcal{L}`), '<mi>ℒ</mi>');
    assert.equal(inner(String.raw`\mathrm{d}x`), '<mi mathvariant="normal">d</mi><mi>x</mi>');
    assert.equal(inner(String.raw`\boldsymbol{\theta}`), '<mi>𝜽</mi>');
    assert.equal(inner(String.raw`\operatorname{argmax}`), `<mi>argmax</mi><mo>${FN}</mo>`);
});

test('math: \\left and \\right stretch; matrices, cases and aligned equations are tables', () => {
    assert.equal(inner(String.raw`\left( \frac{a}{b} \right)`), '<mrow><mo fence="true" stretchy="true">(</mo>'
        + '<mfrac><mi>a</mi><mi>b</mi></mfrac><mo fence="true" stretchy="true">)</mo></mrow>');
    assert.equal(inner(String.raw`\begin{pmatrix} a & b \\ c & d \end{pmatrix}`),
        '<mrow><mo fence="true" stretchy="true">(</mo><mtable><mtr><mtd><mi>a</mi></mtd><mtd><mi>b</mi></mtd></mtr>'
        + '<mtr><mtd><mi>c</mi></mtd><mtd><mi>d</mi></mtd></mtr></mtable><mo fence="true" stretchy="true">)</mo></mrow>');
    const cases = inner(String.raw`|x| = \begin{cases} x & x \ge 0 \\ -x & \text{otherwise} \end{cases}`);
    assert.ok(cases.includes('<mo fence="true" stretchy="true">{</mo><mtable class="tex-cases"><mtr>'
        + '<mtd columnalign="left"><mi>x</mi></mtd><mtd columnalign="left"><mi>x</mi><mo>≥</mo><mn>0</mn></mtd></mtr>'), cases);
    const aligned = toMathML(String.raw`\begin{aligned} a &= b + c \\ &= d \end{aligned}`, { display: true });
    assert.ok(aligned.includes('<mtable class="tex-align"><mtr><mtd columnalign="right"><mi>a</mi></mtd>'
        + '<mtd columnalign="left"><mo>=</mo><mi>b</mi><mo>+</mo><mi>c</mi></mtd></mtr>'), aligned);
    // several lines in one display formula: one centred column
    assert.ok(toMathML(String.raw`a = 1 \\ b = 2`, { display: true }).includes('<mtable><mtr><mtd><mi>a</mi>'));
});

test('math: accents, framed answers, binomials, spaces and big delimiters', () => {
    assert.equal(inner(String.raw`\hat{x}`), '<mover accent="true"><mi>x</mi><mo stretchy="false">^</mo></mover>');
    assert.equal(inner(String.raw`\vec{v}`), '<mover accent="true"><mi>v</mi><mo stretchy="false">→</mo></mover>');
    assert.equal(inner(String.raw`\boxed{42}`), '<mrow class="tex-boxed"><mn>42</mn></mrow>');
    assert.equal(inner(String.raw`\binom{n}{k}`), '<mrow><mo fence="true" stretchy="true">(</mo>'
        + '<mfrac linethickness="0"><mi>n</mi><mi>k</mi></mfrac><mo fence="true" stretchy="true">)</mo></mrow>');
    assert.equal(inner(String.raw`a\,b\quad c`), '<mi>a</mi><mspace width="0.1667em"/><mi>b</mi><mspace width="1em"/><mi>c</mi>');
    assert.equal(inner(String.raw`\big( x \big)`), '<mo minsize="1.2em" maxsize="1.2em">(</mo><mi>x</mi><mo minsize="1.2em" maxsize="1.2em">)</mo>');
    assert.equal(inner(String.raw`\{1, 2\}`), '<mo stretchy="false">{</mo><mn>1</mn><mo>,</mo><mn>2</mn><mo stretchy="false">}</mo>');
});

test('math: anything it does not know, or that is broken or too big, comes back as null', () => {
    for (const tex of [String.raw`\foo`, String.raw`\frac{a}{b`, 'x^', 'x^2^3', 'a & b', String.raw`\begin{weird} x \end{weird}`,
        String.raw`\begin{weird}`,
        String.raw`\left( x`, '}', '', '   ', 'x'.repeat(4001), `${'{'.repeat(60)}x${'}'.repeat(60)}`, String.raw`\text{a`]) {
        assert.equal(toMathML(tex), null, tex);
    }
    assert.ok(toMathML('x'.repeat(4000)), 'up to 4,000 characters');
    // a line break only in a display formula; a $ or # inside a formula is not TeX
    assert.equal(toMathML(String.raw`a \\ b`), null);
    assert.equal(toMathML('a $ b'), null);
    assert.equal(toMathML('a # b'), null);
});

test('math: what comes out is escaped MathML from a fixed set of tags and attributes', () => {
    const corpus = [String.raw`\text{<img src=x onerror=alert(1)> & "q"} < \alpha`, String.raw`\frac{a}{b} + \sqrt[3]{x}`,
        String.raw`\sum_{i=1}^n \int_0^1 \lim_{x \to 0}`, String.raw`\left[ \begin{matrix} 1 & 2 \end{matrix} \right]`,
        String.raw`\begin{cases} a & b \end{cases} \begin{aligned} a &= b \end{aligned} \binom{n}{k}`,
        String.raw`\hat{x} \bar{y} \overline{z} \underbrace{w}_{n} \boxed{1} \displaystyle \mathbb{N} \big| \,`];
    const TAGS = new Set(['math', 'mrow', 'mi', 'mn', 'mo', 'mtext', 'mspace', 'msub', 'msup', 'msubsup', 'munder', 'mover',
        'munderover', 'mfrac', 'msqrt', 'mroot', 'mtable', 'mtr', 'mtd', 'mstyle']);
    const ATTRS = new Set(['display', 'alttext', 'mathvariant', 'stretchy', 'fence', 'accent', 'accentunder', 'linethickness',
        'width', 'columnalign', 'class', 'displaystyle', 'scriptlevel', 'minsize', 'maxsize', 'form', 'lspace', 'rspace']);
    for (const tex of corpus) {
        const ml = toMathML(tex, { display: true });
        assert.ok(ml, tex);
        for (const [, tag, attrs] of ml.matchAll(/<\/?([a-z]+)([^>]*)>/g)) {
            assert.ok(TAGS.has(tag), `${tag} in ${tex}`);
            for (const [, name] of attrs.matchAll(/([a-z]+)="[^"<>]*"/g)) assert.ok(ATTRS.has(name), `${name} in ${tex}`);
            assert.match(attrs, /^(?:\s[a-z]+="[^"<>]*")*\s*\/?$/, `attributes of ${tag} in ${tex}`);
        }
    }
    const evil = toMathML(corpus[0]);
    assert.ok(!evil.includes('<img') && evil.includes('&lt;img src=x onerror=alert(1)&gt; &amp; &quot;q&quot;'), evil);
});

test('md math: ChatGPT \\( \\) and \\[ \\] are math, never escaped brackets or emphasis', () => {
    assert.equal(renderMarkdown(String.raw`where \( x_1 \) and \( y_2 \) are inputs`), '<p>where '
        + '<span class="math" data-tex="x_1"><math alttext="x_1"><msub><mi>x</mi><mn>1</mn></msub></math></span> and '
        + '<span class="math" data-tex="y_2"><math alttext="y_2"><msub><mi>y</mi><mn>2</mn></msub></math></span> are inputs</p>');
    assert.equal(renderMarkdown(String.raw`The energy is:
\[
E = mc^2
\]
So the mass...`), '<p>The energy is:</p>\n<span class="math math-block" data-tex="E = mc^2"><math display="block" '
        + 'alttext="E = mc^2"><mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup></math></span>\n<p>So the mass...</p>');
    // a display formula inside a sentence breaks the line, as in ChatGPT
    assert.ok(renderMarkdown(String.raw`so \[ x = 1 \] holds`).startsWith('<p>so <span class="math math-block" data-tex="x = 1">'));
});

test('md math: Claude and Gemini $$ … $$ and $ … $', () => {
    assert.equal(renderMarkdown(String.raw`$$\frac{1}{2}$$`), String.raw`<span class="math math-block" data-tex="\frac{1}{2}">`
        + String.raw`<math display="block" alttext="\frac{1}{2}"><mfrac><mn>1</mn><mn>2</mn></mfrac></math></span>`);
    assert.ok(renderMarkdown('$$\na^2 + b^2 = c^2\n$$').startsWith('<span class="math math-block" data-tex="a^2 + b^2 = c^2">'));
    assert.equal(renderMarkdown('so $a^2$ grows'),
        '<p>so <span class="math" data-tex="a^2"><math alttext="a^2"><msup><mi>a</mi><mn>2</mn></msup></math></span> grows</p>');
    assert.ok(renderMarkdown('so $2^{10} = 1024$, a kilo').includes('<span class="math" data-tex="2^{10} = 1024">'));
    assert.equal(renderMarkdown('is $$x$$ here'), '<p>is <span class="math math-block" data-tex="x">'
        + '<math display="block" alttext="x"><mi>x</mi></math></span> here</p>');
    assert.equal(renderMarkdown('Text\n$$x$$'), '<p>Text</p>\n<span class="math math-block" data-tex="x">'
        + '<math display="block" alttext="x"><mi>x</mi></math></span>');
    // text after the closing $$ makes the line a paragraph that holds the formula
    assert.equal(renderMarkdown('$$x$$ and more'), '<p><span class="math math-block" data-tex="x">'
        + '<math display="block" alttext="x"><mi>x</mi></math></span> and more</p>');
    // a code fence before the closing $$ wins: no formula swallows code
    assert.ok(renderMarkdown('$$\n```\ncode\n```\n$$').includes('<pre><code>code\n</code></pre>'));
    // an unclosed $$ stays a pair: its second $ opens no formula either
    assert.equal(renderMarkdown('$$a$'), '<p>$$a$</p>');
});

test('md math: prices, shell variables, escaped dollars and code keep their dollar signs', () => {
    assert.equal(renderMarkdown('costs $5 and $10, or $5-$7'), '<p>costs $5 and $10, or $5-$7</p>');
    assert.equal(renderMarkdown('copy $HOME/$USER and ${A}/${B}'), '<p>copy $HOME/$USER and ${A}/${B}</p>');
    assert.equal(renderMarkdown('the $n$th term'), '<p>the $n$th term</p>');
    assert.equal(renderMarkdown(String.raw`\$5 and \$6`), '<p>$5 and $6</p>');
    assert.equal(renderMarkdown(String.raw`price $$ tag`), '<p>price $$ tag</p>');
    assert.equal(renderMarkdown('`$x$` and `\\(y\\)`'), '<p><code>$x$</code> and <code>\\(y\\)</code></p>');
    assert.equal(renderMarkdown('```\n$$x$$\n```'), '<pre><code>$$x$$\n</code></pre>');
    // an escaped bracket in prose stays a bracket
    assert.equal(renderMarkdown(String.raw`see \[note\] and \[1\]`), '<p>see [note] and [1]</p>');
});

test('md math: openers that never close cost no time; a closing delimiter far away closes no formula', () => {
    for (const text of [String.raw`\( x `.repeat(60000), String.raw`\[ x= `.repeat(60000)]) {
        const t = performance.now();
        const html = renderMarkdown(text);
        const ms = performance.now() - t;
        assert.ok(ms < 1500, `${Math.round(ms)} ms for ${text.length} characters`); // read once, not once per opener
        assert.ok(!html.includes('<math'), 'no formula');
    }
    // a formula is at most 4,000 characters: \( … \) further apart is prose with escaped parentheses
    const far = renderMarkdown(String.raw`\( start ${'word '.repeat(1000)}end \)`);
    assert.ok(!far.includes('<math') && !far.includes('class="tex"') && far.startsWith('<p>( start word'), far.slice(0, 60));
    const farDollars = renderMarkdown(`$$ start ${'word '.repeat(1000)}end $$`);
    assert.ok(!farDollars.includes('<math') && !farDollars.includes('class="tex"'), farDollars.slice(0, 60));
});

test('md math: a formula it cannot draw is shown as it was written, never mangled', () => {
    assert.equal(renderMarkdown(String.raw`see \( \foo_1 \) here`), String.raw`<p>see <code class="tex">\( \foo_1 \)</code> here</p>`);
    assert.equal(renderMarkdown('$$\n\\foo_1\n$$'), '<pre class="tex"><code>$$\n\\foo_1\n$$</code></pre>');
});

test('md math: in lists, quotes and tables; markup inside a formula stays text', () => {
    const list = renderMarkdown(String.raw`- first \( a \)
- second:
  $$
  b
  $$`);
    assert.ok(list.includes('<li>first <span class="math" data-tex="a">'), list);
    assert.ok(list.includes('<span class="math math-block" data-tex="b">'), list);
    assert.ok(renderMarkdown(String.raw`> quote \( q \)`).startsWith('<blockquote>\n<p>quote <span class="math"'));
    const table = renderMarkdown('| f | value |\n|---|---|\n| \\( x^2 \\) | 4 |');
    assert.ok(table.includes('<td><span class="math" data-tex="x^2">'), table);
    const evil = renderMarkdown(String.raw`\( \text{<img src=x onerror=alert(1)>} \) and $$\text{<script>}$$`);
    assert.ok(!/<img|<script/.test(evil), evil);
});

test('math: wide formulas scroll; table columns align; framed answers have a frame', () => {
    assert.match(STYLES, /\.math-block\s*\{[^}]*display:\s*block/);
    assert.match(STYLES, /\.math-block\s*\{[^}]*overflow-x:\s*auto/);
    // Chrome lays a cell's math out as a block box, which only the -webkit- values move (its own is -webkit-center)
    assert.match(STYLES, /mtd\[columnalign="left"\]\s*\{[^}]*text-align:\s*left;\s*text-align:\s*-webkit-left/);
    assert.match(STYLES, /mtd\[columnalign="right"\]\s*\{[^}]*text-align:\s*right;\s*text-align:\s*-webkit-right/);
    assert.match(STYLES, /\.tex-boxed\s*\{[^}]*border:/);
    // the PDF export has a stylesheet of its own: formulas look the same on paper
    const html = buildPrintDocument([prompt({ response: String.raw`\[ \boxed{x} \]` })], { renderMarkdown });
    assert.ok(html.includes('<span class="math math-block" data-tex="\\boxed{x}">'), html);
    for (const rule of [/\.math-block\s*\{[^}]*display:\s*block/, /\.tex-boxed\s*\{[^}]*border:/,
        /mtd\[columnalign="right"\]\s*\{[^}]*-webkit-right/, /\.tex-align mtd\s*\{/, /\.tex-cases mtd:first-child\s*\{/]) {
        assert.match(html, rule);
    }
});

test('math: a copied selection holds each formula as TeX between $ signs, not a letter per line', () => {
    const { texForCopy } = render;
    assert.equal(texForCopy('x^2', false), '$x^2$');
    assert.equal(texForCopy(String.raw`\frac{a}{b}`, true), String.raw`$$\frac{a}{b}$$`);
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /document\.addEventListener\('copy', copyWithTex\)/);
});

test('math: marks never split a formula: search words pass it by, highlights and differences take it whole', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /closest\('mark:not\(\.hl\), \.math(?:, [^']+)?'\)/); // search words
    assert.match(app, /function shownTextNodes[\s\S]{0,900}?\.math/); // a formula is one piece of the shown text
    assert.match(app, /function shownParts[\s\S]{0,900}?dataset\.tex/); // its TeX source, as highlights keep it
    assert.match(app, /function markText[\s\S]{0,1400}?whole/);
    assert.match(app, /function markRanges[\s\S]{0,1600}?whole/);
});

// ---------------------------------------------------------------- Back and Forward

/** One tab's history as the app sees it: entries with their state; the browser gets to a traversal later, as it does. */
class FakeHistory {
    constructor(url) {
        this.entries = [{ state: null, url }];
        this.at = 0;
        this.asked = [];
        this.heard = () => {};
    }

    get state() {
        return this.entries[this.at].state;
    }

    get urls() {
        return this.entries.map(entry => entry.url);
    }

    get search() {
        return new URL(this.entries[this.at].url, 'http://localhost').search;
    }

    pushState(state, unused, url = this.entries[this.at].url) {
        this.entries.splice(this.at + 1, Infinity, { state: structuredClone(state), url });
        this.at++;
    }

    replaceState(state, unused, url = this.entries[this.at].url) {
        this.entries[this.at] = { state: structuredClone(state), url };
    }

    go(delta) {
        this.asked.push(delta);
    }

    back() {
        this.go(-1);
    }

    forward() {
        this.go(1);
    }

    /** The traversals asked for, one popstate each (one out of range is ignored, as a browser does). */
    settle() {
        while (this.asked.length) {
            const to = this.at + this.asked.shift();
            if (to < 0 || to >= this.entries.length) continue;
            this.at = to;
            this.heard({ state: this.state });
        }
    }
}

const chatAt = (id, hl = null) => ({ kind: 'chat', id, hl });

test('Back and Forward: the address names what is open over the list: a chat, a conversation on one page, a note', () => {
    const { linkedPlace, placeParams, samePlace } = render;
    assert.deepEqual(linkedPlace('?chat=17'), chatAt(17));
    assert.deepEqual(linkedPlace('?view=notes&chat=17&hl=45'), chatAt(17, 45));
    assert.deepEqual(linkedPlace('?q=kafka&read=9'), { kind: 'read', id: 9 });
    assert.deepEqual(linkedPlace('?view=notes&note=3'), { kind: 'note', id: 3 });
    for (const hl of ['x', '0', '-3', '1.5', '']) assert.deepEqual(linkedPlace(`?chat=17&hl=${hl}`), chatAt(17), hl);
    for (const search of ['', '?q=chat', '?chat=', '?chat=0', '?chat=-3', '?chat=1.5', '?chat=abc', '?hl=4', '?read=x',
        '?note=07', '?chat=99999999999999999999']) {
        assert.equal(linkedPlace(search), null, search);
    }
    assert.deepEqual(placeParams(null), []);
    assert.deepEqual(placeParams(chatAt(17)), [['chat', '17']]);
    assert.deepEqual(placeParams(chatAt(17, 45)), [['chat', '17'], ['hl', '45']]);
    assert.deepEqual(placeParams({ kind: 'read', id: 9 }), [['read', '9']]);
    assert.deepEqual(placeParams({ kind: 'note', id: 3 }), [['note', '3']]);
    for (const place of [chatAt(17), chatAt(17, 45), { kind: 'read', id: 9 }, { kind: 'note', id: 3 }]) {
        assert.deepEqual(linkedPlace(`?view=notes&${new URLSearchParams(placeParams(place))}`), place, 'there and back');
    }
    assert.ok(samePlace(null, null));
    assert.ok(samePlace(chatAt(1), chatAt(1, 5)), 'the same chat, at one of its highlights');
    assert.ok(!samePlace(chatAt(1), { kind: 'read', id: 1 }));
    assert.ok(!samePlace(chatAt(1), chatAt(2)));
    assert.ok(!samePlace(chatAt(1), null));
});

test('Back and Forward: what opens is a new entry; a step through its conversation or the same chat again is not', () => {
    const { placeEntry, closeSteps } = render;
    const list = { n: 0, base: 0, place: null };
    assert.deepEqual(placeEntry(list, chatAt(5)), { how: 'push', n: 1, base: 0 }, 'a chat over the list');
    const five = { n: 1, base: 0, place: chatAt(5) };
    assert.deepEqual(placeEntry(five, chatAt(8)), { how: 'push', n: 2, base: 0 }, 'a related answer, over the chat');
    assert.deepEqual(placeEntry(five, { kind: 'read', id: 5 }), { how: 'push', n: 2, base: 0 }, 'its conversation');
    assert.deepEqual(placeEntry(five, chatAt(6), { step: true }), { how: 'replace', n: 1, base: 0 }, 'the next question');
    assert.deepEqual(placeEntry(five, chatAt(5)), { how: 'none', n: 1, base: 0 }, 'after an edit, a move or a Cancel');
    assert.deepEqual(placeEntry(five, chatAt(5, 12)), { how: 'replace', n: 1, base: 0 }, 'at one of its highlights');
    assert.deepEqual(placeEntry({ n: 3, base: 3, place: null }, chatAt(2), { step: true }), { how: 'push', n: 4, base: 3 });
    assert.equal(closeSteps(five), 1, 'closed: back to the list');
    assert.equal(closeSteps({ n: 4, base: 1, place: chatAt(9) }), 3, 'past every place opened since');
    assert.equal(closeSteps({ n: 0, base: 0, place: chatAt(5) }), 0, 'a link opened straight: no list under it');
    assert.equal(closeSteps({ n: 2, base: 2, place: null }), 0);
    assert.equal(closeSteps({ n: 3, base: 1, place: null }), 0, 'nothing open: nothing to close');
});

test('Back and Forward: the history follows the app, and waits for the browser before it writes again', () => {
    const { trail, trailStart, trailOpen, trailClosed, trailPush, trailReplace, trailHeard, trailStay, trailMoved } = render;
    const kept = { ...trail };
    let list = 'notes';
    const fake = new FakeHistory('/?view=notes');
    trail.history = fake;
    trail.address = place => `/?view=${list}${place ? `&${new URLSearchParams(render.placeParams(place))}` : ''}`;
    try {
        fake.heard = e => trailHeard(e.state);
        assert.equal(trailStart('?view=notes'), null);
        assert.deepEqual(fake.state, { pb: 1, n: 0, base: 0 }, 'the first entry becomes one of the app\'s');
        trailOpen(chatAt(5)); // a chat from the list
        trailOpen(chatAt(8)); // one of its related answers
        trailOpen(chatAt(9), { step: true }); // the next question of that conversation
        trailReplace(); // the list searched again behind it
        assert.deepEqual(fake.urls, ['/?view=notes', '/?view=notes&chat=5', '/?view=notes&chat=9']);
        assert.deepEqual(fake.state, { pb: 1, n: 2, base: 0 });
        // Back over a form opened from the chat: the form goes, and the history stays where it was
        fake.heard = e => trailHeard(e.state) || trailStay(e.state);
        fake.back();
        fake.settle();
        assert.equal(fake.at, 2);
        assert.deepEqual([trail.n, trail.base], [2, 0]);
        // a Back that travels: the chat before; Forward: the one after
        let moved;
        fake.heard = e => {
            if (!trailHeard(e.state)) moved = trailMoved(e.state, fake.search);
        };
        fake.back();
        fake.settle();
        assert.deepEqual(moved, chatAt(5));
        assert.deepEqual([trail.n, trail.base], [1, 0]);
        fake.forward();
        fake.settle();
        assert.deepEqual(moved, chatAt(9));
        // closed (Escape): back past both chats to the list; another view at once (Quick actions) waits for that
        moved = 'not moved';
        trailClosed();
        list = 'code';
        trailPush();
        assert.equal(fake.at, 2, 'nothing written before the browser has landed');
        fake.settle();
        assert.equal(moved, 'not moved', 'the app\'s own step back is no travel');
        assert.deepEqual(fake.urls, ['/?view=notes', '/?view=code'], 'the list as it was, then the new view');
        assert.deepEqual(fake.state, { pb: 1, n: 1, base: 1 });
        assert.equal(trail.place, null);
        // a link straight to a chat (no list under it): closed, its entry becomes the list
        const tab = new FakeHistory('/?view=code&chat=4');
        trail.history = tab;
        tab.heard = e => trailHeard(e.state);
        assert.deepEqual(trailStart('?view=code&chat=4'), chatAt(4));
        trailOpen(chatAt(4), { travel: true }); // shown: its entry is there already
        assert.equal(tab.entries.length, 1);
        trailClosed();
        assert.deepEqual(tab.urls, ['/?view=code']);
        assert.deepEqual(tab.state, { pb: 1, n: 0, base: 0 });
        // a reload: the entry knows where it is, and nothing is added
        const reloaded = new FakeHistory('/?view=code&chat=9');
        reloaded.entries[0].state = { pb: 1, n: 3, base: 1 };
        trail.history = reloaded;
        assert.deepEqual(trailStart('?view=code&chat=9'), chatAt(9));
        assert.deepEqual([trail.n, trail.base], [3, 1]);
        assert.equal(reloaded.entries.length, 1);
    } finally {
        Object.assign(trail, kept);
    }
});

test('Back and Forward: a box over the first page gets an entry behind it, so Back closes the box, not the app', () => {
    const { trail, trailStart, trailGuard } = render;
    const kept = { ...trail };
    try {
        trail.address = place => `/${place ? `?${new URLSearchParams(render.placeParams(place))}` : ''}`;
        const first = new FakeHistory('/');
        trail.history = first;
        trailStart('');
        trailGuard();
        assert.deepEqual(first.urls, ['/', '/']);
        assert.deepEqual(first.state, { pb: 1, n: 1, base: 1 });
        trailGuard();
        assert.equal(first.entries.length, 2, 'once: the app has an entry behind it now');
        const linked = new FakeHistory('/?chat=4');
        trail.history = linked;
        trailStart('?chat=4');
        trailGuard();
        assert.deepEqual(linked.urls, ['/?chat=4', '/?chat=4']);
        assert.deepEqual(linked.state, { pb: 1, n: 1, base: 0 }, 'closing the chat still goes back to the first entry');
    } finally {
        Object.assign(trail, kept);
    }
});

test('Back and Forward: a link to a chat in a note opens it here, so Back comes back to the note', () => {
    const { chatLinkPlace } = render;
    const origin = 'http://localhost:18080';
    assert.deepEqual(chatLinkPlace('/?chat=2&hl=12', origin), chatAt(2, 12));
    assert.deepEqual(chatLinkPlace('http://localhost:18080/?chat=2', origin), chatAt(2));
    assert.deepEqual(chatLinkPlace('?chat=2', origin), chatAt(2));
    for (const href of ['https://example.com/?chat=2', 'http://localhost:18081/?chat=2', '/api/prompts?chat=2',
        '/notes?chat=2', '/?q=chat', '#chat=2', 'javascript:alert(1)', '', null]) {
        assert.equal(chatLinkPlace(href, origin), null, String(href));
    }
});

test('Back and Forward: on the keyboard shortcuts sheet, with a Mac\'s own keys on a Mac', () => {
    const { shortcutsHtml, SHORTCUTS } = render;
    assert.ok(shortcutsHtml().includes('<kbd>Alt</kbd>+<kbd>←</kbd> or <kbd>Alt</kbd>+<kbd>→</kbd>'));
    assert.ok(shortcutsHtml(true).includes('<kbd>⌘</kbd>+<kbd>[</kbd> or <kbd>⌘</kbd>+<kbd>]</kbd>'));
    assert.ok(!shortcutsHtml(true).includes('<kbd>Alt</kbd>+<kbd>←</kbd>'));
    const back = SHORTCUTS.find(group => group.where === 'Anywhere').keys.find(k => k.keys.includes('Alt+ArrowLeft'));
    assert.match(back.what, /^Back or forward/);
});

test('Back and Forward: wired to the browser: entries for views and popups, Back closes what is on top first', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(app, /window\.addEventListener\('popstate', onTravel\)/);
    assert.doesNotMatch(app, /history\.(replaceState|pushState)\(null/, 'every entry keeps its place in the trail');
    assert.match(app, /function writeUrl\(\) \{\s+trailReplace\(\);/);
    assert.match(app, /function goTo\([\s\S]{0,800}?trailPush\(\)/, 'a sidebar entry: a new entry');
    assert.match(app, /function applySavedSearch\([\s\S]{0,500}?trailPush\(\)/, 'a saved search: a new entry');
    assert.match(app, /function closeModal\(\) \{[\s\S]{0,200}?trailClosed\(\)/, 'closed: back to the list');
    assert.match(app, /openPrompt\(to, \{ focusTitle: true, step: true, find: chat\?\.find \}\)/, 'the thread bar steps');
    assert.match(app, /openPrompt\(to, \{ focusTitle: true, step: true, find: \{ \.\.\.chat\.find, focus: then \} \}\)/);
    for (const kind of ['chat', 'read', 'note']) assert.match(app, new RegExp(`place: \\{ kind: '${kind}'`), kind);
    assert.match(app, /addEventListener\('beforeunload'/, 'unsaved words: the browser asks before the app is left');
    assert.match(app, /addEventListener\('toggle'[\s\S]{0,400}?trailGuard\(\)/, 'a box over the first page');
    assert.match(app, /function openSidebar\(\) \{[\s\S]{0,120}?trailGuard\(\)/, 'the sidebar over a narrow page');
    assert.match(app, /if \(place\) \{\s+trailOpen\(place, \{ step, travel \}\);\s+\} else \{\s+trailGuard\(\);/,
        'a form over a chat opened from a link');
    assert.match(app, /function travelTo[\s\S]{0,900}?trail\.history\?\.go\(direction\)/, 'no Back press is lost');
    const start = html.indexOf('<dialog class="modal" id="modal"');
    const head = html.slice(start, html.indexOf('</header>', start));
    const back = /<button[^>]*id="modal-back"[^>]*>/.exec(head)?.[0];
    assert.ok(back, 'a Back button in the popup\'s head');
    assert.ok(head.indexOf('id="modal-back"') < head.indexOf('id="modal-title"'), 'before the title, where Back is');
    assert.match(back, /type="button"/);
    assert.match(back, / hidden/);
    assert.match(back, /aria-label="Back"/);
    assert.ok(render.ICONS.back.includes('aria-hidden="true"'));
});

test('Starred in your own order: chats move only while the list shows every starred chat in that order', () => {
    const { starOrderShown } = render;
    const starred = { view: 'prompts', starred: true, q: '', model: '', source: '', tags: [], from: '', to: '',
        contains: [], sort: 'auto' };
    assert.equal(starOrderShown(starred), true);
    assert.equal(starOrderShown({ ...starred, sort: 'custom' }), true);
    for (const [what, change] of [['words', { q: 'kafka' }], ['a model', { model: 'gpt-5' }],
        ['an AI tool', { source: 'claude-code' }], ['a tag', { tags: ['java'] }], ['a first day', { from: '2026-12-01' }],
        ['a last day', { to: '2026-12-07' }], ['what the chats hold', { contains: ['code'] }],
        ['newest first', { sort: 'newest' }], ['oldest first', { sort: 'oldest' }], ['relevance', { sort: 'relevance' }],
        ['every chat', { starred: false }], ['notes', { view: 'notes' }], ['the code view', { view: 'code' }]]) {
        assert.equal(starOrderShown({ ...starred, ...change }), false, what);
    }
});

test('Starred in your own order: a card\'s Move up and Move down, dimmed at the ends, named for a screen reader', () => {
    const { orderButtonsHtml } = render;
    const middle = orderButtonsHtml(12, 3, 9, false);
    assert.equal((middle.match(/<button type="button"/g) ?? []).length, 2);
    assert.match(middle, /data-act="star-up"[^>]*aria-label="Move answer #12 up"/);
    assert.match(middle, /data-act="star-down"[^>]*aria-label="Move answer #12 down"/);
    assert.doesNotMatch(middle, /aria-disabled/);
    assert.match(middle, /title="Move up \(Alt\+↑\); with Shift, to the top"/);
    assert.match(middle, /title="Move down \(Alt\+↓\); with Shift, to the bottom"/);
    const top = orderButtonsHtml(12, 0, 9);
    assert.match(top, /data-act="star-up"[^>]*aria-disabled="true"/);
    assert.doesNotMatch(top, /data-act="star-down"[^>]*aria-disabled/);
    const bottom = orderButtonsHtml(12, 8, 9);
    assert.match(bottom, /data-act="star-down"[^>]*aria-disabled="true"/);
    assert.doesNotMatch(bottom, /data-act="star-up"[^>]*aria-disabled/);
    assert.equal(orderButtonsHtml(12, 0, 1).match(/aria-disabled="true"/g).length, 2, 'the only one: nowhere to go');
    assert.match(orderButtonsHtml(12, 3, 9, true), /title="Move up \(⌥↑\); with Shift, to the top"/, 'a Mac says ⌥');
    assert.ok(render.ICONS.up.includes('aria-hidden="true"') && render.ICONS.down.includes('aria-hidden="true"'));
});

test('Starred in your own order: where a moved chat went, for a screen reader, and the page it is on now', () => {
    const { starMovedText, starPage } = render;
    assert.equal(starMovedText('up', 3, { position: 2, total: 9 }), 'Moved up: 2 of 9');
    assert.equal(starMovedText('down', 3, { position: 4, total: 9 }), 'Moved down: 4 of 9');
    assert.equal(starMovedText('top', 7, { position: 1, total: 9 }), 'Moved to the top: 1 of 9');
    assert.equal(starMovedText('bottom', 7, { position: 9, total: 9 }), 'Moved to the bottom: 9 of 9');
    assert.equal(starMovedText('up', 1, { position: 1, total: 9 }), 'Already at the top');
    assert.equal(starMovedText('top', 1, { position: 1, total: 9 }), 'Already at the top');
    assert.equal(starMovedText('down', 9, { position: 9, total: 9 }), 'Already at the bottom');
    assert.equal(starMovedText('bottom', 9, { position: 9, total: 9 }), 'Already at the bottom');
    assert.equal(starPage(1), 0);
    assert.equal(starPage(20), 0, 'a page holds 20');
    assert.equal(starPage(21), 1, 'the first chat of the second page');
    assert.equal(starPage(41), 2);
});

test('Starred in your own order: after Alt+↑ or Alt+↓ the keyboard is back on the control it was on', () => {
    const { cardFocusSelector } = render;
    const on = (act, sel = false) => ({ dataset: act ? { act } : {}, matches: s => sel && s === 'input.sel' });
    assert.equal(cardFocusSelector(on('star-down'), 'star-up'), 'button[data-act="star-down"]', 'the other arrow');
    assert.equal(cardFocusSelector(on('open'), 'star-up'), 'button[data-act="open"]');
    assert.equal(cardFocusSelector(on('star'), 'star-down'), 'button[data-act="star"]');
    assert.equal(cardFocusSelector(on(null, true), 'star-up'), 'input.sel', 'the checkbox');
    assert.equal(cardFocusSelector(on(null), 'star-up'), 'button[data-act="star-up"]', 'anything else: the arrow');
    assert.equal(cardFocusSelector(null, 'star-down'), 'button[data-act="star-down"]');
    assert.equal(cardFocusSelector(on('x"] *'), 'star-up'), 'button[data-act="star-up"]', 'never a made-up selector');
});

test('Starred in your own order: Alt+↑ and Alt+↓ on the keyboard shortcuts sheet, ⌥ on a Mac', () => {
    const { shortcutsHtml, SHORTCUTS } = render;
    const group = SHORTCUTS.find(g => g.where === 'In the Starred list');
    assert.ok(group, 'a place of its own on the sheet');
    assert.equal(group.keys[0].what, 'Move the chat up or down in your order; with Shift, to the top or the bottom');
    assert.ok(shortcutsHtml().includes('<kbd>Alt</kbd>+<kbd>↑</kbd> or <kbd>Alt</kbd>+<kbd>↓</kbd>'));
    assert.ok(shortcutsHtml(true).includes('<kbd>⌥</kbd>+<kbd>↑</kbd> or <kbd>⌥</kbd>+<kbd>↓</kbd>'));
    assert.ok(shortcutsHtml(true).includes('<kbd>⌘</kbd>+<kbd>[</kbd>'), 'Back keeps its own keys on a Mac');
});

test('Starred in your own order: a saved search says it keeps your order', () => {
    assert.equal(render.describeSearch({ ...SEARCH, starred: true, sort: 'custom' }),
        'Answers in every workspace: starred only, in your order');
});

test('Starred in your own order: after a move the list shows the page the chat went to, quiet while it redraws', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /promptCard\(item, ordered \? state\.page \* PAGE_SIZE \+ i : null, total\)/,
        'a card\'s place counts the pages before it: the top of page 2 is not the top of the list');
    const move = app.slice(app.indexOf('async function moveStar('), app.indexOf('\n}\n', app.indexOf('async function moveStar(')));
    assert.match(move, /state\.page = starPage\(place\.position\);\s+await runSearch\(\{ keepSelection: true \}\);/,
        'the list goes to the page the chat went to');
    for (const region of ['results', 'stats']) {
        assert.match(move, new RegExp(`el\\.${region}\\.setAttribute\\('aria-live', 'off'\\);[\\s\\S]*?finally[\\s\\S]*?`
            + `el\\.${region}\\.setAttribute\\('aria-live', 'polite'\\);`), `${region}: quiet while redrawn, then heard again`);
    }
});

test('Starred in your own order: wired up: the sort, the cards, the keys, the request and what it says', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    const start = html.indexOf('<select id="sort"');
    const sort = html.slice(start, html.indexOf('</select>', start));
    assert.match(sort, /<option value="custom" id="sort-custom">Your order<\/option>/);
    assert.match(app, /moveStar: \(id, to, workspaceId\) => request\('POST', `\/api\/prompts\/\$\{id\}\/star\/move`,\s+\{ to, workspaceId \}\)/);
    assert.match(app, /const starredList = state\.view === 'prompts' && state\.starred;\s+if \(starredList\) el\.sort\.options\[0\]\.after\(el\.sortCustom\);[^\n]*\s+else el\.sortCustom\.remove\(\);/,
        'Your order: a choice in the Starred list only, gone from the list anywhere else');
    assert.match(app, /if \(!starredList && state\.sort === 'custom'\) state\.sort = 'auto';/);
    assert.match(app, /function syncControls\(\) \{\s+syncSortChoices\(\);/);
    assert.match(app, /el\.starred\.addEventListener\('change', \(\) => \{\s+state\.starred = el\.starred\.checked;\s+syncSortChoices\(\);/);
    assert.match(app, /const ordered = starOrderShown\(state\);[\s\S]{0,300}?promptCard\(item, ordered \?/,
        'the cards of the Starred list get their places');
    assert.match(app, /if \(act === 'star-up' \|\| act === 'star-down'\) \{\s+return orderMove\(card, act, event\.shiftKey, event\.detail === 0\);/,
        'Enter or Space on the button is the keyboard too');
    assert.match(app, /\(e\.key === 'ArrowUp' \|\| e\.key === 'ArrowDown'\) && e\.altKey && !e\.ctrlKey && !e\.metaKey[\s\S]{0,400}?orderMove\(card, act, e\.shiftKey, true, cardFocusSelector\(document\.activeElement, act\)\)/);
    assert.match(app, /async function moveStar\([\s\S]{0,900}?card\?\.querySelector\(focusOn\)\?\.focus\(\{ focusVisible: keyboard \}\)/,
        'the button the redraw took away comes back with its focus ring for the keyboard');
    assert.match(app, /SORT_WORDS = \{[^}]*custom: 'in your order'/);
    assert.match(html, /<p class="sr-only" id="list-status" role="status"><\/p>/);
    assert.match(css, /\.card\.unstarred \.order-btns \{ visibility: hidden; \}/, 'a star just taken off: no place');
    assert.match(css, /@media \(prefers-reduced-motion: reduce\) \{\s+\.card\.moved \{ animation: none; \}/);
});

test('Listen: an answer is read sentence by sentence; "Dr." and "e.g." end none, and marks alone are not read', () => {
    const { sentenceSpans } = render;
    const said = (text, locale = 'en-US', segmenter) => sentenceSpans(text, locale, segmenter)
        .map(({ start, end }) => text.slice(start, end));
    assert.deepEqual(said('Hello there. This is Dr. Smith, e.g. a test! Is it? Yes... 3.14 is pi.'),
        ['Hello there.', 'This is Dr. Smith, e.g. a test!', 'Is it?', 'Yes...', '3.14 is pi.']);
    assert.deepEqual(sentenceSpans('  One.  Two.  ', 'en-US'), [{ start: 2, end: 6 }, { start: 8, end: 12 }],
        'the spaces around a sentence are not part of it');
    assert.deepEqual(said('Mr. and Mrs. Brown met Prof. Lee vs. the rest. Done.'),
        ['Mr. and Mrs. Brown met Prof. Lee vs. the rest.', 'Done.']);
    assert.deepEqual(said('Done.\n— …\n'), ['Done.'], 'a line of a dash or dots alone says nothing');
    assert.deepEqual(said(''), []);
    assert.deepEqual(said('... ---'), []);
    assert.deepEqual(said('これはペンです。あれは本です。', 'ja'), ['これはペンです。', 'あれは本です。']);
    assert.deepEqual(said('No Segmenter here. Still split! Right?', 'en-US', null),
        ['No Segmenter here.', 'Still split!', 'Right?'], 'a browser without Intl.Segmenter still gets sentences');
    assert.deepEqual(said('A last one without a stop', 'en-US', null), ['A last one without a stop']);
});

test('Listen: a stop inside code words (`.DLT`, `app.js`) ends no sentence; the words are read as written', () => {
    const { runSentences } = render;
    const said = pieces => runSentences(pieces, 'en-US').map(s => s.text);
    assert.deepEqual(said([{ text: 'It goes to a topic with ' }, { text: '.DLT', code: true },
        { text: ' at the end. Then\n  stop.' }]), ['It goes to a topic with .DLT at the end.', 'Then stop.'],
        'one sentence through the code, and the spaces of the page read as one');
    assert.deepEqual(said([{ text: 'Run ' }, { text: 'npm test', code: true }, { text: '. Then ' },
        { text: 'app.js', code: true }, { text: ' loads.' }]), ['Run npm test.', 'Then app.js loads.'],
        'a stop after the code still ends one');
    assert.deepEqual(said([{ text: 'Roses are red' }, { text: '\n', hard: true }, { text: 'Violets are blue' }]),
        ['Roses are red', 'Violets are blue'], 'a line break of its own (<br>) ends one');
    assert.deepEqual(said([{ text: 'The wait is ' }, { text: ' a formula ', whole: true }, { text: ', so wait.' }]),
        ['The wait is a formula, so wait.'], 'no space before the comma after a formula');
    assert.deepEqual(runSentences([{ text: '  Hi there. ' }, { text: 'Bye!' }], 'en-US'),
        [{ start: 2, end: 11, text: 'Hi there.' }, { start: 12, end: 16, text: 'Bye!' }], 'where each is in the run');
    assert.deepEqual(said([]), []);
});

test('Listen: a formula is read as written when it is plain, else as "a formula"; code is named, not read', () => {
    const { spokenTex, codeCue } = render;
    assert.equal(spokenTex('x = 5'), 'x = 5');
    assert.equal(spokenTex('n'), 'n');
    assert.equal(spokenTex(' O(n) '), 'O(n)');
    assert.equal(spokenTex('a + b > c'), 'a + b > c');
    assert.equal(spokenTex('\\frac{a}{b}'), 'a formula');
    assert.equal(spokenTex('x^2'), 'a formula');
    assert.equal(spokenTex('E = mc^{2}'), 'a formula');
    assert.equal(spokenTex('  '), '');
    assert.equal(spokenTex(undefined), '');
    assert.equal(codeCue('python', 12), 'Code in Python, 12 lines.');
    assert.equal(codeCue('sql', 1), 'Code in SQL, 1 line.');
    assert.equal(codeCue('', 3), 'Code, 3 lines.', 'no language: no "Text"');
    assert.equal(codeCue('text', 2), 'Code, 2 lines.');
});

test('Listen: only a voice on this PC reads (an online one would send the words away), in the language around', () => {
    const { pickVoice, voiceLabel, localVoices, noVoiceText } = render;
    const v = (name, lang, local = true, isDefault = false) => ({ name, lang, localService: local, default: isDefault,
        voiceURI: name });
    const online = v('Google US English', 'en-US', false, true);
    const david = v('Microsoft David - English (United States)', 'en-US', true, true);
    const zira = v('Microsoft Zira - English (United States)', 'en-US');
    const hazel = v('Microsoft Hazel - English (United Kingdom)', 'en-GB');
    const hedda = v('Microsoft Hedda - German (Germany)', 'de-DE');
    const aria = v('Microsoft Aria Online (Natural) - English (United States)', 'en-US', false);
    assert.deepEqual(localVoices([online, david, aria, hedda]), [david, hedda]);
    assert.equal(pickVoice([online, hazel], '', 'en-US'), hazel, 'never the online voice, default or not');
    assert.equal(pickVoice([online, david, zira], 'Microsoft Zira - English (United States)', 'en-US'), zira,
        'the voice chosen before');
    assert.equal(pickVoice([aria, david], aria.voiceURI, 'en-US'), david, 'an online voice chosen elsewhere: not used');
    assert.equal(pickVoice([david, hedda], '', 'de-DE'), hedda, 'the language of the browser');
    assert.equal(pickVoice([david, hazel], '', 'en-GB'), hazel, 'its region first');
    assert.equal(pickVoice([zira, david], '', 'en-IN'), david, 'same language, no region: the PC\'s own choice');
    assert.equal(pickVoice([hedda, zira], '', 'fr-FR'), hedda, 'no voice in the language: the first one there is');
    assert.equal(pickVoice([v('Samantha', 'en_US')], '', 'en-US').name, 'Samantha', 'en_US is en-US');
    assert.equal(pickVoice([online, aria], '', 'en-US'), null);
    assert.equal(pickVoice([], '', 'en-US'), null);
    assert.equal(voiceLabel(david), 'David (en-US)');
    assert.equal(voiceLabel(v('Samantha', 'en-US')), 'Samantha (en-US)');
    assert.equal(voiceLabel(v('Microsoft Hedda Desktop - German', 'de-DE')), 'Hedda Desktop (de-DE)');
    assert.equal(noVoiceText([]),
        'There is no voice on this PC to read with. On Windows, add one in Settings › Time & language › Speech.');
    assert.equal(noVoiceText([online, aria]), 'This browser has only online voices, and they would send the words away. '
        + 'On Windows, add one in Settings › Time & language › Speech.');
});

test('Listen: how long is left, said plainly, at the speed chosen', () => {
    const { listenLeft } = render;
    assert.equal(listenLeft(850), 'about 5 min left');
    assert.equal(listenLeft(850, 2), 'about 3 min left');
    assert.equal(listenLeft(100), 'less than a minute left');
    assert.equal(listenLeft(170 * 90), 'about 1 h 30 min left');
    assert.equal(listenLeft(170 * 120), 'about 2 h left');
    assert.equal(listenLeft(0), '');
});

test('Listen: the player says where it is and what its button does next', () => {
    const { listenView } = render;
    assert.deepEqual(listenView({ playing: true, at: 11, total: 140, wordsLeft: 850, rate: 1 }),
        { play: 'Pause', status: '12 of 140 · about 5 min left', valuetext: 'Sentence 12 of 140', first: false,
            last: false });
    assert.equal(listenView({ playing: false, at: 11, total: 140, wordsLeft: 850, rate: 1 }).play, 'Resume');
    assert.deepEqual(listenView({ playing: false, done: true, at: 139, total: 140, wordsLeft: 0, rate: 1 }),
        { play: 'Play again', status: 'Finished', valuetext: 'Sentence 140 of 140', first: false, last: true });
    const one = listenView({ playing: true, at: 0, total: 1, wordsLeft: 4, rate: 1.5 });
    assert.equal(one.first && one.last, true);
    assert.equal(one.status, '1 of 1 · less than a minute left');
});

test('Listen: where you stopped is kept per answer, the newest 50, and dropped once heard to the end', () => {
    const { keepSpot, spotAt } = render;
    const spots = keepSpot({}, 7, 12, 140, 1000);
    assert.deepEqual(spots, { 7: { at: 12, total: 140, t: 1000 } });
    assert.deepEqual(keepSpot(spots, 7, 0, 140, 2000), {}, 'back at the start: nothing to carry on from');
    assert.deepEqual(keepSpot(spots, 7, 140, 140, 2000), {}, 'heard to the end');
    assert.deepEqual(spots, { 7: { at: 12, total: 140, t: 1000 } }, 'the spots given are not changed');
    let many = {};
    for (let id = 1; id <= 51; id++) many = keepSpot(many, id, 3, 10, id);
    assert.equal(Object.keys(many).length, 50);
    assert.equal(many[1], undefined, 'the oldest goes');
    assert.equal(spotAt(many, 51, 10), 3);
    assert.equal(spotAt(spots, 7, 140), 12);
    assert.equal(spotAt(spots, 8, 140), 0);
    assert.equal(spotAt(spots, 7, 12), 0, 'the answer is shorter now (edited): from the start');
    assert.equal(spotAt(null, 7, 140), 0);
});

test('Listen: the speed, the voice and the spots are kept in the browser, and bad values are ignored', () => {
    const { storedListen, storeListen, LISTEN_RATES } = render;
    const storage = new Map();
    storage.getItem = key => (Map.prototype.has.call(storage, key) ? Map.prototype.get.call(storage, key) : null);
    storage.setItem = (key, value) => Map.prototype.set.call(storage, key, String(value));
    assert.deepEqual(storedListen(storage), { rate: 1, voice: '', spots: {} });
    storeListen({ rate: 1.5, voice: 'Microsoft Zira - English (United States)', spots: { 7: { at: 2, total: 9, t: 1 } } },
        storage);
    assert.deepEqual(storedListen(storage),
        { rate: 1.5, voice: 'Microsoft Zira - English (United States)', spots: { 7: { at: 2, total: 9, t: 1 } } });
    storage.setItem('pb.listen', '{"rate": 9, "voice": 5, "spots": []}');
    assert.deepEqual(storedListen(storage), { rate: 1, voice: '', spots: {} });
    storage.setItem('pb.listen', 'not json');
    assert.deepEqual(storedListen(storage), { rate: 1, voice: '', spots: {} });
    assert.deepEqual(storedListen(null), { rate: 1, voice: '', spots: {} }, 'no storage (Node, a locked-down browser)');
    assert.deepEqual(LISTEN_RATES, [0.75, 1, 1.25, 1.5, 1.75, 2]);
});

test('Listen: the player: back, play or pause (K), next, where to read from, speed, voice and stop, all named', () => {
    const { listenBarHtml } = render;
    const voices = [{ name: 'Microsoft David - English (United States)', lang: 'en-US', voiceURI: 'david' },
        { name: 'Microsoft Hazel - English (United Kingdom)', lang: 'en-GB', voiceURI: 'hazel <x>' }];
    const html = listenBarHtml({ playing: true, at: 0, total: 140, wordsLeft: 850, rate: 1.25, voices, voice: 'hazel <x>' });
    assert.match(html, /<button type="button" class="icon-btn listen-go" data-listen-go="-1"\s+aria-label="Previous sentence"[^>]*\saria-disabled="true">/,
        'nothing before the first sentence (aria-disabled: a disabled button would drop the keyboard\'s focus)');
    assert.match(html, /<button type="button" class="btn btn-primary btn-sm listen-play" data-listen-play aria-keyshortcuts="K">[\s\S]*?<span class="listen-play-label">Pause<\/span><\/button>/);
    assert.match(html, /<button type="button" class="icon-btn listen-go" data-listen-go="1"\s+aria-label="Next sentence"[^>]*\saria-disabled="false">/);
    assert.match(html, /<input type="range" class="listen-seek" name="listen-seek" min="0" max="139" value="0" step="1"\s+aria-label="Where to read from" aria-valuetext="Sentence 1 of 140">/,
        'named: Chrome flags a form field with no id or name');
    assert.match(html, /<span class="listen-status">1 of 140 · about 4 min left<\/span>/);
    assert.match(html, /<select data-listen-rate name="listen-rate" aria-label="Speed">[\s\S]*<option value="1.25" selected>1.25×<\/option>[\s\S]*<\/select>/);
    assert.match(html, /<select data-listen-voice name="listen-voice" aria-label="Voice" title="[^"]*this PC[^"]*">/);
    assert.match(html, /<option value="david">David \(en-US\)<\/option>/);
    assert.match(html, /<option value="hazel &lt;x&gt;" selected>Hazel \(en-GB\)<\/option>/, 'escaped, and the one chosen');
    assert.match(html, /<button type="button" class="icon-btn listen-stop" data-listen-stop aria-label="Stop listening"/);
    const last = listenBarHtml({ playing: false, at: 139, total: 140, wordsLeft: 9, rate: 1, voices, voice: 'david' });
    assert.match(last, /data-listen-go="1"[^>]*\saria-disabled="true">/, 'nothing after the last sentence');
    assert.match(last, /<span class="listen-play-label">Resume<\/span>/);
});

test('Listen: wired up: the button by the answer, K, Listen from here, the player in the popup, stopped with it', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(html, /<div class="modal-body" id="modal-body"><\/div>\s+<section class="listen-bar" id="listen-bar" aria-label="Reading aloud" hidden><\/section>\s+<footer class="modal-foot"/,
        'the player sits between the chat and its buttons: in view while the chat scrolls');
    // Sections (offered for an answer with headings) comes first: Listen and Copy keep their places at the end
    assert.match(app, /<div class="section-label">Response <span><button class="text-btn" data-sections [^>]*>Sections<\/button>\s+<button class="text-btn" data-listen aria-pressed="false"\s+aria-keyshortcuts="K"[^>]*>Listen<\/button>/);
    assert.match(app, /if \(e\.key\.toLowerCase\(\) === 'k' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey && el\.modal\.open\s+&& hlUi\.chat && !hlUi\.chat\.raw\) \{\s+e\.preventDefault\(\);\s+toggleListening\(hlUi\.chat\);/);
    assert.match(app, /\{ keys: \['K'\],\s+what: 'Read the answer aloud, from the words you selected or where you stopped; again to pause' \},/);
    assert.match(app, /\+ \(found\.field === 'response'\s+\? '<button type="button" class="hl-bar-btn" data-listen-here>Listen from here<\/button>' : ''\)/,
        'Listen from here: over words of the answer');
    assert.match(app, /if \(e\.target\.closest\('\[data-listen-here\]'\)\) \{(?: \/\/[^\n]*)?\s+return startListening\(chat, \{ from: found, focus: e\.detail === 0 \}\);/,
        'by the keyboard (Enter: no clicks counted), the bar it was on goes away: the keyboard goes to Pause');
    assert.match(app, /async function startListening\(chat, \{ from = null, focus = false \} = \{\}\)[\s\S]*?if \(focus\) el\.listenBar\.querySelector\('\[data-listen-play\]'\)\?\.focus\(\);[\s\S]*?speakFrom\(at, true\);\s+\}/);
    assert.match(app, /function openModal\([^)]*\{[^}]*\}\) \{\s+stopListening\(\);/, 'anything else in the popup stops the reading');
    // closing stops the reading (unless the browser closed it with words not saved: it is shown again at once)
    assert.match(app, /el\.modal\.addEventListener\('close', \(\) => \{\s+if \(modal\.keep\) return keepOpen\(\);[^\n]*\s+const after = modal\.after;[^\n]*\s+modal\.after = null;\s+stopListening\(\);/);
    assert.match(app, /listen\.utter = utter; \/\/ held/, 'Chrome forgets an utterance nobody holds, and its end never comes');
    assert.match(app, /if \(field === 'response' && listen\.chat === chat\) relisten\(\);/,
        'the answer drawn again (a highlight added): the reading carries on in the new text');
    assert.match(app, /const render = raw => \{\s+if \(listen\.chat === chat\) stopListening\(\);/, 'Raw: nothing to read along');
    assert.match(css, /::highlight\(listen\) \{[^}]*background-color: var\(--teal-200\)/);
    assert.match(css, /\.listen-bar \{[^}]*border-top/);
    assert.match(css, /\.text-btn\[data-listen\]\[aria-pressed="true"\] \{[^}]*background: var\(--teal-100\)/,
        'Listen looks pressed while the player is out, as it says to a screen reader');
});

test('Listen: only this PC\'s voices are offered; a sentence cut off (Pause, a skip) neither moves on nor errs', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /const voices = localVoices\(all\);\s+if \(!voices\.length\) return toast\(noVoiceText\(all\), 'error'\);/,
        'the Voice list holds this PC\'s voices only: an online one would send the words away');
    assert.match(app, /listen\.voice = listen\.voices\.find\(v => v\.voiceURI === e\.target\.value\) \?\? listen\.voice;/,
        'a voice picked in the list is one of those');
    assert.match(app, /utter\.onend = \(\) => \{\s+if \(listen\.utter !== utter\) return;/,
        'the end of a sentence cut off by Pause or a skip does not read the next one');
    assert.match(app, /utter\.onerror = e => \{\s+if \(listen\.utter !== utter \|\| e\.error === 'interrupted' \|\| e\.error === 'canceled'\) return;/,
        'a sentence cut off on purpose is no error');
    assert.match(app, /const followed = listen\.shown \? inView\(listen\.shown\.range\) : true;[\s\S]{0,200}?if \(\(bring \|\| followed\) && !inView\(sentence\.range\)\)/,
        'the reading scrolls only while it is followed: scrolled away to read something else, it leaves the page be');
});

test('Listen: a sentence brought into view scrolls to an element, also when its range starts in a heading\'s own words', () => {
    const { rangeElement } = render;
    const p = { nodeType: 1 };
    const words = { nodeType: 3, parentElement: p };
    assert.equal(rangeElement({ startContainer: words, startOffset: 4 }), p, 'a sentence in a paragraph: the paragraph');
    const heading = { nodeType: 1, childNodes: [] };
    const own = { nodeType: 3, parentElement: heading };
    heading.childNodes.push(own);
    assert.equal(rangeElement({ startContainer: heading, startOffset: 0 }), heading,
        '"Question 2." said over its heading: the range starts in the heading, before its words (a text is no element)');
    const pre = { nodeType: 1 };
    const box = { nodeType: 1, childNodes: [pre] };
    assert.equal(rangeElement({ startContainer: box, startOffset: 0 }), pre, 'a code block read whole: the block');
    assert.equal(rangeElement({ startContainer: box, startOffset: 1 }), box, 'nothing after the offset: the box itself');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /const target = rangeElement\(sentence\.range\);\s+const still = /, 'markListening scrolls to it');
});

test('Listen to a conversation: the chapter, "Question n.", its words, then "Answer." and the answer, as the page shows them', () => {
    const { readerListenParts } = render;
    assert.deepEqual(readerListenParts({ n: 3 }), [{ cue: 'Question 3.', at: 'number' }, { read: 'question' },
        { cue: 'Answer.', at: 'answer' }, { read: 'answer' }]);
    assert.deepEqual(readerListenParts({ n: 1, chapter: 'Setting up the database' }).slice(0, 2),
        [{ cue: 'Chapter: Setting up the database.', at: 'chapter' }, { cue: 'Question 1.', at: 'number' }],
        'a chapter that starts at the question is named before it');
    assert.equal(readerListenParts({ n: 1, chapter: '  Why not Kafka?  ' })[0].cue, 'Chapter: Why not Kafka?',
        'a name that ends a sentence gets no second stop');
    assert.equal(readerListenParts({ n: 1, chapter: '   ' })[0].cue, 'Question 1.', 'a name of spaces is no chapter');
    assert.deepEqual(readerListenParts({ n: 4, folded: true }), [{ cue: 'Question 4.', at: 'number' }, { read: 'question' }],
        'an answer folded away (Questions only, or by hand) is passed over: Questions only and Listen read the questions');
    assert.deepEqual(readerListenParts({ n: 5, answer: false }), [{ cue: 'Question 5.', at: 'number' }, { read: 'question' }],
        'no answer stored: nothing is said of it');
    assert.deepEqual(readerListenParts({ n: 6, aside: true }), [], 'a question set aside, folded away: a detour, passed over');
    assert.deepEqual(readerListenParts({ n: 6, aside: true, asideOpen: true }), readerListenParts({ n: 6 }),
        'opened by hand to read it: read like any other');
    assert.deepEqual(readerListenParts({ n: 7, cut: true }).at(-1), { read: 'cut' },
        'the answer goes on in its chat: the line saying so is read after it');
    assert.deepEqual(readerListenParts({ n: 7, cut: true, folded: true }).at(-1), { read: 'question' },
        'folded: the line about the rest of the answer is not read either');
    assert.deepEqual(readerListenParts({ n: 8, cut: true, answer: false }).at(-1), { read: 'cut' },
        'a long question without an answer: the line saying it goes on is read');
});

test('Listen to a conversation: the cues are said over the page\'s own headings, and its own boxes are read', () => {
    const { READ_CUES, READ_BOXES, readerTurnHtml, readerChapterHtml } = render;
    const turn = readerTurnHtml({ position: 3, id: 9, createdAt: '2026-12-01T10:00:00Z', prompt: 'Why?', response: 'So.',
        responseCut: 5, model: 'gpt-5.5' }, 'UTC');
    for (const name of ['read-n', 'read-fold-name', 'read-prompt', 'read-answer', 'read-cut']) {
        assert.ok(turn.includes(`class="${name}`), name);
    }
    assert.deepEqual(READ_CUES, { chapter: '.read-chapter-row:not([hidden]) .read-chapter-name', number: '.read-n',
        answer: '.read-fold-name' }, 'a chapter being renamed (its name hidden under the box) is not named');
    assert.deepEqual(READ_BOXES, { question: '.read-prompt', answer: '.read-answer', cut: '.read-cut' });
    const chapter = readerChapterHtml(3, 'Consumers');
    assert.ok(chapter.includes('<div class="read-chapter-row">') && chapter.includes('class="read-chapter-name">Consumers'),
        chapter);
});

test('Listen to a conversation: the player says which question it reads, steps a question back or on, and ends with it', () => {
    const { listenView, listenBarHtml } = render;
    const q = { n: 3, total: 12, what: 'conversation' };
    assert.deepEqual(listenView({ playing: true, at: 4, total: 20, wordsLeft: 300, rate: 1, question: q }),
        { play: 'Pause', status: 'Question 3 of 12 · sentence 5 of 20', valuetext: 'Question 3, sentence 5 of 20',
            first: false, last: false });
    assert.deepEqual(listenView({ playing: false, done: true, at: 19, total: 20, question: { n: 12, total: 12, what: 'session' } }),
        { play: 'Play again', status: 'Finished: the end of the session', valuetext: 'Question 12, sentence 20 of 20',
            first: false, last: true });
    const one = listenView({ playing: true, at: 0, total: 1, question: { n: 1, total: 1, what: 'conversation' } });
    assert.equal(one.first && one.last, true, 'a conversation of one question: nothing before it, nothing after');
    assert.equal(listenView({ at: 8, total: 9, question: { n: 1, total: 4, what: 'conversation' } }).last, false,
        'the last sentence of a question: the next question is still to come');
    assert.equal(listenView({ at: 0, total: 9, question: { n: 2, total: 4, what: 'conversation' } }).first, false,
        'the first sentence of question 2: question 1 is before it');
    const html = listenBarHtml({ playing: true, at: 0, total: 20, rate: 1, voices: [], voice: '', question: q });
    assert.match(html, /data-listen-go="-1"\s+aria-label="Previous question" title="Previous question" aria-disabled="false">/);
    assert.match(html, /data-listen-go="1"\s+aria-label="Next question" title="Next question" aria-disabled="false">/);
    assert.match(html, /<span class="listen-status">Question 3 of 12 · sentence 1 of 20<\/span>/);
    assert.match(html, /aria-label="Where to read from" aria-valuetext="Question 3, sentence 1 of 20">/);
    assert.match(listenBarHtml({ at: 0, total: 20, voices: [], question: { n: 1, total: 12, what: 'conversation' } }),
        /data-listen-go="-1"\s+aria-label="Previous question" title="Previous question" aria-disabled="true">/);
});

test('Listen to a conversation: Listen and K on the page, named in Quick actions and on the keyboard sheet', () => {
    const { readerShellHtml, SHORTCUTS, actionName } = render;
    const part = { kind: 'conversation', questions: 12, source: 'chatgpt-import', startedAt: '2026-12-01T10:00:00Z',
        lastAt: '2026-12-02T09:00:00Z', workspace: 'alpha' };
    const shell = readerShellHtml(part).replace(/\s+/g, ' ');
    assert.ok(shell.includes('<button type="button" class="btn btn-outline btn-sm read-listen" aria-pressed="false" '
        + 'aria-keyshortcuts="K" title="Read this conversation aloud from the question you are at: each question, then '
        + 'its answer. What is folded away is passed over (K)">Listen</button>'), shell);
    assert.ok(shell.indexOf('read-listen') < shell.indexOf('read-fold-all'), 'beside Questions only, before it');
    assert.ok(/<div class="read-top-btns">\s*<button[^>]*read-listen[\s\S]*?read-fold-all[^>]*>Questions only<\/button>\s*<\/div>/
        .test(shell), shell);
    assert.ok(readerShellHtml({ ...part, kind: 'session' }).includes('Read this session aloud'));
    const reading = SHORTCUTS.find(group => group.where === 'Reading a conversation');
    assert.ok(reading.keys.some(k => k.keys.join() === 'K'
        && k.what === 'Read the conversation aloud from the question you are reading, or from the words you selected; again to pause'),
        JSON.stringify(reading));
    assert.equal(actionName({ text: 'Listen', keys: 'K', pressed: true }), 'Stop listening',
        'pressed, Listen puts the player away');
    assert.equal(actionName({ text: 'Listen', keys: 'K', pressed: false }), 'Listen');
});

test('Listen to a conversation: wired up: K on the page, the reading going on from question to question, stopped with it', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(app, /\/\/ K while a conversation is read on one page[^\n]*\n\s+if \(e\.key\.toLowerCase\(\) === 'k' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey\s+&& !document\.querySelector\('dialog\[open\]\[role="alertdialog"\]'\)\) \{\s+const reading = document\.querySelector\('dialog\[open\] \.reader'\);\s+if \(reading\) \{\s+e\.preventDefault\(\);\s+reading\.dispatchEvent\(new CustomEvent\('reader-listen'\)\);/);
    assert.match(app, /hlUi\.chat = null; \/\/ the keys of an open chat \(K, H, A\) have no chat here/,
        'K reads the page, not the chat it was opened from');
    assert.match(app, /listenBtn\.hidden = !globalThis\.speechSynthesis;/);
    assert.match(app, /if \(listen\.at \+ 1 < listen\.plan\.length\) speakFrom\(listen\.at \+ 1\);\s+else if \(listen\.reader\) listen\.reader\.next\(\);[^\n]*\n\s+else finishListening\(\);/,
        'the end of a question: on to the next one the page shows');
    assert.match(app, /if \(listen\.playing\) pauseListening\(\);\s+else if \(listen\.done && listen\.reader\) listen\.reader\.again\(\);/,
        'Play again at the end of a conversation: from its first question');
    assert.match(app, /return listen\.reader \? listen\.reader\.step\(Number\(go\.dataset\.listenGo\)\)\s+: listenGo\(listen\.at \+ Number\(go\.dataset\.listenGo\)\);/,
        'the player\'s ends step a question on the page, a sentence in a chat');
    assert.match(app, /function stopListening\(\) \{\s+if \(!listen\.chat && !listen\.reader\) return;[\s\S]*?listenOpener\(\)\?\.setAttribute\('aria-pressed', 'false'\);[\s\S]*?Object\.assign\(listen, \{ chat: null, reader: null,/);
    assert.match(app, /return \[listen\.chat\?\.boxes\.response \?\? listen\.reader\?\.area, el\.modalBody\]\.every\(/,
        'followed on the page: the sentence in view in the page\'s own scrolling box');
    assert.match(app, /const key = listen\.reader \? listen\.reader\.key : listen\.chat\.entry\.id;/,
        'the place is kept per question of the page, apart from the answer\'s own');
    assert.match(app, /if \(listen\.reader === listening && !turnAt\(listening\.pos\)\) \{ \/\/ [^\n]*\n\s+stopListening\(\);/,
        'a jump far away in the outline takes the question being read off the page: the reading stops, said so');
    assert.match(app, /if \(listen\.reader === listening && Number\(fold\.closest\('\.read-turn'\)\?\.dataset\.pos\) === listening\.pos\) replan\(\);/,
        'an answer folded or shown in the question being read: the reading goes on over what the page shows');
    assert.match(app, /if \(wasCurrent\) show\(pos, false\);[^\n]*\n\s+if \(listen\.reader === listening && pos === listening\.pos\) replan\(\);/,
        'the question being read set aside: on to the next one');
    assert.match(css, /\.read-listen\[aria-pressed="true"\], \.read-fold-all\[aria-pressed="true"\], \.read-chapters-only\[aria-pressed="true"\] \{ border-color: var\(--fill\); background: var\(--fill\); color: var\(--on-fill\); \}/,
        'Listen looks pressed while the player is out, as Questions only does');
    assert.match(css, /\.read-top-btns \{[^}]*display: flex;/);
});

test('Listen to a conversation: the outline and the address follow the question read aloud while it shows', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /const heard = listen\.reader === listening && !listen\.done \? turnAt\(listening\.pos\) : null;\s+setCurrent\(heard && shows\(heard\) \? listening\.pos : Number\(turns\[at\]\.dataset\.pos\)\);/,
        'scrolled along with the reading, the page marks the question being heard, not the one above it: Back, a reload '
        + 'and K again carry on there');
    assert.match(app, /if \(found\) \{\s+listenToQuestion\(found, \{ speak: playing \}\);\s+followHeard\(\);/,
        'on to the next question already in view (no scroll): marked at once');
    assert.match(app, /listenToQuestion\(found, \{ bring: true, speak: listen\.playing \}\);\s+followHeard\(\);/);
    assert.match(app, /return startReaderListening\(listening, [^;]*\{ point \}\)\.then\(followHeard\);/);
});

test('Code bar: a code block\'s language is named as the code library names it (the server\'s own aliases)', () => {
    const { codeLanguage, CODE_ALIASES } = render;
    const java = readFileSync(resolve(here, '../src/main/java/com/kvn/promptstore/code/CodeBlocks.java'), 'utf8');
    const from = java.indexOf('ALIASES = Map.ofEntries(');
    const server = Object.fromEntries([...java.slice(from, java.indexOf(');', from))
        .matchAll(/entry\("([^"]+)", (?:"([^"]+)"|PLAIN)\)/g)].map(m => [m[1], m[2] ?? 'text']));
    assert.ok(Object.keys(server).length > 60, 'the server\'s aliases were read');
    assert.deepEqual({ ...CODE_ALIASES }, server, 'app.js and CodeBlocks.java merge the same labels');
    assert.equal(codeLanguage('py'), 'python');
    assert.equal(codeLanguage('Python'), 'python');
    assert.equal(codeLanguage('bash'), 'shell');
    assert.equal(codeLanguage('c++'), 'cpp');
    assert.equal(codeLanguage('C#'), 'csharp');
    assert.equal(codeLanguage('.python'), 'python', '{.python} labels');
    assert.equal(codeLanguage('python title="app.py"'), 'python', 'the first word');
    assert.equal(codeLanguage('output'), 'text');
    assert.equal(codeLanguage(''), 'text');
    assert.equal(codeLanguage(undefined), 'text');
    assert.equal(codeLanguage('lua'), 'lua', 'a language the list does not merge keeps its name');
    assert.equal(codeLanguage('x'.repeat(50)), 'x'.repeat(40), 'as long as the server keeps it');
    assert.equal(codeLanguage('constructor'), 'constructor', 'a label that is also a name of every object');
    assert.equal(render.languageName('constructor'), 'Constructor');
    assert.equal(render.languageName('toString'), 'ToString');
});

test('Code bar: Save names the file as the answer does, else code and the extension of its language', () => {
    const { codeFileName } = render;
    // the name the answer gives it, in `code` or in bold just above the block
    assert.equal(codeFileName({ label: 'yaml', code: 'services:\n', named: ['docker-compose.yml'] }), 'docker-compose.yml');
    assert.equal(codeFileName({ label: 'python', named: ['src/app/main.py'] }), 'main.py', 'the name, not the folders');
    assert.equal(codeFileName({ label: 'python', named: ['src\\app\\main.py'] }), 'main.py');
    assert.equal(codeFileName({ label: 'html', named: ['style.css', 'index.html'] }), 'index.html', 'one of its language');
    assert.equal(codeFileName({ label: 'python', named: ['requirements.txt'] }), 'code.py',
        'a name of another language is passed over');
    assert.equal(codeFileName({ label: 'python', named: ['Main.PY'] }), 'Main.PY');
    assert.equal(codeFileName({ label: 'python', named: ['main.py', 'utils.py'] }), 'main.py', 'the first one named');
    // a line above that is the name alone
    assert.equal(codeFileName({ label: 'python', before: 'main.py:' }), 'main.py');
    assert.equal(codeFileName({ label: 'python', before: ' src/main.py \n' }), 'main.py');
    assert.equal(codeFileName({ label: 'python', before: 'Save it as main.py and run it' }), 'code.py',
        'a name among other words is no sure sign');
    // the code's own first line
    assert.equal(codeFileName({ label: 'js', code: '// src/utils/format.js\nexport const x = 1;\n' }), 'format.js');
    assert.equal(codeFileName({ label: 'sh', code: '# file: scripts/deploy.sh\nset -e\n' }), 'deploy.sh');
    assert.equal(codeFileName({ label: 'html', code: '<!-- index.html -->\n<p>hi</p>\n' }), 'index.html');
    assert.equal(codeFileName({ label: 'sql', code: '-- schema.sql\ncreate table t (id int);\n' }), 'schema.sql');
    assert.equal(codeFileName({ label: 'css', code: '/* styles.css */\nbody {}\n' }), 'styles.css');
    assert.equal(codeFileName({ label: 'python', code: '# app.py\nprint(1)\n', named: ['other.py'] }), 'app.py',
        'the code\'s own line first');
    assert.equal(codeFileName({ label: 'sh', code: '#!/usr/bin/env bash\necho hi\n' }), 'code.sh', 'a shebang is no name');
    assert.equal(codeFileName({ label: 'python', code: '# Install the packages first\n' }), 'code.py');
    // a block without a language takes the name it is given
    assert.equal(codeFileName({ label: '', named: ['.env'] }), '.env');
    assert.equal(codeFileName({ label: '', named: ['nginx.conf'] }), 'nginx.conf');
    assert.equal(codeFileName({ label: 'dockerfile', named: ['Dockerfile.dev'] }), 'Dockerfile.dev');
    assert.equal(codeFileName({ label: 'docker', named: ['docker-compose.yml', 'Containerfile'] }), 'Containerfile',
        'a Dockerfile is not named after the compose file');
    assert.equal(codeFileName({ label: 'dockerfile' }), 'Dockerfile');
    assert.equal(codeFileName({ label: 'makefile' }), 'Makefile');
    // what is no file name
    assert.equal(codeFileName({ label: 'python', named: ['https://example.com/app.py'] }), 'code.py', 'a web address');
    assert.equal(codeFileName({ label: '', named: ['v1.2.3', 'me@example.com', 'npm install'] }), 'code.txt');
    assert.equal(codeFileName({ label: '', named: ['README'], before: 'Output:' }), 'code.txt',
        'a word alone is no file name, unless it is one like Dockerfile');
    assert.equal(codeFileName({ label: 'python', named: [`${'a'.repeat(130)}.py`] }), 'code.py', 'too long to be one');
    // no name given: code and the extension
    assert.equal(codeFileName({ label: 'python' }), 'code.py');
    assert.equal(codeFileName({ label: 'bash' }), 'code.sh');
    assert.equal(codeFileName({ label: 'ps1' }), 'code.ps1');
    assert.equal(codeFileName({ label: 'tsx' }), 'code.tsx', 'a label that is an extension stays one');
    assert.equal(codeFileName({ label: 'yml' }), 'code.yml');
    assert.equal(codeFileName({ label: 'yaml' }), 'code.yaml');
    assert.equal(codeFileName({ label: '' }), 'code.txt');
    assert.equal(codeFileName({ label: 'cobol' }), 'code.txt', 'a language without a known extension');
});

test('Code bar: the file saved holds the code, ends with a line break, and a batch file has Windows line breaks', () => {
    const { codeFileText } = render;
    assert.equal(codeFileText('a\nb', 'python'), 'a\nb\n');
    assert.equal(codeFileText('a\nb\n', 'python'), 'a\nb\n');
    assert.equal(codeFileText('@echo off\necho hi\n', 'batch'), '@echo off\r\necho hi\r\n');
    assert.equal(codeFileText('', 'python'), '');
});

test('Code bar: the language, then Copy and Save, named for a screen reader with the lines and the file name', () => {
    const { codeBarHtml, copiedCode } = render;
    const bar = codeBarHtml({ language: 'python', lines: 42, file: 'main.py' });
    assert.match(bar, /^<div class="code-bar">/);
    assert.match(bar, /<span class="code-lang" aria-hidden="true">Python<\/span>/);
    assert.match(bar, /<button type="button" class="code-btn" data-code-copy aria-label="Copy the Python code, 42 lines">Copy<\/button>/);
    assert.match(bar, /<button type="button" class="code-btn" data-code-save aria-label="Save the Python code as main\.py" title="Save as main\.py">Save<\/button>/);
    const plain = codeBarHtml({ language: 'text', lines: 1, file: 'code.txt' });
    assert.match(plain, />Code<\/span>/, 'a block without a language is code');
    assert.match(plain, /aria-label="Copy the code, 1 line"/);
    assert.match(plain, /aria-label="Save the code as code\.txt"/);
    const tex = codeBarHtml({ language: 'text', lines: 3, tex: true });
    assert.match(tex, />TeX<\/span>/);
    assert.match(tex, /aria-label="Copy the formula as TeX"/);
    assert.doesNotMatch(tex, /data-code-save/, 'a formula is copied, not saved');
    assert.doesNotMatch(codeBarHtml({ language: '"><img src=x>', lines: 2, file: 'a"b.txt' }), /<img|"b\.txt/, 'escaped');
    assert.equal(copiedCode('python', 42), 'Copied 42 lines of Python');
    assert.equal(copiedCode('shell', 1), 'Copied 1 line of Shell');
    assert.equal(copiedCode('text', 3), 'Copied 3 lines of code');
});

test('Code bar: on every code block (answers, questions, notes, Compare, Read on one page), out of highlights and search marks', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.doesNotMatch(app, /addCopyButtons/, 'the Copy shown only on hover is gone');
    assert.equal((app.match(/addCodeBars\(/g) ?? []).length, 6,
        'drawn where Copy was: four places, the panel beside you, and the function');
    assert.match(app, /pre\.prepend\(fragment\(codeBarHtml\(\{[^)]*\}\)\)\.firstElementChild\);/,
        'the bar heads the block, inside it (fragment() hands back a wrapper)');
    assert.match(app, /node\.parentElement\?\.closest\('button, \.math, \.code-bar'\)/,
        'highlights count the words of the answer, never the bar\'s');
    assert.match(app, /node\.parentElement\.closest\('mark:not\(\.hl\), \.math, \.code-bar'\)/,
        'a search word is not marked on the bar');
    assert.match(app, /codeCue\(codeLanguage\(code\.className\.match\(\/language-\(\\S\+\)\/\)\?\.\[1\]\)/,
        'Listen names the language as the bar does: "Code in Python", not "Code in Py"');
    assert.match(app, /toast\(copiedCode\(item\.language, item\.lines\)\)/, 'the code library says it the same way');
    assert.match(app, /navigator\.clipboard\.writeText\(code\.textContent\.replace\(\/\\n\$\/, ''\)\)/,
        'copied without its last line break: pasted into a terminal, a command would run at once');
    assert.match(app, /downloadFile\(file, codeFileText\(code\.textContent, language\), 'text\/plain;charset=utf-8'\);/,
        'Save hands the browser the code as a text file, made here: nothing is sent anywhere');
    assert.match(app, /holder\.querySelectorAll\('code, strong, b'\)/, 'file names are read from `code` and bold');
    assert.match(css, /\.md pre > \.code-bar \{[^}]*position: sticky;[^}]*top: var\(--code-bar-top, 0px\)/,
        'the bar stays in view while its block scrolls by');
    assert.match(css, /\.md pre > code \{[^}]*overflow-x: auto/, 'long lines scroll inside the code, under the bar');
    assert.doesNotMatch(css, /\.md pre \{[^}]*overflow-x/, 'the block itself does not scroll, or its bar could not stay');
    assert.match(css, /\.compare \.md pre > \.code-bar \{ position: static; \}/, 'side by side, the bar of Compare stays on top');
    assert.match(app, /const bars = fragment\.querySelectorAll\('\.code-bar'\);\s+if \(!formulas\.length && !bars\.length\) return;/,
        'words selected across a code block are copied without its bar');
    assert.match(app, /for \(const bar of \[\.\.\.bars, \.\.\.html\.querySelectorAll\('\.code-bar'\)\]\) bar\.remove\(\);/);
    assert.doesNotMatch(css, /copy-code/);
    assert.match(css, /\.code-btn:focus-visible \{[^}]*box-shadow: none;[^}]*outline: 2px solid var\(--teal-700\)/,
        'a ring the keyboard can see: the page-wide one is the colour of the bar');
    assert.match(css, /\.code-btn\.copied \{[^}]*border-color: var\(--teal-600\);[^}]*font-weight: 600/);
    assert.doesNotMatch(css, /\.code-btn\.copied \{[^}]*on-fill/,
        '"Copied" keeps the button\'s own words colour: white on teal is 4.3:1 in the light theme, 2.2:1 in the dark');
});

test('Archive: the sidebar lists the workspaces in use; the archived ones fold away under Archived', () => {
    const { workspaceGroups } = render;
    const ws = [{ id: 1, name: 'alpha', archivedAt: null }, { id: 2, name: 'beta', archivedAt: '2026-12-08T05:00:00Z' },
        { id: 3, name: 'gamma' }];
    const { listed, archived } = workspaceGroups(ws);
    assert.deepEqual(listed.map(w => w.name), ['alpha', 'gamma'], 'in their order; one without the field is in use');
    assert.deepEqual(archived.map(w => w.name), ['beta']);
    assert.deepEqual(workspaceGroups([]), { listed: [], archived: [] });
});

test('Archive: the note over an archived workspace and the messages, in plain words, escaped', () => {
    const { archivedNoteHtml, archiveToastText, restoreToastText } = render;
    const note = archivedNoteHtml({ id: 4, name: 'semester <1>' });
    assert.match(note, /<b>semester &lt;1&gt;<\/b> is archived: it's out of the sidebar's list, and nothing in it has changed\./);
    assert.match(note, /Its chats still turn up in searches, and a new chat or note saved to it brings it back\./);
    assert.match(note, /<button type="button" class="btn btn-outline btn-sm" data-restore-workspace="4">Restore<\/button>/);
    assert.doesNotMatch(note, /<1>/);
    assert.equal(archiveToastText('old'), 'Archived "old": it\'s under Archived at the end of the list');
    assert.equal(restoreToastText('old'), '"old" is back in the list');
});

test('Archive: Quick actions find an archived workspace too, and archive or restore the one on screen', () => {
    const { finderEntries } = render;
    const screen = { view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-08', chats: 3,
        secrets: 0, trash: 0, remindersDue: 0, savedSearches: [], templates: [], sources: [], models: [], tags: [],
        windowTitle: '', windowActions: [], workspaceId: 2,
        workspaces: [{ id: 1, name: 'alpha', promptCount: 2, noteCount: 0, archivedAt: null },
            { id: 2, name: 'old', promptCount: 1, noteCount: 0, archivedAt: '2026-12-08T05:00:00Z' }] };
    const all = finderEntries(screen);
    const old = all.find(e => e.group === 'Workspaces' && e.label === 'old');
    assert.equal(old.hint, 'archived · 1 chat');
    assert.match(old.words, /\barchived\b/);
    assert.equal(all.find(e => e.group === 'Workspaces' && e.label === 'alpha').hint, '2 chats');
    assert.deepEqual(all.find(e => e.label === 'Restore "old" to the list').action, { archive: 2, on: false });
    const inUse = finderEntries({ ...screen, workspaceId: 1 });
    const archive = inUse.find(e => e.label === 'Archive "alpha"');
    assert.deepEqual(archive.action, { archive: 1, on: true });
    assert.match(archive.words, /\bhide\b/);
    assert.equal(finderEntries({ ...screen, workspaceId: null }).filter(e => e.action.archive !== undefined).length, 0,
        'every workspace on screen: none to archive');
    assert.equal(finderEntries({ ...screen, view: 'trash' }).filter(e => e.action.archive !== undefined).length, 0,
        'only where a workspace is on screen');
});

test('Archive: wired up: the sidebar\'s actions and its Archived fold, the note, the notes list, Quick actions', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(app, /archiveWorkspace: id => request\('PUT', `\/api\/workspaces\/\$\{id\}\/archive`\)/);
    assert.match(app, /restoreWorkspace: id => request\('DELETE', `\/api\/workspaces\/\$\{id\}\/archive`\)/);
    assert.match(app, /data-action="archive" title="[^"]+" aria-label="Archive \$\{escapeHtml\(name\)\}"/,
        'Archive beside Rename and Delete, named for a screen reader');
    assert.match(app, /data-action="restore" title="[^"]+" aria-label="Restore \$\{escapeHtml\(name\)\} to the list"/);
    assert.match(app, /const \{ listed, archived \} = workspaceGroups\(state\.workspaces\);/);
    assert.match(app, /class="archived-btn" aria-expanded="\$\{open\}"/, 'the fold says whether it is open');
    assert.match(app, /if \(item\.dataset\.archivedToggle\) return toggleArchived\(\);/);
    assert.match(app, /if \(action === 'archive' \|\| action === 'restore'\) return setArchived\(/);
    assert.match(app, /state\.workspaces\.filter\(w => !w\.archivedAt \|\| w\.id === state\.workspaceId\)\.flatMap\(/,
        'My notes leaves out archived workspaces too, unless one is on screen');
    assert.match(app, /if \(a\.archive !== undefined\) return setArchived\(/, 'Quick actions archive and restore');
    assert.match(app, /aiReads: state\.aiReads\?\.count \?\? 0, workspaceId: state\.workspaceId,/,
        'Quick actions know the workspace on screen');
    assert.match(html, /<div class="archived-note" id="archived-note" role="status" hidden><\/div>/);
    assert.match(app, /renderArchivedNote\(\);/);
    assert.match(app, /archivedNote: \$\('#archived-note'\)/, 'the page knows the note');
    assert.match(app, /el\.archivedNote\.addEventListener\('click', e => \{\s+const id = Number\(e\.target\.closest\('\[data-restore-workspace\]'\)\?\.dataset\.restoreWorkspace\);\s+if \(id\) setArchived\(state\.workspaces\.find\(w => w\.id === id\), false\);/,
        'its Restore puts the workspace back');
    assert.match(css, /\.side-item\.archived:not\(\.active\) \{[^}]*color: var\(--muted\)/,
        'muted, except when it is the one on screen: then the words on the teal fill');
    assert.match(css, /\.archived-btn \{[^}]*width: 100%/);
    assert.match(css, /\.archived-note\[hidden\] \{ display: none; \}/, 'an empty note takes no room');
    assert.match(app, /archiveUi\.open = el\.workspaceList\.querySelector\('\.archived-btn'\)\?\.getAttribute\('aria-expanded'\) !== 'true';/,
        'the fold opens and closes');
    assert.match(app, /const archivedOpen = archiveUi\.open \?\? archived\.some\(w => w\.id === state\.workspaceId\);/,
        'open by itself while an archived workspace is on screen, so it is marked in the list');
    assert.match(app, /undoToast\(archiveToastText\(ws\.name\), \(\) => setArchived\(ws, false\)\);/, 'Undo puts it back');
    assert.match(app, /const shown = Boolean\(ws\) && WORKSPACE_VIEWS\.includes\(state\.view\);/,
        'the note only over that workspace\'s own lists');
    assert.match(css, /\.archived-note \{[^}]*border: 1px solid var\(--teal-200\)/);
});

test('Tag selected: the tags the selected chats have, the most used first, then A to Z', () => {
    const { selectionTags } = render;
    assert.deepEqual(selectionTags([{ tags: ['kafka', 'draft'] }, { tags: ['kafka'] }, { tags: [] }, {}, { tags: ['beta'] }]),
        [{ tag: 'kafka', count: 2 }, { tag: 'beta', count: 1 }, { tag: 'draft', count: 1 }]);
    assert.deepEqual(selectionTags([]), []);
});

test('Tag selected: a tag to take off is a button that says what it does, escaped', () => {
    const { tagOffChipHtml } = render;
    const chip = tagOffChipHtml({ tag: 'kafka', count: 7 }, 12);
    assert.match(chip, /^<button type="button" class="chip tag-off" aria-pressed="false" data-tag="kafka"/);
    assert.match(chip, /aria-label="Take off kafka \(on 7 of 12\)"/);
    assert.match(chip, />kafka <span class="tag-off-n">7<\/span><\/button>$/);
    assert.match(tagOffChipHtml({ tag: 'x', count: 1 }, 1), /aria-label="Take off x \(on 1 of 1\)"/);
    const uncounted = tagOffChipHtml({ tag: 'x', count: null }, 5);
    assert.match(uncounted, /aria-label="Take off x">x<\/button>$/, 'no count known: none shown');
    const odd = tagOffChipHtml({ tag: '"><img src=x>', count: 2 }, 3);
    assert.doesNotMatch(odd, /<img/);
    assert.match(odd, /data-tag="&quot;&gt;&lt;img src=x&gt;"/);
});

test('Tag selected: what changed, in a sentence, and the calls that undo it, in rounds', () => {
    const { tagChangeText, tagUndoRequests, mergeTagResults } = render;
    assert.equal(tagChangeText({ changed: 12, added: { sherlock: [1, 2], 'case-12': [] }, removed: { draft: [3] } }),
        'Changed the tags of 12 chats: added sherlock; took off draft');
    assert.equal(tagChangeText({ changed: 1, added: { sherlock: [5] }, removed: {} }),
        'Changed the tags of 1 chat: added sherlock');
    assert.equal(tagChangeText({ changed: 2, added: { a: [1], b: [2] }, removed: { c: [1], d: [2] } }),
        'Changed the tags of 2 chats: added a, b; took off c, d');
    assert.equal(tagChangeText({ changed: 0, added: { sherlock: [] }, removed: {} }),
        'Nothing changed: the chats were already tagged that way');
    assert.deepEqual(tagUndoRequests({ changed: 3, added: { sherlock: [1, 2] }, removed: { draft: [3], old: [] } }),
        [{ ids: [1, 2], add: [], remove: ['sherlock'] }, { ids: [3], add: ['draft'], remove: [] }]);
    const big = tagUndoRequests({ changed: 2500, added: { x: Array.from({ length: 2500 }, (_, i) => i + 1) }, removed: {} });
    assert.deepEqual(big.map(r => r.ids.length), [1000, 1000, 500], 'in rounds the server takes');
    assert.deepEqual(mergeTagResults([{ changed: 2, added: { x: [1, 2] }, removed: { y: [] } },
        { changed: 1, added: { x: [7] }, removed: { y: [7] } }]),
    { changed: 3, added: { x: [1, 2, 7] }, removed: { y: [7] } });
});

test('Tag selected: wired up: the button by Move (chats only), the dialog, rounds and Undo', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(html, /<button type="button" class="btn btn-outline btn-sm" id="tag-selected" disabled\s+title="[^"]+"><span class="label">Tag selected<\/span><\/button>/);
    assert.ok(html.indexOf('id="tag-selected"') > html.indexOf('id="move-selected"'), 'next to Move');
    assert.match(app, /tagChats: body => request\('POST', '\/api\/prompts\/tags', body\)/);
    assert.match(app, /el\.tagSelected\.hidden = notes;/, 'chats only, like Move');
    assert.match(app, /el\.tagSelected\.querySelector\('\.label'\)\.textContent = count \? `Tag selected \(\$\{n\}\)` : 'Tag selected';/);
    assert.match(app, /el\.tagSelected\.addEventListener\('click', tagSelected\);/);
    assert.match(app, /undoToast\(tagChangeText\(result\), \(\) => undoTags\(result, refocus\)\);/, 'Undo, or Ctrl+Z');
    assert.match(app, /inChunks\(ids, TAG_ROUND,/, 'a whole search goes in rounds of what the server takes');
    assert.match(app, /const TAG_ROUND = 1000;/);
    assert.match(app, /if \(chip\) chip\.setAttribute\('aria-pressed', String\(chip\.getAttribute\('aria-pressed'\) !== 'true'\)\);/,
        'a tag to take off is pressed and unpressed by a click (or Enter, Space)');
    assert.match(app, /present = many \? await api\.tagSummary\(ids\) : selectionTags\(picked\);/,
        'after Select all, the tags of exactly those chats: the filters\' counts leave the search words out');
    assert.match(app, /async function afterTags\(result, focusAt = null, refocus = null\) \{[\s\S]{0,360}?else if \(focusAt !== null && !el\.modal\.open\) focusCard\(focusAt, 'button\[data-act="open"\]'\);/,
        'after Apply the keys go to the first chat tagged, as after a move');
    assert.match(app, /async function undoTags\(result, refocus = null\) \{[\s\S]{0,900}?el\.results\.querySelector\('\.card button\[data-act="open"\]'\)\?\.focus\(\);/,
        'after Undo too, when nothing else has them');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(css, /\.tag-off-n \{[^}]*margin-left: 6px/, 'a chip lays out its words as boxes: the space before the count is dropped');
    assert.match(css, /button\.chip\.tag-off\[aria-pressed="true"\] \{[^}]*text-decoration: line-through/,
        'a tag marked to come off is struck through');
});

test('Manage tags: how many chats and notes have a tag, in the list and in a sentence', () => {
    const { tagUseText, tagUseWords } = render;
    assert.equal(tagUseText({ chats: 12, notes: 2 }), '12 chats · 2 notes');
    assert.equal(tagUseText({ chats: 1, notes: 0 }), '1 chat');
    assert.equal(tagUseText({ chats: 0, notes: 3 }), '3 notes');
    assert.equal(tagUseText({ chats: 1200, notes: 0 }), '1,200 chats');
    assert.equal(tagUseWords({ chats: 4, notes: 1 }), '4 chats and 1 note');
    assert.equal(tagUseWords({ chats: 0, notes: 2 }), '2 notes');
    assert.equal(tagUseWords({ chats: 1, notes: 0 }), '1 chat');
});

test('Manage tags: a row (the tag, how many, Rename and Delete named for a screen reader); found by its letters', () => {
    const { tagRowHtml, filterTagUses } = render;
    const row = tagRowHtml({ tag: 'kafka', chats: 12, notes: 2 });
    assert.match(row, /^<li class="tag-row" data-tag="kafka">/);
    assert.match(row, /<span class="tag-name">kafka<\/span><span class="tag-use">12 chats · 2 notes<\/span>/);
    assert.match(row, /<button type="button" class="text-btn" data-tag-rename aria-label="Rename kafka">Rename<\/button>/);
    assert.match(row, /<button type="button" class="text-btn tag-delete" data-tag-delete aria-label="Delete kafka">Delete<\/button>/);
    const odd = tagRowHtml({ tag: '<b>x"', chats: 1, notes: 0 });
    assert.doesNotMatch(odd, /<b>x/);
    assert.match(odd, /data-tag="&lt;b&gt;x&quot;"/);
    const uses = [{ tag: 'kafka' }, { tag: 'kubernetes' }, { tag: 'café' }];
    assert.deepEqual(filterTagUses(uses, 'k').map(u => u.tag), ['kafka', 'kubernetes']);
    assert.deepEqual(filterTagUses(uses, 'CAFE').map(u => u.tag), ['café'], 'any case, accents not needed');
    assert.equal(filterTagUses(uses, '  ').length, 3);
});

test('Manage tags: the questions before a merge or a delete, and the messages after, in plain words', () => {
    const { mergeConfirmText, deleteTagConfirmText, tagRenamedText, tagDeletedText } = render;
    assert.equal(mergeConfirmText({ tag: 'k8s', chats: 4, notes: 0 }, { tag: 'kubernetes', chats: 9, notes: 1 }),
        'Merge "k8s" into "kubernetes"? Everything tagged "k8s" (4 chats) gets "kubernetes" instead, which is on 9 '
        + 'chats and 1 note already.');
    assert.equal(deleteTagConfirmText({ tag: 'draft', chats: 12, notes: 2 }),
        'Take "draft" off 12 chats and 2 notes? They stay as they are: only the tag goes.');
    assert.equal(tagRenamedText({ chats: 4, notes: 1, merged: false }, 'k8s', 'kubernetes'),
        'Renamed "k8s" to "kubernetes" on 4 chats and 1 note');
    assert.equal(tagRenamedText({ chats: 4, notes: 0, merged: true }, 'k8s', 'kubernetes'),
        'Merged "k8s" into "kubernetes" on 4 chats');
    assert.equal(tagDeletedText({ chats: 12, notes: 2 }, 'draft'), 'Took "draft" off 12 chats and 2 notes');
});

test('Manage tags: wired up: by the tag filter and in Quick actions; rename, merge (asked first) and delete', () => {
    const { finderEntries } = render;
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(html, /<button type="button" class="link-btn" id="manage-tags">Manage tags<\/button>/);
    assert.ok(html.indexOf('id="manage-tags"') > html.indexOf('id="tag-filter"'), 'under the tags it manages');
    assert.match(app, /tagList: \(\) => request\('GET', '\/api\/tags'\)/);
    assert.match(app, /renameTag: \(from, to\) => request\('POST', '\/api\/tags\/rename', \{ from, to \}\)/);
    assert.match(app, /deleteTag: tag => request\('POST', '\/api\/tags\/delete', \{ tag \}\)/);
    assert.match(app, /el\.manageTags\.addEventListener\('click', \(\) => openTags\(\)\);/);
    assert.match(app, /tags: \(\) => openTags\(\)/, 'Quick actions opens it');
    const screen = { view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-08', chats: 1,
        secrets: 0, trash: 0, remindersDue: 0, savedSearches: [], templates: [], sources: [], models: [], tags: [],
        windowTitle: '', windowActions: [], workspaces: [] };
    const entry = finderEntries(screen).find(e => e.label === 'Manage tags');
    assert.deepEqual(entry.action, { open: 'tags' });
    assert.match(entry.words, /\brename\b/);
    assert.match(app, /if \(target && !await confirmDialog\(mergeConfirmText\(use, target\), 'Merge', 'btn btn-primary'\)\) return;/,
        'a merge is asked first');
    assert.match(app, /if \(!await confirmDialog\(deleteTagConfirmText\(use\), 'Delete tag'\)\) return;/);
    assert.match(app, /state\.tags = \[\.\.\.new Set\(state\.tags\.map\(t => \(t === use\.tag \? name : t\)\)\)\];/,
        'a tag filter on screen follows the rename');
    assert.match(app, /state\.tags = state\.tags\.filter\(t => t !== use\.tag\);/, 'and drops a deleted tag');
    assert.match(app, /\} else if \(e\.key === 'Escape'\) \{ \/\/ the box, not the dialog\s+e\.preventDefault\(\);\s+e\.stopPropagation\(\);\s+cancel\(\);/,
        'Escape leaves the name as it was and keeps the list open');
    assert.match(app, /await refreshAll\(\);\s+await openTags\(name\);/, 'after a rename the keys go to its row');
    assert.match(app, /await refreshAll\(\);\s+await openTags\(after\?\.tag \?\? null\);/, 'after a delete, to the next row');
    assert.match(app, /el\.tagFilter\.hidden = el\.tagsLabel\.hidden = el\.manageTags\.hidden = code;/,
        'shown with the tag filter, not over the code library');
});

test('Tags on conversations: a conversation card shows its tags and offers Tag for the whole conversation', () => {
    const { conversationCardHtml } = render;
    const c = { kind: 'conversation', workspace: 'shop', title: 'Kafka <retry>', question: 'How do I retry?',
        firstId: 12, lastId: 14, questions: 3, starred: 0, source: 'claude-code-mcp',
        startedAt: '2026-12-01T10:00:00Z', lastAt: '2026-12-01T10:09:00Z', tags: ['kafka', 're<try>'] };
    const html = conversationCardHtml(c, 'UTC').replace(/\s+/g, ' ');
    assert.ok(html.includes('<span class="card-tags"><span class="chip">kafka</span><span class="chip">re&lt;try&gt;</span></span>'),
        html);
    assert.ok(html.includes('data-act="tag-conv" aria-describedby="conv-12">Tag</button>'), html);
    const bare = conversationCardHtml({ ...c, tags: [] }, 'UTC');
    assert.ok(!bare.includes('card-tags'), 'no empty row of tags');
    assert.ok(conversationCardHtml({ ...c, tags: undefined }, 'UTC').includes('data-act="tag-conv"'),
        'a list from an older server has no tags: still Tag');
});

test('Tags on conversations: the dialog names what it tags: a whole conversation, or the chats selected', () => {
    const { tagDialogTitle, tagDialogCount } = render;
    assert.equal(tagDialogTitle(12, true), 'Tag this conversation');
    assert.equal(tagDialogTitle(5, false), 'Tag 5 chats');
    assert.equal(tagDialogTitle(1, false), 'Tag 1 chat');
    assert.equal(tagDialogCount(12, true), '12 questions in this conversation');
    assert.equal(tagDialogCount(1, true), '1 question in this conversation');
    assert.equal(tagDialogCount(5, false), '5 selected chats');
});

test('Tags on conversations: wired up: Tag on the card, the whole conversation counted and tagged in one call', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /if \(act === 'tag-conv'\) return tagConversation\(card\);/);
    assert.match(app, /tagSummary: \(ids, wholeThread = false\) => request\('POST', '\/api\/prompts\/tags\/summary', \{ ids, wholeThread \}\)/);
    assert.match(app, /present = await api\.tagSummary\(\[first\], true\);/, 'the tags of every chat of the conversation');
    assert.match(app, /if \(wholeThread\) return api\.tagChats\(\{ ids, add, remove, wholeThread: true \}\);/,
        'the server takes the whole conversation in one call, however long');
    assert.match(app, /el\.results\.querySelector\(`\.conv-card\[data-first="\$\{first\}"\] \[data-act="tag-conv"\]`\)\?\.focus\(\)/,
        'after Apply the keys go back to its Tag button');
    assert.match(app, /undoToast\(tagChangeText\(result\), \(\) => undoTags\(result, refocus\)\);/);
    assert.match(app, /async function undoTags\(result, refocus = null\) \{[\s\S]{0,500}?if \(refocus\) refocus\(\);/,
        'and after Undo too (a conversation card has no Open of a chat)');
});

test('Save as note from a conversation: the questions kept, in order, each with its answer and a link to its chat', () => {
    const { conversationNoteText } = render;
    const chat = (id, position, prompt, response, extra) => ({ id, position, prompt, response,
        createdAt: '2026-12-08T04:00:00Z', source: 'claude-code-mcp', ...extra });
    const items = [chat(12, 2, 'How do I retry a failed refund?', 'Use the **retry** endpoint.'),
        chat(15, 5, 'Why does the webhook\nfire twice?\n\n```\nlog line\n```', 'At least once.\n\n```js\nconst x = 1;'),
        chat(17, 7, '  And the *tests*?  ', null, { source: null })];
    assert.equal(conversationNoteText(items, { title: 'Refund bug hunt', kind: 'conversation', total: 12,
        on: new Date('2026-12-08T06:00:00Z'), timeZone: 'UTC' }),
        '3 of 12 questions of the conversation “Refund bug hunt”, kept on Tue, Dec 8, 2026.\n\n'
        + '## How do I retry a failed refund?\n\n'
        + 'Question 2 of 12 · Tue, Dec 8, 2026 · Claude Code · [Open the chat](/?chat=12)\n\n'
        + 'Use the **retry** endpoint.\n\n'
        + '## Why does the webhook\n\n'
        + 'Question 5 of 12 · Tue, Dec 8, 2026 · Claude Code · [Open the chat](/?chat=15)\n\n'
        + '**Question**\n\n'
        + 'Why does the webhook\nfire twice?\n\n```\nlog line\n```\n\n' // more than its first line: kept in full
        + '**Answer**\n\n'
        + 'At least once.\n\n```js\nconst x = 1;\n```\n\n' // a code block left open is closed: it can't swallow the rest
        + '## And the \\*tests\\*?\n\n' // shown as typed
        + 'Question 7 of 12 · Tue, Dec 8, 2026 · [Open the chat](/?chat=17)\n\n'
        + '*No answer saved*\n');
});

test('Save as note from a conversation: the line it starts with, for all of it, a session, one question, any title', () => {
    const { conversationNoteText } = render;
    const one = (id, position) => ({ id, position, prompt: `Question ${id}`, response: 'Yes.',
        createdAt: '2026-12-08T04:00:00Z', source: 'chatgpt' });
    const on = new Date('2026-12-08T06:00:00Z');
    const first = text => text.split('\n')[0];
    assert.equal(first(conversationNoteText([one(1, 1), one(2, 2)], { title: 'Offsite plans', kind: 'conversation',
        total: 2, on, timeZone: 'UTC' })), 'All 2 questions of the conversation “Offsite plans”, kept on Tue, Dec 8, 2026.');
    assert.equal(first(conversationNoteText([one(1, 1)], { title: 'Monday', kind: 'session', total: 4, on,
        timeZone: 'UTC' })), '1 of 4 questions of the session “Monday”, kept on Tue, Dec 8, 2026.');
    assert.equal(first(conversationNoteText([one(1, 1)], { title: 'Hi', kind: 'single', total: 1, on,
        timeZone: 'UTC' })), 'The question of the conversation “Hi”, kept on Tue, Dec 8, 2026.');
    assert.equal(first(conversationNoteText([one(1, 1)], { title: 'C# *fast* <b>', kind: 'conversation', total: 3, on,
        timeZone: 'America/Los_Angeles' })), '1 of 3 questions of the conversation “C\\# \\*fast\\* \\<b\\>”, kept on '
        + 'Mon, Dec 7, 2026.', 'the title shown as typed; the day in the person\'s time zone');
    const pasted = conversationNoteText([{ id: 8, position: 2, prompt: 'Why this?\n```\nat Refunds.split', response:
        'A bug.', createdAt: '2026-12-08T04:00:00Z' }], { title: 'T', kind: 'conversation', total: 2, on, timeZone: 'UTC' });
    assert.ok(pasted.endsWith('**Question**\n\nWhy this?\n```\nat Refunds.split\n```\n\n**Answer**\n\nA bug.\n'),
        'a question that leaves a code block open (a pasted log) is closed too, or it would swallow its answer');
    const untitled = conversationNoteText([{ id: 9, position: 1, prompt: ' \n ', response: 'x', createdAt:
        '2026-12-08T04:00:00Z' }], { title: 'T', kind: 'conversation', total: 1, on, timeZone: 'UTC' });
    assert.ok(untitled.includes('\n\n## Untitled question\n\nQuestion 1 of 1 · Tue, Dec 8, 2026 · [Open the chat](/?chat=9)\n\nx\n'),
        untitled);
});

test('Save as note from a conversation: the list to pick from, its quick picks, the count and the message', () => {
    const { keepListHtml, keepToolsHtml, keepCountText, keptMessage, keepSummary, KEEP_MOST } = render;
    const html = keepListHtml([
        { position: 1, id: 41, prompt: 'Set up <the> database', starredAt: null, chapter: 'Setup' },
        { position: 2, id: 42, prompt: 'Add an index', starredAt: '2026-12-08T04:00:00Z', chapter: null },
        { position: 3, id: 43, prompt: 'Ship it', starredAt: null, chapter: 'Release' }]).replace(/\s+/g, ' ');
    assert.equal((html.match(/<input type="checkbox" name="keep"/g) ?? []).length, 3, 'one box per question');
    assert.match(html, /<input type="checkbox" name="keep" value="41" data-pos="1" checked>/, 'every question is in to begin with');
    assert.match(html, /Set up &lt;the&gt; database/, 'the words shown as typed');
    assert.match(html, /value="42" data-pos="2" data-starred checked>[\s\S]*?<span class="sr-only">, starred<\/span>/);
    assert.ok(!/value="41"[^>]*data-starred/.test(html), 'only starred questions are marked');
    assert.match(html, /<li class="keep-chapter"><span class="sr-only">Chapter: <\/span>Setup<\/li>\s*<li>[\s\S]*?value="41"/,
        'a chapter\'s name over its first question');
    assert.ok(html.indexOf('Release') > html.indexOf('value="42"') && html.indexOf('Release') < html.indexOf('value="43"'));
    assert.equal((keepToolsHtml(false).match(/data-keep="/g) ?? []).length, 2, 'All and None');
    assert.match(keepToolsHtml(true), /data-keep="starred"[^>]*>Starred only</, 'Starred only when some are starred');
    assert.match(keepToolsHtml(true), /data-keep="all"[^>]*>All</);
    assert.match(keepToolsHtml(true), /data-keep="none"[^>]*>None</);
    assert.equal(keepCountText(3, 12), '3 of 12 questions go into the note');
    assert.equal(keepCountText(1, 12), '1 of 12 questions goes into the note');
    assert.equal(keepCountText(12, 12), 'All 12 questions go into the note');
    assert.equal(keepCountText(1, 1), 'The question goes into the note');
    assert.equal(keepCountText(0, 12), 'No question chosen yet: pick the ones worth keeping');
    assert.equal(KEEP_MOST, 500);
    assert.equal(keepCountText(501, 800), '501 of 800 questions chosen: a note keeps up to 500 of them');
    assert.equal(keptMessage(3, 'General'), 'Saved 3 questions as a note in My Notes › General');
    assert.equal(keptMessage(1, 'Study', 2), 'Saved 1 question as a note in My Notes › Study; 2 questions could not be loaded');
    assert.equal(keepSummary('conversation'), 'Pick the questions worth keeping: each goes into the note with its answer, '
        + 'word for word, and a link to its chat. The conversation stays as it is, and you can edit the note afterwards.');
    assert.ok(keepSummary('session').includes('The session stays as it is'));
});

test('Save as note from a conversation: what All, None and Starred only tick, and what stops Save', () => {
    const { keepChoice, keepProblem } = render;
    assert.equal(keepChoice('all', false), true);
    assert.equal(keepChoice('all', true), true);
    assert.equal(keepChoice('none', true), false);
    assert.equal(keepChoice('starred', true), true);
    assert.equal(keepChoice('starred', false), false, 'Starred only leaves the others out');
    assert.equal(keepProblem(0), 'Pick at least one question to keep');
    assert.equal(keepProblem(501), 'A note keeps up to 500 questions: pick fewer, or keep them in two notes');
    assert.equal(keepProblem(500), null);
    assert.equal(keepProblem(1), null);
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /boxes\.forEach\(box => \{ box\.checked = keepChoice\(tool, box\.hasAttribute\('data-starred'\)\); \}\);/);
    assert.match(app, /const problem = keepProblem\(ids\.length\);\s*if \(problem\) \{\s*error\.textContent = problem;\s*return;/);
    assert.match(app, /const save = async \(\) => \{\s*if \(saveButton\.disabled\) return;/,
        'Enter pressed again in Title or Tags while the chats load makes no second note');
    assert.match(app, /const recount = \(\) => \{\s*error\.textContent = '';/,
        'FOUND: the message stayed after a question was picked again');
});

test('Save as note from a conversation: wired up in Read on one page, back to it on Cancel, the new note opened', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /button\('Save as note', 'btn btn-outline', \(\) => openKeepForm\(\{ outline, part, back: \(\) =>/,
        'beside Close in the reader');
    assert.match(app, /function openKeepForm\(\{ outline, part, back \}\) \{[\s\S]*?keepListHtml\(outline\.items\)/);
    assert.match(app, /fetchInFull\(ids, id => api\.getPrompt\(id\), progress\)/, 'the chosen chats in full');
    assert.match(app, /content: conversationNoteText\(/);
    assert.match(app, /source: 'from-conversation'/);
    assert.match(app, /toast\(keptMessage\(items\.length, note\.notebook, missing\)\);\s*await refreshAll\(\);\s*openNote\(note\.id, \{ focusTitle: true \}\);/,
        'the new note opens, the keys on its title');
    assert.match(app, /button\('Cancel', 'btn btn-outline', \(\) => leaveModal\(back\)\)/, 'Cancel goes back to the page');
    // FOUND: pressed as the page opened, Cancel came back at the last question: the page's tracker ran once more on
    // the page taken away, where everything is 0 px high, so "at the very end" held and the last one became current
    assert.match(app, /const track = \(\) => \{\s*if \(!root\.isConnected\) return;/,
        'a page that is no longer shown is not tracked');
});

test('A note opened from a form keeps the keys in the dialog, on its title (FOUND: they fell to the page)', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /async function openNote\(id, \{ travel = false, focusTitle = false \} = \{\}\) \{[\s\S]*?if \(focusTitle\) \{\s*el\.modalTitle\.tabIndex = -1;[^\n]*\n\s*el\.modalTitle\.focus\(\);/);
    assert.equal((app.match(/openNote\(note\.id, \{ focusTitle: true \}\);/g) ?? []).length, 3,
        'after saving highlights or a conversation as a note, and after saving an edited note');
});

// ---------------------------------------------------------------- Set aside: a detour of a conversation, folded away

const ASIDE_TURN = { ...READ_TURN, setAsideAt: '2026-12-08T15:00:00Z',
    prompt: 'By the way, **what** does <it> cost?\nAnd in euros?' };

test('Set aside: a question set aside folds away with its answer, under its first line, and says so', () => {
    const { readerTurnHtml, readerAsideLine, asideTitle } = render;
    const html = readerTurnHtml(ASIDE_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(html.startsWith('<article class="read-turn read-aside" data-pos="3"'), html);
    assert.match(html, /Question 3<\/h4>\s*<span class="read-aside-tag">Set aside<\/span>/, 'said beside its number');
    const fold = html.slice(html.indexOf('<details class="read-aside-fold">'));
    assert.ok(fold.startsWith('<details class="read-aside-fold"> <summary>'), 'folded to begin with: no open');
    const summary = fold.slice(0, fold.indexOf('</summary>'));
    assert.ok(/<svg class="icon fold-icon"[^>]*aria-hidden="true"/.test(summary), summary);
    assert.ok(summary.includes('<span class="sr-only">Question 3, set aside: </span>'), summary);
    assert.ok(summary.includes('<span class="read-aside-q">By the way, what does &lt;it&gt; cost?</span>'), summary);
    assert.ok(fold.indexOf('</summary>') < fold.indexOf('<div class="read-prompt md">')
        && fold.indexOf('<div class="read-prompt md">') < fold.indexOf('<details class="read-fold"')
        && fold.indexOf('<code>retry topic</code>') > 0,
        'the question and its answer are inside it, kept in the page so finding words in them opens it');
    assert.ok(html.includes(`data-read-aside="3" aria-describedby="read-q-3" title="${asideTitle(true)}">Bring back</button>`),
        html);
    assert.ok(!html.includes('>Set aside</button>'), html);
    const plain = readerTurnHtml(READ_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(plain.startsWith('<article class="read-turn" data-pos="3"') && !plain.includes('read-aside-fold'), plain);
    assert.ok(plain.includes(`data-read-aside="3" aria-describedby="read-q-3" title="${asideTitle(false)}">Set aside</button>`),
        plain);
    assert.ok(!plain.includes('read-aside-tag'), plain);
    assert.ok(plain.indexOf('data-read-aside') < plain.indexOf('data-read-open'), 'before Open chat');
    assert.equal(readerAsideLine('```\nnpm test\n```'), 'npm test', 'all code: its first line of code');
    assert.equal(readerAsideLine('  \n '), 'A question without words');
    assert.ok(readerAsideLine('word '.repeat(60)).length <= 141);
});

test('Set aside: the button says what it does, the message what it did, and A while reading', () => {
    const { asideTitle, asideMessage, SHORTCUTS } = render;
    assert.equal(asideTitle(false),
        'Fold this question and its answer away, also next time: for a detour, or a question you needed only once (A)');
    assert.equal(asideTitle(true), 'Bring it back into the conversation, shown in full again (A)');
    assert.equal(asideMessage(3, true), 'Question 3 set aside: it stays folded away, also next time');
    assert.equal(asideMessage(3, false), 'Question 3 brought back');
    const reading = SHORTCUTS.find(group => group.where === 'Reading a conversation');
    assert.ok(reading.keys.some(k => k.keys.join() === 'A' && /^Set aside the question you are reading/.test(k.what)),
        JSON.stringify(reading));
});

test('Set aside: the outline shows a question set aside in slanted words, and says so to a screen reader', () => {
    const { readerOutlineHtml } = render;
    const items = [{ position: 1, id: 10, createdAt: '2026-12-01T10:00:00Z', prompt: 'Main', starredAt: null },
        { position: 2, id: 11, createdAt: '2026-12-01T10:10:00Z', prompt: 'Detour', starredAt: '2026-12-03T00:00:00Z',
            setAsideAt: '2026-12-08T15:00:00Z' }];
    const html = readerOutlineHtml(items, 1, 'UTC').replace(/\s+/g, ' ');
    assert.match(html, /class="thread-item read-toc-item read-toc-aside" data-read-go="2"/);
    assert.ok(!html.includes('read-toc-aside" data-read-go="1"'), html);
    assert.match(html, /Detour<\/span><span class="sr-only">, starred<\/span><span class="sr-only">, set aside<\/span>/);
    assert.ok(!/Main<\/span><span class="sr-only">/.test(html), html);
});

test('Set aside: Save as note starts with the questions set aside unticked, and says so', () => {
    const { keepListHtml, keepSummary } = render;
    const html = keepListHtml([
        { position: 1, id: 41, prompt: 'Main question', starredAt: null, chapter: null },
        { position: 2, id: 42, prompt: 'Detour', starredAt: null, chapter: null, setAsideAt: '2026-12-08T15:00:00Z' },
        { position: 3, id: 43, prompt: 'Starred detour', starredAt: '2026-12-08T04:00:00Z', chapter: null,
            setAsideAt: '2026-12-08T15:00:00Z' }]).replace(/\s+/g, ' ');
    assert.match(html, /value="41" data-pos="1" checked>/);
    assert.match(html, /value="42" data-pos="2" data-aside>/, 'set aside: listed, not ticked');
    assert.match(html, /value="43" data-pos="3" data-starred data-aside>/, 'Starred only still finds it');
    assert.equal((html.match(/<label class="keep-item keep-aside">/g) ?? []).length, 2, html);
    assert.match(html, /Detour<\/span><span class="sr-only">, set aside<\/span>/);
    assert.equal(keepSummary('conversation', 1), `${keepSummary('conversation')} The question set aside starts unticked.`);
    assert.equal(keepSummary('session', 3), `${keepSummary('session')} The 3 questions set aside start unticked.`);
    assert.equal(keepSummary('conversation', 0), keepSummary('conversation'));
});

test('Set aside: a question set aside looks quieter, with a tag and slanted words in the outline and the list', () => {
    assert.match(STYLES, /\.read-aside-tag\s*\{[^}]*border-radius/);
    assert.match(STYLES, /\.read-aside-fold > summary\s*\{[^}]*cursor:\s*pointer/);
    assert.match(STYLES, /\.read-aside-fold:not\(\[open\]\) > summary \.fold-icon\s*\{[^}]*rotate\(-90deg\)/);
    assert.match(STYLES, /\.read-aside-btn\s*\{[^}]*margin-left:\s*auto/, 'with the buttons at the end of the line');
    assert.match(STYLES, /\.read-toc-aside \.thread-q\s*\{[^}]*font-style:\s*italic/);
    assert.match(STYLES, /\.keep-aside \.thread-q\s*\{[^}]*font-style:\s*italic/);
});

test('Set aside: wired up while reading: the button, A, the page and the outline drawn again, Save as note', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /setAside: id => request\('PUT', `\/api\/prompts\/\$\{id\}\/aside`\)/);
    assert.match(app, /bringBack: id => request\('DELETE', `\/api\/prompts\/\$\{id\}\/aside`\)/);
    assert.match(app, /const aside = e\.target\.closest\('\[data-read-aside\]'\);\s*if \(aside\) return toggleAside\(Number\(aside\.dataset\.readAside\)\);/);
    // FOUND in the browser: A acted on the question marked in the outline even with the keys on another one's button
    assert.match(app, /root\.addEventListener\('reader-aside', \(\) => \{\s*const focused = turnsBox\.contains\(document\.activeElement\)\s*\? document\.activeElement\.closest\('\.read-turn'\) : null;\s*toggleAside\(focused \? Number\(focused\.dataset\.pos\) : reader\.current \|\| reader\.from\);/,
        'A: the question that has the keys, else the one being read');
    // FOUND: folded near the end, the shorter page scrolled up and the question before became the one read, so A
    // pressed again acted on that one instead of bringing this one back
    assert.match(app, /const wasCurrent = pos === reader\.current;[\s\S]*?const turn = redraw\(pos\);\s*renderOutline\(\);\s*if \(wasCurrent\) show\(pos, false\);/,
        'the question being read stays the one read');
    assert.match(app, /reading\.dispatchEvent\(new CustomEvent\('reader-aside'\)\)/, 'A while reading');
    assert.match(app, /if \(e\.key\.toLowerCase\(\) === 'a' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey && el\.modal\.open\s*&& !e\.defaultPrevented\)/,
        'in an open chat A still asks about the words selected, never both');
    assert.match(app, /loaded\.items\.forEach\(item => reader\.turns\.set\(Number\(item\.position\), item\)\);/,
        'what each question holds, to draw it again');
    assert.match(app, /const data = reader\.turns\.get\(pos\);\s*if \(data\) data\.chapter = name;/,
        'a chapter named stays when its question is drawn again');
    assert.match(app, /keepSummary\(part\.kind, outline\.items\.filter\(item => item\.setAsideAt\)\.length\)/);
});

test('Decisions and open questions: each kind has a name, a count in words, a list title and a message', () => {
    const { kindName, kindCount, kindChangedText, highlightStats, highlightsNoteTitle, gatheredMessage,
        gatherSummary, HL_KIND_FILTERS } = render;
    assert.deepEqual(HL_KIND_FILTERS, ['', 'decision,question,dead_end', 'decision', 'question', 'dead_end']);
    assert.equal(kindName('decision'), 'Decision');
    assert.equal(kindName('question'), 'Open question');
    assert.equal(kindName(null), 'Highlight');
    assert.equal(kindCount(1, 'decision'), '1 decision');
    assert.equal(kindCount(3, 'question'), '3 open questions');
    assert.equal(kindCount(5, 'decision,question'), '5 decisions and open questions');
    assert.equal(kindCount(1, 'decision,question'), '1 decision or open question');
    assert.equal(kindCount(1_200, ''), '1,200 highlights');
    assert.equal(kindCount(1), '1 highlight');
    assert.equal(highlightStats({ total: 3, kind: 'decision', workspace: 'shop' }), '3 decisions in shop');
    assert.equal(highlightStats({ total: 1, kind: 'question', q: 'replica' }), '1 open question for “replica”');
    assert.equal(highlightStats({ total: 12, q: 'retry', workspace: 'alpha' }), '12 highlights for “retry” in alpha');
    assert.equal(highlightsNoteTitle('', 'shop', 'decision'), 'Decisions from shop');
    assert.equal(highlightsNoteTitle('db', 'shop', 'question'), 'Open questions: db');
    assert.equal(highlightsNoteTitle('', '', 'decision,question'), 'Decisions and open questions');
    assert.equal(highlightsNoteTitle('', 'shop', ''), 'Highlights from shop');
    assert.equal(gatheredMessage(2, 'General', 'decision'), 'Saved 2 decisions as a note in My Notes › General');
    assert.equal(gatheredMessage(12, 'General'), 'Saved 12 highlights as a note in My Notes › General');
    assert.equal(gatherSummary(3, 1, 'decision,question'), '3 decisions and open questions from 1 chat: each passage '
        + 'word for word, with its note and a link to its chat. The chat stays as it is, and you can edit the note '
        + 'afterwards.');
    assert.equal(kindChangedText('decision'), 'Marked as a decision');
    assert.equal(kindChangedText('question'), 'Marked as an open question');
    assert.equal(kindChangedText(null), 'Now a plain highlight');
});

test('Decisions and open questions: a note of them says which passage is which, unless all are of one kind', () => {
    const { highlightsNoteText } = render;
    const chat = { promptPreview: 'Which database?', promptCreatedAt: '2026-12-01T09:00:00Z', source: 'claude-code-mcp',
        conversationTitle: null, workspaceId: 1, workspace: 'shop' };
    const items = [
        { id: 1, promptId: 4, field: 'prompt', quote: 'read replica', note: null, kind: 'question', ...chat },
        { id: 2, promptId: 4, field: 'response', quote: 'Go with Postgres 17.', note: 'Signed off', kind: 'decision',
            ...chat },
        { id: 3, promptId: 4, field: 'response', quote: 'Keep the retry at 3.', note: null, kind: null, ...chat },
    ];
    const on = new Date('2026-12-08T06:00:00Z');
    assert.equal(highlightsNoteText(items, { workspace: 'shop', on, timeZone: 'UTC' }),
        '3 highlights from 1 chat in shop, gathered on Tue, Dec 8, 2026.\n\n'
        + '## Which database?\n\n'
        + 'Claude Code · Tue, Dec 1, 2026 · [Open the chat](/?chat=4&hl=1)\n\n'
        + '**Open question**, from the question:\n\n'
        + '> read replica\n\n'
        + '**Decision:**\n\n'
        + '> Go with Postgres 17.\n\n'
        + '**Note:** Signed off\n\n'
        + '> Keep the retry at 3.\n');
    assert.equal(highlightsNoteText(items.slice(1, 2), { workspace: 'shop', kind: 'decision', on, timeZone: 'UTC' }),
        '1 decision from 1 chat in shop, gathered on Tue, Dec 8, 2026.\n\n'
        + '## Which database?\n\n'
        + 'Claude Code · Tue, Dec 1, 2026 · [Open the chat](/?chat=4&hl=2)\n\n'
        + '> Go with Postgres 17.\n\n'
        + '**Note:** Signed off\n', 'a note of decisions only needs no label on each');
    assert.ok(highlightsNoteText(items.slice(0, 2), { kind: 'decision,question', on, timeZone: 'UTC' })
        .startsWith('2 decisions and open questions from 1 chat, gathered'), 'both kinds: each says which it is');
});

test('Decisions and open questions: painted in their own colours with a sign, and said to screen readers', () => {
    const { highlightRanges, describeMark } = render;
    const ranges = highlightRanges('Go with Postgres 17. Is a replica needed?', [
        { id: 2, quote: 'Is a replica needed?', prefix: '17. ', suffix: '', position: 21, note: 'ask ops',
            kind: 'question' },
        { id: 1, quote: 'Go with Postgres 17.', prefix: '', suffix: ' Is', position: 0, note: null, kind: 'decision' },
    ]);
    assert.deepEqual(ranges.map(r => [r.id, r.kind]), [[1, 'decision'], [2, 'question']]);
    const said = {};
    const mark = { setAttribute: (name, value) => { said[name] = value; } };
    describeMark(mark, null, 'decision');
    assert.equal(said['aria-description'], 'Decision. Press Enter to add a note, mark it as an open question, a dead '
        + 'end or a plain highlight, or remove it.');
    describeMark(mark, null, 'question');
    assert.equal(said['aria-description'], 'Open question. Press Enter to add a note, mark it as a decision, a dead '
        + 'end or a plain highlight, or remove it.');
    describeMark(mark, null, null);
    assert.equal(said['aria-description'],
        'Highlight. Press Enter to add a note, mark it as a decision, an open question or a dead end, or remove it.');
    describeMark(mark, 'ask ops', 'question');
    assert.equal(said['aria-description'], 'Open question with a note: ask ops');
    describeMark(mark, 'why', null);
    assert.equal(said['aria-description'], 'Highlight with a note: why');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /mark\.className = `hl\$\{r\.kind \? ` kind-\$\{r\.kind\}` : ''\}\$\{r\.note \? ' has-note' : ''\}`;/);
    assert.match(app, /describeMark\(mark, r\.note, r\.kind, r\.outdated\);/);
    const STYLES = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(STYLES, /mark\.hl\.kind-decision\s*\{[^}]*background:\s*var\(--hl-decision\)/);
    assert.match(STYLES, /mark\.hl\.kind-question\s*\{[^}]*background:\s*var\(--hl-question\)/);
    assert.match(STYLES, /mark\.hl\.kind-decision\[tabindex\]::before\s*\{[^}]*content:\s*"✓"/, 'not by colour alone');
    assert.match(STYLES, /mark\.hl\.kind-question\[tabindex\]::before\s*\{[^}]*content:\s*"\?"/);
    assert.equal((STYLES.match(/--hl-decision:\s*#[0-9a-f]{6};/g) ?? []).length, 2, 'the dark theme has its own');
    assert.equal((STYLES.match(/--hl-question:\s*#[0-9a-f]{6};/g) ?? []).length, 2);
    assert.match(STYLES, /\.hl-bar\s*\{[^}]*flex-wrap:\s*wrap/, 'the bar wraps on a narrow window');
});

test('Decisions and open questions: marked from the selection bar or with D and O, changed in the highlight', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /changeHighlightKind: \(id, kind\) => request\('PUT', `\/api\/highlights\/\$\{id\}\/kind`, \{ kind \}\)/);
    assert.match(app, /data-hl-add="decision" aria-keyshortcuts="D">/);
    assert.match(app, /data-hl-add="question" aria-keyshortcuts="O">/);
    assert.match(app, /if \(choice\) addHighlight\(chat, found, \{ note: choice === 'note', kind: HIGHLIGHT_KINDS\.includes\(choice\) \? choice : null \}\);/);
    assert.match(app, /made = await api\.addHighlight\(chat\.entry\.id, \{ field: found\.field, \.\.\.found\.anchor, kind \}\);/);
    assert.match(app, /toast\(kind \? kindChangedText\(kind\) : 'Highlighted'\);/);
    // D and O, like H, only over words selected in an open chat
    assert.match(app, /const marking = \{ d: 'decision', o: 'question', x: 'dead_end' \}\[e\.key\.toLowerCase\(\)\];\s*if \(marking && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey && el\.modal\.open\) \{\s*const found = selectedPassage\(hlUi\.chat\);\s*if \(found\) \{\s*e\.preventDefault\(\);\s*addHighlight\(hlUi\.chat, found, \{ focus: true, kind: marking \}\);/);
    assert.match(app, /\{ keys: \['D'\], what: 'Mark the words you selected as a decision' \}/);
    assert.match(app, /\{ keys: \['O'\], what: 'Mark the words you selected as an open question' \}/);
    // in the highlight's own box: what it is, as radio buttons; a change is saved at once and keeps the note
    assert.match(app, /<fieldset class="hl-kinds"><legend class="hl-pop-label">Mark as<\/legend>/);
    assert.match(app, /name="hl-kind" value="\$\{value\}"\$\{\s*\(h\.kind \?\? ''\) === value \? ' checked' : ''\}>/);
    assert.match(app, /pop\.addEventListener\('change', e => \{\s*if \(e\.target\.name === 'hl-kind'\) setHighlightKind\(chat, h, e\.target\.value \|\| null\);/);
    assert.match(app, /saved = await api\.changeHighlightKind\(h\.id, kind\);/);
    assert.match(app, /HIGHLIGHT_KINDS\.forEach\(k => m\.classList\.toggle\(`kind-\$\{k\}`, saved\.kind === k\)\);/);
    assert.match(app, /describeMark\(mark, saved\.note, saved\.kind, Boolean\(saved\.outdatedAt\)\);/);
});

test('Decisions and open questions: the Highlights list keeps to them, in the address too, and a note gathers them', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(page, /<select id="hl-kind" aria-label="Which highlights" title="Which highlights" hidden>\s*<option value="">All highlights<\/option>\s*<option value="decision,question,dead_end">Decisions, open questions, dead ends<\/option>\s*<option value="decision">Decisions<\/option>\s*<option value="question">Open questions<\/option>\s*<option value="dead_end">Dead ends<\/option>\s*<\/select>/);
    assert.match(app, /state\.kind = state\.view === 'highlights' && HL_KIND_FILTERS\.includes\(p\.get\('kind'\)\) \? p\.get\('kind'\) : '';/);
    assert.match(app, /if \(state\.view === 'highlights' && state\.kind\) p\.set\('kind', state\.kind\);/);
    assert.match(app, /params = \{ q: state\.q, workspaceId: state\.workspaceId, kind: state\.kind, page: state\.page, size: PAGE_SIZE \};/);
    assert.match(app, /el\.hlKind\.value = state\.kind;\s*el\.hlKind\.hidden = state\.view !== 'highlights';/);
    assert.match(app, /\[el\.order, 'order'\], \[el\.hlKind, 'kind'\]/);
    assert.match(app, /if \(action === 'any-kind'\) state\.kind = '';/);
    assert.match(app, /if \(next\.view !== state\.view\) \{\s*state\.language = '';\s*state\.kind = '';/, 'another view starts with every highlight');
    assert.match(app, /api\.gatherHighlights\(\{ q: state\.q, workspaceId: state\.workspaceId \?\? '', kind: state\.kind \}\)/);
    assert.match(app, /highlightsNoteTitle\(state\.q, listed, state\.kind\)/);
    assert.match(app, /highlightsNoteText\(items, \{ q: state\.q, workspace: listed, kind: state\.kind \}\)/);
    assert.match(app, /gatherSummary\(items\.length, chats, state\.kind\)/);
    assert.match(app, /gatheredMessage\(items\.length, note\.notebook, state\.kind\)/);
    assert.match(app, /title: `Save \$\{kindCount\(items\.length, state\.kind\)\} as a note`/);
    assert.match(app, /highlightStats\(\{ total, q: state\.q, kind: state\.kind,/);
    assert.match(app, /card\.className = `card hl-card\$\{h\.kind \? ` kind-\$\{h\.kind\}` : ''\}`;/);
    assert.match(app, /\$\{h\.kind \? `<span class="hl-kind-tag">\$\{kindName\(h\.kind\)\}<\/span>` : ''\}/);
    const STYLES = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(STYLES, /\.card\.hl-card\.kind-decision\s*\{[^}]*border-left-color/);
    assert.match(STYLES, /\.card\.hl-card\.kind-question\s*\{[^}]*border-left-color/);
    // the passage on the card in its kind's colours too, not the plain highlighter's yellow
    assert.match(STYLES, /\.hl-card\.kind-decision \.hl-quote\s*\{[^}]*background:\s*var\(--hl-decision-soft\)/);
    assert.match(STYLES, /\.hl-card\.kind-question \.hl-quote\s*\{[^}]*background:\s*var\(--hl-question-soft\)/);
});

test('Decisions and open questions: an empty list says how to mark them, and offers every highlight', () => {
    const { highlightsEmptyHtml } = render;
    const none = highlightsEmptyHtml({ kind: 'decision', inWorkspace: true });
    assert.match(none, /<h3>No decisions in this workspace yet<\/h3>/);
    assert.match(none, /choose <b>Decision<\/b>, or press <kbd>D<\/kbd>/);
    assert.match(none, /your AI tools can read them too/);
    assert.match(none, /data-suggest="any-kind">All highlights</);
    assert.match(highlightsEmptyHtml({ kind: 'question' }), /<h3>No open questions yet<\/h3>[\s\S]*choose <b>Open question<\/b>, or press <kbd>O<\/kbd>/);
    assert.match(highlightsEmptyHtml({ kind: 'decision,question' }), /<h3>No decisions or open questions yet<\/h3>/);
    assert.match(highlightsEmptyHtml({ q: 'db <x>', kind: 'decision' }), /<h3>No decisions match “db &lt;x&gt;”<\/h3>/);
    const plain = highlightsEmptyHtml({ inWorkspace: true, anywhere: true });
    assert.match(plain, /<h3>No highlights in this workspace yet<\/h3>/);
    assert.match(plain, /data-suggest="all">Highlights from every workspace</);
    assert.doesNotMatch(plain, /any-kind/);
    assert.match(highlightsEmptyHtml({ q: 'x', inWorkspace: true }), /<h3>No highlights match “x”<\/h3>[\s\S]*data-suggest="all">Search everywhere</);
});

// Continue in a new chat with what was marked: the decisions and open questions travel too, word for word
const MARKS = [
    { id: 1, promptId: 4, kind: 'decision', field: 'response', quote: 'Use a DefaultErrorHandler.', note: null,
        promptPreview: 'How do I retry in Kafka?', promptCreatedAt: localIso(3, 14, 2), workspace: 'shop',
        source: 'claude-code-mcp', conversationTitle: 'Kafka retries' },
    { id: 2, promptId: 9, kind: 'question', field: 'prompt', quote: 'dead letters', note: 'Ask the "ops" team\nby Friday',
        promptPreview: '  And dead letters?\n', promptCreatedAt: localIso(3, 14, 10), workspace: 'shop',
        source: 'claude-code-mcp', conversationTitle: 'Kafka retries' },
    { id: 3, promptId: 12, kind: 'decision', field: 'response', quote: '\n  Per partition.\n\n\n\nAlways.  \n', note: ' ',
        promptPreview: 'And the order of retries?', promptCreatedAt: localIso(3, 14, 20), workspace: 'shop',
        source: 'claude-code-mcp', conversationTitle: 'Kafka retries' },
];
const MARKED_BLOCK = '<marked workspace="shop" tool="claude-code-mcp" conversation="Kafka retries">\n'
    + '<decision date="2026-12-03 14:02" asked="How do I retry in Kafka?">\nUse a DefaultErrorHandler.\n</decision>\n'
    + '<decision date="2026-12-03 14:20" asked="And the order of retries?">\nPer partition.\n\nAlways.\n</decision>\n'
    + '<open-question date="2026-12-03 14:10" asked="And dead letters?" in="question">\ndead letters\n'
    + '<note>\nAsk the "ops" team\nby Friday\n</note>\n</open-question>\n</marked>';

test('Continue with what was marked: after the conversation, decisions then open questions, also from questions left out', () => {
    const { handoffText } = render;
    assert.equal(handoffText(ASK_CHATS.slice(0, 2), { conversation: true, marks: MARKS }),
        'Here is an earlier conversation of mine with an AI assistant: my questions and its answers, oldest first. '
        + 'Read it so you have the context.\n\n'
        + '<context workspace="shop" tool="claude-code-mcp">\n'
        + '<question n="1" date="2026-12-03 14:02">\nHow do I retry in Kafka?\n</question>\n'
        + '<answer n="1" model="claude-opus-5-5">\nUse a DefaultErrorHandler.\n</answer>\n'
        + '<question n="2" date="2026-12-03 14:10">\nAnd dead letters?\n</question>\n'
        + '<answer n="2" model="claude-opus-5-5">\nAdd a DeadLetterPublishingRecoverer.\n\nIt sends the record on.\n'
        + '</answer>\n</context>\n\n'
        + 'I marked what was decided and what is still open, word for word:\n\n'
        + `${MARKED_BLOCK}\n\n${SUM_UP}`);
    assert.ok(handoffText(ASK_CHATS.slice(0, 1), { marks: [MARKS[0]], next: ' Now the tests ' })
        .endsWith('</context>\n\nI marked what was decided, word for word:\n\n'
            + '<marked workspace="shop" tool="claude-code-mcp" conversation="Kafka retries">\n'
            + '<decision date="2026-12-03 14:02" asked="How do I retry in Kafka?">\nUse a DefaultErrorHandler.\n'
            + '</decision>\n</marked>\n\nWith that as context, here is my next message:\n\nNow the tests'));
    assert.ok(handoffText(ASK_CHATS.slice(0, 1), { marks: [MARKS[1]] })
        .includes('</context>\n\nI marked what is still open, word for word:\n\n<marked '));
    assert.ok(!handoffText(ASK_CHATS.slice(0, 2), { marks: [] }).includes('<marked'), 'none marked: as before');
    // a passage asked about goes without them
    const quote = { id: 9, field: 'response', text: 'DeadLetterPublishingRecoverer' };
    assert.equal(handoffText(ASK_CHATS.slice(0, 2), { conversation: true, quote, marks: MARKS }),
        handoffText(ASK_CHATS.slice(0, 2), { conversation: true, quote }));
    assert.equal(handoffText([], { quote, marks: MARKS }), handoffText([], { quote }), 'the passage alone stays alone');
});

test('Continue with what was marked: the passages alone make a message, from the Highlights list or every question left out', () => {
    const { handoffText } = render;
    assert.equal(handoffText([], { marks: MARKS }),
        'Here are the decisions and open questions I marked in earlier chats with AI assistants, word for word: the '
        + 'decisions are settled, the open questions are still to settle. Read them so you have the context.\n\n'
        + `${MARKED_BLOCK}\n\nFirst, sum up in a few lines what was decided and what is still open. Then wait for my `
        + 'next message.');
    assert.ok(handoffText([], { marks: MARKS, next: '\n What now? \n' })
        .endsWith('</marked>\n\nWith that as context, here is my next message:\n\nWhat now?'));
    assert.ok(handoffText([], { marks: [MARKS[0]] }).startsWith('Here is a decision I marked in an earlier chat with '
        + 'an AI assistant, word for word: it is settled. Read it so you have the context.\n\n'));
    assert.ok(handoffText([], { marks: [MARKS[0]] })
        .endsWith('\n\nFirst, sum up in a few lines what was decided. Then wait for my next message.'));
    const open = [MARKS[1], { ...MARKS[1], id: 5, quote: 'retries' }];
    assert.ok(handoffText([], { marks: open }).startsWith('Here are the open questions I marked in an earlier chat with '
        + 'an AI assistant, word for word: they are still to settle. Read them so you have the context.\n\n'));
    assert.ok(handoffText([], { marks: open })
        .endsWith('\n\nFirst, sum up in a few lines what is still open. Then wait for my next message.'));
    // plain highlights from two places: what differs goes on each, the plain ones after the decisions
    const plain = { id: 7, promptId: 20, kind: null, field: 'response', quote: 'Tabs, not spaces.', note: null,
        promptPreview: 'Tabs or spaces?', promptCreatedAt: localIso(5, 8), workspace: 'blog <x>', source: 'chatgpt-export',
        conversationTitle: null };
    const mixed = handoffText([], { marks: [plain, MARKS[0]] });
    assert.ok(mixed.startsWith('Here are passages I marked in earlier chats with AI assistants, word for word. Read them '
        + 'so you have the context.\n\n<marked>\n'
        + '<decision date="2026-12-03 14:02" asked="How do I retry in Kafka?" workspace="shop" tool="claude-code-mcp" '
        + 'conversation="Kafka retries">\nUse a DefaultErrorHandler.\n</decision>\n'
        + '<highlight date="2026-12-05 08:00" asked="Tabs or spaces?" workspace="blog &lt;x&gt;" tool="chatgpt-export">\n'
        + 'Tabs, not spaces.\n</highlight>\n</marked>\n\n'), mixed);
    assert.ok(mixed.endsWith('First, sum up in a few lines what these passages say. Then wait for my next message.'));
});

test('Continue with what was marked: what the dialog offers, its size line and what a copy says', () => {
    const { handoffState, handoffSize, handoffCopiedText, marksChoiceText, marksKind } = render;
    assert.equal(marksKind([]), '');
    assert.equal(marksKind([MARKS[0], MARKS[2]]), 'decision');
    assert.equal(marksKind([MARKS[1]]), 'question');
    assert.equal(marksKind(MARKS), 'decision,question');
    assert.equal(marksKind([...MARKS, { kind: null }]), '', 'with plain ones: highlights');
    assert.equal(marksChoiceText(MARKS, true),
        'Add the 3 decisions and open questions you marked in this conversation, also from questions left out');
    assert.equal(marksChoiceText([MARKS[0]], false), 'Add the decision you marked in this chat');
    assert.equal(marksChoiceText([MARKS[1]], true),
        'Add the open question you marked in this conversation, also from questions left out');
    const both = handoffState(ASK_CHATS.slice(0, 2), { conversation: true, marks: MARKS });
    assert.ok(both.text.includes(`</context>\n\nI marked what was decided and what is still open, word for word:\n\n${MARKED_BLOCK}`));
    assert.match(both.line, /^2 questions, with 3 decisions and open questions · [\d,]+ characters · about [\d,]+ tokens$/);
    const alone = handoffState([], { conversation: true, marks: MARKS });
    assert.ok(alone.text.startsWith('Here are the decisions and open questions I marked'), 'every question left out');
    assert.match(alone.line, /^3 decisions and open questions · [\d,]+ characters · about [\d,]+ tokens$/);
    assert.deepEqual(handoffState([], { marks: [] }), { text: '', line: 'Choose at least one question to copy', long: false });
    assert.match(handoffState([], { quote: { id: 9, field: 'response', text: 'Per partition.' }, marks: MARKS }).line,
        /^Only the part you selected · /, 'a passage asked about: without them');
    assert.deepEqual(handoffSize('x'.repeat(400), 0, 'question', { count: 1, kind: 'decision' }),
        { line: '1 decision · 400 characters · about 100 tokens', long: false });
    assert.equal(handoffCopiedText(2, 'question', { count: 3, kind: 'decision,question' }),
        'Copied 2 questions, with 3 decisions and open questions, as one message: paste it into a new chat');
    assert.equal(handoffCopiedText(0, 'question', { count: 1, kind: 'question' }),
        'Copied 1 open question as one message: paste it into a new chat');
    assert.equal(handoffCopiedText(4), 'Copied 4 questions as one message: paste it into a new chat');
    assert.equal(handoffCopiedText(2, 'note'), 'Copied 2 notes as one message: paste it into a new chat');
});

test('Continue with what was marked: wired up in an open chat and in the Highlights list', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(app, /conversationHighlights: \(id, kind\) => request\('GET', `\/api\/prompts\/\$\{id\}\/thread\/highlights\?\$\{query\(\{ kind \}\)\}`\),/);
    assert.match(app, /return \(await api\.conversationHighlights\(id, RECORD_KINDS\)\)\.items\.filter\(stillHolds\);/);
    assert.match(app, /const RECORD_KINDS = HIGHLIGHT_KINDS\.join\(','\);/, 'the record: every kind, dead ends too');
    assert.match(app, /const \[\{ items, missing \}, marks\] = await Promise\.all\(\[conversationInFull\(entry\), conversationMarks\(entry\.id\)\]\);\s*openHandoff\(items, \{ conversation: true, currentId: entry\.id, missing, marks,/);
    const from = app.indexOf('function openHandoff(');
    const handoff = app.slice(from, app.indexOf('\n}\n', from));
    assert.match(handoff, /const onlyMarks = !items\.length && marks\.length > 0;/);
    assert.match(handoff, /\$\{marks\.length && items\.length \? `<label class="check-label"><input type="checkbox" data-marks checked>\s*\$\{marksChoiceText\(marks, items\.length > 1\)\}<\/label>` : ''\}/);
    assert.match(handoff, /<fieldset class="handoff-pick"\$\{onlyMarks \? ' hidden' : ''\}>/);
    assert.match(handoff, /<label class="check-label"\$\{onlyMarks \? ' hidden' : ''\}><input type="checkbox" data-shorten>/);
    // every mark goes in, whatever questions are ticked
    assert.match(handoff, /const useMarks = \(\) => onlyMarks \|\| Boolean\(marksBox\?\.checked\);/);
    assert.match(handoff, /handoffState\(picked, \{ conversation, shorten: shorten\.checked, next: next\.value, quote, noun,\s*missing, marks: useMarks\(\) \? marks : \[\] \}\)/);
    assert.match(handoff, /marksBox\?\.addEventListener\('change', \(\) => update\(\)\);/);
    assert.match(handoff, /toast\(quote \? [\s\S]*: handoffCopiedText\(count, noun, used\.length \? \{ count: used\.length, kind: marksKind\(used\) \} : null\)\);/);
    // the Highlights list: next to Save as note, whenever that is there
    assert.match(page, /<button type="button" class="btn btn-outline btn-sm" id="continue-highlights" hidden\s+title="Copy every highlight listed here as one message[^"]*">Continue in new chat<\/button>/);
    assert.match(app, /continueHighlights: \$\('#continue-highlights'\),/);
    assert.match(app, /el\.continueHighlights\.hidden = el\.gather\.hidden;/);
    assert.match(app, /el\.continueHighlights\.addEventListener\('click', \(\) => continueHighlights\(\)\);/);
    const start = app.indexOf('async function continueHighlights(');
    assert.ok(start > 0);
    const list = app.slice(start, app.indexOf('\n}\n', start));
    assert.match(list, /api\.gatherHighlights\(\{ q: state\.q, workspaceId: state\.workspaceId \?\? '', kind: state\.kind \}\)/);
    assert.match(list, /openHandoff\(\[\], \{ marks: holding \}\);/); // what still holds: see No longer holds
});

test('Dead ends: a third kind with its own words; several kinds read as one list, in the kinds\' order', () => {
    const { kindName, kindCount, kindChangedText, highlightStats, highlightsNoteTitle, gatheredMessage, describeMark,
        HIGHLIGHT_KINDS, RECORD_KINDS } = render;
    assert.deepEqual(HIGHLIGHT_KINDS, ['decision', 'question', 'dead_end']);
    assert.equal(RECORD_KINDS, 'decision,question,dead_end');
    assert.equal(kindName('dead_end'), 'Dead end');
    assert.equal(kindCount(1, 'dead_end'), '1 dead end');
    assert.equal(kindCount(4, 'dead_end'), '4 dead ends');
    assert.equal(kindCount(6, RECORD_KINDS), '6 decisions, open questions and dead ends');
    assert.equal(kindCount(1, RECORD_KINDS), '1 decision, open question or dead end');
    assert.equal(kindCount(2, 'decision,dead_end'), '2 decisions and dead ends');
    assert.equal(kindCount(2, 'dead_end,decision'), '2 decisions and dead ends', 'in the kinds\' own order');
    assert.equal(kindCount(5, 'decision,question'), '5 decisions and open questions', 'two kinds read as before');
    assert.equal(kindCount(3, 'idea'), '3 highlights', 'a kind this page does not know');
    assert.equal(highlightStats({ total: 2, kind: 'dead_end', workspace: 'shop' }), '2 dead ends in shop');
    assert.equal(highlightsNoteTitle('', 'shop', 'dead_end'), 'Dead ends from shop');
    assert.equal(highlightsNoteTitle('', 'shop', RECORD_KINDS), 'Decisions, open questions and dead ends from shop');
    assert.equal(highlightsNoteTitle('kafka', '', 'dead_end'), 'Dead ends: kafka');
    assert.equal(gatheredMessage(3, 'General', 'dead_end'), 'Saved 3 dead ends as a note in My Notes › General');
    assert.equal(kindChangedText('dead_end'), 'Marked as a dead end');
    const said = {};
    const mark = { setAttribute: (name, value) => { said[name] = value; } };
    describeMark(mark, null, 'dead_end');
    assert.equal(said['aria-description'], 'Dead end. Press Enter to add a note, mark it as a decision, an open '
        + 'question or a plain highlight, or remove it.');
    describeMark(mark, 'the queue backed up', 'dead_end');
    assert.equal(said['aria-description'], 'Dead end with a note: the queue backed up');
});

test('Dead ends: a note of the record says which passage is a dead end', () => {
    const { highlightsNoteText, RECORD_KINDS } = render;
    const chat = { promptPreview: 'How should payments retry?', promptCreatedAt: '2026-12-01T09:00:00Z',
        source: 'claude-code-mcp', conversationTitle: null, workspaceId: 1, workspace: 'shop' };
    const items = [
        { id: 1, promptId: 4, field: 'response', quote: 'Retry forever.', note: 'The queue backed up', kind: 'dead_end',
            ...chat },
        { id: 2, promptId: 4, field: 'response', quote: 'Use a dead-letter topic.', note: null, kind: 'decision',
            ...chat },
    ];
    const on = new Date('2026-12-08T06:00:00Z');
    assert.equal(highlightsNoteText(items, { workspace: 'shop', kind: RECORD_KINDS, on, timeZone: 'UTC' }),
        '2 decisions, open questions and dead ends from 1 chat in shop, gathered on Tue, Dec 8, 2026.\n\n'
        + '## How should payments retry?\n\n'
        + 'Claude Code · Tue, Dec 1, 2026 · [Open the chat](/?chat=4&hl=1)\n\n'
        + '**Dead end:**\n\n'
        + '> Retry forever.\n\n'
        + '**Note:** The queue backed up\n\n'
        + '**Decision:**\n\n'
        + '> Use a dead-letter topic.\n');
    assert.ok(!highlightsNoteText(items.slice(0, 1), { kind: 'dead_end', on, timeZone: 'UTC' }).includes('**Dead end'),
        'a note of dead ends only needs no label on each');
});

test('Dead ends: rose with a ✕, readable in both themes, marked from the bar or with X, chosen in its box', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /'<button type="button" class="hl-bar-btn" data-hl-add="dead_end" aria-keyshortcuts="X">'\s*\+ '<span class="hl-swatch kind-dead_end" aria-hidden="true"><\/span>Dead end<\/button>'/);
    // the highlight's own box offers every kind by its name: Highlight, Decision, Open question, Dead end
    assert.match(app, /\[\['', 'Highlight'\], \.\.\.HIGHLIGHT_KINDS\.map\(k => \[k, KIND_WORDS\[k\]\.name\]\)\]\.map\(/);
    assert.deepEqual(render.HIGHLIGHT_KINDS.map(k => render.kindName(k)), ['Decision', 'Open question', 'Dead end']);
    assert.match(app, /\{ keys: \['X'\], what: 'Mark the words you selected as a dead end: tried or ruled out' \}/);
    assert.match(app, /add\('Go to', 'Highlights', \{ go: \{ view: 'highlights', ws: '' \} \}, \{\s*words: 'marks marked passages decisions open questions dead ends',/);
    const STYLES = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(STYLES, /mark\.hl\.kind-dead_end\s*\{[^}]*background:\s*var\(--hl-dead-end\)/);
    assert.match(STYLES, /mark\.hl\.kind-dead_end\[tabindex\]::before\s*\{[^}]*content:\s*"✕";\s*content:\s*"✕" \/ "";/,
        'a sign, so not by colour alone, silent for screen readers');
    assert.equal((STYLES.match(/--hl-dead-end:\s*#[0-9a-f]{6};/g) ?? []).length, 2, 'the dark theme has its own');
    assert.match(STYLES, /\.hl-swatch\.kind-dead_end\s*\{[^}]*background:\s*var\(--hl-dead-end\)/);
    assert.match(STYLES, /\.card\.hl-card\.kind-dead_end\s*\{[^}]*border-left-color:\s*var\(--hl-dead-end-edge\)/);
    assert.match(STYLES, /\.kind-dead_end \.hl-kind-tag\s*\{[^}]*background:\s*var\(--hl-dead-end\)/);
    assert.match(STYLES, /\.hl-card\.kind-dead_end \.hl-quote\s*\{[^}]*background:\s*var\(--hl-dead-end-soft\)/);
    // every kind's words, sign and edge stand out in both themes
    for (const dark of [false, true]) {
        const colour = themeColours(dark);
        const low = [];
        for (const kind of ['decision', 'question', 'dead-end']) {
            for (const [fore, back, least] of [['--text', `--hl-${kind}`, 7], ['--text', `--hl-${kind}-soft`, 7],
                [`--hl-${kind}-edge`, `--hl-${kind}`, 4.5], [`--hl-${kind}-edge`, '--white', 3]]) {
                const ratio = contrast(colour(fore), colour(back));
                if (ratio < least) low.push(`${fore} on ${back}: ${ratio.toFixed(2)}:1`);
            }
        }
        assert.deepEqual(low, [], dark ? 'the dark theme' : 'the light theme');
    }
});

test('Dead ends: an empty list says how to mark them; the record names all three keys', () => {
    const { highlightsEmptyHtml, RECORD_KINDS } = render;
    const none = highlightsEmptyHtml({ kind: 'dead_end', inWorkspace: true });
    assert.match(none, /<h3>No dead ends in this workspace yet<\/h3>/);
    assert.match(none, /choose <b>Dead end<\/b>, or press <kbd>X<\/kbd>/);
    assert.match(none, /your AI tools can read them too/);
    assert.match(none, /data-suggest="any-kind">All highlights</);
    const record = highlightsEmptyHtml({ kind: RECORD_KINDS });
    assert.match(record, /<h3>No decisions, open questions or dead ends yet<\/h3>/);
    assert.match(record, /<b>Decision<\/b> \(<kbd>D<\/kbd>\)[\s\S]*<b>Open question<\/b> \(<kbd>O<\/kbd>\)[\s\S]*<b>Dead end<\/b> \(<kbd>X<\/kbd>\)/);
    assert.match(highlightsEmptyHtml({ q: 'kafka', kind: 'dead_end' }), /<h3>No dead ends match “kafka”<\/h3>/);
});

test('Dead ends: Continue carries them after the open questions, so the next AI does not try them again', () => {
    const { handoffText, marksKind, marksChoiceText, handoffCopiedText } = render;
    const dead = { id: 8, promptId: 9, kind: 'dead_end', field: 'response', quote: 'Retry forever.',
        note: 'The queue backed up', promptPreview: 'And dead letters?', promptCreatedAt: localIso(3, 14, 10),
        workspace: 'shop', source: 'claude-code-mcp', conversationTitle: 'Kafka retries' };
    const all = [dead, ...MARKS];
    assert.equal(marksKind([dead]), 'dead_end');
    assert.equal(marksKind([dead, MARKS[0]]), 'decision,dead_end');
    assert.equal(marksKind(all), 'decision,question,dead_end');
    assert.equal(marksKind([...all, { kind: null }]), '', 'with plain ones: highlights');
    const block = MARKED_BLOCK.replace('</open-question>\n</marked>', '</open-question>\n'
        + '<dead-end date="2026-12-03 14:10" asked="And dead letters?">\nRetry forever.\n<note>\nThe queue backed up\n'
        + '</note>\n</dead-end>\n</marked>');
    assert.equal(handoffText([], { marks: all }),
        'Here are the decisions, open questions and dead ends I marked in earlier chats with AI assistants, word for '
        + 'word: the decisions are settled, the open questions are still to settle, the dead ends were tried or ruled '
        + 'out, so don\'t suggest them again. Read them so you have the context.\n\n'
        + `${block}\n\nFirst, sum up in a few lines what was decided, what is still open and what was ruled out. Then `
        + 'wait for my next message.');
    assert.ok(handoffText([], { marks: [dead] }).startsWith('Here is a dead end I marked in an earlier chat with an AI '
        + 'assistant, word for word: it was tried or ruled out, so don\'t suggest it again. Read it so you have the '
        + 'context.\n\n'));
    const two = handoffText([], { marks: [dead, { ...dead, id: 10 }] });
    assert.ok(two.startsWith('Here are the dead ends I marked in an earlier chat with an AI assistant, word for word: '
        + 'they were tried or ruled out, so don\'t suggest them again.'), two);
    assert.ok(handoffText([], { marks: [dead] })
        .endsWith('\n\nFirst, sum up in a few lines what was ruled out. Then wait for my next message.'));
    assert.ok(handoffText(ASK_CHATS.slice(0, 1), { marks: [dead] })
        .includes('</context>\n\nI marked what was ruled out, word for word:\n\n<marked '));
    assert.ok(handoffText(ASK_CHATS.slice(0, 1), { marks: all }).includes('</context>\n\nI marked what was decided, '
        + 'what is still open and what was ruled out, word for word:\n\n<marked '));
    assert.equal(marksChoiceText(all, true), 'Add the 4 decisions, open questions and dead ends you marked in this '
        + 'conversation, also from questions left out');
    assert.equal(marksChoiceText([dead], false), 'Add the dead end you marked in this chat');
    assert.equal(handoffCopiedText(2, 'question', { count: 2, kind: 'decision,dead_end' }),
        'Copied 2 questions, with 2 decisions and dead ends, as one message: paste it into a new chat');
    // plain highlights still go last, after the dead ends
    const mixed = handoffText([], { marks: [{ ...dead, id: 9, kind: null, quote: 'Tabs.' }, dead, MARKS[0]] });
    assert.ok(mixed.indexOf('<decision ') < mixed.indexOf('<dead-end ')
        && mixed.indexOf('<dead-end ') < mixed.indexOf('<highlight '), mixed);
});

test('Hide from AI tools: the note over a hidden workspace and the messages, in plain words, escaped', () => {
    const { aiHiddenNoteHtml, aiHiddenToastText, aiShownToastText, workspaceSavedText, aiHiddenMark, AI_HIDDEN_WHAT } =
        render;
    const note = aiHiddenNoteHtml({ id: 7, name: 'health <1>' });
    assert.match(note, /<b>health &lt;1&gt;<\/b> is hidden from AI tools: the AI tools connected to PromptBackup can't find or read its chats and notes\./);
    assert.match(note, /Saving new chats to it still works\./);
    assert.match(note, /<button type="button" class="btn btn-outline btn-sm" data-show-workspace="7">Let AI tools read it<\/button>/);
    assert.doesNotMatch(note, /<1>/);
    assert.equal(aiHiddenToastText('health'), '"health" is hidden from AI tools: they can\'t find or read its chats and notes');
    assert.equal(aiShownToastText('health'), 'AI tools can read "health" again');
    // the workspace form says what it did, in one message
    assert.equal(workspaceSavedText({ isNew: true, name: 'health', hid: true }),
        'Workspace "health" created, hidden from AI tools');
    assert.equal(workspaceSavedText({ isNew: true, name: 'work' }), 'Workspace "work" created');
    assert.equal(workspaceSavedText({ name: 'health', hid: true }), aiHiddenToastText('health'));
    assert.equal(workspaceSavedText({ name: 'health', shown: true }), aiShownToastText('health'));
    assert.equal(workspaceSavedText({ name: 'work' }), 'Workspace saved');
    // what the switch does, said where it is chosen: which tools, what they can't do, and what still works
    assert.match(AI_HIDDEN_WHAT, /^Claude Code, GitHub Copilot and any other AI tool connected to PromptBackup can't find or read its chats and notes\./);
    assert.match(AI_HIDDEN_WHAT, /Saving new chats to it still works, and here you see everything as before\.$/);
    // the sidebar's mark: a sign, and the same words for a screen reader
    const mark = aiHiddenMark();
    assert.match(mark, /^<span class="ai-hidden-mark" title="Hidden from AI tools"><svg class="icon ai-hidden-icon"[^>]*aria-hidden="true">/);
    assert.match(mark, /<span class="sr-only">, hidden from AI tools<\/span><\/span>$/);
});

test('Hide from AI tools: Quick actions say which workspaces are hidden, and hide or show the one on screen', () => {
    const { finderEntries } = render;
    const screen = { view: 'prompts', starred: false, filtersOn: false, year: 2026, today: '2026-12-09', chats: 3,
        secrets: 0, trash: 0, remindersDue: 0, savedSearches: [], templates: [], sources: [], models: [], tags: [],
        windowTitle: '', windowActions: [], workspaceId: 2,
        workspaces: [{ id: 1, name: 'work', promptCount: 2, noteCount: 0, archivedAt: null, aiHiddenAt: null },
            { id: 2, name: 'health', promptCount: 1, noteCount: 0, archivedAt: null, aiHiddenAt: '2026-12-09T01:00:00Z' },
            { id: 3, name: 'old', promptCount: 4, noteCount: 0, archivedAt: '2026-12-08T05:00:00Z',
                aiHiddenAt: '2026-12-09T01:00:00Z' }] };
    const all = finderEntries(screen);
    const health = all.find(e => e.group === 'Workspaces' && e.label === 'health');
    assert.equal(health.hint, 'hidden from AI tools · 1 chat');
    assert.match(health.words, /\bprivate\b/);
    assert.equal(all.find(e => e.group === 'Workspaces' && e.label === 'old').hint,
        'archived · hidden from AI tools · 4 chats');
    assert.equal(all.find(e => e.group === 'Workspaces' && e.label === 'work').hint, '2 chats');
    const show = all.find(e => e.label === 'Let AI tools read "health"');
    assert.deepEqual(show.action, { aiHidden: 2, on: false });
    assert.match(show.words, /\bunhide\b/);
    const hide = finderEntries({ ...screen, workspaceId: 1 }).find(e => e.label === 'Hide "work" from AI tools');
    assert.deepEqual(hide.action, { aiHidden: 1, on: true });
    assert.match(hide.words, /\bprivate\b/);
    assert.match(hide.words, /\bclaude\b/);
    assert.equal(hide.icon, 'aiHidden');
    assert.equal(finderEntries({ ...screen, workspaceId: null }).filter(e => e.action.aiHidden !== undefined).length, 0,
        'every workspace on screen: none to hide');
    assert.equal(finderEntries({ ...screen, view: 'trash' }).filter(e => e.action.aiHidden !== undefined).length, 0,
        'only where a workspace is on screen');
});

test('Hide from AI tools: wired up: the sidebar\'s mark, the note and its button, the workspace form, Quick actions', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(app, /hideWorkspaceFromAi: id => request\('PUT', `\/api\/workspaces\/\$\{id\}\/ai-hidden`\)/);
    assert.match(app, /showWorkspaceToAi: id => request\('DELETE', `\/api\/workspaces\/\$\{id\}\/ai-hidden`\)/);
    // the sidebar: the mark after the name of a hidden workspace, and its name's tooltip says so too
    assert.match(app, /sub = false, addNotebook = false, icon = null, editLabel = 'Rename', archive = null, aiHidden = false,\s*color = '', room = false, unpin = false, order = null \}\)/);
    assert.match(app, /<span class="name" title="\$\{escapeHtml\(title\)\}">\$\{escapeHtml\(name\)\}<\/span>\$\{aiHidden \? aiHiddenMark\(\) : ''\}`/);
    assert.match(app, /archive: isArchived \? 'restore' : 'archive', sub: isArchived, editLabel: 'Edit',\s*aiHidden: Boolean\(w\.aiHiddenAt\), color: w\.color, room: colored,/);
    assert.match(app, /\$\{isArchived \? ' \(archived\)' : ''\}\$\{w\.aiHiddenAt \? ' \(hidden from AI tools\)' : ''\}`/);
    // the note over the list of a hidden workspace, and its button
    assert.match(html, /<div class="archived-note ai-hidden-note" id="ai-hidden-note" role="status" hidden><\/div>/);
    assert.match(app, /aiHiddenNote: \$\('#ai-hidden-note'\)/, 'the page knows the note');
    assert.match(app, /renderArchivedNote\(\);\s+renderAiHiddenNote\(\);/);
    assert.match(app, /const ws = state\.workspaceId \? state\.workspaces\.find\(w => w\.id === state\.workspaceId && w\.aiHiddenAt\) : null;/);
    assert.match(app, /el\.aiHiddenNote\.addEventListener\('click', e => \{\s+const id = Number\(e\.target\.closest\('\[data-show-workspace\]'\)\?\.dataset\.showWorkspace\);\s+if \(id\) setAiHidden\(state\.workspaces\.find\(w => w\.id === id\), false\);/,
        'its button lets AI tools read the workspace again');
    // hiding asks nothing and can be undone; the keys go to the workspace in the sidebar
    const start = app.indexOf('async function setAiHidden(');
    assert.ok(start > 0);
    const set = app.slice(start, app.indexOf('\n}\n', start));
    assert.match(set, /await \(on \? api\.hideWorkspaceFromAi\(ws\.id\) : api\.showWorkspaceToAi\(ws\.id\)\);\s+await refreshWorkspaces\(\);/);
    assert.match(set, /if \(on\) undoToast\(aiHiddenToastText\(ws\.name\), \(\) => setAiHidden\(ws, false\)\);\s+else toast\(aiShownToastText\(ws\.name\)\);/);
    assert.match(set, /el\.workspaceList\.querySelector\(`\.side-item\[data-ws="\$\{ws\.id\}"\]`\)\?\.focus\(\);/);
    assert.match(app, /if \(a\.aiHidden !== undefined\) return setAiHidden\(state\.workspaces\.find\(w => w\.id === a\.aiHidden\), a\.on\);/,
        'Quick actions hide and show');
    // the workspace form: the switch with what it does, read with it by a screen reader
    const form = app.slice(app.indexOf('function openWorkspaceForm('), app.indexOf('async function deleteWorkspace('));
    assert.match(form, /<label class="check-label"><input type="checkbox" name="ai-hidden"\$\{ws\?\.aiHiddenAt \? ' checked' : ''\}\s+aria-describedby="ai-hidden-what"> Hide from AI tools<\/label>/);
    assert.match(form, /<p class="muted small ai-hidden-what" id="ai-hidden-what">\$\{AI_HIDDEN_WHAT\}<\/p>/);
    assert.match(form, /const hide = hiding\.querySelector\('input'\);/);
    assert.match(form, /const hid = hide\.checked && !ws\?\.aiHiddenAt;\s+const shown = !hide\.checked && Boolean\(ws\?\.aiHiddenAt\);/);
    assert.match(form, /if \(hid\) await api\.hideWorkspaceFromAi\(saved\.id\);\s+if \(shown\) await api\.showWorkspaceToAi\(saved\.id\);/);
    assert.match(form, /toast\(workspaceSavedText\(\{ isNew: !ws, name: saved\.name, hid, shown \}\)\);/);
    assert.match(form, /await refreshAll\(\);\s+\/\/ the sidebar was drawn anew: the keys go to the workspace saved, not to the page\s+el\.workspaceList\.querySelector\(`\.side-item\[data-ws="\$\{saved\.id\}"\]`\)\?\.focus\(\);/,
        'found in the browser: after Save the keys fell to <body> (the button that opened the form was drawn anew)');
    assert.match(form, /title: ws \? 'Edit workspace' : 'New workspace',/);
    assert.match(form, /body: \[formRow\('Name', name\), formRow\('Description', description\), formRow\('Path', pathField\), coloring,\s*hiding\],/);
    assert.match(css, /\.ai-hidden-mark \{[^}]*color: var\(--teal-700\)/, 'a quiet sign in the app\'s teal');
    // found in the browser: at the row's end it stood among Archive, Edit and Delete, like one more button
    assert.match(css, /\.side-item \.name:has\(\+ \.ai-hidden-mark\) \{ flex: 0 1 auto; \}/,
        'the name keeps only its own width, so the sign follows it (a long name still ends in "…")');
    assert.match(css, /\.ai-hidden-mark \{[^}]*margin-right: auto/, 'and the buttons and the count stay at the end');
    assert.match(css, /\.side-item\.active \.ai-hidden-mark \{[^}]*color: inherit/, 'on the teal fill: the fill\'s words colour');
    assert.match(css, /\.ai-hidden-what \{[^}]*margin: 4px 0 0 22px/, 'the words under the switch line up with its label');
});

const { aiReaderName, aiReadWhat, aiReadGiven, aiReadsStats, aiReadDays, aiReadHtml, aiReadsEmptyHtml, aiReadsClearText,
    AI_READ_SHOWN, aiReadMarks } = render;

test('Read by AI tools: who read, by the name the AI tool gives, or as an AI tool', () => {
    assert.equal(aiReaderName({ client: 'Claude Code', userAgent: 'claude-cli/2.1.331 (external, cli)' }), 'Claude Code');
    assert.equal(aiReaderName({ client: null, userAgent: 'node' }), 'An AI tool (node)');
    assert.equal(aiReaderName({ client: null, userAgent: 'Java-http-client/21.0.11' }), 'An AI tool (Java-http-client)');
    assert.equal(aiReaderName({ client: null, userAgent: 'python-httpx/0.28.1 (extra)' }), 'An AI tool (python-httpx)');
    assert.equal(aiReaderName({ client: null, userAgent: null }), 'An AI tool');
    assert.equal(aiReaderName({ client: null, userAgent: '   ' }), 'An AI tool');
});

test('Read by AI tools: what each tool asked, in plain words', () => {
    const what = (tool, asked = {}) => aiReadWhat({ tool, asked });
    assert.equal(what('search_prompts', { query: 'kafka retry', workspace: 'shop-api' }),
        'searched your chats for “kafka retry” in shop-api');
    assert.equal(what('search_prompts', { query: '', starred: true }), 'looked through your starred chats');
    assert.equal(what('search_prompts', { query: 'a\n   b' }), 'searched your chats for “a b”', 'on one line');
    assert.equal(what('search_code', { query: 'docker run', language: 'shell' }),
        'searched the shell code in your answers for “docker run”');
    assert.equal(what('search_code'), 'looked through the code in your answers');
    assert.equal(what('search_highlights', { kind: 'decision,question,dead_end', workspace: 'shop-api' }),
        'read your decisions, open questions and dead ends in shop-api');
    assert.equal(what('search_highlights', { query: 'retry' }), 'searched your highlights for “retry”');
    assert.equal(what('search_highlights', { kind: 'dead_end' }), 'read your dead ends');
    assert.equal(what('search_highlights', { kind: 'nonsense' }), 'read your highlights', 'a kind it does not know');
    assert.equal(what('search_notes', { query: 'runbook', workspace: 'shop-api', notebook: 'Ops' }),
        'searched your notes for “runbook” in shop-api › Ops');
    assert.equal(what('search_notes'), 'looked at your newest notes');
    assert.equal(what('list_conversations', { workspace: 'shop-api' }), 'listed your conversations in shop-api');
    assert.equal(what('list_conversations', { query: 'kafka' }), 'looked for conversations about “kafka”');
    assert.equal(what('get_prompt', { id: 3 }), 'read a chat');
    assert.equal(what('get_conversation', { id: 3, from: -5 }), 'read a conversation');
    assert.equal(what('get_note', { id: 9 }), 'read a note');
    assert.equal(what('list_workspaces'), 'listed your workspaces');
    assert.equal(what('list_notebooks', { workspace: 'shop-api' }), 'listed your notebooks in shop-api');
    assert.equal(what('list_notebooks'), 'listed your notebooks');
    assert.equal(what('a_future_tool'), 'used a_future_tool');
    assert.equal(aiReadWhat({ tool: 'search_prompts' }), 'looked through your chats', 'nothing asked at all');
});

test('Read by AI tools: what each tool was given', () => {
    const given = (tool, found, n) => aiReadGiven({ tool, found, given: n });
    assert.equal(given('search_prompts', 37, 10), 'Given 10 of 37 chats: a few lines of each');
    assert.equal(given('search_prompts', 2, 2), 'Given 2 chats: a few lines of each');
    assert.equal(given('search_prompts', 1, 1), 'Given 1 chat: a few lines of it');
    assert.equal(given('search_prompts', 1200, 200), 'Given 200 of 1,200 chats: a few lines of each');
    assert.equal(given('search_prompts', 0, 0), 'Nothing found');
    assert.equal(given('search_code', 5, 2), 'Given code from 2 chats');
    assert.equal(given('search_code', 1, 1), 'Given code from 1 chat');
    assert.equal(given('search_highlights', 4, 2), 'Given marked passages from 2 chats');
    assert.equal(given('search_notes', 1, 1), 'Given 1 note: a few lines of it');
    assert.equal(given('search_notes', 8, 3), 'Given 3 of 8 notes: a few lines of each');
    assert.equal(given('list_conversations', 12, 10), 'Given 10 of 12 conversations: their names and first questions');
    assert.equal(given('list_conversations', 0, 0), 'Nothing found');
    assert.equal(given('get_prompt', 1, 1), 'Given the whole chat: its question and its answer');
    assert.equal(given('get_conversation', 9, 9), 'Given all 9 questions with their answers');
    assert.equal(given('get_conversation', 40, 5), 'Given 5 of its 40 questions with their answers');
    assert.equal(given('get_conversation', 1, 1), 'Given its question and its answer');
    assert.equal(given('get_note', 1, 1), 'Given the whole note');
    assert.equal(given('list_workspaces', 6, 0), 'Given the names of 6 workspaces and how many chats and notes each holds');
    assert.equal(given('list_workspaces', 1, 0), 'Given the name of 1 workspace and how many chats and notes it holds');
    assert.equal(given('list_workspaces', 0, 0), 'Nothing found');
    assert.equal(given('list_notebooks', 3, 0), 'Given the names of 3 notebooks and how many notes each holds');
    assert.equal(given('list_notebooks', 1, 0), 'Given the name of 1 notebook and how many notes it holds');
});

test('Read by AI tools: what you marked in what it was given went along, said by kind', () => {
    assert.equal(aiReadMarks({ marks: {} }), '', 'nothing marked: nothing to say');
    assert.equal(aiReadMarks({}), '');
    assert.equal(aiReadMarks({ marks: { dead_end: 1 } }), 'With what you marked: 1 dead end');
    assert.equal(aiReadMarks({ marks: { highlight: 2, dead_end: 1, decision: 3 } }),
        'With what you marked: 3 decisions, 1 dead end and 2 highlights', 'in the order the page names the kinds');
    assert.equal(aiReadMarks({ marks: { question: 1, decision: 1 } }),
        'With what you marked: 1 decision and 1 open question');
    assert.equal(aiReadMarks({ marks: { highlight: 1 } }), 'With what you marked: 1 highlight');
    assert.equal(aiReadMarks({ marks: { todo: 4, decision: 0 } }), '', 'a kind the page doesn\'t know, or none: unsaid');
    assert.equal(aiReadMarks({ marks: { decision: 1200 } }), 'With what you marked: 1,200 decisions');

    const read = { id: 3, readAt: '2026-12-09T04:40:00Z', tool: 'get_prompt', client: 'Claude Code', userAgent: 'claude',
        asked: { id: 5 }, found: 1, given: 1, gone: 0, notes: [],
        chats: [{ id: 5, workspace: 'shop-api', title: null, question: 'How should payments retry?' }],
        marks: { dead_end: 1, decision: 1 } };
    assert.match(aiReadHtml(read, 'UTC'), /<p class="ai-read-given">Given the whole chat: its question and its answer<\/p><p class="ai-read-marks">With what you marked: 1 decision and 1 dead end<\/p><ul class="ai-read-items">/,
        'under what it was given, over the chats to open');
    assert.ok(!aiReadHtml({ ...read, marks: {} }, 'UTC').includes('ai-read-marks'), 'none went along: no line');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(css, /\.ai-read-given, \.ai-read-marks, \.ai-read-gone \{ margin: 2px 0 0 76px;/, 'lined up with the rest');
    assert.match(css, /\.ai-read-given, \.ai-read-marks, \.ai-read-gone, \.ai-read-items, \.ai-read-more \{ margin-left: 0; \}/);
});

test('Read by AI tools: the count over the list', () => {
    assert.equal(aiReadsStats(14, '', 30), '14 reads by AI tools in the last 30 days');
    assert.equal(aiReadsStats(1, '', 30), '1 read by AI tools in the last 30 days');
    assert.equal(aiReadsStats(0, '', 30), 'Nothing read by AI tools in the last 30 days');
    assert.equal(aiReadsStats(3, 'kafka', 30), '3 reads for “kafka”');
    assert.equal(aiReadsStats(0, 'kafka', 30), '0 reads for “kafka”');
});

test('Read by AI tools: the list goes by day in this PC\'s time zone, today and yesterday by name', () => {
    const items = [
        { id: 4, readAt: '2026-12-09T04:40:00Z' }, // 10:10 in India, December 9
        { id: 3, readAt: '2026-12-08T20:00:00Z' }, // 01:30 in India, already December 9
        { id: 2, readAt: '2026-12-08T10:00:00Z' },
        { id: 1, readAt: '2026-12-01T10:00:00Z' },
    ];
    const days = aiReadDays(items, '2026-12-09', 'Asia/Kolkata');
    assert.deepEqual(days.map(d => [d.key, d.label, d.items.map(i => i.id)]), [
        ['2026-12-09', 'Today', [4, 3]], ['2026-12-08', 'Yesterday', [2]],
        ['2026-12-01', 'Tuesday, December 1, 2026', [1]]]);
    assert.deepEqual(aiReadDays([], '2026-12-09', 'UTC'), []);
});

test('Read by AI tools: a read is a line; its chats open from it, the first few shown; what it asked stays text', () => {
    const read = {
        id: 7, readAt: '2026-12-09T04:40:00Z', tool: 'search_prompts', client: 'Claude Code',
        userAgent: 'claude-cli/2.1.331', asked: { query: '<img src=x onerror=alert(1)>', workspace: 'shop-api' },
        found: 5, given: 5, gone: 1, notes: [],
        chats: [{ id: 1, workspace: 'shop-api', title: 'Payment <b>retries</b>', question: 'How do I retry?' },
            { id: 2, workspace: 'shop-api', title: null, question: 'Is kafka\nordering per key?' },
            { id: 3, workspace: 'blog', title: null, question: '' },
            { id: 4, workspace: 'blog', title: 'Docker', question: 'How <i>now</i>?' }],
    };
    const html = aiReadHtml(read, 'Asia/Kolkata');
    assert.match(html, /^<li class="ai-read" data-read="7">/);
    assert.match(html, /<time class="ai-read-time" datetime="2026-12-09T04:40:00Z">10:10 AM<\/time>/);
    assert.match(html, /<b>Claude Code<\/b> searched your chats for “&lt;img src=x onerror=alert\(1\)&gt;” in shop-api/);
    assert.ok(!html.includes('<img'), 'what the AI tool asked is text, never markup');
    assert.match(html, /<p class="ai-read-given">Given 5 chats: a few lines of each<\/p>/);
    // found in the browser: two chats of one conversation both read "Payment retries"; a chat is its question (what
    // the AI tool saw), its conversation's name beside the workspace
    assert.match(html, /<button type="button" class="link-btn ai-read-open" data-act="ai-open" data-open="chat" data-id="1">How do I retry\?<\/button> <span class="ai-read-where">Payment &lt;b&gt;retries&lt;\/b&gt; · shop-api<\/span>/);
    assert.match(html, /data-id="2">Is kafka ordering per key\?<\/button> <span class="ai-read-where">shop-api<\/span>/,
        'its question on one line; no conversation name: the workspace alone');
    assert.match(html, /data-id="3">Untitled question<\/button>/);
    assert.match(html, /data-id="4">How &lt;i&gt;now&lt;\/i&gt;\?<\/button> <span class="ai-read-where">Docker · blog<\/span>/,
        'a question is text too');
    assert.equal(AI_READ_SHOWN, 3);
    assert.equal((html.match(/<li class="ai-read-item"/g) ?? []).length, 4);
    assert.equal((html.match(/<li class="ai-read-item" hidden>/g) ?? []).length, 1, 'past the first three: hidden');
    assert.match(html, /<button type="button" class="link-btn ai-read-more" data-act="ai-more" aria-expanded="false" data-all="Show all 4 chats">Show all 4 chats<\/button>/);
    assert.match(html, /<p class="ai-read-gone">1 of them was deleted since<\/p>/);
    const two = aiReadHtml({ ...read, gone: 2, chats: read.chats.slice(0, 2) }, 'UTC');
    assert.ok(!two.includes('ai-read-more'), 'three or fewer: no Show all');
    assert.match(two, /2 of them were deleted since/);
});

test('Read by AI tools: a note opens as a note, a conversation on one page, a list of names has nothing to open', () => {
    const base = { readAt: '2026-12-09T04:40:00Z', client: null, userAgent: 'node', gone: 0, chats: [], notes: [] };
    const note = aiReadHtml({ ...base, id: 8, tool: 'get_note', asked: { id: 9 }, found: 1, given: 1,
        notes: [{ id: 9, workspace: 'shop-api', notebook: 'Ops', title: 'kafka runbook' }] }, 'UTC');
    assert.match(note, /<b>An AI tool \(node\)<\/b> read a note/);
    assert.match(note, /data-act="ai-open" data-open="note" data-id="9">kafka runbook<\/button> <span class="ai-read-where">shop-api › Ops<\/span>/);
    const chats = [{ id: 1, workspace: 'shop-api', title: 'Payment retries', question: 'How?' },
        { id: 2, workspace: 'shop-api', title: 'Payment retries', question: 'And?' }];
    const conversation = aiReadHtml({ ...base, id: 9, tool: 'get_conversation', asked: { id: 2 }, found: 2, given: 2,
        chats }, 'UTC');
    assert.equal((conversation.match(/<li class="ai-read-item"/g) ?? []).length, 1, 'one conversation: one entry');
    assert.match(conversation, /data-act="ai-open" data-open="conversation" data-id="1">Payment retries<\/button>/);
    assert.match(conversation, /Given all 2 questions with their answers/);
    const listed = aiReadHtml({ ...base, id: 10, tool: 'list_conversations', asked: {}, found: 2, given: 2,
        chats: [chats[0], { id: 5, workspace: 'blog', title: null, question: 'Docker?' }] }, 'UTC');
    assert.match(listed, /data-open="conversation" data-id="1"/);
    assert.match(listed, /data-open="conversation" data-id="5">Docker\?<\/button>/);
    const workspaces = aiReadHtml({ ...base, id: 11, tool: 'list_workspaces', asked: {}, found: 2, given: 0 }, 'UTC');
    assert.ok(!workspaces.includes('ai-read-items'), 'given no chat or note: no list under it');
    assert.match(workspaces, /Given the names of 2 workspaces/);
});

test('Read by AI tools: the empty list says what comes here, where it stays, and how to keep a workspace out of reach', () => {
    const none = aiReadsEmptyHtml('', 30);
    assert.match(none, /<h3>Nothing read yet<\/h3>/);
    assert.match(none, /When an AI tool connected to PromptBackup, such as Claude Code or GitHub Copilot, searches or reads your chats and notes/);
    assert.match(none, /stays on this computer and keeps 30 days/);
    assert.match(none, /hide it from AI tools/);
    const found = aiReadsEmptyHtml('<x>', 30);
    assert.match(found, /<h3>No reads match “&lt;x&gt;”<\/h3>/);
    assert.match(found, /Every word must be in what the AI tool asked or in its name, in any case\./);
});

test('Read by AI tools: clearing asks first, says what stays, and that a search does not narrow it', () => {
    assert.equal(aiReadsClearText(14, ''), 'Clear the list of what AI tools read (14 reads)? Your chats and notes '
        + 'stay as they are; the list starts again with the next read.');
    assert.equal(aiReadsClearText(1, 'kafka'), 'Clear the whole list of what AI tools read (1 read), not only what '
        + 'was found for “kafka”? Your chats and notes stay as they are; the list starts again with the next read.');
});

test('Read by AI tools: a view of its own, in the sidebar once there is something, in Quick actions, refreshed', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(app, /aiReads: params => request\('GET', `\/api\/ai-reads\?\$\{query\(params\)\}`\),/);
    assert.match(app, /aiReadSummary: \(\) => request\('GET', '\/api\/ai-reads\/summary'\),/);
    assert.match(app, /clearAiReads: \(\) => request\('DELETE', '\/api\/ai-reads'\),/);
    // a view like Suggestions: words only, no filters, nothing to select, one place for every workspace
    assert.match(app, /const LIST_VIEWS = \['highlights', 'trash', 'conversations', 'reminders', 'suggestions', 'ai-reads',\s*'checklists'\];/);
    assert.equal((app.match(/LIST_VIEWS\.includes\(/g) ?? []).length, 6, 'the address and its words, the controls, '
        + 'the filters\' choices, whether filters are on and the sidebar\'s targets all know it');
    assert.match(app, /PLACEHOLDER = \{[^}]*'ai-reads': 'Find a read by what the AI tool asked or its name…  e\.g\.  kafka',/s);
    assert.match(app, /\} else if \(state\.view === 'ai-reads'\) \{\s+params = \{ q: state\.q, page: state\.page, size: PAGE_SIZE \};/);
    assert.match(app, /: state\.view === 'ai-reads' \? await api\.aiReads\(params\)/);
    assert.match(app, /if \(state\.view === 'ai-reads'\) return renderAiReads\(\);/);
    assert.match(app, /if \(state\.view === 'ai-reads'\) return onAiReadsClick\(event\);/);
    // the sidebar shows it once an AI tool read something, and while it is on screen
    assert.match(app, /\.\.\.\(state\.aiReads\?\.count > 0 \|\| state\.view === 'ai-reads' \? \[sideItem\(\{ name: 'Read by AI tools',/);
    assert.match(app, /api\.suggestionSummary\(\)\.catch\(\(\) => state\.suggestions\),\s+api\.aiReadSummary\(\)\.catch\(\(\) => state\.aiReads\), api\.pinnedConversations\(\)\.catch\(\(\) => state\.pinned\),\s+api\.checklistSummary\(\)\.catch\(\(\) => state\.checklists\)\]\);/);
    assert.match(app, /add\('Go to', 'Read by AI tools', \{ go: \{ view: 'ai-reads', ws: '' \} \}/);
    assert.match(app, /if \(state\.aiReads\) refreshAiReads\(\);/, 'back in the window: new reads show');
    // each entry opens what it is: a note as a note, a conversation on one page, a chat in its popup
    const click = app.slice(app.indexOf('function onAiReadsClick('), app.indexOf('\n}\n', app.indexOf('function onAiReadsClick(')));
    assert.match(click, /if \(act\.dataset\.open === 'note'\) return openNote\(id\);\s+if \(act\.dataset\.open === 'conversation'\) return openReader\(id\);\s+return openPrompt\(id\);/);
    assert.match(click, /\.forEach\(\(li, i\) => \{ li\.hidden = !open && i >= AI_READ_SHOWN; \}\);\s+act\.setAttribute\('aria-expanded', String\(open\)\);\s+act\.textContent = open \? 'Show fewer' : act\.dataset\.all;/,
        'Show all and Show fewer, said to a screen reader');
    // the list is cleared only after asking; then the keys go to the search box
    const clear = app.slice(app.indexOf('async function clearAiReads('), app.indexOf('\n}\n', app.indexOf('async function clearAiReads(')));
    assert.match(clear, /if \(!await confirmDialog\(aiReadsClearText\(/);
    assert.match(clear, /el\.q\.focus\(\);/);
    assert.match(css, /\.ai-read \{[^}]*border-left: 4px solid var\(--teal-700\)/, 'the app\'s teal edge, like Suggestions');
    assert.match(css, /\.ai-read-item\[hidden\] \{ display: none; \}/);
    // found in the browser: the app's soft ring around a focused button hardly shows on the white card
    assert.match(css, /\.ai-read-open:focus-visible, \.ai-read-more:focus-visible \{\s+box-shadow: none; outline: 2px solid var\(--teal-700\); outline-offset: 1px;/);
});

// No longer holds: a decision replaced or reversed, an open question answered, a dead end worth trying again
/** The source of one function of app.js, up to its own closing brace (app.js has CRLF lines). */
function functionSource(app, head) {
    const start = app.indexOf(head);
    assert.ok(start >= 0, head);
    return app.slice(start, start + app.slice(start).search(/\r?\n\}\r?\n/));
}
test('No longer holds: an open question is answered, a decision or a dead end no longer holds, in plain words', () => {
    const { outdatedWords, outdatedText, stillHolds } = render;
    assert.equal(outdatedWords('decision').label, 'No longer holds');
    assert.equal(outdatedWords('question').label, 'Answered');
    assert.equal(outdatedWords('dead_end').label, 'No longer holds');
    assert.equal(outdatedWords(null), null, 'a plain highlight has nothing to stop holding');
    assert.equal(outdatedText('decision', true), 'Marked as no longer holding');
    assert.equal(outdatedText('question', true), 'Marked as answered');
    assert.equal(outdatedText('dead_end', true), 'Marked as no longer holding');
    assert.equal(outdatedText('decision', false), 'The decision holds again');
    assert.equal(outdatedText('question', false), 'The question is open again');
    assert.equal(outdatedText('dead_end', false), 'The dead end holds again');
    assert.equal(stillHolds({ kind: 'decision', outdatedAt: null }), true);
    assert.equal(stillHolds({ kind: 'decision', outdatedAt: '2026-12-09T09:00:00Z' }), false);
    assert.equal(stillHolds({ kind: null }), true);
});

test('No longer holds: painted faded, its sign struck through, and said to screen readers', () => {
    const { highlightRanges, describeMark } = render;
    const ranges = highlightRanges('Go with Postgres 17. Is a replica needed? Keep it.', [
        { id: 1, quote: 'Go with Postgres 17.', prefix: '', suffix: ' Is', position: 0, note: null, kind: 'decision',
            outdatedAt: '2026-12-09T09:00:00Z' },
        { id: 2, quote: 'Is a replica needed?', prefix: '17. ', suffix: '', position: 21, note: null, kind: 'question',
            outdatedAt: null },
        { id: 3, quote: 'Keep it.', prefix: '? ', suffix: '', position: 42, note: null, kind: null,
            outdatedAt: '2026-12-09T09:00:00Z' },
    ]);
    assert.deepEqual(ranges.map(r => [r.id, r.outdated]), [[1, true], [2, false], [3, false]]);
    const said = {};
    const mark = { setAttribute: (name, value) => { said[name] = value; } };
    describeMark(mark, null, 'decision', true);
    assert.equal(said['aria-description'], 'Decision, no longer holds. Press Enter to add a note, mark it as an open '
        + 'question, a dead end or a plain highlight, or remove it.');
    describeMark(mark, 'Use the replica', 'question', true);
    assert.equal(said['aria-description'], 'Open question, answered, with a note: Use the replica');
    describeMark(mark, null, 'question', false);
    assert.equal(said['aria-description'], 'Open question. Press Enter to add a note, mark it as a decision, a dead '
        + 'end or a plain highlight, or remove it.');
    describeMark(mark, null, null, true);
    assert.match(said['aria-description'], /^Highlight\. /);
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /if \(r\.outdated\) mark\.classList\.add\('outdated'\);/);
    assert.match(app, /describeMark\(mark, r\.note, r\.kind, r\.outdated\);/);
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(css, /mark\.hl\.outdated\s*\{[^}]*background:\s*var\(--hl-outdated\)/);
    assert.match(css, /mark\.hl\.outdated\[tabindex\]::before\s*\{[^}]*text-decoration:\s*line-through/,
        'not by colour alone');
    assert.equal((css.match(/--hl-outdated:\s*#[0-9a-f]{6};/g) ?? []).length, 2, 'the dark theme has its own');
    for (const dark of [false, true]) {
        const colour = themeColours(dark);
        const theme = dark ? 'dark' : 'light';
        assert.ok(contrast(colour('--text'), colour('--hl-outdated')) >= 4.5, `${theme}: the words on it`);
        assert.ok(contrast(colour('--text'), colour('--hl-outdated-soft')) >= 4.5, `${theme}: the words quoted`);
        assert.ok(contrast(colour('--hl-outdated-edge'), colour('--hl-outdated')) >= 3, `${theme}: the sign on it`);
        assert.ok(contrast(colour('--hl-outdated-edge'), colour('--white')) >= 3, `${theme}: the card's edge`);
    }
});

test('No longer holds: a box to tick in the highlight\'s own box and on each card of the Highlights list', () => {
    const { highlightCardHtml } = render;
    const item = { id: 7, promptId: 4, field: 'response', quote: 'Use Redis <for> the queue.', note: null,
        kind: 'decision', outdatedAt: '2026-12-09T09:00:00Z', createdAt: '2026-12-01T09:00:00Z', workspace: 'shop',
        promptPreview: 'Which queue?', model: 'gpt-5.1' };
    const ended = highlightCardHtml(item);
    assert.match(ended, /<span class="hl-kind-tag">Decision<\/span>\s*<span class="hl-ended-tag">No longer holds<\/span>/);
    // a box, not a button named like a state: "No longer holds" on a decision that holds would read as a fact
    assert.match(ended, /<label class="hl-kind-choice hl-ended-check"><input type="checkbox" data-act="outdated-hl"\s+aria-describedby="hl-from-7" checked>No longer holds<\/label>/);
    assert.match(ended, /class="card-meta">highlighted [^<]* · no longer holds since [^<]* · in the answer · gpt-5\.1</);
    assert.match(ended, /Use Redis &lt;for&gt; the queue\./);
    const open = highlightCardHtml({ ...item, kind: 'question', outdatedAt: null });
    assert.doesNotMatch(open, /hl-ended-tag/);
    assert.match(open, /<input type="checkbox" data-act="outdated-hl"\s+aria-describedby="hl-from-7">Answered<\/label>/);
    assert.match(highlightCardHtml({ ...item, kind: 'question' }), /<span class="hl-ended-tag">Answered<\/span>/);
    assert.match(highlightCardHtml({ ...item, kind: 'question' }), / · answered [^<]* · in the answer/);
    const plain = highlightCardHtml({ ...item, kind: null });
    assert.doesNotMatch(plain, /hl-ended|holds/, 'a plain highlight has nothing to stop holding');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /markHighlightOutdated: \(id, outdated\) => request\('PUT', `\/api\/highlights\/\$\{id\}\/outdated`, \{ outdated \}\),/);
    assert.match(app, /card\.innerHTML = highlightCardHtml\(h\);/);
    assert.match(app, /if \(h\.kind && h\.outdatedAt\) card\.classList\.add\('outdated'\);/);
    assert.match(app, /if \(act === 'outdated-hl'\) toggleOutdatedCard\(item, card\);/);
    // changed in place, where it is, the keys staying on its box
    const toggle = functionSource(app, 'async function toggleOutdatedCard(');
    assert.match(toggle, /const outdated = !item\.outdatedAt;/, 'ticked again, it holds again');
    assert.match(toggle, /saved = await api\.markHighlightOutdated\(item\.id, outdated\);/);
    assert.match(toggle, /if \(box\) box\.checked = !outdated; \/\/ as it still is/, 'a change that failed shows so');
    assert.match(toggle, /card\.replaceWith\(fresh\);\s+fresh\.querySelector\('\[data-act="outdated-hl"\]'\)\?\.focus\(\);/);
    assert.match(toggle, /toast\(outdatedText\(item\.kind, outdated\)\);/);
    // in the open chat: a checkbox under "Mark as", only for a decision, open question or dead end, saved at once
    assert.match(app, /<label class="hl-kind-choice hl-ended-choice"\$\{h\.kind \? '' : ' hidden'\}><input type="checkbox"\s+name="hl-outdated"\$\{h\.outdatedAt \? ' checked' : ''\}>/);
    assert.match(app, /if \(e\.target\.name === 'hl-outdated'\) setHighlightOutdated\(chat, h, e\.target\.checked\);/);
    const set = functionSource(app, 'async function setHighlightOutdated(');
    assert.match(set, /saved = await api\.markHighlightOutdated\(h\.id, outdated\);/);
    assert.match(set, /marksOf\(h\.id\)\.forEach\(m => m\.classList\.toggle\('outdated', Boolean\(saved\.outdatedAt\)\)\);/);
    assert.match(set, /if \(box\) box\.checked = Boolean\(h\.outdatedAt\); \/\/ as it still is/);
    // another kind starts the mark afresh: the box follows what the server says
    const kind = functionSource(app, 'async function setHighlightKind(');
    assert.match(kind, /h\.outdatedAt = saved\.outdatedAt;/);
    assert.match(kind, /syncEndedChoice\(saved\);/);
    const sync = functionSource(app, 'function syncEndedChoice(');
    assert.match(sync, /choice\.hidden = !saved\.kind;/, 'a plain highlight has no box');
    assert.match(sync, /choice\.querySelector\('input'\)\.checked = Boolean\(saved\.outdatedAt\);/);
    assert.match(sync, /choice\.querySelector\('span'\)\.textContent = outdatedWords\(saved\.kind\)\?\.label \?\? 'No longer holds';/);
    assert.match(kind, /describeMark\(mark, saved\.note, saved\.kind, Boolean\(saved\.outdatedAt\)\);/);
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(css, /\.card\.hl-card\.outdated\s*\{[^}]*border-left-color:\s*var\(--hl-outdated-edge\)/);
    assert.match(css, /\.hl-card\.outdated \.hl-quote\s*\{[^}]*background:\s*var\(--hl-outdated-soft\)/);
    assert.match(css, /\.hl-ended-tag\s*\{[^}]*border:\s*1px dashed var\(--hl-outdated-edge\)/);
    assert.match(css, /\.hl-ended-check\s*\{[^}]*white-space:\s*nowrap/);
    // found in the browser: the app's pale ring (teal-100 on white, 1.1:1) hid which box had the keys
    assert.match(css, /\.hl-kind-choice input:focus-visible \{\s*box-shadow: none; outline: 2px solid var\(--teal-700\); outline-offset: 2px;/);
    assert.ok(css.indexOf('.hl-card.outdated .hl-quote') > css.indexOf('.hl-card.kind-dead_end .hl-quote'),
        'after the kinds\' colours, so it wins over them');
});

test('No longer holds: Continue in a new chat carries only what holds; a note of them says which no longer hold', () => {
    const { highlightsNoteText } = render;
    const chat = { promptPreview: 'Which queue?', promptCreatedAt: '2026-12-01T09:00:00Z', source: 'claude-code-mcp',
        conversationTitle: null, workspaceId: 1, workspace: 'shop' };
    const items = [
        { id: 1, promptId: 4, field: 'prompt', quote: 'Shard by tenant?', note: null, kind: 'question',
            outdatedAt: '2026-12-09T09:00:00Z', ...chat },
        { id: 2, promptId: 4, field: 'response', quote: 'Use Redis.', note: 'Too much to run', kind: 'decision',
            outdatedAt: '2026-12-09T09:00:00Z', ...chat },
        { id: 3, promptId: 4, field: 'response', quote: 'Use Postgres.', note: null, kind: 'decision', outdatedAt: null,
            ...chat },
    ];
    const on = new Date('2026-12-09T10:00:00Z');
    const both = highlightsNoteText(items, { kind: 'decision,question', on, timeZone: 'UTC' });
    assert.match(both, /\*\*Open question, answered\*\*, from the question:\n\n> Shard by tenant\?\n\n/);
    assert.match(both, /\*\*Decision, no longer holds:\*\*\n\n> Use Redis\.\n\n\*\*Note:\*\* Too much to run\n\n/);
    assert.match(both, /\*\*Decision:\*\*\n\n> Use Postgres\.\n$/);
    const decisions = highlightsNoteText(items.slice(1), { kind: 'decision', on, timeZone: 'UTC' });
    assert.match(decisions, /\*\*No longer holds:\*\*\n\n> Use Redis\./, 'one kind: only the state is said');
    assert.match(decisions, /\*\*Note:\*\* Too much to run\n\n> Use Postgres\.\n$/, 'what holds needs no word');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /return \(await api\.conversationHighlights\(id, RECORD_KINDS\)\)\.items\.filter\(stillHolds\);/);
    const go = functionSource(app, 'async function continueHighlights(');
    assert.match(go, /const holding = gathered\.items\.filter\(stillHolds\);/);
    assert.match(go, /if \(!holding\.length\) return toast\(/);
    assert.match(go, /openHandoff\(\[\], \{ marks: holding \}\);/);
});

// AI tools suggest marks: what was settled, left open or ruled out in a chat, and marks that no longer hold
test('Suggested marks: the words an AI tool quotes are found in the chat as it shows them', () => {
    const { wordsOf, findWords, suggestedAnchor } = render;
    assert.deepEqual(wordsOf('Use **Kafka**, 3x!'), [{ word: 'use', start: 0, end: 3 },
        { word: 'kafka', start: 6, end: 11 }, { word: '3x', start: 15, end: 17 }]);
    assert.deepEqual(wordsOf('Café über'), [{ word: 'café', start: 0, end: 4 }, { word: 'über', start: 5, end: 9 }]);
    const shown = 'We weighed RabbitMQ and Kafka. Use Kafka with one partition per merchant. Is a DLQ needed?';
    // the markdown's stars are gone from the shown text; the full stop after the last word comes along
    assert.deepEqual(findWords(shown, '**Use Kafka** with one partition per merchant.'), { start: 31, end: 73 });
    assert.deepEqual(findWords(shown, 'IS A dlq NEEDED'), { start: 74, end: 89 }, 'in any case');
    assert.deepEqual(findWords(shown, '“Is a DLQ needed?”'), { start: 74, end: 90 }, 'the question mark comes along');
    assert.deepEqual(findWords('kafka kafka use kafka', 'use kafka'), { start: 12, end: 21 }, 'one after another');
    assert.equal(findWords(shown, 'Use Kafka everywhere'), null);
    assert.equal(findWords(shown, 'RabbitMQ Kafka'), null, 'a word between them: not these words');
    assert.equal(findWords(shown, '…'), null, 'no words: nothing to find');
    assert.equal(findWords(shown, ''), null);
    assert.deepEqual(suggestedAnchor(shown, '**Use Kafka** with one partition per merchant.'), {
        quote: 'Use Kafka with one partition per merchant.', prefix: 'We weighed RabbitMQ and Kafka. ',
        suffix: ' Is a DLQ needed?', position: 31 });
    assert.equal(suggestedAnchor(shown, 'Use Kafka everywhere'), null);
});

test('Suggested marks: a card shows the words to mark, its note and its chat; another lists the marks that no longer hold', () => {
    const { suggestionCardHtml, suggestionTitleHtml, suggestApplyLabel } = render;
    const now = new Date('2026-12-09T12:00:00Z');
    const chat = { id: 7, workspaceId: 1, workspace: 'shop-api', prompt: 'Which queue for\npayment retries?',
        source: 'claude-code-mcp', model: 'claude-opus-5-5', createdAt: '2026-12-09T10:00:00Z', starred: false,
        conversationTitle: null };
    const mark = { id: 3, action: 'mark', workspace: null, workspaceId: null, title: null, previousTitle: null,
        questions: null, reason: 'You settled the retry queue.', source: 'claude-code-mcp',
        createdAt: '2026-12-09T11:55:00Z', count: 1, missing: 0, chats: [chat], kind: 'decision', field: 'response',
        quote: '**Use Kafka** with one partition per merchant.', note: 'Ordering <per> merchant', marks: null };
    assert.equal(suggestionTitleHtml(mark), 'Mark as a decision');
    assert.equal(suggestionTitleHtml({ ...mark, kind: 'question' }), 'Mark as an open question');
    assert.equal(suggestionTitleHtml({ ...mark, kind: 'dead_end' }), 'Mark as a dead end');
    assert.equal(suggestApplyLabel('mark', 1, 'decision'), 'Mark as decision');
    assert.equal(suggestApplyLabel('mark', 1, 'question'), 'Mark as open question');
    assert.equal(suggestApplyLabel('mark', 1, 'dead_end'), 'Mark as dead end');
    const html = suggestionCardHtml(mark, now, 'UTC');
    assert.ok(html.includes('<strong>Use Kafka</strong> with one partition per merchant.'), 'the words as the chat shows them');
    assert.ok(html.includes('<article class="suggest-card kind-decision"'), 'in the colour of its kind');
    assert.ok(html.includes('Ordering &lt;per&gt; merchant'), 'the note is text');
    assert.ok(html.includes('In the answer to “Which queue for payment retries?” · shop-api · Claude Code · '), html);
    assert.ok(suggestionCardHtml({ ...mark, field: 'prompt' }, now, 'UTC').includes('In the question “Which queue'));
    assert.ok(html.includes('data-act="sg-open" data-id="7" aria-label="Open chat #7">Open</button>'), 'named by its chat');
    assert.ok(html.includes('data-act="sg-apply">Mark as decision</button>'));
    assert.ok(!html.includes('suggest-pick'), 'one passage: nothing to untick');
    assert.ok(!suggestionCardHtml({ ...mark, note: null }, now, 'UTC').includes('suggest-mark-note'));
    const gone = suggestionCardHtml({ ...mark, count: 0, missing: 1, chats: [] }, now, 'UTC');
    assert.ok(gone.includes('Its chat was deleted since: there is nothing left to do.'), gone);
    assert.ok(!gone.includes('sg-apply'), 'only Dismiss is left');

    const m = (id, kind, quote, extra) => ({ id, promptId: 7, kind, field: 'response', quote, quoteCut: 0, note: null,
        markedAt: '2026-12-02T10:00:00Z', outdatedAt: null, prompt: 'Which queue for payment retries?',
        workspace: 'shop-api', ...extra });
    const outdated = { ...mark, id: 4, action: 'outdated', kind: null, field: null, quote: null, note: null, count: 2,
        marks: [m(1, 'decision', 'Use RabbitMQ <for> retries.'), m(2, 'question', 'Is a DLQ needed?'),
            m(5, 'decision', 'Retry forever.', { outdatedAt: '2026-12-08T10:00:00Z' })] };
    assert.equal(suggestionTitleHtml(outdated), 'Mark 1 decision and 1 open question as no longer holding');
    assert.equal(suggestionTitleHtml({ ...outdated, count: 1, marks: [outdated.marks[1]] }),
        'Mark 1 open question as answered');
    assert.equal(suggestionTitleHtml({ ...outdated, marks: [m(1, 'decision', 'a'), m(6, 'decision', 'b')] }),
        'Mark 2 decisions as no longer holding');
    assert.equal(suggestionTitleHtml({ ...outdated, count: 0, marks: [outdated.marks[2]] }),
        'Mark 1 decision as no longer holding', 'all no longer hold already: still named by what they are');
    assert.equal(suggestionTitleHtml({ ...outdated, count: 0, missing: 2, marks: [] }),
        'Mark 2 marks as no longer holding', 'all removed: only how many');
    assert.equal(suggestApplyLabel('outdated', 2, ''), 'Mark 2 as no longer holding');
    assert.equal(suggestApplyLabel('outdated', 1, 'question'), 'Mark 1 as answered');
    const oh = suggestionCardHtml(outdated, now, 'UTC');
    assert.equal((oh.match(/class="suggest-pick"/g) ?? []).length, 2, 'a box for each mark that still holds');
    assert.ok(oh.includes('value="1" checked>') && oh.includes('value="2" checked>'));
    assert.ok(oh.includes('Use RabbitMQ &lt;for&gt; retries.'), 'the words are text');
    assert.ok(oh.includes('<span class="hl-kind-tag">Decision</span>'));
    assert.ok(oh.includes('<span class="hl-ended-tag">No longer holds already</span>'), oh);
    assert.ok(oh.includes('data-act="sg-open" data-id="7"'));
    assert.ok(oh.includes('<legend class="sr-only">Marks that no longer hold</legend>'));
    assert.ok(oh.includes('data-act="sg-apply">Mark 2 as no longer holding</button>'));
    const left = suggestionCardHtml(outdated, now, 'UTC', new Set([1]));
    assert.ok(left.includes('value="1">'), 'unticked, it stays unticked');
    assert.ok(left.includes('data-act="sg-apply">Mark 1 as answered</button>'), 'the ticked one is an open question');
    const none = suggestionCardHtml({ ...outdated, count: 0, missing: 2, marks: [] }, now, 'UTC');
    assert.ok(none.includes('Its marks were removed since, or no longer hold: there is nothing left to do.'), none);
    assert.ok(!none.includes('sg-apply'));
    assert.match(render.suggestionsEmptyHtml(''), /decision, an open question\s+or a dead end/);
});

test('Suggested marks: applying one marks its words where the chat shows them, with Undo, and their look', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const mark = functionSource(app, 'async function applyMarkSuggestion(');
    assert.match(mark, /api\.getPrompt\(item\.chats\[0\]\.id\)/);
    assert.match(mark, /suggestedAnchor\(shownTextOf\(entry\[item\.field\]\), item\.quote\)/);
    assert.match(mark, /api\.applySuggestion\(item\.id, \[\], anchor\)/);
    assert.match(mark, /api\.removeHighlight\(done\.highlightId\)/);
    assert.match(mark, /api\.changeHighlightKind\(done\.highlightId, done\.previousKind \?\? ''\)/);
    const apply = functionSource(app, 'async function applySuggestion(');
    assert.match(apply, /if \(item\.action === 'mark'\) return applyMarkSuggestion\(card, item\);/);
    assert.match(apply, /done\.action === 'outdated'/);
    assert.match(apply, /holdAgain\(done\.marks\)/);
    assert.match(app, /applySuggestion: \(id, except, anchor\) => request\('POST', `\/api\/suggestions\/\$\{id\}\/apply`,\s*\{ except, anchor \}\)/);
    const shown = functionSource(app, 'function shownTextOf(');
    assert.match(shown, /box\.innerHTML = markdown\(text \?\? ''\);/);
    assert.match(shown, /return shownText\(box\);/);
    assert.match(STYLES, /\.suggest-quote\s*\{[^}]*white-space:\s*normal/);
    assert.match(STYLES, /\.suggest-card\.kind-question \.suggest-quote\s*\{[^}]*var\(--hl-question-soft\)/);
    assert.match(STYLES, /\.suggest-label input:not\(:checked\) ~ \.suggest-q/);
});

test('Continue reading: where you stopped is kept in this browser, the newest 50, one place per chat or conversation', () => {
    const { keepReading, readingKey, READING_KEY } = render;
    assert.equal(READING_KEY, 'pb.reading');
    const chat = { kind: 'chat', id: 7, field: 'response', block: 3 };
    const read = { kind: 'read', id: 12, conv: 10, n: 4, total: 12, field: 'response', block: 2 };
    assert.equal(readingKey(chat), 'chat:7');
    assert.equal(readingKey(read), 'read:10', 'a conversation is one place, whatever question is read');
    assert.equal(readingKey({ ...read, conv: undefined }), 'read:12');
    let saved = keepReading(undefined, chat, 1000);
    assert.deepEqual(saved, { places: { 'chat:7': { ...chat, t: 1000 } }, last: 'chat:7' });
    saved = keepReading(saved, read, 2000);
    assert.equal(saved.last, 'read:10');
    assert.deepEqual(saved.places['read:10'], { ...read, t: 2000 });
    const next = keepReading(saved, { ...read, id: 13, n: 5, block: 0 }, 3000);
    assert.deepEqual(Object.keys(next.places).sort(), ['chat:7', 'read:10']);
    assert.equal(next.places['read:10'].n, 5, 'the conversation moved on to question 5');
    assert.equal(saved.places['read:10'].n, 4, 'the places given stay as they are');
    // the very start (the first words of a chat, or of a conversation's first question): nothing to carry on from
    assert.equal(keepReading(saved, { ...chat, field: 'prompt', block: 0 }, 4000), saved);
    assert.equal(keepReading(saved, { ...read, n: 1, field: 'prompt', block: 0 }, 4000), saved);
    assert.equal(keepReading(saved, { ...chat, field: 'prompt', block: 1 }, 4000).places['chat:7'].block, 1,
        "a long question's second paragraph is a place to come back to");
    const atFour = keepReading(saved, { ...read, field: 'prompt', block: 0 }, 4000);
    assert.equal(atFour.places['read:10'].block, 0, 'the start of question 4 is a place to come back to');
    // read to the end: nothing left to carry on from, and nothing offered
    const done = keepReading(saved, { ...read, done: true }, 5000);
    assert.deepEqual(Object.keys(done.places), ['chat:7']);
    assert.equal(done.last, null);
    assert.equal(keepReading(saved, { ...chat, done: true }, 5000).last, 'read:10', 'another one finished: no change');
    assert.ok(!('done' in keepReading(undefined, { ...chat, done: false }, 1).places['chat:7']), 'only what is needed');
    assert.deepEqual(keepReading(undefined, { ...read, conv: undefined }, 1).places['read:12'].conv, 12);
    let many;
    for (let i = 1; i <= 52; i++) many = keepReading(many, { kind: 'chat', id: i, field: 'response', block: 1 }, i);
    assert.equal(Object.keys(many.places).length, 50);
    assert.ok(!many.places['chat:1'] && !many.places['chat:2'] && many.places['chat:52'], 'the oldest go');
    assert.deepEqual(Object.keys(keepReading(many, chat, 99, 3).places).sort(), ['chat:51', 'chat:52', 'chat:7']);
});

test('Continue reading: odd storage reads as nothing kept, and each odd place is left out', () => {
    const { storedReading, storeReading, lastReading, dismissReading, forgetReading, placeToResume } = render;
    const store = text => ({ getItem: () => text });
    const empty = { places: {}, last: null };
    assert.deepEqual(storedReading(store(null)), empty);
    assert.deepEqual(storedReading(store('not json')), empty);
    assert.deepEqual(storedReading(store('[1,2]')), empty);
    assert.deepEqual(storedReading(store('{"places":[1],"last":"chat:1"}')), empty);
    assert.deepEqual(storedReading({ getItem: () => { throw new Error('off'); } }), empty);
    assert.deepEqual(storedReading(null), empty);
    const good = { kind: 'chat', id: 7, field: 'response', block: 3, t: 1000 };
    const read = { kind: 'read', id: 12, conv: 10, n: 4, total: 12, field: 'prompt', block: 0, t: 2000 };
    // each under its own key, so that only what is odd about it leaves it out
    const oddPlaces = [{ ...good, id: -1 }, { ...good, id: 2, field: 'other' }, { ...good, id: 3, block: 1.5 },
        { ...good, id: 4, kind: 'note' }, { ...good, id: 5, t: 'yesterday' }, { ...read, conv: 6, n: 0 },
        { ...read, conv: 11, total: 3 }, { ...read, conv: 13, total: 0 }, { ...read, conv: undefined, id: 14 }];
    const odd = Object.fromEntries(oddPlaces.map(place => [render.readingKey(place), place]));
    assert.equal(Object.keys(odd).length, oddPlaces.length);
    odd['chat:9'] = { ...good, id: 8 }; // under another key
    const saved = storedReading(store(JSON.stringify({ places: { 'chat:7': good, 'read:10': read, ...odd },
        last: 'chat:7' })));
    assert.deepEqual(Object.keys(saved.places).sort(), ['chat:7', 'read:10'], 'under another key, or past the end');
    assert.deepEqual(lastReading(saved), good);
    assert.equal(lastReading({ places: {}, last: 'chat:7' }), null);
    assert.equal(storedReading(store(JSON.stringify({ places: { 'chat:7': good }, last: 'chat:3' }))).last, null);
    const writes = [];
    storeReading(saved, { setItem: (key, value) => writes.push([key, JSON.parse(value)]) });
    assert.deepEqual(writes, [['pb.reading', saved]]);
    storeReading(saved, { setItem: () => { throw new Error('full'); } }); // storage switched off: nothing breaks
    assert.equal(dismissReading(saved).last, null);
    assert.deepEqual(dismissReading(saved).places, saved.places, 'dismissed, each place is still kept');
    assert.equal(saved.last, 'chat:7');
    const forgot = forgetReading(saved, 'chat:7');
    assert.deepEqual(Object.keys(forgot.places), ['read:10']);
    assert.equal(forgot.last, null);
    assert.equal(forgetReading(saved, 'read:10').last, 'chat:7');
    // a reload (or Back) to a chat or a conversation read before: the paragraph it was at
    assert.deepEqual(placeToResume(saved, { kind: 'chat', id: 7 }), good);
    assert.deepEqual(placeToResume(saved, { kind: 'read', id: 12 }), read);
    assert.equal(placeToResume(saved, { kind: 'read', id: 10 }), null, 'the question being read is in the address');
    assert.equal(placeToResume(saved, { kind: 'chat', id: 12 }), null);
    assert.equal(placeToResume(saved, { kind: 'note', id: 7 }), null);
    assert.equal(placeToResume(saved, null), null);
});

test('Continue reading: the offer names the chat, the question and when, its words as text', () => {
    const { continueBarHtml } = render;
    const now = Date.parse('2026-12-09T12:00:00Z');
    const read = { kind: 'read', id: 12, conv: 10, n: 4, total: 12, field: 'response', block: 2,
        t: now - 2 * 3600_000 };
    const entry = { id: 12, prompt: 'How do I add <jitter> to the retries?', conversationTitle: 'Payment retries',
        workspace: 'shop-api' };
    const html = continueBarHtml(read, entry, now);
    assert.ok(html.includes('Pick up where you left off'), html);
    assert.ok(html.includes('“Payment retries”</b> <span'), 'the conversation by its name, a space before the rest');
    assert.ok(html.includes('Question 4 of 12 · shop-api · stopped 2 hours ago'), html);
    assert.match(html,
        /<button type="button" class="btn btn-primary btn-sm" data-act="continue-reading">Continue reading<\/button>/);
    assert.match(html, /<button type="button" class="text-btn" data-act="continue-dismiss"[^>]*>Dismiss<\/button>/);
    const chat = { kind: 'chat', id: 12, field: 'response', block: 5, t: now - 60_000 };
    const plain = continueBarHtml(chat, { ...entry, conversationTitle: null }, now);
    assert.ok(plain.includes('“How do I add &lt;jitter&gt; to the retries?”'), 'no name: the question, as text');
    assert.ok(plain.includes('In the answer · shop-api · stopped 1 minute ago'), plain);
    assert.ok(continueBarHtml({ ...chat, field: 'prompt' }, entry, now).includes('In the question · '));
    const long = continueBarHtml(chat, { ...entry, conversationTitle: ' ', prompt: `${'word '.repeat(40)}\nend` }, now);
    assert.ok(long.includes('word…”'), long);
    assert.ok(continueBarHtml({ ...read, total: 1200, n: 1100 }, entry, now).includes('Question 1,100 of 1,200'));
});

test('Continue reading: the app keeps the paragraph as you read, offers it at the start and goes back to it', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(html, /<section class="continue-bar" id="continue-bar" aria-label="Continue reading" hidden><\/section>/);
    // the paragraph at the reading line, as the page shows it: one that holds no other, and shows (not folded away)
    assert.match(app, /const READ_SPOTS = `\$\{READ_BLOCKS\}, pre`;/, 'paragraphs, list items, headings, rows, code');
    const spots = functionSource(app, 'function readingSpots(');
    assert.match(spots, /querySelectorAll\(READ_SPOTS\)/);
    assert.match(spots, /!node\.querySelector\(READ_SPOTS\)/);
    assert.match(spots, /getClientRects\(\)\.length/);
    // the paragraph being read: the first whose end is under the top of what shows; going back puts its top just there
    assert.match(functionSource(app, 'function spotAtLine('), /spots\.find\(spot => spot\.bottom > edge\) \?\? spots\.at\(-1\)/);
    assert.match(app, /const SPOT_LINE = 16;/);
    const land = functionSource(app, 'function landOn(');
    assert.match(land, /scroller\.scrollTop \+= top\(node\) - top\(scroller\) - 12;/);
    assert.match(land, /if \(scrollsAlone\(box\)\)/);
    assert.match(land, /if \(!seen\(box\)\) scroller\.scrollTop \+= top\(box\) - top\(scroller\) - 12;/,
        'the popup moves only when the box is out of sight');
    assert.match(functionSource(app, 'function landOnSpot('),
        /landOn\(scroller, Object\.values\(boxes\)\.find\(holder => holder\?\.contains\(node\)\), node\);/);
    assert.match(STYLES, /@keyframes spot-here\s*\{[^}]*outline: 2px solid var\(--teal-500\)/);
    assert.match(STYLES, /\.md \[tabindex="-1"\]:focus:not\(\.spot-here\) \{ outline: none; \}/);
    // a chat's answer (or question) scrolls in a box of its own, unless full screen: kept from where it was scrolled
    assert.match(functionSource(app, 'function scrollsAlone('), /box\.scrollHeight > box\.clientHeight \+ 1/);
    assert.match(functionSource(app, 'function chatSpot('), /scrollsAlone\(box\) && box\.scrollTop >= 2/);
    assert.match(functionSource(app, 'function keepChatSpot('), /chatSpot\(el\.modalBody, chat\.boxes\)/);
    assert.match(app, /el\.modalBody\.addEventListener\('scroll', keepChatSpot, true\);/);
    // the chat in the popup: kept as it scrolls; a reload or Continue reading goes back to the paragraph
    const open = functionSource(app, 'async function openPrompt(');
    assert.match(open, /resume = null/);
    assert.match(open, /if \(resume\) above\.then\(\(\) => landOnSpot\(el\.modalBody, chat\.boxes, resume\)\);/);
    assert.match(open, /reading\.chat = chat;/);
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /resume = null/);
    assert.match(reader, /keepReaderSpot/);
    assert.match(reader, /conv: Number\(outline\.items\[0\]\?\.id\) \|\| id/);
    assert.match(reader, /if \(resume\) resumeAt\(resume\);/);
    assert.match(reader, /querySelectorAll\(place\.field === 'response' \? 'details' : 'details\.read-aside-fold'\)/,
        'a folded answer (or a question set aside) opens to show the paragraph');
    assert.match(reader, /reader\.next == null && reader\.current === reader\.total/, 'read to the end: forgotten');
    // the offer goes once something else opens; taken, the keys come back to the search box when the chat closes
    assert.match(functionSource(app, 'function openModal('), /hideContinue\(\);/);
    assert.match(functionSource(app, 'function trailPush('), /hideContinue\(\);/);
    assert.match(functionSource(app, 'async function reopenPlace('), /placeToResume\(storedReading\(\), place\)/);
    // offered at the start only: an address that names a place opens it instead
    assert.match(app, /if \(linked\) reopenPlace\(linked\);\s*else offerContinue\(\);/);
    const offer = functionSource(app, 'async function offerContinue(');
    assert.match(offer, /api\.getPrompt\(place\.id\)/);
    assert.match(offer, /if \(e\.status === 404\) storeReading\(forgetReading\(storedReading\(\), readingKey\(place\)\)\);/);
    assert.match(offer, /if \(el\.modal\.open \|\| trail\.n !== at\) return;/);
    assert.match(offer, /el\.q\.focus\(\);/);
    assert.match(offer, /if \(act === 'continue-dismiss'\) storeReading\(dismissReading\(storedReading\(\)\)\);/);
    assert.match(offer, /else if \(place\.kind === 'read'\) openReader\(place\.id, \{ resume: place \}\);/);
    assert.match(offer, /else openPrompt\(place\.id, \{ resume: place, focusTitle: true \}\);/);
    assert.match(STYLES, /\.continue-bar\s*\{/);
    assert.match(STYLES, /\.spot-here\s*\{/);
    assert.match(STYLES, /@media \(prefers-reduced-motion: reduce\)\s*\{[^}]*\.spot-here/);
});

test('Workspace colours: blue, yellow or red, found by the workspace name, drawn as a dot and an edge', () => {
    const { WS_COLORS, wsColorOf, wsDotHtml, wsChipHtml, wsEdgeClass } = render;
    assert.deepEqual(WS_COLORS, ['blue', 'yellow', 'red'], 'the colours the server takes, in the order offered');
    const workspaces = [{ id: 1, name: 'Shop-API', color: 'blue' }, { id: 2, name: 'notes', color: null },
        { id: 3, name: 'newer', color: 'teal' }];
    assert.equal(wsColorOf('shop-api', workspaces), 'blue', 'names are matched in any case, as the server does');
    assert.equal(wsColorOf('notes', workspaces), '');
    assert.equal(wsColorOf('newer', workspaces), '', 'a colour this page does not draw is none');
    assert.equal(wsColorOf('gone', workspaces), '');
    assert.equal(wsColorOf(null, workspaces), '');
    assert.equal(wsColorOf('shop-api', undefined), '');
    assert.equal(wsDotHtml('red'), '<span class="ws-dot ws-red" aria-hidden="true"></span>');
    assert.equal(wsDotHtml(''), '');
    assert.equal(wsDotHtml('teal'), '');
    // in the sidebar, once some workspace has a colour, the others keep the room of a dot: their names line up
    assert.equal(wsDotHtml('', true), '<span class="ws-dot ws-none" aria-hidden="true"></span>');
    assert.equal(wsDotHtml('red', true), wsDotHtml('red'));
    assert.equal(wsChipHtml('a <b>', '', 'yellow'),
        '<span class="card-ws"><span class="ws-dot ws-yellow" aria-hidden="true"></span>a &lt;b&gt;</span>');
    assert.equal(wsChipHtml('notes', ' › General', ''), '<span class="card-ws">notes › General</span>',
        'no colour: the name alone, as before');
    assert.equal(wsEdgeClass('blue'), ' ws-edge ws-blue');
    assert.equal(wsEdgeClass(''), '');
    assert.equal(wsEdgeClass('teal'), '');
});

test('Workspace colours: the workspace form offers them as one group, the one it has ticked', () => {
    const { wsColorFieldHtml } = render;
    const html = wsColorFieldHtml('yellow');
    assert.match(html, /<fieldset class="form-row ws-color-row" aria-describedby="ws-color-what">\s*<legend>Colour<\/legend>/);
    const radios = [...html.matchAll(/<input type="radio" name="ws-color"\s+value="([a-z]*)"( checked)?>/g)];
    assert.deepEqual(radios.map(m => m[1]), ['', 'blue', 'yellow', 'red'], 'No colour first');
    assert.deepEqual(radios.filter(m => m[2]).map(m => m[1]), ['yellow']);
    assert.ok(html.includes('No colour</label>') && html.includes('Blue</label>') && html.includes('Red</label>'));
    assert.ok(html.includes('<span class="ws-dot ws-blue" aria-hidden="true"></span>Blue'), 'each with its dot');
    assert.ok(html.includes('id="ws-color-what"'));
    for (const none of [null, '', 'teal']) {
        const ticked = [...wsColorFieldHtml(none).matchAll(/value="([a-z]*)" checked>/g)].map(m => m[1]);
        assert.deepEqual(ticked, [''], `${none}: No colour ticked`);
    }
});

test('Workspace colours: wired up in the sidebar, the lists, the open chat and note, the form and the styles', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    // every place that names a workspace puts the dot before its name
    assert.equal((app.match(/<span class="card-ws">\$\{escapeHtml\(/g) ?? []).length, 0, 'no name without its dot');
    assert.equal((app.match(/wsChipHtml\(/g) ?? []).length, 12,
        'eleven places (two in the panel beside you: a chat, a note), and the function itself');
    // the edge: chats, notes, code and conversations; highlights keep the colour of their kind, deleted chats grey
    for (const head of ['function promptCard(', 'function noteCard(', 'function codeCard(']) {
        assert.match(functionSource(app, head), /card\.className = [^;]*wsEdgeClass\(wsColorOf\(\w+\.workspace\)\)/, head);
    }
    assert.match(functionSource(app, 'function conversationCard('), /wsEdgeClass\(/);
    assert.doesNotMatch(functionSource(app, 'function trashCard('), /wsEdgeClass/);
    assert.doesNotMatch(app, /hl-card[^\n]*wsEdgeClass/);
    // the sidebar: the dot before the workspace's name
    assert.match(functionSource(app, 'function sideItem('), /\$\{wsDotHtml\(color, room\)\}`\s*\+ `<span class="name"/);
    assert.match(app, /aiHidden: Boolean\(w\.aiHiddenAt\), color: w\.color, room: colored,/);
    assert.match(functionSource(app, 'function renderSidebar('),
        /const colored = state\.workspaces\.some\(w => WS_COLORS\.includes\(w\.color\)\);/);
    assert.match(STYLES, /\.ws-none \{ --ws: transparent; \}/);
    assert.match(STYLES, /\.side-item \.ws-dot \{ margin: 0 3px; \}/, 'as wide as the icons: names line up with theirs');
    assert.match(STYLES, /\.ws-color-choice input \{ margin: 0; accent-color: var\(--teal-600\); \}/,
        'found in the browser: the ticked choice was the browser\'s blue, as if Blue were picked');
    // the form: the colour saved only when it changed, with the request of its own
    const form = functionSource(app, 'function openWorkspaceForm(');
    assert.match(form, /wsColorFieldHtml\(ws\?\.color\)/);
    assert.match(form, /if \(picked !== \(ws\?\.color \?\? ''\)\)/);
    assert.match(form, /picked \? api\.setWorkspaceColor\(saved\.id, picked\) : api\.clearWorkspaceColor\(saved\.id\)/);
    assert.match(app, /setWorkspaceColor: \(id, color\) => request\('PUT', `\/api\/workspaces\/\$\{id\}\/color`, \{ color \}\)/);
    assert.match(app, /clearWorkspaceColor: id => request\('DELETE', `\/api\/workspaces\/\$\{id\}\/color`\)/);
    // a colour picked and not saved yet counts as a change (Cancel asks first)
    assert.match(functionSource(app, 'function formValues('), /c\.type === 'checkbox' \|\| c\.type === 'radio'/);
    // the colours, light and dark, and the edge after every kind of card it may paint
    for (const [name, light, dark] of [['blue', '#2a78d6', '#3987e5'], ['yellow', '#eda100', '#c98500'],
        ['red', '#e34948', '#e85d75']]) {
        assert.match(STYLES, new RegExp(`--ws-${name}: ${light};`), `${name} light`);
        assert.match(STYLES, new RegExp(`--ws-${name}: ${dark};`), `${name} dark`);
        assert.match(STYLES, new RegExp(`\\.ws-${name} \\{ --ws: var\\(--ws-${name}\\); \\}`));
    }
    assert.match(STYLES, /\.ws-dot \{[^}]*background: var\(--ws\)/);
    const edge = STYLES.indexOf('.card.ws-edge {');
    assert.ok(edge > STYLES.indexOf('.card.conv-card {') && edge > STYLES.indexOf('.card.code-card {')
        && edge > STYLES.indexOf('.card.note {') && edge > STYLES.indexOf('.card.selected {'),
        'the edge rule comes after the card kinds it paints over');
    assert.match(STYLES, /\.card\.ws-edge \{ border-left-color: var\(--ws\); \}/);
});

test('Note order: a notebook keeps its own, a list of several notebooks takes one for the moment', () => {
    const { NOTE_ORDERS, noteOrderOf } = render;
    assert.deepEqual(NOTE_ORDERS, ['', 'newest', 'oldest', 'title'], 'the usual order first, as the select offers them');
    const notebooks = [{ id: 1, name: 'Story', noteOrder: 'title' }, { id: 2, name: 'Log', noteOrder: 'edited' },
        { id: 3, name: 'Newer', noteOrder: 'shuffle' }];
    assert.equal(noteOrderOf({ notebookId: 1, notebooks, noteOrder: 'oldest' }), 'title', "the notebook's own wins");
    assert.equal(noteOrderOf({ notebookId: 2, notebooks, noteOrder: 'oldest' }), '', 'edited is the usual order');
    assert.equal(noteOrderOf({ notebookId: 3, notebooks, noteOrder: '' }), '', 'one this page does not know: the usual');
    assert.equal(noteOrderOf({ notebookId: 9, notebooks, noteOrder: 'newest' }), '', 'a notebook not loaded: the usual');
    assert.equal(noteOrderOf({ notebookId: null, notebooks, noteOrder: 'newest' }), 'newest');
    assert.equal(noteOrderOf({ notebookId: null, notebooks: [], noteOrder: 'random' }), '');
    assert.equal(noteOrderOf({ notebookId: null, notebooks: [], noteOrder: undefined }), '');
});

test('Note order: the first choice says what it does now, the dates on the cards follow the order', () => {
    const { noteOrderFirstLabel, noteOrderLabel, noteOrderToast, noteDateOf } = render;
    assert.equal(noteOrderFirstLabel(''), 'Last edited first');
    assert.equal(noteOrderFirstLabel('   '), 'Last edited first');
    assert.equal(noteOrderFirstLabel('kafka'), 'Best match first', 'words searched: the best match first, as before');
    assert.equal(noteOrderLabel('Story'), 'Order of the notes in “Story”, kept for this notebook');
    assert.equal(noteOrderLabel(''), 'Order of the notes');
    assert.equal(noteOrderLabel(undefined), 'Order of the notes');
    assert.equal(noteOrderToast('Story', 'title'), 'Notes in “Story” now show by title');
    assert.equal(noteOrderToast('Log', 'newest'), 'Notes in “Log” now show the newest first');
    assert.equal(noteOrderToast('Log', 'oldest'), 'Notes in “Log” now show the oldest first');
    assert.equal(noteOrderToast('Log', ''), 'Notes in “Log” now show the last edited first');
    assert.equal(noteOrderToast('Log', '', 'kafka'), 'Notes in “Log” now show the best match first',
        'found in the browser: the toast says what the first choice said while words are searched');
    assert.equal(noteOrderToast('Log', 'title', 'kafka'), 'Notes in “Log” now show by title');
    const n = { createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-09T10:00:00Z' };
    assert.equal(noteDateOf(n, 'newest'), n.createdAt, 'by when written: the day it was written');
    assert.equal(noteDateOf(n, 'oldest'), n.createdAt);
    assert.equal(noteDateOf(n, ''), n.updatedAt, 'as before: the last edit');
    assert.equal(noteDateOf(n, 'title'), n.updatedAt);
});

test('Note order: the select in My Notes, saved for the notebook, in the address for other lists', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const select = page.match(/<select id="note-order"[^>]*>([\s\S]*?)<\/select>/);
    assert.ok(select, 'the select is on the page');
    assert.match(select[0], /aria-label="Order of the notes" title="Order of the notes" hidden>/);
    assert.deepEqual([...select[1].matchAll(/<option value="([a-z]*)"[^>]*>([^<]*)<\/option>/g)]
        .map(m => [m[1], m[2]]),
    [['', 'Last edited first'], ['newest', 'Newest first'], ['oldest', 'Oldest first'], ['title', 'By title']]);
    assert.ok(page.indexOf('id="note-order"') > page.indexOf('id="order"'), 'beside the order of the conversations');
    // shown in My Notes only; the order picked for the chats no longer orders the notes behind the scenes
    assert.match(functionSource(app, 'function syncControls('), /el\.noteOrder\.hidden = !notes;/);
    const run = functionSource(app, 'async function runSearch(');
    assert.match(run, /if \(state\.view === 'notes'\) \{\s*syncNoteOrder\(\);\s*params\.sort = 'auto';/);
    assert.match(run, /const order = noteOrderOf\(state\);\s*if \(order\) params\.order = order;/);
    // a list of several notebooks: in the address; a notebook's own order: kept with the notebook
    assert.match(app, new RegExp("state\\.noteOrder = state\\.view === 'notes' && NOTE_ORDERS\\.includes\\(p\\.get"
        + "\\('order'\\)\\) \\? p\\.get\\('order'\\) : '';"));
    assert.match(functionSource(app, 'function listParams('),
        /if \(state\.view === 'notes' && !state\.notebookId && state\.noteOrder\) p\.set\('order', state\.noteOrder\);/);
    // in a notebook the list follows at once; the order is saved once the choice rests (found in the browser: the
    // arrow keys step through the choices, and each step saved and toasted on its own)
    // the select shows the order in force, its first choice named for the words searched, its name for the notebook
    const sync = functionSource(app, 'function syncNoteOrder(');
    assert.match(sync, /el\.noteOrder\.options\[0\]\.textContent = noteOrderFirstLabel\(state\.q\);/);
    assert.match(sync, /el\.noteOrder\.value = noteOrderOf\(state\);/);
    assert.match(sync, /const notebook = state\.notebookId \? state\.notebooks\.find\(n => n\.id === state\.notebookId\)\?\.name : '';/);
    assert.match(sync, /const label = noteOrderLabel\(notebook\);\s*el\.noteOrder\.setAttribute\('aria-label', label\);\s*el\.noteOrder\.title = label;/);
    const choose = functionSource(app, 'function chooseNoteOrder(');
    // a list of several notebooks: the order of this list only, no save
    assert.match(choose, /const nb = state\.notebookId \? state\.notebooks\.find\(n => n\.id === state\.notebookId\) : null;\s*if \(!nb\) \{\s*state\.noteOrder = order;\s*search\(\);\s*return;\s*\}/);
    assert.match(choose, /state\.notebooks = state\.notebooks\.map\(n => n\.id === nb\.id \? \{ \.\.\.n, noteOrder: order \|\| 'edited' \} : n\);\s*search\(\);/);
    assert.match(choose, /clearTimeout\(noteOrderSave\);\s*noteOrderSave = setTimeout\(\(\) => saveNoteOrder\(nb\.id, order\), NOTE_ORDER_REST_MS\);/);
    assert.ok(render.NOTE_ORDER_REST_MS >= 300 && render.NOTE_ORDER_REST_MS <= 800, 'long enough for a few arrow steps');
    const save = functionSource(app, 'async function saveNoteOrder(');
    assert.match(save, /const saved = await api\.setNoteOrder\(id, order \|\| 'edited'\);/);
    assert.match(save, /state\.notebooks = state\.notebooks\.map\(n => n\.id === saved\.id \? saved : n\);/);
    assert.match(save, /toast\(noteOrderToast\(saved\.name, order, state\.q\)\);/);
    assert.match(save, /toast\(e\.message, 'error'\);\s*refreshAll\(\);/, 'refused: the orders as the server keeps them');
    assert.match(app,
        /setNoteOrder: \(id, order\) => request\('PUT', `\/api\/notebooks\/\$\{id\}\/note-order`, \{ order \}\)/);
    assert.match(app, /el\.noteOrder\.addEventListener\('change', \(\) => chooseNoteOrder\(el\.noteOrder\.value\)\);/);
    assert.match(functionSource(app, 'function noteCard('), /formatDate\(noteDateOf\(n, noteOrderOf\(state\)\)\)/);
});

// Sections of an answer: a long answer's parts, by its headings, to go to (the open chat; Read on one page's outline)
test('Sections of an answer: its headings in order, on one line, as deep as they sit; none for fewer than two', () => {
    const { answerSections, SECTION_NAME } = render;
    assert.deepEqual(answerSections([]), []);
    assert.deepEqual(answerSections([{ level: 2, text: 'Only one' }]), [], 'one heading: nothing to go between');
    assert.deepEqual(answerSections([{ level: 2, text: 'Setup' }, { level: 2, text: ' \n ' }]), [],
        'a heading without words is no section');
    assert.deepEqual(answerSections([{ level: 2, text: 'Setup' }, { level: 3, text: 'Install\n  the   tools ' },
        { level: 2, text: '' }, { level: 5, text: 'Deep' }, { level: 2, text: 'Results' }]), [
        { index: 0, depth: 0, name: 'Setup' }, { index: 1, depth: 1, name: 'Install the tools' },
        { index: 3, depth: 2, name: 'Deep' }, { index: 4, depth: 0, name: 'Results' }]);
    assert.deepEqual(answerSections([{ level: 3, text: 'Intro' }, { level: 1, text: 'Main' }]).map(s => s.depth), [2, 0],
        'as deep as it sits under the top headings of the answer');
    const [long] = answerSections([{ level: 1, text: 'word '.repeat(40) }, { level: 1, text: 'B' }]);
    assert.ok(long.name.length <= SECTION_NAME + 1 && long.name.endsWith('…'), long.name);
});

test('Sections come from the headings the answer shows: a "# comment" in its code is none', () => {
    const { answerSections } = render;
    const html = render.markdown('# Plan\n\nIntro.\n\n```bash\n# install it\napt install x\n```\n\n## Steps **now**\n\n'
        + '> ### Quoted\n');
    const headings = [...html.matchAll(/<h([1-6])>([\s\S]*?)<\/h\1>/g)]
        .map(m => ({ level: Number(m[1]), text: m[2].replace(/<[^>]+>/g, '') }));
    assert.deepEqual(answerSections(headings).map(s => [s.depth, s.name]),
        [[0, 'Plan'], [1, 'Steps now'], [2, 'Quoted']]);
});

test('Sections: a button to each heading, its words as text, indented as deep as it sits', () => {
    const { sectionItemsHtml, sectionsLabel, readerSectionsHtml } = render;
    assert.equal(sectionItemsHtml([{ index: 0, depth: 0, name: 'Setup <script>' }, { index: 3, depth: 2, name: 'A & B' }]),
        '<li><button type="button" class="thread-item section-item" data-section="0"><span class="thread-q">'
        + 'Setup &lt;script&gt;</span></button></li><li><button type="button" class="thread-item section-item '
        + 'section-d2" data-section="3"><span class="thread-q">A &amp; B</span></button></li>');
    assert.equal(sectionItemsHtml([]), '');
    assert.equal(sectionsLabel(5), 'Sections (5)');
    // Read on one page: under the question being read in the outline, named for screen readers
    const outline = readerSectionsHtml(3, [{ index: 0, depth: 0, name: 'Setup' }, { index: 1, depth: 1, name: 'Run' }]);
    assert.match(outline, /^<ol class="read-toc-sections" aria-label="Sections of the answer to question 3"><li>/);
    assert.match(outline, /data-section="1"><span class="thread-q">Run<\/span><\/button><\/li><\/ol>$/);
    assert.equal(readerSectionsHtml(3, []), '', 'an answer without sections adds nothing');
});

test('The section being read: the last heading at or above the reading line; none above the first', () => {
    const { sectionAt } = render;
    assert.equal(sectionAt([], 50), -1);
    assert.equal(sectionAt([100, 300, 500], 50), -1, 'still over the first heading: the answer before its sections');
    assert.equal(sectionAt([100, 300, 500], 100), 0);
    assert.equal(sectionAt([100, 300, 500], 299), 0);
    assert.equal(sectionAt([100, 300, 500], 300), 1);
    assert.equal(sectionAt([100, 300, 500], 9000), 2);
});

test('Sections in the page: over the answer of the open chat, and in the outline under the question being read', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const heads = functionSource(app, 'function answerHeadings(');
    assert.match(heads, /box \? \[\.\.\.box\.querySelectorAll\('h1, h2, h3, h4, h5, h6'\)\] : \[\]/);
    assert.match(heads, /level: Number\(h\.tagName\[1\]\), text: h\.textContent/);
    // the open chat: "Sections (n)" beside Listen and Copy opens the list; a pick lands on the heading
    const open = functionSource(app, 'async function openPrompt(');
    assert.match(open, /<button class="text-btn" data-sections aria-expanded="false"\s+aria-controls="sections-\$\{entry\.id\}"/);
    assert.match(open, /<ol class="thread-list section-list" id="sections-\$\{entry\.id\}" aria-label="Sections of the answer"\s+hidden><\/ol>\s*<div class="response-full md"><\/div>/);
    assert.match(open, /const \{ sections \} = answerHeadings\(chat\.raw \? null : responseBox\);/, 'Raw: none');
    assert.match(open, /sectionsButton\.hidden = !sections\.length;/);
    assert.match(open, /show\('response', raw\);\s*showSections\(\);/);
    assert.match(open, /sectionsList\.hidden = !sectionsList\.hidden;\s*sectionsButton\.setAttribute\('aria-expanded', String\(!sectionsList\.hidden\)\);/);
    assert.match(open, /if \(!head\) return;\s*sectionsList\.hidden = true; \/\/ [^\n]*\s*sectionsButton\.setAttribute\('aria-expanded', 'false'\);/,
        'picked: the list closes, the answer gets the room');
    assert.match(open, /if \(scrollsAlone\(responseBox\)\) \{[^\n]*\s*const label = sectionsButton\.closest\('\.section-label'\);\s*el\.modalBody\.scrollTop \+= label\.getBoundingClientRect\(\)\.top - el\.modalBody\.getBoundingClientRect\(\)\.top - 8;/,
        'its box at the top of the popup, the Sections button right over it');
    assert.match(open, /\s+landOn\(el\.modalBody, responseBox, head\);/);
    assert.match(open, /const head = item && answerHeadings\(responseBox\)\.elements\[Number\(item\.dataset\.section\)\];/,
        'the heading of the section picked');
    // Read on one page: the sections move with the question being read, the one being read marked as the page scrolls
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /const item = reader\.chaptersOnly \? null\s*: list\.querySelector\(`\.read-toc-item\[data-read-go="\$\{reader\.current\}"\]`\);/);
    assert.match(reader, /item\.insertAdjacentHTML\('afterend', html\);/);
    assert.match(reader, /chaptersOnly\.hidden = !reader\.starts\.length; \/\/ [^\n]*\s*placeSections\(\);/, 'drawn with the outline');
    assert.match(reader, /\?\.setAttribute\('aria-current', 'true'\);\s*placeSections\(\);\s*revealCurrent\(\);/,
        'moved with the question being read');
    assert.match(reader, /list\.querySelector\('\[aria-current="true"\]'\)\?\.removeAttribute\('aria-current'\);/);
    assert.match(reader, /const tops = heads\[0\]\?\.getClientRects\(\)\.length \? heads\.map\(h => h\.getBoundingClientRect\(\)\.top\) : \[\];/,
        'a folded answer: no section is being read');
    assert.match(reader, /button\.setAttribute\('aria-current', 'location'\);/);
    assert.match(reader, /markSection\(\);\s*\/\/ the next part loads before the end of the page is reached/);
    assert.match(reader, /for \(let fold = head\.closest\('details'\); fold; fold = fold\.parentElement\?\.closest\('details'\)\) \{\s*fold\.open = true;/,
        'a folded answer, or a question set aside, opens');
    assert.match(reader, /landOn\(main, null, head\);/);
    assert.match(reader, /const section = e\.target\.closest\('\[data-section\]'\);/);
    assert.match(reader, /if \(section\) goToSection\(reader\.current, Number\(section\.dataset\.section\)\);/,
        'a section picked goes to its heading, not to the top of its question');
    assert.match(reader, /const head = answerHeadings\(answerBox\(pos\)\)\.elements\[index\];/);
    assert.match(reader, /const answerBox = pos => turnAt\(pos\)\?\.querySelector\('\.read-answer\.md'\);/,
        'the headings of the answer, not of its question');
    assert.match(reader, /list\.querySelector\('\.read-toc-sections'\)\?\.remove\(\);\s*reader\.section = -1;/,
        'moved to another question, its section is marked even at the same number');
    assert.match(reader, /if \(r\.top < frame\.top\) list\.scrollTop -= frame\.top - r\.top;\s*else if \(r\.bottom > frame\.bottom\) list\.scrollTop \+= r\.bottom - frame\.bottom;/,
        'the section marked stays in view in the outline');
    assert.match(STYLES, /\.section-d1 \{ padding-left: 22px; \}/);
    assert.match(STYLES, /\.section-d2 \{ padding-left: 36px; \}/);
    assert.match(STYLES, /\.section-item\[aria-current="location"\] \{[^}]*box-shadow: inset 3px 0 0 var\(--teal-300\)/);
    assert.match(STYLES, /\.read-toc-sections \{[^}]*border-left: 2px solid var\(--teal-100\)/);
});

// ---------------------------------------------------------------- name a question

test('Name a question: a list shows its name in place of its first words, an open chat its name as the title', () => {
    const { listedQuestion, chatTitle, QUESTION_NAME_MAX } = render;
    assert.equal(listedQuestion({ prompt: 'How do I retry?', questionName: '  Retries ' }), 'Retries');
    assert.equal(listedQuestion({ prompt: 'How do I retry?', questionName: null }), 'How do I retry?');
    assert.equal(listedQuestion({ prompt: 'How do I retry?', questionName: '   ' }), 'How do I retry?');
    assert.equal(listedQuestion({ prompt: 'How do I retry?' }), 'How do I retry?');
    assert.equal(chatTitle({ id: 42, questionName: 'Retries' }), 'Retries');
    assert.equal(chatTitle({ id: 42, questionName: null }), 'Prompt #42');
    assert.equal(chatTitle({ id: 42, questionName: ' ' }), 'Prompt #42');
    const java = readFileSync(resolve(STATIC, '../../java/com/kvn/promptstore/prompt/PromptService.java'), 'utf8');
    assert.match(java, /static final int MAX_QUESTION_NAME = MAX_CHAPTER;/);
    assert.match(java, /static final int MAX_CHAPTER = 200;/);
    assert.equal(QUESTION_NAME_MAX, 200, 'as the server');
});

test('Name a question: the outline lists a named question by its name, marked as one, its words still filtered', () => {
    const { readerOutlineHtml, readerFilter } = render;
    const items = [{ ...CHAPTERED[0] }, { ...CHAPTERED[1], questionName: 'T1 <i>' }, { ...CHAPTERED[2] }];
    const html = readerOutlineHtml(items, 2, 'UTC').replace(/\s+/g, ' ');
    const named = /<button type="button" class="thread-item read-toc-item read-toc-named" data-read-go="2" aria-current="true">([\s\S]*?)<\/button>/
        .exec(html);
    assert.ok(named, html);
    assert.ok(named[1].includes('<span class="thread-q">T1 &lt;i&gt;</span>') && !html.includes('<i>'), named[1]);
    assert.ok(!named[1].includes('What is T1?'), 'its name in place of its words');
    assert.ok(html.includes('class="thread-item read-toc-item" data-read-go="1">'), html);
    assert.ok(html.includes('<span class="thread-q">How does MRI work?</span>'), html);
    const aside = readerOutlineHtml([{ ...items[1], setAsideAt: '2026-12-02T00:00:00Z' }], 2, 'UTC');
    assert.ok(aside.includes('class="thread-item read-toc-item read-toc-aside read-toc-named"'), aside);
    const relaxed = [{ ...CHAPTERED[0] }, { ...CHAPTERED[1], questionName: 'Relaxation times' }, { ...CHAPTERED[2] }];
    assert.deepEqual(readerFilter(relaxed, 'relaxation').map(i => i.position), [2]);
    assert.deepEqual(readerFilter(relaxed, 'T1').map(i => i.position), [2], 'its own words still count');
    assert.deepEqual(readerFilter(relaxed, 'relaxation what').map(i => i.position), [2], 'words of both count');
});

test('Name a question: on one page its heading says its name, with Rename; an unnamed one offers Name it', () => {
    const { readerTurnHtml, questionHeadingHtml, QUESTION_NAME_TITLE } = render;
    assert.equal(questionHeadingHtml(3, null), 'Question 3');
    assert.equal(questionHeadingHtml(3, ' '), 'Question 3');
    assert.equal(questionHeadingHtml(3, ' Retries <b> '), 'Question 3: <span class="read-qname">Retries &lt;b&gt;</span>');
    const named = readerTurnHtml({ ...READ_TURN, questionName: 'Retries <b>' }, 'UTC').replace(/\s+/g, ' ');
    assert.ok(named.includes('id="read-q-3" tabindex="-1">Question 3: <span class="read-qname">Retries &lt;b&gt;</span></h4>'),
        named);
    assert.ok(!named.includes('<b>'), named);
    const tag = html => /<button type="button" class="text-btn read-name-btn"[^>]*>[^<]*<\/button>/.exec(html)?.[0] ?? '';
    assert.ok(tag(named).endsWith('>Rename</button>'), named);
    const plain = readerTurnHtml(READ_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(plain.includes('id="read-q-3" tabindex="-1">Question 3</h4>'), plain);
    const offer = tag(plain);
    assert.ok(offer.endsWith('>Name it</button>'), plain);
    assert.ok(offer.includes('data-read-name="3"') && offer.includes('aria-describedby="read-q-3"'), offer);
    assert.ok(offer.includes('aria-keyshortcuts="F2"') && offer.includes(`title="${QUESTION_NAME_TITLE}"`), offer);
    assert.equal(QUESTION_NAME_TITLE, 'Give this question a short name of its own, listed in place of its first words (F2)');
    assert.ok(plain.indexOf('read-name-btn') < plain.indexOf('read-chapter-new'), 'before New chapter');
    assert.ok(plain.indexOf('id="read-q-3"') < plain.indexOf('read-name-btn'), 'after its heading');
});

test('Name a question: the box to name it, what is said after, and F2 in an open chat and while reading', () => {
    const { questionNameFormHtml, renamedMessage, SHORTCUTS } = render;
    const form = questionNameFormHtml(3).replace(/\s+/g, ' ');
    assert.ok(form.startsWith('<form class="qname-form">'), form);
    assert.ok(form.includes('name="question-name"') && form.includes('maxlength="200"'), form);
    assert.ok(!form.includes('required'), 'an empty box takes the name away');
    assert.ok(form.includes('aria-label="Name of question 3"'), form);
    assert.ok(form.includes('placeholder="A short name, e.g. Report of December 1"'), form);
    assert.ok(form.includes('<button type="submit" class="btn btn-primary btn-sm">Save</button>'), form);
    assert.ok(form.includes('<button type="button" class="btn btn-outline btn-sm" data-name-cancel>Cancel</button>'), form);
    assert.ok(questionNameFormHtml().includes('aria-label="Name of this question"'), 'the open chat\'s');
    assert.equal(renamedMessage('Retries'), 'Named “Retries”');
    assert.equal(renamedMessage(null), 'Name removed');
    const open = SHORTCUTS.find(group => group.where === 'In an open chat');
    assert.ok(open.keys.some(k => k.keys.join() === 'F2' && /^Name the question/.test(k.what)), JSON.stringify(open));
    const reading = SHORTCUTS.find(group => group.where === 'Reading a conversation');
    assert.ok(reading.keys.some(k => k.keys.join() === 'F2' && /^Name the question you are reading/.test(k.what)
        && /outline/.test(k.what)), JSON.stringify(reading));
});

test('Name a question: read aloud, its heading says its name too', () => {
    const { readerListenParts } = render;
    assert.deepEqual(readerListenParts({ n: 3, questionName: 'Retries' }).slice(0, 2),
        [{ cue: 'Question 3: Retries.', at: 'number' }, { read: 'question' }]);
    assert.equal(readerListenParts({ n: 3, questionName: 'Why retry?' })[0].cue, 'Question 3: Why retry?');
    assert.equal(readerListenParts({ n: 3, questionName: '  ' })[0].cue, 'Question 3.');
    assert.deepEqual(readerListenParts({ n: 3, chapter: 'Basics', questionName: 'Retries' }).slice(0, 2),
        [{ cue: 'Chapter: Basics.', at: 'chapter' }, { cue: 'Question 3: Retries.', at: 'number' }]);
});

test('Name a question: the open chat, the outline and F2 name it, and every list shows the name at once', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /nameQuestion: \(id, title\) => request\('PUT', `\/api\/prompts\/\$\{id\}\/question-name`, \{ title \}\),/);
    // an open chat: its title, Name it first in the Prompt line, its box under that line
    const open = functionSource(app, 'async function openPrompt(');
    assert.match(open, /title: chatTitle\(entry\),/);
    assert.match(open, /<div class="section-label">Prompt <span><button class="text-btn" data-qname aria-keyshortcuts="F2"\s+title="\$\{QUESTION_NAME_TITLE\}">\$\{entry\.questionName \? 'Rename' : 'Name it'\}<\/button>/);
    assert.match(open, /bindQuestionName\(body\.querySelector\('\[data-qname\]'\), chat\);/);
    const bind = functionSource(app, 'function bindQuestionName(');
    assert.match(bind, /if \(!box\.value\.trim\(\) && !was\) return close\(\); \/\/ nothing to take away/);
    assert.match(bind, /saved = await api\.nameQuestion\(entry\.id, box\.value\);/);
    assert.match(bind, /entry\.questionName = saved\.questionName;\s*el\.modalTitle\.textContent = chatTitle\(entry\);/);
    assert.match(bind, /button\.textContent = saved\.questionName \? 'Rename' : 'Name it';/);
    assert.match(bind, /const item = chat\.thread\?\.items\.find\(i => i\.id === entry\.id\);\s*if \(item\) item\.questionName = saved\.questionName;/,
        'the list of questions draws the new name');
    assert.match(bind, /const was = String\(entry\.questionName \?\? ''\)\.trim\(\);\s*box\.value = was;/,
        'Rename starts from the name; emptied, it takes the name away');
    assert.match(bind, /if \(listed && item\) listed\.textContent = listedQuestion\(item\);/);
    assert.match(bind, /toast\(renamedMessage\(saved\.questionName\)\);/);
    assert.match(bind, /label\.after\(form\);/);
    assert.match(bind, /if \(e\.key === 'Escape'\) \{\s*e\.preventDefault\(\); \/\/ [^\n]*\s*close\(\);/);
    const thread = functionSource(app, 'async function showThread(');
    assert.match(thread, /if \(chat\) chat\.thread = thread;/);
    assert.match(thread, /<span class="thread-q">\$\{\s*escapeHtml\(listedQuestion\(item\)\)\}<\/span>/);
    // one page: the button, F2 (the question picked in the outline, the one with the keys, the one being read)
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /const naming = e\.target\.closest\('\[data-read-name\]'\);\s*if \(naming\) return openNameForm\(Number\(naming\.dataset\.readName\), \{ opener: naming \}\);/);
    assert.match(reader, /root\.addEventListener\('reader-name', async e => \{/);
    assert.match(reader, /const picked = e\.detail\?\.closest\?\.\('\.read-toc-item\[data-read-go\]'\);/);
    assert.match(reader, /await go\(pos\);\s*return openNameForm\(pos, \{ outline: !small\(\) \}\);/);
    assert.match(reader, /saved = await api\.nameQuestion\(Number\(turn\.dataset\.id\), box\.value\);/);
    assert.match(reader, /closeNameForm\(\);\s*nameChanged\(pos, saved\.questionName\);\s*back\(\)\.focus\(\{ preventScroll: true \}\);\s*toast\(renamedMessage\(saved\.questionName\)\);/,
        'the keys go back, and the page says what it did');
    assert.match(reader, /if \(!box\.value\.trim\(\) && !was\) return closeNameForm\(back\(\)\); \/\/ nothing to take away/);
    assert.match(reader, /const was = turn\.querySelector\('\.read-qname'\)\?\.textContent \?\? '';\s*box\.value = was;/,
        'Rename starts from the name; emptied, it takes the name away');
    assert.match(reader, /turn\.querySelector\('\.read-name-btn'\)\.hidden = true; \/\/ the box is its Name it/);
    assert.match(reader, /nameForm\.closest\('\.read-turn'\)\?\.querySelector\('\.read-name-btn'\)\?\.removeAttribute\('hidden'\);/,
        'the button is back once the box closes');
    assert.match(reader, /if \(e\.key === 'Escape'\) \{\s*e\.preventDefault\(\); \/\/ the name stays as it was; the page stays open\s*closeNameForm\(back\(\)\);/);
    assert.match(reader, /renderOutline\(\);\s*\};\s*let nameForm = null;/, 'the outline drawn again with the name');
    assert.match(reader, /if \(picked && list\.contains\(picked\)\) \{/, 'a line still in the outline');
    assert.match(reader, /if \(item\) item\.questionName = name;/, 'the outline');
    assert.match(reader, /if \(data\) data\.questionName = name;/, 'the page drawn again');
    assert.match(reader, /turn\.querySelector\('\.read-n'\)\.innerHTML = questionHeadingHtml\(pos, name\);/);
    assert.match(reader, /turn\.querySelector\('\.read-name-btn'\)\.textContent = name \? 'Rename' : 'Name it';/);
    assert.match(reader, /\(fromOutline \? list\.querySelector\(`\.read-toc-item\[data-read-go="\$\{pos\}"\]`\) : null\)/,
        'named from the outline: back to its line there');
    // F2 anywhere: the reader first, else the open chat's Name it
    assert.match(app, /if \(e\.key === 'F2' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey && !e\.shiftKey/);
    assert.match(app, /reading\.dispatchEvent\(new CustomEvent\('reader-name', \{ detail: document\.activeElement \}\)\);/);
    assert.match(app, /const naming = document\.querySelector\('dialog\[open\] \[data-qname\]:not\(\[hidden\]\)'\);/);
    // read aloud: the heading's name
    assert.match(app, /questionName: turn\.querySelector\('\.read-qname'\)\?\.textContent \?\? '',/);
    assert.match(STYLES, /\.read-toc-named \.thread-q \{[^}]*font-weight: 600/);
    assert.match(STYLES, /\.read-qname \{[^}]*font-weight: 600/);
    assert.match(STYLES, /\.qname-form \{[^}]*display: flex/);
});

// pin to top

test('Pin to top: what the button, the messages and the sidebar say', () => {
    const { pinButtonState, pinnedToTopText, pinnedName, pinnedSideTitle } = render;
    assert.deepEqual(pinButtonState(false), { label: 'Pin to top', title: 'Pin this conversation to the top: listed '
        + 'under Pinned in the sidebar, one click away, and first among the conversations of its workspace' });
    assert.deepEqual(pinButtonState(true), { label: 'Pinned to top',
        title: 'Listed under Pinned in the sidebar: press to unpin it' });
    assert.equal(pinnedToTopText(3, true), 'This conversation is pinned to the top: it\'s under Pinned in the sidebar');
    assert.equal(pinnedToTopText(1, true), 'This chat is pinned to the top: it\'s under Pinned in the sidebar');
    assert.equal(pinnedToTopText(2, false), 'This conversation is no longer pinned to the top');
    assert.equal(pinnedToTopText(1, false), 'This chat is no longer pinned to the top');
    assert.equal(pinnedName({ title: ' Tomatoes ', question: 'When should tomatoes be cut back?' }), 'Tomatoes');
    assert.equal(pinnedName({ title: null, question: '  Plan the beds\nfor spring' }), 'Plan the beds',
        'a session or a chat alone: its first question\'s first line');
    assert.equal(pinnedName({ title: '  ', question: ' \n ' }), 'Untitled question');
    assert.equal(pinnedSideTitle({ title: 'Tomatoes', question: 'x', workspace: 'garden', questions: 12 }),
        'Tomatoes\ngarden · 12 questions');
    assert.equal(pinnedSideTitle({ title: null, question: 'Order seeds', workspace: 'allotment', questions: 1 }),
        'Order seeds\nallotment · 1 question');
});

test('Pin to top: a pinned conversation opens where it was being read, else at its last question', () => {
    const { pinnedOpening } = render;
    const long = { firstId: 5, lastId: 9, questions: 3 };
    assert.deepEqual(pinnedOpening(long, null), { reader: true, id: 9, last: true, resume: null });
    const place = { kind: 'read', id: 7, conv: 5, n: 2, total: 3, field: 'response', block: 4, t: 1 };
    assert.deepEqual(pinnedOpening(long, { places: { 'read:5': place }, last: 'read:5' }),
        { reader: true, id: 7, last: false, resume: place });
    assert.deepEqual(pinnedOpening(long, { places: { 'chat:5': { kind: 'chat', id: 5 } }, last: null }),
        { reader: true, id: 9, last: true, resume: null }, 'a place in one chat of it is not the conversation\'s');
    const alone = { firstId: 4, lastId: 4, questions: 1 };
    const spot = { kind: 'chat', id: 4, field: 'response', block: 2, t: 1 };
    assert.deepEqual(pinnedOpening(alone, { places: { 'chat:4': spot }, last: 'chat:4' }),
        { reader: false, id: 4, last: false, resume: spot });
    assert.deepEqual(pinnedOpening(alone, { places: {}, last: null }),
        { reader: false, id: 4, last: false, resume: null });
});

test('Pin to top: a conversation card has the button, pressed while pinned', () => {
    const { conversationCardHtml } = render;
    const off = conversationCardHtml(CONVERSATION, 'UTC').replace(/\s+/g, ' ');
    assert.ok(off.includes('<button type="button" class="text-btn pin-btn" data-act="pin-conv" data-id="12" '
        + 'aria-pressed="false" aria-describedby="conv-12" title="Pin this conversation to the top: listed under '
        + 'Pinned in the sidebar, one click away, and first among the conversations of its workspace">Pin to top'
        + '</button>'), off);
    const on = conversationCardHtml({ ...CONVERSATION, pinnedAt: '2026-12-10T07:00:00Z' }, 'UTC')
        .replace(/\s+/g, ' ');
    assert.ok(on.includes('data-act="pin-conv" data-id="12" aria-pressed="true"'), on);
    assert.ok(on.includes('>Pinned to top</button>'), on);
    assert.ok(on.includes('<span class="sr-only">Pinned to top. </span>'), 'said first to a screen reader');
});

test('Pin to top: the sidebar\'s Pinned list, the buttons, T and Quick actions', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.ok(app.includes("pinChat: id => request('PUT', `/api/prompts/${id}/pinned`),"));
    assert.ok(app.includes("unpinChat: id => request('DELETE', `/api/prompts/${id}/pinned`),"));
    assert.ok(app.includes("pinnedConversations: () => request('GET', '/api/conversations/pinned'),"));
    // the list loads with the workspaces, at the top of the sidebar, hidden while nothing is pinned
    assert.match(functionSource(app, 'async function refreshWorkspaces('),
        /api\.pinnedConversations\(\)\.catch\(\(\) => state\.pinned\)/);
    assert.match(page, /<section class="side-section" id="pinned-section" hidden>\s*<div class="side-title">\s*<button type="button" class="side-fold" data-fold="pinned"[^>]*>.*?>Pinned<\/span>.*?<\/button>\s*<button [^>]*id="pinned-newest"[^>]*>Newest first<\/button>\s*<\/div>\s*<ul class="side-list" id="pinned-list"><\/ul>\s*<\/section>\s*<section class="side-section">\s*<div class="side-title">\s*<button type="button" class="side-fold" data-fold="workspaces"[^>]*>.*?>Workspaces<\/span>/);
    const sidebar = functionSource(app, 'function renderSidebar(');
    assert.match(sidebar, /el\.pinnedSection\.hidden = !state\.pinned\?\.items\?\.length;/);
    assert.match(sidebar, /sideItem\(\{ name: pinnedName\(p\), count: null, unpin: true, color: wsColorOf\(p\.workspace\),/);
    assert.match(sidebar, /title: pinnedSideTitle\(p\), active: false, data: \{ pinned: p\.firstId \},/);
    assert.match(functionSource(app, 'function sideItem('), /<span class="side-actions">\$\{\s*order \? pinOrderButtonsHtml\(name, order\.at, order\.total, MAC, order\.action\) : ''\}\$\{\s*unpin \? unpinButtonHtml\(name\) : ''\}/);
    assert.equal(render.unpinButtonHtml('Beds <& paths>'), '<button class="icon-btn" data-action="unpin" '
        + 'title="Unpin from the top: the conversation stays" aria-label="Unpin Beds &lt;&amp; paths&gt; from the '
        + 'top">×</button>');
    assert.match(app, /for \(const list of \[el\.pinnedList, el\.workspaceList, el\.savedList,/, 'Enter opens it');
    assert.match(app, /el\.pinnedList\.addEventListener\('click', onPinnedClick\);/);
    const click = functionSource(app, 'function onPinnedClick(');
    assert.match(click, /const pinned = item && state\.pinned\?\.items\?\.find\(p => p\.firstId === Number\(item\.dataset\.pinned\)\);/,
        'found again by its first chat, as the entry keeps it');
    assert.match(click, /if \(event\.target\.closest\('\[data-action="unpin"\]'\)\) return unpinFromSidebar\(item, pinned\);/);
    assert.match(click, /openPinned\(pinned\);/);
    const unpin = functionSource(app, 'async function unpinFromSidebar(');
    assert.match(unpin, /const next = item\.nextElementSibling \?\? item\.previousElementSibling;/);
    assert.match(unpin, /await setConversationPinned\(pinned\.firstId, false\);/);
    assert.match(unpin, /\(el\.pinnedList\.querySelector\(`\.side-item\[data-pinned="\$\{next\?\.dataset\.pinned\}"\]`\) \?\? el\.q\)\.focus\(\);/,
        'the keys go on to the next one, else to the search box');
    // renamed in an open chat: the sidebar's Pinned list says the new name
    assert.match(functionSource(app, 'function bindRename('),
        /runSearch\(\{ keepSelection: true \}\); \/\/ the cards behind show the new name\s*if \(state\.pinned\?\.items\?\.length\) refreshPinned\(\); \/\/ and so does the sidebar's Pinned list/);
    const reload = functionSource(app, 'async function refreshPinned(');
    assert.match(reload, /state\.pinned = await api\.pinnedConversations\(\)\.catch\(\(\) => state\.pinned\);\s*renderSidebar\(\);/);
    const open = functionSource(app, 'function openPinned(');
    assert.match(open, /const o = pinnedOpening\(pinned, storedReading\(\)\);/);
    assert.match(open, /if \(o\.reader\) return openReader\(o\.id, \{ last: o\.last, resume: o\.resume \}\);/);
    assert.match(open, /return openPrompt\(o\.id, \{ resume: o\.resume, focusTitle: true \}\);/);
    // the button: in the open chat, on one page, on the cards
    const make = functionSource(app, 'function pinButton(');
    assert.match(make, /`\$\{className\} pin-btn`/);
    assert.ok(make.includes("e => setConversationPinned(id, e.currentTarget.getAttribute('aria-pressed') !== 'true')"));
    assert.match(make, /'aria-keyshortcuts': 'T'/);
    assert.match(make, /, 'top'\);/, 'its icon');
    const sync = functionSource(app, 'function syncPinButtons(');
    assert.match(sync, /document\.querySelectorAll\(`\.pin-btn\[data-id="\$\{id\}"\]`\)/);
    assert.match(sync, /b\.setAttribute\('aria-pressed', String\(on\)\);/);
    assert.match(sync, /\(b\.querySelector\('\.label'\) \?\? b\)\.textContent = words\.label;/, 'a card\'s has no icon');
    const set = functionSource(app, 'async function setConversationPinned(');
    assert.match(set, /done = await \(on \? api\.pinChat\(id\) : api\.unpinChat\(id\)\);/);
    assert.match(set, /syncPinButtons\(id, on\);/);
    assert.match(set, /state\.pinned = await api\.pinnedConversations\(\)\.catch\(\(\) => state\.pinned\);/);
    assert.match(set, /if \(state\.view === 'conversations'\) await runSearch\(\{ keepSelection: true \}\);\s*else renderSidebar\(\);/,
        'the list puts it first, or the sidebar lists it');
    assert.ok(set.includes('if (on) undoToast(pinnedToTopText(done.chats, true), () => setConversationPinned(id, '
        + 'false));'), 'Undo unpins it');
    assert.match(set, /else toast\(pinnedToTopText\(done\.chats, false\)\);/);
    assert.match(set, /const card = document\.activeElement\?\.closest\?\.\('\.conv-card'\);/);
    assert.match(set, /el\.results\.querySelector\(`\.conv-card\[data-first="\$\{card\.dataset\.first\}"\] \.pin-btn`\)\?\.focus\(\);/,
        'a card moved to the top keeps the keys');
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /const pin = pinButton\(id, part\.pinned, 'btn btn-outline btn-sm read-pin'\);/);
    assert.match(reader, /root\.querySelector\('\.read-top-btns'\)\.prepend\(pin, aiPin, aiHide\);/);
    const chat = functionSource(app, 'async function openPrompt(');
    assert.match(chat, /const pin = pinButton\(entry\.id, Boolean\(entry\.pinnedAt\), 'btn btn-outline btn-sm'\);/);
    assert.match(chat, /body\.querySelector\('\.detail-meta'\)\.append\(pin, aiPin, aiHide\);/);
    assert.match(functionSource(app, 'function onConversationCardClick('),
        /if \(act === 'pin-conv'\) \{\s*const pin = event\.target\.closest\('\.pin-btn'\);\s*return setConversationPinned\(Number\(card\.dataset\.first\), pin\.getAttribute\('aria-pressed'\) !== 'true'\);/);
    // T in an open chat and on one page; Quick actions lists the button by its key, and the pinned ones by name
    assert.match(app, /if \(e\.key\.toLowerCase\(\) === 't' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey/);
    assert.match(app, /const pin = document\.querySelector\('dialog\[open\] \.pin-btn\[aria-keyshortcuts="T"\]'\);/);
    assert.match(app, /\{ keys: \['T'\], what: 'Pin its conversation to the top of the sidebar, or unpin it' \}/);
    assert.match(app, /\{ keys: \['T'\], what: 'Pin the conversation to the top of the sidebar, or unpin it' \}/);
    assert.match(functionSource(app, 'function finderSnapshot('), /pinned: state\.pinned\?\.items \?\? \[\],/);
    const entries = functionSource(app, 'function finderEntries(');
    assert.match(entries, /for \(const p of s\.pinned \?\? \[\]\) \{\s*add\('Pinned', pinnedName\(p\), \{ pinned: p\.firstId \}, \{ words: 'pinned top conversation',/);
    assert.match(functionSource(app, 'function finderAction('),
        /if \(a\.pinned !== undefined\) \{\s*const pinned = state\.pinned\?\.items\?\.find\(p => p\.firstId === a\.pinned\);\s*return pinned && openPinned\(pinned\);/);
    assert.match(app, /^    top: '<svg class="icon top-icon" viewBox="0 0 24 24"/m, 'its icon: an arrow to the top');
    assert.ok(STYLES.includes('.pin-btn[aria-pressed="true"] { border-color: var(--fill); background: var(--fill); '
        + 'color: var(--on-fill); }'), 'filled while pinned');
    assert.match(STYLES, /\.detail-meta \.pin-btn \{ margin-left: auto; \}/);
    assert.match(STYLES, /\.detail-meta \.pin-btn \+ \.ai-pin-btn \{ margin-left: 0; \}/);
    assert.match(STYLES, /\.top-pinned-mark \{[^}]*margin-right: 6px;[^}]*color: var\(--teal-700\); \}/,
        'the mark on a card: apart from the conversation\'s icon, in the teal of the other marks');
});

test('Pinned order: the buttons, where a move goes, and what a screen reader hears', () => {
    const { pinOrderButtonsHtml, pinnedTarget, pinnedReordered, pinMovedText, pinnedDropAfter, pinnedDropPlace } = render;
    const middle = pinOrderButtonsHtml('Beds <& paths>', 1, 3, false);
    assert.ok(middle.startsWith('<button class="icon-btn" data-action="pin-up" title="Move up (Alt+↑); with Shift, '
        + 'to the top" aria-label="Move Beds &lt;&amp; paths&gt; up" aria-keyshortcuts="Alt+ArrowUp"><svg'), middle);
    assert.ok(middle.includes('<button class="icon-btn" data-action="pin-down" title="Move down (Alt+↓); with Shift, '
        + 'to the bottom" aria-label="Move Beds &lt;&amp; paths&gt; down" aria-keyshortcuts="Alt+ArrowDown"><svg'), middle);
    assert.ok(!middle.includes('aria-disabled'), 'room both ways');
    assert.match(pinOrderButtonsHtml('Beds', 0, 3, false), /data-action="pin-up"[^>]* aria-disabled="true">/, 'the top');
    assert.match(pinOrderButtonsHtml('Beds', 2, 3, false), /data-action="pin-down"[^>]* aria-disabled="true">/,
        'the bottom');
    assert.equal(pinOrderButtonsHtml('Beds', 2, 3, false).match(/aria-disabled/g).length, 1);
    assert.match(pinOrderButtonsHtml('Beds', 1, 3, true), /title="Move up \(⌥↑\); with Shift, to the top"/, 'a Mac');

    assert.equal(pinnedTarget(2, 5, 'up'), 1);
    assert.equal(pinnedTarget(2, 5, 'down'), 3);
    assert.equal(pinnedTarget(2, 5, 'top'), 0);
    assert.equal(pinnedTarget(2, 5, 'bottom'), 4);
    assert.equal(pinnedTarget(0, 5, 'up'), 0, 'no further than the top');
    assert.equal(pinnedTarget(4, 5, 'down'), 4, 'no further than the bottom');

    const ids = [11, 12, 13, 14];
    assert.deepEqual(pinnedReordered(ids, 3, 0), [14, 11, 12, 13]);
    assert.deepEqual(pinnedReordered(ids, 0, 2), [12, 13, 11, 14]);
    assert.deepEqual(pinnedReordered(ids, 1, 2), [11, 13, 12, 14]);
    assert.deepEqual(ids, [11, 12, 13, 14], 'the list itself stays as it was');

    assert.equal(pinMovedText('up', 3, 2, 5), 'Moved up: 2 of 5');
    assert.equal(pinMovedText('down', 3, 4, 5), 'Moved down: 4 of 5');
    assert.equal(pinMovedText('top', 4, 1, 5), 'Moved to the top: 1 of 5');
    assert.equal(pinMovedText('bottom', 1, 5, 5), 'Moved to the bottom: 5 of 5');
    assert.equal(pinMovedText('up', 1, 1, 5), 'Already at the top');
    assert.equal(pinMovedText('bottom', 5, 5, 5), 'Already at the bottom');
    assert.equal(pinMovedText('drag', 4, 2, 5), 'Moved to 2 of 5');

    const rect = { top: 100, height: 30 };
    assert.equal(pinnedDropAfter(rect, 110), false, 'the upper half: before it');
    assert.equal(pinnedDropAfter(rect, 120), true, 'the lower half: after it');
    assert.equal(pinnedDropPlace(3, 0, false), 0, 'dragged up, before the first');
    assert.equal(pinnedDropPlace(0, 2, true), 2, 'dragged down, after the third');
    assert.equal(pinnedDropPlace(0, 2, false), 1, 'dragged down, before the third');
    assert.equal(pinnedDropPlace(2, 1, true), 2, 'dropped just after the one above it: no move');
});

test('Pinned order: "Newest first" shows only while the order is your own', () => {
    const { pinsInOwnOrder, PINNED_NEWEST_TEXT } = render;
    const a = { firstId: 4, pinnedAt: '2026-12-10T08:00:00Z' };
    const b = { firstId: 7, pinnedAt: '2026-12-10T09:00:00.25Z' };
    const c = { firstId: 9, pinnedAt: '2026-12-10T09:00:00Z' };
    assert.equal(pinsInOwnOrder([b, c, a]), false, 'the newest pin first');
    assert.equal(pinsInOwnOrder([c, b, a]), true);
    assert.equal(pinsInOwnOrder([a, b, c]), true);
    assert.equal(pinsInOwnOrder([a]), false);
    assert.equal(pinsInOwnOrder([]), false);
    const same = { firstId: 2, pinnedAt: '2026-12-10T08:00:00Z' };
    assert.equal(pinsInOwnOrder([a, same]), false, 'pinned at the same moment: the later chat first, as the list does');
    assert.equal(pinsInOwnOrder([same, a]), true);
    assert.equal(PINNED_NEWEST_TEXT,
        'The pinned conversations are back in the order you pinned them, the newest first');
});

test('Pinned order: the sidebar\'s buttons, Alt+arrows, dragging and Newest first are wired', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.ok(app.includes("orderPinned: order => request('PUT', '/api/conversations/pinned/order', { order }),"));
    assert.ok(app.includes("newestPinFirst: () => request('DELETE', '/api/conversations/pinned/order'),"));
    assert.match(page, /<button type="button" class="text-btn side-title-btn" id="pinned-newest" hidden\s+title="Put the pinned conversations back in the order you pinned them, the newest first">Newest first<\/button>/);
    assert.match(app, /pinnedNewest: \$\('#pinned-newest'\),/);
    const sidebar = functionSource(app, 'function renderSidebar(');
    assert.match(sidebar, /el\.pinnedNewest\.hidden = !pinsInOwnOrder\(pinned\);/);
    assert.match(sidebar, /el\.pinnedList\.replaceChildren\(\.\.\.pinned\.map\(\(p, i\) =>/);
    assert.match(sidebar, /order: pinned\.length > 1 \? \{ at: i, total: pinned\.length \} : null \}\)\)\);/,
        'one pinned alone has nowhere to go');
    const side = functionSource(app, 'function sideItem(');
    assert.match(side, /unpin = false, order = null \}\) \{/);
    assert.match(side, /if \(order\) li\.draggable = true;/);
    assert.match(side, /order \? pinOrderButtonsHtml\(name, order\.at, order\.total, MAC, order\.action\) : ''\}\$\{\s*unpin \? unpinButtonHtml\(name\) : ''\}/,
        'before the ×');
    const click = functionSource(app, 'function onPinnedClick(');
    assert.match(click, /const move = event\.target\.closest\('\[data-action="pin-up"\], \[data-action="pin-down"\]'\);/);
    assert.match(click, /if \(move\) return movePinnedFrom\(move, pinned, event\.shiftKey, event\.detail === 0\);/,
        'Shift: to an end; a press from the keyboard keeps its focus ring');
    assert.ok(click.indexOf('unpinFromSidebar') < click.indexOf('movePinnedFrom'));
    assert.ok(click.indexOf('movePinnedFrom') < click.indexOf('openPinned(pinned)'), 'a move opens nothing');
    const from = functionSource(app, 'function movePinnedFrom(');
    assert.match(from, /const way = shift \? \(up \? 'top' : 'bottom'\) : \(up \? 'up' : 'down'\);/);
    assert.match(from, /focusOn: `\[data-action="\$\{button\.dataset\.action\}"\]`, keyboard/);
    const key = functionSource(app, 'function onPinnedKey(');
    assert.match(key, /if \(!event\.altKey \|\| event\.ctrlKey \|\| event\.metaKey \|\| \(event\.key !== 'ArrowUp' && event\.key !== 'ArrowDown'\)\) \{/);
    assert.match(key, /event\.preventDefault\(\);/);
    assert.match(key, /event\.shiftKey \? \(up \? 'top' : 'bottom'\) : \(up \? 'up' : 'down'\)/);
    assert.match(key, /\{ focusOn: action \? `\[data-action="\$\{action\}"\]` : null, keyboard: true \}/,
        'the keys stay on the entry, or on the button they were on');
    const move = functionSource(app, 'async function movePinned(');
    assert.match(move, /if \(from < 0 \|\| pinMoving\) return;/, 'one move at a time');
    assert.match(move, /if \(way !== 'drag'\) sayInList\(pinMovedText\(way, from \+ 1, from \+ 1, ids\.length\)\);/,
        'at an end it only says so');
    assert.match(move, /await api\.orderPinned\(pinnedReordered\(ids, from, target\)\);/);
    assert.match(move, /await showPinnedAgain\(\);/, 'shown again also after a refusal: as the list is now');
    assert.match(move, /\(control \?\? entry\)\?\.focus\(\{ focusVisible: keyboard \}\);/);
    assert.match(move, /entry\?\.classList\.add\('moved'\);/);
    assert.match(move, /sayInList\(pinMovedText\(way, from \+ 1, target \+ 1, ids\.length\)\);/);
    assert.match(functionSource(app, 'async function showPinnedAgain('),
        /state\.pinned = await api\.pinnedConversations\(\)\.catch\(\(\) => state\.pinned\);\s*if \(state\.view === 'conversations'\) await runSearch\(\{ keepSelection: true \}\);\s*else renderSidebar\(\);/,
        'the conversations list follows the order');
    for (const [type, handler] of [['keydown', 'onPinnedKey'], ['dragstart', 'onPinnedDragStart'],
        ['dragover', 'onPinnedDragOver'], ['drop', 'onPinnedDrop'], ['dragend', 'endPinnedDrag']]) {
        assert.ok(app.includes(`el.pinnedList.addEventListener('${type}', ${handler});`), type);
    }
    assert.match(app, /el\.pinnedNewest\.addEventListener\('click', pinnedNewestFirst\);/);
    const over = functionSource(app, 'function onPinnedDragOver(');
    assert.match(over, /if \(pinDrag === null \|\| !item\) return;\s*event\.preventDefault\(\);/, 'only a pinned one');
    assert.match(over, /item\.classList\.add\(pinnedDropAfter\(item\.getBoundingClientRect\(\), event\.clientY\) \? 'drop-after' : 'drop-before'\);/);
    const drop = functionSource(app, 'function onPinnedDrop(');
    assert.match(drop, /const to = pinnedDropPlace\(ids\.indexOf\(dragged\), ids\.indexOf\(Number\(item\.dataset\.pinned\)\),/);
    assert.match(drop, /movePinned\(dragged, 'drag', \{ to \}\);/);
    const newest = functionSource(app, 'async function pinnedNewestFirst(');
    assert.match(newest, /await api\.newestPinFirst\(\);/);
    assert.match(newest, /undoToast\(PINNED_NEWEST_TEXT, \(\) => restorePinnedOrder\(before\)\);/, 'with Undo');
    assert.match(newest, /el\.pinnedList\.querySelector\('\.side-item'\)\?\.focus\(\);/, 'the keys are not lost');
    const undo = functionSource(app, 'async function restorePinnedOrder(');
    assert.match(undo, /const order = ids\.filter\(id => pinned\.has\(id\)\);/, 'only the ones still pinned');
    assert.match(undo, /if \(order\.length\) await api\.orderPinned\(order\)/);
    assert.match(app, /\{ where: 'In the Pinned list of the sidebar', keys: \[\s*\{ keys: \['Alt\+ArrowUp', 'Alt\+ArrowDown'\],\s*what: 'Move the pinned conversation up or down; with Shift, to the top or the bottom' \},/);
    assert.match(STYLES, /\.side-actions \.icon-btn\[aria-disabled="true"\] \{ opacity: \.35; cursor: default; \}/);
    assert.match(STYLES, /\.side-item\.drop-before \{ box-shadow: inset 0 2px 0 var\(--teal-600\); \}/);
    assert.match(STYLES, /\.side-item\.drop-after \{ box-shadow: inset 0 -2px 0 var\(--teal-600\); \}/);
    assert.match(STYLES, /\.side-item\.moved \{ animation: card-moved 1\.2s ease-out; \}/);
    assert.match(STYLES, /@media \(prefers-reduced-motion: reduce\) \{\s*\.side-item\.moved \{ animation: none; \}/);
    assert.match(STYLES, /\.side-title-btn \{[^}]*text-transform: none; \}/, 'not in capitals like the title');
});

test('Checklists: what the progress line, the list and the sidebar say', () => {
    const { checklistProgress, checklistsStats, checklistSideTitle, CHECKLIST_SHOWS } = render;
    assert.equal(checklistProgress(4, 7), '3 of 7 done');
    assert.equal(checklistProgress(7, 7), '0 of 7 done');
    assert.equal(checklistProgress(0, 7), 'All 7 done');
    assert.equal(checklistProgress(0, 1), 'Done');
    assert.equal(checklistProgress(1, 1), '0 of 1 done');
    assert.equal(checklistProgress(0, 0), 'No items');
    assert.equal(checklistProgress(1, 1200), '1,199 of 1,200 done');
    assert.equal(checklistsStats({ total: 2, show: 'open' }), '2 answers with items left to do');
    assert.equal(checklistsStats({ total: 1, show: 'all', q: 'beds', workspace: 'garden' }),
        '1 answer with a checklist for “beds” in garden');
    assert.equal(checklistsStats({ total: 0, show: 'open' }), '0 answers with items left to do');
    assert.equal(checklistSideTitle({ open: 5, answers: 2, total: 3 }),
        'To-do lists from your answers, to tick off: 5 items left in 2 answers');
    assert.equal(checklistSideTitle({ open: 1, answers: 1, total: 1 }),
        'To-do lists from your answers, to tick off: 1 item left in 1 answer');
    assert.equal(checklistSideTitle({ open: 0, answers: 0, total: 3 }),
        'To-do lists from your answers, to tick off: all done');
    assert.equal(checklistSideTitle(null), 'To-do lists from your answers, to tick off: all done');
    assert.deepEqual(CHECKLIST_SHOWS, ['open', 'all'], 'the list starts with what is left to do');
});

test('Checklists: a card shows every item with a box to tick it off, labelled by its words', () => {
    const { checklistCardHtml, checklistTextHtml, wsChipHtml } = render;
    const answer = { id: 42, workspaceId: 1, workspace: 'garden', question: 'Plan the beds <b>& paths\nfor spring',
        questionName: null, conversationTitle: 'Garden plans', model: 'claude-opus-5-5',
        createdAt: '2026-12-01T09:00:00Z', total: 3, open: 2, items: [
            { position: 0, text: 'Buy **seeds** <now>', done: false, key: 'a1b2c3d4' },
            { position: 1, text: 'Dig the `bed`', done: true, key: '0f0f0f0f' },
            { position: 2, text: '', done: false, key: 'e3b0c442' }] };
    const card = checklistCardHtml(answer).replace(/\s+/g, ' ');
    assert.ok(card.includes(wsChipHtml('garden').replace(/\s+/g, ' ')), 'its workspace, with its colour');
    assert.ok(card.includes('Garden plans'), 'its conversation');
    assert.ok(card.includes('<div class="card-title checklist-name" id="cl-42" data-act="open-answer">Plan the beds '
        + '&lt;b&gt;&amp; paths</div>'), 'the question\'s first line, as text');
    assert.ok(card.includes('<button type="button" class="text-btn" data-act="open-answer" aria-describedby="cl-42">'
        + 'Open answer</button>'), card);
    assert.ok(card.includes('<p class="checklist-progress" data-progress="42">1 of 3 done</p>'), card);
    assert.ok(card.includes('<ul class="checklist" aria-labelledby="cl-42">'), 'the list is named by its question');
    assert.ok(card.includes('<li class="checklist-item"><label><input type="checkbox" data-tick data-id="42" '
        + 'data-position="0" data-key="a1b2c3d4"> <span class="checklist-text">Buy <strong>seeds</strong> '
        + '&lt;now&gt;</span></label></li>'), card);
    assert.ok(card.includes('<li class="checklist-item done"><label><input type="checkbox" data-tick data-id="42" '
        + 'data-position="1" data-key="0f0f0f0f" checked> <span class="checklist-text">Dig the <code>bed</code></span>'),
        card);
    assert.ok(card.includes('data-position="2" data-key="e3b0c442"> <span class="checklist-text"><span class="muted">'
        + '(no words)</span></span>'), 'an empty item still has its box: the places match the answer\'s');
    const named = checklistCardHtml({ ...answer, questionName: 'Spring beds' });
    assert.ok(named.includes('id="cl-42" data-act="open-answer">Spring beds</div>'), 'a question\'s own name first');
    assert.ok(checklistTextHtml('Read [the guide](https://example.com/guide)').startsWith('Read <a href="https://example.com/guide"'));
});

test('Checklists: the boxes of an answer are ticked off there only while they are its checklist', () => {
    const { pairChecklist } = render;
    const items = [{ position: 0 }, { position: 1 }, { position: 2 }];
    assert.equal(pairChecklist(3, items), true);
    assert.equal(pairChecklist(2, items), false, 'the page draws other boxes than PromptBackup read');
    assert.equal(pairChecklist(4, items), false);
    assert.equal(pairChecklist(2, items, true), true, 'an answer the page cuts short: its first items');
    assert.equal(pairChecklist(4, items, true), false);
    assert.equal(pairChecklist(0, []), false, 'nothing to tick');
});

test('Checklists: an empty list says why, and how to see the finished ones', () => {
    const { checklistsEmptyHtml } = render;
    const words = checklistsEmptyHtml({ q: 'seeds <b>', show: 'open', workspace: '' });
    assert.ok(words.includes('No checklist matches “seeds &lt;b&gt;”'), words);
    assert.ok(words.includes('data-suggest="checklists-all"'), 'look in the finished ones too');
    assert.ok(!checklistsEmptyHtml({ q: 'x', show: 'all', workspace: '' }).includes('data-suggest'));
    const done = checklistsEmptyHtml({ q: '', show: 'open', workspace: 'garden' }).replace(/\s+/g, ' ');
    assert.ok(done.includes('Nothing left to do here'), done);
    assert.ok(done.includes('in your answers in garden is ticked off'), done);
    assert.ok(done.includes('data-suggest="checklists-all">Show every checklist</button>'), done);
    const none = checklistsEmptyHtml({ q: '', show: 'all', workspace: '' });
    assert.ok(none.includes('No checklists yet'), none);
    assert.ok(none.includes('<code>- [ ] step</code>'), 'what a checklist looks like');
});

test('Checklists: wired into the list, the sidebar, the open chat, the reader and Quick actions', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.ok(app.includes("checklist: id => request('GET', `/api/prompts/${id}/checklist`),"));
    assert.match(app, /tickChecklist: \(id, position, key, done\) => request\('PUT', `\/api\/prompts\/\$\{id\}\/checklist\/\$\{position\}`,\s*\{ key, done \}\),/);
    assert.ok(app.includes("checklists: params => request('GET', `/api/checklists?${query(params)}`),"));
    assert.ok(app.includes("checklistSummary: () => request('GET', '/api/checklists/summary'),"));
    // a list like Conversations: words only, one workspace or all, the finished ones on request
    assert.match(app, /const WORKSPACE_VIEWS = \[[^\]]*'checklists'\];/);
    assert.match(app, /PLACEHOLDER = \{[^}]*checklists: 'Find a checklist by its words…  e\.g\.  deploy',/s);
    assert.match(functionSource(app, 'function readUrl('),
        /state\.checklistShow = state\.view === 'checklists' && p\.get\('show'\) === 'all' \? 'all' : CHECKLIST_SHOWS\[0\];/);
    assert.match(functionSource(app, 'function listParams('),
        /if \(state\.view === 'checklists' && state\.checklistShow === 'all'\) p\.set\('show', 'all'\);/);
    assert.match(functionSource(app, 'function syncControls('),
        /el\.checklistShow\.value = state\.checklistShow;\s*el\.checklistShow\.hidden = state\.view !== 'checklists';/);
    assert.match(app, /\[el\.checklistShow, 'checklistShow'\]/, 'a change of the choice lists again');
    assert.match(page, /<select id="checklist-show" aria-label="Which checklists" title="Which checklists" hidden>\s*<option value="open">Items left to do<\/option>\s*<option value="all">Every checklist<\/option>\s*<\/select>/);
    const run = functionSource(app, 'async function runSearch(');
    assert.match(run, /\} else if \(state\.view === 'checklists'\) \{\s*params = \{ q: state\.q, workspaceId: state\.workspaceId, state: state\.checklistShow, page: state\.page,\s*size: PAGE_SIZE \};/);
    assert.match(run, /: state\.view === 'checklists' \? await api\.checklists\(params\)/);
    assert.match(functionSource(app, 'function renderResults('), /if \(state\.view === 'checklists'\) return renderChecklists\(\);/);
    assert.match(functionSource(app, 'function onResultsClick('),
        /if \(state\.view === 'checklists'\) return onChecklistCardClick\(event, card\);/);
    assert.match(functionSource(app, 'function onSuggestion('), /if \(action === 'checklists-all'\) state\.checklistShow = 'all';/);
    // the sidebar: once an answer has a checklist, with how many items are left; a workspace picked keeps the view
    assert.match(functionSource(app, 'async function refreshWorkspaces('),
        /api\.checklistSummary\(\)\.catch\(\(\) => state\.checklists\)/);
    const sidebar = functionSource(app, 'function renderSidebar(');
    assert.match(sidebar, /\.\.\.\(state\.checklists\?\.total > 0 \|\| checklists \? \[sideItem\(\{ name: 'Checklists',\s*count: state\.checklists\?\.open \|\| null, icon: 'checklist', title: checklistSideTitle\(state\.checklists\),\s*active: checklists && !state\.workspaceId, data: \{ view: 'checklists', ws: '' \} \}\)\] : \[\]\),/);
    assert.match(sidebar, /active: \(prompts \|\| code \|\| marked \|\| conversations \|\| checklists\) && state\.workspaceId === w\.id,/);
    assert.match(functionSource(app, 'function sidebarTarget('),
        /\['code', 'highlights', 'conversations', 'checklists'\]\.includes\(current\.view\)/);
    // ticking anywhere: the list, an open chat, a conversation on one page
    assert.match(app, /document\.addEventListener\('change', e => \{\s*if \(e\.target\.matches\?\.\('input\[data-tick\]'\)\) tickItem\(e\.target\);\s*\}\);/);
    const chat = functionSource(app, 'async function openPrompt(');
    assert.match(chat, /if \(field === 'response'\) chat\.checklist = enableChecklist\(box, entry\.id\);/);
    assert.match(chat, /if \(checklist\) chat\.checklist\?\.then\(list => list && landOnChecklist\(responseBox\)\);/);
    assert.match(functionSource(app, 'async function openReader('), /nodes\.forEach\(node => \{\s*const answer = node\.querySelector\('\.read-answer\.md'\);\s*const cut = Number\(reader\.turns\.get\(Number\(node\.dataset\.pos\)\)\?\.responseCut\) > 0;\s*if \(answer\) enableChecklist\(answer, Number\(node\.dataset\.id\), \{ cut \}\);/);
    const enable = functionSource(app, 'async function enableChecklist(');
    assert.match(enable, /box\.querySelectorAll\('li > input\[type="checkbox"\]'\)/);
    assert.match(enable, /if \(!pairChecklist\(inputs\.length, list\.items, cut\) \|\| !inputs\[0\]\.isConnected\) return null;/);
    assert.match(enable, /input\.disabled = false;\s*input\.checked = item\.done;\s*Object\.assign\(input\.dataset, \{ tick: '', id, position: item\.position, key: item\.key \}\);\s*input\.setAttribute\('aria-label', checklistBoxName\(input\.closest\('li'\)\)\);/);
    const tick = functionSource(app, 'async function tickItem(');
    assert.match(tick, /result = await api\.tickChecklist\(id, position, input\.dataset\.key, done\);/);
    assert.match(tick, /input\.checked = !done;\s*toast\(e\.message, 'error'\);/, 'a tick that fails is put back');
    assert.match(tick, /if \(e\.status === 409 && state\.view === 'checklists'\) runSearch\(\);/);
    assert.match(tick, /showTicked\(result\);/);
    assert.match(tick, /if \(done && result\.open === 0\) toast\(/);
    assert.match(tick, /state\.checklists = await api\.checklistSummary\(\)\.catch\(\(\) => state\.checklists\);\s*renderSidebar\(\);/);
    const shown = functionSource(app, 'function showTicked(');
    assert.match(shown, /document\.querySelectorAll\(`input\[data-tick\]\[data-id="\$\{id\}"\]\[data-position="\$\{position\}"\]`\)/);
    assert.match(shown, /box\.checked = done;\s*box\.closest\('\.checklist-item'\)\?\.classList\.toggle\('done', done\);/);
    assert.match(shown, /line\.textContent = checklistProgress\(open, total\);/);
    assert.match(shown, /item\.done = done;\s*item\.tickedBy = tickedBy;\s*item\.tickedAt = at;\s*listed\.open = open;/,
        'the list drawn again keeps the tick, and who made it');
    const click = functionSource(app, 'function onChecklistCardClick(');
    assert.match(click, /if \(event\.target\.closest\('a, input, label'\)\) return;/, 'ticking is not opening');
    assert.match(click, /openPrompt\(Number\(card\.dataset\.id\), \{ checklist: true \}\);/);
    assert.match(functionSource(app, 'function landOnChecklist('), /responseBox\.querySelector\('input\[data-tick\]:not\(:checked\)'\)/);
    assert.match(functionSource(app, 'function checklistCard('),
        /card\.className = `card checklist-card\$\{wsEdgeClass\(wsColorOf\(a\.workspace\)\)\}`;/);
    // Quick actions goes there once there is a checklist
    assert.match(functionSource(app, 'function finderSnapshot('),
        /checklists: state\.checklists\?\.total \?\? 0, checklistsOpen: state\.checklists\?\.open \?\? 0,/);
    assert.match(functionSource(app, 'function finderEntries('),
        /if \(s\.checklists > 0\) \{\s*add\('Go to', 'Checklists', \{ go: \{ view: 'checklists', ws: '' \} \}/);
    assert.match(app, /^    checklist: '<svg class="icon checklist-icon" viewBox="0 0 24 24"/m);
    // the list as drawn: its line over the cards, the cards (or why there are none), the words found, the pages
    const view = functionSource(app, 'function renderChecklists(');
    assert.match(view, /el\.stats\.textContent = checklistsStats\(\{ total, show: state\.checklistShow, q: state\.q, workspace \}\);/);
    assert.match(view, /el\.results\.innerHTML = checklistsEmptyHtml\(\{ q: state\.q, show: state\.checklistShow, workspace \}\);/);
    assert.match(view, /el\.results\.replaceChildren\(\.\.\.items\.map\(checklistCard\)\);/);
    assert.match(view, /if \(pattern\) el\.results\.querySelectorAll\('\.checklist-name, \.checklist-text'\)\.forEach\(n => highlight\(n, pattern\)\);\s*renderPager\(total\);/);
    assert.match(click, /if \(event\.target\.closest\('\[data-act\]'\)\?\.dataset\.act !== 'open-answer'\) return;/);
    assert.match(app, /travel = false, passage = null, resume = null, checklist = false \} = \{\}\) \{/);
    assert.match(functionSource(app, 'function checklistBoxName('),
        /copy\.querySelectorAll\('input, ul, ol, pre, table, blockquote, \.checklist-by'\)\.forEach\(n => n\.remove\(\)\);/,
        'a box is named by its own words, not its sub-items (nor who ticked it)');
    assert.match(enable, /if \(!inputs\.length\) return null;/, 'an answer without boxes asks for nothing');
    assert.match(enable, /\s+return list;$/, 'the open chat lands on the list once it is ready');
    assert.match(tick, /const done = input\.checked;/);
    assert.match(shown, /const listed = state\.view === 'checklists' \? state\.result\?\.items\?\.find\(a => a\.id === id\) : null;\s*const item = listed\?\.items\.find\(i => i\.position === position\);/);
    const land = functionSource(app, 'function landOnChecklist(');
    assert.match(land, /\?\? responseBox\.querySelector\('input\[data-tick\]'\);/, 'all done: the first item');
    assert.match(land, /landOn\(el\.modalBody, responseBox, input\.closest\('li'\)\);\s*input\.focus\(\{ preventScroll: true \}\);/);
    assert.ok(STYLES.includes('.card.checklist-card { grid-template-columns: minmax(0, 1fr); border-left-color: '
        + 'var(--teal-500); }'), 'one column, a teal edge');
    assert.ok(STYLES.includes('.card.checklist-card > * { grid-column: 1; }'));
    assert.ok(STYLES.includes('.checklist { margin: 2px 0 0; padding: 0; list-style: none; }'), 'boxes, no bullets');
    assert.match(STYLES, /\.checklist-item\.done \.checklist-text \{\s*color: var\(--muted\);\s*text-decoration: line-through;/);
    assert.match(STYLES, /\.md li:has\(> input\[data-tick\]:checked\) \{ color: var\(--muted\); \}/);
    assert.match(STYLES, /\.checklist-item label \{\s*display: flex;[^}]*cursor: pointer;\s*\}/, 'the whole line takes the click');
});

test('Keep beside: what is kept, how wide the panel is, and the keys on its edge', () => {
    const { besideKept, besideWidth, besideKeyWidth, BESIDE_KEY, BESIDE_WIDTH_KEY, BESIDE_MIN, BESIDE_MAX,
        BESIDE_START } = render;
    assert.equal(BESIDE_KEY, 'promptbackup.beside');
    assert.equal(BESIDE_WIDTH_KEY, 'promptbackup.besideWidth');
    assert.deepEqual(besideKept('{"kind":"chat","id":42}'), { kind: 'chat', id: 42 });
    assert.deepEqual(besideKept('{"kind":"note","id":"7"}'), { kind: 'note', id: 7 });
    for (const bad of [null, '', 'x', 'null', '[]', '{"kind":"workspace","id":1}', '{"kind":"chat","id":0}',
        '{"kind":"chat","id":-3}', '{"kind":"chat","id":1.5}', '{"kind":"chat"}']) {
        assert.equal(besideKept(bad), null, String(bad));
    }
    assert.deepEqual([BESIDE_MIN, BESIDE_START, BESIDE_MAX], [280, 420, 900]);
    assert.equal(besideWidth(null, 1600), 420, 'to start with');
    assert.equal(besideWidth('abc', 1600), 420);
    assert.equal(besideWidth('600', 1600), 600, 'as it was left');
    assert.equal(besideWidth(600, 1600), 600);
    assert.equal(besideWidth('100', 1600), 280, 'never too narrow to read');
    assert.equal(besideWidth('2000', 3000), 900, 'never wider than 900');
    assert.equal(besideWidth('800', 1000), 600, 'the chat keeps at least 40% of the popup');
    assert.equal(besideWidth('500', 400), 280, 'a small window: as narrow as it gets');
    assert.equal(besideKeyWidth(420, 'ArrowLeft', false, 1600), 436, 'the edge to the left: a wider panel');
    assert.equal(besideKeyWidth(420, 'ArrowRight', false, 1600), 404);
    assert.equal(besideKeyWidth(420, 'ArrowLeft', true, 1600), 500, 'with Shift, faster');
    assert.equal(besideKeyWidth(420, 'ArrowRight', true, 1600), 340);
    assert.equal(besideKeyWidth(420, 'Home', false, 1600), 280, 'as narrow as it gets');
    assert.equal(besideKeyWidth(420, 'End', false, 1600), 900, 'as wide as it gets');
    assert.equal(besideKeyWidth(290, 'ArrowRight', true, 1600), 280, 'kept in bounds');
    assert.equal(besideKeyWidth(420, 'ArrowUp', false, 1600), null, 'other keys do nothing');
});

test('Keep beside: the panel\'s heading, its words, and when Escape closes it', () => {
    const { besideHeadHtml, besideTitle, besideGoneText, keepBesideTitle, besideTakesEscape } = render;
    const chat = { id: 9, workspace: 'garden', questionName: null, prompt: '```sh\nls\n```\nWhen <do> apples ripen?\nMore',
        createdAt: '2026-12-05T13:30:00Z', model: 'gpt-5' };
    assert.equal(besideTitle('chat', chat), 'When <do> apples ripen?', 'its first words, as a folded question shows them');
    assert.equal(besideTitle('chat', { ...chat, questionName: '  Apples  ' }), 'Apples', 'the name its user gave it');
    assert.equal(besideTitle('chat', { ...chat, prompt: '' }), 'Prompt #9');
    assert.equal(besideTitle('note', { id: 3, title: 'Brief' }), 'Brief');
    assert.equal(besideTitle('note', { id: 3, title: ' ' }), 'Note #3');
    const head = besideHeadHtml('chat', chat).replace(/\s+/g, ' ');
    assert.ok(head.includes('<h3 class="beside-title" id="beside-title"><span class="beside-kicker">Beside you<span '
        + 'class="sr-only">: </span></span><button type="button" class="beside-open" data-beside-open title="Open this '
        + 'answer in full">When &lt;do&gt; apples ripen?</button></h3>'), head);
    assert.ok(head.includes('<button type="button" class="text-btn" data-beside-copy>Copy</button>'), head);
    assert.ok(head.includes('<button type="button" class="icon-btn beside-close" data-beside-close aria-label="Close '
        + 'the panel beside you" title="Close the panel (Esc)">×</button>'), head);
    assert.ok(head.includes('garden') && head.includes('gpt-5'), 'its workspace and model');
    const note = besideHeadHtml('note', { id: 3, title: 'Brief <b>', workspace: 'garden', notebook: 'Plans',
        updatedAt: '2026-12-01T10:00:00Z' }).replace(/\s+/g, ' ');
    assert.ok(note.includes('title="Open this note in full">Brief &lt;b&gt;</button>'), note);
    assert.ok(note.includes(' › Plans'), 'its notebook');
    assert.equal(besideGoneText('chat'), 'The answer kept beside you was deleted, so the panel closed');
    assert.equal(besideGoneText('note'), 'The note kept beside you was deleted, so the panel closed');
    assert.equal(keepBesideTitle('chat'), 'Keep this answer in a panel beside you while you read on (B)');
    assert.equal(keepBesideTitle('note'), 'Keep this note in a panel beside you while you read on (B)');
    assert.equal(besideTakesEscape({ shown: true, sheet: false, inPanel: true }), true, 'the keys in the panel: it closes');
    assert.equal(besideTakesEscape({ shown: true, sheet: false, inPanel: false }), false,
        'the keys in the chat: the popup closes, as before');
    assert.equal(besideTakesEscape({ shown: true, sheet: true, inPanel: false }), true,
        'a sheet over a narrow window closes first');
    assert.equal(besideTakesEscape({ shown: false, sheet: true, inPanel: false }), false);
});

test('Keep beside: wired into the open chat, a note, a conversation on one page, the keys and Quick actions', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    // the panel and the line at its edge: in the popup, after its footer
    assert.match(page, /<footer class="modal-foot" id="modal-foot"><\/footer>\s*<div class="beside-divider" id="beside-divider" role="separator" aria-orientation="vertical" tabindex="0"\s+aria-controls="beside" aria-label="Width of the panel beside you"\s+title="Drag to make the panel wider or narrower \(← and → keys\)" hidden><\/div>\s*<section class="beside" id="beside" aria-labelledby="beside-title" aria-keyshortcuts="F6" tabindex="-1"\s+hidden><\/section>\s*<\/dialog>/);
    assert.match(app, /beside: \$\('#beside'\), besideDivider: \$\('#beside-divider'\),/);
    // the open chat: Keep beside over its answer, with B
    const chat = functionSource(app, 'async function openPrompt(');
    assert.match(chat, /<button class="text-btn" data-keep-beside aria-keyshortcuts="B"\s+title="\$\{keepBesideTitle\('chat'\)\}">Keep beside<\/button>\s*<button class="text-btn" data-copy="response">Copy<\/button>/);
    assert.match(chat, /body\.querySelector\('\[data-keep-beside\]'\)\.addEventListener\('click', \(\) => keepBeside\(\{ kind: 'chat', id: entry\.id \}\)\);/);
    // a note: in its footer
    assert.match(functionSource(app, 'async function openNote('), /button\('Keep beside', 'btn btn-outline', \(\) => keepBeside\(\{ kind: 'note', id: note\.id \}\), \{\s*'data-keep-beside': '', 'aria-keyshortcuts': 'B', title: keepBesideTitle\('note'\) \}\),/);
    // a conversation on one page: on each answer, and B for the question being read
    const turn = render.readerTurnHtml(READ_TURN, 'UTC').replace(/\s+/g, ' ');
    assert.ok(turn.includes('<button type="button" class="text-btn read-beside-btn" data-read-beside="42" '
        + 'aria-describedby="read-q-3" title="Keep this answer in a panel beside you while you read on (B)">Keep '
        + 'beside</button> <button type="button" class="text-btn read-open" data-read-open="42"'), turn);
    assert.ok(!render.readerTurnHtml({ ...READ_TURN, response: '' }, 'UTC').includes('data-read-beside'),
        'no answer: nothing to keep');
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /const keep = e\.target\.closest\('\[data-read-beside\]'\);\s*if \(keep\) return keepBeside\(\{ kind: 'chat', id: Number\(keep\.dataset\.readBeside\) \}\);/);
    assert.match(reader, /root\.addEventListener\('reader-beside', \(\) => \{\s*const id = Number\(turnAt\(reader\.current \|\| reader\.from\)\?\.dataset\.id\);\s*if \(id\) keepBeside\(\{ kind: 'chat', id \}\);\s*\}\);/);
    // B keeps it beside; F6 goes between the panel and the chat; Escape in the panel (or over a narrow window) closes it
    assert.match(app, /if \(e\.key\.toLowerCase\(\) === 'b' && !typing && !e\.ctrlKey && !e\.metaKey && !e\.altKey && !e\.shiftKey/);
    assert.match(app, /if \(reading\) \{\s*e\.preventDefault\(\);\s*reading\.dispatchEvent\(new CustomEvent\('reader-beside'\)\);\s*\} else if \(keep\) \{\s*e\.preventDefault\(\);\s*keep\.click\(\);\s*\}/);
    assert.match(app, /if \(e\.key === 'F6' && !e\.ctrlKey && !e\.metaKey && !e\.altKey && besideShown\(\)\) \{\s*e\.preventDefault\(\);\s*switchBesideFocus\(\);\s*return;\s*\}\s*\/\/ [^\n]*\r?\n\s*if \(el\.beside\.contains\(document\.activeElement\)\) return;/,
        'with the keys in the panel, the chat\'s own keys (S, M, the arrows ...) leave the chat behind it alone');
    assert.ok(app.indexOf("if (el.beside.contains(document.activeElement)) return;")
        < app.indexOf("if (e.key.toLowerCase() === 's' && !typing"), 'before the first key of the chat');
    assert.match(functionSource(app, 'function onBesideDividerKey('), /e\.preventDefault\(\);\s*e\.stopPropagation\(\);/,
        '← and → on the edge move it, not to the question before or after');
    const escape = functionSource(app, 'function onBesideEscape(');
    assert.match(escape, /if \(e\.key !== 'Escape' \|\| e\.defaultPrevented\) return;/, 'the find box clears its words first');
    assert.match(escape, /besideTakesEscape\(\{ shown: besideShown\(\), sheet: besideSheet\(\),\s*inPanel: el\.beside\.contains\(document\.activeElement\) \}\)/);
    assert.match(escape, /e\.preventDefault\(\);\s*closeBeside\(\);/, 'the popup stays open');
    // where the keys go
    const keep = functionSource(app, 'async function keepBeside(');
    assert.match(keep, /if \(!el\.beside\.contains\(opener\)\) beside\.back = opener;/, 'where the keys come back to');
    assert.match(keep, /placeBeside\(\);\s*el\.beside\.focus\(\);/, 'the keys go into the panel');
    const close = functionSource(app, 'function closeBeside(');
    assert.match(close, /storeBeside\(null\);/);
    assert.match(close, /if \(inside\) focusConversation\(\);/, 'the keys back where they were');
    assert.match(close, /if \(message\) toast\(message\);/);
    assert.match(functionSource(app, 'function focusConversation('),
        /if \(from\?\.isConnected && el\.modal\.contains\(from\) && !el\.beside\.contains\(from\) && !from\.closest\('\[inert\]'\)\) \{\s*from\.focus\(\);/);
    assert.match(functionSource(app, 'function switchBesideFocus('),
        /if \(el\.beside\.contains\(document\.activeElement\) && !besideSheet\(\)\) return focusConversation\(\);/);
    // the panel beside a chat, a conversation or a note; out of sight (still kept) under a form or with the popup closed
    const place = functionSource(app, 'function placeBeside(');
    assert.match(place, /const on = Boolean\(beside\.kept && beside\.item && modal\.place && el\.modal\.open\);/);
    assert.match(place, /el\.modal\.classList\.toggle\('beside-on', on\);/);
    assert.match(place, /\[el\.modalBody, el\.listenBar, el\.modalFoot\]\.forEach\(node => \{ node\.inert = sheet; \}\);/,
        'a sheet over a narrow window: the chat under it is out of reach');
    assert.match(functionSource(app, 'function openModal('), /besideOnPlace\(\);/);
    const load = functionSource(app, 'async function loadBeside(');
    assert.match(load, /if \(e\.status === 404\) closeBeside\(\{ message: besideGoneText\(kept\.kind\) \}\);/, 'deleted meanwhile');
    assert.match(load, /if \(changed\) renderBeside\(\);/, 'read again on each move, drawn again only when it changed');
    assert.match(functionSource(app, 'async function deletePrompts('), /besideDeleted\('chat', ids\);/);
    assert.match(functionSource(app, 'async function deleteNotes('), /besideDeleted\('note', ids\);/);
    // drawn as the chat draws it: code with its Copy, math, a checklist to tick
    const draw = functionSource(app, 'function renderBeside(');
    assert.match(draw, /body\.innerHTML = text \? markdown\(text\) :/);
    assert.match(draw, /if \(kind === 'chat'\) enableChecklist\(body, item\.id\);/);
    assert.match(draw, /addCodeBars\(body\);/);
    // Quick actions lists Keep beside (a button with a key) and, while it shows, the panel's ×
    assert.match(functionSource(app, 'function windowButtons('), /take\('\.beside \[data-beside-close\]', 'body'\);/);
    // kept in this browser only
    const storing = functionSource(app, 'function storeBeside(');
    assert.match(storing, /localStorage\.setItem\(BESIDE_KEY, JSON\.stringify\(kept\)\);/);
    // the keyboard shortcuts sheet
    const { SHORTCUTS } = render;
    assert.ok(SHORTCUTS.find(g => g.where === 'In an open chat').keys
        .some(k => k.keys.join() === 'B' && /beside you/.test(k.what)));
    const group = SHORTCUTS.find(g => g.where === 'With an answer or a note kept beside you');
    assert.deepEqual(group.keys.map(k => k.keys.join(' ')), ['B', 'F6', 'Escape', 'ArrowLeft ArrowRight']);
});

test('Keep beside: the panel at the right of the popup, a sheet over a narrow window, in both themes', () => {
    assert.match(STYLES, /dialog\.modal\.beside-on\[open\] \{\s*display: grid;\s*grid-template-columns: minmax\(0, 1fr\) auto var\(--beside-w, 420px\);\s*grid-template-rows: auto minmax\(0, 1fr\) auto auto;\s*width: min\(1700px, 98vw\);\s*height: 92vh;\s*\}/);
    assert.match(STYLES, /dialog\.modal\.beside-on\.full\[open\] \{ width: 100%; height: 100%; \}/);
    assert.match(STYLES, /dialog\.modal\.beside-on > \.modal-head \{ grid-column: 1 \/ -1; grid-row: 1; \}/, 'the title over both');
    assert.match(STYLES, /dialog\.modal\.beside-on > \.modal-body \{ grid-column: 1; grid-row: 2; \}/);
    assert.match(STYLES, /dialog\.modal\.beside-on > \.listen-bar \{ grid-column: 1; grid-row: 3; \}/);
    assert.match(STYLES, /dialog\.modal\.beside-on > \.modal-foot \{ grid-column: 1; grid-row: 4; \}/);
    assert.match(STYLES, /\.beside-divider \{[^}]*grid-column: 2;[^}]*grid-row: 2 \/ -1;[^}]*cursor: col-resize;/);
    assert.match(STYLES, /\.beside \{[^}]*grid-column: 3;[^}]*grid-row: 2 \/ -1;[^}]*overflow-y: auto;[^}]*background: var\(--white\);/);
    assert.match(STYLES, /\.beside \.md pre > \.code-bar \{ position: static; \}/, 'its code bar stays at the top of its block');
    assert.match(STYLES, /@media \(max-width: 900px\) \{\s*dialog\.modal\.beside-on\[open\] \{ grid-template-columns: minmax\(0, 1fr\); \}\s*dialog\.modal\.beside-on > \.beside \{[^}]*grid-column: 1;[^}]*z-index: 2;/,
        'a sheet over the chat');
    assert.match(STYLES, /dialog\.modal\.beside-on > \.beside-divider \{ display: none; \}/);
    for (const rule of STYLES.match(/[^}]*beside[^{]*\{[^}]*\}/g)) {
        assert.doesNotMatch(rule, /#[0-9a-f]{3,6}\b/i, `only the theme's colours, right in light and dark: ${rule}`);
    }
    assert.equal(render.BESIDE_SHEET_QUERY, '(max-width: 900px)', 'the same width as the stylesheet');
});

test('Checklists: an item an AI tool ticked says which one and when; your own tick says nothing', () => {
    const { tickedByText, checklistItemHtml } = render;
    const now = Date.parse('2026-12-11T10:00:00Z');
    assert.equal(tickedByText({ done: true, tickedBy: 'Claude Code', tickedAt: '2026-12-11T09:55:00Z' }, now),
        'Ticked off by Claude Code, 5 minutes ago');
    assert.equal(tickedByText({ done: false, tickedBy: 'GitHub Copilot', tickedAt: '2026-12-11T09:59:59Z' }, now),
        'Unticked by GitHub Copilot, just now');
    assert.equal(tickedByText({ done: true, tickedBy: 'Cursor', tickedAt: '2026-12-09T09:00:00Z' }, now),
        'Ticked off by Cursor, 2 days ago');
    assert.equal(tickedByText({ done: true, tickedBy: null, tickedAt: '2026-12-11T09:00:00Z' }, now), '',
        'your own tick');
    assert.equal(tickedByText({ done: true }, now), '', 'as the answer wrote it');
    assert.equal(tickedByText({ done: true, tickedBy: '  an AI\ntool ', tickedAt: 'not a date' }, now),
        'Ticked off by an AI tool', 'no time it can read: no time');
    assert.equal(tickedByText({ done: true, tickedBy: 'Zed', tickedAt: '2026-12-11T10:00:09Z' }, now),
        'Ticked off by Zed, just now', 'a clock a little ahead');
    const item = { position: 2, text: 'Sow', done: true, key: 'abcd1234', tickedBy: 'Claude <Code>',
        tickedAt: '2026-12-11T09:00:00Z' };
    const html = checklistItemHtml(12, item);
    assert.match(html, /<\/label><span class="checklist-by" id="cl-by-12-2">Ticked off by Claude &lt;Code&gt;, /);
    assert.match(html, /<input type="checkbox" data-tick data-id="12" data-position="2" data-key="abcd1234" checked aria-describedby="cl-by-12-2">/,
        'a screen reader reads it with the box');
    const own = checklistItemHtml(12, { ...item, tickedBy: null });
    assert.ok(!own.includes('checklist-by') && !own.includes('aria-describedby'), own);
});

test('Checklists: the label in an open answer and on the cards, gone once you tick the item yourself', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const mark = functionSource(app, 'function markTickedBy(');
    assert.match(mark, /const li = input\.closest\('li'\);\s*li\?\.querySelector\(':scope > \.checklist-by'\)\?\.remove\(\);\s*input\.removeAttribute\('aria-describedby'\);/,
        'an older label goes first');
    assert.match(mark, /const by = tickedByText\(item\);\s*if \(!li \|\| !by\) return;/);
    assert.match(mark, /label\.className = 'checklist-by';\s*label\.id = `tick-by-\$\{\+\+tickedByLabels\}`;\s*label\.textContent = by;/,
        'its words as text, an id of its own wherever the item shows');
    assert.match(mark, /li\.insertBefore\(label, li\.querySelector\(':scope > ul, :scope > ol'\)\);/,
        'after the item\'s words, before its sub-items');
    assert.match(mark, /input\.setAttribute\('aria-describedby', label\.id\);/);
    const enable = functionSource(app, 'async function enableChecklist(');
    assert.match(enable, /input\.setAttribute\('aria-label', checklistBoxName\(input\.closest\('li'\)\)\);\s*markTickedBy\(input, item\);/);
    assert.match(functionSource(app, 'function checklistBoxName('),
        /copy\.querySelectorAll\('input, ul, ol, pre, table, blockquote, \.checklist-by'\)\.forEach\(n => n\.remove\(\)\);/,
        'the label is not part of the box\'s name');
    const shown = functionSource(app, 'function showTicked(');
    assert.match(shown, /function showTicked\(\{ id, position, done, open, total, tickedBy = null \}\) \{/);
    assert.match(shown, /const at = tickedBy \? new Date\(\)\.toISOString\(\) : null;/);
    assert.match(shown, /box\.closest\('\.checklist-item'\)\?\.classList\.toggle\('done', done\);\s*markTickedBy\(box, \{ done, tickedBy, tickedAt: at \}\);/,
        'your own tick takes the AI tool\'s label off every copy of the item');
    assert.match(shown, /item\.done = done;\s*item\.tickedBy = tickedBy;\s*item\.tickedAt = at;\s*listed\.open = open;/);
    assert.match(app, /^let tickedByLabels = 0;$/m);
    const rule = STYLES.match(/\.checklist-by \{[^}]*\}/)?.[0] ?? '';
    assert.match(rule, /color: var\(--muted\);/, rule);
    assert.match(rule, /font-size: 12px;/, rule);
    assert.doesNotMatch(rule, /#[0-9a-f]{3,6}\b/i, 'only the theme\'s colours');
    assert.ok(STYLES.includes('.checklist-item > .checklist-by { display: block; margin: -2px 0 3px 25px; }'),
        'on a card: under the words, in line with them');
});

test('Read by AI tools: what list_checklists and tick_checklist_item did, in words', () => {
    const what = (tool, asked = {}) => aiReadWhat({ tool, asked });
    assert.equal(what('list_checklists'), 'looked at what is left on your checklists');
    assert.equal(what('list_checklists', { state: 'all', workspace: 'garden' }), 'looked at every item of your checklists in garden');
    assert.equal(what('list_checklists', { query: 'seeds' }), 'looked at what is left on your checklists for “seeds”');
    assert.equal(what('list_checklists', { id: 12 }), 'read the checklist of an answer');
    assert.equal(what('tick_checklist_item', { id: 12, position: 0, done: true }), 'ticked off an item of a checklist');
    assert.equal(what('tick_checklist_item', { id: 12, position: 0, done: false }), 'unticked an item of a checklist');
    const given = (tool, found, n) => aiReadGiven({ tool, found, given: n });
    assert.equal(given('list_checklists', 7, 5), 'Given the checklists of 5 of 7 answers');
    assert.equal(given('list_checklists', 1, 1), 'Given the checklist of 1 answer');
    assert.equal(given('list_checklists', 0, 0), 'Nothing found');
    assert.equal(given('tick_checklist_item', 1, 1), 'Changed only the tick, never the answer');
});

test('Largest first: the Order menu offers it and the page knows it', () => {
    const html = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    const order = /<select id="order"[\s\S]*?<\/select>/.exec(html)?.[0];
    assert.ok(order, 'the Order menu');
    assert.match(order, /<option value="largest">Largest first<\/option>/);
    assert.ok(render.CONVERSATION_ORDERS.includes('largest'), 'a page address with order=largest is kept');
    assert.equal(render.CONVERSATION_ORDERS[0], 'recent', 'Last used first stays the default');
});

test('Largest first: a card says how much space the conversation takes, and how many files', () => {
    const { conversationCardHtml, conversationSizeText } = render;
    const card = size => conversationCardHtml({ ...CONVERSATION, ...size }, 'UTC').replace(/\s+/g, ' ');
    assert.ok(card({ bytes: 2516582, files: 3 }).includes(
        '2.4 MB · 3 files · 3 questions · ChatGPT (imported) · Dec 1, 2026, 10:00 – 10:09 AM · 1 starred'),
        card({ bytes: 2516582, files: 3 }));
    assert.ok(card({ bytes: 1500, files: 1 }).includes('1.5 KB · 1 file · 3 questions'));
    assert.ok(card({ bytes: 812, files: 0 }).includes('812 B · 3 questions'), 'no files, nothing said about them');
    // the other orders don't work it out: no size on their cards
    assert.ok(card({ bytes: null, files: null }).includes('<span class="card-meta">3 questions · ChatGPT'));
    assert.ok(card({}).includes('<span class="card-meta">3 questions · ChatGPT'));
    assert.equal(conversationSizeText({ bytes: 0, files: 0 }), '0 B');
    assert.equal(conversationSizeText({ bytes: null }), '');
    assert.equal(conversationSizeText({ bytes: 5 * 1024 ** 3, files: 1200 }), '5.0 GB · 1,200 files');
});

const SPACE = {
    chats: { count: 1234, bytes: 12 * 1024 * 1024 },
    notes: { count: 1, bytes: 2048 },
    files: { count: 3, bytes: 3 * 1024 * 1024 },
    recentlyDeleted: { count: 2, bytes: 512 },
    largest: [
        { id: 'a'.repeat(64), filename: 'chart <1>.png', contentType: 'image/png', size: 2 * 1024 * 1024,
            createdAt: '2026-12-01T10:00:00Z', usedIn: [{ kind: 'chat', id: 7, title: 'Trip <plan> & "map"' },
                { kind: 'note', id: 9, title: 'Notes' }], usedMore: 2, inRecentlyDeleted: true },
        { id: 'b'.repeat(64), filename: 'talk.mp3', contentType: 'audio/mpeg', size: 700 * 1024,
            createdAt: '2026-12-01T10:00:00Z', usedIn: [], usedMore: 0, inRecentlyDeleted: true },
        { id: 'c'.repeat(64), filename: 'clip.webm', contentType: 'video/webm', size: 300 * 1024,
            createdAt: '2026-12-01T10:00:00Z', usedIn: [], usedMore: 0, inRecentlyDeleted: false },
    ],
};

test('Space used: what the chats, notes, files and Recently deleted take, and in all', () => {
    const { spaceTotalsHtml, spaceInAll } = render;
    const html = spaceTotalsHtml(SPACE).replace(/\s+/g, ' ');
    assert.ok(html.includes('<dt>Chats</dt><dd>1,234 chats · 12.0 MB</dd>'), html);
    assert.ok(html.includes('<dt>Notes</dt><dd>1 note · 2.0 KB</dd>'), html);
    assert.ok(html.includes('<dt>Images, video and audio</dt><dd>3 files · 3.0 MB</dd>'), html);
    assert.ok(html.includes('<dt>Recently deleted</dt><dd>2 chats · 512 B</dd>'), html);
    assert.ok(html.includes('<dt>In all</dt><dd>15.0 MB</dd>'), html);
    assert.equal(spaceInAll(SPACE), 12 * 1024 * 1024 + 2048 + 3 * 1024 * 1024 + 512);
    const empty = { chats: { count: 0, bytes: 0 }, notes: { count: 0, bytes: 0 }, files: { count: 0, bytes: 0 },
        recentlyDeleted: { count: 0, bytes: 0 }, largest: [] };
    const none = spaceTotalsHtml(empty).replace(/\s+/g, ' ');
    assert.ok(none.includes('<dt>Chats</dt><dd>0 chats · 0 B</dd>'), none);
    assert.ok(!none.includes('Recently deleted'), 'an empty Recently deleted is not listed');
});

test('Space used: the largest files, each with the chats and notes that show it, which open them', () => {
    const { spaceFilesHtml } = render;
    const html = spaceFilesHtml(SPACE.largest).replace(/\s+/g, ' ');
    assert.ok(html.includes('<caption class="sr-only">The largest files, the biggest first</caption>'), html);
    assert.ok(html.includes('<th scope="col">File</th><th scope="col">Size</th><th scope="col">Used in</th>'), html);
    assert.ok(html.includes('<th scope="row">chart &lt;1&gt;.png <span class="space-type">Image</span></th>'), html);
    assert.ok(html.includes('<td class="space-size">2.0 MB</td>'), html);
    assert.ok(html.includes('<span class="space-kind">Chat</span> <button type="button" class="text-btn" '
        + 'data-act="space-open" data-open="chat" data-id="7">Trip &lt;plan&gt; &amp; &quot;map&quot;</button>'), html);
    assert.ok(html.includes('<span class="space-kind">Note</span> <button type="button" class="text-btn" '
        + 'data-act="space-open" data-open="note" data-id="9">Notes</button>'), html);
    assert.ok(html.includes('<li class="muted">and 2 more</li>'), html);
    assert.ok(html.includes('<li class="muted">and a chat in Recently deleted</li>'), html);
    // nothing else shows it: say why it is still here, or that it goes
    const row = name => html.split('<tr>').find(r => r.includes(name)) ?? '';
    assert.ok(row('talk.mp3').includes('talk.mp3 <span class="space-type">Audio</span>'), html);
    assert.ok(row('talk.mp3').includes('Only a chat in Recently deleted: kept while that chat can come back'), html);
    assert.ok(row('clip.webm').includes('clip.webm <span class="space-type">Video</span>'), html);
    assert.ok(row('clip.webm').includes('Nothing shows it any more: the nightly clean-up removes it'), html);
    assert.ok(!html.includes('<1>') && !html.includes('<plan>'), 'names and titles are text, never markup');
    assert.equal(spaceFilesHtml([]), '<p class="muted small">No images, video or audio stored yet.</p>');
    const other = spaceFilesHtml([{ ...SPACE.largest[2], contentType: 'application/pdf', filename: '' }]);
    assert.ok(other.includes('Unnamed file <span class="space-type">File</span>'), other);
});

test('Space used: the Backup dialog adds it up when it opens and deletes nothing from there', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8').replace(/\r\n/g, '\n');
    const dialog = app.slice(app.indexOf('async function openBackupDialog('));
    const body = dialog.slice(0, dialog.indexOf("body.querySelector('.backup-meta b')"));
    assert.match(body, /<div class="section-label" id="space-label">Space used<\/div>/);
    assert.match(body, /<div class="space-used" role="region" aria-labelledby="space-label" aria-busy="true">/);
    assert.match(app, /space: \(\) => request\('GET', '\/api\/space'\)/);
    const opening = dialog.slice(0, dialog.indexOf('\n}\n'));
    assert.ok(opening.includes('showSpaceUsed(space);'), 'added up each time the dialog opens');
    assert.ok(opening.includes("if (open.dataset.open === 'note') openNote(id);\n        else openPrompt(id);"),
        'a note opens as a note, a chat as a chat');
    const show = app.slice(app.indexOf('async function showSpaceUsed('));
    const fn = show.slice(0, show.indexOf('\n}\n') + 3);
    assert.ok(fn.includes('api.space()'), fn);
    assert.ok(!/delete|remove/i.test(fn.replace(/removeAttribute\('aria-busy'\)/g, '')), 'it only reads');
});

test('Space used: its styles take the theme\'s colours only, so the dark theme suits it too', () => {
    const rules = [...STYLES.matchAll(/(\.space-[\w-]+[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 10, `${rules.length} rules`);
    let colours = 0;
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow|fill|stroke/.test(property)) continue;
            colours++;
            assert.ok(!/#[0-9a-f]{3,8}\b|rgba?\(|hsla?\(|\b(white|black|gr[ae]y|red|green|blue)\b/i.test(value),
                `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
    assert.ok(colours >= 8, `${colours} colours checked`);
});

// Tidy up (Conversations): the short conversations nothing was added to for a while, to delete or move
const TIDY_APP = readFileSync(resolve(STATIC, 'app.js'), 'utf8').replace(/\r\n/g, '\n');
const tidyFn = head => functionSource(TIDY_APP, head);

test('Tidy up: a button in Conversations, two named menus with the offered choices, and a line for what is ticked', () => {
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8').replace(/\r\n/g, '\n');
    assert.match(page, /<button type="button" class="btn btn-outline btn-sm tidy-btn" id="tidy-btn" aria-pressed="false" hidden/);
    const start = page.indexOf('<section class="tidy-bar"');
    assert.ok(start > 0 && start < page.indexOf('<div id="results"'), 'above the list');
    const bar = page.slice(start, page.indexOf('</section>', start));
    assert.match(bar, /id="tidy-bar" aria-labelledby="tidy-title" hidden>/);
    assert.match(bar, /<h2 class="tidy-title" id="tidy-title">Tidy up<\/h2>/);
    assert.match(bar, /<label for="tidy-most">At most<\/label>\s*<select id="tidy-most">\s*<option value="1">1 question<\/option>\s*<option value="2">2 questions<\/option>\s*<option value="3">3 questions<\/option>\s*<option value="5">5 questions<\/option>\s*<\/select>/);
    assert.match(bar, /<label for="tidy-quiet">Nothing new for<\/label>\s*<select id="tidy-quiet">\s*<option value="3">3 months<\/option>\s*<option value="6">6 months<\/option>\s*<option value="12">12 months<\/option>\s*<\/select>/);
    assert.match(bar, /<span class="tidy-picked" id="tidy-picked" role="status"><\/span>/);
    for (const id of ['tidy-all', 'tidy-move', 'tidy-delete']) assert.ok(bar.includes(`id="${id}"`), id);
    assert.ok(/starred/.test(bar) && /reminder/.test(bar), 'it says what is left out');
    const { TIDY_MOST, TIDY_QUIET, TIDY_DEFAULT } = render;
    assert.deepEqual(TIDY_MOST, [1, 2, 3, 5]);
    assert.deepEqual(TIDY_QUIET, [3, 6, 12]);
    assert.deepEqual({ ...TIDY_DEFAULT }, { most: 2, quiet: 6 });
});

test('Tidy up: the address keeps it, and the list asks the server for it', () => {
    const { readTidy, tidyUrlParams, conversationParams } = render;
    assert.equal(readTidy(new URLSearchParams('')), null);
    assert.deepEqual(readTidy(new URLSearchParams('tidy=1')), { most: 2, quiet: 6 });
    assert.deepEqual(readTidy(new URLSearchParams('tidy=1&most=5&quiet=12')), { most: 5, quiet: 12 });
    assert.deepEqual(readTidy(new URLSearchParams('tidy=1&most=4&quiet=7')), { most: 2, quiet: 6 },
        'a number not offered: the default');
    assert.deepEqual(tidyUrlParams(null), []);
    assert.deepEqual(tidyUrlParams({ most: 2, quiet: 6 }), [['tidy', '1']]);
    assert.deepEqual(tidyUrlParams({ most: 1, quiet: 3 }), [['tidy', '1'], ['most', '1'], ['quiet', '3']]);
    const s = { q: 'kafka', workspaceId: 4, order: 'name', page: 2, tidy: null };
    assert.deepEqual(conversationParams(s), { q: 'kafka', workspaceId: 4, sort: 'name', page: 2, size: 20 });
    assert.deepEqual(conversationParams({ ...s, tidy: { most: 3, quiet: 12 } }),
        { q: 'kafka', workspaceId: 4, sort: 'name', page: 2, size: 20, atMost: 3, quietMonths: 12 });
    assert.ok(TIDY_APP.includes("state.tidy = state.view === 'conversations' ? readTidy(p) : null;"));
    assert.ok(TIDY_APP.includes("tidyUrlParams(state.view === 'conversations' ? state.tidy : null)"));
    assert.ok(TIDY_APP.includes("} else if (state.view === 'conversations') {\n        params = conversationParams(state);"));
    assert.ok(TIDY_APP.includes("tidyChatIds: params => request('GET', `/api/conversations/chat-ids?${query(params)}`),"));
    // another list (other words, workspace or choices) starts with nothing ticked; another page keeps what was ticked
    const run = tidyFn('async function runSearch(');
    assert.ok(run.includes('if (state.tidyPick.key !== key) state.tidyPick = emptyTidyPick(key);'), run);
    // Tidy up belongs to Conversations: any other view leaves it
    const sync = tidyFn('function syncControls(');
    assert.ok(sync.includes("if (state.view !== 'conversations') state.tidy = null;\n    syncTidy();"), sync);
});

test('Tidy up: ticking a conversation takes all its chats, and the line says how many are ticked', () => {
    const { emptyTidyPick, tidyPicked, tidyPickText } = render;
    let pick = emptyTidyPick('k');
    assert.deepEqual({ ...pick, chats: [...pick.chats] }, { key: 'k', chats: [], conversations: 0, all: false });
    pick = tidyPicked(pick, [1, 2], true);
    assert.deepEqual([...pick.chats], [1, 2]);
    assert.equal(pick.conversations, 1);
    assert.equal(tidyPicked(pick, [1, 2], true), pick, 'ticked twice: still once');
    pick = tidyPicked(pick, [7], true);
    assert.equal(pick.conversations, 2);
    assert.equal(tidyPickText({ conversations: 2, chats: 3, total: 12 }), '2 of 12 conversations are selected (3 chats).');
    pick = tidyPicked({ ...pick, all: true }, [1, 2], false);
    assert.deepEqual([...pick.chats], [7]);
    assert.equal(pick.conversations, 1);
    assert.equal(pick.all, false, 'one unticked: no longer all');
    assert.equal(tidyPicked(pick, [1, 2], false), pick, 'unticked twice: still once');
    assert.equal(tidyPicked(emptyTidyPick(), [], true).conversations, 0, 'nothing to tick');
    assert.equal(tidyPickText({ conversations: 1, chats: 1, total: 12 }), '1 of 12 conversations is selected (1 chat).');
    assert.equal(tidyPickText({ conversations: 0, chats: 0, total: 12 }), '');
    assert.equal(tidyPickText({ conversations: 12, chats: 15, total: 12, all: true }),
        'All 12 conversations are selected (15 chats).');
    assert.equal(tidyPickText({ conversations: 1, chats: 2, total: 1, all: true }),
        'The 1 conversation is selected (2 chats).');
    assert.equal(tidyPickText({ conversations: 4990, chats: 10000, total: 6000, all: true }),
        'The first 4,990 of 6,000 conversations are selected (10,000 chats): act on them, then select the rest.');
    const { tidyAllLabel } = render;
    assert.equal(tidyAllLabel(12, false), 'Select all 12 conversations');
    assert.equal(tidyAllLabel(1, false), 'Select the 1 conversation');
    assert.equal(tidyAllLabel(1200, false), 'Select all 1,200 conversations');
    assert.equal(tidyAllLabel(12, true), 'Clear selection');
    assert.ok(tidyFn('function renderTidyPick(').includes('el.tidyAll.textContent = tidyAllLabel(total, pick.all);'));
});

test('Tidy up: the count found is said with the two choices, and an empty list says what is always left out', () => {
    const { tidyStats, tidyEmptyHtml } = render;
    assert.equal(tidyStats({ total: 12, q: '', workspace: '', most: 2, quiet: 6 }),
        '12 conversations of at most 2 questions with nothing new for 6 months');
    assert.equal(tidyStats({ total: 1, q: 'kafka', workspace: 'shop', most: 1, quiet: 12 }),
        '1 conversation of at most 1 question with nothing new for 12 months for “kafka” in shop');
    const empty = tidyEmptyHtml({ q: '<b>', workspace: 'shop', most: 2, quiet: 6 }).replace(/\s+/g, ' ');
    assert.ok(empty.includes('<h3>Nothing to tidy up in this workspace</h3>'), empty);
    assert.ok(empty.includes('&lt;b&gt;') && !empty.includes('<b>'), 'the words are escaped');
    for (const kept of ['starred answer', 'pinned', 'note kept', 'highlight', 'checklist item left to do', 'reminder']) {
        assert.ok(empty.includes(kept), kept);
    }
    assert.ok(tidyEmptyHtml({ q: '', workspace: '', most: 5, quiet: 3 }).includes('<h3>Nothing to tidy up</h3>'));
    const list = tidyFn('function renderConversations(');
    assert.ok(list.includes('state.tidy ? tidyStats({ total, q: state.q, workspace, ...state.tidy })'), list);
    assert.ok(list.includes('state.tidy ? tidyEmptyHtml({ q: state.q, workspace, ...state.tidy })'), list);
});

test('Tidy up: each card has a box to tick, named by the conversation, only in Tidy up', () => {
    const { conversationCardHtml } = render;
    const id = `conv-${CONVERSATION.firstId}`;
    assert.ok(!conversationCardHtml({ ...CONVERSATION }, 'UTC').includes('tidy-pick'));
    const card = conversationCardHtml({ ...CONVERSATION, chatIds: [12, 40] }, 'UTC', { picked: false });
    assert.ok(card.includes(`<input type="checkbox" class="tidy-pick" data-act="tidy-pick" aria-label="Select" aria-describedby="${id}">`), card);
    assert.ok(card.indexOf('tidy-pick') < card.indexOf('class="card-ws"'), 'first on the card');
    assert.ok(conversationCardHtml({ ...CONVERSATION }, 'UTC', { picked: true }).includes(`aria-describedby="${id}" checked>`));
    const make = tidyFn('function conversationCard(');
    assert.ok(make.includes("if (c.chatIds) card.dataset.chats = c.chatIds.join(',');"), make);
    // in Tidy up each card gets its box, ticked when all its chats are
    assert.ok(make.includes('conversationCardHtml(c, undefined, state.tidy && c.chatIds\n'
        + '        ? { picked: c.chatIds.every(id => state.tidyPick.chats.has(id)) } : null);'), make);
    const click = tidyFn('function onConversationCardClick(');
    assert.ok(click.includes("if (act === 'tidy-pick') return pickTidy(card, event.target.checked);"), click);
    assert.ok(click.indexOf('tidy-pick') < click.indexOf("act === 'tag-conv'"), 'a tick never opens the conversation');
});

test('Tidy up: Delete asks first, goes in rounds through the usual bulk delete and offers Undo; Move is the usual Move', () => {
    const del = tidyFn('async function deleteTidy(');
    assert.ok(del.includes('await confirmDialog(tidyDeleteQuestion('), del);
    assert.ok(del.includes('inChunks(ids, TIDY_ROUND, chunk => api.bulkDeletePrompts(chunk)'), del);
    assert.ok(del.includes('() => restoreChats(gone)'), del);
    assert.ok(del.indexOf('confirmDialog') < del.indexOf('bulkDeletePrompts'), 'asked before');
    assert.match(TIDY_APP, /\nconst TIDY_ROUND = 1000;/);
    const { tidyDeleteQuestion, tidyDeletedMessage } = render;
    assert.equal(tidyDeleteQuestion(3, 5, 30), 'Delete 3 conversations (5 chats)? They go to Recently deleted, '
        + 'where they wait 30 days before they are gone for good.');
    assert.equal(tidyDeleteQuestion(1, 1, 30), 'Delete 1 conversation (1 chat)? They go to Recently deleted, '
        + 'where they wait 30 days before they are gone for good.');
    assert.equal(tidyDeletedMessage(3, 5), 'Moved 3 conversations (5 chats) to Recently deleted');
    assert.equal(tidyDeletedMessage(2, 2), 'Moved 2 conversations to Recently deleted');
    assert.equal(tidyDeletedMessage(1, 1), 'Moved 1 conversation to Recently deleted');
    const move = tidyFn('function moveTidy(');
    assert.ok(move.includes('openMove({') && move.includes('load: async () => ({ ids })'), move);
    const all = tidyFn('async function selectAllTidy(');
    assert.ok(all.includes('api.tidyChatIds('), all);
    assert.ok(!/bulkDelete|movePrompts/.test(all), 'selecting never deletes or moves');
    const wiring = TIDY_APP.slice(TIDY_APP.indexOf("el.tidyBtn.addEventListener('click'"));
    assert.ok(wiring.startsWith("el.tidyBtn.addEventListener('click'"), 'the button is wired');
    for (const [control, fn] of [['tidyAll', 'selectAllTidy'], ['tidyDelete', 'deleteTidy'], ['tidyMove', 'moveTidy']]) {
        assert.ok(TIDY_APP.includes(`el.${control}.addEventListener('click', ${fn});`), control);
    }
});

test('Tidy up: its styles take the theme\'s colours only, so the dark theme suits it too', () => {
    const rules = [...STYLES.matchAll(/(\.tidy-[\w-]+[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 5, `${rules.length} rules`);
    let colours = 0;
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow|fill|stroke/.test(property)) continue;
            colours++;
            assert.ok(!/#[0-9a-f]{3,8}\b|rgba?\(|hsla?\(|\b(white|black|gr[ae]y|red|green|blue)\b/i.test(value),
                `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
    assert.ok(colours >= 4, `${colours} colours checked`);
    // on, the Tidy up button looks pressed, like the other buttons that stay on
    assert.match(STYLES, /\.tidy-btn\[aria-pressed="true"\] \{ border-color: var\(--fill\); background: var\(--fill\); color: var\(--on-fill\); \}/);
});

test('Sidebar folds: what a heading says, open or folded, and what this PC remembers', () => {
    const { SIDE_FOLDS, SIDE_FOLDS_KEY, sideFoldState, storedFolds, storeFolds } = render;
    assert.deepEqual(SIDE_FOLDS, ['pinned', 'workspaces', 'saved', 'templates', 'notes']);
    assert.equal(SIDE_FOLDS_KEY, 'promptbackup.sideFolds');
    assert.deepEqual(sideFoldState('workspaces', false, 12),
        { expanded: 'true', title: 'Fold away the workspaces', count: null }, 'open: no count beside the heading');
    assert.deepEqual(sideFoldState('workspaces', true, 12),
        { expanded: 'false', title: 'Show the workspaces', count: '12' }, 'folded: how many it holds');
    assert.equal(sideFoldState('pinned', true, 3).title, 'Show the pinned conversations');
    assert.equal(sideFoldState('saved', false, 0).title, 'Fold away the saved searches');
    assert.equal(sideFoldState('templates', true, 0).count, '0');
    assert.equal(sideFoldState('notes', true, 41).title, 'Show your notes');

    const kept = new Map();
    const storage = { getItem: k => kept.get(k) ?? null, setItem: (k, v) => kept.set(k, String(v)),
        removeItem: k => kept.delete(k) };
    assert.deepEqual([...storedFolds(storage)], [], 'at first every section is open');
    storeFolds(new Set(['notes', 'pinned']), storage);
    assert.equal(kept.get(SIDE_FOLDS_KEY), '["pinned","notes"]', 'in the sidebar\'s order');
    assert.deepEqual([...storedFolds(storage)], ['pinned', 'notes']);
    storeFolds(new Set(), storage);
    assert.equal(kept.has(SIDE_FOLDS_KEY), false, 'nothing folded: nothing kept');
    kept.set(SIDE_FOLDS_KEY, '["notes","filters","bogus"]');
    assert.deepEqual([...storedFolds(storage)], ['notes'], 'only the sections that fold');
    kept.set(SIDE_FOLDS_KEY, '{not json');
    assert.deepEqual([...storedFolds(storage)], [], 'spoilt: every section open');
    kept.set(SIDE_FOLDS_KEY, '{"notes":true}');
    assert.deepEqual([...storedFolds(storage)], []);
    const off = { getItem() { throw new Error('off'); }, setItem() { throw new Error('off'); },
        removeItem() { throw new Error('off'); } };
    assert.deepEqual([...storedFolds(off)], [], 'storage switched off');
    storeFolds(new Set(['notes']), off); // and nothing thrown
});

test('Sidebar folds: the five headings are buttons that fold their own list away', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    for (const [fold, name, controls] of [['pinned', 'Pinned', 'pinned-list'],
        ['workspaces', 'Workspaces', 'workspace-list'], ['saved', 'Saved searches', 'saved-list'],
        ['templates', 'Prompt library', 'templates-list templates-hint'], ['notes', 'My Notes', 'notes-list']]) {
        assert.ok(page.includes(`<button type="button" class="side-fold" data-fold="${fold}" aria-expanded="true" `
            + `aria-controls="${controls}"><span class="chevron" aria-hidden="true">›</span><span `
            + `class="side-fold-name">${name}</span><span class="count" hidden></span></button>`), fold);
    }
    assert.equal(page.match(/class="side-fold"/g).length, 5, 'Filters stays open');
    assert.ok(!/<span>(Pinned|Workspaces|Saved searches|Prompt library|My Notes)<\/span>/.test(page), 'no plain titles left');

    const folds = functionSource(app, 'function renderFolds(');
    assert.match(folds, /const s = sideFoldState\(name, shut, counts\[name\] \?\? 0\);/);
    assert.match(folds, /button\.setAttribute\('aria-expanded', s\.expanded\);/);
    assert.match(folds, /count\.hidden = s\.count === null;/);
    assert.match(folds, /const \[list, \.\.\.more\] = button\.getAttribute\('aria-controls'\)\.split\(' '\)/);
    assert.match(folds, /if \(list\) list\.hidden = shut;/, 'open again: the list shows');
    assert.match(folds, /more\.forEach\(e => \{ if \(e\) e\.hidden = true; \}\);/, 'the templates hint only hides');
    assert.match(folds, /querySelectorAll\('\.side-title-btn'\)\.forEach\(b => \{ b\.hidden = true; \}\);/,
        'Newest first and Back to A–Z go with the list');
    const sidebar = functionSource(app, 'function renderSidebar(');
    assert.match(sidebar, /renderFolds\(\{ pinned: pinned\.length, workspaces: state\.workspaces\.length,\s*saved: state\.savedSearches\.length, templates: state\.templates\.length, notes: totalNotes \}\);/);
    assert.ok(sidebar.indexOf('renderFolds(') > sidebar.indexOf('el.templatesHint.hidden'),
        'after the hint and the title buttons are set for an open section');
    const toggle = functionSource(app, 'function toggleFold(');
    assert.match(toggle, /if \(folded\.has\(name\)\) folded\.delete\(name\);\s*else folded\.add\(name\);/);
    assert.match(toggle, /storeFolds\(folded\);\s*renderSidebar\(\);/);
    assert.match(functionSource(app, 'function foldedSections('), /sideFolds\.folded \?\?= storedFolds\(\);/,
        'read from this PC once, when the sidebar is first drawn');
    assert.match(app, /document\.querySelectorAll\('\.side-fold'\)\.forEach\(b => b\.addEventListener\('click', toggleFold\)\);/);
    assert.match(STYLES, /\.side-fold \{[^}]*margin-right: auto;[^}]*text-transform: inherit;[^}]*\}/,
        'the heading\'s own look, the buttons beside it on the right');
    assert.match(STYLES, /\.side-fold \.chevron \{[^}]*transform: rotate\(90deg\);[^}]*\}/, 'open: pointing down');
    assert.match(STYLES, /\.side-fold\[aria-expanded="false"\] \.chevron \{ transform: none; \}/);
    assert.match(STYLES, /@media \(prefers-reduced-motion: reduce\) \{ \.side-fold \.chevron \{ transition: none; \} \}/);
});

test('Workspace order: the buttons, where a move goes and what a screen reader hears', () => {
    const { pinOrderButtonsHtml, wsMovedText, workspacesInOwnOrder, WORKSPACES_AZ_TEXT } = render;
    const middle = pinOrderButtonsHtml('Kafka <& co>', 1, 3, false, 'ws');
    assert.ok(middle.startsWith('<button class="icon-btn" data-action="ws-up" title="Move up (Alt+↑); with Shift, '
        + 'to the top" aria-label="Move Kafka &lt;&amp; co&gt; up" aria-keyshortcuts="Alt+ArrowUp"><svg'), middle);
    assert.ok(middle.includes('data-action="ws-down" title="Move down (Alt+↓); with Shift, to the bottom" '
        + 'aria-label="Move Kafka &lt;&amp; co&gt; down"'), middle);
    assert.match(pinOrderButtonsHtml('Kafka', 0, 3, false, 'ws'), /data-action="ws-up"[^>]* aria-disabled="true">/);
    assert.match(pinOrderButtonsHtml('Beds', 1, 3, false), /data-action="pin-up"/, 'the Pinned list as before');

    assert.equal(wsMovedText('Kafka', 'up', 3, 2, 8), 'Moved Kafka to 2 of 8');
    assert.equal(wsMovedText('Kafka', 'down', 3, 4, 8), 'Moved Kafka to 4 of 8');
    assert.equal(wsMovedText('Kafka', 'top', 5, 1, 8), 'Moved Kafka to 1 of 8');
    assert.equal(wsMovedText('Kafka', 'bottom', 5, 8, 8), 'Moved Kafka to 8 of 8');
    assert.equal(wsMovedText('Kafka', 'drag', 6, 2, 8), 'Moved Kafka to 2 of 8');
    assert.equal(wsMovedText('Kafka', 'up', 1, 1, 8), 'Kafka is already at the top');
    assert.equal(wsMovedText('Kafka', 'top', 1, 1, 8), 'Kafka is already at the top');
    assert.equal(wsMovedText('Kafka', 'down', 8, 8, 8), 'Kafka is already at the bottom');
    assert.equal(wsMovedText('Kafka', 'bottom', 8, 8, 8), 'Kafka is already at the bottom');

    assert.equal(workspacesInOwnOrder([{ listRank: null }, { listRank: null }]), false, 'by name');
    assert.equal(workspacesInOwnOrder([{}, {}]), false, 'from an app before the order');
    assert.equal(workspacesInOwnOrder([{ listRank: 2 }, { listRank: 1 }]), true);
    assert.equal(workspacesInOwnOrder([]), false);
    assert.equal(WORKSPACES_AZ_TEXT, 'The workspaces are back in A–Z order, by name');
});

test('Workspace order: Move up and down, Alt+arrows, dragging and Back to A–Z are wired', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.ok(app.includes("orderWorkspaces: order => request('PUT', '/api/workspaces/order', { order }),"));
    assert.ok(app.includes("workspacesAZ: () => request('DELETE', '/api/workspaces/order'),"));
    assert.match(page, /<button type="button" class="text-btn side-title-btn" id="workspaces-az" hidden\s+title="List the workspaces by name again, A to Z">Back to A–Z<\/button>\s*<button class="icon-btn" id="add-workspace"/);
    assert.match(app, /workspacesAz: \$\('#workspaces-az'\),/);

    const sidebar = functionSource(app, 'function renderSidebar(');
    assert.match(sidebar, /const workspaceItem = \(w, isArchived = false, order = null\) => sideItem\(\{/);
    assert.match(sidebar, /room: colored, title: workspaceTitle\(w, isArchived\), order,/);
    assert.match(sidebar, /\.\.\.listed\.map\(\(w, i\) => workspaceItem\(w, false,\s*listed\.length > 1 \? \{ at: i, total: listed\.length, action: 'ws' \} : null\)\),/,
        'one workspace alone has nowhere to go');
    assert.match(sidebar, /\.\.\.\(archivedOpen \? archived\.map\(w => workspaceItem\(w, true\)\) : \[\]\)\);/,
        'archived ones keep no buttons');
    assert.match(sidebar, /el\.workspacesAz\.hidden = !workspacesInOwnOrder\(state\.workspaces\);/);

    const click = functionSource(app, 'function onSidebarClick(');
    assert.match(click, /if \(action === 'ws-up' \|\| action === 'ws-down'\) \{\s*return moveWorkspaceFrom\(event\.target\.closest\('\[data-action\]'\), wsId, event\.shiftKey,\s*event\.detail === 0\);/);
    assert.ok(click.indexOf('moveWorkspaceFrom') < click.indexOf('goTo(item.dataset)'), 'a move opens nothing');
    const from = functionSource(app, 'function moveWorkspaceFrom(');
    assert.match(from, /const up = button\.dataset\.action === 'ws-up';/);
    assert.match(from, /const way = shift \? \(up \? 'top' : 'bottom'\) : \(up \? 'up' : 'down'\);/);
    const key = functionSource(app, 'function onWorkspaceKey(');
    assert.match(key, /if \(!event\.altKey \|\| event\.ctrlKey \|\| event\.metaKey \|\| \(event\.key !== 'ArrowUp' && event\.key !== 'ArrowDown'\)\) \{/);
    assert.match(key, /const item = orderedWorkspaceItem\(event\.target\);\s*if \(!item\) return;\s*event\.preventDefault\(\);/);
    assert.match(functionSource(app, 'function orderedWorkspaceItem('),
        /target\.closest\?\.\('\.side-item\[draggable="true"\]\[data-ws\]'\) \?\? null/, 'only the ones in the order');

    const move = functionSource(app, 'async function moveWorkspace(');
    assert.match(move, /const ids = listedWorkspaceIds\(\);/);
    assert.match(move, /if \(from < 0 \|\| wsMoving\) return;/, 'one move at a time');
    assert.match(move, /if \(way !== 'drag'\) sayInList\(wsMovedText\(name, way, from \+ 1, from \+ 1, ids\.length\)\);/);
    assert.match(move, /await api\.orderWorkspaces\(pinnedReordered\(ids, from, target\)\);/);
    assert.match(move, /await showWorkspacesAgain\(\);/);
    assert.match(move, /\(control \?\? entry\)\?\.focus\(\{ focusVisible: keyboard \}\);/);
    assert.match(move, /entry\?\.classList\.add\('moved'\);/);
    assert.match(move, /sayInList\(wsMovedText\(name, way, from \+ 1, target \+ 1, ids\.length\)\);/);
    assert.match(functionSource(app, 'function listedWorkspaceIds('),
        /return workspaceGroups\(state\.workspaces\)\.listed\.map\(w => w\.id\);/, 'the archived ones follow');
    assert.match(functionSource(app, 'async function showWorkspacesAgain('),
        /state\.workspaces = await api\.workspaces\(\)\.catch\(\(\) => state\.workspaces\);\s*renderSidebar\(\);/);

    const over = functionSource(app, 'function onWorkspaceDragOver(');
    assert.match(over, /if \(wsDrag === null \|\| !item\) return;\s*event\.preventDefault\(\);/);
    assert.match(over, /item\.classList\.add\(pinnedDropAfter\(item\.getBoundingClientRect\(\), event\.clientY\) \? 'drop-after' : 'drop-before'\);/);
    const drop = functionSource(app, 'function onWorkspaceDrop(');
    assert.match(drop, /const to = pinnedDropPlace\(ids\.indexOf\(dragged\), ids\.indexOf\(Number\(item\.dataset\.ws\)\),/);
    assert.match(drop, /moveWorkspace\(dragged, 'drag', \{ to \}\);/);
    for (const [type, handler] of [['keydown', 'onWorkspaceKey'], ['dragstart', 'onWorkspaceDragStart'],
        ['dragover', 'onWorkspaceDragOver'], ['drop', 'onWorkspaceDrop'], ['dragend', 'endWorkspaceDrag']]) {
        assert.ok(app.includes(`el.workspaceList.addEventListener('${type}', ${handler});`), type);
    }
    assert.match(app, /el\.workspacesAz\.addEventListener\('click', workspacesByName\);/);

    const az = functionSource(app, 'async function workspacesByName(');
    assert.match(az, /const before = state\.workspaces\.map\(w => w\.id\);/);
    assert.match(az, /await api\.workspacesAZ\(\);/);
    assert.match(az, /undoToast\(WORKSPACES_AZ_TEXT, \(\) => restoreWorkspaceOrder\(before\)\);/, 'with Undo');
    assert.match(az, /el\.workspaceList\.querySelector\('\.side-item\[draggable="true"\]'\)\?\.focus\(\);/,
        'the keys are not lost with the button');
    const undo = functionSource(app, 'async function restoreWorkspaceOrder(');
    assert.match(undo, /const order = ids\.filter\(id => here\.has\(id\)\);/, 'only the ones still here');
    assert.match(undo, /if \(order\.length\) await api\.orderWorkspaces\(order\)/);
    assert.match(app, /\{ where: 'In the workspaces of the sidebar', keys: \[\s*\{ keys: \['Alt\+ArrowUp', 'Alt\+ArrowDown'\],\s*what: 'Move the workspace up or down in your order; with Shift, to the top or the bottom' \},/);
});

test('Sidebar folds: their styles take the theme\'s colours only, so the dark theme suits them too', () => {
    const rules = [...STYLES.matchAll(/(\.side-fold[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 4, `${rules.length} rules`);
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow|fill|stroke/.test(property)) continue;
            assert.ok(!/#[0-9a-f]{3,8}\b|rgba?\(|hsla?\(|\b(white|black|gr[ae]y|red|green|blue)\b/i.test(value),
                `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
});

test('Back to the original chat: a link or a command only from the id each service makes', () => {
    const { chatOrigin, resumeCommand } = render;
    const GPT = '6759a2c4-1f30-800c-9a3e-2b7f0c1d4e5a';
    const CLAUDE = '3f2b8c1e-7a4d-4e9b-b6c2-9d0e1f2a3b4c';
    const SESSION = '0b6e4f3a-2c1d-4e5f-8a9b-7c6d5e4f3a2b';
    assert.deepEqual(chatOrigin('chatgpt-export', GPT), { service: 'ChatGPT', url: `https://chatgpt.com/c/${GPT}` });
    assert.deepEqual(chatOrigin('claude-export', CLAUDE), { service: 'Claude', url: `https://claude.ai/chat/${CLAUDE}` });
    assert.deepEqual(chatOrigin('claude-code-import', SESSION, 'C:\\work\\shop-api'),
        { service: 'Claude Code', command: `cd 'C:\\work\\shop-api'; claude --resume ${SESSION}` });
    assert.deepEqual(chatOrigin('claude-code-import', SESSION),
        { service: 'Claude Code', command: `claude --resume ${SESSION}` }, 'no folder: the command alone');
    assert.equal(chatOrigin('chatgpt-export', GPT.toUpperCase()).url, `https://chatgpt.com/c/${GPT.toUpperCase()}`,
        'as the service wrote it');

    for (const source of ['claude-code-mcp', 'copilot-mcp', 'manual', 'chatgpt-web', 'Chatgpt-Export', '', null,
        undefined]) {
        assert.equal(chatOrigin(source, GPT), null, `source ${source}`);
    }
    for (const id of ['c1', '', null, undefined, 42, `${GPT}\n`, ` ${GPT}`, `${GPT} `, GPT.replaceAll('-', ''),
        `${GPT}/../../settings`, `${GPT}?x=1`, `${GPT}#top`, 'javascript:alert(1)', GPT.slice(0, -1),
        `${GPT.slice(0, -1)}g`, `{${GPT}}`, `${GPT}; rm -rf /`, `${SESSION}$(calc)`]) {
        assert.equal(chatOrigin('chatgpt-export', id), null, `id ${JSON.stringify(id)}`);
        assert.equal(chatOrigin('claude-code-import', id, 'C:\\work'), null, `session ${JSON.stringify(id)}`);
    }

    assert.equal(resumeCommand(SESSION, 'C:\\Users\\Ana Lee\\my app'),
        `cd 'C:\\Users\\Ana Lee\\my app'; claude --resume ${SESSION}`, 'spaces are fine between quotes');
    assert.equal(resumeCommand(SESSION, '/home/ana/shop $HOME'), `cd '/home/ana/shop $HOME'; claude --resume ${SESSION}`,
        'nothing in single quotes is expanded');
    for (const folder of ["C:\\O'Brien\\app", 'C:\\work\nrm -rf /', 'C:\\work\r', ' C:\\work', 'C:\\work ', '',
        'C:\\a\u0007b', null, undefined, 7]) {
        assert.equal(resumeCommand(SESSION, folder), `claude --resume ${SESSION}`, `folder ${JSON.stringify(folder)}`);
    }
});

test('Back to the original chat: the controls, their full names, and what a copy says', () => {
    const { chatOrigin, originHtml, originLineHtml, originCopiedText, RESUME_NOTE } = render;
    const GPT = '6759a2c4-1f30-800c-9a3e-2b7f0c1d4e5a';
    const SESSION = '0b6e4f3a-2c1d-4e5f-8a9b-7c6d5e4f3a2b';
    assert.equal(RESUME_NOTE, 'Claude Code deletes sessions older than 30 days, unless its cleanupPeriodDays '
        + 'setting says otherwise');

    const link = originHtml(chatOrigin('chatgpt-export', GPT));
    assert.ok(link.startsWith(`<a class="btn btn-outline btn-sm origin-open" href="https://chatgpt.com/c/${GPT}" `
        + 'target="_blank" rel="noopener noreferrer" aria-label="Open this conversation in ChatGPT (opens your browser)" '
        + `title="https://chatgpt.com/c/${GPT}">Open in ChatGPT <span aria-hidden="true">↗</span></a>`), link);
    assert.ok(link.endsWith(`<button type="button" class="text-btn origin-copy" data-origin-copy="https://chatgpt.com/c/${
        GPT}" aria-label="Copy the link to this conversation in ChatGPT">Copy link</button>`), link);
    assert.match(originHtml(chatOrigin('claude-export', GPT)),
        /aria-label="Open this conversation in Claude \(opens your browser\)"[^>]*>Open in Claude </);

    const command = originHtml(chatOrigin('claude-code-import', SESSION, 'C:\\R&D\\<app>'));
    assert.equal(command, `<button type="button" class="btn btn-outline btn-sm origin-copy" data-origin-copy="cd `
        + `&#39;C:\\R&amp;D\\&lt;app&gt;&#39;; claude --resume ${SESSION}" aria-label="Copy the command that resumes `
        + `this session in Claude Code" title="cd &#39;C:\\R&amp;D\\&lt;app&gt;&#39;; claude --resume ${SESSION}">Copy resume `
        + 'command</button>');
    assert.ok(!/<a\b/.test(command), 'nothing to open for a session on this PC');
    assert.equal(originHtml(null), '');

    assert.equal(originLineHtml(null), '', 'nothing shows for other chats');
    assert.equal(originLineHtml(chatOrigin('chatgpt-export', GPT)),
        `<p class="origin-line">${link}</p>`);
    assert.equal(originLineHtml(chatOrigin('claude-code-import', SESSION)),
        `<p class="origin-line">${originHtml(chatOrigin('claude-code-import', SESSION))}<span class="origin-note">${
            RESUME_NOTE}.</span></p>`, 'the plain note beside the command');

    assert.equal(originCopiedText(`https://chatgpt.com/c/${GPT}`), 'Link copied');
    assert.equal(originCopiedText(`claude --resume ${SESSION}`),
        `Command copied: paste it into PowerShell or another terminal. ${RESUME_NOTE}.`);
});

test('Back to the original chat: in an open chat and while reading on one page, opened only by a click', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const open = functionSource(app, 'async function openPrompt(');
    assert.match(open, /const origin = chatOrigin\(entry\.source, entry\.conversationId, workspaceFolder\(entry\.workspace\)\);/);
    assert.match(open, /<\/div>\s*\$\{originLineHtml\(origin\)\}\s*<p class="hl-tip"/, 'under the chat\'s details');
    assert.match(open, /body\.querySelector\('\.origin-copy'\)\?\.addEventListener\('click', e => copyOrigin\(e\.currentTarget\)\);/);
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /const origin = part\.kind === 'conversation'\s*\? chatOrigin\(part\.source, part\.conversationId, workspaceFolder\(part\.workspace\)\) : null;/);
    assert.match(reader, /root\.querySelector\('\.read-top-btns'\)\.insertAdjacentHTML\('beforeend', originHtml\(origin\)\);/);
    assert.match(reader, /root\.querySelector\('\.read-top-btns \.origin-copy'\)\?\.addEventListener\('click', e => copyOrigin\(e\.currentTarget\)\);/);
    assert.match(functionSource(app, 'function workspaceFolder('),
        /return state\.workspaces\.find\(w => w\.name === name\)\?\.path \?\? null;/);
    const copy = functionSource(app, 'function copyOrigin(');
    assert.match(copy, /const text = button\.dataset\.originCopy;/);
    assert.match(copy, /navigator\.clipboard\.writeText\(text\)\.then\(\(\) => toast\(originCopiedText\(text\)\),/);
    assert.match(copy, /\(\) => toast\(`Couldn't copy it\. It reads: \$\{text\}`, 'error'\)\);/, 'the text to type instead');
    assert.ok(!/(fetch|request)\([^)]*(chatgpt\.com|claude\.ai)/.test(app), 'the app itself fetches nothing there');
});

test('Back to the original chat: its styles take the theme\'s colours only, so the dark theme suits them too', () => {
    const rules = [...STYLES.matchAll(/(\.origin-[\w-]+[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 2, `${rules.length} rules`);
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow|fill|stroke/.test(property)) continue;
            assert.ok(!/#[0-9a-f]{3,8}\b|rgba?\(|hsla?\(|\b(white|black|gr[ae]y|red|green|blue)\b/i.test(value),
                `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
    assert.match(STYLES, /\.origin-line \{[^}]*display: flex;[^}]*flex-wrap: wrap;[^}]*\}/);
    assert.match(STYLES, /\.origin-note \{[^}]*color: var\(--muted\);[^}]*\}/);
});

test('Conversation length: the same estimate as Continue in a new chat, as the server counts it', () => {
    const { tokenEstimate } = render;
    // the texts of ConversationSizeApiTest: the server sums a conversation to the same number
    assert.equal(tokenEstimate('abcd привет' + '你好世界 안녕 😀𠀀' + 'ok' + 'fine'), 14);
    const edges = '\u2E7F\u2E80\u9FFF\uA000\uAC00\uD7AF\uD7B0\uF8FF\uF900\uFAFF\uFB00\u{1F600}\u{20000}\u007F\u0080';
    assert.equal(tokenEstimate(edges + 'x'), 11);
    assert.equal(tokenEstimate('abcd'.repeat(303)), 303);
    // eight of each edge: 2 tokens in English and code, 4 in other scripts, 8 in Chinese, Japanese and Korean
    const table = [['\u007F', 2], ['\u0080', 4], ['\u2E7F', 4], ['\u2E80', 8], ['\u9FFF', 8], ['\uA000', 4],
        ['\uAC00', 8], ['\uD7AF', 8], ['\uD7B0', 4], ['\uF8FF', 4], ['\uF900', 8], ['\uFAFF', 8], ['\uFB00', 4],
        ['\u{1F600}', 4], ['\u{1FBF0}', 4], ['\u{20000}', 8]];
    for (const [edge, tokens] of table) {
        assert.equal(tokenEstimate(edge.repeat(8)), tokens, `U+${edge.codePointAt(0).toString(16).toUpperCase()}`);
    }
});

test('Conversation length: the wording at 0%, 74%, 75%, 90% and over 100%', () => {
    const { conversationGauge } = render;
    const gauge = (tokens, size = 200_000) => conversationGauge(tokens, size);
    assert.deepEqual(gauge(0), { share: 0, level: 'ok', line: 'About 0 tokens · 0% of 200K', advice: '' });
    assert.deepEqual(gauge(1), { share: 0, level: 'ok', line: 'About 1 token · under 1% of 200K', advice: '' });
    assert.equal(gauge(1_234).line, 'About 1,200 tokens · under 1% of 200K', 'rounded as Continue in a new chat rounds');
    assert.equal(gauge(84_049).line, 'About 84,000 tokens · 42% of 200K');
    assert.deepEqual(gauge(148_000), { share: 74, level: 'ok', line: 'About 148,000 tokens · 74% of 200K', advice: '' });
    assert.equal(gauge(149_949).level, 'ok', '149,900 shown: 74%');
    assert.deepEqual(gauge(149_950), { share: 75, level: 'long', line: 'About 150,000 tokens · 75% of 200K',
        advice: 'Getting long: carry it on in a new chat' }, 'what it shows and what it says agree');
    assert.deepEqual(gauge(180_000), { share: 90, level: 'full', line: 'About 180,000 tokens · 90% of 200K',
        advice: 'Nearly full: carry it on in a new chat now, before your AI tool loses the start of it' });
    assert.equal(gauge(179_949).level, 'long');
    assert.equal(gauge(200_000).level, 'full', 'just fits');
    assert.deepEqual(gauge(260_000), { share: 130, level: 'over', line: 'About 260,000 tokens · 130% of 200K',
        advice: 'Longer than your AI tool holds: it no longer sees the start. Carry it on in a new chat' });
    assert.equal(gauge(200_100).level, 'over');

    assert.equal(gauge(96_000, 128_000).line, 'About 96,000 tokens · 75% of 128K');
    assert.equal(gauge(96_000, 128_000).level, 'long');
    assert.equal(gauge(300_000, 400_000).line, 'About 300,000 tokens · 75% of 400K');
    assert.deepEqual(gauge(84_000, 1_000_000), { share: 8, level: 'ok', line: 'About 84,000 tokens · 8% of 1M',
        advice: '' });
    assert.equal(gauge(1_200_000, 1_000_000).level, 'over');
});

test('Conversation length: the size menu, 200K to start with, remembered on this computer', () => {
    const { CONTEXT_WINDOWS, windowLabel, storedContextWindow, storeContextWindow } = render;
    assert.deepEqual(CONTEXT_WINDOWS, [128_000, 200_000, 400_000, 1_000_000]);
    assert.deepEqual(CONTEXT_WINDOWS.map(windowLabel), ['128K', '200K', '400K', '1M']);

    const kept = new Map();
    const storage = { getItem: key => kept.get(key) ?? null, setItem: (key, value) => kept.set(key, String(value)) };
    assert.equal(storedContextWindow(storage), 200_000, 'nothing chosen yet');
    storeContextWindow(400_000, storage);
    assert.deepEqual([...kept], [['promptbackup.contextWindow', '400000']]);
    assert.equal(storedContextWindow(storage), 400_000);
    for (const odd of ['300000', '', 'lots', '1e6x', '-200000']) {
        kept.set('promptbackup.contextWindow', odd);
        assert.equal(storedContextWindow(storage), 200_000, `kept ${JSON.stringify(odd)}`);
    }
    const off = { getItem: () => { throw new Error('storage off'); }, setItem: () => { throw new Error('off'); } };
    assert.equal(storedContextWindow(off), 200_000);
    assert.doesNotThrow(() => storeContextWindow(128_000, off));
    assert.equal(storedContextWindow(null), 200_000);
});

test('Conversation length: a meter with words for screen readers, the menu, and Continue once it gets long', () => {
    const { lengthMeterHtml, SIZE_ESTIMATE_TITLE } = render;
    assert.equal(SIZE_ESTIMATE_TITLE, 'An estimate, as Continue in a new chat makes it: about 4 characters a token in '
        + 'English and code, 2 in other scripts, 1 in Chinese, Japanese and Korean');

    const ok = lengthMeterHtml(84_000, 200_000);
    assert.match(ok, /^<span class="read-size-track" role="meter" aria-label="Length of this conversation, estimated" aria-valuemin="0" aria-valuemax="100" aria-valuenow="42" aria-valuetext="About 84,000 tokens · 42% of 200K"><span class="read-size-fill" style="width:42%"><\/span><\/span>/);
    assert.ok(ok.includes(`<span class="read-size-text" title="${SIZE_ESTIMATE_TITLE}">About 84,000 tokens · 42% of 200K</span>`), ok);
    assert.ok(ok.includes('<label class="read-size-window">Your AI tool holds <select class="form-field read-size-select" '
        + 'name="context-window"><option value="128000">128K tokens</option><option value="200000" selected>200K tokens'
        + '</option><option value="400000">400K tokens</option><option value="1000000">1M tokens</option></select></label>'),
        ok);
    assert.ok(!/read-size-advice|read-continue/.test(ok), 'nothing to do yet');

    const long = lengthMeterHtml(150_000, 200_000);
    assert.ok(long.includes('<span class="read-size-advice">Getting long: carry it on in a new chat</span>'), long);
    assert.ok(long.includes('<button type="button" class="btn btn-primary btn-sm read-continue" title="Copy this '
        + 'conversation as one message, to carry on in a new chat in any AI tool">Continue in a new chat</button>'), long);

    const over = lengthMeterHtml(260_000, 200_000);
    assert.match(over, /aria-valuenow="100" aria-valuetext="About 260,000 tokens · 130% of 200K"><span class="read-size-fill" style="width:100%">/,
        'the bar stops at full, the words say how far past');
    assert.ok(over.includes('Longer than your AI tool holds'), over);
    assert.match(lengthMeterHtml(84_000, 1_000_000), /<option value="1000000" selected>1M tokens<\/option>/);
    assert.match(lengthMeterHtml(84_000, 1_000_000), /aria-valuenow="8"/);
});

test('Conversation length: worked out once as a conversation opens, nothing for a chat alone', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /conversationSize: id => request\('GET', `\/api\/prompts\/\$\{id\}\/conversation\/size`\),/);
    const shell = functionSource(app, 'function readerShellHtml(');
    assert.match(shell, /<\/div>\s*<div class="read-size" data-level="ok" hidden><\/div>\s*<div class="read-cols">/,
        'under the line about the conversation');
    const reader = functionSource(app, 'async function openReader(');
    assert.match(reader, /if \(part\.questions >= 2\) showConversationSize\(root\.querySelector\('\.read-size'\), id, \(\) => turnAt\(reader\.current\)\);/);
    const show = functionSource(app, 'async function showConversationSize(');
    assert.match(show, /\(\{ tokens \} = await api\.conversationSize\(id\)\);/);
    assert.match(show, /catch \{\s*return; \/\/ [^\n]+\s*\}/, 'without a size the page reads on as before');
    assert.match(show, /box\.dataset\.level = conversationGauge\(tokens, size\)\.level;/);
    assert.match(show, /box\.innerHTML = lengthMeterHtml\(tokens, size\);/);
    assert.match(show, /box\.hidden = false;/);
    assert.match(show, /storeContextWindow\(Number\(e\.target\.value\)\);/);
    assert.match(show, /box\.querySelector\('\.read-size-select'\)\?\.focus\(\);/, 'the menu keeps the focus as it is drawn again');
    assert.match(show, /continueFromReader\(Number\(current\(\)\?\.dataset\.id\) \|\| id\)/);
    assert.equal((show.match(/api\.conversationSize\(/g) ?? []).length, 1, 'asked once, not again for another size');
    const from = functionSource(app, 'async function continueFromReader(');
    assert.match(from, /entry = await api\.getPrompt\(id\);/);
    assert.match(from, /continueConversation\(entry, \(\) => openReader\(id\)\);/, 'Back comes back to the page');
    assert.match(functionSource(app, 'async function continueConversation('),
        /async function continueConversation\(entry, back = \(\) => openPrompt\(entry\.id\)\) \{[\s\S]*missing, marks,\s*back \}\);/);
});

test('Conversation length: teal while there is room, the theme\'s warning colour from 75%', () => {
    const rules = [...STYLES.matchAll(/(\.read-size[\w-]*[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 5, `${rules.length} rules`);
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow|fill|stroke/.test(property)) continue;
            assert.ok(!/#[0-9a-f]{3,8}\b|rgba?\(|hsla?\(|\b(white|black|gr[ae]y|red|green|blue)\b/i.test(value),
                `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
    assert.match(STYLES, /\.read-size-fill \{[^}]*background: var\(--fill\);[^}]*\}/);
    assert.match(STYLES, /\.read-size:not\(\[data-level="ok"\]\) \.read-size-fill \{ background: var\(--warn-text\); \}/);
    assert.match(STYLES, /\.read-size-advice \{[^}]*color: var\(--warn-text\);[^}]*font-weight: 600;[^}]*\}/);
    assert.match(STYLES, /\.read-size\[hidden\] \{ display: none; \}/);
});

test('Claude Code sessions: kept automatically, when the last one was and what that run added', () => {
    const now = Date.parse('2026-12-18T10:00:00Z');
    const ago = minutes => new Date(now - minutes * 60_000).toISOString();
    assert.deepEqual(render.keepingLine({ turnedOff: false, lastKeptAt: ago(5), lastAdded: 12, sessionsKept: 3 }, now), {
        state: 'kept', button: 'Turn off',
        text: 'Claude Code sessions: kept automatically, last one 5 minutes ago (12 new chats)' });
    assert.equal(render.keepingLine({ lastKeptAt: ago(0), lastAdded: 1 }, now).text,
        'Claude Code sessions: kept automatically, last one just now (1 new chat)');
    assert.equal(render.keepingLine({ lastKeptAt: ago(26 * 60), lastAdded: 0 }, now).text,
        'Claude Code sessions: kept automatically, last one yesterday (nothing new)');
    assert.equal(render.keepingLine({ lastKeptAt: ago(-3), lastAdded: 2 }, now).text,
        'Claude Code sessions: kept automatically, last one just now (2 new chats)', 'a clock a little ahead');
    assert.deepEqual(render.keepingLine({ turnedOff: false, hookAddedAt: ago(1), lastKeptAt: null, lastAdded: 0 }, now), {
        state: 'kept', button: 'Turn off',
        text: 'Claude Code sessions: kept automatically. The first one is kept when a Claude Code session ends.' });
});

test('Claude Code sessions: not kept yet, turned off, and the hook taken out', () => {
    const now = Date.parse('2026-12-18T10:00:00Z');
    const ago = minutes => new Date(now - minutes * 60_000).toISOString();
    assert.deepEqual(render.keepingLine({ turnedOff: false, lastAdded: 0, sessionsKept: 0 }, now), {
        state: 'none', button: null, text: 'Claude Code sessions: not kept automatically yet. To keep each session '
            + 'when it ends, open PromptBackup - Connect AI tools from the Start menu.' });
    assert.deepEqual(render.keepingLine({ turnedOff: true, turnedOffAt: ago(2), lastKeptAt: ago(60), lastAdded: 3 }, now), {
        state: 'off', button: 'Turn on again', text: 'Claude Code sessions: turned off. PromptBackup takes its hook '
            + 'out of Claude Code when your next session ends.' });
    const out = { state: 'off', button: null, text: 'Claude Code sessions: not kept automatically, since '
        + 'PromptBackup\u2019s hook was taken out of Claude Code. To keep them again, open PromptBackup - Connect AI '
        + 'tools from the Start menu.' };
    assert.deepEqual(render.keepingLine({ turnedOff: true, hookRemovedAt: ago(1), lastKeptAt: ago(90) }, now), out);
    assert.deepEqual(render.keepingLine({ turnedOff: false, hookRemovedAt: ago(1) }, now), out,
        'turned on here, but only Connect AI tools puts the hook back');
});

test('Claude Code sessions: the line and its switch in Backup & restore, above Keep the sessions still on this PC', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /claudeCodeKeeping: \(\) => request\('GET', '\/api\/claude-code\/keeping'\),/);
    assert.match(app, /setClaudeCodeKeeping: turnedOff => request\('PUT', '\/api\/claude-code\/keeping', \{ turnedOff \}\),/);
    const dialog = functionSource(app, 'async function openBackupDialog(');
    assert.match(dialog, /<div class="section-label" id="keeping-label">Claude Code sessions<\/div>\s*<div class="keeping-row" role="group" aria-labelledby="keeping-label">\s*<p class="keeping-status" role="status">Checking\\u2026<\/p>\s*<button type="button" class="btn btn-outline btn-sm" data-keeping-toggle hidden><\/button>\s*<\/div>\s*<div class="section-label">Import from Claude Code<\/div>/);
    assert.match(dialog, /data-choose-code>Keep the sessions still on this PC\\u2026<\/button>/);
    assert.match(dialog, /wireClaudeCodeKeeping\(body\);\s*wireClaudeCodeImport\(body\);/);
    const wire = functionSource(app, 'async function wireClaudeCodeKeeping(');
    assert.equal((wire.match(/api\.claudeCodeKeeping\(\)/g) ?? []).length, 1, 'asked once, when the dialog opens');
    assert.match(wire, /const turnOff = status\.dataset\.state !== 'off';/);
    assert.match(wire, /draw\(await api\.setClaudeCodeKeeping\(turnOff\)\);/);
    assert.match(wire, /toggle\.hidden = !line\.button;/, 'no button where there is nothing to switch');
    assert.match(wire, /if \(!toggle\.hidden\) toggle\.focus\(\);/, 'the keyboard stays on the switch');
    assert.match(wire, /catch \(e\) \{\s*status\.textContent = `Claude Code sessions: couldn\\u2019t be checked\. \$\{e\.message\}`;/);
    const rules = [...STYLES.matchAll(/(\.keeping-[\w-]*[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 2, `${rules.length} rules`);
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow/.test(property)) continue;
            assert.match(value, /^var\(--[\w-]+\)$/, `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
});

// Backup & restore › Also keep a copy in… (PBACKUP-14): a checked copy of each backup in a second folder
const COPIES = { folder: 'E:\\PromptBackup', chosenAt: '2026-12-18T09:00:00Z', keepNewest: null, lastCopyName: null,
    lastCopyAt: null, waiting: false, copying: false, problem: null, problemDetail: null, triedAt: null, nextTryAt: null,
    windows: true };

/** Lets every answer already given (resolved promises) be handled. */
const settle = () => new Promise(resolve => setTimeout(resolve, 0));

/** A stand-in for the page's elements of Also keep a copy in…: what wireBackupCopies reads and sets. */
function copiesPage() {
    const element = () => ({ textContent: '', dataset: {}, value: '', checked: false, disabled: false, hidden: false,
        isConnected: true, focused: 0, listeners: {}, addEventListener(type, fn) { this.listeners[type] = fn; },
        focus() { this.focused++; }, click() { this.listeners.click?.(); } });
    const els = { '.copies-status': element(), '[data-copies-folder]': element(), '[data-copies-save]': element(),
        '[data-copies-sync]': element(), '[data-copies-stop]': element(), '[data-copies-prune]': element(),
        '[data-copies-count]': element(), '.copies-files': element() };
    return { els, body: { querySelector: selector => els[selector] } };
}

/** Answers that come when the test says so: next() is what the page asked for, in order. */
function laterAnswers() {
    const asked = [];
    const call = (...args) => new Promise(resolve => asked.push({ args, resolve }));
    return { call, asked, next: () => asked.shift() };
}

test('Copies: the line says where the copies go and that the last one was checked', () => {
    const now = new Date(2026, 11, 19, 10, 0).getTime();
    const today = new Date(2026, 11, 19, 2, 31).toISOString();
    assert.deepEqual(render.copiesLine({ folder: null }, now),
        { state: 'none', text: 'No second copy yet: your backups are only on this PC\u2019s disk.' });
    assert.deepEqual(render.copiesLine({ ...COPIES, lastCopyAt: today }, now),
        { state: 'ok', text: 'Copies: E:\\PromptBackup. Last copy: 12/19/2026, 2:31:00 AM, checked.' },
        'in the app\'s usual time format, as the list of the backups there');
    assert.deepEqual(render.copiesLine(COPIES, now),
        { state: 'ok', text: 'Copies: E:\\PromptBackup. The first one is made after the next backup.' });
    assert.deepEqual(render.copiesLine({ ...COPIES, waiting: true, lastCopyAt: today }, now), { state: 'ok',
        text: 'Copies: E:\\PromptBackup. The newest backup is copied in a few minutes. Last copy: 12/19/2026, 2:31:00 AM, '
            + 'checked.' });
    assert.deepEqual(render.copiesLine({ ...COPIES, waiting: true, copying: true, lastCopyAt: today }, now), {
        state: 'ok', text: 'Copies: E:\\PromptBackup, copying the newest backup now\u2026 Last copy: 12/19/2026, 2:31:00 AM, '
            + 'checked.' });
    assert.equal(render.copiesLine({ ...COPIES, waiting: true, copying: true, problem: 'unplugged' }, now).text,
        'Copies: E:\\PromptBackup, copying the newest backup now\u2026', 'a copy under way says so, whatever the last try did');
});

test('Copies: a drive that isn\'t plugged in, a folder not there or not allowed yet, a failed copy, said plainly', () => {
    const now = new Date(2026, 11, 19, 10, 0).getTime();
    const yesterday = new Date(2026, 11, 18, 2, 31).toISOString();
    assert.deepEqual(render.copiesLine({ ...COPIES, problem: 'unplugged', waiting: true, lastCopyAt: yesterday }, now), {
        state: 'waiting', text: 'Copies: E:\\PromptBackup isn\u2019t there. Is the drive plugged in? (Network drives '
            + 'can\u2019t be used.) The newest backup waits and is copied when it\u2019s back. Last copy: 12/18/2026, 2:31:00 '
            + 'AM, checked.' });
    assert.equal(render.copiesLine({ ...COPIES, problem: 'unplugged' }, now).text,
        'Copies: E:\\PromptBackup isn\u2019t there. Is the drive plugged in? (Network drives can\u2019t be used.)',
        'a network drive a person mapped looks unplugged to the service');
    assert.equal(render.copiesLine({ ...COPIES, folder: '/media/usb/copies', problem: 'unplugged', windows: false }, now)
        .text, 'Copies: /media/usb/copies isn\u2019t there. Is the drive plugged in?');
    assert.deepEqual(render.copiesLine({ ...COPIES, problem: 'missing', waiting: true }, now), { state: 'waiting',
        text: 'Copies: E:\\PromptBackup isn\u2019t there, though its drive is. Make the folder, or choose another one; '
            + 'the newest backup waits until then.' });
    assert.equal(render.copiesLine({ ...COPIES, problem: 'missing' }, now).text,
        'Copies: E:\\PromptBackup isn\u2019t there, though its drive is. Make the folder, or choose another one.');
    const onedrive = { ...COPIES, folder: 'C:\\Users\\ana\\OneDrive\\PromptBackup', problem: 'denied', waiting: true };
    assert.deepEqual(render.copiesLine(onedrive, now), { state: 'waiting', text: 'Copies: PromptBackup may not see or '
        + 'write to C:\\Users\\ana\\OneDrive\\PromptBackup yet. If the folder isn\u2019t there, make it first. Then, to '
        + 'allow it once, open PromptBackup - Allow backup copies from the Start menu: Windows asks for your permission, '
        + 'then PromptBackup may write to this folder only. The newest backup waits until then.' });
    assert.ok(render.copiesLine({ ...onedrive, waiting: false }, now).text.endsWith('may write to this folder only.'),
        'nothing waits: nothing to say about it');
    assert.equal(render.copiesLine({ ...onedrive, folder: '/mnt/usb/copies', windows: false }, now).text,
        'Copies: PromptBackup may not see or write to /mnt/usb/copies yet. Give the account PromptBackup runs as '
        + 'permission to write to this folder. The newest backup waits until then.');
    const full = { ...COPIES, problem: 'failed', problemDetail: 'There is not enough space on the disk.', waiting: true };
    assert.equal(render.copiesLine(full, now).text, 'Copies: the last copy to E:\\PromptBackup didn\u2019t work (There '
        + 'is not enough space on the disk). It\u2019s tried again in a few minutes.', 'no full stop before the bracket');
    assert.equal(render.copiesLine({ ...full, nextTryAt: new Date(2026, 11, 19, 10, 20).toISOString() }, now).text,
        'Copies: the last copy to E:\\PromptBackup didn\u2019t work (There is not enough space on the disk). '
        + 'It\u2019s tried again at 12/19/2026, 10:20:00 AM.', 'after copies that failed in a row it says when the next try is');
});

test('Copies: a folder that can never be used says why and what to choose instead', () => {
    const now = new Date(2026, 11, 19, 10, 0).getTime();
    const google = { ...COPIES, folder: 'G:\\My Drive\\PromptBackup', problem: 'unusable', waiting: true,
        problemDetail: 'Google Drive\'s G: drive can\'t be used for copies. In Google Drive\'s settings, choose Mirror '
            + 'files, then pick a folder inside My Drive (C:\\Users\\<you>\\My Drive)' };
    assert.deepEqual(render.copiesLine(google, now), { state: 'waiting', text: 'Copies: G:\\My Drive\\PromptBackup '
        + 'can\u2019t be used. Google Drive\'s G: drive can\'t be used for copies. In Google Drive\'s settings, choose '
        + 'Mirror files, then pick a folder inside My Drive (C:\\Users\\<you>\\My Drive).' },
        'not "isn\'t there. Is the drive plugged in?": the service never sees that drive');
    assert.equal(render.copiesLine({ ...COPIES, folder: '\\\\nas\\share', problem: 'unusable',
        problemDetail: 'PromptBackup can\'t use network drives or folders: choose a folder on another drive, a USB drive, '
            + 'or a folder that OneDrive or Google Drive syncs' }, now).text, 'Copies: \\\\nas\\share can\u2019t be '
        + 'used. PromptBackup can\'t use network drives or folders: choose a folder on another drive, a USB drive, or a '
        + 'folder that OneDrive or Google Drive syncs.');
});

test('Copies: a folder chosen while a copy is made comes next, and one refused then says why', () => {
    const now = new Date(2026, 11, 19, 10, 0).getTime();
    const copying = { ...COPIES, waiting: true, copying: true };
    assert.deepEqual(render.copiesLine({ ...copying, next: { folder: 'F:\\New', keepNewest: 2 } }, now), { state: 'ok',
        text: 'Copies: E:\\PromptBackup, copying the newest backup now\u2026 Once this copy ends, the copies go to F:\\New.' });
    assert.equal(render.copiesLine({ ...copying, next: { folder: 'E:\\PromptBackup', keepNewest: 2 } }, now).text,
        'Copies: E:\\PromptBackup, copying the newest backup now\u2026 Once this copy ends, your change is saved.');
    assert.deepEqual(render.copiesLine({ folder: null, copying: true, next: { folder: 'F:\\New', keepNewest: null } }, now),
        { state: 'ok', text: 'Copies: checking F:\\New\u2026' }, 'the first folder, being checked');
    const refused = { folder: 'D:\\Backups', reason: 'The backups are written to that folder already: choose a folder '
        + 'on another drive, a USB drive, or a folder that OneDrive or Google Drive syncs' };
    assert.deepEqual(render.copiesLine({ ...COPIES, lastCopyAt: new Date(2026, 11, 19, 2, 31).toISOString(), refused }, now), {
        state: 'waiting', text: 'Copies: E:\\PromptBackup. Last copy: 12/19/2026, 2:31:00 AM, checked. D:\\Backups wasn\u2019t saved. '
            + 'The backups are written to that folder already: choose a folder on another drive, a USB drive, or a folder '
            + 'that OneDrive or Google Drive syncs.' });
    assert.ok(render.copiesLine({ ...COPIES, refused: { folder: 'D:\\X', reason: 'The device is not ready.' } }, now)
        .text.endsWith('D:\\X wasn\u2019t saved. The device is not ready.'), 'one full stop');
});

await testAsync('Copies: Save while a copy is made keeps the folder typed in the field, not the one in use', async () => {
    const { els, body } = copiesPage();
    const copies = laterAnswers();
    const choose = laterAnswers();
    const done = render.wireBackupCopies(body, { copies: copies.call, choose: choose.call, stop: async () => {},
        later: () => {}, cancel: () => {}, list: () => {} });
    copies.next().resolve({ ...COPIES, waiting: true, copying: true });
    await done;
    els['[data-copies-folder]'].value = 'F:\\New';
    els['[data-copies-save]'].click();
    choose.next().resolve({ ...COPIES, waiting: true, copying: true, next: { folder: 'F:\\New', keepNewest: null } });
    await settle();
    assert.equal(els['[data-copies-folder]'].value, 'F:\\New');
    assert.match(els['.copies-status'].textContent, /Once this copy ends, the copies go to F:\\New\.$/);
});

test('Copies: after 7 days without a copy while a backup waits, the line starts by saying so', () => {
    const now = new Date(2026, 11, 19, 10, 0).getTime();
    const daysAgo = d => new Date(now - d * 86_400_000).toISOString();
    const away = render.copiesLine({ ...COPIES, problem: 'unplugged', waiting: true, lastCopyAt: daysAgo(9) }, now);
    assert.equal(away.state, 'overdue');
    assert.ok(away.text.startsWith('No copy for 9 days, so your newest backups are only on this PC\u2019s disk. '
        + 'Copies: E:\\PromptBackup isn\u2019t there.'), away.text);
    assert.equal(render.copiesLine({ ...COPIES, problem: 'unplugged', waiting: true, lastCopyAt: daysAgo(6.9) }, now).state,
        'waiting', 'not before 7 days');
    const never = render.copiesLine({ ...COPIES, chosenAt: daysAgo(8), problem: 'denied', waiting: true }, now);
    assert.equal(never.state, 'overdue', 'counted from when the folder was chosen when no copy was made yet');
    assert.ok(never.text.startsWith('No copy for 8 days'), never.text);
    assert.equal(render.copiesLine({ ...COPIES, problem: 'unplugged', waiting: false, lastCopyAt: daysAgo(30) }, now).state,
        'waiting', 'nothing waits (no new backup): nothing is missing from the copies');
    assert.equal(render.copiesLine({ ...COPIES, problem: 'unplugged', waiting: true, lastCopyAt: daysAgo(1) }, now).text
        .startsWith('No copy'), false);
    const stuck = render.copiesLine({ ...COPIES, waiting: true, lastCopyAt: daysAgo(10) }, now);
    assert.equal(stuck.state, 'overdue', 'also when no problem is recorded but the newest backup still waits');
    assert.ok(stuck.text.startsWith('No copy for 10 days'), stuck.text);
    const copying = render.copiesLine({ ...COPIES, waiting: true, copying: true, lastCopyAt: daysAgo(8) }, now);
    assert.equal(copying.state, 'overdue', 'and while a copy is being made (it may hang on a drive)');
    assert.equal(render.copiesLine({ ...COPIES, waiting: false, lastCopyAt: daysAgo(30) }, now).state, 'ok');
});

test('Copies: Back up now says whether its copy was made and checked', () => {
    const file = { name: 'promptbackup-20261219-100000.json.gz', size: 2 * 1024 * 1024 };
    assert.equal(render.backupWrittenText({ ...file, copies: null }), 'Backup written (2.0 MB)');
    assert.equal(render.backupWrittenText({ ...file, copies: { ...COPIES, lastCopyAt: '2026-12-19T10:00:00Z' } }),
        'Backup written (2.0 MB) and copied to E:\\PromptBackup, checked');
    assert.equal(render.backupWrittenText({ ...file, copies: { ...COPIES, problem: 'missing', waiting: true } }),
        'Backup written (2.0 MB). Its copy waits: see Also keep a copy in\u2026');
    assert.equal(render.backupWrittenText({ ...file, copies: { ...COPIES, waiting: true, copying: true } }),
        'Backup written (2.0 MB). Its copy to E:\\PromptBackup is still being made: see Also keep a copy in\u2026');
});

await testAsync('Copies: Back up now can\'t be pressed twice while it waits for the backup and its copy', async () => {
    const btn = { textContent: 'Back up now', disabled: false, focused: 0, focus() { this.focused++; } };
    const run = laterAnswers();
    const said = [];
    let drawn = 0;
    const done = render.backUpNow(btn, { run: run.call, say: (...a) => said.push(a), typed: () => null,
        active: () => null, then: () => { drawn++; } });
    assert.equal(btn.disabled, true);
    assert.equal(btn.textContent, 'Backing up\u2026');
    run.next().resolve({ name: 'promptbackup-20261219-100000.json.gz', size: 2 * 1024 * 1024, copies: null });
    await done;
    assert.deepEqual(said, [['Backup written (2.0 MB)']]);
    assert.equal(drawn, 1);
    assert.equal(btn.disabled, false);
    assert.equal(btn.textContent, 'Back up now');

    const fails = render.backUpNow(btn, { run: async () => { throw new Error('The disk is full'); },
        say: (...a) => said.push(a), active: () => null, then: () => { drawn++; } });
    await fails;
    assert.deepEqual(said.at(-1), ['The disk is full', 'error']);
    assert.equal(drawn, 1, 'not drawn again');
    assert.equal(btn.disabled, false);
    assert.equal(btn.focused, 1, 'the keyboard is back on the button');

    // typing in the folder box meanwhile: a failure leaves the keyboard there (code review minor 6)
    const box = { value: 'F:\\New', selectionStart: 1, selectionEnd: 1, matches: s => s === '[data-copies-folder]' };
    await render.backUpNow(btn, { run: async () => { throw new Error('The disk is full'); },
        say: (...a) => said.push(a), active: () => box, then: () => { drawn++; } });
    assert.equal(btn.focused, 1, 'not taken from the folder box');
    assert.equal(btn.disabled, false);
});

await testAsync('Copies: a folder typed and not saved yet survives Back up now drawing the dialog again', async () => {
    const { els, body } = copiesPage();
    const done = render.wireBackupCopies(body, { copies: async () => ({ ...COPIES, keepNewest: null }), later: () => {},
        cancel: () => {}, list: () => {} });
    await done;
    const folder = els['[data-copies-folder]'];
    assert.equal(render.copiesTyped(body), null, 'nothing typed: the dialog shows what is saved');
    folder.value = 'F:\\New';
    folder.listeners.input();
    els['[data-copies-prune]'].checked = true;
    els['[data-copies-prune]'].listeners.change();
    els['[data-copies-count]'].value = '5';
    els['[data-copies-count]'].listeners.input();
    const typed = render.copiesTyped(body);
    assert.deepEqual(typed, { folder: 'F:\\New', prune: true, count: '5' });

    // Back up now hands it to the dialog it draws again ...
    const btn = { textContent: 'Back up now', disabled: false, focus() {} };
    let drawnWith;
    await render.backUpNow(btn, { run: async () => ({ name: 'promptbackup-20261219-100000.json.gz', size: 1024, copies: null }),
        say: () => {}, typed: () => typed, active: () => null, then: t => { drawnWith = t; } });
    assert.deepEqual(drawnWith, typed);

    // ... which shows it in place of what is saved, still to be saved
    const again = copiesPage();
    await render.wireBackupCopies(again.body, { copies: async () => ({ ...COPIES, keepNewest: null }), later: () => {},
        cancel: () => {}, list: () => {}, typed });
    assert.equal(again.els['[data-copies-folder]'].value, 'F:\\New');
    assert.equal(again.els['[data-copies-prune]'].checked, true);
    assert.equal(again.els['[data-copies-count]'].value, '5');
    assert.equal(again.els['[data-copies-count]'].disabled, false);
    assert.deepEqual(render.copiesTyped(again.body), typed, 'still not saved: kept again by the next Back up now');

    // once saved, the fields show what was saved and nothing is held back
    const choose = laterAnswers();
    const third = copiesPage();
    await render.wireBackupCopies(third.body, { copies: async () => COPIES, choose: choose.call, later: () => {},
        cancel: () => {}, list: () => {}, typed });
    third.els['[data-copies-save]'].click();
    choose.next().resolve({ ...COPIES, folder: 'F:\\New', keepNewest: 5 });
    await settle();
    assert.equal(render.copiesTyped(third.body), null);
});

await testAsync('Copies: Back up now draws the dialog again with the keyboard where it was', async () => {
    const run = async () => ({ name: 'promptbackup-20261219-100000.json.gz', size: 1024, copies: null });
    // typing in the folder box while the backup and its copy were made: the box keeps the keyboard and the caret
    const box = { value: 'F:\\New folder', selectionStart: 3, selectionEnd: 6, selectionDirection: 'backward',
        matches: selector => selector === '[data-copies-folder]' };
    const btn = { textContent: 'Back up now', disabled: false, focused: 0, focus() { this.focused++; } };
    let drawn;
    await render.backUpNow(btn, { run, say: () => {}, typed: () => ({ folder: box.value, prune: false, count: '10' }),
        active: () => box, then: (typed, keyboard) => { drawn = { typed, keyboard }; } });
    assert.deepEqual(drawn.keyboard, { caret: [3, 6, 'backward'] });
    assert.equal(drawn.typed.folder, 'F:\\New folder');
    assert.equal(btn.focused, 0, 'not on the old button');

    // pressed with the keyboard (the disabled button let go of it: on the page now) or anywhere else: on Back up now
    for (const active of [{ matches: () => false, tagName: 'BODY' }, null]) {
        await render.backUpNow(btn, { run, say: () => {}, typed: () => null, active: () => active,
            then: (typed, keyboard) => { drawn = { typed, keyboard }; } });
        assert.deepEqual(drawn.keyboard, { button: true });
    }
    assert.deepEqual(render.keyboardIn({ value: 'E:\\x', matches: () => true }), { caret: [4, 4, 'none'] },
        'no caret known: at the end');

    // the dialog drawn again puts the caret back once the box is filled again (filling it puts the caret at the end)
    const { els, body } = copiesPage();
    const folder = els['[data-copies-folder]'];
    folder.setSelectionRange = (...range) => { folder.range = range; };
    await render.wireBackupCopies(body, { copies: async () => ({ ...COPIES, keepNewest: null }), later: () => {},
        cancel: () => {}, list: () => {}, typed: drawn.typed ?? { folder: 'F:\\New folder', prune: false, count: '10' },
        caret: [3, 6, 'backward'] });
    assert.equal(folder.value, 'F:\\New folder');
    assert.equal(folder.focused, 1);
    assert.deepEqual(folder.range, [3, 6, 'backward']);
    // a caret past the end of what the box holds now: at its end
    const short = copiesPage();
    short.els['[data-copies-folder]'].setSelectionRange = (...range) => { short.els['[data-copies-folder]'].range = range; };
    await render.wireBackupCopies(short.body, { copies: async () => ({ ...COPIES, keepNewest: null }), later: () => {},
        cancel: () => {}, list: () => {}, caret: [40, 41, 'none'] });
    assert.deepEqual(short.els['[data-copies-folder]'].range, [15, 15, 'none'], short.els['[data-copies-folder]'].value);

    // and the dialog itself: the box with its caret, or Back up now, once it is drawn
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /wireBackupCopies\(body, \{ typed, caret: keyboard\?\.caret \}\);/);
    assert.match(app, /openModal\(\{\s+title: 'Backup & restore',[\s\S]*?\}\);\s+\/\/ [^\n]*\n\s+if \(keyboard\?\.caret\) putCaret\(folderBox, keyboard\.caret\);\s+else if \(keyboard\) backUp\.focus\(\);/);
});

test('Backup & restore says why the last backup failed, in plain words, until one is written again (PBACKUP-30)', () => {
    const failure = { at: '2026-12-22T02:30:05Z', reason: 'stopped', detail: 'PromptBackup stopped while writing it: '
        + 'it may have run out of memory, or the computer was turned off. Choose Back up now to try again.' };
    assert.equal(render.backupFailedText(failure),
        `The backup on ${new Date(failure.at).toLocaleString('en-US')} failed. ${failure.detail}`);
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const dialog = functionSource(app, 'async function openBackupDialog(');
    assert.match(dialog, /automatically\.<br>Folder: <code class="backup-dir"><\/code><\/p>\s*<p class="backup-failed" role="alert" hidden><\/p>\s*<div class="section-label">Backups<\/div>/,
        'under the folder, above the backups; read out when the dialog opens');
    assert.match(dialog, /const failed = body\.querySelector\('\.backup-failed'\);\s*if \(info\.failure\) \{\s*failed\.textContent = backupFailedText\(info\.failure\);\s*failed\.hidden = false;\s*\}/);
    const css = readFileSync(resolve(STATIC, 'styles.css'), 'utf8');
    assert.match(css, /\.backup-failed \{[^}]*color: var\(--danger\);[^}]*background: var\(--danger-soft\);[^}]*\}/);
});

test('Copies: the section in Backup & restore, labelled for screen readers, with the words about synced folders', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /backupCopies: \(\) => request\('GET', '\/api\/backup\/copies'\),/);
    assert.match(app, /chooseBackupCopies: \(folder, keepNewest\) => request\('PUT', '\/api\/backup\/copies', \{ folder, keepNewest \}\),/);
    assert.match(app, /stopBackupCopies: \(\) => request\('DELETE', '\/api\/backup\/copies'\),/);
    assert.match(app, /syncBackupCopies: \(\) => request\('POST', '\/api\/backup\/copies\/sync'\),/);
    assert.match(app, /backupCopyFiles: \(\) => request\('GET', '\/api\/backup\/copies\/files'\),/);
    assert.match(app, /restoreBackupCopy: \(name, fromElsewhere = false\) => request\('POST',\s*`\/api\/backup\/copies\/files\/\$\{encodeURIComponent\(name\)\}\/restore\$\{fromElsewhere \? '\?fromElsewhere=true' : ''\}`\),/);
    const dialog = functionSource(app, 'async function openBackupDialog(');
    // between the backups and Space used
    assert.match(dialog, /<p class="muted small backup-total" hidden><\/p>\s*<div class="section-label" id="copies-label">Also keep a copy in\\u2026<\/div>\s*<div class="copies" role="group" aria-labelledby="copies-label">\s*<p class="copies-status" role="status" data-state="none" tabindex="-1">Checking\\u2026<\/p>/);
    assert.ok(dialog.indexOf('id="copies-label"') < dialog.indexOf('id="space-label"'));
    assert.match(dialog, /<input type="text" class="form-field copies-folder" data-copies-folder spellcheck="false"\s+autocomplete="off" placeholder="E:\\\\PromptBackup" aria-label="Folder for a second copy of each backup">/);
    assert.match(dialog, /<button type="button" class="btn btn-outline" data-copies-save>Keep copies here<\/button>/);
    assert.match(dialog, /<button type="button" class="btn btn-outline" data-copies-sync hidden>Try again now<\/button>/);
    assert.match(dialog, /<button type="button" class="text-btn" data-copies-stop hidden>Stop copying<\/button>/);
    assert.match(dialog, /<label><input type="checkbox" data-copies-prune> Keep only the newest<\/label>\s*<input type="number" class="form-field copies-count" data-copies-count min="1" max="1000" step="1"\s+value="10" aria-label="How many copies to keep there" disabled>\s*<span>copies there<\/span>/);
    assert.ok(!/data-copies-prune checked/.test(dialog), 'Keep only the newest is off unless ticked');
    const words = dialog.slice(dialog.indexOf('<div class="note-box copies-note">'));
    const text = words.slice(0, words.indexOf('</div>')).replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
    assert.equal(text, 'After each backup, PromptBackup copies it to this folder, reads the copy back and checks that it '
        + 'matches. Choose a folder on another drive, a USB drive, or a folder that OneDrive or Google Drive syncs, so a '
        + 'failed or stolen disk, or a fresh install of Windows, can\\u2019t take your chats and every backup at once. For '
        + 'Google Drive, use a folder inside My Drive with Google Drive set to Mirror files. If the drive isn\\u2019t plugged in, the copy waits and is made when it\\u2019s back. Nothing there is deleted '
        + 'unless you keep only the newest copies: then, after each new copy, only older copies this PC made are deleted. '
        + 'Other PCs\\u2019 backups and every other file there are never touched. About synced folders: if OneDrive, Google Drive or a similar app syncs the folder, '
        + 'that app uploads each copy to its cloud. A backup holds every chat and note word for word, so choose a '
        + 'synced folder only if you\\u2019re happy for your chats to be kept there. PromptBackup itself only writes '
        + 'the file to the folder.');
    assert.match(dialog, /wireBackupCopies\(body, \{ typed, caret: keyboard\?\.caret \}\);\s*wireClaudeCodeKeeping\(body\);/);
    assert.match(dialog, /button\('Back up now', 'btn btn-primary', event => backUpNow\(event\.currentTarget\)\)/);
});

test('Copies: the switches work from the keyboard and nothing is deleted from the page', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const wire = functionSource(app, 'async function wireBackupCopies(');
    assert.match(wire, /const ask = use\.copies \?\? api\.backupCopies;/);
    assert.match(wire, /if \(copies\.copying\) \{\s*recheck = later\(\(\) => \{\s*if \(status\.isConnected\) answer\(ask\)\.catch\(\(\) => \{\}\);\s*\}, COPYING_RECHECK_MS\);/,
        'only while the dialog is open');
    assert.match(wire, /try \{\s*await answer\(call, refill\);/, 'the line (a live region) says what happened');
    assert.ok(!/toast\(copiesLine/.test(wire), 'no toast on top of the live region: said once');
    assert.match(wire, /status\.textContent = line\.text;\s*status\.dataset\.state = line\.state;/, 'text, never markup');
    assert.match(wire, /const choose = use\.choose \?\? api\.chooseBackupCopies;/);
    assert.match(wire, /choose\(folder\.value,\s*prune\.checked \? Number\(count\.value\) : null\), true\)/,
        'no number unless Keep only the newest is ticked');
    assert.match(wire, /if \(event\.key !== 'Enter'\) return;\s*event\.preventDefault\(\);\s*save\.click\(\);/, 'Enter saves');
    assert.match(wire, /count\.disabled = !prune\.checked;\s*if \(prune\.checked\) count\.focus\(\);/);
    assert.match(wire, /\(button\.hidden \? status : button\)\.focus\(\);/, 'the keyboard stays on the button, or the line');
    assert.match(wire, /again\.hidden = !copies\.folder \|\| copies\.copying \|\| \(!copies\.problem && !copies\.waiting\);/);
    assert.match(wire, /confirm\(`Stop copying backups to \$\{stopping\}\? The copies already there stay\.`,\s*'Stop copying', 'btn btn-primary'\)/);
    assert.match(wire, /catch \(e\) \{\s*status\.textContent = `Copies: couldn\\u2019t be checked\. \$\{e\.message\}`;/);
    const files = functionSource(app, 'function drawCopyFiles(');
    assert.match(files, /const heading = `Backups in \$\{listing\.folder\}`;/);
    assert.match(files, /<caption class="copies-sub"><\/caption><thead><tr><th>Created<\/th><th>Size<\/th><th>Made by<\/th>/,
        'the table has a caption (its name for screen readers) and says which copies this PC made');
    assert.match(files, /table\.caption\.textContent = heading;/);
    assert.match(files, /row\.insertCell\(\)\.textContent = f\.madeHere \? 'This PC' : 'Another PC or an earlier install';/,
        'a reinstalled Windows is a new PC to PromptBackup: its earlier copies are not "not this PC"');
    assert.match(files, /It merges `\s*\+ 'into the current data; nothing is deleted\.';/);
    assert.match(files, /await \(f\.madeHere \? confirmDialog\(question, 'Restore'\)\s*: confirmDialog\(`\$\{COPY_NOT_MADE_HERE\} \$\{question\}`, 'Restore', 'btn btn-danger', true\)\)/,
        'a backup this PC didn\'t make is restored only once the person confirms it, and Enter alone doesn\'t');
    assert.match(files, /await restoreCopy\(f\.name, !f\.madeHere, question\)/);
    assert.doesNotMatch(files, /tooLarge|Too large to restore from here/,
        'every copy has its Restore: a backup of any size is restored from the folder of the copies (PBACKUP-30)');
    const again = functionSource(app, 'async function restoreCopy(');
    assert.match(again, /if \(fromElsewhere \|\| e\.status !== 409\) throw e;\s*if \(!await confirmDialog\(`\$\{COPY_NOT_MADE_HERE\} \$\{question\}`, 'Restore', 'btn btn-danger', true\)\) return null;\s*return api\.restoreBackupCopy\(name, true\);/,
        'one changed since this PC made it is asked about too');
    const java = readFileSync(resolve(STATIC, '../../java/com/kvn/promptstore/backup/BackupCopies.java'), 'utf8');
    const said = java.match(/NOT_MADE_HERE = "([^"]+)"\s*\+\s*"([^"]+)";/);
    assert.ok(said, 'BackupCopies.NOT_MADE_HERE');
    assert.match(app, new RegExp(`const COPY_NOT_MADE_HERE = '${(said[1] + said[2]).replace("wasn't", 'wasn\\\\u2019t')
        .replace(/[.*+?^${}()|[\]]/g, '\\$&').replace(/ /g, "\\s*(?:'\\s*\\+\\s*')?\\s*")}\\.'`),
        'the page asks in the words the server uses');
    assert.ok(!/delete|remove/i.test(files.replace(/nothing is deleted/g, '')), 'the copies there are only listed and restored');
    assert.match(STYLES, /\.copies-table caption \{ caption-side: top; text-align: left; margin: 4px 0 2px; \}/);
    assert.match(STYLES, /#confirm-body \{ overflow-wrap: anywhere; \}/, 'a long folder path in a question wraps in the box');
    const confirmSource = functionSource(app, 'function confirmDialog(');
    assert.match(confirmSource, /function confirmDialog\(message, confirmLabel = 'Delete', confirmClass = 'btn btn-danger', cancelFirst = false\)/);
    assert.match(confirmSource, /\(cancelFirst \? cancel : ok\)\.focus\(\);/, 'Cancel has the focus when asked to');
    assert.ok(!/innerHTML = `/.test(files), 'names and folders go in as text');
});

await testAsync('Copies: while a copy is made, the line is asked again but what the person typed and the list stay', async () => {
    const { els, body } = copiesPage();
    const copies = laterAnswers();
    const choose = laterAnswers();
    const timers = [];
    const listed = [];
    const done = render.wireBackupCopies(body, { copies: copies.call, choose: choose.call, sync: copies.call,
        stop: async () => {}, later: (fn, ms) => timers.push({ fn, ms }), cancel: () => {}, list: f => listed.push(f) });
    const copying = { ...COPIES, keepNewest: 5, waiting: true, copying: true };
    copies.next().resolve(copying);
    await done;
    const folder = els['[data-copies-folder]'];
    const prune = els['[data-copies-prune]'];
    const count = els['[data-copies-count]'];
    assert.equal(folder.value, 'E:\\PromptBackup', 'filled when the dialog opens');
    assert.equal(prune.checked, true);
    assert.equal(count.value, 5);
    assert.deepEqual(listed, ['E:\\PromptBackup']);
    assert.equal(timers.length, 1);
    assert.equal(timers[0].ms, render.COPYING_RECHECK_MS);

    // the person types another folder and number meanwhile (and the focus is on a Restore button in the list)
    folder.value = 'F:\\New';
    prune.checked = false;
    count.value = '3';
    for (let i = 0; i < 2; i++) {
        timers.shift().fn();
        copies.next().resolve({ ...copying, problem: null });
        await settle();
        assert.equal(folder.value, 'F:\\New', 'the recheck never puts the folder back');
        assert.equal(prune.checked, false);
        assert.equal(count.value, '3');
        assert.deepEqual(listed, ['E:\\PromptBackup'], 'the list is not drawn again while the copy goes on');
        assert.equal(timers.length, 1, 'asked again a few seconds later');
    }
    assert.match(els['.copies-status'].textContent, /copying the newest backup now/);

    // the copy ends: the line says so and the list is drawn once more; nothing is asked any more
    timers.shift().fn();
    copies.next().resolve({ ...copying, copying: false, waiting: false, lastCopyAt: '2026-12-19T10:00:00Z' });
    await settle();
    assert.deepEqual(listed, ['E:\\PromptBackup', 'E:\\PromptBackup']);
    assert.equal(timers.length, 0);
    assert.equal(folder.value, 'F:\\New');

    // Save: what was typed is sent, and the answer fills the fields
    els['[data-copies-save]'].click();
    assert.deepEqual(choose.asked[0].args, ['F:\\New', null]);
    choose.next().resolve({ ...COPIES, folder: 'F:\\New', lastCopyAt: '2026-12-19T10:01:00Z' });
    await settle();
    assert.equal(folder.value, 'F:\\New');
    assert.deepEqual(listed.at(-1), 'F:\\New', 'another folder: its list');
    assert.equal(els['[data-copies-save]'].focused, 1, 'the keyboard stays on Save');
});

await testAsync('Copies: once Try again now worked and hides, the keyboard is on the line, not lost', async () => {
    const { els, body } = copiesPage();
    const copies = laterAnswers();
    const sync = laterAnswers();
    const done = render.wireBackupCopies(body, { copies: copies.call, sync: sync.call, stop: async () => {},
        later: () => {}, cancel: () => {}, list: () => {} });
    copies.next().resolve({ ...COPIES, problem: 'unplugged', waiting: true });
    await done;
    const again = els['[data-copies-sync]'];
    assert.equal(again.hidden, false);
    again.click();
    assert.equal(again.disabled, true, 'not pressed twice while it works');
    sync.next().resolve({ ...COPIES, lastCopyAt: '2026-12-19T10:00:00Z' });
    await settle();
    assert.equal(again.hidden, true);
    assert.equal(again.focused, 0);
    assert.equal(els['.copies-status'].focused, 1, 'the line (it says the copy was made) has the focus');

    // it didn't work: the button stays, and so does the focus
    const still = copiesPage();
    const ask = laterAnswers();
    const fails = laterAnswers();
    const wired = render.wireBackupCopies(still.body, { copies: ask.call, sync: fails.call, stop: async () => {},
        later: () => {}, cancel: () => {}, list: () => {} });
    ask.next().resolve({ ...COPIES, problem: 'unplugged', waiting: true });
    await wired;
    still.els['[data-copies-sync]'].click();
    fails.next().resolve({ ...COPIES, problem: 'unplugged', waiting: true });
    await settle();
    assert.equal(still.els['[data-copies-sync]'].focused, 1);
    assert.equal(still.els['.copies-status'].focused, 0);
});

await testAsync('Copies: Stop asks about the folder in use and then says the copies there stay', async () => {
    const { els, body } = copiesPage();
    const copies = laterAnswers();
    const asked = [];
    let stopped = 0;
    const done = render.wireBackupCopies(body, { copies: copies.call, stop: async () => { stopped++; },
        confirm: async question => { asked.push(question); return true; }, later: () => {}, cancel: () => {},
        list: () => {} });
    copies.next().resolve({ ...COPIES, lastCopyAt: '2026-12-19T10:00:00Z' });
    await done;
    els['[data-copies-folder]'].value = 'F:\\Typed but not saved';
    els['[data-copies-stop]'].click();
    await settle();
    assert.deepEqual(asked, ['Stop copying backups to E:\\PromptBackup? The copies already there stay.']);
    assert.equal(stopped, 1);
    copies.next().resolve({ ...COPIES, folder: null, lastCopyAt: null });
    await settle();
    assert.equal(els['.copies-status'].textContent,
        'Not copying any more. The copies already in E:\\PromptBackup stay there.');
    assert.equal(els['[data-copies-folder]'].value, '', 'the field is emptied');
    assert.equal(els['[data-copies-folder]'].focused, 1);
});

await testAsync('Copies: an answer to an earlier question never covers a later one', async () => {
    const { els, body } = copiesPage();
    const copies = laterAnswers();
    const timers = [];
    const done = render.wireBackupCopies(body, { copies: copies.call, sync: copies.call, stop: async () => {},
        later: fn => timers.push(fn), cancel: () => {}, list: () => {} });
    copies.next().resolve({ ...COPIES, waiting: true, copying: true });
    await done;
    timers.shift()(); // the recheck asks ...
    const slow = copies.next();
    els['[data-copies-sync]'].click(); // ... and Try again now asks after it
    copies.next().resolve({ ...COPIES, problem: 'unplugged', waiting: true });
    await settle();
    slow.resolve({ ...COPIES, waiting: true, copying: true }); // the recheck's answer comes last
    await settle();
    assert.match(els['.copies-status'].textContent, /isn\u2019t there/, 'Try again now\'s answer stays');
});

await testAsync('Copies: the list asks one question at a time and drops an answer meant for an earlier folder', async () => {
    const box = { hidden: false, replaceChildren() { this.cleared = (this.cleared ?? 0) + 1; } };
    const load = laterAnswers();
    const drawn = [];
    const show = render.copyFilesList(box, load.call, (into, listing, error) => drawn.push({ listing, error }));
    show('E:\\A');
    show('E:\\A');
    show('F:\\B');
    assert.equal(load.asked.length, 1, 'never a second request while one is under way');
    load.next().resolve({ folder: 'E:\\A', files: [] });
    await settle();
    assert.equal(drawn.length, 0, 'meant for E:\\A: dropped');
    assert.equal(load.asked.length, 1, 'asked once more, for F:\\B');
    assert.equal(box.cleared, undefined, 'the list there stays until the new one is in');
    load.next().resolve({ folder: 'F:\\B', files: [] });
    await settle();
    assert.deepEqual(drawn.map(d => d.listing.folder), ['F:\\B']);
    show('F:\\B');
    show(null); // Stop meanwhile
    assert.equal(box.hidden, true);
    load.next().resolve({ folder: 'F:\\B', files: [] });
    await settle();
    assert.equal(drawn.length, 1, 'nothing drawn after Stop');
    assert.equal(load.asked.length, 0);
});

test('Copies: its styles take the theme\'s colours only, the heads-up the theme\'s warning colour', () => {
    const rules = [...STYLES.matchAll(/(\.copies[\w-]*[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 8, `${rules.length} rules`);
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/color|background|border|outline|shadow|fill|stroke/.test(property)) continue;
            // a width or a style may come with it (outline: 2px solid var(--…)); a colour only as a theme variable
            assert.ok(!/#[0-9a-f]{3,8}\b|rgba?\(|hsla?\(|\b(?:white|black|gr[ae]y|red|green|blue|teal|orange|yellow)\b/i
                .test(value.replace(/var\(--[\w-]+\)/g, '')), `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
            if (/color|background/.test(property)) assert.match(value.trim(), /^var\(--[\w-]+\)$/, `${selector.trim()} ${property}`);
        }
    }
    assert.match(STYLES, /\.copies-status\[data-state="overdue"\] \{ color: var\(--warn-text\); font-weight: 600; \}/);
    assert.match(STYLES, /\.copies-status:focus-visible \{ outline: 2px solid var\(--teal-500\); outline-offset: 2px; border-radius: 2px; \}/,
        'the line can hold the focus (after Try again now worked) and shows it in the app\'s teal');
    assert.match(STYLES, /\.toast \{[^}]*overflow-wrap: anywhere;/, 'a toast with a long folder path wraps inside the toast');
});

// ---------------------------------------------------------------- the prompt library (PBACKUP-27)

/** Prompts as GET /api/templates sends them, sorted by name, with what the library tests need. */
const LIBRARY = [
    { id: 4, name: 'Bug report', command: 'bug-report', body: 'Write a bug report for {{issue}}.', fields: [{ id: 'issue', label: 'issue' }],
        description: '', tags: ['Writing', 'GitHub'], starredAt: null, useCount: 0, lastUsedAt: null,
        createdAt: '2026-12-04T10:00:00Z' },
    { id: 1, name: 'Code review', command: 'code-review', body: 'Review {{file}} for bugs.\nList each one.',
        fields: [{ id: 'file', label: 'file' }], description: 'Finds bugs before a merge', tags: ['Java', 'review'],
        starredAt: '2026-12-10T08:00:00Z', useCount: 7, lastUsedAt: '2026-12-20T09:00:00Z',
        createdAt: '2026-12-01T10:00:00Z' },
    { id: 3, name: 'Explain simply', command: 'explain-simply', body: 'Explain {{topic}} to a newcomer.', fields: [],
        description: '', tags: ['writing'], starredAt: null, useCount: 2, lastUsedAt: '2026-12-21T09:00:00Z',
        createdAt: '2026-12-03T10:00:00Z' },
    { id: 2, name: 'Résumé tips', command: 'resume-tips', body: 'Improve my résumé.', fields: [],
        description: 'For job hunts', tags: ['JAVA', 'career'], starredAt: '2026-12-11T08:00:00Z', useCount: 7,
        lastUsedAt: '2026-12-19T09:00:00Z', createdAt: '2026-12-02T10:00:00Z' },
];

test('Prompt files: the preview lists each prompt with what becomes of it, escaped', () => {
    const { promptFileListHtml } = render;
    const html = promptFileListHtml([{ name: '<b>A</b>', status: 'NEW', reason: null },
        { name: 'B', status: 'ALREADY_THERE', reason: 'Already in your library' },
        { name: '', status: 'NOT_IMPORTABLE', reason: 'The prompt needs a name' },
        { name: 'C (2)', status: 'NEW', reason: 'The name "C" is taken' }]);
    assert.ok(html.includes('&lt;b&gt;A&lt;/b&gt;') && !html.includes('<b>A</b>'));
    assert.match(html, /New<\/span>/);
    assert.match(html, /Already there<\/span>/);
    assert.match(html, /Not importable<\/span>[\s\S]*The prompt needs a name/);
    assert.match(html, /\(no name\)/);
});

test('Prompt files: what was added, skipped and left out, naming the limit of 200', () => {
    const { promptImportSummary, promptAddText } = render;
    assert.equal(promptImportSummary({ added: 10, alreadyThere: 0, notImportable: 10, overLimit: 10, limit: 200 }),
        '10 prompts added; 10 not added: the library keeps at most 200 prompts');
    assert.equal(promptImportSummary({ added: 1, alreadyThere: 2, notImportable: 3, overLimit: 1, limit: 200 }),
        '1 prompt added; 2 already there; 1 not added: the library keeps at most 200 prompts; 2 not importable');
    assert.equal(promptImportSummary({ added: 0, alreadyThere: 3, notImportable: 0, overLimit: 0, limit: 200 }),
        '0 prompts added; 3 already there');
    assert.equal(promptAddText(1), 'Add 1 prompt');
    assert.equal(promptAddText(12), 'Add 12 prompts');
    assert.equal(promptAddText(0), 'Nothing to add');
});

test('Prompt files: each prompt\'s text can be read in the preview, escaped', () => {
    const html = render.promptFileListHtml([{ name: 'A', status: 'NEW', reason: null, text: '<script>x</script>\nnext' }]);
    assert.match(html, /<details[\s\S]*<summary>[\s\S]*&lt;script&gt;x&lt;\/script&gt;\nnext<\/pre>/);
});

test('Prompt files: a file over 5 MB is refused before it is sent', () => {
    const { promptFileProblem } = render;
    assert.equal(promptFileProblem(5 * 1024 * 1024), '');
    assert.match(promptFileProblem(5 * 1024 * 1024 + 1), /5 MB/);
});

test('Prompt files: a double click on Export never passes the warning unread', () => {
    const { promptExportClick } = render;
    const state = { busy: false, warnedOf: null, shownAt: 0 };
    assert.equal(promptExportClick(state, 'csv', 1, 1000), 'check');
    assert.equal(promptExportClick({ ...state, busy: true }, 'csv', 1, 1000), 'ignore');
    const warned = { busy: false, warnedOf: 'csv', shownAt: 1000 };
    assert.equal(promptExportClick(warned, 'csv', 2, 3000), 'ignore', 'the second click of a double click');
    assert.equal(promptExportClick(warned, 'csv', 1, 1200), 'ignore', 'too soon to have been read');
    assert.equal(promptExportClick(warned, 'csv', 1, 2000), 'export');
    assert.equal(promptExportClick(warned, 'json', 1, 2000), 'check');
});

test('Prompt files: a held Enter presses Export once, so it never passes the warning', () => {
    const { ignoreHeldEnter } = render;
    let stopped = 0;
    const press = (key, repeat) => ignoreHeldEnter({ key, repeat, preventDefault: () => stopped++ });
    press('Enter', false);
    press('Tab', true);
    assert.equal(stopped, 0, 'the first Enter, and other keys held, do what they do');
    press('Enter', true);
    assert.equal(stopped, 1);
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(functionSource(app, 'function openPromptExport('), /save\.addEventListener\('keydown', ignoreHeldEnter\)/);
});

test('Prompt files: the export address names the format and only the prompts picked', () => {
    const { promptExportUrl } = render;
    assert.equal(promptExportUrl('csv'), '/api/templates/export?format=csv');
    assert.equal(promptExportUrl('json', [3, 5]), '/api/templates/export?format=json&ids=3&ids=5');
});

test('Prompt files: keys are warned of before an export, and cells a spreadsheet would run for CSV only', () => {
    const { exportWarningHtml } = render;
    const check = { secrets: [{ name: '<i>Deploy</i>', kinds: ['GitHub token'] }], formulas: ['Sum'] };
    assert.match(exportWarningHtml(check, 'json'), /GitHub token/);
    assert.ok(!exportWarningHtml(check, 'json').includes('<i>'));
    assert.ok(!/formula/.test(exportWarningHtml(check, 'json')));
    assert.match(exportWarningHtml(check, 'csv'), /formula[\s\S]*Sum/);
    assert.equal(exportWarningHtml({ secrets: [], formulas: ['Sum'] }, 'json'), '');
    assert.equal(exportWarningHtml({ secrets: [], formulas: [] }, 'csv'), '');
});

test('Prompt library: every tag once whatever its case, as first typed, the most used first', () => {
    const { libraryTags, libraryTagOffer, tagKey } = render;
    // writing, not Writing: Explain simply (#3) has had it longer than Bug report (#4)
    assert.deepEqual(libraryTags(LIBRARY).map(t => [t.key, t.label, t.count]), [
        ['java', 'Java', 2], ['writing', 'writing', 2], ['career', 'career', 1], ['github', 'GitHub', 1],
        ['review', 'review', 1]]);
    // one prompt with the same tag twice (saved behind the app's back) counts once
    assert.deepEqual(libraryTags([{ id: 9, tags: ['a', 'A', ' a '] }]).map(t => [t.label, t.count]), [['a', 1]]);
    assert.deepEqual(libraryTags([]), []);
    assert.deepEqual(libraryTagOffer(LIBRARY, 3), ['Java', 'writing', 'career']);
    assert.equal(tagKey('  Code   Review '), 'code review');
});

test('Prompt library: the search finds every word in the name, command, description, text or tags', () => {
    const { libraryShown, libraryWords } = render;
    const names = ui => libraryShown(LIBRARY, ui).map(t => t.name);
    assert.deepEqual(names({ q: 'review' }), ['Code review']);
    assert.deepEqual(names({ q: 'MERGE' }), ['Code review'], 'the description, without case');
    assert.deepEqual(names({ q: 'newcomer' }), ['Explain simply'], 'the text');
    assert.deepEqual(names({ q: 'github' }), ['Bug report'], 'a tag');
    assert.deepEqual(names({ q: 'resume-tips' }), ['Résumé tips'], 'the slash command');
    assert.deepEqual(names({ q: 'resume' }), ['Résumé tips'], 'without accents');
    assert.deepEqual(names({ q: 'bugs list' }), ['Code review'], 'every word, anywhere');
    assert.deepEqual(names({ q: 'bugs newcomer' }), []);
    assert.deepEqual(names({ q: '   ' }), ['Code review', 'Résumé tips', 'Bug report', 'Explain simply']);
    assert.deepEqual(libraryWords(' Résumé  TIPS '), ['resume', 'tips']);
});

test('Prompt library: a tag or Starred keeps only the prompts that have it; several tags must all match', () => {
    const { libraryShown, libraryFiltered } = render;
    const names = ui => libraryShown(LIBRARY, ui).map(t => t.name);
    assert.deepEqual(names({ tags: ['java'] }), ['Code review', 'Résumé tips'], 'Java and JAVA are one tag');
    assert.deepEqual(names({ tags: ['JAVA'] }), ['Code review', 'Résumé tips']);
    assert.deepEqual(names({ tags: ['java', 'career'] }), ['Résumé tips']);
    assert.deepEqual(names({ tags: ['writing'], q: 'bug' }), ['Bug report']);
    assert.deepEqual(names({ starred: true }), ['Code review', 'Résumé tips']);
    assert.deepEqual(names({ starred: true, tags: ['career'] }), ['Résumé tips']);
    assert.deepEqual(names({ tags: ['nothing-has-it'] }), []);
    assert.equal(libraryFiltered({ q: ' ', tags: [], starred: false }), false);
    assert.equal(libraryFiltered({ q: 'x', tags: [], starred: false }), true);
    assert.equal(libraryFiltered({ q: '', tags: ['java'], starred: false }), true);
    assert.equal(libraryFiltered({ q: '', tags: [], starred: true }), true);
});

test('Prompt library: sorted by name with the starred first, most used, recently used or recently added', () => {
    const { libraryShown, LIBRARY_SORTS } = render;
    const names = sort => libraryShown(LIBRARY, { sort }).map(t => t.name);
    assert.deepEqual(LIBRARY_SORTS, [['name', 'Name'], ['used', 'Most used'], ['recent', 'Recently used'],
        ['added', 'Recently added']]);
    assert.deepEqual(names('name'), ['Code review', 'Résumé tips', 'Bug report', 'Explain simply']);
    assert.deepEqual(names(undefined), names('name'), 'by name unless another sort is picked');
    // 7 uses each: the one used last first; never used last
    assert.deepEqual(names('used'), ['Code review', 'Résumé tips', 'Explain simply', 'Bug report']);
    assert.deepEqual(names('recent'), ['Explain simply', 'Code review', 'Résumé tips', 'Bug report']);
    assert.deepEqual(names('added'), ['Bug report', 'Explain simply', 'Résumé tips', 'Code review']);
    // a copy or a slash command run: the prompt moves up
    const used = LIBRARY.map(t => (t.id === 4 ? { ...t, useCount: 1, lastUsedAt: '2026-12-22T09:00:00Z' } : t));
    assert.deepEqual(libraryShown(used, { sort: 'recent' })[0].name, 'Bug report');
    const more = LIBRARY.map(t => (t.id === 3 ? { ...t, useCount: 8, lastUsedAt: '2026-12-22T09:00:00Z' } : t));
    assert.deepEqual(libraryShown(more, { sort: 'used' })[0].name, 'Explain simply');
    assert.notEqual(libraryShown(LIBRARY, { sort: 'used' }), LIBRARY, 'the list given stays in its order');
    assert.deepEqual(LIBRARY.map(t => t.id), [4, 1, 3, 2]);
});

test('Prompt library: the sort picked last is kept on this PC', () => {
    const { storedLibrarySort, storeLibrarySort, LIBRARY_SORT_KEY } = render;
    assert.equal(LIBRARY_SORT_KEY, 'promptbackup.librarySort');
    const kept = new Map();
    const storage = { getItem: k => kept.get(k) ?? null, setItem: (k, v) => kept.set(k, v), removeItem: k => kept.delete(k) };
    assert.equal(storedLibrarySort(storage), 'name');
    storeLibrarySort('used', storage);
    assert.equal(kept.get(LIBRARY_SORT_KEY), 'used');
    assert.equal(storedLibrarySort(storage), 'used');
    storeLibrarySort('name', storage);
    assert.ok(!kept.has(LIBRARY_SORT_KEY), 'the usual sort keeps nothing');
    kept.set(LIBRARY_SORT_KEY, 'sideways');
    assert.equal(storedLibrarySort(storage), 'name', 'anything else: by name');
    const off = { getItem() { throw new Error('off'); }, setItem() { throw new Error('off'); },
        removeItem() { throw new Error('off'); } };
    assert.equal(storedLibrarySort(off), 'name');
    storeLibrarySort('used', off); // and nothing thrown
    assert.equal(storedLibrarySort(undefined), 'name');
});

test('Prompt library: the line over the list and each prompt\'s uses, in plain words', () => {
    const { libraryCountText, libraryUsesText } = render;
    assert.equal(libraryCountText(0, 0, false), 'No prompts yet');
    assert.equal(libraryCountText(0, 0, true), 'No prompts yet');
    assert.equal(libraryCountText(30, 30, false), '30 prompts');
    assert.equal(libraryCountText(1, 1, false), '1 prompt');
    assert.equal(libraryCountText(3, 30, true), '3 of 30 prompts');
    assert.equal(libraryCountText(0, 30, true), 'No prompts match');
    assert.equal(libraryCountText(1200, 1200, false), '1,200 prompts');
    const now = Date.parse('2026-12-22T10:00:00Z');
    assert.equal(libraryUsesText({ useCount: 0, lastUsedAt: null }, now), 'Not used yet');
    assert.equal(libraryUsesText({}, now), 'Not used yet', 'a prompt from before the library');
    assert.equal(libraryUsesText({ useCount: 1, lastUsedAt: '2026-12-22T09:59:30Z' }, now), 'Used once · last used just now');
    assert.equal(libraryUsesText({ useCount: 7, lastUsedAt: '2026-12-21T09:00:00Z' }, now), 'Used 7 times · last used yesterday');
    assert.equal(libraryUsesText({ useCount: 1234, lastUsedAt: '2026-12-12T10:00:00Z' }, now),
        'Used 1,234 times · last used 10 days ago');
    assert.equal(libraryUsesText({ useCount: 2, lastUsedAt: '2026-12-22T10:05:00Z' }, now),
        'Used 2 times · last used just now', 'a clock a little ahead');
    assert.equal(libraryUsesText({ useCount: 3, lastUsedAt: null }, now), 'Used 3 times');
});

test('Prompt library: each prompt shows its description, tags, star and uses, every button named with it', () => {
    const { libraryItemHtml } = render;
    const now = Date.parse('2026-12-22T10:00:00Z');
    const review = libraryItemHtml(LIBRARY[1], now);
    assert.match(review, /<li class="lib-item starred" data-id="1">/);
    assert.match(review, /<button type="button" class="lib-star star-btn" data-act="star" aria-pressed="true"\s+aria-label="Star Code review"/);
    assert.match(review, /<h3 class="lib-name">Code review<\/h3> <code class="lib-command">\/mcp__prompt-backup__code-review<\/code>/);
    assert.match(review, /<p class="lib-about">Finds bugs before a merge<\/p>/);
    assert.match(review, /<ul class="lib-tags" aria-label="Tags"><li class="chip">Java<\/li><li class="chip">review<\/li><\/ul>/);
    assert.match(review, /<p class="lib-uses">Used 7 times · last used 2 days ago · 1 field to fill in<\/p>/);
    for (const [act, name] of [['use', 'Use'], ['copy', 'Copy'], ['edit', 'Edit'], ['delete', 'Delete']]) {
        assert.match(review, new RegExp(`data-act="${act}" aria-label="${name} Code review"`), act);
    }
    assert.equal((review.match(/<button /g) ?? []).length, 5, 'the star and four buttons');
    // no description: how the prompt starts; no tags: no list; not starred: a star to give
    const bug = libraryItemHtml(LIBRARY[0], now);
    assert.match(bug, /<p class="lib-about lib-start">Write a bug report for \{\{issue\}\}\.<\/p>/);
    assert.match(bug, /aria-pressed="false"\s+aria-label="Star Bug report"/);
    assert.match(bug, /<li class="lib-item" data-id="4">/);
    const bare = libraryItemHtml({ ...LIBRARY[2], tags: [], description: '' }, now);
    assert.ok(!bare.includes('lib-tags'));
    assert.match(bare, /Used 2 times · last used 1 day ago|Used 2 times · last used yesterday/);
    // whatever the name, description or tags hold stays text
    const nasty = libraryItemHtml({ ...LIBRARY[0], id: '7"><img src=x>', name: '<img src=x onerror=alert(1)>"',
        description: '<b>x</b>', tags: ['<i>t</i>'], body: '\n\n  <script>x</script>\n', command: 'a"b' }, now);
    assert.ok(!/<img|<script|<b>|<i>/.test(nasty), nasty);
    assert.match(nasty, /data-id="NaN"/);
    assert.match(nasty, /aria-label="Use &lt;img src=x onerror=alert\(1\)&gt;&quot;"/);
    assert.match(libraryItemHtml({ ...LIBRARY[0], body: '\n\n  <script>x</script>\n' }, now),
        /<p class="lib-about lib-start">&lt;script&gt;x&lt;\/script&gt;<\/p>/, 'how it starts: its first line with words');
});

test('Prompt library: Starred and the tags are toggles, a tag picked stays to be unpicked', () => {
    const { libraryFiltersHtml } = render;
    const html = libraryFiltersHtml(LIBRARY, { q: '', tags: ['java'], starred: false });
    assert.match(html, /<button type="button" class="chip lib-starred" data-filter="starred"\s+aria-pressed="false">/);
    assert.match(html, /Starred · 2<\/button>/);
    assert.match(html, /<span class="lib-tags-label" id="lib-tags-label">Tags <small>\(all must match\)<\/small><\/span>/);
    assert.match(html, /role="group" aria-labelledby="lib-tags-label"/);
    assert.match(html, /<button type="button" class="chip on" data-tag="java"\s+aria-pressed="true">Java · 2<\/button>/);
    assert.match(html, /data-tag="writing"\s+aria-pressed="false">writing · 2<\/button>/);
    const on = libraryFiltersHtml(LIBRARY, { q: '', tags: ['gone'], starred: true });
    assert.match(on, /class="chip lib-starred on" data-filter="starred"\s+aria-pressed="true"/);
    assert.match(on, /data-tag="gone"\s+aria-pressed="true">gone · 0<\/button>/);
    assert.match(libraryFiltersHtml([], { q: '', tags: [], starred: false }), /None yet: add some when you edit a prompt/);
    assert.ok(!libraryFiltersHtml([{ ...LIBRARY[0], tags: ['<b>x</b>'] }], { tags: [], starred: false }).includes('<b>'));
    // many tags: the most used show, the rest behind More tags, a picked one always in sight
    const many = Array.from({ length: 30 }, (_, i) => ({ id: i + 1, tags: [`t${String(i).padStart(2, '0')}`],
        starredAt: null }));
    many[0].tags.push('t29');
    const folded = libraryFiltersHtml(many, { tags: ['t20'], starred: false });
    assert.equal((folded.match(/data-tag=/g) ?? []).length, 17, '16 and the one picked');
    assert.match(folded, /data-tag="t29"[^>]*>t29 · 2</, 'the most used first');
    assert.match(folded, /data-tag="t20"\s+aria-pressed="true"/);
    assert.match(folded, /<button type="button" class="text-btn lib-more-tags" data-filter="more-tags"\s+aria-expanded="false">More tags \(13\)<\/button>/);
    const open = libraryFiltersHtml(many, { tags: [], starred: false, allTags: true });
    assert.equal((open.match(/data-tag=/g) ?? []).length, 30);
    assert.match(open, /aria-expanded="true">Fewer tags<\/button>/);
    const eighteen = libraryFiltersHtml(many.slice(1, 19), { tags: [], starred: false });
    assert.equal((eighteen.match(/data-tag=/g) ?? []).length, 18, 'two more than fit: all show, no button');
    assert.ok(!eighteen.includes('more-tags'));
});

test('Prompt library: an empty page says why, with a way on', () => {
    const { libraryEmptyHtml } = render;
    const none = libraryEmptyHtml(false);
    assert.match(none, /<h3>No prompts yet<\/h3>/);
    assert.match(none, /<b>Save to library<\/b>/);
    assert.match(none, /<button type="button" class="btn btn-primary btn-sm" data-act="new">New prompt<\/button>/);
    const nothing = libraryEmptyHtml(true);
    assert.match(nothing, /<h3>No prompts match<\/h3>/);
    assert.match(nothing, /<button type="button" class="btn btn-outline btn-sm" data-act="clear">Clear the search and filters<\/button>/);
});

test('Prompt library: the tags field gets a tag in use with one click, once', () => {
    const { addTagText } = render;
    assert.equal(addTagText('', 'Java'), 'Java');
    assert.equal(addTagText('review,  career ', 'Java'), 'review, career, Java');
    assert.equal(addTagText('review, java', 'Java'), 'review, java', 'already there in another case');
});

test('Prompt library: the page, its way in from the sidebar and Quick actions, and uses counted', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const page = readFileSync(resolve(STATIC, 'index.html'), 'utf8');
    assert.match(app, /starTemplate: id => request\('PUT', `\/api\/templates\/\$\{id\}\/star`\),/);
    assert.match(app, /unstarTemplate: id => request\('DELETE', `\/api\/templates\/\$\{id\}\/star`\),/);
    assert.match(app, /templateUsed: id => request\('POST', `\/api\/templates\/\$\{id\}\/used`\),/);
    // the sidebar: the page first under its heading, a popup over a narrow window's sidebar like the prompts
    assert.ok(page.includes('<span class="side-fold-name">Prompt library</span>'));
    assert.ok(page.includes('aria-label="New prompt in the library">+</button>'));
    assert.ok(page.includes('Open an answer, then <b>Save to library</b>.'));
    assert.ok(!/Template|template</.test(page.replace(/(id|class|aria-controls|data-fold)="[^"]*"/g, '')), 'no "template" left on the page');
    const side = functionSource(app, 'function librarySideItem(');
    assert.match(side, /name: 'All prompts', count: state\.templates\.length/);
    assert.match(side, /data: \{ template: 'library' \}/);
    assert.equal(render.closesSidebar({ template: 'library' }, false), false);
    assert.match(functionSource(app, 'function renderSidebar('), /el\.templatesList\.replaceChildren\(librarySideItem\(\), \.\.\.state\.templates\.map/);
    assert.match(functionSource(app, 'function onTemplateClick('), /if \(item\?\.dataset\.template === 'library'\) return openLibrary\(\);/);
    assert.match(functionSource(app, 'function finderAction('), /if \(a\.library\) return openLibrary\(\);/);
    // an answer's prompt goes to the library
    assert.match(app, /title="Keep this prompt in your prompt library to reuse, with \{\{fields\}\} for the parts that change">Save to library<\/button>/);
    assert.ok(!app.includes('>Save as template<'));
    // Copy in the page and Use's copy each copy, then count (how copyAndCount and withUses behave: tested below)
    const library = functionSource(app, 'async function openLibrary(');
    assert.match(library, /if \(!await copyAndCount\(t\.body, t\)\) \{/);
    assert.match(functionSource(app, 'function openTemplate('), /if \(!await copyAndCount\(fillTemplate\(t\.body, values\), t\)\) \{/);
    assert.match(functionSource(app, 'async function countUse('), /try \{\s*state\.templates = withUses\(state\.templates, t\.id, await api\.templateUsed\(t\.id\)\);\s*\} catch \{/);
    assert.ok(!functionSource(app, 'function openTemplate(').includes("navigator.clipboard.writeText(slashCommand(t)).then(() => { countUse"),
        'copying the command alone is no use: running it is, and the server counts that');
    // the page: a named search box, a labelled sort, counts read out politely, and the way back from Use and Edit
    assert.match(library, /<input type="search" class="form-field lib-q" aria-label="Search the prompt library"/);
    assert.match(library, /<label class="lib-sort-label">Sort <select class="lib-sort">/);
    assert.match(library, /<p class="lib-count" role="status"><\/p>/);
    assert.match(library, /<ul class="lib-list" aria-label="Prompts" aria-describedby="lib-keys"><\/ul>/);
    assert.match(library, /<span id="lib-keys">Up and Down move to the prompt above or below\.<\/span>/);
    assert.match(library, /ArrowDown: item\.nextElementSibling, ArrowUp: item\.previousElementSibling,\s+Home: list\.firstElementChild, End: list\.lastElementChild/);
    assert.match(library, /openTemplate\(t, \{ back: \(\) => openLibrary\(\{ focus: \{ id: t\.id, act: 'use' \}, load: false \}\) \}\)/);
    assert.equal((library.match(/load: false \}\)/g) ?? []).length, 3, 'Use, Edit and New prompt come back without a second load');
    assert.match(library, /if \(count\.textContent !== line\) count\.textContent = line;/, 'said once, when it changes');
    assert.match(library, /for \(const part of tools\) part\.hidden = !state\.templates\.length;/,
        'no prompts at all: only the way to add the first');
    assert.match(library, /openModal\(\{ title: 'Prompt library', body: root/);
    assert.match(library, /if \(fromSidebar\) modal\.focusBack = '#templates-list \.side-item\[data-template="library"\]';/,
        'closed, the keys go back to the sidebar entry, drawn anew meanwhile');
    // the form: a description and tags besides the name and the text
    const form = functionSource(app, 'function openTemplateForm(');
    assert.ok(!form.includes('maxLength'), 'maxlength counts an emoji as two characters');
    assert.match(form, /const most = LIBRARY_DESCRIPTION_MAX;\s+about\.addEventListener\('input', \(\) => \{\s+if \(charCount\(about\.value\) > most\) about\.value = firstChars\(about\.value, most\);/);
    assert.match(form, /description: about\.value,\s*tags: parseTags\(tags\.value\)/);
    assert.match(form, /formRow\('Description \(optional\)', about\), tagsRow, formRow\('Prompt', text\)/);
    assert.match(form, /title: template \? 'Edit prompt' : body \? 'Save to library' : 'New prompt',/);
    assert.match(form, /offer\.setAttribute\('aria-label', 'Tags you already use'\);/);
    assert.match(form, /aria-label="Add the tag \$\{\s*escapeHtml\(tag\)\}"/);
});

test('Prompt library: its look uses the theme\'s colours only, with a clear focus ring in both themes', () => {
    const rules = [...STYLES.matchAll(/((?:[^{}]*\.lib-|[^{}]*:has\(\.library\)|[^{}]*\.library\b|[^{}]*\.template-about)[^{}]*)\{([^}]*)\}/g)];
    assert.ok(rules.length >= 20, `${rules.length} rules`);
    for (const [, selector, body] of rules) {
        for (const [, property, value] of body.matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
            if (!/^(?:color|background(?:-color)?|border(?:-(?:top|right|bottom|left))?(?:-color)?|outline(?:-color)?|box-shadow)$/
                .test(property)) continue;
            assert.match(value, /^(?:none|transparent|0|(?:\d+px (?:solid )?)?var\(--[\w-]+\)(?: \d+px)?)$/,
                `${selector.trim()} sets a colour of its own: ${property}: ${value}`);
        }
    }
    assert.match(STYLES, /\.library :is\(button, input, select\):focus-visible \{ box-shadow: none; outline: 2px solid var\(--teal-700\); outline-offset: 2px; \}/);
    for (const dark of [false, true]) {
        const colour = themeColours(dark);
        assert.ok(contrast(colour('--teal-700'), colour('--white')) >= 3, 'the ring on the page');
        assert.ok(contrast(colour('--teal-700'), colour('--teal-50')) >= 3, 'the ring on a starred prompt');
        assert.ok(contrast(colour('--muted'), colour('--teal-50')) >= (dark ? 4.5 : 3.5), 'its quiet words');
        assert.ok(contrast(colour('--danger'), colour('--white')) >= 4.5, 'Delete');
    }
    assert.match(STYLES, /dialog\.modal:has\(\.library\) \.modal-body \{ flex: 1; min-height: 0; overflow: hidden; \}/);
    assert.match(STYLES, /\.lib-list \{ flex: 1; min-height: 0; overflow-y: auto;/);
});

await testAsync('Prompt library: a use is counted only when the copy worked, the count after the copy', async () => {
    const { copyAndCount } = render;
    const done = [];
    const count = async t => { done.push(`count ${t.id}`); };
    const write = async text => { done.push(`copy ${text}`); };
    assert.equal(await copyAndCount('Review A.java', { id: 1 }, { write, count }), true);
    assert.deepEqual(done, ['copy Review A.java', 'count 1']);
    done.length = 0;
    const refused = async () => { throw new Error('the clipboard is not allowed'); };
    assert.equal(await copyAndCount('x', { id: 2 }, { write: refused, count }), false);
    assert.deepEqual(done, [], 'not copied: not a use');
});

test('Prompt library: a use changes that prompt\'s count and time only', () => {
    const { withUses } = render;
    const before = LIBRARY.slice(0, 3);
    const after = withUses(before, 1, { useCount: 8, lastUsedAt: '2026-12-22T10:00:00Z' });
    assert.notEqual(after, before, 'a new list: the page works its tags out again');
    assert.deepEqual(after[1], { ...LIBRARY[1], useCount: 8, lastUsedAt: '2026-12-22T10:00:00Z' });
    assert.equal(after[0], before[0], 'the others are the very same prompts');
    assert.equal(after[2], before[2]);
    assert.deepEqual(withUses(before, 99, { useCount: 1, lastUsedAt: null }), before, 'a prompt deleted meanwhile');
});

await testAsync('Prompt library: a second click on a star while the first is on its way is let go', async () => {
    const { onePerKey } = render;
    const calls = [];
    const finish = new Map(); // each call's own way to end
    const star = onePerKey(async (id, index) => {
        calls.push([id, index]);
        await new Promise(resolve => finish.set(id, resolve));
        return `starred ${id}`;
    });
    const first = star(1, 0);
    assert.equal(await star(1, 0), undefined, 'the same prompt again while on its way: let go');
    const other = star(2, 1); // another prompt is its own
    assert.deepEqual(calls, [[1, 0], [2, 1]]);
    finish.get(1)();
    assert.equal(await first, 'starred 1');
    const again = star(1, 0); // done: a new click goes through
    assert.deepEqual(calls, [[1, 0], [2, 1], [1, 0]]);
    finish.get(1)();
    finish.get(2)();
    assert.equal(await again, 'starred 1');
    assert.equal(await other, 'starred 2');
    // a click that failed lets the next one through
    const failing = onePerKey(async () => { throw new Error('offline'); });
    await assert.rejects(failing(3), /offline/);
    await assert.rejects(failing(3), /offline/);
});

test('Prompt library: characters counted as people count them, an emoji as one, never cut in two', () => {
    const { charCount, firstChars } = render;
    const smile = '\u{1F600}';
    assert.equal(charCount(smile.repeat(251)), 251);
    assert.equal(charCount('Résumé'), 6);
    assert.equal(charCount(''), 0);
    assert.equal(firstChars(smile.repeat(3) + 'abc', 4), smile.repeat(3) + 'a');
    assert.equal(firstChars('ab', 5), 'ab');
    assert.equal(firstChars(`a${smile}`, 1), 'a');
});

test('Prompt library: how a prompt starts is its first line with words, cut to 200 characters', () => {
    const { libraryStart, LIBRARY_START_MAX } = render;
    assert.equal(LIBRARY_START_MAX, 200);
    assert.equal(libraryStart('\r\n  \t\r\n  Review   {{file}}\r\nSecond'), 'Review {{file}}');
    const long = `${'word '.repeat(100)}end`;
    const start = libraryStart(long);
    assert.equal([...start].length, 200);
    assert.ok(start.endsWith('…'));
    assert.ok(start.startsWith('word word'));
    assert.equal(libraryStart('\u{1F600}'.repeat(300)), `${'\u{1F600}'.repeat(199)}…`);
    assert.equal(libraryStart(''), '');
    assert.equal(libraryStart('   \n\t\n'), '');
    assert.equal(libraryStart(null), '');
    // a line of 50,000 spaces before the words: read once, line by line
    assert.equal(libraryStart(`${' '.repeat(50_000)}\nHello`), 'Hello');
});

test('Prompt library: each prompt\'s text is read once per load, not at every key typed', () => {
    const { libraryShown, libraryItemHtml, libraryFacts } = render;
    let reads = 0;
    const counted = LIBRARY.map(t => new Proxy({ ...t, description: '' }, {
        get(target, key) {
            if (key === 'body') reads++;
            return target[key];
        },
    }));
    for (const q of ['b', 'bu', 'bug', 'bug r', 'review']) {
        for (const t of libraryShown(counted, { q, tags: ['java'] })) libraryItemHtml(t);
        libraryShown(counted, { q });
    }
    for (const t of counted) libraryItemHtml(t);
    assert.equal(reads, counted.length, 'once per prompt');
    assert.equal(libraryFacts(counted[1]).start, 'Review {{file}} for bugs.');
    assert.ok(libraryFacts(counted[1]).tagKeys.has('java'));
    // its tags: once per list of prompts; a new list (a load, a save, a use) works them out again
    const { libraryTags } = render;
    assert.equal(libraryTags(counted), libraryTags(counted));
    assert.notEqual(libraryTags([...counted]), libraryTags(counted));
    assert.deepEqual(libraryTags([...counted]), libraryTags(counted));
});

test('Prompt library: full at 200 prompts, said before anything is typed', () => {
    const { libraryFull, LIBRARY_FULL_TEXT, LIBRARY_MAX, finderEntries } = render;
    assert.equal(LIBRARY_MAX, 200);
    assert.equal(libraryFull(Array.from({ length: 199 }, (_, id) => ({ id }))), false);
    assert.equal(libraryFull(Array.from({ length: 200 }, (_, id) => ({ id }))), true);
    assert.equal(LIBRARY_FULL_TEXT, 'The prompt library is full: 200 prompts. Delete one you no longer use to add another.');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    // New prompt (the sidebar's +, Quick actions) shows that in place of an empty form
    assert.match(functionSource(app, 'function openTemplateForm('),
        /^function openTemplateForm\(template = null, \{ body = '', back = null \} = \{\}\) \{\s+if \(!template && libraryFull\(\)\) return openLibraryFull\(\{ back \}\);/);
    // the library's New prompt and an answer's Save to library are off, with the reason next to them
    const library = functionSource(app, 'async function openLibrary(');
    assert.match(library, /newButton\.disabled = full;\s+fullNote\.hidden = !full;/);
    assert.match(library, /foot: \[fullNote,[\s\S]*?button\('Close', 'btn btn-outline', closeModal\), newButton\]/);
    assert.match(functionSource(app, 'async function openPrompt('), /\$\{saveToLibraryHtml\(entry\.id\)\}<\/span><\/div>/);
    const { saveToLibraryHtml } = render;
    const room = saveToLibraryHtml(5, false);
    assert.ok(!room.includes('disabled') && room.includes('>Save to library</button>'));
    const full = saveToLibraryHtml('5"><x', true);
    assert.match(full, /^<button class="text-btn" data-template disabled aria-describedby="lib-full-NaN">Save to library<\/button>/);
    assert.match(full, /<span class="lib-full-note" id="lib-full-NaN">The prompt library is full<\/span>$/);
    assert.match(STYLES, /\.text-btn:disabled \{ opacity: \.55; cursor: default; \}/);
});

test('Prompt library: the keys of its list are named on its buttons and on the shortcuts sheet', () => {
    const { libraryItemHtml, LIBRARY_ITEM_KEYS, SHORTCUTS } = render;
    const html = libraryItemHtml(LIBRARY[1]);
    assert.equal(LIBRARY_ITEM_KEYS, 'ArrowUp ArrowDown Home End');
    assert.equal((html.match(/aria-keyshortcuts="ArrowUp ArrowDown Home End"/g) ?? []).length, 5, 'each button');
    const group = SHORTCUTS.find(g => g.where === 'In the prompt library');
    assert.deepEqual(group.keys.map(k => k.keys), [['ArrowUp', 'ArrowDown'], ['Home', 'End'], ['Escape']]);
});

test('Prompt library: Escape in Use or Edit goes back to the library, as Back and Cancel do; Ctrl+Enter on Copy prompt', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const use = functionSource(app, 'function openTemplate(');
    assert.match(use, /escape: back, \/\/ Escape goes back to the library, as Back does/);
    assert.match(use, /copyButton\.addEventListener\('keydown', ctrlEnter\);/, 'focus on Copy prompt, which says Ctrl+Enter');
    const form = functionSource(app, 'function openTemplateForm(');
    assert.match(form, /const cancel = back && template \? \(\) => back\(template\) : back;/);
    assert.match(form, /button\('Cancel', 'btn btn-outline', \(\) => leaveModal\(cancel \?\? closeModal\)\)/);
    assert.match(form, /form: true,\s+escape: cancel,/);
    // the popup: Escape does what its escape says, asking first when a form was edited
    assert.match(functionSource(app, 'function openModal('), /travel = false, escape = null \}\) \{\s+stopListening\(\);\s+modal\.escape = escape;/);
    assert.match(app, /\} else if \(step === 'back'\) \{ \/\/ back where it came from[^\n]*\n\s+leaveModal\(modal\.escape\);/);
    assert.match(functionSource(app, 'function closeModal('), /modal\.escape = null;/);
});

test('Prompt library: a long tag wraps in its chip, in the list and the filters, never wider than its line', () => {
    assert.match(STYLES, /\.lib-tags \.chip, \.lib-filters \.chip \{ max-width: 100%; white-space: normal; overflow-wrap: anywhere; \}/);
    assert.match(STYLES, /\.chip \{[^}]*white-space: nowrap;/, 'the chips elsewhere stay on one line');
});

test('Popup: an Escape the browser won\'t let be stopped never loses what was typed, and leaves no question behind', () => {
    const { escapeStep, showAgain } = render;
    // the browser lets it be stopped: as before
    assert.equal(escapeStep({ cancelable: true, unsaved: true }), 'ask');
    assert.equal(escapeStep({ cancelable: true }), 'close');
    assert.equal(escapeStep({ cancelable: true, back: true, unsaved: true }), 'back', 'going back asks first itself');
    assert.equal(escapeStep({ cancelable: true, note: true, unsaved: true }), 'note');
    assert.equal(escapeStep({ cancelable: true, bar: true }), 'bar');
    // it won't (Chrome, after Escapes with no click or key in between): the popup closes, whatever the page does
    assert.equal(escapeStep({ cancelable: false, unsaved: true }), 'keep', 'shown again as it was, and no question');
    assert.equal(escapeStep({ cancelable: false, unsaved: true, back: true }), 'keep');
    assert.equal(escapeStep({ cancelable: false, unsaved: true, note: true }), 'keep', 'the words of a note too');
    assert.equal(escapeStep({ cancelable: false, back: true }), 'close, then back');
    assert.equal(escapeStep({ cancelable: false, note: true }), 'close');
    assert.equal(escapeStep({ cancelable: false }), 'close');

    // shown again: the same content (never drawn anew), scrolled where it was, the keys in the same field
    const calls = [];
    const field = { focus: () => calls.push('focus the field') };
    const dialog = { showModal: () => calls.push('showModal'), contains: node => node === field };
    const body = { scrollTop: 0 };
    showAgain(dialog, body, { focus: field, scroll: 240 });
    assert.deepEqual(calls, ['showModal', 'focus the field']);
    assert.equal(body.scrollTop, 240);
    calls.length = 0;
    showAgain(dialog, body, { focus: { focus: () => calls.push('focus outside') }, scroll: 0 });
    assert.deepEqual(calls, ['showModal'], 'the focus only goes to something in the popup');

    // the wiring: the cancel event asks escapeStep, and 'keep' and 'close, then back' open no question
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const cancel = app.slice(app.indexOf("el.modal.addEventListener('cancel'"), app.indexOf("el.modal.addEventListener('close'"));
    assert.match(cancel, /const step = escapeStep\(\{ cancelable: e\.cancelable, note: Boolean\(hlUi\.pop\?\.node\.isConnected\),/);
    assert.match(cancel, /if \(step === 'keep'\) \{\s+modal\.keep = \{ focus: document\.activeElement, scroll: el\.modalBody\.scrollTop \};\s+return;\s+\}/);
    assert.match(cancel, /if \(step === 'close, then back'\) \{\s+modal\.after = modal\.escape;\s+return;\s+\}/);
    assert.equal((cancel.match(/confirmDialog\(|leaveModal\(/g) ?? []).length, 3, 'only the note, back and ask ask');
    // the close event: kept, it is shown again before anything is cleared; else what comes after runs last
    const from = app.indexOf("el.modal.addEventListener('close', () => {");
    const close = app.slice(from, app.indexOf('\n    });', from));
    assert.match(close, /^el\.modal\.addEventListener\('close', \(\) => \{\s+if \(modal\.keep\) return keepOpen\(\);/);
    assert.match(close, /after\?\.\(\);\s*$/);
    assert.match(functionSource(app, 'function keepOpen('), /showAgain\(el\.modal, el\.modalBody, kept\);\s+toast\(/);
    assert.match(functionSource(app, 'function closeModal('), /modal\.keep = null;\s+modal\.after = null;/);
});

test('Sync to cloud: why sync stopped is said while it is off, and another cloud is named', () => {
    const { syncText, syncAskText } = render;
    const off = { enabled: false, pending: 0, lastError: 'This computer was signed out of your cloud account.' };
    assert.equal(syncText(off), 'Sync is off. Nothing leaves this PC. This computer was signed out of your cloud account.');
    assert.equal(syncText({ enabled: false, lastError: null }), 'Sync is off. Nothing leaves this PC.');
    const asked = { enabled: false, email: 'a@b.test', chats: 1, notes: 0, url: 'https://app.promptbackups.com' };
    assert.ok(syncAskText(asked).startsWith('Signed in as a@b.test.'));
    assert.ok(syncAskText({ ...asked, url: 'https://other.example' }).startsWith('Signed in as a@b.test on other.example.'));
});

test('Sync to cloud: another cloud than PromptBackup\'s is named whether sync is on or off', () => {
    const { syncText } = render;
    const url = 'https://other.example';
    assert.equal(syncText({ enabled: false, url }), 'Sync is off. Nothing leaves this PC. Cloud address: other.example.');
    assert.match(syncText({ enabled: true, pending: 0, url }), / Cloud address: other\.example\./);
    assert.doesNotMatch(syncText({ enabled: true, pending: 0, url: 'https://app.promptbackups.com' }), /Cloud address/);
});

test('Sync to cloud: what it says is blanked is what PromptBackup recognises, which can miss some', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const dialog = functionSource(app, 'async function openBackupDialog(').replace(/\s+/g, ' ');
    assert.ok(dialog.includes('The keys and passwords PromptBackup recognises are blanked before sending; the check '
        + 'can miss some.'));
    assert.ok(render.secretsIntro(false).endsWith(' Nothing leaves this PC unless you turn on Sync to cloud. It blanks '
        + 'the keys and passwords PromptBackup recognises before sending, and the check can miss some.'));
    assert.ok(render.secretsIntro(true).endsWith('the rest of the chat stays as it is.'));
    assert.match(app, /intro\.textContent = secretsIntro\(cloudEdition\);/);
});

// no other page can send JSON here without the browser asking first, which the app answers with no
test('Sync to cloud: every POST carries JSON, the only kind the app takes there', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    for (const action of ['signin', 'signout', 'now', 'remove-copy']) {
        assert.ok(app.includes(`request('POST', '/api/sync/${action}', {})`), action);
    }
});

test('Prompt library in the cloud: it never says that a file or a count stays on this PC', () => {
    const desktop = render.libraryNotes(false);
    assert.equal(desktop.file, 'At most 5 MB. The file stays on this PC.');
    assert.equal(desktop.uses, 'Uses are counted on this PC only: Copy, Use, and each run of a slash command.');
    const cloud = render.libraryNotes(true);
    assert.equal(cloud.file, 'At most 4 MB.');
    assert.equal(cloud.uses, 'Uses are counted in your cloud account: Copy and Use.');
});

test('AI reads, the year and chapters in the cloud: nothing is said to stay or be worked out on this PC', () => {
    const local = /this (PC|computer)|my PC|nothing was sent/;
    const part = { kind: 'conversation', questions: 6, source: 'chatgpt-import', startedAt: '2026-12-01T10:00:00Z',
        lastAt: '2026-12-02T09:00:00Z', workspace: 'alpha' };
    const said = cloud => [render.aiReadsEmptyHtml('', 30, cloud), render.recapSummary(RECAP, cloud),
        render.recapPicture(RECAP, { cloud }).credit, render.readerShellHtml(part, { cloud }).replace(/\s+/g, ' '),
        render.placeNotes(cloud).aiReads(30), render.placeNotes(cloud).year, render.placeNotes(cloud).recap];

    for (const text of said(true)) assert.doesNotMatch(text, local);
    const [empty, summary, credit, reader, kept, year, recap] = said(true);
    assert.match(empty, /The list is kept in your cloud account for 30 days\./);
    assert.ok(summary.endsWith('Counted by PromptBackup Cloud'), summary);
    assert.equal(credit, 'Counted by PromptBackup Cloud');
    assert.match(reader, /named after it: worked out from its words"/);
    assert.equal(kept, 'The list is kept in your cloud account for 30 days.');
    assert.equal(year, 'counted from your cloud account');
    assert.equal(recap, 'Counted from your cloud account.');

    // the desktop keeps its words
    const desktop = said(false);
    assert.match(desktop[0], /The list stays on this computer and keeps 30 days\./);
    assert.ok(desktop[1].endsWith('Counted on my PC by PromptBackup'));
    assert.equal(desktop[2], 'Counted on my PC by PromptBackup');
    assert.match(desktop[3], /worked out on this PC from its words"/);
    assert.equal(desktop[5], 'counted on this PC');
    assert.equal(desktop[6], 'Counted on this PC: nothing was sent anywhere.');

    // the places drawn straight into the page ask for the edition's words too
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /newest first\. \$\{placeNotes\(cloudEdition\)\.aiReads\(keepDays\)\}<\/p>/);
    assert.match(app, /title: `Your year with AI: chats per month, tools, models and topics, \$\{placeNotes\(cloudEdition\)\.year\}`/);
    assert.match(app, /note\.textContent = placeNotes\(cloudEdition\)\.recap;/);
});

/** The "Sync to cloud" part of Backup & restore as stand-ins: its box, and the parts by name. */
const syncBox = () => {
    const node = () => ({ hidden: false, textContent: '', innerHTML: '', focused: 0, listeners: {},
        addEventListener(type, fn) { this.listeners[type] = fn; }, focus() { this.focused++; },
        press() { return (this.onclick ?? this.listeners.click)(); } });
    const names = { status: '.sync-status', ask: '[data-sync-ask]', payment: '[data-sync-payment]',
        ...Object.fromEntries(['signin', 'on', 'now', 'off', 'signout', 'remove'].map(n => [n, `[data-sync-${n}]`])) };
    const parts = Object.fromEntries(Object.values(names).map(s => [s, node()]));
    return { box: { querySelector: s => parts[s] },
        ...Object.fromEntries(Object.entries(names).map(([name, s]) => [name, parts[s]])) };
};

/** A call that answers when the test says so. */
const later = () => {
    let answer;
    let refuse;
    const promise = new Promise((resolve, reject) => { answer = resolve; refuse = reject; });
    return { call: () => promise, answer, refuse };
};

const SIGNED_IN = { hasToken: true, email: 'a@b.test', syncedEmail: 'a@b.test', pending: 2, chats: 1, notes: 0,
    enabled: false };

await testAsync('Sync to cloud: an older answer that arrives late does not undo a newer one', async () => {
    const sync = syncBox();
    const upload = later();
    await render.showSync(sync.box, { syncStatus: async () => SIGNED_IN, syncConfirm: upload.call,
        syncSignOut: async () => ({ enabled: false, hasToken: false }) });
    const uploading = sync.on.press();
    await sync.signout.press();
    upload.answer({ ...SIGNED_IN, enabled: true }); // written before the sign-out reached the server
    await uploading;
    assert.equal(sync.status.textContent, 'Sync is off. Nothing leaves this PC.');
    assert.equal(sync.signout.hidden, true);
    assert.equal(sync.now.hidden, true);
});

await testAsync('Sync to cloud: nor does a late refusal say so over what was done since', async () => {
    const sync = syncBox();
    const upload = later();
    await render.showSync(sync.box, { syncStatus: async () => SIGNED_IN, syncConfirm: upload.call,
        syncSignOut: async () => ({ enabled: false, hasToken: false }) });
    const uploading = sync.on.press();
    await sync.signout.press();
    upload.refuse(new Error('Sign in first.'));
    await uploading;
    assert.equal(sync.status.textContent, 'Sync is off. Nothing leaves this PC.');
});

await testAsync('Sync to cloud: the first upload can be turned off while it runs', async () => {
    const sync = syncBox();
    const upload = later();
    await render.showSync(sync.box, { syncStatus: async () => SIGNED_IN, syncConfirm: upload.call,
        syncSave: async () => SIGNED_IN });
    const uploading = sync.on.press();
    assert.equal(sync.off.hidden, false);
    assert.equal(sync.on.hidden, true, 'not a second time');
    assert.equal(sync.status.focused, 1, 'the button went away: the line has the keyboard');
    await sync.off.press();
    upload.answer({ ...SIGNED_IN, enabled: true });
    await uploading;
    assert.match(sync.status.textContent, /^Sync is off\./);
    assert.equal(sync.on.hidden, false);
});

await testAsync('Sync to cloud: back from signing in, the keyboard is on the upload question', async () => {
    const opened = async (state, signedInNow) => {
        const sync = syncBox();
        await render.showSync(sync.box, { syncStatus: async () => state }, signedInNow);
        return sync.ask.focused;
    };
    assert.equal(await opened(SIGNED_IN, true), 1);
    assert.equal(await opened(SIGNED_IN, false), 0, 'opening the dialog moves nothing');
    assert.equal(await opened({ ...SIGNED_IN, enabled: true }, true), 0, 'nothing is asked');
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(app, /openBackupDialog\(null, null, result === 'done'\)/);
    assert.match(app, /showSync\(body\.querySelector\('\.sync'\), api, signedInNow\)/);
    assert.match(app, /<p data-sync-ask tabindex="-1" hidden><\/p>/);
});

const UNFINISHED = { ...SIGNED_IN, removalUnfinished: true };

test('Sync to cloud: while a removal is unfinished the upload is not the question asked', () => {
    const { syncAskText } = render;
    const rest = 'The cloud copy is not fully removed yet. Choose Remove the cloud copy to finish.';
    assert.equal(syncAskText(UNFINISHED), `Signed in as a@b.test. ${rest}`);
    assert.equal(syncAskText({ ...UNFINISHED, email: null }), rest); // a pasted token
});

await testAsync('Sync to cloud: after a removal that stopped, one click does not upload it all again', async () => {
    const sync = syncBox();
    let removed = false;
    let uploads = 0;
    let sure = true;
    const questions = [];
    const calls = {
        syncStatus: async () => removed ? UNFINISHED : { ...SIGNED_IN, enabled: true },
        syncRemoveCopy: async () => { removed = true; throw new Error('The cloud could not be reached.'); },
        syncConfirm: async () => { uploads++; return { ...SIGNED_IN, enabled: true }; },
    };
    await render.showSync(sync.box, calls, false, async (...question) => { questions.push(question); return sure; });
    await sync.remove.press();
    assert.equal(sync.status.textContent, 'The cloud could not be reached.');
    assert.doesNotMatch(sync.ask.textContent, /Upload/);
    assert.equal(sync.on.textContent, 'Turn sync on again\u2026');
    assert.equal(sync.on.className, 'text-btn', 'not the button that stands out');
    assert.equal(sync.remove.hidden, false);

    sure = false;
    await sync.on.press();
    assert.equal(uploads, 0, 'Cancel uploads nothing');
    assert.deepEqual(questions.at(-1), ['The cloud copy is not fully removed. Turning sync on again uploads 1 chat and '
        + '0 notes to a@b.test again, and keeps them up to date.', 'Turn on and upload', 'btn btn-primary', true]);

    sure = true;
    await sync.on.press();
    assert.equal(uploads, 1);
    assert.equal(sync.ask.hidden, true, 'no longer said once it was chosen');
});

await testAsync('Sync to cloud: the same with a pasted token, which has no account to name', async () => {
    const sync = syncBox();
    const sent = [];
    let question;
    const state = { ...UNFINISHED, email: null, syncedEmail: null, lastSyncedAt: '2026-12-01T00:00:00Z' };
    await render.showSync(sync.box, { syncStatus: async () => state,
        syncSave: async body => { sent.push(body); return state; },
        syncNow: async () => { sent.push('now'); return { ...state, enabled: true, removalUnfinished: false }; } },
    false, async message => { question = message; return true; });
    assert.equal(sent.length, 0);
    await sync.on.press();
    assert.match(question, /0 notes to your cloud account again/);
    assert.deepEqual(sent, [{ enabled: true }, 'now']);
});

await testAsync('Sync to cloud: a computer that sent nothing to this account is not told to turn sync on again', async () => {
    const never = [{ ...UNFINISHED, syncedEmail: null }, { ...UNFINISHED, syncedEmail: 'other@b.test' }];
    for (const state of never) {
        const sync = syncBox();
        let question;
        await render.showSync(sync.box, { syncStatus: async () => state }, false,
            async message => { question = message; return false; });
        assert.equal(sync.on.textContent, 'Turn sync on\u2026');
        await sync.on.press();
        assert.equal(question, 'The cloud copy is not fully removed. Turning sync on uploads 1 chat and 0 notes to '
            + 'a@b.test, and keeps them up to date.');
    }
});

await testAsync('Sync to cloud: with no removal unfinished, turning on asks nothing more', async () => {
    const sync = syncBox();
    let asked = 0;
    let uploads = 0;
    await render.showSync(sync.box, { syncStatus: async () => SIGNED_IN,
        syncConfirm: async () => { uploads++; return { ...SIGNED_IN, enabled: true }; } },
    false, async () => { asked++; return false; });
    assert.equal(sync.on.textContent, 'Upload and turn on sync');
    assert.equal(sync.on.className, 'btn btn-outline');
    await sync.on.press();
    assert.deepEqual([asked, uploads], [0, 1]);
});

await testAsync('Sync to cloud: removing the copy says whose, from which computers, and what becomes of notes', async () => {
    const asked = async state => {
        const sync = syncBox();
        const questions = [];
        let removals = 0;
        await render.showSync(sync.box, { syncStatus: async () => state,
            syncRemoveCopy: async () => { removals++; return { enabled: false, hasToken: false }; } },
        false, async (...question) => { questions.push(question); return true; });
        assert.equal(sync.remove.hidden, false);
        await sync.remove.press();
        assert.equal(removals, 1);
        return questions;
    };
    const rest = ' everything sync sent there, from this PC and from your other computers? That includes chats and '
        + 'notes you changed in the cloud since. All your computers are then signed out of the cloud, and what is on '
        + 'them stays. Chats wait in the cloud\u2019s Recently deleted for 30 days and count toward a free plan until you '
        + 'empty it there. Notes are deleted for good. If you lost a computer, the cloud may hold the only copy of its '
        + 'chats and notes: choose Download everything on your cloud account page first.';

    // Cancel has the focus (the last argument): Enter must not delete
    const choices = ['Remove', 'btn btn-danger', true];
    // a computer that never synced, after a restore say, can remove what the others sent
    assert.deepEqual(await asked({ ...SIGNED_IN, syncedEmail: null }), [[`Remove from a@b.test${rest}`, ...choices]]);
    assert.deepEqual(await asked({ ...SIGNED_IN, email: null }), [[`Remove from your cloud account${rest}`, ...choices]]);
});

await testAsync('Sync to cloud: when the button pressed goes away, the keyboard goes to the status line', async () => {
    const { box, status, now, off, signout: out } = syncBox();
    const account = { hasToken: true, email: 'a@b.test', syncedEmail: 'a@b.test', pending: 0, chats: 1, notes: 0 };
    const on = { ...account, enabled: true };
    await render.showSync(box, { syncStatus: async () => on, syncNow: async () => on,
        syncSave: async () => ({ ...account, enabled: false }),
        syncSignOut: async () => ({ enabled: false, hasToken: false }) });
    assert.equal(status.focused, 0, 'opening the dialog moves nothing');

    await now.press();
    assert.equal(status.focused, 0, 'Sync now is still there: the keyboard stays on it');

    await off.press();
    assert.equal(off.hidden, true);
    assert.equal(status.focused, 1, 'Turn off went away: the line has the keyboard');

    await out.press();
    assert.equal(out.hidden, true);
    assert.equal(status.focused, 2, 'and so for Sign out');
});

await testAsync('Sidebar: Sign in to sync shows only while signed out, and never in the cloud edition', async () => {
    const shown = async syncStatus => {
        const entry = { hidden: true };
        await render.offerSignIn(entry, { syncStatus });
        return !entry.hidden;
    };
    assert.equal(await shown(async () => ({ hasToken: false })), true);
    assert.equal(await shown(async () => SIGNED_IN), false);
    assert.equal(await shown(async () => ({ hasToken: true, email: null })), true, 'a pasted token has no account');
    assert.equal(await shown(async () => { throw new Error('Not found'); }), false, 'no /api/sync in the cloud');
});

await testAsync('Sidebar: Sign in to sync follows a sign-out made in Backup & restore', async () => {
    const entry = { hidden: true };
    await render.offerSignIn(entry, { syncStatus: async () => SIGNED_IN });
    const sync = syncBox();
    await render.showSync(sync.box, { syncStatus: async () => SIGNED_IN,
        syncSignOut: async () => ({ enabled: false, hasToken: false }) });
    assert.equal(entry.hidden, true);
    await sync.signout.press();
    assert.equal(entry.hidden, false);
});

await testAsync('Sidebar: Sign in goes to the cloud from localhost, and says why not from a network address', async () => {
    const press = async (host, syncSignIn) => {
        const went = [];
        const said = [];
        await render.signInFromSidebar(host, { syncSignIn }, url => went.push(url), message => said.push(message));
        return { went, said };
    };
    const ok = async () => ({ url: 'https://cloud.example/connect.html' });
    for (const host of ['localhost', '127.0.0.1']) {
        assert.deepEqual(await press(host, ok), { went: ['https://cloud.example/connect.html'], said: [] });
    }
    let asked = 0;
    const lan = await press('192.168.1.43', async () => { asked++; return ok(); });
    assert.equal(asked, 0);
    assert.deepEqual(lan.went, []);
    assert.match(lan.said[0], /opened as localhost/);
    const refused = await press('localhost', async () => { throw new Error('Try again.'); });
    assert.deepEqual(refused, { went: [], said: ['Try again.'] });
});

test('Sidebar: Sign in to sync stands above Backup & restore', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    assert.match(functionSource(app, 'function placeIcons('),
        /el\.sideFooter\.append\(signIn, button\('Backup & restore'/);
});

test('Sidebar in the cloud: the account and the website, and no button for this PC', () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    const showCloudFooter = new Function(`${functionSource(app, 'function showCloudFooter(')}\n}\nreturn showCloudFooter;`)();
    let entries = [{ tag: 'button', textContent: 'Sign in to sync' }, { tag: 'button', textContent: 'Backup & restore' },
        { tag: 'a', textContent: 'Give feedback' }];
    entries.forEach(entry => { entry.remove = () => { entries = entries.filter(other => other !== entry); }; });
    showCloudFooter({
        querySelectorAll: tag => entries.filter(entry => entry.tag === tag),
        prepend: entry => entries.unshift(entry),
        append: entry => entries.push(entry),
    }, { createElement: tag => ({ tag }) });
    assert.deepEqual(entries.map(entry => entry.textContent), ['Your account', 'Give feedback', 'PromptBackup website']);
    assert.equal(entries[0].href, '/profile.html');
    assert.equal(entries[2].href, 'https://promptbackups.com');
});

/** What the sidebar's footer ends up with: placeIcons, then what readEdition changes once the server answers. */
async function sidebarFooter(edition) {
    const children = [];
    const element = tag => ({ tag, attributes: {}, textContent: '',
        setAttribute(name, value) { this.attributes[name] = value; },
        remove() { children.splice(children.indexOf(this), 1); },
        replaceWith(other) { children.splice(children.indexOf(this), 1, other); } });
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    vm.runInNewContext(`${functionSource(app, 'function placeIcons(')}\n}
        ${functionSource(app, 'async function readEdition(')}\n}
        ${functionSource(app, 'function showCloudFooter(')}\n}
        placeIcons(); readEdition();`, {
        el: { sideFooter: {
            append: (...added) => children.push(...added),
            prepend: (...added) => children.unshift(...added),
            querySelectorAll: tag => children.filter(child => child.tag === tag),
        } },
        document: { createElement: element },
        button: (label, className, onClick, attributes = {}) => {
            const made = Object.assign(element('button'), { textContent: label });
            for (const [name, value] of Object.entries(attributes)) made.setAttribute(name, value);
            return made;
        },
        location: { hostname: 'localhost' }, offerSignIn() {}, refreshAll() {},
        fetch: async () => ({ json: async () => ({ app: { edition } }) }),
    });
    await new Promise(done => setTimeout(done, 10));
    return children.map(child => child.textContent);
}

await testAsync('Sidebar: the cloud edition’s footer has Your account and Give feedback, nothing about this PC',
    async () => {
        assert.deepEqual(await sidebarFooter('cloud'),
            ['Your account', 'Give feedback', 'PromptBackup website']);
        assert.deepEqual(await sidebarFooter(undefined),
            ['Sign in to sync', 'Backup & restore', 'Connect your AI tool', 'Give feedback']);
    });

// ---------------------------------------------------------------- Connect your AI tool (connect-tools.js, one source)

const connect = await import(pathToFileURL(resolve(STATIC, 'connect-tools.js')).href);
const { CONNECT_TOOLS, connectGuide, standingInstruction } = connect;
const ROOT = resolve(here, '..');
const lf = text => text.replace(/\r\n/g, '\n');
const GUIDE = lf(readFileSync(resolve(ROOT, 'docs/connect-ai-tools.md'), 'utf8'));
const LOCAL = 'http://localhost:18080';
const settingTexts = guide => guide.settings.map(s => s.text);

/** Each tool section of the guide and its entries; Roo Code was shut down and Continue is unmaintained. */
const SECTIONS = {
    'Claude Code': ['claude-code'], 'Claude Desktop': ['claude-desktop'], 'GitHub Copilot in VS Code': ['copilot'],
    'Visual Studio': ['visual-studio'], 'Cursor (now Grok Build)': ['cursor'],
    'Windsurf (now Devin Desktop)': ['windsurf'], 'Codex CLI': ['codex'],
    'Gemini CLI and Antigravity CLI': ['gemini-cli', 'antigravity'], Cline: ['cline'], 'Roo Code': [],
    Continue: [], Zed: ['zed'], 'JetBrains: AI Assistant, Junie and Copilot': [], 'AI Assistant': ['jetbrains'],
    Junie: ['junie'], 'GitHub Copilot in IntelliJ': ['copilot-intellij'], Kiro: ['kiro'], OpenCode: ['opencode'],
    'Android Studio': ['android-studio'], Eclipse: ['eclipse'], Xcode: ['xcode'], Neovim: ['neovim'],
    'Theia IDE': ['theia'], Emacs: ['emacs'], Warp: ['warp'], 'Qwen Code': ['qwen-code'], 'Kilo Code': ['kilo-code'],
    Pi: ['pi'], Goose: ['goose'], 'Factory Droid': ['factory-droid'], Amp: ['amp'], Crush: ['crush'],
    'Any other tool': ['other'],
};

/** The guide's own section for one tool. */
function guideSection(id) {
    const heading = Object.keys(SECTIONS).find(h => SECTIONS[h].includes(id));
    const part = GUIDE.split(/^(?=#{2,3} )/m).find(p => p.split('\n')[0].replace(/^#+ /, '') === heading);
    if (heading !== 'Gemini CLI and Antigravity CLI') return part;
    const antigravity = part.indexOf('**Antigravity CLI**');
    return id === 'gemini-cli' ? part.slice(part.indexOf('**Gemini CLI**'), antigravity) : part.slice(antigravity);
}

test('Connect: every maintained tool of the guide can be picked, and no other', () => {
    const part = GUIDE.slice(GUIDE.indexOf('\n## Claude Code\n'), GUIDE.indexOf('\n## The tools the server offers'));
    const headings = [...part.matchAll(/^#{2,3} (.+)$/gm)].map(m => m[1]);
    assert.deepEqual(headings, Object.keys(SECTIONS), 'a tool added to the guide needs its entry here');
    assert.deepEqual(CONNECT_TOOLS.map(t => t.id), Object.values(SECTIONS).flat());
    const sources = [...GUIDE.matchAll(/`SOURCE`\s*=\s*`([a-z-]+)`/g)].map(m => m[1])
        .filter(source => !['roo-code-mcp', 'continue-mcp'].includes(source));
    const offered = CONNECT_TOOLS.map(t => t.source).filter(source => source !== 'mcp');
    assert.deepEqual([...new Set(offered)].sort(), [...new Set(sources)].sort());
});

test('Connect: each tool shows its settings at the address the app is open on, where they go and how to check', () => {
    const server = 'http://192.168.1.43:9000';
    for (const { id, name, source } of CONNECT_TOOLS) {
        const guide = connectGuide(id, { server });
        assert.equal(guide.name, name);
        assert.equal(guide.source, source);
        assert.ok(guide.settings.length, id);
        for (const setting of guide.settings) {
            assert.ok(setting.title && setting.where && setting.text, id);
            assert.ok(setting.text.includes(server), `${id}: ${setting.title}`);
            assert.ok(!setting.text.includes('18080'), `${id}: ${setting.title}`);
            if (setting.language === 'json') JSON.parse(setting.text);
        }
        assert.ok(guide.instruction.where, id);
        assert.ok(guide.check.length >= 2 && guide.check.join(' ').includes(server), id);
    }
    assert.ok(settingTexts(connectGuide('cursor', { server: `${LOCAL}/` }))[0].includes('"http://localhost:18080/mcp"'));
    assert.throws(() => connectGuide('cursor', { server: 'javascript:alert(1)' }));
    assert.throws(() => connectGuide('cursor', { server: 'http://x"><img src=y>' }));
    assert.throws(() => connectGuide('nothing', { server: LOCAL }));
});

test('Connect: the saving instruction carries the tool’s source id', () => {
    for (const { id, source } of CONNECT_TOOLS) {
        const { text } = connectGuide(id, { server: LOCAL }).instruction;
        assert.ok(text.includes(`\`source\` \`${source}\` and`), `${id}: ${text}`);
        assert.ok(text.includes('`backup_prompt`') && text.includes('(MCP server `prompt-backup`)'), id);
    }
    // a Claude Desktop chat has no project folder
    const desktop = connectGuide('claude-desktop', { server: LOCAL }).instruction.text;
    assert.ok(desktop.includes('`workspace` (always `claude-desktop`)') && !desktop.includes('root folder'), desktop);
});

test('Connect: the guide’s standing instruction is the one the page gives', () => {
    const block = /## The standing instruction[\s\S]*?```markdown\n([\s\S]*?)\n```/.exec(GUIDE)[1];
    assert.equal(standingInstruction({ source: 'SOURCE' }), block);
});

test('Connect: each tool’s settings and commands are the ones in its own section of the guide', () => {
    for (const { id } of CONNECT_TOOLS) {
        const part = guideSection(id);
        const blocks = language => [...part.matchAll(new RegExp(`\`\`\`${language}\\n([\\s\\S]*?)\\n\`\`\``, 'g'))]
            .map(m => m[1]);
        for (const { title, language, text } of connectGuide(id, { server: LOCAL }).settings) {
            const what = `${id}: "${title}" is not in its section of docs/connect-ai-tools.md: ${text}`;
            if (language === 'json') {
                assert.ok(blocks('json').some(b => isDeepStrictEqual(JSON.parse(b), JSON.parse(text))), what);
            } else if (language === 'toml') {
                assert.ok(blocks('toml').includes(text), what);
            } else { // a command or an address: a whole line of a block, or a whole code span
                assert.ok(part.includes(`\n${text}\n`) || part.includes(`\`${text}\``), what);
            }
        }
    }
});

test('Connect: the Codex table holds no comment, which the Windows setup would refuse later', () => {
    for (const token of ['', 'pbt_test-token']) {
        const toml = connectGuide('codex', { server: LOCAL, token }).settings.find(s => s.language === 'toml').text;
        assert.ok(!toml.includes('#') && !toml.includes('approval'), toml);
    }
});

test('Connect: says what the Windows setup and the tests did, no more', () => {
    const copilot = connectGuide('copilot', { server: LOCAL }).tested.detail;
    assert.match(copilot, /^The Copilot CLI read these settings/, 'VS Code itself did not read them');
    const desktop = token => connectGuide('claude-desktop', { server: LOCAL, token, windowsSetup: true }).notes.join(' ');
    // the setup adds the server only: Claude Desktop's instruction is typed into the app
    assert.match(desktop(''), /The Windows setup adds the server for you: run PromptBackup - Connect AI tools/);
    assert.match(desktop(''), /Add the saving instruction yourself/);
    assert.ok(!desktop('pbt_test-token').includes('Windows setup'));
});

test('Connect: both steps say to add to what a file already holds, not to replace it', () => {
    for (const { id } of CONNECT_TOOLS) {
        const html = render.connectGuideHtml(connectGuide(id, { server: LOCAL }));
        const [settings, rest] = html.split('<h3>2. Add the saving instruction</h3>');
        assert.equal(settings.includes('If the file already exists, add this entry to it; don’t replace the file.'),
            !['other', 'eclipse'].includes(id), id);
        // Eclipse has a field for the settings, not a file
        assert.equal(settings.includes('add this entry to them; don’t replace them.'), id === 'eclipse', id);
        assert.match(rest.split('<h3>3.')[0], ['claude-desktop', 'emacs'].includes(id)
            ? /add this after them; don’t replace them/
            : /add this to it instead of replacing it.*<code>AGENTS\.md<\/code> or <code>CLAUDE\.md<\/code>/, id);
    }
});

test('Connect: the Windows setup is mentioned only where it can be true', () => {
    const says = (id, server, windowsSetup) => connectGuide(id, { server, windowsSetup }).notes
        .some(note => note.startsWith('The Windows setup'));
    for (const id of ['claude-code', 'claude-desktop', 'copilot', 'copilot-intellij']) {
        assert.ok(says(id, LOCAL, true) && says(id, 'http://127.0.0.1:18432', true), id);
        assert.ok(!says(id, LOCAL, false) && !says(id, LOCAL), `${id}: not installed by the setup, e.g. a container`);
        assert.ok(!says(id, 'http://192.168.1.43:18080', true), `${id}: the app is on another computer`);
    }
});

await testAsync('Connect: the server says whether the Windows setup installed it', async () => {
    const app = readFileSync(resolve(STATIC, 'app.js'), 'utf8');
    for (const [windowsSetup, expected] of [[true, true], [false, false], [undefined, false]]) {
        const page = { fetch: async () => ({ json: async () => ({ app: {}, windowsSetup }) }) };
        vm.runInNewContext(`${functionSource(app, 'async function readEdition(')}\n}\nreadEdition();`, page);
        await new Promise(done => setTimeout(done, 10));
        assert.equal(page.windowsSetup, expected, String(windowsSetup));
    }
});

test('Connect: Claude Code’s check says a project’s .mcp.json waits to be approved', () => {
    const [check] = connectGuide('claude-code', { server: LOCAL }).check;
    assert.match(check, /\.mcp\.json.*`Pending approval`.*run `claude` in that folder and approve/);
    assert.match(guideSection('claude-code'), /`Pending approval`/);
});

test('Connect: where to paste, and the paths in it, stand out as much as WCAG AA asks', () => {
    const named = pattern => {
        const found = pattern.exec(STYLES);
        assert.ok(found, String(pattern));
        return found[1];
    };
    const words = named(/\.connect-where \{[^}]*?color: var\((--[\w-]+)\)/);
    const behindPaths = named(/\.connect :not\(pre\) > code \{[^}]*?background: var\((--[\w-]+)\)/);
    for (const dark of [false, true]) {
        const colour = themeColours(dark);
        for (const back of ['--white', behindPaths]) {
            const ratio = contrast(colour(words), colour(back));
            assert.ok(ratio >= 4.5, `${words} on ${back}, ${dark ? 'dark' : 'light'}: ${ratio.toFixed(2)}`);
        }
    }
});

/** A page and its selection as copyByCommand uses them; works: whether the browser allows the copy command. */
function fakeCopyPage(works) {
    const seen = { data: [], selected: null, cleared: 0, prevented: 0, listeners: [] };
    const selection = { selectAllChildren: node => { seen.selected = node; }, removeAllRanges: () => seen.cleared++ };
    const page = {
        addEventListener: (type, heard) => seen.listeners.push({ type, heard }),
        removeEventListener: (type, heard) => seen.listeners.splice(seen.listeners.findIndex(l => l.heard === heard), 1),
        execCommand: command => {
            if (works === 'throws') throw new Error('not allowed');
            if (!works) return false;
            for (const { heard } of seen.listeners.filter(l => l.type === command)) {
                heard({ clipboardData: { setData: (kind, value) => seen.data.push([kind, value]) },
                    preventDefault: () => seen.prevented++, stopImmediatePropagation() {} });
            }
            return true;
        },
    };
    return { seen, page, selection };
}

test('Connect: without a clipboard API the browser’s copy command is given exactly the text', () => {
    const code = {};
    const allowed = fakeCopyPage(true);
    assert.equal(render.copyByCommand('{\n  "a": 1\n}', code, allowed), true);
    assert.deepEqual(allowed.seen.data, [['text/plain', '{\n  "a": 1\n}']]);
    assert.deepEqual([allowed.seen.selected === code, allowed.seen.prevented, allowed.seen.cleared,
        allowed.seen.listeners.length], [true, 1, 1, 0]);
    for (const works of [false, 'throws']) {
        const refused = fakeCopyPage(works);
        assert.equal(render.copyByCommand('x', code, refused), false, String(works));
        // the block stays selected, to be copied by hand, and no listener is left behind
        assert.deepEqual([refused.seen.cleared, refused.seen.listeners.length], [0, 0], String(works));
    }
});

await testAsync('Connect: Copy says Copied when only the copy command worked', async () => {
    const word = { textContent: 'Copy' };
    const given = [];
    await render.copyConnect({ querySelector: () => word, classList: { add() {}, remove() {} } }, 'the text', 'block',
        { textContent: '' }, { write: () => { throw new TypeError('no clipboard on plain http'); },
            command: (text, code) => given.push([text, code]) > 0, later() {}, fail: () => assert.fail('selected only') });
    assert.deepEqual([given, word.textContent], [[['the text', 'block']], 'Copied']);
});

/** openConnect with the page's elements faked, as far as it touches them. */
function openedConnect(origin, windowsSetup = false) {
    const element = extra => ({ listeners: {}, addEventListener(type, heard) { this.listeners[type] = heard; },
        ...extra });
    const seen = { copies: [], focused: 0 };
    const select = element({ focus: () => seen.focused++ });
    const tested = element({ dataset: {}, textContent: '' });
    const box = element({ innerHTML: '' });
    const said = element({ textContent: 'left over' });
    const parts = { '#connect-tool': select, '#connect-tested': tested, '#connect-guide': box, '#connect-said': said };
    const app = lf(readFileSync(resolve(STATIC, 'app.js'), 'utf8'));
    vm.runInNewContext(`${functionSource(app, 'function openConnect(')}\n}\nopenConnect();`, {
        location: { origin }, windowsSetup, CONNECT_TOOLS, connectGuide, connectShellHtml: render.connectShellHtml,
        connectGuideHtml: render.connectGuideHtml, connectCopyText: render.connectCopyText,
        fragment: html => {
            select.value = /<option value="([^"]+)"/.exec(html)[1]; // a select starts at its first option
            return { querySelector: selector => parts[selector] };
        },
        openModal: popup => { seen.title = popup.title; }, button: () => ({}), closeModal() {},
        copyConnect: (button, text, code, live) => seen.copies.push({ text, code, live }),
    });
    const pick = id => {
        select.value = id;
        select.listeners.change();
    };
    return { seen, tested, box, said, pick };
}

test('Connect: the popup shows the picked tool, copies its blocks and starts at the choice', () => {
    const { seen, tested, box, said, pick } = openedConnect(LOCAL);
    const shown = id => render.connectGuideHtml(connectGuide(id, { server: LOCAL }));
    assert.deepEqual([seen.title, seen.focused, box.innerHTML], ['Connect your AI tool', 1, shown('claude-code')]);
    assert.ok(tested.textContent.startsWith('Connection tested. '), tested.textContent);
    assert.equal(tested.dataset.connected, 'true');
    said.textContent = 'Copied';
    pick('kiro');
    assert.deepEqual([box.innerHTML, tested.dataset.connected, said.textContent], [shown('kiro'), 'false', '']);
    assert.ok(tested.textContent.startsWith('Not yet tested. '), tested.textContent);
    const code = {};
    const copy = { dataset: { connectCopy: '0' }, closest: () => ({ querySelector: () => code }) };
    box.listeners.click({ target: { closest: () => copy } });
    box.listeners.click({ target: { closest: () => null } }); // beside a Copy button: nothing
    assert.equal(seen.copies.length, 1);
    assert.equal(seen.copies[0].text, connectGuide('kiro', { server: LOCAL }).settings[0].text);
    assert.ok(seen.copies[0].code === code && seen.copies[0].live === said);
});

test('Connect: the popup names the Windows setup only when the server says it installed the app', () => {
    for (const windowsSetup of [true, false]) {
        const { box } = openedConnect(LOCAL, windowsSetup);
        assert.equal(box.innerHTML.includes('The Windows setup does all of this'), windowsSetup);
    }
});

test('Connect: an address that is plain http on another computer is warned about, Kiro in its own words', () => {
    const warning = 'This address is plain http on another computer';
    const kiro = 'Kiro allows plain http only for this computer';
    for (const [origin, warned] of [['http://192.168.1.43:18080', true], [LOCAL, false], ['https://pb.example', false]]) {
        const { box, pick } = openedConnect(origin);
        assert.equal(box.innerHTML.includes(warning), warned, origin);
        pick('kiro');
        assert.deepEqual([box.innerHTML.includes(warning), box.innerHTML.includes(kiro)], [warned, warned], origin);
    }
});

test('Connect: Quick actions finds the page by any tool’s name', () => {
    const entries = render.finderEntries({ view: 'prompts', chats: 1, today: '2026-12-06', workspaces: [],
        savedSearches: [], templates: [], sources: [], models: [], tags: [], windowActions: [] });
    const found = query => render.finderResults(entries, query).some(r => r.entry.action.open === 'connect');
    for (const { name } of CONNECT_TOOLS) assert.ok(found(name), name);
    for (const word of ['windsurf', 'devin', 'grok', 'intellij', 'visual studio', 'jetbrains', 'opencode', 'kiro']) {
        assert.ok(found(word), word);
    }
});

/** A popup as the browser has it: close() is heard a moment later, by the listeners in the order they were added. */
function fakePopup() {
    const listeners = [];
    return {
        open: false,
        showModal() { this.open = true; },
        close() {
            this.open = false;
            setTimeout(() => {
                for (const listener of [...listeners]) {
                    if (listener.once) listeners.splice(listeners.indexOf(listener), 1);
                    listener.heard();
                }
            }, 0);
        },
        addEventListener(type, heard, { once = false } = {}) {
            if (type === 'close') listeners.push({ heard, once });
        },
    };
}

await testAsync('Quick actions over an open popup: what opens a popup of its own is not emptied by the close', async () => {
    const app = lf(readFileSync(resolve(STATIC, 'app.js'), 'utf8'));
    // the close empties the popup, which the fake below does in its place
    assert.match(functionSource(app, 'function bind('),
        /el\.modal\.addEventListener\('close'[\s\S]*?el\.modalBody\.replaceChildren\(\)/);
    const source = ['function closeModal(', 'async function leaveModal(', 'function runFinder(', 'function finderAction(']
        .map(head => `${functionSource(app, head)}\n}`).join('\n');
    for (const [action, expected] of [[{ open: 'connect' }, 'connect'], [{ create: 'chat' }, 'the chat form']]) {
        const popup = fakePopup();
        let body = 'an open chat';
        popup.addEventListener('close', () => { body = ''; });
        popup.showModal();
        const show = content => () => {
            body = content;
            popup.showModal();
        };
        vm.runInNewContext(`${source}\nrunFinder(0);`, {
            el: { modal: popup }, modal: {}, finder: { results: [{ entry: { action } }], buttons: [] },
            closeFinder() {}, trailClosed() {}, isDirty: () => false, openShortcuts() {},
            openConnect: show('connect'), openPromptForm: show('the chat form'), toast: message => assert.fail(message),
        });
        await new Promise(done => setTimeout(done, 20));
        assert.deepEqual([popup.open, body], [true, expected], JSON.stringify(action));
    }
});

test('Connect: only the tools whose connection was tested say so; every other says Not yet tested', () => {
    const guides = CONNECT_TOOLS.map(t => connectGuide(t.id, { server: LOCAL }));
    const connected = guides.filter(g => g.tested.connected);
    // Gemini CLI connected with the httpUrl entry, since deprecated: the url and type entry shown now was not tried
    assert.deepEqual(connected.map(g => g.id), ['claude-code', 'opencode']);
    for (const guide of guides.filter(g => !g.tested.connected)) {
        assert.equal(guide.tested.label, 'Not yet tested', guide.id);
        assert.ok(guide.tested.detail && !guide.tested.detail.includes('`'), `${guide.id}: shown as plain text`);
    }
    // the guide's table: the rows that say a connection was made
    const table = GUIDE.split('## What has been tested')[1].split('\n## ')[0];
    const rows = [...table.matchAll(/^\| ([^|]+?) \| Connected/gm)].map(m => m[1].replace(/ [\d.]+$/, ''));
    assert.deepEqual(rows, connected.map(g => g.name));
    // on 30 December Claude Code saved real turns with the page's .mcp.json and instruction; no other tool did
    const detail = id => connectGuide(id, { server: LOCAL }).tested.detail;
    assert.match(detail('claude-code'), /30 December 2026.*2\.1\.358.*\.mcp\.json.*instruction.*3 of 3 turns byte for byte/);
    assert.ok(!detail('claude-code').includes('has not been tried'), detail('claude-code'));
    assert.match(detail('opencode'), /Saving a chat turn with it has not been tried/);
    assert.match(table, /30 December 2026[\s\S]*2\.1\.358[\s\S]*3 of 3/);
    assert.ok(table.includes('`claude-code-mcp`') && !table.includes('No tool was tested saving'), table);
});

test('Connect: the ready-made files under integrations/ are what the page shows', () => {
    const listed = new Set();
    for (const { id } of CONNECT_TOOLS) {
        for (const file of connectGuide(id, { server: LOCAL }).files) {
            listed.add(file.path);
            assert.equal(lf(readFileSync(resolve(ROOT, file.path), 'utf8')), file.text,
                `${file.path} differs from connect-tools.js: run node integrations/write-ready-made.mjs`);
        }
    }
    assert.ok(listed.has('integrations/claude-code/.mcp.json') && listed.has('integrations/copilot/.vscode/mcp.json'));
    // written by hand (the longer instructions the Windows setup installs): they keep their tool's source id
    for (const [file, source] of [['integrations/claude-code/CLAUDE.md', 'claude-code-mcp'],
        ['integrations/copilot/.github/copilot-instructions.md', 'copilot-mcp']]) {
        assert.ok(readFileSync(resolve(ROOT, file), 'utf8').includes(`\`${source}\``), file);
        listed.add(file);
    }
    listed.add('integrations/claude-code/settings.json'); // the tools Claude Code may use without asking
    // nothing else lives there: a file left behind by a changed setting fails too
    const found = readdirSync(resolve(ROOT, 'integrations'), { recursive: true, withFileTypes: true })
        .filter(entry => entry.isFile() && entry.name !== 'README.md' && !entry.name.endsWith('.mjs'))
        .map(entry => relative(ROOT, resolve(entry.parentPath, entry.name)).replace(/\\/g, '/'));
    assert.deepEqual(found.filter(file => !listed.has(file)), []);
});

test('Connect: without a token nothing mentions one', () => {
    for (const { id } of CONNECT_TOOLS) {
        const open = connectGuide(id, { server: LOCAL });
        const all = JSON.stringify(open);
        assert.ok(!/Authorization|Bearer|PROMPTBACKUP_PAT|pbk_|prompt-backup-cloud/.test(all), id);
        assert.ok(open.settings.every(s => !s.warning) && !open.noToken, id);
    }
});

// ---------------------------------------------------------------- Connect with a token: the cloud account page

const CLOUD = 'https://app.promptbackups.com';
const PAT = 'pbk_Test-Token_0123456789abcdefghijklmnopqrstu';
const cloudGuide = (id, more = {}) => connectGuide(id, { server: CLOUD, token: PAT, ...more });
/** The tools for which no way to send a token is confirmed: nothing to paste, and they say so. */
const NO_TOKEN = ['visual-studio'];
const WITH_TOKEN = CONNECT_TOOLS.map(t => t.id).filter(id => !NO_TOKEN.includes(id));
const texts = guide => settingTexts(guide).join('\n');

test('Connect: with a token each tool that can send one shows it and the cloud’s address', () => {
    for (const id of WITH_TOKEN) {
        const guide = cloudGuide(id);
        assert.ok(!guide.noToken && guide.settings.length, id);
        assert.ok(texts(guide).includes(PAT), `${id}: the token`);
        assert.ok(texts(guide).includes(`${CLOUD}/mcp`), `${id}: the cloud’s address`);
        assert.ok(!/localhost|18080|mcp-stdio|\/sse/.test(texts(guide)), id);
        for (const setting of guide.settings) {
            assert.ok(setting.title && setting.where && setting.text, `${id}: ${setting.title}`);
            if (setting.language === 'json') JSON.parse(setting.text);
        }
        assert.ok(guide.instruction.where && guide.check.length >= 2, id);
        assert.ok(guide.check.join(' ').includes(CLOUD) && guide.check.join(' ').includes('401'), id);
        assert.deepEqual(guide.files, [], 'no ready-made file holds a token');
    }
});

test('Connect: with a token the server is prompt-backup-cloud everywhere, also when no name is given', () => {
    for (const id of WITH_TOKEN) {
        const guide = cloudGuide(id);
        assert.ok(guide.instruction.text.includes('(MCP server `prompt-backup-cloud`)'), id);
        assert.ok(!guide.instruction.text.includes(PAT), `${id}: the instruction holds no token`);
        // the local server's name would overwrite the local entry, or save the cloud's chats on this PC
        const shown = [...settingTexts(guide), guide.instruction.text, ...guide.check, ...guide.notes].join('\n');
        assert.ok(!/prompt-backup(?!-cloud)/.test(shown), `${id}: ${shown}`);
        assert.deepEqual(cloudGuide(id, { serverName: 'prompt-backup-cloud' }), guide, id);
    }
});

test('Connect: a tool with no confirmed way to send a token says so plainly and shows no settings', () => {
    const none = CONNECT_TOOLS.map(t => t.id).filter(id => cloudGuide(id).noToken);
    assert.deepEqual(none, NO_TOKEN);
    for (const id of NO_TOKEN) {
        const guide = cloudGuide(id);
        assert.deepEqual([guide.settings, guide.instruction, guide.check, guide.notes, guide.files],
            [[], null, [], [], []], id);
        assert.ok(guide.noToken.includes('token') && !guide.noToken.includes('`'), 'shown as plain text');
        // it must not promise that another tool connects: none was tried
        assert.match(guide.noToken, /There are settings for GitHub Copilot in VS Code\.$/);
        assert.ok(!JSON.stringify(guide).includes(PAT), id);
        assert.equal(guide.tested.connected, false, id);
    }
});

test('Connect: every block holding the token has a warning never to commit or share it, and no other has one', () => {
    for (const id of WITH_TOKEN) {
        for (const setting of cloudGuide(id).settings) {
            assert.equal(Boolean(setting.warning), setting.text.includes(PAT), `${id}: ${setting.title}`);
            if (setting.warning) assert.match(setting.warning, /never.*(commit.*share|share.*commit)/, id);
        }
    }
});

test('Connect: where a tool can read the token from a variable or a prompt, that form is shown too', () => {
    const forms = {
        'claude-code': ['"Bearer ${PROMPTBACKUP_PAT}"'],
        copilot: ['"Bearer ${PROMPTBACKUP_PAT}"', '"Bearer ${input:promptbackup-token}"'],
        cursor: ['"Bearer ${env:PROMPTBACKUP_PAT}"'],
        codex: ['bearer_token_env_var = "PROMPTBACKUP_PAT"', '--bearer-token-env-var PROMPTBACKUP_PAT'],
        'gemini-cli': ['"Bearer ${PROMPTBACKUP_PAT}"'],
        cline: ['"Bearer ${env:PROMPTBACKUP_PAT}"'],
        kiro: ['"Bearer ${PROMPTBACKUP_PAT}"'],
        opencode: ['"Bearer {env:PROMPTBACKUP_PAT}"'],
        neovim: ['"Bearer ${PROMPTBACKUP_PAT}"'], 'qwen-code': ['"Bearer ${PROMPTBACKUP_PAT}"'],
        'kilo-code': ['"Bearer {env:PROMPTBACKUP_PAT}"'], pi: ['"Bearer ${PROMPTBACKUP_PAT}"'],
        'factory-droid': ['"Bearer ${PROMPTBACKUP_PAT}"'], amp: ['"Bearer ${PROMPTBACKUP_PAT}"'],
        crush: ['--header Authorization "Bearer $PROMPTBACKUP_PAT"'],
    };
    for (const id of WITH_TOKEN) {
        const { settings } = cloudGuide(id);
        const without = settings.filter(s => !s.text.includes(PAT)).map(s => s.text).join('\n');
        for (const form of forms[id] ?? []) assert.ok(without.includes(form), `${id}: ${form}`);
        const set = settings.map(s => s.text).filter(text => /^(setx|export) PROMPTBACKUP_PAT/.test(text));
        assert.deepEqual(set, forms[id] ? [`setx PROMPTBACKUP_PAT "${PAT}"`, `export PROMPTBACKUP_PAT="${PAT}"`] : [], id);
        if (!forms[id]) assert.ok(!texts(cloudGuide(id)).includes('PROMPTBACKUP_PAT'), id);
    }
    // Gemini CLI reads variables with these words in their name as empty
    assert.ok(!/TOKEN|SECRET|PASSWORD|PASSWD|KEY|AUTH|CREDENTIAL|CREDS|PRIVATE|CERT/i.test(connect.TOKEN_VARIABLE));
    // VS Code asks for the token once and keeps it out of the file
    const asking = cloudGuide('copilot').settings.find(s => s.text.includes('"inputs"'));
    const file = JSON.parse(asking.text);
    assert.equal(file.inputs[0].password, true);
    assert.equal(file.servers['prompt-backup-cloud'].headers.Authorization, `Bearer \${input:${file.inputs[0].id}}`);
});

test('Connect: a settings entry with a token is the entry without one, plus the token’s header', () => {
    // the two are written separately in connect-tools.js: this catches a change made to one only
    const entries = guide => guide.settings.filter(s => s.language === 'json').map(s => JSON.parse(s.text))
        .map(file => (file.mcp?.servers ?? file.mcp ?? file.mcpServers ?? file.servers ?? file.context_servers
            ?? file['amp.mcpServers'] ?? file['ai-features.mcp.mcpServers'])['prompt-backup-cloud']);
    // what a tool may put in the token's place
    const variables = { 'claude-code': ['${PROMPTBACKUP_PAT}'], cursor: ['${env:PROMPTBACKUP_PAT}'],
        copilot: ['${PROMPTBACKUP_PAT}', '${input:promptbackup-token}'], 'gemini-cli': ['${PROMPTBACKUP_PAT}'],
        cline: ['${env:PROMPTBACKUP_PAT}'], kiro: ['${PROMPTBACKUP_PAT}'], opencode: ['{env:PROMPTBACKUP_PAT}'],
        neovim: ['${PROMPTBACKUP_PAT}'], 'qwen-code': ['${PROMPTBACKUP_PAT}'], 'kilo-code': ['{env:PROMPTBACKUP_PAT}'],
        pi: ['${PROMPTBACKUP_PAT}'], 'factory-droid': ['${PROMPTBACKUP_PAT}'], amp: ['${PROMPTBACKUP_PAT}'] };
    const without = ({ headers, requestInit, oauth, serverAuthToken, ...entry }) => entry;
    const bridged = ['claude-desktop', 'jetbrains']; // a local program instead of an address
    for (const id of WITH_TOKEN) {
        const open = entries(connectGuide(id, { server: CLOUD, serverName: 'prompt-backup-cloud' }));
        const allowed = [PAT, ...(variables[id] ?? [])].map(token => `Bearer ${token}`);
        for (const entry of entries(cloudGuide(id))) {
            const sent = entry.serverAuthToken ? `Bearer ${entry.serverAuthToken}` : entry.env?.AUTH_HEADER ?? (entry.headers ?? entry.requestInit?.headers)?.Authorization;
            assert.ok(allowed.includes(sent), `${id}: sends ${sent}`);
            if (!bridged.includes(id) && !entry.command) {
                assert.ok(open.some(o => isDeepStrictEqual(without(o), without(entry))), `${id}: ${JSON.stringify(entry)}`);
            }
        }
    }
    for (const { text } of cloudGuide('codex').settings.filter(s => s.language === 'toml')) {
        assert.match(text, new RegExp(`^(bearer_token_env_var = "PROMPTBACKUP_PAT"|`
            + `http_headers = \\{ "Authorization" = "Bearer ${PAT}" \\})$`, 'm'));
    }
});

test('Connect: mcp-remote, which is given the token, is pinned wherever it is offered', () => {
    const guides = CONNECT_TOOLS.flatMap(({ id }) => [connectGuide(id, { server: LOCAL }), cloudGuide(id)]);
    const file = path => lf(readFileSync(resolve(here, path), 'utf8'));
    for (const [where, offered, least] of [
        ['the guides', guides.flatMap(settingTexts), 4],
        ['integrations', [file('../integrations/claude-desktop/claude_desktop_config.json')], 1],
        ['docs/connect-ai-tools.md', [file('../docs/connect-ai-tools.md')], 2],
    ]) {
        const versions = offered.flatMap(text => [...text.matchAll(/(?:npx -y |"-y",\s*")mcp-remote(@[\w.-]+)?/g)])
            .map(found => found[1]);
        assert.ok(versions.length >= least, `${where}: ${versions.length}`);
        assert.deepEqual([...new Set(versions)], ['@0.21.1'], where);
    }
});

test('Connect: a bridge is never started with the token on its command line', () => {
    for (const id of WITH_TOKEN) {
        for (const { text, language } of cloudGuide(id).settings) {
            if (language !== 'json') assert.ok(!(text.includes('npx') && text.includes(PAT)), id);
            else assert.ok(!(JSON.stringify(JSON.parse(text)).match(/"args":\[[^\]]*\]/)?.[0] ?? '').includes(PAT), id);
        }
    }
    const stdio = cloudGuide('other').settings.find(s => s.title.includes('stdio'));
    const entry = JSON.parse(stdio.text).mcpServers['prompt-backup-cloud'];
    assert.deepEqual([entry.args.at(-1), entry.env], ['Authorization:${AUTH_HEADER}', { AUTH_HEADER: `Bearer ${PAT}` }]);
});

test('Connect: a command with the token says that the terminal may keep it', () => {
    for (const id of WITH_TOKEN) {
        for (const setting of cloudGuide(id).settings) {
            const typed = setting.language === 'shell' && !setting.inFile && setting.text.includes(PAT);
            assert.equal(/terminal may keep this command in its history/.test(setting.warning ?? ''), typed,
                `${id}: ${setting.title}`);
        }
    }
});

test('Connect: a variable is said to reach every program, and to go when the token is revoked', () => {
    for (const id of WITH_TOKEN) {
        for (const setting of cloudGuide(id).settings.filter(s => /^(setx|export) /.test(s.text))) {
            // setx and a shell profile give it to every program of this user, not to one project
            assert.ok(!/one project only/.test(setting.title), `${id}: ${setting.title}`);
            assert.match(setting.where, /every program/i, `${id}: ${setting.title}`);
            assert.match(setting.where, /revoke/, `${id}: ${setting.title}`);
        }
    }
});

test('Connect: the token is never put in a web address or an install link', () => {
    for (const id of WITH_TOKEN) {
        const all = JSON.stringify(cloudGuide(id));
        assert.ok(!new RegExp(`[a-z][a-z+.-]*://[^\\s"'\\\\]*${PAT}`, 'i').test(all), id);
    }
});

test('Connect: with a token no tool claims a tested connection, and Visual Studio and JetBrains no documented form', () => {
    for (const { id } of CONNECT_TOOLS) {
        const { tested } = cloudGuide(id);
        assert.equal(tested.connected, false, id);
        assert.equal(tested.label, 'Not yet tested', id);
        assert.ok(tested.detail && !tested.detail.includes('`') && !/connected on|read these/.test(tested.detail), id);
    }
    for (const id of ['visual-studio', 'jetbrains']) {
        assert.ok(!/come from the tool’s documentation/.test(cloudGuide(id).tested.detail), id);
    }
    // AI Assistant documents no header for a remote server: the bridge sends the token, and the page says so
    const jetbrains = cloudGuide('jetbrains');
    assert.ok(jetbrains.tested.detail.includes('mcp-remote') && /shows no way/.test(jetbrains.tested.detail));
    const entry = JSON.parse(jetbrains.settings[0].text).mcpServers['prompt-backup-cloud'];
    assert.ok(entry.args.includes('mcp-remote@0.21.1') && !entry.url && entry.env.AUTH_HEADER === `Bearer ${PAT}`);
});

test('Connect: Claude Desktop takes the token as a connector header where the address is public', () => {
    const connector = guide => guide.settings.filter(s => !s.file).map(s => s.text);
    assert.deepEqual(connector(cloudGuide('claude-desktop')), [`${CLOUD}/mcp`, `Bearer ${PAT}`]);
    assert.ok(cloudGuide('claude-desktop').settings[1].where.includes('Team and Enterprise'),
        'a shared connector would give the organisation this account’s chats');
    // Claude calls connectors from Anthropic's servers: not an address on this computer or plain http
    for (const server of [LOCAL, 'http://192.168.1.43:18080', 'https://localhost:8443']) {
        const settings = connectGuide('claude-desktop', { server, token: PAT }).settings;
        assert.ok(settings.every(s => s.file === 'claude_desktop_config.json'), server);
    }
});

test('Connect: another tool gets the header, and is told that ChatGPT cannot send it', () => {
    const guide = cloudGuide('other');
    assert.ok(texts(guide).includes(`Authorization: Bearer ${PAT}`));
    assert.ok(guide.notes.some(note => note.startsWith('ChatGPT cannot connect')));
});

test('Connect: a tool that only starts programs gets mcp-remote, which allows plain http only off this computer', () => {
    const texts = server => settingTexts(connectGuide('claude-desktop', { server })).join('\n');
    for (const server of [LOCAL, 'http://127.0.0.1:18080', 'http://[::1]:18080', 'https://backup.example']) {
        assert.ok(texts(server).includes('mcp-remote') && !texts(server).includes('--allow-http'), server);
    }
    assert.ok(texts('http://192.168.1.43:18080').includes('"--allow-http"'));
    // the Windows setup's own bridge, aimed at the address the app is open on
    const bridge = connectGuide('claude-desktop', { server: LOCAL }).settings
        .map(s => (s.language === 'json' ? JSON.parse(s.text).mcpServers['prompt-backup'] : null))
        .find(entry => entry?.command.endsWith('java.exe'));
    assert.deepEqual(bridge.args.slice(2), ['mcp-stdio', '--server', LOCAL]);
});

test('Connect: the app shows each source id by its tool’s name', () => {
    const names = Object.fromEntries(CONNECT_TOOLS.map(t => [t.source, render.toolName(t.source)]));
    assert.deepEqual(names, {
        'claude-code-mcp': 'Claude Code', 'claude-desktop-mcp': 'Claude Desktop', 'copilot-mcp': 'GitHub Copilot',
        'cursor-mcp': 'Cursor', 'windsurf-mcp': 'Windsurf', 'codex-mcp': 'Codex', 'gemini-cli-mcp': 'Gemini CLI',
        'antigravity-mcp': 'Antigravity', 'cline-mcp': 'Cline', 'zed-mcp': 'Zed', 'jetbrains-mcp': 'JetBrains',
        'junie-mcp': 'Junie', 'kiro-mcp': 'Kiro', 'opencode-mcp': 'OpenCode',
        'android-studio-mcp': 'Android Studio', 'neovim-mcp': 'Neovim', 'theia-mcp': 'Theia', 'emacs-mcp': 'Emacs',
        'warp-mcp': 'Warp', 'qwen-code-mcp': 'Qwen Code', 'kilo-code-mcp': 'Kilo Code', 'pi-mcp': 'Pi', 'goose-mcp': 'Goose',
        'factory-droid-mcp': 'Factory Droid', 'amp-mcp': 'Amp', 'crush-mcp': 'Crush', mcp: 'Unnamed AI tool (MCP)',
    });
});

test('Connect: Android Studio and Qwen Code get httpUrl, as url means SSE there, and Theia serverUrl', () => {
    const entry = (id, list) => JSON.parse(connectGuide(id, { server: LOCAL }).settings
        .find(s => s.language === 'json').text)[list]['prompt-backup'];
    for (const id of ['android-studio', 'qwen-code']) {
        assert.deepEqual(entry(id, 'mcpServers'), { httpUrl: `${LOCAL}/mcp` }, id);
        for (const guide of [connectGuide(id, { server: LOCAL }), cloudGuide(id)]) {
            assert.ok(guide.settings.filter(s => s.file).every(s => s.where.includes('`url` means SSE')), id);
        }
    }
    assert.deepEqual(entry('theia', 'ai-features.mcp.mcpServers'), { serverUrl: `${LOCAL}/mcp` });
});

test('Connect: Goose, Crush and Emacs get their own kind of file, with the token quoted in it', () => {
    const goose = settingTexts(cloudGuide('goose'))[0];
    assert.match(goose, new RegExp(`^    headers:\\n      Authorization: "Bearer ${PAT}"\\n    env_keys`, 'm'));
    assert.match(settingTexts(connectGuide('goose', { server: LOCAL }))[0], /^    headers: \{\}$/m);
    // in single quotes Crush would send the variable's name as it stands
    assert.ok(settingTexts(cloudGuide('crush')).some(t => t.endsWith('--header Authorization "Bearer $PROMPTBACKUP_PAT"')));
    assert.ok(settingTexts(cloudGuide('emacs'))[0].includes(`(:url "${CLOUD}/mcp" :token "${PAT}")`));
    assert.ok(connectGuide('emacs', { server: LOCAL }).instruction.text.includes('`workspace` (always `emacs`)'));
});

test('Connect: says what a tool cannot do: Amp’s web threads, Xcode’s own assistant, a variable in Kilo’s project', () => {
    const notes = id => connectGuide(id, { server: LOCAL }).notes.join(' ');
    assert.match(notes('amp'), /orb run on Amp’s computers: they can’t reach this one/);
    assert.match(cloudGuide('amp').notes.join(' '), /orb run on Amp’s computers/);
    assert.match(notes('emacs'), /each time you start Emacs/);
    assert.match(cloudGuide('emacs').tested.detail, /put together/);
    assert.ok(connectGuide('goose', { server: LOCAL }).instruction.where.includes('%APPDATA%\\Block\\goose\\config\\.goosehints'));
    assert.match(connectGuide('eclipse', { server: LOCAL }).merge.settings, /settings there already/);
    assert.match(notes('xcode'), /Not for Xcode’s built-in coding assistant/);
    assert.ok(cloudGuide('kilo-code').settings.filter(s => s.file).every(s => s.where.includes('not the one in a project')));
});

test('Connect: the page labels the choice, announces what it says, and names every Copy', () => {
    const shell = render.connectShellHtml(CONNECT_TOOLS);
    assert.match(shell, /<label for="connect-tool">AI tool<\/label>/);
    assert.match(shell, /<select id="connect-tool"/);
    for (const { id } of CONNECT_TOOLS) assert.ok(shell.includes(`<option value="${id}">`), id);
    assert.match(shell, /id="connect-tested" role="status"/);
    assert.match(shell, /class="sr-only" id="connect-said" role="status"/);
    for (const { id } of CONNECT_TOOLS) {
        const guide = connectGuide(id, { server: LOCAL });
        const html = render.connectGuideHtml(guide);
        const buttons = [...html.matchAll(/<button type="button"[^>]*data-connect-copy="(\w+)"[^>]*>([\s\S]*?)<\/button>/g)];
        assert.deepEqual(buttons.map(b => b[1]), [...guide.settings.map((s, i) => String(i)), 'instruction'], id);
        const names = buttons.map(b => b[2].replace(/<[^>]+>/g, ''));
        assert.ok(names.every(n => n.startsWith('Copy ')) && new Set(names).size === names.length, `${id}: ${names}`);
        assert.ok(!html.includes('<script') && !/ on\w+="| style="/.test(html), `${id}: nothing inline`);
    }
    assert.match(render.connectGuideHtml(connectGuide('other', { server: LOCAL })),
        /<h3>1\. Add PromptBackup to your tool<\/h3>/);
});

test('Connect: what the guide object holds is shown as text, never as markup', () => {
    const html = render.connectGuideHtml({
        id: 'x', name: '<img src=1>', settings: [{ title: '<b>t', where: '`<i>` here', text: '"<script>"' }],
        instruction: { where: 'w', text: '</pre><img src=2>' }, check: ['open `http://a/<u>`'], notes: ['<s>n'],
        merge: { settings: '<b>m', instruction: '`<u>`' },
    });
    assert.ok(!/<(img|b|i|script|u|s)[ >]/.test(html), html);
    assert.ok(html.includes('<code>&lt;i&gt;</code> here'), 'backticks mark code');
});

await testAsync('Connect: Copy copies exactly the block’s text and says Copied', async () => {
    const guide = connectGuide('codex', { server: LOCAL });
    for (const [key, expected] of [...guide.settings.map((s, i) => [String(i), s.text]),
        ['instruction', guide.instruction.text]]) {
        const written = [];
        const timers = [];
        const word = { textContent: 'Copy' };
        const button = { querySelector: () => word, classList: { add() {}, remove() {} } };
        const said = { textContent: '' };
        await render.copyConnect(button, render.connectCopyText(guide, key), null, said,
            { write: async s => written.push(s), later: fn => timers.push(fn) });
        assert.deepEqual(written, [expected], key);
        assert.equal(word.textContent, 'Copied');
        timers.shift()(); // the live region is filled a moment after it is emptied, so it is read again
        assert.equal(said.textContent, 'Copied');
        timers.shift()();
        assert.equal(word.textContent, 'Copy');
    }
    const failed = [];
    const said = { textContent: '' };
    await render.copyConnect({ querySelector: () => ({ textContent: 'Copy' }) }, 'x', null, said,
        { write: () => { throw new TypeError('no clipboard on plain http'); }, command: () => false,
            fail: code => failed.push(code) });
    assert.deepEqual([failed, said.textContent], [[null], '']);
});

test('Connect: offered with and without saved chats, from the sidebar, the first screen and Quick actions', () => {
    assert.match(render.nothingBackedUpHtml(LOCAL), /data-suggest="connect">Connect your AI tool</);
    assert.ok(!render.nothingBackedUpHtml(LOCAL, true).includes('data-suggest="connect"'), 'the cloud has its own');
    for (const chats of [0, 5]) {
        const entry = render.finderEntries({ view: 'prompts', chats, today: '2026-12-06', workspaces: [],
            savedSearches: [], templates: [], sources: [], models: [], tags: [], windowActions: [] })
            .find(e => e.label === 'Connect your AI tool');
        assert.deepEqual(entry.action, { open: 'connect' });
    }
    const app = lf(readFileSync(resolve(STATIC, 'app.js'), 'utf8'));
    assert.match(functionSource(app, 'function placeIcons('), /'Connect your AI tool'/);
    assert.match(app, /if \(action === 'connect'\) return openConnect\(\);/);
    assert.match(app, /connect: \(\) => openConnect\(\)/);
});

// ---------------------------------------------------------------- the account page's connect steps (tool-guide.js)

const CLOUD_STATIC = resolve(here, '../src/main/resources/cloud-static');
const toolGuide = await import(pathToFileURL(resolve(CLOUD_STATIC, 'tool-guide.js')).href);
const cloudFile = name => lf(readFileSync(resolve(CLOUD_STATIC, name), 'utf8'));

/** Just enough of an element for connectSteps. */
function fakeElement() {
    const listeners = {};
    return {
        innerHTML: '', textContent: '', className: '', value: '', hidden: false,
        addEventListener: (type, listener) => { listeners[type] = listener; },
        fire: (type, event) => listeners[type](event),
    };
}

/** The block of one Copy button in what was drawn: querySelector finds in it what a browser would. */
function drawnBlock(html, key) {
    const block = html.split('<div class="connect-block">').slice(1).find(part => part.includes(`data-copy="${key}"`));
    const patterns = { code: /<code>([\s\S]*?)<\/code>/, 'pre code': /<pre><code>([\s\S]*?)<\/code><\/pre>/ };
    return { querySelector: selector => patterns[selector].exec(block)[1] };
}

/** An element's text as the browser reads it back from the HTML. */
const unescapeHtmlText = html => html.replace(/&(lt|gt|quot|#39|amp);/g,
    (all, name) => ({ lt: '<', gt: '>', quot: '"', '#39': "'", amp: '&' })[name]);

/** The connect steps on fake elements, and what they wrote to the clipboard. */
function steps(more = {}) {
    const elements = { made: fakeElement(), select: fakeElement(), tested: fakeElement(), box: fakeElement(),
        said: fakeElement(), ...more.elements };
    elements.made.hidden = true;
    const written = [];
    const timers = [];
    const page = toolGuide.connectSteps(elements, { tools: CONNECT_TOOLS, connectGuide, server: CLOUD,
        write: async text => written.push(text), later: fn => timers.push(fn), ...more.options });
    /** A press of the Copy button of one block, as the browser reports it. */
    const press = async key => {
        const word = { textContent: 'Copy' };
        const button = { dataset: { copy: key }, querySelector: () => word, classList: { add() {}, remove() {} },
            closest: () => drawnBlock(elements.box.innerHTML, key) };
        await elements.box.fire('click', { target: { closest: () => button } });
        while (timers.length) timers.shift()();
        return word;
    };
    const pick = id => { elements.select.value = id; elements.select.fire('change'); };
    /** A token asked for and answered at once. */
    const start = token => page.awaitToken()(token);
    return { page, elements, written, press, pick, start };
}

test('Account page: each block is shown as text, with a named Copy and its warning tied to it', () => {
    for (const id of WITH_TOKEN) {
        const guide = cloudGuide(id);
        const html = toolGuide.guideHtml(guide);
        const buttons = [...html.matchAll(/<button type="button"([^>]*)>([\s\S]*?)<\/button>/g)];
        assert.deepEqual(buttons.map(b => /data-copy="(\w+)"/.exec(b[1])[1]),
            [...guide.settings.map((s, i) => String(i)), 'instruction'], id);
        const names = buttons.map(b => b[2].replace(/<[^>]+>/g, ''));
        assert.ok(names.every(n => n.startsWith('Copy ')) && new Set(names).size === names.length, `${id}: ${names}`);
        guide.settings.forEach((setting, i) => {
            const described = buttons[i][1].includes(`aria-describedby="connect-warning-${i}"`);
            assert.equal(described, Boolean(setting.warning), `${id}: ${setting.title}`);
            assert.equal(html.includes(`id="connect-warning-${i}"`), Boolean(setting.warning), id);
        });
        assert.ok(!html.includes('<script') && !/<a[ >]|href=| on\w+="| style="/.test(html), `${id}: no links`);
    }
    const hostile = toolGuide.guideHtml({
        id: 'x', name: '<img src=1>', check: ['open `<u>`'], notes: ['<s>n'],
        settings: [{ title: '<b>t', where: '`<i>` here', text: '"<script>"', warning: '<em>w' }],
        instruction: { where: 'w', text: '</pre><img src=2>' }, merge: { settings: '<b>m', instruction: '`<u>`' },
    });
    assert.ok(!/<(img|b|i|script|u|s|em)[ >]/.test(hostile), hostile);
});

test('Account page: says to add to a file that is there already, not to replace it', () => {
    const words = html => html.replace(/<[^>]+>|`/g, '').replace(/\s+/g, ' ');
    for (const id of WITH_TOKEN) {
        const guide = cloudGuide(id);
        const [settings, instruction] = words(toolGuide.guideHtml(guide)).split('3. Add the saving instruction');
        assert.equal(Boolean(guide.merge.settings), guide.settings.some(s => s.file), id);
        assert.ok(!guide.merge.settings || settings.includes(words(guide.merge.settings)), `${id}: settings`);
        assert.ok(instruction.includes(words(guide.merge.instruction)), `${id}: instruction`);
    }
});

test('Account page: nothing is shown before a token is made; then every tool can be picked', () => {
    const { start, elements, pick } = steps();
    assert.deepEqual([elements.box.innerHTML, elements.made.hidden], ['', true]);
    for (const { id, name } of CONNECT_TOOLS) assert.ok(elements.select.innerHTML.includes(`>${name}</option>`), id);
    start(PAT);
    assert.equal(elements.made.hidden, false);
    assert.ok(elements.box.innerHTML.includes(PAT), 'the first tool’s settings, with the token');
    pick('cursor');
    assert.ok(elements.box.innerHTML.includes('Bearer ${env:PROMPTBACKUP_PAT}'));
    assert.equal(elements.tested.textContent, `Not yet tested. ${cloudGuide('cursor').tested.detail}`);
    pick('visual-studio');
    assert.equal(elements.box.innerHTML, '', 'no settings');
    assert.equal(elements.tested.textContent, cloudGuide('visual-studio').noToken);
});

await testAsync('Account page: Copy copies exactly the block and says Copied', async () => {
    const { start, elements, written, press, pick } = steps();
    start(PAT);
    pick('codex');
    const guide = cloudGuide('codex');
    for (const [key, expected] of [...guide.settings.map((s, i) => [String(i), s.text]),
        ['instruction', guide.instruction.text]]) {
        written.length = 0;
        const said = [];
        const region = elements.said;
        Object.defineProperty(region, 'textContent', { configurable: true, set: v => said.push(v), get: () => '' });
        const word = await press(key);
        assert.deepEqual(written, [expected], key);
        assert.ok(said.includes('Copied'), 'announced in the live region');
        assert.equal(word.textContent, 'Copy', 'the button reads Copy again');
    }
    // where the browser won't copy, the text is selected to be copied by hand, and the page says so
    const failed = [];
    const refused = steps({ options: { write: async () => { throw new Error('no'); },
        fail: code => failed.push(code) } });
    refused.start(PAT);
    // what is selected must be the block to paste, not a path named in the words above it
    for (const id of WITH_TOKEN) {
        refused.pick(id);
        const shown = cloudGuide(id);
        for (const [key, expected] of [...shown.settings.map((s, i) => [String(i), s.text]),
            ['instruction', shown.instruction.text]]) {
            failed.length = 0;
            await refused.press(key);
            assert.deepEqual(failed.map(unescapeHtmlText), [expected], `${id} ${key}`);
        }
    }
    assert.match(refused.elements.said.textContent, /didn’t allow copying/);
});

await testAsync('Account page: leaving forgets the token everywhere it was shown', async () => {
    const { page, start, elements, written, press, pick } = steps();
    start(PAT);
    pick('claude-code');
    page.forget();
    assert.ok(Object.values(elements).every(e => !`${e.innerHTML}${e.textContent}${e.value}`.includes(PAT)));
    assert.deepEqual([elements.made.hidden, elements.box.innerHTML], [true, '']);
    await press('0');
    pick('cursor');
    assert.deepEqual([written, elements.box.innerHTML], [[], ''], 'nothing left to copy or to draw');
});

test('Account page: a token that arrives after the page was left is not shown', () => {
    const { page, start, elements } = steps();
    const arrived = page.awaitToken();
    page.forget(); // the page was left while the server was answering
    arrived(PAT);
    assert.deepEqual([elements.made.hidden, elements.box.innerHTML], [true, '']);
    start(PAT); // a token asked for afterwards is shown
    assert.equal(elements.made.hidden, false);
    assert.match(cloudFile('profile.js'),
        /const arrived = connect\.awaitToken\(\);[^\n]*\n\s+const \{ token \} = await call\("POST", "\/api\/account\/tokens"/);
});

test('Account page: the token is stored nowhere and leaves with the page; the controls are named', () => {
    const script = cloudFile('profile.js') + cloudFile('tool-guide.js');
    assert.ok(!/localStorage|sessionStorage|indexedDB|document\.cookie|history\.|location\.(hash|search)/.test(script));
    assert.match(cloudFile('profile.js'), /from "\/connect-tools\.js"/);
    assert.match(cloudFile('profile.js'), /addEventListener\("pagehide", \(\) => connect\.forget\(\)\)/);
    const html = cloudFile('profile.html');
    assert.match(html, /<label for="connect-tool">AI tool<\/label>/);
    assert.match(html, /<select id="connect-tool" aria-describedby="connect-tested">/);
    assert.match(html, /id="connect-tested"[^>]*role="status"/);
    assert.match(html, /id="connect-said" class="sr-only" role="status"/);
    assert.match(html, /<div id="made" hidden>/);
    assert.ok(!html.includes('claude mcp add'), 'the commands come from connect-tools.js');
    assert.match(html.replace(/\s+/g, ' '), /Your clipboard history may keep what you copy\./);
});

// ---------------------------------------------------------------- the receipt of a payment (receipt.js)

const { receiptLines } = await import(pathToFileURL(resolve(CLOUD_STATIC, 'receipt.js')).href);

test('Receipt: names what was paid for, when, how much and by whom; leaves out what is unknown', () => {
    const payment = { id: 'pay_1', paidAt: '2026-12-30T06:00:00Z', amountPaise: 399900, period: 'yearly',
        from: '2026-12-30T06:00:00Z', to: '2027-12-30T06:00:00Z', test: false };
    const lines = Object.fromEntries(receiptLines(payment, 'me@example.com'));
    assert.equal(lines['Amount paid'], 'Rs 3,999');
    assert.equal(lines.For, 'PromptBackup Cloud Pro, yearly');
    assert.equal(lines['Payment number'], 'pay_1');
    assert.equal(lines.Account, 'me@example.com');
    assert.match(lines['Time paid for'], /2026.* to .*2027/);
    assert.equal(Object.fromEntries(receiptLines({ ...payment, amountPaise: 49950 }, 'x'))['Amount paid'], 'Rs 499.50');
    const names = receiptLines({ ...payment, from: null, paidAt: null }, 'x').map(([name]) => name);
    assert.ok(!names.includes('Time paid for') && !names.includes('Paid'), names.join());
});

test('Receipt: carries our name, links no invoice of Razorpay, and claims no GST invoice', () => {
    const html = cloudFile('receipt.html');
    assert.match(html, /<strong>PromptBackup<\/strong>/);
    assert.match(html, /href="https:\/\/promptbackups\.com"/);
    assert.match(html, /not a GST tax invoice/);
    assert.match(html, /id="test"[^>]*hidden>Test payment: no money was taken\./);
    assert.ok(!/innerHTML/.test(cloudFile('receipt.js')), 'what Razorpay says is shown as text');
    assert.match(cloudFile('profile.js'), /href: "\/receipt\.html#" \+ encodeURIComponent\(payment\.id\)/);
    assert.ok(!/receiptUrl/.test(cloudFile('profile.js')));
});

console.log(`\n${passed} passed`);
