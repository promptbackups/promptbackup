// /ideas: the ideas board. Anyone reads the approved ideas; a confirmed account suggests features (they wait for the
// admin's approval, and only their author sees them until then) and votes, one vote per idea. A vote changes the
// count in place, so the list doesn't jump under the pointer. Text from the data goes in with textContent only.
import { signOut } from '@firebase/auth';
import { $, ApiError, api, auth, currentUser, needsConfirming, show } from './firebase.js';

const STATUS_NAMES = { pending: 'Waiting for approval: only you can see it', planned: 'Planned', done: 'Done', declined: 'Not planned' };
const VOTABLE = new Set(['open', 'planned']);
const SVG = 'http://www.w3.org/2000/svg';
const date = iso => new Date(iso).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });
const plural = n => (n === 1 ? 'vote' : 'votes');

let ideas = [];
let sort = 'votes';
let user = null;

const say = (text, kind = 'info') => {
    $('status').textContent = text;
    $('status').className = `status ${kind}`;
};

function element(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = String(text);
    return node;
}

function arrow() {
    const svg = document.createElementNS(SVG, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS(SVG, 'path');
    path.setAttribute('d', 'M6 14.5l6-6.5 6 6.5');
    svg.appendChild(path);
    return svg;
}

function paintVote(button, idea) {
    button.setAttribute('aria-pressed', String(idea.voted));
    button.setAttribute('aria-label', `Vote for "${idea.title}", ${idea.votes} ${plural(idea.votes)}`);
    button.querySelector('.vote-count').textContent = String(idea.votes);
    button.querySelector('.vote-word').textContent = plural(idea.votes);
}

function voteControl(idea) {
    if (!VOTABLE.has(idea.status)) {
        const box = element('div', 'vote closed');
        box.append(element('span', 'vote-count', idea.votes), element('span', 'vote-word', plural(idea.votes)));
        return box;
    }
    const button = element('button', 'vote');
    button.type = 'button';
    button.append(arrow(), element('span', 'vote-count'), element('span', 'vote-word'));
    paintVote(button, idea);
    button.addEventListener('click', () => toggleVote(idea, button));
    return button;
}

function item(idea) {
    const li = element('li', `idea ${idea.status}`);
    const body = element('div', 'idea-body');
    body.appendChild(element('h3', '', idea.title));
    if (idea.details) body.appendChild(element('p', 'idea-details', idea.details));
    const meta = element('p', 'idea-meta');
    if (STATUS_NAMES[idea.status]) meta.appendChild(element('span', `idea-status ${idea.status}`, STATUS_NAMES[idea.status]));
    meta.appendChild(element('span', '', `Suggested ${date(idea.createdAt)}`));
    if (idea.mine && idea.status !== 'pending') meta.appendChild(element('span', '', 'Your idea'));
    body.appendChild(meta);
    li.append(voteControl(idea), body);
    return li;
}

const byVotes = (a, b) => b.votes - a.votes || b.createdAt.localeCompare(a.createdAt);
const byDate = (a, b) => b.createdAt.localeCompare(a.createdAt);

function fill(list, rows) {
    list.replaceChildren(...rows.map(item));
}

function render() {
    const mineWaiting = ideas.filter(i => i.status === 'pending').sort(byDate);
    const open = ideas.filter(i => VOTABLE.has(i.status)).sort(sort === 'new' ? byDate : byVotes);
    const list = $('ideas');
    fill(list, [...mineWaiting, ...open]);
    if (!mineWaiting.length && !open.length) {
        list.appendChild(element('li', 'ideas-empty', 'No ideas here yet. Suggest the first one.'));
    }
    for (const status of ['done', 'declined']) {
        const rows = ideas.filter(i => i.status === status).sort(byVotes);
        fill($(`${status}-ideas`), rows);
        show(`${status}-group`, rows.length > 0);
    }
}

function askToConfirm() {
    $('unverified-email').textContent = user?.email ?? '';
    show('unverified');
    $('unverified').scrollIntoView({ block: 'nearest' });
}

/** Errors from the API: an expired sign-in goes back through /signin; the rest are said on the page. */
async function failed(e) {
    if (e instanceof ApiError && e.status === 401) {
        await signOut(auth);
        location.replace('/signin?next=ideas');
        return;
    }
    if (e instanceof ApiError && e.code === 'unverified') return askToConfirm();
    say(e.message, 'error');
    if (e instanceof ApiError && (e.code === 'gone' || e.code === 'closed')) await load(); // changed meanwhile
}

async function toggleVote(idea, button) {
    if (!user) {
        location.assign('/signin?next=ideas');
        return;
    }
    if (needsConfirming(user)) return askToConfirm();
    const before = { votes: idea.votes, voted: idea.voted };
    const want = !idea.voted;
    Object.assign(idea, { voted: want, votes: idea.votes + (want ? 1 : -1) });
    paintVote(button, idea);
    button.disabled = true;
    try {
        const { votes, voted } = await api('PUT', '/ideas/vote', { id: idea.id, vote: want });
        Object.assign(idea, { votes, voted });
        say('');
    } catch (e) {
        Object.assign(idea, before);
        await failed(e);
    } finally {
        button.disabled = false;
        if (button.isConnected) {
            paintVote(button, idea);
            button.focus();
        }
    }
}

const form = $('idea-form');

function openForm(open) {
    form.hidden = !open;
    $('suggest').hidden = open;
    if (open) $('idea-title').focus();
    else $('suggest').focus();
}

$('suggest').addEventListener('click', () => {
    if (needsConfirming(user)) return askToConfirm();
    say('');
    openForm(true);
});
$('cancel').addEventListener('click', () => openForm(false));

form.addEventListener('submit', async e => {
    e.preventDefault();
    const title = $('idea-title').value.trim();
    if (!title) {
        say('Give your idea a short title.', 'error');
        $('idea-title').focus();
        return;
    }
    $('send').disabled = true;
    $('send').textContent = 'Sending…';
    try {
        const { idea } = await api('POST', '/ideas', { title, details: $('idea-details').value });
        ideas.push(idea);
        render();
        form.reset();
        openForm(false);
        say(idea.status === 'pending'
            ? "Thanks! Your idea is saved. Everyone can see it once we've checked it."
            : 'Your idea is on the board.', 'ok');
    } catch (err) {
        await failed(err);
    } finally {
        $('send').disabled = false;
        $('send').textContent = 'Send idea';
    }
});

document.querySelectorAll('[data-sort]').forEach(button => button.addEventListener('click', () => {
    sort = button.dataset.sort;
    document.querySelectorAll('[data-sort]').forEach(b => b.setAttribute('aria-pressed', String(b === button)));
    render();
}));

async function load() {
    try {
        ({ ideas } = await api('GET', '/ideas'));
        render();
        if ($('status').textContent === 'Loading the ideas…') say('');
    } catch (e) {
        say(e.message, 'error');
    }
}

user = await currentUser();
show(user ? 'suggest' : 'signin-to-suggest');
await load();
