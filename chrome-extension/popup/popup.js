import {
    loadDefaults, normalizeServerUrl, otherSitesPermission, serverPermission, settingsToSave, SITES,
} from '../lib/common.js';

/** Built-in defaults, or the server URL the Windows installer chose (install-config.json). */
const defaults = () => loadDefaults(fetch, chrome.runtime.getURL('install-config.json'));

const $ = id => document.getElementById(id);
const FIELDS = ['serverUrl', 'workspace', 'notebook', 'tags'];

function send(message) {
    return new Promise(resolve => chrome.runtime.sendMessage(message, response =>
        resolve(chrome.runtime.lastError ? { ok: false, error: chrome.runtime.lastError.message } : response)));
}

async function currentSettings() {
    const base = await defaults();
    return { ...base, ...(await chrome.storage.sync.get(base)) };
}

/** A server on the local network that Chrome hasn't allowed yet (null when nothing is missing). */
async function missingServerPermission(serverUrl) {
    let permission = null;
    try {
        permission = serverPermission(serverUrl);
    } catch {
        return null; // an address the popup refuses anyway
    }
    return permission && !(await chrome.permissions.contains(permission)) ? permission : null;
}

async function showStatus() {
    const status = $('status');
    const { serverUrl } = await currentSettings();
    if (await missingServerPermission(serverUrl)) {
        status.className = 'status err';
        status.textContent = `Click Save settings to let Chrome reach ${new URL(serverUrl).hostname}`;
        return;
    }
    const health = await send({ type: 'pb:health' });
    if (health?.ok && health.status === 'UP') {
        status.className = 'status';
        status.textContent = `Connected to ${health.serverUrl}`;
    } else {
        status.className = 'status err';
        status.textContent = health?.error || `Server status: ${health?.status ?? 'unknown'}`;
    }
}

async function showPage() {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    if (!tab?.id) return;
    try {
        const info = await chrome.tabs.sendMessage(tab.id, { type: 'pb:count' });
        const site = SITES.find(s => s.id === info?.site);
        $('page').textContent = site
            ? `${site.name}: ${info.answers} answer${info.answers === 1 ? '' : 's'} with a Save button on this page`
            : 'No supported AI chat on this page — right-click selected text to save it.';
    } catch {
        $('page').textContent = 'Right-click selected text on this page to save it.';
    }
}

async function loadSettings() {
    const settings = await currentSettings();
    for (const field of FIELDS) $(field).value = settings[field];
    $('token').value = (await chrome.storage.local.get({ token: '' })).token;
    $('open').href = `${settings.serverUrl.replace(/\/+$/, '')}/?view=notes`;
}

$('settings').addEventListener('submit', event => {
    event.preventDefault();
    const saved = $('saved');
    saved.className = 'saved';
    saved.textContent = '';
    const values = Object.fromEntries(FIELDS.map(f => [f, $(f).value.trim()]));
    let permission = null;
    try {
        if (values.serverUrl) {
            values.serverUrl = normalizeServerUrl(values.serverUrl);
            permission = serverPermission(values.serverUrl);
        }
    } catch (e) {
        saved.className = 'saved err';
        saved.textContent = e.message;
        return;
    }
    let allowed = Promise.resolve(true);
    if (permission) {
        // a server on the local network: Chrome asks once. request() must start inside the click (no await before
        // it); the address is stored first, because Chrome may close this popup while it asks.
        chrome.storage.sync.set({ serverUrl: values.serverUrl });
        allowed = chrome.permissions.request(permission);
    }
    finishSaving(values, allowed);
});

async function finishSaving(values, allowed) {
    const saved = $('saved');
    try {
        await chrome.storage.local.set({ token: $('token').value.trim() });
        if (!(await allowed)) {
            throw new Error(`Chrome didn't allow ${new URL(values.serverUrl).hostname}, so notes can't reach that server`);
        }
        const base = await defaults();
        values.serverUrl ||= base.serverUrl;
        values.workspace ||= base.workspace;
        values.notebook ||= base.notebook;
        const { set, remove } = settingsToSave(values, base);
        await chrome.storage.sync.set(set);
        if (remove.length) await chrome.storage.sync.remove(remove);
        saved.className = 'saved';
        saved.textContent = 'Saved';
    } catch (e) {
        saved.className = 'saved err';
        saved.textContent = e.message;
    }
    await loadSettings();
    await showStatus();
}

// ---------------------------------------------------------------- optional access to other sites (media copies)
async function showOtherSites() {
    $('otherSites').checked = await chrome.permissions.contains(otherSitesPermission());
}

$('otherSites').addEventListener('change', async event => {
    const note = $('otherSitesNote');
    note.classList.remove('err');
    try {
        // request() must start inside the click (a user gesture): no await before it. Chrome may close this popup
        // while it asks; the answer still applies and the box shows it next time.
        const changed = event.target.checked
            ? await chrome.permissions.request(otherSitesPermission())
            : await chrome.permissions.remove(otherSitesPermission());
        if (!changed && event.target.checked) {
            note.classList.add('err');
            note.textContent = 'Not allowed: files from other sites stay links in your notes.';
        }
    } catch (e) {
        note.classList.add('err');
        note.textContent = e.message;
    }
    await showOtherSites();
});
chrome.permissions.onAdded.addListener(showOtherSites);
chrome.permissions.onRemoved.addListener(showOtherSites);

loadSettings();
showStatus();
showPage();
showOtherSites();
