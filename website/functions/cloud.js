// The one question the website puts to PromptBackup Cloud (app.promptbackups.com), which shares its sign-in: does the
// signed-in person have an account there? Asked with their own Firebase ID token before a sign-in is deleted
// (docs/adr/0012-website-account-deletion.md). Anything but a whole, clear answer throws: the caller deletes nothing.

const LIVE = 'https://app.promptbackups.com/api/cloud-account';

/**
 * The question the function asks, chosen from its environment. With real sign-ins it is always the live cloud: a wrong
 * "no" deletes a sign-in for good. Only with the Auth emulator, whose people exist nowhere else, CLOUD_ACCOUNT_URL can
 * name a stand-in, and without it nobody has a cloud account.
 */
export function cloudAccountFor(env) {
    if (!env.FIREBASE_AUTH_EMULATOR_HOST) return cloudAccountCheck({ url: LIVE });
    if (env.CLOUD_ACCOUNT_URL) return cloudAccountCheck({ url: env.CLOUD_ACCOUNT_URL });
    return async () => ({ account: false, paying: false });
}

/** @returns (idToken) => Promise<{account: boolean, paying: boolean}> */
export function cloudAccountCheck({ url, timeoutMs = 25_000 }) { // the cloud app sleeps when idle: give it time to wake
    return async idToken => {
        const res = await fetch(url, {
            headers: { Authorization: `Bearer ${idToken}` },
            redirect: 'error', // the token goes to this address only
            signal: AbortSignal.timeout(timeoutMs),
        });
        if (!res.ok) throw new Error(`the cloud answered ${res.status}`);
        const answer = await res.json();
        if (typeof answer?.account !== 'boolean' || typeof answer.paying !== 'boolean') {
            throw new Error('the cloud did not answer the question');
        }
        return { account: answer.account, paying: answer.paying };
    };
}
