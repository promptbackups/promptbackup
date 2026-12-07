/*
 * Prompt Backup — a small, dependency-free Markdown renderer (spec <markdown_security>).
 *
 * Every piece of untrusted text is HTML-escaped first and the output uses only a fixed tag set: h1-h6, p, br, hr,
 * strong, em, del, code, pre, ul, ol, li, input (disabled task checkboxes), blockquote, table/thead/tbody/tr/th/td, a,
 * plus img / video / audio for files stored in PromptBackup itself: an image whose URL is exactly
 * /api/attachments/<sha256>[/<name>] (same origin, served sandboxed) is shown inline, as video or audio when the name
 * ends in a video/audio extension. Every other image renders as a link labelled with its alt text.
 * Supported: ATX headings 1-6; fenced code (3+ backticks or tildes, optional language label, unterminated fences run to
 * the end safely); inline code protected from later formatting; bold, italic, strikethrough; nested ordered/unordered
 * lists with non-1 starts, task checkboxes and continuation lines; tables with escaped pipes and left/center/right
 * alignment; blockquotes, horizontal rules, paragraphs, hard line breaks; explicit links and bare HTTP(S) URLs.
 * Links are emitted only when the trimmed URL begins with http:, https:, mailto:, /, # or . and open in a new tab with
 * rel="noopener noreferrer"; javascript:, data: and every other scheme render as plain text.
 * Math: \( … \) and $ … $ in a line, \[ … \] and $$ … $$ on lines of their own or inside one, drawn as MathML by math.js
 * (window.PromptBackupMath) in a span.math (span.math.math-block for display formulas) that keeps the formula's TeX in
 * data-tex. A formula math.js does not draw is shown as it was written (code.tex, pre.tex), never run through Markdown.
 * A $ opens math only when neither a space nor "{" follows it, and the next $ closes it only after no space and before no
 * letter, digit or "_" (Pandoc's rule, and letters too), so prices ($5 and $10, $5-$7) and shell variables
 * ($HOME/$USER, ${A}) stay text.
 *
 * Browser: a classic script exposing window.PromptBackupMarkdown. Node: module.exports (scripts/test-markdown.js).
 */
(function (root) {
    'use strict';

    const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

    function escapeHtml(value) {
        return String(value ?? '').replace(/[&<>"']/g, c => ESC[c]);
    }

    function isSafeHref(url) {
        return /^(https?:|mailto:|[/#.])/i.test(String(url ?? '').trim());
    }

    // private-use characters mark protected inline fragments and hard breaks; user text never contains them
    const SLOT_OPEN = '';
    const SLOT_CLOSE = '';
    const HARD_BREAK = '';
    const SLOT = /(\d+)/g;
    const PUNCTUATION = '!"#$%&\'()*+,-./:;<=>?@[\\]^_`{|}~';
    const LINK_ATTRS = 'target="_blank" rel="noopener noreferrer"';

    function link(href, title, innerHtml) {
        return `<a href="${escapeHtml(href.trim())}"${title ? ` title="${escapeHtml(title)}"` : ''} ${LINK_ATTRS}>${innerHtml}</a>`;
    }

    // a file stored in PromptBackup (POST /api/attachments): the only images, videos and audio shown inline
    const ATTACHMENT_URL = /^\/api\/attachments\/[0-9a-f]{64}(?:\/[\w.-]+)?$/i;
    const VIDEO_NAME = /\.(?:mp4|m4v|webm|mov|ogv|mkv)$/i;
    const AUDIO_NAME = /\.(?:mp3|m4a|aac|ogg|oga|wav|weba|flac|opus)$/i;
    const IMAGE = /!\[((?:[^[\]\n]|\[[^[\]\n]*\])*)\]\(\s*(<[^<>\n]*>|(?:[^\s()]|\([^\s()]*\))+)(?:\s+(?:"([^"\n]*)"|'([^'\n]*)'))?\s*\)/g;

    function isAttachmentUrl(url) {
        return ATTACHMENT_URL.test(String(url ?? '').trim());
    }

    /** {@code <img>} (linked to the full file unless already inside a link), {@code <video>} or {@code <audio>}. */
    function media(url, alt, title, linked) {
        const src = escapeHtml(url);
        const label = escapeHtml(alt || title || '');
        const titleAttr = title ? ` title="${escapeHtml(title)}"` : '';
        if (VIDEO_NAME.test(url)) {
            return `<video controls preload="metadata" src="${src}"${label ? ` aria-label="${label}"` : ''}${titleAttr}></video>`;
        }
        if (AUDIO_NAME.test(url)) {
            return `<audio controls preload="metadata" src="${src}"${label ? ` aria-label="${label}"` : ''}${titleAttr}></audio>`;
        }
        const img = `<img src="${src}" alt="${label}" loading="lazy"${titleAttr}>`;
        return linked ? `<a href="${src}" ${LINK_ATTRS}>${img}</a>` : img;
    }

    // ------------------------------------------------------------------------------------------------ math

    /** A formula as MathML in a span.math (with its TeX in data-tex), or, when math.js cannot draw it, as written. */
    function mathHtml(tex, display, source) {
        const trimmed = tex.trim();
        const ml = root.PromptBackupMath ? root.PromptBackupMath.toMathML(trimmed, { display }) : null;
        if (!ml) return `<code class="tex">${escapeHtml(source)}</code>`;
        return `<span class="math${display ? ' math-block' : ''}" data-tex="${escapeHtml(trimmed)}">${ml}</span>`;
    }

    /** \[ … \] is a formula only when it looks like one: an escaped bracket in prose, \[note\] or \[1\], stays text. */
    const looksLikeMath = tex => /[\\^_=+\-*/<>|(){}]/.test(tex);

    // the longest formula, in characters (math.js draws no longer one): delimiters further apart are prose
    const MAX_FORMULA = 4000;

    /**
     * Where each closing delimiter next appears in text from a position on: found once and reused while the position
     * moves on, so a text full of openers that never close is read once, not once per opener.
     */
    function closers(text) {
        const found = new Map();
        return (close, from) => {
            const at = found.get(close);
            if (at !== undefined && (at < 0 || at >= from)) return at;
            const next = text.indexOf(close, from);
            found.set(close, next);
            return next;
        };
    }

    /** The formula that starts with $ at i: {html, end}, or null when that $ opens none. */
    function dollarMath(text, i, nextAt) {
        if (text.startsWith('$$', i)) {
            const end = nextAt('$$', i + 2);
            if (end < 0 || end - i > MAX_FORMULA || !text.slice(i + 2, end).trim()) return null;
            return { html: mathHtml(text.slice(i + 2, end), true, text.slice(i, end + 2)), end: end + 2 };
        }
        const next = text[i + 1];
        if (next === undefined || /[\s{]/.test(next)) return null; // $ 5, ${HOME}
        let end = i + 1;
        while (end < text.length && end - i <= MAX_FORMULA && text[end] !== '$') end += text[end] === '\\' ? 2 : 1;
        // after no space, before no word character: "$HOME/$USER" and "the $n$th" are no formulas
        if (text[end] !== '$' || /\s/.test(text[end - 1]) || /[\w$]/.test(text[end + 1] ?? '')) return null;
        const tex = text.slice(i + 1, end);
        const ml = root.PromptBackupMath ? root.PromptBackupMath.toMathML(tex.trim(), { display: false }) : null;
        if (!ml) return null; // a single $ is too common in prose to show it as a formula that failed
        return { html: `<span class="math" data-tex="${escapeHtml(tex.trim())}">${ml}</span>`, end: end + 1 };
    }

    // ------------------------------------------------------------------------------------------------ inline

    /**
     * Inline Markdown → HTML. {@code links: false} inside link text (no nested anchors); link text shares the caller's
     * protected fragments ({@code slots}), so code spans and images inside a link label survive.
     */
    function inline(text, options = { links: true }, slots = []) {
        const keep = html => SLOT_OPEN + (slots.push(html) - 1) + SLOT_CLOSE;

        // 1. code spans, math and backslash escapes, left to right (backslashes are literal inside code and math)
        let s = '';
        const nextAt = closers(text);
        for (let i = 0; i < text.length;) {
            const c = text[i];
            if (c === '\\' && (text[i + 1] === '(' || text[i + 1] === '[')) {
                const display = text[i + 1] === '[';
                const end = nextAt(display ? '\\]' : '\\)', i + 2);
                const tex = end < 0 || end - i > MAX_FORMULA ? '' : text.slice(i + 2, end);
                if (tex.trim() && (!display || looksLikeMath(tex))) {
                    s += keep(mathHtml(tex, display, text.slice(i, end + 2)));
                    i = end + 2;
                    continue;
                }
            }
            if (c === '$') {
                const m = dollarMath(text, i, nextAt);
                const run = m ? '' : text.startsWith('$$', i) ? '$$' : '$'; // an unclosed $$ stays a pair
                s += m ? keep(m.html) : run;
                i = m ? m.end : i + run.length;
                continue;
            }
            if (c === '\\' && i + 1 < text.length && PUNCTUATION.includes(text[i + 1])) {
                s += keep(escapeHtml(text[i + 1]));
                i += 2;
                continue;
            }
            if (c !== '`') {
                s += c;
                i++;
                continue;
            }
            let j = i;
            while (text[j] === '`') j++;
            const ticks = j - i;
            let close = -1;
            for (let k = j; k < text.length;) {
                if (text[k] !== '`') {
                    k++;
                    continue;
                }
                let e = k;
                while (text[e] === '`') e++;
                if (e - k === ticks) {
                    close = k;
                    break;
                }
                k = e;
            }
            if (close < 0) {
                s += text.slice(i, j);
                i = j;
                continue;
            }
            let code = text.slice(j, close).replace(/\n/g, ' ');
            if (code.length > 2 && code.startsWith(' ') && code.endsWith(' ') && code.trim()) code = code.slice(1, -1);
            s += keep(`<code>${escapeHtml(code)}</code>`);
            i = close + ticks;
        }

        // 2a. images: stored attachments inline; any other image inside link text becomes its alt text
        s = s.replace(IMAGE, (m, label, rawUrl, t1, t2, offset, all) => {
            const url = (rawUrl.startsWith('<') ? rawUrl.slice(1, -1) : rawUrl).trim();
            // "[![thumb](…)](https://…)": the image is the label of a link, so it must not get a link of its own
            const linked = options.links && all[offset - 1] !== '[';
            if (isAttachmentUrl(url)) return keep(media(url, label.replace(SLOT, ''), t1 ?? t2, linked));
            return options.links ? m : keep(inline(label, { links: false }, slots));
        });

        if (options.links) {
            // 2b. explicit links and images (images render as links to their target, labelled with the alt text)
            s = s.replace(/(!?)\[((?:[^[\]\n]|\[[^[\]\n]*\])*)\]\(\s*(<[^<>\n]*>|(?:[^\s()]|\([^\s()]*\))+)(?:\s+(?:"([^"\n]*)"|'([^'\n]*)'))?\s*\)/g,
                (m, bang, label, rawUrl, t1, t2) => {
                    const url = rawUrl.startsWith('<') ? rawUrl.slice(1, -1) : rawUrl;
                    const labelHtml = inline(label, { links: false }, slots);
                    return keep(isSafeHref(url) ? link(url, t1 ?? t2, labelHtml || escapeHtml(url)) : labelHtml);
                });
            // 3. angle autolinks <https://…> and <mailto:…>
            s = s.replace(/<((?:https?:\/\/|mailto:)[^<>\s]+)>/gi, (m, url) => keep(link(url, null, escapeHtml(url))));
            // 4. bare HTTP(S) URLs, without trailing punctuation or emphasis markers
            s = s.replace(/(^|[^\w/])(https?:\/\/[^\s<>"'`-]+)/gi, (m, before, found) => {
                let url = found;
                let trail = '';
                const unbalanced = u => (u.match(/\)/g) || []).length > (u.match(/\(/g) || []).length;
                while (/[.,;:!?'"*_~]$/.test(url) || (url.endsWith(')') && unbalanced(url))) {
                    trail = url.slice(-1) + trail;
                    url = url.slice(0, -1);
                }
                return before + keep(link(url, null, escapeHtml(url))) + trail;
            });
        }

        // 5. escape everything that is left, then 6. emphasis on the escaped text (never across lines)
        s = escapeHtml(s)
            .replace(/~~(?=\S)([^\n]*?\S)~~/g, '<del>$1</del>')
            .replace(/\*\*\*(?=\S)([^\n]*?\S)\*\*\*/g, '<strong><em>$1</em></strong>')
            .replace(/\*\*(?=\S)([^\n]*?\S)\*\*/g, '<strong>$1</strong>')
            .replace(/(^|[^\w])__(?=\S)([^\n]*?\S)__(?!\w)/g, '$1<strong>$2</strong>')
            .replace(/\*(?=\S)([^\n*]*?\S)\*/g, '<em>$1</em>')
            .replace(/(^|[^\w])_(?=\S)([^\n_]*?\S)_(?!\w)/g, '$1<em>$2</em>');

        // 7. put the protected fragments back (link labels may hold fragments of their own)
        for (let pass = 0; pass < 8 && s.includes(SLOT_OPEN); pass++) {
            s = s.replace(SLOT, (m, k) => slots[Number(k)] ?? '');
        }
        return s.replaceAll(HARD_BREAK, '<br>');
    }

    // ------------------------------------------------------------------------------------------------ blocks

    const FENCE = /^( {0,3})(`{3,}|~{3,})(.*)$/;
    const FENCE_CLOSE = /^ {0,3}(`{3,}|~{3,})[ \t]*$/;
    const HEADING = /^ {0,3}(#{1,6})(?:[ \t]+(.*?))?[ \t]*$/;
    const HR = /^ {0,3}([-*_])(?:[ \t]*\1){2,}[ \t]*$/;
    const QUOTE = /^ {0,3}> ?(.*)$/;
    const ITEM = /^( *)([-*+]|\d{1,9}[.)])(?:([ \t]+)(.*))?$/;
    const TABLE_DELIM = /^ {0,3}\|?[ \t]*:?-+:?[ \t]*(?:\|[ \t]*:?-+:?[ \t]*)*\|?[ \t]*$/;
    const MATH_OPEN = /^ {0,3}(\$\$|\\\[)/;
    const MATH_LINES = 100; // the longest display formula looked for, in lines

    const indentOf = line => line.length - line.trimStart().length;
    const isFence = line => {
        const f = FENCE.exec(line);
        return !!f && !(f[2][0] === '`' && f[3].includes('`'));
    };
    const startsBlock = line => isFence(line) || HEADING.test(line) || HR.test(line) || QUOTE.test(line) || ITEM.test(line)
        || MATH_OPEN.test(line);

    /**
     * A display formula that starts a line, $$ … $$ or \[ … \] over one line or several: {html, next}, or null when the
     * line does not start one (no closing delimiter before a fence or within MATH_LINES lines, or text after it, which
     * makes it part of a paragraph).
     */
    function displayMath(lines, i) {
        const open = MATH_OPEN.exec(lines[i]);
        if (!open) return null;
        const close = open[1] === '$$' ? '$$' : '\\]';
        const body = [];
        for (let j = i; j < lines.length && j < i + MATH_LINES; j++) {
            const line = j === i ? lines[i].slice(open[0].length) : lines[j];
            if (j > i && isFence(line)) return null;
            const at = line.indexOf(close);
            if (at < 0) {
                body.push(line);
                continue;
            }
            if (line.slice(at + 2).trim()) return null;
            body.push(line.slice(0, at));
            const tex = body.join('\n');
            if (!tex.trim() || tex.length > MAX_FORMULA || (close === '\\]' && !looksLikeMath(tex))) return null;
            const trimmed = tex.trim();
            const ml = root.PromptBackupMath ? root.PromptBackupMath.toMathML(trimmed, { display: true }) : null;
            const html = ml ? `<span class="math math-block" data-tex="${escapeHtml(trimmed)}">${ml}</span>`
                : `<pre class="tex"><code>${escapeHtml(lines.slice(i, j + 1).join('\n').trim())}</code></pre>`;
            return { html, next: j + 1 };
        }
        return null;
    }

    function splitRow(line) {
        let row = line.trim();
        if (row.startsWith('|')) row = row.slice(1);
        if (row.endsWith('|') && !row.endsWith('\\|')) row = row.slice(0, -1);
        const cells = [];
        let cell = '';
        for (let i = 0; i < row.length; i++) {
            if (row[i] === '\\' && row[i + 1] === '|') {
                cell += '|';
                i++;
            } else if (row[i] === '|') {
                cells.push(cell.trim());
                cell = '';
            } else {
                cell += row[i];
            }
        }
        cells.push(cell.trim());
        return cells;
    }

    function isTableStart(lines, i) {
        return i + 1 < lines.length && lines[i].includes('|') && lines[i + 1].includes('|')
            && TABLE_DELIM.test(lines[i + 1]) && splitRow(lines[i]).length === splitRow(lines[i + 1]).length;
    }

    function table(lines, i) {
        const header = splitRow(lines[i]);
        const align = splitRow(lines[i + 1]).map(d => (/^:-+:$/.test(d) ? 'center' : /^:-+$/.test(d) ? 'left'
            : /^-+:$/.test(d) ? 'right' : ''));
        const cell = (tag, text, k) => `<${tag}${align[k] ? ` style="text-align:${align[k]}"` : ''}>${inline(text)}</${tag}>`;
        const rows = [];
        let j = i + 2;
        while (j < lines.length && lines[j].trim() && lines[j].includes('|')) {
            const cells = splitRow(lines[j]);
            rows.push(`<tr>${header.map((h, k) => cell('td', cells[k] ?? '', k)).join('')}</tr>`);
            j++;
        }
        const html = `<table>\n<thead>\n<tr>${header.map((h, k) => cell('th', h, k)).join('')}</tr>\n</thead>\n`
            + `<tbody>\n${rows.join('\n')}${rows.length ? '\n' : ''}</tbody>\n</table>`;
        return { html, next: j };
    }

    function list(lines, i) {
        const first = ITEM.exec(lines[i]);
        const baseIndent = first[1].length;
        const ordered = /\d/.test(first[2]);
        const start = ordered ? parseInt(first[2], 10) : 1;
        const items = [];
        let loose = false;
        while (i < lines.length) {
            if (!lines[i].trim()) {
                let j = i;
                while (j < lines.length && !lines[j].trim()) j++;
                const sibling = j < lines.length ? ITEM.exec(lines[j]) : null;
                if (!sibling || sibling[1].length !== baseIndent || /\d/.test(sibling[2]) !== ordered || HR.test(lines[j])) break;
                loose = true;
                i = j;
            }
            const m = ITEM.exec(lines[i]);
            if (!m || m[1].length !== baseIndent || /\d/.test(m[2]) !== ordered || HR.test(lines[i])) break;
            const gap = m[3] ? Math.min(m[3].length, 4) : 1;
            const contentIndent = baseIndent + m[2].length + gap;
            const body = [m[4] ?? ''];
            let sawBlank = false;
            i++;
            while (i < lines.length) {
                const line = lines[i];
                if (!line.trim()) {
                    let j = i;
                    while (j < lines.length && !lines[j].trim()) j++;
                    if (j < lines.length && indentOf(lines[j]) >= contentIndent) {
                        body.push('');
                        sawBlank = true;
                        i++;
                        continue;
                    }
                    break;
                }
                const ind = indentOf(line);
                if (ind >= contentIndent) {
                    body.push(line.slice(contentIndent));
                } else if (ITEM.test(line) && ind > baseIndent) {
                    body.push(line.slice(ind)); // a nested item indented less than the content
                } else if (ITEM.test(line) || startsBlock(line) || sawBlank) {
                    break;
                } else {
                    body.push(line.trim()); // lazy continuation line
                }
                i++;
            }
            if (sawBlank && body.some(l => l.trim()) && body.slice(1).some(l => !l.trim())) loose = true;
            items.push(body);
        }
        const html = items.map(body => {
            let task = '';
            const t = /^\[([ xX])\](?:[ \t]+|$)/.exec(body[0]);
            if (t) {
                task = `<input type="checkbox" disabled${t[1] === ' ' ? '' : ' checked'}> `;
                body[0] = body[0].slice(t[0].length);
            }
            return `<li>${task}${blocks(body, !loose).join('\n')}</li>`;
        });
        const open = ordered ? `<ol${start !== 1 ? ` start="${start}"` : ''}>` : '<ul>';
        return { html: `${open}\n${html.join('\n')}\n${ordered ? '</ol>' : '</ul>'}`, next: i };
    }

    /** Lines → array of block HTML strings; {@code tight} renders paragraphs without <p> (tight list items). */
    function blocks(lines, tight = false) {
        const out = [];
        let i = 0;
        while (i < lines.length) {
            const line = lines[i];
            if (!line.trim()) {
                i++;
                continue;
            }
            if (isFence(line)) {
                const f = FENCE.exec(line);
                const indent = f[1].length;
                const fence = f[2];
                const lang = (f[3].trim().split(/\s+/)[0] || '').replace(/[^\w+#.-]/g, '');
                const code = [];
                i++;
                while (i < lines.length) {
                    const c = FENCE_CLOSE.exec(lines[i]);
                    if (c && c[1][0] === fence[0] && c[1].length >= fence.length) {
                        i++;
                        break;
                    }
                    code.push(indent ? lines[i].replace(new RegExp(`^ {0,${indent}}`), '') : lines[i]);
                    i++;
                }
                out.push(`<pre><code${lang ? ` class="language-${escapeHtml(lang)}"` : ''}>`
                    + `${escapeHtml(code.length ? `${code.join('\n')}\n` : '')}</code></pre>`);
                continue;
            }
            const formula = displayMath(lines, i);
            if (formula) {
                out.push(formula.html);
                i = formula.next;
                continue;
            }
            const h = HEADING.exec(line);
            if (h) {
                const text = (h[2] ?? '').replace(/(?:^|[ \t]+)#+[ \t]*$/, '');
                out.push(`<h${h[1].length}>${inline(text)}</h${h[1].length}>`);
                i++;
                continue;
            }
            if (HR.test(line)) {
                out.push('<hr>');
                i++;
                continue;
            }
            if (QUOTE.test(line)) {
                const inner = [];
                while (i < lines.length && lines[i].trim()) {
                    const q = QUOTE.exec(lines[i]);
                    if (q) {
                        inner.push(q[1]);
                    } else if (!startsBlock(lines[i])) {
                        inner.push(lines[i]); // lazy continuation
                    } else {
                        break;
                    }
                    i++;
                }
                out.push(`<blockquote>\n${blocks(inner).join('\n')}\n</blockquote>`);
                continue;
            }
            if (isTableStart(lines, i)) {
                const t = table(lines, i);
                out.push(t.html);
                i = t.next;
                continue;
            }
            if (ITEM.test(line)) {
                const l = list(lines, i);
                out.push(l.html);
                i = l.next;
                continue;
            }
            const para = [line];
            i++;
            while (i < lines.length && lines[i].trim() && !startsBlock(lines[i]) && !isTableStart(lines, i)) {
                para.push(lines[i]);
                i++;
            }
            const text = para.map((l, k) => {
                const last = k === para.length - 1;
                let s = l.replace(/^[ \t]+/, '');
                if (!last && s.endsWith('\\')) return s.slice(0, -1) + HARD_BREAK;
                if (!last && / {2,}$/.test(s)) return s.trimEnd() + HARD_BREAK;
                return last ? s.trimEnd() : s;
            }).join('\n');
            const html = inline(text);
            out.push(tight ? html : `<p>${html}</p>`);
        }
        return out;
    }

    function renderMarkdown(src) {
        if (src == null) return '';
        const text = String(src).replace(/[-]/g, '�').replace(/\r\n?/g, '\n');
        const lines = text.split('\n').map(l => l.replace(/^[ \t]+/, ws => ws.replace(/\t/g, '    ')));
        return blocks(lines).join('\n');
    }

    const api = { renderMarkdown, escapeHtml, isSafeHref, isAttachmentUrl };
    root.PromptBackupMarkdown = api;
    if (typeof module === 'object' && module.exports) module.exports = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
