// Pure helpers shared by the background worker and the popup (and unit-tested with Node).

export const DEFAULTS = Object.freeze({
    serverUrl: 'http://localhost:18080',
    workspace: 'browser-notes',
    notebook: 'General',
    tags: '',
});

export const SITES = Object.freeze([
    { id: 'chatgpt', name: 'ChatGPT', hosts: ['chatgpt.com', 'chat.openai.com'] },
    { id: 'gemini', name: 'Gemini', hosts: ['gemini.google.com'] },
    { id: 'claude', name: 'Claude', hosts: ['claude.ai'] },
    { id: 'copilot', name: 'Copilot', hosts: ['copilot.microsoft.com'] },
    { id: 'perplexity', name: 'Perplexity', hosts: ['www.perplexity.ai', 'perplexity.ai'] },
]);

const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1', '[::1]']);
/** Names that exist only on a local network: mDNS (.local), home routers (.lan), RFC 8375 (.home.arpa). */
const NETWORK_NAME_SUFFIXES = ['.local', '.lan', '.home.arpa'];

/** A private IPv4 address (RFC 1918): 10.0.0.0/8, 172.16.0.0/12 or 192.168.0.0/16. */
function isPrivateIPv4(host) {
    const parts = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(host);
    if (!parts) return false;
    const [a, b] = [Number(parts[1]), Number(parts[2])];
    return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}

const isOnLocalNetwork = host => isPrivateIPv4(host)
    || NETWORK_NAME_SUFFIXES.some(suffix => host.endsWith(suffix) && host.length > suffix.length);

/** Largest image/video/audio copy sent to PromptBackup (its default promptstore.attachments.max-bytes). */
export const MAX_MEDIA_BYTES = 100 * 1024 * 1024;

/**
 * Optional host access (manifest optional_host_permissions) that lets the worker fetch, with the user's cookies, the
 * images and videos an answer shows from other sites. Switched on in the popup; without it only files a site shares
 * with any page (CORS) are copied.
 */
export const OTHER_SITE_ORIGINS = Object.freeze(['https://*/*']);

/** A fresh permissions request object for chrome.permissions.contains / request / remove. */
export function otherSitesPermission() {
    return { origins: [...OTHER_SITE_ORIGINS] };
}

/** Base64 (one chunk of a file the page read) → bytes. */
export function base64ToBytes(base64) {
    const binary = atob(String(base64 ?? ''));
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
}

export function siteForHost(hostname) {
    const host = (hostname ?? '').toLowerCase();
    return SITES.find(site => site.hosts.includes(host)) ?? null;
}

/**
 * The extension talks only to a PromptBackup server on this computer or on the user's local network (a private
 * address or a local name, such as a home server), never to one on the internet: notes don't leave the network.
 */
export const CLOUD_URL = 'https://app.promptbackups.com';

/** The sign-in token goes to PromptBackup Cloud only, never to a server on this computer or the local network. */
export function authHeaders(serverUrl, token) {
    const value = String(token ?? '').trim();
    return value && normalizeServerUrl(serverUrl) === CLOUD_URL ? { Authorization: `Bearer ${value}` } : {};
}

export function normalizeServerUrl(value) {
    let url;
    try {
        url = new URL(String(value ?? '').trim());
    } catch {
        throw new Error('Server URL is not a valid URL');
    }
    if (url.protocol !== 'http:' && url.protocol !== 'https:') {
        throw new Error('Server URL must start with http:// or https://');
    }
    const host = url.hostname.toLowerCase();
    if (url.origin === CLOUD_URL) {
        return CLOUD_URL;
    }
    if (!LOCAL_HOSTS.has(host) && !isOnLocalNetwork(host)) {
        throw new Error('Server URL must be on this computer or your local network '
            + '(localhost, 192.168.x.x, 10.x.x.x, 172.16-31.x.x, or a .local / .lan name)');
    }
    return `${url.protocol}//${url.host}${url.pathname.replace(/\/+$/, '')}`;
}

/**
 * What Chrome must allow before the extension can reach this server: nothing for this computer (granted at install),
 * the server's own site for one on the local network (manifest optional_host_permissions; asked when it is saved).
 */
export function serverPermission(serverUrl) {
    const url = new URL(normalizeServerUrl(serverUrl));
    return LOCAL_HOSTS.has(url.hostname) ? null : { origins: [`${url.protocol}//${url.hostname}/*`] };
}

/**
 * The defaults with the server URL that the Windows installer wrote into install-config.json (it may have moved
 * PromptBackup to another port); anything that is not a local server URL is ignored.
 */
export function withInstallConfig(config) {
    try {
        return { ...DEFAULTS, serverUrl: normalizeServerUrl(config.serverUrl) };
    } catch {
        return { ...DEFAULTS };
    }
}

/** Defaults for settings the user has not saved: install-config.json if the installer wrote one, else DEFAULTS. */
export async function loadDefaults(fetchFn, url) {
    try {
        const response = await fetchFn(url);
        return response.ok ? withInstallConfig(await response.json()) : { ...DEFAULTS };
    } catch {
        return { ...DEFAULTS };
    }
}

/**
 * What the popup stores: its fields, except a server URL equal to the default (the installer's or the built-in one),
 * which is removed instead, so saving other settings never pins the address and a later port change keeps applying.
 */
export function settingsToSave(values, defaults) {
    const { serverUrl, ...rest } = values;
    return serverUrl === defaults.serverUrl
        ? { set: rest, remove: ['serverUrl'] }
        : { set: { serverUrl, ...rest }, remove: [] };
}

export function parseTags(text) {
    const seen = new Set();
    for (const raw of String(text ?? '').split(',')) {
        const tag = raw.trim().toLowerCase();
        if (tag) seen.add(tag);
    }
    return [...seen];
}

function pick(formValue, fallback) {
    const value = (formValue ?? '').trim();
    return value || fallback;
}

/**
 * Note for one AI answer: the answer (Markdown) is the content, verbatim; the user's question becomes the source
 * prompt unless excluded; tags default to the site plus the configured default tags.
 */
export function buildAnswerNote({ siteId, answer, question, settings, form = {} }) {
    if (!answer || !answer.trim()) {
        throw new Error('The answer is empty — nothing to save');
    }
    const formTags = parseTags(form.tags);
    return {
        workspace: pick(form.workspace, settings.workspace),
        notebook: pick(form.notebook, settings.notebook),
        title: (form.title ?? '').trim(),
        content: answer,
        tags: formTags.length ? formTags : parseTags([siteId, settings.tags].filter(Boolean).join(',')),
        source: `${siteId}-web`,
        sourcePrompt: form.includeQuestion === false || !question ? null : question,
    };
}

function escapeLinkText(text) {
    return String(text ?? '').replace(/([\\[\]])/g, '\\$1');
}

/** Note for selected text on any page, with a "Source:" link back to the page. */
export function buildSelectionNote({ text, pageUrl, pageTitle, siteId, settings }) {
    if (!text || !text.trim()) {
        throw new Error('The selection is empty — nothing to save');
    }
    const title = (pageTitle ?? '').trim() || pageUrl;
    return {
        workspace: settings.workspace,
        notebook: settings.notebook,
        title: '',
        content: `${text}\n\n---\nSource: [${escapeLinkText(title)}](${pageUrl})`,
        tags: parseTags([siteId ?? 'web', settings.tags].filter(Boolean).join(',')),
        source: `${siteId ?? 'web'}-selection`,
        sourcePrompt: null,
    };
}

export function savedMessage(note) {
    return `Saved "${note.title}" to My Notes › ${note.notebook} (${note.workspace})`;
}
