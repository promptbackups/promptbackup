// Adds a "Save note" button to every AI answer and talks to the background worker (which owns all API calls).
(() => {
    if (window.__promptBackupLoaded) return;
    window.__promptBackupLoaded = true;

    const adapter = window.PromptBackupAdapters?.detect(location.hostname, document) ?? null;
    const Media = window.PromptBackupMedia;
    const turndown = createTurndown();

    // ---------------------------------------------------------------- HTML → Markdown
    function createTurndown() {
        if (!window.TurndownService) return null;
        const td = new window.TurndownService({
            headingStyle: 'atx', codeBlockStyle: 'fenced', bulletListMarker: '-', emDelimiter: '_', strongDelimiter: '**',
        });
        if (window.turndownPluginGfm) td.use(window.turndownPluginGfm.gfm);
        td.remove(['button', 'svg', 'style', 'script', 'noscript', 'canvas', 'textarea', 'input']);
        // Chat UIs wrap code in <pre> with toolbars ("Copy code", language label) before the <code> element.
        td.addRule('pbCodeBlock', {
            filter: node => node.nodeName === 'PRE' && !!node.querySelector('code'),
            replacement: (_content, node) => {
                const code = node.querySelector('code');
                const lang = ((code.className || '').match(/language-([\w+#.-]+)/) || [])[1] || '';
                const body = code.textContent.replace(/\n$/, '');
                const fence = body.includes('```') ? '~~~~' : '```';
                return `\n\n${fence}${lang}\n${body}\n${fence}\n\n`;
            },
        });
        // Images that are not copied (right-click selections): a link to the absolute http(s) URL, else the alt text.
        td.addRule('pbImage', {
            filter: 'img',
            replacement: (_content, node) => {
                const alt = Media.label(node.getAttribute('alt') || node.getAttribute('title'));
                return Media.isHttp(node.src) ? `![${alt}](${node.src})` : alt;
            },
        });
        // Media being copied (added last, so checked first): snapshot() left a placeholder for the final Markdown.
        td.addRule('pbMedia', {
            filter: node => node.nodeName === 'IMG' && node.hasAttribute('data-pb-media'),
            replacement: (_content, node) => node.getAttribute('data-pb-media'),
        });
        return td;
    }

    /** Markdown of an element; with a collector its images, videos, audio, charts and diagrams become copies. */
    function toMarkdown(node, collector = null) {
        if (!turndown) return (node.innerText ?? node.textContent ?? '').trim();
        return turndown.turndown(snapshot(node, collector)).trim();
    }

    // ---------------------------------------------------------------- media and references
    const MEDIA = 'img, video, audio, canvas, svg, iframe, button';
    const SVG_STYLE = ['fill', 'fill-opacity', 'fill-rule', 'stroke', 'stroke-width', 'stroke-opacity', 'stroke-dasharray',
        'stroke-linecap', 'stroke-linejoin', 'opacity', 'color', 'font-family', 'font-size', 'font-weight', 'font-style',
        'text-anchor', 'dominant-baseline', 'visibility', 'display'];

    /**
     * A detached copy of the answer for Turndown. Live media are read from the page (a copy has no pixels, sizes or
     * current sources) and swapped in the copy for placeholders: images, video and audio, canvases (charts) and large
     * SVGs (diagrams) as files to copy; embedded players as links; icons dropped; buttons that hold links (citation
     * chips) unwrapped so the links survive, other buttons left for Turndown to remove.
     */
    function snapshot(node, collector) {
        const live = [...(node.querySelectorAll?.(MEDIA) ?? [])];
        const clone = node.cloneNode(true);
        const copies = [...(clone.querySelectorAll?.(MEDIA) ?? [])]; // same document order as `live`
        const consumed = [];
        live.forEach((el, i) => {
            if (el.closest('.pb-save-wrap') || consumed.some(c => c.contains(el))) return;
            if (transform(el, copies[i], collector)) consumed.push(el);
        });
        clone.querySelectorAll?.('.pb-save-wrap').forEach(n => n.remove());
        return clone;
    }

    function placeholder(token, block) {
        const img = document.createElement('img');
        img.setAttribute('data-pb-media', token);
        if (!block) return img;
        const p = document.createElement('p');
        p.append(img);
        return p;
    }

    /** Swaps one media element in the copy; true when its whole subtree is dealt with. */
    function transform(el, copy, collector) {
        const tag = el.nodeName.toUpperCase();
        if (tag === 'BUTTON') {
            if (el.querySelector('a[href]')) {
                copy.replaceWith(...copy.childNodes); // keep the links (and look at the media inside)
                return false;
            }
            return true; // Turndown removes it; its icons are not worth copying
        }
        if (tag === 'IFRAME') {
            const page = Media.isHttp(el.src) ? Media.embedPageUrl(el.src) : null;
            if (page) {
                const a = document.createElement('a');
                a.href = page;
                a.textContent = el.title?.trim() || 'Embedded content';
                const p = document.createElement('p');
                p.append(a);
                copy.replaceWith(p);
            } else {
                copy.remove();
            }
            return true;
        }
        if (!collector) return true; // plain conversion: Turndown's rules handle img/video, drop canvas/svg
        const rect = el.getBoundingClientRect();
        if (tag === 'IMG') {
            if (Media.isIcon({ width: rect.width, height: rect.height, naturalWidth: el.naturalWidth,
                naturalHeight: el.naturalHeight })) {
                const alt = (el.alt || '').trim();
                if ([...alt].length <= 2 && alt) copy.replaceWith(document.createTextNode(alt)); else copy.remove(); // emoji stay
                return true;
            }
            const src = el.currentSrc || el.src;
            const token = src && collector.add({ kind: 'image', src, alt: el.alt || el.title,
                filename: Media.filenameHint(src, 'image') });
            if (token) copy.replaceWith(placeholder(token, false));
            return true;
        }
        if (tag === 'VIDEO' || tag === 'AUDIO') {
            const kind = tag === 'VIDEO' ? 'video' : 'audio';
            const src = el.currentSrc || el.src || el.querySelector('source[src]')?.src || '';
            const token = collector.add({ kind, src, alt: el.getAttribute('aria-label') || el.title,
                filename: Media.filenameHint(src, kind) });
            if (token) copy.replaceWith(placeholder(token, true)); else copy.remove();
            return true;
        }
        if (tag === 'CANVAS') {
            if (rect.width < 64 || rect.height < 64) return true;
            let src = '';
            try { src = el.toDataURL('image/png'); } catch { return true; } // tainted by cross-origin pixels
            const token = collector.add({ kind: 'image', src, alt: el.getAttribute('aria-label') || 'chart',
                filename: 'chart.png' });
            if (token) copy.replaceWith(placeholder(token, true));
            return true;
        }
        if (tag === 'SVG') {
            if (rect.width < 120 || rect.height < 80) return true; // icons
            const token = collector.add({ kind: 'image', src: svgDataUrl(el, rect),
                alt: el.getAttribute('aria-label') || el.querySelector('title')?.textContent || 'diagram',
                filename: 'diagram.svg' });
            if (token) copy.replaceWith(placeholder(token, true));
            return true;
        }
        return false;
    }

    /**
     * Media the site shows in the answer but outside its text element (generated images below ChatGPT's or Gemini's
     * text), as Markdown to append; a file already collected (e.g. a blurred backdrop copy) is not added twice.
     */
    function outsideMedia(answer, content, collector) {
        if (!turndown || content === answer) return '';
        const box = document.createElement('div');
        for (const el of answer.querySelectorAll('img, video, audio, canvas')) {
            if (content.contains(el) || el.closest('.pb-save-wrap')) continue;
            const src = el.currentSrc || el.src || '';
            if (src && collector.items.some(item => item.src === src)) continue;
            const copy = el.cloneNode(true);
            box.append(copy);
            transform(el, copy, collector);
        }
        return turndown.turndown(box).trim();
    }

    /** A standalone SVG file: the page's CSS does not travel, so the computed look is written onto every element. */
    function svgDataUrl(svg, rect) {
        const copy = svg.cloneNode(true);
        const liveEls = [svg, ...svg.querySelectorAll('*')];
        const copyEls = [copy, ...copy.querySelectorAll('*')];
        liveEls.forEach((el, i) => {
            const cs = getComputedStyle(el);
            copyEls[i].setAttribute('style', SVG_STYLE.map(p => `${p}:${cs.getPropertyValue(p)}`).join(';'));
        });
        copy.setAttribute('xmlns', 'http://www.w3.org/2000/svg');
        copy.setAttribute('width', String(Math.round(rect.width)));
        copy.setAttribute('height', String(Math.round(rect.height)));
        return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(new XMLSerializer().serializeToString(copy))}`;
    }

    function isSiteUrl(url) {
        try {
            const host = new URL(url).hostname.toLowerCase();
            return [location.hostname, ...(adapter?.hosts ?? [])].some(h => host === h || host.endsWith(`.${h}`));
        } catch {
            return true;
        }
    }

    /** The largest ancestor that holds this answer and no other answer or question: one turn of the chat. */
    function turnOf(answer) {
        let turn = null;
        for (let el = answer.parentElement, depth = 0; el && el !== document.body && depth < 8; el = el.parentElement, depth++) {
            if (adapter.findAnswers(el).length > 1 || el.querySelector(adapter.questions)) break;
            turn = el;
        }
        return turn;
    }

    /**
     * Every outside link of the answer (citation chips, [data-url] chips) and of its turn (a sources panel next to
     * the answer); links to the AI site itself are left out.
     */
    function referenceLinks(answer, content) {
        const links = [];
        const add = (url, text) => { if (Media.isHttp(url) && !isSiteUrl(url)) links.push({ url, text }); };
        const textOf = el => el.textContent || el.getAttribute('aria-label') || el.title || '';
        content.querySelectorAll('a[href]').forEach(a => add(a.href, textOf(a)));
        content.querySelectorAll('[data-url], [data-href]').forEach(el => add(el.dataset.url || el.dataset.href, textOf(el)));
        turnOf(answer)?.querySelectorAll('a[href]').forEach(a => { if (!content.contains(a)) add(a.href, textOf(a)); });
        return links;
    }

    // ---------------------------------------------------------------- copying media into PromptBackup
    const CHUNK = 4 * 1024 * 1024; // bytes per message to the worker (base64 grows it by a third)
    const OFFLINE = /not reachable/;

    function blobToBase64(blob) {
        return new Promise((resolve, reject) => {
            const reader = new FileReader();
            reader.onload = () => resolve(String(reader.result).slice(String(reader.result).indexOf(',') + 1));
            reader.onerror = () => reject(reader.error);
            reader.readAsDataURL(blob);
        });
    }

    /** blob:, data: and same-origin files, read with the page's own access (sign-in cookies included). */
    async function fetchInPage(src) {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), 60_000);
        try {
            const response = await fetch(src, { credentials: 'include', signal: controller.signal });
            if (!response.ok) throw new Error(`the site answered ${response.status}`);
            const blob = await response.blob();
            if (blob.size > Media.MAX_BYTES) throw new Error('larger than 100 MB');
            return blob;
        } finally {
            clearTimeout(timer);
        }
    }

    async function uploadBlob(blob, item) {
        const sourceUrl = Media.isHttp(item.src) ? item.src : location.href;
        const begin = await send({ type: 'pb:upload-begin', contentType: blob.type, filename: item.filename, sourceUrl,
            size: blob.size });
        if (!begin.ok) throw new Error(begin.error);
        for (let offset = 0; offset < blob.size; offset += CHUNK) {
            const part = await send({ type: 'pb:upload-part', id: begin.id, data: await blobToBase64(blob.slice(offset, offset + CHUNK)) });
            if (!part.ok) throw new Error(part.error);
        }
        const end = await send({ type: 'pb:upload-end', id: begin.id });
        if (!end.ok) throw new Error(end.error);
        return end.attachment;
    }

    /** Other sites' files go through the worker (no CORS limits, the user's cookies); the page reads its own. */
    async function copyOne(item) {
        if (!item.src) throw new Error('no source');
        let sameOrigin = !Media.isHttp(item.src);
        try { sameOrigin ||= new URL(item.src).origin === location.origin; } catch { /* not a URL */ }
        if (!sameOrigin) {
            const viaWorker = await send({ type: 'pb:upload-url', url: item.src, filename: item.filename });
            if (viaWorker.ok) return viaWorker.attachment;
            if (OFFLINE.test(viaWorker.error)) throw new Error(viaWorker.error);
        }
        return uploadBlob(await fetchInPage(item.src), item);
    }

    /** Fills results[i] (attachment, or null if this item cannot be copied); stops when PromptBackup is offline. */
    async function copyMedia(items, results, progress) {
        for (let i = 0; i < items.length; i++) {
            if (results[i]) continue; // copied by an earlier attempt
            progress(i, items.length, items[i].kind);
            try {
                results[i] = await copyOne(items[i]);
            } catch (e) {
                if (OFFLINE.test(e.message)) throw e;
                results[i] = null;
                console.info(`PromptBackup: kept a link instead of a copy (${e.message}):`, items[i].src.slice(0, 200));
            }
        }
    }

    function send(message) {
        return new Promise(resolve => {
            try {
                chrome.runtime.sendMessage(message, response => {
                    const lastError = chrome.runtime.lastError;
                    resolve(lastError ? { ok: false, error: lastError.message } : (response ?? { ok: false, error: 'No response' }));
                });
            } catch (e) {
                resolve({ ok: false, error: 'The extension was reloaded — refresh this page' });
            }
        });
    }

    // ---------------------------------------------------------------- Save buttons
    function decorate() {
        if (!adapter) return;
        for (const answer of adapter.findAnswers(document)) {
            if (answer.querySelector(':scope > .pb-save-wrap')) continue;
            const wrap = document.createElement('div');
            wrap.className = 'pb-save-wrap';
            const button = document.createElement('button');
            button.type = 'button';
            button.className = 'pb-save-btn';
            button.title = 'Save this answer to PromptBackup notes';
            button.textContent = 'Save note';
            button.addEventListener('click', event => {
                event.preventDefault();
                event.stopPropagation();
                openPanel(answer);
            });
            wrap.append(button);
            answer.append(wrap);
        }
    }

    let scheduled = false;
    const observer = new MutationObserver(() => {
        if (scheduled) return;
        scheduled = true;
        setTimeout(() => { scheduled = false; decorate(); }, 400);
    });
    if (adapter) {
        decorate();
        observer.observe(document.body, { childList: true, subtree: true });
    }

    // ---------------------------------------------------------------- Panel (Shadow DOM, isolated from site CSS)
    const PANEL_CSS = `
      :host { all: initial; }
      .panel { position: fixed; z-index: 2147483647; right: 20px; bottom: 20px; width: 380px; max-width: calc(100vw - 40px);
        background: #fff; color: #1d2b27; border-radius: 10px; box-shadow: 0 12px 40px rgba(0,0,0,.28);
        font: 13px/1.4 -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif; overflow: hidden; }
      .head { background: #00796b; color: #fff; padding: 10px 14px; font-weight: 600; display: flex; align-items: center; }
      .head span { flex: 1; }
      .x { all: unset; cursor: pointer; font-size: 18px; line-height: 1; padding: 0 4px; }
      .body { padding: 12px 14px 4px; }
      label { display: block; font-size: 12px; color: #3f4f4a; margin: 8px 0 3px; font-weight: 500; }
      input[type=text] { width: 100%; box-sizing: border-box; padding: 7px 9px; border: 1px solid #c9d5d1;
        border-radius: 6px; font: inherit; color: inherit; background: #fff; }
      input[type=text]:focus { outline: none; border-color: #00897b; box-shadow: 0 0 0 2px #eaf3f0; }
      .row { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
      .check { display: flex; gap: 6px; align-items: center; margin: 10px 0 4px; font-size: 12px; color: #44544f; }
      .stats { color: #6a7a75; font-size: 12px; margin-top: 6px; }
      .foot { display: flex; gap: 8px; justify-content: flex-end; align-items: center; padding: 10px 14px 14px; }
      .msg { flex: 1; font-size: 12px; }
      .msg.err { color: #b3412e; } .msg.ok { color: #00796b; }
      button.btn { all: unset; cursor: pointer; padding: 7px 14px; border-radius: 6px; font-weight: 500; }
      button.btn.cancel { border: 1px solid #c9d5d1; color: #1d2b27; background: #fff; }
      button.btn.save { background: #00796b; color: #fff; } button.btn.save:hover { background: #00695c; }
      button.btn:focus-visible { outline: 2px solid #00897b; outline-offset: 2px; }
      button.btn.save[disabled] { opacity: .6; cursor: default; }`;

    let panelHost = null;

    function closePanel() {
        panelHost?.remove();
        panelHost = null;
    }

    async function openPanel(answerEl) {
        closePanel();
        const content = adapter.content(answerEl);
        const collector = Media.createCollector();
        let answer = toMarkdown(content, collector);
        const outside = outsideMedia(answerEl, content, collector);
        if (outside) answer = answer ? `${answer}\n\n${outside}` : outside;
        const sources =Media.sourcesSection(answer, referenceLinks(answerEl, content));
        answer += sources;
        const sourceCount = (sources.match(/^\d+\. /gm) || []).length;
        const results = []; // copies made so far (kept if saving has to be retried)
        const question = adapter.questionFor(answerEl, document);
        panelHost = document.createElement('div');
        panelHost.setAttribute('data-promptbackup', 'panel');
        const root = panelHost.attachShadow({ mode: 'closed' });
        root.innerHTML = `<style>${PANEL_CSS}</style>
          <div class="panel" role="dialog" aria-label="Save to PromptBackup">
            <div class="head"><span>Save to PromptBackup notes</span><button class="x" aria-label="Close">×</button></div>
            <div class="body">
              <div class="row">
                <div><label for="ws">Workspace</label><input type="text" id="ws" list="ws-list" maxlength="255"></div>
                <div><label for="nb">Notebook</label><input type="text" id="nb" list="nb-list" maxlength="255"></div>
              </div>
              <label for="title">Title</label><input type="text" id="title" maxlength="500" placeholder="from the question when empty">
              <label for="tags">Tags</label><input type="text" id="tags" placeholder="comma separated">
              <label class="check"><input type="checkbox" id="inc" checked> Keep my question as the note's source</label>
              <div class="stats"></div>
              <datalist id="ws-list"></datalist><datalist id="nb-list"></datalist>
            </div>
            <div class="foot"><span class="msg" role="status"></span>
              <button class="btn cancel">Cancel</button><button class="btn save">Save note</button></div>
          </div>`;
        document.documentElement.append(panelHost);
        const $ = sel => root.querySelector(sel);
        const media = Media.summary(collector.items);
        // copies of other sites' files need the optional access switched on in the toolbar popup
        const otherSitesAllowed = async () => { const r = await send({ type: 'pb:media-access' }); return !!(r.ok && r.allowed); };
        const copies = media && !(await otherSitesAllowed()) ? 'copies are saved where the site allows it' : 'copies are saved';
        $('.stats').textContent = `Answer: ${answer.length.toLocaleString()} characters`
            + (media ? ` · ${media} (${copies})` : '')
            + (sourceCount ? ` · ${sourceCount} source${sourceCount === 1 ? '' : 's'}` : '')
            + (question ? ` · Question: ${question.length.toLocaleString()}` : ' · no question found');
        const inc = $('#inc');
        if (!question) { inc.checked = false; inc.disabled = true; }
        $('.x').addEventListener('click', closePanel);
        $('.cancel').addEventListener('click', closePanel);
        root.addEventListener('keydown', e => { if (e.key === 'Escape') closePanel(); });

        const fillOptions = (list, names) => list.replaceChildren(...names.map(n => Object.assign(document.createElement('option'), { value: n })));
        const lookup = await send({ type: 'pb:lookup', workspace: '' });
        const msg = $('.msg');
        if (!lookup.ok) {
            msg.className = 'msg err';
            msg.textContent = lookup.error;
        } else {
            $('#ws').value = lookup.settings.workspace;
            $('#nb').value = lookup.settings.notebook;
            $('#tags').placeholder = `default: ${[adapter.id, lookup.settings.tags].filter(Boolean).join(', ')}`;
            fillOptions($('#ws-list'), lookup.workspaces);
            fillOptions($('#nb-list'), lookup.notebooks);
        }
        $('#ws').addEventListener('change', async () => {
            const r = await send({ type: 'pb:lookup', workspace: $('#ws').value });
            if (r.ok) fillOptions($('#nb-list'), r.notebooks);
        });
        $('#title').focus();

        $('.save').addEventListener('click', async () => {
            const save = $('.save');
            save.disabled = true;
            msg.className = 'msg';
            const total = collector.items.length;
            try {
                await copyMedia(collector.items, results, (i, n, kind) => { msg.textContent = `Copying ${kind} ${i + 1} of ${n}…`; });
            } catch (e) {
                save.disabled = false;
                msg.className = 'msg err';
                msg.textContent = e.message;
                return;
            }
            msg.textContent = 'Saving…';
            const result = await send({
                type: 'pb:save-answer',
                data: {
                    siteId: adapter.id, answer: collector.finish(answer, results), question,
                    form: { workspace: $('#ws').value, notebook: $('#nb').value, title: $('#title').value,
                        tags: $('#tags').value, includeQuestion: inc.checked },
                },
            });
            if (result.ok) {
                const missed = collector.items.filter((item, i) => !results[i]).length;
                msg.className = 'msg ok';
                msg.textContent = result.message + Media.missedText(missed, total, !missed || await otherSitesAllowed());
                setTimeout(closePanel, missed ? 9000 : 1600);
            } else {
                save.disabled = false;
                msg.className = 'msg err';
                msg.textContent = result.error;
            }
        });
    }

    // ---------------------------------------------------------------- Toasts + background requests
    function toast(text, isError) {
        const host = document.createElement('div');
        const root = host.attachShadow({ mode: 'closed' });
        root.innerHTML = `<style>:host{all:initial}.t{position:fixed;right:20px;bottom:20px;max-width:360px;padding:10px 14px;
          border-radius:8px;color:#fff;background:${isError ? '#b3412e' : '#00796b'};box-shadow:0 6px 20px rgba(0,0,0,.25);
          font:13px/1.4 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,Arial,sans-serif;z-index:2147483647}</style>
          <div class="t" role="status"></div>`;
        root.querySelector('.t').textContent = text;
        document.documentElement.append(host);
        setTimeout(() => host.remove(), isError ? 6000 : 3500);
    }

    chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
        if (message?.type === 'pb:selection') {
            const selection = window.getSelection();
            if (!selection || selection.isCollapsed || !selection.rangeCount) {
                sendResponse({ markdown: '' });
                return;
            }
            const box = document.createElement('div');
            for (let i = 0; i < selection.rangeCount; i++) box.append(selection.getRangeAt(i).cloneContents());
            sendResponse({ markdown: toMarkdown(box) || selection.toString() });
        } else if (message?.type === 'pb:toast') {
            toast(message.text, message.error);
            sendResponse({ ok: true });
        } else if (message?.type === 'pb:count') {
            sendResponse({ site: adapter?.id ?? null, answers: adapter ? adapter.findAnswers(document).length : 0 });
        }
    });
})();
