// The account page's connect steps: one AI tool's settings with the new token, drawn from /connect-tools.js (the one
// source of them, which the app's own page draws too). The token lives only in this page, in memory and in what it
// shows: it is not stored, not put in an address, and forgotten when the page is left.

const ENTITIES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
const escape = text => String(text).replace(/[&<>"']/g, c => ENTITIES[c]);
/** A text of connect-tools.js as HTML: escaped, its `backticks` as code. */
const withCode = text => escape(text).replace(/`([^`]+)`/g, '<code>$1</code>');

/** One text to copy: where it goes, its warning if it holds the token, and a Copy button that names it. */
function copyBlock(key, { where, text, warning }, what) {
    const warned = warning ? ` aria-describedby="connect-warning-${key}"` : '';
    return `<p>${withCode(where)}</p>
        ${warning ? `<p class="connect-warning" id="connect-warning-${key}">${escape(warning)}</p>` : ''}
        <pre><code>${escape(text)}</code></pre>
        <button type="button" class="plain" data-copy="${key}"${warned}><span class="copy-word">Copy</span><span
            class="sr-only"> ${escape(what)}</span></button>`;
}

/** A tool's settings, saving instruction, check and notes; nothing for a tool that cannot be sent a token. */
export function guideHtml(guide) {
    if (guide.noToken) return '';
    const name = guide.id === 'other' ? 'your tool' : guide.name;
    const block = (key, setting, what) => `<div class="connect-block">${copyBlock(key, setting, what)}</div>`;
    return `<h3>2. Add PromptBackup to ${escape(name)}</h3>
        ${guide.merge.settings ? `<p>${withCode(guide.merge.settings)}</p>` : ''}
        ${guide.settings.map((setting, i) => `<h4>${withCode(setting.title)}</h4>${block(i, setting,
            `settings for ${name}: ${setting.title.replaceAll('`', '')}`)}`).join('')}
        <h3>3. Add the saving instruction, then check it</h3>
        <p>${withCode(guide.merge.instruction)}</p>
        ${block('instruction', guide.instruction, `saving instruction for ${name}`)}
        <ol>${guide.check.map(step => `<li>${withCode(step)}</li>`).join('')}</ol>
        ${guide.notes.length ? `<h4>Good to know</h4>
        <ul>${guide.notes.map(note => `<li>${withCode(note)}</li>`).join('')}</ul>` : ''}`;
}

/**
 * Runs the connect steps on the page's elements. awaitToken() shows them for the token about to be asked for;
 * forget() takes the token out of everything they hold. write, later and fail are the browser's, but for tests.
 */
export function connectSteps({ made, select, tested, box, said }, { tools, connectGuide, server,
    write = text => navigator.clipboard.writeText(text), later = setTimeout,
    fail = code => getSelection().selectAllChildren(code) }) {
    let token = '';
    let guide;
    select.innerHTML = tools.map(t => `<option value="${escape(t.id)}">${escape(t.name)}</option>`).join('');
    select.value = tools[0].id;

    const show = () => {
        if (!token) return;
        guide = connectGuide(select.value, { server, token });
        tested.textContent = guide.noToken ?? `${guide.tested.label}. ${guide.tested.detail}`;
        box.innerHTML = guideHtml(guide);
        said.textContent = '';
    };

    /** Copies one block exactly; where the browser won't, selects it to be copied by hand. Both are announced. */
    const copy = async button => {
        if (!guide) return;
        const key = button.dataset.copy;
        const text = key === 'instruction' ? guide.instruction.text : guide.settings[Number(key)].text;
        let word = 'Copied';
        let words = 'Copied';
        try {
            await write(text);
        } catch {
            // the block to paste: the words above it have code of their own, such as a file's path
            fail(button.closest('.connect-block').querySelector('pre code'));
            word = 'Press Ctrl+C';
            words = 'The browser didn’t allow copying. The text is selected: press Ctrl+C, or Cmd+C on a Mac.';
        }
        const label = button.querySelector('.copy-word');
        label.textContent = word;
        said.textContent = ''; // emptied first, so the same words are read again
        later(() => { said.textContent = words; }, 50);
        clearTimeout(button.copiedTimer);
        button.copiedTimer = later(() => { label.textContent = 'Copy'; }, 2000);
    };

    select.addEventListener('change', show);
    box.addEventListener('click', event => {
        const button = event.target.closest('[data-copy]');
        return button ? copy(button) : undefined;
    });

    let forgets = 0;
    return {
        /**
         * To be called before asking for a token; what it returns takes the reply. A reply that comes after forget(),
         * when the page was left while the server was answering, is not shown.
         */
        awaitToken() {
            const asked = forgets;
            return newToken => {
                if (asked !== forgets) return;
                token = newToken;
                made.hidden = false;
                show();
            };
        },
        forget() {
            forgets++;
            token = '';
            guide = undefined;
            box.innerHTML = '';
            tested.textContent = '';
            said.textContent = '';
            made.hidden = true;
        },
    };
}
