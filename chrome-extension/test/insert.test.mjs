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
    attachShadow() { return (this.shadow = new Node('shadow')); }
    querySelector(selector) { return (this.found[selector] ??= new Node(selector)); }
    focus() {}
    scrollIntoView() {}
    getBoundingClientRect() { return { top: 100, right: 500 }; }
    /** Every node under this one. */
    all() { return this.children.flatMap(c => (c instanceof Node ? [c, ...c.all()] : [])).concat(
        Object.values(this.found).flatMap(c => [c, ...c.all()]), this.shadow ? this.shadow.all() : []); }
}

class TextArea extends Node {
    constructor(value) {
        super('textarea');
        this.value = value;
        this.dispatched = [];
    }
    setSelectionRange() {}
    dispatchEvent(event) {
        this.dispatched.push(event.type);
        return true;
    }
}

const PROMPTS = [{ id: 7, name: 'Plain', body: 'Do the thing', tags: [] }];
const tick = (ms = 0) => new Promise(resolve => setTimeout(resolve, ms));

/** The content script on a page whose chat box holds {@code draft}; {@code refuses}: the box takes no text. */
function page({ draft = '', refuses = false } = {}) {
    const box = new TextArea(draft);
    const sent = [];
    const onMessage = [];
    const root = new Node('html');
    const commands = [];
    const context = {
        document: {
            documentElement: root, body: new Node('body'), activeElement: null,
            createElement: tag => new Node(tag),
            execCommand(command, _ui, text) {
                commands.push(command);
                if (refuses) return false;
                box.value += text;
                return true;
            },
        },
        window: { PromptBackupPrompts: Prompts, addEventListener() {},
            PromptBackupAdapters: { detect: () => ({ findComposer: () => box }) } },
        chrome: { runtime: {
            sendMessage(message, reply) {
                sent.push(message.type);
                setTimeout(() => reply({ ok: true, prompts: PROMPTS }));
            },
            onMessage: { addListener: listener => onMessage.push(listener) },
        } },
        location: { hostname: 'chatgpt.com' },
        MutationObserver: class { observe() {} },
        InputEvent: class { constructor(type) { this.type = type; } },
        HTMLTextAreaElement: TextArea, HTMLInputElement: class {},
        setTimeout, navigator: {},
    };
    if (refuses) { // the value setter the script falls back on takes nothing either
        Object.defineProperty(TextArea.prototype, 'value', { configurable: true, get() { return draft; }, set() {} });
    } else {
        delete TextArea.prototype.value;
    }
    vm.runInNewContext(SOURCE, context);
    const button = root.children[0];
    const nodes = () => root.all();
    return {
        box, sent, commands, button, nodes,
        options: () => nodes().filter(n => n.attributes.role === 'option' || n.role === 'option'),
        async open(event) {
            await button.fire('click', event);
            await tick(10);
        },
    };
}

test('nothing is asked of PromptBackup when the page loads, nor by a click the page makes', async () => {
    const p = page();
    await tick(10);
    assert.deepEqual(p.sent, []);
    await p.open({ isTrusted: false });
    assert.deepEqual(p.sent, []);
    await p.open();
    assert.deepEqual(p.sent, ['pb:prompts']);
});

test('a pick the page makes is let go; the person\'s goes after the draft, once, and Enter is never pressed', async () => {
    const p = page({ draft: 'My draft' });
    await p.open();
    const [option] = p.options();
    await option.fire('click', { isTrusted: false });
    await tick(150);
    assert.equal(p.box.value, 'My draft');
    await Promise.all([option.fire('click'), option.fire('click')]);
    await tick(200);
    assert.equal(p.box.value, 'My draft\nDo the thing');
    assert.deepEqual(p.sent, ['pb:prompts', 'pb:prompt-used']);
    assert.deepEqual(p.commands, ['insertText']);
    assert.deepEqual(p.box.dispatched, []);
});

test('text already in the box is no proof: a failed insert is not counted as a use', async () => {
    const p = page({ draft: 'Do the thing', refuses: true });
    await p.open();
    await p.options()[0].fire('click');
    await tick(200);
    assert.deepEqual(p.sent, ['pb:prompts']);
    assert.ok(p.nodes().some(n => n.textContent === 'Copy the prompt'));
});

test('insert.js makes no Enter key and presses no Send', () => {
    assert.ok(!/KeyboardEvent|insertParagraph|\.click\(\)|key:\s*'Enter'/.test(SOURCE));
});
