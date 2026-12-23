// Service worker: the only place that talks to the PromptBackup server (on this machine only; the server accepts exactly
// this extension's pinned origin). Content scripts and the popup send it messages. When a saved answer shows images or
// videos from other sites, it also fetches those files to store copies with the note: with the optional access to
// other sites (switched on in the popup) using the user's cookies, without it only files the site shares (CORS).
import {
    MAX_MEDIA_BYTES, base64ToBytes, buildAnswerNote, buildSelectionNote, loadDefaults, normalizeServerUrl, authHeaders, CLOUD_URL,
    otherSitesPermission, savedMessage, serverPermission, siteForHost,
} from './lib/common.js';

async function otherSitesAllowed() {
    try {
        return await chrome.permissions.contains(otherSitesPermission());
    } catch {
        return false;
    }
}

const MENU_ID = 'pb-save-selection';

async function getSettings() {
    const defaults = await loadDefaults(fetch, chrome.runtime.getURL('install-config.json'));
    const stored = await chrome.storage.sync.get(defaults); // saved values win over the defaults
    return { ...defaults, ...stored };
}

/** Why a request to the server failed: Chrome hasn't allowed a server on the local network yet, or it's down. */
async function unreachable(base) {
    const permission = serverPermission(base);
    if (permission && !(await chrome.permissions.contains(permission))) {
        return new Error(`Chrome hasn't allowed PromptBackup to reach ${new URL(base).hostname} yet: click the `
            + 'PromptBackup button in the toolbar, then Save settings');
    }
    return new Error(`PromptBackup is not reachable at ${base} — is the app/service running?`);
}

/** The cloud token, kept on this computer only (not synced with the other settings). */
async function token() {
    return (await chrome.storage.local.get({ token: '' })).token;
}

async function api(path, init = {}) {
    const { serverUrl } = await getSettings();
    const base = normalizeServerUrl(serverUrl);
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 10_000);
    let response;
    try {
        response = await fetch(base + path, {
            ...init,
            headers: {
                Accept: 'application/json', ...(init.body ? { 'Content-Type': 'application/json' } : {}),
                ...authHeaders(base, await token()),
            },
            signal: controller.signal,
        });
    } catch (e) {
        throw await unreachable(base);
    } finally {
        clearTimeout(timer);
    }
    const data = response.status === 204 ? null : await response.json().catch(() => null);
    if (!response.ok) {
        if (response.status === 401) throw new Error('The token is missing or no longer valid: make one on your account page');
        throw new Error((data && (data.detail || data.title)) || `PromptBackup answered ${response.status}`);
    }
    return data;
}

async function saveNote(note) {
    return api('/api/notes', { method: 'POST', body: JSON.stringify(note) });
}

// ---------------------------------------------------------------- media copies (attachments)

/** Stores one file in PromptBackup: POST /api/attachments → {id, url, contentType, size, …}. */
async function postAttachment(blob, { filename, sourceUrl }) {
    const { serverUrl } = await getSettings();
    const base = normalizeServerUrl(serverUrl);
    const query = new URLSearchParams();
    if (filename) query.set('filename', String(filename).slice(0, 200));
    if (sourceUrl) query.set('sourceUrl', String(sourceUrl).slice(0, 2000));
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 180_000);
    let response;
    try {
        response = await fetch(`${base}/api/attachments?${query}`, {
            method: 'POST', body: blob, signal: controller.signal,
            headers: {
                Accept: 'application/json', 'Content-Type': blob.type || 'application/octet-stream',
                ...authHeaders(base, await token()),
            },
        });
    } catch (e) {
        throw await unreachable(base);
    } finally {
        clearTimeout(timer);
    }
    const data = await response.json().catch(() => null);
    if (!response.ok) {
        throw new Error((data && (data.detail || data.title)) || `PromptBackup answered ${response.status}`);
    }
    return data;
}

/**
 * A file shown in an answer. With access to other sites: fetched with the user's own access to that site (cookies
 * included). Without it Chrome applies CORS, so only files the site shares with any page arrive (no cookies).
 */
async function fetchMedia(url) {
    if (!/^https:\/\//i.test(url)) throw new Error('only https files are fetched');
    const allowed = await otherSitesAllowed();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 90_000);
    try {
        let response;
        try {
            response = await fetch(url, { credentials: allowed ? 'include' : 'omit', cache: 'force-cache',
                signal: controller.signal });
        } catch (e) {
            if (!allowed && e.name !== 'AbortError') throw new Error('copies of files from other sites are switched off');
            throw e;
        }
        if (!response.ok) throw new Error(`the site answered ${response.status}`);
        if (Number(response.headers.get('Content-Length') || 0) > MAX_MEDIA_BYTES) throw new Error('larger than 100 MB');
        const blob = await response.blob();
        if (blob.size > MAX_MEDIA_BYTES) throw new Error('larger than 100 MB');
        return blob;
    } finally {
        clearTimeout(timer);
    }
}

/** Files the page read itself (blob:, data:, same-origin) arrive in base64 chunks: id → {meta, parts, size}. */
const uploads = new Map();

function upload(id) {
    const entry = uploads.get(id);
    if (!entry) throw new Error('The upload expired — save again');
    return entry;
}

async function lookup(workspaceName) {
    const settings = await getSettings();
    const workspaces = await api('/api/workspaces');
    const wanted = (workspaceName || settings.workspace || '').trim().toLowerCase();
    const ws = workspaces.find(w => w.name.toLowerCase() === wanted);
    const notebooks = ws ? await api(`/api/notebooks?workspaceId=${encodeURIComponent(ws.id)}`) : [];
    return {
        settings,
        workspaces: workspaces.map(w => w.name),
        notebooks: [...new Set(['General', settings.notebook, ...notebooks.map(n => n.name)])].filter(Boolean),
    };
}

async function handle(message, sender) {
    switch (message?.type) {
        case 'pb:save-answer': {
            const settings = await getSettings();
            const note = await saveNote(buildAnswerNote({ ...message.data, settings }));
            return { note, message: savedMessage(note) };
        }
        case 'pb:upload-url': {
            const blob = await fetchMedia(message.url);
            return { attachment: await postAttachment(blob, { filename: message.filename, sourceUrl: message.url }) };
        }
        case 'pb:upload-begin': {
            if (message.size > MAX_MEDIA_BYTES) throw new Error('The file is larger than 100 MB');
            const id = crypto.randomUUID();
            const timer = setTimeout(() => uploads.delete(id), 10 * 60_000);
            uploads.set(id, { meta: message, parts: [], size: 0, timer });
            return { id };
        }
        case 'pb:upload-part': {
            const entry = upload(message.id);
            const bytes = base64ToBytes(message.data);
            entry.size += bytes.length;
            if (entry.size > MAX_MEDIA_BYTES) {
                uploads.delete(message.id);
                throw new Error('The file is larger than 100 MB');
            }
            entry.parts.push(bytes);
            return {};
        }
        case 'pb:upload-end': {
            const entry = upload(message.id);
            uploads.delete(message.id);
            clearTimeout(entry.timer);
            const blob = new Blob(entry.parts, { type: entry.meta.contentType || '' });
            return { attachment: await postAttachment(blob, entry.meta) };
        }
        case 'pb:prompts':
            return { prompts: await api('/api/templates') };
        case 'pb:prompt-used':
            await api(`/api/templates/${encodeURIComponent(message.id)}/used`, { method: 'POST' });
            return {};
        case 'pb:lookup':
            return lookup(message.workspace);
        case 'pb:media-access':
            return { allowed: await otherSitesAllowed() };
        case 'pb:health': {
            const settings = await getSettings();
            const health = await api('/actuator/health');
            // health needs no token: ask for something that does, so a wrong token doesn't read as connected
            if (normalizeServerUrl(settings.serverUrl) === CLOUD_URL) await api('/api/workspaces');
            return { status: health?.status ?? 'UNKNOWN', serverUrl: settings.serverUrl };
        }
        default:
            throw new Error(`Unknown request ${message?.type}`);
    }
}

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
    handle(message, sender)
        .then(result => sendResponse({ ok: true, ...result }))
        .catch(error => sendResponse({ ok: false, error: error.message }));
    return true; // async response
});

// ---------------------------------------------------------------- the Insert prompt shortcut
chrome.commands.onCommand.addListener((command, tab) => {
    if (command !== 'insert-prompt' || tab?.id == null) return;
    chrome.tabs.sendMessage(tab.id, { type: 'pb:insert-prompt' }).catch(() => {}); // no AI chat on this page
});

// ---------------------------------------------------------------- right-click: save selection (any page)
chrome.runtime.onInstalled.addListener(() => {
    chrome.contextMenus.create({ id: MENU_ID, title: 'Save selection to PromptBackup', contexts: ['selection'] });
});

function notify(title, message) {
    chrome.notifications.create({ type: 'basic', iconUrl: 'icons/icon128.png', title, message, priority: 0 });
}

async function selectionMarkdown(tabId) {
    try {
        const response = await chrome.tabs.sendMessage(tabId, { type: 'pb:selection' });
        return response?.markdown || '';
    } catch {
        return ''; // no content script on this site: fall back to the plain selection text
    }
}

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
    if (info.menuItemId !== MENU_ID || !tab) return;
    try {
        const settings = await getSettings();
        const markdown = tab.id != null ? await selectionMarkdown(tab.id) : '';
        let host = '';
        try { host = new URL(tab.url ?? info.pageUrl).hostname; } catch { /* about:blank etc. */ }
        const note = await saveNote(buildSelectionNote({
            text: markdown || info.selectionText || '', pageUrl: info.pageUrl ?? tab.url ?? '',
            pageTitle: tab.title ?? '', siteId: siteForHost(host)?.id ?? null, settings,
        }));
        notify('Saved to PromptBackup', savedMessage(note));
        chrome.tabs.sendMessage(tab.id, { type: 'pb:toast', text: savedMessage(note) }).catch(() => {});
    } catch (error) {
        notify('PromptBackup: not saved', error.message);
        chrome.tabs.sendMessage(tab.id, { type: 'pb:toast', text: error.message, error: true }).catch(() => {});
    }
});
