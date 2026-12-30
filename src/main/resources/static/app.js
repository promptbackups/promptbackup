// Prompt Backup UI — one dependency-free ES module. Spec: index.html loads only styles.css, theme.js, math.js,
// markdown.js and app.js. Sections: rendering helpers · REST client · PDF export · app (state, sidebar, search, results,
// dialogs, start-up). Markdown is rendered by markdown.js (globalThis.PromptBackupMarkdown), the math in it by math.js
// (a formula is a span.math holding MathML, its TeX in data-tex). Its one import is connect-tools.js, the AI tools'
// settings, kept apart so other pages can use them too. Under Node (scripts/test-markdown.js) the DOM start-up is
// skipped and the pure helpers are exported.

import { CONNECT_TOOLS, connectGuide } from './connect-tools.js';

// =============================================================================== rendering helpers

const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

function escapeHtml(value) {
    return String(value ?? '').replace(/[&<>"']/g, c => ESC[c]);
}

/** Markdown → HTML through markdown.js (spec renderer: escapes everything, fixed tag set, safe links only). */
function markdown(md) {
    const renderer = globalThis.PromptBackupMarkdown;
    return renderer ? renderer.renderMarkdown(md ?? '') : `<pre class="raw">${escapeHtml(md ?? '')}</pre>`;
}

/**
 * Server snippets are plain text with [[HL]]…[[/HL]] markers: escape everything first, then turn balanced marker
 * pairs into <mark>. Text can never become markup, and stray markers stay visible as text.
 */
function snippetHtml(snippet) {
    return escapeHtml(snippet ?? '').replace(/\[\[HL\]\]([\s\S]*?)\[\[\/HL\]\]/g, '<mark>$1</mark>');
}

/** "11/21/2026, 2:10:45 PM" — same format as the reference UI. */
function formatDate(iso) {
    if (!iso) return '';
    return new Date(iso).toLocaleString('en-US');
}

/** "0 30 2 * * *" → "every night at 02:30"; "-" → "off"; anything fancier is shown as the cron expression. */
function describeSchedule(cron) {
    const text = (cron ?? '').trim();
    if (text === '-' || text === '') return 'off';
    const m = /^0 (\d{1,2}) (\d{1,2}) \* \* \*$/.exec(text);
    if (!m) return `cron ${text}`;
    const hour = Number(m[2]);
    const time = `${String(hour).padStart(2, '0')}:${m[1].padStart(2, '0')}`;
    return hour < 6 || hour >= 22 ? `every night at ${time}` : `every day at ${time}`;
}

function formatBytes(n) {
    if (n < 1024) return `${n} B`;
    if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
    if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(1)} MB`;
    return `${(n / (1024 * 1024 * 1024)).toFixed(1)} GB`;
}

/** "21 backups, 230.0 MB in total": backups are never deleted automatically, so the folder only grows. */
function backupTotal(files) {
    const bytes = formatBytes(files.reduce((sum, f) => sum + f.size, 0));
    return files.length === 1 ? `1 backup, ${bytes}` : `${plural(files.length, 'backup')}, ${bytes} in total`;
}

function plural(n, word, many = `${word}s`) {
    return `${n.toLocaleString('en-US')} ${n === 1 ? word : many}`;
}

/**
 * Terms worth highlighting for the current query and mode. Full-text terms get a light suffix strip so
 * "retries" also marks "retry" (Postgres matched them through stemming).
 */
function highlightPattern(q, mode) {
    const text = (q ?? '').trim();
    if (!text) return null;
    const escapeRe = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    // Regex hits are marked by the server's time-bounded snippets; running a user regex here could freeze the tab.
    if (mode === 'regex') return null;
    if (mode === 'exact') return new RegExp(escapeRe(text), 'gi');
    const terms = [];
    const re = /(-?)\^"([^"]*)"?|(-?)\^(\S+)|(-?)"([^"]*)"?|(\S+)/g;
    let m;
    while ((m = re.exec(text)) !== null) {
        if (m[2] !== undefined && !m[1]) terms.push(escapeRe(m[2]));
        else if (m[4] !== undefined && !m[3]) terms.push(escapeRe(m[4]));
        else if (m[6] !== undefined && !m[5]) terms.push(escapeRe(m[6]));
        else if (m[7] !== undefined) {
            const word = m[7];
            if (word.startsWith('-') || /^(or|and|not)$/i.test(word)) continue;
            const clean = word.replace(/[^\p{L}\p{N}_@.#-]/gu, '');
            if (clean.length < 2) continue;
            const stem = mode === 'fuzzy' ? clean : clean.replace(/(ies|es|s|ing|ed)$/i, '');
            terms.push(`${escapeRe(stem.length >= 3 ? stem : clean)}[\\p{L}\\p{N}_]*`);
        }
    }
    const usable = terms.filter(t => t.length > 0);
    if (!usable.length) return null;
    return new RegExp(`(${usable.join('|')})`, 'giu');
}

/**
 * Wraps matches of {@code pattern} inside text nodes of {@code root} in <mark> (never touches markup), with
 * {@code className} when given.
 */
function highlight(root, pattern, className = '') {
    if (!root || !pattern) return;
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
        // a highlight the user made is no search hit: the words it holds are still marked inside it; a formula's
        // letters are no words (a mark inside MathML would break the drawing)
        acceptNode: node => node.parentElement && node.parentElement.closest('mark:not(.hl), .math, .code-bar')
            ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT,
    });
    const nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    for (const node of nodes) {
        const text = node.nodeValue;
        pattern.lastIndex = 0;
        if (!pattern.test(text)) continue;
        pattern.lastIndex = 0;
        const frag = document.createDocumentFragment();
        let last = 0;
        let m;
        while ((m = pattern.exec(text)) !== null) {
            if (m[0].length === 0) {
                pattern.lastIndex++;
                continue;
            }
            frag.append(text.slice(last, m.index));
            const mark = document.createElement('mark');
            if (className) mark.className = className;
            mark.textContent = m[0];
            frag.append(mark);
            last = m.index + m[0].length;
        }
        frag.append(text.slice(last));
        node.replaceWith(frag);
    }
}

/** Where an answer names the file a code block holds, in the line right above it. */
const CODE_HEADS = /^(?:PRE|P|H[1-6]|UL|OL|TABLE|BLOCKQUOTE|DIV|HR|DETAILS)$/;

/**
 * The words just above a code block, where an answer names the file it holds: the paragraph or heading right before
 * it, or in a list item the words before it (after any block before it). {@code named}: the parts in `code` or bold.
 */
function codeContext(pre) {
    let holder = pre.previousElementSibling;
    if (!holder || !/^(?:P|H[1-6])$/.test(holder.tagName)) {
        const range = document.createRange();
        let node = pre.previousSibling;
        while (node && !(node.nodeType === Node.ELEMENT_NODE && CODE_HEADS.test(node.tagName))) {
            node = node.previousSibling;
        }
        if (node) range.setStartAfter(node);
        else range.setStart(pre.parentNode, 0);
        range.setEndBefore(pre);
        holder = document.createElement('div');
        holder.append(range.cloneContents());
    }
    const named = [...holder.querySelectorAll('code, strong, b')].map(e => e.textContent);
    return { before: holder.textContent, named };
}

/** Copies a code block (without its last line break: pasted into a terminal, it would run at once) and says so. */
async function copyBlock(button, code, said) {
    try {
        await navigator.clipboard.writeText(code.textContent.replace(/\n$/, ''));
    } catch {
        return toast('The browser didn’t allow copying: select the code and copy it instead', 'error');
    }
    toast(said);
    button.textContent = 'Copied';
    button.classList.add('copied');
    clearTimeout(button.copiedTimer);
    button.copiedTimer = setTimeout(() => {
        button.textContent = 'Copy';
        button.classList.remove('copied');
    }, 1500);
}

/**
 * Heads every code block inside root with its bar: the language, Copy, and Save, which hands the browser the block as a
 * file named as the answer names it (nothing is sent anywhere). The bar stays at the top of the view while its block
 * scrolls by (styles.css), so Copy is at hand at the end of a long block too.
 */
function addCodeBars(root) {
    root.querySelectorAll('pre').forEach(pre => {
        if (pre.querySelector(':scope > .code-bar')) return;
        const code = pre.querySelector('code') ?? pre;
        const tex = pre.classList.contains('tex');
        const label = code.className.match(/language-(\S+)/)?.[1] ?? '';
        const language = codeLanguage(label);
        const lines = code.textContent.replace(/\n$/, '').split('\n').length;
        const file = tex ? '' : codeFileName({ label, code: code.textContent, ...codeContext(pre) });
        pre.prepend(fragment(codeBarHtml({ language, lines, file, tex })).firstElementChild);
        const bar = pre.firstElementChild;
        bar.querySelector('[data-code-copy]').addEventListener('click', e => copyBlock(e.currentTarget, code,
            tex ? 'Formula copied' : copiedCode(language, lines)));
        bar.querySelector('[data-code-save]')?.addEventListener('click', () => {
            downloadFile(file, codeFileText(code.textContent, language), 'text/plain;charset=utf-8');
            toast(`Saving ${file} to your downloads`);
        });
    });
}

/**
 * Textareas normalise line endings to LF. When the original text used CRLF consistently, give the edited text CRLF
 * again so a partial edit doesn't silently rewrite every line ending of a verbatim backup.
 */
function restoreLineEndings(original, edited) {
    const text = original ?? '';
    const crlf = (text.match(/\r\n/g) || []).length;
    const lf = (text.match(/\n/g) || []).length;
    if (crlf > 0 && crlf === lf) {
        return edited.replace(/\r?\n/g, '\r\n');
    }
    return edited;
}

/** The one icon the UI draws: the filled folder of the reference screenshot's notes list (decorative). */
const ICONS = {
    folder: '<svg class="icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path fill="currentColor" '
        + 'd="M3.5 5.5A1.5 1.5 0 0 1 5 4h4.4c.5 0 .9.2 1.2.6L11.8 6H19a1.5 1.5 0 0 1 1.5 1.5v10A1.5 1.5 0 0 1 19 19H5a1.5 1.5 0 0 1-1.5-1.5Z"/>'
        + '<path fill="#fff" fill-opacity=".22" d="M3.5 8.5h17V10h-17Z"/></svg>',
    star: '<svg class="icon star-icon" viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">'
        + '<path d="M12 2.5l2.85 6.1 6.65.7-4.9 4.6 1.4 6.6L12 17.2l-6 3.3 1.4-6.6-4.9-4.6 6.65-.7z"/></svg>',
    search: '<svg class="icon search-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<circle cx="10.5" cy="10.5" r="6.25" fill="none" stroke="currentColor" stroke-width="2.4"/>'
        + '<path d="M15.2 15.2l5 5" stroke="currentColor" stroke-width="2.6" stroke-linecap="round"/></svg>',
    code: '<svg class="icon code-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M8.5 6.5 3 12l5.5 5.5M15.5 6.5 21 12l-5.5 5.5" fill="none" stroke="currentColor" stroke-width="2.6" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // keys and passwords: a key
    key: '<svg class="icon key-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<circle cx="8" cy="15.5" r="4.3" fill="none" stroke="currentColor" stroke-width="2.4"/>'
        + '<path d="M11.2 12.3 19.5 4M16 7.5l2.6 2.6M13.7 9.8l2 2" fill="none" stroke="currentColor" stroke-width="2.4" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // prompt templates: curly braces, as in their {{fields}}
    template: '<svg class="icon template-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M9 4C7 4 6.5 5 6.5 7v2.2c0 1.3-.7 2.3-2.5 2.8 1.8.5 2.5 1.5 2.5 2.8V17c0 2 .5 3 2.5 3M15 4c2 0 2.5 1 '
        + '2.5 3v2.2c0 1.3.7 2.3 2.5 2.8-1.8.5-2.5 1.5-2.5 2.8V17c0 2-.5 3-2.5 3" fill="none" stroke="currentColor" '
        + 'stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // highlights: a highlighter pen over the line it marked
    highlight: '<svg class="icon highlight-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M14.6 3.6 19.4 8.4 11 16.8H6.2V12z" fill="none" stroke="currentColor" stroke-width="2.2" '
        + 'stroke-linejoin="round"/><path d="M3.5 20.5h17" stroke="currentColor" stroke-width="2.6" '
        + 'stroke-linecap="round"/></svg>',
    // what's inside a chat: a picture (a frame with a hill and the sun), a video (a frame with a play mark), audio
    image: '<svg class="icon image-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<rect x="3.5" y="5" width="17" height="14" rx="2.5" fill="none" stroke="currentColor" stroke-width="2.2"/>'
        + '<path d="M6.5 16.2l3.8-4.3 2.9 2.9 1.9-1.9 2.6 3.3" fill="none" stroke="currentColor" stroke-width="2" '
        + 'stroke-linecap="round" stroke-linejoin="round"/><circle cx="15.6" cy="9.4" r="1.6" fill="currentColor"/></svg>',
    video: '<svg class="icon video-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<rect x="3" y="5.5" width="18" height="13" rx="2.5" fill="none" stroke="currentColor" stroke-width="2.2"/>'
        + '<path d="M10.2 9.1v5.8l4.9-2.9z" fill="currentColor"/></svg>',
    audio: '<svg class="icon audio-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M4.5 10.5v3M8.25 7.5v9M12 4.5v15M15.75 8v8M19.5 10.5v3" fill="none" stroke="currentColor" '
        + 'stroke-width="2.4" stroke-linecap="round"/></svg>',
    // Recently deleted: a bin
    trash: '<svg class="icon trash-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M4 6.5h16M9.5 6.5V4.5h5v2M6.5 6.5l1 13h9l1-13M10 10.5v5.5M14 10.5v5.5" fill="none" '
        + 'stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // Your year: a year's columns, rising
    year: '<svg class="icon year-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M5 20v-5M10 20V9.5M15 20v-7M20 20V4.5" fill="none" stroke="currentColor" stroke-width="2.8" '
        + 'stroke-linecap="round"/></svg>',
    // the popup's full-screen toggle: corners pointing out, then in
    conversation: '<svg class="icon conv-icon" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true">'
        + '<path fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" '
        + 'd="M4.5 5.5h15v10h-8l-4.5 3.5v-3.5h-2.5Z"/></svg>',
    expand: '<svg class="icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M4 9V4h5M15 4h5v5'
        + 'M20 15v5h-5M9 20H4v-5" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" '
        + 'stroke-linejoin="round"/></svg>',
    shrink: '<svg class="icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M9 4v5H4M20 9h-5V4'
        + 'M15 20v-5h5M4 15h5v5" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" '
        + 'stroke-linejoin="round"/></svg>',
    // the popup's Back: to the chat, the conversation or the note it came from
    back: '<svg class="icon back-icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">'
        + '<path d="M15 5.5 8.5 12l6.5 6.5" fill="none" stroke="currentColor" stroke-width="2.4" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // a starred chat's Move up and Move down, in the Starred list
    up: '<svg class="icon order-icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">'
        + '<path d="M5.5 15 12 8.5l6.5 6.5" fill="none" stroke="currentColor" stroke-width="2.4" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    down: '<svg class="icon order-icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">'
        + '<path d="M5.5 9 12 15.5 18.5 9" fill="none" stroke="currentColor" stroke-width="2.4" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // reading an answer aloud: play, pause, and a sentence back or on
    play: '<svg class="icon play-icon" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true">'
        + '<path d="M7.5 5v14l11-7z" fill="currentColor"/></svg>',
    pause: '<svg class="icon pause-icon" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true">'
        + '<path d="M7 5h3.5v14H7zM13.5 5H17v14h-3.5z" fill="currentColor"/></svg>',
    previous: '<svg class="icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">'
        + '<path d="M6.5 6v12M18 6.5 10 12l8 5.5z" fill="currentColor" stroke="currentColor" stroke-width="2" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    next: '<svg class="icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">'
        + '<path d="M17.5 6v12M6 6.5l8 5.5-8 5.5z" fill="currentColor" stroke="currentColor" stroke-width="2" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // the dark theme's switch: a crescent moon (filled while the dark theme is on)
    moon: '<svg class="icon moon-icon" viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">'
        + '<path d="M20 14.5A8 8 0 1 1 9.5 4a7.5 7.5 0 0 0 10.5 10.5Z" fill="none" stroke="currentColor" '
        + 'stroke-width="2.2" stroke-linejoin="round"/></svg>',
    // an answer read on one page that folds away: pointing down while it is open, to the right while folded
    fold: '<svg class="icon fold-icon" viewBox="0 0 24 24" width="14" height="14" aria-hidden="true">'
        + '<path d="m6 9 6 6 6-6" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" '
        + 'stroke-linejoin="round"/></svg>',
    // a chapter of a conversation: a flag where a new topic starts
    flag: '<svg class="icon flag-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M5 21V4h11.5l-2.25 4.25L16.5 12.5H5" fill="none" stroke="currentColor" stroke-width="2.2" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // a reminder: the day to come back to a chat
    bell: '<svg class="icon bell-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 2h-15zM10 21.5h4" fill="none" stroke="currentColor" '
        + 'stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // Continue reading: a bookmark where you stopped
    bookmark: '<svg class="icon bookmark-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M6.5 3.5h11v17L12 16.5l-5.5 4z" fill="none" stroke="currentColor" stroke-width="2.2" '
        + 'stroke-linejoin="round"/></svg>',
    // a suggestion from an AI tool: a light bulb
    idea: '<svg class="icon idea-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M9.5 18h5M10.5 21.5h3M12 2.5a6.5 6.5 0 0 0-3.8 11.8c.5.4.8 1 .8 1.6v.6h6v-.6c0-.6.3-1.2.8-1.6A6.5 '
        + '6.5 0 0 0 12 2.5z" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" '
        + 'stroke-linejoin="round"/></svg>',
    // a workspace archived (a box with its lid) and put back (an arrow turning back)
    archive: '<svg class="icon archive-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<rect x="3.5" y="4.5" width="17" height="4.5" rx="1.2" fill="none" stroke="currentColor" stroke-width="2"/>'
        + '<path d="M5.5 9v9.5a1.5 1.5 0 0 0 1.5 1.5h10a1.5 1.5 0 0 0 1.5-1.5V9M10 13h4" fill="none" '
        + 'stroke="currentColor" stroke-width="2" stroke-linecap="round"/></svg>',
    restore: '<svg class="icon restore-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M4.5 12a7.5 7.5 0 1 0 2.2-5.3M4.5 4.5v4h4" fill="none" stroke="currentColor" stroke-width="2.2" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // a workspace hidden from AI tools (an eye struck through), and one they read again (the eye open)
    aiHidden: '<svg class="icon ai-hidden-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M3 12s3.4-6 9-6 9 6 9 6-3.4 6-9 6-9-6-9-6Z" fill="none" stroke="currentColor" stroke-width="2" '
        + 'stroke-linejoin="round"/><circle cx="12" cy="12" r="2.6" fill="none" stroke="currentColor" '
        + 'stroke-width="2"/><path d="M4.5 19.5 19.5 4.5" stroke="currentColor" stroke-width="2.2" '
        + 'stroke-linecap="round"/></svg>',
    aiShown: '<svg class="icon ai-shown-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M3 12s3.4-6 9-6 9 6 9 6-3.4 6-9 6-9-6-9-6Z" fill="none" stroke="currentColor" stroke-width="2" '
        + 'stroke-linejoin="round"/><circle cx="12" cy="12" r="2.6" fill="none" stroke="currentColor" '
        + 'stroke-width="2"/></svg>',
    // a conversation pinned for AI tools, to pick in a new session (a push pin)
    pinned: '<svg class="icon pinned-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M8.5 3.5h7l-1.2 5.6 3.7 3.4v1.8H6v-1.8l3.7-3.4-1.2-5.6Z" fill="none" stroke="currentColor" '
        + 'stroke-width="2" stroke-linejoin="round"/><path d="M12 14.3v6.2" stroke="currentColor" '
        + 'stroke-width="2.2" stroke-linecap="round"/></svg>',
    // a conversation pinned to the top of the sidebar: an arrow up to a bar
    top: '<svg class="icon top-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<path d="M5 4.5h14" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"/>'
        + '<path d="M12 20V9.5M7 14l5-5 5 5" fill="none" stroke="currentColor" stroke-width="2.4" '
        + 'stroke-linecap="round" stroke-linejoin="round"/></svg>',
    // the checklists of the answers: a box ticked off, then two lines of a list
    checklist: '<svg class="icon checklist-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true">'
        + '<rect x="3" y="4" width="7" height="7" rx="1.5" fill="none" stroke="currentColor" stroke-width="2"/>'
        + '<path d="M4.8 7.6l1.5 1.5 2.6-3" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" '
        + 'stroke-linejoin="round"/><path d="M13.5 7.5H21M4 16.5h3M10.5 16.5H21" fill="none" stroke="currentColor" '
        + 'stroke-width="2.2" stroke-linecap="round"/></svg>',
    // the sidebar's button: a window with its side panel
    sidebar: '<svg class="icon sidebar-icon" viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">'
        + '<rect x="3.5" y="4.5" width="17" height="15" rx="2.5" fill="none" stroke="currentColor" stroke-width="2"/>'
        + '<path d="M9.5 4.5v15" fill="none" stroke="currentColor" stroke-width="2"/></svg>',
};

/** How the code library names languages (the server keeps one lower-case id per language). */
const LANGUAGE_NAMES = {
    text: 'Plain text', shell: 'Shell', powershell: 'PowerShell', batch: 'Batch', javascript: 'JavaScript',
    typescript: 'TypeScript', python: 'Python', java: 'Java', kotlin: 'Kotlin', scala: 'Scala', groovy: 'Groovy',
    csharp: 'C#', cpp: 'C++', c: 'C', go: 'Go', rust: 'Rust', ruby: 'Ruby', php: 'PHP', swift: 'Swift', dart: 'Dart',
    sql: 'SQL', json: 'JSON', yaml: 'YAML', toml: 'TOML', ini: 'INI', xml: 'XML', html: 'HTML', css: 'CSS',
    scss: 'SCSS', markdown: 'Markdown', diff: 'Diff', dockerfile: 'Dockerfile', makefile: 'Makefile',
    terraform: 'Terraform', hcl: 'HCL', graphql: 'GraphQL', properties: 'Properties', regex: 'Regex',
};

function languageName(id) {
    if (!id) return LANGUAGE_NAMES.text;
    return Object.hasOwn(LANGUAGE_NAMES, id) ? LANGUAGE_NAMES[id] : id.charAt(0).toUpperCase() + id.slice(1);
}

/** Fence labels that name the same language as a more common one: CodeBlocks.ALIASES on the server, kept the same. */
const CODE_ALIASES = Object.freeze({
    py: 'python', py3: 'python', python3: 'python',
    sh: 'shell', bash: 'shell', zsh: 'shell', console: 'shell', shellscript: 'shell', 'shell-session': 'shell',
    shellsession: 'shell', terminal: 'shell',
    ps1: 'powershell', pwsh: 'powershell',
    js: 'javascript', jsx: 'javascript', mjs: 'javascript', cjs: 'javascript', node: 'javascript', nodejs: 'javascript',
    ts: 'typescript', tsx: 'typescript',
    yml: 'yaml',
    'c++': 'cpp', cxx: 'cpp', cc: 'cpp', hpp: 'cpp',
    'c#': 'csharp', cs: 'csharp',
    golang: 'go', rs: 'rust', kt: 'kotlin', kts: 'kotlin',
    rb: 'ruby', md: 'markdown', patch: 'diff', docker: 'dockerfile',
    psql: 'sql', postgresql: 'sql', postgres: 'sql', pgsql: 'sql', plpgsql: 'sql', mysql: 'sql', sqlite: 'sql',
    tsql: 'sql', plsql: 'sql',
    jsonc: 'json', json5: 'json', htm: 'html', xhtml: 'html',
    bat: 'batch', cmd: 'batch', make: 'makefile', mk: 'makefile',
    tf: 'terraform',
    txt: 'text', plaintext: 'text', plain: 'text', none: 'text', nohighlight: 'text', output: 'text', log: 'text',
});

/** The first word of a fence label as the code library reads it: no other signs, no leading dots, lower case. */
function codeLabelWord(label) {
    return String(label ?? '').trim().split(/\s+/)[0].replace(/[^\w+#.-]/g, '').replace(/^\.+/, '').toLowerCase()
        .slice(0, 40);
}

/** A code block's language from its fence label, as the code library names it (CodeBlocks.language on the server). */
function codeLanguage(label) {
    const word = codeLabelWord(label);
    if (!word) return 'text';
    return Object.hasOwn(CODE_ALIASES, word) ? CODE_ALIASES[word] : word;
}

/** The extensions of a language's files; the first names a file the answer gives no name. */
const CODE_FILES = Object.freeze({
    python: ['py', 'pyw', 'pyi'], shell: ['sh'], powershell: ['ps1', 'psm1', 'psd1'], batch: ['bat', 'cmd'],
    javascript: ['js', 'mjs', 'cjs', 'jsx'], typescript: ['ts', 'tsx', 'mts', 'cts'], java: ['java'],
    kotlin: ['kt', 'kts'], scala: ['scala', 'sc'], groovy: ['groovy', 'gradle'], csharp: ['cs', 'csx'],
    cpp: ['cpp', 'cc', 'cxx', 'hpp', 'h'], c: ['c', 'h'], go: ['go'], rust: ['rs'], ruby: ['rb'], php: ['php'],
    swift: ['swift'], dart: ['dart'], sql: ['sql'], json: ['json', 'jsonc', 'json5'], yaml: ['yaml', 'yml'],
    toml: ['toml'], ini: ['ini', 'cfg', 'conf'], xml: ['xml', 'xsd', 'xsl', 'svg', 'csproj'], html: ['html', 'htm'],
    css: ['css'], scss: ['scss'], sass: ['sass'], less: ['less'], markdown: ['md', 'markdown'], diff: ['diff', 'patch'],
    terraform: ['tf', 'tfvars'], hcl: ['hcl'], graphql: ['graphql', 'gql'], properties: ['properties'], lua: ['lua'],
    r: ['r'], perl: ['pl', 'pm'], haskell: ['hs'], elixir: ['ex', 'exs'], erlang: ['erl'], clojure: ['clj', 'cljs'],
    julia: ['jl'], zig: ['zig'], vue: ['vue'], svelte: ['svelte'], solidity: ['sol'], proto: ['proto'],
    protobuf: ['proto'], csv: ['csv'], latex: ['tex'], tex: ['tex'], vim: ['vim'], nginx: ['conf'], makefile: ['mk'],
    text: ['txt', 'log'],
});

/** Files known by a name, without an extension. */
const CODE_FILE_NAMES = new RegExp('^(?:Dockerfile|Containerfile|Makefile|Jenkinsfile|Procfile|Gemfile|Rakefile|'
    + 'Vagrantfile|Caddyfile|Justfile)$');

/** A file named on a code block's first line in a comment: "// src/app.js", "# file: deploy.sh", "<!-- a.html -->". */
const CODE_COMMENT_NAME = /^(?:\/\/|#|--|;|%|\/\*|<!--)\s*(?:file(?:\s*name)?\s*:\s*)?(\S+?)\s*(?:\*\/|-->)?$/i;

/** The file name in a word of an answer ("src/app/main.py" gives "main.py"), or null when it is none. */
function codeFileToken(text) {
    const token = String(text ?? '').trim().replace(/:$/, '');
    if (!token || token.length > 120 || /[\s"'<>|?*@]|:\/\//.test(token)) return null;
    const name = token.split(/[/\\]/).pop();
    if (!/^\.?[\w-]+(?:\.[\w-]+)*$/.test(name)) return null;
    const ext = /\.([A-Za-z0-9]{1,10})$/.exec(name)?.[1];
    if (ext) return /^\d+$/.test(ext) ? null : name; // "v1.2.3" is a version
    return CODE_FILE_NAMES.test(name) ? name : null;
}

/** Whether a file of that name can hold code in that language; a block without a known language takes any name. */
function codeFileFits(name, language) {
    if (language === 'dockerfile') return /^(?:Dockerfile|Containerfile)/i.test(name);
    if (language === 'makefile') return /^Makefile/i.test(name) || /\.mk$/i.test(name);
    const list = Object.hasOwn(CODE_FILES, language) ? CODE_FILES[language] : null;
    if (!list || language === 'text') return true;
    const ext = /\.([A-Za-z0-9]+)$/.exec(name)?.[1].toLowerCase();
    return Boolean(ext) && list.includes(ext);
}

/**
 * The name a code block is saved under: the file the code names on its first line, else the first one the answer
 * names in `code` or bold just above it ({@code named}), else the line above when it is a name alone ({@code before}),
 * of the block's language; else "code" and the extension of its language (the fence label's own when it is one).
 */
function codeFileName({ label = '', code = '', before = '', named = [] } = {}) {
    const language = codeLanguage(label);
    const comment = CODE_COMMENT_NAME.exec(String(code ?? '').split('\n', 1)[0].trim())?.[1];
    for (const candidate of [comment, ...named, before]) {
        const name = codeFileToken(candidate);
        if (name && codeFileFits(name, language)) return name;
    }
    if (language === 'dockerfile') return 'Dockerfile';
    if (language === 'makefile') return 'Makefile';
    const list = Object.hasOwn(CODE_FILES, language) ? CODE_FILES[language] : [];
    const word = codeLabelWord(label);
    return `code.${list.includes(word) ? word : list[0] ?? 'txt'}`;
}

/** The text of a saved code block: it ends with a line break; a batch file gets Windows line breaks, as cmd wants. */
function codeFileText(text, language) {
    const code = String(text ?? '');
    if (!code) return '';
    const ended = code.endsWith('\n') ? code : `${code}\n`;
    return language === 'batch' ? ended.replace(/\r?\n/g, '\r\n') : ended;
}

/**
 * A code block's bar: its language, then Copy and Save, named for a screen reader with what they take. A formula shown
 * as written (pre.tex) is copied, not saved.
 */
function codeBarHtml({ language, lines, file = '', tex = false }) {
    const name = tex ? 'TeX' : language === 'text' ? 'Code' : languageName(language);
    const what = tex ? 'the formula as TeX' : language === 'text' ? 'the code' : `the ${languageName(language)} code`;
    const copy = tex ? `Copy ${what}` : `Copy ${what}, ${plural(lines, 'line')}`;
    const save = tex ? '' : `<button type="button" class="code-btn" data-code-save aria-label="${
        escapeHtml(`Save ${what} as ${file}`)}" title="${escapeHtml(`Save as ${file}`)}">Save</button>`;
    return `<div class="code-bar"><span class="code-lang" aria-hidden="true">${escapeHtml(name)
        }</span><button type="button" class="code-btn" data-code-copy aria-label="${escapeHtml(copy)
        }">Copy</button>${save}</div>`;
}

/** What Copy says it did: "Copied 12 lines of Python". */
function copiedCode(language, lines) {
    return `Copied ${plural(lines, 'line')} of ${language === 'text' ? 'code' : languageName(language)}`;
}

/** What a chat can hold besides its words: the "Contains" filter and the line on each card, in this order. */
const CONTENT_KINDS = ['code', 'image', 'video', 'audio', 'highlight'];
const CONTENT_LABELS = { code: 'Code', image: 'Images', video: 'Video', audio: 'Audio', highlight: 'Highlights' };
/** The kinds in a sentence: "with code + images", "containing video". */
const CONTENT_WORDS = { code: 'code', image: 'images', video: 'video', audio: 'audio', highlight: 'highlights' };

/**
 * The line at the foot of a chat's card: what's inside it, one item per kind it holds ("3 code blocks · Python, SQL",
 * "2 images", "1 audio clip", "1 highlight"). Empty when it holds none, or when the list didn't say.
 */
function insideItems(contents) {
    if (!contents) return [];
    const items = [];
    if (contents.codeBlocks > 0) {
        const languages = (contents.languages ?? []).map(languageName);
        items.push({ kind: 'code',
            text: plural(contents.codeBlocks, 'code block') + (languages.length ? ` · ${languages.join(', ')}` : '') });
    }
    if (contents.images > 0) items.push({ kind: 'image', text: plural(contents.images, 'image') });
    if (contents.videos > 0) items.push({ kind: 'video', text: plural(contents.videos, 'video') });
    if (contents.audio > 0) items.push({ kind: 'audio', text: plural(contents.audio, 'audio clip') });
    if (contents.highlights > 0) items.push({ kind: 'highlight', text: plural(contents.highlights, 'highlight') });
    return items;
}

/**
 * The "Contains" chips: the kinds some chat here holds, with how many chats hold them, plus any picked kind (so it can
 * be unpicked even where no chat holds it).
 */
function containsChoices(counts, picked) {
    return CONTENT_KINDS.filter(kind => (counts?.[kind] ?? 0) > 0 || picked.includes(kind))
        .map(kind => ({ kind, label: CONTENT_LABELS[kind], count: counts?.[kind] ?? 0, on: picked.includes(kind) }));
}

/** Picks or unpicks one kind; the list stays in the filters' order, each kind once. */
function toggleContains(picked, kind) {
    const next = picked.includes(kind) ? picked.filter(k => k !== kind) : [...picked, kind];
    return CONTENT_KINDS.filter(k => next.includes(k));
}

/** The kinds named in the address ("contains=image,code"): known ones only, in the filters' order. */
function parseContains(text) {
    const words = String(text ?? '').split(',').map(w => w.trim().toLowerCase());
    return CONTENT_KINDS.filter(kind => words.includes(kind));
}

/** A stored image, video or audio clip in Markdown (markdown.js IMAGE with an ATTACHMENT_URL); group 2 or 3: the address. */
const PROMPT_MEDIA = /!\[((?:[^[\]\n]|\[[^[\]\n]*\])*)\]\(\s*(?:<[ \t]*(\/api\/attachments\/[0-9a-f]{64}(?:\/[\w.-]+)?)[ \t]*>|(\/api\/attachments\/[0-9a-f]{64}(?:\/[\w.-]+)?))(?:\s+(?:"[^"\n]*"|'[^'\n]*'))?\s*\)/gi;
/** The same, cut short by the list's preview, which then ends in "…". */
const PROMPT_MEDIA_CUT = /!\[((?:[^[\]\n]|\[[^[\]\n]*\])*)\]\(\s*<?[ \t]*(\/[\w./-]*)…$/i;
const MEDIA_NAMES = { image: 'image', video: 'video', audio: 'audio clip' };

/** What markdown.js shows a stored file as: a video or audio clip by its name's extension, else a picture. */
function mediaKind(url) {
    if (/\.(?:mp4|m4v|webm|mov|ogv|mkv)$/i.test(url)) return 'video';
    if (/\.(?:mp3|m4a|aac|ogg|oga|wav|weba|flac|opus)$/i.test(url)) return 'audio';
    return 'image';
}

function mediaMark(words, url) {
    const kind = mediaKind(url);
    return `<span class="prompt-media">${ICONS[kind]}${escapeHtml(words.trim() || MEDIA_NAMES[kind])}</span>`;
}

/**
 * A chat's question on its card: its text, with each stored image, video or audio clip as a small mark with its words
 * (else what it is) instead of a long address; the line at the foot of the card counts them.
 */
function promptPreviewHtml(text) {
    const source = String(text ?? '');
    let html = '';
    let last = 0;
    for (const m of source.matchAll(PROMPT_MEDIA)) {
        html += escapeHtml(source.slice(last, m.index)) + mediaMark(m[1], m[2] ?? m[3]);
        last = m.index + m[0].length;
    }
    const rest = source.slice(last);
    const cut = PROMPT_MEDIA_CUT.exec(rest);
    const address = cut?.[2].toLowerCase() ?? '';
    if (cut && (address.startsWith('/api/attachments/') || '/api/attachments/'.startsWith(address))) {
        return `${html}${escapeHtml(rest.slice(0, cut.index))}${mediaMark(cut[1], cut[2])}…`;
    }
    return html + escapeHtml(rest);
}

/** The result line of the code library, e.g. "3 Python blocks in shop matching “docker” · 12 ms". */
function codeStats({ total, q = '', language = '', workspace = '', tookMs, pending = 0 }) {
    const what = language ? `${total} ${languageName(language)} ${total === 1 ? 'block' : 'blocks'}`
        : plural(total, 'code block');
    const parts = [what + (workspace ? ` in ${workspace}` : '') + (q.trim() ? ` matching “${q.trim()}”` : ''),
        `${tookMs} ms`];
    if (pending > 0) parts.push(`still reading ${plural(pending, 'older answer')}`);
    return parts.join(' · ');
}

/** What a search for {@code q} marks in the code: each word or "phrase", as typed, ignoring case. */
function codePattern(q) {
    const terms = [];
    const re = /"([^"]*)"|(\S+)/g;
    let m;
    while ((m = re.exec(q ?? '')) !== null) {
        const term = m[1] ?? m[2];
        if (term.trim()) terms.push(term.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
    }
    return terms.length ? new RegExp(`(${terms.join('|')})`, 'gi') : null;
}

// ===================================================================================== REST client

class ApiError extends Error {
    constructor(message, status) {
        super(message);
        this.status = status;
    }
}

const UNREACHABLE = "Can't reach PromptBackup. Check that the PromptBackup service is running, then try again.";

/** Messages for errors that arrive without one (a proxy, the web server itself, or a crash before the app answered). */
const STATUS_MESSAGES = {
    400: 'PromptBackup could not accept this request; it may be too long. Shorten it and try again.',
    403: 'PromptBackup refused this request. Open PromptBackup from this computer (http://localhost) and try again.',
    404: "That item doesn't exist any more; it may have been deleted. Refresh the page.",
    413: 'This is too large for PromptBackup to accept.',
    500: "PromptBackup ran into an unexpected problem and could not finish this. Try again; if it keeps happening, the app's log has the details.",
    502: UNREACHABLE,
    503: "PromptBackup's database is not reachable right now. Try again in a moment.",
    504: UNREACHABLE,
};

/** The server's own message when it sent one, else a plain sentence for the status. */
function problemMessage(data, status) {
    const own = data && typeof data === 'object' ? data.detail || data.title : null;
    return own || STATUS_MESSAGES[status] || `PromptBackup could not finish this (error ${status}). Try again.`;
}

async function request(method, url, body) {
    const isFile = typeof Blob !== 'undefined' && body instanceof Blob; // sent as its bytes, not as JSON
    let res;
    try {
        res = await fetch(url, {
            method,
            headers: body === undefined ? { Accept: 'application/json' }
                : { 'Content-Type': isFile ? 'application/octet-stream' : 'application/json', Accept: 'application/json' },
            body: body === undefined || isFile ? body : JSON.stringify(body),
        });
    } catch (e) {
        throw new ApiError(UNREACHABLE, 0);
    }
    if (res.status === 204) {
        return null;
    }
    const data = await res.json().catch(() => null);
    if (!res.ok) {
        throw new ApiError(problemMessage(data, res.status), res.status);
    }
    return data;
}

function query(params) {
    const qs = new URLSearchParams();
    for (const [key, value] of Object.entries(params)) {
        if (value === undefined || value === null || value === '') continue;
        if (Array.isArray(value)) {
            value.forEach(v => qs.append(key, v));
        } else {
            qs.append(key, value);
        }
    }
    return qs.toString();
}

const api = {
    workspaces: () => request('GET', '/api/workspaces'),
    orderWorkspaces: order => request('PUT', '/api/workspaces/order', { order }),
    workspacesAZ: () => request('DELETE', '/api/workspaces/order'),
    createWorkspace: body => request('POST', '/api/workspaces', body),
    updateWorkspace: (id, body) => request('PUT', `/api/workspaces/${id}`, body),
    archiveWorkspace: id => request('PUT', `/api/workspaces/${id}/archive`),
    tagChats: body => request('POST', '/api/prompts/tags', body),
    tagSummary: (ids, wholeThread = false) => request('POST', '/api/prompts/tags/summary', { ids, wholeThread }),
    tagList: () => request('GET', '/api/tags'),
    renameTag: (from, to) => request('POST', '/api/tags/rename', { from, to }),
    deleteTag: tag => request('POST', '/api/tags/delete', { tag }),
    restoreWorkspace: id => request('DELETE', `/api/workspaces/${id}/archive`),
    hideWorkspaceFromAi: id => request('PUT', `/api/workspaces/${id}/ai-hidden`),
    showWorkspaceToAi: id => request('DELETE', `/api/workspaces/${id}/ai-hidden`),
    hideChatFromAi: id => request('PUT', `/api/prompts/${id}/ai-hidden`),
    showChatToAi: id => request('DELETE', `/api/prompts/${id}/ai-hidden`),
    pinChatForAi: id => request('PUT', `/api/prompts/${id}/ai-pinned`),
    unpinChatForAi: id => request('DELETE', `/api/prompts/${id}/ai-pinned`),
    pinChat: id => request('PUT', `/api/prompts/${id}/pinned`),
    unpinChat: id => request('DELETE', `/api/prompts/${id}/pinned`),
    pinnedConversations: () => request('GET', '/api/conversations/pinned'),
    orderPinned: order => request('PUT', '/api/conversations/pinned/order', { order }),
    newestPinFirst: () => request('DELETE', '/api/conversations/pinned/order'),
    setWorkspaceColor: (id, color) => request('PUT', `/api/workspaces/${id}/color`, { color }),
    clearWorkspaceColor: id => request('DELETE', `/api/workspaces/${id}/color`),
    deleteWorkspace: id => request('DELETE', `/api/workspaces/${id}`),

    searchPrompts: params => request('GET', `/api/prompts/search?${query(params)}`),
    matchingPrompts: params => request('GET', `/api/prompts/search/ids?${query(params)}`),
    promptFacets: workspaceId => request('GET', `/api/prompts/facets?${query({ workspaceId })}`),
    promptCalendar: params => request('GET', `/api/prompts/calendar?${query(params)}`),
    recap: params => request('GET', `/api/recap?${query(params)}`),
    getPrompt: id => request('GET', `/api/prompts/${id}`),
    relatedPrompts: id => request('GET', `/api/prompts/${id}/related?limit=5`),
    promptThread: id => request('GET', `/api/prompts/${id}/thread`),
    findInThread: (id, q) => request('GET', `/api/prompts/${id}/thread/find?${query({ q })}`),
    conversationPart: (id, params) => request('GET', `/api/prompts/${id}/conversation?${query(params)}`),
    conversationOutline: id => request('GET', `/api/prompts/${id}/conversation/outline`),
    conversationSize: id => request('GET', `/api/prompts/${id}/conversation/size`),
    suggestChapters: id => request('GET', `/api/prompts/${id}/conversation/chapters/suggested`),
    renameConversation: (id, title) => request('PUT', `/api/prompts/${id}/conversation-title`, { title }),
    nameChapter: (id, title) => request('PUT', `/api/prompts/${id}/chapter`, { title }),
    removeChapter: id => request('DELETE', `/api/prompts/${id}/chapter`),
    nameQuestion: (id, title) => request('PUT', `/api/prompts/${id}/question-name`, { title }),
    setAside: id => request('PUT', `/api/prompts/${id}/aside`),
    bringBack: id => request('DELETE', `/api/prompts/${id}/aside`),
    sameQuestion: id => request('GET', `/api/prompts/${id}/answers`),
    createPrompt: body => request('POST', '/api/prompts', body),
    updatePrompt: (id, body) => request('PUT', `/api/prompts/${id}`, body),
    deletePrompt: id => request('DELETE', `/api/prompts/${id}`),
    bulkDeletePrompts: ids => request('POST', '/api/prompts/bulk-delete', { ids }),
    movePrompts: (ids, target) => request('POST', '/api/prompts/move', { ids, ...target }),
    trash: params => request('GET', `/api/trash?${query(params)}`),
    trashSummary: () => request('GET', '/api/trash/summary'),
    restoreTrash: ids => request('POST', '/api/trash/restore', { ids }),
    trashIds: params => request('GET', `/api/trash/ids?${query(params)}`),
    deleteForever: id => request('DELETE', `/api/trash/${id}`),
    emptyTrash: () => request('DELETE', '/api/trash'),
    promotePrompt: (id, body) => request('POST', `/api/prompts/${id}/promote`, body),
    starPrompt: id => request('PUT', `/api/prompts/${id}/star`),
    unstarPrompt: id => request('DELETE', `/api/prompts/${id}/star`),
    moveStar: (id, to, workspaceId) => request('POST', `/api/prompts/${id}/star/move`, { to, workspaceId }),
    remind: (id, on) => request('PUT', `/api/prompts/${id}/reminder`, { on }),
    forgetReminder: id => request('DELETE', `/api/prompts/${id}/reminder`),
    reminders: params => request('GET', `/api/prompts/reminders?${query(params)}`),
    reminderSummary: today => request('GET', `/api/prompts/reminders/summary?${query({ today })}`),
    checklist: id => request('GET', `/api/prompts/${id}/checklist`),
    tickChecklist: (id, position, key, done) => request('PUT', `/api/prompts/${id}/checklist/${position}`,
        { key, done }),
    checklists: params => request('GET', `/api/checklists?${query(params)}`),
    checklistSummary: () => request('GET', '/api/checklists/summary'),
    suggestions: params => request('GET', `/api/suggestions?${query(params)}`),
    suggestionSummary: () => request('GET', '/api/suggestions/summary'),
    applySuggestion: (id, except, anchor) => request('POST', `/api/suggestions/${id}/apply`, { except, anchor }),
    dismissSuggestion: id => request('DELETE', `/api/suggestions/${id}`),
    dismissSuggestions: ids => request('POST', '/api/suggestions/dismiss', { ids }),
    aiReads: params => request('GET', `/api/ai-reads?${query(params)}`),
    aiReadSummary: () => request('GET', '/api/ai-reads/summary'),
    clearAiReads: () => request('DELETE', '/api/ai-reads'),

    searchCode: params => request('GET', `/api/code?${query(params)}`),
    getCode: id => request('GET', `/api/code/${id}`),

    promptHighlights: id => request('GET', `/api/prompts/${id}/highlights`),
    addHighlight: (id, body) => request('POST', `/api/prompts/${id}/highlights`, body),
    updateHighlight: (id, body) => request('PUT', `/api/highlights/${id}`, body),
    changeHighlightKind: (id, kind) => request('PUT', `/api/highlights/${id}/kind`, { kind }),
    markHighlightOutdated: (id, outdated) => request('PUT', `/api/highlights/${id}/outdated`, { outdated }),
    removeHighlight: id => request('DELETE', `/api/highlights/${id}`),
    searchHighlights: params => request('GET', `/api/highlights?${query(params)}`),
    gatherHighlights: params => request('GET', `/api/highlights/gather?${query(params)}`),
    conversationHighlights: (id, kind) => request('GET', `/api/prompts/${id}/thread/highlights?${query({ kind })}`),

    conversations: params => request('GET', `/api/conversations?${query(params)}`),
    tidyChatIds: params => request('GET', `/api/conversations/chat-ids?${query(params)}`),

    savedSearches: () => request('GET', '/api/saved-searches'),
    createSavedSearch: body => request('POST', '/api/saved-searches', body),
    renameSavedSearch: (id, name) => request('PUT', `/api/saved-searches/${id}`, { name }),
    deleteSavedSearch: id => request('DELETE', `/api/saved-searches/${id}`),

    templates: () => request('GET', '/api/templates'),
    createTemplate: body => request('POST', '/api/templates', body),
    updateTemplate: (id, body) => request('PUT', `/api/templates/${id}`, body),
    deleteTemplate: id => request('DELETE', `/api/templates/${id}`),
    starTemplate: id => request('PUT', `/api/templates/${id}/star`),
    unstarTemplate: id => request('DELETE', `/api/templates/${id}/star`),
    templateUsed: id => request('POST', `/api/templates/${id}/used`),
    previewPrompts: file => request('POST', '/api/templates/import/preview', file),
    importPrompts: file => request('POST', '/api/templates/import', file),
    checkPromptExport: ids => request('GET', `/api/templates/export/check?${query({ ids })}`),

    secrets: () => request('GET', '/api/secrets'),
    secretSummary: () => request('GET', '/api/secrets/summary'),
    redactSecrets: ids => request('POST', '/api/secrets/redact', { ids }),
    ignoreSecret: id => request('POST', `/api/secrets/${id}/ignore`),
    unignoreSecret: id => request('DELETE', `/api/secrets/${id}/ignore`),

    notebooks: workspaceId => request('GET', `/api/notebooks?${query({ workspaceId })}`),
    createNotebook: body => request('POST', '/api/notebooks', body),
    renameNotebook: (id, name) => request('PUT', `/api/notebooks/${id}`, { name }),
    setNoteOrder: (id, order) => request('PUT', `/api/notebooks/${id}/note-order`, { order }),
    deleteNotebook: id => request('DELETE', `/api/notebooks/${id}`),

    searchNotes: params => request('GET', `/api/notes/search?${query(params)}`),
    noteFacets: workspaceId => request('GET', `/api/notes/facets?${query({ workspaceId })}`),
    getNote: id => request('GET', `/api/notes/${id}`),
    createNote: body => request('POST', '/api/notes', body),
    updateNote: (id, body) => request('PUT', `/api/notes/${id}`, body),
    deleteNote: id => request('DELETE', `/api/notes/${id}`),
    bulkDeleteNotes: ids => request('POST', '/api/notes/bulk-delete', { ids }),
    pinNoteForAi: id => request('PUT', `/api/notes/${id}/ai-pinned`),
    unpinNoteForAi: id => request('DELETE', `/api/notes/${id}/ai-pinned`),

    syncStatus: () => request('GET', '/api/sync'),
    syncSave: body => request('PUT', '/api/sync', body),
    // each with a JSON body: the app takes nothing else here, so no page on another port of this computer can post it
    syncNow: () => request('POST', '/api/sync/now', {}),
    syncRemoveCopy: () => request('POST', '/api/sync/remove-copy', {}),
    syncSignIn: () => request('POST', '/api/sync/signin', {}),
    syncConfirm: email => request('POST', '/api/sync/confirm', { email }),
    syncSignOut: () => request('POST', '/api/sync/signout', {}),
    backupFiles: () => request('GET', '/api/backup/files'),
    space: () => request('GET', '/api/space'),
    runBackup: () => request('POST', '/api/backup/run'),
    restoreBackup: name => request('POST', `/api/backup/files/${encodeURIComponent(name)}/restore`),
    deleteBackup: name => request('DELETE', `/api/backup/files/${encodeURIComponent(name)}`),
    importBackup: file => upload('/api/backup/import', file),
    importChats: (file, workspace) => upload(`/api/import/chats?${query({ workspace })}`, file),
    importChatParts: (files, workspace) => upload(`/api/import/chats/parts?${query({ workspace })}`, partsBody(files)),
    backupCopies: () => request('GET', '/api/backup/copies'),
    chooseBackupCopies: (folder, keepNewest) => request('PUT', '/api/backup/copies', { folder, keepNewest }),
    stopBackupCopies: () => request('DELETE', '/api/backup/copies'),
    syncBackupCopies: () => request('POST', '/api/backup/copies/sync'),
    backupCopyFiles: () => request('GET', '/api/backup/copies/files'),
    restoreBackupCopy: (name, fromElsewhere = false) => request('POST',
        `/api/backup/copies/files/${encodeURIComponent(name)}/restore${fromElsewhere ? '?fromElsewhere=true' : ''}`),
    copilotFolders: folders => request('POST', '/api/import/copilot/folders', { folders }),
    importCopilot: (part, onProgress, signal) => upload('/api/import/copilot', part, onProgress, signal),
    claudeCodeKeeping: () => request('GET', '/api/claude-code/keeping'),
    setClaudeCodeKeeping: turnedOff => request('PUT', '/api/claude-code/keeping', { turnedOff }),
};

/** POSTs a file as the raw request body (exports are gzip or JSON). */
async function upload(url, file, onProgress, signal) {
    if (onProgress) return uploadWithProgress(url, file, onProgress, signal);
    let res;
    try {
        res = await fetch(url, {
            method: 'POST',
            headers: { 'Content-Type': file.type || 'application/octet-stream', Accept: 'application/json' },
            body: file,
        });
    } catch (e) {
        throw new ApiError(UNREACHABLE, 0);
    }
    const data = await res.json().catch(() => null);
    if (!res.ok) {
        throw new ApiError(problemMessage(data, res.status), res.status);
    }
    return data;
}

/**
 * upload() for a large body, saying how much of it has gone ({@code fetch} can't); the same errors. {@code signal}
 * aborts it while it is going ({@code aborted} on the error); once every byte has gone it is left to finish.
 */
function uploadWithProgress(url, body, onProgress, signal) {
    return new Promise((done, fail) => {
        const stopped = () => fail(Object.assign(new ApiError('Stopped', 0), { aborted: true }));
        if (signal?.aborted) {
            stopped();
            return;
        }
        const xhr = new XMLHttpRequest();
        let allSent = false;
        signal?.addEventListener('abort', () => {
            if (!allSent) xhr.abort();
        }, { once: true });
        xhr.open('POST', url);
        xhr.setRequestHeader('Content-Type', body.type || 'application/octet-stream');
        xhr.setRequestHeader('Accept', 'application/json');
        xhr.upload.onprogress = e => {
            if (e.loaded >= e.total) allSent = true; // may be heard before upload.onload
            onProgress(e.loaded, e.total);
        };
        xhr.upload.onload = () => {
            allSent = true;
        };
        xhr.onload = () => {
            let data = null;
            try {
                data = JSON.parse(xhr.responseText);
            } catch {
                // not JSON: the status says what happened
            }
            if (xhr.status >= 200 && xhr.status < 300) done(data);
            else fail(new ApiError(problemMessage(data, xhr.status), xhr.status));
        };
        xhr.onerror = () => fail(new ApiError(UNREACHABLE, 0));
        xhr.onabort = stopped;
        xhr.send(body);
    });
}

// ====================================================================================== PDF export

// PDF export via the browser's "Save as PDF": build a clean, self-contained print document and print it from a hidden,
// sandboxed iframe (no scripts run inside it). buildPrintDocument is pure so it can be tested in Node.

const PRINT_CSS = `
@page { margin: 16mm; }
* { box-sizing: border-box; }
html, body { margin: 0; background: #fff; color: #1d2b27; }
body { font: 11pt/1.5 -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif; }
.item.page-break { break-before: page; page-break-before: always; }
.item-head { border-bottom: 2px solid #00796b; padding-bottom: 8px; margin-bottom: 14px; }
.brand { color: #00796b; font-size: 9pt; font-weight: 700; letter-spacing: .8px; text-transform: uppercase; }
h1 { font-size: 15pt; margin: 4px 0 4px; line-height: 1.3; }
h1 .id { color: #6a7a75; font-weight: 400; font-size: 11pt; }
.meta { color: #55655f; font-size: 9.5pt; }
.tags { margin-top: 6px; }
.chip { display: inline-block; border: 1px solid #c9d5d1; border-radius: 10px; padding: 0 7px; margin: 0 4px 2px 0;
        font-size: 8.5pt; color: #44544f; }
h2 { font-size: 9pt; letter-spacing: .8px; text-transform: uppercase; color: #4d5d58; margin: 16px 0 6px; }
pre.prompt { margin: 0; padding: 8px 10px; border: 1px solid #dde5e2; border-radius: 4px; white-space: pre-wrap;
             overflow-wrap: anywhere; font: inherit; }
pre.prompt img { max-width: 100%; height: auto; vertical-align: top; }
.md { overflow-wrap: anywhere; }
.md > :first-child { margin-top: 0; }
.md h1, .md h2, .md h3, .md h4 { text-transform: none; letter-spacing: 0; color: #22332e; margin: 12px 0 6px; }
.md h1 { font-size: 14pt; } .md h2 { font-size: 13pt; border-bottom: 1px solid #c9d5d1; padding-bottom: 3px; }
.md h3 { font-size: 12pt; } .md h4 { font-size: 11pt; }
.md p { margin: 0 0 8px; }
.md ul, .md ol { margin: 0 0 8px; padding-left: 22px; }
.md a { color: #00695c; }
.md code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 9.5pt;
           background: #f2f6f5; padding: 0 3px; border-radius: 3px; }
.md pre { background: #f6f8f8; border: 1px solid #dde5e2; border-radius: 4px; padding: 8px 10px; white-space: pre-wrap;
          overflow-wrap: anywhere; break-inside: avoid-page; }
.md pre code { background: none; padding: 0; }
.md table { border-collapse: collapse; margin: 8px 0; break-inside: avoid-page; }
.md th, .md td { border: 1px solid #c9d5d1; padding: 3px 7px; text-align: left; font-size: 10pt; }
.md th { background: #f2f6f5; }
.md blockquote { margin: 8px 0; padding: 0 10px; border-left: 3px solid #c9d5d1; color: #55655f; }
.md img { max-width: 100%; }
.math-block { display: block; margin: 8px 0; break-inside: avoid-page; }
mtd[columnalign="left"] { text-align: left; text-align: -webkit-left; }
mtd[columnalign="right"] { text-align: right; text-align: -webkit-right; }
.tex-align mtd { padding-left: 0; padding-right: 0; }
.tex-align mtd[columnalign="right"]:not(:first-child) { padding-left: 2em; }
.tex-cases mtd:first-child { padding-right: 1em; }
.tex-boxed { border: 1px solid currentColor; padding: .2em .35em; }
.md code.tex { white-space: pre-wrap; }
`;

function localDate(date) {
    const pad = n => String(n).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function printChips(tags) {
    return (tags ?? []).map(t => `<span class="chip">${escapeHtml(t)}</span>`).join('');
}

function printMeta(...parts) {
    return parts.filter(Boolean).map(escapeHtml).join(' · ');
}

function itemTitle(item) {
    return item.kind === 'note' ? item.title : `Prompt #${item.id}`;
}

/** A question as typed, with the pictures stored here drawn where they are (a video or audio clip: a link to it). */
function printedQuestion(text) {
    const source = String(text ?? '');
    let html = '';
    let last = 0;
    for (const m of source.matchAll(PROMPT_MEDIA)) {
        const address = m[2] ?? m[3];
        const kind = mediaKind(address);
        const words = escapeHtml(m[1].trim());
        html += escapeHtml(source.slice(last, m.index)) + (kind === 'image' ? `<img src="${address}" alt="${words}">`
            : `<a href="${address}">${kind === 'video' ? 'Video' : 'Audio'}: ${words || address.split('/').pop()}</a>`);
        last = m.index + m[0].length;
    }
    return html + escapeHtml(source.slice(last));
}

function promptItem(item, renderMarkdown) {
    return `
        <header class="item-head">
            <div class="brand">PromptBackup</div>
            <h1>${escapeHtml(item.workspace)} <span class="id">· Prompt #${escapeHtml(item.id)}</span></h1>
            <div class="meta">${printMeta(formatDate(item.createdAt), item.model, toolName(item.source))}</div>
            ${item.tags?.length ? `<div class="tags">${printChips(item.tags)}</div>` : ''}
        </header>
        <section><h2>Prompt</h2><pre class="prompt">${printedQuestion(item.prompt)}</pre></section>
        <section><h2>Response</h2><div class="md">${item.response ? renderMarkdown(item.response) : '<p><em>No response stored</em></p>'}</div></section>`;
}

function noteItem(item, renderMarkdown) {
    return `
        <header class="item-head">
            <div class="brand">PromptBackup · ${escapeHtml(item.workspace)} › ${escapeHtml(item.notebook)}</div>
            <h1>${escapeHtml(item.title)} <span class="id">· Note #${escapeHtml(item.id)}</span></h1>
            <div class="meta">${printMeta(`updated ${formatDate(item.updatedAt)}`, item.model, toolName(item.source))}</div>
            ${item.tags?.length ? `<div class="tags">${printChips(item.tags)}</div>` : ''}
        </header>
        <section><div class="md">${renderMarkdown(item.content ?? '')}</div></section>
        ${item.sourcePrompt != null ? `<section><h2>Source prompt</h2><pre class="prompt">${escapeHtml(item.sourcePrompt)}</pre></section>` : ''}`;
}

/**
 * Stored attachments on paper: images load before printing (no lazy loading, the iframe's load event waits for them);
 * a video or audio player cannot be printed, so it becomes a link to the file.
 */
function printableMedia(html) {
    return html.replaceAll(' loading="lazy"', '').replace(
        /<(video|audio) controls preload="metadata" src="([^"]*)"(?: aria-label="([^"]*)")?[^>]*><\/\1>/g,
        (m, kind, src, label) => `<a href="${src}">${kind === 'video' ? 'Video' : 'Audio'}: ${label || src.split('/').pop()}</a>`);
}

/** The items of a print document or web page, each an article (every one after the first starts a printed page). */
function printItems(items, renderMarkdown) {
    return items.map((item, i) => `<article class="item${i > 0 ? ' page-break' : ''}">`
        + (item.kind === 'note' ? noteItem(item, renderMarkdown) : promptItem(item, renderMarkdown))
        + '</article>').join('\n');
}

/**
 * Self-contained HTML for printing. items: full prompt entries ({kind:'prompt', id, workspace, prompt, response, ...})
 * or notes ({kind:'note', id, workspace, notebook, title, content, sourcePrompt, ...}). renderMarkdown must return
 * sanitised HTML. The <title> becomes the suggested PDF file name.
 */
function buildPrintDocument(items, { renderMarkdown: render, now = new Date() }) {
    if (!items || items.length === 0) {
        throw new Error('Nothing to export');
    }
    const renderMarkdown = md => printableMedia(render(md));
    const title = items.length === 1
        ? `PromptBackup – ${items[0].workspace} – ${itemTitle(items[0])}`
        : `PromptBackup export – ${items.length} items – ${localDate(now)}`;
    const body = printItems(items, renderMarkdown);
    return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${escapeHtml(title)}</title>`
        + `<style>${PRINT_CSS}</style></head><body>${body}</body></html>`;
}

/** Prints the document from a hidden, script-less iframe; the browser's dialog offers "Save as PDF". */
function printHtml(html) {
    const frame = document.createElement('iframe');
    frame.setAttribute('sandbox', 'allow-same-origin allow-modals');
    frame.setAttribute('aria-hidden', 'true');
    frame.style.cssText = 'position:fixed;right:0;bottom:0;width:0;height:0;border:0;visibility:hidden';
    const cleanup = () => setTimeout(() => frame.remove(), 1000);
    frame.addEventListener('load', () => {
        const win = frame.contentWindow;
        win.addEventListener('afterprint', cleanup, { once: true });
        win.focus();
        win.print();
        setTimeout(() => frame.remove(), 120_000); // safety net if afterprint never fires
    }, { once: true });
    frame.srcdoc = html;
    document.body.append(frame);
}

// ================================================================================= Markdown export

// A .md file for note apps (Obsidian, Notion, VS Code, any text editor): YAML properties they read, then the chats or
// notes. Prompts, answers and notes go in word for word, except that links to pictures and videos stored in this app
// get its address, so they still open from the file. markdownDocument is pure so it can be tested in Node.

/** Text that Markdown shows as typed: its formatting characters escaped. */
function mdText(value) {
    return String(value ?? '').replace(/[\\`*_[\]<>#|]/g, '\\$&');
}

function yamlString(value) {
    return `"${String(value ?? '').replace(/[\\"]/g, '\\$&').replace(/[\u0000-\u001f\u007f]/g, ' ')}"`;
}

function cutAtWord(text, max) {
    if (text.length <= max) return text;
    const cut = text.lastIndexOf(' ', max);
    return `${text.slice(0, cut > max * 0.6 ? cut : max).trimEnd()}…`;
}

/** "2026-12-04 10:00", local time. */
function localStamp(iso) {
    const d = new Date(iso);
    return `${localDate(d)} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

/** A chat's first line of its question (at most 80 characters), or a note's title. */
function itemHeadline(item) {
    if (item.kind === 'note') return String(item.title ?? '').trim() || `Note #${item.id}`;
    const line = String(item.prompt ?? '').split(/\r?\n/).map(l => l.trim()).find(Boolean) ?? '';
    return cutAtWord(line, 80) || `Prompt #${item.id}`;
}

/** A file name Windows, macOS and Linux all accept: the title (at most 80 characters), a date and the extension. */
function exportFileName(title, date, extension = 'md') {
    const base = cutAtWord(String(title ?? '').replace(/[<>:"/\\|?*\u0000-\u001f]/g, ' ').replace(/\s+/g, ' ').trim(), 80)
        .replace(/…$/, '').replace(/[. ]+$/, '');
    return `${base || 'PromptBackup export'} (${date}).${extension}`;
}

/** A code block still open at the end of a text is closed, so it doesn't swallow the headings after it. */
function closeOpenFence(text) {
    const fence = openFence(text);
    return fence ? `${text}${text.endsWith('\n') ? '' : '\n'}${fence}` : text;
}

function linkMedia(text, origin) {
    return origin ? text.replaceAll('](/api/attachments/', `](${origin}/api/attachments/`)
        .replaceAll('src="/api/attachments/', `src="${origin}/api/attachments/`)
        .replaceAll('](/?chat=', `](${origin}/?chat=`) : text; // a note's links to its chats (highlights gathered)
}

function markdownProperties(items, title, now, notes) {
    const unique = values => [...new Set(values.filter(v => v != null && v !== ''))];
    const list = values => `[${values.map(yamlString).join(', ')}]`;
    const lines = ['---', `title: ${yamlString(title)}`];
    if (items[0].createdAt) lines.push(`created: ${localStamp(items[0].createdAt).replace(' ', 'T')}`);
    lines.push(`exported: ${localDate(now)}`, 'source: PromptBackup');
    const workspaces = unique(items.map(item => item.workspace));
    if (workspaces.length === 1) lines.push(`workspace: ${yamlString(workspaces[0])}`);
    if (workspaces.length > 1) lines.push(`workspaces: ${list(workspaces)}`);
    const notebooks = unique(items.map(item => item.notebook));
    if (notebooks.length === 1) lines.push(`notebook: ${yamlString(notebooks[0])}`);
    const models = unique(items.map(item => item.model));
    if (models.length) lines.push(`models: ${list(models)}`);
    const tags = unique(items.flatMap(item => item.tags ?? []));
    if (tags.length) lines.push(`tags: ${list(tags)}`);
    if (items.length > 1) lines.push(`${notes ? 'notes' : 'chats'}: ${items.length}`);
    lines.push('---');
    return lines.join('\n');
}

function markdownItem(item, heading, origin) {
    if (item.kind === 'note') {
        const meta = ['Note', `${item.workspace} › ${item.notebook}`, `updated ${localStamp(item.updatedAt ?? item.createdAt)}`,
            item.model];
        const blocks = [meta.filter(Boolean).map(mdText).join(' · '), closeOpenFence(linkMedia(item.content ?? '', origin))];
        if (item.sourcePrompt) blocks.push(`${heading} Source prompt`, closeOpenFence(item.sourcePrompt));
        return blocks;
    }
    const meta = [localStamp(item.createdAt), item.model, item.workspace, item.source];
    return [meta.filter(Boolean).map(mdText).join(' · '), `${heading} Prompt`, closeOpenFence(item.prompt ?? ''),
        `${heading} Response`, item.response ? closeOpenFence(linkMedia(item.response, origin)) : '*No response stored*'];
}

/** An exported file's title: one item, or a conversation, by its first question; several items by how many. */
function exportTitle(items, conversation) {
    const notes = items.every(item => item.kind === 'note');
    return items.length === 1 || conversation ? itemHeadline(items[0])
        : `${plural(items.length, notes ? 'note' : 'chat')} from PromptBackup`;
}

/** The day in an exported file's name: when the item or conversation began, or today for several items. */
function exportDay(items, conversation, now) {
    return (items.length === 1 || conversation) && items[0].createdAt ? new Date(items[0].createdAt) : now;
}

/**
 * Chats or notes (full entries, in the order wanted) as one Markdown document: { name, text }. One item, or a
 * conversation, is titled by its first question; several items by how many there are. origin: this app's address,
 * for links to stored pictures and videos.
 */
function markdownDocument(items, { origin = '', now = new Date(), conversation = false } = {}) {
    if (!items || items.length === 0) {
        throw new Error('Nothing to export');
    }
    const notes = items.every(item => item.kind === 'note');
    const single = items.length === 1;
    const title = exportTitle(items, conversation);
    const blocks = [markdownProperties(items, title, now, notes), `# ${mdText(title)}`];
    items.forEach((item, i) => {
        if (!single) blocks.push(`## ${i + 1}. ${mdText(itemHeadline(item))}`);
        blocks.push(...markdownItem(item, single ? '##' : '###', origin));
    });
    return { name: exportFileName(title, localDate(exportDay(items, conversation, now))), text: `${blocks.join('\n\n')}\n` };
}

/** Hands the browser a file to save, made here: nothing is sent anywhere. */
function downloadFile(name, text, type = 'text/markdown;charset=utf-8') {
    const url = URL.createObjectURL(new Blob([text], { type }));
    const link = document.createElement('a');
    link.href = url;
    link.download = name;
    link.hidden = true;
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

/** What an export saved: the file, less the items that could not be loaded and the pictures a web page links to. */
function savedFileText(name, missing, left = 0) {
    return `Saved ${name}` + (missing ? ` without ${plural(missing, 'item')} that could not be loaded` : '')
        + (left ? `. ${plural(left, 'picture')} ${left === 1 ? 'is not inside: it shows' : 'are not inside: they show'}`
            + ' only on this computer, from PromptBackup' : '');
}

// ================================================================================== web page export

// One .html file that needs nothing else: drawn as the PDF is, with the pictures stored here put inside it, so it opens
// in any browser, offline and without PromptBackup. Its own Content-Security-Policy lets it load nothing from anywhere
// and run no script. webPageDocument is pure but for loadPicture, so it can be tested in Node.

/** The most bytes of pictures a web page takes inside it; the ones past that show from PromptBackup, on this computer. */
const WEB_PAGE_PICTURES_MOST = 100 * 1024 * 1024;

const WEB_PAGE_CSS = `
@media screen {
  body { max-width: 860px; margin: 0 auto; padding: 32px 20px 64px; }
  .item + .item { margin-top: 48px; }
  .item + .item .brand { display: none; }
}
.md img { height: auto; }
`;

/** A stored picture as the renderer draws it, and the link to itself around it (the full picture, in the app). */
const STORED_PICTURE = /<img src="(\/api\/attachments\/[^"]+)"/g;
const PICTURE_SELF_LINK = /<a href="(\/api\/attachments\/[^"]+)"[^>]*>(<img src="\1"[^>]*>)<\/a>/g;

/** A file as a data: URL, made here. A type that isn't a plain media type is not trusted. */
async function dataUrl(blob) {
    const bytes = new Uint8Array(await blob.arrayBuffer());
    let binary = '';
    for (let i = 0; i < bytes.length; i += 0x8000) binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    const type = /^[a-z0-9.+-]+\/[a-z0-9.+-]+$/.test(blob.type) ? blob.type : 'application/octet-stream';
    return `data:${type};base64,${btoa(binary)}`;
}

/**
 * Chats or notes (full entries, in the order wanted) as one web page: { name, html, left }, named as the Markdown file
 * is. Each stored picture is read once (loadPicture(address) → Blob) and goes inside the page, up to `most` bytes in
 * all; one past that, or that can't be read, shows from this app (origin) on this computer only, and `left` counts
 * them. Videos, sound and links into the app point at it. progress(done, total) follows the pictures.
 */
async function webPageDocument(items, { renderMarkdown: render, loadPicture, origin = '', now = new Date(),
                                        conversation = false, most = WEB_PAGE_PICTURES_MOST, progress = () => {} }) {
    if (!items || items.length === 0) {
        throw new Error('Nothing to export');
    }
    const body = printItems(items, md => printableMedia(render(md)));
    const addresses = [...new Set([...body.matchAll(STORED_PICTURE)].map(match => match[1]))];
    const inside = new Map();
    let bytes = 0;
    for (const [done, address] of addresses.entries()) {
        progress(done, addresses.length);
        try {
            const picture = await loadPicture(address);
            if (bytes + picture.size > most) continue;
            inside.set(address, await dataUrl(picture));
            bytes += picture.size;
        } catch {
            // it can't be read: it shows from PromptBackup instead
        }
    }
    progress(addresses.length, addresses.length);
    let html = body.replace(PICTURE_SELF_LINK, (link, address, picture) => inside.has(address) ? picture : link)
        .replace(STORED_PICTURE, (picture, address) => `<img src="${inside.get(address) ?? origin + address}"`);
    if (origin) html = html.replaceAll('href="/', `href="${origin}/`);
    const title = exportTitle(items, conversation);
    const policy = `default-src 'none'; img-src data:${origin ? ` ${origin}` : ''}; style-src 'unsafe-inline'`;
    return {
        name: exportFileName(title, localDate(exportDay(items, conversation, now)), 'html'),
        html: '<!doctype html><html lang="en"><head><meta charset="utf-8">'
            + `<meta http-equiv="Content-Security-Policy" content="${policy}">`
            + '<meta name="viewport" content="width=device-width, initial-scale=1">'
            + `<title>${escapeHtml(title)}</title><style>${PRINT_CSS}${WEB_PAGE_CSS}</style></head><body>${html}</body></html>`,
        left: addresses.length - inside.size,
    };
}

/** A file stored in PromptBackup, read from this app on this computer. */
async function storedFile(address) {
    const res = await fetch(address);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    return res.blob();
}

// ============================================================================================= app

const $ = selector => document.querySelector(selector);
const PAGE_SIZE = 20;
const PLACEHOLDER = {
    prompts: 'Search prompts & responses...  e.g.  kafka retry  "dead letter"  -spring  ^@Transactional',
    notes: 'Search notes…  e.g.  code location  "dead letter"  -draft',
    code: 'Search inside code…  e.g.  docker run   useEffect   "ON CONFLICT"',
    highlights: 'Search your highlights and their notes…  e.g.  retry   "dead letter"',
    trash: 'Search recently deleted chats…  e.g.  retry   "dead letter"',
    conversations: 'Find a conversation by its name or first question…  e.g.  kafka retry',
    reminders: 'Find a reminder by its words…  e.g.  certificate',
    suggestions: 'Find a suggestion by its words or workspace…  e.g.  kubernetes',
    'ai-reads': 'Find a read by what the AI tool asked or its name…  e.g.  kafka',
    checklists: 'Find a checklist by its words…  e.g.  deploy',
};
/** The lists found by their words only: no search mode, no filters, nothing to select. */
const LIST_VIEWS = ['highlights', 'trash', 'conversations', 'reminders', 'suggestions', 'ai-reads', 'checklists'];
/** What the Checklists list shows: the answers with items left to do, or every answer with a checklist. */
const CHECKLIST_SHOWS = ['open', 'all'];
/** The orders of the conversations list, the first being the one it starts in. */
const CONVERSATION_ORDERS = ['recent', 'started', 'questions', 'name', 'largest'];
/**
 * Tidy up's two choices (Conversations): at most how many questions a conversation has, and for how many months
 * nothing was added to it; the defaults when the address says neither.
 */
const TIDY_MOST = [1, 2, 3, 5];
const TIDY_QUIET = [3, 6, 12];
const TIDY_DEFAULT = Object.freeze({ most: 2, quiet: 6 });
/** Chats per delete request of Tidy up: a big tidy-up goes in rounds, stopping at the first failure. */
const TIDY_ROUND = 1000;
/** Lines a code block shows before "Show all". */
const CODE_PREVIEW_LINES = 14;

const state = {
    view: 'prompts',        // 'prompts' | 'notes' | 'code' (the code blocks of the answers) | 'highlights' | 'trash'
                            // | 'conversations' (every conversation and session once) | 'reminders' (chats to
                            // come back to) | 'suggestions' (changes AI tools suggested, to apply or dismiss)
                            // | 'ai-reads' (what the AI tools connected to PromptBackup searched and read)
                            // | 'checklists' (the to-do lists of the answers, to tick off)
    order: 'recent',        // conversations view: one of CONVERSATION_ORDERS
    tidy: null,             // conversations view: Tidy up's choices { most, quiet } (TIDY_MOST, TIDY_QUIET), or null
    tidyPick: { key: '', chats: new Set(), conversations: 0, all: false }, // Tidy up: what is ticked, as its chats
    checklistShow: 'open',  // checklists view: one of CHECKLIST_SHOWS
    noteOrder: '',          // notes view: the order of a list of several notebooks (a notebook keeps its own)
    language: '',           // code view: one language, '' for any
    kind: '',               // highlights view: '' every highlight, the project's record or one kind (HL_KIND_FILTERS)
    workspaceId: null,      // selected workspace id or null for all
    notebookId: null,       // notes view: selected notebook
    notebooks: [],          // notes view: notebooks of the selected workspace
    q: '', mode: 'fulltext', scope: 'all', sort: 'auto',
    model: '', tags: [], from: '', to: '',
    source: '',             // prompts view: only chats saved by this AI tool (its id, as the facets list it)
    starred: false,         // prompts view: only starred answers
    contains: [],           // prompts view: only chats holding all of these (CONTENT_KINDS, in that order)
    page: 0,
    workspaces: [],
    savedSearches: [],      // sidebar "Saved searches", sorted by name
    templates: [],          // sidebar "Prompt library" (prompts to reuse), sorted by name
    secrets: null,          // sidebar "Keys and passwords": { count, answers, pending } or null before the first look
    trash: null,            // sidebar "Recently deleted": { count, keepDays } or null before the first look
    reminders: null,        // sidebar "Reminders": { count, due } or null before the first look
    suggestions: null,      // sidebar "Suggestions": { count } or null before the first look
    aiReads: null,          // sidebar "Read by AI tools": { count, keepDays } or null before the first look
    checklists: null,       // sidebar "Checklists": { open, answers, total, pending } or null before the first look
    pinned: null,           // sidebar "Pinned": { items, total }, the conversations pinned to the top, the newest first
    facets: { models: [], tags: [] },
    result: null,
    shown: null,            // the search on screen: { key, params } (its page aside)
    selected: new Set(),
    everything: null,       // after "Select all N results": { key, total, order, workspaceOf, starred } (see selectEverything)
    seq: 0,
};

const el = typeof document === 'undefined' ? {} : {
    form: $('#search-form'), q: $('#q'), mode: $('#mode'), scope: $('#scope'), sort: $('#sort'),
    addBtn: $('#add-btn'), workspaceList: $('#workspace-list'), notesList: $('#notes-list'),
    order: $('#order'), hlKind: $('#hl-kind'), checklistShow: $('#checklist-show'), sortCustom: $('#sort-custom'),
    listStatus: $('#list-status'),
    tidyBtn: $('#tidy-btn'), tidyBar: $('#tidy-bar'), tidyMost: $('#tidy-most'), tidyQuiet: $('#tidy-quiet'),
    tidyAll: $('#tidy-all'), tidyMove: $('#tidy-move'), tidyDelete: $('#tidy-delete'), tidyPicked: $('#tidy-picked'),
    noteOrder: $('#note-order'), pinnedSection: $('#pinned-section'), pinnedList: $('#pinned-list'),
    pinnedNewest: $('#pinned-newest'),
    workspacesAz: $('#workspaces-az'),
    savedSection: $('#saved-section'), savedList: $('#saved-list'), saveSearch: $('#save-search'),
    gather: $('#gather-highlights'),
    continueHighlights: $('#continue-highlights'),
    addWorkspace: $('#add-workspace'), addNote: $('#add-note'),
    templatesList: $('#templates-list'), templatesHint: $('#templates-hint'), addTemplate: $('#add-template'),
    model: $('#model-filter'), modelLabel: $('#model-label'), source: $('#source-filter'),
    sourceLabel: $('#source-label'), tagFilter: $('#tag-filter'), tagsLabel: $('#tags-label'),
    manageTags: $('#manage-tags'),
    languageFilter: $('#language-filter'), languageLabel: $('#language-label'),
    from: $('#from-filter'), to: $('#to-filter'), clear: $('#clear-filters'), filters: $('#filters-section'),
    calendar: $('#calendar'), calMonth: $('#cal-month'), calPrev: $('#cal-prev'), calNext: $('#cal-next'),
    calGrid: $('#cal-grid'), calTotal: $('#cal-total'),
    starred: $('#starred-filter'), starredLabel: $('#starred-label'),
    contains: $('#contains-filter'), containsLabel: $('#contains-label'),
    stats: $('#result-stats'), bulk: $('#bulk-controls'), selectPage: $('#select-page'),
    deleteSelected: $('#delete-selected'), exportSelected: $('#export-selected'), results: $('#results'),
    continueSelected: $('#continue-selected'), moveSelected: $('#move-selected'), compareSelected: $('#compare-selected'),
    tagSelected: $('#tag-selected'),
    selectAll: $('#select-all'), selectAllText: $('#select-all-text'), selectAllBtn: $('#select-all-btn'),
    pager: $('#pager'),
    modal: $('#modal'), modalBox: $('#modal'), modalTitle: $('#modal-title'), modalBody: $('#modal-body'),
    modalFoot: $('#modal-foot'), modalClose: $('#modal-close'), modalBack: $('#modal-back'),
    modalFull: $('#modal-full'), toasts: $('#toasts'), listenBar: $('#listen-bar'), archivedNote: $('#archived-note'),
    beside: $('#beside'), besideDivider: $('#beside-divider'),
    aiHiddenNote: $('#ai-hidden-note'),
    continueBar: $('#continue-bar'),
    datalist: $('#workspace-names'),
    banner: $('#db-banner'),
    pausedBanner: $('#paused-banner'),
    sideFooter: $('#side-footer'),
    finder: $('#finder'), finderQ: $('#finder-q'), finderList: $('#finder-list'), finderStatus: $('#finder-status'),
    finderBtn: $('#finder-btn'),
    themeBtn: $('#theme-btn'),
    topbar: $('.topbar'), main: $('#main'), sidebar: $('#sidebar'), sideToggle: $('#side-toggle'),
    sideClose: $('#side-close'), sideScrim: $('#side-scrim'), sidePlace: $('#side-place'),
};

// ---------------------------------------------------------------- utilities

/**
 * The toasts go into the popup opened last while one is open, else on the page: a popup makes the rest of the page
 * inert, so a toast outside it would be hidden under it, left out for screen readers, and its Undo out of reach.
 */
function homeToasts() {
    const host = [...document.querySelectorAll('dialog[open]')].filter(dialog => dialog.matches(':modal'))
        .at(-1) ?? document.body;
    if (el.toasts.parentElement !== host) host.append(el.toasts);
}

function toast(message, type = 'info') {
    const node = document.createElement('div');
    node.className = `toast${type === 'error' ? ' error' : ''}`;
    node.setAttribute('role', type === 'error' ? 'alert' : 'status');
    node.textContent = message;
    homeToasts();
    el.toasts.append(node);
    setTimeout(() => node.remove(), 3500);
}

let undoAction = null; // what Ctrl+Z undoes while a toast offers Undo

/**
 * A toast with an Undo button. It stays 10 seconds, longer while the pointer or the keyboard is on it; while it is
 * shown, Ctrl+Z does the same as the button.
 */
function undoToast(message, undo) {
    const node = document.createElement('div');
    node.className = 'toast toast-undo';
    node.setAttribute('role', 'status');
    const text = document.createElement('span');
    text.textContent = message;
    const back = document.activeElement; // where the focus goes back to after Undo, when it was in the toast
    let timer;
    const close = () => {
        clearTimeout(timer);
        node.remove();
        if (undoAction === run) undoAction = null;
    };
    const run = () => {
        const inside = node.contains(document.activeElement);
        close();
        undo();
        if (inside && back?.isConnected && back.getClientRects().length) back.focus({ preventScroll: true });
    };
    const wait = () => {
        timer = setTimeout(() => (node.matches(':hover, :focus-within') ? wait() : close()), 10_000);
    };
    node.append(text, button('Undo', 'toast-btn', run, { 'aria-keyshortcuts': 'Control+Z' }));
    homeToasts();
    el.toasts.append(node);
    undoAction = run;
    wait();
}

function debounce(fn, ms) {
    let timer;
    return (...args) => {
        clearTimeout(timer);
        timer = setTimeout(() => fn(...args), ms);
    };
}

function button(label, className, onClick, attrs = {}, icon = null) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = className;
    if (icon) {
        b.innerHTML = `${ICONS[icon]}<span class="label"></span>`;
        b.lastChild.textContent = label;
    } else {
        b.textContent = label;
    }
    Object.entries(attrs).forEach(([k, v]) => b.setAttribute(k, v));
    b.addEventListener('click', onClick);
    return b;
}

function workspaceName(id) {
    return state.workspaces.find(w => w.id === id)?.name ?? '';
}

function parseTags(text) {
    return text.split(',').map(t => t.trim()).filter(Boolean);
}

/**
 * Textareas normalise CRLF to LF: only send text the user actually changed so stored text stays verbatim, and give
 * edited CRLF text its CRLF line endings back.
 */
function changed(original, edited) {
    return (original ?? '').replace(/\r\n?/g, '\n') === edited ? null : restoreLineEndings(original, edited);
}

// ---------------------------------------------------------------- URL state

function readUrl() {
    const p = new URLSearchParams(location.search);
    state.view = ['notes', 'code'].includes(p.get('view')) || LIST_VIEWS.includes(p.get('view')) ? p.get('view')
        : 'prompts';
    state.order = state.view === 'conversations' && CONVERSATION_ORDERS.includes(p.get('order')) ? p.get('order')
        : CONVERSATION_ORDERS[0];
    state.tidy = state.view === 'conversations' ? readTidy(p) : null;
    state.noteOrder = state.view === 'notes' && NOTE_ORDERS.includes(p.get('order')) ? p.get('order') : '';
    state.language = state.view === 'code' ? p.get('lang') ?? '' : '';
    state.kind = state.view === 'highlights' && HL_KIND_FILTERS.includes(p.get('kind')) ? p.get('kind') : '';
    state.checklistShow = state.view === 'checklists' && p.get('show') === 'all' ? 'all' : CHECKLIST_SHOWS[0];
    state.workspaceId = p.get('ws') && state.view !== 'trash' ? Number(p.get('ws')) : null; // the bin has every workspace
    state.notebookId = p.get('nb') ? Number(p.get('nb')) : null;
    state.q = p.get('q') ?? '';
    state.mode = p.get('mode') ?? 'fulltext';
    state.scope = p.get('scope') ?? 'all';
    state.sort = p.get('sort') ?? 'auto';
    state.model = p.get('model') ?? '';
    state.tags = p.get('tags') ? p.get('tags').split(',').filter(Boolean) : [];
    state.from = p.get('from') ?? '';
    state.to = p.get('to') ?? '';
    state.starred = p.get('starred') === '1';
    state.contains = state.view === 'prompts' ? parseContains(p.get('contains')) : [];
    state.source = state.view === 'prompts' ? (p.get('source') ?? '') : '';
    state.page = Math.max(0, Number(p.get('page') ?? 1) - 1) || 0;
}

/** The list as the address says it: the view, its workspace or notebook, the words searched and the filters. */
function listParams() {
    const p = new URLSearchParams();
    const code = state.view === 'code'; // searches inside code: no mode, field, sort, model or tags
    // words of the highlights and their notes, of the deleted chats or of the conversations' names: no filters at all
    const marked = LIST_VIEWS.includes(state.view);
    const plain = code || marked;
    if (state.view !== 'prompts') p.set('view', state.view);
    if (state.view === 'conversations' && state.order !== CONVERSATION_ORDERS[0]) p.set('order', state.order);
    for (const [key, value] of tidyUrlParams(state.view === 'conversations' ? state.tidy : null)) p.set(key, value);
    // a notebook keeps its own order; a list of several notebooks has it in its address
    if (state.view === 'notes' && !state.notebookId && state.noteOrder) p.set('order', state.noteOrder);
    if (state.workspaceId) p.set('ws', state.workspaceId);
    if (state.view === 'notes' && state.notebookId) p.set('nb', state.notebookId);
    if (state.q) p.set('q', state.q);
    if (code && state.language) p.set('lang', state.language);
    if (state.view === 'highlights' && state.kind) p.set('kind', state.kind);
    if (state.view === 'checklists' && state.checklistShow === 'all') p.set('show', 'all');
    if (!plain && state.mode !== 'fulltext') p.set('mode', state.mode);
    if (!plain && state.scope !== 'all') p.set('scope', state.scope);
    if (!plain && state.sort !== 'auto') p.set('sort', state.sort);
    if (!plain && state.model) p.set('model', state.model);
    if (!plain && state.tags.length) p.set('tags', state.tags.join(','));
    if (!marked && state.from) p.set('from', state.from);
    if (!marked && state.to) p.set('to', state.to);
    if (state.starred && state.view !== 'notes' && !marked) p.set('starred', '1');
    if (state.view === 'prompts' && state.contains.length) p.set('contains', state.contains.join(','));
    if (state.view === 'prompts' && state.source) p.set('source', state.source);
    if (state.page > 0) p.set('page', state.page + 1);
    return p;
}

/** The address of the list on screen, with the place open over it: a chat, a conversation on one page or a note. */
function addressFor(place) {
    const p = listParams();
    for (const [key, value] of placeParams(place)) p.set(key, value);
    const qs = p.toString();
    return qs ? `?${qs}` : location.pathname;
}

/** The list searched again (other words, a filter, a page): the entry on screen says so; Back skips no step. */
function writeUrl() {
    trailReplace();
}

// ---------------------------------------------------------------- Back and Forward

/**
 * The place the address says is open over the list: a chat (?chat=17, with &hl=45 at one of its highlights), a
 * conversation read on one page (?read=17, the question being read) or a note (?note=3); null for the list alone.
 */
function linkedPlace(search) {
    const p = new URLSearchParams(search);
    const id = name => {
        const value = p.get(name) ?? '';
        return /^[1-9]\d*$/.test(value) && Number.isSafeInteger(Number(value)) ? Number(value) : null;
    };
    if (id('chat')) return { kind: 'chat', id: id('chat'), hl: id('hl') };
    if (id('read')) return { kind: 'read', id: id('read') };
    if (id('note')) return { kind: 'note', id: id('note') };
    return null;
}

/** A place in the address, after the list's words: [name, value] pairs, none for the list alone. */
function placeParams(place) {
    if (!place) return [];
    const params = [[place.kind, String(place.id)]];
    if (place.kind === 'chat' && place.hl) params.push(['hl', String(place.hl)]);
    return params;
}

/** The same chat (at any of its highlights), the same conversation at the same question, the same note; or none. */
function samePlace(a, b) {
    return (a?.kind ?? null) === (b?.kind ?? null) && (a?.id ?? null) === (b?.id ?? null);
}

/**
 * How the history follows a place shown in the popup: a new entry, so Back comes back to what was on screen; the same
 * entry rewritten for a step through its conversation (or the question read on one page, or another highlight of
 * the chat); nothing for the same place again (after an edit, a move or a form's Cancel). {@code n} is an entry's
 * position among the app's entries in the tab, {@code base} the position of the list under the places over it.
 */
function placeEntry(trail, place, { step = false } = {}) {
    const { n, base } = trail;
    if (samePlace(trail.place, place)) {
        return { how: (trail.place.hl ?? null) === (place.hl ?? null) ? 'none' : 'replace', n, base };
    }
    if (step && trail.place) return { how: 'replace', n, base };
    return { how: 'push', n: n + 1, base: trail.place ? base : n };
}

/** Entries a close goes back: past the places opened since, to the list; 0 when the address was opened with one. */
function closeSteps(trail) {
    return trail.place ? trail.n - trail.base : 0;
}

/** The chat a link opens in this app (its own address with ?chat=, as in a note of highlights), else null. */
function chatLinkPlace(href, origin) {
    if (!href) return null;
    let url;
    try {
        url = new URL(href, `${origin}/`);
    } catch {
        return null;
    }
    if (url.origin !== origin || url.pathname !== '/') return null;
    const place = linkedPlace(url.search);
    return place?.kind === 'chat' ? place : null;
}

/**
 * The app in the browser's history. Each entry it makes carries { pb, n, base } (see placeEntry); {@code place} is
 * the place the entry on screen names, {@code quiet} counts the steps the app itself asked the browser for (their
 * popstate is no travel), {@code queue} holds the writes waiting for the browser to get there.
 */
const trail = { n: 0, base: 0, place: null, quiet: 0, landings: [], queue: [], timer: null,
    history: typeof history === 'undefined' ? null : history, address: place => addressFor(place), changed: () => {} };

function trailState(n, base) {
    return { pb: 1, n, base };
}

/** The entry the page opened in: after a reload it knows its place; else it becomes the app's first. */
function trailStart(search = location.search) {
    const entry = trail.history?.state;
    if (entry?.pb) {
        trail.n = entry.n;
        trail.base = entry.base;
    } else {
        trail.n = 0;
        trail.base = 0;
        trail.history?.replaceState(trailState(0, 0), '');
    }
    trail.place = linkedPlace(search);
    return trail.place;
}

/** A write to the history: now, or once the browser has got where the app sent it. */
function trailLater(write) {
    if (trail.quiet) {
        trail.queue.push(write);
        return;
    }
    write();
    trail.changed();
}

/** The entry on screen rewritten: the list as it is now, and the place open over it. */
function trailReplace() {
    trailLater(() => trail.history?.replaceState(trailState(trail.n, trail.base), '', trail.address(trail.place)));
}

/** A new entry for a place of the list (a view, a workspace, a saved search): Back comes back to the one before. */
function trailPush() {
    hideContinue(); // gone somewhere else: the offer to go back to where you stopped is not needed
    trailLater(() => {
        trail.place = null;
        trail.n += 1;
        trail.base = trail.n;
        trail.history?.pushState(trailState(trail.n, trail.base), '', trail.address(null));
    });
}

/** A place shown in the popup (see placeEntry); one that Back, Forward or a reload brought has its entry already. */
function trailOpen(place, { step = false, travel = false } = {}) {
    if (travel) {
        trail.place = place;
        trail.changed();
        return;
    }
    trailLater(() => {
        const next = placeEntry(trail, place, { step });
        trail.place = place;
        trail.n = next.n;
        trail.base = next.base;
        const entry = trailState(next.n, next.base);
        if (next.how === 'push') trail.history?.pushState(entry, '', trail.address(place));
        else if (next.how === 'replace') trail.history?.replaceState(entry, '', trail.address(place));
    });
}

/**
 * The popup closed: the history goes back to the list under its places, so Forward opens them again, and the list's
 * entry gets the list as it was at the close. An address opened with a place in it has no list under it: its entry
 * becomes the list's.
 */
function trailClosed() {
    if (!trail.place) return;
    const steps = closeSteps(trail);
    const address = trail.address(null);
    const at = trail.base;
    trail.place = null;
    const toList = () => {
        trail.n = at;
        trail.base = at;
        trail.history?.replaceState(trailState(at, at), '', address);
    };
    if (steps > 0) trailGo(-steps, toList);
    else trailLater(toList);
}

/** Moves through the history for the app itself; {@code land} runs once the browser is there, then waiting writes. */
function trailGo(delta, land) {
    trail.quiet += 1;
    trail.landings.push(land);
    clearTimeout(trail.timer);
    // a browser that never gets there (it may refuse a step): the app goes on from where it is
    trail.timer = setTimeout(() => {
        while (trail.quiet) trailHeard(trail.history?.state);
    }, 1000);
    trail.history?.go(delta);
}

/** A popstate the app asked for: it lands, and nothing travels. false: the user's own Back or Forward. */
function trailHeard(entry) {
    if (!trail.quiet) return false;
    trail.quiet -= 1;
    trail.landings.shift()?.(entry?.pb ? entry : null);
    if (!trail.quiet) {
        clearTimeout(trail.timer);
        trail.queue.splice(0).forEach(write => write());
    }
    trail.changed();
    return true;
}

/** Back or Forward over a box or a form: the history goes back to the entry it left, and only the box closes. */
function trailStay(entry) {
    const { n, base } = trail;
    const delta = n - (entry?.n ?? n);
    if (delta) {
        trailGo(delta, () => {
            trail.n = n;
            trail.base = base;
        });
    }
    return true;
}

/** The user's Back or Forward: the trail takes the entry's position and the place its address names. */
function trailMoved(entry, search = location.search) {
    if (entry?.pb) {
        trail.n = entry.n;
        trail.base = entry.base;
    } else { // an entry the app did not make (an address with a #): it becomes one of the app's
        trail.n += 1;
        trail.base = trail.n;
        trail.history?.replaceState(trailState(trail.n, trail.base), '');
    }
    trail.place = linkedPlace(search);
    trail.changed();
    return trail.place;
}

/**
 * A box, a form or the sidebar opening over the app's first page: an entry goes behind it first, so that Back closes
 * the box instead of leaving the app (the next Back, with nothing left to undo, leaves).
 */
function trailGuard() {
    if (trail.n !== 0 || trail.quiet) return;
    const base = trail.place ? trail.base : 1;
    trail.n = 1;
    trail.base = base;
    trail.history?.pushState(trailState(1, base), '', trail.address(trail.place));
    trail.changed();
}

/**
 * What Back or Forward closes first, over the place on screen: a box over the page (Quick actions, a question, the
 * keyboard shortcuts), a form or a list in the popup, a highlight's note with words not saved, or the sidebar opened
 * over a narrow window. null: nothing; the history moves.
 */
function topLayer() {
    const box = [...document.querySelectorAll('dialog[open]')].filter(dialog => dialog !== el.modal).at(-1);
    if (box) return () => (box === el.finder ? closeFinder() : box.close());
    if (el.modal.open && hlUi.pop?.node.isConnected && noteUnsaved()) {
        return async () => {
            if (await confirmDialog('Discard the words you wrote in this note?', 'Discard note')) {
                closeHighlightNote({ focusMark: true });
            } else {
                hlUi.pop?.area.focus();
            }
        };
    }
    if (el.modal.open && !modal.place) {
        return () => leaveModal(trail.place ? () => reopenPlace(trail.place) : closeModal);
    }
    if (sidebarUi.open) return closeSidebar;
    return null;
}

/**
 * A place shown again (Back, Forward, a reload, a link): its entry is there already, and a chat or a conversation read
 * before goes back to the paragraph it was at (a link to a highlight shows the highlight). Gone meanwhile: the list.
 */
async function reopenPlace(place) {
    let shown;
    const resume = placeToResume(storedReading(), place);
    if (place.kind === 'chat') {
        shown = await openPrompt(place.id, { highlightId: place.hl, focusTitle: true, travel: true,
            resume: place.hl ? null : resume });
    } else if (place.kind === 'read') {
        shown = await openReader(place.id, { travel: true, resume });
    } else {
        shown = await openNote(place.id, { travel: true });
    }
    if (shown || !samePlace(trail.place, place)) return;
    trail.place = null; // deleted since, or PromptBackup is not answering: the address says the list
    trailReplace();
    if (el.modal.open) closeModal();
}

/**
 * Back or Forward to another entry: the list it names, and the place over it (or none). An entry that shows what is
 * on screen already (the first page's guard) is passed by: one step more the same way ({@code direction}).
 */
async function travelTo(place, direction = 0) {
    const before = listParams().toString();
    const { view, workspaceId } = state;
    const shown = el.modal.open ? modal.place : null;
    readUrl();
    const listChanged = listParams().toString() !== before;
    if (!listChanged && samePlace(shown, place) && direction) {
        trail.history?.go(direction);
        return;
    }
    if (listChanged) {
        syncControls();
        if (state.view !== view || state.workspaceId !== workspaceId) {
            refreshAll();
        } else {
            renderFacets();
            renderSidebar();
            runSearch();
        }
    }
    if (!place) {
        if (el.modal.open) closeModal();
        return;
    }
    if (!el.modal.open || !samePlace(modal.place, place)) await reopenPlace(place);
}

/** The browser's popstate: the app's own step lands; Back over a box closes the box; else the app goes there. */
function onTravel(event) {
    const entry = event.state?.pb ? event.state : null;
    if (trailHeard(entry)) return;
    const layer = topLayer();
    if (layer && entry) {
        trailStay(entry);
        layer();
        return;
    }
    const direction = entry ? Math.sign(entry.n - trail.n) : 0;
    travelTo(trailMoved(entry), direction);
}

/** The popup's own Back: shown while it leads to the chat, the conversation or the note this one was opened from. */
function showBackButton() {
    el.modalBack.hidden = !(el.modal.open && modal.place && trail.place && trail.n - trail.base >= 2);
}


/**
 * "Your order" sorts the Starred list only: a choice there, right after "Auto sort", and out of the list anywhere else
 * (where a list sorted that way goes back to the automatic sort).
 */
function syncSortChoices() {
    const starredList = state.view === 'prompts' && state.starred;
    if (starredList) el.sort.options[0].after(el.sortCustom); // where it is already, or back in
    else el.sortCustom.remove();
    if (!starredList && state.sort === 'custom') state.sort = 'auto';
    el.sort.value = state.sort;
}

function syncControls() {
    syncSortChoices();
    el.q.value = state.q;
    el.mode.value = state.mode;
    el.scope.value = state.scope;
    el.sort.value = state.sort;
    el.from.value = state.from;
    el.to.value = state.to;
    el.q.placeholder = PLACEHOLDER[state.view];
    el.order.value = state.order;
    el.order.hidden = state.view !== 'conversations';
    if (state.view !== 'conversations') state.tidy = null;
    syncTidy();
    el.hlKind.value = state.kind;
    el.hlKind.hidden = state.view !== 'highlights';
    el.checklistShow.value = state.checklistShow;
    el.checklistShow.hidden = state.view !== 'checklists';
    const notes = state.view === 'notes';
    el.noteOrder.hidden = !notes;
    const code = state.view === 'code';
    // the conversations list, like the highlights and the bin: words only, no filters, nothing to select
    const marked = LIST_VIEWS.includes(state.view);
    // note mode hides the prompt-only controls (field, sort, model); the code view searches inside code, by language;
    // the highlights view finds words in the highlights and their notes, with no filters
    el.mode.hidden = code || marked;
    el.scope.hidden = el.sort.hidden = notes || code || marked;
    el.model.hidden = el.modelLabel.hidden = notes || code;
    el.source.hidden = el.sourceLabel.hidden = notes || code; // chats only, like the model
    el.tagFilter.hidden = el.tagsLabel.hidden = el.manageTags.hidden = code;
    el.languageFilter.hidden = el.languageLabel.hidden = !code;
    el.starred.checked = state.starred;
    el.starredLabel.hidden = notes;
    renderContains();
    el.filters.hidden = marked;
    el.bulk.hidden = code || marked;
    el.moveSelected.hidden = notes; // notes stay in their notebooks
    el.tagSelected.hidden = notes; // chats only, like Move
    el.compareSelected.hidden = notes; // answers only
    el.addBtn.textContent = notes ? '+ Note' : '+ Add';
}

// ---------------------------------------------------------------- data loading

async function refreshWorkspaces() {
    // the keys-and-passwords and recently-deleted counts are extra: if one can't be read, the sidebar shows without it
    [state.workspaces, state.savedSearches, state.secrets, state.trash, state.reminders, state.suggestions,
        state.aiReads, state.pinned, state.checklists] =
        await Promise.all([api.workspaces(), api.savedSearches(), api.secretSummary().catch(() => state.secrets),
            api.trashSummary().catch(() => state.trash), api.reminderSummary(localDay()).catch(() => state.reminders),
            api.suggestionSummary().catch(() => state.suggestions),
            api.aiReadSummary().catch(() => state.aiReads), api.pinnedConversations().catch(() => state.pinned),
            api.checklistSummary().catch(() => state.checklists)]);
    if (state.workspaceId && !state.workspaces.some(w => w.id === state.workspaceId)) {
        state.workspaceId = null;
    }
    state.notebooks = state.view === 'notes' && state.workspaceId ? await api.notebooks(state.workspaceId) : [];
    if (state.notebookId && !state.notebooks.some(n => n.id === state.notebookId)) {
        state.notebookId = null;
    }
    renderSidebar();
    watchSecrets();
}

async function refreshFacets() {
    // no facets; code languages come with a search
    if (state.view === 'code' || LIST_VIEWS.includes(state.view)) return;
    const facets = state.view === 'notes' ? await api.noteFacets(state.workspaceId)
        : await api.promptFacets(state.workspaceId);
    state.facets = facets;
    renderFacets();
}

/** keepSelection: a page change keeps a "Select all N results" selection; any other search starts without one. */
async function runSearch({ keepSelection = false } = {}) {
    const seq = ++state.seq;
    clearTimeout(state.codeRetry);
    let params = {
        q: state.q, mode: state.mode, sort: state.sort, workspaceId: state.workspaceId, tags: state.tags,
        from: state.from, to: state.to, page: state.page, size: PAGE_SIZE,
    };
    if (state.view === 'code') {
        params = { q: state.q, language: state.language, workspaceId: state.workspaceId,
            starred: state.starred || undefined, from: state.from, to: state.to, page: state.page, size: PAGE_SIZE };
    } else if (state.view === 'highlights') {
        params = { q: state.q, workspaceId: state.workspaceId, kind: state.kind, page: state.page, size: PAGE_SIZE };
    } else if (state.view === 'trash') {
        params = { q: state.q, page: state.page, size: PAGE_SIZE };
    } else if (state.view === 'conversations') {
        params = conversationParams(state);
    } else if (state.view === 'reminders') {
        params = { q: state.q, today: localDay() }; // all of them, on one page: people set reminders one at a time
    } else if (state.view === 'suggestions') {
        params = { q: state.q }; // all of them, on one page: a few at a time, each to decide on
    } else if (state.view === 'ai-reads') {
        params = { q: state.q, page: state.page, size: PAGE_SIZE };
    } else if (state.view === 'checklists') {
        params = { q: state.q, workspaceId: state.workspaceId, state: state.checklistShow, page: state.page,
            size: PAGE_SIZE };
    } else if (state.view === 'prompts') {
        params.scope = state.scope;
        params.model = state.model;
        params.source = state.source;
        params.starred = state.starred || undefined;
        params.contains = state.contains;
    } else if (state.notebookId) {
        params.notebookId = state.notebookId;
    }
    if (state.view === 'notes') {
        syncNoteOrder();
        params.sort = 'auto'; // the order picked for the chats (a choice hidden here) never orders the notes
        const order = noteOrderOf(state);
        if (order) params.order = order;
    }
    writeUrl();
    refreshCalendar();
    if (!state.result) {
        el.results.innerHTML = skeleton();
    }
    el.results.setAttribute('aria-busy', 'true');
    try {
        const result = state.view === 'notes' ? await api.searchNotes(params)
            : state.view === 'code' ? await api.searchCode(params)
                : state.view === 'highlights' ? await api.searchHighlights(params)
                    : state.view === 'trash' ? await api.trash(params)
                        : state.view === 'conversations' ? await api.conversations(params)
                            : state.view === 'reminders' ? await api.reminders(params)
                                : state.view === 'suggestions' ? await api.suggestions(params)
                                    : state.view === 'ai-reads' ? await api.aiReads(params)
                                        : state.view === 'checklists' ? await api.checklists(params)
                                            : await api.searchPrompts(params);
        if (seq !== state.seq) return;
        if (result.items.length === 0 && result.total > 0 && state.page > 0) {
            state.page = Math.max(0, Math.ceil(result.total / PAGE_SIZE) - 1);
            return runSearch({ keepSelection });
        }
        const key = selectionKey({ view: state.view, ...params });
        if (state.tidyPick.key !== key) state.tidyPick = emptyTidyPick(key); // a page change keeps what was ticked
        state.result = result;
        state.shown = { key, params };
        if (!keepSelection || state.everything?.key !== key) {
            state.selected = new Set();
            state.everything = null;
        }
        el.results.removeAttribute('aria-busy');
        renderResults();
    } catch (e) {
        if (seq !== state.seq) return;
        state.result = null;
        renderSelectAll();
        el.results.removeAttribute('aria-busy');
        el.results.innerHTML = '<div class="empty-state"><h3>Search failed</h3><p></p></div>';
        el.results.querySelector('p').textContent = e.message;
        el.pager.replaceChildren();
        el.stats.innerHTML = '<span class="err">Error</span>';
        if (e.status === 503 || e.status === 0) checkHealth();
    }
}

async function refreshAll() {
    cal.data = null; // the calendar counts the days again: chats may have come or gone
    cal.error = '';
    let facets = null;
    try {
        await refreshWorkspaces();
        // the filters' choices and counts load beside the list, not before it: counting stored media takes a moment
        facets = refreshFacets().catch(e => toast(e.message, 'error'));
    } catch (e) {
        toast(e.message, 'error');
    }
    await runSearch();
    await facets;
}

function search({ resetPage = true } = {}) {
    if (resetPage) state.page = 0;
    runSearch();
}

// ---------------------------------------------------------------- workspace colours

/**
 * The colours a workspace can have, in the order the form offers them (the server's WorkspaceService.COLORS): any two
 * of them, and each next to the teal of a workspace without one, stay easy to tell apart in both themes.
 */
const WS_COLORS = ['blue', 'yellow', 'red'];
const WS_COLOR_NAMES = { blue: 'Blue', yellow: 'Yellow', red: 'Red' };

/** A workspace's colour by its name (in any case, as the server matches names), '' for none. */
function wsColorOf(name, workspaces = state.workspaces) {
    const key = String(name ?? '').toLowerCase();
    const color = (workspaces ?? []).find(w => String(w.name).toLowerCase() === key)?.color;
    return WS_COLORS.includes(color) ? color : '';
}

/**
 * The dot of a workspace's colour, before its name: the name next to it says which workspace it is. None: nothing, or
 * with {@code room} an empty dot's room, so that names line up with those of workspaces that have one.
 */
function wsDotHtml(color, room = false) {
    if (WS_COLORS.includes(color)) return `<span class="ws-dot ws-${color}" aria-hidden="true"></span>`;
    return room ? '<span class="ws-dot ws-none" aria-hidden="true"></span>' : '';
}

/** A workspace's name on a card or over an open chat or note, after its colour's dot; {@code rest}: HTML after it. */
function wsChipHtml(name, rest = '', color = wsColorOf(name)) {
    return `<span class="card-ws">${wsDotHtml(color)}${escapeHtml(name)}${rest}</span>`;
}

/** The classes that give a card the edge of its workspace's colour ('' for none). */
function wsEdgeClass(color) {
    return WS_COLORS.includes(color) ? ` ws-edge ws-${color}` : '';
}

/** The colours the workspace form offers, as one group, No colour first; the one it has is ticked. */
function wsColorFieldHtml(current) {
    const has = WS_COLORS.includes(current) ? current : '';
    const choice = (value, label) => `<label class="ws-color-choice"><input type="radio" name="ws-color"
        value="${value}"${has === value ? ' checked' : ''}>${wsDotHtml(value)}${label}</label>`;
    return `<fieldset class="form-row ws-color-row" aria-describedby="ws-color-what">
        <legend>Colour</legend>
        <div class="ws-color-choices">${choice('', 'No colour')}${
            WS_COLORS.map(color => choice(color, WS_COLOR_NAMES[color])).join('')}</div>
        <p class="muted small" id="ws-color-what">A dot by its name, and the edge of its chats and notes in every list,
            to tell them apart at a glance.</p>
    </fieldset>`;
}

// ---------------------------------------------------------------- sidebar

/** On a conversation pinned to the top, in the sidebar: the button that takes it off the list (it stays). */
function unpinButtonHtml(name) {
    return '<button class="icon-btn" data-action="unpin" title="Unpin from the top: the conversation stays" '
        + `aria-label="Unpin ${escapeHtml(name)} from the top">×</button>`;
}

function sideItem({ name, count, active, data, folder = false, actions = false, kind = 'workspace', title = name,
    sub = false, addNotebook = false, icon = null, editLabel = 'Rename', archive = null, aiHidden = false,
    color = '', room = false, unpin = false, order = null }) {
    const li = document.createElement('li');
    li.className = `side-item${active ? ' active' : ''}${sub ? ' sub' : ''}${icon === 'star' ? ' starred-entry' : ''}`
        + (archive === 'restore' ? ' archived' : '')
        + (icon === 'code' ? ' code-entry' : '') + (icon === 'key' ? ' secret-entry' : '')
        + (icon === 'trash' ? ' trash-entry' : '') + (icon === 'bell' ? ' remind-entry' : '');
    li.tabIndex = 0;
    if (active) li.setAttribute('aria-current', 'true');
    if (order) li.draggable = true; // a pinned conversation, in its own order: dragged to another place
    Object.entries(data).forEach(([k, v]) => { li.dataset[k] = v; });
    li.innerHTML = `${icon ? ICONS[icon] : folder ? ICONS.folder : ''}${wsDotHtml(color, room)}`
        + `<span class="name" title="${escapeHtml(title)}">${escapeHtml(name)}</span>${aiHidden ? aiHiddenMark() : ''}`
        + (actions || addNotebook || unpin ? `<span class="side-actions">${
            order ? pinOrderButtonsHtml(name, order.at, order.total, MAC, order.action) : ''}${
            unpin ? unpinButtonHtml(name) : ''}${addNotebook
            ? `<button class="icon-btn" data-action="add-notebook" title="New notebook" aria-label="New notebook in ${escapeHtml(name)}">+</button>` : ''}${archive === 'archive' ? `
              <button class="icon-btn" data-action="archive" title="Archive: out of this list, nothing deleted" aria-label="Archive ${escapeHtml(name)}">${ICONS.archive}</button>` : ''}${archive === 'restore' ? `
              <button class="icon-btn" data-action="restore" title="Restore: back in the list" aria-label="Restore ${escapeHtml(name)} to the list">${ICONS.restore}</button>` : ''}${actions ? `
              <button class="icon-btn" data-action="edit" title="${editLabel} ${kind}" aria-label="${editLabel} ${escapeHtml(name)}">✎</button>
              <button class="icon-btn" data-action="delete" title="Delete ${kind}" aria-label="Delete ${escapeHtml(name)}">×</button>` : ''}
           </span>` : '')
        + (count === null ? '' : `<span class="count">${count}</span>`);
    return li;
}

/** The workspaces the sidebar lists, and the archived ones it folds away under Archived; each in its order. */
function workspaceGroups(workspaces) {
    return { listed: workspaces.filter(w => !w.archivedAt), archived: workspaces.filter(w => w.archivedAt) };
}

/** Over the list of an archived workspace: what that means, and Restore. */
function archivedNoteHtml(ws) {
    return `<span>${ICONS.archive}<b>${escapeHtml(ws.name)}</b> is archived: it's out of the sidebar's list, and `
        + 'nothing in it has changed. Its chats still turn up in searches, and a new chat or note saved to it '
        + 'brings it back.</span>'
        + `<button type="button" class="btn btn-outline btn-sm" data-restore-workspace="${ws.id}">Restore</button>`;
}

function archiveToastText(name) {
    return `Archived "${name}": it's under Archived at the end of the list`;
}

function restoreToastText(name) {
    return `"${name}" is back in the list`;
}

/** What hiding a workspace from AI tools does, said by the switch in the workspace form. */
const AI_HIDDEN_WHAT = 'Claude Code, GitHub Copilot and any other AI tool connected to PromptBackup can\'t find or read '
    + 'its chats and notes. Saving new chats to it still works, and here you see everything as before.';

/** The sidebar's sign after the name of a workspace hidden from AI tools, with the same words for a screen reader. */
function aiHiddenMark() {
    return `<span class="ai-hidden-mark" title="Hidden from AI tools">${ICONS.aiHidden}`
        + '<span class="sr-only">, hidden from AI tools</span></span>';
}

/** Over the list of a workspace hidden from AI tools: what that means, and the way back. */
function aiHiddenNoteHtml(ws) {
    return `<span>${ICONS.aiHidden}<b>${escapeHtml(ws.name)}</b> is hidden from AI tools: the AI tools connected to `
        + 'PromptBackup can\'t find or read its chats and notes. Saving new chats to it still works.</span>'
        + `<button type="button" class="btn btn-outline btn-sm" data-show-workspace="${ws.id}">`
        + 'Let AI tools read it</button>';
}

function aiHiddenToastText(name) {
    return `"${name}" is hidden from AI tools: they can't find or read its chats and notes`;
}

function aiShownToastText(name) {
    return `AI tools can read "${name}" again`;
}

/** What is said once a chat's conversation ({@code chats}: how many chats it has) is hidden from AI tools, or shown. */
function conversationHiddenText(chats, on) {
    const what = chats > 1 ? 'this conversation' : 'this chat';
    if (!on) return `AI tools can read ${what} again`;
    return chats > 1 ? `This conversation is hidden from AI tools: they can't find or read its ${chats} chats`
        : 'This chat is hidden from AI tools: they can\'t find or read it';
}

/** The words of the button that hides a conversation from AI tools, or lets them read it again (pressed). */
function aiHideButtonState(on) {
    return on ? { label: 'Hidden from AI tools',
        title: 'AI tools can\'t find or read this conversation: press to let them read it again' }
        : { label: 'Hide from AI tools', title: 'Hide this conversation from AI tools: Claude Code, GitHub Copilot '
            + 'and the others connected to PromptBackup won\'t find or read it. Here you still see it' };
}

/** The button that hides the conversation of chat {@code id} from AI tools; aria-pressed while it is hidden. */
function aiHideButton(id, on, className = 'btn btn-outline') {
    const words = aiHideButtonState(on);
    return button(words.label, `${className} ai-hide-btn`,
        e => setConversationAiHidden(id, e.currentTarget.getAttribute('aria-pressed') !== 'true'),
        { 'aria-pressed': String(on), 'data-id': id, title: words.title }, 'aiHidden');
}

/** Every button for chat {@code id}'s conversation on the page shows whether it is hidden from AI tools. */
function syncAiHideButtons(id, on) {
    const words = aiHideButtonState(on);
    document.querySelectorAll(`.ai-hide-btn[data-id="${id}"]`).forEach(b => {
        b.setAttribute('aria-pressed', String(on));
        b.title = words.title;
        b.querySelector('.label').textContent = words.label;
    });
}

/**
 * Hides the conversation of chat {@code id} from AI tools (nothing asked: Undo) or lets them read it again; the buttons
 * and the cards follow.
 */
async function setConversationAiHidden(id, on) {
    let done;
    try {
        done = await (on ? api.hideChatFromAi(id) : api.showChatToAi(id));
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    syncAiHideButtons(id, on);
    runSearch({ keepSelection: true });
    if (on) undoToast(conversationHiddenText(done.chats, true), () => setConversationAiHidden(id, false));
    else toast(conversationHiddenText(done.chats, false));
}

/** On a chat's card: its conversation is pinned for AI tools, with the same words for a screen reader. */
function aiPinnedMark() {
    return `<span class="ai-pinned-mark" title="Pinned for AI tools">${ICONS.pinned}`
        + '<span class="sr-only">, pinned for AI tools</span></span>';
}

/**
 * What is said once a chat's conversation ({@code chats}: how many chats it has) is pinned for AI tools, or unpinned;
 * {@code hidden}: it is hidden from AI tools, so they don't list it yet.
 */
function conversationPinnedText(chats, on, hidden = false) {
    const what = chats > 1 ? 'This conversation' : 'This chat';
    if (!on) return `${what} is no longer pinned for AI tools`;
    if (hidden) return `${what} is pinned for AI tools, but hidden from them: they list it once you let them read it`;
    return `${what} is pinned for AI tools: in a new session, type @ in Claude Code and pick it`;
}

/** The words of the button that pins a conversation (or {@code what}: a note) for AI tools, or unpins it (pressed). */
function aiPinButtonState(on, what = 'conversation') {
    return on ? { label: 'Pinned for AI tools',
        title: `AI tools list this ${what}, to bring it into a new session: press to unpin it` }
        : { label: 'Pin for AI tools', title: `Pin this ${what} for AI tools, to bring it into a new session in `
            + 'one pick: type @ in Claude Code, or use Add Context in VS Code, and choose it' };
}

/** The button that pins the conversation of chat {@code id} for AI tools; aria-pressed while it is pinned. */
function aiPinButton(id, on, className = 'btn btn-outline') {
    const words = aiPinButtonState(on);
    return button(words.label, `${className} ai-pin-btn`,
        e => setConversationAiPinned(id, e.currentTarget.getAttribute('aria-pressed') !== 'true'),
        { 'aria-pressed': String(on), 'data-id': id, title: words.title }, 'pinned');
}

/** Every button for chat {@code id}'s conversation on the page shows whether it is pinned for AI tools. */
function syncAiPinButtons(id, on) {
    const words = aiPinButtonState(on);
    document.querySelectorAll(`.ai-pin-btn[data-id="${id}"]`).forEach(b => {
        b.setAttribute('aria-pressed', String(on));
        b.title = words.title;
        b.querySelector('.label').textContent = words.label;
    });
}

/**
 * Pins the conversation of chat {@code id} for AI tools (nothing asked: Undo) or unpins it; the buttons and the cards
 * follow. The AI tools connected over MCP list it as a resource from their next session on.
 */
async function setConversationAiPinned(id, on) {
    let done;
    try {
        done = await (on ? api.pinChatForAi(id) : api.unpinChatForAi(id));
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    syncAiPinButtons(id, on);
    runSearch({ keepSelection: true });
    const hidden = document.querySelector(`.ai-hide-btn[data-id="${id}"]`)?.getAttribute('aria-pressed') === 'true';
    if (on) undoToast(conversationPinnedText(done.chats, true, hidden), () => setConversationAiPinned(id, false));
    else toast(conversationPinnedText(done.chats, false));
}

/**
 * What is said once a note is pinned for AI tools, or unpinned; {@code hidden}: its workspace is hidden from AI tools,
 * so they don't list it yet.
 */
function notePinnedText(on, hidden = false) {
    if (!on) return 'This note is no longer pinned for AI tools';
    if (hidden) return 'This note is pinned for AI tools, but its workspace is hidden from them: they list it once '
        + 'you let them read it';
    return 'This note is pinned for AI tools: in a new session, type @ in Claude Code and pick it';
}

/**
 * The button that pins note {@code id} (of workspace {@code workspaceId}) for AI tools: a project brief, a style guide
 * or how you like answers, one pick away in any new session; aria-pressed while it is pinned.
 */
function noteAiPinButton(id, workspaceId, on) {
    const words = aiPinButtonState(on, 'note');
    return button(words.label, 'btn btn-outline btn-sm ai-pin-btn',
        e => setNoteAiPinned(id, workspaceId, e.currentTarget.getAttribute('aria-pressed') !== 'true'),
        { 'aria-pressed': String(on), 'data-note-id': id, title: words.title }, 'pinned');
}

/** Every button for note {@code id} on the page shows whether it is pinned for AI tools. */
function syncNoteAiPinButtons(id, on) {
    const words = aiPinButtonState(on, 'note');
    document.querySelectorAll(`.ai-pin-btn[data-note-id="${id}"]`).forEach(b => {
        b.setAttribute('aria-pressed', String(on));
        b.title = words.title;
        b.querySelector('.label').textContent = words.label;
    });
}

/**
 * Pins note {@code id} for AI tools (nothing asked: Undo) or unpins it; its button and the cards follow. The AI tools
 * connected over MCP list it as a resource from their next session on.
 */
async function setNoteAiPinned(id, workspaceId, on) {
    try {
        await (on ? api.pinNoteForAi(id) : api.unpinNoteForAi(id));
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    syncNoteAiPinButtons(id, on);
    runSearch({ keepSelection: true });
    const hidden = Boolean(state.workspaces.find(w => w.id === workspaceId)?.aiHiddenAt);
    if (on) undoToast(notePinnedText(true, hidden), () => setNoteAiPinned(id, workspaceId, false));
    else toast(notePinnedText(false));
}

/** What the workspace form says it did: made it (hidden from AI tools or not), hid it, let AI tools read it, or saved. */
function workspaceSavedText({ isNew = false, name, hid = false, shown = false }) {
    if (isNew) return `Workspace "${name}" created${hid ? ', hidden from AI tools' : ''}`;
    if (hid) return aiHiddenToastText(name);
    if (shown) return aiShownToastText(name);
    return 'Workspace saved';
}

// ---------------------------------------------------------------- the sidebar's sections, folded away

/** The sidebar's sections that fold away from their headings, by the name each is kept under, in the sidebar's order. */
const SIDE_FOLDS = ['pinned', 'workspaces', 'saved', 'templates', 'notes'];

/** What each section's heading shows, or folds away. */
const SIDE_FOLD_WHAT = { pinned: 'the pinned conversations', workspaces: 'the workspaces',
    saved: 'the saved searches', templates: 'the prompt library', notes: 'your notes' };

/** Where this browser keeps the folded sections (on this PC, like the theme). */
const SIDE_FOLDS_KEY = 'promptbackup.sideFolds';

/** The sections folded on this PC; every one open at first, or when what was kept can't be read. */
function storedFolds(storage = globalThis.localStorage) {
    try {
        const kept = JSON.parse(storage?.getItem(SIDE_FOLDS_KEY) ?? '[]');
        return new Set(Array.isArray(kept) ? SIDE_FOLDS.filter(name => kept.includes(name)) : []);
    } catch {
        return new Set(); // storage switched off or spoilt: every section open, as at first
    }
}

function storeFolds(folded, storage = globalThis.localStorage) {
    const kept = SIDE_FOLDS.filter(name => folded.has(name));
    try {
        if (kept.length) storage?.setItem(SIDE_FOLDS_KEY, JSON.stringify(kept));
        else storage?.removeItem(SIDE_FOLDS_KEY);
    } catch {
        // storage switched off: this page keeps it until it closes
    }
}

/**
 * A section's heading button, open or folded: {@code expanded} for aria-expanded, its {@code title}, and the
 * {@code count} it shows beside the name while folded (how many the section holds; null while open).
 */
function sideFoldState(name, folded, count) {
    const what = SIDE_FOLD_WHAT[name];
    return { expanded: String(!folded), title: folded ? `Show ${what}` : `Fold away ${what}`,
        count: folded ? String(count) : null };
}

const sideFolds = { folded: null }; // read from this PC when the sidebar is first drawn

function foldedSections() {
    sideFolds.folded ??= storedFolds();
    return sideFolds.folded;
}

/**
 * The headings of the sections that fold, as the sidebar is drawn ({@code counts}: how many each holds): a folded
 * section's list is hidden, with whatever else its heading names in aria-controls and the buttons beside the heading,
 * and the heading says how many it holds.
 */
function renderFolds(counts) {
    const folded = foldedSections();
    document.querySelectorAll('.side-fold').forEach(button => {
        const name = button.dataset.fold;
        const shut = folded.has(name);
        const s = sideFoldState(name, shut, counts[name] ?? 0);
        button.setAttribute('aria-expanded', s.expanded);
        button.title = s.title;
        const count = button.querySelector('.count');
        count.hidden = s.count === null;
        count.textContent = s.count ?? '';
        const [list, ...more] = button.getAttribute('aria-controls').split(' ')
            .map(id => document.getElementById(id));
        if (list) list.hidden = shut;
        if (shut) {
            more.forEach(e => { if (e) e.hidden = true; });
            button.closest('.side-title').querySelectorAll('.side-title-btn').forEach(b => { b.hidden = true; });
        }
    });
}

/** A heading clicked (or Enter or Space on it): its section folds away or opens again, and this PC remembers. */
function toggleFold(event) {
    const button = event.target.closest('.side-fold');
    if (!button) return;
    const folded = foldedSections();
    const name = button.dataset.fold;
    if (folded.has(name)) folded.delete(name);
    else folded.add(name);
    storeFolds(folded);
    renderSidebar();
}

/** Whether the Archived fold is open: as last chosen, else open while an archived workspace is on screen. */
const archiveUi = { open: null };

/** The fold at the end of the workspaces that holds the archived ones: a button that opens and closes it. */
function archivedToggle(count, open) {
    const li = document.createElement('li');
    li.className = 'side-item archived-toggle';
    li.dataset.archivedToggle = '1';
    li.innerHTML = `<button type="button" class="archived-btn" aria-expanded="${open}"
        title="Workspaces you archived: out of the list, nothing in them deleted"><span class="chevron"
        aria-hidden="true">›</span><span class="name">Archived</span><span class="count">${count}</span></button>`;
    return li;
}

function toggleArchived() {
    archiveUi.open = el.workspaceList.querySelector('.archived-btn')?.getAttribute('aria-expanded') !== 'true';
    renderSidebar();
    el.workspaceList.querySelector('.archived-btn')?.focus();
}

/**
 * Archives a workspace (out of the sidebar's list, nothing in it touched; Undo) or puts it back, and gives the keys to
 * where it went.
 */
async function setArchived(ws, on) {
    if (!ws) return;
    try {
        await (on ? api.archiveWorkspace(ws.id) : api.restoreWorkspace(ws.id));
        await refreshWorkspaces();
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    const item = el.workspaceList.querySelector(`.side-item[data-ws="${ws.id}"]`);
    if (on) {
        undoToast(archiveToastText(ws.name), () => setArchived(ws, false));
        (item ?? el.workspaceList.querySelector('.archived-btn'))?.focus();
    } else {
        toast(restoreToastText(ws.name));
        item?.focus();
    }
}

/** Over the list of an archived workspace on screen: that it is archived, and Restore (said once, when it changes). */
function renderArchivedNote() {
    const ws = state.workspaceId ? state.workspaces.find(w => w.id === state.workspaceId && w.archivedAt) : null;
    const shown = Boolean(ws) && WORKSPACE_VIEWS.includes(state.view);
    const key = shown ? `${ws.id}|${ws.name}` : '';
    el.archivedNote.hidden = !shown;
    if (el.archivedNote.dataset.key === key) return;
    el.archivedNote.dataset.key = key;
    el.archivedNote.innerHTML = shown ? archivedNoteHtml(ws) : '';
}

/**
 * Hides a workspace from AI tools (nothing asked: Undo) or lets them read it again, and gives the keys to the
 * workspace in the sidebar.
 */
async function setAiHidden(ws, on) {
    if (!ws) return;
    try {
        await (on ? api.hideWorkspaceFromAi(ws.id) : api.showWorkspaceToAi(ws.id));
        await refreshWorkspaces();
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    if (on) undoToast(aiHiddenToastText(ws.name), () => setAiHidden(ws, false));
    else toast(aiShownToastText(ws.name));
    el.workspaceList.querySelector(`.side-item[data-ws="${ws.id}"]`)?.focus();
}

/**
 * Over the list of a workspace hidden from AI tools on screen: that it is, and the way back (said once, when it
 * changes).
 */
function renderAiHiddenNote() {
    const ws = state.workspaceId ? state.workspaces.find(w => w.id === state.workspaceId && w.aiHiddenAt) : null;
    const shown = Boolean(ws) && WORKSPACE_VIEWS.includes(state.view);
    const key = shown ? `${ws.id}|${ws.name}` : '';
    el.aiHiddenNote.hidden = !shown;
    if (el.aiHiddenNote.dataset.key === key) return;
    el.aiHiddenNote.dataset.key = key;
    el.aiHiddenNote.innerHTML = shown ? aiHiddenNoteHtml(ws) : '';
}

/** The lists that show one workspace's things when one is picked. */
const WORKSPACE_VIEWS = ['prompts', 'code', 'highlights', 'conversations', 'notes', 'checklists'];

/** Which sidebar entry has the keyboard focus (its data-* values), so a re-render can give it back. */
function focusedSideItem() {
    const li = document.activeElement?.closest?.('.side-list .side-item');
    return li ? JSON.stringify(li.dataset) : null;
}

function renderSidebar() {
    const focused = focusedSideItem();
    const totalPrompts = state.workspaces.reduce((n, w) => n + w.promptCount, 0);
    const totalNotes = state.workspaces.reduce((n, w) => n + w.noteCount, 0);
    const totalStarred = state.workspaces.reduce((n, w) => n + (w.starredCount ?? 0), 0);
    const totalCode = state.workspaces.reduce((n, w) => n + (w.codeCount ?? 0), 0);
    // while a saved search is on screen, it is the one entry marked as the current place
    const shown = activeSavedSearch();
    const prompts = state.view === 'prompts' && !shown;
    const notes = state.view === 'notes' && !shown;
    const code = state.view === 'code';
    const marked = state.view === 'highlights';
    const conversations = state.view === 'conversations';
    const checklists = state.view === 'checklists';
    // the workspaces in use, then the archived ones folded under Archived (open while one of them is on screen)
    const { listed, archived } = workspaceGroups(state.workspaces);
    const archivedOpen = archiveUi.open ?? archived.some(w => w.id === state.workspaceId);
    // a workspace hidden from AI tools carries a sign after its name; its form holds that switch, so it is "Edit"
    const workspaceTitle = (w, isArchived) => `${w.path ? `${w.name} — ${w.path}` : w.name}`
        + `${isArchived ? ' (archived)' : ''}${w.aiHiddenAt ? ' (hidden from AI tools)' : ''}`;
    // once one has a colour, the others keep the room of its dot: the names line up
    const colored = state.workspaces.some(w => WS_COLORS.includes(w.color));
    const workspaceItem = (w, isArchived = false, order = null) => sideItem({ name: w.name, count: w.promptCount,
        actions: true, archive: isArchived ? 'restore' : 'archive', sub: isArchived, editLabel: 'Edit',
        aiHidden: Boolean(w.aiHiddenAt), color: w.color, room: colored, title: workspaceTitle(w, isArchived), order,
        active: (prompts || code || marked || conversations || checklists) && state.workspaceId === w.id,
        data: { view: 'prompts', ws: w.id } });

    el.workspaceList.replaceChildren(
        sideItem({ name: 'All workspaces', count: totalPrompts, active: prompts && !state.workspaceId && !state.starred,
            data: { view: 'prompts', ws: '' } }),
        sideItem({ name: 'Conversations', count: null, icon: 'conversation',
            title: 'Every conversation once, by its name: open it at its first or its last question',
            active: conversations && !state.workspaceId, data: { view: 'conversations', ws: '' } }),
        sideItem({ name: 'Starred', count: totalStarred, icon: 'star', title: 'Starred answers from every workspace',
            active: prompts && !state.workspaceId && state.starred, data: { view: 'prompts', ws: '', starred: '1' } }),
        // while there are some (or the list is on screen): the chats to come back to, with how many are due
        ...(state.reminders?.count > 0 || state.view === 'reminders' ? [sideItem({ name: 'Reminders',
            count: reminderSideCount(state.reminders), icon: 'bell',
            title: `Chats to come back to: ${remindersStats({ total: state.reminders?.count ?? 0,
                due: state.reminders?.due ?? 0 })}`,
            active: state.view === 'reminders', data: { view: 'reminders', ws: '' } })] : []),
        // once an answer has a checklist (or while the list is on screen): the to-do lists and the items left
        ...(state.checklists?.total > 0 || checklists ? [sideItem({ name: 'Checklists',
            count: state.checklists?.open || null, icon: 'checklist', title: checklistSideTitle(state.checklists),
            active: checklists && !state.workspaceId, data: { view: 'checklists', ws: '' } })] : []),
        // while some wait (or the list is on screen): changes an AI tool suggested, to apply or dismiss
        ...(state.suggestions?.count > 0 || state.view === 'suggestions' ? [sideItem({ name: 'Suggestions',
            count: state.suggestions?.count ?? 0, icon: 'idea',
            title: 'Changes your AI tool suggested for your chats: apply or dismiss each one',
            active: state.view === 'suggestions', data: { view: 'suggestions', ws: '' } })] : []),
        // once an AI tool read something (or while the list is on screen): what the AI tools read, and when
        ...(state.aiReads?.count > 0 || state.view === 'ai-reads' ? [sideItem({ name: 'Read by AI tools',
            count: null, icon: 'aiShown',
            title: `What the AI tools connected to PromptBackup searched and read, the last ${
                state.aiReads?.keepDays ?? 30} days`,
            active: state.view === 'ai-reads', data: { view: 'ai-reads', ws: '' } })] : []),
        sideItem({ name: 'Code', count: totalCode, icon: 'code',
            title: 'Code from the answers of every workspace, ready to copy', active: code && !state.workspaceId,
            data: { view: 'code', ws: '' } }),
        sideItem({ name: 'Highlights', count: totalHighlights(), icon: 'highlight',
            title: 'Passages you highlighted in your chats, with your notes', active: marked && !state.workspaceId,
            data: { view: 'highlights', ws: '' } }),
        // a look back at a year of chats, once there are some
        ...(totalPrompts > 0 ? [sideItem({ name: `Your ${recapYear()}`, count: null, icon: 'year',
            title: `Your year with AI: chats per month, tools, models and topics, ${placeNotes(cloudEdition).year}`, active: false,
            data: { recap: '1' } })] : []),
        // only while something was found: a list to act on, not a place to browse
        ...(state.secrets?.count > 0 ? [sideItem({ name: 'Keys and passwords', count: state.secrets.count, icon: 'key',
            title: 'Keys, tokens and passwords pasted into your chats: check them and blank them out', active: false,
            data: { secrets: '1' } })] : []),
        // while it holds something (or is on screen): the chats deleted in the last 30 days, to bring back
        ...(state.trash?.count > 0 || state.view === 'trash' ? [sideItem({ name: 'Recently deleted',
            count: state.trash?.count ?? 0, icon: 'trash',
            title: `Chats you deleted: they stay ${state.trash?.keepDays ?? 30} days, so you can bring them back`,
            active: state.view === 'trash', data: { view: 'trash', ws: '' } })] : []),
        // the workspaces in use, in your order (Move up and down, Alt+arrows, a drag; else by name)
        ...listed.map((w, i) => workspaceItem(w, false,
            listed.length > 1 ? { at: i, total: listed.length, action: 'ws' } : null)),
        ...(archived.length ? [archivedToggle(archived.length, archivedOpen)] : []),
        ...(archivedOpen ? archived.map(w => workspaceItem(w, true)) : []));
    el.workspacesAz.hidden = !workspacesInOwnOrder(state.workspaces);

    // the conversations pinned to the top, in your order (Move up and down, Alt+arrows, a drag; else the newest pin
    // first): one click opens each where it was being read; "Newest first" while the order is your own
    const pinned = state.pinned?.items ?? [];
    const pinnedRoom = pinned.some(p => wsColorOf(p.workspace));
    el.pinnedSection.hidden = !state.pinned?.items?.length;
    el.pinnedNewest.hidden = !pinsInOwnOrder(pinned);
    el.pinnedList.replaceChildren(...pinned.map((p, i) =>
        sideItem({ name: pinnedName(p), count: null, unpin: true, color: wsColorOf(p.workspace), room: pinnedRoom,
            title: pinnedSideTitle(p), active: false, data: { pinned: p.firstId },
            order: pinned.length > 1 ? { at: i, total: pinned.length } : null })));

    el.savedSection.hidden = state.savedSearches.length === 0;
    el.savedList.replaceChildren(...state.savedSearches.map(s => sideItem({ name: s.name, count: null, icon: 'search',
        actions: true, kind: 'saved search', title: `${s.name}\n${describeSearch(s)}`, active: shown?.id === s.id,
        data: { saved: s.id } })));

    // the prompt library's page first, then each prompt to fill in and copy at once
    el.templatesList.replaceChildren(librarySideItem(), ...state.templates.map(t => sideItem({ name: t.name,
        count: null, icon: 'template', actions: true, kind: 'prompt', editLabel: 'Edit', title: templateTitle(t),
        active: false, data: { template: t.id } })));
    el.templatesHint.hidden = state.templates.length > 0;

    el.notesList.replaceChildren(
        sideItem({ name: 'All notes', count: totalNotes, active: notes && !state.workspaceId,
            data: { view: 'notes', ws: '' } }),
        ...state.workspaces.filter(w => !w.archivedAt || w.id === state.workspaceId).flatMap(w => {
            const folder = sideItem({ name: w.name, count: w.noteCount, folder: true, addNotebook: true,
                aiHidden: Boolean(w.aiHiddenAt), title: `${w.name}${w.aiHiddenAt ? ' (hidden from AI tools)' : ''}`,
                active: notes && state.workspaceId === w.id && !state.notebookId, data: { view: 'notes', ws: w.id } });
            if (state.view !== 'notes' || state.workspaceId !== w.id) return [folder];
            return [folder, ...state.notebooks.map(nb => sideItem({ name: nb.name, count: nb.noteCount, sub: true,
                actions: true, kind: 'notebook', active: notes && state.notebookId === nb.id,
                data: { view: 'notes', ws: w.id, notebook: nb.id } }))];
        }));
    // a folded section shows only its heading, with how many it holds
    renderFolds({ pinned: pinned.length, workspaces: state.workspaces.length,
        saved: state.savedSearches.length, templates: state.templates.length, notes: totalNotes });
    updateSaveButton();
    renderArchivedNote();
    renderAiHiddenNote();
    showPlace();
    if (focused) {
        const li = [...document.querySelectorAll('.side-list .side-item')]
            .find(i => JSON.stringify(i.dataset) === focused);
        (li?.querySelector('.archived-btn') ?? li)?.focus(); // the fold's own button holds the keys
    }

    el.datalist.replaceChildren(...state.workspaces.map(w => {
        const option = document.createElement('option');
        option.value = w.name;
        return option;
    }));
}

/**
 * Where a sidebar item leads. "All workspaces" shows every answer, so the starred filter goes off; "Starred" shows
 * the starred answers of every workspace; "Code" the code, "Highlights" the highlights and "Conversations" the
 * conversations of every workspace; a workspace or notebook keeps the starred filter as it was, and a workspace picked
 * in the code, highlights or conversations view shows that workspace's code, highlights or conversations.
 */
function sidebarTarget(current, data) {
    let view = data.view;
    const workspaceId = data.ws ? Number(data.ws) : null;
    const notebookId = data.notebook ? Number(data.notebook) : null;
    let starred = current.starred;
    if (view === 'prompts' && data.starred === '1') starred = true;
    else if ((['prompts', 'code'].includes(view) || LIST_VIEWS.includes(view)) && workspaceId === null) {
        starred = false;
    }
    if (view === 'prompts' && workspaceId !== null
        && ['code', 'highlights', 'conversations', 'checklists'].includes(current.view)) {
        view = current.view;
    }
    return { view, workspaceId, notebookId, starred };
}

function onSidebarClick(event) {
    const item = event.target.closest('.side-item');
    if (!item) return;
    if (item.dataset.archivedToggle) return toggleArchived();
    if (item.dataset.secrets) return openSecrets();
    if (item.dataset.recap) return openRecap();
    const action = event.target.closest('[data-action]')?.dataset.action;
    const wsId = item.dataset.ws ? Number(item.dataset.ws) : null;
    const notebookId = item.dataset.notebook ? Number(item.dataset.notebook) : null;
    if (action === 'ws-up' || action === 'ws-down') {
        return moveWorkspaceFrom(event.target.closest('[data-action]'), wsId, event.shiftKey,
            event.detail === 0);
    }
    if (notebookId && action === 'edit') return openNotebookForm(state.notebooks.find(n => n.id === notebookId));
    if (notebookId && action === 'delete') return deleteNotebook(state.notebooks.find(n => n.id === notebookId));
    if (action === 'add-notebook') return openNewNotebookForm(state.workspaces.find(w => w.id === wsId));
    if (action === 'archive' || action === 'restore') return setArchived(state.workspaces.find(w => w.id === wsId),
        action === 'archive');
    if (action === 'edit') return openWorkspaceForm(state.workspaces.find(w => w.id === wsId));
    if (action === 'delete') return deleteWorkspace(state.workspaces.find(w => w.id === wsId));
    goTo(item.dataset);
}

/** Goes where a sidebar entry leads (its data-* values: view, ws, notebook, starred), as a click on it does. */
function goTo(data) {
    const next = sidebarTarget(state, data);
    if (next.view === state.view && next.workspaceId === state.workspaceId && next.notebookId === state.notebookId
        && next.starred === state.starred) return;
    const workspaceChanged = next.view !== state.view || next.workspaceId !== state.workspaceId;
    if (next.view !== state.view) {
        state.language = '';
        state.kind = '';
    }
    Object.assign(state, next);
    if (workspaceChanged) {
        state.tags = [];
        state.model = '';
    }
    syncControls();
    state.page = 0;
    trailPush(); // a new entry: Back comes back to the place before
    (workspaceChanged ? refreshAll() : (renderSidebar(), runSearch())).catch?.(e => toast(e.message, 'error'));
}

// ---------------------------------------------------------------- keys and passwords

/** Kinds a sentence names in lower case ("this password"); the others are names ("this OpenAI API key"). */
const PLAIN_SECRET_KINDS = new Set(['password', 'connection-password', 'secret', 'private-key', 'bearer-token', 'jwt',
    'basic-auth']);

function secretNoun(item) {
    return PLAIN_SECRET_KINDS.has(item.kind) ? item.label.charAt(0).toLowerCase() + item.label.slice(1) : item.label;
}

/** What the "Keys and passwords" page says first; `cloud`: the cloud edition, which has no Sync to cloud to name. */
function secretsIntro(cloud) {
    const intro = 'Keys, tokens and passwords pasted into a chat stay in it, and go wherever the chat goes: exports, '
        + 'copies, other AI tools. Blank out the real ones: only the value changes, the rest of the chat stays as it is.';
    return cloud ? intro : `${intro} Nothing leaves this PC unless you turn on Sync to cloud. It blanks the keys and `
        + 'passwords PromptBackup recognises before sending, and the check can miss some.';
}

/** The line above the list: what was found, how much of it is listed, how many older chats are still being checked. */
function secretsHeadline({ total, answers, pending }, shown = Infinity) {
    const parts = [];
    if (total > 0) parts.push(`Found ${total.toLocaleString('en-US')} in ${plural(answers, 'chat')}.`);
    if (total > shown) {
        parts.push(`The newest ${shown.toLocaleString('en-US')} are listed: blank those out to see the rest.`);
    }
    if (pending > 0) parts.push(`Still checking ${plural(pending, 'older chat')}…`);
    return parts.length ? parts.join(' ') : 'Nothing found. PromptBackup checks every chat it saves.';
}

/**
 * What the question says of the other copies of these: only this place changes, and Sync to cloud masks them or can
 * send them. An item's `copiesMasked` says which; a short value, a word or a name in code is not remembered.
 */
function secretCopies(items) {
    const rest = items.filter(i => !i.copiesMasked).length;
    const unchanged = ' Other copies are not changed';
    if (rest === 0) return `${unchanged}; Sync to cloud masks exact copies in what it sends.`;
    if (rest === items.length) return `${unchanged}, and Sync to cloud can send them.`;
    return `${unchanged}. Sync to cloud masks exact copies of ${(items.length - rest).toLocaleString('en-US')} of `
        + `these, and can send copies of the other ${rest === 1 ? 'one' : rest.toLocaleString('en-US')}.`;
}

/**
 * The question before blanking out: what the text becomes, that it can't be undone (backups keep the old text), and,
 * on the desktop, what becomes of other copies. `cloud`: the cloud edition, which has no Sync to cloud.
 */
function secretConfirm(items, cloud) {
    const tail = 'This can’t be undone, and backup files saved before now still contain';
    const copies = cloud ? '' : secretCopies(items);
    if (items.length === 1) {
        return `Blank out this ${secretNoun(items[0])}? It becomes ${items[0].replacement} in the chat. ${tail} it.`
            + copies;
    }
    const chats = new Set(items.map(i => i.promptId)).size;
    return `Blank out all ${items.length.toLocaleString('en-US')} in ${plural(chats, 'chat')}? Each becomes a note `
        + `like ${items[0].replacement}. ${tail} them.${copies}`;
}

/** What blanking out did, for the message afterwards. */
function secretDone({ removed, answers, skipped }) {
    const one = skipped === 1;
    if (removed === 0) {
        return one
            ? 'Nothing blanked out: it was skipped because its chat changed since it was checked. It was checked again'
            : `Nothing blanked out: ${skipped} were skipped because their chats changed since they were checked. `
                + 'They were checked again';
    }
    const done = `Blanked out ${removed.toLocaleString('en-US')} in ${plural(answers, 'chat')}`;
    if (!skipped) return done;
    return one ? `${done}. 1 was skipped: its chat changed since it was checked, so it was checked again`
        : `${done}. ${skipped} were skipped: their chats changed since they were checked, so they were checked again`;
}

let secretsTimer = null;

/** While older chats are still being checked, looks again every 10 seconds, so the sidebar count keeps up. */
function watchSecrets() {
    clearTimeout(secretsTimer);
    if (!(state.secrets?.pending > 0)) return;
    secretsTimer = setTimeout(async () => {
        try {
            const next = await api.secretSummary();
            const changed = next.count !== state.secrets?.count;
            state.secrets = next;
            if (changed) renderSidebar();
        } catch {
            // busy or stopping: the next look tries again
        }
        watchSecrets();
    }, 10_000);
}

/**
 * The "Keys and passwords" list: what was found in the saved chats (never the values: a few characters, the kind and
 * the text around them), each to blank out, mark "not a secret" (with Undo) or open. {@code focus}: which row's
 * "Blank out" gets the keyboard after an action (the next one moves up into its place).
 */
async function openSecrets({ focus = null, notice = null } = {}) {
    let list;
    try {
        list = await api.secrets();
    } catch (e) {
        return toast(e.message, 'error');
    }
    const changed = list.total !== state.secrets?.count;
    state.secrets = { count: list.total, answers: list.answers, pending: list.pending };
    if (changed) renderSidebar();
    watchSecrets();

    const intro = document.createElement('p');
    intro.className = 'secrets-intro';
    intro.textContent = secretsIntro(cloudEdition);
    const body = [intro];
    if (notice) body.push(secretNotice(notice));
    const headline = document.createElement('p');
    headline.className = 'secrets-headline';
    headline.textContent = secretsHeadline(list, list.items.length);
    body.push(headline);
    const ul = document.createElement('ul');
    ul.className = 'secret-list';
    ul.setAttribute('aria-label', 'Keys and passwords found');
    list.items.forEach((item, i) => ul.append(secretRow(item, i)));
    if (list.items.length) body.push(ul);

    const close = button('Close', 'btn btn-outline', closeModal);
    const foot = [close];
    if (list.items.length > 1) {
        foot.push(button(`Blank out all (${list.items.length.toLocaleString('en-US')})`, 'btn btn-danger',
            () => blankOut(list.items, 0)));
    }
    openModal({ title: 'Keys and passwords in your chats', body, foot });
    if (focus !== null) {
        const targets = [...ul.querySelectorAll('[data-act="redact"]')];
        (targets[Math.min(focus, targets.length - 1)] ?? close).focus();
    }
}

function secretRow(item, index) {
    const li = document.createElement('li');
    li.className = 'secret-item';
    const head = document.createElement('div');
    head.className = 'secret-head';
    const name = document.createElement('strong');
    name.textContent = item.label;
    const hint = document.createElement('code');
    hint.className = 'secret-hint';
    hint.textContent = item.hint;
    hint.title = 'Only a few characters are shown';
    const size = document.createElement('span');
    size.className = 'secret-size';
    size.textContent = plural(item.length, 'character');
    head.append(name, ' ', hint, ' ', size);

    const where = document.createElement('div');
    where.className = 'secret-where';
    where.textContent = `In the ${item.field === 'prompt' ? 'question' : 'answer'} of “${item.question || 'a chat'}”`;
    const meta = document.createElement('div');
    meta.className = 'secret-meta';
    meta.textContent = [item.workspace, formatDate(item.createdAt), item.model].filter(Boolean).join(' · ');

    // the text around it, as text: whatever the chat holds never becomes markup
    const context = document.createElement('div');
    context.className = 'secret-context';
    const mark = document.createElement('mark');
    mark.textContent = item.label;
    context.append(item.before, mark, item.after);

    const what = `${item.label} ${item.hint}`;
    const actions = document.createElement('div');
    actions.className = 'secret-actions';
    actions.append(
        button('Blank out', 'btn btn-sm btn-danger', () => blankOut([item], index),
            { 'data-act': 'redact', 'aria-label': `Blank out ${what}` }),
        button('Not a secret', 'btn btn-sm btn-outline', () => notASecret(item, index),
            { 'aria-label': `${what} is not a secret` }),
        button('Open chat', 'btn btn-sm btn-outline', () => openPrompt(item.promptId),
            { 'aria-label': `Open the chat with ${what}` }));
    li.append(head, where, meta, context, actions);
    return li;
}

async function blankOut(items, index) {
    const question = secretConfirm(items, cloudEdition);
    if (!await confirmDialog(question, items.length === 1 ? 'Blank out' : 'Blank out all')) return;
    let result;
    try {
        result = await api.redactSecrets(items.map(i => i.id));
    } catch (e) {
        return toast(e.message, 'error');
    }
    toast(secretDone(result), result.removed ? 'info' : 'error');
    await openSecrets({ focus: index });
    refreshAll(); // the chats changed: their cards, tags and code
}

async function notASecret(item, index) {
    let removed;
    try {
        ({ removed } = await api.ignoreSecret(item.id));
    } catch (e) {
        return toast(e.message, 'error');
    }
    toast('Marked as not a secret. Undo is at the top of the list');
    await openSecrets({ focus: index, notice: { item, removed } });
}

/** Says what "Not a secret" did, with Undo: the value is listed again wherever it is. */
function secretNotice({ item, removed }) {
    const p = document.createElement('p');
    p.className = 'secret-notice';
    const where = removed > 1 ? ` (found in ${plural(removed, 'place')})` : '';
    p.append(`${item.label} ${item.hint} is marked as not a secret${where}: it isn’t listed any more. `);
    p.append(button('Undo', 'text-btn', async () => {
        try {
            await api.unignoreSecret(item.id);
        } catch (e) {
            return toast(e.message, 'error');
        }
        toast('Listed again');
        await openSecrets({ focus: 0 });
    }));
    return p;
}

// ---------------------------------------------------------------- saved searches

/** What makes one search differ from another in its view: not the page, nor the order the tags were picked in. */
function searchKey(s) {
    const notes = s.view === 'notes';
    return JSON.stringify([notes ? 'notes' : 'prompts', s.workspaceId ?? null, notes ? (s.notebookId ?? null) : null,
        s.q ?? '', s.mode || 'fulltext', notes ? 'all' : (s.scope || 'all'), s.sort || 'auto',
        notes ? '' : (s.model || ''), [...(s.tags ?? [])].sort(), s.from || '', s.to || '', !notes && !!s.starred,
        notes ? [] : CONTENT_KINDS.filter(kind => (s.contains ?? []).includes(kind)), notes ? '' : (s.source || '')]);
}

/** The search a saved search stands for, on its first page. */
function savedSearchState(s) {
    const notes = s.view === 'notes';
    return {
        view: notes ? 'notes' : 'prompts', workspaceId: s.workspaceId ?? null,
        notebookId: notes ? (s.notebookId ?? null) : null, q: s.q ?? '', mode: s.mode || 'fulltext',
        scope: s.scope || 'all', sort: s.sort || 'auto', model: notes ? '' : (s.model ?? ''),
        source: notes ? '' : (s.source ?? ''), tags: [...(s.tags ?? [])], from: s.from ?? '', to: s.to ?? '',
        starred: !notes && !!s.starred,
        contains: notes ? [] : CONTENT_KINDS.filter(kind => (s.contains ?? []).includes(kind)), page: 0,
    };
}

/** What "Save search" sends: the search box and the filters as they are. */
function searchRequest(s, name) {
    const notes = s.view === 'notes';
    return {
        name, view: notes ? 'notes' : 'prompts', workspaceId: s.workspaceId ?? null,
        notebookId: notes ? (s.notebookId ?? null) : null, q: s.q, mode: s.mode, scope: s.scope, sort: s.sort,
        model: notes ? null : (s.model || null), source: notes ? null : (s.source || null), tags: [...s.tags],
        from: s.from || null, to: s.to || null,
        starred: !notes && !!s.starred, contains: notes ? [] : [...(s.contains ?? [])],
    };
}

function dateRangeText(from, to) {
    if (from && to) return `${from} to ${to}`;
    if (from) return `from ${from}`;
    return to ? `until ${to}` : '';
}

const SEARCH_NAME_MAX = 80;

/** The name "Save search" suggests: the search text, else what the filters pick, plus where it looks. */
function defaultSearchName(s, workspace = '', notebook = '') {
    const notes = s.view === 'notes';
    let what = s.q.trim();
    if (!what) {
        const parts = [];
        if (!notes && s.starred) parts.push('Starred');
        if (!notes && s.contains?.length) {
            parts.push(`${parts.length ? 'with' : 'With'} ${s.contains.map(k => CONTENT_WORDS[k]).join(' + ')}`);
        }
        if (!notes && s.source) parts.push(`${parts.length ? 'from' : 'From'} ${toolName(s.source)}`);
        if (!notes && s.model) parts.push(s.model);
        if (s.tags.length) parts.push(`tagged ${s.tags.join(' + ')}`);
        const dates = dateRangeText(s.from, s.to);
        if (dates) parts.push(dates);
        what = parts.join(', ') || (notes ? 'Notes' : 'Answers');
    }
    let where = '';
    if (notes) where = notebook ? ` in ${workspace} › ${notebook}` : workspace ? ` in ${workspace} notes` : ' in notes';
    else if (workspace) where = ` in ${workspace}`;
    const name = what + where + (!notes && s.starred && s.q.trim() ? ' (starred)' : '');
    return name.length > SEARCH_NAME_MAX ? `${name.slice(0, SEARCH_NAME_MAX - 1)}…` : name;
}

const MODE_WORDS = { fuzzy: 'fuzzy', exact: 'exact text', regex: 'regular expression' };
const SCOPE_WORDS = { prompt: 'prompt only', response: 'response only' };
const SORT_WORDS = { relevance: 'best match first', newest: 'newest first', oldest: 'oldest first',
    custom: 'in your order' };

/** In plain words, what a saved search finds (its sidebar tooltip, and the line in the save dialog). */
function describeSearch(s) {
    const notes = s.view === 'notes';
    let text = notes ? 'Notes' : 'Answers';
    if (s.q) text += ` matching “${s.q}”`;
    text += s.workspace ? ` in ${s.workspace}${notes && s.notebook ? ` › ${s.notebook}` : ''}` : ' in every workspace';
    const extras = [];
    if (!notes && s.starred) extras.push('starred only');
    if (!notes && s.contains?.length) extras.push(`containing ${s.contains.map(k => CONTENT_WORDS[k]).join(' + ')}`);
    if (!notes && s.source) extras.push(`from ${toolName(s.source)}`);
    if (!notes && s.model) extras.push(`model ${s.model}`);
    if (s.tags?.length) extras.push(`tags ${s.tags.join(' + ')}`);
    const dates = dateRangeText(s.from, s.to);
    if (dates) extras.push(dates);
    if (MODE_WORDS[s.mode]) extras.push(MODE_WORDS[s.mode]);
    if (!notes && SCOPE_WORDS[s.scope]) extras.push(SCOPE_WORDS[s.scope]);
    if (SORT_WORDS[s.sort]) extras.push(SORT_WORDS[s.sort]);
    return extras.length ? `${text}: ${extras.join(', ')}` : text;
}

/** The saved search the page shows right now, if any. */
function activeSavedSearch() {
    const key = searchKey(state);
    return state.savedSearches.find(s => searchKey(savedSearchState(s)) === key) ?? null;
}

/** "Save search" appears while a search or filter is on, unless a saved search is exactly that. */
function updateSaveButton() {
    // saved searches keep answer and note searches; the code view is one click away in the sidebar
    el.saveSearch.hidden = ['code', 'highlights', 'trash', 'conversations'].includes(state.view) || !hasFilters()
        || activeSavedSearch() !== null;
    // the Highlights list's own button: every highlight it finds, gathered into a note
    el.gather.hidden = state.view !== 'highlights' || !state.result?.total;
    // and beside it: all of them as one message, to carry on in a new chat in any AI tool
    el.continueHighlights.hidden = el.gather.hidden;
}

function onSavedClick(event) {
    const item = event.target.closest('.side-item');
    const saved = item && state.savedSearches.find(s => s.id === Number(item.dataset.saved));
    if (!saved) return;
    const action = event.target.closest('[data-action]')?.dataset.action;
    if (action === 'edit') return openSavedSearchForm(saved);
    if (action === 'delete') return deleteSavedSearch(saved);
    applySavedSearch(saved);
}

function applySavedSearch(saved) {
    const next = savedSearchState(saved);
    if (searchKey(next) === searchKey(state) && state.page === 0) return;
    const workspaceChanged = next.view !== state.view || next.workspaceId !== state.workspaceId;
    Object.assign(state, next);
    syncControls();
    trailPush(); // a new entry: Back comes back to the place before
    if (workspaceChanged) return refreshAll();
    renderFacets();
    renderSidebar();
    runSearch();
}

/** Reloads the list; the keyboard focus goes to that saved search's entry, else the first entry, else the search box. */
async function reloadSavedSearches(focusId = null) {
    state.savedSearches = await api.savedSearches();
    renderSidebar();
    (el.savedList.querySelector(`.side-item[data-saved="${focusId}"]`)
        ?? el.savedList.querySelector('.side-item') ?? el.q).focus();
}

function openSaveSearchForm() {
    const workspace = workspaceName(state.workspaceId);
    const notebook = state.view === 'notes' ? state.notebooks.find(n => n.id === state.notebookId)?.name ?? '' : '';
    const name = input(defaultSearchName(state, workspace, notebook), { maxlength: 255 });
    const what = document.createElement('p');
    what.className = 'save-search-what';
    what.textContent = describeSearch({ ...searchRequest(state, ''), workspace, notebook });
    const hint = document.createElement('p');
    hint.className = 'muted small';
    hint.textContent = 'It goes in the sidebar under Saved searches. One click runs it again, with every filter.';
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            const saved = await api.createSavedSearch(searchRequest(state, name.value));
            closeModal();
            toast(`Search saved as “${saved.name}”`);
            await reloadSavedSearches(saved.id);
        } catch (e) {
            error.textContent = e.message;
        }
    };
    name.addEventListener('keydown', e => { if (e.key === 'Enter') save(); });
    openModal({
        title: 'Save search',
        body: [formRow('Name', name), what, hint],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal()),
            button('Save search', 'btn btn-primary', save)],
        narrow: true,
        form: true,
    });
    name.focus();
    name.select();
}

function openSavedSearchForm(saved) {
    const name = input(saved.name, { maxlength: 255 });
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            await api.renameSavedSearch(saved.id, name.value);
            closeModal();
            toast('Saved search renamed');
            await reloadSavedSearches(saved.id);
        } catch (e) {
            error.textContent = e.message;
        }
    };
    name.addEventListener('keydown', e => { if (e.key === 'Enter') save(); });
    openModal({
        title: 'Rename saved search',
        body: [formRow('Name', name)],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal()), button('Save', 'btn btn-primary', save)],
        narrow: true,
        form: true,
    });
    name.focus();
}

async function deleteSavedSearch(saved) {
    const message = `Delete the saved search "${saved.name}"? Only the search goes; every answer and note it finds stays.`;
    if (!await confirmDialog(message, 'Delete saved search')) return;
    try {
        await api.deleteSavedSearch(saved.id);
        toast(`Saved search "${saved.name}" deleted`);
        await reloadSavedSearches();
    } catch (e) {
        toast(e.message, 'error');
    }
}

// ---------------------------------------------------------------- prompt templates

/**
 * A {{field}} of a template: 1-40 letters, digits, spaces, hyphens or underscores. Braces that belong to code stay
 * text: ${{ x }} (GitHub Actions), {{{x}}}, {{user.name}} and anything spanning lines. Placeholders.java has the same
 * rules for the slash commands.
 */
const TEMPLATE_FIELD = /(?<![$\{])\{\{[ \t]*([\p{L}\p{M}\p{N}_ -]{1,40}?)[ \t]*\}\}(?!\})/gu;
/** The MCP server's name as the setup registers it: AI tools put it in the slash command. */
const MCP_SERVER = 'prompt-backup';
const TEMPLATE_NAME_MAX = 80;
const TEMPLATE_NAME_SUGGEST = 50;

/** "Target language" -> "target_language": one field however it is spelled. */
function fieldId(label) {
    return label.toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, '_').replace(/^_+|_+$/g, '');
}

/** The {{fields}} of a template, in the order they are first used. */
function templateFields(body) {
    const fields = new Map();
    for (const m of String(body ?? '').matchAll(TEMPLATE_FIELD)) {
        const label = m[1].trim();
        const id = fieldId(label);
        if (id && !fields.has(id)) fields.set(id, { id, label });
    }
    return [...fields.values()];
}

/** A field's value; only values given count ({{constructor}} is a field like any other, not a property). */
function fieldValue(values, id) {
    return Object.hasOwn(values, id) ? values[id] : '';
}

/** The template with each value (keyed by field id) put in exactly as typed; an empty field keeps its placeholder. */
function fillTemplate(body, values) {
    return String(body ?? '').replace(TEMPLATE_FIELD,
        (whole, label) => fieldValue(values, fieldId(label.trim())) || whole);
}

/** The name "Save to library" suggests: the prompt's first line, cut at a word. */
function defaultTemplateName(prompt) {
    const line = String(prompt ?? '').split(/\r?\n/).map(l => l.replace(/\s+/g, ' ').trim()).find(Boolean) ?? '';
    if (line.length <= TEMPLATE_NAME_SUGGEST) return line;
    const cut = line.slice(0, TEMPLATE_NAME_SUGGEST);
    const space = cut.lastIndexOf(' ');
    return `${space >= 20 ? cut.slice(0, space) : cut.slice(0, TEMPLATE_NAME_SUGGEST - 1)}…`;
}

/** The prompt as it will be copied: values marked where they go, fields still empty outlined. */
function templatePreviewHtml(body, values) {
    let html = '';
    let last = 0;
    for (const m of body.matchAll(TEMPLATE_FIELD)) {
        const id = fieldId(m[1].trim());
        if (!id) continue;
        const value = fieldValue(values, id);
        html += escapeHtml(body.slice(last, m.index)) + (value
            ? `<mark>${escapeHtml(value)}</mark>` : `<span class="field-empty">${escapeHtml(m[0])}</span>`);
        last = m.index + m[0].length;
    }
    return html + escapeHtml(body.slice(last));
}

function slashCommand(t) {
    return `/mcp__${MCP_SERVER}__${t.command}`;
}

/** Sidebar tooltip: the fields to fill in and the slash command. */
function templateTitle(t) {
    const fields = t.fields.length ? `Fields: ${t.fields.map(f => f.label).join(', ')}` : 'No fields to fill in';
    return `${t.name}\n${fields}\nIn Claude Code: ${slashCommand(t)}`;
}

/**
 * Templates change only through their own dialogs or a restore, so the sidebar loads them then (and at startup), not
 * with every workspace refresh: a long list of long prompts would slow each click.
 */
async function loadTemplates() {
    try {
        state.templates = await api.templates();
        renderSidebar();
    } catch {
        // the sidebar keeps what it had; the next start, save or restore loads them again
    }
}

/** Reloads the list; the keyboard focus goes to that template's entry, else the first one, else the + button. */
async function reloadTemplates(focusId = null) {
    state.templates = await api.templates();
    renderSidebar();
    (el.templatesList.querySelector(`.side-item[data-template="${focusId}"]`)
        ?? el.templatesList.querySelector('.side-item') ?? el.addTemplate).focus();
}

function onTemplateClick(event) {
    const item = event.target.closest('.side-item');
    if (item?.dataset.template === 'library') return openLibrary();
    const template = item && state.templates.find(t => t.id === Number(item.dataset.template));
    if (!template) return;
    const action = event.target.closest('[data-action]')?.dataset.action;
    if (action === 'edit') return openTemplateForm(template);
    if (action === 'delete') return deleteTemplate(template);
    openTemplate(template);
}

/** A field's box: one line that grows with what is typed or pasted (up to the CSS max-height). */
function fieldBox() {
    const box = textarea('');
    box.classList.add('field-value');
    box.rows = 1;
    box.spellcheck = true;
    box.addEventListener('input', () => {
        box.style.height = 'auto';
        box.style.height = `${box.scrollHeight + 2}px`;
    });
    return box;
}

/**
 * Fills in a prompt's fields and copies it, ready to paste into any AI chat (Ctrl+Enter copies): a use, counted on
 * this PC. {@code back}: where Back, the copy and a delete lead (the prompt library), else the copy closes the popup.
 */
function openTemplate(t, { back = null } = {}) {
    const values = Object.create(null);
    const grid = document.createElement('div');
    grid.className = 'form-grid template-values';
    const boxes = t.fields.map(f => {
        const box = fieldBox();
        box.addEventListener('input', () => {
            values[f.id] = box.value;
            show();
        });
        grid.append(formRow(f.label, box));
        return box;
    });
    const about = document.createElement('p'); // what it is for, first
    about.className = 'template-about';
    about.textContent = t.description ?? '';
    const body = fragment(`
        <div class="section-label">Prompt <span><button type="button" class="text-btn" data-copy-prompt>Copy</button></span></div>
        <div class="template-preview" role="region" aria-label="The prompt as it will be copied" tabindex="0"></div>
        <p class="template-command">In Claude Code, type <code></code>
            <button type="button" class="text-btn" data-copy-command>Copy command</button></p>
        <p class="muted small template-note">A new or renamed prompt shows up there once Claude Code reconnects:
            restart it, or reconnect PromptBackup in /mcp.</p>`);
    const preview = body.querySelector('.template-preview');
    const show = () => { preview.innerHTML = templatePreviewHtml(t.body, values); };
    show();
    body.querySelector('.template-command code').textContent = slashCommand(t);
    const copy = async () => {
        if (!await copyAndCount(fillTemplate(t.body, values), t)) {
            return toast("Couldn't copy: select the prompt and press Ctrl+C", 'error');
        }
        if (back) back();
        else closeModal();
        const empty = t.fields.filter(f => !values[f.id]).length;
        toast(empty ? `Prompt copied, with ${plural(empty, 'empty field')} left as {{…}}`
            : 'Prompt copied: paste it into your AI chat');
    };
    body.querySelector('[data-copy-prompt]').addEventListener('click', copy);
    body.querySelector('[data-copy-command]').addEventListener('click', () => {
        navigator.clipboard.writeText(slashCommand(t)).then(() => toast('Command copied'),
            () => toast("Couldn't copy the command", 'error'));
    });
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    const copyButton = button('Copy prompt', 'btn btn-primary', copy, { title: 'Copy the filled-in prompt (Ctrl+Enter)',
        'aria-keyshortcuts': 'Control+Enter' });
    openModal({
        title: t.name,
        body: [...(t.description ? [about] : []), ...(t.fields.length ? [grid] : []), body],
        escape: back, // Escape goes back to the library, as Back does
        foot: [
            ...(back ? [button('Back', 'btn btn-outline', back, { title: 'Back to the prompt library' })] : []),
            button('Delete', 'btn btn-danger', async () => {
                if (!await deleteTemplate(t, { focusSidebar: !back })) return;
                if (back) return back();
                closeModal(); // its sidebar entry is gone: the keyboard goes to the next one
                (el.templatesList.querySelector('.side-item') ?? el.addTemplate).focus();
            }),
            spacer,
            button('Edit', 'btn btn-outline', () => openTemplateForm(t, { back: saved => openTemplate(saved, { back }) })),
            copyButton,
        ],
    });
    // on this dialog's own content and its Copy prompt, which go when the popup shows something else
    const ctrlEnter = e => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
            e.preventDefault();
            copy();
        }
    };
    grid.addEventListener('keydown', ctrlEnter);
    body.addEventListener('keydown', ctrlEnter);
    copyButton.addEventListener('keydown', ctrlEnter);
    (boxes[0] ?? el.modalFoot.querySelector('.btn-primary')).focus();
}

/**
 * Saves a prompt to the prompt library ({@code body}: the prompt it starts from), or edits {@code template}: its name,
 * description, tags and text. "Add a field" turns the selected text into a {{field}}, or adds one at the cursor, with
 * its name selected to type over. Cancel and Save lead to {@code back} (it gets the saved prompt), else close.
 */
function openTemplateForm(template = null, { body = '', back = null } = {}) {
    if (!template && libraryFull()) return openLibraryFull({ back }); // said before anything is typed
    const source = template?.body ?? body;
    const name = input(template?.name ?? defaultTemplateName(body), { maxlength: TEMPLATE_NAME_MAX,
        placeholder: 'e.g. Security review' });
    const about = fieldBox(); // one line that grows with what is typed
    about.value = template?.description ?? '';
    about.placeholder = 'What it is for, in a few words';
    // at most 500 characters, an emoji counting as one (maxlength would count it as two)
    const most = LIBRARY_DESCRIPTION_MAX;
    about.addEventListener('input', () => {
        if (charCount(about.value) > most) about.value = firstChars(about.value, most);
    });
    const tags = input((template?.tags ?? []).join(', '), { placeholder: 'comma separated, e.g. review, java' });
    const tagsRow = formRow('Tags (optional)', tags);
    const offered = libraryTagOffer(state.templates);
    if (offered.length) {
        const offer = document.createElement('div');
        offer.className = 'lib-offer';
        offer.setAttribute('role', 'group');
        offer.setAttribute('aria-label', 'Tags you already use');
        offer.innerHTML = '<span class="muted small" aria-hidden="true">Yours:</span>' + offered.map(tag =>
            `<button type="button" class="chip" data-add-tag="${escapeHtml(tag)}" aria-label="Add the tag ${
                escapeHtml(tag)}">${escapeHtml(tag)}</button>`).join('');
        offer.addEventListener('click', e => {
            const chip = e.target.closest('[data-add-tag]');
            if (!chip) return;
            tags.value = addTagText(tags.value, chip.dataset.addTag);
            tags.focus();
        });
        tagsRow.append(offer);
    }
    const text = textarea(source, true);
    const fieldsLine = document.createElement('p');
    fieldsLine.className = 'template-fields-line';
    fieldsLine.setAttribute('aria-live', 'polite');
    const showFields = () => {
        const fields = templateFields(text.value);
        fieldsLine.innerHTML = fields.length
            ? `To fill in each time: ${fields.map(f => `<span class="chip">${escapeHtml(f.label)}</span>`).join(' ')}`
            : 'No fields yet: put <code>{{ }}</code> around the parts that change each time, like <code>{{topic}}</code>.';
    };
    text.addEventListener('input', debounce(showFields, 250));
    showFields();
    const addField = button('Add a field', 'btn btn-outline btn-sm', () => {
        const { selectionStart: start, selectionEnd: end } = text;
        const picked = text.value.slice(start, end).trim();
        const label = picked && picked.length <= 40 && /^[\p{L}\p{M}\p{N}_ -]+$/u.test(picked) ? picked : 'field';
        text.setRangeText(`{{${label}}}`, start, end, 'start');
        text.focus();
        text.setSelectionRange(start + 2, start + 2 + label.length);
        showFields();
    }, { title: 'Turn the selected text into a {{field}}, or add one where the cursor is; then type its name' });
    const tools = document.createElement('div');
    tools.className = 'template-tools';
    tools.append(addField, fieldsLine);
    const hint = document.createElement('p');
    hint.className = 'muted small';
    hint.textContent = 'Find it in the Prompt library: fill in the fields, copy, paste into any AI chat. '
        + 'AI tools connected to PromptBackup also get it as a slash command.';
    const error = errorSpan();
    const done = saved => (back ? back(saved) : closeModal());
    const save = async () => {
        error.textContent = '';
        const request = { name: name.value, body: changed(source, text.value) ?? source, description: about.value,
            tags: parseTags(tags.value) };
        try {
            const saved = template ? await api.updateTemplate(template.id, request) : await api.createTemplate(request);
            state.templates = await api.templates();
            renderSidebar();
            toast(template ? `“${saved.name}” saved` : `Saved “${saved.name}” to the prompt library`);
            if (back) return done(saved);
            closeModal();
            el.templatesList.querySelector(`.side-item[data-template="${saved.id}"]`)?.focus();
        } catch (e) {
            error.textContent = e.message;
        }
    };
    name.addEventListener('keydown', e => { if (e.key === 'Enter') save(); });
    const cancel = back && template ? () => back(template) : back; // where Cancel and Escape lead
    openModal({
        title: template ? 'Edit prompt' : body ? 'Save to library' : 'New prompt',
        body: [formRow('Name', name), formRow('Description (optional)', about), tagsRow, formRow('Prompt', text),
            tools, hint],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal(cancel ?? closeModal)),
            button(template ? 'Save' : 'Save to library', 'btn btn-primary', save)],
        form: true,
        escape: cancel,
    });
    about.dispatchEvent(new Event('input')); // a description that was saved shows whole
    name.focus();
    name.select();
}

/** Asks first; true when the prompt was deleted. {@code focusSidebar}: the keys go to the sidebar's list after. */
async function deleteTemplate(t, { focusSidebar = true } = {}) {
    const message = `Delete "${t.name}" from the prompt library? Its slash command goes too; the answers it came from `
        + 'stay.';
    if (!await confirmDialog(message, 'Delete prompt')) return false;
    try {
        await api.deleteTemplate(t.id);
        toast(`"${t.name}" deleted from the prompt library`);
        if (focusSidebar) {
            await reloadTemplates();
        } else {
            state.templates = await api.templates();
            renderSidebar();
        }
        return true;
    } catch (e) {
        toast(e.message, 'error');
        return false;
    }
}

// ---------------------------------------------------------------- prompt library (PBACKUP-27)

/** How the prompt library can be sorted ([value, label]), the first being the one it starts with. */
const LIBRARY_SORTS = [['name', 'Name'], ['used', 'Most used'], ['recent', 'Recently used'],
    ['added', 'Recently added']];
/** Where this browser keeps the sort picked last (on this PC, like the theme). */
const LIBRARY_SORT_KEY = 'promptbackup.librarySort';
/** The most prompts the library keeps (TemplateService.MAX_TEMPLATES). */
const LIBRARY_MAX = 200;
const LIBRARY_DESCRIPTION_MAX = 500;
/** How many of the tags in use the prompt form offers to add with one click: the most used. */
const LIBRARY_TAGS_OFFERED = 12;
/** How many tags the page shows before "More tags" (the most used, and any picked): the list stays in sight. */
const LIBRARY_TAGS_SHOWN = 16;
/** How much of its first line a prompt without a description shows (the rest would only be clipped). */
const LIBRARY_START_MAX = 200;
/** What New prompt and Save to library say when the library holds all it keeps. */
const LIBRARY_FULL_TEXT = `The prompt library is full: ${LIBRARY_MAX} prompts. Delete one you no longer use to add `
    + 'another.';
/** The keys of each prompt's buttons in the list (the same button of the prompt above or below, first or last). */
const LIBRARY_ITEM_KEYS = 'ArrowUp ArrowDown Home End';
/** Names compared as people read them: without case or accents. */
const LIBRARY_COLLATOR = new Intl.Collator('en', { sensitivity: 'base' });

/**
 * The page as it was left, while the app is open: the words searched, the tags picked, Starred, the sort, and
 * whether every tag shows.
 */
const libraryUi = { q: '', tags: [], starred: false, sort: null, allTags: false };

/** The sort picked last on this PC, else by name. */
function storedLibrarySort(storage = globalThis.localStorage) {
    try {
        const kept = storage?.getItem(LIBRARY_SORT_KEY);
        return LIBRARY_SORTS.some(([value]) => value === kept) ? kept : LIBRARY_SORTS[0][0];
    } catch {
        return LIBRARY_SORTS[0][0]; // storage switched off
    }
}

function storeLibrarySort(sort, storage = globalThis.localStorage) {
    try {
        if (sort === LIBRARY_SORTS[0][0]) storage?.removeItem(LIBRARY_SORT_KEY);
        else storage?.setItem(LIBRARY_SORT_KEY, sort);
    } catch {
        // storage switched off: the sort lasts while the page is open
    }
}

/** A tag as tags are compared: trimmed, single spaces, without case (the server keeps one of each per prompt). */
function tagKey(tag) {
    return String(tag ?? '').trim().replace(/\s+/g, ' ').toLowerCase();
}

/** Text as the search compares it: without case or accents ("resume" finds Résumé). */
function foldText(text) {
    return String(text ?? '').normalize('NFKD').replace(/\p{M}+/gu, '').toLowerCase();
}

/** How many characters a text has, an emoji counting as one (as the server counts them). */
function charCount(text) {
    let count = 0;
    for (let i = 0; i < text.length; count++) i += text.codePointAt(i) > 0xffff ? 2 : 1;
    return count;
}

/** The first {@code most} characters of a text, an emoji counting as one and never cut in two. */
function firstChars(text, most) {
    let end = 0;
    for (let n = 0; n < most && end < text.length; n++) end += text.codePointAt(end) > 0xffff ? 2 : 1;
    return text.slice(0, end);
}

/**
 * What the page reads of a prompt, worked out once per prompt as the server sent it (each load or save sends new
 * ones), not at every key typed in the search: its words for the search, folded; its tags as compared; and how it
 * starts when it has no description.
 */
const libraryFactsOf = new WeakMap();

function libraryFacts(t) {
    let facts = libraryFactsOf.get(t);
    if (!facts) {
        const { name, command, description, body } = t;
        const tags = t.tags ?? [];
        facts = { text: foldText([name, command, description, body, ...tags].join('\n')),
            tagKeys: new Set(tags.map(tagKey)), start: description ? '' : libraryStart(body) };
        libraryFactsOf.set(t, facts);
    }
    return facts;
}

/** The tags of each list of prompts (each load or change makes a new list): worked out once per list. */
const libraryTagsOf = new WeakMap();

/**
 * Every tag of the library once, whatever its case, as it was first typed (the spelling of the oldest prompt that has
 * it), with how many prompts have it: the most used first, then A to Z. The same list each time for the same prompts:
 * not to be changed.
 */
function libraryTags(templates) {
    let found = libraryTagsOf.get(templates);
    if (found) return found;
    const tags = new Map();
    for (const t of [...templates].sort((a, b) => a.id - b.id)) {
        const own = new Set();
        for (const tag of t.tags ?? []) {
            const key = tagKey(tag);
            if (!key || own.has(key)) continue;
            own.add(key);
            const seen = tags.get(key);
            if (seen) seen.count++;
            else tags.set(key, { key, label: String(tag).trim(), count: 1 });
        }
    }
    found = [...tags.values()].sort((a, b) => b.count - a.count || LIBRARY_COLLATOR.compare(a.label, b.label));
    libraryTagsOf.set(templates, found);
    return found;
}

/** The tags the prompt form offers to add with one click: the most used, as first typed. */
function libraryTagOffer(templates, most = LIBRARY_TAGS_OFFERED) {
    return libraryTags(templates).slice(0, most).map(tag => tag.label);
}

/** The tags field with one more tag at its end, unless it has that tag already (in any case). */
function addTagText(text, tag) {
    const tags = parseTags(text ?? '');
    if (tags.some(t => tagKey(t) === tagKey(tag))) return tags.join(', ');
    return [...tags, tag].join(', ');
}

/** The words of a search, as compared: all of them must be found. */
function libraryWords(q) {
    return foldText(q).split(/\s+/).filter(Boolean);
}

/** Whether anything narrows the list: words searched, a tag or Starred. */
function libraryFiltered(ui) {
    return Boolean(String(ui.q ?? '').trim() || ui.tags?.length || ui.starred);
}

/**
 * Whether the page shows a prompt: every word searched is in its name, slash command, description, text or tags,
 * it has every tag picked (compared without case), and it is starred when Starred is picked.
 */
function libraryMatches(t, { words = [], tags = [], starred = false }) {
    if (starred && !t.starredAt) return false;
    if (!tags.length && !words.length) return true;
    const facts = libraryFacts(t);
    return tags.every(tag => facts.tagKeys.has(tag)) && words.every(word => facts.text.includes(word));
}

const libraryTime = iso => (iso ? Date.parse(iso) || 0 : 0);
const libraryByName = (a, b) => LIBRARY_COLLATOR.compare(a.name, b.name) || a.id - b.id;

/**
 * The order of a sort: by name with the starred prompts first; the most used first (then the last used); the last
 * used first (never used ones last, by name); or the newest first.
 */
function libraryCompare(sort) {
    switch (sort) {
        case 'used':
            return (a, b) => (b.useCount ?? 0) - (a.useCount ?? 0) || libraryTime(b.lastUsedAt)
                - libraryTime(a.lastUsedAt) || libraryByName(a, b);
        case 'recent':
            return (a, b) => libraryTime(b.lastUsedAt) - libraryTime(a.lastUsedAt) || libraryByName(a, b);
        case 'added':
            return (a, b) => libraryTime(b.createdAt) - libraryTime(a.createdAt) || b.id - a.id;
        default:
            return (a, b) => Number(Boolean(b.starredAt)) - Number(Boolean(a.starredAt)) || libraryByName(a, b);
    }
}

/** The prompts the page shows, in its order. */
function libraryShown(templates, { q = '', tags = [], starred = false, sort = 'name' } = {}) {
    const filter = { words: libraryWords(q), tags: tags.map(tagKey), starred };
    return templates.filter(t => libraryMatches(t, filter)).sort(libraryCompare(sort));
}

/** The line over the list, read out as it changes: how many prompts it shows of how many. */
function libraryCountText(shown, total, filtered) {
    if (!total) return 'No prompts yet';
    if (!filtered) return plural(total, 'prompt');
    if (!shown) return 'No prompts match';
    return `${shown.toLocaleString('en-US')} of ${plural(total, 'prompt')}`;
}

/** How often a prompt was used on this PC, and when last: "Used 3 times · last used yesterday". */
function libraryUsesText(t, now = Date.now()) {
    const n = t.useCount ?? 0;
    if (!n) return 'Not used yet';
    const times = n === 1 ? 'Used once' : `Used ${n.toLocaleString('en-US')} times`;
    return t.lastUsedAt ? `${times} · last used ${agoText(Math.max(0, now - libraryTime(t.lastUsedAt)))}` : times;
}

/**
 * The first line of a prompt with words, on one line and cut to {@code most} characters: what a prompt without a
 * description shows instead. Reads no further into the text than that line.
 */
function libraryStart(body, most = LIBRARY_START_MAX) {
    const text = String(body ?? '');
    for (let from = 0; from < text.length;) {
        const end = text.indexOf('\n', from) < 0 ? text.length : text.indexOf('\n', from);
        const line = text.slice(from, end);
        if (line.trim()) {
            const words = oneLine(line);
            return firstChars(words, most).length === words.length ? words
                : `${firstChars(words, most - 1).trimEnd()}…`;
        }
        from = end + 1;
    }
    return '';
}

/**
 * One prompt of the library: its star (a toggle), name, slash command, description (else how it starts), tags and
 * uses, and its buttons, each named with the prompt ("Use Code review").
 */
function libraryItemHtml(t, now = Date.now()) {
    const name = escapeHtml(t.name);
    const starred = Boolean(t.starredAt);
    const tags = t.tags?.length ? `<ul class="lib-tags" aria-label="Tags">${t.tags.map(tag =>
        `<li class="chip">${escapeHtml(tag)}</li>`).join('')}</ul>` : '';
    const fields = t.fields?.length ? ` · ${plural(t.fields.length, 'field')} to fill in` : '';
    const keys = `aria-keyshortcuts="${LIBRARY_ITEM_KEYS}"`;
    return `<li class="lib-item${starred ? ' starred' : ''}" data-id="${Number(t.id)}">
        <button type="button" class="lib-star star-btn" data-act="star" aria-pressed="${starred}"
            aria-label="Star ${name}" ${keys} title="${starred ? 'Starred: click to take the star off'
                : 'Star it: starred prompts come first'}">${ICONS.star}</button>
        <div class="lib-main">
            <h3 class="lib-name">${name}</h3> <code class="lib-command">${escapeHtml(slashCommand(t))}</code>
            ${t.description ? `<p class="lib-about">${escapeHtml(t.description)}</p>`
                : `<p class="lib-about lib-start">${escapeHtml(libraryFacts(t).start)}</p>`}
            ${tags}
            <p class="lib-uses">${escapeHtml(libraryUsesText(t, now))}${fields}</p>
        </div>
        <div class="lib-acts">
            <button type="button" class="btn btn-outline btn-sm lib-use" data-act="use" aria-label="Use ${name}" ${keys}
                title="Fill in its fields and copy it">Use</button>
            <button type="button" class="btn btn-outline btn-sm" data-act="copy" aria-label="Copy ${name}" ${keys}
                title="Copy it as it is, {{fields}} and all">Copy</button>
            <button type="button" class="text-btn" data-act="edit" aria-label="Edit ${name}" ${keys}>Edit</button>
            <button type="button" class="text-btn lib-delete" data-act="delete" aria-label="Delete ${name}" ${keys}
                >Delete</button>
        </div>
    </li>`;
}

/**
 * Starred and the tags as toggles ("java · 4"); a tag picked that no prompt has any more stays, to be unpicked. Past
 * {@code most} tags, the rest wait behind "More tags (n)" unless {@code ui.allTags}; a picked tag always shows.
 */
function libraryFiltersHtml(templates, ui, most = LIBRARY_TAGS_SHOWN) {
    const starred = templates.filter(t => t.starredAt).length;
    const all = [...libraryTags(templates)];
    for (const key of ui.tags) {
        if (!all.some(tag => tag.key === key)) all.push({ key, label: key, count: 0 });
    }
    const folds = all.length > most + 2; // two more would take no more room than the button
    const tags = folds && !ui.allTags ? all.filter((tag, i) => i < most || ui.tags.includes(tag.key)) : all;
    const more = !folds ? '' : `<button type="button" class="text-btn lib-more-tags" data-filter="more-tags"
            aria-expanded="${Boolean(ui.allTags)}">${ui.allTags ? 'Fewer tags' : `More tags (${all.length - tags.length})`}</button>`;
    const chips = tags.map(tag => {
        const on = ui.tags.includes(tag.key);
        return `<button type="button" class="chip${on ? ' on' : ''}" data-tag="${escapeHtml(tag.key)}"
            aria-pressed="${on}">${escapeHtml(tag.label)} · ${tag.count}</button>`;
    }).join('');
    return `<button type="button" class="chip lib-starred${ui.starred ? ' on' : ''}" data-filter="starred"
            aria-pressed="${ui.starred}">${ICONS.star}Starred · ${starred}</button>
        <span class="lib-tags-label" id="lib-tags-label">Tags <small>(all must match)</small></span>
        <span class="lib-tag-chips" role="group" aria-labelledby="lib-tags-label">${chips
            || '<span class="muted small">None yet: add some when you edit a prompt</span>'}</span>${more}`;
}

/** What the list says when it shows nothing: no prompts yet (with New prompt), or none match (with Clear). */
function libraryEmptyHtml(anyPrompts) {
    return anyPrompts
        ? `<h3>No prompts match</h3>
            <p>Try other words, or fewer tags.</p>
            <button type="button" class="btn btn-outline btn-sm" data-act="clear">Clear the search and filters</button>`
        : `<h3>No prompts yet</h3>
            <p>Keep the prompts you reuse here, with <code>{{fields}}</code> for the parts that change: open an answer
                and choose <b>Save to library</b>, add one now, or <b>Import</b> a CSV or JSON file.</p>
            <button type="button" class="btn btn-primary btn-sm" data-act="new">New prompt</button>`;
}

/** One more use of a prompt (copied, or filled in and copied), counted on this PC; a count that fails is let go. */
async function countUse(t) {
    try {
        state.templates = withUses(state.templates, t.id, await api.templateUsed(t.id));
    } catch {
        // not counted: the copy worked all the same
    }
}

/** The prompts with one of them used: its new count and time ({ useCount, lastUsedAt }, as the server answers). */
function withUses(templates, id, { useCount, lastUsedAt }) {
    return templates.map(t => (t.id === id ? { ...t, useCount, lastUsedAt } : t));
}

/**
 * Copies {@code text} (by {@code write}: the clipboard) and then counts a use of {@code t}: only a copy that worked
 * is a use. True when it was copied.
 */
async function copyAndCount(text, t, { write = s => navigator.clipboard.writeText(s), count = countUse } = {}) {
    try {
        await write(text);
    } catch {
        return false;
    }
    await count(t);
    return true;
}

/** {@code run} for one key at a time: a call while the last one for that key still runs is let go (a double click). */
function onePerKey(run) {
    const running = new Set();
    return async (key, ...rest) => {
        if (running.has(key)) return undefined;
        running.add(key);
        try {
            return await run(key, ...rest);
        } finally {
            running.delete(key);
        }
    };
}

function replaceTemplate(updated) {
    if (updated) state.templates = state.templates.map(t => (t.id === updated.id ? updated : t));
}

/** An answer's Save to library: off while the library is full, with the reason next to it. */
function saveToLibraryHtml(id, full = libraryFull()) {
    if (!full) {
        return '<button class="text-btn" data-template title="Keep this prompt in your prompt library to reuse, with {{fields}} for the parts that change">Save to library</button>';
    }
    const note = `lib-full-${Number(id)}`;
    return `<button class="text-btn" data-template disabled aria-describedby="${note}">Save to library</button>
        <span class="lib-full-note" id="${note}">The prompt library is full</span>`;
}

/** Whether the library holds all the prompts it keeps: nothing new goes in until one is deleted. */
function libraryFull(templates = state.templates) {
    return templates.length >= LIBRARY_MAX;
}

/**
 * Says the library is full, in place of an empty New prompt or Save to library form ({@code back}: where Back and
 * Escape lead, else they close), with the way to the library to make room.
 */
function openLibraryFull({ back = null } = {}) {
    const text = document.createElement('p');
    text.textContent = LIBRARY_FULL_TEXT;
    openModal({ title: 'The prompt library is full', body: text, narrow: true, escape: back,
        foot: [button(back ? 'Back' : 'Close', 'btn btn-outline', back ?? closeModal),
            button('Open the prompt library', 'btn btn-primary', () => openLibrary())] });
    el.modalFoot.querySelector('.btn-primary').focus();
}

/** The sidebar's way into the prompt library, first under its heading, with how many prompts it holds. */
function librarySideItem() {
    return sideItem({ name: 'All prompts', count: state.templates.length, active: false,
        title: 'The prompt library: search, tag, star and sort your prompts', data: { template: 'library' } });
}

/**
 * The prompt library: every prompt to search, pick by tag or Starred, sort, and use, copy, edit, star or delete; the
 * search, tags, Starred and sort stay as left while the app is open (the sort on this PC). {@code focus}: the button
 * that gets the keys ({ id, act }, coming back from Use or Edit), else the search box. {@code show}: a prompt just
 * saved, which the filters must not hide. {@code load}: false coming back from Use, Edit or New prompt, which leave the
 * prompts as the server has them (a save loads them, a use or a delete changes them here): no second load.
 */
async function openLibrary({ focus = null, show = null, load = true } = {}) {
    const fromSidebar = !el.modal.open && Boolean(document.activeElement?.closest?.('#templates-list'));
    if (load) {
        try {
            state.templates = await api.templates();
        } catch (e) {
            return toast(e.message, 'error');
        }
    }
    renderSidebar();
    libraryUi.sort ??= storedLibrarySort();
    if (show && !libraryShown(state.templates.filter(t => t.id === show.id), libraryUi).length) {
        Object.assign(libraryUi, { q: '', tags: [], starred: false });
    }
    const root = fragment(`
        <div class="lib-tools">
            <input type="search" class="form-field lib-q" aria-label="Search the prompt library"
                placeholder="Search names, text, descriptions and tags" spellcheck="false" autocomplete="off">
            <label class="lib-sort-label">Sort <select class="lib-sort">${LIBRARY_SORTS.map(([value, label]) =>
                `<option value="${value}">${label}</option>`).join('')}</select></label>
        </div>
        <div class="lib-filters"></div>
        <div class="lib-status"><p class="lib-count" role="status"></p>
            <button type="button" class="text-btn" data-act="clear" hidden>Clear filters</button></div>
        <ul class="lib-list" aria-label="Prompts" aria-describedby="lib-keys"></ul>
        <div class="lib-empty" hidden></div>
        <p class="muted small lib-note"><span id="lib-keys">Up and Down move to the prompt above or below.</span>
            ${libraryNotes(cloudEdition).uses}</p>`);
    // the library full: New prompt is off, and says why where it is
    const fullNote = document.createElement('p');
    fullNote.className = 'lib-full-note';
    fullNote.id = 'lib-full-note';
    fullNote.textContent = LIBRARY_FULL_TEXT;
    const newButton = button('New prompt', 'btn btn-primary', () => newPrompt(), {
        title: 'Add a prompt to reuse, with {{fields}} for the parts that change' });
    root.className = 'library';
    const q = root.querySelector('.lib-q');
    const sort = root.querySelector('.lib-sort');
    const filters = root.querySelector('.lib-filters');
    const count = root.querySelector('.lib-count');
    const clear = root.querySelector('.lib-status [data-act="clear"]');
    const list = root.querySelector('.lib-list');
    const empty = root.querySelector('.lib-empty');
    // with no prompts at all, nothing to search, sort or pick: only the way to add the first
    const tools = [root.querySelector('.lib-tools'), filters, root.querySelector('.lib-status'),
        root.querySelector('.lib-note')];
    q.value = libraryUi.q;
    sort.value = libraryUi.sort;
    let shown = [];
    let exportButton = null; // made with the popup's buttons, below

    /** The keys back on a button after the list was drawn again: the same prompt's, else the one now in its place. */
    const refocus = ({ id = null, act, index = -1, tag = null, filter = null } = {}) => {
        let target = null;
        if (tag !== null) target = [...filters.querySelectorAll('[data-tag]')].find(c => c.dataset.tag === tag);
        else if (filter) target = filters.querySelector(`[data-filter="${filter}"]`);
        else if (act === 'new') target = el.modalFoot.querySelector('.btn-primary');
        else if (act) {
            const items = [...list.children];
            const item = items.find(li => Number(li.dataset.id) === id)
                ?? items[Math.min(Math.max(index, 0), items.length - 1)];
            target = item?.querySelector(`[data-act="${act}"]`);
        }
        (target ?? (q.offsetParent ? q : empty.querySelector('button'))).focus();
    };
    const draw = ({ focus: next = null } = {}) => {
        shown = libraryShown(state.templates, libraryUi);
        const filtered = libraryFiltered(libraryUi);
        filters.innerHTML = libraryFiltersHtml(state.templates, libraryUi);
        const line = libraryCountText(shown.length, state.templates.length, filtered);
        if (count.textContent !== line) count.textContent = line;
        clear.hidden = !filtered || !shown.length;
        const now = Date.now();
        list.innerHTML = shown.map(t => libraryItemHtml(t, now)).join('');
        list.hidden = !shown.length;
        empty.hidden = shown.length > 0;
        empty.innerHTML = shown.length ? '' : libraryEmptyHtml(state.templates.length > 0);
        for (const part of tools) part.hidden = !state.templates.length;
        if (exportButton) exportButton.disabled = !shown.length;
        const full = libraryFull();
        newButton.disabled = full;
        fullNote.hidden = !full;
        if (full) newButton.setAttribute('aria-describedby', fullNote.id);
        else newButton.removeAttribute('aria-describedby');
        if (next) refocus(next);
    };
    const reset = () => {
        Object.assign(libraryUi, { q: '', tags: [], starred: false });
        q.value = '';
        draw();
        q.focus();
    };
    const newPrompt = () => openTemplateForm(null, { back: saved => openLibrary({
        focus: saved ? { id: saved.id, act: 'use' } : { act: 'new' }, show: saved, load: false }) });
    const byId = id => state.templates.find(t => t.id === id);

    // a second click while the first is on its way is let go: the star ends as the person sees it
    const star = onePerKey(async (id, index) => {
        const t = byId(id);
        if (!t) return;
        try {
            if (!t.starredAt) replaceTemplate(await api.starTemplate(id));
            else {
                await api.unstarTemplate(id);
                replaceTemplate({ ...t, starredAt: null });
            }
        } catch (e) {
            return toast(e.message, 'error');
        }
        draw({ focus: { id, act: 'star', index } });
    });
    const copy = async t => {
        if (!await copyAndCount(t.body, t)) {
            return toast("Couldn't copy: choose Use, select the prompt and press Ctrl+C", 'error');
        }
        draw({ focus: { id: t.id, act: 'copy' } });
        toast(t.fields.length ? `Copied “${t.name}”: fill in its {{fields}} before you send it`
            : `Copied “${t.name}”: paste it into your AI chat`);
    };
    const remove = async (t, index) => {
        if (!await deleteTemplate(t, { focusSidebar: false })) return;
        draw({ focus: { act: 'delete', index } });
    };

    q.addEventListener('input', debounce(() => {
        libraryUi.q = q.value;
        draw();
    }, 120));
    q.addEventListener('keydown', e => {
        if (e.key === 'Escape' && q.value) { // the first Escape empties the search; the next closes the page
            e.preventDefault();
            e.stopPropagation();
            libraryUi.q = '';
            q.value = '';
            draw();
        }
    });
    sort.addEventListener('change', () => {
        libraryUi.sort = sort.value;
        storeLibrarySort(sort.value);
        draw();
    });
    filters.addEventListener('click', e => {
        const chip = e.target.closest('[data-tag], [data-filter]');
        if (!chip) return;
        if (chip.dataset.filter === 'starred') {
            libraryUi.starred = !libraryUi.starred;
            return draw({ focus: { filter: 'starred' } });
        }
        if (chip.dataset.filter === 'more-tags') {
            libraryUi.allTags = !libraryUi.allTags;
            return draw({ focus: { filter: 'more-tags' } });
        }
        const tag = chip.dataset.tag;
        libraryUi.tags = libraryUi.tags.includes(tag) ? libraryUi.tags.filter(k => k !== tag) : [...libraryUi.tags, tag];
        draw({ focus: { tag } });
    });
    // Up and Down: the same button of the prompt above or below; Home and End: of the first or last
    list.addEventListener('keydown', e => {
        const act = e.target.closest?.('[data-act]')?.dataset.act;
        const item = e.target.closest?.('.lib-item');
        if (!act || !item || e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
        const next = { ArrowDown: item.nextElementSibling, ArrowUp: item.previousElementSibling,
            Home: list.firstElementChild, End: list.lastElementChild }[e.key];
        if (next === undefined) return;
        e.preventDefault();
        next?.querySelector(`[data-act="${act}"]`)?.focus();
    });
    root.addEventListener('click', e => {
        const act = e.target.closest('[data-act]')?.dataset.act;
        if (act === 'clear') return reset();
        if (act === 'new') return newPrompt();
        const item = e.target.closest('.lib-item');
        const t = item && byId(Number(item.dataset.id));
        if (!t || !act) return;
        const index = shown.indexOf(t);
        if (act === 'star') return star(t.id, index);
        if (act === 'copy') return copy(t);
        if (act === 'use') {
            return openTemplate(t, { back: () => openLibrary({ focus: { id: t.id, act: 'use' }, load: false }) });
        }
        if (act === 'edit') {
            return openTemplateForm(t, { back: saved => openLibrary({ focus: { id: (saved ?? t).id, act: 'edit' },
                show: saved, load: false }) });
        }
        if (act === 'delete') return remove(t, index);
    });

    exportButton = button('Export…', 'btn btn-outline', () => openPromptExport(shown), {
        title: 'Save the prompts shown as a CSV or JSON file, to keep or share' });
    openModal({ title: 'Prompt library', body: root, foot: [fullNote,
        button('Import…', 'btn btn-outline', openPromptImport, { title: 'Add prompts from a CSV or JSON file' }),
        exportButton, button('Close', 'btn btn-outline', closeModal), newButton] });
    // the sidebar is drawn anew while the page is open: closed, the keys go back to its entry all the same
    if (fromSidebar) modal.focusBack = '#templates-list .side-item[data-template="library"]';
    draw();
    refocus(focus ?? {});
}

// ---------------------------------------------------------------- prompt files (PBACKUP-28)

const IMPORT_STATUS = { NEW: 'New', ALREADY_THERE: 'Already there', NOT_IMPORTABLE: 'Not importable' };

/** Each prompt of a file and what becomes of it: its name, New / Already there / Not importable, and why. */
function promptFileListHtml(items) {
    return items.map(item => `<li class="lib-file-item">
        <span class="chip${item.status === 'NEW' ? ' on' : ''}">${IMPORT_STATUS[item.status]}</span>
        <span class="lib-file-name">${escapeHtml(item.name || '(no name)')}</span>
        ${item.reason && item.status !== 'ALREADY_THERE'
            ? `<span class="muted small">${escapeHtml(item.reason)}</span>` : ''}
        ${item.text ? `<details class="lib-file-text"><summary>Text</summary>
            <pre>${escapeHtml(item.text)}</pre></details>` : ''}</li>`).join('');
}

/** The largest prompt file the server reads (TemplateFiles.MAX_BYTES). */
const PROMPT_FILE_MAX = 5 * 1024 * 1024;

function promptFileProblem(size) {
    return size > PROMPT_FILE_MAX ? 'The file is larger than 5 MB: split it and import the parts' : '';
}

/**
 * What a click on Export does: look for things to warn of, export, or nothing (a check is running, or the warning only
 * just appeared: the rest of a double click or a held Enter must not pass it unread).
 */
function promptExportClick({ busy, warnedOf, shownAt }, format, clicks, now) {
    if (busy) return 'ignore';
    if (warnedOf !== format) return 'check';
    return clicks > 1 || now - shownAt < 600 ? 'ignore' : 'export';
}

/** A held Enter repeats a button's click, and a click of the keyboard has no count to tell it by: the key is stopped. */
function ignoreHeldEnter(event) {
    if (event.key === 'Enter' && event.repeat) event.preventDefault();
}

/** "10 prompts added; 2 already there; 10 not added: the library keeps at most 200 prompts". */
function promptImportSummary({ added, alreadyThere, notImportable, overLimit, limit }) {
    const parts = [`${plural(added, 'prompt')} added`];
    if (alreadyThere) parts.push(`${alreadyThere} already there`);
    if (overLimit) parts.push(`${overLimit} not added: the library keeps at most ${limit} prompts`);
    if (notImportable > overLimit) parts.push(`${notImportable - overLimit} not importable`);
    return parts.join('; ');
}

function promptAddText(added) {
    return added ? `Add ${plural(added, 'prompt')}` : 'Nothing to add';
}

/** The address of the prompts as a file; no ids: every prompt. */
function promptExportUrl(format, ids = []) {
    return `/api/templates/export?${query({ format, ids })}`;
}

/** What to read before exporting: keys or passwords in the prompts, and for CSV cells a spreadsheet would run. */
function exportWarningHtml({ secrets, formulas }, format) {
    const parts = [];
    if (secrets.length) {
        parts.push(`<p><b>${plural(secrets.length, 'prompt')} ${secrets.length === 1 ? 'holds' : 'hold'} something like
            a key or password.</b> Whoever gets the file can read it.</p><ul>${secrets.map(s =>
            `<li>${escapeHtml(s.name)}: ${escapeHtml(s.kinds.join(', '))}</li>`).join('')}</ul>`);
    }
    if (format === 'csv' && formulas.length) {
        parts.push(`<p>A spreadsheet may run a cell that starts with =, +, @, a tab or a - not followed by a
            space as a formula. These have one:
            ${formulas.map(escapeHtml).join(', ')}.</p>`);
    }
    return parts.join('');
}

/** Back from Import or Export to the library, its search box taking the keys. */
const backToLibrary = () => openLibrary({ load: false });

/** What the prompt library says about where it works: the cloud edition reads the file and counts on the server. */
function libraryNotes(cloud) {
    return cloud ? { file: 'At most 4 MB.', uses: 'Uses are counted in your cloud account: Copy and Use.' }
        : { file: 'At most 5 MB. The file stays on this PC.',
            uses: 'Uses are counted on this PC only: Copy, Use, and each run of a slash command.' };
}

/** Import: choose a file, see what becomes of each prompt in it, then confirm. */
function openPromptImport() {
    const body = fragment(`
        <p>A CSV file with the columns name, prompt, description and tags (the first two are enough), or a JSON file
            exported from a prompt library. ${libraryNotes(cloudEdition).file}</p>
        <input type="file" accept=".csv,.json,text/csv,application/json" class="form-field" aria-label="Prompt file">
        <p class="lib-file-status" role="status"></p>
        <ul class="lib-file-list" aria-label="Prompts in the file" tabindex="0" hidden></ul>`);
    const file = body.querySelector('input');
    const status = body.querySelector('.lib-file-status');
    const list = body.querySelector('.lib-file-list');
    let chosen = null;
    const add = button(promptAddText(0), 'btn btn-primary', async () => {
        add.disabled = true;
        try {
            const done = await api.importPrompts(chosen);
            state.templates = await api.templates();
            toast(promptImportSummary(done));
            await backToLibrary();
        } catch (e) {
            status.textContent = e.message;
            add.disabled = false;
        }
    });
    add.disabled = true;
    file.addEventListener('change', async () => {
        chosen = file.files[0] ?? null;
        add.disabled = true;
        add.textContent = promptAddText(0);
        list.hidden = true;
        if (!chosen) return;
        const tooBig = promptFileProblem(chosen.size);
        status.textContent = tooBig || 'Reading the file…';
        if (tooBig) return;
        try {
            const read = chosen;
            const preview = await api.previewPrompts(read);
            if (read !== chosen) return; // another file picked meanwhile
            list.innerHTML = promptFileListHtml(preview.items);
            list.hidden = false;
            status.textContent = `${preview.added} new, ${preview.alreadyThere} already there, `
                + `${preview.notImportable} not importable`
                + (preview.overLimit ? ` (the library keeps at most ${preview.limit} prompts)` : '');
            add.textContent = promptAddText(preview.added);
            add.disabled = !preview.added;
        } catch (e) {
            status.textContent = e.message;
        }
    });
    openModal({ title: 'Import prompts', body: [...body.children], escape: backToLibrary,
        foot: [button('Back', 'btn btn-outline', backToLibrary), add] });
    file.focus();
}

/** Export: the prompts the library shows, as CSV or JSON, after a look for keys and passwords. */
function openPromptExport(prompts) {
    const ids = prompts.length === state.templates.length ? [] : prompts.map(t => t.id);
    const body = fragment(`
        <p></p>
        <fieldset class="lib-file-format"><legend>Format</legend>
            <label><input type="radio" name="format" value="csv" checked> CSV, for spreadsheets and other tools</label>
            <label><input type="radio" name="format" value="json"> JSON, an exact copy</label>
        </fieldset>
        <div class="lib-file-warning" role="alert"></div>`);
    body.querySelector('p').textContent = `${plural(prompts.length, 'prompt')}${ids.length
        ? ' (the ones your search and filters show)' : ''}: names, text, descriptions and tags. Stars and use counts `
        + 'stay here. The file is saved on this PC; nothing is sent anywhere.';
    const formats = body.querySelector('.lib-file-format'); // kept: the body's parts move into the popup
    const warning = body.querySelector('.lib-file-warning');
    // warnedOf: the format whose warning is showing, so that the next click exports
    const asked = { busy: false, warnedOf: null, shownAt: 0 };
    const save = button('Export', 'btn btn-primary', async event => {
        const format = formats.querySelector('input:checked').value;
        const next = promptExportClick(asked, format, event.detail, performance.now());
        if (next === 'ignore') return;
        if (next === 'check') {
            let check;
            asked.busy = true;
            try {
                check = await api.checkPromptExport(ids);
            } catch (e) {
                return toast(e.message, 'error');
            } finally {
                asked.busy = false;
            }
            const html = exportWarningHtml(check, format);
            if (html) {
                warning.innerHTML = html;
                asked.warnedOf = format;
                asked.shownAt = performance.now();
                save.textContent = 'Export anyway';
                return;
            }
        }
        const link = document.createElement('a');
        link.href = promptExportUrl(format, ids);
        link.download = '';
        link.hidden = true;
        document.body.append(link);
        link.click();
        link.remove();
        await backToLibrary();
    });
    save.addEventListener('keydown', ignoreHeldEnter);
    const nodes = [...body.children];
    nodes.forEach(n => n.addEventListener('change', () => {
        asked.warnedOf = null;
        warning.innerHTML = '';
        save.textContent = 'Export';
    }));
    openModal({ title: 'Export prompts', body: nodes, narrow: true, escape: backToLibrary,
        foot: [button('Back', 'btn btn-outline', backToLibrary), save] });
    nodes[1].querySelector('input:checked').focus();
}

// Pure helpers of the prompt library for scripts/test-markdown.js (the browser ignores these exports).
export { ignoreHeldEnter, promptExportClick, promptFileProblem };
export { exportWarningHtml, promptAddText, promptFileListHtml, promptImportSummary, promptExportUrl };
export { addTagText, charCount, copyAndCount, firstChars, foldText, LIBRARY_FULL_TEXT, LIBRARY_ITEM_KEYS, LIBRARY_MAX,
    LIBRARY_SORT_KEY, LIBRARY_SORTS, LIBRARY_START_MAX, libraryCompare, libraryCountText, libraryEmptyHtml,
    libraryFacts, libraryFiltered, libraryFiltersHtml, libraryFull, libraryItemHtml, libraryMatches, libraryShown,
    libraryStart, libraryTagOffer, libraryTags, libraryUsesText, libraryWords, onePerKey, saveToLibraryHtml,
    storedLibrarySort, storeLibrarySort, tagKey, withUses };

// ---------------------------------------------------------------- AI tools

/** Ids that PromptBackup's own connections and imports save as a chat's AI tool (its source), by their names. */
const TOOL_NAMES = {
    'copilot-mcp': 'GitHub Copilot', 'copilot-import': 'GitHub Copilot (imported)', 'manual-ui': 'Added by hand', manual: 'Unnamed tool', mcp: 'Unnamed AI tool (MCP)',
};
/** How an id ends says how the chat or note came in. */
const TOOL_ENDINGS = [['-export', ' (imported)'], ['-import', ' (imported)'], ['-web', ' (web)'],
    ['-selection', ' (selection)'], ['-mcp', '']];
/** Words of tool ids, written the way their makers write them. */
const TOOL_WORDS = {
    ai: 'AI', api: 'API', chatgpt: 'ChatGPT', cli: 'CLI', deepseek: 'DeepSeek', github: 'GitHub', gpt: 'GPT',
    ide: 'IDE', jetbrains: 'JetBrains', llm: 'LLM', mcp: 'MCP', openai: 'OpenAI', opencode: 'OpenCode',
    vscode: 'VS Code',
};

/**
 * The AI tool a chat or note came from (its source), by the name people know it: claude-code-mcp is "Claude Code",
 * chatgpt-export "ChatGPT (imported)". An id PromptBackup doesn't know is tidied up into words.
 */
function toolName(source) {
    const id = String(source ?? '').trim();
    if (!id) return '';
    const known = TOOL_NAMES[id.toLowerCase()];
    if (known) return known;
    const [suffix, ending] = TOOL_ENDINGS.find(([end]) => id.length > end.length && id.toLowerCase().endsWith(end))
        ?? ['', ''];
    const words = id.slice(0, id.length - suffix.length).split(/[-_\s]+/).filter(Boolean);
    return words.map(word => TOOL_WORDS[word.toLowerCase()] ?? word.charAt(0).toUpperCase() + word.slice(1))
        .join(' ') + ending;
}

/**
 * Each id's tool name, the ids in order (most chats first). When two ids have one name, the first keeps the name and
 * the later ones say their id, so the names stay apart even where they are cut short.
 */
function toolNames(ids) {
    const names = ids.map(toolName);
    return names.map((name, i) => (names.indexOf(name) < i ? `${name} (${ids[i]})` : name));
}

/**
 * The AI tool filter's choices: every tool with its chats ({source, count}, most first, as the server lists them),
 * and the picked one even when it has none here (another workspace), so the pick still shows.
 */
function toolChoices(sources, picked) {
    const list = [...(sources ?? [])];
    if (picked && !list.some(s => s.source === picked)) list.push({ source: picked, count: null });
    const names = toolNames(list.map(s => s.source));
    return list.map((s, i) => ({
        value: s.source, label: s.count == null ? names[i] : `${names[i]} · ${s.count.toLocaleString('en-US')}`,
    }));
}

// ---------------------------------------------------------------- filters

/**
 * The "Contains" chips (the answers view only): what the chats here hold, with counts. A click picks or unpicks a kind;
 * the keyboard focus stays on that chip although the chips are drawn again.
 */
function renderContains() {
    const choices = state.view === 'prompts' ? containsChoices(state.facets.contents, state.contains) : [];
    const focused = el.contains.contains(document.activeElement) ? document.activeElement.dataset.kind : null;
    el.contains.hidden = el.containsLabel.hidden = !choices.length;
    el.contains.replaceChildren(...choices.map(({ kind, label, count, on }) => button(
        `${label} · ${count.toLocaleString('en-US')}`, `chip contains-chip${on ? ' on' : ''}`, () => {
            state.contains = toggleContains(state.contains, kind);
            renderContains();
            search();
        }, { 'aria-pressed': on, 'data-kind': kind }, kind)));
    if (focused) el.contains.querySelector(`[data-kind="${focused}"]`)?.focus();
}

function renderFacets() {
    renderContains();
    el.source.replaceChildren(new Option('Any', ''), ...toolChoices(state.facets.sources, state.source)
        .map(choice => new Option(choice.label, choice.value)));
    el.source.value = state.source;
    const models = state.facets.models ?? [];
    el.model.replaceChildren(new Option('Any', ''), ...models.map(m => new Option(m, m)));
    if (state.model && !models.includes(state.model)) el.model.append(new Option(state.model, state.model));
    el.model.value = state.model;

    const tags = [...(state.facets.tags ?? [])];
    state.tags.filter(t => !tags.some(f => f.tag === t)).forEach(t => tags.push({ tag: t, count: 0 }));
    if (!tags.length) {
        el.tagFilter.innerHTML = '<span class="muted small">No tags</span>';
        return;
    }
    el.tagFilter.replaceChildren(...tags.map(({ tag, count }) => {
        const chip = button(`${tag} · ${count}`, `chip${state.tags.includes(tag) ? ' on' : ''}`, () => {
            state.tags = state.tags.includes(tag) ? state.tags.filter(t => t !== tag) : [...state.tags, tag];
            renderFacets();
            search();
        }, { 'aria-pressed': state.tags.includes(tag) });
        return chip;
    }));
}

// ---------------------------------------------------------------- calendar (filters): chats per day of a month

const LOCALE = typeof navigator === 'undefined' ? 'en-US' : navigator.language;
/** The month on screen with its counts (for the search on screen), and the day that holds the keyboard focus. */
const cal = { month: '', key: '', data: null, error: '', summary: '', focus: '', goto: '', seq: 0 };

/**
 * The month ('yyyy-MM') in weeks of seven: 'yyyy-MM-dd' for each day, null for the blanks before the 1st and after
 * the last day. firstDay: 1 = Monday … 7 = Sunday, as Intl's week info counts.
 */
function calendarWeeks(month, firstDay = 1) {
    const [year, m] = month.split('-').map(Number);
    const days = new Date(Date.UTC(year, m, 0)).getUTCDate();
    const weekday = new Date(Date.UTC(year, m - 1, 1)).getUTCDay() || 7;
    const cells = Array((weekday - firstDay + 7) % 7).fill(null);
    for (let d = 1; d <= days; d++) cells.push(`${month}-${String(d).padStart(2, '0')}`);
    while (cells.length % 7) cells.push(null);
    return Array.from({ length: cells.length / 7 }, (_, i) => cells.slice(i * 7, i * 7 + 7));
}

/** 1 = Monday … 7 = Sunday: where the week starts for a language (Monday when the browser can't say). */
function firstDayOfWeek(locale) {
    try {
        const info = new Intl.Locale(locale);
        return (info.getWeekInfo?.() ?? info.weekInfo)?.firstDay ?? 1;
    } catch {
        return 1;
    }
}

/** Shade 0-4 for a day: relative to the busiest day, but a month of single chats is not painted dark. */
function heatLevel(count, max) {
    return count > 0 ? Math.min(4, Math.ceil(4 * count / Math.max(max, 4))) : 0;
}

/**
 * The date filter after a pick ('yyyy-MM-dd' dates, compared as text): a click picks that one day, or clears it when
 * it is the day already picked; Shift stretches the range to the day.
 */
function pickDates({ from, to }, day, extend) {
    if (!extend || (!from && !to)) {
        return from === day && to === day ? { from: '', to: '' } : { from: day, to: day };
    }
    const start = from || to;
    const end = to || from;
    return day < start ? { from: day, to: end } : { from: start, to: day };
}

function utcDay(date) {
    const [y, m, d] = date.split('-').map(Number);
    return new Date(Date.UTC(y, m - 1, d || 1));
}

function shiftDay(date, days) {
    const day = utcDay(date);
    day.setUTCDate(day.getUTCDate() + days);
    return day.toISOString().slice(0, 10);
}

/** The same day some months on, or that month's last day when the month is shorter. */
function shiftMonth(date, months) {
    const [y, m, d] = date.split('-').map(Number);
    const last = new Date(Date.UTC(y, m + months, 0)).getUTCDate();
    return new Date(Date.UTC(y, m - 1 + months, Math.min(d, last))).toISOString().slice(0, 10);
}

function calendarDayLabel(date, count, locale) {
    const day = new Intl.DateTimeFormat(locale, { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric',
        timeZone: 'UTC' }).format(utcDay(date));
    return `${day}: ${count ? plural(count, 'chat') : 'no chats'}`;
}

function monthTitle(month, locale) {
    return new Intl.DateTimeFormat(locale, { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(utcDay(month));
}

function calendarTotal(total, month, filtered, locale) {
    const name = new Intl.DateTimeFormat(locale, { month: 'long', timeZone: 'UTC' }).format(utcDay(month));
    const noun = filtered ? 'matching chat' : 'chat';
    return total ? `${plural(total, noun)} in ${name}` : `No ${noun}s in ${name}`;
}

function localDay(date = new Date()) {
    return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

/**
 * Brings the calendar up to date with the search on screen. It counts again only when the search or the month changed
 * (picking days changes neither); a new search opens the month of the date filter, else this month, or the month of
 * its newest chats when this month has none.
 */
async function refreshCalendar(month) {
    el.calendar.hidden = state.view !== 'prompts';
    if (el.calendar.hidden) return;
    const params = { q: state.q, mode: state.mode, scope: state.scope, workspaceId: state.workspaceId,
        model: state.model, source: state.source, tags: state.tags, starred: state.starred || undefined,
        contains: state.contains };
    const key = JSON.stringify(params);
    const newSearch = key !== cal.key;
    const dated = (state.from || state.to).slice(0, 7);
    let target = month || cal.goto || (newSearch ? dated || localDay().slice(0, 7) : cal.month);
    cal.goto = '';
    if (!newSearch && target === cal.month && (cal.data || cal.error)) {
        renderCalendar();
        return;
    }
    const seq = ++cal.seq;
    let data = null;
    let error = '';
    try {
        data = await api.promptCalendar({ ...params, month: target });
        if (newSearch && !month && !dated && data.total === 0 && data.previous) {
            target = data.previous.slice(0, 7);
            data = await api.promptCalendar({ ...params, month: target });
        }
    } catch {
        error = 'The days can’t be counted for this search.';
    }
    if (seq !== cal.seq) return;
    Object.assign(cal, { key, month: target, data, error });
    renderCalendar();
}

function renderCalendar() {
    const { month, data } = cal;
    if (!month || el.calendar.hidden) return;
    const focused = document.activeElement;
    const onDay = el.calGrid.contains(focused); // checked before the redraw replaces the focused day
    const counts = new Map((data?.days ?? []).map(d => [d.date, d.count]));
    const max = Math.max(0, ...counts.values());
    const today = localDay();
    cal.focus = [cal.focus, state.from, state.to, today, data?.days?.[0]?.date, `${month}-01`]
        .find(d => Boolean(d) && d.startsWith(`${month}-`));
    const picked = d => Boolean(state.from || state.to) && (!state.from || d >= state.from) && (!state.to || d <= state.to);
    const filtered = Boolean(state.q.trim() || state.model || state.source || state.tags.length || state.starred
        || state.contains.length);

    el.calMonth.textContent = monthTitle(month, LOCALE);
    for (const [btn, day, word] of [[el.calPrev, data?.previous, 'Earlier'], [el.calNext, data?.next, 'Later']]) {
        btn.disabled = !day;
        const label = day ? `${word} chats: ${monthTitle(day.slice(0, 7), LOCALE)}` : `No ${word.toLowerCase()} chats`;
        btn.title = label;
        btn.setAttribute('aria-label', label);
    }
    cal.summary = cal.error || (data ? calendarTotal(data.total, month, filtered, LOCALE) : '');
    el.calTotal.textContent = cal.summary;

    const first = firstDayOfWeek(LOCALE);
    const weekday = style => new Intl.DateTimeFormat(LOCALE, { weekday: style, timeZone: 'UTC' });
    const head = Array.from({ length: 7 }, (_, i) => utcDay(`2024-01-0${(first - 1 + i) % 7 + 1}`)) // 1 Jan 2024: Monday
        .map(d => `<th scope="col" abbr="${escapeHtml(weekday('long').format(d))}">${escapeHtml(weekday('short').format(d))}</th>`);
    const rows = calendarWeeks(month, first).map(week => `<tr>${week.map(date => {
        if (!date) return '<td></td>';
        const count = counts.get(date) ?? 0;
        const label = escapeHtml(calendarDayLabel(date, count, LOCALE));
        return `<td role="gridcell" class="cal-day l${heatLevel(count, max)}${picked(date) ? ' picked' : ''}"`
            + ` data-date="${date}" data-count="${count}" tabindex="${date === cal.focus ? 0 : -1}"`
            + ` aria-selected="${picked(date)}"${date === today ? ' aria-current="date"' : ''} aria-label="${label}">`
            + `${Number(date.slice(8))}</td>`;
    }).join('')}</tr>`);
    el.calGrid.innerHTML = `<thead><tr>${head.join('')}</tr></thead><tbody>${rows.join('')}</tbody>`;
    // keep the keyboard where it was: on the day after a redraw, or on the days when a month button just went grey
    if (onDay || focused?.disabled && (focused === el.calPrev || focused === el.calNext)) {
        el.calGrid.querySelector('[tabindex="0"]')?.focus();
    }
}

/** The line under the calendar names the day under the pointer or the keyboard, else the month's total. */
function showCalendarDay(cell) {
    el.calTotal.textContent = cell ? calendarDayLabel(cell.dataset.date, Number(cell.dataset.count), LOCALE)
        : cal.summary ?? '';
}

function pickDay(date, extend) {
    Object.assign(state, pickDates(state, date, extend));
    cal.focus = date;
    syncControls();
    search();
}

/** Arrow keys move by a day or a week, Home/End to the ends of the week, Page Up/Down by a month; Enter picks. */
function onCalendarKey(e) {
    const cell = e.target.closest('.cal-day');
    if (!cell) return;
    const date = cell.dataset.date;
    const steps = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 };
    let target;
    if (e.key in steps) {
        target = shiftDay(date, steps[e.key]);
    } else if (e.key === 'PageUp' || e.key === 'PageDown') {
        target = shiftMonth(date, e.key === 'PageUp' ? -1 : 1);
    } else if (e.key === 'Home' || e.key === 'End') {
        const week = [...cell.parentElement.querySelectorAll('.cal-day')];
        target = (e.key === 'Home' ? week[0] : week.at(-1)).dataset.date;
    } else if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        pickDay(date, e.shiftKey);
        return;
    } else {
        return;
    }
    e.preventDefault();
    cal.focus = target;
    if (target.startsWith(`${cal.month}-`)) {
        renderCalendar();
    } else {
        refreshCalendar(target.slice(0, 7));
    }
}

function jumpCalendar(day) {
    if (!day) return;
    cal.focus = day;
    refreshCalendar(day.slice(0, 7));
}

// ---------------------------------------------------------------- results

function hasFilters() {
    if (state.view === 'code') return Boolean(state.q || state.language || state.from || state.to || state.starred);
    if (LIST_VIEWS.includes(state.view)) return Boolean(state.q);
    return state.q || state.model || state.tags.length || state.from || state.to
        || (state.view === 'prompts' && (state.starred || state.contains.length || state.source));
}

function renderResults() {
    renderSelectAll(); // also gone from the views without a selection
    if (state.view === 'code') return renderCode();
    if (state.view === 'highlights') return renderHighlights();
    if (state.view === 'trash') return renderTrash();
    if (state.view === 'conversations') return renderConversations();
    if (state.view === 'reminders') return renderReminders();
    if (state.view === 'suggestions') return renderSuggestions();
    if (state.view === 'ai-reads') return renderAiReads();
    if (state.view === 'checklists') return renderChecklists();
    const { items, total, tookMs } = state.result;
    const noun = state.view === 'prompts' && state.starred ? 'starred answer' : 'result';
    const summary = [plural(total, noun) + (state.q ? ` for “${state.q}”` : ''), `${tookMs} ms`];
    if (state.q && state.view === 'prompts') summary.push(el.scope.selectedOptions[0]?.textContent ?? '');
    el.stats.textContent = summary.filter(Boolean).join(' · ');
    updateBulk();
    renderSidebar(); // the saved search on screen, if any, and whether "Save search" is offered

    if (!items.length) {
        el.results.innerHTML = emptyState();
        el.pager.replaceChildren();
        return;
    }
    const pattern = highlightPattern(state.q, state.mode);
    const ordered = starOrderShown(state); // the Starred list in your order: each chat in it can move up and down
    el.results.replaceChildren(...items.map((item, i) => state.view === 'notes' ? noteCard(item)
        : promptCard(item, ordered ? state.page * PAGE_SIZE + i : null, total)));
    el.results.querySelectorAll('.card-response').forEach(box => {
        if (box.scrollHeight > box.clientHeight + 2) box.classList.add('long');
    });
    if (pattern) {
        el.results.querySelectorAll('.card-prompt:not(.snippet), .card-title, .card-response:not(.snippet)')
            .forEach(n => highlight(n, pattern));
    }
    renderPager(total);
}

function skeleton() {
    const card = `<div class="card skeleton" aria-hidden="true"><div class="bar" style="width:38%"></div>
        <div class="bar" style="width:82%"></div><div class="bar" style="width:64%"></div></div>`;
    return card.repeat(4);
}

function suggestion(label, action) {
    return `<button type="button" class="btn btn-outline btn-sm" data-suggest="${action}">${escapeHtml(label)}</button>`;
}

/**
 * The first screen, before anything is saved: how to connect the AI tools (a Microsoft Store install, which skips the
 * setup's box, relies on it).
 */
function nothingBackedUpHtml(origin, cloud = false) {
    if (cloud) {
        return `<div class="empty-state"><h3>Nothing backed up yet</h3>
        <p>Connect your AI tool in three steps on <a href="/profile.html">your account page</a>: create a token, pick your
        tool, and copy its settings and saving instruction. Every answer is saved from then on. Or save an exchange by
        hand.</p>
        <div class="suggestions">${suggestion('Add prompt & response', 'add')}</div></div>`;
    }
    return `<div class="empty-state"><h3>Nothing backed up yet</h3>
        <p>On Windows, open <strong>PromptBackup - Connect AI tools</strong> from the Start menu: it connects Claude
        Code, GitHub Copilot, Claude Desktop, Codex CLI and Gemini CLI, and every answer is saved from then on. For any other AI tool,
        <strong>Connect your AI tool</strong> gives the settings for the MCP server
        <code>${escapeHtml(origin)}/mcp</code>. Or save an exchange by hand.</p>
        <p>Used Claude Code on this PC before? It deletes its sessions after 30 days: import the ones it still keeps.</p>
        <div class="suggestions">${suggestion('Connect your AI tool', 'connect')}
            ${suggestion('Add prompt & response', 'add')}
            ${suggestion('Import Claude Code sessions', 'claude-code')}</div></div>`;
}

function emptyState() {
    const totalPrompts = state.workspaces.reduce((n, w) => n + w.promptCount, 0);
    if (state.view === 'prompts' && totalPrompts === 0 && !hasFilters()) {
        return nothingBackedUpHtml(location.origin, cloudEdition);
    }
    if (state.view === 'notes' && !hasFilters()) {
        return `<div class="empty-state"><h3>No notes here yet</h3>
            <p>Write one, keep an answer with <b>Save to notes</b>, or ask your agent to <code>save_note</code>.</p>
            <div class="suggestions">${suggestion('New note', 'add')}</div></div>`;
    }
    if (state.view === 'prompts' && state.starred && !state.q && !state.model && !state.tags.length && !state.from
        && !state.to && !state.contains.length && !state.source) {
        return `<div class="empty-state"><h3>No starred answers${state.workspaceId ? ' in this workspace' : ''} yet</h3>
            <p>Click the star on an answer, or press <kbd>S</kbd> while it's open, to keep it here, one click away.</p>
            ${state.workspaceId ? `<div class="suggestions">${suggestion('Starred answers from every workspace', 'all')}</div>`
                : ''}</div>`;
    }
    const tips = [];
    if (state.mode !== 'fuzzy' && state.q) tips.push(suggestion('Try fuzzy search (tolerates typos)', 'fuzzy'));
    if (state.view === 'prompts' && state.scope !== 'all') tips.push(suggestion('Search prompt + response', 'scope'));
    if (state.model || state.tags.length || state.from || state.to
        || (state.view === 'prompts' && (state.starred || state.contains.length || state.source))) {
        tips.push(suggestion('Clear filters', 'clear'));
    }
    if (state.workspaceId) tips.push(suggestion('Search everywhere', 'all'));
    return `<div class="empty-state"><h3>No matches${state.q ? ` for “${escapeHtml(state.q)}”` : ''}</h3>
        <p>Full-text syntax: <code>"exact phrase"</code> <code>-exclude</code> <code>OR</code> <code>^@Literal</code></p>
        <div class="suggestions">${tips.join('')}</div></div>`;
}

function onSuggestion(action) {
    if (action === 'add') return state.view === 'notes' ? openNoteForm() : openPromptForm();
    if (action === 'claude-code') return openBackupAt('[data-choose-code]');
    if (action === 'connect') return openConnect();
    if (action === 'fuzzy') state.mode = 'fuzzy';
    if (action === 'scope') state.scope = 'all';
    if (action === 'any-language') state.language = '';
    if (action === 'any-kind') state.kind = '';
    if (action === 'checklists-all') state.checklistShow = 'all';
    if (action === 'clear') {
        Object.assign(state, { model: '', source: '', tags: [], from: '', to: '', starred: false, contains: [],
            language: '' });
        renderSidebar();
    }
    if (action === 'all') {
        state.workspaceId = null;
        state.notebookId = null;
        state.page = 0;
        syncControls();
        return refreshAll();
    }
    if (action === 'search-chats') {
        // the same words in every question and answer of the chats, with no filter left over from before
        Object.assign(state, { view: 'prompts', page: 0, model: '', source: '', tags: [], from: '', to: '',
            starred: false, contains: [] });
        syncControls();
        return refreshAll();
    }
    syncControls();
    renderFacets();
    search();
}

/** Opens Backup & restore at one of its parts: scrolled into view, with the keyboard focus on it. */
function openBackupAt(selector) {
    return openBackupDialog().then(() => {
        const part = document.querySelector(selector);
        part?.scrollIntoView({ block: 'center' });
        part?.focus();
    });
}

function meta(...parts) {
    return parts.filter(Boolean).map(escapeHtml).join(' · ');
}

function chips(tags) {
    return tags.map(t => `<span class="chip">${escapeHtml(t)}</span>`).join('');
}

/**
 * A chat's card. {@code at}: its place in the Starred list in your order (0 = the top, of {@code total}), which gives
 * it Move up and Move down; null anywhere else.
 */
function promptCard(p, at = null, total = 0) {
    const reminders = state.view === 'reminders'; // a list to work through one by one: nothing to select there
    const card = document.createElement('article');
    card.className = `card${state.selected.has(p.id) ? ' selected' : ''}${reminders ? ' remind-card' : ''}`
        + wsEdgeClass(wsColorOf(p.workspace)); // the edge of its workspace's colour
    card.dataset.id = p.id;
    card.innerHTML = `
        ${reminders ? '' : `<input type="checkbox" class="sel" aria-label="Select prompt ${p.id}" ${
            state.selected.has(p.id) ? 'checked' : ''}>`}
        <div class="card-head">
            ${starButton(p.id, p.starredAt != null)}
            ${wsChipHtml(p.workspace)}${p.aiHiddenAt ? aiHiddenMark() : ''}${p.aiPinnedAt ? aiPinnedMark() : ''}
            <span class="card-meta">${meta(formatDate(p.createdAt), p.model, toolName(p.source))}</span>
            ${remindChipHtml(p.id, p.remindOn, localDay())}
            <span class="card-tags">${chips(p.tags)}</span>
            <span class="card-actions">
                ${reminders ? `<button type="button" class="btn btn-outline btn-sm" data-act="remind-done"
                    aria-label="Done with the reminder for #${p.id}" title="Take the reminder off: you came back to it"
                    >Done</button>` : ''}
                ${at === null ? '' : orderButtonsHtml(p.id, at, total)}
                <button type="button" class="text-btn" data-act="open">Open</button>
                <button type="button" class="btn btn-outline btn-sm" data-act="delete">Delete</button>
            </span>
        </div>
        ${conversationLineHtml(p.conversationTitle)}
        ${p.promptSnippet != null
            ? `<div class="card-prompt snippet" data-act="open">${snippetHtml(p.promptSnippet)}</div>`
            : `<div class="card-prompt" data-act="open">${promptPreviewHtml(p.promptPreview)}</div>`}
        ${p.responseLength === 0 ? '<div class="card-response empty" data-act="open">No response stored</div>'
            : p.responseSnippet != null
                ? `<div class="card-response snippet" data-act="open">${snippetHtml(p.responseSnippet)}</div>`
                : `<div class="card-response md" data-act="open">${markdown(p.responsePreview)}</div>`}
        ${insideHtml(p.contents)}`;
    return card;
}

/** The card's "what's inside" line; a click on it opens the chat, like a click on the preview. */
function insideHtml(contents) {
    const items = insideItems(contents);
    if (!items.length) return '';
    return `<ul class="card-inside" data-act="open" aria-label="Inside this chat">${items.map(({ kind, text }) =>
        `<li class="inside-${kind}">${ICONS[kind]}<span>${escapeHtml(text)}</span></li>`).join('')}</ul>`;
}

const STAR_TITLE = { on: 'Starred: click to remove the star', off: 'Star this answer to find it in Starred' };

/** The star toggle of an answer: aria-pressed holds its state, and every copy on the page shares data-id. */
function starButton(id, starred) {
    return `<button type="button" class="star-btn" data-act="star" data-id="${id}" aria-pressed="${starred}"
        aria-label="Star answer #${id}" title="${starred ? STAR_TITLE.on : STAR_TITLE.off}">${ICONS.star}</button>`;
}

// ---------------------------------------------------------------- the order of the notes

/**
 * The orders of a list of notes, as the select offers them: '' the usual one (the last edited first, the best match
 * first when searching for words), the newest or the oldest written first, or by title with the numbers in a title in
 * number order. A notebook keeps its own on the server ('edited' for the usual one); a list of several notebooks
 * takes one for the moment, in its address.
 */
const NOTE_ORDERS = ['', 'newest', 'oldest', 'title'];
const NOTE_ORDER_WORDS = { '': 'the last edited first', newest: 'the newest first', oldest: 'the oldest first',
    title: 'by title' };

/** The order of the notes on screen: the open notebook's own, else the one picked for this list ('' the usual). */
function noteOrderOf(s) {
    const order = s.notebookId ? s.notebooks?.find(n => n.id === s.notebookId)?.noteOrder : s.noteOrder;
    return NOTE_ORDERS.includes(order) ? order : '';
}

/** The first choice's name: what the usual order does with the words searched for now. */
function noteOrderFirstLabel(q) {
    return (q ?? '').trim() ? 'Best match first' : 'Last edited first';
}

/** The select's name (and tooltip): in a notebook, the order picked is kept for it. */
function noteOrderLabel(notebook) {
    return notebook ? `Order of the notes in “${notebook}”, kept for this notebook` : 'Order of the notes';
}

/** What a toast says of a notebook's new order: for the usual one, what it does with the words searched for now. */
function noteOrderToast(notebook, order, q = '') {
    const words = order === 'newest' || order === 'oldest' || order === 'title' ? NOTE_ORDER_WORDS[order]
        : (q ?? '').trim() ? 'the best match first' : NOTE_ORDER_WORDS[''];
    return `Notes in “${notebook}” now show ${words}`;
}

/** The date a note card shows: the day it was written in an order by that day, else its last edit (as before). */
function noteDateOf(n, order) {
    return order === 'newest' || order === 'oldest' ? n.createdAt : n.updatedAt;
}

/** The select as the list on screen has it: its value, the name of its first choice and its own name. */
function syncNoteOrder() {
    el.noteOrder.options[0].textContent = noteOrderFirstLabel(state.q);
    el.noteOrder.value = noteOrderOf(state);
    const notebook = state.notebookId ? state.notebooks.find(n => n.id === state.notebookId)?.name : '';
    const label = noteOrderLabel(notebook);
    el.noteOrder.setAttribute('aria-label', label);
    el.noteOrder.title = label;
}

/** How long a choice rests before a notebook keeps it: the arrow keys step through the choices one by one. */
const NOTE_ORDER_REST_MS = 500;
let noteOrderSave = null;

/**
 * A choice in the select: kept for the open notebook, or for this list of several notebooks while it is shown. The
 * list follows at once; a notebook's order is saved once the choice rests, with one toast.
 */
function chooseNoteOrder(order) {
    const nb = state.notebookId ? state.notebooks.find(n => n.id === state.notebookId) : null;
    if (!nb) {
        state.noteOrder = order;
        search();
        return;
    }
    state.notebooks = state.notebooks.map(n => n.id === nb.id ? { ...n, noteOrder: order || 'edited' } : n);
    search();
    clearTimeout(noteOrderSave);
    noteOrderSave = setTimeout(() => saveNoteOrder(nb.id, order), NOTE_ORDER_REST_MS);
}

async function saveNoteOrder(id, order) {
    try {
        const saved = await api.setNoteOrder(id, order || 'edited');
        state.notebooks = state.notebooks.map(n => n.id === saved.id ? saved : n);
        toast(noteOrderToast(saved.name, order, state.q));
    } catch (e) {
        toast(e.message, 'error');
        refreshAll(); // the orders as the server keeps them; a notebook deleted meanwhile leaves the list
    }
}

function noteCard(n) {
    const card = document.createElement('article');
    card.className = `card note${state.selected.has(n.id) ? ' selected' : ''}${wsEdgeClass(wsColorOf(n.workspace))}`;
    card.dataset.id = n.id;
    card.innerHTML = `
        <input type="checkbox" class="sel" aria-label="Select note ${n.id}" ${state.selected.has(n.id) ? 'checked' : ''}>
        <div class="card-head">
            ${wsChipHtml(n.workspace, ` › ${escapeHtml(n.notebook)}`)}${n.aiPinnedAt ? aiPinnedMark() : ''}
            <span class="card-meta">${meta(formatDate(noteDateOf(n, noteOrderOf(state))), toolName(n.source))}</span>
            <span class="card-tags">${chips(n.tags)}</span>
            <span class="card-actions">
                <button type="button" class="text-btn" data-act="open">Open</button>
                <button type="button" class="btn btn-outline btn-sm" data-act="delete">Delete</button>
            </span>
        </div>
        <div class="card-title" data-act="open">${escapeHtml(n.title)}</div>
        ${n.contentLength === 0 ? '<div class="card-response empty" data-act="open">Empty note</div>'
            : `<div class="card-response md" data-act="open">${markdown(n.contentPreview)}</div>`}`;
    return card;
}

// ---------------------------------------------------------------- code library

function renderCode() {
    const { items, total, tookMs, languages, pending } = state.result;
    el.stats.textContent = codeStats({ total, q: state.q, language: state.language, tookMs, pending,
        workspace: state.workspaceId ? workspaceName(state.workspaceId) : '' });
    renderLanguages(languages);
    renderSidebar();
    if (!items.length) {
        el.results.innerHTML = codeEmptyState(pending);
        el.pager.replaceChildren();
        // answers saved before the library existed are being read: look again soon (nothing on screen to lose),
        // with the sidebar's counts
        if (pending > 0) {
            state.codeRetry = setTimeout(async () => {
                if (state.view !== 'code') return;
                await refreshWorkspaces().catch(() => {});
                runSearch();
            }, 4000);
        }
        return;
    }
    el.results.replaceChildren(...items.map(codeCard));
    const pattern = codePattern(state.q);
    if (pattern) el.results.querySelectorAll('.code-body code').forEach(n => highlight(n, pattern));
    renderPager(total);
}

/** One chip per language with its count; a second click on the chosen one shows every language again. */
function renderLanguages(languages = []) {
    const focused = el.languageFilter.contains(document.activeElement) ? document.activeElement.dataset.language : null;
    const list = [...languages];
    if (state.language && !list.some(l => l.language === state.language)) {
        list.push({ language: state.language, count: 0 });
    }
    if (!list.length) {
        el.languageFilter.innerHTML = '<span class="muted small">No code yet</span>';
        return;
    }
    el.languageFilter.replaceChildren(...list.map(({ language, count }) => button(
        `${languageName(language)} · ${count}`, `chip${state.language === language ? ' on' : ''}`, () => {
            state.language = state.language === language ? '' : language;
            search();
        }, { 'aria-pressed': state.language === language, 'data-language': language })));
    if (focused) el.languageFilter.querySelector(`[data-language="${CSS.escape(focused)}"]`)?.focus();
}

function codeEmptyState(pending) {
    if (pending > 0) {
        return `<div class="empty-state"><h3>Looking for code in your answers…</h3>
            <p>${plural(pending, 'answer')} saved earlier still to read. The code shows up here as it's found.</p></div>`;
    }
    if (!hasFilters()) {
        const anywhere = state.workspaceId && state.workspaces.some(w => w.codeCount > 0);
        return `<div class="empty-state"><h3>No code ${state.workspaceId ? 'in this workspace ' : ''}yet</h3>
            <p>Every code block of a saved answer lands here, ready to copy: commands, snippets, config files.</p>
            ${anywhere ? `<div class="suggestions">${suggestion('Code from every workspace', 'all')}</div>` : ''}</div>`;
    }
    const tips = [];
    if (state.language) tips.push(suggestion('Any language', 'any-language'));
    if (state.starred || state.from || state.to) tips.push(suggestion('Clear filters', 'clear'));
    if (state.workspaceId) tips.push(suggestion('Search everywhere', 'all'));
    return `<div class="empty-state"><h3>No code matches${state.q ? ` “${escapeHtml(state.q)}”` : ''}</h3>
        <p>Every word must appear in the code, in any case; put <code>"a few words"</code> in quotes to find them
        side by side.</p>
        <div class="suggestions">${tips.join('')}</div></div>`;
}

function codeCard(c) {
    const card = document.createElement('article');
    const name = languageName(c.language);
    const long = c.lines > CODE_PREVIEW_LINES;
    card.className = `card code-card${wsEdgeClass(wsColorOf(c.workspace))}`;
    card.dataset.block = c.id; // not data-id: that names an answer (stars find their cards by it)
    card.setAttribute('aria-label', `${name}, ${plural(c.lines, 'line')}, from: ${c.question || 'an answer'}`);
    card.innerHTML = `
        <div class="card-head">
            <span class="lang-badge">${escapeHtml(name)}</span>
            ${wsChipHtml(c.workspace)}
            <span class="card-meta">${meta(plural(c.lines, 'line'), formatDate(c.createdAt), c.model)}</span>
            ${c.starred ? `<span class="code-starred" role="img" aria-label="From a starred answer"
                title="From a starred answer">${ICONS.star}</span>` : ''}
            <span class="card-actions">
                <button type="button" class="btn btn-outline btn-sm" data-act="copy-code"
                    aria-describedby="code-q-${c.id}">Copy</button>
                <button type="button" class="text-btn" data-act="open-code"
                    aria-describedby="code-q-${c.id}">Open answer</button>
            </span>
        </div>
        <div class="card-prompt code-question" id="code-q-${c.id}" data-act="open-code"
            title="Open the answer at this code">${
            escapeHtml(c.question || 'Untitled question')}</div>
        <pre class="code-body${long ? ' collapsed' : ''}" tabindex="0" aria-label="${escapeHtml(name)} code"><code>${
            escapeHtml(c.code)}</code></pre>
        ${long || c.truncated ? `<button type="button" class="text-btn code-more" data-act="more-code"
            aria-expanded="false">Show all ${plural(c.lines, 'line')}</button>` : ''}`;
    return card;
}

function onCodeClick(event, card) {
    const act = event.target.closest('[data-act]')?.dataset.act;
    const item = state.result?.items.find(i => i.id === Number(card.dataset.block));
    if (!item || !act) return;
    if (act === 'copy-code') copyCode(item);
    if (act === 'open-code') openPrompt(item.promptId, { code: item });
    if (act === 'more-code') toggleCode(card, item, event.target.closest('button'));
}

/** The whole block: the list cuts very long code, so it comes from PromptBackup the first time it's needed. */
async function fullCode(item) {
    if (item.truncated) {
        const whole = await api.getCode(item.id);
        Object.assign(item, { code: whole.code, truncated: false });
    }
    return item.code;
}

async function copyCode(item) {
    try {
        await navigator.clipboard.writeText(await fullCode(item));
        toast(copiedCode(item.language, item.lines));
    } catch (e) {
        toast(e instanceof ApiError ? e.message : 'The browser didn’t allow copying: select the code and copy it instead',
            'error');
    }
}

async function toggleCode(card, item, toggle) {
    const open = toggle.getAttribute('aria-expanded') !== 'true';
    const pre = card.querySelector('.code-body');
    if (open && item.truncated) {
        try {
            pre.firstElementChild.textContent = await fullCode(item);
        } catch (e) {
            return toast(e.message, 'error');
        }
        const pattern = codePattern(state.q);
        if (pattern) highlight(pre.firstElementChild, pattern);
    }
    pre.classList.toggle('collapsed', !open && item.lines > CODE_PREVIEW_LINES);
    toggle.setAttribute('aria-expanded', String(open));
    toggle.textContent = open ? 'Show less' : `Show all ${plural(item.lines, 'line')}`;
}

/** Scrolls the open answer to the code block the library showed and marks it for a moment. */
function revealCode(box, item) {
    const blocks = [...box.querySelectorAll('pre')];
    const text = pre => (pre.querySelector('code')?.textContent ?? '').replace(/\n$/, '');
    const target = blocks.find(pre => text(pre) === item.code) ?? blocks[item.position - 1];
    if (!target) return;
    target.classList.add('code-target');
    target.scrollIntoView({ block: 'center' });
    setTimeout(() => target.classList.remove('code-target'), 2500);
}

function onResultsClick(event) {
    const suggest = event.target.closest('[data-suggest]')?.dataset.suggest;
    if (suggest) return onSuggestion(suggest);
    if (state.view === 'suggestions') return onSuggestionCardClick(event);
    if (state.view === 'ai-reads') return onAiReadsClick(event);
    const card = event.target.closest('.card');
    if (!card) return;
    if (state.view === 'code') return onCodeClick(event, card);
    if (state.view === 'highlights') return onHighlightCardClick(event, card);
    if (state.view === 'trash') return onTrashCardClick(event, card);
    if (state.view === 'conversations') return onConversationCardClick(event, card);
    if (state.view === 'checklists') return onChecklistCardClick(event, card);
    const id = Number(card.dataset.id);
    if (event.target.classList.contains('sel')) {
        event.target.checked ? state.selected.add(id) : state.selected.delete(id);
        card.classList.toggle('selected', event.target.checked);
        if (state.everything && event.target.checked) takeIntoEverything(id);
        if (state.everything && state.selected.size === 0) state.everything = null;
        updateBulk();
        return;
    }
    if (event.target.closest('a')) return; // links inside rendered markdown
    if (event.target.closest('video, audio')) return; // playing a video in the preview
    const act = event.target.closest('[data-act]')?.dataset.act;
    // a click on the preview opens it, but selecting some of its text doesn't
    if (act === 'open' && event.target.closest('.card-response') && String(window.getSelection() ?? '')) return;
    if (act === 'star-up' || act === 'star-down') {
        return orderMove(card, act, event.shiftKey, event.detail === 0); // detail 0: Enter or Space, the keyboard
    }
    if (act === 'star') {
        const star = event.target.closest('.star-btn');
        return setStar(id, star.getAttribute('aria-pressed') !== 'true',
            state.result?.items.find(i => i.id === id)?.workspaceId);
    }
    if (act === 'remind') {
        return openRemindDialog({ id, day: state.result?.items.find(i => i.id === id)?.remindOn ?? null,
            opener: event.target.closest('[data-act]') });
    }
    if (act === 'remind-done') return doneReminder(id, card);
    if (act === 'open') state.view === 'notes' ? openNote(id) : openPrompt(id);
    if (act === 'delete' && state.view === 'notes') deleteNotes([id]);
    if (act === 'delete' && state.view !== 'notes') {
        const index = [...el.results.querySelectorAll('.card')].indexOf(card);
        deletePrompts([id]).then(done => done && focusCard(index, 'button[data-act="open"]'));
    }
}

/** After a card left the list, the keyboard goes on to the one that took its place (or to the search box). */
function focusCard(index, selector) {
    const cards = el.results.querySelectorAll('.card');
    (cards[Math.min(index, cards.length - 1)]?.querySelector(selector) ?? el.q).focus();
}

// ---------------------------------------------------------------- highlights

/** Characters of the text kept on each side of a highlighted passage, to find it again after an edit moved it. */
const HIGHLIGHT_CONTEXT = 32;

/** Whether index i of text falls between the two halves of an emoji (or another character outside the BMP). */
function splitsPair(text, i) {
    return i > 0 && i < text.length && /[\uD800-\uDBFF]/.test(text[i - 1]) && /[\uDC00-\uDFFF]/.test(text[i]);
}

/**
 * What a highlight of text[start, end) keeps to be found again: the passage word for word without the white space
 * around it, up to HIGHLIGHT_CONTEXT characters on each side (never half an emoji) and where it starts. Null when the
 * range holds nothing but white space.
 */
function highlightAnchor(text, start, end) {
    let from = start;
    let to = end;
    while (from < to && /\s/.test(text[from])) from++;
    while (to > from && /\s/.test(text[to - 1])) to--;
    if (from >= to) return null;
    let before = Math.max(0, from - HIGHLIGHT_CONTEXT);
    if (splitsPair(text, before)) before++;
    let after = Math.min(text.length, to + HIGHLIGHT_CONTEXT);
    if (splitsPair(text, after)) after--;
    return { quote: text.slice(from, to), prefix: text.slice(before, from), suffix: text.slice(to, after),
        position: from };
}

/** How many characters the ends of a and b have in common. */
function sharedEnd(a, b) {
    let n = 0;
    while (n < a.length && n < b.length && a[a.length - 1 - n] === b[b.length - 1 - n]) n++;
    return n;
}

/** How many characters the starts of a and b have in common. */
function sharedStart(a, b) {
    let n = 0;
    while (n < a.length && n < b.length && a[n] === b[n]) n++;
    return n;
}

/**
 * Where a highlight's passage is in text now, as { start, end }: at its position while it is still there, else the
 * copy whose surroundings match the kept prefix and suffix best (of equals, the one nearest to where it was). Null when
 * the passage is no longer in the text.
 */
function findHighlight(text, { quote, prefix = '', suffix = '', position = 0 }) {
    if (!quote) return null;
    if (text.startsWith(quote, position)) return { start: position, end: position + quote.length };
    let best = null;
    for (let at = text.indexOf(quote); at !== -1; at = text.indexOf(quote, at + 1)) {
        const score = sharedEnd(text.slice(Math.max(0, at - prefix.length), at), prefix)
            + sharedStart(text.slice(at + quote.length, at + quote.length + suffix.length), suffix);
        const distance = Math.abs(at - position);
        if (!best || score > best.score || (score === best.score && distance < best.distance)) {
            best = { at, score, distance };
        }
    }
    return best && { start: best.at, end: best.at + quote.length };
}

/** The highlights of one text as ranges to mark, in the order of the text; those no longer in it are left out. */
function highlightRanges(text, highlights) {
    return highlights.map(h => ({ h, range: findHighlight(text, h) })).filter(x => x.range)
        .map(({ h, range }) => ({ id: h.id, start: range.start, end: range.end, note: h.note ?? null,
            kind: h.kind ?? null, outdated: Boolean(h.kind && h.outdatedAt) }))
        .sort((a, b) => a.start - b.start || b.end - a.end);
}

/** A highlighted passage to read: the blank lines a list or a table leaves between its parts shrink to one. */
function readableQuote(quote) {
    return quote.replace(/\n[ \t]*\n(?:[ \t]*\n)+/g, '\n\n');
}

// ---------------------------------------------------------------- decisions, open questions and dead ends

/**
 * What a highlight can be to its project besides a plain one (the server's HighlightService.KINDS): a decision (what
 * was settled), an open question (what is still to settle) or a dead end (what was tried or considered and ruled out,
 * not to be tried again).
 */
const HIGHLIGHT_KINDS = ['decision', 'question', 'dead_end'];
/** A project's record: every kind together, as the list, Continue in a new chat and AI tools ask for it. */
const RECORD_KINDS = HIGHLIGHT_KINDS.join(',');
/** What the Highlights list can keep to: every highlight, the record, or one kind. */
const HL_KIND_FILTERS = ['', RECORD_KINDS, ...HIGHLIGHT_KINDS];
/** The words for a kind of highlight; several kinds take theirs from these. */
const KIND_WORDS = {
    '': { one: 'highlight', many: 'highlights', none: 'highlights', title: 'Highlights' },
    decision: { one: 'decision', many: 'decisions', none: 'decisions', title: 'Decisions', name: 'Decision',
        marked: 'Marked as a decision' },
    question: { one: 'open question', many: 'open questions', none: 'open questions', title: 'Open questions',
        name: 'Open question', marked: 'Marked as an open question' },
    dead_end: { one: 'dead end', many: 'dead ends', none: 'dead ends', title: 'Dead ends', name: 'Dead end',
        marked: 'Marked as a dead end' },
};

/** The kinds named in a comma-separated list, once each, in the kinds' own order; unknown ones left out. */
function kindsIn(kind) {
    const named = String(kind ?? '').split(',');
    return HIGHLIGHT_KINDS.filter(k => named.includes(k));
}

/** "a and b", "a, b and c" (or "or"). */
function wordList(words, and) {
    return words.length < 2 ? words.join('') : `${words.slice(0, -1).join(', ')} ${and} ${words.at(-1)}`;
}

/** The words for a kind, or for several ("decisions, open questions and dead ends"); plain highlights otherwise. */
function kindWords(kind) {
    const kinds = kindsIn(kind);
    if (kinds.length < 2) return KIND_WORDS[kinds[0] ?? ''];
    const words = kinds.map(k => KIND_WORDS[k]);
    const many = wordList(words.map(w => w.many), 'and');
    return { one: wordList(words.map(w => w.one), 'or'), many, none: wordList(words.map(w => w.none), 'or'),
        title: many.charAt(0).toUpperCase() + many.slice(1) };
}

/** "Decision", "Open question", or "Highlight" for a plain one. */
function kindName(kind) {
    return kindWords(kind).name ?? 'Highlight';
}

/** "3 decisions", "1 open question", "2 dead ends", "5 decisions and open questions", "12 highlights". */
function kindCount(n, kind = '') {
    const words = kindWords(kind);
    return plural(n, words.one, words.many);
}

/** The message once a highlight was marked as a kind, or made plain again. */
function kindChangedText(kind) {
    return kindWords(kind).marked ?? 'Now a plain highlight';
}

/**
 * The words for a mark that no longer holds, by its kind (a plain highlight has none): an open question is answered,
 * a decision (replaced or reversed) or a dead end (worth trying again) no longer holds. {@code label}: the switch and
 * the tag; {@code since}: before the day it stopped holding; {@code on} and {@code off}: the messages.
 */
const OUTDATED_WORDS = {
    decision: { label: 'No longer holds', since: 'no longer holds since', on: 'Marked as no longer holding',
        off: 'The decision holds again' },
    question: { label: 'Answered', since: 'answered', on: 'Marked as answered', off: 'The question is open again' },
    dead_end: { label: 'No longer holds', since: 'no longer holds since', on: 'Marked as no longer holding',
        off: 'The dead end holds again' },
};

function outdatedWords(kind) {
    return OUTDATED_WORDS[kind] ?? null;
}

/** The message once a mark was said to no longer hold ({@code outdated}), or to hold again. */
function outdatedText(kind, outdated) {
    return outdatedWords(kind)?.[outdated ? 'on' : 'off'] ?? '';
}

/** Whether a marked passage still holds: plain highlights always do. */
function stillHolds(mark) {
    return !mark.outdatedAt;
}

/** "12 highlights for “retry” in alpha", "3 decisions in shop" */
function highlightStats({ total, q = '', workspace = '', kind = '' }) {
    return kindCount(total, kind) + (q ? ` for “${q}”` : '') + (workspace ? ` in ${workspace}` : '');
}

// ---------------------------------------------------------------- highlights gathered into a note

/** Day formats for notes ("Mon, Dec 7, 2026"), made once per time zone. */
const NOTE_DAYS = new Map();

/** The day of a moment as a note says it, in the person's time zone (or the one given). */
function noteDay(when, timeZone) {
    const key = timeZone ?? '';
    if (!NOTE_DAYS.has(key)) {
        NOTE_DAYS.set(key, new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric',
            year: 'numeric', timeZone }));
    }
    return NOTE_DAYS.get(key).format(new Date(when));
}

/** The address that opens a chat in this app, at one of its highlights: /?chat=3&hl=11. */
function chatLink(id, highlightId) {
    return `/?chat=${id}${highlightId ? `&hl=${highlightId}` : ''}`;
}

/**
 * A passage as a Markdown quote, word for word: every line marked and kept a line (two spaces end it when another
 * follows), the blank lines between its parts kept to one.
 */
function quoteLines(text) {
    const lines = readableQuote(String(text ?? '').replace(/\r\n?/g, '\n').trim()).split('\n');
    return lines.map((line, i) => {
        if (!line.trim()) return '>';
        return `> ${line}${lines[i + 1]?.trim() ? '  ' : ''}`;
    }).join('\n');
}

/**
 * The text of a note gathered from highlights, in the order given (the server's: the chat asked first first, and in
 * a chat its question before its answer): a line on what was gathered, then for each chat its question as a heading,
 * its AI tool, day and conversation with a link that opens it at its first highlight, and each passage quoted, word
 * for word, with its note.
 */
function highlightsNoteText(items, { q = '', workspace = '', kind = '', on = new Date(), timeZone } = {}) {
    const words = String(q ?? '').trim();
    const chats = new Set(items.map(h => h.promptId)).size;
    const blocks = [`${kindCount(items.length, kind)} from ${plural(chats, 'chat')}${workspace ? ` in ${workspace}` : ''}`
        + `${words ? ` with the words “${words}”` : ''}, gathered on ${noteDay(on, timeZone)}.`];
    let chat = null;
    for (const h of items) {
        if (h.promptId !== chat) {
            chat = h.promptId;
            const question = String(h.promptPreview ?? '').replace(/\s+/g, ' ').trim() || 'Untitled question';
            const where = [toolName(h.source), noteDay(h.promptCreatedAt, timeZone),
                h.conversationTitle ? `in “${h.conversationTitle}”` : '', `[Open the chat](${chatLink(h.promptId, h.id)})`];
            blocks.push(`## ${question}`, where.filter(Boolean).join(' · '));
        }
        // what each passage is, unless the note holds one kind only, and whether it no longer holds
        const kindLabel = h.kind && h.kind !== kind ? kindName(h.kind) : '';
        const ended = h.outdatedAt ? outdatedWords(h.kind)?.label : '';
        const label = kindLabel && ended ? `${kindLabel}, ${ended.toLowerCase()}` : kindLabel || ended;
        if (label) blocks.push(h.field === 'prompt' ? `**${label}**, from the question:` : `**${label}:**`);
        else if (h.field === 'prompt') blocks.push('From the question:');
        blocks.push(quoteLines(h.quote));
        // the note's own line breaks stay: two spaces end a line in Markdown
        if (h.note?.trim()) blocks.push(`**Note:** ${h.note.trim().split(/\r?\n/).join('  \n')}`);
    }
    return `${blocks.join('\n\n')}\n`;
}

/**
 * The title a note of highlights starts with: what they are (highlights, decisions, open questions), then the words
 * they were found by, else their workspace.
 */
function highlightsNoteTitle(q, workspace, kind = '') {
    const words = String(q ?? '').trim();
    const title = kindWords(kind).title;
    if (words) return `${title}: ${words}`;
    return workspace ? `${title} from ${workspace}` : title;
}

/** Where a note of these highlights goes: the list's own workspace, else the one most of them are in. */
function gatherWorkspace(items, current) {
    if (current) return current;
    const counts = new Map();
    items.forEach(h => counts.set(h.workspaceId, (counts.get(h.workspaceId) ?? 0) + 1));
    let most = null;
    counts.forEach((count, ws) => {
        if (most === null || count > counts.get(most)) most = ws;
    });
    return most;
}

/** What "Save as note" puts in the note, in words, over its fields. */
function gatherSummary(count, chats, kind = '') {
    const order = chats > 1 ? ', chat by chat in the order they were asked' : '';
    const each = count > 1 ? 'each passage' : 'the passage';
    const stay = chats > 1 ? 'The chats stay as they are' : 'The chat stays as it is';
    return `${kindCount(count, kind)} from ${plural(chats, 'chat')}${order}: ${each} word for word, with its note `
        + `and a link to its chat. ${stay}, and you can edit the note afterwards.`;
}

function gatheredMessage(count, notebook, kind = '') {
    return `Saved ${kindCount(count, kind)} as a note in My Notes › ${notebook}`;
}

/** "Save as note" over the Highlights list: every highlight it finds (not only this page), gathered into a new note. */
async function openGatherForm() {
    let gathered;
    try {
        gathered = await api.gatherHighlights({ q: state.q, workspaceId: state.workspaceId ?? '', kind: state.kind });
    } catch (e) {
        return toast(e.message, 'error');
    }
    const { items, chats } = gathered;
    if (!items.length) return toast(`There are no ${kindWords(state.kind).none} here to gather`);
    const listed = state.workspaceId ? workspaceName(state.workspaceId) : '';
    const ws = input(workspaceName(gatherWorkspace(items, state.workspaceId)), { list: 'workspace-names',
        placeholder: 'default' });
    const { field: notebook, datalist } = notebookField('General', ws);
    const title = input(highlightsNoteTitle(state.q, listed, state.kind), { maxlength: 500 });
    const grid = document.createElement('div');
    grid.className = 'form-grid four';
    grid.append(formRow('Workspace', ws), formRow('Notebook', notebook), formRow('Title', title));
    const what = document.createElement('p');
    what.className = 'save-search-what'; // the same band as the "Save search" dialog's: what goes in, in words
    what.textContent = gatherSummary(items.length, chats, state.kind);
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            const note = await api.createNote({ workspace: ws.value, notebook: notebook.value, title: title.value,
                content: highlightsNoteText(items, { q: state.q, workspace: listed, kind: state.kind }),
                source: 'from-highlights' });
            toast(gatheredMessage(items.length, note.notebook, state.kind));
            await refreshAll();
            openNote(note.id, { focusTitle: true });
        } catch (e) {
            error.textContent = e.message;
        }
    };
    title.addEventListener('keydown', e => {
        if (e.key === 'Enter' && !e.isComposing) {
            e.preventDefault();
            save();
        }
    });
    openModal({
        title: `Save ${kindCount(items.length, state.kind)} as a note`,
        body: [what, grid, datalist],
        foot: [error, button('Cancel', 'btn btn-outline', closeModal), button('Save as note', 'btn btn-primary', save)],
        form: true,
    });
    title.focus();
    title.select();
}

/**
 * "Continue in new chat" over the Highlights list: every highlight it finds (not only this page) that still holds,
 * each passage word for word with the question it came from, as one message to carry on in a new chat in any AI tool.
 * Kept to a workspace's decisions, open questions and dead ends, that is the project's record, for an AI that cannot
 * read it itself.
 */
async function continueHighlights() {
    let gathered;
    try {
        gathered = await api.gatherHighlights({ q: state.q, workspaceId: state.workspaceId ?? '', kind: state.kind });
    } catch (e) {
        return toast(e.message, 'error');
    }
    if (!gathered.items.length) return toast(`There are no ${kindWords(state.kind).none} here to copy`);
    const holding = gathered.items.filter(stillHolds);
    if (!holding.length) return toast('Everything here no longer holds (answered or replaced): nothing to carry on');
    openHandoff([], { marks: holding });
}

// ---------------------------------------------------------------- a conversation's best parts, kept as a note

/** A note keeps at most this many questions of a conversation: more is a book, not a note (keep them in two). */
const KEEP_MOST = 500;

/**
 * What "Save as note" in Read on one page does, in words, over its fields; {@code asides}: how many questions its user
 * set aside, which start unticked.
 */
function keepSummary(kind, asides = 0) {
    const what = kind === 'session' ? 'session' : 'conversation';
    const summary = 'Pick the questions worth keeping: each goes into the note with its answer, word for word, and a '
        + `link to its chat. The ${what} stays as it is, and you can edit the note afterwards.`;
    if (!asides) return summary;
    return `${summary} ${asides === 1 ? 'The question set aside starts' : `The ${asides} questions set aside start`
        } unticked.`;
}

/** How many of the questions go into the note, said again as they are picked. */
function keepCountText(chosen, total) {
    const n = chosen.toLocaleString('en-US');
    if (!chosen) return 'No question chosen yet: pick the ones worth keeping';
    if (chosen > KEEP_MOST) return `${n} of ${plural(total, 'question')} chosen: a note keeps up to ${KEEP_MOST} of them`;
    if (chosen === total) return total === 1 ? 'The question goes into the note' : `All ${plural(total, 'question')} go into the note`;
    return `${n} of ${plural(total, 'question')} ${chosen === 1 ? 'goes' : 'go'} into the note`;
}

/** The message once the note is saved, and how many chats could not be loaded (deleted meanwhile). */
function keptMessage(count, notebook, missing = 0) {
    return `Saved ${plural(count, 'question')} as a note in My Notes › ${notebook}`
        + (missing ? `; ${plural(missing, 'question')} could not be loaded` : '');
}

/** Whether a quick pick ticks a question: All every one, None none, Starred only the starred ones. */
function keepChoice(tool, starred) {
    return tool === 'all' || (tool === 'starred' && starred);
}

/** What stops "Save as note" with this many questions picked, in words; null when nothing does. */
function keepProblem(count) {
    if (!count) return 'Pick at least one question to keep';
    return count > KEEP_MOST ? `A note keeps up to ${KEEP_MOST} questions: pick fewer, or keep them in two notes` : null;
}

/** The quick picks over the questions: All, None and, when some are starred, Starred only. */
function keepToolsHtml(anyStarred) {
    return `<button type="button" class="btn btn-outline btn-sm" data-keep="all">All</button>
        <button type="button" class="btn btn-outline btn-sm" data-keep="none">None</button>${anyStarred ? `
        <button type="button" class="btn btn-outline btn-sm" data-keep="starred">Starred only</button>` : ''}`;
}

/**
 * The questions of a conversation to pick from (its outline's items), numbered as in Read on one page, each ticked to
 * begin with but the ones set aside (detours), the starred ones marked, and a chapter's name over the question it
 * starts at.
 */
function keepListHtml(items) {
    return items.map(item => {
        const n = Number(item.position);
        const starred = Boolean(item.starredAt);
        const chapter = item.chapter
            ? `<li class="keep-chapter"><span class="sr-only">Chapter: </span>${escapeHtml(item.chapter)}</li>` : '';
        const aside = Boolean(item.setAsideAt);
        return `${chapter}<li><label class="keep-item${aside ? ' keep-aside' : ''}"><input type="checkbox" name="keep"
            value="${Number(item.id)}" data-pos="${n}"${starred ? ' data-starred' : ''}${aside ? ' data-aside' : ' checked'
            }><span class="thread-n">${n}</span><span class="related-star">${starred ? ICONS.star : ''}</span><span
            class="thread-q">${escapeHtml(item.prompt)}</span>${starred ? '<span class="sr-only">, starred</span>' : ''}${
            aside ? '<span class="sr-only">, set aside</span>' : ''}</label></li>`;
    }).join('');
}

/**
 * The note "Save as note" makes of a conversation's questions (full chats in order, each with its {@code position}):
 * a line on where they come from, then each question under its first line, with its place, its day, its AI tool and
 * a link to its chat, in full when it says more than that line, and its answer word for word (a code block it leaves
 * open closed, so it can't swallow the questions after it). Days in the person's time zone (or the one given).
 */
function conversationNoteText(items, { title, kind, total, on = new Date(), timeZone = undefined }) {
    const what = kind === 'session' ? 'session' : 'conversation';
    const count = total === 1 ? 'The question' : items.length === total ? `All ${plural(total, 'question')}`
        : `${items.length.toLocaleString('en-US')} of ${plural(total, 'question')}`;
    const blocks = [`${count} of the ${what} “${mdText(title)}”, kept on ${noteDay(on, timeZone)}.`];
    for (const chat of items) {
        const question = String(chat.prompt ?? '').trim();
        const headline = cutAtWord(question.split(/\r?\n/).map(line => line.trim()).find(Boolean) ?? '', 80)
            || 'Untitled question';
        const where = [`Question ${Number(chat.position).toLocaleString('en-US')} of ${total.toLocaleString('en-US')}`,
            noteDay(chat.createdAt, timeZone), toolName(chat.source), `[Open the chat](${chatLink(chat.id)})`];
        blocks.push(`## ${mdText(headline)}`, where.filter(Boolean).join(' · '));
        const answer = chat.response ? closeOpenFence(chat.response) : '*No answer saved*';
        if (question && question !== headline) blocks.push('**Question**', closeOpenFence(chat.prompt), '**Answer**');
        blocks.push(answer);
    }
    return `${blocks.join('\n\n')}\n`;
}

/**
 * "Save as note" in Read on one page: the questions of the conversation, every one ticked to begin with (All, None or
 * Starred only in one go), and where the note goes. The chosen chats are fetched in full and made into one note in the
 * conversation's workspace, and the new note opens. {@code back}: to the page, at the question being read.
 */
function openKeepForm({ outline, part, back }) {
    const named = readerTitle(part, outline.items[0]?.prompt);
    const ws = input(part.workspace, { disabled: 'disabled' });
    const { field: notebook, datalist } = notebookField('General', ws);
    const title = input(named, { maxlength: 500 });
    const tags = input('', { placeholder: 'comma separated' });
    const grid = document.createElement('div');
    grid.className = 'form-grid four';
    grid.append(formRow('Workspace', ws), formRow('Notebook', notebook), formRow('Title', title), formRow('Tags', tags));
    const what = document.createElement('p');
    what.className = 'save-search-what'; // the same band as the other "Save as note" dialogs: what goes in, in words
    what.textContent = keepSummary(part.kind, outline.items.filter(item => item.setAsideAt).length);
    const pick = fragment(`<fieldset class="keep-pick">
            <legend>Questions to keep</legend>
            <div class="keep-tools">${keepToolsHtml(outline.items.some(item => item.starredAt))}</div>
            <p class="keep-count" role="status"></p>
            <ol class="keep-list">${keepListHtml(outline.items)}</ol>${outline.total > outline.items.length ? `
            <p class="keep-more muted">The first ${plural(outline.items.length, 'question')} are listed.</p>` : ''}
        </fieldset>`).firstElementChild;
    const boxes = [...pick.querySelectorAll('input[name="keep"]')];
    const count = pick.querySelector('.keep-count');
    const error = errorSpan();
    const recount = () => {
        error.textContent = ''; // what stopped Save may no longer hold
        count.textContent = keepCountText(boxes.filter(box => box.checked).length, outline.total);
    };
    pick.querySelector('.keep-tools').addEventListener('click', e => {
        const tool = e.target.closest('[data-keep]')?.dataset.keep;
        if (!tool) return;
        boxes.forEach(box => { box.checked = keepChoice(tool, box.hasAttribute('data-starred')); });
        recount();
    });
    pick.addEventListener('change', recount);
    recount();
    let saveButton;
    const save = async () => {
        if (saveButton.disabled) return; // saving already: Enter again in Title or Tags makes no second note
        error.textContent = '';
        const ids = boxes.filter(box => box.checked).map(box => Number(box.value));
        const problem = keepProblem(ids.length);
        if (problem) {
            error.textContent = problem;
            return;
        }
        saveButton.disabled = true;
        const progress = (done, all) => {
            if (all > 50) saveButton.textContent = `Gathering… ${done.toLocaleString('en-US')} of ${all.toLocaleString('en-US')}`;
        };
        try {
            const { items, missing } = await fetchInFull(ids, id => api.getPrompt(id), progress);
            if (!items.length) throw new Error('Nothing could be loaded: the chats may have been deleted');
            const positions = new Map(outline.items.map(item => [item.id, item.position]));
            const models = [...new Set(items.map(chat => chat.model).filter(Boolean))];
            const note = await api.createNote({ workspace: part.workspace, notebook: notebook.value, title: title.value,
                tags: parseTags(tags.value), model: models.length === 1 ? models[0] : null,
                content: conversationNoteText(items.map(chat => ({ ...chat, position: positions.get(chat.id) })),
                    { title: named, kind: part.kind, total: outline.total }),
                source: 'from-conversation' });
            toast(keptMessage(items.length, note.notebook, missing));
            await refreshAll();
            openNote(note.id, { focusTitle: true });
        } catch (e) {
            error.textContent = e.message;
            saveButton.disabled = false;
            saveButton.textContent = 'Save as note';
        }
    };
    saveButton = button('Save as note', 'btn btn-primary', save);
    for (const field of [title, tags]) {
        field.addEventListener('keydown', e => {
            if (e.key === 'Enter' && !e.isComposing) {
                e.preventDefault();
                save();
            }
        });
    }
    openModal({
        title: part.kind === 'session' ? 'Save this session as a note' : 'Save this conversation as a note',
        body: [what, pick, grid, datalist],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal(back)), saveButton],
        form: true,
    });
    (boxes[0] ?? title).focus();
}

function totalHighlights() {
    return state.workspaces.reduce((n, w) => n + (w.highlightCount ?? 0), 0);
}

/** One more or one fewer highlight in a workspace: the sidebar counts it at once. */
function countHighlights(workspaceId, delta) {
    const ws = state.workspaces.find(w => w.id === workspaceId);
    if (ws) ws.highlightCount = Math.max(0, (ws.highlightCount ?? 0) + delta);
    renderSidebar();
}

/** Elements whose white space between children is layout, not text: a mark there would draw an empty line. */
const LAYOUT_PARENTS = new Set(['UL', 'OL', 'TABLE', 'THEAD', 'TBODY', 'TFOOT', 'TR', 'BLOCKQUOTE', 'DL']);

/**
 * The text nodes of a shown question or answer, in order, without the Copy buttons PromptBackup adds to code. A drawn
 * formula (span.math) comes as one piece, the element itself, in place of the letters of its MathML.
 */
function shownTextNodes(box) {
    const walker = document.createTreeWalker(box, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, {
        acceptNode: node => (node.nodeType === Node.ELEMENT_NODE
            ? (node.classList.contains('math') ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP)
            : node.parentElement?.closest('button, .math, .code-bar') ? NodeFilter.FILTER_REJECT
                : NodeFilter.FILTER_ACCEPT),
    });
    const nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    return nodes;
}

/**
 * The text of a shown question or answer as highlights count it, and where each piece starts in it: {node, start,
 * text, whole}. A formula counts as its TeX source (data-tex) and is {@code whole}: marked whole or not at all, never
 * split. The cells of a table row get a space between them (the page has none there), so a highlighted row reads
 * "1 200 ms", not "1200 ms".
 */
function shownParts(box) {
    const parts = [];
    let text = '';
    let lastCell = null;
    for (const node of shownTextNodes(box)) {
        const whole = node.nodeType === Node.ELEMENT_NODE;
        const piece = whole ? node.dataset.tex ?? '' : node.nodeValue;
        const cell = (whole ? node : node.parentElement).closest('td, th');
        if (cell && lastCell && cell !== lastCell && cell.parentElement === lastCell.parentElement
            && text && !/\s$/.test(text)) {
            text += ' ';
        }
        parts.push({ node, start: text.length, text: piece, whole });
        text += piece;
        lastCell = cell;
    }
    return { parts, text };
}

function shownText(box) {
    return shownParts(box).text;
}

/**
 * Where the point (node, offset) of a selection falls in the shown text of box. A point inside a formula falls before
 * it when it is where the selection starts ({@code edge} 'start'), after it when it is where it ends.
 */
function textOffset(box, node, offset, edge = 'end') {
    const formula = (node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement)?.closest('.math');
    const range = document.createRange();
    range.setStart(box, 0);
    range.setEnd(node, offset);
    let n = 0;
    for (const { node: t, start, text } of shownParts(box).parts) {
        if (formula && t === formula) return edge === 'start' ? start : start + text.length;
        if (t === node) return start + offset;
        if (!range.intersectsNode(t)) break;
        n = start + text.length;
    }
    return n;
}

/**
 * Wraps the shown text [start, end) of box in marks from make(first), one per text node it touches; a formula it
 * touches goes into a mark whole.
 */
function markText(box, start, end, make) {
    const marks = [];
    for (const { node: t, start: at, text, whole } of shownParts(box).parts) {
        if (at >= end) break;
        const length = text.length;
        const from = Math.max(start - at, 0);
        const to = Math.min(end - at, length);
        if (from >= to) continue;
        if (whole) {
            const mark = make(marks.length === 0);
            t.replaceWith(mark);
            mark.append(t);
            marks.push(mark);
            continue;
        }
        const parent = t.parentElement;
        if (!t.nodeValue.slice(from, to).trim() && (parent === box || LAYOUT_PARENTS.has(parent?.tagName))) continue;
        let node = t;
        if (to < length) node.splitText(to);
        if (from > 0) node = node.splitText(from);
        const mark = make(marks.length === 0);
        node.replaceWith(mark);
        mark.append(node);
        marks.push(mark);
    }
    return marks;
}

/** A formula as copied text: its TeX between $ signs ($$ for a display formula), as AI tools and Markdown editors read it. */
function texForCopy(tex, display) {
    return display ? `$$${tex}$$` : `$${tex}$`;
}

/**
 * Copying a selection that holds drawn formulas: each one comes out as its TeX (texForCopy), not as the browser's text
 * of MathML (a letter per line); a formula the selection starts or ends inside is copied whole. The HTML copy keeps the
 * MathML, for editors that read it.
 */
function copyWithTex(event) {
    const sel = window.getSelection();
    if (!sel || sel.isCollapsed || !sel.rangeCount || !event.clipboardData) return;
    const range = sel.getRangeAt(0).cloneRange();
    const formulaOf = node => (node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement)?.closest('.math');
    const first = formulaOf(range.startContainer);
    const last = formulaOf(range.endContainer);
    if (first) range.setStartBefore(first);
    if (last) range.setEndAfter(last);
    const fragment = range.cloneContents();
    const formulas = fragment.querySelectorAll('.math');
    const bars = fragment.querySelectorAll('.code-bar');
    if (!formulas.length && !bars.length) return;
    const html = document.createElement('div');
    html.append(range.cloneContents());
    // a code block's bar (its language, Copy and Save) is not part of the words selected
    for (const bar of [...bars, ...html.querySelectorAll('.code-bar')]) bar.remove();
    for (const f of formulas) {
        const display = f.classList.contains('math-block');
        const text = texForCopy(f.dataset.tex ?? '', display);
        if (display) { // on a line of its own
            const line = document.createElement('div');
            line.textContent = text;
            f.replaceWith(line);
        } else {
            f.replaceWith(text);
        }
    }
    // the text as the browser copies it, with the line breaks of its blocks: laid out off screen for a moment
    const holder = document.createElement('div');
    holder.style.cssText = 'position: fixed; left: -99999px; top: 0;';
    holder.append(fragment);
    document.body.append(holder);
    const text = holder.innerText;
    holder.remove();
    event.clipboardData.setData('text/plain', text);
    event.clipboardData.setData('text/html', html.innerHTML);
    event.preventDefault();
}

/**
 * What a screen reader says about a highlight besides its words: what it is (and that it no longer holds), its note,
 * what Enter does.
 */
function describeMark(mark, note, kind = null, outdated = false) {
    const ended = outdated ? outdatedWords(kind) : null;
    const name = `${kindName(kind)}${ended ? `, ${ended.label.toLowerCase()}` : ''}`;
    const others = [...HIGHLIGHT_KINDS.filter(k => k !== kind).map(k => KIND_WORDS[k].one),
        ...kind ? ['plain highlight'] : []].map(what => `${/^[aeiou]/.test(what) ? 'an' : 'a'} ${what}`);
    mark.setAttribute('aria-description', note ? `${name}${ended ? ',' : ''} with a note: ${cutAtWord(note, 160)}`
        : `${name}. Press Enter to add a note, mark it as ${wordList(others, 'or')}, or remove it.`);
}

/**
 * Marks a shown question or answer's highlights: one <mark class="hl"> per piece of text, the first of each a button
 * (Enter opens its note). Longer ones first, so a highlight inside another lies on top and can be clicked.
 */
function paintHighlights(box, highlights) {
    const ranges = highlightRanges(shownText(box), highlights);
    for (const r of [...ranges].sort((a, b) => (b.end - b.start) - (a.end - a.start))) {
        markText(box, r.start, r.end, first => {
            const mark = document.createElement('mark');
            mark.className = `hl${r.kind ? ` kind-${r.kind}` : ''}${r.note ? ' has-note' : ''}`;
            if (r.outdated) mark.classList.add('outdated');
            mark.dataset.hl = r.id;
            if (first) {
                mark.tabIndex = 0;
                mark.setAttribute('role', 'button');
                mark.setAttribute('aria-haspopup', 'dialog');
                mark.setAttribute('aria-expanded', 'false');
                describeMark(mark, r.note, r.kind, r.outdated);
            }
            return mark;
        });
    }
}

/** The open chat (set while one is on screen), the "Highlight" bar over a selection, and the open note. */
const hlUi = { chat: null, bar: null, pop: null, changed: false };

function firstMark(id) {
    return el.modalBody.querySelector(`mark.hl[data-hl="${Number(id)}"][tabindex]`);
}

function marksOf(id) {
    return [...el.modalBody.querySelectorAll(`mark.hl[data-hl="${Number(id)}"]`)];
}

/** The passage selected in the open chat's question or answer, ready to highlight; null when there is none. */
function selectedPassage(chat) {
    const sel = window.getSelection();
    if (!chat || chat.raw || !sel || sel.isCollapsed || !sel.rangeCount) return null;
    const range = sel.getRangeAt(0);
    const field = ['prompt', 'response'].find(f => chat.boxes[f].isConnected
        && chat.boxes[f].contains(range.startContainer) && chat.boxes[f].contains(range.endContainer));
    if (!field || !chat.entry[field]) return null;
    const box = chat.boxes[field];
    const anchor = highlightAnchor(shownText(box), textOffset(box, range.startContainer, range.startOffset, 'start'),
        textOffset(box, range.endContainer, range.endOffset, 'end'));
    return anchor && { field, anchor, rect: range.getBoundingClientRect() };
}

/** Puts a floating bar or note just above rect (below it when there is no room), inside the open popup. */
function placeNear(node, rect) {
    const area = el.modalBody.getBoundingClientRect();
    const width = node.offsetWidth;
    const height = node.offsetHeight;
    let top = rect.top - height - 8;
    if (top < area.top + 4) top = Math.min(rect.bottom + 8, area.bottom - height - 4);
    const left = Math.min(Math.max(rect.left + rect.width / 2 - width / 2, area.left + 4), area.right - width - 4);
    node.style.top = `${Math.round(top)}px`;
    node.style.left = `${Math.round(Math.max(left, 4))}px`;
}

function unionRect(nodes) {
    const rects = nodes.map(n => n.getBoundingClientRect());
    const top = Math.min(...rects.map(r => r.top));
    const bottom = Math.max(...rects.map(r => r.bottom));
    const left = Math.min(...rects.map(r => r.left));
    const right = Math.max(...rects.map(r => r.right));
    return { top, bottom, left, right, width: right - left, height: bottom - top };
}

/**
 * Offers "Highlight", "Add note" and "Ask about this" over text selected in the open chat, and over words of the
 * answer "Listen from here".
 */
function offerHighlight(chat) {
    closeHighlightBar();
    const found = hlUi.pop?.node.isConnected ? null : selectedPassage(chat);
    if (!found) return;
    const bar = document.createElement('div');
    bar.className = 'hl-bar';
    bar.setAttribute('role', 'toolbar');
    bar.setAttribute('aria-label', 'Selected text');
    bar.innerHTML = `<button type="button" class="hl-bar-btn" data-hl-add="mark" aria-keyshortcuts="H">${
        ICONS.highlight}<span>Highlight</span></button>`
        + '<button type="button" class="hl-bar-btn" data-hl-add="decision" aria-keyshortcuts="D">'
        + '<span class="hl-swatch kind-decision" aria-hidden="true"></span>Decision</button>'
        + '<button type="button" class="hl-bar-btn" data-hl-add="question" aria-keyshortcuts="O">'
        + '<span class="hl-swatch kind-question" aria-hidden="true"></span>Open question</button>'
        + '<button type="button" class="hl-bar-btn" data-hl-add="dead_end" aria-keyshortcuts="X">'
        + '<span class="hl-swatch kind-dead_end" aria-hidden="true"></span>Dead end</button>'
        + '<button type="button" class="hl-bar-btn" data-hl-add="note">Add note</button>'
        + '<button type="button" class="hl-bar-btn" data-ask aria-keyshortcuts="A">Ask about this</button>'
        + (found.field === 'response'
            ? '<button type="button" class="hl-bar-btn" data-listen-here>Listen from here</button>' : '');
    bar.addEventListener('mousedown', e => e.preventDefault()); // keeps the selection
    bar.addEventListener('click', e => {
        if (e.target.closest('[data-ask]')) return askAbout(chat, found);
        if (e.target.closest('[data-listen-here]')) { // by the keyboard (no clicks counted): to the player
            return startListening(chat, { from: found, focus: e.detail === 0 });
        }
        const choice = e.target.closest('[data-hl-add]')?.dataset.hlAdd;
        if (choice) addHighlight(chat, found, { note: choice === 'note', kind: HIGHLIGHT_KINDS.includes(choice) ? choice : null });
    });
    el.modalBody.append(bar);
    placeNear(bar, found.rect);
    hlUi.bar = bar;
}

function closeHighlightBar() {
    hlUi.bar?.remove();
    hlUi.bar = null;
}

/**
 * Highlights the selected passage, as a decision or an open question when {@code kind} says so; with {@code note}, its
 * note opens to write in.
 */
async function addHighlight(chat, found, { note = false, focus = false, kind = null } = {}) {
    closeHighlightBar();
    let made;
    try {
        made = await api.addHighlight(chat.entry.id, { field: found.field, ...found.anchor, kind });
    } catch (e) {
        return toast(e.message, 'error');
    }
    chat.highlights.push(made);
    hlUi.changed = true;
    countHighlights(chat.entry.workspaceId, 1);
    if (!chat.boxes[found.field].isConnected) return; // the chat was closed meanwhile
    window.getSelection()?.removeAllRanges();
    chat.repaint(found.field);
    el.modalBody.querySelector('.hl-tip')?.setAttribute('hidden', '');
    if (note) return openHighlightNote(chat, made.id);
    toast(kind ? kindChangedText(kind) : 'Highlighted');
    if (focus) firstMark(made.id)?.focus();
}

/** A highlight's note, next to it: write or change it, or remove the highlight. */
function openHighlightNote(chat, id) {
    closeHighlightNote();
    closeHighlightBar();
    const h = chat.highlights.find(x => x.id === id);
    const marks = marksOf(id);
    if (!h || !marks.length) return;
    const pop = document.createElement('div');
    pop.className = 'hl-pop';
    pop.setAttribute('role', 'dialog');
    pop.setAttribute('aria-label', kindName(h.kind));
    pop.innerHTML = `<fieldset class="hl-kinds"><legend class="hl-pop-label">Mark as</legend>${
        [['', 'Highlight'], ...HIGHLIGHT_KINDS.map(k => [k, KIND_WORDS[k].name])].map(([value, label]) =>
            `<label class="hl-kind-choice"><input type="radio" name="hl-kind" value="${value}"${
                (h.kind ?? '') === value ? ' checked' : ''}><span class="hl-swatch${value ? ` kind-${value}` : ''}"
                aria-hidden="true"></span>${label}</label>`).join('')}</fieldset>
        <label class="hl-kind-choice hl-ended-choice"${h.kind ? '' : ' hidden'}><input type="checkbox"
            name="hl-outdated"${h.outdatedAt ? ' checked' : ''}><span>${
            outdatedWords(h.kind)?.label ?? 'No longer holds'}</span></label>
        <label class="hl-pop-label" for="hl-note">Note</label>
        <textarea id="hl-note" rows="3" placeholder="Why it matters, when to use it…"></textarea>
        <div class="hl-pop-actions">
            <button type="button" class="btn btn-primary btn-sm" data-hl-do="save"
                aria-keyshortcuts="Control+Enter">Save note</button>
            <button type="button" class="btn btn-outline btn-sm" data-hl-do="remove">Remove highlight</button>
            <button type="button" class="text-btn" data-hl-do="close">Close</button>
        </div>`;
    const area = pop.querySelector('textarea');
    area.value = h.note ?? '';
    pop.addEventListener('click', e => {
        const act = e.target.closest('[data-hl-do]')?.dataset.hlDo;
        if (act === 'save') saveHighlightNote(chat, h, area.value);
        if (act === 'remove') removeHighlight(chat, h);
        if (act === 'close') closeHighlightNote({ focusMark: true });
    });
    pop.addEventListener('change', e => {
        if (e.target.name === 'hl-kind') setHighlightKind(chat, h, e.target.value || null);
        if (e.target.name === 'hl-outdated') setHighlightOutdated(chat, h, e.target.checked);
    });
    area.addEventListener('keydown', e => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
            e.preventDefault();
            saveHighlightNote(chat, h, area.value);
        }
    });
    el.modalBody.append(pop);
    marks[0].setAttribute('aria-expanded', 'true');
    hlUi.pop = { node: pop, id, area, original: area.value };
    placeNear(pop, unionRect(marks));
    area.focus();
}

/** Closes the open note without saving; with {@code focusMark}, the keyboard goes back to its highlight. */
function closeHighlightNote({ focusMark = false } = {}) {
    const pop = hlUi.pop;
    if (!pop) return;
    hlUi.pop = null;
    pop.node.remove();
    const mark = firstMark(pop.id);
    mark?.setAttribute('aria-expanded', 'false');
    if (focusMark) mark?.focus();
}

async function saveHighlightNote(chat, h, value) {
    let saved;
    try {
        saved = await api.updateHighlight(h.id, { note: value });
    } catch (e) {
        return toast(e.message, 'error');
    }
    Object.assign(h, saved);
    hlUi.changed = true;
    marksOf(h.id).forEach(m => m.classList.toggle('has-note', Boolean(saved.note)));
    const mark = firstMark(h.id);
    if (mark) describeMark(mark, saved.note, saved.kind, Boolean(saved.outdatedAt));
    closeHighlightNote({ focusMark: true });
    toast(saved.note ? 'Note saved' : 'Note removed');
}

/**
 * Marks an open chat's highlight as a decision or an open question, or makes it plain again (null): saved at once,
 * painted at once; its note, and a note being written, stay.
 */
async function setHighlightKind(chat, h, kind) {
    let saved;
    try {
        saved = await api.changeHighlightKind(h.id, kind);
    } catch (e) {
        const still = hlUi.pop?.node.querySelector(`input[name="hl-kind"][value="${h.kind ?? ''}"]`);
        if (still) still.checked = true; // as it still is
        return toast(e.message, 'error');
    }
    h.kind = saved.kind;
    h.outdatedAt = saved.outdatedAt;
    h.updatedAt = saved.updatedAt;
    hlUi.changed = true;
    marksOf(h.id).forEach(m => {
        HIGHLIGHT_KINDS.forEach(k => m.classList.toggle(`kind-${k}`, saved.kind === k));
        m.classList.toggle('outdated', Boolean(saved.outdatedAt));
    });
    const mark = firstMark(h.id);
    if (mark) describeMark(mark, saved.note, saved.kind, Boolean(saved.outdatedAt));
    hlUi.pop?.node.setAttribute('aria-label', kindName(saved.kind));
    syncEndedChoice(saved);
    toast(kindChangedText(saved.kind));
}

/** The open highlight's "Answered" or "No longer holds" box, as the mark now is (none for a plain highlight). */
function syncEndedChoice(saved) {
    const choice = hlUi.pop?.node.querySelector('.hl-ended-choice');
    if (!choice) return;
    choice.hidden = !saved.kind;
    choice.querySelector('input').checked = Boolean(saved.outdatedAt);
    choice.querySelector('span').textContent = outdatedWords(saved.kind)?.label ?? 'No longer holds';
}

/**
 * Says an open chat's decision, open question or dead end no longer holds, or holds again: saved at once, painted
 * at once; the mark and its note stay.
 */
async function setHighlightOutdated(chat, h, outdated) {
    let saved;
    try {
        saved = await api.markHighlightOutdated(h.id, outdated);
    } catch (e) {
        const box = hlUi.pop?.node.querySelector('input[name="hl-outdated"]');
        if (box) box.checked = Boolean(h.outdatedAt); // as it still is
        return toast(e.message, 'error');
    }
    h.outdatedAt = saved.outdatedAt;
    h.updatedAt = saved.updatedAt;
    hlUi.changed = true;
    marksOf(h.id).forEach(m => m.classList.toggle('outdated', Boolean(saved.outdatedAt)));
    const mark = firstMark(h.id);
    if (mark) describeMark(mark, saved.note, saved.kind, Boolean(saved.outdatedAt));
    toast(outdatedText(saved.kind, Boolean(saved.outdatedAt)));
}

/** Removes a highlight from the open chat; one with a note asks first. */
async function removeHighlight(chat, h) {
    if (h.note && !await confirmDialog('Remove this highlight and its note?', 'Remove')) return;
    try {
        await api.removeHighlight(h.id);
    } catch (e) {
        if (e.status !== 404) return toast(e.message, 'error'); // 404: already gone
    }
    chat.highlights = chat.highlights.filter(x => x.id !== h.id);
    hlUi.changed = true;
    countHighlights(chat.entry.workspaceId, -1);
    closeHighlightNote();
    if (chat.boxes[h.field].isConnected) chat.repaint(h.field);
    el.modalTitle.tabIndex = -1; // the highlight is gone: keep keyboard users in the dialog
    el.modalTitle.focus({ preventScroll: true });
    toast('Highlight removed');
}

/** Scrolls the open chat to a highlight, gives it the keyboard focus and marks it for a moment. */
function revealHighlight(id) {
    const marks = marksOf(id);
    if (!marks.length) {
        toast('This passage is no longer in the chat: it was changed after you highlighted it');
        return;
    }
    marks[0].scrollIntoView({ block: 'center' });
    firstMark(id)?.focus({ preventScroll: true });
    marks.forEach(m => m.classList.add('hl-target'));
    setTimeout(() => marks.forEach(m => m.classList.remove('hl-target')), 2500);
}

/**
 * The shown text [start, end) of box as a DOM range; a formula it touches is taken whole. Null when it is not there.
 */
function shownRange(box, start, end) {
    const range = document.createRange();
    let started = false;
    for (const { node, start: at, text, whole } of shownParts(box).parts) {
        const stop = at + text.length;
        if (!started && start < stop) {
            if (whole) range.setStartBefore(node);
            else range.setStart(node, Math.max(0, start - at));
            started = true;
        }
        if (started && end <= stop) {
            if (whole) range.setEndAfter(node);
            else range.setEnd(node, Math.max(0, end - at));
            return range;
        }
    }
    return null;
}

/**
 * Back from "Ask about this" (or after its copy): the passage selected again and scrolled into view, with the bar over
 * it once the scroll is drawn (a scroll closes the bar). Nothing when the chat was changed and the passage is gone.
 */
function revealPassage(chat, { field, anchor }) {
    const box = chat.boxes[field];
    if (!box?.isConnected || chat.raw) return;
    const at = findHighlight(shownText(box), anchor);
    const range = at && shownRange(box, at.start, at.end);
    if (!range) return;
    const selection = window.getSelection();
    selection.removeAllRanges();
    selection.addRange(range);
    const start = range.startContainer;
    (start.nodeType === Node.ELEMENT_NODE ? start : start.parentElement).scrollIntoView({ block: 'center' });
    requestAnimationFrame(() => requestAnimationFrame(() => offerHighlight(chat)));
}

/** The speeds an answer can be read aloud at. */
const LISTEN_RATES = [0.75, 1, 1.25, 1.5, 1.75, 2];
/** About how many words a voice says in a minute at speed 1: what the time left is counted with. */
const LISTEN_WPM = 170;
const LISTEN_KEY = 'pb.listen';
const LISTEN_TITLE = 'Read the answer aloud with a voice on this PC: the words never leave it (K)';
const LISTEN_VOICE_TITLE = 'The voices on this PC. Online voices are left out: they would send the words away.';
/** A sentence never ends at a title or at "e.g.": "Dr. Smith" is read as one. */
const NOT_AN_END = /(?:^|[\s(])(?:Mr|Mrs|Ms|Dr|Prof|Sr|Jr|St|vs|e\.g|i\.e|cf)\.$/i;
/** The parts of an answer read as one run of sentences; a table row is one, its cells read with commas between. */
const READ_BLOCKS = 'p, li, h1, h2, h3, h4, h5, h6, tr, dt, dd, blockquote, figcaption, summary, caption';

/**
 * The sentences of text, as {start, end} without the spaces around them, to read aloud one at a time. A piece with
 * no letter or digit (a dash, dots) is no sentence. Without Intl.Segmenter, a stop, ! or ? ends one.
 */
function sentenceSpans(text, locale = LOCALE, segmenter = globalThis.Intl?.Segmenter) {
    const source = String(text ?? '');
    const pieces = segmenter
        ? [...new segmenter(locale, { granularity: 'sentence' }).segment(source)]
            .map(s => ({ start: s.index, end: s.index + s.segment.length }))
        : [...source.matchAll(/[^.!?。！？]*(?:[.!?。！？]+|$)/gu)].filter(m => m[0])
            .map(m => ({ start: m.index, end: m.index + m[0].length }));
    const spans = [];
    for (const piece of pieces) {
        const words = source.slice(piece.start, piece.end);
        const lead = words.search(/\S/);
        if (lead < 0) continue;
        const span = { start: piece.start + lead, end: piece.start + words.trimEnd().length };
        const last = spans.at(-1);
        if (last && NOT_AN_END.test(source.slice(last.start, last.end))) last.end = span.end;
        else spans.push(span);
    }
    return spans.filter(s => /[\p{L}\p{N}]/u.test(source.slice(s.start, s.end)));
}

/**
 * The sentences of a run of pieces of text ({text, code, hard}), each {start, end, text} with the page's spaces read
 * as one: a stop inside code words (`.DLT`, `app.js`) ends none, nor does a line break of the text (the page shows a
 * space there); a break of its own ({@code hard}: a <br>) does.
 */
function runSentences(pieces, locale = LOCALE) {
    const text = pieces.map(p => p.text).join('');
    const cut = pieces.map(p => (p.hard ? p.text
        : (p.code ? p.text.replace(/[.!?。！？]/g, '_') : p.text).replace(/\s/g, ' '))).join('');
    return sentenceSpans(cut, locale)
        .map(({ start, end }) => ({ start, end,
            text: text.slice(start, end).replace(/\s+/g, ' ').replace(/ ([,.;:!?])(?=\s|$)/g, '$1').trim() }));
}

/** A formula as it is read aloud: a plain one (x = 5, n, O(n)) as written, any other as "a formula". */
function spokenTex(tex) {
    const plain = String(tex ?? '').trim();
    if (!plain) return '';
    return /^[\p{L}\p{N}\s+\-=<>(),./*'!|:]+$/u.test(plain) ? plain : 'a formula';
}

/** What is said for a code block, instead of reading it out: "Code in Python, 12 lines." */
function codeCue(language, lines) {
    const named = language && language !== 'text' ? ` in ${languageName(language)}` : '';
    return `Code${named}, ${plural(lines, 'line')}.`;
}

/** The voices on this PC: an online voice would send the words it reads away, so it is never used. */
function localVoices(voices) {
    return voices.filter(v => v.localService);
}

/**
 * The voice to read with, from this PC's only: the one chosen before; else one in the browser's language (its region
 * first), the PC's own choice among them first; else the PC's own choice; else any; null when this PC has none.
 */
function pickVoice(voices, saved = '', lang = LOCALE) {
    const local = localVoices(voices);
    const norm = l => String(l ?? '').replace('_', '-').toLowerCase();
    const want = norm(lang);
    const best = list => list.find(v => v.default) ?? list[0];
    return local.find(v => saved && v.voiceURI === saved)
        ?? best(local.filter(v => norm(v.lang) === want))
        ?? best(local.filter(v => norm(v.lang).split('-')[0] === want.split('-')[0]))
        ?? best(local) ?? null;
}

/** A voice as the Voice list shows it: "David (en-US)" for "Microsoft David - English (United States)". */
function voiceLabel(voice) {
    const name = String(voice?.name ?? '').replace(/^Microsoft\s+/, '').split(' - ')[0].trim();
    return `${name || 'Voice'} (${String(voice?.lang ?? '').replace('_', '-')})`;
}

/** Why nothing can be read aloud here (no voice at all, or online ones only), and what to do. */
function noVoiceText(voices) {
    const why = voices.length ? 'This browser has only online voices, and they would send the words away.'
        : 'There is no voice on this PC to read with.';
    return `${why} On Windows, add one in Settings › Time & language › Speech.`;
}

/** How long the rest takes to hear at this speed: "about 5 min left", "less than a minute left"; '' if nothing is. */
function listenLeft(words, rate = 1) {
    if (!(words > 0)) return '';
    const exact = words / (LISTEN_WPM * rate);
    if (exact < 1) return 'less than a minute left';
    const minutes = Math.round(exact);
    if (minutes < 60) return `about ${minutes} min left`;
    const rest = minutes % 60;
    return `about ${Math.floor(minutes / 60)} h${rest ? ` ${rest} min` : ''} left`;
}

/**
 * What the player shows: its main button's word, where it is ("12 of 140 · about 5 min left") and its two ends. Over a
 * conversation read on one page ({@code question}: {n, total, what}), the question it is at, and its ends are the
 * conversation's: the player steps a question back or on.
 */
function listenView({ playing = false, done = false, at = 0, total = 0, wordsLeft = 0, rate = 1, question = null }) {
    const place = `${at + 1} of ${total}`;
    const left = listenLeft(wordsLeft, rate);
    const play = done ? 'Play again' : playing ? 'Pause' : 'Resume';
    if (question) {
        return {
            play,
            status: done ? `Finished: the end of the ${question.what}`
                : `Question ${question.n} of ${question.total} · sentence ${place}`,
            valuetext: `Question ${question.n}, sentence ${place}`,
            first: question.n <= 1,
            last: question.n >= question.total,
        };
    }
    return {
        play,
        status: done ? 'Finished' : left ? `${place} · ${left}` : place,
        valuetext: `Sentence ${place}`,
        first: at <= 0,
        last: at >= total - 1,
    };
}

/**
 * Where listening to each answer stopped, {id: {at, total, t}}, with this answer's place now: back at the start or
 * heard to the end leaves nothing to carry on from. Only the newest {@code cap} are kept; the spots given stay as they
 * are.
 */
function keepSpot(spots, id, at, total, now = Date.now(), cap = 50) {
    const kept = { ...(spots ?? {}) };
    delete kept[id];
    if (at > 0 && at < total) kept[id] = { at, total, t: now };
    Object.keys(kept).sort((a, b) => kept[b].t - kept[a].t).slice(cap).forEach(key => delete kept[key]);
    return kept;
}

/** The sentence to carry on from in an answer of {@code total} sentences: 0 when there is none, or it is shorter. */
function spotAt(spots, id, total) {
    const spot = spots?.[id];
    return spot && spot.at > 0 && spot.at < total ? spot.at : 0;
}

/** The speed, the voice and the places kept in this browser; anything odd there reads as not set. */
function storedListen(storage = globalThis.localStorage) {
    const plain = { rate: 1, voice: '', spots: {} };
    try {
        const saved = JSON.parse(storage?.getItem(LISTEN_KEY) ?? 'null');
        if (!saved || typeof saved !== 'object') return plain;
        return {
            rate: LISTEN_RATES.includes(saved.rate) ? saved.rate : 1,
            voice: typeof saved.voice === 'string' ? saved.voice : '',
            spots: saved.spots && typeof saved.spots === 'object' && !Array.isArray(saved.spots) ? saved.spots : {},
        };
    } catch {
        return plain; // storage switched off, or not JSON
    }
}

function storeListen(prefs, storage = globalThis.localStorage) {
    try {
        storage?.setItem(LISTEN_KEY, JSON.stringify(prefs));
    } catch {
        // storage switched off: the speed and the place hold for this visit only
    }
}

/**
 * The player under the open chat: a sentence back, play or pause (K), a sentence on, where to read from, where it is,
 * the speed, the voice (this PC's only) and Stop. The ends are aria-disabled: a disabled button drops the focus. Over
 * a conversation read on one page ({@code question}), its ends step a question back or on.
 */
function listenBarHtml({ playing = true, done = false, at = 0, total = 0, wordsLeft = 0, rate = 1, voices = [],
    voice = '', question = null }) {
    const view = listenView({ playing, done, at, total, wordsLeft, rate, question });
    const step = question ? 'question' : 'sentence';
    const go = (delta, label, end) => `<button type="button" class="icon-btn listen-go" data-listen-go="${delta}"
        aria-label="${label}" title="${label}" aria-disabled="${end}">${
        delta < 0 ? ICONS.previous : ICONS.next}</button>`;
    return `<div class="listen-controls">${go(-1, `Previous ${step}`, view.first)}
        <button type="button" class="btn btn-primary btn-sm listen-play" data-listen-play aria-keyshortcuts="K">
            <span class="listen-play-icon">${playing && !done ? ICONS.pause : ICONS.play}</span>
            <span class="listen-play-label">${view.play}</span></button>
        ${go(1, `Next ${step}`, view.last)}</div>
        <input type="range" class="listen-seek" name="listen-seek" min="0" max="${Math.max(0, total - 1)}" value="${at}" step="1"
            aria-label="Where to read from" aria-valuetext="${view.valuetext}">
        <span class="listen-status">${escapeHtml(view.status)}</span>
        <select data-listen-rate name="listen-rate" aria-label="Speed">${LISTEN_RATES.map(r => `<option value="${r}"${
            r === rate ? ' selected' : ''}>${r}×</option>`).join('')}</select>
        <select data-listen-voice name="listen-voice" aria-label="Voice" title="${LISTEN_VOICE_TITLE}">${voices.map(v => `<option value="${
            escapeHtml(v.voiceURI)}"${v.voiceURI === voice ? ' selected' : ''}>${escapeHtml(voiceLabel(v))}</option>`)
            .join('')}</select>
        <button type="button" class="icon-btn listen-stop" data-listen-stop aria-label="Stop listening"
            title="Stop listening">×</button>`;
}

/** The DOM range of [start, end) of a run's text; a piece read for something else (a formula) is taken whole. */
function piecesRange(pieces, start, end) {
    const range = document.createRange();
    let started = false;
    let last = null;
    for (const piece of pieces) {
        if (!piece.node) continue; // the comma between two cells: not on the page
        const stop = piece.start + piece.text.length;
        if (!started && start < stop) {
            if (piece.whole) range.setStartBefore(piece.node);
            else range.setStart(piece.node, Math.max(0, start - piece.start));
            started = true;
        }
        if (started && end <= stop) {
            if (piece.whole) range.setEndAfter(piece.node);
            else range.setEnd(piece.node, Math.min(piece.text.length, Math.max(0, end - piece.start)));
            return range;
        }
        last = piece;
    }
    if (!started) return null;
    if (last.whole) range.setEndAfter(last.node);
    else range.setEnd(last.node, last.text.length);
    return range;
}

/**
 * What is read aloud of a shown answer, in order: its sentences, each {text, range, words}, the range marked while
 * it is read. A code block is named, not read out (codeCue); a formula is read when it is plain (spokenTex); the
 * cells of a table row are read as one run, with commas between them.
 */
function listenPlan(box, locale = LOCALE) {
    const plan = [];
    let run = null;
    const say = (text, range) => {
        const spoken = text.replace(/\s+/g, ' ').trim();
        if (spoken && range) plan.push({ text: spoken, range, words: spoken.split(' ').length });
    };
    const close = () => {
        if (!run) return;
        for (const { start, end, text } of runSentences(run.pieces, locale)) {
            say(text, piecesRange(run.pieces, start, end));
        }
        run = null;
    };
    const whole = (node, text) => {
        close();
        const range = document.createRange();
        range.selectNode(node);
        say(text, range);
    };
    const walker = document.createTreeWalker(box, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT, {
        acceptNode: node => (node.nodeType === Node.ELEMENT_NODE
            ? (node.matches('pre, .math, br') ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP)
            : node.parentElement?.closest('pre, .math, button') ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT),
    });
    while (walker.nextNode()) {
        const node = walker.currentNode;
        const isElement = node.nodeType === Node.ELEMENT_NODE;
        if (isElement && node.matches('pre')) {
            const code = node.querySelector('code') ?? node;
            const lines = code.textContent.replace(/\n$/, '').split('\n').length;
            whole(node, node.classList.contains('tex') ? spokenTex(code.textContent)
                : codeCue(codeLanguage(code.className.match(/language-(\S+)/)?.[1]), lines));
            continue;
        }
        if (isElement && node.classList.contains('math-block')) {
            whole(node, spokenTex(node.dataset.tex));
            continue;
        }
        if (isElement && node.matches('br')) { // a line of its own: the sentence ends there
            if (run) {
                run.pieces.push({ node: null, start: run.text.length, text: '\n', hard: true });
                run.text += '\n';
            }
            continue;
        }
        const element = isElement ? node : node.parentElement;
        const block = element.closest(READ_BLOCKS);
        const owner = block && box.contains(block) ? block : box;
        if (run?.owner !== owner) {
            close();
            run = { owner, pieces: [], text: '', cell: null };
        }
        const cell = element.closest('td, th');
        if (cell && run.cell && cell !== run.cell && run.text.trim()) {
            run.pieces.push({ node: null, start: run.text.length, text: ', ' });
            run.text += ', ';
        }
        run.cell = cell;
        const text = isElement ? ` ${spokenTex(node.dataset.tex)} ` : node.nodeValue;
        run.pieces.push({ node, start: run.text.length, text, whole: isElement,
            code: !isElement && Boolean(element.closest('code')) });
        run.text += text;
    }
    close();
    return plan;
}

/** Words from each sentence to the end: the time left is counted from them. */
function wordsLeftOf(plan) {
    const left = new Array(plan.length + 1).fill(0);
    for (let i = plan.length - 1; i >= 0; i--) left[i] = left[i + 1] + plan[i].words;
    return left;
}

/** The sentence holding the point (node, offset): the first one that does not end before it. */
function planIndexAt(plan, node, offset) {
    const at = plan.findIndex(s => s.range.comparePoint(node, offset) <= 0);
    return at < 0 ? 0 : at;
}

/**
 * What is read aloud of a question of a conversation on one page, in order, as the page shows it: the chapter that
 * starts there, "Question n." (with the name its user gave it: "Question n: name."), its words, then "Answer." and the
 * answer, and the line saying it goes on in its chat. An answer folded away is passed over (Questions only and Listen
 * read the questions alone), and so is a question set aside while it stays folded: a detour. Each part is a cue said
 * over a heading ({@code at}) or a box read ({@code read}).
 */
function readerListenParts({ n, chapter = '', questionName = '', folded = false, answer = true, aside = false,
    asideOpen = false, cut = false }) {
    if (aside && !asideOpen) return [];
    const parts = [];
    const said = words => `${words}${/[.!?…]$/u.test(words) ? '' : '.'}`; // one sentence, its own mark kept
    const chapterName = String(chapter ?? '').trim();
    if (chapterName) parts.push({ cue: said(`Chapter: ${chapterName}`), at: 'chapter' });
    const name = String(questionName ?? '').trim();
    parts.push({ cue: said(name ? `Question ${n}: ${name}` : `Question ${n}`), at: 'number' }, { read: 'question' });
    if (answer && !folded) parts.push({ cue: 'Answer.', at: 'answer' }, { read: 'answer' });
    if (cut && !folded) parts.push({ read: 'cut' });
    return parts;
}

/** Where each part of readerListenParts is on a question of the page: the heading a cue is said over, the box read. */
const READ_CUES = { chapter: '.read-chapter-row:not([hidden]) .read-chapter-name', number: '.read-n',
    answer: '.read-fold-name' };
const READ_BOXES = { question: '.read-prompt', answer: '.read-answer', cut: '.read-cut' };

/** The sentences read aloud of a question of a conversation on one page ({@code turn}: its article), as it shows. */
function turnPlan(turn, locale = LOCALE) {
    const fold = turn.querySelector('details.read-fold');
    const aside = turn.querySelector('details.read-aside-fold');
    const parts = readerListenParts({ n: Number(turn.dataset.pos),
        chapter: turn.querySelector(READ_CUES.chapter)?.textContent ?? '',
        questionName: turn.querySelector('.read-qname')?.textContent ?? '', folded: Boolean(fold && !fold.open),
        answer: Boolean(fold), aside: Boolean(aside), asideOpen: Boolean(aside?.open),
        cut: Boolean(turn.querySelector(READ_BOXES.cut)) });
    return parts.flatMap(part => {
        if (part.read) {
            const box = turn.querySelector(READ_BOXES[part.read]);
            return box ? listenPlan(box, locale) : [];
        }
        const node = turn.querySelector(READ_CUES[part.at]);
        if (!node) return [];
        const range = document.createRange();
        range.selectNodeContents(node);
        return [{ text: part.cue, range, words: part.cue.split(' ').length }];
    });
}

/** Where words selected in the answer start, as a point on the page, from their anchor; null when not found. */
function passageStart(chat, { field, anchor }) {
    const box = chat.boxes[field];
    const at = findHighlight(shownText(box), anchor);
    const range = at && shownRange(box, at.start, at.end);
    return range ? { node: range.startContainer, offset: range.startOffset } : null;
}

/**
 * What is being read aloud: the open chat's answer (chat), or a conversation on one page (reader: the page's side of
 * it, from openReader, with the question being read); its sentences, the one at, how (voice, speed) and the
 * utterance speaking.
 */
const listen = { chat: null, reader: null, plan: [], left: [], at: 0, playing: false, done: false, utter: null,
    voices: [], voice: null, rate: 1, shown: null };

/** The browser's voices; Chrome lists them a moment after the page loads (voiceschanged): a second at most. */
function voicesReady(synth) {
    const now = synth.getVoices();
    if (now.length) return Promise.resolve(now);
    return new Promise(resolve => {
        const done = () => {
            clearTimeout(timer);
            synth.removeEventListener('voiceschanged', done);
            resolve(synth.getVoices());
        };
        const timer = setTimeout(done, 1000);
        synth.addEventListener('voiceschanged', done);
    });
}

/**
 * Reads the open chat's answer aloud: from the words selected in it ({@code from}), else where listening to it
 * stopped last time, else from the top. Already reading it: from those words. {@code focus}: the keyboard goes to
 * Pause (it was on the bar over the words, gone now).
 */
async function startListening(chat, { from = null, focus = false } = {}) {
    closeHighlightBar();
    const synth = globalThis.speechSynthesis;
    const box = chat?.boxes.response;
    if (!synth || !box?.isConnected || chat.raw || !chat.entry.response) return;
    const start = from ? passageStart(chat, from) : null;
    if (from) window.getSelection()?.removeAllRanges(); // the sentence being read is marked instead
    if (listen.chat === chat) {
        if (start) speakFrom(planIndexAt(listen.plan, start.node, start.offset), true);
        if (focus) el.listenBar.querySelector('[data-listen-play]')?.focus();
        return;
    }
    const all = await voicesReady(synth);
    const voices = localVoices(all);
    if (!voices.length) return toast(noVoiceText(all), 'error');
    if (!box.isConnected || chat.raw) return; // closed, or shown Raw, meanwhile
    const plan = listenPlan(box);
    if (!plan.length) return toast('There are no words to read in this answer', 'error');
    stopListening();
    const prefs = storedListen();
    const at = start?.node.isConnected ? planIndexAt(plan, start.node, start.offset)
        : spotAt(prefs.spots, chat.entry.id, plan.length);
    Object.assign(listen, { chat, plan, left: wordsLeftOf(plan), at, voices, rate: prefs.rate, done: false,
        shown: null, voice: pickVoice(voices, prefs.voice) });
    el.listenBar.innerHTML = listenBarHtml({ at, total: plan.length, wordsLeft: listen.left[at], rate: listen.rate,
        voices, voice: listen.voice.voiceURI });
    el.listenBar.hidden = false;
    box.closest('.modal-body')?.querySelector('[data-listen]')?.setAttribute('aria-pressed', 'true');
    if (!start && at > 0) toast(`Carrying on where you stopped: sentence ${at + 1} of ${plan.length}`);
    if (focus) el.listenBar.querySelector('[data-listen-play]')?.focus();
    speakFrom(at, true);
}

/** K: the answer read aloud, from the words selected in it, else where it stopped; paused, and on again. */
function toggleListening(chat) {
    if (listen.chat === chat) return playOrPause();
    const found = selectedPassage(chat);
    return startListening(chat, { from: found?.field === 'response' ? found : null });
}

/** Reads from sentence i on; {@code bring} scrolls it into view (else the reading is followed while it shows). */
function speakFrom(i, bring = false) {
    const synth = globalThis.speechSynthesis;
    listen.utter = null; // the sentence cut off ends now: that end must not move the reading on
    synth.cancel();
    listen.at = Math.max(0, Math.min(i, listen.plan.length - 1));
    listen.playing = true;
    listen.done = false;
    keepListenSpot();
    const utter = new SpeechSynthesisUtterance(listen.plan[listen.at].text);
    utter.voice = listen.voice;
    utter.lang = listen.voice.lang;
    utter.rate = listen.rate;
    utter.onend = () => {
        if (listen.utter !== utter) return;
        if (listen.at + 1 < listen.plan.length) speakFrom(listen.at + 1);
        else if (listen.reader) listen.reader.next(); // on to the next question the page shows
        else finishListening();
    };
    utter.onerror = e => {
        if (listen.utter !== utter || e.error === 'interrupted' || e.error === 'canceled') return;
        pauseListening();
        toast(`Reading aloud stopped (${e.error}). Press K to try again.`, 'error');
    };
    listen.utter = utter; // held: Chrome forgets an utterance nobody holds, and its end never comes
    markListening(bring);
    synth.speak(utter);
}

/**
 * The player's main button and K: pause, carry on, or once finished play it again from the top (a conversation on
 * one page: from its first question).
 */
function playOrPause() {
    if (listen.playing) pauseListening();
    else if (listen.done && listen.reader) listen.reader.again();
    else speakFrom(listen.done ? 0 : listen.at, true);
}

function pauseListening() {
    listen.playing = false;
    listen.utter = null;
    globalThis.speechSynthesis?.cancel();
    keepListenSpot();
    syncListenBar();
}

function finishListening() {
    listen.playing = false;
    listen.done = true;
    listen.utter = null;
    keepListenSpot();
    globalThis.CSS?.highlights?.delete('listen');
    listen.shown = null;
    syncListenBar();
}

/** To sentence i: read from there while reading, else marked there to carry on from. */
function listenGo(i) {
    const at = Math.max(0, Math.min(i, listen.plan.length - 1));
    if (listen.playing) return speakFrom(at, true);
    listen.at = at;
    listen.done = false;
    keepListenSpot();
    markListening(true);
}

/** Stops reading aloud and puts the player away; where it was is kept for next time. */
function stopListening() {
    if (!listen.chat && !listen.reader) return;
    keepListenSpot();
    listen.utter = null;
    listen.playing = false;
    globalThis.speechSynthesis?.cancel();
    globalThis.CSS?.highlights?.delete('listen');
    listenOpener()?.setAttribute('aria-pressed', 'false');
    el.listenBar.hidden = true;
    el.listenBar.replaceChildren();
    Object.assign(listen, { chat: null, reader: null, plan: [], left: [], shown: null, done: false });
}

/** The Listen that put the player out: by the open answer, or on the page a conversation is read on. */
function listenOpener() {
    return listen.reader?.opener ?? listen.chat?.boxes.response.closest('.modal-body')?.querySelector('[data-listen]');
}

function keepListenSpot() {
    if (!listen.chat && !listen.reader) return;
    const prefs = storedListen();
    const key = listen.reader ? listen.reader.key : listen.chat.entry.id;
    prefs.spots = keepSpot(prefs.spots, key, listen.done ? listen.plan.length : listen.at, listen.plan.length);
    storeListen(prefs);
}

/**
 * Reads a conversation on one page aloud ({@code source}: the page's side of it, from openReader): from the words
 * selected on it ({@code point}: where they start, in question {@code pos}), else from question {@code pos}, where
 * listening to it stopped last time or its start. A question with nothing shown to read is passed over.
 */
async function startReaderListening(source, pos, { point = null } = {}) {
    const synth = globalThis.speechSynthesis;
    if (!synth) return;
    const all = await voicesReady(synth);
    const voices = localVoices(all);
    if (!voices.length) return toast(noVoiceText(all), 'error');
    const found = await source.readable(pos);
    if (!source.opener.isConnected) return; // the page went away meanwhile
    if (!found) return toast(`There are no words to read from question ${pos} on`, 'error');
    stopListening();
    const prefs = storedListen();
    const at = point?.node.isConnected && found.pos === pos ? planIndexAt(found.plan, point.node, point.offset)
        : spotAt(prefs.spots, found.key, found.plan.length);
    Object.assign(listen, { reader: source, plan: found.plan, left: wordsLeftOf(found.plan), at, voices,
        rate: prefs.rate, done: false, shown: null, voice: pickVoice(voices, prefs.voice) });
    Object.assign(source, { pos: found.pos, key: found.key });
    el.listenBar.innerHTML = listenBarHtml({ at, total: found.plan.length, rate: listen.rate, voices,
        voice: listen.voice.voiceURI, question: source.question() });
    el.listenBar.hidden = false;
    source.opener.setAttribute('aria-pressed', 'true');
    if (!point && at > 0) {
        toast(`Carrying on where you stopped: question ${found.pos}, sentence ${at + 1} of ${found.plan.length}`);
    }
    speakFrom(at, true);
}

/**
 * The reading of a conversation on one page goes on at another question ({@code found}: from the page's readable),
 * from its start: read at once while playing ({@code speak}), else marked there to carry on from.
 */
function listenToQuestion(found, { bring = false, speak = true } = {}) {
    const source = listen.reader;
    const prefs = storedListen();
    prefs.spots = keepSpot(prefs.spots, source.key, 0, 0); // the question left: nothing to carry on from in it
    storeListen(prefs);
    Object.assign(source, { pos: found.pos, key: found.key });
    Object.assign(listen, { plan: found.plan, left: wordsLeftOf(found.plan), at: 0, done: false });
    if (speak) return speakFrom(0, bring);
    markListening(bring);
}

/** Whether a range shows where it is read: the open answer's own scrolling box (or the page's) and the popup's. */
function inView(range) {
    const rect = range.getBoundingClientRect();
    if (!rect.width && !rect.height) return false;
    return [listen.chat?.boxes.response ?? listen.reader?.area, el.modalBody].every(box => {
        if (!box) return true;
        const area = box.getBoundingClientRect();
        return rect.bottom > area.top && rect.top < area.bottom;
    });
}

/**
 * The element a range starts in, to scroll to: the one its words are in, or the node it starts with (a code block read
 * whole), or the one its start is inside of when that is words (a cue said over a heading: the heading).
 */
function rangeElement({ startContainer: node, startOffset: offset }) {
    const TEXT = 3; // Node.TEXT_NODE
    const start = node.nodeType === TEXT ? node : node.childNodes[offset] ?? node;
    return start.nodeType === TEXT ? start.parentElement : start;
}

/** Marks the sentence being read; brings it into view when asked, or while the one before showed (followed). */
function markListening(bring = false) {
    const sentence = listen.plan[listen.at];
    const followed = listen.shown ? inView(listen.shown.range) : true;
    if (globalThis.CSS?.highlights && globalThis.Highlight) CSS.highlights.set('listen', new Highlight(sentence.range));
    if ((bring || followed) && !inView(sentence.range)) {
        const target = rangeElement(sentence.range);
        const still = globalThis.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
        target.scrollIntoView({ block: 'center', behavior: still ? 'auto' : 'smooth' });
    }
    listen.shown = sentence;
    syncListenBar();
}

function syncListenBar() {
    const bar = el.listenBar;
    if (bar.hidden || (!listen.chat && !listen.reader)) return;
    const view = listenView({ playing: listen.playing, done: listen.done, at: listen.at, total: listen.plan.length,
        wordsLeft: listen.left[listen.at] ?? 0, rate: listen.rate, question: listen.reader?.question() ?? null });
    bar.querySelector('.listen-play-icon').innerHTML = listen.playing ? ICONS.pause : ICONS.play;
    bar.querySelector('.listen-play-label').textContent = view.play;
    bar.querySelector('.listen-status').textContent = view.status;
    const seek = bar.querySelector('.listen-seek');
    seek.max = String(Math.max(0, listen.plan.length - 1));
    seek.value = String(listen.at);
    seek.setAttribute('aria-valuetext', view.valuetext);
    bar.querySelector('[data-listen-go="-1"]').setAttribute('aria-disabled', String(view.first));
    bar.querySelector('[data-listen-go="1"]').setAttribute('aria-disabled', String(view.last));
}

/** The answer was drawn again (a highlight added or taken off): the reading goes on over the new text. */
function relisten() {
    const box = listen.chat?.boxes.response;
    const plan = box?.isConnected ? listenPlan(box) : [];
    if (!plan.length) return stopListening();
    const at = Math.min(listen.at, plan.length - 1);
    Object.assign(listen, { plan, left: wordsLeftOf(plan), at, shown: plan[at] });
    if (listen.done) return syncListenBar();
    markListening(false);
}

/** The player's buttons, its slider and its two lists. */
function wireListenBar() {
    el.listenBar.addEventListener('click', e => {
        if (e.target.closest('[data-listen-play]')) return playOrPause();
        const go = e.target.closest('[data-listen-go]');
        if (go && go.getAttribute('aria-disabled') !== 'true') {
            return listen.reader ? listen.reader.step(Number(go.dataset.listenGo))
                : listenGo(listen.at + Number(go.dataset.listenGo));
        }
        if (e.target.closest('[data-listen-stop]')) {
            const opener = listenOpener();
            stopListening();
            opener?.focus(); // the keyboard goes back to Listen
        }
    });
    el.listenBar.addEventListener('change', e => {
        const prefs = storedListen();
        if (e.target.matches('.listen-seek')) return listenGo(Number(e.target.value));
        if (e.target.matches('[data-listen-rate]')) {
            listen.rate = Number(e.target.value);
            storeListen({ ...prefs, rate: listen.rate });
        } else if (e.target.matches('[data-listen-voice]')) {
            listen.voice = listen.voices.find(v => v.voiceURI === e.target.value) ?? listen.voice;
            storeListen({ ...prefs, voice: listen.voice.voiceURI });
        }
        if (listen.playing) speakFrom(listen.at); // heard at once in the new speed or voice
        else syncListenBar();
    });
}

function renderHighlights() {
    const { items, total } = state.result;
    el.stats.textContent = highlightStats({ total, q: state.q, kind: state.kind,
        workspace: state.workspaceId ? workspaceName(state.workspaceId) : '' });
    renderSidebar();
    if (!items.length) {
        el.results.innerHTML = highlightsEmptyState();
        el.pager.replaceChildren();
        return;
    }
    el.results.replaceChildren(...items.map(highlightCard));
    const pattern = codePattern(state.q); // the same words the search looked for, in any case
    if (pattern) el.results.querySelectorAll('.hl-quote, .hl-note').forEach(n => highlight(n, pattern));
    renderPager(total);
}

function highlightsEmptyState() {
    return highlightsEmptyHtml({ q: state.q, kind: state.kind, inWorkspace: Boolean(state.workspaceId),
        anywhere: Boolean(state.workspaceId) && totalHighlights() > 0 });
}

/** How to mark each kind, for an empty list. */
const KIND_HOW = {
    decision: 'Open a chat, select the words that settle something and choose <b>Decision</b>, or press <kbd>D</kbd>. '
        + 'Every decision comes together here, newest first, with the chat it came from',
    question: 'Open a chat, select what is still to settle and choose <b>Open question</b>, or press <kbd>O</kbd>. '
        + 'Every open question comes together here, newest first, with the chat it came from',
    dead_end: 'Open a chat, select what was tried or ruled out and choose <b>Dead end</b>, or press <kbd>X</kbd>. '
        + 'Every dead end comes together here, newest first, with the chat it came from',
    [RECORD_KINDS]: 'Open a chat, select the words that settle something and choose <b>Decision</b> (<kbd>D</kbd>), '
        + 'what is still to settle and choose <b>Open question</b> (<kbd>O</kbd>), or what was tried or ruled out and '
        + 'choose <b>Dead end</b> (<kbd>X</kbd>). They come together here, newest first, each with the chat it came '
        + 'from: the project\'s record',
};

/**
 * The Highlights list with nothing to show: how to make some (of the kind it keeps to), or why nothing matches the
 * words, with the ways out (every highlight, every workspace).
 */
function highlightsEmptyHtml({ q = '', kind = '', inWorkspace = false, anywhere = false } = {}) {
    const words = kindWords(kind);
    const tips = [];
    if (kind) tips.push(suggestion('All highlights', 'any-kind'));
    if (!q) {
        if (!kind && anywhere) tips.push(suggestion('Highlights from every workspace', 'all'));
        const how = kind ? `${KIND_HOW[kind]}, and your AI tools can read them too.`
            : 'Open a chat, select the words worth keeping and choose <b>Highlight</b>, or press <kbd>H</kbd>. Add a note '
                + 'to say why. Every highlight comes together here, with the chat it is in.';
        return `<div class="empty-state"><h3>No ${words.none} ${inWorkspace ? 'in this workspace ' : ''}yet</h3>
            <p>${how}</p>
            ${tips.length ? `<div class="suggestions">${tips.join('')}</div>` : ''}</div>`;
    }
    if (inWorkspace) tips.push(suggestion('Search everywhere', 'all'));
    return `<div class="empty-state"><h3>No ${words.none} match “${escapeHtml(q)}”</h3>
        <p>Every word must be in the highlighted passage or its note, in any case; put <code>"a few words"</code> in
        quotes to find them side by side.</p>
        ${tips.length ? `<div class="suggestions">${tips.join('')}</div>` : ''}</div>`;
}

function highlightCard(h) {
    const card = document.createElement('article');
    card.className = `card hl-card${h.kind ? ` kind-${h.kind}` : ''}`;
    if (h.kind && h.outdatedAt) card.classList.add('outdated');
    card.dataset.hl = h.id; // not data-id: that names an answer
    card.innerHTML = highlightCardHtml(h);
    return card;
}

/**
 * What a card of the Highlights list holds: what the passage is (and whether it still holds), where and when it was
 * marked, the passage, its note and the chat it is in; a decision, open question or dead end has a box to tick when it
 * no longer holds (an open question: Answered), as in the highlight's own box in the chat.
 */
function highlightCardHtml(h) {
    const ended = outdatedWords(h.kind);
    const since = ended && h.outdatedAt ? `${ended.since} ${formatDate(h.outdatedAt)}` : '';
    return `
        <div class="card-head">
            ${h.kind ? `<span class="hl-kind-tag">${kindName(h.kind)}</span>` : ''}
            ${since ? `<span class="hl-ended-tag">${ended.label}</span>` : ''}
            ${wsChipHtml(h.workspace)}
            <span class="card-meta">${meta(`highlighted ${formatDate(h.createdAt)}`, since,
                h.field === 'prompt' ? 'in the question' : 'in the answer', h.model)}</span>
            <span class="card-actions">
                <button type="button" class="text-btn" data-act="open-hl" aria-describedby="hl-from-${h.id}">Open chat</button>
                ${ended ? `<label class="hl-kind-choice hl-ended-check"><input type="checkbox" data-act="outdated-hl"
                    aria-describedby="hl-from-${h.id}"${since ? ' checked' : ''}>${ended.label}</label>` : ''}
                <button type="button" class="btn btn-outline btn-sm" data-act="note-hl"
                    aria-describedby="hl-from-${h.id}">${h.note ? 'Edit note' : 'Add note'}</button>
                <button type="button" class="btn btn-outline btn-sm" data-act="remove-hl"
                    aria-describedby="hl-from-${h.id}">Remove</button>
            </span>
        </div>
        <blockquote class="hl-quote" data-act="open-hl">${escapeHtml(readableQuote(h.quote))}</blockquote>
        ${h.note ? `<p class="hl-note"><span class="hl-note-label">Note</span> ${escapeHtml(h.note)}</p>` : ''}
        <div class="hl-from" id="hl-from-${h.id}" data-act="open-hl">From: ${
            escapeHtml(h.promptPreview || 'Untitled question')}</div>`;
}

function onHighlightCardClick(event, card) {
    const act = event.target.closest('[data-act]')?.dataset.act;
    const item = state.result?.items.find(i => i.id === Number(card.dataset.hl));
    if (!item || !act) return;
    if (act === 'open-hl') {
        if (!event.target.closest('button') && String(window.getSelection() ?? '')) return; // selecting its text
        openPrompt(item.promptId, { highlightId: item.id });
    }
    if (act === 'outdated-hl') toggleOutdatedCard(item, card);
    if (act === 'note-hl') openHighlightNoteForm(item);
    if (act === 'remove-hl') removeHighlightCard(item, card);
}

/**
 * A decision, open question or dead end of the list said to no longer hold, or to hold again: its card changes where
 * it is (the list puts what still holds first only when it is shown again), the keys staying on its box.
 */
async function toggleOutdatedCard(item, card) {
    const outdated = !item.outdatedAt;
    let saved;
    try {
        saved = await api.markHighlightOutdated(item.id, outdated);
    } catch (e) {
        const box = card.querySelector('[data-act="outdated-hl"]');
        if (box) box.checked = !outdated; // as it still is
        return toast(e.message, 'error');
    }
    Object.assign(item, { outdatedAt: saved.outdatedAt, updatedAt: saved.updatedAt });
    const fresh = highlightCard(item);
    const pattern = codePattern(state.q); // the words the search looked for, marked again
    if (pattern) fresh.querySelectorAll('.hl-quote, .hl-note').forEach(n => highlight(n, pattern));
    card.replaceWith(fresh);
    fresh.querySelector('[data-act="outdated-hl"]')?.focus();
    toast(outdatedText(item.kind, outdated));
}

/** The note of a highlight in the list, in a small dialog of its own. */
function openHighlightNoteForm(item) {
    const quote = document.createElement('blockquote');
    quote.className = 'hl-quote';
    quote.textContent = readableQuote(item.quote);
    const area = textarea(item.note ?? '');
    area.classList.add('hl-note-field');
    area.spellcheck = true; // words, not code
    const error = errorSpan();
    const save = async () => {
        let saved;
        try {
            saved = await api.updateHighlight(item.id, { note: area.value });
        } catch (e) {
            error.textContent = e.message;
            return;
        }
        modal.snapshot = null;
        closeModal();
        toast(saved.note ? 'Note saved' : 'Note removed');
        await runSearch();
        el.results.querySelector(`.hl-card[data-hl="${item.id}"] [data-act="note-hl"]`)?.focus();
    };
    area.addEventListener('keydown', e => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
            e.preventDefault();
            save();
        }
    });
    openModal({ title: item.note ? 'Edit note' : 'Add a note', body: [quote, formRow('Note', area), error],
        narrow: true, form: true, foot: [button('Cancel', 'btn btn-outline', () => leaveModal()),
            button('Save note', 'btn btn-primary', save, { 'aria-keyshortcuts': 'Control+Enter' })] });
    area.focus();
}

/** Removes a highlight from the list (one with a note asks first); the keyboard goes on to the next one. */
async function removeHighlightCard(item, card) {
    if (item.note && !await confirmDialog('Remove this highlight and its note?', 'Remove')) return;
    const index = [...el.results.querySelectorAll('.hl-card')].indexOf(card);
    try {
        await api.removeHighlight(item.id);
    } catch (e) {
        if (e.status !== 404) return toast(e.message, 'error');
    }
    countHighlights(item.workspaceId, -1);
    toast('Highlight removed');
    await runSearch();
    const cards = el.results.querySelectorAll('.hl-card');
    (cards[Math.min(index, cards.length - 1)]?.querySelector('[data-act="open-hl"]') ?? el.q).focus();
}

// ---------------------------------------------------------------- reminders: come back to a chat on a day

/** How far ahead a reminder may go, as the server allows (PromptService.REMIND_YEARS). */
const REMIND_YEARS = 10;
const REMIND_DAY = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric', timeZone: 'UTC' });
const REMIND_DAY_YEAR = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric',
    year: 'numeric', timeZone: 'UTC' });

/** The quick days to come back to a chat: tomorrow, in a week, in a month (a shorter month: its last day). */
function remindChoices(today) {
    return [{ label: 'Tomorrow', day: shiftDay(today, 1) }, { label: 'In a week', day: shiftDay(today, 7) },
        { label: 'In a month', day: shiftMonth(today, 1) }];
}

/** "Mon, Dec 14", with the year when it isn't this one. */
function remindDayName(day, today) {
    return (day.slice(0, 4) === today.slice(0, 4) ? REMIND_DAY : REMIND_DAY_YEAR).format(utcDay(day));
}

/** A reminder's day in words: Today, Tomorrow, "Since Tue, Dec 1" once it has gone by, else the day. */
function remindDayText(day, today) {
    if (day === today) return 'Today';
    if (day === shiftDay(today, 1)) return 'Tomorrow';
    return day < today ? `Since ${remindDayName(day, today)}` : remindDayName(day, today);
}

/** Due: its day has come (days are yyyy-MM-dd, so they compare as text). */
function isDue(day, today) {
    return Boolean(day) && day <= today;
}

/** The reminder on a chat's card: its day, as a button to change or remove it; nothing without one. */
function remindChipHtml(id, day, today) {
    if (!day) return '';
    const text = escapeHtml(remindDayText(day, today));
    return `<button type="button" class="remind-chip${isDue(day, today) ? ' due' : ''}" data-act="remind" data-id="${id}"
        aria-label="Reminder for #${id}: ${text}" title="Reminder: ${text}. Click to change or remove it">${ICONS.bell
        }<span>${text}</span></button>`;
}

/** The open chat's button: "Remind me", or the day already set. */
function remindButtonLabel(day, today) {
    return day ? `Reminder: ${remindDayText(day, today)}` : 'Remind me';
}

/**
 * The box's choices: the three quick days with their dates and "On a day" with a date field (today to 10 years on);
 * the reminder already set is picked (a day gone by stays pickable), else tomorrow.
 */
function remindFormHtml(today, current) {
    const choices = remindChoices(today);
    const picked = current ? (choices.find(c => c.day === current)?.day ?? 'pick') : choices[0].day;
    const radio = (value, label, day) => `<label class="remind-choice"><input type="radio" name="remind-when"
        value="${value}"${picked === value ? ' checked' : ''}> <span>${label}</span>${day
        ? ` <span class="remind-day">${escapeHtml(day)}</span>` : ''}</label>`;
    return `<p class="remind-lead">The chat comes back under <b>Reminders</b> on the day you pick, at the top of the
        list.</p>
        <fieldset class="remind-choices"><legend class="sr-only">When to come back to it</legend>
            ${choices.map(c => radio(c.day, c.label, remindDayName(c.day, today))).join('\n            ')}
            <div class="remind-other">${radio('pick', 'On a day', '')}
                <input type="date" class="form-field remind-pick" name="remind-day"
                    min="${current && current < today ? current : today}" max="${shiftMonth(today, 12 * REMIND_YEARS)}"
                    value="${picked === 'pick' ? current : ''}" aria-label="The day to come back to it"></div>
        </fieldset>`;
}

/** The sidebar's count beside Reminders: how many are due, in words; none while nothing is. */
function reminderSideCount(summary) {
    return summary?.due > 0 ? `${summary.due} due` : null;
}

/** "2 due · 3 coming up"; with words looked for: "1 reminder for “kafka”". */
function remindersStats({ total, due }, q = '') {
    if (q) return `${plural(total, 'reminder')} for “${q}”`;
    if (!total) return 'No reminders';
    return [due ? `${due} due` : '', total > due ? `${total - due} coming up` : ''].filter(Boolean).join(' · ');
}

/** What a toast says once a reminder is set. */
function remindMessage(day, today) {
    if (day <= today) {
        return `Reminder set for ${day === today ? 'today' : remindDayName(day, today)}: the chat is under Reminders now`;
    }
    const when = day === shiftDay(today, 1) ? 'tomorrow' : remindDayName(day, today);
    return `Reminder set for ${when}: the chat comes back under Reminders that day`;
}

function remindersEmptyHtml(q) {
    if (q) {
        return `<div class="empty-state"><h3>No reminders match “${escapeHtml(q)}”</h3>
            <p>Every word must be in the question, the answer or the conversation's name, in any case.</p></div>`;
    }
    return `<div class="empty-state"><h3>No reminders</h3>
        <p>Want to come back to an answer later: a plan to check on, something to try next week, a topic to revise?
        Open the chat and choose <b>Remind me</b> (or press <kbd>L</kbd>). On the day you pick it is here, at the top.
        </p></div>`;
}

/** The chats to come back to: the due ones first (Due), then the others by their day (Coming up). */
function renderReminders() {
    const { items, total, due } = state.result;
    const today = state.shown?.params.today ?? localDay();
    el.stats.textContent = remindersStats({ total, due }, state.q);
    renderSidebar();
    el.pager.replaceChildren();
    if (!items.length) {
        el.results.innerHTML = remindersEmptyHtml(state.q);
        return;
    }
    const group = (text, list) => {
        const heading = document.createElement('h2');
        heading.className = 'remind-group';
        heading.textContent = text;
        return list.length ? [heading, ...list.map(promptCard)] : [];
    };
    el.results.replaceChildren(...group('Due', items.filter(p => isDue(p.remindOn, today))),
        ...group('Coming up', items.filter(p => !isDue(p.remindOn, today))));
    if (total > items.length) {
        const more = document.createElement('p');
        more.className = 'muted small';
        more.textContent = `The first ${items.length} of ${total} are shown: words in the search box find the others.`;
        el.results.append(more);
    }
    el.results.querySelectorAll('.card-response').forEach(box => {
        if (box.scrollHeight > box.clientHeight + 2) box.classList.add('long');
    });
    const pattern = codePattern(state.q); // the same words the list looked for, in any case
    if (pattern) el.results.querySelectorAll('.card-prompt, .card-response').forEach(n => highlight(n, pattern));
}

/** Asks for the day to come back to a chat, in a box over the page or the open chat; the keyboard goes back after. */
function openRemindDialog({ id, day = null, opener = document.activeElement }) {
    if (document.querySelector('dialog.remind-dialog')) return;
    const today = localDay();
    const dialog = document.createElement('dialog');
    dialog.className = 'modal narrow remind-dialog';
    dialog.setAttribute('aria-labelledby', 'remind-title');
    dialog.innerHTML = `<form class="remind-form"><header class="modal-head"><h2 id="remind-title">Remind me of this
        chat</h2></header><div class="modal-body">${remindFormHtml(today, day)}</div><footer class="modal-foot"></footer>
        </form>`;
    const form = dialog.querySelector('form');
    const pick = form.querySelector('.remind-pick');
    const other = form.querySelector('input[value="pick"]');
    pick.addEventListener('input', () => { other.checked = true; });
    pick.addEventListener('focus', () => { other.checked = true; });
    const foot = dialog.querySelector('.modal-foot');
    if (day) {
        foot.append(button('Remove reminder', 'btn btn-outline', () => {
            dialog.close();
            setReminder(id, null, day);
        }));
    }
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    const save = document.createElement('button');
    save.type = 'submit';
    save.className = 'btn btn-primary';
    save.textContent = 'Remind me';
    foot.append(spacer, button('Cancel', 'btn btn-outline', () => dialog.close()), save);
    form.addEventListener('submit', e => {
        e.preventDefault();
        const when = form.querySelector('input[name="remind-when"]:checked')?.value;
        const chosen = when === 'pick' ? pick.value : when;
        if (!chosen || !pick.checkValidity()) {
            toast(`Pick a day from today to ${REMIND_YEARS} years ahead`, 'error');
            pick.focus();
            return;
        }
        dialog.close();
        if (chosen !== day) setReminder(id, chosen, day);
    });
    dialog.addEventListener('close', () => {
        dialog.remove();
        if (opener?.isConnected) opener.focus();
    });
    document.body.append(dialog);
    dialog.showModal();
    form.querySelector('input[name="remind-when"]:checked')?.focus();
}

/**
 * Sets (a day) or takes off (null) a chat's reminder; once PromptBackup has it, the chat's cards, the open chat's
 * button and the sidebar say so, and the reminders list sorts itself again. Taking one off offers Undo.
 */
async function setReminder(id, day, previous = null) {
    try {
        if (day) await api.remind(id, day);
        else await api.forgetReminder(id);
    } catch (e) {
        toast(e.message, 'error');
        return false;
    }
    const today = localDay();
    showReminder(id, day, today);
    if (day) toast(remindMessage(day, today));
    else if (previous) undoToast('Reminder removed', () => setReminder(id, previous));
    else toast('Reminder removed');
    state.reminders = await api.reminderSummary(today).catch(() => state.reminders);
    if (state.view === 'reminders') await runSearch();
    else renderSidebar();
    return true;
}

/** Every copy of a chat on the page shows its reminder: the cards' chips and the open chat's button. */
function showReminder(id, day, today) {
    const item = state.result?.items?.find(i => i.id === id);
    if (item) item.remindOn = day;
    if (hlUi.chat?.entry.id === id) hlUi.chat.entry.remindOn = day;
    el.results.querySelectorAll(`.card[data-id="${id}"]`).forEach(card => {
        card.querySelector('.remind-chip')?.remove();
        card.querySelector('.card-meta')?.insertAdjacentHTML('afterend', remindChipHtml(id, day, today));
    });
    document.querySelectorAll(`.remind-btn[data-id="${id}"] .label`).forEach(label => {
        label.textContent = remindButtonLabel(day, today);
    });
}

/** Done in the reminders list: the reminder comes off (Undo puts it back) and the keyboard goes on to the next. */
async function doneReminder(id, card) {
    const index = [...el.results.querySelectorAll('.card')].indexOf(card);
    const previous = state.result?.items.find(i => i.id === id)?.remindOn ?? null;
    if (await setReminder(id, null, previous)) focusCard(index, 'button[data-act="remind-done"]');
}

// ---------------------------------------------------------------- checklists: the to-do lists of the answers

/** How far a checklist got: "3 of 7 done", "All 7 done", "Done" for one item. */
function checklistProgress(open, total) {
    if (!total) return 'No items';
    if (!open) return total === 1 ? 'Done' : `All ${total.toLocaleString('en-US')} done`;
    return `${(total - open).toLocaleString('en-US')} of ${total.toLocaleString('en-US')} done`;
}

/** "2 answers with items left to do" (or "with a checklist" for every one), the words looked for and where. */
function checklistsStats({ total, show, q = '', workspace = '' }) {
    const answers = `${total.toLocaleString('en-US')} ${total === 1 ? 'answer' : 'answers'}`;
    return `${answers} ${show === 'all' ? 'with a checklist' : 'with items left to do'}${q ? ` for “${q}”` : ''}${
        workspace ? ` in ${workspace}` : ''}`;
}

/** The sidebar entry's tooltip: what the list is and what is left. */
function checklistSideTitle(summary) {
    const open = summary?.open ?? 0;
    const answers = summary?.answers ?? 0;
    return `To-do lists from your answers, to tick off: ${open
        ? `${plural(open, 'item')} left in ${plural(answers, 'answer')}` : 'all done'}`;
}

function checklistsEmptyHtml({ q, show, workspace }) {
    const where = workspace ? ` in ${escapeHtml(workspace)}` : '';
    if (q) {
        return `<div class="empty-state"><h3>No checklist matches “${escapeHtml(q)}”</h3>
            <p>Every word must be in the question, the answer or the conversation's name, in any case.</p>
            ${show === 'all' ? ''
        : `<div class="suggestions">${suggestion('Look in every checklist', 'checklists-all')}</div>`}</div>`;
    }
    if (show !== 'all') {
        return `<div class="empty-state"><h3>Nothing left to do${workspace ? ' here' : ''}</h3>
            <p>Every item of the checklists in your answers${where} is ticked off.</p>
            <div class="suggestions">${suggestion('Show every checklist', 'checklists-all')}</div></div>`;
    }
    return `<div class="empty-state"><h3>No checklists${workspace ? ' here' : ''} yet</h3>
        <p>When an AI tool answers with a to-do list (lines like <code>- [ ] step</code>), you can tick its items off
        right in the answer, and the list is here until every item is done. The answer itself stays as it was saved.
        </p></div>`;
}

/** An item's words as the answer shows them (bold, code, links), on one line; "(no words)" for an empty item. */
function checklistTextHtml(text) {
    const words = String(text ?? '').trim();
    if (!words) return '<span class="muted">(no words)</span>';
    return markdown(words).trim().replace(/^<p>([\s\S]*)<\/p>$/, '$1');
}

/**
 * A checklist item on a card: a box to tick it off, labelled by its words; an item an AI tool ticked says which one
 * and when, under its words.
 */
function checklistItemHtml(id, item) {
    const by = tickedByText(item);
    const byId = `cl-by-${id}-${item.position}`;
    return `<li class="checklist-item${item.done ? ' done' : ''}"><label><input type="checkbox" data-tick data-id="${id
        }" data-position="${item.position}" data-key="${escapeHtml(item.key)}"${item.done ? ' checked' : ''}${
        by ? ` aria-describedby="${byId}"` : ''}>
        <span class="checklist-text">${checklistTextHtml(item.text)}</span></label>${
        by ? `<span class="checklist-by" id="${byId}">${escapeHtml(by)}</span>` : ''}</li>`;
}

/**
 * Who ticked an item, when an AI tool did (tick_checklist_item): "Ticked off by Claude Code, 5 minutes ago",
 * "Unticked by Cursor, just now"; nothing for your own tick, or an item as the answer wrote it.
 */
function tickedByText(item, now = Date.now()) {
    const by = oneLine(item?.tickedBy);
    if (!by) return '';
    const at = Date.parse(item.tickedAt ?? '');
    const when = Number.isNaN(at) ? '' : `, ${agoText(Math.max(0, now - at))}`;
    return `${item.done ? 'Ticked off' : 'Unticked'} by ${by}${when}`;
}

/** How many labels of who ticked an item were drawn: each gets an id of its own, wherever its item shows. */
let tickedByLabels = 0;

/**
 * The label of who ticked an item, after its words (before its sub-items), read with its box by a screen reader; an
 * older one goes first, and your own tick has none.
 */
function markTickedBy(input, item) {
    const li = input.closest('li');
    li?.querySelector(':scope > .checklist-by')?.remove();
    input.removeAttribute('aria-describedby');
    const by = tickedByText(item);
    if (!li || !by) return;
    const label = document.createElement('span');
    label.className = 'checklist-by';
    label.id = `tick-by-${++tickedByLabels}`;
    label.textContent = by;
    li.insertBefore(label, li.querySelector(':scope > ul, :scope > ol'));
    input.setAttribute('aria-describedby', label.id);
}

/**
 * A card of the Checklists list: where the answer is and what it answered (the question's own name, else its first
 * line), how far its checklist got, and every item with a box to tick it off.
 */
function checklistCardHtml(a) {
    const nameId = `cl-${a.id}`;
    const name = String(a.questionName ?? '').trim() || String(a.question ?? '').trim().split('\n')[0].trim()
        || 'Untitled question';
    const conversation = String(a.conversationTitle ?? '').trim();
    return `
        <div class="card-head">
            ${wsChipHtml(a.workspace)}
            <span class="card-meta">${meta(conversation, formatDate(a.createdAt), a.model)}</span>
            <span class="card-actions">
                <button type="button" class="text-btn" data-act="open-answer"
                    aria-describedby="${nameId}">Open answer</button>
            </span>
        </div>
        <div class="card-title checklist-name" id="${nameId}" data-act="open-answer">${escapeHtml(name)}</div>
        <p class="checklist-progress" data-progress="${a.id}">${checklistProgress(a.open, a.total)}</p>
        <ul class="checklist" aria-labelledby="${nameId}">${a.items.map(i => checklistItemHtml(a.id, i)).join('')
        }</ul>`;
}

function checklistCard(a) {
    const card = document.createElement('article');
    card.className = `card checklist-card${wsEdgeClass(wsColorOf(a.workspace))}`;
    card.dataset.id = a.id;
    card.innerHTML = checklistCardHtml(a);
    return card;
}

/** The answers with items left to do (or every checklist), the newest first: tick them off right here. */
function renderChecklists() {
    const { items, total } = state.result;
    const workspace = state.workspaceId ? workspaceName(state.workspaceId) : '';
    el.stats.textContent = checklistsStats({ total, show: state.checklistShow, q: state.q, workspace });
    renderSidebar();
    if (!items.length) {
        el.results.innerHTML = checklistsEmptyHtml({ q: state.q, show: state.checklistShow, workspace });
        el.pager.replaceChildren();
        return;
    }
    el.results.replaceChildren(...items.map(checklistCard));
    const pattern = codePattern(state.q); // the words looked for, in any case
    if (pattern) el.results.querySelectorAll('.checklist-name, .checklist-text').forEach(n => highlight(n, pattern));
    renderPager(total);
}

/** A card's question or "Open answer": the answer opens at its first item left to do. */
function onChecklistCardClick(event, card) {
    if (event.target.closest('a, input, label')) return; // a link in an item, or ticking it
    if (event.target.closest('[data-act]')?.dataset.act !== 'open-answer') return;
    if (!event.target.closest('button') && String(window.getSelection() ?? '')) return;
    openPrompt(Number(card.dataset.id), { checklist: true });
}

/**
 * Whether the boxes an answer shows (the first {@code count} of them, for an answer the page cuts short) are the
 * items of its checklist, in order: only then can they be ticked off there.
 */
function pairChecklist(count, items, cut = false) {
    return count > 0 && (cut ? count <= items.length : count === items.length);
}

/** An item's words in an answer, for its box's name: the first part of the item, on one line. */
function checklistBoxName(li) {
    const copy = li.cloneNode(true);
    copy.querySelectorAll('input, ul, ol, pre, table, blockquote, .checklist-by').forEach(n => n.remove());
    return cutAtWord(oneLine(copy.textContent), 200) || 'Checklist item';
}

/**
 * Lets the boxes of the checklist in an answer as drawn ({@code box}) be ticked off, each showing its item's state;
 * they stay as they are drawn when the page draws other boxes than the checklist PromptBackup read.
 */
async function enableChecklist(box, id, { cut = false } = {}) {
    const inputs = [...box.querySelectorAll('li > input[type="checkbox"]')];
    if (!inputs.length) return null;
    let list;
    try {
        list = await api.checklist(id);
    } catch {
        return null; // the boxes stay as they are drawn
    }
    if (!pairChecklist(inputs.length, list.items, cut) || !inputs[0].isConnected) return null;
    inputs.forEach((input, i) => {
        const item = list.items[i];
        input.disabled = false;
        input.checked = item.done;
        Object.assign(input.dataset, { tick: '', id, position: item.position, key: item.key });
        input.setAttribute('aria-label', checklistBoxName(input.closest('li')));
        markTickedBy(input, item);
    });
    return list;
}

/** Ticks an item off (or unticks it) as its box now says; every copy of the box and its counts follow. */
async function tickItem(input) {
    const id = Number(input.dataset.id);
    const position = Number(input.dataset.position);
    const done = input.checked;
    let result;
    try {
        result = await api.tickChecklist(id, position, input.dataset.key, done);
    } catch (e) {
        input.checked = !done;
        toast(e.message, 'error');
        if (e.status === 409 && state.view === 'checklists') runSearch();
        return;
    }
    showTicked(result);
    if (done && result.open === 0) toast(result.total === 1 ? 'Done' : `All ${result.total} items done`);
    state.checklists = await api.checklistSummary().catch(() => state.checklists);
    renderSidebar();
}

/**
 * Every box of the item on the page (the list, the open chat, the reader) and every count of its answer follow; your
 * own tick takes off the label of an AI tool's.
 */
function showTicked({ id, position, done, open, total, tickedBy = null }) {
    const at = tickedBy ? new Date().toISOString() : null;
    document.querySelectorAll(`input[data-tick][data-id="${id}"][data-position="${position}"]`).forEach(box => {
        box.checked = done;
        box.closest('.checklist-item')?.classList.toggle('done', done);
        markTickedBy(box, { done, tickedBy, tickedAt: at });
    });
    document.querySelectorAll(`[data-progress="${id}"]`).forEach(line => {
        line.textContent = checklistProgress(open, total);
    });
    const listed = state.view === 'checklists' ? state.result?.items?.find(a => a.id === id) : null;
    const item = listed?.items.find(i => i.position === position);
    if (!item) return;
    item.done = done;
    item.tickedBy = tickedBy;
    item.tickedAt = at;
    listed.open = open;
}

/** The first box left to tick in the open answer: at the top, with the keys on it (Space ticks it). */
function landOnChecklist(responseBox) {
    const input = responseBox.querySelector('input[data-tick]:not(:checked)')
        ?? responseBox.querySelector('input[data-tick]');
    if (!input) return;
    landOn(el.modalBody, responseBox, input.closest('li'));
    input.focus({ preventScroll: true });
}

// ---------------------------------------------------------------- suggestions from AI tools: they suggest, you decide

/** The chats of a suggestion listed before "Show all". */
const SUGGEST_SHOWN = 5;
/** Suggestion id -> the chats its user unticked, so a list drawn again keeps them out. */
const suggestUnticked = new Map();
/** What to ask an AI tool to get suggestions (the empty list offers it to copy). */
const SUGGEST_EXAMPLE = 'Look through my PromptBackup chats in the default workspace and suggest where each one '
    + 'belongs, names for unnamed conversations, and chats I no longer need.';

/** "just now", "5 minutes ago", "yesterday", "4 days ago": how long ago, from milliseconds. */
function agoText(since) {
    const minute = 60_000;
    const hour = 60 * minute;
    const day = 24 * hour;
    return since < minute ? 'just now'
        : since < hour ? `${plural(Math.floor(since / minute), 'minute')} ago`
            : since < day ? `${plural(Math.floor(since / hour), 'hour')} ago`
                : since < 2 * day ? 'yesterday' : `${plural(Math.floor(since / day), 'day')} ago`;
}

/** Text on one line: its white space as single spaces. */
function oneLine(text) {
    return String(text ?? '').replace(/\s+/g, ' ').trim();
}

/** A kind of mark as a suggestion to mark a passage names it: "Mark as a decision". */
const MARK_AS = { decision: 'a decision', question: 'an open question', dead_end: 'a dead end' };

/** The words of a text and where each is: letters with their marks, and digits; in lower case, to compare. */
function wordsOf(text) {
    return [...String(text ?? '').matchAll(/[\p{L}\p{M}\p{N}]+/gu)]
        .map(m => ({ word: m[0].toLowerCase(), start: m.index, end: m.index + m[0].length }));
}

/**
 * Where the words an AI tool quoted are in text (a chat as the page shows it): one after another, whatever lies
 * between them there (markdown, white space, punctuation), in any case. { start, end } from the first word to the last,
 * with the punctuation the quote has around them where the text has it too; null when they aren't there.
 */
function findWords(text, quote) {
    const want = wordsOf(quote);
    if (!want.length) return null;
    const have = wordsOf(text);
    for (let i = 0; i + want.length <= have.length; i++) {
        if (!want.every((w, j) => have[i + j].word === w.word)) continue;
        let start = have[i].start;
        let end = have[i + want.length - 1].end;
        const head = quote.slice(0, want[0].start).replace(/[*_`~#>]/g, '').trimStart();
        const tail = quote.slice(want.at(-1).end).replace(/[*_`~]/g, '').trimEnd();
        start -= sharedEnd(text.slice(Math.max(0, start - head.length), start), head);
        end += sharedStart(text.slice(end, end + tail.length), tail);
        return { start, end };
    }
    return null;
}

/** Where to mark the words an AI tool suggested in a chat as the page shows it, as a highlight keeps it; or null. */
function suggestedAnchor(text, quote) {
    const found = findWords(text, quote);
    return found && highlightAnchor(text, found.start, found.end);
}

/** A question or answer's text as the page shows it (what highlights count in), without putting it on the page. */
function shownTextOf(text) {
    const box = document.createElement('div');
    box.innerHTML = markdown(text ?? '');
    return shownText(box);
}

/**
 * "Mark 1 decision and 1 open question as no longer holding", "Mark 1 open question as answered": the marks that still
 * hold; when none does any more, those listed; when none is left, how many there were.
 */
function outdatedTitle(s) {
    const listed = s.marks ?? [];
    const holding = listed.filter(m => !m.outdatedAt);
    const named = holding.length ? holding : listed;
    const counts = HIGHLIGHT_KINDS.map(k => [k, named.filter(m => m.kind === k).length]).filter(([, n]) => n);
    const what = counts.length
        ? wordList(counts.map(([k, n]) => plural(n, KIND_WORDS[k].one, KIND_WORDS[k].many)), 'and')
        : plural(s.missing ?? 0, 'mark');
    return `Mark ${what} as ${counts.length === 1 && counts[0][0] === 'question' ? 'answered' : 'no longer holding'}`;
}

/** What a suggestion asks, as its heading: "Move 14 chats to k8s", "Delete 6 chats", "Name a conversation “…”". */
function suggestionTitleHtml(s) {
    if (s.action === 'mark') return `Mark as ${MARK_AS[s.kind] ?? 'a highlight'}`;
    if (s.action === 'outdated') return outdatedTitle(s);
    if (s.action === 'rename') return `Name a conversation <b>“${escapeHtml(s.title)}”</b>`;
    if (s.action === 'delete') return `Delete ${plural(s.count, 'chat')}`;
    return `Move ${plural(s.count, 'chat')} to <b>${escapeHtml(s.workspace)}</b>${s.workspaceId == null
        ? ' <span class="suggest-tag">new workspace</span>' : ''}`;
}

/**
 * The button that applies a suggestion, with how many chats (or marks) are ticked; {@code kind}: a mark's, or
 * 'question' for marks that are all open questions (answered, not "no longer holding").
 */
function suggestApplyLabel(action, ticked, kind = '') {
    if (action === 'rename') return 'Rename';
    if (action === 'mark') return `Mark as ${KIND_WORDS[kind]?.one ?? 'highlight'}`;
    if (action === 'outdated') {
        return `Mark ${ticked.toLocaleString('en-US')} as ${kind === 'question' ? 'answered' : 'no longer holding'}`;
    }
    return `${action === 'delete' ? 'Delete' : 'Move'} ${plural(ticked, 'chat')}`;
}

/** The kind the Apply button names: a mark's own; for marks that no longer hold, 'question' when all ticked are. */
function suggestKind(s, unticked = null) {
    if (s.action === 'mark') return s.kind ?? '';
    if (s.action !== 'outdated') return '';
    const ticked = (s.marks ?? []).filter(m => !m.outdatedAt && !unticked?.has(m.id));
    return ticked.length && ticked.every(m => m.kind === 'question') ? 'question' : '';
}

/** "3 suggestions to review"; with words looked for: "1 suggestion for “kafka”". */
function suggestionsStats(total, q = '') {
    if (q) return `${plural(total, 'suggestion')} for “${q}”`;
    return total ? `${plural(total, 'suggestion')} to review` : 'No suggestions';
}

/** "Suggested by Claude Code · 5 minutes ago · 1 of its chats was deleted since". */
function suggestionMeta(s, now = new Date()) {
    const parts = [`Suggested by ${s.source ? toolName(s.source) : 'an AI tool'}`, agoText(now - new Date(s.createdAt))];
    if (s.missing > 0 && s.count > 0) {
        parts.push(`${s.missing} of its chats ${s.missing === 1 ? 'was' : 'were'} deleted since`);
    }
    return parts.join(' · ');
}

/** One chat of a suggestion: a box to untick it, its question on one line, where it is now, and Open. */
function suggestionChatHtml(c, { checked, hidden, timeZone }) {
    const where = [c.workspace, c.source ? toolName(c.source) : '', noteDay(c.createdAt, timeZone),
        c.starred ? 'starred' : ''].filter(Boolean).join(' · ');
    return `<li class="suggest-chat"${hidden ? ' hidden' : ''}><label class="suggest-label"><input type="checkbox"
        class="suggest-pick" value="${c.id}"${checked ? ' checked' : ''}> <span class="suggest-q">${
        escapeHtml(oneLine(c.prompt) || 'Untitled question')}</span></label>
        <span class="suggest-where">${escapeHtml(where)}</span>
        <button type="button" class="link-btn" data-act="sg-open" data-id="${c.id}" aria-label="Open chat #${c.id}"
        >Open</button></li>`;
}

/** A suggested mark: its words as the chat will show them, its note, and the chat they are in. */
function markSuggestionHtml(s, timeZone) {
    const chat = s.chats[0];
    const where = [chat.workspace, chat.source ? toolName(chat.source) : '', noteDay(chat.createdAt, timeZone)]
        .filter(Boolean).join(' · ');
    const note = s.note ? `<p class="hl-note suggest-mark-note"><span class="hl-note-label">Note</span> ${
        escapeHtml(s.note)}</p>` : '';
    return `<div class="md hl-quote suggest-quote">${markdown(s.quote ?? '')}</div>${note}
        <p class="suggest-conv">${s.field === 'prompt' ? 'In the question' : 'In the answer to'} “${
        escapeHtml(oneLine(chat.prompt) || 'Untitled question')}” · ${escapeHtml(where)} <button type="button"
        class="link-btn" data-act="sg-open" data-id="${chat.id}" aria-label="Open chat #${chat.id}">Open</button></p>`;
}

/**
 * The marks a suggestion says no longer hold: each that still holds with a box to untick it, what it is, its words and
 * the chat it is in; one that no longer holds already is listed as such, without a box.
 */
function outdatedMarksHtml(s, unticked, timeZone) {
    const items = (s.marks ?? []).map((m, i) => {
        const box = m.outdatedAt ? '' : `<input type="checkbox" class="suggest-pick" value="${m.id}"${
            unticked?.has(m.id) ? '' : ' checked'}> `;
        const ended = m.outdatedAt ? ` <span class="hl-ended-tag">${m.kind === 'question' ? 'Answered already'
            : 'No longer holds already'}</span>` : '';
        const where = [`in “${oneLine(m.prompt) || 'Untitled question'}”`, m.workspace,
            `marked ${noteDay(m.markedAt, timeZone)}`].join(' · ');
        const label = m.outdatedAt ? 'span' : 'label';
        return `<li class="suggest-chat suggest-mark kind-${m.kind}"${i >= SUGGEST_SHOWN ? ' hidden' : ''}><${label}
            class="suggest-label">${box}<span class="hl-kind-tag">${kindName(m.kind)}</span> <span class="suggest-q">${
            escapeHtml(oneLine(m.quote))}</span>${ended}</${label}>
            <span class="suggest-where">${escapeHtml(where)}</span>
            <button type="button" class="link-btn" data-act="sg-open" data-id="${m.promptId}"
            aria-label="Open chat #${m.promptId}">Open</button></li>`;
    }).join('');
    const more = (s.marks ?? []).length > SUGGEST_SHOWN ? `<button type="button" class="link-btn suggest-more"
        data-act="sg-more" aria-expanded="false">Show all ${plural(s.marks.length, 'mark')}</button>` : '';
    return `<fieldset class="suggest-chats"><legend class="sr-only">Marks that no longer hold</legend><ul
        class="suggest-list">${items}</ul>${more}</fieldset>`;
}

/** What is left of a suggestion whose chats (or marks) are all gone: nothing to do, only Dismiss. */
function suggestGoneText(action) {
    if (action === 'mark') return 'Its chat was deleted since: there is nothing left to do.';
    if (action === 'outdated') return 'Its marks were removed since, or no longer hold: there is nothing left to do.';
    return 'Its chats were deleted since: there is nothing left to do.';
}

/**
 * A suggestion as a card: what it asks, why (the AI tool's words, shown as text), who suggested it and when, its
 * chats with a box each (a delete leaves starred chats out unless ticked), and Apply / Dismiss. A rename shows the
 * conversation's name now instead, a mark its words and note, an outdated one its marks with a box each; a
 * suggestion whose chats are all gone only offers Dismiss. {@code unticked}: the chats (or marks) its user left out so
 * far, when the card is drawn again.
 */
function suggestionCardHtml(s, now = new Date(), timeZone = undefined, unticked = null) {
    const titleId = `sg-${s.id}`;
    const why = s.reason ? `<p class="suggest-why"><span class="sr-only">Why: </span>${escapeHtml(s.reason)}</p>` : '';
    let body;
    let ticked = s.count;
    if (s.count === 0) {
        body = `<p class="suggest-gone">${suggestGoneText(s.action)}</p>`;
    } else if (s.action === 'mark') {
        body = markSuggestionHtml(s, timeZone);
    } else if (s.action === 'outdated') {
        ticked = s.count - (s.marks ?? []).filter(m => !m.outdatedAt && unticked?.has(m.id)).length;
        body = outdatedMarksHtml(s, unticked, timeZone);
    } else if (s.action === 'rename') {
        const chat = s.chats[0];
        const name = s.previousTitle ? `Now “${escapeHtml(s.previousTitle)}”`
            : `Now without a name, starting “${escapeHtml(oneLine(chat.prompt))}”`;
        body = `<p class="suggest-conv">${name} · ${plural(s.questions ?? 1, 'question')} · in ${
            escapeHtml(chat.workspace)} <button type="button" class="link-btn" data-act="sg-read" data-id="${chat.id}"
            >Read it</button></p>`;
    } else {
        const keepStarred = s.action === 'delete';
        const starred = keepStarred ? s.chats.filter(c => c.starred).length : 0;
        const left = c => (unticked ? unticked.has(c.id) : keepStarred && c.starred);
        ticked = s.count - s.chats.filter(left).length;
        const items = s.chats.map((c, i) => suggestionChatHtml(c, { checked: !left(c), hidden: i >= SUGGEST_SHOWN,
            timeZone })).join('');
        const more = s.chats.length > SUGGEST_SHOWN ? `<button type="button" class="link-btn suggest-more"
            data-act="sg-more" aria-expanded="false">Show all ${plural(s.chats.length, 'chat')}</button>` : '';
        const rest = s.count > s.chats.length ? `<p class="suggest-rest">${(s.count - s.chats.length)
            .toLocaleString('en-US')} more are not listed here: applying takes them too.</p>` : '';
        const note = keepStarred ? `<p class="suggest-note">They go to Recently deleted, where they wait 30 days.${
            starred ? ' Starred chats are left out unless you tick them.' : ''}</p>` : '';
        body = `<fieldset class="suggest-chats"><legend class="sr-only">${keepStarred ? 'Chats to delete'
            : 'Chats to move'}</legend><ul class="suggest-list">${items}</ul>${more}${rest}</fieldset>${note}`;
    }
    const apply = s.count === 0 ? '' : `<button type="button" class="btn btn-primary btn-sm" data-act="sg-apply">${
        escapeHtml(suggestApplyLabel(s.action, ticked, suggestKind(s, unticked)))}</button>`;
    const kind = s.action === 'mark' && HIGHLIGHT_KINDS.includes(s.kind) ? ` kind-${s.kind}` : '';
    return `<article class="suggest-card${kind}" data-id="${s.id}" aria-labelledby="${titleId}">
        <h3 class="suggest-title" id="${titleId}">${ICONS.idea}<span>${suggestionTitleHtml(s)}</span></h3>
        ${why}<p class="suggest-meta">${escapeHtml(suggestionMeta(s, now))}</p>
        ${body}
        <div class="suggest-foot">${apply}<button type="button" class="btn btn-outline btn-sm"
            data-act="sg-dismiss">Dismiss</button></div></article>`;
}

function suggestionsEmptyHtml(q) {
    if (q) {
        return `<div class="empty-state"><h3>No suggestions match “${escapeHtml(q)}”</h3>
            <p>Every word must be in the suggestion's reason, its workspace, its name, or the words it marks and their
            note, in any case.</p></div>`;
    }
    return `<div class="empty-state"><h3>No suggestions</h3>
        <p>Your AI tool can help you tidy up your chats: sort them into workspaces, name conversations and find the
        ones you no longer need. It can also suggest marking what you settle in a chat as a decision, an open question
        or a dead end, and say when one no longer holds. Ask it in Claude Code or GitHub Copilot, for example:</p>
        <blockquote class="suggest-example">${escapeHtml(SUGGEST_EXAMPLE)}</blockquote>
        <p><button type="button" class="btn btn-outline btn-sm" data-copy="${escapeHtml(SUGGEST_EXAMPLE)}">Copy the
        example</button></p>
        <p>Each change it suggests waits here. Nothing changes until you apply it, and you can leave out any chat or
        mark.</p>
        </div>`;
}

/** The suggestions waiting, oldest first, each to apply or dismiss. */
function renderSuggestions() {
    const { items, total } = state.result;
    el.stats.textContent = suggestionsStats(total, state.q);
    renderSidebar();
    el.pager.replaceChildren();
    if (!items.length) {
        el.results.innerHTML = suggestionsEmptyHtml(state.q);
        return;
    }
    const intro = document.createElement('div');
    intro.className = 'trash-intro suggest-intro';
    intro.innerHTML = '<p>Your AI tool suggested these changes. Nothing changes until you apply one, and you can '
        + 'untick what to leave out.</p>';
    if (items.length > 1) {
        intro.append(button('Dismiss all', 'btn btn-outline btn-sm', dismissAllSuggestions,
            { title: 'Dismiss every suggestion listed: your chats stay as they are' }));
    }
    el.results.replaceChildren(intro);
    const now = new Date();
    el.results.insertAdjacentHTML('beforeend', items.map(s => suggestionCardHtml(s, now, undefined,
        suggestUnticked.get(s.id) ?? null)).join(''));
}

function onSuggestionCardClick(event) {
    const copy = event.target.closest('[data-copy]');
    if (copy) {
        return navigator.clipboard.writeText(copy.dataset.copy).then(() => toast('Copied: paste it into your AI tool'),
            () => toast('Could not copy: select the text and copy it', 'error'));
    }
    const card = event.target.closest('.suggest-card');
    if (!card) return;
    const item = state.result?.items.find(s => s.id === Number(card.dataset.id));
    if (event.target.classList.contains('suggest-pick')) return updateSuggestApply(card, item);
    const act = event.target.closest('[data-act]');
    if (!act || !item) return;
    if (act.dataset.act === 'sg-open') return openPrompt(Number(act.dataset.id));
    if (act.dataset.act === 'sg-read') {
        return item.questions > 1 ? openReader(Number(act.dataset.id)) : openPrompt(Number(act.dataset.id));
    }
    if (act.dataset.act === 'sg-more') {
        const open = act.getAttribute('aria-expanded') !== 'true';
        card.querySelectorAll('.suggest-chat').forEach((li, i) => { li.hidden = !open && i >= SUGGEST_SHOWN; });
        act.setAttribute('aria-expanded', String(open));
        act.textContent = open ? 'Show fewer' : `Show all ${item.action === 'outdated'
            ? plural(item.marks.length, 'mark') : plural(item.chats.length, 'chat')}`;
        return;
    }
    if (act.dataset.act === 'sg-apply') return applySuggestion(card, item);
    if (act.dataset.act === 'sg-dismiss') return dismissSuggestion(card);
}

/** The Apply button counts the chats still ticked, and can't be pressed with none; the choice is remembered. */
function updateSuggestApply(card, item) {
    const apply = card.querySelector('[data-act="sg-apply"]');
    if (!item || !apply) return;
    const unticked = [...card.querySelectorAll('.suggest-pick:not(:checked)')].map(box => Number(box.value));
    suggestUnticked.set(item.id, new Set(unticked));
    const ticked = item.count - unticked.length;
    apply.textContent = suggestApplyLabel(item.action, ticked, suggestKind(item, new Set(unticked)));
    apply.disabled = ticked === 0;
}

/** After a card left the list, the keyboard goes on to the one in its place (or to the search box). */
function focusSuggestion(index) {
    const cards = el.results.querySelectorAll('.suggest-card');
    const card = cards[Math.min(index, cards.length - 1)];
    (card?.querySelector('[data-act="sg-apply"]') ?? card?.querySelector('[data-act="sg-dismiss"]') ?? el.q).focus();
}

/**
 * Applies a suggestion to its ticked chats, as if its user had made the change here: a move or a delete (to
 * Recently deleted) or a rename, each with Undo.
 */
async function applySuggestion(card, item) {
    if (item.action === 'mark') return applyMarkSuggestion(card, item);
    const index = [...el.results.querySelectorAll('.suggest-card')].indexOf(card);
    const except = [...card.querySelectorAll('.suggest-pick:not(:checked)')].map(box => Number(box.value));
    let done;
    try {
        done = await api.applySuggestion(item.id, except);
    } catch (e) {
        return toast(e.message, 'error');
    }
    suggestUnticked.delete(item.id);
    if (done.action === 'move') {
        if (done.move.moved.length) undoToast(movedMessage(done.move), () => undoMove(done.move));
        else toast(movedMessage(done.move));
    } else if (done.action === 'delete') {
        if (done.deleted.length) undoToast(deletedMessage(done.deleted.length), () => restoreChats(done.deleted));
        else toast('Those chats were deleted already');
    } else if (done.action === 'outdated') {
        const one = done.marks.length === 1 ? item.marks.find(m => m.id === done.marks[0]) : null;
        if (done.marks.length) {
            undoToast(one ? outdatedText(one.kind, true) : `Marked ${done.marks.length} as no longer holding`,
                () => holdAgain(done.marks));
        } else {
            toast('They no longer held already');
        }
    } else {
        undoToast(renamedMessage(done.title), () => renameBack(done.chatId, done.previousTitle));
    }
    await refreshAll();
    focusSuggestion(index);
}

/**
 * Applies a suggested mark: finds its words in the chat as the page shows it (markdown drawn, as highlights count
 * them) and marks them there, with Undo. When they aren't in the chat any more, it says so and the suggestion waits.
 */
async function applyMarkSuggestion(card, item) {
    const index = [...el.results.querySelectorAll('.suggest-card')].indexOf(card);
    let done;
    try {
        const entry = await api.getPrompt(item.chats[0].id);
        const anchor = suggestedAnchor(shownTextOf(entry[item.field]), item.quote);
        if (!anchor) {
            return toast('Those words are not in the chat as it shows them any more: open it to mark them yourself',
                'error');
        }
        done = await api.applySuggestion(item.id, [], anchor);
    } catch (e) {
        return toast(e.message, 'error');
    }
    suggestUnticked.delete(item.id);
    undoToast(KIND_WORDS[item.kind]?.marked ?? 'Marked', async () => {
        try {
            if (done.added) await api.removeHighlight(done.highlightId);
            else await api.changeHighlightKind(done.highlightId, done.previousKind ?? '');
            toast('Mark taken back');
        } catch (e) {
            toast(e.message, 'error');
        }
        await refreshAll();
    });
    await refreshAll();
    focusSuggestion(index);
}

/** Undo of marks said to no longer hold: they hold again. */
async function holdAgain(ids) {
    try {
        for (const id of ids) await api.markHighlightOutdated(id, false);
        toast(ids.length === 1 ? 'It holds again' : 'They hold again');
    } catch (e) {
        toast(e.message, 'error');
    }
    await refreshAll();
}

/** Undo of a rename: the conversation gets its name back (or none, as before). */
async function renameBack(chatId, previous) {
    try {
        await api.renameConversation(chatId, previous ?? '');
        toast(previous ? `Named “${previous}” again` : 'Name removed again');
    } catch (e) {
        toast(e.message, 'error');
    }
    await refreshAll();
}

async function dismissSuggestion(card) {
    const index = [...el.results.querySelectorAll('.suggest-card')].indexOf(card);
    try {
        await api.dismissSuggestion(Number(card.dataset.id));
    } catch (e) {
        return toast(e.message, 'error');
    }
    suggestUnticked.delete(Number(card.dataset.id));
    toast('Dismissed: the chats stay as they are');
    await refreshSuggestions({ always: true });
    focusSuggestion(index);
}

async function dismissAllSuggestions() {
    const ids = state.result.items.map(s => s.id);
    if (!await confirmDialog(`Dismiss all ${ids.length} suggestions${state.q ? ` that match “${state.q}”` : ''}? `
        + 'Your chats stay as they are.', 'Dismiss all', 'btn btn-primary')) return;
    try {
        const { dismissed } = await api.dismissSuggestions(ids);
        toast(`Dismissed ${plural(dismissed, 'suggestion')}: the chats stay as they are`);
    } catch (e) {
        return toast(e.message, 'error');
    }
    ids.forEach(id => suggestUnticked.delete(id));
    await refreshSuggestions({ always: true });
    el.q.focus();
}

/**
 * Looks again how many suggestions wait (the sidebar's count); when it changed, and the list is on screen, lists them
 * again (the chats unticked stay unticked). {@code always}: list them again anyway, after a dismiss.
 */
async function refreshSuggestions({ always = false } = {}) {
    const before = state.suggestions?.count;
    state.suggestions = await api.suggestionSummary().catch(() => state.suggestions);
    if (state.suggestions?.count === before && !always) return;
    if (state.view === 'suggestions') await runSearch();
    else renderSidebar();
}

// ---------------------------------------------------------------- what AI tools read: when, which tool, what it got

/** The chats or notes of one read listed before "Show all". */
const AI_READ_SHOWN = 3;

/** Who read: the AI tool by the name it gives; one that names only its program is "An AI tool (node)". */
function aiReaderName(read) {
    if (read.client) return read.client;
    const program = String(read.userAgent ?? '').trim().split(/[\s/;(]/)[0];
    return program ? `An AI tool (${program})` : 'An AI tool';
}

/** What an AI tool did, after its name: "searched your chats for “kafka retry” in shop-api", "read a chat". */
function aiReadWhat(read) {
    const asked = read.asked ?? {};
    const query = oneLine(asked.query);
    const quoted = query ? `“${query}”` : '';
    const words = quoted ? ` for ${quoted}` : '';
    const place = [asked.workspace, asked.notebook].filter(Boolean).join(' › ');
    const where = place ? ` in ${place}` : '';
    switch (read.tool) {
        case 'search_prompts':
            return `${quoted ? 'searched' : 'looked through'} your ${asked.starred ? 'starred ' : ''}chats`
                + `${words}${where}`;
        case 'search_code':
            return `${quoted ? 'searched' : 'looked through'} the ${asked.language ? `${asked.language} ` : ''}code in `
                + `your answers${words}${where}`;
        case 'search_highlights':
            return `${quoted ? 'searched' : 'read'} your ${kindWords(asked.kind ?? '').many}${words}${where}`;
        case 'search_notes':
            return quoted ? `searched your notes${words}${where}` : `looked at your newest notes${where}`;
        case 'list_conversations':
            return quoted ? `looked for conversations about ${quoted}${where}` : `listed your conversations${where}`;
        case 'get_prompt': return 'read a chat';
        case 'get_conversation': return 'read a conversation';
        case 'get_note': return 'read a note';
        case 'list_workspaces': return 'listed your workspaces';
        case 'list_notebooks': return `listed your notebooks${where}`;
        case 'list_checklists':
            if (asked.id) return 'read the checklist of an answer';
            return `looked at ${asked.state === 'all' ? 'every item of' : 'what is left on'} your checklists${words}${
                where}`;
        case 'tick_checklist_item':
            return asked.done === false ? 'unticked an item of a checklist' : 'ticked off an item of a checklist';
        default: return `used ${read.tool}`;
    }
}

/** "2 of 3 chats", or "2 chats" when that was all of them. */
function partOf(given, found, word) {
    return given < found ? `${given.toLocaleString('en-US')} of ${plural(found, word)}` : plural(given, word);
}

/** What an AI tool was given, in words: "Given 2 of 3 chats: a few lines of each", "Given the whole note". */
function aiReadGiven(read) {
    const { tool, found = 0, given = 0 } = read;
    if (!found && tool !== 'get_prompt' && tool !== 'get_note') return 'Nothing found';
    const lines = given === 1 ? 'a few lines of it' : 'a few lines of each';
    switch (tool) {
        case 'search_prompts': return `Given ${partOf(given, found, 'chat')}: ${lines}`;
        case 'search_notes': return `Given ${partOf(given, found, 'note')}: ${lines}`;
        case 'search_code': return `Given code from ${plural(given, 'chat')}`;
        case 'search_highlights': return `Given marked passages from ${plural(given, 'chat')}`;
        case 'list_conversations':
            return `Given ${partOf(given, found, 'conversation')}: their names and first questions`;
        case 'get_prompt': return 'Given the whole chat: its question and its answer';
        case 'get_note': return 'Given the whole note';
        case 'get_conversation':
            if (found === 1) return 'Given its question and its answer';
            return given < found
                ? `Given ${given.toLocaleString('en-US')} of its ${plural(found, 'question')} with their answers`
                : `Given all ${plural(found, 'question')} with their answers`;
        case 'list_workspaces':
            return found === 1 ? 'Given the name of 1 workspace and how many chats and notes it holds'
                : `Given the names of ${plural(found, 'workspace')} and how many chats and notes each holds`;
        case 'list_notebooks':
            return found === 1 ? 'Given the name of 1 notebook and how many notes it holds'
                : `Given the names of ${plural(found, 'notebook')} and how many notes each holds`;
        case 'list_checklists':
            return `Given the ${given === 1 ? 'checklist' : 'checklists'} of ${partOf(given, found, 'answer')}`;
        case 'tick_checklist_item': return 'Changed only the tick, never the answer';
        default: return `Given ${plural(given, 'chat or note', 'chats and notes')}`;
    }
}

/**
 * What you marked in those chats that went along with them, in words: "With what you marked: 1 decision and 1 dead
 * end" (the AI tool saw each passage's kind and your note); nothing when none did.
 */
function aiReadMarks(read) {
    const marks = read.marks ?? {};
    const said = [...HIGHLIGHT_KINDS, 'highlight'].filter(kind => marks[kind] > 0).map(kind => {
        const words = KIND_WORDS[kind === 'highlight' ? '' : kind];
        return plural(marks[kind], words.one, words.many);
    });
    return said.length ? `With what you marked: ${wordList(said, 'and')}` : '';
}

/** "14 reads by AI tools in the last 30 days"; with words looked for: "3 reads for “kafka”". */
function aiReadsStats(total, q = '', keepDays = 30) {
    if (q) return `${plural(total, 'read')} for “${q}”`;
    return total ? `${plural(total, 'read')} by AI tools in the last ${keepDays} days`
        : `Nothing read by AI tools in the last ${keepDays} days`;
}

/** The reads by the day they were made on this PC's clock: [{ key, label (Today, Yesterday or the day), items }]. */
function aiReadDays(items, today = localDay(), timeZone = undefined) {
    const days = [];
    for (const read of items) {
        const key = readerDayKey(read.readAt, timeZone);
        if (days.at(-1)?.key !== key) {
            const label = key === today ? 'Today' : key === shiftDay(today, -1) ? 'Yesterday'
                : readerDayLabel(read.readAt, timeZone);
            days.push({ key, label, items: [] });
        }
        days.at(-1).items.push(read);
    }
    return days;
}

/**
 * What one read was given, to open: its notes, or its chats, each by its question (what the AI tool saw), its
 * conversation's name beside the workspace; or conversations, by their names (one read once, opened on one page).
 */
function aiReadItems(read) {
    const conversation = read.tool === 'get_conversation' || read.tool === 'list_conversations';
    const chats = read.tool === 'get_conversation' ? (read.chats ?? []).slice(0, 1) : read.chats ?? [];
    return [...chats.map(c => (conversation
        ? { id: c.id, open: 'conversation', label: c.title || oneLine(c.question) || 'Untitled question',
            where: c.workspace ?? '' }
        : { id: c.id, open: 'chat', label: oneLine(c.question) || 'Untitled question',
            where: [c.title, c.workspace].filter(Boolean).join(' · ') })),
    ...(read.notes ?? []).map(n => ({ id: n.id, open: 'note', label: n.title || 'Untitled note',
        where: [n.workspace, n.notebook].filter(Boolean).join(' › ') }))];
}

/**
 * One read as a line: its time, who read and what it asked (as text: an AI tool's words never become markup), what it
 * was given, then those chats and notes to open (the first few, then Show all) and how many were deleted since.
 */
function aiReadHtml(read, timeZone = undefined) {
    const items = aiReadItems(read);
    const noun = items.every(i => i.open === 'note') ? 'note'
        : items.every(i => i.open === 'conversation') ? 'conversation' : 'chat';
    const list = items.map((item, i) => `<li class="ai-read-item"${i >= AI_READ_SHOWN ? ' hidden' : ''}><button
        type="button" class="link-btn ai-read-open" data-act="ai-open" data-open="${item.open}" data-id="${item.id}">${
        escapeHtml(item.label)}</button> <span class="ai-read-where">${escapeHtml(item.where)}</span></li>`
        .replace(/\s*\n\s*/g, ' ')).join('');
    const all = `Show all ${plural(items.length, noun)}`;
    const more = items.length > AI_READ_SHOWN
        ? `<button type="button" class="link-btn ai-read-more" data-act="ai-more" aria-expanded="false" data-all="${
            all}">${all}</button>` : '';
    const gone = read.gone > 0 ? `<p class="ai-read-gone">${read.gone === 1 ? '1 of them was'
        : `${read.gone.toLocaleString('en-US')} of them were`} deleted since</p>` : '';
    const marks = aiReadMarks(read);
    return `<li class="ai-read" data-read="${read.id}"><p class="ai-read-what"><time class="ai-read-time" datetime="${
        escapeHtml(read.readAt)}">${clockTime(read.readAt, timeZone)}</time> <span><b>${escapeHtml(aiReaderName(read))
        }</b> ${escapeHtml(aiReadWhat(read))}</span></p><p class="ai-read-given">${escapeHtml(aiReadGiven(read))}</p>${
        marks ? `<p class="ai-read-marks">${escapeHtml(marks)}</p>` : ''}${
        items.length ? `<ul class="ai-read-items">${list}</ul>` : ''}${more}${gone}</li>`;
}

/** A day of reads: its name as a heading over them. */
function aiReadDayHtml(day, timeZone = undefined) {
    return `<section class="ai-day" aria-labelledby="ai-day-${day.key}"><h3 class="ai-day-title" id="ai-day-${
        day.key}">${escapeHtml(day.label)}</h3><ol class="ai-reads">${day.items.map(r => aiReadHtml(r, timeZone))
        .join('')}</ol></section>`;
}

function aiReadsEmptyHtml(q, keepDays = 30, cloud = cloudEdition) {
    if (q) {
        return `<div class="empty-state"><h3>No reads match “${escapeHtml(q)}”</h3>`
            + '<p>Every word must be in what the AI tool asked or in its name, in any case.</p></div>';
    }
    return '<div class="empty-state"><h3>Nothing read yet</h3>'
        + '<p>When an AI tool connected to PromptBackup, such as Claude Code or GitHub Copilot, searches or reads your '
        + 'chats and notes, it shows here: when, which tool, what it asked and which chats and notes it was given.</p>'
        + `<p>${placeNotes(cloud).aiReads(keepDays)} To keep a workspace out of their reach, `
        + 'hide it from AI tools: Edit it in the sidebar.</p></div>';
}

/** What Clear the list asks first: all of it goes, also with words looked for; the chats and notes stay. */
function aiReadsClearText(count, q = '') {
    const after = ' Your chats and notes stay as they are; the list starts again with the next read.';
    return q ? `Clear the whole list of what AI tools read (${plural(count, 'read')}), not only what was found for `
        + `“${q}”?${after}` : `Clear the list of what AI tools read (${plural(count, 'read')})?${after}`;
}

/** What the AI tools read, the newest first, by day, a page at a time; Clear the list above it. */
function renderAiReads() {
    const { items, total, keepDays } = state.result;
    el.stats.textContent = aiReadsStats(total, state.q, keepDays);
    renderSidebar();
    if (!items.length) {
        el.results.innerHTML = aiReadsEmptyHtml(state.q, keepDays);
        el.pager.replaceChildren();
        return;
    }
    const intro = document.createElement('div');
    intro.className = 'trash-intro ai-reads-intro';
    intro.innerHTML = '<p>What the AI tools connected to PromptBackup searched and read in your chats and notes, the '
        + `newest first. ${placeNotes(cloudEdition).aiReads(keepDays)}</p>`;
    intro.append(button('Clear the list', 'btn btn-outline btn-sm', clearAiReads,
        { title: 'Forget every read listed here: your chats and notes stay as they are' }));
    el.results.replaceChildren(intro);
    el.results.insertAdjacentHTML('beforeend', aiReadDays(items).map(day => aiReadDayHtml(day)).join(''));
    renderPager(total);
}

function onAiReadsClick(event) {
    const act = event.target.closest('[data-act]');
    if (!act) return;
    if (act.dataset.act === 'ai-open') {
        const id = Number(act.dataset.id);
        if (act.dataset.open === 'note') return openNote(id);
        if (act.dataset.open === 'conversation') return openReader(id);
        return openPrompt(id);
    }
    if (act.dataset.act === 'ai-more') {
        const open = act.getAttribute('aria-expanded') !== 'true';
        act.closest('.ai-read').querySelectorAll('.ai-read-item')
            .forEach((li, i) => { li.hidden = !open && i >= AI_READ_SHOWN; });
        act.setAttribute('aria-expanded', String(open));
        act.textContent = open ? 'Show fewer' : act.dataset.all;
    }
}

/** Empties the list after asking (the chats and notes stay); the keys go back to the search box. */
async function clearAiReads() {
    const count = state.aiReads?.count ?? state.result?.total ?? 0;
    if (!await confirmDialog(aiReadsClearText(count, state.q), 'Clear the list')) return;
    let cleared;
    try {
        ({ cleared } = await api.clearAiReads());
    } catch (e) {
        return toast(e.message, 'error');
    }
    toast(`Cleared ${plural(cleared, 'read')}: your chats and notes stay as they are`);
    state.aiReads = { count: 0, keepDays: state.aiReads?.keepDays ?? 30 };
    state.page = 0;
    await runSearch();
    el.q.focus();
}

/** Looks again how many reads there are; when that changed, the list on screen (else the sidebar) shows the new. */
async function refreshAiReads() {
    const before = state.aiReads?.count;
    state.aiReads = await api.aiReadSummary().catch(() => state.aiReads);
    if (state.aiReads?.count === before) return;
    if (state.view === 'ai-reads') await runSearch();
    else renderSidebar();
}

// ---------------------------------------------------------------- stars

const starWrites = new Map(); // answer id -> its latest star request, so quick clicks reach PromptBackup in order

/**
 * Stars or unstars an answer. Its star buttons and the sidebar counts change at once and go back if PromptBackup
 * refuses; in the Starred view an unstarred card stays, dimmed, until the next search, so a slip is one click to undo.
 */
async function setStar(id, starred, workspaceId) {
    const show = on => {
        document.querySelectorAll(`.star-btn[data-id="${id}"]`).forEach(b => {
            b.setAttribute('aria-pressed', String(on));
            b.title = on ? STAR_TITLE.on : STAR_TITLE.off;
            const label = b.querySelector('.label');
            if (label) label.textContent = on ? 'Starred' : 'Star';
            b.classList.remove('pop');
            if (on) {
                void b.offsetWidth; // restart the animation
                b.classList.add('pop');
            }
        });
        el.results.querySelector(`.card[data-id="${id}"]`)?.classList.toggle('unstarred', state.starred && !on);
        const item = state.result?.items.find(i => i.id === id);
        if (item) item.starredAt = on ? (item.starredAt ?? new Date().toISOString()) : null;
        if (state.everything?.workspaceOf.has(id)) state.everything.starred[on ? 'add' : 'delete'](id);
        const ws = state.workspaces.find(w => w.id === workspaceId);
        if (ws) {
            ws.starredCount = Math.max(0, (ws.starredCount ?? 0) + (on ? 1 : -1));
            renderSidebar();
        }
    };
    show(starred);
    const write = (starWrites.get(id) ?? Promise.resolve()).catch(() => {})
        .then(() => starred ? api.starPrompt(id) : api.unstarPrompt(id));
    starWrites.set(id, write);
    try {
        await write;
    } catch (e) {
        show(!starred);
        toast(e.message, 'error');
    } finally {
        if (starWrites.get(id) === write) starWrites.delete(id);
    }
}

/**
 * Whether the list on screen is the Starred list in your order with nothing left out (no words, no other filter), so
 * its chats can move up and down: in a list that leaves some out, a move would pass chats that are not on screen.
 */
function starOrderShown(s) {
    return s.view === 'prompts' && Boolean(s.starred) && !s.q && !s.model && !s.source && !s.tags.length && !s.from
        && !s.to && !s.contains.length && (s.sort === 'auto' || s.sort === 'custom');
}

/**
 * A starred chat's Move up and Move down, at {@code at} (0 = the top) of the {@code total} in the list, dimmed at the
 * ends, with their keys on them for a screen reader.
 */
function orderButtonsHtml(id, at, total, mac = MAC) {
    const button = (act, way, arrow, keys, end, edge) => `<button type="button" class="icon-btn order-btn"
        data-act="${act}" aria-label="Move answer #${id} ${way}" aria-keyshortcuts="${keys}"
        title="Move ${way} (${mac ? '⌥' : 'Alt+'}${arrow}); with Shift, to the ${edge}"${
        end ? ' aria-disabled="true"' : ''}>${ICONS[way]}</button>`;
    return `<span class="order-btns">${button('star-up', 'up', '↑', 'Alt+ArrowUp', at === 0, 'top')}${
        button('star-down', 'down', '↓', 'Alt+ArrowDown', at >= total - 1, 'bottom')}</span>`;
}

/** What a screen reader hears after a move: where the chat is now, or that it can go no further that way. */
function starMovedText(to, from, place) {
    if (place.position === from) return to === 'up' || to === 'top' ? 'Already at the top' : 'Already at the bottom';
    const moved = { up: 'Moved up', down: 'Moved down', top: 'Moved to the top', bottom: 'Moved to the bottom' }[to];
    return `${moved}: ${place.position} of ${place.total}`;
}

/** The page (0 = the first) that shows the chat at this place of the list. */
function starPage(position) {
    return Math.floor((position - 1) / PAGE_SIZE);
}

/** A short message for a screen reader, through the list's status line (said again when it is the same). */
function sayInList(text) {
    el.listStatus.textContent = '';
    setTimeout(() => { el.listStatus.textContent = text; }, 50);
}

let starMoving = false; // one move at a time: a key held down waits for the list to catch up
let listQuiet = null; // the timer that lets the list speak again after a move

/**
 * Which control of a chat drawn again gets the keyboard back after a move from the keyboard: the one it was on (the
 * checkbox, or a button by what it does), else the arrow pressed.
 */
function cardFocusSelector(element, act) {
    if (element?.matches?.('input.sel')) return 'input.sel';
    const was = element?.dataset?.act;
    return `button[data-act="${/^[a-z-]+$/.test(was ?? '') ? was : act}"]`;
}

/**
 * A card's Move up or Move down (with Shift, to the top or the bottom), from the keyboard or not; {@code focusOn}: the
 * control of the chat that has the keyboard afterwards. At an end it only says so; otherwise the chat moves in the
 * list on screen.
 */
function orderMove(card, act, shift, keyboard = false, focusOn = `button[data-act="${act}"]`) {
    const button = card.querySelector(`[data-act="${act}"]`);
    if (!button) return;
    const up = act === 'star-up';
    if (button.getAttribute('aria-disabled') === 'true') {
        sayInList(up ? 'Already at the top' : 'Already at the bottom');
        return;
    }
    const from = state.page * PAGE_SIZE + [...el.results.querySelectorAll('.card')].indexOf(card) + 1;
    moveStar(Number(card.dataset.id), shift ? (up ? 'top' : 'bottom') : (up ? 'up' : 'down'), from, focusOn, keyboard);
}

/**
 * Moves a chat of the Starred list on screen (its workspace's, or every workspace's) and shows the list again at the
 * page it went to, with the keyboard on the same button of it and a ring that fades round it. The redraw takes away
 * the button that had the keyboard, so the browser would not show the focus ring on the new one: a move made from the
 * keyboard asks for it. The list redraws without reading every card aloud again: the status line says where it went.
 */
async function moveStar(id, to, from, focusOn, keyboard) {
    if (starMoving) return;
    starMoving = true;
    clearTimeout(listQuiet);
    el.results.setAttribute('aria-live', 'off');
    el.stats.setAttribute('aria-live', 'off');
    try {
        const place = await api.moveStar(id, to, state.workspaceId);
        state.page = starPage(place.position);
        await runSearch({ keepSelection: true });
        const card = el.results.querySelector(`.card[data-id="${id}"]`);
        card?.querySelector(focusOn)?.focus({ focusVisible: keyboard });
        card?.classList.add('moved');
        card?.addEventListener('animationend', () => card.classList.remove('moved'), { once: true });
        sayInList(starMovedText(to, from, place));
    } catch (e) {
        toast(e.message, 'error');
    } finally {
        starMoving = false;
        listQuiet = setTimeout(() => {
            el.results.setAttribute('aria-live', 'polite');
            el.stats.setAttribute('aria-live', 'polite');
        }, 400);
    }
}

function updateBulk() {
    const count = state.selected.size;
    const many = state.everything !== null; // the whole search, beyond this page
    const n = count.toLocaleString('en-US');
    el.deleteSelected.disabled = count === 0;
    el.deleteSelected.querySelector('.label').textContent = count ? `Delete selected (${n})` : 'Delete selected';
    el.exportSelected.disabled = count === 0;
    el.exportSelected.querySelector('.label').textContent = count ? `Export selected (${n})` : 'Export selected';
    el.continueSelected.disabled = count === 0 || many;
    el.continueSelected.querySelector('.label').textContent = count && !many ? `Continue in new chat (${n})`
        : 'Continue in new chat';
    el.continueSelected.title = many ? 'Continue in new chat takes the chats of one page: select them there'
        : 'Copy the selected items as one message, to carry on in a new chat in any AI tool';
    el.moveSelected.disabled = count === 0;
    el.moveSelected.querySelector('.label').textContent = count ? `Move selected (${n})` : 'Move selected';
    el.tagSelected.disabled = count === 0;
    el.tagSelected.querySelector('.label').textContent = count ? `Tag selected (${n})` : 'Tag selected';
    el.compareSelected.disabled = count !== 2 || many;
    el.compareSelected.title = count === 2 && !many ? 'See the two selected answers side by side, with the differences marked'
        : 'Select two chats to see their answers side by side';
    const items = state.result?.items ?? [];
    el.selectPage.checked = items.length > 0 && items.every(item => state.selected.has(item.id));
    renderSelectAll();
}

// ---------------------------------------------------------------- select all results

/** The most chats one "Select all" takes (PromptService.MAX_MATCHING): a bigger search is acted on in rounds. */
const SELECT_ALL_MOST = 10_000;
/** Chats per request when a big selection moves (the server takes at most 1,000 at a time) or comes back. */
const MOVE_ROUND = 1000;
const RESTORE_ROUND = 500;

/**
 * The line under the buttons: once a whole page is selected, the offer to select every result of the search (the
 * first 10,000 when there are more); once taken, how many are selected, and the way back. null: nothing to say.
 * all: { total, found } of the select-all (found: how many the server gave).
 */
function selectAllLine({ onPage, total, selected, all }) {
    const count = n => n.toLocaleString('en-US');
    if (all) {
        const text = selected === total ? `All ${count(total)} results are selected.`
            : all.found < all.total && selected === all.found
                ? `The first ${count(all.found)} of ${count(all.total)} results are selected.`
                : `${count(selected)} of ${count(total)} results ${selected === 1 ? 'is' : 'are'} selected.`;
        return { text, action: 'Clear selection' };
    }
    if (onPage === 0 || selected !== onPage || total <= onPage) return null;
    return {
        text: onPage === 1 ? 'The one on this page is selected.' : `All ${count(onPage)} on this page are selected.`,
        action: total > SELECT_ALL_MOST ? `Select the first ${count(SELECT_ALL_MOST)} results`
            : `Select all ${count(total)} results`,
    };
}

/** What makes two searches the same selection-wise: everything but the page. */
function selectionKey(params) {
    return JSON.stringify({ ...params, page: undefined, size: undefined });
}

/** A delete of many chats: the starred ones stay unless keep is off. */
function deleteAllPlan(ids, starred, keep) {
    const going = keep ? ids.filter(id => !starred.has(id)) : [...ids];
    return { ids: going, kept: ids.length - going.length, label: `Delete ${plural(going.length, 'chat')}` };
}

/**
 * Runs run(chunk) for each piece of size items, one after another; progress(done, total) after each. Stops at the
 * first failure: { results (of the pieces done), error, done (items done) }.
 */
async function inChunks(list, size, run, progress = () => {}) {
    const results = [];
    let done = 0;
    for (let i = 0; i < list.length; i += size) {
        const chunk = list.slice(i, i + size);
        try {
            results.push(await run(chunk));
        } catch (error) {
            return { results, error, done };
        }
        done += chunk.length;
        progress(done, list.length);
    }
    return { results, error: null, done };
}

/** The answers of several rounds as one: the first one's other fields, the lists named in keys joined. */
function mergeResults(results, keys) {
    const merged = { ...(results[0] ?? {}) };
    for (const key of keys) merged[key] = results.flatMap(result => result[key] ?? []);
    return merged;
}

function renderSelectAll() {
    const items = state.result?.items ?? [];
    const line = state.view === 'prompts' && state.result ? selectAllLine({
        onPage: items.length, total: state.result.total, selected: state.selected.size,
        all: state.everything && { total: state.everything.total, found: state.everything.order.length },
    }) : null;
    // the line stays in the page (empty) so that screen readers hear it when it changes
    el.selectAll.classList.toggle('on', Boolean(line));
    el.selectAllText.textContent = line?.text ?? '';
    el.selectAllBtn.hidden = !line;
    if (line) el.selectAllBtn.textContent = line.action;
}

/** The cards on screen show what is selected. */
function syncCardChecks() {
    el.results.querySelectorAll('.card').forEach(card => {
        const on = state.selected.has(Number(card.dataset.id));
        card.classList.toggle('selected', on);
        const box = card.querySelector('.sel');
        if (box) box.checked = on;
    });
}

/** "Select all N results": every chat the search on screen finds (up to 10,000), whatever page shows. */
async function selectEverything() {
    if (el.selectAllBtn.getAttribute('aria-busy') === 'true') return;
    const { key, params } = state.shown;
    const { page, size, ...search } = params;
    el.selectAllBtn.setAttribute('aria-busy', 'true');
    let found;
    try {
        found = await api.matchingPrompts(search);
    } catch (e) {
        return toast(e.message, 'error');
    } finally {
        el.selectAllBtn.removeAttribute('aria-busy');
    }
    if (state.shown?.key !== key) return; // another search came meanwhile
    state.everything = {
        key, total: found.total, order: found.items.map(item => item.id),
        workspaceOf: new Map(found.items.map(item => [item.id, item.workspaceId])),
        starred: new Set(found.items.filter(item => item.starred).map(item => item.id)),
    };
    state.selected = new Set(state.everything.order);
    syncCardChecks();
    updateBulk();
}

/** A card ticked while the whole search is selected (a chat saved since, say) joins it. */
function takeIntoEverything(id) {
    const all = state.everything;
    const item = state.result?.items.find(i => i.id === id);
    if (all.workspaceOf.has(id) || !item) return;
    all.order.push(id);
    all.workspaceOf.set(id, item.workspaceId);
    if (item.starredAt) all.starred.add(id);
}

function clearSelection() {
    state.selected = new Set();
    state.everything = null;
    syncCardChecks();
    updateBulk();
}

/** The selected chats in the order of the list (the whole search's order after "Select all"). */
function selectedInOrder() {
    const order = state.everything?.order ?? (state.result?.items ?? []).map(item => item.id);
    return order.filter(id => state.selected.has(id));
}

/** A toast that stays while a long action runs: what it does (said once to screen readers), then how far it got. */
function progressToast(message, total) {
    const node = document.createElement('div');
    node.className = 'toast toast-progress';
    node.setAttribute('role', 'status');
    const text = document.createElement('span');
    text.textContent = message;
    const count = document.createElement('span');
    count.className = 'toast-count';
    count.setAttribute('aria-hidden', 'true');
    node.append(text, count);
    homeToasts();
    el.toasts.append(node);
    return {
        update: done => { count.textContent = `${done.toLocaleString('en-US')} of ${total.toLocaleString('en-US')}`; },
        close: () => node.remove(),
    };
}

/**
 * Asks before deleting chats the page doesn't show: how many, where they go, and (when some are starred) whether the
 * starred ones stay, which they do unless unticked. Resolves to deleteAllPlan's answer, or null for Cancel.
 */
function confirmDeleteAll(ids, starred) {
    return new Promise(resolve => {
        const stars = ids.filter(id => starred.has(id)).length;
        const keepDays = state.trash?.keepDays ?? 30;
        const dialog = document.createElement('dialog');
        dialog.className = 'modal narrow';
        dialog.setAttribute('role', 'alertdialog');
        dialog.setAttribute('aria-labelledby', 'delete-all-title');
        dialog.setAttribute('aria-describedby', 'delete-all-body');
        dialog.innerHTML = `<header class="modal-head"><h2 id="delete-all-title"></h2></header>
            <div class="modal-body"><p id="delete-all-body">They go to Recently deleted, where they wait ${keepDays} days
            before they are gone for good.</p>${stars ? `<label class="check-label delete-all-keep"><input type="checkbox"
            checked> Keep the ${stars === 1 ? 'starred chat' : `${plural(stars, 'starred chat')}`}</label>` : ''}</div>
            <footer class="modal-foot"></footer>`;
        dialog.querySelector('h2').textContent = `Delete ${plural(ids.length, 'chat')}?`;
        const keep = dialog.querySelector('.delete-all-keep input');
        let answer = null;
        const ok = button('', 'btn btn-danger', () => {
            answer = deleteAllPlan(ids, starred, keep?.checked ?? false);
            dialog.close();
        });
        const show = () => {
            const plan = deleteAllPlan(ids, starred, keep?.checked ?? false);
            ok.textContent = plan.label;
            ok.disabled = plan.ids.length === 0;
        };
        keep?.addEventListener('change', show);
        show();
        dialog.querySelector('.modal-foot').append(button('Cancel', 'btn btn-outline', () => dialog.close()), ok);
        dialog.addEventListener('close', () => { dialog.remove(); resolve(answer); });
        document.body.append(dialog);
        dialog.showModal();
        (ok.disabled ? keep : ok).focus();
    });
}

/** Delete of a whole search: asked first (the page shows only some of them), then Undo as for any delete. */
async function deleteEverything() {
    const plan = await confirmDeleteAll(selectedInOrder(), state.everything.starred);
    if (!plan?.ids.length) return;
    const progress = progressToast(`Deleting ${plural(plan.ids.length, 'chat')}…`, plan.ids.length);
    let moved;
    try {
        moved = (await api.bulkDeletePrompts(plan.ids)).deleted;
    } catch (e) {
        return toast(e.message, 'error');
    } finally {
        progress.close();
    }
    clearSelection();
    undoToast(deletedMessage(moved) + (plan.kept ? `; kept ${plural(plan.kept, 'starred chat')}` : ''),
        () => restoreChats(plan.ids));
    await refreshAll();
    el.selectPage.focus();
}

/** Moves in rounds of 1,000 (what the server takes at a time); the answers read as one. */
async function moveInRounds(ids, target, wholeThread, progress) {
    if (ids.length <= MOVE_ROUND) return api.movePrompts(ids, { ...target, wholeThread });
    let to = target;
    const { results, error, done } = await inChunks(ids, MOVE_ROUND, async chunk => {
        const result = await api.movePrompts(chunk, { ...to, wholeThread });
        to = { workspaceId: result.workspaceId }; // a new workspace is made once
        return result;
    }, progress);
    if (error && !results.length) throw error;
    if (error) toast(`Stopped after ${plural(done, 'chat')}: ${error.message}`, 'error');
    return mergeResults(results, ['moved', 'alreadyThere', 'duplicates', 'missing']);
}

function renderPager(total) {
    const pages = Math.ceil(total / PAGE_SIZE);
    if (pages <= 1) {
        el.pager.replaceChildren();
        return;
    }
    const info = document.createElement('span');
    info.textContent = `Page ${state.page + 1} of ${pages}`;
    const go = page => () => {
        state.page = page;
        runSearch({ keepSelection: true });
        window.scrollTo({ top: 0, behavior: 'smooth' });
    };
    const prev = button('‹ Prev', 'btn btn-outline btn-sm', go(state.page - 1));
    const next = button('Next ›', 'btn btn-outline btn-sm', go(state.page + 1));
    prev.disabled = state.page === 0;
    next.disabled = state.page >= pages - 1;
    el.pager.replaceChildren(prev, info, next);
}

// ---------------------------------------------------------------- conversations

/**
 * When a conversation went on, in the reader's own days: one day with its times ("Dec 6, 2026, 10:02 AM – 1:40 PM",
 * one time for a single moment), several days without them ("Nov 2 – Dec 6, 2026"). The page uses the PC's own time
 * zone; {@code timeZone} is for the tests.
 */
function conversationSpan(startedAt, lastAt, timeZone = undefined) {
    const start = new Date(startedAt);
    const last = new Date(lastAt);
    const day = new Intl.DateTimeFormat('en-US', { timeZone, year: 'numeric', month: 'numeric', day: 'numeric' });
    const oneDay = day.format(start) === day.format(last);
    return new Intl.DateTimeFormat('en-US', oneDay
        ? { timeZone, month: 'short', day: 'numeric', year: 'numeric', hour: 'numeric', minute: '2-digit' }
        : { timeZone, month: 'short', day: 'numeric', year: 'numeric' }).formatRange(start, last);
}

/**
 * Largest first: "2.4 MB · 3 files", the space a conversation takes (its questions and answers, plus the stored files
 * its chats show, each once); blank in the other orders, which don't work it out.
 */
function conversationSizeText(c) {
    if (c.bytes == null) return '';
    return c.files > 0 ? `${formatBytes(c.bytes)} · ${plural(c.files, 'file')}` : formatBytes(c.bytes);
}

/**
 * A conversation card's inside: its name (a session, or a conversation without one, goes by its first question), the
 * space it takes (in Largest first), how many questions, the AI tool, when it went on and how many answers are starred;
 * Open shows its first question and Last question its last one, both described by the name.
 */
/** {@code tidy}: in Tidy up, { picked }: the card starts with a box to tick, named by the conversation. */
function conversationCardHtml(c, timeZone = undefined, tidy = null) {
    const conversation = c.kind === 'conversation';
    const title = conversation ? String(c.title ?? '').trim() : '';
    const name = title || c.question || 'Untitled question';
    const nameId = `conv-${c.firstId}`;
    const starred = c.starred > 0 ? `${c.starred.toLocaleString('en-US')} starred` : '';
    const pinned = Boolean(c.pinnedAt);
    const pin = pinButtonState(pinned);
    return `
        <div class="card-head">
            ${tidy ? `<input type="checkbox" class="tidy-pick" data-act="tidy-pick" aria-label="Select" aria-describedby="${
                nameId}"${tidy.picked ? ' checked' : ''}>` : ''}
            ${wsChipHtml(c.workspace)}
            <span class="card-meta">${meta(c.kind === 'session' ? 'Session' : '', conversationSizeText(c),
                plural(c.questions, 'question'), toolName(c.source), conversationSpan(c.startedAt, c.lastAt, timeZone),
                starred)}</span>
            ${c.tags?.length ? `<span class="card-tags">${chips(c.tags)}</span>` : ''}
            <span class="card-actions">
                <button type="button" class="text-btn" data-act="open-first" aria-describedby="${nameId}">Open</button>
                ${c.questions > 1 ? `<button type="button" class="btn btn-outline btn-sm" data-act="open-last" aria-describedby="${nameId}">Last question</button>` : ''}
                <button type="button" class="text-btn" data-act="tag-conv" aria-describedby="${nameId}">Tag</button>
                <button type="button" class="text-btn pin-btn" data-act="pin-conv" data-id="${c.firstId}"
                    aria-pressed="${pinned}" aria-describedby="${nameId}" title="${escapeHtml(pin.title)}">${
                    pin.label}</button>
            </span>
        </div>
        <div class="card-title conv-name" id="${nameId}" data-act="open-first">${
            pinned ? topPinnedMark() : ''}${conversation
            ? `${ICONS.conversation}<span class="sr-only">Conversation: </span>` : ''}<span class="conv-name-text">${
            escapeHtml(name)}</span></div>
        ${title && c.question ? `<div class="conv-first" data-act="open-first"><span class="sr-only">First question: </span><span class="conv-first-text">${escapeHtml(c.question)}</span></div>` : ''}`;
}

function conversationCard(c) {
    const card = document.createElement('article');
    card.className = `card conv-card${wsEdgeClass(wsColorOf(c.workspace))}`;
    card.dataset.first = c.firstId;
    card.dataset.last = c.lastId;
    card.dataset.questions = c.questions;
    if (c.chatIds) card.dataset.chats = c.chatIds.join(',');
    card.innerHTML = conversationCardHtml(c, undefined, state.tidy && c.chatIds
        ? { picked: c.chatIds.every(id => state.tidyPick.chats.has(id)) } : null);
    return card;
}

/** "1,234 conversations for “kafka” in shop-api": how many, which words and where. */
function conversationStats({ total, q, workspace }) {
    return plural(total, 'conversation') + (q ? ` for “${q}”` : '') + (workspace ? ` in ${workspace}` : '');
}

function conversationsEmptyHtml({ q, workspace }) {
    if (!q) {
        return `<div class="empty-state"><h3>No conversations ${workspace ? 'in this workspace ' : ''}yet</h3>
            <p>Every chat you back up shows up here once, in its conversation: a ChatGPT or Claude conversation you
            imported, a Claude Code session, or the questions you asked one AI tool less than an hour apart.</p>
            ${workspace ? `<div class="suggestions">${suggestion('Conversations from every workspace', 'all')}</div>`
                : ''}</div>`;
    }
    return `<div class="empty-state"><h3>No conversation matches “${escapeHtml(q)}”</h3>
        <p>Every word must be in a conversation's name or its first question, in any case.
        To find the words in every question and answer, search your chats.</p>
        <div class="suggestions">${suggestion(`Search the chats for “${q}”`, 'search-chats')}
            ${workspace ? suggestion('Search every workspace', 'all') : ''}</div></div>`;
}

function renderConversations() {
    const { items, total } = state.result;
    const workspace = state.workspaceId ? workspaceName(state.workspaceId) : '';
    el.stats.textContent = state.tidy ? tidyStats({ total, q: state.q, workspace, ...state.tidy })
        : conversationStats({ total, q: state.q, workspace });
    renderSidebar();
    if (state.tidy) renderTidyPick();
    if (!items.length) {
        el.results.innerHTML = state.tidy ? tidyEmptyHtml({ q: state.q, workspace, ...state.tidy })
            : conversationsEmptyHtml({ q: state.q, workspace });
        el.pager.replaceChildren();
        return;
    }
    el.results.replaceChildren(...items.map(conversationCard));
    const pattern = codePattern(state.q); // the words looked for, in any case
    if (pattern) el.results.querySelectorAll('.conv-name-text, .conv-first-text').forEach(n => highlight(n, pattern));
    renderPager(total);
}

/** A conversation of several questions opens on one page, at its first question or its last; a question alone opens. */
function onConversationCardClick(event, card) {
    const act = event.target.closest('[data-act]')?.dataset.act;
    if (act === 'tidy-pick') return pickTidy(card, event.target.checked);
    if (act === 'tag-conv') return tagConversation(card);
    if (act === 'pin-conv') {
        const pin = event.target.closest('.pin-btn');
        return setConversationPinned(Number(card.dataset.first), pin.getAttribute('aria-pressed') !== 'true');
    }
    if (act !== 'open-first' && act !== 'open-last') return;
    // a click on the name opens the conversation, but selecting some of its text doesn't
    if (!event.target.closest('button') && String(window.getSelection() ?? '')) return;
    const last = act === 'open-last';
    const id = Number(last ? card.dataset.last : card.dataset.first);
    if (Number(card.dataset.questions) > 1) openReader(id, { last });
    else openPrompt(id);
}

// ---------------------------------------------------------------- tidy up

/** Tidy up as the address says it (tidy=1, most=N, quiet=M), or null; a number not offered falls back to its default. */
function readTidy(p) {
    if (p.get('tidy') !== '1') return null;
    const most = Number(p.get('most'));
    const quiet = Number(p.get('quiet'));
    return { most: TIDY_MOST.includes(most) ? most : TIDY_DEFAULT.most,
        quiet: TIDY_QUIET.includes(quiet) ? quiet : TIDY_DEFAULT.quiet };
}

/** The address's part for Tidy up: tidy=1, then the choices that are not the defaults. */
function tidyUrlParams(tidy) {
    if (!tidy) return [];
    const p = [['tidy', '1']];
    if (tidy.most !== TIDY_DEFAULT.most) p.push(['most', String(tidy.most)]);
    if (tidy.quiet !== TIDY_DEFAULT.quiet) p.push(['quiet', String(tidy.quiet)]);
    return p;
}

/** What the conversations list asks the server for; in Tidy up its two choices too. */
function conversationParams(s) {
    return { q: s.q, workspaceId: s.workspaceId, sort: s.order, page: s.page, size: PAGE_SIZE,
        ...(s.tidy ? { atMost: s.tidy.most, quietMonths: s.tidy.quiet } : {}) };
}

/** Nothing ticked yet, for the list {@code key} (its selectionKey: another page of it keeps what was ticked). */
function emptyTidyPick(key = '') {
    return { key, chats: new Set(), conversations: 0, all: false };
}

/** What is ticked with one more conversation ({@code on}) or one fewer: a conversation is ticked as all its chats. */
function tidyPicked(pick, ids, on) {
    const was = ids.length > 0 && ids.every(id => pick.chats.has(id));
    if (!ids.length || on === was) return pick;
    const chats = new Set(pick.chats);
    for (const id of ids) {
        if (on) chats.add(id);
        else chats.delete(id);
    }
    return { ...pick, chats, conversations: pick.conversations + (on ? 1 : -1), all: false };
}

/** "3 of 12 conversations are selected (5 chats)."; nothing ticked: nothing to say. */
function tidyPickText({ conversations, chats, total, all = false }) {
    if (!conversations) return '';
    const n = conversations.toLocaleString('en-US');
    const what = `(${plural(chats, 'chat')})`;
    if (conversations === total) {
        return total === 1 ? `The 1 conversation is selected ${what}.` : `All ${n} conversations are selected ${what}.`;
    }
    if (all) {
        return `The first ${n} of ${plural(total, 'conversation')} are selected ${what}: act on them, then select the rest.`;
    }
    return `${n} of ${plural(total, 'conversation')} ${conversations === 1 ? 'is' : 'are'} selected ${what}.`;
}

/** The words of the Select all button: everything found ({@code total}), or the way back once all are ticked. */
function tidyAllLabel(total, all) {
    if (all) return 'Clear selection';
    return total === 1 ? 'Select the 1 conversation' : `Select all ${plural(total, 'conversation')}`;
}

/** "12 conversations of at most 2 questions with nothing new for 6 months for “kafka” in shop-api" */
function tidyStats({ total, q, workspace, most, quiet }) {
    return `${plural(total, 'conversation')} of at most ${plural(most, 'question')} with nothing new for ${
        plural(quiet, 'month')}` + (q ? ` for “${q}”` : '') + (workspace ? ` in ${workspace}` : '');
}

/** Tidy up found nothing: what it looks for, what it always leaves out, and how to find more. */
function tidyEmptyHtml({ q, workspace, most, quiet }) {
    return `<div class="empty-state"><h3>Nothing to tidy up${workspace ? ' in this workspace' : ''}</h3>
        <p>No conversation ${q ? `matching “${escapeHtml(q)}” ` : ''}of at most ${plural(most, 'question')} has gone
        ${plural(quiet, 'month')} without anything new. Those with a starred answer, pinned ones, and those with a note
        kept from them, a highlight, a checklist item left to do or a reminder are always left out.</p>
        <p>To find more, allow more questions or fewer months.</p></div>`;
}

/** How Delete asks first: what goes, and that it waits in Recently deleted. */
function tidyDeleteQuestion(conversations, chats, keepDays) {
    return `Delete ${plural(conversations, 'conversation')} (${plural(chats, 'chat')})? They go to Recently deleted, `
        + `where they wait ${keepDays} days before they are gone for good.`;
}

/** "Moved 3 conversations (5 chats) to Recently deleted" (the chats said only when they are more). */
function tidyDeletedMessage(conversations, chats) {
    return `Moved ${plural(conversations, 'conversation')}${chats !== conversations ? ` (${plural(chats, 'chat')})` : ''}`
        + ' to Recently deleted';
}

/** The Tidy up button, bar and menus as the state says. */
function syncTidy() {
    const on = Boolean(state.tidy);
    el.tidyBtn.hidden = state.view !== 'conversations';
    el.tidyBtn.setAttribute('aria-pressed', String(on));
    el.tidyBar.hidden = !on;
    if (on) {
        el.tidyMost.value = String(state.tidy.most);
        el.tidyQuiet.value = String(state.tidy.quiet);
    }
}

/** The line and the buttons of the Tidy up bar for what is ticked. */
function renderTidyPick() {
    const pick = state.tidyPick;
    const total = state.result?.total ?? 0;
    el.tidyPicked.textContent = tidyPickText({ conversations: pick.conversations, chats: pick.chats.size, total,
        all: pick.all });
    const none = pick.chats.size === 0;
    const n = pick.conversations.toLocaleString('en-US');
    el.tidyDelete.disabled = el.tidyMove.disabled = none;
    el.tidyDelete.querySelector('.label').textContent = none ? 'Delete selected' : `Delete selected (${n})`;
    el.tidyMove.querySelector('.label').textContent = none ? 'Move selected' : `Move selected (${n})`;
    el.tidyAll.textContent = tidyAllLabel(total, pick.all);
    el.tidyAll.disabled = total === 0;
}

/** The boxes of the cards shown, ticked as the selection says. */
function tickTidyCards() {
    for (const card of el.results.querySelectorAll('.conv-card[data-chats]')) {
        const box = card.querySelector('.tidy-pick');
        if (box) box.checked = card.dataset.chats.split(',').map(Number).every(id => state.tidyPick.chats.has(id));
    }
}

/** A conversation's box ticked or unticked. */
function pickTidy(card, on) {
    const ids = (card.dataset.chats ?? '').split(',').filter(Boolean).map(Number);
    state.tidyPick = tidyPicked(state.tidyPick, ids, on);
    renderTidyPick();
}

/** Select all: every chat of the conversations found, whole conversations, at most 10,000; once more: none. */
async function selectAllTidy() {
    const key = state.tidyPick.key;
    if (state.tidyPick.all) {
        state.tidyPick = emptyTidyPick(key);
    } else {
        const { q, workspaceId, atMost, quietMonths } = conversationParams(state);
        let found;
        try {
            found = await api.tidyChatIds({ q, workspaceId, atMost, quietMonths });
        } catch (e) {
            return toast(e.message, 'error');
        }
        if (state.tidyPick.key !== key) return; // the list changed meanwhile
        state.tidyPick = { key, chats: new Set(found.chatIds), conversations: found.conversations, all: true };
    }
    tickTidyCards();
    renderTidyPick();
}

/** Delete of what is ticked: asked first, then in rounds of TIDY_ROUND chats, with Undo as for any delete. */
async function deleteTidy() {
    const pick = state.tidyPick;
    const ids = [...pick.chats];
    if (!ids.length) return;
    const keepDays = state.trash?.keepDays ?? 30;
    if (!await confirmDialog(tidyDeleteQuestion(pick.conversations, ids.length, keepDays),
        `Delete ${plural(pick.conversations, 'conversation')}`)) return;
    const progress = ids.length > TIDY_ROUND ? progressToast(`Deleting ${plural(ids.length, 'chat')}…`, ids.length)
        : null;
    const { results, error, done } = await inChunks(ids, TIDY_ROUND, chunk => api.bulkDeletePrompts(chunk),
        moved => progress?.update(moved));
    progress?.close();
    if (!results.length) return toast(error.message, 'error');
    const gone = ids.slice(0, done);
    const deleted = results.reduce((n, result) => n + result.deleted, 0);
    state.tidyPick = emptyTidyPick(pick.key);
    undoToast(error ? deletedMessage(deleted) : tidyDeletedMessage(pick.conversations, deleted),
        () => restoreChats(gone));
    if (error) toast(`Stopped after ${plural(done, 'chat')}: ${error.message}`, 'error');
    await refreshAll();
    el.tidyAll.focus();
}

/** Move of what is ticked to another workspace: the usual Move, in rounds, with Undo. */
function moveTidy() {
    const pick = state.tidyPick;
    const ids = [...pick.chats];
    if (!ids.length) return;
    const where = state.workspaceId ? workspaceName(state.workspaceId) : '';
    openMove({
        count: ids.length,
        now: where ? `Now in <b>${escapeHtml(where)}</b>` : `${plural(pick.conversations, 'conversation')} from Tidy up`,
        current: new Set(state.workspaceId ? [state.workspaceId] : []),
        suggestFrom: ids,
        load: async () => ({ ids }),
        done: async result => {
            state.tidyPick = emptyTidyPick(pick.key);
            await afterMove(result);
            el.tidyAll.focus();
        },
    });
}

// ---------------------------------------------------------------- pin to top

/** The words of the button that pins a conversation to the top, or unpins it (pressed). */
function pinButtonState(on) {
    return on ? { label: 'Pinned to top', title: 'Listed under Pinned in the sidebar: press to unpin it' }
        : { label: 'Pin to top', title: 'Pin this conversation to the top: listed under Pinned in the sidebar, one '
            + 'click away, and first among the conversations of its workspace' };
}

/** What is said once a chat's conversation ({@code chats}: how many chats it has) is pinned to the top, or unpinned. */
function pinnedToTopText(chats, on) {
    const what = chats > 1 ? 'This conversation' : 'This chat';
    return on ? `${what} is pinned to the top: it's under Pinned in the sidebar`
        : `${what} is no longer pinned to the top`;
}

/** The name the sidebar lists a pinned conversation by: its own, else its first question's first line. */
function pinnedName(item) {
    const title = String(item.title ?? '').trim();
    if (title) return title;
    return String(item.question ?? '').trim().split('\n')[0].trim() || 'Untitled question';
}

/** A pinned conversation's tooltip in the sidebar: its whole name, then its workspace and how many questions. */
function pinnedSideTitle(item) {
    return `${pinnedName(item)}\n${[item.workspace, plural(item.questions, 'question')].join(' · ')}`;
}

/**
 * Where a pinned conversation opens: where it was being read on this PC (the place Continue reading keeps, in
 * {@code saved}), else on one page at its last question; a chat alone in the open chat.
 */
function pinnedOpening(item, saved) {
    const reader = item.questions > 1;
    const place = saved?.places?.[reader ? `read:${item.firstId}` : `chat:${item.firstId}`] ?? null;
    if (!reader) return { reader, id: item.firstId, last: false, resume: place };
    return place ? { reader, id: place.id, last: false, resume: place }
        : { reader, id: item.lastId, last: true, resume: null };
}

/** On a conversation card: it is pinned to the top, with the same words for a screen reader. */
function topPinnedMark() {
    return `<span class="top-pinned-mark" title="Pinned to top">${ICONS.top}`
        + '<span class="sr-only">Pinned to top. </span></span>';
}

/** The button that pins the conversation of chat {@code id} to the top (T), or unpins it; aria-pressed while it is. */
function pinButton(id, on, className = 'btn btn-outline') {
    const words = pinButtonState(on);
    return button(words.label, `${className} pin-btn`,
        e => setConversationPinned(id, e.currentTarget.getAttribute('aria-pressed') !== 'true'),
        { 'aria-pressed': String(on), 'data-id': id, title: words.title, 'aria-keyshortcuts': 'T' }, 'top');
}

/** Every button for chat {@code id}'s conversation on the page shows whether it is pinned to the top. */
function syncPinButtons(id, on) {
    const words = pinButtonState(on);
    document.querySelectorAll(`.pin-btn[data-id="${id}"]`).forEach(b => {
        b.setAttribute('aria-pressed', String(on));
        b.title = words.title;
        (b.querySelector('.label') ?? b).textContent = words.label;
    });
}

/**
 * Pins the conversation of chat {@code id} to the top (nothing asked: Undo) or unpins it: the buttons, the sidebar's
 * Pinned list and the conversations list follow, and a card that moved keeps the keys on its button.
 */
async function setConversationPinned(id, on) {
    const card = document.activeElement?.closest?.('.conv-card');
    let done;
    try {
        done = await (on ? api.pinChat(id) : api.unpinChat(id));
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    syncPinButtons(id, on);
    state.pinned = await api.pinnedConversations().catch(() => state.pinned);
    if (state.view === 'conversations') await runSearch({ keepSelection: true });
    else renderSidebar();
    if (card && !card.isConnected) {
        el.results.querySelector(`.conv-card[data-first="${card.dataset.first}"] .pin-btn`)?.focus();
    }
    if (on) undoToast(pinnedToTopText(done.chats, true), () => setConversationPinned(id, false));
    else toast(pinnedToTopText(done.chats, false));
}

/** A conversation under Pinned in the sidebar: a click (or Enter) opens it, its × unpins it. */
function onPinnedClick(event) {
    const item = event.target.closest('.side-item');
    const pinned = item && state.pinned?.items?.find(p => p.firstId === Number(item.dataset.pinned));
    if (!pinned) return;
    if (event.target.closest('[data-action="unpin"]')) return unpinFromSidebar(item, pinned);
    const move = event.target.closest('[data-action="pin-up"], [data-action="pin-down"]');
    if (move) return movePinnedFrom(move, pinned, event.shiftKey, event.detail === 0);
    openPinned(pinned);
}

/** Unpinned from the sidebar: the keys go on to the next pinned one (or the one before), else to the search box. */
async function unpinFromSidebar(item, pinned) {
    const next = item.nextElementSibling ?? item.previousElementSibling;
    await setConversationPinned(pinned.firstId, false);
    (el.pinnedList.querySelector(`.side-item[data-pinned="${next?.dataset.pinned}"]`) ?? el.q).focus();
}

/** The sidebar's Pinned list loaded again, as when a pinned conversation was renamed; the sidebar follows. */
async function refreshPinned() {
    state.pinned = await api.pinnedConversations().catch(() => state.pinned);
    renderSidebar();
}

/** Opens a pinned conversation where it was being read, else at its last question (a chat alone: the chat). */
function openPinned(pinned) {
    const o = pinnedOpening(pinned, storedReading());
    if (o.reader) return openReader(o.id, { last: o.last, resume: o.resume });
    return openPrompt(o.id, { resume: o.resume, focusTitle: true });
}

// ---------------------------------------------------------------- the Pinned list in your own order

/** What "Newest first" says once the Pinned list is back in the order of the pins. */
const PINNED_NEWEST_TEXT = 'The pinned conversations are back in the order you pinned them, the newest first';

/**
 * A pinned conversation's Move up and Move down in the sidebar, at {@code at} (0 = the top) of the {@code total}
 * pinned, dimmed at the ends, with their keys on them for a screen reader; {@code action} names the list ("pin", or
 * "ws" for the workspaces).
 */
function pinOrderButtonsHtml(name, at, total, mac = MAC, action = 'pin') {
    const button = (way, arrow, keys, end, edge) => `<button class="icon-btn" data-action="${action}-${way}" `
        + `title="Move ${way} (${mac ? '⌥' : 'Alt+'}${arrow}); with Shift, to the ${edge}" `
        + `aria-label="Move ${escapeHtml(name)} ${way}" aria-keyshortcuts="${keys}"${
            end ? ' aria-disabled="true"' : ''}>${ICONS[way]}</button>`;
    return button('up', '↑', 'Alt+ArrowUp', at === 0, 'top')
        + button('down', '↓', 'Alt+ArrowDown', at >= total - 1, 'bottom');
}

/** Where a move takes the conversation at {@code at} (0 = the top) of {@code total}: up, down, top or bottom. */
function pinnedTarget(at, total, way) {
    if (way === 'top') return 0;
    if (way === 'bottom') return total - 1;
    return Math.min(Math.max(at + (way === 'up' ? -1 : 1), 0), total - 1);
}

/** The ids in their new order: the one at {@code from} taken out and put at {@code to}. */
function pinnedReordered(ids, from, to) {
    const order = ids.slice();
    order.splice(to, 0, ...order.splice(from, 1));
    return order;
}

/** Whether a drop over an entry goes after it: the pointer is over its lower half. */
function pinnedDropAfter(rect, y) {
    return y > rect.top + rect.height / 2;
}

/** The place a conversation dragged from {@code from} takes, dropped before (or after) the one at {@code over}. */
function pinnedDropPlace(from, over, after) {
    const at = over + (after ? 1 : 0);
    return at > from ? at - 1 : at;
}

/**
 * What a screen reader hears after a move ({@code way}: up, down, top, bottom, or drag) from place {@code from} to
 * {@code position} (1 = the top) of {@code total}: where it is now, or that it can go no further that way.
 */
function pinMovedText(way, from, position, total) {
    if (way === 'drag') return `Moved to ${position} of ${total}`;
    return starMovedText(way, from, { position, total });
}

/** Whether the Pinned list is in an order of its own: not the newest pin first, as "Newest first" would put it. */
function pinsInOwnOrder(items) {
    const newest = items.slice().sort((a, b) => (Date.parse(b.pinnedAt) || 0) - (Date.parse(a.pinnedAt) || 0)
        || b.firstId - a.firstId);
    return items.some((p, i) => p.firstId !== newest[i].firstId);
}

/** The Pinned list loaded again; the conversations list follows it (the pinned ones first, in its order). */
async function showPinnedAgain() {
    state.pinned = await api.pinnedConversations().catch(() => state.pinned);
    if (state.view === 'conversations') await runSearch({ keepSelection: true });
    else renderSidebar();
}

let pinMoving = false; // one move at a time: a key held down waits for the list to catch up

/**
 * Moves the pinned conversation of chat {@code firstId} up, down, to the top or the bottom (dragged: to place
 * {@code to}) and shows the Pinned list again, with the keyboard on the same control of it ({@code focusOn}, else the
 * entry), a ring that fades round it, and the status line saying where it went. At an end it only says so.
 */
async function movePinned(firstId, way, { to = null, focusOn = null, keyboard = false } = {}) {
    const ids = (state.pinned?.items ?? []).map(p => p.firstId);
    const from = ids.indexOf(firstId);
    if (from < 0 || pinMoving) return;
    const target = to ?? pinnedTarget(from, ids.length, way);
    if (target === from) {
        if (way !== 'drag') sayInList(pinMovedText(way, from + 1, from + 1, ids.length));
        return;
    }
    pinMoving = true;
    let moved = false;
    try {
        await api.orderPinned(pinnedReordered(ids, from, target));
        moved = true;
    } catch (e) {
        toast(e.message, 'error'); // say why; the list is shown again as it is now
    }
    try {
        await showPinnedAgain();
        const entry = el.pinnedList.querySelector(`.side-item[data-pinned="${firstId}"]`);
        const control = focusOn ? entry?.querySelector(focusOn) : null;
        (control ?? entry)?.focus({ focusVisible: keyboard });
        if (moved) {
            entry?.classList.add('moved');
            entry?.addEventListener('animationend', () => entry.classList.remove('moved'), { once: true });
            sayInList(pinMovedText(way, from + 1, target + 1, ids.length));
        }
    } finally {
        pinMoving = false;
    }
}

/** A pinned conversation's Move up or Move down, clicked or pressed (with Shift: to the top or the bottom). */
function movePinnedFrom(button, pinned, shift, keyboard) {
    const up = button.dataset.action === 'pin-up';
    const way = shift ? (up ? 'top' : 'bottom') : (up ? 'up' : 'down');
    return movePinned(pinned.firstId, way, { focusOn: `[data-action="${button.dataset.action}"]`, keyboard });
}

/** Alt+Up and Alt+Down (Option on a Mac) on a pinned conversation or its buttons: moves it; with Shift, to an end. */
function onPinnedKey(event) {
    if (!event.altKey || event.ctrlKey || event.metaKey || (event.key !== 'ArrowUp' && event.key !== 'ArrowDown')) {
        return;
    }
    const item = event.target.closest('.side-item');
    const pinned = item && state.pinned?.items?.find(p => p.firstId === Number(item.dataset.pinned));
    if (!pinned) return;
    event.preventDefault();
    const up = event.key === 'ArrowUp';
    const action = event.target.dataset?.action;
    movePinned(pinned.firstId, event.shiftKey ? (up ? 'top' : 'bottom') : (up ? 'up' : 'down'),
        { focusOn: action ? `[data-action="${action}"]` : null, keyboard: true });
}

let pinDrag = null; // the first chat of the pinned conversation being dragged

/** A pinned conversation picked up with the mouse, to drop in another place of the list. */
function onPinnedDragStart(event) {
    const item = event.target.closest?.('.side-item[data-pinned]');
    if (!item) return;
    pinDrag = Number(item.dataset.pinned);
    event.dataTransfer.effectAllowed = 'move';
    event.dataTransfer.setData('text/plain', item.querySelector('.name')?.textContent ?? '');
    item.classList.add('dragging');
}

/** While dragging over the list: a line before or after the entry under the pointer shows where it would go. */
function onPinnedDragOver(event) {
    const item = event.target.closest?.('.side-item[data-pinned]');
    if (pinDrag === null || !item) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = 'move';
    clearPinnedDrop();
    if (Number(item.dataset.pinned) === pinDrag) return;
    item.classList.add(pinnedDropAfter(item.getBoundingClientRect(), event.clientY) ? 'drop-after' : 'drop-before');
}

/** Dropped on an entry: the dragged conversation goes before it (the upper half) or after it. */
function onPinnedDrop(event) {
    const item = event.target.closest?.('.side-item[data-pinned]');
    const dragged = pinDrag;
    endPinnedDrag();
    if (dragged === null || !item) return;
    event.preventDefault();
    const ids = (state.pinned?.items ?? []).map(p => p.firstId);
    const to = pinnedDropPlace(ids.indexOf(dragged), ids.indexOf(Number(item.dataset.pinned)),
        pinnedDropAfter(item.getBoundingClientRect(), event.clientY));
    movePinned(dragged, 'drag', { to });
}

function clearPinnedDrop() {
    el.pinnedList.querySelectorAll('.drop-before, .drop-after')
        .forEach(item => item.classList.remove('drop-before', 'drop-after'));
}

function endPinnedDrag() {
    pinDrag = null;
    clearPinnedDrop();
    el.pinnedList.querySelector('.dragging')?.classList.remove('dragging');
}

/** "Newest first" over the Pinned list: back in the order of the pins, the newest first, with Undo. */
async function pinnedNewestFirst() {
    const before = (state.pinned?.items ?? []).map(p => p.firstId);
    try {
        await api.newestPinFirst();
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    await showPinnedAgain();
    el.pinnedList.querySelector('.side-item')?.focus(); // the button is gone with the order: the keys go to the list
    undoToast(PINNED_NEWEST_TEXT, () => restorePinnedOrder(before));
}

/** Undo of "Newest first": the order there was, for the conversations still pinned. */
async function restorePinnedOrder(ids) {
    const pinned = new Set((state.pinned?.items ?? []).map(p => p.firstId));
    const order = ids.filter(id => pinned.has(id));
    if (order.length) await api.orderPinned(order).catch(e => toast(e.message, 'error'));
    await showPinnedAgain();
}

// ---------------------------------------------------------------- the workspaces in your own order

/** What "Back to A–Z" says once the workspaces are listed by name again. */
const WORKSPACES_AZ_TEXT = 'The workspaces are back in A–Z order, by name';

/** Whether the workspaces are in an order of their user's own, else they are listed by name. */
function workspacesInOwnOrder(workspaces) {
    return workspaces.some(w => w.listRank !== null && w.listRank !== undefined);
}

/**
 * What a screen reader hears after workspace {@code name} moved ({@code way}: up, down, top, bottom, or drag) from
 * place {@code from} to {@code position} (1 = the top) of {@code total}: where it is now, or that it can go no
 * further that way.
 */
function wsMovedText(name, way, from, position, total) {
    if (position === from) return `${name} is already at the ${way === 'up' || way === 'top' ? 'top' : 'bottom'}`;
    return `Moved ${name} to ${position} of ${total}`;
}

/** The ids of the workspaces in the sidebar's list, in its order; the archived ones follow them. */
function listedWorkspaceIds() {
    return workspaceGroups(state.workspaces).listed.map(w => w.id);
}

/** The workspaces loaded again, in their order now; the sidebar and every workspace menu follow it. */
async function showWorkspacesAgain() {
    state.workspaces = await api.workspaces().catch(() => state.workspaces);
    renderSidebar();
}

let wsMoving = false; // one move at a time: a key held down waits for the list to catch up

/**
 * Moves workspace {@code id} up, down, to the top or the bottom of the sidebar's list (dragged: to place {@code to})
 * and shows the list again, with the keyboard on the same control of it ({@code focusOn}, else the entry), a ring
 * that fades round it, and the status line saying where it went. At an end it only says so.
 */
async function moveWorkspace(id, way, { to = null, focusOn = null, keyboard = false } = {}) {
    const ids = listedWorkspaceIds();
    const from = ids.indexOf(id);
    if (from < 0 || wsMoving) return;
    const name = state.workspaces.find(w => w.id === id)?.name ?? '';
    const target = to ?? pinnedTarget(from, ids.length, way);
    if (target === from) {
        if (way !== 'drag') sayInList(wsMovedText(name, way, from + 1, from + 1, ids.length));
        return;
    }
    wsMoving = true;
    let moved = false;
    try {
        await api.orderWorkspaces(pinnedReordered(ids, from, target));
        moved = true;
    } catch (e) {
        toast(e.message, 'error'); // say why; the list is shown again as it is now
    }
    try {
        await showWorkspacesAgain();
        const entry = el.workspaceList.querySelector(`.side-item[data-ws="${id}"]`);
        const control = focusOn ? entry?.querySelector(focusOn) : null;
        (control ?? entry)?.focus({ focusVisible: keyboard });
        if (moved) {
            entry?.classList.add('moved');
            entry?.addEventListener('animationend', () => entry.classList.remove('moved'), { once: true });
            sayInList(wsMovedText(name, way, from + 1, target + 1, ids.length));
        }
    } finally {
        wsMoving = false;
    }
}

/** A workspace's Move up or Move down, clicked or pressed (with Shift: to the top or the bottom). */
function moveWorkspaceFrom(button, id, shift, keyboard) {
    const up = button.dataset.action === 'ws-up';
    const way = shift ? (up ? 'top' : 'bottom') : (up ? 'up' : 'down');
    return moveWorkspace(id, way, { focusOn: `[data-action="${button.dataset.action}"]`, keyboard });
}

/** The workspace entry an event happened on, if it is one of the order: in use (not archived), with others. */
function orderedWorkspaceItem(target) {
    return target.closest?.('.side-item[draggable="true"][data-ws]') ?? null;
}

/** Alt+Up and Alt+Down (Option on a Mac) on a workspace or its buttons: moves it; with Shift, to an end. */
function onWorkspaceKey(event) {
    if (!event.altKey || event.ctrlKey || event.metaKey || (event.key !== 'ArrowUp' && event.key !== 'ArrowDown')) {
        return;
    }
    const item = orderedWorkspaceItem(event.target);
    if (!item) return;
    event.preventDefault();
    const up = event.key === 'ArrowUp';
    const action = event.target.dataset?.action;
    moveWorkspace(Number(item.dataset.ws), event.shiftKey ? (up ? 'top' : 'bottom') : (up ? 'up' : 'down'),
        { focusOn: action ? `[data-action="${action}"]` : null, keyboard: true });
}

let wsDrag = null; // the id of the workspace being dragged

/** A workspace picked up with the mouse, to drop in another place of the list. */
function onWorkspaceDragStart(event) {
    const item = orderedWorkspaceItem(event.target);
    if (!item) return;
    wsDrag = Number(item.dataset.ws);
    event.dataTransfer.effectAllowed = 'move';
    event.dataTransfer.setData('text/plain', item.querySelector('.name')?.textContent ?? '');
    item.classList.add('dragging');
}

/** While dragging over the list: a line before or after the workspace under the pointer shows where it would go. */
function onWorkspaceDragOver(event) {
    const item = orderedWorkspaceItem(event.target);
    if (wsDrag === null || !item) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = 'move';
    clearWorkspaceDrop();
    if (Number(item.dataset.ws) === wsDrag) return;
    item.classList.add(pinnedDropAfter(item.getBoundingClientRect(), event.clientY) ? 'drop-after' : 'drop-before');
}

/** Dropped on a workspace: the dragged one goes before it (the upper half) or after it. */
function onWorkspaceDrop(event) {
    const item = orderedWorkspaceItem(event.target);
    const dragged = wsDrag;
    endWorkspaceDrag();
    if (dragged === null || !item) return;
    event.preventDefault();
    const ids = listedWorkspaceIds();
    const to = pinnedDropPlace(ids.indexOf(dragged), ids.indexOf(Number(item.dataset.ws)),
        pinnedDropAfter(item.getBoundingClientRect(), event.clientY));
    moveWorkspace(dragged, 'drag', { to });
}

function clearWorkspaceDrop() {
    el.workspaceList.querySelectorAll('.drop-before, .drop-after')
        .forEach(item => item.classList.remove('drop-before', 'drop-after'));
}

function endWorkspaceDrag() {
    wsDrag = null;
    clearWorkspaceDrop();
    el.workspaceList.querySelector('.dragging')?.classList.remove('dragging');
}

/** "Back to A–Z" over the workspaces: listed by name again, with Undo. */
async function workspacesByName() {
    const before = state.workspaces.map(w => w.id);
    try {
        await api.workspacesAZ();
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    await showWorkspacesAgain();
    el.workspaceList.querySelector('.side-item[draggable="true"]')?.focus(); // the button is gone with the order
    undoToast(WORKSPACES_AZ_TEXT, () => restoreWorkspaceOrder(before));
}

/** Undo of "Back to A–Z": the order there was, for the workspaces still here. */
async function restoreWorkspaceOrder(ids) {
    const here = new Set(state.workspaces.map(w => w.id));
    const order = ids.filter(id => here.has(id));
    if (order.length) await api.orderWorkspaces(order).catch(e => toast(e.message, 'error'));
    await showWorkspacesAgain();
}

// ---------------------------------------------------------------- continue reading

/**
 * Where each chat and each conversation read on one page was being read, kept in this browser (on this PC, like the
 * places Listen keeps): {places: {key: place}, last: the key of the one read last}. A place is {kind: chat, id, field,
 * block, t} or {kind: read, id (the question's chat), conv (the conversation's first chat), n, total, field, block, t}:
 * the paragraph (block) of the question or the answer (field) at the top of the page.
 */
const READING_KEY = 'pb.reading';
/** The most places kept: the newest. */
const READING_KEEP = 50;
/** The parts of a question or an answer a place can be at: one that holds none of the others is a paragraph. */
const READ_SPOTS = `${READ_BLOCKS}, pre`;

/** A place's key: a chat by its id, a conversation read on one page by its first chat (whatever question is read). */
function readingKey(place) {
    return place.kind === 'read' ? `read:${place.conv ?? place.id}` : `chat:${place.id}`;
}

/** The very start (the first words of a chat, or of a conversation's first question): nothing to carry on from. */
function readingStart(place) {
    return place.field === 'prompt' && place.block === 0 && (place.kind !== 'read' || place.n <= 1);
}

/**
 * The places kept with this one now read last: one per chat or conversation, the newest {@code cap}. The very start
 * leaves them as they are; read to the end ({@code done}), its place goes. The places given stay as they are.
 */
function keepReading(saved, place, now = Date.now(), cap = READING_KEEP) {
    const was = saved ?? { places: {}, last: null };
    if (readingStart(place)) return was;
    const key = readingKey(place);
    const places = { ...was.places };
    delete places[key];
    if (place.done) return { places, last: was.last === key ? null : was.last };
    const { kind, id, field, block } = place;
    places[key] = kind === 'read'
        ? { kind, id, conv: place.conv ?? id, n: place.n, total: place.total, field, block, t: now }
        : { kind, id, field, block, t: now };
    Object.keys(places).sort((a, b) => places[b].t - places[a].t).slice(cap).forEach(k => delete places[k]);
    return { places, last: key };
}

/** A place as kept under {@code key}, with nothing else; null when anything about it is odd. */
function readingPlace(key, place) {
    const count = (value, least) => Number.isSafeInteger(value) && value >= least;
    if (!place || typeof place !== 'object' || !['chat', 'read'].includes(place.kind) || !count(place.id, 1)
        || !['prompt', 'response'].includes(place.field) || !count(place.block, 0) || !Number.isFinite(place.t)) {
        return null;
    }
    const { kind, id, field, block, t } = place;
    if (kind === 'chat') return readingKey(place) === key ? { kind, id, field, block, t } : null;
    const { conv, n, total } = place;
    const fits = count(conv, 1) && count(n, 1) && count(total, 1) && n <= total && readingKey(place) === key;
    return fits ? { kind, id, conv, n, total, field, block, t } : null;
}

/** The places kept in this browser; anything odd there reads as not kept. */
function storedReading(storage = globalThis.localStorage) {
    const plain = { places: {}, last: null };
    try {
        const saved = JSON.parse(storage?.getItem(READING_KEY) ?? 'null');
        const places = {};
        if (!saved || typeof saved !== 'object' || !saved.places || typeof saved.places !== 'object'
            || Array.isArray(saved.places)) {
            return plain;
        }
        for (const [key, place] of Object.entries(saved.places)) {
            const kept = readingPlace(key, place);
            if (kept) places[key] = kept;
        }
        const last = typeof saved.last === 'string' && Object.hasOwn(places, saved.last) ? saved.last : null;
        return { places, last };
    } catch {
        return plain; // storage switched off, or not JSON
    }
}

function storeReading(saved, storage = globalThis.localStorage) {
    try {
        storage?.setItem(READING_KEY, JSON.stringify(saved));
    } catch {
        // storage switched off: where you are holds for this visit only
    }
}

/** The place read last, to offer at the start; null when there is none, or it was dismissed. */
function lastReading(saved) {
    return saved?.last && saved.places?.[saved.last] ? saved.places[saved.last] : null;
}

/** Not offered at the start again: every place is still kept, for a reload or Back to come back to. */
function dismissReading(saved) {
    return { places: saved.places, last: null };
}

/** A place forgotten: its chat was deleted. */
function forgetReading(saved, key) {
    const places = { ...saved.places };
    delete places[key];
    return { places, last: saved.last === key ? null : saved.last };
}

/** The paragraph a place in the address goes back to (a chat, or the question read on one page); null: none kept. */
function placeToResume(saved, place) {
    if (place?.kind === 'chat') return saved.places[`chat:${place.id}`] ?? null;
    if (place?.kind !== 'read') return null;
    return Object.values(saved.places).find(kept => kept.kind === 'read' && kept.id === place.id) ?? null;
}

/** The offer at the start: the chat or conversation by its name, where in it, its workspace, when; Continue reading. */
function continueBarHtml(place, entry, now = Date.now()) {
    const name = String(entry.conversationTitle ?? '').trim();
    const title = name || cutAtWord(oneLine(entry.prompt), 90) || `Prompt #${entry.id}`;
    const number = value => Number(value).toLocaleString('en-US');
    const where = place.kind === 'read' ? `Question ${number(place.n)} of ${number(place.total)}`
        : place.field === 'prompt' ? 'In the question' : 'In the answer';
    return `<p class="continue-text">${ICONS.bookmark}Pick up where you left off: <b class="continue-title">“${
        escapeHtml(title)}”</b> <span class="card-meta">${meta(where, entry.workspace,
        `stopped ${agoText(Math.max(0, now - place.t))}`)}</span></p>
        <span class="continue-actions">
            <button type="button" class="btn btn-primary btn-sm" data-act="continue-reading">Continue reading</button>
            <button type="button" class="text-btn" data-act="continue-dismiss"
                title="Don't offer to go back there when PromptBackup opens">Dismiss</button>
        </span>`;
}

/** The paragraphs of a question or an answer as the page shows them: each that holds none of the others, and shows. */
function readingSpots(box) {
    if (!box) return [];
    return [...box.querySelectorAll(READ_SPOTS)]
        .filter(node => !node.querySelector(READ_SPOTS) && node.getClientRects().length);
}

/** How far under the top of what shows a paragraph must still reach to be the one being read (px). */
const SPOT_LINE = 16;

/**
 * The paragraph being read in a question and its answer ({@code boxes}: {prompt, response}) shown in {@code scroller}:
 * the first that still reaches under the top of what shows, as {field, block} (past them all: the last). Going back
 * puts a paragraph's top just under the top, so it is the one found again: a return never drifts on.
 */
function spotAtLine(scroller, boxes, line = SPOT_LINE) {
    const edge = scroller.getBoundingClientRect().top + line;
    const spots = ['prompt', 'response'].flatMap(field => readingSpots(boxes[field])
        .map((node, block) => ({ field, block, bottom: node.getBoundingClientRect().bottom })));
    const spot = spots.find(spot => spot.bottom > edge) ?? spots.at(-1);
    return spot ? { field: spot.field, block: spot.block } : { field: 'prompt', block: 0 };
}

/** Whether a box scrolls by itself (a chat's answer or question in the popup, unless full screen). */
function scrollsAlone(box) {
    return Boolean(box) && box.scrollHeight > box.clientHeight + 1;
}

/**
 * Where a chat in the popup is being read: its answer (else its question) scrolled in a box of its own, at the top of
 * that box; else (full screen: the popup scrolls as one) at the top of the popup. {@code done}: read to the end.
 */
function chatSpot(body, boxes) {
    const atEnd = box => box.scrollTop + box.clientHeight >= box.scrollHeight - 4;
    for (const field of ['response', 'prompt']) {
        const box = boxes[field];
        if (scrollsAlone(box) && box.scrollTop >= 2) {
            return { ...spotAtLine(box, { [field]: box }), done: field === 'response' && atEnd(box) };
        }
    }
    return { ...spotAtLine(body, boxes), done: !scrollsAlone(boxes.response) && atEnd(body) };
}

/**
 * Back to a kept paragraph (the nearest one the chat has now, else its question): at the top of {@code scroller} (in
 * a box that scrolls by itself, at the top of the box, and the box at the top), marked a moment, with the keys there,
 * so a screen reader reads on from it.
 */
function landOnSpot(scroller, boxes, place) {
    const spots = readingSpots(boxes[place.field]);
    const node = spots[Math.min(place.block, spots.length - 1)] ?? readingSpots(boxes.prompt)[0];
    if (!node || !scroller.isConnected) return false;
    landOn(scroller, Object.values(boxes).find(holder => holder?.contains(node)), node);
    return true;
}

/**
 * Puts {@code node} at the top of {@code scroller} (in {@code box}, a box that scrolls by itself: at the top of the
 * box, and the box in sight), marked a moment, with the keys there, so a screen reader reads on from it.
 */
function landOn(scroller, box, node) {
    const top = element => element.getBoundingClientRect().top;
    // the top of the box in sight, with room under it to read
    const seen = holder => top(holder) >= top(scroller) && top(holder) + 80 <= scroller.getBoundingClientRect().bottom;
    if (scrollsAlone(box)) {
        box.scrollTop += top(node) - top(box) - 12;
        if (!seen(box)) scroller.scrollTop += top(box) - top(scroller) - 12;
    } else {
        scroller.scrollTop += top(node) - top(scroller) - 12;
    }
    node.classList.remove('spot-here');
    void node.offsetWidth; // marked again when it was a moment ago
    node.classList.add('spot-here');
    setTimeout(() => node.classList.remove('spot-here'), 2600);
    if (!node.hasAttribute('tabindex')) node.tabIndex = -1;
    node.focus({ preventScroll: true });
}

// ---------------------------------------------------------------- the sections of an answer, by its headings

/** Headings with words an answer needs before its sections are offered: with one, there is nothing to go between. */
const SECTIONS_MIN = 2;
/** Characters of a heading that the name of its section keeps. */
const SECTION_NAME = 100;

/**
 * The sections of an answer, from its headings in order ({level, text}): for each one with words, the index of its
 * heading, how deep it sits under the top headings of the answer (0 to 2) and its words on one line. None for fewer
 * than two.
 */
function answerSections(headings) {
    const named = headings.map((h, index) => ({ index, level: Number(h.level),
        name: String(h.text ?? '').replace(/\s+/g, ' ').trim() })).filter(h => h.name);
    if (named.length < SECTIONS_MIN) return [];
    const top = Math.min(...named.map(h => h.level));
    return named.map(h => ({ index: h.index, depth: Math.min(h.level - top, 2),
        name: cutAtWord(h.name, SECTION_NAME) }));
}

/** The headings an answer shows, in order ({@code box}: where it is drawn): their elements, and its sections. */
function answerHeadings(box) {
    const elements = box ? [...box.querySelectorAll('h1, h2, h3, h4, h5, h6')] : [];
    return { elements,
        sections: answerSections(elements.map(h => ({ level: Number(h.tagName[1]), text: h.textContent }))) };
}

/** "Sections (5)": the button over an answer that lists them. */
function sectionsLabel(count) {
    return `Sections (${count})`;
}

/** A button to the heading of each section, indented as deep as it sits. */
function sectionItemsHtml(sections) {
    return sections.map(s => `<li><button type="button" class="thread-item section-item${
        s.depth ? ` section-d${s.depth}` : ''}" data-section="${Number(s.index)}"><span class="thread-q">${
        escapeHtml(s.name)}</span></button></li>`).join('');
}

/** In the outline of Read on one page, under question {@code n} while it is being read: the sections of its answer. */
function readerSectionsHtml(n, sections) {
    return sections.length ? `<ol class="read-toc-sections" aria-label="Sections of the answer to question ${Number(n)
        }">${sectionItemsHtml(sections)}</ol>` : '';
}

/** The section being read: the last whose heading's top is at or above the reading line; -1 above the first one. */
function sectionAt(tops, line) {
    const at = readerCurrent(tops, line);
    return at >= 0 && tops[at] <= line ? at : -1;
}

/** The chat open in the popup, kept as it is read (see keepChatSpot), and the wait before it is. */
const reading = { chat: null, timer: null };

/** The popup scrolled over a chat: the paragraph being read is kept a moment after it stops; read to the end, gone. */
function keepChatSpot() {
    clearTimeout(reading.timer);
    reading.timer = setTimeout(() => {
        const chat = reading.chat;
        if (!chat || chat.raw || !chat.boxes.prompt.isConnected || modal.place?.kind !== 'chat') return;
        storeReading(keepReading(storedReading(), { kind: 'chat', id: chat.entry.id,
            ...chatSpot(el.modalBody, chat.boxes) }));
    }, 600);
}

/**
 * At the start (the address names no place): the place read last, offered over the list. A chat deleted since is
 * forgotten; PromptBackup not answering: nothing is offered.
 */
async function offerContinue() {
    const saved = storedReading();
    const place = lastReading(saved);
    if (!place || !el.continueBar) return;
    const at = trail.n;
    let entry;
    try {
        entry = await api.getPrompt(place.id);
    } catch (e) {
        if (e.status === 404) storeReading(forgetReading(storedReading(), readingKey(place)));
        return;
    }
    if (el.modal.open || trail.n !== at) return; // already reading, or gone on elsewhere meanwhile
    el.continueBar.innerHTML = continueBarHtml(place, entry);
    el.continueBar.hidden = false;
    el.continueBar.onclick = e => {
        const act = e.target.closest('[data-act]')?.dataset.act;
        if (!act) return;
        el.q.focus(); // where the keys come back to once the bar is gone (and the chat closes)
        hideContinue();
        if (act === 'continue-dismiss') storeReading(dismissReading(storedReading()));
        else if (place.kind === 'read') openReader(place.id, { resume: place });
        else openPrompt(place.id, { resume: place, focusTitle: true });
    };
}

/** The offer goes: taken, dismissed, or something else opened. */
function hideContinue() {
    if (!el.continueBar || el.continueBar.hidden) return;
    el.continueBar.hidden = true;
    el.continueBar.replaceChildren();
}

// ---------------------------------------------------------------- reading a conversation on one page

/** Characters a part of a conversation holds while it is read on one page (the most the server gives at once). */
const READ_PART = 60000;
/** How far under the top of the page a question's top must have passed for it to be the one being read. */
const READ_LINE = 48;

/** The dates the page writes while reading: made once each (making one is slow, and an outline has thousands). */
const READ_FORMATS = {
    dayKey: ['en-CA', { year: 'numeric', month: '2-digit', day: '2-digit' }],
    day: ['en-US', { weekday: 'long', month: 'long', day: 'numeric', year: 'numeric' }],
    shortDay: ['en-US', { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' }],
    clock: ['en-US', { hour: 'numeric', minute: '2-digit' }],
};
const readFormats = new Map();

function readFormat(kind, timeZone) {
    const key = `${kind} ${timeZone ?? ''}`;
    if (!readFormats.has(key)) {
        const [locale, options] = READ_FORMATS[kind];
        readFormats.set(key, new Intl.DateTimeFormat(locale, { ...options, timeZone }));
    }
    return readFormats.get(key);
}

/** The day something happened, as yyyy-mm-dd in the reader's own time zone ({@code timeZone} is for the tests). */
function readerDayKey(iso, timeZone = undefined) {
    return readFormat('dayKey', timeZone).format(new Date(iso));
}

/** "Tuesday, December 1, 2026": the heading over the first question of each day. */
function readerDayLabel(iso, timeZone = undefined) {
    return readFormat('day', timeZone).format(new Date(iso));
}

/** For each of the days in order: whether a new day starts there. */
function dayStarts(days) {
    return days.map((day, i) => i === 0 || day !== days[i - 1]);
}

/** "10:02 AM", the same in every browser (some put a narrow space before AM). */
function clockTime(iso, timeZone = undefined) {
    const parts = readFormat('clock', timeZone).formatToParts(new Date(iso));
    const part = type => parts.find(p => p.type === type)?.value ?? '';
    return `${part('hour')}:${part('minute')} ${part('dayPeriod')}`.trim();
}

/** Under a question or an answer too long for one part: how much more there is, and where to read all of it. */
function readerCutLine({ promptCut = 0, responseCut = 0 }) {
    const more = n => `${n.toLocaleString('en-US')} more character${n === 1 ? '' : 's'}`;
    let what;
    if (promptCut > 0 && responseCut > 0) {
        what = `The question goes on for ${more(promptCut)} and the answer for ${
            responseCut.toLocaleString('en-US')} more`;
    } else if (promptCut > 0) {
        what = `The question goes on for ${more(promptCut)}`;
    } else if (responseCut > 0) {
        what = `The answer goes on for ${more(responseCut)}`;
    } else {
        return '';
    }
    return `${what}: open the chat to read all of it.`;
}

/** Characters of an answer's first line that a folded answer shows. */
const PEEK_MAX = 140;
/** Letters of scripts written without spaces between words: each counts as a word, as their word counts go. */
const NO_SPACE_SCRIPTS = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/gu;

/** How many words a text has (Chinese and Japanese: how many characters, the way they count words). */
function wordCount(text) {
    const value = String(text ?? '');
    const unspaced = value.match(NO_SPACE_SCRIPTS)?.length ?? 0;
    const spaced = value.replace(NO_SPACE_SCRIPTS, ' ')
        .match(/[\p{L}\p{N}]+(?:['’][\p{L}\p{N}]+)*/gu)?.length ?? 0;
    return unspaced + spaced;
}

/** A line of Markdown as plain words: no quote, heading, list or task marks, links and pictures as their words. */
function peekWords(line) {
    const text = line.trim();
    if (/^[-*_](\s*[-*_]){2,}$/.test(text)) return ''; // a rule: ---, *** or ___
    return text.replace(/^(>\s?)+/, '')
        .replace(/^#{1,6}\s+/, '')
        .replace(/^([-*+]|\d{1,9}[.)])\s+/, '')
        .replace(/^\[[ xX]\]\s+/, '')
        .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
        .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
        .replace(/(\*\*|__|~~)(?=\S)(.+?)(?<=\S)\1/g, '$2')
        .replace(/(^|[^\w*])\*(?=\S)([^*]+?)(?<=\S)\*(?!\w)/g, '$1$2')
        .replace(/(^|\W)_(?=\S)([^_]+?)(?<=\S)_(?!\w)/g, '$1$2')
        .replace(/`+/g, '')
        .replace(/\|/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
}

/**
 * What a folded answer shows of itself: its first line of words (when it is all code, its first line of code), without
 * Markdown's signs, and how many words it has.
 */
function answerPeek(text) {
    let fence = null;
    let code = '';
    let line = '';
    for (const raw of String(text ?? '').split(/\r?\n/)) {
        const mark = /^ {0,3}(`{3,}|~{3,})(.*)$/.exec(raw);
        if (fence) {
            if (mark && mark[1][0] === fence[0] && mark[1].length >= fence.length && !mark[2].trim()) fence = null;
            else if (!code) code = raw.replace(/\s+/g, ' ').trim();
        } else if (mark) {
            fence = mark[1];
        } else {
            line = peekWords(raw);
            if (line) break;
        }
    }
    return { line: cutAtWord(line || code, PEEK_MAX), words: wordCount(text) };
}

/** "Use a retry topic. · 4 words" beside a folded answer; "over" when the page holds only the start of it. */
function readerPeekText(text, cut = 0) {
    if (!text) return '';
    const { line, words } = answerPeek(text);
    const size = `${cut > 0 ? 'over ' : ''}${plural(words, 'word')}`;
    return line ? `${line} · ${size}` : size;
}

/** Whether an answer is folded away: as the page shows them (questions only or not), unless turned the other way. */
function readerFolded(questionsOnly, flipped, pos) {
    return questionsOnly !== flipped.has(pos);
}

/** Where this browser remembers "Questions only" for the next conversation read on one page. */
const READ_QUESTIONS_ONLY = 'promptbackup.questionsOnly';

function storedQuestionsOnly(storage = globalThis.localStorage) {
    try {
        return storage?.getItem(READ_QUESTIONS_ONLY) === '1';
    } catch {
        return false; // storage switched off: answers shown, as at first
    }
}

function storeQuestionsOnly(on, storage = globalThis.localStorage) {
    try {
        if (on) storage?.setItem(READ_QUESTIONS_ONLY, '1');
        else storage?.removeItem(READ_QUESTIONS_ONLY);
    } catch {
        // storage switched off: this page keeps it until it closes
    }
}

/**
 * The name of the chapter that starts at question {@code n}, over it (a heading, like the days), with Rename and
 * Remove.
 */
function readerChapterHtml(n, name) {
    return `<div class="read-chapter-row">
        <h3 class="read-chapter" id="read-c-${n}">${ICONS.flag}<span class="sr-only">Chapter: </span><span
            class="read-chapter-name">${escapeHtml(name)}</span></h3>
        <button type="button" class="text-btn" data-chapter-rename="${n}" aria-describedby="read-c-${n}">Rename</button>
        <button type="button" class="text-btn" data-chapter-remove="${n}" aria-describedby="read-c-${n}">Remove</button>
    </div>`;
}

/** What a question set aside shows of itself, folded away: its first line of words (all code: its first line of code). */
function readerAsideLine(prompt) {
    return answerPeek(prompt).line || 'A question without words';
}

/** What Set aside, or Bring back on a question set aside, does when pressed. */
function asideTitle(aside) {
    return aside ? 'Bring it back into the conversation, shown in full again (A)'
        : 'Fold this question and its answer away, also next time: for a detour, or a question you needed only once (A)';
}

/** What is said once a question is set aside, or brought back. */
function asideMessage(n, aside) {
    return aside ? `Question ${n} set aside: it stays folded away, also next time` : `Question ${n} brought back`;
}

/**
 * One question of a conversation read on one page, with its answer: its number (a heading, to jump between them),
 * time, model and star, New chapter, Set aside, and Open chat for everything else; over it the day, shown when a new
 * day starts, and the chapter that starts here. The answer folds away under its question ({@code folded}: folded to
 * start with), showing its first line and length; folded, it is still in the page, so the browser's find opens it
 * where the words are. A question its user set aside (a detour) says so beside its number and folds away with its
 * answer under its first line, every time, with Bring back in place of Set aside.
 */
function readerTurnHtml(turn, timeZone = undefined, { folded = false } = {}) {
    const n = Number(turn.position);
    const id = Number(turn.id);
    const aside = Boolean(turn.setAsideAt);
    const cut = readerCutLine(turn); // a code block the cut leaves open ends with the box: it takes nothing after it
    const day = readerDayKey(turn.createdAt, timeZone);
    const body = `<div class="read-prompt md">${markdown(turn.prompt ?? '')}</div>
        ${turn.response ? `<details class="read-fold"${folded ? '' : ' open'}>
            <summary>${ICONS.fold}<span class="read-fold-name">Answer<span class="sr-only"> to question ${n
                }</span></span><span class="read-peek">${escapeHtml(readerPeekText(turn.response, turn.responseCut))
                }</span></summary>
            <div class="read-answer md">${markdown(turn.response)}</div>
        </details>` : '<p class="read-answer muted">No answer stored</p>'}
        ${cut ? `<p class="read-cut">${escapeHtml(cut)} <button type="button" class="text-btn" data-read-open="${id
            }" aria-describedby="read-q-${n}">Open chat</button></p>` : ''}`;
    return `<article class="read-turn${aside ? ' read-aside' : ''}" data-pos="${n}" data-id="${id}" data-day="${day
        }" aria-labelledby="read-q-${n}">
        <h3 class="read-day">${escapeHtml(readerDayLabel(turn.createdAt, timeZone))}</h3>
        ${turn.chapter ? readerChapterHtml(n, turn.chapter) : ''}
        <div class="read-head">
            <h4 class="read-n" id="read-q-${n}" tabindex="-1">${questionHeadingHtml(n, turn.questionName)}</h4>${aside
                ? '<span class="read-aside-tag">Set aside</span>' : ''}
            <span class="card-meta">${meta(clockTime(turn.createdAt, timeZone), turn.model)}</span>${turn.starredAt
                ? `<span class="read-star">${ICONS.star}<span class="sr-only">Starred</span></span>` : ''}
            <button type="button" class="text-btn read-name-btn" data-read-name="${n}" aria-describedby="read-q-${n
                }" aria-keyshortcuts="F2" title="${QUESTION_NAME_TITLE}">${String(turn.questionName ?? '').trim()
                ? 'Rename' : 'Name it'}</button>
            <button type="button" class="text-btn read-chapter-new" data-chapter-new="${n}" aria-describedby="read-q-${n
                }" title="Start a chapter here: name the topic that begins with this question"${turn.chapter ? ' hidden'
                : ''}>New chapter</button>
            <button type="button" class="text-btn read-aside-btn" data-read-aside="${n}" aria-describedby="read-q-${n
                }" title="${asideTitle(aside)}">${aside ? 'Bring back' : 'Set aside'}</button>
            ${turn.response ? `<button type="button" class="text-btn read-beside-btn" data-read-beside="${id}"
                aria-describedby="read-q-${n}" title="${keepBesideTitle('chat')}">Keep beside</button>` : ''}
            <button type="button" class="text-btn read-open" data-read-open="${id}"
                aria-describedby="read-q-${n}">Open chat</button>
        </div>
        ${aside ? `<details class="read-aside-fold">
            <summary>${ICONS.fold}<span class="sr-only">Question ${n}, set aside: </span><span class="read-aside-q">${
                escapeHtml(readerAsideLine(turn.prompt))}</span></summary>
            ${body}
        </details>` : body}
    </article>`;
}

/** The box to name the chapter that starts at question {@code n} (or to rename it), over the question. */
function readerChapterFormHtml(n) {
    return `<form class="read-chapter-form">
        <input type="text" class="form-field read-chapter-input" name="chapter-name" maxlength="200" autocomplete="off"
            required aria-label="Name of the chapter that starts at question ${Number(n)}"
            placeholder="Name of the chapter, e.g. Setting up the database">
        <button type="submit" class="btn btn-primary btn-sm">Save</button>
        <button type="button" class="btn btn-outline btn-sm" data-chapter-cancel>Cancel</button>
    </form>`;
}

/** What is said once a chapter is named ("Chapter “Physics” starts at question 2"), or removed. */
function chapterMessage(name, n, what = 'starts') {
    return what === 'removed' ? `Chapter “${name}” removed` : `Chapter “${name}” starts at question ${n}`;
}

/** The longest name of a question, as the server allows (PromptService.MAX_QUESTION_NAME, as long as a chapter's). */
const QUESTION_NAME_MAX = 200;

/** What a question's Name it (or Rename) does. */
const QUESTION_NAME_TITLE = 'Give this question a short name of its own, listed in place of its first words (F2)';

/** What a list of a conversation's questions shows of one: the name its user gave it, else its first words. */
function listedQuestion(item) {
    return String(item?.questionName ?? '').trim() || item?.prompt || '';
}

/** The title of an open chat: the name its user gave its question, else its number. */
function chatTitle(entry) {
    return String(entry?.questionName ?? '').trim() || `Prompt #${entry.id}`;
}

/** A question's heading on one page: its number, and the name its user gave it. */
function questionHeadingHtml(n, name) {
    const own = String(name ?? '').trim();
    return `Question ${Number(n)}${own ? `: <span class="read-qname">${escapeHtml(own)}</span>` : ''}`;
}

/**
 * The box to name a question, or to rename it ({@code n}: its number on one page; none: the open chat's question);
 * saved empty, it takes the name away.
 */
function questionNameFormHtml(n = null) {
    return `<form class="qname-form">
        <input type="text" class="form-field qname-input" name="question-name" maxlength="${QUESTION_NAME_MAX}"
            autocomplete="off" aria-label="${n ? `Name of question ${Number(n)}` : 'Name of this question'}"
            placeholder="A short name, e.g. Report of December 1">
        <button type="submit" class="btn btn-primary btn-sm">Save</button>
        <button type="button" class="btn btn-outline btn-sm" data-name-cancel>Cancel</button>
    </form>`;
}

/** Questions a conversation needs for Split into chapters: two chapters of three (as ChapterSplit on the server). */
const CHAPTER_SPLIT_MIN = 6;

/**
 * What Split into chapters says: the chapters it started ({@code started}, their names, the first four), or why it
 * started none ({@code found}: what the server found; {@code found.found}: how many chapters, before the ones next to
 * a chapter already there were left out).
 */
function chapterSplitMessage(found, started) {
    if (started.length) {
        const names = started.map(chapter => chapter.name);
        const listed = names.length > 5 ? [...names.slice(0, 4), `${names.length - 4} more`] : names;
        const list = listed.length > 1 ? `${listed.slice(0, -1).join(', ')} and ${listed.at(-1)}` : listed[0];
        return `Started ${plural(started.length, 'chapter')} where the topic changes: ${list}`;
    }
    return found.found ? 'Each change of topic found already has a chapter'
        : 'No clear change of topic found: this conversation seems to keep to one topic';
}

/** What is said once Undo took away the chapters Split into chapters started. */
function chapterSplitUndone(count) {
    return count === 1 ? 'The chapter just started is gone' : `The ${count} chapters just started are gone`;
}

/**
 * Where an outline line's own headings begin: a question's day and chapter lines just over it, so they come into view
 * with it; a chapter line (Chapters only) is its own.
 */
function outlineHead(line) {
    let head = line;
    if (!head || head.classList.contains('read-toc-chapter')) return head;
    while (head.previousElementSibling?.matches('.read-toc-day, .read-toc-chapter')) head = head.previousElementSibling;
    return head;
}

/** The chapters of a conversation's outline, in order: the question each starts at and its name. */
function readerChapterStarts(items) {
    return items.filter(item => item.chapter).map(item => ({ position: Number(item.position), name: item.chapter }));
}

/** The chapter a question is in: the last that starts at or before it; null before the first ({@code starts} in order). */
function chapterAt(starts, position) {
    let found = null;
    for (const start of starts) {
        if (start.position > position) break;
        found = start;
    }
    return found;
}

/** A chapter in the outline: its name and how many questions it has, a button to its first question. */
function readerTocChapterHtml(name, position, size, current, lead = false) {
    return `<li class="read-toc-chapter${lead ? ' read-toc-lead' : ''}"><button type="button"
        class="thread-item read-toc-chapter-btn" data-read-go="${position}"${current ? ' aria-current="true"' : ''}>${
        ICONS.flag}${lead ? '' : '<span class="sr-only">Chapter: </span>'}<span class="thread-q">${escapeHtml(name)
        }</span><span class="read-toc-count">${plural(size, 'question')}</span></button></li>`;
}

/**
 * The outline: every question, numbered, under the day it was asked on and the chapter it is in; {@code current}: the
 * one being read. {@code starts}: the conversation's chapters (readerChapterStarts of the whole outline, so a chapter
 * heads its questions even when its first one is filtered out); {@code total}: how many questions it has in all, for
 * the size of the last chapter. {@code chaptersOnly}: the chapters alone, the one being read marked, and the
 * questions before the first chapter as one more line.
 */
function readerOutlineHtml(items, current, timeZone = undefined, { starts = [], total = 0, chaptersOnly = false } = {}) {
    const day = readFormat('shortDay', timeZone);
    const days = dayStarts(items.map(item => readerDayKey(item.createdAt, timeZone)));
    const here = chapterAt(starts, current);
    const sizeOf = chapter => {
        const next = starts[starts.indexOf(chapter) + 1];
        return (next ? next.position : Math.max(total, chapter.position) + 1) - chapter.position;
    };
    let last; // the chapter of the line written before: undefined before the first line, null before the first chapter
    return items.map((item, i) => {
        const n = Number(item.position);
        const chapter = chapterAt(starts, n);
        let chapterLine = '';
        if (chapter !== last && chapter) {
            chapterLine = readerTocChapterHtml(chapter.name, chapter.position, sizeOf(chapter), chaptersOnly && chapter === here);
        } else if (chapter !== last && chaptersOnly && starts.length) { // the questions before the first chapter
            chapterLine = readerTocChapterHtml('Before the first chapter', 1, starts[0].position - 1, here === null, true);
        }
        last = chapter;
        if (chaptersOnly) return chapterLine;
        const dayLine = days[i]
            ? `<li class="read-toc-day">${escapeHtml(day.format(new Date(item.createdAt)))}</li>` : '';
        const starred = item.starredAt ? '<span class="sr-only">, starred</span>' : '';
        const aside = item.setAsideAt ? '<span class="sr-only">, set aside</span>' : '';
        const named = String(item.questionName ?? '').trim() ? ' read-toc-named' : '';
        const kind = `${item.setAsideAt ? ' read-toc-aside' : ''}${named}`;
        return `${dayLine}${chapterLine}<li><button type="button" class="thread-item read-toc-item${kind
            }" data-read-go="${n}"${item.position === current ? ' aria-current="true"' : ''
            }><span class="thread-n">${n}</span><span class="related-star">${item.starredAt ? ICONS.star : ''
            }</span><span class="thread-q">${escapeHtml(listedQuestion(item))}</span>${starred}${aside}</button></li>`;
    }).join('');
}

/**
 * The questions of the outline that have every word typed, in their own words, the name their user gave them or the
 * name of the chapter they are in, in any case and without accents; all of them for none.
 */
function readerFilter(items, text) {
    const words = finderFold(text).folded.split(/\s+/).filter(Boolean);
    if (!words.length) return items;
    const starts = readerChapterStarts(items);
    return items.filter(item => {
        const folded = finderFold(`${item.prompt} ${item.questionName ?? ''} ${
            chapterAt(starts, Number(item.position))?.name ?? ''}`).folded;
        return words.every(word => folded.includes(word));
    });
}

/** Which question is being read: the last whose top is at or above the reading line ({@code tops} ascending). */
function readerCurrent(tops, line) {
    let found = tops.length ? 0 : -1;
    let lo = 0;
    let hi = tops.length - 1;
    while (lo <= hi) {
        const mid = (lo + hi) >> 1;
        if (tops[mid] <= line) {
            found = mid;
            lo = mid + 1;
        } else {
            hi = mid - 1;
        }
    }
    return found;
}

/** What the page holds, said to screen readers after a part loads: "Questions 3–7 of 12". */
function readerShown(from, to, total) {
    const n = value => value.toLocaleString('en-US');
    if (from === 1 && to === total && total > 1) return `All ${plural(total, 'question')}`;
    return from === to ? `Question ${n(from)} of ${n(total)}` : `Questions ${n(from)}–${n(to)} of ${n(total)}`;
}

/** The page's title: the conversation's name, else its first question (a session has no name). */
function readerTitle(part, firstQuestion) {
    const name = String(part?.title ?? '').trim();
    if (name) return name;
    const question = String(firstQuestion ?? '').replace(/\s+/g, ' ').trim();
    return question ? cutAtWord(question, 90) : 'Conversation';
}

/** The line under the title: what it is, how many questions, the AI tool, when it went on and the workspace. */
function readerMeta(part, timeZone = undefined) {
    const kind = { conversation: 'Conversation', session: 'Session' }[part.kind] ?? '';
    return meta(kind, plural(part.questions, 'question'), toolName(part.source),
        conversationSpan(part.startedAt, part.lastAt, timeZone), part.workspace);
}

/** What Questions only does when pressed: fold every answer away, or, while on, show them again. */
function foldAllTitle(on) {
    return on ? 'Show every answer again (Q)' : 'Fold every answer away and read only the questions (Q)';
}

/** The page a conversation is read on: the line about it, Questions only, the outline and room for the questions. */
function readerShellHtml(part, { questionsOnly = false, cloud = cloudEdition } = {}) {
    const what = part.kind === 'session' ? 'session' : 'conversation';
    const listenTitle = `Read this ${what} aloud from the question you are at: each question, then its answer. `
        + 'What is folded away is passed over (K)';
    const splitTitle = `Start a chapter wherever this ${what} turns to a new topic, named after it: ${
        placeNotes(cloud).chapters}`;
    return `
        <div class="reader">
            <div class="read-top">
                <p class="read-meta card-meta">${readerMeta(part)}</p>
                <div class="read-top-btns">
                    <button type="button" class="btn btn-outline btn-sm read-listen" aria-pressed="false"
                        aria-keyshortcuts="K" title="${listenTitle}">Listen</button>
                    <button type="button" class="btn btn-outline btn-sm read-fold-all"
                        aria-pressed="${Boolean(questionsOnly)}" aria-keyshortcuts="Q"
                        title="${foldAllTitle(questionsOnly)}">Questions only</button>
                </div>
            </div>
            <div class="read-size" data-level="ok" hidden></div>
            <div class="read-cols">
                <nav class="read-toc" aria-label="Questions of this ${what}">
                    <div class="read-toc-bar">
                        <div class="read-toc-line">
                            <button type="button" class="text-btn read-toc-toggle" aria-expanded="true"
                                aria-controls="read-toc-list">Questions (${part.questions.toLocaleString('en-US')})</button>
                            <button type="button" class="btn btn-outline btn-sm read-chapters-only" aria-pressed="false"
                                aria-controls="read-toc-list" title="List only the chapters of this ${what}"
                                hidden>Chapters only</button>
                            <button type="button" class="btn btn-outline btn-sm read-split"
                                aria-controls="read-toc-list" title="${splitTitle}"${
                                part.questions >= CHAPTER_SPLIT_MIN ? '' : ' hidden'
                                }>Split into chapters</button>
                        </div>
                        <input class="form-field read-filter" type="search" name="read-filter" autocomplete="off"
                            placeholder="Filter the questions" aria-label="Filter the questions" aria-keyshortcuts="/">
                    </div>
                    <ol class="read-toc-list" id="read-toc-list"></ol>
                    <p class="read-toc-note muted" hidden></p>
                </nav>
                <div class="read-main">
                    <button type="button" class="btn btn-outline btn-sm read-earlier"
                        hidden>Show earlier questions</button>
                    <div class="read-turns"></div>
                    <button type="button" class="btn btn-outline btn-sm read-later" hidden>Show later questions</button>
                    <p class="read-end muted" hidden>End of the ${what}.</p>
                </div>
            </div>
            <p class="sr-only read-status" role="status"></p>
        </div>`;
}

/**
 * A conversation (or session) on one page: its questions with their answers in order, the day over the first of each
 * day, and beside them its outline, every question numbered to jump to, the one being read marked as the page
 * scrolls. Parts of about {@link READ_PART} characters load as they are needed: the next when the end comes near,
 * earlier ones on request, any other from the outline. Questions only (Q) folds every answer away, remembered for the
 * next time; an answer opened or folded by hand stays so while parts come and go. {@code id}: any chat of it, read from
 * where it sits; {@code last}: read from the end instead; {@code resume}: a place kept in this browser, gone back to
 * (Continue reading, a reload, Back). The paragraph being read is kept as the page scrolls.
 */
async function openReader(id, { last = false, travel = false, resume = null } = {}) {
    let outline;
    let part;
    try {
        outline = await api.conversationOutline(id);
        part = await api.conversationPart(id, last ? { before: outline.total + 1, maxChars: READ_PART }
            : { from: Math.max(1, outline.position), maxChars: READ_PART });
    } catch (e) {
        toast(e.message, 'error');
        return false;
    }
    const questionsOnly = storedQuestionsOnly();
    const root = fragment(readerShellHtml(part, { questionsOnly })).firstElementChild;
    const pin = pinButton(id, part.pinned, 'btn btn-outline btn-sm read-pin');
    const aiPin = aiPinButton(id, part.aiPinned, 'btn btn-outline btn-sm read-ai-pin');
    const aiHide = aiHideButton(id, part.aiHidden, 'btn btn-outline btn-sm read-ai-hide');
    root.querySelector('.read-top-btns').prepend(pin, aiPin, aiHide);
    // an imported conversation leads back to the original, here too
    const origin = part.kind === 'conversation'
        ? chatOrigin(part.source, part.conversationId, workspaceFolder(part.workspace)) : null;
    root.querySelector('.read-top-btns').insertAdjacentHTML('beforeend', originHtml(origin));
    root.querySelector('.read-top-btns .origin-copy')?.addEventListener('click', e => copyOrigin(e.currentTarget));
    const reader = { from: part.from, to: part.to, next: part.next, total: part.questions, current: 0, busy: false,
        shownAt: -1, questionsOnly, flipped: new Set(), starts: readerChapterStarts(outline.items),
        chaptersOnly: false, turns: new Map(), asideBusy: false, splitting: false, section: -1 };
    const find = selector => root.querySelector(selector);
    const [main, turnsBox, list, filter, note, earlier, later, end, status, toggle, foldAll, chaptersOnly,
        splitButton] = ['.read-main', '.read-turns', '.read-toc-list', '.read-filter', '.read-toc-note',
        '.read-earlier', '.read-later', '.read-end', '.read-status', '.read-toc-toggle', '.read-fold-all',
        '.read-chapters-only', '.read-split'].map(find);
    const turnAt = pos => turnsBox.querySelector(`.read-turn[data-pos="${Number(pos)}"]`);
    const turnBoxes = turn => ({ prompt: turn.querySelector('.read-prompt'),
        response: turn.querySelector('.read-answer.md') });
    const answerBox = pos => turnAt(pos)?.querySelector('.read-answer.md');
    // how long it has grown, and Continue in a new chat once it gets long (a chat alone: nothing to carry on)
    if (part.questions >= 2) showConversationSize(root.querySelector('.read-size'), id, () => turnAt(reader.current));
    /**
     * The section of the answer being read, marked in the outline once it changes, and kept in view there; none while
     * the page is over the answer's first heading, or the answer is folded away.
     */
    const markSection = () => {
        const box = list.querySelector('.read-toc-sections');
        if (!box) return;
        const { elements, sections } = answerHeadings(answerBox(reader.current));
        const heads = sections.map(s => elements[s.index]);
        const tops = heads[0]?.getClientRects().length ? heads.map(h => h.getBoundingClientRect().top) : [];
        const at = sectionAt(tops, main.getBoundingClientRect().top + READ_LINE);
        if (at === reader.section) return;
        reader.section = at;
        box.querySelector('[aria-current]')?.removeAttribute('aria-current');
        const button = box.querySelectorAll('[data-section]')[at];
        if (!button) return;
        button.setAttribute('aria-current', 'location');
        const r = button.getBoundingClientRect();
        const frame = list.getBoundingClientRect();
        if (r.top < frame.top) list.scrollTop -= frame.top - r.top;
        else if (r.bottom > frame.bottom) list.scrollTop += r.bottom - frame.bottom;
    };
    /** The sections of the answer being read, under its question in the outline (in Chapters only: none). */
    const placeSections = () => {
        list.querySelector('.read-toc-sections')?.remove();
        reader.section = -1;
        const item = reader.chaptersOnly ? null
            : list.querySelector(`.read-toc-item[data-read-go="${reader.current}"]`);
        const html = item ? readerSectionsHtml(reader.current, answerHeadings(answerBox(reader.current)).sections) : '';
        if (!html) return;
        item.insertAdjacentHTML('afterend', html);
        markSection();
    };
    /** To a section of the answer at {@code pos}: its heading at the top, any fold around it opened. */
    const goToSection = (pos, index) => {
        const head = answerHeadings(answerBox(pos)).elements[index];
        if (!head) return;
        for (let fold = head.closest('details'); fold; fold = fold.parentElement?.closest('details')) {
            fold.open = true;
        }
        landOn(main, null, head);
    };
    // the question being read goes into the address: Back from a chat opened here, or a reload, comes back to it
    let rememberTimer = null;
    const rememberNow = () => {
        clearTimeout(rememberTimer);
        const at = Number(turnAt(reader.current)?.dataset.id);
        if (!at || !root.isConnected || modal.place?.kind !== 'read') return;
        modal.place = { kind: 'read', id: at };
        trailOpen(modal.place, { step: true });
    };
    const remember = () => {
        clearTimeout(rememberTimer);
        rememberTimer = setTimeout(rememberNow, 400);
    };
    /** Questions drawn as the page shows them (their answers folded or not), each code block with its bar. */
    const drawTurns = items => {
        const holder = fragment(items.map(turn => readerTurnHtml(turn, undefined,
            { folded: readerFolded(reader.questionsOnly, reader.flipped, Number(turn.position)) })).join(''));
        const nodes = [...holder.children];
        nodes.forEach(node => node.querySelectorAll('.md')
            .forEach(box => addCodeBars(box)));
        return nodes;
    };
    const insert = (loaded, atStart) => {
        loaded.items.forEach(item => reader.turns.set(Number(item.position), item));
        const nodes = drawTurns(loaded.items);
        if (atStart) turnsBox.prepend(...nodes);
        else turnsBox.append(...nodes);
        // the to-do lists of the answers, to tick off here too (of an answer the page cuts short: its first items)
        nodes.forEach(node => {
            const answer = node.querySelector('.read-answer.md');
            const cut = Number(reader.turns.get(Number(node.dataset.pos))?.responseCut) > 0;
            if (answer) enableChecklist(answer, Number(node.dataset.id), { cut });
        });
        const turns = [...turnsBox.querySelectorAll('.read-turn')];
        const starts = dayStarts(turns.map(turn => turn.dataset.day));
        turns.forEach((turn, i) => { turn.querySelector('.read-day').hidden = !starts[i]; });
        return nodes;
    };
    const showEnds = () => {
        earlier.hidden = reader.from <= 1;
        later.hidden = reader.next == null;
        end.hidden = reader.next != null;
        status.textContent = readerShown(reader.from, reader.to, reader.total);
    };
    const renderOutline = () => {
        const shown = readerFilter(outline.items, filter.value);
        list.innerHTML = readerOutlineHtml(shown, reader.current, undefined,
            { starts: reader.starts, total: outline.total, chaptersOnly: reader.chaptersOnly });
        const words = filter.value.trim();
        note.textContent = words && !shown.length ? 'No question has these words.'
            : !words && outline.total > outline.items.length
                ? `The first ${plural(outline.items.length, 'question')} are listed.` : '';
        note.hidden = !note.textContent;
        chaptersOnly.hidden = !reader.starts.length; // offered once the conversation has a chapter
        placeSections();
    };
    const revealCurrent = () => { // the question being read stays in view in the outline, nothing else moves
        const item = list.querySelector('[aria-current="true"]');
        if (!item) return;
        const r = item.getBoundingClientRect();
        const top = outlineHead(item.closest('li')).getBoundingClientRect().top; // with its day and chapter
        const box = list.getBoundingClientRect();
        if (top < box.top) list.scrollTop -= box.top - top;
        else if (r.bottom > box.bottom) list.scrollTop += r.bottom - box.bottom;
    };
    const setCurrent = pos => {
        if (pos === reader.current) return;
        reader.current = pos;
        remember();
        list.querySelector('[aria-current="true"]')?.removeAttribute('aria-current');
        const chapter = chapterAt(reader.starts, pos); // Chapters only marks the chapter being read
        list.querySelector(!reader.chaptersOnly ? `.read-toc-item[data-read-go="${pos}"]`
            : chapter ? `.read-toc-chapter-btn[data-read-go="${chapter.position}"]`
                : '.read-toc-lead .read-toc-chapter-btn')?.setAttribute('aria-current', 'true');
        placeSections();
        revealCurrent();
    };
    const show = (pos, focus = true) => {
        const turn = turnAt(pos);
        if (!turn) return;
        main.scrollTop = turn.offsetTop - 12;
        reader.shownAt = main.scrollTop; // a short question near the end can't scroll to the top: it stays the one read
        setCurrent(pos);
        if (focus) turn.querySelector('.read-n').focus({ preventScroll: true });
    };
    const load = async (params, apply) => {
        if (reader.busy) return false;
        reader.busy = true;
        let done = false;
        try {
            const loaded = await api.conversationPart(id, { ...params, maxChars: READ_PART });
            if (root.isConnected) {
                apply(loaded);
                showEnds();
                done = true;
            }
        } catch (e) {
            toast(e.message, 'error');
        } finally {
            reader.busy = false;
        }
        if (done) requestAnimationFrame(track); // a page that isn't full yet takes the next part too
        return done;
    };
    const loadLater = () => load({ from: reader.next }, loaded => {
        insert(loaded, false);
        reader.to = loaded.to;
        reader.next = loaded.next;
    });
    const loadEarlier = () => load({ before: reader.from }, loaded => {
        const top = turnsBox.firstElementChild;
        const was = top ? top.offsetTop - main.scrollTop : 0;
        insert(loaded, true);
        reader.from = loaded.from;
        if (top) main.scrollTop = top.offsetTop - was; // what was on screen stays where it was
    });
    const loadAt = pos => load({ from: pos }, loaded => {
        turnsBox.replaceChildren();
        insert(loaded, false);
        reader.from = loaded.from;
        reader.to = loaded.to;
        reader.next = loaded.next;
    });
    /** To a question: from the page when it holds it, else the part next to the page's, else a new part from it. */
    const go = async pos => {
        if (pos < 1 || pos > reader.total) return;
        if (!turnAt(pos)) {
            if (pos === reader.next) await loadLater();
            else if (pos === reader.from - 1) await loadEarlier();
            else await loadAt(pos);
        }
        if (listen.reader === listening && !turnAt(listening.pos)) { // the question read aloud went off the page
            stopListening();
            toast(`Reading aloud stopped: press K to read from question ${pos}`);
        }
        show(pos);
    };
    /** Whether a question shows on the page, under the reading line. */
    const shows = turn => {
        const r = turn.getBoundingClientRect();
        const box = main.getBoundingClientRect();
        return r.bottom > box.top + READ_LINE && r.top < box.bottom;
    };
    const track = () => {
        if (!root.isConnected) return; // taken away (another view in the popup): 0 px high, nothing to track
        const turns = [...turnsBox.querySelectorAll('.read-turn')];
        if (turns.length && Math.abs(main.scrollTop - reader.shownAt) >= 2) {
            // the question whose top passed the line just under the top of the page; at the very end, the last one
            const atEnd = reader.next == null && main.scrollTop + main.clientHeight >= main.scrollHeight - 4;
            const at = atEnd ? turns.length - 1
                : readerCurrent(turns.map(turn => turn.offsetTop), main.scrollTop + READ_LINE);
            // read aloud, the question being heard is the one being read while it shows (Back and K carry on there)
            const heard = listen.reader === listening && !listen.done ? turnAt(listening.pos) : null;
            setCurrent(heard && shows(heard) ? listening.pos : Number(turns[at].dataset.pos));
        }
        markSection();
        // the next part loads before the end of the page is reached
        if (!later.hidden && later.offsetTop - (main.scrollTop + main.clientHeight) < 800) loadLater();
    };
    let ticking = false;
    /** track() once in the next frame, however many scrolls or folded answers ask for it before then. */
    const trackSoon = () => {
        if (ticking) return;
        ticking = true;
        requestAnimationFrame(() => {
            ticking = false;
            track();
        });
    };
    main.addEventListener('scroll', trackSoon);
    // the paragraph being read, kept in this browser a moment after the page stops: Continue reading goes back to it
    let keepTimer = null;
    const keepReaderSpot = () => {
        clearTimeout(keepTimer);
        keepTimer = setTimeout(() => {
            const turn = turnAt(reader.current);
            if (!turn || !root.isConnected) return;
            const done = reader.next == null && reader.current === reader.total
                && main.scrollTop + main.clientHeight >= main.scrollHeight - 4;
            storeReading(keepReading(storedReading(), { kind: 'read', id: Number(turn.dataset.id),
                conv: Number(outline.items[0]?.id) || id, n: reader.current, total: reader.total,
                ...spotAtLine(main, turnBoxes(turn)), done }));
        }, 600);
    };
    main.addEventListener('scroll', keepReaderSpot);
    /** Back to a kept paragraph, its question (set aside: opened) and answer unfolded; gone since: its question. */
    const resumeAt = place => {
        const turn = turnsBox.querySelector(`.read-turn[data-id="${Number(place.id)}"]`);
        if (!turn) return;
        turn.querySelectorAll(place.field === 'response' ? 'details' : 'details.read-aside-fold')
            .forEach(fold => { fold.open = true; });
        landOnSpot(main, turnBoxes(turn), place);
    };
    earlier.addEventListener('click', async () => {
        const first = reader.from;
        if (await loadEarlier()) show(first - 1); // the question just before where the page began
    });
    later.addEventListener('click', async () => {
        const next = reader.next;
        if (await loadLater()) show(next);
    });
    const setOutline = open => {
        toggle.setAttribute('aria-expanded', String(open));
        root.classList.toggle('toc-closed', !open);
        if (open) revealCurrent();
    };
    const small = () => Boolean(window.matchMedia?.('(max-width: 760px)').matches);
    list.addEventListener('click', e => {
        const section = e.target.closest('[data-section]');
        const item = section ?? e.target.closest('[data-read-go]');
        if (!item) return;
        if (small()) setOutline(false); // on a small window the outline would leave little room to read
        if (section) goToSection(reader.current, Number(section.dataset.section));
        else go(Number(item.dataset.readGo));
    });
    const setChaptersOnly = on => {
        reader.chaptersOnly = on;
        chaptersOnly.setAttribute('aria-pressed', String(on));
        renderOutline();
        revealCurrent();
    };
    chaptersOnly.addEventListener('click', () => setChaptersOnly(!reader.chaptersOnly));
    /** The question at {@code pos} now starts the chapter {@code name} (null: none), on the page and in the outline. */
    const chapterChanged = (pos, name) => {
        const turn = turnAt(pos);
        if (turn) {
            turn.querySelector('.read-chapter-row')?.remove();
            if (name) turn.querySelector('.read-day').insertAdjacentHTML('afterend', readerChapterHtml(pos, name));
            turn.querySelector('.read-chapter-new').hidden = Boolean(name);
        }
        const item = outline.items.find(entry => Number(entry.position) === pos);
        if (item) item.chapter = name;
        const data = reader.turns.get(pos);
        if (data) data.chapter = name;
        reader.starts = readerChapterStarts(outline.items);
        if (!reader.starts.length && reader.chaptersOnly) setChaptersOnly(false);
        else renderOutline();
    };
    let chapterForm = null; // the box naming a chapter, while one is open
    const closeChapterForm = focusTo => {
        if (!chapterForm) return;
        const turn = chapterForm.closest('.read-turn');
        const row = turn?.querySelector('.read-chapter-row');
        row?.removeAttribute('hidden');
        if (turn) turn.querySelector('.read-chapter-new').hidden = Boolean(row); // New chapter only without one
        chapterForm.remove();
        chapterForm = null;
        focusTo?.focus({ preventScroll: true });
    };
    /** The box to name the chapter that starts at question {@code pos}, or to rename it, over the question. */
    const openChapterForm = (pos, opener = null) => {
        const turn = turnAt(pos);
        if (!turn) return;
        closeChapterForm();
        const row = turn.querySelector('.read-chapter-row');
        const form = fragment(readerChapterFormHtml(pos)).firstElementChild;
        const box = form.querySelector('input');
        box.value = row?.querySelector('.read-chapter-name').textContent ?? '';
        if (row) row.hidden = true;
        turn.querySelector('.read-chapter-new').hidden = true; // the box is its New chapter
        turn.querySelector('.read-day').after(form);
        chapterForm = form;
        box.focus();
        box.select();
        const back = opener ?? turn.querySelector('.read-n');
        form.addEventListener('submit', async e => {
            e.preventDefault();
            if (!box.value.trim()) { // only spaces: the browser's own check lets them through
                toast('Give the chapter a name', 'error');
                return box.focus();
            }
            let saved;
            try {
                saved = await api.nameChapter(Number(turn.dataset.id), box.value);
            } catch (err) {
                toast(err.message, 'error');
                box.focus();
                return;
            }
            closeChapterForm();
            chapterChanged(pos, saved.chapter);
            turn.querySelector('.read-n').focus({ preventScroll: true });
            toast(chapterMessage(saved.chapter, pos));
        });
        form.querySelector('[data-chapter-cancel]').addEventListener('click', () => closeChapterForm(back));
        box.addEventListener('keydown', e => {
            if (e.key === 'Escape') {
                e.preventDefault(); // the chapter stays as it was; the page stays open
                closeChapterForm(back.isConnected ? back : turn.querySelector('.read-n'));
            }
        });
    };
    /** Removes the chapter that starts at question {@code pos}; Undo names it again. */
    const removeChapter = async pos => {
        const turn = turnAt(pos);
        const name = turn?.querySelector('.read-chapter-name')?.textContent;
        if (!name) return;
        const id = Number(turn.dataset.id);
        try {
            await api.removeChapter(id);
        } catch (e) {
            return toast(e.message, 'error');
        }
        chapterChanged(pos, null);
        turn.querySelector('.read-chapter-new').focus({ preventScroll: true });
        undoToast(chapterMessage(name, pos, 'removed'), async () => {
            try {
                chapterChanged(pos, (await api.nameChapter(id, name)).chapter);
                toast(chapterMessage(name, pos));
            } catch (e) {
                toast(e.message, 'error');
            }
        });
    };
    /** The question at {@code pos} now has the name {@code name} (null: none): its heading, its button, the outline. */
    const nameChanged = (pos, name) => {
        const item = outline.items.find(entry => Number(entry.position) === pos);
        if (item) item.questionName = name;
        const data = reader.turns.get(pos);
        if (data) data.questionName = name;
        const turn = turnAt(pos);
        if (turn) {
            turn.querySelector('.read-n').innerHTML = questionHeadingHtml(pos, name);
            turn.querySelector('.read-name-btn').textContent = name ? 'Rename' : 'Name it';
        }
        renderOutline();
    };
    let nameForm = null; // the box naming a question, while one is open
    const closeNameForm = focusTo => {
        if (!nameForm) return;
        nameForm.closest('.read-turn')?.querySelector('.read-name-btn')?.removeAttribute('hidden');
        nameForm.remove();
        nameForm = null;
        focusTo?.focus({ preventScroll: true });
    };
    /**
     * The box to name the question at {@code pos}, or to rename it, under its heading; saved empty, it takes the name
     * away. {@code opener}: the button it came from; {@code outline}: F2 on its line of the outline, the keys go back
     * there.
     */
    const openNameForm = (pos, { opener = null, outline: fromOutline = false } = {}) => {
        const turn = turnAt(pos);
        if (!turn) return;
        closeNameForm();
        const form = fragment(questionNameFormHtml(pos)).firstElementChild;
        const box = form.querySelector('input');
        const was = turn.querySelector('.read-qname')?.textContent ?? '';
        box.value = was;
        turn.querySelector('.read-name-btn').hidden = true; // the box is its Name it
        turn.querySelector('.read-head').after(form);
        nameForm = form;
        box.focus();
        box.select();
        const back = () => (fromOutline ? list.querySelector(`.read-toc-item[data-read-go="${pos}"]`) : null)
            ?? (opener?.isConnected ? opener : turn.querySelector('.read-n'));
        form.addEventListener('submit', async e => {
            e.preventDefault();
            if (!box.value.trim() && !was) return closeNameForm(back()); // nothing to take away
            let saved;
            try {
                saved = await api.nameQuestion(Number(turn.dataset.id), box.value);
            } catch (err) {
                toast(err.message, 'error');
                box.focus();
                return;
            }
            closeNameForm();
            nameChanged(pos, saved.questionName);
            back().focus({ preventScroll: true });
            toast(renamedMessage(saved.questionName));
        });
        form.querySelector('[data-name-cancel]').addEventListener('click', () => closeNameForm(back()));
        box.addEventListener('keydown', e => {
            if (e.key === 'Escape') {
                e.preventDefault(); // the name stays as it was; the page stays open
                closeNameForm(back());
            }
        });
    };
    /**
     * Split into chapters: where the conversation turns to a new topic (the server works it out from its words), a
     * chapter starts at each, named after it, and the outline lists the chapters; Undo takes them away again. None
     * starts next to a chapter already there.
     */
    const splitChapters = async () => {
        if (reader.splitting) return;
        reader.splitting = true;
        splitButton.setAttribute('aria-busy', 'true');
        try {
            const found = await api.suggestChapters(id);
            const started = [];
            let failed = false;
            for (const chapter of found.chapters) {
                try {
                    const saved = await api.nameChapter(chapter.id, chapter.name);
                    chapterChanged(chapter.position, saved.chapter);
                    started.push(chapter);
                } catch (e) {
                    toast(e.message, 'error');
                    failed = true;
                    break;
                }
            }
            if (started.length) {
                if (!reader.chaptersOnly) setChaptersOnly(true);
                undoToast(chapterSplitMessage(found, started), async () => {
                    try {
                        for (const chapter of started) {
                            await api.removeChapter(chapter.id);
                            chapterChanged(chapter.position, null);
                        }
                        toast(chapterSplitUndone(started.length));
                    } catch (e) {
                        toast(e.message, 'error');
                    }
                });
            } else if (!failed) toast(chapterSplitMessage(found, started));
        } catch (e) {
            toast(e.message, 'error');
        } finally {
            reader.splitting = false;
            splitButton.removeAttribute('aria-busy');
        }
    };
    splitButton.addEventListener('click', splitChapters);
    /** The question at {@code pos} drawn again from what it holds, its day shown as before; null when not on the page. */
    const redraw = pos => {
        const old = turnAt(pos);
        const data = reader.turns.get(pos);
        if (!old || !data) return null;
        const [node] = drawTurns([data]);
        node.querySelector('.read-day').hidden = old.querySelector('.read-day').hidden;
        old.replaceWith(node);
        return node;
    };
    /**
     * Sets the question at {@code pos} aside (a detour: it folds away with its answer, also next time) or brings it
     * back: on the page, in the outline and for Save as note; the keys stay on its button.
     */
    const toggleAside = async pos => {
        const data = reader.turns.get(pos);
        if (!data || !turnAt(pos) || reader.asideBusy) return;
        reader.asideBusy = true;
        const aside = !data.setAsideAt;
        const wasCurrent = pos === reader.current;
        let at = null;
        try {
            if (aside) at = (await api.setAside(Number(data.id))).setAsideAt;
            else await api.bringBack(Number(data.id));
        } catch (e) {
            return toast(e.message, 'error');
        } finally {
            reader.asideBusy = false;
        }
        data.setAsideAt = at;
        const item = outline.items.find(entry => Number(entry.position) === pos);
        if (item) item.setAsideAt = at;
        if (chapterForm?.closest('.read-turn') === turnAt(pos)) closeChapterForm();
        const turn = redraw(pos);
        renderOutline();
        if (wasCurrent) show(pos, false); // folded near the end, a shorter page would make the one before current
        if (listen.reader === listening && pos === listening.pos) replan();
        turn?.querySelector('[data-read-aside]').focus({ preventScroll: true });
        toast(asideMessage(pos, aside));
        trackSoon(); // a shorter page may need the next part
    };
    // Listen (K): the page read aloud from the question being read, each question and then its answer, to the end
    const what = part.kind === 'session' ? 'session' : 'conversation';
    const listenBtn = find('.read-listen');
    listenBtn.hidden = !globalThis.speechSynthesis;
    const settled = async () => { // a part on its way to the page first
        while (reader.busy) await new Promise(done => setTimeout(done, 50));
    };
    /**
     * The first question from {@code pos} on ({@code delta} -1: back) with words to read as the page shows it, with
     * its sentences and the key its place is kept under; the part next to the page loads when the reading gets there.
     * Null at an end, or once the page is gone.
     */
    const readable = async (pos, delta = 1) => {
        for (let at = pos; at >= 1 && at <= reader.total; at += delta) {
            await settled();
            if (!root.isConnected) return null;
            if (!turnAt(at) && at === (delta > 0 ? reader.next : reader.from - 1)) {
                await (delta > 0 ? loadLater() : loadEarlier());
                await settled();
            }
            const turn = turnAt(at);
            if (!turn) return null;
            const plan = turnPlan(turn);
            if (plan.length) return { pos: at, plan, key: `read-${turn.dataset.id}` };
        }
        return null;
    };
    /** The page's side of reading it aloud (listen.reader while the player is out): see listenToQuestion. */
    const listening = {
        opener: listenBtn, area: main, pos: 0, key: '', readable,
        question: () => ({ n: listening.pos, total: reader.total, what }),
        /** The question read to its end, or gone out of sight: on to the next one the page shows; none left: done. */
        next: async () => {
            const { pos } = listening;
            const playing = listen.playing;
            const found = await readable(pos + 1);
            if (listen.reader !== listening || listening.pos !== pos || listen.playing !== playing) return; // moved on
            if (found) {
                listenToQuestion(found, { speak: playing });
                followHeard();
            } else {
                finishListening();
            }
        },
        /** The player's ends: the question before or after, read from its start (paused: marked there). */
        step: async delta => {
            const { pos } = listening;
            const found = await readable(pos + delta, delta);
            if (found && listen.reader === listening && listening.pos === pos) {
                listenToQuestion(found, { bring: true, speak: listen.playing });
                followHeard();
            }
        },
        /** Play again, once finished: from the first question. */
        again: async () => {
            if (!turnAt(1) && !await loadAt(1)) return;
            const found = await readable(1);
            if (found && listen.reader === listening) {
                listenToQuestion(found, { bring: true });
                followHeard();
            }
        },
    };
    /** The question read aloud is the one being read once it shows (on to one already in view: nothing scrolls). */
    const followHeard = () => {
        const turn = turnAt(listening.pos);
        if (listen.reader === listening && turn && shows(turn)) setCurrent(listening.pos);
    };
    /**
     * What the page shows of the question read aloud changed (its answer folded or shown, the question set aside):
     * the reading goes on over what it shows now, at the same sentence; that one out of sight, at the next question.
     */
    const replan = () => {
        if (listen.reader !== listening || listen.done) return;
        const turn = turnAt(listening.pos);
        const plan = turn ? turnPlan(turn) : [];
        const now = listen.plan[listen.at];
        const nth = listen.plan.slice(0, listen.at + 1).filter(s => s.text === now?.text).length;
        let seen = 0;
        const at = plan.findIndex(s => s.text === now?.text && ++seen === nth);
        if (at < 0) return listening.next();
        Object.assign(listen, { plan, left: wordsLeftOf(plan), at });
        markListening(false);
    };
    /** The words selected on the page: the question they start in, and where; null for none. */
    const selectedStart = () => {
        const selection = window.getSelection();
        if (!selection?.rangeCount || selection.isCollapsed) return null;
        const { startContainer: node, startOffset: offset } = selection.getRangeAt(0);
        const turn = (node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement)?.closest('.read-turn');
        return turn && turnsBox.contains(turn) ? { pos: Number(turn.dataset.pos), node, offset } : null;
    };
    /** Listen or K: read aloud from the words selected on the page, else from the question being read. */
    const listenHere = () => {
        const point = selectedStart();
        if (point) window.getSelection()?.removeAllRanges(); // the sentence being read is marked instead
        const from = point?.pos ?? (reader.current || reader.from);
        return startReaderListening(listening, from, { point }).then(followHeard);
    };
    // pressed while the player is out: it goes away
    listenBtn.addEventListener('click', () => (listen.reader === listening ? stopListening() : listenHere()));
    // K: pause and carry on while reading (words selected: from them); else read aloud from here
    root.addEventListener('reader-listen', () => (listen.reader === listening && !selectedStart() ? playOrPause()
        : listenHere()));
    turnsBox.addEventListener('click', e => {
        const open = e.target.closest('[data-read-open]');
        if (open) {
            rememberNow(); // Back comes back to this question
            return openPrompt(Number(open.dataset.readOpen), { focusTitle: true });
        }
        const naming = e.target.closest('[data-read-name]');
        if (naming) return openNameForm(Number(naming.dataset.readName), { opener: naming });
        const name = e.target.closest('[data-chapter-new], [data-chapter-rename]');
        if (name) return openChapterForm(Number(name.dataset.chapterNew ?? name.dataset.chapterRename), name);
        const remove = e.target.closest('[data-chapter-remove]');
        if (remove) return removeChapter(Number(remove.dataset.chapterRemove));
        const aside = e.target.closest('[data-read-aside]');
        if (aside) return toggleAside(Number(aside.dataset.readAside));
        const keep = e.target.closest('[data-read-beside]');
        if (keep) return keepBeside({ kind: 'chat', id: Number(keep.dataset.readBeside) });
    });
    filter.addEventListener('input', renderOutline);
    filter.addEventListener('keydown', e => {
        if (e.key === 'Enter') {
            e.preventDefault();
            const first = list.querySelector(reader.chaptersOnly ? '[data-read-go]' : '.read-toc-item[data-read-go]');
            if (first) go(Number(first.dataset.readGo));
        } else if (e.key === 'Escape' && filter.value) {
            e.preventDefault(); // clears the words; the next Escape closes
            filter.value = '';
            renderOutline();
        }
    });
    toggle.addEventListener('click', () => setOutline(toggle.getAttribute('aria-expanded') !== 'true'));
    // Questions only: every answer folded away (or every one shown), the question being read kept at the top
    foldAll.addEventListener('click', () => {
        const on = !reader.questionsOnly;
        reader.questionsOnly = on;
        reader.flipped.clear();
        storeQuestionsOnly(on);
        foldAll.setAttribute('aria-pressed', String(on));
        foldAll.title = foldAllTitle(on);
        turnsBox.querySelectorAll('details.read-fold').forEach(fold => { fold.open = !on; });
        if (reader.current) show(reader.current, false);
        trackSoon(); // a shorter page may need the next part
    });
    // an answer opened or folded by hand, or opened by the browser's find, stays so when its part loads again
    turnsBox.addEventListener('toggle', e => {
        const fold = e.target;
        if (listen.reader === listening && Number(fold.closest('.read-turn')?.dataset.pos) === listening.pos) replan();
        if (fold.matches?.('details.read-aside-fold')) return trackSoon(); // opened only for now: set aside it stays
        if (!fold.matches?.('details.read-fold')) return;
        const pos = Number(fold.closest('.read-turn').dataset.pos);
        if (fold.open === !reader.questionsOnly) reader.flipped.delete(pos);
        else reader.flipped.add(pos);
        trackSoon();
    }, true); // 'toggle' doesn't bubble
    root.addEventListener('reader-step', e => go((reader.current || reader.from) + e.detail));
    root.addEventListener('reader-chapter', () => openChapterForm(reader.current || reader.from));
    // F2: the question picked in the outline, else the one that has the keys, else the one being read
    root.addEventListener('reader-name', async e => {
        const picked = e.detail?.closest?.('.read-toc-item[data-read-go]');
        if (picked && list.contains(picked)) {
            const pos = Number(picked.dataset.readGo);
            if (small()) setOutline(false); // as a pick there: the outline would leave little room for the box
            await go(pos);
            return openNameForm(pos, { outline: !small() });
        }
        const focused = turnsBox.contains(document.activeElement)
            ? document.activeElement.closest('.read-turn') : null;
        openNameForm(focused ? Number(focused.dataset.pos) : reader.current || reader.from);
    });
    // A: the question that has the keys, else the one being read
    // B: the answer to the question being read, kept beside
    root.addEventListener('reader-beside', () => {
        const id = Number(turnAt(reader.current || reader.from)?.dataset.id);
        if (id) keepBeside({ kind: 'chat', id });
    });
    root.addEventListener('reader-aside', () => {
        const focused = turnsBox.contains(document.activeElement)
            ? document.activeElement.closest('.read-turn') : null;
        toggleAside(focused ? Number(focused.dataset.pos) : reader.current || reader.from);
    });
    if (small()) setOutline(false); // a small window: the outline waits behind its button
    insert(part, false);
    showEnds();
    renderOutline();
    openModal({ title: readerTitle(part, outline.items[0]?.prompt), body: root, reader: true,
        place: { kind: 'read', id }, travel, foot: [
            button('Save as note', 'btn btn-outline', () => openKeepForm({ outline, part, back: () =>
                openReader(Number(turnAt(reader.current)?.dataset.id) || id) }), {
                title: 'Keep the questions worth keeping, with their answers, as one note' }),
            button('Close', 'btn btn-primary', closeModal)] });
    hlUi.chat = null; // the keys of an open chat (K, H, A) have no chat here
    show(last ? part.to : part.from);
    if (resume) resumeAt(resume);
    requestAnimationFrame(track);
    return true;
}

// ---------------------------------------------------------------- modal + confirm

/**
 * {@code escape}: what Escape does instead of closing (a page opened from another goes back to it, like its Back).
 * {@code keep}: the popup closed by an Escape the browser didn't let be stopped, with words not saved: where it was
 * ({ focus, scroll }), to show it again as it was. {@code after}: what runs once it closed (going back, all the same).
 */
const modal = { snapshot: null, focusBack: null, place: null, escape: null, keep: null, after: null };

/** Values of every form control in the modal: a form is "dirty" when they differ from the snapshot taken at open. */
function formValues() {
    return [...el.modalBody.querySelectorAll('input, textarea, select')]
        .map(c => (c.type === 'checkbox' || c.type === 'radio' ? String(c.checked) : c.value)).join('\u0000');
}

/** {@code form: true} guards Escape, the backdrop, Close and Cancel against losing unsaved edits. */
/** Remembered on this PC (the browser's storage): whoever reads answers full screen gets the next one that way too. */
const FULL_SCREEN_KEY = 'promptbackup.fullScreenPopups';

function wantsFullScreen() {
    try {
        return localStorage.getItem(FULL_SCREEN_KEY) === '1';
    } catch {
        return false;
    }
}

/** Fills the window with the popup, or gives it its usual size; {@code remember} keeps the choice for next time. */
function setFullScreen(on, remember = true) {
    el.modal.classList.toggle('full', on);
    el.modalFull.setAttribute('aria-pressed', String(on));
    el.modalFull.setAttribute('aria-label', on ? 'Exit full screen' : 'Full screen');
    el.modalFull.title = on ? 'Exit full screen (F)' : 'Full screen (F)';
    el.modalFull.innerHTML = on ? ICONS.shrink : ICONS.expand;
    if (!remember) return;
    try {
        localStorage.setItem(FULL_SCREEN_KEY, on ? '1' : '0');
    } catch {
        // storage switched off: the choice lasts until the popup closes
    }
}

function toggleFullScreen() {
    if (!el.modal.open || el.modalFull.hidden) return;
    setFullScreen(!el.modal.classList.contains('full'));
}

/** The data that names a card in the list, one per kind of card. */
const CARD_KEYS = ['id', 'first', 'hl', 'trash', 'block'];

/**
 * A selector that finds a card's button again once the list was drawn anew (a rename in the open chat draws it
 * again, and the button that opened the chat is gone with the old list): its card's key and its data-act.
 */
function cardButtonSelector(cardData, act) {
    const key = CARD_KEYS.find(k => /^\d+$/.test(String(cardData?.[k] ?? '')));
    return key && /^[a-z-]+$/.test(act ?? '')
        ? `#results .card[data-${key}="${cardData[key]}"] [data-act="${act}"]` : null;
}

function openModal({ title, body, foot = [], narrow = false, form = false, reader = false, place = null, step = false,
    travel = false, escape = null }) {
    stopListening();
    modal.escape = escape;
    hideContinue(); // reading something now: the offer to go back to where you stopped is not needed
    el.modalTitle.textContent = title;
    el.modalBody.replaceChildren(...(Array.isArray(body) ? body : [body]));
    el.modalFoot.replaceChildren(...foot);
    el.modal.classList.toggle('narrow', narrow);
    el.modal.classList.toggle('reading', reader); // a conversation on one page: the page takes the popup's height
    el.modalFull.hidden = narrow; // short questions (confirmations) stay small
    setFullScreen(!narrow && wantsFullScreen(), false);
    if (!el.modal.open) {
        const opener = document.activeElement;
        const card = opener?.closest?.('#results .card');
        modal.focusBack = card ? cardButtonSelector(card.dataset, opener.dataset.act) : null;
        el.modal.showModal();
    }
    el.modalBody.scrollTop = 0;
    modal.snapshot = form ? formValues() : null;
    // a chat, a conversation on one page or a note is a place: the history follows it; a form or a list over it is not
    modal.place = place;
    if (place) {
        trailOpen(place, { step, travel });
    } else {
        trailGuard(); // over the first page (a chat opened from a link), Back closes the form, not the app
        trail.changed();
    }
    besideOnPlace(); // what is kept beside shows beside a chat, a conversation or a note
}

function closeModal() {
    modal.snapshot = null;
    modal.place = null;
    modal.escape = null;
    modal.keep = null;
    modal.after = null;
    if (el.modal.open) el.modal.close();
    trailClosed(); // back to the list under it: Forward opens it again
}

function isDirty() {
    return (modal.snapshot !== null && modal.snapshot !== formValues()) || noteUnsaved();
}

/** A highlight's note is open in the chat with words not saved yet. */
function noteUnsaved() {
    const pop = hlUi.pop;
    return Boolean(pop?.node.isConnected && pop.area.value !== pop.original);
}

/** Runs {@code next} (default: close) unless the open form has unsaved edits and the user wants to keep them. */
async function leaveModal(next = closeModal) {
    if (isDirty() && !await confirmDialog('Discard your unsaved changes?', 'Discard changes')) {
        return;
    }
    modal.snapshot = null;
    next();
}

/**
 * What Escape on the popup does (its cancel event): close what is over it (a highlight's note, the Highlight bar), go
 * back where it came from, ask before edits are lost, or close. When the browser won't let it be stopped (Chrome, after
 * Escapes with no click or key in between) the popup closes whatever is done: then nothing typed is lost ('keep': it is
 * shown again as it was, and no question is left behind), or it goes back where it came from once closed.
 */
function escapeStep({ cancelable, note = false, bar = false, back = false, unsaved = false }) {
    if (!cancelable) return unsaved ? 'keep' : back ? 'close, then back' : 'close';
    if (note) return 'note';
    if (bar) return 'bar';
    if (back) return 'back';
    return unsaved ? 'ask' : 'close';
}

/** Shows a closed popup again with what it had: the same content, scrolled where it was, the keys in the same field. */
function showAgain(dialog, body, { focus, scroll }) {
    dialog.showModal();
    body.scrollTop = scroll;
    if (focus && dialog.contains(focus)) focus.focus();
}

/** The popup the browser closed with words not saved: shown again as it was, saying how to leave without them. */
function keepOpen() {
    const kept = modal.keep;
    modal.keep = null;
    showAgain(el.modal, el.modalBody, kept);
    toast('Your unsaved changes are kept. To leave without them, use Cancel or Close.');
}

function fragment(html) {
    const div = document.createElement('div');
    div.innerHTML = html;
    return div;
}

/**
 * Confirmation in a native dialog (never window.confirm). Resolves true when confirmed; Escape cancels. The confirming
 * button has the focus, or Cancel when `cancelFirst` (a question to think about: Enter doesn't say yes to it).
 */
function confirmDialog(message, confirmLabel = 'Delete', confirmClass = 'btn btn-danger', cancelFirst = false) {
    return new Promise(resolve => {
        const dialog = document.createElement('dialog');
        dialog.className = 'modal narrow';
        dialog.setAttribute('role', 'alertdialog');
        dialog.setAttribute('aria-labelledby', 'confirm-title');
        dialog.setAttribute('aria-describedby', 'confirm-body');
        dialog.innerHTML = `<header class="modal-head"><h2 id="confirm-title">Please confirm</h2></header>
            <div class="modal-body" id="confirm-body">${escapeHtml(message)}</div><footer class="modal-foot"></footer>`;
        let confirmed = false;
        const ok = button(confirmLabel, confirmClass, () => { confirmed = true; dialog.close(); });
        const cancel = button('Cancel', 'btn btn-outline', () => dialog.close());
        dialog.querySelector('.modal-foot').append(cancel, ok);
        dialog.addEventListener('close', () => { dialog.remove(); resolve(confirmed); });
        document.body.append(dialog);
        dialog.showModal();
        (cancelFirst ? cancel : ok).focus();
    });
}

function formRow(label, control) {
    const row = document.createElement('div');
    row.className = 'form-row';
    const id = `f-${Math.random().toString(36).slice(2, 8)}`;
    control.id = id;
    const l = document.createElement('label');
    l.htmlFor = id;
    l.textContent = label;
    row.append(l, control);
    return row;
}

function input(value = '', attrs = {}) {
    const i = document.createElement('input');
    i.className = 'form-field';
    i.value = value ?? '';
    Object.entries(attrs).forEach(([k, v]) => i.setAttribute(k, v));
    return i;
}

function textarea(value = '', tall = false) {
    const t = document.createElement('textarea');
    t.className = `form-field${tall ? ' tall' : ''}`;
    t.value = value ?? '';
    t.spellcheck = false;
    return t;
}

function errorSpan() {
    const span = document.createElement('span');
    span.className = 'form-error';
    span.setAttribute('role', 'alert'); // screen readers read the reason out when it appears
    return span;
}

// ---------------------------------------------------------------- prompts: view / edit / add / delete

/**
 * Opens an answer; {@code code}: a block of the code library to scroll to and mark; {@code find}: the words "Find in
 * this conversation" looked for, carried to this question of the same conversation, with where the focus goes.
 */
async function openPrompt(id, { focusTitle = false, code = null, highlightId = null, find = null, step = false,
    travel = false, passage = null, resume = null, checklist = false } = {}) {
    let entry;
    let highlights;
    try {
        // its highlights are extra: if they can't be read, the chat shows without them
        [entry, highlights] = await Promise.all([api.getPrompt(id), api.promptHighlights(id).catch(() => [])]);
    } catch (e) {
        toast(e.message, 'error');
        return false;
    }
    // an imported chat leads back to the original: ChatGPT's or Claude's page of it, or a Claude Code session's command
    const origin = chatOrigin(entry.source, entry.conversationId, workspaceFolder(entry.workspace));
    const body = fragment(`
        <div class="detail-meta">
            ${wsChipHtml(entry.workspace)}
            <span class="card-meta">${meta(formatDate(entry.createdAt), entry.model, toolName(entry.source),
                entry.updatedAt !== entry.createdAt ? `edited ${formatDate(entry.updatedAt)}` : '')}</span>
            <span class="card-tags">${chips(entry.tags)}</span>
        </div>
        ${originLineHtml(origin)}
        <p class="hl-tip"${totalHighlights() > 0 ? ' hidden' : ''}>Select words in the question or the answer to
            highlight them, add a note or ask an AI about them. Highlights all come together under
            <b>Highlights</b>.</p>
        <nav class="thread" aria-label="Conversation" hidden></nav>
        <p class="asked" hidden></p>
        <div class="section-label">Prompt <span><button class="text-btn" data-qname aria-keyshortcuts="F2"
            title="${QUESTION_NAME_TITLE}">${entry.questionName ? 'Rename' : 'Name it'}</button>
            <button class="text-btn" data-raw>Raw</button>
            <button class="text-btn" data-copy="prompt">Copy</button>
            ${saveToLibraryHtml(entry.id)}</span></div>
        <div class="prompt-full md"></div>
        <div class="section-label">Response <span><button class="text-btn" data-sections aria-expanded="false"
            aria-controls="sections-${entry.id}" title="Go to a part of this answer by its headings"
            hidden>Sections</button>
            <button class="text-btn" data-listen aria-pressed="false"
            aria-keyshortcuts="K" title="${LISTEN_TITLE}"${globalThis.speechSynthesis && entry.response ? '' : ' hidden'
            }>Listen</button>
            <button class="text-btn" data-keep-beside aria-keyshortcuts="B"
            title="${keepBesideTitle('chat')}">Keep beside</button>
            <button class="text-btn" data-copy="response">Copy</button></span></div>
        <ol class="thread-list section-list" id="sections-${entry.id}" aria-label="Sections of the answer"
            hidden></ol>
        <div class="response-full md"></div>
        <section class="related" aria-label="Related answers" hidden>
            <div class="section-label">Related answers</div>
            <ul class="related-list"></ul>
        </section>`);
    // whether this chat's conversation is pinned to the top of the sidebar, whether AI tools list it to pick in a new
    // session, and whether they may read it: three buttons at the end of the line over it, each filled while on
    const pin = pinButton(entry.id, Boolean(entry.pinnedAt), 'btn btn-outline btn-sm');
    const aiPin = aiPinButton(entry.id, Boolean(entry.aiPinnedAt), 'btn btn-outline btn-sm');
    const aiHide = aiHideButton(entry.id, Boolean(entry.aiHiddenAt), 'btn btn-outline btn-sm');
    body.querySelector('.detail-meta').append(pin, aiPin, aiHide);
    body.querySelector('.origin-copy')?.addEventListener('click', e => copyOrigin(e.currentTarget));
    const chat = { entry, highlights, raw: false, find: find?.result ? { q: find.q, result: find.result } : null,
        boxes: { prompt: body.querySelector('.prompt-full'), response: body.querySelector('.response-full') } };
    bindQuestionName(body.querySelector('[data-qname]'), chat);
    const responseBox = chat.boxes.response;
    const sectionsButton = body.querySelector('[data-sections]');
    const sectionsList = body.querySelector('.section-list');
    /** The sections of the answer as it shows, over it: none in Raw, or for an answer with fewer than two headings. */
    const showSections = () => {
        const { sections } = answerHeadings(chat.raw ? null : responseBox);
        sectionsButton.hidden = !sections.length;
        sectionsButton.textContent = sectionsLabel(sections.length);
        sectionsList.innerHTML = sectionItemsHtml(sections);
        if (!sections.length) {
            sectionsList.hidden = true;
            sectionsButton.setAttribute('aria-expanded', 'false');
        }
    };
    const show = (field, raw) => {
        const box = chat.boxes[field];
        const text = entry[field];
        if (raw) {
            const area = document.createElement('textarea');
            area.className = 'raw-text';
            area.name = `raw-${field}`;
            area.setAttribute('aria-label', field === 'prompt' ? 'Prompt as stored' : 'Response as stored');
            area.readOnly = true;
            area.spellcheck = false;
            area.value = text;
            area.rows = Math.min(24, Math.max(3, text.split('\n').length + 1));
            box.replaceChildren(area);
            return;
        }
        const top = box.scrollTop;
        box.innerHTML = text ? markdown(text) : `<span class="muted">${field === 'prompt' ? '' : 'No response stored'}</span>`;
        if (field === 'response') chat.checklist = enableChecklist(box, entry.id); // its to-do list, to tick off
        addCodeBars(box);
        if (text) paintHighlights(box, chat.highlights.filter(h => h.field === field));
        const words = findTermsPattern(chat.find?.result.terms); // found in the conversation, else the list's search
        highlight(box, words ?? highlightPattern(state.q, state.mode), words ? 'find-hit' : '');
        box.scrollTop = top;
        if (field === 'response' && listen.chat === chat) relisten();
    };
    const render = raw => {
        if (listen.chat === chat) stopListening();
        chat.raw = raw;
        closeHighlightBar();
        closeHighlightNote();
        show('prompt', raw);
        show('response', raw);
        showSections();
    };
    chat.repaint = field => show(field, false);
    render(false);
    hlUi.chat = chat;
    reading.chat = chat;
    // highlights: select text to get "Highlight" over it; a click or Enter on a highlight opens its note
    body.addEventListener('mouseup', () => setTimeout(() => offerHighlight(chat), 0));
    body.addEventListener('keyup', e => {
        if (e.shiftKey || e.key === 'Shift') offerHighlight(chat);
    });
    body.addEventListener('click', e => {
        const mark = e.target.closest('mark.hl');
        if (!mark || e.target.closest('a, button, video, audio') || String(window.getSelection() ?? '')) return;
        openHighlightNote(chat, Number(mark.dataset.hl));
    });
    body.addEventListener('keydown', e => {
        const mark = e.target.closest?.('mark.hl');
        if (mark && (e.key === 'Enter' || e.key === ' ') && !e.repeat) {
            e.preventDefault();
            openHighlightNote(chat, Number(mark.dataset.hl));
        }
    });
    body.querySelector('[data-raw]').addEventListener('click', e => {
        const raw = e.target.textContent === 'Raw';
        e.target.textContent = raw ? 'Formatted' : 'Raw';
        render(raw);
        body.querySelector('[data-listen]').hidden = raw || !globalThis.speechSynthesis || !entry.response;
    });
    // Listen: pressed while the player is out; pressed again, the player goes away
    body.querySelector('[data-listen]').addEventListener('click', () => (listen.chat === chat ? stopListening()
        : toggleListening(chat)));
    // Sections: the headings of a long answer, each a button to its part, at the top of the box, with the keys there
    sectionsButton.addEventListener('click', () => {
        sectionsList.hidden = !sectionsList.hidden;
        sectionsButton.setAttribute('aria-expanded', String(!sectionsList.hidden));
    });
    sectionsList.addEventListener('click', e => {
        const item = e.target.closest('[data-section]');
        const head = item && answerHeadings(responseBox).elements[Number(item.dataset.section)];
        if (!head) return;
        sectionsList.hidden = true; // picked: the answer gets the room, with Sections right over it
        sectionsButton.setAttribute('aria-expanded', 'false');
        if (scrollsAlone(responseBox)) { // its box at the top of the popup, under its line
            const label = sectionsButton.closest('.section-label');
            el.modalBody.scrollTop += label.getBoundingClientRect().top - el.modalBody.getBoundingClientRect().top - 8;
        }
        landOn(el.modalBody, responseBox, head);
    });
    body.querySelector('[data-template]').addEventListener('click', () => openTemplateForm(null,
        { body: entry.prompt, back: () => openPrompt(entry.id) }));
    body.querySelector('[data-keep-beside]').addEventListener('click', () => keepBeside({ kind: 'chat', id: entry.id }));
    body.querySelectorAll('[data-copy]').forEach(b => b.addEventListener('click', () => {
        navigator.clipboard.writeText(entry[b.dataset.copy]).then(() => toast(`${b.dataset.copy === 'prompt' ? 'Prompt' : 'Response'} copied`));
    }));
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    openModal({
        title: chatTitle(entry),
        body,
        place: { kind: 'chat', id: entry.id, hl: highlightId ?? null },
        step,
        travel,
        foot: [
            button('Delete', 'btn btn-danger', () => deletePrompts([entry.id], true)),
            spacer,
            button(entry.starredAt ? 'Starred' : 'Star', 'btn btn-outline star-btn',
                e => setStar(entry.id, e.currentTarget.getAttribute('aria-pressed') !== 'true', entry.workspaceId),
                { 'aria-pressed': String(entry.starredAt != null), 'data-id': entry.id, 'aria-keyshortcuts': 'S',
                    title: entry.starredAt ? STAR_TITLE.on : STAR_TITLE.off }, 'star'),
            button(remindButtonLabel(entry.remindOn, localDay()), 'btn btn-outline remind-btn',
                e => openRemindDialog({ id: entry.id, day: entry.remindOn ?? null, opener: e.currentTarget }),
                { 'data-id': entry.id, 'aria-keyshortcuts': 'L',
                    title: 'Pick a day to come back to this chat: it shows under Reminders from then on (L)' }, 'bell'),
            button('Continue in new chat', 'btn btn-outline', () => continueConversation(entry), {
                title: 'Copy this conversation as one message, to carry on in a new chat in any AI tool' }),
            button('Export', 'btn btn-outline', () => exportPrompt(entry), {
                title: 'Save this answer or its whole conversation as a Markdown file, a PDF or a web page' }),
            button('📝 Save as note', 'btn btn-outline', () => openPromoteForm(entry)),
            button('Move', 'btn btn-outline move-btn', () => movePrompt(entry), { 'aria-keyshortcuts': 'M',
                title: 'Move this chat or its whole conversation to another workspace (M)' }),
            button('Edit', 'btn btn-outline', () => openPromptForm(entry)),
            button('Close', 'btn btn-primary', closeModal),
        ],
    });
    if (focusTitle) {
        el.modalTitle.tabIndex = -1; // the clicked related answer is gone: keep keyboard users in the dialog
        el.modalTitle.focus();
    }
    if (code) revealCode(responseBox, code);
    if (checklist) chat.checklist?.then(list => list && landOnChecklist(responseBox));
    if (highlightId) revealHighlight(highlightId);
    const above = Promise.allSettled([showThread(entry.id, body.querySelector('.thread'), chat, find?.focus ?? null),
        showAsked(entry, body.querySelector('.asked'))]);
    showRelated(entry.id, body.querySelector('.related'));
    if (passage) above.then(() => revealPassage(chat, passage)); // once what shows above it is in place
    if (resume) above.then(() => landOnSpot(el.modalBody, chat.boxes, resume));
    return true;
}

/** The thread bar's text and the answers before and after this one; null when the answer stands alone. */
function threadNav(thread, id) {
    if (!thread || thread.total < 2) return null;
    const at = thread.items.findIndex(item => item.id === id);
    return {
        label: `${thread.kind === 'conversation' ? 'Conversation' : 'Same session'} · ${thread.position} of ${thread.total}`,
        prev: at > 0 ? thread.items[at - 1].id : null,
        next: at >= 0 && at < thread.items.length - 1 ? thread.items[at + 1].id : null,
    };
}

const THREAD_HINT = {
    conversation: 'Answers from the same conversation, in the order they were asked',
    session: 'Answers the same AI tool saved in this workspace, less than an hour apart',
};

/**
 * The open answer's thread bar: where it sits in its conversation (or session), Previous and Next (also the ← and →
 * keys), and every question of the thread, numbered, to jump to. Loaded after the answer shows; left out when the
 * answer stands alone or the thread can't be loaded.
 */
async function showThread(id, bar, chat = null, findFocus = null) {
    let thread;
    try {
        thread = await api.promptThread(id);
    } catch {
        return;
    }
    const nav = threadNav(thread, id);
    if (!nav || !bar.isConnected) return;
    if (chat) chat.thread = thread; // naming the question shows in its list at once
    const at = thread.items.findIndex(item => item.id === id);
    const first = thread.position - at; // the number of the first question in the list
    const step = (to, label, key) => `<button type="button" class="btn btn-outline btn-sm" data-thread-go="${to ?? ''}"
        aria-keyshortcuts="${key}"${to ? '' : ' disabled'}>${label}</button>`;
    bar.innerHTML = `${step(nav.prev, '‹ Previous', 'ArrowLeft')}
        <span class="thread-pos" title="${THREAD_HINT[thread.kind]}">${
            threadPlaceHtml(nav.label, thread, chat?.entry.conversationTitle)}</span>
        ${step(nav.next, 'Next ›', 'ArrowRight')}
        ${chat && thread.kind === 'conversation' ? `<button type="button" class="text-btn thread-rename"
            title="Name this conversation, for each of its chats">${chat.entry.conversationTitle ? 'Rename' : 'Name it'
            }</button>` : ''}
        <button type="button" class="text-btn thread-toggle" aria-expanded="false">All ${thread.total} questions</button>
        <button type="button" class="text-btn read-btn" aria-keyshortcuts="R" title="${
            `Every question and answer of this ${thread.kind} on one page, with its questions to jump to (R)`
            }">Read on one page</button>
        <ol class="thread-list" hidden>${thread.items.map((item, i) => `<li><button type="button" class="thread-item"
            data-thread-go="${Number(item.id)}"${item.id === id ? ' aria-current="true"' : ''}><span class="thread-n">${first + i
            }</span><span class="related-star">${item.starredAt ? ICONS.star : ''}</span><span class="thread-q">${
            escapeHtml(listedQuestion(item))}</span><span class="thread-time">${
            escapeHtml(formatDate(item.createdAt))}</span></button></li>`)
            .join('')}</ol>
        ${chat ? threadFindHtml(thread.kind) : ''}`;
    bar.addEventListener('click', e => {
        if (e.target.closest('.read-btn')) {
            openReader(id);
            return;
        }
        const toggle = e.target.closest('.thread-toggle');
        if (toggle) {
            const list = bar.querySelector('.thread-list:not(.find-list)');
            list.hidden = !list.hidden;
            toggle.setAttribute('aria-expanded', String(!list.hidden));
            if (!list.hidden) list.querySelector('[aria-current]')?.scrollIntoView({ block: 'nearest' });
            return;
        }
        const to = Number(e.target.closest('[data-thread-go]')?.dataset.threadGo);
        if (to && to !== id) openPrompt(to, { focusTitle: true, step: true, find: chat?.find });
    });
    bar.hidden = false;
    if (chat && thread.kind === 'conversation') bindRename(bar, thread, chat, nav.label);
    if (chat) bindThreadFind(bar, thread, chat, findFocus);
}

// ---------------------------------------------------------------- back to the original chat

/** A conversation's id as ChatGPT, Claude and Claude Code make them: a UUID, and nothing else. */
const ORIGIN_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** What Claude Code does with old sessions, said beside its resume command. */
const RESUME_NOTE = 'Claude Code deletes sessions older than 30 days, unless its cleanupPeriodDays setting says '
    + 'otherwise';

/**
 * The command that picks Claude Code session {@code id} up again: in its project folder {@code folder} when that can
 * be written as it is between single quotes (PowerShell and other shells alike), else on its own.
 */
function resumeCommand(id, folder) {
    const plain = typeof folder === 'string' && folder !== '' && folder === folder.trim()
        && !/['\u0000-\u001f\u007f]/.test(folder);
    return plain ? `cd '${folder}'; claude --resume ${id}` : `claude --resume ${id}`;
}

/**
 * Where an imported conversation came from, to go back to it: ChatGPT's or Claude's page of it ({@code url}), or the
 * command that resumes a Claude Code session ({@code command}, in {@code folder} when known). Only for the chats of
 * those imports, with an id of the exact form the service makes; null for anything else (a chat an AI tool saved,
 * whatever its id, or any other id).
 */
function chatOrigin(source, conversationId, folder = null) {
    if (typeof conversationId !== 'string' || !ORIGIN_ID.test(conversationId)) return null;
    if (source === 'chatgpt-export') return { service: 'ChatGPT', url: `https://chatgpt.com/c/${conversationId}` };
    if (source === 'claude-export') return { service: 'Claude', url: `https://claude.ai/chat/${conversationId}` };
    if (source === 'claude-code-import') {
        return { service: 'Claude Code', command: resumeCommand(conversationId, folder) };
    }
    return null;
}

/** The workspace's project folder, if it has one (a Claude Code session is resumed there). */
function workspaceFolder(name) {
    return state.workspaces.find(w => w.name === name)?.path ?? null;
}

/**
 * The controls that lead back to the original: "Open in ChatGPT" (or Claude), a link that opens only when clicked,
 * in the person's own browser, with Copy link beside it; for a Claude Code session, Copy resume command. Empty for
 * none.
 */
function originHtml(origin) {
    if (!origin) return '';
    if (origin.command) {
        const command = escapeHtml(origin.command);
        return `<button type="button" class="btn btn-outline btn-sm origin-copy" data-origin-copy="${command}" `
            + `aria-label="Copy the command that resumes this session in Claude Code" title="${command}">Copy resume `
            + 'command</button>';
    }
    const url = escapeHtml(origin.url);
    return `<a class="btn btn-outline btn-sm origin-open" href="${url}" target="_blank" rel="noopener noreferrer" `
        + `aria-label="Open this conversation in ${origin.service} (opens your browser)" title="${url}">Open in ${
            origin.service} <span aria-hidden="true">↗</span></a><button type="button" class="text-btn origin-copy" `
        + `data-origin-copy="${url}" aria-label="Copy the link to this conversation in ${origin.service}">Copy link`
        + '</button>';
}

/** Under an open chat's details: the controls, and beside a resume command the plain note on old sessions. */
function originLineHtml(origin) {
    if (!origin) return '';
    return `<p class="origin-line">${originHtml(origin)}${
        origin.command ? `<span class="origin-note">${RESUME_NOTE}.</span>` : ''}</p>`;
}

/** What the message says once a link or a resume command was copied. */
function originCopiedText(text) {
    return text.startsWith('https://') ? 'Link copied'
        : `Command copied: paste it into PowerShell or another terminal. ${RESUME_NOTE}.`;
}

/** Copy link or Copy resume command, clicked: the text goes to the clipboard, and the message says what's next. */
function copyOrigin(button) {
    const text = button.dataset.originCopy;
    return navigator.clipboard.writeText(text).then(() => toast(originCopiedText(text)),
        () => toast(`Couldn't copy it. It reads: ${text}`, 'error'));
}

// ---------------------------------------------------------------- find in this conversation

/** How long the box waits for more typing before it looks. */
const FIND_DELAY = 200;

/** The words looked for as one pattern that ignores case, the longest first so a phrase is marked whole; null for none. */
function findTermsPattern(terms) {
    const words = (terms ?? []).filter(Boolean);
    if (!words.length) return null;
    const escapeRe = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    return new RegExp([...words].sort((a, b) => b.length - a.length).map(escapeRe).join('|'), 'giu');
}

/** The text as HTML, with each of the words looked for in a mark. */
function markTermsHtml(text, terms) {
    const value = String(text ?? '');
    const pattern = findTermsPattern(terms);
    if (!pattern) return escapeHtml(value);
    let html = '';
    let last = 0;
    for (const m of value.matchAll(pattern)) {
        html += `${escapeHtml(value.slice(last, m.index))}<mark>${escapeHtml(m[0])}</mark>`;
        last = m.index + m[0].length;
    }
    return html + escapeHtml(value.slice(last));
}

/**
 * Where Enter and Shift+Enter go from the question at {@code position}: the next question with the words and the one
 * before, round from the last to the first; null when that would be this question itself. {@code index}: this
 * question's place among them, -1 when it hasn't the words.
 */
function findSteps(items, position) {
    const list = items ?? [];
    const away = item => (item && item.position !== position ? item.id : null);
    return {
        index: list.findIndex(item => item.position === position),
        next: away(list.find(item => item.position > position) ?? list[0]),
        prev: away(list.findLast(item => item.position < position) ?? list[list.length - 1]),
    };
}

/** The count beside the box: "2 of 17" while the open question has the words, else "17 found", or "Not found". */
function findSummary(find) {
    if (!find) return '';
    if (!find.matches) return 'Not found';
    const total = find.matches.toLocaleString('en-US');
    return find.index >= 0 ? `${(find.index + 1).toLocaleString('en-US')} of ${total}` : `${total} found`;
}

/** Under a long list: it shows the first of the questions that have the words. */
function findMoreLine(result) {
    const shown = result?.items?.length ?? 0;
    return result && result.matches > shown ? `The first ${shown.toLocaleString('en-US')} of ${
        result.matches.toLocaleString('en-US')} are listed: add a word to narrow them down.` : '';
}

/** The questions that have the words, numbered as in the whole conversation, the open one marked current. */
function findListHtml(result, currentId) {
    return (result?.items ?? []).map(item => `<li><button type="button" class="thread-item find-item" data-find-go="${
        Number(item.id)}"${item.id === currentId ? ' aria-current="true"' : ''}><span class="thread-n">${
        Number(item.position)}</span><span class="related-star">${item.starredAt ? ICONS.star : ''}</span><span
        class="thread-q">${markTermsHtml(item.prompt, result.terms)}</span><span class="thread-time">${
        escapeHtml(formatDate(item.createdAt))}</span>${item.snippet
        ? `<span class="find-snippet">${snippetHtml(item.snippet)}</span>` : ''}</button></li>`).join('');
}

/** The open chat's "Find in this conversation" box (or session), its count and steps, and the list of what it finds. */
function threadFindHtml(kind) {
    const where = kind === 'conversation' ? 'this conversation' : 'this session';
    return `<div class="thread-find" role="search">
        <input type="search" class="find-q" name="find-in-thread" aria-label="Find in ${where}"
            placeholder="Find in ${where}" aria-keyshortcuts="/" aria-describedby="find-count" autocomplete="off"
            spellcheck="false" maxlength="2000">
        <button type="button" class="btn btn-outline btn-sm find-step" data-find-step="-1"
            aria-label="The question before, with these words (Shift+Enter)"
            title="The question before, with these words (Shift+Enter)"
            disabled>&uarr;</button>
        <button type="button" class="btn btn-outline btn-sm find-step" data-find-step="1"
            aria-label="The next question with these words (Enter)"
            title="The next question with these words (Enter)"
            disabled>&darr;</button>
        <span class="find-count" id="find-count" role="status"></span>
    </div>
    <ol class="thread-list find-list" aria-label="Questions with these words" hidden></ol>
    <p class="find-more" hidden></p>`;
}

/**
 * Binds the open chat's "Find in this conversation" (see threadFindHtml): its words look through every question and
 * answer of the conversation (or session) on this PC, however long; the questions that have them are listed under
 * the box and the words are marked in the open one. Enter and Shift+Enter in the box, or the arrows beside it, open
 * the next one and the one before; the words go along to every question opened from the bar; Esc clears them.
 * {@code focus}: where the focus goes once the bar is drawn, after a step ("box", "prev", "next" or "item").
 */
function bindThreadFind(bar, thread, chat, focus) {
    const id = chat.entry.id;
    const box = bar.querySelector('.find-q');
    const list = bar.querySelector('.find-list');
    const more = bar.querySelector('.find-more');
    const count = bar.querySelector('.find-count');
    const [prev, next] = bar.querySelectorAll('[data-find-step]');
    let timer = 0;
    let asked = 0;
    const steps = () => findSteps(chat.find?.result?.items, thread.position);
    const show = () => {
        const result = chat.find?.result ?? null;
        const where = steps();
        count.textContent = result ? findSummary({ matches: result.matches, index: where.index }) : '';
        list.innerHTML = findListHtml(result, id);
        list.hidden = !list.innerHTML;
        more.textContent = findMoreLine(result);
        more.hidden = !more.textContent;
        prev.disabled = !where.prev;
        next.disabled = !where.next;
        const current = list.querySelector('[aria-current]');
        if (current) list.scrollTop = current.offsetTop - (list.clientHeight - current.offsetHeight) / 2;
    };
    const search = async q => {
        clearTimeout(timer);
        const ask = ++asked;
        let found = null;
        if (q.trim()) {
            try {
                found = { q, result: await api.findInThread(id, q) };
            } catch (e) {
                if (ask === asked && bar.isConnected) count.textContent = e.message;
                return;
            }
        }
        if (ask !== asked || !bar.isConnected) return;
        chat.find = found;
        show();
        if (!chat.raw) ['prompt', 'response'].forEach(field => chat.repaint(field)); // the words marked, or not
    };
    const go = (to, then) => {
        if (to && to !== id) openPrompt(to, { focusTitle: true, step: true, find: { ...chat.find, focus: then } });
    };
    box.value = chat.find?.q ?? '';
    show();
    box.addEventListener('input', () => {
        clearTimeout(timer);
        timer = setTimeout(() => search(box.value), FIND_DELAY);
    });
    box.addEventListener('keydown', async e => {
        if (e.key === 'Enter' && !e.isComposing) {
            e.preventDefault();
            if (box.value !== (chat.find?.q ?? '')) await search(box.value); // typed faster than the list came
            const where = steps();
            go(e.shiftKey ? where.prev : where.next, 'box');
        } else if (e.key === 'Escape' && box.value) {
            e.preventDefault(); // the words go; the chat stays open
            box.value = '';
            search('');
        }
    });
    prev.addEventListener('click', () => go(steps().prev, 'prev'));
    next.addEventListener('click', () => go(steps().next, 'next'));
    list.addEventListener('click', e => {
        const to = Number(e.target.closest('[data-find-go]')?.dataset.findGo);
        if (to === id) revealFind(chat);
        else go(to, 'item');
    });
    if (focus) {
        const target = { prev, next, item: list.querySelector('[aria-current]') }[focus];
        (target && !target.disabled ? target : box).focus({ preventScroll: true });
        revealFind(chat);
    }
}

/** Scrolls the open chat to the first of the words looked for. */
function revealFind(chat) {
    (chat.boxes.prompt.querySelector('mark.find-hit') ?? chat.boxes.response.querySelector('mark.find-hit'))
        ?.scrollIntoView({ block: 'center' });
}

// ---------------------------------------------------------------- conversation titles

/** A card's line naming its conversation, as the AI tool or its user named it; nothing when it has no name. */
function conversationLineHtml(title) {
    const name = String(title ?? '').trim();
    if (!name) return '';
    return `<p class="card-conv" data-act="open">${ICONS.conversation}<span class="sr-only">Conversation: </span>`
        + `<span class="card-conv-name">${escapeHtml(name)}</span></p>`;
}

/** The thread bar's place: the conversation's name and where this question is in it, else the plain label. */
function threadPlaceHtml(label, thread, title) {
    const name = String(title ?? '').trim();
    return thread.kind === 'conversation' && name
        ? `<span class="thread-title">${escapeHtml(name)}</span> \u00b7 ${thread.position} of ${thread.total}`
        : escapeHtml(label);
}

/** What the page says after a rename. */
function renamedMessage(title) {
    return title ? `Named \u201c${title}\u201d` : 'Name removed';
}

/**
 * The thread bar's Rename ("Name it" while the conversation has none): the name becomes a box with Save and Cancel;
 * Enter saves, Esc cancels and keeps the chat open. Every chat of the conversation gets the name, and the list behind
 * shows it at once.
 */
function bindRename(bar, thread, chat, label) {
    const place = bar.querySelector('.thread-pos');
    const start = bar.querySelector('.thread-rename');
    start.addEventListener('click', () => {
        const form = document.createElement('span');
        form.className = 'thread-rename-form';
        form.innerHTML = `<input type="text" class="thread-name" name="conversation-name" maxlength="200"
            aria-label="Name of this conversation" placeholder="Name of this conversation" autocomplete="off">
            <button type="button" class="btn btn-primary btn-sm" data-name-save>Save</button>
            <button type="button" class="btn btn-outline btn-sm" data-name-cancel>Cancel</button>`;
        const box = form.querySelector('input');
        box.value = chat.entry.conversationTitle ?? '';
        place.hidden = true;
        start.hidden = true;
        place.after(form);
        box.focus();
        box.select();
        const close = () => {
            form.remove();
            place.hidden = false;
            start.hidden = false;
            start.focus();
        };
        const save = async () => {
            let result;
            try {
                result = await api.renameConversation(chat.entry.id, box.value);
            } catch (e) {
                toast(e.message, 'error');
                box.focus();
                return;
            }
            chat.entry.conversationTitle = result.title;
            place.innerHTML = threadPlaceHtml(label, thread, result.title);
            start.textContent = result.title ? 'Rename' : 'Name it';
            close();
            toast(renamedMessage(result.title));
            runSearch({ keepSelection: true }); // the cards behind show the new name
            if (state.pinned?.items?.length) refreshPinned(); // and so does the sidebar's Pinned list
        };
        form.querySelector('[data-name-save]').addEventListener('click', save);
        form.querySelector('[data-name-cancel]').addEventListener('click', close);
        box.addEventListener('keydown', e => {
            if (e.key === 'Enter' && !e.isComposing) {
                e.preventDefault();
                save();
            } else if (e.key === 'Escape') {
                e.preventDefault(); // the name stays as it was; the chat stays open
                close();
            }
        });
    });
}

/**
 * The open chat's Name it (Rename once it has a name; also F2): a box under the Prompt line, with Save and Cancel;
 * Enter saves, Esc cancels and keeps the chat open, and saved empty it takes the name away. The popup's title and the
 * list of the conversation's questions show the name at once.
 */
function bindQuestionName(button, chat) {
    const { entry } = chat;
    button.addEventListener('click', () => {
        const label = button.closest('.section-label');
        const form = fragment(questionNameFormHtml()).firstElementChild;
        const box = form.querySelector('input');
        const was = String(entry.questionName ?? '').trim();
        box.value = was;
        button.hidden = true; // the box is its Name it
        label.after(form);
        box.focus();
        box.select();
        const close = () => {
            form.remove();
            button.hidden = false;
            button.focus();
        };
        form.addEventListener('submit', async e => {
            e.preventDefault();
            if (!box.value.trim() && !was) return close(); // nothing to take away
            let saved;
            try {
                saved = await api.nameQuestion(entry.id, box.value);
            } catch (err) {
                toast(err.message, 'error');
                box.focus();
                return;
            }
            entry.questionName = saved.questionName;
            el.modalTitle.textContent = chatTitle(entry);
            button.textContent = saved.questionName ? 'Rename' : 'Name it';
            const item = chat.thread?.items.find(i => i.id === entry.id);
            if (item) item.questionName = saved.questionName;
            const listed = el.modalBody.querySelector(
                `.thread-list:not(.find-list) [data-thread-go="${Number(entry.id)}"] .thread-q`);
            if (listed && item) listed.textContent = listedQuestion(item);
            close();
            toast(renamedMessage(saved.questionName));
        });
        form.querySelector('[data-name-cancel]').addEventListener('click', close);
        box.addEventListener('keydown', e => {
            if (e.key === 'Escape') {
                e.preventDefault(); // the name stays as it was; the chat stays open
                close();
            }
        });
    });
}

/**
 * Fills the open answer's "Related answers": earlier answers to similar questions, found on this PC. Loaded after the
 * answer is shown, and left out when there are none or they can't be loaded; the answer itself never waits for it.
 */
async function showRelated(id, box) {
    let items;
    try {
        items = await api.relatedPrompts(id);
    } catch {
        return;
    }
    if (!items.length || !box.isConnected) return;
    box.querySelector('.related-list').innerHTML = items.map(relatedItemHtml).join('');
    box.addEventListener('click', e => {
        const item = e.target.closest('[data-related]');
        if (item) openPrompt(Number(item.dataset.related), { focusTitle: true });
    });
    box.hidden = false;
}

/** One related answer: its question as text, where and when it was asked, and a star when it has one. */
function relatedItemHtml(item) {
    return `<li><button type="button" class="related-item" data-related="${Number(item.id)}"><span class="related-star">${
        item.starredAt ? ICONS.star : ''}</span><span class="related-q">${promptPreviewHtml(item.promptPreview)}</span>
        <span class="related-meta">${meta(item.workspace, formatDate(item.createdAt), item.model)}</span></button></li>`;
}

/** Add (entry = null) or edit an exchange. */
function openPromptForm(entry = null) {
    const ws = input(entry ? entry.workspace : workspaceName(state.workspaceId), { list: 'workspace-names', placeholder: 'e.g. prompt-store' });
    const model = input(entry?.model ?? '', { placeholder: 'e.g. gpt-5.1' });
    const tags = input(entry ? entry.tags.join(', ') : '', { placeholder: 'comma separated' });
    const prompt = textarea(entry?.prompt);
    const response = textarea(entry?.response, true);
    const grid = document.createElement('div');
    grid.className = 'form-grid';
    grid.append(formRow('Workspace', ws), formRow('Model', model), formRow('Tags', tags));
    const error = errorSpan();

    const save = async () => {
        error.textContent = '';
        try {
            if (entry) {
                await api.updatePrompt(entry.id, {
                    workspace: ws.value, model: model.value, tags: parseTags(tags.value),
                    prompt: changed(entry.prompt, prompt.value), response: changed(entry.response, response.value),
                });
                toast('Saved');
                await refreshAll();
                openPrompt(entry.id);
            } else {
                const result = await api.createPrompt({
                    workspace: ws.value, model: model.value, tags: parseTags(tags.value),
                    prompt: prompt.value, response: response.value, source: 'manual-ui',
                });
                toast(result.duplicate ? `Already stored as #${result.id}` : `Saved as #${result.id}`);
                closeModal();
                await refreshAll();
            }
        } catch (e) {
            error.textContent = e.message;
        }
    };
    openModal({
        title: entry ? `Edit prompt #${entry.id}` : 'Add prompt & response',
        body: [grid, formRow('Prompt', prompt), formRow('Response (markdown)', response)],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal(entry ? () => openPrompt(entry.id) : closeModal)),
            button('Save', 'btn btn-primary', save)],
        form: true,
    });
    (entry ? prompt : ws.value ? prompt : ws).focus();
}

/**
 * Moves chats to Recently deleted without asking first: the toast offers Undo (or Ctrl+Z), and the chats wait there
 * for 30 days to be brought back.
 */
async function deletePrompts(ids, fromModal = false) {
    let moved = ids.length;
    try {
        if (ids.length === 1) {
            await api.deletePrompt(ids[0]);
        } else {
            moved = (await api.bulkDeletePrompts(ids)).deleted;
        }
    } catch (e) {
        return toast(e.message, 'error');
    }
    if (fromModal) closeModal();
    besideDeleted('chat', ids);
    undoToast(deletedMessage(moved), () => restoreChats(ids));
    await refreshAll();
    return true;
}

// ---------------------------------------------------------------- move to another workspace

/** "Moved 3 chats to beta; 1 stayed where it was: beta already has the same question and answer" */
function movedMessage({ workspace, moved, alreadyThere, duplicates, missing }) {
    const same = n => `${workspace} already has the same ${n === 1 ? 'question and answer' : 'questions and answers'}`;
    const were = n => `${n} ${n === 1 ? 'was' : 'were'}`;
    const parts = [];
    if (moved.length) {
        parts.push(moved.length === 1 ? `Moved to ${workspace}` : `Moved ${plural(moved.length, 'chat')} to ${workspace}`);
        if (duplicates.length) {
            parts.push(`${duplicates.length} stayed where ${duplicates.length === 1 ? 'it was' : 'they were'}: ${
                same(duplicates.length)}`);
        }
        if (alreadyThere.length) parts.push(`${were(alreadyThere.length)} already there`);
    } else if (duplicates.length) {
        parts.push(`Not moved: ${same(duplicates.length)}`);
        if (alreadyThere.length) parts.push(`${were(alreadyThere.length)} already there`);
    } else if (alreadyThere.length) {
        parts.push(`Already in ${workspace}`);
    } else {
        return missing.length === 1 ? 'That chat was deleted meanwhile' : 'Those chats were deleted meanwhile';
    }
    if (missing.length) parts.push(`${were(missing.length)} deleted meanwhile`);
    return parts.join('; ');
}

/** What an Undo of a move did: one result per workspace the chats went back to; {@code workspace}: where they were. */
function movedBackMessage(results, workspace) {
    const count = key => results.reduce((n, r) => n + r[key].length, 0);
    const back = count('moved') + count('alreadyThere');
    const stayed = count('duplicates');
    const gone = count('missing');
    const why = n => `where ${n === 1 ? 'it' : 'they'} came from has the same ${
        n === 1 ? 'question and answer' : 'questions and answers'} now`;
    const parts = [];
    if (back) {
        parts.push(back === 1 ? 'Moved back' : `Moved ${plural(back, 'chat')} back`);
        if (stayed) parts.push(`${stayed} stayed in ${workspace}: ${why(stayed)}`);
    } else if (stayed) {
        parts.push(`Still in ${workspace}: ${why(stayed)}`);
    } else {
        return gone === 1 ? 'That chat was deleted meanwhile' : 'Those chats were deleted meanwhile';
    }
    if (gone) parts.push(`${gone} ${gone === 1 ? 'was' : 'were'} deleted meanwhile`);
    return parts.join('; ');
}

/**
 * The workspaces to offer for a move: where the chats' related answers are (one list per chat), most often first,
 * leaving out the workspaces the chats are in now ({@code current}: their ids).
 */
function moveSuggestions(relatedLists, current, limit = 3) {
    const found = new Map();
    for (const item of relatedLists.flat()) {
        if (current.has(item.workspaceId)) continue;
        const seen = found.get(item.workspaceId) ?? { id: item.workspaceId, name: item.workspace, count: 0 };
        seen.count++;
        found.set(item.workspaceId, seen);
    }
    return [...found.values()].sort((a, b) => b.count - a.count).slice(0, limit).map(({ id, name }) => ({ id, name }));
}

/**
 * The "What" choice of a move from an open chat, or null when the chat stands alone: a conversation goes whole by
 * default, a session (answers one tool saved less than an hour apart, maybe on other topics) only when asked.
 */
function moveThreadChoice(thread) {
    if (!thread || thread.total < 2) return null;
    return thread.kind === 'conversation'
        ? { whole: true, label: `The whole conversation (${plural(thread.total, 'question')})` }
        : { whole: false, label: `The same session (${plural(thread.total, 'question')} saved less than an hour apart)` };
}

/**
 * The Move dialog: the workspace to move to (typed, or picked from the list; a new name makes a new workspace) and,
 * for an open chat in a thread, whether the thread goes too ({@code what}: see moveThreadChoice). The workspaces where
 * similar chats are come as one-click choices. load(whole) gives { ids, wholeThread } (with wholeThread the server
 * takes the rest of each chat's thread too, however long); done(result) follows a move.
 */
function openMove({ what = null, count = 1, now, current, suggestFrom, load, back = null, done }) {
    const field = input('', { list: 'workspace-names', placeholder: 'e.g. prompt-store', autocomplete: 'off',
        spellcheck: 'false', maxlength: '255', 'aria-describedby': 'move-now' });
    const body = fragment(`
        <form class="export-form move-form">
            ${what ? `<fieldset class="export-what"><legend>What</legend>
                <label class="check-label"><input type="radio" name="what" value="all"${what.whole ? ' checked' : ''}>
                    ${escapeHtml(what.label)}</label>
                <label class="check-label"><input type="radio" name="what" value="one"${what.whole ? '' : ' checked'}>
                    This chat only</label>
            </fieldset>` : count > 1 ? `<p class="export-count">${plural(count, 'selected chat')}</p>` : ''}
            <p class="move-now" id="move-now">${now}. A new name makes a new workspace.</p>
            <div class="move-suggest" role="group" aria-labelledby="move-similar" hidden>
                <span id="move-similar">Similar chats are in</span></div>
            <p class="form-error" role="alert" hidden></p>
        </form>`);
    const form = body.querySelector('form');
    form.querySelector('.move-now').before(formRow('Workspace', field));
    const error = form.querySelector('.form-error');
    const moveButton = button('Move', 'btn btn-primary', () => form.requestSubmit());
    form.addEventListener('keydown', e => { // Enter on a choice moves, as the dialog's main button would
        if (e.key !== 'Enter' || e.target.type !== 'radio') return;
        e.preventDefault();
        form.requestSubmit();
    });
    form.addEventListener('submit', async e => {
        e.preventDefault();
        const name = field.value.trim();
        error.hidden = true;
        if (!name) {
            error.textContent = 'Type the name of a workspace, or pick one from the list';
            error.hidden = false;
            field.focus();
            return;
        }
        const known = state.workspaces.find(w => w.name.toLowerCase() === name.toLowerCase());
        moveButton.disabled = true;
        try {
            const { ids, wholeThread = false } = await load(form.elements.what ? form.elements.what.value === 'all' : false);
            await done(await moveInRounds(ids, known ? { workspaceId: known.id } : { workspace: name }, wholeThread,
                (moved, total) => { moveButton.textContent = `Moving… ${moved.toLocaleString('en-US')} of ${
                    total.toLocaleString('en-US')}`; }));
        } catch (err) {
            error.textContent = err.message;
            error.hidden = false;
            moveButton.disabled = false;
            moveButton.textContent = 'Move';
        }
    });
    const picks = form.querySelector('.move-suggest');
    Promise.all(suggestFrom.slice(0, 10).map(id => api.relatedPrompts(id).catch(() => []))).then(lists => {
        const found = moveSuggestions(lists, current);
        if (!found.length || !form.isConnected) return;
        picks.append(...found.map(ws => button(ws.name, 'btn btn-outline btn-sm', () => {
            field.value = ws.name;
            form.requestSubmit();
        }, { 'aria-label': `Move to ${ws.name}` })));
        picks.hidden = false;
    });
    openModal({ title: 'Move to a workspace', body, narrow: true,
        foot: [button(back ? 'Back' : 'Cancel', 'btn btn-outline', () => (back ?? closeModal)()), moveButton] });
    field.focus();
}

/** Move from an open chat: its whole conversation when it has one, or the chat alone. */
async function movePrompt(entry) {
    let thread = null;
    try {
        thread = await api.promptThread(entry.id);
    } catch {
        // the conversation could not be loaded: the chat alone can still move
    }
    openMove({
        what: moveThreadChoice(thread),
        now: `Now in <b>${escapeHtml(entry.workspace)}</b>`,
        current: new Set([entry.workspaceId]),
        suggestFrom: [entry.id],
        back: () => openPrompt(entry.id),
        load: async whole => ({ ids: [entry.id], wholeThread: whole }),
        done: result => afterMove(result, { reopen: entry.id }),
    });
}

/** Move of the selected chats. */
function moveSelected() {
    if (state.everything) return moveEverything();
    const shown = state.result?.items ?? [];
    const items = shown.filter(item => state.selected.has(item.id));
    if (!items.length) return;
    const first = shown.indexOf(items[0]);
    const names = [...new Set(items.map(item => item.workspace))];
    openMove({
        count: items.length,
        now: names.length === 1 ? `Now in <b>${escapeHtml(names[0])}</b>` : `Now in ${names.length} workspaces`,
        current: new Set(items.map(item => item.workspaceId)),
        suggestFrom: items.map(item => item.id),
        load: async () => ({ ids: items.map(item => item.id) }),
        done: result => afterMove(result, { focusAt: first }),
    });
}

/** Move of a whole search ("Select all N results"): where they are comes from the select-all, not the page. */
function moveEverything() {
    const ids = selectedInOrder();
    const current = new Set(ids.map(id => state.everything.workspaceOf.get(id)));
    const names = [...current].map(workspaceName);
    openMove({
        count: ids.length,
        now: names.length === 1 ? `Now in <b>${escapeHtml(names[0])}</b>`
            : `Now in ${names.length.toLocaleString('en-US')} workspaces`,
        current,
        suggestFrom: ids,
        load: async () => ({ ids }),
        done: result => afterMove(result, { focusAt: 0 }),
    });
}

/**
 * After a move: what happened (with Undo when chats moved), the lists and counts again, and the chat back on screen
 * ({@code reopen}) or the keyboard on the card where the first moved chat was ({@code focusAt}).
 */
async function afterMove(result, { reopen = null, focusAt = null } = {}) {
    const text = movedMessage(result);
    if (result.moved.length) {
        undoToast(text, () => undoMove(result));
    } else {
        toast(text);
    }
    if (reopen) {
        openPrompt(reopen);
    } else {
        closeModal();
    }
    await refreshAll();
    if (focusAt !== null && !el.modal.open) focusCard(focusAt, 'button[data-act="open"]');
}

// ---------------------------------------------------------------- tag selected

/** The chats one call of Tag selected changes at most (PromptTagger.MAX_CHATS): more go in rounds. */
const TAG_ROUND = 1000;

/** The tags the selected chats have, with how many have each: the most used first, then A to Z. */
function selectionTags(items) {
    const counts = new Map();
    for (const item of items) {
        for (const tag of item.tags ?? []) counts.set(tag, (counts.get(tag) ?? 0) + 1);
    }
    return [...counts].map(([tag, count]) => ({ tag, count }))
        .sort((a, b) => b.count - a.count || a.tag.localeCompare(b.tag));
}

/** A tag the selected chats have, as a button that marks it to take off (pressed: it comes off). */
function tagOffChipHtml({ tag, count }, total) {
    const label = count == null ? `Take off ${tag}` : `Take off ${tag} (on ${count} of ${total})`;
    const n = count == null ? '' : ` <span class="tag-off-n">${count}</span>`;
    return `<button type="button" class="chip tag-off" aria-pressed="false" data-tag="${escapeHtml(tag)}" aria-label="${
        escapeHtml(label)}">${escapeHtml(tag)}${n}</button>`;
}

/** What Tag selected did, for its message. */
function tagChangeText({ changed, added = {}, removed = {} }) {
    if (!changed) return 'Nothing changed: the chats were already tagged that way';
    const went = Object.keys(added).filter(tag => added[tag].length);
    const off = Object.keys(removed).filter(tag => removed[tag].length);
    const parts = [];
    if (went.length) parts.push(`added ${went.join(', ')}`);
    if (off.length) parts.push(`took off ${off.join(', ')}`);
    return `Changed the tags of ${plural(changed, 'chat')}: ${parts.join('; ')}`;
}

/** The calls that undo Tag selected: each tag off the chats it went on, back on those it came off; in rounds. */
function tagUndoRequests({ added = {}, removed = {} }) {
    const calls = [];
    const push = (ids, add, remove) => {
        for (let i = 0; i < ids.length; i += TAG_ROUND) calls.push({ ids: ids.slice(i, i + TAG_ROUND), add, remove });
    };
    for (const [tag, ids] of Object.entries(added)) push(ids, [], [tag]);
    for (const [tag, ids] of Object.entries(removed)) push(ids, [tag], []);
    return calls;
}

/** One result out of the rounds of a big Tag selected. */
function mergeTagResults(results) {
    const merged = { changed: 0, added: {}, removed: {} };
    for (const result of results) {
        merged.changed += result.changed;
        for (const key of ['added', 'removed']) {
            for (const [tag, ids] of Object.entries(result[key] ?? {})) {
                merged[key][tag] = [...(merged[key][tag] ?? []), ...ids];
            }
        }
    }
    return merged;
}

/** What the Tag dialog is called: for a whole conversation, or for the chats selected. */
function tagDialogTitle(total, wholeThread) {
    return wholeThread ? 'Tag this conversation' : `Tag ${plural(total, 'chat')}`;
}

function tagDialogCount(total, wholeThread) {
    return wholeThread ? `${plural(total, 'question')} in this conversation` : plural(total, 'selected chat');
}

/** Tag on a conversation's card: the tags of every chat of it, to add to all of them or take off them all. */
async function tagConversation(card) {
    const first = Number(card.dataset.first);
    let present;
    try {
        present = await api.tagSummary([first], true);
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    openTagDialog([first], present, null, { wholeThread: true, count: Number(card.dataset.questions),
        refocus: () => el.results.querySelector(`.conv-card[data-first="${first}"] [data-act="tag-conv"]`)?.focus() });
}

/** Tag selected: the chats of the page that are ticked, or a whole search after "Select all". */
async function tagSelected() {
    const many = state.everything !== null;
    const picked = (state.result?.items ?? []).filter(item => state.selected.has(item.id));
    const ids = many ? selectedInOrder() : picked.map(item => item.id);
    if (!ids.length) return;
    // the tags they have: counted on the cards of the page, else by PromptBackup for exactly those chats
    let present;
    try {
        present = many ? await api.tagSummary(ids) : selectionTags(picked);
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    openTagDialog(ids, present, many ? 0 : (state.result?.items ?? []).indexOf(picked[0]));
}

/** Tags to add to the chats (with commas, the ones in use offered) and theirs to take off; Undo afterwards. */
function openTagDialog(ids, present, focusAt = null, { wholeThread = false, count = ids.length, refocus = null } = {}) {
    const total = count;
    const field = input('', { list: 'tag-choices', placeholder: 'e.g. sherlock, case-12', autocomplete: 'off',
        spellcheck: 'false', 'aria-describedby': 'tag-add-hint' });
    const body = fragment(`
        <form class="export-form tag-form">
            <p class="export-count">${tagDialogCount(total, wholeThread)}</p>
            <p class="muted tag-hint" id="tag-add-hint">Several at once with commas. Tags you add or take off here stay
                as you set them: PromptBackup doesn't redo them.</p>
            <fieldset class="tag-off-set"${present.length ? '' : ' hidden'}><legend>Take off</legend>
                <div class="tag-off-list">${present.map(t => tagOffChipHtml(t, total)).join('')}</div>
            </fieldset>
            <datalist id="tag-choices">${(state.facets.tags ?? []).map(t => `<option value="${escapeHtml(t.tag)}">`)
                .join('')}</datalist>
            <p class="form-error" role="alert" hidden></p>
        </form>`);
    const form = body.querySelector('form');
    form.querySelector('.tag-hint').before(formRow('Add tags', field));
    const error = form.querySelector('.form-error');
    form.querySelector('.tag-off-list').addEventListener('click', e => {
        const chip = e.target.closest('.tag-off');
        if (chip) chip.setAttribute('aria-pressed', String(chip.getAttribute('aria-pressed') !== 'true'));
    });
    const apply = button('Apply', 'btn btn-primary', () => form.requestSubmit(), { title: 'Apply (Ctrl+Enter)' });
    form.addEventListener('keydown', e => {
        if (e.key !== 'Enter' || !(e.ctrlKey || e.metaKey)) return;
        e.preventDefault();
        form.requestSubmit();
    });
    form.addEventListener('submit', async e => {
        e.preventDefault();
        const add = parseTags(field.value);
        const remove = [...form.querySelectorAll('.tag-off[aria-pressed="true"]')].map(chip => chip.dataset.tag);
        error.hidden = true;
        if (!add.length && !remove.length) {
            error.textContent = 'Type a tag to add, or pick one to take off';
            error.hidden = false;
            field.focus();
            return;
        }
        apply.disabled = true;
        try {
            await afterTags(await tagInRounds(ids, add, remove, (done, all) => {
                apply.textContent = `Tagging… ${done.toLocaleString('en-US')} of ${all.toLocaleString('en-US')}`;
            }, wholeThread), focusAt, refocus);
        } catch (err) {
            error.textContent = err.message;
            error.hidden = false;
            apply.disabled = false;
            apply.textContent = 'Apply';
        }
    });
    openModal({ title: tagDialogTitle(total, wholeThread), body, narrow: true,
        foot: [button('Cancel', 'btn btn-outline', () => closeModal()), apply] });
    field.focus();
}

/** Tag selected over many chats: rounds of what the server takes, the results as one. */
async function tagInRounds(ids, add, remove, progress, wholeThread = false) {
    if (wholeThread) return api.tagChats({ ids, add, remove, wholeThread: true });
    if (ids.length <= TAG_ROUND) return api.tagChats({ ids, add, remove });
    const { results, error, done } = await inChunks(ids, TAG_ROUND, chunk => api.tagChats({ ids: chunk, add, remove }),
        progress);
    if (error && !results.length) throw error;
    if (error) toast(`Stopped after ${plural(done, 'chat')}: ${error.message}`, 'error');
    return mergeTagResults(results);
}

/** After Tag selected: what changed (with Undo when something did), and the list and its tags again. */
async function afterTags(result, focusAt = null, refocus = null) {
    if (result.changed) {
        undoToast(tagChangeText(result), () => undoTags(result, refocus));
    } else {
        toast(tagChangeText(result));
    }
    closeModal();
    await refreshAll();
    // Tag selected went off with the selection: the keys go to the card of the first chat tagged (or back to Tag)
    if (refocus) refocus();
    else if (focusAt !== null && !el.modal.open) focusCard(focusAt, 'button[data-act="open"]');
}

/** Undo of Tag selected: the same calls the other way round. */
async function undoTags(result, refocus = null) {
    try {
        for (const call of tagUndoRequests(result)) await api.tagChats(call);
        toast('The tags are as they were');
    } catch (e) {
        toast(e.message, 'error');
    }
    await refreshAll();
    if (refocus) refocus(); // back to Tag on the conversation's card
    // the Undo button went with its toast: the keys go on to the list, unless they are somewhere already
    else if (!el.modal.open && (!document.activeElement || document.activeElement === document.body)) {
        el.results.querySelector('.card button[data-act="open"]')?.focus();
    }
}

// ---------------------------------------------------------------- manage tags

/** How many chats and notes have a tag, for the list: "12 chats · 2 notes". */
function tagUseText({ chats = 0, notes = 0 }) {
    return [chats ? plural(chats, 'chat') : '', notes ? plural(notes, 'note') : ''].filter(Boolean).join(' · ');
}

/** The same in a sentence: "12 chats and 2 notes". */
function tagUseWords({ chats = 0, notes = 0 }) {
    return [chats ? plural(chats, 'chat') : '', notes ? plural(notes, 'note') : ''].filter(Boolean).join(' and ');
}

/** A tag in the list: its name, how many have it, Rename and Delete. */
function tagRowHtml(use) {
    const name = escapeHtml(use.tag);
    return `<li class="tag-row" data-tag="${name}"><span class="tag-name">${name}</span><span class="tag-use">${
        tagUseText(use)}</span><span class="tag-acts"><button type="button" class="text-btn" data-tag-rename `
        + `aria-label="Rename ${name}">Rename</button><button type="button" class="text-btn tag-delete" `
        + `data-tag-delete aria-label="Delete ${name}">Delete</button></span></li>`;
}

/** The tags that hold every word typed, in any case and without accents; all of them for none. */
function filterTagUses(uses, text) {
    const words = finderFold(text).folded.split(/\s+/).filter(Boolean);
    return words.length ? uses.filter(u => words.every(w => finderFold(u.tag).folded.includes(w))) : uses;
}

function mergeConfirmText(from, to) {
    return `Merge "${from.tag}" into "${to.tag}"? Everything tagged "${from.tag}" (${tagUseWords(from)}) gets `
        + `"${to.tag}" instead, which is on ${tagUseWords(to)} already.`;
}

function deleteTagConfirmText(use) {
    return `Take "${use.tag}" off ${tagUseWords(use)}? They stay as they are: only the tag goes.`;
}

function tagRenamedText(result, from, to) {
    return result.merged ? `Merged "${from}" into "${to}" on ${tagUseWords(result)}`
        : `Renamed "${from}" to "${to}" on ${tagUseWords(result)}`;
}

function tagDeletedText(result, tag) {
    return `Took "${tag}" off ${tagUseWords(result)}`;
}

/**
 * Manage tags: every tag with how many chats and notes have it, a box to find one; Rename in place (onto a tag in use,
 * the two become one, asked first) and Delete (asked first). {@code focusTag}: the row whose Rename gets the keys.
 */
async function openTags(focusTag = null) {
    let uses;
    try {
        uses = await api.tagList();
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    const filter = input('', { type: 'search', placeholder: 'Find a tag', 'aria-label': 'Find a tag',
        autocomplete: 'off', name: 'tag-find' });
    const list = document.createElement('ul');
    list.className = 'tag-list';
    const note = document.createElement('p');
    note.className = 'muted tag-list-note';
    note.setAttribute('role', 'status');
    const draw = () => {
        const shown = filterTagUses(uses, filter.value);
        list.innerHTML = shown.map(tagRowHtml).join('');
        note.textContent = !uses.length ? 'No tags yet: add them with Edit in a chat, or Tag selected in the list.'
            : !shown.length ? 'No tag has these letters.' : '';
        note.hidden = !note.textContent;
    };
    draw();
    filter.addEventListener('input', draw);
    list.addEventListener('click', e => {
        const row = e.target.closest('.tag-row');
        const use = row && uses.find(u => u.tag === row.dataset.tag);
        if (!use) return;
        if (e.target.closest('[data-tag-rename]')) startTagRename(row, use, uses, draw);
        else if (e.target.closest('[data-tag-delete]')) deleteTagEverywhere(use, uses);
    });
    openModal({ title: 'Tags', body: [filter, note, list], narrow: true,
        foot: [button('Close', 'btn btn-primary', () => closeModal())] });
    const row = focusTag && [...list.querySelectorAll('.tag-row')].find(li => li.dataset.tag === focusTag);
    (row?.querySelector('[data-tag-rename]') ?? filter).focus();
}

/** Rename in the row itself: the name becomes a box, Enter saves, Escape leaves it as it was. */
function startTagRename(row, use, uses, draw) {
    const field = input(use.tag, { 'aria-label': `New name for ${use.tag}`, name: 'tag-new-name', autocomplete: 'off',
        spellcheck: 'false', maxlength: '100' });
    const cancel = () => {
        draw();
        [...document.querySelectorAll('.tag-list .tag-row')].find(li => li.dataset.tag === use.tag)
            ?.querySelector('[data-tag-rename]')?.focus();
    };
    const save = button('Save', 'btn btn-primary btn-sm', () => renameTagEverywhere(use, field.value, uses, cancel));
    field.addEventListener('keydown', e => {
        if (e.key === 'Enter') {
            e.preventDefault();
            save.click();
        } else if (e.key === 'Escape') { // the box, not the dialog
            e.preventDefault();
            e.stopPropagation();
            cancel();
        }
    });
    row.querySelector('.tag-name').replaceWith(field);
    row.querySelector('.tag-acts').replaceChildren(save, button('Cancel', 'btn btn-outline btn-sm', cancel));
    field.focus();
    field.select();
}

async function renameTagEverywhere(use, value, uses, cancel) {
    const name = value.trim().toLowerCase();
    if (!name || name === use.tag) return cancel();
    const target = uses.find(u => u.tag === name);
    if (target && !await confirmDialog(mergeConfirmText(use, target), 'Merge', 'btn btn-primary')) return;
    try {
        toast(tagRenamedText(await api.renameTag(use.tag, name), use.tag, name));
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    state.tags = [...new Set(state.tags.map(t => (t === use.tag ? name : t)))];
    await refreshAll();
    await openTags(name);
}

async function deleteTagEverywhere(use, uses) {
    if (!await confirmDialog(deleteTagConfirmText(use), 'Delete tag')) return;
    // the keys go to the row that takes its place
    const after = uses[uses.indexOf(use) + 1] ?? uses[uses.indexOf(use) - 1];
    try {
        toast(tagDeletedText(await api.deleteTag(use.tag), use.tag));
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    state.tags = state.tags.filter(t => t !== use.tag);
    await refreshAll();
    await openTags(after?.tag ?? null);
}

/** Undo of a move: each chat goes back to the workspace it came from. */
async function undoMove(result) {
    const groups = new Map();
    for (const { id, from } of result.moved) groups.set(from, [...(groups.get(from) ?? []), id]);
    try {
        const back = [];
        for (const [from, ids] of groups) { // a move takes at most 1,000 chats at a time
            for (let i = 0; i < ids.length; i += 1000) {
                back.push(await api.movePrompts(ids.slice(i, i + 1000), { workspaceId: from }));
            }
        }
        toast(movedBackMessage(back, result.workspace));
    } catch (e) {
        toast(e.message, 'error');
    }
    // the chat on screen shows where it is now (not over a form, whose edits would be lost)
    const open = el.modal.open && el.modalBody.querySelector('.response-full') ? hlUi.chat?.entry.id : null;
    if (open && result.moved.some(m => m.id === open)) openPrompt(open);
    await refreshAll();
    // the Undo button went with its toast: the keyboard goes on to the first chat that came back, when it is listed
    if (!el.modal.open && (!document.activeElement || document.activeElement === document.body)) {
        el.results.querySelector(`.card[data-id="${Number(result.moved[0].id)}"] button[data-act="open"]`)?.focus();
    }
}

// ---------------------------------------------------------------- compare answers

/** Steps the word-by-word comparison may take (a tenth of a second or so): beyond, there are too many differences. */
const COMPARE_BUDGET = 12_000_000;
/** Words and marks compared at most (both answers together); longer ones are shown side by side without marks. */
const COMPARE_MAX_TOKENS = 400_000;
/** The differences are marked from the start when at least this share of the words is the same; below, it is noise. */
const COMPARE_MARK_FROM = 0.25;
const CJK_LETTERS = String.raw`\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}`;
/** One word, one letter of Chinese or Japanese (written without spaces between words), or one other mark. */
const COMPARE_TOKEN = new RegExp(
    String.raw`[${CJK_LETTERS}]|(?:(?![${CJK_LETTERS}])[\p{L}\p{M}\p{N}_])+|[^\s\p{L}\p{M}\p{N}_]`, 'gu');
const RUN_SAME = 0;
const RUN_A = -1;
const RUN_B = 1;

/** What the same question is, as the server tells it: its characters besides white space, whatever their case. */
function questionKey(text) {
    return (text ?? '').replace(/\s+/g, '').toLowerCase();
}

/** The words and marks of a text as ids (the same word, the same id), with where each starts and ends. */
function compareTokens(text, ids) {
    const codes = [];
    const starts = [];
    const ends = [];
    let words = 0;
    for (const m of text.matchAll(COMPARE_TOKEN)) {
        let id = ids.get(m[0]);
        if (id === undefined) ids.set(m[0], id = ids.size);
        codes.push(id);
        starts.push(m.index);
        ends.push(m.index + m[0].length);
        if (/[\p{L}\p{N}]/u.test(m[0])) words++;
    }
    return { codes: Int32Array.from(codes), starts, ends, words };
}

/** Adds a run [kind, count] to runs, joined to the last one when it is of the same kind. */
function pushRun(runs, kind, count) {
    if (!count) return;
    const last = runs[runs.length - 1];
    if (last && last[0] === kind) last[1] += count;
    else runs.push([kind, count]);
}

/**
 * The fewest differences between two lists of word ids, as runs [kind, count]: RUN_SAME (in both), RUN_A (only in a)
 * and RUN_B (only in b). What both start and end with is set aside first; the rest goes to bisectCodes.
 */
function diffCodes(a, b, budget) {
    let start = 0;
    while (start < a.length && start < b.length && a[start] === b[start]) start++;
    let end = 0;
    while (end < a.length - start && end < b.length - start && a[a.length - 1 - end] === b[b.length - 1 - end]) end++;
    const runs = [];
    pushRun(runs, RUN_SAME, start);
    const midA = a.subarray(start, a.length - end);
    const midB = b.subarray(start, b.length - end);
    if (!midA.length || !midB.length) {
        pushRun(runs, RUN_A, midA.length);
        pushRun(runs, RUN_B, midB.length);
    } else {
        for (const [kind, count] of bisectCodes(midA, midB, budget)) pushRun(runs, kind, count);
    }
    pushRun(runs, RUN_SAME, end);
    return runs;
}

/**
 * Myers' O(ND) difference: paths from both ends until they meet, then each half on its own (little memory, as in
 * diff-match-patch). When budget.steps runs out, budget.out is set and what is left counts as different.
 */
function bisectCodes(a, b, budget) {
    const n = a.length;
    const m = b.length;
    const maxD = Math.ceil((n + m) / 2);
    const offset = maxD + 1;
    const size = 2 * maxD + 3;
    const v1 = new Int32Array(size).fill(-1);
    const v2 = new Int32Array(size).fill(-1);
    v1[offset + 1] = 0;
    v2[offset + 1] = 0;
    const delta = n - m;
    const front = delta % 2 !== 0; // which of the two paths can meet the other first
    let k1start = 0;
    let k1end = 0;
    let k2start = 0;
    let k2end = 0;
    for (let d = 0; d < maxD; d++) {
        if (budget.steps <= 0) {
            budget.out = true;
            break;
        }
        for (let k1 = -d + k1start; k1 <= d - k1end; k1 += 2) {
            const i = offset + k1;
            let x1 = k1 === -d || (k1 !== d && v1[i - 1] < v1[i + 1]) ? v1[i + 1] : v1[i - 1] + 1;
            let y1 = x1 - k1;
            const from = x1;
            while (x1 < n && y1 < m && a[x1] === b[y1]) {
                x1++;
                y1++;
            }
            budget.steps -= 1 + x1 - from;
            v1[i] = x1;
            if (x1 > n) {
                k1end += 2; // off the right edge
            } else if (y1 > m) {
                k1start += 2; // off the bottom
            } else if (front) {
                const j = offset + delta - k1;
                if (j >= 0 && j < size && v2[j] !== -1 && x1 >= n - v2[j]) return splitCodes(a, b, x1, y1, budget);
            }
        }
        for (let k2 = -d + k2start; k2 <= d - k2end; k2 += 2) {
            const i = offset + k2;
            let x2 = k2 === -d || (k2 !== d && v2[i - 1] < v2[i + 1]) ? v2[i + 1] : v2[i - 1] + 1;
            let y2 = x2 - k2;
            const from = x2;
            while (x2 < n && y2 < m && a[n - x2 - 1] === b[m - y2 - 1]) {
                x2++;
                y2++;
            }
            budget.steps -= 1 + x2 - from;
            v2[i] = x2;
            if (x2 > n) {
                k2end += 2;
            } else if (y2 > m) {
                k2start += 2;
            } else if (!front) {
                const j = offset + delta - k2;
                if (j >= 0 && j < size && v1[j] !== -1 && v1[j] >= n - x2) {
                    return splitCodes(a, b, v1[j], v1[j] - (j - offset), budget);
                }
            }
        }
    }
    return [[RUN_A, n], [RUN_B, m]];
}

/** Both halves of a split at (x, y), each compared on its own. */
function splitCodes(a, b, x, y, budget) {
    if ((x <= 0 && y <= 0) || (x >= a.length && y >= b.length)) { // no progress: never expected, never endless
        budget.out = true;
        return [[RUN_A, a.length], [RUN_B, b.length]];
    }
    const runs = diffCodes(a.subarray(0, x), b.subarray(0, y), budget);
    for (const [kind, count] of diffCodes(a.subarray(x), b.subarray(y), budget)) pushRun(runs, kind, count);
    return runs;
}

/** Adds [start, end) to the ranges of text, joined to the last one when only white space lies between them. */
function addRange(ranges, text, start, end) {
    const last = ranges[ranges.length - 1];
    if (last && !text.slice(last[1], start).trim()) last[1] = end;
    else ranges.push([start, end]);
}

/**
 * Where two texts differ, word by word: { a, b } are the [start, end) ranges of what only a and only b have (white
 * space around them left out), {@code same} the share of the words both have (0..1), {@code words} how many words
 * each has. White space and line breaks are never a difference. Texts with too many differences to finish within the
 * budget, or too long to start ({@code tooLong}), come back with {@code complete: false} and no marks.
 */
function compareTexts(a, b, { budget = COMPARE_BUDGET } = {}) {
    const ids = new Map();
    const ta = compareTokens(a, ids);
    const tb = compareTokens(b, ids);
    const words = { a: ta.words, b: tb.words };
    const total = ta.codes.length + tb.codes.length;
    const steps = { steps: budget, out: false };
    const tooLong = total > COMPARE_MAX_TOKENS;
    const runs = tooLong ? null : diffCodes(ta.codes, tb.codes, steps);
    if (!runs || steps.out) return { a: [], b: [], same: null, words, complete: false, tooLong };
    const result = { a: [], b: [], same: 1, words, complete: true, tooLong };
    let i = 0;
    let j = 0;
    let shared = 0;
    for (const [kind, count] of runs) {
        if (kind === RUN_SAME) {
            i += count;
            j += count;
            shared += count;
        } else if (kind === RUN_A) {
            addRange(result.a, a, ta.starts[i], ta.ends[i + count - 1]);
            i += count;
        } else {
            addRange(result.b, b, tb.starts[j], tb.ends[j + count - 1]);
            j += count;
        }
    }
    result.same = total ? 2 * shared / total : 1;
    return result;
}

/** The line above two compared answers, and whether their differences are marked from the start (or can be at all). */
function compareView({ same, complete, tooLong = false }) {
    if (!complete) {
        return { summary: tooLong ? 'Too long to mark word by word' : 'Too many differences to mark word by word',
            mark: false, canMark: false };
    }
    if (same === 1) return { summary: 'Word for word the same', mark: false, canMark: false };
    if (same === 0) return { summary: 'No words in common', mark: false, canMark: false };
    const percent = Math.min(99, Math.max(1, Math.round(same * 100)));
    return { summary: `${percent}% of the words are the same`, mark: same >= COMPARE_MARK_FROM, canMark: true };
}

/** "Asked 3 times · gpt-5, claude-opus-5-5": a question with other answers (see GET /answers); null when it has none. */
function askedLine(found) {
    if (!found || found.total < 2) return null;
    const asked = found.total === 2 ? 'Asked twice' : `Asked ${found.total.toLocaleString('en-US')} times`;
    const models = [...new Set(found.answers.map(answer => answer.model).filter(Boolean))];
    if (models.length < 2) return asked;
    return `${asked} · ${models.slice(0, 3).join(', ')}${models.length > 3 ? ` and ${models.length - 3} more` : ''}`;
}

/**
 * "Asked 3 times · gpt-5, claude-opus-5-5 [Compare answers]" in the open chat when its question has other answers: a
 * retry, the same question in another AI tool, or asked again later. Loaded after the chat shows; left out when there
 * are none or they can't be loaded.
 */
async function showAsked(entry, strip) {
    let found;
    try {
        found = await api.sameQuestion(entry.id);
    } catch {
        return;
    }
    const line = askedLine(found);
    if (!line || !strip.isConnected) return;
    const text = document.createElement('span');
    text.className = 'asked-text';
    text.textContent = line;
    strip.replaceChildren(text, button('Compare answers', 'btn btn-outline btn-sm compare-btn',
        () => compareAnswers(entry.id, found), { 'aria-keyshortcuts': 'C',
            title: 'See the answers to this question side by side, with the differences marked (C)' }));
    strip.hidden = false;
}

/** Compare from an open chat: with the answer saved just before it (else just after); the others are a pick away. */
function compareAnswers(id, found) {
    const at = found.answers.findIndex(answer => answer.id === id);
    const others = found.answers.filter(answer => answer.id !== id);
    const other = (at > 0 ? found.answers[at - 1] : found.answers[at + 1]) ?? others[0];
    if (other) openCompare({ ids: [id, other.id], anchor: id, choices: others, back: () => openPrompt(id) });
}

/** Compare of the two selected chats. */
function compareSelected() {
    if (state.selected.size === 2) openCompare({ ids: [...state.selected] });
}

/**
 * Wraps the shown text ranges of box ([start, end), in order, apart) in marks from make(), one per text node a range
 * touches, in one pass; returns the marks of each range. A formula a range reaches into is marked whole, for the
 * first range that does.
 */
function markRanges(box, ranges, make) {
    const groups = ranges.map(() => []);
    let r = 0;
    for (const { node, start: at, text, whole } of shownParts(box).parts) {
        const length = text.length;
        while (r < ranges.length && ranges[r][1] <= at) r++;
        if (r === ranges.length) break;
        if (whole) {
            if (ranges[r][0] < at + length) {
                const mark = make();
                node.replaceWith(mark);
                mark.append(node);
                groups[r].push(mark);
            }
            continue;
        }
        const pieces = [];
        for (let i = r; i < ranges.length && ranges[i][0] < at + length; i++) {
            const from = Math.max(ranges[i][0] - at, 0);
            const to = Math.min(ranges[i][1] - at, length);
            if (from < to) pieces.push([i, from, to]);
        }
        const parent = node.parentElement;
        const layout = parent === box || LAYOUT_PARENTS.has(parent?.tagName);
        let rest = node; // the part of the node before the pieces marked so far (they go from the end backwards)
        for (const [i, from, to] of pieces.reverse()) {
            if (layout && !rest.nodeValue.slice(from, to).trim()) continue;
            if (to < rest.nodeValue.length) rest.splitText(to);
            const piece = from > 0 ? rest.splitText(from) : rest;
            const mark = make();
            piece.replaceWith(mark);
            mark.append(piece);
            groups[i].unshift(mark);
        }
    }
    return groups;
}

/**
 * Two answers side by side, the earlier on the left: who answered and when, the question once when it is the same
 * (else each above its answer), and the words only one of them has marked ("Mark the differences"; Previous and Next,
 * or P and N, go through them). Open, Copy and Star for each. {@code anchor}: the chat it was opened from ("This
 * chat"); {@code choices}: the other answers to its question, one of which is compared with it.
 */
async function openCompare({ ids, anchor = null, choices = [], back = null }) {
    let entries;
    try {
        entries = await Promise.all(ids.map(id => api.getPrompt(id)));
    } catch (e) {
        return toast(e.message, 'error');
    }
    entries.sort((x, y) => new Date(x.createdAt) - new Date(y.createdAt) || x.id - y.id);
    const oneQuestion = questionKey(entries[0].prompt) === questionKey(entries[1].prompt);
    const nth = i => (i ? 'later' : 'earlier');
    const other = entries.find(entry => entry.id !== anchor);
    const body = fragment(`
        <div class="compare">
            ${oneQuestion ? '<div class="section-label">Question</div><div class="prompt-full md compare-question"></div>' : ''}
            <div class="compare-choice"></div>
            <div class="compare-bar">
                <label class="check-label"><input type="checkbox" name="mark"> Mark the differences</label>
                <span class="compare-summary"></span>
                <span class="compare-steps" hidden>
                    <button type="button" class="btn btn-outline btn-sm" data-step="-1" aria-keyshortcuts="P"
                        title="The difference before (P)">‹ Previous</button>
                    <span class="compare-pos" aria-live="polite"></span>
                    <button type="button" class="btn btn-outline btn-sm" data-step="1" aria-keyshortcuts="N"
                        title="The next difference (N)">Next ›</button>
                </span>
            </div>
            <div class="compare-cols">${entries.map((entry, i) => `
                <section class="compare-col" aria-label="${escapeHtml(`The ${nth(i)} answer: ${
                    [entry.model, formatDate(entry.createdAt)].filter(Boolean).join(', ')}`)}">
                    <header class="compare-head">
                        <div class="compare-who">${escapeHtml(entry.model || 'Model not saved')}${entry.source
                            ? ` <span class="muted">· ${escapeHtml(toolName(entry.source))}</span>` : ''}${entry.id === anchor
                            ? ' <span class="compare-this">This chat</span>' : ''}</div>
                        <div class="card-meta">${meta(formatDate(entry.createdAt), entry.workspace)}<span class="compare-words"></span></div>
                        <div class="compare-actions"></div>
                    </header>
                    ${oneQuestion ? '' : '<div class="section-label">Question</div><div class="prompt-full md compare-text"></div>'}
                    <div class="section-label">Answer</div>
                    <div class="compare-answer md compare-text"></div>
                </section>`).join('')}
            </div>
        </div>`);
    const cols = [...body.querySelectorAll('.compare-col')];
    const boxes = cols.map(col => ({ prompt: col.querySelector('.prompt-full'), response: col.querySelector('.compare-answer') }));
    if (anchor !== null && choices.length > 1) { // which other answer to the same question
        const pick = document.createElement('select');
        pick.className = 'compare-pick';
        pick.name = 'compare-with';
        for (const choice of choices) {
            const option = document.createElement('option');
            option.value = choice.id;
            option.textContent = [formatDate(choice.createdAt), choice.model, toolName(choice.source), choice.workspace]
                .filter(Boolean).join(' · ');
            option.selected = choice.id === other.id;
            pick.append(option);
        }
        pick.addEventListener('change', async () => {
            await openCompare({ ids: [anchor, Number(pick.value)], anchor, choices, back });
            el.modalBody.querySelector('.compare-pick')?.focus();
        });
        body.querySelector('.compare-choice').append(formRow('Compare this chat with', pick));
    }
    cols.forEach((col, i) => {
        const entry = entries[i];
        const actions = col.querySelector('.compare-actions');
        actions.append(
            button('Open', 'btn btn-outline btn-sm', () => openPrompt(entry.id, { focusTitle: true }),
                { 'aria-label': `Open the ${nth(i)} chat` }),
            button('Copy', 'btn btn-outline btn-sm', () => navigator.clipboard.writeText(entry.response ?? '')
                .then(() => toast('Answer copied')), { 'aria-label': `Copy the ${nth(i)} answer` }),
            button(entry.starredAt ? 'Starred' : 'Star', 'btn btn-outline btn-sm star-btn',
                e => setStar(entry.id, e.currentTarget.getAttribute('aria-pressed') !== 'true', entry.workspaceId),
                { 'aria-pressed': String(entry.starredAt != null), 'data-id': entry.id,
                    title: entry.starredAt ? STAR_TITLE.on : STAR_TITLE.off }, 'star'));
    });

    const fields = oneQuestion ? ['response'] : ['prompt', 'response'];
    const show = (box, text) => {
        box.innerHTML = text ? markdown(text) : '<span class="muted">No answer stored</span>';
        addCodeBars(box);
    };
    if (oneQuestion) show(body.querySelector('.compare-question'), entries[0].prompt);
    const results = {};
    const toggle = body.querySelector('[name="mark"]');
    const summary = body.querySelector('.compare-summary');
    const stepsBar = body.querySelector('.compare-steps');
    const pos = body.querySelector('.compare-pos');
    const [prev, next] = stepsBar.querySelectorAll('[data-step]');
    let at = -1;
    const stops = () => [...body.querySelectorAll('mark.diff-stop')].map(mark => ({ mark, r: mark.getBoundingClientRect() }))
        .sort((x, y) => x.r.top - y.r.top || x.r.left - y.r.left).map(x => x.mark);
    const render = mark => {
        for (const field of fields) {
            boxes.forEach((box, i) => show(box[field], entries[i][field]));
            results[field] ??= compareTexts(entries[0][field] ? shownText(boxes[0][field]) : '',
                entries[1][field] ? shownText(boxes[1][field]) : '');
            if (!mark || !results[field].complete) continue;
            ['a', 'b'].forEach((side, i) => {
                const groups = markRanges(boxes[i][field], results[field][side], () => {
                    const m = document.createElement('mark');
                    m.className = 'diff';
                    return m;
                });
                groups.forEach((group, g) => {
                    if (!group.length) return;
                    group.forEach(m => { m.dataset.diff = `${field}-${side}-${g}`; });
                    group[0].classList.add('diff-stop');
                    group[0].tabIndex = -1;
                    group[0].setAttribute('aria-description',
                        `Only in the ${nth(i)} ${field === 'prompt' ? 'question' : 'answer'}`);
                });
            });
        }
        const count = body.querySelectorAll('mark.diff-stop').length;
        at = -1;
        stepsBar.hidden = count === 0;
        pos.textContent = count ? plural(count, 'difference') : '';
        prev.disabled = true;
        next.disabled = count === 0;
    };
    const go = delta => {
        const list = stops();
        if (!list.length) return;
        at = Math.max(0, Math.min(list.length - 1, at + delta));
        const target = list[at];
        body.querySelectorAll('mark.diff-current').forEach(m => m.classList.remove('diff-current'));
        body.querySelectorAll(`mark[data-diff="${target.dataset.diff}"]`).forEach(m => m.classList.add('diff-current'));
        target.scrollIntoView({ block: 'center' });
        const words = [...body.querySelectorAll(`mark[data-diff="${target.dataset.diff}"]`)].map(m => m.textContent).join('');
        pos.innerHTML = `${at + 1} of ${list.length}<span class="sr-only">: ${escapeHtml(
            target.getAttribute('aria-description'))}, “${escapeHtml(cutAtWord(words.replace(/\s+/g, ' ').trim(), 120))}”</span>`;
        prev.disabled = at <= 0;
        next.disabled = at >= list.length - 1;
    };
    prev.addEventListener('click', () => go(-1));
    next.addEventListener('click', () => go(1));
    render(false);
    const view = compareView(results.response);
    summary.textContent = view.summary;
    boxes.forEach((box, i) => {
        cols[i].querySelector('.compare-words').textContent = entries[i].response
            ? ` · ${plural(results.response.words[i ? 'b' : 'a'], 'word')}` : '';
    });
    toggle.checked = view.mark;
    toggle.closest('label').hidden = !view.canMark;
    toggle.addEventListener('change', () => render(toggle.checked));
    if (view.mark) render(true);
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    openModal({ title: 'Compare answers', body,
        foot: [...(back ? [button('Back', 'btn btn-outline', back)] : []), spacer,
            button('Close', 'btn btn-primary', closeModal)] });
    hlUi.chat = null; // no highlighting here: the open chat is gone
}

// ---------------------------------------------------------------- recently deleted

/** "Deleted 3 hours ago · 30 days left · starred · 2 highlights": when, how long it stays, and what comes back with it. */
function deletedLine(item, now = new Date()) {
    const day = 24 * 60 * 60_000;
    const left = new Date(item.keepUntil) - now;
    const parts = [`Deleted ${agoText(now - new Date(item.deletedAt))}`,
        left < day ? 'less than a day left' : `${plural(Math.round(left / day), 'day')} left`];
    if (item.starred) parts.push('starred');
    if (item.highlightCount) parts.push(plural(item.highlightCount, 'highlight'));
    return parts.join(' · ');
}

/** "12 deleted chats for “retry”" */
function trashStats({ total, q = '' }) {
    return plural(total, 'deleted chat') + (q ? ` for “${q}”` : '');
}

function deletedMessage(count) {
    return count === 1 ? 'Moved to Recently deleted' : `Moved ${plural(count, 'chat')} to Recently deleted`;
}

/** What a restore did, in one line: where one chat went or how many came back, and any that were gone already. */
function restoredMessage({ restored, missing }) {
    if (!restored.length) {
        return missing.length === 1 ? 'That chat is no longer in Recently deleted'
            : 'Those chats are no longer in Recently deleted';
    }
    const one = restored[0];
    let text = restored.length > 1 ? `Restored ${plural(restored.length, 'chat')}`
        : `Restored to ${one.workspace}${one.merged ? ': the same chat had been saved again, so they are one now' : ''}`;
    if (missing.length) {
        text += `; ${missing.length} ${missing.length === 1 ? 'was' : 'were'} no longer in Recently deleted`;
    }
    return text;
}

/**
 * Brings chats back from Recently deleted (Undo after a delete, Restore in the list, or Restore all) and says where
 * they went; many come back in rounds of 500, with how far it got.
 */
async function restoreChats(ids) {
    if (!ids.length) return null;
    const progress = ids.length > RESTORE_ROUND ? progressToast(`Restoring ${plural(ids.length, 'chat')}…`, ids.length)
        : null;
    const { results, error, done } = await inChunks(ids, RESTORE_ROUND, chunk => api.restoreTrash(chunk),
        moved => progress?.update(moved));
    progress?.close();
    if (!results.length) {
        toast(error.message, 'error');
        return null;
    }
    const result = mergeResults(results, ['restored', 'missing']);
    toast(restoredMessage(result));
    if (error) toast(`Stopped after ${plural(done, 'chat')}: ${error.message}`, 'error');
    await refreshAll();
    return result;
}

/** Restore all in Recently deleted: every deleted chat its search finds (up to 10,000), asked first. */
async function restoreEverything() {
    let found;
    try {
        found = await api.trashIds({ q: state.q });
    } catch (e) {
        return toast(e.message, 'error');
    }
    const n = found.ids.length;
    if (!n) return toast('Nothing to restore: Recently deleted changed meanwhile');
    const what = found.total > n ? `the ${plural(n, 'chat')} deleted last (of ${found.total.toLocaleString('en-US')})`
        : n === 1 ? 'the 1 chat' : `all ${plural(n, 'chat')}`;
    if (!await confirmDialog(`Restore ${what}${state.q ? ` that match “${state.q}”` : ''}? Each goes back to the `
        + 'workspace it was in, with its star, tags and highlights.', 'Restore', 'btn btn-primary')) return;
    await restoreChats(found.ids);
    el.q.focus();
}

function renderTrash() {
    const { items, total, keepDays } = state.result;
    el.stats.textContent = trashStats({ total, q: state.q });
    renderSidebar();
    if (!items.length) {
        el.results.innerHTML = trashEmptyState(keepDays);
        el.pager.replaceChildren();
        return;
    }
    const intro = document.createElement('div');
    intro.className = 'trash-intro';
    intro.innerHTML = `<p>Deleted chats stay here for ${keepDays} days, then they are gone for good.</p>`;
    intro.append(button(state.q ? 'Restore all found' : 'Restore all', 'btn btn-outline btn-sm', restoreEverything,
        { title: state.q ? `Bring back the ${plural(total, 'chat')} this search finds` : 'Bring back every deleted chat' }),
    button('Empty Recently deleted', 'btn btn-outline btn-sm btn-danger', emptyTrash));
    el.results.replaceChildren(intro, ...items.map(trashCard));
    el.results.querySelectorAll('.trash-a').forEach(box => {
        if (box.scrollHeight > box.clientHeight + 2) box.classList.add('long'); // fades out at the bottom
    });
    const pattern = codePattern(state.q); // the same words the search looked for, in any case
    if (pattern) el.results.querySelectorAll('.trash-q, .trash-a').forEach(n => highlight(n, pattern));
    renderPager(total);
}

function trashEmptyState(keepDays = 30) {
    if (!state.q) {
        return `<div class="empty-state"><h3>Nothing in Recently deleted</h3>
            <p>A chat you delete waits here for ${keepDays} days, so you can bring it back. After that it is gone for
            good.</p></div>`;
    }
    return `<div class="empty-state"><h3>No deleted chats match “${escapeHtml(state.q)}”</h3>
        <p>Every word must be in the question or the answer, in any case; put <code>"a few words"</code> in quotes to
        find them side by side.</p></div>`;
}

function trashCard(item) {
    const card = document.createElement('article');
    card.className = 'card trash-card';
    card.dataset.trash = item.id; // not data-id: that names a chat that can be opened
    card.innerHTML = `
        <div class="card-head">
            ${wsChipHtml(item.workspace)}
            <span class="card-meta">${meta(`saved ${formatDate(item.createdAt)}`, item.model, toolName(item.source))}</span>
            <span class="card-actions">
                <button type="button" class="btn btn-outline btn-sm" data-act="restore"
                    aria-describedby="trash-q-${item.id}">Restore</button>
                <button type="button" class="text-btn trash-forever" data-act="forever"
                    aria-describedby="trash-q-${item.id}">Delete forever</button>
            </span>
        </div>
        <div class="trash-q" id="trash-q-${item.id}">${escapeHtml(item.promptPreview || 'Untitled question')}</div>
        ${item.responsePreview ? `<div class="card-response md trash-a">${markdown(item.responsePreview)}</div>` : ''}
        <div class="trash-when">${escapeHtml(deletedLine(item))}</div>`;
    return card;
}

function onTrashCardClick(event, card) {
    const act = event.target.closest('[data-act]')?.dataset.act;
    const item = state.result?.items.find(i => i.id === Number(card.dataset.trash));
    if (!item || !act) return;
    if (act === 'restore') restoreTrashCard(item, card);
    if (act === 'forever') deleteForeverCard(item, card);
}

async function restoreTrashCard(item, card) {
    const index = [...el.results.querySelectorAll('.trash-card')].indexOf(card);
    if (await restoreChats([item.id])) focusCard(index, '[data-act="restore"]');
}

async function deleteForeverCard(item, card) {
    if (!await confirmDialog('Delete this chat for good? It can’t be brought back.', 'Delete forever')) return;
    const index = [...el.results.querySelectorAll('.trash-card')].indexOf(card);
    try {
        await api.deleteForever(item.id);
    } catch (e) {
        if (e.status !== 404) return toast(e.message, 'error');
    }
    toast('Deleted for good');
    await refreshAll();
    focusCard(index, '[data-act="restore"]');
}

async function emptyTrash() {
    const count = state.trash?.count ?? state.result?.total ?? 0;
    const what = count === 1 ? 'the 1 chat' : `all ${plural(count, 'chat')}`;
    if (!await confirmDialog(`Delete ${what} in Recently deleted for good? They can’t be brought back.`,
        'Delete for good')) return;
    let result;
    try {
        result = await api.emptyTrash();
    } catch (e) {
        return toast(e.message, 'error');
    }
    toast(`Deleted ${plural(result.deleted, 'chat')} for good`);
    await refreshAll();
    el.q.focus();
}

// ---------------------------------------------------------------- notes

async function openNote(id, { travel = false, focusTitle = false } = {}) {
    let note;
    try {
        note = await api.getNote(id);
    } catch (e) {
        toast(e.message, 'error');
        return false;
    }
    const body = fragment(`
        <div class="detail-meta">
            ${wsChipHtml(note.workspace, ` › ${escapeHtml(note.notebook)}`)}
            <span class="card-meta">${meta(`updated ${formatDate(note.updatedAt)}`, note.model, toolName(note.source))}</span>
            <span class="card-tags">${chips(note.tags)}</span>
        </div>
        <div class="response-full md"></div>
        <details class="source-prompt" hidden>
            <summary class="section-label">Source prompt <span class="source-link"></span></summary>
            <div class="prompt-full md"></div>
        </details>`);
    // at the end of the line over the note, like the open chat's
    body.querySelector('.detail-meta').append(noteAiPinButton(note.id, note.workspaceId, Boolean(note.aiPinnedAt)));
    const content = body.querySelector('.response-full');
    content.innerHTML = markdown(note.content);
    addCodeBars(content);
    highlight(content, highlightPattern(state.q, state.mode));
    if (note.sourcePrompt != null || note.sourcePromptId != null) {
        const section = body.querySelector('.source-prompt');
        section.hidden = false;
        section.querySelector('.prompt-full').innerHTML = note.sourcePrompt != null ? markdown(note.sourcePrompt)
            : '<span class="muted">(prompt text not kept)</span>';
        if (note.sourcePromptId != null) {
            section.querySelector('.source-link').append(button(`Open prompt #${note.sourcePromptId}`, 'text-btn', e => {
                e.preventDefault(); // do not toggle the section
                openPrompt(note.sourcePromptId);
            }));
        }
    }
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    openModal({
        title: note.title,
        body,
        place: { kind: 'note', id: note.id },
        travel,
        foot: [
            button('Delete', 'btn btn-danger', () => deleteNotes([note.id], true)),
            spacer,
            button('Export', 'btn btn-outline', () => openExport({ back: () => openNote(note.id, { focusTitle: true }),
                load: async () => ({ items: [{ kind: 'note', ...note }], missing: 0 }) }), {
                title: 'Save this note as a Markdown file, a PDF or a web page' }),
            button('Keep beside', 'btn btn-outline', () => keepBeside({ kind: 'note', id: note.id }), {
                'data-keep-beside': '', 'aria-keyshortcuts': 'B', title: keepBesideTitle('note') }),
            button('Copy', 'btn btn-outline', () => navigator.clipboard.writeText(note.content).then(() => toast('Note copied'))),
            button('Edit', 'btn btn-outline', () => openNoteForm(note)),
            button('Close', 'btn btn-primary', closeModal),
        ],
    });
    if (focusTitle) {
        el.modalTitle.tabIndex = -1; // the form it was saved from is gone: keep keyboard users in the dialog
        el.modalTitle.focus();
    }
    return true;
}

/** Notebook names of a workspace (by name) for the notebook datalist. */
async function notebookOptions(workspaceNameValue, datalist) {
    const ws = state.workspaces.find(w => w.name.toLowerCase() === (workspaceNameValue ?? '').trim().toLowerCase());
    const notebooks = ws ? await api.notebooks(ws.id).catch(() => []) : [];
    const names = new Set(['General', ...notebooks.map(n => n.name)]);
    datalist.replaceChildren(...[...names].map(n => Object.assign(document.createElement('option'), { value: n })));
}

function notebookField(value, workspaceInput) {
    const listId = `nb-${Math.random().toString(36).slice(2, 8)}`;
    const datalist = document.createElement('datalist');
    datalist.id = listId;
    const field = input(value ?? 'General', { list: listId, placeholder: 'General', maxlength: 255 });
    const refresh = async reset => {
        await notebookOptions(workspaceInput.value, datalist);
        const names = [...datalist.options].map(o => o.value.toLowerCase());
        if (reset && !names.includes(field.value.trim().toLowerCase())) field.value = 'General';
    };
    workspaceInput.addEventListener('change', () => refresh(true));
    refresh(false);
    return { field, datalist };
}

function currentNotebookName() {
    return state.notebooks.find(n => n.id === state.notebookId)?.name ?? 'General';
}

function openNoteForm(note = null) {
    const ws = input(note ? note.workspace : workspaceName(state.workspaceId), { list: 'workspace-names', placeholder: 'default' });
    const { field: notebook, datalist } = notebookField(note ? note.notebook : currentNotebookName(), ws);
    const title = input(note?.title ?? '', { maxlength: 500, placeholder: 'derived from the content when empty' });
    const tags = input(note ? note.tags.join(', ') : '', { placeholder: 'comma separated' });
    const content = textarea(note?.content, true);
    const grid = document.createElement('div');
    grid.className = 'form-grid four';
    grid.append(formRow('Workspace', ws), formRow('Notebook', notebook), formRow('Title', title), formRow('Tags', tags));
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            if (note) {
                const target = state.workspaces.find(w => w.name.toLowerCase() === ws.value.trim().toLowerCase());
                if (!target && ws.value.trim() && ws.value.trim().toLowerCase() !== note.workspace.toLowerCase()) {
                    throw new Error(`Workspace "${ws.value.trim()}" does not exist — create it first`);
                }
                await api.updateNote(note.id, {
                    title: title.value.trim() ? title.value : note.title, tags: parseTags(tags.value),
                    notebook: notebook.value.trim() || 'General', workspaceId: target ? target.id : note.workspaceId,
                    content: changed(note.content, content.value),
                });
                toast('Note saved');
                await refreshAll();
                openNote(note.id, { focusTitle: true });
            } else {
                const created = await api.createNote({ workspace: ws.value, notebook: notebook.value, title: title.value,
                    tags: parseTags(tags.value), content: content.value, source: 'manual-ui' });
                toast(`Saved to My Notes › ${created.notebook}`);
                closeModal();
                await refreshAll();
            }
        } catch (e) {
            error.textContent = e.message;
        }
    };
    openModal({
        title: note ? 'Edit note' : 'New note',
        body: [grid, datalist, formRow('Content (markdown)', content)],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal(note ? () => openNote(note.id) : closeModal)),
            button('Save', 'btn btn-primary', save)],
        form: true,
    });
    (ws.value ? (note ? content : title) : ws).focus();
}

/** "Save to notes": the response becomes a note in the prompt's workspace, the prompt is kept as its source. */
function openPromoteForm(entry) {
    const ws = input(entry.workspace, { disabled: 'disabled' });
    const { field: notebook, datalist } = notebookField('General', ws);
    const title = input('', { maxlength: 500, placeholder: 'derived from the prompt when empty' });
    const tags = input(entry.tags.join(', '), { placeholder: 'comma separated' });
    const include = document.createElement('input');
    include.type = 'checkbox';
    include.checked = true;
    const includeRow = document.createElement('label');
    includeRow.className = 'check-label';
    includeRow.append(include, ' Keep the prompt as the note\'s source');
    const grid = document.createElement('div');
    grid.className = 'form-grid four';
    grid.append(formRow('Workspace', ws), formRow('Notebook', notebook), formRow('Title', title), formRow('Tags', tags));
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            const note = await api.promotePrompt(entry.id, { notebook: notebook.value, title: title.value,
                tags: parseTags(tags.value), includePrompt: include.checked });
            toast(`Saved to My Notes › ${note.notebook}`);
            closeModal();
            await refreshAll();
        } catch (e) {
            error.textContent = e.message;
        }
    };
    openModal({
        title: `Save prompt #${entry.id} to notes`,
        body: [grid, datalist, includeRow],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal(() => openPrompt(entry.id))),
            button('Save as note', 'btn btn-primary', save)],
        form: true,
    });
    notebook.focus();
}

async function deleteNotes(ids, fromModal = false) {
    const message = ids.length === 1 ? `Delete note #${ids[0]}? This cannot be undone.`
        : `Delete ${ids.length} selected notes? This cannot be undone.`;
    if (!await confirmDialog(message)) return;
    try {
        if (ids.length === 1) {
            await api.deleteNote(ids[0]);
        } else {
            await api.bulkDeleteNotes(ids);
        }
        toast(ids.length === 1 ? 'Note deleted' : `Deleted ${ids.length} notes`);
        if (fromModal) closeModal();
        besideDeleted('note', ids);
        await refreshAll();
    } catch (e) {
        toast(e.message, 'error');
    }
}

// ---------------------------------------------------------------- Keep beside: an answer or a note in a panel at the side

/** Where this browser keeps what is kept beside the chats ({kind, id}) and the panel's width: nothing goes to the server. */
const BESIDE_KEY = 'promptbackup.beside';
const BESIDE_WIDTH_KEY = 'promptbackup.besideWidth';
/** The panel's width in pixels: to start with, at least and at most; the chat keeps at least 40% of the popup. */
const BESIDE_START = 420;
const BESIDE_MIN = 280;
const BESIDE_MAX = 900;
const BESIDE_SHARE = 0.6;
/** How far a key on the panel's edge moves it; with Shift, further. */
const BESIDE_STEP = 16;
const BESIDE_BIG_STEP = 80;
/** Up to this window width the panel is a sheet over the chat, as styles.css says. */
const BESIDE_SHEET_QUERY = '(max-width: 900px)';
/** The popup's widest with the panel in it, as styles.css says (dialog.modal.beside-on). */
const BESIDE_POPUP_MAX = 1700;

/** What is kept beside, as this browser stored it: {kind: 'chat' | 'note', id}; null when nothing (or not that). */
function besideKept(text) {
    let kept;
    try {
        kept = JSON.parse(text ?? 'null');
    } catch {
        return null;
    }
    const id = Number(kept?.id);
    return (kept?.kind === 'chat' || kept?.kind === 'note') && Number.isSafeInteger(id) && id > 0
        ? { kind: kept.kind, id } : null;
}

/** The panel's width: as it was left ({@code stored}), else 420; at least 280, at most 900 and 60% of {@code room}. */
function besideWidth(stored, room) {
    const most = Math.max(BESIDE_MIN, Math.min(BESIDE_MAX, Math.floor(room * BESIDE_SHARE)));
    const wanted = Number.parseInt(stored, 10);
    return Math.min(most, Math.max(BESIDE_MIN, Number.isFinite(wanted) ? wanted : BESIDE_START));
}

/** A key on the panel's edge: its new width (← wider, → narrower, Home narrowest, End widest); null for other keys. */
function besideKeyWidth(width, key, shift, room) {
    const step = shift ? BESIDE_BIG_STEP : BESIDE_STEP;
    switch (key) {
        case 'ArrowLeft': return besideWidth(width + step, room); // the edge to the left: a wider panel
        case 'ArrowRight': return besideWidth(width - step, room);
        case 'Home': return besideWidth(BESIDE_MIN, room);
        case 'End': return besideWidth(BESIDE_MAX, room);
        default: return null;
    }
}

/** What the panel calls what it holds: a note's title; a chat's question by the name its user gave it, else its words. */
function besideTitle(kind, item) {
    if (kind === 'note') return String(item?.title ?? '').trim() || `Note #${item?.id}`;
    return String(item?.questionName ?? '').trim() || answerPeek(item?.prompt).line || `Prompt #${item?.id}`;
}

/**
 * The top of the panel: its title (which names the panel for a screen reader, and opens what it holds in full), Copy
 * and ×, and under them where it comes from.
 */
function besideHeadHtml(kind, item) {
    const what = kind === 'note' ? 'note' : 'answer';
    const place = kind === 'note' ? wsChipHtml(item.workspace, ` › ${escapeHtml(item.notebook ?? '')}`)
        : wsChipHtml(item.workspace);
    return `<div class="beside-head">
        <h3 class="beside-title" id="beside-title"><span class="beside-kicker">Beside you<span class="sr-only">: </span></span><button
            type="button" class="beside-open" data-beside-open title="Open this ${what} in full">${escapeHtml(
            besideTitle(kind, item))}</button></h3>
        <button type="button" class="text-btn" data-beside-copy>Copy</button>
        <button type="button" class="icon-btn beside-close" data-beside-close aria-label="Close the panel beside you"
            title="Close the panel (Esc)">×</button>
    </div>
    <p class="beside-meta">${place}<span class="card-meta">${meta(formatDate(kind === 'note' ? item.updatedAt
        : item.createdAt), item.model)}</span></p>`;
}

/** What is said when what was kept beside is deleted: the panel closes. */
function besideGoneText(kind) {
    return `The ${kind === 'note' ? 'note' : 'answer'} kept beside you was deleted, so the panel closed`;
}

/** What Keep beside does, on an answer or a note. */
function keepBesideTitle(kind) {
    return `Keep this ${kind === 'note' ? 'note' : 'answer'} in a panel beside you while you read on (B)`;
}

/** Whether Escape closes the panel (and not the popup): with the keys in it, or while it is a sheet over the chat. */
function besideTakesEscape({ shown, sheet, inPanel }) {
    return Boolean(shown && (sheet || inPanel));
}

/**
 * What is kept beside ({kind, id}), the chat or note itself once read, where the keys were before they went into the
 * panel, its width on screen, and the width picked by hand (for a browser whose storage is switched off).
 */
const beside = { kept: null, item: null, back: null, width: BESIDE_START, wanted: null };

function storedBeside() {
    try {
        return besideKept(localStorage.getItem(BESIDE_KEY));
    } catch {
        return null; // storage switched off: nothing kept from before
    }
}

function storeBeside(kept) {
    try {
        if (kept) localStorage.setItem(BESIDE_KEY, JSON.stringify(kept));
        else localStorage.removeItem(BESIDE_KEY);
    } catch {
        // storage switched off: kept until the page is loaded again
    }
}

function storedBesideWidth() {
    try {
        return localStorage.getItem(BESIDE_WIDTH_KEY);
    } catch {
        return null;
    }
}

function storeBesideWidth(width) {
    try {
        localStorage.setItem(BESIDE_WIDTH_KEY, String(width));
    } catch {
        // storage switched off: the width lasts until the page is loaded again
    }
}

/** How wide the popup is with the panel in it: at most 1700 pixels and 98% of the window. */
function besidePopupWidth() {
    return Math.min(BESIDE_POPUP_MAX, Math.round(window.innerWidth * 0.98));
}

/** Whether the window is narrow enough for the panel to be a sheet over the chat. */
function besideSheet() {
    return typeof matchMedia === 'function' && matchMedia(BESIDE_SHEET_QUERY).matches;
}

/** Whether the panel is on screen. */
function besideShown() {
    return el.modal.open && !el.beside.hidden;
}

/** The panel {@code width} pixels wide, its edge saying so to a screen reader; remembered when picked by hand. */
function setBesideWidth(width, remember = false) {
    beside.width = width;
    el.modal.style.setProperty('--beside-w', `${width}px`);
    el.besideDivider.setAttribute('aria-valuenow', String(width));
    el.besideDivider.setAttribute('aria-valuemin', String(BESIDE_MIN));
    el.besideDivider.setAttribute('aria-valuemax', String(besideWidth(BESIDE_MAX, besidePopupWidth())));
    el.besideDivider.setAttribute('aria-valuetext', `${width} pixels wide`);
    if (remember) {
        beside.wanted = width;
        storeBesideWidth(width);
    }
}

/**
 * The panel beside a chat, a conversation read on one page or a note in the popup; out of sight (still kept) under a
 * form or with the popup closed. Over a narrow window it is a sheet, and the chat under it is out of reach.
 */
function placeBeside() {
    const on = Boolean(beside.kept && beside.item && modal.place && el.modal.open);
    const sheet = on && besideSheet();
    el.beside.hidden = !on;
    el.besideDivider.hidden = !on;
    el.modal.classList.toggle('beside-on', on);
    [el.modalBody, el.listenBar, el.modalFoot].forEach(node => { node.inert = sheet; });
    if (on) setBesideWidth(besideWidth(storedBesideWidth() ?? beside.wanted, besidePopupWidth()));
}

/** A chat, a conversation or a note opened in the popup (or a form over them): the panel beside it, read again. */
function besideOnPlace() {
    placeBeside();
    if (beside.kept && modal.place) loadBeside().then(read => { if (read) placeBeside(); });
}

/**
 * Reads what is kept beside and draws it, unless it is as shown already (so the place read in the panel stays);
 * deleted meanwhile: the panel closes, saying so. True once it is read.
 */
async function loadBeside() {
    const kept = beside.kept;
    let item;
    try {
        item = kept.kind === 'note' ? await api.getNote(kept.id) : await api.getPrompt(kept.id);
    } catch (e) {
        if (beside.kept !== kept) return false; // something else was kept meanwhile
        if (e.status === 404) closeBeside({ message: besideGoneText(kept.kind) });
        else toast(e.message, 'error');
        return false;
    }
    if (beside.kept !== kept) return false;
    const changed = beside.item?.id !== item.id || beside.item.updatedAt !== item.updatedAt;
    beside.item = item;
    if (changed) renderBeside();
    return true;
}

/** Draws what is kept in the panel as the chat draws it: code with its Copy, math, a checklist to tick off. */
function renderBeside() {
    const { kind } = beside.kept;
    const item = beside.item;
    const shows = `${kind}:${item.id}`;
    const top = el.beside.dataset.shows === shows ? el.beside.scrollTop : 0; // the same one, changed: read on where it was
    const inside = el.beside.contains(document.activeElement);
    el.beside.innerHTML = besideHeadHtml(kind, item);
    const body = document.createElement('div');
    body.className = 'beside-body md';
    const text = kind === 'note' ? item.content : item.response;
    body.innerHTML = text ? markdown(text) : '<p class="muted">No response stored</p>';
    if (kind === 'chat') enableChecklist(body, item.id); // ticked here as in the chat
    addCodeBars(body);
    el.beside.append(body);
    el.beside.dataset.shows = shows;
    el.beside.scrollTop = top;
    if (inside) el.beside.focus();
}

/**
 * Keeps an answer ({kind: 'chat', id}) or a note beside the chats, in place of what was kept: the panel shows it at the
 * side of the popup, and the keys go into it. Kept already: the keys go into the panel.
 */
async function keepBeside(kept, { opener = document.activeElement } = {}) {
    if (beside.kept?.kind !== kept.kind || beside.kept.id !== kept.id || !beside.item) {
        beside.kept = kept;
        beside.item = null;
        storeBeside(kept);
        if (!await loadBeside()) return;
    }
    if (!el.beside.contains(opener)) beside.back = opener;
    placeBeside();
    el.beside.focus();
}

/** Nothing kept beside any more: the panel goes, the keys back where they were; {@code message}: why, when not asked. */
function closeBeside({ message = null } = {}) {
    const inside = el.beside.contains(document.activeElement);
    beside.kept = null;
    beside.item = null;
    storeBeside(null);
    placeBeside();
    el.beside.replaceChildren();
    delete el.beside.dataset.shows;
    if (inside) focusConversation();
    beside.back = null;
    if (message) toast(message);
}

/** The keys back in the chat, where they were before they went into the panel; else on the popup's title. */
function focusConversation() {
    const from = beside.back;
    if (from?.isConnected && el.modal.contains(from) && !el.beside.contains(from) && !from.closest('[inert]')) {
        from.focus();
    } else {
        el.modalTitle.tabIndex = -1;
        el.modalTitle.focus();
    }
}

/** F6: from the chat into the panel, and back to where the keys were; over a narrow window the sheet keeps them. */
function switchBesideFocus() {
    if (el.beside.contains(document.activeElement) && !besideSheet()) return focusConversation();
    if (!el.beside.contains(document.activeElement)) beside.back = document.activeElement;
    el.beside.focus();
}

/** Chats or notes deleted here: the panel holding one of them closes, saying so. */
function besideDeleted(kind, ids) {
    if (beside.kept?.kind === kind && ids.map(Number).includes(beside.kept.id)) {
        closeBeside({ message: besideGoneText(kind) });
    }
}

/** The panel's buttons: its title opens what it holds in the popup, Copy copies it as stored, × closes the panel. */
function onBesideClick(e) {
    if (!beside.kept || !beside.item) return;
    const { kind, id } = beside.kept;
    if (e.target.closest('[data-beside-close]')) {
        closeBeside();
    } else if (e.target.closest('[data-beside-copy]')) {
        navigator.clipboard.writeText((kind === 'note' ? beside.item.content : beside.item.response) ?? '')
            .then(() => toast(kind === 'note' ? 'Note copied' : 'Response copied'));
    } else if (e.target.closest('[data-beside-open]')) {
        if (kind === 'note') openNote(id, { focusTitle: true });
        else openPrompt(id, { focusTitle: true });
    }
}

/** Escape with the keys in the panel, or while it is a sheet over a narrow window: the panel closes, the popup stays. */
function onBesideEscape(e) {
    if (e.key !== 'Escape' || e.defaultPrevented) return;
    if (besideTakesEscape({ shown: besideShown(), sheet: besideSheet(),
        inPanel: el.beside.contains(document.activeElement) })) {
        e.preventDefault();
        closeBeside();
    }
}

/** The panel's edge dragged: the panel as wide as the pointer leaves it, remembered in this browser. */
function onBesideDrag(e) {
    if (e.button !== 0 || besideSheet()) return;
    e.preventDefault();
    const edge = e.currentTarget;
    edge.setPointerCapture?.(e.pointerId);
    edge.focus({ preventScroll: true });
    el.modal.classList.add('beside-dragging');
    const right = el.modal.getBoundingClientRect().right;
    const stop = new AbortController();
    const follow = move => setBesideWidth(besideWidth(Math.round(right - move.clientX - edge.offsetWidth / 2),
        besidePopupWidth()));
    const done = () => {
        stop.abort();
        el.modal.classList.remove('beside-dragging');
        setBesideWidth(beside.width, true);
    };
    edge.addEventListener('pointermove', follow, { signal: stop.signal });
    edge.addEventListener('pointerup', done, { signal: stop.signal });
    edge.addEventListener('pointercancel', done, { signal: stop.signal });
}

/** ← and → on the panel's edge: wider or narrower (with Shift, faster); Home and End: the narrowest and the widest. */
function onBesideDividerKey(e) {
    if (e.ctrlKey || e.metaKey || e.altKey) return;
    const width = besideKeyWidth(beside.width, e.key, e.shiftKey, besidePopupWidth());
    if (width == null) return;
    e.preventDefault();
    e.stopPropagation();
    setBesideWidth(width, true);
}

// ---------------------------------------------------------------- notebooks

function openNotebookForm(notebook) {
    if (!notebook) return;
    const name = input(notebook.name, { maxlength: 255 });
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            await api.renameNotebook(notebook.id, name.value);
            toast('Notebook renamed');
            closeModal();
            await refreshAll();
        } catch (e) {
            error.textContent = e.message;
        }
    };
    name.addEventListener('keydown', e => { if (e.key === 'Enter') save(); });
    openModal({
        title: 'Rename notebook',
        body: [formRow('Name', name)],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal()), button('Save', 'btn btn-primary', save)],
        narrow: true,
        form: true,
    });
    name.focus();
}

async function deleteNotebook(notebook) {
    if (!notebook) return;
    const message = `Delete notebook "${notebook.name}" with ${plural(notebook.noteCount, 'note')}? This cannot be undone.`;
    if (!await confirmDialog(message, 'Delete notebook')) return;
    try {
        await api.deleteNotebook(notebook.id);
        if (state.notebookId === notebook.id) state.notebookId = null;
        toast(`Notebook "${notebook.name}" deleted`);
        await refreshAll();
    } catch (e) {
        toast(e.message, 'error');
    }
}

/** "+" on a workspace folder in My Notes: create a notebook there and open it. */
function openNewNotebookForm(ws) {
    if (!ws) return;
    const name = input('', { maxlength: 255, placeholder: 'e.g. Architecture' });
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            const nb = await api.createNotebook({ workspaceId: ws.id, name: name.value });
            toast(`Notebook "${nb.name}" created in ${ws.name}`);
            closeModal();
            Object.assign(state, { view: 'notes', workspaceId: ws.id, notebookId: nb.id, page: 0, tags: [], model: '',
                source: '' });
            syncControls();
            await refreshAll();
        } catch (e) {
            error.textContent = e.message;
        }
    };
    name.addEventListener('keydown', e => { if (e.key === 'Enter') save(); });
    openModal({
        title: `New notebook in ${ws.name}`,
        body: [formRow('Name', name)],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal()), button('Create', 'btn btn-primary', save)],
        narrow: true,
        form: true,
    });
    name.focus();
}

// ---------------------------------------------------------------- workspaces

function openWorkspaceForm(ws = null) {
    const name = input(ws?.name ?? '', { maxlength: 255, placeholder: 'e.g. prompt-store' });
    const description = input(ws?.description ?? '', { placeholder: 'optional' });
    const pathField = input(ws?.path ?? '', { placeholder: 'project folder, optional' });
    // whether the AI tools connected to PromptBackup may read it, with what that means read out with the switch
    const hiding = document.createElement('div');
    hiding.className = 'form-row ai-hidden-row';
    hiding.innerHTML = `<label class="check-label"><input type="checkbox" name="ai-hidden"${ws?.aiHiddenAt ? ' checked' : ''}
        aria-describedby="ai-hidden-what"> Hide from AI tools</label>
        <p class="muted small ai-hidden-what" id="ai-hidden-what">${AI_HIDDEN_WHAT}</p>`;
    const hide = hiding.querySelector('input');
    // its colour: a dot by its name and the edge of its chats and notes in the lists
    const coloring = fragment(wsColorFieldHtml(ws?.color)).firstElementChild;
    const error = errorSpan();
    const save = async () => {
        error.textContent = '';
        try {
            const body = { name: name.value, description: description.value, path: pathField.value };
            const saved = ws ? await api.updateWorkspace(ws.id, body) : await api.createWorkspace(body);
            const hid = hide.checked && !ws?.aiHiddenAt;
            const shown = !hide.checked && Boolean(ws?.aiHiddenAt);
            if (hid) await api.hideWorkspaceFromAi(saved.id);
            if (shown) await api.showWorkspaceToAi(saved.id);
            const picked = coloring.querySelector('input[name="ws-color"]:checked')?.value ?? '';
            if (picked !== (ws?.color ?? '')) {
                await (picked ? api.setWorkspaceColor(saved.id, picked) : api.clearWorkspaceColor(saved.id));
            }
            toast(workspaceSavedText({ isNew: !ws, name: saved.name, hid, shown }));
            closeModal();
            await refreshAll();
            // the sidebar was drawn anew: the keys go to the workspace saved, not to the page
            el.workspaceList.querySelector(`.side-item[data-ws="${saved.id}"]`)?.focus();
        } catch (e) {
            error.textContent = e.message;
        }
    };
    name.addEventListener('keydown', e => { if (e.key === 'Enter') save(); });
    openModal({
        title: ws ? 'Edit workspace' : 'New workspace',
        body: [formRow('Name', name), formRow('Description', description), formRow('Path', pathField), coloring,
            hiding],
        foot: [error, button('Cancel', 'btn btn-outline', () => leaveModal()), button('Save', 'btn btn-primary', save)],
        narrow: true,
        form: true,
    });
    name.focus();
}

async function deleteWorkspace(ws) {
    if (!ws) return;
    const message = `Delete workspace "${ws.name}" with ${plural(ws.promptCount, 'prompt')} and ${plural(ws.noteCount, 'note')}? This cannot be undone.`;
    if (!await confirmDialog(message, 'Delete workspace')) return;
    try {
        await api.deleteWorkspace(ws.id);
        if (state.workspaceId === ws.id) state.workspaceId = null;
        toast(`Workspace "${ws.name}" deleted`);
        await refreshAll();
    } catch (e) {
        toast(e.message, 'error');
    }
}

// ---------------------------------------------------------------- backup & restore

function importSummary(r) {
    const counts = [plural(r.promptsImported, 'prompt'), plural(r.notesImported, 'note')];
    if (r.attachmentsImported) counts.push(plural(r.attachmentsImported, 'attachment'));
    if (r.savedSearchesImported) counts.push(plural(r.savedSearchesImported, 'saved search', 'saved searches'));
    if (r.templatesImported) counts.push(plural(r.templatesImported, 'library prompt'));
    if (r.highlightsImported) counts.push(plural(r.highlightsImported, 'highlight'));
    const added = `${counts.slice(0, -1).join(', ')} and ${counts.at(-1)} added`;
    const skipped = r.promptsSkipped + r.notesSkipped + (r.attachmentsSkipped ?? 0) + (r.savedSearchesSkipped ?? 0)
        + (r.templatesSkipped ?? 0) + (r.highlightsSkipped ?? 0);
    const notAdded = []; // prompts of the library left out for another reason than being there already
    if (r.templatesLibraryFull) {
        notAdded.push(`${plural(r.templatesLibraryFull, 'library prompt')} not added: the prompt library is full (${
            LIBRARY_MAX} prompts)`);
    }
    if (r.templatesInvalid) {
        notAdded.push(`${plural(r.templatesInvalid, 'library prompt')} not added: no name or text, too long, or with `
            + 'a character that can\'t be stored');
    }
    return [skipped ? `${added}, ${skipped} already present` : added, ...notAdded].join('; ');
}

/** "Imported from ChatGPT into ChatGPT: 4,210 exchanges added from 812 chats, 37 already there." */
function chatImportSummary(r) {
    if (!r.chats) return 'No chats found in this file.';
    const counts = [`${plural(r.added, 'exchange')} added from ${plural(r.chats, 'chat')}`];
    if (r.alreadyThere) counts.push(`${r.alreadyThere.toLocaleString('en-US')} already there`);
    if (r.skipped) counts.push(`${r.skipped.toLocaleString('en-US')} skipped`);
    if (r.savedByTool) counts.push(`${r.savedByTool.toLocaleString('en-US')} saved before by ${r.service} itself`);
    if (r.inProgress) counts.push(stillInProgress(r.inProgress));
    return `Imported from ${r.service} into ${r.workspace}: ${counts.join(', ')}.`;
}

/**
 * The .zip parts of one download as one upload: a line naming them and their sizes, then their bytes (ChatImport
 * Controller reads it). The browser reads the files as it sends them.
 */
function partsBody(files) {
    const header = `${JSON.stringify({ files: files.map(f => ({ name: f.name, size: f.size })) })}\n`;
    return new Blob([header, ...files], { type: 'application/octet-stream' });
}

/** Several files, or one that is a part of a split download, go to the import of parts. */
function isSplitDownload(files) {
    return files.length > 1 || /-part-\d+( ?\(\d+\))?\.zip$/i.test(files[0]?.name ?? '');
}

/** The marker an import leaves where a picture was that the download didn't hold. */
const MISSING_PICTURE = '[image not imported]';

/** A size limit as the import's problems say it (ChatGptMedia.size): "1.5 GB", "100 MB", "512 KB", "32 bytes". */
function limitSize(bytes) {
    const kb = 1024;
    const mb = kb * kb;
    const gb = mb * kb;
    if (bytes >= gb) return `${(Math.ceil(bytes / gb * 10) / 10).toLocaleString('en-US')} GB`;
    if (bytes >= mb) return `${Math.ceil(bytes / mb).toLocaleString('en-US')} MB`;
    if (bytes >= kb) return `${Math.ceil(bytes / kb).toLocaleString('en-US')} KB`;
    return bytes === 1 ? '1 byte' : `${bytes} bytes`;
}

/**
 * How many pictures (or voice clips) an import kept, and how many of them were new: "3 pictures kept", "3 pictures
 * kept, 1 of them new", "All 4 pictures were already kept" (an import of the same download again).
 */
function keptSummary(kept, fresh, word) {
    if (!kept) return `No ${word}s kept`;
    if (fresh === undefined || fresh >= kept) return `${plural(kept, word)} kept`;
    if (fresh === 0) return kept === 1 ? `The ${word} was already kept` : `All ${plural(kept, word)} were already kept`;
    return `${plural(kept, word)} kept, ${fresh.toLocaleString('en-US')} of them new`;
}

/**
 * What became of a ChatGPT download's pictures (ChatImportResult.Pictures): "1,556 pictures kept; 132 are named in the
 * chats but missing from this download." and the rest that happened; '' when there were none.
 */
function pictureSummary(p) {
    if (!p) return '';
    const lines = [];
    const n = count => count.toLocaleString('en-US');
    if (p.kept || p.missing) {
        const kept = keptSummary(p.kept, p.keptNew, 'picture');
        lines.push(p.missing ? `${kept}; ${n(p.missing)} ${p.missing === 1 ? 'is' : 'are'} named in the chats but `
            + 'missing from this download.' : `${kept}.`);
    }
    const left = [[p.notChosen, 'picture'], [p.voiceClipsNotChosen, 'voice clip']].filter(([count]) => count);
    if (left.length) {
        const parts = p.absentParts.length ? ` (${p.absentParts.join(', ')}, and any after it)` : '';
        const one = left.length === 1 && left[0][0] === 1;
        lines.push(`${left.map(([count, word]) => plural(count, word)).join(' and ')} ${one ? 'is' : 'are'} in parts `
            + `of this download that weren\u2019t chosen${parts}. Choose all its parts together to add them.`);
    }
    if (p.voiceClips) lines.push(`${keptSummary(p.voiceClips, p.voiceClipsNew, 'voice clip')}.`);
    if (p.filledIn) lines.push(`Pictures added to ${plural(p.filledIn, 'chat')} imported before.`);
    if (p.tooLarge) {
        const limit = limitSize(p.limitBytes);
        lines.push(`${plural(p.tooLarge, 'file')} ${p.tooLarge === 1 ? 'is' : 'are'} over the ${limit} limit for `
            + `stored files and ${p.tooLarge === 1 ? 'wasn\u2019t' : 'weren\u2019t'} kept.`);
    }
    if (p.unreadable) {
        lines.push(`${plural(p.unreadable, 'file')} couldn\u2019t be read as a picture or a sound and `
            + `${p.unreadable === 1 ? 'wasn\u2019t' : 'weren\u2019t'} kept.`);
    }
    if (p.tooPacked) {
        lines.push(`${plural(p.tooPacked, 'file')} ${p.tooPacked === 1 ? 'unpacks' : 'unpack'} to far more than a `
            + `picture or a sound does and ${p.tooPacked === 1 ? 'wasn\u2019t' : 'weren\u2019t'} kept.`);
    }
    if (p.overLimit) {
        lines.push(p.overLimit === 1 ? '1 file wasn\u2019t kept: it was past the most one import keeps.'
            : `${plural(p.overLimit, 'file')} weren\u2019t kept: they were past the most one import keeps.`);
    }
    return lines.join(' ');
}

/** The search that lists the ChatGPT chats with a picture the download didn't hold, in one workspace or all. */
function missingPicturesSearch(workspaceId) {
    return { view: 'prompts', workspaceId: workspaceId ?? null, q: MISSING_PICTURE, mode: 'exact',
        source: 'chatgpt-export' };
}

/** Closes the dialog and lists the chats of the import's workspace whose pictures weren't in the download. */
function showMissingPictures(workspace) {
    const name = (workspace ?? '').toLowerCase();
    closeModal();
    applySavedSearch(missingPicturesSearch(state.workspaces.find(w => w.name.toLowerCase() === name)?.id));
}

// ---------------------------------------------------------------- Claude Code sessions kept automatically

const CONNECT_TO_KEEP = 'open PromptBackup - Connect AI tools from the Start menu';

/**
 * The line in Backup & restore › Claude Code sessions, from GET /api/claude-code/keeping: whether Claude Code's
 * session hook keeps them, when it last handed one over and what that run added, with its button ("Turn off", "Turn on
 * again") or none. Only Connect AI tools puts the hook into Claude Code: once it is out, the line says so.
 */
function keepingLine(k, now = Date.now()) {
    const lead = 'Claude Code sessions: ';
    if (k.hookRemovedAt) {
        return { state: 'off', button: null, text: `${lead}not kept automatically, since PromptBackup\u2019s hook was `
            + `taken out of Claude Code. To keep them again, ${CONNECT_TO_KEEP}.` };
    }
    if (k.turnedOff) {
        return { state: 'off', button: 'Turn on again', text: `${lead}turned off. PromptBackup takes its hook out of `
            + 'Claude Code when your next session ends.' };
    }
    if (k.lastKeptAt) {
        const added = k.lastAdded ? plural(k.lastAdded, 'new chat') : 'nothing new';
        return { state: 'kept', button: 'Turn off', text: `${lead}kept automatically, last one ${
            agoText(Math.max(0, now - Date.parse(k.lastKeptAt)))} (${added})` };
    }
    if (k.hookAddedAt) {
        return { state: 'kept', button: 'Turn off', text: `${lead}kept automatically. The first one is kept when a `
            + 'Claude Code session ends.' };
    }
    return { state: 'none', button: null, text: `${lead}not kept automatically yet. To keep each session when it ends, `
        + `${CONNECT_TO_KEEP}.` };
}

/**
 * Backup & restore › Claude Code sessions: the line, and Turn off or Turn on again. This page can't reach Claude
 * Code's settings: turned off, the hook takes itself out when the next session ends.
 */
async function wireClaudeCodeKeeping(body) {
    const status = body.querySelector('.keeping-status');
    const toggle = body.querySelector('[data-keeping-toggle]');
    const draw = keeping => {
        const line = keepingLine(keeping);
        status.textContent = line.text;
        status.dataset.state = line.state;
        toggle.textContent = line.button ?? '';
        toggle.hidden = !line.button;
    };
    toggle.addEventListener('click', async () => {
        const turnOff = status.dataset.state !== 'off';
        toggle.disabled = true;
        try {
            draw(await api.setClaudeCodeKeeping(turnOff));
            toast(turnOff ? 'Turned off: PromptBackup takes its hook out of Claude Code when your next session ends'
                : 'Turned on again: each Claude Code session is kept when it ends');
        } catch (e) {
            toast(e.message, 'error');
        } finally {
            toggle.disabled = false;
            if (!toggle.hidden) toggle.focus(); // a disabled button lets go of the focus
        }
    });
    try {
        draw(await api.claudeCodeKeeping());
    } catch (e) {
        status.textContent = `Claude Code sessions: couldn\u2019t be checked. ${e.message}`;
    }
}

// ---------------------------------------------------------------- import from Claude Code

/** Where Claude Code keeps its sessions, written the way this system's folder window takes it. */
function claudeCodeFolder(userAgent) {
    return /Windows/.test(userAgent ?? '') ? '%USERPROFILE%\\.claude\\projects' : '~/.claude/projects';
}

/**
 * The sessions in a chosen folder: its .jsonl files outside "subagents" folders (a subagent's work, not your chats),
 * oldest first since Claude Code deletes those first; with how many files were left out and how many projects.
 */
function claudeCodeSessions(files) {
    const sessions = [];
    const projects = new Set();
    let subagents = 0;
    let other = 0;
    for (const file of files) {
        const parts = (file.webkitRelativePath || file.name).split('/');
        if (!/\.jsonl$/i.test(file.name) || file.size === 0) other++;
        else if (parts.includes('subagents')) subagents++;
        else {
            sessions.push(file);
            projects.add(parts.slice(0, -1).join('/'));
        }
    }
    const path = file => file.webkitRelativePath || file.name;
    sessions.sort((a, b) => a.lastModified - b.lastModified || path(a).localeCompare(path(b)));
    return { sessions, subagents, other, projects: projects.size };
}

/** The counts of one Claude Code import, added up over its sessions ({@link addChatImport}). */
function claudeCodeTotals(planned) {
    return { planned, sessions: 0, notSessions: 0, stopped: false, workspaces: [], exchanges: 0, added: 0,
        alreadyThere: 0, skipped: 0, savedByTool: 0, inProgress: 0, problems: [] };
}

function addChatImport(totals, r) {
    totals.sessions++;
    for (const key of ['exchanges', 'added', 'alreadyThere', 'skipped', 'savedByTool', 'inProgress']) {
        totals[key] += r[key] ?? 0;
    }
    if (r.workspace && !totals.workspaces.includes(r.workspace)) totals.workspaces.push(r.workspace);
    for (const problem of r.problems ?? []) {
        if (totals.problems.length < 5) totals.problems.push(problem);
    }
    return totals;
}

function stillInProgress(n) {
    return `${n.toLocaleString('en-US')} still in progress (import again later to add ${n === 1 ? 'it' : 'them'})`;
}

/** "a", "a and b", "a, b and c", "a, b, c and 2 more" */
function nameList(names, shown = 3) {
    if (names.length <= 1) return names.join('');
    if (names.length <= shown) return `${names.slice(0, -1).join(', ')} and ${names.at(-1)}`;
    return `${names.slice(0, shown).join(', ')} and ${(names.length - shown).toLocaleString('en-US')} more`;
}

/** "Imported 3 sessions from Claude Code into shop-api and blog: 4 exchanges added, 1 already there, …" */
function claudeCodeSummary(t) {
    const sentences = [];
    if (t.stopped) {
        sentences.push(`Stopped after ${t.sessions.toLocaleString('en-US')} of ${plural(t.planned, 'session')}.`);
    }
    if (!t.sessions) {
        sentences.push('No Claude Code sessions were imported.');
    } else {
        const counts = [`${plural(t.added, 'exchange')} added`];
        if (t.alreadyThere) counts.push(`${t.alreadyThere.toLocaleString('en-US')} already there`);
        if (t.savedByTool) counts.push(`${t.savedByTool.toLocaleString('en-US')} saved before by Claude Code itself`);
        if (t.skipped) counts.push(`${t.skipped.toLocaleString('en-US')} skipped`);
        if (t.inProgress) counts.push(stillInProgress(t.inProgress));
        const into = t.workspaces.length ? ` into ${nameList(t.workspaces)}` : '';
        sentences.push(`Imported ${plural(t.sessions, 'session')} from Claude Code${into}: ${counts.join(', ')}.`);
    }
    if (t.notSessions) {
        sentences.push(t.notSessions === 1 ? '1 file wasn\u2019t a Claude Code session.'
            : `${t.notSessions.toLocaleString('en-US')} files weren\u2019t Claude Code sessions.`);
    }
    return sentences.join(' ');
}

/**
 * Backup & restore › Import from Claude Code: choose the folder, then each session goes to the server on its own
 * (oldest first), so a long history shows how far it got and can stop between two sessions.
 */
function wireClaudeCodeImport(body) {
    const input = body.querySelector('[data-code-folder]');
    const choose = body.querySelector('[data-choose-code]');
    const found = body.querySelector('.code-found');
    const start = body.querySelector('[data-import-code]');
    const progress = body.querySelector('.code-progress');
    const bar = progress.querySelector('progress');
    const count = progress.querySelector('.code-count');
    const stop = body.querySelector('[data-stop-code]');
    const result = body.querySelector('.code-result');
    const folder = claudeCodeFolder(navigator.userAgent);
    body.querySelector('.code-folder').textContent = folder;
    body.querySelector('[data-copy-code-folder]').addEventListener('click', () => navigator.clipboard.writeText(folder)
        .then(() => toast('Folder copied'), () => toast(`Copy it by hand: ${folder}`, 'error')));

    let picked = claudeCodeSessions([]);
    let stopping = false;
    choose.addEventListener('click', () => input.click());
    input.addEventListener('change', () => {
        picked = claudeCodeSessions([...input.files]);
        const n = picked.sessions.length;
        found.textContent = n ? `Found ${plural(n, 'session')} in ${plural(picked.projects, 'project')}.`
            : 'No Claude Code sessions in this folder. Choose the folder named below.';
        start.hidden = !n;
        start.textContent = `Import ${plural(n, 'session')}`;
        result.hidden = true;
    });
    stop.addEventListener('click', () => {
        stopping = true;
        stop.disabled = true;
        stop.textContent = 'Stopping\u2026';
    });
    start.addEventListener('click', async () => {
        const sessions = picked.sessions;
        const totals = claudeCodeTotals(sessions.length);
        let failure = null;
        stopping = false;
        start.disabled = choose.disabled = true;
        stop.disabled = false;
        stop.textContent = 'Stop';
        progress.hidden = false;
        result.hidden = true;
        progress.scrollIntoView({ block: 'nearest' });
        for (let i = 0; i < sessions.length && !stopping; i++) {
            bar.value = i / sessions.length;
            count.textContent = `${(i + 1).toLocaleString('en-US')} of ${plural(sessions.length, 'session')}`;
            try {
                addChatImport(totals, await api.importChats(sessions[i], ''));
            } catch (e) {
                if (e.status === 400) {
                    totals.notSessions++; // not a session after all, or an empty file
                } else {
                    failure = e.message;
                    break;
                }
            }
        }
        totals.stopped = stopping && totals.sessions + totals.notSessions < sessions.length;
        progress.hidden = true;
        result.hidden = false;
        result.textContent = claudeCodeSummary(totals) + (failure ? ` It stopped there: ${failure}` : '');
        if (totals.problems.length) {
            const list = document.createElement('ul');
            for (const problem of totals.problems) {
                list.append(Object.assign(document.createElement('li'), { textContent: problem }));
            }
            result.append(list);
        }
        result.scrollIntoView({ block: 'nearest' });
        start.disabled = choose.disabled = false;
        toast(failure ?? (totals.added ? `Added ${plural(totals.added, 'chat')} from Claude Code`
            : 'Nothing new from Claude Code'), failure ? 'error' : 'info');
        if (totals.added) await refreshAll();
    });
}

// ---------------------------------------------------------------- import from VS Code (GitHub Copilot)

/** Where VS Code keeps its settings and Copilot chats, written the way this system's folder window takes it. */
function copilotFolder(userAgent) {
    const agent = userAgent ?? '';
    if (/Windows/.test(agent)) return '%APPDATA%\\Code\\User';
    if (/Macintosh|Mac OS X/.test(agent)) return '~/Library/Application Support/Code/User';
    return '~/.config/Code/User';
}

/**
 * The only files Import from VS Code opens, by where they are in the chosen folder (which can be Code, Code\User,
 * workspaceStorage or a copy of them): a chat session of a storage folder, the folder's workspace.json, its obsolete
 * mark (only seen, never opened), a chat of a window without a folder, a chat VS Code copied while moving it.
 */
const COPILOT_SESSION = /^((?:.*\/)?workspaceStorage\/([^/]+))\/chatSessions\/([^/]+)\.(?:jsonl|json)$/i;
const COPILOT_META = /^((?:.*\/)?workspaceStorage\/[^/]+)\/workspace\.json$/i;
const COPILOT_OBSOLETE = /^((?:.*\/)?workspaceStorage\/[^/]+)\/obsolete$/i;
const COPILOT_NO_FOLDER = /^(?:.*\/)?emptyWindowChatSessions\/([^/]+)\.(?:jsonl|json)$/i;
const COPILOT_TRANSFERRED = /^(?:.*\/)?transferredChatSessions\/([^/]+)\.(?:jsonl|json)$/i;
/** One part of an import: at most this many sessions and (but for one large session) this many bytes. */
const COPILOT_PART_SESSIONS = 20;
const COPILOT_PART_BYTES = 8 * 1024 * 1024;

/**
 * The chat sessions in a chosen folder, by their id (the file name): each with every copy of it (a storage folder's
 * key, or null for a window without a folder), the oldest first; the storage folders that hold any, with their
 * workspace.json (not read yet) and obsolete mark; how many sessions only windows without a folder hold, and how many
 * other files there were. Nothing is read here: the files are only sorted by their paths.
 */
function copilotFiles(files) {
    const sessions = new Map();
    const folders = new Map();
    let other = 0;
    const folder = key => {
        if (!folders.has(key)) folders.set(key, { key, meta: null, obsolete: false, ids: new Set() });
        return folders.get(key);
    };
    const add = (id, copy) => {
        if (!sessions.has(id)) sessions.set(id, []);
        sessions.get(id).push(copy);
    };
    for (const file of files) {
        const path = file.webkitRelativePath || file.name;
        let m;
        if ((m = COPILOT_SESSION.exec(path))) {
            // workspaceStorage\no-workspace: where VS Code 1.99 kept the chats of windows without a folder
            const noFolder = m[2].toLowerCase() === 'no-workspace';
            if (!noFolder) folder(m[1]).ids.add(m[3]);
            add(m[3], { file, folder: noFolder ? null : m[1], transferred: false });
        } else if ((m = COPILOT_META.exec(path))) {
            folder(m[1]).meta = file;
        } else if ((m = COPILOT_OBSOLETE.exec(path))) {
            folder(m[1]).obsolete = true;
        } else if ((m = COPILOT_NO_FOLDER.exec(path))) {
            add(m[1], { file, folder: null, transferred: false });
        } else if ((m = COPILOT_TRANSFERRED.exec(path))) {
            add(m[1], { file, folder: null, transferred: true });
        } else {
            other++;
        }
    }
    const list = [...sessions].map(([id, copies]) => ({ id, copies,
        newest: Math.max(...copies.map(c => c.file.lastModified ?? 0)) }))
        .sort((a, b) => a.newest - b.newest || a.id.localeCompare(b.id));
    const withChats = [...folders.values()].filter(f => f.ids.size).sort((a, b) => a.key.localeCompare(b.key))
        .map(({ key, meta, obsolete }) => ({ key, meta, obsolete }));
    return { sessions: list, folders: withChats, noFolder: list.filter(s => s.copies.every(c => !c.folder)).length,
        other };
}

/** The storage folders as the server looks at them: each one's workspace.json read (the only other file opened). */
async function copilotFolderList(folders) {
    const list = [];
    for (const f of folders) {
        let meta = null;
        if (f.meta) {
            try {
                meta = await f.meta.text();
            } catch {
                meta = null; // gone or locked: the folder is one VS Code no longer names
            }
        }
        list.push({ key: f.key, meta, modified: f.meta ? f.meta.lastModified : null, obsolete: f.obsolete });
    }
    return list;
}

/** The sessions in parts of at most {@code most} sessions and about {@code bytes} bytes (a larger session alone). */
function copilotBatches(sessions, most = COPILOT_PART_SESSIONS, bytes = COPILOT_PART_BYTES) {
    const parts = [];
    let part = [];
    let size = 0;
    for (const session of sessions) {
        const sent = session.copies.reduce((n, c) => n + c.file.size, 0);
        if (part.length && (part.length >= most || size + sent > bytes)) {
            parts.push(part);
            part = [];
            size = 0;
        }
        part.push(session);
        size += sent;
    }
    if (part.length) parts.push(part);
    return parts;
}

/**
 * One part as the server takes it: a line naming each file (and each storage folder's workspace.json, as read), then
 * the files' bytes. A large file goes as it is, so the browser streams it from disk and the page never holds it; one
 * that can't be read (VS Code may be writing it), or is in {@code gone}, is sent without its bytes ("unreadable").
 */
async function copilotPart(part, metas, gone = new Set()) {
    const folders = {};
    const files = [];
    const bytes = [];
    for (const session of part) {
        for (const copy of session.copies) {
            const entry = { folder: copy.folder, name: copy.file.name, size: copy.file.size,
                modified: copy.file.lastModified, transferred: copy.transferred };
            try {
                if (gone.has(copy.file)) {
                    entry.skip = 'unreadable';
                } else if (copy.file.size > COPILOT_PART_BYTES) {
                    await copy.file.slice(0, 1).arrayBuffer(); // readable now; the upload reads the rest
                    bytes.push(copy.file);
                } else {
                    const read = await copy.file.arrayBuffer();
                    entry.size = read.byteLength;
                    bytes.push(read);
                }
            } catch {
                entry.skip = 'unreadable';
            }
            if (copy.folder) folders[copy.folder] = metas.get(copy.folder) ?? null;
            files.push(entry);
        }
    }
    return new Blob([`${JSON.stringify({ folders, files })}\n`, ...bytes]);
}

/** The bytes of a part's large files, the ones that take long enough to say how far they have got; 0 for none. */
function copilotLargeBytes(part) {
    return part.flatMap(s => s.copies).reduce((n, c) => n + (c.file.size > COPILOT_PART_BYTES ? c.file.size : 0), 0);
}

/** The large files of a part that can't be read any more: VS Code wrote them since they were chosen. */
async function copilotChanged(part) {
    const gone = new Set();
    for (const { file } of part.flatMap(s => s.copies)) {
        if (file.size <= COPILOT_PART_BYTES) continue;
        try {
            await file.slice(-1).arrayBuffer();
        } catch {
            gone.add(file);
        }
    }
    return gone;
}

/**
 * One part sent and its answer; {@code reading(sent, total)} hears how far a large one has got, and {@code signal}
 * (Stop) aborts it while it is going. A large file VS Code wrote while it was going fails the whole upload, so the
 * part goes once more without it.
 */
async function sendCopilotPart(part, metas, reading, signal) {
    const large = copilotLargeBytes(part) > 0;
    const send = async gone => {
        const body = await copilotPart(part, metas, gone);
        return large ? api.importCopilot(body, reading, signal) : api.importCopilot(body);
    };
    try {
        return await send();
    } catch (e) {
        if (e.status !== 0 || e.aborted) throw e;
        if (signal?.aborted) throw Object.assign(e, { aborted: true });
        const gone = await copilotChanged(part);
        if (!gone.size) throw e;
        return send(gone);
    }
}

/**
 * "Reading a large session: 320 of 640 MB", then, once it is all there, that its chats are being saved, or, with Stop
 * pressed ({@code stopping}), that the import stops after them.
 */
function copilotReading(sent, total, stopping = false) {
    if (sent >= total) {
        return stopping ? 'Stopping once this session\u2019s chats are saved\u2026'
            : 'Reading a large session: saving its chats\u2026';
    }
    const mb = bytes => Math.round(bytes / (1024 * 1024)).toLocaleString('en-US');
    return `Reading a large session: ${mb(sent)} of ${mb(total)} MB`;
}

/** Passes on to {@code say} at most one new text every {@code every} milliseconds, for a screen reader. */
function copilotAnnouncer(say, now = Date.now, every = 5000) {
    let at = -Infinity;
    let last = null;
    return text => {
        if (text === last || now() - at < every) return;
        at = now();
        last = text;
        say(text);
    };
}

/** " (VS Code no longer shows 3 of them)" after a number of folders; "" when it shows them all. */
function copilotNotShown(folders, notShown) {
    if (!notShown) return '';
    if (folders === 1) return ' (VS Code no longer shows it)';
    if (notShown === folders) return ' (VS Code no longer shows any of them)';
    return ` (VS Code no longer shows ${notShown.toLocaleString('en-US')} of them)`;
}

/** "Found 1,216 chat sessions: 1,204 in 14 folders (VS Code no longer shows 3 of them) and 12 from windows …" */
function copilotFoundText(picked, plan) {
    const total = picked.sessions.length;
    if (!total) return 'No Copilot chats in this folder. Choose the folder named below.';
    const inFolders = total - picked.noFolder;
    const folders = `${plural(plan.count, 'folder')}${copilotNotShown(plan.count, plan.notShown)}`;
    if (!picked.noFolder) return `Found ${plural(total, 'chat session')} in ${folders}.`;
    if (!inFolders) return `Found ${plural(total, 'chat session')} from windows without a folder.`;
    return `Found ${plural(total, 'chat session')}: ${inFolders.toLocaleString('en-US')} in ${folders} and ${
        picked.noFolder.toLocaleString('en-US')} from windows without a folder.`;
}

/** The counts of one import from VS Code, added up over its parts. */
function copilotTotals(planned) {
    return { planned, sessions: 0, stopped: false, failure: null, chats: 0, added: 0, alreadyThere: 0, completed: 0,
        skipped: 0, inProgress: 0,
        workspaces: [], unknownFormat: 0, damaged: 0, tooLarge: 0, empty: 0, unreadable: 0, refused: 0, cutShort: 0,
        cutShortFiles: [], truncated: 0, problems: [] };
}

const COPILOT_COUNTS = ['sessions', 'chats', 'added', 'alreadyThere', 'completed', 'skipped', 'inProgress', 'unknownFormat',
    'damaged', 'tooLarge', 'empty', 'unreadable', 'cutShort', 'truncated'];

function copilotProblem(totals, problem) {
    if (totals.problems.length < 5 && !totals.problems.includes(problem)) totals.problems.push(problem);
}

function addCopilotImport(totals, r) {
    for (const key of COPILOT_COUNTS) totals[key] += r[key] ?? 0;
    for (const name of r.workspaces ?? []) {
        if (!totals.workspaces.includes(name)) totals.workspaces.push(name);
    }
    for (const file of r.cutShortFiles ?? []) {
        if (totals.cutShortFiles.length < 5) totals.cutShortFiles.push(file);
    }
    for (const problem of r.problems ?? []) copilotProblem(totals, problem);
    return totals;
}

/**
 * Whether the service turned a part down for something in it (a 4xx), so the next part may well go in. Not a 403:
 * that is the guard letting only PromptBackup's own page in, and it would turn every part down; nor PromptBackup
 * out of reach (0) or failing (5xx).
 */
function copilotTurnedDown(status) {
    return status >= 400 && status < 500 && status !== 403;
}

/** A part the service turned down (a 4xx, with its reason): its sessions aren't imported, and the others go on. */
function addCopilotRefusal(totals, part, reason) {
    totals.sessions += part.length;
    totals.refused += part.length;
    copilotProblem(totals, reason);
    return totals;
}

/** The lines under the summary: sessions VS Code was still writing, texts it had shortened, then the service's own. */
function copilotProblems(t) {
    const lines = [];
    if (t.cutShort) {
        const one = t.cutShort === 1;
        const files = t.cutShortFiles;
        const more = t.cutShort - files.length;
        const named = more > 0 ? `${files.join(', ')} and ${more.toLocaleString('en-US')} more`
            : nameList(files, files.length);
        lines.push(`${plural(t.cutShort, 'session')} ${one ? 'was' : 'were'} cut short (VS Code was still writing `
            + `${one ? 'it' : 'them'}): every complete request and answer was imported. An answer VS Code was still `
            + `writing may be saved only in part: import again once ${one ? 'it has' : 'they have'} finished to `
            + `complete it.${files.length ? ` ${one ? 'File' : 'Files'}: ${named}.` : ''}`);
    }
    if (t.truncated) lines.push(`VS Code had already shortened a long text in ${plural(t.truncated, 'chat')} (it says `
        + `\u201cvalue truncated for persistence\u201d): imported as VS Code left ${t.truncated === 1 ? 'it' : 'them'}.`);
    return [...lines, ...t.problems];
}

/**
 * "312 chats from 14 folders (VS Code no longer shows 3 of them): 280 added, 32 already there." with where they went
 * and the sessions skipped, by why; "Stopped after 20 of 1,216 sessions." first, with why when it wasn't Stop ({@code
 * failure}). {@code found}: the folders found ({@code count}, {@code notShown}) and whether any chat came from a window
 * without a folder ({@code noFolder}).
 */
function copilotSummary(t, found) {
    const n = count => count.toLocaleString('en-US');
    const sentences = [];
    if (t.stopped) sentences.push(`Stopped after ${n(t.sessions)} of ${plural(t.planned, 'session')}.`);
    if (t.failure) sentences.push(/[.!?\u2026]$/.test(t.failure) ? t.failure : `${t.failure}.`);
    if (t.chats || t.inProgress) {
        let from = '';
        if (!t.stopped && found.count) from = ` from ${plural(found.count, 'folder')}${copilotNotShown(found.count, found.notShown)}`;
        if (!t.stopped && found.noFolder) from += `${from ? ' and' : ''} from windows without a folder`;
        const counts = [`${n(t.added)} added`];
        if (t.alreadyThere) counts.push(`${n(t.alreadyThere)} already there`);
        if (t.skipped) counts.push(`${n(t.skipped)} skipped`);
        if (t.inProgress) counts.push(stillInProgress(t.inProgress));
        sentences.push(`${plural(t.chats, 'chat')}${from}: ${counts.join(', ')}.`);
        if (t.completed) sentences.push(`${plural(t.completed, 'answer')} saved only in part before `
            + `${t.completed === 1 ? 'is' : 'are'} now complete.`);
    } else {
        sentences.push('No Copilot chats were imported.');
    }
    if (t.workspaces.length) sentences.push(`Workspaces: ${nameList(t.workspaces)}.`);
    const why = [];
    if (t.unknownFormat) why.push(`${n(t.unknownFormat)} in a format PromptBackup doesn\u2019t know yet`);
    if (t.damaged) why.push(`${n(t.damaged)} damaged`);
    if (t.tooLarge) why.push(`${n(t.tooLarge)} with too much text to import`);
    if (t.empty) why.push(`${n(t.empty)} empty`);
    if (t.unreadable) why.push(`${n(t.unreadable)} that couldn\u2019t be read (VS Code may have been writing ${
        t.unreadable === 1 ? 'it' : 'them'}: import again)`);
    if (t.refused) why.push(`${n(t.refused)} that PromptBackup turned down (why is below)`);
    const skipped = t.unknownFormat + t.damaged + t.tooLarge + t.empty + t.unreadable + t.refused;
    if (skipped) sentences.push(`Skipped ${plural(skipped, 'session')}: ${why.join(', ')}.`);
    return sentences.join(' ');
}

/**
 * Backup & restore › Import from VS Code (GitHub Copilot): choose the folder; the server names each storage folder's
 * workspace; then the sessions go to it a part at a time, so a long history shows how far it got and can stop
 * between two parts.
 */
function wireCopilotImport(body) {
    const box = body.querySelector('.copilot-import');
    const input = box.querySelector('[data-copilot-folder]');
    const choose = box.querySelector('[data-choose-copilot]');
    const found = box.querySelector('.copilot-found');
    const start = box.querySelector('[data-import-copilot]');
    const progress = box.querySelector('.copilot-progress');
    const bar = progress.querySelector('progress');
    const count = progress.querySelector('.copilot-count');
    const stop = box.querySelector('[data-stop-copilot]');
    const result = box.querySelector('.copilot-result');
    const large = box.querySelector('.copilot-reading');
    const say = box.querySelector('.copilot-say');
    const folder = copilotFolder(navigator.userAgent);
    box.querySelector('.copilot-folder-path').textContent = folder;
    box.querySelector('[data-copy-copilot-folder]').addEventListener('click', () => navigator.clipboard
        .writeText(folder).then(() => toast('Folder copied'), () => toast(`Copy it by hand: ${folder}`, 'error')));

    let picked = copilotFiles([]);
    let plan = null;
    let metas = new Map();
    let stopping = false;
    let abort = new AbortController(); // Stop: aborts a large session still being sent
    let allSent = false;
    choose.addEventListener('click', () => input.click());
    input.addEventListener('change', async () => {
        picked = copilotFiles([...input.files]);
        plan = null;
        start.hidden = true;
        result.hidden = true;
        if (!picked.sessions.length) {
            found.textContent = copilotFoundText(picked, null);
            return;
        }
        found.textContent = 'Looking at the folders\u2026';
        choose.disabled = true;
        try {
            const folders = await copilotFolderList(picked.folders);
            metas = new Map(folders.map(f => [f.key, f.meta]));
            plan = await api.copilotFolders(folders);
            found.textContent = copilotFoundText(picked, plan);
            start.textContent = `Import ${plural(picked.sessions.length, 'session')}`;
            start.hidden = false;
        } catch (e) {
            found.textContent = `The folders couldn\u2019t be looked at. ${e.message}`;
        } finally {
            choose.disabled = false;
        }
    });
    stop.addEventListener('click', () => {
        stopping = true;
        stop.disabled = true;
        stop.textContent = 'Stopping\u2026';
        abort.abort();
        if (!large.hidden && allSent) large.textContent = say.textContent = copilotReading(1, 1, true);
    });
    start.addEventListener('click', async () => {
        if (!plan) return;
        const totals = copilotTotals(picked.sessions.length);
        const shown = () => {
            bar.value = totals.sessions / totals.planned;
            count.textContent = `${totals.sessions.toLocaleString('en-US')} of ${plural(totals.planned, 'session')}`;
        };
        let failure = null;
        stopping = false;
        abort = new AbortController();
        start.disabled = choose.disabled = true;
        stop.disabled = false;
        stop.textContent = 'Stop';
        progress.hidden = false;
        result.replaceChildren(); // an empty live region on the page now, so what is written into it at the end is heard
        result.hidden = false;
        progress.scrollIntoView({ block: 'nearest' });
        stop.focus(); // the Import button is out of reach while it runs: the keyboard goes on from Stop
        const announce = copilotAnnouncer(text => { say.textContent = text; });
        const reading = (sent, total) => {
            allSent = sent >= total;
            large.textContent = copilotReading(sent, total, stopping);
            large.hidden = false;
            announce(large.textContent);
        };
        for (const part of copilotBatches(picked.sessions)) {
            if (stopping) break;
            shown();
            try {
                addCopilotImport(totals, await sendCopilotPart(part, metas, reading, abort.signal));
            } catch (e) {
                if (e.aborted) break; // Stop, while it was still going: PromptBackup saves nothing of it
                if (copilotTurnedDown(e.status)) {
                    addCopilotRefusal(totals, part, e.message); // this part only: the next one may well go in
                    continue;
                }
                failure = e.message; // unreachable, failing or not letting this page in: the next parts would fail too
                break;
            } finally {
                large.hidden = true;
            }
        }
        say.textContent = ''; // the result is said next
        totals.stopped = (stopping || failure !== null) && totals.sessions < totals.planned;
        totals.failure = failure;
        const focusHere = progress.contains(document.activeElement) || document.activeElement === document.body;
        progress.hidden = true;
        result.hidden = false;
        result.textContent = copilotSummary(totals, { count: plan.count, notShown: plan.notShown,
            noFolder: picked.noFolder > 0 });
        const problems = copilotProblems(totals);
        if (problems.length) {
            const list = document.createElement('ul');
            for (const problem of problems) {
                list.append(Object.assign(document.createElement('li'), { textContent: problem }));
            }
            result.append(list);
        }
        result.scrollIntoView({ block: 'nearest' });
        start.disabled = choose.disabled = false;
        if (focusHere) start.focus({ preventScroll: true }); // Stop goes away: back on Import, unless it went elsewhere
        toast(failure ?? (totals.added ? `Added ${plural(totals.added, 'chat')} from VS Code`
            : totals.completed ? `Completed ${plural(totals.completed, 'answer')} from VS Code`
                : 'Nothing new from VS Code'), failure ? 'error' : 'info');
        if (totals.added || totals.completed) await refreshAll();
    });
}

/** Space used, in all: the chats, the notes, the files and Recently deleted. */
function spaceInAll(s) {
    return s.chats.bytes + s.notes.bytes + s.files.bytes + s.recentlyDeleted.bytes;
}

/** Space used: how many chats, notes and files there are and what each kind takes; Recently deleted when it holds any. */
function spaceTotalsHtml(s) {
    const row = (name, part, word) => `<div><dt>${name}</dt><dd>${plural(part.count, word)} · ${
        formatBytes(part.bytes)}</dd></div>`;
    return `<dl class="space-totals">
        ${row('Chats', s.chats, 'chat')}
        ${row('Notes', s.notes, 'note')}
        ${row('Images, video and audio', s.files, 'file')}
        ${s.recentlyDeleted.count ? row('Recently deleted', s.recentlyDeleted, 'chat') : ''}
        <div class="space-sum"><dt>In all</dt><dd>${formatBytes(spaceInAll(s))}</dd></div>
    </dl>`;
}

const SPACE_TYPES = { image: 'Image', video: 'Video', audio: 'Audio' };

/**
 * Where a stored file is used: the newest chats and notes that show it, each a button that opens it, how many more,
 * and whether a chat in Recently deleted shows it; when nothing does, why it is still here or that it goes.
 */
function spaceUsedInHtml(f) {
    if (!f.usedIn.length) {
        return `<span class="muted">${f.inRecentlyDeleted
            ? 'Only a chat in Recently deleted: kept while that chat can come back'
            : 'Nothing shows it any more: the nightly clean-up removes it'}</span>`;
    }
    const places = f.usedIn.map(p => {
        const note = p.kind === 'note';
        return `<li><span class="space-kind">${note ? 'Note' : 'Chat'}</span> <button type="button" class="text-btn" `
            + `data-act="space-open" data-open="${note ? 'note' : 'chat'}" data-id="${Number(p.id)}">${
                escapeHtml(p.title || 'Untitled')}</button></li>`;
    });
    if (f.usedMore > 0) places.push(`<li class="muted">and ${f.usedMore.toLocaleString('en-US')} more</li>`);
    if (f.inRecentlyDeleted) places.push('<li class="muted">and a chat in Recently deleted</li>');
    return `<ul class="space-places">${places.join('')}</ul>`;
}

/** Space used: the largest stored files, the biggest first, each with its kind, size and where it is used. */
function spaceFilesHtml(files) {
    if (!files.length) return '<p class="muted small">No images, video or audio stored yet.</p>';
    const rows = files.map(f => {
        const type = SPACE_TYPES[String(f.contentType ?? '').split('/')[0]] ?? 'File';
        return `<tr><th scope="row">${escapeHtml(f.filename || 'Unnamed file')} <span class="space-type">${type}</span>`
            + `</th><td class="space-size">${formatBytes(f.size)}</td><td>${spaceUsedInHtml(f)}</td></tr>`;
    }).join('');
    return '<table class="space-table"><caption class="sr-only">The largest files, the biggest first</caption>'
        + '<thead><tr><th scope="col">File</th><th scope="col">Size</th><th scope="col">Used in</th></tr></thead>'
        + `<tbody>${rows}</tbody></table>`;
}

/** Space used, in the Backup dialog: added up when the dialog opens. It only reads. */
async function showSpaceUsed(box) {
    let space;
    try {
        space = await api.space();
    } catch (e) {
        box.innerHTML = `<p class="muted small">${escapeHtml(`Space used couldn't be added up: ${e.message}`)}</p>`;
        box.removeAttribute('aria-busy');
        return;
    }
    box.innerHTML = `${spaceTotalsHtml(space)}<p class="space-sub">Largest files</p>${spaceFilesHtml(space.largest)}`;
    box.removeAttribute('aria-busy');
}

// ---------------------------------------------------------------- Backup & restore › Also keep a copy in…

/** Days without a copy, while a backup waits for one, after which the line starts by saying so. */
const COPY_OVERDUE_DAYS = 7;
const ALLOW_COPIES = 'open PromptBackup - Allow backup copies from the Start menu';
/** Asked before a backup in the folder of the copies that this PC didn't make is restored (BackupCopies.NOT_MADE_HERE). */
const COPY_NOT_MADE_HERE = 'This backup wasn\u2019t made by this PC: restore it only if you know where it came from, '
    + 'such as your previous PC, or this PC before Windows was reinstalled.';
/** How often the line is asked again while a copy is being made, as long as the dialog is open. */
const COPYING_RECHECK_MS = 3000;

/**
 * The line in Backup & restore › Also keep a copy in…, from GET /api/backup/copies: where the copies go and when the
 * last one was made and checked (read back: same size and SHA-256), or that one is being made, or why the newest
 * backup waits for its copy and what to do about it (unplugged: the drive isn't there; missing: the drive is, the
 * folder isn't; denied: PromptBackup may not see or write to it; failed: the reason, and when it's tried again).
 * Whenever a backup waits for its copy and none was made for 7 days, it starts by saying so. A folder chosen while a
 * copy was being made is used once it ends (next), and one that couldn't be used then says why (refused).
 * { state: none, ok, waiting or overdue; text }.
 */
function copiesLine(c, now = Date.now()) {
    const line = copiesLineNow(c, now);
    const ended = () => /[.\u2026]$/.test(line.text) ? line.text : `${line.text}.`;
    if (c?.folder && c.next) {
        line.text = ended() + (c.next.folder === c.folder ? ' Once this copy ends, your change is saved.'
            : ` Once this copy ends, the copies go to ${c.next.folder}.`);
    }
    if (c?.refused) {
        line.text = `${ended()} ${c.refused.folder} wasn\u2019t saved. ${c.refused.reason.replace(/\.$/, '')}.`;
        if (line.state !== 'overdue') line.state = 'waiting';
    }
    return line;
}

function copiesLineNow(c, now) {
    if (!c?.folder && c?.next) return { state: 'ok', text: `Copies: checking ${c.next.folder}\u2026` };
    if (!c?.folder) return { state: 'none', text: 'No second copy yet: your backups are only on this PC\u2019s disk.' };
    const last = c.lastCopyAt ? formatDate(c.lastCopyAt) : null; // as the list of backups there shows it
    let text;
    if (c.copying) {
        text = `Copies: ${c.folder}, copying the newest backup now\u2026`;
    } else if (c.problem === 'unplugged') {
        // a network drive a person mapped can't be seen by the service either: it looks unplugged
        text = `Copies: ${c.folder} isn\u2019t there. Is the drive plugged in?`
            + (c.windows ? ' (Network drives can\u2019t be used.)' : '')
            + (c.waiting ? ' The newest backup waits and is copied when it\u2019s back.' : '');
    } else if (c.problem === 'missing') {
        text = `Copies: ${c.folder} isn\u2019t there, though its drive is. Make the folder, or choose another one`
            + (c.waiting ? '; the newest backup waits until then.' : '.');
    } else if (c.problem === 'unusable') {
        // a network folder, Google Drive's own drive, the backups folder: the reason says what to choose instead
        text = `Copies: ${c.folder} can\u2019t be used. ${(c.problemDetail || 'Choose another folder').replace(/\.$/, '')}.`;
    } else if (c.problem === 'denied') {
        text = `Copies: PromptBackup may not see or write to ${c.folder} yet. ` + (c.windows
            ? `If the folder isn\u2019t there, make it first. Then, to allow it once, ${ALLOW_COPIES}: Windows asks `
                + 'for your permission, then PromptBackup may write to this folder only.'
            : 'Give the account PromptBackup runs as permission to write to this folder.')
            + (c.waiting ? ' The newest backup waits until then.' : '');
    } else if (c.problem) {
        text = `Copies: the last copy to ${c.folder} didn\u2019t work (${(c.problemDetail || 'no reason given')
            .replace(/\.$/, '')}). It\u2019s tried again ${c.nextTryAt ? `at ${formatDate(c.nextTryAt)}` : 'in a few minutes'}.`;
    } else if (!c.waiting) {
        return { state: 'ok', text: last ? `Copies: ${c.folder}. Last copy: ${last}, checked.`
            : `Copies: ${c.folder}. The first one is made after the next backup.` };
    } else {
        text = `Copies: ${c.folder}. The newest backup is copied in a few minutes.`;
    }
    if (last) text += ` Last copy: ${last}, checked.`;
    const days = Math.floor((now - Date.parse(c.lastCopyAt ?? c.chosenAt)) / 86_400_000);
    if (c.waiting && days >= COPY_OVERDUE_DAYS) {
        return { state: 'overdue', text: `No copy for ${plural(days, 'day')}, so your newest backups are only on this `
            + `PC\u2019s disk. ${text}` };
    }
    return { state: c.problem ? 'waiting' : 'ok', text };
}

/** The toast after Back up now: its size, and whether its copy was made and checked (POST /api/backup/run). */
function backupWrittenText(file) {
    const written = `Backup written (${formatBytes(file.size)})`;
    const c = file.copies;
    if (!c?.folder) return written;
    if (c.copying) return `${written}. Its copy to ${c.folder} is still being made: see Also keep a copy in\u2026`;
    return !c.problem && !c.waiting ? `${written} and copied to ${c.folder}, checked`
        : `${written}. Its copy waits: see Also keep a copy in\u2026`;
}

/**
 * Backup & restore › Also keep a copy in…: the line, the folder (Keep copies here; then Save, Try again now and Stop
 * copying), "Keep only the newest N copies" (off unless ticked) and the backups in that folder to restore from.
 * What the person types stays: the folder, the tick box and the number are filled when the dialog opens and after Save
 * or Stop only. While a copy is being made the line and its buttons are asked for again every few seconds (an answer
 * to an earlier question is dropped); the backups there are listed again only when the copy ends or the folder
 * changes, so the focus stays where it is. `use` (tests): the calls to the server, the timer and the list.
 */
/**
 * What the person typed in "Also keep a copy in…" and hasn't saved yet ({ folder, prune, count }), null when the fields
 * show what is saved: Back up now draws the dialog again once its backup is written, and this is put back in.
 */
function copiesTyped(root) {
    const folder = root.querySelector('[data-copies-folder]');
    if (!folder?.dataset.edited) return null;
    return { folder: folder.value, prune: root.querySelector('[data-copies-prune]').checked,
        count: root.querySelector('[data-copies-count]').value };
}

async function wireBackupCopies(body, use = {}) {
    const ask = use.copies ?? api.backupCopies;
    const choose = use.choose ?? api.chooseBackupCopies;
    const sync = use.sync ?? api.syncBackupCopies;
    const stopCopies = use.stop ?? api.stopBackupCopies;
    const later = use.later ?? setTimeout;
    const confirm = use.confirm ?? confirmDialog;
    const cancel = use.cancel ?? clearTimeout;
    const status = body.querySelector('.copies-status');
    const folder = body.querySelector('[data-copies-folder]');
    const save = body.querySelector('[data-copies-save]');
    const again = body.querySelector('[data-copies-sync]');
    const stop = body.querySelector('[data-copies-stop]');
    const prune = body.querySelector('[data-copies-prune]');
    const count = body.querySelector('[data-copies-count]');
    const list = use.list ?? copyFilesList(body.querySelector('.copies-files'));
    let recheck = null;
    let asked = 0; // each question to the server; only the answer to the latest one is shown
    let listed = null; // what the list shows: the folder, the last copy and the last try's problem
    let wasCopying = false;
    let inUse = null; // the folder the copies go to, as the line last said
    const fill = copies => { // the copies' settings, or the folder chosen next
        folder.value = copies.folder ?? '';
        prune.checked = copies.keepNewest != null;
        if (copies.keepNewest != null) count.value = copies.keepNewest;
        count.disabled = !prune.checked;
        delete folder.dataset.edited;
    };
    const edited = () => { folder.dataset.edited = '1'; };
    const show = copies => {
        inUse = copies.folder ?? null;
        const line = copiesLine(copies);
        status.textContent = line.text;
        status.dataset.state = line.state;
        save.textContent = copies.folder ? 'Save' : 'Keep copies here';
        again.hidden = !copies.folder || copies.copying || (!copies.problem && !copies.waiting);
        stop.hidden = !copies.folder;
        const shown = JSON.stringify([copies.folder ?? null, copies.lastCopyAt ?? null, copies.problem ?? null]);
        if (shown !== listed || (wasCopying && !copies.copying)) {
            listed = shown;
            list(copies.folder);
        }
        wasCopying = Boolean(copies.copying);
        // while a copy is being made, the line is asked again until it's done (as long as the dialog is open)
        cancel(recheck);
        if (copies.copying) {
            recheck = later(() => {
                if (status.isConnected) answer(ask).catch(() => {});
            }, COPYING_RECHECK_MS);
        }
    };
    // the answer to a question, shown (and the fields filled) unless a later question was asked meanwhile
    const answer = async (call, refill = false) => {
        const mine = ++asked;
        const copies = await call();
        if (mine !== asked) return;
        if (refill) fill(copies.next ?? copies); // a folder that comes next stays in the field
        show(copies);
    };
    const act = async (button, call, refill) => {
        button.disabled = true;
        try {
            await answer(call, refill); // the line is a live region (role=status): it says what happened, no toast
        } catch (e) {
            toast(e.message, 'error');
        } finally {
            button.disabled = false;
            // a disabled button lets go of the focus: back to it, or, once it's hidden (the copy worked), to the line
            (button.hidden ? status : button).focus();
        }
    };
    prune.addEventListener('change', () => {
        edited();
        count.disabled = !prune.checked;
        if (prune.checked) count.focus();
    });
    folder.addEventListener('input', edited);
    count.addEventListener('input', edited);
    save.addEventListener('click', () => act(save, () => choose(folder.value,
        prune.checked ? Number(count.value) : null), true));
    folder.addEventListener('keydown', event => {
        if (event.key !== 'Enter') return;
        event.preventDefault();
        save.click();
    });
    again.addEventListener('click', () => act(again, sync));
    stop.addEventListener('click', async () => {
        const stopping = inUse; // not what may be typed in the field meanwhile
        if (!await confirm(`Stop copying backups to ${stopping}? The copies already there stay.`,
            'Stop copying', 'btn btn-primary')) return;
        try {
            await stopCopies();
            await answer(ask, true);
            // the line (a live region) says it once: later, as when the dialog opens again, it says there is no copy
            if (!inUse) status.textContent = `Not copying any more. The copies already in ${stopping} stay there.`;
            folder.focus();
        } catch (e) {
            toast(e.message, 'error');
        }
    });
    try {
        await answer(ask, true);
    } catch (e) {
        status.textContent = `Copies: couldn\u2019t be checked. ${e.message}`;
    }
    if (use.typed && asked === 1) { // typed before the dialog was drawn again, still to be saved
        folder.value = use.typed.folder;
        prune.checked = use.typed.prune;
        count.value = use.typed.count;
        count.disabled = !prune.checked;
        edited();
    }
    // the folder box was filled again, which puts the caret at its end: back where it was, if the keyboard is still there
    if (use.caret && (folder.ownerDocument?.activeElement ?? folder) === folder) putCaret(folder, use.caret);
}

/**
 * The list of the backups in the folder of the copies (a new PC or a fresh install starts here): show(folder) lists
 * them. One request at a time: asked again while one is under way, it asks once more when that answer is in, and an
 * answer meant for an earlier folder is dropped. The list is replaced only once the answer is in. `load` and `draw`:
 * tests.
 */
function copyFilesList(box, load = api.backupCopyFiles, draw = drawCopyFiles) {
    let wanted = 0; // each folder asked for; an answer to an earlier one is dropped
    let busy = false;
    let folderNow = null;
    const show = async folder => {
        folderNow = folder ?? null;
        const ticket = ++wanted;
        if (!folder) {
            box.hidden = true;
            box.replaceChildren();
            return;
        }
        if (busy) return; // asked again once the answer under way is in
        busy = true;
        let listing = null;
        let error = null;
        try {
            listing = await load();
        } catch (e) {
            error = e;
        } finally {
            busy = false;
        }
        if (ticket !== wanted) return folderNow ? show(folderNow) : undefined;
        draw(box, listing, error);
    };
    return show;
}

/** The backups in the folder of the copies, newest first, each to restore; the focus stays on its Restore button. */
function drawCopyFiles(box, listing, error) {
    const focused = box.contains(document.activeElement) ? document.activeElement.dataset.copy : null;
    box.hidden = false;
    box.replaceChildren();
    const say = text => box.append(Object.assign(document.createElement('p'), { className: 'muted small', textContent: text }));
    if (error) return say(`The backups there couldn\u2019t be listed: ${error.message}`);
    const heading = `Backups in ${listing.folder}`;
    if (listing.problem || !listing.files.length) {
        box.append(Object.assign(document.createElement('p'), { className: 'copies-sub', textContent: heading }));
        return say(listing.problem ? 'They are listed here once PromptBackup can reach the folder (see above).'
            : 'No backups in this folder yet.');
    }
    const table = document.createElement('table');
    table.className = 'backup-table copies-table';
    table.innerHTML = '<caption class="copies-sub"></caption><thead><tr><th>Created</th><th>Size</th><th>Made by</th>'
        + '<th><span class="sr-only">Actions</span></th></tr></thead><tbody></tbody>';
    table.caption.textContent = heading;
    for (const f of listing.files) {
        const row = table.tBodies[0].insertRow();
        row.insertCell().textContent = formatDate(f.createdAt);
        row.insertCell().textContent = formatBytes(f.size);
        row.insertCell().textContent = f.madeHere ? 'This PC' : 'Another PC or an earlier install';
        const actions = row.insertCell();
        actions.className = 'actions';
        const restore = button('Restore', 'text-btn', async () => {
            const question = `Restore the backup from ${formatDate(f.createdAt)} in ${listing.folder}? It merges `
                + 'into the current data; nothing is deleted.';
            if (!await (f.madeHere ? confirmDialog(question, 'Restore')
                : confirmDialog(`${COPY_NOT_MADE_HERE} ${question}`, 'Restore', 'btn btn-danger', true))) return;
            try {
                const result = await restoreCopy(f.name, !f.madeHere, question);
                if (!result) return;
                toast(`Restored: ${importSummary(result)}`);
                closeModal();
                await Promise.all([refreshAll(), loadTemplates()]);
            } catch (e) {
                toast(e.message, 'error');
            }
        });
        restore.title = `Restore ${f.name}`;
        restore.dataset.copy = f.name;
        actions.append(restore);
    }
    box.append(table);
    if (focused) [...box.querySelectorAll('button[data-copy]')].find(b => b.dataset.copy === focused)?.focus();
}

/**
 * Restores a backup from the folder of the copies. One listed as made by this PC that no longer matches what this PC
 * wrote down (changed, or replaced since) is refused (409): the person is asked as for any other file there, and it's
 * restored only when they confirm. Null when they don't.
 */
async function restoreCopy(name, fromElsewhere, question) {
    try {
        return await api.restoreBackupCopy(name, fromElsewhere);
    } catch (e) {
        if (fromElsewhere || e.status !== 409) throw e;
        if (!await confirmDialog(`${COPY_NOT_MADE_HERE} ${question}`, 'Restore', 'btn btn-danger', true)) return null;
        return api.restoreBackupCopy(name, true);
    }
}

/** Why the last backup failed, as Backup & restore says it until a backup is written again. */
function backupFailedText(failure) {
    return `The backup on ${formatDate(failure.at)} failed. ${failure.detail}`;
}

/** The line under "Sync to cloud". */
function syncText(state) {
    // another cloud than PromptBackup's is named whether sync is on or off
    const where = otherCloud(state) ? ` Cloud address: ${otherCloud(state)}.` : '';
    // why it stopped (signed out, not revoked) is said while it is off too
    const error = state.lastError ? ` ${state.lastError}` : '';
    if (!state.enabled) return `Sync is off. Nothing leaves this PC.${where}${error}`;
    const waiting = state.pending ? `${plural(state.pending, 'change')} waiting` : 'Everything is in the cloud';
    const last = state.lastSyncedAt ? `last synced ${agoText(Date.now() - new Date(state.lastSyncedAt))}`
        : 'not synced yet';
    return `${waiting}; ${last}.${where}${error}`;
}

/** The warning under "Sync to cloud" while the cloud account's last Pro payment failed; '' when it didn't. */
function paymentFailedHtml(state) {
    if (!state.fixPaymentUrl) return '';
    return `Your last Pro payment failed. <a href="${escapeHtml(state.fixPaymentUrl)}" target="_blank"
        rel="noopener noreferrer">Fix the payment on your account page</a>.`;
}

/** The cloud's host when it isn't PromptBackup's own, else ''. */
function otherCloud(state) {
    const host = state.url ? new URL(state.url).host : '';
    return host === 'app.promptbackups.com' ? '' : host;
}

/** What to ask before the first upload to the account signed in to; '' when there is nothing to ask. */
function syncAskText(state) {
    if (state.enabled || (!state.email && !state.removalUnfinished)) return '';
    const on = otherCloud(state) ? ` on ${otherCloud(state)}` : '';
    const who = state.email ? `Signed in as ${state.email}${on}. ` : '';
    // never the upload question over a removal that did not finish: it would send again what was to be removed
    if (state.removalUnfinished) {
        return `${who}The cloud copy is not fully removed yet. Choose Remove the cloud copy to finish.`;
    }
    const before = state.syncedEmail && state.syncedEmail.toLowerCase() !== state.email.toLowerCase()
        ? `This computer synced to ${state.syncedEmail} before; that copy stays there. ` : '';
    return `${who}${before}Upload ${plural(state.chats, 'chat')} and `
        + `${plural(state.notes, 'note')} to this account, and keep them up to date?`;
}

/** Signed in with an account: Sign in has nothing left to offer. A pasted token has none, and a sign-in replaces it. */
const signedInToCloud = state => Boolean(state.hasToken && state.email);

/** The sidebar's Sign in to sync, once offerSignIn has it. */
let sidebarSignIn = null;

/** Shows the sidebar's Sign in while signed out. The cloud edition has no /api/sync, so there it stays hidden. */
async function offerSignIn(entry, calls = api) {
    sidebarSignIn = entry;
    try {
        entry.hidden = signedInToCloud(await calls.syncStatus());
    } catch {
        entry.hidden = true;
    }
}

/**
 * Sign in from the sidebar. The cloud sends the browser back to localhost, so from a network address it would not arrive.
 * `calls`, `go` and `say` (tests): the server, leaving the page, and the message.
 */
async function signInFromSidebar(host, calls = api, go = url => location.assign(url), say = toast) {
    if (host !== 'localhost' && host !== '127.0.0.1') {
        return say('Sign-in works only when PromptBackup is opened as localhost, not from a network address.', 'error');
    }
    try {
        go((await calls.syncSignIn()).url);
    } catch (e) {
        say(e.message, 'error');
    }
}

/**
 * Fills and wires the Sync to cloud part of Backup & restore. `calls` (tests): the calls to the server. `signedInNow`:
 * the browser is just back from signing in. `sure` (tests): asks before something that is hard to take back.
 */
async function showSync(box, calls = api, signedInNow = false, sure = confirmDialog) {
    const status = box.querySelector('.sync-status');
    const [signIn, on, now, off, out, remove] = ['signin', 'on', 'now', 'off', 'signout', 'remove']
        .map(n => box.querySelector(`[data-sync-${n}]`));
    const ask = box.querySelector('[data-sync-ask]');
    let account = 'your cloud account';

    const show = state => {
        account = state.email || 'your cloud account';
        status.textContent = syncText(state)
            + (state.enabled && state.email ? ` Signed in as ${state.email}.` : '');
        const payment = box.querySelector('[data-sync-payment]');
        payment.innerHTML = paymentFailedHtml(state);
        payment.hidden = !state.fixPaymentUrl;
        ask.textContent = syncAskText(state);
        ask.hidden = !ask.textContent;
        signIn.hidden = signedInToCloud(state);
        if (sidebarSignIn) sidebarSignIn.hidden = signIn.hidden;
        on.hidden = state.enabled || !state.hasToken;
        // "again" only where this computer's chats went to this account before
        const sent = state.email ? state.syncedEmail?.toLowerCase() === state.email.toLowerCase() : state.lastSyncedAt;
        const again = sent ? ' again' : '';
        // over a removal that did not finish it is a choice of its own: it does not stand out, and asks first
        on.className = state.removalUnfinished ? 'text-btn' : 'btn btn-outline';
        on.textContent = state.removalUnfinished ? `Turn sync on${again}\u2026`
            : state.email ? 'Upload and turn on sync' : 'Turn on sync';
        on.onclick = async () => {
            if (state.removalUnfinished) {
                if (!await sure(`The cloud copy is not fully removed. Turning sync on${again} uploads `
                    + `${plural(state.chats, 'chat')} and ${plural(state.notes, 'note')} to `
                    + `${state.email || 'your cloud account'}${again}, and keeps them up to date.`,
                'Turn on and upload', 'btn btn-primary', true)) return;
                ask.hidden = true;
            }
            const uploading = run('Syncing\u2026', state.email ? () => calls.syncConfirm(state.email) : async () => {
                await calls.syncSave({ enabled: true });
                return calls.syncNow();
            });
            // the first upload can be long: it can be turned off while it runs, and can't be started twice
            on.hidden = true;
            off.hidden = false;
            status.focus();
            return uploading;
        };
        now.hidden = off.hidden = !state.enabled;
        out.hidden = !state.hasToken;
        // whatever any computer sent there can be removed from here, one that never synced too
        remove.hidden = !state.hasToken;
    };
    // an upload can take minutes, and Turn off or Sign out answer before it: only what was pressed last is shown
    let latest = 0;
    const run = async (working, call, pressed) => {
        const mine = ++latest;
        status.textContent = working;
        let state;
        let refused = null;
        try {
            state = await call();
        } catch (e) {
            // the page may be out of date (another tab signed in): show what is so now, then why it was refused
            refused = e.message;
            state = await calls.syncStatus().catch(() => null);
        }
        if (mine !== latest) return;
        if (state) show(state);
        if (refused !== null) status.textContent = refused;
        // a button that went away takes the focus with it: to the line, which says what happened
        if (pressed?.hidden) status.focus();
    };
    signIn.addEventListener('click', async () => {
        status.textContent = 'Opening your cloud account\u2026';
        try {
            location.assign((await calls.syncSignIn()).url);
        } catch (e) {
            status.textContent = e.message;
        }
    });
    now.addEventListener('click', () => run('Syncing\u2026', calls.syncNow, now));
    off.addEventListener('click', () => run('Turning off\u2026', () => calls.syncSave({ enabled: false }), off));
    out.addEventListener('click', () => run('Signing out\u2026', calls.syncSignOut, out));
    remove.addEventListener('click', async () => {
        if (!await sure(`Remove from ${account} everything sync sent there, from this PC and from your other `
            + 'computers? That includes chats and notes you changed in the cloud since. All your computers are then '
            + 'signed out of the cloud, and what is on them stays. Chats wait in the cloud\u2019s Recently deleted for '
            + '30 days and count toward a free plan until you empty it there. Notes are deleted for good. If you lost a '
            + 'computer, the cloud may hold the only copy of its chats and notes: choose Download everything on your '
            + 'cloud account page first.', 'Remove', 'btn btn-danger', true)) return;
        await run('Removing\u2026', calls.syncRemoveCopy, remove);
    });
    await run('Checking\u2026', calls.syncStatus);
    // the question is what comes next after a sign-in, so the keyboard goes there
    if (signedInNow && !ask.hidden) ask.focus();
}

/** Back from signing in to the cloud: open Backup & restore on it, and take the note out of the address. */
function afterSignIn() {
    const params = new URLSearchParams(location.search);
    const result = params.get('signin');
    if (!result) return;
    params.delete('signin');
    history.replaceState(history.state, '', location.pathname + (params.size ? `?${params}` : ''));
    if (result !== 'done') toast('The sign-in was not finished. Choose Sign in to try again.', 'error');
    openBackupDialog(null, null, result === 'done')
        .then(() => document.getElementById('sync-label')?.scrollIntoView());
}

/**
 * Backup & restore. `typed`: what was typed in "Also keep a copy in…" and not saved yet; `keyboard`: where the keyboard
 * was when Back up now drew the dialog again ({ caret } in the folder box, else on Back up now), so it stays there.
 * `signedInNow`: the browser is just back from signing in to the cloud.
 */
async function openBackupDialog(typed = null, keyboard = null, signedInNow = false) {
    let info;
    try {
        info = await api.backupFiles();
    } catch (e) {
        return toast(e.message, 'error');
    }
    const body = fragment(`
        <p class="backup-meta">Automatic backups run <b></b>. They are kept until you delete them; nothing is deleted
            automatically.<br>Folder: <code class="backup-dir"></code></p>
        <p class="backup-failed" role="alert" hidden></p>
        <div class="section-label">Backups</div>
        <div class="backup-files"></div>
        <p class="muted small backup-total" hidden></p>
        <div class="section-label" id="copies-label">Also keep a copy in\u2026</div>
        <div class="copies" role="group" aria-labelledby="copies-label">
            <p class="copies-status" role="status" data-state="none" tabindex="-1">Checking\u2026</p>
            <div class="file-row">
                <input type="text" class="form-field copies-folder" data-copies-folder spellcheck="false"
                    autocomplete="off" placeholder="E:\\PromptBackup" aria-label="Folder for a second copy of each backup">
                <button type="button" class="btn btn-outline" data-copies-save>Keep copies here</button>
                <button type="button" class="btn btn-outline" data-copies-sync hidden>Try again now</button>
                <button type="button" class="text-btn" data-copies-stop hidden>Stop copying</button>
            </div>
            <div class="copies-keep">
                <label><input type="checkbox" data-copies-prune> Keep only the newest</label>
                <input type="number" class="form-field copies-count" data-copies-count min="1" max="1000" step="1"
                    value="10" aria-label="How many copies to keep there" disabled>
                <span>copies there</span>
            </div>
            <div class="note-box copies-note">
                <p>After each backup, PromptBackup copies it to this folder, reads the copy back and checks that it
                    matches. Choose a folder on another drive, a USB drive, or a folder that OneDrive or Google Drive
                    syncs, so a failed or stolen disk, or a fresh install of Windows, can\u2019t take your chats and
                    every backup at once. For Google Drive, use a folder inside My Drive with Google Drive set to
                    Mirror files. If the drive isn\u2019t plugged in, the copy waits and is made when it\u2019s
                    back. Nothing there is deleted unless you keep only the newest copies: then, after each new copy,
                    only older copies this PC made are deleted. Other PCs\u2019 backups and every other file there are
                    never touched.</p>
                <p>About synced folders: if OneDrive, Google Drive or a similar app syncs the folder, that app uploads
                    each copy to its cloud. A backup holds every chat and note word for word, so choose a synced folder
                    only if you\u2019re happy for your chats to be kept there. PromptBackup itself only writes the
                    file to the folder.</p>
            </div>
            <div class="copies-files" hidden></div>
        </div>
        <div class="section-label" id="sync-label">Sync to cloud</div>
        <div class="sync copies" role="group" aria-labelledby="sync-label">
            <p class="sync-status" role="status" tabindex="-1">Checking\u2026</p>
            <p class="backup-failed" role="alert" data-sync-payment hidden></p>
            <p data-sync-ask tabindex="-1" hidden></p>
            <div class="file-row">
                <button type="button" class="btn btn-outline" data-sync-signin hidden>Sign in</button>
                <button type="button" class="btn btn-outline" data-sync-on hidden>Turn on sync</button>
                <button type="button" class="btn btn-outline" data-sync-now hidden>Sync now</button>
                <button type="button" class="text-btn" data-sync-off hidden>Turn off</button>
                <button type="button" class="text-btn" data-sync-signout hidden>Sign out</button>
                <button type="button" class="text-btn" data-sync-remove hidden>Remove the cloud copy</button>
            </div>
            <div class="note-box">
                <p>Off until you sign in and confirm. Then your chats and notes are sent to your cloud account every few
                    minutes: new ones, edits and deletions. The keys and passwords PromptBackup recognises are blanked
                    before sending; the check can miss some. Anything hidden from AI tools stays here. Changes made in
                    the cloud don\u2019t come back to this PC, and attachments, stars and highlights are not sent
                    yet.</p>
            </div>
        </div>
        <div class="section-label" id="space-label">Space used</div>
        <div class="space-used" role="region" aria-labelledby="space-label" aria-busy="true">
            <p class="muted small">Adding up what your chats, notes and files take\u2026</p>
        </div>
        <p class="muted small space-note">Nothing is deleted from here. A file is removed overnight once no chat, no
            note and no chat in Recently deleted shows it. Sizes are what is stored; the database adds its search
            indexes on top.</p>
        <div class="section-label">Restore from a file</div>
        <div class="file-row">
            <input type="file" accept=".gz,.json,application/gzip,application/json" class="form-field" aria-label="Export file">
            <button type="button" class="btn btn-outline" data-import>Import</button>
        </div>
        <p class="note-box">Restoring merges into what is already here: workspaces and notebooks are matched by name,
            prompts and notes that already exist are skipped, and nothing is deleted or overwritten.</p>
        <div class="section-label">Import from ChatGPT or Claude</div>
        <div class="file-row">
            <input type="file" accept=".zip,.json,application/zip,application/json" class="form-field" data-chats-file
                multiple aria-label="ChatGPT or Claude history download" aria-describedby="chats-hint">
            <input type="text" class="form-field chats-workspace" list="workspace-names" data-chats-workspace
                placeholder="Workspace (optional)" aria-label="Workspace for the imported chats">
            <button type="button" class="btn btn-outline" data-import-chats>Import</button>
        </div>
        <p class="note-box" id="chats-hint">First download your history: in ChatGPT, Settings → Data controls → Export data; in Claude,
            Settings → Privacy → Export data. Choose the .zip you receive, unchanged; if
            ChatGPT sent it in parts, choose all of them at once, and the .zip from OpenAI's Privacy Portal can be chosen as it is. Each of your messages and the
            answer after it becomes a saved prompt with its original date, in the workspace ChatGPT or Claude unless
            you name another. The pictures and voice clips in a ChatGPT download are kept with their chats; other
            files are listed by name, without their contents. Chats imported before are skipped: they only get the
            pictures they were missing.</p>
        <p class="chats-result" role="status" hidden></p>
        <div class="section-label" id="keeping-label">Claude Code sessions</div>
        <div class="keeping-row" role="group" aria-labelledby="keeping-label">
            <p class="keeping-status" role="status">Checking\u2026</p>
            <button type="button" class="btn btn-outline btn-sm" data-keeping-toggle hidden></button>
        </div>
        <div class="section-label">Import from Claude Code</div>
        <div class="file-row">
            <input type="file" name="claude-code-folder" webkitdirectory multiple hidden tabindex="-1" data-code-folder>
            <button type="button" class="btn btn-outline" data-choose-code>Keep the sessions still on this PC\u2026</button>
            <span class="code-found" role="status"></span>
            <button type="button" class="btn btn-outline" data-import-code hidden>Import</button>
        </div>
        <div class="code-progress" hidden>
            <progress max="1" value="0" aria-label="Claude Code sessions imported"></progress>
            <span class="code-count" aria-hidden="true"></span>
            <button type="button" class="text-btn" data-stop-code>Stop</button>
        </div>
        <p class="chats-result code-result" role="status" hidden></p>
        <div class="note-box code-note">
            <p>Claude Code deletes its sessions after 30 days, unless you change its <code>cleanupPeriodDays</code>
                setting. Import them to keep them here: each message you typed and Claude's reply become a chat with its
                original date, in a workspace named after the project folder. Tool calls and file contents stay out,
                and importing again adds only what is new. Once Claude Code is connected to PromptBackup, each
                session is also kept by itself when it ends (see above).</p>
            <p>Folder: <code class="code-folder"></code>
                <button type="button" class="text-btn" data-copy-code-folder
                    aria-label="Copy the Claude Code folder path">Copy</button><br>
                Paste it into the folder box of the window that opens. Your browser asks before this page may read the
                folder; nothing leaves this PC unless you turn on Sync to cloud.</p>
        </div>
        <div class="copilot-import">
            <div class="section-label">Import from VS Code (GitHub Copilot)</div>
            <div class="file-row">
                <input type="file" name="copilot-folder" webkitdirectory multiple hidden tabindex="-1" data-copilot-folder>
                <button type="button" class="btn btn-outline" data-choose-copilot>Keep the Copilot chats still on this PC\u2026</button>
                <span class="code-found copilot-found" role="status"></span>
                <button type="button" class="btn btn-outline" data-import-copilot hidden>Import</button>
            </div>
            <div class="code-progress copilot-progress" hidden>
                <progress max="1" value="0" aria-label="Copilot chat sessions imported"></progress>
                <span class="code-count copilot-count" aria-hidden="true"></span>
                <button type="button" class="text-btn" data-stop-copilot>Stop</button>
            </div>
            <p class="code-count copilot-reading" aria-hidden="true" hidden></p>
            <span class="sr-only copilot-say" role="status"></span>
            <p class="chats-result copilot-result" role="status" hidden></p>
            <div class="note-box code-note">
                <p>VS Code lists only your latest Copilot chats, and none from a folder you renamed, moved or cloned
                    again, yet it keeps their files. Import them to keep them here: each request and Copilot's answer
                    become a chat with its original date and model, in a workspace named after the project folder
                    (chats from windows without a folder go to GitHub Copilot (no folder)). Tool calls and file
                    contents stay out, chats Copilot already saved through PromptBackup aren't added twice, and
                    importing again adds only what is new.</p>
                <p>Folder: <code class="copilot-folder-path"></code>
                    <button type="button" class="text-btn" data-copy-copilot-folder
                        aria-label="Copy the VS Code folder path">Copy</button>
                    (for VS Code Insiders, <code>Code - Insiders</code> in place of <code>Code</code>)</p>
                <p>In the window that opens, paste it into the address box at the top and press Enter. Then click
                    Upload with no subfolder selected (a selected subfolder would be picked instead). Stay on this tab
                    while the browser lists the files; with many VS Code folders this can take a minute. When it asks
                    to upload the files to this site, click Upload (Enter cancels): they go only to PromptBackup on
                    this PC, and nothing leaves it unless you turn on Sync to cloud. Only the chat files and each folder's workspace.json are read.</p>
                <p>If your browser won't open that folder, copy its <code>workspaceStorage</code> folder, and the
                    <code>emptyWindowChatSessions</code> folder inside <code>globalStorage</code>, into a new folder in
                    Documents and choose that one.</p>
            </div>
        </div>`);
    body.querySelector('.backup-meta b').textContent = describeSchedule(info.schedule);
    body.querySelector('.backup-dir').textContent = info.directory;
    const failed = body.querySelector('.backup-failed');
    if (info.failure) {
        failed.textContent = backupFailedText(info.failure);
        failed.hidden = false;
    }
    showSync(body.querySelector('.sync'), api, signedInNow);
    const space = body.querySelector('.space-used');
    space.addEventListener('click', event => {
        const open = event.target.closest('[data-act="space-open"]');
        if (!open) return;
        const id = Number(open.dataset.id);
        if (open.dataset.open === 'note') openNote(id);
        else openPrompt(id);
    });
    showSpaceUsed(space);

    const list = body.querySelector('.backup-files');
    if (!info.files.length) {
        list.innerHTML = '<p class="muted small">No backups yet. <b>Back up now</b> writes the first one.</p>';
    } else {
        const table = document.createElement('table');
        table.className = 'backup-table';
        table.innerHTML = '<thead><tr><th>Created</th><th>Size</th><th><span class="sr-only">Actions</span></th></tr></thead><tbody></tbody>';
        for (const f of info.files) {
            const row = table.tBodies[0].insertRow();
            row.insertCell().textContent = formatDate(f.createdAt);
            row.insertCell().textContent = formatBytes(f.size);
            const actions = row.insertCell();
            actions.className = 'actions';
            const download = document.createElement('a');
            download.className = 'text-btn';
            download.href = `/api/backup/files/${encodeURIComponent(f.name)}`;
            download.setAttribute('download', f.name);
            download.title = f.name;
            download.textContent = 'Download';
            const restore = button('Restore', 'text-btn', async () => {
                if (!await confirmDialog(`Restore the backup from ${formatDate(f.createdAt)}? It merges into the current data; nothing is deleted.`, 'Restore')) return;
                try {
                    toast(`Restored: ${importSummary(await api.restoreBackup(f.name))}`);
                    closeModal();
                    await Promise.all([refreshAll(), loadTemplates()]);
                } catch (e) {
                    toast(e.message, 'error');
                }
            });
            const remove = button('Delete', 'text-btn', async () => {
                if (!await confirmDialog(`Delete the backup from ${formatDate(f.createdAt)}? This cannot be undone.`, 'Delete backup')) return;
                try {
                    await api.deleteBackup(f.name);
                    toast('Backup deleted');
                } catch (e) {
                    toast(e.message, 'error');
                }
                openBackupDialog();
            });
            remove.title = `Delete ${f.name}`;
            actions.append(download, restore, remove);
        }
        list.append(table);
        const total = body.querySelector('.backup-total');
        total.textContent = backupTotal(info.files);
        total.hidden = false;
    }

    const fileInput = body.querySelector('input[type=file]');
    body.querySelector('[data-import]').addEventListener('click', async () => {
        const file = fileInput.files[0];
        if (!file) return toast('Choose an export file first (.json.gz or .json)', 'error');
        try {
            toast(`Imported ${file.name}: ${importSummary(await api.importBackup(file))}`);
            closeModal();
            await Promise.all([refreshAll(), loadTemplates()]);
        } catch (e) {
            toast(e.message, 'error');
        }
    });

    const chatsButton = body.querySelector('[data-import-chats]');
    const chatsResult = body.querySelector('.chats-result');
    chatsButton.addEventListener('click', async () => {
        const files = [...body.querySelector('[data-chats-file]').files];
        const [file] = files;
        if (!file) return toast('Choose the .zip you downloaded from ChatGPT or Claude first', 'error');
        chatsButton.disabled = true;
        chatsButton.textContent = 'Importing…';
        chatsResult.hidden = false;
        chatsResult.textContent = `Importing ${files.length > 1 ? `${files.length} files` : file.name}. A long history can take a few minutes.`;
        try {
            const workspace = body.querySelector('[data-chats-workspace]').value.trim();
            const r = await (isSplitDownload(files) ? api.importChatParts(files, workspace)
                : api.importChats(file, workspace));
            chatsResult.textContent = chatImportSummary(r);
            const pictures = pictureSummary(r.pictures);
            if (pictures) chatsResult.append(` ${pictures}`);
            if (r.pictures?.missing) {
                chatsResult.append(' ', button('Show the chats with missing pictures', 'text-btn',
                    () => showMissingPictures(r.workspace)));
            }
            if (r.problems.length) {
                const list = document.createElement('ul');
                for (const problem of r.problems) {
                    list.append(Object.assign(document.createElement('li'), { textContent: problem }));
                }
                chatsResult.append(list);
            }
            toast(r.chats ? `Imported from ${r.service}` : 'No chats found in this file');
            await refreshAll();
        } catch (e) {
            chatsResult.textContent = e.message;
            toast(e.message, 'error');
        } finally {
            chatsButton.disabled = false;
            chatsButton.textContent = 'Import';
        }
    });

    wireBackupCopies(body, { typed, caret: keyboard?.caret });
    wireClaudeCodeKeeping(body);
    wireClaudeCodeImport(body);
    wireCopilotImport(body);

    const exportLink = document.createElement('a');
    exportLink.className = 'btn btn-outline';
    exportLink.href = '/api/backup/export';
    exportLink.setAttribute('download', '');
    exportLink.textContent = 'Download export';
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    const folderBox = body.querySelector('[data-copies-folder]');
    const backUp = button('Back up now', 'btn btn-primary', event => backUpNow(event.currentTarget));
    openModal({
        title: 'Backup & restore',
        body,
        foot: [
            exportLink,
            spacer,
            button('Close', 'btn btn-outline', closeModal),
            backUp,
        ],
    });
    // drawn again by Back up now: the keyboard stays where it was, not on the page behind the dialog
    if (keyboard?.caret) putCaret(folderBox, keyboard.caret);
    else if (keyboard) backUp.focus();
}

/** Where the keyboard is, for Backup & restore drawn again: in the folder box (with its caret), or anywhere else. */
function keyboardIn(active) {
    if (!active?.matches?.('[data-copies-folder]')) return { button: true };
    const end = active.value.length;
    return { caret: [active.selectionStart ?? end, active.selectionEnd ?? end, active.selectionDirection ?? 'none'] };
}

/** The keyboard in a text box, with the caret (or the selection) where it was: [start, end, direction]. */
function putCaret(box, [start, end, direction]) {
    box.focus();
    const length = box.value.length;
    box.setSelectionRange?.(Math.min(start, length), Math.min(end, length), direction);
}

/**
 * Back up now: the button is disabled, and says so, while the backup is written and its copy made (which waits a
 * little while for a slow drive), so it isn't pressed twice. Then the dialog is drawn again, with the keyboard where
 * it was: in the folder box, with its caret, when someone typed there meanwhile; else on Back up now (a disabled
 * button lets go of the focus). When it failed, the keyboard is back on the button. `use` (tests): the call to the
 * server, the toast, where the keyboard is and what follows.
 */
async function backUpNow(btn, use = {}) {
    const label = btn.textContent;
    btn.disabled = true;
    btn.textContent = 'Backing up\u2026';
    let written = false;
    const active = use.active ?? (() => document.activeElement);
    try {
        (use.say ?? toast)(backupWrittenText(await (use.run ?? api.runBackup)()));
        written = true;
        // what was typed in "Also keep a copy in…" meanwhile stays in the dialog drawn again
        await (use.then ?? openBackupDialog)((use.typed ?? (() => copiesTyped(document)))(), keyboardIn(active()));
    } catch (e) {
        (use.say ?? toast)(e.message, 'error');
    } finally {
        btn.disabled = false;
        btn.textContent = label;
        // a disabled button lets go of the focus: back on it, unless it went to the folder box meanwhile
        if (!written && keyboardIn(active()).button) btn.focus();
    }
}

// ---------------------------------------------------------------- continue in a new chat

/** Characters of each answer kept when "Shorten long answers" is on. */
const HANDOFF_SHORT = 1500;
/** Above this many tokens (roughly) the size line says the message is long for some AI chats. */
const HANDOFF_LONG_TOKENS = 30000;
/** How the message ends when the person adds no next message of their own. */
const HANDOFF_SUM_UP = 'First, sum up in a few lines what this covers and where it got to: what was decided and what is '
    + 'still open. Then wait for my next message.';
/** How a message about a selected passage ends when the person types no question about it. */
const HANDOFF_EXPLAIN = 'Explain this part in more detail.';
/** A selected passage asked about on its own, without its conversation. */
const HANDOFF_PART_ALONE = {
    answer: 'Here is part of an answer an AI assistant gave me earlier',
    question: 'Here is part of a question I asked an AI assistant earlier',
};
/** Shown in the preview at most; Copy always takes the whole message. */
const HANDOFF_PREVIEW_MAX = 40000;

/** "2026-12-03 14:02" in the person's own time zone: plain to read for them and for any AI. */
function handoffDate(iso) {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return null;
    const two = n => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())} ${two(d.getHours())}:${two(d.getMinutes())}`;
}

/** {@code [["n", 1], ["model", null]]} → ` n="1"`: empty values left out, quotes and angle brackets escaped. */
function handoffAttrs(pairs) {
    const escape = c => ({ '&': '&amp;', '"': '&quot;', '<': '&lt;', '>': '&gt;' })[c];
    return pairs.filter(([, value]) => value != null && value !== '')
        .map(([key, value]) => ` ${key}="${String(value).replace(/\s+/g, ' ').replace(/[&"<>]/g, escape)}"`).join('');
}

/** The fence of a code block still open at the end of {@code text} (``` or ~~~, as long as written), else null. */
function openFence(text) {
    let fence = null;
    for (const line of text.split('\n')) {
        const m = /^ {0,3}(`{3,}|~{3,})/.exec(line);
        if (!m) continue;
        if (!fence) {
            fence = m[1];
        } else if (m[1][0] === fence[0] && m[1].length >= fence.length && !line.slice(m[0].length).trim()) {
            fence = null;
        }
    }
    return fence;
}

/**
 * The start of a long answer: cut at the last line end (else space) before {@code max} characters, never inside a
 * character, an open code block closed again, then how much was left out. Answers close to the limit stay whole.
 */
function shortenAnswer(text, max = HANDOFF_SHORT) {
    const value = String(text ?? '');
    if (value.length <= max * 1.2) return value;
    let cut = value.lastIndexOf('\n', max);
    if (cut < max * 0.6) cut = value.lastIndexOf(' ', max);
    if (cut < max * 0.6) cut = max;
    if (/[\uD800-\uDBFF]/.test(value[cut - 1])) cut--; // the first half of an emoji or a rare character
    let kept = value.slice(0, cut);
    const fence = openFence(kept);
    if (fence) kept += `\n${fence}`;
    return `${kept}\n[… ${(value.length - cut).toLocaleString('en-US')} more characters left out]`;
}

function handoffIntro(items, conversation) {
    const many = items.length > 1;
    if (items.every(item => item.kind === 'note')) {
        return many ? 'Here are notes I kept from earlier AI chats, oldest first. Read them so you have the context.'
            : 'Here is a note I kept from an earlier AI chat. Read it so you have the context.';
    }
    if (!many) return 'Here is a question I asked an AI assistant earlier, with its answer. Read it so you have the context.';
    return conversation
        ? 'Here is an earlier conversation of mine with an AI assistant: my questions and its answers, oldest first. '
            + 'Read it so you have the context.'
        : 'Here are questions I asked AI assistants earlier, with their answers, oldest first. '
            + 'Read them so you have the context.';
}

/**
 * What marked passages are, as the Highlights list says it: one kind, several ("decision,dead_end", in the kinds'
 * order), or '' (highlights) when any of them is a plain one.
 */
function marksKind(marks) {
    const kinds = new Set((marks ?? []).map(m => m.kind ?? ''));
    if (kinds.size === 1) return [...kinds][0];
    return kinds.size && !kinds.has('') ? HIGHLIGHT_KINDS.filter(k => kinds.has(k)).join(',') : '';
}

/** The tag a marked passage goes in, by what it is to its project; plain highlights after the others. */
const MARK_TAGS = { decision: 'decision', question: 'open-question', dead_end: 'dead-end' };
const MARK_ORDER = Object.fromEntries(HIGHLIGHT_KINDS.map((k, i) => [k, i]));

/** What each kind of marked passage is, said to the AI that reads them. */
const MARK_SAY = {
    decision: { what: 'what was decided', one: ': it is settled', many: ': they are settled',
        all: 'the decisions are settled' },
    question: { what: 'what is still open', one: ': it is still to settle', many: ': they are still to settle',
        all: 'the open questions are still to settle' },
    dead_end: { what: 'what was ruled out', one: ': it was tried or ruled out, so don\'t suggest it again',
        many: ': they were tried or ruled out, so don\'t suggest them again',
        all: 'the dead ends were tried or ruled out, so don\'t suggest them again' },
};

/**
 * Passages marked in chats as plain tags for a message: the decisions first, then the open questions, the dead ends,
 * then plain highlights, each in the order given (the conversation's); every passage word for word, with the day of
 * its chat, the start of its question, "in" when it is part of the question rather than the answer, and its note. What
 * all of them share (workspace, AI tool, conversation) is said once, on {@code <marked>}; what differs, on each.
 */
function marksBlock(marks) {
    const shared = {};
    const fields = [['workspace', 'workspace'], ['tool', 'source'], ['conversation', 'conversationTitle']];
    for (const [key, field] of fields) {
        const values = new Set(marks.map(m => m[field] ?? ''));
        shared[key] = values.size === 1 ? [...values][0] : null; // null: it differs, so each passage says it
    }
    const own = m => [['workspace', shared.workspace === null ? m.workspace : null],
        ['tool', shared.tool === null ? m.source : null],
        ['conversation', shared.conversation === null ? m.conversationTitle : null]];
    const last = HIGHLIGHT_KINDS.length;
    const ordered = [...marks].sort((a, b) => (MARK_ORDER[a.kind] ?? last) - (MARK_ORDER[b.kind] ?? last));
    const parts = ordered.map(m => {
        const tag = MARK_TAGS[m.kind] ?? 'highlight';
        const date = m.promptCreatedAt ? handoffDate(m.promptCreatedAt) : null;
        const note = String(m.note ?? '').trim();
        return `<${tag}${handoffAttrs([['date', date], ['asked', String(m.promptPreview ?? '').trim()], ...own(m),
            ['in', m.field === 'prompt' ? 'question' : null]])}>\n${readableQuote(String(m.quote ?? '').trim())}\n`
            + `${note ? `<note>\n${note}\n</note>\n` : ''}</${tag}>`;
    });
    return `<marked${handoffAttrs([['workspace', shared.workspace], ['tool', shared.tool],
        ['conversation', shared.conversation]])}>\n${parts.join('\n')}\n</marked>`;
}

/** What passages of a kind (or of several, "decision,dead_end") are: "what was decided and what was ruled out". */
function marksWhat(kind) {
    return wordList(kindsIn(kind).map(k => MARK_SAY[k].what), 'and');
}

/** The line before the passages marked in the chats a message carries. */
function marksLead(kind) {
    return kindsIn(kind).length ? `I marked ${marksWhat(kind)}, word for word:`
        : 'I highlighted these passages, word for word:';
}

/** The first line of a message of marked passages only: what they are and where they come from. */
function marksIntro(marks) {
    const kind = marksKind(marks);
    const kinds = kindsIn(kind);
    const one = marks.length === 1;
    const words = kindWords(kind);
    const what = !kinds.length ? (one ? 'a passage' : 'passages')
        : one ? `${/^[aeiou]/.test(words.one) ? 'an' : 'a'} ${words.one}` : `the ${words.many}`;
    const settled = !kinds.length ? '' : kinds.length > 1 ? `: ${kinds.map(k => MARK_SAY[k].all).join(', ')}`
        : MARK_SAY[kind][one ? 'one' : 'many'];
    const chats = new Set(marks.map(m => m.promptId)).size;
    const where = chats === 1 ? 'an earlier chat with an AI assistant' : 'earlier chats with AI assistants';
    return `Here ${one ? 'is' : 'are'} ${what} I marked in ${where}, word for word${settled}. Read ${one ? 'it' : 'them'} `
        + 'so you have the context.';
}

/** How a message of marked passages only ends when the person adds no next message of their own. */
function marksSumUp(kind) {
    return `First, sum up in a few lines ${kindsIn(kind).length ? marksWhat(kind) : 'what these passages say'}. Then `
        + 'wait for my next message.';
}

/** The choice in "Continue in a new chat" to bring along what was marked in the conversation. */
function marksChoiceText(marks, conversation) {
    const kind = marksKind(marks);
    const what = marks.length === 1 ? kindWords(kind).one : kindCount(marks.length, kind);
    return `Add the ${what} you marked in this ${conversation ? 'conversation, also from questions left out' : 'chat'}`;
}

/** The message once "Continue in a new chat" copied: how many questions (or notes), and the passages marked too. */
function handoffCopiedText(count, noun = 'question', carried = null) {
    const marks = carried?.count ? kindCount(carried.count, carried.kind) : '';
    const what = count && marks ? `${plural(count, noun)}, with ${marks},` : count ? plural(count, noun) : marks;
    return `Copied ${what} as one message: paste it into a new chat`;
}

/**
 * Earlier questions and answers (or notes) as one message to paste into a new chat in any AI tool: a sentence on what
 * it is, every text verbatim inside plain tags (what all of them share on the outer tag, what differs on each
 * question), then the person's next message or a request to sum up first. {@code items}: prompt entries
 * ({@code kind: 'prompt'}) or notes ({@code kind: 'note'}), oldest first. With {@code quote} ({id, field, text}: a
 * passage selected in one of the chats), it ends with the passage, word for word, and the question about it (or a
 * request to explain it); with no items, the passage goes on its own. With {@code marks} (passages marked in the chats:
 * decisions, open questions, highlights; not with a passage asked about), they follow the questions, word for word,
 * whichever of their questions went in; with no items, they make the message on their own.
 */
function handoffText(items, { conversation = false, shorten = false, next = '', quote = null, marks = [] } = {}) {
    const list = items ?? [];
    const carried = quote ? [] : marks ?? [];
    const ask = String(next ?? '').trim();
    const then = sumUp => (ask ? `With that as context, here is my next message:\n\n${ask}` : sumUp);
    if (!list.length && carried.length) {
        return `${marksIntro(carried)}\n\n${marksBlock(carried)}\n\n${then(marksSumUp(marksKind(carried)))}`;
    }
    const shared = {};
    for (const [key, field] of [['workspace', 'workspace'], ['tool', 'source']]) {
        const values = new Set(list.map(item => item[field] ?? ''));
        shared[key] = values.size === 1 ? [...values][0] : null; // null: it differs, so each question says it
    }
    const own = item => [['workspace', shared.workspace === null ? item.workspace : null],
        ['tool', shared.tool === null ? item.source : null]];
    const answer = text => shorten ? shortenAnswer(text) : text;
    const parts = list.map((item, i) => {
        const n = i + 1;
        const date = item.createdAt ? handoffDate(item.createdAt) : null;
        const note = item.kind === 'note';
        const question = note ? item.sourcePrompt : item.prompt;
        const reply = (note ? item.content : item.response) ?? '';
        const title = note ? item.title : null;
        if (note && !question) {
            return `<note${handoffAttrs([['n', n], ['date', date], ...own(item), ['model', item.model], ['title', title]])}>`
                + `\n${answer(reply)}\n</note>`;
        }
        const asked = `<question${handoffAttrs([['n', n], ['date', date], ...own(item)])}>\n${question ?? ''}\n</question>`;
        return reply ? `${asked}\n<answer${handoffAttrs([['n', n], ['model', item.model], ['title', title]])}>`
            + `\n${answer(reply)}\n</answer>` : asked;
    });
    const context = `<context${handoffAttrs([['workspace', shared.workspace], ['tool', shared.tool]])}>\n`
        + `${parts.join('\n')}\n</context>`;
    if (quote) {
        const word = quote.field === 'prompt' ? 'question' : 'answer';
        const passage = `<quote>\n${readableQuote(String(quote.text ?? '').trim())}\n</quote>\n\n`
            + (ask || HANDOFF_EXPLAIN);
        if (!list.length) return `${HANDOFF_PART_ALONE[word]}:\n\n${passage}`;
        const at = list.findIndex(item => item.kind !== 'note' && item.id === quote.id);
        return `${handoffIntro(list, conversation)}\n\n${context}\n\nWith that as context, my next message is `
            + `about this part of ${at < 0 ? `an earlier ${word}` : `${word} ${at + 1}`}:\n\n${passage}`;
    }
    const withMarks = carried.length ? `\n\n${marksLead(marksKind(carried))}\n\n${marksBlock(carried)}` : '';
    return `${handoffIntro(list, conversation)}\n\n${context}${withMarks}\n\n${then(HANDOFF_SUM_UP)}`;
}

/** A rough token count: about 4 characters a token in English and code, 2 in other scripts, 1 in Chinese/Japanese/Korean. */
function tokenEstimate(text) {
    let ascii = 0;
    let wide = 0;
    let other = 0;
    for (const ch of String(text ?? '')) {
        const c = ch.codePointAt(0);
        if (c < 0x80) ascii++;
        else if ((c >= 0x2E80 && c <= 0x9FFF) || (c >= 0xAC00 && c <= 0xD7AF) || (c >= 0xF900 && c <= 0xFAFF)
            || c >= 0x20000) wide++;
        else other++;
    }
    return Math.ceil(ascii / 4 + other / 2 + wide);
}

/**
 * "5 questions · 12,340 characters · about 3,100 tokens", and whether that is long for some AI chats. With no
 * questions, a selected passage goes on its own. {@code carried} ({count, kind}): the passages marked that go too,
 * "5 questions, with 3 decisions and open questions", or on their own.
 */
function handoffSize(text, count, noun = 'question', carried = null) {
    const tokens = tokenEstimate(text);
    const about = aboutTokens(tokens);
    const marks = carried?.count ? kindCount(carried.count, carried.kind) : '';
    const what = count ? `${plural(count, noun)}${marks ? `, with ${marks}` : ''}`
        : marks || 'Only the part you selected';
    return { line: `${what} · ${plural(text.length, 'character')} · about ${plural(about, 'token')}`,
        long: tokens > HANDOFF_LONG_TOKENS };
}

/** About how many tokens, as the size line of Continue in a new chat rounds them: to 10 from 100, to 100 from 1,000. */
function aboutTokens(tokens) {
    const step = tokens < 100 ? 1 : tokens < 1000 ? 10 : 100;
    return Math.round(tokens / step) * step;
}

// ---- how long a conversation has grown

/** The sizes of the menu, in tokens: how much of a conversation an AI tool holds; 200K until another is chosen. */
const CONTEXT_WINDOWS = [128_000, 200_000, 400_000, 1_000_000];
const CONTEXT_WINDOW_FIRST = 200_000;
const CONTEXT_WINDOW_KEY = 'promptbackup.contextWindow';
const SIZE_ESTIMATE_TITLE = 'An estimate, as Continue in a new chat makes it: about 4 characters a token in English '
    + 'and code, 2 in other scripts, 1 in Chinese, Japanese and Korean';
/** What the page says by how full a conversation leaves the AI tool: nothing while there is room. */
const SIZE_ADVICE = {
    ok: '',
    long: 'Getting long: carry it on in a new chat',
    full: 'Nearly full: carry it on in a new chat now, before your AI tool loses the start of it',
    over: 'Longer than your AI tool holds: it no longer sees the start. Carry it on in a new chat',
};

/** A size of the menu, short: "128K", "1M". */
function windowLabel(tokens) {
    return tokens >= 1_000_000 ? `${tokens / 1_000_000}M` : `${tokens / 1000}K`;
}

/** The size chosen on this computer; 200K when none is, storage is off or it holds something else. */
function storedContextWindow(storage = globalThis.localStorage) {
    try {
        const size = Number(storage?.getItem(CONTEXT_WINDOW_KEY));
        return CONTEXT_WINDOWS.includes(size) ? size : CONTEXT_WINDOW_FIRST;
    } catch {
        return CONTEXT_WINDOW_FIRST;
    }
}

function storeContextWindow(size, storage = globalThis.localStorage) {
    try {
        storage?.setItem(CONTEXT_WINDOW_KEY, String(size));
    } catch {
        // storage switched off: 200K again next time
    }
}

/**
 * How full a conversation of about {@code tokens} leaves an AI tool that holds {@code size}: the share in whole percent
 * (rounded down, from the count as shown, so the two agree), the level (ok; long from 75%, full from 90%, over once
 * past what it holds), the line, and what to do.
 */
function conversationGauge(tokens, size) {
    const about = aboutTokens(Math.max(0, Number(tokens) || 0));
    const share = Math.floor(about * 100 / size);
    const level = about > size ? 'over' : share >= 90 ? 'full' : share >= 75 ? 'long' : 'ok';
    const part = share < 1 && about > 0 ? 'under 1%' : `${share}%`;
    return { share, level, line: `About ${plural(about, 'token')} · ${part} of ${windowLabel(size)}`,
        advice: SIZE_ADVICE[level] };
}

/**
 * The length of a conversation on the page it is read on: a meter with its words for screen readers (the bar stops at
 * full, the words say how far past), the estimate, the size menu and, from 75%, what to do and Continue in a new chat.
 */
function lengthMeterHtml(tokens, size) {
    const { share, level, line, advice } = conversationGauge(tokens, size);
    const filled = Math.min(share, 100);
    const options = CONTEXT_WINDOWS.map(n => `<option value="${n}"${n === size ? ' selected' : ''}>${
        windowLabel(n)} tokens</option>`).join('');
    return `<span class="read-size-track" role="meter" aria-label="Length of this conversation, estimated" `
        + `aria-valuemin="0" aria-valuemax="100" aria-valuenow="${filled}" aria-valuetext="${line}">`
        + `<span class="read-size-fill" style="width:${filled}%"></span></span>`
        + `<span class="read-size-text" title="${SIZE_ESTIMATE_TITLE}">${line}</span>`
        + '<label class="read-size-window">Your AI tool holds <select class="form-field read-size-select" '
        + `name="context-window">${options}</select></label>`
        + (level === 'ok' ? '' : `<span class="read-size-advice">${advice}</span>`
            + '<button type="button" class="btn btn-primary btn-sm read-continue" title="Copy this conversation as one '
            + 'message, to carry on in a new chat in any AI tool">Continue in a new chat</button>');
}

/**
 * The length of conversation {@code id}, worked out once as its page opens, shown in {@code box}; another size from
 * the menu draws it again. Continue in a new chat goes from the question being read ({@code current}: its turn).
 */
async function showConversationSize(box, id, current) {
    let tokens;
    try {
        ({ tokens } = await api.conversationSize(id));
    } catch {
        return; // without a size the page reads on as before
    }
    const draw = (size, focus = false) => {
        box.dataset.level = conversationGauge(tokens, size).level;
        box.innerHTML = lengthMeterHtml(tokens, size);
        box.hidden = false;
        box.querySelector('.read-size-select').addEventListener('change', e => {
            storeContextWindow(Number(e.target.value));
            draw(Number(e.target.value), true);
        });
        box.querySelector('.read-continue')?.addEventListener('click',
            () => continueFromReader(Number(current()?.dataset.id) || id));
        if (focus) box.querySelector('.read-size-select')?.focus();
    };
    draw(storedContextWindow());
}

/**
 * The questions ticked when the dialog opens, by place: all of them; with a passage asked about, the conversation up
 * to the chat it is from (what came after it left out, like a branch from that point).
 */
function handoffChosen(items, quote = null) {
    const at = quote ? items.findIndex(item => item.kind !== 'note' && item.id === quote.id) : -1;
    return items.map((_, i) => i).filter(i => at < 0 || i <= at);
}

/**
 * What the dialog shows for the questions picked: the message, its size line (or what to do when there is nothing to
 * copy) and whether it is long for some AI chats. A passage asked about can go on its own, and so can the passages
 * marked ({@code marks}) that go with the questions.
 */
function handoffState(picked, { conversation = false, shorten = false, next = '', quote = null, noun = 'question',
    missing = 0, marks = [] } = {}) {
    const carried = quote ? [] : marks ?? [];
    const text = picked.length || quote || carried.length
        ? handoffText(picked, { conversation, shorten, next, quote, marks: carried }) : '';
    if (!text) return { text, line: `Choose at least one ${noun} to copy`, long: false };
    const { line, long } = handoffSize(text, picked.length, noun,
        carried.length ? { count: carried.length, kind: marksKind(carried) } : null);
    const lost = missing ? ` (${plural(missing, noun)} could not be loaded)` : '';
    const advice = shorten ? 'Leave some out.' : 'Shorten the answers or leave some out.';
    return { text, line: `${line}${long ? `: long for some AI chats. ${advice}` : ''}${lost}`, long };
}

/**
 * The questions (or notes) to pick from: each ticked when {@code chosen} has its place, and the answer opened marked,
 * also to a screen reader.
 */
function handoffListHtml(items, chosen, currentId = null) {
    const notes = items.every(item => item.kind === 'note');
    return items.map((item, i) => {
        const what = item.kind === 'note' ? item.title || item.sourcePrompt || item.content : item.prompt;
        const firstLine = String(what ?? '').trim().split('\n')[0];
        const current = item.id === currentId && !notes;
        return `<li><label class="handoff-item${current ? ' current' : ''}">
            <input type="checkbox"${chosen.has(i) ? ' checked' : ''} data-i="${i}">
            <span class="thread-n">${i + 1}</span>
            <span class="thread-q">${escapeHtml(firstLine.slice(0, 200))}${current
                ? '<span class="sr-only"> (the answer you opened)</span>' : ''}</span>
            <span class="thread-time">${escapeHtml(formatDate(item.createdAt))}</span></label></li>`;
    }).join('');
}

/** Fetches items in full, 8 at a time, in the order given; any that fail (deleted meanwhile) are left out. */
async function fetchInFull(ids, fetchOne, progress = () => {}) {
    const out = new Array(ids.length);
    let next = 0;
    let done = 0;
    const worker = async () => {
        while (next < ids.length) {
            const at = next++;
            try {
                out[at] = await fetchOne(ids[at]);
            } catch {
                // left out; the dialog says how many could not be loaded
            }
            progress(++done, ids.length);
        }
    };
    await Promise.all(Array.from({ length: Math.min(8, ids.length) }, worker));
    const items = out.filter(Boolean);
    return { items, missing: ids.length - items.length };
}

/** An open answer's whole conversation (or the answer alone), fetched in full, oldest first: {items, missing}. */
async function conversationInFull(entry) {
    let items = [{ kind: 'prompt', ...entry }];
    let missing = 0;
    try {
        const thread = await api.promptThread(entry.id);
        if (thread.total > 1 && thread.items.length > 1) {
            if (thread.items.length > 20) toast(`Gathering ${plural(thread.items.length, 'question')}…`);
            ({ items, missing } = await fetchInFull(thread.items.map(item => item.id),
                async id => ({ kind: 'prompt', ...(id === entry.id ? entry : await api.getPrompt(id)) })));
        }
    } catch {
        // the thread could not be loaded: the open answer alone still carries on
    }
    return { items, missing };
}

/**
 * The decisions, open questions and dead ends marked anywhere in a chat's conversation that still hold, in its order;
 * none when they can't be loaded (the conversation still carries on without them).
 */
async function conversationMarks(id) {
    try {
        return (await api.conversationHighlights(id, RECORD_KINDS)).items.filter(stillHolds);
    } catch {
        return [];
    }
}

/**
 * "Continue in new chat" on an open answer: its whole conversation (or the answer alone), to carry on elsewhere, with
 * the decisions, open questions and dead ends marked in it. Back goes to {@code back}: the answer, or the page the
 * conversation was read on.
 */
async function continueConversation(entry, back = () => openPrompt(entry.id)) {
    const [{ items, missing }, marks] = await Promise.all([conversationInFull(entry), conversationMarks(entry.id)]);
    openHandoff(items, { conversation: true, currentId: entry.id, missing, marks,
        back });
}

/** Continue in a new chat from the page a conversation is read on, from the chat {@code id}; Back comes back to it. */
async function continueFromReader(id) {
    let entry;
    try {
        entry = await api.getPrompt(id);
    } catch (e) {
        toast(e.message, 'error');
        return;
    }
    continueConversation(entry, () => openReader(id));
}

/**
 * "Ask about this" over words selected in the open chat: Continue in a new chat, with the passage quoted and the
 * conversation up to it ticked. Back, or a copy, goes back to the passage.
 */
async function askAbout(chat, found) {
    closeHighlightBar();
    const entry = chat.entry;
    const { items, missing } = await conversationInFull(entry);
    if (!chat.boxes[found.field].isConnected) return; // the chat was closed meanwhile
    openHandoff(items, { conversation: true, currentId: entry.id, missing,
        quote: { id: entry.id, field: found.field, text: found.anchor.quote },
        back: () => openPrompt(entry.id, { passage: found }) });
}

/** "Continue in new chat" for the selected results: fetched in full, oldest first. */
async function continueSelected() {
    const ids = (state.result?.items ?? []).map(i => i.id).filter(id => state.selected.has(id));
    if (!ids.length || state.everything) return;
    const notes = state.view === 'notes';
    if (ids.length > 20) toast(`Gathering ${plural(ids.length, notes ? 'note' : 'answer')}…`);
    const { items, missing } = await fetchInFull(ids, notes
        ? async id => ({ kind: 'note', ...await api.getNote(id) })
        : async id => ({ kind: 'prompt', ...await api.getPrompt(id) }));
    if (!items.length) return toast('The selected items could not be loaded: they may have been deleted', 'error');
    items.sort((a, b) => new Date(a.createdAt) - new Date(b.createdAt));
    openHandoff(items, { missing });
}

/**
 * The "Continue in a new chat" dialog: which questions go in (all to start with), shorter answers, the person's next
 * message, the size, a preview, and Copy (Ctrl+Enter). Back returns to the answer it came from. With {@code quote} (a
 * passage selected in the open chat), "Ask about this part": the passage shown, the questions up to it ticked, and
 * the person's question about it; Back and Copy go back to the passage. With {@code marks} (the decisions, open
 * questions and dead ends marked in the conversation), a tick adds them, all of them, whichever questions go in; with
 * marks and no items (the Highlights list), the marked passages are the message.
 */
function openHandoff(items, { conversation = false, currentId = null, missing = 0, back = null, quote = null,
    marks = [] } = {}) {
    const notes = items.every(item => item.kind === 'note');
    const noun = notes ? 'note' : 'question';
    const chosen = new Set(handoffChosen(items, quote));
    const onlyMarks = !items.length && marks.length > 0;
    const marksWhat = marks.length === 1 ? `this ${kindWords(marksKind(marks)).one}`
        : `these ${kindCount(marks.length, marksKind(marks))}`;
    let text = '';
    const body = fragment(`
        <p class="muted small handoff-intro">${quote ? `Copies your question about the part you selected, with the
            questions ticked below as context, as one message. Paste it into a new chat in any AI tool.`
            : onlyMarks ? `Copies ${marksWhat} as one message, each passage word for word with the question it came
            from. Paste it into a new chat in any AI tool, and the AI starts from what you marked in your chats.`
            : `Copies ${notes ? 'these notes' : 'these questions and their answers'} as one message. Paste it into a new
            chat in any AI tool, and the AI picks up where you left off.`}</p>
        ${quote ? `<figure class="handoff-quote"><figcaption>The part you selected, from the ${quote.field === 'prompt'
            ? 'question' : 'answer'}</figcaption><blockquote tabindex="0">${escapeHtml(readableQuote(
            String(quote.text ?? '').trim()))}</blockquote></figure>` : ''}
        <fieldset class="handoff-pick"${onlyMarks ? ' hidden' : ''}>
            <legend>${notes ? 'Notes' : 'Questions'} to include${items.length > 10
                ? '<span class="muted small handoff-hint">Shift+click ticks or clears a whole range</span>' : ''}
                <button type="button" class="text-btn" data-all>Clear all</button></legend>
            <ol class="handoff-list"></ol>
        </fieldset>
        <label class="check-label"${onlyMarks ? ' hidden' : ''}><input type="checkbox" data-shorten> Shorten long
            answers (keep the first ${HANDOFF_SHORT.toLocaleString('en-US')} characters of each)</label>
        ${marks.length && items.length ? `<label class="check-label"><input type="checkbox" data-marks checked>
            ${marksChoiceText(marks, items.length > 1)}</label>` : ''}
        <p class="handoff-size" aria-live="polite"></p>
        <details class="handoff-details"><summary>Preview</summary>
            <pre class="template-preview handoff-preview" tabindex="0" aria-label="The message as it will be copied"></pre>
        </details>`);
    const list = body.querySelector('.handoff-list');
    list.innerHTML = handoffListHtml(items, chosen, currentId);
    const all = body.querySelector('[data-all]');
    const shorten = body.querySelector('[data-shorten]');
    const marksBox = body.querySelector('[data-marks]');
    const useMarks = () => onlyMarks || Boolean(marksBox?.checked);
    const size = body.querySelector('.handoff-size');
    const details = body.querySelector('.handoff-details');
    const preview = body.querySelector('.handoff-preview');
    const next = fieldBox(); // grows with what is typed, like a template's fields
    next.rows = 2;
    next.placeholder = quote ? 'What do you want to know about it? Leave it empty to ask for more detail.'
        : 'What do you want to ask next? Leave it empty and the AI starts by summing up.';
    const nextRow = formRow(quote ? 'Your question (optional)' : 'Your next message (optional)', next);
    size.before(nextRow);
    const showPreview = () => {
        if (!details.open) return;
        preview.textContent = text.length > HANDOFF_PREVIEW_MAX
            ? `${text.slice(0, HANDOFF_PREVIEW_MAX)}\n\n[… the preview stops here; Copy takes the whole message]` : text;
    };
    const copyBtn = button('Copy', 'btn btn-primary', () => copy(), { title: 'Copy the message (Ctrl+Enter)',
        'aria-keyshortcuts': 'Control+Enter' });
    // quiet: typing the next message changes the size too, but a screen reader need not read it out at every pause
    const update = ({ quiet = false } = {}) => {
        size.setAttribute('aria-live', quiet ? 'off' : 'polite');
        const picked = items.filter((_, i) => chosen.has(i));
        const shown = handoffState(picked, { conversation, shorten: shorten.checked, next: next.value, quote, noun,
            missing, marks: useMarks() ? marks : [] });
        text = shown.text;
        size.textContent = shown.line;
        size.classList.toggle('warn', shown.long);
        copyBtn.disabled = !text;
        all.textContent = chosen.size === items.length ? 'Clear all' : 'Select all';
        showPreview();
    };
    const copy = async () => {
        if (!text) return;
        try {
            await navigator.clipboard.writeText(text);
        } catch {
            return toast("Couldn't copy: open the preview, select the message and press Ctrl+C", 'error');
        }
        const count = chosen.size;
        const used = useMarks() ? marks : [];
        quote ? back() : closeModal(); // asked about a passage: back to reading where you were
        toast(quote ? `Copied the part you selected${count ? `, with ${plural(count, noun)} as context` : ''}: paste `
            + 'it into a new chat'
            : handoffCopiedText(count, noun, used.length ? { count: used.length, kind: marksKind(used) } : null));
    };
    list.addEventListener('change', e => {
        const i = Number(e.target.dataset.i);
        e.target.checked ? chosen.add(i) : chosen.delete(i);
        update();
    });
    // Shift+click gives every question between the last one clicked and this one the same tick
    let lastClicked = null;
    list.addEventListener('click', e => {
        const box = e.target.closest('input[type=checkbox]');
        if (!box) return;
        const i = Number(box.dataset.i);
        if (e.shiftKey && lastClicked !== null && lastClicked !== i) {
            for (let k = Math.min(i, lastClicked); k <= Math.max(i, lastClicked); k++) {
                box.checked ? chosen.add(k) : chosen.delete(k);
            }
            list.querySelectorAll('input[type=checkbox]').forEach(b => { b.checked = chosen.has(Number(b.dataset.i)); });
            update();
        }
        lastClicked = i;
    });
    all.addEventListener('click', () => {
        const on = chosen.size !== items.length;
        items.forEach((_, i) => on ? chosen.add(i) : chosen.delete(i));
        list.querySelectorAll('input[type=checkbox]').forEach(box => { box.checked = on; });
        update();
    });
    shorten.addEventListener('change', () => update());
    marksBox?.addEventListener('change', () => update());
    next.addEventListener('input', debounce(() => update({ quiet: true }), 150));
    details.addEventListener('toggle', showPreview);
    body.addEventListener('keydown', e => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
            e.preventDefault();
            update(); // a message typed within the last moment counts too
            copy();
        }
    });
    update();
    openModal({
        title: quote ? 'Ask about this part' : 'Continue in a new chat',
        body,
        foot: [button(back ? 'Back' : 'Cancel', 'btn btn-outline', () => (back ?? closeModal)()), copyBtn],
    });
    list.querySelector('.current')?.scrollIntoView({ block: 'nearest' });
    next.focus();
}

// ---------------------------------------------------------------- export: a Markdown file, a PDF or a web page

const EXPORT_FORMAT = 'promptbackup.exportAs';
const EXPORT_FORMATS = ['md', 'pdf', 'html'];

/**
 * The Export dialog. what: { total } when an open answer has a conversation (the whole conversation, the default, or
 * this answer only); count/noun: the selected items. The format (a Markdown file, the default, a PDF through the
 * browser or a web page) is remembered. load(whole) fetches the items in full on Save → { items, missing }.
 */
function openExport({ what = null, count = 1, noun = 'chat', load, back = null }) {
    const remembered = localStorage.getItem(EXPORT_FORMAT);
    const chosen = EXPORT_FORMATS.includes(remembered) ? remembered : 'md';
    const body = fragment(`
        <form class="export-form">
            ${what ? `<fieldset class="export-what"><legend>What</legend>
                <label class="check-label"><input type="radio" name="what" value="all" checked> The whole conversation
                    (${plural(what.total, 'question')})</label>
                <label class="check-label"><input type="radio" name="what" value="one"> This answer only</label>
            </fieldset>` : count > 1 ? `<p class="export-count">${plural(count, `selected ${noun}`)}, in the order shown</p>` : ''}
            <fieldset class="export-as"><legend>As</legend>
                <label class="export-choice"><input type="radio" name="as" value="md"${chosen === 'md' ? ' checked' : ''}>
                    <span><b>Markdown file (.md)</b><small>For Obsidian, Notion, VS Code or any text editor: word for
                    word, with the date, model and tags. Pictures stay in PromptBackup, linked.</small></span></label>
                <label class="export-choice"><input type="radio" name="as" value="pdf"${chosen === 'pdf' ? ' checked' : ''}>
                    <span><b>PDF</b><small>Through your browser's "Save as PDF", formatted as in the app.</small></span></label>
                <label class="export-choice"><input type="radio" name="as" value="html"${chosen === 'html' ? ' checked' : ''}>
                    <span><b>Web page (.html)</b><small>One file with the pictures inside: it opens in any browser, also
                    offline and without PromptBackup.</small></span></label>
            </fieldset>
            <p class="form-error" role="alert" hidden></p>
        </form>`);
    const form = body.querySelector('form');
    const error = body.querySelector('.form-error');
    const saveButton = button('Save', 'btn btn-primary', () => form.requestSubmit());
    form.addEventListener('keydown', e => { // Enter on a choice saves, as the dialog's main button would
        if (e.key !== 'Enter' || e.target.type !== 'radio') return;
        e.preventDefault();
        form.requestSubmit();
    });
    form.addEventListener('submit', async e => {
        e.preventDefault();
        const as = form.elements.as.value;
        const whole = form.elements.what ? form.elements.what.value === 'all' : false;
        localStorage.setItem(EXPORT_FORMAT, as);
        error.hidden = true;
        if (as !== 'md' && count > EXPORT_PAGE_MOST) {
            error.textContent = `${as === 'pdf' ? 'A PDF' : 'A web page'} takes up to ${plural(EXPORT_PAGE_MOST, noun)}`
                + ' at a time: choose Markdown, or select fewer';
            error.hidden = false;
            return;
        }
        saveButton.disabled = true;
        try {
            const { items, missing } = await load(whole, (done, total) => {
                if (total > 50) saveButton.textContent = `Gathering… ${done.toLocaleString('en-US')} of ${
                    total.toLocaleString('en-US')}`;
            });
            if (!items.length) throw new Error('Nothing could be loaded: it may have been deleted');
            if (as === 'pdf') {
                printHtml(buildPrintDocument(items, { renderMarkdown: markdown }));
            } else if (as === 'html') {
                const { name, html, left } = await webPageDocument(items, { renderMarkdown: markdown, origin: location.origin,
                    conversation: whole, loadPicture: storedFile,
                    progress: (done, total) => { if (total) saveButton.textContent = `Adding pictures… ${done} of ${total}`; } });
                downloadFile(name, html, 'text/html;charset=utf-8');
                toast(savedFileText(name, missing, left));
            } else {
                const { name, text } = markdownDocument(items, { origin: location.origin, conversation: whole });
                downloadFile(name, text);
                toast(savedFileText(name, missing));
            }
            (back ?? closeModal)();
        } catch (err) {
            error.textContent = err.message;
            error.hidden = false;
            saveButton.disabled = false;
            saveButton.textContent = 'Save';
        }
    });
    openModal({ title: 'Export', body, narrow: true,
        foot: [button(back ? 'Back' : 'Cancel', 'btn btn-outline', () => (back ?? closeModal)()), saveButton] });
    form.querySelector('input[name="as"]:checked').focus();
}

/** Export from an open answer: its whole conversation when it has one, or the answer alone. */
async function exportPrompt(entry) {
    let thread = null;
    try {
        const found = await api.promptThread(entry.id);
        if (found.total > 1 && found.items.length > 1) thread = found;
    } catch {
        // the conversation could not be loaded: the answer alone can still be saved
    }
    openExport({
        what: thread ? { total: thread.items.length } : null,
        back: () => openPrompt(entry.id, { focusTitle: true }),
        load: async whole => whole && thread
            ? fetchInFull(thread.items.map(item => item.id),
                async id => ({ kind: 'prompt', ...(id === entry.id ? entry : await api.getPrompt(id)) }))
            : { items: [{ kind: 'prompt', ...entry }], missing: 0 },
    });
}

/** A PDF or web page of more than this many chats is more than a browser draws well: Markdown takes any number. */
const EXPORT_PAGE_MOST = 1000;

/** Export of the selected results (the whole search after "Select all"), fetched in full, in the order shown. */
function exportSelected() {
    const ids = selectedInOrder();
    if (!ids.length) return;
    const notes = state.view === 'notes';
    openExport({
        count: ids.length,
        noun: notes ? 'note' : 'chat',
        load: (whole, progress) => fetchInFull(ids, notes ? async id => ({ kind: 'note', ...await api.getNote(id) })
            : async id => ({ kind: 'prompt', ...await api.getPrompt(id) }), progress),
    });
}

// ---------------------------------------------------------------- wiring

function bind() {
    el.form.addEventListener('submit', e => {
        e.preventDefault();
        state.q = el.q.value;
        search();
    });
    el.q.addEventListener('input', debounce(() => {
        if (el.q.value === state.q) return;
        state.q = el.q.value;
        search();
    }, 300));
    for (const [control, key] of [[el.mode, 'mode'], [el.scope, 'scope'], [el.sort, 'sort'],
        [el.order, 'order'], [el.hlKind, 'kind'], [el.checklistShow, 'checklistShow'], [el.model, 'model'],
        [el.source, 'source'], [el.from, 'from'], [el.to, 'to']]) {
        control.addEventListener('change', () => {
            state[key] = control.value;
            if ((key === 'from' || key === 'to') && control.value) cal.goto = control.value.slice(0, 7);
            search();
        });
    }
    el.noteOrder.addEventListener('change', () => chooseNoteOrder(el.noteOrder.value));
    el.tidyBtn.addEventListener('click', () => {
        state.tidy = state.tidy ? null : { ...TIDY_DEFAULT };
        syncTidy();
        search();
    });
    el.tidyMost.addEventListener('change', () => {
        state.tidy = { ...state.tidy, most: Number(el.tidyMost.value) };
        search();
    });
    el.tidyQuiet.addEventListener('change', () => {
        state.tidy = { ...state.tidy, quiet: Number(el.tidyQuiet.value) };
        search();
    });
    el.tidyAll.addEventListener('click', selectAllTidy);
    el.tidyDelete.addEventListener('click', deleteTidy);
    el.tidyMove.addEventListener('click', moveTidy);
    el.calGrid.addEventListener('click', e => {
        const cell = e.target.closest('.cal-day');
        if (cell) pickDay(cell.dataset.date, e.shiftKey);
    });
    el.calGrid.addEventListener('keydown', onCalendarKey);
    el.calGrid.addEventListener('mouseover', e => showCalendarDay(e.target.closest('.cal-day')));
    el.calGrid.addEventListener('focusin', e => showCalendarDay(e.target.closest('.cal-day')));
    el.calGrid.addEventListener('mouseleave', () => showCalendarDay(el.calGrid.querySelector('.cal-day:focus')));
    el.calGrid.addEventListener('focusout', e => {
        if (!el.calGrid.contains(e.relatedTarget)) showCalendarDay(null);
    });
    el.calPrev.addEventListener('click', () => jumpCalendar(cal.data?.previous));
    el.calNext.addEventListener('click', () => jumpCalendar(cal.data?.next));
    el.manageTags.addEventListener('click', () => openTags());
    el.clear.addEventListener('click', () => {
        Object.assign(state, { model: '', source: '', tags: [], from: '', to: '', starred: false, contains: [],
            language: '' });
        syncControls();
        renderFacets();
        renderSidebar();
        search();
    });
    el.starred.addEventListener('change', () => {
        state.starred = el.starred.checked;
        syncSortChoices();
        renderSidebar();
        search();
    });
    el.workspaceList.addEventListener('click', onSidebarClick);
    el.notesList.addEventListener('click', onSidebarClick);
    el.savedList.addEventListener('click', onSavedClick);
    el.pinnedList.addEventListener('click', onPinnedClick);
    // the Pinned list in your own order: Alt+arrows, a drag with the mouse, and "Newest first"
    el.pinnedList.addEventListener('keydown', onPinnedKey);
    el.pinnedList.addEventListener('dragstart', onPinnedDragStart);
    el.pinnedList.addEventListener('dragover', onPinnedDragOver);
    el.pinnedList.addEventListener('drop', onPinnedDrop);
    el.pinnedList.addEventListener('dragend', endPinnedDrag);
    el.pinnedList.addEventListener('dragleave', e => {
        if (!el.pinnedList.contains(e.relatedTarget)) clearPinnedDrop();
    });
    el.pinnedNewest.addEventListener('click', pinnedNewestFirst);
    // the workspaces in your own order: Alt+arrows, a drag with the mouse, and "Back to A–Z"
    el.workspaceList.addEventListener('keydown', onWorkspaceKey);
    el.workspaceList.addEventListener('dragstart', onWorkspaceDragStart);
    el.workspaceList.addEventListener('dragover', onWorkspaceDragOver);
    el.workspaceList.addEventListener('drop', onWorkspaceDrop);
    el.workspaceList.addEventListener('dragend', endWorkspaceDrag);
    el.workspaceList.addEventListener('dragleave', e => {
        if (!el.workspaceList.contains(e.relatedTarget)) clearWorkspaceDrop();
    });
    el.workspacesAz.addEventListener('click', workspacesByName);
    // the sidebar's sections fold away from their headings
    document.querySelectorAll('.side-fold').forEach(b => b.addEventListener('click', toggleFold));
    el.templatesList.addEventListener('click', onTemplateClick);
    el.addTemplate.addEventListener('click', () => openTemplateForm());
    el.saveSearch.addEventListener('click', () => openSaveSearchForm());
    el.gather.addEventListener('click', () => openGatherForm());
    el.continueHighlights.addEventListener('click', () => continueHighlights());
    el.archivedNote.addEventListener('click', e => {
        const id = Number(e.target.closest('[data-restore-workspace]')?.dataset.restoreWorkspace);
        if (id) setArchived(state.workspaces.find(w => w.id === id), false);
    });
    el.aiHiddenNote.addEventListener('click', e => {
        const id = Number(e.target.closest('[data-show-workspace]')?.dataset.showWorkspace);
        if (id) setAiHidden(state.workspaces.find(w => w.id === id), false);
    });
    for (const list of [el.pinnedList, el.workspaceList, el.savedList, el.templatesList, el.notesList]) {
        list.addEventListener('keydown', e => {
            if (e.key !== 'Enter' || !e.target.classList.contains('side-item')) return;
            e.preventDefault(); // the Enter must not also land in a field of the popup the click opens
            e.target.click();
        });
    }
    el.addWorkspace.addEventListener('click', () => openWorkspaceForm());
    el.addNote.addEventListener('click', () => openNoteForm());
    el.addBtn.addEventListener('click', () => state.view === 'notes' ? openNoteForm() : openPromptForm());
    el.results.addEventListener('click', onResultsClick);
    // a checklist item ticked off anywhere: in the Checklists list, an open chat or a conversation on one page
    document.addEventListener('change', e => {
        if (e.target.matches?.('input[data-tick]')) tickItem(e.target);
    });
    el.selectPage.addEventListener('change', () => {
        if (el.selectPage.checked) {
            for (const item of state.result?.items ?? []) {
                state.selected.add(item.id);
                if (state.everything) takeIntoEverything(item.id);
            }
        } else { // unticking clears the whole selection, also one beyond this page
            state.selected = new Set();
            state.everything = null;
        }
        syncCardChecks();
        updateBulk();
    });
    el.exportSelected.addEventListener('click', exportSelected);
    el.continueSelected.addEventListener('click', continueSelected);
    el.moveSelected.addEventListener('click', moveSelected);
    el.tagSelected.addEventListener('click', tagSelected);
    el.compareSelected.addEventListener('click', compareSelected);
    el.deleteSelected.addEventListener('click', () => state.view === 'notes' ? deleteNotes([...state.selected])
        : state.everything ? deleteEverything() : deletePrompts([...state.selected]));
    el.selectAllBtn.addEventListener('click', () => {
        if (state.everything) {
            clearSelection();
            el.selectPage.focus(); // the line and its button are gone
        } else {
            selectEverything();
        }
    });
    el.modalClose.addEventListener('click', () => leaveModal());
    el.modalBack.innerHTML = ICONS.back;
    el.modalBack.title = MAC ? 'Back (\u2318[)' : 'Back (Alt+\u2190)';
    el.modalBack.addEventListener('click', () => history.back());
    // Back and Forward (the browser's buttons, Alt+Left and Alt+Right, a mouse's side buttons): places opened before
    window.addEventListener('popstate', onTravel);
    // a box or a form opening over the app's first page: an entry goes behind it, so Back closes it, not the app
    document.addEventListener('toggle', e => {
        if (e.target instanceof HTMLDialogElement && e.newState === 'open' && !(e.target === el.modal && modal.place)) {
            trailGuard();
        }
    }, true);
    // leaving the app (Back past its first page, a reload, closing the tab) with words not saved: the browser asks
    window.addEventListener('beforeunload', e => {
        if (!isDirty()) return;
        e.preventDefault();
        e.returnValue = '';
    });
    // a link to a chat (in a note of highlights) opens it here, over what was open: Back comes back to that
    document.addEventListener('click', e => {
        if (e.defaultPrevented || e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return;
        const link = e.target.closest?.('a[href]');
        const place = link ? chatLinkPlace(link.getAttribute('href'), location.origin) : null;
        if (!place) return;
        e.preventDefault();
        openPrompt(place.id, { highlightId: place.hl, focusTitle: true });
    });
    el.modalFull.addEventListener('click', toggleFullScreen);
    // Keep beside: what was kept, the panel's buttons, its edge, and Escape in it
    beside.kept = storedBeside();
    el.beside.addEventListener('click', onBesideClick);
    el.besideDivider.addEventListener('pointerdown', onBesideDrag);
    el.besideDivider.addEventListener('keydown', onBesideDividerKey);
    el.modal.addEventListener('keydown', onBesideEscape);
    window.addEventListener('resize', () => { if (besideShown()) placeBeside(); });
    wireListenBar();
    // a double-click on the title bar does the same, as on a desktop window
    el.modal.querySelector('.modal-head').addEventListener('dblclick', e => {
        if (!e.target.closest('button')) toggleFullScreen();
    });
    // Escape keeps the native dialog behaviour; only a form with unsaved edits asks first, and an open highlight note
    // or the "Highlight" bar over a selection closes before the popup does (escapeStep: also when it can't be stopped)
    el.modal.addEventListener('cancel', async e => {
        const step = escapeStep({ cancelable: e.cancelable, note: Boolean(hlUi.pop?.node.isConnected),
            bar: Boolean(hlUi.bar?.isConnected), back: Boolean(modal.escape), unsaved: isDirty() });
        if (step === 'keep') {
            modal.keep = { focus: document.activeElement, scroll: el.modalBody.scrollTop };
            return;
        }
        if (step === 'close, then back') {
            modal.after = modal.escape;
            return;
        }
        if (step !== 'close') e.preventDefault();
        if (step === 'note') {
            if (!noteUnsaved() || await confirmDialog('Discard the words you wrote in this note?', 'Discard note')) {
                closeHighlightNote({ focusMark: true });
            } else {
                hlUi.pop?.area.focus();
            }
        } else if (step === 'bar') {
            closeHighlightBar();
            window.getSelection()?.removeAllRanges();
        } else if (step === 'back') { // back where it came from, as its Back or Cancel does (asking first if edited)
            leaveModal(modal.escape);
        } else if (step === 'ask') {
            leaveModal();
        }
    });
    el.modal.addEventListener('close', () => {
        if (modal.keep) return keepOpen(); // closed all the same with words not saved: shown again, nothing cleared
        const after = modal.after; // going back where it came from, once closed
        modal.after = null;
        stopListening();
        modal.snapshot = null;
        modal.escape = null;
        if (!el.modal.open) { // closed with Escape: the history goes back to the list, as with Close
            modal.place = null;
            trailClosed();
        }
        // the list was drawn again while the window was open: the keyboard goes back to the same button in it (the
        // browser gives it back only to the very button that opened the window, gone with the old list)
        const back = modal.focusBack;
        const focused = document.activeElement;
        modal.focusBack = null;
        if (back && (!focused || focused === document.body || el.modal.contains(focused))) {
            document.querySelector(back)?.focus();
        }
        el.modalBody.replaceChildren();
        hlUi.bar = hlUi.pop = hlUi.chat = null;
        if (hlUi.changed) { // highlights made, changed or removed in the chat: the list shows them now
            hlUi.changed = false;
            if (state.view === 'highlights') runSearch();
        }
        after?.();
    });
    // the floating "Highlight" bar goes when its text scrolls; an open note follows its highlight
    el.modalBody.addEventListener('scroll', () => {
        closeHighlightBar();
        const marks = hlUi.pop ? marksOf(hlUi.pop.id) : [];
        if (marks.length) placeNear(hlUi.pop.node, unionRect(marks));
    }, true);
    el.modalBody.addEventListener('scroll', keepChatSpot, true); // a chat read (its answer scrolls in its own box)
    // a click elsewhere closes the note, unless it holds unsaved words
    el.modalBody.addEventListener('mousedown', e => {
        const pop = hlUi.pop;
        if (pop && !pop.node.contains(e.target) && pop.area.value === pop.original) closeHighlightNote();
    });
    document.addEventListener('selectionchange', () => {
        if (hlUi.bar && window.getSelection()?.isCollapsed) closeHighlightBar();
    });
    document.addEventListener('copy', copyWithTex);
    el.modal.addEventListener('mousedown', e => {
        if (e.target !== el.modal) return;
        const r = el.modal.getBoundingClientRect();
        if (e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom) leaveModal();
    });
    document.addEventListener('keydown', e => {
        const typing = ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName);
        // Ctrl+K (Cmd+K on a Mac), also while typing: Quick actions; pressed again, it closes
        if ((e.key.toLowerCase() === 'k' || e.code === 'KeyK') && (e.ctrlKey || e.metaKey) && !e.altKey && !e.shiftKey) {
            e.preventDefault();
            if (el.finder.open) closeFinder();
            else openFinder();
            return;
        }
        // ? or Ctrl+/: the keyboard shortcuts
        if ((e.key === '?' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey)
            || (e.key === '/' && (e.ctrlKey || e.metaKey) && !e.altKey)) {
            if (!document.querySelector('dialog[open][role="alertdialog"]')) {
                e.preventDefault();
                openShortcuts();
            }
            return;
        }
        // while the shortcuts or the box to pick a reminder's day are on top, a key does nothing to the popup under them
        if (document.querySelector('dialog.keys-sheet, dialog.remind-dialog')) return;
        // Ctrl+Z: what the toast on screen offers to undo (while typing, it undoes the typing)
        if (e.key.toLowerCase() === 'z' && (e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && !typing && undoAction) {
            e.preventDefault();
            undoAction();
        }
        // F6: the keys between the panel beside you and the chat
        if (e.key === 'F6' && !e.ctrlKey && !e.metaKey && !e.altKey && besideShown()) {
            e.preventDefault();
            switchBesideFocus();
            return;
        }
        // with the keys in the panel beside you, the chat's own keys (S, M, the arrows ...) leave the chat alone
        if (el.beside.contains(document.activeElement)) return;
        if (e.key === '/' && !typing && !document.querySelector('dialog[open]')) {
            e.preventDefault();
            el.q.focus();
        }
        // / in an open chat: find in its conversation
        if (e.key === '/' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const find = document.querySelector('dialog[open] .find-q, dialog[open] .read-filter');
            if (find) {
                e.preventDefault();
                find.closest('.toc-closed')?.querySelector('.read-toc-toggle')?.click(); // the outline opens first
                find.focus();
                find.select();
            }
        }
        if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !e.shiftKey) {
            const step = document.querySelector(`dialog[open] .thread [aria-keyshortcuts="${e.key}"]:not([disabled])`);
            if (step) {
                e.preventDefault();
                step.click();
            }
        }
        if (e.key.toLowerCase() === 's' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey) {
            const star = document.querySelector('dialog[open] .modal-foot .star-btn'); // an answer is open
            if (star) {
                e.preventDefault();
                star.click();
            }
        }
        // Alt+Up and Alt+Down (Option on a Mac) on a chat of the Starred list: move it; with Shift, to an end
        if ((e.key === 'ArrowUp' || e.key === 'ArrowDown') && e.altKey && !e.ctrlKey && !e.metaKey
            && !document.querySelector('dialog[open]')) {
            const card = document.activeElement?.closest?.('#results .card');
            const act = e.key === 'ArrowUp' ? 'star-up' : 'star-down';
            if (card?.querySelector(`[data-act="${act}"]`)) {
                e.preventDefault();
                orderMove(card, act, e.shiftKey, true, cardFocusSelector(document.activeElement, act));
            }
        }
        // M: move the open chat (or its conversation) to another workspace
        if (e.key.toLowerCase() === 'm' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const move = document.querySelector('dialog[open] .move-btn');
            if (move) {
                e.preventDefault();
                move.click();
            }
        }
        // C: compare the open chat's answer with the other answers to its question
        if (e.key.toLowerCase() === 'c' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const compare = document.querySelector('dialog[open] .compare-btn');
            if (compare) {
                e.preventDefault();
                compare.click();
            }
        }
        // N and P: the next and the previous difference between two compared answers
        if ((e.key.toLowerCase() === 'n' || e.key.toLowerCase() === 'p') && !typing && !e.ctrlKey && !e.metaKey
            && !e.altKey && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const step = document.querySelector(`dialog[open] .compare-steps:not([hidden]) [data-step="${
                e.key.toLowerCase() === 'n' ? 1 : -1}"]:not([disabled])`);
            if (step) {
                e.preventDefault();
                step.click();
            }
        }
        // N and P while a conversation is read on one page: the next and the previous question
        if ((e.key.toLowerCase() === 'n' || e.key.toLowerCase() === 'p') && !typing && !e.ctrlKey && !e.metaKey
            && !e.altKey && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const reading = document.querySelector('dialog[open] .reader');
            if (reading) {
                e.preventDefault();
                reading.dispatchEvent(new CustomEvent('reader-step', { detail: e.key.toLowerCase() === 'n' ? 1 : -1 }));
            }
        }
        // Q while a conversation is read on one page: only the questions, the answers folded away; again to show them
        if (e.key.toLowerCase() === 'q' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const fold = document.querySelector('dialog[open] .read-fold-all');
            if (fold) {
                e.preventDefault();
                fold.click();
            }
        }
        // C while a conversation is read on one page: a chapter at the question being read (or its chapter renamed)
        if (e.key.toLowerCase() === 'c' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const reading = document.querySelector('dialog[open] .reader');
            if (reading) {
                e.preventDefault();
                reading.dispatchEvent(new CustomEvent('reader-chapter'));
            }
        }
        // F2: name the question read on one page (or the one picked in its outline), else the open chat's question
        if (e.key === 'F2' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && !e.shiftKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const reading = document.querySelector('dialog[open] .reader');
            const naming = document.querySelector('dialog[open] [data-qname]:not([hidden])');
            if (reading) {
                e.preventDefault();
                reading.dispatchEvent(new CustomEvent('reader-name', { detail: document.activeElement }));
            } else if (naming) {
                e.preventDefault();
                naming.click();
            }
        }
        // R: the open chat's whole conversation on one page
        if (e.key.toLowerCase() === 'r' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const read = document.querySelector('dialog[open] .read-btn');
            if (read) {
                e.preventDefault();
                read.click();
            }
        }
        // B: the open answer or note, or the question read on one page, kept beside you in a panel at the side
        if (e.key.toLowerCase() === 'b' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && !e.shiftKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const reading = document.querySelector('dialog[open] .reader');
            const keep = document.querySelector('dialog[open] [data-keep-beside]');
            if (reading) {
                e.preventDefault();
                reading.dispatchEvent(new CustomEvent('reader-beside'));
            } else if (keep) {
                e.preventDefault();
                keep.click();
            }
        }
        // T: the conversation of the open chat, or the one read on one page, pinned to the top of the sidebar; again
        // to unpin it
        if (e.key.toLowerCase() === 't' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const pin = document.querySelector('dialog[open] .pin-btn[aria-keyshortcuts="T"]');
            if (pin) {
                e.preventDefault();
                pin.click();
            }
        }
        // L: remind me later, on a day to pick, of the open chat
        if (e.key.toLowerCase() === 'l' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const remind = document.querySelector('dialog[open] .remind-btn');
            if (remind) {
                e.preventDefault();
                remind.click();
            }
        }
        // H: highlight the text selected in the open chat
        if (e.key.toLowerCase() === 'h' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && el.modal.open) {
            const found = selectedPassage(hlUi.chat);
            if (found) {
                e.preventDefault();
                addHighlight(hlUi.chat, found, { focus: true });
            }
        }
        // D, O and X: mark the text selected in the open chat as a decision, an open question or a dead end
        const marking = { d: 'decision', o: 'question', x: 'dead_end' }[e.key.toLowerCase()];
        if (marking && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && el.modal.open) {
            const found = selectedPassage(hlUi.chat);
            if (found) {
                e.preventDefault();
                addHighlight(hlUi.chat, found, { focus: true, kind: marking });
            }
        }
        // A while a conversation is read on one page: set aside the question being read, or bring it back
        if (e.key.toLowerCase() === 'a' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const reading = document.querySelector('dialog[open] .reader');
            if (reading) {
                e.preventDefault();
                reading.dispatchEvent(new CustomEvent('reader-aside'));
            }
        }
        // A: ask about the text selected in the open chat, in a new chat in any AI tool
        if (e.key.toLowerCase() === 'a' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && el.modal.open
            && !e.defaultPrevented) {
            const found = selectedPassage(hlUi.chat);
            if (found) {
                e.preventDefault();
                askAbout(hlUi.chat, found);
            }
        }
        // K while a conversation is read on one page: read aloud from the question being read; again to pause
        if (e.key.toLowerCase() === 'k' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            const reading = document.querySelector('dialog[open] .reader');
            if (reading) {
                e.preventDefault();
                reading.dispatchEvent(new CustomEvent('reader-listen'));
            }
        }
        // K: the open answer read aloud, from the words selected in it or where it stopped; again to pause
        if (e.key.toLowerCase() === 'k' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && el.modal.open
            && hlUi.chat && !hlUi.chat.raw) {
            e.preventDefault();
            toggleListening(hlUi.chat);
        }
        // F: the popup full screen and back (not while a confirmation is on top of it)
        if (e.key.toLowerCase() === 'f' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && el.modal.open
            && !document.querySelector('dialog[open][role="alertdialog"]')) {
            e.preventDefault();
            toggleFullScreen();
        }
    });
}

/**
 * The sidebar's last entries: Sign in to sync (while this computer is signed out), Backup & restore, Connect your AI
 * tool, and a link to rate PromptBackup (it opens the website; the app itself sends nothing).
 */
function placeIcons() {
    const feedback = document.createElement('a');
    feedback.className = 'text-btn';
    feedback.href = 'https://promptbackups.com/feedback';
    feedback.target = '_blank';
    feedback.rel = 'noopener noreferrer';
    feedback.title = 'Rate PromptBackup on promptbackups.com (opens your browser)';
    feedback.textContent = 'Give feedback';
    const signIn = button('Sign in to sync', 'text-btn', () => signInFromSidebar(location.hostname), {
        'data-sign-in': '', title: 'Copy your chats and notes to a PromptBackup Cloud account (beta). '
            + 'Nothing is uploaded until you confirm.',
    });
    signIn.hidden = true; // until the server says this computer is signed out
    const connect = button('Connect your AI tool', 'text-btn', () => openConnect(), {
        'data-connect': '', title: 'The MCP settings and saving instruction for your AI tool',
    });
    el.sideFooter.append(signIn, button('Backup & restore', 'text-btn', () => openBackupDialog(), { 'data-backup': '' }),
        connect, feedback);
    offerSignIn(signIn);
}

/** True in the hosted edition, which has accounts and none of the features about this PC's folders. */
let cloudEdition = false;
/** True where the Windows setup installed this PromptBackup, so that its Start menu items exist. */
let windowsSetup = false;

/**
 * The words for where something is kept or worked out. The cloud edition does both on the server, so it never says
 * that it is done on this PC (libraryNotes does the same for the prompt library).
 */
function placeNotes(cloud) {
    return cloud ? {
        aiReads: keepDays => `The list is kept in your cloud account for ${keepDays} days.`,
        year: 'counted from your cloud account',
        recap: 'Counted from your cloud account.',
        credit: 'Counted by PromptBackup Cloud',
        chapters: 'worked out from its words',
    } : {
        aiReads: keepDays => `The list stays on this computer and keeps ${keepDays} days.`,
        year: 'counted on this PC',
        recap: 'Counted on this PC: nothing was sent anywhere.',
        credit: 'Counted on my PC by PromptBackup',
        chapters: 'worked out on this PC from its words',
    };
}

async function readEdition() {
    try {
        const res = await fetch('/actuator/info', { headers: { Accept: 'application/json' } });
        const info = await res.json();
        cloudEdition = info.app?.edition === 'cloud';
        windowsSetup = info.windowsSetup === true;
    } catch {
        return; // not reachable: the health check says so
    }
    if (!cloudEdition) return;
    showCloudFooter(el.sideFooter);
    refreshAll();
}

/**
 * The sidebar's last entries in the cloud: the account and the website, in place of the buttons for this PC (Sign in to
 * sync, Connect your AI tool, Backup & restore). Give feedback stays.
 */
function showCloudFooter(footer, page = document) {
    const link = (text, href) => Object.assign(page.createElement('a'),
        { className: 'text-btn', href, textContent: text });
    footer.querySelectorAll('button').forEach(entry => entry.remove());
    footer.prepend(link('Your account', '/profile.html'));
    footer.append(link('PromptBackup website', 'https://promptbackups.com'));
}

// ---------------------------------------------------------------- Connect your AI tool (settings: connect-tools.js)

/** A text of connect-tools.js as HTML: escaped, its `backticks` as code. */
const withCode = text => escapeHtml(text).replace(/`([^`]+)`/g, '<code>$1</code>');

/** The page's frame: the tool to pick, whether its connection was tested, and where its guide goes. */
function connectShellHtml(tools) {
    return `<div class="connect">
        <p>Pick your AI tool, add PromptBackup to its MCP settings, then add the instruction that makes it save every
            turn. A tool that runs elsewhere, such as a cloud agent or another computer, cannot reach a
            <code>localhost</code> address.</p>
        <div class="form-row"><label for="connect-tool">AI tool</label>
            <select id="connect-tool" aria-describedby="connect-tested">${tools.map(t =>
                `<option value="${escapeHtml(t.id)}">${escapeHtml(t.name)}</option>`).join('')}</select></div>
        <p class="connect-tested" id="connect-tested" role="status"></p>
        <div class="connect-guide" id="connect-guide"></div>
        <p class="sr-only" id="connect-said" role="status"></p></div>`;
}

/** One tool's settings, saving instruction, check and notes. Each Copy button names what it copies. */
function connectGuideHtml(guide) {
    const name = escapeHtml(guide.id === 'other' ? 'your tool' : guide.name);
    const block = (key, where, text, what) => `<p class="connect-where">${withCode(where)}</p>
        <div class="connect-block"><pre class="connect-code"><code>${escapeHtml(text)}</code></pre>
        <button type="button" class="btn btn-outline btn-sm" data-connect-copy="${key}"><span
            class="copy-word">Copy</span><span class="sr-only"> ${what}</span></button></div>`;
    return `<h3>1. Add PromptBackup to ${name}</h3>
        ${guide.merge.settings ? `<p>${withCode(guide.merge.settings)}</p>` : ''}
        ${guide.settings.map((s, i) => `<h4>${withCode(s.title)}</h4>${block(i, s.where, s.text,
            `settings for ${name}: ${escapeHtml(s.title)}`)}`).join('')}
        <h3>2. Add the saving instruction</h3>
        <p>${withCode(guide.merge.instruction)}</p>
        ${block('instruction', guide.instruction.where, guide.instruction.text, `saving instruction for ${name}`)}
        <h3>3. Check it</h3>
        <ol>${guide.check.map(step => `<li>${withCode(step)}</li>`).join('')}</ol>
        ${guide.notes.length ? `<h3>Good to know</h3>
        <ul>${guide.notes.map(note => `<li>${withCode(note)}</li>`).join('')}</ul>` : ''}`;
}

/** What a Copy button copies, exactly: a settings block by its number, or the saving instruction. */
function connectCopyText(guide, key) {
    return key === 'instruction' ? guide.instruction.text : guide.settings[Number(key)].text;
}

function selectToCopy(code) {
    getSelection().selectAllChildren(code);
    toast(`The browser didn’t allow copying: the text is selected, copy it with ${MAC ? 'Cmd' : 'Ctrl'}+C`, 'error');
}

/**
 * Copies with the browser's older command, where there is no clipboard API (a page on plain http from another
 * computer): the block is selected and the copy is given exactly this text. False where that is refused too; the block
 * then stays selected, to be copied by hand.
 */
function copyByCommand(text, code, { page = document, selection = getSelection() } = {}) {
    selection.selectAllChildren(code);
    const give = event => {
        event.clipboardData.setData('text/plain', text);
        event.preventDefault();
        event.stopImmediatePropagation();
    };
    page.addEventListener('copy', give, true);
    try {
        const copied = page.execCommand('copy');
        if (copied) selection.removeAllRanges();
        return copied;
    } catch {
        return false;
    } finally {
        page.removeEventListener('copy', give, true);
    }
}

/** Copies one block of the connect page exactly and says "Copied" where a screen reader hears it. */
async function copyConnect(button, text, code, said, { write = s => navigator.clipboard.writeText(s),
    command = copyByCommand, later = setTimeout, fail = selectToCopy } = {}) {
    try {
        await write(text);
    } catch {
        if (!command(text, code)) return fail(code);
    }
    const word = button.querySelector('.copy-word');
    word.textContent = 'Copied';
    button.classList.add('copied');
    said.textContent = ''; // emptied first, so the same word is read again
    later(() => { said.textContent = 'Copied'; }, 50);
    clearTimeout(button.copiedTimer);
    button.copiedTimer = later(() => {
        word.textContent = 'Copy';
        button.classList.remove('copied');
    }, 1500);
}

/** "Connect your AI tool": pick a tool, copy its settings and saving instruction, see how to check it. */
function openConnect() {
    const page = fragment(connectShellHtml(CONNECT_TOOLS));
    const select = page.querySelector('#connect-tool');
    const tested = page.querySelector('#connect-tested');
    const box = page.querySelector('#connect-guide');
    const said = page.querySelector('#connect-said');
    let guide;
    const show = () => {
        guide = connectGuide(select.value, { server: location.origin, windowsSetup });
        tested.textContent = `${guide.tested.label}. ${guide.tested.detail}`;
        tested.dataset.connected = String(guide.tested.connected);
        box.innerHTML = connectGuideHtml(guide);
        said.textContent = '';
    };
    select.addEventListener('change', show);
    box.addEventListener('click', event => {
        const copy = event.target.closest('[data-connect-copy]');
        if (copy) {
            copyConnect(copy, connectCopyText(guide, copy.dataset.connectCopy),
                copy.closest('.connect-block').querySelector('code'), said);
        }
    });
    show();
    openModal({ title: 'Connect your AI tool', body: page, foot: [button('Close', 'btn btn-primary', closeModal)] });
    select.focus();
}

// ---------------------------------------------------------------- the light and the dark theme

/** Where the theme picked with the top bar's moon is kept on this PC (theme.js reads it before the page is drawn). */
const THEME_KEY = 'promptbackup.theme';
const DARK_QUERY = '(prefers-color-scheme: dark)';
/** The colour a browser may paint around the page, per theme: the top bar's. */
const THEME_COLOURS = { light: '#00796b', dark: '#0b3f39' };

/** The theme to show: the one picked here, else the computer's (anything else stored counts as nothing picked). */
function themeFor(choice, systemDark) {
    if (choice === 'dark' || choice === 'light') return choice;
    return systemDark ? 'dark' : 'light';
}

/**
 * What the moon keeps when pressed with {@code shown} on screen: the other theme, or nothing (null) when the other
 * theme is the computer's anyway, so the page follows the computer again from then on.
 */
function nextThemeChoice(shown, systemDark) {
    const other = shown === 'dark' ? 'light' : 'dark';
    return other === (systemDark ? 'dark' : 'light') ? null : other;
}

/** The theme picked here; also kept in memory, for a browser whose storage is switched off. */
let themeChoice = null;

function systemDark() {
    return typeof matchMedia === 'function' && matchMedia(DARK_QUERY).matches;
}

function storedTheme() {
    try {
        return localStorage.getItem(THEME_KEY);
    } catch {
        return null; // storage switched off: the computer's theme
    }
}

/** Shows the picked theme, else the computer's, with the moon pressed while it is dark. */
function applyTheme() {
    const theme = themeFor(themeChoice, systemDark());
    document.documentElement.dataset.theme = theme;
    el.themeBtn.setAttribute('aria-pressed', String(theme === 'dark'));
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', THEME_COLOURS[theme]);
}

/** The moon (and Quick actions): the other theme, kept while it differs from the computer's. */
function switchTheme() {
    themeChoice = nextThemeChoice(document.documentElement.dataset.theme, systemDark());
    try {
        if (themeChoice) localStorage.setItem(THEME_KEY, themeChoice);
        else localStorage.removeItem(THEME_KEY);
    } catch {
        // storage switched off: the theme lasts until the page is loaded again
    }
    applyTheme();
}

/** The moon in the top bar; the page also follows the computer's theme, and a switch made in another tab. */
function bindTheme() {
    themeChoice = storedTheme();
    el.themeBtn.innerHTML = ICONS.moon;
    el.themeBtn.addEventListener('click', switchTheme);
    if (typeof matchMedia === 'function') matchMedia(DARK_QUERY).addEventListener('change', applyTheme);
    window.addEventListener('storage', e => {
        if (e.key !== THEME_KEY && e.key !== null) return;
        themeChoice = storedTheme();
        applyTheme();
    });
    applyTheme();
}

// ---------------------------------------------------------------- the sidebar: hidden on request, over a narrow window

/** Where "sidebar hidden" is kept on this PC (theme.js reads it before the page is drawn, so it never flashes). */
const SIDEBAR_KEY = 'promptbackup.sidebar';
/**
 * Narrower than this (a window beside an AI tool, or a page zoomed in), the list takes the whole width and the
 * sidebar opens over it from the top bar's button; styles.css uses the same width.
 */
const SIDEBAR_NARROW = '(max-width: 900px)';

/** Whether what this PC keeps hides the sidebar in a wide window: only the word theme.js looks for. */
function sidebarHiddenFor(stored) {
    return stored === 'hidden';
}

/**
 * The sidebar button for the window's width: in a wide window the sidebar stays beside the list unless it was
 * hidden; in a narrow one it waits behind the button until opened, whatever was picked for a wide window.
 */
function sidebarButton({ narrow, hidden, open }) {
    const shown = narrow ? open : !hidden;
    return { expanded: shown, title: shown ? 'Hide the sidebar' : 'Show the sidebar' };
}

/**
 * Whether a click on a sidebar entry closes the sidebar opened over a narrow window: a place does (the list behind
 * shows it), a popup does not (closing the popup comes back to the sidebar), nor do the buttons beside an entry.
 */
function closesSidebar(data, onButton) {
    return !onButton && !data.template && !data.secrets && !data.recap;
}

/** Hidden: picked for a wide window, kept on this PC. Open: over a narrow window, until a place is picked. */
const sidebarUi = { hidden: false, open: false };

function narrowWindow() {
    return typeof matchMedia === 'function' && matchMedia(SIDEBAR_NARROW).matches;
}

function storedSidebar() {
    try {
        return localStorage.getItem(SIDEBAR_KEY);
    } catch {
        return null; // storage switched off: shown
    }
}

/**
 * Names the place on screen in the top bar, as the sidebar marks it (shown only while the sidebar is out of sight);
 * a workspace's or a notebook's notes say so, as their names are the same as the workspaces'.
 */
function showPlace() {
    const active = el.sidebar.querySelector('.side-item[aria-current="true"]');
    const name = active?.querySelector('.name')?.textContent ?? '';
    el.sidePlace.textContent = active && el.notesList.contains(active) && active.dataset.ws ? `Notes › ${name}` : name;
}

/** Whether the sidebar is on screen now (Quick actions offers the other). */
function sidebarShown() {
    return sidebarButton({ narrow: narrowWindow(), ...sidebarUi }).expanded;
}

/**
 * Shows the sidebar as picked for the window's width. Open over a narrow window, the page behind it is out of reach
 * (inert: no clicks, no keys, not read out) until it closes.
 */
function applySidebar() {
    const narrow = narrowWindow();
    const root = document.documentElement;
    if (sidebarUi.hidden) root.dataset.sidebar = 'hidden';
    else delete root.dataset.sidebar;
    const open = narrow && sidebarUi.open;
    root.classList.toggle('side-open', open);
    for (const part of [el.topbar, el.banner, el.pausedBanner, el.main]) part.inert = open;
    const { expanded, title } = sidebarButton({ narrow, ...sidebarUi });
    el.sideToggle.setAttribute('aria-expanded', String(expanded));
    el.sideToggle.title = title;
}

/** Opens the sidebar over a narrow window, the keys on the place on screen (else on Close). */
function openSidebar() {
    trailGuard(); // over the first page too, Back closes it
    sidebarUi.open = true;
    applySidebar();
    (el.sidebar.querySelector('.side-item[aria-current]') ?? el.sideClose).focus();
}

/** Closes the sidebar opened over a narrow window; the keys go back to its button. */
function closeSidebar() {
    if (!sidebarUi.open) return;
    sidebarUi.open = false;
    applySidebar();
    el.sideToggle.focus();
}

/** The sidebar button (and Quick actions): opens it over a narrow window, else hides or shows it, kept on this PC. */
function switchSidebar() {
    if (narrowWindow()) return sidebarUi.open ? closeSidebar() : openSidebar();
    sidebarUi.hidden = !sidebarUi.hidden;
    try {
        if (sidebarUi.hidden) localStorage.setItem(SIDEBAR_KEY, 'hidden');
        else localStorage.removeItem(SIDEBAR_KEY);
    } catch {
        // storage switched off: hidden until the page is loaded again
    }
    applySidebar();
}

/** The sidebar button in the top bar, Close and the shade over a narrow window, and a choice made in another tab. */
function bindSidebar() {
    sidebarUi.hidden = sidebarHiddenFor(storedSidebar());
    el.sideToggle.innerHTML = ICONS.sidebar;
    el.sideToggle.addEventListener('click', switchSidebar);
    el.sideClose.addEventListener('click', closeSidebar);
    el.sideScrim.addEventListener('click', closeSidebar);
    // the entry's own list has gone there already (this is its parent): the list behind shows the place picked
    el.sidebar.addEventListener('click', e => {
        const item = e.target.closest('.side-item');
        if (sidebarUi.open && item && closesSidebar(item.dataset, Boolean(e.target.closest('.side-actions')))) {
            closeSidebar();
        }
    });
    // Escape closes it, unless a popup is open over it (the popup closes first)
    document.addEventListener('keydown', e => {
        if (e.key !== 'Escape' || !sidebarUi.open || document.querySelector('dialog[open]')) return;
        e.preventDefault();
        closeSidebar();
    });
    if (typeof matchMedia === 'function') {
        matchMedia(SIDEBAR_NARROW).addEventListener('change', () => {
            const narrow = narrowWindow();
            // zoomed in with the keys in the sidebar: they go to its button instead of nowhere
            if (narrow && el.sidebar.contains(document.activeElement)) el.sideToggle.focus();
            if (!narrow) sidebarUi.open = false; // wide again: beside the list (or hidden, as picked)
            applySidebar();
        });
    }
    window.addEventListener('storage', e => {
        if (e.key !== SIDEBAR_KEY && e.key !== null) return;
        sidebarUi.hidden = sidebarHiddenFor(storedSidebar());
        applySidebar();
    });
    applySidebar();
}

// ---------------------------------------------------------------- Quick actions (Ctrl+K) and keyboard shortcuts

/** Every key the app answers to, for the "Keyboard shortcuts" sheet (aria-keyshortcuts names; a test keeps it whole). */
const SHORTCUTS = [
    { where: 'Anywhere', keys: [
        { keys: ['Control+K'], what: 'Quick actions: go to any place, filter or action by typing its name' },
        { keys: ['/'], what: 'Search' },
        { keys: ['?', 'Control+/'], what: 'These keyboard shortcuts' },
        { keys: ['Control+Z'], what: 'Undo, while a message offers it' },
        { keys: ['Escape'], what: 'Close the popup on top, or the sidebar opened over a narrow window' },
        { keys: ['Alt+ArrowLeft', 'Alt+ArrowRight'], mac: ['Control+[', 'Control+]'],
            what: 'Back or forward through the chats, notes and lists you opened, as the browser\'s own buttons do' },
    ] },
    { where: 'In the Starred list', keys: [
        { keys: ['Alt+ArrowUp', 'Alt+ArrowDown'],
            what: 'Move the chat up or down in your order; with Shift, to the top or the bottom' },
    ] },
    { where: 'In the Pinned list of the sidebar', keys: [
        { keys: ['Alt+ArrowUp', 'Alt+ArrowDown'],
            what: 'Move the pinned conversation up or down; with Shift, to the top or the bottom' },
    ] },
    { where: 'In the workspaces of the sidebar', keys: [
        { keys: ['Alt+ArrowUp', 'Alt+ArrowDown'],
            what: 'Move the workspace up or down in your order; with Shift, to the top or the bottom' },
    ] },
    { where: 'In an open chat', keys: [
        { keys: ['S'], what: 'Star the answer, or remove its star' },
        { keys: ['M'], what: 'Move the chat to another workspace' },
        { keys: ['C'], what: 'Compare the answer with the other answers to its question' },
        { keys: ['H'], what: 'Highlight the words you selected' },
        { keys: ['D'], what: 'Mark the words you selected as a decision' },
        { keys: ['O'], what: 'Mark the words you selected as an open question' },
        { keys: ['X'], what: 'Mark the words you selected as a dead end: tried or ruled out' },
        { keys: ['A'], what: 'Ask about the words you selected, in a new chat in any AI tool' },
        { keys: ['K'],
            what: 'Read the answer aloud, from the words you selected or where you stopped; again to pause' },
        { keys: ['F'], what: 'Full screen, and back' },
        { keys: ['ArrowLeft', 'ArrowRight'], what: 'The question before or after it in its conversation' },
        { keys: ['/'], what: 'Find in this conversation: every question and answer of it' },
        { keys: ['R'], what: 'Read its whole conversation on one page' },
        { keys: ['B'], what: 'Keep the answer beside you, in a panel at the side, while you read on' },
        { keys: ['L'], what: 'Remind me: pick the day to come back to this chat' },
        { keys: ['T'], what: 'Pin its conversation to the top of the sidebar, or unpin it' },
        { keys: ['F2'], what: 'Name the question, or rename it: a short name, listed in place of its first words' },
    ] },
    { where: 'Finding in a conversation', keys: [
        { keys: ['Enter'], what: 'The next question with the words' },
        { keys: ['Shift+Enter'], what: 'The question before, with the words' },
        { keys: ['Escape'], what: 'Clear the words; pressed again, close the chat' },
    ] },
    { where: 'Reading a conversation', keys: [
        { keys: ['N', 'P'], what: 'The next or the previous question' },
        { keys: ['Q'], what: 'Questions only: every answer folded away; again to show the answers' },
        { keys: ['C'], what: 'Start a chapter at the question you are reading, or rename its chapter' },
        { keys: ['F2'], what: 'Name the question you are reading, or the one picked in the outline; or rename it' },
        { keys: ['A'], what: 'Set aside the question you are reading, folded away also next time, or bring it back' },
        { keys: ['T'], what: 'Pin the conversation to the top of the sidebar, or unpin it' },
        { keys: ['K'], what: 'Read the conversation aloud from the question you are reading, or from the words you '
            + 'selected; again to pause' },
        { keys: ['/'], what: 'Filter the questions of the outline' },
        { keys: ['B'], what: 'Keep the answer you are reading beside you, in a panel at the side' },
    ] },
    { where: 'With an answer or a note kept beside you', keys: [
        { keys: ['B'], what: 'Keep the open answer or note there instead; on the one kept, go into the panel' },
        { keys: ['F6'], what: 'Move between the panel and the chat' },
        { keys: ['Escape'], what: 'Close the panel: while in it, or while it covers a narrow window' },
        { keys: ['ArrowLeft', 'ArrowRight'],
            what: 'On the line at its edge: make the panel wider or narrower; with Shift, faster' },
    ] },
    { where: 'Comparing two answers', keys: [
        { keys: ['N', 'P'], what: 'The next or the previous difference' },
    ] },
    { where: 'Writing', keys: [
        { keys: ['Control+Enter'], what: 'Save the note, or copy the filled-in prompt or the message for a new chat' },
    ] },
    { where: 'In the calendar', keys: [
        { keys: ['ArrowLeft', 'ArrowRight'], what: 'The day before or after' },
        { keys: ['ArrowUp', 'ArrowDown'], what: 'The week before or after' },
        { keys: ['PageUp', 'PageDown'], what: 'The month before or after' },
        { keys: ['Home', 'End'], what: 'The first or the last day of the week' },
        { keys: ['Enter', 'Space'], what: 'Pick the day; with Shift, a range of days' },
    ] },
    { where: 'In Quick actions', keys: [
        { keys: ['ArrowUp', 'ArrowDown'], what: 'Choose' },
        { keys: ['Enter'], what: 'Go there, or do it' },
    ] },
    { where: 'In the prompt library', keys: [
        { keys: ['ArrowUp', 'ArrowDown'], what: 'The same button of the prompt above or below' },
        { keys: ['Home', 'End'], what: 'The same button of the first or the last prompt' },
        { keys: ['Escape'], what: 'Clear the search; pressed again, close the library. In a prompt opened from it '
            + '(Use or Edit): back to the library' },
    ] },
];

const KEY_CAPS = { Control: 'Ctrl', Escape: 'Esc', ArrowLeft: '\u2190', ArrowRight: '\u2192', ArrowUp: '\u2191',
    ArrowDown: '\u2193', PageUp: 'Page Up', PageDown: 'Page Down' };
const MAC = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform ?? '');

const MAC_KEYS = { Control: '\u2318', Alt: '\u2325' }; // Cmd and Option

/** A key or a combination of keys (aria-keyshortcuts names) as the keyboard shows it; a Mac says Cmd and Option. */
function keyCaps(keys, mac = false) {
    return keys.split('+').map(key => (mac && MAC_KEYS[key]) || (KEY_CAPS[key] ?? key));
}

/** Keys as <kbd> caps: a combination joined by +; alternatives side by side, or with "or" when one is a combination. */
function keysHtml(keys, mac = false) {
    const caps = keys.map(k => keyCaps(k, mac).map(cap => `<kbd>${escapeHtml(cap)}</kbd>`).join('+'));
    return caps.join(keys.some(k => k.includes('+')) ? ' or ' : ' ');
}

/** The "Keyboard shortcuts" sheet: for each place, a table of its keys and what they do. */
function shortcutsHtml(mac = false) {
    return SHORTCUTS.map((group, i) => `<h3 class="keys-where" id="keys-where-${i}">${escapeHtml(group.where)}</h3>
        <table class="keys-table" aria-labelledby="keys-where-${i}"><tbody>${group.keys.map(k => `<tr>
            <th scope="row">${keysHtml(mac && k.mac ? k.mac : k.keys, mac)}</th>
            <td>${escapeHtml(k.what)}</td></tr>`).join('')}</tbody></table>`)
        .join('');
}

/** Text for matching (no accents, lower case), with where each of its characters came from, and where the text ends. */
function finderFold(text) {
    let folded = '';
    const at = [];
    let index = 0;
    for (const char of String(text ?? '')) {
        const plain = char.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
        folded += plain;
        for (let k = 0; k < plain.length; k++) at.push(index);
        index += char.length;
    }
    at.push(index);
    return { folded, at };
}

/** Where a typed word is in folded text: at the start of a word if it is there, else inside one; null if nowhere. */
function findTyped(folded, word) {
    let inside = null;
    for (let at = folded.indexOf(word); at !== -1; at = folded.indexOf(word, at + 1)) {
        if (at === 0 || !/[\p{L}\p{N}]/u.test(folded[at - 1])) return { at, start: true };
        inside ??= { at, start: false };
    }
    return inside;
}

/**
 * How the words typed in Quick actions match an entry (null: one of them is in neither its name nor its extra words).
 * Each word found at the start of a word of the name counts 4, at the start of an extra word 3, inside a word of the
 * name 2, inside an extra word 1. Strong: every word was found at the start of a word. Ranges: what to mark in the name.
 */
function finderMatch(query, { label, words = '' }) {
    const name = finderFold(label);
    const extra = finderFold(words).folded;
    let score = 0;
    let strong = true;
    const ranges = [];
    for (const word of finderFold(query).folded.split(/\s+/).filter(Boolean)) {
        const inName = findTyped(name.folded, word);
        const inWords = findTyped(extra, word);
        if (!inName && !inWords) return null;
        score += inName?.start ? 4 : inWords?.start ? 3 : inName ? 2 : 1;
        strong &&= Boolean(inName?.start || inWords?.start);
        if (inName && (inName.start || !inWords?.start)) {
            ranges.push([name.at[inName.at], name.at[inName.at + word.length]]);
        }
    }
    ranges.sort((a, b) => a[0] - b[0] || a[1] - b[1]);
    const merged = [];
    for (const [start, end] of ranges) {
        const last = merged.at(-1);
        if (last && start < last[1]) last[1] = Math.max(last[1], end);
        else merged.push([start, end]);
    }
    return { score, strong, ranges: merged };
}

/** An entry's name with the parts the typed words matched in bold; the name is text, never markup. */
function finderLabelHtml(label, ranges) {
    let html = '';
    let at = 0;
    for (const [start, end] of ranges) {
        html += `${escapeHtml(label.slice(at, start))}<mark class="finder-match">${escapeHtml(label.slice(start, end))}</mark>`;
        at = end;
    }
    return html + escapeHtml(label.slice(at));
}

/** Entries Quick actions lists for typed words at most, besides the search for them. */
const FINDER_LIMIT = 50;

/**
 * What Quick actions lists. Nothing typed: every entry not kept for typing (typedOnly), in the given order. Typed: the
 * entries all the words match, at most FINDER_LIMIT, best first (equal ones in the given order): those found at the
 * start of words, then {@code search} (the words searched in the list on screen), then those found inside words. The
 * group's name counts as one of an entry's extra words.
 */
function finderResults(entries, query, search = null) {
    if (!query.trim()) return entries.filter(entry => !entry.typedOnly).map(entry => ({ entry, ranges: [] }));
    const found = [];
    entries.forEach((entry, order) => {
        const match = finderMatch(query, { label: entry.label, words: `${entry.words ?? ''} ${entry.group ?? ''}` });
        if (match) found.push({ entry, order, ...match });
    });
    found.sort((a, b) => Number(b.strong) - Number(a.strong) || b.score - a.score || a.order - b.order);
    const shown = found.slice(0, FINDER_LIMIT);
    const results = shown.map(({ entry, ranges }) => ({ entry, ranges }));
    if (search) results.splice(shown.filter(f => f.strong).length, 0, { entry: search, ranges: [] });
    return results;
}

/** The date filter's quick picks: an id and its name. */
const DATE_PICKS = [['today', 'Today'], ['yesterday', 'Yesterday'], ['last-7-days', 'Last 7 days'],
    ['last-30-days', 'Last 30 days'], ['this-month', 'This month'], ['last-month', 'Last month'],
    ['this-year', 'This year']];

/** The From and To dates (yyyy-mm-dd) of a quick pick, counted from today ({@code today}, this PC's day). */
function datePick(pick, today) {
    const month = `${today.slice(0, 7)}-01`;
    switch (pick) {
        case 'today': return { from: today, to: today };
        case 'yesterday': return { from: shiftDay(today, -1), to: shiftDay(today, -1) };
        case 'last-7-days': return { from: shiftDay(today, -6), to: today };
        case 'last-30-days': return { from: shiftDay(today, -29), to: today };
        case 'this-month': return { from: month, to: today };
        case 'last-month': return { from: shiftMonth(month, -1), to: shiftDay(month, -1) };
        case 'this-year': return { from: `${today.slice(0, 4)}-01-01`, to: today };
        default: return { from: '', to: '' };
    }
}

/**
 * Everything Quick actions offers for what is on screen ({@code s}: a snapshot of the app, see finderSnapshot): the
 * open popup's buttons first, then the places of the sidebar, the filters of the list on screen, what can be made,
 * backup and import, and help. Each entry: group, label, action, extra words, a hint, its keys, typedOnly (listed only
 * when typed words find it).
 */
function finderEntries(s) {
    const entries = [];
    const add = (group, label, action, more = {}) => entries.push({ group, label, action, words: '', hint: '', keys: '',
        icon: '', typedOnly: false, ...more });
    for (const button of s.windowActions) {
        add(s.windowTitle, button.name, { press: button.index }, { keys: button.keys ?? '', words: 'this popup' });
    }
    add('Go to', 'All workspaces', { go: { view: 'prompts', ws: '' } }, { words: 'all chats answers everything home' });
    add('Go to', 'Conversations', { go: { view: 'conversations', ws: '' } }, {
        words: 'conversation list names titles sessions threads library history', icon: 'conversation' });
    add('Go to', 'Starred', { go: { view: 'prompts', ws: '', starred: '1' } }, { words: 'favorites favourites stars',
        icon: 'star' });
    add('Go to', 'Reminders', { go: { view: 'reminders', ws: '' } }, {
        words: 'remind reminder later come back follow up snooze due', hint: s.remindersDue ? `${s.remindersDue} due` : '',
        icon: 'bell' });
    if (s.checklists > 0) {
        add('Go to', 'Checklists', { go: { view: 'checklists', ws: '' } }, {
            words: 'checklist to do todo task tasks tick off done steps plan list',
            hint: s.checklistsOpen ? `${s.checklistsOpen.toLocaleString('en-US')} left` : 'all done',
            icon: 'checklist' });
    }
    if (s.suggestions > 0) {
        add('Go to', 'Suggestions', { go: { view: 'suggestions', ws: '' } }, {
            words: 'suggested changes ai tidy up organise organize sort clean up review approve',
            hint: `${s.suggestions} to review`, icon: 'idea' });
    }
    add('Go to', 'Read by AI tools', { go: { view: 'ai-reads', ws: '' } }, {
        words: 'what did ai tools read see saw seen used looked at searched opened accessed mcp claude copilot log '
            + 'history privacy audit activity',
        hint: s.aiReads ? plural(s.aiReads, 'read') : '', icon: 'aiShown' });
    add('Go to', 'Code', { go: { view: 'code', ws: '' } }, { words: 'code library snippets blocks',
        icon: 'code' });
    add('Go to', 'Highlights', { go: { view: 'highlights', ws: '' } }, {
        words: 'marks marked passages decisions open questions dead ends', icon: 'highlight' });
    add('Go to', 'Prompt library', { library: true }, {
        words: 'prompts templates reuse saved slash commands favourites favorites tags',
        hint: s.templates?.length ? plural(s.templates.length, 'prompt') : '', icon: 'template' });
    if (s.chats > 0) {
        add('Go to', `Your ${s.year}`, { open: 'recap' }, { words: 'year recap review stats look back', icon: 'year' });
    }
    if (s.secrets > 0) {
        add('Go to', 'Keys and passwords', { open: 'secrets' }, { words: 'secrets api keys tokens',
            hint: plural(s.secrets, 'finding'), icon: 'key' });
    }
    add('Go to', 'Recently deleted', { go: { view: 'trash', ws: '' } }, { words: 'trash bin deleted restore undelete',
        hint: s.trash ? plural(s.trash, 'chat') : '', icon: 'trash' });
    add('Go to', 'All notes', { go: { view: 'notes', ws: '' } }, { words: 'my notes notebooks' });
    // the conversations pinned to the top, by name: each opens where it was being read
    for (const p of s.pinned ?? []) {
        add('Pinned', pinnedName(p), { pinned: p.firstId }, { words: 'pinned top conversation',
            hint: [p.workspace, plural(p.questions, 'question')].join(' · '), icon: 'top' });
    }
    for (const w of s.workspaces) {
        add('Workspaces', w.name, { go: { view: 'prompts', ws: String(w.id) } }, {
            words: `workspace project${w.archivedAt ? ' archived' : ''}${w.aiHiddenAt ? ' hidden private ai tools' : ''}`,
            hint: [w.archivedAt && 'archived', w.aiHiddenAt && 'hidden from AI tools', plural(w.promptCount, 'chat')]
                .filter(Boolean).join(' · ') });
    }
    // the workspace on screen: out of the sidebar's list, or back in it
    const here = WORKSPACE_VIEWS.includes(s.view) ? s.workspaces.find(w => w.id === s.workspaceId) : null;
    if (here) {
        add('Workspaces', here.archivedAt ? `Restore "${here.name}" to the list` : `Archive "${here.name}"`,
            { archive: here.id, on: !here.archivedAt }, here.archivedAt
                ? { words: 'unarchive bring back sidebar list', icon: 'restore' }
                : { words: 'hide tidy sidebar list out of the way old finished done', icon: 'archive' });
        // and whether the AI tools connected to PromptBackup may read it
        add('Workspaces', here.aiHiddenAt ? `Let AI tools read "${here.name}"` : `Hide "${here.name}" from AI tools`,
            { aiHidden: here.id, on: !here.aiHiddenAt }, here.aiHiddenAt
                ? { words: 'ai tools mcp claude copilot unhide show allow read', icon: 'aiShown' }
                : { words: 'ai tools mcp claude copilot private privacy keep away secret personal', icon: 'aiHidden' });
    }
    for (const w of s.workspaces.filter(w => w.noteCount > 0)) {
        add('Notes', `Notes in ${w.name}`, { go: { view: 'notes', ws: String(w.id) } }, { words: 'my notes notebooks',
            hint: plural(w.noteCount, 'note'), icon: 'folder', typedOnly: true });
    }
    for (const saved of s.savedSearches) add('Saved searches', saved.name, { saved: saved.id }, { icon: 'search' });
    for (const t of s.templates) {
        add('Prompt library', t.name, { template: t.id }, { words: 'prompt library reuse fill in templates',
            icon: 'template' });
    }
    // the highlights, the bin and the conversations list have none
    const filters = !['highlights', 'trash', 'conversations'].includes(s.view);
    if (filters) {
        for (const [pick, label] of DATE_PICKS) {
            const { from, to } = datePick(pick, s.today);
            add('Filters', label, { dates: pick }, { words: 'date day when from to',
                hint: from === to ? from : `${from} to ${to}` });
        }
    }
    if (s.view === 'prompts' || s.view === 'code') {
        add('Filters', s.starred ? 'Not only starred' : 'Starred only', { starred: !s.starred }, { words: 'star' });
    }
    if (s.view === 'prompts') {
        toolNames(s.sources.map(t => t.source)).forEach((name, i) => add('Filters', `AI tool: ${name}`,
            { source: s.sources[i].source }, { words: 'app source',
                hint: s.sources[i].count == null ? '' : plural(s.sources[i].count, 'chat') }));
        for (const model of s.models) add('Filters', `Model: ${model}`, { model }, { typedOnly: true });
    }
    if (s.view === 'prompts' || s.view === 'notes') {
        for (const { tag, count } of s.tags) {
            add('Filters', `Tag: ${tag}`, { tag }, { typedOnly: true,
                hint: count == null ? '' : plural(count, s.view === 'notes' ? 'note' : 'chat') });
        }
    }
    if (filters && s.filtersOn) add('Filters', 'Clear filters', { clear: true }, { words: 'reset remove all' });
    add('Create', 'Add a prompt and response', { create: 'chat' }, { words: 'new add chat answer by hand' });
    add('Create', 'New note', { create: 'note' }, { words: 'add write' });
    add('Create', 'New workspace', { create: 'workspace' }, { words: 'add project' });
    add('Create', 'New prompt in the library', { create: 'template' }, { words: 'add prompt reuse templates',
        hint: libraryFull(s.templates ?? []) ? 'the library is full' : '' });
    add('Tags', 'Manage tags', { open: 'tags' }, { words: 'tags labels rename merge delete remove tidy clean up' });
    if (!cloudEdition) add('Set up', 'Connect your AI tool', { open: 'connect' }, {
        words: `mcp server settings instruction add integrate ide editor agent ${
            CONNECT_TOOLS.map(tool => tool.name).join(' ')}` });
    if (!cloudEdition) add('Backup and import', 'Backup & restore', { open: 'backup' }, { words: 'export download restore copy' });
    if (!cloudEdition) add('Backup and import', 'Import a ChatGPT or Claude export', { open: 'import-chats' },
        { words: 'zip json conversations file' });
    if (!cloudEdition) add('Backup and import', 'Import from Claude Code', { open: 'claude-code' }, { words: 'sessions jsonl folder kept automatically hook' });
    if (!cloudEdition) add('Backup and import', 'Import from VS Code (GitHub Copilot)', { open: 'copilot' },
        { words: 'copilot vscode chats sessions folder workspace' });
    add('Appearance', s.theme === 'dark' ? 'Light theme' : 'Dark theme', { theme: 'switch' },
        { words: 'dark mode light mode night day theme colours colors look', icon: 'moon' });
    add('Appearance', s.sidebar ? 'Hide the sidebar' : 'Show the sidebar', { sidebar: 'switch' }, {
        words: 'side bar panel menu workspaces navigation collapse expand narrow window zoom room wider', icon: 'sidebar' });
    add('Help', 'Keyboard shortcuts', { open: 'shortcuts' }, { keys: '?', words: 'keys keyboard hotkeys help' });
    return entries;
}

/** Names for buttons whose words only make sense beside them (their key says which). */
const KEYED_ACTIONS = { ArrowLeft: 'Previous question in this conversation',
    ArrowRight: 'Next question in this conversation', N: 'Next difference', P: 'Previous difference',
    R: 'Read the whole conversation on one page' };

/** What Quick actions calls a button of the open popup: its words without the symbols around them. */
function actionName({ text = '', label = '', keys = '', pressed = null }) {
    if (keys === 'S' && pressed !== null) return pressed ? 'Remove the star' : 'Star this answer';
    if (keys === 'Q' && pressed !== null) return pressed ? 'Show the answers' : 'Questions only';
    if (keys === 'K' && pressed !== null) return pressed ? 'Stop listening' : 'Listen';
    if (KEYED_ACTIONS[keys]) return KEYED_ACTIONS[keys];
    return (label || text).replace(/\s+/g, ' ').replace(/^[^\p{L}\p{N}]+/u, '').replace(/[^\p{L}\p{N}\u2026)]+$/u, '');
}

/** What the search at the end of Quick actions looks through: the list on screen. */
const SEARCH_NOUNS = { prompts: 'chats', notes: 'notes', code: 'code', highlights: 'highlights',
    trash: 'deleted chats' };
/** Quick actions while open: the popup's buttons it offers, its entries, what it lists and the one picked. */
const finder = { buttons: [], entries: [], results: [], active: -1 };

/**
 * The open popup's buttons in the order Quick actions lists them ({place: 'foot' | 'body' | 'head', danger}): the
 * footer's, those beside the text that have a key, full screen, and last the ones that delete.
 */
function windowOrder(buttons) {
    const rank = b => (b.danger ? 3 : { foot: 0, body: 1, head: 2 }[b.place] ?? 1);
    return buttons.map((b, i) => ({ b, i })).sort((x, y) => rank(x.b) - rank(y.b) || x.i - y.i).map(({ b }) => b);
}

/** The open popup's buttons Quick actions offers: its footer's, full screen, and those with a key of their own. */
function windowButtons() {
    if (!el.modal.open) return [];
    const found = [];
    const take = (selector, place) => el.modal.querySelectorAll(selector).forEach(button => {
        if (button.disabled || !button.getClientRects().length || button.getAttribute('aria-keyshortcuts') === 'H') return;
        found.push({ button, place, danger: button.classList.contains('btn-danger') });
    });
    take('.modal-head .full', 'head');
    take('.modal-body button[aria-keyshortcuts]', 'body');
    take('.beside [data-beside-close]', 'body');
    take('.modal-foot button', 'foot');
    return windowOrder(found).map(f => f.button);
}

/** What is on screen, for finderEntries. */
function finderSnapshot() {
    const actions = finder.buttons.map((b, index) => {
        const keys = b.getAttribute('aria-keyshortcuts') ?? '';
        return { index, keys, name: actionName({ text: b.textContent, label: b.getAttribute('aria-label') ?? '', keys,
            pressed: b.hasAttribute('aria-pressed') ? b.getAttribute('aria-pressed') === 'true' : null }) };
    });
    return {
        view: state.view, starred: state.starred, year: recapYear(), today: localDay(),
        filtersOn: Boolean(state.model || state.source || state.tags.length || state.from || state.to || state.starred
            || state.contains.length || state.language),
        chats: state.workspaces.reduce((n, w) => n + w.promptCount, 0),
        secrets: state.secrets?.count ?? 0, trash: state.trash?.count ?? 0, remindersDue: state.reminders?.due ?? 0,
        suggestions: state.suggestions?.count ?? 0, aiReads: state.aiReads?.count ?? 0, workspaceId: state.workspaceId,
        checklists: state.checklists?.total ?? 0, checklistsOpen: state.checklists?.open ?? 0,
        workspaces: state.workspaces, savedSearches: state.savedSearches, templates: state.templates,
        pinned: state.pinned?.items ?? [],
        sources: state.facets.sources ?? [], models: state.facets.models ?? [], tags: state.facets.tags ?? [],
        windowTitle: el.modal.open ? el.modalTitle.textContent : '',
        windowActions: actions.filter(a => a.name && a.name !== 'Close' && a.name !== 'Cancel'),
        theme: document.documentElement.dataset.theme, sidebar: sidebarShown(),
    };
}

function openFinder() {
    if (el.finder.open || document.querySelector('dialog[open][role="alertdialog"]')) return;
    closeSidebar(); // open over a narrow window: Quick actions takes over, and closing it lands on the sidebar button
    finder.buttons = windowButtons();
    finder.entries = finderEntries(finderSnapshot());
    el.finderQ.value = '';
    renderFinder();
    el.finder.showModal();
    el.finderQ.focus();
}

function closeFinder() {
    if (el.finder.open) el.finder.close();
}

/** What an entry is, when typed words list entries of every kind together. */
const FINDER_KINDS = { Workspaces: 'Workspace', 'Saved searches': 'Saved search', 'Prompt library': 'Prompt',
    Filters: 'Filter' };

/**
 * One listed entry: its icon, its name with what matched in bold, a hint, what it is (while typed words list every
 * kind together) and its key. A screen reader hears the name, the hint and the kind, and is told the key.
 */
function finderOptionHtml({ entry, ranges }, index, typed, mac = MAC) {
    const kind = typed ? FINDER_KINDS[entry.group] ?? entry.group : '';
    const name = [entry.label, entry.hint, kind].filter(Boolean).join(', ');
    const keys = entry.keys ? ` aria-keyshortcuts="${escapeHtml(entry.keys)}"` : '';
    return `<div class="finder-item" role="option" id="finder-${index}" data-index="${index}" aria-selected="false"
        aria-label="${escapeHtml(name)}"${keys}><span class="finder-icon">${ICONS[entry.icon] ?? ''}</span>`
        + `<span class="finder-label">${finderLabelHtml(entry.label, ranges)}</span>`
        + (entry.hint ? `<span class="finder-hint">${escapeHtml(entry.hint)}</span>` : '')
        + (kind ? `<span class="finder-kind">${escapeHtml(kind)}</span>` : '')
        + (entry.keys ? `<span class="finder-keys">${keysHtml([entry.keys], mac)}</span>` : '') + '</div>';
}

/** Lists what the typed words find: grouped while nothing is typed, else best first with each entry's group. */
function renderFinder() {
    const q = el.finderQ.value.trim();
    const noun = SEARCH_NOUNS[state.view] ?? 'chats';
    const search = q ? { group: '', label: `Search ${noun} for \u201c${q}\u201d`, action: { search: q }, words: '',
        hint: '', keys: '', icon: 'search' } : null;
    finder.results = finderResults(finder.entries, q, search);
    let html = '';
    let group = null;
    finder.results.forEach((result, i) => {
        if (!q && result.entry.group !== group) {
            if (group !== null) html += '</div>';
            group = result.entry.group;
            html += `<div role="group" aria-labelledby="finder-group-${i}"><div class="finder-group" id="finder-group-${i}">${
                escapeHtml(group)}</div>`;
        }
        html += finderOptionHtml(result, i, Boolean(q));
    });
    if (group !== null) html += '</div>';
    el.finderList.innerHTML = html;
    el.finderList.scrollTop = 0;
    const found = finder.results.length - (search ? 1 : 0);
    el.finderStatus.textContent = !q ? '' : found ? plural(found, 'match', 'matches')
        : `No place or action matches: Enter searches the ${noun}`;
    setFinderActive(finder.results.length ? 0 : -1);
}

/** Picks a listed entry (aria-activedescendant: the typing stays in the box); scroll: bring it into view. */
function setFinderActive(index, scroll = true) {
    el.finderList.querySelector(`#finder-${finder.active}`)?.setAttribute('aria-selected', 'false');
    finder.active = index;
    const option = index >= 0 ? el.finderList.querySelector(`#finder-${index}`) : null;
    if (!option) {
        el.finderQ.removeAttribute('aria-activedescendant');
        return;
    }
    option.setAttribute('aria-selected', 'true');
    el.finderQ.setAttribute('aria-activedescendant', option.id);
    if (scroll) option.scrollIntoView({ block: 'nearest' });
}

function onFinderKey(e) {
    const count = finder.results.length;
    if (e.isComposing || !count) return;
    const steps = { ArrowDown: 1, ArrowUp: -1, PageDown: 8, PageUp: -8 };
    if (e.key in steps) {
        e.preventDefault();
        const step = steps[e.key];
        setFinderActive(Math.abs(step) === 1 ? (finder.active + step + count) % count
            : Math.max(0, Math.min(count - 1, finder.active + step)));
    } else if (e.key === 'Enter') {
        e.preventDefault();
        runFinder(finder.active);
    }
}

/**
 * Does what a listed entry says. A button of the open popup is pressed there; the shortcuts open over it; anything
 * else happens in the list behind, so the popup closes first (asking before it drops unsaved words).
 */
function runFinder(index) {
    const result = finder.results[index];
    if (!result) return;
    closeFinder();
    const action = result.entry.action;
    if (action.press !== undefined) return finder.buttons[action.press]?.click();
    if (action.open === 'shortcuts') return openShortcuts();
    const run = () => Promise.resolve().then(() => finderAction(action)).catch(e => toast(e.message, 'error'));
    if (el.modal.open) return leaveModal(() => {
        // the browser says "close" a moment after close(), and the popup is emptied then: an action that opens a
        // popup of its own has to wait for that, or what it put there goes too
        el.modal.addEventListener('close', run, { once: true });
        closeModal();
    });
    return run();
}

function finderAction(a) {
    if (a.go) return goTo(a.go);
    if (a.archive !== undefined) return setArchived(state.workspaces.find(w => w.id === a.archive), a.on);
    if (a.aiHidden !== undefined) return setAiHidden(state.workspaces.find(w => w.id === a.aiHidden), a.on);
    if (a.saved !== undefined) {
        const saved = state.savedSearches.find(s => s.id === a.saved);
        return saved && applySavedSearch(saved);
    }
    if (a.pinned !== undefined) {
        const pinned = state.pinned?.items?.find(p => p.firstId === a.pinned);
        return pinned && openPinned(pinned);
    }
    if (a.library) return openLibrary();
    if (a.template !== undefined) {
        const template = state.templates.find(t => t.id === a.template);
        return template && openTemplate(template);
    }
    const opens = { recap: () => openRecap(), secrets: () => openSecrets(), backup: () => openBackupDialog(),
        tags: () => openTags(), connect: () => openConnect(),
        'claude-code': () => openBackupAt('[data-choose-code]'), 'import-chats': () => openBackupAt('[data-chats-file]'),
        copilot: () => openBackupAt('[data-choose-copilot]') };
    if (a.open) return opens[a.open]?.();
    const creates = { chat: () => openPromptForm(), note: () => openNoteForm(), workspace: () => openWorkspaceForm(),
        template: () => openTemplateForm() };
    if (a.create) return creates[a.create]?.();
    if (a.theme) {
        // typed, not clicked: say what changed (a screen reader does not see it)
        switchTheme();
        return toast(document.documentElement.dataset.theme === 'dark' ? 'Dark theme on' : 'Light theme on');
    }
    if (a.sidebar) {
        switchSidebar(); // over a narrow window it opens with the keys in it, which says enough
        return narrowWindow() ? undefined : toast(sidebarUi.hidden ? 'Sidebar hidden' : 'Sidebar shown');
    }
    if (a.search !== undefined) {
        state.q = a.search;
        syncControls();
        return search();
    }
    // a filter of the list on screen
    if (a.dates) {
        Object.assign(state, datePick(a.dates, localDay()));
        cal.goto = state.to.slice(0, 7); // the calendar shows the month the pick ends in
    }
    if (a.source !== undefined) state.source = a.source;
    if (a.model !== undefined) state.model = a.model;
    if (a.tag !== undefined && !state.tags.includes(a.tag)) state.tags = [...state.tags, a.tag];
    if (a.starred !== undefined) state.starred = a.starred;
    if (a.clear) {
        Object.assign(state, { model: '', source: '', tags: [], from: '', to: '', starred: false, contains: [],
            language: '' });
    }
    syncControls();
    renderFacets();
    renderSidebar();
    return search();
}

/** The "Keyboard shortcuts" sheet, over whatever is open; Escape, Close or a click beside it closes it. */
function openShortcuts() {
    if (document.querySelector('dialog.keys-sheet')) return;
    const dialog = document.createElement('dialog');
    dialog.className = 'modal narrow keys-sheet';
    dialog.setAttribute('aria-labelledby', 'keys-title');
    dialog.innerHTML = `<header class="modal-head"><h2 id="keys-title">Keyboard shortcuts</h2>
        <button type="button" class="icon-btn close" aria-label="Close" autofocus>\u00d7</button></header>
        <div class="modal-body keys-body">${shortcutsHtml(MAC)}</div>`;
    dialog.querySelector('.close').addEventListener('click', () => dialog.close());
    dialog.addEventListener('mousedown', e => {
        if (e.target === dialog) dialog.close();
    });
    dialog.addEventListener('close', () => dialog.remove());
    document.body.append(dialog);
    dialog.showModal();
}

/** Quick actions' box and list, and its button in the top bar (Cmd+K on a Mac). */
function bindFinder() {
    if (MAC) {
        el.finderBtn.setAttribute('aria-keyshortcuts', 'Meta+K');
        el.finderBtn.querySelector('kbd').textContent = '\u2318K';
    }
    el.finderBtn.addEventListener('click', openFinder);
    el.finderQ.addEventListener('input', renderFinder);
    el.finderQ.addEventListener('keydown', onFinderKey);
    el.finderList.addEventListener('mousedown', e => e.preventDefault()); // the typing goes on in the box
    el.finderList.addEventListener('mousemove', e => {
        const option = e.target.closest('[role="option"]');
        if (option && Number(option.dataset.index) !== finder.active) setFinderActive(Number(option.dataset.index), false);
    });
    el.finderList.addEventListener('click', e => {
        const option = e.target.closest('[role="option"]');
        if (option) runFinder(Number(option.dataset.index));
    });
    el.finder.addEventListener('mousedown', e => {
        if (e.target === el.finder) closeFinder(); // beside the box
    });
}

// ---------------------------------------------------------------- your year ("Your 2026 in AI chats")

/** The recap's names and dates: its sentences are English, like the rest of the app's words. */
const RECAP_MONTHS = Array.from({ length: 12 }, (_, m) => new Intl.DateTimeFormat('en-US',
    { month: 'long', timeZone: 'UTC' }).format(Date.UTC(2026, m, 1)));
const RECAP_WEEKDAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
const RECAP_DATE = new Intl.DateTimeFormat('en-US',
    { weekday: 'long', month: 'long', day: 'numeric', year: 'numeric', timeZone: 'UTC' });
const RECAP_DAY = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric', timeZone: 'UTC' });
const RECAP_MONTH_DAY = new Intl.DateTimeFormat('en-US', { month: 'long', day: 'numeric', timeZone: 'UTC' });
/** A moment of the year on this PC's clock (the first question). */
const RECAP_LOCAL_DAY = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric' });

/** The year "Your year" opens on: all through January the year that just ended (the one people look back on), else this one. */
function recapYear(now = new Date()) {
    return now.getMonth() === 0 ? now.getFullYear() - 1 : now.getFullYear();
}

/** How the year compares with the one before it, in words; '' when that year had no chats to compare with. */
function recapChange(total, before, year) {
    if (!before) return '';
    const last = year - 1;
    const percent = Math.round((total - before) * 100 / before);
    if (percent === 0) return `as many as in ${last}`;
    if (total >= 2 * before) return `${Number((total / before).toFixed(1))} times as many as in ${last}`;
    return percent > 0 ? `${percent}% more than in ${last}` : `${-percent}% fewer than in ${last}`;
}

/** Where the most chats are: the first of the highest values; -1 when there are none. */
function recapPeak(values) {
    let peak = -1;
    values.forEach((value, i) => {
        if (value > 0 && (peak < 0 || value > values[peak])) peak = i;
    });
    return peak;
}

/** A bar's length in percent of the longest: 0 draws nothing, anything more at least 2, so that it shows. */
function barShare(value, max) {
    if (!value || !max) return 0;
    return Math.max(2, Math.round(value * 100 / max));
}

function hourText(hour) {
    return `${hour % 12 || 12}:00 ${hour < 12 ? 'AM' : 'PM'}`;
}

/** The days to count the days with chats against: up to today while the year lasts, else all of them. */
function daysSoFar(year, now = new Date()) {
    const day = 86_400_000;
    if (year !== now.getFullYear()) return { days: (Date.UTC(year + 1, 0, 1) - Date.UTC(year, 0, 1)) / day, soFar: false };
    return { days: Math.round((Date.UTC(year, now.getMonth(), now.getDate()) - Date.UTC(year, 0, 1)) / day) + 1,
        soFar: true };
}

/** What picking a number of the recap shows in the list: the chats behind it, as a fresh search without words. */
function recapSearch(recap, pick) {
    const year = String(recap.year).padStart(4, '0');
    const search = { view: 'prompts', workspaceId: recap.workspaceId ?? null };
    const wholeYear = { from: `${year}-01-01`, to: `${year}-12-31` };
    if (pick.month !== undefined) {
        const month = String(pick.month + 1).padStart(2, '0');
        const last = new Date(Date.UTC(recap.year, pick.month + 1, 0)).getUTCDate();
        return { ...search, from: `${year}-${month}-01`, to: `${year}-${month}-${String(last).padStart(2, '0')}` };
    }
    if (pick.day) return { ...search, from: pick.day, to: pick.day };
    if (pick.from) return { ...search, from: pick.from, to: pick.to };
    if (pick.workspaceId) return { ...search, ...wholeYear, workspaceId: pick.workspaceId };
    if (pick.model) return { ...search, ...wholeYear, model: pick.model };
    if (pick.source) return { ...search, ...wholeYear, source: pick.source };
    if (pick.tag) return { ...search, ...wholeYear, tags: [pick.tag] };
    return { ...search, ...wholeYear, starred: true };
}

/** The year's AI tools by their names ({name, count, source}: the name to show, the id to search by). */
function recapTools(tools) {
    const names = toolNames(tools.map(tool => tool.name));
    return tools.map((tool, i) => ({ name: names[i], count: tool.count, source: tool.name }));
}

function andList(items) {
    return items.length < 2 ? items.join('') : `${items.slice(0, -1).join(', ')} and ${items.at(-1)}`;
}

function recapCounts(items) {
    return items.map(item => `${item.name} (${item.count.toLocaleString('en-US')})`).join(', ');
}

/**
 * The year in a few lines to paste anywhere: numbers, AI tools, models and topics, never a question or a workspace
 * name (they can tell more than someone means to share).
 */
function recapSummary(recap, cloud = cloudEdition) {
    const lines = [`My ${recap.year} in AI chats`];
    const change = recapChange(recap.total, recap.previousYearTotal, recap.year);
    lines.push(`${plural(recap.total, 'chat')} on ${plural(recap.activeDays, 'day')}${change ? `, ${change}` : ''}`);
    const run = recap.longestStreak;
    if (run?.days > 1) {
        lines.push(`Longest run: ${run.days} days in a row, ${RECAP_MONTH_DAY.format(utcDay(run.from))} to `
            + RECAP_MONTH_DAY.format(utcDay(run.to)));
    }
    if (recap.busiestDay) {
        lines.push(`Busiest day: ${RECAP_DATE.format(utcDay(recap.busiestDay.date))} `
            + `(${plural(recap.busiestDay.count, 'chat')})`);
    }
    const month = recapPeak(recap.months);
    if (month >= 0) lines.push(`Busiest month: ${RECAP_MONTHS[month]} (${plural(recap.months[month], 'chat')})`);
    const hour = recapPeak(recap.hours);
    if (hour >= 0) {
        lines.push(`Most chats around ${hourText(hour)}, and on ${RECAP_WEEKDAYS[recapPeak(recap.weekdays)]}s`);
    }
    if (recap.tools.length) lines.push(`AI tools: ${recapCounts(recapTools(recap.tools))}`);
    if (recap.models.length) {
        const more = recap.modelCount - recap.models.length;
        lines.push(`Models: ${recapCounts(recap.models)}${more > 0 ? `, and ${more} more` : ''}`);
    }
    if (recap.topics.length) lines.push(`Topics: ${recap.topics.map(topic => topic.name).join(', ')}`);
    if (recap.code?.blocks > 0) {
        const { blocks, languages, languageCount } = recap.code;
        const most = languages.slice(0, 3).map(language => languageName(language.name));
        lines.push(`Code: ${plural(blocks, 'code block')}${languageCount
            ? ` in ${plural(languageCount, 'language')}${most.length ? `, most in ${andList(most)}` : ''}` : ''}`);
    }
    const kept = [];
    if (recap.starred) kept.push(`starred ${plural(recap.starred, 'chat')}`);
    if (recap.highlights) kept.push(`made ${plural(recap.highlights, 'highlight')}`);
    if (kept.length) {
        const line = kept.join(' and ');
        lines.push(line.charAt(0).toUpperCase() + line.slice(1));
    }
    lines.push(placeNotes(cloud).credit);
    return lines.join('\n');
}

/** "Your year" while it is open: the year and workspace on screen, and what the server counted for them. */
const recapView = { year: null, workspaceId: null, data: null };

/**
 * Opens "Your 2026 in AI chats" (the year and workspace given; from the sidebar: the year people look back on, every
 * workspace). Moving to another year or workspace keeps the old numbers on screen, dimmed, until the new ones are in;
 * {@code focus} ('prev', 'next', 'where') puts the keyboard back where it was.
 */
async function openRecap({ year = recapYear(), workspaceId = null, focus = null } = {}) {
    const shown = el.modal.open ? el.modalBody.querySelector('.recap') : null;
    shown?.setAttribute('aria-busy', 'true');
    let recap;
    try {
        recap = await api.recap({ year, workspaceId });
    } catch (e) {
        shown?.removeAttribute('aria-busy');
        return toast(e.message, 'error');
    }
    Object.assign(recapView, { year, workspaceId, data: recap });
    const note = document.createElement('span');
    note.className = 'recap-note muted small';
    note.textContent = placeNotes(cloudEdition).recap;
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    const copy = button('Copy summary', 'btn btn-outline', () => copyRecap(recap));
    const picture = button('Make a picture', 'btn btn-outline', () => openRecapPicture());
    const close = button('Close', 'btn btn-primary', closeModal);
    openModal({ title: `Your ${recap.year} in AI chats`, body: fragment(recapHtml(recap, new Date())),
        foot: [note, spacer, ...(recap.total ? [copy, picture] : []), close] });
    const root = el.modalBody.querySelector('.recap');
    root.addEventListener('click', onRecapClick);
    root.addEventListener('change', onRecapWhere);
    root.addEventListener('keydown', onRecapKey);
    root.addEventListener('pointerover', onRecapPoint);
    root.addEventListener('focusin', onRecapPoint);
    root.addEventListener('pointerout', onRecapLeave);
    root.addEventListener('focusout', onRecapLeave);
    const where = root.querySelector('.recap-where select');
    // at the first or the last year with chats, the other way is the one left to go
    if (focus === 'picture') picture.focus(); // back from the picture
    else if (focus) {
        (root.querySelector(`[data-dir="${focus}"]`) ?? (focus === 'where' ? null : root.querySelector('.recap-nav'))
            ?? where).focus();
    }
}

function recapHtml(recap, now) {
    const options = state.workspaces.map(w => `<option value="${w.id}"${w.id === recap.workspaceId ? ' selected' : ''}>`
        + `${escapeHtml(w.name)}</option>`).join('');
    const nav = (year, dir) => (year == null ? '<span></span>'
        : `<button type="button" class="btn btn-outline btn-sm recap-nav" data-year="${year}" data-dir="${dir}">`
            + `${dir === 'prev' ? `‹ ${year}` : `${year} ›`}</button>`);
    const bar = `<div class="recap-bar">${nav(recap.previousYear, 'prev')}
        <label class="recap-where">Workspace <select class="form-field" name="recap-workspace">
            <option value="">All workspaces</option>${options}</select></label>
        ${nav(recap.nextYear, 'next')}</div>`;
    if (!recap.total) {
        return `<div class="recap">${bar}<p class="recap-empty">No chats were saved in ${recap.year}`
            + `${recap.workspaceId ? ' in this workspace' : ''}.</p></div>`;
    }
    const change = recapChange(recap.total, recap.previousYearTotal, recap.year);
    const hero = `<div class="recap-hero"><p class="recap-total"><span class="recap-number">`
        + `${recap.total.toLocaleString('en-US')}</span> <span class="recap-unit">${recap.total === 1 ? 'chat' : 'chats'}`
        + ` with AI in ${recap.year}</span></p>${change ? `<p class="recap-change">${change}</p>` : ''}</div>`;
    return `<div class="recap">${bar}${hero}${recapFacts(recap, now)}
        <section class="recap-section"><h3 class="recap-h">Month by month</h3>${recapMonths(recap)}</section>
        <section class="recap-section"><h3 class="recap-h">When you chat</h3><div class="recap-when">
            ${recapColumns(recap.hours, h => hourText(h), 'Chats per hour of the day', 'hours',
                peak => `Most around ${hourText(peak)}`)}
            ${recapColumns(recap.weekdays, d => RECAP_WEEKDAYS[d], 'Chats per day of the week', 'weekdays',
                peak => `Most on ${RECAP_WEEKDAYS[peak]}s`)}</div></section>
        <div class="recap-grid">${recapLists(recap)}</div>
        ${recapMoments(recap)}</div>`;
}

/** A button that shows the chats behind a number (its pick goes to recapSearch). */
function recapPick(pick, html, className = 'recap-link') {
    return `<button type="button" class="${className}" data-pick="${escapeHtml(JSON.stringify(pick))}">${html}</button>`;
}

function recapFacts(recap, now) {
    const span = daysSoFar(recap.year, now);
    const facts = [`<span><span class="recap-fact-value">${plural(recap.activeDays, 'day')}</span> with chats</span>`
        + `<span class="recap-fact-note">of ${span.days.toLocaleString('en-US')}${span.soFar ? ' so far' : ''}</span>`];
    const run = recap.longestStreak;
    if (run?.days > 1) {
        facts.push(recapPick({ from: run.from, to: run.to },
            `<span class="recap-fact-value">${run.days} days in a row</span>`)
            + `<span class="recap-fact-note">${RECAP_MONTH_DAY.format(utcDay(run.from))} to `
            + `${RECAP_MONTH_DAY.format(utcDay(run.to))}</span>`);
    }
    if (recap.busiestDay) {
        facts.push(recapPick({ day: recap.busiestDay.date },
            `<span class="recap-fact-value">${RECAP_DAY.format(utcDay(recap.busiestDay.date))}</span>`)
            + `<span class="recap-fact-note">busiest day: ${plural(recap.busiestDay.count, 'chat')}</span>`);
    }
    if (recap.starred) {
        facts.push(recapPick({ starred: true },
            `<span class="recap-fact-value">${plural(recap.starred, 'starred chat')}</span>`)
            + (recap.highlights ? `<span class="recap-fact-note">and ${plural(recap.highlights, 'highlight')}</span>` : ''));
    } else if (recap.highlights) {
        facts.push(`<span class="recap-fact-value">${plural(recap.highlights, 'highlight')}</span>`
            + '<span class="recap-fact-note">in the year’s chats</span>');
    }
    return `<ul class="recap-facts">${facts.map(fact => `<li class="recap-fact">${fact}</li>`).join('')}</ul>`;
}

/** Twelve columns, one per month: each one shows that month's chats; the arrow keys move between them. */
function recapMonths(recap) {
    const max = Math.max(...recap.months);
    const peak = recapPeak(recap.months);
    const columns = recap.months.map((count, m) => {
        const tip = `${RECAP_MONTHS[m]}: ${plural(count, 'chat')}`;
        return `<button type="button" class="recap-col${m === peak ? ' peak' : ''}" data-pick="${escapeHtml(
            JSON.stringify({ month: m }))}" data-tip="${tip}" aria-label="${tip}" tabindex="${m === Math.max(peak, 0)
            ? 0 : -1}"><span class="col-track"><span class="col-bar" style="height:${barShare(count, max)}%">`
            + `</span></span><span class="col-label" aria-hidden="true">${RECAP_MONTHS[m].slice(0, 3)}</span></button>`;
    }).join('');
    const most = `Most in ${RECAP_MONTHS[peak]}: ${plural(recap.months[peak], 'chat')}`;
    return `<figure class="recap-chart"><div class="recap-cols recap-months" role="group"
        aria-label="Chats per month: pick a month to see its chats">${columns}</div>
        <figcaption class="recap-readout" data-default="${most}">${most}</figcaption></figure>`;
}

/** Columns to look at, not to pick: the hours of the day, the days of the week. */
function recapColumns(values, name, label, kind, mostText) {
    const max = Math.max(...values);
    const peak = recapPeak(values);
    const columns = values.map((count, i) => {
        const tip = `${name(i)}: ${plural(count, 'chat')}`;
        return `<li class="recap-col${i === peak ? ' peak' : ''}" data-tip="${tip}"><span class="col-track">`
            + `<span class="col-bar" style="height:${barShare(count, max)}%"></span></span>`
            + (kind === 'weekdays' ? `<span class="col-label" aria-hidden="true">${name(i).slice(0, 3)}</span>` : '')
            + `<span class="sr-only">${tip}</span></li>`;
    }).join('');
    const axis = kind === 'hours' ? '<div class="recap-axis" aria-hidden="true"><span>12 AM</span><span>6 AM</span>'
        + '<span>12 PM</span><span>6 PM</span></div>' : '';
    const most = mostText(peak);
    return `<figure class="recap-chart recap-${kind}"><ol class="recap-cols" aria-label="${label}">${columns}</ol>
        ${axis}<figcaption class="recap-readout" data-default="${most}">${most}</figcaption></figure>`;
}

/** Most first, each with a bar as long as its share of the first; with {@code pick}, each one shows its chats. */
function recapRanks(items, { label, name = item => item.name, unit = 'chat', pick = null }) {
    const max = items[0]?.count ?? 0;
    const rows = items.map(item => {
        const inner = `<span class="rank-name" title="${escapeHtml(name(item))}">${escapeHtml(name(item))}</span>`
            + `<span class="rank-track"><span class="rank-bar" style="width:${barShare(item.count, max)}%"></span></span>`
            + `<span class="rank-count">${item.count.toLocaleString('en-US')}<span class="sr-only"> `
            + `${item.count === 1 ? unit : `${unit}s`}</span></span>`;
        return `<li>${pick ? recapPick(pick(item), inner, 'recap-rank') : `<div class="recap-rank">${inner}</div>`}</li>`;
    }).join('');
    return `<ol class="recap-ranks" aria-label="${escapeHtml(label)}">${rows}</ol>`;
}

function recapMore(more) {
    return more > 0 ? `<p class="recap-more">and ${more.toLocaleString('en-US')} more</p>` : '';
}

function recapLists(recap) {
    const sections = [`<section><h3 class="recap-h">AI tools</h3>${recapRanks(recapTools(recap.tools),
        { label: 'Chats per AI tool: pick one to see its chats', pick: t => ({ source: t.source }) })}</section>`];
    if (recap.models.length) {
        sections.push(`<section><h3 class="recap-h">Models</h3>${recapRanks(recap.models,
            { label: 'Chats per model: pick one to see its chats', pick: m => ({ model: m.name }) })}`
            + `${recapMore(recap.modelCount - recap.models.length)}</section>`);
    }
    if (recap.workspaceId == null && recap.workspaces.length) {
        sections.push(`<section><h3 class="recap-h">Workspaces</h3>${recapRanks(recap.workspaces,
            { label: 'Chats per workspace: pick one to see its chats', pick: w => ({ workspaceId: w.id }) })}`
            + `${recapMore(recap.workspaceCount - recap.workspaces.length)}</section>`);
    }
    if (recap.topics.length) {
        sections.push(`<section><h3 class="recap-h">Topics</h3><ul class="recap-topics" aria-label="Topics: pick one to `
            + `see its chats">${recap.topics.map(topic => `<li>${recapPick({ tag: topic.name },
                `${escapeHtml(topic.name)} <span class="recap-topic-count">${topic.count.toLocaleString('en-US')}`
                + `<span class="sr-only"> ${topic.count === 1 ? 'chat' : 'chats'}</span></span>`, 'recap-topic')}</li>`)
                .join('')}</ul></section>`);
    }
    if (recap.code.blocks > 0) {
        const { blocks, languages, languageCount } = recap.code;
        sections.push(`<section><h3 class="recap-h">Code</h3><p class="recap-code-line">${plural(blocks, 'code block')}`
            + `${languageCount ? ` in ${plural(languageCount, 'language')}` : ''}</p>${recapRanks(languages,
                { label: 'Code blocks per language', name: language => languageName(language.name),
                    unit: 'code block' })}</section>`);
    }
    return sections.join('');
}

function recapMoments(recap) {
    const moments = [];
    if (recap.first) {
        moments.push(`<div class="recap-moment"><h3 class="recap-h">Your first question of ${recap.year}</h3>`
            + `<p class="recap-moment-when">${RECAP_LOCAL_DAY.format(new Date(recap.first.createdAt))}</p>`
            + `<p class="recap-question">${escapeHtml(recap.first.prompt)}</p>`
            + `<button type="button" class="btn btn-outline btn-sm" data-open="${recap.first.id}">Open chat</button></div>`);
    }
    if (recap.mostAsked) {
        moments.push(`<div class="recap-moment"><h3 class="recap-h">Asked most often</h3>`
            + `<p class="recap-moment-when">${recap.mostAsked.times} times in ${recap.year}</p>`
            + `<p class="recap-question">${escapeHtml(recap.mostAsked.prompt)}</p>`
            + `<button type="button" class="btn btn-outline btn-sm" data-open="${recap.mostAsked.id}">Open chat</button>`
            + '</div>');
    }
    return moments.length ? `<div class="recap-moments">${moments.join('')}</div>` : '';
}

function onRecapClick(event) {
    const nav = event.target.closest('[data-year]');
    if (nav) return openRecap({ year: Number(nav.dataset.year), workspaceId: recapView.workspaceId, focus: nav.dataset.dir });
    const open = event.target.closest('[data-open]');
    if (open) return openPrompt(Number(open.dataset.open));
    const pick = event.target.closest('[data-pick]');
    if (!pick) return;
    // the list shows the chats behind the number: a fresh search with those dates and filters
    const search = recapSearch(recapView.data, JSON.parse(pick.dataset.pick));
    closeModal();
    applySavedSearch(search);
}

function onRecapWhere(event) {
    if (!event.target.matches('.recap-where select')) return;
    openRecap({ year: recapView.year, workspaceId: event.target.value ? Number(event.target.value) : null,
        focus: 'where' });
}

/** Left and Right (Home, End) move between the months; Tab leaves the chart from the month it is on. */
function onRecapKey(event) {
    const column = event.target.closest('.recap-months .recap-col');
    if (!column) return;
    const columns = [...column.parentElement.children];
    const at = columns.indexOf(column);
    const next = { ArrowLeft: at - 1, ArrowRight: at + 1, Home: 0, End: columns.length - 1 }[event.key];
    if (next === undefined || next < 0 || next >= columns.length) return;
    event.preventDefault();
    column.tabIndex = -1;
    columns[next].tabIndex = 0;
    columns[next].focus();
}

/** The line under a chart names the column under the pointer or the keyboard, else the chart's busiest one. */
function onRecapPoint(event) {
    const chart = event.target.closest('.recap-chart');
    const column = event.target.closest('.recap-col');
    if (chart && column) chart.querySelector('.recap-readout').textContent = column.dataset.tip;
}

function onRecapLeave(event) {
    const chart = event.target.closest('.recap-chart');
    if (!chart || chart.contains(event.relatedTarget)) return;
    const readout = chart.querySelector('.recap-readout');
    readout.textContent = readout.dataset.default;
}

function copyRecap(recap) {
    navigator.clipboard.writeText(recapSummary(recap)).then(
        () => toast('Summary copied: numbers, tools, models and topics, without your questions or workspace names'),
        () => toast('The browser did not allow copying', 'error'));
}

// ---------------------------------------------------------------- your year as a picture (made here, nothing is sent)

/** The picture's place and colours: the app's teal, fixed, so that the picture looks the same in either theme. */
const PICTURE = {
    width: 1080, height: 1350, margin: 72, tools: 4, topics: 5,
    field: '#004d40', ink: '#ffffff', soft: '#b2dfdb', quiet: '#80cbc4', track: '#0b5c50', pill: '#00695c',
    heat: ['#0b5c50', '#1d7f72', '#3aa597', '#80cbc4', '#e0f2f1'], // no chats, then a few to the most
    font: '"Inter Variable", "Segoe UI", system-ui, sans-serif',
};

/**
 * Shade 0-4 for a day of the year: by the quarter of the year's days with chats its count falls in, so that one very
 * busy day does not dim all the others; a year of as many chats every day stays light.
 */
function yearShade(days) {
    const counts = days.filter(count => count > 0).sort((a, b) => a - b);
    const steps = counts.length ? [0.25, 0.5, 0.75].map(q => counts[Math.floor(q * (counts.length - 1))]) : [];
    return count => (count > 0 ? 1 + steps.filter(step => count > step).length : 0);
}

/**
 * The year's days in weeks of seven, as the picture draws them: each day's column (its week) and row (its weekday,
 * from {@code firstDay}: 1 = Monday … 7 = Sunday), its shade 0-4 (yearShade), and whether it is still to come
 * ({@code today}: 'yyyy-MM-dd'). A month's name stands over the first week that starts in it.
 */
function yearCells(year, days, firstDay = 1, today = null) {
    const day = 86_400_000;
    const start = Date.UTC(year, 0, 1);
    const offset = ((new Date(start).getUTCDay() || 7) - firstDay + 7) % 7;
    const shade = yearShade(days);
    const cells = days.map((count, i) => {
        const date = new Date(start + i * day).toISOString().slice(0, 10);
        return { date, count, col: Math.floor((offset + i) / 7), row: (offset + i) % 7, level: shade(count),
            future: today !== null && date > today };
    });
    const months = RECAP_MONTHS.map((name, m) => {
        const first = cells[Math.round((Date.UTC(year, m, 1) - start) / day)];
        return { name: name.slice(0, 3), col: first ? first.col + (first.row > 0 ? 1 : 0) : 0 };
    });
    return { columns: cells.length ? cells.at(-1).col + 1 : 0, cells, months };
}

/**
 * What the picture of the year says: its numbers, its AI tools and (unless left out) its topics; never a question,
 * a model or the name of a workspace.
 */
function recapPicture(recap, { topics = true, cloud = cloudEdition } = {}) {
    const facts = [];
    const run = recap.longestStreak;
    if (run?.days > 1) {
        facts.push({ value: `${run.days} days`, label: 'in a row', text: `Longest run: ${run.days} days in a row` });
    }
    const month = recapPeak(recap.months);
    if (month >= 0) {
        const name = RECAP_MONTHS[month];
        facts.push({ value: name, label: 'busiest month', text: `Busiest month: ${name}` });
    }
    const hour = recapPeak(recap.hours);
    if (hour >= 0) {
        const at = hourText(hour).replace(':00', '');
        facts.push({ value: at, label: 'busiest hour', text: `Busiest hour: ${at}` });
    }
    const weekday = recapPeak(recap.weekdays);
    if (weekday >= 0) {
        facts.push({ value: RECAP_WEEKDAYS[weekday], label: 'busiest day of the week',
            text: `Busiest day of the week: ${RECAP_WEEKDAYS[weekday]}` });
    }
    const tools = recapTools(recap.tools).slice(0, PICTURE.tools);
    const most = tools[0]?.count ?? 0;
    return {
        year: recap.year,
        title: `My ${recap.year} in AI chats`,
        total: recap.total.toLocaleString('en-US'),
        unit: `${recap.total === 1 ? 'chat' : 'chats'} on ${plural(recap.activeDays, 'day')}`,
        change: recapChange(recap.total, recap.previousYearTotal, recap.year),
        facts: facts.slice(0, 3),
        tools: tools.map(tool => ({ name: tool.name, count: tool.count.toLocaleString('en-US'),
            share: barShare(tool.count, most) })),
        topics: topics ? recap.topics.slice(0, PICTURE.topics).map(topic => topic.name) : [],
        credit: placeNotes(cloud).credit,
    };
}

/** The picture's words, line by line: copied with it, for places that take no pictures. */
function recapPictureText(picture) {
    return [picture.title, `${picture.total} ${picture.unit}${picture.change ? `, ${picture.change}` : ''}`,
        ...picture.facts.map(fact => fact.text),
        ...(picture.tools.length
            ? [`AI tools: ${picture.tools.map(tool => `${tool.name} (${tool.count})`).join(', ')}`] : []),
        ...(picture.topics.length ? [`Topics: ${picture.topics.join(', ')}`] : []),
        picture.credit].join('\n');
}

/** What the picture shows, for a screen reader. */
function recapPictureAlt(picture) {
    const [title, ...lines] = recapPictureText(picture).split('\n');
    return `${title}, with a square for every day of the year: the brighter, the more chats. ${lines.join('. ')}.`;
}

function recapPictureName(year) {
    return `my-${year}-in-ai-chats.png`;
}

/** {@code text} as it fits in {@code width} (as {@code measure} gives widths): whole, or cut short with an ellipsis. */
function fitText(text, width, measure) {
    if (measure(text) <= width) return text;
    const chars = Array.from(text);
    for (let n = chars.length - 1; n > 0; n--) {
        const cut = `${chars.slice(0, n).join('').trimEnd()}…`;
        if (measure(cut) <= width) return cut;
    }
    return '…';
}

/** Draws the picture of the year, 1080 × 1350, here in the browser, and gives it as a PNG. */
async function drawRecapPicture(picture, grid) {
    await document.fonts.load(`700 40px ${PICTURE.font}`).catch(() => null); // the app's font, served by the app
    const mark = new Image();
    mark.src = '/favicon.svg';
    const marked = await mark.decode().then(() => true, () => false);
    const { width, height, margin } = PICTURE;
    const inner = width - 2 * margin;
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    const font = (weight, size) => `${weight} ${size}px ${PICTURE.font}`;
    const write = (words, x, y, weight, size, color, align = 'left') => {
        ctx.font = font(weight, size);
        ctx.fillStyle = color;
        ctx.textAlign = align;
        ctx.fillText(words, x, y);
    };
    const fit = (words, room, weight, size) => {
        ctx.font = font(weight, size);
        return fitText(words, room, s => ctx.measureText(s).width);
    };
    const box = (x, y, w, h, r, color) => {
        ctx.beginPath();
        ctx.roundRect(x, y, w, h, r);
        ctx.fillStyle = color;
        ctx.fill();
    };
    ctx.fillStyle = PICTURE.field;
    ctx.fillRect(0, 0, width, height);

    // the year's chats: a number as big as it fits, what it counts, and the year before
    write(picture.title, margin, 120, 600, 48, PICTURE.soft);
    ctx.font = font(800, 240);
    const size = Math.min(240, Math.floor(240 * inner / ctx.measureText(picture.total).width));
    ctx.letterSpacing = `${-Math.round(size * 0.03)}px`;
    write(picture.total, margin - 6, 325, 800, size, PICTURE.ink);
    ctx.letterSpacing = '0px';
    write(picture.unit, margin, 395, 600, 46, PICTURE.ink);
    if (picture.change) write(picture.change, margin, 447, 500, 34, PICTURE.quiet);

    // every day of the year, a week to a column: the brighter, the more chats; days still to come only outlined
    const pitch = Math.floor(inner / Math.max(grid.columns, 53));
    const cell = pitch - 3;
    const top = 544;
    for (const month of grid.months) write(month.name, margin + month.col * pitch, top - 16, 500, 22, PICTURE.quiet);
    for (const day of grid.cells) {
        const x = margin + day.col * pitch;
        const y = top + day.row * pitch;
        if (day.future) {
            ctx.beginPath();
            ctx.roundRect(x + 1, y + 1, cell - 2, cell - 2, 2);
            ctx.strokeStyle = PICTURE.track;
            ctx.lineWidth = 2;
            ctx.stroke();
        } else {
            box(x, y, cell, cell, 3, PICTURE.heat[day.level]);
        }
    }
    const key = top + 7 * pitch + 30;
    const right = margin + grid.columns * pitch - 3; // the grid's right edge
    write('more chats', right, key, 500, 22, PICTURE.quiet, 'right');
    const keyEnd = right - ctx.measureText('more chats').width - 10;
    PICTURE.heat.forEach((color, i) => box(keyEnd - (5 - i) * pitch, key - cell + 2, cell, cell, 3, color));
    write('Fewer', keyEnd - 5 * pitch - 10, key, 500, 22, PICTURE.quiet, 'right');

    // the year's highs, side by side
    const column = inner / Math.max(picture.facts.length, 1);
    picture.facts.forEach((fact, i) => {
        const x = margin + i * column;
        write(fit(fact.value, column - 24, 700, 52), x, 800, 700, 52, PICTURE.ink);
        write(fit(fact.label, column - 24, 500, 26), x, 840, 500, 26, PICTURE.soft);
    });

    // the AI tools, longest bar first; the topics beside them
    const toolsWidth = picture.topics.length ? 540 : inner;
    if (picture.tools.length) write('AI tools', margin, 922, 600, 28, PICTURE.soft);
    picture.tools.forEach((tool, i) => {
        const y = 948 + i * 64;
        ctx.font = font(600, 28);
        const count = ctx.measureText(tool.count).width;
        write(fit(tool.name, toolsWidth - count - 24, 500, 28), margin, y + 30, 500, 28, PICTURE.ink);
        write(tool.count, margin + toolsWidth, y + 30, 600, 28, PICTURE.soft, 'right');
        box(margin, y + 42, toolsWidth, 10, 5, PICTURE.track);
        box(margin, y + 42, Math.max(10, toolsWidth * tool.share / 100), 10, 5, PICTURE.quiet);
    });
    if (picture.topics.length) {
        const left = margin + toolsWidth + 40;
        const room = margin + inner - left;
        write('Topics', left, 922, 600, 28, PICTURE.soft);
        let x = left;
        let y = 948;
        for (const topic of picture.topics) {
            const words = fit(topic, room - 44, 500, 28);
            const w = ctx.measureText(words).width + 44;
            if (x > left && x + w > left + room) {
                x = left;
                y += 66;
            }
            if (y > 948 + 2 * 66) break; // three rows at most
            box(x, y, w, 52, 26, PICTURE.pill);
            write(words, x + 22, y + 36, 500, 28, '#e0f2f1');
            x += w + 12;
        }
    }

    // where it was counted
    if (marked) ctx.drawImage(mark, margin, height - margin - 44, 44, 44);
    write(picture.credit, margin + (marked ? 60 : 0), height - margin - 12, 500, 26, PICTURE.soft);
    return new Promise((resolve, reject) => canvas.toBlob(
        blob => (blob ? resolve(blob) : reject(new Error('the browser could not draw it'))), 'image/png'));
}

/**
 * "Make a picture": the year and workspace on screen as a picture to save or copy, shown before either; the topics
 * can stay off it. It is drawn here: nothing is sent anywhere.
 */
async function openRecapPicture() {
    const recap = recapView.data;
    const grid = yearCells(recap.year, recap.days ?? [], firstDayOfWeek(LOCALE), localDay());
    const view = { blob: null, url: '', text: '', seq: 0 };
    const body = fragment(`<div class="recap-picture"><img class="recap-picture-img" alt="" width="1080" height="1350">
        <div class="recap-picture-side"><p>Your year as a picture, made on this PC: nothing is sent anywhere. Save it or
        copy it, then share it where you like.</p>${recap.topics.length ? `<label class="check-label"><input
        type="checkbox" name="recap-topics" checked> Show the topics</label>` : ''}
        <p class="muted small">Your questions, models and workspace names are never on it.</p></div></div>`);
    const img = body.querySelector('.recap-picture-img');
    const topics = body.querySelector('[name="recap-topics"]');
    const draw = async () => {
        const seq = ++view.seq;
        const picture = recapPicture(recap, { topics: topics?.checked ?? false });
        const blob = await drawRecapPicture(picture, grid);
        if (seq !== view.seq) return; // a newer choice is being drawn
        URL.revokeObjectURL(view.url);
        Object.assign(view, { blob, url: URL.createObjectURL(blob), text: recapPictureText(picture) });
        img.src = view.url;
        img.alt = recapPictureAlt(picture);
    };
    try {
        await draw();
    } catch (e) {
        return toast(`The picture could not be made: ${e.message}`, 'error');
    }
    const back = button('Back', 'btn btn-outline', () => {
        URL.revokeObjectURL(view.url);
        openRecap({ year: recap.year, workspaceId: recap.workspaceId, focus: 'picture' });
    });
    const spacer = document.createElement('span');
    spacer.className = 'spacer';
    const copy = button('Copy picture', 'btn btn-outline', () => copyRecapPicture(view.blob, view.text));
    const save = button('Save picture', 'btn btn-primary', () => saveRecapPicture(view.blob, recap.year));
    openModal({ title: `Your ${recap.year} as a picture`, body, foot: [back, spacer, copy, save] });
    topics?.addEventListener('change',
        () => draw().catch(e => toast(`The picture could not be made: ${e.message}`, 'error')));
    save.focus();
}

function saveRecapPicture(blob, year) {
    downloadFile(recapPictureName(year), blob, 'image/png');
    toast(`Saved ${recapPictureName(year)}`);
}

/** Copies the picture, with its words for places that take no pictures. */
async function copyRecapPicture(blob, text) {
    try {
        const item = new ClipboardItem({ 'image/png': blob, 'text/plain': new Blob([text], { type: 'text/plain' }) });
        await navigator.clipboard.write([item]);
        toast('Picture copied: paste it into a post or a message');
    } catch {
        toast('The browser did not allow copying the picture: save it instead', 'error');
    }
}

// ---------------------------------------------------------------- connection status (banner while the server or DB is down)

let healthTimer = null;

async function checkHealth() {
    let up = false;
    let detail = '';
    try {
        const res = await fetch('/actuator/health', { headers: { Accept: 'application/json' } });
        up = res.ok;
        if (!up) detail = 'the database is not reachable';
    } catch {
        detail = 'the PromptBackup server is not running';
    }
    clearTimeout(healthTimer);
    healthTimer = null;
    if (up) {
        const wasDown = !el.banner.hidden;
        el.banner.hidden = true;
        if (wasDown) {
            toast('Connection restored');
            refreshAll();
            loadTemplates();
        }
        return;
    }
    el.banner.textContent = `Not connected: ${detail}. Retrying every 10 seconds…`;
    el.banner.hidden = false;
    healthTimer = setTimeout(checkHealth, 10000);
}

/**
 * Says at the top of the page when PromptBackup paused its background work because it kept stopping soon after
 * starting (the server's RestartLoop): why, and when the work starts again.
 */
async function showPausedWork() {
    try {
        const res = await fetch('/api/background', { headers: { Accept: 'application/json' } });
        if (!res.ok) return;
        const work = await res.json();
        el.pausedBanner.textContent = work.paused ? work.message : '';
        el.pausedBanner.hidden = !work.paused;
    } catch {
        // not reached: the connection banner says so
    }
}

if (typeof document !== 'undefined') {
    // the toasts move into a popup as it opens, and back as it closes (before it can be taken off the page)
    const popupsOpening = { subtree: true, attributes: true, attributeFilter: ['open'] };
    new MutationObserver(homeToasts).observe(document.body, popupsOpening);
    bindTheme();
    bindSidebar();
    readUrl();
    trail.changed = showBackButton;
    const linked = trailStart(); // a reload, a link to a chat, or Back from another site: what the address names opens
    placeIcons();
    syncControls();
    bind();
    bindFinder();
    refreshAll();
    loadTemplates();
    showPausedWork();
    readEdition();
    afterSignIn();
    if (linked) reopenPlace(linked);
    else offerContinue(); // the place read last, offered over the list
    // back from the AI tool (a terminal, an editor): the suggestions it made meanwhile show at once, and what it read
    window.addEventListener('focus', () => {
        if (state.suggestions) refreshSuggestions();
        if (state.aiReads) refreshAiReads();
    });
}

// Pure helpers for scripts/test-markdown.js (the browser ignores these exports).
export { actionName, addChatImport, isSplitDownload, partsBody, askedLine, backupTotal, buildPrintDocument, calendarDayLabel, chatImportSummary, claudeCodeFolder,
    CODE_ALIASES, codeBarHtml, codeFileName, codeFileText, codeLanguage, copiedCode,
    archivedNoteHtml, archiveToastText, restoreToastText, workspaceGroups,
    AI_HIDDEN_WHAT, aiHiddenMark, aiHiddenNoteHtml, aiHiddenToastText, aiShownToastText, workspaceSavedText,
    mergeTagResults, selectionTags, tagChangeText, tagDialogCount, tagDialogTitle, tagOffChipHtml, tagUndoRequests,
    deleteTagConfirmText, filterTagUses, mergeConfirmText, tagDeletedText, tagRenamedText, tagRowHtml, tagUseText,
    tagUseWords,
    conversationNoteText, KEEP_MOST, keepChoice, keepCountText, keepListHtml, keepProblem, keepSummary, keepToolsHtml,
    readerAsideLine, asideTitle, asideMessage,
    keptMessage,
    claudeCodeSessions, claudeCodeSummary, claudeCodeTotals, keepingLine, backupWrittenText, backupFailedText, backUpNow, keyboardIn, copiesLine, copiesTyped, copyFilesList, COPYING_RECHECK_MS, wireBackupCopies,
    addCopilotImport, addCopilotRefusal, copilotTurnedDown, copilotAnnouncer, copilotBatches, copilotChanged, copilotFiles, copilotLargeBytes, copilotReading, copilotFolder, copilotFolderList, copilotFoundText, copilotPart, copilotProblems,
    copilotSummary, copilotTotals, sendCopilotPart, calendarTotal, calendarWeeks, codePattern, codeStats, compareTexts,
    compareView, containsChoices, defaultSearchName, defaultTemplateName, deletedLine, deletedMessage, describeSchedule, describeSearch, escapeHtml,
    exportFileName, fillTemplate, savedFileText, webPageDocument,
    findHighlight, firstDayOfWeek, formatBytes, handoffSize, handoffText, heatLevel, highlightAnchor, highlightPattern,
    highlightRanges, highlightStats, importSummary, insideItems, languageName, parseContains, readableQuote,
    markdown, markdownDocument, monthTitle, movedBackMessage, movedMessage, moveSuggestions, moveThreadChoice,
    nothingBackedUpHtml, connectShellHtml, connectGuideHtml, connectCopyText, copyByCommand, copyConnect,
    pickDates, plural, promptPreviewHtml, relatedItemHtml, restoreLineEndings,
    restoredMessage, savedSearchState, missingPicturesSearch, pictureSummary,
    searchKey, searchRequest, secretConfirm, secretDone, secretsHeadline, shiftDay, shiftMonth, shortenAnswer,
    sidebarTarget, snippetHtml, templateFields, texForCopy, threadNav, toggleContains, tokenEstimate, conversationGauge, lengthMeterHtml, CONTEXT_WINDOWS, windowLabel,
    storedContextWindow, storeContextWindow, SIZE_ESTIMATE_TITLE, toolChoices, toolName,
    trashStats, ICONS,
    closesSidebar, sidebarButton, sidebarHiddenFor, SIDEBAR_KEY, SIDEBAR_NARROW,
    agoText, suggestApplyLabel, suggestionCardHtml, suggestionMeta, suggestionsEmptyHtml, suggestionsStats,
    suggestionTitleHtml, findWords, suggestedAnchor, wordsOf,
    AI_READ_SHOWN, aiReadDays, aiReaderName, aiReadGiven, aiReadHtml, aiReadMarks, aiReadsClearText, aiReadsEmptyHtml,
    aiReadsStats, aiReadWhat,
    deleteAllPlan, inChunks, mergeResults, selectAllLine, selectionKey,
    barShare, daysSoFar, hourText, recapChange, recapPeak, recapSearch, recapSummary, recapYear,
    fitText, recapPicture, recapPictureAlt, recapPictureName, recapPictureText, yearCells,
    datePick, finderEntries, finderLabelHtml, finderMatch, finderOptionHtml, finderResults, keyCaps, shortcutsHtml,
    SHORTCUTS, windowOrder, escapeStep, showAgain,
    findListHtml, findMoreLine, findSteps, findSummary, findTermsPattern, markTermsHtml, threadFindHtml,
    conversationLineHtml, renamedMessage, threadPlaceHtml,
    conversationCardHtml, conversationSpan, conversationStats, conversationsEmptyHtml, cardButtonSelector,
    CONVERSATION_ORDERS, conversationSizeText, spaceFilesHtml, spaceInAll, spaceTotalsHtml,
    TIDY_MOST, TIDY_QUIET, TIDY_DEFAULT, readTidy, tidyUrlParams, conversationParams, emptyTidyPick, tidyPicked,
    tidyAllLabel, tidyPickText, tidyStats, tidyEmptyHtml, tidyDeleteQuestion, tidyDeletedMessage,
    dayStarts, readerCurrent, readerCutLine, readerDayKey, readerFilter, readerMeta, readerOutlineHtml, readerShown,
    readerTitle, readerTurnHtml,
    answerPeek, foldAllTitle, readerFolded, readerPeekText, readerShellHtml, READ_QUESTIONS_ONLY, storedQuestionsOnly,
    storeQuestionsOnly,
    chapterAt, chapterMessage, outlineHead, readerChapterFormHtml, readerChapterHtml, readerChapterStarts,
    CHAPTER_SPLIT_MIN, chapterSplitMessage, chapterSplitUndone, aiHideButtonState, conversationHiddenText,
    aiPinButtonState, conversationPinnedText, notePinnedText,
    isDue, localDay, remindButtonLabel, remindChipHtml, remindChoices, remindDayText, reminderSideCount,
    remindersStats, remindFormHtml, remindMessage,
    gatheredMessage, gatherSummary, gatherWorkspace, highlightsNoteText, highlightsNoteTitle,
    describeMark, highlightsEmptyHtml, HL_KIND_FILTERS, kindChangedText, kindCount, kindName,
    HIGHLIGHT_KINDS, RECORD_KINDS, outdatedWords, outdatedText, stillHolds, highlightCardHtml,
    linkedPlace, placeParams, samePlace, placeEntry, closeSteps, chatLinkPlace, trail, trailStart, trailOpen,
    trailClosed, trailPush, trailReplace, trailHeard, trailStay, trailMoved, trailGuard,
    nextThemeChoice, themeFor, THEME_KEY,
    cardFocusSelector, orderButtonsHtml, starMovedText, starOrderShown, starPage,
    handoffChosen, handoffListHtml, handoffState,
    handoffCopiedText, marksChoiceText, marksKind,
    codeCue, keepSpot, listenBarHtml, listenLeft, listenView, LISTEN_RATES, localVoices, noVoiceText, pickVoice,
    rangeElement, READ_BOXES, READ_CUES, readerListenParts, runSentences, sentenceSpans, spokenTex, spotAt, storedListen,
    storeListen, voiceLabel,
    continueBarHtml, dismissReading, forgetReading, keepReading, lastReading, placeToResume, READING_KEY, readingKey,
    storedReading, storeReading,
    WS_COLORS, wsChipHtml, wsColorFieldHtml, wsColorOf, wsDotHtml, wsEdgeClass,
    NOTE_ORDER_REST_MS, NOTE_ORDERS, noteDateOf, noteOrderFirstLabel, noteOrderLabel, noteOrderOf, noteOrderToast,
    answerSections, readerSectionsHtml, SECTION_NAME, sectionAt, sectionItemsHtml, sectionsLabel,
    chatTitle, listedQuestion, questionHeadingHtml, questionNameFormHtml, QUESTION_NAME_MAX, QUESTION_NAME_TITLE,
    pinButtonState, pinnedToTopText, pinnedName, pinnedSideTitle, pinnedOpening, unpinButtonHtml,
    PINNED_NEWEST_TEXT, pinMovedText, pinnedDropAfter, pinnedDropPlace, pinnedReordered, pinnedTarget,
    pinOrderButtonsHtml, pinsInOwnOrder, chatOrigin, resumeCommand, originHtml, originLineHtml, originCopiedText,
    RESUME_NOTE, SIDE_FOLDS, SIDE_FOLDS_KEY, sideFoldState, storedFolds, storeFolds,
    wsMovedText, workspacesInOwnOrder, WORKSPACES_AZ_TEXT,
    CHECKLIST_SHOWS, checklistCardHtml, checklistItemHtml, checklistProgress, checklistSideTitle, checklistsEmptyHtml,
    tickedByText,
    checklistsStats, checklistTextHtml, pairChecklist,
    BESIDE_KEY, BESIDE_MAX, BESIDE_MIN, BESIDE_SHEET_QUERY, BESIDE_START, BESIDE_WIDTH_KEY, besideGoneText,
    besideHeadHtml, besideKept, besideKeyWidth, besideTakesEscape, besideTitle, besideWidth, keepBesideTitle, showSync,
    offerSignIn, signInFromSidebar, syncAskText, syncText, libraryNotes, placeNotes, secretsIntro };
