// /account: details, update emails on/off, sign out, delete the account.
import { sendEmailVerification, signOut } from '@firebase/auth';
import { $, api, auth, authMessage, currentUser, show } from './firebase.js';

const say = (text, kind = 'info', where = 'status') => {
    $(where).textContent = text;
    $(where).className = `status ${kind}`;
};

const METHODS = { 'google.com': 'Google', password: 'Email address and password' };

const user = await currentUser();
if (!user) {
    location.replace('/signin?next=account');
} else {
    try {
        const me = await api('GET', '/account');
        $('email').textContent = me.email;
        $('method').textContent = METHODS[me.signInMethod] ?? me.signInMethod ?? 'Unknown';
        $('since').textContent = new Date(me.createdAt).toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' });
        $('count').textContent = me.downloadCount === 1 ? '1 download' : `${me.downloadCount} downloads`;
        $('updates').checked = me.wantsUpdates;
        $('updates').disabled = !me.emailVerified;
        show('unverified', !me.emailVerified);
        $('role').textContent = me.role === 'admin' ? 'Admin' : 'User';
        show('admin-link', me.role === 'admin');
        show('details');
        say('');
    } catch (e) {
        say(e.message, 'error');
        if (e.status === 401) {
            await signOut(auth);
            location.replace('/signin?next=account');
        }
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

$('updates').addEventListener('change', async event => {
    const box = event.target;
    box.disabled = true;
    try {
        const { wantsUpdates } = await api('PUT', '/account', { wantsUpdates: box.checked });
        say(wantsUpdates ? "Saved. We'll email you when a new version is out." : "Saved. We won't email you about new versions.", 'ok', 'updates-status');
    } catch (e) {
        box.checked = !box.checked;
        say(e.message, 'error', 'updates-status');
    } finally {
        box.disabled = false;
    }
});

$('signout').addEventListener('click', async () => {
    await signOut(auth);
    location.assign('/');
});

// PromptBackup Cloud uses the same sign-in: ask first what deleting would mean, and say it before they confirm
let keepSignIn = false;
$('delete').addEventListener('click', async () => {
    $('delete').disabled = true;
    show('confirm-delete', false); // never an earlier answer while a new one is on its way
    say('Checking your account…', 'info', 'delete-check');
    try {
        const { cloud, paying } = await api('GET', '/account/deletion');
        keepSignIn = cloud;
        show('delete-plain', !cloud);
        show('delete-cloud', cloud);
        show('delete-paying', paying);
        $('delete-yes').textContent = cloud ? 'Delete my website account' : 'Delete my account';
        say('', 'info', 'delete-check');
        show('confirm-delete');
        $('delete-no').focus();
    } catch (e) {
        say(e.message, 'error', 'delete-check');
    } finally {
        $('delete').disabled = false;
    }
});
$('delete-no').addEventListener('click', () => {
    show('confirm-delete', false);
    $('delete').focus();
});
$('delete-yes').addEventListener('click', async () => {
    $('delete-yes').disabled = true;
    try {
        const { signInKept } = await api('DELETE', keepSignIn ? '/account?keepSignIn=true' : '/account');
        await signOut(auth).catch(() => {});
        show('details', false);
        $('title').textContent = signInKept ? 'Your website account is deleted' : 'Your account is deleted';
        say('');
        show('deleted-all', !signInKept);
        show('deleted-kept', signInKept);
        show('deleted');
    } catch (e) {
        say(e.message, 'error', 'delete-status');
        $('delete-yes').disabled = false;
    }
});
