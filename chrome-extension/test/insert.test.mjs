// node --test chrome-extension/test/insert.test.mjs
// content/insert.js on a stand-in for the little of the DOM it touches.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import vm from 'node:vm';

const Prompts = createRequire(import.meta.url)('../content/prompts.js');
const SOURCE = readFileSync(new URL('../content/insert.js', import.meta.url), 'utf8');

class Node {
    constructor(tag = 'div') {
        Object.assign(this, { tag, children: [], listeners: {}, attributes: {}, found: {}, style: { setProperty() {} },
            textContent: '', value: '' });
    }
    append(...nodes) { this.children.push(...nodes); }
    replaceChildren(...nodes) { this.children = nodes; }
    remove() { this.removed = true; }
    setAttribute(name, value) { this.attributes[name] = value; }
    removeAttribute(name) { delete this.attributes[name]; }
    addEventListener(type, listener) { (this.listeners[type] ??= []).push(listener); }
    fire(type, event = {}) {
        const full = { type, isTrusted: true, preventDefault() {}, stopPropagation() {}, ...event };
        return Promise.all((this.listeners[type] ?? []).map(listener => listener(full)));
    }
    requestSubmit() { this.fire('submit'); }
    attachShadow() { return (this.shadow = new Node('shadow')); }
    querySelector(selector) { return (this.found[selector] ??= new Node(selector)); }
    focus() {}
    scrollIntoView() {}
    getBoundingClientRect() { return { top: 100, right: 500 }; }
    /** Every node under this one. */
    all() { return this.children.flatMap(c => (c instanceof Node ? [c, ...c.all()] : [])).concat(
        Object.values(this.found).flatMap(c => [c, ...c.all()]), this.shadow ? this.shadow.all() : []); }
}

/** A chat box that is a textarea. */
class TextArea extends Node {
    constructor(value) {
        super('textarea');
        this.value = value;
        this.dispatched = [];
    }
    get value() { return this.text; }
    set value(value) { if (!this.locked) this.text = value; }
    type(text) { this.value += text; }
    setSelectionRange() {}
    dispatchEvent(event) {
        this.dispatched.push(event.type);
        return true;
    }
}

/**
 * A chat box that is a rich editor (contenteditable). {@code takes}: it makes the paste its own, {@code drops}: it says
 * so and shows nothing (a site that turns a long paste into a file), else the paste is not handled.
 */
class Editor extends Node {
    constructor(text, { paste = 'takes', proseMirror = false } = {}) {
        super('div');
        delete this.value;
        Object.assign(this, { textContent: text, paste, pasted: [], dispatched: [],
            classList: { contains: name => proseMirror && name === 'ProseMirror' } });
    }
    type(text) { this.textContent += text; }
    dispatchEvent(event) {
        this.dispatched.push(event.type);
        if (event.type !== 'paste') return true;
        this.pasted.push(event.clipboardData.data);
        if (this.paste === 'takes') this.textContent += event.clipboardData.data['text/plain'];
        return this.paste === 'ignores';
    }
}

const PLAIN = { id: 7, name: 'Plain', body: 'Do the thing', tags: [] };
const FIELD = { id: 8, name: 'Review', body: 'Review {{file}}.', tags: [] };
const ONLY_FIELD = { id: 9, name: 'Note', body: '{{note}}', tags: [] };
const tick = (ms = 0) => new Promise(resolve => setTimeout(resolve, ms));

/** The content script on a page with this chat box and these library prompts; {@code refuses}: no typing works. */
function page({ box = new TextArea(''), prompts = [PLAIN], refuses = false } = {}) {
    const sent = [];
    const root = new Node('html');
    const commands = [];
    const copied = [];
    box.locked = refuses;
    const context = vm.createContext({
        document: {
            documentElement: root, body: new Node('body'), activeElement: null,
            createElement: tag => new Node(tag),
            createRange: () => ({ selectNodeContents() {}, collapse() {} }),
            execCommand(command, _ui, text) {
                commands.push(command);
                if (refuses) return false;
                box.type(command === 'insertLineBreak' ? '\n' : text);
                return true;
            },
        },
        window: { PromptBackupPrompts: Prompts, addEventListener() {},
            getSelection: () => ({ removeAllRanges() {}, addRange() {} }),
            PromptBackupAdapters: { detect: () => ({ findComposer: () => box }) } },
        chrome: { runtime: {
            sendMessage(message, reply) {
                sent.push(message.type);
                setTimeout(() => reply({ ok: true, prompts }));
            },
            onMessage: { addListener() {} },
        } },
        location: { hostname: 'chatgpt.com' },
        MutationObserver: class { observe() {} },
        InputEvent: class { constructor(type) { this.type = type; } },
        ClipboardEvent: class { constructor(type, init) { Object.assign(this, { type }, init); } },
        DataTransfer: class { data = {}; setData(type, value) { this.data[type] = value; } },
        HTMLTextAreaElement: TextArea, HTMLInputElement: class {},
        setTimeout,
        navigator: { clipboard: { writeText: async text => { copied.push(text); } } },
    });
    // a loop that never ends would hang the test run, and no time limit can stop it: the script's own indexOf gives up
    const guard = vm.runInContext(`const real = String.prototype.indexOf; const guard = { calls: 0 };
        String.prototype.indexOf = function (...args) {
            if (++guard.calls > 10000) throw new Error('indexOf: the loop never ends');
            return real.apply(this, args);
        }; guard`, context);
    vm.runInContext(SOURCE, context);
    const button = root.children[0];
    const nodes = () => root.all();
    const one = predicate => nodes().find(predicate);
    return {
        box, sent, commands, copied, nodes,
        stuck: () => guard.calls > 10000,
        closed: () => Boolean(root.children[1]?.removed),
        options: () => nodes().filter(n => n.role === 'option'),
        search: () => one(n => n.attributes.role === 'combobox'),
        form: () => one(n => n.tag === 'form'),
        fields: () => nodes().filter(n => n.tag === 'textarea' && String(n.id).startsWith('pb-field-')),
        copyButton: () => one(n => n.textContent === 'Copy the prompt'),
        async open(event) {
            await button.fire('click', event);
            await tick(10);
        },
        /** Lets an insert finish: it looks at the box 100 ms after putting the text in. */
        settle: () => tick(200),
        async pick(index = 0) {
            await this.options()[index].fire('click');
            await tick(200);
        },
        async fill(value) {
            const [field] = this.fields();
            field.value = value;
            await field.fire('input');
        },
    };
}

const uses = p => p.sent.filter(type => type === 'pb:prompt-used').length;

test('nothing is asked of PromptBackup when the page loads, nor by a click the page makes', async () => {
    const p = page();
    await tick(10);
    assert.deepEqual(p.sent, []);
    await p.open({ isTrusted: false });
    assert.deepEqual(p.sent, []);
    await p.open();
    assert.deepEqual(p.sent, ['pb:prompts']);
});

test('a pick the page makes, by click or Enter, is let go; the person\'s goes after the draft, once', async () => {
    const p = page({ box: new TextArea('My draft') });
    await p.open();
    const [option] = p.options();
    await option.fire('click', { isTrusted: false });
    await p.search().fire('keydown', { key: 'Enter', isTrusted: false });
    await p.settle();
    assert.equal(p.box.value, 'My draft');
    await Promise.all([option.fire('click'), option.fire('click')]);
    await p.settle();
    assert.equal(p.box.value, 'My draft\nDo the thing');
    assert.deepEqual(p.sent, ['pb:prompts', 'pb:prompt-used']);
    assert.deepEqual(p.commands, ['insertText']);
    assert.deepEqual(p.box.dispatched, [], 'no key or other event is made up, so nothing is sent');
    assert.ok(p.closed());
});

test('Enter in the search takes the prompt', async () => {
    const p = page();
    await p.open();
    await p.search().fire('keydown', { key: 'Enter' });
    await p.settle();
    assert.equal(p.box.value, 'Do the thing');
});

test('a prompt with fields is inserted by the person\'s Insert or Ctrl+Enter only', async () => {
    const p = page({ prompts: [FIELD] });
    await p.open();
    await p.pick();
    assert.equal(p.box.value, '', 'the fields come first');
    await p.fill('Order.java');
    await p.form().fire('submit', { isTrusted: false });
    await p.form().fire('keydown', { key: 'Enter', ctrlKey: true, isTrusted: false });
    await p.settle();
    assert.equal(p.box.value, '');
    assert.equal(uses(p), 0);
    await p.form().fire('keydown', { key: 'Enter', ctrlKey: true });
    await p.settle();
    assert.equal(p.box.value, 'Review Order.java.');
    assert.equal(uses(p), 1);
});

test('fields filled with nothing but spaces never freeze the page', async () => {
    for (const box of [new TextArea('My draft'), new Editor('My draft')]) {
        const p = page({ box, prompts: [ONLY_FIELD] });
        await p.open();
        await p.pick();
        await p.fill('  \n\u00a0 ');
        await p.form().fire('submit');
        await p.settle();
        assert.ok(!p.stuck(), 'the search for an empty text came to an end');
        assert.equal(box.value ?? box.textContent, 'My draft\n  \n\u00a0 ', 'the draft is kept');
        assert.ok(p.closed());
        assert.equal(uses(p), 1);
    }
});

test('a prompt of no-break spaces only never freezes the page', async () => {
    const p = page({ prompts: [{ id: 3, name: 'Gap', body: '\u00a0\u00a0', tags: [] }] });
    await p.open();
    await p.pick();
    assert.ok(!p.stuck());
    assert.equal(p.box.value, '\u00a0\u00a0');
});

test('a rich editor that takes the paste gets it once, and nothing is typed on top', async () => {
    for (const proseMirror of [false, true]) {
        const box = new Editor('My draft', { proseMirror });
        const p = page({ box });
        await p.open();
        await p.pick();
        assert.equal(box.textContent, 'My draft\nDo the thing');
        assert.equal(box.pasted.length, 1);
        assert.equal(box.pasted[0]['text/plain'], '\nDo the thing');
        assert.equal('text/html' in box.pasted[0], proseMirror, 'paragraphs for ProseMirror only');
        assert.deepEqual(p.commands, []);
        assert.deepEqual(box.dispatched, ['paste']);
        assert.equal(uses(p), 1);
    }
});

test('an editor that ignores the paste has the text typed in, line by line', async () => {
    const box = new Editor('My draft', { paste: 'ignores' });
    const p = page({ box });
    await p.open();
    await p.pick();
    assert.deepEqual(p.commands, ['insertLineBreak', 'insertText']);
    assert.equal(box.textContent, 'My draft\nDo the thing');
    assert.equal(uses(p), 1);
});

test('an editor that takes the paste and shows nothing is no use; Copy the prompt, clicked by the person, is', async () => {
    const p = page({ box: new Editor('', { paste: 'drops' }) });
    await p.open();
    await p.pick();
    assert.equal(uses(p), 0);
    await p.copyButton().fire('click', { isTrusted: false });
    assert.deepEqual(p.copied, []);
    assert.equal(uses(p), 0);
    await p.copyButton().fire('click');
    assert.deepEqual(p.copied, ['Do the thing']);
    assert.equal(uses(p), 1);
});

test('text already in the box is no proof: a failed insert is not counted as a use', async () => {
    const p = page({ box: new TextArea('Do the thing'), refuses: true });
    await p.open();
    await p.pick();
    assert.equal(uses(p), 0);
    assert.ok(p.copyButton());
});

test('insert.js makes no Enter key and presses no Send', () => {
    assert.ok(!/KeyboardEvent|insertParagraph|\.click\(\)|key:\s*'Enter'/.test(SOURCE));
});
