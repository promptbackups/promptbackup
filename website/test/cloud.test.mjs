// functions/cloud.js, the question the website puts to PromptBackup Cloud, against a small server that stands in for it.
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { after, afterEach, before, beforeEach, describe, test } from 'node:test';
import { cloudAccountCheck, cloudAccountFor } from '../functions/cloud.js';

let server;
let url;
let answer;
const asked = [];

before(async () => {
    server = createServer((req, res) => {
        asked.push({ method: req.method, path: req.url, authorization: req.headers.authorization });
        answer(req, res);
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    url = `http://127.0.0.1:${server.address().port}/api/cloud-account`;
});
after(() => {
    server.closeAllConnections();
    server.close();
});
beforeEach(() => { asked.length = 0; });

const says = (status, body, headers = { 'Content-Type': 'application/json' }) => (req, res) => {
    res.writeHead(status, headers);
    res.end(body);
};

describe('asking PromptBackup Cloud about an account', () => {
    test('sends the person\'s token and passes the answer on', async () => {
        for (const [account, paying] of [[false, false], [true, false], [true, true]]) {
            answer = says(200, JSON.stringify({ account, paying }));
            assert.deepEqual(await cloudAccountCheck({ url })('the-token'), { account, paying });
        }
        assert.deepEqual(asked[0], { method: 'GET', path: '/api/cloud-account', authorization: 'Bearer the-token' });
    });

    test('takes nothing but a whole, clear answer', async () => {
        for (const [what, respond] of [
            ['an address the cloud does not have yet', says(404, '{"status":404}')],
            ['a refused token', says(401, '{"detail":"no"}')],
            ['a cloud that is down', says(503, 'Service Unavailable', {})],
            ['a page instead of an answer', says(200, '<!doctype html><title>Sign in</title>', {})],
            ['an empty object', says(200, '{}')],
            ['nothing', says(200, 'null')],
            ['a word for a yes or no', says(200, '{"account":"false","paying":false}')],
            ['half an answer', says(200, '{"account":false}')],
        ]) {
            answer = respond;
            await assert.rejects(cloudAccountCheck({ url })('t'), what);
        }
    });

    test('does not follow a redirect with the token', async () => {
        answer = (req, res) => (req.url === '/elsewhere'
            ? says(200, '{"account":false,"paying":false}')(req, res)
            : says(302, '', { Location: '/elsewhere' })(req, res));
        await assert.rejects(cloudAccountCheck({ url })('t'));
        assert.deepEqual(asked.map(a => a.path), ['/api/cloud-account']);
    });

    test('gives up on a cloud that does not answer', async () => {
        answer = () => {};
        await assert.rejects(cloudAccountCheck({ url, timeoutMs: 100 })('t'), /timeout|aborted/i);
    });
});

describe('which cloud the function asks', () => {
    const LIVE = 'https://app.promptbackups.com/api/cloud-account';
    const STAND_IN = 'http://127.0.0.1:1/api/cloud-account';
    const EMULATOR = { FIREBASE_AUTH_EMULATOR_HOST: '127.0.0.1:9099' };
    const realFetch = globalThis.fetch;
    let fetched;

    beforeEach(() => {
        fetched = [];
        globalThis.fetch = async address => {
            fetched.push(address);
            return new Response('{"account":true,"paying":true}');
        };
    });
    afterEach(() => { globalThis.fetch = realFetch; });

    test('with real sign-ins it is always the live cloud, whatever the environment says', async () => {
        // a wrong "no" would delete a real person's sign-in for good
        for (const env of [
            {},
            { CLOUD_ACCOUNT_URL: STAND_IN },
            { FUNCTIONS_EMULATOR: 'true' },
            { FUNCTIONS_EMULATOR: 'true', CLOUD_ACCOUNT_URL: STAND_IN },
            { FIREBASE_AUTH_EMULATOR_HOST: '', CLOUD_ACCOUNT_URL: STAND_IN },
        ]) {
            fetched = [];
            assert.deepEqual(await cloudAccountFor(env)('t'), { account: true, paying: true }, JSON.stringify(env));
            assert.deepEqual(fetched, [LIVE], JSON.stringify(env));
        }
    });

    test('with the Auth emulator nobody has a cloud account, and nothing is asked', async () => {
        assert.deepEqual(await cloudAccountFor(EMULATOR)('t'), { account: false, paying: false });
        assert.deepEqual(fetched, []);
    });

    test('with the Auth emulator CLOUD_ACCOUNT_URL can name a stand-in', async () => {
        await cloudAccountFor({ ...EMULATOR, CLOUD_ACCOUNT_URL: STAND_IN })('t');
        assert.deepEqual(fetched, [STAND_IN]);
    });
});
