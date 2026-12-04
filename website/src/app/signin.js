// /signin: Continue with Google, or sign in / create an account with an email address and password.
// New password accounts confirm their address by email before they can get update emails, rate PromptBackup or
// suggest ideas (and download, once the day's downloads without an account have run out).
import {
    GoogleAuthProvider, createUserWithEmailAndPassword, sendEmailVerification, sendPasswordResetEmail,
    signInWithEmailAndPassword, signInWithPopup, signInWithRedirect, signOut,
} from '@firebase/auth';
import { $, auth, authMessage, currentUser, needsConfirming, nextPage, show, showSignedIn } from './firebase.js';
import { closeOneTap, offerOneTap } from './onetap.js';

const next = nextPage();
let registering = new URLSearchParams(location.search).get('mode') === 'register';

const status = (text, kind = 'info') => {
    $('status').textContent = text;
    $('status').className = `status ${kind}`;
};
const busy = on => document.querySelectorAll('#choose button').forEach(b => { b.disabled = on; });

function setMode(register) {
    registering = register;
    const why = { '/download': 'Sign in to download', '/feedback': 'Sign in to rate PromptBackup', '/ideas': 'Sign in to suggest or vote' };
    $('title').textContent = register ? 'Create your free account' : why[next] ?? 'Sign in';
    $('intro').textContent = register
        ? 'Use your Google account, or choose a password for your email address.'
        : 'PromptBackup is free. Sign in with Google or with your email address and password.';
    $('submit').textContent = register ? 'Create account' : 'Sign in';
    $('password').autocomplete = register ? 'new-password' : 'current-password';
    show('password-hint', register);
    show('forgot', !register);
    $('switch-text').textContent = register ? 'Already have an account?' : 'New to PromptBackup?';
    $('switch').textContent = register ? 'Sign in' : 'Create an account';
    status('');
}

function confirmPanel(user) {
    $('verify-email').textContent = user.email;
    show('choose', false);
    show('verify');
    $('title').textContent = 'Confirm your email address';
    $('intro').textContent = next === '/download' ? 'One last step before you can download.' : 'One last step, so we know the address is yours.';
}

async function finish(user) {
    closeOneTap();
    if (needsConfirming(user)) confirmPanel(user);
    else location.assign(next);
}

const continueUrl = () => new URL(next, location.origin).href;

$('google').addEventListener('click', async () => {
    busy(true);
    status('');
    try {
        const { user } = await signInWithPopup(auth, new GoogleAuthProvider());
        await finish(user);
    } catch (e) {
        if (e.code === 'auth/popup-blocked') return signInWithRedirect(auth, new GoogleAuthProvider());
        if (e.code !== 'auth/popup-closed-by-user' && e.code !== 'auth/cancelled-popup-request') status(authMessage(e), 'error');
    } finally {
        busy(false);
    }
});

$('email-form').addEventListener('submit', async event => {
    event.preventDefault();
    const email = $('email').value.trim();
    const password = $('password').value;
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return status('Enter your email address, like name@example.com.', 'error');
    if (registering && password.length < 8) return status('Choose a longer password: at least 8 characters.', 'error');
    if (!password) return status('Enter your password.', 'error');
    busy(true);
    status(registering ? 'Creating your account…' : 'Signing in…');
    try {
        if (registering) {
            const { user } = await createUserWithEmailAndPassword(auth, email, password);
            await sendEmailVerification(user, { url: continueUrl() });
            status('');
            confirmPanel(user);
        } else {
            const { user } = await signInWithEmailAndPassword(auth, email, password);
            status('');
            await finish(user);
        }
    } catch (e) {
        status(authMessage(e), 'error');
    } finally {
        busy(false);
    }
});

$('forgot').addEventListener('click', async () => {
    const email = $('email').value.trim();
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
        $('email').focus();
        return status('Enter your email address first, then choose "Forgot your password?" again.', 'error');
    }
    busy(true);
    try {
        await sendPasswordResetEmail(auth, email, { url: new URL(`/signin${location.search}`, location.origin).href });
        status(`If there's an account for ${email}, we've emailed it a link to choose a new password.`, 'ok');
    } catch (e) {
        status(authMessage(e), 'error');
    } finally {
        busy(false);
    }
});

$('switch').addEventListener('click', () => setMode(!registering));

$('verified').addEventListener('click', async () => {
    const user = auth.currentUser;
    if (!user) return location.reload();
    await user.reload();
    if (user.emailVerified) {
        await user.getIdToken(true); // a fresh token carries email_verified
        location.assign(next);
    } else {
        status("We haven't seen the confirmation yet. Open the link in the email, then try again.", 'error');
    }
});

$('resend').addEventListener('click', async () => {
    try {
        await sendEmailVerification(auth.currentUser, { url: continueUrl() });
        status(`We've sent the email again to ${auth.currentUser.email}.`, 'ok');
    } catch (e) {
        status(authMessage(e), 'error');
    }
});

$('other-email').addEventListener('click', async () => {
    await signOut(auth);
    show('verify', false);
    show('choose');
    setMode(registering);
});

function signedInPanel(user) {
    $('title').textContent = "You're signed in";
    $('intro').textContent = 'Download PromptBackup, or manage your account.';
    $('signed-in-email').textContent = user.email;
    show('signed-in');
}

$('signout-here').addEventListener('click', async () => {
    try { sessionStorage.clear(); } catch { /* ignore */ }
    await signOut(auth);
    showSignedIn(null);
    show('signed-in', false);
    setMode(false);
    show('choose');
});

// #choose starts hidden, so a signed-in visitor doesn't see the form flash first. Someone sent here to download or
// to open a page (?next=) goes straight on; someone who opened "Sign in" while signed in sees where they stand.
setMode(registering);
const sentHere = new URLSearchParams(location.search).has('next');
const user = await currentUser();
if (user && (sentHere || needsConfirming(user))) {
    await finish(user);
} else if (user) {
    signedInPanel(user);
} else {
    show('choose');
    // one-click sign-in for visitors already signed in to Google in this browser
    offerOneTap({ onSignedIn: finish, onError: e => status(authMessage(e), 'error') });
}
