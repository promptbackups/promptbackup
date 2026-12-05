// Firebase sign-in for the site's pages, plus a small client for the site's own /api.
// __FIREBASE_CONFIG__ and __AUTH_EMULATOR__ are filled in by website/build.mjs.
import { initializeApp } from '@firebase/app';
import { connectAuthEmulator, getAuth, onAuthStateChanged, signOut } from '@firebase/auth';

/* global __FIREBASE_CONFIG__, __AUTH_EMULATOR__ */
export const auth = getAuth(initializeApp(__FIREBASE_CONFIG__));
if (__AUTH_EMULATOR__) connectAuthEmulator(auth, __AUTH_EMULATOR__, { disableWarnings: true });

/**
 * The signed-in user once Firebase has restored the session (null when signed out), with up-to-date details: after
 * someone opens the confirmation link, the saved sign-in token still says "not confirmed" until it is refreshed.
 */
export async function currentUser({ fresh = true } = {}) {
    const user = await new Promise(resolve => {
        const stop = onAuthStateChanged(auth, u => {
            stop();
            resolve(u);
        });
    });
    if (user && fresh) await refresh(user);
    showSignedIn(user);
    return user;
}

/**
 * The header's account entry: "Sign in" for visitors; for a signed-in account a profile icon (first letter of the
 * name or email) with a menu, which has an "Admin" link for the admin role. Both start hidden in one place of the
 * header that keeps its room, so the rest of the header never moves. The role comes from /api/me once per browser
 * session.
 */
export function showSignedIn(user) {
    const signIn = document.getElementById('nav-account');
    const profile = document.getElementById('profile');
    if (!signIn || !profile) return;
    signIn.hidden = Boolean(user);
    profile.hidden = !user;
    showAdmin(false);
    if (!user) return;
    const name = (user.displayName || user.email || '?').trim();
    document.getElementById('profile-initial').textContent = name.charAt(0).toUpperCase();
    document.getElementById('profile-email').textContent = user.email ?? '';
    document.getElementById('profile-button').setAttribute('aria-label', `Your account: ${user.email ?? name}`);
    wireMenu();
    roleOf(user).then(role => showAdmin(role === 'admin')).catch(() => {});
}

function showAdmin(on) {
    const link = document.getElementById('profile-admin');
    if (link) link.hidden = !on;
}

const roleKey = uid => `pb-role-${uid}`;

async function roleOf(user) {
    try {
        const cached = sessionStorage.getItem(roleKey(user.uid));
        if (cached) return cached;
    } catch { /* storage blocked: ask every time */ }
    const { role } = await api('GET', '/me');
    try { sessionStorage.setItem(roleKey(user.uid), role); } catch { /* ignore */ }
    return role;
}

let wired = false;
function wireMenu() {
    if (wired) return;
    wired = true;
    const button = document.getElementById('profile-button');
    const menu = document.getElementById('profile-menu');
    const setOpen = open => {
        menu.hidden = !open;
        button.setAttribute('aria-expanded', String(open));
    };
    button.addEventListener('click', () => setOpen(menu.hidden));
    document.addEventListener('click', e => {
        if (!menu.hidden && !document.getElementById('profile').contains(e.target)) setOpen(false);
    });
    document.addEventListener('keydown', e => {
        if (e.key === 'Escape' && !menu.hidden) {
            setOpen(false);
            button.focus();
        }
    });
    document.getElementById('profile-signout').addEventListener('click', async () => {
        try { sessionStorage.clear(); } catch { /* ignore */ }
        await signOut(auth);
        location.assign('/');
    });
}

/** Re-reads the account and renews the token when the token is behind it. */
export async function refresh(user) {
    try {
        await user.reload();
        const { claims } = await user.getIdTokenResult();
        if (Boolean(claims.email_verified) !== user.emailVerified) await user.getIdToken(true);
    } catch {
        // offline or a deleted account: the API call that follows reports it
    }
}

/** Password accounts must confirm their address; Google accounts arrive confirmed. */
export const needsConfirming = user => !user.emailVerified;

export class ApiError extends Error {
    constructor(message, status, code) {
        super(message);
        this.status = status;
        this.code = code;
    }
}

/** Calls the site's API, with the sign-in when someone is signed in (the contact form also works without one). */
export async function api(method, path, body) {
    const token = auth.currentUser ? await auth.currentUser.getIdToken() : null;
    let res;
    try {
        res = await fetch(`/api${path}`, {
            method,
            headers: {
                ...(token ? { Authorization: `Bearer ${token}` } : {}),
                ...(body ? { 'Content-Type': 'application/json' } : {}),
            },
            body: body ? JSON.stringify(body) : undefined,
        });
    } catch {
        throw new ApiError("Couldn't reach promptbackups.com. Check your internet connection and try again.", 0, 'network');
    }
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new ApiError(data.error ?? 'Something went wrong on our side. Try again in a minute.', res.status, data.code);
    return data;
}

/** Where to go after signing in: only our own pages, from ?next=download|account|admin|feedback|ideas; else the account page. */
export function nextPage(search = location.search) {
    const pages = { download: '/download', account: '/account', admin: '/admin', feedback: '/feedback', ideas: '/ideas' };
    return pages[new URLSearchParams(search).get('next')] ?? '/account';
}

export const $ = id => document.getElementById(id);

export function show(id, visible = true) {
    $(id).hidden = !visible;
}

/** Messages for the Firebase errors people actually run into. */
export function authMessage(error) {
    switch (error?.code) {
        case 'auth/email-already-in-use':
            return 'There is already an account with this email address. Sign in instead.';
        case 'auth/invalid-credential':
        case 'auth/wrong-password':
        case 'auth/user-not-found':
            return "That email address and password don't match. Try again, or reset your password.";
        case 'auth/invalid-email':
            return 'Enter your email address, like name@example.com.';
        case 'auth/weak-password':
        case 'auth/password-does-not-meet-requirements':
            return 'Choose a longer password: at least 8 characters.';
        case 'auth/too-many-requests':
            return 'Too many attempts. Wait a few minutes, then try again.';
        case 'auth/network-request-failed':
            return "Couldn't reach the sign-in service. Check your internet connection and try again.";
        case 'auth/user-disabled':
            return 'This account is switched off. Write to us if you think that is a mistake.';
        case 'auth/account-exists-with-different-credential':
            return 'This email address already has an account with a password. Sign in with your email and password.';
        default:
            return "Sign-in didn't work. Try again.";
    }
}
