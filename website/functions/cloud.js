// The one question the website puts to PromptBackup Cloud (app.promptbackups.com), which shares its sign-in: does the
// signed-in person have an account there? Asked with their own Firebase ID token before a sign-in is deleted
// (docs/adr/0011-website-account-deletion.md). Anything but a whole, clear answer throws: the caller deletes nothing.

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
