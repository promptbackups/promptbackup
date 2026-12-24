// Tests for functions/api.js against the Firebase Auth and Firestore emulators (npm test starts them).
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { after, before, beforeEach, describe, test } from 'node:test';

const require = createRequire(new URL('../functions/package.json', import.meta.url));
const { initializeApp } = require('firebase-admin/app');
const { getAuth } = require('firebase-admin/auth');
const { getFirestore } = require('firebase-admin/firestore');
const {
    createApi, ANONYMOUS_DOWNLOADS_PER_DAY, CONTACT_PER_ADDRESS, CONTACT_PER_DAY, DOWNLOADS_PER_DAY, IDEAS_PER_DAY,
} = await import('../functions/api.js');

const PROJECT = 'demo-promptbackups';
const AUTH_HOST = process.env.FIREBASE_AUTH_EMULATOR_HOST;
const FIRESTORE_HOST = process.env.FIRESTORE_EMULATOR_HOST;
if (!AUTH_HOST || !FIRESTORE_HOST) throw new Error('Run with the emulators: npm test');

const app = initializeApp({ projectId: PROJECT }, 'api-tests');
const auth = getAuth(app);
const db = getFirestore(app);
const release = { file: 'PromptBackup-Setup-9.9.9.exe', version: '9.9.9', size: 1000, sha256: 'AB' };

let clock = new Date('2026-11-25T10:00:00Z');
const signed = [];
const errors = [];
const ADMIN = 'boss@example.com';
/**
 * What PromptBackup Cloud answers about the caller; an Error stands for no answer, a function gives the answer to each
 * question in turn. Asked with the caller's token.
 */
const NO_CLOUD = { account: false, paying: false };
const IN_CLOUD = { account: true, paying: false };
let cloud = NO_CLOUD;
const askedWith = [];
const handle = createApi({
    auth, db, release,
    cloudAccount: async idToken => {
        askedWith.push(idToken);
        const answer = typeof cloud === 'function' ? await cloud() : cloud;
        if (answer instanceof Error) throw answer;
        return answer;
    },
    signUrl: async r => { signed.push(r.file); return `https://storage.example/${r.file}?sig=1`; },
    now: () => clock,
    log: (...a) => errors.push(a),
});

async function emulator(path, body) {
    const res = await fetch(`http://${AUTH_HOST}/identitytoolkit.googleapis.com/v1/${path}?key=demo`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
    });
    const json = await res.json();
    if (!res.ok) throw new Error(JSON.stringify(json));
    return json;
}

/** An email-and-password user and their ID token. */
async function passwordUser(email, { verified = true } = {}) {
    await auth.createUser({ email, password: 'correct-horse-battery', emailVerified: verified });
    const { idToken, localId } = await emulator('accounts:signInWithPassword', { email, password: 'correct-horse-battery', returnSecureToken: true });
    return { uid: localId, token: idToken };
}

/** A Google user (the emulator accepts an unsigned id_token). */
async function googleUser(email) {
    const claims = JSON.stringify({ sub: `g-${email}`, email, email_verified: true, name: 'Test Person' });
    const { idToken, localId } = await emulator('accounts:signInWithIdp', {
        postBody: `id_token=${encodeURIComponent(claims)}&providerId=google.com`,
        requestUri: 'http://localhost', returnSecureToken: true, returnIdpCredential: true,
    });
    return { uid: localId, token: idToken };
}

const call = (method, path, token, body, query) =>
    handle({ method, path, headers: token ? { authorization: `Bearer ${token}` } : {}, body, query });
const CHROME = 'Mozilla/5.0 (Windows NT 10.0) Chrome/159';
/** The download page's POST: from our own page in a browser, signed in when there is a token. */
const getSetup = (token, { origin = 'https://promptbackups.com', ua = CHROME } = {}) => handle({
    method: 'POST', path: '/api/download',
    headers: { 'user-agent': ua, ...(origin ? { origin } : {}), ...(token ? { authorization: `Bearer ${token}` } : {}) },
});
const downloadRows = async () => (await db.collection('downloads').get()).docs.map(d => d.data());
const limitIds = async () => (await db.collection('limits').get()).docs.map(d => d.id);
const LINK = { url: 'https://storage.example/PromptBackup-Setup-9.9.9.exe?sig=1', file: release.file, version: '9.9.9' };
/** The admin role comes from Firestore: config/roles.admins (wiped between tests, like everything else). */
const makeAdmins = (...admins) => db.collection('config').doc('roles').set({ admins });
const view = (p, r = '', ua = 'Mozilla/5.0 (Windows NT 10.0) Chrome/159', origin = 'https://promptbackups.com') =>
    handle({ method: 'POST', path: '/api/hit', headers: { 'user-agent': ua, ...(origin ? { origin } : {}) }, body: { p, r } });

async function wipe() {
    await fetch(`http://${AUTH_HOST}/emulator/v1/projects/${PROJECT}/accounts`, { method: 'DELETE' });
    await fetch(`http://${FIRESTORE_HOST}/emulator/v1/projects/${PROJECT}/databases/(default)/documents`, { method: 'DELETE' });
}

before(wipe);
beforeEach(async () => {
    await wipe();
    signed.length = 0;
    errors.length = 0;
    askedWith.length = 0;
    cloud = NO_CLOUD;
    clock = new Date('2026-11-25T10:00:00Z');
});
after(wipe);

describe('POST /api/download', () => {
    test('gives the link without a sign-in, and keeps nothing about the person', async () => {
        const out = await getSetup();
        assert.deepEqual(out, { status: 200, body: LINK });
        const [row, ...rest] = await downloadRows();
        assert.equal(rest.length, 0);
        assert.deepEqual(Object.keys(row).sort(), ['createdAt', 'file', 'uid', 'version']);
        assert.equal(row.uid, null);
        assert.equal(row.file, release.file);
        assert.equal(row.version, '9.9.9');
        assert.equal(row.createdAt.toDate().toISOString(), clock.toISOString());
        assert.equal((await db.collection('users').get()).size, 0);
        assert.deepEqual((await db.collection('limits').doc('downloads_2026-11-25').get()).data(), { day: '2026-11-25', total: 1 });
    });

    test('treats a token that does not verify like no sign-in', async () => {
        assert.deepEqual(await getSetup('not-a-token'), { status: 200, body: LINK });
        assert.deepEqual((await downloadRows()).map(r => r.uid), [null]);
    });

    test('lets an address that is not confirmed yet download, without its account', async () => {
        const { uid, token } = await passwordUser('new@example.com', { verified: false });
        assert.deepEqual(await getSetup(token), { status: 200, body: LINK });
        assert.deepEqual((await downloadRows()).map(r => r.uid), [null]);
        assert.equal((await db.collection('users').doc(uid).get()).exists, false);
    });

    test(`allows ${ANONYMOUS_DOWNLOADS_PER_DAY} a day without an account, then asks people to sign in`, async () => {
        await db.collection('limits').doc('downloads_2026-11-25').set({ day: '2026-11-25', total: ANONYMOUS_DOWNLOADS_PER_DAY - 1 });
        assert.equal((await getSetup()).status, 200);
        const busy = await getSetup();
        assert.equal(busy.status, 429);
        assert.equal(busy.body.code, 'busy');
        assert.match(busy.body.error, /sign in/i);
        assert.equal((await downloadRows()).length, 1);

        clock = new Date('2026-11-26T00:00:01Z');
        assert.equal((await getSetup()).status, 200);
        assert.deepEqual(await limitIds(), ['downloads_2026-11-26']); // the earlier day's count is gone
    });

    test('once those run out, a confirmed account still downloads and an unconfirmed one is asked to confirm', async () => {
        await db.collection('limits').doc('downloads_2026-11-25').set({ day: '2026-11-25', total: ANONYMOUS_DOWNLOADS_PER_DAY });
        const member = await passwordUser('member@example.com');
        assert.deepEqual(await getSetup(member.token), { status: 200, body: LINK });
        const late = await passwordUser('late@example.com', { verified: false });
        const out = await getSetup(late.token);
        assert.equal(out.status, 403);
        assert.equal(out.body.code, 'unverified');
        assert.deepEqual((await downloadRows()).map(r => r.uid), [member.uid]);
    });

    test('downloads by confirmed accounts are not counted with the ones without an account', async () => {
        const member = await passwordUser('member@example.com');
        await getSetup(member.token);
        assert.deepEqual(await limitIds(), []);
        await getSetup();
        assert.equal((await db.collection('limits').doc('downloads_2026-11-25').get()).data().total, 1);
    });

    test('bots and other websites get no download without an account', async () => {
        const bot = await getSetup(undefined, { ua: 'Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)' });
        assert.equal(bot.status, 429);
        assert.equal(bot.body.code, 'busy');
        for (const origin of [null, 'https://evil.example', 'not a url']) {
            const out = await getSetup(undefined, { origin });
            assert.equal(out.status, 403, String(origin));
            assert.equal(out.body.code, 'origin');
        }
        assert.deepEqual(signed, []);
        assert.deepEqual(await downloadRows(), []);
        assert.deepEqual(await limitIds(), []);
    });

    test('gives a confirmed user the link and records the download', async () => {
        const { uid, token } = await passwordUser('Person@Example.com');
        const out = await call('POST', '/api/download', token);
        assert.equal(out.status, 200);
        assert.deepEqual(out.body, { url: 'https://storage.example/PromptBackup-Setup-9.9.9.exe?sig=1', file: release.file, version: '9.9.9' });

        const user = (await db.collection('users').doc(uid).get()).data();
        assert.equal(user.email, 'person@example.com');
        assert.equal(user.signInMethod, 'password');
        assert.equal(user.downloadCount, 1);
        assert.equal(user.wantsUpdates, false);
        assert.equal(user.createdAt.toDate().toISOString(), clock.toISOString());

        const rows = (await db.collection('downloads').get()).docs.map(d => d.data());
        assert.equal(rows.length, 1);
        assert.equal(rows[0].uid, uid);
        assert.equal(rows[0].version, '9.9.9');
        assert.equal(rows[0].file, release.file);
    });

    test('works for a Google account and for the path without /api', async () => {
        const { uid, token } = await googleUser('g@example.com');
        const out = await call('POST', '/download', token);
        assert.equal(out.status, 200);
        assert.equal((await db.collection('users').doc(uid).get()).data().signInMethod, 'google.com');
    });

    test(`allows ${DOWNLOADS_PER_DAY} downloads a day, then refuses until the next day`, async () => {
        const { uid, token } = await passwordUser('busy@example.com');
        for (let i = 0; i < DOWNLOADS_PER_DAY; i++) assert.equal((await call('POST', '/api/download', token)).status, 200);
        const refused = await call('POST', '/api/download', token);
        assert.equal(refused.status, 429);
        assert.equal(refused.body.code, 'limit');
        assert.equal((await db.collection('downloads').get()).size, DOWNLOADS_PER_DAY);

        clock = new Date('2026-11-26T00:00:01Z');
        assert.equal((await call('POST', '/api/download', token)).status, 200);
        const user = (await db.collection('users').doc(uid).get()).data();
        assert.equal(user.downloadCount, DOWNLOADS_PER_DAY + 1);
        assert.equal(user.downloadsToday, 1);
    });

    test('does not count a download when the link cannot be made', async () => {
        const failing = createApi({ auth, db, release, signUrl: async () => { throw new Error('storage down'); }, log: (...a) => errors.push(a) });
        const { token } = await passwordUser('later@example.com');
        const out = await failing({ method: 'POST', path: '/api/download', headers: { authorization: `Bearer ${token}` } });
        assert.equal(out.status, 500);
        assert.equal(out.body.code, 'server');
        const signedOut = await failing({ method: 'POST', path: '/api/download', headers: { origin: 'https://promptbackups.com', 'user-agent': CHROME } });
        assert.equal(signedOut.status, 500);
        assert.equal((await db.collection('downloads').get()).size, 0);
        assert.deepEqual(await limitIds(), []);
        assert.equal(errors.length, 2);
    });
});

describe('/api/account', () => {
    test('GET shows the account, also before the email address is confirmed', async () => {
        const { token } = await passwordUser('acct@example.com', { verified: false });
        const out = await call('GET', '/api/account', token);
        assert.equal(out.status, 200);
        assert.equal(out.body.email, 'acct@example.com');
        assert.equal(out.body.emailVerified, false);
        assert.equal(out.body.signInMethod, 'password');
        assert.equal(out.body.downloadCount, 0);
        assert.equal(out.body.wantsUpdates, false);
        assert.ok(!Number.isNaN(Date.parse(out.body.createdAt)));
    });

    test('PUT turns update emails on and off, and records when', async () => {
        const { uid, token } = await passwordUser('news@example.com');
        assert.deepEqual((await call('PUT', '/api/account', token, { wantsUpdates: true })).body, { wantsUpdates: true });
        let saved = (await db.collection('users').doc(uid).get()).data();
        assert.equal(saved.wantsUpdates, true);
        assert.equal(saved.updatesChangedAt.toDate().toISOString(), clock.toISOString());
        assert.equal((await call('GET', '/api/account', token)).body.wantsUpdates, true);

        await call('PUT', '/api/account', token, { wantsUpdates: false });
        saved = (await db.collection('users').doc(uid).get()).data();
        assert.equal(saved.wantsUpdates, false);
    });

    test('PUT accepts only true or false, and only from a confirmed address', async () => {
        const { token } = await passwordUser('odd@example.com');
        assert.equal((await call('PUT', '/api/account', token, { wantsUpdates: 'yes' })).status, 400);
        assert.equal((await call('PUT', '/api/account', token)).status, 400);
        const unverified = await passwordUser('unconfirmed@example.com', { verified: false });
        assert.equal((await call('PUT', '/api/account', unverified.token, { wantsUpdates: true })).status, 403);
    });

    test('DELETE removes the person and keeps their downloads only as a count', async () => {
        const { uid, token } = await passwordUser('leaving@example.com');
        const other = await passwordUser('staying@example.com');
        await call('POST', '/api/download', token);
        await call('POST', '/api/download', token);
        await call('POST', '/api/download', other.token);
        await call('PUT', '/api/feedback', token, { rating: 3, comment: 'Leaving' });
        await call('PUT', '/api/feedback', other.token, { rating: 5 });

        const out = await call('DELETE', '/api/account', token);
        assert.equal(out.status, 200);
        assert.deepEqual(out.body, { deleted: true, signInKept: false });

        assert.equal((await db.collection('users').doc(uid).get()).exists, false);
        await assert.rejects(auth.getUser(uid), /no user record/i);
        const rows = (await db.collection('downloads').get()).docs.map(d => d.data().uid);
        assert.deepEqual(rows.sort(), [null, null, other.uid].sort());
        assert.deepEqual((await db.collection('feedback').get()).docs.map(d => d.id), [other.uid]);
        // the old token no longer works
        assert.equal((await call('GET', '/api/account', token)).status, 401);
        assert.equal((await call('GET', '/api/account', other.token)).status, 200);
    });
});

describe('deleting an account that PromptBackup Cloud uses too', () => {
    /** Someone with something on the website: a download and a rating. */
    async function member(email = 'member@example.com') {
        const user = await passwordUser(email);
        await call('POST', '/api/download', user.token);
        await call('PUT', '/api/feedback', user.token, { rating: 4 });
        return user;
    }

    async function untouched(uid) {
        assert.equal((await auth.getUser(uid)).uid, uid);
        assert.equal((await db.collection('users').doc(uid).get()).exists, true);
        assert.equal((await db.collection('feedback').doc(uid).get()).exists, true);
        assert.deepEqual((await downloadRows()).map(r => r.uid), [uid]);
    }

    const remove = (token, query) => call('DELETE', '/api/account', token, undefined, query);
    const KEEP = { keepSignIn: 'true' };

    test('GET /account/deletion says beforehand what it would mean, asking with the person\'s own token', async () => {
        const { token } = await member();
        for (const [answer, told] of [
            [NO_CLOUD, { cloud: false, paying: false }],
            [IN_CLOUD, { cloud: true, paying: false }],
            [{ account: true, paying: true }, { cloud: true, paying: true }],
        ]) {
            cloud = answer;
            assert.deepEqual(await call('GET', '/api/account/deletion', token), { status: 200, body: told });
        }
        assert.deepEqual(askedWith, [token, token, token]);
    });

    test('it needs a sign-in, and the cloud is not asked without one', async () => {
        assert.equal((await call('GET', '/api/account/deletion')).status, 401);
        assert.equal((await remove(undefined, KEEP)).status, 401);
        assert.deepEqual(askedWith, []);
    });

    test('a request that has not told the person first deletes nothing', async () => {
        const { uid, token } = await member();
        cloud = IN_CLOUD;
        for (const query of [undefined, {}, { keepSignIn: 'no' }]) {
            const out = await remove(token, query);
            assert.equal(out.status, 409);
            assert.equal(out.body.code, 'cloud-account');
            assert.match(out.body.error, /PromptBackup Cloud/);
            assert.match(out.body.error, /nothing was deleted/i);
        }
        await untouched(uid);
    });

    test('once told, the website data goes and the sign-in stays and still works', async () => {
        const { uid, token } = await member();
        cloud = { account: true, paying: true };

        const out = await remove(token, KEEP);

        assert.deepEqual(out, { status: 200, body: { deleted: true, signInKept: true } });
        assert.equal((await db.collection('users').doc(uid).get()).exists, false);
        assert.equal((await db.collection('feedback').doc(uid).get()).exists, false);
        assert.deepEqual((await downloadRows()).map(r => r.uid), [null]);
        // the same person signs in again, as app.promptbackups.com does: same uid, so the same cloud account
        const again = await emulator('accounts:signInWithPassword',
            { email: 'member@example.com', password: 'correct-horse-battery', returnSecureToken: true });
        assert.equal(again.localId, uid);
    });

    test('with no cloud account the sign-in goes as before', async () => {
        const { uid, token } = await member();
        assert.deepEqual((await remove(token)).body, { deleted: true, signInKept: false });
        await assert.rejects(auth.getUser(uid), /no user record/i);
    });

    test('asked to keep a sign-in that no cloud account uses, it deletes nothing and has the page ask again', async () => {
        const { uid, token } = await member();

        const out = await remove(token, KEEP);

        assert.equal(out.status, 409);
        assert.equal(out.body.code, 'no-cloud-account');
        assert.match(out.body.error, /nothing was deleted/i);
        await untouched(uid);
    });

    test('the cloud is asked again after the rest is deleted, just before the sign-in goes', async () => {
        const { uid, token } = await member();
        const dataThere = [];
        cloud = async () => {
            dataThere.push((await db.collection('users').doc(uid).get()).exists);
            return NO_CLOUD;
        };

        await remove(token);

        assert.deepEqual(dataThere, [true, false]);
    });

    test('a cloud account made while the data was being deleted keeps its sign-in', async () => {
        const { uid, token } = await member();
        const answers = [NO_CLOUD, IN_CLOUD];
        cloud = () => answers.shift();

        const out = await remove(token);

        assert.deepEqual(out, { status: 200, body: { deleted: true, signInKept: true } });
        assert.equal((await auth.getUser(uid)).uid, uid);
    });

    test('when the second question gets no answer, the sign-in is kept, said so, and can be deleted again', async () => {
        const { uid, token } = await member();
        const answers = [NO_CLOUD, new Error('the cloud answered 503')];
        cloud = () => answers.shift();

        const out = await remove(token);

        assert.equal(out.status, 503);
        assert.equal(out.body.code, 'sign-in-kept');
        assert.match(out.body.error, /sign-in, so it was kept/);
        assert.match(out.body.error, /rest of your website account is deleted/);
        assert.equal((await db.collection('users').doc(uid).get()).exists, false);
        assert.equal((await auth.getUser(uid)).uid, uid);
        assert.equal(errors.length, 1);

        cloud = NO_CLOUD;
        assert.deepEqual((await remove(token)).body, { deleted: true, signInKept: false });
        await assert.rejects(auth.getUser(uid), /no user record/i);
    });

    test('when the cloud cannot be asked, nothing is deleted', async () => {
        const { uid, token } = await member();
        cloud = new Error('the cloud answered 503');
        for (const [method, path, query] of [
            ['GET', '/api/account/deletion'], ['DELETE', '/api/account'], ['DELETE', '/api/account', KEEP],
        ]) {
            const out = await call(method, path, token, undefined, query);
            assert.equal(out.status, 503, `${method} ${path}`);
            assert.equal(out.body.code, 'cloud-unknown');
            assert.match(out.body.error, /nothing was deleted/i);
        }
        await untouched(uid);
        assert.equal(errors.length, 3); // each failure is logged for the owner
        assert.ok(!JSON.stringify(errors).includes(token), 'the token must not be logged');
    });

    test('only a plain "no account" lets the sign-in go', async () => {
        const { uid, token } = await member();
        for (const unclear of [{}, { account: null }, { account: 'false' }]) {
            cloud = unclear;
            assert.equal((await remove(token)).status, 409, JSON.stringify(unclear));
        }
        await untouched(uid);
    });
});

describe('routing', () => {
    test('unknown paths are 404 and wrong methods 405, before any sign-in check', async () => {
        assert.equal((await call('GET', '/api/nothing')).status, 404);
        assert.equal((await call('GET', '/api/download')).status, 405);
        assert.equal((await call('POST', '/api/account')).status, 405);
    });
});

describe('POST /api/hit (page views)', () => {
    test('counts the page and the day, nothing else', async () => {
        assert.deepEqual(await view('/'), { status: 204, body: null });
        await view('/');
        await view('/signin/');
        await view('/some/old/link');
        const day = (await db.collection('stats_daily').doc('2026-11-25').get()).data();
        assert.equal(day.total, 4);
        assert.deepEqual(day.views, { home: 2, signin: 1, other: 1 });
    });

    test('keeps only the host name of other sites that link to us', async () => {
        await view('/', 'https://news.ycombinator.com/item?id=123');
        await view('/', 'https://www.news.ycombinator.com/');
        await view('/download', 'https://promptbackups.com/');            // our own pages: not a referrer
        await view('/download', 'https://promptbackups--preview-x1.web.app/');
        await view('/', 'not a url');
        const refs = (await db.collection('stats_referrers').get()).docs.map(d => d.data());
        assert.deepEqual(refs, [{ day: '2026-11-25', host: 'news.ycombinator.com', views: 2 }]);
    });

    test('ignores bots, the admin page and junk', async () => {
        await view('/', '', 'Googlebot/2.1 (+http://www.google.com/bot.html)');
        await view('/admin');
        await view('/api/hit');
        await view('no-slash');
        await handle({ method: 'POST', path: '/api/hit', headers: {}, body: null });
        assert.equal((await db.collection('stats_daily').get()).size, 0);
    });

    test('only counts views reported by our own pages', async () => {
        await view('/', 'https://spam.example/', undefined, 'https://spam.example');
        await view('/', '', undefined, null);                       // no Origin header: not from a browser page
        await view('/', '', undefined, 'not a url');
        await view('/', '', undefined, 'https://www.promptbackups.com');
        const days = (await db.collection('stats_daily').get()).docs.map(d => d.data().total);
        assert.deepEqual(days, [1]);
        assert.equal((await db.collection('stats_referrers').get()).size, 0);
    });
});

describe('/api/feedback', () => {
    test('needs a sign-in and a confirmed address', async () => {
        assert.equal((await call('GET', '/api/feedback')).status, 401);
        assert.equal((await call('PUT', '/api/feedback', null, { rating: 5 })).status, 401);
        const { token } = await passwordUser('new@example.com', { verified: false });
        const out = await call('PUT', '/api/feedback', token, { rating: 5 });
        assert.equal(out.status, 403);
        assert.equal(out.body.code, 'unverified');
        assert.equal((await db.collection('feedback').get()).size, 0);
    });

    test('saves one rating per account and replaces it', async () => {
        const { uid, token } = await passwordUser('rater@example.com');
        assert.deepEqual((await call('GET', '/api/feedback', token)).body, { feedback: null });

        const first = await call('PUT', '/api/feedback', token, { rating: 4, comment: 'Good' });
        assert.equal(first.status, 200);
        assert.deepEqual(first.body.feedback, {
            rating: 4, comment: 'Good', createdAt: clock.toISOString(), updatedAt: clock.toISOString(),
        });
        assert.deepEqual((await call('GET', '/api/feedback', token)).body, first.body);

        const created = clock.toISOString();
        clock = new Date('2026-11-25T11:00:00Z');
        const again = await call('PUT', '/api/feedback', token, { rating: 5 });
        assert.deepEqual(again.body.feedback, { rating: 5, comment: '', createdAt: created, updatedAt: clock.toISOString() });

        const docs = (await db.collection('feedback').get()).docs;
        assert.deepEqual(docs.map(d => d.id), [uid]);
        assert.equal(docs[0].data().email, 'rater@example.com');
    });

    test('refuses ratings that are not 1 to 5 and long comments', async () => {
        const { token } = await passwordUser('picky@example.com');
        for (const bad of [{ rating: '5' }, { rating: 4.5 }, { rating: 0 }, { rating: 6 }, {},
            { rating: 3, comment: 'x'.repeat(2001) }, { rating: 3, comment: 42 }]) {
            const out = await call('PUT', '/api/feedback', token, bad);
            assert.equal(out.status, 400, JSON.stringify(bad).slice(0, 40));
            assert.equal(out.body.code, 'bad-request');
        }
        assert.equal((await call('PUT', '/api/feedback', token, null)).status, 400);
        assert.equal((await db.collection('feedback').get()).size, 0);
    });
});

/** The contact form's POST, from our own page by default. */
const send = (body, { origin = 'https://promptbackups.com', ua = CHROME, token } = {}) => handle({
    method: 'POST', path: '/api/contact',
    headers: { 'user-agent': ua, ...(origin ? { origin } : {}), ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body,
});
const message = (extra = {}) => ({ email: 'ann@example.com', topic: 'question', message: 'Does it work offline?', ...extra });
const stored = async () => (await db.collection('messages').get()).docs.map(d => d.data());

describe('POST /api/contact', () => {
    test('stores a message from someone who is not signed in', async () => {
        const out = await send(message({ email: '  ann@example.com ', message: 'Does it work\noffline?  ' }));
        assert.deepEqual(out, { status: 200, body: { sent: true } });
        const [m, ...rest] = await stored();
        assert.equal(rest.length, 0);
        assert.equal(m.email, 'ann@example.com');
        assert.equal(m.topic, 'question');
        assert.equal(m.message, 'Does it work\noffline?  '); // as typed
        assert.equal(m.uid, null);
        assert.equal(m.done, false);
        assert.equal(m.createdAt.toDate().toISOString(), clock.toISOString());
    });

    test('records the account of a signed-in sender, and ignores an expired sign-in', async () => {
        const { uid, token } = await passwordUser('member@example.com');
        assert.equal((await send(message({ message: 'From my account' }), { token })).status, 200);
        assert.equal((await send(message({ message: 'With a broken token' }), { token: 'not-a-token' })).status, 200);
        const byText = Object.fromEntries((await stored()).map(m => [m.message, m.uid]));
        assert.deepEqual(byText, { 'From my account': uid, 'With a broken token': null });
    });

    test('refuses a missing or wrong address, topic or message', async () => {
        for (const bad of [
            { email: '' }, { email: 'nobody' }, { email: `${'a'.repeat(243)}@example.com` }, { email: 42 },
            { topic: 'spam' }, { topic: undefined },
            { message: 'short' }, { message: ' '.repeat(20) }, { message: 'x'.repeat(5001) }, { message: null },
        ]) {
            const out = await send(message(bad));
            assert.equal(out.status, 400, JSON.stringify(bad));
            assert.equal(out.body.code, 'bad-request');
            assert.match(out.body.error, /\.$/);
        }
        assert.equal((await send(null)).status, 400);
        assert.equal((await stored()).length, 0);
    });

    test('keeps nothing from bots and the hidden field', async () => {
        assert.deepEqual(await send(message({ website: 'http://spam.example' })), { status: 200, body: { sent: true } });
        assert.deepEqual(await send(message(), { ua: 'curl/8.4.0' }), { status: 200, body: { sent: true } });
        assert.equal((await stored()).length, 0);
    });

    test('only our own pages can send', async () => {
        for (const origin of [null, 'https://evil.example', 'not a url']) {
            const out = await send(message(), { origin });
            assert.equal(out.status, 403, String(origin));
            assert.equal(out.body.code, 'origin');
        }
        assert.equal((await stored()).length, 0);
    });

    test(`allows ${CONTACT_PER_ADDRESS} a day per address, counted without case or spaces`, async () => {
        for (let i = 0; i < CONTACT_PER_ADDRESS; i++) {
            const email = i % 2 ? 'ann@example.com' : 'Ann@Example.com ';
            assert.equal((await send(message({ email, message: `Message number ${i}` }))).status, 200);
        }
        const over = await send(message({ message: 'One message too many' }));
        assert.equal(over.status, 429);
        assert.equal(over.body.code, 'limit');
        assert.match(over.body.error, /tomorrow/);
        assert.equal((await send(message({ email: 'bob@example.com' }))).status, 200); // others still can
        clock = new Date('2026-11-26T10:00:00Z');
        assert.equal((await send(message({ message: 'A new day, a new message' }))).status, 200);
        assert.equal((await stored()).length, CONTACT_PER_ADDRESS + 2);
    });

    test('keeps only the current day\'s counts', async () => {
        await db.collection('limits').doc('contact_2026-11-20').set({ day: '2026-11-20', total: 3, perAddress: { abc: 3 } });
        await db.collection('limits').doc('contact_2026-11-24').set({ day: '2026-11-24', total: 1, perAddress: { abc: 1 } });
        assert.equal((await send(message())).status, 200);
        const left = (await db.collection('limits').get()).docs.map(d => d.id);
        assert.deepEqual(left, ['contact_2026-11-25']);
    });

    test(`allows ${CONTACT_PER_DAY} a day for the whole site`, async () => {
        await db.collection('limits').doc('contact_2026-11-25').set({ day: '2026-11-25', total: CONTACT_PER_DAY });
        const out = await send(message());
        assert.equal(out.status, 429);
        assert.equal(out.body.code, 'limit');
        assert.equal((await stored()).length, 0);
    });
});

describe('/api/admin', () => {
    test('nobody is an admin until config/roles lists them', async () => {
        const boss = await googleUser(ADMIN);
        assert.equal((await call('GET', '/api/admin/stats', boss.token)).status, 403);
        await db.collection('config').doc('roles').set({ admins: 'not a list' });
        assert.equal((await call('GET', '/api/admin/stats', boss.token)).status, 403);
        await makeAdmins(` ${ADMIN.toUpperCase()} `, 42);
        assert.equal((await call('GET', '/api/admin/stats', boss.token)).status, 200);
        await makeAdmins();
        assert.equal((await call('GET', '/api/admin/stats', boss.token)).status, 403); // removed: out at once
    });

    test('only a confirmed admin address gets in', async () => {
        await makeAdmins(ADMIN);
        assert.equal((await call('GET', '/api/admin/stats')).status, 401);
        const someone = await passwordUser('someone@example.com');
        const denied = await call('GET', '/api/admin/stats', someone.token);
        assert.equal(denied.status, 403);
        assert.equal(denied.body.code, 'not-admin');
        assert.equal((await call('GET', '/api/admin/users', someone.token)).status, 403);
        const unconfirmed = await passwordUser(ADMIN, { verified: false });
        assert.equal((await call('GET', '/api/admin/stats', unconfirmed.token)).status, 403);
    });

    test('GET /api/me gives the header who is signed in and their role', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const someone = await passwordUser('someone@example.com');
        assert.deepEqual((await call('GET', '/api/me', boss.token)).body, { email: ADMIN, role: 'admin' });
        assert.deepEqual((await call('GET', '/api/me', someone.token)).body, { email: 'someone@example.com', role: 'user' });
        assert.equal((await call('GET', '/api/me')).status, 401);
    });

    test('every account is a user; the listed, confirmed address is the admin', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const someone = await passwordUser('someone@example.com');
        assert.equal((await call('GET', '/api/account', boss.token)).body.role, 'admin');
        assert.equal((await call('GET', '/api/account', someone.token)).body.role, 'user');
        const unconfirmed = await passwordUser('late@example.com', { verified: false });
        await makeAdmins(ADMIN, 'late@example.com');
        assert.equal((await call('GET', '/api/account', unconfirmed.token)).body.role, 'user');
    });

    test('stats: traffic, accounts, downloads and the funnel for the chosen period', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        await passwordUser('ben@example.com', { verified: false });
        await call('POST', '/api/download', ana.token);
        await call('POST', '/api/download', ana.token);
        await call('POST', '/api/download', boss.token);
        await getSetup(); // without an account
        for (let i = 0; i < 3; i++) await view('/', 'https://news.ycombinator.com/');
        await view('/download');
        await view('/download');
        clock = new Date('2026-11-20T08:00:00Z'); // an earlier day in the period
        await view('/');
        clock = new Date('2026-11-25T10:00:00Z');

        const { status, body } = await call('GET', '/api/admin/stats', boss.token, undefined, { days: '7' });
        assert.equal(status, 200);
        assert.equal(body.days, 7);
        assert.equal(body.from, '2026-11-19');
        assert.equal(body.to, '2026-11-25');
        assert.equal(body.series.length, 7);
        // sign-ups follow the accounts' real creation time (the emulator's clock), so only views and downloads are fixed
        const last = body.series.at(-1);
        assert.deepEqual([last.day, last.views, last.downloads], ['2026-11-25', 5, 4]);
        assert.equal(body.series.reduce((n, d) => n + d.signups, 0), body.totals.newAccounts);
        assert.equal(body.series.find(d => d.day === '2026-11-20').views, 1);
        assert.equal(body.totals.pageViews, 6);
        assert.equal(body.totals.downloads, 4);
        assert.equal(body.totals.downloaders, 2);      // accounts that downloaded
        assert.equal(body.totals.withoutAccount, 1);
        assert.equal(body.totals.accounts, 3);
        assert.equal(body.totals.verifiedAccounts, 2);
        assert.equal(body.totals.downloadsAllTime, 4);
        assert.equal(body.totals.downloadersAllTime, 2);
        assert.equal(body.totals.wantUpdates, 0);
        assert.deepEqual(body.funnel, [
            { step: 'Visited the home page', value: 4 },
            { step: 'Opened the download page', value: 2 },
            { step: 'Downloaded', value: 4 },
        ]);
        assert.deepEqual(body.pages, [{ page: 'home', views: 4 }, { page: 'download', views: 2 }]);
        assert.deepEqual(body.referrers, [{ host: 'news.ycombinator.com', views: 3 }]);
        assert.deepEqual(body.versions, [{ version: '9.9.9', downloads: 4 }]);
        assert.deepEqual(body.signInMethods.map(m => m.method).sort(), ['google.com', 'password']);
    });

    test('stats: an unknown period falls back to 30 days', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const { body } = await call('GET', '/api/admin/stats', boss.token, undefined, { days: '9999' });
        assert.equal(body.days, 30);
        assert.equal(body.series.length, 30);
    });

    test('users: every account with its downloads and update-email choice', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        await call('POST', '/api/download', ana.token);
        await call('PUT', '/api/account', ana.token, { wantsUpdates: true });
        const { status, body } = await call('GET', '/api/admin/users', boss.token);
        assert.equal(status, 200);
        const byEmail = Object.fromEntries(body.users.map(u => [u.email, u]));
        assert.equal(byEmail['ana@example.com'].downloadCount, 1);
        assert.equal(byEmail['ana@example.com'].wantsUpdates, true);
        assert.equal(byEmail['ana@example.com'].signInMethod, 'password');
        assert.ok(byEmail['ana@example.com'].lastDownloadAt);
        assert.equal(byEmail[ADMIN].downloadCount, 0);
        assert.equal(byEmail[ADMIN].signInMethod, 'google.com');
    });

    test('messages and feedback are for the admin only', async () => {
        await makeAdmins(ADMIN);
        const { token } = await passwordUser('nosy@example.com');
        for (const [method, path, body, query] of [
            ['GET', '/api/admin/messages'], ['PUT', '/api/admin/messages', { id: 'x', done: true }],
            ['DELETE', '/api/admin/messages', null, { id: 'x' }], ['GET', '/api/admin/feedback'],
        ]) {
            const out = await call(method, path, token, body, query);
            assert.equal(out.status, 403, `${method} ${path}`);
            assert.equal(out.body.code, 'not-admin');
        }
    });

    test('messages: newest first, marked done and deleted', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const member = await passwordUser('member@example.com');
        await send(message({ message: 'The older message' }));
        clock = new Date('2026-11-25T12:00:00Z');
        await send(message({ email: 'member@example.com', topic: 'problem', message: 'The newer message' }), { token: member.token });

        const list = async () => (await call('GET', '/api/admin/messages', boss.token)).body.messages;
        const [newer, older] = await list();
        assert.deepEqual({ ...newer, id: undefined }, {
            id: undefined, email: 'member@example.com', topic: 'problem', message: 'The newer message', signedIn: true,
            createdAt: '2026-11-25T12:00:00.000Z', done: false,
        });
        assert.equal(older.message, 'The older message');
        assert.equal(older.signedIn, false);

        assert.deepEqual((await call('PUT', '/api/admin/messages', boss.token, { id: older.id, done: true })).body, { id: older.id, done: true });
        assert.deepEqual((await list()).map(m => [m.message, m.done]), [['The newer message', false], ['The older message', true]]);
        assert.equal((await call('PUT', '/api/admin/messages', boss.token, { id: older.id, done: 'yes' })).status, 400);
        assert.equal((await call('PUT', '/api/admin/messages', boss.token, { done: true })).status, 400);

        assert.deepEqual((await call('DELETE', '/api/admin/messages', boss.token, null, { id: older.id })).body, { deleted: true });
        assert.deepEqual((await list()).map(m => m.message), ['The newer message']);
        // already gone (deleted in another tab): a plain answer, not an error
        for (const out of [await call('PUT', '/api/admin/messages', boss.token, { id: older.id, done: false }),
            await call('DELETE', '/api/admin/messages', boss.token, null, { id: older.id })]) {
            assert.equal(out.status, 404);
            assert.equal(out.body.code, 'gone');
            assert.match(out.body.error, /Refresh the page/);
        }
        assert.equal((await call('DELETE', '/api/admin/messages', boss.token, null, {})).status, 400);
        assert.deepEqual(errors, []);
    });

    test('feedback: average, count per star and the comments', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        assert.deepEqual((await call('GET', '/api/admin/feedback', boss.token)).body, {
            count: 0, average: null, stars: [5, 4, 3, 2, 1].map(stars => ({ stars, count: 0 })), feedback: [],
        });

        const raters = [];
        for (const [email, rating, comment] of [['a@example.com', 5, 'Love it'], ['b@example.com', 4, ''], ['c@example.com', 4, 'Fine']]) {
            const r = await passwordUser(email);
            await call('PUT', '/api/feedback', r.token, { rating, comment });
            raters.push(r);
            clock = new Date(clock.getTime() + 60_000);
        }
        await call('POST', '/api/download', raters[1].token);

        const { status, body } = await call('GET', '/api/admin/feedback', boss.token);
        assert.equal(status, 200);
        assert.equal(body.count, 3);
        assert.equal(body.average, 4.3);
        assert.deepEqual(body.stars, [{ stars: 5, count: 1 }, { stars: 4, count: 2 }, { stars: 3, count: 0 }, { stars: 2, count: 0 }, { stars: 1, count: 0 }]);
        assert.deepEqual(body.feedback.map(f => [f.email, f.rating, f.comment, f.downloaded]), [
            ['c@example.com', 4, 'Fine', false], ['b@example.com', 4, '', true], ['a@example.com', 5, 'Love it', false],
        ]);
        assert.ok(body.feedback[0].createdAt && body.feedback[0].updatedAt);
    });
});

describe('ideas board', () => {
    const idea = (over = {}) => ({ title: 'Backups to a USB drive', details: 'Copy the nightly backup to a folder I choose.', ...over });
    const suggest = (token, over) => call('POST', '/api/ideas', token, idea(over));
    const board = async token => (await call('GET', '/api/ideas', token)).body.ideas;
    const setIdea = (boss, body) => call('PUT', '/api/admin/ideas', boss.token, body);
    const vote = (token, id, on = true) => call('PUT', '/api/ideas/vote', token, { id, vote: on });
    /** An idea someone suggested and the admin approved. */
    async function approvedIdea(boss, author, over) {
        const { body } = await suggest(author.token, over);
        await setIdea(boss, { id: body.idea.id, status: 'open' });
        return body.idea.id;
    }

    test('a confirmed account suggests an idea: it waits for approval, and only its author sees it', async () => {
        const ana = await passwordUser('ana@example.com');
        const ben = await passwordUser('ben@example.com');
        const out = await suggest(ana.token, { title: '  Backups to a USB drive  ' });
        assert.equal(out.status, 200);
        const { id, ...rest } = out.body.idea;
        assert.ok(id);
        assert.deepEqual(rest, {
            title: 'Backups to a USB drive', details: 'Copy the nightly backup to a folder I choose.', status: 'pending',
            votes: 1, voted: true, mine: true, createdAt: clock.toISOString(),
        });
        assert.deepEqual((await board(ana.token)).map(i => [i.title, i.status, i.mine]), [['Backups to a USB drive', 'pending', true]]);
        assert.deepEqual(await board(ben.token), []);
        assert.deepEqual(await board(), []);

        const saved = (await db.collection('ideas').doc(id).get()).data();
        assert.equal(saved.uid, ana.uid);
        assert.equal(saved.email, 'ana@example.com');
    });

    test('anyone can read the approved ideas, without who suggested them', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        const id = await approvedIdea(boss, ana);
        await suggest(ana.token, { title: 'Still waiting for approval' });

        const out = await call('GET', '/api/ideas');
        assert.equal(out.status, 200);
        assert.deepEqual(out.body.ideas, [{
            id, title: 'Backups to a USB drive', details: 'Copy the nightly backup to a folder I choose.', status: 'open',
            votes: 1, voted: false, mine: false, createdAt: clock.toISOString(),
        }]);
        assert.doesNotMatch(JSON.stringify(out.body), /ana@example\.com|uid/);
        // a sign-in that has expired still reads the board
        assert.equal((await call('GET', '/api/ideas', 'not-a-token')).status, 200);
    });

    test('checks the title and the details', async () => {
        const { token } = await passwordUser('picky@example.com');
        for (const [over, text] of [
            [{ title: '' }, /short title/], [{ title: '   ' }, /short title/], [{ title: 'Mac' }, /at least 5/],
            [{ title: 'x'.repeat(101) }, /under 100/], [{ title: 42 }, /short title/],
            [{ details: 'x'.repeat(2001) }, /under 2,000/], [{ details: 7 }, /text/],
        ]) {
            const out = await suggest(token, over);
            assert.equal(out.status, 400, JSON.stringify(over));
            assert.match(out.body.error, text);
        }
        const plain = await suggest(token, { details: undefined });
        assert.equal(plain.status, 200);
        assert.equal(plain.body.idea.details, '');
        assert.equal((await suggest(token, { details: '   ' })).body.idea.details, '');
        assert.equal((await db.collection('ideas').get()).size, 2);
    });

    test('suggesting and voting need a confirmed sign-in', async () => {
        const unconfirmed = await passwordUser('new@example.com', { verified: false });
        assert.equal((await suggest()).status, 401);
        assert.equal((await vote(undefined, 'x')).status, 401);
        for (const out of [await suggest(unconfirmed.token), await vote(unconfirmed.token, 'x')]) {
            assert.equal(out.status, 403);
            assert.equal(out.body.code, 'unverified');
        }
        assert.equal((await db.collection('ideas').get()).size, 0);
    });

    test(`takes ${IDEAS_PER_DAY} ideas a day from one account`, async () => {
        const { token } = await passwordUser('busy@example.com');
        for (let i = 0; i < IDEAS_PER_DAY; i++) assert.equal((await suggest(token, { title: `Idea number ${i}` })).status, 200);
        const refused = await suggest(token);
        assert.equal(refused.status, 429);
        assert.equal(refused.body.code, 'limit');
        clock = new Date('2026-11-26T00:00:01Z');
        assert.equal((await suggest(token)).status, 200);
        assert.equal((await db.collection('ideas').get()).size, IDEAS_PER_DAY + 1);
    });

    test("the admin's own ideas go up straight away", async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const out = await suggest(boss.token, { title: 'A Mac version' });
        assert.equal(out.body.idea.status, 'open');
        assert.deepEqual((await board()).map(i => i.title), ['A Mac version']);
    });

    test('one vote per account, and it can be taken back', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        const ben = await passwordUser('ben@example.com');
        const id = await approvedIdea(boss, ana);

        assert.deepEqual((await vote(ben.token, id)).body, { id, votes: 2, voted: true });
        assert.deepEqual((await vote(ben.token, id)).body, { id, votes: 2, voted: true }); // again: still one vote
        assert.deepEqual((await board(ben.token)).map(i => [i.votes, i.voted, i.mine]), [[2, true, false]]);
        assert.deepEqual((await board()).map(i => [i.votes, i.voted]), [[2, false]]);

        assert.deepEqual((await vote(ben.token, id, false)).body, { id, votes: 1, voted: false });
        assert.deepEqual((await vote(ben.token, id, false)).body, { id, votes: 1, voted: false });
        assert.deepEqual((await vote(ana.token, id, false)).body, { id, votes: 0, voted: false }); // the author too
        assert.equal((await db.collection('idea_votes').get()).size, 0);
    });

    test('votes are taken only for open and planned ideas', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        const ben = await passwordUser('ben@example.com');
        const id = await approvedIdea(boss, ana);

        await setIdea(boss, { id, status: 'planned' });
        assert.equal((await vote(ben.token, id)).status, 200);
        for (const status of ['done', 'declined']) {
            await setIdea(boss, { id, status });
            const out = await vote(ben.token, id, false);
            assert.equal(out.status, 409, status);
            assert.equal(out.body.code, 'closed');
        }
        const waiting = (await suggest(ana.token, { title: 'Not approved yet' })).body.idea.id;
        for (const out of [await vote(ben.token, waiting), await vote(ben.token, 'no-such-idea')]) {
            assert.equal(out.status, 404);
            assert.equal(out.body.code, 'gone');
        }
        assert.equal((await call('PUT', '/api/ideas/vote', ben.token, { id, vote: 'yes' })).status, 400);
        assert.equal((await call('PUT', '/api/ideas/vote', ben.token, { vote: true })).status, 400);
    });

    test('admin: every idea with who suggested it; approve, edit, set the status and delete', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        const ben = await passwordUser('ben@example.com');
        const first = (await suggest(ana.token, { title: 'The older idea' })).body.idea.id;
        clock = new Date('2026-11-25T12:00:00Z');
        const second = (await suggest(ben.token, { title: 'The newer idea' })).body.idea.id;

        const list = async () => (await call('GET', '/api/admin/ideas', boss.token)).body.ideas;
        const [newer, older] = await list();
        assert.deepEqual(newer, {
            id: second, title: 'The newer idea', details: 'Copy the nightly backup to a folder I choose.', status: 'pending',
            votes: 1, email: 'ben@example.com', createdAt: '2026-11-25T12:00:00.000Z', updatedAt: '2026-11-25T12:00:00.000Z',
        });
        assert.equal(older.id, first);

        clock = new Date('2026-11-25T13:00:00Z');
        const edited = await setIdea(boss, { id: first, status: 'planned', title: '  Backups to OneDrive or USB ', details: 'Fixed wording' });
        assert.equal(edited.status, 200);
        assert.deepEqual([edited.body.idea.title, edited.body.idea.details, edited.body.idea.status, edited.body.idea.updatedAt],
            ['Backups to OneDrive or USB', 'Fixed wording', 'planned', '2026-11-25T13:00:00.000Z']);
        assert.deepEqual((await board()).map(i => [i.title, i.status]), [['Backups to OneDrive or USB', 'planned']]);

        for (const body of [{ id: first, status: 'maybe' }, { id: first, title: 'x' }, { id: first }, { status: 'open' }]) {
            assert.equal((await setIdea(boss, body)).status, 400, JSON.stringify(body));
        }

        await vote(ben.token, first);
        assert.deepEqual((await call('DELETE', '/api/admin/ideas', boss.token, null, { id: first })).body, { deleted: true });
        assert.deepEqual((await list()).map(i => i.id), [second]);
        assert.equal((await db.collection('idea_votes').where('ideaId', '==', first).get()).size, 0);
        for (const out of [await setIdea(boss, { id: first, status: 'open' }),
            await call('DELETE', '/api/admin/ideas', boss.token, null, { id: first })]) {
            assert.equal(out.status, 404);
            assert.equal(out.body.code, 'gone');
        }
        assert.deepEqual(errors, []);
    });

    test('the admin routes are for the admin only', async () => {
        await makeAdmins(ADMIN);
        const { token } = await passwordUser('nosy@example.com');
        for (const [method, body, query] of [['GET'], ['PUT', { id: 'x', status: 'open' }], ['DELETE', null, { id: 'x' }]]) {
            const out = await call(method, '/api/admin/ideas', token, body, query);
            assert.equal(out.status, 403, method);
            assert.equal(out.body.code, 'not-admin');
        }
    });

    test('deleting an account takes back its votes and its waiting ideas; approved ideas stay, without the person', async () => {
        await makeAdmins(ADMIN);
        const boss = await googleUser(ADMIN);
        const ana = await passwordUser('ana@example.com');
        const leaving = await passwordUser('leaving@example.com');
        const anas = await approvedIdea(boss, ana);
        const theirs = await approvedIdea(boss, leaving, { title: 'An approved idea' });
        await suggest(leaving.token, { title: 'A waiting idea' });
        await vote(leaving.token, anas);

        assert.equal((await call('DELETE', '/api/account', leaving.token)).status, 200);
        const byTitle = Object.fromEntries((await board()).map(i => [i.title, i]));
        assert.deepEqual(Object.keys(byTitle).sort(), ['An approved idea', 'Backups to a USB drive']);
        assert.equal(byTitle['Backups to a USB drive'].votes, 1);
        assert.equal(byTitle['An approved idea'].votes, 0);
        const kept = (await db.collection('ideas').doc(theirs).get()).data();
        assert.equal(kept.uid, null);
        assert.equal(kept.email, null);
        assert.equal((await db.collection('idea_votes').where('uid', '==', leaving.uid).get()).size, 0);
    });

    test('the board page counts its views', async () => {
        await view('/ideas');
        assert.deepEqual((await db.collection('stats_daily').doc('2026-11-25').get()).data().views, { ideas: 1 });
    });
});
