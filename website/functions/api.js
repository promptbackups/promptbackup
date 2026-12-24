// The promptbackups.com API, called by the site's own pages, with the Firebase ID token when someone is signed in:
//
//   POST   /api/download   a short-lived link to the setup in Cloud Storage (no sign-in needed; the limits are in download())
//   GET    /api/me         who is signed in and their role (for the page header)
//   GET    /api/account    the account page's details
//   PUT    /api/account    { "wantsUpdates": true|false }: emails about new versions, on or off
//   GET    /api/account/deletion   what deleting would mean: { cloud, paying } (the account page asks first)
//   DELETE /api/account    delete the account (downloads stay counted, without the person). PromptBackup Cloud uses the
//                          same sign-in: with a cloud account it takes ?keepSignIn=true and the sign-in is kept; 409
//                          when keepSignIn and what the cloud says don't match
//   POST   /api/hit        count a page view (no sign-in; page, day and referring site only)
//   POST   /api/contact    { email, topic, message }: a message for the site admin (no sign-in needed)
//   GET    /api/feedback   the signed-in person's rating of PromptBackup, if any
//   PUT    /api/feedback   { rating: 1-5, comment }: rate PromptBackup (one rating per account, replaced when sent again)
//   GET    /api/admin/stats?days=7|30|90   traffic, downloads and accounts (admin role only)
//   GET    /api/admin/users                 every account with its downloads (admin role only)
//   GET    /api/admin/messages              contact-form messages, newest first (admin role only)
//   PUT    /api/admin/messages              { id, done }: mark a message done or open again (admin role only)
//   DELETE /api/admin/messages?id=          delete a message (admin role only)
//   GET    /api/admin/feedback              ratings: average, count per star, comments (admin role only)
//   GET    /api/ideas            the ideas board: approved ideas for anyone, plus the signed-in person's own waiting ones
//   POST   /api/ideas            { title, details }: suggest a feature (waits for the admin's approval, except the admin's)
//   PUT    /api/ideas/vote       { id, vote: true|false }: one vote per account, on open and planned ideas
//   GET    /api/admin/ideas      every idea with who suggested it, newest first (admin role only)
//   PUT    /api/admin/ideas      { id, status?, title?, details? }: approve, edit or set the status (admin role only)
//   DELETE /api/admin/ideas?id=  delete an idea and its votes (admin role only)
//
// Roles: every signed-in account has the role "user"; a confirmed account whose email address is in the `admins`
// list of the Firestore document config/roles has the role "admin" (website/scripts/roles.mjs, or the Firebase
// console; read on every check, so a change applies at once). Each route names the role it needs.
//
// Firestore: users/{uid} (email, sign-in method, download count, update-email choice) and downloads/{id} (uid, or
// null without an account; file, version, time; no IP address), plus limits/downloads_{day} (the day's downloads
// without an account) and page-view counters: stats_daily/{day} (views per page) and
// stats_referrers/{day}_{host} (views per referring site); messages/{id} from the contact form (email, topic, message,
// uid of a signed-in sender or null, time, done) and limits/contact_{day} (the day's message counts: in total and per
// address, keyed by a hash of the address); feedback/{uid} (email, rating, comment, first and last time; deleted with
// the account); ideas/{id} (title, details, status, vote count, uid and email of who suggested it, times; on account
// deletion waiting ideas go, approved ones stay without the person) and idea_votes/{ideaId}_{uid}. Clients have no
// direct access: firestore.rules denies everything, and only this function writes.
import { createHash } from 'node:crypto';
import { FieldValue } from 'firebase-admin/firestore';

export const DOWNLOADS_PER_DAY = 10;            // downloads per confirmed account per day (UTC)
export const ANONYMOUS_DOWNLOADS_PER_DAY = 100; // downloads without an account, for the whole site per day (UTC)
export const ROLES = Object.freeze({ USER: 'user', ADMIN: 'admin' });
export const CONTACT_PER_ADDRESS = 5; // contact messages per email address per day (UTC)
export const CONTACT_PER_DAY = 100;   // contact messages for the whole site per day (UTC)
export const TOPICS = Object.freeze({
    problem: 'A problem with the download or install',
    question: 'A question',
    other: 'Something else',
});
export const IDEAS_PER_DAY = 5; // ideas one account can suggest per day (UTC)
/** pending: waiting for the admin (only its author sees it); then open, planned, done or declined ("Not planned"). */
export const IDEA_STATUSES = Object.freeze(['pending', 'open', 'planned', 'done', 'declined']);
const SHOWN = ['open', 'planned', 'done', 'declined'];
const VOTABLE = new Set(['open', 'planned']);
const TITLE_MIN = 5;
const TITLE_MAX = 100;
const DETAILS_MAX = 2000;
const MESSAGE_MIN = 10;
const MESSAGE_MAX = 5000;
const COMMENT_MAX = 2000;
const LIST_MAX = 500; // messages and ratings listed on the admin page (the totals count them all)
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const DAY = 86_400_000;

/** The pages we count, by path. Anything else counts as "other"; /admin is never counted. */
const PAGES = {
    '/': 'home', '/index.html': 'home', '/signin': 'signin', '/download': 'download', '/account': 'account',
    '/license': 'license', '/privacy': 'privacy', '/contact': 'contact', '/feedback': 'feedback', '/ideas': 'ideas',
};
const OWN_HOST = /(^|\.)promptbackups\.com$|^promptbackups(--[a-z0-9-]+)?\.(web\.app|firebaseapp\.com)$|^localhost$|^127\.0\.0\.1$/;
const BOT = /bot|crawl|spider|slurp|headless|lighthouse|preview|monitor|curl|wget|python|java\/|httpclient/i;
const isoDay = date => new Date(date).toISOString().slice(0, 10);

export class HttpError extends Error {
    constructor(status, message, code) {
        super(message);
        this.status = status;
        this.code = code;
    }
}

/**
 * @param deps.auth     firebase-admin Auth
 * @param deps.db       firebase-admin Firestore
 * @param deps.release  { file, version, size, sha256 } of the current setup
 * @param deps.signUrl  (release) => Promise<string>: a short-lived download link
 * @param deps.cloudAccount  (idToken) => Promise<{account, paying}> from PromptBackup Cloud (cloud.js); throws when it
 *                           can't say
 * @param deps.now      () => Date
 * @param deps.log      (message, details) => void, for unexpected errors
 */
export function createApi({ auth, db, release, signUrl, cloudAccount, now = () => new Date(), log = console.error }) {
    const users = db.collection('users');
    const downloads = db.collection('downloads');
    const daily = db.collection('stats_daily');
    const referrers = db.collection('stats_referrers');
    const roles = db.collection('config').doc('roles');
    const messages = db.collection('messages');
    const limits = db.collection('limits');
    const feedback = db.collection('feedback');
    const ideas = db.collection('ideas');
    const ideaVotes = db.collection('idea_votes');
    const invalid = text => new HttpError(400, text, 'bad-request');

    /** Runs Firestore writes in batches (a batch takes at most 500). Each op is (batch) => void. */
    async function inBatches(ops) {
        for (let i = 0; i < ops.length; i += 400) {
            const batch = db.batch();
            for (const op of ops.slice(i, i + 400)) op(batch);
            await batch.commit();
        }
    }

    /** "admin" for a confirmed address on config/roles.admins, otherwise "user". No list means no admins. */
    async function roleOf(user) {
        if (!user?.email_verified || !user.email) return ROLES.USER;
        const admins = (await roles.get()).data()?.admins;
        const listed = Array.isArray(admins)
            && admins.some(e => typeof e === 'string' && e.trim().toLowerCase() === user.email.toLowerCase());
        return listed ? ROLES.ADMIN : ROLES.USER;
    }

    const bearerToken = headers => /^Bearer\s+(\S+)$/i.exec(headers.authorization ?? '')?.[1];

    async function caller(headers) {
        const token = bearerToken(headers);
        if (!token) throw new HttpError(401, 'Sign in first.', 'signed-out');
        try {
            return await auth.verifyIdToken(token, true); // true: also refuse deleted or signed-out-everywhere users
        } catch {
            throw new HttpError(401, 'Your sign-in has expired. Sign in again.', 'signed-out');
        }
    }

    /** The signed-in sender, or null when there is no sign-in or it has expired (the request goes on without it). */
    async function optionalCaller(headers) {
        if (!headers.authorization) return null;
        try {
            return await caller(headers);
        } catch {
            return null;
        }
    }

    const notConfirmed = () => new HttpError(403, 'Confirm your email address first: open the link we emailed you.', 'unverified');

    function requireVerified(user) {
        if (!user.email_verified) throw notConfirmed();
    }

    /**
     * The setup's link, with or without a sign-in. A confirmed account has its own daily limit, and the download is
     * recorded with it. Everyone else (no sign-in, or an address not confirmed yet) shares a daily number for the
     * whole site, and nothing about them is kept. Past that number, and for bots, they're asked to sign in (or to
     * confirm their address). The link is always made first, so a download that can't happen isn't counted.
     */
    async function download(_, __, headers) {
        const user = await optionalCaller(headers);
        return user?.email_verified ? accountDownload(user) : anonymousDownload(user, headers);
    }

    async function anonymousDownload(user, headers) {
        // another site could otherwise use up the day's downloads through its visitors' browsers
        if (!fromOwnPage(headers)) {
            throw new HttpError(403, 'Download PromptBackup from its own page: https://promptbackups.com/download', 'origin');
        }
        const signInFirst = () => (user ? notConfirmed() : new HttpError(429,
            'PromptBackup has been downloaded a lot today, so for now the download needs a free account. Sign in to download it.', 'busy'));
        if (BOT.test(headers['user-agent'] ?? '')) throw signInFirst();
        const url = await signUrl(release);
        const at = now();
        const day = isoDay(at);
        const counts = limits.doc(`downloads_${day}`);
        await db.runTransaction(async tx => {
            if (((await tx.get(counts)).data()?.total ?? 0) >= ANONYMOUS_DOWNLOADS_PER_DAY) throw signInFirst();
            tx.set(counts, { day, total: FieldValue.increment(1) }, { merge: true });
            tx.create(downloads.doc(), { uid: null, file: release.file, version: release.version, createdAt: at });
        });
        await dropOldCounts(day);
        return { url, file: release.file, version: release.version };
    }

    async function accountDownload(user) {
        const url = await signUrl(release);
        const at = now();
        const day = at.toISOString().slice(0, 10); // UTC
        const ref = users.doc(user.uid);
        await db.runTransaction(async tx => {
            const snap = await tx.get(ref);
            const saved = snap.exists ? snap.data() : null;
            const today = saved?.downloadDay === day ? saved.downloadsToday ?? 0 : 0;
            if (today >= DOWNLOADS_PER_DAY) {
                throw new HttpError(429, `You've downloaded PromptBackup ${DOWNLOADS_PER_DAY} times today. Try again tomorrow.`, 'limit');
            }
            tx.set(ref, {
                email: user.email,
                signInMethod: user.firebase?.sign_in_provider ?? null,
                lastDownloadAt: at,
                downloadCount: FieldValue.increment(1),
                downloadDay: day,
                downloadsToday: today + 1,
                ...(saved ? {} : { createdAt: at, wantsUpdates: false }),
            }, { merge: true });
            tx.create(downloads.doc(), { uid: user.uid, file: release.file, version: release.version, createdAt: at });
        });
        return { url, file: release.file, version: release.version };
    }

    async function account(user) {
        const [snap, record] = await Promise.all([users.doc(user.uid).get(), auth.getUser(user.uid)]);
        const saved = snap.exists ? snap.data() : {};
        return {
            email: user.email,
            emailVerified: Boolean(user.email_verified),
            signInMethod: user.firebase?.sign_in_provider ?? null,
            createdAt: new Date(record.metadata.creationTime).toISOString(),
            downloadCount: saved.downloadCount ?? 0,
            wantsUpdates: Boolean(saved.wantsUpdates),
            role: await roleOf(user),
        };
    }

    async function setUpdates(user, body) {
        requireVerified(user);
        if (typeof body?.wantsUpdates !== 'boolean') {
            throw new HttpError(400, 'wantsUpdates must be true or false.', 'bad-request');
        }
        // updatesChangedAt is the record of when they said yes (or no) to update emails
        await users.doc(user.uid).set({ email: user.email, wantsUpdates: body.wantsUpdates, updatesChangedAt: now() }, { merge: true });
        return { wantsUpdates: body.wantsUpdates };
    }

    /** Firestore Timestamp or Date → ISO text. */
    const isoTime = value => (typeof value?.toDate === 'function' ? value.toDate() : new Date(value)).toISOString();
    const ratingOf = d => ({ rating: d.rating, comment: d.comment, createdAt: isoTime(d.createdAt), updatedAt: isoTime(d.updatedAt) });

    async function getFeedback(user) {
        const snap = await feedback.doc(user.uid).get();
        return { feedback: snap.exists ? ratingOf(snap.data()) : null };
    }

    /** One rating per account: sending again replaces it (and keeps when it was first given). */
    async function putFeedback(user, body) {
        requireVerified(user);
        const rating = body?.rating;
        if (!Number.isInteger(rating) || rating < 1 || rating > 5) {
            throw new HttpError(400, 'Choose a rating from 1 to 5 stars.', 'bad-request');
        }
        const comment = body.comment ?? '';
        if (typeof comment !== 'string') throw new HttpError(400, 'The comment must be text.', 'bad-request');
        if (comment.length > COMMENT_MAX) {
            throw new HttpError(400, `Your comment is too long: keep it under ${COMMENT_MAX.toLocaleString('en')} characters.`, 'bad-request');
        }
        const at = now();
        const ref = feedback.doc(user.uid);
        const row = await db.runTransaction(async tx => {
            const snap = await tx.get(ref);
            const saved = {
                email: user.email, rating, comment: comment.trim() ? comment : '',
                createdAt: snap.exists ? snap.data().createdAt : at, updatedAt: at,
            };
            tx.set(ref, saved);
            return saved;
        });
        return { feedback: ratingOf(row) };
    }

    /** Their votes go (and come off the counts), their waiting ideas go, their approved ideas stay without them. */
    async function forgetIdeas(uid) {
        const [votesSnap, ideasSnap] = await Promise.all([ideaVotes.where('uid', '==', uid).get(), ideas.where('uid', '==', uid).get()]);
        const waiting = new Set(ideasSnap.docs.filter(d => d.data().status === 'pending').map(d => d.id));
        const votedFor = [...new Set(votesSnap.docs.map(d => d.data().ideaId))];
        const live = new Set((votedFor.length ? await db.getAll(...votedFor.map(id => ideas.doc(id))) : [])
            .filter(snap => snap.exists).map(snap => snap.id));
        const othersOnWaiting = (await Promise.all([...waiting].map(id => ideaVotes.where('ideaId', '==', id).get())))
            .flatMap(snap => snap.docs);

        const changes = new Map(); // idea id -> fields, so that each idea gets one update
        for (const d of ideasSnap.docs) if (!waiting.has(d.id)) changes.set(d.id, { uid: null, email: null });
        for (const v of votesSnap.docs) {
            const id = v.data().ideaId;
            if (live.has(id) && !waiting.has(id)) changes.set(id, { ...changes.get(id), votes: FieldValue.increment(-1) });
        }
        const removed = new Map([...votesSnap.docs, ...othersOnWaiting].map(d => [d.ref.path, d.ref]));
        await inBatches([
            ...[...removed.values()].map(ref => batch => batch.delete(ref)),
            ...[...waiting].map(id => batch => batch.delete(ideas.doc(id))),
            ...[...changes].map(([id, fields]) => batch => batch.update(ideas.doc(id), fields)),
        ]);
    }

    /**
     * What PromptBackup Cloud says about the caller. It uses the same sign-in, so without an answer the sign-in is not
     * deleted (docs/adr/0012-website-account-deletion.md). `otherwise` says what that left deleted.
     */
    async function inCloud(headers, otherwise = 'nothing was deleted. Try again in a minute, or contact us.',
        code = 'cloud-unknown') {
        try {
            return await cloudAccount(bearerToken(headers));
        } catch (e) {
            log('api: could not ask PromptBackup Cloud', { message: e?.message });
            throw new HttpError(503,
                `We couldn't check whether a PromptBackup Cloud account uses your sign-in, so ${otherwise}`, code);
        }
    }

    /** Asked by the account page, so that the person is told what will happen before they confirm. */
    async function deletion(_, __, headers) {
        const { account, paying } = await inCloud(headers);
        return { cloud: account !== false, paying: paying === true };
    }

    /**
     * Deletes what this site keeps about them, and the sign-in too unless a cloud account uses it: without it they could
     * never open that account again, or cancel what they pay for. ?keepSignIn=true says the page told them it stays;
     * when the cloud says otherwise, either way round, nothing is deleted and the page asks again. Only a plain "no
     * account" lets the sign-in go.
     */
    async function deleteAccount(user, _, headers, query) {
        const keepSignIn = query?.keepSignIn === 'true';
        const inUse = (await inCloud(headers)).account !== false;
        if (inUse && !keepSignIn) {
            throw new HttpError(409, 'You also have a PromptBackup Cloud account, which uses this sign-in, so nothing '
                + 'was deleted. Reload this page and choose Delete my account again to see what that removes.',
            'cloud-account');
        }
        if (!inUse && keepSignIn) {
            throw new HttpError(409, 'We found no PromptBackup Cloud account using your sign-in, so nothing was deleted. '
                + 'Reload this page and choose Delete my account again to see what that removes.', 'no-cloud-account');
        }
        const theirs = await downloads.where('uid', '==', user.uid).get();
        await inBatches(theirs.docs.map(doc => batch => batch.update(doc.ref, { uid: null })));
        await forgetIdeas(user.uid);
        await feedback.doc(user.uid).delete();
        await users.doc(user.uid).delete();
        if (keepSignIn) return { deleted: true, signInKept: true };
        // asked once more, so that hardly any time lies between the answer and the sign-in going
        const since = await inCloud(headers, 'it was kept. The rest of your website account is deleted: choose Delete '
            + 'my account again in a minute to remove the sign-in, or contact us.', 'sign-in-kept');
        if (since.account !== false) return { deleted: true, signInKept: true };
        await auth.deleteUser(user.uid);
        return { deleted: true, signInKept: false };
    }

    /** Whether a POST came from one of our pages: browsers send Origin with every POST, and pages can't change it. */
    function fromOwnPage(headers) {
        try {
            return OWN_HOST.test(new URL(String(headers.origin ?? '')).hostname.toLowerCase());
        } catch {
            return false; // no Origin header: not a browser page
        }
    }

    /**
     * A message for the site admin, from anyone. Bots and the form's hidden field (people never see it, so only bots
     * fill it in) get the same answer as people, and nothing is kept. Limits per address and for the whole site stop
     * floods; no IP address is involved.
     */
    async function contact(_, body, headers) {
        if (!fromOwnPage(headers)) {
            throw new HttpError(403, 'Send your message from the contact page on promptbackups.com.', 'origin');
        }
        const sent = { sent: true };
        if (BOT.test(headers['user-agent'] ?? '') || body?.website) return sent;
        const bad = text => new HttpError(400, text, 'bad-request');
        const email = typeof body?.email === 'string' ? body.email.trim() : '';
        if (!email) throw bad('Enter your email address, so we can reply.');
        if (email.length > 254 || !EMAIL.test(email)) throw bad('Enter a whole email address, like name@example.com.');
        if (typeof body.topic !== 'string' || !Object.hasOwn(TOPICS, body.topic)) throw bad('Choose what your message is about.');
        const text = typeof body.message === 'string' ? body.message : '';
        const length = text.trim().length;
        if (!length) throw bad('Write your message.');
        if (length < MESSAGE_MIN) throw bad(`Write a little more: at least ${MESSAGE_MIN} characters.`);
        if (text.length > MESSAGE_MAX) {
            throw bad(`Your message is too long: keep it under ${MESSAGE_MAX.toLocaleString('en')} characters.`);
        }

        const user = await optionalCaller(headers);
        const at = now();
        const day = isoDay(at);
        const address = createHash('sha256').update(email.toLowerCase()).digest('hex').slice(0, 16);
        const counts = limits.doc(`contact_${day}`);
        await db.runTransaction(async tx => {
            const today = (await tx.get(counts)).data() ?? {};
            if ((today.total ?? 0) >= CONTACT_PER_DAY) {
                throw new HttpError(429, 'The contact form has had too many messages today. Try again tomorrow.', 'limit');
            }
            if ((today.perAddress?.[address] ?? 0) >= CONTACT_PER_ADDRESS) {
                throw new HttpError(429, `You've sent ${CONTACT_PER_ADDRESS} messages today, and we'll answer them. `
                    + 'To write again, try tomorrow.', 'limit');
            }
            tx.set(counts, { day, total: FieldValue.increment(1), perAddress: { [address]: FieldValue.increment(1) } }, { merge: true });
            tx.create(messages.doc(), { email, topic: body.topic, message: text, uid: user?.uid ?? null, createdAt: at, done: false });
        });
        await dropOldCounts(day);
        return sent;
    }

    /**
     * Earlier days' counts in limits/ aren't needed any more, and the contact ones hold hashed addresses: drop them.
     * The request has done its work by then, so a failure here is only logged.
     */
    async function dropOldCounts(day) {
        try {
            const old = await limits.where('day', '<', day).limit(50).get();
            await Promise.all(old.docs.map(d => d.ref.delete()));
        } catch (e) {
            log('api: could not remove old counts', { message: e?.message });
        }
    }

    /** A page view: which page, the day, and the referring site's host name. Nothing about the visitor. */
    async function hit(_, body, headers) {
        if (BOT.test(headers['user-agent'] ?? '')) return null;
        // only our own pages report views: another site can't fill the stats
        if (!fromOwnPage(headers)) return null;
        const path = typeof body?.p === 'string' ? body.p.slice(0, 200).replace(/(.)\/+$/, '$1') : '';
        if (!path.startsWith('/') || path.startsWith('/admin') || path.startsWith('/api')) return null;
        const page = PAGES[path] ?? 'other';
        let host = null;
        try {
            host = new URL(String(body?.r ?? '')).hostname.toLowerCase().replace(/^www\./, '');
        } catch { /* no referrer, or not a URL */ }
        if (host && (!/^[a-z0-9.-]{1,80}$/.test(host) || OWN_HOST.test(host))) host = null;

        const day = isoDay(now());
        const writes = [daily.doc(day).set({ day, total: FieldValue.increment(1), views: { [page]: FieldValue.increment(1) } }, { merge: true })];
        if (host) writes.push(referrers.doc(`${day}_${host}`).set({ day, host, views: FieldValue.increment(1) }, { merge: true }));
        await Promise.all(writes);
        return null;
    }

    async function allAccounts() {
        const all = [];
        let pageToken;
        do {
            const page = await auth.listUsers(1000, pageToken);
            all.push(...page.users);
            pageToken = page.pageToken;
        } while (pageToken);
        return all;
    }

    const methodOf = record => {
        const ids = record.providerData.map(p => p.providerId);
        return ids.includes('google.com') ? 'google.com' : ids[0] ?? 'password';
    };
    const top = (map, key, value, limit) => [...map].map(([k, v]) => ({ [key]: k, [value]: v }))
        .sort((a, b) => b[value] - a[value] || String(a[key]).localeCompare(String(b[key]))).slice(0, limit);
    const bump = (map, key, by = 1) => map.set(key, (map.get(key) ?? 0) + by);

    async function adminStats(_, __, ___, query) {
        const days = [7, 30, 90].includes(Number(query?.days)) ? Number(query.days) : 30;
        const today = Date.parse(isoDay(now()));
        const dayKeys = Array.from({ length: days }, (_, i) => isoDay(today - (days - 1 - i) * DAY));
        const from = dayKeys[0];
        const start = new Date(Date.parse(from));

        const [dailySnap, refSnap, dlSnap, dlAll, downloadersAll, wantUpdates, accounts] = await Promise.all([
            daily.where('day', '>=', from).get(),
            referrers.where('day', '>=', from).get(),
            downloads.where('createdAt', '>=', start).get(),
            downloads.count().get(),
            users.where('downloadCount', '>', 0).count().get(),
            users.where('wantsUpdates', '==', true).count().get(),
            allAccounts(),
        ]);

        const views = new Map(), pages = new Map(), sites = new Map(), dls = new Map(), versions = new Map(), signups = new Map();
        for (const doc of dailySnap.docs) {
            const d = doc.data();
            views.set(d.day, d.total ?? 0);
            for (const [page, n] of Object.entries(d.views ?? {})) bump(pages, page, n);
        }
        for (const doc of refSnap.docs) bump(sites, doc.data().host, doc.data().views ?? 0);
        const downloaders = new Set();
        let withoutAccount = 0; // downloaded without an account, or by an account deleted since
        for (const doc of dlSnap.docs) {
            const d = doc.data();
            bump(dls, isoDay(d.createdAt.toDate()));
            bump(versions, d.version);
            if (d.uid) downloaders.add(d.uid);
            else withoutAccount++;
        }
        const methods = new Map();
        let verified = 0;
        for (const a of accounts) {
            bump(methods, methodOf(a));
            if (a.emailVerified) verified++;
            const created = isoDay(a.metadata.creationTime);
            if (created >= from && created <= dayKeys.at(-1)) bump(signups, created); // the period's days only
        }
        const sum = map => [...map.values()].reduce((a, b) => a + b, 0);

        return {
            days,
            from,
            to: dayKeys.at(-1),
            totals: {
                pageViews: sum(views),
                newAccounts: sum(signups),
                downloads: dlSnap.size,
                downloaders: downloaders.size,
                withoutAccount,
                accounts: accounts.length,
                verifiedAccounts: verified,
                downloadsAllTime: dlAll.data().count,
                downloadersAllTime: downloadersAll.data().count,
                wantUpdates: wantUpdates.data().count,
            },
            signInMethods: top(methods, 'method', 'accounts', 10),
            series: dayKeys.map(day => ({ day, views: views.get(day) ?? 0, signups: signups.get(day) ?? 0, downloads: dls.get(day) ?? 0 })),
            funnel: [
                { step: 'Visited the home page', value: pages.get('home') ?? 0 },
                { step: 'Opened the download page', value: pages.get('download') ?? 0 },
                { step: 'Downloaded', value: dlSnap.size },
            ],
            pages: top(pages, 'page', 'views', 20),
            referrers: top(sites, 'host', 'views', 15),
            versions: top(versions, 'version', 'downloads', 20),
        };
    }

    async function adminUsers() {
        const [accounts, docs] = await Promise.all([allAccounts(), users.get()]);
        const saved = new Map(docs.docs.map(d => [d.id, d.data()]));
        const iso = value => (value ? new Date(value).toISOString() : null);
        return {
            users: accounts.map(a => {
                const d = saved.get(a.uid) ?? {};
                return {
                    email: a.email ?? null,
                    signInMethod: methodOf(a),
                    emailVerified: Boolean(a.emailVerified),
                    createdAt: iso(a.metadata.creationTime),
                    lastSignInAt: iso(a.metadata.lastSignInTime),
                    downloadCount: d.downloadCount ?? 0,
                    lastDownloadAt: d.lastDownloadAt ? d.lastDownloadAt.toDate().toISOString() : null,
                    wantsUpdates: Boolean(d.wantsUpdates),
                };
            }).sort((x, y) => String(y.createdAt).localeCompare(String(x.createdAt))),
        };
    }

    async function adminMessages() {
        const snap = await messages.orderBy('createdAt', 'desc').limit(LIST_MAX).get();
        return {
            messages: snap.docs.map(d => {
                const m = d.data();
                return {
                    id: d.id, email: m.email, topic: m.topic, message: m.message, signedIn: Boolean(m.uid),
                    createdAt: isoTime(m.createdAt), done: Boolean(m.done),
                };
            }),
        };
    }

    function messageId(value, noun = 'message') {
        if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(value)) {
            throw invalid(`Which ${noun}? The request has no ${noun} id.`);
        }
        return value;
    }

    const gone = noun => new HttpError(404, `That ${noun} is no longer there. Refresh the page.`, 'gone');

    /** Runs a write that needs the document to exist; one already deleted (say, in another tab) is a 404. */
    async function onMessage(write, noun = 'message') {
        try {
            await write;
        } catch (e) {
            if (e?.code === 5 || /NOT_FOUND|no document to update/i.test(String(e?.message))) throw gone(noun);
            throw e;
        }
    }

    async function setMessageDone(_, body) {
        const id = messageId(body?.id);
        if (typeof body.done !== 'boolean') throw new HttpError(400, 'done must be true or false.', 'bad-request');
        await onMessage(messages.doc(id).update({ done: body.done }));
        return { id, done: body.done };
    }

    async function deleteMessage(_, __, ___, query) {
        const id = messageId(query?.id);
        await onMessage(messages.doc(id).delete({ exists: true }));
        return { deleted: true };
    }

    async function adminFeedback() {
        const all = (await feedback.orderBy('updatedAt', 'desc').get()).docs;
        const listed = all.slice(0, LIST_MAX);
        const owners = listed.length ? await db.getAll(...listed.map(d => users.doc(d.id))) : [];
        const downloaded = new Set(owners.filter(o => o.exists && (o.data().downloadCount ?? 0) > 0).map(o => o.id));
        const ratings = all.map(d => d.data().rating);
        const sum = ratings.reduce((a, b) => a + b, 0);
        return {
            count: ratings.length,
            average: ratings.length ? Math.round((sum / ratings.length) * 10) / 10 : null,
            stars: [5, 4, 3, 2, 1].map(stars => ({ stars, count: ratings.filter(r => r === stars).length })),
            feedback: listed.map(d => {
                const f = d.data();
                return {
                    email: f.email ?? null, rating: f.rating, comment: f.comment ?? '', createdAt: isoTime(f.createdAt),
                    updatedAt: isoTime(f.updatedAt), downloaded: downloaded.has(d.id),
                };
            }),
        };
    }

    function ideaTitle(value) {
        const title = typeof value === 'string' ? value.trim() : '';
        if (!title) throw invalid('Give your idea a short title.');
        if (title.length < TITLE_MIN) throw invalid(`Make the title a little longer: at least ${TITLE_MIN} characters.`);
        if (title.length > TITLE_MAX) throw invalid(`Keep the title under ${TITLE_MAX} characters.`);
        return title;
    }

    function ideaDetails(value = '') {
        if (typeof value !== 'string') throw invalid('The details must be text.');
        if (value.length > DETAILS_MAX) throw invalid(`Keep the details under ${DETAILS_MAX.toLocaleString('en')} characters.`);
        return value.trim() ? value : '';
    }

    /** What the board shows of an idea: never who suggested it. */
    const boardIdea = (id, d, uid, voted) => ({
        id, title: d.title, details: d.details, status: d.status, votes: d.votes ?? 0, voted: voted.has(id),
        mine: Boolean(uid) && d.uid === uid, createdAt: isoTime(d.createdAt),
    });
    const adminIdea = (id, d) => ({
        id, title: d.title, details: d.details, status: d.status, votes: d.votes ?? 0, email: d.email ?? null,
        createdAt: isoTime(d.createdAt), updatedAt: isoTime(d.updatedAt),
    });

    /** Anyone: the approved ideas, most votes first. Signed in: also their own waiting ideas, and which they voted for. */
    async function listIdeas(_, __, headers) {
        const user = await optionalCaller(headers);
        const [shown, own, votes] = await Promise.all([
            ideas.where('status', 'in', SHOWN).limit(LIST_MAX).get(),
            user ? ideas.where('uid', '==', user.uid).get() : null,
            user ? ideaVotes.where('uid', '==', user.uid).get() : null,
        ]);
        const all = new Map(shown.docs.map(d => [d.id, d.data()]));
        for (const d of own?.docs ?? []) if (d.data().status === 'pending') all.set(d.id, d.data());
        const voted = new Set(votes?.docs.map(d => d.data().ideaId) ?? []);
        return {
            ideas: [...all].map(([id, d]) => boardIdea(id, d, user?.uid, voted))
                .sort((a, b) => b.votes - a.votes || b.createdAt.localeCompare(a.createdAt)),
        };
    }

    /** A new idea, with its author's vote. It waits for the admin's approval; the admin's own go up at once. */
    async function suggestIdea(user, body) {
        requireVerified(user);
        const title = ideaTitle(body?.title);
        const details = ideaDetails(body?.details);
        const at = now();
        const day = isoDay(at);
        const status = (await roleOf(user)) === ROLES.ADMIN ? 'open' : 'pending';
        const ref = ideas.doc();
        const row = { title, details, status, votes: 1, uid: user.uid, email: user.email, createdAt: at, updatedAt: at };
        const account = users.doc(user.uid);
        await db.runTransaction(async tx => {
            const saved = (await tx.get(account)).data();
            const today = saved?.ideaDay === day ? saved.ideasToday ?? 0 : 0;
            if (today >= IDEAS_PER_DAY) {
                throw new HttpError(429, `You've suggested ${IDEAS_PER_DAY} ideas today, thank you! To add more, come back tomorrow.`, 'limit');
            }
            tx.set(account, { email: user.email, ideaDay: day, ideasToday: today + 1 }, { merge: true });
            tx.create(ref, row);
            tx.create(ideaVotes.doc(`${ref.id}_${user.uid}`), { ideaId: ref.id, uid: user.uid, createdAt: at });
        });
        return { idea: boardIdea(ref.id, row, user.uid, new Set([ref.id])) };
    }

    /** Votes for an idea (vote: true) or takes the vote back (false); sending the same twice changes nothing. */
    async function voteIdea(user, body) {
        requireVerified(user);
        const id = messageId(body?.id, 'idea');
        if (typeof body.vote !== 'boolean') throw invalid('vote must be true or false.');
        const ref = ideas.doc(id);
        const mine = ideaVotes.doc(`${id}_${user.uid}`);
        return db.runTransaction(async tx => {
            const [snap, voted] = await Promise.all([tx.get(ref), tx.get(mine)]);
            if (!snap.exists || snap.data().status === 'pending') throw gone('idea');
            if (!VOTABLE.has(snap.data().status)) throw new HttpError(409, 'Voting has closed for this idea.', 'closed');
            let votes = snap.data().votes ?? 0;
            if (body.vote !== voted.exists) {
                if (body.vote) tx.create(mine, { ideaId: id, uid: user.uid, createdAt: now() });
                else tx.delete(mine);
                votes += body.vote ? 1 : -1;
                tx.update(ref, { votes: FieldValue.increment(body.vote ? 1 : -1) });
            }
            return { id, votes, voted: body.vote };
        });
    }

    async function adminIdeas() {
        const snap = await ideas.orderBy('createdAt', 'desc').limit(LIST_MAX).get();
        return { ideas: snap.docs.map(d => adminIdea(d.id, d.data())) };
    }

    async function setIdea(_, body) {
        const id = messageId(body?.id, 'idea');
        const change = {};
        if (body.status !== undefined) {
            if (!IDEA_STATUSES.includes(body.status)) throw invalid(`The status must be one of: ${IDEA_STATUSES.join(', ')}.`);
            change.status = body.status;
        }
        if (body.title !== undefined) change.title = ideaTitle(body.title);
        if (body.details !== undefined) change.details = ideaDetails(body.details);
        if (!Object.keys(change).length) throw invalid('Nothing to change: send a status, a title or details.');
        change.updatedAt = now();
        const ref = ideas.doc(id);
        await onMessage(ref.update(change), 'idea');
        return { idea: adminIdea(id, (await ref.get()).data()) };
    }

    async function deleteIdea(_, __, ___, query) {
        const id = messageId(query?.id, 'idea');
        await onMessage(ideas.doc(id).delete({ exists: true }), 'idea');
        const votes = await ideaVotes.where('ideaId', '==', id).get();
        await inBatches(votes.docs.map(d => batch => batch.delete(d.ref)));
        return { deleted: true };
    }

    // the role each route needs: none (anyone, no sign-in), user (any signed-in account) or admin
    const routes = {
        'POST /hit': { role: null, run: hit },
        'POST /contact': { role: null, run: contact },
        'POST /download': { role: null, run: download },
        'GET /me': { role: ROLES.USER, run: async user => ({ email: user.email ?? null, role: await roleOf(user) }) },
        'GET /account': { role: ROLES.USER, run: account },
        'PUT /account': { role: ROLES.USER, run: setUpdates },
        'GET /account/deletion': { role: ROLES.USER, run: deletion },
        'DELETE /account': { role: ROLES.USER, run: deleteAccount },
        'GET /feedback': { role: ROLES.USER, run: getFeedback },
        'PUT /feedback': { role: ROLES.USER, run: putFeedback },
        'GET /admin/stats': { role: ROLES.ADMIN, run: adminStats },
        'GET /admin/users': { role: ROLES.ADMIN, run: adminUsers },
        'GET /admin/messages': { role: ROLES.ADMIN, run: adminMessages },
        'PUT /admin/messages': { role: ROLES.ADMIN, run: setMessageDone },
        'DELETE /admin/messages': { role: ROLES.ADMIN, run: deleteMessage },
        'GET /admin/feedback': { role: ROLES.ADMIN, run: adminFeedback },
        'GET /ideas': { role: null, run: listIdeas },
        'POST /ideas': { role: ROLES.USER, run: suggestIdea },
        'PUT /ideas/vote': { role: ROLES.USER, run: voteIdea },
        'GET /admin/ideas': { role: ROLES.ADMIN, run: adminIdeas },
        'PUT /admin/ideas': { role: ROLES.ADMIN, run: setIdea },
        'DELETE /admin/ideas': { role: ROLES.ADMIN, run: deleteIdea },
    };

    /** @returns {Promise<{status: number, body: object|null}>} (204 with a null body for page views) */
    return async function handle({ method, path, headers = {}, body, query = {} }) {
        const route = path.replace(/^\/api(?=\/)/, '').replace(/\/+$/, '');
        const handler = routes[`${method} ${route}`];
        try {
            if (!handler) {
                const known = Object.keys(routes).some(r => r.endsWith(` ${route}`));
                throw known ? new HttpError(405, 'Method not allowed.', 'method') : new HttpError(404, 'Not found.', 'not-found');
            }
            const user = handler.role ? await caller(headers) : null;
            if (handler.role === ROLES.ADMIN && (await roleOf(user)) !== ROLES.ADMIN) {
                throw new HttpError(403, 'This page is for the site admin.', 'not-admin');
            }
            const result = await handler.run(user, body, headers, query);
            return result === null ? { status: 204, body: null } : { status: 200, body: result };
        } catch (e) {
            if (e instanceof HttpError) return { status: e.status, body: { error: e.message, code: e.code } };
            log('api: unexpected error', { route, message: e?.message, stack: e?.stack });
            return { status: 500, body: { error: 'Something went wrong on our side. Try again in a minute.', code: 'server' } };
        }
    };
}
