// Pure helpers for copying an answer's images, videos and references (no DOM access, unit-tested with Node).
// Browser: a classic content script exposing window.PromptBackupMedia. Node: module.exports.
(function (root) {
    'use strict';

    /** Most media items copied from one answer (a runaway page must not upload hundreds of files). */
    const MAX_ITEMS = 40;
    /** Largest file sent to PromptBackup (its default promptstore.attachments.max-bytes). */
    const MAX_BYTES = 100 * 1024 * 1024;
    /** Images at most this big on screen are icons (favicons in citation chips, avatars, emoji). */
    const ICON_PX = 32;

    const VIDEO_HOSTS = [
        [/^(?:www\.|m\.)?youtube(?:-nocookie)?\.com$/i, /^\/embed\/([\w-]{6,})/, id => `https://www.youtube.com/watch?v=${id}`],
        [/^player\.vimeo\.com$/i, /^\/video\/(\d+)/, id => `https://vimeo.com/${id}`],
    ];

    function isHttp(url) {
        return /^https?:\/\//i.test(String(url ?? ''));
    }

    /** Embedded players → the page people would open: youtube.com/embed/ID → youtube.com/watch?v=ID. */
    function embedPageUrl(src) {
        try {
            const url = new URL(src);
            for (const [host, path, page] of VIDEO_HOSTS) {
                const m = host.test(url.hostname) && path.exec(url.pathname);
                if (m) return page(m[1]);
            }
            return url.href;
        } catch {
            return null;
        }
    }

    /** True for icons: rendered (or, when not rendered, natural) size at most 32×32 px. */
    function isIcon({ width = 0, height = 0, naturalWidth = 0, naturalHeight = 0 }) {
        if (width > 0 || height > 0) return width <= ICON_PX && height <= ICON_PX;
        if (naturalWidth > 0 || naturalHeight > 0) return naturalWidth <= ICON_PX && naturalHeight <= ICON_PX;
        return false; // unknown size (not loaded yet): keep it
    }

    /** Text for a Markdown link label / image alt: one line, brackets and backslashes escaped. */
    function label(text) {
        return String(text ?? '').replace(/\s+/g, ' ').trim().replace(/([\\[\]])/g, '\\$1');
    }

    /** A file name hint from the URL ("…/Chart%201.png?x" → "Chart 1.png"); the server cleans and re-extends it. */
    function filenameHint(src, fallback) {
        if (isHttp(src)) {
            try {
                const last = decodeURIComponent(new URL(src).pathname.split('/').pop() || '');
                if (last) return last.slice(0, 120);
            } catch { /* keep the fallback */ }
        }
        return fallback;
    }

    /**
     * Collects the media of one answer. Each item gets an opaque placeholder (letters and digits only, so neither
     * Turndown nor Markdown touches it) that {@link finish} later replaces with the item's Markdown.
     */
    function createCollector(nonce = Math.random().toString(36).slice(2, 10)) {
        const items = [];
        return {
            items,
            /** {kind: 'image'|'video'|'audio', src, alt, filename} → placeholder, or '' when the limit is reached. */
            add(item) {
                if (items.length >= MAX_ITEMS) return '';
                items.push(item);
                return `PBMEDIA${nonce}X${items.length - 1}X`;
            },
            /**
             * Replaces the placeholders: results[i] = the stored attachment ({url}) or null when copying failed. A
             * failed http(s) item keeps its original URL (shown as a link); a failed page-only one (blob:/data:)
             * becomes a short italic note, since its URL means nothing outside the page.
             */
            finish(markdown, results) {
                return markdown.replace(new RegExp(`PBMEDIA${nonce}X(\\d+)X`, 'g'), (m, i) => {
                    const item = items[Number(i)];
                    if (!item) return m;
                    const result = results[Number(i)];
                    const alt = label(item.alt) || (item.kind === 'image' ? '' : item.kind);
                    if (result?.url) return `![${alt}](${result.url})`;
                    if (isHttp(item.src)) return `![${alt || item.kind}](${item.src})`;
                    return `_(${item.kind} not saved${alt ? `: ${alt}` : ''})_`;
                });
            },
        };
    }

    /**
     * "**Sources**" list of the links that are not in the Markdown yet (citation chips, a sources panel next to
     * the answer), deduplicated by URL; '' when there are none.
     */
    function sourcesSection(markdown, links) {
        const seen = new Set();
        const lines = [];
        for (const link of links) {
            const url = link?.url;
            if (!isHttp(url) || seen.has(url) || markdown.includes(url)) continue;
            seen.add(url);
            let text = label(link.text);
            if (!text || text === url) {
                try { text = new URL(url).hostname.replace(/^www\./, ''); } catch { text = url; }
            }
            lines.push(`${lines.length + 1}. [${text}](${url})`);
        }
        return lines.length ? `\n\n**Sources**\n\n${lines.join('\n')}` : '';
    }

    function plural(n, word) {
        return `${n} ${word}${n === 1 ? '' : 's'}`;
    }

    /** "2 images, 1 video" (empty when there is nothing). */
    function summary(items) {
        const counts = { image: 0, video: 0, audio: 0 };
        for (const item of items) counts[item.kind] = (counts[item.kind] ?? 0) + 1;
        return [['image', 'image'], ['video', 'video'], ['audio', 'audio file']]
            .filter(([kind]) => counts[kind]).map(([kind, word]) => plural(counts[kind], word)).join(', ');
    }

    /**
     * The end of the "saved" message when some files could not be copied. Without access to other sites (an optional
     * permission switched on in the toolbar popup) it says how to get copies next time.
     */
    function missedText(missed, total, otherSitesAllowed) {
        if (!missed) return '';
        const files = `${missed} of ${plural(total, 'media file')}`;
        return otherSitesAllowed
            ? ` — ${files} could not be copied and stay links`
            : ` — ${files} stay links. To keep copies of files from other sites, switch on `
                + '"Copy files from other sites" in the PromptBackup toolbar button';
    }

    const api = { MAX_BYTES, MAX_ITEMS, createCollector, embedPageUrl, filenameHint, isHttp, isIcon, label,
        missedText, sourcesSection, summary };
    root.PromptBackupMedia = api;
    if (typeof module === 'object' && module.exports) module.exports = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
