// "Insert prompt": a button beside the AI site's chat box (and the Alt+Shift+L shortcut) opens the prompt library in a
// closed Shadow DOM, and puts the prompt picked, its {{fields}} filled in, into the chat box, unsent. Nothing is asked
// of PromptBackup until the panel is opened.
(() => {
    if (window.__promptBackupInsertLoaded) return;
    window.__promptBackupInsertLoaded = true;

    const adapter = window.PromptBackupAdapters?.detect(location.hostname, document) ?? null;
    if (!adapter) return;
    const Prompts = window.PromptBackupPrompts;

    function send(message) {
        return new Promise(resolve => {
            try {
                chrome.runtime.sendMessage(message, response => {
                    const lastError = chrome.runtime.lastError;
                    resolve(lastError ? { ok: false, error: lastError.message }
                        : (response ?? { ok: false, error: 'No response' }));
                });
            } catch {
                resolve({ ok: false, error: 'The extension was reloaded. Refresh this page' });
            }
        });
    }

    // ---------------------------------------------------------------- the button beside the chat box
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'pb-insert-btn';
    button.textContent = 'Insert prompt';
    button.title = 'Put a prompt from your PromptBackup library into the chat box (Alt+Shift+L)';
    button.hidden = true;
    button.addEventListener('click', event => {
        event.preventDefault();
        event.stopPropagation();
        if (event.isTrusted) open(); // not a click the page made: only the person asks for the library
    });
    document.documentElement.append(button);

    function place() {
        const box = adapter.findComposer(document);
        button.hidden = !box;
        if (!box) return;
        const rect = box.getBoundingClientRect();
        button.style.setProperty('top', `${Math.max(4, rect.top - 34)}px`, 'important');
        button.style.setProperty('left', `${Math.max(4, rect.right - button.offsetWidth)}px`, 'important');
    }

    let scheduled = false;
    function placeSoon() {
        if (scheduled) return;
        scheduled = true;
        setTimeout(() => { scheduled = false; place(); }, 200);
    }
    new MutationObserver(placeSoon).observe(document.body, { childList: true, subtree: true });
    for (const type of ['resize', 'scroll', 'input']) window.addEventListener(type, placeSoon, true);
    place();

    // ---------------------------------------------------------------- putting text into the chat box
    const squash = text => String(text).replace(/\s+/g, '');
    const wait = ms => new Promise(resolve => setTimeout(resolve, ms));

    /** The lines as ProseMirror's own copy of paragraphs, which keeps empty lines and spaces. */
    function paragraphs(text) {
        const slice = document.createElement('div');
        slice.setAttribute('data-pm-slice', '1 1 []');
        for (const line of text.split(/\r\n?|\n/)) {
            slice.append(Object.assign(document.createElement('p'), { textContent: line }));
        }
        return slice.outerHTML;
    }

    /** True when the cursor is in the box with nothing selected and no text after it. */
    function atEnd(box) {
        const selection = window.getSelection();
        if (!selection.isCollapsed || !box.contains(selection.focusNode)) return false;
        const rest = document.createRange();
        rest.selectNodeContents(box);
        rest.setStart(selection.focusNode, selection.focusOffset);
        return !squash(rest.toString().replaceAll('\u200b', ''));
    }

    /**
     * Moves the cursor of a rich editor behind the draft. ProseMirror (ChatGPT, Claude) and Lexical (Perplexity) paste
     * at a cursor of their own, which they move only on selectionchange, sent after this script pauses: hence the wait.
     * False when the editor puts its old cursor or selection back: the prompt would then go into, or over, the draft.
     */
    async function cursorToEnd(box) {
        // inside the last paragraph: behind it, Lexical reads the cursor as before the empty lines a draft ends in
        const last = box.lastElementChild;
        const end = last?.matches('p') ? last : box;
        for (let attempt = 0; attempt < 2; attempt++) {
            const range = document.createRange();
            range.selectNodeContents(end);
            range.collapse(false);
            window.getSelection().removeAllRanges();
            window.getSelection().addRange(range);
            await wait(60);
            if (atEnd(box)) return true;
        }
        return false;
    }

    /**
     * Puts the text after what is in the box, through the box's own input events so the site's editor takes it in.
     * Never presses Enter or Send. True when the box holds the text once more than before, and for text that is only
     * spaces, which cannot be looked for.
     */
    async function insertInto(box, text) {
        const needle = squash(text);
        const times = () => {
            if (!needle) return 0; // every place holds an empty text: the search below would never end
            const held = squash(box.value ?? box.textContent);
            let found = 0;
            for (let at = held.indexOf(needle); at >= 0; at = held.indexOf(needle, at + needle.length)) found++;
            return found;
        };
        const had = times(); // the box may hold this text already
        box.focus();
        if (box instanceof HTMLTextAreaElement || box instanceof HTMLInputElement) {
            const before = box.value;
            const added = (before && !before.endsWith('\n') ? '\n' : '') + text;
            box.setSelectionRange(before.length, before.length);
            document.execCommand('insertText', false, added);
            if (box.value === before) { // the browser refused: set it the way the site's framework notices
                Object.getOwnPropertyDescriptor(Object.getPrototypeOf(box), 'value').set.call(box, before + added);
                box.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: added }));
            }
        } else {
            if (!await cursorToEnd(box)) return false;
            const added = (box.textContent.trim() ? '\n' : '') + text;
            // rich editors take a paste in as their own; this one carries its own text and leaves the clipboard alone
            const data = new DataTransfer();
            data.setData('text/plain', added);
            // ProseMirror (ChatGPT, Claude) drops the blank lines of plain text: give it one paragraph per line
            if (box.classList.contains('ProseMirror')) data.setData('text/html', paragraphs(added));
            const paste = new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true });
            if (box.dispatchEvent(paste)) { // not taken: typed in, line by line, so no line break is doubled
                added.split(/\r\n?|\n/).forEach((line, i) => {
                    if (i) document.execCommand('insertLineBreak');
                    if (line) document.execCommand('insertText', false, line);
                });
            }
        }
        await wait(100);
        return !needle || times() > had;
    }

    // ---------------------------------------------------------------- the panel (closed: the page never sees it)
    const CSS = `
      :host { all: initial; }
      .panel { position: fixed; z-index: 2147483647; right: 20px; bottom: 20px; width: 400px; max-width: calc(100vw - 40px);
        max-height: min(520px, calc(100vh - 40px)); display: flex; flex-direction: column; background: #fff; color: #1d2b27;
        border-radius: 10px; box-shadow: 0 12px 40px rgba(0,0,0,.28); overflow: hidden;
        font: 13px/1.4 -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Arial, sans-serif; }
      .head { background: #00796b; color: #fff; padding: 10px 14px; font-weight: 600; display: flex; }
      .head span { flex: 1; }
      .x { all: unset; cursor: pointer; font-size: 18px; line-height: 1; padding: 0 4px; }
      .body { padding: 10px 14px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; min-height: 0; }
      input, textarea { width: 100%; box-sizing: border-box; padding: 7px 9px; border: 1px solid #c9d5d1;
        border-radius: 6px; font: inherit; color: inherit; background: #fff; }
      textarea { resize: vertical; }
      input:focus, textarea:focus { outline: 2px solid #00897b; outline-offset: 0; }
      label { display: block; font-weight: 500; font-size: 12px; margin-bottom: 3px; }
      ul { list-style: none; margin: 0; padding: 0; overflow-y: auto; min-height: 0; }
      li { padding: 6px 8px; border-radius: 6px; cursor: pointer; overflow-wrap: anywhere; }
      li[aria-selected="true"], li:hover { background: #eaf3f0; }
      li small { display: block; color: #55655f; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
      .msg { color: #55655f; font-size: 12px; margin: 0; }
      .msg.err { color: #b3412e; }
      .foot { display: flex; gap: 8px; justify-content: flex-end; }
      button.btn { all: unset; cursor: pointer; padding: 7px 14px; border-radius: 6px; font-weight: 500;
        border: 1px solid #c9d5d1; }
      button.btn.main { background: #00796b; border-color: #00796b; color: #fff; }
      button:focus-visible { outline: 2px solid #00897b; outline-offset: 2px; }`;

    let panel = null; // { host, opener }

    function close({ refocus = true } = {}) {
        if (!panel) return;
        const { host, opener } = panel;
        panel = null;
        host.remove();
        if (refocus && opener?.isConnected) opener.focus();
    }

    const element = (tag, props = {}, ...children) => {
        const el = Object.assign(document.createElement(tag), props);
        el.append(...children);
        return el;
    };

    async function open() {
        close({ refocus: false });
        const host = document.createElement('div');
        host.setAttribute('data-promptbackup', 'insert');
        const root = host.attachShadow({ mode: 'closed' });
        root.innerHTML = `<style>${CSS}</style>
          <div class="panel" role="dialog" tabindex="-1">
            <div class="head"><span></span><button type="button" class="x" aria-label="Close">×</button></div>
            <div class="body"></div>
          </div>`;
        const dialog = root.querySelector('.panel');
        const title = root.querySelector('.head span');
        const body = root.querySelector('.body');
        const mine = panel = { host, opener: document.activeElement };
        document.documentElement.append(host);
        root.querySelector('.x').addEventListener('click', () => close());
        // keys typed here stay here: the site's own shortcuts would take them into the chat box
        for (const type of ['keypress', 'keyup']) root.addEventListener(type, e => e.stopPropagation());
        let back = () => close();
        root.addEventListener('keydown', e => {
            e.stopPropagation();
            if (e.key === 'Escape') {
                e.preventDefault();
                back();
            } else if (e.key === 'Tab') { // round the panel: once the focus is in the page, Escape cannot close it
                e.preventDefault();
                const stops = [...root.querySelectorAll('button, input, textarea')];
                const at = stops.indexOf(root.activeElement);
                const next = at < 0 ? (e.shiftKey ? -1 : 0) : at + (e.shiftKey ? -1 : 1);
                stops.at(next % stops.length).focus();
            }
        });
        const step = name => {
            title.textContent = name;
            dialog.setAttribute('aria-label', name);
        };
        const message = (text, error = false) =>
            element('p', { className: error ? 'msg err' : 'msg', role: 'status', textContent: text });

        step('Insert a prompt');
        const loading = message('Getting your prompts from PromptBackup…');
        body.append(loading);
        dialog.focus(); // Escape and Tab work while the prompts are on their way
        const answer = await send({ type: 'pb:prompts' });
        if (panel !== mine) return; // closed meanwhile
        if (!answer.ok) {
            loading.className = 'msg err';
            loading.textContent = answer.error;
            root.querySelector('.x').focus();
            return;
        }
        const prompts = answer.prompts;

        let inserting = false;

        /** The prompt, filled in, into the chat box, one at a time; a use is counted only when it got there. */
        async function insert(prompt, text) {
            if (inserting || panel !== mine) return;
            inserting = true;
            const box = adapter.findComposer(document);
            if (box && await insertInto(box, text)) {
                close({ refocus: false });
                box.focus();
                send({ type: 'pb:prompt-used', id: prompt.id });
                return;
            }
            if (panel !== mine) return;
            back = () => close();
            step('Not inserted');
            const copy = element('button', { type: 'button', className: 'btn main', textContent: 'Copy the prompt' });
            const status = message('PromptBackup could not see the prompt in the chat box. If the site did not add it '
                + 'as a file, copy it and paste it yourself.', true);
            copy.addEventListener('click', async event => {
                if (!event.isTrusted) return;
                try {
                    await navigator.clipboard.writeText(text);
                    status.textContent = 'Copied: paste it into the chat box';
                    send({ type: 'pb:prompt-used', id: prompt.id });
                } catch {
                    status.textContent = 'The browser did not allow copying';
                }
            });
            body.replaceChildren(status, element('div', { className: 'foot' }, copy));
            copy.focus();
        }

        const state = { q: '', active: 0 };

        function chooseStep() {
            step('Insert a prompt');
            back = () => close();
            const search = element('input', { type: 'text', value: state.q, placeholder: 'Search your prompts',
                autocomplete: 'off', spellcheck: false });
            const attributes = { role: 'combobox', 'aria-label': 'Search your prompts', 'aria-expanded': 'true',
                'aria-controls': 'pb-list', 'aria-autocomplete': 'list' };
            for (const [name, value] of Object.entries(attributes)) search.setAttribute(name, value);
            const list = element('ul', { id: 'pb-list', role: 'listbox' });
            list.setAttribute('aria-label', 'Prompts');
            const count = message('');
            let shown = [];
            const mark = () => {
                [...list.children].forEach((item, i) => item.setAttribute('aria-selected', String(i === state.active)));
                const current = list.children[state.active];
                if (current) {
                    search.setAttribute('aria-activedescendant', current.id);
                    current.scrollIntoView({ block: 'nearest' });
                } else {
                    search.removeAttribute('aria-activedescendant');
                }
            };
            const pick = prompt => (Prompts.fields(prompt.body).length ? fillStep(prompt) : insert(prompt, prompt.body));
            const draw = () => {
                shown = Prompts.search(prompts, state.q);
                state.active = Math.min(state.active, Math.max(0, shown.length - 1));
                list.replaceChildren(...shown.map((t, i) => {
                    const item = element('li', { id: `pb-option-${i}`, role: 'option' },
                        element('span', { textContent: `${t.starredAt ? '★ ' : ''}${t.name}` }),
                        element('small', { textContent: t.description || t.body.trim().split('\n')[0] }));
                    if (t.starredAt) item.setAttribute('aria-label', `${t.name}, starred`);
                    item.addEventListener('click', e => { if (e.isTrusted) pick(t); });
                    return item;
                }));
                count.textContent = !prompts.length ? 'Your prompt library is empty: add a prompt in PromptBackup.'
                    : !shown.length ? 'No prompts match'
                        : `${shown.length} prompt${shown.length === 1 ? '' : 's'}. Up and Down to choose, Enter to take it.`;
                mark();
            };
            search.addEventListener('input', () => {
                state.q = search.value;
                state.active = 0;
                draw();
            });
            search.addEventListener('keydown', e => {
                const move = { ArrowDown: 1, ArrowUp: -1 }[e.key];
                if (move && shown.length) {
                    e.preventDefault();
                    state.active = (state.active + move + shown.length) % shown.length;
                    mark();
                } else if (e.key === 'Enter' && e.isTrusted && !e.isComposing) {
                    e.preventDefault();
                    if (shown[state.active]) pick(shown[state.active]);
                }
            });
            body.replaceChildren(search, list, count);
            draw();
            search.focus();
        }

        function fillStep(prompt) {
            step(`Fill in ${prompt.name}`);
            back = chooseStep;
            const values = Object.create(null);
            const form = element('form', { className: 'body' });
            form.style.padding = '0';
            const boxes = Prompts.fields(prompt.body).map((field, i) => {
                const box = element('textarea', { id: `pb-field-${i}`, rows: 2 });
                box.addEventListener('input', () => { values[field.id] = box.value; });
                form.append(element('div', {}, element('label', { htmlFor: box.id, textContent: field.label }), box));
                return box;
            });
            const backButton = element('button', { type: 'button', className: 'btn', textContent: 'Back' });
            backButton.addEventListener('click', chooseStep);
            form.append(element('p', { className: 'msg', textContent: 'Ctrl+Enter inserts. Nothing is sent: you press '
                + 'Send in the chat.' }), element('div', { className: 'foot' }, backButton,
                element('button', { type: 'submit', className: 'btn main', textContent: 'Insert' })));
            form.addEventListener('submit', e => {
                e.preventDefault();
                if (e.isTrusted) insert(prompt, Prompts.fill(prompt.body, values));
            });
            form.addEventListener('keydown', e => {
                if (e.key === 'Enter' && e.isTrusted && (e.ctrlKey || e.metaKey)) {
                    e.preventDefault();
                    form.requestSubmit();
                }
            });
            body.replaceChildren(form);
            boxes[0].focus();
        }

        chooseStep();
    }

    chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
        if (message?.type === 'pb:insert-prompt') {
            open();
            sendResponse({ ok: true });
        }
    });
})();
