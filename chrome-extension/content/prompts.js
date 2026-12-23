// Pure helpers of "Insert prompt" (no DOM access, unit-tested with Node): the {{fields}} of a library prompt, filled
// as the app fills them (app.js templateFields / fillTemplate), and the search of the panel.
// Browser: a classic content script exposing window.PromptBackupPrompts. Node: module.exports.
(function (root) {
    'use strict';

    const FIELD = /(?<![$\{])\{\{[ \t]*([\p{L}\p{M}\p{N}_ -]{1,40}?)[ \t]*\}\}(?!\})/gu;

    const fieldId = label => label.toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, '_').replace(/^_+|_+$/g, '');

    /** The {{fields}} of a prompt, in the order they are first used. */
    function fields(body) {
        const found = new Map();
        for (const m of String(body ?? '').matchAll(FIELD)) {
            const label = m[1].trim();
            const id = fieldId(label);
            if (id && !found.has(id)) found.set(id, { id, label });
        }
        return [...found.values()];
    }

    /** The prompt with each value (by field id) put in exactly as typed; an empty field keeps its placeholder. */
    function fill(body, values) {
        return String(body ?? '').replace(FIELD, (placeholder, label) => {
            const id = fieldId(label.trim());
            return (Object.hasOwn(values, id) ? values[id] : '') || placeholder;
        });
    }

    const fold = text => String(text ?? '').normalize('NFKD').replace(/\p{M}+/gu, '').toLowerCase();
    const collator = new Intl.Collator('en', { sensitivity: 'base' });

    /** The prompts holding every word of the search, starred first, then by name. */
    function search(prompts, q) {
        const words = fold(q).split(/\s+/).filter(Boolean);
        return prompts.filter(t => {
            if (!words.length) return true;
            const text = fold([t.name, t.command, t.description, t.body, ...(t.tags ?? [])].join('\n'));
            return words.every(word => text.includes(word));
        }).sort((a, b) => Number(Boolean(b.starredAt)) - Number(Boolean(a.starredAt))
            || collator.compare(a.name, b.name) || a.id - b.id);
    }

    const api = { fields, fill, search };
    if (typeof module === 'object' && module.exports) module.exports = api;
    else root.PromptBackupPrompts = api;
})(typeof window === 'object' ? window : globalThis);
