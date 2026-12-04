// /download: starts the download from a short-lived link, signed in or not. When the day's downloads without an
// account have run out, the API asks visitors to sign in first (and an account to confirm its address).
import { sendEmailVerification } from '@firebase/auth';
import { $, api, auth, authMessage, currentUser, needsConfirming, refresh, show } from './firebase.js';

const say = (text, kind = 'info') => {
    $('status').textContent = text;
    $('status').className = `status ${kind}`;
};

function askToConfirm(user) {
    $('title').textContent = 'Confirm your email address first';
    say('');
    $('unverified-email').textContent = user.email;
    show('unverified');
}

function askToSignIn() {
    $('title').textContent = 'Sign in to download';
    say('');
    show('busy');
}

async function start() {
    try {
        const { url } = await api('POST', '/download');
        $('title').textContent = 'Your download is starting';
        say('');
        $('link').href = url;
        show('updates', !auth.currentUser); // emails about new versions come with an account
        show('ready');
        location.assign(url); // the link answers with "attachment", so this page stays open
    } catch (e) {
        if (e.code === 'unverified' && auth.currentUser) return askToConfirm(auth.currentUser);
        if (e.code === 'busy') return askToSignIn();
        $('title').textContent = "The download didn't start";
        say(e.message, 'error');
    }
}

$('resend').addEventListener('click', async () => {
    try {
        await sendEmailVerification(auth.currentUser, { url: location.href });
        say(`We've sent the email again to ${auth.currentUser.email}.`, 'ok');
    } catch (e) {
        say(authMessage(e), 'error');
    }
});

$('verified').addEventListener('click', async () => {
    await refresh(auth.currentUser);
    if (needsConfirming(auth.currentUser)) {
        say("We haven't seen the confirmation yet. Open the link in the email, then try again.", 'error');
    } else {
        show('unverified', false);
        $('title').textContent = 'Getting your download';
        say('Making your download link…');
        await start();
    }
});

await currentUser(); // a sign-in first, if there is one, so the download counts for that account
await start();
