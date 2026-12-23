// Site adapters: where the AI answers and the user's questions are in each chat UI. These sites change their markup
// often, so every adapter lists several selectors; if all fail the Save button disappears but right-click
// "Save selection to PromptBackup" keeps working.
(() => {
    const textOf = el => (el ? (el.innerText ?? el.textContent ?? '') : '').replace(/ /g, ' ').trim();

    const ADAPTERS = [
        {
            id: 'chatgpt',
            composer: '#prompt-textarea',
            hosts: ['chatgpt.com', 'chat.openai.com'],
            answers: '[data-message-author-role="assistant"]',
            questions: '[data-message-author-role="user"]',
            content: el => el.querySelector('.markdown, .prose') ?? el,
            question: el => textOf(el.querySelector('.whitespace-pre-wrap') ?? el),
        },
        {
            id: 'gemini',
            composer: 'rich-textarea [contenteditable="true"], .ql-editor[contenteditable="true"]',
            hosts: ['gemini.google.com'],
            answers: 'model-response',
            questions: 'user-query',
            content: el => el.querySelector('message-content .markdown, .model-response-text, message-content') ?? el,
            question: el => textOf(el.querySelector('.query-text, user-query-content, .query-content') ?? el),
        },
        {
            id: 'claude',
            composer: '[data-testid="chat-input"], div.ProseMirror[contenteditable="true"]',
            hosts: ['claude.ai'],
            answers: '.font-claude-response, .font-claude-message, [data-testid="assistant-message"]',
            questions: '[data-testid="user-message"]',
            content: el => el,
            question: el => textOf(el),
        },
        {
            id: 'copilot',
            composer: 'textarea#userInput, textarea[data-testid="composer-input"]',
            hosts: ['copilot.microsoft.com'],
            answers: '[data-content="ai-message"]',
            questions: '[data-content="user-message"]',
            content: el => el.querySelector('.prose, [class*="markdown"]') ?? el,
            question: el => textOf(el),
        },
        {
            id: 'perplexity',
            composer: '#ask-input, textarea[placeholder]',
            hosts: ['www.perplexity.ai', 'perplexity.ai'],
            answers: '[id^="markdown-content"], div.prose',
            questions: '[class*="group/query"], h1[class*="query"], h1',
            content: el => el,
            question: el => textOf(el),
        },
    ];

    function withHelpers(adapter) {
        return {
            ...adapter,
            /** Answer elements, outermost only (some selectors also match nested nodes), in document order. */
            /** The chat box: the last visible one of the site's selectors, else any visible text box; null when none. */
            findComposer(doc) {
                const visible = el => el.getClientRects().length > 0 && !el.disabled && !el.readOnly;
                const own = [...doc.querySelectorAll(adapter.composer)].filter(visible);
                const any = own.length ? own
                    : [...doc.querySelectorAll('[contenteditable="true"][role="textbox"], textarea')].filter(visible);
                return any.at(-1) ?? null;
            },
            findAnswers(doc) {
                const all = [...doc.querySelectorAll(adapter.answers)];
                return all.filter(el => !all.some(other => other !== el && other.contains(el)));
            },
            /** The closest user question before this answer in document order (verbatim text), or null. */
            questionFor(answer, doc) {
                let match = null;
                for (const q of doc.querySelectorAll(adapter.questions)) {
                    if (q.contains(answer) || answer.contains(q)) continue;
                    if (q.compareDocumentPosition(answer) & Node.DOCUMENT_POSITION_FOLLOWING) {
                        match = q;
                    } else {
                        break;
                    }
                }
                return match ? adapter.question(match) : null;
            },
        };
    }

    /** By hostname; otherwise (e.g. a saved page) by recognising the chat markup. */
    function detect(hostname, doc) {
        const host = (hostname ?? '').toLowerCase();
        const byHost = ADAPTERS.find(a => a.hosts.includes(host));
        if (byHost) return withHelpers(byHost);
        const byMarkup = ADAPTERS.find(a => doc.querySelector(a.answers) && doc.querySelector(a.questions));
        return byMarkup ? withHelpers(byMarkup) : null;
    }

    window.PromptBackupAdapters = { detect, ids: ADAPTERS.map(a => a.id) };
})();
