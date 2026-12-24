// Cloud Function `api`, reached through Firebase Hosting's /api/** rewrite. The logic is in api.js.
import { readFileSync } from 'node:fs';
import { initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { getStorage } from 'firebase-admin/storage';
import { logger } from 'firebase-functions';
import { onRequest } from 'firebase-functions/https';
import { createApi, HttpError } from './api.js';
import { cloudAccountCheck } from './cloud.js';

const LINK_MINUTES = 5;
// a local run never asks the live cloud (its people exist only in the emulator), unless told where to ask
const CLOUD_ACCOUNT_URL = process.env.CLOUD_ACCOUNT_URL
    || (process.env.FUNCTIONS_EMULATOR === 'true' ? '' : 'https://app.promptbackups.com/api/cloud-account');

initializeApp();
// written by website/build.mjs from the setup it built the pages for
const release = JSON.parse(readFileSync(new URL('./release.json', import.meta.url), 'utf8'));
const bucket = getStorage().bucket();
const objectPath = `releases/${release.file}`;
let uploaded = false;

async function signUrl({ file }) {
    if (!uploaded) {
        [uploaded] = await bucket.file(objectPath).exists();
        if (!uploaded) {
            logger.error(`gs://${bucket.name}/${objectPath} is missing: upload the setup (website/README.md)`);
            throw new HttpError(503, "The download isn't available right now. Try again later.", 'missing');
        }
    }
    if (process.env.FUNCTIONS_EMULATOR === 'true') {
        // the emulator can't sign links; a download token gets past storage.rules (local runs only)
        await bucket.file(objectPath).setMetadata({ metadata: { firebaseStorageDownloadTokens: 'emulator' } });
        return `http://${process.env.FIREBASE_STORAGE_EMULATOR_HOST}/v0/b/${bucket.name}/o/${encodeURIComponent(objectPath)}?alt=media&token=emulator`;
    }
    // Signed with the function's own service account through the IAM Credentials API (no key file): the account
    // needs "Service Account Token Creator" on itself, see website/README.md.
    const [url] = await bucket.file(objectPath).getSignedUrl({
        version: 'v4',
        action: 'read',
        expires: Date.now() + LINK_MINUTES * 60_000,
        responseDisposition: `attachment; filename="${file}"`,
        responseType: 'application/octet-stream',
    });
    return url;
}

const handle = createApi({
    auth: getAuth(),
    db: getFirestore(),
    release,
    signUrl,
    cloudAccount: CLOUD_ACCOUNT_URL
        ? cloudAccountCheck({ url: CLOUD_ACCOUNT_URL })
        : async () => ({ account: false, paying: false }),
    log: (message, details) => logger.error(message, details),
});

// 60 seconds: deleting an account may wait for the cloud app to wake
export const api = onRequest({ region: 'us-central1', maxInstances: 5, timeoutSeconds: 60 }, async (req, res) => {
    const out = await handle({ method: req.method, path: req.path, headers: req.headers, body: req.body, query: req.query });
    res.set('Cache-Control', 'no-store').status(out.status);
    if (out.body === null) res.end();
    else res.json(out.body);
});
