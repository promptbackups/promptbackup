// /admin: traffic, downloads, accounts, contact-form messages and ratings, for the confirmed admin addresses only (the API checks; this page only
// shows what the API returns). Charts are plain SVG: one series each, so no legend; the title names the series.
// Every value is also in a table view. Text from the data goes in with textContent only.
import { signOut } from '@firebase/auth';
import { $, ApiError, api, auth, currentUser, show } from './firebase.js';

const SVG = 'http://www.w3.org/2000/svg';
const number = new Intl.NumberFormat('en');
const compact = new Intl.NumberFormat('en', { notation: 'compact', maximumFractionDigits: 1 });
const big = n => (n >= 10000 ? compact.format(n) : number.format(n));
const shortDay = day => new Date(`${day}T00:00:00Z`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', timeZone: 'UTC' });
const longDay = day => new Date(`${day}T00:00:00Z`).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' });
const date = iso => (iso ? new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '');
const PAGE_NAMES = {
    home: 'Home', signin: 'Sign-in', download: 'Download', account: 'Account', license: 'License', privacy: 'Privacy',
    contact: 'Contact', feedback: 'Rate PromptBackup', ideas: 'Ideas', other: 'Other pages',
};
const IDEA_STATUSES = { pending: 'Waiting for approval', open: 'Open', planned: 'Planned', done: 'Done', declined: 'Not planned' };
const TOPIC_NAMES = { problem: 'Problem with the download or install', question: 'Question', other: 'Something else' };
const when = iso => new Date(iso).toLocaleString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
const METHOD_NAMES = { 'google.com': 'Google', password: 'Email and password' };

let days = 30;
let stats = null;
let accounts = [];
let inbox = [];      // contact-form messages
let ratings = null;  // { count, average, stars, feedback }
let ideaList = [];   // the ideas board, waiting ones included

const say = (text, kind = 'info') => {
    $('status').textContent = text;
    $('status').className = `status ${kind}`;
};

function svg(name, attrs, parent) {
    const node = document.createElementNS(SVG, name);
    for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, String(v));
    parent?.appendChild(node);
    return node;
}

/** A clean top for the y axis, and its ticks (whole numbers only). */
function scale(maxValue) {
    if (maxValue <= 4) return { max: 4, ticks: [0, 1, 2, 3, 4] };
    const power = 10 ** Math.floor(Math.log10(maxValue));
    const max = [1, 2, 2.5, 5, 10].map(s => s * power).find(v => v >= maxValue);
    const step = Number.isInteger(max / 4) ? max / 4 : max / 2;
    const ticks = [];
    for (let t = 0; t <= max; t += step) ticks.push(t);
    return { max, ticks };
}

/** Line (page views) or columns (downloads, accounts) over the days of the period, with a hover/focus readout. */
function timeChart(box, series, key, kind, noun) {
    box.replaceChildren();
    const W = Math.max(280, Math.floor(box.clientWidth));
    const H = 220;
    const m = { l: 44, r: 18, t: 18, b: 28 };
    const iw = W - m.l - m.r;
    const ih = H - m.t - m.b;
    const n = series.length;
    const values = series.map(d => d[key]);
    const { max, ticks } = scale(Math.max(0, ...values));
    const y = v => m.t + ih - (v / max) * ih;
    const band = iw / n;
    const x = i => (kind === 'line' ? m.l + (n === 1 ? iw / 2 : (i * iw) / (n - 1)) : m.l + band * i + band / 2);
    const total = values.reduce((a, b) => a + b, 0);

    const chart = svg('svg', {
        viewBox: `0 0 ${W} ${H}`, width: W, height: H, tabindex: 0, role: 'img',
        'aria-label': `${total} ${noun} from ${shortDay(series[0].day)} to ${shortDay(series[n - 1].day)}; use the arrow keys to read each day`,
    }, box);

    for (const t of ticks) {
        svg('line', { x1: m.l, x2: W - m.r, y1: y(t), y2: y(t), class: 'grid' }, chart);
        svg('text', { x: m.l - 8, y: y(t) + 4, class: 'tick', 'text-anchor': 'end' }, chart).textContent = number.format(t);
    }
    for (const i of [...new Set([0, Math.floor((n - 1) / 2), n - 1])]) {
        const anchor = kind === 'line' ? (i === 0 ? 'start' : i === n - 1 ? 'end' : 'middle') : 'middle';
        svg('text', { x: x(i), y: H - 8, class: 'tick', 'text-anchor': anchor }, chart).textContent = shortDay(series[i].day);
    }

    const marks = [];
    if (kind === 'line') {
        const pts = values.map((v, i) => [x(i), y(v)]);
        const d = pts.map(([px, py], i) => `${i ? 'L' : 'M'}${px.toFixed(1)},${py.toFixed(1)}`).join('');
        svg('path', { d: `${d}L${x(n - 1)},${y(0)}L${x(0)},${y(0)}Z`, class: 'area' }, chart);
        svg('path', { d, class: 'line' }, chart);
        const [ex, ey] = pts[n - 1];
        svg('circle', { cx: ex, cy: ey, r: 4, class: 'dot' }, chart);
        svg('text', { x: ex - 8, y: Math.max(12, ey - 10), class: 'end-label', 'text-anchor': 'end' }, chart).textContent = number.format(values[n - 1]);
    } else {
        const bw = Math.min(24, Math.max(2, band - 2)); // 2px surface gap between neighbours
        let tallest = -1;
        values.forEach((v, i) => {
            if (v > (values[tallest] ?? 0)) tallest = i;
            if (!v) { marks.push(null); return; }
            const h = Math.max(2, y(0) - y(v));
            const x0 = x(i) - bw / 2;
            const r = Math.min(4, bw / 2, h);
            const top = y(0) - h;
            marks.push(svg('path', {
                d: `M${x0},${y(0)}V${top + r}Q${x0},${top} ${x0 + r},${top}H${x0 + bw - r}Q${x0 + bw},${top} ${x0 + bw},${top + r}V${y(0)}Z`,
                class: 'bar',
            }, chart));
        });
        if (tallest >= 0) {
            svg('text', { x: x(tallest), y: y(values[tallest]) - 6, class: 'end-label', 'text-anchor': 'middle' }, chart)
                .textContent = number.format(values[tallest]);
        }
    }

    // readout: a crosshair on the line, the hovered column lifts; one tooltip, same on keyboard focus
    const cross = svg('line', { y1: m.t, y2: m.t + ih, class: 'crosshair', visibility: 'hidden' }, chart);
    const ring = kind === 'line' ? svg('circle', { r: 4, class: 'dot', visibility: 'hidden' }, chart) : null;
    const tip = document.createElement('div');
    tip.className = 'tip';
    tip.hidden = true;
    const tipValue = document.createElement('strong');
    const tipDay = document.createElement('span');
    tip.append(tipValue, tipDay);
    box.appendChild(tip);
    let current = -1;

    function point(i) {
        current = Math.max(0, Math.min(n - 1, i));
        const v = values[current];
        tipValue.textContent = `${number.format(v)} ${v === 1 ? noun.replace(/s$/, '') : noun}`;
        tipDay.textContent = longDay(series[current].day);
        tip.hidden = false;
        const left = x(current);
        tip.style.left = `${Math.min(Math.max(left, 70), W - 70)}px`;
        tip.style.top = `${Math.max(0, y(v) - 58)}px`;
        if (kind === 'line') {
            cross.setAttribute('x1', left);
            cross.setAttribute('x2', left);
            cross.setAttribute('visibility', 'visible');
            ring.setAttribute('cx', left);
            ring.setAttribute('cy', y(v));
            ring.setAttribute('visibility', 'visible');
        } else {
            marks.forEach((mark, j) => mark?.classList.toggle('hot', j === current));
        }
    }
    function clear() {
        current = -1;
        tip.hidden = true;
        cross.setAttribute('visibility', 'hidden');
        ring?.setAttribute('visibility', 'hidden');
        marks.forEach(mark => mark?.classList.remove('hot'));
    }
    const hit = svg('rect', { x: m.l, y: m.t, width: iw, height: ih, fill: 'transparent' }, chart);
    hit.addEventListener('pointermove', e => {
        const px = e.clientX - chart.getBoundingClientRect().left;
        point(kind === 'line' ? Math.round(((px - m.l) / iw) * (n - 1)) : Math.floor((px - m.l) / band));
    });
    hit.addEventListener('pointerleave', clear);
    chart.addEventListener('focus', () => point(n - 1));
    chart.addEventListener('blur', clear);
    chart.addEventListener('keydown', e => {
        if (e.key === 'ArrowLeft') { point(current - 1); e.preventDefault(); }
        if (e.key === 'ArrowRight') { point(current + 1); e.preventDefault(); }
    });
}

/** A table from rows of cells; numeric columns are right-aligned. */
function table(box, head, rows, numeric = [], empty = 'Nothing yet.') {
    box.replaceChildren();
    if (!rows.length) {
        const p = document.createElement('p');
        p.className = 'hint';
        p.textContent = empty;
        box.appendChild(p);
        return;
    }
    const t = document.createElement('table');
    t.className = 'data-table';
    const tr = t.createTHead().insertRow();
    head.forEach((h, i) => {
        const th = document.createElement('th');
        th.textContent = h;
        if (numeric.includes(i)) th.className = 'num';
        tr.appendChild(th);
    });
    const body = t.createTBody();
    for (const row of rows) {
        const r = body.insertRow();
        row.forEach((cell, i) => {
            const td = r.insertCell();
            td.textContent = cell;
            if (numeric.includes(i)) td.className = 'num';
        });
    }
    box.appendChild(t);
}

function funnel(box, steps) {
    box.replaceChildren();
    const first = steps[0].value;
    const max = Math.max(1, ...steps.map(s => s.value));
    for (const s of steps) {
        const row = document.createElement('div');
        row.className = 'f-row';
        const name = document.createElement('span');
        name.className = 'f-name';
        name.textContent = s.step;
        const track = document.createElement('div');
        track.className = 'f-track';
        const bar = document.createElement('div');
        bar.className = 'f-bar';
        bar.style.width = `${(s.value / max) * 100}%`;
        const value = document.createElement('span');
        value.className = 'f-value';
        value.textContent = number.format(s.value);
        if (first > 0 && s !== steps[0]) {
            const share = document.createElement('small');
            const pct = (s.value / first) * 100;
            share.textContent = ` ${pct >= 10 || pct === 0 ? Math.round(pct) : pct.toFixed(1)}% of home page views`;
            value.appendChild(share);
        }
        track.append(bar, value);
        row.append(name, track);
        box.appendChild(row);
    }
}

function renderCharts() {
    if (!stats) return;
    timeChart($('c-views'), stats.series, 'views', 'line', 'page views');
    timeChart($('c-downloads'), stats.series, 'downloads', 'columns', 'downloads');
    timeChart($('c-signups'), stats.series, 'signups', 'columns', 'new accounts');
}

function renderStats() {
    const t = stats.totals;
    $('range').textContent = `${longDay(stats.from)} to ${longDay(stats.to)} (UTC)`;
    $('t-views').textContent = big(t.pageViews);
    $('t-signups').textContent = big(t.newAccounts);
    $('t-downloads').textContent = big(t.downloads);
    $('t-without').textContent = `${number.format(t.withoutAccount)} without an account`;
    $('t-downloaders').textContent = big(t.downloaders);
    $('t-accounts').textContent = big(t.accounts);
    $('t-verified').textContent = `${number.format(t.verifiedAccounts)} confirmed`;
    $('t-dl-all').textContent = big(t.downloadsAllTime);
    $('t-dlers-all').textContent = big(t.downloadersAllTime);
    $('t-updates').textContent = big(t.wantUpdates);
    renderCharts();
    const perDay = key => stats.series.slice().reverse().map(d => [longDay(d.day), number.format(d[key])]);
    table($('tv-views'), ['Day', 'Page views'], perDay('views'), [1]);
    table($('tv-downloads'), ['Day', 'Downloads'], perDay('downloads'), [1]);
    table($('tv-signups'), ['Day', 'New accounts'], perDay('signups'), [1]);
    funnel($('funnel'), stats.funnel);
    table($('t-pages'), ['Page', 'Views'], stats.pages.map(p => [PAGE_NAMES[p.page] ?? p.page, number.format(p.views)]), [1], 'No page views in this period yet.');
    table($('t-referrers'), ['Site', 'Views'], stats.referrers.map(r => [r.host, number.format(r.views)]), [1], 'No other site has linked here in this period.');
    table($('t-versions'), ['Version', 'Downloads'], stats.versions.map(v => [v.version, number.format(v.downloads)]), [1], 'No downloads in this period yet.');
    table($('t-methods'), ['Signs in with', 'Accounts'], stats.signInMethods.map(m => [METHOD_NAMES[m.method] ?? m.method, number.format(m.accounts)]), [1], 'No accounts yet.');
}

function renderAccounts() {
    const only = $('only-downloaders').checked;
    const rows = accounts.filter(a => !only || a.downloadCount > 0).map(a => [
        a.email ?? '',
        METHOD_NAMES[a.signInMethod] ?? a.signInMethod,
        a.emailVerified ? 'Yes' : 'No',
        date(a.createdAt),
        date(a.lastSignInAt),
        number.format(a.downloadCount),
        date(a.lastDownloadAt),
        a.wantsUpdates ? 'Yes' : 'No',
    ]);
    table($('t-users'), ['Email', 'Signs in with', 'Confirmed', 'Joined', 'Last sign-in', 'Downloads', 'Last download', 'Update emails'],
        rows, [5], only ? 'Nobody has downloaded yet.' : 'No accounts yet.');
}

function element(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
}

/** mailto: link to answer a message; the address is encoded except its @ (it passed the API's address check). */
function replyLink(email) {
    const to = encodeURIComponent(email).replace(/%40/g, '@');
    return `mailto:${to}?subject=${encodeURIComponent('Re: your message to PromptBackup')}`;
}

async function changeMessage(m, action) {
    try {
        if (action === 'delete') {
            await api('DELETE', `/admin/messages?id=${encodeURIComponent(m.id)}`);
            inbox = inbox.filter(x => x !== m);
        } else {
            await api('PUT', '/admin/messages', { id: m.id, done: !m.done });
            m.done = !m.done;
        }
        say('');
    } catch (e) {
        if (e instanceof ApiError && e.code === 'gone') inbox = inbox.filter(x => x !== m);
        say(e.message, 'error');
    }
    renderMessages();
}

function renderMessages() {
    const showDone = $('show-done').checked;
    $('t-open').textContent = big(inbox.filter(m => !m.done).length);
    const box = $('t-messages');
    box.replaceChildren();
    const shown = inbox.filter(m => showDone || !m.done);
    if (!shown.length) {
        box.appendChild(element('p', 'hint', inbox.length ? 'No open messages. Tick "Show done" to see the others.' : 'No messages yet.'));
        return;
    }
    for (const m of shown) {
        const item = element('article', m.done ? 'message done' : 'message');
        const head = element('div', 'message-head');
        head.append(element('strong', '', m.email), element('span', '', TOPIC_NAMES[m.topic] ?? m.topic),
            element('span', '', when(m.createdAt)), element('span', '', m.signedIn ? 'Signed in' : 'Not signed in'));
        if (m.done) head.append(element('span', '', 'Done'));
        const actions = element('div', 'message-actions');
        const reply = element('a', '', 'Reply');
        reply.href = replyLink(m.email);
        const toggle = element('button', 'text-button', m.done ? 'Mark open' : 'Mark done');
        toggle.type = 'button';
        toggle.addEventListener('click', () => changeMessage(m, 'toggle'));
        const remove = element('button', 'text-button danger-text', 'Delete');
        remove.type = 'button';
        remove.addEventListener('click', () => {
            const sure = element('button', 'text-button danger-text', 'Delete for good');
            sure.type = 'button';
            sure.addEventListener('click', () => changeMessage(m, 'delete'));
            const keep = element('button', 'text-button', 'Keep it');
            keep.type = 'button';
            keep.addEventListener('click', renderMessages);
            actions.replaceChildren(element('span', '', 'Delete this message?'), sure, keep);
            keep.focus();
        });
        actions.append(reply, toggle, remove);
        item.append(head, element('p', 'message-text', m.message), actions);
        box.appendChild(item);
    }
}

async function changeIdea(idea, change) {
    try {
        if (change === 'delete') {
            await api('DELETE', `/admin/ideas?id=${encodeURIComponent(idea.id)}`);
            ideaList = ideaList.filter(x => x !== idea);
        } else {
            const { idea: saved } = await api('PUT', '/admin/ideas', { id: idea.id, ...change });
            Object.assign(idea, saved);
        }
        say('');
    } catch (e) {
        if (e instanceof ApiError && e.code === 'gone') ideaList = ideaList.filter(x => x !== idea);
        say(e.message, 'error');
    }
    renderIdeas();
}

function textButton(label, onClick, className = 'text-button') {
    const button = element('button', className, label);
    button.type = 'button';
    button.addEventListener('click', onClick);
    return button;
}

/** Title and details become fields; Save sends them. */
function editIdea(idea, item) {
    const title = element('input');
    title.value = idea.title;
    title.maxLength = 100;
    title.setAttribute('aria-label', 'Title');
    const details = element('textarea');
    details.value = idea.details;
    details.maxLength = 2000;
    details.rows = 4;
    details.setAttribute('aria-label', 'Details');
    const fields = element('div', 'idea-edit field');
    fields.append(title, details);
    const actions = element('div', 'message-actions');
    actions.append(textButton('Save', () => changeIdea(idea, { title: title.value, details: details.value })),
        textButton('Cancel', renderIdeas));
    item.replaceChildren(item.firstChild, fields, actions);
    title.focus();
}

function renderIdeas() {
    const waiting = ideaList.filter(i => i.status === 'pending');
    $('t-ideas-waiting').textContent = big(waiting.length);
    $('t-ideas-total').textContent = `${number.format(ideaList.length - waiting.length)} on the board`;
    const box = $('t-ideas');
    box.replaceChildren();
    if (!ideaList.length) {
        box.appendChild(element('p', 'hint', 'No ideas yet. Post a few of your own to start the board.'));
        return;
    }
    const order = [...waiting, ...ideaList.filter(i => i.status !== 'pending').sort((a, b) => b.votes - a.votes)];
    for (const idea of order) {
        const item = element('article', 'message');
        const head = element('div', 'message-head');
        head.append(element('strong', '', idea.title), element('span', '', IDEA_STATUSES[idea.status] ?? idea.status),
            element('span', '', `${number.format(idea.votes)} ${idea.votes === 1 ? 'vote' : 'votes'}`),
            element('span', '', idea.email ?? 'Account deleted'), element('span', '', when(idea.createdAt)));
        const actions = element('div', 'message-actions');
        if (idea.status === 'pending') {
            actions.appendChild(textButton('Approve', () => changeIdea(idea, { status: 'open' })));
        } else {
            const status = element('select', 'idea-status-select');
            status.setAttribute('aria-label', `Status of "${idea.title}"`);
            for (const [value, label] of Object.entries(IDEA_STATUSES)) {
                const option = element('option', '', label);
                option.value = value;
                option.selected = value === idea.status;
                status.appendChild(option);
            }
            status.addEventListener('change', () => changeIdea(idea, { status: status.value }));
            actions.appendChild(status);
        }
        actions.append(textButton('Edit', () => editIdea(idea, item)), textButton('Delete', () => {
            const keep = textButton('Keep it', renderIdeas);
            actions.replaceChildren(element('span', '', 'Delete this idea and its votes?'),
                textButton('Delete for good', () => changeIdea(idea, 'delete'), 'text-button danger-text'), keep);
            keep.focus();
        }, 'text-button danger-text'));
        item.append(head);
        if (idea.details) item.appendChild(element('p', 'message-text', idea.details));
        item.appendChild(actions);
        box.appendChild(item);
    }
}

function renderRatings() {
    const { count, average, stars, feedback } = ratings;
    const many = n => (n === 1 ? '1 rating' : `${number.format(n)} ratings`);
    $('t-rating').textContent = average === null ? 'None yet' : `${average.toFixed(1)} of 5`;
    $('t-ratings').textContent = `from ${many(count)}`;
    $('rating-summary').textContent = count
        ? `Average ${average.toFixed(1)} of 5 from ${many(count)}. Only you see these.`
        : 'No ratings yet. People rate PromptBackup on the feedback page, after signing in.';
    const box = $('t-stars');
    box.replaceChildren();
    if (count) {
        const max = Math.max(1, ...stars.map(s => s.count));
        for (const s of stars) {
            const row = element('div', 'f-row');
            const track = element('div', 'f-track');
            const bar = element('div', 'f-bar');
            bar.style.width = `${(s.count / max) * 100}%`;
            const value = element('span', 'f-value', number.format(s.count));
            value.appendChild(element('small', '', ` ${Math.round((s.count / count) * 100)}%`));
            track.append(bar, value);
            row.append(element('span', 'f-name', s.stars === 1 ? '1 star' : `${s.stars} stars`), track);
            box.appendChild(row);
        }
    }
    table($('t-feedback'), ['Rating', 'Comment', 'Email', 'Last changed', 'Downloaded'], feedback.map(f => [
        `${f.rating} of 5`, f.comment || '(no comment)', f.email ?? '', date(f.updatedAt), f.downloaded ? 'Yes' : 'No',
    ]), [], 'No ratings yet.');
    $('t-feedback').querySelectorAll('tbody td:nth-child(2)').forEach(td => td.classList.add('comment'));
}

async function load(withAccounts) {
    $('dashboard').classList.add('loading'); // keep the frame while it reloads
    try {
        const [s, u, m, f, i] = await Promise.all([
            api('GET', `/admin/stats?days=${days}`),
            withAccounts ? api('GET', '/admin/users') : null,
            withAccounts ? api('GET', '/admin/messages') : null,
            withAccounts ? api('GET', '/admin/feedback') : null,
            withAccounts ? api('GET', '/admin/ideas') : null,
        ]);
        stats = s;
        if (u) accounts = u.users;
        if (m) inbox = m.messages;
        if (f) ratings = f;
        if (i) ideaList = i.ideas;
        show('filters');
        show('dashboard');
        say('');
        renderStats();
        if (u) renderAccounts();
        if (m) renderMessages();
        if (f) renderRatings();
        if (i) renderIdeas();
    } catch (e) {
        if (e instanceof ApiError && e.code === 'not-admin') {
            $('title').textContent = 'Admin';
            $('denied-email').textContent = auth.currentUser?.email ?? '';
            say('');
            show('denied');
            return;
        }
        if (e instanceof ApiError && e.status === 401) {
            await signOut(auth);
            location.replace('/signin?next=admin');
            return;
        }
        say(e.message, 'error');
    } finally {
        $('dashboard').classList.remove('loading');
    }
}

document.querySelectorAll('[data-days]').forEach(button => button.addEventListener('click', () => {
    days = Number(button.dataset.days);
    document.querySelectorAll('[data-days]').forEach(b => b.setAttribute('aria-pressed', String(b === button)));
    load(false);
}));
$('refresh').addEventListener('click', () => load(true));
$('only-downloaders').addEventListener('change', renderAccounts);
$('show-done').addEventListener('change', renderMessages);
$('signout').addEventListener('click', async () => {
    await signOut(auth);
    location.assign('/');
});
let frame = 0;
new ResizeObserver(() => {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(renderCharts);
}).observe($('c-views'));

const user = await currentUser();
if (!user) location.replace('/signin?next=admin');
else await load(true);
