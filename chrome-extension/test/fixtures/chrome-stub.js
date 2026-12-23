// Test-only stand-in for the extension APIs, so the real content scripts can run on a plain page.
// Uploads are answered with made-up attachments (/api/attachments/<n as 64 hex digits>/<filename>) and recorded in
// window.__pbUploads: {via: 'worker'|'page', url | contentType, size}. Set window.__pbFailUrls to a list of URLs the
// "worker" cannot fetch.
window.__pbMessages = [];
window.__pbUploads = [];
window.__pbFailUrls = [];
let pbChunked = null;
const pbAttachment = (filename, contentType) => {
    const id = String(window.__pbUploads.length).padStart(64, '0');
    return { id, url: `/api/attachments/${id}/${filename || 'file'}`, contentType };
};
window.chrome = {
    runtime: {
        lastError: null,
        sendMessage(message, callback) {
            window.__pbMessages.push({ ...message, data: message.type === 'pb:upload-part' ? `${message.data.length} chars` : message.data });
            let reply;
            switch (message.type) {
                case 'pb:lookup':
                    reply = { ok: true, settings: { workspace: 'browser-notes', notebook: 'General', tags: '' },
                        workspaces: ['browser-notes', 'PandIProject'], notebooks: ['General', 'Design'] };
                    break;
                case 'pb:upload-url':
                    if (window.__pbFailUrls.includes(message.url)) {
                        reply = { ok: false, error: 'the site answered 403' };
                    } else {
                        window.__pbUploads.push({ via: 'worker', url: message.url });
                        reply = { ok: true, attachment: pbAttachment(message.filename) };
                    }
                    break;
                case 'pb:upload-begin':
                    pbChunked = { contentType: message.contentType, filename: message.filename, size: 0, sourceUrl: message.sourceUrl };
                    reply = { ok: true, id: 'u1' };
                    break;
                case 'pb:upload-part':
                    pbChunked.size += atob(message.data).length;
                    reply = { ok: true };
                    break;
                case 'pb:upload-end':
                    window.__pbUploads.push({ via: 'page', ...pbChunked });
                    reply = { ok: true, attachment: pbAttachment(pbChunked.filename, pbChunked.contentType) };
                    break;
                case 'pb:prompts':
                    reply = window.__pbOffline
                        ? { ok: false, error: 'PromptBackup is not reachable at http://localhost:18080 — is the app/service running?' }
                        : { ok: true, prompts: [
                            { id: 1, name: 'Zebra', body: 'No fields here.', tags: [] },
                            { id: 2, name: 'Code review', description: 'Finds bugs', tags: ['java'],
                                starredAt: '2026-12-01T00:00:00Z',
                                body: 'Review {{file}} for bugs.\n\n  Focus on {{focus}}.' },
                        ] };
                    break;
                default:
                    reply = { ok: true, message: 'Saved "test" to My Notes › General (browser-notes)' };
            }
            setTimeout(() => callback(reply), 10);
        },
        onMessage: { addListener(listener) {
            const before = window.__pbListener;
            window.__pbListener = (...args) => { before?.(...args); listener(...args); };
        } },
    },
};
// The panel uses a closed Shadow DOM in production; open it here so the check can drive it.
const attachShadow = Element.prototype.attachShadow;
Element.prototype.attachShadow = function (init) { window.__pbLastShadow = attachShadow.call(this, { ...init, mode: 'open' }); return window.__pbLastShadow; };
